//! Pubky Maps sub-spec (`maps` namespace) built on [`pubky_social_specs::subspec`].
//!
//! Defines the six map-specific post kinds (`payment`, `condition`, `hazard`, `facts`, `found`,
//! `route`), their validation rules, pinned limits ([`MAPS_LIMITS`]), path helpers, place
//! conventions ([`places`]), and conformance vectors.

mod condition;
mod facts;
mod found;
mod hazard;
pub mod limits;
mod payment;
pub mod polyline;
mod route;
mod shared;

use std::collections::BTreeMap;

pub use condition::{ConditionContent, ConditionState, default_condition_lifetime_days};
pub use facts::FactsContent;
pub use found::FoundContent;
pub use hazard::{HazardContent, HazardType};
pub use limits::{MAPS_LIMITS, MapsLimits};
pub use payment::{PaymentContent, PaymentMethod};
pub use polyline::{decode_polyline5, encode_polyline5};
pub use pubky_social_specs::places::{
    self, OsmObject, check_place_reference, geo_uri, is_geo_uri, names_osm, osm_url, parse_osm_url,
};
pub use pubky_social_specs::subspec::SubspecPostRef;
pub use pubky_social_specs::traits::Validatable;
pub use pubky_social_specs::{
    MintedVersion, PUB_CTX, PostEnvelope, PostKind, PubkyId, PubkySocialAttachment, Root,
    ValidationCtx,
};
pub use route::{RouteActivity, RouteContent, RouteWaypoint};

use condition::parse_condition;
use hazard::parse_hazard;
use pubky_social_specs::subspec::{self, check_content_cap};
use pubky_social_specs::{ContentReference, validate_timestamp_id_format};
use serde::{Deserialize, Serialize};

/// Sub-spec namespace for Pubky Maps posts (`/{root}/maps/v1/posts/{id}/{editId}.json`).
pub const NAMESPACE: &str = "maps";

/// A Pubky Maps post envelope.
pub type MapsPost = PostEnvelope<MapsPostKind>;

/// Post kinds in the `maps` namespace, plus `Unknown` for forward compatibility.
#[derive(Serialize, Deserialize, Default, Debug, Clone, PartialEq, Eq)]
#[serde(from = "String", into = "String")]
pub enum MapsPostKind {
    #[default]
    Payment,
    Condition,
    Hazard,
    Facts,
    Found,
    Route,
    Unknown(String),
}

pubky_social_specs::subspec_names!(MapsPostKind {
    Payment => "payment",
    Condition => "condition",
    Hazard => "hazard",
    Facts => "facts",
    Found => "found",
    Route => "route",
});

impl MapsPostKind {
    fn content_cap(&self) -> Option<(&'static str, usize)> {
        let l = &MAPS_LIMITS;
        match self {
            Self::Payment => Some(("payment", l.payment_content_max_length)),
            Self::Condition => Some(("condition", l.condition_content_max_length)),
            Self::Hazard => Some(("hazard", l.hazard_content_max_length)),
            Self::Facts => Some(("facts", l.facts_content_max_length)),
            Self::Found => Some(("found", l.found_content_max_length)),
            Self::Route => Some(("route", l.route_content_max_length)),
            Self::Unknown(_) => None,
        }
    }
}

impl PostKind for MapsPostKind {
    fn is_known(&self) -> bool {
        MapsPostKind::is_known(self)
    }

    fn validate_content(&self, post: &MapsPost, _ctx: &ValidationCtx) -> Result<(), String> {
        match self {
            Self::Payment => payment::validate_payment_post(post),
            Self::Condition => condition::validate_condition_post(post),
            Self::Hazard => hazard::validate_hazard_post(post),
            Self::Facts => facts::validate_facts_post(post),
            Self::Found => found::validate_found_post(post),
            Self::Route => route::validate_route_post(post),
            Self::Unknown(_) => Err("Validation Error: post kind is unknown".into()),
        }
    }

    fn content_references(&self, post: &MapsPost) -> Vec<ContentReference> {
        match self {
            Self::Route => route::route_references(post),
            _ => Vec::new(),
        }
    }

    fn check_counts(&self, post: &MapsPost) -> Result<(), String> {
        if let Some((name, max)) = self.content_cap() {
            check_content_cap(name, &post.content, max)?;
        }
        match self {
            Self::Payment => payment::check_payment_counts(post),
            Self::Facts => facts::check_facts_counts(post),
            Self::Route => route::check_route_counts(post),
            _ => Ok(()),
        }
    }
}

/// `/{root}/maps/v1/posts/{id}/{editId}.json`.
pub fn version_path(root: Root, id: &str, edit_id: &str) -> String {
    subspec::version_path(NAMESPACE, root, id, edit_id)
}

/// `pubky://{owner}/{root}/maps/v1/posts/{id}`.
pub fn post_uri(owner: &PubkyId, root: Root, id: &str) -> String {
    subspec::post_uri(owner, NAMESPACE, root, id)
}

/// Classifies `uri` as a `maps` post (versionless or stored), `None` for any other path.
pub fn parse_post_uri(uri: &str) -> Option<SubspecPostRef> {
    subspec::parse_post_uri(NAMESPACE, uri)
}

/// Exact `geo:` URI rounded to 5 fraction digits (about 1 m) with no `;u=` parameter.
pub fn exact_geo_uri(lat: f64, lon: f64) -> Result<String, String> {
    places::geo_uri(lat, lon, MAPS_LIMITS.geo_fraction_max_digits)
}

/// Coarse `geo:` URI rounded to 2 fraction digits (about 1 km) with no `;u=` parameter.
pub fn coarse_geo_uri(lat: f64, lon: f64) -> Result<String, String> {
    places::geo_uri(lat, lon, MAPS_LIMITS.coarse_geo_fraction_digits)
}

/// Checks `observed_at` and `expires_at` bounds relative to the post's `id` timestamp.
pub fn check_post_times(post: &MapsPost, post_id: &str) -> Result<(), String> {
    let post_micros = validate_timestamp_id_format(post_id)?;
    let observed_at: Option<i64> = match post.kind {
        MapsPostKind::Payment => serde_json::from_str::<PaymentContent>(&post.content)
            .ok()
            .and_then(|c| c.observed_at),
        MapsPostKind::Condition => parse_condition(post).and_then(|c| c.observed_at),
        MapsPostKind::Hazard => parse_hazard(post).and_then(|c| c.observed_at),
        MapsPostKind::Facts => serde_json::from_str::<FactsContent>(&post.content)
            .ok()
            .and_then(|c| c.observed_at),
        MapsPostKind::Route => route::parse_route(post).and_then(|c| c.observed_at),
        MapsPostKind::Found | MapsPostKind::Unknown(_) => None,
    };
    if let Some(observed_at) = observed_at
        && observed_at > post_micros.saturating_add(MAPS_LIMITS.observed_at_max_future_micros)
    {
        return Err(
            "Validation Error: observed_at must be at most 2 hours after the post's time".into(),
        );
    }
    match post.kind {
        MapsPostKind::Condition => {
            if let Some(c) = parse_condition(post) {
                check_expiry(
                    "condition",
                    c.expires_at,
                    post_micros,
                    MAPS_LIMITS.condition_max_lifetime_days,
                    MAPS_LIMITS.condition_max_lifetime_micros(),
                )?;
            }
        }
        MapsPostKind::Hazard => {
            if let Some(h) = parse_hazard(post) {
                check_expiry(
                    "hazard",
                    h.expires_at,
                    post_micros,
                    MAPS_LIMITS.hazard_max_lifetime_days,
                    MAPS_LIMITS.hazard_max_lifetime_micros(),
                )?;
            }
        }
        _ => {}
    }
    Ok(())
}

fn check_expiry(
    kind: &str,
    expires_at: i64,
    post_micros: i64,
    max_days: i64,
    max_micros: i64,
) -> Result<(), String> {
    if expires_at <= post_micros {
        return Err("Validation Error: expires_at must be later than the post's time".into());
    }
    if expires_at > post_micros.saturating_add(max_micros) {
        return Err(format!(
            "Validation Error: {kind} expires_at must be at most {max_days} days after the post's time"
        ));
    }
    Ok(())
}

/// Reads and validates one stored version of a `maps` post against `id`, `root` and `owner`.
pub fn read_version(
    blob: &[u8],
    id: &str,
    root: Root,
    owner: &PubkyId,
) -> Result<MapsPost, String> {
    let post = subspec::read_version::<MapsPostKind>(blob, id, root, owner)?;
    check_post_times(&post, id)?;
    Ok(post)
}

/// Creates a new `maps` post version under `root` for `owner`.
pub fn create_version(
    post: &MapsPost,
    root: Root,
    owner: &PubkyId,
    slug: Option<&str>,
) -> Result<MintedVersion, String> {
    let ctx = ValidationCtx { root };
    post.validate(None, &ctx)?;
    post.check_references(&ctx, Some(owner))?;
    let minted = post.create_version_under(NAMESPACE, root, owner, slug)?;
    check_post_times(post, &minted.id)?;
    Ok(minted)
}

/// Creates an edited `maps` post version under `root` for `owner` above `head`.
pub fn edit_version(
    post: &MapsPost,
    id: &str,
    head: &str,
    root: Root,
    owner: &PubkyId,
    slug: Option<&str>,
) -> Result<MintedVersion, String> {
    check_post_times(post, id)?;
    post.edit_version_under(NAMESPACE, id, head, root, owner, slug)
}

/// Builder constructors and typed content readers for [`MapsPost`].
pub trait MapsPostExt {
    fn new_payment(
        place: String,
        accepted: bool,
        methods: Vec<PaymentMethod>,
        note: Option<String>,
        observed_at: Option<i64>,
        attachments: Vec<PubkySocialAttachment>,
    ) -> Self;

    fn new_condition(
        place: String,
        about: String,
        state: ConditionState,
        expires_at: i64,
        note: Option<String>,
        observed_at: Option<i64>,
        attachments: Vec<PubkySocialAttachment>,
    ) -> Self;

    fn new_hazard(
        place: String,
        hazard_type: HazardType,
        heading: Option<i64>,
        expires_at: i64,
        note: Option<String>,
        observed_at: Option<i64>,
        attachments: Vec<PubkySocialAttachment>,
    ) -> Self;

    fn new_facts(
        place: String,
        tags: BTreeMap<String, String>,
        note: Option<String>,
        observed_at: Option<i64>,
        attachments: Vec<PubkySocialAttachment>,
    ) -> Self;

    #[allow(clippy::too_many_arguments)]
    fn new_found(
        place: String,
        species_embed: Option<String>,
        scientific_name: String,
        vernacular_name: Option<String>,
        individual_count: Option<i64>,
        event_date: Option<String>,
        note: Option<String>,
        attachments: Vec<PubkySocialAttachment>,
    ) -> Self;

    fn new_route(content: RouteContent, attachments: Vec<PubkySocialAttachment>) -> Self;

    fn as_payment(&self) -> Option<PaymentContent>;
    fn as_condition(&self) -> Option<ConditionContent>;
    fn as_hazard(&self) -> Option<HazardContent>;
    fn as_facts(&self) -> Option<FactsContent>;
    fn as_found(&self) -> Option<FoundContent>;
    fn as_route(&self) -> Option<RouteContent>;
}

impl MapsPostExt for MapsPost {
    fn new_payment(
        place: String,
        accepted: bool,
        methods: Vec<PaymentMethod>,
        note: Option<String>,
        observed_at: Option<i64>,
        attachments: Vec<PubkySocialAttachment>,
    ) -> Self {
        let content = serde_json::to_string(
            &PaymentContent::new(accepted, methods, note, observed_at).trimmed(),
        )
        .expect("PaymentContent always serializes");
        Self::new(
            content,
            MapsPostKind::Payment,
            Some(place),
            None,
            attachments,
        )
    }

    fn new_condition(
        place: String,
        about: String,
        state: ConditionState,
        expires_at: i64,
        note: Option<String>,
        observed_at: Option<i64>,
        attachments: Vec<PubkySocialAttachment>,
    ) -> Self {
        let content = serde_json::to_string(
            &ConditionContent::new(about, state, expires_at, note, observed_at).trimmed(),
        )
        .expect("ConditionContent always serializes");
        Self::new(
            content,
            MapsPostKind::Condition,
            Some(place),
            None,
            attachments,
        )
    }

    fn new_hazard(
        place: String,
        hazard_type: HazardType,
        heading: Option<i64>,
        expires_at: i64,
        note: Option<String>,
        observed_at: Option<i64>,
        attachments: Vec<PubkySocialAttachment>,
    ) -> Self {
        let content = serde_json::to_string(
            &HazardContent::new(hazard_type, heading, expires_at, note, observed_at).trimmed(),
        )
        .expect("HazardContent always serializes");
        Self::new(
            content,
            MapsPostKind::Hazard,
            Some(place),
            None,
            attachments,
        )
    }

    fn new_facts(
        place: String,
        tags: BTreeMap<String, String>,
        note: Option<String>,
        observed_at: Option<i64>,
        attachments: Vec<PubkySocialAttachment>,
    ) -> Self {
        let content = serde_json::to_string(&FactsContent::new(tags, note, observed_at).trimmed())
            .expect("FactsContent always serializes");
        Self::new(content, MapsPostKind::Facts, Some(place), None, attachments)
    }

    fn new_found(
        place: String,
        species_embed: Option<String>,
        scientific_name: String,
        vernacular_name: Option<String>,
        individual_count: Option<i64>,
        event_date: Option<String>,
        note: Option<String>,
        attachments: Vec<PubkySocialAttachment>,
    ) -> Self {
        let content = serde_json::to_string(
            &FoundContent::new(
                scientific_name,
                vernacular_name,
                individual_count,
                event_date,
                note,
            )
            .trimmed(),
        )
        .expect("FoundContent always serializes");
        Self::new(
            content,
            MapsPostKind::Found,
            Some(place),
            species_embed,
            attachments,
        )
    }

    fn new_route(content: RouteContent, attachments: Vec<PubkySocialAttachment>) -> Self {
        let content =
            serde_json::to_string(&content.trimmed()).expect("RouteContent always serializes");
        Self::new(content, MapsPostKind::Route, None, None, attachments)
    }

    fn as_payment(&self) -> Option<PaymentContent> {
        (self.kind == MapsPostKind::Payment)
            .then(|| serde_json::from_str(&self.content).ok())
            .flatten()
    }

    fn as_condition(&self) -> Option<ConditionContent> {
        (self.kind == MapsPostKind::Condition)
            .then(|| serde_json::from_str(&self.content).ok())
            .flatten()
    }

    fn as_hazard(&self) -> Option<HazardContent> {
        (self.kind == MapsPostKind::Hazard)
            .then(|| serde_json::from_str(&self.content).ok())
            .flatten()
    }

    fn as_facts(&self) -> Option<FactsContent> {
        (self.kind == MapsPostKind::Facts)
            .then(|| serde_json::from_str(&self.content).ok())
            .flatten()
    }

    fn as_found(&self) -> Option<FoundContent> {
        (self.kind == MapsPostKind::Found)
            .then(|| serde_json::from_str(&self.content).ok())
            .flatten()
    }

    fn as_route(&self) -> Option<RouteContent> {
        (self.kind == MapsPostKind::Route)
            .then(|| serde_json::from_str(&self.content).ok())
            .flatten()
    }
}
