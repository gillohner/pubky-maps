//! Bounded direct reads of a followed user's public place tags, posts and profile from their
//! homeserver (used when Pinakes and Nexus cannot be reached).

use std::future::Future;

use pubky_social_specs::traits::Validatable;
use pubky_social_specs::{PUB_CTX, PubkySocialPost, PubkySocialPostKind, PubkySocialTag};
use tokio::task::JoinSet;

use crate::core::{ListOptions, ListPage, PubkyMapsCore, get_public_optional, list_public_dir};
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

/// One followed user's public place tags, posts, and optional profile name.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct PublicPlaceScan {
    pub user: String,
    pub name: Option<String>,
    pub tags: Vec<PublicPlaceTag>,
    /// Next listing cursor for `/pub/social/v1/tags/`, or `None` when the folder's end was reached.
    pub tags_next_cursor: Option<String>,
    pub posts: Vec<PublicPlacePost>,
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
        async move {
            match get_public_optional(self.pubky.clone(), uri, max_bytes).await {
                Ok(bytes) => Ok(bytes),
                // Oversized individual files are skipped rather than failing the user's whole scan.
                Err(CoreError::Validation { .. }) => Ok(None),
                Err(other) => Err(other),
            }
        }
    }
}

pub(crate) async fn scan_public_place_social_in<F: PublicSocialFolder>(
    folder: &F,
    user: &str,
    max_tags: u32,
    tags_cursor: Option<String>,
    max_posts: u32,
) -> Result<PublicPlaceScan, CoreError> {
    let max_tags = max_tags.min(MAX_PUBLIC_TAGS) as usize;
    let max_posts = max_posts.min(MAX_PUBLIC_POSTS) as usize;

    let (name, (tags, tags_next_cursor), posts) = tokio::try_join!(
        read_profile_name(folder),
        read_public_tags(folder, max_tags, tags_cursor),
        read_public_posts(folder, user, max_posts),
    )?;

    Ok(PublicPlaceScan {
        user: user.to_string(),
        name,
        tags,
        tags_next_cursor,
        posts,
    })
}

async fn read_profile_name<F: PublicSocialFolder>(folder: &F) -> Result<Option<String>, CoreError> {
    for path in PROFILE_PATHS {
        let Some(bytes) = folder.read(path, MAX_PROFILE_BYTES).await? else {
            continue;
        };
        let Ok(value) = serde_json::from_slice::<serde_json::Value>(&bytes) else {
            return Ok(None);
        };
        let name = value
            .get("name")
            .and_then(|v| v.as_str())
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(str::to_string);
        return Ok(name);
    }
    Ok(None)
}

async fn read_public_tags<F: PublicSocialFolder>(
    folder: &F,
    limit: usize,
    cursor: Option<String>,
) -> Result<(Vec<PublicPlaceTag>, Option<String>), CoreError> {
    if limit == 0 {
        return Ok((Vec::new(), cursor));
    }
    let mut paths = Vec::new();
    let mut options = ListOptions {
        cursor,
        limit: limit.min(100) as u16,
        reverse: false,
        shallow: false,
    };
    let mut next_cursor = None;
    for _ in 0..MAX_LIST_PAGES {
        let remaining = limit - paths.len();
        options.limit = remaining.min(100) as u16;
        let page = match folder.list(TAGS_DIR, &options).await {
            Ok(page) => page,
            Err(CoreError::NotFound { .. }) => {
                next_cursor = None;
                break;
            }
            Err(other) => return Err(other),
        };
        if page.entries.is_empty() {
            next_cursor = None;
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
        next_cursor = if truncated_page {
            taken.last().map(|(_, uri)| uri.clone())
        } else {
            page.next_cursor
        };
        paths.extend(
            taken
                .into_iter()
                .map(|(path, _)| path)
                .filter(|path| path.ends_with(".json")),
        );
        if paths.len() >= limit || next_cursor.is_none() {
            break;
        }
        options.cursor = next_cursor.clone();
    }

    let mut tags = Vec::new();
    for chunk in paths.chunks(PARALLEL_READS) {
        let mut reads = JoinSet::new();
        for (index, path) in chunk.iter().enumerate() {
            let folder = folder.clone();
            let path = path.clone();
            reads.spawn(async move {
                let bytes = folder.read(&path, MAX_TAG_BYTES).await?;
                Ok::<_, CoreError>((index, bytes))
            });
        }
        let mut done = Vec::with_capacity(chunk.len());
        while let Some(joined) = reads.join_next().await {
            done.push(joined.map_err(|_| CoreError::internal("a public tag read panicked"))??);
        }
        done.sort_by_key(|(index, _)| *index);
        for (_, bytes) in done {
            if let Some(bytes) = bytes
                && let Some(tag) = parse_public_tag(&bytes)
            {
                tags.push(tag);
            }
        }
    }
    Ok((tags, next_cursor))
}

fn parse_public_tag(bytes: &[u8]) -> Option<PublicPlaceTag> {
    let tag: PubkySocialTag = serde_json::from_slice(bytes).ok()?;
    if tag.validate(None, &PUB_CTX).is_err() || !may_be_map_place(&tag.uri) {
        return None;
    }
    let place = normalize_place_uri(tag.uri).ok()?;
    let created_at_ms = tag.created_at / 1000;
    Some(PublicPlaceTag {
        place,
        label: tag.label,
        created_at_ms,
    })
}

async fn read_public_posts<F: PublicSocialFolder>(
    folder: &F,
    author: &str,
    limit: usize,
) -> Result<Vec<PublicPlacePost>, CoreError> {
    if limit == 0 {
        return Ok(Vec::new());
    }
    let mut ids = Vec::new();
    let mut options = ListOptions {
        cursor: None,
        limit: 100,
        reverse: true,
        shallow: true,
    };
    for _ in 0..MAX_LIST_PAGES {
        let page = match folder.list(POSTS_DIR, &options).await {
            Ok(page) => page,
            Err(CoreError::NotFound { .. }) => break,
            Err(other) => return Err(other),
        };
        if page.entries.is_empty() {
            break;
        }
        for entry in page.entries {
            if let Some(id) = post_folder_id(pubky_social_specs::Root::Pub, &entry.path)
                && !ids.contains(&id)
            {
                ids.push(id);
            }
        }
        if ids.len() >= limit || page.next_cursor.is_none() {
            break;
        }
        options.cursor = page.next_cursor;
    }
    ids.truncate(limit);

    let mut posts = Vec::new();
    for chunk in ids.chunks(PARALLEL_READS) {
        let mut reads = JoinSet::new();
        for (index, id) in chunk.iter().enumerate() {
            let folder = folder.clone();
            let id = id.clone();
            let author = author.to_string();
            reads.spawn(async move {
                let post = read_newest_place_post(&folder, &author, &id).await?;
                Ok::<_, CoreError>((index, post))
            });
        }
        let mut done = Vec::with_capacity(chunk.len());
        while let Some(joined) = reads.join_next().await {
            done.push(joined.map_err(|_| CoreError::internal("a public post read panicked"))??);
        }
        done.sort_by_key(|(index, _)| *index);
        for (_, post) in done {
            if let Some(post) = post {
                posts.push(post);
            }
        }
    }
    Ok(posts)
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
            scan_public_place_social_in(&folder, &user, max_tags, tags_cursor, max_posts).await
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

    #[derive(Clone, Default)]
    struct MemoryFolder {
        files: Arc<Mutex<HashMap<String, Vec<u8>>>>,
    }

    impl MemoryFolder {
        fn put(&self, path: &str, body: &[u8]) {
            self.files
                .lock()
                .unwrap()
                .insert(path.to_string(), body.to_vec());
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
            async move {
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
                let start = options
                    .cursor
                    .as_ref()
                    .and_then(|c| entries.iter().position(|e| e == c).map(|i| i + 1))
                    .unwrap_or(0);
                let page: Vec<String> = entries
                    .into_iter()
                    .skip(start)
                    .take(options.limit.min(3) as usize)
                    .collect();
                Ok(ListPage {
                    next_cursor: page.last().cloned(),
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
            let bytes = self.files.lock().unwrap().get(path).cloned();
            async move {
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
        // Non-place pubky.app target is excluded.
        let other_tag = PubkySocialTag::new(
            format!("pubky://{AUTHOR}/pub/pubky.app/posts/0034A0000001"),
            "meme".into(),
        );
        folder.put(
            "/pub/social/v1/tags/0000other.json",
            serde_json::to_string(&other_tag).unwrap().as_bytes(),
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

        let scan = scan_public_place_social_in(&folder, AUTHOR, 50, None, 50)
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
        let empty = scan_public_place_social_in(&folder, AUTHOR, 10, None, 10)
            .await
            .unwrap();
        assert_eq!(empty.name, None);
        assert!(empty.tags.is_empty());
        assert_eq!(empty.tags_next_cursor, None);
        assert!(empty.posts.is_empty());

        // Oversized tag is skipped without failing.
        folder.put(
            "/pub/social/v1/tags/big.json",
            &vec![b'x'; MAX_TAG_BYTES + 1],
        );
        let t1 = build_tag(AUTHOR.into(), "geo:1,2".into(), "one".into()).unwrap();
        let t2 = build_tag(AUTHOR.into(), "geo:1,3".into(), "two".into()).unwrap();
        folder.put(&t1.path, t1.json.as_bytes());
        folder.put(&t2.path, t2.json.as_bytes());

        let first = scan_public_place_social_in(&folder, AUTHOR, 1, None, 0)
            .await
            .unwrap();
        assert!(first.tags.len() <= 1);
        assert!(first.posts.is_empty());
        assert!(first.tags_next_cursor.is_some());

        let second = scan_public_place_social_in(&folder, AUTHOR, 10, first.tags_next_cursor, 0)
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

        let scan = scan_public_place_social_in(&folder, AUTHOR, 10, None, 10)
            .await
            .unwrap();
        assert_eq!(scan.posts.len(), 1);
        assert_eq!(scan.posts[0].content, "Edited review");
    }
}
