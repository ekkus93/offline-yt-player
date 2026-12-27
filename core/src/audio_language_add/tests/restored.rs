//! A healthy file that comes back while its repair is pending is the file to keep.

use super::*;
use crate::FfiAudioFileState;
use crate::audio_language_add::repair_audio_language;
use crate::download::test_hooks::on_next_publication;

/// The same length as the downloaded file, so it is healthy, with different bytes.
pub(super) const RESTORED: &[u8] = b"restored healthy french file ";

pub(super) struct Library {
    pub(super) setup: Setup,
    pub(super) directory: PathBuf,
    german: Vec<u8>,
    original: Vec<u8>,
    video: Vec<u8>,
}

impl Library {
    /// French and German saved, French chosen, then the French file lost.
    pub(super) fn with_french_lost() -> Self {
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
        let directory = setup.dir.path().join(item_directory());
        let read = |name: &str| std::fs::read(directory.join(name)).unwrap();
        let (german, original, video) =
            (read("audio/de.4.m4a"), read("audio.m4a"), read("video.mp4"));
        std::fs::remove_file(directory.join("audio/fr.4.m4a")).unwrap();
        setup.requests.lock().unwrap().clear();
        Self {
            setup,
            directory,
            german,
            original,
            video,
        }
    }

    pub(super) fn french(&self) -> PathBuf {
        self.directory.join("audio/fr.4.m4a")
    }

    pub(super) fn repair(&self, source: Arc<FixtureSource>) {
        let queued = repair_audio_language(
            &self.setup.library,
            &self.setup.database,
            self.setup.dir.path(),
            ITEM,
            "fr.4",
            |_| Ok(source as Arc<dyn MediaSource>),
        );
        assert_eq!(queued.unwrap(), Some(job("fr")));
    }

    /// The restored file is byte for byte what came back, nothing else moved, and the
    /// repair is finished with nothing left behind.
    fn assert_restored_file_kept(&self) {
        self.assert_finished_with(RESTORED);
    }

    pub(super) fn assert_finished_with(&self, french: &[u8]) {
        assert_eq!(std::fs::read(self.french()).unwrap(), french);
        self.assert_everything_else_kept();
        assert_eq!(
            self.setup.state_of(&job("fr")),
            Some(DownloadState::Completed)
        );
        assert!(
            DurableDownloadWorkStore::open(&self.setup.database)
                .unwrap()
                .load_one(&job("fr"))
                .unwrap()
                .is_none()
        );
        assert!(self.setup.library.staged_job_ids().unwrap().is_empty());
        assert_eq!(
            names(&self.directory.join("audio")),
            ["de.4.m4a", "fr.4.m4a"]
        );
        let item = self.setup.library.get(ITEM).unwrap().unwrap();
        let french = item
            .assets
            .iter()
            .find(|asset| asset.asset_id == "audio:fr:fr.4")
            .unwrap();
        assert_eq!(
            crate::audio_inventory::audio_file_state(self.setup.dir.path(), &item, french),
            FfiAudioFileState::Present
        );
    }

    /// The other languages, the original audio, the video, the single registration of
    /// each and the chosen language.
    pub(super) fn assert_everything_else_kept(&self) {
        let read = |name: &str| std::fs::read(self.directory.join(name)).unwrap();
        assert_eq!(read("audio/de.4.m4a"), self.german);
        assert_eq!(read("audio.m4a"), self.original);
        assert_eq!(read("video.mp4"), self.video);
        assert_eq!(
            self.setup.asset_ids(),
            ["audio", "audio:de:de.4", "audio:fr:fr.4", "video"]
        );
        assert_eq!(
            self.setup.library.selected_audio_track_id(ITEM).unwrap(),
            Some("fr.4".into())
        );
    }
}

pub(super) fn names(directory: &std::path::Path) -> Vec<String> {
    let mut names: Vec<_> = std::fs::read_dir(directory)
        .unwrap()
        .map(|entry| entry.unwrap().file_name().to_string_lossy().into_owned())
        .collect();
    names.sort();
    names
}

#[test]
fn a_file_restored_before_the_repair_runs_is_not_fetched_again() {
    let library = Library::with_french_lost();
    library.repair(library.setup.fresh_source());
    std::fs::write(library.french(), RESTORED).unwrap();

    let result = library.setup.run(&job("fr"), 40_000);

    assert!(result.completed, "{result:?}");
    assert_eq!(
        *library.setup.requests.lock().unwrap(),
        Vec::<String>::new()
    );
    library.assert_restored_file_kept();
}

#[test]
fn a_file_restored_while_the_repair_transfers_wins_over_the_download() {
    let library = Library::with_french_lost();
    let server = Server::http("127.0.0.1:0").unwrap();
    library.repair(FixtureSource::new(format!(
        "http://{}",
        server.server_addr()
    )));
    let french = library.french();
    // The request is the barrier: the worker is waiting for bytes while the file returns.
    let serving = thread::spawn(move || {
        let request = server.recv().unwrap();
        std::fs::write(french, RESTORED).unwrap();
        request.respond(Response::from_data(BODY.to_vec())).unwrap();
    });

    let result = library.setup.run(&job("fr"), 40_000);
    serving.join().unwrap();

    assert!(result.completed, "{result:?}");
    library.assert_restored_file_kept();
}

#[test]
fn a_file_restored_between_the_transfer_and_the_commit_wins_over_the_download() {
    let library = Library::with_french_lost();
    library.repair(library.setup.fresh_source());
    let french = library.french();
    on_next_publication(move |destination| {
        assert_eq!(destination, french);
        std::fs::write(destination, RESTORED).unwrap();
    });

    let result = library.setup.run(&job("fr"), 40_000);

    assert!(result.completed, "{result:?}");
    library.assert_restored_file_kept();
}
