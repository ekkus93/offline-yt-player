//! ADR 0008: a failed extra audio language leaves a playable item and becomes its own
//! download, which can be retried. Runs against a local HTTP server.

use offline_yt_core::{
    AudioTrackLabel, Compatibility, DownloadPlan, DownloadPlanAsset, DownloadState,
    DurableDownloadWorkItem, DurableDownloadWorkStore, ErrorKind, FfiDownloadControlService,
    FfiDownloadWorkerService, FfiLibraryPlaybackService, FfiLibraryRemoveService, LibraryStore,
    MediaKind, QualityChoice, SourceIdentity, ffi_audio_language_download,
};
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::sync::atomic::{AtomicU16, Ordering};
use std::thread;
use tiny_http::{Response, Server};

const JOB: &str = "dubbed";
const FRENCH_JOB: &str = "audio:fr:fr.4@dubbed";
const BODY: &[u8] = b"audio language failure fixture ";

/// Serves `BODY` for every path, except that a path containing `fr.4` answers with the
/// status in `french_status` while that is not 200.
struct Fixture {
    address: String,
    french_status: Arc<AtomicU16>,
}

fn serve(french_status: u16) -> Fixture {
    let server = Server::http("127.0.0.1:0").unwrap();
    let address = format!("http://{}", server.server_addr());
    let status = Arc::new(AtomicU16::new(french_status));
    let seen = Arc::clone(&status);
    thread::spawn(move || {
        for request in server.incoming_requests() {
            let code = seen.load(Ordering::Relaxed);
            let _ = if request.url().contains("fr.4") && code != 200 {
                request.respond(Response::empty(code))
            } else {
                request.respond(Response::from_data(BODY.to_vec()))
            };
        }
    });
    Fixture {
        address,
        french_status: status,
    }
}

fn label(asset_id: &str) -> Option<AudioTrackLabel> {
    let (language, track_id, display_name) = match asset_id {
        "audio" => ("ko", "ko.2", "Korean"),
        "audio:en:en.4" => ("en", "en.4", "English"),
        "audio:fr:fr.4" => ("fr", "fr.4", "French"),
        _ => return None,
    };
    Some(AudioTrackLabel {
        language: language.into(),
        track_id: track_id.into(),
        display_name: display_name.into(),
        auto_generated: false,
    })
}

fn asset(fixture: &Fixture, asset_id: &str, kind: MediaKind, file: &str) -> DownloadPlanAsset {
    DownloadPlanAsset {
        stream_identity: None,
        audio_label: label(asset_id),
        asset_id: asset_id.into(),
        kind,
        url: format!("{}/{file}", fixture.address),
        relative_path: format!("items/{JOB}/{file}"),
        expected_bytes: Some(BODY.len() as u64),
        expected_sha256: None,
        mime_type: Some(
            if kind == MediaKind::Video {
                "video/mp4"
            } else {
                "audio/mp4"
            }
            .into(),
        ),
    }
}

struct Setup {
    _dir: tempfile::TempDir,
    database: String,
    root: PathBuf,
    library: LibraryStore,
    worker: Arc<FfiDownloadWorkerService>,
}

/// Queues a download of a video, its original audio, and English and French extras.
fn queue_dubbed_download(fixture: &Fixture) -> Setup {
    let dir = tempfile::tempdir().unwrap();
    let path = dir.path().join("library.sqlite3");
    let database = path.to_string_lossy().into_owned();
    let library = LibraryStore::open(&path).unwrap();
    let work = DurableDownloadWorkItem {
        job_id: JOB.into(),
        created_at_epoch_ms: 1_000,
        plan: DownloadPlan {
            source: SourceIdentity::new("fixture", JOB),
            title: "Dubbed video".into(),
            duration_ms: Some(60_000),
            quality: QualityChoice {
                choice_id: "fixture".into(),
                label: "720p".into(),
                estimated_bytes: Some(4 * BODY.len() as u64),
                video_height: Some(720),
                audio_only: false,
                compatibility: Compatibility::Preferred,
            },
            assets: vec![
                asset(fixture, "video", MediaKind::Video, "video.mp4"),
                // Listed before the original audio: the worker must still fetch it last.
                asset(fixture, "audio:fr:fr.4", MediaKind::Audio, "audio/fr.4.m4a"),
                asset(fixture, "audio", MediaKind::Audio, "audio.m4a"),
                asset(fixture, "audio:en:en.4", MediaKind::Audio, "audio/en.4.m4a"),
            ],
        },
    };
    assert!(
        DurableDownloadWorkStore::open(&path)
            .unwrap()
            .enqueue_if_absent(&work)
            .unwrap()
    );
    let worker = FfiDownloadWorkerService::open(database.clone()).unwrap();
    Setup {
        root: dir.path().to_path_buf(),
        _dir: dir,
        database,
        library,
        worker,
    }
}

fn state_of(
    library: &LibraryStore,
    job_id: &str,
) -> Option<offline_yt_core::DurableDownloadSnapshot> {
    library
        .load_download_snapshots()
        .unwrap()
        .into_iter()
        .find(|snapshot| snapshot.job_id == job_id)
}

fn asset_ids(library: &LibraryStore) -> Vec<String> {
    let item = library
        .get(JOB)
        .unwrap()
        .expect("the item is in the Library");
    assert!(item.completed);
    item.assets
        .into_iter()
        .map(|asset| asset.asset_id)
        .collect()
}

fn french_file(root: &Path) -> PathBuf {
    root.join("items").join(JOB).join("audio/fr.4.m4a")
}

#[test]
fn a_language_that_fails_for_good_leaves_a_playable_item_and_can_be_retried() {
    let fixture = serve(404);
    let setup = queue_dubbed_download(&fixture);

    let result = setup.worker.execute_job(JOB.into(), 10_000, 1);
    assert!(
        result.completed && !result.failed && result.error.is_none(),
        "{result:?}"
    );

    // The item plays with its original audio and the language that did download.
    assert_eq!(
        asset_ids(&setup.library),
        ["audio", "audio:en:en.4", "video"]
    );
    assert!(!french_file(&setup.root).exists());
    let main = state_of(&setup.library, JOB).unwrap();
    assert_eq!(main.state, DownloadState::Completed);
    assert_eq!(main.total_bytes, Some(3 * BODY.len() as u64));
    assert_eq!(main.bytes_downloaded, 3 * BODY.len() as u64);

    // The failed language is a download of its own, listed as failed.
    let french = state_of(&setup.library, FRENCH_JOB).expect("the failed language is recorded");
    assert_eq!(french.state, DownloadState::Failed);
    assert_eq!(french.total_bytes, Some(BODY.len() as u64));
    assert_eq!(
        french.last_error.as_ref().unwrap().kind,
        ErrorKind::HttpStatus
    );
    let row = ffi_audio_language_download(FRENCH_JOB.into()).unwrap();
    assert_eq!(
        (
            row.item_id.as_str(),
            row.language.as_str(),
            row.track_id.as_str()
        ),
        (JOB, "fr", "fr.4")
    );
    assert_eq!(ffi_audio_language_download(JOB.into()), None);
    let titles = setup.worker.download_presentations().items;
    assert!(
        titles
            .iter()
            .any(|p| p.job_id == FRENCH_JOB && p.display_title == "Dubbed video")
    );

    // Retry once the source serves it: the language joins the item, nothing else changes.
    fixture.french_status.store(200, Ordering::Relaxed);
    let control = FfiDownloadControlService::open(setup.database.clone()).unwrap();
    let retried = control.retry(FRENCH_JOB.into());
    assert!(retried.updated && retried.error.is_none(), "{retried:?}");
    let result = setup.worker.execute_job(FRENCH_JOB.into(), 20_000, 1);
    assert!(result.completed && result.error.is_none(), "{result:?}");

    assert_eq!(
        asset_ids(&setup.library),
        ["audio", "audio:en:en.4", "audio:fr:fr.4", "video"]
    );
    assert_eq!(std::fs::read(french_file(&setup.root)).unwrap(), BODY);
    assert_eq!(
        state_of(&setup.library, FRENCH_JOB).unwrap().state,
        DownloadState::Completed
    );
    assert!(setup.library.staged_job_ids().unwrap().is_empty());
    let playback = FfiLibraryPlaybackService::open(setup.database.clone())
        .unwrap()
        .library_playback_assets();
    let tracks: Vec<_> = playback.assets[0]
        .extra_audio_tracks
        .iter()
        .map(|track| track.track_id.as_str())
        .collect();
    assert_eq!(tracks, ["en.4", "fr.4"]);
    // The name planned for the language survived its failure and retry.
    let names: Vec<_> = playback.assets[0]
        .extra_audio_tracks
        .iter()
        .map(|track| track.display_name.as_deref())
        .collect();
    assert_eq!(names, [Some("English"), Some("French")]);
    assert_eq!(playback.assets[0].audio_language.as_deref(), Some("ko"));
    assert_eq!(
        playback.assets[0].audio_display_name.as_deref(),
        Some("Korean")
    );
}

#[test]
fn a_language_that_fails_for_now_waits_and_retries_on_its_own() {
    let fixture = serve(503);
    let setup = queue_dubbed_download(&fixture);

    let result = setup.worker.execute_job(JOB.into(), 10_000, 1);
    assert!(result.completed, "{result:?}");
    assert_eq!(
        asset_ids(&setup.library),
        ["audio", "audio:en:en.4", "video"]
    );

    let french = state_of(&setup.library, FRENCH_JOB).unwrap();
    assert_eq!(french.state, DownloadState::RetryWait);
    let retry_at = french
        .retry_at_epoch_ms
        .expect("a waiting download has a retry time");
    assert!(retry_at > 10_000);

    // Not before its time.
    let early = setup.worker.execute_job(FRENCH_JOB.into(), 10_000, 1);
    assert!(!early.executed, "{early:?}");

    fixture.french_status.store(200, Ordering::Relaxed);
    let result = setup.worker.execute_job(FRENCH_JOB.into(), retry_at, 1);
    assert!(result.completed && result.error.is_none(), "{result:?}");
    assert_eq!(
        asset_ids(&setup.library),
        ["audio", "audio:en:en.4", "audio:fr:fr.4", "video"]
    );
}

#[test]
fn removing_the_video_drops_its_failed_language_download() {
    let fixture = serve(404);
    let setup = queue_dubbed_download(&fixture);
    assert!(setup.worker.execute_job(JOB.into(), 10_000, 1).completed);
    assert!(state_of(&setup.library, FRENCH_JOB).is_some());

    let removed = FfiLibraryRemoveService::open(setup.database.clone())
        .unwrap()
        .remove_library_item(setup.root.to_string_lossy().into_owned(), JOB.into(), true);
    assert!(removed.removed, "{removed:?}");

    assert!(state_of(&setup.library, FRENCH_JOB).is_none());
    assert!(state_of(&setup.library, JOB).is_none());
    let titles = setup.worker.download_presentations().items;
    assert!(titles.iter().all(|p| p.job_id != FRENCH_JOB));
}

#[test]
fn a_language_download_fails_for_good_when_its_video_is_gone() {
    let fixture = serve(404);
    let setup = queue_dubbed_download(&fixture);
    assert!(setup.worker.execute_job(JOB.into(), 10_000, 1).completed);
    // Remove the item behind the download's back, leaving the language download queued.
    fixture.french_status.store(200, Ordering::Relaxed);
    let control = FfiDownloadControlService::open(setup.database.clone()).unwrap();
    assert!(control.retry(FRENCH_JOB.into()).updated);
    offline_yt_core::delete_library_item_owned_assets(&setup.library, &setup.root, JOB).unwrap();

    let result = setup.worker.execute_job(FRENCH_JOB.into(), 20_000, 1);
    assert!(result.failed && !result.completed, "{result:?}");
    let french = state_of(&setup.library, FRENCH_JOB).unwrap();
    assert_eq!(french.state, DownloadState::Failed);
    let error = french.last_error.unwrap();
    assert_eq!(error.kind, ErrorKind::MissingAsset);
    assert!(!error.retryable);
    assert!(!french_file(&setup.root).exists());
    assert!(setup.library.get(JOB).unwrap().is_none());
}

#[test]
fn a_failed_video_still_fails_the_whole_download() {
    // The same server rule, but now the required video is the file that fails.
    let fixture = serve(404);
    let setup = queue_dubbed_download(&fixture);
    let store = DurableDownloadWorkStore::open(&setup.database).unwrap();
    let mut work = store.load_one(JOB).unwrap().unwrap();
    work.plan.assets[0].url = format!("{}/fr.4-video.mp4", fixture.address);
    store.save(&work).unwrap();

    let result = setup.worker.execute_job(JOB.into(), 10_000, 1);
    assert!(result.failed && !result.completed, "{result:?}");
    assert!(setup.library.get(JOB).unwrap().is_none());
    assert!(state_of(&setup.library, FRENCH_JOB).is_none());
}

fn remove_language(setup: &Setup, track_id: &str) -> offline_yt_core::FfiLibraryRemoveResult {
    FfiLibraryRemoveService::open(setup.database.clone())
        .unwrap()
        .remove_audio_language(
            setup.root.to_string_lossy().into_owned(),
            JOB.into(),
            track_id.into(),
            true,
        )
}

/// The transfer partial and resume sidecar a download of the French file would leave.
fn french_leftovers(root: &Path) -> [PathBuf; 2] {
    let directory = root.join("items").join(JOB).join("audio");
    [
        directory.join(".fr.4.m4a.partial"),
        directory.join(".fr.4.m4a.partial.resume.json"),
    ]
}

fn write_all(paths: &[PathBuf]) {
    for path in paths {
        std::fs::create_dir_all(path.parent().unwrap()).unwrap();
        std::fs::write(path, b"left over").unwrap();
    }
}

fn downloaded(french_status: u16) -> (Fixture, Setup) {
    let fixture = serve(french_status);
    let setup = queue_dubbed_download(&fixture);
    assert!(setup.worker.execute_job(JOB.into(), 10_000, 1).completed);
    (fixture, setup)
}

#[test]
fn removing_a_language_deletes_its_files_and_row_and_keeps_the_rest_playable() {
    let (_fixture, setup) = downloaded(200);
    write_all(&french_leftovers(&setup.root));

    let removed = remove_language(&setup, "fr.4");
    assert!(removed.removed, "{removed:?}");

    assert_eq!(
        asset_ids(&setup.library),
        ["audio", "audio:en:en.4", "video"]
    );
    assert!(!french_file(&setup.root).exists());
    assert!(french_leftovers(&setup.root).iter().all(|p| !p.exists()));
    setup
        .library
        .validate_item_assets(&setup.root, JOB)
        .unwrap();
    let playback = FfiLibraryPlaybackService::open(setup.database.clone())
        .unwrap()
        .library_playback_assets();
    assert!(playback.assets[0].playable);
    assert_eq!(playback.assets[0].extra_audio_tracks.len(), 1);

    let again = remove_language(&setup, "fr.4");
    assert_eq!(
        again.error_message.as_deref(),
        Some("Audio language was not found")
    );
}

#[test]
fn removing_a_failed_language_discards_its_download_and_partial() {
    let (_fixture, setup) = downloaded(404);
    write_all(&french_leftovers(&setup.root));

    let removed = remove_language(&setup, "fr.4");
    assert!(removed.removed, "{removed:?}");

    assert!(state_of(&setup.library, FRENCH_JOB).is_none());
    assert!(french_leftovers(&setup.root).iter().all(|p| !p.exists()));
    assert!(state_of(&setup.library, JOB).is_some());
    assert_eq!(
        asset_ids(&setup.library),
        ["audio", "audio:en:en.4", "video"]
    );
}

#[test]
fn a_language_that_is_downloading_is_not_removed() {
    let (_fixture, setup) = downloaded(404);
    write_all(&french_leftovers(&setup.root));
    let mut running = state_of(&setup.library, FRENCH_JOB).unwrap();
    running.state = DownloadState::Downloading;
    setup.library.save_download_snapshot(&running).unwrap();

    let refused = remove_language(&setup, "fr.4");
    assert!(!refused.removed, "{refused:?}");
    assert_eq!(state_of(&setup.library, FRENCH_JOB), Some(running));
    assert!(french_leftovers(&setup.root).iter().all(|p| p.exists()));
}

#[test]
fn the_original_unknown_targets_and_unconfirmed_requests_delete_nothing() {
    let (_fixture, setup) = downloaded(200);
    // The original by asset id and by track id, other assets, and an unknown track.
    for (track_id, message) in [
        ("audio", "the original audio cannot be removed"),
        ("ko.2", "the original audio cannot be removed"),
        ("video", "Audio language was not found"),
        ("de.4", "Audio language was not found"),
    ] {
        let refused = remove_language(&setup, track_id);
        assert!(!refused.removed, "{track_id}");
        assert_eq!(refused.error_message.as_deref(), Some(message));
    }
    let service = FfiLibraryRemoveService::open(setup.database.clone()).unwrap();
    let root = setup.root.to_string_lossy().into_owned();
    let unconfirmed = service.remove_audio_language(root.clone(), JOB.into(), "fr.4".into(), false);
    assert!(unconfirmed.error_message.unwrap().contains("confirmation"));
    let unknown = service.remove_audio_language(root, "missing".into(), "fr.4".into(), true);
    assert_eq!(
        unknown.error_message.as_deref(),
        Some("Library item was not found")
    );
    let error = offline_yt_core::delete_library_item_audio_language(
        &setup.library,
        &setup.root,
        JOB,
        "de.4",
    )
    .unwrap_err();
    assert_eq!(error.kind, ErrorKind::MissingAsset);
    assert!(!error.retryable);

    assert_eq!(
        asset_ids(&setup.library),
        ["audio", "audio:en:en.4", "audio:fr:fr.4", "video"]
    );
    setup
        .library
        .validate_item_assets(&setup.root, JOB)
        .unwrap();
}

#[test]
fn a_language_path_outside_its_item_or_shared_with_another_asset_is_refused() {
    let (_fixture, setup) = downloaded(200);
    let outside = setup.root.join("items/other/fr.4.m4a");
    write_all(std::slice::from_ref(&outside));
    let original = setup.root.join("items").join(JOB).join("audio.m4a");

    for path in [
        "items/other/fr.4.m4a".to_owned(),
        format!("items/{JOB}/../other/fr.4.m4a"),
        outside.to_string_lossy().into_owned(),
        format!("items/{JOB}/audio.m4a"),
    ] {
        rusqlite::Connection::open(&setup.database)
            .unwrap()
            .execute(
                "UPDATE assets SET relative_path=?1 WHERE asset_id='audio:fr:fr.4'",
                [&path],
            )
            .unwrap();
        let refused = remove_language(&setup, "fr.4");
        assert!(!refused.removed, "{path}: {refused:?}");
        assert!(outside.exists() && original.exists() && french_file(&setup.root).exists());
        assert_eq!(asset_ids(&setup.library).len(), 4);
    }
}

#[cfg(unix)]
#[test]
fn a_language_folder_replaced_by_a_link_is_refused() {
    let (_fixture, setup) = downloaded(404);
    let outside = tempfile::tempdir().unwrap();
    let victim = outside.path().join(".fr.4.m4a.partial");
    std::fs::write(&victim, b"not ours").unwrap();
    let audio = setup.root.join("items").join(JOB).join("audio");
    std::fs::remove_dir_all(&audio).unwrap();
    std::os::unix::fs::symlink(outside.path(), &audio).unwrap();

    let refused = remove_language(&setup, "fr.4");
    assert!(!refused.removed, "{refused:?}");
    assert!(victim.exists());
    assert!(state_of(&setup.library, FRENCH_JOB).is_some());
}
