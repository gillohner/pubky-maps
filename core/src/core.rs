//! `PubkyMapsCore`: the one object the app holds.

use std::future::Future;
use std::sync::{Arc, Mutex, MutexGuard};

use pubky::{Pubky, PubkyResource, PubkySession, PublicKey, SessionStorage};
use pubky_social_specs::traits::HasIdPath;
use pubky_social_specs::{PubkySocialBookmark, PubkySocialTag, Root, social_path};
use tokio::runtime::{Handle, Runtime};

use crate::auth::{AuthRequest, FlowSpec};
use crate::config::{CoreConfig, build_client, link_client};
use crate::error::{CoreError, redact};
use crate::objects::{
    self, BuiltFile, BuiltObject, CollectionEdit, CollectionItem, PhotoAttachment,
    bookmark_filename_of, bookmark_needs_body, bookmark_object, bookmark_target_of, merge_bookmark,
    merge_tag, post_folder_id, post_version_of, post_versions_dir, root_of, tag_object,
};
use crate::place::may_be_map_place;
use crate::secret::SecretValue;
use crate::signin::{Outcome, SignInEvent, SignIns};

/// Page size when the caller gives none, and the largest one accepted.
const DEFAULT_LIST_LIMIT: u16 = 100;
const MAX_LIST_LIMIT: u16 = 1000;

/// Largest file [`PubkyMapsCore::get`] buffers (matches the `pubky` SDK's 4 MiB reply limit).
const MAX_OWN_FILE_BYTES: usize = 4 * 1024 * 1024;
/// Largest public file [`PubkyMapsCore::public_get`] buffers.
const MAX_PUBLIC_FILE_BYTES: usize = 1024 * 1024;
/// Largest own social JSON object (tag, bookmark, collection post) read before editing or listing.
const MAX_OWN_SOCIAL_BYTES: usize = 256 * 1024;

/// The signed-in user's session as the app shows it.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct SessionInfo {
    /// The user's public key, z-base-32 (52 characters).
    pub public_key: String,
    /// The user's homeserver key, z-base-32.
    pub homeserver: Option<String>,
    /// The client id the grant was issued to.
    pub client_id: Option<String>,
    /// Granted capabilities as `scope:actions`. Ring may grant fewer than requested.
    pub capabilities: Vec<String>,
    /// Grant id, as listed in Ring's session list.
    pub grant_id: Option<String>,
    /// When the grant expires, Unix seconds.
    pub grant_expires_at: Option<u64>,
}

/// A finished sign-in: store `secret` (Android Keystore-backed) to restore the session later.
#[derive(Debug, uniffi::Record)]
pub struct SignedIn {
    pub info: SessionInfo,
    /// The grant credential. A bearer secret: never log it.
    pub secret: Arc<SecretValue>,
}

/// Listing options. `cursor` is the `next_cursor` of the previous page.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ListOptions {
    #[uniffi(default = None)]
    pub cursor: Option<String>,
    /// Page size, 1 to 1000. 0 means the default of 100.
    #[uniffi(default = 100)]
    pub limit: u16,
    /// Reverse path order (newest first for timestamp-named files).
    #[uniffi(default = false)]
    pub reverse: bool,
    /// List only direct children; folders end with `/`.
    #[uniffi(default = false)]
    pub shallow: bool,
}

impl Default for ListOptions {
    fn default() -> Self {
        Self {
            cursor: None,
            limit: DEFAULT_LIST_LIMIT,
            reverse: false,
            shallow: false,
        }
    }
}

/// One listed file.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ListEntry {
    /// `pubky://<owner>/<path>`.
    pub uri: String,
    /// The absolute path, e.g. `/pub/social/v1/tags/X.json`.
    pub path: String,
}

/// One page of a listing. `next_cursor` is `None` on the last page.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ListPage {
    pub entries: Vec<ListEntry>,
    pub next_cursor: Option<String>,
}

/// A photo post and the file it attaches.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct PhotoPost {
    pub file: BuiltFile,
    pub post: BuiltObject,
}

/// One photo prepared to attach to an `image` post.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct NewPhoto {
    pub image: Vec<u8>,
    pub mime_type: String,
    pub alt: Option<String>,
}

/// Files uploaded and the single `image` post that attaches them.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct PhotoPosts {
    pub files: Vec<BuiltFile>,
    pub post: BuiltObject,
}

/// One of the signed-in user's lists, as its newest version on the homeserver says.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct OwnCollection {
    /// The post id (a timestamp id).
    pub id: String,
    /// The newest version's id.
    pub edit_id: String,
    /// The versionless reference, `pubky://<me>/{pub|priv}/social/v1/posts/{id}`.
    pub uri: String,
    /// True for a list under `/priv` (not public).
    pub private: bool,
    pub name: String,
    pub description: Option<String>,
    pub cover_image: Option<String>,
    /// Its items that can be places on a map, in the list's order.
    pub items: Vec<CollectionItem>,
    /// How many of its items are not places (another app's posts or profiles: the folders are
    /// shared with pubky.app). They are not in `items`, and an edit keeps them in the list.
    pub other_items: u32,
}

/// One of the signed-in user's `note` or `image` posts about a place, as its newest version holds it.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ScannedPost {
    /// The post id (a timestamp id).
    pub id: String,
    /// The newest version's id.
    pub edit_id: String,
    /// The versionless reference, `pubky://<me>/pub/social/v1/posts/{id}`.
    pub uri: String,
    /// Normalized place URI (`parent` or `embed`).
    pub place: String,
    /// `"note"` or `"image"`.
    pub kind: String,
    /// Post text or photo caption.
    pub content: String,
    /// Creation time decoded from the post's `TimestampId` (epoch ms), 0 when unreadable.
    pub at: i64,
    /// Attached file URIs (`pubky://...`), empty for `note` posts.
    pub attachments: Vec<String>,
    /// Optional alt text per attached file URI, in the same order as `attachments`.
    pub attachment_alts: Vec<Option<String>>,
}

/// One of the signed-in user's social `rating` posts about a place, as its newest version holds it.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ScannedRating {
    /// The post id (a timestamp id).
    pub id: String,
    /// The newest version's id.
    pub edit_id: String,
    /// The versionless reference, `pubky://<me>/pub/social/v1/posts/{id}`.
    pub uri: String,
    /// Normalized place URI (`parent`).
    pub place: String,
    /// Half-star rating (`1..=10`).
    pub rating: u8,
    /// Optional rating text.
    pub text: Option<String>,
    /// Creation time decoded from the post's `TimestampId` (epoch ms).
    pub at: i64,
}

/// The lists, place posts and place ratings found among the user's posts in one root.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct CollectionScan {
    /// Newest first.
    pub collections: Vec<OwnCollection>,
    /// Public `note` and `image` posts about places, newest first.
    pub posts: Vec<ScannedPost>,
    /// Public social `rating` posts about places, newest first.
    pub ratings: Vec<ScannedRating>,
    /// Posts that were read and are neither lists, place posts nor place ratings. A post never
    /// changes its kind, so passing these back as `skip` saves reading them again.
    pub other_post_ids: Vec<String>,
    /// Posts whose folder could not be read now (a timeout, a busy homeserver): the app keeps
    /// what it knew of them, and the next scan reads them again.
    pub unread_post_ids: Vec<String>,
    /// True when the listing reached the end without stopping at the 2000-post cap.
    pub complete: bool,
    /// Oldest post id in the scanned batch, when any post folder was scanned; cached items older
    /// than this stay as last known when `complete` is false.
    pub oldest_scanned_id: Option<String>,
}

/// At most this many listing pages without a place are read by one `list_bookmarks` call
/// (2000 bookmarks of other apps at the default page size).
const MAX_SKIPPED_BOOKMARK_PAGES: usize = 20;

/// At most this many posts are looked at by one list scan.
const MAX_SCANNED_POSTS: usize = 2000;

/// Post folders read at the same time by a list scan.
const PARALLEL_POST_READS: usize = 6;

/// A saved place.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct SavedPlace {
    pub place: String,
    pub path: String,
}

/// One page of saved places.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct SavedPlacePage {
    pub places: Vec<SavedPlace>,
    pub next_cursor: Option<String>,
}

/// The installed session and a generation number bumped on every change, so a task that
/// looked at one session never removes or restores another.
#[derive(Default)]
struct SessionSlot {
    current: Option<PubkySession>,
    generation: u64,
}

pub(crate) struct Inner {
    pub(crate) pubky: Pubky,
    session: Mutex<SessionSlot>,
    sign_ins: Arc<SignIns>,
    /// Holds `revalidate_session` after the homeserver answered (tests).
    #[cfg(test)]
    revalidate_gate: Mutex<Option<Arc<crate::signin::ExchangeGate>>>,
}

/// The core's runtime. Dropped without waiting for its threads, so dropping the core (or a
/// cancelled `create`) never blocks the caller.
struct OwnedRuntime(Option<Runtime>);

impl Drop for OwnedRuntime {
    fn drop(&mut self) {
        if let Some(runtime) = self.0.take() {
            runtime.shutdown_background();
        }
    }
}

pub(crate) fn lock<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex
        .lock()
        .unwrap_or_else(std::sync::PoisonError::into_inner)
}

/// Aborts a spawned task when the caller stops waiting for it (a cancelled coroutine).
struct AbortOnDrop(tokio::task::AbortHandle);

impl Drop for AbortOnDrop {
    fn drop(&mut self) {
        self.0.abort();
    }
}

/// The Pubky Maps core. Build one per process with `create` from a [`CoreConfig`] and keep it.
///
/// All network calls are `suspend` functions in Kotlin. They run on a Tokio runtime owned
/// by this object, so any coroutine dispatcher can call them; cancelling the coroutine
/// cancels the work.
#[derive(uniffi::Object)]
pub struct PubkyMapsCore {
    handle: Handle,
    pub(crate) inner: Arc<Inner>,
    /// Plain HTTPS client for map links: short-link hops and Pinakes lookups (no redirects).
    pub(crate) links: reqwest::Client,
    /// Last field: shut down after everything else is dropped.
    _runtime: OwnedRuntime,
}

impl Drop for PubkyMapsCore {
    fn drop(&mut self) {
        self.inner.sign_ins.cancel();
    }
}

impl Inner {
    pub(crate) fn session(&self) -> Result<PubkySession, CoreError> {
        lock(&self.session)
            .current
            .clone()
            .ok_or(CoreError::NotSignedIn)
    }

    fn current_session(&self) -> Option<PubkySession> {
        lock(&self.session).current.clone()
    }

    /// Installs (or with `None` drops) the session.
    fn set_session(&self, session: Option<PubkySession>) {
        let mut slot = lock(&self.session);
        slot.current = session;
        slot.generation += 1;
    }

    /// The session and the generation it was installed in.
    fn session_with_generation(&self) -> Option<(PubkySession, u64)> {
        let slot = lock(&self.session);
        slot.current
            .clone()
            .map(|session| (session, slot.generation))
    }

    /// Takes the session out; returns it with the generation after taking.
    fn take_session(&self) -> Option<(PubkySession, u64)> {
        let mut slot = lock(&self.session);
        let session = slot.current.take()?;
        slot.generation += 1;
        Some((session, slot.generation))
    }

    /// Drops the session if nothing changed since `generation`.
    fn drop_session_if(&self, generation: u64) {
        let mut slot = lock(&self.session);
        if slot.generation == generation {
            slot.current = None;
            slot.generation += 1;
        }
    }

    /// Puts a session back if nothing changed since `generation`.
    fn put_back_if(&self, session: PubkySession, generation: u64) {
        let mut slot = lock(&self.session);
        if slot.generation == generation {
            slot.current = Some(session);
            slot.generation += 1;
        }
    }

    /// Hands a sign-in result out: only now does its session become the core's session.
    fn hand_out(&self, outcome: Outcome) -> SignInEvent {
        match outcome {
            Outcome::Waiting => SignInEvent::Waiting,
            Outcome::RelayChanged(request) => SignInEvent::RelayChanged { request },
            Outcome::Finished(done) => {
                let done = *done;
                self.set_session(Some(done.session));
                SignInEvent::SignedIn {
                    result: done.result,
                }
            }
        }
    }
}

async fn session_info(session: &PubkySession) -> SessionInfo {
    let info = session.info();
    let mut out = SessionInfo {
        public_key: info.public_key().z32(),
        homeserver: None,
        client_id: None,
        capabilities: info
            .capabilities()
            .iter()
            .map(ToString::to_string)
            .collect(),
        grant_id: None,
        grant_expires_at: None,
    };
    if let Some(grant) = session.as_grant() {
        let grant_info = grant.session_info().await;
        out.homeserver = Some(grant_info.homeserver.z32());
        out.client_id = Some(grant_info.client_id.to_string());
        out.capabilities = grant_info
            .capabilities
            .iter()
            .map(ToString::to_string)
            .collect();
        out.grant_id = Some(grant_info.grant_id.to_string());
        out.grant_expires_at = Some(grant_info.grant_expires_at);
    }
    out
}

pub(crate) async fn signed_in(session: &PubkySession) -> Result<SignedIn, CoreError> {
    let grant = session
        .as_grant()
        .ok_or_else(|| CoreError::internal("sign-in did not produce a grant session"))?;
    let secret = grant
        .export_local_secret()
        .await
        .ok_or_else(|| CoreError::internal("the session key cannot be exported"))?;
    Ok(SignedIn {
        info: session_info(session).await,
        secret: SecretValue::wrap(secret),
    })
}

/// A path in the signed-in user's own storage.
fn own_path(path: &str) -> Result<String, CoreError> {
    let path = path.trim();
    let path = if path.starts_with('/') {
        path.to_string()
    } else {
        format!("/{path}")
    };
    if !(path.starts_with("/pub/") || path.starts_with("/priv/")) {
        return Err(CoreError::validation(format!(
            "paths start with /pub/ or /priv/: {path}"
        )));
    }
    Ok(path)
}

/// A public `pubky://` address of another user's data.
fn public_address(uri: &str) -> Result<PubkyResource, CoreError> {
    let resource: PubkyResource = uri.trim().parse()?;
    if !resource.path.as_str().starts_with("/pub/") {
        return Err(CoreError::validation(format!(
            "only /pub/ data of other users is readable: {uri}"
        )));
    }
    Ok(resource)
}

fn body_error(error: impl std::fmt::Display) -> CoreError {
    CoreError::Network {
        reason: redact(&format!("reading the response failed: {error}")),
    }
}

/// Reads a response body up to `max_bytes`. A response whose `Content-Length` or streamed
/// chunks exceed `max_bytes` is refused (`Validation`) without buffering past `max_bytes`.
pub(crate) async fn read_body_limited(
    mut response: reqwest::Response,
    max_bytes: usize,
) -> Result<Vec<u8>, CoreError> {
    if response
        .content_length()
        .is_some_and(|length| length > max_bytes as u64)
    {
        return Err(CoreError::validation(format!(
            "the file is larger than {max_bytes} bytes"
        )));
    }
    let reserve = response
        .content_length()
        .and_then(|length| usize::try_from(length).ok())
        .map_or(0, |length| length.min(64 * 1024));
    let mut body = Vec::with_capacity(reserve);
    while let Some(chunk) = response.chunk().await.map_err(body_error)? {
        if chunk.len() > max_bytes - body.len() {
            return Err(CoreError::validation(format!(
                "the file is larger than {max_bytes} bytes"
            )));
        }
        body.extend_from_slice(&chunk);
    }
    Ok(body)
}

/// Maps an oversized-file `Validation` error to `Ok(None)` so one too-large file in a shared
/// folder is skipped instead of failing the whole listing or scan.
pub(crate) fn skip_oversized(
    result: Result<Option<Vec<u8>>, CoreError>,
) -> Result<Option<Vec<u8>>, CoreError> {
    match result {
        Ok(bytes) => Ok(bytes),
        Err(CoreError::Validation { .. }) => Ok(None),
        Err(other) => Err(other),
    }
}

/// The bytes at `path`, or `None` when nothing is stored there.
async fn get_optional(
    storage: &SessionStorage,
    path: &str,
    max_bytes: usize,
) -> Result<Option<Vec<u8>>, CoreError> {
    match storage.get(path).await {
        Ok(response) => read_body_limited(response, max_bytes).await.map(Some),
        Err(error) => match CoreError::from(error) {
            CoreError::NotFound { .. } => Ok(None),
            other => Err(other),
        },
    }
}

/// A DELETE that treats "already gone" as done.
async fn delete_idempotent(storage: &SessionStorage, path: &str) -> Result<(), CoreError> {
    match storage.delete(path).await {
        Ok(_) => Ok(()),
        Err(error) => match CoreError::from(error) {
            CoreError::NotFound { .. } => Ok(()),
            other => Err(other),
        },
    }
}

fn page_limit(options: &ListOptions) -> Result<u16, CoreError> {
    match options.limit {
        0 => Ok(DEFAULT_LIST_LIMIT),
        n if n <= MAX_LIST_LIMIT => Ok(n),
        _ => Err(CoreError::validation(format!(
            "page size must be at most {MAX_LIST_LIMIT}"
        ))),
    }
}

/// A page with a cursor after its last entry. Any non-empty page gets one, because the
/// homeserver may return fewer entries than asked for; the end is an empty page.
fn to_page(entries: Vec<PubkyResource>) -> ListPage {
    let next_cursor = entries.last().map(PubkyResource::to_pubky_url);
    ListPage {
        entries: entries
            .into_iter()
            .map(|entry| ListEntry {
                uri: entry.to_pubky_url(),
                path: entry.path.as_str().to_string(),
            })
            .collect(),
        next_cursor,
    }
}

async fn list_own(
    storage: &SessionStorage,
    dir: &str,
    options: &ListOptions,
) -> Result<ListPage, CoreError> {
    let limit = page_limit(options)?;
    let mut builder = storage
        .list(dir)?
        .limit(limit)
        .reverse(options.reverse)
        .shallow(options.shallow);
    if let Some(cursor) = &options.cursor {
        builder = builder.cursor(cursor);
    }
    Ok(to_page(builder.send().await?))
}

/// [`list_own`] on owned arguments, for tasks spawned on the core's runtime.
pub(crate) async fn list_own_dir(
    storage: SessionStorage,
    dir: String,
    options: ListOptions,
) -> Result<ListPage, CoreError> {
    list_own(&storage, &dir, &options).await
}

/// [`get_optional`] on owned arguments.
pub(crate) async fn get_optional_owned(
    storage: SessionStorage,
    path: String,
    max_bytes: usize,
) -> Result<Option<Vec<u8>>, CoreError> {
    get_optional(&storage, &path, max_bytes).await
}

/// [`delete_idempotent`] on owned arguments.
pub(crate) async fn delete_idempotent_owned(
    storage: SessionStorage,
    path: String,
) -> Result<(), CoreError> {
    delete_idempotent(&storage, &path).await
}

/// One listing page of another user's public folder `dir` (`/pub/...`), as [`list_own`] for the
/// user's own.
pub(crate) async fn list_public_dir(
    pubky: Pubky,
    user: String,
    dir: String,
    options: ListOptions,
) -> Result<ListPage, CoreError> {
    let address = public_address(&format!("pubky://{user}{dir}"))?;
    let limit = page_limit(&options)?;
    let storage = pubky.public_storage();
    let mut builder = storage
        .list(address)?
        .limit(limit)
        .reverse(options.reverse)
        .shallow(options.shallow);
    if let Some(cursor) = &options.cursor {
        builder = builder.cursor(cursor);
    }
    Ok(to_page(builder.send().await?))
}

/// The bytes of another user's public file `pubky://<user>/pub/...`, `None` when it is gone; a
/// body over `max_bytes` is refused (`Validation`) without being read whole.
pub(crate) async fn get_public_optional(
    pubky: Pubky,
    uri: String,
    max_bytes: usize,
) -> Result<Option<Vec<u8>>, CoreError> {
    let address = public_address(&uri)?;
    match pubky.public_storage().get(address).await {
        Ok(response) => read_body_limited(response, max_bytes).await.map(Some),
        Err(error) => match CoreError::from(error) {
            CoreError::NotFound { .. } => Ok(None),
            other => Err(other),
        },
    }
}

/// The session's info with its granted capabilities.
pub(crate) async fn session_info_of(session: &PubkySession) -> SessionInfo {
    session_info(session).await
}

/// The place a stored bookmark points at, `None` when it is not a valid bookmark or its
/// target cannot be a place on a map ([`may_be_map_place`]). `body` is needed only for the
/// `~` form.
fn saved_map_place(filename: &str, body: Option<&[u8]>) -> Option<String> {
    bookmark_target_of(filename, body)
        .ok()
        .filter(|target| may_be_map_place(target))
}

/// Where `list_bookmarks` reads the bookmark folder from: the homeserver, or a fake in tests.
trait BookmarkFolder {
    /// One listing page.
    fn list(
        &self,
        options: &ListOptions,
    ) -> impl Future<Output = Result<ListPage, CoreError>> + Send;
    /// The body of the file at `path`, `None` when it is gone.
    fn read(&self, path: &str) -> impl Future<Output = Result<Option<Vec<u8>>, CoreError>> + Send;
}

/// The signed-in user's bookmark folder on their homeserver.
struct OwnBookmarks {
    storage: SessionStorage,
    dir: String,
}

impl BookmarkFolder for OwnBookmarks {
    fn list(
        &self,
        options: &ListOptions,
    ) -> impl Future<Output = Result<ListPage, CoreError>> + Send {
        list_own(&self.storage, &self.dir, options)
    }

    fn read(&self, path: &str) -> impl Future<Output = Result<Option<Vec<u8>>, CoreError>> + Send {
        let storage = self.storage.clone();
        let path = path.to_string();
        async move { skip_oversized(get_optional(&storage, &path, MAX_OWN_SOCIAL_BYTES).await) }
    }
}

/// The saved places of one `list_bookmarks` call. A page without a place is followed by the
/// next one, up to [`MAX_SKIPPED_BOOKMARK_PAGES`]; after those the result is an empty page
/// whose `next_cursor` continues after the last page read, so places listed after many
/// other-app bookmarks are reached by the next call.
async fn saved_place_page(
    mut options: ListOptions,
    folder: &impl BookmarkFolder,
) -> Result<SavedPlacePage, CoreError> {
    let mut places = Vec::new();
    for _ in 0..MAX_SKIPPED_BOOKMARK_PAGES {
        let page = folder.list(&options).await?;
        for entry in page.entries {
            let Some(filename) = bookmark_filename_of(&entry.path) else {
                continue;
            };
            let body = if bookmark_needs_body(filename) {
                match folder.read(&entry.path).await? {
                    Some(body) => Some(body),
                    None => continue,
                }
            } else {
                None
            };
            if let Some(place) = saved_map_place(filename, body.as_deref()) {
                places.push(SavedPlace {
                    place,
                    path: entry.path,
                });
            }
        }
        if !places.is_empty() || page.next_cursor.is_none() {
            return Ok(SavedPlacePage {
                places,
                next_cursor: page.next_cursor,
            });
        }
        options.cursor = page.next_cursor;
    }
    // MAX_SKIPPED_BOOKMARK_PAGES pages without a place: an empty page that is not the end.
    Ok(SavedPlacePage {
        places,
        next_cursor: options.cursor,
    })
}

/// One folder's read: its newest version as `(editId, JSON)`, `None` when it has none.
type PostRead = Result<Option<(String, String)>, CoreError>;

struct ScannedPostIds {
    ids: Vec<String>,
    complete: bool,
    oldest_scanned_id: Option<String>,
}

/// Lists post folder ids under `root`, newest first, skipping `skip`, stopping at `max_scanned`.
async fn collect_post_ids_to_scan<F, Fut>(
    root: Root,
    skip: &std::collections::HashSet<String>,
    max_scanned: usize,
    mut list_page: F,
) -> Result<ScannedPostIds, CoreError>
where
    F: FnMut(ListOptions) -> Fut,
    Fut: Future<Output = Result<ListPage, CoreError>>,
{
    let mut ids = Vec::new();
    // Newest posts first, so a capped scan still finds the lists and posts made last.
    let mut options = ListOptions {
        shallow: true,
        reverse: true,
        ..ListOptions::default()
    };
    let complete = loop {
        let page = match list_page(options.clone()).await {
            Ok(page) => page,
            // Nothing was ever posted: the folder does not exist.
            Err(CoreError::NotFound { .. }) => break true,
            Err(other) => return Err(other),
        };
        if page.entries.is_empty() {
            break true;
        }
        ids.extend(
            page.entries
                .iter()
                .filter_map(|entry| post_folder_id(root, &entry.path))
                .filter(|id| !skip.contains(id)),
        );
        if ids.len() > max_scanned {
            ids.truncate(max_scanned);
            break false;
        }
        if page.next_cursor.is_none() {
            break true;
        }
        if ids.len() >= max_scanned {
            break false;
        }
        options.cursor = page.next_cursor;
    };
    let oldest_scanned_id = ids.iter().min().cloned();
    Ok(ScannedPostIds {
        ids,
        complete,
        oldest_scanned_id,
    })
}

/// The scan's result from each folder's read: lists, posts known not to be lists, and folders
/// whose read failed (`unread_post_ids`), so one slow or failing read does not cost the whole
/// scan and the next scan tries those again. A session that ended fails the scan.
fn collection_scan(
    root: Root,
    author: &str,
    private: bool,
    reads: Vec<(String, PostRead)>,
    complete: bool,
    oldest_scanned_id: Option<String>,
) -> Result<CollectionScan, CoreError> {
    let mut collections = Vec::new();
    let mut posts = Vec::new();
    let mut ratings = Vec::new();
    let mut other_post_ids = Vec::new();
    let mut unread_post_ids = Vec::new();
    for (id, read) in reads {
        let found = match read {
            Ok(found) => found,
            Err(error @ (CoreError::Auth { .. } | CoreError::NotSignedIn)) => return Err(error),
            Err(_) => {
                unread_post_ids.push(id);
                continue;
            }
        };
        let Some((edit_id, json)) = found else {
            continue;
        };
        match own_collection(root, author, id.clone(), edit_id.clone(), private, &json) {
            // Only another app's objects: not a list of places. Not a known non-list either,
            // as places can be added to it later.
            Some(list) if list.items.is_empty() && list.other_items > 0 => {}
            Some(list) => collections.push(list),
            None => {
                if root == Root::Pub
                    && let Some(post) = own_place_post(root, author, &id, edit_id.clone(), &json)
                {
                    posts.push(post);
                } else if root == Root::Pub
                    && let Some(rating) = crate::maps::rating_post_of(author, &id, &edit_id, &json)
                {
                    ratings.push(rating);
                } else if objects::post_kind_of(&json).is_some() {
                    other_post_ids.push(id);
                }
            }
        }
    }
    collections.sort_by(|a, b| b.id.cmp(&a.id));
    posts.sort_by(|a, b| b.id.cmp(&a.id));
    ratings.sort_by(|a, b| b.id.cmp(&a.id));
    other_post_ids.sort();
    unread_post_ids.sort();
    Ok(CollectionScan {
        collections,
        posts,
        ratings,
        other_post_ids,
        unread_post_ids,
        complete,
        oldest_scanned_id,
    })
}

fn own_place_post(
    root: Root,
    author: &str,
    id: &str,
    edit_id: String,
    json: &str,
) -> Option<ScannedPost> {
    let parsed = objects::place_post_of(id, json)?;
    Some(ScannedPost {
        uri: objects::post_uri_in(root, author, id),
        id: id.to_string(),
        edit_id,
        place: parsed.place,
        kind: parsed.kind,
        content: parsed.content,
        at: parsed.at,
        attachments: parsed.attachments,
        attachment_alts: parsed.attachment_alts,
    })
}

/// The list that version `edit_id` of post `id` holds, as the app shows it: only the items
/// that can be places on a map ([`may_be_map_place`]), the others counted. `None` when the
/// post is not a list.
fn own_collection(
    root: Root,
    author: &str,
    id: String,
    edit_id: String,
    private: bool,
    json: &str,
) -> Option<OwnCollection> {
    let content = objects::collection_of(json)?;
    let all = content.items.len();
    let items: Vec<CollectionItem> = content
        .items
        .into_iter()
        .filter(|item| may_be_map_place(&item.uri))
        .map(|item| CollectionItem {
            uri: item.uri,
            note: item.note,
        })
        .collect();
    Some(OwnCollection {
        uri: objects::post_uri_in(root, author, &id),
        id,
        edit_id,
        private,
        name: content.name,
        description: content.description,
        cover_image: content.cover_image,
        other_items: u32::try_from(all - items.len()).unwrap_or(u32::MAX),
        items,
    })
}

/// The newest version of post `id` under `root` as `(editId, JSON)`, `None` when the folder
/// holds no readable version.
async fn newest_post_version(storage: &SessionStorage, root: Root, id: &str) -> PostRead {
    let dir = post_versions_dir(root, id)?;
    let options = ListOptions {
        reverse: true,
        limit: 10,
        ..ListOptions::default()
    };
    let page = match list_own(storage, &dir, &options).await {
        Ok(page) => page,
        Err(CoreError::NotFound { .. }) => return Ok(None),
        Err(other) => return Err(other),
    };
    let Some((edit_id, path)) = page.entries.iter().find_map(|entry| {
        post_version_of(&entry.uri)
            .filter(|(post, _)| post == id)
            .map(|(_, edit)| (edit, entry.path.clone()))
    }) else {
        return Ok(None);
    };
    let Some(bytes) = skip_oversized(get_optional(storage, &path, MAX_OWN_SOCIAL_BYTES).await)?
    else {
        return Ok(None);
    };
    Ok(String::from_utf8(bytes).ok().map(|json| (edit_id, json)))
}

impl PubkyMapsCore {
    /// Runs `work` on the core's runtime and waits for it; dropping the wait aborts it.
    pub(crate) async fn run<T, F>(&self, work: F) -> Result<T, CoreError>
    where
        T: Send + 'static,
        F: Future<Output = Result<T, CoreError>> + Send + 'static,
    {
        let task = self.handle.spawn(work);
        let _abort = AbortOnDrop(task.abort_handle());
        match task.await {
            Ok(result) => result,
            Err(error) if error.is_cancelled() => Err(CoreError::Cancelled),
            Err(_) => Err(CoreError::internal("a core task panicked")),
        }
    }
}

#[uniffi::export]
impl PubkyMapsCore {
    /// Builds the core: its runtime, the HTTP client and the Pkarr resolver (DHT and relays
    /// as configured). A `suspend` factory in Kotlin (`PubkyMapsCore.create(config)`).
    ///
    /// The client is built on the core's own blocking thread, never on the caller's. With the
    /// DHT on, building it resolves the DHT bootstrap host names (the Mainline defaults, or
    /// `dht_bootstrap_nodes`): a few DNS lookups that can take seconds on a bad network, so
    /// the call can take that long, but it does not block the calling thread. No other
    /// network request is made.
    #[uniffi::constructor]
    pub async fn create(config: CoreConfig) -> Result<Arc<Self>, CoreError> {
        let config = config.validate()?;
        let runtime = tokio::runtime::Builder::new_multi_thread()
            .worker_threads(2)
            .thread_name("pubky-maps-core")
            .enable_all()
            .build()
            .map_err(|e| CoreError::internal(format!("runtime: {e}")))?;
        let handle = runtime.handle().clone();
        let runtime = OwnedRuntime(Some(runtime));
        let build_handle = handle.clone();
        let (client, links, config) = handle
            .spawn_blocking(move || {
                let _context = build_handle.enter();
                let links = link_client(config.request_timeout)?;
                build_client(&config).map(|client| (client, links, config))
            })
            .await
            .map_err(|_| CoreError::internal("building the core panicked"))??;
        let sign_ins = SignIns::new(client.clone(), config.auth_relay_urls)?;
        let inner = Arc::new(Inner {
            pubky: Pubky::with_client(client),
            session: Mutex::new(SessionSlot::default()),
            sign_ins: Arc::new(sign_ins),
            #[cfg(test)]
            revalidate_gate: Mutex::new(None),
        });
        Ok(Arc::new(Self {
            handle,
            inner,
            links,
            _runtime: runtime,
        }))
    }

    // --- Sign-in with Pubky Ring ----------------------------------------------------------

    /// Starts a sign-in on the first auth relay. Open `authorization_url()` (Ring handles
    /// `pubkyauth://`) or show it as a QR code, then `await_sign_in()`. A running sign-in is
    /// replaced; a result of an earlier one that was never collected is revoked.
    pub fn start_sign_in(&self) -> Result<Arc<AuthRequest>, CoreError> {
        self.start_sign_in_for(false)
    }

    /// `start_sign_in`, also asking for the typed posts' folder `/pub/maps/v1/posts/` when
    /// `typed_posts` (the app's experimental switch is on). `false` is `start_sign_in`.
    pub fn start_sign_in_for(&self, typed_posts: bool) -> Result<Arc<AuthRequest>, CoreError> {
        let _context = self.handle.enter();
        self.inner.sign_ins.start(FlowSpec::SignIn, typed_posts)
    }

    /// `start_sign_in_for`, approved by Pubky Passport in the browser instead of Ring: open
    /// `<passport origin>/authorize#d=<authorization_url(), URL-encoded once>` and
    /// `await_sign_in()` as for Ring. Its link has no return links (Passport refuses ones that
    /// are not HTTPS), so `for_passport()` is true and Passport never sends the user back.
    pub fn start_passport_sign_in(&self, typed_posts: bool) -> Result<Arc<AuthRequest>, CoreError> {
        let _context = self.handle.enter();
        self.inner
            .sign_ins
            .start(FlowSpec::PassportSignIn, typed_posts)
    }

    /// Starts a sign-up: Ring creates the account on `homeserver` (z-base-32 key), with an
    /// optional signup token, then signs in.
    pub fn start_sign_up(
        &self,
        homeserver: String,
        signup_token: Option<String>,
    ) -> Result<Arc<AuthRequest>, CoreError> {
        let homeserver = PublicKey::try_from(homeserver.trim())
            .map_err(|e| CoreError::validation(format!("homeserver key: {e}")))?
            .z32();
        let signup_token = signup_token
            .map(|t| t.trim().to_string())
            .filter(|t| !t.is_empty());
        let _context = self.handle.enter();
        self.inner.sign_ins.start(
            FlowSpec::SignUp {
                homeserver,
                signup_token,
            },
            false,
        )
    }

    /// Picks a sign-in up again after the process was killed, from the last stored
    /// `AuthRequest.pending_state()`. Useful while the relay still holds the approval (about
    /// 5 minutes after Ring sent it). Resuming the running sign-in, or one whose result is
    /// waiting to be collected, changes nothing.
    pub fn resume_sign_in(&self, state: Arc<SecretValue>) -> Result<Arc<AuthRequest>, CoreError> {
        let _context = self.handle.enter();
        self.inner.sign_ins.resume(state)
    }

    /// The running sign-in's request (after a relay change: the new one), if any.
    pub fn current_sign_in(&self) -> Option<Arc<AuthRequest>> {
        self.inner.sign_ins.current()
    }

    /// Whether a sign-in is running or finished without anyone collecting it yet.
    pub fn has_pending_sign_in(&self) -> bool {
        self.inner.sign_ins.has_pending()
    }

    /// Waits until Ring approves (`SignedIn`) or the sign-in moves to the next auth relay
    /// (`RelayChanged`: show the new link and call this again). Never returns `Waiting`.
    ///
    /// Errors: `Cancelled` after `cancel_sign_in` or when another sign-in was started;
    /// `Auth` once the link is 10 minutes old; `Network` "the sign-in relay is unreachable"
    /// when every configured relay failed. A relay is left after 4 failures in a row: a
    /// listener that gave up, or a failed probe (the core probes the relay when a listener
    /// starts and every 25 s). That is about 14 s for a refused or blocked relay and about a
    /// minute for one that never answers (each probe waits up to 10 s). Before a relay is
    /// left, its listener is checked once more, so an approval it already received is
    /// exchanged, not dropped. An approval that is still being acknowledged on the failing
    /// relay at that moment is lost, and the user approves the new link. Call it from one
    /// place at a time.
    ///
    /// Cancelling the calling coroutine is safe: an approval that already arrived is still
    /// exchanged, parked, and handed out by the next `await_sign_in`/`poll_sign_in`; the
    /// session is installed only then. One narrow case remains: the coroutine is cancelled
    /// in the moment between the hand-out and Kotlin receiving the value. The session is
    /// installed but the app never saw `SignedIn.secret`; `current_session_secret()` gives it
    /// again, so an app that finds `current_session()` set without a stored secret stores
    /// that. Android may block the network of a backgrounded app, so wait only while the app
    /// is on screen.
    pub async fn await_sign_in(&self) -> Result<SignInEvent, CoreError> {
        let inner = Arc::clone(&self.inner);
        self.run(async move {
            let outcome = Arc::clone(&inner.sign_ins).wait().await?;
            Ok(inner.hand_out(outcome))
        })
        .await
    }

    /// One check without waiting: `Waiting`, `RelayChanged` or `SignedIn`, like
    /// `await_sign_in`. Safe to call while an `await_sign_in` runs.
    pub async fn poll_sign_in(&self) -> Result<SignInEvent, CoreError> {
        let inner = Arc::clone(&self.inner);
        self.run(async move {
            let outcome = Arc::clone(&inner.sign_ins).poll_once().await?;
            Ok(inner.hand_out(outcome))
        })
        .await
    }

    /// Stops a running sign-in; a waiting `await_sign_in` ends with `Cancelled`. If the
    /// approval was already being exchanged, its result is parked for the next
    /// `await_sign_in`/`poll_sign_in` (or revoked by the next `start_sign_in`).
    pub fn cancel_sign_in(&self) {
        self.inner.sign_ins.cancel();
    }

    // --- Session ----------------------------------------------------------------------------

    /// Restores a session from the stored secret (needs the network: it mints a new token).
    /// `Auth` means the grant was revoked or expired: sign in again. `Network` means retry.
    pub async fn restore_session(
        &self,
        secret: Arc<SecretValue>,
    ) -> Result<SessionInfo, CoreError> {
        let inner = Arc::clone(&self.inner);
        self.run(async move {
            let session = inner
                .pubky
                .restore_session(secret.as_str())
                .await
                .map_err(|error| match CoreError::from(error) {
                    error @ (CoreError::Network { .. }
                    | CoreError::RateLimited { .. }
                    | CoreError::Server { .. }) => error,
                    CoreError::Auth { reason } | CoreError::Validation { reason } => {
                        CoreError::auth(format!("stored session cannot be restored: {reason}"))
                    }
                    other => other,
                })?;
            let info = session_info(&session).await;
            inner.set_session(Some(session));
            Ok(info)
        })
        .await
    }

    /// The signed-in session, if any. No network call.
    pub async fn current_session(&self) -> Option<SessionInfo> {
        let session = self.inner.current_session()?;
        self.run(async move { Ok(session_info(&session).await) })
            .await
            .ok()
    }

    /// The secret of the current session, as `SignedIn.secret` gave it: for an app that has a
    /// session but no stored secret (see `await_sign_in`). `None` when not signed in.
    pub async fn current_session_secret(&self) -> Option<Arc<SecretValue>> {
        let session = self.inner.current_session()?;
        self.run(async move {
            let secret = match session.as_grant() {
                Some(grant) => grant.export_local_secret().await,
                None => None,
            };
            Ok(secret.map(SecretValue::wrap))
        })
        .await
        .ok()
        .flatten()
    }

    /// Asks the homeserver whether the session is still valid. `None` when it expired or was
    /// revoked; the session is then dropped, unless another one was installed meanwhile.
    pub async fn revalidate_session(&self) -> Result<Option<SessionInfo>, CoreError> {
        let inner = Arc::clone(&self.inner);
        self.run(async move {
            let (session, generation) = inner
                .session_with_generation()
                .ok_or(CoreError::NotSignedIn)?;
            let valid = session.revalidate().await?.is_some();
            #[cfg(test)]
            {
                let gate = lock(&inner.revalidate_gate).clone();
                if let Some(gate) = gate {
                    gate.reached.notify_one();
                    gate.release.notified().await;
                }
            }
            if !valid {
                inner.drop_session_if(generation);
                return Ok(None);
            }
            Ok(Some(session_info(&session).await))
        })
        .await
    }

    /// Signs out and revokes this app's grant on the homeserver. When the revoke fails (for
    /// example offline) the session stays and the error is returned; `forget_session` then
    /// drops it locally.
    pub async fn sign_out(&self) -> Result<(), CoreError> {
        let inner = Arc::clone(&self.inner);
        self.run(async move {
            let Some((session, generation)) = inner.take_session() else {
                return Ok(());
            };
            // Not aborted with the caller: a half-done sign-out either revokes the grant or
            // puts the session back.
            tokio::spawn(async move {
                match session.signout().await {
                    Ok(()) => Ok(()),
                    Err((error, session)) => {
                        inner.put_back_if(session, generation);
                        Err(error.into())
                    }
                }
            })
            .await
            .unwrap_or_else(|_| Err(CoreError::internal("the sign-out task panicked")))
        })
        .await
    }

    /// Drops the session locally without contacting the homeserver.
    pub fn forget_session(&self) {
        self.inner.set_session(None);
    }

    // --- Own storage ------------------------------------------------------------------------

    /// Writes `body` at `path` (`/pub/...` or `/priv/...`) on the user's homeserver.
    pub async fn put(&self, path: String, body: Vec<u8>) -> Result<(), CoreError> {
        let inner = Arc::clone(&self.inner);
        self.run(async move {
            let path = own_path(&path)?;
            inner.session()?.storage().put(path.as_str(), body).await?;
            Ok(())
        })
        .await
    }

    /// Reads the file at `path`. `NotFound` when there is none.
    pub async fn get(&self, path: String) -> Result<Vec<u8>, CoreError> {
        let inner = Arc::clone(&self.inner);
        self.run(async move {
            let path = own_path(&path)?;
            let response = inner.session()?.storage().get(path.as_str()).await?;
            read_body_limited(response, MAX_OWN_FILE_BYTES).await
        })
        .await
    }

    /// Whether a file exists at `path`.
    pub async fn exists(&self, path: String) -> Result<bool, CoreError> {
        let inner = Arc::clone(&self.inner);
        self.run(async move {
            let path = own_path(&path)?;
            Ok(inner.session()?.storage().exists(path.as_str()).await?)
        })
        .await
    }

    /// Deletes the file at `path`; deleting a missing file succeeds.
    pub async fn delete(&self, path: String) -> Result<(), CoreError> {
        let inner = Arc::clone(&self.inner);
        self.run(async move {
            let path = own_path(&path)?;
            delete_idempotent(&inner.session()?.storage(), &path).await
        })
        .await
    }

    /// Lists a folder (`dir` ends with `/`), one page at a time.
    pub async fn list(&self, dir: String, options: ListOptions) -> Result<ListPage, CoreError> {
        let inner = Arc::clone(&self.inner);
        self.run(async move {
            let dir = own_path(&dir)?;
            list_own(&inner.session()?.storage(), &dir, &options).await
        })
        .await
    }

    // --- Other users' public data (no session) ------------------------------------------

    /// Reads a public file of any user: `pubky://<key>/pub/...`.
    pub async fn public_get(&self, uri: String) -> Result<Vec<u8>, CoreError> {
        let inner = Arc::clone(&self.inner);
        self.run(async move {
            let address = public_address(&uri)?;
            let response = inner.pubky.public_storage().get(address).await?;
            read_body_limited(response, MAX_PUBLIC_FILE_BYTES).await
        })
        .await
    }

    /// Reads a public file of any user (`pubky://<key>/pub/...`), refusing bodies over
    /// `max_bytes` (`Validation`) before reading the rest.
    pub async fn public_get_bounded(
        &self,
        uri: String,
        max_bytes: u64,
    ) -> Result<Vec<u8>, CoreError> {
        let limit = usize::try_from(max_bytes).unwrap_or(usize::MAX);
        let inner = Arc::clone(&self.inner);
        self.run(async move {
            let address = public_address(&uri)?;
            let response = inner.pubky.public_storage().get(address).await?;
            read_body_limited(response, limit).await
        })
        .await
    }

    /// Lists a public folder of any user: `pubky://<key>/pub/.../`.
    pub async fn public_list(
        &self,
        uri: String,
        options: ListOptions,
    ) -> Result<ListPage, CoreError> {
        let inner = Arc::clone(&self.inner);
        self.run(async move {
            let address = public_address(&uri)?;
            let limit = page_limit(&options)?;
            let storage = inner.pubky.public_storage();
            let mut builder = storage
                .list(address)?
                .limit(limit)
                .reverse(options.reverse)
                .shallow(options.shallow);
            if let Some(cursor) = &options.cursor {
                builder = builder.cursor(cursor);
            }
            Ok(to_page(builder.send().await?))
        })
        .await
    }

    // --- Social objects about places ------------------------------------------------------

    /// Tags a place. Reads the tag's address first and keeps unknown members of a stored
    /// copy; writes nothing when the same tag is already there.
    pub async fn tag_place(&self, place: String, label: String) -> Result<BuiltObject, CoreError> {
        let inner = Arc::clone(&self.inner);
        self.run(async move {
            let session = inner.session()?;
            let author = session.public_key().z32();
            let (tag, id) = tag_object(&place, &label)?;
            let path = PubkySocialTag::create_path(&id);
            let storage = session.storage();
            let existing = get_optional(&storage, &path, MAX_OWN_SOCIAL_BYTES).await?;
            let (built, write) = merge_tag(&author, tag, id, existing.as_deref())?;
            if write {
                storage.put(built.path.as_str(), built.json.clone()).await?;
            }
            Ok(built)
        })
        .await
    }

    /// Removes this user's tag `label` from a place.
    pub async fn untag_place(&self, place: String, label: String) -> Result<(), CoreError> {
        let inner = Arc::clone(&self.inner);
        self.run(async move {
            let session = inner.session()?;
            let (_, id) = tag_object(&place, &label)?;
            delete_idempotent(&session.storage(), &PubkySocialTag::create_path(&id)).await
        })
        .await
    }

    /// Posts a review: a `note` whose parent is the place.
    pub async fn post_review(&self, place: String, text: String) -> Result<BuiltObject, CoreError> {
        let inner = Arc::clone(&self.inner);
        self.run(async move {
            let session = inner.session()?;
            let built = objects::build_review(session.public_key().z32(), place, text)?;
            session
                .storage()
                .put(built.path.as_str(), built.json.clone())
                .await?;
            Ok(built)
        })
        .await
    }

    /// Uploads one or more photos (JPEG, PNG or WebP; EXIF already stripped) and posts them as a
    /// single `image` post embedding the place. Every file goes first; an identical file already
    /// uploaded is not sent again.
    pub async fn post_photos(
        &self,
        place: String,
        photos: Vec<NewPhoto>,
        caption: Option<String>,
    ) -> Result<PhotoPosts, CoreError> {
        let inner = Arc::clone(&self.inner);
        self.run(async move {
            let session = inner.session()?;
            let author = session.public_key().z32();
            let mut prepared = Vec::with_capacity(photos.len());
            let mut attachments = Vec::with_capacity(photos.len());
            for item in photos {
                let (file, bytes) = objects::photo_file(&author, item.image, &item.mime_type)?;
                attachments.push(objects::PhotoAttachment {
                    file_uri: file.uri.clone(),
                    alt: item.alt,
                });
                prepared.push((file, bytes));
            }
            let post = objects::build_photo_post(author, place, attachments, caption)?;
            let storage = session.storage();
            let mut files = Vec::with_capacity(prepared.len());
            for (file, bytes) in prepared {
                if !storage.exists(file.path.as_str()).await? {
                    storage.put(file.path.as_str(), bytes).await?;
                }
                files.push(file);
            }
            storage.put(post.path.as_str(), post.json.clone()).await?;
            Ok(PhotoPosts { files, post })
        })
        .await
    }

    /// Uploads a photo (JPEG, PNG or WebP; EXIF already stripped) and posts it as an
    /// `image` post embedding the place. The file goes first; an identical file already
    /// uploaded is not sent again.
    pub async fn post_photo(
        &self,
        place: String,
        image: Vec<u8>,
        mime_type: String,
        alt: Option<String>,
        caption: Option<String>,
    ) -> Result<PhotoPost, CoreError> {
        let res = self
            .post_photos(
                place,
                vec![NewPhoto {
                    image,
                    mime_type,
                    alt,
                }],
                caption,
            )
            .await?;
        let file = res
            .files
            .into_iter()
            .next()
            .ok_or_else(|| CoreError::internal("missing uploaded file"))?;
        Ok(PhotoPost {
            file,
            post: res.post,
        })
    }

    /// Creates a list (at most 100 places): public under `/pub`, or with `private` under
    /// `/priv` (not public, but readable by the homeserver operator; `/priv` is alpha).
    pub async fn create_collection(
        &self,
        name: String,
        description: Option<String>,
        items: Vec<CollectionItem>,
        private: bool,
    ) -> Result<BuiltObject, CoreError> {
        let inner = Arc::clone(&self.inner);
        self.run(async move {
            let session = inner.session()?;
            let built = objects::build_collection_in(
                root_of(private),
                session.public_key().z32(),
                name,
                description,
                items,
            )?;
            session
                .storage()
                .put(built.path.as_str(), built.json.clone())
                .await?;
            Ok(built)
        })
        .await
    }

    /// Adds a place to, or removes one from, a list: reads the newest version from the
    /// homeserver, applies the edit, writes a new version. Returns the list as its newest
    /// version holds it (unchanged when the edit was a no-op), its items that are not places
    /// counted as in [`Self::list_collections`] and kept in the list.
    pub async fn edit_collection(
        &self,
        post_id: String,
        edit: CollectionEdit,
        private: bool,
    ) -> Result<OwnCollection, CoreError> {
        let inner = Arc::clone(&self.inner);
        self.run(async move {
            let session = inner.session()?;
            let author = session.public_key().z32();
            let storage = session.storage();
            let root = root_of(private);
            let dir = post_versions_dir(root, &post_id)?;
            let options = ListOptions {
                reverse: true,
                ..ListOptions::default()
            };
            let page = list_own(&storage, &dir, &options).await?;
            let (head_edit, head_path) = page
                .entries
                .iter()
                .find_map(|entry| {
                    post_version_of(&entry.uri)
                        .filter(|(id, _)| *id == post_id)
                        .map(|(_, edit)| (edit, entry.path.clone()))
                })
                .ok_or_else(|| CoreError::NotFound {
                    reason: format!("collection {post_id}"),
                })?;
            let head_json = String::from_utf8(
                read_body_limited(storage.get(head_path.as_str()).await?, MAX_OWN_SOCIAL_BYTES)
                    .await?,
            )
            .map_err(|_| CoreError::validation("stored collection is not UTF-8"))?;
            let (edit_id, json) = match objects::edit_collection_in(
                root,
                author.clone(),
                post_id.clone(),
                head_edit.clone(),
                head_json.clone(),
                edit,
            )? {
                Some(built) => {
                    storage.put(built.path.as_str(), built.json.clone()).await?;
                    let edit_id = built
                        .edit_id
                        .ok_or_else(|| CoreError::internal("an edited post has no editId"))?;
                    (edit_id, built.json)
                }
                None => (head_edit, head_json),
            };
            own_collection(root, &author, post_id, edit_id, private, &json)
                .ok_or_else(|| CoreError::internal("an edited collection is not a collection"))
        })
        .await
    }

    /// Edits one of the user's public `note` or `image` place posts (`uri` or `/pub/social/v1/posts/<id>`):
    /// reads the newest version from the homeserver, uploads any `add_photos` files first, writes a
    /// new version when anything changed, and returns the updated post.
    pub async fn edit_post(
        &self,
        uri: String,
        text: String,
        keep_attachments: Option<Vec<PhotoAttachment>>,
        add_photos: Vec<NewPhoto>,
    ) -> Result<ScannedPost, CoreError> {
        let inner = Arc::clone(&self.inner);
        self.run(async move {
            let session = inner.session()?;
            let author = session.public_key().z32();
            let storage = session.storage();
            let post_id = objects::own_social_post_id(&author, &uri)?;
            let (head_edit, head_json) = newest_post_version(&storage, Root::Pub, &post_id)
                .await?
                .ok_or_else(|| CoreError::NotFound {
                    reason: format!("post {post_id}"),
                })?;
            let head_kind = objects::post_kind_of(&head_json);
            if !matches!(
                head_kind,
                Some(
                    pubky_social_specs::PubkySocialPostKind::Note
                        | pubky_social_specs::PubkySocialPostKind::Image
                )
            ) {
                return Err(CoreError::validation("not a note or image post"));
            }
            if own_place_post(Root::Pub, &author, &post_id, head_edit.clone(), &head_json).is_none()
            {
                return Err(CoreError::validation("not a place post"));
            }
            if matches!(
                head_kind,
                Some(pubky_social_specs::PubkySocialPostKind::Note)
            ) && !add_photos.is_empty()
            {
                return Err(CoreError::validation("a note post cannot have photos"));
            }
            let mut prepared = Vec::with_capacity(add_photos.len());
            let mut added_attachments = Vec::with_capacity(add_photos.len());
            for item in add_photos {
                let (file, bytes) = objects::photo_file(&author, item.image, &item.mime_type)?;
                added_attachments.push(PhotoAttachment {
                    file_uri: file.uri.clone(),
                    alt: item.alt,
                });
                prepared.push((file, bytes));
            }
            let next_attachments = match (keep_attachments, added_attachments.is_empty()) {
                (None, true) => None,
                (None, false) => {
                    let mut combined = objects::post_attachments_of(&head_json);
                    combined.extend(added_attachments);
                    Some(combined)
                }
                (Some(mut kept), _) => {
                    kept.extend(added_attachments);
                    Some(kept)
                }
            };
            let (edit_id, json) = match objects::edit_place_post(
                author.clone(),
                post_id.clone(),
                head_edit.clone(),
                head_json.clone(),
                text,
                next_attachments,
            )? {
                Some(built) => {
                    for (file, bytes) in prepared {
                        if !storage.exists(file.path.as_str()).await? {
                            storage.put(file.path.as_str(), bytes).await?;
                        }
                    }
                    storage.put(built.path.as_str(), built.json.clone()).await?;
                    let edit_id = built
                        .edit_id
                        .ok_or_else(|| CoreError::internal("an edited post has no editId"))?;
                    (edit_id, built.json)
                }
                None => (head_edit, head_json),
            };
            own_place_post(Root::Pub, &author, &post_id, edit_id, &json)
                .ok_or_else(|| CoreError::internal("an edited post is not a place post"))
        })
        .await
    }

    /// Deletes one of the user's public `note` or `image` place posts (`pubky://<me>/pub/social/v1/posts/<id>`):
    /// every version in its folder. Refuses collections and other post kinds; an already-missing post is
    /// no error. Attached files under `/pub/social/v1/files/` are shared and never deleted.
    pub async fn delete_post(&self, uri: String) -> Result<(), CoreError> {
        let inner = Arc::clone(&self.inner);
        self.run(async move {
            let session = inner.session()?;
            let author = session.public_key().z32();
            let storage = session.storage();
            let id = objects::own_social_post_id(&author, &uri)?;
            if let Some((head_edit, head_json)) =
                newest_post_version(&storage, Root::Pub, &id).await?
                && (!matches!(
                    objects::post_kind_of(&head_json),
                    Some(
                        pubky_social_specs::PubkySocialPostKind::Note
                            | pubky_social_specs::PubkySocialPostKind::Image
                    )
                ) || own_place_post(Root::Pub, &author, &id, head_edit, &head_json).is_none())
            {
                return Err(CoreError::validation("not a note or image place post"));
            }
            let dir = objects::post_versions_dir(Root::Pub, &id)?;
            let options = ListOptions {
                cursor: None,
                limit: 100,
                reverse: false,
                shallow: false,
            };
            let mut prev = Vec::new();
            loop {
                let page = match list_own(&storage, &dir, &options).await {
                    Ok(page) => page,
                    Err(CoreError::NotFound { .. }) => return Ok(()),
                    Err(other) => return Err(other),
                };
                let paths: Vec<String> = page.entries.into_iter().map(|entry| entry.path).collect();
                if paths.is_empty() {
                    return Ok(());
                }
                if paths == prev {
                    return Err(CoreError::internal(format!("could not delete post {id}")));
                }
                prev = paths.clone();
                for path in paths {
                    delete_idempotent(&storage, &path).await?;
                }
            }
        })
        .await
    }

    /// The user's lists, place posts (`note`/`image`) and place `rating` posts in `/pub` (or
    /// with `private`, lists in `/priv`): every post folder is read (newest version only), newest
    /// posts first, except those in `skip`, at most 2000 posts. A folder whose newest version cannot
    /// be read as a post is kept in `unread_post_ids` or skipped cleanly. Each list holds only its
    /// items that can be places on a map, the others counted (`other_items`); a list whose items
    /// are all other apps' objects is left out, a list without items is kept.
    pub async fn list_collections(
        &self,
        private: bool,
        skip: Vec<String>,
    ) -> Result<CollectionScan, CoreError> {
        let inner = Arc::clone(&self.inner);
        self.run(async move {
            let session = inner.session()?;
            let author = session.public_key().z32();
            let storage = session.storage();
            let root = root_of(private);
            let posts_dir = social_path(root, "posts/");
            let skip: std::collections::HashSet<String> = skip.into_iter().collect();
            let scanned = collect_post_ids_to_scan(root, &skip, MAX_SCANNED_POSTS, |opts| {
                let storage = storage.clone();
                let posts_dir = posts_dir.clone();
                async move { list_own(&storage, &posts_dir, &opts).await }
            })
            .await?;
            let mut reads_done = Vec::with_capacity(scanned.ids.len());
            for chunk in scanned.ids.chunks(PARALLEL_POST_READS) {
                let mut reads = tokio::task::JoinSet::new();
                for id in chunk {
                    let storage = storage.clone();
                    let id = id.clone();
                    reads.spawn(async move {
                        let found = newest_post_version(&storage, root, &id).await;
                        (id, found)
                    });
                }
                while let Some(joined) = reads.join_next().await {
                    reads_done
                        .push(joined.map_err(|_| CoreError::internal("a list read panicked"))?);
                }
            }
            collection_scan(
                root,
                &author,
                private,
                reads_done,
                scanned.complete,
                scanned.oldest_scanned_id,
            )
        })
        .await
    }

    /// Saves a place privately (`/priv/social/v1/bookmarks/`; `/priv` is alpha).
    pub async fn bookmark_place(&self, place: String) -> Result<BuiltObject, CoreError> {
        let inner = Arc::clone(&self.inner);
        self.run(async move {
            let session = inner.session()?;
            let author = session.public_key().z32();
            let created = bookmark_object(&place)?;
            let storage = session.storage();
            let existing = get_optional(&storage, &created.path, MAX_OWN_SOCIAL_BYTES).await?;
            let (built, write) = merge_bookmark(&author, created, existing.as_deref())?;
            if write {
                storage.put(built.path.as_str(), built.json.clone()).await?;
            }
            Ok(built)
        })
        .await
    }

    /// Removes a saved place.
    pub async fn remove_bookmark(&self, place: String) -> Result<(), CoreError> {
        let inner = Arc::clone(&self.inner);
        self.run(async move {
            let session = inner.session()?;
            let created = bookmark_object(&place)?;
            delete_idempotent(&session.storage(), &created.path).await
        })
        .await
    }

    /// Lists saved places. Normal-length places cost no extra request; entries that are not
    /// valid bookmarks, and bookmarks of other apps' Pubky objects (a pubky.app post: they
    /// share the folder), are skipped. A listing page that holds no place is followed by the
    /// next one, up to 20 pages (2000 bookmarks at the default page size) for one call: a page
    /// without places is empty with a `next_cursor` only after those 20, and without one at
    /// the end of the listing.
    pub async fn list_bookmarks(&self, options: ListOptions) -> Result<SavedPlacePage, CoreError> {
        let inner = Arc::clone(&self.inner);
        self.run(async move {
            let session = inner.session()?;
            let storage = session.storage();
            let dir = social_path(Root::Priv, PubkySocialBookmark::PATH_SEGMENT);
            saved_place_page(options, &OwnBookmarks { storage, dir }).await
        })
        .await
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::auth::AuthFlowType;
    use crate::config::default_core_config;
    use std::time::Duration;

    const SCAN_AUTHOR: &str = "8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo";

    #[test]
    fn a_failed_post_read_is_left_for_the_next_scan() {
        let list = objects::build_collection(
            SCAN_AUTHOR.into(),
            "Coffee".into(),
            None,
            vec![CollectionItem {
                uri: "https://www.openstreetmap.org/node/1".into(),
                note: None,
            }],
        )
        .unwrap();
        let review = objects::build_review(
            SCAN_AUTHOR.into(),
            "https://www.openstreetmap.org/node/1".into(),
            "Nice".into(),
        )
        .unwrap();
        let non_place_post = pubky_social_specs::PubkySocialPost::new(
            "Hello world".into(),
            pubky_social_specs::PubkySocialPostKind::Note,
            None,
            None,
            vec![],
        );
        let non_place_id = "0034A0000000".to_string();
        let reads = vec![
            (
                list.id.clone(),
                Ok(Some((list.edit_id.clone().unwrap(), list.json.clone()))),
            ),
            (
                review.id.clone(),
                Ok(Some((review.edit_id.clone().unwrap(), review.json.clone()))),
            ),
            (
                non_place_id.clone(),
                Ok(Some((
                    non_place_id.clone(),
                    serde_json::to_string(&non_place_post).unwrap(),
                ))),
            ),
            (
                "0034A0000001".to_string(),
                Err(CoreError::Network {
                    reason: "timed out".into(),
                }),
            ),
            ("0034A0000002".to_string(), Ok(None)),
        ];

        let scan = collection_scan(Root::Pub, SCAN_AUTHOR, false, reads, true, None).unwrap();

        assert_eq!(scan.collections.len(), 1);
        assert_eq!(scan.collections[0].name, "Coffee");
        assert_eq!(scan.posts.len(), 1);
        assert_eq!(scan.posts[0].id, review.id);
        assert_eq!(scan.posts[0].place, "https://www.openstreetmap.org/node/1");
        assert!(scan.ratings.is_empty());
        assert_eq!(scan.other_post_ids, vec![non_place_id]);
        assert_eq!(scan.unread_post_ids, vec!["0034A0000001".to_string()]);
    }

    #[tokio::test]
    async fn collection_scan_keeps_place_ratings_and_skips_known_ordinary_posts_on_next_scan() {
        use std::sync::atomic::{AtomicUsize, Ordering};

        let make_rating = |place: &str, rating: i64, text: Option<&str>| {
            let content = serde_json::to_string(&pubky_social_specs::PubkySocialRatingContent {
                rating,
                text: text.map(str::to_string),
                extra: Default::default(),
            })
            .unwrap();
            let post = pubky_social_specs::PubkySocialPost::new(
                content,
                pubky_social_specs::PubkySocialPostKind::Rating,
                Some(place.to_string()),
                None,
                vec![],
            );
            serde_json::to_string(&post).unwrap()
        };

        // 1 valid place rating (non-canonical osm.org parent to check normalization) older than 250 ordinary posts.
        let rating_json = make_rating("https://osm.org/node/42", 9, Some("Great espresso"));
        let mut all_posts: Vec<(String, String, String)> = Vec::new();
        let rating_id = "0034A00000000".to_string();
        all_posts.push((rating_id.clone(), rating_id.clone(), rating_json));

        // 250 newer ordinary non-place posts (ordered newest-first below).
        let alphabet = b"0123456789ABCDEFGHJKMNPQRSTVWXYZ";
        for i in 1..=250usize {
            let c0 = alphabet[(i / 512) % 32] as char;
            let c1 = alphabet[(i / 16) % 32] as char;
            let c2 = alphabet[2 * (i % 16)] as char;
            let id = format!("0034A00000{c0}{c1}{c2}");
            assert!(
                post_folder_id(Root::Pub, &format!("/pub/social/v1/posts/{id}/")).is_some(),
                "valid id: {id}"
            );
            let note = pubky_social_specs::PubkySocialPost::new(
                format!("Ordinary post {i}"),
                pubky_social_specs::PubkySocialPostKind::Note,
                None,
                None,
                vec![],
            );
            all_posts.push((id.clone(), id, serde_json::to_string(&note).unwrap()));
        }
        // Also one non-place social rating (rating another post) -> must be skipped into other_post_ids.
        let non_place_rating_json = make_rating(
            &format!("pubky://{SCAN_AUTHOR}/pub/social/v1/posts/{rating_id}"),
            8,
            None,
        );
        let non_place_rating_id = "0034A0000ZZZY".to_string();
        all_posts.push((
            non_place_rating_id.clone(),
            non_place_rating_id.clone(),
            non_place_rating_json,
        ));
        all_posts.sort_by(|a, b| b.0.cmp(&a.0));

        let by_id: std::collections::HashMap<String, (String, String)> = all_posts
            .iter()
            .map(|(id, edit, json)| (id.clone(), (edit.clone(), json.clone())))
            .collect();

        let run_scan = |skip: &std::collections::HashSet<String>| {
            let entries: Vec<ListEntry> = all_posts
                .iter()
                .map(|(id, _, _)| ListEntry {
                    uri: format!("pubky://{SCAN_AUTHOR}/pub/social/v1/posts/{id}/"),
                    path: format!("/pub/social/v1/posts/{id}/"),
                })
                .collect();
            let by_id = by_id.clone();
            let skip = skip.clone();
            async move {
                let reads_count = AtomicUsize::new(0);
                let scanned =
                    collect_post_ids_to_scan(Root::Pub, &skip, MAX_SCANNED_POSTS, |opts| {
                        let start = opts
                            .cursor
                            .as_deref()
                            .and_then(|c| c.parse::<usize>().ok())
                            .unwrap_or(0);
                        let end = (start + usize::from(opts.limit)).min(entries.len());
                        let page_entries = entries[start..end].to_vec();
                        let next_cursor = (end < entries.len()).then(|| end.to_string());
                        std::future::ready(Ok(ListPage {
                            entries: page_entries,
                            next_cursor,
                        }))
                    })
                    .await
                    .unwrap();
                let reads = scanned
                    .ids
                    .iter()
                    .map(|id| {
                        reads_count.fetch_add(1, Ordering::SeqCst);
                        (id.clone(), Ok(by_id.get(id).cloned()))
                    })
                    .collect();
                let scan = collection_scan(
                    Root::Pub,
                    SCAN_AUTHOR,
                    false,
                    reads,
                    scanned.complete,
                    scanned.oldest_scanned_id,
                )
                .unwrap();
                (scan, reads_count.load(Ordering::SeqCst))
            }
        };

        let (first, first_reads) = run_scan(&std::collections::HashSet::new()).await;
        assert!(first.complete);
        assert_eq!(first_reads, 252);
        assert_eq!(first.ratings.len(), 1);
        assert_eq!(first.ratings[0].id, rating_id);
        assert_eq!(
            first.ratings[0].place,
            "https://www.openstreetmap.org/node/42"
        );
        assert_eq!(first.ratings[0].rating, 9);
        assert_eq!(first.ratings[0].text.as_deref(), Some("Great espresso"));
        assert!(!first.other_post_ids.contains(&rating_id));
        assert!(first.other_post_ids.contains(&non_place_rating_id));
        assert_eq!(first.other_post_ids.len(), 251);

        let skip: std::collections::HashSet<String> = first.other_post_ids.into_iter().collect();
        let (second, second_reads) = run_scan(&skip).await;
        assert!(second.complete);
        assert_eq!(second_reads, 1, "only the rating folder is read again");
        assert_eq!(second.ratings.len(), 1);
        assert_eq!(second.ratings[0].id, rating_id);

        // Private root never treats a rating as a public place rating.
        let priv_scan = collection_scan(
            Root::Priv,
            SCAN_AUTHOR,
            true,
            vec![(rating_id.clone(), Ok(by_id.get(&rating_id).cloned()))],
            true,
            None,
        )
        .unwrap();
        assert!(priv_scan.ratings.is_empty());
        assert_eq!(priv_scan.other_post_ids, vec![rating_id]);
    }

    /// A read of a list at post `id` holding `uris`.
    fn scanned_list(id: &str, name: &str, uris: &[&str]) -> (String, PostRead) {
        let items = uris
            .iter()
            .map(|uri| CollectionItem {
                uri: (*uri).into(),
                note: None,
            })
            .collect();
        let list = objects::build_collection(SCAN_AUTHOR.into(), name.into(), None, items).unwrap();
        (id.into(), Ok(Some((id.into(), list.json))))
    }

    #[test]
    fn a_list_shows_its_places_and_counts_other_apps_objects() {
        let post = format!("pubky://{SCAN_AUTHOR}/pub/pubky.app/posts/0034A0000001");
        let profile = format!("pubky://{SCAN_AUTHOR}/pub/pubky.app/profile.json");
        let mixed = scanned_list(
            "0034A0000003",
            "Coffee",
            &[
                post.as_str(),
                "https://www.openstreetmap.org/node/1",
                profile.as_str(),
                "geo:47.37687,8.54169",
                "https://www.kunsthaus.ch/",
            ],
        );
        let empty = scanned_list("0034A0000002", "New", &[]);
        let others_only = scanned_list(
            "0034A0000001",
            "Reading",
            &[post.as_str(), profile.as_str()],
        );
        let (mixed_id, empty_id, others_id) =
            (mixed.0.clone(), empty.0.clone(), others_only.0.clone());

        let scan = collection_scan(
            Root::Pub,
            SCAN_AUTHOR,
            false,
            vec![mixed, empty, others_only],
            true,
            None,
        )
        .unwrap();

        let ids: Vec<&str> = scan.collections.iter().map(|c| c.id.as_str()).collect();
        assert!(ids.contains(&mixed_id.as_str()), "{ids:?}");
        assert!(
            ids.contains(&empty_id.as_str()),
            "a list without items is kept"
        );
        assert!(
            !ids.contains(&others_id.as_str()),
            "a list of other apps' objects is left out"
        );
        assert!(
            !scan.other_post_ids.contains(&others_id),
            "places can be added to it later: it is read again"
        );
        let mixed = scan.collections.iter().find(|c| c.id == mixed_id).unwrap();
        let uris: Vec<&str> = mixed.items.iter().map(|i| i.uri.as_str()).collect();
        assert_eq!(
            uris,
            [
                "https://www.openstreetmap.org/node/1",
                "geo:47.37687,8.54169",
                "https://www.kunsthaus.ch/"
            ]
        );
        assert_eq!(mixed.other_items, 2);
        let empty = scan.collections.iter().find(|c| c.id == empty_id).unwrap();
        assert!(empty.items.is_empty());
        assert_eq!(empty.other_items, 0);
    }

    #[tokio::test]
    async fn a_capped_post_listing_marks_scan_incomplete_and_reports_oldest_scanned_id() {
        let entry = |id: &str| ListEntry {
            uri: format!("pubky://{SCAN_AUTHOR}/pub/social/v1/posts/{id}/"),
            path: format!("/pub/social/v1/posts/{id}/"),
        };
        let id_base = pubky_social_specs::traits::TimestampId::create_id(
            &pubky_social_specs::PubkySocialPost::default(),
        );
        // Distinct valid TimestampIds ordered newest-first by replacing the last Crockford character.
        let prefix = &id_base[..id_base.len() - 1];
        let ids: Vec<String> = ["8", "6", "4", "2", "0"]
            .iter()
            .map(|c| format!("{prefix}{c}"))
            .collect();
        for id in &ids {
            assert!(
                post_folder_id(Root::Pub, &format!("/pub/social/v1/posts/{id}/")).is_some(),
                "invalid id {id}: {:?}",
                pubky_social_specs::validate_timestamp_id_format(id)
            );
        }
        let skip_none = std::collections::HashSet::new();

        // 1. Stopped at max_scanned across pages with more remaining -> incomplete.
        let paged = collect_post_ids_to_scan(Root::Pub, &skip_none, 3, |opts| {
            let entries = match opts.cursor.as_deref() {
                None => vec![entry(&ids[0]), entry(&ids[1])],
                Some("p2") => vec![entry(&ids[2]), entry(&ids[3])],
                _ => vec![],
            };
            let next_cursor = (opts.cursor.is_none()).then(|| "p2".to_string());
            std::future::ready(Ok(ListPage {
                entries,
                next_cursor,
            }))
        })
        .await
        .unwrap();
        assert!(!paged.complete);
        assert_eq!(
            paged.ids,
            vec![ids[0].clone(), ids[1].clone(), ids[2].clone()]
        );
        assert_eq!(paged.oldest_scanned_id.as_deref(), Some(ids[2].as_str()));

        // 2. Last page itself exceeded max_scanned (next_cursor is None, truncated) -> incomplete.
        let truncated_last = collect_post_ids_to_scan(Root::Pub, &skip_none, 3, |_| {
            std::future::ready(Ok(ListPage {
                entries: ids.iter().map(|id| entry(id)).collect(),
                next_cursor: None,
            }))
        })
        .await
        .unwrap();
        assert!(!truncated_last.complete);
        assert_eq!(
            truncated_last.ids,
            vec![ids[0].clone(), ids[1].clone(), ids[2].clone()]
        );
        assert_eq!(
            truncated_last.oldest_scanned_id.as_deref(),
            Some(ids[2].as_str())
        );

        // 3. Exact match with no next_cursor -> complete.
        let exact = collect_post_ids_to_scan(Root::Pub, &skip_none, 3, |_| {
            std::future::ready(Ok(ListPage {
                entries: ids[..3].iter().map(|id| entry(id)).collect(),
                next_cursor: None,
            }))
        })
        .await
        .unwrap();
        assert!(exact.complete);
        assert_eq!(exact.oldest_scanned_id.as_deref(), Some(ids[2].as_str()));

        // 4. Skipped posts past the cap still let the next scan finish as complete.
        let skip_three: std::collections::HashSet<String> = ids[..3].iter().cloned().collect();
        let resumed = collect_post_ids_to_scan(Root::Pub, &skip_three, 3, |_| {
            std::future::ready(Ok(ListPage {
                entries: ids.iter().map(|id| entry(id)).collect(),
                next_cursor: None,
            }))
        })
        .await
        .unwrap();
        assert!(resumed.complete);
        assert_eq!(resumed.ids, vec![ids[3].clone(), ids[4].clone()]);
        assert_eq!(resumed.oldest_scanned_id.as_deref(), Some(ids[4].as_str()));

        // 5. Missing posts folder -> complete with no oldest id.
        let missing = collect_post_ids_to_scan(Root::Pub, &skip_none, 3, |_| {
            std::future::ready(Err(CoreError::NotFound {
                reason: "none".into(),
            }))
        })
        .await
        .unwrap();
        assert!(missing.complete);
        assert!(missing.ids.is_empty());
        assert_eq!(missing.oldest_scanned_id, None);
    }

    #[test]
    fn collection_scan_keeps_cover_image() {
        let cover = format!("pubky://{SCAN_AUTHOR}/pub/social/v1/files/abc.jpg");
        let list = objects::build_collection(SCAN_AUTHOR.into(), "With cover".into(), None, vec![])
            .unwrap();
        let edited = objects::edit_collection(
            SCAN_AUTHOR.into(),
            list.id.clone(),
            list.edit_id.unwrap(),
            list.json,
            objects::CollectionEdit::Revise {
                name: None,
                set_description: false,
                description: None,
                set_cover_image: true,
                cover_image: Some(cover.clone()),
                order: None,
                notes: vec![],
            },
        )
        .unwrap()
        .unwrap();
        let scan = collection_scan(
            Root::Pub,
            SCAN_AUTHOR,
            false,
            vec![(list.id, Ok(Some((edited.edit_id.unwrap(), edited.json))))],
            true,
            None,
        )
        .unwrap();
        assert_eq!(
            scan.collections[0].cover_image.as_deref(),
            Some(cover.as_str())
        );
    }

    #[test]
    fn bookmarks_of_other_apps_pubky_objects_are_not_saved_places() {
        let long_map_link = format!(
            "https://www.google.com/maps/place/{}/@47.3703,8.548,17z",
            "Kunsthaus".repeat(25)
        );
        let long_web_page = format!("https://example.com/{}", "x".repeat(200));
        for place in [
            "https://www.openstreetmap.org/node/270803095",
            "geo:47.37687,8.54169",
            "https://maps.app.goo.gl/3bTBxL9Sg2cXE6sq9",
            "https://www.kunsthaus.ch/",
            long_map_link.as_str(),
            long_web_page.as_str(),
        ] {
            let stored = objects::bookmark_object(place).unwrap();
            let body = serde_json::to_vec(&stored.bookmark).unwrap();
            let body = bookmark_needs_body(&stored.filename).then_some(body.as_slice());
            assert_eq!(
                saved_map_place(&stored.filename, body).as_deref(),
                Some(place),
                "{place}"
            );
        }
        let long_post = format!(
            "pubky://{SCAN_AUTHOR}/pub/example.app/posts/{}",
            "x".repeat(150)
        );
        for other in [
            format!("pubky://{SCAN_AUTHOR}/pub/pubky.app/posts/0034A0000001"),
            format!("pubky://{SCAN_AUTHOR}/pub/social/v1/posts/0034A0000001"),
            long_post,
        ] {
            let stored = objects::bookmark_object(&other).unwrap();
            let body = serde_json::to_vec(&stored.bookmark).unwrap();
            let body = bookmark_needs_body(&stored.filename).then_some(body.as_slice());
            assert_eq!(saved_map_place(&stored.filename, body), None, "{other}");
        }
        assert_eq!(saved_map_place("not-base64!", None), None);
    }

    /// A bookmark folder in memory: the paths in listing order, `~` bodies by path (`None`:
    /// the file is gone), and a count of listing reads. Its cursor is the number of entries
    /// before the page. With `reads_fail`, every body read fails.
    struct FakeBookmarks {
        entries: Vec<(String, Option<Vec<u8>>)>,
        lists: std::sync::atomic::AtomicUsize,
        reads_fail: bool,
    }

    impl FakeBookmarks {
        fn of(places: &[String]) -> Self {
            let entries = places
                .iter()
                .map(|place| {
                    let stored =
                        objects::build_bookmark(SCAN_AUTHOR.into(), place.clone()).unwrap();
                    let body = bookmark_filename_of(&stored.path)
                        .is_some_and(bookmark_needs_body)
                        .then(|| stored.json.into_bytes());
                    (stored.path, body)
                })
                .collect();
            Self {
                entries,
                lists: Default::default(),
                reads_fail: false,
            }
        }

        fn lists(&self) -> usize {
            self.lists.load(std::sync::atomic::Ordering::SeqCst)
        }
    }

    impl BookmarkFolder for FakeBookmarks {
        fn list(
            &self,
            options: &ListOptions,
        ) -> impl Future<Output = Result<ListPage, CoreError>> + Send {
            self.lists.fetch_add(1, std::sync::atomic::Ordering::SeqCst);
            let start: usize = options.cursor.as_deref().map_or(0, |c| c.parse().unwrap());
            let end = (start + usize::from(options.limit)).min(self.entries.len());
            let entries = self.entries[start..end]
                .iter()
                .map(|(path, _)| ListEntry {
                    uri: format!("pubky://{SCAN_AUTHOR}{path}"),
                    path: path.clone(),
                })
                .collect::<Vec<_>>();
            let next_cursor = (!entries.is_empty()).then(|| end.to_string());
            std::future::ready(Ok(ListPage {
                entries,
                next_cursor,
            }))
        }

        fn read(
            &self,
            path: &str,
        ) -> impl Future<Output = Result<Option<Vec<u8>>, CoreError>> + Send {
            if self.reads_fail {
                return std::future::ready(Err(CoreError::Network {
                    reason: "timed out".into(),
                }));
            }
            let body = self
                .entries
                .iter()
                .find(|(stored, _)| stored == path)
                .and_then(|(_, body)| body.clone());
            std::future::ready(Ok(body))
        }
    }

    #[tokio::test]
    async fn a_place_after_more_skipped_pages_than_one_call_reads_comes_with_the_next_call() {
        let skipped = MAX_SKIPPED_BOOKMARK_PAGES + 5;
        let place = format!(
            "https://www.google.com/maps/place/{}/@47.3703,8.548,17z",
            "Kunsthaus".repeat(25)
        );
        let mut stored: Vec<String> = (0..skipped)
            .map(|i| format!("pubky://{SCAN_AUTHOR}/pub/pubky.app/posts/0034A{i:07}"))
            .collect();
        stored.push(place.clone());
        let folder = FakeBookmarks::of(&stored);
        let one_a_page = |cursor| ListOptions {
            cursor,
            limit: 1,
            ..ListOptions::default()
        };

        let first = saved_place_page(one_a_page(None), &folder).await.unwrap();
        assert!(first.places.is_empty());
        assert_eq!(folder.lists(), MAX_SKIPPED_BOOKMARK_PAGES);
        assert_eq!(
            first.next_cursor.as_deref(),
            Some(MAX_SKIPPED_BOOKMARK_PAGES.to_string().as_str()),
            "an empty page after the skip cap is not the end: it continues after the pages read"
        );

        let second = saved_place_page(one_a_page(first.next_cursor), &folder)
            .await
            .unwrap();
        let places: Vec<&str> = second.places.iter().map(|p| p.place.as_str()).collect();
        assert_eq!(places, vec![place.as_str()]);
        assert_eq!(folder.lists(), skipped + 1);

        let end = saved_place_page(one_a_page(second.next_cursor), &folder)
            .await
            .unwrap();
        assert!(end.places.is_empty());
        assert_eq!(end.next_cursor, None, "an empty listing is the end");
    }

    #[tokio::test]
    async fn a_long_bookmark_whose_file_is_gone_is_skipped_and_a_failed_read_fails_the_call() {
        let long = |name: &str| {
            format!(
                "https://www.google.com/maps/place/{}/@47.3703,8.548,17z",
                name.repeat(25)
            )
        };
        let (gone, kept) = (long("Kunsthaus"), long("Landesmuseum"));
        let mut folder = FakeBookmarks::of(&[gone, kept.clone()]);
        folder.entries[0].1 = None;

        let page = saved_place_page(ListOptions::default(), &folder)
            .await
            .unwrap();
        let places: Vec<&str> = page.places.iter().map(|p| p.place.as_str()).collect();
        assert_eq!(places, vec![kept.as_str()]);

        folder.reads_fail = true;
        assert!(matches!(
            saved_place_page(ListOptions::default(), &folder).await,
            Err(CoreError::Network { .. })
        ));
    }

    #[test]
    fn an_ended_session_fails_the_scan() {
        let reads = vec![(
            "0034A0000001".to_string(),
            Err(CoreError::Auth {
                reason: "expired".into(),
            }),
        )];
        assert!(matches!(
            collection_scan(Root::Pub, SCAN_AUTHOR, false, reads, true, None),
            Err(CoreError::Auth { .. })
        ));
    }

    #[tokio::test]
    async fn read_body_limited_enforces_exact_cap_without_buffering_oversized_responses() {
        use tokio::io::{AsyncReadExt, AsyncWriteExt};

        async fn start_raw_server(chunks: Vec<&'static [u8]>, stall_before_close: bool) -> String {
            let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
            let address = listener.local_addr().unwrap();
            tokio::spawn(async move {
                while let Ok((mut socket, _)) = listener.accept().await {
                    let chunks = chunks.clone();
                    tokio::spawn(async move {
                        let mut buf = vec![0_u8; 4096];
                        let _ = socket.read(&mut buf).await;
                        for chunk in chunks {
                            if socket.write_all(chunk).await.is_err() {
                                break;
                            }
                            tokio::task::yield_now().await;
                        }
                        if stall_before_close {
                            tokio::time::sleep(Duration::from_secs(2)).await;
                        }
                        let _ = socket.shutdown().await;
                    });
                }
            });
            format!("http://{address}/")
        }

        let http = reqwest::Client::builder()
            .timeout(Duration::from_secs(5))
            .build()
            .unwrap();

        // 1. Exact cap succeeds (Content-Length == max_bytes).
        let exact_url = start_raw_server(
            vec![b"HTTP/1.1 200 OK\r\nContent-Length: 5\r\n\r\nhello"],
            false,
        )
        .await;
        let exact = read_body_limited(http.get(&exact_url).send().await.unwrap(), 5)
            .await
            .unwrap();
        assert_eq!(exact, b"hello");

        // 2. Oversized Content-Length fails immediately without waiting for the stalled body.
        let oversized_cl_url =
            start_raw_server(vec![b"HTTP/1.1 200 OK\r\nContent-Length: 6\r\n\r\n"], true).await;
        let started = std::time::Instant::now();
        let err = read_body_limited(http.get(&oversized_cl_url).send().await.unwrap(), 5)
            .await
            .unwrap_err();
        assert!(matches!(err, CoreError::Validation { .. }), "{err:?}");
        assert!(
            started.elapsed() < Duration::from_millis(400),
            "Content-Length should fail without waiting for body: {:?}",
            started.elapsed()
        );

        // 3. Oversized chunked stream (no Content-Length) fails as soon as chunks cross the cap.
        let chunked_url = start_raw_server(
            vec![
                b"HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n",
                b"3\r\nabc\r\n",
                b"3\r\ndef\r\n",
            ],
            true,
        )
        .await;
        let started = std::time::Instant::now();
        let err = read_body_limited(http.get(&chunked_url).send().await.unwrap(), 5)
            .await
            .unwrap_err();
        assert!(matches!(err, CoreError::Validation { .. }), "{err:?}");
        assert!(
            started.elapsed() < Duration::from_millis(400),
            "chunked stream should stop without waiting for EOF: {:?}",
            started.elapsed()
        );

        // 4. skip_oversized turns oversized-file Validation into None while keeping other errors.
        assert_eq!(
            skip_oversized(Err(CoreError::validation("too large"))).unwrap(),
            None
        );
        assert!(matches!(
            skip_oversized(Err(CoreError::Network {
                reason: "offline".into()
            })),
            Err(CoreError::Network { .. })
        ));
    }

    /// Unreachable local ports: no unit test touches the network.
    const DEAD_RELAY: &str = "http://127.0.0.1:9/inbox";
    const DEAD_RELAY_2: &str = "http://127.0.0.1:7/inbox";

    fn offline_config(relays: &[&str]) -> CoreConfig {
        let mut config = default_core_config();
        config.dht_enabled = false;
        config.pkarr_relays = vec!["http://127.0.0.1:9".into()];
        config.auth_relay_urls = relays.iter().map(|r| (*r).to_string()).collect();
        config
    }

    /// `create` driven to completion from a sync test.
    fn create_blocking(config: CoreConfig) -> Arc<PubkyMapsCore> {
        tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .unwrap()
            .block_on(PubkyMapsCore::create(config))
            .unwrap()
    }

    fn core_with_relays(relays: &[&str]) -> Arc<PubkyMapsCore> {
        create_blocking(offline_config(relays))
    }

    fn offline_core() -> Arc<PubkyMapsCore> {
        core_with_relays(&[DEAD_RELAY])
    }

    fn relay_of(request: &AuthRequest) -> Option<String> {
        url::Url::parse(&request.authorization_url())
            .unwrap()
            .query_pairs()
            .find_map(|(k, v)| (k == "relay").then(|| v.into_owned()))
    }

    #[test]
    fn paths_must_be_under_pub_or_priv() {
        assert_eq!(own_path("/pub/a/b").unwrap(), "/pub/a/b");
        assert_eq!(own_path("priv/a/").unwrap(), "/priv/a/");
        assert!(own_path("/etc/passwd").is_err());
        assert!(own_path("/public/x").is_err());
    }

    #[test]
    fn public_reads_stay_in_pub() {
        let key = "operrr8wsbpr3ue9d4qj41ge1kcc6r7fdiy6o3ugjrrhi4y77rdo";
        assert!(public_address(&format!("pubky://{key}/pub/social/v1/tags/")).is_ok());
        assert!(public_address(&format!("pubky://{key}/priv/social/v1/bookmarks/")).is_err());
        assert!(public_address("https://example.com/pub/x").is_err());
    }

    #[test]
    fn list_limits() {
        assert_eq!(page_limit(&ListOptions::default()).unwrap(), 100);
        let zero = ListOptions {
            limit: 0,
            ..ListOptions::default()
        };
        assert_eq!(page_limit(&zero).unwrap(), 100);
        let big = ListOptions {
            limit: 1001,
            ..ListOptions::default()
        };
        assert!(page_limit(&big).is_err());
    }

    #[test]
    fn calls_without_a_session_fail_cleanly() {
        let core = offline_core();
        let runtime = tokio::runtime::Runtime::new().unwrap();
        runtime.block_on(async {
            assert!(matches!(
                core.put("/pub/x".into(), vec![1]).await,
                Err(CoreError::NotSignedIn)
            ));
            assert!(matches!(
                core.tag_place("geo:1,1".into(), "x".into()).await,
                Err(CoreError::NotSignedIn)
            ));
            assert!(core.current_session().await.is_none());
            assert!(core.sign_out().await.is_ok());
            assert!(matches!(
                core.poll_sign_in().await,
                Err(CoreError::Auth { .. })
            ));
        });
    }

    #[test]
    fn sign_in_flow_starts_offline_and_cancels() {
        let core = offline_core();
        let request = core.start_sign_in().unwrap();
        let url = request.authorization_url();
        assert!(url.starts_with("pubkyauth://signin_grant?"), "{url}");
        assert!(url.contains("cid=pubky.maps"), "{url}");
        assert_eq!(relay_of(&request).as_deref(), Some(DEAD_RELAY), "{url}");
        assert!(url.contains("pubkymaps"), "{url}");
        assert!(
            url.contains("%2Fpub%2Fsocial%2Fv1%2Ftags%2F") || url.contains("/pub/social/v1/tags/"),
            "{url}"
        );
        assert!(core.has_pending_sign_in());
        assert_eq!(request.flow_type(), AuthFlowType::SignIn);

        // The saved state resumes the same flow.
        let resumed = core.resume_sign_in(request.pending_state()).unwrap();
        assert_eq!(resumed.authorization_url(), url);
        assert_eq!(resumed.callback_nonce(), request.callback_nonce());
        assert_eq!(
            core.current_sign_in().map(|r| r.authorization_url()),
            Some(url.clone())
        );

        core.cancel_sign_in();
        assert!(!core.has_pending_sign_in());
        let runtime = tokio::runtime::Runtime::new().unwrap();
        runtime.block_on(async {
            assert!(matches!(
                core.await_sign_in().await,
                Err(CoreError::Auth { .. })
            ));
        });
    }

    #[test]
    fn unreachable_relays_switch_then_fail_as_network() {
        let core = core_with_relays(&[DEAD_RELAY, DEAD_RELAY_2]);
        let first = core.start_sign_in().unwrap();
        let runtime = tokio::runtime::Runtime::new().unwrap();
        runtime.block_on(async {
            let event = tokio::time::timeout(Duration::from_secs(30), core.await_sign_in())
                .await
                .expect("the first relay is given up in time")
                .unwrap();
            let SignInEvent::RelayChanged { request } = event else {
                panic!("expected a relay change, got {event:?}");
            };
            assert_eq!(relay_of(&request).as_deref(), Some(DEAD_RELAY_2));
            assert_ne!(request.authorization_url(), first.authorization_url());
            assert_ne!(request.callback_nonce(), first.callback_nonce());
            assert_eq!(
                core.current_sign_in().map(|r| r.authorization_url()),
                Some(request.authorization_url())
            );
            // The new state resumes the new link.
            let resumed = core.resume_sign_in(request.pending_state()).unwrap();
            assert_eq!(resumed.authorization_url(), request.authorization_url());

            let err = tokio::time::timeout(Duration::from_secs(30), core.await_sign_in())
                .await
                .expect("the last relay is given up in time")
                .unwrap_err();
            assert!(
                matches!(&err, CoreError::Network { reason } if reason.contains("unreachable")),
                "{err:?}"
            );
        });
        assert!(!core.has_pending_sign_in());
        assert!(core.current_sign_in().is_none());
    }

    /// A relay that accepts connections and never answers (dropped packets, a stalled
    /// proxy). Returns its inbox URL.
    async fn black_hole_relay() -> String {
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let address = listener.local_addr().unwrap();
        tokio::spawn(async move {
            let mut held = Vec::new();
            while let Ok((socket, _)) = listener.accept().await {
                held.push(socket);
            }
        });
        format!("http://{address}/inbox")
    }

    /// A relay host that answers every request with 403 (a block page). Returns its inbox URL.
    async fn forbidden_relay() -> String {
        use tokio::io::{AsyncReadExt, AsyncWriteExt};
        let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
        let address = listener.local_addr().unwrap();
        tokio::spawn(async move {
            while let Ok((mut socket, _)) = listener.accept().await {
                tokio::spawn(async move {
                    let mut buf = [0_u8; 4096];
                    let _ = socket.read(&mut buf).await;
                    let _ = socket
                        .write_all(
                            b"HTTP/1.1 403 Forbidden\r\ncontent-type: text/html\r\ncontent-length: 21\r\nconnection: close\r\n\r\n<h1>Blocked here</h1>",
                        )
                        .await;
                });
            }
        });
        format!("http://{address}/inbox")
    }

    /// Waits for the sign-in to leave its first relay; returns the new relay and the time.
    async fn wait_for_switch(core: &Arc<PubkyMapsCore>) -> (Option<String>, Duration) {
        let started = std::time::Instant::now();
        let event = tokio::time::timeout(Duration::from_secs(60), core.await_sign_in())
            .await
            .expect("the bad relay is given up in time")
            .unwrap();
        let SignInEvent::RelayChanged { request } = event else {
            panic!("expected a relay change, got {event:?}");
        };
        (relay_of(&request), started.elapsed())
    }

    #[test]
    fn a_relay_that_never_answers_is_left_for_the_next() {
        let runtime = tokio::runtime::Runtime::new().unwrap();
        runtime.block_on(async {
            let silent = black_hole_relay().await;
            let mut config = default_core_config();
            config.dht_enabled = false;
            config.pkarr_relays = vec!["http://127.0.0.1:9".into()];
            config.auth_relay_urls = vec![silent, DEAD_RELAY_2.into()];
            // The SDK's own relay requests time out and are retried forever: only the probe
            // notices this relay.
            config.request_timeout_ms = 2_000;
            let core = PubkyMapsCore::create(config).await.unwrap();
            core.start_sign_in().unwrap();
            let (relay, took) = wait_for_switch(&core).await;
            assert_eq!(relay.as_deref(), Some(DEAD_RELAY_2));
            assert!(took < Duration::from_secs(30), "{took:?}");
        });
    }

    #[test]
    fn a_relay_that_answers_403_is_left_for_the_next() {
        let runtime = tokio::runtime::Runtime::new().unwrap();
        runtime.block_on(async {
            let blocked = forbidden_relay().await;
            let core = PubkyMapsCore::create(offline_config(&[blocked.as_str(), DEAD_RELAY_2]))
                .await
                .unwrap();
            core.start_sign_in().unwrap();
            let (relay, took) = wait_for_switch(&core).await;
            assert_eq!(relay.as_deref(), Some(DEAD_RELAY_2));
            assert!(took < Duration::from_secs(30), "{took:?}");
        });
    }

    #[test]
    fn create_never_blocks_the_caller_on_dns() {
        // DHT on with a bootstrap host that cannot be resolved: the lookup runs on the core's
        // own thread, so the first poll of `create` returns at once.
        let mut config = offline_config(&[DEAD_RELAY]);
        config.dht_enabled = true;
        config.dht_bootstrap_nodes = vec!["bootstrap.unresolvable.invalid:6881".into()];
        let mut create = Box::pin(PubkyMapsCore::create(config));
        let mut cx = std::task::Context::from_waker(std::task::Waker::noop());
        let started = std::time::Instant::now();
        let first = create.as_mut().poll(&mut cx);
        let took = started.elapsed();
        assert!(
            took < Duration::from_millis(500),
            "first poll took {took:?}"
        );
        // Pending: the client (and its DNS lookups) is built on another thread. A client built
        // inline, before the first await, would make the first poll Ready.
        assert!(
            first.is_pending(),
            "create built the client on the caller's thread"
        );
        let core = tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .unwrap()
            .block_on(create)
            .unwrap();
        assert!(core.current_sign_in().is_none());
    }

    #[test]
    fn no_session_secret_without_a_session() {
        let core = offline_core();
        let runtime = tokio::runtime::Runtime::new().unwrap();
        assert!(runtime.block_on(core.current_session_secret()).is_none());
    }

    #[test]
    fn polling_reports_the_relay_change_too() {
        let core = core_with_relays(&[DEAD_RELAY, DEAD_RELAY_2]);
        core.start_sign_in().unwrap();
        let runtime = tokio::runtime::Runtime::new().unwrap();
        runtime.block_on(async {
            let mut events = Vec::new();
            let end = loop {
                match core.poll_sign_in().await {
                    Ok(SignInEvent::Waiting) => {}
                    Ok(SignInEvent::RelayChanged { request }) => {
                        events.push(relay_of(&request));
                    }
                    Ok(SignInEvent::SignedIn { .. }) => panic!("no relay works"),
                    Err(err) => break err,
                }
                assert!(events.len() <= 1, "{events:?}");
                tokio::time::sleep(Duration::from_millis(20)).await;
            };
            assert_eq!(events, vec![Some(DEAD_RELAY_2.to_string())]);
            assert!(matches!(end, CoreError::Network { .. }), "{end:?}");
        });
    }

    #[test]
    fn cancel_wins_over_relay_retries() {
        // The relay refuses connections, so the wait sits in its retry loop when the user
        // cancels; the restart must not bring the cancelled flow back.
        let core = core_with_relays(&[DEAD_RELAY, DEAD_RELAY_2]);
        let runtime = tokio::runtime::Runtime::new().unwrap();
        runtime.block_on(async {
            core.start_sign_in().unwrap();
            let waiting = {
                let core = Arc::clone(&core);
                tokio::spawn(async move { core.await_sign_in().await })
            };
            tokio::time::sleep(Duration::from_millis(150)).await;
            core.cancel_sign_in();
            let outcome = tokio::time::timeout(Duration::from_secs(10), waiting)
                .await
                .expect("the wait ends after cancel")
                .unwrap();
            assert!(matches!(outcome, Err(CoreError::Cancelled)), "{outcome:?}");
            assert!(!core.has_pending_sign_in());
        });
    }

    #[test]
    fn sign_up_needs_a_homeserver_key() {
        let core = offline_core();
        assert!(matches!(
            core.start_sign_up("nope".into(), None),
            Err(CoreError::Validation { .. })
        ));
        let request = core
            .start_sign_up(
                "8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo".into(),
                Some("AAAA-BBBB-CCCC".into()),
            )
            .unwrap();
        assert!(
            request
                .authorization_url()
                .starts_with("pubkyauth://signup_grant?")
        );
        assert_eq!(request.flow_type(), AuthFlowType::SignUp);
    }

    #[test]
    fn restore_rejects_garbage_without_echoing_it() {
        let core = offline_core();
        let runtime = tokio::runtime::Runtime::new().unwrap();
        let err = runtime
            .block_on(
                core.restore_session(SecretValue::new("pubky-grant-credential-v1.garbage".into())),
            )
            .unwrap_err();
        assert!(!err.to_string().contains("garbage"), "{err}");
    }

    mod exchange {
        //! A sign-in whose exchange is held by the test gate: what happens to the result
        //! when the caller goes away, the user cancels, or starts another sign-in meanwhile.
        //! Needs Postgres like the testnet integration tests.

        use super::*;
        use crate::signin::ExchangeGate;
        use pubky_testnet::EphemeralTestnet;
        use pubky_testnet::pubky::{Keypair, PubkySigner};

        async fn setup() -> (EphemeralTestnet, PubkySigner) {
            let testnet = EphemeralTestnet::builder()
                .with_http_relay()
                .build()
                .await
                .expect("testnet starts (is Postgres reachable?)");
            let ring = testnet.sdk().unwrap().signer(Keypair::random());
            ring.signup(&testnet.homeserver_app().public_key(), None)
                .await
                .unwrap();
            (testnet, ring)
        }

        fn testnet_relay(testnet: &EphemeralTestnet) -> String {
            format!("{}inbox", testnet.http_relay().local_url())
        }

        /// A core on the testnet with these auth relays.
        async fn core_on(testnet: &EphemeralTestnet, relays: Vec<String>) -> Arc<PubkyMapsCore> {
            let mut config = default_core_config();
            config.pkarr_relays = Vec::new();
            config.dht_bootstrap_nodes = testnet
                .testnet
                .dht_bootstrap_nodes()
                .iter()
                .map(ToString::to_string)
                .collect();
            config.auth_relay_urls = relays;
            config.request_timeout_ms = 10_000;
            PubkyMapsCore::create(config).await.unwrap()
        }

        async fn gated_core(testnet: &EphemeralTestnet) -> (Arc<PubkyMapsCore>, Arc<ExchangeGate>) {
            let core = core_on(testnet, vec![testnet_relay(testnet)]).await;
            let gate = Arc::new(ExchangeGate::default());
            core.inner.sign_ins.set_gate(Some(Arc::clone(&gate)));
            (core, gate)
        }

        /// Waits until the core revoked a result, then checks its grant no longer works.
        async fn assert_revoked(testnet: &EphemeralTestnet, core: &Arc<PubkyMapsCore>) {
            let secret = tokio::time::timeout(Duration::from_secs(20), async {
                loop {
                    if let Some(secret) = core.inner.sign_ins.revoked_secrets().pop() {
                        return secret;
                    }
                    tokio::time::sleep(Duration::from_millis(50)).await;
                }
            })
            .await
            .expect("the result is revoked");
            let other = gated_core(testnet).await.0;
            let err = other.restore_session(secret).await.unwrap_err();
            assert!(matches!(err, CoreError::Auth { .. }), "{err:?}");
        }

        /// A second user on the testnet.
        async fn another_ring(testnet: &EphemeralTestnet) -> PubkySigner {
            let ring = testnet.sdk().unwrap().signer(Keypair::random());
            ring.signup(&testnet.homeserver_app().public_key(), None)
                .await
                .unwrap();
            ring
        }

        /// A full sign-in through `await_sign_in`.
        async fn signed_in_as(core: &Arc<PubkyMapsCore>, ring: &PubkySigner) -> SignedIn {
            let request = core.start_sign_in().unwrap();
            ring.approve_auth(&request.authorization_url())
                .await
                .unwrap();
            match tokio::time::timeout(Duration::from_secs(60), core.await_sign_in())
                .await
                .unwrap()
                .unwrap()
            {
                SignInEvent::SignedIn { result } => result,
                other => panic!("expected a sign-in, got {other:?}"),
            }
        }

        /// Starts a wait, lets Ring approve, and returns once the exchange is under way.
        async fn approved_and_exchanging(
            core: &Arc<PubkyMapsCore>,
            gate: &ExchangeGate,
            ring: &PubkySigner,
        ) -> tokio::task::JoinHandle<Result<SignInEvent, CoreError>> {
            let request = core.start_sign_in().unwrap();
            let waiting = {
                let core = Arc::clone(core);
                tokio::spawn(async move { core.await_sign_in().await })
            };
            ring.approve_auth(&request.authorization_url())
                .await
                .unwrap();
            tokio::time::timeout(Duration::from_secs(60), gate.reached.notified())
                .await
                .expect("the exchange starts");
            waiting
        }

        /// Ends the wait the way a cancelled coroutine does and returns once it is gone.
        /// `abort` only asks: until the task is dropped (which aborts the core's task too),
        /// the wait still runs and takes the result as soon as the exchange is released.
        async fn abort_wait(waiting: tokio::task::JoinHandle<Result<SignInEvent, CoreError>>) {
            waiting.abort();
            let ended = waiting
                .await
                .expect_err("the wait cannot finish while the exchange is held");
            assert!(ended.is_cancelled(), "{ended:?}");
        }

        #[tokio::test(flavor = "multi_thread", worker_threads = 2)]
        #[pubky_testnet::test]
        #[ignore = "needs Postgres: set TEST_PUBKY_CONNECTION_STRING and run with --include-ignored"]
        async fn cancelled_during_exchange_is_parked_not_installed() {
            let (testnet, ring) = setup().await;
            let (core, gate) = gated_core(&testnet).await;
            let waiting = approved_and_exchanging(&core, &gate, &ring).await;

            // The coroutine goes away and the user taps cancel while the exchange runs.
            abort_wait(waiting).await;
            core.cancel_sign_in();
            gate.release.notify_one();
            tokio::time::timeout(Duration::from_secs(10), async {
                while !core.has_pending_sign_in() {
                    tokio::time::sleep(Duration::from_millis(20)).await;
                }
            })
            .await
            .expect("the result is parked");
            assert!(
                core.current_session().await.is_none(),
                "a parked result is not installed before it is handed out"
            );

            let event = core.poll_sign_in().await.unwrap();
            let SignInEvent::SignedIn { result } = event else {
                panic!("expected the parked result, got {event:?}");
            };
            assert_eq!(result.info.public_key, ring.public_key().z32());
            let session = core.current_session().await.unwrap();
            assert_eq!(
                session, result.info,
                "the core runs as the account the app received"
            );
            assert!(!core.has_pending_sign_in());

            // The secret the app got is the one that works, and the core gives it again.
            let again = core.current_session_secret().await.unwrap();
            assert_eq!(again.expose(), result.secret.expose());
            let other = gated_core(&testnet).await.0;
            let restored = other.restore_session(result.secret).await.unwrap();
            assert_eq!(restored.public_key, result.info.public_key);
        }

        #[tokio::test(flavor = "multi_thread", worker_threads = 2)]
        #[pubky_testnet::test]
        #[ignore = "needs Postgres: set TEST_PUBKY_CONNECTION_STRING and run with --include-ignored"]
        async fn replaced_during_exchange_is_not_installed() {
            let (testnet, ring) = setup().await;
            let (core, gate) = gated_core(&testnet).await;
            let waiting = approved_and_exchanging(&core, &gate, &ring).await;

            // The user starts another sign-in while the first exchange runs.
            let second = core.start_sign_in().unwrap();
            gate.release.notify_one();
            let first = tokio::time::timeout(Duration::from_secs(10), waiting)
                .await
                .unwrap()
                .unwrap();
            assert!(matches!(first, Err(CoreError::Cancelled)), "{first:?}");
            assert!(core.current_session().await.is_none());
            assert!(matches!(
                core.poll_sign_in().await.unwrap(),
                SignInEvent::Waiting
            ));
            assert_eq!(
                core.current_sign_in().map(|r| r.authorization_url()),
                Some(second.authorization_url())
            );
            assert_revoked(&testnet, &core).await;
        }

        #[tokio::test(flavor = "multi_thread", worker_threads = 2)]
        #[pubky_testnet::test]
        #[ignore = "needs Postgres: set TEST_PUBKY_CONNECTION_STRING and run with --include-ignored"]
        async fn a_new_sign_in_revokes_an_uncollected_result() {
            let (testnet, ring) = setup().await;
            let (core, gate) = gated_core(&testnet).await;
            let waiting = approved_and_exchanging(&core, &gate, &ring).await;
            abort_wait(waiting).await;
            core.cancel_sign_in();
            gate.release.notify_one();
            tokio::time::timeout(Duration::from_secs(10), async {
                while !core.has_pending_sign_in() {
                    tokio::time::sleep(Duration::from_millis(20)).await;
                }
            })
            .await
            .expect("the result is parked");

            core.start_sign_in().unwrap();
            assert!(core.current_session().await.is_none());
            assert!(matches!(
                core.poll_sign_in().await.unwrap(),
                SignInEvent::Waiting
            ));
            assert_revoked(&testnet, &core).await;
        }

        #[tokio::test(flavor = "multi_thread", worker_threads = 2)]
        #[pubky_testnet::test]
        #[ignore = "needs Postgres: set TEST_PUBKY_CONNECTION_STRING and run with --include-ignored"]
        async fn an_approval_taken_during_a_failing_probe_is_not_lost() {
            use crate::signin::{ProbeHook, RELAY_FAILURES_BEFORE_SWITCH};
            let (testnet, ring) = setup().await;
            let core = core_on(
                &testnet,
                vec![testnet_relay(&testnet), DEAD_RELAY_2.to_string()],
            )
            .await;
            // Every probe fails, and the next failure is the one that leaves the relay.
            let hook = Arc::new(ProbeHook {
                started: tokio::sync::Notify::new(),
                release: tokio::sync::Notify::new(),
                healthy: false,
            });
            core.inner.sign_ins.set_probe_hook(Some(Arc::clone(&hook)));
            let request = core.start_sign_in().unwrap();
            core.inner
                .sign_ins
                .set_relay_failures(RELAY_FAILURES_BEFORE_SWITCH - 1);
            let waiting = {
                let core = Arc::clone(&core);
                tokio::spawn(async move { core.await_sign_in().await })
            };
            tokio::time::timeout(Duration::from_secs(30), hook.started.notified())
                .await
                .expect("a probe starts");
            // Ring approves while the probe runs; the listener takes the approval off the
            // relay (and acknowledges it there) before the probe fails.
            ring.approve_auth(&request.authorization_url())
                .await
                .unwrap();
            tokio::time::sleep(Duration::from_secs(2)).await;
            hook.release.notify_one();
            let event = tokio::time::timeout(Duration::from_secs(60), waiting)
                .await
                .unwrap()
                .unwrap()
                .unwrap();
            let SignInEvent::SignedIn { result } = event else {
                panic!("the approval must sign in, not move to another relay: {event:?}");
            };
            assert_eq!(result.info.public_key, ring.public_key().z32());
            assert!(core.current_sign_in().is_none());
        }

        #[tokio::test(flavor = "multi_thread", worker_threads = 2)]
        #[pubky_testnet::test]
        #[ignore = "needs Postgres: set TEST_PUBKY_CONNECTION_STRING and run with --include-ignored"]
        async fn revalidate_keeps_a_session_installed_meanwhile() {
            let (testnet, ring_a) = setup().await;
            let ring_b = another_ring(&testnet).await;
            let core = core_on(&testnet, vec![testnet_relay(&testnet)]).await;
            let a = signed_in_as(&core, &ring_a).await;

            // Another process takes A's grant and revokes it: A is no longer valid here.
            let other = core_on(&testnet, vec![testnet_relay(&testnet)]).await;
            other.restore_session(Arc::clone(&a.secret)).await.unwrap();
            other.sign_out().await.unwrap();

            let gate = Arc::new(ExchangeGate::default());
            *lock(&core.inner.revalidate_gate) = Some(Arc::clone(&gate));
            let revalidating = {
                let core = Arc::clone(&core);
                tokio::spawn(async move { core.revalidate_session().await })
            };
            tokio::time::timeout(Duration::from_secs(30), gate.reached.notified())
                .await
                .expect("the homeserver answered");
            // B signs in while the revalidation of A is still under way.
            let b = signed_in_as(&core, &ring_b).await;
            gate.release.notify_one();
            let outcome = revalidating.await.unwrap().unwrap();
            assert!(outcome.is_none(), "A was revoked: {outcome:?}");
            let session = core.current_session().await.expect("B stays signed in");
            assert_eq!(session.public_key, b.info.public_key);
        }
    }
}
