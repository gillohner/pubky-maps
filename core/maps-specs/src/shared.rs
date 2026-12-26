//! Shared validation helpers across `maps` post kinds.

use pubky_social_specs::{
    code_point_len, frozen_trim, is_frozen_whitespace, places, validate_safe_json_int,
};
use serde_json::{Map, Value};

use crate::MapsPost;
use crate::limits::MAPS_LIMITS;

/// 2024-10-01T00:00:00Z in microseconds, matching social's `TimestampId` lower bound.
pub(crate) const MIN_TIMESTAMP_ID_MICROS: i64 = 1_727_740_800_000_000;

fn is_disallowed_control(c: char) -> bool {
    c.is_ascii_control() && !matches!(c, '\t' | '\n' | '\r')
}

pub(crate) fn check_required_text(field: &str, value: &str, max: usize) -> Result<(), String> {
    if value.chars().any(is_disallowed_control) {
        return Err(format!(
            "Validation Error: {field} must not contain control characters other than tab, newline and carriage return"
        ));
    }
    if frozen_trim(value).is_empty() || code_point_len(value) > max {
        return Err(format!(
            "Validation Error: {field} must be 1 to {max} code points and not blank"
        ));
    }
    Ok(())
}

pub(crate) fn check_optional_text(
    field: &str,
    value: Option<&str>,
    max: usize,
) -> Result<(), String> {
    let Some(value) = value else {
        return Ok(());
    };
    check_required_text(field, value, max)
}

pub(crate) fn check_note(note: Option<&str>) -> Result<(), String> {
    check_optional_text("note", note, MAPS_LIMITS.note_max_length)
}

pub(crate) fn check_observed_at(observed_at: Option<i64>) -> Result<(), String> {
    let Some(observed_at) = observed_at else {
        return Ok(());
    };
    validate_safe_json_int(observed_at)?;
    if observed_at < 0 {
        return Err("Validation Error: observed_at must be a non-negative integer".into());
    }
    Ok(())
}

pub(crate) fn check_expires_at_shape(expires_at: i64) -> Result<(), String> {
    validate_safe_json_int(expires_at)?;
    if expires_at <= MIN_TIMESTAMP_ID_MICROS {
        return Err("Validation Error: expires_at must be later than the post's time".into());
    }
    Ok(())
}

pub(crate) fn check_forbidden_member(
    extra: &Map<String, Value>,
    member: &str,
    message: &str,
) -> Result<(), String> {
    if extra.contains_key(member) {
        return Err(format!("Validation Error: {message}"));
    }
    Ok(())
}

pub(crate) fn check_parent_place(
    kind: &str,
    post: &MapsPost,
    allow_embed: bool,
) -> Result<(), String> {
    let Some(parent) = post.parent.as_deref() else {
        return Err(format!(
            "Validation Error: {kind} posts must have a parent, the place they describe"
        ));
    };
    if !allow_embed && post.embed.is_some() {
        return Err(format!("Validation Error: {kind} posts cannot have embed"));
    }
    places::check_place_reference("parent", parent)
}

pub(crate) fn check_no_parent_or_embed(kind: &str, post: &MapsPost) -> Result<(), String> {
    if post.parent.is_some() || post.embed.is_some() {
        return Err(format!(
            "Validation Error: {kind} posts cannot have parent or embed"
        ));
    }
    Ok(())
}

pub(crate) fn check_osm_tag_key(field: &str, key: &str) -> Result<(), String> {
    let max = MAPS_LIMITS.facts_tag_key_max_length;
    if key.is_empty() || code_point_len(key) > max {
        return Err(format!(
            "Validation Error: {field} must be 1 to {max} code points"
        ));
    }
    if key.chars().any(|c| c.is_ascii_control()) {
        return Err(format!(
            "Validation Error: {field} must not contain control characters"
        ));
    }
    if key.chars().any(is_frozen_whitespace) {
        return Err(format!("Validation Error: {field} must not contain spaces"));
    }
    if key.contains('=') {
        return Err(format!("Validation Error: {field} must not contain '='"));
    }
    Ok(())
}

pub(crate) fn check_osm_tag_value(field: &str, value: &str) -> Result<(), String> {
    check_required_text(field, value, MAPS_LIMITS.facts_tag_value_max_length)
}
