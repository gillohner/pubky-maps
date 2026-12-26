//! All validation limits for the `maps` sub-spec in one pinned table.

use pubky_social_specs::{MAX_SAFE_JSON_INT, VALIDATION_LIMITS};

/// Validation limits for every `maps` kind.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct MapsLimits {
    /// Maximum length of a shared `note` member, in code points.
    pub note_max_length: usize,
    /// Maximum time `observed_at` may lie ahead of the post's time, in microseconds.
    pub observed_at_max_future_micros: i64,

    // ---- payment ----
    /// Maximum length of the raw `payment` content string, in code points.
    pub payment_content_max_length: usize,
    /// Minimum number of entries in `payment.methods`.
    pub payment_methods_min_count: usize,
    /// Maximum number of entries in `payment.methods`.
    pub payment_methods_max_count: usize,

    // ---- condition ----
    /// Maximum length of the raw `condition` content string, in code points.
    pub condition_content_max_length: usize,
    /// Maximum lifetime of a `condition` after the post's time, in days.
    pub condition_max_lifetime_days: i64,

    // ---- hazard ----
    /// Maximum length of the raw `hazard` content string, in code points.
    pub hazard_content_max_length: usize,
    /// Minimum `hazard.heading`, in degrees.
    pub hazard_heading_min_degrees: i64,
    /// Maximum `hazard.heading`, in degrees.
    pub hazard_heading_max_degrees: i64,
    /// Maximum lifetime of a `hazard` after the post's time, in days.
    pub hazard_max_lifetime_days: i64,

    // ---- facts ----
    /// Maximum length of the raw `facts` content string, in code points.
    pub facts_content_max_length: usize,
    /// Minimum number of entries in `facts.tags`.
    pub facts_tags_min_count: usize,
    /// Maximum number of entries in `facts.tags`.
    pub facts_tags_max_count: usize,
    /// Minimum length of an OpenStreetMap tag key, in code points.
    pub facts_tag_key_min_length: usize,
    /// Maximum length of an OpenStreetMap tag key, in code points.
    pub facts_tag_key_max_length: usize,
    /// Minimum length of an OpenStreetMap tag value, in code points.
    pub facts_tag_value_min_length: usize,
    /// Maximum length of an OpenStreetMap tag value, in code points.
    pub facts_tag_value_max_length: usize,

    // ---- found ----
    /// Maximum length of the raw `found` content string, in code points.
    pub found_content_max_length: usize,
    /// Minimum length of `found.scientificName`, in code points.
    pub found_scientific_name_min_length: usize,
    /// Maximum length of `found.scientificName`, in code points.
    pub found_scientific_name_max_length: usize,
    /// Minimum length of `found.vernacularName`, in code points.
    pub found_vernacular_name_min_length: usize,
    /// Maximum length of `found.vernacularName`, in code points.
    pub found_vernacular_name_max_length: usize,
    /// Minimum `found.individualCount`.
    pub found_individual_count_min: i64,
    /// Maximum `found.individualCount`.
    pub found_individual_count_max: i64,

    // ---- route ----
    /// Maximum length of the raw `route` content string, in code points.
    pub route_content_max_length: usize,
    /// Minimum length of `route.name`, in code points.
    pub route_name_min_length: usize,
    /// Maximum length of `route.name`, in code points.
    pub route_name_max_length: usize,
    /// Minimum number of waypoints in `route.waypoints`.
    pub route_waypoints_min_count: usize,
    /// Maximum number of waypoints in `route.waypoints`.
    pub route_waypoints_max_count: usize,
    /// Minimum length of `route.waypoints[].name`, in code points.
    pub route_waypoint_name_min_length: usize,
    /// Maximum length of `route.waypoints[].name`, in code points.
    pub route_waypoint_name_max_length: usize,
    /// Maximum value for `route` integer metrics (`distance_m`, `ascent_m`, `descent_m`,
    /// `duration_s`), within the JSON-safe integer range.
    pub route_metric_max_value: i64,

    // ---- places ----
    /// Maximum fraction digits in an exact `geo:` URI (about 1 m).
    pub geo_fraction_max_digits: usize,
    /// Fraction digits in a coarse public `geo:` URI (about 1 km).
    pub coarse_geo_fraction_digits: usize,
}

impl MapsLimits {
    /// Maximum `condition` lifetime after the post's time, in microseconds.
    pub const fn condition_max_lifetime_micros(&self) -> i64 {
        self.condition_max_lifetime_days * 24 * 60 * 60 * 1_000_000
    }

    /// Maximum `hazard` lifetime after the post's time, in microseconds.
    pub const fn hazard_max_lifetime_micros(&self) -> i64 {
        self.hazard_max_lifetime_days * 24 * 60 * 60 * 1_000_000
    }
}

/// Pinned validation limits for the `maps` sub-spec.
pub const MAPS_LIMITS: MapsLimits = MapsLimits {
    note_max_length: 280,
    observed_at_max_future_micros: 2 * 60 * 60 * 1_000_000,
    payment_content_max_length: 4_000,
    payment_methods_min_count: 1,
    payment_methods_max_count: 3,
    condition_content_max_length: 4_000,
    condition_max_lifetime_days: 365,
    hazard_content_max_length: 4_000,
    hazard_heading_min_degrees: 0,
    hazard_heading_max_degrees: 359,
    hazard_max_lifetime_days: 30,
    facts_content_max_length: 32_000,
    facts_tags_min_count: 1,
    facts_tags_max_count: 30,
    facts_tag_key_min_length: 1,
    facts_tag_key_max_length: 255,
    facts_tag_value_min_length: 1,
    facts_tag_value_max_length: 255,
    found_content_max_length: 4_000,
    found_scientific_name_min_length: 1,
    found_scientific_name_max_length: 100,
    found_vernacular_name_min_length: 1,
    found_vernacular_name_max_length: 100,
    found_individual_count_min: 1,
    found_individual_count_max: 10_000,
    route_content_max_length: 200_000,
    route_name_min_length: 1,
    route_name_max_length: 100,
    route_waypoints_min_count: 2,
    route_waypoints_max_count: 100,
    route_waypoint_name_min_length: 1,
    route_waypoint_name_max_length: 100,
    route_metric_max_value: MAX_SAFE_JSON_INT,
    geo_fraction_max_digits: VALIDATION_LIMITS.geo_fraction_max_digits,
    coarse_geo_fraction_digits: 2,
};
