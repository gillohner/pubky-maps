//! Typed posts (experimental): small structured facts about places, written as `maps`
//! posts under `/pub/maps/v1/posts/{postId}/{editId}.json`.
//!
//! The app uses them only behind its Settings switch "Typed posts (experimental)". They are
//! built and validated by the namespaced-posts fork of the specs (`pubky-social-specs-maps`);
//! every other object stays on the released specs crate. The format may change.

use std::future::Future;
use std::sync::Arc;

use pubky::SessionStorage;
use pubky_social_specs_maps::{
    self as specs, MAPS_NAMESPACE, MapsDocument, MapsPlaceLink, MapsPost, NamespacedPost,
    NamespacedPostBody, PubkyId, Root,
};

use crate::core::{ListOptions, PubkyMapsCore};
use crate::error::CoreError;
use crate::objects::BuiltObject;
use crate::place::{OsmElement, geo_place_uri, normalize_place_uri};

/// The folder of the user's typed posts.
pub const TYPED_POSTS_DIR: &str = "/pub/maps/v1/posts/";

/// The capability the sign-in asks for when typed posts are switched on.
pub(crate) fn typed_posts_scope() -> String {
    TYPED_POSTS_DIR.to_string()
}

/// Whether granted capabilities (`scope:actions`, as `SessionInfo.capabilities`) let the app
/// write typed posts: a write capability on `/pub/maps/v1/posts/` or a folder above it.
#[uniffi::export]
pub fn grants_typed_posts(capabilities: Vec<String>) -> bool {
    capabilities.iter().any(|capability| {
        let Some((scope, actions)) = capability.rsplit_once(':') else {
            return false;
        };
        scope.ends_with('/') && TYPED_POSTS_DIR.starts_with(scope) && actions.contains('w')
    })
}

/// The kinds of typed posts.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum TypedPostKind {
    Paid,
    Condition,
    Found,
    Access,
    Review,
}

/// How someone paid with Bitcoin.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum PaidMethod {
    Lightning,
    Onchain,
    Both,
}

/// What a condition is about.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum ConditionSubject {
    Water,
    Toilet,
    Trail,
    Bench,
    Shelter,
    Other,
}

/// The state a condition reports.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum ConditionState {
    Ok,
    Closed,
    Dirty,
    Broken,
    Dry,
}

/// How a place's entrance is reached.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum AccessEntrance {
    StepFree,
    Steps,
    Ramp,
}

/// Where a `found` post says the species was.
#[derive(Debug, Clone, Copy, PartialEq, uniffi::Enum)]
pub enum FoundSpot {
    /// The place's own link, only when it is an OpenStreetMap way or relation (an area: a park, a
    /// forest): a link that names a point (`geo:`, a map app's link, an OSM node) would publish that
    /// point exactly.
    Place,
    /// The point rounded to about 1 km, written with `;u=1000`.
    Coarse { lat: f64, lon: f64 },
    /// The point itself (5 fraction digits), only when the user chooses it.
    Exact { lat: f64, lon: f64 },
}

/// What the user entered for one typed post.
#[derive(Debug, Clone, PartialEq, uniffi::Enum)]
pub enum TypedPostDraft {
    Paid {
        method: PaidMethod,
    },
    /// `expires_at_ms`: `None` = the subject's default lifetime from now.
    Condition {
        subject: ConditionSubject,
        state: ConditionState,
        note: Option<String>,
        expires_at_ms: Option<i64>,
    },
    Found {
        taxon: String,
        common: Option<String>,
        count: Option<u32>,
        spot: FoundSpot,
    },
    Access {
        entrance: Option<AccessEntrance>,
        toilet: Option<bool>,
        note: Option<String>,
    },
    Review {
        rating: u8,
        text: Option<String>,
    },
}

/// Where a typed post's place link points, as far as a map can use it.
#[derive(Debug, Clone, PartialEq, uniffi::Enum)]
pub enum TypedPlace {
    /// A `geo:` point; `uncertainty_m` is its `u` (`None`: unknown precision).
    Geo {
        lat: f64,
        lon: f64,
        uncertainty_m: Option<f64>,
    },
    /// An OpenStreetMap element.
    Osm { element: OsmElement, id: u64 },
    /// Another link (a pasted map link, a web page).
    Other,
}

/// What a typed post says.
#[derive(Debug, Clone, PartialEq, uniffi::Enum)]
pub enum TypedPostContent {
    /// `at_ms`: when the payment was, the post's own time when the post does not say.
    Paid {
        method: PaidMethod,
        at_ms: i64,
    },
    Condition {
        subject: ConditionSubject,
        state: ConditionState,
        note: Option<String>,
        expires_at_ms: i64,
    },
    Found {
        taxon: String,
        common: Option<String>,
        count: Option<u32>,
    },
    Access {
        entrance: Option<AccessEntrance>,
        toilet: Option<bool>,
        note: Option<String>,
    },
    Review {
        rating: u8,
        text: Option<String>,
    },
}

/// One typed post read back (its newest version).
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct TypedPost {
    /// The versionless reference, `pubky://<author>/pub/maps/v1/posts/<postId>`: the post's
    /// address, by which every source of it is merged.
    pub uri: String,
    /// The version's storage path, `/pub/maps/v1/posts/<postId>/<editId>.json`.
    pub path: String,
    pub author: String,
    pub id: String,
    pub edit_id: String,
    /// When the post was made (its id's time), Unix milliseconds.
    pub created_at_ms: i64,
    /// The place link the post is about (or, for `found`, where it was found).
    pub parent: String,
    pub place: TypedPlace,
    pub content: TypedPostContent,
}

/// The user's typed posts, newest first, and how many folders held no readable one.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct TypedPostScan {
    pub posts: Vec<TypedPost>,
    pub unreadable: u32,
}

/// How long a condition of `subject` stays current when the user does not choose, in ms.
#[uniffi::export]
pub fn condition_default_lifetime_ms(subject: ConditionSubject) -> i64 {
    spec_subject(subject)
        .default_lifetime_micros()
        .map_or(7 * 24 * 3_600_000, |micros| micros / 1000)
}

/// The place link a `found` post at `spot` gets, for the place `place`: the place's own link,
/// or a `geo:` point. Shown before posting, so the user sees what is published.
#[uniffi::export]
pub fn found_spot_uri(place: String, spot: FoundSpot) -> Result<String, CoreError> {
    match spot {
        FoundSpot::Place => {
            let link = normalize_place_uri(place)?;
            // A way or relation is an area; a node is a point, and its link names it exactly.
            match MapsPlaceLink::parse(&link) {
                Ok(MapsPlaceLink::OsmElement { element, .. })
                    if element != specs::MapsOsmElement::Node =>
                {
                    Ok(link)
                }
                _ => Err(CoreError::validation(
                    "a find is placed at a mapped area or a rounded point, not at a link that names a point",
                )),
            }
        }
        FoundSpot::Coarse { lat, lon } => specs::coarse_geo_uri(lat, lon)
            .ok_or_else(|| CoreError::validation("not a point on the map")),
        FoundSpot::Exact { lat, lon } => geo_place_uri(lat, lon, 5),
    }
}

/// Builds a typed post about `place` (the app's normalised place link) by `author`, its id
/// minted now: the path under `/pub/maps/v1/posts/`, the reference and the JSON to PUT. Pure:
/// the app queues it and `put_typed_post`s it later, to the same path.
#[uniffi::export]
pub fn build_typed_post(
    author: String,
    place: String,
    draft: TypedPostDraft,
) -> Result<BuiltObject, CoreError> {
    let owner = PubkyId::try_from(author.as_str())
        .map_err(|e| CoreError::validation(format!("author: {e}")))?;
    let post = typed_post_of(place, draft)?;
    let minted = post
        .create_version(&owner, None)
        .map_err(CoreError::validation)?;
    let json =
        serde_json::to_string(&post).map_err(|e| CoreError::internal(format!("JSON: {e}")))?;
    Ok(BuiltObject {
        uri: typed_post_uri(&author, &minted.id),
        id: minted.id,
        edit_id: Some(minted.edit_id),
        path: minted.path,
        json,
    })
}

/// Reads one stored typed post version: `version_uri` is
/// `pubky://<author>/pub/maps/v1/posts/<postId>/<editId>.json`, `bytes` what is stored there.
/// Every rule of the `maps` kinds is checked; a post that breaks one is refused.
#[uniffi::export]
pub fn read_typed_post(version_uri: String, bytes: Vec<u8>) -> Result<TypedPost, CoreError> {
    let read =
        NamespacedPost::from_path_and_bytes(&version_uri, &bytes).map_err(CoreError::validation)?;
    let author = read
        .owner
        .as_ref()
        .map(ToString::to_string)
        .ok_or_else(|| CoreError::validation("a typed post is read by its pubky:// address"))?;
    if read.namespace != MAPS_NAMESPACE || read.root != Root::Pub {
        return Err(CoreError::validation("not a typed post"));
    }
    let NamespacedPostBody::Maps(post) = &read.body else {
        return Err(CoreError::validation("not a typed post"));
    };
    let created_micros =
        specs::validate_timestamp_id_format(&read.id).map_err(CoreError::validation)?;
    let parent = post
        .parent
        .clone()
        .ok_or_else(|| CoreError::validation("a typed post names its place"))?;
    let place = match MapsPlaceLink::parse(&parent).map_err(CoreError::validation)? {
        MapsPlaceLink::Geo {
            lat,
            lon,
            uncertainty_m,
        } => TypedPlace::Geo {
            lat,
            lon,
            uncertainty_m,
        },
        MapsPlaceLink::OsmElement { element, id } => TypedPlace::Osm {
            element: match element {
                specs::MapsOsmElement::Node => OsmElement::Node,
                specs::MapsOsmElement::Way => OsmElement::Way,
                specs::MapsOsmElement::Relation => OsmElement::Relation,
            },
            id,
        },
        _ => TypedPlace::Other,
    };
    let content = content_of(post, created_micros)?;
    let path = specs::MapsPost::create_path_in(&read.id, &read.edit_id, read.label.as_deref());
    Ok(TypedPost {
        uri: typed_post_uri(&author, &read.id),
        path,
        author,
        id: read.id,
        edit_id: read.edit_id,
        created_at_ms: created_micros / 1000,
        parent,
        place,
        content,
    })
}

fn typed_post_uri(author: &str, id: &str) -> String {
    format!("pubky://{author}{TYPED_POSTS_DIR}{id}")
}

fn spec_subject(subject: ConditionSubject) -> specs::MapsConditionSubject {
    use specs::MapsConditionSubject as S;
    match subject {
        ConditionSubject::Water => S::Water,
        ConditionSubject::Toilet => S::Toilet,
        ConditionSubject::Trail => S::Trail,
        ConditionSubject::Bench => S::Bench,
        ConditionSubject::Shelter => S::Shelter,
        ConditionSubject::Other => S::Other,
    }
}

fn typed_post_of(place: String, draft: TypedPostDraft) -> Result<MapsPost, CoreError> {
    use specs::{MapsConditionState as St, MapsEntrance as E, MapsPaymentMethod as M};
    Ok(match draft {
        TypedPostDraft::Paid { method } => {
            let method = match method {
                PaidMethod::Lightning => M::Lightning,
                PaidMethod::Onchain => M::Onchain,
                PaidMethod::Both => M::Both,
            };
            MapsPost::new_paid(method, None, normalize_place_uri(place)?)
        }
        TypedPostDraft::Condition {
            subject,
            state,
            note,
            expires_at_ms,
        } => {
            let state = match state {
                ConditionState::Ok => St::Ok,
                ConditionState::Closed => St::Closed,
                ConditionState::Dirty => St::Dirty,
                ConditionState::Broken => St::Broken,
                ConditionState::Dry => St::Dry,
            };
            MapsPost::new_condition(
                spec_subject(subject),
                state,
                note,
                expires_at_ms.map(|ms| ms.saturating_mul(1000)),
                normalize_place_uri(place)?,
            )
        }
        TypedPostDraft::Found {
            taxon,
            common,
            count,
            spot,
        } => MapsPost::new_found(
            taxon,
            common,
            count.map(i64::from),
            found_spot_uri(place, spot)?,
        ),
        TypedPostDraft::Access {
            entrance,
            toilet,
            note,
        } => {
            let entrance = entrance.map(|entrance| match entrance {
                AccessEntrance::StepFree => E::StepFree,
                AccessEntrance::Steps => E::Steps,
                AccessEntrance::Ramp => E::Ramp,
            });
            MapsPost::new_access(entrance, toilet, note, normalize_place_uri(place)?)
        }
        TypedPostDraft::Review { rating, text } => {
            MapsPost::new_review(i64::from(rating), text, normalize_place_uri(place)?)
        }
    })
}

fn content_of(post: &MapsPost, created_micros: i64) -> Result<TypedPostContent, CoreError> {
    use specs::MapsPaymentMethod as M;
    use specs::{MapsConditionState as St, MapsConditionSubject as S, MapsEntrance as E};
    let unknown = || CoreError::validation("a typed post with a value this version does not know");
    Ok(match post.document().map_err(CoreError::validation)? {
        MapsDocument::Paid(doc) => TypedPostContent::Paid {
            method: match doc.method {
                M::Lightning => PaidMethod::Lightning,
                M::Onchain => PaidMethod::Onchain,
                M::Both => PaidMethod::Both,
                _ => return Err(unknown()),
            },
            at_ms: doc.at.unwrap_or(created_micros) / 1000,
        },
        MapsDocument::Condition(doc) => TypedPostContent::Condition {
            subject: match doc.subject {
                S::Water => ConditionSubject::Water,
                S::Toilet => ConditionSubject::Toilet,
                S::Trail => ConditionSubject::Trail,
                S::Bench => ConditionSubject::Bench,
                S::Shelter => ConditionSubject::Shelter,
                S::Other => ConditionSubject::Other,
                _ => return Err(unknown()),
            },
            state: match doc.state {
                St::Ok => ConditionState::Ok,
                St::Closed => ConditionState::Closed,
                St::Dirty => ConditionState::Dirty,
                St::Broken => ConditionState::Broken,
                St::Dry => ConditionState::Dry,
                _ => return Err(unknown()),
            },
            note: doc.note,
            expires_at_ms: doc.expires_at / 1000,
        },
        MapsDocument::Found(doc) => TypedPostContent::Found {
            taxon: doc.taxon,
            common: doc.common,
            count: doc.count.and_then(|count| u32::try_from(count).ok()),
        },
        MapsDocument::Access(doc) => TypedPostContent::Access {
            entrance: match doc.entrance {
                None => None,
                Some(E::StepFree) => Some(AccessEntrance::StepFree),
                Some(E::Steps) => Some(AccessEntrance::Steps),
                Some(E::Ramp) => Some(AccessEntrance::Ramp),
                Some(_) => return Err(unknown()),
            },
            toilet: doc.toilet,
            note: doc.note,
        },
        MapsDocument::Review(doc) => TypedPostContent::Review {
            rating: u8::try_from(doc.rating).map_err(|_| unknown())?,
            text: doc.text,
        },
        _ => return Err(unknown()),
    })
}

/// The post id of a post folder path (`/pub/maps/v1/posts/<id>/`), if it is one.
fn folder_id(path: &str) -> Option<String> {
    let id = path.strip_prefix(TYPED_POSTS_DIR)?.strip_suffix('/')?;
    specs::validate_timestamp_id_format(id).ok()?;
    Some(id.to_string())
}

/// The post id of a typed post reference or version path of `author`.
fn own_post_id(author: &str, uri: &str) -> Result<String, CoreError> {
    let prefix = format!("pubky://{author}{TYPED_POSTS_DIR}");
    let rest = uri
        .strip_prefix(&prefix)
        .or_else(|| uri.strip_prefix(TYPED_POSTS_DIR))
        .ok_or_else(|| CoreError::validation("not one of your typed posts"))?;
    let id = rest.split('/').next().unwrap_or_default();
    specs::validate_timestamp_id_format(id).map_err(CoreError::validation)?;
    Ok(id.to_string())
}

/// Most typed posts a scan reads.
pub const MAX_TYPED_POSTS: u32 = 500;
/// Typed posts read at the same time.
const PARALLEL_READS: usize = 8;

/// Where typed posts are read from: the signed-in user's storage, or a fake in tests.
pub(crate) trait TypedPostFolder: Clone + Send + Sync + 'static {
    fn list(
        &self,
        dir: &str,
        options: &ListOptions,
    ) -> impl Future<Output = Result<crate::core::ListPage, CoreError>> + Send;
    fn read(&self, path: &str) -> impl Future<Output = Result<Option<Vec<u8>>, CoreError>> + Send;
}

#[derive(Clone)]
pub(crate) struct OwnTypedPosts(pub SessionStorage);

impl TypedPostFolder for OwnTypedPosts {
    fn list(
        &self,
        dir: &str,
        options: &ListOptions,
    ) -> impl Future<Output = Result<crate::core::ListPage, CoreError>> + Send {
        crate::core::list_own_dir(self.0.clone(), dir.to_string(), options.clone())
    }

    fn read(&self, path: &str) -> impl Future<Output = Result<Option<Vec<u8>>, CoreError>> + Send {
        crate::core::get_optional_owned(self.0.clone(), path.to_string(), MAX_TYPED_POST_BYTES)
    }
}

/// Another user's public typed posts, read without a session.
#[derive(Clone)]
pub(crate) struct PublicTypedPosts {
    pub pubky: pubky::Pubky,
    pub user: String,
}

impl TypedPostFolder for PublicTypedPosts {
    fn list(
        &self,
        dir: &str,
        options: &ListOptions,
    ) -> impl Future<Output = Result<crate::core::ListPage, CoreError>> + Send {
        crate::core::list_public_dir(
            self.pubky.clone(),
            self.user.clone(),
            dir.to_string(),
            options.clone(),
        )
    }

    fn read(&self, path: &str) -> impl Future<Output = Result<Option<Vec<u8>>, CoreError>> + Send {
        crate::core::get_public_optional(
            self.pubky.clone(),
            format!("pubky://{}{path}", self.user),
            MAX_TYPED_POST_BYTES,
        )
    }
}

/// The largest typed post version read from another user's homeserver: its document is at most
/// 2000 code points (up to 8000 bytes, escaped at most 6 per byte in JSON), its envelope small.
const MAX_TYPED_POST_BYTES: usize = 64 * 1024;

/// Whether `uri` is exactly the address of a typed post version:
/// `pubky://<pubky>/pub/maps/v1/posts/<postId>/<editId>[-<label>].json`, nothing before, between
/// or after. Checked before any request, so an indexer cannot send the app to another file.
fn is_typed_version_address(uri: &str) -> bool {
    let Some(rest) = uri.strip_prefix("pubky://") else {
        return false;
    };
    let Some((key, path)) = rest.split_once('/') else {
        return false;
    };
    if pubky::PublicKey::try_from(key)
        .map(|k| k.z32())
        .ok()
        .as_deref()
        != Some(key)
    {
        return false;
    }
    let Some(tail) = format!("/{path}")
        .strip_prefix(TYPED_POSTS_DIR)
        .map(str::to_string)
    else {
        return false;
    };
    let Some((id, file)) = tail.split_once('/') else {
        return false;
    };
    let Some(stem) = file.strip_suffix(".json") else {
        return false;
    };
    let edit = stem.split_once('-').map_or(stem, |(edit, _)| edit);
    !file.contains('/')
        && !stem.contains(['?', '#', '%'])
        && specs::validate_timestamp_id_format(id).is_ok()
        && specs::validate_timestamp_id_format(edit).is_ok()
}

/// The author and post id of an exact typed post version address ([`is_typed_version_address`]).
fn typed_version_post(uri: &str) -> Option<(String, String)> {
    if !is_typed_version_address(uri) {
        return None;
    }
    let rest = uri.strip_prefix("pubky://")?;
    let (author, path) = rest.split_once('/')?;
    let id = format!("/{path}")
        .strip_prefix(TYPED_POSTS_DIR)?
        .split('/')
        .next()?
        .to_string();
    Some((author.to_string(), id))
}

/// The folders a user's follows are in: the specs' `social/v1` one and pubky.app's older one.
const FOLLOW_DIRS: [&str; 2] = ["/pub/social/v1/follows/", "/pub/pubky.app/follows/"];

/// Most follows read.
pub const MAX_FOLLOWS: u32 = 500;

/// The pubky a follow file names: `<pubky>.json` (`social/v1`) or `<pubky>` (pubky.app).
fn followed_of(path: &str) -> Option<String> {
    let name = path.rsplit('/').next()?;
    let key = name.strip_suffix(".json").unwrap_or(name);
    pubky::PublicKey::try_from(key).ok().map(|key| key.z32())
}

/// The newest `limit` typed posts of `author` in `folder`, newest first: the newest version of
/// each post folder, read and checked. A version that is not a valid typed post is counted in
/// `unreadable` and left out.
pub(crate) async fn scan_typed_posts<F: TypedPostFolder>(
    folder: F,
    author: &str,
    limit: u32,
) -> Result<TypedPostScan, CoreError> {
    let limit = limit.clamp(1, MAX_TYPED_POSTS) as usize;
    let mut ids = Vec::new();
    let mut options = ListOptions {
        cursor: None,
        limit: 100,
        reverse: true,
        shallow: true,
    };
    loop {
        let page = match folder.list(TYPED_POSTS_DIR, &options).await {
            Ok(page) => page,
            Err(CoreError::NotFound { .. }) => break,
            Err(other) => return Err(other),
        };
        if page.entries.is_empty() {
            break;
        }
        ids.extend(page.entries.iter().filter_map(|e| folder_id(&e.path)));
        if ids.len() >= limit || page.next_cursor.is_none() {
            break;
        }
        options.cursor = page.next_cursor;
    }
    ids.truncate(limit);
    let mut posts = Vec::with_capacity(ids.len());
    let mut unreadable = 0;
    for chunk in ids.chunks(PARALLEL_READS) {
        let mut reads = tokio::task::JoinSet::new();
        for (index, id) in chunk.iter().enumerate() {
            let folder = folder.clone();
            let id = id.clone();
            let author = author.to_string();
            reads.spawn(async move { (index, newest_version(&folder, &author, &id).await) });
        }
        let mut done = Vec::with_capacity(chunk.len());
        while let Some(joined) = reads.join_next().await {
            done.push(joined.map_err(|_| CoreError::internal("a typed post read panicked"))?);
        }
        done.sort_by_key(|(index, _)| *index);
        for (_, read) in done {
            match read? {
                Some(post) => posts.push(post),
                None => unreadable += 1,
            }
        }
    }
    Ok(TypedPostScan { posts, unreadable })
}

/// The newest version of post `id`, `None` when its folder holds no valid typed post.
async fn newest_version<F: TypedPostFolder>(
    folder: &F,
    author: &str,
    id: &str,
) -> Result<Option<TypedPost>, CoreError> {
    let dir = format!("{TYPED_POSTS_DIR}{id}/");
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
    for entry in &page.entries {
        if !entry.path.ends_with(".json") {
            continue;
        }
        let bytes = match folder.read(&entry.path).await {
            Ok(Some(bytes)) => bytes,
            Ok(None) => continue,
            // An oversized newest version is counted as unreadable without falling back to an older
            // version or failing the rest of the scan.
            Err(CoreError::Validation { .. }) => return Ok(None),
            Err(other) => return Err(other),
        };
        let uri = format!("pubky://{author}{}", entry.path);
        return Ok(read_typed_post(uri, bytes).ok());
    }
    Ok(None)
}

#[uniffi::export]
impl PubkyMapsCore {
    /// Writes a typed post built by `build_typed_post` to the signed-in user's homeserver.
    /// Refused (`Validation`) when the path is not a typed post's or this sign-in does not
    /// allow typed posts (the user signs in again with typed posts switched on).
    pub async fn put_typed_post(&self, path: String, json: String) -> Result<(), CoreError> {
        let inner = Arc::clone(&self.inner);
        self.run(async move {
            let session = inner.session()?;
            let author = session.public_key().z32();
            own_post_id(&author, &path)?;
            // The path and the body read back as one valid typed post of this user, so nothing
            // else is ever written through here.
            read_typed_post(format!("pubky://{author}{path}"), json.clone().into_bytes())?;
            check_grant(&session).await?;
            session
                .storage()
                .put(path.as_str(), json.into_bytes())
                .await?;
            Ok(())
        })
        .await
    }

    /// Deletes one of the user's typed posts (`pubky://<me>/pub/maps/v1/posts/<id>`, or a
    /// version path): every version in its folder. A post that is gone is no error.
    pub async fn delete_typed_post(&self, uri: String) -> Result<(), CoreError> {
        let inner = Arc::clone(&self.inner);
        self.run(async move {
            let session = inner.session()?;
            let author = session.public_key().z32();
            let id = own_post_id(&author, &uri)?;
            check_grant(&session).await?;
            let storage = session.storage();
            let dir = format!("{TYPED_POSTS_DIR}{id}/");
            // Listed again after each page is deleted: the deleted ones are gone from the listing.
            let options = ListOptions {
                cursor: None,
                limit: 100,
                reverse: false,
                shallow: false,
            };
            loop {
                let page =
                    match crate::core::list_own_dir(storage.clone(), dir.clone(), options.clone())
                        .await
                    {
                        Ok(page) => page,
                        Err(CoreError::NotFound { .. }) => return Ok(()),
                        Err(other) => return Err(other),
                    };
                if page.entries.is_empty() {
                    return Ok(());
                }
                for entry in page.entries {
                    crate::core::delete_idempotent_owned(storage.clone(), entry.path).await?;
                }
            }
        })
        .await
    }

    /// Another user's newest `limit` typed posts (at most 500), newest first, read from their
    /// homeserver without a session: `user` is their pubky (z-base-32).
    pub async fn list_public_typed_posts(
        &self,
        user: String,
        limit: u32,
    ) -> Result<TypedPostScan, CoreError> {
        let user = pubky::PublicKey::try_from(user.trim())
            .map_err(|e| CoreError::validation(format!("pubky: {e}")))?
            .z32();
        let pubky = self.inner.pubky.clone();
        self.run(async move {
            let folder = PublicTypedPosts {
                pubky,
                user: user.clone(),
            };
            scan_typed_posts(folder, &user, limit).await
        })
        .await
    }

    /// The newest version of the typed post that `version_uri` names
    /// (`pubky://<author>/pub/maps/v1/posts/<postId>/<editId>.json`, as an indexer names it), read
    /// from its author's homeserver (its folder listed, the greatest edit read) and checked by the
    /// specs: an indexer's word is trusted neither for what a post says nor for which version is
    /// current. `NotFound` when the post is gone or holds no valid version.
    pub async fn read_public_typed_post(
        &self,
        version_uri: String,
    ) -> Result<TypedPost, CoreError> {
        let Some((author, id)) = typed_version_post(&version_uri) else {
            return Err(CoreError::validation("not a typed post address"));
        };
        let pubky = self.inner.pubky.clone();
        self.run(async move {
            let folder = PublicTypedPosts {
                pubky,
                user: author.clone(),
            };
            newest_version(&folder, &author, &id)
                .await?
                .ok_or_else(|| CoreError::NotFound {
                    reason: "the typed post is gone".into(),
                })
        })
        .await
    }

    /// The pubkys the signed-in user follows (in `/pub/social/v1/follows/` and pubky.app's
    /// `/pub/pubky.app/follows/`), each once, at most 500.
    pub async fn list_follows(&self) -> Result<Vec<String>, CoreError> {
        let inner = Arc::clone(&self.inner);
        self.run(async move {
            let me = inner.session()?.public_key().z32();
            let mut follows: Vec<String> = Vec::new();
            for dir in FOLLOW_DIRS {
                let mut options = ListOptions {
                    cursor: None,
                    limit: 500,
                    reverse: false,
                    shallow: true,
                };
                loop {
                    let page = match crate::core::list_public_dir(
                        inner.pubky.clone(),
                        me.clone(),
                        dir.to_string(),
                        options.clone(),
                    )
                    .await
                    {
                        Ok(page) => page,
                        Err(CoreError::NotFound { .. }) => break,
                        Err(other) => return Err(other),
                    };
                    if page.entries.is_empty() {
                        break;
                    }
                    for entry in &page.entries {
                        if let Some(key) = followed_of(&entry.path)
                            && key != me
                            && !follows.contains(&key)
                        {
                            follows.push(key);
                        }
                    }
                    if follows.len() >= MAX_FOLLOWS as usize || page.next_cursor.is_none() {
                        break;
                    }
                    options.cursor = page.next_cursor;
                }
            }
            follows.truncate(MAX_FOLLOWS as usize);
            Ok(follows)
        })
        .await
    }

    /// The signed-in user's newest `limit` typed posts (at most 500), newest first.
    pub async fn list_typed_posts(&self, limit: u32) -> Result<TypedPostScan, CoreError> {
        let inner = Arc::clone(&self.inner);
        self.run(async move {
            let session = inner.session()?;
            let author = session.public_key().z32();
            scan_typed_posts(OwnTypedPosts(session.storage()), &author, limit).await
        })
        .await
    }
}

async fn check_grant(session: &pubky::PubkySession) -> Result<(), CoreError> {
    let info = crate::core::session_info_of(session).await;
    if grants_typed_posts(info.capabilities) {
        Ok(())
    } else {
        Err(CoreError::validation(
            "this sign-in does not allow typed posts: sign in again with typed posts switched on",
        ))
    }
}

#[cfg(test)]
mod tests;
