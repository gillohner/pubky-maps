//! The `condition` kind: the current state of an amenity or a path.

use pubky_social_specs::frozen_trim;
use pubky_social_specs::subspec::{check_extra, check_known, parse_content, trimmed_or_none};
use serde::{Deserialize, Serialize};
use serde_json::{Map, Value};

use crate::MapsPost;
use crate::limits::MAPS_LIMITS;
use crate::shared::{
    check_expires_at_shape, check_note, check_observed_at, check_osm_tag_key, check_osm_tag_value,
    check_parent_place,
};

/// Current state of an amenity or a path.
#[derive(Serialize, Deserialize, Default, Debug, Clone, PartialEq, Eq)]
#[serde(from = "String", into = "String")]
pub enum ConditionState {
    #[default]
    Ok,
    Closed,
    Dirty,
    Broken,
    Dry,
    Blocked,
    Muddy,
    Icy,
    Snow,
    Unknown(String),
}

pubky_social_specs::subspec_names!(ConditionState {
    Ok => "ok",
    Closed => "closed",
    Dirty => "dirty",
    Broken => "broken",
    Dry => "dry",
    Blocked => "blocked",
    Muddy => "muddy",
    Icy => "icy",
    Snow => "snow",
});

/// Typed JSON envelope stored in `MapsPost::content` when `kind == Condition`.
#[derive(Serialize, Deserialize, Default, Clone, Debug, PartialEq)]
pub struct ConditionContent {
    pub about: String,
    pub state: ConditionState,
    pub expires_at: i64,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub note: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub observed_at: Option<i64>,
    #[serde(flatten)]
    pub extra: Map<String, Value>,
}

impl ConditionContent {
    pub fn new(
        about: String,
        state: ConditionState,
        expires_at: i64,
        note: Option<String>,
        observed_at: Option<i64>,
    ) -> Self {
        Self {
            about,
            state,
            expires_at,
            note,
            observed_at,
            extra: Map::new(),
        }
    }

    pub(crate) fn trimmed(self) -> Self {
        Self {
            about: frozen_trim(&self.about).to_string(),
            note: self.note.and_then(trimmed_or_none),
            ..self
        }
    }
}

/// Default condition lifetime in days for an OpenStreetMap `key=value` tag.
pub fn default_condition_lifetime_days(about: &str) -> i64 {
    match about {
        "amenity=drinking_water" => 7,
        "amenity=toilets" => 3,
        "amenity=bench" => 30,
        "amenity=shelter" => 14,
        _ if about.starts_with("highway=") => 14,
        _ => 7,
    }
}

pub(crate) fn parse_condition(post: &MapsPost) -> Option<ConditionContent> {
    serde_json::from_str(&post.content).ok()
}

pub(crate) fn validate_condition_post(post: &MapsPost) -> Result<(), String> {
    check_parent_place("condition", post, false)?;
    let envelope: ConditionContent = parse_content(
        "condition",
        &post.content,
        MAPS_LIMITS.condition_content_max_length,
    )?;
    check_extra(
        &envelope.extra,
        &["about", "state", "expires_at", "note", "observed_at"],
    )?;
    let Some((key, value)) = envelope.about.split_once('=') else {
        return Err(
            "Validation Error: condition about must be an OpenStreetMap key=value tag".into(),
        );
    };
    check_osm_tag_key("about key", key)?;
    check_osm_tag_value("about value", value)?;
    check_known(
        "state",
        envelope.state.is_known(),
        ConditionState::KNOWN,
        envelope.state.wire_name(),
    )?;
    check_expires_at_shape(envelope.expires_at)?;
    check_note(envelope.note.as_deref())?;
    check_observed_at(envelope.observed_at)
}
