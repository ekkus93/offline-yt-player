//! Fetching and committing one audio language file of a video already in the Library.
//!
//! Its file is transferred into the partial and published here, after the item, the
//! attachment, the path and the file that is there now have been checked again. The same
//! check runs before anything is fetched, so a file that came back costs no request.
//! A healthy file is always kept. A damaged one is replaced only if it is still the very
//! file the repair was asked for.

use super::*;
use crate::audio_inventory::{FfiAudioFileState, audio_file_state};
use crate::audio_language_add::{AuthorizedDamage, unsafe_path};
use crate::publication::{aside_path, copy_no_clobber, is_cut_off_copy};
use crate::subtitle::AttachedJob;
use std::fs;
use std::path::Path;

const CHANGED: &str = "This audio file changed after its repair was requested. It was left \
                       as it is; retry to repair what is there now.";
const OCCUPIED: &str = "Another file is already where this audio language would be saved. \
                        It was left as it is.";
const UNCHECKED: &str = "this audio file cannot be checked right now";

/// Whether an attempt ended because the destination is not the one it may write. Trying
/// again by itself would find the same file, so only the viewer asks for that.
pub(super) fn is_publication_conflict(error: &CoreError) -> bool {
    error.kind == ErrorKind::Persistence && [CHANGED, OCCUPIED].contains(&error.message.as_str())
}

/// Whether nothing transferred so far will be used by an attempt that follows.
pub(super) fn ends_the_download(error: &CoreError) -> bool {
    !error.retryable || is_publication_conflict(error)
}

/// One queued audio language file.
pub(super) struct AudioTarget<'a> {
    pub(super) job_id: &'a str,
    pub(super) job: &'a AttachedJob,
    pub(super) planned: &'a crate::DownloadPlanAsset,
    pub(super) choice_id: &'a str,
    pub(super) is_repair: bool,
}

/// What may happen to the destination, as things are now.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub(super) enum Destination {
    /// The attachment's file is healthy again: nothing is to be written.
    Keep,
    /// The destination holds exactly what this download saved.
    Published,
    Vacant,
    /// The damaged file the repair was asked for, or a cut off copy of the staged one.
    Replaceable,
    /// A file this download may not write over, unless it turns out to be the same.
    Occupied,
}

impl DownloadWorker {
    /// The destination of `target`, checked from scratch. Fails when the item or the
    /// attachment is gone, a path is unsafe or cannot be checked, or the damaged file is
    /// not the authorized one.
    pub(super) fn destination(&self, target: &AudioTarget) -> Result<Destination, CoreError> {
        use FfiAudioFileState::{Damaged, Inaccessible, Missing, Present, UnsafePath};

        let parent = self
            .library
            .get(&target.job.item_id)?
            .filter(|parent| parent.completed)
            .ok_or_else(|| attached_item_missing(target.job.kind))?;
        let stored = parent
            .assets
            .iter()
            .find(|asset| asset.asset_id == target.job.asset_id);
        if target.is_repair && stored.is_none() {
            return Err(attached_file_removed(target.job.kind));
        }
        let checked =
            |asset: &LocalAsset| match audio_file_state(&self.library_root, &parent, asset) {
                UnsafePath => Err(unsafe_path()),
                Inaccessible => Err(CoreError::new(ErrorKind::Persistence, UNCHECKED, true)),
                state => Ok(state),
            };
        let at_destination = checked(&planned_file(target))?;
        let path = self.library_root.join(&target.planned.relative_path);
        let saved = self.saved_record(target)?;
        let published = saved.as_ref().is_some_and(|saved| is_saved(&path, saved));
        let partial = crate::download::partial_path(&path);
        let cut_off = saved
            .as_ref()
            .is_some_and(|saved| is_saved(&partial, saved) && is_cut_off_copy(&path, &partial));
        let authorized = AuthorizedDamage::of_choice(target.choice_id);
        let changed = || CoreError::new(ErrorKind::Persistence, CHANGED, true);

        let mut same_path = false;
        if let Some(stored) = stored {
            same_path = stored.relative_path == target.planned.relative_path;
            match checked(stored)? {
                Present if !(same_path && (published || cut_off)) => return Ok(Destination::Keep),
                // A repair that moves the file must not abandon one it never saw.
                Damaged
                    if !same_path
                        && !authorized.covers(&self.library_root.join(&stored.relative_path)) =>
                {
                    return Err(changed());
                }
                _ => {}
            }
        }
        Ok(if published {
            Destination::Published
        } else if at_destination == Missing {
            Destination::Vacant
        } else if cut_off {
            Destination::Replaceable
        } else if same_path {
            if !authorized.covers(&path) {
                return Err(changed());
            }
            Destination::Replaceable
        } else {
            Destination::Occupied
        })
    }

    /// Puts back a file that a process moved aside and then died. One that cannot go back
    /// stays where it is.
    pub(super) fn recover_set_aside(&self, target: &AudioTarget) -> Result<(), CoreError> {
        let _publication = crate::publication::lock();
        let path = self.library_root.join(&target.planned.relative_path);
        let aside = aside_path(&path);
        if !fs::symlink_metadata(&aside).is_ok_and(|metadata| metadata.is_file())
            || audio_file_state(
                &self.library_root,
                &self.parent_of(target)?,
                &planned_file(target),
            ) == FfiAudioFileState::UnsafePath
        {
            return Ok(());
        }
        let unwanted = AuthorizedDamage::of_choice(target.choice_id).covers(&aside);
        if copy_no_clobber(&aside, &path).map_err(publication_error)? || unwanted {
            fs::remove_file(&aside).map_err(publication_error)?;
        }
        Ok(())
    }

    /// The file an earlier attempt finished transferring but had not published.
    pub(super) fn staged_bytes(
        &self,
        target: &AudioTarget,
    ) -> Result<Option<LocalAsset>, CoreError> {
        let path = self.library_root.join(&target.planned.relative_path);
        Ok(self
            .saved_record(target)?
            .filter(|saved| is_saved(&crate::download::partial_path(&path), saved))
            .map(|(bytes, sha256)| LocalAsset {
                bytes,
                sha256: Some(sha256),
                ..planned_file(target)
            }))
    }

    /// Publishes the transferred file and records it, or keeps the file that came back.
    /// `false` when the download was paused, canceled or removed first.
    pub(super) fn commit_audio(
        &self,
        target: &AudioTarget,
        fresh: &LocalAsset,
        verifying: &DurableDownloadSnapshot,
        completed: &DurableDownloadSnapshot,
    ) -> Result<bool, CoreError> {
        #[cfg(test)]
        crate::download::test_hooks::before_publication(
            &self.library_root.join(&target.planned.relative_path),
        );
        let _publication = crate::publication::lock();
        if !self.library.load_download_snapshots()?.contains(verifying) {
            // A pause keeps what was transferred for the resume.
            if self.durable_stop_for_claim(verifying)? == Some(DurableStopReason::Cancel) {
                self.discard_staged(target)?;
            }
            return Ok(false);
        }
        let path = self.library_root.join(&target.planned.relative_path);
        let partial = crate::download::partial_path(&path);
        let mut wrote = false;
        // Each pass that does not finish means something else wrote the destination.
        for _ in 0..4 {
            match self.destination(target)? {
                Destination::Keep => {
                    return self.keep_current(target, verifying, completed);
                }
                Destination::Published => {
                    return self.attach_audio(target, fresh, verifying, completed, wrote);
                }
                Destination::Vacant => {
                    wrote |= copy_no_clobber(&partial, &path).map_err(publication_error)?;
                }
                Destination::Replaceable => wrote |= self.replace(target, &partial, &path)?,
                Destination::Occupied => break,
            }
        }
        Err(CoreError::new(ErrorKind::Persistence, OCCUPIED, true))
    }

    fn replace(
        &self,
        target: &AudioTarget,
        partial: &Path,
        path: &Path,
    ) -> Result<bool, CoreError> {
        let aside = aside_path(path);
        if fs::symlink_metadata(&aside).is_ok() {
            return Err(CoreError::new(ErrorKind::Persistence, OCCUPIED, true));
        }
        #[cfg(test)]
        crate::download::test_hooks::before_set_aside(path);
        fs::rename(path, &aside).map_err(publication_error)?;
        // What was moved is what is judged: it may no longer be what was checked.
        if AuthorizedDamage::of_choice(target.choice_id).covers(&aside)
            || is_cut_off_copy(&aside, partial)
        {
            let wrote = copy_no_clobber(partial, path).map_err(publication_error)?;
            // Also when the copy was refused: what arrived meanwhile takes its place.
            fs::remove_file(&aside).map_err(publication_error)?;
            Ok(wrote)
        } else {
            if copy_no_clobber(&aside, path).map_err(publication_error)? {
                fs::remove_file(&aside).map_err(publication_error)?;
            }
            Ok(false)
        }
    }

    fn attach_audio(
        &self,
        target: &AudioTarget,
        fresh: &LocalAsset,
        verifying: &DurableDownloadSnapshot,
        completed: &DurableDownloadSnapshot,
        wrote: bool,
    ) -> Result<bool, CoreError> {
        let item_id = target.job.item_id.as_str();
        // A repair may move the file; the one it replaces must not be left over.
        let replaced = self.library.get(item_id)?.and_then(|parent| {
            parent
                .assets
                .into_iter()
                .find(|asset| asset.asset_id == target.job.asset_id)
                .map(|asset| asset.relative_path)
                .filter(|path| *path != fresh.relative_path)
        });
        let outcome = self.library.attach_asset_completed_if_unchanged(
            item_id,
            fresh,
            verifying,
            completed,
            target.is_repair,
        )?;
        if outcome == crate::AttachOutcome::Attached {
            let _ = crate::deletion::delete_transfer_files(
                &self.library_root,
                target.job_id,
                &fresh.relative_path,
            );
            if let Some(old) = replaced {
                let file = self.library_root.join(&old);
                if fs::symlink_metadata(&file).is_err()
                    || AuthorizedDamage::of_choice(target.choice_id).covers(&file)
                {
                    let _ = crate::deletion::delete_language_download_files(
                        &self.library_root,
                        item_id,
                        &[old],
                    );
                }
            }
            crate::startup_reconciliation::discard_asset_recovery_record_if_healthy(
                &self.library,
                &self.library_root,
                item_id,
            );
            return Ok(true);
        }
        // Nothing took the file: take back what this attempt wrote.
        if wrote {
            self.remove_if_saved(target, fresh);
        }
        match outcome {
            crate::AttachOutcome::LanguageRemoved => {
                self.discard_staged(target)?;
                Err(attached_file_removed(target.job.kind))
            }
            crate::AttachOutcome::ItemMissing => {
                self.discard_staged(target)?;
                Err(attached_item_missing(target.job.kind))
            }
            _ => Ok(false),
        }
    }

    /// Completes the download around the healthy file that is already there.
    pub(super) fn keep_current(
        &self,
        target: &AudioTarget,
        verifying: &DurableDownloadSnapshot,
        completed: &DurableDownloadSnapshot,
    ) -> Result<bool, CoreError> {
        if !self
            .library
            .replace_download_snapshot_if_unchanged(verifying, completed)?
        {
            return Ok(false);
        }
        // A repair that would have moved the file may have published its copy already.
        let parent = self.parent_of(target)?;
        if parent
            .assets
            .iter()
            .all(|asset| asset.relative_path != target.planned.relative_path)
            && let Some((bytes, sha256)) = self.saved_record(target)?
        {
            self.remove_if_saved(
                target,
                &LocalAsset {
                    bytes,
                    sha256: Some(sha256),
                    ..planned_file(target)
                },
            );
        }
        self.discard_staged(target)?;
        crate::startup_reconciliation::discard_asset_recovery_record_if_healthy(
            &self.library,
            &self.library_root,
            &target.job.item_id,
        );
        Ok(true)
    }

    /// Drops the transferred file and its record.
    pub(super) fn discard_staged(&self, target: &AudioTarget) -> Result<(), CoreError> {
        // A plan that names a path it does not own has nothing to drop there.
        let _ = crate::deletion::delete_transfer_files(
            &self.library_root,
            target.job_id,
            &target.planned.relative_path,
        );
        self.library.discard_staged_assets(target.job_id)
    }

    fn remove_if_saved(&self, target: &AudioTarget, saved: &LocalAsset) {
        let path = self.library_root.join(&saved.relative_path);
        if saved
            .sha256
            .as_ref()
            .is_some_and(|sha256| crate::download::file_is(&path, saved.bytes, sha256))
            && self.parent_of(target).is_ok_and(|parent| {
                audio_file_state(&self.library_root, &parent, &planned_file(target))
                    != FfiAudioFileState::UnsafePath
            })
        {
            let _ = fs::remove_file(path);
        }
    }

    fn parent_of(&self, target: &AudioTarget) -> Result<LibraryItem, CoreError> {
        self.library
            .get(&target.job.item_id)?
            .ok_or_else(|| attached_item_missing(target.job.kind))
    }

    /// Size and digest of what this download saved for its destination, if it got so far.
    fn saved_record(&self, target: &AudioTarget) -> Result<Option<(u64, String)>, CoreError> {
        Ok(self
            .library
            .staged_asset(target.job_id, &target.planned.asset_id)?
            .filter(|(path, _, _)| *path == target.planned.relative_path)
            .and_then(|(_, bytes, sha256)| sha256.map(|sha256| (bytes, sha256))))
    }
}

fn is_saved(path: &Path, (bytes, sha256): &(u64, String)) -> bool {
    crate::download::file_is(path, *bytes, sha256)
}

fn planned_file(target: &AudioTarget) -> LocalAsset {
    LocalAsset {
        asset_id: target.planned.asset_id.clone(),
        kind: target.planned.kind,
        relative_path: target.planned.relative_path.clone(),
        bytes: target.planned.expected_bytes.unwrap_or(0),
        sha256: None,
        mime_type: target.planned.mime_type.clone(),
        audio_label: target.planned.audio_label.clone(),
    }
}

fn publication_error(error: std::io::Error) -> CoreError {
    if error.kind() == std::io::ErrorKind::StorageFull {
        return CoreError::new(
            ErrorKind::InsufficientStorage,
            "Not enough free storage for this download",
            false,
        );
    }
    CoreError::new(
        ErrorKind::Persistence,
        format!("could not save the audio file: {error}"),
        true,
    )
}
