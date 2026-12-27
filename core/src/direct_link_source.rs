//! Production adapter for direct links: an http(s) URL that points straight at a media file
//! the user is entitled to download (ADR 0007).
//!
//! The adapter only claims URLs whose path ends in a supported media extension, so any other
//! URL is still rejected offline (startup preflight and "unsupported without network" rules).
//! Analysis makes one small request to confirm the server answers with a media file and to
//! learn its size; codecs are not probed, so playback compatibility is left to Media3, whose
//! failure path is the existing safe player error.

use crate::domain::{
    AudioFormat, Compatibility, CoreError, DownloadPlan, DownloadPlanAsset, ErrorKind, MediaFormat,
    MediaInfo, MediaKind, QualityChoice, SourceIdentity, StreamRole,
};
use crate::resource_bounds::{
    MAX_PROVIDER_REDIRECTS, provider_connect_timeout, provider_request_timeout,
};
use crate::security::{sanitize_filename, sanitize_title, validate_http_url};
use crate::source::{MediaSource, SourceFuture};
use reqwest::StatusCode;
use reqwest::blocking::Client;
use reqwest::header::{CONTENT_LENGTH, CONTENT_RANGE, CONTENT_TYPE, RANGE};
use sha2::{Digest, Sha256};

pub const DIRECT_LINK_PROVIDER: &str = "direct-link";
/// A direct link names exactly one stream: the file at that address.
const DIRECT_LINK_STREAM: &str = "direct-link:file";

const CHOICE_ID: &str = "original";
/// Fixed message for a direct link whose server does not return a media file.
pub(crate) const NOT_MEDIA_MESSAGE: &str = "The link did not return a media file";

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
struct DirectMediaType {
    extension: &'static str,
    container: &'static str,
    mime_type: &'static str,
    audio_only: bool,
}

const SUPPORTED_TYPES: &[DirectMediaType] = &[
    DirectMediaType {
        extension: "mp4",
        container: "mp4",
        mime_type: "video/mp4",
        audio_only: false,
    },
    DirectMediaType {
        extension: "m4v",
        container: "mp4",
        mime_type: "video/mp4",
        audio_only: false,
    },
    DirectMediaType {
        extension: "webm",
        container: "webm",
        mime_type: "video/webm",
        audio_only: false,
    },
    DirectMediaType {
        extension: "m4a",
        container: "m4a",
        mime_type: "audio/mp4",
        audio_only: true,
    },
    DirectMediaType {
        extension: "mp3",
        container: "mp3",
        mime_type: "audio/mpeg",
        audio_only: true,
    },
];

#[derive(Debug, Clone)]
pub struct DirectLinkSource {
    client: Client,
}

impl Default for DirectLinkSource {
    fn default() -> Self {
        Self {
            client: Client::builder()
                .connect_timeout(provider_connect_timeout())
                .timeout(provider_request_timeout())
                .redirect(reqwest::redirect::Policy::limited(MAX_PROVIDER_REDIRECTS))
                .build()
                .expect("static direct-link HTTP client configuration"),
        }
    }
}

/// The supported media type named by the URL's path, if any. Query and fragment are ignored.
fn media_type_for(url: &str) -> Option<DirectMediaType> {
    let parsed = url::Url::parse(url).ok()?;
    let segment = parsed.path_segments()?.next_back()?.to_ascii_lowercase();
    let (_, extension) = segment.rsplit_once('.')?;
    SUPPORTED_TYPES
        .iter()
        .copied()
        .find(|t| t.extension == extension)
}

/// A readable title from the last path segment, without its extension.
fn title_for(url: &str) -> String {
    let segment = url::Url::parse(url)
        .ok()
        .and_then(|parsed| parsed.path_segments()?.next_back().map(percent_decode))
        .unwrap_or_default();
    let stem = segment
        .rsplit_once('.')
        .map_or(segment.as_str(), |(stem, _)| stem);
    let readable = stem.replace(['_', '+'], " ");
    let title = sanitize_title(readable.trim());
    if title.trim().is_empty() {
        "Direct link".into()
    } else {
        title
    }
}

fn percent_decode(segment: &str) -> String {
    let bytes = segment.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%' && i + 2 < bytes.len() {
            let hex = std::str::from_utf8(&bytes[i + 1..i + 3]).ok();
            if let Some(value) = hex.and_then(|h| u8::from_str_radix(h, 16).ok()) {
                out.push(value);
                i += 3;
                continue;
            }
        }
        out.push(bytes[i]);
        i += 1;
    }
    String::from_utf8_lossy(&out).into_owned()
}

/// A stable, non-reversible id for the link (the URL itself may carry signed query tokens).
fn media_id_for(url: &str) -> String {
    let digest = Sha256::digest(url.as_bytes());
    digest
        .iter()
        .take(8)
        .map(|byte| format!("{byte:02x}"))
        .collect()
}

/// Whether a server-declared Content-Type is acceptable for a media download.
fn content_type_is_media(content_type: Option<&str>) -> bool {
    let Some(value) = content_type else {
        return true;
    };
    let essence = value
        .split(';')
        .next()
        .unwrap_or("")
        .trim()
        .to_ascii_lowercase();
    essence.is_empty()
        || essence.starts_with("video/")
        || essence.starts_with("audio/")
        || matches!(
            essence.as_str(),
            "application/octet-stream" | "binary/octet-stream" | "application/mp4"
        )
}

struct Probe {
    content_length: Option<u64>,
}

impl DirectLinkSource {
    /// Confirm the link answers with a media file and learn its size. HEAD first; servers that
    /// refuse HEAD get a one-byte ranged GET instead.
    fn probe(&self, url: &str) -> Result<Probe, CoreError> {
        let head = self.client.head(url).send().map_err(network_error)?;
        let response = if head.status().is_success() {
            head
        } else if matches!(
            head.status(),
            StatusCode::METHOD_NOT_ALLOWED | StatusCode::NOT_IMPLEMENTED | StatusCode::FORBIDDEN
        ) {
            self.client
                .get(url)
                .header(RANGE, "bytes=0-0")
                .send()
                .map_err(network_error)?
        } else {
            head
        };
        let status = response.status();
        if !status.is_success() {
            return Err(CoreError::new(
                ErrorKind::HttpStatus,
                "The link's server refused the request",
                status.is_server_error()
                    || matches!(
                        status,
                        StatusCode::REQUEST_TIMEOUT | StatusCode::TOO_MANY_REQUESTS
                    ),
            ));
        }
        let headers = response.headers();
        let content_type = headers.get(CONTENT_TYPE).and_then(|v| v.to_str().ok());
        if !content_type_is_media(content_type) {
            return Err(CoreError::new(
                ErrorKind::NoCompatibleFormat,
                NOT_MEDIA_MESSAGE,
                false,
            ));
        }
        let content_length = if status == StatusCode::PARTIAL_CONTENT {
            // "bytes 0-0/12345": the total after the slash is the file size.
            headers
                .get(CONTENT_RANGE)
                .and_then(|v| v.to_str().ok())
                .and_then(|range| range.rsplit_once('/'))
                .and_then(|(_, total)| total.trim().parse::<u64>().ok())
        } else {
            headers
                .get(CONTENT_LENGTH)
                .and_then(|v| v.to_str().ok())
                .and_then(|length| length.trim().parse::<u64>().ok())
        };
        Ok(Probe {
            content_length: content_length.filter(|bytes| *bytes > 0),
        })
    }
}

fn network_error(error: reqwest::Error) -> CoreError {
    if error.is_timeout() {
        CoreError::new(
            ErrorKind::NetworkTimeout,
            "The link's server did not respond in time",
            true,
        )
    } else {
        CoreError::new(
            ErrorKind::NetworkUnavailable,
            "The link's server could not be reached",
            true,
        )
    }
}

fn unsupported() -> CoreError {
    CoreError::new(
        ErrorKind::UnsupportedSource,
        "This URL is not a supported direct media link",
        false,
    )
}

impl MediaSource for DirectLinkSource {
    fn id(&self) -> &'static str {
        DIRECT_LINK_PROVIDER
    }

    fn can_handle(&self, url: &str) -> bool {
        validate_http_url(url).is_ok() && media_type_for(url).is_some()
    }

    fn resolve<'a>(&'a self, url: &'a str) -> SourceFuture<'a, MediaInfo> {
        Box::pin(async move {
            validate_http_url(url)?;
            let media_type = media_type_for(url).ok_or_else(unsupported)?;
            let probe = self.probe(url)?;
            Ok(MediaInfo {
                source: SourceIdentity {
                    provider: DIRECT_LINK_PROVIDER.into(),
                    media_id: media_id_for(url),
                    canonical_url: Some(url.into()),
                },
                title: title_for(url),
                duration_ms: None,
                thumbnail_url: None,
                formats: vec![MediaFormat {
                    format_id: CHOICE_ID.into(),
                    container: media_type.container.into(),
                    mime_type: Some(media_type.mime_type.into()),
                    role: if media_type.audio_only {
                        StreamRole::AudioOnly
                    } else {
                        StreamRole::Combined
                    },
                    bitrate_bps: None,
                    content_length: probe.content_length,
                    // Codecs and resolution are unknown without probing the file itself.
                    video: None,
                    audio: media_type.audio_only.then(|| AudioFormat {
                        codec: media_type.container.into(),
                        bitrate_bps: None,
                        channels: None,
                        language: None,
                        track: None,
                    }),
                    compatible_direct_play: true,
                }],
                subtitles: Vec::new(),
            })
        })
    }

    fn choices<'a>(&'a self, media: &'a MediaInfo) -> SourceFuture<'a, Vec<QualityChoice>> {
        Box::pin(async move {
            let format = media.formats.first().ok_or_else(|| {
                CoreError::new(ErrorKind::NoCompatibleFormat, NOT_MEDIA_MESSAGE, false)
            })?;
            Ok(vec![original_choice(format)])
        })
    }

    /// The link is the stream, in an old plan as in a new one.
    fn legacy_stream_identity(
        &self,
        _plan: &DownloadPlan,
        asset: &DownloadPlanAsset,
    ) -> Option<String> {
        matches!(asset.kind, MediaKind::Video | MediaKind::Audio).then(|| DIRECT_LINK_STREAM.into())
    }

    fn download_plan<'a>(
        &'a self,
        media: &'a MediaInfo,
        choice_id: &'a str,
    ) -> SourceFuture<'a, DownloadPlan> {
        Box::pin(async move {
            if choice_id != CHOICE_ID {
                return Err(CoreError::new(
                    ErrorKind::NoCompatibleFormat,
                    "Unknown direct-link choice",
                    false,
                ));
            }
            let url = media.source.canonical_url.as_deref().ok_or_else(|| {
                CoreError::new(ErrorKind::InvalidInput, "Missing canonical URL", false)
            })?;
            validate_http_url(url)?;
            let media_type = media_type_for(url).ok_or_else(unsupported)?;
            let format = media.formats.first().ok_or_else(|| {
                CoreError::new(ErrorKind::NoCompatibleFormat, NOT_MEDIA_MESSAGE, false)
            })?;
            let media_id = sanitize_filename(&media.source.media_id);
            Ok(DownloadPlan {
                source: media.source.clone(),
                title: media.title.clone(),
                duration_ms: media.duration_ms,
                quality: original_choice(format),
                assets: vec![DownloadPlanAsset {
                    stream_identity: Some(DIRECT_LINK_STREAM.into()),
                    audio_label: None,
                    asset_id: if media_type.audio_only {
                        "audio"
                    } else {
                        "combined"
                    }
                    .into(),
                    kind: if media_type.audio_only {
                        MediaKind::Audio
                    } else {
                        MediaKind::Video
                    },
                    url: url.into(),
                    relative_path: format!("items/{media_id}/{media_id}.{}", media_type.extension),
                    expected_bytes: format.content_length,
                    expected_sha256: None,
                    mime_type: Some(media_type.mime_type.into()),
                }],
            })
        })
    }
}

fn original_choice(format: &MediaFormat) -> QualityChoice {
    let audio_only = format.role == StreamRole::AudioOnly;
    QualityChoice {
        choice_id: CHOICE_ID.into(),
        label: if audio_only {
            "Original audio file"
        } else {
            "Original file"
        }
        .into(),
        estimated_bytes: format.content_length,
        video_height: None,
        audio_only,
        compatibility: Compatibility::Compatible,
    }
}

#[cfg(test)]
#[path = "direct_link_source/tests.rs"]
mod tests;
