use super::*;

pub(super) fn extract_player_json(html: &str) -> Result<Value, CoreError> {
    let marker = "ytInitialPlayerResponse = ";
    let start = html
        .find(marker)
        .ok_or_else(|| source_changed("YouTube player response marker was absent"))?
        + marker.len();
    let tail = &html[start..];
    let end = tail
        .find(";</script>")
        .or_else(|| tail.find(";var "))
        .ok_or_else(|| source_changed("YouTube player response terminator was absent"))?;
    serde_json::from_str(&tail[..end])
        .map_err(|_| source_changed("YouTube player response JSON was malformed"))
}

/// The anonymous visitor ID the watch page assigns to this request (`"VISITOR_DATA"` in the page
/// config, or `visitorData` in the response context). It is an opaque, URL-safe token; anything
/// else, or anything oversized, is ignored rather than forwarded to the player endpoint.
pub(super) fn extract_visitor_data(html: &str) -> Option<String> {
    for key in ["\"VISITOR_DATA\":\"", "\"visitorData\":\""] {
        let Some(start) = html.find(key).map(|index| index + key.len()) else {
            continue;
        };
        let value: String = html[start..]
            .chars()
            .take_while(|c| c.is_ascii_alphanumeric() || matches!(c, '_' | '-' | '%' | '='))
            .take(MAX_VISITOR_DATA_BYTES + 1)
            .collect();
        if !value.is_empty() && value.len() <= MAX_VISITOR_DATA_BYTES {
            return Some(value);
        }
    }
    None
}

pub(super) fn parse_player(v: &Value) -> Result<ExtractedYouTubeMedia, CoreError> {
    let status = v
        .pointer("/playabilityStatus/status")
        .and_then(Value::as_str)
        .unwrap_or("UNKNOWN");
    if status != "OK" {
        let message = match status {
            "LOGIN_REQUIRED" => "YouTube requires sign-in for this request",
            "ERROR" | "UNPLAYABLE" | "LIVE_STREAM_OFFLINE" => {
                "YouTube did not make this media playable to this request"
            }
            _ => "YouTube returned an unrecognized playability status",
        };
        return Err(source_changed(message));
    }
    let details = v
        .get("videoDetails")
        .ok_or_else(|| source_changed("YouTube video details were absent"))?;
    let title = details
        .get("title")
        .and_then(Value::as_str)
        .filter(|title| {
            title
                .chars()
                .any(|character| !character.is_control() && !character.is_whitespace())
        })
        .map(truncate_provider_title)
        .ok_or_else(|| source_changed("YouTube video title was absent or blank"))?;
    let duration_ms = details
        .get("lengthSeconds")
        .and_then(Value::as_str)
        .and_then(|s| s.parse::<u64>().ok())
        .and_then(|s| s.checked_mul(1000));
    let thumbnail_url = details
        .pointer("/thumbnail/thumbnails")
        .and_then(Value::as_array)
        .and_then(|a| a.last())
        .and_then(|x| x.get("url"))
        .and_then(Value::as_str)
        .map(str::to_owned);
    if let Some(url) = thumbnail_url.as_deref() {
        ensure_provider_url_bound("YouTube thumbnail URL", url)?;
        crate::validate_http_url(url)
            .map_err(|_| source_changed("YouTube thumbnail URL was invalid"))?;
    }
    let formats = v
        .pointer("/streamingData/formats")
        .and_then(Value::as_array)
        .into_iter()
        .flatten()
        .chain(
            v.pointer("/streamingData/adaptiveFormats")
                .and_then(Value::as_array)
                .into_iter()
                .flatten(),
        )
        .take(MAX_PROVIDER_STREAMS)
        .collect::<Vec<_>>();
    let original_track = original_audio_track_id(&formats);
    let mut streams = Vec::new();
    // Well-formed format entries (a real positive `itag`) seen without a direct URL.
    let mut listed_formats = 0usize;
    for format in formats {
        // A dubbed video lists the same audio itag once per language, each with an
        // `audioTrack`. The original track keeps the plain itag as its identity, so a
        // download that asks for no extra language behaves as before. Every other track
        // is kept as its own stream, identified by itag and track (ADR 0008).
        let track = match audio_track_of(format, original_track.as_deref()) {
            TrackOf::None => None,
            TrackOf::Track(track) => Some(track),
            TrackOf::Skip => continue,
        };
        if format
            .get("itag")
            .and_then(Value::as_u64)
            .is_some_and(|id| id > 0)
        {
            listed_formats += 1;
        }
        if let Some(mut stream) = parse_stream(format)? {
            if let Some(track) = track {
                if !track.is_original {
                    stream.id = format!("{}@{}", stream.id, track.id);
                }
                stream.audio_track = Some(track);
            }
            if streams
                .iter()
                .any(|existing: &ExtractedStream| existing.id == stream.id)
            {
                return Err(source_changed(
                    "YouTube watch response contained duplicate format identities",
                ));
            }
            streams.push(stream);
        }
    }
    if streams.is_empty() {
        // A playable response that lists formats (or only a server-driven streaming
        // session) without a direct URL for any of them is not a parsing failure: the
        // provider is not offering a downloadable form to this client. Report it as
        // such so the app does not suggest that analyzing again could help.
        if listed_formats > 0 || v.pointer("/streamingData/serverAbrStreamingUrl").is_some() {
            return Err(CoreError::new(
                ErrorKind::NoCompatibleFormat,
                STREAMING_ONLY_MESSAGE,
                false,
            ));
        }
        return Err(source_changed(
            "YouTube watch response exposed no direct media URLs",
        ));
    }
    let subtitles = parse_subtitles(v)?;
    Ok(ExtractedYouTubeMedia {
        title,
        duration_ms,
        thumbnail_url,
        streams,
        subtitles,
    })
}

/// Returns `url` with its `fmt` query parameter set to `vtt`, replacing any existing value
/// (YouTube sends `fmt=srv3`) or adding it when absent. `fmt` is not one of the signed
/// parameters (`sparams`), so the signature stays valid. Everything else, including the
/// order, escaping and any fragment, is left byte for byte as received.
pub(super) fn with_webvtt_format(url: &str) -> String {
    let (without_fragment, fragment) = match url.split_once('#') {
        Some((head, tail)) => (head, Some(tail)),
        None => (url, None),
    };
    let (base, query) = match without_fragment.split_once('?') {
        Some((head, tail)) => (head, Some(tail)),
        None => (without_fragment, None),
    };
    let mut replaced = false;
    let mut params: Vec<String> = query
        .map(|query| {
            query
                .split('&')
                .map(|param| {
                    let name = param.split_once('=').map_or(param, |(name, _)| name);
                    if name == "fmt" {
                        replaced = true;
                        "fmt=vtt".to_owned()
                    } else {
                        param.to_owned()
                    }
                })
                .collect()
        })
        .unwrap_or_default();
    if !replaced {
        params.push("fmt=vtt".to_owned());
    }
    let mut result = format!("{base}?{}", params.join("&"));
    if let Some(fragment) = fragment {
        result.push('#');
        result.push_str(fragment);
    }
    result
}

pub(super) fn parse_subtitles(v: &Value) -> Result<Vec<ExtractedSubtitle>, CoreError> {
    let tracks = v
        .pointer("/captions/playerCaptionsTracklistRenderer/captionTracks")
        .and_then(Value::as_array)
        .into_iter()
        .flatten()
        .take(MAX_PROVIDER_SUBTITLES);
    let mut subtitles = Vec::new();
    for track in tracks {
        let base_url = track
            .get("baseUrl")
            .and_then(Value::as_str)
            .ok_or_else(|| source_changed("YouTube caption track URL was absent"))?;
        ensure_provider_url_bound("YouTube caption track URL", base_url)?;
        // YouTube's caption URLs default to its own timed-text XML (`fmt=srv3`), but the app
        // saves and validates these files as WebVTT (the player rejects anything else).
        // Validate the rewritten URL, since adding the parameter makes it longer.
        let base_url = with_webvtt_format(base_url);
        ensure_provider_url_bound("YouTube caption track URL", &base_url)?;
        crate::validate_http_url(&base_url)
            .map_err(|_| source_changed("YouTube caption track URL was invalid"))?;
        let language = track
            .get("languageCode")
            .and_then(Value::as_str)
            .filter(|s| !s.is_empty() && s.len() <= MAX_PROVIDER_SUBTITLE_LANGUAGE_BYTES)
            .ok_or_else(|| source_changed("YouTube caption language was invalid"))?;
        let label = track
            .pointer("/name/simpleText")
            .and_then(Value::as_str)
            .map(|s| s.chars().take(MAX_PROVIDER_SUBTITLE_LABEL_CHARS).collect());
        let auto_generated = track.get("kind").and_then(Value::as_str) == Some("asr");
        let id = track
            .get("vssId")
            .and_then(Value::as_str)
            .filter(|s| !s.is_empty() && s.len() <= MAX_PROVIDER_SUBTITLE_ID_BYTES)
            .map(str::to_owned)
            .ok_or_else(|| source_changed("YouTube caption track identity was invalid"))?;
        subtitles.push(ExtractedSubtitle {
            id,
            url: base_url,
            language: language.to_owned(),
            label,
            auto_generated,
        });
    }
    Ok(subtitles)
}

enum TrackOf {
    /// The format carries no language track: the source has a single audio track.
    None,
    Track(ExtractedAudioTrack),
    /// An alternate track that cannot be identified safely; it is left out.
    Skip,
}

/// The track id of the original audio among `formats`: the track whose display name the
/// provider marks "original", else the provider's default track. YouTube's default follows
/// the request language, so for an auto-dubbed video it can be a dub.
fn original_audio_track_id(formats: &[&Value]) -> Option<String> {
    let tracks = || formats.iter().filter_map(|format| format.get("audioTrack"));
    let id = |track: &Value| track.get("id").and_then(Value::as_str).map(str::to_owned);
    tracks()
        .find(|track| {
            track
                .get("displayName")
                .and_then(Value::as_str)
                .is_some_and(|name| name.to_ascii_lowercase().contains("original"))
        })
        .and_then(id)
        .or_else(|| {
            tracks()
                .find(|track| track.get("audioIsDefault").and_then(Value::as_bool) == Some(true))
                .and_then(id)
        })
}

fn audio_track_of(format: &Value, original_track: Option<&str>) -> TrackOf {
    let Some(track) = format.get("audioTrack") else {
        return TrackOf::None;
    };
    let id = track.get("id").and_then(Value::as_str);
    let is_original = match (id, original_track) {
        (Some(id), Some(original)) => id == original,
        // No original could be named: keep the earlier rule, the provider's default.
        _ => track.get("audioIsDefault").and_then(Value::as_bool) != Some(false),
    };
    let valid_id = id.filter(|id| {
        id.starts_with(|c: char| c.is_ascii_alphanumeric())
            && id.len() <= MAX_PROVIDER_AUDIO_TRACK_ID_BYTES
            && id
                .chars()
                .all(|c| c.is_ascii_alphanumeric() || matches!(c, '.' | '-' | '_'))
    });
    let Some(id) = valid_id else {
        // The original is still the item's audio even when its track id is unusable.
        return if is_original {
            TrackOf::None
        } else {
            TrackOf::Skip
        };
    };
    // YouTube track ids are "<language>.<number>", e.g. "en.4" or "pt-BR.3".
    let language = id.rsplit_once('.').map_or(id, |(language, _)| language);
    let display_name = track
        .get("displayName")
        .and_then(Value::as_str)
        .map(|name| {
            let name = name.trim();
            let lower = name.to_ascii_lowercase();
            let name = if lower.ends_with(" original") {
                name[..name.len() - " original".len()].trim_end()
            } else {
                name
            };
            name.chars()
                .filter(|c| !c.is_control())
                .take(MAX_PROVIDER_AUDIO_TRACK_NAME_CHARS)
                .collect::<String>()
        })
        .filter(|name| !name.is_empty())
        .unwrap_or_else(|| language.to_owned());
    TrackOf::Track(ExtractedAudioTrack {
        id: id.to_owned(),
        language: language.to_owned(),
        display_name,
        is_original,
    })
}

pub(super) fn parse_stream(v: &Value) -> Result<Option<ExtractedStream>, CoreError> {
    let Some(url) = v.get("url").and_then(Value::as_str) else {
        return Ok(None);
    };
    ensure_provider_url_bound("YouTube media URL", url)?;
    let mime = v.get("mimeType").and_then(Value::as_str).unwrap_or("");
    let (mime_base, codecs) = mime.split_once(';').unwrap_or((mime, ""));
    // The provider labels AAC-only M4A streams as audio/mp4. Keep their MIME
    // intact but use the playable file container and local .m4a extension.
    // Without this mapping the normalizer incorrectly rejects a valid
    // split-video audio asset as incompatible.
    let container = if mime_base == "audio/mp4" {
        "m4a".to_owned()
    } else {
        mime_base.split('/').nth(1).unwrap_or("bin").to_owned()
    };
    let codec_list = codecs
        .split('"')
        .nth(1)
        .unwrap_or("")
        .split(',')
        .map(str::trim)
        .filter(|codec| !codec.is_empty())
        .collect::<Vec<_>>();
    let has_video = mime_base.starts_with("video/");
    let id = v
        .get("itag")
        .and_then(Value::as_u64)
        .filter(|id| *id > 0)
        .ok_or_else(|| source_changed("YouTube stream identity was absent or invalid"))?;
    Ok(Some(ExtractedStream {
        id: id.to_string(),
        url: url.to_owned(),
        container,
        mime_type: Some(mime_base.to_owned()),
        bitrate_bps: v.get("bitrate").and_then(Value::as_u64),
        content_length: v
            .get("contentLength")
            .and_then(Value::as_str)
            .and_then(|s| s.parse().ok()),
        width: v
            .get("width")
            .and_then(Value::as_u64)
            .and_then(|n| u32::try_from(n).ok()),
        height: v
            .get("height")
            .and_then(Value::as_u64)
            .and_then(|n| u32::try_from(n).ok()),
        fps: v
            .get("fps")
            .and_then(Value::as_u64)
            .and_then(|n| u32::try_from(n).ok()),
        video_codec: if has_video {
            codec_list.first().map(|s| normalize_codec(s))
        } else {
            None
        },
        audio_codec: if has_video {
            codec_list.get(1).map(|s| normalize_codec(s))
        } else {
            codec_list.first().map(|s| normalize_codec(s))
        },
        audio_channels: v
            .get("audioChannels")
            .and_then(Value::as_u64)
            .and_then(|n| u8::try_from(n).ok()),
        audio_track: None,
        drc: v.get("isDrc").and_then(Value::as_bool) == Some(true),
    }))
}

pub(super) fn normalize_codec(c: &str) -> String {
    if c.starts_with("avc1") {
        "h264"
    } else if c.starts_with("mp4a") {
        "aac"
    } else if c.starts_with("vp09") {
        "vp9"
    } else if c.starts_with("opus") {
        "opus"
    } else {
        c
    }
    .to_owned()
}
