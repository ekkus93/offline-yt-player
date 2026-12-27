use crate::persistence::AttachmentChange;
use crate::resume::resume_metadata_path;
use crate::{CoreError, DownloadState, ErrorKind, LibraryItem, LibraryStore};
use sha2::{Digest, Sha256};
use std::path::{Component, Path, PathBuf};

/// Deletes every persisted asset owned by `item_id` before removing its library metadata.
///
/// The operation is intentionally retryable after interruption: already-missing files count as
/// deleted, while metadata is retained until all remaining owned files, transfer partials, and
/// resume sidecars have been removed. This makes a partial delete explicit and lets the same
/// operation reconcile it on the next attempt.
pub fn delete_library_item_owned_assets(
    store: &LibraryStore,
    library_root: &Path,
    item_id: &str,
) -> Result<Option<LibraryItem>, CoreError> {
    let _publication = crate::publication::lock();
    let item = match store.get(item_id)? {
        Some(item) => item,
        None => return Ok(None),
    };

    let canonical_root = canonical_library_root(library_root)?;
    // Validate every asset's namespace before any deletion, including partials
    // and resume sidecars. Being inside library_root does not prove ownership.
    let owned_directory = owned_item_directory(item_id)?;
    for asset in &item.assets {
        validate_owned_asset_path(&owned_directory, &asset.relative_path)?;
    }
    for asset in &item.assets {
        validate_delete_path(&asset.relative_path)?;
        for path in asset_file_paths(library_root, &asset.relative_path) {
            remove_owned_file(library_root, &canonical_root, &path)?;
        }
    }

    store.delete(item_id)
}

/// Removes one extra audio language from a completed item (ADR 0008): its file, transfer
/// partial, resume sidecar, asset row, and any download of that language that is not
/// running. A language that only has such a download (it failed) is removed the same way.
/// The original audio and every other asset are never touched.
///
/// Like item deletion, the row outlives the files, so an interrupted removal can be
/// repeated.
pub fn delete_library_item_audio_language(
    store: &LibraryStore,
    library_root: &Path,
    item_id: &str,
    track_id: &str,
) -> Result<(), CoreError> {
    // A language's file is never removed while one is being published.
    let publication = crate::publication::lock();
    store.change_attachments(|change| {
        let item = removable_audio_item(change, item_id, track_id)?;
        delete_audio_language(change, library_root, &item, track_id)
    })?;
    drop(publication);
    after_attachment_removed(store, library_root, item_id);
    Ok(())
}

/// What became of removing a language that others were to replace.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ReplacedAudioRemoval {
    Removed,
    /// Nothing was deleted: these replacements are not all on this phone and playable.
    NotReady(Vec<String>),
}

/// Removes an extra audio language only while every language that replaces it is stored for
/// the same item, its file is there and sound, and no download of it is still unfinished.
/// The check and the removal are one change to the Library: nothing else can change it in
/// between.
pub fn delete_replaced_library_item_audio_language(
    store: &LibraryStore,
    library_root: &Path,
    item_id: &str,
    track_id: &str,
    replacement_track_ids: &[String],
) -> Result<ReplacedAudioRemoval, CoreError> {
    if replacement_track_ids.is_empty() || replacement_track_ids.iter().any(|id| id == track_id) {
        return Err(CoreError::new(
            ErrorKind::InvalidInput,
            "choose the replacement languages again",
            false,
        ));
    }
    // Held across the check and the removal, so no publication lands between them.
    let _publication = crate::publication::lock();
    let outcome = store.change_attachments(|change| {
        let item = removable_audio_item(change, item_id, track_id)?;
        let downloads = change.download_snapshots()?;
        let not_ready: Vec<String> = replacement_track_ids
            .iter()
            .filter(|replacement| {
                let playable = item.assets.iter().any(|asset| {
                    crate::local_audio_track_identity(asset)
                        .is_some_and(|identity| identity.track_id == **replacement)
                        && crate::audio_inventory::audio_file_state(library_root, &item, asset)
                            == crate::FfiAudioFileState::Present
                });
                let unfinished = downloads.iter().any(|snapshot| {
                    !matches!(
                        snapshot.state,
                        DownloadState::Completed | DownloadState::Failed | DownloadState::Canceled
                    ) && is_audio_download_of(&snapshot.job_id, item_id, replacement)
                });
                !playable || unfinished
            })
            .cloned()
            .collect();
        if !not_ready.is_empty() {
            return Ok(ReplacedAudioRemoval::NotReady(not_ready));
        }
        delete_audio_language(change, library_root, &item, track_id)?;
        Ok(ReplacedAudioRemoval::Removed)
    })?;
    if outcome == ReplacedAudioRemoval::Removed {
        after_attachment_removed(store, library_root, item_id);
    }
    Ok(outcome)
}

fn is_audio_download_of(job_id: &str, item_id: &str, track_id: &str) -> bool {
    crate::parse_audio_language_job_id(job_id)
        .is_some_and(|job| job.item_id == item_id && job.track_id == track_id)
}

fn completed_item(
    change: &AttachmentChange<'_>,
    item_id: &str,
    incomplete: &str,
) -> Result<LibraryItem, CoreError> {
    let item = change
        .item(item_id)?
        .ok_or_else(|| not_found("Library item was not found"))?;
    if !item.completed {
        return Err(CoreError::new(ErrorKind::InvalidInput, incomplete, false));
    }
    Ok(item)
}

fn removable_audio_item(
    change: &AttachmentChange<'_>,
    item_id: &str,
    track_id: &str,
) -> Result<LibraryItem, CoreError> {
    let item = completed_item(
        change,
        item_id,
        "audio languages can only be removed from a completed item",
    )?;
    let is_original = track_id == crate::ORIGINAL_AUDIO_ASSET_ID
        || item.assets.iter().any(|asset| {
            asset.asset_id == crate::ORIGINAL_AUDIO_ASSET_ID
                && asset
                    .audio_label
                    .as_ref()
                    .is_some_and(|label| label.track_id == track_id)
        });
    if is_original {
        return Err(CoreError::new(
            ErrorKind::InvalidInput,
            "the original audio cannot be removed",
            false,
        ));
    }
    Ok(item)
}

fn delete_audio_language(
    change: &AttachmentChange<'_>,
    library_root: &Path,
    item: &LibraryItem,
    track_id: &str,
) -> Result<(), CoreError> {
    delete_added_track(
        change,
        library_root,
        item,
        |asset| {
            crate::local_audio_track_identity(asset)
                .is_some_and(|identity| identity.track_id == track_id)
        },
        |job_id| is_audio_download_of(job_id, &item.item_id, track_id),
        &AUDIO_REMOVAL,
    )
}

fn after_attachment_removed(store: &LibraryStore, library_root: &Path, item_id: &str) {
    crate::startup_reconciliation::discard_asset_recovery_record_if_healthy(
        store,
        library_root,
        item_id,
    );
}

/// Removes one subtitle file from a completed item: the file, its partial and resume
/// sidecar, its record and any download of it that is not running. A subtitle that only has
/// such a download (it failed) is removed the same way. No other asset is ever touched.
pub fn delete_library_item_subtitle(
    store: &LibraryStore,
    library_root: &Path,
    item_id: &str,
    track_id: &str,
) -> Result<(), CoreError> {
    store.change_attachments(|change| {
        let item = completed_item(
            change,
            item_id,
            "subtitles can only be removed from a completed item",
        )?;
        delete_added_track(
            change,
            library_root,
            &item,
            |asset| {
                asset.kind == crate::MediaKind::Subtitle
                    && crate::subtitle::subtitle_track_of(&asset.asset_id)
                        .is_some_and(|(_, track)| track == track_id)
            },
            |job_id| {
                crate::parse_subtitle_job_id(job_id)
                    .is_some_and(|job| job.item_id == item_id && job.track_id == track_id)
            },
            &SUBTITLE_REMOVAL,
        )
    })?;
    after_attachment_removed(store, library_root, item_id);
    Ok(())
}

struct RemovalWording {
    missing: &'static str,
    busy: &'static str,
    shared_path: &'static str,
}

const AUDIO_REMOVAL: RemovalWording = RemovalWording {
    missing: "Audio language was not found",
    busy: "this audio language is downloading; cancel its download first",
    shared_path: "audio language path belongs to another asset of the item",
};

const SUBTITLE_REMOVAL: RemovalWording = RemovalWording {
    missing: "These subtitles were not found",
    busy: "these subtitles are downloading; cancel the download first",
    shared_path: "subtitle path belongs to another asset of the item",
};

fn delete_added_track(
    change: &AttachmentChange<'_>,
    library_root: &Path,
    item: &crate::LibraryItem,
    is_target: impl Fn(&crate::LocalAsset) -> bool,
    is_its_download: impl Fn(&str) -> bool,
    wording: &RemovalWording,
) -> Result<(), CoreError> {
    let item_id = item.item_id.as_str();
    let busy = || CoreError::new(ErrorKind::InvalidInput, wording.busy, true);
    let (targets, kept): (Vec<_>, Vec<_>) = item.assets.iter().partition(|asset| is_target(asset));
    let downloads: Vec<_> = change
        .download_snapshots()?
        .into_iter()
        .filter(|snapshot| is_its_download(&snapshot.job_id))
        .collect();
    if targets.is_empty() && downloads.is_empty() {
        return Err(not_found(wording.missing));
    }
    // A running transfer would write its file again, or add it back to the item.
    if downloads.iter().any(|snapshot| {
        matches!(
            snapshot.state,
            DownloadState::Resolving | DownloadState::Downloading | DownloadState::Verifying
        )
    }) {
        return Err(busy());
    }

    let mut relative_paths: Vec<String> = targets
        .iter()
        .map(|asset| asset.relative_path.clone())
        .collect();
    for snapshot in &downloads {
        if let Some(planned) = change.planned_asset_paths(&snapshot.job_id)? {
            relative_paths.extend(planned);
        }
    }
    // Every path is checked before anything is deleted or discarded.
    let canonical_root = canonical_library_root(library_root)?;
    let owned_directory = owned_item_directory(item_id)?;
    let kept: Vec<PathBuf> = kept
        .iter()
        .map(|asset| normalized(&asset.relative_path))
        .collect();
    let mut files = Vec::new();
    for relative_path in &relative_paths {
        validate_owned_asset_path(&owned_directory, relative_path)?;
        if kept.contains(&normalized(relative_path)) {
            return Err(CoreError::new(
                ErrorKind::InvalidInput,
                wording.shared_path,
                false,
            ));
        }
        for path in asset_file_paths(library_root, relative_path) {
            owned_parent_exists(library_root, &canonical_root, &path)?;
            files.push(path);
        }
    }

    // The queue row goes first, so no worker can claim a download whose files are going.
    for snapshot in &downloads {
        if !change.discard_download_records_if_state(&snapshot.job_id, snapshot.state)? {
            return Err(busy());
        }
    }
    for path in &files {
        remove_owned_file(library_root, &canonical_root, path)?;
    }
    for asset in targets {
        change.delete_asset(item_id, &asset.asset_id)?;
    }
    Ok(())
}

/// Drops every audio language and subtitle download of an item that has left the Library, in whatever
/// state, with its partial file and resume sidecar. A running one is stopped by its worker,
/// which finds the item gone and clears anything it wrote after this.
///
/// The item is already gone, so this is best effort: what cannot be removed now is left to
/// the startup cleanup.
pub(crate) fn discard_removed_item_language_downloads(
    store: &LibraryStore,
    library_root: &Path,
    item_id: &str,
) {
    let Ok(snapshots) = store.load_download_snapshots() else {
        return;
    };
    for snapshot in snapshots {
        let belongs = crate::subtitle::parse_attached_job_id(&snapshot.job_id)
            .is_some_and(|job| job.item_id == item_id);
        if belongs {
            let _ = discard_language_download(store, library_root, item_id, snapshot);
        }
    }
}

fn discard_language_download(
    store: &LibraryStore,
    library_root: &Path,
    item_id: &str,
    mut snapshot: crate::DurableDownloadSnapshot,
) -> Result<(), CoreError> {
    let _publication = crate::publication::lock();
    // Discarding the records also drops the plan that names the files.
    let planned = store.planned_asset_paths(&snapshot.job_id)?;
    // A worker may move the row on between the read and the delete.
    for _ in 0..16 {
        if store.discard_download_records_if_state(&snapshot.job_id, snapshot.state)? {
            break;
        }
        match store
            .load_download_snapshots()?
            .into_iter()
            .find(|row| row.job_id == snapshot.job_id)
        {
            Some(current) => snapshot = current,
            None => break,
        }
    }
    delete_language_download_files(library_root, item_id, &planned.unwrap_or_default())
}

/// Deletes what an audio language download of `item_id` wrote: the file, its partial and
/// the resume sidecar. Only paths inside the item's own directory are touched.
pub(crate) fn delete_language_download_files(
    library_root: &Path,
    item_id: &str,
    relative_paths: &[String],
) -> Result<(), CoreError> {
    let canonical_root = canonical_library_root(library_root)?;
    let owned_directory = owned_item_directory(item_id)?;
    for relative_path in relative_paths {
        validate_owned_asset_path(&owned_directory, relative_path)?;
        for path in asset_file_paths(library_root, relative_path) {
            remove_owned_file(library_root, &canonical_root, &path)?;
        }
    }
    Ok(())
}

/// Deletes the partial and resume sidecar of one planned file of `job_id`, and nothing
/// else. A path outside the download's own directory, or behind a link, is left alone.
pub(crate) fn delete_transfer_files(
    library_root: &Path,
    job_id: &str,
    relative_path: &str,
) -> Result<(), CoreError> {
    let item_id = crate::subtitle::parse_attached_job_id(job_id)
        .map_or_else(|| job_id.to_owned(), |job| job.item_id);
    validate_owned_asset_path(&owned_item_directory(&item_id)?, relative_path)?;
    let canonical_root = canonical_library_root(library_root)?;
    let [_, partial, resume, _] = asset_file_paths(library_root, relative_path);
    remove_owned_file(library_root, &canonical_root, &partial)?;
    remove_owned_file(library_root, &canonical_root, &resume)
}

/// Deletes what a removed download wrote: each planned file, its partial and the resume
/// sidecar. A file the Library holds is kept (its partial and sidecar still go). A path
/// outside the download's own directory, or behind a link, is never followed.
pub(crate) fn delete_removed_download_files(
    library_root: &Path,
    job_id: &str,
    files: &[(String, bool)],
) -> Result<(), CoreError> {
    let item_id = crate::subtitle::parse_attached_job_id(job_id)
        .map_or_else(|| job_id.to_owned(), |job| job.item_id);
    let Ok(owned_directory) = owned_item_directory(&item_id) else {
        return Ok(());
    };
    if files.is_empty() {
        return Ok(());
    }
    let canonical_root = canonical_library_root(library_root)?;
    for (relative_path, in_library) in files {
        if validate_owned_asset_path(&owned_directory, relative_path).is_err() {
            continue;
        }
        let paths = asset_file_paths(library_root, relative_path);
        for path in paths.iter().skip(usize::from(*in_library)) {
            match remove_owned_file(library_root, &canonical_root, path) {
                Err(error) if error.kind != ErrorKind::InvalidInput => return Err(error),
                _ => {}
            }
        }
    }
    Ok(())
}

fn not_found(message: &str) -> CoreError {
    CoreError::new(ErrorKind::MissingAsset, message, false)
}

fn canonical_library_root(library_root: &Path) -> Result<PathBuf, CoreError> {
    // The root itself must be an owned directory. Canonicalizing a symbolic
    // link first would redefine an external directory as our deletion boundary.
    // Keep all file/sidecar operations and metadata untouched on invalid roots.
    match std::fs::symlink_metadata(library_root) {
        Ok(metadata) if metadata.file_type().is_symlink() || !metadata.is_dir() => {
            return Err(CoreError::new(
                ErrorKind::InvalidInput,
                "library root must be a real directory, not a symlink",
                false,
            ));
        }
        Ok(_) => {}
        Err(error) => return Err(delete_io_error(error)),
    }
    std::fs::canonicalize(library_root).map_err(delete_io_error)
}

fn normalized(relative_path: &str) -> PathBuf {
    Path::new(relative_path)
        .components()
        .filter_map(|component| match component {
            Component::Normal(name) => Some(name),
            _ => None,
        })
        .collect()
}

fn validate_owned_asset_path(owned_directory: &Path, relative_path: &str) -> Result<(), CoreError> {
    validate_delete_path(relative_path)?;
    let normalized_path = normalized(relative_path);
    if !normalized_path.starts_with(owned_directory) || normalized_path == owned_directory {
        return Err(CoreError::new(
            ErrorKind::InvalidInput,
            "asset path does not belong to the selected library item",
            false,
        ));
    }
    Ok(())
}

/// The asset file, its transfer partial, the partial's resume sidecar and a file set aside
/// while it was being replaced. The asset file stays first.
fn asset_file_paths(library_root: &Path, relative_path: &str) -> [PathBuf; 4] {
    let asset_path = library_root.join(relative_path);
    let partial_path = transfer_partial_path(&asset_path);
    let resume_path = resume_metadata_path(&partial_path);
    let aside_path = crate::publication::aside_path(&asset_path);
    [asset_path, partial_path, resume_path, aside_path]
}

pub(crate) fn owned_item_directory(item_id: &str) -> Result<PathBuf, CoreError> {
    if crate::security::validate_http_url(item_id).is_ok() {
        // The durable URL job ID owns a hashed namespace, not the media ID.
        let digest = Sha256::digest(item_id.as_bytes());
        return Ok(PathBuf::from("items").join(format!("by-job-{digest:x}")));
    }
    let mut components = Path::new(item_id).components();
    match (components.next(), components.next()) {
        (Some(Component::Normal(name)), None) if !name.is_empty() => {
            // This namespace is reserved for URL-owned downloads. Otherwise
            // a forged non-URL item ID could impersonate a URL item's digest
            // and delete its media while staying inside the library root.
            if item_id.strip_prefix("by-job-").is_some_and(|suffix| {
                suffix.len() == 64 && suffix.bytes().all(|b| b.is_ascii_hexdigit())
            }) {
                return Err(CoreError::new(
                    ErrorKind::InvalidInput,
                    "hashed URL download directory is reserved",
                    false,
                ));
            }
            Ok(PathBuf::from("items").join(name))
        }
        _ => Err(CoreError::new(
            ErrorKind::InvalidInput,
            "library item ID is not a safe single directory name",
            false,
        )),
    }
}

fn remove_owned_file(
    library_root: &Path,
    canonical_root: &Path,
    path: &Path,
) -> Result<(), CoreError> {
    if !owned_parent_exists(library_root, canonical_root, path)? {
        return Ok(());
    }
    match std::fs::remove_file(path) {
        Ok(()) => Ok(()),
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => Ok(()),
        Err(error) => Err(delete_io_error(error)),
    }
}

/// Refuses a path whose parent leaves the library or passes through a link. `false` when
/// the parent does not exist, so there is nothing to delete.
fn owned_parent_exists(
    library_root: &Path,
    canonical_root: &Path,
    path: &Path,
) -> Result<bool, CoreError> {
    let Some(parent) = path.parent() else {
        return Err(CoreError::new(
            ErrorKind::InvalidInput,
            "asset path has no parent",
            false,
        ));
    };
    // Canonical containment alone does not prove ownership. An alias
    // inside the root may resolve to a different library item's directory.
    let relative_parent = parent.strip_prefix(library_root).map_err(|_| {
        CoreError::new(
            ErrorKind::InvalidInput,
            "asset path escapes the library root",
            false,
        )
    })?;
    let mut current = library_root.to_path_buf();
    for component in relative_parent.components() {
        if let Component::Normal(name) = component {
            current.push(name);
            match std::fs::symlink_metadata(&current) {
                Ok(meta) if meta.file_type().is_symlink() => {
                    return Err(CoreError::new(
                        ErrorKind::InvalidInput,
                        "asset parent must not traverse a symbolic link",
                        false,
                    ));
                }
                Ok(_) => {}
                Err(err) if err.kind() == std::io::ErrorKind::NotFound => return Ok(false),
                Err(err) => return Err(delete_io_error(err)),
            }
        }
    }
    let canonical_parent = match std::fs::canonicalize(parent) {
        Ok(parent) => parent,
        Err(error) if error.kind() == std::io::ErrorKind::NotFound => return Ok(false),
        Err(error) => return Err(delete_io_error(error)),
    };
    if !canonical_parent.starts_with(canonical_root) {
        return Err(CoreError::new(
            ErrorKind::InvalidInput,
            "asset path escapes the selected library root",
            false,
        ));
    }
    if path.strip_prefix(library_root).is_err() {
        return Err(CoreError::new(
            ErrorKind::InvalidInput,
            "asset path escapes the selected library root",
            false,
        ));
    }
    Ok(true)
}

fn validate_delete_path(value: &str) -> Result<(), CoreError> {
    let path = Path::new(value);
    if value.is_empty()
        || path.is_absolute()
        || path.components().any(|component| {
            matches!(
                component,
                Component::ParentDir | Component::RootDir | Component::Prefix(_)
            )
        })
    {
        return Err(CoreError::new(
            ErrorKind::InvalidInput,
            "asset path must be a safe relative library path",
            false,
        ));
    }
    Ok(())
}

fn transfer_partial_path(final_path: &Path) -> PathBuf {
    let name = final_path
        .file_name()
        .and_then(|name| name.to_str())
        .unwrap_or("asset");
    final_path.with_file_name(format!(".{name}.partial"))
}

fn delete_io_error(error: std::io::Error) -> CoreError {
    CoreError::new(
        ErrorKind::Persistence,
        format!("failed to delete owned library asset: {error}"),
        false,
    )
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{LibraryItem, LocalAsset, MediaKind, SourceIdentity, THUMBNAIL_ASSET_ID};
    use tempfile::tempdir;

    fn item() -> LibraryItem {
        LibraryItem {
            item_id: "item-1".into(),
            source: SourceIdentity {
                provider: "fixture".into(),
                media_id: "source-1".into(),
                canonical_url: None,
            },
            display_title: "Test Video".into(),
            duration_ms: Some(60_000),
            quality_label: "720p".into(),
            assets: vec![
                LocalAsset {
                    audio_label: None,
                    asset_id: "video".into(),
                    kind: MediaKind::Video,
                    relative_path: "items/item-1/video.mp4".into(),
                    bytes: 4,
                    sha256: None,
                    mime_type: Some("video/mp4".into()),
                },
                LocalAsset {
                    audio_label: None,
                    asset_id: "audio".into(),
                    kind: MediaKind::Audio,
                    relative_path: "items/item-1/audio.m4a".into(),
                    bytes: 6,
                    sha256: None,
                    mime_type: Some("audio/mp4".into()),
                },
                LocalAsset {
                    audio_label: None,
                    asset_id: "z-subtitle".into(),
                    kind: MediaKind::Subtitle,
                    relative_path: "items/item-1/subtitles/en.vtt".into(),
                    bytes: 3,
                    sha256: None,
                    mime_type: Some("text/vtt".into()),
                },
                LocalAsset {
                    audio_label: None,
                    asset_id: THUMBNAIL_ASSET_ID.into(),
                    kind: MediaKind::Thumbnail,
                    relative_path: "items/item-1/thumbnails/thumbnail.jpg".into(),
                    bytes: 5,
                    sha256: None,
                    mime_type: Some("image/jpeg".into()),
                },
            ],
            created_at_epoch_ms: 1,
            playback_position_ms: 0,
            completed: true,
        }
    }

    fn persist(store: &LibraryStore, item: &LibraryItem) {
        store.promote_completed("job-1", item).unwrap();
    }

    fn write_asset_family(
        root: &Path,
        relative_path: &str,
        bytes: u64,
    ) -> (PathBuf, PathBuf, PathBuf) {
        let final_path = root.join(relative_path);
        std::fs::create_dir_all(final_path.parent().unwrap()).unwrap();
        std::fs::write(&final_path, vec![0_u8; bytes as usize]).unwrap();
        let partial_path = transfer_partial_path(&final_path);
        std::fs::write(&partial_path, b"partial bytes").unwrap();
        let resume_path = resume_metadata_path(&partial_path);
        std::fs::write(&resume_path, b"{\"sidecar\":true}").unwrap();
        (final_path, partial_path, resume_path)
    }

    #[test]
    fn removes_all_owned_assets_before_metadata() {
        let store = LibraryStore::open_in_memory().unwrap();
        let item = item();
        persist(&store, &item);
        let root = tempdir().unwrap();
        for asset in &item.assets {
            let path = root.path().join(&asset.relative_path);
            std::fs::create_dir_all(path.parent().unwrap()).unwrap();
            std::fs::write(&path, vec![0_u8; asset.bytes as usize]).unwrap();
        }

        let deleted = delete_library_item_owned_assets(&store, root.path(), "item-1")
            .unwrap()
            .unwrap();
        assert_eq!(deleted.item_id, "item-1");
        assert!(store.get("item-1").unwrap().is_none());
        for asset in &item.assets {
            assert!(!root.path().join(&asset.relative_path).exists());
        }
    }

    #[test]
    fn deleting_item_removes_managed_thumbnail_before_metadata() {
        let store = LibraryStore::open_in_memory().unwrap();
        let item = item();
        persist(&store, &item);
        let root = tempdir().unwrap();
        let thumbnail = item
            .assets
            .iter()
            .find(|asset| asset.kind == MediaKind::Thumbnail)
            .unwrap();
        let thumbnail_path = root.path().join(&thumbnail.relative_path);
        std::fs::create_dir_all(thumbnail_path.parent().unwrap()).unwrap();
        std::fs::write(&thumbnail_path, [1_u8; 5]).unwrap();

        delete_library_item_owned_assets(&store, root.path(), "item-1").unwrap();

        assert!(!thumbnail_path.exists());
        assert!(store.get("item-1").unwrap().is_none());
    }

    #[test]
    fn removes_final_partial_and_resume_sidecar_for_each_asset_kind() {
        let store = LibraryStore::open_in_memory().unwrap();
        let item = item();
        persist(&store, &item);
        let root = tempdir().unwrap();
        let owned_paths = item
            .assets
            .iter()
            .map(|asset| write_asset_family(root.path(), &asset.relative_path, asset.bytes))
            .collect::<Vec<_>>();

        delete_library_item_owned_assets(&store, root.path(), "item-1").unwrap();

        assert!(store.get("item-1").unwrap().is_none());
        for (final_path, partial_path, resume_path) in owned_paths {
            assert!(!final_path.exists(), "final asset remained: {final_path:?}");
            assert!(
                !partial_path.exists(),
                "partial asset remained: {partial_path:?}"
            );
            assert!(
                !resume_path.exists(),
                "resume sidecar remained: {resume_path:?}"
            );
        }
    }

    #[test]
    fn partial_failure_keeps_metadata_and_retry_reconciles() {
        let store = LibraryStore::open_in_memory().unwrap();
        let mut item = item();
        item.assets.truncate(1);
        persist(&store, &item);
        let root = tempdir().unwrap();
        let video = root.path().join(&item.assets[0].relative_path);
        std::fs::create_dir_all(video.parent().unwrap()).unwrap();
        std::fs::write(&video, [0_u8; 4]).unwrap();
        let partial = transfer_partial_path(&video);
        std::fs::create_dir(&partial).unwrap();

        let error = delete_library_item_owned_assets(&store, root.path(), "item-1").unwrap_err();
        assert_eq!(error.kind, ErrorKind::Persistence);
        assert!(!video.exists());
        assert!(partial.exists());
        assert!(store.get("item-1").unwrap().is_some());

        std::fs::remove_dir(&partial).unwrap();
        std::fs::write(&partial, b"partial bytes").unwrap();
        delete_library_item_owned_assets(&store, root.path(), "item-1").unwrap();
        assert!(!partial.exists());
        assert!(store.get("item-1").unwrap().is_none());
    }

    #[test]
    fn resume_sidecar_failure_keeps_metadata_and_retry_reconciles() {
        let store = LibraryStore::open_in_memory().unwrap();
        let mut item = item();
        item.assets.truncate(1);
        persist(&store, &item);
        let root = tempdir().unwrap();
        let (final_path, partial_path, resume_path) = write_asset_family(
            root.path(),
            &item.assets[0].relative_path,
            item.assets[0].bytes,
        );
        std::fs::remove_file(&resume_path).unwrap();
        std::fs::create_dir(&resume_path).unwrap();

        let error = delete_library_item_owned_assets(&store, root.path(), "item-1").unwrap_err();

        assert_eq!(error.kind, ErrorKind::Persistence);
        assert!(!final_path.exists());
        assert!(!partial_path.exists());
        assert!(resume_path.exists());
        assert!(store.get("item-1").unwrap().is_some());

        std::fs::remove_dir(&resume_path).unwrap();
        std::fs::write(&resume_path, b"{\"sidecar\":true}").unwrap();
        delete_library_item_owned_assets(&store, root.path(), "item-1").unwrap();
        assert!(!resume_path.exists());
        assert!(store.get("item-1").unwrap().is_none());
    }

    #[cfg(unix)]
    #[test]
    fn rejects_symlinked_root_without_deleting_external_assets_or_metadata() {
        use std::os::unix::fs::symlink;

        let store = LibraryStore::open_in_memory().unwrap();
        let mut item = item();
        item.assets.truncate(1);
        persist(&store, &item);

        let outside = tempdir().unwrap();
        let root_parent = tempdir().unwrap();
        let (asset, partial, resume) =
            write_asset_family(outside.path(), &item.assets[0].relative_path, 4);
        let aliased_root = root_parent.path().join("linked-library");
        symlink(outside.path(), &aliased_root).unwrap();

        let error = delete_library_item_owned_assets(&store, &aliased_root, "item-1").unwrap_err();
        assert_eq!(error.kind, ErrorKind::InvalidInput);
        assert!(asset.is_file(), "an external completed asset was deleted");
        assert!(
            partial.is_file(),
            "an external transfer partial was deleted"
        );
        assert!(resume.is_file(), "an external resume sidecar was deleted");
        assert!(
            store.get("item-1").unwrap().is_some(),
            "metadata was deleted"
        );
    }

    #[test]
    fn rejects_non_directory_root_without_removing_library_metadata() {
        let store = LibraryStore::open_in_memory().unwrap();
        let mut item = item();
        item.assets.truncate(1);
        persist(&store, &item);

        let root_parent = tempdir().unwrap();
        let invalid_root = root_parent.path().join("regular-file");
        std::fs::write(&invalid_root, b"unrelated data").unwrap();

        let error = delete_library_item_owned_assets(&store, &invalid_root, "item-1").unwrap_err();
        assert_eq!(error.kind, ErrorKind::InvalidInput);
        assert_eq!(std::fs::read(&invalid_root).unwrap(), b"unrelated data");
        assert!(
            store.get("item-1").unwrap().is_some(),
            "metadata was deleted"
        );
    }

    #[cfg(unix)]
    #[test]
    fn linked_parent_within_library_cannot_remove_another_items_asset() {
        use std::os::unix::fs::symlink;

        let store = LibraryStore::open_in_memory().unwrap();
        let mut victim = item();
        victim.assets.truncate(1);
        persist(&store, &victim);
        let root = tempdir().unwrap();
        let items = root.path().join("items");
        let other_dir = items.join("item-2");
        std::fs::create_dir_all(&other_dir).unwrap();
        let other_video = other_dir.join("video.mp4");
        std::fs::write(&other_video, b"unrelated content").unwrap();
        symlink(&other_dir, items.join("item-1")).unwrap();

        let error = delete_library_item_owned_assets(&store, root.path(), "item-1").unwrap_err();
        assert_eq!(error.kind, ErrorKind::InvalidInput);
        assert_eq!(std::fs::read(&other_video).unwrap(), b"unrelated content");
        assert!(store.get("item-1").unwrap().is_some());
    }

    #[cfg(unix)]
    #[test]
    fn rejects_symlink_parent_escape_without_touching_outside_file() {
        use std::os::unix::fs::symlink;

        let store = LibraryStore::open_in_memory().unwrap();
        let mut item = item();
        item.assets.truncate(1);
        persist(&store, &item);
        let root = tempdir().unwrap();
        let outside = tempdir().unwrap();
        std::fs::create_dir_all(root.path().join("items")).unwrap();
        symlink(outside.path(), root.path().join("items/item-1")).unwrap();
        let outside_file = outside.path().join("video.mp4");
        std::fs::write(&outside_file, [0_u8; 4]).unwrap();

        let error = delete_library_item_owned_assets(&store, root.path(), "item-1").unwrap_err();
        assert_eq!(error.kind, ErrorKind::InvalidInput);
        assert!(outside_file.exists());
        assert!(store.get("item-1").unwrap().is_some());
    }

    #[test]
    fn corrupt_asset_metadata_cannot_delete_a_different_items_files() {
        let store = LibraryStore::open_in_memory().unwrap();
        let mut victim = item();
        victim.assets.truncate(1);
        victim.assets[0].relative_path = "items/item-2/video.mp4".into();
        persist(&store, &victim);
        let root = tempdir().unwrap();
        let (foreign, partial, resume) =
            write_asset_family(root.path(), &victim.assets[0].relative_path, 4);

        let error = delete_library_item_owned_assets(&store, root.path(), "item-1").unwrap_err();
        assert_eq!(error.kind, ErrorKind::InvalidInput);
        assert_eq!(std::fs::read(&foreign).unwrap(), vec![0_u8; 4]);
        assert!(partial.exists());
        assert!(resume.exists());
        assert!(store.get("item-1").unwrap().is_some());
    }

    #[test]
    fn all_asset_ownership_is_checked_before_deleting_the_first_asset() {
        let store = LibraryStore::open_in_memory().unwrap();
        let mut victim = item();
        victim.assets.truncate(2);
        victim.assets[1].relative_path = "items/item-2/audio.m4a".into();
        persist(&store, &victim);
        let root = tempdir().unwrap();
        let (owned, partial, resume) =
            write_asset_family(root.path(), &victim.assets[0].relative_path, 4);
        let (foreign, _, _) = write_asset_family(root.path(), &victim.assets[1].relative_path, 6);

        let error = delete_library_item_owned_assets(&store, root.path(), "item-1").unwrap_err();
        assert_eq!(error.kind, ErrorKind::InvalidInput);
        assert!(owned.exists());
        assert!(partial.exists());
        assert!(resume.exists());
        assert!(foreign.exists());
        assert!(store.get("item-1").unwrap().is_some());
    }

    #[test]
    fn url_job_deletes_only_its_hashed_namespace() {
        let job_id = "https://fixture.invalid/watch/item-one";
        let directory = owned_item_directory(job_id).unwrap();
        assert!(directory.to_string_lossy().starts_with("items/by-job-"));
        let store = LibraryStore::open_in_memory().unwrap();
        let mut selected = item();
        selected.item_id = job_id.into();
        selected.assets.truncate(1);
        selected.assets[0].relative_path =
            directory.join("video.mp4").to_string_lossy().into_owned();
        persist(&store, &selected);
        let root = tempdir().unwrap();
        let (asset, partial, resume) =
            write_asset_family(root.path(), &selected.assets[0].relative_path, 4);
        delete_library_item_owned_assets(&store, root.path(), job_id).unwrap();
        assert!(!asset.exists());
        assert!(!partial.exists());
        assert!(!resume.exists());
        assert!(store.get(job_id).unwrap().is_none());
    }

    #[test]
    fn non_url_item_cannot_impersonate_a_url_downloads_hashed_directory() {
        let url_id = "https://fixture.invalid/watch/private";
        let reserved = owned_item_directory(url_id).unwrap();
        let spoofed_id = reserved.file_name().unwrap().to_str().unwrap();
        assert_eq!(
            owned_item_directory(spoofed_id).unwrap_err().kind,
            ErrorKind::InvalidInput
        );

        let store = LibraryStore::open_in_memory().unwrap();
        let mut forged = item();
        forged.item_id = spoofed_id.to_owned();
        forged.assets.truncate(1);
        forged.assets[0].relative_path = reserved.join("video.mp4").to_string_lossy().into_owned();
        persist(&store, &forged);
        let root = tempdir().unwrap();
        let (foreign, partial, resume) =
            write_asset_family(root.path(), &forged.assets[0].relative_path, 4);

        let error = delete_library_item_owned_assets(&store, root.path(), spoofed_id).unwrap_err();
        assert_eq!(error.kind, ErrorKind::InvalidInput);
        assert!(foreign.exists());
        assert!(partial.exists());
        assert!(resume.exists());
        assert!(store.get(spoofed_id).unwrap().is_some());
    }

    #[test]
    fn ownership_rejects_invalid_ids_and_sibling_prefixes() {
        for invalid in ["", ".", "..", "item-1/../item-2", "item-1/child"] {
            assert_eq!(
                owned_item_directory(invalid).unwrap_err().kind,
                ErrorKind::InvalidInput
            );
        }
        let store = LibraryStore::open_in_memory().unwrap();
        let mut selected = item();
        selected.assets.truncate(1);
        selected.assets[0].relative_path = "items/item-1-extra/video.mp4".into();
        persist(&store, &selected);
        let root = tempdir().unwrap();
        let (foreign, _, _) = write_asset_family(root.path(), &selected.assets[0].relative_path, 4);
        assert_eq!(
            delete_library_item_owned_assets(&store, root.path(), "item-1")
                .unwrap_err()
                .kind,
            ErrorKind::InvalidInput
        );
        assert!(foreign.exists());
        assert!(store.get("item-1").unwrap().is_some());
    }
}
