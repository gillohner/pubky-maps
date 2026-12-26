use std::collections::BTreeMap;

use pubky_maps_specs::{
    ConditionState, HazardType, MAPS_LIMITS, MapsPost, MapsPostExt, MapsPostKind, NAMESPACE,
    OsmObject, PUB_CTX, PaymentMethod, PubkyId, PubkySocialAttachment, Root, RouteActivity,
    RouteContent, RouteWaypoint, ValidationCtx, check_place_reference, check_post_times,
    coarse_geo_uri, create_version, decode_polyline5, default_condition_lifetime_days,
    edit_version, encode_polyline5, exact_geo_uri, osm_url, parse_post_uri, post_uri, read_version,
    version_path,
};
use pubky_social_specs::mint_timestamp_micros;
use pubky_social_specs::subspec::validate_namespace;
use pubky_social_specs::traits::Validatable;

const OWNER_ID: &str = "operrr8wsbpr3ue9d4qj41ge1kcc6r7fdiy6o3ugjrrhi4y77rdo";
const OTHER_ID: &str = "8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo";
// 2025-01-30T07:57:08.291Z in Crockford TimestampId (1_738_219_028_291_000 us).
const POST_ID: &str = "0032SSN7Q4EVG";
const POST_MICROS: i64 = 1_738_219_028_291_000;

fn owner() -> PubkyId {
    PubkyId::try_from(OWNER_ID).expect("valid pubky id")
}

fn osm_way() -> String {
    osm_url(OsmObject::Way, 481_516_234)
}

#[test]
fn namespace_and_paths_follow_subspec() {
    assert_eq!(NAMESPACE, "maps");
    assert_eq!(validate_namespace(NAMESPACE), Ok(()));
    let id = POST_ID;
    let edit_id = "0032SSN7Q4EVJ";
    assert_eq!(
        version_path(Root::Pub, id, edit_id),
        format!("/pub/maps/v1/posts/{id}/{edit_id}.json")
    );
    assert_eq!(
        version_path(Root::Priv, id, edit_id),
        format!("/priv/maps/v1/posts/{id}/{edit_id}.json")
    );
    let uri = post_uri(&owner(), Root::Pub, id);
    assert_eq!(uri, format!("pubky://{OWNER_ID}/pub/maps/v1/posts/{id}"));
    let parsed = parse_post_uri(&uri).expect("maps uri");
    assert_eq!(parsed.id, id);
    assert_eq!(parsed.version, None);

    let full = format!("pubky://{OWNER_ID}/priv/maps/v1/posts/{id}/{edit_id}-hike.json");
    let parsed_full = parse_post_uri(&full).expect("stored maps version");
    assert_eq!(parsed_full.version.as_deref(), Some(edit_id));
    assert_eq!(parsed_full.label.as_deref(), Some("hike"));

    assert_eq!(
        parse_post_uri(&format!("pubky://{OWNER_ID}/pub/social/v1/posts/{id}")),
        None
    );
}

#[test]
fn place_spelling_uses_places_module_without_uncertainty_param() {
    assert_eq!(
        exact_geo_uri(47.376_887, 8.541_694),
        Ok("geo:47.37689,8.54169".into())
    );
    assert_eq!(
        coarse_geo_uri(47.376_887, 8.541_694),
        Ok("geo:47.38,8.54".into())
    );
    assert!(check_place_reference("parent", "geo:47.38,8.54").is_ok());
    assert!(check_place_reference("parent", &osm_way()).is_ok());
    assert!(check_place_reference("parent", "geo:47.38,8.54;u=1000").is_err());
    assert!(check_place_reference("parent", "https://osm.org/way/1").is_err());
}

#[test]
fn builders_round_trip_and_mint_versions() {
    let future_7d = mint_timestamp_micros() + 7 * 24 * 60 * 60 * 1_000_000i64;
    let payment = MapsPost::new_payment(
        osm_way(),
        true,
        vec![PaymentMethod::Lightning, PaymentMethod::Onchain],
        Some("  fast LN  ".into()),
        None,
        vec![],
    );
    let minted = create_version(&payment, Root::Pub, &owner(), None).expect("mint payment");
    assert!(minted.path.starts_with("/pub/maps/v1/posts/"));
    let bytes = serde_json::to_vec(&payment).unwrap();
    let read = read_version(&bytes, &minted.id, Root::Pub, &owner()).expect("read payment");
    assert_eq!(read.as_payment().unwrap().note.as_deref(), Some("fast LN"));

    let condition = MapsPost::new_condition(
        exact_geo_uri(46.00547, 8.95186).unwrap(),
        "  amenity=drinking_water ".into(),
        ConditionState::Dry,
        future_7d,
        Some("   ".into()),
        None,
        vec![],
    );
    let minted_c = create_version(&condition, Root::Pub, &owner(), None).expect("mint condition");
    let read_c = read_version(
        &serde_json::to_vec(&condition).unwrap(),
        &minted_c.id,
        Root::Pub,
        &owner(),
    )
    .expect("read condition");
    assert_eq!(read_c.as_condition().unwrap().note, None);

    let hazard = MapsPost::new_hazard(
        exact_geo_uri(47.37, 8.54).unwrap(),
        HazardType::Obstacle,
        Some(120),
        future_7d,
        Some("Tree on right lane".into()),
        None,
        vec![],
    );
    let minted_h = create_version(&hazard, Root::Pub, &owner(), None).expect("mint hazard");
    let _ = read_version(
        &serde_json::to_vec(&hazard).unwrap(),
        &minted_h.id,
        Root::Pub,
        &owner(),
    )
    .expect("read hazard");

    let mut tags = BTreeMap::new();
    tags.insert("wheelchair".into(), " yes ".into());
    tags.insert("opening_hours".into(), "Mo-Fr 09:00-18:00".into());
    let facts = MapsPost::new_facts(osm_way(), tags, None, None, vec![]);
    let minted_f = create_version(&facts, Root::Pub, &owner(), None).expect("mint facts");
    let edited_f = edit_version(
        &facts,
        &minted_f.id,
        &minted_f.edit_id,
        Root::Pub,
        &owner(),
        None,
    )
    .expect("edit facts");
    assert!(edited_f.edit_id > minted_f.edit_id);

    let found = MapsPost::new_found(
        coarse_geo_uri(47.37689, 8.54169).unwrap(),
        Some("https://www.wikidata.org/wiki/Q188749".into()),
        "  Cantharellus cibarius ".into(),
        Some("  Chanterelle  ".into()),
        Some(12),
        Some("2026-09-12".into()),
        None,
        vec![PubkySocialAttachment::new(
            format!("pubky://{OWNER_ID}/pub/social/v1/files/0032SSN7Q4EVG"),
            Some("basket".into()),
            None,
        )],
    );
    let minted_found = create_version(&found, Root::Pub, &owner(), None).expect("mint found");
    let read_found = read_version(
        &serde_json::to_vec(&found).unwrap(),
        &minted_found.id,
        Root::Pub,
        &owner(),
    )
    .expect("read found");
    let parsed_found = read_found.as_found().unwrap();
    assert_eq!(parsed_found.scientific_name, "Cantharellus cibarius");
    assert_eq!(parsed_found.vernacular_name.as_deref(), Some("Chanterelle"));

    let line = encode_polyline5(&[(38.5, -120.2), (40.7, -120.95), (43.252, -126.453)]).unwrap();
    assert_eq!(line, "_p~iF~ps|U_ulLnnqC_mqNvxq`@");
    assert_eq!(decode_polyline5(&line).unwrap().len(), 3);
    let mut route_content = RouteContent::new(
        "  Old town walk ".into(),
        RouteActivity::Foot,
        vec![
            RouteWaypoint::new("geo:38.5,-120.2".into(), None),
            RouteWaypoint::new("geo:43.252,-126.453".into(), Some(" End ".into())),
        ],
        line,
    );
    route_content.distance_m = Some(4_200);
    route_content.recorded = Some(false);
    let route = MapsPost::new_route(route_content, vec![]);
    let minted_r = create_version(&route, Root::Priv, &owner(), Some("walk")).expect("mint route");
    assert!(minted_r.path.starts_with("/priv/maps/v1/posts/"));
    assert!(minted_r.path.ends_with("-walk.json"));
}

#[test]
fn preserves_unknown_members_and_rejects_shadowing_or_unknown_kinds() {
    let raw = serde_json::json!({
        "content": serde_json::json!({
            "accepted": true,
            "methods": ["lightning"],
            "future_content_field": {"nested": [1, 2]}
        }).to_string(),
        "kind": "payment",
        "parent": osm_way(),
        "embed": null,
        "attachments": [],
        "future_envelope_field": "kept"
    });
    let bytes = serde_json::to_vec(&raw).unwrap();
    let post = read_version(&bytes, POST_ID, Root::Pub, &owner()).expect("unknown fields kept");
    assert_eq!(
        post.extra.get("future_envelope_field"),
        Some(&serde_json::json!("kept"))
    );
    let parsed_payment = post.as_payment().unwrap();
    assert_eq!(
        parsed_payment.extra.get("future_content_field"),
        Some(&serde_json::json!({"nested": [1, 2]}))
    );
    let rewritten: MapsPost = serde_json::from_slice(&serde_json::to_vec(&post).unwrap()).unwrap();
    assert_eq!(rewritten, post);

    let unknown_kind_raw = serde_json::json!({
        "content": "{}",
        "kind": "checkin",
        "parent": osm_way(),
        "attachments": []
    });
    let parsed_unknown: MapsPost =
        serde_json::from_slice(&serde_json::to_vec(&unknown_kind_raw).unwrap()).unwrap();
    assert!(!parsed_unknown.kind.is_known());
    assert_eq!(parsed_unknown.kind, MapsPostKind::Unknown("checkin".into()));
    assert_eq!(parsed_unknown.kind.to_string(), "checkin");
    assert_eq!(
        read_version(
            &serde_json::to_vec(&unknown_kind_raw).unwrap(),
            POST_ID,
            Root::Pub,
            &owner(),
        )
        .unwrap_err(),
        "Validation Error: post kind is unknown"
    );

    // Shadowing a known envelope field via `extra` fails validation.
    let mut shadowed = MapsPost::new_payment(
        osm_way(),
        true,
        vec![PaymentMethod::Onchain],
        None,
        None,
        vec![],
    );
    shadowed
        .extra
        .insert("kind".into(), serde_json::Value::String("payment".into()));
    assert!(
        shadowed
            .validate(Some(POST_ID), &PUB_CTX)
            .unwrap_err()
            .contains("extra must not shadow the field kind")
    );
}

#[test]
fn checks_observed_at_and_expires_at_relative_to_post_id() {
    let day = 24 * 60 * 60 * 1_000_000i64;
    let id_micros = pubky_social_specs::validate_timestamp_id_format(POST_ID).unwrap();
    assert_eq!(id_micros, POST_MICROS);

    // observed_at at +2h passes, +2h + 1us fails.
    let ok_obs = MapsPost::new_payment(
        osm_way(),
        true,
        vec![PaymentMethod::Lightning],
        None,
        Some(id_micros + MAPS_LIMITS.observed_at_max_future_micros),
        vec![],
    );
    assert_eq!(check_post_times(&ok_obs, POST_ID), Ok(()));

    let late_obs = MapsPost::new_payment(
        osm_way(),
        true,
        vec![PaymentMethod::Lightning],
        None,
        Some(id_micros + MAPS_LIMITS.observed_at_max_future_micros + 1),
        vec![],
    );
    assert_eq!(
        read_version(
            &serde_json::to_vec(&late_obs).unwrap(),
            POST_ID,
            Root::Pub,
            &owner(),
        )
        .unwrap_err(),
        "Validation Error: observed_at must be at most 2 hours after the post's time"
    );

    // condition expires_at: <= id fails, id + 365d passes, id + 365d + 1us fails.
    let eq_cond = MapsPost::new_condition(
        osm_way(),
        "amenity=bench".into(),
        ConditionState::Ok,
        id_micros,
        None,
        None,
        vec![],
    );
    assert_eq!(
        read_version(
            &serde_json::to_vec(&eq_cond).unwrap(),
            POST_ID,
            Root::Pub,
            &owner(),
        )
        .unwrap_err(),
        "Validation Error: expires_at must be later than the post's time"
    );

    let max_cond = MapsPost::new_condition(
        osm_way(),
        "amenity=bench".into(),
        ConditionState::Ok,
        id_micros + 365 * day,
        None,
        None,
        vec![],
    );
    assert!(
        read_version(
            &serde_json::to_vec(&max_cond).unwrap(),
            POST_ID,
            Root::Pub,
            &owner(),
        )
        .is_ok()
    );

    let over_cond = MapsPost::new_condition(
        osm_way(),
        "amenity=bench".into(),
        ConditionState::Ok,
        id_micros + 365 * day + 1,
        None,
        None,
        vec![],
    );
    assert_eq!(
        read_version(
            &serde_json::to_vec(&over_cond).unwrap(),
            POST_ID,
            Root::Pub,
            &owner(),
        )
        .unwrap_err(),
        "Validation Error: condition expires_at must be at most 365 days after the post's time"
    );

    // hazard expires_at: id + 30d passes, id + 30d + 1us fails.
    let max_haz = MapsPost::new_hazard(
        "geo:47.37,8.54".into(),
        HazardType::Ice,
        None,
        id_micros + 30 * day,
        None,
        None,
        vec![],
    );
    assert!(
        read_version(
            &serde_json::to_vec(&max_haz).unwrap(),
            POST_ID,
            Root::Pub,
            &owner(),
        )
        .is_ok()
    );

    let over_haz = MapsPost::new_hazard(
        "geo:47.37,8.54".into(),
        HazardType::Ice,
        None,
        id_micros + 30 * day + 1,
        None,
        None,
        vec![],
    );
    assert_eq!(
        read_version(
            &serde_json::to_vec(&over_haz).unwrap(),
            POST_ID,
            Root::Pub,
            &owner(),
        )
        .unwrap_err(),
        "Validation Error: hazard expires_at must be at most 30 days after the post's time"
    );
}

#[test]
fn condition_lifetimes_and_limits_table_match_design() {
    assert_eq!(default_condition_lifetime_days("amenity=drinking_water"), 7);
    assert_eq!(default_condition_lifetime_days("amenity=toilets"), 3);
    assert_eq!(default_condition_lifetime_days("highway=path"), 14);
    assert_eq!(default_condition_lifetime_days("amenity=bench"), 30);
    assert_eq!(default_condition_lifetime_days("amenity=shelter"), 14);
    assert_eq!(default_condition_lifetime_days("tourism=viewpoint"), 7);
    assert_eq!(MAPS_LIMITS.note_max_length, 280);
    assert_eq!(MAPS_LIMITS.facts_tags_max_count, 30);
    assert_eq!(MAPS_LIMITS.route_content_max_length, 200_000);
    assert_eq!(MAPS_LIMITS.route_waypoints_max_count, 100);
}

#[test]
fn private_route_refuses_other_users_private_waypoint_and_public_refuses_private() {
    let other_priv = format!("pubky://{OTHER_ID}/priv/maps/v1/posts/{POST_ID}");
    let content = RouteContent::new(
        "Secret track".into(),
        RouteActivity::Hiking,
        vec![
            RouteWaypoint::new("geo:47.37,8.54".into(), None),
            RouteWaypoint::new(other_priv, None),
        ],
        "_p~iF~ps|U_ulLnnqC".into(),
    );
    let post = MapsPost::new_route(content, vec![]);
    let bytes = serde_json::to_vec(&post).unwrap();
    let err = read_version(&bytes, POST_ID, Root::Priv, &owner()).unwrap_err();
    assert!(err.contains("private object of another user"), "{err}");

    let own_priv = format!("pubky://{OWNER_ID}/priv/maps/v1/posts/{POST_ID}");
    let own_content = RouteContent::new(
        "My track".into(),
        RouteActivity::Hiking,
        vec![
            RouteWaypoint::new("geo:47.37,8.54".into(), None),
            RouteWaypoint::new(own_priv, None),
        ],
        "_p~iF~ps|U_ulLnnqC".into(),
    );
    let own_post = MapsPost::new_route(own_content, vec![]);
    let own_bytes = serde_json::to_vec(&own_post).unwrap();
    assert!(read_version(&own_bytes, POST_ID, Root::Priv, &owner()).is_ok());
    let pub_err = read_version(&own_bytes, POST_ID, Root::Pub, &owner()).unwrap_err();
    assert!(pub_err.contains("private object"), "{pub_err}");

    // Plain validate (no owner) accepts private ctx, while public ctx refuses private waypoint.
    let priv_ctx = ValidationCtx { root: Root::Priv };
    assert!(own_post.validate(Some(POST_ID), &priv_ctx).is_ok());
    assert!(own_post.validate(Some(POST_ID), &PUB_CTX).is_err());
}
