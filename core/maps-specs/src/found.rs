//! The `found` kind: a species sighting at a place (Darwin Core member names).

use pubky_social_specs::frozen_trim;
use pubky_social_specs::jscalendar::parse_local_date_time;
use pubky_social_specs::subspec::{check_extra, check_range, parse_content, trimmed_or_none};
use serde::{Deserialize, Serialize};
use serde_json::{Map, Value};

use crate::MapsPost;
use crate::limits::MAPS_LIMITS;
use crate::shared::{
    check_forbidden_member, check_note, check_optional_text, check_parent_place,
    check_required_text,
};

/// Typed JSON envelope stored in `MapsPost::content` when `kind == Found`.
#[derive(Serialize, Deserialize, Default, Clone, Debug, PartialEq)]
#[serde(rename_all = "camelCase")]
pub struct FoundContent {
    pub scientific_name: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub vernacular_name: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub individual_count: Option<i64>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub event_date: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub note: Option<String>,
    #[serde(flatten)]
    pub extra: Map<String, Value>,
}

impl FoundContent {
    pub fn new(
        scientific_name: String,
        vernacular_name: Option<String>,
        individual_count: Option<i64>,
        event_date: Option<String>,
        note: Option<String>,
    ) -> Self {
        Self {
            scientific_name,
            vernacular_name,
            individual_count,
            event_date,
            note,
            extra: Map::new(),
        }
    }

    pub(crate) fn trimmed(self) -> Self {
        Self {
            scientific_name: frozen_trim(&self.scientific_name).to_string(),
            vernacular_name: self.vernacular_name.and_then(trimmed_or_none),
            note: self.note.and_then(trimmed_or_none),
            ..self
        }
    }
}

fn validate_event_date(date: &str) -> Result<(), String> {
    let valid = date.len() == 10
        && date.is_ascii()
        && parse_local_date_time(&format!("{date}T00:00:00")).is_some();
    if !valid {
        return Err(format!(
            "Validation Error: eventDate must be a date of the form YYYY-MM-DD: {date}"
        ));
    }
    Ok(())
}

pub(crate) fn validate_found_post(post: &MapsPost) -> Result<(), String> {
    check_parent_place("found", post, true)?;
    let envelope: FoundContent =
        parse_content("found", &post.content, MAPS_LIMITS.found_content_max_length)?;
    check_extra(
        &envelope.extra,
        &[
            "scientificName",
            "vernacularName",
            "individualCount",
            "eventDate",
            "note",
        ],
    )?;
    check_forbidden_member(
        &envelope.extra,
        "observed_at",
        "found uses eventDate instead of observed_at",
    )?;
    check_forbidden_member(&envelope.extra, "expires_at", "found carries no expires_at")?;
    check_required_text(
        "scientificName",
        &envelope.scientific_name,
        MAPS_LIMITS.found_scientific_name_max_length,
    )?;
    check_optional_text(
        "vernacularName",
        envelope.vernacular_name.as_deref(),
        MAPS_LIMITS.found_vernacular_name_max_length,
    )?;
    if let Some(count) = envelope.individual_count {
        check_range(
            "individualCount",
            count,
            MAPS_LIMITS.found_individual_count_min,
            MAPS_LIMITS.found_individual_count_max,
            "individuals",
        )?;
    }
    if let Some(date) = &envelope.event_date {
        validate_event_date(date)?;
    }
    check_note(envelope.note.as_deref())
}
