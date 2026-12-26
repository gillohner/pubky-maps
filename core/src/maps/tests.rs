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
fn every_kind_builds_under_the_maps_folder_and_reads_back() {
    let drafts = vec![
        TypedPostDraft::Paid {
            method: PaidMethod::Lightning,
        },
        TypedPostDraft::Condition {
            subject: ConditionSubject::Water,
            state: ConditionState::Dry,
            note: Some("  Tap is off ".into()),
            expires_at_ms: None,
        },
        TypedPostDraft::Found {
            taxon: "Cantharellus cibarius".into(),
            common: Some("Chanterelle".into()),
            count: Some(12),
            spot: FoundSpot::Place,
        },
        TypedPostDraft::Access {
            entrance: Some(AccessEntrance::Ramp),
            toilet: Some(true),
            note: None,
        },
        TypedPostDraft::Review {
            rating: 4,
            text: Some("Good coffee".into()),
        },
    ];
    for draft in drafts {
        let built = build_typed_post(AUTHOR.into(), PLACE.into(), draft.clone()).unwrap();
        assert!(
            built.path.starts_with("/pub/maps/v1/posts/"),
            "{}",
            built.path
        );
        assert_eq!(
            built.uri,
            format!("pubky://{AUTHOR}/pub/maps/v1/posts/{}", built.id)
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
            (TypedPostDraft::Paid { method }, TypedPostContent::Paid { method: m, at_ms }) => {
                assert_eq!(method, m);
                assert_eq!(at_ms, post.created_at_ms, "no `at`: the post's own time");
            }
            (
                TypedPostDraft::Condition { .. },
                TypedPostContent::Condition {
                    note,
                    expires_at_ms,
                    ..
                },
            ) => {
                assert_eq!(note.as_deref(), Some("Tap is off"));
                // The subject's default, counted from the moment the post was built.
                let lifetime = expires_at_ms - post.created_at_ms;
                let week = condition_default_lifetime_ms(ConditionSubject::Water);
                assert!((lifetime - week).abs() < 60_000, "{lifetime}");
            }
            (
                TypedPostDraft::Found { .. },
                TypedPostContent::Found {
                    taxon,
                    common,
                    count,
                },
            ) => {
                assert_eq!(taxon, "Cantharellus cibarius");
                assert_eq!(common.as_deref(), Some("Chanterelle"));
                assert_eq!(count, Some(12));
            }
            (
                TypedPostDraft::Access { .. },
                TypedPostContent::Access {
                    entrance,
                    toilet,
                    note,
                },
            ) => {
                assert_eq!(entrance, Some(AccessEntrance::Ramp));
                assert_eq!(toilet, Some(true));
                assert_eq!(note, None);
            }
            (TypedPostDraft::Review { .. }, TypedPostContent::Review { rating, text }) => {
                assert_eq!(rating, 4);
                assert_eq!(text.as_deref(), Some("Good coffee"));
            }
            (draft, content) => panic!("{draft:?} read back as {content:?}"),
        }
    }
}

#[test]
fn the_wire_kind_is_the_bare_name() {
    let built = build_typed_post(
        AUTHOR.into(),
        PLACE.into(),
        TypedPostDraft::Paid {
            method: PaidMethod::Both,
        },
    )
    .unwrap();
    let json: serde_json::Value = serde_json::from_str(&built.json).unwrap();
    assert_eq!(json["kind"], "paid");
    assert_eq!(json["parent"], PLACE);
    assert_eq!(json["content"], "{\"method\":\"both\"}");
}

#[test]
fn the_place_is_normalised_as_for_tags_and_posts() {
    let built = build_typed_post(
        AUTHOR.into(),
        "http://osm.org/way/5/".into(),
        TypedPostDraft::Review {
            rating: 5,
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
fn a_found_spot_is_coarse_unless_the_user_chooses_the_point() {
    let found = |spot| TypedPostDraft::Found {
        taxon: "Morchella esculenta".into(),
        common: None,
        count: None,
        spot,
    };
    let coarse = build_typed_post(
        AUTHOR.into(),
        "geo:47.376887,8.541694".into(),
        found(FoundSpot::Coarse {
            lat: 47.376887,
            lon: 8.541694,
        }),
    )
    .unwrap();
    let post = read_back(&coarse);
    assert_eq!(post.parent, "geo:47.38,8.54;u=1000");
    assert_eq!(
        post.place,
        TypedPlace::Geo {
            lat: 47.38,
            lon: 8.54,
            uncertainty_m: Some(1000.0)
        }
    );
    let exact = build_typed_post(
        AUTHOR.into(),
        "geo:47.376887,8.541694".into(),
        found(FoundSpot::Exact {
            lat: 47.376887,
            lon: 8.541694,
        }),
    )
    .unwrap();
    assert_eq!(read_back(&exact).parent, "geo:47.37689,8.54169");
    assert_eq!(
        found_spot_uri(PLACE.into(), FoundSpot::Place).unwrap(),
        PLACE
    );
    // A link that names a point is never published as the place of a find.
    for link in [
        // A node is a point: its link names it exactly (a single tree, a spring).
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
            build_typed_post(AUTHOR.into(), link.into(), found(FoundSpot::Place)).is_err(),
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
    assert!(refused(TypedPostDraft::Review {
        rating: 0,
        text: None
    }));
    assert!(refused(TypedPostDraft::Review {
        rating: 6,
        text: None
    }));
    assert!(refused(TypedPostDraft::Access {
        entrance: None,
        toilet: None,
        note: Some("   ".into())
    }));
    assert!(refused(TypedPostDraft::Found {
        taxon: " ".into(),
        common: None,
        count: None,
        spot: FoundSpot::Place
    }));
    assert!(refused(TypedPostDraft::Found {
        taxon: "Bufo bufo".into(),
        common: None,
        count: Some(0),
        spot: FoundSpot::Place
    }));
    assert!(refused(TypedPostDraft::Condition {
        subject: ConditionSubject::Bench,
        state: ConditionState::Broken,
        note: Some("x".repeat(281)),
        expires_at_ms: None
    }));
    assert!(
        build_typed_post(
            "not a key".into(),
            PLACE.into(),
            TypedPostDraft::Paid {
                method: PaidMethod::Onchain
            }
        )
        .is_err()
    );
}

#[test]
fn coarse_points_round_halves_away_from_zero() {
    // The app shows the rounded point before posting; it must be the one published.
    assert_eq!(
        found_spot_uri(
            PLACE.into(),
            FoundSpot::Coarse {
                lat: 47.005,
                lon: -8.545
            }
        )
        .unwrap(),
        "geo:47.01,-8.55;u=1000"
    );
}

#[test]
fn condition_lifetimes_follow_the_subject() {
    let day = 24 * 3_600_000;
    assert_eq!(
        condition_default_lifetime_ms(ConditionSubject::Water),
        7 * day
    );
    assert_eq!(
        condition_default_lifetime_ms(ConditionSubject::Toilet),
        3 * day
    );
    assert_eq!(
        condition_default_lifetime_ms(ConditionSubject::Trail),
        14 * day
    );
    assert_eq!(
        condition_default_lifetime_ms(ConditionSubject::Bench),
        30 * day
    );
    assert_eq!(
        condition_default_lifetime_ms(ConditionSubject::Shelter),
        14 * day
    );
    assert_eq!(
        condition_default_lifetime_ms(ConditionSubject::Other),
        7 * day
    );
}

#[test]
fn reading_refuses_what_is_not_a_typed_post() {
    let built = build_typed_post(
        AUTHOR.into(),
        PLACE.into(),
        TypedPostDraft::Paid {
            method: PaidMethod::Lightning,
        },
    )
    .unwrap();
    // A bare path names no author.
    assert!(read_typed_post(built.path.clone(), built.json.clone().into_bytes()).is_err());
    // A social post's path.
    let social = format!(
        "pubky://{AUTHOR}/pub/social/v1/posts/{0}/{0}.json",
        built.id
    );
    assert!(read_typed_post(social, built.json.clone().into_bytes()).is_err());
    // An unknown kind.
    let unknown = built.json.replace("\"paid\"", "\"tip\"");
    assert!(read_typed_post(version_uri(&built), unknown.into_bytes()).is_err());
    assert!(read_typed_post(version_uri(&built), b"{}".to_vec()).is_err());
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
fn own_post_ids_come_only_from_own_addresses() {
    let id = "0034GTJ9NFM00";
    assert_eq!(
        own_post_id(AUTHOR, &format!("pubky://{AUTHOR}/pub/maps/v1/posts/{id}")).unwrap(),
        id
    );
    assert_eq!(
        own_post_id(AUTHOR, &format!("/pub/maps/v1/posts/{id}/{id}.json")).unwrap(),
        id
    );
    let other = "o1gg96ewuojmopcjbz8895478wdtxtzzuxnfjjz8o8e77csa1ngo";
    assert!(own_post_id(AUTHOR, &format!("pubky://{other}/pub/maps/v1/posts/{id}")).is_err());
    assert!(own_post_id(AUTHOR, &format!("/pub/social/v1/posts/{id}")).is_err());
    assert!(own_post_id(AUTHOR, "/pub/maps/v1/posts/../x").is_err());
}

/// A folder in memory: listing pages of `PAGE` entries, as a homeserver gives them.
#[derive(Clone, Default)]
struct FakeFolder {
    files: Arc<Mutex<HashMap<String, Vec<u8>>>>,
}

impl FakeFolder {
    fn put(&self, built: &BuiltObject) {
        self.files
            .lock()
            .unwrap()
            .insert(built.path.clone(), built.json.clone().into_bytes());
    }

    fn put_raw(&self, path: String, body: &str) {
        self.files
            .lock()
            .unwrap()
            .insert(path, body.as_bytes().to_vec());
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
async fn a_scan_reads_the_newest_posts_first_and_counts_unreadable_ones() {
    let folder = FakeFolder::default();
    let mut built = Vec::new();
    for rating in 1..=5 {
        let post = build_typed_post(
            AUTHOR.into(),
            PLACE.into(),
            TypedPostDraft::Review { rating, text: None },
        )
        .unwrap();
        folder.put(&post);
        built.push(post);
    }
    // Another app's file in the folder, and a version that is not a valid post.
    folder.put_raw("/pub/maps/v1/posts/readme.txt".into(), "hi");
    let broken = build_typed_post(
        AUTHOR.into(),
        PLACE.into(),
        TypedPostDraft::Paid {
            method: PaidMethod::Lightning,
        },
    )
    .unwrap();
    folder.put_raw(broken.path.clone(), "{\"kind\":\"paid\"}");
    let oversized = build_typed_post(
        AUTHOR.into(),
        PLACE.into(),
        TypedPostDraft::Paid {
            method: PaidMethod::Onchain,
        },
    )
    .unwrap();
    folder.put_raw(
        oversized.path.clone(),
        &"x".repeat(MAX_TYPED_POST_BYTES + 1),
    );

    let scan = scan_typed_posts(folder.clone(), AUTHOR, 100).await.unwrap();
    assert_eq!(scan.unreadable, 2);
    let ratings: Vec<u8> = scan
        .posts
        .iter()
        .map(|post| match post.content {
            TypedPostContent::Review { rating, .. } => rating,
            _ => 0,
        })
        .collect();
    assert_eq!(ratings, vec![5, 4, 3, 2, 1], "newest first");

    let capped = scan_typed_posts(folder, AUTHOR, 2).await.unwrap();
    assert_eq!(capped.posts.len() + capped.unreadable as usize, 2);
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
fn a_version_address_names_its_author_and_post() {
    let id = "0034GTJ9NFM00";
    let edit = "0034GTJ9NFM10";
    assert_eq!(
        typed_version_post(&format!(
            "pubky://{AUTHOR}/pub/maps/v1/posts/{id}/{edit}.json"
        )),
        Some((AUTHOR.to_string(), id.to_string()))
    );
    assert_eq!(
        typed_version_post(&format!(
            "pubky://{AUTHOR}/pub/social/v1/posts/{id}/{id}.json"
        )),
        None
    );
}

#[tokio::test]
async fn the_newest_version_is_read_whichever_one_is_named() {
    let folder = FakeFolder::default();
    let first = build_typed_post(
        AUTHOR.into(),
        PLACE.into(),
        TypedPostDraft::Condition {
            subject: ConditionSubject::Water,
            state: ConditionState::Dry,
            note: None,
            expires_at_ms: None,
        },
    )
    .unwrap();
    folder.put(&first);
    // The author corrects it: a newer version of the same post.
    let owner = PubkyId::try_from(AUTHOR).unwrap();
    let corrected = specs::MapsPost::new_condition(
        specs::MapsConditionSubject::Water,
        specs::MapsConditionState::Ok,
        None,
        None,
        PLACE.into(),
    );
    let edit = corrected
        .edit_version(&first.id, first.edit_id.as_deref().unwrap(), &owner, None)
        .unwrap();
    folder.put_raw(
        edit.path.clone(),
        &serde_json::to_string(&corrected).unwrap(),
    );

    let read = newest_version(&folder, AUTHOR, &first.id)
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
    let ok = |uri: &str| is_typed_version_address(uri);
    assert!(ok(&format!(
        "pubky://{AUTHOR}/pub/maps/v1/posts/{id}/{id}.json"
    )));
    assert!(ok(&format!(
        "pubky://{AUTHOR}/pub/maps/v1/posts/{id}/{id}-coffee.json"
    )));
    for bad in [
        format!("pubky://{AUTHOR}/pub/x//pub/maps/v1/posts/{id}/{id}.json"),
        format!("pubky://{AUTHOR}/pub/maps/v1/posts/{id}/{id}.json/../../x.json"),
        format!("pubky://{AUTHOR}/pub/maps/v1/posts/{id}/x/{id}.json"),
        format!("pubky://{AUTHOR}/pub/maps/v1/posts/{id}/{id}.txt"),
        format!("pubky://{AUTHOR}/pub/maps/v1/posts/{id}/{id}.json?x=1"),
        format!("pubky://{AUTHOR}/pub/social/v1/posts/{id}/{id}.json"),
        format!("pubky://not-a-key/pub/maps/v1/posts/{id}/{id}.json"),
        format!("https://{AUTHOR}/pub/maps/v1/posts/{id}/{id}.json"),
        format!("pubky://{AUTHOR}/pub/maps/v1/posts/{id}/nope.json"),
    ] {
        assert!(!ok(&bad), "{bad}");
    }
}
