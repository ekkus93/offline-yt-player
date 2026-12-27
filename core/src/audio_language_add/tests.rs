//! Fixtures only: a source whose links point at a local HTTP server.

use super::add_audio_language;
use crate::{
    AudioTrackLabel, Compatibility, DownloadPlan, DownloadPlanAsset, DownloadState,
    DurableDownloadWorkItem, DurableDownloadWorkStore, ErrorKind, FfiDownloadControlService,
    FfiDownloadWorkerService, FfiLibraryPlaybackService, FfiLibraryRemoveService, LibraryStore,
    MediaInfo, MediaKind, MediaSource, QualityChoice, SourceFuture, SourceIdentity,
};
use sha2::{Digest, Sha256};
use std::path::PathBuf;
use std::sync::Arc;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::thread;
use tiny_http::{Response, Server};

const ITEM: &str = "https://fixture.invalid/watch/dubbed";
const BODY: &[u8] = b"added audio language fixture ";

mod guarded;
mod repair;
mod restored;

/// Every path the fixture server was asked for.
type Requests = Arc<std::sync::Mutex<Vec<String>>>;

/// Any path with `expired` in it answers 403, as an expired media link does.
fn serve() -> (String, Requests) {
    let server = Server::http("127.0.0.1:0").unwrap();
    let address = format!("http://{}", server.server_addr());
    let requests = Requests::default();
    let seen = Arc::clone(&requests);
    thread::spawn(move || {
        for request in server.incoming_requests() {
            seen.lock().unwrap().push(request.url().to_owned());
            let _ = if request.url().contains("expired") {
                request.respond(Response::empty(403))
            } else {
                request.respond(Response::from_data(BODY.to_vec()))
            };
        }
    });
    (address, requests)
}

/// Offers French and German, each with whatever link prefix the test set.
struct FixtureSource {
    links: String,
    resolves: AtomicUsize,
}

impl FixtureSource {
    fn new(links: String) -> Arc<Self> {
        Arc::new(Self {
            links,
            resolves: AtomicUsize::new(0),
        })
    }
}

impl MediaSource for FixtureSource {
    fn id(&self) -> &'static str {
        "fixture"
    }

    fn can_handle(&self, _url: &str) -> bool {
        true
    }

    fn resolve<'a>(&'a self, url: &'a str) -> SourceFuture<'a, MediaInfo> {
        self.resolves.fetch_add(1, Ordering::Relaxed);
        Box::pin(async move {
            Ok(MediaInfo {
                source: SourceIdentity::new("fixture", url),
                title: "Title at the source".into(),
                duration_ms: Some(60_000),
                thumbnail_url: None,
                formats: Vec::new(),
                subtitles: Vec::new(),
            })
        })
    }

    fn choices<'a>(&'a self, _media: &'a MediaInfo) -> SourceFuture<'a, Vec<QualityChoice>> {
        Box::pin(async { Ok(Vec::new()) })
    }

    fn download_plan<'a>(
        &'a self,
        _media: &'a MediaInfo,
        _choice_id: &'a str,
    ) -> SourceFuture<'a, DownloadPlan> {
        Box::pin(async { Err(crate::CoreError::new(ErrorKind::Internal, "unused", false)) })
    }

    fn plan_extra_audio_language<'a>(
        &'a self,
        _media: &'a MediaInfo,
        track_id: &'a str,
        original_container: &'a str,
    ) -> SourceFuture<'a, DownloadPlanAsset> {
        Box::pin(async move {
            let (language, name) = match track_id {
                "fr.4" => ("fr", "French"),
                "de.4" => ("de", "German"),
                _ => {
                    return Err(crate::CoreError::new(
                        ErrorKind::NoCompatibleFormat,
                        "Selected audio language is unavailable",
                        false,
                    ));
                }
            };
            Ok(DownloadPlanAsset {
                stream_identity: None,
                audio_label: Some(label(language, track_id, name)),
                asset_id: crate::extra_audio_asset_id(language, track_id),
                kind: MediaKind::Audio,
                url: format!("{}/{track_id}", self.links),
                relative_path: format!("items/media/audio/{track_id}.{original_container}"),
                expected_bytes: Some(BODY.len() as u64),
                expected_sha256: None,
                mime_type: Some("audio/mp4".into()),
            })
        })
    }
}

fn label(language: &str, track_id: &str, name: &str) -> AudioTrackLabel {
    AudioTrackLabel {
        language: language.into(),
        track_id: track_id.into(),
        display_name: name.into(),
        auto_generated: false,
    }
}

/// The directory a download of `ITEM` owns.
fn item_directory() -> String {
    format!("items/by-job-{:x}/media", Sha256::digest(ITEM.as_bytes()))
}

struct Setup {
    dir: tempfile::TempDir,
    database: PathBuf,
    library: LibraryStore,
    worker: Arc<FfiDownloadWorkerService>,
    server: String,
    requests: Requests,
}

impl Setup {
    fn add(
        &self,
        source: &Arc<FixtureSource>,
        track_id: &str,
    ) -> Result<Option<String>, crate::CoreError> {
        let source: Arc<dyn MediaSource> = source.clone();
        add_audio_language(&self.library, &self.database, ITEM, track_id, |_| {
            Ok(source)
        })
    }

    fn fresh_source(&self) -> Arc<FixtureSource> {
        FixtureSource::new(format!("{}/fresh", self.server))
    }

    fn run(&self, job_id: &str, now: u64) -> crate::FfiDownloadWorkerResult {
        self.worker.execute_job(job_id.into(), now, 1)
    }

    fn state_of(&self, job_id: &str) -> Option<DownloadState> {
        self.library
            .load_download_snapshots()
            .unwrap()
            .into_iter()
            .find(|snapshot| snapshot.job_id == job_id)
            .map(|snapshot| snapshot.state)
    }

    fn asset_ids(&self) -> Vec<String> {
        let item = self.library.get(ITEM).unwrap().unwrap();
        item.assets
            .into_iter()
            .map(|asset| asset.asset_id)
            .collect()
    }

    /// Everything a refusal must leave alone: the items, the queue, the plans and the files.
    fn everything(&self) -> String {
        let mut files = Vec::new();
        let mut directories = vec![self.dir.path().join("items")];
        while let Some(directory) = directories.pop() {
            for entry in std::fs::read_dir(directory).unwrap() {
                let path = entry.unwrap().path();
                if path.is_dir() {
                    directories.push(path);
                } else {
                    files.push((path.clone(), std::fs::read(path).unwrap()));
                }
            }
        }
        files.sort();
        let work = DurableDownloadWorkStore::open(&self.database).unwrap();
        format!(
            "{:?} {:?} {:?} {:?} {files:?}",
            self.library.get(ITEM).unwrap(),
            self.library.load_download_snapshots().unwrap(),
            work.load_all().unwrap(),
            work.load_presentations().unwrap(),
        )
    }
}

fn planned(server: &str, asset_id: &str, kind: MediaKind, file: &str) -> DownloadPlanAsset {
    DownloadPlanAsset {
        stream_identity: None,
        audio_label: (asset_id == "audio").then(|| label("ko", "ko.2", "Korean")),
        asset_id: asset_id.into(),
        kind,
        url: format!("{server}/{file}"),
        relative_path: format!("{}/{file}", item_directory()),
        expected_bytes: Some(BODY.len() as u64),
        expected_sha256: None,
        mime_type: None,
    }
}

/// An item downloaded the ordinary way: its video, and its original audio unless the
/// audio is inside the video file.
fn library_with(separate_audio: bool) -> Setup {
    let (server, requests) = serve();
    let dir = tempfile::tempdir().unwrap();
    let database = dir.path().join("library.sqlite3");
    let library = LibraryStore::open(&database).unwrap();
    let mut assets = vec![planned(&server, "video", MediaKind::Video, "video.mp4")];
    if separate_audio {
        assets.push(planned(&server, "audio", MediaKind::Audio, "audio.m4a"));
    }
    let work = DurableDownloadWorkItem {
        job_id: ITEM.into(),
        created_at_epoch_ms: 1_000,
        plan: DownloadPlan {
            source: SourceIdentity::new("fixture", "media"),
            title: "Dubbed video".into(),
            duration_ms: Some(60_000),
            quality: QualityChoice {
                choice_id: "fixture".into(),
                label: "720p".into(),
                estimated_bytes: None,
                video_height: Some(720),
                audio_only: false,
                compatibility: Compatibility::Preferred,
            },
            assets,
        },
    };
    assert!(
        DurableDownloadWorkStore::open(&database)
            .unwrap()
            .enqueue_if_absent(&work)
            .unwrap()
    );
    let worker = FfiDownloadWorkerService::open(database.to_string_lossy().into_owned()).unwrap();
    assert!(worker.execute_job(ITEM.into(), 10_000, 1).completed);
    Setup {
        dir,
        database,
        library,
        worker,
        server,
        requests,
    }
}

fn job(language: &str) -> String {
    format!("audio:{language}:{language}.4@{ITEM}")
}

#[test]
fn an_added_language_joins_the_item_and_can_be_removed_again() {
    let setup = library_with(true);
    let source = setup.fresh_source();

    assert_eq!(setup.add(&source, "fr.4").unwrap(), Some(job("fr")));
    assert_eq!(setup.state_of(&job("fr")), Some(DownloadState::Queued));
    let work = DurableDownloadWorkStore::open(&setup.database)
        .unwrap()
        .load_one(&job("fr"))
        .unwrap()
        .unwrap();
    assert_eq!(work.plan.assets.len(), 1);
    assert_eq!(
        work.plan.assets[0].relative_path,
        format!("{}/audio/fr.4.m4a", item_directory())
    );
    assert!(
        setup
            .worker
            .download_presentations()
            .items
            .iter()
            .any(|p| p.job_id == job("fr") && p.display_title == "Dubbed video")
    );

    let result = setup.run(&job("fr"), 20_000);
    assert!(result.completed && result.error.is_none(), "{result:?}");
    assert_eq!(setup.asset_ids(), ["audio", "audio:fr:fr.4", "video"]);
    let file = setup
        .dir
        .path()
        .join(item_directory())
        .join("audio/fr.4.m4a");
    assert_eq!(std::fs::read(&file).unwrap(), BODY);
    let database = setup.database.to_string_lossy().into_owned();
    let playback = FfiLibraryPlaybackService::open(database.clone())
        .unwrap()
        .library_playback_assets();
    assert_eq!(
        playback.assets[0].extra_audio_tracks[0]
            .display_name
            .as_deref(),
        Some("French")
    );

    // A second language goes beside the first.
    assert_eq!(setup.add(&source, "de.4").unwrap(), Some(job("de")));
    assert!(setup.run(&job("de"), 30_000).completed);
    assert_eq!(
        setup.asset_ids(),
        ["audio", "audio:de:de.4", "audio:fr:fr.4", "video"]
    );

    let removed = FfiLibraryRemoveService::open(database)
        .unwrap()
        .remove_audio_language(
            setup.dir.path().to_string_lossy().into_owned(),
            ITEM.into(),
            "fr.4".into(),
            true,
        );
    assert!(removed.removed, "{removed:?}");
    assert_eq!(setup.asset_ids(), ["audio", "audio:de:de.4", "video"]);
    assert!(!file.exists());
    assert_eq!(setup.state_of(&job("fr")), None);
    // And it can be added once more.
    assert_eq!(setup.add(&source, "fr.4").unwrap(), Some(job("fr")));
}

fn assert_refused(setup: &Setup, item_id: &str, track_id: &str, kind: ErrorKind, message: &str) {
    let before = setup.everything();
    let source: Arc<dyn MediaSource> = setup.fresh_source();
    let error = add_audio_language(&setup.library, &setup.database, item_id, track_id, |_| {
        Ok(source)
    })
    .unwrap_err();
    assert_eq!((error.kind, error.message.as_str()), (kind, message));
    assert!(!error.retryable);
    assert_eq!(setup.everything(), before);
}

#[test]
fn refusals_change_nothing() {
    let setup = library_with(true);
    assert_refused(
        &setup,
        ITEM,
        "xx.4",
        ErrorKind::NoCompatibleFormat,
        "Selected audio language is unavailable",
    );
    for original in ["audio", "ko.2"] {
        assert_refused(
            &setup,
            ITEM,
            original,
            ErrorKind::InvalidInput,
            "The original audio is already part of this video",
        );
    }
    assert_refused(
        &setup,
        "https://fixture.invalid/watch/absent",
        "fr.4",
        ErrorKind::MissingAsset,
        "Library item was not found",
    );
    assert!(setup.add(&setup.fresh_source(), "fr.4").unwrap().is_some());
    assert!(setup.run(&job("fr"), 20_000).completed);
    assert_refused(
        &setup,
        ITEM,
        "fr.4",
        ErrorKind::InvalidInput,
        "this video already has that audio language",
    );

    rusqlite::Connection::open(&setup.database)
        .unwrap()
        .execute("UPDATE library_items SET completed=0", [])
        .unwrap();
    assert_refused(
        &setup,
        ITEM,
        "de.4",
        ErrorKind::InvalidInput,
        "audio languages can only be added to a completed item",
    );
}

#[test]
fn a_video_that_carries_its_own_audio_takes_no_language() {
    let setup = library_with(false);
    assert_refused(
        &setup,
        ITEM,
        "fr.4",
        ErrorKind::NoCompatibleFormat,
        "this video's audio is inside its video file, so no language can be added",
    );
}

#[test]
fn a_failed_language_is_replaced_with_fresh_links() {
    let setup = library_with(true);
    let expired = FixtureSource::new(format!("{}/expired", setup.server));
    assert!(setup.add(&expired, "fr.4").unwrap().is_some());
    assert!(setup.run(&job("fr"), 20_000).failed);
    assert_eq!(setup.state_of(&job("fr")), Some(DownloadState::Failed));
    // An unproven partial must not end up inside the new file.
    let audio = setup.dir.path().join(item_directory()).join("audio");
    std::fs::create_dir_all(&audio).unwrap();
    std::fs::write(audio.join(".fr.4.m4a.partial"), b"old bytes").unwrap();

    let fresh = setup.fresh_source();
    assert_eq!(setup.add(&fresh, "fr.4").unwrap(), Some(job("fr")));
    assert_eq!(fresh.resolves.load(Ordering::Relaxed), 1);
    let snapshot = setup.library.load_download_snapshots().unwrap();
    let french = snapshot.iter().find(|s| s.job_id == job("fr")).unwrap();
    assert_eq!(
        (french.state, french.attempt, french.last_error.is_none()),
        (DownloadState::Queued, 0, true)
    );

    let result = setup.run(&job("fr"), 30_000);
    assert!(result.completed, "{result:?}");
    assert_eq!(std::fs::read(audio.join("fr.4.m4a")).unwrap(), BODY);
    assert_eq!(setup.asset_ids(), ["audio", "audio:fr:fr.4", "video"]);
}

#[test]
fn canceled_and_stale_completed_records_are_replaced_and_active_ones_refused() {
    let setup = library_with(true);
    let source = setup.fresh_source();
    assert!(setup.add(&source, "fr.4").unwrap().is_some());
    let resolved = source.resolves.load(Ordering::Relaxed);
    let mut snapshot = setup
        .library
        .load_download_snapshots()
        .unwrap()
        .into_iter()
        .find(|s| s.job_id == job("fr"))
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
        assert_refused(
            &setup,
            ITEM,
            "fr.4",
            ErrorKind::InvalidInput,
            "this audio language is already in Downloads",
        );
    }
    assert_eq!(source.resolves.load(Ordering::Relaxed), resolved);

    for state in [DownloadState::Canceled, DownloadState::Completed] {
        snapshot.state = state;
        setup.library.save_download_snapshot(&snapshot).unwrap();
        assert_eq!(setup.add(&source, "fr.4").unwrap(), Some(job("fr")));
        assert_eq!(setup.state_of(&job("fr")), Some(DownloadState::Queued));
    }
}

#[test]
fn a_source_without_languages_refuses_and_keeps_the_failed_record() {
    let setup = library_with(true);
    let expired = FixtureSource::new(format!("{}/expired", setup.server));
    assert!(setup.add(&expired, "fr.4").unwrap().is_some());
    assert!(setup.run(&job("fr"), 20_000).failed);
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
    let error = add_audio_language(&setup.library, &setup.database, ITEM, "fr.4", |_| {
        Ok(source)
    })
    .unwrap_err();
    assert_eq!(error.message, "This source offers no extra audio languages");
    assert_eq!(setup.everything(), before);
}

#[test]
fn the_exported_call_reports_refusals() {
    let setup = library_with(true);
    let service =
        FfiDownloadControlService::open(setup.database.to_string_lossy().into_owned()).unwrap();
    let result = service.add_audio_language(ITEM.into(), "ko.2".into());
    assert!(!result.updated && result.job_id.is_none(), "{result:?}");
    assert!(!result.error.unwrap().retryable);
}
