//! Removing a finished download from the Downloads list: the row goes for good, with the
//! files it left behind, and nothing the Library holds or another directory owns is touched.

use offline_yt_core::{
    Compatibility, CoreError, DownloadPlan, DownloadPlanAsset, DownloadState,
    DurableDownloadSnapshot, DurableDownloadWorkItem, DurableDownloadWorkStore, ErrorKind,
    FfiDownloadControlResult, FfiDownloadControlService, LibraryItem, LibraryStore, LocalAsset,
    MediaKind, QualityChoice, SourceIdentity, audio_language_job_id, extra_audio_asset_id,
    subtitle_job_id,
};
use std::path::{Path, PathBuf};
use tempfile::{TempDir, tempdir};

struct Fixture {
    root: TempDir,
    database: PathBuf,
}

impl Fixture {
    fn new() -> Self {
        let root = tempdir().unwrap();
        let database = root.path().join("library.sqlite");
        LibraryStore::open(&database).unwrap();
        Self { root, database }
    }

    fn store(&self) -> LibraryStore {
        LibraryStore::open(&self.database).unwrap()
    }

    /// A download in `state` whose plan names `path`.
    fn download(&self, job_id: &str, path: &str, state: DownloadState) {
        let plan = DownloadPlan {
            source: SourceIdentity::new("fixture", "media"),
            title: "Fixture".into(),
            duration_ms: None,
            quality: QualityChoice {
                choice_id: "720p".into(),
                label: "720p".into(),
                estimated_bytes: Some(10),
                video_height: Some(720),
                audio_only: false,
                compatibility: Compatibility::Preferred,
            },
            assets: vec![DownloadPlanAsset {
                stream_identity: None,
                audio_label: None,
                asset_id: "video".into(),
                kind: MediaKind::Video,
                url: "http://127.0.0.1:1/a.mp4".into(),
                relative_path: path.into(),
                expected_bytes: None,
                expected_sha256: None,
                mime_type: Some("video/mp4".into()),
            }],
        };
        DurableDownloadWorkStore::open(&self.database)
            .unwrap()
            .save(&DurableDownloadWorkItem {
                job_id: job_id.into(),
                plan,
                created_at_epoch_ms: 1,
            })
            .unwrap();
        self.row(job_id, state);
    }

    fn row(&self, job_id: &str, state: DownloadState) {
        self.store()
            .save_download_snapshot(&DurableDownloadSnapshot {
                job_id: job_id.into(),
                state,
                bytes_downloaded: 5,
                total_bytes: Some(10),
                attempt: 1,
                retry_at_epoch_ms: None,
                last_error: (state == DownloadState::Failed)
                    .then(|| CoreError::new(ErrorKind::NetworkUnavailable, "lost", true)),
            })
            .unwrap();
    }

    fn write(&self, relative: &str) -> PathBuf {
        let path = self.root.path().join(relative);
        std::fs::create_dir_all(path.parent().unwrap()).unwrap();
        std::fs::write(&path, b"bytes").unwrap();
        path
    }

    /// The final file, its partial and the resume sidecar.
    fn files(&self, relative: &str) -> [PathBuf; 3] {
        let path = Path::new(relative);
        let name = path.file_name().unwrap().to_str().unwrap();
        let partial = path.with_file_name(format!(".{name}.partial"));
        let sidecar = offline_yt_core::resume_metadata_path(&partial);
        [
            self.write(relative),
            self.write(partial.to_str().unwrap()),
            self.write(sidecar.to_str().unwrap()),
        ]
    }

    fn remove(&self, job_id: &str) -> FfiDownloadControlResult {
        FfiDownloadControlService::open(self.database.to_str().unwrap().into())
            .unwrap()
            .remove(self.root.path().to_str().unwrap().into(), job_id.into())
    }

    fn jobs(&self) -> Vec<String> {
        self.store()
            .load_download_snapshots()
            .unwrap()
            .into_iter()
            .map(|row| row.job_id)
            .collect()
    }

    fn records(&self, job_id: &str) -> usize {
        let work = DurableDownloadWorkStore::open(&self.database).unwrap();
        usize::from(work.load_one(job_id).unwrap().is_some())
            + work
                .load_presentations()
                .unwrap()
                .iter()
                .filter(|(id, _)| id == job_id)
                .count()
    }

    fn library_item(&self, item_id: &str, path: &str) {
        self.store()
            .promote_completed(
                item_id,
                &LibraryItem {
                    item_id: item_id.into(),
                    source: SourceIdentity::new("fixture", "media"),
                    display_title: "Stored".into(),
                    duration_ms: None,
                    quality_label: "720p".into(),
                    assets: vec![LocalAsset {
                        audio_label: None,
                        asset_id: "video".into(),
                        kind: MediaKind::Video,
                        relative_path: path.into(),
                        bytes: 5,
                        sha256: None,
                        mime_type: Some("video/mp4".into()),
                    }],
                    created_at_epoch_ms: 1,
                    playback_position_ms: 0,
                    completed: true,
                },
            )
            .unwrap();
    }
}

#[test]
fn a_failed_or_canceled_download_goes_with_its_files_and_stays_gone() {
    for state in [DownloadState::Failed, DownloadState::Canceled] {
        let fixture = Fixture::new();
        fixture.download("gone", "items/gone/video.mp4", state);
        fixture.download("kept", "items/kept/video.mp4", DownloadState::Failed);
        let gone = fixture.files("items/gone/video.mp4");
        let kept = fixture.files("items/kept/video.mp4");

        let result = fixture.remove("gone");

        assert_eq!((result.updated, result.error), (true, None));
        assert_eq!(fixture.jobs(), ["kept"]);
        assert_eq!(fixture.records("gone"), 0);
        assert!(gone.iter().all(|path| !path.exists()));
        assert!(kept.iter().all(|path| path.exists()));
    }
}

#[test]
fn an_unfinished_or_completed_download_is_refused_and_keeps_its_files() {
    for state in [
        DownloadState::Queued,
        DownloadState::Resolving,
        DownloadState::Downloading,
        DownloadState::Paused,
        DownloadState::RetryWait,
        DownloadState::Verifying,
        DownloadState::Completed,
    ] {
        let fixture = Fixture::new();
        fixture.download("busy", "items/busy/video.mp4", state);
        let files = fixture.files("items/busy/video.mp4");

        let result = fixture.remove("busy");

        assert!(!result.updated);
        assert!(result.error.is_some(), "{state:?}");
        assert_eq!(fixture.jobs(), ["busy"]);
        assert_eq!(fixture.records("busy"), 2);
        assert!(files.iter().all(|path| path.exists()));
    }
}

#[test]
fn removing_what_is_not_there_changes_nothing() {
    let result = Fixture::new().remove("missing");

    assert_eq!((result.updated, result.error), (false, None));
}

#[test]
fn a_language_or_subtitle_download_never_takes_the_stored_file() {
    for job_id in [
        audio_language_job_id("item", &extra_audio_asset_id("fr", "fr")),
        subtitle_job_id("item", "subtitle:fr:fr"),
    ] {
        let fixture = Fixture::new();
        let stored = fixture.files("items/item/video.mp4");
        fixture.library_item("item", "items/item/video.mp4");
        fixture.download(&job_id, "items/item/video.mp4", DownloadState::Failed);

        assert!(fixture.remove(&job_id).updated, "{job_id}");

        assert!(stored[0].exists(), "the Library's file is kept");
        assert!(!stored[1].exists());
        assert!(!stored[2].exists());
        assert!(fixture.jobs().is_empty());
    }
}

#[test]
fn a_path_outside_the_downloads_own_directory_is_left_alone() {
    let fixture = Fixture::new();
    fixture.download("gone", "items/other/video.mp4", DownloadState::Failed);
    let files = fixture.files("items/other/video.mp4");

    assert!(fixture.remove("gone").updated);

    assert!(files.iter().all(|path| path.exists()));
    assert!(fixture.jobs().is_empty());
}

#[test]
fn a_file_that_cannot_be_deleted_keeps_the_row() {
    let fixture = Fixture::new();
    fixture.download("stuck", "items/stuck/video.mp4", DownloadState::Failed);
    // A directory where the partial file belongs cannot be removed as a file.
    fixture.write("items/stuck/.video.mp4.partial/inside");

    let result = fixture.remove("stuck");

    assert!(!result.updated);
    assert!(result.error.is_some());
    assert_eq!(fixture.jobs(), ["stuck"]);
    assert_eq!(fixture.records("stuck"), 2);
}

#[test]
fn a_row_without_a_plan_can_be_removed() {
    let fixture = Fixture::new();
    fixture.row("repair:item", DownloadState::Failed);

    assert!(fixture.remove("repair:item").updated);
    assert!(fixture.jobs().is_empty());
}
