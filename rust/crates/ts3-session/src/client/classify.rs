use super::*;
use std::net::SocketAddr;
use tokio::net::lookup_host;
use ts3_wire::WireError;

// TeamSpeak SDK public_errors.h and public_errors_rare.h.
const INVALID_NICKNAME_CODE: i32 = 513;
const SERVER_MAXCLIENTS_CODE: i32 = 514;
const SERVER_MAXCLIENTS_RESERVED_CODE: i32 = 515;
const IDENTITY_VALIDATION_FAILED: i32 = 0x0207; // 519
const INVALID_SERVER_PASSWORD_CODE: i32 = 520;
const CLONES_LIMIT_CODE: i32 = 521;
const INVALID_CLIENT_VERSION_CODE: i32 = 525;
const INVALID_CHANNEL_PASSWORD_CODE: i32 = 781;
const CONNECTION_BANNED: i32 = 0x0d01; // 3329

const MAX_CANDIDATE_ADDRS: usize = 8;

/// Resolves DNS records for `(host, port)` and interleaves address families
/// (RFC 8305 Happy Eyeballs ordering) so dual-stack / IPv6-only NAT64 clients
/// can fall back cleanly when the first candidate address is unreachable.
pub(super) async fn resolve_remote_addrs(host: &str, port: u16) -> Result<Vec<SocketAddr>, String> {
    let addrs = lookup_host((host, port))
        .await
        .map_err(|e| format!("DNS resolution failed: {e}"))?;
    let ordered = interleave_addrs(addrs);
    if ordered.is_empty() {
        Err("No IP address found for host".to_string())
    } else {
        Ok(ordered)
    }
}

pub fn interleave_addrs(addrs: impl IntoIterator<Item = SocketAddr>) -> Vec<SocketAddr> {
    let mut first_is_v6: Option<bool> = None;
    let mut v6 = Vec::new();
    let mut v4 = Vec::new();
    for addr in addrs {
        if first_is_v6.is_none() {
            first_is_v6 = Some(addr.is_ipv6());
        }
        let bucket = if addr.is_ipv6() { &mut v6 } else { &mut v4 };
        if !bucket.contains(&addr) {
            bucket.push(addr);
        }
    }
    let (mut primary, mut secondary) = if first_is_v6.unwrap_or(true) {
        (v6.into_iter(), v4.into_iter())
    } else {
        (v4.into_iter(), v6.into_iter())
    };
    let mut out = Vec::with_capacity(MAX_CANDIDATE_ADDRS);
    while out.len() < MAX_CANDIDATE_ADDRS {
        let p = primary.next();
        let s = secondary.next();
        if p.is_none() && s.is_none() {
            break;
        }
        if let Some(a) = p {
            out.push(a);
        }
        if out.len() < MAX_CANDIDATE_ADDRS {
            if let Some(a) = s {
                out.push(a);
            }
        }
    }
    out
}

pub(super) fn classify_wire_error(err: &WireError) -> ConnectionStatus {
    match err {
        WireError::ServerRejected {
            error_id,
            message,
            extra_message,
            retry_after_seconds,
        } => {
            let lower = message.to_ascii_lowercase();
            let extra_lower = extra_message
                .as_deref()
                .map(str::to_ascii_lowercase)
                .unwrap_or_default();
            let category = if *error_id == CONNECTION_BANNED {
                ConnectionFailureCategory::Banned
            } else if *error_id == CLONES_LIMIT_CODE
                || lower.contains("too many clones already connected")
            {
                ConnectionFailureCategory::ClonesLimit
            } else if *error_id == IDENTITY_VALIDATION_FAILED
                || lower.contains("insufficient identity security level")
            {
                ConnectionFailureCategory::InsufficientIdentitySecurityLevel
            } else if matches!(
                *error_id,
                INVALID_SERVER_PASSWORD_CODE | INVALID_CHANNEL_PASSWORD_CODE
            ) || lower.contains("invalid password")
            {
                ConnectionFailureCategory::InvalidPassword
            } else if matches!(
                *error_id,
                SERVER_MAXCLIENTS_CODE | SERVER_MAXCLIENTS_RESERVED_CODE
            ) || lower.contains("maxclients reached")
                || lower.contains("server is full")
            {
                ConnectionFailureCategory::ServerFull
            } else if *error_id == INVALID_NICKNAME_CODE
                || lower.contains("nickname is already in use")
                || lower.contains("invalid nickname")
            {
                ConnectionFailureCategory::InvalidNickname
            } else if *error_id == INVALID_CLIENT_VERSION_CODE {
                ConnectionFailureCategory::VersionRejected
            } else {
                ConnectionFailureCategory::Unclassified
            };

            let detail = if category == ConnectionFailureCategory::Banned {
                let flood = extra_lower.contains("flood") || lower.contains("flood");
                match (flood, retry_after_seconds) {
                    (true, Some(secs)) => format!(
                        "Server rejected connection ({error_id}, banned, flood, retry in {secs}s)"
                    ),
                    (false, Some(secs)) => {
                        format!("Server rejected connection ({error_id}, banned, retry in {secs}s)")
                    }
                    (true, None) => {
                        format!("Server rejected connection ({error_id}, banned, flood)")
                    }
                    (false, None) => format!("Server rejected connection ({error_id}, banned)"),
                }
            } else {
                format!("Server rejected connection ({error_id})")
            };

            ConnectionStatus {
                phase: ConnectionPhase::Error,
                detail: Some(detail),
                retryable: false,
                category,
                server_error_code: Some(*error_id),
                retry_after_seconds: *retry_after_seconds,
            }
        }
        WireError::Timeout | WireError::Io(_) | WireError::Closed => ConnectionStatus {
            phase: ConnectionPhase::Error,
            detail: Some(err.to_string()),
            retryable: true,
            category: ConnectionFailureCategory::Unclassified,
            server_error_code: None,
            retry_after_seconds: None,
        },
        _ => ConnectionStatus {
            phase: ConnectionPhase::Error,
            detail: Some(err.to_string()),
            retryable: false,
            category: ConnectionFailureCategory::Unclassified,
            server_error_code: None,
            retry_after_seconds: None,
        },
    }
}
