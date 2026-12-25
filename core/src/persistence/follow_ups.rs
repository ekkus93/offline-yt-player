use super::*;
use crate::DownloadPlan;

/// A download the worker records while completing another: one audio language that failed.
#[derive(Debug, Clone)]
pub(crate) struct FollowUpDownload {
    pub snapshot: DurableDownloadSnapshot,
    pub plan: DownloadPlan,
    pub created_at_epoch_ms: u64,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) enum AttachOutcome {
    Attached,
    /// The queue row moved on since it was read; nothing was written.
    Superseded,
    /// The item was removed from the Library; nothing was written.
    ItemMissing,
    /// A repair found the language removed from the item; nothing was written.
    LanguageRemoved,
}

/// An existing download with the same id is left alone, with its plan and state.
pub(super) fn insert_follow_up(
    transaction: &Transaction<'_>,
    follow_up: &FollowUpDownload,
) -> Result<(), CoreError> {
    let snapshot = &follow_up.snapshot;
    transaction
        .execute_batch(crate::durable_work::WORK_SCHEMA)
        .map_err(db_error)?;
    let inserted = transaction
        .execute(
            "INSERT INTO download_jobs (job_id, state_json, bytes_downloaded,
             total_bytes, attempt, retry_at_epoch_ms, error_json)
             VALUES(?1, ?2, ?3, ?4, ?5, ?6, ?7)
             ON CONFLICT(job_id) DO NOTHING",
            params![
                snapshot.job_id,
                serde_json::to_string(&snapshot.state).map_err(json_error)?,
                to_i64(snapshot.bytes_downloaded)?,
                snapshot.total_bytes.map(to_i64).transpose()?,
                i64::from(snapshot.attempt),
                snapshot.retry_at_epoch_ms.map(to_i64).transpose()?,
                error_json(snapshot)?
            ],
        )
        .map_err(db_error)?;
    if inserted == 0 {
        return Ok(());
    }
    transaction
        .execute(
            "INSERT INTO download_work_items(job_id, plan_json, created_at_epoch_ms)
             VALUES(?1, ?2, ?3)
             ON CONFLICT(job_id) DO UPDATE SET plan_json=excluded.plan_json,
               created_at_epoch_ms=excluded.created_at_epoch_ms",
            params![
                snapshot.job_id,
                serde_json::to_string(&follow_up.plan).map_err(json_error)?,
                to_i64(follow_up.created_at_epoch_ms)?
            ],
        )
        .map_err(db_error)?;
    transaction
        .execute(
            "INSERT INTO download_presentations(job_id, display_title) VALUES(?1, ?2)
             ON CONFLICT(job_id) DO UPDATE SET display_title=excluded.display_title",
            params![snapshot.job_id, follow_up.plan.title],
        )
        .map_err(db_error)?;
    Ok(())
}

fn error_json(snapshot: &DurableDownloadSnapshot) -> Result<Option<String>, CoreError> {
    snapshot
        .last_error
        .as_ref()
        .map(serde_json::to_string)
        .transpose()
        .map_err(json_error)
}

impl LibraryStore {
    /// Completes an audio language download: adds its file to an item already in the
    /// Library and marks the download completed, in one transaction. A repair
    /// (`replace_only`) adds nothing the item no longer stores.
    pub(crate) fn attach_asset_completed_if_unchanged(
        &self,
        item_id: &str,
        asset: &LocalAsset,
        previous: &DurableDownloadSnapshot,
        completed: &DurableDownloadSnapshot,
        replace_only: bool,
    ) -> Result<AttachOutcome, CoreError> {
        if previous.job_id != completed.job_id
            || previous.state != DownloadState::Verifying
            || completed.state != DownloadState::Completed
        {
            return Err(CoreError::new(
                ErrorKind::InvalidInput,
                "durable completion identity/state mismatch",
                false,
            ));
        }
        validate_relative_asset_path(&asset.relative_path)?;
        let mut connection = self.connection()?;
        let transaction = connection.transaction().map_err(db_error)?;
        let changed = transaction
            .execute(
                "UPDATE download_jobs SET state_json=?1, bytes_downloaded=?2,
                total_bytes=?3, attempt=?4, retry_at_epoch_ms=?5, error_json=?6
             WHERE job_id=?7 AND state_json=?8 AND bytes_downloaded=?9
                AND total_bytes IS ?10 AND attempt=?11
                AND retry_at_epoch_ms IS ?12 AND error_json IS ?13",
                params![
                    serde_json::to_string(&completed.state).map_err(json_error)?,
                    to_i64(completed.bytes_downloaded)?,
                    completed.total_bytes.map(to_i64).transpose()?,
                    i64::from(completed.attempt),
                    completed.retry_at_epoch_ms.map(to_i64).transpose()?,
                    error_json(completed)?,
                    completed.job_id,
                    serde_json::to_string(&previous.state).map_err(json_error)?,
                    to_i64(previous.bytes_downloaded)?,
                    previous.total_bytes.map(to_i64).transpose()?,
                    i64::from(previous.attempt),
                    previous.retry_at_epoch_ms.map(to_i64).transpose()?,
                    error_json(previous)?,
                ],
            )
            .map_err(db_error)?;
        if changed == 0 {
            return Ok(AttachOutcome::Superseded);
        }
        let item_exists: bool = transaction
            .query_row(
                "SELECT EXISTS(SELECT 1 FROM library_items WHERE item_id=?1)",
                [item_id],
                |row| row.get(0),
            )
            .map_err(db_error)?;
        if !item_exists {
            // Dropping the transaction rolls the queue row back to Verifying.
            return Ok(AttachOutcome::ItemMissing);
        }
        let replaced = transaction
            .execute(
                "DELETE FROM assets WHERE item_id=?1 AND asset_id=?2",
                params![item_id, asset.asset_id],
            )
            .map_err(db_error)?;
        if replace_only && replaced == 0 {
            return Ok(AttachOutcome::LanguageRemoved);
        }
        insert_asset(&transaction, item_id, asset)?;
        transaction
            .execute(
                "DELETE FROM staged_assets WHERE job_id=?1",
                [completed.job_id.as_str()],
            )
            .map_err(db_error)?;
        transaction.commit().map_err(db_error)?;
        Ok(AttachOutcome::Attached)
    }
}
