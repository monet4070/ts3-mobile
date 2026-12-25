use std::io;
use thiserror::Error;
use ts3_crypto::CryptoError;

#[derive(Error)]
pub enum WireError {
    #[error("crypto error: {0}")]
    Crypto(#[from] CryptoError),

    #[error("invalid packet: {0}")]
    InvalidPacket(&'static str),

    #[error("protocol error: {0}")]
    Protocol(String),

    #[error("server rejected handshake/command (id={error_id})")]
    ServerRejected {
        error_id: i32,
        /// Redacted in Display/Debug; retained internally for failure classification only.
        message: String,
        /// Redacted in Display/Debug; retained internally for flood/ban classification only.
        extra_message: Option<String>,
        /// Server-reported ban/retry countdown in seconds when provided.
        retry_after_seconds: Option<u32>,
    },

    #[error("operation timed out")]
    Timeout,

    #[error("transport closed")]
    Closed,

    #[error("I/O error: {0}")]
    Io(#[from] io::Error),
}

impl std::fmt::Debug for WireError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        std::fmt::Display::fmt(self, f)
    }
}

impl WireError {
    /// Mirrors `TransientDatagramErrors.kt`: transient OS routing errors during Wi-Fi/cellular
    /// handoff should not tear down an established UDP session immediately.
    pub fn is_transient_datagram_io(err: &io::Error) -> bool {
        if let Some(code) = err.raw_os_error() {
            #[cfg(unix)]
            {
                // macOS/iOS errno values.
                const EPERM: i32 = 1;
                const EACCES: i32 = 13;
                const MACOS_EADDRNOTAVAIL: i32 = 49;
                const MACOS_ENETDOWN: i32 = 50;
                const MACOS_ENETUNREACH: i32 = 51;
                const MACOS_ENETRESET: i32 = 52;
                const MACOS_ECONNABORTED: i32 = 53;
                const MACOS_ECONNRESET: i32 = 54;
                const MACOS_ENOBUFS: i32 = 55;
                const MACOS_EHOSTUNREACH: i32 = 65;
                const MACOS_ECONNREFUSED: i32 = 61;
                // Linux/Android errno values (same table used by Android TS3j).
                const LINUX_EADDRNOTAVAIL: i32 = 99;
                const LINUX_ENETDOWN: i32 = 100;
                const LINUX_ENETUNREACH: i32 = 101;
                const LINUX_ENETRESET: i32 = 102;
                const LINUX_ECONNABORTED: i32 = 103;
                const LINUX_ECONNRESET: i32 = 104;
                const LINUX_ENOBUFS: i32 = 105;
                const LINUX_ECONNREFUSED: i32 = 111;
                const LINUX_EHOSTUNREACH: i32 = 113;

                // Closed-socket / programming errors (EBADF, ENOTSOCK) are intentionally absent.
                return matches!(
                    code,
                    EPERM
                        | EACCES
                        | MACOS_EADDRNOTAVAIL
                        | MACOS_ENETDOWN
                        | MACOS_ENETUNREACH
                        | MACOS_ENETRESET
                        | MACOS_ECONNABORTED
                        | MACOS_ECONNRESET
                        | MACOS_ENOBUFS
                        | MACOS_ECONNREFUSED
                        | MACOS_EHOSTUNREACH
                        | LINUX_EADDRNOTAVAIL
                        | LINUX_ENETDOWN
                        | LINUX_ENETUNREACH
                        | LINUX_ENETRESET
                        | LINUX_ECONNABORTED
                        | LINUX_ECONNRESET
                        | LINUX_ENOBUFS
                        | LINUX_ECONNREFUSED
                        | LINUX_EHOSTUNREACH
                );
            }
        }
        // Mirrors Android's transient network markers; Interrupted is intentionally excluded.
        matches!(
            err.kind(),
            io::ErrorKind::PermissionDenied
                | io::ErrorKind::AddrNotAvailable
                | io::ErrorKind::WouldBlock
                | io::ErrorKind::ConnectionReset
                | io::ErrorKind::ConnectionAborted
                | io::ErrorKind::ConnectionRefused
        )
    }
}
