//! The `hazard` kind: something on a road or cycleway people should know now.

use pubky_social_specs::subspec::{
    check_extra, check_known, check_range, parse_content, trimmed_or_none,
};
use serde::{Deserialize, Serialize};
use serde_json::{Map, Value};

use crate::MapsPost;
use crate::limits::MAPS_LIMITS;
use crate::shared::{check_expires_at_shape, check_note, check_observed_at, check_parent_place};

/// Kind of temporary road or cycleway hazard.
#[derive(Serialize, Deserialize, Default, Debug, Clone, PartialEq, Eq)]
#[serde(from = "String", into = "String")]
pub enum HazardType {
    #[default]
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
    Unknown(String),
}

pubky_social_specs::subspec_names!(HazardType {
    Accident => "accident",
    Closure => "closure",
    Roadworks => "roadworks",
    Obstacle => "obstacle",
    Congestion => "congestion",
    Ice => "ice",
    Flooding => "flooding",
    PoorVisibility => "poor_visibility",
    Police => "police",
    SpeedCamera => "speed_camera",
    Other => "other",
});

/// Typed JSON envelope stored in `MapsPost::content` when `kind == Hazard`.
#[derive(Serialize, Deserialize, Default, Clone, Debug, PartialEq)]
pub struct HazardContent {
    #[serde(rename = "type")]
    pub hazard_type: HazardType,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub heading: Option<i64>,
    pub expires_at: i64,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub note: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub observed_at: Option<i64>,
    #[serde(flatten)]
    pub extra: Map<String, Value>,
}

impl HazardContent {
    pub fn new(
        hazard_type: HazardType,
        heading: Option<i64>,
        expires_at: i64,
        note: Option<String>,
        observed_at: Option<i64>,
    ) -> Self {
        Self {
            hazard_type,
            heading,
            expires_at,
            note,
            observed_at,
            extra: Map::new(),
        }
    }

    pub(crate) fn trimmed(self) -> Self {
        Self {
            note: self.note.and_then(trimmed_or_none),
            ..self
        }
    }
}

pub(crate) fn parse_hazard(post: &MapsPost) -> Option<HazardContent> {
    serde_json::from_str(&post.content).ok()
}

pub(crate) fn validate_hazard_post(post: &MapsPost) -> Result<(), String> {
    check_parent_place("hazard", post, false)?;
    let envelope: HazardContent = parse_content(
        "hazard",
        &post.content,
        MAPS_LIMITS.hazard_content_max_length,
    )?;
    check_extra(
        &envelope.extra,
        &["type", "heading", "expires_at", "note", "observed_at"],
    )?;
    check_known(
        "type",
        envelope.hazard_type.is_known(),
        HazardType::KNOWN,
        envelope.hazard_type.wire_name(),
    )?;
    if let Some(heading) = envelope.heading {
        check_range(
            "heading",
            heading,
            MAPS_LIMITS.hazard_heading_min_degrees,
            MAPS_LIMITS.hazard_heading_max_degrees,
            "degrees",
        )?;
    }
    check_expires_at_shape(envelope.expires_at)?;
    check_note(envelope.note.as_deref())?;
    if envelope.hazard_type == HazardType::Other && envelope.note.is_none() {
        return Err("Validation Error: hazard type other requires a note".into());
    }
    check_observed_at(envelope.observed_at)
}
