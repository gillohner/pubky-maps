//! The `route` kind: a planned route or a recorded track.

use pubky_social_specs::subspec::{
    check_extra, check_known, check_range, parse_content, trimmed_or_none,
};
use pubky_social_specs::{
    AllowedSchemes, ContentReference, VALIDATION_LIMITS, frozen_trim, places,
};
use serde::{Deserialize, Serialize};
use serde_json::{Map, Value};

use crate::MapsPost;
use crate::limits::MAPS_LIMITS;
use crate::polyline::validate_polyline5;
use crate::shared::{
    check_forbidden_member, check_no_parent_or_embed, check_note, check_observed_at,
    check_optional_text, check_required_text,
};

/// Activity of a route, matching OpenStreetMap `route` values.
#[derive(Serialize, Deserialize, Default, Debug, Clone, PartialEq, Eq)]
#[serde(from = "String", into = "String")]
pub enum RouteActivity {
    #[default]
    Hiking,
    Foot,
    Running,
    Bicycle,
    Mtb,
    Horse,
    Ski,
    Road,
    Unknown(String),
}

pubky_social_specs::subspec_names!(RouteActivity {
    Hiking => "hiking",
    Foot => "foot",
    Running => "running",
    Bicycle => "bicycle",
    Mtb => "mtb",
    Horse => "horse",
    Ski => "ski",
    Road => "road",
});

/// One waypoint along a route.
#[derive(Serialize, Deserialize, Default, Clone, Debug, PartialEq)]
pub struct RouteWaypoint {
    pub uri: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub name: Option<String>,
    #[serde(flatten)]
    pub extra: Map<String, Value>,
}

impl RouteWaypoint {
    pub fn new(uri: String, name: Option<String>) -> Self {
        Self {
            uri,
            name,
            extra: Map::new(),
        }
    }

    pub(crate) fn trimmed(self) -> Self {
        Self {
            name: self.name.and_then(trimmed_or_none),
            ..self
        }
    }
}

/// Typed JSON envelope stored in `MapsPost::content` when `kind == Route`.
#[derive(Serialize, Deserialize, Default, Clone, Debug, PartialEq)]
pub struct RouteContent {
    pub name: String,
    pub activity: RouteActivity,
    pub waypoints: Vec<RouteWaypoint>,
    pub line: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub distance_m: Option<i64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub ascent_m: Option<i64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub descent_m: Option<i64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub duration_s: Option<i64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub recorded: Option<bool>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub note: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub observed_at: Option<i64>,
    #[serde(flatten)]
    pub extra: Map<String, Value>,
}

impl RouteContent {
    pub fn new(
        name: String,
        activity: RouteActivity,
        waypoints: Vec<RouteWaypoint>,
        line: String,
    ) -> Self {
        Self {
            name,
            activity,
            waypoints,
            line,
            ..Default::default()
        }
    }

    pub(crate) fn trimmed(self) -> Self {
        Self {
            name: frozen_trim(&self.name).to_string(),
            waypoints: self
                .waypoints
                .into_iter()
                .map(RouteWaypoint::trimmed)
                .collect(),
            note: self.note.and_then(trimmed_or_none),
            ..self
        }
    }
}

pub(crate) fn parse_route(post: &MapsPost) -> Option<RouteContent> {
    serde_json::from_str(&post.content).ok()
}

pub(crate) fn check_route_counts(post: &MapsPost) -> Result<(), String> {
    let Some(envelope) = parse_route(post) else {
        return Ok(());
    };
    let max = MAPS_LIMITS.route_waypoints_max_count;
    if envelope.waypoints.len() > max {
        return Err(format!(
            "Validation Error: route cannot have more than {max} waypoints"
        ));
    }
    Ok(())
}

pub(crate) fn route_references(post: &MapsPost) -> Vec<ContentReference> {
    let Some(envelope) = parse_route(post) else {
        return Vec::new();
    };
    let max = VALIDATION_LIMITS.reference_uri_max_length;
    envelope
        .waypoints
        .into_iter()
        .enumerate()
        .map(|(index, wp)| ContentReference {
            field: format!("waypoints[{index}].uri"),
            uri: wp.uri,
            schemes: AllowedSchemes::Universal,
            max_code_points: max,
        })
        .collect()
}

pub(crate) fn validate_route_post(post: &MapsPost) -> Result<(), String> {
    check_no_parent_or_embed("route", post)?;
    let envelope: RouteContent =
        parse_content("route", &post.content, MAPS_LIMITS.route_content_max_length)?;
    check_extra(
        &envelope.extra,
        &[
            "name",
            "activity",
            "waypoints",
            "line",
            "distance_m",
            "ascent_m",
            "descent_m",
            "duration_s",
            "recorded",
            "note",
            "observed_at",
        ],
    )?;
    check_forbidden_member(&envelope.extra, "expires_at", "route carries no expires_at")?;
    check_required_text("name", &envelope.name, MAPS_LIMITS.route_name_max_length)?;
    check_known(
        "activity",
        envelope.activity.is_known(),
        RouteActivity::KNOWN,
        envelope.activity.wire_name(),
    )?;
    let min = MAPS_LIMITS.route_waypoints_min_count;
    let max = MAPS_LIMITS.route_waypoints_max_count;
    if envelope.waypoints.len() < min || envelope.waypoints.len() > max {
        return Err(format!(
            "Validation Error: route waypoints must have {min} to {max} entries"
        ));
    }
    for (index, wp) in envelope.waypoints.iter().enumerate() {
        check_extra(&wp.extra, &["uri", "name"])?;
        places::check_place_reference(&format!("waypoints[{index}].uri"), &wp.uri)?;
        check_optional_text(
            &format!("waypoints[{index}].name"),
            wp.name.as_deref(),
            MAPS_LIMITS.route_waypoint_name_max_length,
        )?;
    }
    validate_polyline5("line", &envelope.line)?;
    let max_metric = MAPS_LIMITS.route_metric_max_value;
    for (field, value, unit) in [
        ("distance_m", envelope.distance_m, "metres"),
        ("ascent_m", envelope.ascent_m, "metres"),
        ("descent_m", envelope.descent_m, "metres"),
        ("duration_s", envelope.duration_s, "seconds"),
    ] {
        if let Some(value) = value {
            check_range(field, value, 0, max_metric, unit)?;
        }
    }
    check_note(envelope.note.as_deref())?;
    check_observed_at(envelope.observed_at)
}
