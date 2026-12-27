use serde::{Deserialize, Serialize};
use std::fmt;

/// Provider-independent source identity stored with every library item.
#[derive(Debug, Clone, PartialEq, Eq, Hash, Serialize, Deserialize)]
pub struct SourceIdentity {
    pub provider: String,
    pub media_id: String,
    pub canonical_url: Option<String>,
}

impl SourceIdentity {
    #[must_use]
    pub fn new(provider: impl Into<String>, media_id: impl Into<String>) -> Self {
        Self {
            provider: provider.into(),
            media_id: media_id.into(),
            canonical_url: None,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum MediaKind {
    Video,
    Audio,
    Subtitle,
    Thumbnail,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum StreamRole {
    Combined,
    VideoOnly,
    AudioOnly,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct VideoFormat {
    pub width: u32,
    pub height: u32,
    pub fps: Option<u32>,
    pub codec: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct AudioFormat {
    pub codec: String,
    pub bitrate_bps: Option<u64>,
    pub channels: Option<u8>,
    pub language: Option<String>,
    /// The language track this stream belongs to, when the source offers several (ADR 0008).
    /// `None` means the source has one audio track, which is the original.
    #[serde(default)]
    pub track: Option<AudioTrackIdentity>,
}

/// Provider-independent identity of one audio language track. How a provider marks its
/// original and its dubs stays inside its `MediaSource` adapter.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct AudioTrackIdentity {
    /// Stable within one media item. Two tracks may share a language but never a track id.
    pub track_id: String,
    pub display_name: String,
    pub is_original: bool,
}

/// One audio language a source offers for a media item, as shown to the user.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct AudioTrack {
    pub track_id: String,
    pub language: String,
    pub display_name: String,
    pub is_original: bool,
    /// Size of the file a download of this track would fetch, when the source states it.
    pub estimated_bytes: Option<u64>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct SubtitleFormat {
    pub language: String,
    pub label: Option<String>,
    pub format: String,
    pub auto_generated: bool,
}

/// A normalized raw media stream returned by a source adapter.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct MediaFormat {
    pub format_id: String,
    pub container: String,
    pub mime_type: Option<String>,
    pub role: StreamRole,
    pub bitrate_bps: Option<u64>,
    pub content_length: Option<u64>,
    pub video: Option<VideoFormat>,
    pub audio: Option<AudioFormat>,
    pub compatible_direct_play: bool,
}

/// A user-facing quality option. It deliberately does not expose a raw provider format id.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct QualityChoice {
    pub choice_id: String,
    pub label: String,
    pub estimated_bytes: Option<u64>,
    pub video_height: Option<u32>,
    pub audio_only: bool,
    pub compatibility: Compatibility,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub enum Compatibility {
    Preferred,
    Compatible,
    RequiresSeparateAssets,
    RequiresMuxing,
    Unsupported,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct SubtitleTrack {
    pub track_id: String,
    pub format: SubtitleFormat,
    pub estimated_bytes: Option<u64>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct MediaInfo {
    pub source: SourceIdentity,
    pub title: String,
    pub duration_ms: Option<u64>,
    pub thumbnail_url: Option<String>,
    pub formats: Vec<MediaFormat>,
    pub subtitles: Vec<SubtitleTrack>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct SubtitleAssetIdentity {
    pub language: String,
    pub format: String,
    pub track_id: String,
}

/// The names of the audio track a file holds, kept with the item so a language can be
/// shown without asking the source again (ADR 0008).
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct AudioTrackLabel {
    pub language: String,
    pub track_id: String,
    pub display_name: String,
    /// Set only for a subtitle file the source marked as automatically generated. A subtitle
    /// file keeps its track's names here too.
    #[serde(default)]
    pub auto_generated: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct LocalAsset {
    pub asset_id: String,
    pub kind: MediaKind,
    /// Portable relative path within the library root, never an Android URI.
    pub relative_path: String,
    pub bytes: u64,
    pub sha256: Option<String>,
    pub mime_type: Option<String>,
    /// Absent for files without an audio track choice, and for items stored before
    /// names were kept.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub audio_label: Option<AudioTrackLabel>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct LibraryItem {
    pub item_id: String,
    pub source: SourceIdentity,
    pub display_title: String,
    pub duration_ms: Option<u64>,
    pub quality_label: String,
    pub assets: Vec<LocalAsset>,
    pub created_at_epoch_ms: u64,
    pub playback_position_ms: u64,
    pub completed: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct DownloadPlanAsset {
    pub asset_id: String,
    pub kind: MediaKind,
    pub url: String,
    pub relative_path: String,
    pub expected_bytes: Option<u64>,
    pub expected_sha256: Option<String>,
    pub mime_type: Option<String>,
    /// Defaulted because plans persisted before names were kept have no such field.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub audio_label: Option<AudioTrackLabel>,
    /// Which of the source's streams this asset was planned from, in the source's own terms:
    /// opaque outside its adapter, and the same for the same stream under a fresh link. A
    /// "default" choice is recorded as the stream it stood for. Absent in plans persisted
    /// before it was kept.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub stream_identity: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct DownloadPlan {
    pub source: SourceIdentity,
    pub title: String,
    #[serde(default)]
    pub duration_ms: Option<u64>,
    pub quality: QualityChoice,
    pub assets: Vec<DownloadPlanAsset>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub enum ErrorKind {
    InvalidInput,
    UnsupportedSource,
    NetworkUnavailable,
    NetworkTimeout,
    HttpStatus,
    SourceChanged,
    NoCompatibleFormat,
    /// What was selected for a queued download can no longer be fetched, or an older plan
    /// does not say what that was. Only a new choice by the viewer goes on from here.
    SelectionUnavailable,
    InsufficientStorage,
    IntegrityFailure,
    MissingAsset,
    CorruptAsset,
    Persistence,
    Canceled,
    Internal,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct CoreError {
    pub kind: ErrorKind,
    pub message: String,
    pub retryable: bool,
}

impl CoreError {
    #[must_use]
    pub fn new(kind: ErrorKind, message: impl Into<String>, retryable: bool) -> Self {
        Self {
            kind,
            message: message.into(),
            retryable,
        }
    }
}

impl fmt::Display for CoreError {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(formatter, "{}", self.message)
    }
}

impl std::error::Error for CoreError {}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn curated_choice_is_provider_independent() {
        let choice = QualityChoice {
            choice_id: "best-compatible".into(),
            label: "Best compatible".into(),
            estimated_bytes: Some(42),
            video_height: Some(1080),
            audio_only: false,
            compatibility: Compatibility::Preferred,
        };
        assert_eq!(choice.choice_id, "best-compatible");
    }

    #[test]
    fn local_asset_uses_portable_relative_path() {
        let asset = LocalAsset {
            audio_label: None,
            asset_id: "video".into(),
            kind: MediaKind::Video,
            relative_path: "items/abc/video.mp4".into(),
            bytes: 1,
            sha256: None,
            mime_type: Some("video/mp4".into()),
        };
        assert!(!asset.relative_path.contains("://"));
        assert!(!asset.relative_path.starts_with('/'));
    }

    #[test]
    fn plans_persisted_before_audio_names_still_load() {
        let asset: DownloadPlanAsset = serde_json::from_str(
            r#"{"asset_id":"audio","kind":"Audio","url":"https://media.example/a",
                "relative_path":"items/one/audio.m4a","expected_bytes":1,
                "expected_sha256":null,"mime_type":null}"#,
        )
        .unwrap();
        assert_eq!(asset.audio_label, None);
        assert_eq!(asset.stream_identity, None);
    }
}
