//! The `payment` kind: whether Bitcoin worked at a place.

use pubky_social_specs::subspec::{check_extra, check_known, parse_content, trimmed_or_none};
use serde::{Deserialize, Serialize};
use serde_json::{Map, Value};

use crate::MapsPost;
use crate::limits::MAPS_LIMITS;
use crate::shared::{check_forbidden_member, check_note, check_observed_at, check_parent_place};

/// Bitcoin payment method used or refused at a place.
#[derive(Serialize, Deserialize, Debug, Clone, PartialEq, Eq)]
#[serde(from = "String", into = "String")]
pub enum PaymentMethod {
    Lightning,
    LightningContactless,
    Onchain,
    Unknown(String),
}

pubky_social_specs::subspec_names!(PaymentMethod {
    Lightning => "lightning",
    LightningContactless => "lightning_contactless",
    Onchain => "onchain",
});

/// Typed JSON envelope stored in `MapsPost::content` when `kind == Payment`.
#[derive(Serialize, Deserialize, Default, Clone, Debug, PartialEq)]
pub struct PaymentContent {
    pub accepted: bool,
    pub methods: Vec<PaymentMethod>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub note: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub observed_at: Option<i64>,
    #[serde(flatten)]
    pub extra: Map<String, Value>,
}

impl PaymentContent {
    pub fn new(
        accepted: bool,
        methods: Vec<PaymentMethod>,
        note: Option<String>,
        observed_at: Option<i64>,
    ) -> Self {
        Self {
            accepted,
            methods,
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

pub(crate) fn check_payment_counts(post: &MapsPost) -> Result<(), String> {
    let Ok(envelope) = serde_json::from_str::<PaymentContent>(&post.content) else {
        return Ok(());
    };
    let max = MAPS_LIMITS.payment_methods_max_count;
    if envelope.methods.len() > max {
        return Err(format!(
            "Validation Error: payment cannot have more than {max} methods"
        ));
    }
    Ok(())
}

pub(crate) fn validate_payment_post(post: &MapsPost) -> Result<(), String> {
    check_parent_place("payment", post, false)?;
    let envelope: PaymentContent = parse_content(
        "payment",
        &post.content,
        MAPS_LIMITS.payment_content_max_length,
    )?;
    check_extra(
        &envelope.extra,
        &["accepted", "methods", "note", "observed_at"],
    )?;
    check_forbidden_member(
        &envelope.extra,
        "expires_at",
        "payment carries no expires_at",
    )?;
    let min = MAPS_LIMITS.payment_methods_min_count;
    let max = MAPS_LIMITS.payment_methods_max_count;
    if envelope.methods.len() < min || envelope.methods.len() > max {
        return Err(format!(
            "Validation Error: payment methods must have {min} to {max} entries"
        ));
    }
    let mut seen: Vec<&str> = Vec::with_capacity(envelope.methods.len());
    for (index, method) in envelope.methods.iter().enumerate() {
        check_known(
            &format!("methods[{index}]"),
            method.is_known(),
            PaymentMethod::KNOWN,
            method.wire_name(),
        )?;
        let name = method.wire_name();
        if seen.contains(&name) {
            return Err(format!(
                "Validation Error: payment methods must not repeat: {name}"
            ));
        }
        seen.push(name);
    }
    check_note(envelope.note.as_deref())?;
    check_observed_at(envelope.observed_at)
}
