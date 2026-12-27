//! Fixtures only: a source whose links point at a local HTTP server.

use super::{add_subtitle, repair_subtitle};
use crate::{
    Compatibility, CoreError, DownloadPlan, DownloadPlanAsset, DownloadState,
    DurableDownloadWorkItem, DurableDownloadWorkStore, ErrorKind, FfiAudioFileState,
    FfiDownloadControlService, FfiDownloadWorkerService, FfiLibraryPlaybackService,
    FfiLibraryRemoveResult, FfiLibraryRemoveService, FfiSubtitleInventoryTrack, LibraryStore,
    MediaInfo, MediaKind, MediaSource, QualityChoice, SourceFuture, SourceIdentity, SubtitleFormat,
    SubtitleTrack,
};
use sha2::{Digest, Sha256};
use std::path::{Path, PathBuf};
use std::sync::Arc;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::thread;
use tiny_http::{Response, Server};

const ITEM: &str = "https://fixture.invalid/watch/subtitled";
const MEDIA: &[u8] = b"media fixture";
const VTT: &[u8] = b"WEBVTT\n\n00:00.000 --> 00:02.000\nHello\n";

type Requests = Arc<std::sync::Mutex<Vec<String>>>;

/// `expired` answers 403, `page` answers with a web page, `.vtt` with subtitles.
fn serve() -> (String, Requests) {
    let server = Server::http("127.0.0.1:0").unwrap();
    let address = format!("http://{}", server.server_addr());
    let requests = Requests::default();
    let seen = Arc::clone(&requests);
    thread::spawn(move || {
        for request in server.incoming_requests() {
            seen.lock().unwrap().push(request.url().to_owned());
            let url = request.url().to_owned();
            let _ = if url.contains("expired") {
                request.respond(Response::empty(403))
            } else if url.contains("page") {
                // The size the source stated, so only the content gives it away.
                let mut page = b"<html>".to_vec();
                page.resize(VTT.len(), b' ');
                request.respond(Response::from_data(page))
            } else if url.ends_with(".vtt") {
                request.respond(Response::from_data(VTT.to_vec()))
            } else {
                request.respond(Response::from_data(MEDIA.to_vec()))
            };
        }
    });
    (address, requests)
}

/// Offers written and generated English, and French, under whatever link prefix a test sets.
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

fn offered() -> Vec<SubtitleTrack> {
    [
        (".en", "en", "English", false),
        ("a.en", "en", "English (auto-generated)", true),
        (".fr", "fr", "French", false),
    ]
    .map(
        |(track_id, language, label, auto_generated)| SubtitleTrack {
            track_id: track_id.into(),
            format: SubtitleFormat {
                language: language.into(),
                label: Some(label.into()),
                format: "vtt".into(),
                auto_generated,
            },
            estimated_bytes: Some(VTT.len() as u64),
        },
    )
    .into()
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
                subtitles: offered(),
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
        Box::pin(async { Err(CoreError::new(ErrorKind::Internal, "unused", false)) })
    }

    fn plan_subtitle<'a>(
        &'a self,
        media: &'a MediaInfo,
        track_id: &'a str,
    ) -> SourceFuture<'a, DownloadPlanAsset> {
        Box::pin(async move {
            let track = media
                .subtitles
                .iter()
                .find(|track| track.track_id == track_id)
                .ok_or_else(|| {
                    CoreError::new(
                        ErrorKind::NoCompatibleFormat,
                        "The source no longer offers these subtitles",
                        false,
                    )
                })?;
            crate::subtitle_download_asset(
                "media",
                track,
                &format!("{}/{track_id}.vtt", self.links),
            )
        })
    }
}

fn directory() -> String {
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

fn planned(server: &str, asset_id: &str, kind: MediaKind, file: &str) -> DownloadPlanAsset {
    DownloadPlanAsset {
        stream_identity: None,
        audio_label: None,
        asset_id: asset_id.into(),
        kind,
        url: format!("{server}/{file}"),
        relative_path: format!("{}/{file}", directory()),
        expected_bytes: Some(MEDIA.len() as u64),
        expected_sha256: None,
        mime_type: None,
    }
}

/// A saved video with its own audio file, or with the audio inside the video.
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
            title: "Subtitled video".into(),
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
    let queue = DurableDownloadWorkStore::open(&database).unwrap();
    assert!(queue.enqueue_if_absent(&work).unwrap());
    let worker = FfiDownloadWorkerService::open(database.to_string_lossy().into_owned()).unwrap();
    assert!(worker.execute_job(ITEM.into(), 10_000, 1).completed);
    requests.lock().unwrap().clear();
    Setup {
        dir,
        database,
        library,
        worker,
        server,
        requests,
    }
}

fn job(track_id: &str) -> String {
    let language = if track_id.ends_with("fr") { "fr" } else { "en" };
    format!("subtitle:{language}:{track_id}@{ITEM}")
}

impl Setup {
    fn source(&self) -> Arc<FixtureSource> {
        FixtureSource::new(format!("{}/fresh", self.server))
    }

    fn add_from(&self, links: &str, track_id: &str) -> Result<Option<String>, CoreError> {
        let source: Arc<dyn MediaSource> = FixtureSource::new(format!("{}/{links}", self.server));
        add_subtitle(&self.library, &self.database, ITEM, track_id, |_| {
            Ok(source)
        })
    }

    fn add(&self, track_id: &str) -> Result<Option<String>, CoreError> {
        self.add_from("fresh", track_id)
    }

    fn repair(&self, track_id: &str) -> Result<Option<String>, CoreError> {
        let source: Arc<dyn MediaSource> = self.source();
        repair_subtitle(
            &self.library,
            &self.database,
            self.dir.path(),
            ITEM,
            track_id,
            |_| Ok(source),
        )
    }

    fn run(&self, job_id: &str, now: u64) -> crate::FfiDownloadWorkerResult {
        self.worker.execute_job(job_id.into(), now, 1)
    }

    fn save(&self, track_id: &str) {
        assert_eq!(self.add(track_id).unwrap(), Some(job(track_id)));
        let result = self.run(&job(track_id), 20_000);
        assert!(result.completed && result.error.is_none(), "{result:?}");
    }

    fn state_of(&self, job_id: &str) -> Option<DownloadState> {
        self.library
            .load_download_snapshots()
            .unwrap()
            .into_iter()
            .find(|snapshot| snapshot.job_id == job_id)
            .map(|snapshot| snapshot.state)
    }

    fn rows_for(&self, job_id: &str) -> usize {
        self.library
            .load_download_snapshots()
            .unwrap()
            .iter()
            .filter(|snapshot| snapshot.job_id == job_id)
            .count()
    }

    fn asset_ids(&self) -> Vec<String> {
        let item = self.library.get(ITEM).unwrap().unwrap();
        item.assets
            .into_iter()
            .map(|asset| asset.asset_id)
            .collect()
    }

    fn file_of(&self, track_id: &str) -> PathBuf {
        let item = self.library.get(ITEM).unwrap().unwrap();
        let asset = item
            .assets
            .iter()
            .find(|asset| asset.asset_id.ends_with(&format!(":{track_id}")))
            .unwrap();
        self.dir.path().join(&asset.relative_path)
    }

    fn media(&self) -> Vec<Vec<u8>> {
        ["video.mp4", "audio.m4a"]
            .map(|name| std::fs::read(self.dir.path().join(directory()).join(name)).unwrap())
            .into()
    }

    fn root(&self) -> String {
        self.dir.path().to_string_lossy().into_owned()
    }

    fn database_string(&self) -> String {
        self.database.to_string_lossy().into_owned()
    }

    fn inventory(&self) -> Vec<FfiSubtitleInventoryTrack> {
        let result = FfiLibraryPlaybackService::open(self.database_string())
            .unwrap()
            .library_subtitle_inventory(self.root());
        assert_eq!(result.error_message, None);
        result
            .items
            .into_iter()
            .flat_map(|item| item.tracks)
            .collect()
    }

    fn track(&self, track_id: &str) -> FfiSubtitleInventoryTrack {
        self.inventory()
            .into_iter()
            .find(|track| track.track_id == track_id)
            .unwrap()
    }

    fn remove(&self, track_id: &str) -> FfiLibraryRemoveResult {
        FfiLibraryRemoveService::open(self.database_string())
            .unwrap()
            .remove_subtitle(self.root(), ITEM.into(), track_id.into(), true)
    }

    fn control(&self) -> Arc<FfiDownloadControlService> {
        FfiDownloadControlService::open(self.database_string()).unwrap()
    }
}

#[test]
fn several_subtitles_join_the_video_and_keep_their_names() {
    let setup = library_with(true);
    let media = setup.media();
    for track in [".en", "a.en", ".fr"] {
        setup.save(track);
    }

    assert_eq!(
        setup.asset_ids(),
        [
            "audio",
            "subtitle:en:.en",
            "subtitle:en:a.en",
            "subtitle:fr:.fr",
            "video"
        ]
    );
    // Two tracks of one language keep a file each.
    assert_ne!(setup.file_of(".en"), setup.file_of("a.en"));
    assert_eq!(std::fs::read(setup.file_of("a.en")).unwrap(), VTT);
    assert!(
        setup
            .file_of(".en")
            .starts_with(setup.dir.path().join(directory()).join("subtitles"))
    );

    let playback = FfiLibraryPlaybackService::open(setup.database_string())
        .unwrap()
        .library_playback_assets();
    let tracks: Vec<_> = playback.assets[0]
        .subtitle_tracks
        .iter()
        .map(|track| {
            (
                track.track_id.as_str(),
                track.display_name.as_deref(),
                track.auto_generated,
            )
        })
        .collect();
    assert_eq!(
        tracks,
        [
            (".en", Some("English"), false),
            ("a.en", Some("English (auto-generated)"), true),
            (".fr", Some("French"), false),
        ]
    );
    let generated = setup.track("a.en");
    assert_eq!(
        (generated.file_state, generated.auto_generated),
        (FfiAudioFileState::Present, true)
    );
    assert_eq!(generated.size_bytes, Some(VTT.len() as u64));
    assert_eq!(generated.download_job_id, None);
    assert_eq!(setup.media(), media);
}

#[test]
fn a_video_that_carries_its_own_audio_takes_subtitles() {
    let setup = library_with(false);
    setup.save(".fr");
    assert_eq!(setup.asset_ids(), ["subtitle:fr:.fr", "video"]);
}

#[test]
fn asking_twice_keeps_one_download_and_resolves_once() {
    let setup = library_with(true);
    let source = setup.source();
    let add = || {
        let source: Arc<dyn MediaSource> = source.clone();
        add_subtitle(&setup.library, &setup.database, ITEM, ".fr", |_| Ok(source))
    };
    assert_eq!(add().unwrap(), Some(job(".fr")));
    assert_eq!(add().unwrap(), Some(job(".fr")));
    assert_eq!(setup.rows_for(&job(".fr")), 1);
    assert_eq!(source.resolves.load(Ordering::Relaxed), 1);
    assert!(setup.run(&job(".fr"), 20_000).completed);

    let error = add().unwrap_err();
    assert_eq!(error.message, "this video already has these subtitles");
}

#[test]
fn refusals_queue_nothing() {
    let setup = library_with(true);
    let before = setup.library.load_download_snapshots().unwrap();
    let error = setup.add(".de").unwrap_err();
    assert_eq!(
        (error.kind, error.message.as_str(), error.retryable),
        (
            ErrorKind::NoCompatibleFormat,
            "The source no longer offers these subtitles",
            false
        )
    );
    let source: Arc<dyn MediaSource> = setup.source();
    let error = add_subtitle(
        &setup.library,
        &setup.database,
        "https://fixture.invalid/watch/absent",
        ".fr",
        |_| Ok(source),
    )
    .unwrap_err();
    assert_eq!(error.kind, ErrorKind::MissingAsset);
    // An adapter without subtitles says so.
    let silent: Arc<dyn MediaSource> = Arc::new(crate::DirectFixtureSource::with_entries([(
        ITEM.to_owned(),
        crate::FixtureMedia {
            media_id: "media".into(),
            title: "Plain".into(),
            duration_ms: 1,
            media_url: ITEM.into(),
            thumbnail_url: None,
            bytes: None,
        },
    )]));
    assert!(add_subtitle(&setup.library, &setup.database, ITEM, ".fr", |_| Ok(silent)).is_err());
    assert_eq!(setup.library.load_download_snapshots().unwrap(), before);

    let unconfirmed = FfiLibraryRemoveService::open(setup.database_string())
        .unwrap()
        .remove_subtitle(setup.root(), ITEM.into(), ".fr".into(), false);
    assert!(!unconfirmed.removed);
}

#[test]
fn removal_needs_no_network_and_touches_only_that_file() {
    let setup = library_with(true);
    setup.save(".en");
    setup.save(".fr");
    let media = setup.media();
    let french = setup.file_of(".fr");
    let english = setup.file_of(".en");
    setup.requests.lock().unwrap().clear();

    let removed = setup.remove(".fr");

    assert!(removed.removed, "{removed:?}");
    assert!(!french.exists() && english.exists());
    assert_eq!(setup.asset_ids(), ["audio", "subtitle:en:.en", "video"]);
    assert_eq!(setup.media(), media);
    assert_eq!(setup.state_of(&job(".fr")), None);
    assert!(setup.requests.lock().unwrap().is_empty());
    assert_eq!(
        setup.remove(".fr").error_message.as_deref(),
        Some("These subtitles were not found")
    );
    // And it can be added once more.
    setup.save(".fr");
}

#[test]
fn a_missing_or_damaged_file_is_listed_and_repaired_into_the_same_record() {
    let setup = library_with(true);
    setup.save(".fr");
    assert_eq!(
        setup.repair(".fr").unwrap_err().message,
        "these subtitles are already saved"
    );
    let file = setup.file_of(".fr");
    let mut not_vtt = VTT.to_vec();
    not_vtt[..6].copy_from_slice(b"<html>");
    for (broken, state) in [
        (None, FfiAudioFileState::Missing),
        (Some(&b"short"[..]), FfiAudioFileState::Damaged),
        // The recorded size, and not a subtitle file.
        (Some(&not_vtt[..]), FfiAudioFileState::Damaged),
    ] {
        match broken {
            None => std::fs::remove_file(&file).unwrap(),
            Some(bytes) => std::fs::write(&file, bytes).unwrap(),
        }
        assert_eq!(setup.track(".fr").file_state, state);

        assert_eq!(setup.repair(".fr").unwrap(), Some(job(".fr")));
        assert!(setup.run(&job(".fr"), 30_000).completed);

        assert_eq!(setup.file_of(".fr"), file);
        assert_eq!(std::fs::read(&file).unwrap(), VTT);
        assert_eq!(setup.track(".fr").file_state, FfiAudioFileState::Present);
    }
    assert_eq!(
        setup.repair("a.en").unwrap_err().message,
        "These subtitles were not found"
    );
}

#[test]
fn a_missing_file_can_be_removed() {
    let setup = library_with(true);
    setup.save(".fr");
    std::fs::remove_file(setup.file_of(".fr")).unwrap();
    assert!(setup.remove(".fr").removed);
    assert!(setup.inventory().is_empty());
}

#[cfg(unix)]
#[test]
fn an_unsafe_path_is_never_followed_repaired_or_removed() {
    let setup = library_with(true);
    setup.save(".fr");
    let file = setup.file_of(".fr");
    let outside = setup.dir.path().join("outside.vtt");
    std::fs::write(&outside, VTT).unwrap();
    std::fs::remove_file(&file).unwrap();
    std::os::unix::fs::symlink(&outside, &file).unwrap();

    assert_eq!(setup.track(".fr").file_state, FfiAudioFileState::UnsafePath);
    assert!(setup.repair(".fr").is_err());
    // As for audio: removing a linked file takes the link away, never what it points to.
    assert!(setup.remove(".fr").removed);
    assert!(!file.exists());
    assert_eq!(std::fs::read(&outside).unwrap(), VTT);
    setup.save(".fr");

    // A linked directory is not followed at all.
    let subtitles = file.parent().unwrap();
    let elsewhere = setup.dir.path().join("elsewhere");
    std::fs::rename(subtitles, &elsewhere).unwrap();
    std::os::unix::fs::symlink(&elsewhere, subtitles).unwrap();
    assert_eq!(setup.track(".fr").file_state, FfiAudioFileState::UnsafePath);
    assert!(setup.repair(".fr").is_err());
    assert!(!setup.remove(".fr").removed);
    assert!(elsewhere.join(file.file_name().unwrap()).exists());

    // A record that points outside the item's directory, or at the video.
    for path in [
        "outside.vtt".to_owned(),
        format!("{}/video.mp4", directory()),
    ] {
        rusqlite::Connection::open(&setup.database)
            .unwrap()
            .execute(
                "UPDATE assets SET relative_path=?1 WHERE asset_id='subtitle:fr:.fr'",
                [&path],
            )
            .unwrap();
        assert_eq!(setup.track(".fr").file_state, FfiAudioFileState::UnsafePath);
        assert!(!setup.remove(".fr").removed, "{path}");
        assert!(setup.dir.path().join(&path).exists(), "{path}");
    }
}

#[test]
fn a_removed_video_is_not_brought_back() {
    let setup = library_with(true);
    assert_eq!(setup.add(".fr").unwrap(), Some(job(".fr")));
    let remove_video = |root: &Path| {
        let removed = FfiLibraryRemoveService::open(setup.database_string())
            .unwrap()
            .remove_library_item(root.to_string_lossy().into_owned(), ITEM.into(), true);
        assert!(removed.removed, "{removed:?}");
    };
    remove_video(setup.dir.path());
    // Its queued download went with it.
    assert_eq!(setup.state_of(&job(".fr")), None);
    assert!(!setup.run(&job(".fr"), 20_000).completed);
    assert!(setup.library.get(ITEM).unwrap().is_none());
    assert_eq!(setup.add(".fr").unwrap_err().kind, ErrorKind::MissingAsset);
}

#[test]
fn a_video_removed_while_the_source_is_resolved_gets_no_download() {
    let setup = library_with(true);
    let source: Arc<dyn MediaSource> = setup.source();

    let queued = add_subtitle(&setup.library, &setup.database, ITEM, ".fr", |_| {
        let removed = FfiLibraryRemoveService::open(setup.database_string())
            .unwrap()
            .remove_library_item(setup.root(), ITEM.into(), true);
        assert!(removed.removed, "{removed:?}");
        Ok(source)
    })
    .unwrap();

    assert_eq!(queued, None);
    assert_eq!(setup.state_of(&job(".fr")), None);
}

#[test]
fn removing_drops_a_queued_repair_so_the_file_does_not_return() {
    let setup = library_with(true);
    setup.save(".fr");
    std::fs::remove_file(setup.file_of(".fr")).unwrap();
    assert_eq!(setup.repair(".fr").unwrap(), Some(job(".fr")));

    assert!(setup.remove(".fr").removed);

    assert_eq!(setup.state_of(&job(".fr")), None);
    assert!(!setup.run(&job(".fr"), 30_000).completed);
    assert_eq!(setup.asset_ids(), ["audio", "video"]);
}

#[test]
fn a_download_under_way_is_listed_and_cannot_be_removed_until_it_is_canceled() {
    let setup = library_with(true);
    assert_eq!(setup.add(".fr").unwrap(), Some(job(".fr")));
    let listed = setup.track(".fr");
    assert_eq!(listed.file_state, FfiAudioFileState::NotSaved);
    assert_eq!(listed.display_name.as_deref(), Some("French"));
    assert_eq!(listed.download_job_id, Some(job(".fr")));

    let mut row = setup
        .library
        .load_download_snapshots()
        .unwrap()
        .into_iter()
        .find(|row| row.job_id == job(".fr"))
        .unwrap();
    row.state = DownloadState::Downloading;
    setup.library.save_download_snapshot(&row).unwrap();
    assert_eq!(
        setup.remove(".fr").error_message.as_deref(),
        Some("these subtitles are downloading; cancel the download first")
    );
    assert!(setup.control().cancel(job(".fr")).updated);
    assert_eq!(
        setup.track(".fr").download_state,
        Some(crate::ffi::FfiDownloadState::Canceled)
    );
    // Adding again replaces the canceled record.
    assert_eq!(setup.add(".fr").unwrap(), Some(job(".fr")));
    assert_eq!(setup.state_of(&job(".fr")), Some(DownloadState::Queued));
    assert_eq!(setup.rows_for(&job(".fr")), 1);
}

#[test]
fn a_download_interrupted_by_a_restart_finishes_afterwards() {
    let setup = library_with(true);
    assert_eq!(setup.add(".fr").unwrap(), Some(job(".fr")));
    let mut row = setup
        .library
        .load_download_snapshots()
        .unwrap()
        .into_iter()
        .find(|row| row.job_id == job(".fr"))
        .unwrap();
    row.state = DownloadState::Downloading;
    setup.library.save_download_snapshot(&row).unwrap();

    // A new process: the database is opened again and the claim is repaired.
    let library = LibraryStore::open(&setup.database).unwrap();
    crate::reconcile_startup_with_library_root(&library, setup.dir.path()).unwrap();
    let worker = FfiDownloadWorkerService::open(setup.database_string()).unwrap();
    let result = worker.execute_job(job(".fr"), 90_000_000, 1);

    assert!(result.completed, "{result:?}");
    assert_eq!(setup.track(".fr").file_state, FfiAudioFileState::Present);
}

#[test]
fn a_failed_download_leaves_the_video_alone_and_can_be_retried_or_removed() {
    let setup = library_with(true);
    let media = setup.media();
    for links in ["expired", "page"] {
        assert_eq!(setup.add_from(links, ".fr").unwrap(), Some(job(".fr")));
        assert!(setup.run(&job(".fr"), 20_000).failed, "{links}");
        let listed = setup.track(".fr");
        assert_eq!(listed.file_state, FfiAudioFileState::NotSaved);
        assert_eq!(
            listed.download_state,
            Some(crate::ffi::FfiDownloadState::Failed)
        );
        assert!(!listed.download_error.unwrap().retryable);
        assert_eq!(setup.asset_ids(), ["audio", "video"]);
        assert_eq!(setup.media(), media);
        assert!(setup.library.get(ITEM).unwrap().unwrap().completed);
    }
    // Retry goes through repair, with fresh links.
    assert_eq!(setup.repair(".fr").unwrap(), Some(job(".fr")));
    assert!(setup.run(&job(".fr"), 30_000).completed);

    assert_eq!(
        setup.add_from("expired", "a.en").unwrap(),
        Some(job("a.en"))
    );
    assert!(setup.run(&job("a.en"), 40_000).failed);
    assert!(setup.remove("a.en").removed);
    assert_eq!(setup.state_of(&job("a.en")), None);
}

#[test]
fn the_job_id_names_its_video_and_track() {
    let found = crate::ffi_subtitle_download(job("a.en")).unwrap();
    assert_eq!(
        (
            found.item_id.as_str(),
            found.language.as_str(),
            found.track_id.as_str()
        ),
        (ITEM, "en", "a.en")
    );
    assert_eq!(crate::ffi_audio_language_download(job("a.en")), None);
    for other in [
        ITEM,
        "subtitle:en@item",
        "subtitle:en:../x@item",
        "audio:fr:fr.4@item",
    ] {
        assert_eq!(crate::parse_subtitle_job_id(other), None, "{other}");
    }
    let service = setup_service();
    let refused = service.add_subtitle("nothing".into(), ".fr".into());
    assert!(!refused.updated && refused.job_id.is_none() && refused.error.is_some());
}

fn setup_service() -> Arc<FfiDownloadControlService> {
    let dir = tempfile::tempdir().unwrap();
    let database = dir.keep().join("library.sqlite3");
    FfiDownloadControlService::open(database.to_string_lossy().into_owned()).unwrap()
}
