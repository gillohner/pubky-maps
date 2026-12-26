//! The `facts` kind: OpenStreetMap tags a user checked about a place.

use std::collections::BTreeMap;

use pubky_social_specs::frozen_trim;
use pubky_social_specs::subspec::{check_extra, parse_content, trimmed_or_none};
use serde::{Deserialize, Serialize};
use serde_json::{Map, Value};

use crate::MapsPost;
use crate::limits::MAPS_LIMITS;
use crate::shared::{
    check_forbidden_member, check_note, check_observed_at, check_osm_tag_key, check_osm_tag_value,
    check_parent_place,
};

/// Typed JSON envelope stored in `MapsPost::content` when `kind == Facts`.
#[derive(Serialize, Deserialize, Default, Clone, Debug, PartialEq)]
pub struct FactsContent {
    pub tags: BTreeMap<String, String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub note: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub observed_at: Option<i64>,
    #[serde(flatten)]
    pub extra: Map<String, Value>,
}

impl FactsContent {
    pub fn new(
        tags: BTreeMap<String, String>,
        note: Option<String>,
        observed_at: Option<i64>,
    ) -> Self {
        Self {
            tags,
            note,
            observed_at,
            extra: Map::new(),
        }
    }

    pub(crate) fn trimmed(self) -> Self {
        Self {
            tags: self
                .tags
                .into_iter()
                .map(|(k, v)| (k, frozen_trim(&v).to_string()))
                .collect(),
            note: self.note.and_then(trimmed_or_none),
            ..self
        }
    }
}

pub(crate) fn check_facts_counts(post: &MapsPost) -> Result<(), String> {
    let Ok(envelope) = serde_json::from_str::<FactsContent>(&post.content) else {
        return Ok(());
    };
    let max = MAPS_LIMITS.facts_tags_max_count;
    if envelope.tags.len() > max {
        return Err(format!(
            "Validation Error: facts cannot have more than {max} tags"
        ));
    }
    Ok(())
}

pub(crate) fn validate_facts_post(post: &MapsPost) -> Result<(), String> {
    check_parent_place("facts", post, false)?;
    let envelope: FactsContent =
        parse_content("facts", &post.content, MAPS_LIMITS.facts_content_max_length)?;
    check_extra(&envelope.extra, &["tags", "note", "observed_at"])?;
    check_forbidden_member(&envelope.extra, "expires_at", "facts carries no expires_at")?;
    let min = MAPS_LIMITS.facts_tags_min_count;
    let max = MAPS_LIMITS.facts_tags_max_count;
    if envelope.tags.len() < min || envelope.tags.len() > max {
        return Err(format!(
            "Validation Error: facts tags must have {min} to {max} entries"
        ));
    }
    for (key, value) in &envelope.tags {
        check_osm_tag_key(&format!("tags[{key}]"), key)?;
        check_osm_tag_value(&format!("tags[{key}]"), value)?;
    }
    check_note(envelope.note.as_deref())?;
    check_observed_at(envelope.observed_at)
}
