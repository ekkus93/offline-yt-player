//! Adding a subtitle file to a video that is already in the Library. This mirrors adding an
//! audio language (ADR 0008): one file, its own download, freshly resolved links.

use crate::audio_language_add::{completed_item, current_epoch_ms, refusal};
use crate::subtitle_inventory::subtitle_file_state;
use crate::{
    Compatibility, CoreError, DownloadPlan, DownloadState, DurableDownloadWorkItem,
    DurableDownloadWorkStore, ErrorKind, FfiAudioFileState, LibraryItem, LibraryStore, LocalAsset,
    MediaKind, MediaSource, QualityChoice,
};
use futures::executor::block_on;
use sha2::{Digest, Sha256};
use std::path::Path;
use std::sync::Arc;

#[cfg(test)]
mod tests;

/// Marks the plan of a repair. The worker attaches its file only while the item still
/// stores the subtitles, so a removal cannot be undone by a download already queued.
pub(crate) const REPAIR_CHOICE_ID: &str = "subtitle-repair";
const ADD_CHOICE_ID: &str = "subtitle";

/// Queues the download of one subtitle track and returns its job id, or the id of the
/// download already under way. `None` when a concurrent change won and nothing was queued.
///
/// `select` is injected so that tests resolve against fixtures.
pub(crate) fn add_subtitle(
    library: &LibraryStore,
    database_path: &Path,
    item_id: &str,
    track_id: &str,
    select: impl FnOnce(&str) -> Result<Arc<dyn MediaSource>, CoreError>,
) -> Result<Option<String>, CoreError> {
    let item = completed_item(library, item_id, "subtitles")?;
    if stored_subtitle(&item, track_id).is_some() {
        return Err(refusal(
            ErrorKind::InvalidInput,
            "this video already has these subtitles",
        ));
    }
    queue_download(
        library,
        database_path,
        &item,
        track_id,
        None,
        earlier_downloads(library, item_id, track_id)?,
        select,
    )
}

/// Queues a fresh download of stored subtitles whose file is confirmed missing or damaged.
/// Subtitles that are not stored but have an earlier download are added again, so one call
/// covers every retry. Returns as `add_subtitle` does.
pub(crate) fn repair_subtitle(
    library: &LibraryStore,
    database_path: &Path,
    library_root: &Path,
    item_id: &str,
    track_id: &str,
    select: impl FnOnce(&str) -> Result<Arc<dyn MediaSource>, CoreError>,
) -> Result<Option<String>, CoreError> {
    let item = completed_item(library, item_id, "subtitles")?;
    let stored = stored_subtitle(&item, track_id);
    let earlier = earlier_downloads(library, item_id, track_id)?;
    match stored {
        Some(asset) => require_repairable(library_root, &item, asset)?,
        None if matches!(earlier, Earlier::Finished(ref rows) if rows.is_empty()) => {
            return Err(refusal(
                ErrorKind::MissingAsset,
                "These subtitles were not found",
            ));
        }
        None => {}
    }
    queue_download(
        library,
        database_path,
        &item,
        track_id,
        stored.map(|asset| (asset, library_root)),
        earlier,
        select,
    )
}

fn stored_subtitle<'a>(item: &'a LibraryItem, track_id: &str) -> Option<&'a LocalAsset> {
    item.assets.iter().find(|asset| {
        asset.kind == MediaKind::Subtitle
            && crate::subtitle::subtitle_track_of(&asset.asset_id)
                .is_some_and(|(_, track)| track == track_id)
    })
}

fn require_repairable(
    library_root: &Path,
    item: &LibraryItem,
    asset: &LocalAsset,
) -> Result<(), CoreError> {
    match subtitle_file_state(library_root, item, asset) {
        FfiAudioFileState::Missing | FfiAudioFileState::Damaged => Ok(()),
        FfiAudioFileState::Present | FfiAudioFileState::NotSaved => Err(refusal(
            ErrorKind::InvalidInput,
            "these subtitles are already saved",
        )),
        FfiAudioFileState::Inaccessible => Err(CoreError::new(
            ErrorKind::Persistence,
            "this subtitle file cannot be checked right now",
            true,
        )),
        FfiAudioFileState::UnsafePath => Err(unsafe_path()),
    }
}

fn unsafe_path() -> CoreError {
    refusal(
        ErrorKind::InvalidInput,
        "these subtitles have an unsafe file path and cannot be repaired",
    )
}

/// The downloads of this track already recorded: one under way, or the finished ones that a
/// fresh download replaces.
enum Earlier {
    Active(String),
    Finished(Vec<(String, DownloadState)>),
}

fn earlier_downloads(
    library: &LibraryStore,
    item_id: &str,
    track_id: &str,
) -> Result<Earlier, CoreError> {
    let mut finished = Vec::new();
    for snapshot in library.load_download_snapshots()? {
        let same = crate::parse_subtitle_job_id(&snapshot.job_id)
            .is_some_and(|job| job.item_id == item_id && job.track_id == track_id);
        if !same {
            continue;
        }
        match snapshot.state {
            DownloadState::Failed | DownloadState::Canceled | DownloadState::Completed => {
                finished.push((snapshot.job_id, snapshot.state));
            }
            DownloadState::Queued
            | DownloadState::Resolving
            | DownloadState::Downloading
            | DownloadState::Verifying
            | DownloadState::RetryWait
            | DownloadState::Paused => return Ok(Earlier::Active(snapshot.job_id)),
        }
    }
    Ok(Earlier::Finished(finished))
}

/// Where a new subtitle file goes: beside the video, in a name of its own. A language alone
/// would not do, since a video can hold written and generated subtitles of one language.
fn new_relative_path(
    item: &LibraryItem,
    language: &str,
    asset_id: &str,
    extension: &str,
) -> Result<String, CoreError> {
    let primary = item
        .assets
        .iter()
        .find(|asset| asset.kind == MediaKind::Video)
        .or_else(|| {
            item.assets
                .iter()
                .find(|asset| asset.kind == MediaKind::Audio)
        })
        .and_then(|asset| Path::new(&asset.relative_path).parent())
        .ok_or_else(|| {
            refusal(
                ErrorKind::MissingAsset,
                "this video has no media file to add subtitles to",
            )
        })?;
    let digest = format!("{:x}", Sha256::digest(asset_id.as_bytes()));
    Ok(primary
        .join("subtitles")
        .join(format!(
            "{}-{}.{extension}",
            crate::security::sanitize_filename(language),
            &digest[..16]
        ))
        .to_string_lossy()
        .into_owned())
}

/// Resolves the source for a fresh link and queues the one file. `repair` names the stored
/// file that the download replaces.
fn queue_download(
    library: &LibraryStore,
    database_path: &Path,
    item: &LibraryItem,
    track_id: &str,
    repair: Option<(&LocalAsset, &Path)>,
    earlier: Earlier,
    select: impl FnOnce(&str) -> Result<Arc<dyn MediaSource>, CoreError>,
) -> Result<Option<String>, CoreError> {
    let item_id = item.item_id.as_str();
    let earlier = match earlier {
        // Asked twice: the one download stands, and no network request is spent.
        Earlier::Active(job_id) => return Ok(Some(job_id)),
        Earlier::Finished(rows) => rows,
    };

    let source = select(item_id)?;
    let media = block_on(source.resolve(item_id))?;
    let mut asset = block_on(source.plan_subtitle(&media, track_id))?;
    let Some((language, planned_track)) = crate::subtitle::subtitle_track_of(&asset.asset_id)
    else {
        return Err(source_did_not_describe());
    };
    if asset.kind != MediaKind::Subtitle || planned_track != track_id {
        return Err(source_did_not_describe());
    }
    let extension = Path::new(&asset.relative_path)
        .extension()
        .and_then(|extension| extension.to_str())
        .ok_or_else(source_did_not_describe)?;
    asset.relative_path = new_relative_path(item, language, &asset.asset_id, extension)?;
    if let Some((stored, library_root)) = repair {
        // The same track must fill the same record, whatever the source calls it now.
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
        if subtitle_file_state(library_root, item, &target) == FfiAudioFileState::UnsafePath {
            return Err(unsafe_path());
        }
    }
    crate::security::validate_relative_library_path(&asset.relative_path)?;

    let job_id = crate::subtitle_job_id(item_id, &asset.asset_id);
    let is_its_own_job = crate::parse_subtitle_job_id(&job_id)
        .is_some_and(|job| job.item_id == item_id && job.track_id == track_id);
    if !is_its_own_job {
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
        if !library.discard_download_records_if_state(&old_job_id, state)? {
            return Ok(None);
        }
    }
    // Checked inside the enqueue: a video or subtitles removed meanwhile stay removed.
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
        "source did not describe the subtitles",
    )
}
