use crate::{
    CoreError, DownloadState, DownloadStateMachine, DurableDownloadSnapshot,
    DurableDownloadWorkStore, ErrorKind, FfiDownloadChoices, FfiStreamSelection, LibraryStore,
    build_download_work_if_supported_source_url_with_audio_tracks,
};
use std::path::PathBuf;
use std::sync::Arc;

#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum FfiDownloadControlOpenError {
    #[error("persistence error: {details}")]
    Persistence { details: String },
}

/// Stable reasons an Add-screen enqueue refuses a link that already has a download. The
/// Android app maps these exact messages to its own wording (AddWorkflowPolicy).
pub const ENQUEUE_ALREADY_IN_LIBRARY: &str = "download is already in the library";
pub const ENQUEUE_ALREADY_IN_DOWNLOADS: &str = "download is already in downloads";
pub const ENQUEUE_FAILED_EARLIER: &str = "download failed earlier; retry it in downloads";
/// The failed download cannot go on with what was chosen for it, so Retry would not help.
pub const ENQUEUE_NEEDS_NEW_CHOICE: &str =
    "download needs a new choice; choose it again in downloads";

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiDownloadControlResult {
    pub updated: bool,
    pub error: Option<crate::ffi::FfiError>,
}

/// The outcome of adding an audio language or a subtitle file. The job id is what the app schedules.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiAudioLanguageAddResult {
    pub updated: bool,
    #[uniffi(default = None)]
    pub job_id: Option<String>,
    #[uniffi(default = None)]
    pub error: Option<crate::ffi::FfiError>,
}

fn audio_language_result(outcome: Result<Option<String>, CoreError>) -> FfiAudioLanguageAddResult {
    match outcome {
        Ok(job_id) => FfiAudioLanguageAddResult {
            updated: job_id.is_some(),
            job_id,
            error: None,
        },
        Err(error) => FfiAudioLanguageAddResult {
            updated: false,
            job_id: None,
            error: Some(crate::ffi::FfiError::from(&error)),
        },
    }
}

#[derive(Debug, uniffi::Object)]
pub struct FfiDownloadControlService {
    database_path: PathBuf,
    library: LibraryStore,
}

#[uniffi::export]
impl FfiDownloadControlService {
    #[uniffi::constructor]
    pub fn open(database_path: String) -> Result<Arc<Self>, FfiDownloadControlOpenError> {
        let database_path = PathBuf::from(database_path);
        LibraryStore::open(&database_path)
            .map(|library| {
                Arc::new(Self {
                    database_path,
                    library,
                })
            })
            .map_err(|error| FfiDownloadControlOpenError::Persistence {
                details: error.message,
            })
    }

    pub fn enqueue(&self, job_id: String) -> FfiDownloadControlResult {
        match self.enqueue_inner(&job_id, None, None, None, &[]) {
            Ok(updated) => FfiDownloadControlResult {
                updated,
                error: None,
            },
            Err(error) => FfiDownloadControlResult {
                updated: false,
                error: Some(crate::ffi::FfiError::from(&error)),
            },
        }
    }

    pub fn enqueue_with_choice(
        &self,
        job_id: String,
        choice_id: String,
    ) -> FfiDownloadControlResult {
        match self.enqueue_inner(&job_id, Some(&choice_id), None, None, &[]) {
            Ok(updated) => FfiDownloadControlResult {
                updated,
                error: None,
            },
            Err(error) => FfiDownloadControlResult {
                updated: false,
                error: Some(crate::ffi::FfiError::from(&error)),
            },
        }
    }

    pub fn enqueue_with_options(
        &self,
        job_id: String,
        choice_id: Option<String>,
        subtitle_track_id: Option<String>,
        audio_format_id: Option<String>,
    ) -> FfiDownloadControlResult {
        match self.enqueue_inner(
            &job_id,
            choice_id.as_deref(),
            subtitle_track_id.as_deref(),
            audio_format_id.as_deref(),
            &[],
        ) {
            Ok(updated) => FfiDownloadControlResult {
                updated,
                error: None,
            },
            Err(error) => FfiDownloadControlResult {
                updated: false,
                error: Some(crate::ffi::FfiError::from(&error)),
            },
        }
    }

    /// Enqueue with extra audio languages, named by the track ids that analysis returned
    /// (ADR 0008). The original audio is always downloaded and is not named here.
    pub fn enqueue_with_audio_tracks(
        &self,
        job_id: String,
        choice_id: Option<String>,
        subtitle_track_id: Option<String>,
        audio_format_id: Option<String>,
        extra_audio_track_ids: Vec<String>,
    ) -> FfiDownloadControlResult {
        match self.enqueue_inner(
            &job_id,
            choice_id.as_deref(),
            subtitle_track_id.as_deref(),
            audio_format_id.as_deref(),
            &extra_audio_track_ids,
        ) {
            Ok(updated) => FfiDownloadControlResult {
                updated,
                error: None,
            },
            Err(error) => FfiDownloadControlResult {
                updated: false,
                error: Some(crate::ffi::FfiError::from(&error)),
            },
        }
    }

    /// Queue a download of one more audio language for a video in the Library (ADR 0008).
    /// The source is resolved again, so this also replaces a failed language download
    /// whose links have expired.
    pub fn add_audio_language(
        &self,
        item_id: String,
        track_id: String,
    ) -> FfiAudioLanguageAddResult {
        audio_language_result(crate::audio_language_add::add_audio_language(
            &self.library,
            &self.database_path,
            &item_id,
            &track_id,
            |url| crate::SourceRegistry::production().select(url),
        ))
    }

    /// Fetch again a stored audio language whose file is missing or damaged (ADR 0008),
    /// with fresh links. Also retries a failed or canceled download of a language that is
    /// not stored. Refused while the file is healthy, cannot be checked, or has an unsafe
    /// path. `updated: false` without an error means a concurrent change won.
    pub fn repair_audio_language(
        &self,
        library_root: String,
        item_id: String,
        track_id: String,
    ) -> FfiAudioLanguageAddResult {
        audio_language_result(crate::audio_language_add::repair_audio_language(
            &self.library,
            &self.database_path,
            std::path::Path::new(&library_root),
            &item_id,
            &track_id,
            |url| crate::SourceRegistry::production().select(url),
        ))
    }

    /// Queue a download of one more subtitle file for a video in the Library. The source is
    /// resolved again for a fresh link. Asking again while it is in Downloads returns that
    /// download and queues nothing.
    pub fn add_subtitle(&self, item_id: String, track_id: String) -> FfiAudioLanguageAddResult {
        audio_language_result(crate::subtitle_add::add_subtitle(
            &self.library,
            &self.database_path,
            &item_id,
            &track_id,
            |url| crate::SourceRegistry::production().select(url),
        ))
    }

    /// Fetch again stored subtitles whose file is missing or damaged, with a fresh link. Also
    /// retries a failed or canceled download of subtitles that are not stored.
    pub fn repair_subtitle(
        &self,
        library_root: String,
        item_id: String,
        track_id: String,
    ) -> FfiAudioLanguageAddResult {
        audio_language_result(crate::subtitle_add::repair_subtitle(
            &self.library,
            &self.database_path,
            std::path::Path::new(&library_root),
            &item_id,
            &track_id,
            |url| crate::SourceRegistry::production().select(url),
        ))
    }

    /// What a failed whole-video download whose selected stream is gone can be given instead.
    /// The source is resolved again; nothing is changed.
    pub fn download_choices(&self, library_root: String, job_id: String) -> FfiDownloadChoices {
        crate::choose_again::download_choices(
            &self.library,
            std::path::Path::new(&library_root),
            &job_id,
            |url| crate::SourceRegistry::production().select(url),
        )
        .unwrap_or_else(|error| FfiDownloadChoices::failed(&error))
    }

    /// Applies what the viewer chose from `download_choices` to that same download and queues
    /// it, keeping the files already saved. `updated: false` without an error means the
    /// download changed since `revision` was read; nothing was written.
    pub fn choose_download_again(
        &self,
        library_root: String,
        job_id: String,
        revision: String,
        selections: Vec<FfiStreamSelection>,
    ) -> FfiDownloadControlResult {
        match crate::choose_again::choose_download_again(
            &self.library,
            std::path::Path::new(&library_root),
            &job_id,
            &revision,
            &selections,
            |url| crate::SourceRegistry::production().select(url),
        ) {
            Ok(updated) => FfiDownloadControlResult {
                updated,
                error: None,
            },
            Err(error) => FfiDownloadControlResult {
                updated: false,
                error: Some(crate::ffi::FfiError::from(&error)),
            },
        }
    }

    pub fn pause(&self, job_id: String) -> FfiDownloadControlResult {
        self.transition(&job_id, DownloadState::Paused)
    }

    pub fn resume(&self, job_id: String) -> FfiDownloadControlResult {
        self.transition(&job_id, DownloadState::Queued)
    }

    pub fn cancel(&self, job_id: String) -> FfiDownloadControlResult {
        // A running worker stops and cleans up by itself; its files are not taken from
        // under it. Nothing else would drop what a waiting or paused download kept.
        let idle = self.library.load_download_snapshots().is_ok_and(|rows| {
            rows.iter().any(|row| {
                row.job_id == job_id
                    && matches!(
                        row.state,
                        DownloadState::Queued | DownloadState::Paused | DownloadState::RetryWait
                    )
            })
        });
        let result = self.transition(&job_id, DownloadState::Canceled);
        if result.updated && idle {
            crate::audio_language_add::discard_canceled(&self.library, &self.root(), &job_id);
        }
        result
    }

    /// Removes a failed or canceled download for good, with the files it left behind under
    /// `library_root`. Files the Library holds are kept. An unfinished or completed download
    /// is refused; `updated: false` without an error means there was nothing to remove.
    pub fn remove(&self, library_root: String, job_id: String) -> FfiDownloadControlResult {
        let removed = self.library.remove_stopped_download(&job_id, |files| {
            crate::deletion::delete_removed_download_files(
                std::path::Path::new(&library_root),
                &job_id,
                files,
            )
        });
        match removed {
            Ok(updated) => FfiDownloadControlResult {
                updated,
                error: None,
            },
            Err(error) => FfiDownloadControlResult {
                updated: false,
                error: Some(crate::ffi::FfiError::from(&error)),
            },
        }
    }

    pub fn retry(&self, job_id: String) -> FfiDownloadControlResult {
        match self.retry_inner(&job_id) {
            Ok(updated) => FfiDownloadControlResult {
                updated,
                error: None,
            },
            Err(error) => FfiDownloadControlResult {
                updated: false,
                error: Some(crate::ffi::FfiError::from(&error)),
            },
        }
    }
}

impl FfiDownloadControlService {
    fn enqueue_inner(
        &self,
        job_id: &str,
        choice_id: Option<&str>,
        subtitle_track_id: Option<&str>,
        audio_format_id: Option<&str>,
        extra_audio_track_ids: &[String],
    ) -> Result<bool, CoreError> {
        if job_id.trim().is_empty() {
            return Err(CoreError::new(
                ErrorKind::InvalidInput,
                "download job id must not be empty",
                false,
            ));
        }
        let snapshots = self.library.load_download_snapshots()?;
        // A cancelled download, or a completed one whose video was removed from the
        // Library, is finished with: adding the link again starts a fresh download.
        let mut replaces = None;
        if let Some(existing) = snapshots.iter().find(|snapshot| snapshot.job_id == job_id) {
            let refuse =
                |message: &str| Err(CoreError::new(ErrorKind::InvalidInput, message, false));
            match existing.state {
                // A platform scheduler rejection occurs after the durable enqueue.
                // Repeated user enqueue may retry scheduling only for queued jobs
                // that still have executable work, without rewriting either row.
                DownloadState::Queued => {
                    return match DurableDownloadWorkStore::open(&self.database_path)?
                        .load_one(job_id)
                    {
                        Ok(Some(_)) => Ok(true),
                        Ok(None) => Ok(false),
                        // The targeted worker now claims and settles malformed plans as
                        // durable failures. Do not prevent it from running at all.
                        Err(error) if error.kind == ErrorKind::InvalidInput => Ok(true),
                        Err(error) => Err(error),
                    };
                }
                DownloadState::Resolving
                | DownloadState::Downloading
                | DownloadState::Verifying
                | DownloadState::RetryWait
                | DownloadState::Paused => return refuse(ENQUEUE_ALREADY_IN_DOWNLOADS),
                // Retry keeps the partial; a fresh enqueue would not.
                DownloadState::Failed
                    if existing
                        .last_error
                        .as_ref()
                        .is_some_and(|error| error.kind == ErrorKind::SelectionUnavailable) =>
                {
                    return refuse(ENQUEUE_NEEDS_NEW_CHOICE);
                }
                DownloadState::Failed => return refuse(ENQUEUE_FAILED_EARLIER),
                DownloadState::Completed if self.library.get(job_id)?.is_some() => {
                    return refuse(ENQUEUE_ALREADY_IN_LIBRARY);
                }
                DownloadState::Completed | DownloadState::Canceled => {
                    replaces = Some(existing.state);
                }
            }
        }
        // Build the new work before discarding anything, so an unsupported link cannot
        // destroy the old record.
        let executable_work = build_download_work_if_supported_source_url_with_audio_tracks(
            job_id,
            choice_id,
            subtitle_track_id,
            audio_format_id,
            extra_audio_track_ids,
        )?;
        if executable_work.is_none() && crate::ffi_download_enqueue_work::is_url_like_job_id(job_id)
        {
            return Err(CoreError::new(
                ErrorKind::UnsupportedSource,
                "Cannot enqueue an unsupported source URL",
                false,
            ));
        }
        if let Some(state) = replaces {
            // Compare-and-delete: if the row moved on since it was read, leave it alone.
            if !self
                .library
                .discard_download_records_if_state(job_id, state)?
            {
                return Ok(false);
            }
        }
        match executable_work {
            Some(work) => {
                DurableDownloadWorkStore::open(&self.database_path)?.enqueue_if_absent(&work)
            }
            None => {
                // Opaque legacy job IDs may still be staged by clients that
                // persist executable work separately. URL-like input without
                // a supported source must not create an unexecutable Queued
                // record that the runtime can never complete.
                if crate::ffi_download_enqueue_work::is_url_like_job_id(job_id) {
                    return Err(CoreError::new(
                        ErrorKind::UnsupportedSource,
                        "Cannot enqueue an unsupported source URL",
                        false,
                    ));
                }
                self.library
                    .insert_download_snapshot_if_absent(&DurableDownloadSnapshot {
                        job_id: job_id.into(),
                        state: DownloadState::Queued,
                        bytes_downloaded: 0,
                        total_bytes: None,
                        attempt: 0,
                        retry_at_epoch_ms: None,
                        last_error: None,
                    })
            }
        }
    }

    /// The library root, which holds the database.
    fn root(&self) -> PathBuf {
        self.database_path
            .parent()
            .map_or_else(|| PathBuf::from("."), PathBuf::from)
    }

    fn transition(&self, job_id: &str, next: DownloadState) -> FfiDownloadControlResult {
        match self.transition_inner(job_id, next) {
            Ok(updated) => FfiDownloadControlResult {
                updated,
                error: None,
            },
            Err(error) => FfiDownloadControlResult {
                updated: false,
                error: Some(crate::ffi::FfiError::from(&error)),
            },
        }
    }

    fn transition_inner(&self, job_id: &str, next: DownloadState) -> Result<bool, CoreError> {
        self.transition_observed(job_id, next, || {})
    }

    /// A running worker rewrites the row with its progress, so the row can change between
    /// the read and the write. The request is then decided again from the newer row rather
    /// than reported as a failure. `after_read` lets a test make that change.
    fn transition_observed(
        &self,
        job_id: &str,
        next: DownloadState,
        mut after_read: impl FnMut(),
    ) -> Result<bool, CoreError> {
        for _ in 0..CONTROL_WRITE_ATTEMPTS {
            let mut snapshots = self.library.load_download_snapshots()?;
            let snapshot = snapshots
                .iter_mut()
                .find(|snapshot| snapshot.job_id == job_id)
                .ok_or_else(|| {
                    CoreError::new(
                        ErrorKind::InvalidInput,
                        "download job does not exist",
                        false,
                    )
                })?;
            after_read();
            if snapshot.state == next {
                return Ok(false);
            }
            let previous = snapshot.clone();
            let mut machine = DownloadStateMachine::new(snapshot.state);
            machine.transition(next)?;
            snapshot.state = machine.state();
            if self
                .library
                .replace_download_snapshot_if_unchanged(&previous, snapshot)?
            {
                return Ok(true);
            }
        }
        Err(control_conflict())
    }

    /// Control requests race with worker progress, completion, and recovery.
    /// A stale read must never overwrite a newer durable job state.
    fn save_if_unchanged(
        &self,
        previous: &DurableDownloadSnapshot,
        next: &DurableDownloadSnapshot,
    ) -> Result<bool, CoreError> {
        if self
            .library
            .replace_download_snapshot_if_unchanged(previous, next)?
        {
            Ok(true)
        } else {
            Err(control_conflict())
        }
    }

    fn retry_inner(&self, job_id: &str) -> Result<bool, CoreError> {
        let mut snapshots = self.library.load_download_snapshots()?;
        let snapshot = snapshots
            .iter_mut()
            .find(|snapshot| snapshot.job_id == job_id)
            .ok_or_else(|| {
                CoreError::new(
                    ErrorKind::InvalidInput,
                    "download job does not exist",
                    false,
                )
            })?;
        if snapshot.state != DownloadState::Failed {
            return Err(CoreError::new(
                ErrorKind::InvalidInput,
                "download is not eligible for explicit retry",
                false,
            ));
        }
        let previous = snapshot.clone();
        let mut machine = DownloadStateMachine::new(snapshot.state);
        machine.transition(DownloadState::Queued)?;
        snapshot.state = machine.state();
        snapshot.attempt = 0;

        snapshot.retry_at_epoch_ms = None;
        snapshot.last_error = None;
        let job_id = snapshot.job_id.clone();
        // Before the row is queued, so that no worker claims the earlier authorization.
        crate::audio_language_add::authorize_retry(
            &self.library,
            &self.database_path,
            &self.root(),
            &job_id,
        )?;
        let saved = self.save_if_unchanged(&previous, snapshot)?;
        if saved {
            // An explicit retry restarts `attempt` at zero: start a fresh budget too.
            self.library.clear_retry_budget_offset(&job_id)?;
        }
        Ok(saved)
    }
}

/// Reads and writes a control request makes before reporting that the row keeps changing.
const CONTROL_WRITE_ATTEMPTS: u32 = 16;

fn control_conflict() -> CoreError {
    CoreError::new(
        ErrorKind::Internal,
        "download state changed during control action; refresh and retry",
        true,
    )
}

#[cfg(test)]
mod stale_control_tests {
    use super::*;

    fn fixture(state: DownloadState) -> DurableDownloadSnapshot {
        DurableDownloadSnapshot {
            job_id: "competing-control".into(),
            state,
            bytes_downloaded: 42,
            total_bytes: Some(100),
            attempt: 2,
            retry_at_epoch_ms: None,
            last_error: None,
        }
    }

    #[test]
    fn queued_corrupt_plan_can_be_rescheduled_for_terminal_worker_settlement() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("corrupt-schedule.sqlite3");
        let service = FfiDownloadControlService::open(path.to_string_lossy().into_owned()).unwrap();
        let library = LibraryStore::open(&path).unwrap();
        let job_id = "https://www.youtube.com/watch?v=corrupt-schedule";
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
                rusqlite::params![job_id, "{corrupt", 1_i64],
            )
            .unwrap();

        let scheduled = service.enqueue(job_id.into());
        assert!(
            scheduled.updated && scheduled.error.is_none(),
            "{scheduled:?}"
        );
        let before = library.load_download_snapshots().unwrap();
        assert_eq!(before[0].state, DownloadState::Queued);
        assert_eq!(before[0].attempt, 0);

        let worker =
            crate::FfiDownloadWorkerService::open(path.to_string_lossy().into_owned()).unwrap();
        let settled = worker.execute_job(job_id.into(), 10_000, 1);
        assert!(settled.executed && settled.failed, "{settled:?}");
        assert_eq!(
            library.load_download_snapshots().unwrap()[0].state,
            DownloadState::Failed
        );
        assert!(!service.enqueue(job_id.into()).updated);
    }

    #[test]
    fn enqueue_refusal_messages_match_the_android_mapping() {
        // AddWorkflowPolicy.existingDownloadNotice matches these exact strings.
        assert_eq!(
            ENQUEUE_ALREADY_IN_LIBRARY,
            "download is already in the library"
        );
        assert_eq!(
            ENQUEUE_ALREADY_IN_DOWNLOADS,
            "download is already in downloads"
        );
        assert_eq!(
            ENQUEUE_FAILED_EARLIER,
            "download failed earlier; retry it in downloads"
        );
        assert_eq!(
            ENQUEUE_NEEDS_NEW_CHOICE,
            "download needs a new choice; choose it again in downloads"
        );
    }

    #[test]
    fn queued_executable_work_can_retry_rejected_android_scheduling() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("scheduler-retry.sqlite3");
        let service = FfiDownloadControlService::open(path.to_string_lossy().into_owned()).unwrap();
        let queue = LibraryStore::open(&path).unwrap();
        let work_store = DurableDownloadWorkStore::open(&path).unwrap();
        let work = crate::DurableDownloadWorkItem {
            job_id: "retry-scheduler".into(),
            plan: crate::DownloadPlan {
                source: crate::SourceIdentity::new("fixture", "media-1"),
                title: "Fixture".into(),
                duration_ms: None,
                quality: crate::QualityChoice {
                    choice_id: "360p".into(),
                    label: "360p".into(),
                    estimated_bytes: Some(10),
                    video_height: Some(360),
                    audio_only: false,
                    compatibility: crate::Compatibility::Preferred,
                },
                assets: vec![crate::DownloadPlanAsset {
                    stream_identity: None,
                    audio_label: None,
                    asset_id: "video".into(),
                    kind: crate::MediaKind::Video,
                    url: "http://127.0.0.1/fixture".into(),
                    relative_path: "items/retry-scheduler/video.mp4".into(),
                    expected_bytes: Some(10),
                    expected_sha256: None,
                    mime_type: Some("video/mp4".into()),
                }],
            },
            created_at_epoch_ms: 123,
        };
        assert!(work_store.enqueue_if_absent(&work).unwrap());
        let queued = queue.load_download_snapshots().unwrap().remove(0);
        assert!(service.enqueue("retry-scheduler".into()).updated);
        assert_eq!(
            queue.load_download_snapshots().unwrap(),
            vec![queued.clone()]
        );
        assert_eq!(work_store.load_all().unwrap(), vec![work]);

        let mut active = queued.clone();
        active.state = DownloadState::Downloading;
        queue.save_download_snapshot(&active).unwrap();
        assert!(!service.enqueue("retry-scheduler".into()).updated);

        let mut no_plan = queued;
        no_plan.job_id = "queue-only".into();
        queue.save_download_snapshot(&no_plan).unwrap();
        assert!(!service.enqueue("queue-only".into()).updated);
    }

    #[test]
    fn unsupported_urls_do_not_leave_unexecutable_queued_jobs() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("unsupported-url.sqlite3");
        let service = FfiDownloadControlService::open(path.to_string_lossy().into_owned()).unwrap();
        let library = LibraryStore::open(&path).unwrap();
        let plans = DurableDownloadWorkStore::open(&path).unwrap();

        for input in [
            "https://example.com/video",
            "ftp://example.com/video",
            "mailto:example@example.com",
        ] {
            let result = service.enqueue(input.into());
            assert!(!result.updated, "{result:?}");
            assert!(result.error.is_some(), "{result:?}");
        }
        assert!(library.load_download_snapshots().unwrap().is_empty());
        assert!(plans.load_all().unwrap().is_empty());

        // Do not break existing opaque identifiers used by legacy callers.
        let opaque = service.enqueue("legacy-job".into());
        assert!(opaque.updated && opaque.error.is_none(), "{opaque:?}");
        assert_eq!(
            library.load_download_snapshots().unwrap()[0].job_id,
            "legacy-job"
        );
    }

    #[test]
    fn stale_control_cannot_overwrite_a_concurrent_pause_or_completion() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("control.sqlite3");
        let service = FfiDownloadControlService::open(path.to_string_lossy().into_owned()).unwrap();
        let other = LibraryStore::open(&path).unwrap();

        let original = fixture(DownloadState::Downloading);
        other.save_download_snapshot(&original).unwrap();
        let mut stale_cancel = original.clone();
        stale_cancel.state = DownloadState::Canceled;

        let mut paused = original.clone();
        paused.state = DownloadState::Paused;
        other.save_download_snapshot(&paused).unwrap();
        let conflict = service
            .save_if_unchanged(&original, &stale_cancel)
            .unwrap_err();
        assert!(conflict.retryable);
        assert_eq!(other.load_download_snapshots().unwrap(), vec![paused]);

        let verifying = fixture(DownloadState::Verifying);
        other.save_download_snapshot(&verifying).unwrap();
        let mut stale_pause = verifying.clone();
        stale_pause.state = DownloadState::Paused;
        let mut completed = verifying.clone();
        completed.state = DownloadState::Completed;
        other.save_download_snapshot(&completed).unwrap();
        assert!(service.save_if_unchanged(&verifying, &stale_pause).is_err());
        assert_eq!(other.load_download_snapshots().unwrap(), vec![completed]);
    }

    #[test]
    fn stale_retry_cannot_reset_an_already_reclaimed_job() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("retry.sqlite3");
        let service = FfiDownloadControlService::open(path.to_string_lossy().into_owned()).unwrap();
        let other = LibraryStore::open(&path).unwrap();
        let failed = fixture(DownloadState::Failed);
        other.save_download_snapshot(&failed).unwrap();
        let mut stale_retry = failed.clone();
        stale_retry.state = DownloadState::Queued;
        stale_retry.attempt = 0;

        let mut reclaimed = failed.clone();
        reclaimed.state = DownloadState::Resolving;
        reclaimed.attempt = 3;
        other.save_download_snapshot(&reclaimed).unwrap();

        assert!(service.save_if_unchanged(&failed, &stale_retry).is_err());
        assert_eq!(other.load_download_snapshots().unwrap(), vec![reclaimed]);
    }

    /// A worker saving progress between a control's read and its write must not turn the
    /// viewer's Pause or Cancel into an error.
    #[test]
    fn a_progress_write_during_a_control_does_not_fail_it() {
        for next in [DownloadState::Paused, DownloadState::Canceled] {
            let dir = tempfile::tempdir().unwrap();
            let path = dir.path().join("progress.sqlite3");
            let service =
                FfiDownloadControlService::open(path.to_string_lossy().into_owned()).unwrap();
            let worker = LibraryStore::open(&path).unwrap();
            let mut row = fixture(DownloadState::Downloading);
            worker.save_download_snapshot(&row).unwrap();

            let mut reads = 0;
            let updated = service.transition_observed(&row.job_id.clone(), next, || {
                reads += 1;
                if reads == 1 {
                    row.bytes_downloaded = 64;
                    worker.save_download_snapshot(&row).unwrap();
                }
            });

            assert!(updated.unwrap(), "{next:?}");
            assert_eq!(reads, 2);
            row.state = next;
            assert_eq!(worker.load_download_snapshots().unwrap(), vec![row]);
        }
    }

    /// The newer row decides: a download that finished in between cannot be paused.
    #[test]
    fn a_completion_during_a_control_refuses_it() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("completion.sqlite3");
        let service = FfiDownloadControlService::open(path.to_string_lossy().into_owned()).unwrap();
        let worker = LibraryStore::open(&path).unwrap();
        let mut row = fixture(DownloadState::Verifying);
        worker.save_download_snapshot(&row).unwrap();
        let job_id = row.job_id.clone();

        let result = service.transition_observed(&job_id, DownloadState::Paused, || {
            row.state = DownloadState::Completed;
            worker.save_download_snapshot(&row).unwrap();
        });

        assert!(result.is_err());
        assert_eq!(worker.load_download_snapshots().unwrap(), vec![row]);
    }

    #[test]
    fn valid_controls_still_persist_through_atomic_update() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("valid.sqlite3");
        let service = FfiDownloadControlService::open(path.to_string_lossy().into_owned()).unwrap();
        let other = LibraryStore::open(&path).unwrap();
        other
            .save_download_snapshot(&fixture(DownloadState::Queued))
            .unwrap();
        assert!(service.pause("competing-control".into()).updated);
        assert_eq!(
            other.load_download_snapshots().unwrap()[0].state,
            DownloadState::Paused
        );
        assert!(service.resume("competing-control".into()).updated);
        assert!(service.cancel("competing-control".into()).updated);
        assert_eq!(
            other.load_download_snapshots().unwrap()[0].state,
            DownloadState::Canceled
        );
    }

    #[test]
    fn explicit_retry_starts_a_fresh_retry_budget() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("retry-budget.sqlite3");
        let service = FfiDownloadControlService::open(path.to_string_lossy().into_owned()).unwrap();
        let library = LibraryStore::open(&path).unwrap();
        let mut failed = fixture(DownloadState::Failed);
        failed.attempt = 9;
        library.save_download_snapshot(&failed).unwrap();
        library.set_retry_budget_offset(&failed.job_id, 5).unwrap();

        assert!(service.retry_inner(&failed.job_id).unwrap());

        let durable = library.load_download_snapshots().unwrap().remove(0);
        assert_eq!(durable.state, DownloadState::Queued);
        assert_eq!(durable.attempt, 0);
        assert_eq!(library.retry_budget_offset(&failed.job_id).unwrap(), 0);
    }
}
