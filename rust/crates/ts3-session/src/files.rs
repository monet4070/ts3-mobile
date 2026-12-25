use std::{
    net::{IpAddr, SocketAddr},
    sync::{
        atomic::{AtomicBool, Ordering},
        Arc,
    },
    time::Duration,
};

use tokio::{
    io::{AsyncReadExt, AsyncWriteExt},
    net::TcpStream,
};
use zeroize::Zeroizing;

use crate::models::ChannelFileFailure;

const PREVIEWABLE_IMAGE_EXTENSIONS: &[&str] = &["png", "jpg", "jpeg", "webp", "gif"];
pub(crate) const TCP_CONNECT_TIMEOUT: Duration = Duration::from_secs(3);
pub(crate) const DOWNLOAD_CHUNK_BYTES: usize = 16 * 1024;
const DOWNLOAD_INITIAL_CAPACITY_CAP: usize = 64 * 1024;
/// Bounded grace window after clean TCP EOF to allow an in-flight UDP
/// `notifystatusfiletransfer` error (e.g. quota exceeded) to arrive before treating
/// EOF alone as completion for servers that omit a success status notification.
pub(crate) const POST_EOF_STATUS_GRACE: Duration = Duration::from_millis(400);

/// Validates a single TeamSpeak channel file/directory name (matches `ChannelFiles.kt`).
pub fn is_channel_file_name(name: &str) -> bool {
    if name.trim().is_empty() || name == "." || name == ".." || name.len() > 255 {
        return false;
    }
    !name
        .chars()
        .any(|c| c == '/' || c == '\\' || c.is_control())
}

/// Validates a TeamSpeak channel file path (`/` allowed only when `allow_root` is true).
pub fn is_channel_file_path(path: &str, allow_root: bool) -> bool {
    if path == "/" {
        return allow_root;
    }
    if !path.starts_with('/') || path.len() > 1024 {
        return false;
    }
    let parts: Vec<&str> = path[1..].split('/').collect();
    parts.len() <= 32 && parts.iter().all(|p| is_channel_file_name(p))
}

pub fn is_previewable_image_name(name: &str) -> bool {
    if !is_channel_file_name(name) {
        return false;
    }
    let Some((_, ext)) = name.rsplit_once('.') else {
        return false;
    };
    PREVIEWABLE_IMAGE_EXTENSIONS.contains(&ext.to_ascii_lowercase().as_str())
}

/// Validates the server's file transfer `ip` field against the already-resolved session peer IP
/// using strict offline IP literal parsing (never DNS). TCP always connects directly to `peer`.
pub fn matches_transfer_peer(raw_offer_address: Option<&str>, peer: IpAddr) -> bool {
    let Some(raw) = raw_offer_address else {
        return true;
    };
    let tokens: Vec<&str> = raw
        .split(',')
        .map(str::trim)
        .filter(|s| !s.is_empty())
        .collect();
    if tokens.is_empty() {
        return true;
    }

    let peer_norm = normalize_ip(peer);
    let mut parsed = Vec::with_capacity(tokens.len());
    for token in tokens {
        let stripped = token
            .strip_prefix('[')
            .and_then(|s| s.strip_suffix(']'))
            .unwrap_or(token);
        let without_zone = stripped.split('%').next().unwrap_or(stripped);
        let Ok(ip) = without_zone.parse::<IpAddr>() else {
            return false;
        };
        parsed.push(normalize_ip(ip));
    }

    if parsed.contains(&peer_norm) {
        return true;
    }

    let same_family_mismatch = parsed
        .iter()
        .any(|&ip| ip.is_ipv4() == peer_norm.is_ipv4() && !ip.is_unspecified());
    if same_family_mismatch {
        return false;
    }

    parsed.iter().any(|ip| ip.is_unspecified())
}

fn normalize_ip(ip: IpAddr) -> IpAddr {
    match ip {
        IpAddr::V6(v6) => v6
            .to_ipv4_mapped()
            .map(IpAddr::V4)
            .unwrap_or(IpAddr::V6(v6)),
        IpAddr::V4(v4) => IpAddr::V4(v4),
    }
}

#[derive(Clone)]
pub struct DownloadOffer {
    pub transfer_key: Zeroizing<String>,
    pub port: u16,
    pub size: u64,
    pub address: Option<String>,
}

impl std::fmt::Debug for DownloadOffer {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("DownloadOffer").finish_non_exhaustive()
    }
}

#[derive(Clone)]
pub struct UploadOffer {
    pub transfer_key: Zeroizing<String>,
    pub port: u16,
    pub address: Option<String>,
}

impl std::fmt::Debug for UploadOffer {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("UploadOffer").finish_non_exhaustive()
    }
}

/// Executes a bounded TeamSpeak 3 TCP file download directly against `peer`.
pub async fn tcp_download_bytes(
    peer: IpAddr,
    offer: &DownloadOffer,
    max_bytes: u64,
    timeout: Duration,
) -> Result<Vec<u8>, ChannelFileFailure> {
    if !matches_transfer_peer(offer.address.as_deref(), peer) {
        return Err(ChannelFileFailure::InvalidResponse);
    }
    if offer.size > max_bytes {
        return Err(ChannelFileFailure::TooLarge);
    }
    let expected = usize::try_from(offer.size).map_err(|_| ChannelFileFailure::TooLarge)?;

    let addr = SocketAddr::new(peer, offer.port);
    let fut = async {
        let mut stream = tokio::time::timeout(TCP_CONNECT_TIMEOUT, TcpStream::connect(addr))
            .await
            .map_err(|_| ChannelFileFailure::TimedOut)?
            .map_err(|_| ChannelFileFailure::Io)?;

        stream
            .write_all(offer.transfer_key.as_bytes())
            .await
            .map_err(|_| ChannelFileFailure::Io)?;
        stream.flush().await.map_err(|_| ChannelFileFailure::Io)?;

        let mut buf = Vec::with_capacity(expected.min(DOWNLOAD_INITIAL_CAPACITY_CAP));
        let mut chunk = vec![0u8; DOWNLOAD_CHUNK_BYTES];
        while buf.len() < expected {
            let remaining = expected - buf.len();
            let to_read = remaining.min(chunk.len());
            let read = stream
                .read(&mut chunk[..to_read])
                .await
                .map_err(|_| ChannelFileFailure::Io)?;
            if read == 0 {
                return Err(ChannelFileFailure::Io);
            }
            buf.extend_from_slice(&chunk[..read]);
        }
        Ok(buf)
    };

    tokio::time::timeout(timeout, fut)
        .await
        .map_err(|_| ChannelFileFailure::TimedOut)?
}

/// Executes a bounded TeamSpeak 3 TCP file upload directly against `peer`.
pub async fn tcp_upload_bytes(
    peer: IpAddr,
    offer: &UploadOffer,
    data: &[u8],
    timeout: Duration,
) -> Result<(), ChannelFileFailure> {
    let mut progress = UploadProgress::default();
    tcp_upload_with_status(
        peer,
        offer,
        data,
        timeout,
        std::future::pending(),
        &mut progress,
    )
    .await
}

#[derive(Clone, Default)]
pub(crate) struct UploadProgress {
    pub(crate) wrote_payload: Arc<AtomicBool>,
    pub(crate) rejected: Arc<AtomicBool>,
}

impl UploadProgress {
    pub(crate) fn payload_written(&self) -> bool {
        self.wrote_payload.load(Ordering::Acquire)
    }

    pub(crate) fn was_rejected(&self) -> bool {
        self.rejected.load(Ordering::Acquire)
    }
}

pub(crate) async fn tcp_upload_with_status(
    peer: IpAddr,
    offer: &UploadOffer,
    data: &[u8],
    timeout: Duration,
    status: impl std::future::Future<Output = Result<(), ChannelFileFailure>>,
    progress: &mut UploadProgress,
) -> Result<(), ChannelFileFailure> {
    if !matches_transfer_peer(offer.address.as_deref(), peer) {
        return Err(ChannelFileFailure::InvalidResponse);
    }

    let addr = SocketAddr::new(peer, offer.port);
    let write = async {
        let mut stream = tokio::time::timeout(TCP_CONNECT_TIMEOUT, TcpStream::connect(addr))
            .await
            .map_err(|_| ChannelFileFailure::TimedOut)?
            .map_err(|_| ChannelFileFailure::Io)?;

        stream
            .write_all(offer.transfer_key.as_bytes())
            .await
            .map_err(|_| ChannelFileFailure::Io)?;
        let mut remaining = data;
        while !remaining.is_empty() {
            let n = stream
                .write(remaining)
                .await
                .map_err(|_| ChannelFileFailure::Io)?;
            if n == 0 {
                return Err(ChannelFileFailure::Io);
            }
            progress.wrote_payload.store(true, Ordering::Release);
            remaining = &remaining[n..];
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
        progress.rejected.store(result.is_err(), Ordering::Release);
        result
    };
    let fut = async {
        tokio::pin!(write, status);
        // An early rejection aborts TCP. Success still requires writing every byte.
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

pub(crate) fn map_file_error_code(error_code: Option<i32>) -> ChannelFileFailure {
    match error_code {
        Some(2050) => ChannelFileFailure::AlreadyExists,
        Some(2049 | 2568 | 2569) => ChannelFileFailure::PermissionDenied,
        Some(2060 | 2068 | 2069) => ChannelFileFailure::QuotaExceeded,
        Some(2057 | 2061 | 2073) => ChannelFileFailure::TooLarge,
        Some(2062) => ChannelFileFailure::TimedOut,
        None => ChannelFileFailure::InvalidResponse,
        Some(781) => ChannelFileFailure::InvalidChannelPassword,
        _ => ChannelFileFailure::Rejected,
    }
}
