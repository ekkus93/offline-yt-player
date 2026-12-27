//! Test-only source of a video with several audio languages and subtitles, compiled only with the
//! `fixture-sources` cargo feature (off by default).
//!
//! Only YouTube offers extra audio languages, so without this nothing but a live request
//! can reach a successful "add language" through the FFI. The adapter claims one narrow
//! shape of URL, `http://127.0.0.1:<port>/<name>.oyp-dubbed.mp4`, and reads a JSON track
//! list from it. Every link it hands out stays on that manifest's own server. The name
//! ends like a media file because the app only analyzes links it could have accepted, so
//! the adapter is registered ahead of the direct-link source.
//!
//! The list may also name videos without sound, which are then offered as qualities and
//! planned with the original audio, and several streams of one track. Editing the list takes
//! a stream away from a download already planned, as a source can.
//!
//! The same adapter also answers, with no request at all, three links that stand for videos
//! YouTube will not serve (`<name>.oyp-refused.mp4`), so that the app's wording for them
//! can be seen on a phone without a live request.
//!
//! Release packaging refuses a native library that contains [`FIXTURE_SOURCE_ID`]
//! (`app/build.gradle.kts`).

use crate::resource_bounds::{
    MAX_PROVIDER_STREAMS, ensure_provider_response_size, provider_connect_timeout,
    provider_request_timeout,
};
use crate::security::{sanitize_filename, sanitize_title, validate_http_url};
use crate::{
    AudioFormat, AudioTrackIdentity, AudioTrackLabel, Compatibility, CoreError, DownloadPlan,
    DownloadPlanAsset, ErrorKind, MediaFormat, MediaInfo, MediaKind, MediaSource, QualityChoice,
    SourceFuture, SourceIdentity, StreamRole, SubtitleFormat, SubtitleTrack, VideoFormat,
    extra_audio_asset_id,
};
use reqwest::blocking::Client;
use serde::Deserialize;
use std::io::Read;
use url::Url;

/// Provider id, and the marker release packaging looks for in the native library.
const FIXTURE_SOURCE_ID: &str = "oyp-fixture-dubbed-source";
const MANIFEST_SUFFIX: &str = ".oyp-dubbed.mp4";
const REFUSED_SUFFIX: &str = ".oyp-refused.mp4";
/// Each refused link's name, and the playability status YouTube would give for it.
const REFUSALS: [(&str, &str); 3] = [
    ("unavailable", "ERROR"),
    ("offline-live", "LIVE_STREAM_OFFLINE"),
    ("sign-in", "LOGIN_REQUIRED"),
];

#[derive(Deserialize)]
struct Manifest {
    title: String,
    duration_ms: u64,
    audio_tracks: Vec<Track>,
    #[serde(default)]
    subtitles: Vec<Subtitle>,
    #[serde(default)]
    videos: Vec<Video>,
}

/// A video without sound.
#[derive(Deserialize)]
struct Video {
    format_id: String,
    width: u32,
    height: u32,
    /// Relative to the manifest's URL; `.mp4` with H.264.
    file: String,
    bytes: u64,
}

#[derive(Deserialize)]
struct Subtitle {
    track_id: String,
    language: String,
    name: String,
    #[serde(default)]
    auto_generated: bool,
    /// Relative to the manifest's URL; WebVTT.
    file: String,
    bytes: u64,
}

impl Subtitle {
    fn track(&self) -> SubtitleTrack {
        SubtitleTrack {
            track_id: self.track_id.clone(),
            format: SubtitleFormat {
                language: self.language.clone(),
                label: Some(self.name.clone()),
                format: "vtt".into(),
                auto_generated: self.auto_generated,
            },
            estimated_bytes: Some(self.bytes),
        }
    }
}

#[derive(Deserialize)]
struct Track {
    track_id: String,
    language: String,
    name: String,
    original: bool,
    /// Relative to the manifest's URL; `.m4a` or `.webm`.
    file: String,
    bytes: u64,
    /// Tells apart the streams of one track; absent for its only one.
    #[serde(default)]
    stream: Option<String>,
    #[serde(default)]
    bitrate_bps: Option<u64>,
}

impl Track {
    fn format_id(&self) -> String {
        match &self.stream {
            Some(stream) => format!("{}/{stream}", self.track_id),
            None => self.track_id.clone(),
        }
    }
}

/// A track's link, checked to be on the manifest's server, and its container.
struct TrackFile {
    url: Url,
    container: &'static str,
    mime_type: &'static str,
}

fn refused(message: &str) -> CoreError {
    CoreError::new(ErrorKind::SourceChanged, message, false)
}

fn nothing_to_download() -> CoreError {
    CoreError::new(
        ErrorKind::NoCompatibleFormat,
        "The fixture source downloads audio only",
        false,
    )
}

fn unavailable() -> CoreError {
    CoreError::new(
        ErrorKind::NetworkUnavailable,
        "The fixture server could not be reached",
        true,
    )
}

/// The manifest URL, only for the loopback shape this adapter claims.
fn manifest_url(url: &str) -> Option<Url> {
    loopback_url(url).filter(|url| url.path().ends_with(MANIFEST_SUFFIX))
}

/// The playability status a refused link stands for.
fn refused_status(url: &str) -> Option<&'static str> {
    let url = loopback_url(url)?;
    let name = url.path().strip_prefix('/')?.strip_suffix(REFUSED_SUFFIX)?;
    REFUSALS
        .iter()
        .find_map(|(refused, status)| (*refused == name).then_some(*status))
}

fn loopback_url(url: &str) -> Option<Url> {
    validate_http_url(url).ok()?;
    let parsed = Url::parse(url).ok()?;
    (parsed.scheme() == "http"
        && parsed.host_str() == Some("127.0.0.1")
        && parsed.username().is_empty()
        && parsed.password().is_none())
    .then_some(parsed)
}

/// A link the manifest names, checked to be on its server.
fn linked(manifest: &Url, file: &str) -> Result<Url, CoreError> {
    let url = manifest
        .join(file)
        .map_err(|_| refused("fixture track has no usable link"))?;
    if url.origin() != manifest.origin() {
        return Err(refused("fixture track is not on the manifest's server"));
    }
    Ok(url)
}

fn track_file(manifest: &Url, file: &str) -> Result<TrackFile, CoreError> {
    let url = linked(manifest, file)?;
    let (container, mime_type) = if url.path().ends_with(".m4a") {
        ("m4a", "audio/mp4")
    } else if url.path().ends_with(".webm") {
        ("webm", "audio/webm")
    } else {
        return Err(refused("fixture track has an unsupported container"));
    };
    Ok(TrackFile {
        url,
        container,
        mime_type,
    })
}

#[derive(Debug)]
pub(crate) struct DubbedFixtureSource;

impl DubbedFixtureSource {
    fn fetch(url: &str) -> Result<(Url, Manifest), CoreError> {
        let manifest_url =
            manifest_url(url).ok_or_else(|| refused("not a fixture manifest link"))?;
        // No proxy and no redirect: the request cannot leave this device.
        let client = Client::builder()
            .connect_timeout(provider_connect_timeout())
            .timeout(provider_request_timeout())
            .redirect(reqwest::redirect::Policy::none())
            .no_proxy()
            .build()
            .map_err(|_| unavailable())?;
        let response = client
            .get(manifest_url.clone())
            .send()
            .map_err(|_| unavailable())?;
        if !response.status().is_success() {
            return Err(unavailable());
        }
        let limit = crate::resource_bounds::MAX_PROVIDER_RESPONSE_BYTES as u64;
        let mut body = Vec::new();
        response
            .take(limit + 1)
            .read_to_end(&mut body)
            .map_err(|_| unavailable())?;
        ensure_provider_response_size("fixture manifest", None, body.len())?;
        let manifest: Manifest = serde_json::from_slice(&body)
            .map_err(|_| refused("fixture manifest could not be read"))?;
        if manifest.audio_tracks.len() > MAX_PROVIDER_STREAMS {
            return Err(refused("fixture manifest has too many tracks"));
        }
        Ok((manifest_url, manifest))
    }
}

/// The manifest has one file per format.
fn stream_identity(format_id: &str) -> String {
    format!("fixture-track:{format_id}")
}

fn video_asset(manifest_url: &Url, video: &Video) -> Result<DownloadPlanAsset, CoreError> {
    let url = linked(manifest_url, &video.file)?;
    if !url.path().ends_with(".mp4") {
        return Err(refused("fixture video has an unsupported container"));
    }
    Ok(DownloadPlanAsset {
        stream_identity: Some(format!("fixture-video:{}", video.format_id)),
        asset_id: "video".into(),
        kind: MediaKind::Video,
        url: url.into(),
        relative_path: "items/fixture/video.mp4".into(),
        expected_bytes: Some(video.bytes),
        expected_sha256: None,
        mime_type: Some("video/mp4".into()),
        audio_label: None,
    })
}

fn original_asset(manifest_url: &Url, track: &Track) -> Result<DownloadPlanAsset, CoreError> {
    let file = track_file(manifest_url, &track.file)?;
    Ok(DownloadPlanAsset {
        stream_identity: Some(stream_identity(&track.format_id())),
        asset_id: crate::ORIGINAL_AUDIO_ASSET_ID.into(),
        kind: MediaKind::Audio,
        url: file.url.into(),
        relative_path: format!("items/fixture/audio.{}", file.container),
        expected_bytes: Some(track.bytes),
        expected_sha256: None,
        mime_type: Some(file.mime_type.into()),
        audio_label: Some(AudioTrackLabel {
            language: track.language.clone(),
            track_id: track.track_id.clone(),
            display_name: track.name.clone(),
            auto_generated: false,
        }),
    })
}

impl MediaSource for DubbedFixtureSource {
    fn id(&self) -> &'static str {
        FIXTURE_SOURCE_ID
    }

    fn can_handle(&self, url: &str) -> bool {
        manifest_url(url).is_some() || refused_status(url).is_some()
    }

    fn resolve<'a>(&'a self, url: &'a str) -> SourceFuture<'a, MediaInfo> {
        Box::pin(async move {
            if let Some(status) = refused_status(url) {
                return Err(crate::youtube_source::playability_refusal(status));
            }
            let (manifest_url, manifest) = Self::fetch(url)?;
            let mut formats = manifest
                .audio_tracks
                .iter()
                .map(|track| {
                    let file = track_file(&manifest_url, &track.file)?;
                    Ok(MediaFormat {
                        format_id: track.format_id(),
                        container: file.container.into(),
                        mime_type: Some(file.mime_type.into()),
                        role: StreamRole::AudioOnly,
                        bitrate_bps: track.bitrate_bps,
                        content_length: Some(track.bytes),
                        video: None,
                        audio: Some(AudioFormat {
                            codec: file.container.into(),
                            bitrate_bps: track.bitrate_bps,
                            channels: None,
                            language: Some(track.language.clone()),
                            track: Some(AudioTrackIdentity {
                                track_id: track.track_id.clone(),
                                display_name: track.name.clone(),
                                is_original: track.original,
                            }),
                        }),
                        compatible_direct_play: true,
                    })
                })
                .collect::<Result<Vec<_>, CoreError>>()?;
            for video in &manifest.videos {
                formats.push(MediaFormat {
                    format_id: video.format_id.clone(),
                    container: "mp4".into(),
                    mime_type: Some("video/mp4".into()),
                    role: StreamRole::VideoOnly,
                    bitrate_bps: None,
                    content_length: Some(video.bytes),
                    video: Some(VideoFormat {
                        width: video.width,
                        height: video.height,
                        fps: None,
                        codec: "h264".into(),
                    }),
                    audio: None,
                    compatible_direct_play: true,
                });
            }
            Ok(MediaInfo {
                source: SourceIdentity {
                    provider: FIXTURE_SOURCE_ID.into(),
                    media_id: "dubbed".into(),
                    canonical_url: Some(url.into()),
                },
                title: sanitize_title(&manifest.title),
                duration_ms: Some(manifest.duration_ms),
                thumbnail_url: None,
                formats,
                subtitles: manifest.subtitles.iter().map(Subtitle::track).collect(),
            })
        })
    }

    /// Without videos in the list, "720p" stands for one and has nothing to download. "Audio
    /// only" downloads the original track, with the chosen languages and subtitles.
    fn choices<'a>(&'a self, media: &'a MediaInfo) -> SourceFuture<'a, Vec<QualityChoice>> {
        Box::pin(async move {
            let mut choices = crate::youtube_extract::curate_quality_choices(media);
            if choices.is_empty() {
                choices.push(QualityChoice {
                    choice_id: "fixture".into(),
                    label: "720p".into(),
                    estimated_bytes: None,
                    video_height: Some(720),
                    audio_only: false,
                    compatibility: Compatibility::Preferred,
                });
            }
            choices.extend(crate::youtube_extract::audio_only_choice(media));
            Ok(choices)
        })
    }

    fn download_plan<'a>(
        &'a self,
        media: &'a MediaInfo,
        choice_id: &'a str,
    ) -> SourceFuture<'a, DownloadPlan> {
        self.download_plan_with_audio_tracks(media, choice_id, None, None, &[])
    }

    fn download_plan_with_audio_tracks<'a>(
        &'a self,
        media: &'a MediaInfo,
        choice_id: &'a str,
        subtitle_track_id: Option<&'a str>,
        audio_format_id: Option<&'a str>,
        extra_audio_track_ids: &'a [String],
    ) -> SourceFuture<'a, DownloadPlan> {
        Box::pin(async move {
            let quality = crate::youtube_extract::curate_quality_choices(media)
                .into_iter()
                .chain(crate::youtube_extract::audio_only_choice(media))
                .find(|choice| choice.choice_id == choice_id)
                .ok_or_else(nothing_to_download)?;
            let canonical = media
                .source
                .canonical_url
                .as_deref()
                .ok_or_else(|| refused("missing fixture manifest link"))?;
            let (manifest_url, manifest) = Self::fetch(canonical)?;
            let mut assets = Vec::new();
            if let Some(id) = quality.choice_id.strip_prefix("format:") {
                let video = manifest
                    .videos
                    .iter()
                    .find(|video| video.format_id == id)
                    .ok_or_else(nothing_to_download)?;
                assets.push(video_asset(&manifest_url, video)?);
            }
            let format_id = audio_format_id
                .or_else(|| {
                    crate::default_original_audio(&media.formats)
                        .map(|format| format.format_id.as_str())
                })
                .ok_or_else(nothing_to_download)?;
            let track = manifest
                .audio_tracks
                .iter()
                .find(|track| track.original && track.format_id() == format_id)
                .ok_or_else(nothing_to_download)?;
            assets.push(original_asset(&manifest_url, track)?);
            for extra in extra_audio_track_ids {
                assets.push(self.plan_extra_audio_language(media, extra, "").await?);
            }
            if let Some(track_id) = subtitle_track_id {
                assets.push(self.plan_subtitle(media, track_id).await?);
            }
            Ok(DownloadPlan {
                source: media.source.clone(),
                title: media.title.clone(),
                duration_ms: media.duration_ms,
                quality,
                assets,
            })
        })
    }

    fn plan_formats<'a>(
        &'a self,
        media: &'a MediaInfo,
    ) -> SourceFuture<'a, Vec<(String, DownloadPlanAsset)>> {
        Box::pin(async move {
            let canonical = media
                .source
                .canonical_url
                .as_deref()
                .ok_or_else(|| refused("missing fixture manifest link"))?;
            let (manifest_url, manifest) = Self::fetch(canonical)?;
            let mut planned = Vec::new();
            for video in &manifest.videos {
                planned.push((video.format_id.clone(), video_asset(&manifest_url, video)?));
            }
            for track in manifest.audio_tracks.iter().filter(|track| track.original) {
                planned.push((track.format_id(), original_asset(&manifest_url, track)?));
            }
            Ok(planned)
        })
    }

    fn plan_subtitle<'a>(
        &'a self,
        media: &'a MediaInfo,
        track_id: &'a str,
    ) -> SourceFuture<'a, DownloadPlanAsset> {
        Box::pin(async move {
            let canonical = media
                .source
                .canonical_url
                .as_deref()
                .ok_or_else(|| refused("missing fixture manifest link"))?;
            let (manifest_url, manifest) = Self::fetch(canonical)?;
            let subtitle = manifest
                .subtitles
                .iter()
                .find(|subtitle| subtitle.track_id == track_id)
                .ok_or_else(|| {
                    CoreError::new(
                        ErrorKind::NoCompatibleFormat,
                        "The source no longer offers these subtitles",
                        false,
                    )
                })?;
            let url = manifest_url
                .join(&subtitle.file)
                .map_err(|_| refused("fixture subtitles have no usable link"))?;
            if url.origin() != manifest_url.origin() {
                return Err(refused(
                    "fixture subtitles are not on the manifest's server",
                ));
            }
            crate::subtitle_download_asset("fixture", &subtitle.track(), url.as_str())
        })
    }

    fn plan_extra_audio_language<'a>(
        &'a self,
        media: &'a MediaInfo,
        track_id: &'a str,
        _original_container: &'a str,
    ) -> SourceFuture<'a, DownloadPlanAsset> {
        Box::pin(async move {
            let canonical = media
                .source
                .canonical_url
                .as_deref()
                .ok_or_else(|| refused("missing fixture manifest link"))?;
            let (manifest_url, manifest) = Self::fetch(canonical)?;
            let track = manifest
                .audio_tracks
                .iter()
                .find(|track| track.track_id == track_id && !track.original)
                .ok_or_else(|| {
                    CoreError::new(
                        ErrorKind::NoCompatibleFormat,
                        "Selected audio language is unavailable",
                        false,
                    )
                })?;
            let file = track_file(&manifest_url, &track.file)?;
            Ok(DownloadPlanAsset {
                stream_identity: Some(stream_identity(&track.track_id)),
                asset_id: extra_audio_asset_id(&track.language, &track.track_id),
                kind: MediaKind::Audio,
                url: file.url.into(),
                relative_path: format!(
                    "items/fixture/{}.{}",
                    sanitize_filename(&track.track_id),
                    file.container
                ),
                expected_bytes: Some(track.bytes),
                expected_sha256: None,
                mime_type: Some(file.mime_type.into()),
                audio_label: Some(AudioTrackLabel {
                    language: track.language.clone(),
                    track_id: track.track_id.clone(),
                    display_name: track.name.clone(),
                    auto_generated: false,
                }),
            })
        })
    }
}

#[cfg(test)]
mod tests;
