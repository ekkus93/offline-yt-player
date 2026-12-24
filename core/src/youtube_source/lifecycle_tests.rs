//! ADR 0008 from a source to a Library row and back, through a real database file: the
//! production YouTube parser and planner on a sanitized response whose media links point
//! at a local server, then the production queue, worker, playback and removal services.
//! It lives in the crate because only the crate can give the planner a fixture response.
//! Restarts and process death are in `tests/audio_language_lifecycle.rs`.

use super::*;
use crate::{
    DurableDownloadWorkStore, FfiDownloadWorkerService, FfiLibraryPlaybackAsset,
    FfiLibraryPlaybackService, FfiLibraryRemoveService, LibraryStore,
};
use serde_json::{Value, json};
use std::path::Path;
use std::sync::Arc;
use std::thread;
use tiny_http::{Response, Server};

const URL: &str = "https://www.youtube.com/watch?v=dQw4w9WgXcQ";

/// What the server sends for a path, so that each file can be told apart.
fn body(path: &str) -> Vec<u8> {
    format!("fixture media for {path}").into_bytes()
}

fn serve() -> String {
    let server = Server::http("127.0.0.1:0").unwrap();
    let address = format!("http://{}", server.server_addr());
    thread::spawn(move || {
        for request in server.incoming_requests() {
            let response = Response::from_data(body(request.url()));
            let _ = request.respond(response);
        }
    });
    address
}

struct DubbedSource {
    extracted: ExtractedYouTubeMedia,
}

impl DubbedSource {
    fn new(server: &str) -> Arc<Self> {
        let format = |itag: u32, path: &str, mime: &str, bitrate: u32| {
            json!({
                "itag": itag, "url": format!("{server}{path}"), "mimeType": mime,
                "contentLength": body(path).len().to_string(), "bitrate": bitrate,
            })
        };
        let mut formats = vec![format(
            137,
            "/video",
            "video/mp4; codecs=\"avc1.640028\"",
            3_400_000,
        )];
        formats[0]["width"] = json!(1920);
        formats[0]["height"] = json!(1080);
        for (path, track, name, original) in [
            ("/ko", "ko.2", "Korean original", true),
            ("/fr", "fr.4", "French", false),
            ("/de", "de.4", "German", false),
        ] {
            let mut audio: Value = format(140, path, "audio/mp4; codecs=\"mp4a.40.2\"", 130_000);
            audio["audioTrack"] =
                json!({"id": track, "displayName": name, "audioIsDefault": original});
            formats.push(audio);
        }
        let player = json!({
            "playabilityStatus": {"status": "OK"},
            "videoDetails": {"title": "Dubbed", "lengthSeconds": "300"},
            "streamingData": {"adaptiveFormats": formats},
        });
        Arc::new(Self {
            extracted: parse_player(&player).unwrap(),
        })
    }
}

impl MediaSource for DubbedSource {
    fn id(&self) -> &'static str {
        "youtube"
    }

    fn can_handle(&self, _url: &str) -> bool {
        true
    }

    fn resolve<'a>(&'a self, url: &'a str) -> SourceFuture<'a, MediaInfo> {
        Box::pin(async move { normalize_extracted_media(url, &self.extracted) })
    }

    fn choices<'a>(&'a self, media: &'a MediaInfo) -> SourceFuture<'a, Vec<QualityChoice>> {
        Box::pin(async move { Ok(curate_quality_choices(media)) })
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
            let choice = curate_quality_choices(media)
                .into_iter()
                .find(|choice| choice.choice_id == choice_id)
                .unwrap();
            plan_download_assets_from_fresh_media(
                media,
                choice_id.strip_prefix("format:").unwrap(),
                choice,
                URL,
                &self.extracted,
                PlanSelection {
                    subtitle_track_id,
                    audio_format_id,
                    extra_audio_track_ids,
                },
            )
        })
    }

    fn plan_extra_audio_language<'a>(
        &'a self,
        media: &'a MediaInfo,
        track_id: &'a str,
        original_container: &'a str,
    ) -> SourceFuture<'a, DownloadPlanAsset> {
        Box::pin(async move {
            plan_extra_audio_from_fresh_media(
                media,
                URL,
                &self.extracted,
                track_id,
                original_container,
            )
        })
    }
}

fn playback(database: &str) -> FfiLibraryPlaybackAsset {
    let mut result = FfiLibraryPlaybackService::open(database.into())
        .unwrap()
        .library_playback_assets();
    assert_eq!(result.error_message, None);
    assert_eq!(result.assets.len(), 1);
    result.assets.remove(0)
}

/// The extra languages as (language, name, file contents).
fn extras(root: &Path, asset: &FfiLibraryPlaybackAsset) -> Vec<(String, String, Vec<u8>)> {
    asset
        .extra_audio_tracks
        .iter()
        .map(|track| {
            (
                track.language.clone(),
                track.display_name.clone().unwrap(),
                std::fs::read(root.join(&track.relative_path)).unwrap(),
            )
        })
        .collect()
}

#[test]
fn a_dubbed_video_keeps_its_languages_from_enqueue_through_adding_and_removing() {
    let server = serve();
    let source = DubbedSource::new(&server);
    let directory = tempfile::tempdir().unwrap();
    let root = directory.path();
    let database_path = root.join("library.sqlite3");
    let database = database_path.to_string_lossy().into_owned();
    let library = LibraryStore::open(&database_path).unwrap();

    // Enqueue the video with its original audio and French.
    let work = crate::ffi_download_enqueue_work::build_download_work_with_source_and_audio_tracks(
        URL,
        source.as_ref(),
        None,
        None,
        None,
        &["fr.4".to_owned()],
    )
    .unwrap();
    assert!(
        DurableDownloadWorkStore::open(&database_path)
            .unwrap()
            .enqueue_if_absent(&work)
            .unwrap()
    );
    let worker = FfiDownloadWorkerService::open(database.clone()).unwrap();
    let result = worker.execute_job(URL.into(), 10_000, 1);
    assert!(result.completed && result.error.is_none(), "{result:?}");

    let french = ("fr".to_owned(), "French".to_owned(), body("/fr"));
    let asset = playback(&database);
    assert!(asset.playable);
    assert_eq!(asset.audio_language.as_deref(), Some("ko"));
    assert_eq!(asset.audio_display_name.as_deref(), Some("Korean"));
    let original = root.join(asset.audio_relative_path.as_deref().unwrap());
    assert_eq!(std::fs::read(original).unwrap(), body("/ko"));
    assert_eq!(extras(root, &asset), std::slice::from_ref(&french));

    // Add German to the video now in the Library.
    let selected: Arc<dyn MediaSource> = source;
    let job = crate::audio_language_add::add_audio_language(
        &library,
        &database_path,
        URL,
        "de.4",
        |_| Ok(selected),
    )
    .unwrap()
    .expect("queued");
    let result = worker.execute_job(job, 20_000, 1);
    assert!(result.completed && result.error.is_none(), "{result:?}");
    let german = ("de".to_owned(), "German".to_owned(), body("/de"));
    let asset = playback(&database);
    assert_eq!(extras(root, &asset), [german.clone(), french]);
    library.validate_item_assets(root, URL).unwrap();

    // Choose French, then remove it: its file goes and the choice with it.
    let saved =
        crate::ffi_save_selected_audio_track(database.clone(), URL.into(), Some("fr.4".into()));
    assert!(saved.saved, "{saved:?}");
    let asset = playback(&database);
    assert_eq!(asset.selected_audio_track_id.as_deref(), Some("fr.4"));
    let french_file = root.join(&asset.extra_audio_tracks[1].relative_path);
    let removed = FfiLibraryRemoveService::open(database.clone())
        .unwrap()
        .remove_audio_language(
            root.to_string_lossy().into_owned(),
            URL.into(),
            "fr.4".into(),
            true,
        );
    assert!(removed.removed, "{removed:?}");
    assert!(!french_file.exists());
    let asset = playback(&database);
    assert_eq!(asset.selected_audio_track_id, None);
    assert_eq!(extras(root, &asset), [german]);
    library.validate_item_assets(root, URL).unwrap();
}
