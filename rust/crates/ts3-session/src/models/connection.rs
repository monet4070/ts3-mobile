use std::fmt;

pub const DEFAULT_DISCONNECT_REASON: &str = "leaving";

#[derive(Clone)]
pub struct ServerConfig {
    pub host: String,
    pub port: u16,
    pub nickname: String,
    pub password: String,
    pub default_channel_id: Option<i32>,
    pub channel_password: String,
}

impl fmt::Debug for ServerConfig {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("ServerConfig")
            .field("host", &"<redacted>")
            .field("port", &self.port)
            .field("nickname_len", &self.nickname.len())
            .field("has_password", &!self.password.is_empty())
            .field("default_channel_id", &self.default_channel_id)
            .finish()
    }
}

impl ServerConfig {
    pub fn normalized(&self) -> Self {
        Self {
            host: self.host.trim().to_string(),
            port: self.port,
            nickname: self.nickname.trim().to_string(),
            password: self.password.clone(),
            default_channel_id: self.default_channel_id,
            channel_password: self.channel_password.clone(),
        }
    }

    pub fn validation_error(&self) -> Option<&'static str> {
        let host = self.host.trim();
        let nick_len = self.nickname.trim().chars().count();
        if host.is_empty() {
            return Some("Server address is required");
        }
        if let Some(cid) = self.default_channel_id {
            if cid <= 0 {
                return Some("Invalid default channel ID");
            }
        }
        if self.port == 0 {
            return Some("Port must be between 1 and 65535");
        }
        if !(3..=30).contains(&nick_len) {
            return Some("Nickname must contain 3 to 30 characters");
        }
        None
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ConnectionPhase {
    Disconnected,
    Connecting,
    Reconnecting,
    Connected,
    Disconnecting,
    Error,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ConnectionFailureCategory {
    Unclassified,
    ClonesLimit,
    InsufficientIdentitySecurityLevel,
    Banned,
    InvalidPassword,
    ServerFull,
    InvalidNickname,
    VersionRejected,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ConnectionStatus {
    pub phase: ConnectionPhase,
    pub detail: Option<String>,
    pub retryable: bool,
    pub category: ConnectionFailureCategory,
    pub server_error_code: Option<i32>,
    pub retry_after_seconds: Option<u32>,
}

impl Default for ConnectionStatus {
    fn default() -> Self {
        Self {
            phase: ConnectionPhase::Disconnected,
            detail: None,
            retryable: false,
            category: ConnectionFailureCategory::Unclassified,
            server_error_code: None,
            retry_after_seconds: None,
        }
    }
}

#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct SessionDiagnostics {
    pub connected: bool,
    pub rtt_ms: Option<u32>,
    pub packets_sent: u64,
    pub packets_received: u64,
    pub command_retransmits: u64,
    pub voice_packets_sent: u64,
    pub voice_packets_received: u64,
    pub voice_read_failures: u64,
    pub remote_is_ipv6: bool,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum DisconnectOutcome {
    ServerConfirmed,
    NoActiveSession,
    TimedOut,
    Failed,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum LivenessProbeResult {
    ServerReplied,
    NotSubmitted,
    Unconfirmed,
    TransportClosed,
}
