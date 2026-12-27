use super::*;

impl LibraryStore {
    /// Claims of `job_id` that no longer count against its retry budget.
    pub(crate) fn retry_budget_offset(&self, job_id: &str) -> Result<u32, CoreError> {
        let offset: Option<i64> = self
            .connection()?
            .query_row(
                "SELECT attempt_offset FROM download_retry_budgets WHERE job_id=?1",
                [job_id],
                |row| row.get(0),
            )
            .optional()
            .map_err(db_error)?;
        Ok(offset.map_or(0, |value| u32::try_from(value.max(0)).unwrap_or(u32::MAX)))
    }

    pub(crate) fn set_retry_budget_offset(
        &self,
        job_id: &str,
        offset: u32,
    ) -> Result<(), CoreError> {
        self.connection()?
            .execute(
                "INSERT INTO download_retry_budgets(job_id, attempt_offset) VALUES(?1, ?2)
                 ON CONFLICT(job_id) DO UPDATE SET attempt_offset=excluded.attempt_offset",
                params![job_id, i64::from(offset)],
            )
            .map_err(db_error)?;
        Ok(())
    }

    /// Library-relative asset paths of a job's persisted executable plan. `None` when the
    /// plan is absent or unreadable, so callers can fail safe instead of guessing.
    pub(crate) fn planned_asset_paths(
        &self,
        job_id: &str,
    ) -> Result<Option<Vec<String>>, CoreError> {
        Ok(self.persisted_plan(job_id)?.map(asset_paths))
    }

    /// Library-relative path of the artwork a queue row may show: the Library's own file
    /// for a finished video or for one of its audio languages, otherwise the one the job's
    /// plan stores. The file may not exist yet. `None` rather than an error, because
    /// artwork must never hide the queue.
    pub(crate) fn download_thumbnail_path(&self, job_id: &str) -> Option<String> {
        let language = crate::subtitle::parse_attached_job_id(job_id);
        let item_id = language.as_ref().map_or(job_id, |job| job.item_id.as_str());
        let stored = self.get(item_id).ok().flatten().and_then(|item| {
            crate::offline_thumbnail_asset(&item).map(|asset| asset.relative_path.clone())
        });
        stored
            .or_else(|| {
                let plan = self.persisted_plan(job_id).ok().flatten()?;
                plan.assets
                    .into_iter()
                    .find(|asset| asset.kind == crate::MediaKind::Thumbnail)
                    .map(|asset| asset.relative_path)
            })
            .filter(|path| crate::security::validate_relative_library_path(path).is_ok())
    }

    fn persisted_plan(&self, job_id: &str) -> Result<Option<crate::DownloadPlan>, CoreError> {
        load_plan(&*self.connection()?, job_id)
    }

    pub(crate) fn clear_retry_budget_offset(&self, job_id: &str) -> Result<(), CoreError> {
        for table in ["download_retry_budgets", "download_link_refreshes"] {
            self.connection()?
                .execute(&format!("DELETE FROM {table} WHERE job_id=?1"), [job_id])
                .map_err(db_error)?;
        }
        Ok(())
    }

    /// Delete every durable record of a finished download (queue row, executable plan,
    /// presentation, retry budget, staging), but only while its queue row is still in
    /// `expected` state: a stale read must never discard a download another worker or
    /// control has since moved on. Returns whether the records were deleted.
    pub(crate) fn discard_download_records_if_state(
        &self,
        job_id: &str,
        expected: crate::DownloadState,
    ) -> Result<bool, CoreError> {
        let mut connection = self.connection()?;
        let transaction = connection.transaction().map_err(db_error)?;
        if !discard_records(&transaction, job_id, expected)? {
            return Ok(false);
        }
        transaction.commit().map_err(db_error)?;
        Ok(true)
    }

    /// Deletes every record of a failed or canceled download, after `delete_files` has
    /// removed what it wrote. `delete_files` gets the plan's paths, each with whether the
    /// Library holds that file. Everything happens under one write transaction, so a retry
    /// or a new enqueue cannot start in between, and a failure to delete keeps the row.
    /// `false` when there is no such download; an unfinished or completed one is refused.
    pub(crate) fn remove_stopped_download(
        &self,
        job_id: &str,
        delete_files: impl FnOnce(&[(String, bool)]) -> Result<(), CoreError>,
    ) -> Result<bool, CoreError> {
        let planned = self.planned_asset_paths(job_id)?.unwrap_or_default();
        let failed = serde_json::to_string(&crate::DownloadState::Failed).map_err(json_error)?;
        let canceled =
            serde_json::to_string(&crate::DownloadState::Canceled).map_err(json_error)?;
        let mut connection = self.connection()?;
        let transaction = connection
            .transaction_with_behavior(TransactionBehavior::Immediate)
            .map_err(db_error)?;
        let deleted = transaction
            .execute(
                "DELETE FROM download_jobs WHERE job_id=?1 AND state_json IN (?2, ?3)",
                params![job_id, failed, canceled],
            )
            .map_err(db_error)?;
        if deleted == 0 {
            let exists: bool = transaction
                .query_row(
                    "SELECT EXISTS(SELECT 1 FROM download_jobs WHERE job_id=?1)",
                    [job_id],
                    |row| row.get(0),
                )
                .map_err(db_error)?;
            if exists {
                return Err(CoreError::new(
                    ErrorKind::InvalidInput,
                    "only a failed or canceled download can be removed",
                    false,
                ));
            }
            return Ok(false);
        }
        let mut files = Vec::with_capacity(planned.len());
        for path in planned {
            let stored = transaction
                .query_row(
                    "SELECT EXISTS(SELECT 1 FROM assets WHERE relative_path=?1)",
                    [&path],
                    |row| row.get(0),
                )
                .map_err(db_error)?;
            files.push((path, stored));
        }
        delete_job_side_records(&transaction, job_id)?;
        delete_files(&files)?;
        transaction.commit().map_err(db_error)?;
        Ok(true)
    }

    /// Whether a Library item holds the file at `relative_path`.
    pub(crate) fn stores_asset_path(&self, relative_path: &str) -> Result<bool, CoreError> {
        self.connection()?
            .query_row(
                "SELECT EXISTS(SELECT 1 FROM assets WHERE relative_path=?1)",
                [relative_path],
                |row| row.get(0),
            )
            .map_err(db_error)
    }

    pub fn save_download_snapshot(
        &self,
        snapshot: &DurableDownloadSnapshot,
    ) -> Result<(), CoreError> {
        let state = serde_json::to_string(&snapshot.state).map_err(json_error)?;
        let error = snapshot
            .last_error
            .as_ref()
            .map(serde_json::to_string)
            .transpose()
            .map_err(json_error)?;
        self.connection()?
            .execute(
                "INSERT INTO download_jobs(job_id, state_json, bytes_downloaded, total_bytes,
                     attempt, retry_at_epoch_ms, error_json)
                 VALUES(?1, ?2, ?3, ?4, ?5, ?6, ?7)
                 ON CONFLICT(job_id) DO UPDATE SET
                   state_json=excluded.state_json,
                   bytes_downloaded=excluded.bytes_downloaded,
                   total_bytes=excluded.total_bytes,
                   attempt=excluded.attempt,
                   retry_at_epoch_ms=excluded.retry_at_epoch_ms,
                   error_json=excluded.error_json",
                params![
                    snapshot.job_id,
                    state,
                    to_i64(snapshot.bytes_downloaded)?,
                    snapshot.total_bytes.map(to_i64).transpose()?,
                    i64::from(snapshot.attempt),
                    snapshot.retry_at_epoch_ms.map(to_i64).transpose()?,
                    error
                ],
            )
            .map_err(db_error)?;
        Ok(())
    }

    /// Enqueue a new queue-only job without replacing a concurrently created
    /// or already active job with the same identifier.
    pub(crate) fn insert_download_snapshot_if_absent(
        &self,
        snapshot: &DurableDownloadSnapshot,
    ) -> Result<bool, CoreError> {
        let state = serde_json::to_string(&snapshot.state).map_err(json_error)?;
        let error = snapshot
            .last_error
            .as_ref()
            .map(serde_json::to_string)
            .transpose()
            .map_err(json_error)?;
        let changed = self
            .connection()?
            .execute(
                "INSERT INTO download_jobs (job_id, state_json, bytes_downloaded,
                 total_bytes, attempt, retry_at_epoch_ms, error_json)
                 VALUES(?1, ?2, ?3, ?4, ?5, ?6, ?7)
                 ON CONFLICT(job_id) DO NOTHING",
                params![
                    snapshot.job_id,
                    state,
                    to_i64(snapshot.bytes_downloaded)?,
                    snapshot.total_bytes.map(to_i64).transpose()?,
                    i64::from(snapshot.attempt),
                    snapshot.retry_at_epoch_ms.map(to_i64).transpose()?,
                    error
                ],
            )
            .map_err(db_error)?;
        Ok(changed == 1)
    }

    /// Atomically replace a previously observed durable row. Other SQLite connections
    /// (for example foreground and user-initiated Android workers) may have claimed or
    /// paused the job after it was read. A stale observation must never overwrite them.
    pub(crate) fn replace_download_snapshot_if_unchanged(
        &self,
        previous: &DurableDownloadSnapshot,
        next: &DurableDownloadSnapshot,
    ) -> Result<bool, CoreError> {
        if previous.job_id != next.job_id {
            return Err(CoreError::new(
                ErrorKind::InvalidInput,
                "durable download compare-and-swap cannot change job identity",
                false,
            ));
        }
        let previous_state = serde_json::to_string(&previous.state).map_err(json_error)?;
        let next_state = serde_json::to_string(&next.state).map_err(json_error)?;
        let previous_error = previous
            .last_error
            .as_ref()
            .map(serde_json::to_string)
            .transpose()
            .map_err(json_error)?;
        let next_error = next
            .last_error
            .as_ref()
            .map(serde_json::to_string)
            .transpose()
            .map_err(json_error)?;

        let changed = self
            .connection()?
            .execute(
                "UPDATE download_jobs SET state_json=?1, bytes_downloaded=?2,
                total_bytes=?3, attempt=?4, retry_at_epoch_ms=?5, error_json=?6
             WHERE job_id=?7 AND state_json=?8 AND bytes_downloaded=?9
                AND total_bytes IS ?10 AND attempt=?11
                AND retry_at_epoch_ms IS ?12 AND error_json IS ?13",
                params![
                    next_state,
                    to_i64(next.bytes_downloaded)?,
                    next.total_bytes.map(to_i64).transpose()?,
                    i64::from(next.attempt),
                    next.retry_at_epoch_ms.map(to_i64).transpose()?,
                    next_error,
                    next.job_id,
                    previous_state,
                    to_i64(previous.bytes_downloaded)?,
                    previous.total_bytes.map(to_i64).transpose()?,
                    i64::from(previous.attempt),
                    previous.retry_at_epoch_ms.map(to_i64).transpose()?,
                    previous_error,
                ],
            )
            .map_err(db_error)?;
        Ok(changed == 1)
    }

    pub fn load_download_snapshots(&self) -> Result<Vec<DurableDownloadSnapshot>, CoreError> {
        load_snapshots(&*self.connection()?)
    }

    pub(crate) fn discard_staged_assets(&self, job_id: &str) -> Result<(), CoreError> {
        self.connection()?
            .execute("DELETE FROM staged_assets WHERE job_id=?1", [job_id])
            .map_err(db_error)?;
        Ok(())
    }

    pub fn staged_job_ids(&self) -> Result<Vec<String>, CoreError> {
        let connection = self.connection()?;
        let mut statement = connection
            .prepare("SELECT DISTINCT job_id FROM staged_assets ORDER BY job_id")
            .map_err(db_error)?;
        let rows = statement
            .query_map([], |row| row.get(0))
            .map_err(db_error)?;
        rows.collect::<Result<Vec<_>, _>>().map_err(db_error)
    }
}

/// Everything kept beside a `download_jobs` row.
pub(super) fn delete_job_side_records(
    transaction: &Transaction<'_>,
    job_id: &str,
) -> Result<(), CoreError> {
    for table in [
        "download_retry_budgets",
        "download_link_refreshes",
        "staged_assets",
    ] {
        transaction
            .execute(&format!("DELETE FROM {table} WHERE job_id=?1"), [job_id])
            .map_err(db_error)?;
    }
    // Owned by DurableDownloadWorkStore, which may never have opened this database.
    for table in ["download_work_items", "download_presentations"] {
        let exists: bool = transaction
            .query_row(
                "SELECT EXISTS(SELECT 1 FROM sqlite_master WHERE type='table' AND name=?1)",
                [table],
                |row| row.get(0),
            )
            .map_err(db_error)?;
        if exists {
            transaction
                .execute(&format!("DELETE FROM {table} WHERE job_id=?1"), [job_id])
                .map_err(db_error)?;
        }
    }
    Ok(())
}

pub(super) fn load_snapshots(
    connection: &Connection,
) -> Result<Vec<DurableDownloadSnapshot>, CoreError> {
    let mut statement = connection
        .prepare(
            "SELECT job_id, state_json, bytes_downloaded, total_bytes, attempt,
                    retry_at_epoch_ms, error_json
             FROM download_jobs ORDER BY job_id",
        )
        .map_err(db_error)?;
    let rows = statement
        .query_map([], |row| {
            let state_json: String = row.get(1)?;
            let error_json: Option<String> = row.get(6)?;
            let state = serde_json::from_str::<DownloadState>(&state_json).map_err(|error| {
                rusqlite::Error::FromSqlConversionFailure(
                    1,
                    rusqlite::types::Type::Text,
                    Box::new(error),
                )
            })?;
            let last_error = error_json
                .map(|value| serde_json::from_str(&value))
                .transpose()
                .map_err(|error| {
                    rusqlite::Error::FromSqlConversionFailure(
                        6,
                        rusqlite::types::Type::Text,
                        Box::new(error),
                    )
                })?;
            Ok(DurableDownloadSnapshot {
                job_id: row.get(0)?,
                state,
                bytes_downloaded: from_i64(row.get(2)?)?,
                total_bytes: row.get::<_, Option<i64>>(3)?.map(from_i64).transpose()?,
                attempt: u32::try_from(row.get::<_, i64>(4)?).map_err(|error| {
                    rusqlite::Error::FromSqlConversionFailure(
                        4,
                        rusqlite::types::Type::Integer,
                        Box::new(error),
                    )
                })?,
                retry_at_epoch_ms: row.get::<_, Option<i64>>(5)?.map(from_i64).transpose()?,
                last_error,
            })
        })
        .map_err(db_error)?;
    rows.collect::<Result<Vec<_>, _>>().map_err(db_error)
}

/// The persisted executable plan of a job, `None` when it is absent or unreadable.
pub(super) fn load_plan(
    connection: &Connection,
    job_id: &str,
) -> Result<Option<crate::DownloadPlan>, CoreError> {
    let has_work_table: i64 = connection
        .query_row(
            "SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name='download_work_items'",
            [],
            |row| row.get(0),
        )
        .map_err(db_error)?;
    if has_work_table == 0 {
        return Ok(None);
    }
    let plan_json: Option<String> = connection
        .query_row(
            "SELECT plan_json FROM download_work_items WHERE job_id=?1",
            [job_id],
            |row| row.get(0),
        )
        .optional()
        .map_err(db_error)?;
    let Some(plan_json) = plan_json else {
        return Ok(None);
    };
    Ok(serde_json::from_str::<crate::DownloadPlan>(&plan_json).ok())
}

pub(super) fn asset_paths(plan: crate::DownloadPlan) -> Vec<String> {
    plan.assets
        .into_iter()
        .map(|asset| asset.relative_path)
        .collect()
}

/// Deletes a download's records if its queue row is still in `expected` state.
pub(super) fn discard_records(
    transaction: &Transaction<'_>,
    job_id: &str,
    expected: DownloadState,
) -> Result<bool, CoreError> {
    let expected_json = serde_json::to_string(&expected).map_err(json_error)?;
    let deleted = transaction
        .execute(
            "DELETE FROM download_jobs WHERE job_id=?1 AND state_json=?2",
            params![job_id, expected_json],
        )
        .map_err(db_error)?;
    if deleted == 0 {
        return Ok(false);
    }
    delete_job_side_records(transaction, job_id)?;
    Ok(true)
}
