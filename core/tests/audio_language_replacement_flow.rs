//! One video's audio languages from first addition to the removal of a replaced one (ADR 0008),
//! as one continuous flow through the calls the app makes: add, a replacement whose second
//! language fails and is fetched again, a deleted and then a damaged replacement, their repair,
//! and the removal. The source is the loopback fixture source; nothing leaves this machine.
//!
//! After every step the Library's records, the files and their bytes, the download queue, the
//! audio inventory, what the Player is offered and the remembered choice are all compared with
//! what is expected. The whole flow runs once for each way the fetch of a file can fail: at
//! resolve time, during the transfer, for lack of space, and by never being scheduled.
//!
//! The core has no scheduler. A download Android refused to start is a queued one that no worker
//! has run, which is what the scheduling flow leaves in place.

#![cfg(feature = "fixture-sources")]

use offline_yt_core::{
    AudioTrackLabel, Compatibility, DownloadPlan, DownloadPlanAsset, DownloadPolicy, DownloadState,
    DownloadWorkItem, DownloadWorker, DurableDownloadWorkItem, DurableDownloadWorkStore, ErrorKind,
    FfiAudioFileState, FfiAudioLanguageAddResult, FfiDownloadControlService, FfiDownloadState,
    FfiDownloadWorkerService, FfiLibraryPlaybackService, FfiLibraryRemoveService,
    FfiReplacedAudioRemoveResult, FfiStartupReconciliationService, LibraryStore, MediaKind,
    QualityChoice, SourceIdentity, ffi_save_selected_audio_track,
};
use sha2::{Digest, Sha256};
use std::collections::BTreeMap;
use std::path::{Path, PathBuf};
use std::sync::atomic::AtomicBool;
use std::sync::{Arc, Mutex};
use std::thread::{self, JoinHandle};
use tiny_http::{Response, Server};

const ORIGINAL: &str = "en.1";
const FRENCH: &str = "fr.1";
const GERMAN: &str = "de.1";
const SPANISH: &str = "es.1";
/// The languages that replace French.
const REPLACEMENTS: [&str; 2] = [GERMAN, SPANISH];
/// More than any disk holds.
const NO_SUCH_SPACE: u64 = 1 << 62;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Failure {
    /// The source cannot be read again for fresh links.
    Resolve,
    /// The server refuses the file.
    Transfer,
    /// The file the source declares does not fit on the disk.
    NoSpace,
    /// Queued, and Android never starts it.
    Scheduling,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Fetch {
    /// A language the video does not store yet.
    Add,
    /// A stored language whose file is missing or damaged.
    Repair,
}

fn file_name(track: &str) -> String {
    format!("{track}.m4a")
}

/// Every file has its own bytes and its own length.
fn media(name: &str) -> Vec<u8> {
    let length = 20_000 + 1_000 * name.len() + usize::from(name.as_bytes()[0]);
    (0..length)
        .map(|index| (index % 251) as u8 ^ name.as_bytes()[0])
        .collect()
}

#[derive(Default)]
struct World {
    manifest_unreadable: bool,
    refused_file: Option<String>,
    oversized_track: Option<String>,
    requests: Vec<String>,
}

struct Fixture {
    address: String,
    world: Arc<Mutex<World>>,
    server: Arc<Server>,
    thread: Option<JoinHandle<()>>,
}

impl Fixture {
    fn start() -> Self {
        let server = Arc::new(Server::http("127.0.0.1:0").unwrap());
        let address = format!("http://{}", server.server_addr());
        let world = Arc::new(Mutex::new(World::default()));
        let (serving, shared) = (Arc::clone(&server), Arc::clone(&world));
        let thread = thread::spawn(move || {
            for request in serving.incoming_requests() {
                let name = request.url().trim_start_matches('/').to_owned();
                let (status, body) = {
                    let mut world = shared.lock().unwrap();
                    world.requests.push(name.clone());
                    if name.ends_with(".oyp-dubbed.mp4") {
                        if world.manifest_unreadable {
                            (500, Vec::new())
                        } else {
                            (200, manifest(world.oversized_track.as_deref()))
                        }
                    } else if world.refused_file.as_deref() == Some(name.as_str()) {
                        (404, Vec::new())
                    } else {
                        (200, media(&name))
                    }
                };
                let _ = request.respond(Response::from_data(body).with_status_code(status));
            }
        });
        Self {
            address,
            world,
            server,
            thread: Some(thread),
        }
    }

    fn manifest_url(&self) -> String {
        format!("{}/video.oyp-dubbed.mp4", self.address)
    }

    fn world(&self) -> std::sync::MutexGuard<'_, World> {
        self.world.lock().unwrap()
    }

    fn requests_for(&self, name: &str) -> usize {
        self.world()
            .requests
            .iter()
            .filter(|request| *request == name)
            .count()
    }

    fn stop(&mut self) {
        self.server.unblock();
        if let Some(thread) = self.thread.take() {
            thread.join().unwrap();
        }
    }
}

fn manifest(oversized: Option<&str>) -> Vec<u8> {
    let tracks: Vec<String> = [
        (ORIGINAL, "en", "English", true),
        (FRENCH, "fr", "French", false),
        (GERMAN, "de", "German", false),
        (SPANISH, "es", "Spanish", false),
    ]
    .into_iter()
    .map(|(track, language, name, original)| {
        let file = file_name(track);
        let bytes = if oversized == Some(track) {
            NO_SUCH_SPACE
        } else {
            media(&file).len() as u64
        };
        format!(
            r#"{{"track_id":"{track}","language":"{language}","name":"{name}","original":{original},"file":"{file}","bytes":{bytes}}}"#
        )
    })
    .collect();
    format!(
        r#"{{"title":"Dubbed video","duration_ms":60000,"audio_tracks":[{}]}}"#,
        tracks.join(",")
    )
    .into_bytes()
}

/// What the Library, its directory and the queue must hold now.
#[derive(Debug, Default)]
struct Expected {
    /// Every file under the item's directory, partial and set-aside files included.
    files: BTreeMap<String, Vec<u8>>,
    assets: Vec<String>,
    queue: BTreeMap<String, DownloadState>,
    /// Each extra language of the inventory: its file, and its unfinished download.
    tracks: BTreeMap<String, (FfiAudioFileState, Option<FfiDownloadState>)>,
    remembered: Option<String>,
}

struct Flow {
    fixture: Fixture,
    directory: tempfile::TempDir,
    item: String,
    failure: Failure,
    expected: Expected,
}

fn asset_id(track: &str) -> String {
    format!("audio:{}:{track}", track.split('.').next().unwrap())
}

impl Flow {
    fn new(failure: Failure) -> Self {
        let fixture = Fixture::start();
        let item = fixture.manifest_url();
        Self {
            fixture,
            directory: tempfile::tempdir().unwrap(),
            item,
            failure,
            expected: Expected::default(),
        }
    }

    fn root(&self) -> &Path {
        self.directory.path()
    }

    fn root_string(&self) -> String {
        self.root().to_string_lossy().into_owned()
    }

    fn database_path(&self) -> PathBuf {
        self.root().join("library.sqlite3")
    }

    fn database(&self) -> String {
        self.database_path().to_string_lossy().into_owned()
    }

    /// Opened anew every time, as after a restart of the app.
    fn library(&self) -> LibraryStore {
        LibraryStore::open(self.database_path()).unwrap()
    }

    fn item_directory(&self) -> String {
        format!("items/by-job-{:x}", Sha256::digest(self.item.as_bytes()))
    }

    fn file(&self, relative: &str) -> PathBuf {
        self.root().join(self.item_directory()).join(relative)
    }

    fn language_file(&self, track: &str) -> PathBuf {
        self.file(&format!("audio/{}", file_name(track)))
    }

    fn job(&self, track: &str) -> String {
        format!("{}@{}", asset_id(track), self.item)
    }

    fn recovery_job(&self) -> String {
        format!("repair:{}", self.item)
    }

    /// The video is downloaded once, with its original audio.
    fn download_video(&mut self) {
        let planned = |asset_id: &str, kind, name: &str, file: &str, label| DownloadPlanAsset {
            stream_identity: None,
            asset_id: asset_id.into(),
            kind,
            url: format!("{}/{name}", self.fixture.address),
            relative_path: format!("{}/{file}", self.item_directory()),
            expected_bytes: Some(media(name).len() as u64),
            expected_sha256: None,
            mime_type: None,
            audio_label: label,
        };
        let work = DurableDownloadWorkItem {
            job_id: self.item.clone(),
            created_at_epoch_ms: 1_000,
            plan: DownloadPlan {
                source: SourceIdentity {
                    provider: "fixture".into(),
                    media_id: "dubbed".into(),
                    canonical_url: Some(self.item.clone()),
                },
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
                assets: vec![
                    planned("video", MediaKind::Video, "video.mp4", "video.mp4", None),
                    planned(
                        "audio",
                        MediaKind::Audio,
                        &file_name(ORIGINAL),
                        "audio.m4a",
                        Some(AudioTrackLabel {
                            language: "en".into(),
                            track_id: ORIGINAL.into(),
                            display_name: "English".into(),
                            auto_generated: false,
                        }),
                    ),
                ],
            },
        };
        drop(self.library());
        assert!(
            DurableDownloadWorkStore::open(self.database_path())
                .unwrap()
                .enqueue_if_absent(&work)
                .unwrap()
        );
        self.run(&self.item);
        self.expected
            .files
            .insert("video.mp4".into(), media("video.mp4"));
        self.expected
            .files
            .insert("audio.m4a".into(), media(&file_name(ORIGINAL)));
        self.expected.assets = vec!["audio".into(), "video".into()];
        self.expected
            .queue
            .insert(self.item.clone(), DownloadState::Completed);
        self.check("the video is downloaded");
    }

    fn run(&self, job_id: &str) {
        let result = FfiDownloadWorkerService::open(self.database())
            .unwrap()
            .execute_job(job_id.into(), 10_000, 1);
        assert!(result.completed && result.error.is_none(), "{result:?}");
    }

    /// The worker with no limit on a file's size, so that only the disk refuses it.
    fn run_without_size_limit(&self, job_id: &str) {
        let work = DurableDownloadWorkStore::open(self.database_path())
            .unwrap()
            .load_one(job_id)
            .unwrap()
            .expect("executable work");
        let policy = DownloadPolicy {
            max_asset_bytes: u64::MAX,
            ..DownloadPolicy::default()
        };
        let report = DownloadWorker::new(self.library(), self.root(), policy, 1)
            .execute_ready_at(
                &[DownloadWorkItem {
                    job_id: work.job_id,
                    plan: work.plan,
                    created_at_epoch_ms: work.created_at_epoch_ms,
                }],
                &AtomicBool::new(false),
                10_000,
            )
            .unwrap();
        assert_eq!(report.failed, [job_id], "{report:?}");
    }

    fn request(&self, fetch: Fetch, track: &str) -> FfiAudioLanguageAddResult {
        let control = FfiDownloadControlService::open(self.database()).unwrap();
        match fetch {
            Fetch::Add => control.add_audio_language(self.item.clone(), track.into()),
            Fetch::Repair => {
                control.repair_audio_language(self.root_string(), self.item.clone(), track.into())
            }
        }
    }

    fn queue_fetch(&mut self, fetch: Fetch, track: &str) {
        let result = self.request(fetch, track);
        assert!(result.updated && result.error.is_none(), "{result:?}");
        assert_eq!(result.job_id.as_deref(), Some(self.job(track).as_str()));
        self.expected
            .queue
            .insert(self.job(track), DownloadState::Queued);
        let state = match fetch {
            Fetch::Add => FfiAudioFileState::NotSaved,
            Fetch::Repair => self.expected.tracks[track].0,
        };
        self.expected
            .tracks
            .insert(track.into(), (state, Some(FfiDownloadState::Queued)));
    }

    /// The queued file arrives and is exactly the source's.
    fn arrive(&mut self, track: &str) {
        self.run(&self.job(track));
        self.expected.files.insert(
            format!("audio/{}", file_name(track)),
            media(&file_name(track)),
        );
        let id = asset_id(track);
        if !self.expected.assets.contains(&id) {
            self.expected.assets.push(id);
            self.expected.assets.sort();
        }
        self.expected
            .queue
            .insert(self.job(track), DownloadState::Completed);
        self.expected
            .tracks
            .insert(track.into(), (FfiAudioFileState::Present, None));
        // Every stored file is sound again.
        if self
            .expected
            .tracks
            .values()
            .all(|(state, _)| *state == FfiAudioFileState::Present)
        {
            self.expected.queue.remove(&self.recovery_job());
        }
    }

    fn add(&mut self, track: &str) {
        self.queue_fetch(Fetch::Add, track);
        self.check(&format!("{track} is queued"));
        self.arrive(track);
        self.check(&format!("{track} is added"));
    }

    /// One attempt that fails in this flow's way, then whatever survives a restart.
    fn fail(&mut self, fetch: Fetch, track: &str) {
        let requests = self.fixture.requests_for(&file_name(track));
        match self.failure {
            Failure::Resolve => {
                self.fixture.world().manifest_unreadable = true;
                let result = self.request(fetch, track);
                self.fixture.world().manifest_unreadable = false;
                assert!(!result.updated && result.job_id.is_none(), "{result:?}");
                let error = result.error.expect("a reason");
                assert_eq!(error.message, "The fixture server could not be reached");
                assert_eq!(self.fixture.requests_for(&file_name(track)), requests);
            }
            Failure::Transfer => {
                self.fixture.world().refused_file = Some(file_name(track));
                self.queue_fetch(fetch, track);
                let result = FfiDownloadWorkerService::open(self.database())
                    .unwrap()
                    .execute_job(self.job(track), 10_000, 1);
                self.fixture.world().refused_file = None;
                assert!(result.failed && !result.completed, "{result:?}");
                assert_eq!(self.fixture.requests_for(&file_name(track)), requests + 1);
                self.expect_failed(track, ErrorKind::HttpStatus);
            }
            Failure::NoSpace => {
                self.fixture.world().oversized_track = Some(track.into());
                self.queue_fetch(fetch, track);
                self.fixture.world().oversized_track = None;
                self.run_without_size_limit(&self.job(track));
                // Refused before a byte of it was asked for.
                assert_eq!(self.fixture.requests_for(&file_name(track)), requests);
                self.expect_failed(track, ErrorKind::InsufficientStorage);
            }
            Failure::Scheduling => {
                self.queue_fetch(fetch, track);
                // The next launch keeps it queued, and asking again queues no second one. A
                // launch that finds a stored file gone or wrong also lists the video as
                // needing recovery, until its files are back.
                let reconciled = FfiStartupReconciliationService::open(self.database())
                    .unwrap()
                    .startup_reconcile();
                assert_eq!(reconciled.error, None, "{reconciled:?}");
                if fetch == Fetch::Repair {
                    assert_eq!(reconciled.asset_mismatches_reported, 1, "{reconciled:?}");
                    self.expected
                        .queue
                        .insert(self.recovery_job(), DownloadState::Failed);
                }
                let again = self.request(fetch, track);
                assert!(!again.updated, "{again:?}");
                assert_eq!(
                    again.error.expect("a reason").message,
                    "this audio language is already in Downloads"
                );
                assert_eq!(self.fixture.requests_for(&file_name(track)), requests);
            }
        }
        self.check(&format!("{fetch:?} of {track} failed ({:?})", self.failure));
    }

    fn expect_failed(&mut self, track: &str, kind: ErrorKind) {
        let error = self
            .library()
            .load_download_snapshots()
            .unwrap()
            .into_iter()
            .find(|row| row.job_id == self.job(track))
            .and_then(|row| row.last_error)
            .expect("a recorded failure");
        assert_eq!(error.kind, kind, "{error:?}");
        self.expected
            .queue
            .insert(self.job(track), DownloadState::Failed);
        self.expected.tracks.get_mut(track).unwrap().1 = Some(FfiDownloadState::Failed);
    }

    /// The viewer asks again, and this time the file arrives.
    fn recover(&mut self, fetch: Fetch, track: &str) {
        match (self.failure, fetch) {
            // Android is asked to start the download that is already queued.
            (Failure::Scheduling, _) => {}
            // Nothing was ever queued, so there is nothing to retry: it is added again.
            (Failure::Resolve, Fetch::Add) => {
                let retried = self.request(Fetch::Repair, track);
                assert_eq!(
                    retried.error.expect("a reason").message,
                    "Audio language was not found"
                );
                self.queue_fetch(Fetch::Add, track);
            }
            // The app's Retry on a language row.
            _ => {
                let result = self.request(Fetch::Repair, track);
                assert!(result.updated && result.error.is_none(), "{result:?}");
                self.expected
                    .queue
                    .insert(self.job(track), DownloadState::Queued);
                self.expected.tracks.get_mut(track).unwrap().1 = Some(FfiDownloadState::Queued);
            }
        }
        self.check(&format!("{track} is asked for again"));
        self.arrive(track);
        self.check(&format!("{track} arrives"));
    }

    fn remember(&mut self, track: Option<&str>) {
        let saved = ffi_save_selected_audio_track(
            self.database(),
            self.item.clone(),
            track.map(str::to_owned),
        );
        assert!(saved.saved, "{saved:?}");
        self.expected.remembered = track.map(str::to_owned);
        self.check(&format!("{track:?} is chosen"));
    }

    fn remove_french(&self, confirmed: bool) -> FfiReplacedAudioRemoveResult {
        FfiLibraryRemoveService::open(self.database())
            .unwrap()
            .remove_replaced_audio_language(
                self.root_string(),
                self.item.clone(),
                FRENCH.into(),
                REPLACEMENTS.map(str::to_owned).into(),
                confirmed,
            )
    }

    /// French cannot be removed yet, and asking changes nothing.
    fn assert_removal_refused(&self, unready: &[&str]) {
        let result = self.remove_french(true);
        assert!(!result.removed, "{result:?}");
        assert_eq!(result.unready_track_ids, unready, "{result:?}");
        assert_eq!(result.error_message, None);
        self.check("a refused removal");
    }

    /// Every record, file, queue row, inventory entry and the remembered choice, and that
    /// each file the Player may be given is read from this disk alone.
    fn check(&self, step: &str) {
        let requests = self.fixture.world().requests.len();
        let library = self.library();

        let item = library.get(&self.item).unwrap().expect("the video");
        assert!(item.completed, "{step}");
        let mut assets: Vec<_> = item.assets.iter().map(|a| a.asset_id.clone()).collect();
        assets.sort();
        assert_eq!(assets, self.expected.assets, "records after: {step}");

        let found = files_under(&self.root().join(self.item_directory()));
        assert_eq!(
            found.keys().collect::<Vec<_>>(),
            self.expected.files.keys().collect::<Vec<_>>(),
            "files after: {step}"
        );
        for (name, bytes) in &self.expected.files {
            assert!(found[name] == *bytes, "bytes of {name} after: {step}");
        }

        let queue: BTreeMap<_, _> = library
            .load_download_snapshots()
            .unwrap()
            .into_iter()
            .map(|row| (row.job_id, row.state))
            .collect();
        assert_eq!(queue, self.expected.queue, "queue after: {step}");

        assert_eq!(
            library.selected_audio_track_id(&self.item).unwrap(),
            self.expected.remembered,
            "remembered choice after: {step}"
        );

        let playback_service = FfiLibraryPlaybackService::open(self.database()).unwrap();
        let inventory = playback_service.library_audio_inventory(self.root_string());
        assert_eq!(inventory.error_message, None, "{step}");
        let tracks: BTreeMap<_, _> = inventory
            .items
            .iter()
            .filter(|listed| listed.item_id == self.item)
            .flat_map(|listed| &listed.tracks)
            .map(|track| {
                (
                    track.track_id.clone(),
                    (track.file_state, track.download_state.clone()),
                )
            })
            .collect();
        assert_eq!(tracks, self.expected.tracks, "inventory after: {step}");

        let playback = playback_service.library_playback_assets();
        assert_eq!(playback.error_message, None, "{step}");
        let [asset] = playback.assets.as_slice() else {
            panic!("one playable video after: {step}: {playback:?}");
        };
        assert!(asset.playable, "{step}");
        assert_eq!(
            asset.selected_audio_track_id, self.expected.remembered,
            "{step}"
        );
        let read = |relative: &Option<String>| {
            std::fs::read(self.root().join(relative.as_ref().expect("a path"))).unwrap()
        };
        assert!(
            read(&asset.video_relative_path) == media("video.mp4"),
            "the video after: {step}"
        );
        assert!(
            read(&asset.audio_relative_path) == media(&file_name(ORIGINAL)),
            "the original audio after: {step}"
        );
        // The app plays a language only when the inventory reports its file present.
        for (track, (state, _)) in &self.expected.tracks {
            if *state == FfiAudioFileState::Present {
                let stored = asset
                    .extra_audio_tracks
                    .iter()
                    .find(|stored| stored.track_id == *track)
                    .unwrap_or_else(|| panic!("{track} is not offered after: {step}"));
                assert!(
                    read(&Some(stored.relative_path.clone())) == media(&file_name(track)),
                    "{track} after: {step}"
                );
            }
        }
        assert_eq!(
            self.fixture.world().requests.len(),
            requests,
            "reading the Library used the network after: {step}"
        );
    }
}

fn files_under(directory: &Path) -> BTreeMap<String, Vec<u8>> {
    fn walk(base: &Path, directory: &Path, found: &mut BTreeMap<String, Vec<u8>>) {
        for entry in std::fs::read_dir(directory).unwrap() {
            let path = entry.unwrap().path();
            if path.is_dir() {
                walk(base, &path, found);
            } else {
                let relative = path.strip_prefix(base).unwrap();
                found.insert(
                    relative.to_string_lossy().into_owned(),
                    std::fs::read(&path).unwrap(),
                );
            }
        }
    }
    let mut found = BTreeMap::new();
    walk(directory, directory, &mut found);
    found
}

fn run_flow(failure: Failure) {
    let mut flow = Flow::new(failure);
    flow.download_video();

    // French is added and chosen.
    flow.add(FRENCH);
    flow.remember(Some(FRENCH));

    // German and Spanish are to replace French. German arrives; Spanish fails.
    flow.add(GERMAN);
    flow.assert_removal_refused(&[SPANISH]);
    flow.fail(Fetch::Add, SPANISH);
    flow.assert_removal_refused(&[SPANISH]);
    flow.recover(Fetch::Add, SPANISH);
    flow.remember(Some(GERMAN));

    // German's file is deleted outside the app. The choice of it is not forgotten.
    std::fs::remove_file(flow.language_file(GERMAN)).unwrap();
    flow.expected.files.remove("audio/de.1.m4a");
    flow.expected.tracks.get_mut(GERMAN).unwrap().0 = FfiAudioFileState::Missing;
    flow.check("German's file is deleted");
    flow.assert_removal_refused(&[GERMAN]);
    flow.fail(Fetch::Repair, GERMAN);
    flow.assert_removal_refused(&[GERMAN]);
    flow.recover(Fetch::Repair, GERMAN);

    // Spanish's file is damaged. It is left as it is until its repair is complete.
    let damaged = b"not the Spanish audio".to_vec();
    std::fs::write(flow.language_file(SPANISH), &damaged).unwrap();
    flow.expected.files.insert("audio/es.1.m4a".into(), damaged);
    flow.expected.tracks.get_mut(SPANISH).unwrap().0 = FfiAudioFileState::Damaged;
    flow.check("Spanish's file is damaged");
    flow.assert_removal_refused(&[SPANISH]);
    flow.fail(Fetch::Repair, SPANISH);
    flow.assert_removal_refused(&[SPANISH]);
    flow.recover(Fetch::Repair, SPANISH);

    // Both replacements are sound, so French can go: only with a confirmation.
    flow.remember(Some(FRENCH));
    let unconfirmed = flow.remove_french(false);
    assert!(!unconfirmed.removed, "{unconfirmed:?}");
    flow.check("an unconfirmed removal");
    let removed = flow.remove_french(true);
    assert!(removed.removed, "{removed:?}");
    assert!(removed.unready_track_ids.is_empty());
    flow.expected.files.remove("audio/fr.1.m4a");
    flow.expected.assets = vec![
        "audio".into(),
        asset_id(GERMAN),
        asset_id(SPANISH),
        "video".into(),
    ];
    flow.expected.queue.remove(&flow.job(FRENCH));
    flow.expected.tracks.remove(FRENCH);
    flow.expected.remembered = None;
    flow.check("French is removed");

    // With the server gone and the app launched again, everything kept is still here.
    flow.fixture.stop();
    let reconciled = FfiStartupReconciliationService::open(flow.database())
        .unwrap()
        .startup_reconcile();
    assert_eq!(reconciled.error, None, "{reconciled:?}");
    assert_eq!(reconciled.asset_mismatches_reported, 0, "{reconciled:?}");
    flow.check("offline after a restart");
    flow.remember(Some(SPANISH));
}

#[test]
fn the_replacement_flow_with_a_failure_at_resolve_time() {
    run_flow(Failure::Resolve);
}

#[test]
fn the_replacement_flow_with_a_refused_transfer() {
    run_flow(Failure::Transfer);
}

#[test]
fn the_replacement_flow_with_no_space() {
    run_flow(Failure::NoSpace);
}

#[test]
fn the_replacement_flow_with_downloads_that_are_not_scheduled() {
    run_flow(Failure::Scheduling);
}
