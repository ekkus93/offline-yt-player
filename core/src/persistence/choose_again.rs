//! Writing a new choice into a failed download, as one change.

use super::*;
use crate::DownloadPlan;

/// A download's queue row and its plan, as read under one transaction.
pub(crate) struct StoppedPlan {
    pub(crate) snapshot: DurableDownloadSnapshot,
    pub(crate) plan_json: String,
}

/// What a new choice writes.
pub(crate) struct PlanReplacement<'a> {
    pub(crate) plan: &'a DownloadPlan,
    pub(crate) snapshot: &'a DurableDownloadSnapshot,
    /// Assets whose earlier stream was given up, and the paths their files were planned at.
    pub(crate) replaced: &'a [(String, String)],
}

impl LibraryStore {
    /// The queue row and plan of `job_id`; `None` when either is missing.
    pub(crate) fn stopped_plan(&self, job_id: &str) -> Result<Option<StoppedPlan>, CoreError> {
        let mut connection = self.connection()?;
        let transaction = connection.transaction().map_err(db_error)?;
        read_stopped_plan(&transaction, job_id)
    }

    /// Writes `replacement`, if `still_current` accepts what is stored at that moment.
    ///
    /// Everything happens under one write transaction. `delete_files` gets the replaced
    /// paths, each with whether the Library holds that file; a failure there, or anywhere
    /// else, leaves the records as they were. Returns whether anything was written.
    pub(crate) fn replace_chosen_plan(
        &self,
        job_id: &str,
        replacement: &PlanReplacement<'_>,
        still_current: impl FnOnce(&StoppedPlan) -> bool,
        delete_files: impl FnOnce(&[(String, bool)]) -> Result<(), CoreError>,
    ) -> Result<bool, CoreError> {
        let next = replacement.snapshot;
        let plan_json = serde_json::to_string(replacement.plan).map_err(json_error)?;
        let state_json = serde_json::to_string(&next.state).map_err(json_error)?;
        let mut connection = self.connection()?;
        let transaction = connection
            .transaction_with_behavior(TransactionBehavior::Immediate)
            .map_err(db_error)?;
        if !read_stopped_plan(&transaction, job_id)?
            .as_ref()
            .is_some_and(still_current)
        {
            return Ok(false);
        }
        let mut files = Vec::with_capacity(replacement.replaced.len());
        for (asset_id, path) in replacement.replaced {
            let stored: bool = transaction
                .query_row(
                    "SELECT EXISTS(SELECT 1 FROM assets WHERE relative_path=?1)",
                    [path],
                    |row| row.get(0),
                )
                .map_err(db_error)?;
            files.push((path.clone(), stored));
            transaction
                .execute(
                    "DELETE FROM staged_assets WHERE job_id=?1 AND asset_id=?2",
                    [job_id, asset_id],
                )
                .map_err(db_error)?;
        }
        transaction
            .execute(
                "UPDATE download_work_items SET plan_json=?1 WHERE job_id=?2",
                params![plan_json, job_id],
            )
            .map_err(db_error)?;
        transaction
            .execute(
                "UPDATE download_jobs SET state_json=?1, bytes_downloaded=?2, total_bytes=?3,
                     attempt=?4, retry_at_epoch_ms=NULL, error_json=NULL
                 WHERE job_id=?5",
                params![
                    state_json,
                    to_i64(next.bytes_downloaded)?,
                    next.total_bytes.map(to_i64).transpose()?,
                    i64::from(next.attempt),
                    job_id
                ],
            )
            .map_err(db_error)?;
        // A new choice starts a fresh retry and link budget, as an explicit Retry does.
        for table in ["download_retry_budgets", "download_link_refreshes"] {
            transaction
                .execute(&format!("DELETE FROM {table} WHERE job_id=?1"), [job_id])
                .map_err(db_error)?;
        }
        delete_files(&files)?;
        transaction.commit().map_err(db_error)?;
        Ok(true)
    }
}

fn read_stopped_plan(
    transaction: &Transaction<'_>,
    job_id: &str,
) -> Result<Option<StoppedPlan>, CoreError> {
    let Some(snapshot) = snapshots::load_snapshots(transaction)?
        .into_iter()
        .find(|row| row.job_id == job_id)
    else {
        return Ok(None);
    };
    let has_work_table: bool = transaction
        .query_row(
            "SELECT EXISTS(SELECT 1 FROM sqlite_master
                           WHERE type='table' AND name='download_work_items')",
            [],
            |row| row.get(0),
        )
        .map_err(db_error)?;
    if !has_work_table {
        return Ok(None);
    }
    let plan_json: Option<String> = transaction
        .query_row(
            "SELECT plan_json FROM download_work_items WHERE job_id=?1",
            [job_id],
            |row| row.get(0),
        )
        .optional()
        .map_err(db_error)?;
    Ok(plan_json.map(|plan_json| StoppedPlan {
        snapshot,
        plan_json,
    }))
}
