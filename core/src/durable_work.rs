use crate::{CoreError, DownloadPlan, ErrorKind};
use rusqlite::{Connection, OptionalExtension, params};
use std::path::Path;
use std::sync::{Arc, Mutex, MutexGuard};

/// Also run by the library store when a worker creates an audio language download.
pub(crate) const WORK_SCHEMA: &str = "CREATE TABLE IF NOT EXISTS download_work_items (
                   job_id TEXT PRIMARY KEY,
                   plan_json TEXT NOT NULL,
                   created_at_epoch_ms INTEGER NOT NULL
                 );
                 CREATE TABLE IF NOT EXISTS download_presentations (
                   job_id TEXT PRIMARY KEY,
                   display_title TEXT NOT NULL
                 );";

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DurableDownloadWorkItem {
    pub job_id: String,
    pub plan: DownloadPlan,
    pub created_at_epoch_ms: u64,
}

/// Process-death-safe executable work-plan storage used by Android runtime launch points.
///
/// Queue state remains authoritative for eligibility/control. The presentation table deliberately
/// outlives executable work deletion so completed Downloads rows retain resolved metadata after the
/// worker has discarded the no-longer-executable plan.
#[derive(Debug, Clone)]
pub struct DurableDownloadWorkStore {
    connection: Arc<Mutex<Connection>>,
}

impl DurableDownloadWorkStore {
    pub fn open(path: impl AsRef<Path>) -> Result<Self, CoreError> {
        let connection = Connection::open(path).map_err(db_error)?;
        connection.execute_batch(WORK_SCHEMA).map_err(db_error)?;
        Ok(Self {
            connection: Arc::new(Mutex::new(connection)),
        })
    }

    fn connection(&self) -> Result<MutexGuard<'_, Connection>, CoreError> {
        self.connection.lock().map_err(|_| {
            CoreError::new(
                ErrorKind::Persistence,
                "download work database lock poisoned",
                false,
            )
        })
    }

    pub fn save(&self, work: &DurableDownloadWorkItem) -> Result<(), CoreError> {
        if work.job_id.trim().is_empty() {
            return Err(CoreError::new(
                ErrorKind::InvalidInput,
                "download work job id must not be empty",
                false,
            ));
        }
        if !work.plan.assets.iter().any(|asset| {
            matches!(
                asset.kind,
                crate::MediaKind::Video | crate::MediaKind::Audio
            )
        }) && crate::parse_subtitle_job_id(&work.job_id).is_none()
        {
            return Err(CoreError::new(
                ErrorKind::NoCompatibleFormat,
                "download plan contains no playable media assets",
                false,
            ));
        }
        let plan_json = serde_json::to_string(&work.plan).map_err(json_error)?;
        // Work execution and its user-facing display metadata must never drift apart.
        // If either write fails (for example, storage exhaustion), roll back both.
        let mut connection = self.connection()?;
        let transaction = connection.transaction().map_err(db_error)?;
        transaction
            .execute(
                "INSERT INTO download_work_items(job_id, plan_json, created_at_epoch_ms)
                 VALUES(?1, ?2, ?3)
                 ON CONFLICT(job_id) DO UPDATE SET
                   plan_json=excluded.plan_json,
                   created_at_epoch_ms=excluded.created_at_epoch_ms",
                params![work.job_id, plan_json, to_i64(work.created_at_epoch_ms)?],
            )
            .map_err(db_error)?;
        transaction
            .execute(
                "INSERT INTO download_presentations(job_id, display_title)
                 VALUES(?1, ?2)
                 ON CONFLICT(job_id) DO UPDATE SET display_title=excluded.display_title",
                params![work.job_id, work.plan.title],
            )
            .map_err(db_error)?;
        transaction.commit().map_err(db_error)
    }

    /// Atomically create an executable plan, its presentation, and its queue
    /// entry. Duplicate job IDs are no-ops, never plan/queue overwrites.
    pub fn enqueue_if_absent(&self, work: &DurableDownloadWorkItem) -> Result<bool, CoreError> {
        self.enqueue_if(work, |_| Ok(true))
    }

    /// Queues an audio language download only if, in the same transaction, its video is
    /// still in the Library and (for a repair) still stores `asset_id`.
    pub(crate) fn enqueue_language_if_stored(
        &self,
        work: &DurableDownloadWorkItem,
        item_id: &str,
        asset_id: Option<&str>,
    ) -> Result<bool, CoreError> {
        self.enqueue_if(work, |connection| {
            connection
                .query_row(
                    "SELECT EXISTS(SELECT 1 FROM library_items
                                   WHERE item_id=?1 AND completed=1)
                        AND (?2 IS NULL OR EXISTS(SELECT 1 FROM assets
                                   WHERE item_id=?1 AND asset_id=?2))",
                    params![item_id, asset_id],
                    |row| row.get(0),
                )
                .map_err(db_error)
        })
    }

    /// `still_wanted` runs after the write lock is taken; `false` rolls everything back.
    fn enqueue_if(
        &self,
        work: &DurableDownloadWorkItem,
        still_wanted: impl FnOnce(&Connection) -> Result<bool, CoreError>,
    ) -> Result<bool, CoreError> {
        if work.job_id.trim().is_empty() {
            return Err(CoreError::new(
                ErrorKind::InvalidInput,
                "download work job id must not be empty",
                false,
            ));
        }
        if !work.plan.assets.iter().any(|asset| {
            matches!(
                asset.kind,
                crate::MediaKind::Video | crate::MediaKind::Audio
            )
        }) && crate::parse_subtitle_job_id(&work.job_id).is_none()
        {
            return Err(CoreError::new(
                ErrorKind::NoCompatibleFormat,
                "download plan contains no playable media assets",
                false,
            ));
        }
        let plan_json = serde_json::to_string(&work.plan).map_err(json_error)?;
        let queued_json =
            serde_json::to_string(&crate::DownloadState::Queued).map_err(json_error)?;
        let mut connection = self.connection()?;
        let transaction = connection.transaction().map_err(db_error)?;
        let inserted = transaction
            .execute(
                "INSERT INTO download_jobs
                 (job_id, state_json, bytes_downloaded, total_bytes, attempt,
                  retry_at_epoch_ms, error_json)
                 VALUES(?1, ?2, 0, ?3, 0, NULL, NULL)
                 ON CONFLICT(job_id) DO NOTHING",
                params![
                    work.job_id,
                    queued_json,
                    work.plan.quality.estimated_bytes.map(to_i64).transpose()?
                ],
            )
            .map_err(db_error)?;
        if inserted == 0 || !still_wanted(&transaction)? {
            return Ok(false);
        }
        transaction
            .execute(
                "INSERT INTO download_work_items(job_id, plan_json, created_at_epoch_ms)
                 VALUES(?1, ?2, ?3)",
                params![work.job_id, plan_json, to_i64(work.created_at_epoch_ms)?],
            )
            .map_err(db_error)?;
        transaction
            .execute(
                "INSERT INTO download_presentations(job_id, display_title)
                 VALUES(?1, ?2)",
                params![work.job_id, work.plan.title],
            )
            .map_err(db_error)?;
        transaction.commit().map_err(db_error)?;
        Ok(true)
    }

    /// Load only the requested executable plan. A malformed unrelated row
    /// must not prevent another durable job from running or being rescheduled.
    pub fn load_one(&self, job_id: &str) -> Result<Option<DurableDownloadWorkItem>, CoreError> {
        let connection = self.connection()?;
        let row = connection
            .query_row(
                "SELECT plan_json, created_at_epoch_ms FROM download_work_items WHERE job_id=?1",
                [job_id],
                |row| Ok((row.get::<_, String>(0)?, row.get::<_, i64>(1)?)),
            )
            .optional()
            .map_err(db_error)?;
        row.map(|(plan_json, created_at_epoch_ms)| {
            Ok(DurableDownloadWorkItem {
                job_id: job_id.to_owned(),
                // Invalid executable JSON is a permanent bad plan, not a
                // transient SQLite fault. Keep these failures distinguishable.
                plan: serde_json::from_str(&plan_json).map_err(|_| {
                    CoreError::new(
                        ErrorKind::InvalidInput,
                        "Persisted executable download plan is malformed",
                        false,
                    )
                })?,
                created_at_epoch_ms: u64::try_from(created_at_epoch_ms).map_err(|_| {
                    CoreError::new(
                        ErrorKind::Persistence,
                        "negative created_at_epoch_ms in durable download work",
                        false,
                    )
                })?,
            })
        })
        .transpose()
    }

    pub fn load_all(&self) -> Result<Vec<DurableDownloadWorkItem>, CoreError> {
        let connection = self.connection()?;
        let mut statement = connection
            .prepare(
                "SELECT job_id, plan_json, created_at_epoch_ms
                 FROM download_work_items ORDER BY job_id",
            )
            .map_err(db_error)?;
        let rows = statement
            .query_map([], |row| {
                Ok((
                    row.get::<_, String>(0)?,
                    row.get::<_, String>(1)?,
                    row.get::<_, i64>(2)?,
                ))
            })
            .map_err(db_error)?;
        let mut work = Vec::new();
        for row in rows {
            let (job_id, plan_json, created_at_epoch_ms) = row.map_err(db_error)?;
            work.push(DurableDownloadWorkItem {
                job_id,
                plan: serde_json::from_str(&plan_json).map_err(json_error)?,
                created_at_epoch_ms: u64::try_from(created_at_epoch_ms).map_err(|_| {
                    CoreError::new(
                        ErrorKind::Persistence,
                        "negative created_at_epoch_ms in durable download work",
                        false,
                    )
                })?,
            });
        }
        Ok(work)
    }

    pub fn load_presentations(&self) -> Result<Vec<(String, String)>, CoreError> {
        let connection = self.connection()?;
        let mut statement = connection
            .prepare("SELECT job_id, display_title FROM download_presentations ORDER BY job_id")
            .map_err(db_error)?;
        let rows = statement
            .query_map([], |row| {
                Ok((row.get::<_, String>(0)?, row.get::<_, String>(1)?))
            })
            .map_err(db_error)?;
        rows.map(|row| row.map_err(db_error)).collect()
    }

    pub fn delete(&self, job_id: &str) -> Result<bool, CoreError> {
        let changed = self
            .connection()?
            .execute("DELETE FROM download_work_items WHERE job_id=?1", [job_id])
            .map_err(db_error)?;
        Ok(changed == 1)
    }
}

fn to_i64(value: u64) -> Result<i64, CoreError> {
    i64::try_from(value).map_err(|_| {
        CoreError::new(
            ErrorKind::Persistence,
            "download work integer exceeds SQLite range",
            false,
        )
    })
}

fn db_error(error: rusqlite::Error) -> CoreError {
    let retryable = crate::persistence::is_temporary(&error);
    CoreError::new(ErrorKind::Persistence, error.to_string(), retryable)
}

fn json_error(error: serde_json::Error) -> CoreError {
    CoreError::new(ErrorKind::Persistence, error.to_string(), false)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{Compatibility, DownloadPlanAsset, MediaKind, QualityChoice, SourceIdentity};
    use tempfile::tempdir;

    fn work() -> DurableDownloadWorkItem {
        DurableDownloadWorkItem {
            job_id: "fixture-job".into(),
            plan: DownloadPlan {
                source: SourceIdentity::new("fixture", "media-1"),
                title: "Fixture".into(),
                duration_ms: Some(42_000),
                quality: QualityChoice {
                    choice_id: "720p".into(),
                    label: "720p".into(),
                    estimated_bytes: Some(37),
                    video_height: Some(720),
                    audio_only: false,
                    compatibility: Compatibility::Preferred,
                },
                assets: vec![DownloadPlanAsset {
                    stream_identity: None,
                    audio_label: None,
                    asset_id: "video".into(),
                    kind: MediaKind::Video,
                    url: "http://127.0.0.1/fixture".into(),
                    relative_path: "items/fixture/video.mp4".into(),
                    expected_bytes: Some(37),
                    expected_sha256: None,
                    mime_type: Some("video/mp4".into()),
                }],
            },
            created_at_epoch_ms: 1234,
        }
    }

    #[test]
    fn empty_asset_plan_is_rejected_before_work_or_presentation_is_persisted() {
        let temp = tempdir().unwrap();
        let database = temp.path().join("library.sqlite3");
        let store = DurableDownloadWorkStore::open(&database).unwrap();
        let mut item = work();
        item.plan.assets.clear();

        let error = store.save(&item).unwrap_err();
        assert_eq!(error.kind, ErrorKind::NoCompatibleFormat);
        assert!(store.load_all().unwrap().is_empty());
        assert!(store.load_presentations().unwrap().is_empty());
    }

    #[test]
    fn thumbnail_only_plan_cannot_be_persisted_as_executable_media() {
        let temp = tempdir().unwrap();
        let database = temp.path().join("library.sqlite3");
        let store = DurableDownloadWorkStore::open(&database).unwrap();
        let mut item = work();
        item.plan.assets[0].kind = MediaKind::Thumbnail;

        let error = store.save(&item).unwrap_err();
        assert_eq!(error.kind, ErrorKind::NoCompatibleFormat);
        assert!(store.load_all().unwrap().is_empty());
        assert!(store.load_presentations().unwrap().is_empty());
    }

    #[test]
    fn atomic_enqueue_rejects_duplicate_without_changing_plan_or_queue() {
        let temp = tempdir().unwrap();
        let database = temp.path().join("library.sqlite3");
        let library = crate::LibraryStore::open(&database).unwrap();
        let first = work();
        let a = DurableDownloadWorkStore::open(&database).unwrap();
        let b = DurableDownloadWorkStore::open(&database).unwrap();
        assert!(a.enqueue_if_absent(&first).unwrap());
        let mut competing = first.clone();
        competing.plan.title = "Incorrect duplicate".into();
        assert!(!b.enqueue_if_absent(&competing).unwrap());
        assert_eq!(a.load_all().unwrap(), vec![first]);
        assert_eq!(
            b.load_presentations().unwrap(),
            vec![("fixture-job".into(), "Fixture".into())]
        );
        let queue = library.load_download_snapshots().unwrap();
        assert_eq!(queue.len(), 1);
        assert_eq!(queue[0].state, crate::DownloadState::Queued);
        assert_eq!(queue[0].attempt, 0);
    }

    #[test]
    fn targeted_load_isolates_an_unrelated_corrupt_plan() {
        let temp = tempdir().unwrap();
        let store = DurableDownloadWorkStore::open(temp.path().join("library.sqlite3")).unwrap();
        let expected = work();
        store.save(&expected).unwrap();
        {
            let connection = store.connection().unwrap();
            connection
                .execute(
                    "INSERT INTO download_work_items(job_id, plan_json, created_at_epoch_ms) VALUES(?1, ?2, ?3)",
                    params!["corrupt-job", "{not-json", 99_i64],
                )
                .unwrap();
        }
        assert!(store.load_all().is_err());
        assert_eq!(store.load_one(&expected.job_id).unwrap(), Some(expected));
        assert!(store.load_one("missing-job").unwrap().is_none());
        assert_eq!(
            store.load_one("corrupt-job").unwrap_err().kind,
            ErrorKind::InvalidInput
        );
    }

    #[test]
    fn executable_work_plan_survives_reopen_and_can_be_deleted() {
        let temp = tempdir().unwrap();
        let database = temp.path().join("library.sqlite3");
        let expected = work();

        DurableDownloadWorkStore::open(&database)
            .unwrap()
            .save(&expected)
            .unwrap();

        let reopened = DurableDownloadWorkStore::open(&database).unwrap();
        assert_eq!(reopened.load_all().unwrap(), vec![expected.clone()]);
        assert_eq!(
            reopened.load_presentations().unwrap(),
            vec![("fixture-job".into(), "Fixture".into())]
        );
        assert!(reopened.delete(&expected.job_id).unwrap());
        assert!(reopened.load_all().unwrap().is_empty());
        assert_eq!(
            reopened.load_presentations().unwrap(),
            vec![("fixture-job".into(), "Fixture".into())]
        );
    }

    #[test]
    fn failed_presentation_write_rolls_back_executable_plan() {
        let temp = tempdir().unwrap();
        let store = DurableDownloadWorkStore::open(temp.path().join("library.sqlite3")).unwrap();
        {
            let connection = store.connection().unwrap();
            connection
                .execute_batch(
                    "CREATE TRIGGER reject_presentation
                 BEFORE INSERT ON download_presentations
                 BEGIN SELECT RAISE(ABORT, 'simulated presentation write failure'); END;",
                )
                .unwrap();
        }

        let error = store.save(&work()).unwrap_err();
        assert_eq!(error.kind, ErrorKind::Persistence);
        assert!(store.load_all().unwrap().is_empty());
        assert!(store.load_presentations().unwrap().is_empty());
    }

    #[test]
    fn rejects_blank_job_identity() {
        let temp = tempdir().unwrap();
        let mut invalid = work();
        invalid.job_id = " ".into();
        let error = DurableDownloadWorkStore::open(temp.path().join("library.sqlite3"))
            .unwrap()
            .save(&invalid)
            .unwrap_err();
        assert_eq!(error.kind, ErrorKind::InvalidInput);
    }
}
