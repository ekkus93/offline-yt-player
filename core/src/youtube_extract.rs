use crate::domain::{
    AudioFormat, Compatibility, CoreError, ErrorKind, MediaFormat, MediaInfo, QualityChoice,
    SourceIdentity, StreamRole, SubtitleFormat, SubtitleTrack, VideoFormat,
};
use crate::security::{sanitize_title, validate_http_url};
use crate::youtube::recognize_youtube_video_url;
use serde::{Deserialize, Serialize};
use std::cmp::Reverse;

#[derive(Debug, Clone, Serialize, Deserialize)]
pub(crate) struct ExtractedYouTubeMedia {
    pub title: String,
    pub duration_ms: Option<u64>,
    pub thumbnail_url: Option<String>,
    pub streams: Vec<ExtractedStream>,
    pub subtitles: Vec<ExtractedSubtitle>,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub(crate) struct ExtractedSubtitle {
    pub id: String,
    pub url: String,
    pub language: String,
    pub label: Option<String>,
    pub auto_generated: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub(crate) struct ExtractedStream {
    pub id: String,
    pub url: String,
    pub container: String,
    pub mime_type: Option<String>,
    pub bitrate_bps: Option<u64>,
    pub content_length: Option<u64>,
    pub width: Option<u32>,
    pub height: Option<u32>,
    pub fps: Option<u32>,
    pub video_codec: Option<String>,
    pub audio_codec: Option<String>,
    pub audio_channels: Option<u8>,
    /// Present when the provider lists this audio stream once per language.
    #[serde(default)]
    pub audio_track: Option<ExtractedAudioTrack>,
    /// Set for the loudness-compressed rendition a provider lists under the same itag.
    #[serde(default)]
    pub drc: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub(crate) struct ExtractedAudioTrack {
    pub id: String,
    pub language: String,
    pub display_name: String,
    pub is_original: bool,
}

pub(crate) fn normalize_extracted_media(
    source_url: &str,
    extracted: &ExtractedYouTubeMedia,
) -> Result<MediaInfo, CoreError> {
    let recognized = recognize_youtube_video_url(source_url)?;
    if extracted.streams.is_empty() {
        return Err(CoreError::new(
            ErrorKind::SourceChanged,
            "YouTube extraction returned no media streams",
            false,
        ));
    }
    if let Some(thumbnail) = extracted.thumbnail_url.as_deref() {
        validate_http_url(thumbnail)?;
    }
    let formats = extracted
        .streams
        .iter()
        .map(normalize_stream)
        .collect::<Result<Vec<_>, _>>()?;
    let subtitles = extracted
        .subtitles
        .iter()
        .take(128)
        .map(|subtitle| SubtitleTrack {
            track_id: subtitle.id.clone(),
            format: SubtitleFormat {
                language: subtitle.language.clone(),
                label: subtitle.label.clone(),
                format: "vtt".into(),
                auto_generated: subtitle.auto_generated,
            },
            estimated_bytes: None,
        })
        .collect();
    Ok(MediaInfo {
        source: SourceIdentity {
            provider: "youtube".into(),
            media_id: recognized.video_id,
            canonical_url: Some(recognized.canonical_url),
        },
        title: sanitize_title(&extracted.title),
        duration_ms: extracted.duration_ms,
        thumbnail_url: extracted.thumbnail_url.clone(),
        formats,
        subtitles,
    })
}

fn normalize_stream(stream: &ExtractedStream) -> Result<MediaFormat, CoreError> {
    validate_http_url(&stream.url)?;
    let video = match stream.video_codec.as_ref() {
        Some(codec) => {
            let width = stream.width.filter(|width| *width > 0).ok_or_else(|| {
                CoreError::new(
                    ErrorKind::SourceChanged,
                    "YouTube video stream width was absent or invalid",
                    false,
                )
            })?;
            let height = stream.height.filter(|height| *height > 0).ok_or_else(|| {
                CoreError::new(
                    ErrorKind::SourceChanged,
                    "YouTube video stream height was absent or invalid",
                    false,
                )
            })?;
            Some(VideoFormat {
                width,
                height,
                fps: stream.fps,
                codec: codec.clone(),
            })
        }
        None => None,
    };
    let audio = stream.audio_codec.as_ref().map(|codec| AudioFormat {
        codec: codec.clone(),
        bitrate_bps: stream.bitrate_bps,
        channels: stream.audio_channels,
        language: stream
            .audio_track
            .as_ref()
            .map(|track| track.language.clone()),
        track: stream
            .audio_track
            .as_ref()
            .map(|track| crate::domain::AudioTrackIdentity {
                track_id: track.id.clone(),
                display_name: track.display_name.clone(),
                is_original: track.is_original,
            }),
    });
    let role = match (video.is_some(), audio.is_some()) {
        (true, true) => StreamRole::Combined,
        (true, false) => StreamRole::VideoOnly,
        (false, true) => StreamRole::AudioOnly,
        (false, false) => {
            return Err(CoreError::new(
                ErrorKind::SourceChanged,
                "YouTube extraction returned a stream without audio or video",
                false,
            ));
        }
    };
    let compatible_direct_play = matches!(
        (
            stream.container.as_str(),
            stream.video_codec.as_deref(),
            stream.audio_codec.as_deref()
        ),
        ("mp4", Some("h264"), Some("aac"))
            | ("mp4", Some("h264"), None)
            | ("m4a", None, Some("aac"))
            | ("webm", Some("vp9"), None)
            | ("webm", None, Some("opus"))
    );
    Ok(MediaFormat {
        format_id: stream.id.clone(),
        container: stream.container.clone(),
        mime_type: stream.mime_type.clone(),
        role,
        bitrate_bps: stream.bitrate_bps,
        content_length: stream.content_length,
        video,
        audio,
        compatible_direct_play,
    })
}

/// Choice id of "Audio only": the original audio stream and no video. It names no format, so
/// a later resolution picks the stream again by the same rule.
pub(crate) const AUDIO_ONLY_CHOICE_ID: &str = "audio-only";

/// "Best compatible" never picks above this many pixels on the video's shorter side.
const MAX_RECOMMENDED_SHORT_SIDE: u32 = 1080;

/// One choice per video height, best first. Only formats that can be downloaded and played as
/// they are count: the app neither muxes nor converts (ADR 0004), and a video-only stream
/// needs a playable original audio stream beside it.
pub(crate) fn curate_quality_choices(media: &MediaInfo) -> Vec<QualityChoice> {
    let has_audio = crate::default_original_audio(&media.formats).is_some();
    let mut formats = media
        .formats
        .iter()
        .filter(|format| {
            format.video.is_some()
                && format.compatible_direct_play
                && (format.role == StreamRole::Combined || has_audio)
        })
        .collect::<Vec<_>>();
    formats.sort_by_key(|format| format_rank(format));
    formats.dedup_by_key(|format| format.video.as_ref().map(|video| video.height));
    formats.into_iter().map(quality_choice).collect()
}

/// "Audio only", offered when the source has a separate audio stream that plays as it is. It is
/// the stream a video quality would be paired with (`default_original_audio`).
pub(crate) fn audio_only_choice(media: &MediaInfo) -> Option<QualityChoice> {
    let audio = crate::default_original_audio(&media.formats)?;
    Some(QualityChoice {
        choice_id: AUDIO_ONLY_CHOICE_ID.into(),
        label: "Audio only".into(),
        estimated_bytes: audio.content_length,
        video_height: None,
        audio_only: true,
        compatibility: Compatibility::Compatible,
    })
}

/// "Best compatible": the highest H.264 MP4 quality up to 1080p; without one, the highest
/// other playable quality up to 1080p; with only larger ones, the smallest of them. "Audio
/// only" is picked only when there is no video at all.
pub(crate) fn recommended_choice_id(
    media: &MediaInfo,
    choices: &[QualityChoice],
) -> Option<String> {
    // Curated choices are ordered highest first.
    let videos = choices
        .iter()
        .filter_map(|choice| {
            let id = choice.choice_id.strip_prefix("format:")?;
            let format = media.formats.iter().find(|format| format.format_id == id)?;
            let video = format.video.as_ref()?;
            Some((choice, video.width.min(video.height), is_h264_mp4(format)))
        })
        .collect::<Vec<_>>();
    let within = |short_side: u32| short_side <= MAX_RECOMMENDED_SHORT_SIDE;
    videos
        .iter()
        .find(|(_, side, h264)| within(*side) && *h264)
        .or_else(|| videos.iter().find(|(_, side, _)| within(*side)))
        .or_else(|| videos.last())
        .map(|(choice, _, _)| choice.choice_id.clone())
        .or_else(|| choices.first().map(|choice| choice.choice_id.clone()))
}

fn is_h264_mp4(format: &MediaFormat) -> bool {
    format.container == "mp4"
        && format
            .video
            .as_ref()
            .is_some_and(|video| video.codec == "h264")
}

pub(crate) fn quality_choice(format: &MediaFormat) -> QualityChoice {
    QualityChoice {
        choice_id: format!("format:{}", format.format_id),
        label: format
            .video
            .as_ref()
            .map(|video| format!("{}p", video.height))
            .unwrap_or_else(|| "Video".into()),
        estimated_bytes: format.content_length,
        video_height: format.video.as_ref().map(|video| video.height),
        audio_only: false,
        compatibility: format_compatibility(format),
    }
}

fn format_compatibility(format: &MediaFormat) -> Compatibility {
    if format.compatible_direct_play {
        if format.role == StreamRole::Combined {
            Compatibility::Preferred
        } else {
            Compatibility::RequiresSeparateAssets
        }
    } else {
        Compatibility::RequiresMuxing
    }
}

fn format_rank(
    format: &MediaFormat,
) -> (
    Reverse<u32>,
    u8,
    bool,
    u8,
    Reverse<u64>,
    Reverse<u32>,
    String,
    String,
    String,
) {
    let video = format.video.as_ref();
    (
        Reverse(video.map_or(0, |video| video.height)),
        compatibility_rank(format_compatibility(format)),
        !is_h264_mp4(format),
        role_rank(format.role),
        Reverse(format.bitrate_bps.unwrap_or(0)),
        Reverse(video.and_then(|video| video.fps).unwrap_or(0)),
        video.map_or_else(String::new, |video| video.codec.clone()),
        format.container.clone(),
        format.format_id.clone(),
    )
}

fn compatibility_rank(value: Compatibility) -> u8 {
    match value {
        Compatibility::Preferred => 0,
        Compatibility::Compatible | Compatibility::RequiresSeparateAssets => 1,
        Compatibility::RequiresMuxing => 2,
        Compatibility::Unsupported => 3,
    }
}

fn role_rank(value: StreamRole) -> u8 {
    match value {
        StreamRole::Combined => 0,
        StreamRole::VideoOnly => 1,
        StreamRole::AudioOnly => 2,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::AudioFormat;

    fn fixture() -> ExtractedYouTubeMedia {
        ExtractedYouTubeMedia {
            title: "  Example\nVideo  ".into(),
            duration_ms: Some(12_345),
            thumbnail_url: Some("https://i.ytimg.com/example.jpg".into()),
            streams: vec![
                ExtractedStream {
                    id: "22".into(),
                    url: "https://media.example/combined.mp4".into(),
                    container: "mp4".into(),
                    mime_type: Some("video/mp4".into()),
                    bitrate_bps: Some(1_500_000),
                    content_length: Some(2_000_000),
                    width: Some(1280),
                    height: Some(720),
                    fps: Some(30),
                    video_codec: Some("h264".into()),
                    audio_codec: Some("aac".into()),
                    audio_channels: Some(2),
                    audio_track: None,
                    drc: false,
                },
                ExtractedStream {
                    id: "137".into(),
                    url: "https://media.example/video.mp4".into(),
                    container: "mp4".into(),
                    mime_type: Some("video/mp4".into()),
                    bitrate_bps: Some(3_000_000),
                    content_length: Some(4_000_000),
                    width: Some(1920),
                    height: Some(1080),
                    fps: Some(30),
                    video_codec: Some("h264".into()),
                    audio_codec: None,
                    audio_channels: None,
                    audio_track: None,
                    drc: false,
                },
            ],
            subtitles: vec![ExtractedSubtitle {
                id: "en".into(),
                url: "https://www.youtube.com/api/timedtext?v=x&lang=en".into(),
                language: "en".into(),
                label: Some("English".into()),
                auto_generated: false,
            }],
        }
    }

    fn stream(
        id: &str,
        height: u32,
        role: StreamRole,
        compatible: bool,
        bitrate: u64,
        fps: u32,
        codec: &str,
    ) -> MediaFormat {
        MediaFormat {
            format_id: id.into(),
            container: if compatible { "mp4" } else { "webm" }.into(),
            mime_type: Some("video/mp4".into()),
            role,
            bitrate_bps: Some(bitrate),
            content_length: Some(bitrate / 8),
            video: Some(VideoFormat {
                width: height.saturating_mul(16) / 9,
                height,
                fps: Some(fps),
                codec: codec.into(),
            }),
            audio: (role == StreamRole::Combined).then(|| AudioFormat {
                codec: "aac".into(),
                bitrate_bps: Some(128_000),
                channels: Some(2),
                language: None,
                track: None,
            }),
            compatible_direct_play: compatible,
        }
    }

    fn audio(id: &str, codec: &str, container: &str, bitrate: u64) -> MediaFormat {
        MediaFormat {
            format_id: id.into(),
            container: container.into(),
            mime_type: None,
            role: StreamRole::AudioOnly,
            bitrate_bps: Some(bitrate),
            content_length: Some(bitrate * 2),
            video: None,
            audio: Some(AudioFormat {
                codec: codec.into(),
                bitrate_bps: Some(bitrate),
                channels: Some(2),
                language: None,
                track: None,
            }),
            compatible_direct_play: true,
        }
    }

    /// The formats beside an audio stream, without which no video-only stream is a choice.
    fn media_with_formats(mut formats: Vec<MediaFormat>) -> MediaInfo {
        formats.push(audio("140", "aac", "m4a", 128_000));
        media_without_audio(formats)
    }

    fn media_without_audio(formats: Vec<MediaFormat>) -> MediaInfo {
        MediaInfo {
            source: SourceIdentity::new("youtube", "dQw4w9WgXcQ"),
            title: "Example".into(),
            duration_ms: Some(1_000),
            thumbnail_url: None,
            formats,
            subtitles: Vec::new(),
        }
    }

    #[test]
    fn normalizes_metadata_stream_roles_and_subtitles() {
        let media = normalize_extracted_media("https://youtu.be/dQw4w9WgXcQ", &fixture()).unwrap();
        assert_eq!(media.source.media_id, "dQw4w9WgXcQ");
        assert_eq!(media.source.provider, "youtube");
        assert_eq!(media.title, "Example Video");
        assert_eq!(media.formats[0].role, StreamRole::Combined);
        assert_eq!(media.formats[1].role, StreamRole::VideoOnly);
        assert_eq!(media.subtitles.len(), 1);
        assert_eq!(media.subtitles[0].format.language, "en");
        assert_eq!(media.subtitles[0].format.label.as_deref(), Some("English"));
    }

    #[test]
    fn curates_provider_independent_quality_choices() {
        let mut media =
            normalize_extracted_media("https://www.youtube.com/watch?v=dQw4w9WgXcQ", &fixture())
                .unwrap();
        media.formats.push(audio("140", "aac", "m4a", 128_000));
        let choices = curate_quality_choices(&media);
        assert_eq!(choices.len(), 2);
        assert_eq!(choices[0].label, "1080p");
        assert_eq!(
            choices[0].compatibility,
            Compatibility::RequiresSeparateAssets
        );
        assert_eq!(choices[1].label, "720p");
        assert_eq!(choices[1].compatibility, Compatibility::Preferred);
    }

    /// A listed quality must be one the planner accepts (ADR 0004: nothing is muxed).
    #[test]
    fn a_quality_that_would_need_muxing_is_not_offered() {
        let media = media_with_formats(vec![
            stream(
                "av1-only",
                2160,
                StreamRole::VideoOnly,
                false,
                9_000_000,
                60,
                "av1",
            ),
            stream(
                "vp8-muxed",
                480,
                StreamRole::Combined,
                false,
                900_000,
                30,
                "vp8",
            ),
            stream(
                "h264",
                720,
                StreamRole::VideoOnly,
                true,
                2_500_000,
                30,
                "h264",
            ),
        ]);
        let choices = curate_quality_choices(&media);
        assert_eq!(
            choices
                .iter()
                .map(|choice| choice.label.as_str())
                .collect::<Vec<_>>(),
            ["720p"]
        );
    }

    #[test]
    fn a_video_only_stream_needs_an_audio_stream_to_be_a_choice() {
        let media = media_without_audio(vec![
            stream(
                "137",
                1080,
                StreamRole::VideoOnly,
                true,
                3_000_000,
                30,
                "h264",
            ),
            stream("22", 720, StreamRole::Combined, true, 1_500_000, 30, "h264"),
        ]);
        let choices = curate_quality_choices(&media);
        assert_eq!(choices.len(), 1);
        assert_eq!(choices[0].choice_id, "format:22");
        assert_eq!(audio_only_choice(&media), None);
    }

    #[test]
    fn audio_only_is_the_stream_a_video_would_be_paired_with() {
        let media = media_with_formats(vec![
            stream(
                "137",
                1080,
                StreamRole::VideoOnly,
                true,
                3_000_000,
                30,
                "h264",
            ),
            audio("251", "opus", "webm", 160_000),
        ]);
        let choice = audio_only_choice(&media).unwrap();
        assert_eq!(choice.choice_id, "audio-only");
        assert_eq!(choice.label, "Audio only");
        assert!(choice.audio_only);
        assert_eq!(choice.video_height, None);
        assert_eq!(choice.estimated_bytes, Some(320_000));
    }

    fn recommended(formats: Vec<MediaFormat>) -> Option<String> {
        let media = media_with_formats(formats);
        let mut choices = curate_quality_choices(&media);
        choices.extend(audio_only_choice(&media));
        recommended_choice_id(&media, &choices)
    }

    #[test]
    fn best_compatible_is_the_highest_h264_up_to_1080p() {
        let video = |id: &str, height, codec: &str| {
            stream(
                id,
                height,
                StreamRole::VideoOnly,
                true,
                2_000_000,
                30,
                codec,
            )
        };
        assert_eq!(
            recommended(vec![
                video("vp9-2160", 2160, "vp9"),
                video("h264-1440", 1440, "h264"),
                video("vp9-1080", 1080, "vp9"),
                video("h264-720", 720, "h264"),
                video("h264-480", 480, "h264"),
            ]),
            Some("format:h264-720".into()),
            "H.264 comes before a larger VP9, and nothing above 1080p"
        );
        assert_eq!(
            recommended(vec![
                video("vp9-2160", 2160, "vp9"),
                video("vp9-1080", 1080, "vp9")
            ]),
            Some("format:vp9-1080".into())
        );
        assert_eq!(
            recommended(vec![
                video("vp9-2160", 2160, "vp9"),
                video("vp9-1440", 1440, "vp9")
            ]),
            Some("format:vp9-1440".into()),
            "with only larger ones, the smallest"
        );
        assert_eq!(recommended(Vec::new()), Some("audio-only".into()));
    }

    /// An upright 1080 by 1920 video is 1080p in the sense the cap means.
    #[test]
    fn the_cap_is_on_the_shorter_side() {
        let mut upright = stream(
            "h264-up",
            1920,
            StreamRole::VideoOnly,
            true,
            3_000_000,
            30,
            "h264",
        );
        upright.video.as_mut().unwrap().width = 1080;
        let mut small = stream(
            "h264-small",
            1280,
            StreamRole::VideoOnly,
            true,
            2_000_000,
            30,
            "h264",
        );
        small.video.as_mut().unwrap().width = 720;
        assert_eq!(
            recommended(vec![small, upright]),
            Some("format:h264-up".into())
        );
    }

    #[test]
    fn at_one_height_h264_mp4_is_preferred_to_a_higher_bitrate_vp9() {
        let mut vp9 = stream(
            "vp9",
            1080,
            StreamRole::VideoOnly,
            true,
            4_000_000,
            30,
            "vp9",
        );
        vp9.container = "webm".into();
        let choices = curate_quality_choices(&media_with_formats(vec![
            vp9,
            stream(
                "h264",
                1080,
                StreamRole::VideoOnly,
                true,
                3_000_000,
                30,
                "h264",
            ),
        ]));
        assert_eq!(choices[0].choice_id, "format:h264");
    }

    #[test]
    fn quality_dedup_prefers_direct_combined_even_when_provider_order_is_adversarial() {
        let media = media_with_formats(vec![
            stream(
                "mux-first",
                720,
                StreamRole::VideoOnly,
                false,
                3_000_000,
                30,
                "av1",
            ),
            stream(
                "split-second",
                720,
                StreamRole::VideoOnly,
                true,
                2_500_000,
                30,
                "h264",
            ),
            stream(
                "combined-last",
                720,
                StreamRole::Combined,
                true,
                1_500_000,
                30,
                "h264",
            ),
        ]);

        let choices = curate_quality_choices(&media);

        assert_eq!(choices.len(), 1);
        assert_eq!(choices[0].choice_id, "format:combined-last");
        assert_eq!(choices[0].compatibility, Compatibility::Preferred);
    }

    #[test]
    fn quality_dedup_prefers_compatible_split_over_mux_required() {
        let media = media_with_formats(vec![
            stream(
                "mux-first",
                1080,
                StreamRole::VideoOnly,
                false,
                5_000_000,
                60,
                "av1",
            ),
            stream(
                "split-second",
                1080,
                StreamRole::VideoOnly,
                true,
                3_500_000,
                30,
                "h264",
            ),
        ]);

        let choices = curate_quality_choices(&media);

        assert_eq!(choices.len(), 1);
        assert_eq!(choices[0].choice_id, "format:split-second");
        assert_eq!(
            choices[0].compatibility,
            Compatibility::RequiresSeparateAssets
        );
    }

    #[test]
    fn quality_ranking_has_deterministic_tie_breakers() {
        let media = media_with_formats(vec![
            stream(
                "id-b",
                720,
                StreamRole::VideoOnly,
                true,
                2_500_000,
                30,
                "h264",
            ),
            stream(
                "id-a",
                720,
                StreamRole::VideoOnly,
                true,
                2_500_000,
                30,
                "h264",
            ),
            stream(
                "id-high-fps",
                720,
                StreamRole::VideoOnly,
                true,
                2_500_000,
                60,
                "h264",
            ),
            stream(
                "id-high-bitrate",
                720,
                StreamRole::VideoOnly,
                true,
                3_000_000,
                30,
                "h264",
            ),
        ]);

        let choices = curate_quality_choices(&media);

        assert_eq!(choices.len(), 1);
        assert_eq!(choices[0].choice_id, "format:id-high-bitrate");
    }

    #[test]
    fn signed_provider_stream_urls_do_not_cross_normalized_or_ffi_boundary() {
        let mut extracted = fixture();
        extracted.streams[0].url =
            "https://rr.example/videoplayback?sig=SECRET_TOKEN&expire=999".into();
        let media =
            normalize_extracted_media("https://www.youtube.com/watch?v=dQw4w9WgXcQ", &extracted)
                .unwrap();

        let normalized_debug = format!("{media:?}");
        assert!(!normalized_debug.contains("SECRET_TOKEN"));
        assert!(!normalized_debug.contains("videoplayback"));

        let summary = crate::FfiMediaSummary::from(&media);
        let ffi_debug = format!("{summary:?}");
        assert!(!ffi_debug.contains("SECRET_TOKEN"));
        assert!(!ffi_debug.contains("videoplayback"));
    }

    #[test]
    fn video_stream_without_positive_dimensions_fails_closed() {
        let mut extracted = fixture();
        extracted.streams[0].width = None;
        assert_eq!(
            normalize_extracted_media("https://youtu.be/dQw4w9WgXcQ", &extracted)
                .unwrap_err()
                .kind,
            ErrorKind::SourceChanged
        );

        let mut extracted = fixture();
        extracted.streams[0].height = Some(0);
        assert_eq!(
            normalize_extracted_media("https://youtu.be/dQw4w9WgXcQ", &extracted)
                .unwrap_err()
                .kind,
            ErrorKind::SourceChanged
        );
    }

    #[test]
    fn rejects_empty_or_malformed_extraction() {
        let mut extracted = fixture();
        extracted.streams.clear();
        assert_eq!(
            normalize_extracted_media("https://youtu.be/dQw4w9WgXcQ", &extracted)
                .unwrap_err()
                .kind,
            ErrorKind::SourceChanged
        );
        let mut extracted = fixture();
        extracted.streams[0].url = "javascript:alert(1)".into();
        assert_eq!(
            normalize_extracted_media("https://youtu.be/dQw4w9WgXcQ", &extracted)
                .unwrap_err()
                .kind,
            ErrorKind::InvalidInput
        );
    }
}
