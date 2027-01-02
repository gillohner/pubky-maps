//! Typed posts (experimental): small structured facts about places, written as `maps` posts
//! under `/pub/maps/v1/posts/{postId}/{editId}.json` (`payment`, `condition`, `facts`, `found`),
//! private `route` posts under `/priv/maps/v1/posts/{postId}/{editId}.json`,
//! and social `rating` posts under `/pub/social/v1/posts/{postId}/{editId}.json`.
//!
//! Built and validated by `pubky-maps-specs` and `pubky-social-specs`.

use std::collections::{BTreeMap, HashMap};
use std::future::Future;
use std::sync::Arc;

use pubky::SessionStorage;
use pubky_maps_specs::places::{OsmObject, is_geo_uri, parse_osm_url};
use pubky_maps_specs::{
    ConditionState as SpecConditionState, HazardType as SpecHazardType, MapsPost, MapsPostExt,
    MapsPostKind, PaymentMethod as SpecPaymentMethod, RouteActivity as SpecRouteActivity,
    RouteContent, RouteWaypoint, coarse_geo_uri, decode_polyline5, default_condition_lifetime_days,
    encode_polyline5, exact_geo_uri, read_version as read_maps_version,
};
use pubky_social_specs::traits::Validatable;
use pubky_social_specs::{
    PUB_CTX, PubkyId, PubkySocialPost, PubkySocialPostKind, PubkySocialRatingContent, Root,
    canonicalize_universal, frozen_trim, mint_timestamp_micros, validate_timestamp_id_format,
};

use crate::core::{ListOptions, ListPage, PubkyMapsCore};
use crate::error::CoreError;
use crate::links::MapPoint;
use crate::objects::BuiltObject;
use crate::place::{OsmElement, may_be_map_place, normalize_place_uri};

/// The folder of the user's `maps` typed posts.
pub const TYPED_POSTS_DIR: &str = "/pub/maps/v1/posts/";

/// The folder of the user's private `route` posts (`maps` namespace under `/priv`).
pub const PRIVATE_ROUTES_DIR: &str = "/priv/maps/v1/posts/";

/// The folder of the user's social posts (including `rating` posts).
pub const SOCIAL_POSTS_DIR: &str = "/pub/social/v1/posts/";

/// Most social post folders scanned when looking for `rating` posts per user.
const MAX_SOCIAL_SCAN_FOLDERS: usize = 200;

/// Most private routes a scan reads.
pub const MAX_PRIVATE_ROUTES: u32 = 500;

/// The largest stored private route version read (content cap is 200,000 JSON chars plus escaping).
const MAX_PRIVATE_ROUTE_BYTES: usize = 512 * 1024;

/// The capability the sign-in asks for when typed posts are switched on.
pub(crate) fn typed_posts_scope() -> String {
    TYPED_POSTS_DIR.to_string()
}

/// The private routes capability the sign-in asks for when typed posts are switched on.
pub(crate) fn private_routes_scope() -> String {
    PRIVATE_ROUTES_DIR.to_string()
}

/// Whether granted capabilities (`scope:actions`, as `SessionInfo.capabilities`) let the app
/// write `maps` typed posts: a write capability on `/pub/maps/v1/posts/` or a folder above it.
#[uniffi::export]
pub fn grants_typed_posts(capabilities: Vec<String>) -> bool {
    grants_dir_write(&capabilities, TYPED_POSTS_DIR)
}

/// Whether granted capabilities let the app write private `route` posts under `/priv/maps/v1/posts/`.
#[uniffi::export]
pub fn grants_private_routes(capabilities: Vec<String>) -> bool {
    grants_dir_write(&capabilities, PRIVATE_ROUTES_DIR)
}

fn grants_social_posts(capabilities: &[String]) -> bool {
    grants_dir_write(capabilities, SOCIAL_POSTS_DIR)
}

fn grants_dir_write(capabilities: &[String], dir: &str) -> bool {
    capabilities.iter().any(|capability| {
        let Some((scope, actions)) = capability.rsplit_once(':') else {
            return false;
        };
        scope.ends_with('/') && dir.starts_with(scope) && actions.contains('w')
    })
}

/// The kinds of typed posts.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum TypedPostKind {
    Payment,
    Condition,
    Hazard,
    Found,
    Facts,
    Rating,
}

/// Kind of temporary road or cycleway hazard reported in a `hazard` post.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum HazardType {
    Accident,
    Closure,
    Roadworks,
    Obstacle,
    Congestion,
    Ice,
    Flooding,
    PoorVisibility,
    Police,
    SpeedCamera,
    Other,
}

/// How someone paid (or tried to pay) with Bitcoin.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum PaymentMethod {
    Lightning,
    LightningContactless,
    Onchain,
}

/// The state a condition reports.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum ConditionState {
    Ok,
    Closed,
    Dirty,
    Broken,
    Dry,
    Blocked,
    Muddy,
    Icy,
    Snow,
}

/// Where a `found` post says the species was.
#[derive(Debug, Clone, Copy, PartialEq, uniffi::Enum)]
pub enum FoundSpot {
    /// The place's own link, only when it is an OpenStreetMap way or relation (an area: a park, a
    /// forest): a link that names a point (`geo:`, a map app's link, an OSM node) would publish that
    /// point exactly.
    Place,
    /// The point rounded to 2 fraction digits (~1 km), `geo:<lat>,<lon>` with no `;u=`.
    Coarse { lat: f64, lon: f64 },
    /// The point itself (5 fraction digits), `geo:<lat>,<lon>` with no `;u=`.
    Exact { lat: f64, lon: f64 },
}

/// What the user entered for one typed post.
#[derive(Debug, Clone, PartialEq, uniffi::Enum)]
pub enum TypedPostDraft {
    Payment {
        accepted: bool,
        methods: Vec<PaymentMethod>,
        note: Option<String>,
    },
    /// `about`: OpenStreetMap `key=value` tag. `expires_at_ms`: `None` = `about`'s default lifetime from now.
    Condition {
        about: String,
        state: ConditionState,
        note: Option<String>,
        expires_at_ms: Option<i64>,
    },
    /// `heading`: optional travel direction in degrees (`0..=359`). `expires_at_ms`: `None` = default lifetime.
    Hazard {
        hazard_type: HazardType,
        heading: Option<u16>,
        note: Option<String>,
        expires_at_ms: Option<i64>,
    },
    Found {
        scientific_name: String,
        vernacular_name: Option<String>,
        individual_count: Option<u32>,
        event_date: Option<String>,
        embed: Option<String>,
        note: Option<String>,
        spot: FoundSpot,
    },
    Facts {
        tags: HashMap<String, String>,
        note: Option<String>,
    },
    /// Social `rating` in half stars (`1..=10`).
    Rating { rating: u8, text: Option<String> },
}

/// Where a typed post's place link points, as far as a map can use it.
#[derive(Debug, Clone, PartialEq, uniffi::Enum)]
pub enum TypedPlace {
    /// A canonical `geo:<lat>,<lon>` point.
    Geo { lat: f64, lon: f64 },
    /// An OpenStreetMap element.
    Osm { element: OsmElement, id: u64 },
    /// Another link (a pasted map link, a web page).
    Other,
}

/// What a typed post says.
#[derive(Debug, Clone, PartialEq, uniffi::Enum)]
pub enum TypedPostContent {
    /// `at_ms`: `observed_at` when set, otherwise the post's own creation time.
    Payment {
        accepted: bool,
        methods: Vec<PaymentMethod>,
        note: Option<String>,
        at_ms: i64,
    },
    Condition {
        about: String,
        state: ConditionState,
        note: Option<String>,
        expires_at_ms: i64,
    },
    Hazard {
        hazard_type: HazardType,
        heading: Option<u16>,
        note: Option<String>,
        expires_at_ms: i64,
    },
    Found {
        scientific_name: String,
        vernacular_name: Option<String>,
        individual_count: Option<u32>,
        event_date: Option<String>,
        embed: Option<String>,
        note: Option<String>,
    },
    Facts {
        tags: HashMap<String, String>,
        note: Option<String>,
    },
    Rating {
        rating: u8,
        text: Option<String>,
    },
}

/// One typed post read back (its newest version).
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct TypedPost {
    /// The versionless reference, `pubky://<author>/pub/{maps|social}/v1/posts/<postId>`.
    pub uri: String,
    /// The version's storage path, `/pub/{maps|social}/v1/posts/<postId>/<editId>.json`.
    pub path: String,
    pub author: String,
    pub id: String,
    pub edit_id: String,
    /// When the post was made (its id's time), Unix milliseconds.
    pub created_at_ms: i64,
    /// The place link the post is about (or, for `found`, where it was found).
    pub parent: String,
    /// Optional embedded species URI on `found` (for example a Wikidata page).
    pub embed: Option<String>,
    pub place: TypedPlace,
    pub content: TypedPostContent,
}

/// The user's typed posts, newest first, and how many `maps` folders held no readable one.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct TypedPostScan {
    pub posts: Vec<TypedPost>,
    pub unreadable: u32,
}

/// How long a condition about `about` (`key=value`) stays current when the user does not choose, in ms.
#[uniffi::export]
pub fn condition_default_lifetime_ms(about: String) -> i64 {
    let trimmed = frozen_trim(&about);
    default_condition_lifetime_days(trimmed) * 86_400_000
}

/// How long a hazard of `hazard_type` stays active when the user does not choose, in ms.
#[uniffi::export]
pub fn hazard_default_lifetime_ms(hazard_type: HazardType) -> i64 {
    const HOUR_MS: i64 = 3_600_000;
    const DAY_MS: i64 = 24 * HOUR_MS;
    match hazard_type {
        HazardType::Congestion => HOUR_MS,
        HazardType::Police => 2 * HOUR_MS,
        HazardType::Accident
        | HazardType::Obstacle
        | HazardType::PoorVisibility
        | HazardType::SpeedCamera => 4 * HOUR_MS,
        HazardType::Ice | HazardType::Flooding | HazardType::Other => DAY_MS,
        HazardType::Closure | HazardType::Roadworks => 7 * DAY_MS,
    }
}

/// The place link a `found` post at `spot` gets, for the place `place`: the place's own link,
/// or a `geo:` point without `;u=`. Shown before posting, so the user sees what is published.
#[uniffi::export]
pub fn found_spot_uri(place: String, spot: FoundSpot) -> Result<String, CoreError> {
    match spot {
        FoundSpot::Place => {
            let link = normalize_place_uri(place)?;
            // A way or relation is an area; a node is a point, and its link names it exactly.
            match parse_osm_url(&link) {
                Some((OsmObject::Way | OsmObject::Relation, _)) => Ok(link),
                _ => Err(CoreError::validation(
                    "a find is placed at a mapped area or a rounded point, not at a link that names a point",
                )),
            }
        }
        FoundSpot::Coarse { lat, lon } => coarse_geo_uri(lat, lon).map_err(CoreError::validation),
        FoundSpot::Exact { lat, lon } => exact_geo_uri(lat, lon).map_err(CoreError::validation),
    }
}

/// Builds a typed post about `place` (the app's normalised place link) by `author`, its id
/// minted now: the path under `/pub/maps/v1/posts/` (or `/pub/social/v1/posts/` for `Rating`),
/// the reference and the JSON to PUT. Pure: the app queues it and `put_typed_post`s it later,
/// to the same path.
#[uniffi::export]
pub fn build_typed_post(
    author: String,
    place: String,
    draft: TypedPostDraft,
) -> Result<BuiltObject, CoreError> {
    let owner = PubkyId::try_from(author.as_str())
        .map_err(|e| CoreError::validation(format!("author: {e}")))?;
    match draft {
        TypedPostDraft::Rating { rating, text } => {
            let post = PubkySocialPost::new_rating(
                normalize_place_uri(place)?,
                i64::from(rating),
                text,
                Vec::new(),
            );
            post.validate(None, &PUB_CTX)
                .map_err(CoreError::validation)?;
            post.check_references(&PUB_CTX, Some(&owner))
                .map_err(CoreError::validation)?;
            let minted = post
                .create_version(Root::Pub, &owner, None)
                .map_err(CoreError::validation)?;
            let json = serde_json::to_string(&post)
                .map_err(|e| CoreError::internal(format!("JSON: {e}")))?;
            Ok(BuiltObject {
                uri: social_post_uri(&author, &minted.id),
                id: minted.id,
                edit_id: Some(minted.edit_id),
                path: minted.path,
                json,
            })
        }
        other => {
            let post = maps_post_of(place, other)?;
            let minted = pubky_maps_specs::create_version(&post, Root::Pub, &owner, None)
                .map_err(CoreError::validation)?;
            let json = serde_json::to_string(&post)
                .map_err(|e| CoreError::internal(format!("JSON: {e}")))?;
            Ok(BuiltObject {
                uri: pubky_maps_specs::post_uri(&owner, Root::Pub, &minted.id),
                id: minted.id,
                edit_id: Some(minted.edit_id),
                path: minted.path,
                json,
            })
        }
    }
}

/// Reads one stored typed post version: `version_uri` is
/// `pubky://<author>/pub/maps/v1/posts/<postId>/<editId>.json` or a social `rating` under
/// `/pub/social/v1/posts/<postId>/<editId>.json`, `bytes` what is stored there. Every rule of the
/// specs is checked; old-format posts and unsupported kinds are refused.
#[uniffi::export]
pub fn read_typed_post(version_uri: String, bytes: Vec<u8>) -> Result<TypedPost, CoreError> {
    let parsed = parse_version_uri(&version_uri)
        .ok_or_else(|| CoreError::validation("not a typed post version address"))?;
    let created_micros = validate_timestamp_id_format(&parsed.id).map_err(CoreError::validation)?;
    match parsed.folder {
        PostFolder::Maps => {
            let post = read_maps_version(&bytes, &parsed.id, Root::Pub, &parsed.owner)
                .map_err(CoreError::validation)?;
            let parent = post
                .parent
                .clone()
                .ok_or_else(|| CoreError::validation("a typed post names its place"))?;
            let place = parse_typed_place(&parent);
            let embed = post.embed.clone();
            let content = maps_content_of(&post, created_micros)?;
            Ok(TypedPost {
                uri: typed_post_uri(&parsed.author, &parsed.id),
                path: parsed.path,
                author: parsed.author,
                id: parsed.id,
                edit_id: parsed.edit_id,
                created_at_ms: created_micros / 1000,
                parent,
                embed,
                place,
                content,
            })
        }
        PostFolder::Social => {
            let decoded = decode_social_rating(&parsed.owner, &parsed.author, &parsed.id, &bytes)?;
            let place = parse_typed_place(&decoded.raw_parent);
            Ok(TypedPost {
                uri: decoded.uri,
                path: parsed.path,
                author: parsed.author,
                id: parsed.id,
                edit_id: parsed.edit_id,
                created_at_ms: decoded.created_at_ms,
                parent: decoded.raw_parent,
                embed: None,
                place,
                content: TypedPostContent::Rating {
                    rating: decoded.rating,
                    text: decoded.text,
                },
            })
        }
    }
}

struct DecodedSocialRating {
    uri: String,
    place: String,
    raw_parent: String,
    rating: u8,
    text: Option<String>,
    created_at_ms: i64,
}

fn decode_social_rating(
    owner: &PubkyId,
    author: &str,
    id: &str,
    bytes: &[u8],
) -> Result<DecodedSocialRating, CoreError> {
    let created_micros = validate_timestamp_id_format(id).map_err(CoreError::validation)?;
    let post: PubkySocialPost =
        serde_json::from_slice(bytes).map_err(|e| CoreError::validation(format!("JSON: {e}")))?;
    post.validate(Some(id), &PUB_CTX)
        .map_err(CoreError::validation)?;
    post.check_references(&PUB_CTX, Some(owner))
        .map_err(CoreError::validation)?;
    if post.kind != PubkySocialPostKind::Rating {
        return Err(CoreError::validation("not a rating post"));
    }
    let raw_parent = post
        .parent
        .clone()
        .ok_or_else(|| CoreError::validation("rating posts must name a place"))?;
    if !may_be_map_place(&raw_parent) {
        return Err(CoreError::validation("rating parent is not a map place"));
    }
    let place = normalize_place_uri(raw_parent.clone())?;
    let rating_doc: PubkySocialRatingContent = serde_json::from_str(&post.content)
        .map_err(|e| CoreError::validation(format!("rating content: {e}")))?;
    let rating = u8::try_from(rating_doc.rating)
        .ok()
        .filter(|r| (1..=10).contains(r))
        .ok_or_else(|| CoreError::validation("rating out of range"))?;
    Ok(DecodedSocialRating {
        uri: social_post_uri(author, id),
        place,
        raw_parent,
        rating,
        text: rating_doc.text,
        created_at_ms: created_micros / 1000,
    })
}

/// Reads a stored social `rating` post about a map place for [`crate::core::CollectionScan`],
/// returning `None` for other post kinds, non-place ratings, or invalid posts.
pub(crate) fn rating_post_of(
    author: &str,
    id: &str,
    edit_id: &str,
    json: &str,
) -> Option<crate::core::ScannedRating> {
    let owner = PubkyId::try_from(author).ok()?;
    let decoded = decode_social_rating(&owner, author, id, json.as_bytes()).ok()?;
    Some(crate::core::ScannedRating {
        id: id.to_string(),
        edit_id: edit_id.to_string(),
        uri: decoded.uri,
        place: decoded.place,
        rating: decoded.rating,
        text: decoded.text,
        at: decoded.created_at_ms,
    })
}

fn typed_post_uri(author: &str, id: &str) -> String {
    format!("pubky://{author}{TYPED_POSTS_DIR}{id}")
}

fn social_post_uri(author: &str, id: &str) -> String {
    format!("pubky://{author}{SOCIAL_POSTS_DIR}{id}")
}

fn parse_typed_place(parent: &str) -> TypedPlace {
    if let Some((element, id)) = parse_osm_url(parent) {
        let element = match element {
            OsmObject::Node => OsmElement::Node,
            OsmObject::Way => OsmElement::Way,
            OsmObject::Relation => OsmElement::Relation,
            _ => return TypedPlace::Other,
        };
        return TypedPlace::Osm { element, id };
    }
    if let Some((lat, lon)) = parse_geo_coords(parent) {
        return TypedPlace::Geo { lat, lon };
    }
    TypedPlace::Other
}

fn parse_geo_coords(uri: &str) -> Option<(f64, f64)> {
    if !is_geo_uri(uri) {
        return None;
    }
    let coords = uri.strip_prefix("geo:")?;
    let (lat, lon) = coords.split_once(',')?;
    let lat: f64 = lat.parse().ok()?;
    let lon: f64 = lon.parse().ok()?;
    Some((lat, lon))
}

fn normalize_species_embed(embed: Option<String>) -> Result<Option<String>, CoreError> {
    let Some(raw) = embed else {
        return Ok(None);
    };
    let trimmed = frozen_trim(&raw);
    if trimmed.is_empty() {
        return Ok(None);
    }
    let candidate = canonical_wikidata_url(trimmed).unwrap_or_else(|| trimmed.to_string());
    canonicalize_universal(&candidate)
        .map(Some)
        .map_err(|()| CoreError::validation(format!("not a usable species link: {trimmed}")))
}

fn canonical_wikidata_url(input: &str) -> Option<String> {
    let rest = input
        .strip_prefix("https://")
        .or_else(|| input.strip_prefix("http://"))?;
    let rest = &rest[..rest.find(['?', '#']).unwrap_or(rest.len())];
    let (host, path) = rest.split_once('/')?;
    if !matches!(
        host.to_ascii_lowercase().as_str(),
        "wikidata.org" | "www.wikidata.org" | "m.wikidata.org"
    ) {
        return None;
    }
    let path = path.strip_suffix('/').unwrap_or(path);
    let qid = path.strip_prefix("wiki/")?;
    let digits = qid.strip_prefix('Q').or_else(|| qid.strip_prefix('q'))?;
    if digits.is_empty() || digits.starts_with('0') || !digits.bytes().all(|b| b.is_ascii_digit()) {
        return None;
    }
    Some(format!("https://www.wikidata.org/wiki/Q{digits}"))
}

fn maps_post_of(place: String, draft: TypedPostDraft) -> Result<MapsPost, CoreError> {
    Ok(match draft {
        TypedPostDraft::Payment {
            accepted,
            methods,
            note,
        } => {
            let methods = methods
                .into_iter()
                .map(|method| match method {
                    PaymentMethod::Lightning => SpecPaymentMethod::Lightning,
                    PaymentMethod::LightningContactless => SpecPaymentMethod::LightningContactless,
                    PaymentMethod::Onchain => SpecPaymentMethod::Onchain,
                })
                .collect();
            MapsPost::new_payment(
                normalize_place_uri(place)?,
                accepted,
                methods,
                note,
                None,
                Vec::new(),
            )
        }
        TypedPostDraft::Condition {
            about,
            state,
            note,
            expires_at_ms,
        } => {
            let about = frozen_trim(&about).to_string();
            let expires_at = match expires_at_ms {
                Some(ms) => ms.saturating_mul(1000),
                None => {
                    let days = default_condition_lifetime_days(&about);
                    mint_timestamp_micros().saturating_add(days * 86_400_000_000)
                }
            };
            MapsPost::new_condition(
                normalize_place_uri(place)?,
                about,
                spec_condition_state(state),
                expires_at,
                note,
                None,
                Vec::new(),
            )
        }
        TypedPostDraft::Hazard {
            hazard_type,
            heading,
            note,
            expires_at_ms,
        } => {
            let expires_at = match expires_at_ms {
                Some(ms) => ms.saturating_mul(1000),
                None => {
                    let ms = hazard_default_lifetime_ms(hazard_type);
                    mint_timestamp_micros().saturating_add(ms.saturating_mul(1000))
                }
            };
            MapsPost::new_hazard(
                normalize_place_uri(place)?,
                spec_hazard_type(hazard_type),
                heading.map(i64::from),
                expires_at,
                note,
                None,
                Vec::new(),
            )
        }
        TypedPostDraft::Found {
            scientific_name,
            vernacular_name,
            individual_count,
            event_date,
            embed,
            note,
            spot,
        } => MapsPost::new_found(
            found_spot_uri(place, spot)?,
            normalize_species_embed(embed)?,
            scientific_name,
            vernacular_name,
            individual_count.map(i64::from),
            event_date,
            note,
            Vec::new(),
        ),
        TypedPostDraft::Facts { tags, note } => {
            let tags: BTreeMap<String, String> = tags.into_iter().collect();
            MapsPost::new_facts(normalize_place_uri(place)?, tags, note, None, Vec::new())
        }
        TypedPostDraft::Rating { .. } => {
            return Err(CoreError::internal("rating uses social post builder"));
        }
    })
}

fn spec_condition_state(state: ConditionState) -> SpecConditionState {
    match state {
        ConditionState::Ok => SpecConditionState::Ok,
        ConditionState::Closed => SpecConditionState::Closed,
        ConditionState::Dirty => SpecConditionState::Dirty,
        ConditionState::Broken => SpecConditionState::Broken,
        ConditionState::Dry => SpecConditionState::Dry,
        ConditionState::Blocked => SpecConditionState::Blocked,
        ConditionState::Muddy => SpecConditionState::Muddy,
        ConditionState::Icy => SpecConditionState::Icy,
        ConditionState::Snow => SpecConditionState::Snow,
    }
}

fn spec_hazard_type(hazard_type: HazardType) -> SpecHazardType {
    match hazard_type {
        HazardType::Accident => SpecHazardType::Accident,
        HazardType::Closure => SpecHazardType::Closure,
        HazardType::Roadworks => SpecHazardType::Roadworks,
        HazardType::Obstacle => SpecHazardType::Obstacle,
        HazardType::Congestion => SpecHazardType::Congestion,
        HazardType::Ice => SpecHazardType::Ice,
        HazardType::Flooding => SpecHazardType::Flooding,
        HazardType::PoorVisibility => SpecHazardType::PoorVisibility,
        HazardType::Police => SpecHazardType::Police,
        HazardType::SpeedCamera => SpecHazardType::SpeedCamera,
        HazardType::Other => SpecHazardType::Other,
    }
}

fn app_hazard_type(hazard_type: &SpecHazardType) -> Option<HazardType> {
    match hazard_type {
        SpecHazardType::Accident => Some(HazardType::Accident),
        SpecHazardType::Closure => Some(HazardType::Closure),
        SpecHazardType::Roadworks => Some(HazardType::Roadworks),
        SpecHazardType::Obstacle => Some(HazardType::Obstacle),
        SpecHazardType::Congestion => Some(HazardType::Congestion),
        SpecHazardType::Ice => Some(HazardType::Ice),
        SpecHazardType::Flooding => Some(HazardType::Flooding),
        SpecHazardType::PoorVisibility => Some(HazardType::PoorVisibility),
        SpecHazardType::Police => Some(HazardType::Police),
        SpecHazardType::SpeedCamera => Some(HazardType::SpeedCamera),
        SpecHazardType::Other => Some(HazardType::Other),
        SpecHazardType::Unknown(_) => None,
    }
}

fn maps_content_of(post: &MapsPost, created_micros: i64) -> Result<TypedPostContent, CoreError> {
    let unknown = || CoreError::validation("a typed post with a value this version does not know");
    match post.kind {
        MapsPostKind::Payment => {
            let doc = post.as_payment().ok_or_else(unknown)?;
            let mut methods = Vec::with_capacity(doc.methods.len());
            for method in doc.methods {
                methods.push(match method {
                    SpecPaymentMethod::Lightning => PaymentMethod::Lightning,
                    SpecPaymentMethod::LightningContactless => PaymentMethod::LightningContactless,
                    SpecPaymentMethod::Onchain => PaymentMethod::Onchain,
                    SpecPaymentMethod::Unknown(_) => return Err(unknown()),
                });
            }
            Ok(TypedPostContent::Payment {
                accepted: doc.accepted,
                methods,
                note: doc.note,
                at_ms: doc.observed_at.unwrap_or(created_micros) / 1000,
            })
        }
        MapsPostKind::Condition => {
            let doc = post.as_condition().ok_or_else(unknown)?;
            let state = match doc.state {
                SpecConditionState::Ok => ConditionState::Ok,
                SpecConditionState::Closed => ConditionState::Closed,
                SpecConditionState::Dirty => ConditionState::Dirty,
                SpecConditionState::Broken => ConditionState::Broken,
                SpecConditionState::Dry => ConditionState::Dry,
                SpecConditionState::Blocked => ConditionState::Blocked,
                SpecConditionState::Muddy => ConditionState::Muddy,
                SpecConditionState::Icy => ConditionState::Icy,
                SpecConditionState::Snow => ConditionState::Snow,
                SpecConditionState::Unknown(_) => return Err(unknown()),
            };
            Ok(TypedPostContent::Condition {
                about: doc.about,
                state,
                note: doc.note,
                expires_at_ms: doc.expires_at / 1000,
            })
        }
        MapsPostKind::Found => {
            let doc = post.as_found().ok_or_else(unknown)?;
            Ok(TypedPostContent::Found {
                scientific_name: doc.scientific_name,
                vernacular_name: doc.vernacular_name,
                individual_count: doc.individual_count.and_then(|c| u32::try_from(c).ok()),
                event_date: doc.event_date,
                embed: post.embed.clone(),
                note: doc.note,
            })
        }
        MapsPostKind::Facts => {
            let doc = post.as_facts().ok_or_else(unknown)?;
            Ok(TypedPostContent::Facts {
                tags: doc.tags.into_iter().collect(),
                note: doc.note,
            })
        }
        MapsPostKind::Hazard => {
            let doc = post.as_hazard().ok_or_else(unknown)?;
            let hazard_type = app_hazard_type(&doc.hazard_type).ok_or_else(unknown)?;
            let heading = match doc.heading {
                Some(h) => Some(u16::try_from(h).map_err(|_| unknown())?),
                None => None,
            };
            Ok(TypedPostContent::Hazard {
                hazard_type,
                heading,
                note: doc.note,
                expires_at_ms: doc.expires_at / 1000,
            })
        }
        MapsPostKind::Route | MapsPostKind::Unknown(_) => Err(unknown()),
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum PostFolder {
    Maps,
    Social,
}

impl PostFolder {
    fn dir(self) -> &'static str {
        match self {
            Self::Maps => TYPED_POSTS_DIR,
            Self::Social => SOCIAL_POSTS_DIR,
        }
    }
}

struct ParsedVersionUri {
    author: String,
    owner: PubkyId,
    folder: PostFolder,
    id: String,
    edit_id: String,
    path: String,
}

fn parse_version_uri(uri: &str) -> Option<ParsedVersionUri> {
    let rest = uri.strip_prefix("pubky://")?;
    let (key, raw_path) = rest.split_once('/')?;
    let owner = PubkyId::try_from(key).ok()?;
    if owner.to_string() != key {
        return None;
    }
    let path = format!("/{raw_path}");
    let (folder, tail) = if let Some(tail) = path.strip_prefix(TYPED_POSTS_DIR) {
        (PostFolder::Maps, tail)
    } else {
        (PostFolder::Social, path.strip_prefix(SOCIAL_POSTS_DIR)?)
    };
    let (id, file) = tail.split_once('/')?;
    let stem = file.strip_suffix(".json")?;
    let edit_id = stem.split_once('-').map_or(stem, |(edit, _)| edit);
    if file.contains('/')
        || stem.contains(['?', '#', '%'])
        || validate_timestamp_id_format(id).is_err()
        || validate_timestamp_id_format(edit_id).is_err()
    {
        return None;
    }
    Some(ParsedVersionUri {
        author: key.to_string(),
        owner,
        folder,
        id: id.to_string(),
        edit_id: edit_id.to_string(),
        path,
    })
}

/// The folder, author and post id of an exact typed post version address.
fn typed_version_post(uri: &str) -> Option<(PostFolder, String, String)> {
    let parsed = parse_version_uri(uri)?;
    Some((parsed.folder, parsed.author, parsed.id))
}

/// The post id of a post folder path under `dir` (`<dir><id>/`).
fn folder_id(dir: &str, path: &str) -> Option<String> {
    let id = path.strip_prefix(dir)?.strip_suffix('/')?;
    validate_timestamp_id_format(id).ok()?;
    Some(id.to_string())
}

/// The folder and post id of a typed post reference or version path of `author`.
fn own_post_target(author: &str, uri: &str) -> Result<(PostFolder, String), CoreError> {
    for folder in [PostFolder::Maps, PostFolder::Social] {
        let dir = folder.dir();
        let prefix = format!("pubky://{author}{dir}");
        if let Some(rest) = uri.strip_prefix(&prefix).or_else(|| uri.strip_prefix(dir)) {
            let id = rest.split('/').next().unwrap_or_default();
            validate_timestamp_id_format(id).map_err(CoreError::validation)?;
            return Ok((folder, id.to_string()));
        }
    }
    Err(CoreError::validation("not one of your typed posts"))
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

/// The largest typed post version read from another user's homeserver.
const MAX_TYPED_POST_BYTES: usize = 64 * 1024;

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

/// The newest `limit` typed posts of `author` in `folder` (`maps` posts plus social `rating`
/// posts), newest first. Invalid or old-format `maps` folders are counted in `unreadable` and
/// skipped; non-rating posts in `/pub/social/v1/posts/` are simply skipped.
pub(crate) async fn scan_typed_posts<F: TypedPostFolder>(
    folder: F,
    author: &str,
    limit: u32,
) -> Result<TypedPostScan, CoreError> {
    let limit = limit.clamp(1, MAX_TYPED_POSTS) as usize;
    let maps_ids = list_post_ids(&folder, TYPED_POSTS_DIR, limit).await?;
    let (mut posts, unreadable) =
        read_folder_posts(&folder, PostFolder::Maps, author, &maps_ids, limit).await?;

    let social_limit = MAX_SOCIAL_SCAN_FOLDERS.max(limit);
    let social_ids = list_post_ids(&folder, SOCIAL_POSTS_DIR, social_limit).await?;
    let (ratings, _) =
        read_folder_posts(&folder, PostFolder::Social, author, &social_ids, limit).await?;
    posts.extend(ratings);
    // By id, not by `created_at_ms`: the id counts microseconds, so two posts of one millisecond keep their order.
    posts.sort_by(|a, b| b.id.cmp(&a.id));
    posts.truncate(limit);
    Ok(TypedPostScan { posts, unreadable })
}

async fn list_post_ids<F: TypedPostFolder>(
    folder: &F,
    dir: &str,
    limit: usize,
) -> Result<Vec<String>, CoreError> {
    let mut ids = Vec::new();
    let mut options = ListOptions {
        cursor: None,
        limit: 100,
        reverse: true,
        shallow: true,
    };
    loop {
        let page = match folder.list(dir, &options).await {
            Ok(page) => page,
            Err(CoreError::NotFound { .. }) => break,
            Err(other) => return Err(other),
        };
        if page.entries.is_empty() {
            break;
        }
        ids.extend(page.entries.iter().filter_map(|e| folder_id(dir, &e.path)));
        if ids.len() >= limit {
            ids.truncate(limit);
            break;
        }
        if page.next_cursor.is_none() {
            break;
        }
        options.cursor = page.next_cursor;
    }
    Ok(ids)
}

async fn read_folder_posts<F: TypedPostFolder>(
    folder: &F,
    kind: PostFolder,
    author: &str,
    ids: &[String],
    limit: usize,
) -> Result<(Vec<TypedPost>, u32), CoreError> {
    let mut posts = Vec::new();
    let mut unreadable = 0;
    for chunk in ids.chunks(PARALLEL_READS) {
        let mut reads = tokio::task::JoinSet::new();
        for (index, id) in chunk.iter().enumerate() {
            let folder = folder.clone();
            let id = id.clone();
            let author = author.to_string();
            reads.spawn(async move { (index, newest_version(&folder, kind, &author, &id).await) });
        }
        let mut done = Vec::with_capacity(chunk.len());
        while let Some(joined) = reads.join_next().await {
            done.push(joined.map_err(|_| CoreError::internal("a typed post read panicked"))?);
        }
        done.sort_by_key(|(index, _)| *index);
        for (_, read) in done {
            match read? {
                Some(post) => {
                    posts.push(post);
                    if posts.len() >= limit {
                        return Ok((posts, unreadable));
                    }
                }
                None if kind == PostFolder::Maps => unreadable += 1,
                None => {}
            }
        }
    }
    Ok((posts, unreadable))
}

/// The newest version of post `id` under `kind.dir()`, `None` when its folder holds no valid typed post.
async fn newest_version<F: TypedPostFolder>(
    folder: &F,
    kind: PostFolder,
    author: &str,
    id: &str,
) -> Result<Option<TypedPost>, CoreError> {
    let dir = format!("{}{id}/", kind.dir());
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
    /// Refused (`Validation`) when the path/body is invalid or the session lacks the folder's
    /// write capability (`/pub/maps/v1/posts/` for maps posts, `/pub/social/v1/posts/` for ratings).
    pub async fn put_typed_post(&self, path: String, json: String) -> Result<(), CoreError> {
        let inner = Arc::clone(&self.inner);
        self.run(async move {
            let session = inner.session()?;
            let author = session.public_key().z32();
            let (folder, _) = own_post_target(&author, &path)?;
            read_typed_post(format!("pubky://{author}{path}"), json.clone().into_bytes())?;
            check_grant(&session, folder).await?;
            session
                .storage()
                .put(path.as_str(), json.into_bytes())
                .await?;
            Ok(())
        })
        .await
    }

    /// Deletes one of the user's typed posts (`pubky://<me>/pub/{maps|social}/v1/posts/<id>`, or
    /// a version path): every version in its folder. Social posts are deleted here only when the
    /// newest version is a `rating` (or the folder is already empty). A post that is gone is no error.
    pub async fn delete_typed_post(&self, uri: String) -> Result<(), CoreError> {
        let inner = Arc::clone(&self.inner);
        self.run(async move {
            let session = inner.session()?;
            let author = session.public_key().z32();
            let (folder, id) = own_post_target(&author, &uri)?;
            check_grant(&session, folder).await?;
            let storage = session.storage();
            if folder == PostFolder::Social {
                let own_folder = OwnTypedPosts(storage.clone());
                let dir = format!("{}{id}/", folder.dir());
                let has_entries = match own_folder
                    .list(
                        &dir,
                        &ListOptions {
                            cursor: None,
                            limit: 1,
                            reverse: false,
                            shallow: false,
                        },
                    )
                    .await
                {
                    Ok(page) => !page.entries.is_empty(),
                    Err(CoreError::NotFound { .. }) => false,
                    Err(other) => return Err(other),
                };
                if has_entries
                    && newest_version(&own_folder, PostFolder::Social, &author, &id)
                        .await?
                        .is_none()
                {
                    return Err(CoreError::validation("not a rating post"));
                }
            }
            let dir = format!("{}{id}/", folder.dir());
            let options = ListOptions {
                cursor: None,
                limit: 100,
                reverse: false,
                shallow: false,
            };
            delete_dir_entries(
                || crate::core::list_own_dir(storage.clone(), dir.clone(), options.clone()),
                |path| crate::core::delete_idempotent_owned(storage.clone(), path),
                &id,
            )
            .await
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

    /// The newest version of the typed post that `version_uri` names, read from its author's
    /// homeserver and checked by the specs. `NotFound` when the post is gone or holds no valid
    /// version.
    pub async fn read_public_typed_post(
        &self,
        version_uri: String,
    ) -> Result<TypedPost, CoreError> {
        let Some((folder_kind, author, id)) = typed_version_post(&version_uri) else {
            return Err(CoreError::validation("not a typed post address"));
        };
        let pubky = self.inner.pubky.clone();
        self.run(async move {
            let folder = PublicTypedPosts {
                pubky,
                user: author.clone(),
            };
            newest_version(&folder, folder_kind, &author, &id)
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

    /// Writes a private `route` post built by `build_private_route` to `/priv/maps/v1/posts/`.
    /// Refused (`Validation`) when the path/body is invalid or the session lacks `/priv/maps/v1/posts/:rw`.
    pub async fn put_private_route(&self, path: String, json: String) -> Result<(), CoreError> {
        let inner = Arc::clone(&self.inner);
        self.run(async move {
            let session = inner.session()?;
            let author = session.public_key().z32();
            let _ = own_private_route_target(&author, &path)?;
            let _ =
                read_private_route(format!("pubky://{author}{path}"), json.clone().into_bytes())?;
            check_private_route_grant(&session).await?;
            session
                .storage()
                .put(path.as_str(), json.into_bytes())
                .await?;
            Ok(())
        })
        .await
    }

    /// Renames one of the user's private `route` posts (`pubky://<me>/priv/maps/v1/posts/<id>`)
    /// by writing a new version on the homeserver, returning the updated route.
    pub async fn rename_private_route(
        &self,
        uri: String,
        name: String,
    ) -> Result<PrivateRoute, CoreError> {
        let inner = Arc::clone(&self.inner);
        self.run(async move {
            let session = inner.session()?;
            let author = session.public_key().z32();
            let owner = PubkyId::try_from(author.as_str())
                .map_err(|e| CoreError::validation(format!("author: {e}")))?;
            let id = own_private_route_target(&author, &uri)?;
            check_private_route_grant(&session).await?;
            let folder = OwnPrivateRoutes(session.storage());
            let ScannedPrivateRoute::Loaded(current) =
                newest_private_route_version(&folder, &author, &id, None).await?
            else {
                return Err(CoreError::NotFound {
                    reason: "the route is gone".into(),
                });
            };
            let mut content = RouteContent::new(
                name,
                spec_route_activity(current.activity),
                current
                    .waypoints
                    .iter()
                    .map(|wp| RouteWaypoint::new(wp.uri.clone(), wp.name.clone()))
                    .collect(),
                current.line.clone(),
            );
            content.distance_m = current.distance_m;
            content.ascent_m = current.ascent_m;
            content.descent_m = current.descent_m;
            content.duration_s = current.duration_s;
            content.recorded = current.recorded;
            content.note = current.note.clone();
            let post = MapsPost::new_route(content, Vec::new());
            let minted = pubky_maps_specs::edit_version(
                &post,
                &id,
                &current.edit_id,
                Root::Priv,
                &owner,
                None,
            )
            .map_err(CoreError::validation)?;
            let json = serde_json::to_string(&post)
                .map_err(|e| CoreError::internal(format!("JSON: {e}")))?;
            session
                .storage()
                .put(minted.path.as_str(), json.as_bytes().to_vec())
                .await?;
            let version_uri = format!("pubky://{author}{}", minted.path);
            read_private_route(version_uri, json.into_bytes())
        })
        .await
    }

    /// Deletes one of the user's private `route` posts (`pubky://<me>/priv/maps/v1/posts/<id>`)
    /// with every version in its folder. A route that is already gone is no error.
    pub async fn delete_private_route(&self, uri: String) -> Result<(), CoreError> {
        let inner = Arc::clone(&self.inner);
        self.run(async move {
            let session = inner.session()?;
            let author = session.public_key().z32();
            let id = own_private_route_target(&author, &uri)?;
            check_private_route_grant(&session).await?;
            let storage = session.storage();
            let dir = format!("{PRIVATE_ROUTES_DIR}{id}/");
            let options = ListOptions {
                cursor: None,
                limit: 100,
                reverse: false,
                shallow: false,
            };
            delete_dir_entries(
                || crate::core::list_own_dir(storage.clone(), dir.clone(), options.clone()),
                |path| crate::core::delete_idempotent_owned(storage.clone(), path),
                &id,
            )
            .await
        })
        .await
    }

    /// The signed-in user's newest `limit` private `route` posts (at most 500), newest first.
    /// Routes whose newest file's `edit_id` already matches `known_edit_ids[id]` are returned in
    /// `unchanged_ids` without re-reading their JSON file.
    pub async fn list_private_routes(
        &self,
        limit: u32,
        known_edit_ids: HashMap<String, String>,
    ) -> Result<PrivateRouteScan, CoreError> {
        let inner = Arc::clone(&self.inner);
        self.run(async move {
            let session = inner.session()?;
            let author = session.public_key().z32();
            scan_private_routes(
                OwnPrivateRoutes(session.storage()),
                &author,
                limit,
                &known_edit_ids,
            )
            .await
        })
        .await
    }
}

async fn check_grant(session: &pubky::PubkySession, folder: PostFolder) -> Result<(), CoreError> {
    let info = crate::core::session_info_of(session).await;
    match folder {
        PostFolder::Maps if grants_dir_write(&info.capabilities, TYPED_POSTS_DIR) => Ok(()),
        PostFolder::Maps => Err(CoreError::validation(
            "this sign-in does not allow typed posts: sign in again with typed posts switched on",
        )),
        PostFolder::Social if grants_social_posts(&info.capabilities) => Ok(()),
        PostFolder::Social => Err(CoreError::validation(
            "this sign-in does not allow writing posts",
        )),
    }
}

async fn delete_dir_entries<FL, LFut, FD, DFut>(
    mut list: FL,
    mut delete: FD,
    id: &str,
) -> Result<(), CoreError>
where
    FL: FnMut() -> LFut,
    LFut: Future<Output = Result<ListPage, CoreError>>,
    FD: FnMut(String) -> DFut,
    DFut: Future<Output = Result<(), CoreError>>,
{
    let mut prev = Vec::new();
    loop {
        let page = match list().await {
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
            delete(path).await?;
        }
    }
}

async fn check_private_route_grant(session: &pubky::PubkySession) -> Result<(), CoreError> {
    let info = crate::core::session_info_of(session).await;
    if grants_dir_write(&info.capabilities, PRIVATE_ROUTES_DIR) {
        Ok(())
    } else {
        Err(CoreError::validation(
            "this sign-in does not allow private routes: sign in again with typed posts switched on",
        ))
    }
}

/// Activity of a saved `route` post, matching OpenStreetMap `route` values.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum RouteActivity {
    Hiking,
    Foot,
    Running,
    Bicycle,
    Mtb,
    Horse,
    Ski,
    Road,
}

/// One waypoint of a saved `route` post.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct RouteWaypointDraft {
    pub uri: String,
    pub name: Option<String>,
}

/// What the user saves for a private `route` post under `/priv/maps/v1/posts/`.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct PrivateRouteDraft {
    pub name: String,
    pub activity: RouteActivity,
    pub waypoints: Vec<RouteWaypointDraft>,
    pub line: String,
    pub distance_m: Option<i64>,
    pub ascent_m: Option<i64>,
    pub descent_m: Option<i64>,
    pub duration_s: Option<i64>,
    pub recorded: Option<bool>,
    pub note: Option<String>,
}

/// One private `route` post read back from `/priv/maps/v1/posts/` (its newest version).
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct PrivateRoute {
    /// `pubky://<author>/priv/maps/v1/posts/<postId>`
    pub uri: String,
    /// `/priv/maps/v1/posts/<postId>/<editId>.json`
    pub path: String,
    pub author: String,
    pub id: String,
    pub edit_id: String,
    pub created_at_ms: i64,
    pub name: String,
    pub activity: RouteActivity,
    pub waypoints: Vec<RouteWaypointDraft>,
    pub line: String,
    pub distance_m: Option<i64>,
    pub ascent_m: Option<i64>,
    pub descent_m: Option<i64>,
    pub duration_s: Option<i64>,
    pub recorded: Option<bool>,
    pub note: Option<String>,
}

/// The user's private routes, newest first, route IDs whose newest `edit_id` already matched
/// the phone's cache, and how many `/priv/maps/v1/posts/` folders held no readable route.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct PrivateRouteScan {
    pub routes: Vec<PrivateRoute>,
    pub unchanged_ids: Vec<String>,
    pub unreadable: u32,
}

/// Encodes `(lat, lon)` points into a 5-decimal Google Encoded Polyline for `route.line`.
#[uniffi::export]
pub fn encode_route_polyline(points: Vec<MapPoint>) -> Result<String, CoreError> {
    let pairs: Vec<(f64, f64)> = points.into_iter().map(|p| (p.lat, p.lon)).collect();
    encode_polyline5(&pairs).map_err(CoreError::validation)
}

/// Decodes a 5-decimal Google Encoded Polyline (`route.line`) into `(lat, lon)` points.
#[uniffi::export]
pub fn decode_route_polyline(line: String) -> Result<Vec<MapPoint>, CoreError> {
    decode_polyline5(&line)
        .map(|pairs| {
            pairs
                .into_iter()
                .map(|(lat, lon)| MapPoint { lat, lon })
                .collect()
        })
        .map_err(CoreError::validation)
}

/// Builds a private `route` post under `/priv/maps/v1/posts/` for `author`, its id minted now.
#[uniffi::export]
pub fn build_private_route(
    author: String,
    draft: PrivateRouteDraft,
) -> Result<BuiltObject, CoreError> {
    let owner = PubkyId::try_from(author.as_str())
        .map_err(|e| CoreError::validation(format!("author: {e}")))?;
    let post = maps_route_post_of(draft)?;
    let minted = pubky_maps_specs::create_version(&post, Root::Priv, &owner, None)
        .map_err(CoreError::validation)?;
    let json =
        serde_json::to_string(&post).map_err(|e| CoreError::internal(format!("JSON: {e}")))?;
    Ok(BuiltObject {
        uri: pubky_maps_specs::post_uri(&owner, Root::Priv, &minted.id),
        id: minted.id,
        edit_id: Some(minted.edit_id),
        path: minted.path,
        json,
    })
}

/// Reads and validates one stored private `route` version under `/priv/maps/v1/posts/`.
#[uniffi::export]
pub fn read_private_route(version_uri: String, bytes: Vec<u8>) -> Result<PrivateRoute, CoreError> {
    let parsed = parse_private_route_version_uri(&version_uri)
        .ok_or_else(|| CoreError::validation("not a private route version address"))?;
    let created_micros = validate_timestamp_id_format(&parsed.id).map_err(CoreError::validation)?;
    let post = read_maps_version(&bytes, &parsed.id, Root::Priv, &parsed.owner)
        .map_err(CoreError::validation)?;
    if post.kind != MapsPostKind::Route {
        return Err(CoreError::validation("not a route post"));
    }
    let doc = post
        .as_route()
        .ok_or_else(|| CoreError::validation("unreadable route content"))?;
    let activity = app_route_activity(&doc.activity).ok_or_else(|| {
        CoreError::validation("a route with an activity this version does not know")
    })?;
    Ok(PrivateRoute {
        uri: pubky_maps_specs::post_uri(&parsed.owner, Root::Priv, &parsed.id),
        path: parsed.path,
        author: parsed.author,
        id: parsed.id,
        edit_id: parsed.edit_id,
        created_at_ms: created_micros / 1000,
        name: doc.name,
        activity,
        waypoints: doc
            .waypoints
            .into_iter()
            .map(|wp| RouteWaypointDraft {
                uri: wp.uri,
                name: wp.name,
            })
            .collect(),
        line: doc.line,
        distance_m: doc.distance_m,
        ascent_m: doc.ascent_m,
        descent_m: doc.descent_m,
        duration_s: doc.duration_s,
        recorded: doc.recorded,
        note: doc.note,
    })
}

fn maps_route_post_of(draft: PrivateRouteDraft) -> Result<MapsPost, CoreError> {
    let mut waypoints = Vec::with_capacity(draft.waypoints.len());
    for wp in draft.waypoints {
        let normalized = normalize_place_uri(wp.uri.clone()).unwrap_or(wp.uri);
        waypoints.push(RouteWaypoint::new(normalized, wp.name));
    }
    let mut content = RouteContent::new(
        draft.name,
        spec_route_activity(draft.activity),
        waypoints,
        draft.line,
    );
    content.distance_m = draft.distance_m;
    content.ascent_m = draft.ascent_m;
    content.descent_m = draft.descent_m;
    content.duration_s = draft.duration_s;
    content.recorded = draft.recorded;
    content.note = draft.note;
    Ok(MapsPost::new_route(content, Vec::new()))
}

fn spec_route_activity(activity: RouteActivity) -> SpecRouteActivity {
    match activity {
        RouteActivity::Hiking => SpecRouteActivity::Hiking,
        RouteActivity::Foot => SpecRouteActivity::Foot,
        RouteActivity::Running => SpecRouteActivity::Running,
        RouteActivity::Bicycle => SpecRouteActivity::Bicycle,
        RouteActivity::Mtb => SpecRouteActivity::Mtb,
        RouteActivity::Horse => SpecRouteActivity::Horse,
        RouteActivity::Ski => SpecRouteActivity::Ski,
        RouteActivity::Road => SpecRouteActivity::Road,
    }
}

fn app_route_activity(activity: &SpecRouteActivity) -> Option<RouteActivity> {
    match activity {
        SpecRouteActivity::Hiking => Some(RouteActivity::Hiking),
        SpecRouteActivity::Foot => Some(RouteActivity::Foot),
        SpecRouteActivity::Running => Some(RouteActivity::Running),
        SpecRouteActivity::Bicycle => Some(RouteActivity::Bicycle),
        SpecRouteActivity::Mtb => Some(RouteActivity::Mtb),
        SpecRouteActivity::Horse => Some(RouteActivity::Horse),
        SpecRouteActivity::Ski => Some(RouteActivity::Ski),
        SpecRouteActivity::Road => Some(RouteActivity::Road),
        SpecRouteActivity::Unknown(_) => None,
    }
}

struct ParsedPrivateRouteVersionUri {
    author: String,
    owner: PubkyId,
    id: String,
    edit_id: String,
    path: String,
}

fn parse_private_route_version_uri(uri: &str) -> Option<ParsedPrivateRouteVersionUri> {
    let rest = uri.strip_prefix("pubky://")?;
    let (key, raw_path) = rest.split_once('/')?;
    let owner = PubkyId::try_from(key).ok()?;
    if owner.to_string() != key {
        return None;
    }
    let path = format!("/{raw_path}");
    let tail = path.strip_prefix(PRIVATE_ROUTES_DIR)?;
    let (id, file) = tail.split_once('/')?;
    let stem = file.strip_suffix(".json")?;
    let edit_id = stem.split_once('-').map_or(stem, |(edit, _)| edit);
    if file.contains('/')
        || stem.contains(['?', '#', '%'])
        || validate_timestamp_id_format(id).is_err()
        || validate_timestamp_id_format(edit_id).is_err()
    {
        return None;
    }
    Some(ParsedPrivateRouteVersionUri {
        author: key.to_string(),
        owner,
        id: id.to_string(),
        edit_id: edit_id.to_string(),
        path,
    })
}

fn own_private_route_target(author: &str, uri: &str) -> Result<String, CoreError> {
    let prefix = format!("pubky://{author}{PRIVATE_ROUTES_DIR}");
    if let Some(rest) = uri
        .strip_prefix(&prefix)
        .or_else(|| uri.strip_prefix(PRIVATE_ROUTES_DIR))
    {
        let id = rest.split('/').next().unwrap_or_default();
        validate_timestamp_id_format(id).map_err(CoreError::validation)?;
        return Ok(id.to_string());
    }
    Err(CoreError::validation("not one of your private routes"))
}

#[derive(Clone)]
struct OwnPrivateRoutes(pub SessionStorage);

impl TypedPostFolder for OwnPrivateRoutes {
    fn list(
        &self,
        dir: &str,
        options: &ListOptions,
    ) -> impl Future<Output = Result<crate::core::ListPage, CoreError>> + Send {
        crate::core::list_own_dir(self.0.clone(), dir.to_string(), options.clone())
    }

    fn read(&self, path: &str) -> impl Future<Output = Result<Option<Vec<u8>>, CoreError>> + Send {
        crate::core::get_optional_owned(self.0.clone(), path.to_string(), MAX_PRIVATE_ROUTE_BYTES)
    }
}

enum ScannedPrivateRoute {
    Loaded(Box<PrivateRoute>),
    Unchanged(String),
    Unreadable,
}

pub(crate) async fn scan_private_routes<F: TypedPostFolder>(
    folder: F,
    author: &str,
    limit: u32,
    known_edit_ids: &HashMap<String, String>,
) -> Result<PrivateRouteScan, CoreError> {
    let limit = limit.clamp(1, MAX_PRIVATE_ROUTES) as usize;
    let ids = list_post_ids(&folder, PRIVATE_ROUTES_DIR, limit).await?;
    let mut routes = Vec::new();
    let mut unchanged_ids = Vec::new();
    let mut unreadable = 0;
    for chunk in ids.chunks(PARALLEL_READS) {
        let mut reads = tokio::task::JoinSet::new();
        for (index, id) in chunk.iter().enumerate() {
            let folder = folder.clone();
            let id = id.clone();
            let author = author.to_string();
            let known_edit_id = known_edit_ids.get(&id).cloned();
            reads.spawn(async move {
                (
                    index,
                    newest_private_route_version(&folder, &author, &id, known_edit_id.as_deref())
                        .await,
                )
            });
        }
        let mut done = Vec::with_capacity(chunk.len());
        while let Some(joined) = reads.join_next().await {
            done.push(joined.map_err(|_| CoreError::internal("a private route read panicked"))?);
        }
        done.sort_by_key(|(index, _)| *index);
        for (_, read) in done {
            match read? {
                ScannedPrivateRoute::Loaded(route) => routes.push(*route),
                ScannedPrivateRoute::Unchanged(id) => unchanged_ids.push(id),
                ScannedPrivateRoute::Unreadable => unreadable += 1,
            }
            if routes.len() + unchanged_ids.len() >= limit {
                routes.sort_by(|a, b| b.id.cmp(&a.id));
                return Ok(PrivateRouteScan {
                    routes,
                    unchanged_ids,
                    unreadable,
                });
            }
        }
    }
    routes.sort_by(|a, b| b.id.cmp(&a.id));
    Ok(PrivateRouteScan {
        routes,
        unchanged_ids,
        unreadable,
    })
}

async fn newest_private_route_version<F: TypedPostFolder>(
    folder: &F,
    author: &str,
    id: &str,
    known_edit_id: Option<&str>,
) -> Result<ScannedPrivateRoute, CoreError> {
    let dir = format!("{PRIVATE_ROUTES_DIR}{id}/");
    let options = ListOptions {
        cursor: None,
        limit: 10,
        reverse: true,
        shallow: false,
    };
    let page = match folder.list(&dir, &options).await {
        Ok(page) => page,
        Err(CoreError::NotFound { .. }) => return Ok(ScannedPrivateRoute::Unreadable),
        Err(other) => return Err(other),
    };
    for entry in &page.entries {
        if !entry.path.ends_with(".json") {
            continue;
        }
        let uri = format!("pubky://{author}{}", entry.path);
        if let Some(known) = known_edit_id
            && let Some(parsed) = parse_private_route_version_uri(&uri)
            && parsed.id == id
            && parsed.edit_id == known
        {
            return Ok(ScannedPrivateRoute::Unchanged(id.to_string()));
        }
        let bytes = match folder.read(&entry.path).await {
            Ok(Some(bytes)) => bytes,
            Ok(None) => continue,
            Err(CoreError::Validation { .. }) => return Ok(ScannedPrivateRoute::Unreadable),
            Err(other) => return Err(other),
        };
        return Ok(match read_private_route(uri, bytes).ok() {
            Some(route) => ScannedPrivateRoute::Loaded(Box::new(route)),
            None => ScannedPrivateRoute::Unreadable,
        });
    }
    Ok(ScannedPrivateRoute::Unreadable)
}

#[cfg(test)]
mod tests;
