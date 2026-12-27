//! A language that others replace is removed only while every replacement is playable
//! (ADR 0008). A rejection deletes nothing.

use offline_yt_core::{
    AudioTrackLabel, DownloadState, DurableDownloadSnapshot, FfiLibraryRemoveService,
    FfiReplacedAudioRemoveResult, LibraryItem, LibraryStore, LocalAsset, MediaKind, SourceIdentity,
};
use std::path::PathBuf;

const ITEM: &str = "replaced";
const GERMAN: &str = "de.1";
const FRENCH: &str = "fr.1";
const SPANISH: &str = "es.1";

fn asset(item: &str, asset_id: &str, kind: MediaKind, file: &str) -> LocalAsset {
    LocalAsset {
        audio_label: asset_id.rsplit_once(':').map(|(_, track)| AudioTrackLabel {
            language: track.split('.').next().unwrap().into(),
            track_id: track.into(),
            display_name: track.into(),
            auto_generated: false,
        }),
        asset_id: asset_id.into(),
        kind,
        relative_path: format!("items/{item}/{file}"),
        bytes: file.len() as u64,
        sha256: None,
        mime_type: None,
    }
}

struct Setup {
    directory: tempfile::TempDir,
    database: String,
    library: LibraryStore,
}

impl Setup {
    /// A video storing German, French and Spanish, with German remembered as the choice.
    fn new() -> Self {
        let directory = tempfile::tempdir().unwrap();
        let path = directory.path().join("library.sqlite3");
        let setup = Self {
            database: path.to_string_lossy().into_owned(),
            library: LibraryStore::open(&path).unwrap(),
            directory,
        };
        setup.store(ITEM, &[GERMAN, FRENCH, SPANISH]);
        setup
            .library
            .save_selected_audio_track(ITEM, Some(GERMAN))
            .unwrap();
        setup
    }

    fn store(&self, item: &str, languages: &[&str]) {
        let mut assets = vec![
            asset(item, "video", MediaKind::Video, "video.mp4"),
            asset(item, "audio", MediaKind::Audio, "audio.m4a"),
        ];
        for track in languages {
            let language = track.split('.').next().unwrap();
            assets.push(asset(
                item,
                &format!("audio:{language}:{track}"),
                MediaKind::Audio,
                &format!("audio/{track}.m4a"),
            ));
        }
        for stored in &assets {
            let file = self.directory.path().join(&stored.relative_path);
            std::fs::create_dir_all(file.parent().unwrap()).unwrap();
            std::fs::write(file, vec![0_u8; stored.bytes as usize]).unwrap();
        }
        let item = LibraryItem {
            item_id: item.into(),
            source: SourceIdentity::new("fixture", item),
            display_title: item.into(),
            duration_ms: None,
            quality_label: "720p".into(),
            assets,
            created_at_epoch_ms: 1,
            playback_position_ms: 0,
            completed: true,
        };
        self.library
            .promote_completed(&item.item_id, &item)
            .unwrap();
    }

    fn file(&self, track: &str) -> PathBuf {
        self.directory
            .path()
            .join(format!("items/{ITEM}/audio/{track}.m4a"))
    }

    fn queue(&self, job_id: &str, state: DownloadState) {
        self.library
            .save_download_snapshot(&DurableDownloadSnapshot {
                job_id: job_id.into(),
                state,
                bytes_downloaded: 0,
                total_bytes: None,
                attempt: 0,
                retry_at_epoch_ms: None,
                last_error: None,
            })
            .unwrap();
    }

    fn jobs(&self) -> Vec<String> {
        self.library
            .load_download_snapshots()
            .unwrap()
            .into_iter()
            .map(|snapshot| snapshot.job_id)
            .collect()
    }

    fn assets(&self) -> Vec<String> {
        let mut ids: Vec<_> = self
            .library
            .get(ITEM)
            .unwrap()
            .unwrap()
            .assets
            .into_iter()
            .map(|asset| asset.asset_id)
            .collect();
        ids.sort();
        ids
    }

    fn remove_german(&self, replacements: &[&str]) -> FfiReplacedAudioRemoveResult {
        self.remove_german_confirmed(replacements, true)
    }

    fn remove_german_confirmed(
        &self,
        replacements: &[&str],
        confirmed: bool,
    ) -> FfiReplacedAudioRemoveResult {
        FfiLibraryRemoveService::open(self.database.clone())
            .unwrap()
            .remove_replaced_audio_language(
                self.directory.path().to_string_lossy().into_owned(),
                ITEM.into(),
                GERMAN.into(),
                replacements.iter().map(|id| (*id).into()).collect(),
                confirmed,
            )
    }

    /// The old file, its record, the manifest and the remembered choice are as they were.
    fn assert_german_untouched(&self, assets: &[String]) {
        assert!(self.file(GERMAN).is_file());
        assert_eq!(self.assets(), assets);
        assert_eq!(
            self.library.selected_audio_track_id(ITEM).unwrap(),
            Some(GERMAN.into())
        );
    }
}

fn job(track: &str) -> String {
    let language = track.split('.').next().unwrap();
    format!("audio:{language}:{track}@{ITEM}")
}

/// Breaks Spanish in one way and expects a rejection that names only Spanish.
fn assert_blocked(break_spanish: impl FnOnce(&Setup)) {
    let setup = Setup::new();
    setup.queue(&job(GERMAN), DownloadState::Failed);
    break_spanish(&setup);
    let assets = setup.assets();
    let jobs = setup.jobs();

    let result = setup.remove_german(&[FRENCH, SPANISH]);

    assert!(!result.removed, "{result:?}");
    assert_eq!(result.unready_track_ids, [SPANISH], "{result:?}");
    assert_eq!(result.error_message, None);
    setup.assert_german_untouched(&assets);
    assert_eq!(setup.jobs(), jobs);
    assert!(setup.file(FRENCH).is_file());
}

#[test]
fn every_replacement_playable_removes_exactly_the_old_language() {
    let setup = Setup::new();
    setup.queue(&job(GERMAN), DownloadState::Failed);
    // A finished or stopped download beside a sound file does not make it unplayable.
    setup.queue(&job(FRENCH), DownloadState::Failed);

    let result = setup.remove_german(&[FRENCH, SPANISH]);

    assert!(result.removed, "{result:?}");
    assert!(result.unready_track_ids.is_empty());
    assert!(!setup.file(GERMAN).exists());
    assert!(setup.file(FRENCH).is_file() && setup.file(SPANISH).is_file());
    assert_eq!(
        setup.assets(),
        ["audio", "audio:es:es.1", "audio:fr:fr.1", "video"]
    );
    assert_eq!(setup.jobs(), [job(FRENCH)]);
    assert_eq!(setup.library.selected_audio_track_id(ITEM).unwrap(), None);
}

#[test]
fn a_missing_replacement_blocks_the_removal() {
    assert_blocked(|setup| std::fs::remove_file(setup.file(SPANISH)).unwrap());
}

#[test]
fn a_damaged_replacement_blocks_the_removal() {
    assert_blocked(|setup| std::fs::write(setup.file(SPANISH), b"x").unwrap());
}

#[cfg(unix)]
#[test]
fn an_unsafe_replacement_blocks_the_removal() {
    assert_blocked(|setup| {
        std::fs::remove_file(setup.file(SPANISH)).unwrap();
        std::os::unix::fs::symlink(setup.file(FRENCH), setup.file(SPANISH)).unwrap();
    });
}

#[cfg(unix)]
#[test]
fn an_unreadable_replacement_blocks_the_removal() {
    use std::os::unix::fs::PermissionsExt;
    assert_blocked(|setup| {
        let file = setup.file(SPANISH);
        std::fs::set_permissions(&file, std::fs::Permissions::from_mode(0o0)).unwrap();
        assert!(
            std::fs::File::open(&file).is_err(),
            "this test needs a user who cannot open a mode 000 file"
        );
    });
}

#[test]
fn a_replacement_that_was_never_saved_blocks_the_removal() {
    for state in [
        None,
        Some(DownloadState::Failed),
        Some(DownloadState::Canceled),
        Some(DownloadState::Queued),
        // A finished download alone proves nothing.
        Some(DownloadState::Completed),
    ] {
        assert_blocked(|setup| {
            let removed = FfiLibraryRemoveService::open(setup.database.clone())
                .unwrap()
                .remove_audio_language(
                    setup.directory.path().to_string_lossy().into_owned(),
                    ITEM.into(),
                    SPANISH.into(),
                    true,
                );
            assert!(removed.removed, "{removed:?}");
            if let Some(state) = state {
                setup.queue(&job(SPANISH), state);
            }
        });
    }
}

#[test]
fn a_replacement_with_an_unfinished_download_blocks_the_removal() {
    for state in [
        DownloadState::Queued,
        DownloadState::Downloading,
        DownloadState::Paused,
        DownloadState::RetryWait,
    ] {
        assert_blocked(|setup| setup.queue(&job(SPANISH), state));
    }
}

#[test]
fn another_videos_language_is_no_replacement() {
    let setup = Setup::new();
    setup.store("other", &["it.1"]);
    let assets = setup.assets();

    let result = setup.remove_german(&["it.1"]);

    assert_eq!(result.unready_track_ids, ["it.1"], "{result:?}");
    setup.assert_german_untouched(&assets);
}

#[test]
fn a_rejection_can_be_retried_once_the_replacement_is_back() {
    let setup = Setup::new();
    std::fs::remove_file(setup.file(SPANISH)).unwrap();
    assert!(!setup.remove_german(&[FRENCH, SPANISH]).removed);
    std::fs::write(setup.file(SPANISH), vec![0_u8; "audio/es.1.m4a".len()]).unwrap();

    assert!(setup.remove_german(&[FRENCH, SPANISH]).removed);
    assert!(!setup.file(GERMAN).exists());
}

#[test]
fn an_incomplete_or_unconfirmed_request_deletes_nothing() {
    let setup = Setup::new();
    let assets = setup.assets();
    for replacements in [&[][..], &[GERMAN][..], &[FRENCH, GERMAN][..]] {
        let result = setup.remove_german(replacements);
        assert!(
            !result.removed && result.error_message.is_some(),
            "{result:?}"
        );
    }
    let unconfirmed = setup.remove_german_confirmed(&[FRENCH], false);
    assert!(!unconfirmed.removed);
    assert!(unconfirmed.error_message.unwrap().contains("confirmation"));
    setup.assert_german_untouched(&assets);
}
