//! Replacing links that stopped working, part-way through a download.
//!
//! The worker only asks the source to resolve the same item again; what that means is the
//! adapter's business.

use super::*;
use crate::persistence::RefreshRecord;
use futures::executor::block_on;
use std::sync::Arc;

/// Times a download's links are replaced before a refusal stands. An explicit Retry starts
/// the count again.
const MAX_LINK_REFRESHES_PER_JOB: u32 = 8;

pub(super) type SourceSelector =
    Box<dyn Fn(&str) -> Result<Arc<dyn MediaSource>, CoreError> + Send + Sync>;

impl DownloadWorker {
    /// Lets a download whose links are refused resolve its source again. Without this a
    /// refusal stands.
    #[must_use]
    pub fn with_source_selector(
        mut self,
        select: impl Fn(&str) -> Result<Arc<dyn MediaSource>, CoreError> + Send + Sync + 'static,
    ) -> Self {
        self.source_selector = Some(Box::new(select));
        self
    }

    /// Resolves the source again after the link of `plan.assets[current]` was refused.
    ///
    /// Returns whether anything changed, so that trying the asset again is worthwhile.
    /// Assets the source no longer offers are added to `unavailable`.
    #[allow(clippy::too_many_arguments)]
    pub(super) fn refresh_links(
        &self,
        engine: &DownloadEngine,
        item: &DownloadWorkItem,
        plan: &mut DownloadPlan,
        current: usize,
        snapshot: &DurableDownloadSnapshot,
        unavailable: &mut HashSet<String>,
        cancel: &AtomicBool,
        platform_stop: &AtomicBool,
    ) -> Result<bool, CoreError> {
        let Some(select) = &self.source_selector else {
            return Ok(false);
        };
        if self.library.link_refreshes(&item.job_id)? >= MAX_LINK_REFRESHES_PER_JOB {
            return Ok(false);
        }
        // The link the viewer gave, which for a language or subtitle download is its video's.
        let language_job = crate::subtitle::parse_attached_job_id(&item.job_id);
        let job_url = language_job
            .as_ref()
            .map_or(item.job_id.as_str(), |job| job.item_id.as_str());
        let url = if crate::security::validate_http_url(job_url).is_ok() {
            job_url
        } else {
            match plan.source.canonical_url.as_deref() {
                Some(url) => url,
                None => return Ok(false),
            }
        };
        let Ok(source) = select(url) else {
            return Ok(false);
        };
        let stopped = || {
            if cancel.load(Ordering::Acquire) || platform_stop.load(Ordering::Acquire) {
                Err(superseded("download stopped while resolving its source"))
            } else {
                Ok(())
            }
        };
        stopped()?;
        let media = block_on(source.resolve(url))?;
        if media.source.provider != plan.source.provider
            || media.source.media_id != plan.source.media_id
        {
            return Err(CoreError::new(
                ErrorKind::SourceChanged,
                "The link now leads to different media",
                false,
            ));
        }
        let planned = block_on(source.refresh_download_plan(&media, plan)).map_err(|error| {
            if error.kind == ErrorKind::NoCompatibleFormat {
                no_longer_offered(&plan.assets[current])
            } else {
                error
            }
        })?;
        stopped()?;

        let mut next = plan.clone();
        let mut changed = false;
        let mut same_bytes = Vec::new();
        for (index, asset) in next.assets.iter_mut().enumerate() {
            // Artwork is optional and fetched before any media, so the source need not offer
            // it again, and its link alone never counts as a replacement. A file already
            // saved is left as it is, whatever the source offers now.
            if super::artwork::is_artwork(asset)
                || self.completed_asset(&item.job_id, asset)?.is_some()
            {
                continue;
            }
            // Only the very stream that was selected may replace a link: another one can
            // match its container and size and would be joined onto the bytes already here.
            let identity = asset
                .stream_identity
                .clone()
                .or_else(|| source.legacy_stream_identity(plan, asset));
            let fresh = planned.get(index).and_then(Option::as_ref).filter(|fresh| {
                identity.is_some()
                    && fresh.stream_identity == identity
                    && crate::link_refresh::same_asset(asset, fresh)
            });
            let Some(fresh) = fresh else {
                if language_job.is_some()
                    || crate::extra_audio_identity(asset.kind, &asset.asset_id).is_none()
                {
                    return Err(if identity.is_some() {
                        no_longer_offered(asset)
                    } else {
                        choose_again(asset)
                    });
                }
                changed |= unavailable.insert(asset.asset_id.clone());
                continue;
            };
            crate::security::validate_http_url(&fresh.url)?;
            let same_size = fresh.expected_bytes == asset.expected_bytes;
            let same_digest = fresh.expected_sha256 == asset.expected_sha256;
            if fresh.url == asset.url && same_size && same_digest {
                continue;
            }
            changed = true;
            asset.stream_identity = identity;
            if same_size && same_digest {
                same_bytes.push((index, asset.url.clone()));
            }
            asset.url.clone_from(&fresh.url);
            asset.expected_bytes = fresh.expected_bytes;
            asset.expected_sha256.clone_from(&fresh.expected_sha256);
            asset.mime_type.clone_from(&fresh.mime_type);
        }
        if !changed {
            return Ok(false);
        }
        match self
            .library
            .record_refreshed_plan(snapshot, &next, MAX_LINK_REFRESHES_PER_JOB)?
        {
            RefreshRecord::Recorded => {}
            RefreshRecord::Superseded => {
                return Err(superseded("download changed while resolving its source"));
            }
            RefreshRecord::CapReached => return Ok(false),
        }
        // A partial may carry over only where the source describes the same bytes; the
        // server's validator then decides when the transfer resumes.
        for (index, old_url) in same_bytes {
            engine.rebind_partial(&old_url, &next.assets[index])?;
        }
        *plan = next;
        Ok(true)
    }

    /// The saved file of an earlier attempt, if it is still exactly what was saved.
    pub(super) fn completed_asset(
        &self,
        job_id: &str,
        asset: &crate::DownloadPlanAsset,
    ) -> Result<Option<LocalAsset>, CoreError> {
        saved_asset(&self.library, &self.library_root, job_id, asset)
    }
}

/// The file an earlier attempt of `job_id` saved for `asset`, if its size and SHA-256 are
/// still what was saved.
pub(crate) fn saved_asset(
    library: &crate::LibraryStore,
    library_root: &std::path::Path,
    job_id: &str,
    asset: &crate::DownloadPlanAsset,
) -> Result<Option<LocalAsset>, CoreError> {
    let Some((relative_path, bytes, sha256)) = library.staged_asset(job_id, &asset.asset_id)?
    else {
        return Ok(None);
    };
    if relative_path != asset.relative_path
        || asset
            .expected_sha256
            .as_ref()
            .zip(sha256.as_ref())
            .is_some_and(|(expected, saved)| !expected.eq_ignore_ascii_case(saved))
    {
        return Ok(None);
    }
    let Some(sha256) = sha256 else {
        return Ok(None);
    };
    if !crate::download::file_is(&library_root.join(&relative_path), bytes, &sha256) {
        return Ok(None);
    }
    Ok(Some(LocalAsset {
        asset_id: asset.asset_id.clone(),
        kind: asset.kind,
        relative_path,
        bytes,
        sha256: Some(sha256),
        mime_type: asset.mime_type.clone(),
        audio_label: asset.audio_label.clone(),
    }))
}

pub(super) fn no_longer_offered(asset: &crate::DownloadPlanAsset) -> CoreError {
    let message = if asset.kind == crate::MediaKind::Subtitle {
        "The source no longer offers these subtitles"
    } else if crate::extra_audio_identity(asset.kind, &asset.asset_id).is_some() {
        "The source no longer offers this audio language"
    } else {
        "The source no longer offers the requested format"
    };
    CoreError::new(ErrorKind::SelectionUnavailable, message, false)
}

/// A plan saved before stream identities were kept does not say which stream to fetch.
fn choose_again(asset: &crate::DownloadPlanAsset) -> CoreError {
    let message = if crate::extra_audio_identity(asset.kind, &asset.asset_id).is_some() {
        "This audio language needs to be chosen again"
    } else {
        "This download needs its format chosen again"
    };
    CoreError::new(ErrorKind::SelectionUnavailable, message, false)
}

fn superseded(message: &str) -> CoreError {
    CoreError::new(ErrorKind::Canceled, message, false)
}
