use std::{path::PathBuf, sync::Arc, time::Duration};

use crate::types::{FfiChannelFileEntry, FfiError, FfiServerImage};

use super::{
    runtime::{run_file_op, FfiTransferProgressObserver, ProgressBridge},
    FfiTs3Client,
};

#[uniffi::export(async_runtime = "tokio")]
impl FfiTs3Client {
    pub async fn list_channel_files(
        &self,
        channel_id: i32,
        path: String,
        channel_password: String,
        timeout_ms: u64,
    ) -> Result<Vec<FfiChannelFileEntry>, FfiError> {
        let inner = Arc::clone(&self.inner);
        run_file_op(async move {
            inner
                .list_channel_files(
                    channel_id,
                    &path,
                    &channel_password,
                    Duration::from_millis(timeout_ms),
                )
                .await
                .map(|list| list.into_iter().map(Into::into).collect())
        })
        .await
    }

    pub async fn download_channel_file(
        &self,
        channel_id: i32,
        remote_path: String,
        channel_password: String,
        max_bytes: u64,
        timeout_ms: u64,
    ) -> Result<Vec<u8>, FfiError> {
        let inner = Arc::clone(&self.inner);
        run_file_op(async move {
            inner
                .download_channel_file(
                    channel_id,
                    &remote_path,
                    &channel_password,
                    max_bytes,
                    Duration::from_millis(timeout_ms),
                )
                .await
        })
        .await
    }

    /// Streams a channel file directly to `destination_path` on disk without holding the
    /// full payload in RAM, reporting progress through `observer`.
    #[allow(clippy::too_many_arguments)]
    pub async fn download_channel_file_to_path(
        &self,
        channel_id: i32,
        remote_path: String,
        channel_password: String,
        destination_path: String,
        max_bytes: u64,
        timeout_ms: u64,
        observer: Option<Arc<dyn FfiTransferProgressObserver>>,
    ) -> Result<(), FfiError> {
        let inner = Arc::clone(&self.inner);
        let progress = ProgressBridge::new(observer);
        let cb = progress.callback();
        let result = run_file_op(async move {
            inner
                .download_channel_file_to_path(
                    channel_id,
                    &remote_path,
                    &channel_password,
                    &PathBuf::from(destination_path),
                    max_bytes,
                    Duration::from_millis(timeout_ms),
                    cb,
                )
                .await
        })
        .await;
        progress.flush();
        result
    }

    pub async fn upload_channel_file(
        &self,
        channel_id: i32,
        remote_path: String,
        channel_password: String,
        bytes: Vec<u8>,
        overwrite: bool,
        timeout_ms: u64,
    ) -> Result<(), FfiError> {
        let inner = Arc::clone(&self.inner);
        run_file_op(async move {
            inner
                .upload_channel_file(
                    channel_id,
                    &remote_path,
                    &channel_password,
                    &bytes,
                    overwrite,
                    Duration::from_millis(timeout_ms),
                )
                .await
        })
        .await
    }

    /// Streams a local file at `source_path` directly to the channel without buffering
    /// the entire file in memory, reporting progress through `observer`.
    #[allow(clippy::too_many_arguments)]
    pub async fn upload_channel_file_from_path(
        &self,
        channel_id: i32,
        remote_path: String,
        channel_password: String,
        source_path: String,
        overwrite: bool,
        timeout_ms: u64,
        observer: Option<Arc<dyn FfiTransferProgressObserver>>,
    ) -> Result<(), FfiError> {
        let inner = Arc::clone(&self.inner);
        let progress = ProgressBridge::new(observer);
        let cb = progress.callback();
        let result = run_file_op(async move {
            inner
                .upload_channel_file_from_path(
                    channel_id,
                    &remote_path,
                    &channel_password,
                    &PathBuf::from(source_path),
                    overwrite,
                    Duration::from_millis(timeout_ms),
                    cb,
                )
                .await
        })
        .await;
        progress.flush();
        result
    }

    pub async fn create_channel_directory(
        &self,
        channel_id: i32,
        remote_path: String,
        channel_password: String,
        timeout_ms: u64,
    ) -> Result<(), FfiError> {
        let inner = Arc::clone(&self.inner);
        run_file_op(async move {
            inner
                .create_channel_directory(
                    channel_id,
                    &remote_path,
                    &channel_password,
                    Duration::from_millis(timeout_ms),
                )
                .await
        })
        .await
    }

    pub async fn delete_channel_file(
        &self,
        channel_id: i32,
        remote_path: String,
        channel_password: String,
        timeout_ms: u64,
    ) -> Result<(), FfiError> {
        let inner = Arc::clone(&self.inner);
        run_file_op(async move {
            inner
                .delete_channel_file(
                    channel_id,
                    &remote_path,
                    &channel_password,
                    Duration::from_millis(timeout_ms),
                )
                .await
        })
        .await
    }

    pub async fn download_server_image(
        &self,
        image: FfiServerImage,
        timeout_ms: u64,
    ) -> Result<Vec<u8>, FfiError> {
        let inner = Arc::clone(&self.inner);
        run_file_op(async move {
            inner
                .download_server_image(&image.into(), Duration::from_millis(timeout_ms))
                .await
        })
        .await
    }

    pub async fn upload_own_avatar(
        &self,
        image_bytes: Vec<u8>,
        timeout_ms: u64,
    ) -> Result<FfiServerImage, FfiError> {
        let inner = Arc::clone(&self.inner);
        run_file_op(async move {
            inner
                .upload_own_avatar(&image_bytes, Duration::from_millis(timeout_ms))
                .await
                .map(Into::into)
        })
        .await
    }

    pub async fn clear_own_avatar(&self, timeout_ms: u64) -> Result<(), FfiError> {
        let inner = Arc::clone(&self.inner);
        run_file_op(async move {
            inner
                .clear_own_avatar(Duration::from_millis(timeout_ms))
                .await
        })
        .await
    }
}
