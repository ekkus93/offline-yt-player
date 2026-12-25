//! A stored language whose file has gone (ADR 0008): inventory, repair and removal.

use super::*;
use crate::audio_language_add::repair_audio_language;
use crate::{CoreError, FfiAudioFileState, FfiAudioInventoryTrack, FfiDownloadState};
use std::path::Path;

/// An item with French and German saved, French chosen for playback.
fn dubbed() -> Setup {
    let setup = library_with(true);
    let source = setup.fresh_source();
    for (track, language, now) in [("fr.4", "fr", 20_000), ("de.4", "de", 30_000)] {
        assert!(setup.add(&source, track).unwrap().is_some());
        assert!(setup.run(&job(language), now).completed);
    }
    setup
        .library
        .save_selected_audio_track(ITEM, Some("fr.4"))
        .unwrap();
    setup.requests.lock().unwrap().clear();
    setup
}

impl Setup {
    fn file(&self, name: &str) -> PathBuf {
        self.dir.path().join(item_directory()).join(name)
    }

    fn french(&self) -> PathBuf {
        self.file("audio/fr.4.m4a")
    }

    fn repair_with(
        &self,
        track_id: &str,
        select: impl FnOnce(&str) -> Result<Arc<dyn MediaSource>, CoreError>,
    ) -> Result<Option<String>, CoreError> {
        repair_audio_language(
            &self.library,
            &self.database,
            self.dir.path(),
            ITEM,
            track_id,
            select,
        )
    }

    fn repair(
        &self,
        source: &Arc<FixtureSource>,
        track_id: &str,
    ) -> Result<Option<String>, CoreError> {
        let source: Arc<dyn MediaSource> = source.clone();
        self.repair_with(track_id, |_| Ok(source))
    }

    fn inventory(&self) -> Vec<FfiAudioInventoryTrack> {
        let result = FfiLibraryPlaybackService::open(self.database.to_string_lossy().into_owned())
            .unwrap()
            .library_audio_inventory(self.dir.path().to_string_lossy().into_owned());
        assert_eq!(result.error_message, None);
        result
            .items
            .into_iter()
            .flat_map(|item| item.tracks)
            .collect()
    }

    fn track(&self, track_id: &str) -> FfiAudioInventoryTrack {
        self.inventory()
            .into_iter()
            .find(|track| track.track_id == track_id)
            .unwrap()
    }

    fn remove(&self, track_id: &str) -> crate::FfiLibraryRemoveResult {
        FfiLibraryRemoveService::open(self.database.to_string_lossy().into_owned())
            .unwrap()
            .remove_audio_language(
                self.dir.path().to_string_lossy().into_owned(),
                ITEM.into(),
                track_id.into(),
                true,
            )
    }

    fn control(&self) -> Arc<FfiDownloadControlService> {
        FfiDownloadControlService::open(self.database.to_string_lossy().into_owned()).unwrap()
    }

    fn sql(&self, statement: &str) {
        rusqlite::Connection::open(&self.database)
            .unwrap()
            .execute(statement, [])
            .unwrap();
    }

    fn job_ids(&self) -> Vec<String> {
        let mut ids: Vec<_> = self
            .library
            .load_download_snapshots()
            .unwrap()
            .into_iter()
            .map(|row| row.job_id)
            .filter(|id| id != ITEM)
            .collect();
        ids.sort();
        ids
    }
}

fn assert_repair_refused(setup: &Setup, track_id: &str, kind: ErrorKind, message: &str) {
    let before = setup.everything();
    let source = setup.fresh_source();
    let error = setup.repair(&source, track_id).unwrap_err();
    assert_eq!((error.kind, error.message.as_str()), (kind, message));
    assert_eq!(
        source.resolves.load(Ordering::Relaxed),
        0,
        "refused offline"
    );
    assert_eq!(setup.everything(), before);
}

/// FIX-01: the finding, and what replaces it.
#[test]
fn a_stored_language_whose_file_is_gone_can_be_fetched_again() {
    let setup = dubbed();
    let german = std::fs::read(setup.file("audio/de.4.m4a")).unwrap();
    let original = std::fs::read(setup.file("audio.m4a")).unwrap();
    std::fs::remove_file(setup.french()).unwrap();

    // The plain add still refuses a stored language; the app has to repair it.
    let error = setup.add(&setup.fresh_source(), "fr.4").unwrap_err();
    assert_eq!(error.message, "this video already has that audio language");
    let french = setup.track("fr.4");
    assert_eq!(french.file_state, FfiAudioFileState::Missing);
    assert_eq!(
        (french.language.as_str(), french.display_name.as_deref()),
        ("fr", Some("French"))
    );
    assert_eq!(french.size_bytes, Some(BODY.len() as u64));
    assert_eq!(french.download_job_id, None);
    assert_eq!(setup.track("de.4").file_state, FfiAudioFileState::Present);

    let source = setup.fresh_source();
    assert_eq!(setup.repair(&source, "fr.4").unwrap(), Some(job("fr")));
    assert_eq!(source.resolves.load(Ordering::Relaxed), 1);
    let queued = setup.track("fr.4");
    assert_eq!(queued.file_state, FfiAudioFileState::Missing);
    assert_eq!(queued.download_state, Some(FfiDownloadState::Queued));
    assert_eq!(queued.download_job_id, Some(job("fr")));

    assert!(setup.run(&job("fr"), 40_000).completed);
    assert_eq!(*setup.requests.lock().unwrap(), ["/fresh/fr.4"]);
    assert_eq!(
        setup.asset_ids(),
        ["audio", "audio:de:de.4", "audio:fr:fr.4", "video"]
    );
    assert_eq!(std::fs::read(setup.french()).unwrap(), BODY);
    assert_eq!(std::fs::read(setup.file("audio/de.4.m4a")).unwrap(), german);
    assert_eq!(std::fs::read(setup.file("audio.m4a")).unwrap(), original);
    assert_eq!(setup.track("fr.4").file_state, FfiAudioFileState::Present);
    assert_eq!(setup.track("fr.4").download_job_id, None);
    assert_eq!(
        setup.library.selected_audio_track_id(ITEM).unwrap(),
        Some("fr.4".into())
    );
}

#[test]
fn a_healthy_the_original_and_an_unknown_language_are_not_repaired() {
    let setup = dubbed();
    assert_repair_refused(
        &setup,
        "fr.4",
        ErrorKind::InvalidInput,
        "this audio language is already saved",
    );
    for original in ["audio", "ko.2"] {
        assert_repair_refused(
            &setup,
            original,
            ErrorKind::InvalidInput,
            "The original audio is already part of this video",
        );
    }
    assert_repair_refused(
        &setup,
        "xx.4",
        ErrorKind::MissingAsset,
        "Audio language was not found",
    );
}

#[test]
fn a_damaged_file_is_replaced() {
    let setup = dubbed();
    std::fs::write(setup.french(), b"cut").unwrap();
    assert_eq!(setup.track("fr.4").file_state, FfiAudioFileState::Damaged);
    assert!(
        setup
            .repair(&setup.fresh_source(), "fr.4")
            .unwrap()
            .is_some()
    );
    assert!(setup.run(&job("fr"), 40_000).completed);
    assert_eq!(std::fs::read(setup.french()).unwrap(), BODY);
}

#[test]
fn a_repeated_or_active_repair_is_one_download() {
    let setup = dubbed();
    std::fs::remove_file(setup.french()).unwrap();
    assert!(
        setup
            .repair(&setup.fresh_source(), "fr.4")
            .unwrap()
            .is_some()
    );
    let mut snapshot = setup
        .library
        .load_download_snapshots()
        .unwrap()
        .into_iter()
        .find(|row| row.job_id == job("fr"))
        .unwrap();
    for state in [
        DownloadState::Queued,
        DownloadState::Resolving,
        DownloadState::Downloading,
        DownloadState::Verifying,
        DownloadState::RetryWait,
        DownloadState::Paused,
    ] {
        snapshot.state = state;
        setup.library.save_download_snapshot(&snapshot).unwrap();
        assert_repair_refused(
            &setup,
            "fr.4",
            ErrorKind::InvalidInput,
            "this audio language is already in Downloads",
        );
    }
    assert!(setup.job_ids().contains(&job("fr")));
}

#[test]
fn two_repairs_resolving_at_once_queue_one_download() {
    let setup = dubbed();
    std::fs::remove_file(setup.french()).unwrap();
    let second = setup.repair_with("fr.4", |_| {
        assert!(
            setup
                .repair(&setup.fresh_source(), "fr.4")
                .unwrap()
                .is_some()
        );
        Ok(setup.fresh_source() as Arc<dyn MediaSource>)
    });
    assert_eq!(second.unwrap(), None);
    assert_eq!(
        setup
            .job_ids()
            .iter()
            .filter(|id| **id == job("fr"))
            .count(),
        1
    );
    assert!(setup.run(&job("fr"), 40_000).completed);
    assert_eq!(*setup.requests.lock().unwrap(), ["/fresh/fr.4"]);
}

#[test]
fn a_canceled_or_failed_repair_can_be_repeated() {
    let setup = dubbed();
    std::fs::remove_file(setup.french()).unwrap();
    assert!(
        setup
            .repair(&setup.fresh_source(), "fr.4")
            .unwrap()
            .is_some()
    );
    assert!(setup.control().cancel(job("fr")).updated);
    assert_eq!(
        setup.track("fr.4").download_state,
        Some(FfiDownloadState::Canceled)
    );

    let expired = FixtureSource::new(format!("{}/expired", setup.server));
    assert_eq!(setup.repair(&expired, "fr.4").unwrap(), Some(job("fr")));
    assert!(setup.run(&job("fr"), 40_000).failed);
    let failed = setup.track("fr.4");
    assert_eq!(failed.file_state, FfiAudioFileState::Missing);
    assert_eq!(failed.download_state, Some(FfiDownloadState::Failed));
    assert!(failed.download_error.is_some());

    assert_eq!(
        setup.repair(&setup.fresh_source(), "fr.4").unwrap(),
        Some(job("fr"))
    );
    assert!(setup.run(&job("fr"), 50_000).completed);
    assert_eq!(std::fs::read(setup.french()).unwrap(), BODY);
}

#[test]
fn a_repair_interrupted_by_a_restart_finishes() {
    let setup = dubbed();
    std::fs::remove_file(setup.french()).unwrap();
    assert!(
        setup
            .repair(&setup.fresh_source(), "fr.4")
            .unwrap()
            .is_some()
    );
    // The process died while transferring.
    setup.sql(&format!(
        "UPDATE download_jobs SET state_json='\"Downloading\"' WHERE job_id='{}'",
        job("fr")
    ));
    let reopened = LibraryStore::open(&setup.database).unwrap();
    crate::reconcile_startup_with_library_root(&reopened, setup.dir.path()).unwrap();
    assert_eq!(setup.state_of(&job("fr")), Some(DownloadState::Queued));
    let worker =
        FfiDownloadWorkerService::open(setup.database.to_string_lossy().into_owned()).unwrap();
    assert!(worker.execute_job(job("fr"), 50_000, 1).completed);
    assert_eq!(std::fs::read(setup.french()).unwrap(), BODY);
    // The startup report of the broken item goes with the repair.
    assert!(!setup.job_ids().iter().any(|id| id.starts_with("repair:")));
}

#[test]
fn removing_the_language_drops_the_startup_recovery_record_too() {
    let setup = dubbed();
    std::fs::remove_file(setup.french()).unwrap();
    crate::reconcile_startup_with_library_root(&setup.library, setup.dir.path()).unwrap();
    let recovery = format!("repair:{ITEM}");
    assert!(setup.job_ids().contains(&recovery));
    assert!(setup.remove("fr.4").removed);
    assert!(!setup.job_ids().contains(&recovery));
}

#[test]
fn a_video_removed_during_a_repair_stays_removed() {
    let setup = dubbed();
    std::fs::remove_file(setup.french()).unwrap();
    let service =
        FfiLibraryRemoveService::open(setup.database.to_string_lossy().into_owned()).unwrap();
    let root = setup.dir.path().to_string_lossy().into_owned();
    let result = setup.repair_with("fr.4", |_| {
        let removed = service.remove_library_item(root.clone(), ITEM.into(), true);
        assert!(removed.removed, "{removed:?}");
        Ok(setup.fresh_source() as Arc<dyn MediaSource>)
    });
    assert_eq!(result.unwrap(), None);
    assert!(setup.job_ids().is_empty());
    assert!(setup.library.get(ITEM).unwrap().is_none());
}

#[test]
fn a_language_removed_during_a_repair_stays_removed() {
    let setup = dubbed();
    std::fs::remove_file(setup.french()).unwrap();
    let result = setup.repair_with("fr.4", |_| {
        assert!(setup.remove("fr.4").removed);
        Ok(setup.fresh_source() as Arc<dyn MediaSource>)
    });
    assert_eq!(result.unwrap(), None);
    assert!(!setup.job_ids().contains(&job("fr")));
    assert_eq!(setup.asset_ids(), ["audio", "audio:de:de.4", "video"]);
}

#[test]
fn removing_a_language_takes_its_queued_repair_with_it() {
    let setup = dubbed();
    std::fs::remove_file(setup.french()).unwrap();
    assert!(
        setup
            .repair(&setup.fresh_source(), "fr.4")
            .unwrap()
            .is_some()
    );
    assert!(setup.remove("fr.4").removed);
    assert!(!setup.job_ids().contains(&job("fr")));
    assert!(!setup.run(&job("fr"), 40_000).completed);
    assert!(!setup.french().exists());
    assert!(setup.requests.lock().unwrap().is_empty());
}

#[test]
fn a_repair_left_queued_after_a_removal_does_not_bring_the_language_back() {
    let setup = dubbed();
    std::fs::remove_file(setup.french()).unwrap();
    assert!(
        setup
            .repair(&setup.fresh_source(), "fr.4")
            .unwrap()
            .is_some()
    );
    setup.sql("DELETE FROM assets WHERE asset_id='audio:fr:fr.4'");
    let result = setup.run(&job("fr"), 40_000);
    assert!(result.failed, "{result:?}");
    assert!(setup.requests.lock().unwrap().is_empty());
    assert_eq!(setup.asset_ids(), ["audio", "audio:de:de.4", "video"]);
}

#[test]
fn a_record_removed_during_the_transfer_is_not_attached_again() {
    let setup = dubbed();
    std::fs::remove_file(setup.french()).unwrap();
    let server = tiny_http::Server::http("127.0.0.1:0").unwrap();
    let links = format!("http://{}", server.server_addr());
    let database = setup.database.clone();
    let serving = thread::spawn(move || {
        let request = server.recv().unwrap();
        rusqlite::Connection::open(database)
            .unwrap()
            .execute("DELETE FROM assets WHERE asset_id='audio:fr:fr.4'", [])
            .unwrap();
        request.respond(Response::from_data(BODY.to_vec())).unwrap();
    });
    assert!(
        setup
            .repair(&FixtureSource::new(links), "fr.4")
            .unwrap()
            .is_some()
    );
    let result = setup.run(&job("fr"), 40_000);
    serving.join().unwrap();
    assert!(result.failed, "{result:?}");
    assert_eq!(setup.asset_ids(), ["audio", "audio:de:de.4", "video"]);
    assert!(!setup.french().exists());
}

#[test]
fn a_file_that_returns_while_resolving_is_left_alone() {
    let setup = dubbed();
    std::fs::remove_file(setup.french()).unwrap();
    let error = setup
        .repair_with("fr.4", |_| {
            std::fs::write(setup.french(), BODY).unwrap();
            Ok(setup.fresh_source() as Arc<dyn MediaSource>)
        })
        .unwrap_err();
    assert_eq!(error.message, "this audio language is already saved");
    // Only the finished first download: nothing new was queued.
    assert_eq!(setup.state_of(&job("fr")), Some(DownloadState::Completed));
}

const UNSAFE: &str = "this audio language has an unsafe file path and cannot be repaired";

fn assert_unsafe(setup: &Setup) {
    assert_eq!(
        setup.track("fr.4").file_state,
        FfiAudioFileState::UnsafePath
    );
    let source = setup.fresh_source();
    let error = setup.repair(&source, "fr.4").unwrap_err();
    assert_eq!(
        (error.kind, error.message.as_str()),
        (ErrorKind::InvalidInput, UNSAFE)
    );
    assert_eq!(source.resolves.load(Ordering::Relaxed), 0);
    // Only the finished first download: nothing new was queued.
    assert_eq!(setup.state_of(&job("fr")), Some(DownloadState::Completed));
}

#[cfg(unix)]
#[test]
fn a_linked_file_or_directory_is_unsafe_and_never_written_through() {
    use std::os::unix::fs::symlink;
    let outside = tempfile::tempdir().unwrap();
    let victim = outside.path().join("fr.4.m4a");
    std::fs::write(&victim, BODY).unwrap();

    let setup = dubbed();
    std::fs::remove_file(setup.french()).unwrap();
    symlink(&victim, setup.french()).unwrap();
    assert_unsafe(&setup);

    let setup = dubbed();
    std::fs::remove_dir_all(setup.file("audio")).unwrap();
    symlink(outside.path(), setup.file("audio")).unwrap();
    assert_unsafe(&setup);
    assert!(!setup.remove("fr.4").removed);
    assert_eq!(std::fs::read(&victim).unwrap(), BODY);
}

#[test]
fn a_path_outside_the_item_or_shared_with_another_file_is_unsafe() {
    for path in [
        "items/other/fr.4.m4a".to_owned(),
        "../fr.4.m4a".to_owned(),
        format!("{}/audio.m4a", item_directory()),
    ] {
        let setup = dubbed();
        setup.sql(&format!(
            "UPDATE assets SET relative_path='{path}' WHERE asset_id='audio:fr:fr.4'"
        ));
        assert_unsafe(&setup);
    }
}

#[cfg(unix)]
#[test]
fn a_file_that_cannot_be_checked_is_not_reported_missing() {
    use std::os::unix::fs::PermissionsExt;
    let mode = |path: &Path, mode| {
        std::fs::set_permissions(path, std::fs::Permissions::from_mode(mode)).unwrap();
    };
    let setup = dubbed();
    for (path, restored) in [(setup.french(), 0o600), (setup.file("audio"), 0o700)] {
        mode(&path, 0o000);
        // Permissions do not stop the superuser.
        if std::fs::File::open(setup.french()).is_ok() {
            mode(&path, restored);
            return;
        }
        let state = setup.track("fr.4").file_state;
        let source = setup.fresh_source();
        let repair = setup.repair(&source, "fr.4");
        let removal = (restored == 0o700).then(|| setup.remove("fr.4"));
        mode(&path, restored);

        assert_eq!(state, FfiAudioFileState::Inaccessible);
        let error = repair.unwrap_err();
        assert_eq!(
            (error.kind, error.message.as_str(), error.retryable),
            (
                ErrorKind::Persistence,
                "this audio file cannot be checked right now",
                true
            )
        );
        assert_eq!(source.resolves.load(Ordering::Relaxed), 0);
        // A file that cannot be deleted keeps its record.
        assert!(removal.is_none_or(|result| !result.removed));
        assert_eq!(setup.track("fr.4").file_state, FfiAudioFileState::Present);
    }
}

#[test]
fn a_source_that_dropped_the_track_says_so_and_the_record_can_still_go_offline() {
    let setup = dubbed();
    std::fs::remove_file(setup.french()).unwrap();
    let partial = setup.file("audio/.fr.4.m4a.partial");
    std::fs::write(&partial, b"part").unwrap();
    let before = setup.everything();
    let source: Arc<dyn MediaSource> = Arc::new(crate::DirectFixtureSource::with_entries([(
        ITEM.to_owned(),
        crate::FixtureMedia {
            media_id: "media".into(),
            title: "Single track".into(),
            duration_ms: 1,
            media_url: ITEM.into(),
            thumbnail_url: None,
            bytes: None,
        },
    )]));
    let error = setup.repair_with("fr.4", |_| Ok(source)).unwrap_err();
    assert_eq!(error.message, "This source offers no extra audio languages");
    assert_eq!(setup.everything(), before);

    // Removal asks no source for anything.
    assert!(setup.remove("fr.4").removed);
    assert!(setup.requests.lock().unwrap().is_empty());
    assert!(!partial.exists());
    assert_eq!(setup.asset_ids(), ["audio", "audio:de:de.4", "video"]);
    assert_eq!(setup.library.selected_audio_track_id(ITEM).unwrap(), None);
    assert!(setup.inventory().iter().all(|t| t.track_id != "fr.4"));
    assert!(!setup.remove("ko.2").removed);
    assert!(!setup.remove("audio").removed);
}

#[test]
fn a_language_that_was_never_saved_is_listed_and_retried_by_the_same_call() {
    let setup = library_with(true);
    let expired = FixtureSource::new(format!("{}/expired", setup.server));
    assert!(setup.add(&expired, "fr.4").unwrap().is_some());
    assert!(setup.run(&job("fr"), 20_000).failed);
    let french = setup.track("fr.4");
    assert_eq!(french.file_state, FfiAudioFileState::NotSaved);
    assert_eq!(french.display_name.as_deref(), Some("French"));
    assert_eq!(french.size_bytes, Some(BODY.len() as u64));
    assert_eq!(french.download_state, Some(FfiDownloadState::Failed));

    assert_eq!(
        setup.repair(&setup.fresh_source(), "fr.4").unwrap(),
        Some(job("fr"))
    );
    assert!(setup.run(&job("fr"), 30_000).completed);
    assert_eq!(setup.track("fr.4").file_state, FfiAudioFileState::Present);
}

#[test]
fn the_exported_repair_reports_refusals() {
    let setup = dubbed();
    let result = setup.control().repair_audio_language(
        setup.dir.path().to_string_lossy().into_owned(),
        ITEM.into(),
        "fr.4".into(),
    );
    assert!(!result.updated && result.job_id.is_none(), "{result:?}");
    assert_eq!(
        result.error.unwrap().message,
        "this audio language is already saved"
    );
}
