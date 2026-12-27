//! ADR 0008: removing a video cleans up its audio language downloads at once, whatever
//! state they are in, without waiting for the startup cleanup. Runs against a local server.

use offline_yt_core::{
    AudioTrackLabel, Compatibility, DownloadPlan, DownloadPlanAsset, DownloadState,
    DurableDownloadWorkItem, DurableDownloadWorkStore, FfiDownloadControlService,
    FfiDownloadWorkerService, FfiLibraryRemoveService, LibraryStore, MediaKind, QualityChoice,
    SourceIdentity, reconcile_startup_with_library_root,
};
use std::io::{BufRead, BufReader, Write};
use std::net::{TcpListener, TcpStream};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU8, Ordering};
use std::sync::{Arc, mpsc};
use std::thread;
use std::time::{Duration, Instant};

const BODY: &[u8] = b"audio language removal fixture body";

/// What the server does with a request for a French file.
const SERVE: u8 = 0;
/// Refuse it for good.
const REFUSE: u8 = 1;
/// Declare the whole body, send half and close.
const CUT: u8 = 2;
/// Send half, then a byte every half second, and never the last one.
const TRICKLE: u8 = 3;

struct Server {
    address: String,
    french: Arc<AtomicU8>,
}

fn serve() -> Server {
    let listener = TcpListener::bind("127.0.0.1:0").unwrap();
    let address = format!("http://{}", listener.local_addr().unwrap());
    let french = Arc::new(AtomicU8::new(SERVE));
    let mode = Arc::clone(&french);
    thread::spawn(move || {
        for stream in listener.incoming() {
            let mode = Arc::clone(&mode);
            thread::spawn(move || answer(stream.unwrap(), &mode));
        }
    });
    Server { address, french }
}

fn answer(mut stream: TcpStream, mode: &AtomicU8) {
    let mut reader = BufReader::new(stream.try_clone().unwrap());
    let mut request = String::new();
    reader.read_line(&mut request).unwrap();
    let mut line = String::new();
    while reader.read_line(&mut line).unwrap() > 2 {
        line.clear();
    }
    let mode = if request.contains("fr.4") {
        mode.load(Ordering::SeqCst)
    } else {
        SERVE
    };
    let head = |length: usize| {
        format!("HTTP/1.1 200 OK\r\nContent-Length: {length}\r\nConnection: close\r\n\r\n")
    };
    // A client that stops early closes the socket; that is expected here.
    let _ = match mode {
        REFUSE => stream
            .write_all(b"HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"),
        CUT => stream
            .write_all(head(BODY.len()).as_bytes())
            .and_then(|()| stream.write_all(&BODY[..BODY.len() / 2])),
        TRICKLE => stream
            .write_all(head(BODY.len()).as_bytes())
            .and_then(|()| stream.write_all(&BODY[..BODY.len() / 2]))
            .and_then(|()| {
                // About eight seconds of body, and the last byte never comes.
                for byte in &BODY[BODY.len() / 2..BODY.len() - 1] {
                    thread::sleep(Duration::from_millis(500));
                    stream.write_all(std::slice::from_ref(byte))?;
                }
                thread::sleep(Duration::from_secs(10));
                Ok(())
            }),
        _ => stream
            .write_all(head(BODY.len()).as_bytes())
            .and_then(|()| stream.write_all(BODY)),
    };
}

fn asset(
    server: &Server,
    job: &str,
    asset_id: &str,
    kind: MediaKind,
    file: &str,
) -> DownloadPlanAsset {
    DownloadPlanAsset {
        stream_identity: None,
        audio_label: asset_id.contains("fr.4").then(|| AudioTrackLabel {
            language: "fr".into(),
            track_id: "fr.4".into(),
            display_name: "French".into(),
            auto_generated: false,
        }),
        asset_id: asset_id.into(),
        kind,
        url: format!("{}/{job}/{file}", server.address),
        relative_path: format!("items/{job}/{file}"),
        expected_bytes: Some(BODY.len() as u64),
        expected_sha256: None,
        mime_type: None,
    }
}

struct Setup {
    directory: tempfile::TempDir,
    database: String,
    library: LibraryStore,
    worker: Arc<FfiDownloadWorkerService>,
}

impl Setup {
    fn new() -> Self {
        let directory = tempfile::tempdir().unwrap();
        let path = directory.path().join("library.sqlite3");
        let database = path.to_string_lossy().into_owned();
        Self {
            library: LibraryStore::open(&path).unwrap(),
            worker: FfiDownloadWorkerService::open(database.clone()).unwrap(),
            database,
            directory,
        }
    }

    fn root(&self) -> &Path {
        self.directory.path()
    }

    /// Downloads a video with its original audio while French is refused, which leaves
    /// the item in the Library and French as a failed download of its own.
    fn download_without_french(&self, server: &Server, job: &str) {
        server.french.store(REFUSE, Ordering::SeqCst);
        let work = DurableDownloadWorkItem {
            job_id: job.into(),
            created_at_epoch_ms: 1_000,
            plan: DownloadPlan {
                source: SourceIdentity::new("fixture", job),
                title: job.into(),
                duration_ms: None,
                quality: QualityChoice {
                    choice_id: "fixture".into(),
                    label: "720p".into(),
                    estimated_bytes: Some(3 * BODY.len() as u64),
                    video_height: Some(720),
                    audio_only: false,
                    compatibility: Compatibility::Preferred,
                },
                assets: vec![
                    asset(server, job, "video", MediaKind::Video, "video.mp4"),
                    asset(server, job, "audio", MediaKind::Audio, "audio.m4a"),
                    asset(
                        server,
                        job,
                        "audio:fr:fr.4",
                        MediaKind::Audio,
                        "audio/fr.4.m4a",
                    ),
                ],
            },
        };
        DurableDownloadWorkStore::open(&self.database)
            .unwrap()
            .enqueue_if_absent(&work)
            .unwrap();
        assert!(self.worker.execute_job(job.into(), 10_000, 1).completed);
        assert_eq!(self.state(&french_job(job)), Some(DownloadState::Failed));
    }

    fn control(&self) -> Arc<FfiDownloadControlService> {
        FfiDownloadControlService::open(self.database.clone()).unwrap()
    }

    fn remove(&self, job: &str) {
        let removed = FfiLibraryRemoveService::open(self.database.clone())
            .unwrap()
            .remove_library_item(self.root().to_string_lossy().into_owned(), job.into(), true);
        assert!(removed.removed, "{removed:?}");
    }

    fn state(&self, job_id: &str) -> Option<DownloadState> {
        self.library
            .load_download_snapshots()
            .unwrap()
            .into_iter()
            .find(|snapshot| snapshot.job_id == job_id)
            .map(|snapshot| snapshot.state)
    }

    fn assert_nothing_left_of(&self, job: &str) {
        assert!(self.library.get(job).unwrap().is_none());
        assert_eq!(self.state(job), None);
        assert_eq!(self.state(&french_job(job)), None);
        assert_eq!(files_under(&self.root().join("items").join(job)), [""; 0]);
        assert!(
            DurableDownloadWorkStore::open(&self.database)
                .unwrap()
                .load_one(&french_job(job))
                .unwrap()
                .is_none()
        );
        assert!(self.library.staged_job_ids().unwrap().is_empty());
    }
}

fn french_job(job: &str) -> String {
    format!("audio:fr:fr.4@{job}")
}

fn partial(root: &Path, job: &str) -> PathBuf {
    root.join("items").join(job).join("audio/.fr.4.m4a.partial")
}

fn sidecar(root: &Path, job: &str) -> PathBuf {
    root.join("items")
        .join(job)
        .join("audio/.fr.4.m4a.partial.resume.json")
}

/// File names below `directory`, relative to it and sorted.
fn files_under(directory: &Path) -> Vec<String> {
    fn walk(base: &Path, directory: &Path, found: &mut Vec<String>) {
        let Ok(entries) = std::fs::read_dir(directory) else {
            return;
        };
        for entry in entries {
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

#[test]
fn removing_a_video_while_its_language_is_queued_deletes_the_partial_at_once() {
    let server = serve();
    let setup = Setup::new();
    setup.download_without_french(&server, "one");
    assert!(setup.control().retry(french_job("one")).updated);
    assert_eq!(setup.state(&french_job("one")), Some(DownloadState::Queued));
    std::fs::create_dir_all(partial(setup.root(), "one").parent().unwrap()).unwrap();
    std::fs::write(partial(setup.root(), "one"), b"half").unwrap();
    std::fs::write(sidecar(setup.root(), "one"), b"{}").unwrap();

    setup.remove("one");

    setup.assert_nothing_left_of("one");
}

#[test]
fn removing_a_video_while_its_language_is_part_downloaded_deletes_the_partial_at_once() {
    for pause in [false, true] {
        let server = serve();
        let setup = Setup::new();
        setup.download_without_french(&server, "one");
        server.french.store(CUT, Ordering::SeqCst);
        assert!(setup.control().retry(french_job("one")).updated);
        let cut = setup.worker.execute_job(french_job("one"), 20_000, 1);
        assert!(cut.retry_wait, "{cut:?}");
        assert!(partial(setup.root(), "one").exists(), "a real partial");
        if pause {
            assert!(setup.control().pause(french_job("one")).updated);
        }

        setup.remove("one");

        setup.assert_nothing_left_of("one");
    }
}

#[test]
fn removing_a_video_stops_its_running_language_download_and_deletes_the_partial() {
    let server = serve();
    let setup = Setup::new();
    setup.download_without_french(&server, "one");
    server.french.store(TRICKLE, Ordering::SeqCst);
    assert!(setup.control().retry(french_job("one")).updated);
    let worker = Arc::clone(&setup.worker);
    let (finished, result) = mpsc::channel();
    let running = thread::spawn(move || {
        finished
            .send(worker.execute_job(french_job("one"), 20_000, 1))
            .unwrap();
    });
    let deadline = Instant::now() + Duration::from_secs(20);
    while std::fs::metadata(partial(setup.root(), "one")).map_or(true, |file| file.len() == 0) {
        assert!(
            Instant::now() < deadline,
            "the transfer never wrote a partial"
        );
        thread::sleep(Duration::from_millis(10));
    }
    assert_eq!(
        setup.state(&french_job("one")),
        Some(DownloadState::Downloading)
    );

    setup.remove("one");
    // At once: the files are gone before the transfer has noticed anything.
    assert!(!partial(setup.root(), "one").exists());
    assert_eq!(setup.state(&french_job("one")), None);

    // The worker stops at the next byte, long before the server gives up.
    let result = result.recv_timeout(Duration::from_secs(5)).unwrap();
    running.join().unwrap();
    assert!(!result.completed && !result.retry_wait, "{result:?}");
    setup.assert_nothing_left_of("one");
}

#[test]
fn removing_a_video_leaves_other_videos_and_their_language_downloads_alone() {
    let server = serve();
    let setup = Setup::new();
    for job in ["one", "two"] {
        setup.download_without_french(&server, job);
        server.french.store(CUT, Ordering::SeqCst);
        assert!(setup.control().retry(french_job(job)).updated);
        assert!(
            setup
                .worker
                .execute_job(french_job(job), 20_000, 1)
                .retry_wait
        );
    }
    let kept = files_under(&setup.root().join("items/two"));
    assert!(
        kept.contains(&"audio/.fr.4.m4a.partial".to_owned()),
        "{kept:?}"
    );

    setup.remove("one");

    setup.assert_nothing_left_of("one");
    assert_eq!(files_under(&setup.root().join("items/two")), kept);
    assert_eq!(
        setup.state(&french_job("two")),
        Some(DownloadState::RetryWait)
    );
    setup
        .library
        .validate_item_assets(setup.root(), "two")
        .unwrap();
    assert_eq!(
        std::fs::read(setup.root().join("items/two/audio.m4a")).unwrap(),
        BODY
    );
    // The startup cleanup still keeps what the remaining download can resume from.
    let report = reconcile_startup_with_library_root(&setup.library, setup.root()).unwrap();
    assert_eq!(report.orphaned_partial_files_removed, 0);
    assert_eq!(files_under(&setup.root().join("items/two")), kept);

    // And that download still completes.
    server.french.store(SERVE, Ordering::SeqCst);
    let done = setup.worker.execute_job(french_job("two"), u64::MAX, 1);
    assert!(done.completed, "{done:?}");
}
