//! The thumbnail a download keeps for its Downloads and Library rows: fetched first, never
//! counted as progress and never a reason to fail. Runs against a local HTTP server.

use offline_yt_core::{
    Compatibility, DownloadPlan, DownloadPlanAsset, DownloadState, DurableDownloadSnapshot,
    DurableDownloadWorkItem, DurableDownloadWorkStore, FfiCoreService, FfiDownloadWorkerService,
    LibraryStore, MediaKind, QualityChoice, SourceIdentity, reconcile_startup_with_library_root,
};
use std::path::PathBuf;
use std::sync::Arc;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::thread;
use tiny_http::{Response, Server};

const JOB: &str = "arty";
const ART: &str = "items/arty/thumbnails/thumbnail.jpg";
const VIDEO: &[u8] = b"video bytes of the artwork fixture";
const IMAGE: &[u8] = b"image bytes";

/// Serves `VIDEO`, and answers the thumbnail with `art_status` and `art`.
fn serve(art_status: u16, art: Vec<u8>) -> (String, Arc<AtomicUsize>) {
    let server = Server::http("127.0.0.1:0").unwrap();
    let address = format!("http://{}", server.server_addr());
    let art_requests = Arc::new(AtomicUsize::new(0));
    let seen = Arc::clone(&art_requests);
    thread::spawn(move || {
        for request in server.incoming_requests() {
            let _ = if request.url().ends_with("art.jpg") {
                seen.fetch_add(1, Ordering::SeqCst);
                request.respond(Response::from_data(art.clone()).with_status_code(art_status))
            } else {
                request.respond(Response::from_data(VIDEO.to_vec()))
            };
        }
    });
    (address, art_requests)
}

struct Setup {
    dir: tempfile::TempDir,
    database: String,
    library: LibraryStore,
}

impl Setup {
    fn queued(address: &str) -> Self {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("library.sqlite3");
        let asset =
            |asset_id: &str, kind, file: &str, relative_path: &str, bytes| DownloadPlanAsset {
                stream_identity: None,
                audio_label: None,
                asset_id: asset_id.into(),
                kind,
                url: format!("{address}/{file}"),
                relative_path: relative_path.into(),
                expected_bytes: bytes,
                expected_sha256: None,
                mime_type: None,
            };
        let work = DurableDownloadWorkItem {
            job_id: JOB.into(),
            created_at_epoch_ms: 1_000,
            plan: DownloadPlan {
                source: SourceIdentity::new("fixture", JOB),
                title: "Art".into(),
                duration_ms: None,
                quality: QualityChoice {
                    choice_id: "fixture".into(),
                    label: "720p".into(),
                    estimated_bytes: Some(VIDEO.len() as u64),
                    video_height: Some(720),
                    audio_only: false,
                    compatibility: Compatibility::Preferred,
                },
                assets: vec![
                    asset(
                        "video",
                        MediaKind::Video,
                        "video.mp4",
                        "items/arty/video.mp4",
                        Some(VIDEO.len() as u64),
                    ),
                    // A source cannot say how large its thumbnail is.
                    asset("thumbnail", MediaKind::Thumbnail, "art.jpg", ART, None),
                ],
            },
        };
        let library = LibraryStore::open(&path).unwrap();
        assert!(
            DurableDownloadWorkStore::open(&path)
                .unwrap()
                .enqueue_if_absent(&work)
                .unwrap()
        );
        Self {
            database: path.to_string_lossy().into_owned(),
            library,
            dir,
        }
    }

    fn file(&self, relative: &str) -> PathBuf {
        self.dir.path().join(relative)
    }

    /// Runs the job and checks that the video completed with progress for the video only.
    fn complete(&self) -> Vec<String> {
        let worker = FfiDownloadWorkerService::open(self.database.clone()).unwrap();
        let result = worker.execute_job(JOB.into(), 10_000, 1);
        assert!(result.completed && result.error.is_none(), "{result:?}");
        let row = self.library.load_download_snapshots().unwrap().remove(0);
        assert_eq!(row.state, DownloadState::Completed);
        assert_eq!(row.total_bytes, Some(VIDEO.len() as u64));
        assert_eq!(row.bytes_downloaded, VIDEO.len() as u64);
        let item = self.library.get(JOB).unwrap().unwrap();
        item.assets
            .into_iter()
            .map(|asset| asset.asset_id)
            .collect()
    }

    fn row_art(&self, job_id: &str) -> Option<String> {
        FfiCoreService::open(self.database.clone())
            .unwrap()
            .download_queue()
            .jobs
            .into_iter()
            .find(|job| job.job_id == job_id)
            .unwrap()
            .thumbnail_relative_path
    }

    fn partial_art_exists(&self) -> bool {
        self.file(&format!("{ART}.part")).exists()
    }
}

#[test]
fn a_download_keeps_its_thumbnail_and_names_it_on_the_row() {
    let (address, _) = serve(200, IMAGE.to_vec());
    let setup = Setup::queued(&address);
    // Named from the plan while queued, before the file exists.
    assert_eq!(setup.row_art(JOB).as_deref(), Some(ART));

    assert_eq!(setup.complete(), ["thumbnail", "video"]);

    assert_eq!(std::fs::read(setup.file(ART)).unwrap(), IMAGE);
    // Named from the Library once the plan is gone.
    assert_eq!(setup.row_art(JOB).as_deref(), Some(ART));
}

#[test]
fn a_thumbnail_that_cannot_be_fetched_does_not_fail_the_download() {
    let (address, _) = serve(404, Vec::new());
    let setup = Setup::queued(&address);

    assert_eq!(setup.complete(), ["video"]);

    assert!(!setup.file(ART).exists() && !setup.partial_art_exists());
    assert_eq!(setup.row_art(JOB), None);
}

#[test]
fn an_oversized_thumbnail_is_dropped_without_leaving_a_partial() {
    let (address, _) = serve(200, vec![0; 5 * 1024 * 1024 + 1]);
    let setup = Setup::queued(&address);

    assert_eq!(setup.complete(), ["video"]);

    assert!(!setup.file(ART).exists() && !setup.partial_art_exists());
}

#[test]
fn a_thumbnail_already_on_disk_is_kept_without_asking_again() {
    let (address, art_requests) = serve(404, Vec::new());
    let setup = Setup::queued(&address);
    std::fs::create_dir_all(setup.file(ART).parent().unwrap()).unwrap();
    std::fs::write(setup.file(ART), IMAGE).unwrap();

    assert_eq!(setup.complete(), ["thumbnail", "video"]);

    assert_eq!(art_requests.load(Ordering::SeqCst), 0);
}

#[test]
fn a_lost_thumbnail_does_not_ask_to_recover_the_video() {
    let (address, _) = serve(200, IMAGE.to_vec());
    let setup = Setup::queued(&address);
    setup.complete();
    std::fs::remove_file(setup.file(ART)).unwrap();

    let report = reconcile_startup_with_library_root(&setup.library, setup.dir.path()).unwrap();

    assert_eq!(report.asset_mismatches_reported, 0);
    setup
        .library
        .validate_item_assets(setup.dir.path(), JOB)
        .unwrap();
}

#[test]
fn an_audio_language_row_uses_the_thumbnail_of_its_video() {
    let (address, _) = serve(200, IMAGE.to_vec());
    let setup = Setup::queued(&address);
    setup.complete();
    let language_job = "audio:fr:fr.4@arty";
    setup
        .library
        .save_download_snapshot(&DurableDownloadSnapshot {
            job_id: language_job.into(),
            state: DownloadState::Queued,
            bytes_downloaded: 0,
            total_bytes: None,
            attempt: 0,
            retry_at_epoch_ms: None,
            last_error: None,
        })
        .unwrap();

    assert_eq!(setup.row_art(language_job).as_deref(), Some(ART));
}
