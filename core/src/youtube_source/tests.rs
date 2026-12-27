use super::*;

#[test]
fn production_adapter_recognizes_only_supported_urls() {
    let source = YouTubeSource::default();
    assert!(source.can_handle("https://youtu.be/dQw4w9WgXcQ"));
    assert!(!source.can_handle("https://example.com/watch?v=dQw4w9WgXcQ"));
}

#[test]
fn fresh_stream_becomes_executable_provider_neutral_asset() {
    let stream = ExtractedStream {
        id: "22".into(),
        url: "https://media.example/video.mp4?expire=123".into(),
        container: "mp4".into(),
        mime_type: Some("video/mp4".into()),
        bitrate_bps: Some(1_000_000),
        content_length: Some(42),
        width: Some(1280),
        height: Some(720),
        fps: Some(30),
        video_codec: Some("h264".into()),
        audio_codec: Some("aac".into()),
        audio_channels: Some(2),
        audio_track: None,
        drc: false,
    };
    let planned = asset(&stream, "video", MediaKind::Video, "dQw4w9WgXcQ").unwrap();
    assert_eq!(planned.url, stream.url);
    assert_eq!(planned.relative_path, "items/dQw4w9WgXcQ/video.mp4");
    assert_eq!(planned.expected_bytes, Some(42));
    assert_eq!(planned.mime_type.as_deref(), Some("video/mp4"));
}

#[test]
fn parses_manual_and_auto_generated_caption_tracks() {
    let player = serde_json::json!({
        "captions": {"playerCaptionsTracklistRenderer": {"captionTracks": [
            {"baseUrl": "https://www.youtube.com/api/timedtext?v=x&lang=en", "languageCode": "en", "name": {"simpleText": "English"}, "vssId": ".en"},
            {"baseUrl": "https://www.youtube.com/api/timedtext?v=x&lang=es&kind=asr", "languageCode": "es", "name": {"simpleText": "Spanish (auto-generated)"}, "vssId": "a.es", "kind": "asr"}
        ]}}
    });
    let tracks = parse_subtitles(&player).unwrap();
    assert_eq!(tracks.len(), 2);
    assert_eq!(tracks[0].language, "en");
    assert_eq!(
        tracks[0].url,
        "https://www.youtube.com/api/timedtext?v=x&lang=en&fmt=vtt"
    );
    assert!(!tracks[0].auto_generated);
    assert_eq!(tracks[1].language, "es");
    assert!(tracks[1].auto_generated);
}

/// The Android app tells "YouTube will not serve this video" apart from a real source change
/// by these exact messages (`PROVIDER_*_CORE_MESSAGE` in `SourceAnalysisUseCase.kt`). They must
/// stay unchanged by the FFI's redaction, so a rewording here has to be mirrored there.
#[test]
fn playability_refusals_use_the_fixed_messages_the_app_matches_on() {
    let refusal = |status: &str| {
        parse_player(&serde_json::json!({"playabilityStatus": {"status": status, "reason": "private detail"}}))
            .unwrap_err()
    };
    for (status, message) in [
        (
            "ERROR",
            "YouTube did not make this media playable to this request",
        ),
        (
            "UNPLAYABLE",
            "YouTube did not make this media playable to this request",
        ),
        (
            "LOGIN_REQUIRED",
            "YouTube requires sign-in for this request",
        ),
    ] {
        let error = refusal(status);
        assert_eq!(error.kind, ErrorKind::SourceChanged, "{status}");
        assert_eq!(error.message, message, "{status}");
        assert_eq!(
            crate::security::redact_sensitive(&error.message),
            message,
            "{status}"
        );
    }
}

#[test]
fn caption_urls_request_webvtt_replacing_the_default_timed_text_format() {
    // Shape of a real Innertube ANDROID caption URL: signed, and ending in fmt=srv3.
    let signed = "https://www.youtube.com/api/timedtext?v=x&ei=e&caps=asr&expire=1&sparams=ip,ipbits,expire,v,ei,caps&signature=S1G.N&key=yt8&lang=en&fmt=srv3";
    assert_eq!(
        with_webvtt_format(signed),
        "https://www.youtube.com/api/timedtext?v=x&ei=e&caps=asr&expire=1&sparams=ip,ipbits,expire,v,ei,caps&signature=S1G.N&key=yt8&lang=en&fmt=vtt"
    );
    let player = serde_json::json!({
        "captions": {"playerCaptionsTracklistRenderer": {"captionTracks": [
            {"baseUrl": signed, "languageCode": "en", "vssId": ".en"},
            {"baseUrl": signed.replace("lang=en", "lang=en&kind=asr"), "languageCode": "en", "vssId": "a.en", "kind": "asr"}
        ]}}
    });
    let tracks = parse_subtitles(&player).unwrap();
    assert!(tracks.iter().all(|track| track.url.ends_with("&fmt=vtt")));
    assert!(tracks.iter().all(|track| !track.url.contains("srv3")));
    assert!(tracks[0].url.contains("&signature=S1G.N&"));
}

#[test]
fn webvtt_format_is_added_when_absent_and_other_parameters_are_untouched() {
    assert_eq!(
        with_webvtt_format("https://example.com/t?a=1&b=2"),
        "https://example.com/t?a=1&b=2&fmt=vtt"
    );
    assert_eq!(
        with_webvtt_format("https://example.com/t"),
        "https://example.com/t?fmt=vtt"
    );
    // Only a parameter named exactly `fmt` is replaced, not one that merely contains it.
    assert_eq!(
        with_webvtt_format("https://example.com/t?xfmt=srv3&fmtx=1&fmt=json3&k=v%20w"),
        "https://example.com/t?xfmt=srv3&fmtx=1&fmt=vtt&k=v%20w"
    );
    // A bare `fmt` with no value, repeated `fmt`, and a fragment.
    assert_eq!(
        with_webvtt_format("https://example.com/t?fmt"),
        "https://example.com/t?fmt=vtt"
    );
    assert_eq!(
        with_webvtt_format("https://example.com/t?fmt=srv1&fmt=srv3#frag"),
        "https://example.com/t?fmt=vtt&fmt=vtt#frag"
    );
}

#[test]
fn a_caption_url_is_bounded_after_the_webvtt_format_is_added() {
    // `validate_http_url` accepts at most 4096 bytes; "&fmt=vtt" adds 8 bytes to a URL that
    // already has a query and no fmt parameter.
    const MAX_VALIDATED_URL_BYTES: usize = 4_096;
    let url_of_len = |len: usize| {
        let base = "https://www.youtube.com/api/timedtext?x=";
        format!("{base}{}", "y".repeat(len - base.len()))
    };
    let parse = |url: String| {
        parse_subtitles(&serde_json::json!({
            "captions": {"playerCaptionsTracklistRenderer": {"captionTracks": [
                {"baseUrl": url, "languageCode": "en", "vssId": ".en"}
            ]}}
        }))
    };
    let fits = parse(url_of_len(MAX_VALIDATED_URL_BYTES - 8)).unwrap();
    assert_eq!(fits[0].url.len(), MAX_VALIDATED_URL_BYTES);
    // Within the bound as received, but over it once the format parameter is added.
    assert!(parse(url_of_len(MAX_VALIDATED_URL_BYTES - 7)).is_err());
}

#[test]
fn bounds_stream_caption_thumbnail_and_metadata_fields() {
    let long_title = "T".repeat(crate::MAX_PROVIDER_TITLE_CHARS + 16);
    let stream_formats = (0..crate::MAX_PROVIDER_STREAMS + 8)
        .map(|index| {
            serde_json::json!({
                "itag": index + 1,
                "url": format!("https://media.example/video-{index}.mp4"),
                "mimeType": "video/mp4; codecs=\"avc1.42E01E, mp4a.40.2\"",
                "width": 1280,
                "height": 720,
                "fps": 30,
                "bitrate": 1_000_000,
                "contentLength": "42"
            })
        })
        .collect::<Vec<_>>();
    let caption_tracks = (0..crate::MAX_PROVIDER_SUBTITLES + 8)
            .map(|index| {
                serde_json::json!({
                    "baseUrl": format!("https://www.youtube.com/api/timedtext?v=x&lang=en&track={index}"),
                    "languageCode": "en",
                    "name": {"simpleText": "English"},
                    "vssId": format!(".en-{index}")
                })
            })
            .collect::<Vec<_>>();
    let player = serde_json::json!({
        "playabilityStatus": {"status": "OK"},
        "videoDetails": {
            "title": long_title,
            "lengthSeconds": "60",
            "thumbnail": {"thumbnails": [{"url": "https://i.ytimg.com/vi/example/default.jpg"}]}
        },
        "streamingData": {"formats": stream_formats},
        "captions": {"playerCaptionsTracklistRenderer": {"captionTracks": caption_tracks}}
    });
    let parsed = parse_player(&player).unwrap();
    assert_eq!(
        parsed.title.chars().count(),
        crate::MAX_PROVIDER_TITLE_CHARS
    );
    assert_eq!(parsed.streams.len(), crate::MAX_PROVIDER_STREAMS);
    assert_eq!(parsed.subtitles.len(), crate::MAX_PROVIDER_SUBTITLES);
    assert_eq!(
        parsed.thumbnail_url.as_deref(),
        Some("https://i.ytimg.com/vi/example/default.jpg")
    );
}

#[test]
fn rejects_oversized_provider_urls() {
    let oversized = format!(
        "https://media.example/{}",
        "x".repeat(crate::MAX_PROVIDER_URL_BYTES)
    );
    let stream = serde_json::json!({
        "url": oversized,
        "mimeType": "video/mp4; codecs=\"avc1.42E01E, mp4a.40.2\""
    });
    assert_eq!(
        parse_stream(&stream).unwrap_err().kind,
        ErrorKind::SourceChanged
    );

    let caption = serde_json::json!({
        "captions": {"playerCaptionsTracklistRenderer": {"captionTracks": [{
            "baseUrl": format!("https://www.youtube.com/api/timedtext?{}", "x".repeat(crate::MAX_PROVIDER_URL_BYTES)),
            "languageCode": "en"
        }]}}
    });
    assert_eq!(
        parse_subtitles(&caption).unwrap_err().kind,
        ErrorKind::SourceChanged
    );
}

#[test]
fn rejects_invalid_or_unbounded_caption_metadata() {
    let long_language = "x".repeat(crate::MAX_PROVIDER_SUBTITLE_LANGUAGE_BYTES + 1);
    let player = serde_json::json!({
        "captions": {"playerCaptionsTracklistRenderer": {"captionTracks": [
            {"baseUrl": "https://www.youtube.com/api/timedtext?v=x&lang=en", "languageCode": long_language}
        ]}}
    });
    assert_eq!(
        parse_subtitles(&player).unwrap_err().kind,
        ErrorKind::SourceChanged
    );
}

fn fixture(name: &str) -> Value {
    let text = match name {
        "combined" => include_str!("../../tests/fixtures/youtube/combined_av.json"),
        "split" => include_str!("../../tests/fixtures/youtube/split_av.json"),
        "unavailable" => include_str!("../../tests/fixtures/youtube/provider_unavailable.json"),
        _ => panic!("unknown fixture"),
    };
    serde_json::from_str(text).expect("sanitized YouTube fixture must be valid JSON")
}

#[test]
fn sanitized_combined_av_fixture_extracts_metadata_and_format() {
    let parsed = parse_player(&fixture("combined")).unwrap();
    assert_eq!(parsed.title, "Sanitized Combined Fixture");
    assert_eq!(parsed.duration_ms, Some(123_000));
    assert_eq!(parsed.streams.len(), 1);
    assert_eq!(parsed.streams[0].id, "22");
    assert_eq!(parsed.streams[0].video_codec.as_deref(), Some("h264"));
    assert_eq!(parsed.streams[0].audio_codec.as_deref(), Some("aac"));
    assert_eq!(parsed.subtitles.len(), 1);
    assert_eq!(parsed.subtitles[0].language, "en");
}

#[test]
fn sanitized_split_av_fixture_extracts_separate_video_and_audio() {
    let parsed = parse_player(&fixture("split")).unwrap();
    assert_eq!(parsed.title, "Sanitized Split Fixture");
    assert_eq!(parsed.streams.len(), 2);
    let has_video_only = parsed.streams.iter().any(|s| {
        s.id == "137" && s.video_codec.as_deref() == Some("h264") && s.audio_codec.is_none()
    });
    let has_audio_only = parsed.streams.iter().any(|s| {
        s.id == "140" && s.video_codec.is_none() && s.audio_codec.as_deref() == Some("aac")
    });
    assert!(has_video_only);
    assert!(has_audio_only);
}

#[test]
fn split_audio_and_subtitle_track_ids_map_to_fresh_provider_neutral_assets() {
    let mut response = fixture("split");
    // Add a second video format sharing the same quality label. The highest
    // ranked compatible provider ID must be selected, not an arbitrary "1080p".
    response["streamingData"]["adaptiveFormats"]
        .as_array_mut()
        .unwrap()
        .push(serde_json::json!({
            "itag": 136,
            "url": "https://media.example/other-video.mp4",
            "mimeType": "video/mp4; codecs=\"avc1.640028\"",
            "width": 1920,
            "height": 1080,
            "bitrate": 1_000_000
        }));
    // A separate high-rate audio option must not override an explicit audio ID.
    response["streamingData"]["adaptiveFormats"]
        .as_array_mut()
        .unwrap()
        .push(serde_json::json!({
            "itag": 141,
            "url": "https://media.example/high-rate.m4a?sig=PRIVATE_SIGNED_URL",
            "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
            "bitrate": 192_000,
            "audioChannels": 2,
            "contentLength": "75000"
        }));
    response["captions"] = fixture("combined")["captions"].clone();
    let extracted = parse_player(&response).expect("sanitized split fixture");
    let url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ";
    let media = normalize_extracted_media(url, &extracted).expect("normalize split media");
    assert_eq!(
        media
            .formats
            .iter()
            .find(|format| format.format_id == "140")
            .expect("AAC audio option")
            .container,
        "m4a"
    );
    assert!(
        media
            .formats
            .iter()
            .find(|format| format.format_id == "140")
            .unwrap()
            .compatible_direct_play
    );
    let choices = curate_quality_choices(&media);
    assert_eq!(choices.len(), 1, "duplicate 1080p labels must collapse");
    assert_eq!(choices[0].choice_id, "format:137");
    let explicit = plan_download_assets_from_fresh_media(
        &media,
        "137",
        choices[0].clone(),
        url,
        &extracted,
        PlanSelection {
            subtitle_track_id: Some(".en"),
            audio_format_id: Some("140"),
            extra_audio_track_ids: &[],
        },
    )
    .expect("selected split A/V and caption tracks");
    assert_eq!(explicit.source.media_id, "dQw4w9WgXcQ");
    assert_eq!(explicit.quality.choice_id, "format:137");
    assert_eq!(explicit.assets.len(), 3);
    assert_eq!(explicit.assets[0].asset_id, "video");
    assert_eq!(
        explicit.assets[0].relative_path,
        "items/dQw4w9WgXcQ/video.mp4"
    );
    assert_eq!(explicit.assets[0].url, "https://media.example/video.mp4");
    assert_eq!(explicit.assets[1].asset_id, "audio");
    assert_eq!(
        explicit.assets[1].relative_path,
        "items/dQw4w9WgXcQ/audio.m4a"
    );
    assert_eq!(explicit.assets[1].url, "https://media.example/audio.m4a");
    assert_eq!(explicit.assets[1].mime_type.as_deref(), Some("audio/mp4"));
    assert_eq!(explicit.assets[2].asset_id, "subtitle:en:.en");
    assert_eq!(
        explicit.assets[2].relative_path,
        "items/dQw4w9WgXcQ/subtitles/en.vtt"
    );
    let automatic = plan_download_assets_from_fresh_media(
        &media,
        "137",
        choices[0].clone(),
        url,
        &extracted,
        PlanSelection {
            subtitle_track_id: None,
            audio_format_id: None,
            extra_audio_track_ids: &[],
        },
    )
    .expect("best compatible automatic audio option");
    assert_eq!(automatic.assets.len(), 2);
    assert_eq!(
        automatic.assets[1].url,
        "https://media.example/high-rate.m4a?sig=PRIVATE_SIGNED_URL"
    );
    for (subtitle, audio) in [(Some("missing"), Some("140")), (None, Some("missing"))] {
        let error = plan_download_assets_from_fresh_media(
            &media,
            "137",
            choices[0].clone(),
            url,
            &extracted,
            PlanSelection {
                subtitle_track_id: subtitle,
                audio_format_id: audio,
                extra_audio_track_ids: &[],
            },
        )
        .expect_err("unrecognized selected track ID must never fall back");
        assert_eq!(error.kind, ErrorKind::NoCompatibleFormat);
        assert!(!error.message.contains("PRIVATE_SIGNED_URL"));
    }
}

#[test]
fn combined_video_rejects_inapplicable_separate_audio_selection() {
    let extracted = parse_player(&fixture("combined")).unwrap();
    let url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ";
    let media = normalize_extracted_media(url, &extracted).unwrap();
    let choice = curate_quality_choices(&media).remove(0);
    let err = plan_download_assets_from_fresh_media(
        &media,
        "22",
        choice,
        url,
        &extracted,
        PlanSelection {
            subtitle_track_id: None,
            audio_format_id: Some("140"),
            extra_audio_track_ids: &[],
        },
    )
    .expect_err("combined A/V must not fabricate a separate audio choice");
    assert_eq!(err.kind, ErrorKind::NoCompatibleFormat);
}

#[test]
fn sanitized_unavailable_fixture_fails_closed() {
    let err = parse_player(&fixture("unavailable")).unwrap_err();
    assert_eq!(err.kind, ErrorKind::SourceChanged);
    assert_eq!(
        crate::youtube_diagnostics::youtube_diagnostic(&err).code,
        "youtube.playback_rejected"
    );
}

#[test]
fn login_required_is_not_reported_as_video_unavailable() {
    let player = serde_json::json!({
        "playabilityStatus": {"status": "LOGIN_REQUIRED", "reason": "untrusted provider text"}
    });
    let err = parse_player(&player).unwrap_err();
    assert_eq!(err.kind, ErrorKind::SourceChanged);
    assert_eq!(err.message, "YouTube requires sign-in for this request");
    let diagnostic = crate::youtube_diagnostics::youtube_diagnostic(&err);
    assert_eq!(diagnostic.code, "youtube.login_required");
    assert!(!diagnostic.user_message.contains("untrusted provider text"));
}

#[test]
fn sabr_only_response_does_not_fabricate_downloadable_formats() {
    let player = serde_json::json!({
        "playabilityStatus": {"status": "OK"},
        "videoDetails": {"title": "Fixture", "lengthSeconds": "60"},
        "streamingData": {
            "adaptiveFormats": [{"itag": 137, "mimeType": "video/mp4", "width": 1280, "height": 720}],
            "serverAbrStreamingUrl": "https://media.example/sabr?sig=SECRET_TOKEN"
        }
    });
    let err = parse_player(&player).unwrap_err();
    assert_eq!(err.kind, ErrorKind::NoCompatibleFormat);
    assert_eq!(err.message, STREAMING_ONLY_MESSAGE);
    assert!(!err.retryable);
    assert!(!err.message.contains("SECRET_TOKEN"));
    let diagnostic = crate::youtube_diagnostics::youtube_diagnostic(&err);
    assert_eq!(diagnostic.code, "youtube.streaming_only");
    assert!(!diagnostic.retryable);
    assert!(!diagnostic.user_message.contains("SECRET_TOKEN"));
}

#[test]
fn listed_formats_without_any_direct_url_are_streaming_only_even_without_sabr_url() {
    let player = serde_json::json!({
        "playabilityStatus": {"status": "OK"},
        "videoDetails": {"title": "Fixture", "lengthSeconds": "60"},
        "streamingData": {
            "formats": [{"itag": 18, "mimeType": "video/mp4"}],
            "adaptiveFormats": [{"itag": 140, "mimeType": "audio/mp4"}]
        }
    });
    let err = parse_player(&player).unwrap_err();
    assert_eq!(err.kind, ErrorKind::NoCompatibleFormat);
    assert_eq!(err.message, STREAMING_ONLY_MESSAGE);
}

#[test]
fn playable_response_without_streaming_data_is_still_a_source_change() {
    let player = serde_json::json!({
        "playabilityStatus": {"status": "OK"},
        "videoDetails": {"title": "Fixture", "lengthSeconds": "60"}
    });
    let err = parse_player(&player).unwrap_err();
    assert_eq!(err.kind, ErrorKind::SourceChanged);
    assert_eq!(
        err.message,
        "YouTube watch response exposed no direct media URLs"
    );
}

#[test]
fn malformed_watch_fixture_is_rejected() {
    let html = include_str!("../../tests/fixtures/youtube/malformed_watch.html");
    let err = extract_player_json(html).unwrap_err();
    assert_eq!(err.kind, ErrorKind::SourceChanged);
}

#[test]
fn unknown_length_watch_response_is_bounded_during_streaming() {
    // An infinite reader models chunked input with no Content-Length. This
    // must terminate at MAX_PROVIDER_RESPONSE_BYTES + 1, not buffer endlessly.
    let err = read_bounded_watch_body(std::io::repeat(b'x')).unwrap_err();
    assert_eq!(err.kind, ErrorKind::SourceChanged);
    assert_eq!(
        read_bounded_watch_body(std::io::repeat(b'x').take(MAX_PROVIDER_RESPONSE_BYTES as u64))
            .unwrap()
            .len(),
        MAX_PROVIDER_RESPONSE_BYTES
    );
}

#[test]
fn oversized_watch_response_is_rejected_before_parsing() {
    let oversized = crate::MAX_PROVIDER_RESPONSE_BYTES + 1;
    let err =
        ensure_provider_response_size("YouTube watch", Some(oversized as u64), 0).unwrap_err();
    assert_eq!(err.kind, ErrorKind::SourceChanged);
}

#[test]
#[ignore = "manual live YouTube qualification; requires OYP_LIVE_YOUTUBE_VIDEO_ID"]
fn live_youtube_resolves_real_metadata_and_formats() {
    let video_id = std::env::var("OYP_LIVE_YOUTUBE_VIDEO_ID")
        .expect("set OYP_LIVE_YOUTUBE_VIDEO_ID to an authorized 11-character video ID");
    assert!(
        video_id.len() == 11
            && video_id
                .bytes()
                .all(|byte| byte.is_ascii_alphanumeric() || byte == b'_' || byte == b'-'),
        "live smoke accepts only a bare 11-character YouTube video ID"
    );
    let url = format!("https://www.youtube.com/watch?v={video_id}");
    let source = YouTubeSource::default();
    let media = match futures::executor::block_on(source.resolve(&url)) {
        Ok(media) => media,
        Err(error) => {
            // Sanitized codes only: never provider text, URLs, or tokens.
            let innertube = source
                .fetch_innertube_android(&video_id)
                .err()
                .map_or("ok", |e| {
                    crate::youtube_diagnostics::youtube_diagnostic(&e).code
                });
            panic!(
                "live YouTube metadata resolution failed: {} (innertube android: {innertube})",
                crate::youtube_diagnostics::youtube_diagnostic(&error).code
            );
        }
    };
    assert_eq!(media.source.provider, "youtube");
    assert_eq!(media.source.media_id, video_id);
    assert!(!media.title.trim().is_empty());
    assert!(!media.formats.is_empty());
    let choices = futures::executor::block_on(source.choices(&media))
        .expect("live YouTube format curation failed");
    assert!(!choices.is_empty());
    let plan = futures::executor::block_on(source.download_plan(&media, &choices[0].choice_id))
        .expect("live YouTube download plan failed");
    assert_eq!(plan.source.media_id, video_id);
    assert!(
        plan.assets
            .iter()
            .any(|asset| asset.kind == MediaKind::Video && !asset.url.is_empty()),
        "live plan must contain an executable video asset"
    );
}

#[test]
fn innertube_android_request_names_only_the_video_and_public_client() {
    let body: Value =
        serde_json::from_str(&innertube_android_request("QLnP7oK--5Y")).expect("valid JSON");
    assert_eq!(body["videoId"], "QLnP7oK--5Y");
    assert_eq!(body["context"]["client"]["clientName"], "ANDROID");
    let keys: Vec<_> = body.as_object().expect("object").keys().cloned().collect();
    assert!(
        keys.iter().all(|key| matches!(
            key.as_str(),
            "context" | "videoId" | "contentCheckOk" | "racyCheckOk"
        )),
        "request must not carry cookies, tokens, or credentials: {keys:?}"
    );
}

#[test]
fn innertube_visionos_request_names_only_the_video_the_public_client_and_visitor_id() {
    let body: Value =
        serde_json::from_str(&innertube_visionos_request("QLnP7oK--5Y", "Cgt4VISITOR%3D"))
            .expect("valid JSON");
    assert_eq!(body["videoId"], "QLnP7oK--5Y");
    assert_eq!(body["context"]["client"]["clientName"], "VISIONOS");
    assert_eq!(body["context"]["client"]["visitorData"], "Cgt4VISITOR%3D");
    let keys: Vec<_> = body.as_object().expect("object").keys().cloned().collect();
    assert!(
        keys.iter().all(|key| matches!(
            key.as_str(),
            "context" | "videoId" | "playbackContext" | "contentCheckOk" | "racyCheckOk"
        )),
        "request must not carry cookies, tokens, or credentials: {keys:?}"
    );
}

#[test]
fn visitor_data_is_read_from_the_page_config_or_response_context_and_bounded() {
    assert_eq!(
        extract_visitor_data(r#"ytcfg.set({"VISITOR_DATA":"CgtAbC-_d%3D%3D","X":1})"#).as_deref(),
        Some("CgtAbC-_d%3D%3D")
    );
    assert_eq!(
        extract_visitor_data(r#"{"responseContext":{"visitorData":"Zm9v"}}"#).as_deref(),
        Some("Zm9v")
    );
    // The page config wins over the response context.
    assert_eq!(
        extract_visitor_data(r#"{"visitorData":"B"} {"VISITOR_DATA":"A"}"#).as_deref(),
        Some("A")
    );
    assert_eq!(extract_visitor_data("no token here"), None);
    assert_eq!(extract_visitor_data(r#"{"VISITOR_DATA":""}"#), None);
    // A token is cut at the first character that cannot be part of it.
    assert_eq!(
        extract_visitor_data(r#"{"VISITOR_DATA":"abc def"}"#).as_deref(),
        Some("abc")
    );
    let oversized = format!(
        r#"{{"VISITOR_DATA":"{}"}}"#,
        "a".repeat(MAX_VISITOR_DATA_BYTES + 1)
    );
    assert_eq!(extract_visitor_data(&oversized), None);
}

fn dubbed_player(tracks: &[(&str, &str, &str, bool)]) -> Value {
    let mut formats = vec![serde_json::json!({
        "itag": 137, "url": "https://media.example/v137",
        "mimeType": "video/mp4; codecs=\"avc1.640028\"",
        "contentLength": "100000000", "bitrate": 3400000, "width": 1920, "height": 1080
    })];
    for (url, track, name, default) in tracks {
        formats.push(serde_json::json!({
            "itag": 140,
            "url": url,
            "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
            "contentLength": "4000000",
            "bitrate": 130000,
            "audioTrack": {"id": track, "displayName": name, "audioIsDefault": default}
        }));
    }
    serde_json::json!({
        "playabilityStatus": {"status": "OK"},
        "videoDetails": {"title": "Dubbed", "lengthSeconds": "300"},
        "streamingData": {"adaptiveFormats": formats}
    })
}

#[test]
fn dubbed_audio_tracks_are_kept_with_language_name_and_original_flag() {
    let player = dubbed_player(&[
        ("https://media.example/a-fr", "fr.4", "French", false),
        (
            "https://media.example/a-en",
            "en.4",
            "English (United States) original",
            true,
        ),
        (
            "https://media.example/a-pt",
            "pt-BR.3",
            "Portuguese (Brazil)",
            false,
        ),
    ]);
    let media = parse_player(&player).expect("duplicates across dubbed tracks are not an error");
    let audio: Vec<_> = media
        .streams
        .iter()
        .filter(|stream| stream.audio_track.is_some())
        .map(|stream| {
            let track = stream.audio_track.as_ref().unwrap();
            (
                stream.id.as_str(),
                stream.url.as_str(),
                track.language.as_str(),
                track.display_name.as_str(),
                track.is_original,
            )
        })
        .collect();
    assert_eq!(
        audio,
        vec![
            (
                "140@fr.4",
                "https://media.example/a-fr",
                "fr",
                "French",
                false
            ),
            // The original keeps the plain itag, so a default download is unchanged.
            (
                "140",
                "https://media.example/a-en",
                "en",
                "English (United States)",
                true
            ),
            (
                "140@pt-BR.3",
                "https://media.example/a-pt",
                "pt-BR",
                "Portuguese (Brazil)",
                false
            ),
        ]
    );
}

#[test]
fn the_track_named_original_wins_over_the_request_language_default() {
    // An auto-dubbed video answers an English request with the English dub as its default.
    let player = dubbed_player(&[
        ("https://media.example/a-en", "en.10", "English", true),
        (
            "https://media.example/a-ko",
            "ko.4",
            "Korean original",
            false,
        ),
    ]);
    let media = parse_player(&player).unwrap();
    let original: Vec<_> = media.streams.iter().filter(|s| s.id == "140").collect();
    assert_eq!(original.len(), 1);
    assert_eq!(original[0].url, "https://media.example/a-ko");
    assert!(original[0].audio_track.as_ref().unwrap().is_original);
    let dub = media.streams.iter().find(|s| s.id == "140@en.10").unwrap();
    assert!(!dub.audio_track.as_ref().unwrap().is_original);
}

#[test]
fn two_tracks_sharing_a_language_stay_distinct() {
    let player = dubbed_player(&[
        (
            "https://media.example/a-en",
            "en.4",
            "English original",
            true,
        ),
        (
            "https://media.example/a-ad",
            "en.5",
            "English descriptive",
            false,
        ),
    ]);
    let extracted = parse_player(&player).unwrap();
    let url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ";
    let media = normalize_extracted_media(url, &extracted).unwrap();
    let tracks = crate::available_audio_tracks(&media);
    assert_eq!(tracks.len(), 2);
    assert_eq!(
        (
            tracks[0].track_id.as_str(),
            tracks[0].language.as_str(),
            tracks[0].is_original
        ),
        ("en.4", "en", true)
    );
    assert_eq!(
        (
            tracks[1].track_id.as_str(),
            tracks[1].language.as_str(),
            tracks[1].is_original
        ),
        ("en.5", "en", false)
    );
    assert_eq!(tracks[1].display_name, "English descriptive");
    assert_eq!(tracks[1].estimated_bytes, Some(4_000_000));
}

#[test]
fn an_alternate_track_with_an_unsafe_id_is_left_out_and_the_original_survives() {
    let player = dubbed_player(&[
        (
            "https://media.example/a-en",
            "en.4",
            "English original",
            true,
        ),
        ("https://media.example/a-bad", "../x", "Bad", false),
        ("https://media.example/a-dot", ".hidden", "Dot", false),
        (
            "https://media.example/a-long",
            &"a".repeat(33),
            "Long",
            false,
        ),
    ]);
    let media = parse_player(&player).unwrap();
    let audio: Vec<_> = media
        .streams
        .iter()
        .filter(|stream| stream.audio_codec.is_some())
        .map(|stream| stream.id.as_str())
        .collect();
    assert_eq!(audio, vec!["140"]);
}

fn dubbed_plan_fixture() -> (
    MediaInfo,
    ExtractedYouTubeMedia,
    QualityChoice,
    &'static str,
) {
    let mut player = dubbed_player(&[
        (
            "https://media.example/a-en?sig=PRIVATE",
            "en.4",
            "English original",
            true,
        ),
        (
            "https://media.example/a-fr?sig=PRIVATE",
            "fr.4",
            "French",
            false,
        ),
        (
            "https://media.example/a-es?sig=PRIVATE",
            "es.4",
            "Spanish",
            false,
        ),
    ]);
    // A dub offered at a higher bitrate than the original must not become the item's audio.
    player["streamingData"]["adaptiveFormats"]
        .as_array_mut()
        .unwrap()
        .push(serde_json::json!({
            "itag": 141, "url": "https://media.example/a-fr-high?sig=PRIVATE",
            "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
            "contentLength": "9000000", "bitrate": 256000,
            "audioTrack": {"id": "fr.4", "displayName": "French", "audioIsDefault": false}
        }));
    let extracted = parse_player(&player).unwrap();
    let url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ";
    let media = normalize_extracted_media(url, &extracted).unwrap();
    let choice = curate_quality_choices(&media).remove(0);
    (media, extracted, choice, url)
}

#[test]
fn a_plan_holds_the_original_plus_the_chosen_languages() {
    let (media, extracted, choice, url) = dubbed_plan_fixture();
    let default = plan_download_assets_from_fresh_media(
        &media,
        "137",
        choice.clone(),
        url,
        &extracted,
        PlanSelection {
            subtitle_track_id: None,
            audio_format_id: None,
            extra_audio_track_ids: &[],
        },
    )
    .unwrap();
    assert_eq!(default.assets.len(), 2);
    assert_eq!(default.assets[1].asset_id, "audio");
    assert_eq!(
        default.assets[1].url,
        "https://media.example/a-en?sig=PRIVATE"
    );

    // Naming the original, or a language twice, adds nothing.
    let extras = [
        "fr.4".to_owned(),
        "en.4".to_owned(),
        "es.4".to_owned(),
        "fr.4".to_owned(),
    ];
    let plan = plan_download_assets_from_fresh_media(
        &media,
        "137",
        choice,
        url,
        &extracted,
        PlanSelection {
            subtitle_track_id: None,
            audio_format_id: None,
            extra_audio_track_ids: &extras,
        },
    )
    .unwrap();
    let assets: Vec<_> = plan
        .assets
        .iter()
        .map(|asset| {
            (
                asset.asset_id.as_str(),
                asset.relative_path.as_str(),
                asset.url.as_str(),
            )
        })
        .collect();
    assert_eq!(
        assets,
        vec![
            (
                "video",
                "items/dQw4w9WgXcQ/video.mp4",
                "https://media.example/v137"
            ),
            (
                "audio",
                "items/dQw4w9WgXcQ/audio.m4a",
                "https://media.example/a-en?sig=PRIVATE"
            ),
            (
                "audio:fr:fr.4",
                "items/dQw4w9WgXcQ/audio/fr.4.m4a",
                "https://media.example/a-fr-high?sig=PRIVATE"
            ),
            (
                "audio:es:es.4",
                "items/dQw4w9WgXcQ/audio/es.4.m4a",
                "https://media.example/a-es?sig=PRIVATE"
            ),
        ]
    );
    assert!(
        plan.assets
            .iter()
            .skip(1)
            .all(|asset| asset.kind == MediaKind::Audio)
    );
    for asset in &plan.assets {
        crate::validate_relative_library_path(&asset.relative_path).unwrap();
    }

    let labels: Vec<_> = plan
        .assets
        .iter()
        .map(|asset| {
            asset.audio_label.as_ref().map(|label| {
                (
                    label.language.as_str(),
                    label.track_id.as_str(),
                    label.display_name.as_str(),
                )
            })
        })
        .collect();
    assert_eq!(
        labels,
        vec![
            None,
            Some(("en", "en.4", "English")),
            Some(("fr", "fr.4", "French")),
            Some(("es", "es.4", "Spanish")),
        ]
    );
}

#[test]
fn a_source_with_one_audio_track_plans_no_audio_label() {
    let player = dubbed_player(&[(
        "https://media.example/a-en",
        "en.4",
        "English original",
        true,
    )]);
    let extracted = parse_player(&player).unwrap();
    let url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ";
    let media = normalize_extracted_media(url, &extracted).unwrap();
    let choice = curate_quality_choices(&media).remove(0);
    let plan = plan_download_assets_from_fresh_media(
        &media,
        "137",
        choice,
        url,
        &extracted,
        PlanSelection::default(),
    )
    .unwrap();
    assert_eq!(plan.assets.len(), 2);
    assert!(plan.assets.iter().all(|asset| asset.audio_label.is_none()));
}

#[test]
fn an_unknown_language_or_a_dub_as_the_main_audio_is_refused() {
    let (media, extracted, choice, url) = dubbed_plan_fixture();
    let unknown = plan_download_assets_from_fresh_media(
        &media,
        "137",
        choice.clone(),
        url,
        &extracted,
        PlanSelection {
            subtitle_track_id: None,
            audio_format_id: None,
            extra_audio_track_ids: &["de.4".to_owned()],
        },
    )
    .expect_err("an unknown language must never fall back to another one");
    assert_eq!(unknown.kind, ErrorKind::NoCompatibleFormat);
    assert!(!unknown.message.contains("PRIVATE"));

    let dub_as_main = plan_download_assets_from_fresh_media(
        &media,
        "137",
        choice,
        url,
        &extracted,
        PlanSelection {
            subtitle_track_id: None,
            audio_format_id: Some("140@fr.4"),
            extra_audio_track_ids: &[],
        },
    )
    .expect_err("the original audio cannot be replaced by a dub");
    assert_eq!(dub_as_main.kind, ErrorKind::NoCompatibleFormat);
}

#[test]
fn combined_video_rejects_extra_audio_languages() {
    let extracted = parse_player(&fixture("combined")).unwrap();
    let url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ";
    let media = normalize_extracted_media(url, &extracted).unwrap();
    let choice = curate_quality_choices(&media).remove(0);
    let err = plan_download_assets_from_fresh_media(
        &media,
        "22",
        choice,
        url,
        &extracted,
        PlanSelection {
            subtitle_track_id: None,
            audio_format_id: None,
            extra_audio_track_ids: &["fr.4".to_owned()],
        },
    )
    .expect_err("a combined file has no separate audio to add languages beside");
    assert_eq!(err.kind, ErrorKind::NoCompatibleFormat);
}

#[test]
fn duplicate_ids_without_audio_track_info_are_still_rejected() {
    let format = |url: &str| {
        serde_json::json!({
            "itag": 140, "url": url, "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
            "contentLength": "4000000", "bitrate": 130000
        })
    };
    let player = serde_json::json!({
        "playabilityStatus": {"status": "OK"},
        "videoDetails": {"title": "Dup", "lengthSeconds": "300"},
        "streamingData": {"adaptiveFormats": [
            format("https://media.example/a1"),
            format("https://media.example/a2")
        ]}
    });
    assert!(parse_player(&player).is_err());
}

#[test]
fn innertube_android_response_with_direct_combined_stream_resolves() {
    let player = serde_json::json!({
        "playabilityStatus": {"status": "OK"},
        "videoDetails": {
            "title": "Sample",
            "lengthSeconds": "212",
            "thumbnail": {"thumbnails": [{"url": "https://i.ytimg.com/vi/example/default.jpg"}]}
        },
        "streamingData": {
            "formats": [{
                "itag": 18,
                "url": "https://media.example/videoplayback?itag=18",
                "mimeType": "video/mp4; codecs=\"avc1.42001E, mp4a.40.2\"",
                "contentLength": "5820740",
                "bitrate": 400000,
                "width": 640,
                "height": 360
            }],
            "adaptiveFormats": [{"itag": 137, "mimeType": "video/mp4; codecs=\"avc1.640028\""}],
            "serverAbrStreamingUrl": "https://media.example/sabr?sig=SECRET_TOKEN"
        }
    });
    let media = parse_player(&player).expect("direct combined stream resolves");
    assert_eq!(media.streams.len(), 1);
    assert_eq!(media.streams[0].id, "18");
    assert_eq!(media.streams[0].audio_codec.as_deref(), Some("aac"));
    assert_eq!(media.streams[0].video_codec.as_deref(), Some("h264"));
}

#[test]
fn missing_or_blank_provider_title_fails_closed() {
    for title in [None, Some("   \n\t")] {
        let mut details = serde_json::json!({
            "lengthSeconds": "60",
            "thumbnail": {"thumbnails": []}
        });
        if let Some(title) = title {
            details["title"] = serde_json::Value::String(title.to_owned());
        }
        let player = serde_json::json!({
            "playabilityStatus": {"status": "OK"},
            "videoDetails": details,
            "streamingData": {"formats": []}
        });
        assert_eq!(
            parse_player(&player).unwrap_err().kind,
            ErrorKind::SourceChanged
        );
    }
}

#[test]
fn missing_stream_identity_fails_closed_instead_of_fabricating_zero() {
    let stream = serde_json::json!({
        "url": "https://media.example/video.mp4",
        "mimeType": "video/mp4; codecs=\"avc1.42E01E, mp4a.40.2\"",
        "width": 1280,
        "height": 720
    });
    assert_eq!(
        parse_stream(&stream).unwrap_err().kind,
        ErrorKind::SourceChanged
    );
}

#[test]
fn missing_subtitle_identity_fails_closed_instead_of_fabricating_track_id() {
    let player = serde_json::json!({
        "captions": {"playerCaptionsTracklistRenderer": {"captionTracks": [
            {
                "baseUrl": "https://www.youtube.com/api/timedtext?v=x&lang=en",
                "languageCode": "en"
            }
        ]}}
    });
    assert_eq!(
        parse_subtitles(&player).unwrap_err().kind,
        ErrorKind::SourceChanged
    );
}

#[test]
fn rejects_malformed_caption_track() {
    let player = serde_json::json!({
        "captions": {"playerCaptionsTracklistRenderer": {"captionTracks": [
            {"baseUrl": "javascript:alert(1)", "languageCode": "en"}
        ]}}
    });
    assert_eq!(
        parse_subtitles(&player).unwrap_err().kind,
        ErrorKind::SourceChanged
    );
}

/// Local loopback HTTP fixture: exercises the production watch-page network
/// path without contacting YouTube or accepting untrusted provider credentials.
fn with_local_watch_response(
    status: u16,
    body: &[u8],
    advertised_bytes: Option<usize>,
    assert_response: impl FnOnce(&YouTubeSource, &str),
) {
    use std::io::{Read as _, Write as _};
    use std::net::TcpListener;
    use std::time::Duration;

    let listener = TcpListener::bind("127.0.0.1:0").expect("local fixture socket");
    let addr = listener.local_addr().expect("local fixture address");
    let bytes = body.to_vec();
    let server = std::thread::spawn(move || {
        let (mut socket, _) = listener.accept().expect("one loopback request");
        socket
            .set_read_timeout(Some(Duration::from_secs(5)))
            .expect("set fixture timeout");
        let mut request = [0_u8; 2048];
        assert!(socket.read(&mut request).expect("read fixture request") > 0);
        let headers = format!(
            "HTTP/1.1 {status} Fixture\r\nContent-Type: text/html\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
            advertised_bytes.unwrap_or(bytes.len())
        );
        socket.write_all(headers.as_bytes()).expect("write headers");
        socket.write_all(&bytes).expect("write fixture body");
    });
    assert_response(&YouTubeSource::default(), &format!("http://{addr}/watch"));
    server.join().expect("fixture thread");
}

#[test]
fn watch_page_http_status_classifies_retryability_without_leaking_body() {
    for (status, retryable) in [
        (403_u16, false),
        (404, false),
        (408, true),
        (429, true),
        (500, true),
        (502, true),
        (503, true),
        (504, true),
    ] {
        with_local_watch_response(
            status,
            b"secret_token=SHOULD_NOT_LEAK",
            None,
            |source, url| {
                let err = source.fetch_watch_page(url).unwrap_err();
                assert_eq!(err.kind, ErrorKind::HttpStatus, "status {status}");
                assert_eq!(err.retryable, retryable, "status {status}");
                assert!(!err.message.contains("SHOULD_NOT_LEAK"));
            },
        );
    }
}

#[test]
fn watch_page_with_truncated_body_returns_retryable_network_error() {
    with_local_watch_response(200, b"short", Some(999), |source, url| {
        let err = source.fetch_watch_page(url).unwrap_err();
        assert_eq!(err.kind, ErrorKind::NetworkUnavailable);
        assert!(err.retryable);
        assert!(!err.message.contains("short"));
    });
}

#[test]
fn watch_page_silent_server_times_out_without_exposing_provider_details() {
    use std::io::Read as _;
    use std::net::TcpListener;
    use std::time::Duration;

    // A local endpoint accepts the request and deliberately sends no HTTP response.
    // This exercises reqwest's actual request timeout rather than checking a
    // configured constant or requiring external YouTube network availability.
    let listener = TcpListener::bind("127.0.0.1:0").expect("test listener");
    let addr = listener.local_addr().expect("test socket address");
    let server = std::thread::spawn(move || {
        let (mut socket, _) = listener.accept().expect("test request");
        socket
            .set_read_timeout(Some(Duration::from_secs(2)))
            .expect("test socket timeout");
        let mut request = [0_u8; 2048];
        assert!(socket.read(&mut request).expect("test HTTP request") > 0);
        std::thread::sleep(Duration::from_millis(350));
    });
    let source = YouTubeSource {
        client: Client::builder()
            .connect_timeout(Duration::from_millis(100))
            .timeout(Duration::from_millis(100))
            .build()
            .expect("bounded fixture HTTP client"),
        extraction: None,
    };
    let err = source
        .fetch_watch_page(&format!("http://{addr}/watch?sig=PRIVATE_TOKEN"))
        .expect_err("silent provider must not resolve successfully");
    assert_eq!(err.kind, ErrorKind::NetworkUnavailable);
    assert!(
        err.retryable,
        "a transient provider timeout should be retryable"
    );
    assert_eq!(err.message, "YouTube request failed");
    assert!(!err.message.contains("PRIVATE_TOKEN"));
    server.join().expect("fixture socket server stopped");
}

#[test]
fn watch_page_malformed_and_valid_fixture_take_distinct_paths() {
    with_local_watch_response(
        200,
        b"<html>no player marker</html>",
        None,
        |source, url| {
            let err = source.fetch_watch_page(url).unwrap_err();
            assert_eq!(err.kind, ErrorKind::SourceChanged);
            assert!(!err.retryable);
        },
    );
    let html = format!(
        "<script>ytInitialPlayerResponse = {};</script>",
        fixture("combined")
    );
    with_local_watch_response(200, html.as_bytes(), None, |source, url| {
        let media = source
            .fetch_watch_page(url)
            .expect("valid local watch fixture");
        assert_eq!(media.title, "Sanitized Combined Fixture");
        assert_eq!(media.streams.len(), 1);
    });
}

#[test]
fn rejects_duplicate_provider_format_ids_instead_of_selecting_arbitrary_url() {
    let mut response = fixture("combined");
    let duplicate = response["streamingData"]["formats"][0].clone();
    let mut conflicting = duplicate;
    conflicting["url"] = serde_json::json!("https://media.example/unrelated.mp4");
    response["streamingData"]["adaptiveFormats"] = serde_json::json!([conflicting]);
    let err = parse_player(&response).unwrap_err();
    assert_eq!(err.kind, ErrorKind::SourceChanged);
    assert_eq!(
        err.message,
        "YouTube watch response contained duplicate format identities"
    );
}

#[test]
fn provider_field_shape_matrix_fails_closed_without_false_metadata() {
    for override_value in [
        serde_json::Value::Null,
        serde_json::json!(false),
        serde_json::json!(["not video metadata"]),
        serde_json::json!({"title": 42}),
    ] {
        let mut response = fixture("combined");
        response["videoDetails"] = override_value;
        let err = parse_player(&response).unwrap_err();
        assert_eq!(err.kind, ErrorKind::SourceChanged);
    }

    for variant in [
        serde_json::Value::Null,
        serde_json::json!(false),
        serde_json::json!({"formats": "not a list"}),
        serde_json::json!({"formats": [null, {"mimeType": "video/mp4"}]}),
    ] {
        let mut response = fixture("combined");
        response["streamingData"] = variant;
        let err = parse_player(&response).unwrap_err();
        assert_eq!(err.kind, ErrorKind::SourceChanged);
    }
}

#[test]
fn provider_stream_reordering_preserves_media_id_and_stream_attributes() {
    let mut response = fixture("split");
    let expected = parse_player(&response).unwrap();
    response["streamingData"]["adaptiveFormats"]
        .as_array_mut()
        .unwrap()
        .reverse();
    let actual = parse_player(&response).unwrap();

    let mut expected_formats = expected.streams;
    let mut actual_formats = actual.streams;
    expected_formats.sort_by(|a, b| a.id.cmp(&b.id));
    actual_formats.sort_by(|a, b| a.id.cmp(&b.id));
    assert_eq!(
        serde_json::to_value(&actual_formats).unwrap(),
        serde_json::to_value(&expected_formats).unwrap()
    );
    assert_eq!(actual.title, expected.title);
    assert_eq!(actual.duration_ms, expected.duration_ms);
}

#[test]
fn one_language_added_later_is_selected_like_a_planned_one() {
    let (media, extracted, _, url) = dubbed_plan_fixture();
    let plan = |track_id: &str, container: &str| {
        plan_extra_audio_from_fresh_media(&media, url, &extracted, track_id, container)
    };
    let french = plan("fr.4", "m4a").unwrap();
    assert_eq!(french.asset_id, "audio:fr:fr.4");
    assert_eq!(french.url, "https://media.example/a-fr-high?sig=PRIVATE");
    assert_eq!(french.relative_path, "items/dQw4w9WgXcQ/audio/fr.4.m4a");
    assert_eq!(french.audio_label.unwrap().display_name, "French");
    // No stream in the original's container: the best compatible one is still offered.
    assert_eq!(plan("fr.4", "webm").unwrap().asset_id, "audio:fr:fr.4");

    let unknown = plan("de.4", "m4a").unwrap_err();
    assert_eq!(unknown.kind, ErrorKind::NoCompatibleFormat);
    let original = plan("en.4", "m4a").unwrap_err();
    assert_eq!(original.kind, ErrorKind::InvalidInput);
    assert!(!original.retryable);
}

/// An M4A original, and dubs whose highest-bitrate stream is not the one downloaded: an
/// Opus stream for French, and for Spanish two streams of equal bitrate.
fn unequal_dub_streams() -> (MediaInfo, ExtractedYouTubeMedia, &'static str) {
    let mut player = dubbed_player(&[
        (
            "https://media.example/a-en",
            "en.4",
            "English original",
            true,
        ),
        ("https://media.example/a-fr", "fr.4", "French", false),
        ("https://media.example/a-es", "es.4", "Spanish", false),
    ]);
    let formats = player["streamingData"]["adaptiveFormats"]
        .as_array_mut()
        .unwrap();
    for (itag, url, mime, bytes, bitrate, track, name) in [
        (
            251,
            "https://media.example/a-fr-opus",
            "audio/webm; codecs=\"opus\"",
            "9000000",
            160_000,
            "fr.4",
            "French",
        ),
        (
            139,
            "https://media.example/a-es-other",
            "audio/mp4; codecs=\"mp4a.40.2\"",
            "1500000",
            130_000,
            "es.4",
            "Spanish",
        ),
    ] {
        formats.push(serde_json::json!({
            "itag": itag, "url": url, "mimeType": mime,
            "contentLength": bytes, "bitrate": bitrate,
            "audioTrack": {"id": track, "displayName": name, "audioIsDefault": false}
        }));
    }
    let extracted = parse_player(&player).unwrap();
    let url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ";
    let media = normalize_extracted_media(url, &extracted).unwrap();
    (media, extracted, url)
}

#[test]
fn the_size_shown_for_a_language_is_that_of_the_stream_the_plan_downloads() {
    let (media, extracted, url) = unequal_dub_streams();
    let choice = curate_quality_choices(&media).remove(0);
    let extras = ["fr.4".to_owned(), "es.4".to_owned()];
    let plan = plan_download_assets_from_fresh_media(
        &media,
        "137",
        choice,
        url,
        &extracted,
        PlanSelection {
            subtitle_track_id: None,
            audio_format_id: None,
            extra_audio_track_ids: &extras,
        },
    )
    .unwrap();
    let shown = crate::FfiMediaSummary::from(&media).audio_tracks;
    let shown_for = |track_id: &str| {
        shown
            .iter()
            .find(|track| track.track_id == track_id)
            .unwrap()
            .estimated_bytes
    };
    let french = &plan.assets[2];
    assert_eq!(french.url, "https://media.example/a-fr");
    assert_eq!(french.expected_bytes, Some(4_000_000));
    assert_eq!(shown_for("fr.4"), french.expected_bytes);
    assert_eq!(shown_for("es.4"), plan.assets[3].expected_bytes);
    assert_eq!(shown_for("en.4"), plan.assets[1].expected_bytes);
    // Adding a language later to an M4A original fetches that same size.
    for track_id in ["fr.4", "es.4"] {
        let added = plan_extra_audio_from_fresh_media(&media, url, &extracted, track_id, "m4a");
        assert_eq!(added.unwrap().expected_bytes, shown_for(track_id));
    }
}

/// The figures the Add screen shows for one selection: the quality's size, the default
/// audio format's and each chosen language's, as they cross the FFI.
fn shown_sizes(media: &MediaInfo, languages: &[&str]) -> (u64, u64, Vec<u64>) {
    let summary = crate::FfiMediaSummary::from(media);
    let quality = curate_quality_choices(media).remove(0);
    let video = crate::FfiQualityChoice::from(&quality)
        .estimated_bytes
        .unwrap();
    let original = summary
        .audio_options
        .iter()
        .find(|option| option.is_default)
        .and_then(|option| option.estimated_bytes)
        .unwrap();
    let extras = languages
        .iter()
        .map(|id| {
            summary
                .audio_tracks
                .iter()
                .find(|track| track.track_id == *id)
                .and_then(|track| track.estimated_bytes)
                .unwrap()
        })
        .collect();
    (video, original, extras)
}

fn planned_bytes(plan: &DownloadPlan) -> Vec<u64> {
    plan.assets
        .iter()
        .map(|asset| asset.expected_bytes.unwrap())
        .collect()
}

// The planned sizes are also what the storage-space check reads, one file at a time.
#[test]
fn the_sizes_shown_before_downloading_are_the_sizes_planned() {
    let (media, extracted, choice, url) = dubbed_plan_fixture();
    let extras = ["fr.4".to_owned(), "es.4".to_owned()];
    let plan = plan_download_assets_from_fresh_media(
        &media,
        "137",
        choice,
        url,
        &extracted,
        PlanSelection {
            subtitle_track_id: None,
            audio_format_id: None,
            extra_audio_track_ids: &extras,
        },
    )
    .unwrap();
    let (video, original, languages) = shown_sizes(&media, &["fr.4", "es.4"]);
    // French is sized from its higher-bitrate stream, which is the one planned.
    assert_eq!(languages, [9_000_000, 4_000_000]);
    assert_eq!(
        planned_bytes(&plan),
        [vec![video, original], languages].concat()
    );
}

// The app never names an audio format, so only the FFI can reach this: a language then
// follows the chosen format's container and its one size per language does not apply.
#[test]
fn a_named_audio_format_in_another_container_takes_the_languages_with_it() {
    let mut player = dubbed_player(&[
        ("https://media.example/a-en", "en.4", "English", true),
        ("https://media.example/a-fr", "fr.4", "French", false),
    ]);
    let formats = player["streamingData"]["adaptiveFormats"]
        .as_array_mut()
        .unwrap();
    for (track, default, bytes) in [("en.4", true, "3000000"), ("fr.4", false, "2500000")] {
        formats.push(serde_json::json!({
            "itag": 251, "url": format!("https://media.example/w-{track}"),
            "mimeType": "audio/webm; codecs=\"opus\"",
            "contentLength": bytes, "bitrate": 100000,
            "audioTrack": {"id": track, "displayName": track, "audioIsDefault": default}
        }));
    }
    let extracted = parse_player(&player).unwrap();
    let url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ";
    let media = normalize_extracted_media(url, &extracted).unwrap();
    let webm = media
        .formats
        .iter()
        .find(|format| format.container == "webm" && crate::is_original_audio(format))
        .unwrap()
        .format_id
        .clone();
    let plan = plan_download_assets_from_fresh_media(
        &media,
        "137",
        curate_quality_choices(&media).remove(0),
        url,
        &extracted,
        PlanSelection {
            subtitle_track_id: None,
            audio_format_id: Some(&webm),
            extra_audio_track_ids: &["fr.4".to_owned()],
        },
    )
    .unwrap();
    assert_eq!(planned_bytes(&plan), [100_000_000, 3_000_000, 2_500_000]);
    assert_eq!(shown_sizes(&media, &["fr.4"]).2, [4_000_000]);
}

#[test]
fn an_audio_only_plan_holds_the_original_audio_and_the_chosen_extras_only() {
    let (media, extracted, _, url) = dubbed_plan_fixture();
    let (format_id, choice) = selected_choice(&media, "audio-only").unwrap();
    assert_eq!(choice.estimated_bytes, Some(4_000_000));
    let extras = ["fr.4".to_owned()];
    let plan = plan_download_assets_from_fresh_media(
        &media,
        &format_id,
        choice,
        url,
        &extracted,
        PlanSelection {
            subtitle_track_id: None,
            audio_format_id: None,
            extra_audio_track_ids: &extras,
        },
    )
    .unwrap();
    assert_eq!(plan.assets.len(), 2);
    assert_eq!(plan.assets[0].asset_id, "audio");
    assert_eq!(plan.assets[0].kind, MediaKind::Audio);
    assert_eq!(plan.assets[0].relative_path, "items/dQw4w9WgXcQ/audio.m4a");
    assert_eq!(plan.assets[0].url, "https://media.example/a-en?sig=PRIVATE");
    assert_eq!(plan.assets[0].expected_bytes, Some(4_000_000));
    assert_eq!(plan.assets[1].asset_id, "audio:fr:fr.4");
    assert_eq!(plan.assets[1].expected_bytes, Some(9_000_000));

    let summary = crate::FfiMediaSummary::from(&media);
    let shown = summary
        .audio_options
        .iter()
        .find(|option| option.is_default)
        .unwrap();
    assert_eq!(shown.estimated_bytes, plan.quality.estimated_bytes);
}

#[test]
fn a_quality_listed_for_a_video_without_separate_audio_has_no_audio_only() {
    let extracted = parse_player(&fixture("combined")).unwrap();
    let url = "https://www.youtube.com/watch?v=dQw4w9WgXcQ";
    let media = normalize_extracted_media(url, &extracted).unwrap();
    assert_eq!(audio_only_choice(&media), None);
    let error = selected_choice(&media, "audio-only").unwrap_err();
    assert_eq!(error.kind, ErrorKind::NoCompatibleFormat);
}
