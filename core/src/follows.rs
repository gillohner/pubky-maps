//! Bounded direct reads of a followed user's public place tags, posts and profile from their
//! homeserver (used when Pinakes and Nexus cannot be reached).

use std::future::Future;
use std::time::Duration;

use pubky_social_specs::traits::Validatable;
use pubky_social_specs::{
    PUB_CTX, PubkySocialPost, PubkySocialPostKind, PubkySocialTag, validate_timestamp_id_format,
};
use tokio::task::JoinSet;
use tokio::time::Instant;

use crate::core::{
    ListOptions, ListPage, PubkyMapsCore, get_public_optional, list_public_dir, skip_oversized,
};
use crate::error::CoreError;
use crate::objects::{post_folder_id, post_uri_in, post_version_of};
use crate::place::{may_be_map_place, normalize_place_uri};

/// Most public tag files read from one followed user per scan.
pub const MAX_PUBLIC_TAGS: u32 = 200;

/// Most public post folders read from one followed user per scan.
pub const MAX_PUBLIC_POSTS: u32 = 100;

const TAGS_DIR: &str = "/pub/social/v1/tags/";
const POSTS_DIR: &str = "/pub/social/v1/posts/";
const PROFILE_PATHS: [&str; 2] = ["/pub/social/v1/profile.json", "/pub/pubky.app/profile.json"];
const MAX_TAG_BYTES: usize = 4 * 1024;
const MAX_POST_BYTES: usize = 32 * 1024;
const MAX_PROFILE_BYTES: usize = 16 * 1024;
const MAX_LIST_PAGES: usize = 4;
const PARALLEL_READS: usize = 8;

/// A public tag on a place read directly from a followed user's homeserver.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct PublicPlaceTag {
    /// Canonical normalized place URI.
    pub place: String,
    pub label: String,
    /// Creation time in epoch milliseconds.
    pub created_at_ms: i64,
}

/// A public post on a place read directly from a followed user's homeserver.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct PublicPlacePost {
    pub id: String,
    /// Versionless post URI (`pubky://<author>/pub/social/v1/posts/<id>`).
    pub uri: String,
    /// Canonical normalized place URI (`parent` or `embed`).
    pub place: String,
    /// Post kind (`note`, `article`, `image`, `link`, `video`, `file`).
    pub kind: String,
    pub content: String,
    /// Creation time in epoch milliseconds (from the post's TimestampId).
    pub created_at_ms: i64,
}

/// One followed user's public place tags, post confirmations, posts, and optional profile name.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct PublicPlaceScan {
    pub user: String,
    pub name: Option<String>,
    pub tags: Vec<PublicPlaceTag>,
    /// Condition confirmation tags (`still-there` / `gone`) targeting `/pub/maps/v1/posts/` URIs.
    pub post_tags: Vec<PublicPlaceTag>,
    /// Next listing cursor for `/pub/social/v1/tags/`, or `None` when the folder's end was reached.
    pub tags_next_cursor: Option<String>,
    /// `true` when reading `/pub/social/v1/tags/` finished without hitting the time budget or a read error.
    pub tags_complete: bool,
    pub posts: Vec<PublicPlacePost>,
    /// `true` when reading the requested newest post folders finished without hitting the time budget or a read error.
    pub posts_range_complete: bool,
    /// `true` when `/pub/social/v1/posts/` had no older folders beyond the ones inspected.
    pub posts_folder_ended: bool,
    /// Oldest creation time (epoch ms) among all newest post folders inspected (including ordinary non-place posts).
    pub posts_oldest_ms: Option<i64>,
}

/// Public storage of one user on their homeserver, or an in-memory fake in tests.
pub(crate) trait PublicSocialFolder: Clone + Send + Sync + 'static {
    fn list(
        &self,
        dir: &str,
        options: &ListOptions,
    ) -> impl Future<Output = Result<ListPage, CoreError>> + Send;

    fn read(
        &self,
        path: &str,
        max_bytes: usize,
    ) -> impl Future<Output = Result<Option<Vec<u8>>, CoreError>> + Send;
}

#[derive(Clone)]
struct LivePublicSocialFolder {
    pubky: pubky::Pubky,
    user: String,
}

impl PublicSocialFolder for LivePublicSocialFolder {
    fn list(
        &self,
        dir: &str,
        options: &ListOptions,
    ) -> impl Future<Output = Result<ListPage, CoreError>> + Send {
        list_public_dir(
            self.pubky.clone(),
            self.user.clone(),
            dir.to_string(),
            options.clone(),
        )
    }

    fn read(
        &self,
        path: &str,
        max_bytes: usize,
    ) -> impl Future<Output = Result<Option<Vec<u8>>, CoreError>> + Send {
        let uri = format!("pubky://{}{path}", self.user);
        async move { skip_oversized(get_public_optional(self.pubky.clone(), uri, max_bytes).await) }
    }
}

struct ProfilePartial {
    name: Option<String>,
    any_success: bool,
    error: Option<CoreError>,
}

struct TagsPartial {
    tags: Vec<PublicPlaceTag>,
    post_tags: Vec<PublicPlaceTag>,
    next_cursor: Option<String>,
    complete: bool,
    any_success: bool,
    error: Option<CoreError>,
}

struct PostsPartial {
    posts: Vec<PublicPlacePost>,
    range_complete: bool,
    folder_ended: bool,
    oldest_ms: Option<i64>,
    any_success: bool,
    error: Option<CoreError>,
}

fn timed_out() -> CoreError {
    CoreError::Network {
        reason: "homeserver timed out".into(),
    }
}

/// Connection, timeout, rate-limit and cancellation failures should stop a round before advancing
/// its cursor so the next scan retries the same files; per-file server/validation/auth errors
/// are skipped so one broken file does not stall the rest of a followed user's folder.
fn is_retryable_read_error(err: &CoreError) -> bool {
    matches!(
        err,
        CoreError::Network { .. } | CoreError::RateLimited { .. } | CoreError::Cancelled
    )
}

fn deadline_reached(deadline: Option<Instant>) -> bool {
    deadline.is_some_and(|until| Instant::now() >= until)
}

async fn with_deadline<F, T>(deadline: Option<Instant>, fut: F) -> Result<T, CoreError>
where
    F: Future<Output = Result<T, CoreError>>,
{
    match deadline {
        Some(until) => match tokio::time::timeout_at(until, fut).await {
            Ok(inner) => inner,
            Err(_) => Err(timed_out()),
        },
        None => fut.await,
    }
}

pub(crate) async fn scan_public_place_social_in<F: PublicSocialFolder>(
    folder: &F,
    user: &str,
    max_tags: u32,
    tags_cursor: Option<String>,
    max_posts: u32,
    budget_ms: Option<u64>,
) -> Result<PublicPlaceScan, CoreError> {
    let max_tags = max_tags.min(MAX_PUBLIC_TAGS) as usize;
    let max_posts = max_posts.min(MAX_PUBLIC_POSTS) as usize;
    let deadline = budget_ms
        .filter(|&ms| ms > 0)
        .map(|ms| Instant::now() + Duration::from_millis(ms));

    let (profile, tags, posts) = tokio::join!(
        read_profile_name(folder, deadline),
        read_public_tags(folder, max_tags, tags_cursor, deadline),
        read_public_posts(folder, user, max_posts, deadline),
    );

    let any_data = profile.name.is_some()
        || !tags.tags.is_empty()
        || !tags.post_tags.is_empty()
        || !posts.posts.is_empty();
    let any_success = profile.any_success || tags.any_success || posts.any_success;
    if !any_data && !any_success {
        return Err(tags
            .error
            .or(posts.error)
            .or(profile.error)
            .unwrap_or_else(|| CoreError::Network {
                reason: "homeserver unreachable".into(),
            }));
    }

    Ok(PublicPlaceScan {
        user: user.to_string(),
        name: profile.name,
        tags: tags.tags,
        post_tags: tags.post_tags,
        tags_next_cursor: tags.next_cursor,
        tags_complete: tags.complete,
        posts: posts.posts,
        posts_range_complete: posts.range_complete,
        posts_folder_ended: posts.folder_ended,
        posts_oldest_ms: posts.oldest_ms,
    })
}

async fn read_profile_name<F: PublicSocialFolder>(
    folder: &F,
    deadline: Option<Instant>,
) -> ProfilePartial {
    let mut fallback_err = None;
    for path in PROFILE_PATHS {
        if deadline_reached(deadline) {
            return ProfilePartial {
                name: None,
                any_success: false,
                error: Some(timed_out()),
            };
        }
        let bytes = match with_deadline(deadline, folder.read(path, MAX_PROFILE_BYTES)).await {
            Ok(Some(bytes)) => bytes,
            Ok(None) => continue,
            Err(err) if is_retryable_read_error(&err) => {
                return ProfilePartial {
                    name: None,
                    any_success: false,
                    error: Some(err),
                };
            }
            Err(err) => {
                fallback_err.get_or_insert(err);
                continue;
            }
        };
        let Ok(value) = serde_json::from_slice::<serde_json::Value>(&bytes) else {
            return ProfilePartial {
                name: None,
                any_success: true,
                error: None,
            };
        };
        let name = value
            .get("name")
            .and_then(|v| v.as_str())
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(str::to_string);
        return ProfilePartial {
            name,
            any_success: true,
            error: None,
        };
    }
    ProfilePartial {
        name: None,
        any_success: fallback_err.is_none(),
        error: fallback_err,
    }
}

async fn read_public_tags<F: PublicSocialFolder>(
    folder: &F,
    limit: usize,
    cursor: Option<String>,
    deadline: Option<Instant>,
) -> TagsPartial {
    if limit == 0 {
        return TagsPartial {
            tags: Vec::new(),
            post_tags: Vec::new(),
            next_cursor: cursor,
            complete: true,
            any_success: true,
            error: None,
        };
    }
    let mut tags = Vec::new();
    let mut post_tags = Vec::new();
    let mut planned = 0usize;
    let mut next_cursor = cursor.clone();
    let mut complete = false;
    let mut any_success = false;
    let mut error = None;
    let mut file_err: Option<CoreError> = None;
    let mut options = ListOptions {
        cursor,
        limit: limit.min(100) as u16,
        reverse: false,
        shallow: false,
    };

    'pages: for _ in 0..MAX_LIST_PAGES {
        if deadline_reached(deadline) {
            error = Some(timed_out());
            break;
        }
        let remaining = limit - planned;
        options.limit = remaining.min(100) as u16;
        let page = match with_deadline(deadline, folder.list(TAGS_DIR, &options)).await {
            Ok(page) => page,
            Err(CoreError::NotFound { .. }) => {
                any_success |= file_err.is_none();
                next_cursor = None;
                complete = file_err.is_none();
                break;
            }
            Err(other) => {
                error = Some(other);
                break;
            }
        };
        if page.entries.is_empty() {
            any_success |= file_err.is_none();
            next_cursor = None;
            complete = file_err.is_none();
            break;
        }
        let entry_count = page.entries.len();
        let taken: Vec<(String, String)> = page
            .entries
            .into_iter()
            .take(remaining)
            .map(|entry| (entry.path, entry.uri))
            .collect();
        let truncated_page = taken.len() < entry_count;
        let page_end_cursor = if truncated_page {
            taken.last().map(|(_, uri)| uri.clone())
        } else {
            page.next_cursor
        };
        planned += taken.len();

        for chunk in taken.chunks(PARALLEL_READS) {
            if deadline_reached(deadline) {
                error = Some(timed_out());
                break 'pages;
            }
            let chunk_last_uri = chunk.last().map(|(_, uri)| uri.clone());
            let json_entries: Vec<(usize, String)> = chunk
                .iter()
                .enumerate()
                .filter(|(_, (path, _))| path.ends_with(".json"))
                .map(|(index, (path, _))| (index, path.clone()))
                .collect();
            let mut reads = JoinSet::new();
            for (index, path) in json_entries {
                let folder = folder.clone();
                reads.spawn(async move {
                    let bytes = folder.read(&path, MAX_TAG_BYTES).await?;
                    Ok::<_, CoreError>((index, bytes))
                });
            }
            let mut done = Vec::new();
            let mut retryable_err: Option<CoreError> = None;
            loop {
                let next_joined = match deadline {
                    Some(until) => match tokio::time::timeout_at(until, reads.join_next()).await {
                        Ok(opt) => opt,
                        Err(_) => {
                            retryable_err = Some(timed_out());
                            break;
                        }
                    },
                    None => reads.join_next().await,
                };
                let Some(joined) = next_joined else {
                    break;
                };
                match joined {
                    Ok(Ok((index, bytes))) => {
                        any_success = true;
                        done.push((index, bytes));
                    }
                    Ok(Err(err)) => {
                        if is_retryable_read_error(&err) {
                            if retryable_err.is_none() {
                                retryable_err = Some(err);
                            }
                        } else if file_err.is_none() {
                            file_err = Some(err);
                        }
                    }
                    Err(_) => {
                        if retryable_err.is_none() {
                            retryable_err = Some(CoreError::internal("a public tag read panicked"));
                        }
                    }
                }
            }
            done.sort_by_key(|(index, _)| *index);
            for (_, bytes) in done {
                if let Some(bytes) = bytes {
                    match parse_public_tag(&bytes) {
                        Some(ParsedPublicTag::Place(tag)) => tags.push(tag),
                        Some(ParsedPublicTag::PostConfirmation(tag)) => post_tags.push(tag),
                        None => {}
                    }
                }
            }
            if let Some(err) = retryable_err {
                error = Some(err);
                break 'pages;
            }
            next_cursor = chunk_last_uri;
        }

        next_cursor = page_end_cursor.clone();
        if planned >= limit || page_end_cursor.is_none() {
            complete = file_err.is_none();
            break;
        }
        options.cursor = page_end_cursor;
    }

    if error.is_none() {
        error = file_err;
    }

    TagsPartial {
        tags,
        post_tags,
        next_cursor,
        complete,
        any_success,
        error,
    }
}

enum ParsedPublicTag {
    Place(PublicPlaceTag),
    PostConfirmation(PublicPlaceTag),
}

fn is_confirm_post_tag(uri: &str, label: &str) -> bool {
    if label != "still-there" && label != "gone" {
        return false;
    }
    let Some(rest) = uri.strip_prefix("pubky://") else {
        return false;
    };
    let Some((author, path)) = rest.split_once('/') else {
        return false;
    };
    if pubky::PublicKey::try_from(author).is_err() {
        return false;
    }
    let Some(id) = path.strip_prefix("pub/maps/v1/posts/") else {
        return false;
    };
    let id = id.strip_suffix('/').unwrap_or(id);
    !id.contains('/') && validate_timestamp_id_format(id).is_ok()
}

fn parse_public_tag(bytes: &[u8]) -> Option<ParsedPublicTag> {
    let tag: PubkySocialTag = serde_json::from_slice(bytes).ok()?;
    if tag.validate(None, &PUB_CTX).is_err() {
        return None;
    }
    let target = normalize_place_uri(tag.uri).ok()?;
    let created_at_ms = tag.created_at / 1000;
    if may_be_map_place(&target) {
        Some(ParsedPublicTag::Place(PublicPlaceTag {
            place: target,
            label: tag.label,
            created_at_ms,
        }))
    } else if is_confirm_post_tag(&target, &tag.label) {
        Some(ParsedPublicTag::PostConfirmation(PublicPlaceTag {
            place: target,
            label: tag.label,
            created_at_ms,
        }))
    } else {
        None
    }
}

async fn read_public_posts<F: PublicSocialFolder>(
    folder: &F,
    author: &str,
    limit: usize,
    deadline: Option<Instant>,
) -> PostsPartial {
    if limit == 0 {
        return PostsPartial {
            posts: Vec::new(),
            range_complete: true,
            folder_ended: false,
            oldest_ms: None,
            any_success: true,
            error: None,
        };
    }
    let mut ids: Vec<String> = Vec::new();
    let mut list_ok = false;
    let mut folder_ended = false;
    let mut any_success = false;
    let mut error = None;
    let mut options = ListOptions {
        cursor: None,
        limit: 100,
        reverse: true,
        shallow: true,
    };
    for _ in 0..MAX_LIST_PAGES {
        if deadline_reached(deadline) {
            error = Some(timed_out());
            break;
        }
        let page = match with_deadline(deadline, folder.list(POSTS_DIR, &options)).await {
            Ok(page) => page,
            Err(CoreError::NotFound { .. }) => {
                any_success |= ids.is_empty();
                list_ok = true;
                folder_ended = true;
                break;
            }
            Err(other) => {
                error = Some(other);
                break;
            }
        };
        if page.entries.is_empty() {
            any_success |= ids.is_empty();
            list_ok = true;
            folder_ended = true;
            break;
        }
        let mut truncated = false;
        for entry in page.entries {
            if let Some(id) = post_folder_id(pubky_social_specs::Root::Pub, &entry.path)
                && !ids.contains(&id)
            {
                if ids.len() >= limit {
                    truncated = true;
                    break;
                }
                ids.push(id);
            }
        }
        if !truncated && page.next_cursor.is_none() {
            list_ok = true;
            folder_ended = true;
            break;
        }
        if ids.len() >= limit {
            list_ok = true;
            break;
        }
        options.cursor = page.next_cursor;
    }

    if !list_ok {
        return PostsPartial {
            posts: Vec::new(),
            range_complete: false,
            folder_ended: false,
            oldest_ms: None,
            any_success,
            error,
        };
    }

    let mut posts = Vec::new();
    let mut oldest_ms: Option<i64> = None;
    let mut range_complete = true;
    let mut file_err: Option<CoreError> = None;
    for chunk in ids.chunks(PARALLEL_READS) {
        if deadline_reached(deadline) {
            error = Some(timed_out());
            range_complete = false;
            folder_ended = false;
            break;
        }
        let mut reads = JoinSet::new();
        for (index, id) in chunk.iter().enumerate() {
            let folder = folder.clone();
            let id = id.clone();
            let author = author.to_string();
            reads.spawn(async move {
                let id_ms = pubky_social_specs::validate_timestamp_id_format(&id)
                    .ok()
                    .map(|m| m / 1000);
                let post = read_newest_place_post(&folder, &author, &id).await?;
                Ok::<_, CoreError>((index, id_ms, post))
            });
        }
        let mut done = Vec::new();
        let mut retryable_err: Option<CoreError> = None;
        loop {
            let next_joined = match deadline {
                Some(until) => match tokio::time::timeout_at(until, reads.join_next()).await {
                    Ok(opt) => opt,
                    Err(_) => {
                        retryable_err = Some(timed_out());
                        break;
                    }
                },
                None => reads.join_next().await,
            };
            let Some(joined) = next_joined else {
                break;
            };
            match joined {
                Ok(Ok((index, id_ms, post))) => {
                    any_success = true;
                    if let Some(ms) = id_ms {
                        oldest_ms = Some(oldest_ms.map_or(ms, |cur| cur.min(ms)));
                    }
                    done.push((index, post));
                }
                Ok(Err(err)) => {
                    if is_retryable_read_error(&err) {
                        if retryable_err.is_none() {
                            retryable_err = Some(err);
                        }
                    } else {
                        range_complete = false;
                        folder_ended = false;
                        if file_err.is_none() {
                            file_err = Some(err);
                        }
                    }
                }
                Err(_) => {
                    if retryable_err.is_none() {
                        retryable_err = Some(CoreError::internal("a public post read panicked"));
                    }
                }
            }
        }
        done.sort_by_key(|(index, _)| *index);
        for (_, post) in done {
            if let Some(post) = post {
                posts.push(post);
            }
        }
        if let Some(err) = retryable_err {
            error = Some(err);
            range_complete = false;
            folder_ended = false;
            break;
        }
    }
    if error.is_none() {
        error = file_err;
    }
    PostsPartial {
        posts,
        range_complete,
        folder_ended,
        oldest_ms,
        any_success,
        error,
    }
}

async fn read_newest_place_post<F: PublicSocialFolder>(
    folder: &F,
    author: &str,
    id: &str,
) -> Result<Option<PublicPlacePost>, CoreError> {
    let dir = format!("{POSTS_DIR}{id}/");
    let options = ListOptions {
        cursor: None,
        limit: 10,
        reverse: true,
        shallow: false,
    };
    let page = match folder.list(&dir, &options).await {
        Ok(page) => page,
        Err(CoreError::NotFound { .. }) => return Ok(None),
        Err(other) => return Err(other),
    };
    let Some(path) = page.entries.into_iter().find_map(|entry| {
        post_version_of(&entry.uri)
            .filter(|(post, _)| post == id)
            .map(|_| entry.path)
    }) else {
        return Ok(None);
    };
    let Some(bytes) = folder.read(&path, MAX_POST_BYTES).await? else {
        return Ok(None);
    };
    Ok(parse_public_post(author, id, &bytes))
}

fn parse_public_post(author: &str, id: &str, bytes: &[u8]) -> Option<PublicPlacePost> {
    let post: PubkySocialPost = serde_json::from_slice(bytes).ok()?;
    let kind = post_kind_wire(&post.kind)?;
    let target = post.parent.as_deref().or(post.embed.as_deref())?;
    if !may_be_map_place(target) {
        return None;
    }
    let place = normalize_place_uri(target.to_string()).ok()?;
    let created_micros = pubky_social_specs::validate_timestamp_id_format(id).ok()?;
    let content = post.content.trim().to_string();
    // Attachment images require Nexus URLs, so skip captionless posts that would render blank.
    if content.is_empty() {
        return None;
    }
    Some(PublicPlacePost {
        id: id.to_string(),
        uri: post_uri_in(pubky_social_specs::Root::Pub, author, id),
        place,
        kind: kind.to_string(),
        content,
        created_at_ms: created_micros / 1000,
    })
}

fn post_kind_wire(kind: &PubkySocialPostKind) -> Option<&'static str> {
    match kind {
        PubkySocialPostKind::Note => Some("note"),
        PubkySocialPostKind::Article => Some("article"),
        PubkySocialPostKind::Image => Some("image"),
        PubkySocialPostKind::Link => Some("link"),
        PubkySocialPostKind::Video => Some("video"),
        PubkySocialPostKind::File => Some("file"),
        PubkySocialPostKind::Collection | _ => None,
    }
}

#[uniffi::export]
impl PubkyMapsCore {
    /// Bounded read of another user's public place tags, posts and profile name directly from
    /// their homeserver (`pubky://<user>/pub/social/v1/...`), without a session.
    pub async fn scan_public_place_social(
        &self,
        user: String,
        max_tags: u32,
        tags_cursor: Option<String>,
        max_posts: u32,
        budget_ms: u32,
    ) -> Result<PublicPlaceScan, CoreError> {
        let user = pubky::PublicKey::try_from(user.trim())
            .map_err(|e| CoreError::validation(format!("pubky: {e}")))?
            .z32();
        let pubky = self.inner.pubky.clone();
        self.run(async move {
            let folder = LivePublicSocialFolder {
                pubky,
                user: user.clone(),
            };
            scan_public_place_social_in(
                &folder,
                &user,
                max_tags,
                tags_cursor,
                max_posts,
                Some(budget_ms as u64),
            )
            .await
        })
        .await
    }
}

#[cfg(test)]
mod tests {
    use std::collections::HashMap;
    use std::sync::{Arc, Mutex};

    use super::*;
    use crate::core::ListEntry;
    use crate::objects::{
        CollectionItem, PhotoAttachment, build_collection, build_photo_post, build_review,
        build_tag,
    };

    const AUTHOR: &str = "8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo";

    #[derive(Clone)]
    enum ReadFailure {
        Network,
        Server(u16),
        Auth,
        RateLimited,
    }

    impl ReadFailure {
        fn to_error(&self, path: &str) -> CoreError {
            match self {
                Self::Network => CoreError::Network {
                    reason: format!("read failed: {path}"),
                },
                Self::Server(status) => CoreError::Server {
                    status: *status,
                    reason: format!("server error {status}: {path}"),
                },
                Self::Auth => CoreError::Auth {
                    reason: format!("auth error: {path}"),
                },
                Self::RateLimited => CoreError::RateLimited {
                    reason: format!("rate limited: {path}"),
                },
            }
        }
    }

    #[derive(Clone, Default)]
    struct MemoryFolder {
        files: Arc<Mutex<HashMap<String, Vec<u8>>>>,
        failing_reads: Arc<Mutex<HashMap<String, ReadFailure>>>,
        delay: Duration,
        max_page: usize,
        /// Mirrors `list_public_dir`'s `to_page`: emits `next_cursor = Some(last)` on every
        /// non-empty listing page so the loop sees a trailing empty/NotFound page at the end.
        trailing_empty_cursor: bool,
    }

    impl MemoryFolder {
        fn put(&self, path: &str, body: &[u8]) {
            self.files
                .lock()
                .unwrap()
                .insert(path.to_string(), body.to_vec());
        }

        fn fail_read(&self, path: &str) {
            self.fail_read_with(path, ReadFailure::Network);
        }

        fn fail_read_with(&self, path: &str, failure: ReadFailure) {
            self.failing_reads
                .lock()
                .unwrap()
                .insert(path.to_string(), failure);
        }
    }

    impl PublicSocialFolder for MemoryFolder {
        fn list(
            &self,
            dir: &str,
            options: &ListOptions,
        ) -> impl Future<Output = Result<ListPage, CoreError>> + Send {
            let files = self.files.lock().unwrap().clone();
            let dir = dir.to_string();
            let options = options.clone();
            let delay = self.delay;
            let page_cap = if self.max_page == 0 { 3 } else { self.max_page };
            let trailing_empty_cursor = self.trailing_empty_cursor;
            async move {
                if !delay.is_zero() {
                    tokio::time::sleep(delay).await;
                }
                let mut entries: Vec<String> = files
                    .keys()
                    .filter_map(|path| {
                        let rest = path.strip_prefix(&dir)?;
                        if options.shallow {
                            Some(match rest.split_once('/') {
                                Some((folder, _)) => format!("{dir}{folder}/"),
                                None => path.clone(),
                            })
                        } else {
                            Some(path.clone())
                        }
                    })
                    .collect();
                entries.sort();
                entries.dedup();
                if options.reverse {
                    entries.reverse();
                }
                if entries.is_empty() {
                    return Err(CoreError::NotFound {
                        reason: "empty".into(),
                    });
                }
                let cursor_path = options.cursor.as_deref().map(|c| {
                    c.strip_prefix(&format!("pubky://{AUTHOR}"))
                        .unwrap_or(c)
                        .to_string()
                });
                let start = cursor_path
                    .as_ref()
                    .and_then(|c| entries.iter().position(|e| e == c).map(|i| i + 1))
                    .unwrap_or(0);
                let total_after_start = entries.len().saturating_sub(start);
                let take_count = (options.limit as usize).min(page_cap);
                let has_more = total_after_start > take_count;
                let page: Vec<String> = entries.into_iter().skip(start).take(take_count).collect();
                Ok(ListPage {
                    next_cursor: if has_more || trailing_empty_cursor {
                        page.last().map(|path| format!("pubky://{AUTHOR}{path}"))
                    } else {
                        None
                    },
                    entries: page
                        .into_iter()
                        .map(|path| ListEntry {
                            uri: format!("pubky://{AUTHOR}{path}"),
                            path,
                        })
                        .collect(),
                })
            }
        }

        fn read(
            &self,
            path: &str,
            max_bytes: usize,
        ) -> impl Future<Output = Result<Option<Vec<u8>>, CoreError>> + Send {
            let path_owned = path.to_string();
            let fail = self.failing_reads.lock().unwrap().get(path).cloned();
            let bytes = self.files.lock().unwrap().get(path).cloned();
            let delay = self.delay;
            async move {
                if !delay.is_zero() {
                    tokio::time::sleep(delay).await;
                }
                if let Some(failure) = fail {
                    return Err(failure.to_error(&path_owned));
                }
                let Some(bytes) = bytes else {
                    return Ok(None);
                };
                if bytes.len() > max_bytes {
                    return Ok(None);
                }
                Ok(Some(bytes))
            }
        }
    }

    #[tokio::test]
    async fn scans_tags_posts_and_profile_filtering_other_apps_and_collections() {
        let folder = MemoryFolder::default();
        folder.put("/pub/pubky.app/profile.json", br#"{"name":"  Alice  "}"#);

        let osm_tag = build_tag(
            AUTHOR.into(),
            "https://osm.org/node/42".into(),
            "coffee".into(),
        )
        .unwrap();
        folder.put(&osm_tag.path, osm_tag.json.as_bytes());
        let geo_tag =
            build_tag(AUTHOR.into(), "geo:47.3769,8.5417".into(), "quiet".into()).unwrap();
        folder.put(&geo_tag.path, geo_tag.json.as_bytes());
        // Non-place pubky.app target is excluded; maps post confirmation tags go into post_tags only.
        let other_tag = PubkySocialTag::new(
            format!("pubky://{AUTHOR}/pub/pubky.app/posts/0034A0000001"),
            "meme".into(),
        );
        folder.put(
            "/pub/social/v1/tags/0000other.json",
            serde_json::to_string(&other_tag).unwrap().as_bytes(),
        );
        let confirm_uri = format!("pubky://{AUTHOR}/pub/maps/v1/posts/0034GTJ9NFM00");
        let confirm_tag =
            build_tag(AUTHOR.into(), confirm_uri.clone(), "still-there".into()).unwrap();
        folder.put(&confirm_tag.path, confirm_tag.json.as_bytes());
        let non_confirm_post_tag =
            build_tag(AUTHOR.into(), confirm_uri.clone(), "useful".into()).unwrap();
        folder.put(
            &non_confirm_post_tag.path,
            non_confirm_post_tag.json.as_bytes(),
        );

        let review = build_review(
            AUTHOR.into(),
            "https://osm.org/node/42".into(),
            "Great espresso".into(),
        )
        .unwrap();
        folder.put(&review.path, review.json.as_bytes());
        let photo_post = build_photo_post(
            AUTHOR.into(),
            "geo:47.3769,8.5417".into(),
            vec![
                PhotoAttachment {
                    file_uri: format!("pubky://{AUTHOR}/pub/social/v1/files/abc.jpg"),
                    alt: Some("Patio".into()),
                },
                PhotoAttachment {
                    file_uri: format!("pubky://{AUTHOR}/pub/social/v1/files/abc2.jpg"),
                    alt: None,
                },
            ],
            Some("Sunny terrace".into()),
        )
        .unwrap();
        folder.put(&photo_post.path, photo_post.json.as_bytes());
        let captionless_photo = build_photo_post(
            AUTHOR.into(),
            "geo:47.3769,8.5417".into(),
            vec![PhotoAttachment {
                file_uri: format!("pubky://{AUTHOR}/pub/social/v1/files/def.jpg"),
                alt: Some("Only alt".into()),
            }],
            None,
        )
        .unwrap();
        folder.put(&captionless_photo.path, captionless_photo.json.as_bytes());
        let collection = build_collection(
            AUTHOR.into(),
            "Cafés".into(),
            None,
            vec![CollectionItem {
                uri: "https://www.openstreetmap.org/node/42".into(),
                note: None,
            }],
        )
        .unwrap();
        folder.put(&collection.path, collection.json.as_bytes());

        let scan = scan_public_place_social_in(&folder, AUTHOR, 50, None, 50, None)
            .await
            .unwrap();
        assert_eq!(scan.name.as_deref(), Some("Alice"));
        assert_eq!(scan.tags.len(), 2);
        assert!(scan.tags.iter().any(|t| {
            t.place == "https://www.openstreetmap.org/node/42" && t.label == "coffee"
        }));
        assert!(
            scan.tags
                .iter()
                .any(|t| t.place == "geo:47.3769,8.5417" && t.label == "quiet")
        );
        assert_eq!(scan.post_tags.len(), 1);
        assert_eq!(scan.post_tags[0].place, confirm_uri);
        assert_eq!(scan.post_tags[0].label, "still-there");

        assert_eq!(scan.posts.len(), 2);
        assert!(scan.posts.iter().any(|p| {
            p.place == "https://www.openstreetmap.org/node/42"
                && p.kind == "note"
                && p.content == "Great espresso"
        }));
        assert!(scan.posts.iter().any(|p| {
            p.place == "geo:47.3769,8.5417" && p.kind == "image" && p.content == "Sunny terrace"
        }));
    }

    #[tokio::test]
    async fn empty_folders_oversized_files_and_bounds_hold() {
        let folder = MemoryFolder::default();
        let empty = scan_public_place_social_in(&folder, AUTHOR, 10, None, 10, None)
            .await
            .unwrap();
        assert_eq!(empty.name, None);
        assert!(empty.tags.is_empty());
        assert_eq!(empty.tags_next_cursor, None);
        assert!(empty.tags_complete);
        assert!(empty.posts.is_empty());
        assert!(empty.posts_range_complete);
        assert!(empty.posts_folder_ended);

        // Oversized tag is skipped without failing.
        folder.put(
            "/pub/social/v1/tags/big.json",
            &vec![b'x'; MAX_TAG_BYTES + 1],
        );
        let t1 = build_tag(AUTHOR.into(), "geo:1,2".into(), "one".into()).unwrap();
        let t2 = build_tag(AUTHOR.into(), "geo:1,3".into(), "two".into()).unwrap();
        folder.put(&t1.path, t1.json.as_bytes());
        folder.put(&t2.path, t2.json.as_bytes());

        let first = scan_public_place_social_in(&folder, AUTHOR, 1, None, 0, None)
            .await
            .unwrap();
        assert!(first.tags.len() <= 1);
        assert!(first.posts.is_empty());
        assert!(first.tags_next_cursor.is_some());

        let second =
            scan_public_place_social_in(&folder, AUTHOR, 10, first.tags_next_cursor, 0, None)
                .await
                .unwrap();
        let all_labels: std::collections::HashSet<_> = first
            .tags
            .iter()
            .chain(second.tags.iter())
            .map(|t| t.label.as_str())
            .collect();
        assert_eq!(all_labels, ["one", "two"].into_iter().collect());
    }

    #[tokio::test]
    async fn post_picks_newest_edit_version() {
        let folder = MemoryFolder::default();
        let initial = build_review(
            AUTHOR.into(),
            "https://www.openstreetmap.org/node/99".into(),
            "First".into(),
        )
        .unwrap();
        folder.put(&initial.path, initial.json.as_bytes());
        let newer_post = PubkySocialPost::new(
            "Edited review".into(),
            PubkySocialPostKind::Note,
            Some("https://www.openstreetmap.org/node/99".into()),
            None,
            vec![],
        );
        let owner = pubky_social_specs::PubkyId::try_from(AUTHOR).unwrap();
        let minted = newer_post
            .edit_version(
                &initial.id,
                initial.edit_id.as_deref().unwrap(),
                pubky_social_specs::Root::Pub,
                &owner,
                None,
            )
            .unwrap();
        folder.put(
            &minted.path,
            serde_json::to_string(&newer_post).unwrap().as_bytes(),
        );

        let scan = scan_public_place_social_in(&folder, AUTHOR, 10, None, 10, None)
            .await
            .unwrap();
        assert_eq!(scan.posts.len(), 1);
        assert_eq!(scan.posts[0].content, "Edited review");
    }

    #[tokio::test(start_paused = true)]
    async fn paused_budget_cutoff_keeps_completed_rounds_and_resumes_from_cursor() {
        let folder = MemoryFolder {
            delay: Duration::from_millis(400),
            max_page: 100,
            ..Default::default()
        };
        let mut expected_labels = std::collections::HashSet::new();
        for i in 0..24 {
            let label = format!("tag-{i:02}");
            let tag = build_tag(AUTHOR.into(), "geo:47.375,8.542".into(), label.clone()).unwrap();
            folder.put(
                &format!("/pub/social/v1/tags/{i:02}.json"),
                tag.json.as_bytes(),
            );
            expected_labels.insert(label);
        }

        // 400ms list + two rounds of 8 reads (800ms) = 1200ms fit inside 1400ms; round 3 hits timeout.
        let first = scan_public_place_social_in(&folder, AUTHOR, 100, None, 0, Some(1400))
            .await
            .unwrap();
        assert_eq!(first.tags.len(), 16);
        assert!(!first.tags_complete);
        assert_eq!(
            first.tags_next_cursor.as_deref(),
            Some(format!("pubky://{AUTHOR}/pub/social/v1/tags/15.json").as_str()),
        );

        let second = scan_public_place_social_in(
            &folder,
            AUTHOR,
            100,
            first.tags_next_cursor,
            0,
            Some(5000),
        )
        .await
        .unwrap();
        assert_eq!(second.tags.len(), 8);
        assert!(second.tags_complete);
        assert_eq!(second.tags_next_cursor, None);

        let combined: std::collections::HashSet<_> = first
            .tags
            .iter()
            .chain(second.tags.iter())
            .map(|t| t.label.clone())
            .collect();
        assert_eq!(combined, expected_labels);
    }

    #[tokio::test]
    async fn partial_tag_or_profile_failure_keeps_remaining_results() {
        let folder = MemoryFolder::default();
        let t1 = build_tag(AUTHOR.into(), "geo:1,2".into(), "kept-one".into()).unwrap();
        let t2 = build_tag(AUTHOR.into(), "geo:1,2".into(), "kept-two".into()).unwrap();
        folder.put("/pub/social/v1/tags/01.json", t1.json.as_bytes());
        folder.put("/pub/social/v1/tags/02.json", b"{}");
        folder.put("/pub/social/v1/tags/03.json", t2.json.as_bytes());
        folder.fail_read("/pub/social/v1/tags/02.json");

        let review = build_review(
            AUTHOR.into(),
            "https://www.openstreetmap.org/node/42".into(),
            "Great coffee".into(),
        )
        .unwrap();
        folder.put(&review.path, review.json.as_bytes());
        folder.fail_read("/pub/social/v1/profile.json");

        let scan = scan_public_place_social_in(&folder, AUTHOR, 50, None, 10, None)
            .await
            .unwrap();
        assert_eq!(scan.name, None);
        assert!(!scan.tags_complete);
        let labels: std::collections::HashSet<_> =
            scan.tags.iter().map(|t| t.label.as_str()).collect();
        assert_eq!(labels, ["kept-one", "kept-two"].into_iter().collect());
        assert_eq!(scan.posts.len(), 1);
        assert!(scan.posts_range_complete);
    }

    #[tokio::test]
    async fn ordinary_posts_filling_limit_report_oldest_ms_without_folder_ended() {
        let folder = MemoryFolder {
            max_page: 100,
            ..Default::default()
        };
        let mut expected_timestamps = Vec::new();
        // 4 posts sorted in time: oldest (place), then 3 newer ordinary non-place posts.
        let place_post = build_review(
            AUTHOR.into(),
            "geo:47.375,8.542".into(),
            "Older place note".into(),
        )
        .unwrap();
        let owner = pubky_social_specs::PubkyId::try_from(AUTHOR).unwrap();
        let old_id = "0000000000000";
        folder.put(
            &format!("/pub/social/v1/posts/{old_id}/{old_id}.json"),
            place_post.json.as_bytes(),
        );

        for idx in 0..3 {
            let ordinary = PubkySocialPost::new(
                format!("Ordinary post {idx}"),
                PubkySocialPostKind::Note,
                None,
                None,
                vec![],
            );
            let minted = ordinary
                .create_version(pubky_social_specs::Root::Pub, &owner, None)
                .unwrap();
            let ms = pubky_social_specs::validate_timestamp_id_format(&minted.id).unwrap() / 1000;
            expected_timestamps.push(ms);
            folder.put(
                &minted.path,
                serde_json::to_string(&ordinary).unwrap().as_bytes(),
            );
        }
        let min_ordinary_ms = *expected_timestamps.iter().min().unwrap();
        let old_place_ms = pubky_social_specs::validate_timestamp_id_format(old_id).unwrap() / 1000;

        // Budget of max_posts=3 inspects the 3 ordinary posts and stops before the older place post.
        let partial = scan_public_place_social_in(&folder, AUTHOR, 0, None, 3, None)
            .await
            .unwrap();
        assert!(partial.posts.is_empty());
        assert!(partial.posts_range_complete);
        assert!(!partial.posts_folder_ended);
        assert_eq!(partial.posts_oldest_ms, Some(min_ordinary_ms));
        assert!(old_place_ms < min_ordinary_ms);

        // Reading more than the total folders reaches the end of /posts/.
        let full = scan_public_place_social_in(&folder, AUTHOR, 0, None, 10, None)
            .await
            .unwrap();
        assert!(full.posts_range_complete);
        assert!(full.posts_folder_ended);
        assert_eq!(full.posts.len(), 1);
    }

    #[tokio::test]
    async fn tag_server_error_advances_cursor_and_reads_later_tags() {
        let folder = MemoryFolder {
            max_page: 100,
            ..Default::default()
        };
        let mut expected_labels = std::collections::HashSet::new();
        for i in 0..20 {
            let path = format!("/pub/social/v1/tags/{i:02}.json");
            if i == 2 {
                folder.put(&path, b"{}");
                folder.fail_read_with(&path, ReadFailure::Server(500));
            } else {
                let label = format!("tag-{i:02}");
                let tag =
                    build_tag(AUTHOR.into(), "geo:47.375,8.542".into(), label.clone()).unwrap();
                folder.put(&path, tag.json.as_bytes());
                expected_labels.insert(label);
            }
        }

        // First paged scan (max_tags = 10) hits 02.json's 500 in chunk 1 (00..07), reads chunk 2
        // (08..09), and advances the cursor past 02.json to 09.json.
        let first = scan_public_place_social_in(&folder, AUTHOR, 10, None, 0, None)
            .await
            .unwrap();
        assert_eq!(first.tags.len(), 9);
        assert!(!first.tags_complete);
        assert_eq!(
            first.tags_next_cursor.as_deref(),
            Some(format!("pubky://{AUTHOR}/pub/social/v1/tags/09.json").as_str()),
        );

        let second =
            scan_public_place_social_in(&folder, AUTHOR, 50, first.tags_next_cursor, 0, None)
                .await
                .unwrap();
        assert_eq!(second.tags.len(), 10);
        assert!(second.tags_complete);
        assert_eq!(second.tags_next_cursor, None);

        let combined: std::collections::HashSet<_> = first
            .tags
            .iter()
            .chain(second.tags.iter())
            .map(|t| t.label.clone())
            .collect();
        assert_eq!(combined, expected_labels);

        // Full single-pass scan skips 02.json, returns all 19 readable tags, and reaches the end.
        let full = scan_public_place_social_in(&folder, AUTHOR, 50, None, 0, None)
            .await
            .unwrap();
        assert_eq!(full.tags.len(), 19);
        assert!(!full.tags_complete);
        assert_eq!(full.tags_next_cursor, None);
        let full_labels: std::collections::HashSet<_> =
            full.tags.iter().map(|t| t.label.clone()).collect();
        assert_eq!(full_labels, expected_labels);

        // If a later chunk hits a retryable network error after chunk 1 already skipped 02.json,
        // the cursor still stays past chunk 1 (07.json) so the next scan does not stall at 02.json.
        folder.fail_read_with("/pub/social/v1/tags/10.json", ReadFailure::Network);
        let partial = scan_public_place_social_in(&folder, AUTHOR, 50, None, 0, None)
            .await
            .unwrap();
        assert!(!partial.tags_complete);
        assert_eq!(
            partial.tags_next_cursor.as_deref(),
            Some(format!("pubky://{AUTHOR}/pub/social/v1/tags/07.json").as_str()),
        );
        let partial_labels: std::collections::HashSet<_> =
            partial.tags.iter().map(|t| t.label.as_str()).collect();
        assert!(partial_labels.contains("tag-08"));
        assert!(partial_labels.contains("tag-15"));
        assert!(!partial_labels.contains("tag-16"));
    }

    #[tokio::test]
    async fn tag_network_or_rate_limit_error_keeps_cursor_before_failed_chunk() {
        for failure in [ReadFailure::Network, ReadFailure::RateLimited] {
            let folder = MemoryFolder {
                max_page: 100,
                ..Default::default()
            };
            for i in 0..20 {
                let path = format!("/pub/social/v1/tags/{i:02}.json");
                if i == 10 {
                    folder.put(&path, b"{}");
                    folder.fail_read_with(&path, failure.clone());
                } else {
                    let tag = build_tag(
                        AUTHOR.into(),
                        "geo:47.375,8.542".into(),
                        format!("t-{i:02}"),
                    )
                    .unwrap();
                    folder.put(&path, tag.json.as_bytes());
                }
            }

            let scan = scan_public_place_social_in(&folder, AUTHOR, 50, None, 0, None)
                .await
                .unwrap();
            assert!(!scan.tags_complete);
            assert_eq!(
                scan.tags_next_cursor.as_deref(),
                Some(format!("pubky://{AUTHOR}/pub/social/v1/tags/07.json").as_str()),
            );
            let labels: std::collections::HashSet<_> =
                scan.tags.iter().map(|t| t.label.as_str()).collect();
            assert_eq!(labels.len(), 15);
            assert!(labels.contains("t-00"));
            assert!(labels.contains("t-15"));
            assert!(!labels.contains("t-16"));
        }
    }

    #[tokio::test]
    async fn all_reads_failing_with_server_error_returns_error() {
        for trailing_empty_cursor in [false, true] {
            let folder = MemoryFolder {
                max_page: 100,
                trailing_empty_cursor,
                ..Default::default()
            };
            folder.put("/pub/social/v1/profile.json", b"{}");
            folder.fail_read_with("/pub/social/v1/profile.json", ReadFailure::Server(500));
            folder.put("/pub/social/v1/tags/00.json", b"{}");
            folder.fail_read_with("/pub/social/v1/tags/00.json", ReadFailure::Server(500));
            let post_id = "0034A00000010";
            let post_path = format!("/pub/social/v1/posts/{post_id}/{post_id}.json");
            folder.put(&post_path, b"{}");
            folder.fail_read_with(&post_path, ReadFailure::Server(500));

            let err = scan_public_place_social_in(&folder, AUTHOR, 50, None, 10, None)
                .await
                .unwrap_err();
            assert!(matches!(err, CoreError::Server { status: 500, .. }));
        }
    }

    #[tokio::test]
    async fn trailing_empty_page_after_tag_file_error_stays_incomplete() {
        let folder = MemoryFolder {
            max_page: 100,
            trailing_empty_cursor: true,
            ..Default::default()
        };
        let t0 = build_tag(AUTHOR.into(), "geo:47.375,8.542".into(), "kept-zero".into()).unwrap();
        let t2 = build_tag(AUTHOR.into(), "geo:47.375,8.542".into(), "kept-two".into()).unwrap();
        folder.put("/pub/social/v1/tags/00.json", t0.json.as_bytes());
        folder.put("/pub/social/v1/tags/01.json", b"{}");
        folder.fail_read_with("/pub/social/v1/tags/01.json", ReadFailure::Auth);
        folder.put("/pub/social/v1/tags/02.json", t2.json.as_bytes());

        let scan = scan_public_place_social_in(&folder, AUTHOR, 50, None, 0, None)
            .await
            .unwrap();
        assert!(!scan.tags_complete);
        assert_eq!(scan.tags_next_cursor, None);
        let labels: std::collections::HashSet<_> =
            scan.tags.iter().map(|t| t.label.as_str()).collect();
        assert_eq!(labels, ["kept-zero", "kept-two"].into_iter().collect());
    }

    #[tokio::test]
    async fn post_server_error_keeps_older_posts_while_network_error_stops() {
        let folder = MemoryFolder {
            max_page: 100,
            ..Default::default()
        };
        let mut post_paths = Vec::new();
        for idx in 0..12u64 {
            let id = format!("0034A00000{idx:02}0");
            let post = PubkySocialPost::new(
                format!("Place review {idx}"),
                PubkySocialPostKind::Note,
                Some("geo:47.375,8.542".into()),
                None,
                vec![],
            );
            let path = format!("/pub/social/v1/posts/{id}/{id}.json");
            let _ = pubky_social_specs::validate_timestamp_id_format(&id).unwrap();
            folder.put(&path, serde_json::to_string(&post).unwrap().as_bytes());
            post_paths.push(path);
        }
        // Newest-first list puts post_paths[10] (second newest) in chunk 1.
        let bad_post = &post_paths[10];
        folder.fail_read_with(bad_post, ReadFailure::Server(500));

        let scan = scan_public_place_social_in(&folder, AUTHOR, 0, None, 20, None)
            .await
            .unwrap();
        assert!(!scan.posts_range_complete);
        assert!(!scan.posts_folder_ended);
        assert_eq!(scan.posts.len(), 11);

        folder.fail_read_with(bad_post, ReadFailure::Network);
        let net_scan = scan_public_place_social_in(&folder, AUTHOR, 0, None, 20, None)
            .await
            .unwrap();
        assert!(!net_scan.posts_range_complete);
        assert!(!net_scan.posts_folder_ended);
        assert_eq!(net_scan.posts.len(), 7);
    }

    #[tokio::test]
    async fn profile_server_error_tries_fallback_path() {
        let folder = MemoryFolder::default();
        folder.put("/pub/social/v1/profile.json", b"{}");
        folder.fail_read_with("/pub/social/v1/profile.json", ReadFailure::Server(500));
        folder.put("/pub/pubky.app/profile.json", br#"{"name":"Alice"}"#);

        let scan = scan_public_place_social_in(&folder, AUTHOR, 0, None, 0, None)
            .await
            .unwrap();
        assert_eq!(scan.name.as_deref(), Some("Alice"));
    }
}
