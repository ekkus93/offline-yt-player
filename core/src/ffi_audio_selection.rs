use crate::{FfiError, LibraryStore};

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiSelectedAudioTrackResult {
    pub saved: bool,
    pub error: Option<FfiError>,
}

/// Remember the audio language chosen for an item (ADR 0008). `None` means the original;
/// otherwise the id must name an extra language the item has. The stored value is read back
/// as `FfiLibraryPlaybackAsset::selected_audio_track_id`.
#[uniffi::export]
pub fn ffi_save_selected_audio_track(
    database_path: String,
    item_id: String,
    track_id: Option<String>,
) -> FfiSelectedAudioTrackResult {
    let result = LibraryStore::open(database_path)
        .and_then(|store| store.save_selected_audio_track(&item_id, track_id.as_deref()));
    match result {
        Ok(()) => FfiSelectedAudioTrackResult {
            saved: true,
            error: None,
        },
        Err(error) => FfiSelectedAudioTrackResult {
            saved: false,
            error: Some(FfiError::from(&error)),
        },
    }
}
