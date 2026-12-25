use ts3_session::{
    ConnectionFailureCategory, ConnectionPhase, ConnectionStatus, DisconnectOutcome,
    LivenessProbeResult, ServerConfig, SessionDiagnostics,
};

#[derive(Clone, uniffi::Record)]
pub struct FfiServerConfig {
    pub host: String,
    pub port: u16,
    pub nickname: String,
    pub password: String,
    pub default_channel_id: Option<i32>,
    pub channel_password: String,
}

impl std::fmt::Debug for FfiServerConfig {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("FfiServerConfig").finish_non_exhaustive()
    }
}

impl From<FfiServerConfig> for ServerConfig {
    fn from(v: FfiServerConfig) -> Self {
        Self {
            host: v.host,
            port: v.port,
            nickname: v.nickname,
            password: v.password,
            default_channel_id: v.default_channel_id,
            channel_password: v.channel_password,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiConnectionPhase {
    Disconnected,
    Connecting,
    Reconnecting,
    Connected,
    Disconnecting,
    Error,
}

impl From<ConnectionPhase> for FfiConnectionPhase {
    fn from(v: ConnectionPhase) -> Self {
        match v {
            ConnectionPhase::Disconnected => Self::Disconnected,
            ConnectionPhase::Connecting => Self::Connecting,
            ConnectionPhase::Reconnecting => Self::Reconnecting,
            ConnectionPhase::Connected => Self::Connected,
            ConnectionPhase::Disconnecting => Self::Disconnecting,
            ConnectionPhase::Error => Self::Error,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiConnectionFailureCategory {
    Unclassified,
    ClonesLimit,
    InsufficientIdentitySecurityLevel,
    Banned,
    InvalidPassword,
    ServerFull,
    InvalidNickname,
    VersionRejected,
}

impl From<ConnectionFailureCategory> for FfiConnectionFailureCategory {
    fn from(v: ConnectionFailureCategory) -> Self {
        match v {
            ConnectionFailureCategory::Unclassified => Self::Unclassified,
            ConnectionFailureCategory::ClonesLimit => Self::ClonesLimit,
            ConnectionFailureCategory::InsufficientIdentitySecurityLevel => {
                Self::InsufficientIdentitySecurityLevel
            }
            ConnectionFailureCategory::Banned => Self::Banned,
            ConnectionFailureCategory::InvalidPassword => Self::InvalidPassword,
            ConnectionFailureCategory::ServerFull => Self::ServerFull,
            ConnectionFailureCategory::InvalidNickname => Self::InvalidNickname,
            ConnectionFailureCategory::VersionRejected => Self::VersionRejected,
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiConnectionStatus {
    pub phase: FfiConnectionPhase,
    pub detail: Option<String>,
    pub retryable: bool,
    pub category: FfiConnectionFailureCategory,
    pub server_error_code: Option<i32>,
    pub retry_after_seconds: Option<u32>,
}

impl From<ConnectionStatus> for FfiConnectionStatus {
    fn from(v: ConnectionStatus) -> Self {
        Self {
            phase: v.phase.into(),
            detail: v.detail,
            retryable: v.retryable,
            category: v.category.into(),
            server_error_code: v.server_error_code,
            retry_after_seconds: v.retry_after_seconds,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Record)]
pub struct FfiTransportDiagnostics {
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

impl From<SessionDiagnostics> for FfiTransportDiagnostics {
    fn from(v: SessionDiagnostics) -> Self {
        Self {
            connected: v.connected,
            rtt_ms: v.rtt_ms,
            packets_sent: v.packets_sent,
            packets_received: v.packets_received,
            command_retransmits: v.command_retransmits,
            voice_packets_sent: v.voice_packets_sent,
            voice_packets_received: v.voice_packets_received,
            voice_read_failures: v.voice_read_failures,
            remote_is_ipv6: v.remote_is_ipv6,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiDisconnectOutcome {
    ServerConfirmed,
    NoActiveSession,
    TimedOut,
    Failed,
}

impl From<DisconnectOutcome> for FfiDisconnectOutcome {
    fn from(v: DisconnectOutcome) -> Self {
        match v {
            DisconnectOutcome::ServerConfirmed => Self::ServerConfirmed,
            DisconnectOutcome::NoActiveSession => Self::NoActiveSession,
            DisconnectOutcome::TimedOut => Self::TimedOut,
            DisconnectOutcome::Failed => Self::Failed,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiLivenessProbeResult {
    ServerReplied,
    NotSubmitted,
    Unconfirmed,
    TransportClosed,
}

impl From<LivenessProbeResult> for FfiLivenessProbeResult {
    fn from(v: LivenessProbeResult) -> Self {
        match v {
            LivenessProbeResult::ServerReplied => Self::ServerReplied,
            LivenessProbeResult::NotSubmitted => Self::NotSubmitted,
            LivenessProbeResult::Unconfirmed => Self::Unconfirmed,
            LivenessProbeResult::TransportClosed => Self::TransportClosed,
        }
    }
}
