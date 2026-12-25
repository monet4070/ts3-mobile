use std::sync::{
    atomic::{AtomicBool, Ordering},
    Arc,
};

use ts3_crypto::{
    hash_password, improve_identity_security as crypto_improve, inspect_identity as crypto_inspect,
    normalize_desktop_ini, LocalIdentity, MAX_TARGET_SECURITY_LEVEL,
};
use ts3_session::{flatten_channels, is_channel_file_path, is_previewable_image_name, Ts3Channel};

use crate::{
    client::shared_runtime,
    types::{
        FfiChannel, FfiChannelRow, FfiError, FfiIdentitySummary, FfiImprovedIdentity,
        FfiSecurityProgress,
    },
};

#[uniffi::export(with_foreign)]
pub trait FfiSecurityProgressObserver: Send + Sync {
    fn should_stop(&self) -> bool;
    fn on_progress(&self, progress: FfiSecurityProgress);
}

struct CancelFlagOnDrop(Arc<AtomicBool>);

impl Drop for CancelFlagOnDrop {
    fn drop(&mut self) {
        self.0.store(true, Ordering::Release);
    }
}

#[uniffi::export]
pub fn generate_identity(security_level: u32) -> Result<String, FfiError> {
    let identity = LocalIdentity::generate(security_level)?;
    Ok(identity.export_ini())
}

/// Async, cancellable identity generation that runs PoW hashing on Tokio's blocking pool
/// so SwiftUI callers never block `@MainActor` or the Swift Concurrency cooperative pool.
#[uniffi::export(async_runtime = "tokio")]
pub async fn generate_identity_async(security_level: u32) -> Result<String, FfiError> {
    if security_level > MAX_TARGET_SECURITY_LEVEL {
        return Err(FfiError::InvalidSecurityLevel {
            level: security_level,
        });
    }
    let cancelled = Arc::new(AtomicBool::new(false));
    let _guard = CancelFlagOnDrop(Arc::clone(&cancelled));
    let stop = Arc::clone(&cancelled);
    let handle = shared_runtime().spawn_blocking(move || -> Result<String, FfiError> {
        let base = LocalIdentity::generate(0)?;
        let ini = base.export_ini();
        if security_level == 0 {
            return Ok(ini);
        }
        let improved = crypto_improve(
            &ini,
            security_level,
            || stop.load(Ordering::Acquire),
            |_| {},
        )?;
        Ok(improved.material)
    });
    match handle.await {
        Ok(res) => res,
        Err(_) => Err(FfiError::Crypto {
            message: "identity generation task terminated".into(),
        }),
    }
}

#[uniffi::export]
pub fn normalize_desktop_identity_ini(bytes: Vec<u8>) -> Result<String, FfiError> {
    Ok(normalize_desktop_ini(&bytes)?)
}

#[uniffi::export]
pub fn inspect_identity(material: String) -> Result<FfiIdentitySummary, FfiError> {
    Ok(crypto_inspect(&material)?.into())
}

#[uniffi::export]
pub fn improve_identity_security(
    material: String,
    target_level: u32,
    observer: Option<Arc<dyn FfiSecurityProgressObserver>>,
) -> Result<FfiImprovedIdentity, FfiError> {
    let improved = crypto_improve(
        &material,
        target_level,
        || observer.as_ref().is_some_and(|obs| obs.should_stop()),
        |progress| {
            if let Some(ref obs) = observer {
                obs.on_progress(progress.into());
            }
        },
    )?;
    Ok(improved.into())
}

/// Async, cancellable PoW security level improvement offloaded to Tokio's blocking pool.
/// Cancelling the Swift `Task` stops hashing promptly even without a custom observer.
#[uniffi::export(async_runtime = "tokio")]
pub async fn improve_identity_security_async(
    material: String,
    target_level: u32,
    observer: Option<Arc<dyn FfiSecurityProgressObserver>>,
) -> Result<FfiImprovedIdentity, FfiError> {
    let cancelled = Arc::new(AtomicBool::new(false));
    let _guard = CancelFlagOnDrop(Arc::clone(&cancelled));
    let stop = Arc::clone(&cancelled);
    let handle =
        shared_runtime().spawn_blocking(move || -> Result<FfiImprovedIdentity, FfiError> {
            let improved = crypto_improve(
                &material,
                target_level,
                || {
                    stop.load(Ordering::Acquire)
                        || observer.as_ref().is_some_and(|obs| obs.should_stop())
                },
                |progress| {
                    if let Some(ref obs) = observer {
                        obs.on_progress(progress.into());
                    }
                },
            )?;
            Ok(improved.into())
        });
    match handle.await {
        Ok(res) => res,
        Err(_) => Err(FfiError::Crypto {
            message: "identity security improvement task terminated".into(),
        }),
    }
}

#[uniffi::export]
pub fn hash_ts3_password(plain: String) -> String {
    hash_password(&plain)
}

#[uniffi::export]
pub fn flatten_channel_tree(channels: Vec<FfiChannel>) -> Vec<FfiChannelRow> {
    let domain: Vec<Ts3Channel> = channels.into_iter().map(Into::into).collect();
    flatten_channels(&domain)
        .into_iter()
        .map(Into::into)
        .collect()
}

#[uniffi::export]
pub fn is_valid_channel_file_path(path: String, allow_root: bool) -> bool {
    is_channel_file_path(&path, allow_root)
}

#[uniffi::export]
pub fn is_previewable_image(name: String) -> bool {
    is_previewable_image_name(&name)
}
