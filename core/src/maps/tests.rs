use std::collections::HashMap;
use std::sync::{Arc, Mutex};

use super::*;
use crate::core::{ListEntry, ListPage};

const AUTHOR: &str = "8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo";
/// An area (a way): the only kind of OpenStreetMap element a find may name as its place.
const PLACE: &str = "https://www.openstreetmap.org/way/123";

fn version_uri(built: &BuiltObject) -> String {
    format!("pubky://{AUTHOR}{}", built.path)
}

fn read_back(built: &BuiltObject) -> TypedPost {
    read_typed_post(version_uri(built), built.json.clone().into_bytes()).unwrap()
}

#[test]
fn every_kind_builds_under_its_folder_and_reads_back() {
    let mut facts_tags = HashMap::new();
    facts_tags.insert("wheelchair".into(), "yes".into());
    facts_tags.insert("toilets:wheelchair".into(), "no".into());
    let drafts = vec![
        TypedPostDraft::Payment {
            accepted: true,
            methods: vec![PaymentMethod::Lightning, PaymentMethod::Onchain],
            note: Some("  Fast ".into()),
        },
        TypedPostDraft::Condition {
            about: "amenity=drinking_water".into(),
            state: ConditionState::Dry,
            note: Some("  Tap is off ".into()),
            expires_at_ms: None,
        },
        TypedPostDraft::Hazard {
            hazard_type: HazardType::Obstacle,
            heading: Some(120),
            note: Some("  Fallen branch ".into()),
            expires_at_ms: None,
        },
        TypedPostDraft::Found {
            scientific_name: "Cantharellus cibarius".into(),
            vernacular_name: Some("Chanterelle".into()),
            individual_count: Some(12),
            event_date: Some("2026-09-12".into()),
            embed: Some("https://www.wikidata.org/wiki/Q188749".into()),
            note: Some("  Under spruce ".into()),
            spot: FoundSpot::Place,
        },
        TypedPostDraft::Facts {
            tags: facts_tags,
            note: None,
        },
        TypedPostDraft::Rating {
            rating: 7,
            text: Some("Good coffee".into()),
        },
    ];
    for draft in drafts {
        let is_rating = matches!(draft, TypedPostDraft::Rating { .. });
        let built = build_typed_post(AUTHOR.into(), PLACE.into(), draft.clone()).unwrap();
        let expected_dir = if is_rating {
            SOCIAL_POSTS_DIR
        } else {
            TYPED_POSTS_DIR
        };
        assert!(built.path.starts_with(expected_dir), "{}", built.path);
        assert_eq!(
            built.uri,
            format!("pubky://{AUTHOR}{expected_dir}{}", built.id)
        );
        let post = read_back(&built);
        assert_eq!(post.uri, built.uri);
        assert_eq!(post.path, built.path);
        assert_eq!(post.author, AUTHOR);
        assert_eq!(post.parent, PLACE);
        assert_eq!(
            post.place,
            TypedPlace::Osm {
                element: OsmElement::Way,
                id: 123
            }
        );
        match (draft, post.content) {
            (
                TypedPostDraft::Payment {
                    accepted, methods, ..
                },
                TypedPostContent::Payment {
                    accepted: a,
                    methods: m,
                    note,
                    at_ms,
                },
            ) => {
                assert_eq!(accepted, a);
                assert_eq!(methods, m);
                assert_eq!(note.as_deref(), Some("Fast"));
                assert_eq!(at_ms, post.created_at_ms);
            }
            (
                TypedPostDraft::Condition { about, .. },
                TypedPostContent::Condition {
                    about: read_about,
                    note,
                    expires_at_ms,
                    ..
                },
            ) => {
                assert_eq!(read_about, about);
                assert_eq!(note.as_deref(), Some("Tap is off"));
                let lifetime = expires_at_ms - post.created_at_ms;
                let week = condition_default_lifetime_ms(about);
                assert!((lifetime - week).abs() < 60_000, "{lifetime}");
            }
            (
                TypedPostDraft::Hazard {
                    hazard_type,
                    heading,
                    ..
                },
                TypedPostContent::Hazard {
                    hazard_type: read_type,
                    heading: read_heading,
                    note,
                    expires_at_ms,
                },
            ) => {
                assert_eq!(read_type, hazard_type);
                assert_eq!(read_heading, heading);
                assert_eq!(note.as_deref(), Some("Fallen branch"));
                let lifetime = expires_at_ms - post.created_at_ms;
                let expected = hazard_default_lifetime_ms(hazard_type);
                assert!((lifetime - expected).abs() < 60_000, "{lifetime}");
            }
            (
                TypedPostDraft::Found { .. },
                TypedPostContent::Found {
                    scientific_name,
                    vernacular_name,
                    individual_count,
                    event_date,
                    embed,
                    note,
                },
            ) => {
                assert_eq!(scientific_name, "Cantharellus cibarius");
                assert_eq!(vernacular_name.as_deref(), Some("Chanterelle"));
                assert_eq!(individual_count, Some(12));
                assert_eq!(event_date.as_deref(), Some("2026-09-12"));
                assert_eq!(
                    embed.as_deref(),
                    Some("https://www.wikidata.org/wiki/Q188749")
                );
                assert_eq!(
                    post.embed.as_deref(),
                    Some("https://www.wikidata.org/wiki/Q188749")
                );
                assert_eq!(note.as_deref(), Some("Under spruce"));
            }
            (TypedPostDraft::Facts { .. }, TypedPostContent::Facts { tags, note }) => {
                assert_eq!(tags.get("wheelchair").map(String::as_str), Some("yes"));
                assert_eq!(
                    tags.get("toilets:wheelchair").map(String::as_str),
                    Some("no")
                );
                assert_eq!(note, None);
            }
            (TypedPostDraft::Rating { .. }, TypedPostContent::Rating { rating, text }) => {
                assert_eq!(rating, 7);
                assert_eq!(text.as_deref(), Some("Good coffee"));
            }
            (draft, content) => panic!("{draft:?} read back as {content:?}"),
        }
    }
}

#[test]
fn the_wire_kind_is_the_spec_name() {
    let built = build_typed_post(
        AUTHOR.into(),
        PLACE.into(),
        TypedPostDraft::Payment {
            accepted: false,
            methods: vec![PaymentMethod::LightningContactless],
            note: None,
        },
    )
    .unwrap();
    let json: serde_json::Value = serde_json::from_str(&built.json).unwrap();
    assert_eq!(json["kind"], "payment");
    assert_eq!(json["parent"], PLACE);
    assert_eq!(
        json["content"],
        r#"{"accepted":false,"methods":["lightning_contactless"]}"#
    );

    let rating = build_typed_post(
        AUTHOR.into(),
        PLACE.into(),
        TypedPostDraft::Rating {
            rating: 9,
            text: None,
        },
    )
    .unwrap();
    let rating_json: serde_json::Value = serde_json::from_str(&rating.json).unwrap();
    assert_eq!(rating_json["kind"], "rating");
    assert_eq!(rating_json["parent"], PLACE);
    assert_eq!(rating_json["content"], r#"{"rating":9}"#);
}

#[test]
fn the_place_is_normalised_as_for_tags_and_posts() {
    let built = build_typed_post(
        AUTHOR.into(),
        "http://osm.org/way/5/".into(),
        TypedPostDraft::Rating {
            rating: 10,
            text: None,
        },
    )
    .unwrap();
    assert_eq!(
        read_back(&built).parent,
        "https://www.openstreetmap.org/way/5"
    );
}

#[test]
fn a_found_spot_has_no_uncertainty_parameter_and_normalises_wikidata_embed() {
    let found = |spot, embed| TypedPostDraft::Found {
        scientific_name: "Morchella esculenta".into(),
        vernacular_name: None,
        individual_count: None,
        event_date: None,
        embed,
        note: None,
        spot,
    };
    let coarse = build_typed_post(
        AUTHOR.into(),
        "geo:47.376887,8.541694".into(),
        found(
            FoundSpot::Coarse {
                lat: 47.376887,
                lon: 8.541694,
            },
            Some("http://wikidata.org/wiki/q1129282/".into()),
        ),
    )
    .unwrap();
    let post = read_back(&coarse);
    assert_eq!(post.parent, "geo:47.38,8.54");
    assert_eq!(
        post.place,
        TypedPlace::Geo {
            lat: 47.38,
            lon: 8.54,
        }
    );
    assert_eq!(
        post.embed.as_deref(),
        Some("https://www.wikidata.org/wiki/Q1129282")
    );
    let exact = build_typed_post(
        AUTHOR.into(),
        "geo:47.376887,8.541694".into(),
        found(
            FoundSpot::Exact {
                lat: 47.376887,
                lon: 8.541694,
            },
            None,
        ),
    )
    .unwrap();
    assert_eq!(read_back(&exact).parent, "geo:47.37689,8.54169");
    assert_eq!(
        found_spot_uri(PLACE.into(), FoundSpot::Place).unwrap(),
        PLACE
    );
    for link in [
        "https://www.openstreetmap.org/node/123",
        "http://osm.org/node/123",
        "geo:47.376887,8.541694",
        "https://www.google.com/maps/@47.376912,8.541694,17z",
        "https://maps.apple.com/?ll=47.376912,8.541694",
    ] {
        assert!(
            found_spot_uri(link.into(), FoundSpot::Place).is_err(),
            "{link}"
        );
        assert!(
            build_typed_post(AUTHOR.into(), link.into(), found(FoundSpot::Place, None)).is_err(),
            "{link}"
        );
    }
    assert!(
        found_spot_uri(
            PLACE.into(),
            FoundSpot::Coarse {
                lat: 91.0,
                lon: 0.0
            }
        )
        .is_err()
    );
}

#[test]
fn the_specs_rules_refuse_bad_drafts() {
    let refused = |draft| build_typed_post(AUTHOR.into(), PLACE.into(), draft).is_err();
    assert!(refused(TypedPostDraft::Rating {
        rating: 0,
        text: None
    }));
    assert!(refused(TypedPostDraft::Rating {
        rating: 11,
        text: None
    }));
    assert!(refused(TypedPostDraft::Payment {
        accepted: true,
        methods: vec![],
        note: None,
    }));
    assert!(refused(TypedPostDraft::Payment {
        accepted: true,
        methods: vec![PaymentMethod::Lightning, PaymentMethod::Lightning],
        note: None,
    }));
    assert!(refused(TypedPostDraft::Facts {
        tags: HashMap::new(),
        note: None,
    }));
    assert!(refused(TypedPostDraft::Found {
        scientific_name: " ".into(),
        vernacular_name: None,
        individual_count: None,
        event_date: None,
        embed: None,
        note: None,
        spot: FoundSpot::Place,
    }));
    assert!(refused(TypedPostDraft::Found {
        scientific_name: "Bufo bufo".into(),
        vernacular_name: None,
        individual_count: Some(0),
        event_date: None,
        embed: None,
        note: None,
        spot: FoundSpot::Place,
    }));
    assert!(refused(TypedPostDraft::Found {
        scientific_name: "Bufo bufo".into(),
        vernacular_name: None,
        individual_count: None,
        event_date: Some("2026-13-40".into()),
        embed: None,
        note: None,
        spot: FoundSpot::Place,
    }));
    assert!(refused(TypedPostDraft::Condition {
        about: "not a tag".into(),
        state: ConditionState::Broken,
        note: None,
        expires_at_ms: None,
    }));
    assert!(refused(TypedPostDraft::Condition {
        about: "amenity=bench".into(),
        state: ConditionState::Broken,
        note: Some("x".repeat(281)),
        expires_at_ms: None,
    }));
    assert!(refused(TypedPostDraft::Hazard {
        hazard_type: HazardType::Other,
        heading: None,
        note: Some("   ".into()),
        expires_at_ms: None,
    }));
    assert!(refused(TypedPostDraft::Hazard {
        hazard_type: HazardType::Ice,
        heading: Some(360),
        note: None,
        expires_at_ms: None,
    }));
    assert!(refused(TypedPostDraft::Hazard {
        hazard_type: HazardType::Police,
        heading: None,
        note: Some("x".repeat(281)),
        expires_at_ms: None,
    }));
    assert!(
        build_typed_post(
            "not a key".into(),
            PLACE.into(),
            TypedPostDraft::Payment {
                accepted: true,
                methods: vec![PaymentMethod::Onchain],
                note: None,
            }
        )
        .is_err()
    );
}

#[test]
fn coarse_points_round_without_uncertainty_parameter() {
    assert_eq!(
        found_spot_uri(
            PLACE.into(),
            FoundSpot::Coarse {
                lat: 47.005,
                lon: -8.545
            }
        )
        .unwrap(),
        "geo:47.01,-8.54"
    );
}

#[test]
fn condition_lifetimes_follow_the_about_tag() {
    let day = 24 * 3_600_000;
    assert_eq!(
        condition_default_lifetime_ms("amenity=drinking_water".into()),
        7 * day
    );
    assert_eq!(
        condition_default_lifetime_ms("amenity=toilets".into()),
        3 * day
    );
    assert_eq!(
        condition_default_lifetime_ms("highway=path".into()),
        14 * day
    );
    assert_eq!(
        condition_default_lifetime_ms("amenity=bench".into()),
        30 * day
    );
    assert_eq!(
        condition_default_lifetime_ms("amenity=shelter".into()),
        14 * day
    );
    assert_eq!(
        condition_default_lifetime_ms("amenity=waste_basket".into()),
        7 * day
    );
}

#[test]
fn reading_refuses_old_format_and_invalid_posts() {
    let built = build_typed_post(
        AUTHOR.into(),
        PLACE.into(),
        TypedPostDraft::Payment {
            accepted: true,
            methods: vec![PaymentMethod::Lightning],
            note: None,
        },
    )
    .unwrap();
    assert!(read_typed_post(built.path.clone(), built.json.clone().into_bytes()).is_err());

    // A maps post placed in the social folder is rejected.
    let social_path = format!(
        "pubky://{AUTHOR}/pub/social/v1/posts/{0}/{0}.json",
        built.id
    );
    assert!(read_typed_post(social_path, built.json.clone().into_bytes()).is_err());

    // Old-format maps posts (`paid`, `access`, `review`, old `condition`, old `found`, `;u=1000`).
    let old_paid =
        format!(r#"{{"kind":"paid","parent":"{PLACE}","content":"{{\"method\":\"lightning\"}}"}}"#);
    assert!(read_typed_post(version_uri(&built), old_paid.into_bytes()).is_err());

    let old_review =
        format!(r#"{{"kind":"review","parent":"{PLACE}","content":"{{\"rating\":4}}"}}"#);
    assert!(read_typed_post(version_uri(&built), old_review.into_bytes()).is_err());

    let old_access = format!(
        r#"{{"kind":"access","parent":"{PLACE}","content":"{{\"entrance\":\"step_free\"}}"}}"#
    );
    assert!(read_typed_post(version_uri(&built), old_access.into_bytes()).is_err());

    let old_found_u =
        r#"{"kind":"found","parent":"geo:47.38,8.54;u=1000","content":"{\"scientificName\":\"Cantharellus cibarius\"}"}"#
            .to_string();
    assert!(read_typed_post(version_uri(&built), old_found_u.into_bytes()).is_err());

    let plain_social_note = serde_json::to_string(&PubkySocialPost::new(
        "Hello".into(),
        PubkySocialPostKind::Note,
        Some(PLACE.into()),
        None,
        vec![],
    ))
    .unwrap();
    assert!(
        read_typed_post(
            format!(
                "pubky://{AUTHOR}/pub/social/v1/posts/{0}/{0}.json",
                built.id
            ),
            plain_social_note.into_bytes(),
        )
        .is_err()
    );
}

#[test]
fn grants_need_write_on_the_folder_or_above() {
    let yes = |caps: &[&str]| grants_typed_posts(caps.iter().map(ToString::to_string).collect());
    assert!(yes(&["/pub/maps/v1/posts/:rw"]));
    assert!(yes(&["/pub/maps/:rw"]));
    assert!(yes(&["/:rw"]));
    assert!(yes(&["/pub/social/v1/tags/:rw", "/pub/maps/v1/posts/:w"]));
    assert!(!yes(&["/pub/maps/v1/posts/:r"]));
    assert!(!yes(&["/pub/social/v1/posts/:rw"]));
    assert!(!yes(&["/pub/maps/v1/posts/x/:rw"]));
    assert!(!yes(&["/pub/ma:rw"]));
    assert!(!yes(&[]));
}

#[test]
fn own_post_targets_cover_maps_and_social_folders() {
    let id = "0034GTJ9NFM00";
    assert_eq!(
        own_post_target(AUTHOR, &format!("pubky://{AUTHOR}/pub/maps/v1/posts/{id}")).unwrap(),
        (PostFolder::Maps, id.to_string())
    );
    assert_eq!(
        own_post_target(AUTHOR, &format!("/pub/maps/v1/posts/{id}/{id}.json")).unwrap(),
        (PostFolder::Maps, id.to_string())
    );
    assert_eq!(
        own_post_target(
            AUTHOR,
            &format!("pubky://{AUTHOR}/pub/social/v1/posts/{id}")
        )
        .unwrap(),
        (PostFolder::Social, id.to_string())
    );
    let other = "o1gg96ewuojmopcjbz8895478wdtxtzzuxnfjjz8o8e77csa1ngo";
    assert!(own_post_target(AUTHOR, &format!("pubky://{other}/pub/maps/v1/posts/{id}")).is_err());
    assert!(own_post_target(AUTHOR, "/pub/maps/v1/posts/../x").is_err());
}

/// A folder in memory: listing pages of entries, as a homeserver gives them.
#[derive(Clone, Default)]
struct FakeFolder {
    files: Arc<Mutex<HashMap<String, Vec<u8>>>>,
    reads: Arc<Mutex<Vec<String>>>,
}

impl FakeFolder {
    fn put(&self, built: &BuiltObject) {
        self.files
            .lock()
            .unwrap()
            .insert(built.path.clone(), built.json.clone().into_bytes());
    }

    fn put_raw(&self, path: String, body: impl AsRef<[u8]>) {
        self.files
            .lock()
            .unwrap()
            .insert(path, body.as_ref().to_vec());
    }

    fn take_reads(&self) -> Vec<String> {
        std::mem::take(&mut *self.reads.lock().unwrap())
    }
}

impl TypedPostFolder for FakeFolder {
    fn list(
        &self,
        dir: &str,
        options: &ListOptions,
    ) -> impl Future<Output = Result<ListPage, CoreError>> + Send {
        let files = self.files.lock().unwrap().clone();
        let dir = dir.to_string();
        let options = options.clone();
        async move {
            let mut entries: Vec<String> = files
                .keys()
                .filter_map(|path| {
                    let rest = path.strip_prefix(&dir)?;
                    if options.shallow {
                        Some(match rest.split_once('/') {
                            Some((folder, _)) => format!("{dir}{folder}/"),
                            None => path.clone(),
                        })
                    } else {
                        Some(path.clone())
                    }
                })
                .collect();
            entries.sort();
            entries.dedup();
            if options.reverse {
                entries.reverse();
            }
            if entries.is_empty() {
                return Err(CoreError::NotFound {
                    reason: "no folder".into(),
                });
            }
            let start = options
                .cursor
                .as_ref()
                .and_then(|c| entries.iter().position(|e| e == c).map(|i| i + 1))
                .unwrap_or(0);
            let page: Vec<String> = entries.into_iter().skip(start).take(3).collect();
            Ok(ListPage {
                next_cursor: page.last().cloned(),
                entries: page
                    .into_iter()
                    .map(|path| ListEntry {
                        uri: format!("pubky://{AUTHOR}{path}"),
                        path,
                    })
                    .collect(),
            })
        }
    }

    fn read(&self, path: &str) -> impl Future<Output = Result<Option<Vec<u8>>, CoreError>> + Send {
        self.reads.lock().unwrap().push(path.to_string());
        let found = self.files.lock().unwrap().get(path).cloned();
        async move {
            match found {
                Some(bytes) if bytes.len() > MAX_TYPED_POST_BYTES => {
                    Err(CoreError::validation("oversized typed post"))
                }
                other => Ok(other),
            }
        }
    }
}

#[tokio::test]
async fn a_scan_reads_maps_and_social_ratings_newest_first_and_skips_old_formats() {
    let folder = FakeFolder::default();
    for rating in 1..=5 {
        let post = build_typed_post(
            AUTHOR.into(),
            PLACE.into(),
            TypedPostDraft::Rating {
                rating: rating * 2,
                text: None,
            },
        )
        .unwrap();
        folder.put(&post);
    }
    let payment = build_typed_post(
        AUTHOR.into(),
        PLACE.into(),
        TypedPostDraft::Payment {
            accepted: true,
            methods: vec![PaymentMethod::Lightning],
            note: None,
        },
    )
    .unwrap();
    folder.put(&payment);

    // Regular social note in /pub/social/v1/posts/: skipped, NOT counted as unreadable.
    let note = PubkySocialPost::new(
        "Hello".into(),
        PubkySocialPostKind::Note,
        Some(PLACE.into()),
        None,
        vec![],
    );
    let note_mint = note
        .create_version(Root::Pub, &PubkyId::try_from(AUTHOR).unwrap(), None)
        .unwrap();
    folder.put_raw(note_mint.path, serde_json::to_string(&note).unwrap());

    // Old-format maps post and oversized maps post: skipped and counted in unreadable.
    let broken = build_typed_post(
        AUTHOR.into(),
        PLACE.into(),
        TypedPostDraft::Payment {
            accepted: true,
            methods: vec![PaymentMethod::Onchain],
            note: None,
        },
    )
    .unwrap();
    folder.put_raw(broken.path.clone(), "{\"kind\":\"paid\"}");
    let oversized = build_typed_post(
        AUTHOR.into(),
        PLACE.into(),
        TypedPostDraft::Payment {
            accepted: false,
            methods: vec![PaymentMethod::Onchain],
            note: None,
        },
    )
    .unwrap();
    folder.put_raw(oversized.path.clone(), "x".repeat(MAX_TYPED_POST_BYTES + 1));

    let scan = scan_typed_posts(folder.clone(), AUTHOR, 100).await.unwrap();
    assert_eq!(scan.unreadable, 2);
    assert_eq!(scan.posts.len(), 6);
    assert!(matches!(
        scan.posts[0].content,
        TypedPostContent::Payment { accepted: true, .. }
    ));
    let ratings: Vec<u8> = scan
        .posts
        .iter()
        .filter_map(|post| match post.content {
            TypedPostContent::Rating { rating, .. } => Some(rating),
            _ => None,
        })
        .collect();
    assert_eq!(ratings, vec![10, 8, 6, 4, 2]);
}

#[tokio::test]
async fn two_posts_of_one_millisecond_are_listed_newest_first() {
    // A payment, then a rating in the same millisecond: they lie in different folders.
    let (payment, rating) = (0..100_000)
        .map(|_| {
            let draft = |draft| build_typed_post(AUTHOR.into(), PLACE.into(), draft).unwrap();
            (
                draft(TypedPostDraft::Payment {
                    accepted: true,
                    methods: vec![PaymentMethod::Lightning],
                    note: None,
                }),
                draft(TypedPostDraft::Rating {
                    rating: 10,
                    text: None,
                }),
            )
        })
        .find(|(payment, rating)| {
            let micros = |id: &str| validate_timestamp_id_format(id).unwrap();
            let (paid, rated) = (micros(&payment.id), micros(&rating.id));
            paid < rated && paid / 1000 == rated / 1000
        })
        .unwrap();
    let folder = FakeFolder::default();
    folder.put(&payment);
    folder.put(&rating);

    let scan = scan_typed_posts(folder, AUTHOR, 10).await.unwrap();
    let uris: Vec<&str> = scan.posts.iter().map(|post| post.uri.as_str()).collect();
    assert_eq!(uris, vec![rating.uri.as_str(), payment.uri.as_str()]);
}

#[tokio::test]
async fn an_empty_folder_is_no_error() {
    let scan = scan_typed_posts(FakeFolder::default(), AUTHOR, 10)
        .await
        .unwrap();
    assert!(scan.posts.is_empty());
    assert_eq!(scan.unreadable, 0);
}

#[test]
fn follow_files_name_their_pubky_in_both_folders() {
    let key = "o1gg96ewuojmopcjbz8895478wdtxtzzuxnfjjz8o8e77csa1ngo";
    assert_eq!(
        followed_of(&format!("/pub/social/v1/follows/{key}.json")).as_deref(),
        Some(key)
    );
    assert_eq!(
        followed_of(&format!("/pub/pubky.app/follows/{key}")).as_deref(),
        Some(key)
    );
    assert_eq!(followed_of("/pub/social/v1/follows/not-a-key.json"), None);
}

#[test]
fn a_version_address_names_its_folder_author_and_post() {
    let id = "0034GTJ9NFM00";
    let edit = "0034GTJ9NFM10";
    assert_eq!(
        typed_version_post(&format!(
            "pubky://{AUTHOR}/pub/maps/v1/posts/{id}/{edit}.json"
        )),
        Some((PostFolder::Maps, AUTHOR.to_string(), id.to_string()))
    );
    assert_eq!(
        typed_version_post(&format!(
            "pubky://{AUTHOR}/pub/social/v1/posts/{id}/{id}.json"
        )),
        Some((PostFolder::Social, AUTHOR.to_string(), id.to_string()))
    );
}

#[tokio::test]
async fn the_newest_version_is_read_whichever_one_is_named() {
    let folder = FakeFolder::default();
    let first = build_typed_post(
        AUTHOR.into(),
        PLACE.into(),
        TypedPostDraft::Condition {
            about: "amenity=drinking_water".into(),
            state: ConditionState::Dry,
            note: None,
            expires_at_ms: None,
        },
    )
    .unwrap();
    folder.put(&first);
    let owner = PubkyId::try_from(AUTHOR).unwrap();
    let expires_at = mint_timestamp_micros() + 7 * 86_400_000_000;
    let corrected = MapsPost::new_condition(
        PLACE.into(),
        "amenity=drinking_water".into(),
        SpecConditionState::Ok,
        expires_at,
        None,
        None,
        Vec::new(),
    );
    let edit = pubky_maps_specs::edit_version(
        &corrected,
        &first.id,
        first.edit_id.as_deref().unwrap(),
        Root::Pub,
        &owner,
        None,
    )
    .unwrap();
    folder.put_raw(
        edit.path.clone(),
        serde_json::to_string(&corrected).unwrap(),
    );

    let read = newest_version(&folder, PostFolder::Maps, AUTHOR, &first.id)
        .await
        .unwrap()
        .unwrap();
    assert_eq!(read.uri, first.uri);
    assert_eq!(read.edit_id, edit.edit_id);
    assert!(matches!(
        read.content,
        TypedPostContent::Condition {
            state: ConditionState::Ok,
            ..
        }
    ));
}

#[test]
fn only_exact_typed_post_version_addresses_are_read() {
    let id = "0034GTJ9NFM00";
    let ok = |uri: &str| parse_version_uri(uri).is_some();
    assert!(ok(&format!(
        "pubky://{AUTHOR}/pub/maps/v1/posts/{id}/{id}.json"
    )));
    assert!(ok(&format!(
        "pubky://{AUTHOR}/pub/maps/v1/posts/{id}/{id}-coffee.json"
    )));
    assert!(ok(&format!(
        "pubky://{AUTHOR}/pub/social/v1/posts/{id}/{id}.json"
    )));
    for bad in [
        format!("pubky://{AUTHOR}/pub/x//pub/maps/v1/posts/{id}/{id}.json"),
        format!("pubky://{AUTHOR}/pub/maps/v1/posts/{id}/{id}.json/../../x.json"),
        format!("pubky://{AUTHOR}/pub/maps/v1/posts/{id}/x/{id}.json"),
        format!("pubky://{AUTHOR}/pub/maps/v1/posts/{id}/{id}.txt"),
        format!("pubky://{AUTHOR}/pub/maps/v1/posts/{id}/{id}.json?x=1"),
        format!("pubky://{AUTHOR}/pub/social/v1/tags/{id}.json"),
        format!("pubky://not-a-key/pub/maps/v1/posts/{id}/{id}.json"),
        format!("https://{AUTHOR}/pub/maps/v1/posts/{id}/{id}.json"),
        format!("pubky://{AUTHOR}/pub/maps/v1/posts/{id}/nope.json"),
    ] {
        assert!(!ok(&bad), "{bad}");
    }
}

#[test]
fn rating_post_of_reads_only_valid_place_ratings_and_normalizes_place() {
    let payment = build_typed_post(
        AUTHOR.into(),
        PLACE.into(),
        TypedPostDraft::Payment {
            accepted: true,
            methods: vec![PaymentMethod::Lightning],
            note: None,
        },
    )
    .unwrap();
    assert!(
        rating_post_of(
            AUTHOR,
            &payment.id,
            payment.edit_id.as_deref().unwrap(),
            &payment.json
        )
        .is_none()
    );

    let rating = build_typed_post(
        AUTHOR.into(),
        "https://osm.org/node/42".into(),
        TypedPostDraft::Rating {
            rating: 8,
            text: Some("Great espresso".into()),
        },
    )
    .unwrap();
    let parsed = rating_post_of(
        AUTHOR,
        &rating.id,
        rating.edit_id.as_deref().unwrap(),
        &rating.json,
    )
    .unwrap();
    assert_eq!(parsed.uri, rating.uri);
    assert_eq!(parsed.place, "https://www.openstreetmap.org/node/42");
    assert_eq!(parsed.rating, 8);
    assert_eq!(parsed.text.as_deref(), Some("Great espresso"));

    let note = PubkySocialPost::new(
        "Hello".into(),
        PubkySocialPostKind::Note,
        Some(PLACE.into()),
        None,
        vec![],
    );
    let note_mint = note
        .create_version(Root::Pub, &PubkyId::try_from(AUTHOR).unwrap(), None)
        .unwrap();
    assert!(
        rating_post_of(
            AUTHOR,
            &note_mint.id,
            &note_mint.edit_id,
            &serde_json::to_string(&note).unwrap()
        )
        .is_none()
    );
}

#[tokio::test]
async fn delete_dir_entries_stops_when_a_page_repeats() {
    let calls = Arc::new(Mutex::new(0usize));
    let deleted = Arc::new(Mutex::new(Vec::<String>::new()));
    let result = delete_dir_entries(
        || {
            let calls = Arc::clone(&calls);
            async move {
                let mut guard = calls.lock().unwrap();
                *guard += 1;
                assert!(
                    *guard <= 2,
                    "delete loop repeated an unchanged page too many times"
                );
                Ok(ListPage {
                    entries: vec![ListEntry {
                        uri: format!("pubky://{AUTHOR}/pub/maps/v1/posts/0034/0034.json"),
                        path: "/pub/maps/v1/posts/0034/0034.json".into(),
                    }],
                    next_cursor: None,
                })
            }
        },
        |path| {
            let deleted = Arc::clone(&deleted);
            async move {
                deleted.lock().unwrap().push(path);
                Ok(())
            }
        },
        "0034",
    )
    .await;
    assert!(matches!(result, Err(CoreError::Internal { .. })));
    assert_eq!(*calls.lock().unwrap(), 2);
    assert_eq!(
        *deleted.lock().unwrap(),
        vec!["/pub/maps/v1/posts/0034/0034.json"]
    );
}

fn sample_route_draft() -> PrivateRouteDraft {
    PrivateRouteDraft {
        name: "  Old town walk  ".into(),
        activity: RouteActivity::Foot,
        waypoints: vec![
            RouteWaypointDraft {
                uri: "http://osm.org/node/1".into(),
                name: Some("  Start  ".into()),
            },
            RouteWaypointDraft {
                uri: "geo:47.3702,8.5484".into(),
                name: Some("End".into()),
            },
        ],
        line: "_p~iF~ps|U_ulLnnqC_mqNvxq`@".into(),
        distance_m: Some(1200),
        ascent_m: Some(45),
        descent_m: Some(20),
        duration_s: Some(900),
        recorded: Some(false),
        note: None,
    }
}

#[test]
fn private_route_builds_under_priv_maps_and_reads_back() {
    let built = build_private_route(AUTHOR.into(), sample_route_draft()).unwrap();
    assert!(built.path.starts_with(PRIVATE_ROUTES_DIR), "{}", built.path);
    assert_eq!(
        built.uri,
        format!("pubky://{AUTHOR}{PRIVATE_ROUTES_DIR}{}", built.id)
    );
    let version_uri = format!("pubky://{AUTHOR}{}", built.path);
    let route = read_private_route(version_uri, built.json.clone().into_bytes()).unwrap();
    assert_eq!(route.uri, built.uri);
    assert_eq!(route.path, built.path);
    assert_eq!(route.author, AUTHOR);
    assert_eq!(route.name, "Old town walk");
    assert_eq!(route.activity, RouteActivity::Foot);
    assert_eq!(route.waypoints.len(), 2);
    assert_eq!(
        route.waypoints[0].uri,
        "https://www.openstreetmap.org/node/1"
    );
    assert_eq!(route.waypoints[0].name.as_deref(), Some("Start"));
    assert_eq!(route.distance_m, Some(1200));
    assert_eq!(route.ascent_m, Some(45));
    assert_eq!(route.descent_m, Some(20));
    assert_eq!(route.duration_s, Some(900));
    assert_eq!(route.recorded, Some(false));

    // Reading the same blob at a /pub/ address is refused.
    let pub_version = format!(
        "pubky://{AUTHOR}{TYPED_POSTS_DIR}{}/{}.json",
        built.id,
        built.edit_id.as_deref().unwrap()
    );
    assert!(read_private_route(pub_version, built.json.into_bytes()).is_err());
}

#[test]
fn private_route_refuses_invalid_activity_and_missing_waypoints() {
    let mut bad = sample_route_draft();
    bad.waypoints.pop();
    assert!(build_private_route(AUTHOR.into(), bad).is_err());

    let built = build_private_route(AUTHOR.into(), sample_route_draft()).unwrap();
    let version_uri = format!("pubky://{AUTHOR}{}", built.path);
    let unknown_activity = built.json.replace("foot", "paragliding");
    assert!(read_private_route(version_uri, unknown_activity.into_bytes()).is_err());
}

#[test]
fn grants_and_targets_for_private_routes_are_scoped_to_priv_maps() {
    let yes = |caps: &[&str]| grants_private_routes(caps.iter().map(ToString::to_string).collect());
    assert!(yes(&["/priv/maps/v1/posts/:rw"]));
    assert!(yes(&["/priv/maps/v1/posts/:w"]));
    assert!(yes(&["/priv/maps/:rw"]));
    assert!(!yes(&["/priv/maps/v1/posts/:r"]));
    assert!(!yes(&["/pub/maps/v1/posts/:rw"]));
    assert!(!yes(&["/priv/social/v1/posts/:rw"]));

    let id = "0032SSN7Q4EVG";
    assert_eq!(
        own_private_route_target(AUTHOR, &format!("pubky://{AUTHOR}{PRIVATE_ROUTES_DIR}{id}"))
            .unwrap(),
        id
    );
    assert_eq!(
        own_private_route_target(AUTHOR, &format!("{PRIVATE_ROUTES_DIR}{id}/{id}.json")).unwrap(),
        id
    );
    assert!(
        own_private_route_target(AUTHOR, &format!("pubky://{AUTHOR}{TYPED_POSTS_DIR}{id}"))
            .is_err()
    );
    assert!(own_private_route_target(AUTHOR, &format!("{PRIVATE_ROUTES_DIR}../x")).is_err());
}

#[test]
fn encode_and_decode_route_polyline_round_trip() {
    let pts = vec![
        MapPoint {
            lat: 47.3769,
            lon: 8.5417,
        },
        MapPoint {
            lat: 47.3702,
            lon: 8.5484,
        },
    ];
    let encoded = encode_route_polyline(pts.clone()).unwrap();
    let decoded = decode_route_polyline(encoded).unwrap();
    assert_eq!(decoded.len(), 2);
    assert!((decoded[0].lat - pts[0].lat).abs() < 1e-5);
    assert!((decoded[0].lon - pts[0].lon).abs() < 1e-5);
}

#[tokio::test]
async fn scan_private_routes_reads_newest_versions_and_counts_unreadable() {
    let older = build_private_route(AUTHOR.into(), sample_route_draft()).unwrap();
    std::thread::sleep(std::time::Duration::from_millis(2));
    let mut newer_draft = sample_route_draft();
    newer_draft.name = "Morning run".into();
    newer_draft.activity = RouteActivity::Running;
    newer_draft.recorded = Some(true);
    let newer = build_private_route(AUTHOR.into(), newer_draft).unwrap();
    let bad_id = "0032SSN7Q4EV0";
    let bad_file = format!("{PRIVATE_ROUTES_DIR}{bad_id}/{bad_id}.json");

    let fake = FakeFolder::default();
    fake.put(&older);
    fake.put(&newer);
    fake.put_raw(bad_file, "{not valid json");

    let scan = scan_private_routes(fake.clone(), AUTHOR, 10, &HashMap::new())
        .await
        .unwrap();
    assert_eq!(scan.unreadable, 1);
    assert_eq!(scan.routes.len(), 2);
    assert!(scan.unchanged_ids.is_empty());
    assert_eq!(scan.routes[0].name, "Morning run");
    assert_eq!(scan.routes[0].activity, RouteActivity::Running);
    assert_eq!(scan.routes[0].recorded, Some(true));
    assert_eq!(scan.routes[1].name, "Old town walk");
    assert_eq!(fake.take_reads().len(), 3);

    // Passing known edit_ids skips reading unchanged version files while reading changed ones.
    let known: HashMap<String, String> = scan
        .routes
        .iter()
        .map(|r| (r.id.clone(), r.edit_id.clone()))
        .collect();
    let rescan = scan_private_routes(fake.clone(), AUTHOR, 10, &known)
        .await
        .unwrap();
    assert!(rescan.routes.is_empty());
    assert_eq!(rescan.unchanged_ids.len(), 2);
    assert_eq!(
        fake.take_reads(),
        vec![format!("{PRIVATE_ROUTES_DIR}{bad_id}/{bad_id}.json")]
    );

    // A newer edit version on one route is read again while the unchanged one is skipped.
    std::thread::sleep(std::time::Duration::from_millis(2));
    let mut updated_draft = sample_route_draft();
    updated_draft.name = "Renamed walk".into();
    let updated_post = pubky_maps_specs::MapsPost::new_route(
        maps_route_post_of(updated_draft)
            .unwrap()
            .as_route()
            .unwrap()
            .clone(),
        Vec::new(),
    );
    let owner = PubkyId::try_from(AUTHOR).unwrap();
    let edited = pubky_maps_specs::edit_version(
        &updated_post,
        &older.id,
        older.edit_id.as_deref().unwrap(),
        pubky_maps_specs::Root::Priv,
        &owner,
        None,
    )
    .unwrap();
    fake.put_raw(
        edited.path.clone(),
        serde_json::to_string(&updated_post).unwrap(),
    );

    let after_edit = scan_private_routes(fake.clone(), AUTHOR, 10, &known)
        .await
        .unwrap();
    assert_eq!(after_edit.routes.len(), 1);
    assert_eq!(after_edit.routes[0].name, "Renamed walk");
    assert_eq!(after_edit.unchanged_ids, vec![newer.id.clone()]);
    let reads = fake.take_reads();
    assert!(reads.contains(&edited.path));
    assert!(!reads.contains(&newer.path));
}

#[tokio::test]
async fn list_post_ids_stops_at_exact_limit_without_probing_next_page() {
    #[derive(Clone)]
    struct FailSecondList {
        inner: FakeFolder,
        list_calls: Arc<Mutex<usize>>,
    }

    impl TypedPostFolder for FailSecondList {
        fn list(
            &self,
            dir: &str,
            options: &ListOptions,
        ) -> impl Future<Output = Result<ListPage, CoreError>> + Send {
            let calls = Arc::clone(&self.list_calls);
            let n = if dir == TYPED_POSTS_DIR {
                let mut g = calls.lock().unwrap();
                *g += 1;
                *g
            } else {
                0
            };
            let fut = self.inner.list(dir, options);
            async move {
                if n >= 2 {
                    return Err(CoreError::internal("redundant probe beyond exact limit"));
                }
                fut.await
            }
        }

        fn read(
            &self,
            path: &str,
        ) -> impl Future<Output = Result<Option<Vec<u8>>, CoreError>> + Send {
            self.inner.read(path)
        }
    }

    let inner = FakeFolder::default();
    for _ in 0..3 {
        let post = build_typed_post(
            AUTHOR.into(),
            PLACE.into(),
            TypedPostDraft::Payment {
                accepted: true,
                methods: vec![PaymentMethod::Lightning],
                note: None,
            },
        )
        .unwrap();
        inner.put(&post);
        std::thread::sleep(std::time::Duration::from_millis(2));
    }
    let folder = FailSecondList {
        inner,
        list_calls: Arc::new(Mutex::new(0)),
    };
    let scan = scan_typed_posts(folder.clone(), AUTHOR, 3).await.unwrap();
    assert_eq!(scan.posts.len(), 3);
}
