//! R5: what a download does when its links expire and the source then offers something else.
//!
//! The production YouTube adapter plans and re-plans here; only its network fetch is replaced
//! by the streams a loopback server is serving at that moment. The server refuses tokens the
//! test has expired with 403 or 410.

use super::*;
use crate::{
    DownloadPolicy, DownloadState, DownloadWorkItem, DownloadWorker, DurableDownloadSnapshot,
    DurableDownloadWorkItem, DurableDownloadWorkStore, LibraryStore,
};
use std::collections::{BTreeMap, HashMap};
use std::io::{Read, Write};
use std::net::{TcpListener, TcpStream};
use std::sync::atomic::AtomicBool;
use std::sync::{Arc, Mutex};
use std::thread;

const PAGE: &str = "https://www.youtube.com/watch?v=abcdefghijk";
const JOB: &str = "job";
const LATER: u64 = 1_000_000;

const VIDEO: &str = "137";
const ORIGINAL: &str = "140";
const FRENCH: &str = "140@fr.4";
const DUB_ASSET: &str = "audio:fr:fr.4";
const DUB_JOB: &str = "audio:fr:fr.4@job";
const SPANISH: &str = "140@es.1";
const SUBTITLE: &str = "subtitle";

/// The adapter plans under the media id. Enqueueing moves a download's files into the
/// directory of its job, which is where the worker requires an added language to be.
fn into_job_directory(asset: &mut crate::DownloadPlanAsset) {
    let owned = crate::deletion::owned_item_directory(JOB).unwrap();
    let file = asset
        .relative_path
        .strip_prefix("items/abcdefghijk/")
        .expect("planned under the media id");
    asset.relative_path = owned.join(file).to_string_lossy().into_owned();
}

/// One stream the source offers: its name on the server, and how YouTube describes it.
#[derive(Debug, Clone)]
struct Offered {
    name: &'static str,
    /// Audio language track id and whether the source calls it the original.
    track: Option<(&'static str, bool)>,
    video: bool,
    bitrate: u64,
    drc: bool,
}

fn video(name: &'static str) -> Offered {
    Offered {
        name,
        track: None,
        video: true,
        bitrate: 1_000,
        drc: false,
    }
}

fn audio(name: &'static str, track: &'static str, original: bool, bitrate: u64) -> Offered {
    Offered {
        name,
        track: Some((track, original)),
        video: false,
        bitrate,
        drc: false,
    }
}

#[derive(Default)]
struct World {
    generation: u32,
    expired_status: u16,
    offered: Vec<Offered>,
    /// Body size per name; streams of one kind share it, so size cannot tell them apart.
    sizes: HashMap<String, usize>,
    /// The next request for a name sends this many bytes and closes.
    cuts: HashMap<String, usize>,
    /// Changes a file's content and entity tag.
    revisions: BTreeMap<String, u8>,
    no_validators: bool,
    /// Send this `Last-Modified` in place of an entity tag.
    modified: Option<String>,
    /// The source lists one English subtitle track.
    subtitles: bool,
    /// `(name, range start)` of every request.
    requests: Vec<(String, u64)>,
}

impl World {
    fn size(&self, name: &str) -> usize {
        self.sizes.get(name).copied().unwrap_or(0)
    }

    fn body(&self, name: &str) -> Vec<u8> {
        let seed = name
            .bytes()
            .fold(0_u8, |a, b| a.wrapping_mul(31).wrapping_add(b));
        let revision = self.revisions.get(name).copied().unwrap_or(0);
        (0..self.size(name))
            .map(|i| (i % 251) as u8 ^ seed ^ revision.wrapping_mul(97))
            .collect()
    }
}

#[derive(Clone)]
struct Fixture {
    address: String,
    world: Arc<Mutex<World>>,
}

impl Fixture {
    fn start(offered: Vec<Offered>) -> Self {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let address = format!("http://{}", listener.local_addr().unwrap());
        let world = Arc::new(Mutex::new(World {
            generation: 1,
            expired_status: 403,
            offered,
            ..World::default()
        }));
        let served = Arc::clone(&world);
        thread::spawn(move || {
            for stream in listener.incoming().flatten() {
                let world = Arc::clone(&served);
                thread::spawn(move || serve(stream, &world));
            }
        });
        Self { address, world }
    }

    fn world(&self) -> std::sync::MutexGuard<'_, World> {
        self.world.lock().unwrap()
    }

    /// The adapter as it would answer now.
    fn source(&self) -> YouTubeSource {
        let world = self.world();
        let streams = world
            .offered
            .iter()
            .map(|offered| ExtractedStream {
                id: offered.name.into(),
                url: format!("{}/{}/{}", self.address, world.generation, offered.name),
                container: if offered.video { "mp4" } else { "m4a" }.into(),
                mime_type: Some(
                    if offered.video {
                        "video/mp4"
                    } else {
                        "audio/mp4"
                    }
                    .into(),
                ),
                bitrate_bps: Some(offered.bitrate),
                content_length: Some(world.size(offered.name) as u64),
                width: offered.video.then_some(1920),
                height: offered.video.then_some(1080),
                fps: offered.video.then_some(30),
                video_codec: offered.video.then(|| "h264".into()),
                audio_codec: (!offered.video).then(|| "aac".into()),
                audio_channels: (!offered.video).then_some(2),
                audio_track: offered.track.map(|(id, is_original)| ExtractedAudioTrack {
                    id: id.into(),
                    language: id.split('.').next().unwrap().into(),
                    display_name: id.into(),
                    is_original,
                }),
                drc: offered.drc,
            })
            .collect();
        YouTubeSource {
            extraction: Some(ExtractedYouTubeMedia {
                title: "Film".into(),
                duration_ms: Some(1_000),
                thumbnail_url: None,
                streams,
                subtitles: world
                    .subtitles
                    .then(|| ExtractedSubtitle {
                        id: ".en".into(),
                        url: format!("{}/{}/{SUBTITLE}", self.address, world.generation),
                        language: "en".into(),
                        label: None,
                        auto_generated: false,
                    })
                    .into_iter()
                    .collect(),
            }),
            ..YouTubeSource::default()
        }
    }

    fn requests_for(&self, name: &str) -> Vec<u64> {
        self.world()
            .requests
            .iter()
            .filter(|(requested, _)| requested == name)
            .map(|(_, start)| *start)
            .collect()
    }

    fn offer(&self, offered: Vec<Offered>) {
        self.world().offered = offered;
    }

    fn expire(&self, status: u16) {
        let mut world = self.world();
        world.generation += 1;
        world.expired_status = status;
    }
}

fn serve(mut stream: TcpStream, world: &Mutex<World>) {
    let mut head = Vec::new();
    let mut byte = [0_u8; 1];
    while !head.ends_with(b"\r\n\r\n") {
        if stream.read(&mut byte).unwrap_or(0) == 0 {
            return;
        }
        head.push(byte[0]);
    }
    let head = String::from_utf8_lossy(&head).to_ascii_lowercase();
    let path = head.split_whitespace().nth(1).unwrap_or_default();
    let range = head
        .lines()
        .find_map(|line| line.strip_prefix("range: bytes="))
        .and_then(|value| value.trim().split_once('-'))
        .map(|(a, b)| (a.parse::<usize>().unwrap(), b.parse::<usize>().ok()));
    let (token, name) = path.trim_start_matches('/').split_once('/').unwrap();
    let (body, etag, cut) = {
        let mut world = world.lock().unwrap();
        world
            .requests
            .push((name.to_owned(), range.map_or(0, |r| r.0 as u64)));
        if token.parse::<u32>().unwrap() < world.generation {
            let status = world.expired_status;
            let _ = write!(
                stream,
                "HTTP/1.1 {status} No\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
            );
            return;
        }
        let revision = world.revisions.get(name).copied().unwrap_or(0);
        let etag = match &world.modified {
            _ if world.no_validators => String::new(),
            Some(modified) => format!("Last-Modified: {modified}\r\n"),
            None => format!("ETag: \"{name}-{revision}\"\r\n"),
        };
        let cut = world.cuts.remove(name);
        (world.body(name), etag, cut)
    };
    let total = body.len();
    let (first, last) = range.map_or((0, total - 1), |(a, b)| (a, b.unwrap_or(total - 1)));
    let slice = &body[first..=last.min(total - 1)];
    let status = if range.is_some() {
        format!(
            "206 Partial Content\r\nContent-Range: bytes {first}-{}/{total}",
            first + slice.len() - 1
        )
    } else {
        "200 OK".into()
    };
    let _ = write!(
        stream,
        "HTTP/1.1 {status}\r\n{etag}Content-Length: {}\r\nConnection: close\r\n\r\n",
        slice.len()
    );
    let _ = stream.write_all(&slice[..cut.unwrap_or(slice.len()).min(slice.len())]);
}

/// One library directory and database; every step opens them afresh, as a new process does.
struct App {
    directory: tempfile::TempDir,
    fixture: Fixture,
}

impl App {
    /// A download planned by the adapter from what the source offers now.
    fn queued(offered: Vec<Offered>, choice: &str, languages: &[&str]) -> Self {
        Self::planned(offered, choice, languages, None)
    }

    fn planned(
        offered: Vec<Offered>,
        choice: &str,
        languages: &[&str],
        subtitle: Option<&str>,
    ) -> Self {
        let fixture = Fixture::start(offered);
        {
            let mut world = fixture.world();
            world.subtitles = subtitle.is_some();
            world.sizes.insert(SUBTITLE.into(), 500);
            for offered in world.offered.clone() {
                let size = if offered.video { 300_000 } else { 120_000 };
                world.sizes.insert(offered.name.into(), size);
            }
            // Every stream a later answer can name, at the size of its kind.
            for name in [
                "136", "139", "141", "139@fr.4", "141@fr.4", "140@ko.2", SPANISH,
            ] {
                let size = if name == "136" { 300_000 } else { 120_000 };
                world.sizes.entry(name.into()).or_insert(size);
            }
        }
        let source = fixture.source();
        let media = futures::executor::block_on(source.resolve(PAGE)).unwrap();
        let languages: Vec<String> = languages.iter().map(|&id| id.to_owned()).collect();
        let mut plan = futures::executor::block_on(
            source.download_plan_with_audio_tracks(&media, choice, subtitle, None, &languages),
        )
        .unwrap();
        plan.assets.iter_mut().for_each(into_job_directory);
        let app = Self {
            directory: tempfile::tempdir().unwrap(),
            fixture,
        };
        app.library();
        DurableDownloadWorkStore::open(app.database())
            .unwrap()
            .enqueue_if_absent(&DurableDownloadWorkItem {
                job_id: JOB.into(),
                plan,
                created_at_epoch_ms: 1,
            })
            .unwrap();
        app
    }

    fn database(&self) -> std::path::PathBuf {
        self.directory.path().join("library.sqlite3")
    }

    fn library(&self) -> LibraryStore {
        LibraryStore::open(self.database()).unwrap()
    }

    fn work(&self, job: &str) -> DurableDownloadWorkItem {
        DurableDownloadWorkStore::open(self.database())
            .unwrap()
            .load_one(job)
            .unwrap()
            .expect("executable work")
    }

    fn run(&self, job: &str, now: u64) {
        let work = self.work(job);
        let fixture = self.fixture.clone();
        let policy = DownloadPolicy {
            max_attempts: 4,
            ..DownloadPolicy::default()
        };
        DownloadWorker::new(self.library(), self.directory.path(), policy, 1)
            .with_source_selector(move |_| Ok(Arc::new(fixture.source()) as Arc<dyn MediaSource>))
            .execute_ready_at(
                &[DownloadWorkItem {
                    job_id: work.job_id,
                    plan: work.plan,
                    created_at_epoch_ms: work.created_at_epoch_ms,
                }],
                &AtomicBool::new(false),
                now,
            )
            .unwrap();
    }

    fn row(&self, job: &str) -> DurableDownloadSnapshot {
        self.library()
            .load_download_snapshots()
            .unwrap()
            .into_iter()
            .find(|row| row.job_id == job)
            .expect("row")
    }

    /// `name` breaks off after 50,000 bytes, so the download waits to retry; then every link
    /// expires with `status` and the source offers `now` instead. A new process retries.
    fn expire_mid_download(&self, name: &str, status: u16, now: Vec<Offered>) {
        self.fixture.world().cuts.insert(name.into(), 50_000);
        self.run(JOB, 10);
        assert_eq!(self.row(JOB).state, DownloadState::RetryWait);
        self.fixture.expire(status);
        self.fixture.offer(now);
        self.run(JOB, LATER);
    }

    /// The language breaks off, so the video is saved and the language waits as a download
    /// of its own; then every link expires and the source offers `now` instead.
    fn expire_mid_language(&self, status: u16, now: Vec<Offered>) {
        self.fixture.world().cuts.insert(FRENCH.into(), 50_000);
        self.run(JOB, 10);
        assert_eq!(self.row(JOB).state, DownloadState::Completed);
        assert_eq!(self.row(DUB_JOB).state, DownloadState::RetryWait);
        self.fixture.expire(status);
        self.fixture.offer(now);
        self.run(DUB_JOB, LATER);
    }

    /// The video and its original are as first saved, and were fetched once.
    fn assert_video_untouched(&self) {
        assert_eq!(self.file("video"), self.body(VIDEO));
        assert_eq!(self.file("audio"), self.body(ORIGINAL));
        assert_eq!(self.fixture.requests_for(VIDEO), [0]);
        assert_eq!(self.fixture.requests_for(ORIGINAL), [0]);
    }

    /// The completed download's plan, for a download added beside it.
    fn work_of_video(&self) -> crate::DownloadPlan {
        self.work(JOB).plan
    }

    fn identities(&self, job: &str) -> Vec<Option<String>> {
        let plan = self.work(job).plan;
        plan.assets.into_iter().map(|a| a.stream_identity).collect()
    }

    /// Rewrites the stored plan as an app without stream identities saved it.
    fn forget_identities(&self, job: &str) {
        let mut work = self.work(job);
        for asset in &mut work.plan.assets {
            asset.stream_identity = None;
        }
        let stored = serde_json::to_string(&work.plan).unwrap();
        assert!(!stored.contains("stream_identity"));
        DurableDownloadWorkStore::open(self.database())
            .unwrap()
            .save(&work)
            .unwrap();
    }

    /// A file the download saved before it failed; it is not in the Library.
    fn saved(&self, file: &str) -> Vec<u8> {
        std::fs::read(self.directory.path().join("items").join(JOB).join(file)).unwrap()
    }

    fn assert_choose_again(&self, job: &str, message: &str) {
        let row = self.row(job);
        assert_eq!(row.state, DownloadState::Failed, "{:?}", row.last_error);
        let error = row.last_error.unwrap();
        assert_eq!(error.kind, ErrorKind::SelectionUnavailable, "{error:?}");
        assert!(!error.retryable);
        assert_eq!(error.message, message);
    }

    fn file(&self, asset_id: &str) -> Vec<u8> {
        let item = self.library().get(JOB).unwrap().expect("library item");
        let asset = item
            .assets
            .iter()
            .find(|asset| asset.asset_id == asset_id)
            .unwrap_or_else(|| panic!("asset {asset_id}"));
        std::fs::read(self.directory.path().join(&asset.relative_path)).unwrap()
    }

    fn body(&self, name: &str) -> Vec<u8> {
        self.fixture.world().body(name)
    }

    fn assert_no_request(&self, names: &[&str]) {
        for name in names {
            assert_eq!(
                self.fixture.requests_for(name),
                [0; 0],
                "the download fetched {name}, a stream that was not selected"
            );
        }
    }
}

fn selected() -> Vec<Offered> {
    vec![video(VIDEO), audio(ORIGINAL, "ko.2", true, 128)]
}

fn selected_with_french() -> Vec<Offered> {
    let mut offered = selected();
    offered.push(audio(FRENCH, "fr.4", false, 128));
    offered
}

#[test]
fn a_missing_original_is_not_replaced_by_an_equal_size_stream() {
    for status in [403, 410] {
        let app = App::queued(selected(), "format:137", &[]);
        app.expire_mid_download(
            ORIGINAL,
            status,
            vec![video(VIDEO), audio("139", "ko.2", true, 128)],
        );
        app.assert_no_request(&["139"]);
        assert_eq!(app.row(JOB).state, DownloadState::Failed, "{status}");
    }
}

#[test]
fn a_reordered_default_does_not_displace_the_selected_original() {
    for status in [403, 410] {
        let app = App::queued(selected(), "format:137", &[]);
        let reordered = vec![
            video(VIDEO),
            audio("141", "ko.2", true, 256),
            audio(ORIGINAL, "ko.2", true, 128),
        ];
        app.expire_mid_download(ORIGINAL, status, reordered);
        app.assert_no_request(&["141"]);
        assert_eq!(app.row(JOB).state, DownloadState::Completed, "{status}");
        assert_eq!(app.file("audio"), app.body(ORIGINAL));
    }
}

#[test]
fn a_plain_itag_that_now_names_another_language_is_not_the_original() {
    for status in [403, 410] {
        let app = App::queued(selected(), "format:137", &[]);
        // The source now calls Spanish the original, so it takes the plain itag; the Korean
        // stream is still offered under the same itag and track.
        let renamed = vec![
            video(VIDEO),
            audio(ORIGINAL, "es.1", true, 128),
            audio("140@ko.2", "ko.2", false, 128),
        ];
        app.expire_mid_download(ORIGINAL, status, renamed);
        // Asked for twice before the expiry and its refusal; never for new data after it.
        assert_eq!(app.fixture.requests_for(ORIGINAL), [0, 50_000], "{status}");
        assert_eq!(app.row(JOB).state, DownloadState::Completed, "{status}");
        assert_eq!(app.file("audio"), app.body("140@ko.2"));
    }
}

#[test]
fn a_missing_language_format_is_not_replaced_by_another_one() {
    for status in [403, 410] {
        let app = App::queued(selected_with_french(), "format:137", &["fr.4"]);
        let mut now = selected();
        now.push(audio("139@fr.4", "fr.4", false, 128));
        app.expire_mid_language(status, now);
        app.assert_no_request(&["139@fr.4"]);
        app.assert_choose_again(DUB_JOB, "The source no longer offers this audio language");
        app.assert_video_untouched();
    }
}

#[test]
fn a_better_language_stream_does_not_displace_the_selected_one() {
    for status in [403, 410] {
        let app = App::queued(selected_with_french(), "format:137", &["fr.4"]);
        let mut now = selected();
        now.push(audio("141@fr.4", "fr.4", false, 256));
        now.push(audio(FRENCH, "fr.4", false, 128));
        app.expire_mid_language(status, now);
        app.assert_no_request(&["141@fr.4"]);
        assert_eq!(app.row(DUB_JOB).state, DownloadState::Completed, "{status}");
        assert_eq!(app.file(DUB_ASSET), app.body(FRENCH));
        assert_eq!(app.fixture.requests_for(FRENCH), [0, 50_000, 50_000]);
        app.assert_video_untouched();
    }
}

#[test]
fn audio_only_does_not_replace_its_missing_stream() {
    for status in [403, 410] {
        let app = App::queued(selected(), "audio-only", &[]);
        app.expire_mid_download(
            ORIGINAL,
            status,
            vec![video(VIDEO), audio("139", "ko.2", true, 128)],
        );
        app.assert_no_request(&["139"]);
        assert_eq!(app.row(JOB).state, DownloadState::Failed, "{status}");
    }
}

#[test]
fn a_missing_video_format_is_not_replaced() {
    for status in [403, 410] {
        let app = App::queued(selected(), "format:137", &[]);
        app.expire_mid_download(
            VIDEO,
            status,
            vec![video("136"), audio(ORIGINAL, "ko.2", true, 128)],
        );
        app.assert_no_request(&["136"]);
        assert_eq!(app.row(JOB).state, DownloadState::Failed, "{status}");
    }
}

const GONE: &str = "The source no longer offers the requested format";

#[test]
fn the_plan_records_the_stream_each_default_resolved_to() {
    let app = App::planned(selected_with_french(), "format:137", &["fr.4"], Some(".en"));
    assert_eq!(
        app.identities(JOB),
        [
            Some("youtube:itag=137".to_owned()),
            Some("youtube:itag=140;track=ko.2".to_owned()),
            Some("youtube:itag=140;track=fr.4".to_owned()),
            Some("subtitle:.en".to_owned()),
        ]
    );
    let audio_only = App::queued(selected(), "audio-only", &[]);
    assert_eq!(
        audio_only.identities(JOB),
        [Some("youtube:itag=140;track=ko.2".to_owned())]
    );
    // The language's own download keeps the stream that was chosen with the video.
    app.fixture.world().cuts.insert(FRENCH.into(), 50_000);
    app.run(JOB, 10);
    assert_eq!(
        app.identities(DUB_JOB),
        [Some("youtube:itag=140;track=fr.4".to_owned())]
    );
}

#[test]
fn the_same_stream_resumes_where_it_stopped_under_a_fresh_link() {
    for (status, modified) in [(403, None), (410, Some("Sat, 26 Dec 2026 10:00:00 GMT"))] {
        let app = App::queued(selected(), "format:137", &[]);
        app.fixture.world().modified = modified.map(str::to_owned);
        app.expire_mid_download(ORIGINAL, status, selected());
        assert_eq!(app.row(JOB).state, DownloadState::Completed, "{status}");
        // Cut, refused, resumed.
        assert_eq!(app.fixture.requests_for(ORIGINAL), [0, 50_000, 50_000]);
        assert_eq!(app.fixture.requests_for(VIDEO), [0]);
        assert_eq!(app.file("video"), app.body(VIDEO));
        assert_eq!(app.file("audio"), app.body(ORIGINAL));
    }
}

#[test]
fn changed_or_missing_validators_restart_only_that_file() {
    // Whether the server used a modification date, and what changes once the links expire.
    type Change = (Option<&'static str>, fn(&mut World));
    let changes: [Change; 3] = [
        (None, |world| {
            world.revisions.insert(ORIGINAL.into(), 1);
        }),
        (Some("Sat, 26 Dec 2026 10:00:00 GMT"), |world| {
            world.revisions.insert(ORIGINAL.into(), 1);
            world.modified = Some("Sun, 27 Dec 2026 10:00:00 GMT".into());
        }),
        (None, |world| {
            world.revisions.insert(ORIGINAL.into(), 1);
            world.no_validators = true;
        }),
    ];
    for status in [403, 410] {
        for (modified, change) in changes {
            let app = App::queued(selected(), "format:137", &[]);
            app.fixture.world().modified = modified.map(str::to_owned);
            app.fixture.world().cuts.insert(ORIGINAL.into(), 50_000);
            app.run(JOB, 10);
            app.fixture.expire(status);
            change(&mut app.fixture.world());
            app.run(JOB, LATER);
            assert_eq!(app.row(JOB).state, DownloadState::Completed, "{status}");
            assert_eq!(app.fixture.requests_for(ORIGINAL).last(), Some(&0));
            assert_eq!(app.file("audio"), app.body(ORIGINAL));
            assert_eq!(app.fixture.requests_for(VIDEO), [0]);
        }
    }
}

#[test]
fn a_refused_substitute_keeps_the_saved_video_and_the_partial_bytes() {
    for status in [403, 410] {
        let app = App::queued(selected(), "format:137", &[]);
        app.expire_mid_download(
            ORIGINAL,
            status,
            vec![video(VIDEO), audio("139", "ko.2", true, 128)],
        );
        app.assert_choose_again(JOB, GONE);
        assert_eq!(app.saved("video.mp4"), app.body(VIDEO));
        assert_eq!(
            app.saved(".audio.m4a.partial"),
            app.body(ORIGINAL)[..50_000]
        );
        assert_eq!(app.fixture.requests_for(ORIGINAL), [0, 50_000]);
        // Asking again by hand changes nothing: it is the same plan.
        let control =
            crate::FfiDownloadControlService::open(app.database().to_string_lossy().into_owned())
                .unwrap();
        assert!(control.retry(JOB.into()).updated);
        app.run(JOB, LATER * 2);
        app.assert_choose_again(JOB, GONE);
        app.assert_no_request(&["139"]);
        assert_eq!(app.fixture.requests_for(VIDEO), [0]);
        // Adding the video again says to remove this first; after that it is a new choice.
        let refused = control.enqueue(JOB.into()).error.expect("refused").message;
        assert_eq!(
            refused,
            crate::ffi_download_control::ENQUEUE_NEEDS_NEW_CHOICE
        );
    }
}

#[test]
fn another_rendition_of_the_same_itag_is_another_stream() {
    let app = App::queued(selected(), "format:137", &[]);
    let mut compressed = selected();
    compressed[1].drc = true;
    app.expire_mid_download(ORIGINAL, 403, compressed);
    app.assert_choose_again(JOB, GONE);
    assert_eq!(app.fixture.requests_for(ORIGINAL), [0, 50_000]);

    let parsed = parse_stream(&serde_json::json!({
        "itag": 140, "url": "https://media.example/a", "isDrc": true,
        "mimeType": "audio/mp4; codecs=\"mp4a.40.2\""
    }))
    .unwrap()
    .unwrap();
    assert!(parsed.drc);
}

#[test]
fn completed_languages_stay_when_another_one_is_gone() {
    let job = "audio:es:es.1@job";
    for status in [403, 410] {
        let mut offered = selected_with_french();
        offered.push(audio(SPANISH, "es.1", false, 128));
        let app = App::queued(offered, "format:137", &["fr.4", "es.1"]);
        app.fixture.world().cuts.insert(SPANISH.into(), 50_000);
        app.run(JOB, 10);
        assert_eq!(app.row(JOB).state, DownloadState::Completed);
        app.fixture.expire(status);
        let mut now = selected_with_french();
        now.push(audio("139@fr.4", "es.1", false, 128));
        app.fixture.offer(now);
        app.run(job, LATER);
        app.assert_choose_again(job, "The source no longer offers this audio language");
        app.assert_no_request(&["139@fr.4"]);
        assert_eq!(app.file(DUB_ASSET), app.body(FRENCH));
        assert_eq!(app.fixture.requests_for(FRENCH), [0]);
        app.assert_video_untouched();
    }
}

/// A language added to a saved video later is its own download, planned on its own.
#[test]
fn a_language_added_later_keeps_its_stream_across_an_expiry() {
    for (status, replaced) in [(403, false), (410, false), (403, true), (410, true)] {
        let app = App::queued(selected(), "format:137", &[]);
        app.run(JOB, 10);
        app.fixture.offer(selected_with_french());
        app.fixture.world().sizes.insert(FRENCH.into(), 120_000);
        let source = app.fixture.source();
        let media = futures::executor::block_on(source.resolve(PAGE)).unwrap();
        let mut asset =
            futures::executor::block_on(source.plan_extra_audio_language(&media, "fr.4", "m4a"))
                .unwrap();
        into_job_directory(&mut asset);
        let mut plan = app.work_of_video();
        plan.quality.choice_id = "audio-language-add".into();
        plan.assets = vec![asset];
        DurableDownloadWorkStore::open(app.database())
            .unwrap()
            .enqueue_if_absent(&DurableDownloadWorkItem {
                job_id: DUB_JOB.into(),
                plan,
                created_at_epoch_ms: 2,
            })
            .unwrap();
        app.fixture.world().cuts.insert(FRENCH.into(), 50_000);
        app.run(DUB_JOB, 20);
        app.fixture.expire(status);
        if replaced {
            let mut now = selected();
            now.push(audio("139@fr.4", "fr.4", false, 128));
            app.fixture.offer(now);
        }
        app.run(DUB_JOB, LATER);
        if replaced {
            app.assert_choose_again(DUB_JOB, "The source no longer offers this audio language");
            app.assert_no_request(&["139@fr.4"]);
        } else {
            assert_eq!(app.row(DUB_JOB).state, DownloadState::Completed);
            assert_eq!(app.fixture.requests_for(FRENCH), [0, 50_000, 50_000]);
            assert_eq!(app.file(DUB_ASSET), app.body(FRENCH));
        }
        app.assert_video_untouched();
    }
}

#[test]
fn subtitles_are_found_again_by_their_track() {
    for (status, offered) in [(403, true), (410, false)] {
        let app = App::planned(selected(), "format:137", &[], Some(".en"));
        app.fixture.world().cuts.insert(ORIGINAL.into(), 50_000);
        app.run(JOB, 10);
        app.fixture.expire(status);
        app.fixture.world().subtitles = offered;
        app.run(JOB, LATER);
        if offered {
            assert_eq!(app.row(JOB).state, DownloadState::Completed);
            assert_eq!(app.file("subtitle:en:.en"), app.body(SUBTITLE));
        } else {
            app.assert_choose_again(JOB, "The source no longer offers these subtitles");
        }
    }
}

#[test]
fn an_old_plan_without_identities_downloads_as_before_until_a_link_expires() {
    let app = App::queued(selected_with_french(), "format:137", &["fr.4"]);
    app.forget_identities(JOB);
    app.run(JOB, 10);
    assert_eq!(app.row(JOB).state, DownloadState::Completed);
    assert_eq!(app.file(DUB_ASSET), app.body(FRENCH));
}

#[test]
fn an_old_plan_refreshes_the_video_its_quality_choice_names() {
    for status in [403, 410] {
        let app = App::queued(selected(), "format:137", &[]);
        app.fixture.world().cuts.insert(VIDEO.into(), 50_000);
        app.run(JOB, 10);
        app.forget_identities(JOB);
        app.fixture.expire(status);
        app.run(JOB, LATER);
        // The video is found again by `format:137`; which audio format was meant is unknown.
        app.assert_choose_again(JOB, "This download needs its format chosen again");
        assert_eq!(app.fixture.requests_for(VIDEO), [0, 50_000]);
        assert_eq!(app.saved(".video.mp4.partial"), app.body(VIDEO)[..50_000]);
    }
}

#[test]
fn an_old_plan_with_its_audio_saved_still_finishes_its_video() {
    for status in [403, 410] {
        let app = App::queued(selected(), "format:137", &[]);
        // Transfers run in plan order, so put the audio first to have it saved.
        let mut work = app.work(JOB);
        work.plan.assets.reverse();
        DurableDownloadWorkStore::open(app.database())
            .unwrap()
            .save(&work)
            .unwrap();
        app.fixture.world().cuts.insert(VIDEO.into(), 50_000);
        app.run(JOB, 10);
        app.forget_identities(JOB);
        app.fixture.expire(status);
        app.run(JOB, LATER);
        assert_eq!(app.row(JOB).state, DownloadState::Completed, "{status}");
        assert_eq!(app.fixture.requests_for(ORIGINAL), [0]);
        assert_eq!(app.fixture.requests_for(VIDEO), [0, 50_000, 50_000]);
        assert_eq!(app.file("video"), app.body(VIDEO));
        assert_eq!(app.file("audio"), app.body(ORIGINAL));
    }
}

#[test]
fn an_old_plan_for_audio_alone_asks_for_a_new_choice() {
    for status in [403, 410] {
        let app = App::queued(selected(), "audio-only", &[]);
        app.fixture.world().cuts.insert(ORIGINAL.into(), 50_000);
        app.run(JOB, 10);
        app.forget_identities(JOB);
        app.fixture.expire(status);
        app.run(JOB, LATER);
        app.assert_choose_again(JOB, "This download needs its format chosen again");
        assert_eq!(app.fixture.requests_for(ORIGINAL), [0, 50_000]);
    }
}

#[test]
fn an_old_language_download_asks_for_a_new_choice() {
    let app = App::queued(selected_with_french(), "format:137", &["fr.4"]);
    app.fixture.world().cuts.insert(FRENCH.into(), 50_000);
    app.run(JOB, 10);
    app.forget_identities(DUB_JOB);
    app.fixture.expire(410);
    app.run(DUB_JOB, LATER);
    app.assert_choose_again(DUB_JOB, "This audio language needs to be chosen again");
    assert_eq!(app.fixture.requests_for(FRENCH), [0, 50_000]);
    app.assert_video_untouched();
}

/// The adapter as a repair asks it: the video of this test has a name of its own in the
/// Library, so it is resolved by its page.
struct ByPage(YouTubeSource);

impl MediaSource for ByPage {
    fn id(&self) -> &'static str {
        self.0.id()
    }

    fn can_handle(&self, url: &str) -> bool {
        self.0.can_handle(url)
    }

    fn resolve<'a>(&'a self, _url: &'a str) -> crate::SourceFuture<'a, MediaInfo> {
        self.0.resolve(PAGE)
    }

    fn choices<'a>(&'a self, media: &'a MediaInfo) -> crate::SourceFuture<'a, Vec<QualityChoice>> {
        self.0.choices(media)
    }

    fn download_plan<'a>(
        &'a self,
        media: &'a MediaInfo,
        choice_id: &'a str,
    ) -> crate::SourceFuture<'a, DownloadPlan> {
        self.0.download_plan(media, choice_id)
    }

    fn plan_extra_audio_language<'a>(
        &'a self,
        media: &'a MediaInfo,
        track_id: &'a str,
        original_container: &'a str,
    ) -> crate::SourceFuture<'a, DownloadPlanAsset> {
        self.0
            .plan_extra_audio_language(media, track_id, original_container)
    }
}

/// A repair names the damaged file it may replace and the stream it was planned from. Both
/// have to survive a link that expires part-way, and an explicit retry.
#[test]
fn a_repair_keeps_its_stream_and_its_authorization_across_an_expiry() {
    #[derive(Debug, Clone, Copy, PartialEq)]
    enum Then {
        SameStream,
        ChangedBytes,
        OtherStream,
    }
    for status in [403, 410] {
        for then in [Then::SameStream, Then::ChangedBytes, Then::OtherStream] {
            let case = format!("{status} {then:?}");
            let app = App::queued(selected_with_french(), "format:137", &["fr.4"]);
            app.run(JOB, 10);
            let root = app.directory.path();
            let french = root.join("items").join(JOB).join("audio/fr.4.m4a");
            std::fs::write(&french, b"damaged").unwrap();
            let source: Arc<dyn MediaSource> = Arc::new(ByPage(app.fixture.source()));
            let queued = crate::audio_language_add::repair_audio_language(
                &app.library(),
                &app.database(),
                root,
                JOB,
                "fr.4",
                |_| Ok(source),
            );
            assert_eq!(queued.unwrap().as_deref(), Some(DUB_JOB));
            let identity = vec![Some("youtube:itag=140;track=fr.4".to_owned())];
            assert_eq!(app.identities(DUB_JOB), identity);
            let authorization = app.work(DUB_JOB).plan.quality.choice_id;
            assert!(authorization.starts_with("audio-language-repair:7:"));

            app.fixture.world().cuts.insert(FRENCH.into(), 50_000);
            app.run(DUB_JOB, 20);
            assert_eq!(app.row(DUB_JOB).state, DownloadState::RetryWait, "{case}");
            app.fixture.expire(status);
            match then {
                Then::SameStream => {}
                Then::ChangedBytes => {
                    app.fixture.world().revisions.insert(FRENCH.into(), 1);
                }
                Then::OtherStream => {
                    let mut now = selected();
                    now.push(audio("139@fr.4", "fr.4", false, 128));
                    app.fixture.offer(now);
                }
            }
            app.run(DUB_JOB, LATER);

            let partial = french.with_file_name(".fr.4.m4a.partial");
            if then == Then::OtherStream {
                let gone = "The source no longer offers this audio language";
                app.assert_choose_again(DUB_JOB, gone);
                assert_eq!(std::fs::read(&french).unwrap(), b"damaged");
                assert_eq!(std::fs::read(&partial).unwrap(), app.body(FRENCH)[..50_000]);
                let control = crate::FfiDownloadControlService::open(
                    app.database().to_string_lossy().into_owned(),
                )
                .unwrap();
                assert!(control.retry(DUB_JOB.into()).updated);
                assert_eq!(app.identities(DUB_JOB), identity);
                assert_eq!(app.work(DUB_JOB).plan.quality.choice_id, authorization);
                app.run(DUB_JOB, LATER * 2);
                app.assert_choose_again(DUB_JOB, gone);
                app.assert_no_request(&["139@fr.4"]);
                assert_eq!(std::fs::read(&french).unwrap(), b"damaged");
            } else {
                assert_eq!(app.row(DUB_JOB).state, DownloadState::Completed, "{case}");
                assert_eq!(app.file(DUB_ASSET), app.body(FRENCH), "{case}");
                // Saved, cut, refused; then resumed, or started over for other bytes.
                let requests = app.fixture.requests_for(FRENCH);
                if then == Then::SameStream {
                    assert_eq!(requests, [0, 0, 50_000, 50_000], "{case}");
                } else {
                    assert_eq!(requests, [0, 0, 50_000, 50_000, 0], "{case}");
                }
                let item = app.library().get(JOB).unwrap().unwrap();
                let saved = item
                    .assets
                    .iter()
                    .find(|a| a.asset_id == DUB_ASSET)
                    .unwrap();
                assert_eq!(
                    saved.sha256,
                    Some(crate::download::file_digest(&french).unwrap())
                );
                assert!(!partial.exists(), "{case}");
                assert!(app.library().staged_job_ids().unwrap().is_empty(), "{case}");
            }
            app.assert_video_untouched();
        }
    }
}

fn choose_first(app: &App) -> String {
    let fixture = app.fixture.clone();
    let choices = crate::download_choices(&app.library(), app.directory.path(), JOB, move |_| {
        Ok(Arc::new(fixture.source()) as Arc<dyn MediaSource>)
    })
    .unwrap();
    let piece = &choices.missing[0];
    let option = piece.options[0].option_id.clone();
    let fixture = app.fixture.clone();
    let written = crate::choose_download_again(
        &app.library(),
        app.directory.path(),
        JOB,
        choices.revision.as_deref().unwrap(),
        &[crate::FfiStreamSelection {
            piece_id: piece.piece_id.clone(),
            option_id: option.clone(),
        }],
        move |_| Ok(Arc::new(fixture.source()) as Arc<dyn MediaSource>),
    )
    .unwrap();
    assert!(written);
    option
}

/// The stream the adapter offers for a new choice is one it finds again after another expiry.
#[test]
fn an_original_chosen_again_is_downloaded_and_survives_another_expiry() {
    let app = App::queued(selected(), "format:137", &[]);
    app.expire_mid_download(
        ORIGINAL,
        403,
        vec![video(VIDEO), audio("139", "ko.2", true, 48)],
    );
    assert_eq!(app.row(JOB).state, DownloadState::Failed);

    assert_eq!(choose_first(&app), "youtube:itag=139;track=ko.2");
    app.fixture.expire(410);
    app.run(JOB, LATER * 2);

    assert_eq!(app.row(JOB).state, DownloadState::Completed);
    assert_eq!(app.file("audio"), app.body("139"));
    assert_eq!(app.file("video"), app.body(VIDEO));
    assert_eq!(app.fixture.requests_for(VIDEO), [0]);
}

#[test]
fn an_old_audio_only_plan_can_be_chosen_again() {
    let app = App::queued(selected(), AUDIO_ONLY_CHOICE_ID, &[]);
    app.forget_identities(JOB);
    app.fixture.expire(403);
    app.run(JOB, 10);
    assert_eq!(app.row(JOB).state, DownloadState::Failed);

    assert_eq!(choose_first(&app), "youtube:itag=140;track=ko.2");
    app.run(JOB, LATER);

    assert_eq!(app.row(JOB).state, DownloadState::Completed);
    assert_eq!(app.file("audio"), app.body(ORIGINAL));
}
