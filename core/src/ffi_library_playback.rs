use crate::{
    CoreError, LibraryItem, LibraryStore, MediaKind, local_subtitle_asset_identity,
    local_subtitle_assets, offline_thumbnail_asset, validate_relative_library_path,
};
use std::sync::Arc;

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiLibraryPlaybackSubtitleTrack {
    pub relative_path: String,
    pub language: String,
    pub format: String,
    pub track_id: String,
    pub mime_type: String,
    /// The source's name for the track; absent when none was stored.
    #[uniffi(default = None)]
    pub display_name: Option<String>,
    /// True only when the source marked the track as automatically generated.
    #[uniffi(default = false)]
    pub auto_generated: bool,
}

/// An extra audio language stored with the item (ADR 0008). The original audio is
/// `audio_relative_path`, or the audio inside the video file, and is not listed here.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiLibraryPlaybackAudioTrack {
    pub relative_path: String,
    pub language: String,
    pub track_id: String,
    /// The source's name for the track; absent for items stored before names were kept.
    #[uniffi(default = None)]
    pub display_name: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiLibraryPlaybackAsset {
    pub item_id: String,
    pub video_relative_path: Option<String>,
    pub audio_relative_path: Option<String>,
    pub subtitle_tracks: Vec<FfiLibraryPlaybackSubtitleTrack>,
    pub extra_audio_tracks: Vec<FfiLibraryPlaybackAudioTrack>,
    pub playable: bool,
    pub unavailable_reason: Option<String>,
    /// Managed thumbnail path (relative to the library root) when a safe thumbnail asset exists.
    pub thumbnail_relative_path: Option<String>,
    /// Managed bytes for the item; same definition as `FfiLibraryDetails::total_bytes`.
    pub total_bytes: u64,
    /// Language of the original audio file, when the source offered several tracks.
    #[uniffi(default = None)]
    pub audio_language: Option<String>,
    #[uniffi(default = None)]
    pub audio_display_name: Option<String>,
    /// Track id of the extra language the viewer chose; absent for the original.
    #[uniffi(default = None)]
    pub selected_audio_track_id: Option<String>,
    /// The item stores audio and no video. `video_relative_path` is then the original audio
    /// file, the primary media, and `audio_relative_path` is absent.
    #[uniffi(default = false)]
    pub audio_only: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiLibraryPlaybackAssetsResult {
    pub assets: Vec<FfiLibraryPlaybackAsset>,
    pub error_message: Option<String>,
}

#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum FfiLibraryPlaybackServiceOpenError {
    #[error("persistence error: {details}")]
    Persistence { details: String },
}

#[derive(Debug, uniffi::Object)]
pub struct FfiLibraryPlaybackService {
    library: LibraryStore,
    database_path: std::path::PathBuf,
}

#[uniffi::export]
impl FfiLibraryPlaybackService {
    #[uniffi::constructor]
    pub fn open(database_path: String) -> Result<Arc<Self>, FfiLibraryPlaybackServiceOpenError> {
        LibraryStore::open(&database_path)
            .map(|library| {
                Arc::new(Self {
                    library,
                    database_path: database_path.into(),
                })
            })
            .map_err(|error| FfiLibraryPlaybackServiceOpenError::Persistence {
                details: error.message,
            })
    }

    /// What every item stores of its extra audio languages and the state of each file,
    /// including the ones `library_playback_assets` cannot offer for playback. Needs no
    /// network. A track listed by `library_playback_assets` is only safe to play while its
    /// state here is `Present`.
    pub fn library_audio_inventory(
        &self,
        library_root: String,
    ) -> crate::FfiLibraryAudioInventoryResult {
        match crate::audio_inventory::library_audio_inventory(
            &self.library,
            &self.database_path,
            std::path::Path::new(&library_root),
        ) {
            Ok(items) => crate::FfiLibraryAudioInventoryResult {
                items,
                error_message: None,
            },
            Err(error) => crate::FfiLibraryAudioInventoryResult {
                items: Vec::new(),
                error_message: Some(crate::security::redact_sensitive(&error.message)),
            },
        }
    }

    /// What every item stores of its subtitles and the state of each file, including
    /// downloads still under way. Needs no network. A track listed by
    /// `library_playback_assets` is only safe to play while its state here is `Present`.
    pub fn library_subtitle_inventory(
        &self,
        library_root: String,
    ) -> crate::FfiLibrarySubtitleInventoryResult {
        match crate::subtitle_inventory::library_subtitle_inventory(
            &self.library,
            &self.database_path,
            std::path::Path::new(&library_root),
        ) {
            Ok(items) => crate::FfiLibrarySubtitleInventoryResult {
                items,
                error_message: None,
            },
            Err(error) => crate::FfiLibrarySubtitleInventoryResult {
                items: Vec::new(),
                error_message: Some(crate::security::redact_sensitive(&error.message)),
            },
        }
    }

    pub fn library_playback_assets(&self) -> FfiLibraryPlaybackAssetsResult {
        let assets = self.library.list(None).and_then(|items| {
            items
                .iter()
                .map(|item| self.remembered_playback_asset(item))
                .collect()
        });
        match assets {
            Ok(assets) => FfiLibraryPlaybackAssetsResult {
                assets,
                error_message: None,
            },
            Err(error) => FfiLibraryPlaybackAssetsResult {
                assets: Vec::new(),
                error_message: Some(error.message),
            },
        }
    }
}

impl FfiLibraryPlaybackService {
    fn remembered_playback_asset(
        &self,
        item: &LibraryItem,
    ) -> Result<FfiLibraryPlaybackAsset, CoreError> {
        let mut asset = playback_asset(item);
        // Only a language this record offers for playback is reported as chosen.
        asset.selected_audio_track_id = self
            .library
            .selected_audio_track_id(&item.item_id)?
            .filter(|id| {
                asset
                    .extra_audio_tracks
                    .iter()
                    .any(|track| &track.track_id == id)
            });
        Ok(asset)
    }
}

fn playback_asset(item: &LibraryItem) -> FfiLibraryPlaybackAsset {
    if !item.completed {
        return unavailable(item, "Download is incomplete");
    }

    let video = item
        .assets
        .iter()
        .find(|asset| asset.kind == MediaKind::Video);
    // The item's own audio is the original; extra languages are listed separately.
    let audio = item.assets.iter().find(|asset| {
        asset.kind == MediaKind::Audio && crate::local_audio_track_identity(asset).is_none()
    });
    // Media3 plays an audio-only file as the primary local media item.
    let Some(primary) = video.or(audio) else {
        return unavailable(item, "Completed item has no local playable media asset");
    };
    if validate_relative_library_path(&primary.relative_path).is_err() {
        return unavailable(item, "Local primary media asset path is invalid");
    }
    if let Some(audio) = audio
        && validate_relative_library_path(&audio.relative_path).is_err()
    {
        return unavailable(item, "Local audio asset path is invalid");
    }

    let subtitle_tracks = local_subtitle_assets(&item.assets)
        .into_iter()
        .filter_map(|asset| {
            let identity = local_subtitle_asset_identity(asset)?;
            Some(FfiLibraryPlaybackSubtitleTrack {
                relative_path: asset.relative_path.clone(),
                language: identity.language,
                format: identity.format,
                track_id: identity.track_id,
                mime_type: asset.mime_type.clone()?,
                display_name: asset
                    .audio_label
                    .as_ref()
                    .map(|label| label.display_name.clone())
                    .filter(|name| !name.is_empty()),
                auto_generated: asset
                    .audio_label
                    .as_ref()
                    .is_some_and(|label| label.auto_generated),
            })
        })
        .collect();

    // An extra language whose stored path is unsafe is left out; the item still plays
    // with its original audio.
    let extra_audio_tracks = item
        .assets
        .iter()
        .filter_map(|asset| {
            let identity = crate::local_audio_track_identity(asset)?;
            validate_relative_library_path(&asset.relative_path).ok()?;
            Some(FfiLibraryPlaybackAudioTrack {
                relative_path: asset.relative_path.clone(),
                language: identity.language,
                track_id: identity.track_id,
                display_name: asset
                    .audio_label
                    .as_ref()
                    .map(|label| label.display_name.clone()),
            })
        })
        .collect();

    let original_label = audio.and_then(|asset| asset.audio_label.as_ref());

    FfiLibraryPlaybackAsset {
        item_id: item.item_id.clone(),
        video_relative_path: Some(primary.relative_path.clone()),
        audio_relative_path: if video.is_some() {
            audio.map(|asset| asset.relative_path.clone())
        } else {
            None
        },
        subtitle_tracks,
        extra_audio_tracks,
        playable: true,
        unavailable_reason: None,
        thumbnail_relative_path: thumbnail_path(item),
        total_bytes: total_bytes(item),
        audio_language: original_label.map(|label| label.language.clone()),
        audio_display_name: original_label.map(|label| label.display_name.clone()),
        selected_audio_track_id: None,
        audio_only: video.is_none(),
    }
}

fn unavailable(item: &LibraryItem, reason: &str) -> FfiLibraryPlaybackAsset {
    FfiLibraryPlaybackAsset {
        item_id: item.item_id.clone(),
        video_relative_path: None,
        audio_relative_path: None,
        subtitle_tracks: Vec::new(),
        extra_audio_tracks: Vec::new(),
        playable: false,
        unavailable_reason: Some(reason.into()),
        thumbnail_relative_path: thumbnail_path(item),
        total_bytes: total_bytes(item),
        audio_language: None,
        audio_display_name: None,
        selected_audio_track_id: None,
        audio_only: false,
    }
}

fn thumbnail_path(item: &LibraryItem) -> Option<String> {
    offline_thumbnail_asset(item)
        .filter(|asset| validate_relative_library_path(&asset.relative_path).is_ok())
        .map(|asset| asset.relative_path.clone())
}

fn total_bytes(item: &LibraryItem) -> u64 {
    crate::ffi_library_details::item_total_bytes(item)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{LocalAsset, SourceIdentity};

    fn item(completed: bool, assets: Vec<LocalAsset>) -> LibraryItem {
        LibraryItem {
            item_id: "item-1".into(),
            source: SourceIdentity::new("fixture", "source-1"),
            display_title: "Fixture".into(),
            duration_ms: Some(1_000),
            quality_label: "720p".into(),
            assets,
            created_at_epoch_ms: 1,
            playback_position_ms: 0,
            completed,
        }
    }

    fn asset(id: &str, kind: MediaKind, path: &str) -> LocalAsset {
        LocalAsset {
            audio_label: None,
            asset_id: id.into(),
            kind,
            relative_path: path.into(),
            bytes: 10,
            sha256: None,
            mime_type: None,
        }
    }

    #[test]
    fn extra_audio_languages_are_listed_beside_the_original_audio() {
        let descriptor = playback_asset(&item(
            true,
            vec![
                // Stored assets load in asset-id order, which puts an extra language first.
                asset(
                    "audio:en:en.4",
                    MediaKind::Audio,
                    "items/item-1/audio/en.4.m4a",
                ),
                asset("audio:es:es.4", MediaKind::Audio, "../escape.m4a"),
                asset("audio", MediaKind::Audio, "items/item-1/audio.m4a"),
                asset("video", MediaKind::Video, "items/item-1/video.mp4"),
            ],
        ));
        assert!(descriptor.playable);
        assert_eq!(
            descriptor.audio_relative_path.as_deref(),
            Some("items/item-1/audio.m4a")
        );
        assert_eq!(
            descriptor.extra_audio_tracks,
            vec![FfiLibraryPlaybackAudioTrack {
                display_name: None,
                relative_path: "items/item-1/audio/en.4.m4a".into(),
                language: "en".into(),
                track_id: "en.4".into(),
            }]
        );
    }

    #[test]
    fn an_item_without_extra_languages_lists_none() {
        let descriptor = playback_asset(&item(
            true,
            vec![
                asset("video", MediaKind::Video, "items/item-1/video.mp4"),
                asset("audio", MediaKind::Audio, "items/item-1/audio.m4a"),
            ],
        ));
        assert!(descriptor.extra_audio_tracks.is_empty());
    }

    #[test]
    fn completed_item_exposes_persisted_video_and_audio_paths() {
        let descriptor = playback_asset(&item(
            true,
            vec![
                asset("video", MediaKind::Video, "items/item-1/video.mp4"),
                asset("audio", MediaKind::Audio, "items/item-1/audio.m4a"),
            ],
        ));
        assert!(descriptor.playable);
        assert_eq!(
            descriptor.video_relative_path.as_deref(),
            Some("items/item-1/video.mp4")
        );
        assert_eq!(
            descriptor.audio_relative_path.as_deref(),
            Some("items/item-1/audio.m4a")
        );
        assert!(descriptor.unavailable_reason.is_none());
    }

    #[test]
    fn exposes_safe_thumbnail_path_and_total_bytes() {
        let mut thumb = asset(
            "thumbnail",
            MediaKind::Thumbnail,
            "items/item-1/thumbnails/thumbnail.jpg",
        );
        thumb.bytes = 5;
        let descriptor = playback_asset(&item(
            true,
            vec![
                asset("video", MediaKind::Video, "items/item-1/video.mp4"),
                thumb,
            ],
        ));
        assert_eq!(
            descriptor.thumbnail_relative_path.as_deref(),
            Some("items/item-1/thumbnails/thumbnail.jpg")
        );
        assert_eq!(descriptor.total_bytes, 15);

        let unsafe_thumb = playback_asset(&item(
            true,
            vec![
                asset("video", MediaKind::Video, "items/item-1/video.mp4"),
                asset("thumbnail", MediaKind::Thumbnail, "../outside.jpg"),
            ],
        ));
        assert!(unsafe_thumb.thumbnail_relative_path.is_none());

        let incomplete = playback_asset(&item(
            false,
            vec![asset(
                "thumbnail",
                MediaKind::Thumbnail,
                "items/item-1/thumbnails/thumbnail.jpg",
            )],
        ));
        assert!(incomplete.thumbnail_relative_path.is_some());
        assert_eq!(incomplete.total_bytes, 10);
    }

    #[test]
    fn completed_audio_only_item_is_playable_without_duplicate_companion_audio() {
        let descriptor = playback_asset(&item(
            true,
            vec![asset("audio", MediaKind::Audio, "items/item-1/audio.m4a")],
        ));
        assert!(descriptor.playable);
        assert_eq!(
            descriptor.video_relative_path.as_deref(),
            Some("items/item-1/audio.m4a")
        );
        assert!(descriptor.audio_relative_path.is_none());
    }

    #[test]
    fn unsafe_audio_only_path_is_unavailable() {
        let descriptor = playback_asset(&item(
            true,
            vec![asset("audio", MediaKind::Audio, "../outside.m4a")],
        ));
        assert!(!descriptor.playable);
        assert_eq!(
            descriptor.unavailable_reason.as_deref(),
            Some("Local primary media asset path is invalid")
        );
    }

    #[test]
    fn completed_item_exports_safe_persisted_subtitle_identity() {
        let mut subtitle = asset(
            "subtitle:en:human-en",
            MediaKind::Subtitle,
            "items/item-1/subtitles/en.vtt",
        );
        subtitle.mime_type = Some("text/vtt".into());
        let descriptor = playback_asset(&item(
            true,
            vec![
                asset("video", MediaKind::Video, "items/item-1/video.mp4"),
                subtitle,
            ],
        ));

        assert!(descriptor.playable);
        assert_eq!(descriptor.subtitle_tracks.len(), 1);
        let track = &descriptor.subtitle_tracks[0];
        assert_eq!(track.relative_path, "items/item-1/subtitles/en.vtt");
        assert_eq!(track.language, "en");
        assert_eq!(track.format, "vtt");
        assert_eq!(track.track_id, "human-en");
        assert_eq!(track.mime_type, "text/vtt");
    }

    #[test]
    fn incomplete_or_missing_video_is_explicitly_unavailable() {
        let incomplete = playback_asset(&item(false, vec![]));
        assert!(!incomplete.playable);
        assert_eq!(
            incomplete.unavailable_reason.as_deref(),
            Some("Download is incomplete")
        );

        let missing = playback_asset(&item(true, vec![]));
        assert!(!missing.playable);
        assert_eq!(
            missing.unavailable_reason.as_deref(),
            Some("Completed item has no local playable media asset")
        );
    }

    #[test]
    fn unsafe_persisted_paths_are_never_exported_for_playback() {
        let descriptor = playback_asset(&item(
            true,
            vec![asset("video", MediaKind::Video, "../outside.mp4")],
        ));
        assert!(!descriptor.playable);
        assert!(descriptor.video_relative_path.is_none());
        assert_eq!(
            descriptor.unavailable_reason.as_deref(),
            Some("Local primary media asset path is invalid")
        );
    }
}
