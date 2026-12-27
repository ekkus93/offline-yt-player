//! The seam through the public FFI: the production registry, the real database and the
//! real download worker against a loopback server.

use super::{FIXTURE_SOURCE_ID, manifest_url, track_file};
use crate::{
    Compatibility, DownloadPlan, DownloadPlanAsset, DurableDownloadWorkItem,
    DurableDownloadWorkStore, FfiCancellationToken, FfiDownloadControlService,
    FfiDownloadWorkerService, FfiProductionSourceService, FfiStreamSelection, LibraryStore,
    MediaKind, QualityChoice, SourceIdentity, SourceRegistry,
};
use sha2::{Digest, Sha256};
use std::sync::{Arc, Mutex};
use std::thread;
use tiny_http::{Response, Server};

const BODY: &[u8] = b"fixture audio";

fn serve() -> String {
    let server = Server::http("127.0.0.1:0").unwrap();
    let address = format!("http://{}", server.server_addr());
    thread::spawn(move || {
        for request in server.incoming_requests() {
            let body = if request.url().ends_with(".oyp-dubbed.mp4") {
                format!(
                    r#"{{"title":"Dubbed","duration_ms":20000,"audio_tracks":[
                    {{"track_id":"en.1","language":"en","name":"English","original":true,"file":"en.m4a","bytes":{size}}},
                    {{"track_id":"de.1","language":"de","name":"German","original":false,"file":"de.webm","bytes":{size}}}],
                    "subtitles":[
                    {{"track_id":".de","language":"de","name":"German","file":"de.vtt","bytes":7}},
                    {{"track_id":"a.de","language":"de","name":"German","auto_generated":true,"file":"de-auto.vtt","bytes":7}}]}}"#,
                    size = BODY.len()
                )
                .into_bytes()
            } else if request.url().ends_with(".vtt") {
                b"WEBVTT\n".to_vec()
            } else {
                BODY.to_vec()
            };
            let _ = request.respond(Response::from_data(body));
        }
    });
    address
}

#[test]
fn only_a_loopback_manifest_link_is_claimed() {
    let registry = SourceRegistry::production();
    let claimed = registry
        .select("http://127.0.0.1:8000/video.oyp-dubbed.mp4")
        .unwrap();
    assert_eq!(claimed.id(), FIXTURE_SOURCE_ID);
    for url in [
        "https://127.0.0.1:8000/video.oyp-dubbed.mp4",
        "http://127.0.0.1/video.mp4",
        "http://localhost:8000/video.oyp-dubbed.mp4",
        "http://192.168.1.2/video.oyp-dubbed.mp4",
        "http://127.0.0.1.example.com/video.oyp-dubbed.mp4",
        "http://user@127.0.0.1/video.oyp-dubbed.mp4",
        "http://127.0.0.1/video.mp4?name=.oyp-dubbed.mp4",
    ] {
        let selected = registry.select(url).map(|source| source.id());
        assert_ne!(selected.ok(), Some(FIXTURE_SOURCE_ID), "{url}");
    }
    let youtube = registry.select("https://youtu.be/dQw4w9WgXcQ").unwrap();
    assert_eq!(youtube.id(), "youtube");
}

#[test]
fn a_track_link_cannot_leave_the_manifest_server() {
    let manifest = manifest_url("http://127.0.0.1:8000/a/video.oyp-dubbed.mp4").unwrap();
    assert_eq!(
        track_file(&manifest, "de.webm").unwrap().url.as_str(),
        "http://127.0.0.1:8000/a/de.webm"
    );
    for file in [
        "http://127.0.0.1:8001/de.webm",
        "https://example.com/de.webm",
        "//example.com/de.webm",
        "de.mp3",
    ] {
        assert!(track_file(&manifest, file).is_err(), "{file}");
    }
}

#[test]
fn a_language_added_through_the_ffi_is_downloaded_beside_the_original() {
    let server = serve();
    let item = format!("{server}/video.oyp-dubbed.mp4");
    let directory = format!("items/by-job-{:x}", Sha256::digest(item.as_bytes()));
    let dir = tempfile::tempdir().unwrap();
    let database = dir.path().join("library.sqlite3");
    let path = database.to_string_lossy().into_owned();
    let library = LibraryStore::open(&database).unwrap();
    let asset = |id: &str, kind, file: &str| DownloadPlanAsset {
        stream_identity: None,
        audio_label: None,
        asset_id: id.into(),
        kind,
        url: format!("{server}/{file}"),
        relative_path: format!("{directory}/{file}"),
        expected_bytes: Some(BODY.len() as u64),
        expected_sha256: None,
        mime_type: None,
    };
    let work = DurableDownloadWorkItem {
        job_id: item.clone(),
        created_at_epoch_ms: 1_000,
        plan: DownloadPlan {
            source: SourceIdentity::new("fixture", "dubbed"),
            title: "Dubbed".into(),
            duration_ms: Some(20_000),
            quality: QualityChoice {
                choice_id: "fixture".into(),
                label: "720p".into(),
                estimated_bytes: None,
                video_height: Some(720),
                audio_only: false,
                compatibility: Compatibility::Preferred,
            },
            assets: vec![
                asset("video", MediaKind::Video, "video.mp4"),
                asset("audio", MediaKind::Audio, "audio.m4a"),
            ],
        },
    };
    let queue = DurableDownloadWorkStore::open(&database).unwrap();
    assert!(queue.enqueue_if_absent(&work).unwrap());
    let worker = FfiDownloadWorkerService::open(path.clone()).unwrap();
    assert!(worker.execute_job(item.clone(), 10_000, 1).completed);

    let analysis =
        FfiProductionSourceService::new().analyze(item.clone(), FfiCancellationToken::new());
    let tracks: Vec<_> = analysis
        .media
        .unwrap()
        .audio_tracks
        .into_iter()
        .map(|track| (track.track_id, track.is_original))
        .collect();
    assert_eq!(tracks, [("en.1".into(), true), ("de.1".into(), false)]);

    let added = FfiDownloadControlService::open(path)
        .unwrap()
        .add_audio_language(item.clone(), "de.1".into());
    assert!(added.error.is_none(), "{:?}", added.error);
    let job = added.job_id.unwrap();
    assert_eq!(job, format!("audio:de:de.1@{item}"));
    let result = worker.execute_job(job, 20_000, 1);
    assert!(result.completed && result.error.is_none(), "{result:?}");

    let stored = library.get(&item).unwrap().unwrap();
    let german = stored
        .assets
        .iter()
        .find(|asset| asset.asset_id == "audio:de:de.1")
        .unwrap();
    assert_eq!(german.relative_path, format!("{directory}/audio/de.1.webm"));
    assert_eq!(
        std::fs::read(dir.path().join(&german.relative_path)).unwrap(),
        BODY
    );
}

#[test]
fn subtitles_added_through_the_ffi_are_downloaded_beside_the_video() {
    let server = serve();
    let item = format!("{server}/video.oyp-dubbed.mp4");
    let directory = format!("items/by-job-{:x}", Sha256::digest(item.as_bytes()));
    let dir = tempfile::tempdir().unwrap();
    let database = dir.path().join("library.sqlite3");
    let path = database.to_string_lossy().into_owned();
    let library = LibraryStore::open(&database).unwrap();
    let work = DurableDownloadWorkItem {
        job_id: item.clone(),
        created_at_epoch_ms: 1_000,
        plan: DownloadPlan {
            source: SourceIdentity::new("fixture", "dubbed"),
            title: "Dubbed".into(),
            duration_ms: Some(20_000),
            quality: QualityChoice {
                choice_id: "fixture".into(),
                label: "720p".into(),
                estimated_bytes: None,
                video_height: Some(720),
                audio_only: false,
                compatibility: Compatibility::Preferred,
            },
            assets: vec![DownloadPlanAsset {
                stream_identity: None,
                audio_label: None,
                asset_id: "video".into(),
                kind: MediaKind::Video,
                url: format!("{server}/video.mp4"),
                relative_path: format!("{directory}/video.mp4"),
                expected_bytes: Some(BODY.len() as u64),
                expected_sha256: None,
                mime_type: None,
            }],
        },
    };
    let queue = DurableDownloadWorkStore::open(&database).unwrap();
    assert!(queue.enqueue_if_absent(&work).unwrap());
    let worker = FfiDownloadWorkerService::open(path.clone()).unwrap();
    assert!(worker.execute_job(item.clone(), 10_000, 1).completed);

    let analysis =
        FfiProductionSourceService::new().analyze(item.clone(), FfiCancellationToken::new());
    let offered: Vec<_> = analysis
        .media
        .unwrap()
        .subtitle_options
        .into_iter()
        .map(|track| (track.track_id, track.auto_generated))
        .collect();
    assert_eq!(offered, [(".de".into(), false), ("a.de".into(), true)]);

    let control = FfiDownloadControlService::open(path).unwrap();
    for (track, now) in [(".de", 20_000), ("a.de", 30_000)] {
        let added = control.add_subtitle(item.clone(), track.into());
        assert!(added.error.is_none(), "{:?}", added.error);
        let job = added.job_id.unwrap();
        assert_eq!(job, format!("subtitle:de:{track}@{item}"));
        let result = worker.execute_job(job, now, 1);
        assert!(result.completed && result.error.is_none(), "{result:?}");
    }
    let stored = library.get(&item).unwrap().unwrap();
    assert_eq!(
        stored
            .assets
            .iter()
            .filter(|asset| asset.kind == MediaKind::Subtitle)
            .count(),
        2
    );
}

/// A video with separate audio whose audio stream is taken away between the video and the
/// audio: the worker stops the download, and choosing another stream finishes it.
#[test]
fn a_stream_taken_from_the_list_can_be_chosen_again() {
    let server = Server::http("127.0.0.1:0").unwrap();
    let item = format!("http://{}/video.oyp-dubbed.mp4", server.server_addr());
    let requests = Arc::new(Mutex::new(Vec::new()));
    let seen = Arc::clone(&requests);
    thread::spawn(move || {
        let track = |stream: &str, file: &str| {
            format!(
                r#"{{"track_id":"en.1","language":"en","name":"English","original":true,
                "stream":"{stream}","file":"{file}","bytes":{}}}"#,
                BODY.len()
            )
        };
        let mut streams = track("first", "first.m4a");
        for request in server.incoming_requests() {
            let url = request.url().to_owned();
            seen.lock().unwrap().push(url.clone());
            if url == "/first.m4a" {
                streams = track("second", "second.m4a");
                let _ = request.respond(Response::empty(403));
                continue;
            }
            let body = if url.ends_with(".oyp-dubbed.mp4") {
                format!(
                    r#"{{"title":"Dubbed","duration_ms":20000,"audio_tracks":[{streams}],
                    "videos":[{{"format_id":"v720","width":1280,"height":720,"file":"video.mp4",
                    "bytes":{}}}]}}"#,
                    BODY.len()
                )
                .into_bytes()
            } else {
                BODY.to_vec()
            };
            let _ = request.respond(Response::from_data(body));
        }
    });
    let dir = tempfile::tempdir().unwrap();
    let path = dir
        .path()
        .join("library.sqlite3")
        .to_string_lossy()
        .into_owned();
    let root = dir.path().to_string_lossy().into_owned();
    let control = FfiDownloadControlService::open(path.clone()).unwrap();
    let queued = control.enqueue_with_choice(item.clone(), "format:v720".into());
    assert!(queued.error.is_none(), "{:?}", queued.error);
    let worker = FfiDownloadWorkerService::open(path).unwrap();
    let stopped = worker.execute_job(item.clone(), 10_000, 1);
    assert!(stopped.failed, "{stopped:?}");

    let choices = control.download_choices(root.clone(), item.clone());
    assert_eq!(choices.kept.len(), 1, "{choices:?}");
    let [missing] = choices.missing.as_slice() else {
        panic!("{choices:?}");
    };
    let [option] = missing.options.as_slice() else {
        panic!("{choices:?}");
    };
    let chosen = control.choose_download_again(
        root,
        item.clone(),
        choices.revision.unwrap(),
        vec![FfiStreamSelection {
            piece_id: missing.piece_id.clone(),
            option_id: option.option_id.clone(),
        }],
    );
    assert!(chosen.updated, "{chosen:?}");
    let result = worker.execute_job(item, 20_000, 1);
    assert!(result.completed && result.error.is_none(), "{result:?}");
    let media: Vec<_> = requests
        .lock()
        .unwrap()
        .iter()
        .filter(|url| !url.ends_with(".oyp-dubbed.mp4"))
        .cloned()
        .collect();
    assert_eq!(media, ["/video.mp4", "/first.m4a", "/second.m4a"]);
}

/// The Gradle release guard looks for this adapter's id; keep the two spellings together.
#[test]
fn release_packaging_guards_against_this_adapter() {
    let gradle = include_str!("../../../app/build.gradle.kts");
    assert!(gradle.contains(&format!("\"{FIXTURE_SOURCE_ID}\"")));
}

#[test]
fn a_refused_link_fails_exactly_as_youtube_refuses_and_makes_no_request() {
    let registry = SourceRegistry::production();
    // Nothing listens on port 9, so a request would fail as a network error instead.
    for (name, message) in [
        (
            "unavailable",
            "YouTube did not make this media playable to this request",
        ),
        (
            "offline-live",
            "YouTube did not make this media playable to this request",
        ),
        ("sign-in", "YouTube requires sign-in for this request"),
    ] {
        let url = format!("http://127.0.0.1:9/{name}.oyp-refused.mp4");
        let source = registry.select(&url).unwrap();
        assert_eq!(source.id(), FIXTURE_SOURCE_ID);
        let error = futures::executor::block_on(source.resolve(&url)).unwrap_err();
        assert_eq!(error.kind, crate::ErrorKind::SourceChanged, "{name}");
        assert_eq!(error.message, message, "{name}");
        assert!(!error.retryable, "{name}");
    }
    for url in [
        "http://127.0.0.1:9/other.oyp-refused.mp4",
        "http://127.0.0.1:9/a/sign-in.oyp-refused.mp4",
        "http://192.168.1.2/sign-in.oyp-refused.mp4",
        "https://127.0.0.1/sign-in.oyp-refused.mp4",
    ] {
        let selected = registry.select(url).map(|source| source.id());
        assert_ne!(selected.ok(), Some(FIXTURE_SOURCE_ID), "{url}");
    }
}
