//! Pubky Maps core: sign-in with Pubky Ring, homeserver storage and the social objects the
//! app writes about places (tags, reviews, photos, lists, saved places), exposed to Kotlin
//! through UniFFI, plus the map-link reader (`map-links`) with short-link following and the
//! Pinakes place lookup.
//!
//! The app builds one [`PubkyMapsCore`] from a [`CoreConfig`]. Pure helpers (place URIs,
//! object builders) are free functions and need no network.

mod auth;
mod config;
mod core;
mod error;
mod follows;
mod links;
mod maps;
mod objects;
mod place;
mod secret;
mod signin;

pub use crate::auth::{
    APP_PRIVATE_DIR, AuthCallback, AuthFlowType, AuthRequest, CALLBACK_HOST, CALLBACK_SCHEME,
    CLIENT_ID, parse_auth_callback, requested_capabilities, requested_capabilities_for,
};
pub use crate::config::{CoreConfig, DEFAULT_REQUEST_TIMEOUT_MS, default_core_config};
pub use crate::core::{
    CollectionScan, ListEntry, ListOptions, ListPage, NewPhoto, OwnCollection, PhotoPost,
    PhotoPosts, PubkyMapsCore, SavedPlace, SavedPlacePage, ScannedPost, ScannedRating, SessionInfo,
    SignedIn,
};
pub use crate::error::CoreError;
pub use crate::follows::{
    MAX_PUBLIC_POSTS, MAX_PUBLIC_TAGS, PublicPlacePost, PublicPlaceScan, PublicPlaceTag,
};
pub use crate::links::{
    LinkPlace, LinkRouteStop, LinkedPlace, MapApp, MapLink, MapPoint, MapProvider, OsmElementRef,
    TravelMode, build_directions_link, build_place_link, build_route_link, find_map_link,
    map_link_place_uri, parse_map_link, place_from_text,
};
pub use crate::maps::{
    ConditionState, FoundSpot, HazardType, MAX_FOLLOWS, MAX_PRIVATE_ROUTES, MAX_TYPED_POSTS,
    PRIVATE_ROUTES_DIR, PaymentMethod, PrivateRoute, PrivateRouteDraft, PrivateRouteScan,
    RouteActivity, RouteWaypointDraft, SOCIAL_POSTS_DIR, TYPED_POSTS_DIR, TypedPlace, TypedPost,
    TypedPostContent, TypedPostDraft, TypedPostKind, TypedPostScan, build_private_route,
    build_typed_post, condition_default_lifetime_ms, decode_route_polyline, encode_route_polyline,
    found_spot_uri, grants_private_routes, grants_typed_posts, hazard_default_lifetime_ms,
    read_private_route, read_typed_post,
};
pub use crate::objects::{
    BuiltFile, BuiltObject, CollectionEdit, CollectionItem, PhotoAttachment, build_bookmark,
    build_collection, build_list, build_photo_file, build_photo_post, build_review, build_tag,
    edit_collection, edit_place_post, max_post_attachments,
};
pub use crate::place::{
    GEO_MAX_FRACTION_DIGITS, OsmElement, geo_place_uri, normalize_place_uri, osm_place_uri,
};
pub use crate::secret::SecretValue;
pub use crate::signin::SignInEvent;

uniffi::setup_scaffolding!();
