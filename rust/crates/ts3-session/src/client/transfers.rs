use super::file_replies::Receiver;
use super::*;
use crate::files::{
    is_channel_file_path, map_file_error_code, tcp_download_bytes, tcp_upload_with_status,
    UploadProgress,
};
use crate::files_stream::{
    tcp_download_to_path, tcp_upload_from_path_with_status, TransferProgressCallback,
};
use crate::models::{
    ChannelFileEntry, ChannelFileFailure as Failure, ServerImage, MAX_AVATAR_UPLOAD_BYTES,
    MAX_SERVER_IMAGE_BYTES, MAX_UPLOAD_BYTES,
};
use std::{
    path::Path,
    sync::atomic::{AtomicBool, Ordering},
};
use tokio::{
    fs,
    sync::OwnedMutexGuard,
    time::{timeout, Instant},
};
use ts3_crypto::hash_password;
use zeroize::Zeroizing;

pub(super) const CLEANUP_TIMEOUT: Duration = Duration::from_millis(1500);
const CANCELLED_CLEANUP_TIMEOUT: Duration = Duration::from_secs(1);

pub(super) struct FileOperation {
    session: Arc<ActiveSession>,
    _slot: OwnedMutexGuard<()>,
    channel: i32,
    password: Zeroizing<String>,
    pub(super) budget: Duration,
    deadline: Instant,
}

impl Drop for FileOperation {
    fn drop(&mut self) {
        self.session.file_replies.clear();
    }
}

pub(super) fn accepted(outcome: TextSendOutcome) -> Result<(), Failure> {
    match outcome {
        TextSendOutcome::Accepted => Ok(()),
        TextSendOutcome::Rejected { error_code } => Err(map_file_error_code(error_code)),
        TextSendOutcome::NotSent {
            reason: TextNotSentReason::Busy,
        } => Err(Failure::Busy),
        TextSendOutcome::NotSent { .. } => Err(Failure::SessionChanged),
        TextSendOutcome::Unknown => Err(Failure::TimedOut),
    }
}

impl FileOperation {
    pub(super) fn command(&self, name: &str) -> OutgoingCommand {
        OutgoingCommand::new(name)
            .param("cid", self.channel.to_string())
            .param("cpw", self.password.as_str())
    }

    pub(super) fn remaining(&self) -> Result<Duration, Failure> {
        let left = self.deadline.saturating_duration_since(Instant::now());
        if left.is_zero() {
            Err(Failure::TimedOut)
        } else {
            Ok(left.min(self.budget))
        }
    }

    pub(super) fn extend_for_cleanup(&mut self) {
        self.budget = self.budget.min(CLEANUP_TIMEOUT);
        self.deadline = Instant::now() + self.budget;
    }

    pub(super) async fn execute(&self, cmd: OutgoingCommand) -> TextSendOutcome {
        let Ok(wait) = self.remaining() else {
            return TextSendOutcome::Unknown;
        };
        execute_turn_command(&self.session, cmd, wait).await.0
    }

    pub(super) async fn cleanup_file(&self, path: &str) {
        if !self.session.is_active() {
            return;
        }
        let outcome = execute_turn_command(
            &self.session,
            self.command("ftdeletefile").param("name", path),
            CLEANUP_TIMEOUT,
        )
        .await
        .0;
        if !matches!(
            outcome,
            TextSendOutcome::Accepted
                | TextSendOutcome::Rejected {
                    error_code: Some(2054)
                }
        ) {
            eprintln!("TS3 temporary file cleanup unconfirmed");
        }
    }

    fn next_id(&self) -> Result<u32, Failure> {
        self.session
            .next_ft_id
            .fetch_update(Ordering::Relaxed, Ordering::Relaxed, |id| {
                (id <= 65535).then_some(id + 1)
            })
            .map_err(|_| Failure::SessionChanged)
    }

    async fn bounded<T>(
        &self,
        duration: Duration,
        future: impl std::future::Future<Output = Result<T, Failure>>,
    ) -> Result<T, Failure> {
        let mut stopped = self.session.stopped.subscribe();
        tokio::select! {
            biased;
            _=stopped.wait_for(|closed|*closed)=>Err(Failure::SessionChanged),
            result=timeout(duration,future)=>result.map_err(|_|Failure::TimedOut)?,
        }
    }

    async fn offer<T>(&self, cmd: OutgoingCommand, rx: Receiver<T>) -> Result<T, Failure> {
        let budget = self.remaining()?.min(Duration::from_secs(5));
        self.bounded(budget, async {
            let (_, offer) = tokio::try_join!(
                async { accepted(execute_turn_command(&self.session, cmd, budget).await.0) },
                async { rx.await.map_err(|_| Failure::SessionChanged)? },
            )?;
            Ok(offer)
        })
        .await
    }

    pub(super) async fn list(&self, path: &str) -> Result<Vec<ChannelFileEntry>, Failure> {
        let replies = &self.session.file_replies;
        let rx = replies.listing(self.channel, path)?;
        let cmd = self.command("ftgetfilelist").param("path", path);
        match self.execute(cmd).await {
            TextSendOutcome::Accepted => {
                let wait = self.remaining()?;
                self.bounded(wait, async {
                    rx.await.map_err(|_| Failure::SessionChanged)?
                })
                .await
            }
            TextSendOutcome::Unknown => {
                replies.clear();
                Err(Failure::TimedOut)
            }
            outcome => {
                let empty = replies.reject_list();
                if matches!(
                    outcome,
                    TextSendOutcome::Rejected {
                        error_code: Some(1281)
                    }
                ) {
                    if empty {
                        Ok(Vec::new())
                    } else {
                        Err(Failure::InvalidResponse)
                    }
                } else {
                    accepted(outcome).map(|_| Vec::new())
                }
            }
        }
    }

    async fn download(&self, path: &str, max: u64) -> Result<Vec<u8>, Failure> {
        let id = self.next_id()?;
        let rx = self.session.file_replies.download(id);
        let cmd = self
            .command("ftinitdownload")
            .param("name", path)
            .param("clientftfid", id.to_string())
            .param("seekpos", "0")
            .param("proto", "1");
        let offer = self.offer(cmd, rx).await?;
        let peer = self.session.transport.remote_addr().ip();
        let wait = self.remaining()?;
        self.bounded(wait, tcp_download_bytes(peer, &offer, max, wait))
            .await
    }

    async fn download_to_path(
        &self,
        path: &str,
        destination: &Path,
        max: u64,
        progress: Option<TransferProgressCallback>,
    ) -> Result<(), Failure> {
        let id = self.next_id()?;
        let rx = self.session.file_replies.download(id);
        let cmd = self
            .command("ftinitdownload")
            .param("name", path)
            .param("clientftfid", id.to_string())
            .param("seekpos", "0")
            .param("proto", "1");
        let offer = self.offer(cmd, rx).await?;
        let peer = self.session.transport.remote_addr().ip();
        let wait = self.remaining()?;
        self.bounded(
            wait,
            tcp_download_to_path(peer, &offer, destination, max, wait, progress),
        )
        .await
    }

    pub(super) async fn upload(&self, path: &str, bytes: &[u8]) -> Result<(), Failure> {
        self.upload_with_cleanup(path, bytes, false).await
    }

    pub(super) async fn upload_new(&self, path: &str, bytes: &[u8]) -> Result<(), Failure> {
        self.upload_with_cleanup(path, bytes, true).await
    }

    pub(super) async fn upload_from_path(
        &self,
        remote_path: &str,
        source: &Path,
        size: u64,
        cleanup_on_transfer_error: bool,
        on_progress: Option<TransferProgressCallback>,
    ) -> Result<(), Failure> {
        let id = self.next_id()?;
        let (rx, status) = self.session.file_replies.upload(id);
        let cmd = self
            .command("ftinitupload")
            .param("name", remote_path)
            .param("clientftfid", id.to_string())
            .param("size", size.to_string())
            .param("overwrite", if self.channel == 0 { "1" } else { "0" })
            .param("resume", "0")
            .param("proto", "1");
        let offer = self.offer(cmd, rx).await?;
        let peer = self.session.transport.remote_addr().ip();
        let completion = async { status.await.map_err(|_| Failure::SessionChanged)? };
        let wait = self.remaining()?;
        let mut progress = UploadProgress::default();
        let mut cancelled_cleanup =
            CancelledUploadCleanup::new(self, remote_path, &progress, cleanup_on_transfer_error);
        let res = self
            .bounded(
                wait,
                tcp_upload_from_path_with_status(
                    peer,
                    &offer,
                    source,
                    size,
                    wait,
                    completion,
                    &mut progress,
                    on_progress,
                ),
            )
            .await;
        cancelled_cleanup.disarm();
        if cleanup_on_transfer_error
            && progress.payload_written()
            && !progress.was_rejected()
            && matches!(res, Err(Failure::Io | Failure::InvalidResponse))
        {
            self.cleanup_file(remote_path).await;
        }
        res
    }

    async fn upload_with_cleanup(
        &self,
        path: &str,
        bytes: &[u8],
        cleanup_on_transfer_error: bool,
    ) -> Result<(), Failure> {
        let id = self.next_id()?;
        let (rx, status) = self.session.file_replies.upload(id);
        let cmd = self
            .command("ftinitupload")
            .param("name", path)
            .param("clientftfid", id.to_string())
            .param("size", bytes.len().to_string())
            .param("overwrite", if self.channel == 0 { "1" } else { "0" })
            .param("resume", "0")
            .param("proto", "1");
        let offer = self.offer(cmd, rx).await?;
        let peer = self.session.transport.remote_addr().ip();
        let completion = async { status.await.map_err(|_| Failure::SessionChanged)? };
        let wait = self.remaining()?;
        let mut progress = UploadProgress::default();
        let mut cancelled_cleanup =
            CancelledUploadCleanup::new(self, path, &progress, cleanup_on_transfer_error);
        let res = self
            .bounded(
                wait,
                tcp_upload_with_status(peer, &offer, bytes, wait, completion, &mut progress),
            )
            .await;
        cancelled_cleanup.disarm();
        // An offer alone proves neither ownership nor that a partial file exists.
        // Leave the requested name untouched on server refusal or uncertain completion.
        if cleanup_on_transfer_error
            && progress.payload_written()
            && !progress.was_rejected()
            && matches!(res, Err(Failure::Io | Failure::InvalidResponse))
        {
            self.cleanup_file(path).await;
        }
        res
    }
}

async fn cleanup_cancelled_new_file(
    session: Arc<ActiveSession>,
    channel: i32,
    password: Zeroizing<String>,
    remote_path: String,
) {
    if !session.is_active() {
        return;
    }
    let cmd = OutgoingCommand::new("ftdeletefile")
        .param("cid", channel.to_string())
        .param("cpw", password.as_str())
        .param("name", &remote_path);
    let outcome = execute_turn_command(&session, cmd, CANCELLED_CLEANUP_TIMEOUT)
        .await
        .0;
    if !matches!(
        outcome,
        TextSendOutcome::Accepted
            | TextSendOutcome::Rejected {
                error_code: Some(2054)
            }
    ) {
        eprintln!("TS3 cancelled upload cleanup unconfirmed");
    }
}

/// Drops with an aborted upload future. When a non-overwrite upload was already writing
/// payload bytes and the server had not rejected it, spawn an independent non-cancellable
/// task with a bounded 1 s `ftdeletefile` cleanup so no half-written remote file remains.
struct CancelledUploadCleanup {
    session: Arc<ActiveSession>,
    channel: i32,
    password: Zeroizing<String>,
    remote_path: String,
    wrote_payload: Arc<AtomicBool>,
    rejected: Arc<AtomicBool>,
    armed: bool,
}

impl CancelledUploadCleanup {
    fn new(
        op: &FileOperation,
        remote_path: &str,
        progress: &UploadProgress,
        enabled: bool,
    ) -> Self {
        Self {
            session: Arc::clone(&op.session),
            channel: op.channel,
            password: Zeroizing::new(op.password.to_string()),
            remote_path: remote_path.to_string(),
            wrote_payload: Arc::clone(&progress.wrote_payload),
            rejected: Arc::clone(&progress.rejected),
            armed: enabled,
        }
    }

    fn disarm(&mut self) {
        self.armed = false;
    }
}

impl Drop for CancelledUploadCleanup {
    fn drop(&mut self) {
        if !self.armed
            || !self.wrote_payload.load(Ordering::Acquire)
            || self.rejected.load(Ordering::Acquire)
            || !self.session.is_active()
        {
            return;
        }
        let session = Arc::clone(&self.session);
        let channel = self.channel;
        let password = self.password.clone();
        let remote_path = self.remote_path.clone();
        let cleanup = async move {
            cleanup_cancelled_new_file(session, channel, password, remote_path).await;
        };
        if let Ok(handle) = tokio::runtime::Handle::try_current() {
            handle.spawn(cleanup);
        } else {
            std::thread::spawn(move || {
                if let Ok(runtime) = tokio::runtime::Builder::new_current_thread()
                    .enable_all()
                    .build()
                {
                    runtime.block_on(cleanup);
                }
            });
        }
    }
}

impl Ts3SessionClient {
    async fn files(
        &self,
        channel: i32,
        password: &str,
        budget: Duration,
    ) -> Result<FileOperation, Failure> {
        let deadline = Instant::now() + budget;
        let session = self.active_session().await.ok_or(Failure::SessionChanged)?;
        let slot = timeout(budget, session.file_slot_lock.clone().lock_owned())
            .await
            .map_err(|_| Failure::Busy)?;
        if !session.is_active() {
            return Err(Failure::SessionChanged);
        }
        let password = Zeroizing::new(if password.is_empty() {
            String::new()
        } else {
            hash_password(password)
        });
        Ok(FileOperation {
            session,
            _slot: slot,
            channel,
            password,
            budget,
            deadline,
        })
    }

    pub async fn list_channel_files(
        &self,
        channel_id: i32,
        path: &str,
        channel_password: &str,
        timeout: Duration,
    ) -> Result<Vec<ChannelFileEntry>, Failure> {
        validate(channel_id, path, true)?;
        self.files(channel_id, channel_password, timeout)
            .await?
            .list(path)
            .await
    }

    pub async fn download_channel_file(
        &self,
        channel_id: i32,
        remote_path: &str,
        channel_password: &str,
        max_bytes: u64,
        timeout: Duration,
    ) -> Result<Vec<u8>, Failure> {
        validate(channel_id, remote_path, false)?;
        self.files(channel_id, channel_password, timeout)
            .await?
            .download(remote_path, max_bytes)
            .await
    }

    /// Streams a channel file directly to `destination_path` using a sibling temporary file
    /// and atomic rename, keeping RAM usage constant regardless of file size.
    #[allow(clippy::too_many_arguments)]
    pub async fn download_channel_file_to_path(
        &self,
        channel_id: i32,
        remote_path: &str,
        channel_password: &str,
        destination_path: &Path,
        max_bytes: u64,
        timeout: Duration,
        progress: Option<TransferProgressCallback>,
    ) -> Result<(), Failure> {
        validate(channel_id, remote_path, false)?;
        if destination_path.as_os_str().is_empty() || destination_path.file_name().is_none() {
            return Err(Failure::InvalidPath);
        }
        self.files(channel_id, channel_password, timeout)
            .await?
            .download_to_path(remote_path, destination_path, max_bytes, progress)
            .await
    }

    pub async fn download_server_image(
        &self,
        image: &ServerImage,
        timeout: Duration,
    ) -> Result<Vec<u8>, Failure> {
        let bytes = self
            .files(0, "", timeout)
            .await?
            .download(&image.remote_path(), MAX_SERVER_IMAGE_BYTES)
            .await?;
        if bytes.is_empty() || !image.matches_version(&bytes) {
            return Err(Failure::InvalidResponse);
        }
        Ok(bytes)
    }

    pub async fn upload_channel_file(
        &self,
        channel_id: i32,
        remote_path: &str,
        channel_password: &str,
        bytes: &[u8],
        overwrite: bool,
        timeout: Duration,
    ) -> Result<(), Failure> {
        validate(channel_id, remote_path, false)?;
        if bytes.len() as u64 > MAX_UPLOAD_BYTES {
            return Err(Failure::TooLarge);
        }
        let files = self.files(channel_id, channel_password, timeout).await?;
        if overwrite {
            files.replace(remote_path, bytes).await
        } else {
            files.upload_new(remote_path, bytes).await
        }
    }

    /// Streams a local file directly to the server without buffering the entire file in RAM.
    #[allow(clippy::too_many_arguments)]
    pub async fn upload_channel_file_from_path(
        &self,
        channel_id: i32,
        remote_path: &str,
        channel_password: &str,
        source_path: &Path,
        overwrite: bool,
        timeout: Duration,
        progress: Option<TransferProgressCallback>,
    ) -> Result<(), Failure> {
        validate(channel_id, remote_path, false)?;
        let metadata = fs::metadata(source_path).await.map_err(|_| Failure::Io)?;
        if !metadata.is_file() {
            return Err(Failure::InvalidPath);
        }
        let size = metadata.len();
        if size > MAX_UPLOAD_BYTES {
            return Err(Failure::TooLarge);
        }
        let files = self.files(channel_id, channel_password, timeout).await?;
        if overwrite {
            files
                .replace_from_path(remote_path, source_path, size, progress)
                .await
        } else {
            files
                .upload_from_path(remote_path, source_path, size, true, progress)
                .await
        }
    }

    pub async fn upload_own_avatar(
        &self,
        image_bytes: &[u8],
        timeout: Duration,
    ) -> Result<ServerImage, Failure> {
        if image_bytes.is_empty() || image_bytes.len() > MAX_AVATAR_UPLOAD_BYTES {
            return Err(Failure::TooLarge);
        }
        let files = self.files(0, "", timeout).await?;
        let avatar = ServerImage::avatar_from_bytes(&files.session.own_uid, image_bytes)
            .ok_or(Failure::InvalidResponse)?;
        files.upload(&avatar.remote_path(), image_bytes).await?;
        let ServerImage::Avatar { ref version, .. } = avatar else {
            return Err(Failure::InvalidResponse);
        };
        let cmd = OutgoingCommand::new("clientupdate").param("client_flag_avatar", version);
        accepted(files.execute(cmd).await).map_err(|_| Failure::AvatarUpdateFailed)?;
        Ok(avatar)
    }

    pub async fn clear_own_avatar(&self, timeout: Duration) -> Result<(), Failure> {
        let files = self.files(0, "", timeout).await?;
        let cmd = OutgoingCommand::new("clientupdate").param("client_flag_avatar", "");
        accepted(files.execute(cmd).await).map_err(|_| Failure::AvatarUpdateFailed)
    }

    pub async fn create_channel_directory(
        &self,
        channel_id: i32,
        remote_path: &str,
        channel_password: &str,
        timeout: Duration,
    ) -> Result<(), Failure> {
        validate(channel_id, remote_path, false)?;
        let files = self.files(channel_id, channel_password, timeout).await?;
        accepted(
            files
                .execute(files.command("ftcreatedir").param("dirname", remote_path))
                .await,
        )
    }

    pub async fn delete_channel_file(
        &self,
        channel_id: i32,
        remote_path: &str,
        channel_password: &str,
        timeout: Duration,
    ) -> Result<(), Failure> {
        validate(channel_id, remote_path, false)?;
        let files = self.files(channel_id, channel_password, timeout).await?;
        accepted(
            files
                .execute(files.command("ftdeletefile").param("name", remote_path))
                .await,
        )
    }
}

fn validate(channel: i32, path: &str, root: bool) -> Result<(), Failure> {
    if channel <= 0 || !is_channel_file_path(path, root) {
        Err(Failure::InvalidPath)
    } else {
        Ok(())
    }
}
