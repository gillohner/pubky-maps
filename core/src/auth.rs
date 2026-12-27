//! Pubky Ring sign-in: capabilities, return links and resumable flow state.

use std::sync::Arc;

use pubky::deep_links::XCallbackParams;
use pubky::{AuthFlowKind, Capabilities, ClientId, GrantAuthFlowState, PublicKey};
use pubky_social_specs::{Root, social_path};
use rand::RngCore;
use serde::{Deserialize, Serialize};
use zeroize::Zeroizing;

use crate::error::CoreError;
use crate::secret::SecretValue;

/// The client id the homeserver records for this app's grants.
pub const CLIENT_ID: &str = "pubky.maps";
/// The app's own private folder (`/priv` is alpha: access-controlled, not encrypted).
pub const APP_PRIVATE_DIR: &str = "/priv/pubky.maps/";
/// The scheme of the app links Ring returns to.
pub const CALLBACK_SCHEME: &str = "pubkymaps";
/// The host of those links: `pubkymaps://auth/{success|error|cancel}?nonce=…`.
pub const CALLBACK_HOST: &str = "auth";
const CALLBACK_SOURCE: &str = "Pubky Maps";

/// The directories the app asks write access for, narrowest first in mind: each write
/// capability is total inside its directory.
/// With `typed_posts` (the app's experimental switch) the typed posts' folders
/// `/pub/maps/v1/posts/` and `/priv/maps/v1/posts/` come last; without it the set is exactly the
/// social one.
pub(crate) fn capability_scopes(typed_posts: bool) -> Vec<String> {
    let mut scopes = vec![
        social_path(Root::Pub, "tags/"),
        social_path(Root::Pub, "posts/"),
        social_path(Root::Pub, "files/"),
        social_path(Root::Priv, "bookmarks/"),
        social_path(Root::Priv, "posts/"),
        APP_PRIVATE_DIR.to_string(),
    ];
    if typed_posts {
        scopes.push(crate::maps::typed_posts_scope());
        scopes.push(crate::maps::private_routes_scope());
    }
    scopes
}

pub(crate) fn capabilities(typed_posts: bool) -> Result<Capabilities, CoreError> {
    let mut builder = Capabilities::builder();
    for scope in capability_scopes(typed_posts) {
        builder = builder
            .read_write(&scope)
            .map_err(|e| CoreError::internal(format!("capability {scope}: {e}")))?;
    }
    Ok(builder.finish())
}

/// The capabilities a sign-in asks for, as `scope:rw` strings (for the consent text).
#[uniffi::export]
pub fn requested_capabilities() -> Vec<String> {
    requested_capabilities_for(false)
}

/// The capabilities a sign-in asks for with typed posts switched on (`true`) or off.
#[uniffi::export]
pub fn requested_capabilities_for(typed_posts: bool) -> Vec<String> {
    capability_scopes(typed_posts)
        .into_iter()
        .map(|scope| format!("{scope}:rw"))
        .collect()
}

pub(crate) fn client_id() -> Result<ClientId, CoreError> {
    ClientId::new(CLIENT_ID).map_err(|e| CoreError::internal(format!("client id: {e}")))
}

/// A fresh random nonce for the return links of one flow.
pub(crate) fn new_nonce() -> String {
    let mut bytes = [0_u8; 16];
    rand::rng().fill_bytes(&mut bytes);
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

fn callback_url(outcome: &str, nonce: &str) -> String {
    format!("{CALLBACK_SCHEME}://{CALLBACK_HOST}/{outcome}?nonce={nonce}")
}

pub(crate) fn x_callback(nonce: &str) -> XCallbackParams {
    XCallbackParams {
        x_source: Some(CALLBACK_SOURCE.into()),
        x_success: Some(callback_url("success", nonce)),
        x_error: Some(callback_url("error", nonce)),
        x_cancel: Some(callback_url("cancel", nonce)),
    }
}

/// The app's name alone, without return links: Pubky Passport refuses a request whose return
/// links are not HTTPS links of one origin, and the app's are `pubkymaps://` links. Without them
/// Passport shows its own "Authorization complete" and the user comes back by hand.
pub(crate) fn x_source_only() -> XCallbackParams {
    XCallbackParams {
        x_source: Some(CALLBACK_SOURCE.into()),
        x_success: None,
        x_error: None,
        x_cancel: None,
    }
}

/// What Ring reported when it sent the user back to the app.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum AuthCallback {
    /// Approved: the session arrives through the relay; keep awaiting or poll now.
    Success,
    /// Ring failed.
    Error,
    /// The user declined in Ring.
    Cancel,
}

/// Reads a `pubkymaps://auth/...` link and checks it belongs to the flow with `expected_nonce`.
#[uniffi::export]
pub fn parse_auth_callback(url: String, expected_nonce: String) -> Result<AuthCallback, CoreError> {
    let parsed = url::Url::parse(url.trim())
        .map_err(|e| CoreError::validation(format!("not a link: {e}")))?;
    if parsed.scheme() != CALLBACK_SCHEME || parsed.host_str() != Some(CALLBACK_HOST) {
        return Err(CoreError::validation("not a Pubky Maps sign-in link"));
    }
    let nonce = parsed
        .query_pairs()
        .find_map(|(k, v)| (k == "nonce").then(|| v.into_owned()));
    if expected_nonce.is_empty() || nonce.as_deref() != Some(expected_nonce.as_str()) {
        return Err(CoreError::auth(
            "sign-in link does not belong to the running sign-in",
        ));
    }
    match parsed.path() {
        "/success" => Ok(AuthCallback::Success),
        "/error" => Ok(AuthCallback::Error),
        "/cancel" => Ok(AuthCallback::Cancel),
        other => Err(CoreError::validation(format!(
            "unknown sign-in result: {other}"
        ))),
    }
}

/// What kind of flow a request is.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize, uniffi::Enum)]
pub enum AuthFlowType {
    SignIn,
    SignUp,
}

/// A running sign-in. Show `authorization_url()` as a QR code or open it (Ring handles
/// `pubkyauth://`; a Passport sign-in opens it in Passport's `/authorize` page), keep
/// `pending_state()` in secure storage until the flow ends.
#[derive(uniffi::Object)]
pub struct AuthRequest {
    url: Zeroizing<String>,
    nonce: String,
    flow_type: AuthFlowType,
    passport: bool,
    state: Arc<SecretValue>,
}

impl AuthRequest {
    pub(crate) fn new(
        url: String,
        nonce: String,
        spec: &FlowSpec,
        state: Arc<SecretValue>,
    ) -> Arc<Self> {
        Arc::new(Self {
            url: Zeroizing::new(url),
            nonce,
            flow_type: spec.flow_type(),
            passport: spec.passport(),
            state,
        })
    }
}

#[uniffi::export]
impl AuthRequest {
    /// The `pubkyauth://` link for the Ring intent and the QR code. It carries the relay
    /// secret: never log it.
    pub fn authorization_url(&self) -> String {
        self.url.to_string()
    }

    /// The nonce in this flow's return links; pass it to `parse_auth_callback`.
    pub fn callback_nonce(&self) -> String {
        self.nonce.clone()
    }

    pub fn flow_type(&self) -> AuthFlowType {
        self.flow_type
    }

    /// Whether Pubky Passport approves this sign-in: its link has no return links, so it is
    /// opened in Passport, not in Ring, and no return link ends it.
    pub fn for_passport(&self) -> bool {
        self.passport
    }

    /// State to resume this flow after a process kill (`resume_sign_in`). Holds the flow's
    /// private key: keep it in secure storage only while the flow runs, delete it after.
    pub fn pending_state(&self) -> Arc<SecretValue> {
        Arc::clone(&self.state)
    }
}

impl std::fmt::Debug for AuthRequest {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("AuthRequest")
            .field("url", &"<redacted>")
            .field("nonce", &self.nonce)
            .field("flow_type", &self.flow_type)
            .field("passport", &self.passport)
            .field("state", &self.state)
            .finish()
    }
}

/// How long a sign-in may wait for approval. The relay keeps an approval about 5 minutes
/// after Ring sends it; the flow itself gets this long in total.
pub const SIGN_IN_DEADLINE_SECS: u64 = 10 * 60;

/// What kind of flow to build: enough to start it again on another relay.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub(crate) enum FlowSpec {
    SignIn,
    /// A sign-in that Pubky Passport approves in the browser: its link has no return links.
    PassportSignIn,
    SignUp {
        /// Homeserver key, z-base-32.
        homeserver: String,
        signup_token: Option<String>,
    },
}

impl FlowSpec {
    pub fn flow_type(&self) -> AuthFlowType {
        match self {
            Self::SignIn | Self::PassportSignIn => AuthFlowType::SignIn,
            Self::SignUp { .. } => AuthFlowType::SignUp,
        }
    }

    pub fn passport(&self) -> bool {
        matches!(self, Self::PassportSignIn)
    }

    /// What the link says besides the request: the app's name, and the return links Ring
    /// opens unless Passport approves.
    pub fn x_callback(&self, nonce: &str) -> XCallbackParams {
        if self.passport() {
            x_source_only()
        } else {
            x_callback(nonce)
        }
    }

    pub fn kind(&self) -> Result<AuthFlowKind, CoreError> {
        match self {
            Self::SignIn | Self::PassportSignIn => Ok(AuthFlowKind::signin()),
            Self::SignUp {
                homeserver,
                signup_token,
            } => {
                let homeserver = PublicKey::try_from(homeserver.as_str())
                    .map_err(|e| CoreError::validation(format!("homeserver key: {e}")))?;
                Ok(AuthFlowKind::signup(homeserver, signup_token.clone()))
            }
        }
    }
}

/// The saved form of a pending flow.
#[derive(Serialize, Deserialize)]
struct SavedFlow {
    v: u8,
    flow: GrantAuthFlowState,
    nonce: String,
    spec: FlowSpec,
    /// Position of the flow's relay in the configured relay list.
    relay_index: usize,
    /// Unix seconds when the flow started.
    started_at: u64,
    /// Typed posts' folder asked for too. Saved only when true, so a flow without it is
    /// stored exactly as before typed posts existed.
    #[serde(default, skip_serializing_if = "is_false")]
    typed_posts: bool,
}

fn is_false(value: &bool) -> bool {
    !*value
}

/// A pending flow read back from its saved form.
pub(crate) struct LoadedFlow {
    pub flow: GrantAuthFlowState,
    pub nonce: String,
    pub spec: FlowSpec,
    pub relay_index: usize,
    pub started_at: u64,
    pub typed_posts: bool,
}

impl LoadedFlow {
    /// The relay base URL inside the flow's link, as the SDK puts it in relay request URLs.
    pub fn relay_base(&self) -> Option<String> {
        relay_base_of(&self.flow.authorization_url)
    }
}

pub(crate) fn relay_base_of(authorization_url: &str) -> Option<String> {
    url::Url::parse(authorization_url)
        .ok()?
        .query_pairs()
        .find_map(|(k, v)| (k == "relay").then(|| v.trim_end_matches('/').to_string()))
}

pub(crate) fn now_secs() -> u64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map_or(0, |d| d.as_secs())
}

/// Whether a flow started at `started_at` is past its deadline at `now`.
pub(crate) fn flow_expired(started_at: u64, now: u64) -> bool {
    now.saturating_sub(started_at) > SIGN_IN_DEADLINE_SECS
}

const SAVED_FLOW_VERSION: u8 = 2;

pub(crate) fn save_flow(
    flow: GrantAuthFlowState,
    nonce: &str,
    spec: &FlowSpec,
    relay_index: usize,
    started_at: u64,
    typed_posts: bool,
) -> Result<Arc<SecretValue>, CoreError> {
    let saved = SavedFlow {
        v: SAVED_FLOW_VERSION,
        flow,
        nonce: nonce.to_string(),
        spec: spec.clone(),
        relay_index,
        started_at,
        typed_posts,
    };
    let json = serde_json::to_string(&saved)
        .map_err(|e| CoreError::internal(format!("saving sign-in state: {e}")))?;
    Ok(SecretValue::wrap(json))
}

pub(crate) fn load_flow(state: &SecretValue) -> Result<LoadedFlow, CoreError> {
    let saved: SavedFlow = serde_json::from_str(state.as_str())
        .map_err(|_| CoreError::validation("saved sign-in state is not readable"))?;
    if saved.v != SAVED_FLOW_VERSION {
        return Err(CoreError::validation(
            "saved sign-in state has an unknown version",
        ));
    }
    Ok(LoadedFlow {
        flow: saved.flow,
        nonce: saved.nonce,
        spec: saved.spec,
        relay_index: saved.relay_index,
        started_at: saved.started_at,
        typed_posts: saved.typed_posts,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn capabilities_are_the_narrow_social_set() {
        assert_eq!(
            requested_capabilities(),
            vec![
                "/pub/social/v1/tags/:rw",
                "/pub/social/v1/posts/:rw",
                "/pub/social/v1/files/:rw",
                "/priv/social/v1/bookmarks/:rw",
                "/priv/social/v1/posts/:rw",
                "/priv/pubky.maps/:rw",
            ]
        );
        let caps = capabilities(false).unwrap();
        assert_eq!(caps.len(), 6);
        assert!(caps.iter().all(|cap| !cap.is_root()));
        assert_eq!(requested_capabilities_for(false), requested_capabilities());
    }

    #[test]
    fn typed_posts_add_only_their_folders() {
        let mut expected = requested_capabilities();
        expected.push("/pub/maps/v1/posts/:rw".to_string());
        expected.push("/priv/maps/v1/posts/:rw".to_string());
        assert_eq!(requested_capabilities_for(true), expected);
        let caps = capabilities(true).unwrap();
        assert_eq!(caps.len(), 8);
        assert!(caps.iter().all(|cap| !cap.is_root()));
        let cap_strings: Vec<String> = caps.iter().map(ToString::to_string).collect();
        assert!(crate::maps::grants_typed_posts(cap_strings.clone()));
        assert!(crate::maps::grants_private_routes(cap_strings));
        let off_strings: Vec<String> = capabilities(false)
            .unwrap()
            .iter()
            .map(ToString::to_string)
            .collect();
        assert!(!crate::maps::grants_typed_posts(off_strings.clone()));
        assert!(!crate::maps::grants_private_routes(off_strings));
    }

    #[test]
    fn a_flow_without_typed_posts_is_saved_as_before() {
        let state = GrantAuthFlowState {
            authorization_url: "pubkyauth://signin_grant?secret=abc".into(),
            client_key_secret: [7; 32],
            approval_key_secret: None,
        };
        let off = save_flow(state.clone(), "n1", &FlowSpec::SignIn, 0, 1_000, false).unwrap();
        assert!(!off.as_str().contains("typed_posts"));
        assert!(!load_flow(&off).unwrap().typed_posts);
        let on = save_flow(state, "n1", &FlowSpec::SignIn, 0, 1_000, true).unwrap();
        assert!(on.as_str().contains("\"typed_posts\":true"));
        assert!(load_flow(&on).unwrap().typed_posts);
    }

    #[test]
    fn callbacks_carry_the_nonce() {
        let nonce = new_nonce();
        assert_eq!(nonce.len(), 32);
        assert_ne!(nonce, new_nonce());
        let cb = x_callback(&nonce);
        assert_eq!(
            cb.x_success.as_deref(),
            Some(format!("pubkymaps://auth/success?nonce={nonce}").as_str())
        );
        assert_eq!(
            parse_auth_callback(cb.x_success.unwrap(), nonce.clone()).unwrap(),
            AuthCallback::Success
        );
        assert_eq!(
            parse_auth_callback(cb.x_cancel.unwrap(), nonce.clone()).unwrap(),
            AuthCallback::Cancel
        );
        assert_eq!(
            parse_auth_callback(cb.x_error.unwrap(), nonce.clone()).unwrap(),
            AuthCallback::Error
        );
    }

    #[test]
    fn foreign_or_stale_callbacks_are_refused() {
        let nonce = new_nonce();
        let url = format!("pubkymaps://auth/success?nonce={nonce}");
        assert!(matches!(
            parse_auth_callback(url.clone(), new_nonce()),
            Err(CoreError::Auth { .. })
        ));
        assert!(parse_auth_callback(url, String::new()).is_err());
        assert!(
            parse_auth_callback(format!("https://auth/success?nonce={nonce}"), nonce.clone())
                .is_err()
        );
        assert!(
            parse_auth_callback(format!("pubkymaps://auth/other?nonce={nonce}"), nonce).is_err()
        );
    }

    #[test]
    fn flows_expire_after_the_deadline() {
        assert!(!flow_expired(1_000, 1_000));
        assert!(!flow_expired(1_000, 1_000 + SIGN_IN_DEADLINE_SECS));
        assert!(flow_expired(1_000, 1_001 + SIGN_IN_DEADLINE_SECS));
        assert!(
            !flow_expired(2_000, 1_000),
            "a clock that went back is not expiry"
        );
    }

    #[test]
    fn relay_base_comes_from_the_link() {
        let url =
            "pubkyauth://signin_grant?caps=/pub/x/:rw&relay=https://relay.example/inbox/&secret=x";
        assert_eq!(
            relay_base_of(url).as_deref(),
            Some("https://relay.example/inbox")
        );
        assert_eq!(relay_base_of("not a url"), None);
    }

    #[test]
    fn saved_flow_round_trips_and_stays_redacted() {
        let state = GrantAuthFlowState {
            authorization_url: "pubkyauth://signin_grant?secret=abc".into(),
            client_key_secret: [7; 32],
            approval_key_secret: None,
        };
        let spec = FlowSpec::SignUp {
            homeserver: "8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo".into(),
            signup_token: Some("AAAA-BBBB-CCCC".into()),
        };
        let saved = save_flow(state.clone(), "n1", &spec, 1, 1_000, false).unwrap();
        assert_eq!(format!("{saved:?}"), "SecretValue(<redacted>)");
        let loaded = load_flow(&saved).unwrap();
        assert!(loaded.flow == state);
        assert_eq!(loaded.nonce, "n1");
        assert_eq!(loaded.spec, spec);
        assert_eq!(loaded.spec.flow_type(), AuthFlowType::SignUp);
        assert!(loaded.spec.kind().is_ok());
        assert_eq!(loaded.relay_index, 1);
        assert_eq!(loaded.started_at, 1_000);
        assert!(load_flow(&SecretValue::new("{}".into())).is_err());

        let request = AuthRequest::new(
            "pubkyauth://signin_grant?secret=abc".into(),
            "n1".into(),
            &FlowSpec::SignIn,
            saved,
        );
        let shown = format!("{request:?}");
        assert!(!shown.contains("secret=abc"), "{shown}");
    }

    #[test]
    fn every_written_path_lies_inside_a_requested_scope() {
        use crate::objects::{
            CollectionEdit, CollectionItem, PhotoAttachment, build_bookmark, build_collection,
            build_collection_cover_file, build_list, build_photo_file, build_photo_post,
            build_review, build_tag, edit_collection, edit_collection_in,
        };
        use pubky_social_specs::Root;

        let author = "operrr8wsbpr3ue9d4qj41ge1kcc6r7fdiy6o3ugjrrhi4y77rdo";
        let place = "https://www.openstreetmap.org/node/270803095";
        let jpeg = [0xFF, 0xD8, 0xFF, 0xE0, 0x00, 0x10];

        let social_scopes = capability_scopes(false);
        let assert_in_scopes = |path: &str, scopes: &[String]| {
            assert!(
                scopes.iter().any(|scope| path.starts_with(scope)),
                "path {path} is outside requested scopes {scopes:?}"
            );
        };

        let tag = build_tag(author.into(), place.into(), "cafe".into()).unwrap();
        let review = build_review(author.into(), place.into(), "Nice".into()).unwrap();
        let photo_file =
            build_photo_file(author.into(), jpeg.to_vec(), "image/jpeg".into()).unwrap();
        let photo_post = build_photo_post(
            author.into(),
            place.into(),
            vec![PhotoAttachment {
                file_uri: photo_file.uri.clone(),
                alt: None,
            }],
            None,
        )
        .unwrap();
        let bookmark = build_bookmark(author.into(), place.into()).unwrap();
        let pub_list = build_collection(author.into(), "Public".into(), None, vec![]).unwrap();
        let priv_list = build_list(author.into(), "Private".into(), None, vec![], true).unwrap();
        let pub_cover =
            build_collection_cover_file(author.into(), jpeg.to_vec(), "image/jpeg".into(), false)
                .unwrap();
        let priv_cover =
            build_collection_cover_file(author.into(), jpeg.to_vec(), "image/jpeg".into(), true)
                .unwrap();
        let edited_pub = edit_collection(
            author.into(),
            pub_list.id.clone(),
            pub_list.edit_id.clone().unwrap(),
            pub_list.json.clone(),
            CollectionEdit::Add {
                place: place.into(),
                note: None,
            },
        )
        .unwrap()
        .unwrap();
        let edited_priv = edit_collection_in(
            Root::Priv,
            author.into(),
            priv_list.id.clone(),
            priv_list.edit_id.clone().unwrap(),
            priv_list.json.clone(),
            CollectionEdit::Revise {
                name: None,
                set_description: false,
                description: None,
                set_cover_image: true,
                cover_image: Some(priv_cover.uri.clone()),
                order: None,
                notes: vec![CollectionItem {
                    uri: place.into(),
                    note: None,
                }],
            },
        )
        .unwrap()
        .unwrap();

        for path in [
            &tag.path,
            &review.path,
            &photo_file.path,
            &photo_post.path,
            &bookmark.path,
            &pub_list.path,
            &priv_list.path,
            &pub_cover.path,
            &priv_cover.path,
            &edited_pub.path,
            &edited_priv.path,
        ] {
            assert_in_scopes(path, &social_scopes);
        }

        let typed = crate::maps::build_typed_post(
            author.into(),
            place.into(),
            crate::maps::TypedPostDraft::Payment {
                accepted: true,
                methods: vec![crate::maps::PaymentMethod::Lightning],
                note: None,
            },
        )
        .unwrap();
        let private_route = crate::maps::build_private_route(
            author.into(),
            crate::maps::PrivateRouteDraft {
                name: "Old town walk".into(),
                activity: crate::maps::RouteActivity::Foot,
                waypoints: vec![
                    crate::maps::RouteWaypointDraft {
                        uri: "geo:47.3769,8.5417".into(),
                        name: Some("Start".into()),
                    },
                    crate::maps::RouteWaypointDraft {
                        uri: "geo:47.3702,8.5484".into(),
                        name: Some("End".into()),
                    },
                ],
                line: "_p~iF~ps|U_ulLnnqC_mqNvxq`@".into(),
                distance_m: Some(1200),
                ascent_m: None,
                descent_m: None,
                duration_s: Some(900),
                recorded: Some(false),
                note: None,
            },
        )
        .unwrap();
        assert_in_scopes(&typed.path, &capability_scopes(true));
        assert_in_scopes(&private_route.path, &capability_scopes(true));
    }
}
