//! What an item stores of its extra audio languages, and what is wrong with each (ADR 0008).
//! This is separate from the files safe to play: a stored language stays listed when its
//! file is gone, so the app can repair or remove it.

use crate::{
    CoreError, DownloadState, DurableDownloadWorkStore, LibraryItem, LibraryStore, LocalAsset,
};
use std::io::ErrorKind as IoErrorKind;
use std::path::{Component, Path, PathBuf};

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiAudioFileState {
    /// A regular file of the recorded size inside the item's directory.
    Present,
    /// Confirmed absent. Repairable.
    Missing,
    /// A regular file whose size is not the recorded one. Repairable.
    Damaged,
    /// The file or the library directory could not be checked (permission or I/O error,
    /// or storage that is not there). This is no proof that the file was deleted.
    Inaccessible,
    /// A link, a non-file, a path outside the item's directory, or a path that another
    /// file of the item uses. Never play it.
    UnsafePath,
    /// Nothing is stored; only a download of this language exists.
    NotSaved,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiAudioInventoryTrack {
    pub track_id: String,
    pub language: String,
    pub display_name: Option<String>,
    pub file_state: FfiAudioFileState,
    /// The recorded size of a stored language, else the size its download expects.
    pub size_bytes: Option<u64>,
    /// The unfinished, failed or canceled download of this language, if there is one.
    pub download_job_id: Option<String>,
    pub download_state: Option<crate::ffi::FfiDownloadState>,
    pub download_error: Option<crate::ffi::FfiError>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiLibraryAudioInventory {
    pub item_id: String,
    pub tracks: Vec<FfiAudioInventoryTrack>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiLibraryAudioInventoryResult {
    pub items: Vec<FfiLibraryAudioInventory>,
    pub error_message: Option<String>,
}

/// The state of one stored file of `item`. Nothing is followed through a link and nothing
/// is written.
pub(crate) fn audio_file_state(
    library_root: &Path,
    item: &LibraryItem,
    asset: &LocalAsset,
) -> FfiAudioFileState {
    use FfiAudioFileState::{Damaged, Inaccessible, Missing, Present, UnsafePath};

    let relative = normalized(&asset.relative_path);
    let inside_item = crate::deletion::owned_item_directory(&item.item_id)
        .is_ok_and(|directory| relative.starts_with(&directory) && relative != directory);
    let shared = item.assets.iter().any(|other| {
        other.asset_id != asset.asset_id && normalized(&other.relative_path) == relative
    });
    if crate::security::validate_relative_library_path(&asset.relative_path).is_err()
        || !inside_item
        || shared
    {
        return UnsafePath;
    }
    match std::fs::symlink_metadata(library_root) {
        Ok(metadata) if metadata.is_dir() => {}
        Ok(_) => return UnsafePath,
        Err(_) => return Inaccessible,
    }
    let mut path = library_root.to_path_buf();
    let mut found = None;
    for component in relative.components() {
        path.push(component.as_os_str());
        match std::fs::symlink_metadata(&path) {
            Ok(metadata) if metadata.file_type().is_symlink() => return UnsafePath,
            Ok(metadata) => found = Some(metadata),
            Err(error) if error.kind() == IoErrorKind::NotFound => return Missing,
            Err(_) => return Inaccessible,
        }
    }
    match found {
        Some(metadata) if metadata.is_file() => match std::fs::File::open(&path) {
            Ok(_) if metadata.len() == asset.bytes => Present,
            Ok(_) => Damaged,
            Err(error) if error.kind() == IoErrorKind::NotFound => Missing,
            Err(_) => Inaccessible,
        },
        _ => UnsafePath,
    }
}

fn normalized(relative_path: &str) -> PathBuf {
    Path::new(relative_path)
        .components()
        .filter(|component| !matches!(component, Component::CurDir))
        .collect()
}

/// The inventory of every completed item that stores, or is downloading, an extra language.
pub(crate) fn library_audio_inventory(
    library: &LibraryStore,
    database_path: &Path,
    library_root: &Path,
) -> Result<Vec<FfiLibraryAudioInventory>, CoreError> {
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
                crate::parse_audio_language_job_id(&snapshot.job_id)
                    .filter(|job| job.item_id == item.item_id)
                    .map(|job| (job, snapshot))
            })
            .collect();
        let mut tracks = Vec::new();
        for asset in &item.assets {
            let Some(identity) = crate::local_audio_track_identity(asset) else {
                continue;
            };
            let download = pending
                .iter()
                .position(|(job, _)| job.track_id == identity.track_id)
                .map(|index| pending.remove(index).1);
            tracks.push(FfiAudioInventoryTrack {
                track_id: identity.track_id,
                language: identity.language,
                display_name: asset
                    .audio_label
                    .as_ref()
                    .map(|label| label.display_name.clone()),
                file_state: audio_file_state(library_root, item, asset),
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
            tracks.push(FfiAudioInventoryTrack {
                track_id: job.track_id,
                language: job.language,
                display_name: planned
                    .as_ref()
                    .and_then(|asset| asset.audio_label.as_ref())
                    .map(|label| label.display_name.clone()),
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
            inventory.push(FfiLibraryAudioInventory {
                item_id: item.item_id.clone(),
                tracks,
            });
        }
    }
    Ok(inventory)
}
