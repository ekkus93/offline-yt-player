//! ADR 0008 across restarts, on a real database file: the chosen language survives a
//! reopen, and a download cut off by the death of its process resumes and completes
//! without duplicate rows or orphan files. Runs against a local server.
//!
//! Process death is real: the test starts this test binary again to run the worker, and
//! kills that process partway through a file.

use offline_yt_core::{
    AudioTrackLabel, Compatibility, DownloadPlan, DownloadPlanAsset, DownloadState,
    DurableDownloadWorkItem, DurableDownloadWorkStore, FfiDownloadWorkerService,
    FfiLibraryPlaybackAsset, FfiLibraryPlaybackService, FfiStartupReconciliationService,
    LibraryStore, MediaKind, QualityChoice, SourceIdentity, ffi_save_selected_audio_track,
};
use std::io::{BufRead, BufReader, Write};
use std::net::{TcpListener, TcpStream};
use std::path::{Path, PathBuf};
use std::process::{Command, Stdio};
use std::sync::Arc;
use std::sync::atomic::{AtomicBool, Ordering};
use std::thread;
use std::time::{Duration, Instant};

const ITEM: &str = "dubbed";
const FRENCH_JOB: &str = "audio:fr:fr.4@dubbed";
const CHILD_DATABASE: &str = "LIFECYCLE_CHILD_DATABASE";
const CHILD_JOB: &str = "LIFECYCLE_CHILD_JOB";

fn body(path: &str) -> Vec<u8> {
    format!("fixture media for {path}, long enough to be cut in half").into_bytes()
}

struct Server {
    address: String,
    /// While set, a French file stops after half of it and the connection stays open.
    stall_french: Arc<AtomicBool>,
}

fn serve() -> Server {
    let listener = TcpListener::bind("127.0.0.1:0").unwrap();
    let address = format!("http://{}", listener.local_addr().unwrap());
    let stall_french = Arc::new(AtomicBool::new(false));
    let stall = Arc::clone(&stall_french);
    thread::spawn(move || {
        for stream in listener.incoming() {
            let stall = Arc::clone(&stall);
            thread::spawn(move || answer(stream.unwrap(), &stall));
        }
    });
    Server {
        address,
        stall_french,
    }
}

fn answer(mut stream: TcpStream, stall_french: &AtomicBool) {
    let mut reader = BufReader::new(stream.try_clone().unwrap());
    let mut request = String::new();
    reader.read_line(&mut request).unwrap();
    let mut line = String::new();
    while reader.read_line(&mut line).unwrap() > 2 {
        line.clear();
    }
    let path = request.split_whitespace().nth(1).unwrap();
    let body = body(path);
    let stall = path.contains("fr.4") && stall_french.load(Ordering::SeqCst);
    let sent = if stall { body.len() / 2 } else { body.len() };
    let head = format!(
        "HTTP/1.1 200 OK\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
        body.len()
    );
    // A killed client closes the socket; that is expected here.
    let _ = stream
        .write_all(head.as_bytes())
        .and_then(|()| stream.write_all(&body[..sent]));
    if stall {
        thread::sleep(Duration::from_secs(60));
    }
}

fn asset(server: &Server, asset_id: &str, kind: MediaKind, file: &str) -> DownloadPlanAsset {
    let label = |language: &str, track_id: &str, display_name: &str| AudioTrackLabel {
        language: language.into(),
        track_id: track_id.into(),
        display_name: display_name.into(),
        auto_generated: false,
    };
    DownloadPlanAsset {
        stream_identity: None,
        audio_label: match asset_id {
            "audio" => Some(label("ko", "ko.2", "Korean")),
            "audio:fr:fr.4" => Some(label("fr", "fr.4", "French")),
            _ => None,
        },
        asset_id: asset_id.into(),
        kind,
        url: format!("{}/{file}", server.address),
        relative_path: format!("items/{ITEM}/{file}"),
        expected_bytes: Some(body(&format!("/{file}")).len() as u64),
        expected_sha256: None,
        mime_type: None,
    }
}

struct Library {
    directory: tempfile::TempDir,
}

impl Library {
    fn new() -> Self {
        Self {
            directory: tempfile::tempdir().unwrap(),
        }
    }

    fn root(&self) -> &Path {
        self.directory.path()
    }

    fn database_path(&self) -> PathBuf {
        self.root().join("library.sqlite3")
    }

    fn database(&self) -> String {
        self.database_path().to_string_lossy().into_owned()
    }

    /// Every store and service is opened anew, as after an app restart.
    fn store(&self) -> LibraryStore {
        LibraryStore::open(self.database_path()).unwrap()
    }

    fn enqueue(&self, job_id: &str, assets: Vec<DownloadPlanAsset>) {
        drop(self.store());
        let work = DurableDownloadWorkItem {
            job_id: job_id.into(),
            created_at_epoch_ms: 1_000,
            plan: DownloadPlan {
                source: SourceIdentity::new("fixture", ITEM),
                title: "Dubbed video".into(),
                duration_ms: Some(60_000),
                quality: QualityChoice {
                    choice_id: "fixture".into(),
                    label: "720p".into(),
                    estimated_bytes: None,
                    video_height: Some(720),
                    audio_only: false,
                    compatibility: Compatibility::Preferred,
                },
                assets,
            },
        };
        assert!(
            DurableDownloadWorkStore::open(self.database_path())
                .unwrap()
                .enqueue_if_absent(&work)
                .unwrap()
        );
    }

    fn run(&self, job_id: &str) {
        let result = FfiDownloadWorkerService::open(self.database())
            .unwrap()
            .execute_job(job_id.into(), 10_000, 1);
        assert!(result.completed && result.error.is_none(), "{result:?}");
    }

    /// Runs the worker in another process and kills it once `partial` has bytes.
    fn run_and_die(&self, job_id: &str, partial: &Path) {
        let mut child = Command::new(std::env::current_exe().unwrap())
            .args([
                "--exact",
                "worker_process_for_the_process_death_tests",
                "--nocapture",
            ])
            .env(CHILD_DATABASE, self.database())
            .env(CHILD_JOB, job_id)
            .stdout(Stdio::null())
            .spawn()
            .unwrap();
        let deadline = Instant::now() + Duration::from_secs(30);
        while std::fs::metadata(partial).map_or(true, |file| file.len() == 0) {
            let exited = child.try_wait().unwrap();
            if exited.is_some() || Instant::now() > deadline {
                let _ = child.kill();
                panic!("the worker process wrote no partial: {exited:?}");
            }
            thread::sleep(Duration::from_millis(10));
        }
        child.kill().unwrap();
        child.wait().unwrap();
    }

    fn state(&self, job_id: &str) -> Option<DownloadState> {
        self.store()
            .load_download_snapshots()
            .unwrap()
            .into_iter()
            .find(|snapshot| snapshot.job_id == job_id)
            .map(|snapshot| snapshot.state)
    }

    fn playback(&self) -> Vec<FfiLibraryPlaybackAsset> {
        let result = FfiLibraryPlaybackService::open(self.database())
            .unwrap()
            .library_playback_assets();
        assert_eq!(result.error_message, None);
        result.assets
    }

    fn reconcile(&self) {
        let result = FfiStartupReconciliationService::open(self.database())
            .unwrap()
            .startup_reconcile();
        assert_eq!(result.error, None);
        assert_eq!(result.jobs_requeued, 1);
        assert_eq!(result.asset_mismatches_reported, 0);
        assert_eq!(result.orphaned_staged_jobs_recovered, 0);
    }

    /// The finished item: one row for each asset, exactly its files, nothing staged.
    fn assert_complete(&self) {
        let store = self.store();
        let item = store.get(ITEM).unwrap().unwrap();
        let ids: Vec<_> = item.assets.iter().map(|a| a.asset_id.as_str()).collect();
        assert_eq!(ids, ["audio", "audio:fr:fr.4", "video"]);
        store.validate_item_assets(self.root(), ITEM).unwrap();
        assert!(store.staged_job_ids().unwrap().is_empty());
        assert_eq!(
            files_under(&self.root().join("items")),
            [
                "dubbed/audio.m4a",
                "dubbed/audio/fr.4.m4a",
                "dubbed/video.mp4"
            ]
        );
        for (file, path) in [
            ("audio.m4a", "/audio.m4a"),
            ("audio/fr.4.m4a", "/audio/fr.4.m4a"),
        ] {
            let stored = std::fs::read(self.root().join("items/dubbed").join(file)).unwrap();
            assert_eq!(stored, body(path));
        }
        let playback = self.playback();
        assert_eq!(playback.len(), 1);
        assert_eq!(playback[0].extra_audio_tracks.len(), 1);
    }
}

fn files_under(directory: &Path) -> Vec<String> {
    fn walk(base: &Path, directory: &Path, found: &mut Vec<String>) {
        for entry in std::fs::read_dir(directory).unwrap() {
            let path = entry.unwrap().path();
            if path.is_dir() {
                walk(base, &path, found);
            } else {
                let relative = path.strip_prefix(base).unwrap();
                found.push(relative.to_string_lossy().into_owned());
            }
        }
    }
    let mut found = Vec::new();
    walk(directory, directory, &mut found);
    found.sort();
    found
}

fn video_and_original(server: &Server) -> Vec<DownloadPlanAsset> {
    vec![
        asset(server, "video", MediaKind::Video, "video.mp4"),
        asset(server, "audio", MediaKind::Audio, "audio.m4a"),
    ]
}

fn french(server: &Server) -> DownloadPlanAsset {
    asset(server, "audio:fr:fr.4", MediaKind::Audio, "audio/fr.4.m4a")
}

/// Not a test of its own: the body of the process that `run_and_die` kills.
#[test]
fn worker_process_for_the_process_death_tests() {
    let (Ok(database), Ok(job_id)) = (std::env::var(CHILD_DATABASE), std::env::var(CHILD_JOB))
    else {
        return;
    };
    FfiDownloadWorkerService::open(database)
        .unwrap()
        .execute_job(job_id, 10_000, 1);
}

#[test]
fn the_chosen_language_survives_reopening_the_database() {
    let server = serve();
    let library = Library::new();
    let mut assets = video_and_original(&server);
    assets.push(french(&server));
    library.enqueue(ITEM, assets);
    library.run(ITEM);

    let saved = ffi_save_selected_audio_track(library.database(), ITEM.into(), Some("fr.4".into()));
    assert!(saved.saved, "{saved:?}");

    // Nothing from before is still open; the path is all that carries over.
    assert_eq!(
        library.playback()[0].selected_audio_track_id.as_deref(),
        Some("fr.4")
    );

    let saved = ffi_save_selected_audio_track(library.database(), ITEM.into(), None);
    assert!(saved.saved, "{saved:?}");
    assert_eq!(library.playback()[0].selected_audio_track_id, None);
}

#[test]
fn a_video_download_that_dies_in_its_extra_language_completes_after_restart() {
    let server = serve();
    let library = Library::new();
    let mut assets = video_and_original(&server);
    assets.push(french(&server));
    library.enqueue(ITEM, assets);
    server.stall_french.store(true, Ordering::SeqCst);
    let partial = library.root().join("items/dubbed/audio/.fr.4.m4a.partial");

    library.run_and_die(ITEM, &partial);

    // What the dead process left: a running job, no item yet, and half a file.
    assert_eq!(library.state(ITEM), Some(DownloadState::Downloading));
    assert!(library.playback().is_empty());
    library.reconcile();
    assert_eq!(library.state(ITEM), Some(DownloadState::Queued));
    assert!(partial.exists(), "kept while its download can still run");

    server.stall_french.store(false, Ordering::SeqCst);
    library.run(ITEM);

    assert_eq!(library.state(ITEM), Some(DownloadState::Completed));
    library.assert_complete();
}

#[test]
fn an_added_language_that_dies_partway_completes_after_restart() {
    let server = serve();
    let library = Library::new();
    library.enqueue(ITEM, video_and_original(&server));
    library.run(ITEM);
    library.enqueue(FRENCH_JOB, vec![french(&server)]);
    server.stall_french.store(true, Ordering::SeqCst);
    let partial = library.root().join("items/dubbed/audio/.fr.4.m4a.partial");

    library.run_and_die(FRENCH_JOB, &partial);

    // The video still plays with its original; the unfinished language is not offered.
    assert_eq!(library.state(FRENCH_JOB), Some(DownloadState::Downloading));
    let playback = library.playback();
    assert!(playback[0].playable);
    assert!(playback[0].extra_audio_tracks.is_empty());
    library.reconcile();
    assert_eq!(library.state(FRENCH_JOB), Some(DownloadState::Queued));

    server.stall_french.store(false, Ordering::SeqCst);
    library.run(FRENCH_JOB);

    assert_eq!(library.state(FRENCH_JOB), Some(DownloadState::Completed));
    library.assert_complete();
}
