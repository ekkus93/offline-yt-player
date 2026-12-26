//! Adding an audio language to a video that is already in the Library (ADR 0008).

use crate::audio_inventory::{FfiAudioFileState, audio_file_state};
use crate::{
    Compatibility, CoreError, DownloadPlan, DownloadState, DurableDownloadWorkItem,
    DurableDownloadWorkStore, ErrorKind, LibraryItem, LibraryStore, LocalAsset, MediaKind,
    MediaSource, QualityChoice,
};
use futures::executor::block_on;
use std::path::Path;
use std::sync::Arc;
use std::time::{SystemTime, UNIX_EPOCH};

#[cfg(test)]
mod tests;

/// Marks the plan of a repair. The worker attaches its file only while the item still
/// stores the language, so a removal cannot be undone by a download already queued.
pub(crate) const REPAIR_CHOICE_ID: &str = "audio-language-repair";
const ADD_CHOICE_ID: &str = "audio-language";

/// Queues the download of one extra language and returns its job id, or `None` when a
/// concurrent change to the same download won and nothing was queued.
///
/// `select` is injected so that tests resolve against fixtures.
pub(crate) fn add_audio_language(
    library: &LibraryStore,
    database_path: &Path,
    item_id: &str,
    track_id: &str,
    select: impl FnOnce(&str) -> Result<Arc<dyn MediaSource>, CoreError>,
) -> Result<Option<String>, CoreError> {
    let item = completed_item(library, item_id, "audio languages")?;
    let original = original_audio_beside(&item, track_id)?;
    if stored_language(&item, track_id).is_some() {
        return Err(refusal(
            ErrorKind::InvalidInput,
            "this video already has that audio language",
        ));
    }
    queue_download(
        library,
        database_path,
        &item,
        original,
        track_id,
        None,
        select,
    )
}

/// Queues a fresh download of a stored language whose file is confirmed missing or
/// damaged. A language that is not stored but has an earlier download is added again, so
/// one call covers every retry of a language. Returns as `add_audio_language` does.
pub(crate) fn repair_audio_language(
    library: &LibraryStore,
    database_path: &Path,
    library_root: &Path,
    item_id: &str,
    track_id: &str,
    select: impl FnOnce(&str) -> Result<Arc<dyn MediaSource>, CoreError>,
) -> Result<Option<String>, CoreError> {
    let item = completed_item(library, item_id, "audio languages")?;
    let original = original_audio_beside(&item, track_id)?;
    let stored = stored_language(&item, track_id);
    match stored {
        Some(asset) => require_repairable(library_root, &item, asset)?,
        None if earlier_downloads(library, item_id, track_id)?.is_empty() => {
            return Err(refusal(
                ErrorKind::MissingAsset,
                "Audio language was not found",
            ));
        }
        None => {}
    }
    queue_download(
        library,
        database_path,
        &item,
        original,
        track_id,
        stored.map(|asset| (asset, library_root)),
        select,
    )
}

pub(crate) fn completed_item(
    library: &LibraryStore,
    item_id: &str,
    added: &str,
) -> Result<LibraryItem, CoreError> {
    let item = library
        .get(item_id)?
        .ok_or_else(|| refusal(ErrorKind::MissingAsset, "Library item was not found"))?;
    if !item.completed {
        return Err(refusal(
            ErrorKind::InvalidInput,
            &format!("{added} can only be added to a completed item"),
        ));
    }
    Ok(item)
}

fn stored_language<'a>(item: &'a LibraryItem, track_id: &str) -> Option<&'a LocalAsset> {
    item.assets.iter().find(|asset| {
        crate::local_audio_track_identity(asset)
            .is_some_and(|identity| identity.track_id == track_id)
    })
}

fn require_repairable(
    library_root: &Path,
    item: &LibraryItem,
    asset: &LocalAsset,
) -> Result<(), CoreError> {
    match audio_file_state(library_root, item, asset) {
        FfiAudioFileState::Missing | FfiAudioFileState::Damaged => Ok(()),
        FfiAudioFileState::Present | FfiAudioFileState::NotSaved => Err(refusal(
            ErrorKind::InvalidInput,
            "this audio language is already saved",
        )),
        FfiAudioFileState::Inaccessible => Err(CoreError::new(
            ErrorKind::Persistence,
            "this audio file cannot be checked right now",
            true,
        )),
        FfiAudioFileState::UnsafePath => Err(unsafe_path()),
    }
}

fn unsafe_path() -> CoreError {
    refusal(
        ErrorKind::InvalidInput,
        "this audio language has an unsafe file path and cannot be repaired",
    )
}

/// Resolves the source for fresh links and queues the one audio file. `repair` names the
/// stored file that the download replaces.
fn queue_download(
    library: &LibraryStore,
    database_path: &Path,
    item: &LibraryItem,
    original: &LocalAsset,
    track_id: &str,
    repair: Option<(&LocalAsset, &Path)>,
    select: impl FnOnce(&str) -> Result<Arc<dyn MediaSource>, CoreError>,
) -> Result<Option<String>, CoreError> {
    let item_id = item.item_id.as_str();
    // Refuse what is already in Downloads before spending a network request on it.
    let earlier = earlier_downloads(library, item_id, track_id)?;

    let source = select(item_id)?;
    let media = block_on(source.resolve(item_id))?;
    let container = Path::new(&original.relative_path)
        .extension()
        .and_then(|extension| extension.to_str())
        .unwrap_or_default();
    let mut asset = block_on(source.plan_extra_audio_language(&media, track_id, container))?;
    // The source plans a path of its own; the file has to join the ones the item has.
    let (Some(directory), Some(file)) = (
        Path::new(&original.relative_path).parent(),
        Path::new(&asset.relative_path).file_name(),
    ) else {
        return Err(refusal(
            ErrorKind::InvalidInput,
            "audio language file has no place in the item",
        ));
    };
    asset.relative_path = directory
        .join("audio")
        .join(file)
        .to_string_lossy()
        .into_owned();
    crate::security::validate_relative_library_path(&asset.relative_path)?;
    if let Some((stored, library_root)) = repair {
        // The same track must fill the same record, whatever the source calls it now.
        if crate::extra_audio_identity(asset.kind, &asset.asset_id)
            .is_none_or(|identity| identity.track_id != track_id)
        {
            return Err(source_did_not_describe());
        }
        asset.asset_id.clone_from(&stored.asset_id);
        if Path::new(&stored.relative_path).extension()
            == Path::new(&asset.relative_path).extension()
        {
            asset.relative_path.clone_from(&stored.relative_path);
        }
        // Resolving takes a while: the file may have come back meanwhile.
        require_repairable(library_root, item, stored)?;
        let target = LocalAsset {
            relative_path: asset.relative_path.clone(),
            ..stored.clone()
        };
        if audio_file_state(library_root, item, &target) == FfiAudioFileState::UnsafePath {
            return Err(unsafe_path());
        }
    }

    let job_id = crate::audio_language_job_id(item_id, &asset.asset_id);
    let is_its_own_job = crate::parse_audio_language_job_id(&job_id)
        .is_some_and(|job| job.item_id == item_id && job.track_id == track_id);
    if !is_its_own_job || asset.kind != MediaKind::Audio || asset.audio_label.is_none() {
        return Err(source_did_not_describe());
    }
    crate::ffi_download_worker::validate_url_job_asset_ownership(
        &job_id,
        std::slice::from_ref(&asset),
    )?;
    let work = DurableDownloadWorkItem {
        job_id: job_id.clone(),
        created_at_epoch_ms: current_epoch_ms()?,
        plan: DownloadPlan {
            source: item.source.clone(),
            title: item.display_title.clone(),
            duration_ms: item.duration_ms,
            quality: QualityChoice {
                choice_id: if repair.is_some() {
                    REPAIR_CHOICE_ID
                } else {
                    ADD_CHOICE_ID
                }
                .into(),
                label: item.quality_label.clone(),
                estimated_bytes: asset.expected_bytes,
                video_height: None,
                audio_only: false,
                compatibility: Compatibility::Preferred,
            },
            assets: vec![asset],
        },
    };
    // Only now that fresh work exists: a source that fails must not cost the old record.
    for (old_job_id, state) in earlier {
        // Compare-and-delete: if the row moved on since it was read, leave it alone.
        // Its partial stays; a transfer reuses one only when it can prove it matches.
        if !library.discard_download_records_if_state(&old_job_id, state)? {
            return Ok(None);
        }
    }
    // Checked inside the enqueue: a video or language removed meanwhile stays removed.
    let queued = DurableDownloadWorkStore::open(database_path)?.enqueue_language_if_stored(
        &work,
        item_id,
        repair.map(|(stored, _)| stored.asset_id.as_str()),
    )?;
    Ok(queued.then_some(job_id))
}

fn source_did_not_describe() -> CoreError {
    refusal(
        ErrorKind::SourceChanged,
        "source did not describe the audio language",
    )
}

/// The item's original audio file, after checking that `track_id` is not the original.
fn original_audio_beside<'a>(
    item: &'a LibraryItem,
    track_id: &str,
) -> Result<&'a LocalAsset, CoreError> {
    let original = item
        .assets
        .iter()
        .find(|asset| {
            asset.asset_id == crate::ORIGINAL_AUDIO_ASSET_ID && asset.kind == MediaKind::Audio
        })
        .ok_or_else(|| {
            refusal(
                ErrorKind::NoCompatibleFormat,
                "this video's audio is inside its video file, so no language can be added",
            )
        })?;
    let is_original = track_id == crate::ORIGINAL_AUDIO_ASSET_ID
        || original
            .audio_label
            .as_ref()
            .is_some_and(|label| label.track_id == track_id);
    if is_original {
        return Err(refusal(
            ErrorKind::InvalidInput,
            "The original audio is already part of this video",
        ));
    }
    Ok(original)
}

/// Finished downloads of this language, which a fresh one replaces. An active one refuses.
fn earlier_downloads(
    library: &LibraryStore,
    item_id: &str,
    track_id: &str,
) -> Result<Vec<(String, DownloadState)>, CoreError> {
    library
        .load_download_snapshots()?
        .into_iter()
        .filter(|snapshot| {
            crate::parse_audio_language_job_id(&snapshot.job_id)
                .is_some_and(|job| job.item_id == item_id && job.track_id == track_id)
        })
        .map(|snapshot| match snapshot.state {
            DownloadState::Failed | DownloadState::Canceled | DownloadState::Completed => {
                Ok((snapshot.job_id, snapshot.state))
            }
            DownloadState::Queued
            | DownloadState::Resolving
            | DownloadState::Downloading
            | DownloadState::Verifying
            | DownloadState::RetryWait
            | DownloadState::Paused => Err(refusal(
                ErrorKind::InvalidInput,
                "this audio language is already in Downloads",
            )),
        })
        .collect()
}

pub(crate) fn refusal(kind: ErrorKind, message: &str) -> CoreError {
    CoreError::new(kind, message, false)
}

pub(crate) fn current_epoch_ms() -> Result<u64, CoreError> {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .ok()
        .and_then(|duration| u64::try_from(duration.as_millis()).ok())
        .ok_or_else(|| {
            CoreError::new(
                ErrorKind::Internal,
                "system clock is outside the supported range",
                true,
            )
        })
}
