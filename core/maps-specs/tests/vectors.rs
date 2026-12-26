use std::path::Path;

use pubky_maps_specs::{MAPS_LIMITS, MapsPostKind, NAMESPACE, parse_post_uri, read_version};
use pubky_social_specs::subspec::vectors::{Vector, check_vectors};
use pubky_social_specs::{Root, Visibility};

const PK: &str = "operrr8wsbpr3ue9d4qj41ge1kcc6r7fdiy6o3ugjrrhi4y77rdo";
const OTHER: &str = "8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo";
const TS: &str = "0032SSN7Q4EVG";
const EDIT: &str = "0032SSN7Q4EVJ";
const EXPIRES: i64 = 1_739_000_000_000_000;
const OSM_WAY: &str = "https://www.openstreetmap.org/way/481516234";
const POLY: &str = "_p~iF~ps|U_ulLnnqC_mqNvxq`@";

fn pub_url() -> String {
    format!("pubky://{PK}/pub/maps/v1/posts/{TS}/{EDIT}.json")
}

fn priv_url() -> String {
    format!("pubky://{PK}/priv/maps/v1/posts/{TS}/{EDIT}.json")
}

fn env(
    kind: &str,
    content: serde_json::Value,
    parent: Option<&str>,
    embed: Option<&str>,
) -> String {
    serde_json::json!({
        "content": content.to_string(),
        "kind": kind,
        "parent": parent,
        "embed": embed,
        "attachments": []
    })
    .to_string()
}

fn cases() -> Vec<(String, String, String)> {
    let mut list = Vec::new();
    let mut add = |name: &str, url: String, body: String| {
        list.push((name.to_string(), url, body));
    };

    // ---- Valid cases ----
    add(
        "payment_valid_accepted",
        pub_url(),
        env(
            "payment",
            serde_json::json!({ "accepted": true, "methods": ["lightning", "onchain"], "note": "Instant" }),
            Some(OSM_WAY),
            None,
        ),
    );
    add(
        "payment_valid_refused_contactless",
        pub_url(),
        env(
            "payment",
            serde_json::json!({ "accepted": false, "methods": ["lightning_contactless"], "observed_at": 1_735_891_929_000_000i64 }),
            Some("geo:47.37689,8.54169"),
            None,
        ),
    );
    add(
        "condition_valid_water_dry",
        pub_url(),
        env(
            "condition",
            serde_json::json!({ "about": "amenity=drinking_water", "state": "dry", "expires_at": EXPIRES }),
            Some(OSM_WAY),
            None,
        ),
    );
    add(
        "condition_valid_path_icy_with_note",
        pub_url(),
        env(
            "condition",
            serde_json::json!({ "about": "highway=path", "state": "icy", "expires_at": EXPIRES, "note": "Carry microspikes" }),
            Some("https://www.openstreetmap.org/node/42"),
            None,
        ),
    );
    add(
        "hazard_valid_obstacle",
        pub_url(),
        env(
            "hazard",
            serde_json::json!({ "type": "obstacle", "heading": 120, "note": "Tree on the right lane", "expires_at": EXPIRES }),
            Some("geo:47.37,8.54"),
            None,
        ),
    );
    add(
        "hazard_valid_other_with_note",
        pub_url(),
        env(
            "hazard",
            serde_json::json!({ "type": "other", "note": "Race barrier", "expires_at": EXPIRES }),
            Some("geo:47.37,8.54"),
            None,
        ),
    );
    add(
        "facts_valid_tags",
        pub_url(),
        env(
            "facts",
            serde_json::json!({
                "tags": {
                    "wheelchair": "yes",
                    "toilets:wheelchair": "no",
                    "opening_hours": "Mo-Fr 09:00-18:00"
                }
            }),
            Some(OSM_WAY),
            None,
        ),
    );
    add(
        "found_valid_with_wikidata_embed",
        pub_url(),
        env(
            "found",
            serde_json::json!({
                "scientificName": "Cantharellus cibarius",
                "vernacularName": "Chanterelle",
                "individualCount": 12,
                "eventDate": "2026-09-12"
            }),
            Some("geo:47.38,8.54"),
            Some("https://www.wikidata.org/wiki/Q188749"),
        ),
    );
    add(
        "found_valid_without_embed",
        pub_url(),
        env(
            "found",
            serde_json::json!({ "scientificName": "Boletus edulis" }),
            Some("https://www.openstreetmap.org/relation/62273"),
            None,
        ),
    );
    add(
        "route_valid_private",
        priv_url(),
        env(
            "route",
            serde_json::json!({
                "name": "Old town walk",
                "activity": "foot",
                "waypoints": [
                    { "uri": "geo:38.5,-120.2" },
                    { "uri": "geo:43.252,-126.453", "name": "End" }
                ],
                "line": POLY,
                "distance_m": 4200,
                "ascent_m": 120,
                "descent_m": 80,
                "duration_s": 3600,
                "recorded": false
            }),
            None,
            None,
        ),
    );
    add(
        "route_valid_public_shared",
        pub_url(),
        env(
            "route",
            serde_json::json!({
                "name": "Ridge hike",
                "activity": "hiking",
                "waypoints": [
                    { "uri": "https://www.openstreetmap.org/node/1", "name": "Trailhead" },
                    { "uri": "geo:47.12345,8.54321" }
                ],
                "line": POLY,
                "recorded": true
            }),
            None,
            None,
        ),
    );
    add(
        "unknown_members_kept_on_envelope_content_and_waypoint",
        priv_url(),
        serde_json::json!({
            "content": serde_json::json!({
                "name": "Future route",
                "activity": "bicycle",
                "waypoints": [
                    { "uri": "geo:47,8", "future_wp": 7 },
                    { "uri": "geo:47.1,8.1" }
                ],
                "line": POLY,
                "surface": "gravel"
            }).to_string(),
            "kind": "route",
            "parent": null,
            "embed": null,
            "attachments": [],
            "client": "pubky-maps"
        })
        .to_string(),
    );

    // ---- Path, envelope & place refusals ----
    add(
        "refuse_wrong_namespace",
        format!("pubky://{PK}/pub/social/v1/posts/{TS}/{EDIT}.json"),
        env(
            "payment",
            serde_json::json!({ "accepted": true, "methods": ["lightning"] }),
            Some(OSM_WAY),
            None,
        ),
    );
    add(
        "refuse_versionless_uri",
        format!("pubky://{PK}/pub/maps/v1/posts/{TS}"),
        env(
            "payment",
            serde_json::json!({ "accepted": true, "methods": ["lightning"] }),
            Some(OSM_WAY),
            None,
        ),
    );
    add(
        "refuse_unknown_kind",
        pub_url(),
        env("checkin", serde_json::json!({}), Some(OSM_WAY), None),
    );
    add(
        "refuse_geo_uncertainty_param",
        pub_url(),
        env(
            "found",
            serde_json::json!({ "scientificName": "Cantharellus cibarius" }),
            Some("geo:47.38,8.54;u=1000"),
            None,
        ),
    );
    add(
        "refuse_geo_trailing_zero",
        pub_url(),
        env(
            "payment",
            serde_json::json!({ "accepted": true, "methods": ["lightning"] }),
            Some("geo:47.380,8.54"),
            None,
        ),
    );
    add(
        "refuse_non_canonical_osm_url",
        pub_url(),
        env(
            "payment",
            serde_json::json!({ "accepted": true, "methods": ["lightning"] }),
            Some("https://osm.org/way/481516234"),
            None,
        ),
    );

    // ---- payment refusals ----
    add(
        "payment_refuse_missing_parent",
        pub_url(),
        env(
            "payment",
            serde_json::json!({ "accepted": true, "methods": ["lightning"] }),
            None,
            None,
        ),
    );
    add(
        "payment_refuse_embed",
        pub_url(),
        env(
            "payment",
            serde_json::json!({ "accepted": true, "methods": ["lightning"] }),
            Some(OSM_WAY),
            Some("https://example.com/"),
        ),
    );
    add(
        "payment_refuse_empty_methods",
        pub_url(),
        env(
            "payment",
            serde_json::json!({ "accepted": true, "methods": [] }),
            Some(OSM_WAY),
            None,
        ),
    );
    add(
        "payment_refuse_too_many_methods",
        pub_url(),
        env(
            "payment",
            serde_json::json!({ "accepted": true, "methods": ["lightning", "onchain", "lightning_contactless", "cash"] }),
            Some(OSM_WAY),
            None,
        ),
    );
    add(
        "payment_refuse_duplicate_methods",
        pub_url(),
        env(
            "payment",
            serde_json::json!({ "accepted": true, "methods": ["lightning", "lightning"] }),
            Some(OSM_WAY),
            None,
        ),
    );
    add(
        "payment_refuse_unknown_method",
        pub_url(),
        env(
            "payment",
            serde_json::json!({ "accepted": true, "methods": ["cash"] }),
            Some(OSM_WAY),
            None,
        ),
    );
    add(
        "payment_refuse_expires_at",
        pub_url(),
        env(
            "payment",
            serde_json::json!({ "accepted": true, "methods": ["lightning"], "expires_at": EXPIRES }),
            Some(OSM_WAY),
            None,
        ),
    );
    add(
        "payment_refuse_blank_note",
        pub_url(),
        env(
            "payment",
            serde_json::json!({ "accepted": true, "methods": ["lightning"], "note": "   " }),
            Some(OSM_WAY),
            None,
        ),
    );
    add(
        "payment_refuse_note_too_long",
        pub_url(),
        env(
            "payment",
            serde_json::json!({ "accepted": true, "methods": ["lightning"], "note": "a".repeat(MAPS_LIMITS.note_max_length + 1) }),
            Some(OSM_WAY),
            None,
        ),
    );
    add(
        "payment_refuse_negative_observed_at",
        pub_url(),
        env(
            "payment",
            serde_json::json!({ "accepted": true, "methods": ["lightning"], "observed_at": -1 }),
            Some(OSM_WAY),
            None,
        ),
    );
    add(
        "payment_refuse_unsafe_extra_int",
        pub_url(),
        env(
            "payment",
            serde_json::json!({ "accepted": true, "methods": ["lightning"], "extra_num": 9_007_199_254_740_992i64 }),
            Some(OSM_WAY),
            None,
        ),
    );
    add(
        "payment_refuse_content_over_cap",
        pub_url(),
        serde_json::json!({
            "content": "x".repeat(MAPS_LIMITS.payment_content_max_length + 1),
            "kind": "payment",
            "parent": OSM_WAY,
            "attachments": []
        })
        .to_string(),
    );

    // ---- condition refusals ----
    add(
        "condition_refuse_missing_parent",
        pub_url(),
        env(
            "condition",
            serde_json::json!({ "about": "amenity=bench", "state": "ok", "expires_at": EXPIRES }),
            None,
            None,
        ),
    );
    add(
        "condition_refuse_embed",
        pub_url(),
        env(
            "condition",
            serde_json::json!({ "about": "amenity=bench", "state": "ok", "expires_at": EXPIRES }),
            Some(OSM_WAY),
            Some("https://example.com/"),
        ),
    );
    add(
        "condition_refuse_about_missing_equals",
        pub_url(),
        env(
            "condition",
            serde_json::json!({ "about": "water", "state": "dry", "expires_at": EXPIRES }),
            Some(OSM_WAY),
            None,
        ),
    );
    add(
        "condition_refuse_about_empty_key",
        pub_url(),
        env(
            "condition",
            serde_json::json!({ "about": "=yes", "state": "ok", "expires_at": EXPIRES }),
            Some(OSM_WAY),
            None,
        ),
    );
    add(
        "condition_refuse_about_space_in_key",
        pub_url(),
        env(
            "condition",
            serde_json::json!({ "about": "drinking water=yes", "state": "ok", "expires_at": EXPIRES }),
            Some(OSM_WAY),
            None,
        ),
    );
    add(
        "condition_refuse_about_blank_value",
        pub_url(),
        env(
            "condition",
            serde_json::json!({ "about": "amenity=   ", "state": "ok", "expires_at": EXPIRES }),
            Some(OSM_WAY),
            None,
        ),
    );
    add(
        "condition_refuse_unknown_state",
        pub_url(),
        env(
            "condition",
            serde_json::json!({ "about": "amenity=bench", "state": "wet", "expires_at": EXPIRES }),
            Some(OSM_WAY),
            None,
        ),
    );
    add(
        "condition_refuse_old_expires_at",
        pub_url(),
        env(
            "condition",
            serde_json::json!({ "about": "amenity=bench", "state": "ok", "expires_at": 1_000_000 }),
            Some(OSM_WAY),
            None,
        ),
    );

    // ---- hazard refusals ----
    add(
        "hazard_refuse_missing_parent",
        pub_url(),
        env(
            "hazard",
            serde_json::json!({ "type": "accident", "expires_at": EXPIRES }),
            None,
            None,
        ),
    );
    add(
        "hazard_refuse_embed",
        pub_url(),
        env(
            "hazard",
            serde_json::json!({ "type": "accident", "expires_at": EXPIRES }),
            Some("geo:47.37,8.54"),
            Some("https://example.com/"),
        ),
    );
    add(
        "hazard_refuse_unknown_type",
        pub_url(),
        env(
            "hazard",
            serde_json::json!({ "type": "rockfall", "expires_at": EXPIRES }),
            Some("geo:47.37,8.54"),
            None,
        ),
    );
    add(
        "hazard_refuse_heading_negative",
        pub_url(),
        env(
            "hazard",
            serde_json::json!({ "type": "accident", "heading": -1, "expires_at": EXPIRES }),
            Some("geo:47.37,8.54"),
            None,
        ),
    );
    add(
        "hazard_refuse_heading_360",
        pub_url(),
        env(
            "hazard",
            serde_json::json!({ "type": "accident", "heading": 360, "expires_at": EXPIRES }),
            Some("geo:47.37,8.54"),
            None,
        ),
    );
    add(
        "hazard_refuse_other_without_note",
        pub_url(),
        env(
            "hazard",
            serde_json::json!({ "type": "other", "expires_at": EXPIRES }),
            Some("geo:47.37,8.54"),
            None,
        ),
    );

    // ---- facts refusals ----
    add(
        "facts_refuse_missing_parent",
        pub_url(),
        env(
            "facts",
            serde_json::json!({ "tags": { "wheelchair": "yes" } }),
            None,
            None,
        ),
    );
    add(
        "facts_refuse_embed",
        pub_url(),
        env(
            "facts",
            serde_json::json!({ "tags": { "wheelchair": "yes" } }),
            Some(OSM_WAY),
            Some("https://example.com/"),
        ),
    );
    add(
        "facts_refuse_expires_at",
        pub_url(),
        env(
            "facts",
            serde_json::json!({ "tags": { "wheelchair": "yes" }, "expires_at": EXPIRES }),
            Some(OSM_WAY),
            None,
        ),
    );
    add(
        "facts_refuse_empty_tags",
        pub_url(),
        env(
            "facts",
            serde_json::json!({ "tags": {} }),
            Some(OSM_WAY),
            None,
        ),
    );
    add(
        "facts_refuse_too_many_tags",
        pub_url(),
        env(
            "facts",
            serde_json::json!({
                "tags": (0..=MAPS_LIMITS.facts_tags_max_count)
                    .map(|i| (format!("k{i}"), "v".to_string()))
                    .collect::<std::collections::BTreeMap<_, _>>()
            }),
            Some(OSM_WAY),
            None,
        ),
    );
    add(
        "facts_refuse_key_with_space",
        pub_url(),
        env(
            "facts",
            serde_json::json!({ "tags": { "opening hours": "24/7" } }),
            Some(OSM_WAY),
            None,
        ),
    );
    add(
        "facts_refuse_key_with_equals",
        pub_url(),
        env(
            "facts",
            serde_json::json!({ "tags": { "a=b": "1" } }),
            Some(OSM_WAY),
            None,
        ),
    );
    add(
        "facts_refuse_key_too_long",
        pub_url(),
        env(
            "facts",
            serde_json::json!({ "tags": { "k".repeat(MAPS_LIMITS.facts_tag_key_max_length + 1): "1" } }),
            Some(OSM_WAY),
            None,
        ),
    );
    add(
        "facts_refuse_blank_value",
        pub_url(),
        env(
            "facts",
            serde_json::json!({ "tags": { "wheelchair": "  " } }),
            Some(OSM_WAY),
            None,
        ),
    );
    add(
        "facts_refuse_value_too_long",
        pub_url(),
        env(
            "facts",
            serde_json::json!({ "tags": { "wheelchair": "x".repeat(MAPS_LIMITS.facts_tag_value_max_length + 1) } }),
            Some(OSM_WAY),
            None,
        ),
    );

    // ---- found refusals ----
    add(
        "found_refuse_missing_parent",
        pub_url(),
        env(
            "found",
            serde_json::json!({ "scientificName": "Boletus edulis" }),
            None,
            None,
        ),
    );
    add(
        "found_refuse_blank_scientific_name",
        pub_url(),
        env(
            "found",
            serde_json::json!({ "scientificName": "  " }),
            Some("geo:47.38,8.54"),
            None,
        ),
    );
    add(
        "found_refuse_scientific_name_too_long",
        pub_url(),
        env(
            "found",
            serde_json::json!({ "scientificName": "s".repeat(MAPS_LIMITS.found_scientific_name_max_length + 1) }),
            Some("geo:47.38,8.54"),
            None,
        ),
    );
    add(
        "found_refuse_blank_vernacular_name",
        pub_url(),
        env(
            "found",
            serde_json::json!({ "scientificName": "Boletus edulis", "vernacularName": "  " }),
            Some("geo:47.38,8.54"),
            None,
        ),
    );
    add(
        "found_refuse_vernacular_name_too_long",
        pub_url(),
        env(
            "found",
            serde_json::json!({ "scientificName": "Boletus edulis", "vernacularName": "v".repeat(MAPS_LIMITS.found_vernacular_name_max_length + 1) }),
            Some("geo:47.38,8.54"),
            None,
        ),
    );
    add(
        "found_refuse_count_zero",
        pub_url(),
        env(
            "found",
            serde_json::json!({ "scientificName": "Boletus edulis", "individualCount": 0 }),
            Some("geo:47.38,8.54"),
            None,
        ),
    );
    add(
        "found_refuse_count_over_max",
        pub_url(),
        env(
            "found",
            serde_json::json!({ "scientificName": "Boletus edulis", "individualCount": MAPS_LIMITS.found_individual_count_max + 1 }),
            Some("geo:47.38,8.54"),
            None,
        ),
    );
    add(
        "found_refuse_bad_event_date",
        pub_url(),
        env(
            "found",
            serde_json::json!({ "scientificName": "Boletus edulis", "eventDate": "2026-02-29" }),
            Some("geo:47.38,8.54"),
            None,
        ),
    );
    add(
        "found_refuse_observed_at",
        pub_url(),
        env(
            "found",
            serde_json::json!({ "scientificName": "Boletus edulis", "observed_at": 1_735_891_929_000_000i64 }),
            Some("geo:47.38,8.54"),
            None,
        ),
    );
    add(
        "found_refuse_expires_at",
        pub_url(),
        env(
            "found",
            serde_json::json!({ "scientificName": "Boletus edulis", "expires_at": EXPIRES }),
            Some("geo:47.38,8.54"),
            None,
        ),
    );

    // ---- route refusals ----
    add(
        "route_refuse_parent",
        priv_url(),
        env(
            "route",
            serde_json::json!({
                "name": "Walk",
                "activity": "foot",
                "waypoints": [{ "uri": "geo:47,8" }, { "uri": "geo:47.1,8.1" }],
                "line": POLY
            }),
            Some("geo:47,8"),
            None,
        ),
    );
    add(
        "route_refuse_embed",
        priv_url(),
        env(
            "route",
            serde_json::json!({
                "name": "Walk",
                "activity": "foot",
                "waypoints": [{ "uri": "geo:47,8" }, { "uri": "geo:47.1,8.1" }],
                "line": POLY
            }),
            None,
            Some("https://example.com/"),
        ),
    );
    add(
        "route_refuse_blank_name",
        priv_url(),
        env(
            "route",
            serde_json::json!({
                "name": "   ",
                "activity": "foot",
                "waypoints": [{ "uri": "geo:47,8" }, { "uri": "geo:47.1,8.1" }],
                "line": POLY
            }),
            None,
            None,
        ),
    );
    add(
        "route_refuse_name_too_long",
        priv_url(),
        env(
            "route",
            serde_json::json!({
                "name": "r".repeat(MAPS_LIMITS.route_name_max_length + 1),
                "activity": "foot",
                "waypoints": [{ "uri": "geo:47,8" }, { "uri": "geo:47.1,8.1" }],
                "line": POLY
            }),
            None,
            None,
        ),
    );
    add(
        "route_refuse_unknown_activity",
        priv_url(),
        env(
            "route",
            serde_json::json!({
                "name": "Flight",
                "activity": "paragliding",
                "waypoints": [{ "uri": "geo:47,8" }, { "uri": "geo:47.1,8.1" }],
                "line": POLY
            }),
            None,
            None,
        ),
    );
    add(
        "route_refuse_one_waypoint",
        priv_url(),
        env(
            "route",
            serde_json::json!({
                "name": "Short",
                "activity": "foot",
                "waypoints": [{ "uri": "geo:47,8" }],
                "line": POLY
            }),
            None,
            None,
        ),
    );
    add(
        "route_refuse_too_many_waypoints",
        priv_url(),
        env(
            "route",
            serde_json::json!({
                "name": "Many",
                "activity": "foot",
                "waypoints": vec![serde_json::json!({ "uri": "geo:47,8" }); MAPS_LIMITS.route_waypoints_max_count + 1],
                "line": POLY
            }),
            None,
            None,
        ),
    );
    add(
        "route_refuse_non_canonical_waypoint_geo",
        priv_url(),
        env(
            "route",
            serde_json::json!({
                "name": "Bad waypoint",
                "activity": "foot",
                "waypoints": [{ "uri": "geo:47,8;u=50" }, { "uri": "geo:47.1,8.1" }],
                "line": POLY
            }),
            None,
            None,
        ),
    );
    add(
        "route_refuse_blank_waypoint_name",
        priv_url(),
        env(
            "route",
            serde_json::json!({
                "name": "Blank wp",
                "activity": "foot",
                "waypoints": [{ "uri": "geo:47,8", "name": "   " }, { "uri": "geo:47.1,8.1" }],
                "line": POLY
            }),
            None,
            None,
        ),
    );
    add(
        "route_refuse_private_other_waypoint",
        priv_url(),
        env(
            "route",
            serde_json::json!({
                "name": "Other private",
                "activity": "foot",
                "waypoints": [
                    { "uri": format!("pubky://{OTHER}/priv/maps/v1/posts/{TS}") },
                    { "uri": "geo:47.1,8.1" }
                ],
                "line": POLY
            }),
            None,
            None,
        ),
    );
    add(
        "route_refuse_bad_polyline",
        priv_url(),
        env(
            "route",
            serde_json::json!({
                "name": "Bad line",
                "activity": "foot",
                "waypoints": [{ "uri": "geo:47,8" }, { "uri": "geo:47.1,8.1" }],
                "line": "not-a-polyline!"
            }),
            None,
            None,
        ),
    );
    add(
        "route_refuse_single_point_polyline",
        priv_url(),
        env(
            "route",
            serde_json::json!({
                "name": "One point",
                "activity": "foot",
                "waypoints": [{ "uri": "geo:47,8" }, { "uri": "geo:47.1,8.1" }],
                "line": "_p~iF~ps|U"
            }),
            None,
            None,
        ),
    );
    add(
        "route_refuse_negative_distance",
        priv_url(),
        env(
            "route",
            serde_json::json!({
                "name": "Negative",
                "activity": "foot",
                "waypoints": [{ "uri": "geo:47,8" }, { "uri": "geo:47.1,8.1" }],
                "line": POLY,
                "distance_m": -10
            }),
            None,
            None,
        ),
    );
    add(
        "route_refuse_negative_duration",
        priv_url(),
        env(
            "route",
            serde_json::json!({
                "name": "Negative duration",
                "activity": "foot",
                "waypoints": [{ "uri": "geo:47,8" }, { "uri": "geo:47.1,8.1" }],
                "line": POLY,
                "duration_s": -1
            }),
            None,
            None,
        ),
    );
    add(
        "route_refuse_expires_at",
        priv_url(),
        env(
            "route",
            serde_json::json!({
                "name": "Expires",
                "activity": "foot",
                "waypoints": [{ "uri": "geo:47,8" }, { "uri": "geo:47.1,8.1" }],
                "line": POLY,
                "expires_at": EXPIRES
            }),
            None,
            None,
        ),
    );
    add(
        "route_refuse_content_over_200k",
        priv_url(),
        serde_json::json!({
            "content": "x".repeat(MAPS_LIMITS.route_content_max_length + 1),
            "kind": "route",
            "parent": null,
            "embed": null,
            "attachments": []
        })
        .to_string(),
    );

    list
}

fn time_cases() -> Vec<(String, String, String)> {
    let day = 24 * 60 * 60 * 1_000_000i64;
    let id_micros = 1_738_219_028_291_000i64;
    let max_obs = id_micros + MAPS_LIMITS.observed_at_max_future_micros;
    let max_cond = id_micros + MAPS_LIMITS.condition_max_lifetime_days * day;
    let max_haz = id_micros + MAPS_LIMITS.hazard_max_lifetime_days * day;

    vec![
        (
            "time_observed_at_at_two_hour_limit".into(),
            pub_url(),
            env(
                "payment",
                serde_json::json!({ "accepted": true, "methods": ["lightning"], "observed_at": max_obs }),
                Some(OSM_WAY),
                None,
            ),
        ),
        (
            "time_refuse_observed_at_past_two_hours".into(),
            pub_url(),
            env(
                "payment",
                serde_json::json!({ "accepted": true, "methods": ["lightning"], "observed_at": max_obs + 1 }),
                Some(OSM_WAY),
                None,
            ),
        ),
        (
            "time_condition_expires_at_365_days".into(),
            pub_url(),
            env(
                "condition",
                serde_json::json!({ "about": "amenity=bench", "state": "ok", "expires_at": max_cond }),
                Some(OSM_WAY),
                None,
            ),
        ),
        (
            "time_refuse_condition_expires_at_not_later_than_post".into(),
            pub_url(),
            env(
                "condition",
                serde_json::json!({ "about": "amenity=bench", "state": "ok", "expires_at": id_micros }),
                Some(OSM_WAY),
                None,
            ),
        ),
        (
            "time_refuse_condition_expires_at_over_365_days".into(),
            pub_url(),
            env(
                "condition",
                serde_json::json!({ "about": "amenity=bench", "state": "ok", "expires_at": max_cond + 1 }),
                Some(OSM_WAY),
                None,
            ),
        ),
        (
            "time_hazard_expires_at_30_days".into(),
            pub_url(),
            env(
                "hazard",
                serde_json::json!({ "type": "ice", "expires_at": max_haz }),
                Some("geo:47.37,8.54"),
                None,
            ),
        ),
        (
            "time_refuse_hazard_expires_at_over_30_days".into(),
            pub_url(),
            env(
                "hazard",
                serde_json::json!({ "type": "ice", "expires_at": max_haz + 1 }),
                Some("geo:47.37,8.54"),
                None,
            ),
        ),
    ]
}

fn time_verdict(url: &str, body: &str) -> String {
    let Some(at) = parse_post_uri(url) else {
        return format!("Validation Error: not a {NAMESPACE} post version: {url}");
    };
    if at.version.is_none() {
        return format!("Validation Error: not a stored version: {url}");
    }
    let root = match at.visibility {
        Visibility::Public => Root::Pub,
        Visibility::Private => Root::Priv,
    };
    match read_version(body.as_bytes(), &at.id, root, &at.owner) {
        Ok(_) => "ok".to_string(),
        Err(e) => e,
    }
}

#[test]
fn vectors_match_recorded_file() {
    let path = Path::new(env!("CARGO_MANIFEST_DIR")).join("vectors/maps.jsonl");
    let all = cases();
    let count =
        check_vectors::<MapsPostKind>(NAMESPACE, &path, &all).expect("maps sub-spec vectors match");
    assert!(count >= 40, "expected full vector coverage, got {count}");
    let text = std::fs::read_to_string(&path).unwrap();
    for line in text.lines() {
        let v: Vector = serde_json::from_str(line).unwrap();
        if v.name.starts_with("refuse_") || v.name.contains("_refuse_") {
            assert!(
                v.verdict.starts_with("Validation Error:"),
                "{}: expected Validation Error, got {:?}",
                v.name,
                v.verdict
            );
        } else {
            assert_eq!(v.verdict, "ok", "{}: expected ok", v.name);
        }
    }
}

#[test]
fn time_vectors_match_recorded_file() {
    let path = Path::new(env!("CARGO_MANIFEST_DIR")).join("vectors/maps_times.jsonl");
    let fresh: Vec<Vector> = time_cases()
        .into_iter()
        .map(|(name, url, body)| {
            let verdict = time_verdict(&url, &body);
            Vector {
                name,
                url,
                body,
                verdict,
            }
        })
        .collect();
    if std::env::var("RECORD_VECTORS").as_deref() == Ok("1") {
        let lines: Vec<String> = fresh
            .iter()
            .map(|v| serde_json::to_string(v).expect("vector serializes"))
            .collect();
        std::fs::write(&path, lines.join("\n") + "\n").unwrap();
    }
    let text = std::fs::read_to_string(&path).expect("maps_times.jsonl");
    let recorded: Vec<Vector> = text
        .lines()
        .map(serde_json::from_str)
        .collect::<Result<_, _>>()
        .unwrap();
    assert_eq!(recorded, fresh);
    for v in &recorded {
        if v.name.contains("_refuse_") {
            assert!(v.verdict.starts_with("Validation Error:"), "{}", v.name);
        } else {
            assert_eq!(v.verdict, "ok", "{}", v.name);
        }
    }
}
