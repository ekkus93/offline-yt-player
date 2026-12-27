//! Removing a file attached to a Library item as one change: what decides the removal and
//! what it deletes are read and written under one write transaction, so nothing else changes
//! the Library in between.

use super::*;

/// The Library as seen by one removal. Only reachable through `change_attachments`; calling
/// any other `LibraryStore` method from inside that closure would deadlock.
pub(crate) struct AttachmentChange<'a> {
    transaction: &'a Transaction<'a>,
}

impl LibraryStore {
    /// Runs `change` under the database write lock. Its database writes are committed only
    /// if it succeeds.
    pub(crate) fn change_attachments<T>(
        &self,
        change: impl FnOnce(&AttachmentChange<'_>) -> Result<T, CoreError>,
    ) -> Result<T, CoreError> {
        let mut connection = self.connection()?;
        let transaction = connection
            .transaction_with_behavior(TransactionBehavior::Immediate)
            .map_err(db_error)?;
        let value = change(&AttachmentChange {
            transaction: &transaction,
        })?;
        transaction.commit().map_err(db_error)?;
        Ok(value)
    }
}

impl AttachmentChange<'_> {
    pub(crate) fn item(&self, item_id: &str) -> Result<Option<LibraryItem>, CoreError> {
        load_item(self.transaction, item_id)
    }

    pub(crate) fn download_snapshots(&self) -> Result<Vec<DurableDownloadSnapshot>, CoreError> {
        snapshots::load_snapshots(self.transaction)
    }

    pub(crate) fn planned_asset_paths(
        &self,
        job_id: &str,
    ) -> Result<Option<Vec<String>>, CoreError> {
        Ok(snapshots::load_plan(self.transaction, job_id)?.map(snapshots::asset_paths))
    }

    /// Drops the records of a download that is still in `expected` state.
    pub(crate) fn discard_download_records_if_state(
        &self,
        job_id: &str,
        expected: DownloadState,
    ) -> Result<bool, CoreError> {
        snapshots::discard_records(self.transaction, job_id, expected)
    }

    /// Removes one asset row. A remembered choice of a removed language is cleared with it,
    /// so adding that language again later does not switch to it unasked.
    pub(crate) fn delete_asset(&self, item_id: &str, asset_id: &str) -> Result<(), CoreError> {
        let transaction = self.transaction;
        transaction
            .execute(
                "DELETE FROM assets WHERE item_id=?1 AND asset_id=?2",
                params![item_id, asset_id],
            )
            .map_err(db_error)?;
        let audio = crate::extra_audio_identity(crate::domain::MediaKind::Audio, asset_id);
        if let Some(identity) = &audio {
            audio_selection::forget_selected_audio_track(transaction, item_id, &identity.track_id)?;
        }
        if audio.is_some() || crate::subtitle::subtitle_track_of(asset_id).is_some() {
            // A repair queued since the removal read the queue goes with the record.
            let job_id = crate::subtitle_job_id(item_id, asset_id);
            let running = [
                DownloadState::Resolving,
                DownloadState::Downloading,
                DownloadState::Verifying,
            ]
            .map(|state| serde_json::to_string(&state).map_err(json_error));
            let [resolving, downloading, verifying] = running;
            let dropped = transaction
                .execute(
                    "DELETE FROM download_jobs
                     WHERE job_id=?1 AND state_json NOT IN (?2, ?3, ?4)",
                    params![job_id, resolving?, downloading?, verifying?],
                )
                .map_err(db_error)?;
            if dropped > 0 {
                snapshots::delete_job_side_records(transaction, &job_id)?;
            }
        }
        Ok(())
    }
}
