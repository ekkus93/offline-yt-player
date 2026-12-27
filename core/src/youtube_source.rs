use crate::resource_bounds::{
    MAX_PROVIDER_REDIRECTS, MAX_PROVIDER_RESPONSE_BYTES, MAX_PROVIDER_STREAMS,
    MAX_PROVIDER_SUBTITLE_ID_BYTES, MAX_PROVIDER_SUBTITLE_LABEL_CHARS,
    MAX_PROVIDER_SUBTITLE_LANGUAGE_BYTES, MAX_PROVIDER_SUBTITLES, ensure_provider_response_size,
    ensure_provider_url_bound, provider_connect_timeout, provider_request_timeout,
    truncate_provider_title,
};
use crate::youtube_extract::{
    AUDIO_ONLY_CHOICE_ID, ExtractedAudioTrack, ExtractedStream, ExtractedSubtitle,
    ExtractedYouTubeMedia, audio_only_choice, curate_quality_choices, normalize_extracted_media,
    quality_choice, recommended_choice_id,
};
use crate::{
    Compatibility, CoreError, DownloadPlan, DownloadPlanAsset, ErrorKind, MediaInfo, MediaKind,
    MediaSource, QualityChoice, SourceFuture, StreamRole, recognize_youtube_video_url,
    subtitle_download_asset,
};
use reqwest::blocking::Client;
use serde_json::Value;
use std::io::Read;

#[cfg(test)]
mod expiry_tests;
#[cfg(test)]
mod lifecycle_tests;
mod parse;
#[cfg(test)]
mod size_tests;
#[cfg(test)]
mod tests;

use parse::*;

const INNERTUBE_PLAYER_URL: &str = "https://www.youtube.com/youtubei/v1/player?prettyPrint=false";
const INNERTUBE_ANDROID_CLIENT_NUMBER: &str = "3";
const INNERTUBE_ANDROID_CLIENT_VERSION: &str = "21.26.364";
const INNERTUBE_ANDROID_USER_AGENT: &str =
    "com.google.android.youtube/21.26.364 (Linux; U; Android 11) gzip";

// The request body for the Innertube `android` client. It carries only the public client
// identity and the video ID: no cookies, tokens, or credentials.
fn innertube_android_request(video_id: &str) -> String {
    serde_json::json!({
        "context": {"client": {
            "clientName": "ANDROID",
            "clientVersion": INNERTUBE_ANDROID_CLIENT_VERSION,
            "androidSdkVersion": 30,
            "osName": "Android",
            "osVersion": "11",
            "userAgent": INNERTUBE_ANDROID_USER_AGENT,
            "hl": "en",
            "gl": "US"
        }},
        "videoId": video_id,
        "contentCheckOk": true,
        "racyCheckOk": true
    })
    .to_string()
}

// The `visionos` client is the one yt-dlp uses by default for logged-out requests. YouTube
// answers it with direct, full-length download URLs and needs no proof-of-origin token or
// JavaScript player. The request carries only the public client identity, the video ID and
// the anonymous visitor ID that the watch page itself handed us.
const INNERTUBE_VISIONOS_CLIENT_NUMBER: &str = "101";
const INNERTUBE_VISIONOS_CLIENT_VERSION: &str = "1.02";
const INNERTUBE_VISIONOS_USER_AGENT: &str = "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15";
const MAX_VISITOR_DATA_BYTES: usize = 512;
const MAX_PROVIDER_AUDIO_TRACK_ID_BYTES: usize = 32;
const MAX_PROVIDER_AUDIO_TRACK_NAME_CHARS: usize = 64;

fn innertube_visionos_request(video_id: &str, visitor_data: &str) -> String {
    serde_json::json!({
        "context": {"client": {
            "clientName": "VISIONOS",
            "clientVersion": INNERTUBE_VISIONOS_CLIENT_VERSION,
            "deviceMake": "Apple",
            "deviceModel": "RealityDevice17,1",
            "userAgent": INNERTUBE_VISIONOS_USER_AGENT,
            "osName": "visionOS",
            "osVersion": "26.5.23O471",
            "hl": "en",
            "gl": "US",
            "visitorData": visitor_data
        }},
        "videoId": video_id,
        "playbackContext": {"contentPlaybackContext": {"html5Preference": "HTML5_PREF_WANTS"}},
        "contentCheckOk": true,
        "racyCheckOk": true
    })
    .to_string()
}

/// Narrow fail-closed production YouTube adapter described by the extraction ADR.
#[derive(Debug, Clone)]
pub struct YouTubeSource {
    client: Client,
    /// Stands in for the network in tests, so that planning runs as in production.
    #[cfg(test)]
    extraction: Option<ExtractedYouTubeMedia>,
}

impl Default for YouTubeSource {
    fn default() -> Self {
        Self {
            client: Client::builder()
                .connect_timeout(provider_connect_timeout())
                .timeout(provider_request_timeout())
                .redirect(reqwest::redirect::Policy::limited(MAX_PROVIDER_REDIRECTS))
                .build()
                .expect("static YouTube HTTP client configuration"),
            #[cfg(test)]
            extraction: None,
        }
    }
}

impl YouTubeSource {
    fn fetch(&self, url: &str) -> Result<ExtractedYouTubeMedia, CoreError> {
        let recognized = recognize_youtube_video_url(url)?;
        #[cfg(test)]
        if let Some(extraction) = &self.extraction {
            return Ok(extraction.clone());
        }
        let html = self.fetch_watch_html(&recognized.canonical_url)?;
        match parse_watch_html(&html) {
            // The watch page can answer with sign-in gating or with only
            // `serverAbrStreamingUrl`. Both leave nothing the downloader can fetch, so ask
            // the Innertube player endpoint instead: first as the visionOS client (direct
            // full-length URLs for almost every video), then as the Android app. Report the
            // original watch-page error if both fail.
            Err(error)
                if error.kind == ErrorKind::SourceChanged
                    || error.message == STREAMING_ONLY_MESSAGE =>
            {
                let visitor_data = extract_visitor_data(&html);
                let visionos = visitor_data
                    .as_deref()
                    .map(|visitor| self.fetch_innertube_visionos(&recognized.video_id, visitor));
                match visionos {
                    Some(Ok(media)) => Ok(media),
                    _ => self
                        .fetch_innertube_android(&recognized.video_id)
                        .map_err(|_| error),
                }
            }
            other => other,
        }
    }

    fn fetch_innertube_visionos(
        &self,
        video_id: &str,
        visitor_data: &str,
    ) -> Result<ExtractedYouTubeMedia, CoreError> {
        let response = self
            .client
            .post(INNERTUBE_PLAYER_URL)
            .header("Content-Type", "application/json")
            .header("User-Agent", INNERTUBE_VISIONOS_USER_AGENT)
            .header("X-YouTube-Client-Name", INNERTUBE_VISIONOS_CLIENT_NUMBER)
            .header(
                "X-YouTube-Client-Version",
                INNERTUBE_VISIONOS_CLIENT_VERSION,
            )
            .header("X-Goog-Visitor-Id", visitor_data)
            .header("Origin", "https://www.youtube.com")
            .body(innertube_visionos_request(video_id, visitor_data))
            .send()
            .map_err(network_error)?;
        if !response.status().is_success() {
            return Err(CoreError::new(
                ErrorKind::HttpStatus,
                "YouTube player endpoint returned a non-success HTTP status",
                provider_http_status_retryable(response.status()),
            ));
        }
        ensure_provider_response_size("YouTube player", response.content_length(), 0)?;
        let bytes = read_bounded_watch_body(response)?;
        let player = serde_json::from_slice(&bytes)
            .map_err(|_| source_changed("YouTube player endpoint response was malformed"))?;
        parse_player(&player)
    }

    fn fetch_innertube_android(&self, video_id: &str) -> Result<ExtractedYouTubeMedia, CoreError> {
        let response = self
            .client
            .post(INNERTUBE_PLAYER_URL)
            .header("Content-Type", "application/json")
            .header("User-Agent", INNERTUBE_ANDROID_USER_AGENT)
            .header("X-YouTube-Client-Name", INNERTUBE_ANDROID_CLIENT_NUMBER)
            .header("X-YouTube-Client-Version", INNERTUBE_ANDROID_CLIENT_VERSION)
            .body(innertube_android_request(video_id))
            .send()
            .map_err(network_error)?;
        if !response.status().is_success() {
            return Err(CoreError::new(
                ErrorKind::HttpStatus,
                "YouTube player endpoint returned a non-success HTTP status",
                provider_http_status_retryable(response.status()),
            ));
        }
        ensure_provider_response_size("YouTube player", response.content_length(), 0)?;
        let bytes = read_bounded_watch_body(response)?;
        let player = serde_json::from_slice(&bytes)
            .map_err(|_| source_changed("YouTube player endpoint response was malformed"))?;
        parse_player(&player)
    }

    #[cfg(test)]
    fn fetch_watch_page(&self, canonical_url: &str) -> Result<ExtractedYouTubeMedia, CoreError> {
        parse_watch_html(&self.fetch_watch_html(canonical_url)?)
    }

    fn fetch_watch_html(&self, canonical_url: &str) -> Result<String, CoreError> {
        let response = self
            .client
            .get(canonical_url)
            .header("User-Agent", "Mozilla/5.0 OfflineYTPlayer/1")
            .send()
            .map_err(network_error)?;
        if !response.status().is_success() {
            return Err(CoreError::new(
                ErrorKind::HttpStatus,
                "YouTube returned a non-success HTTP status",
                provider_http_status_retryable(response.status()),
            ));
        }
        ensure_provider_response_size("YouTube watch", response.content_length(), 0)?;
        let bytes = read_bounded_watch_body(response)?;
        String::from_utf8(bytes).map_err(|_| source_changed("YouTube watch response was not UTF-8"))
    }
}

fn parse_watch_html(html: &str) -> Result<ExtractedYouTubeMedia, CoreError> {
    let player = extract_player_json(html)?;
    parse_player(&player)
}

// A declared Content-Length may be absent or dishonest. Stop reading after one byte
// beyond the metadata bound; do not buffer an arbitrarily large chunked response
// and only then check its size.
fn read_bounded_watch_body(reader: impl Read) -> Result<Vec<u8>, CoreError> {
    let mut bounded = reader.take(MAX_PROVIDER_RESPONSE_BYTES as u64 + 1);
    let mut bytes = Vec::new();
    bounded.read_to_end(&mut bytes).map_err(|_| {
        CoreError::new(
            ErrorKind::NetworkUnavailable,
            "YouTube watch response read failed",
            true,
        )
    })?;
    ensure_provider_response_size("YouTube watch", None, bytes.len())?;
    Ok(bytes)
}

impl MediaSource for YouTubeSource {
    fn id(&self) -> &'static str {
        "youtube"
    }

    fn can_handle(&self, url: &str) -> bool {
        recognize_youtube_video_url(url).is_ok()
    }

    fn resolve<'a>(&'a self, url: &'a str) -> SourceFuture<'a, MediaInfo> {
        Box::pin(async move { normalize_extracted_media(url, &self.fetch(url)?) })
    }

    fn choices<'a>(&'a self, media: &'a MediaInfo) -> SourceFuture<'a, Vec<QualityChoice>> {
        Box::pin(async move {
            let mut choices = curate_quality_choices(media);
            choices.extend(audio_only_choice(media));
            if choices.is_empty() {
                Err(CoreError::new(
                    ErrorKind::NoCompatibleFormat,
                    "YouTube returned no supported video formats",
                    false,
                ))
            } else {
                Ok(choices)
            }
        })
    }

    fn recommended_choice_id(
        &self,
        media: &MediaInfo,
        choices: &[QualityChoice],
    ) -> Option<String> {
        recommended_choice_id(media, choices)
    }

    fn download_plan<'a>(
        &'a self,
        media: &'a MediaInfo,
        choice_id: &'a str,
    ) -> SourceFuture<'a, DownloadPlan> {
        self.download_plan_with_options(media, choice_id, None, None)
    }

    fn download_plan_with_options<'a>(
        &'a self,
        media: &'a MediaInfo,
        choice_id: &'a str,
        subtitle_track_id: Option<&'a str>,
        audio_format_id: Option<&'a str>,
    ) -> SourceFuture<'a, DownloadPlan> {
        self.download_plan_with_audio_tracks(
            media,
            choice_id,
            subtitle_track_id,
            audio_format_id,
            &[],
        )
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
            let (selected_format_id, choice) = selected_choice(media, choice_id)?;
            let canonical = media
                .source
                .canonical_url
                .as_deref()
                .ok_or_else(|| source_changed("Missing canonical YouTube URL"))?;
            let extracted = self.fetch(canonical)?;
            plan_download_assets_from_fresh_media(
                media,
                selected_format_id.as_str(),
                choice,
                canonical,
                &extracted,
                PlanSelection {
                    subtitle_track_id,
                    audio_format_id,
                    extra_audio_track_ids,
                },
            )
        })
    }

    fn legacy_stream_identity(
        &self,
        plan: &DownloadPlan,
        asset: &DownloadPlanAsset,
    ) -> Option<String> {
        legacy_stream_identity(plan, asset)
    }

    /// Each asset is found again by its own stream identity. Planning the download anew
    /// would choose "the default" or "the best" again, which may by now be another stream.
    fn refresh_download_plan<'a>(
        &'a self,
        media: &'a MediaInfo,
        previous: &'a DownloadPlan,
    ) -> SourceFuture<'a, Vec<Option<DownloadPlanAsset>>> {
        Box::pin(async move {
            let canonical = media
                .source
                .canonical_url
                .as_deref()
                .ok_or_else(|| source_changed("Missing canonical YouTube URL"))?;
            let extracted = self.fetch(canonical)?;
            refreshed_assets_from_fresh_media(media, canonical, &extracted, previous)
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
                .ok_or_else(|| source_changed("Missing canonical YouTube URL"))?;
            let extracted = self.fetch(canonical)?;
            planned_formats_from_fresh_media(media, canonical, &extracted)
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
                .ok_or_else(|| source_changed("Missing canonical YouTube URL"))?;
            let extracted = self.fetch(canonical)?;
            plan_subtitle_from_fresh_media(media, canonical, &extracted, track_id)
        })
    }

    fn plan_extra_audio_language<'a>(
        &'a self,
        media: &'a MediaInfo,
        track_id: &'a str,
        original_container: &'a str,
    ) -> SourceFuture<'a, DownloadPlanAsset> {
        Box::pin(async move {
            let canonical = media
                .source
                .canonical_url
                .as_deref()
                .ok_or_else(|| source_changed("Missing canonical YouTube URL"))?;
            let extracted = self.fetch(canonical)?;
            plan_extra_audio_from_fresh_media(
                media,
                canonical,
                &extracted,
                track_id,
                original_container,
            )
        })
    }
}

/// The format and quality that `choice_id` names among `media`'s formats. "Audio only" names
/// the original audio stream. A video format is accepted even when another one now stands for
/// its height, so that a queued download can be planned again.
fn selected_choice(
    media: &MediaInfo,
    choice_id: &str,
) -> Result<(String, QualityChoice), CoreError> {
    let refuse = |message: &str| CoreError::new(ErrorKind::NoCompatibleFormat, message, false);
    if choice_id == AUDIO_ONLY_CHOICE_ID {
        let none = || refuse("No separate YouTube audio stream is available");
        let choice = audio_only_choice(media).ok_or_else(none)?;
        let audio = crate::default_original_audio(&media.formats).ok_or_else(none)?;
        return Ok((audio.format_id.clone(), choice));
    }
    let id = choice_id
        .strip_prefix("format:")
        .ok_or_else(|| refuse("Unknown YouTube quality"))?;
    let selected = media
        .formats
        .iter()
        .find(|format| format.format_id == id && format.video.is_some())
        .ok_or_else(|| refuse("Selected YouTube format is unavailable"))?;
    let choice = quality_choice(selected);
    if choice.compatibility == Compatibility::RequiresMuxing {
        return Err(refuse(
            "Selected YouTube format requires unsupported muxing",
        ));
    }
    Ok((selected.format_id.clone(), choice))
}

/// What the user chose beside the quality: a subtitle track, a specific format of the
/// original audio, and extra audio languages by track id.
#[derive(Debug, Clone, Copy, Default)]
struct PlanSelection<'a> {
    subtitle_track_id: Option<&'a str>,
    audio_format_id: Option<&'a str>,
    extra_audio_track_ids: &'a [String],
}

// Package selection is separate from the network refresh so sanitized, offline
// provider fixtures can exercise the exact production video/audio/subtitle asset
// mapping, including duplicate quality labels and track-ID fidelity.
fn plan_download_assets_from_fresh_media(
    media: &MediaInfo,
    selected_format_id: &str,
    choice: QualityChoice,
    canonical: &str,
    extracted: &ExtractedYouTubeMedia,
    selection: PlanSelection<'_>,
) -> Result<DownloadPlan, CoreError> {
    let PlanSelection {
        subtitle_track_id,
        audio_format_id,
        extra_audio_track_ids,
    } = selection;
    let fresh = normalize_extracted_media(canonical, extracted)?;
    // A source with one audio track has no language to name.
    let several_audio_tracks = has_several_audio_tracks(&fresh);
    let mut choice = choice;
    let mut assets = Vec::new();
    // The video's own file, unless the choice is audio alone.
    let video = if choice.audio_only {
        None
    } else {
        let video = fresh
            .formats
            .iter()
            .find(|f| f.format_id == selected_format_id)
            .ok_or_else(|| source_changed("Selected YouTube format changed during planning"))?;
        let video_stream = extracted
            .streams
            .iter()
            .find(|stream| stream.id == video.format_id)
            .ok_or_else(|| source_changed("Selected YouTube stream URL was absent"))?;
        assets.push(asset(
            video_stream,
            "video",
            MediaKind::Video,
            &media.source.media_id,
        )?);
        Some(video)
    };
    if video.is_none_or(|video| video.role == StreamRole::VideoOnly) {
        let audio = match audio_format_id {
            Some(requested) => fresh
                .formats
                .iter()
                .find(|format| {
                    format.format_id == requested
                        && format.role == StreamRole::AudioOnly
                        && format.compatible_direct_play
                        && crate::is_original_audio(format)
                })
                .ok_or_else(|| {
                    CoreError::new(
                        ErrorKind::NoCompatibleFormat,
                        "Selected YouTube audio track is unavailable",
                        false,
                    )
                })?,
            // The original audio is always the item's audio (ADR 0008).
            None => crate::default_original_audio(&fresh.formats).ok_or_else(|| {
                CoreError::new(
                    ErrorKind::NoCompatibleFormat,
                    "No compatible YouTube audio stream accompanies this video",
                    false,
                )
            })?,
        };
        let audio_stream = extracted
            .streams
            .iter()
            .find(|stream| stream.id == audio.format_id)
            .ok_or_else(|| source_changed("Selected YouTube audio URL was absent"))?;
        let mut original = asset(
            audio_stream,
            crate::ORIGINAL_AUDIO_ASSET_ID,
            MediaKind::Audio,
            &media.source.media_id,
        )?;
        original.audio_label = audio_label(audio).filter(|_| several_audio_tracks);
        // "Audio only" is this file, which may be a format other than the default.
        if choice.audio_only {
            choice.estimated_bytes = original.expected_bytes;
        }
        assets.push(original);
        let mut planned_tracks: Vec<&str> = Vec::new();
        for requested in extra_audio_track_ids {
            if planned_tracks.contains(&requested.as_str()) {
                continue;
            }
            let extra = select_extra_audio(&fresh, requested, &audio.container)?;
            if crate::is_original_audio(extra) {
                // The original is already in the plan; naming it again adds nothing.
                continue;
            }
            assets.push(planned_extra_audio(
                extracted,
                extra,
                requested,
                &media.source.media_id,
            )?);
            planned_tracks.push(requested.as_str());
        }
    } else if !extra_audio_track_ids.is_empty() {
        return Err(CoreError::new(
            ErrorKind::NoCompatibleFormat,
            "Extra audio languages are not available with the selected combined format",
            false,
        ));
    } else if audio_format_id.is_some() {
        return Err(CoreError::new(
            ErrorKind::NoCompatibleFormat,
            "Separate audio selection is not applicable to the selected combined format",
            false,
        ));
    }

    if let Some(requested_track_id) = subtitle_track_id {
        let track = fresh
            .subtitles
            .iter()
            .find(|track| track.track_id == requested_track_id)
            .ok_or_else(|| {
                CoreError::new(
                    ErrorKind::NoCompatibleFormat,
                    "Selected YouTube subtitle track is unavailable",
                    false,
                )
            })?;
        let extracted_track = extracted
            .subtitles
            .iter()
            .find(|track| track.id == requested_track_id)
            .ok_or_else(|| source_changed("Selected YouTube subtitle URL was absent"))?;
        assets.push(subtitle_download_asset(
            &media.source.media_id,
            track,
            &extracted_track.url,
        )?);
    }

    Ok(DownloadPlan {
        source: media.source.clone(),
        title: media.title.clone(),
        duration_ms: media.duration_ms,
        quality: choice,
        assets,
    })
}

/// What names a YouTube stream under any link: the itag, the audio language track (also for
/// the original, because the plain itag goes to whichever track is original at the time) and
/// the compressed-loudness marker.
fn stream_identity(stream: &ExtractedStream) -> String {
    let itag = stream.id.split('@').next().unwrap_or_default();
    let mut identity = format!("youtube:itag={itag}");
    if let Some(track) = &stream.audio_track {
        identity.push_str(";track=");
        identity.push_str(&track.id);
    }
    if stream.drc {
        identity.push_str(";drc");
    }
    identity
}

/// An older plan names one stream only where the quality choice does: the video of
/// `format:<itag>`. Neither "the original audio" nor a language track says which format.
fn legacy_stream_identity(plan: &DownloadPlan, asset: &DownloadPlanAsset) -> Option<String> {
    if asset.kind == MediaKind::Video {
        let itag = plan.quality.choice_id.strip_prefix("format:")?;
        return Some(format!("youtube:itag={itag}"));
    }
    crate::subtitle::legacy_subtitle_identity(asset)
}

/// For each asset of `previous`: the very stream it was planned from, with a current link.
fn refreshed_assets_from_fresh_media(
    media: &MediaInfo,
    canonical: &str,
    extracted: &ExtractedYouTubeMedia,
    previous: &DownloadPlan,
) -> Result<Vec<Option<DownloadPlanAsset>>, CoreError> {
    let fresh = normalize_extracted_media(canonical, extracted)?;
    let media_id = &media.source.media_id;
    previous
        .assets
        .iter()
        .map(|old| {
            if old.kind == MediaKind::Subtitle {
                let Some((_, track_id)) = crate::subtitle::subtitle_track_of(&old.asset_id) else {
                    return Ok(None);
                };
                return match plan_subtitle_from_fresh_media(media, canonical, extracted, track_id) {
                    Ok(planned) => Ok(Some(planned)),
                    Err(error) if error.kind == ErrorKind::NoCompatibleFormat => Ok(None),
                    Err(error) => Err(error),
                };
            }
            let identity = old
                .stream_identity
                .clone()
                .or_else(|| legacy_stream_identity(previous, old));
            let stream = identity.and_then(|identity| {
                extracted
                    .streams
                    .iter()
                    .find(|stream| stream_identity(stream) == identity)
            });
            let Some(stream) = stream.filter(|stream| {
                fresh
                    .formats
                    .iter()
                    .any(|format| format.format_id == stream.id && format.compatible_direct_play)
            }) else {
                return Ok(None);
            };
            match crate::extra_audio_identity(old.kind, &old.asset_id) {
                Some(extra) => {
                    extra_audio_asset(stream, &extra.language, &extra.track_id, media_id)
                }
                None => asset(stream, &old.asset_id, old.kind, media_id),
            }
            .map(Some)
        })
        .collect()
}

/// Every stream that plays as it is, named as a plan of this adapter would name its file.
fn planned_formats_from_fresh_media(
    media: &MediaInfo,
    canonical: &str,
    extracted: &ExtractedYouTubeMedia,
) -> Result<Vec<(String, DownloadPlanAsset)>, CoreError> {
    let fresh = normalize_extracted_media(canonical, extracted)?;
    let several_audio_tracks = has_several_audio_tracks(&fresh);
    fresh
        .formats
        .iter()
        .filter(|format| format.compatible_direct_play)
        .map(|format| {
            let stream = extracted
                .streams
                .iter()
                .find(|stream| stream.id == format.format_id)
                .ok_or_else(|| source_changed("Selected YouTube stream URL was absent"))?;
            let (asset_id, kind) = if format.video.is_some() {
                ("video", MediaKind::Video)
            } else {
                (crate::ORIGINAL_AUDIO_ASSET_ID, MediaKind::Audio)
            };
            let mut planned = asset(stream, asset_id, kind, &media.source.media_id)?;
            if kind == MediaKind::Audio {
                planned.audio_label = audio_label(format).filter(|_| several_audio_tracks);
            }
            Ok((format.format_id.clone(), planned))
        })
        .collect()
}

fn plan_subtitle_from_fresh_media(
    media: &MediaInfo,
    canonical: &str,
    extracted: &ExtractedYouTubeMedia,
    track_id: &str,
) -> Result<DownloadPlanAsset, CoreError> {
    let fresh = normalize_extracted_media(canonical, extracted)?;
    let track = fresh
        .subtitles
        .iter()
        .find(|track| track.track_id == track_id)
        .ok_or_else(|| {
            CoreError::new(
                ErrorKind::NoCompatibleFormat,
                "The source no longer offers these subtitles",
                false,
            )
        })?;
    let extracted_track = extracted
        .subtitles
        .iter()
        .find(|track| track.id == track_id)
        .ok_or_else(|| source_changed("Selected YouTube subtitle URL was absent"))?;
    subtitle_download_asset(&media.source.media_id, track, &extracted_track.url)
}

fn select_extra_audio<'a>(
    fresh: &'a MediaInfo,
    track_id: &str,
    original_container: &str,
) -> Result<&'a crate::MediaFormat, CoreError> {
    crate::audio_tracks::audio_track_stream(&fresh.formats, track_id, Some(original_container))
        .ok_or_else(|| {
            CoreError::new(
                ErrorKind::NoCompatibleFormat,
                "Selected audio language is unavailable",
                false,
            )
        })
}

fn planned_extra_audio(
    extracted: &ExtractedYouTubeMedia,
    format: &crate::MediaFormat,
    track_id: &str,
    media_id: &str,
) -> Result<DownloadPlanAsset, CoreError> {
    let stream = extracted
        .streams
        .iter()
        .find(|stream| stream.id == format.format_id)
        .ok_or_else(|| source_changed("Selected audio language URL was absent"))?;
    let language = format
        .audio
        .as_ref()
        .and_then(|audio| audio.language.as_deref())
        .unwrap_or(track_id);
    let mut planned = extra_audio_asset(stream, language, track_id, media_id)?;
    planned.audio_label = audio_label(format);
    Ok(planned)
}

/// One extra language for a video downloaded earlier; offline fixtures drive it like the
/// full plan above.
fn plan_extra_audio_from_fresh_media(
    media: &MediaInfo,
    canonical: &str,
    extracted: &ExtractedYouTubeMedia,
    track_id: &str,
    original_container: &str,
) -> Result<DownloadPlanAsset, CoreError> {
    let fresh = normalize_extracted_media(canonical, extracted)?;
    let extra = select_extra_audio(&fresh, track_id, original_container)?;
    if crate::is_original_audio(extra) {
        return Err(CoreError::new(
            ErrorKind::InvalidInput,
            "The original audio is already part of this video",
            false,
        ));
    }
    planned_extra_audio(extracted, extra, track_id, &media.source.media_id)
}

fn has_several_audio_tracks(media: &MediaInfo) -> bool {
    let mut track_ids = media
        .formats
        .iter()
        .filter(|format| format.role == StreamRole::AudioOnly)
        .map(|format| {
            format
                .audio
                .as_ref()
                .and_then(|audio| audio.track.as_ref())
                .map(|track| track.track_id.as_str())
        });
    let first = track_ids.next();
    track_ids.any(|track_id| Some(track_id) != first)
}

fn audio_label(format: &crate::MediaFormat) -> Option<crate::AudioTrackLabel> {
    let audio = format.audio.as_ref()?;
    let track = audio.track.as_ref()?;
    Some(crate::AudioTrackLabel {
        // The same fallback the track list shows when the source states no language.
        language: audio
            .language
            .clone()
            .unwrap_or_else(|| track.track_id.clone()),
        track_id: track.track_id.clone(),
        display_name: track.display_name.clone(),
        auto_generated: false,
    })
}

fn asset(
    stream: &ExtractedStream,
    asset_id: &str,
    kind: MediaKind,
    media_id: &str,
) -> Result<DownloadPlanAsset, CoreError> {
    crate::validate_http_url(&stream.url)?;
    let extension = match stream.container.as_str() {
        "mp4" | "m4a" | "webm" => stream.container.as_str(),
        _ => "bin",
    };
    Ok(DownloadPlanAsset {
        audio_label: None,
        stream_identity: Some(stream_identity(stream)),
        asset_id: asset_id.to_owned(),
        kind,
        url: stream.url.clone(),
        relative_path: format!("items/{media_id}/{asset_id}.{extension}"),
        expected_bytes: stream.content_length,
        expected_sha256: None,
        mime_type: stream.mime_type.clone(),
    })
}
/// An extra audio language is stored under the item's `audio/` folder and named by its
/// track id, because two tracks can share a language (ADR 0008).
fn extra_audio_asset(
    stream: &ExtractedStream,
    language: &str,
    track_id: &str,
    media_id: &str,
) -> Result<DownloadPlanAsset, CoreError> {
    crate::validate_http_url(&stream.url)?;
    let extension = match stream.container.as_str() {
        "m4a" | "webm" => stream.container.as_str(),
        _ => "bin",
    };
    Ok(DownloadPlanAsset {
        audio_label: None,
        stream_identity: Some(stream_identity(stream)),
        asset_id: crate::extra_audio_asset_id(language, track_id),
        kind: MediaKind::Audio,
        url: stream.url.clone(),
        relative_path: format!("items/{media_id}/audio/{track_id}.{extension}"),
        expected_bytes: stream.content_length,
        expected_sha256: None,
        mime_type: stream.mime_type.clone(),
    })
}

/// Fixed message for a playable provider response that offers no direct media URL.
pub(crate) const STREAMING_ONLY_MESSAGE: &str =
    "YouTube offered only streaming formats without direct media URLs";

/// What this adapter reports when YouTube answers with `status` in place of the video, for the
/// test-only source that shows the app's wording without a request.
#[cfg(feature = "fixture-sources")]
pub(crate) fn playability_refusal(status: &str) -> CoreError {
    parse_player(&serde_json::json!({"playabilityStatus": {"status": status}}))
        .err()
        .unwrap_or_else(|| source_changed("The fixture status was not a refusal"))
}

fn source_changed(message: &str) -> CoreError {
    CoreError::new(ErrorKind::SourceChanged, message, false)
}

fn provider_http_status_retryable(status: reqwest::StatusCode) -> bool {
    status.is_server_error()
        || matches!(
            status,
            reqwest::StatusCode::REQUEST_TIMEOUT | reqwest::StatusCode::TOO_MANY_REQUESTS
        )
}

fn network_error(_: reqwest::Error) -> CoreError {
    CoreError::new(
        ErrorKind::NetworkUnavailable,
        "YouTube request failed",
        true,
    )
}
