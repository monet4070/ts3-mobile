use super::transfers::{accepted, FileOperation};
use crate::{
    files_stream::TransferProgressCallback, is_channel_file_path, ChannelFileEntry,
    ChannelFileFailure as Failure, TextSendOutcome,
};
use rand::RngCore;
use std::path::Path;

const UNCONFIRMED: Failure = Failure::ReplacementUnconfirmed;

struct Paths {
    directory: String,
    target: String,
    staged: String,
    backup: String,
}

impl Paths {
    fn new(target: &str) -> Result<Self, Failure> {
        let (directory, _) = target.rsplit_once('/').ok_or(Failure::InvalidPath)?;
        let mut random = [0; 16];
        rand::rngs::OsRng
            .try_fill_bytes(&mut random)
            .map_err(|_| Failure::Io)?;
        let nonce = u128::from_be_bytes(random);
        let staged = format!("{directory}/.ts3m-upload-{nonce:032x}.tmp");
        let backup = format!("{directory}/.ts3m-backup-{nonce:032x}");
        if !is_channel_file_path(&staged, false)
            || !is_channel_file_path(&backup, false)
            || target == staged
            || target == backup
        {
            return Err(Failure::InvalidPath);
        }
        Ok(Self {
            directory: if directory.is_empty() {
                "/".into()
            } else {
                directory.into()
            },
            target: target.into(),
            staged,
            backup,
        })
    }
}

fn entry<'a>(entries: &'a [ChannelFileEntry], path: &str) -> Option<&'a ChannelFileEntry> {
    let name = path.rsplit('/').next()?;
    entries.iter().find(|e| e.name == name)
}

impl FileOperation {
    async fn rename(&self, from: &str, to: &str) -> TextSendOutcome {
        debug_assert_ne!(from, to);
        self.execute(
            self.command("ftrenamefile")
                .param("oldname", from)
                .param("newname", to),
        )
        .await
    }

    async fn cleanup(&self, path: &str) {
        self.cleanup_file(path).await;
    }

    pub(super) async fn replace(self, target: &str, bytes: &[u8]) -> Result<(), Failure> {
        let paths = self.prepare_replace(target).await?;
        if let Err(err) = self.upload(&paths.staged, bytes).await {
            if err != Failure::AlreadyExists {
                self.cleanup(&paths.staged).await;
            }
            return Err(err);
        }
        self.commit_staged(paths, bytes.len() as u64).await
    }

    pub(super) async fn replace_from_path(
        self,
        target: &str,
        source: &Path,
        size: u64,
        progress: Option<TransferProgressCallback>,
    ) -> Result<(), Failure> {
        let paths = self.prepare_replace(target).await?;
        if let Err(err) = self
            .upload_from_path(&paths.staged, source, size, false, progress)
            .await
        {
            if err != Failure::AlreadyExists {
                self.cleanup(&paths.staged).await;
            }
            return Err(err);
        }
        self.commit_staged(paths, size).await
    }

    async fn prepare_replace(&self, target: &str) -> Result<Paths, Failure> {
        let paths = Paths::new(target)?;
        let entries = self.list(&paths.directory).await?;
        if entry(&entries, target).is_some_and(|e| e.directory)
            || entry(&entries, &paths.staged).is_some()
            || entry(&entries, &paths.backup).is_some()
        {
            return Err(Failure::AlreadyExists);
        }
        // A missing source probes rename permission without moving the user's file.
        match self.rename(&paths.staged, &paths.backup).await {
            TextSendOutcome::Rejected {
                error_code: Some(2052),
            } => Ok(paths),
            TextSendOutcome::Accepted | TextSendOutcome::Unknown => Err(UNCONFIRMED),
            outcome => accepted(outcome).map(|()| paths),
        }
    }

    async fn commit_staged(mut self, paths: Paths, size: u64) -> Result<(), Failure> {
        // Retain the file slot and the original session even if the caller drops its future.
        tokio::spawn(async move {
            let result = self.install(&paths, size).await;
            if result.is_err() {
                self.cleanup(&paths.staged).await;
            }
            result
        })
        .await
        .map_err(|_| UNCONFIRMED)?
    }

    async fn install(&mut self, paths: &Paths, size: u64) -> Result<(), Failure> {
        let entries = self.list(&paths.directory).await?;
        if !entry(&entries, &paths.staged).is_some_and(|e| !e.directory && e.size == size) {
            return Err(Failure::InvalidResponse);
        }
        if entry(&entries, &paths.target).is_some_and(|e| e.directory)
            || entry(&entries, &paths.backup).is_some()
        {
            return Err(Failure::AlreadyExists);
        }
        let backed_up = match self.rename(&paths.target, &paths.backup).await {
            TextSendOutcome::Accepted => true,
            TextSendOutcome::Rejected {
                error_code: Some(2052),
            } => false,
            TextSendOutcome::Unknown => {
                self.restore(paths).await;
                return Err(UNCONFIRMED);
            }
            outcome => return accepted(outcome),
        };

        // TS3 may overwrite during rename. Never move onto an occupied or uncertain path.
        if !self.vacant(paths).await {
            return Err(UNCONFIRMED);
        }
        let installed = self.rename(&paths.staged, &paths.target).await;
        if installed == TextSendOutcome::Accepted {
            if backed_up {
                self.cleanup(&paths.backup).await;
            }
            return Ok(());
        }
        if (backed_up && !self.restore(paths).await) || installed == TextSendOutcome::Unknown {
            return Err(UNCONFIRMED);
        }
        accepted(installed)
    }

    async fn vacant(&self, paths: &Paths) -> bool {
        self.list(&paths.directory)
            .await
            .is_ok_and(|entries| entry(&entries, &paths.target).is_none())
    }

    async fn restore(&mut self, paths: &Paths) -> bool {
        self.extend_for_cleanup();
        self.vacant(paths).await
            && self.rename(&paths.backup, &paths.target).await == TextSendOutcome::Accepted
    }
}
