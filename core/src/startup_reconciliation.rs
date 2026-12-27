use crate::{CoreError, DownloadState, DurableDownloadSnapshot, ErrorKind, LibraryStore};
use std::collections::HashSet;
use std::path::{Path, PathBuf};

#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct StartupReconciliation {
    pub jobs_requeued: usize,
    pub orphaned_staged_jobs_recovered: usize,
    pub asset_mismatches_reported: usize,
    pub orphaned_partial_files_removed: usize,
}

/// Reconcile durable queue state after an unclean process exit.
///
/// States that require an actively running worker cannot truthfully survive process death. They
/// are moved back to `Queued` so the Android service can explicitly reconstruct and restart them.
/// User-paused jobs remain paused, retry waits retain their durable deadline, and terminal states
/// are left untouched.
pub fn reconcile_startup_downloads(
    store: &LibraryStore,
) -> Result<StartupReconciliation, CoreError> {
    let snapshots = store.load_download_snapshots()?;
    let mut jobs_requeued = 0;
    for snapshot in snapshots {
        if requeue_interrupted_snapshot_if_unchanged(store, &snapshot)? {
            jobs_requeued += 1;
        }
    }
    Ok(StartupReconciliation {
        jobs_requeued,
        ..StartupReconciliation::default()
    })
}

/// Only transition the exact row observed at startup. Another Android runtime
/// may have paused, canceled, completed, or reclaimed the job after the scan.
fn requeue_interrupted_snapshot_if_unchanged(
    store: &LibraryStore,
    snapshot: &DurableDownloadSnapshot,
) -> Result<bool, CoreError> {
    if !requires_live_worker(snapshot.state) {
        return Ok(false);
    }
    let mut recovered = snapshot.clone();
    recovered.state = DownloadState::Queued;
    recovered.retry_at_epoch_ms = None;
    recovered.last_error = Some(CoreError::new(
        ErrorKind::Internal,
        "download was interrupted by process shutdown and has been queued for recovery",
        true,
    ));
    store.replace_download_snapshot_if_unchanged(snapshot, &recovered)
}

/// Reconcile startup state that requires access to the managed media root.
///
/// This extends durable queue recovery with conservative file-system reconciliation:
/// staged DB rows without a durable job are surfaced as retryable failed jobs, completed library
/// records whose metadata no longer matches files are surfaced as repairable recovery jobs, and
/// orphaned partial/resume files are removed only when there is no durable or staged recovery work
/// that could still legally claim them.
pub fn reconcile_startup_with_library_root(
    store: &LibraryStore,
    library_root: &Path,
) -> Result<StartupReconciliation, CoreError> {
    let mut result = reconcile_startup_downloads(store)?;
    // A process can die after a cancellation and before its worker cleaned up.
    for snapshot in store.load_download_snapshots()? {
        if snapshot.state == DownloadState::Canceled {
            crate::audio_language_add::discard_canceled(store, library_root, &snapshot.job_id);
        }
    }
    result.orphaned_staged_jobs_recovered = reconcile_orphaned_staged_jobs(store)?;
    result.asset_mismatches_reported = reconcile_metadata_file_mismatches(store, library_root)?;
    result.orphaned_partial_files_removed =
        remove_orphaned_partial_files_when_safe(store, library_root)?;
    Ok(result)
}

const fn requires_live_worker(state: DownloadState) -> bool {
    matches!(
        state,
        DownloadState::Resolving | DownloadState::Downloading | DownloadState::Verifying
    )
}

const fn is_terminal(state: DownloadState) -> bool {
    matches!(
        state,
        DownloadState::Completed | DownloadState::Canceled | DownloadState::Failed
    )
}

fn reconcile_orphaned_staged_jobs(store: &LibraryStore) -> Result<usize, CoreError> {
    let snapshots = store.load_download_snapshots()?;
    let durable_job_ids = snapshots
        .iter()
        .map(|snapshot| snapshot.job_id.as_str())
        .collect::<HashSet<_>>();
    let mut recovered = 0;
    for job_id in store.staged_job_ids()? {
        if durable_job_ids.contains(job_id.as_str()) {
            continue;
        }
        // The staged/queue scan is not a single SQLite snapshot. An enqueue
        // can create this durable row after the initial scan; never overwrite it.
        if recover_orphaned_staged_job_if_absent(store, &job_id)? {
            recovered += 1;
        }
    }
    Ok(recovered)
}

fn recover_orphaned_staged_job_if_absent(
    store: &LibraryStore,
    job_id: &str,
) -> Result<bool, CoreError> {
    store.insert_download_snapshot_if_absent(&DurableDownloadSnapshot {
        job_id: job_id.to_owned(),
        state: DownloadState::Failed,
        bytes_downloaded: 0,
        total_bytes: None,
        attempt: 0,
        retry_at_epoch_ms: None,
        last_error: Some(CoreError::new(
            ErrorKind::MissingAsset,
            "staged download metadata had no durable queue entry and needs user retry",
            true,
        )),
    })
}

/// Drops the "requires asset recovery" record of an item whose files are all back or whose
/// broken record was removed. Best effort: the next startup reports it again if it is still
/// true, and only a record that nothing has acted on is touched.
pub(crate) fn discard_asset_recovery_record_if_healthy(
    store: &LibraryStore,
    library_root: &Path,
    item_id: &str,
) {
    let Ok(Some(item)) = store.get(item_id) else {
        return;
    };
    let mut item = item;
    item.assets
        .retain(|asset| asset.kind != crate::MediaKind::Thumbnail);
    let healthy = crate::validate_library_item_assets(
        library_root,
        &item,
        crate::AssetValidationDepth::Cheap,
    )
    .is_ok_and(|checks| {
        checks
            .iter()
            .all(|check| check.health == crate::AssetHealth::Healthy)
    });
    if healthy {
        let _ = store
            .discard_download_records_if_state(&format!("repair:{item_id}"), DownloadState::Failed);
    }
}

fn reconcile_metadata_file_mismatches(
    store: &LibraryStore,
    library_root: &Path,
) -> Result<usize, CoreError> {
    let mut mismatches = 0;
    for item in store.list(None)? {
        if !item.completed {
            continue;
        }
        let checked = store.validate_item_assets(library_root, &item.item_id);
        if checked.is_ok() {
            discard_asset_recovery_record_if_healthy(store, library_root, &item.item_id);
        }
        if let Err(error) = checked {
            if matches!(
                error.kind,
                ErrorKind::MissingAsset | ErrorKind::CorruptAsset
            ) {
                // A repair row may have been queued or acted on since the
                // metadata scan. Do not overwrite that newer durable decision.
                if store.insert_download_snapshot_if_absent(&DurableDownloadSnapshot {
                    job_id: format!("repair:{}", item.item_id),
                    state: DownloadState::Failed,
                    bytes_downloaded: 0,
                    total_bytes: None,
                    attempt: 0,
                    retry_at_epoch_ms: None,
                    last_error: Some(CoreError::new(
                        error.kind,
                        format!(
                            "completed library item {} requires asset recovery",
                            item.item_id
                        ),
                        true,
                    )),
                })? {
                    mismatches += 1;
                }
            } else {
                return Err(error);
            }
        }
    }
    Ok(mismatches)
}

fn remove_orphaned_partial_files_when_safe(
    store: &LibraryStore,
    library_root: &Path,
) -> Result<usize, CoreError> {
    let snapshots = store.load_download_snapshots()?;
    if snapshots
        .iter()
        .any(|snapshot| !is_terminal(snapshot.state))
        || !store.staged_job_ids()?.is_empty()
    {
        return Ok(0);
    }
    // A failed download whose error is retryable still offers Retry, and Retry resumes
    // from its partial file. Keep those partials; if a plan cannot be read, keep all.
    let mut retained = HashSet::new();
    for snapshot in snapshots.iter().filter(|snapshot| {
        snapshot.state == DownloadState::Failed
            && snapshot
                .last_error
                .as_ref()
                .is_some_and(|error| error.retryable)
    }) {
        let Some(paths) = store.planned_asset_paths(&snapshot.job_id)? else {
            return Ok(0);
        };
        for relative in paths {
            let partial = crate::download::partial_path(&library_root.join(relative));
            // The sidecar holds the validator that proves the partial may be reused;
            // keeping the partial without it would still force a restart from zero.
            retained.insert(crate::resume::resume_metadata_path(&partial));
            retained.insert(partial);
        }
    }
    let mut partials = Vec::new();
    collect_partial_files(library_root, &mut partials)?;
    let mut removed = 0;
    for path in partials {
        if retained.contains(&path) {
            continue;
        }
        std::fs::remove_file(&path).map_err(|error| {
            CoreError::new(
                ErrorKind::Persistence,
                format!(
                    "failed to remove orphaned partial file {}: {error}",
                    path.display()
                ),
                true,
            )
        })?;
        removed += 1;
    }
    Ok(removed)
}

fn collect_partial_files(root: &Path, partials: &mut Vec<PathBuf>) -> Result<(), CoreError> {
    if !root.exists() {
        return Ok(());
    }
    let root_metadata = std::fs::symlink_metadata(root).map_err(|error| {
        CoreError::new(
            ErrorKind::Persistence,
            format!(
                "failed to inspect managed media root {}: {error}",
                root.display()
            ),
            true,
        )
    })?;
    if root_metadata.file_type().is_symlink() {
        return Err(CoreError::new(
            ErrorKind::InvalidInput,
            "managed media root must not contain symlink traversal",
            false,
        ));
    }
    for entry in std::fs::read_dir(root).map_err(|error| {
        CoreError::new(
            ErrorKind::Persistence,
            format!(
                "failed to inspect managed media root {}: {error}",
                root.display()
            ),
            true,
        )
    })? {
        let entry = entry.map_err(|error| {
            CoreError::new(
                ErrorKind::Persistence,
                format!("failed to inspect managed media root entry: {error}"),
                true,
            )
        })?;
        let path = entry.path();
        let file_type = entry.file_type().map_err(|error| {
            CoreError::new(
                ErrorKind::Persistence,
                format!(
                    "failed to inspect managed media path {}: {error}",
                    path.display()
                ),
                true,
            )
        })?;
        if file_type.is_symlink() {
            return Err(CoreError::new(
                ErrorKind::InvalidInput,
                "managed media root must not contain symlink traversal",
                false,
            ));
        }
        if file_type.is_dir() {
            collect_partial_files(&path, partials)?;
        } else if file_type.is_file()
            && path
                .file_name()
                .and_then(|value| value.to_str())
                .is_some_and(|name| name.ends_with(".partial") || name.ends_with(".resume.json"))
        {
            partials.push(path);
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{LocalAsset, MediaKind, SourceIdentity};

    fn snapshot(job_id: &str, state: DownloadState) -> DurableDownloadSnapshot {
        DurableDownloadSnapshot {
            job_id: job_id.into(),
            state,
            bytes_downloaded: 128,
            total_bytes: Some(1024),
            attempt: 2,
            retry_at_epoch_ms: Some(500),
            last_error: None,
        }
    }

    #[test]
    fn requeues_only_states_that_require_a_live_worker() {
        let store = LibraryStore::open_in_memory().unwrap();
        let states = [
            DownloadState::Queued,
            DownloadState::Resolving,
            DownloadState::Downloading,
            DownloadState::Paused,
            DownloadState::RetryWait,
            DownloadState::Failed,
            DownloadState::Verifying,
            DownloadState::Completed,
            DownloadState::Canceled,
        ];
        for (index, state) in states.into_iter().enumerate() {
            store
                .save_download_snapshot(&snapshot(&format!("job-{index}"), state))
                .unwrap();
        }

        let result = reconcile_startup_downloads(&store).unwrap();
        assert_eq!(result.jobs_requeued, 3);
        let reconciled = store.load_download_snapshots().unwrap();
        for (index, before) in states.into_iter().enumerate() {
            let after = reconciled
                .iter()
                .find(|value| value.job_id == format!("job-{index}"))
                .unwrap();
            if requires_live_worker(before) {
                assert_eq!(after.state, DownloadState::Queued);
                assert!(after.retry_at_epoch_ms.is_none());
                assert!(
                    after
                        .last_error
                        .as_ref()
                        .is_some_and(|error| error.retryable)
                );
            } else {
                assert_eq!(after.state, before);
                assert_eq!(after.retry_at_epoch_ms, Some(500));
                assert!(after.last_error.is_none());
            }
        }
    }

    #[test]
    fn stale_startup_requeue_cannot_override_newer_pause_or_completion() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("startup-race.sqlite3");
        let recovery = LibraryStore::open(&path).unwrap();
        let controls = LibraryStore::open(&path).unwrap();

        let active = snapshot("shared", DownloadState::Downloading);
        controls.save_download_snapshot(&active).unwrap();
        let observed = recovery.load_download_snapshots().unwrap().remove(0);

        let mut paused = active.clone();
        paused.state = DownloadState::Paused;
        controls.save_download_snapshot(&paused).unwrap();
        assert!(!requeue_interrupted_snapshot_if_unchanged(&recovery, &observed).unwrap());
        assert_eq!(recovery.load_download_snapshots().unwrap(), vec![paused]);

        let mut completed = active.clone();
        completed.state = DownloadState::Completed;
        completed.bytes_downloaded = 1024;
        controls.save_download_snapshot(&completed).unwrap();
        assert!(!requeue_interrupted_snapshot_if_unchanged(&recovery, &observed).unwrap());
        assert_eq!(recovery.load_download_snapshots().unwrap(), vec![completed]);

        controls.save_download_snapshot(&active).unwrap();
        assert!(requeue_interrupted_snapshot_if_unchanged(&recovery, &active).unwrap());
        let recovered = recovery.load_download_snapshots().unwrap().remove(0);
        assert_eq!(recovered.state, DownloadState::Queued);
        assert_eq!(recovered.attempt, active.attempt);
        assert!(recovered.last_error.unwrap().retryable);
    }

    #[test]
    fn stale_staged_recovery_does_not_replace_concurrent_durable_enqueue() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("staged-race.sqlite3");
        let recovery = LibraryStore::open(&path).unwrap();
        let enqueue = LibraryStore::open(&path).unwrap();
        let queued = snapshot("staged", DownloadState::Queued);
        enqueue.save_download_snapshot(&queued).unwrap();

        // A concurrent enqueue appeared after recovery's staged-ID scan.
        assert!(!recover_orphaned_staged_job_if_absent(&recovery, "staged").unwrap());
        assert_eq!(recovery.load_download_snapshots().unwrap(), vec![queued]);
        assert!(recover_orphaned_staged_job_if_absent(&recovery, "orphan").unwrap());
        assert!(!recover_orphaned_staged_job_if_absent(&recovery, "orphan").unwrap());
        let recovered = recovery
            .load_download_snapshots()
            .unwrap()
            .into_iter()
            .find(|row| row.job_id == "orphan")
            .unwrap();
        assert_eq!(recovered.state, DownloadState::Failed);
        assert_eq!(recovered.last_error.unwrap().kind, ErrorKind::MissingAsset);
    }

    #[test]
    fn reconciliation_is_idempotent() {
        let store = LibraryStore::open_in_memory().unwrap();
        store
            .save_download_snapshot(&snapshot("active", DownloadState::Downloading))
            .unwrap();
        assert_eq!(
            reconcile_startup_downloads(&store).unwrap().jobs_requeued,
            1
        );
        assert_eq!(
            reconcile_startup_downloads(&store).unwrap().jobs_requeued,
            0
        );
    }

    #[test]
    fn file_backed_reconciliation_recovers_orphaned_staged_jobs() {
        let temp = tempfile::tempdir().unwrap();
        let store = LibraryStore::open_in_memory().unwrap();
        store
            .stage_asset(
                "staged-only",
                &LocalAsset {
                    audio_label: None,
                    asset_id: "video".into(),
                    kind: MediaKind::Video,
                    relative_path: "staged/video.mp4.partial".into(),
                    bytes: 12,
                    sha256: None,
                    mime_type: None,
                },
            )
            .unwrap();

        let result = reconcile_startup_with_library_root(&store, temp.path()).unwrap();
        assert_eq!(result.orphaned_staged_jobs_recovered, 1);
        let recovered = store
            .load_download_snapshots()
            .unwrap()
            .into_iter()
            .find(|snapshot| snapshot.job_id == "staged-only")
            .unwrap();
        assert_eq!(recovered.state, DownloadState::Failed);
        assert!(
            recovered
                .last_error
                .as_ref()
                .is_some_and(|error| error.retryable)
        );
    }

    #[test]
    fn file_backed_reconciliation_reports_completed_item_asset_mismatches() {
        let temp = tempfile::tempdir().unwrap();
        let store = LibraryStore::open_in_memory().unwrap();
        let item = crate::LibraryItem {
            item_id: "missing-media".into(),
            source: SourceIdentity::new("fixture", "missing-media"),
            display_title: "Missing Media".into(),
            duration_ms: None,
            quality_label: "fixture".into(),
            assets: vec![LocalAsset {
                audio_label: None,
                asset_id: "video".into(),
                kind: MediaKind::Video,
                relative_path: "media/missing.mp4".into(),
                bytes: 100,
                sha256: None,
                mime_type: None,
            }],
            created_at_epoch_ms: 1,
            playback_position_ms: 0,
            completed: true,
        };
        store.promote_completed("job", &item).unwrap();

        let result = reconcile_startup_with_library_root(&store, temp.path()).unwrap();
        assert_eq!(result.asset_mismatches_reported, 1);
        let repair = store
            .load_download_snapshots()
            .unwrap()
            .into_iter()
            .find(|snapshot| snapshot.job_id == "repair:missing-media")
            .unwrap();
        assert_eq!(repair.state, DownloadState::Failed);
        assert_eq!(
            repair.last_error.as_ref().unwrap().kind,
            ErrorKind::MissingAsset
        );

        // A recovery consumer may queue a previously reported repair item.
        // Re-running startup inspection must not replace that queue row with
        // the stale synthetic Failed marker.
        let mut queued = repair;
        queued.state = DownloadState::Queued;
        queued.attempt = 1;
        queued.last_error = None;
        store.save_download_snapshot(&queued).unwrap();
        let repeat = reconcile_startup_with_library_root(&store, temp.path()).unwrap();
        assert_eq!(repeat.asset_mismatches_reported, 0);
        let persisted = store
            .load_download_snapshots()
            .unwrap()
            .into_iter()
            .find(|snapshot| snapshot.job_id == "repair:missing-media")
            .unwrap();
        assert_eq!(persisted, queued);
    }

    #[cfg(unix)]
    #[test]
    fn file_backed_reconciliation_rejects_symlink_traversal_without_touching_outside_partial() {
        use std::os::unix::fs::symlink;

        let root = tempfile::tempdir().unwrap();
        let outside = tempfile::tempdir().unwrap();
        let outside_partial = outside.path().join("outside.partial");
        std::fs::write(&outside_partial, b"outside bytes").unwrap();
        symlink(outside.path(), root.path().join("linked")).unwrap();
        let store = LibraryStore::open_in_memory().unwrap();

        let error = reconcile_startup_with_library_root(&store, root.path()).unwrap_err();

        assert_eq!(error.kind, ErrorKind::InvalidInput);
        assert_eq!(std::fs::read(&outside_partial).unwrap(), b"outside bytes");
    }

    #[test]
    fn file_backed_reconciliation_removes_partial_files_only_when_no_recovery_claims_exist() {
        let temp = tempfile::tempdir().unwrap();
        let partial = temp.path().join("orphan.partial");
        std::fs::write(&partial, b"partial").unwrap();
        let store = LibraryStore::open_in_memory().unwrap();

        let result = reconcile_startup_with_library_root(&store, temp.path()).unwrap();
        assert_eq!(result.orphaned_partial_files_removed, 1);
        assert!(!partial.exists());

        let claimed = temp.path().join("claimed.partial");
        std::fs::write(&claimed, b"partial").unwrap();
        store
            .save_download_snapshot(&snapshot("active", DownloadState::Queued))
            .unwrap();
        let result = reconcile_startup_with_library_root(&store, temp.path()).unwrap();
        assert_eq!(result.orphaned_partial_files_removed, 0);
        assert!(claimed.exists());
    }

    #[test]
    fn startup_keeps_the_partial_of_a_retryable_failed_download_for_retry() {
        // A54 2026-12-14: reopening the app deleted a failed download's 12.8 MB
        // partial, so Retry restarted from zero although the error offered Retry.
        use crate::durable_work::{DurableDownloadWorkItem, DurableDownloadWorkStore};
        use crate::{Compatibility, DownloadPlan, DownloadPlanAsset, QualityChoice};

        let temp = tempfile::tempdir().unwrap();
        let database = temp.path().join("partials.sqlite3");
        let root = temp.path().join("library");
        let plan_for = |job_id: &str| DownloadPlan {
            source: SourceIdentity {
                provider: "fixture".into(),
                media_id: job_id.into(),
                canonical_url: None,
            },
            title: job_id.into(),
            duration_ms: None,
            quality: QualityChoice {
                choice_id: "original".into(),
                label: "Original".into(),
                estimated_bytes: None,
                video_height: None,
                audio_only: false,
                compatibility: Compatibility::Preferred,
            },
            assets: vec![DownloadPlanAsset {
                stream_identity: None,
                audio_label: None,
                asset_id: "combined".into(),
                kind: MediaKind::Video,
                url: format!("https://fixture.invalid/{job_id}.mp4"),
                relative_path: format!("items/{job_id}/video.mp4"),
                expected_bytes: None,
                expected_sha256: None,
                mime_type: Some("video/mp4".into()),
            }],
        };
        let partial_of = |job_id: &str| root.join(format!("items/{job_id}/.video.mp4.partial"));
        let sidecar_of = |job_id: &str| crate::resume::resume_metadata_path(&partial_of(job_id));
        let store = LibraryStore::open(&database).unwrap();
        let work = DurableDownloadWorkStore::open(&database).unwrap();
        for (job_id, retryable) in [("dropped", true), ("rejected", false)] {
            let mut failed = snapshot(job_id, DownloadState::Failed);
            failed.last_error = Some(CoreError::new(
                ErrorKind::NetworkUnavailable,
                "lost",
                retryable,
            ));
            store.save_download_snapshot(&failed).unwrap();
            work.save(&DurableDownloadWorkItem {
                job_id: job_id.into(),
                plan: plan_for(job_id),
                created_at_epoch_ms: 1,
            })
            .unwrap();
            std::fs::create_dir_all(partial_of(job_id).parent().unwrap()).unwrap();
            std::fs::write(partial_of(job_id), b"partial bytes").unwrap();
            std::fs::write(sidecar_of(job_id), b"{}").unwrap();
        }
        let orphan = root.join("unclaimed.partial");
        std::fs::write(&orphan, b"orphan").unwrap();

        let report = reconcile_startup_with_library_root(&store, &root).unwrap();

        assert!(
            partial_of("dropped").exists(),
            "Retry must be able to resume"
        );
        // A54 2026-12-14: keeping only the partial still restarted from zero.
        assert!(
            sidecar_of("dropped").exists(),
            "the validator sidecar must survive too"
        );
        assert!(
            !partial_of("rejected").exists(),
            "a permanent failure offers no resume"
        );
        assert!(!sidecar_of("rejected").exists());
        assert!(!orphan.exists());
        assert_eq!(report.orphaned_partial_files_removed, 3);
    }

    #[test]
    fn startup_keeps_every_partial_when_a_retryable_failure_has_no_readable_plan() {
        let temp = tempfile::tempdir().unwrap();
        let partial = temp.path().join("unknown.partial");
        std::fs::write(&partial, b"partial").unwrap();
        let store = LibraryStore::open_in_memory().unwrap();
        let mut failed = snapshot("planless", DownloadState::Failed);
        failed.last_error = Some(CoreError::new(ErrorKind::NetworkUnavailable, "lost", true));
        store.save_download_snapshot(&failed).unwrap();

        let report = reconcile_startup_with_library_root(&store, temp.path()).unwrap();

        assert_eq!(report.orphaned_partial_files_removed, 0);
        assert!(partial.exists());
    }

    #[test]
    fn file_backed_two_checkpoint_crashes_are_reconciled_idempotently_without_partial_loss() {
        let temp = tempfile::tempdir().unwrap();
        let database = temp.path().join("download-db.sqlite3");
        let root = temp.path().join("library");
        let partial_directory = root.join("items/item-1");
        std::fs::create_dir_all(&partial_directory).unwrap();
        let partial = partial_directory.join("video.mp4.partial");
        let resume = partial_directory.join("video.mp4.resume.json");
        let orphan_partial = root.join("unclaimed.partial");
        std::fs::write(&partial, b"verifiable partial bytes").unwrap();
        std::fs::write(&resume, b"checkpoint sidecar").unwrap();
        std::fs::write(&orphan_partial, b"unclaimed fixture").unwrap();

        // Crash point 1: transfer has a durable active job and a staged asset.
        // Crash point 2: another stage record is durable but its queue insert
        // did not commit. Both partial files must remain recoverable.
        {
            let store = LibraryStore::open(&database).unwrap();
            store
                .save_download_snapshot(&snapshot("item-1", DownloadState::Downloading))
                .unwrap();
            store
                .save_download_snapshot(&snapshot("user-paused", DownloadState::Paused))
                .unwrap();
            store
                .save_download_snapshot(&snapshot("retry-wait", DownloadState::RetryWait))
                .unwrap();
            let staged = LocalAsset {
                audio_label: None,
                asset_id: "video".into(),
                kind: MediaKind::Video,
                relative_path: "items/item-1/video.mp4.partial".into(),
                bytes: 24,
                sha256: None,
                mime_type: Some("video/mp4".into()),
            };
            store.stage_asset("item-1", &staged).unwrap();
            store.stage_asset("stage-without-queue", &staged).unwrap();
        }

        for startup in 0..3 {
            let store = LibraryStore::open(&database).unwrap();
            let report = reconcile_startup_with_library_root(&store, &root).unwrap();
            assert_eq!(report.jobs_requeued, usize::from(startup == 0));
            assert_eq!(
                report.orphaned_staged_jobs_recovered,
                usize::from(startup == 0)
            );
            assert_eq!(report.orphaned_partial_files_removed, 0);
            assert_eq!(report.asset_mismatches_reported, 0);

            let jobs = store.load_download_snapshots().unwrap();
            assert_eq!(jobs.len(), 4, "repeat startup may not duplicate recovery");
            let job = |id: &str| jobs.iter().find(|s| s.job_id == id).unwrap();
            assert_eq!(job("item-1").state, DownloadState::Queued);
            assert_eq!(job("user-paused").state, DownloadState::Paused);
            assert_eq!(job("retry-wait").state, DownloadState::RetryWait);
            assert_eq!(job("retry-wait").retry_at_epoch_ms, Some(500));
            assert_eq!(job("stage-without-queue").state, DownloadState::Failed);
            assert_eq!(
                job("stage-without-queue").last_error.as_ref().unwrap().kind,
                ErrorKind::MissingAsset
            );
            assert_eq!(
                store.staged_job_ids().unwrap(),
                vec!["item-1".to_owned(), "stage-without-queue".to_owned()]
            );
            assert_eq!(
                std::fs::read(&partial).unwrap(),
                b"verifiable partial bytes"
            );
            assert_eq!(std::fs::read(&resume).unwrap(), b"checkpoint sidecar");
            assert_eq!(
                std::fs::read(&orphan_partial).unwrap(),
                b"unclaimed fixture"
            );
        }
    }

    #[test]
    fn stale_worker_lease_at_startup_cannot_reset_a_newer_reclaimed_attempt() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("reclaimed-lease.sqlite3");
        let recovery = LibraryStore::open(&path).unwrap();
        let worker = LibraryStore::open(&path).unwrap();
        let original = snapshot("same-job", DownloadState::Downloading);
        worker.save_download_snapshot(&original).unwrap();
        let stale_scan = recovery.load_download_snapshots().unwrap().remove(0);

        // A restarted service claims a newer attempt of the same download
        // before the old startup scan can persist its requeue decision.
        let mut reclaimed = original.clone();
        reclaimed.attempt += 1;
        reclaimed.bytes_downloaded += 128;
        worker.save_download_snapshot(&reclaimed).unwrap();
        assert!(
            !requeue_interrupted_snapshot_if_unchanged(&recovery, &stale_scan).unwrap(),
            "stale startup recovery must not overwrite the worker's newer lease"
        );
        assert_eq!(
            recovery.load_download_snapshots().unwrap(),
            vec![reclaimed.clone()]
        );
        drop(recovery);
        drop(worker);

        // The next real startup may legitimately requeue the latest worker
        // lease, but must retain its attempt and download checkpoint.
        let fresh = LibraryStore::open(&path).unwrap();
        assert_eq!(
            reconcile_startup_downloads(&fresh).unwrap().jobs_requeued,
            1
        );
        let recovered = fresh.load_download_snapshots().unwrap().remove(0);
        assert_eq!(recovered.state, DownloadState::Queued);
        assert_eq!(recovered.attempt, reclaimed.attempt);
        assert_eq!(recovered.bytes_downloaded, reclaimed.bytes_downloaded);
        assert_eq!(
            reconcile_startup_downloads(&fresh).unwrap().jobs_requeued,
            0
        );
    }
}
