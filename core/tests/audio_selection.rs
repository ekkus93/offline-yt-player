//! The audio language chosen for an item is remembered, validated and cleared (ADR 0008).

use offline_yt_core::{
    ErrorKind, FfiErrorKind, FfiLibraryPlaybackAsset, FfiLibraryPlaybackService, LibraryItem,
    LibraryStore, LocalAsset, MediaKind, SourceIdentity, delete_library_item_audio_language,
    delete_library_item_owned_assets, ffi_save_selected_audio_track,
};
use std::path::PathBuf;
use tempfile::TempDir;

const ITEM: &str = "item-1";

fn asset(id: &str, kind: MediaKind, file: &str) -> LocalAsset {
    LocalAsset {
        audio_label: None,
        asset_id: id.into(),
        kind,
        relative_path: format!("items/{ITEM}/{file}"),
        bytes: 1,
        sha256: None,
        mime_type: None,
    }
}

fn item(languages: &[&str]) -> LibraryItem {
    let mut assets = vec![
        asset("video", MediaKind::Video, "video.mp4"),
        asset("audio", MediaKind::Audio, "audio.m4a"),
    ];
    assets[1].audio_label = Some(offline_yt_core::AudioTrackLabel {
        language: "ko".into(),
        track_id: "ko.2".into(),
        display_name: "Korean".into(),
        auto_generated: false,
    });
    for language in languages {
        assets.push(asset(
            &format!("audio:{language}:{language}.4"),
            MediaKind::Audio,
            &format!("audio/{language}.4.m4a"),
        ));
    }
    LibraryItem {
        item_id: ITEM.into(),
        source: SourceIdentity::new("fixture", "source-1"),
        display_title: "Fixture".into(),
        duration_ms: Some(1_000),
        quality_label: "720p".into(),
        assets,
        created_at_epoch_ms: 1,
        playback_position_ms: 0,
        completed: true,
    }
}

struct Library {
    directory: TempDir,
    store: LibraryStore,
}

impl Library {
    fn with(languages: &[&str]) -> Self {
        let directory = tempfile::tempdir().unwrap();
        let store = LibraryStore::open(directory.path().join("library.sqlite3")).unwrap();
        let stored = item(languages);
        store.promote_completed("job-1", &stored).unwrap();
        for asset in &stored.assets {
            let path = directory.path().join(&asset.relative_path);
            std::fs::create_dir_all(path.parent().unwrap()).unwrap();
            std::fs::write(path, [0_u8]).unwrap();
        }
        Self { directory, store }
    }

    fn database(&self) -> String {
        let path: PathBuf = self.directory.path().join("library.sqlite3");
        path.to_string_lossy().into_owned()
    }

    fn playback(&self) -> FfiLibraryPlaybackAsset {
        let service = FfiLibraryPlaybackService::open(self.database()).unwrap();
        let mut result = service.library_playback_assets();
        assert_eq!(result.error_message, None);
        result.assets.remove(0)
    }

    fn choose(&self, track_id: Option<&str>) -> bool {
        let result = ffi_save_selected_audio_track(
            self.database(),
            ITEM.into(),
            track_id.map(str::to_owned),
        );
        assert_eq!(result.saved, result.error.is_none());
        result.saved
    }

    fn chosen(&self) -> Option<String> {
        self.store.selected_audio_track_id(ITEM).unwrap()
    }
}

#[test]
fn a_chosen_language_survives_reopen_and_none_returns_to_the_original() {
    let library = Library::with(&["en", "fr"]);
    assert_eq!(library.playback().selected_audio_track_id, None);

    assert!(library.choose(Some("fr.4")));
    assert_eq!(
        library.playback().selected_audio_track_id.as_deref(),
        Some("fr.4")
    );

    assert!(library.choose(None));
    assert_eq!(library.playback().selected_audio_track_id, None);
    assert!(library.choose(None));
}

#[test]
fn only_an_extra_language_of_an_existing_item_can_be_chosen() {
    let library = Library::with(&["en"]);
    assert!(library.choose(Some("en.4")));

    // The original's track id and asset id, another item's kind of id, and nonsense.
    for refused in ["ko.2", "audio", "original", "fr.4", "audio:en:en.4", ""] {
        let result =
            ffi_save_selected_audio_track(library.database(), ITEM.into(), Some(refused.into()));
        assert!(!result.saved, "{refused}");
        let error = result.error.unwrap();
        assert_eq!(error.kind, FfiErrorKind::InvalidInput, "{refused}");
        assert!(!error.retryable, "{refused}");
    }
    assert_eq!(library.chosen().as_deref(), Some("en.4"));

    for track_id in [Some("en.4".to_owned()), None] {
        let result = ffi_save_selected_audio_track(library.database(), "missing".into(), track_id);
        assert!(!result.saved);
        let error = result.error.unwrap();
        assert_eq!(error.kind, FfiErrorKind::MissingAsset);
        assert!(!error.retryable);
    }
    assert_eq!(
        library.store.selected_audio_track_id("missing").unwrap(),
        None
    );
}

#[test]
fn removing_the_chosen_language_forgets_it_even_if_it_is_added_again() {
    let library = Library::with(&["en", "fr"]);
    assert!(library.choose(Some("fr.4")));
    let remove = |track_id| {
        delete_library_item_audio_language(
            &library.store,
            library.directory.path(),
            ITEM,
            track_id,
        )
        .unwrap();
    };

    remove("en.4");
    assert_eq!(library.chosen().as_deref(), Some("fr.4"));
    remove("fr.4");
    assert_eq!(library.chosen(), None);

    library
        .store
        .promote_completed("job-2", &item(&["fr"]))
        .unwrap();
    assert_eq!(library.chosen(), None);
}

#[test]
fn a_choice_that_matches_no_stored_language_reads_as_the_original() {
    let library = Library::with(&["en"]);
    assert!(library.choose(Some("en.4")));

    library
        .store
        .promote_completed("job-2", &item(&[]))
        .unwrap();

    assert_eq!(library.chosen(), None);
    assert_eq!(library.playback().selected_audio_track_id, None);
}

#[test]
fn removing_the_item_removes_the_choice() {
    let library = Library::with(&["en"]);
    assert!(library.choose(Some("en.4")));

    delete_library_item_owned_assets(&library.store, library.directory.path(), ITEM).unwrap();
    assert_eq!(library.chosen(), None);
    library
        .store
        .promote_completed("job-2", &item(&["en"]))
        .unwrap();

    assert_eq!(library.chosen(), None);
}

#[test]
fn a_missing_item_is_reported_by_the_store_as_missing() {
    let library = Library::with(&[]);
    let error = library
        .store
        .save_selected_audio_track("missing", None)
        .unwrap_err();
    assert_eq!(error.kind, ErrorKind::MissingAsset);
}
