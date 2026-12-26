//! The Pubky Ring sign-in state machine.
//!
//! One sign-in attempt is a *chain*: it starts on the first auth relay, may restart its relay
//! listener (same link) after relay failures, and moves to the next relay (new link) when a
//! relay keeps failing. Its result is *parked* until an `await_sign_in`/`poll_sign_in` hands it
//! out; only then is the session installed in the core.

use std::sync::atomic::{AtomicU32, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use pubky::{PubkyGrantAuthFlow, PubkyHttpClient, PubkySession};
use url::Url;

use crate::auth::{
    AuthRequest, FlowSpec, LoadedFlow, capabilities, client_id, flow_expired, load_flow, new_nonce,
    now_secs, save_flow,
};
use crate::config::icann_client;
use crate::core::{SignedIn, lock, signed_in};
use crate::error::CoreError;
use crate::secret::SecretValue;

/// How often a waiting sign-in checks the relay listener (an in-memory check).
const POLL_INTERVAL: Duration = Duration::from_millis(250);
/// Back-off after the first relay failure; it doubles per failure, up to `MAX_BACKOFF`.
#[cfg(not(test))]
const BACKOFF_BASE: Duration = Duration::from_secs(2);
#[cfg(test)]
const BACKOFF_BASE: Duration = Duration::from_millis(100);
const MAX_BACKOFF: Duration = Duration::from_secs(8);
/// Relay failures in a row before the sign-in moves to the next relay. A failure is a
/// listener that gave up (3 failed requests inside the SDK) or a failed relay probe. With the
/// back-off that is about 14 s for a refused connection and about 1 minute for a relay that
/// never answers (each probe waits `PROBE_TIMEOUT`).
pub(crate) const RELAY_FAILURES_BEFORE_SWITCH: u32 = 4;
/// Deadline of one relay probe.
#[cfg(not(test))]
const PROBE_TIMEOUT: Duration = Duration::from_secs(10);
#[cfg(test)]
const PROBE_TIMEOUT: Duration = Duration::from_millis(500);
/// A waiting sign-in probes its relay when a listener starts and then this often. The SDK's
/// listener retries timeouts forever, so a relay that drops packets is only seen this way.
const PROBE_INTERVAL: Duration = Duration::from_secs(25);
/// What pubky's http-relay answers on `/inbox/{unknown id}/ack`.
const RELAY_NOT_FOUND_BODY: &str = "Not found";
/// Maximum bytes read for a relay probe 404 body (`Not found` plus optional whitespace).
const MAX_RELAY_PROBE_BYTES: usize = 4 * 1024;
/// A listener that ran this long before failing had a working relay: the count restarts.
const RELAY_HEALTHY_AFTER: Duration = Duration::from_secs(60);
/// Listener restarts allowed for errors that name no URL (relay or exchange, unknown).
const MAX_UNCLEAR_RESTARTS: u32 = 2;

/// What `await_sign_in` and `poll_sign_in` report.
#[derive(Debug, uniffi::Enum)]
pub enum SignInEvent {
    /// Still waiting for the approval (only `poll_sign_in` returns this).
    Waiting,
    /// The relay could not be reached, so the sign-in moved to the next auth relay with a
    /// new link. Show `request.authorization_url()` (QR code, intent) instead of the old one,
    /// store `request.pending_state()` in place of the old state, and wait again.
    RelayChanged { request: Arc<AuthRequest> },
    /// Signed in; the session is now the core's session.
    SignedIn { result: SignedIn },
}

/// A sign-in result nobody collected yet. Its session is not installed until it is handed out.
pub(crate) struct Finished {
    chain: u64,
    pub session: PubkySession,
    pub result: SignedIn,
}

/// One relay listener of a chain.
struct Flow {
    chain: u64,
    flow: PubkyGrantAuthFlow,
    request: Arc<AuthRequest>,
    spec: FlowSpec,
    /// The flow asks for the typed posts' folder too.
    typed_posts: bool,
    relay_index: usize,
    relay_base: Option<String>,
    started_at: u64,
    /// Relay failures in a row on this link; a failed probe counts without replacing the
    /// listener, a healthy probe resets it.
    relay_failures: AtomicU32,
    unclear_restarts: u32,
    listening_since: Instant,
    /// When the relay last answered a probe like a relay; `None` before the first probe.
    probed_at: Mutex<Option<Instant>>,
    /// One poll at a time: the SDK refuses concurrent polls of a flow.
    poll_turn: tokio::sync::Mutex<()>,
}

impl Flow {
    fn new(
        chain: u64,
        flow: PubkyGrantAuthFlow,
        request: Arc<AuthRequest>,
        loaded: &LoadedFlow,
    ) -> Self {
        Self {
            chain,
            flow,
            request,
            spec: loaded.spec.clone(),
            typed_posts: loaded.typed_posts,
            relay_index: loaded.relay_index,
            relay_base: loaded.relay_base(),
            started_at: loaded.started_at,
            relay_failures: AtomicU32::new(0),
            unclear_restarts: 0,
            listening_since: Instant::now(),
            probed_at: Mutex::new(None),
            poll_turn: tokio::sync::Mutex::new(()),
        }
    }
}

/// The next thing to do after one poll.
enum Step {
    /// Poll `next` again, after `backoff` if given.
    Waiting {
        next: Arc<Flow>,
        backoff: Option<Duration>,
    },
    /// Signed in: the result is parked.
    Done,
    /// The chain moved to the next relay.
    Switched { next: Arc<Flow> },
}

/// What a wait or poll produced.
pub(crate) enum Outcome {
    Waiting,
    RelayChanged(Arc<AuthRequest>),
    Finished(Box<Finished>),
}

enum Entry {
    Finished(Box<Finished>),
    Flow(Arc<Flow>),
}

/// Holds the poll task after the SDK exchange returned and before the result is concluded,
/// so tests can act while the exchange is "still running".
#[cfg(test)]
#[derive(Default)]
pub(crate) struct ExchangeGate {
    pub reached: tokio::sync::Notify,
    pub release: tokio::sync::Notify,
}

/// Holds a relay probe and decides its answer, so tests can act while a probe runs.
#[cfg(test)]
pub(crate) struct ProbeHook {
    pub started: tokio::sync::Notify,
    pub release: tokio::sync::Notify,
    pub healthy: bool,
}

pub(crate) struct SignIns {
    client: PubkyHttpClient,
    /// Plain HTTP client for relay probes.
    probe_http: reqwest::Client,
    relays: Vec<Url>,
    next_chain: AtomicU64,
    pending: Mutex<Option<Arc<Flow>>>,
    finished: Mutex<Option<Finished>>,
    #[cfg(test)]
    gate: Mutex<Option<Arc<ExchangeGate>>>,
    #[cfg(test)]
    probe_hook: Mutex<Option<Arc<ProbeHook>>>,
    /// Secrets of results the core revoked, after the revoke finished (tests check them).
    #[cfg(test)]
    revoked: Arc<Mutex<Vec<Arc<SecretValue>>>>,
}

/// Where a sign-in poll error came from.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum ErrorSource {
    /// A request to the relay failed: no approval was consumed.
    Relay,
    /// The error names no URL: a relay status/body error or an exchange error. The relay
    /// probe decides; `retryable` says whether an exchange error is worth one more listen.
    NoUrl { retryable: bool },
    /// Another host (the homeserver): the approval was consumed.
    Exchange,
}

/// Transport errors carry their request URL, and relay requests are `{relay base}/{channel}`.
/// Anything that names the relay is the relay's failure, whatever its status.
fn error_source(raw: &str, error: &CoreError, relay_base: Option<&str>) -> ErrorSource {
    if relay_base.is_some_and(|base| raw.contains(&format!("{base}/"))) {
        return ErrorSource::Relay;
    }
    if raw.contains("url (") {
        return ErrorSource::Exchange;
    }
    let retryable = match error {
        CoreError::Network { .. } | CoreError::RateLimited { .. } => true,
        CoreError::Server { status, .. } => *status >= 500,
        _ => false,
    };
    ErrorSource::NoUrl { retryable }
}

/// Whether a probe answer comes from a working http-relay: its `/ack` route answers 200
/// (`true`/`false`) for a known channel and 404 `Not found` for an unknown one. Block pages,
/// proxies' 404s, 5xx and rate limits are not a working relay.
fn relay_answer_ok(status: u16, body: &str) -> bool {
    match status {
        200 => true,
        404 => body.trim() == RELAY_NOT_FOUND_BODY,
        _ => false,
    }
}

/// An error after the relay delivered the approval: same kind, but says that the user has
/// to approve again.
fn after_approval(error: CoreError) -> CoreError {
    let again = |reason: String| format!("sign-in could not be completed, approve again: {reason}");
    match error {
        CoreError::Network { reason } => CoreError::Network {
            reason: again(reason),
        },
        CoreError::Auth { reason } => CoreError::Auth {
            reason: again(reason),
        },
        CoreError::Server { status, reason } => CoreError::Server {
            status,
            reason: again(reason),
        },
        CoreError::RateLimited { reason } => CoreError::RateLimited {
            reason: again(reason),
        },
        other => other,
    }
}

fn backoff(failures: u32) -> Duration {
    let factor = 1_u32 << failures.saturating_sub(1).min(8);
    BACKOFF_BASE.saturating_mul(factor).min(MAX_BACKOFF)
}

impl SignIns {
    pub(crate) fn new(client: PubkyHttpClient, relays: Vec<Url>) -> Result<Self, CoreError> {
        Ok(Self {
            client,
            probe_http: icann_client(PROBE_TIMEOUT)?,
            relays,
            next_chain: AtomicU64::new(1),
            pending: Mutex::new(None),
            finished: Mutex::new(None),
            #[cfg(test)]
            gate: Mutex::new(None),
            #[cfg(test)]
            probe_hook: Mutex::new(None),
            #[cfg(test)]
            revoked: Arc::default(),
        })
    }

    /// Secrets of results the core has revoked so far.
    #[cfg(test)]
    pub(crate) fn revoked_secrets(&self) -> Vec<Arc<SecretValue>> {
        lock(&self.revoked).clone()
    }

    /// Revokes a session nobody will use (its grant would stay valid for two years
    /// otherwise). Needs the core's runtime context.
    fn revoke(&self, session: PubkySession, secret: Option<Arc<SecretValue>>) {
        #[cfg(test)]
        let revoked = Arc::clone(&self.revoked);
        tokio::spawn(async move {
            // Best effort: an unreachable homeserver leaves the grant to expire.
            let _ = session.signout().await;
            #[cfg(test)]
            if let Some(secret) = secret {
                lock(&revoked).push(secret);
            }
            #[cfg(not(test))]
            drop(secret);
        });
    }

    /// Asks the flow's relay whether it works, with a short deadline. Never touches the
    /// flow's own channel (a GET there would take the approval away from the listener).
    async fn relay_healthy(&self, flow: &Flow) -> bool {
        #[cfg(test)]
        {
            let hook = lock(&self.probe_hook).clone();
            if let Some(hook) = hook {
                hook.started.notify_one();
                hook.release.notified().await;
                return hook.healthy;
            }
        }
        let Some(base) = flow.relay_base.as_deref() else {
            return true;
        };
        let url = format!("{base}/{}/ack", new_nonce());
        let Ok(response) = self.probe_http.get(&url).send().await else {
            return false;
        };
        let status = response.status().as_u16();
        let body = match status {
            200 => String::new(),
            404 => {
                let Ok(bytes) =
                    crate::core::read_body_limited(response, MAX_RELAY_PROBE_BYTES).await
                else {
                    return false;
                };
                String::from_utf8(bytes).unwrap_or_default()
            }
            _ => return false,
        };
        relay_answer_ok(status, &body)
    }

    /// Probes the relay when a probe is due; `false` when it failed.
    async fn probe_if_due(&self, flow: &Flow) -> bool {
        let due = lock(&flow.probed_at).is_none_or(|at| at.elapsed() >= PROBE_INTERVAL);
        if !due {
            return true;
        }
        let healthy = self.relay_healthy(flow).await;
        if healthy {
            *lock(&flow.probed_at) = Some(Instant::now());
            flow.relay_failures.store(0, Ordering::Relaxed);
        }
        healthy
    }

    #[cfg(test)]
    pub(crate) fn set_gate(&self, gate: Option<Arc<ExchangeGate>>) {
        *lock(&self.gate) = gate;
    }

    #[cfg(test)]
    pub(crate) fn set_probe_hook(&self, hook: Option<Arc<ProbeHook>>) {
        *lock(&self.probe_hook) = hook;
    }

    /// Sets the running flow's count of relay failures in a row.
    #[cfg(test)]
    pub(crate) fn set_relay_failures(&self, failures: u32) {
        if let Some(flow) = lock(&self.pending).as_ref() {
            flow.relay_failures.store(failures, Ordering::Relaxed);
        }
    }

    fn new_chain(&self) -> u64 {
        self.next_chain.fetch_add(1, Ordering::Relaxed)
    }

    /// A new flow of `chain` on relay `relay_index`. Needs the core's runtime context (the
    /// relay listener spawns there).
    fn build(
        &self,
        spec: &FlowSpec,
        typed_posts: bool,
        relay_index: usize,
        chain: u64,
    ) -> Result<Arc<Flow>, CoreError> {
        let relay = self
            .relays
            .get(relay_index)
            .ok_or_else(|| CoreError::internal("no auth relay at that position"))?;
        let nonce = new_nonce();
        let flow =
            PubkyGrantAuthFlow::builder(&capabilities(typed_posts)?, spec.kind()?, client_id()?)
                .relay(relay.clone())
                .client(self.client.clone())
                .x_callback(spec.x_callback(&nonce))
                .start()?;
        let state = flow
            .save_local()
            .ok_or_else(|| CoreError::internal("sign-in flow has no exportable key"))?;
        let saved = save_flow(state, &nonce, spec, relay_index, now_secs(), typed_posts)?;
        let loaded = load_flow(&saved)?;
        let request = AuthRequest::new(flow.authorization_url().to_string(), nonce, spec, saved);
        Ok(Arc::new(Flow::new(chain, flow, request, &loaded)))
    }

    /// Drops a parked result nobody collected, revoking its grant.
    fn revoke_parked(&self) {
        let parked = lock(&self.finished).take();
        if let Some(old) = parked {
            self.revoke(old.session, Some(old.result.secret));
        }
    }

    /// Starts a new sign-in on the first relay, replacing a running one. Needs the core's
    /// runtime context.
    pub(crate) fn start(
        &self,
        spec: FlowSpec,
        typed_posts: bool,
    ) -> Result<Arc<AuthRequest>, CoreError> {
        let flow = self.build(&spec, typed_posts, 0, self.new_chain())?;
        let request = Arc::clone(&flow.request);
        *lock(&self.pending) = Some(flow);
        self.revoke_parked();
        Ok(request)
    }

    /// Picks a saved flow up again. Resuming the running flow, or while its result waits to
    /// be collected, changes nothing. Needs the core's runtime context.
    pub(crate) fn resume(&self, state: Arc<SecretValue>) -> Result<Arc<AuthRequest>, CoreError> {
        let loaded = load_flow(&state)?;
        if flow_expired(loaded.started_at, now_secs()) {
            return Err(CoreError::auth(
                "the sign-in request expired; start a new one",
            ));
        }
        let mut slot = lock(&self.pending);
        if let Some(current) = slot.as_ref()
            && current.request.pending_state().as_str() == state.as_str()
        {
            return Ok(Arc::clone(&current.request));
        }
        let request = AuthRequest::new(
            loaded.flow.authorization_url.clone(),
            loaded.nonce.clone(),
            &loaded.spec,
            Arc::clone(&state),
        );
        if lock(&self.finished).is_some() {
            return Ok(request);
        }
        let flow = PubkyGrantAuthFlow::restore(loaded.flow.clone(), self.client.clone())?;
        *slot = Some(Arc::new(Flow::new(
            self.new_chain(),
            flow,
            Arc::clone(&request),
            &loaded,
        )));
        Ok(request)
    }

    /// The running flow's request, if any.
    pub(crate) fn current(&self) -> Option<Arc<AuthRequest>> {
        lock(&self.pending)
            .as_ref()
            .map(|flow| Arc::clone(&flow.request))
    }

    pub(crate) fn has_pending(&self) -> bool {
        lock(&self.pending).is_some() || lock(&self.finished).is_some()
    }

    /// Stops the running flow. A result already parked stays for the next wait or poll.
    pub(crate) fn cancel(&self) {
        lock(&self.pending).take();
    }

    fn clear_if_current(&self, flow: &Arc<Flow>) {
        let mut slot = lock(&self.pending);
        if slot
            .as_ref()
            .is_some_and(|current| Arc::ptr_eq(current, flow))
        {
            *slot = None;
        }
    }

    /// The same flow on a fresh relay listener, unless it stopped being current.
    fn restart(
        &self,
        flow: &Arc<Flow>,
        relay_failures: u32,
        unclear: bool,
    ) -> Result<Arc<Flow>, CoreError> {
        let mut slot = lock(&self.pending);
        if !slot
            .as_ref()
            .is_some_and(|current| Arc::ptr_eq(current, flow))
        {
            return Err(CoreError::Cancelled);
        }
        let loaded = load_flow(&flow.request.pending_state())?;
        let listener = PubkyGrantAuthFlow::restore(loaded.flow.clone(), self.client.clone())?;
        let mut fresh = Flow::new(flow.chain, listener, Arc::clone(&flow.request), &loaded);
        fresh.relay_failures = AtomicU32::new(relay_failures);
        fresh.unclear_restarts = flow.unclear_restarts + u32::from(unclear);
        let fresh = Arc::new(fresh);
        *slot = Some(Arc::clone(&fresh));
        Ok(fresh)
    }

    /// After a relay failure: wait and look again, restart a listener that gave up, or move
    /// the chain to the next relay, or give up when every relay failed.
    ///
    /// `listener_alive`: the failure was a probe, the listener itself still runs. It may have
    /// taken an approval off the relay (the SDK acknowledges it on receipt, so the relay no
    /// longer has it): such a listener is never dropped without one last look.
    async fn relay_failed(
        &self,
        flow: &Arc<Flow>,
        listener_alive: bool,
    ) -> Result<Step, CoreError> {
        let failures = if !listener_alive && flow.listening_since.elapsed() >= RELAY_HEALTHY_AFTER {
            1
        } else {
            flow.relay_failures.load(Ordering::Relaxed) + 1
        };
        if failures < RELAY_FAILURES_BEFORE_SWITCH {
            let backoff = Some(backoff(failures));
            if listener_alive {
                flow.relay_failures.store(failures, Ordering::Relaxed);
                return Ok(Step::Waiting {
                    next: Arc::clone(flow),
                    backoff,
                });
            }
            let next = self.restart(flow, failures, false)?;
            return Ok(Step::Waiting { next, backoff });
        }
        if listener_alive {
            match flow.flow.try_poll_once().await {
                Ok(Some(session)) => return self.conclude(flow, session).await,
                Ok(None) => {}
                Err(error) => {
                    let raw = error.to_string();
                    let error = CoreError::from(error);
                    if error_source(&raw, &error, flow.relay_base.as_deref())
                        == ErrorSource::Exchange
                    {
                        self.clear_if_current(flow);
                        return Err(after_approval(error));
                    }
                }
            }
        }
        let next_index = flow.relay_index + 1;
        if next_index >= self.relays.len() {
            self.clear_if_current(flow);
            let tried: Vec<&str> = self.relays.iter().map(Url::as_str).collect();
            return Err(CoreError::Network {
                reason: format!(
                    "the sign-in relay is unreachable (tried {})",
                    tried.join(", ")
                ),
            });
        }
        let mut slot = lock(&self.pending);
        if !slot
            .as_ref()
            .is_some_and(|current| Arc::ptr_eq(current, flow))
        {
            return Err(CoreError::Cancelled);
        }
        let next = self.build(&flow.spec, flow.typed_posts, next_index, flow.chain)?;
        *slot = Some(Arc::clone(&next));
        Ok(Step::Switched { next })
    }

    /// The listener delivered an approval: exchange it and park the result.
    async fn conclude(&self, flow: &Arc<Flow>, session: PubkySession) -> Result<Step, CoreError> {
        #[cfg(test)]
        {
            let gate = lock(&self.gate).clone();
            if let Some(gate) = gate {
                gate.reached.notify_one();
                gate.release.notified().await;
            }
        }
        let result = match signed_in(&session).await {
            Ok(result) => result,
            Err(error) => {
                self.clear_if_current(flow);
                self.revoke(session, None);
                return Err(error);
            }
        };
        self.park(flow, session, result)
    }

    /// One look at `flow`. Runs in a task that is never aborted (see `poll_detached`): once
    /// the relay delivered the approval (the SDK acknowledges it at once), the exchange must
    /// finish even if the caller goes away, or the approval is lost.
    async fn poll(&self, flow: &Arc<Flow>) -> Result<Step, CoreError> {
        let _turn = flow.poll_turn.lock().await;
        let current = lock(&self.pending).clone();
        match current {
            Some(current) if Arc::ptr_eq(&current, flow) => {}
            // A restart (same link) or a relay switch (new link) of this sign-in replaced it.
            Some(current) if current.chain == flow.chain => {
                return Ok(if Arc::ptr_eq(&current.request, &flow.request) {
                    Step::Waiting {
                        next: current,
                        backoff: None,
                    }
                } else {
                    Step::Switched { next: current }
                });
            }
            _ => {
                let parked = lock(&self.finished)
                    .as_ref()
                    .is_some_and(|done| done.chain == flow.chain);
                return if parked {
                    Ok(Step::Done)
                } else {
                    Err(CoreError::Cancelled)
                };
            }
        }
        if flow_expired(flow.started_at, now_secs()) {
            self.clear_if_current(flow);
            return Err(CoreError::auth(
                "the sign-in request expired; start a new one",
            ));
        }
        match flow.flow.try_poll_once().await {
            Ok(None) => {
                if self.probe_if_due(flow).await {
                    Ok(Step::Waiting {
                        next: Arc::clone(flow),
                        backoff: None,
                    })
                } else {
                    self.relay_failed(flow, true).await
                }
            }
            Ok(Some(session)) => self.conclude(flow, session).await,
            Err(error) => {
                let raw = error.to_string();
                let error = CoreError::from(error);
                match error_source(&raw, &error, flow.relay_base.as_deref()) {
                    ErrorSource::Relay => self.relay_failed(flow, false).await,
                    ErrorSource::NoUrl { retryable } => {
                        if !self.relay_healthy(flow).await {
                            self.relay_failed(flow, false).await
                        } else if retryable && flow.unclear_restarts < MAX_UNCLEAR_RESTARTS {
                            let failures = flow.relay_failures.load(Ordering::Relaxed);
                            let next = self.restart(flow, failures, true)?;
                            Ok(Step::Waiting {
                                next,
                                backoff: Some(BACKOFF_BASE),
                            })
                        } else {
                            self.clear_if_current(flow);
                            Err(after_approval(error))
                        }
                    }
                    ErrorSource::Exchange => {
                        self.clear_if_current(flow);
                        Err(after_approval(error))
                    }
                }
            }
        }
    }

    /// Parks a result for the next wait or poll. A result of a sign-in the user replaced with
    /// a new one is revoked instead: the app is not waiting for it any more.
    fn park(
        &self,
        flow: &Arc<Flow>,
        session: PubkySession,
        result: SignedIn,
    ) -> Result<Step, CoreError> {
        let mut slot = lock(&self.pending);
        let current_chain = slot.as_ref().map(|current| current.chain);
        match current_chain {
            Some(chain) if chain != flow.chain => {
                drop(slot);
                self.revoke(session, Some(result.secret));
                return Err(CoreError::Cancelled);
            }
            Some(_) => *slot = None,
            None => {}
        }
        let done = Finished {
            chain: flow.chain,
            session,
            result,
        };
        let older = lock(&self.finished).replace(done);
        if let Some(older) = older {
            self.revoke(older.session, Some(older.result.secret));
        }
        Ok(Step::Done)
    }

    /// `poll` in a task that is never aborted.
    async fn poll_detached(self: Arc<Self>, flow: Arc<Flow>) -> Result<Step, CoreError> {
        tokio::spawn(async move { self.poll(&flow).await })
            .await
            .unwrap_or_else(|_| Err(CoreError::internal("the sign-in task panicked")))
    }

    fn take_finished(&self) -> Option<Box<Finished>> {
        lock(&self.finished).take().map(Box::new)
    }

    /// A parked result, else the running flow.
    fn entry(&self) -> Result<Entry, CoreError> {
        if let Some(done) = self.take_finished() {
            return Ok(Entry::Finished(done));
        }
        if let Some(flow) = lock(&self.pending).clone() {
            return Ok(Entry::Flow(flow));
        }
        // The flow may have finished between the two looks.
        self.take_finished()
            .map(Entry::Finished)
            .ok_or_else(|| CoreError::auth("no sign-in is running"))
    }

    fn collect(&self) -> Result<Outcome, CoreError> {
        self.take_finished()
            .map(Outcome::Finished)
            .ok_or_else(|| CoreError::internal("sign-in result went missing"))
    }

    /// Waits for the approval, a relay switch or the end of the flow.
    pub(crate) async fn wait(self: Arc<Self>) -> Result<Outcome, CoreError> {
        let mut flow = match self.entry()? {
            Entry::Finished(done) => return Ok(Outcome::Finished(done)),
            Entry::Flow(flow) => flow,
        };
        loop {
            match Arc::clone(&self).poll_detached(Arc::clone(&flow)).await? {
                Step::Done => return self.collect(),
                Step::Switched { next } => {
                    return Ok(Outcome::RelayChanged(Arc::clone(&next.request)));
                }
                Step::Waiting { next, backoff } => {
                    tokio::time::sleep(backoff.unwrap_or(POLL_INTERVAL)).await;
                    flow = next;
                }
            }
        }
    }

    /// One look without waiting.
    pub(crate) async fn poll_once(self: Arc<Self>) -> Result<Outcome, CoreError> {
        let flow = match self.entry()? {
            Entry::Finished(done) => return Ok(Outcome::Finished(done)),
            Entry::Flow(flow) => flow,
        };
        match Arc::clone(&self).poll_detached(flow).await? {
            Step::Done => self.collect(),
            Step::Switched { next } => Ok(Outcome::RelayChanged(Arc::clone(&next.request))),
            Step::Waiting { .. } => Ok(Outcome::Waiting),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn poll_errors_are_attributed_by_url() {
        let relay = Some("http://localhost:4000/inbox");
        let net = || CoreError::Network {
            reason: String::new(),
        };
        let relay_err =
            "HTTP transport error: error sending request for url (http://localhost:4000/inbox/abc)";
        assert_eq!(error_source(relay_err, &net(), relay), ErrorSource::Relay);
        // Whatever the status: an error that names the relay is the relay's.
        let denied = CoreError::Auth {
            reason: String::new(),
        };
        assert_eq!(error_source(relay_err, &denied, relay), ErrorSource::Relay);
        let hs_err = "HTTP transport error: error sending request for url (http://localhost:6286/auth/grant/session)";
        assert_eq!(error_source(hs_err, &net(), relay), ErrorSource::Exchange);
        // A prefix of another host does not count as the relay.
        let near = "error sending request for url (http://localhost:40001/x)";
        assert_eq!(
            error_source(near, &net(), Some("http://localhost:4000")),
            ErrorSource::Exchange
        );
        let server = |status| CoreError::Server {
            status,
            reason: String::new(),
        };
        assert_eq!(
            error_source("Server responded with an error: 503", &server(503), relay),
            ErrorSource::NoUrl { retryable: true }
        );
        assert_eq!(
            error_source("Server responded with an error: 403", &server(403), relay),
            ErrorSource::NoUrl { retryable: false }
        );
    }

    #[test]
    fn only_a_working_relay_answers_the_probe() {
        assert!(relay_answer_ok(404, "Not found"));
        assert!(relay_answer_ok(200, "false"));
        assert!(!relay_answer_ok(404, "<html>404 Not Found</html>"));
        assert!(!relay_answer_ok(403, "Forbidden"));
        assert!(!relay_answer_ok(451, ""));
        assert!(!relay_answer_ok(502, "Bad Gateway"));
        assert!(!relay_answer_ok(429, ""));
    }

    #[test]
    fn errors_after_approval_say_approve_again() {
        let err = after_approval(CoreError::Network {
            reason: "timeout".into(),
        });
        assert!(
            matches!(&err, CoreError::Network { reason } if reason.contains("approve again")),
            "{err:?}"
        );
        assert!(matches!(
            after_approval(CoreError::Cancelled),
            CoreError::Cancelled
        ));
    }

    fn offline_sign_ins(runtime: &tokio::runtime::Runtime, relays: &[&str]) -> Arc<SignIns> {
        let _context = runtime.enter();
        let mut config = crate::config::default_core_config();
        config.dht_enabled = false;
        config.pkarr_relays = vec!["http://127.0.0.1:9".into()];
        config.auth_relay_urls = relays.iter().map(|r| (*r).to_string()).collect();
        let valid = config.validate().unwrap();
        let client = crate::config::build_client(&valid).unwrap();
        Arc::new(SignIns::new(client, valid.auth_relay_urls).unwrap())
    }

    #[test]
    fn a_poll_racing_a_listener_restart_keeps_waiting() {
        let runtime = tokio::runtime::Runtime::new().unwrap();
        let sign_ins = offline_sign_ins(&runtime, &["http://127.0.0.1:9/inbox"]);
        let _context = runtime.enter();
        sign_ins.start(FlowSpec::SignIn, false).unwrap();
        let old = lock(&sign_ins.pending).clone().unwrap();
        // What a waiting `await_sign_in` does after a relay failure.
        let fresh = sign_ins.restart(&old, 1, false).unwrap();
        // A poll that still holds the old listener is told to keep waiting on the new one.
        match runtime.block_on(sign_ins.poll(&old)) {
            Ok(Step::Waiting {
                next,
                backoff: None,
            }) => assert!(Arc::ptr_eq(&next, &fresh)),
            _ => panic!("a stale poll of the same sign-in must keep waiting"),
        }
        assert!(matches!(
            runtime.block_on(Arc::clone(&sign_ins).poll_once()),
            Ok(Outcome::Waiting)
        ));
        // A cancelled sign-in is reported as cancelled.
        sign_ins.cancel();
        assert!(matches!(
            runtime.block_on(sign_ins.poll(&fresh)),
            Err(CoreError::Cancelled)
        ));
    }

    #[test]
    fn a_poll_of_a_switched_sign_in_reports_the_switch() {
        let runtime = tokio::runtime::Runtime::new().unwrap();
        let sign_ins = offline_sign_ins(
            &runtime,
            &["http://127.0.0.1:9/inbox", "http://127.0.0.1:7/inbox"],
        );
        let _context = runtime.enter();
        sign_ins.start(FlowSpec::SignIn, false).unwrap();
        let old = lock(&sign_ins.pending).clone().unwrap();
        let worn = sign_ins
            .restart(&old, RELAY_FAILURES_BEFORE_SWITCH - 1, false)
            .unwrap();
        let switched = match runtime.block_on(sign_ins.relay_failed(&worn, false)) {
            Ok(Step::Switched { next }) => next,
            _ => panic!("the fourth failure moves to the next relay"),
        };
        assert_eq!(switched.relay_index, 1);
        assert_eq!(switched.chain, old.chain);
        match runtime.block_on(sign_ins.poll(&old)) {
            Ok(Step::Switched { next }) => assert!(Arc::ptr_eq(&next, &switched)),
            _ => panic!("a stale poll learns about the switch"),
        }
    }

    /// The query keys of a sign-in link, each with its value decoded once.
    fn link_params(link: &str) -> Vec<(String, String)> {
        Url::parse(link)
            .unwrap()
            .query_pairs()
            .map(|(k, v)| (k.into_owned(), v.into_owned()))
            .collect()
    }

    #[test]
    fn a_passport_sign_in_has_no_return_links_on_every_relay() {
        let runtime = tokio::runtime::Runtime::new().unwrap();
        let sign_ins = offline_sign_ins(
            &runtime,
            &[
                "https://relay.example/inbox",
                "https://relay2.example/inbox",
            ],
        );
        let _context = runtime.enter();
        let ring = sign_ins.start(FlowSpec::SignIn, false).unwrap();
        assert!(!ring.for_passport());
        let ring_keys: Vec<String> = link_params(&ring.authorization_url())
            .into_iter()
            .map(|(k, _)| k)
            .collect();
        assert!(
            ring_keys.contains(&"x-success".to_string()),
            "{ring_keys:?}"
        );

        let passport = sign_ins.start(FlowSpec::PassportSignIn, false).unwrap();
        assert!(passport.for_passport());
        assert_eq!(passport.flow_type(), crate::auth::AuthFlowType::SignIn);
        let link = passport.authorization_url();
        assert!(link.starts_with("pubkyauth://signin_grant?"), "{link}");
        let params = link_params(&link);
        let keys: Vec<&str> = params.iter().map(|(k, _)| k.as_str()).collect();
        // Passport refuses return links that are not HTTPS, and any parameter it does not know.
        for refused in ["x-success", "x-error", "x-cancel", "callback"] {
            assert!(!keys.contains(&refused), "{refused} in {keys:?}");
        }
        let known = [
            "relay", "secret", "caps", "x-source", "cid", "cpk", "af", "epk", "spk",
        ];
        assert!(keys.iter().all(|k| known.contains(k)), "{keys:?}");
        for needed in ["relay", "secret", "caps", "cid", "cpk"] {
            assert!(keys.contains(&needed), "{needed} missing in {keys:?}");
        }
        assert_eq!(value_of(&link, "x-source"), "Pubky Maps");
        assert_eq!(value_of(&link, "cid"), crate::auth::CLIENT_ID);
        assert!(value_of(&link, "relay").starts_with("https://relay.example/inbox"));

        // Moved to the next relay, it is still Passport's, with a new link of the same kind.
        let old = lock(&sign_ins.pending).clone().unwrap();
        let worn = sign_ins
            .restart(&old, RELAY_FAILURES_BEFORE_SWITCH - 1, false)
            .unwrap();
        let switched = match runtime.block_on(sign_ins.relay_failed(&worn, false)) {
            Ok(Step::Switched { next }) => next,
            _ => panic!("the fourth failure moves to the next relay"),
        };
        assert!(switched.request.for_passport());
        let moved = switched.request.authorization_url();
        assert!(!moved.contains("x-success"), "{moved}");
        assert!(value_of(&moved, "relay").starts_with("https://relay2.example/inbox"));

        // Picked up again after a process kill, it is still Passport's.
        let state = switched.request.pending_state();
        sign_ins.cancel();
        assert!(sign_ins.resume(state).unwrap().for_passport());
    }

    fn value_of(link: &str, key: &str) -> String {
        link_params(link)
            .into_iter()
            .find(|(k, _)| k == key)
            .map(|(_, v)| v)
            .unwrap()
    }

    #[test]
    fn backoff_doubles_up_to_the_cap() {
        assert_eq!(backoff(1), BACKOFF_BASE);
        assert_eq!(backoff(2), BACKOFF_BASE * 2);
        assert_eq!(backoff(3), BACKOFF_BASE * 4);
        assert!(backoff(30) <= MAX_BACKOFF);
    }

    #[tokio::test]
    async fn relay_probe_rejects_oversized_404_and_skips_body_on_200() {
        use tokio::io::{AsyncReadExt, AsyncWriteExt};

        async fn start_probe_server(
            response_head: &'static str,
            body_bytes: usize,
            stall_after_head: bool,
        ) -> String {
            let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
            let address = listener.local_addr().unwrap();
            tokio::spawn(async move {
                while let Ok((mut socket, _)) = listener.accept().await {
                    tokio::spawn(async move {
                        let mut buf = vec![0_u8; 4096];
                        let _ = socket.read(&mut buf).await;
                        let _ = socket.write_all(response_head.as_bytes()).await;
                        if stall_after_head {
                            tokio::time::sleep(Duration::from_secs(2)).await;
                        } else if body_bytes > 0 {
                            let chunk = vec![b' '; 8192];
                            let mut sent = 0;
                            while sent < body_bytes {
                                let n = (body_bytes - sent).min(chunk.len());
                                if socket.write_all(&chunk[..n]).await.is_err() {
                                    break;
                                }
                                sent += n;
                            }
                        }
                        let _ = socket.shutdown().await;
                    });
                }
            });
            format!("http://{address}/inbox")
        }

        // 1. A 404 padded past MAX_RELAY_PROBE_BYTES with spaces after "Not found" must be
        //    rejected instead of buffering unbounded whitespace.
        let padded_head = "HTTP/1.1 404 Not Found\r\nContent-Length: 65545\r\n\r\nNot found";
        let padded_relay = start_probe_server(padded_head, 65536, false).await;
        let mut config = crate::config::default_core_config();
        config.dht_enabled = false;
        config.pkarr_relays = vec!["http://127.0.0.1:9".into()];
        config.auth_relay_urls = vec![padded_relay.clone()];
        let client = crate::config::build_client(&config.validate().unwrap()).unwrap();
        let sign_ins =
            SignIns::new(client.clone(), vec![Url::parse(&padded_relay).unwrap()]).unwrap();
        let _flow = sign_ins.start(FlowSpec::SignIn, false).unwrap();
        let flow = lock(&sign_ins.pending).clone().unwrap();
        assert!(
            !sign_ins.relay_healthy(&flow).await,
            "oversized 404 probe response must not pass"
        );

        // 2. A chunked 404 without Content-Length streaming past MAX_RELAY_PROBE_BYTES is
        //    rejected as soon as the cap is crossed.
        let chunked_head = "HTTP/1.1 404 Not Found\r\nTransfer-Encoding: chunked\r\n\r\n9\r\nNot found\r\n2000\r\n";
        let chunked_relay = start_probe_server(chunked_head, 8192, false).await;
        let sign_ins_chunked =
            SignIns::new(client.clone(), vec![Url::parse(&chunked_relay).unwrap()]).unwrap();
        let _flow_chunked = sign_ins_chunked.start(FlowSpec::SignIn, false).unwrap();
        let flow_chunked = lock(&sign_ins_chunked.pending).clone().unwrap();
        assert!(
            !sign_ins_chunked.relay_healthy(&flow_chunked).await,
            "chunked oversized 404 probe response must not pass"
        );

        // 3. A valid small 404 "Not found" still passes.
        let ok_404_relay = start_probe_server(
            "HTTP/1.1 404 Not Found\r\nContent-Length: 9\r\n\r\nNot found",
            0,
            false,
        )
        .await;
        let sign_ins_ok =
            SignIns::new(client.clone(), vec![Url::parse(&ok_404_relay).unwrap()]).unwrap();
        let _flow_ok = sign_ins_ok.start(FlowSpec::SignIn, false).unwrap();
        let flow_ok = lock(&sign_ins_ok.pending).clone().unwrap();
        assert!(sign_ins_ok.relay_healthy(&flow_ok).await);

        // 4. A 200 OK returns healthy immediately without waiting for or reading a stalled body.
        let stalled_200 = start_probe_server(
            "HTTP/1.1 200 OK\r\nContent-Length: 1048576\r\n\r\n",
            0,
            true,
        )
        .await;
        let sign_ins_200 =
            SignIns::new(client.clone(), vec![Url::parse(&stalled_200).unwrap()]).unwrap();
        let _flow_200 = sign_ins_200.start(FlowSpec::SignIn, false).unwrap();
        let flow_200 = lock(&sign_ins_200.pending).clone().unwrap();
        let started = Instant::now();
        assert!(sign_ins_200.relay_healthy(&flow_200).await);
        assert!(
            started.elapsed() < Duration::from_millis(250),
            "200 probe should not wait for body: {:?}",
            started.elapsed()
        );

        // 5. A 502 returns unhealthy immediately without reading a stalled body.
        let stalled_502 = start_probe_server(
            "HTTP/1.1 502 Bad Gateway\r\nContent-Length: 1048576\r\n\r\n",
            0,
            true,
        )
        .await;
        let sign_ins_502 = SignIns::new(client, vec![Url::parse(&stalled_502).unwrap()]).unwrap();
        let _flow_502 = sign_ins_502.start(FlowSpec::SignIn, false).unwrap();
        let flow_502 = lock(&sign_ins_502.pending).clone().unwrap();
        let started = Instant::now();
        assert!(!sign_ins_502.relay_healthy(&flow_502).await);
        assert!(
            started.elapsed() < Duration::from_millis(250),
            "502 probe should not wait for body: {:?}",
            started.elapsed()
        );
    }
}
