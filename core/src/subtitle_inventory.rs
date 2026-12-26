//! What an item stores of its subtitles, and what is wrong with each file. A stored subtitle
//! stays listed when its file is gone, so the app can repair or remove it.

use crate::audio_inventory::audio_file_state;
use crate::{
    CoreError, DownloadState, DurableDownloadWorkStore, FfiAudioFileState, LibraryItem,
    LibraryStore, LocalAsset, MediaKind,
};
use std::path::Path;

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiSubtitleInventoryTrack {
    pub track_id: String,
    pub language: String,
    /// The source's name for the track; absent when none was stored.
    pub display_name: Option<String>,
    /// True only when the source marked the track as automatically generated.
    pub auto_generated: bool,
    /// The same states, with the same rules, as an audio language's file.
    pub file_state: FfiAudioFileState,
    /// The recorded size of a stored file, else the size its download expects.
    pub size_bytes: Option<u64>,
    /// The unfinished, failed or canceled download of this track, if there is one.
    pub download_job_id: Option<String>,
    pub download_state: Option<crate::ffi::FfiDownloadState>,
    pub download_error: Option<crate::ffi::FfiError>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiLibrarySubtitleInventory {
    pub item_id: String,
    pub tracks: Vec<FfiSubtitleInventoryTrack>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiLibrarySubtitleInventoryResult {
    pub items: Vec<FfiLibrarySubtitleInventory>,
    pub error_message: Option<String>,
}

/// The rules of an audio file, and a file that does not start as its format requires counts
/// as damaged.
pub(crate) fn subtitle_file_state(
    library_root: &Path,
    item: &LibraryItem,
    asset: &LocalAsset,
) -> FfiAudioFileState {
    let state = audio_file_state(library_root, item, asset);
    if state == FfiAudioFileState::Present
        && !crate::subtitle::subtitle_file_is_readable(
            &library_root.join(&asset.relative_path),
            asset.mime_type.as_deref(),
        )
    {
        return FfiAudioFileState::Damaged;
    }
    state
}

/// The inventory of every completed item that stores, or is downloading, subtitles.
pub(crate) fn library_subtitle_inventory(
    library: &LibraryStore,
    database_path: &Path,
    library_root: &Path,
) -> Result<Vec<FfiLibrarySubtitleInventory>, CoreError> {
    let items = library.list(None)?;
    let downloads = library.load_download_snapshots()?;
    let work = DurableDownloadWorkStore::open(database_path)?;
    let mut inventory = Vec::new();
    for item in items.iter().filter(|item| item.completed) {
        // A completed download says nothing about what is stored now.
        let mut pending: Vec<_> = downloads
            .iter()
            .filter(|snapshot| snapshot.state != DownloadState::Completed)
            .filter_map(|snapshot| {
                crate::parse_subtitle_job_id(&snapshot.job_id)
                    .filter(|job| job.item_id == item.item_id)
                    .map(|job| (job, snapshot))
            })
            .collect();
        let mut tracks = Vec::new();
        for asset in &item.assets {
            if asset.kind != MediaKind::Subtitle {
                continue;
            }
            let Some((language, track_id)) = crate::subtitle::subtitle_track_of(&asset.asset_id)
            else {
                continue;
            };
            let download = pending
                .iter()
                .position(|(job, _)| job.track_id == track_id)
                .map(|index| pending.remove(index).1);
            let label = asset.audio_label.as_ref();
            tracks.push(FfiSubtitleInventoryTrack {
                track_id: track_id.into(),
                language: language.into(),
                display_name: label
                    .map(|label| label.display_name.clone())
                    .filter(|name| !name.is_empty()),
                auto_generated: label.is_some_and(|label| label.auto_generated),
                file_state: subtitle_file_state(library_root, item, asset),
                size_bytes: Some(asset.bytes),
                download_job_id: download.map(|row| row.job_id.clone()),
                download_state: download.map(|row| row.state.into()),
                download_error: download
                    .and_then(|row| row.last_error.as_ref())
                    .map(crate::ffi::FfiError::from),
            });
        }
        for (job, snapshot) in pending {
            // An unreadable plan must not hide the download.
            let planned = work
                .load_one(&snapshot.job_id)
                .ok()
                .flatten()
                .and_then(|work| work.plan.assets.into_iter().next());
            let label = planned
                .as_ref()
                .and_then(|asset| asset.audio_label.as_ref());
            tracks.push(FfiSubtitleInventoryTrack {
                track_id: job.track_id,
                language: job.language,
                display_name: label
                    .map(|label| label.display_name.clone())
                    .filter(|name| !name.is_empty()),
                auto_generated: label.is_some_and(|label| label.auto_generated),
                file_state: FfiAudioFileState::NotSaved,
                size_bytes: planned
                    .and_then(|asset| asset.expected_bytes)
                    .or(snapshot.total_bytes),
                download_job_id: Some(snapshot.job_id.clone()),
                download_state: Some(snapshot.state.into()),
                download_error: snapshot.last_error.as_ref().map(crate::ffi::FfiError::from),
            });
        }
        if !tracks.is_empty() {
            inventory.push(FfiLibrarySubtitleInventory {
                item_id: item.item_id.clone(),
                tracks,
            });
        }
    }
    Ok(inventory)
}
