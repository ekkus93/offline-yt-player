//! The thumbnail of a download. It only decorates a row, so it is fetched with tight bounds,
//! never counts towards progress and never fails the download.

use super::{DownloadWorkItem, DownloadWorker};
use crate::download::Delivery;
use crate::{
    CoreError, DownloadEngine, DownloadPlanAsset, ErrorKind, LocalAsset, MediaKind, TransferRequest,
};
use sha2::{Digest, Sha256};
use std::sync::atomic::{AtomicBool, Ordering};

pub(super) fn is_artwork(asset: &DownloadPlanAsset) -> bool {
    asset.kind == MediaKind::Thumbnail
}

impl DownloadWorker {
    /// The artwork files of `item` that are now on disk. An error is only returned when the
    /// download itself was stopped.
    pub(super) fn fetch_artwork(
        &self,
        engine: &DownloadEngine,
        item: &DownloadWorkItem,
        cancel: &AtomicBool,
        platform_stop: &AtomicBool,
    ) -> Result<Vec<LocalAsset>, CoreError> {
        let mut fetched = Vec::new();
        for asset in item.plan.assets.iter().filter(|asset| is_artwork(asset)) {
            if cancel.load(Ordering::Relaxed) || platform_stop.load(Ordering::Acquire) {
                return Err(stopped());
            }
            let small = engine.for_artwork()?;
            // Kept from an earlier attempt: a retry needs no second request, and a link
            // that has since expired cannot lose the art.
            let (bytes, sha256) = if let Some(kept) = small.kept_artwork(&asset.relative_path) {
                (kept.len() as u64, format!("{:x}", Sha256::digest(&kept)))
            } else {
                let request = TransferRequest {
                    url: asset.url.clone(),
                    relative_path: asset.relative_path.clone(),
                    expected_bytes: None,
                    expected_sha256: None,
                };
                match self.transfer_with_durable_stop(
                    &small,
                    &item.job_id,
                    &request,
                    Delivery::Promote,
                    cancel,
                    platform_stop,
                    |_| Ok(()),
                ) {
                    Ok(result) => (result.bytes, result.sha256),
                    Err(error) if error.kind == ErrorKind::Canceled => return Err(error),
                    Err(_) => {
                        small.discard_partial(&asset.relative_path);
                        continue;
                    }
                }
            };
            fetched.push(LocalAsset {
                asset_id: asset.asset_id.clone(),
                kind: asset.kind,
                relative_path: asset.relative_path.clone(),
                bytes,
                sha256: Some(sha256),
                mime_type: asset.mime_type.clone(),
                audio_label: None,
            });
        }
        Ok(fetched)
    }
}

fn stopped() -> CoreError {
    CoreError::new(ErrorKind::Canceled, "Download execution stopped", false)
}
