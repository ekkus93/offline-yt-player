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

/// One stream the source offers: its name on the server, and how YouTube describes it.
#[derive(Debug, Clone)]
struct Offered {
    name: &'static str,
    /// Audio language track id and whether the source calls it the original.
    track: Option<(&'static str, bool)>,
    video: bool,
    bitrate: u64,
}

fn video(name: &'static str) -> Offered {
    Offered {
        name,
        track: None,
        video: true,
        bitrate: 1_000,
    }
}

fn audio(name: &'static str, track: &'static str, original: bool, bitrate: u64) -> Offered {
    Offered {
        name,
        track: Some((track, original)),
        video: false,
        bitrate,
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
            })
            .collect();
        YouTubeSource {
            extraction: Some(ExtractedYouTubeMedia {
                title: "Film".into(),
                duration_ms: Some(1_000),
                thumbnail_url: None,
                streams,
                subtitles: Vec::new(),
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
        let etag = (!world.no_validators)
            .then(|| format!("ETag: \"{name}-{revision}\"\r\n"))
            .unwrap_or_default();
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
        let fixture = Fixture::start(offered);
        {
            let mut world = fixture.world();
            for offered in world.offered.clone() {
                let size = if offered.video { 300_000 } else { 120_000 };
                world.sizes.insert(offered.name.into(), size);
            }
            // Every stream a later answer can name, at the size of its kind.
            for name in [
                "136", "139", "141", "139@fr.4", "141@fr.4", "140@ko.2", "140@es.1",
            ] {
                let size = if name == "136" { 300_000 } else { 120_000 };
                world.sizes.entry(name.into()).or_insert(size);
            }
        }
        let source = fixture.source();
        let media = futures::executor::block_on(source.resolve(PAGE)).unwrap();
        let languages: Vec<String> = languages.iter().map(|&id| id.to_owned()).collect();
        let plan = futures::executor::block_on(
            source.download_plan_with_audio_tracks(&media, choice, None, None, &languages),
        )
        .unwrap();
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
#[ignore = "reproduces R5: the current code substitutes another stream"]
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
#[ignore = "reproduces R5: the current code substitutes another stream"]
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
#[ignore = "reproduces R5: the current code substitutes another stream"]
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
#[ignore = "reproduces R5: the current code substitutes another stream"]
fn a_missing_language_format_is_not_replaced_by_another_one() {
    for status in [403, 410] {
        let app = App::queued(selected_with_french(), "format:137", &["fr.4"]);
        let mut now = selected();
        now.push(audio("139@fr.4", "fr.4", false, 128));
        app.expire_mid_language(status, now);
        app.assert_no_request(&["139@fr.4"]);
        assert_eq!(app.row(DUB_JOB).state, DownloadState::Failed, "{status}");
        app.assert_video_untouched();
    }
}

#[test]
#[ignore = "reproduces R5: the current code substitutes another stream"]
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
#[ignore = "reproduces R5: the current code substitutes another stream"]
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
