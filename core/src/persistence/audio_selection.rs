//! The audio language the viewer chose for an item (ADR 0008). NULL means the original.

use super::*;

/// True when `track_id` names an extra audio language stored with the item. The original
/// has no such identity, so it is never a stored choice.
fn has_extra_language(
    connection: &Connection,
    item_id: &str,
    track_id: &str,
) -> Result<bool, CoreError> {
    Ok(load_assets(connection, item_id)?.iter().any(|asset| {
        crate::local_audio_track_identity(asset)
            .is_some_and(|identity| identity.track_id == track_id)
    }))
}

pub(super) fn forget_selected_audio_track(
    transaction: &Transaction<'_>,
    item_id: &str,
    track_id: &str,
) -> Result<(), CoreError> {
    transaction
        .execute(
            "UPDATE library_items SET selected_audio_track_id=NULL
             WHERE item_id=?1 AND selected_audio_track_id=?2",
            params![item_id, track_id],
        )
        .map_err(db_error)?;
    Ok(())
}

impl LibraryStore {
    /// The remembered extra language, or `None` for the original. A choice that no longer
    /// matches a stored language is reported as `None`.
    pub fn selected_audio_track_id(&self, item_id: &str) -> Result<Option<String>, CoreError> {
        let connection = self.connection()?;
        let stored: Option<String> = connection
            .query_row(
                "SELECT selected_audio_track_id FROM library_items WHERE item_id=?1",
                [item_id],
                |row| row.get(0),
            )
            .optional()
            .map_err(db_error)?
            .flatten();
        match stored {
            Some(track_id) if has_extra_language(&connection, item_id, &track_id)? => {
                Ok(Some(track_id))
            }
            _ => Ok(None),
        }
    }

    /// Remembers the chosen extra language; `None` goes back to the original.
    pub fn save_selected_audio_track(
        &self,
        item_id: &str,
        track_id: Option<&str>,
    ) -> Result<(), CoreError> {
        let mut connection = self.connection()?;
        // The write lock keeps the language from being removed between check and write.
        let transaction = connection
            .transaction_with_behavior(TransactionBehavior::Immediate)
            .map_err(db_error)?;
        let exists = transaction
            .query_row(
                "SELECT 1 FROM library_items WHERE item_id=?1",
                [item_id],
                |_| Ok(()),
            )
            .optional()
            .map_err(db_error)?
            .is_some();
        if !exists {
            return Err(CoreError::new(
                ErrorKind::MissingAsset,
                "library item does not exist",
                false,
            ));
        }
        if let Some(track_id) = track_id
            && !has_extra_language(&transaction, item_id, track_id)?
        {
            return Err(CoreError::new(
                ErrorKind::InvalidInput,
                "the item has no such extra audio language",
                false,
            ));
        }
        transaction
            .execute(
                "UPDATE library_items SET selected_audio_track_id=?2 WHERE item_id=?1",
                params![item_id, track_id],
            )
            .map_err(db_error)?;
        transaction.commit().map_err(db_error)
    }
}
