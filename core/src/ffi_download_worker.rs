use crate::{
    DownloadPolicy, DownloadWorkItem, DownloadWorker, DurableDownloadWorkStore,
    FfiCoreServiceOpenError, FfiError, LibraryStore,
};
use sha2::{Digest, Sha256};
use std::path::{Component, Path, PathBuf};
use std::sync::Arc;
use std::sync::atomic::{AtomicBool, Ordering};

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiDownloadWorkerResult {
    pub executed: bool,
    pub completed: bool,
    pub paused: bool,
    pub failed: bool,
    pub retry_wait: bool,
    pub canceled: bool,
    pub error: Option<FfiError>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiDownloadPresentation {
    pub job_id: String,
    pub display_title: String,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiDownloadPresentationResult {
    pub items: Vec<FfiDownloadPresentation>,
    pub error: Option<FfiError>,
}

#[derive(Debug, uniffi::Object)]
pub struct FfiDownloadWorkerService {
    database_path: PathBuf,
    library_root: PathBuf,
    platform_stop: AtomicBool,
}

#[uniffi::export]
impl FfiDownloadWorkerService {
    #[uniffi::constructor]
    pub fn open(database_path: String) -> Result<Arc<Self>, FfiCoreServiceOpenError> {
        let database_path = PathBuf::from(database_path);
        LibraryStore::open(&database_path).map_err(|error| {
            FfiCoreServiceOpenError::Persistence {
                details: error.message,
            }
        })?;
        DurableDownloadWorkStore::open(&database_path).map_err(|error| {
            FfiCoreServiceOpenError::Persistence {
                details: error.message,
            }
        })?;
        let library_root = database_path
            .parent()
            .map(PathBuf::from)
            .unwrap_or_else(|| PathBuf::from("."));
        Ok(Arc::new(Self {
            database_path,
            library_root,
            platform_stop: AtomicBool::new(false),
        }))
    }

    /// Called by Android JobService.onStopJob; does not block on native I/O.
    pub fn request_platform_stop(&self) {
        self.platform_stop.store(true, Ordering::Release);
    }

    pub fn execute_job(
        &self,
        job_id: String,
        now_epoch_ms: u64,
        max_concurrent_downloads: u64,
    ) -> FfiDownloadWorkerResult {
        match self.execute_job_inner(&job_id, now_epoch_ms, max_concurrent_downloads) {
            Ok(result) => result,
            Err(error) => FfiDownloadWorkerResult {
                executed: false,
                completed: false,
                paused: false,
                failed: false,
                retry_wait: false,
                canceled: false,
                error: Some(FfiError::from(&error)),
            },
        }
    }

    pub fn download_presentations(&self) -> FfiDownloadPresentationResult {
        match DurableDownloadWorkStore::open(&self.database_path)
            .and_then(|store| store.load_presentations())
        {
            Ok(items) => FfiDownloadPresentationResult {
                items: items
                    .into_iter()
                    .map(|(job_id, display_title)| FfiDownloadPresentation {
                        job_id,
                        display_title,
                    })
                    .collect(),
                error: None,
            },
            Err(error) => FfiDownloadPresentationResult {
                items: Vec::new(),
                error: Some(FfiError::from(&error)),
            },
        }
    }
}

impl FfiDownloadWorkerService {
    fn execute_job_inner(
        &self,
        job_id: &str,
        now_epoch_ms: u64,
        max_concurrent_downloads: u64,
    ) -> Result<FfiDownloadWorkerResult, crate::CoreError> {
        let work_store = DurableDownloadWorkStore::open(&self.database_path)?;
        let work = match work_store.load_one(job_id) {
            Ok(Some(work)) => work,
            Ok(None) => {
                // Older versions could persist URL-like queued entries even
                // when no executable work plan existed. Settle them durably
                // instead of leaving an unexecutable queue item stuck.
                if crate::ffi_download_enqueue_work::is_url_like_job_id(job_id) {
                    return self.settle_invalid_url_plan(
                        job_id,
                        crate::CoreError::new(
                            crate::ErrorKind::InvalidInput,
                            "queued source URL has no executable download plan",
                            false,
                        ),
                        now_epoch_ms,
                    );
                }
                return Err(crate::CoreError::new(
                    crate::ErrorKind::InvalidInput,
                    "durable download work item does not exist",
                    false,
                ));
            }
            Err(error) if error.kind == crate::ErrorKind::InvalidInput => {
                // Claim and settle the broken work, rather than reporting
                // an FFI error while leaving its queue entry stuck in QUEUED.
                return self.settle_invalid_url_plan(job_id, error, now_epoch_ms);
            }
            Err(error) => return Err(error),
        };

        if let Err(error) = validate_url_job_asset_ownership(job_id, &work.plan.assets) {
            return self.settle_invalid_url_plan(job_id, error, now_epoch_ms);
        }

        let worker = DownloadWorker::new(
            LibraryStore::open(&self.database_path)?,
            &self.library_root,
            DownloadPolicy::default(),
            usize::try_from(max_concurrent_downloads).unwrap_or(usize::MAX),
        )
        .with_source_selector(|url| crate::SourceRegistry::production().select(url));
        let cancel = AtomicBool::new(false);
        let report = worker.execute_ready_with_platform_stop_at(
            &[DownloadWorkItem {
                job_id: work.job_id.clone(),
                plan: work.plan,
                created_at_epoch_ms: work.created_at_epoch_ms,
            }],
            &cancel,
            &self.platform_stop,
            now_epoch_ms,
        )?;
        let completed = report.completed.iter().any(|id| id == job_id);
        let canceled = report.canceled.iter().any(|id| id == job_id);
        if completed || canceled {
            work_store.delete(job_id)?;
        }
        Ok(FfiDownloadWorkerResult {
            executed: report.claimed.iter().any(|id| id == job_id),
            completed,
            paused: report.paused.iter().any(|id| id == job_id),
            failed: report.failed.iter().any(|id| id == job_id),
            retry_wait: report.retry_wait.iter().any(|id| id == job_id),
            canceled,
            error: None,
        })
    }

    // Preflight ownership violations must not strand an otherwise eligible
    // persisted URL job in QUEUED. Claim and settle with exact-state CAS so a
    // concurrent pause, cancel or newer claim is never overwritten.
    fn settle_invalid_url_plan(
        &self,
        job_id: &str,
        error: crate::CoreError,
        now_epoch_ms: u64,
    ) -> Result<FfiDownloadWorkerResult, crate::CoreError> {
        let library = LibraryStore::open(&self.database_path)?;
        let mut result = FfiDownloadWorkerResult {
            executed: false,
            completed: false,
            paused: false,
            failed: false,
            retry_wait: false,
            canceled: false,
            error: None,
        };
        for _ in 0..16 {
            let Some(current) = library
                .load_download_snapshots()?
                .into_iter()
                .find(|row| row.job_id == job_id)
            else {
                return Ok(result);
            };
            let eligible = match current.state {
                crate::DownloadState::Queued => true,
                crate::DownloadState::RetryWait => current
                    .retry_at_epoch_ms
                    .is_none_or(|retry_at| retry_at <= now_epoch_ms),
                _ => false,
            };
            if !eligible {
                return Ok(result);
            }
            let mut claim = current.clone();
            let mut machine = crate::DownloadStateMachine::new(claim.state);
            machine.transition(crate::DownloadState::Resolving)?;
            claim.state = machine.state();
            claim.attempt = claim.attempt.saturating_add(1);
            claim.last_error = None;
            if !library.replace_download_snapshot_if_unchanged(&current, &claim)? {
                continue;
            }
            result.executed = true;
            let mut failed = claim.clone();
            let mut machine = crate::DownloadStateMachine::new(claim.state);
            machine.transition(crate::DownloadState::Failed)?;
            failed.state = machine.state();
            failed.retry_at_epoch_ms = None;
            failed.last_error = Some(error);
            result.failed = library.replace_download_snapshot_if_unchanged(&claim, &failed)?;
            return Ok(result);
        }
        // CAS contention is not evidence of a successful claim or failure.
        Ok(result)
    }
}

// Reject malformed persisted URL plans before they can write another job's assets.
pub(crate) fn validate_url_job_asset_ownership(
    job_id: &str,
    assets: &[crate::DownloadPlanAsset],
) -> Result<(), crate::CoreError> {
    // A language or subtitle download writes into the directory of the item it belongs to.
    let language_job = crate::subtitle::parse_attached_job_id(job_id);
    let job_id = language_job
        .as_ref()
        .map_or(job_id, |job| job.item_id.as_str());
    if crate::security::validate_http_url(job_id).is_err() {
        return Ok(());
    }
    let digest = Sha256::digest(job_id.as_bytes());
    let root = PathBuf::from("items").join(format!("by-job-{digest:x}"));
    for asset in assets {
        crate::security::validate_relative_library_path(&asset.relative_path)?;
        let normalized: PathBuf = Path::new(&asset.relative_path)
            .components()
            .filter_map(|part| match part {
                Component::Normal(name) => Some(name),
                _ => None,
            })
            .collect();
        if !normalized.starts_with(&root) || normalized == root {
            return Err(crate::CoreError::new(
                crate::ErrorKind::InvalidInput,
                "download asset path is outside the claimed job directory",
                false,
            ));
        }
    }
    Ok(())
}

#[cfg(test)]
mod asset_identity_tests {
    use super::*;
    use crate::{
        Compatibility, DownloadPlan, DownloadPlanAsset, DownloadState, DurableDownloadSnapshot,
        DurableDownloadWorkItem, ErrorKind, MediaKind, QualityChoice, SourceIdentity,
    };

    #[test]
    fn corrupt_targeted_plan_is_settled_as_permanent_durable_failure() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("invalid-plan.sqlite3");
        let job_id = "https://www.youtube.com/watch?v=corrupt-plan";
        let library = LibraryStore::open(&path).unwrap();
        library
            .save_download_snapshot(&DurableDownloadSnapshot {
                job_id: job_id.into(),
                state: DownloadState::Queued,
                bytes_downloaded: 0,
                total_bytes: None,
                attempt: 0,
                retry_at_epoch_ms: None,
                last_error: None,
            })
            .unwrap();
        DurableDownloadWorkStore::open(&path).unwrap();
        rusqlite::Connection::open(&path)
            .unwrap()
            .execute(
                "INSERT INTO download_work_items(job_id, plan_json, created_at_epoch_ms)
                 VALUES(?1, ?2, ?3)",
                rusqlite::params![job_id, "{not valid JSON", 1_i64],
            )
            .unwrap();

        let worker = FfiDownloadWorkerService::open(path.to_string_lossy().into()).unwrap();
        let first = worker.execute_job(job_id.into(), 10_000, 1);
        assert!(first.executed && first.failed, "{first:?}");
        assert!(!first.completed && !first.retry_wait, "{first:?}");
        assert!(first.error.is_none(), "{first:?}");

        let durable = library.load_download_snapshots().unwrap();
        assert_eq!(durable.len(), 1);
        assert_eq!(durable[0].state, DownloadState::Failed);
        assert_eq!(durable[0].attempt, 1);
        let error = durable[0].last_error.as_ref().unwrap();
        assert_eq!(error.kind, ErrorKind::InvalidInput);
        assert!(!error.retryable);
        assert!(!worker.execute_job(job_id.into(), 20_000, 1).executed);
        assert!(library.list(None).unwrap().is_empty());
    }

    #[test]
    fn legacy_url_queue_without_work_settles_as_durable_failure() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("missing-plan.sqlite3");
        let library = LibraryStore::open(&path).unwrap();
        DurableDownloadWorkStore::open(&path).unwrap();
        let job_id = "https://example.com/unsupported-video";
        library
            .save_download_snapshot(&DurableDownloadSnapshot {
                job_id: job_id.into(),
                state: DownloadState::Queued,
                bytes_downloaded: 0,
                total_bytes: None,
                attempt: 0,
                retry_at_epoch_ms: None,
                last_error: None,
            })
            .unwrap();
        let worker = FfiDownloadWorkerService::open(path.to_string_lossy().into()).unwrap();
        let outcome = worker.execute_job(job_id.into(), 10_000, 1);
        assert!(outcome.executed && outcome.failed, "{outcome:?}");
        assert!(outcome.error.is_none(), "{outcome:?}");
        let snapshot = library.load_download_snapshots().unwrap().remove(0);
        assert_eq!(snapshot.state, DownloadState::Failed);
        assert_eq!(snapshot.attempt, 1);
        assert_eq!(snapshot.last_error.unwrap().kind, ErrorKind::InvalidInput);
        assert!(!worker.execute_job(job_id.into(), 20_000, 1).executed);
        assert!(library.list(None).unwrap().is_empty());
    }

    #[test]
    fn url_job_rejects_foreign_asset_directory() {
        let job_id = "https://fixture.invalid/watch/one";
        let digest = Sha256::digest(job_id.as_bytes());
        let mut asset = DownloadPlanAsset {
            audio_label: None,
            asset_id: "video".into(),
            kind: MediaKind::Video,
            url: "http://127.0.0.1:1/fixture".into(),
            relative_path: format!("items/by-job-{digest:x}/video.mp4"),
            expected_bytes: None,
            expected_sha256: None,
            mime_type: None,
        };
        assert!(validate_url_job_asset_ownership(job_id, &[asset.clone()]).is_ok());
        asset.relative_path = "items/by-job-someone-else/video.mp4".into();
        assert_eq!(
            validate_url_job_asset_ownership(job_id, &[asset])
                .unwrap_err()
                .kind,
            ErrorKind::InvalidInput
        );
    }

    #[test]
    fn foreign_url_asset_path_is_a_durable_nonretryable_failure() {
        let workspace = tempfile::tempdir().unwrap();
        let database_path = workspace.path().join("downloads.sqlite3");
        let job_id = "https://www.youtube.com/watch?v=dQw4w9WgXcQ".to_owned();
        let library = LibraryStore::open(&database_path).unwrap();
        library
            .save_download_snapshot(&DurableDownloadSnapshot {
                job_id: job_id.clone(),
                state: DownloadState::Queued,
                bytes_downloaded: 0,
                total_bytes: None,
                attempt: 0,
                retry_at_epoch_ms: None,
                last_error: None,
            })
            .unwrap();
        DurableDownloadWorkStore::open(&database_path)
            .unwrap()
            .save(&DurableDownloadWorkItem {
                job_id: job_id.clone(),
                created_at_epoch_ms: 1000,
                plan: DownloadPlan {
                    source: SourceIdentity::new("fixture", &job_id),
                    title: "Foreign asset path".into(),
                    duration_ms: Some(1000),
                    quality: QualityChoice {
                        choice_id: "fixture".into(),
                        label: "720p".into(),
                        estimated_bytes: Some(10),
                        video_height: Some(720),
                        audio_only: false,
                        compatibility: Compatibility::Preferred,
                    },
                    assets: vec![DownloadPlanAsset {
                        audio_label: None,
                        asset_id: "video".into(),
                        kind: MediaKind::Video,
                        url: "http://127.0.0.1:1/unreachable".into(),
                        relative_path: "items/foreign-job/video.mp4".into(),
                        expected_bytes: Some(10),
                        expected_sha256: None,
                        mime_type: Some("video/mp4".into()),
                    }],
                },
            })
            .unwrap();
        // Corruption in a different job must not block this worker from
        // reaching its own durable, nonretryable ownership failure.
        rusqlite::Connection::open(&database_path)
            .unwrap()
            .execute(
                "INSERT INTO download_work_items(job_id, plan_json, created_at_epoch_ms) VALUES(?1, ?2, ?3)",
                rusqlite::params!["unrelated-corrupt-job", "{not-json", 1_i64],
            )
            .unwrap();
        let service =
            FfiDownloadWorkerService::open(database_path.to_string_lossy().into()).unwrap();
        let result = service.execute_job(job_id.clone(), 10_000, 1);
        assert!(result.executed && result.failed, "{result:?}");
        assert!(!result.completed && !result.retry_wait, "{result:?}");
        assert!(result.error.is_none(), "{result:?}");
        let snapshot = library.load_download_snapshots().unwrap().remove(0);
        assert_eq!(snapshot.state, DownloadState::Failed);
        assert_eq!(snapshot.attempt, 1);
        assert_eq!(snapshot.bytes_downloaded, 0);
        let failure = snapshot.last_error.unwrap();
        assert_eq!(failure.kind, ErrorKind::InvalidInput);
        assert!(!failure.retryable);
        assert!(library.list(None).unwrap().is_empty());
        assert!(library.staged_job_ids().unwrap().is_empty());
        assert!(
            !workspace
                .path()
                .join("items/foreign-job/video.mp4")
                .exists()
        );
        let second = service.execute_job(job_id, 20_000, 1);
        assert!(!second.executed && !second.failed, "{second:?}");
        assert_eq!(library.load_download_snapshots().unwrap()[0].attempt, 1);
    }

    #[test]
    fn malformed_persisted_assets_settle_as_nonretryable_failure_through_ffi() {
        for defect in [
            "duplicate-id",
            "duplicate-path",
            "normalized-path",
            "blank-id",
            "blank-path",
            "traversal-path",
        ] {
            let workspace = tempfile::tempdir().expect("temporary file-backed database");
            let database_path = workspace.path().join("downloads.sqlite3");
            let job_id = format!("invalid-{defect}");
            let first = DownloadPlanAsset {
                audio_label: None,
                asset_id: "video".into(),
                kind: MediaKind::Video,
                url: "http://127.0.0.1:1/unreachable".into(),
                relative_path: format!("items/{job_id}/video.mp4"),
                expected_bytes: Some(10),
                expected_sha256: None,
                mime_type: Some("video/mp4".into()),
            };
            let mut second = first.clone();
            second.asset_id = "audio".into();
            second.relative_path = format!("items/{job_id}/audio.mp4");
            match defect {
                "duplicate-id" => second.asset_id = first.asset_id.clone(),
                "duplicate-path" => second.relative_path = first.relative_path.clone(),
                "normalized-path" => {
                    second.relative_path = format!("items/{job_id}/./video.mp4");
                }
                "blank-id" => second.asset_id = "  ".into(),
                "blank-path" => second.relative_path = "  ".into(),
                "traversal-path" => second.relative_path = "../escape.mp4".into(),
                _ => unreachable!(),
            }

            let library = LibraryStore::open(&database_path).expect("open library");
            library
                .save_download_snapshot(&DurableDownloadSnapshot {
                    job_id: job_id.clone(),
                    state: DownloadState::Queued,
                    bytes_downloaded: 0,
                    total_bytes: None,
                    attempt: 0,
                    retry_at_epoch_ms: None,
                    last_error: None,
                })
                .expect("persist queued job");
            let work_store = DurableDownloadWorkStore::open(&database_path).unwrap();
            work_store
                .save(&DurableDownloadWorkItem {
                    job_id: job_id.clone(),
                    created_at_epoch_ms: 1000,
                    plan: DownloadPlan {
                        source: SourceIdentity::new("fixture", &job_id),
                        title: "Invalid identity fixture".into(),
                        duration_ms: Some(1000),
                        quality: QualityChoice {
                            choice_id: "fixture".into(),
                            label: "720p".into(),
                            estimated_bytes: Some(20),
                            video_height: Some(720),
                            audio_only: false,
                            compatibility: Compatibility::Preferred,
                        },
                        assets: vec![first, second],
                    },
                })
                .expect("persist executable malformed work");
            let service =
                FfiDownloadWorkerService::open(database_path.to_string_lossy().into_owned())
                    .expect("open FFI worker");
            let result = service.execute_job(job_id.clone(), 10_000, 1);
            assert!(result.executed, "{defect}: {result:?}");
            assert!(result.failed, "{defect}: {result:?}");
            assert!(!result.completed && !result.retry_wait, "{defect}");
            assert!(result.error.is_none(), "{defect}: {result:?}");

            let durable = library.load_download_snapshots().unwrap();
            assert_eq!(durable.len(), 1, "{defect}");
            let snapshot = &durable[0];
            assert_eq!(snapshot.state, DownloadState::Failed, "{defect}");
            assert_eq!(snapshot.attempt, 1, "{defect}");
            assert_eq!(snapshot.bytes_downloaded, 0, "{defect}");
            let error = snapshot.last_error.as_ref().expect("durable error");
            assert_eq!(error.kind, ErrorKind::InvalidInput, "{defect}");
            assert!(!error.retryable, "{defect}");
            // A subsequent scheduler invocation must not reclaim malformed work.
            // The durable FAILED settlement is terminal until an explicit retry.
            let second_run = service.execute_job(job_id.clone(), 20_000, 1);
            assert!(!second_run.executed, "{defect}: {second_run:?}");
            assert!(!second_run.completed && !second_run.retry_wait, "{defect}");
            assert_eq!(
                library.load_download_snapshots().unwrap()[0].attempt,
                1,
                "{defect}"
            );
            assert!(library.list(None).unwrap().is_empty(), "{defect}");
            assert!(library.staged_job_ids().unwrap().is_empty(), "{defect}");
            assert!(
                !workspace.path().join(format!("items/{job_id}")).exists(),
                "{defect}"
            );
        }
    }
}
