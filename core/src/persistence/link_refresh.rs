use super::*;
use crate::DownloadPlan;

/// What became of freshly resolved links.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(crate) enum RefreshRecord {
    Recorded,
    /// The download was paused, canceled, removed or claimed again meanwhile.
    Superseded,
    CapReached,
}

impl LibraryStore {
    /// Times the links of `job_id` were replaced since the viewer last asked for it.
    pub(crate) fn link_refreshes(&self, job_id: &str) -> Result<u32, CoreError> {
        let connection = self.connection()?;
        refreshes(&connection, job_id)
    }

    /// Replaces the stored plan of a download that `claim` is still transferring, and counts
    /// it, in one transaction. It never creates a row, so nothing removed comes back.
    pub(crate) fn record_refreshed_plan(
        &self,
        claim: &DurableDownloadSnapshot,
        plan: &DownloadPlan,
        cap: u32,
    ) -> Result<RefreshRecord, CoreError> {
        let plan_json = serde_json::to_string(plan).map_err(json_error)?;
        let state_json = serde_json::to_string(&claim.state).map_err(json_error)?;
        let mut connection = self.connection()?;
        let transaction = connection
            .transaction_with_behavior(TransactionBehavior::Immediate)
            .map_err(db_error)?;
        let current: bool = transaction
            .query_row(
                "SELECT EXISTS(SELECT 1 FROM download_jobs
                 WHERE job_id=?1 AND state_json=?2 AND attempt=?3)",
                params![claim.job_id, state_json, i64::from(claim.attempt)],
                |row| row.get(0),
            )
            .map_err(db_error)?;
        if !current {
            return Ok(RefreshRecord::Superseded);
        }
        if refreshes(&transaction, &claim.job_id)? >= cap {
            return Ok(RefreshRecord::CapReached);
        }
        transaction
            .execute(
                "INSERT INTO download_link_refreshes(job_id, refreshes) VALUES(?1, 1)
                 ON CONFLICT(job_id) DO UPDATE SET refreshes=refreshes+1",
                [&claim.job_id],
            )
            .map_err(db_error)?;
        // Owned by DurableDownloadWorkStore, which may never have opened this database.
        transaction
            .execute_batch(crate::durable_work::WORK_SCHEMA)
            .map_err(db_error)?;
        transaction
            .execute(
                "UPDATE download_work_items SET plan_json=?1 WHERE job_id=?2",
                params![plan_json, claim.job_id],
            )
            .map_err(db_error)?;
        transaction.commit().map_err(db_error)?;
        Ok(RefreshRecord::Recorded)
    }

    /// Replaces the plan of a failed download. It never creates one.
    pub(crate) fn replace_stopped_plan(
        &self,
        job_id: &str,
        plan: &DownloadPlan,
    ) -> Result<(), CoreError> {
        let plan_json = serde_json::to_string(plan).map_err(json_error)?;
        let failed = serde_json::to_string(&crate::DownloadState::Failed).map_err(json_error)?;
        self.connection()?
            .execute(
                "UPDATE download_work_items SET plan_json=?1 WHERE job_id=?2 AND EXISTS(
                 SELECT 1 FROM download_jobs WHERE job_id=?2 AND state_json=?3)",
                params![plan_json, job_id, failed],
            )
            .map_err(db_error)?;
        Ok(())
    }

    /// Whether a download already saved this very file in an earlier attempt.
    pub(crate) fn staged_asset(
        &self,
        job_id: &str,
        asset_id: &str,
    ) -> Result<Option<(String, u64, Option<String>)>, CoreError> {
        self.connection()?
            .query_row(
                "SELECT relative_path, bytes, sha256 FROM staged_assets
                 WHERE job_id=?1 AND asset_id=?2",
                [job_id, asset_id],
                |row| Ok((row.get(0)?, from_i64(row.get(1)?)?, row.get(2)?)),
            )
            .optional()
            .map_err(db_error)
    }
}

fn refreshes(connection: &rusqlite::Connection, job_id: &str) -> Result<u32, CoreError> {
    let count: Option<i64> = connection
        .query_row(
            "SELECT refreshes FROM download_link_refreshes WHERE job_id=?1",
            [job_id],
            |row| row.get(0),
        )
        .optional()
        .map_err(db_error)?;
    Ok(count.map_or(0, |value| u32::try_from(value.max(0)).unwrap_or(u32::MAX)))
}
