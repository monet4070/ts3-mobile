use std::{
    net::{IpAddr, SocketAddr},
    path::{Path, PathBuf},
    sync::{atomic::Ordering, Arc},
    time::Duration,
};

use rand::RngCore;
use tokio::{
    fs::{self, File, OpenOptions},
    io::{AsyncReadExt, AsyncWriteExt},
    net::TcpStream,
};

use crate::{
    files::{
        matches_transfer_peer, DownloadOffer, UploadOffer, UploadProgress, DOWNLOAD_CHUNK_BYTES,
        POST_EOF_STATUS_GRACE, TCP_CONNECT_TIMEOUT,
    },
    models::ChannelFileFailure,
};

/// Callback receiving `(transferred_bytes, total_bytes)` during streaming transfers.
pub type TransferProgressCallback = Arc<dyn Fn(u64, u64) + Send + Sync>;

const PROGRESS_REPORT_STEP_BYTES: u64 = 32 * 1024;

struct TempFileGuard {
    path: Option<PathBuf>,
}

impl TempFileGuard {
    fn new(path: PathBuf) -> Self {
        Self { path: Some(path) }
    }

    fn disarm(&mut self) {
        self.path = None;
    }
}

impl Drop for TempFileGuard {
    fn drop(&mut self) {
        if let Some(path) = self.path.take() {
            let _ = std::fs::remove_file(path);
        }
    }
}

fn staging_path_for(destination: &Path) -> Result<PathBuf, ChannelFileFailure> {
    let parent = destination
        .parent()
        .ok_or(ChannelFileFailure::InvalidPath)?;
    if parent.as_os_str().is_empty() && destination.file_name().is_none() {
        return Err(ChannelFileFailure::InvalidPath);
    }
    if destination.file_name().is_none() {
        return Err(ChannelFileFailure::InvalidPath);
    }
    let mut random = [0u8; 16];
    rand::rngs::OsRng
        .try_fill_bytes(&mut random)
        .map_err(|_| ChannelFileFailure::Io)?;
    let nonce = u128::from_be_bytes(random);
    let dir = if parent.as_os_str().is_empty() {
        Path::new(".")
    } else {
        parent
    };
    Ok(dir.join(format!(".ts3m-dl-{nonce:032x}.part")))
}

fn emit_progress(
    callback: Option<&TransferProgressCallback>,
    transferred: u64,
    total: u64,
    last_reported: &mut u64,
) {
    if let Some(cb) = callback {
        if transferred == total
            || transferred == 0
            || transferred.saturating_sub(*last_reported) >= PROGRESS_REPORT_STEP_BYTES
        {
            *last_reported = transferred;
            cb(transferred, total);
        }
    }
}

/// Streams a TeamSpeak 3 TCP file download directly to a sibling temporary file and
/// atomically renames it to `destination` once all expected bytes are written and synced.
pub(crate) async fn tcp_download_to_path(
    peer: IpAddr,
    offer: &DownloadOffer,
    destination: &Path,
    max_bytes: u64,
    timeout: Duration,
    progress: Option<TransferProgressCallback>,
) -> Result<(), ChannelFileFailure> {
    if !matches_transfer_peer(offer.address.as_deref(), peer) {
        return Err(ChannelFileFailure::InvalidResponse);
    }
    if offer.size > max_bytes {
        return Err(ChannelFileFailure::TooLarge);
    }
    let temp_path = staging_path_for(destination)?;
    let addr = SocketAddr::new(peer, offer.port);

    let fut = async {
        let mut temp_file = OpenOptions::new()
            .write(true)
            .create_new(true)
            .open(&temp_path)
            .await
            .map_err(|_| ChannelFileFailure::Io)?;
        let mut guard = TempFileGuard::new(temp_path.clone());

        let mut stream = tokio::time::timeout(TCP_CONNECT_TIMEOUT, TcpStream::connect(addr))
            .await
            .map_err(|_| ChannelFileFailure::TimedOut)?
            .map_err(|_| ChannelFileFailure::Io)?;

        stream
            .write_all(offer.transfer_key.as_bytes())
            .await
            .map_err(|_| ChannelFileFailure::Io)?;
        stream.flush().await.map_err(|_| ChannelFileFailure::Io)?;

        let total = offer.size;
        let mut received = 0u64;
        let mut last_reported = 0u64;
        emit_progress(progress.as_ref(), 0, total, &mut last_reported);

        let mut chunk = vec![0u8; DOWNLOAD_CHUNK_BYTES];
        while received < total {
            let remaining = (total - received).min(chunk.len() as u64) as usize;
            let read = stream
                .read(&mut chunk[..remaining])
                .await
                .map_err(|_| ChannelFileFailure::Io)?;
            if read == 0 {
                return Err(ChannelFileFailure::Io);
            }
            temp_file
                .write_all(&chunk[..read])
                .await
                .map_err(|_| ChannelFileFailure::Io)?;
            received += read as u64;
            emit_progress(progress.as_ref(), received, total, &mut last_reported);
        }

        temp_file
            .flush()
            .await
            .map_err(|_| ChannelFileFailure::Io)?;
        temp_file
            .sync_data()
            .await
            .map_err(|_| ChannelFileFailure::Io)?;
        drop(temp_file);

        fs::rename(&temp_path, destination)
            .await
            .map_err(|_| ChannelFileFailure::Io)?;
        guard.disarm();
        Ok(())
    };

    tokio::time::timeout(timeout, fut)
        .await
        .map_err(|_| ChannelFileFailure::TimedOut)?
}

/// Streams a local file directly over TCP to the TeamSpeak 3 file transfer server without
/// buffering the entire payload in memory, enforcing exact byte count and UDP status validation.
#[allow(clippy::too_many_arguments)]
pub(crate) async fn tcp_upload_from_path_with_status(
    peer: IpAddr,
    offer: &UploadOffer,
    source: &Path,
    expected_size: u64,
    timeout: Duration,
    status: impl std::future::Future<Output = Result<(), ChannelFileFailure>>,
    progress_state: &mut UploadProgress,
    on_progress: Option<TransferProgressCallback>,
) -> Result<(), ChannelFileFailure> {
    if !matches_transfer_peer(offer.address.as_deref(), peer) {
        return Err(ChannelFileFailure::InvalidResponse);
    }
    let addr = SocketAddr::new(peer, offer.port);

    let write = async {
        let mut file = File::open(source)
            .await
            .map_err(|_| ChannelFileFailure::Io)?;
        let mut stream = tokio::time::timeout(TCP_CONNECT_TIMEOUT, TcpStream::connect(addr))
            .await
            .map_err(|_| ChannelFileFailure::TimedOut)?
            .map_err(|_| ChannelFileFailure::Io)?;

        stream
            .write_all(offer.transfer_key.as_bytes())
            .await
            .map_err(|_| ChannelFileFailure::Io)?;

        let mut sent = 0u64;
        let mut last_reported = 0u64;
        emit_progress(on_progress.as_ref(), 0, expected_size, &mut last_reported);

        let mut chunk = vec![0u8; DOWNLOAD_CHUNK_BYTES];
        while sent < expected_size {
            let want = (expected_size - sent).min(chunk.len() as u64) as usize;
            let read = file
                .read(&mut chunk[..want])
                .await
                .map_err(|_| ChannelFileFailure::Io)?;
            if read == 0 {
                // Local file shrank while uploading; abort so server does not keep truncated data.
                return Err(ChannelFileFailure::Io);
            }
            let mut offset = 0usize;
            while offset < read {
                let n = stream
                    .write(&chunk[offset..read])
                    .await
                    .map_err(|_| ChannelFileFailure::Io)?;
                if n == 0 {
                    return Err(ChannelFileFailure::Io);
                }
                progress_state.wrote_payload.store(true, Ordering::Release);
                offset += n;
                sent += n as u64;
                emit_progress(
                    on_progress.as_ref(),
                    sent,
                    expected_size,
                    &mut last_reported,
                );
            }
        }

        // Reject if local file grew beyond the size announced in `ftinitupload`.
        let mut extra = [0u8; 1];
        if file
            .read(&mut extra)
            .await
            .map_err(|_| ChannelFileFailure::Io)?
            != 0
        {
            return Err(ChannelFileFailure::Io);
        }

        stream.flush().await.map_err(|_| ChannelFileFailure::Io)?;
        stream
            .shutdown()
            .await
            .map_err(|_| ChannelFileFailure::Io)?;
        Ok::<_, ChannelFileFailure>(stream)
    };

    let status = async {
        let result = status.await;
        progress_state
            .rejected
            .store(result.is_err(), Ordering::Release);
        result
    };
    let fut = async {
        tokio::pin!(write, status);
        let mut stream = tokio::select! {
            biased;
            outcome = &mut status => { outcome?; return write.await.map(|_| ()); }
            stream = &mut write => stream?,
        };
        let mut eof_probe = [0u8; 1];
        tokio::select! {
            biased;
            outcome = &mut status => outcome,
            eof = stream.read(&mut eof_probe) => match eof {
                Ok(0) => {
                    match tokio::time::timeout(POST_EOF_STATUS_GRACE, &mut status).await {
                        Ok(outcome) => outcome,
                        Err(_) => Ok(()),
                    }
                }
                Ok(_) => Err(ChannelFileFailure::InvalidResponse),
                Err(_) => Err(ChannelFileFailure::Io),
            },
        }
    };

    tokio::time::timeout(timeout, fut)
        .await
        .map_err(|_| ChannelFileFailure::TimedOut)?
}
