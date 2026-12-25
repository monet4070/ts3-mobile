use thiserror::Error;
use ts3_crypto::{
    CryptoError, DesktopIniError, IdentitySummary, ImprovedIdentity, SecurityProgress,
};

use super::{FfiChannelFileFailure, FfiConnectionStatus};

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiDesktopIniError {
    BackupFileSelected,
    MultipleIdentities,
    MissingIdentity,
    TooLarge,
    InvalidFormat,
}

impl From<DesktopIniError> for FfiDesktopIniError {
    fn from(v: DesktopIniError) -> Self {
        match v {
            DesktopIniError::BackupFileSelected => Self::BackupFileSelected,
            DesktopIniError::MultipleIdentities => Self::MultipleIdentities,
            DesktopIniError::MissingIdentity => Self::MissingIdentity,
            DesktopIniError::TooLarge => Self::TooLarge,
            DesktopIniError::InvalidFormat => Self::InvalidFormat,
        }
    }
}

#[derive(Debug, Error, uniffi::Error)]
pub enum FfiError {
    #[error("invalid identity material")]
    InvalidIdentity {
        desktop_error: Option<FfiDesktopIniError>,
    },
    #[error("invalid security level: {level}")]
    InvalidSecurityLevel { level: u32 },
    #[error("crypto error: {message}")]
    Crypto { message: String },
    #[error("connection failed")]
    ConnectionFailed { status: FfiConnectionStatus },
    #[error("file operation failed: {reason:?}")]
    FileOperationFailed { reason: FfiChannelFileFailure },
}

impl From<CryptoError> for FfiError {
    fn from(err: CryptoError) -> Self {
        match err {
            CryptoError::InvalidIdentity { desktop_error } => Self::InvalidIdentity {
                desktop_error: desktop_error.map(Into::into),
            },
            CryptoError::InvalidSecurityLevel(level) => Self::InvalidSecurityLevel { level },
            other => Self::Crypto {
                message: other.to_string(),
            },
        }
    }
}

#[derive(Clone, uniffi::Record)]
pub struct FfiIdentitySummary {
    pub uid: String,
    pub key_offset: u64,
    pub security_level: u32,
}

impl std::fmt::Debug for FfiIdentitySummary {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("FfiIdentitySummary").finish_non_exhaustive()
    }
}

impl From<IdentitySummary> for FfiIdentitySummary {
    fn from(v: IdentitySummary) -> Self {
        Self {
            uid: v.uid,
            key_offset: v.key_offset,
            security_level: v.security_level,
        }
    }
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiSecurityProgress {
    pub current_level: u32,
    pub target_level: u32,
    pub best_offset: u64,
    pub hashes_checked: u64,
}

impl From<SecurityProgress> for FfiSecurityProgress {
    fn from(v: SecurityProgress) -> Self {
        Self {
            current_level: v.current_level,
            target_level: v.target_level,
            best_offset: v.best_offset,
            hashes_checked: v.hashes_checked,
        }
    }
}

#[derive(Clone, uniffi::Record)]
pub struct FfiImprovedIdentity {
    pub material: String,
    pub summary: FfiIdentitySummary,
    pub reached_target: bool,
    pub hashes_checked: u64,
}

impl std::fmt::Debug for FfiImprovedIdentity {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("FfiImprovedIdentity")
            .finish_non_exhaustive()
    }
}

impl From<ImprovedIdentity> for FfiImprovedIdentity {
    fn from(v: ImprovedIdentity) -> Self {
        Self {
            material: v.material,
            summary: v.summary.into(),
            reached_target: v.reached_target,
            hashes_checked: v.hashes_checked,
        }
    }
}
