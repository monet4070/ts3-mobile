use super::*;
use crate::models::{TextTarget, MAX_POKE_BYTES, MAX_TEXT_INPUT_BYTES};
use std::sync::Mutex as SyncMutex;
use tokio::sync::{OwnedSemaphorePermit, Semaphore};
use tokio::time::{timeout_at, Instant};
use ts3_wire::{CommandRow, ParsedCommand};

type Reply = (TextSendOutcome, Vec<CommandRow>);

struct PendingCommand {
    // Only receipt of the terminal reply or teardown releases this permit.
    return_code: String,
    identity_query: bool,
    _turn: OwnedSemaphorePermit,
    rows: Vec<CommandRow>,
    reply: oneshot::Sender<Reply>,
}

#[derive(Default)]
struct ReplyState {
    last_code: u32,
    echoes_codes: bool,
    pending: Option<PendingCommand>,
}

pub(super) struct CommandTurn {
    available: Arc<Semaphore>,
    state: SyncMutex<ReplyState>,
}

impl CommandTurn {
    pub(super) fn new() -> Self {
        Self {
            available: Arc::new(Semaphore::new(1)),
            state: SyncMutex::new(ReplyState::default()),
        }
    }

    pub(super) fn close(&self) {
        self.available.close();
        self.state.lock().unwrap().pending.take();
    }

    pub(super) fn receive(&self, cmd: &mut ParsedCommand) -> bool {
        if let Some((id, return_code)) = cmd.terminal_result() {
            let mut state = self.state.lock().unwrap();
            if let Some(current) = state.pending.as_ref() {
                match return_code {
                    Some(code) if code == current.return_code => state.echoes_codes = true,
                    // Some legacy peers omit codes. Never downgrade a peer that echoes them.
                    None if !state.echoes_codes => {}
                    _ => return true,
                }
                let pending = state.pending.take().unwrap();
                let outcome = if id == 0 {
                    TextSendOutcome::Accepted
                } else {
                    TextSendOutcome::Rejected {
                        error_code: Some(id),
                    }
                };
                // A timed-out or cancelled caller has already dropped its receiver.
                let _ = pending.reply.send((outcome, pending.rows));
            }
            return true;
        }
        if matches!(
            cmd.name.as_str(),
            "" | "channelinfo" | "clientinfo" | "whoami"
        ) {
            if let Some(pending) = self.state.lock().unwrap().pending.as_mut() {
                if pending.reply.is_closed()
                    || (!cmd.name.is_empty() && (cmd.name == "whoami") != pending.identity_query)
                {
                    return true;
                }
                // A query row may omit the code even when its terminal echoes it. Keep
                // a second identity row only to reject ambiguous whoami replies.
                let limit = if pending.identity_query { 2 } else { 1 };
                let remaining = limit - pending.rows.len();
                let matching = cmd.rows.drain(..).filter(|row| {
                    row.get("return_code")
                        .is_none_or(|code| code == pending.return_code)
                });
                pending.rows.extend(matching.take(remaining));
                return true;
            }
        }
        false
    }
}

enum Target {
    Session,
    Channel((i32, u64)),
    Participant(i32, String),
}

impl Target {
    fn participant(store: &SessionSnapshotStore, id: i32, expected: Option<&str>) -> Option<Self> {
        let uid = store.participant_uid(id)?;
        if expected.is_some_and(|value| value != uid) {
            return None;
        }
        Some(Self::Participant(id, uid.to_owned()))
    }

    fn matches(&self, store: &SessionSnapshotStore) -> bool {
        match self {
            Self::Session => true,
            Self::Channel(visit) => store.channel_visit() == Some(*visit),
            Self::Participant(id, uid) => store.participant_uid(*id) == Some(uid.as_str()),
        }
    }
}

fn not_sent(reason: TextNotSentReason) -> Reply {
    (TextSendOutcome::NotSent { reason }, Vec::new())
}

pub(super) async fn execute_turn_command(
    session: &ActiveSession,
    command: OutgoingCommand,
    timeout: Duration,
) -> Reply {
    execute(session, command, timeout, Target::Session).await
}

pub(super) async fn execute_for_participant(
    session: &ActiveSession,
    command: OutgoingCommand,
    timeout: Duration,
    id: i32,
    expected_uid: Option<&str>,
) -> Reply {
    let context = Target::participant(&*session.snapshot_store.lock().await, id, expected_uid);
    let Some(context) = context else {
        return not_sent(TextNotSentReason::SessionChanged);
    };
    execute(session, command, timeout, context).await
}

async fn wait_session_stopped(session: &ActiveSession) {
    let mut stopped = session.stopped.subscribe();
    let _ = stopped.wait_for(|closed| *closed).await;
}

async fn execute(
    session: &ActiveSession,
    command: OutgoingCommand,
    timeout: Duration,
    target: Target,
) -> Reply {
    use TextNotSentReason::{Busy, SessionChanged};
    let deadline = Instant::now() + timeout;
    let turn = tokio::select! {
        biased;
        _ = wait_session_stopped(session) => return not_sent(SessionChanged),
        result = timeout_at(deadline, session.commands.available.clone().acquire_owned()) => {
            match result {
                Ok(Ok(permit)) => permit,
                Ok(Err(_)) => return not_sent(SessionChanged),
                Err(_) => return not_sent(Busy),
            }
        }
    };

    let (reply, rx) = oneshot::channel();
    {
        let store = tokio::select! {
            biased;
            _ = wait_session_stopped(session) => return not_sent(SessionChanged),
            result = timeout_at(deadline, session.snapshot_store.lock()) => {
                match result {
                    Ok(store) => store,
                    Err(_) => return not_sent(Busy),
                }
            }
        };
        let mut state = session.commands.state.lock().unwrap();
        if !session.is_active() || !target.matches(&store) {
            return not_sent(SessionChanged);
        }
        let remaining = deadline.saturating_duration_since(Instant::now());
        if remaining.is_zero() {
            return not_sent(Busy);
        }
        // No suspension between the last context check, transport admission and registration.
        // The server needs return_code to send a terminal result even on success.
        state.last_code = state.last_code.wrapping_add(1).max(1);
        let return_code = state.last_code.to_string();
        let identity_query = command.name() == "whoami";
        let command = command.param("return_code", &return_code);
        match session.transport.try_submit_command(command, remaining) {
            Ok(()) => {
                state.pending = Some(PendingCommand {
                    return_code,
                    identity_query,
                    _turn: turn,
                    rows: Vec::new(),
                    reply,
                })
            }
            Err(WireError::Closed) => return not_sent(SessionChanged),
            Err(_) => return not_sent(Busy),
        }
    }

    tokio::select! {
        biased;
        _ = wait_session_stopped(session) => (TextSendOutcome::Unknown, Vec::new()),
        result = timeout_at(deadline, rx) => match result {
            Ok(Ok(result)) => result,
            _ => (TextSendOutcome::Unknown, Vec::new()),
        },
    }
}

impl Ts3SessionClient {
    pub async fn send_text_message(
        &self,
        target: TextTarget,
        body: &str,
        timeout: Duration,
    ) -> TextSendOutcome {
        if body.is_empty() || body.len() > MAX_TEXT_INPUT_BYTES {
            return not_sent(TextNotSentReason::InvalidInput).0;
        }
        let Some(session) = self.active_session().await else {
            return not_sent(TextNotSentReason::SessionChanged).0;
        };
        let (cmd, context) = {
            let store = session.snapshot_store.lock().await;
            let cmd = OutgoingCommand::new("sendtextmessage");
            match target {
                TextTarget::Channel => (
                    cmd.param("targetmode", "2"),
                    store.channel_visit().map(Target::Channel),
                ),
                TextTarget::Private {
                    client_id,
                    expected_uid,
                } => (
                    cmd.param("targetmode", "1")
                        .param("target", client_id.to_string()),
                    Target::participant(&store, client_id, expected_uid.as_deref()),
                ),
            }
        };
        let Some(context) = context else {
            return not_sent(TextNotSentReason::SessionChanged).0;
        };
        execute(&session, cmd.param("msg", body), timeout, context)
            .await
            .0
    }

    pub async fn poke_client(
        &self,
        client_id: i32,
        reason: &str,
        timeout: Duration,
    ) -> TextSendOutcome {
        self.poke_client_checked(client_id, None, reason, timeout)
            .await
    }

    pub async fn poke_client_checked(
        &self,
        client_id: i32,
        expected_uid: Option<&str>,
        reason: &str,
        timeout: Duration,
    ) -> TextSendOutcome {
        if client_id <= 0 || reason.len() > MAX_POKE_BYTES {
            return not_sent(TextNotSentReason::InvalidInput).0;
        }
        let Some(session) = self.active_session().await else {
            return not_sent(TextNotSentReason::SessionChanged).0;
        };
        let cmd = OutgoingCommand::new("clientpoke")
            .param("clid", client_id.to_string())
            .param("msg", reason);
        execute_for_participant(&session, cmd, timeout, client_id, expected_uid)
            .await
            .0
    }
}
