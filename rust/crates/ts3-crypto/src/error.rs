use thiserror::Error;

/// Mirrors Android's `DesktopIniError` classification for desktop identity import.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum DesktopIniError {
    BackupFileSelected,
    MultipleIdentities,
    MissingIdentity,
    TooLarge,
    InvalidFormat,
}

#[derive(Debug, Error)]
pub enum CryptoError {
    #[error("invalid identity material")]
    InvalidIdentity {
        desktop_error: Option<DesktopIniError>,
    },

    #[error("invalid ASN.1 DER structure: {0}")]
    InvalidDer(&'static str),

    #[error("invalid cryptographic key or parameter: {0}")]
    InvalidKey(&'static str),

    #[error("ECDSA signature verification failed")]
    InvalidSignature,

    #[error("packet authentication/decryption failed")]
    AuthenticationFailed,

    #[error("invalid license chain: {0}")]
    InvalidLicense(&'static str),

    #[error("RSA challenge level {0} out of acceptable range")]
    InvalidChallengeLevel(u32),

    #[error("QuickLZ decompression failed: {0}")]
    QuickLz(&'static str),

    #[error("target security level {0} out of supported range (1..=32)")]
    InvalidSecurityLevel(u32),
}

impl CryptoError {
    pub fn invalid_identity() -> Self {
        Self::InvalidIdentity {
            desktop_error: None,
        }
    }

    pub fn desktop_ini(error: DesktopIniError) -> Self {
        Self::InvalidIdentity {
            desktop_error: Some(error),
        }
    }
}
