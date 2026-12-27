//! What a queued audio language download may write over: nothing but the damaged file its
//! repair was asked for. Deletion, unsafe paths, cancellation, duplicates and restarts.

use super::restored::{Library, RESTORED, names};
use super::*;
use crate::audio_language_add::repair_audio_language;
use crate::download::test_hooks::{on_next_publication, on_next_replacement, on_next_write};
use crate::{
    FfiDownloadControlService, FfiStartupReconciliationService, ReplacedAudioRemoval,
    delete_replaced_library_item_audio_language,
};
use std::path::Path;

const DAMAGED: &[u8] = b"damaged";
const OTHER: &[u8] = b"something else entirely";

impl Library {
    /// The French file is there but cut to something else.
    fn with_french_damaged() -> Self {
        let library = Self::with_french_lost();
        std::fs::write(library.french(), DAMAGED).unwrap();
        library
    }

    fn partial(&self) -> PathBuf {
        self.directory.join("audio/.fr.4.m4a.partial")
    }

    fn control(&self) -> Arc<FfiDownloadControlService> {
        FfiDownloadControlService::open(self.setup.database.to_string_lossy().into_owned()).unwrap()
    }

    fn requests(&self) -> Vec<String> {
        self.setup.requests.lock().unwrap().clone()
    }

    fn run(&self) -> crate::FfiDownloadWorkerResult {
        self.setup.run(&job("fr"), 40_000)
    }

    /// Queues the repair against a server that does `action` when asked for the file, so
    /// that it happens in the middle of the transfer.
    fn repair_interrupted_by(&self, action: impl FnOnce() + Send + 'static) {
        let server = Server::http("127.0.0.1:0").unwrap();
        self.repair(FixtureSource::new(format!(
            "http://{}",
            server.server_addr()
        )));
        thread::spawn(move || {
            let request = server.recv().unwrap();
            action();
            request.respond(Response::from_data(BODY.to_vec())).unwrap();
        });
    }

    fn sql(&self, statement: &str) {
        rusqlite::Connection::open(&self.setup.database)
            .unwrap()
            .execute(statement, [])
            .unwrap();
    }

    fn reconcile(&self) {
        let result = FfiStartupReconciliationService::open(
            self.setup.database.to_string_lossy().into_owned(),
        )
        .unwrap()
        .startup_reconcile();
        assert_eq!(result.error, None);
    }

    fn error(&self) -> crate::CoreError {
        self.setup
            .library
            .load_download_snapshots()
            .unwrap()
            .into_iter()
            .find(|row| row.job_id == job("fr"))
            .unwrap()
            .last_error
            .unwrap()
    }

    /// The destination is left as `french` has it and the download failed in a way the
    /// viewer can retry, with nothing staged.
    fn assert_conflict(&self, result: &crate::FfiDownloadWorkerResult, french: &[u8]) {
        assert!(result.failed && !result.retry_wait, "{result:?}");
        assert_eq!(std::fs::read(self.french()).unwrap(), french);
        self.assert_everything_else_kept();
        assert_eq!(self.setup.state_of(&job("fr")), Some(DownloadState::Failed));
        let error = self.error();
        assert_eq!(
            (error.kind, error.retryable),
            (ErrorKind::Persistence, true)
        );
        assert!(
            error.message.contains("It was left as it is"),
            "{}",
            error.message
        );
        self.assert_nothing_staged();
    }

    fn assert_nothing_staged(&self) {
        assert!(self.setup.library.staged_job_ids().unwrap().is_empty());
        assert!(!self.partial().exists());
        assert!(!self.directory.join("audio/.fr.4.m4a.replaced").exists());
    }

    /// Stops after the transfer and before the commit, leaving what a real pause leaves.
    fn stop_before_commit(&self) {
        let control = self.control();
        on_next_publication(move |_| assert!(control.pause(job("fr")).updated));
        let result = self.run();
        assert!(result.paused, "{result:?}");
        assert_eq!(std::fs::read(self.partial()).unwrap(), BODY);
        self.setup.requests.lock().unwrap().clear();
    }

    /// The process died while the job ran; the next start queues it again.
    fn die_and_restart(&self) {
        self.sql(&format!(
            "UPDATE download_jobs SET state_json='\"Verifying\"' WHERE job_id='{}'",
            job("fr")
        ));
        self.reconcile();
        assert_eq!(self.setup.state_of(&job("fr")), Some(DownloadState::Queued));
    }
}

fn remove_video(database: &Path, root: &Path) -> crate::FfiLibraryRemoveResult {
    FfiLibraryRemoveService::open(database.to_string_lossy().into_owned())
        .unwrap()
        .remove_library_item(root.to_string_lossy().into_owned(), ITEM.into(), true)
}

fn write(path: PathBuf, content: &'static [u8]) -> impl FnOnce() + Send + 'static {
    move || std::fs::write(path, content).unwrap()
}

#[test]
fn the_damaged_file_that_was_authorized_is_replaced() {
    let library = Library::with_french_damaged();
    library.repair(library.setup.fresh_source());

    assert!(library.run().completed);

    assert_eq!(library.requests(), ["/fresh/fr.4"]);
    library.assert_finished_with(BODY);
}

#[test]
fn a_damaged_file_that_went_missing_is_fetched() {
    let library = Library::with_french_damaged();
    library.repair(library.setup.fresh_source());
    std::fs::remove_file(library.french()).unwrap();

    assert!(library.run().completed);

    library.assert_finished_with(BODY);
}

#[test]
fn a_damaged_file_that_became_healthy_is_kept_at_every_point() {
    let before = Library::with_french_damaged();
    before.repair(before.setup.fresh_source());
    std::fs::write(before.french(), RESTORED).unwrap();
    assert!(before.run().completed);
    assert!(before.requests().is_empty());
    before.assert_finished_with(RESTORED);

    let during = Library::with_french_damaged();
    during.repair_interrupted_by(write(during.french(), RESTORED));
    assert!(during.run().completed);
    during.assert_finished_with(RESTORED);

    let at_commit = Library::with_french_damaged();
    at_commit.repair(at_commit.setup.fresh_source());
    on_next_publication(|path| std::fs::write(path, RESTORED).unwrap());
    assert!(at_commit.run().completed);
    at_commit.assert_finished_with(RESTORED);

    let after_the_checks = Library::with_french_damaged();
    after_the_checks.repair(after_the_checks.setup.fresh_source());
    on_next_replacement(|path| std::fs::write(path, RESTORED).unwrap());
    assert!(after_the_checks.run().completed);
    after_the_checks.assert_finished_with(RESTORED);
}

#[test]
fn a_file_that_returns_as_the_copy_is_made_is_not_written_over() {
    for library in [Library::with_french_lost(), Library::with_french_damaged()] {
        library.repair(library.setup.fresh_source());
        on_next_write(|path| {
            assert!(
                crate::publication::is_locked(),
                "deletion waits for publication"
            );
            std::fs::write(path, RESTORED).unwrap();
        });

        assert!(library.run().completed);

        library.assert_finished_with(RESTORED);
    }
}

#[test]
fn another_damaged_file_is_not_the_authorized_one() {
    let before = Library::with_french_damaged();
    before.repair(before.setup.fresh_source());
    std::fs::write(before.french(), OTHER).unwrap();
    let result = before.run();
    assert!(before.requests().is_empty());
    before.assert_conflict(&result, OTHER);

    // A missing file was authorized, so no file that appears is.
    let appeared = Library::with_french_lost();
    appeared.repair(appeared.setup.fresh_source());
    std::fs::write(appeared.french(), OTHER).unwrap();
    let result = appeared.run();
    assert!(appeared.requests().is_empty());
    appeared.assert_conflict(&result, OTHER);

    let during = Library::with_french_damaged();
    during.repair_interrupted_by(write(during.french(), OTHER));
    let result = during.run();
    during.assert_conflict(&result, OTHER);

    let at_commit = Library::with_french_damaged();
    at_commit.repair(at_commit.setup.fresh_source());
    on_next_publication(|path| std::fs::write(path, OTHER).unwrap());
    let result = at_commit.run();
    at_commit.assert_conflict(&result, OTHER);

    // It changed between the last check and the move: what was moved is put back.
    let after_the_checks = Library::with_french_damaged();
    after_the_checks.repair(after_the_checks.setup.fresh_source());
    on_next_replacement(|path| std::fs::write(path, OTHER).unwrap());
    let result = after_the_checks.run();
    after_the_checks.assert_conflict(&result, OTHER);

    let as_the_copy_is_made = Library::with_french_lost();
    as_the_copy_is_made.repair(as_the_copy_is_made.setup.fresh_source());
    on_next_write(|path| std::fs::write(path, OTHER).unwrap());
    let result = as_the_copy_is_made.run();
    as_the_copy_is_made.assert_conflict(&result, OTHER);
}

#[test]
fn an_explicit_retry_authorizes_the_file_that_is_there_now() {
    let library = Library::with_french_damaged();
    library.repair(library.setup.fresh_source());
    std::fs::write(library.french(), OTHER).unwrap();
    let result = library.run();
    library.assert_conflict(&result, OTHER);

    assert!(library.control().retry(job("fr")).updated);
    assert!(library.run().completed);

    library.assert_finished_with(BODY);
}

#[test]
fn retrying_after_the_healthy_file_returned_fetches_nothing() {
    let library = Library::with_french_damaged();
    library.repair(library.setup.fresh_source());
    std::fs::write(library.french(), OTHER).unwrap();
    let result = library.run();
    library.assert_conflict(&result, OTHER);
    std::fs::write(library.french(), RESTORED).unwrap();

    assert!(library.control().retry(job("fr")).updated);
    assert!(library.run().completed);

    assert!(library.requests().is_empty());
    library.assert_finished_with(RESTORED);
}

#[test]
fn a_repair_queued_by_an_earlier_version_replaces_no_file_until_retried() {
    let library = Library::with_french_damaged();
    library.repair(library.setup.fresh_source());
    let strip = "UPDATE download_work_items SET plan_json=\
                 replace(plan_json, substr(plan_json, \
                 instr(plan_json, 'audio-language-repair:'), \
                 instr(substr(plan_json, instr(plan_json, 'audio-language-repair:')), '\"') - 1), \
                 'audio-language-repair')";
    library.sql(strip);
    let result = library.run();
    assert!(library.requests().is_empty());
    library.assert_conflict(&result, DAMAGED);

    assert!(library.control().retry(job("fr")).updated);
    assert!(library.run().completed);
    library.assert_finished_with(BODY);
}

#[test]
fn a_video_removed_during_the_transfer_or_before_the_commit_stays_removed() {
    let during = Library::with_french_damaged();
    let (database, root) = (
        during.setup.database.clone(),
        during.setup.dir.path().to_owned(),
    );
    during.repair_interrupted_by(move || assert!(remove_video(&database, &root).removed));
    assert!(!during.run().completed);

    let at_commit = Library::with_french_damaged();
    at_commit.repair(at_commit.setup.fresh_source());
    let (database, root) = (
        at_commit.setup.database.clone(),
        at_commit.setup.dir.path().to_owned(),
    );
    on_next_publication(move |_| assert!(remove_video(&database, &root).removed));
    assert!(!at_commit.run().completed);

    for library in [during, at_commit] {
        assert!(library.setup.library.get(ITEM).unwrap().is_none());
        assert!(
            library
                .setup
                .library
                .load_download_snapshots()
                .unwrap()
                .is_empty()
        );
        assert!(library.setup.library.staged_job_ids().unwrap().is_empty());
        assert!(!library.french().exists() && !library.partial().exists());
    }
}

#[test]
fn a_video_removal_waits_for_a_publication_and_then_removes_everything() {
    let library = Library::with_french_lost();
    library.repair(library.setup.fresh_source());
    let (database, root) = (
        library.setup.database.clone(),
        library.setup.dir.path().to_owned(),
    );
    let removal = Arc::new(std::sync::Mutex::new(None));
    let started = Arc::clone(&removal);
    on_next_write(move |_| {
        *started.lock().unwrap() = Some(thread::spawn(move || remove_video(&database, &root)));
    });

    library.run();
    let removed = removal.lock().unwrap().take().unwrap().join().unwrap();

    assert!(removed.removed, "{removed:?}");
    assert!(library.setup.library.get(ITEM).unwrap().is_none());
    assert!(!library.french().exists() && !library.partial().exists());
    assert!(library.setup.library.staged_job_ids().unwrap().is_empty());
}

#[test]
fn an_attachment_removed_before_the_commit_is_not_brought_back() {
    let library = Library::with_french_lost();
    library.repair(library.setup.fresh_source());
    let database = library.setup.database.clone();
    let (dir, control) = (library.setup.dir.path().to_owned(), library.control());
    on_next_publication(move |_| {
        // The app's own removal waits for the download to be canceled.
        let refused = FfiLibraryRemoveService::open(database.to_string_lossy().into_owned())
            .unwrap()
            .remove_audio_language(
                dir.to_string_lossy().into_owned(),
                ITEM.into(),
                "fr.4".into(),
                true,
            );
        assert!(!refused.removed, "{refused:?}");
        drop(control);
        rusqlite::Connection::open(database)
            .unwrap()
            .execute("DELETE FROM assets WHERE asset_id='audio:fr:fr.4'", [])
            .unwrap();
    });

    assert!(library.run().failed);

    assert_eq!(
        library.setup.asset_ids(),
        ["audio", "audio:de:de.4", "video"]
    );
    assert!(!library.french().exists());
    library.assert_nothing_staged();
}

#[cfg(unix)]
#[test]
fn a_link_at_the_destination_is_never_followed() {
    use std::os::unix::fs::symlink;
    let outside = tempfile::tempdir().unwrap();
    let victim = outside.path().join("fr.4.m4a");
    std::fs::write(&victim, DAMAGED).unwrap();
    let plant = |victim: PathBuf, path: PathBuf| {
        move || {
            let _ = std::fs::remove_file(&path);
            symlink(victim, path).unwrap();
        }
    };

    let before = Library::with_french_lost();
    before.repair(before.setup.fresh_source());
    plant(victim.clone(), before.french())();
    assert!(before.run().failed);
    assert!(before.requests().is_empty());

    let during = Library::with_french_damaged();
    during.repair_interrupted_by(plant(victim.clone(), during.french()));
    assert!(during.run().failed);

    let at_commit = Library::with_french_damaged();
    at_commit.repair(at_commit.setup.fresh_source());
    let planted = plant(victim.clone(), at_commit.french());
    on_next_publication(move |_| planted());
    assert!(at_commit.run().failed);

    let as_the_copy_is_made = Library::with_french_lost();
    as_the_copy_is_made.repair(as_the_copy_is_made.setup.fresh_source());
    let planted = plant(victim.clone(), as_the_copy_is_made.french());
    on_next_write(move |_| planted());
    assert!(as_the_copy_is_made.run().failed);

    let directory = Library::with_french_lost();
    directory.repair(directory.setup.fresh_source());
    std::fs::remove_dir_all(directory.directory.join("audio")).unwrap();
    symlink(outside.path(), directory.directory.join("audio")).unwrap();
    assert!(directory.run().failed);
    assert!(directory.requests().is_empty());

    assert_eq!(std::fs::read(&victim).unwrap(), DAMAGED);
    assert_eq!(names(outside.path()), ["fr.4.m4a"]);
    for library in [before, during, at_commit, as_the_copy_is_made] {
        assert!(library.french().is_symlink());
        assert!(!library.partial().exists());
        assert!(library.setup.library.staged_job_ids().unwrap().is_empty());
    }
}

#[test]
fn a_planned_path_in_another_items_directory_is_refused() {
    let library = Library::with_french_lost();
    library.repair(library.setup.fresh_source());
    let victim = library.setup.dir.path().join("items/other/fr.4.m4a");
    std::fs::create_dir_all(victim.parent().unwrap()).unwrap();
    std::fs::write(&victim, OTHER).unwrap();
    library.sql(&format!(
        "UPDATE download_work_items SET plan_json=replace(plan_json, \
         '{}/audio/fr.4.m4a', 'items/other/fr.4.m4a')",
        item_directory()
    ));

    assert!(library.run().failed);

    assert!(library.requests().is_empty());
    assert_eq!(std::fs::read(&victim).unwrap(), OTHER);
}

#[test]
fn a_repair_canceled_during_the_transfer_leaves_the_file_and_no_staged_data() {
    let library = Library::with_french_damaged();
    let control = library.control();
    library.repair_interrupted_by(move || assert!(control.cancel(job("fr")).updated));

    assert!(library.run().canceled);

    assert_eq!(std::fs::read(library.french()).unwrap(), DAMAGED);
    library.assert_everything_else_kept();
    assert_eq!(
        library.setup.state_of(&job("fr")),
        Some(DownloadState::Canceled)
    );
    assert!(library.setup.library.staged_job_ids().unwrap().is_empty());
    library.reconcile();
    assert!(!library.partial().exists());
}

#[test]
fn a_repair_canceled_before_the_commit_publishes_nothing() {
    let library = Library::with_french_damaged();
    library.repair(library.setup.fresh_source());
    let control = library.control();
    on_next_publication(move |_| assert!(control.cancel(job("fr")).updated));

    assert!(library.run().canceled);

    assert_eq!(std::fs::read(library.french()).unwrap(), DAMAGED);
    library.assert_everything_else_kept();
    assert_eq!(
        library.setup.state_of(&job("fr")),
        Some(DownloadState::Canceled)
    );
    library.assert_nothing_staged();
}

#[test]
fn canceling_a_paused_repair_drops_what_it_had_fetched() {
    let library = Library::with_french_damaged();
    library.repair(library.setup.fresh_source());
    library.stop_before_commit();

    assert!(library.control().cancel(job("fr")).updated);

    assert_eq!(std::fs::read(library.french()).unwrap(), DAMAGED);
    library.assert_everything_else_kept();
    library.assert_nothing_staged();
}

#[test]
fn a_restart_drops_what_a_canceled_repair_left_behind() {
    let library = Library::with_french_damaged();
    library.repair(library.setup.fresh_source());
    library.stop_before_commit();
    // Canceled, and the process died before anything was cleaned up.
    library.sql(&format!(
        "UPDATE download_jobs SET state_json='\"Canceled\"' WHERE job_id='{}'",
        job("fr")
    ));

    library.reconcile();

    assert_eq!(std::fs::read(library.french()).unwrap(), DAMAGED);
    library.assert_everything_else_kept();
    library.assert_nothing_staged();
}

#[test]
fn a_paused_repair_publishes_what_it_already_fetched() {
    let library = Library::with_french_damaged();
    library.repair(library.setup.fresh_source());
    library.stop_before_commit();
    assert_eq!(std::fs::read(library.french()).unwrap(), DAMAGED);

    assert!(library.control().resume(job("fr")).updated);
    assert!(library.run().completed);

    assert!(library.requests().is_empty());
    library.assert_finished_with(BODY);
}

#[test]
fn one_repair_runs_once_however_often_it_is_asked_for() {
    let library = Library::with_french_lost();
    library.repair(library.setup.fresh_source());
    let again = repair_audio_language(
        &library.setup.library,
        &library.setup.database,
        library.setup.dir.path(),
        ITEM,
        "fr.4",
        |_| Ok(library.setup.fresh_source() as Arc<dyn MediaSource>),
    );
    assert_eq!(
        again.unwrap_err().message,
        "this audio language is already in Downloads"
    );
    let second =
        FfiDownloadWorkerService::open(library.setup.database.to_string_lossy().into_owned())
            .unwrap();
    on_next_publication(move |_| assert!(!second.execute_job(job("fr"), 40_000, 1).executed));

    assert!(library.run().completed);
    assert!(!library.run().executed);

    assert_eq!(library.requests(), ["/fresh/fr.4"]);
    library.assert_finished_with(BODY);
}

#[test]
fn a_restart_before_publication_publishes_without_fetching_again() {
    for library in [Library::with_french_lost(), Library::with_french_damaged()] {
        library.repair(library.setup.fresh_source());
        library.stop_before_commit();
        library.die_and_restart();

        assert!(library.run().completed);

        assert!(library.requests().is_empty());
        library.assert_finished_with(BODY);
    }
}

#[test]
fn a_death_during_the_commit_is_finished_after_the_restart() {
    let library = Library::with_french_damaged();
    library.repair(library.setup.fresh_source());
    on_next_write(|_| panic!("the process dies here"));
    let died = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| library.run()));
    assert!(died.is_err());
    // The damaged file had been moved aside and nothing had taken its place.
    assert!(!library.french().exists());
    library.setup.requests.lock().unwrap().clear();
    library.reconcile();

    assert!(library.run().completed);

    assert!(library.requests().is_empty());
    library.assert_finished_with(BODY);
}

#[test]
fn a_copy_cut_off_by_a_restart_is_completed() {
    let library = Library::with_french_lost();
    library.repair(library.setup.fresh_source());
    library.stop_before_commit();
    std::fs::write(library.french(), &BODY[..5]).unwrap();
    library.die_and_restart();

    assert!(library.run().completed);

    assert!(library.requests().is_empty());
    library.assert_finished_with(BODY);
}

#[test]
fn a_restart_after_publication_records_the_file() {
    let library = Library::with_french_damaged();
    library.repair(library.setup.fresh_source());
    library.stop_before_commit();
    std::fs::write(library.french(), BODY).unwrap();
    library.die_and_restart();

    assert!(library.run().completed);

    assert!(library.requests().is_empty());
    library.assert_finished_with(BODY);
}

#[test]
fn a_file_restored_while_the_app_was_dead_wins_over_the_staged_one() {
    let library = Library::with_french_damaged();
    library.repair(library.setup.fresh_source());
    library.stop_before_commit();
    std::fs::write(library.french(), RESTORED).unwrap();
    library.die_and_restart();

    assert!(library.run().completed);

    assert!(library.requests().is_empty());
    library.assert_finished_with(RESTORED);
}

/// A repair whose new file has another name than the one stored.
fn moving_repair() -> (Library, PathBuf) {
    let library = Library::with_french_lost();
    let old = library.directory.join("audio/fr.4.webm");
    std::fs::write(&old, DAMAGED).unwrap();
    library.sql(&format!(
        "UPDATE assets SET relative_path='{}/audio/fr.4.webm' WHERE asset_id='audio:fr:fr.4'",
        item_directory()
    ));
    library.repair(library.setup.fresh_source());
    (library, old)
}

#[test]
fn a_repair_that_moves_the_file_removes_only_the_damaged_one_it_saw() {
    let (library, old) = moving_repair();
    assert!(library.run().completed);
    assert!(!old.exists());
    library.assert_finished_with(BODY);

    let (changed, old) = moving_repair();
    let path = old.clone();
    on_next_publication(move |_| std::fs::write(path, OTHER).unwrap());
    assert!(changed.run().failed);
    assert_eq!(std::fs::read(&old).unwrap(), OTHER);
    assert!(!changed.french().exists());
    changed.assert_nothing_staged();

    let (restored, old) = moving_repair();
    let path = old.clone();
    on_next_publication(move |_| std::fs::write(path, RESTORED).unwrap());
    assert!(restored.run().completed);
    assert_eq!(std::fs::read(&old).unwrap(), RESTORED);
    assert!(!restored.french().exists());
    restored.assert_nothing_staged();

    let (occupied, old) = moving_repair();
    std::fs::write(occupied.french(), OTHER).unwrap();
    assert!(occupied.run().failed);
    assert_eq!(std::fs::read(occupied.french()).unwrap(), OTHER);
    assert_eq!(std::fs::read(&old).unwrap(), DAMAGED);
}

#[test]
fn adding_a_language_never_writes_over_an_unknown_file() {
    for (found, kept) in [(OTHER, false), (BODY, true)] {
        let setup = library_with(true);
        assert!(setup.add(&setup.fresh_source(), "fr.4").unwrap().is_some());
        let french = setup
            .dir
            .path()
            .join(item_directory())
            .join("audio/fr.4.m4a");
        std::fs::create_dir_all(french.parent().unwrap()).unwrap();
        std::fs::write(&french, found).unwrap();

        let result = setup.run(&job("fr"), 20_000);

        // The same bytes are adopted; anything else stays and the language is not added.
        assert_eq!(result.completed, kept, "{result:?}");
        assert_eq!(result.failed, !kept, "{result:?}");
        assert_eq!(std::fs::read(&french).unwrap(), found);
        assert_eq!(
            setup.asset_ids().contains(&"audio:fr:fr.4".to_owned()),
            kept
        );
        assert!(setup.library.staged_job_ids().unwrap().is_empty());
        assert_eq!(names(french.parent().unwrap()), ["fr.4.m4a"]);
    }
}

/// German is to be removed once French replaces it.
fn replace_german(library: &Library) -> Result<ReplacedAudioRemoval, crate::CoreError> {
    delete_replaced_library_item_audio_language(
        &library.setup.library,
        library.setup.dir.path(),
        ITEM,
        "de.4",
        &["fr.4".to_owned()],
    )
}

fn assert_german_waits(library: &Library) {
    assert_eq!(
        replace_german(library).unwrap(),
        ReplacedAudioRemoval::NotReady(vec!["fr.4".into()])
    );
    library.assert_everything_else_kept();
}

fn assert_german_removed(library: &Library) {
    assert_eq!(
        replace_german(library).unwrap(),
        ReplacedAudioRemoval::Removed
    );
    assert_eq!(std::fs::read(library.french()).unwrap(), BODY);
    assert_eq!(names(&library.directory.join("audio")), ["fr.4.m4a"]);
}

/// A replacement that is only staged, or published but not yet recorded, replaces nothing.
#[test]
fn a_replacement_that_is_still_being_saved_keeps_the_old_language() {
    // Transferred, not published.
    let at_commit = Library::with_french_lost();
    at_commit.repair(at_commit.setup.fresh_source());
    assert_german_waits(&at_commit);
    let seen = std::rc::Rc::new(std::cell::Cell::new(false));
    let (database, root, ran) = (
        at_commit.setup.database.clone(),
        at_commit.setup.dir.path().to_owned(),
        std::rc::Rc::clone(&seen),
    );
    on_next_publication(move |_| {
        let store = LibraryStore::open(database).unwrap();
        let waits = delete_replaced_library_item_audio_language(
            &store,
            &root,
            ITEM,
            "de.4",
            &["fr.4".to_owned()],
        );
        assert_eq!(
            waits.unwrap(),
            ReplacedAudioRemoval::NotReady(vec!["fr.4".into()])
        );
        // Nor may the language being published be removed under it.
        let busy = delete_replaced_library_item_audio_language(
            &store,
            &root,
            ITEM,
            "fr.4",
            &["de.4".to_owned()],
        );
        assert!(busy.is_err(), "{busy:?}");
        ran.set(true);
    });
    assert!(at_commit.run().completed);
    assert!(seen.get());
    assert_german_removed(&at_commit);

    // The same with a pause in between, and after a death once the copy was made: the
    // file is then there and the right size, but its download is not finished.
    let paused = Library::with_french_lost();
    paused.repair(paused.setup.fresh_source());
    paused.stop_before_commit();
    assert_german_waits(&paused);
    std::fs::write(paused.french(), BODY).unwrap();
    assert_german_waits(&paused);
    paused.die_and_restart();
    assert_german_waits(&paused);
    assert!(paused.run().completed);
    assert_german_removed(&paused);
}

/// A removal asked for while the file is being written waits, then takes all of it.
#[test]
fn a_language_removal_waits_for_its_publication_and_then_removes_everything() {
    let library = Library::with_french_lost();
    library.repair(library.setup.fresh_source());
    let (database, root) = (
        library.setup.database.clone(),
        library.setup.dir.path().to_owned(),
    );
    let removal = Arc::new(std::sync::Mutex::new(None));
    let started = Arc::clone(&removal);
    on_next_write(move |_| {
        assert!(crate::publication::is_locked());
        *started.lock().unwrap() = Some(thread::spawn(move || {
            crate::delete_library_item_audio_language(
                &LibraryStore::open(database).unwrap(),
                &root,
                ITEM,
                "fr.4",
            )
        }));
    });

    assert!(library.run().completed);
    let removed = removal.lock().unwrap().take().unwrap().join().unwrap();

    removed.unwrap();
    assert_removed_french_left_nothing(&library);
}

#[test]
fn removing_a_paused_language_drops_what_it_had_staged() {
    let library = Library::with_french_lost();
    library.repair(library.setup.fresh_source());
    library.stop_before_commit();

    crate::delete_library_item_audio_language(
        &library.setup.library,
        library.setup.dir.path(),
        ITEM,
        "fr.4",
    )
    .unwrap();

    assert!(!library.run().executed);
    assert_removed_french_left_nothing(&library);
}

fn assert_removed_french_left_nothing(library: &Library) {
    assert_eq!(
        library.setup.asset_ids(),
        ["audio", "audio:de:de.4", "video"]
    );
    assert_eq!(library.setup.state_of(&job("fr")), None);
    assert_eq!(names(&library.directory.join("audio")), ["de.4.m4a"]);
    assert!(library.setup.library.staged_job_ids().unwrap().is_empty());
}
