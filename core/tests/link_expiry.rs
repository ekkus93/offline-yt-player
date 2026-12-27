//! Retries after a source's signed media links have expired. A loopback server serves media
//! under tokenized paths and refuses old tokens once the test expires them; resolving the
//! fixture source again hands out the current token.

use offline_yt_core::{
    AudioFormat, AudioTrackIdentity, AudioTrackLabel, Compatibility, CoreError, DownloadPlan,
    DownloadPlanAsset, DownloadPolicy, DownloadState, DownloadWorkItem, DownloadWorker,
    DurableDownloadSnapshot, DurableDownloadWorkItem, DurableDownloadWorkStore, ErrorKind,
    FfiDownloadControlService, FfiLibraryRemoveService, LibraryStore, MediaFormat, MediaInfo,
    MediaKind, MediaSource, QualityChoice, SourceFuture, SourceIdentity, StreamRole,
    SubtitleFormat, SubtitleTrack,
};
#[cfg(feature = "fixture-sources")]
use sha2::Digest;
use std::collections::{HashMap, HashSet, VecDeque};
use std::io::{Read, Write};
use std::net::{TcpListener, TcpStream};
use std::path::{Path, PathBuf};
use std::sync::atomic::AtomicBool;
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::{Duration, Instant};

const JOB: &str = "job";
const DUB_JOB: &str = "audio:fr:fr.4@job";
const VIDEO: &str = "video";
const AUDIO: &str = "audio";
const DUB: &str = "audio:fr:fr.4";
const SUBS: &str = "subtitle:en:.en";
const ART: &str = "thumbnail";

type Hook = Box<dyn FnOnce() + Send>;

/// What happens to the next accepted request for a file.
enum Once {
    /// Declare the whole body, send this many bytes and close.
    Cut(usize),
    Status(u16),
    /// Send this many bytes, run the hook, then keep trickling so the client can stop.
    Then(usize, Hook),
}

#[derive(Default)]
struct World {
    generation: u32,
    /// Every accepted request also expires the token it used.
    expire_after_each: bool,
    /// Every request is refused with this status, whatever its token.
    refuse: HashMap<String, u16>,
    expired_status: u16,
    once: HashMap<String, VecDeque<Once>>,
    /// `(path, range start)` of every request.
    requests: Vec<(String, u64)>,
    sizes: HashMap<String, usize>,
    /// The bytes a file holds now; changing it changes the entity tag too.
    version: HashMap<String, u8>,
    no_validators: bool,
    // Source behavior.
    resolves: u32,
    resolve_failures: VecDeque<CoreError>,
    on_resolve: VecDeque<Hook>,
    removed: HashSet<String>,
    media_id: String,
    larger_original_listed_first: bool,
    asked_audio_format: Option<String>,
    /// A second plan names the thumbnail too, under the current token.
    replans_thumbnail: bool,
}

impl World {
    fn body(&self, name: &str) -> Vec<u8> {
        let version = self.version.get(name).copied().unwrap_or(0);
        let mut body: Vec<u8> = (0..self.sizes[name])
            .map(|i| (i % 251) as u8 ^ (name.len() as u8) ^ version.wrapping_mul(97))
            .collect();
        if name == SUBS {
            body[..6].copy_from_slice(b"WEBVTT");
        }
        body
    }
}

#[derive(Clone)]
struct Fixture {
    address: String,
    world: Arc<Mutex<World>>,
}

impl Fixture {
    fn start() -> Self {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let address = format!("http://{}", listener.local_addr().unwrap());
        let world = Arc::new(Mutex::new(World {
            generation: 1,
            expired_status: 403,
            media_id: "film".into(),
            sizes: [
                (VIDEO, 300_000),
                (AUDIO, 120_000),
                (DUB, 90_000),
                (SUBS, 500),
                (ART, 700),
            ]
            .map(|(name, size)| (name.to_owned(), size))
            .into(),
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

    fn expire(&self) {
        self.world().generation += 1;
    }

    fn once(&self, name: &str, behavior: Once) {
        self.world()
            .once
            .entry(name.into())
            .or_default()
            .push_back(behavior);
    }

    fn requests_for(&self, name: &str) -> Vec<u64> {
        self.world()
            .requests
            .iter()
            .filter(|(path, _)| path.ends_with(&format!("/{name}")))
            .map(|(_, start)| *start)
            .collect()
    }

    fn resolves(&self) -> u32 {
        self.world().resolves
    }

    fn link(&self, name: &str) -> String {
        format!("{}/{}/{name}", self.address, self.world().generation)
    }

    fn watch(&self) -> String {
        format!("{}/watch", self.address)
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
    let path = head
        .split_whitespace()
        .nth(1)
        .unwrap_or_default()
        .to_owned();
    let range = head
        .lines()
        .find_map(|line| line.strip_prefix("range: bytes="))
        .and_then(|value| value.trim().split_once('-'))
        .map(|(a, b)| (a.parse::<usize>().unwrap(), b.parse::<usize>().ok()));
    let mut parts = path.trim_start_matches('/').splitn(2, '/');
    let token: u32 = parts.next().unwrap().parse().unwrap();
    let name = parts.next().unwrap().to_owned();

    let (body, etag, once) = {
        let mut world = world.lock().unwrap();
        world
            .requests
            .push((path.clone(), range.map_or(0, |r| r.0 as u64)));
        let refused = world.refuse.get(&name).copied();
        let status = refused.or((token < world.generation).then_some(world.expired_status));
        if let Some(status) = status {
            let _ = write!(
                stream,
                "HTTP/1.1 {status} No\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
            );
            return;
        }
        if world.expire_after_each {
            world.generation += 1;
        }
        let etag = (!world.no_validators).then(|| {
            format!(
                "ETag: \"{name}-{}\"\r\n",
                world.version.get(&name).copied().unwrap_or(0)
            )
        });
        let once = world.once.get_mut(&name).and_then(VecDeque::pop_front);
        (world.body(&name), etag.unwrap_or_default(), once)
    };

    if let Some(Once::Status(status)) = once {
        let _ = write!(
            stream,
            "HTTP/1.1 {status} No\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
        );
        return;
    }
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
    match once {
        Some(Once::Cut(sent)) => {
            let _ = stream.write_all(&slice[..sent.min(slice.len())]);
        }
        Some(Once::Then(sent, hook)) => {
            let _ = stream.write_all(&slice[..sent]);
            hook();
            for byte in &slice[sent..sent + 20] {
                thread::sleep(Duration::from_millis(100));
                if stream.write_all(std::slice::from_ref(byte)).is_err() {
                    return;
                }
            }
        }
        _ => {
            let _ = stream.write_all(slice);
        }
    }
}

/// A source of one video with separate original audio, a French dub and English subtitles.
struct Source {
    fixture: Fixture,
}

fn track(id: &str, original: bool) -> Option<AudioTrackIdentity> {
    Some(AudioTrackIdentity {
        track_id: id.into(),
        display_name: id.into(),
        is_original: original,
    })
}

impl Source {
    fn audio_format(&self, id: &str, language: &str, name: &str, original: bool) -> MediaFormat {
        MediaFormat {
            format_id: id.into(),
            container: "m4a".into(),
            mime_type: Some("audio/mp4".into()),
            role: StreamRole::AudioOnly,
            bitrate_bps: None,
            content_length: Some(self.fixture.world().sizes[name] as u64),
            video: None,
            audio: Some(AudioFormat {
                codec: "aac".into(),
                bitrate_bps: None,
                channels: Some(2),
                language: Some(language.into()),
                track: track(if original { "ko.2" } else { "fr.4" }, original),
            }),
            compatible_direct_play: true,
        }
    }

    fn asset(&self, id: &str) -> DownloadPlanAsset {
        let (kind, extension, mime) = match id {
            VIDEO => (MediaKind::Video, "mp4", "video/mp4"),
            SUBS => (MediaKind::Subtitle, "vtt", "text/vtt"),
            ART => (MediaKind::Thumbnail, "jpg", "image/jpeg"),
            _ => (MediaKind::Audio, "m4a", "audio/mp4"),
        };
        let label = |language: &str, track_id: &str| AudioTrackLabel {
            language: language.into(),
            track_id: track_id.into(),
            display_name: track_id.into(),
            auto_generated: false,
        };
        let size = self.fixture.world().sizes[id] as u64;
        DownloadPlanAsset {
            stream_identity: Some(format!("expiry-fixture:{id}")),
            asset_id: id.into(),
            kind,
            url: self.fixture.link(id),
            relative_path: format!("items/{JOB}/{}.{extension}", id.replace(':', "-")),
            expected_bytes: (id != SUBS && id != ART).then_some(size),
            expected_sha256: None,
            mime_type: Some(mime.into()),
            audio_label: match id {
                AUDIO => Some(label("ko", "ko.2")),
                DUB => Some(label("fr", "fr.4")),
                _ => None,
            },
        }
    }

    fn offered(&self, id: &str) -> Result<DownloadPlanAsset, CoreError> {
        if self.fixture.world().removed.contains(id) {
            return Err(CoreError::new(
                ErrorKind::NoCompatibleFormat,
                "not offered",
                false,
            ));
        }
        Ok(self.asset(id))
    }

    fn plan(&self, ids: &[&str]) -> Result<DownloadPlan, CoreError> {
        let media_id = self.fixture.world().media_id.clone();
        Ok(DownloadPlan {
            source: identity(&self.fixture, &media_id),
            title: "Film".into(),
            duration_ms: Some(1_000),
            quality: quality(),
            assets: ids
                .iter()
                .map(|id| self.offered(id))
                .collect::<Result<_, _>>()?,
        })
    }
}

fn identity(fixture: &Fixture, media_id: &str) -> SourceIdentity {
    SourceIdentity {
        provider: "expiry-fixture".into(),
        media_id: media_id.into(),
        canonical_url: Some(fixture.watch()),
    }
}

fn quality() -> QualityChoice {
    QualityChoice {
        choice_id: "720p".into(),
        label: "720p".into(),
        estimated_bytes: None,
        video_height: Some(720),
        audio_only: false,
        compatibility: Compatibility::Preferred,
    }
}

impl MediaSource for Source {
    fn id(&self) -> &'static str {
        "expiry-fixture"
    }

    fn can_handle(&self, url: &str) -> bool {
        url == self.fixture.watch()
    }

    fn resolve<'a>(&'a self, _url: &'a str) -> SourceFuture<'a, MediaInfo> {
        Box::pin(async move {
            let (hook, failure) = {
                let mut world = self.fixture.world();
                world.resolves += 1;
                (
                    world.on_resolve.pop_front(),
                    world.resolve_failures.pop_front(),
                )
            };
            if let Some(hook) = hook {
                hook();
            }
            if let Some(error) = failure {
                return Err(error);
            }
            let removed = self.fixture.world().removed.clone();
            let mut formats = vec![self.audio_format("140", "ko", AUDIO, true)];
            if self.fixture.world().larger_original_listed_first {
                let mut other = formats[0].clone();
                other.format_id = "141".into();
                other.content_length = other.content_length.map(|bytes| bytes * 2);
                formats.insert(0, other);
            }
            if !removed.contains(DUB) {
                formats.push(self.audio_format("140@fr.4", "fr", DUB, false));
            }
            let media_id = self.fixture.world().media_id.clone();
            Ok(MediaInfo {
                source: identity(&self.fixture, &media_id),
                title: "Film".into(),
                duration_ms: Some(1_000),
                thumbnail_url: None,
                formats,
                subtitles: (!removed.contains(SUBS))
                    .then(|| SubtitleTrack {
                        track_id: ".en".into(),
                        format: SubtitleFormat {
                            language: "en".into(),
                            label: None,
                            format: "vtt".into(),
                            auto_generated: false,
                        },
                        estimated_bytes: None,
                    })
                    .into_iter()
                    .collect(),
            })
        })
    }

    fn choices<'a>(&'a self, _media: &'a MediaInfo) -> SourceFuture<'a, Vec<QualityChoice>> {
        Box::pin(async { Ok(vec![quality()]) })
    }

    fn download_plan<'a>(
        &'a self,
        _media: &'a MediaInfo,
        _choice_id: &'a str,
    ) -> SourceFuture<'a, DownloadPlan> {
        Box::pin(async move { self.plan(&[VIDEO, AUDIO]) })
    }

    fn download_plan_with_audio_tracks<'a>(
        &'a self,
        _media: &'a MediaInfo,
        _choice_id: &'a str,
        subtitle_track_id: Option<&'a str>,
        audio_format_id: Option<&'a str>,
        extra_audio_track_ids: &'a [String],
    ) -> SourceFuture<'a, DownloadPlan> {
        Box::pin(async move {
            self.fixture.world().asked_audio_format = audio_format_id.map(str::to_owned);
            let mut ids = vec![VIDEO, AUDIO];
            if !extra_audio_track_ids.is_empty() {
                ids.push(DUB);
            }
            if subtitle_track_id.is_some() {
                ids.push(SUBS);
            }
            if self.fixture.world().replans_thumbnail {
                ids.push(ART);
            }
            self.plan(&ids)
        })
    }

    fn plan_subtitle<'a>(
        &'a self,
        _media: &'a MediaInfo,
        _track_id: &'a str,
    ) -> SourceFuture<'a, DownloadPlanAsset> {
        Box::pin(async move { self.offered(SUBS) })
    }

    fn plan_extra_audio_language<'a>(
        &'a self,
        _media: &'a MediaInfo,
        _track_id: &'a str,
        _original_container: &'a str,
    ) -> SourceFuture<'a, DownloadPlanAsset> {
        Box::pin(async move { self.offered(DUB) })
    }
}

/// One library directory and database; every helper opens them afresh, as a new process does.
struct App {
    directory: tempfile::TempDir,
    fixture: Fixture,
    max_attempts: u32,
}

impl App {
    /// A queued download of the given assets, planned with the links of the moment.
    fn queued(max_attempts: u32, ids: &[&str]) -> Self {
        let app = Self {
            directory: tempfile::tempdir().unwrap(),
            fixture: Fixture::start(),
            max_attempts,
        };
        app.enqueue(ids);
        app
    }

    fn enqueue(&self, ids: &[&str]) {
        self.enqueue_job(JOB, ids);
    }

    fn enqueue_job(&self, job: &str, ids: &[&str]) {
        let source = Source {
            fixture: self.fixture.clone(),
        };
        let work = DurableDownloadWorkItem {
            job_id: job.into(),
            plan: source.plan(ids).unwrap(),
            created_at_epoch_ms: 1,
        };
        self.library();
        assert!(
            DurableDownloadWorkStore::open(self.database())
                .unwrap()
                .enqueue_if_absent(&work)
                .unwrap()
        );
    }

    fn root(&self) -> PathBuf {
        self.directory.path().to_path_buf()
    }

    fn database(&self) -> PathBuf {
        self.directory.path().join("library.sqlite3")
    }

    fn library(&self) -> LibraryStore {
        LibraryStore::open(self.database()).unwrap()
    }

    fn control(&self) -> Arc<FfiDownloadControlService> {
        control(&self.database())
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
            max_attempts: self.max_attempts,
            ..DownloadPolicy::default()
        };
        let worker = DownloadWorker::new(self.library(), self.root(), policy, 1)
            .with_source_selector(move |_url| {
                Ok(Arc::new(Source {
                    fixture: fixture.clone(),
                }) as Arc<dyn MediaSource>)
            });
        worker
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

    fn row(&self, job: &str) -> Option<DurableDownloadSnapshot> {
        self.library()
            .load_download_snapshots()
            .unwrap()
            .into_iter()
            .find(|row| row.job_id == job)
    }

    fn state(&self, job: &str) -> DownloadState {
        self.row(job).expect("row").state
    }

    fn assert_completed(&self) {
        assert_eq!(
            self.state(JOB),
            DownloadState::Completed,
            "{:?}",
            self.row(JOB).unwrap().last_error
        );
    }

    fn assert_failed(&self, job: &str, kind: ErrorKind) -> CoreError {
        let row = self.row(job).expect("row");
        assert_eq!(row.state, DownloadState::Failed, "{:?}", row.last_error);
        let error = row.last_error.unwrap();
        assert_eq!(error.kind, kind, "{error:?}");
        assert!(!error.retryable, "{error:?}");
        error
    }

    fn assert_files(&self, ids: &[&str]) {
        let item = self.library().get(JOB).unwrap().expect("library item");
        for id in ids {
            let asset = item
                .assets
                .iter()
                .find(|asset| asset.asset_id == *id)
                .unwrap_or_else(|| panic!("asset {id}"));
            assert_eq!(
                std::fs::read(self.root().join(&asset.relative_path)).unwrap(),
                self.fixture.world().body(id),
                "bytes of {id}"
            );
        }
        let rows = self.library().load_download_snapshots().unwrap();
        assert_eq!(
            rows.iter().filter(|row| row.job_id == JOB).count(),
            1,
            "one row per job"
        );
    }
}

fn control(database: &Path) -> Arc<FfiDownloadControlService> {
    FfiDownloadControlService::open(database.to_string_lossy().into_owned()).unwrap()
}

/// Waits for another thread's writes to reach `path`.
fn wait_for_length(path: &Path, length: u64) {
    let deadline = Instant::now() + Duration::from_secs(30);
    while std::fs::metadata(path).map_or(0, |file| file.len()) < length {
        assert!(Instant::now() < deadline, "{path:?} never reached {length}");
        thread::yield_now();
    }
}

const ALL: &[&str] = &[VIDEO, AUDIO, DUB, SUBS];
const LATER: u64 = 1_000_000;

#[test]
fn manual_retry_after_expiry_resolves_again_and_resumes_the_verified_partial() {
    let app = App::queued(1, &[VIDEO, AUDIO]);
    app.fixture.once(VIDEO, Once::Cut(100_000));
    app.run(JOB, 10);
    assert_eq!(app.state(JOB), DownloadState::Failed);
    app.fixture.expire();

    assert!(app.control().retry(JOB.into()).updated);
    app.run(JOB, 20);

    app.assert_completed();
    app.assert_files(&[VIDEO, AUDIO]);
    assert_eq!(app.fixture.resolves(), 1);
    // The cut request, the refused one, and the resumed one.
    assert_eq!(app.fixture.requests_for(VIDEO), [0, 100_000, 100_000]);
}

#[test]
fn delayed_retry_after_expiry_resolves_again() {
    let app = App::queued(4, &[VIDEO, AUDIO]);
    app.fixture.once(VIDEO, Once::Status(503));
    app.run(JOB, 10);
    assert_eq!(app.state(JOB), DownloadState::RetryWait);
    app.fixture.expire();
    app.fixture.world().expired_status = 410;

    app.run(JOB, LATER);

    app.assert_completed();
    app.assert_files(&[VIDEO, AUDIO]);
    assert_eq!(app.fixture.resolves(), 1);
}

#[test]
fn paused_download_resumed_after_expiry_continues_where_it_stopped() {
    let app = App::queued(4, &[VIDEO, AUDIO]);
    let database = app.database();
    let partial = app.root().join("items/job/.video.mp4.partial");
    let written = partial.clone();
    app.fixture.once(
        VIDEO,
        Once::Then(
            150_000,
            Box::new(move || {
                // Sending is not receiving: pause only once the download holds these bytes.
                wait_for_length(&written, 150_000);
                assert!(control(&database).pause(JOB.into()).updated);
            }),
        ),
    );
    app.run(JOB, 10);
    assert_eq!(app.state(JOB), DownloadState::Paused);
    app.fixture.expire();

    let stopped_at = std::fs::metadata(&partial).unwrap().len();
    assert!(stopped_at >= 150_000);

    assert!(app.control().resume(JOB.into()).updated);
    app.run(JOB, 20);

    app.assert_completed();
    app.assert_files(&[VIDEO, AUDIO]);
    let video = app.fixture.requests_for(VIDEO);
    assert_eq!(video.last(), Some(&stopped_at), "{video:?}");
}

#[test]
fn completed_video_and_dub_are_not_downloaded_again() {
    // Transfers run video, audio, subtitles, then the dub.
    let app = App::queued(1, ALL);
    app.fixture.once(AUDIO, Once::Cut(50_000));
    app.run(JOB, 10);
    assert_eq!(app.state(JOB), DownloadState::Failed);
    app.fixture.expire();

    assert!(app.control().retry(JOB.into()).updated);
    app.run(JOB, 20);

    app.assert_completed();
    app.assert_files(ALL);
    assert_eq!(app.fixture.requests_for(VIDEO), [0], "video fetched once");
    assert_eq!(app.fixture.requests_for(DUB), [0]);
}

fn fail_video_part_way_then_retry(change: impl FnOnce(&mut World)) -> App {
    let app = App::queued(1, &[VIDEO, AUDIO]);
    app.fixture.once(VIDEO, Once::Cut(100_000));
    app.run(JOB, 10);
    app.fixture.expire();
    change(&mut app.fixture.world());
    assert!(app.control().retry(JOB.into()).updated);
    app.run(JOB, 20);
    app.assert_completed();
    app.assert_files(&[VIDEO, AUDIO]);
    app
}

#[test]
fn a_changed_entity_tag_restarts_that_file_from_zero() {
    let app = fail_video_part_way_then_retry(|world| {
        world.version.insert(VIDEO.into(), 1);
    });
    assert_eq!(app.fixture.requests_for(VIDEO).last(), Some(&0));
}

#[test]
fn a_changed_size_restarts_that_file_from_zero() {
    let app = fail_video_part_way_then_retry(|world| {
        world.sizes.insert(VIDEO.into(), 310_000);
    });
    assert_eq!(app.fixture.requests_for(VIDEO).last(), Some(&0));
    assert_eq!(app.row(JOB).unwrap().total_bytes, Some(430_000));
}

#[test]
fn without_validators_the_file_restarts_from_zero() {
    let app = App::queued(1, &[VIDEO, AUDIO]);
    app.fixture.world().no_validators = true;
    app.fixture.once(VIDEO, Once::Cut(100_000));
    app.run(JOB, 10);
    app.fixture.expire();
    assert!(app.control().retry(JOB.into()).updated);
    app.run(JOB, 20);
    app.assert_completed();
    app.assert_files(&[VIDEO, AUDIO]);
    assert_eq!(app.fixture.requests_for(VIDEO).last(), Some(&0));
}

#[test]
fn a_large_file_fetched_in_ranges_restarts_after_expiry() {
    let app = App::queued(1, &[VIDEO, AUDIO]);
    app.fixture
        .world()
        .sizes
        .insert(VIDEO.into(), 12 * 1024 * 1024);
    DurableDownloadWorkStore::open(app.database())
        .unwrap()
        .save(&DurableDownloadWorkItem {
            job_id: JOB.into(),
            plan: Source {
                fixture: app.fixture.clone(),
            }
            .plan(&[VIDEO, AUDIO])
            .unwrap(),
            created_at_epoch_ms: 1,
        })
        .unwrap();
    // The first 10 MiB range arrives, then the links expire before the second.
    app.fixture.world().expire_after_each = true;
    app.run(JOB, 10);
    let video = app.fixture.requests_for(VIDEO);
    // Refused mid-file, resolved again, and the new link expires the same way: bounded.
    app.assert_failed(JOB, ErrorKind::HttpStatus);
    assert!(video.len() <= 20, "{video:?}");
    assert_eq!(app.fixture.resolves(), 8);

    app.fixture.world().expire_after_each = false;
    assert!(app.control().retry(JOB.into()).updated);
    app.run(JOB, 20);
    app.assert_completed();
    app.assert_files(&[VIDEO, AUDIO]);
}

#[test]
fn a_video_format_that_is_no_longer_offered_is_a_final_failure() {
    let app = App::queued(4, ALL);
    app.fixture.expire();
    app.fixture.world().removed.insert(VIDEO.into());

    app.run(JOB, 10);

    let error = app.assert_failed(JOB, ErrorKind::SelectionUnavailable);
    assert!(error.message.contains("no longer offers"), "{error:?}");
    app.run(JOB, LATER);
    assert_eq!(app.fixture.resolves(), 1, "not retried by itself");
}

#[test]
fn a_missing_subtitle_fails_the_download_but_keeps_what_was_saved() {
    let app = App::queued(4, ALL);
    app.fixture.once(AUDIO, Once::Status(503));
    app.run(JOB, 10);
    app.fixture.expire();
    app.fixture.world().removed.insert(SUBS.into());

    app.run(JOB, LATER);

    app.assert_failed(JOB, ErrorKind::SelectionUnavailable);
    assert!(app.root().join("items/job/video.mp4").is_file());
}

#[test]
fn a_dub_that_is_no_longer_offered_does_not_fail_the_video() {
    let app = App::queued(4, ALL);
    app.fixture.expire();
    app.fixture.world().removed.insert(DUB.into());

    app.run(JOB, 10);

    app.assert_completed();
    app.assert_files(&[VIDEO, AUDIO, SUBS]);
    let error = app.assert_failed(DUB_JOB, ErrorKind::SelectionUnavailable);
    assert!(error.message.contains("no longer offers"), "{error:?}");
    assert!(app.fixture.requests_for(DUB).is_empty());
}

#[test]
fn a_fresh_link_that_is_refused_too_fails_after_one_resolve() {
    let app = App::queued(4, &[VIDEO, AUDIO]);
    app.fixture.world().refuse.insert(VIDEO.into(), 403);
    app.fixture.expire();

    app.run(JOB, 10);

    app.assert_failed(JOB, ErrorKind::HttpStatus);
    assert_eq!(app.fixture.resolves(), 1);
    assert_eq!(app.fixture.requests_for(VIDEO).len(), 2);
}

#[test]
fn a_status_other_than_403_or_410_does_not_resolve_again() {
    let app = App::queued(4, &[VIDEO, AUDIO]);
    app.fixture.world().refuse.insert(VIDEO.into(), 404);

    app.run(JOB, 10);

    app.assert_failed(JOB, ErrorKind::HttpStatus);
    assert_eq!(app.fixture.resolves(), 0);
}

#[test]
fn links_that_keep_expiring_stop_at_the_cap_across_attempts() {
    let app = App::queued(4, &[VIDEO, AUDIO]);
    app.fixture.world().expire_after_each = true;
    for _ in 0..20 {
        app.fixture.once(VIDEO, Once::Cut(10_000));
    }
    let mut now = 10;
    for _ in 0..20 {
        if app.row(JOB).unwrap().state == DownloadState::Failed {
            break;
        }
        app.run(JOB, now);
        now += LATER;
    }
    app.assert_failed(JOB, ErrorKind::HttpStatus);
    assert_eq!(app.fixture.resolves(), 8);
}

#[test]
fn a_resolve_that_cannot_reach_the_source_waits_and_retries() {
    let app = App::queued(4, &[VIDEO, AUDIO]);
    app.fixture.expire();
    app.fixture
        .world()
        .resolve_failures
        .push_back(CoreError::new(
            ErrorKind::NetworkUnavailable,
            "offline",
            true,
        ));

    app.run(JOB, 10);
    assert_eq!(app.state(JOB), DownloadState::RetryWait);
    app.run(JOB, LATER);

    app.assert_completed();
    assert_eq!(app.fixture.resolves(), 2);
}

#[test]
fn a_link_that_now_names_another_video_is_refused() {
    let app = App::queued(4, &[VIDEO, AUDIO]);
    app.fixture.expire();
    app.fixture.world().media_id = "another".into();

    app.run(JOB, 10);

    app.assert_failed(JOB, ErrorKind::SourceChanged);
    assert_eq!(app.fixture.requests_for(VIDEO).len(), 1);
}

#[test]
fn fresh_links_survive_a_restart_in_the_middle() {
    let app = App::queued(4, &[VIDEO, AUDIO]);
    app.fixture.expire();
    app.fixture.once(VIDEO, Once::Cut(100_000));
    app.run(JOB, 10);
    assert_eq!(app.state(JOB), DownloadState::RetryWait);
    assert_eq!(app.work(JOB).plan.assets[0].url, app.fixture.link(VIDEO));

    // Every helper reopens the database, so this is what a new process does.
    app.run(JOB, LATER);

    app.assert_completed();
    app.assert_files(&[VIDEO, AUDIO]);
    assert_eq!(app.fixture.resolves(), 1);
    assert_eq!(app.fixture.requests_for(VIDEO), [0, 0, 100_000]);
}

fn during_resolve(action: impl FnOnce(Arc<FfiDownloadControlService>) + Send + 'static) -> App {
    let app = App::queued(4, &[VIDEO, AUDIO]);
    app.fixture.expire();
    let database = app.database();
    app.fixture
        .world()
        .on_resolve
        .push_back(Box::new(move || action(control(&database))));
    app.run(JOB, 10);
    app
}

#[test]
fn cancel_during_the_resolve_stays_canceled() {
    let app = during_resolve(|control| assert!(control.cancel(JOB.into()).updated));
    assert_eq!(app.state(JOB), DownloadState::Canceled);
    assert_eq!(app.fixture.requests_for(VIDEO).len(), 1);
    assert_ne!(app.work(JOB).plan.assets[0].url, app.fixture.link(VIDEO));
}

#[test]
fn pause_during_the_resolve_stays_paused() {
    let app = during_resolve(|control| assert!(control.pause(JOB.into()).updated));
    assert_eq!(app.state(JOB), DownloadState::Paused);
    assert_eq!(app.fixture.requests_for(VIDEO).len(), 1);
}

/// The video is complete and its dub waits as a download of its own.
fn waiting_dub() -> App {
    let app = App::queued(4, ALL);
    app.fixture.once(DUB, Once::Status(503));
    app.run(JOB, 10);
    app.assert_completed();
    assert_eq!(app.state(DUB_JOB), DownloadState::RetryWait);
    app
}

#[test]
fn delayed_retry_of_a_language_download_after_expiry_resolves_again() {
    let app = waiting_dub();
    app.fixture.expire();

    app.run(DUB_JOB, LATER);

    assert_eq!(app.state(DUB_JOB), DownloadState::Completed);
    app.assert_files(ALL);
    assert_eq!(app.fixture.requests_for(VIDEO), [0]);
    assert_eq!(app.fixture.resolves(), 1);
}

#[test]
fn removing_the_video_during_the_resolve_resurrects_nothing() {
    let app = waiting_dub();
    app.fixture.expire();
    let database = app.database();
    let root = app.root().to_string_lossy().into_owned();
    app.fixture.world().on_resolve.push_back(Box::new(move || {
        let remove =
            FfiLibraryRemoveService::open(database.to_string_lossy().into_owned()).unwrap();
        let result = remove.remove_library_item(root, JOB.into(), true);
        assert!(result.removed, "{result:?}");
    }));

    app.run(DUB_JOB, LATER);

    assert!(app.row(DUB_JOB).is_none());
    assert!(app.library().get(JOB).unwrap().is_none());
    assert!(
        DurableDownloadWorkStore::open(app.database())
            .unwrap()
            .load_one(DUB_JOB)
            .unwrap()
            .is_none()
    );
    assert!(!app.root().join("items/job/audio-fr-fr.4.m4a").exists());
    assert_eq!(app.fixture.requests_for(DUB).len(), 2);
}

/// Two original formats in one container: the plan does not keep the chosen format id, so
/// it is found again by its size.
#[test]
fn the_same_original_audio_format_is_asked_for_again() {
    let app = App::queued(4, &[VIDEO, AUDIO]);
    app.fixture.expire();
    app.fixture.world().larger_original_listed_first = true;

    app.run(JOB, 10);

    app.assert_completed();
    assert_eq!(
        app.fixture.world().asked_audio_format.as_deref(),
        Some("140")
    );
}

/// The loopback source that ships behind `fixture-sources` can be resolved again, so this
/// drives the app's own language Retry, `repair_audio_language`, across an expiry.
#[cfg(feature = "fixture-sources")]
#[test]
fn manual_retry_of_a_language_download_after_expiry_still_resolves_fresh() {
    use offline_yt_core::{FfiDownloadWorkerService, LibraryItem, LocalAsset};

    let fixture = Fixture::start();
    let directory = tempfile::tempdir().unwrap();
    let database = directory.path().join("library.sqlite3");
    let server = tiny_http::Server::http("127.0.0.1:0").unwrap();
    let item_id = format!("http://{}/film.oyp-dubbed.mp4", server.server_addr());
    // The manifest names the track's link under the current token; this server has the media.
    let token = Arc::new(Mutex::new(1_u32));
    let served = Arc::clone(&token);
    let body = fixture.world().body(DUB);
    let media = body.clone();
    thread::spawn(move || {
        for request in server.incoming_requests() {
            let current = *served.lock().unwrap();
            let response = if request.url().ends_with(".oyp-dubbed.mp4") {
                tiny_http::Response::from_data(
                    format!(
                        r#"{{"title":"Film","duration_ms":1000,"audio_tracks":[
                        {{"track_id":"fr.4","language":"fr","name":"French","original":false,
                        "file":"/{current}/fr.m4a","bytes":{}}}]}}"#,
                        media.len()
                    )
                    .into_bytes(),
                )
            } else if request.url().starts_with(&format!("/{current}/")) {
                tiny_http::Response::from_data(media.clone())
            } else {
                tiny_http::Response::from_data(Vec::new()).with_status_code(403)
            };
            let _ = request.respond(response);
        }
    });

    let library = LibraryStore::open(&database).unwrap();
    let digest = format!("{:x}", sha2::Sha256::digest(item_id.as_bytes()));
    let folder = format!("items/by-job-{digest}/film");
    let stored = |id: &str, kind, file: &str| LocalAsset {
        asset_id: id.into(),
        kind,
        relative_path: format!("{folder}/{file}"),
        bytes: 1,
        sha256: None,
        mime_type: None,
        audio_label: None,
    };
    std::fs::create_dir_all(directory.path().join(&folder)).unwrap();
    std::fs::write(directory.path().join(&folder).join("video.mp4"), b"v").unwrap();
    std::fs::write(directory.path().join(&folder).join("audio.m4a"), b"a").unwrap();
    library
        .promote_completed(
            "seed",
            &LibraryItem {
                item_id: item_id.clone(),
                source: SourceIdentity {
                    provider: "oyp-fixture-dubbed-source".into(),
                    media_id: "dubbed".into(),
                    canonical_url: Some(item_id.clone()),
                },
                display_title: "Film".into(),
                duration_ms: Some(1_000),
                quality_label: "720p".into(),
                assets: vec![
                    stored("video", MediaKind::Video, "video.mp4"),
                    stored("audio", MediaKind::Audio, "audio.m4a"),
                ],
                created_at_epoch_ms: 1,
                playback_position_ms: 0,
                completed: true,
            },
        )
        .unwrap();

    let control = control(&database);
    let added = control.add_audio_language(item_id.clone(), "fr.4".into());
    let job = added.job_id.expect("queued");
    *token.lock().unwrap() = 2;
    // Fail it without a resolve, as an earlier version of the app left it.
    let mut row = library.load_download_snapshots().unwrap().remove(0);
    row.state = DownloadState::Failed;
    library.save_download_snapshot(&row).unwrap();

    let root = directory.path().to_string_lossy().into_owned();
    let repaired = control.repair_audio_language(root, item_id.clone(), "fr.4".into());
    assert_eq!(
        repaired.job_id.as_deref(),
        Some(job.as_str()),
        "{repaired:?}"
    );
    let worker = FfiDownloadWorkerService::open(database.to_string_lossy().into_owned()).unwrap();
    let result = worker.execute_job(job, 10, 1);

    assert!(result.completed, "{result:?}");
    let item = library.get(&item_id).unwrap().unwrap();
    let dub = item
        .assets
        .iter()
        .find(|asset| asset.asset_id == DUB)
        .expect("French added");
    assert_eq!(
        std::fs::read(directory.path().join(&dub.relative_path)).unwrap(),
        body
    );
    assert_eq!(
        std::fs::read(directory.path().join(&folder).join("video.mp4")).unwrap(),
        b"v"
    );
}

#[test]
fn removing_the_language_during_the_resolve_resurrects_nothing() {
    let app = waiting_dub();
    app.fixture.expire();
    let database = app.database();
    let root = app.root().to_string_lossy().into_owned();
    app.fixture.world().on_resolve.push_back(Box::new(move || {
        let remove =
            FfiLibraryRemoveService::open(database.to_string_lossy().into_owned()).unwrap();
        let french = || remove.remove_audio_language(root.clone(), JOB.into(), "fr.4".into(), true);
        // A running download has to be canceled before its language can be removed.
        assert!(!french().removed);
        assert!(control(&database).cancel(DUB_JOB.into()).updated);
        let result = french();
        assert!(result.removed, "{result:?}");
    }));

    app.run(DUB_JOB, LATER);

    assert!(app.row(DUB_JOB).is_none());
    assert!(
        DurableDownloadWorkStore::open(app.database())
            .unwrap()
            .load_one(DUB_JOB)
            .unwrap()
            .is_none()
    );
    let item = app.library().get(JOB).unwrap().unwrap();
    assert!(item.assets.iter().all(|asset| asset.asset_id != DUB));
    assert!(!app.root().join("items/job/audio-fr-fr.4.m4a").exists());
    assert!(app.root().join("items/job/video.mp4").is_file());
}

/// Media links replaced for a download that also plans a thumbnail, whose own link expired
/// with them: the second plan may name a new thumbnail link or none at all.
fn replaced_links_with_an_expired_thumbnail(replans_thumbnail: bool) {
    let app = App::queued(4, &[VIDEO, AUDIO, ART]);
    app.fixture.world().replans_thumbnail = replans_thumbnail;
    app.fixture.expire();

    app.run(JOB, 10);

    app.assert_completed();
    app.assert_files(&[VIDEO, AUDIO]);
    assert_eq!(app.fixture.resolves(), 1);
    assert_eq!(app.fixture.requests_for(ART).len(), 1, "not tried again");
    let item = app.library().get(JOB).unwrap().unwrap();
    assert!(item.assets.iter().all(|asset| asset.asset_id != ART));
    assert_eq!(app.row(JOB).unwrap().total_bytes, Some(420_000));
}

#[test]
fn a_second_plan_without_a_thumbnail_does_not_fail_the_download() {
    replaced_links_with_an_expired_thumbnail(false);
}

#[test]
fn a_second_plan_with_another_thumbnail_link_does_not_restart_the_download() {
    replaced_links_with_an_expired_thumbnail(true);
}

#[test]
fn an_expired_thumbnail_link_alone_resolves_nothing() {
    for status in [403, 410] {
        let app = App::queued(4, &[VIDEO, AUDIO, ART]);
        app.fixture.world().refuse.insert(ART.into(), status);

        app.run(JOB, 10);

        app.assert_completed();
        app.assert_files(&[VIDEO, AUDIO]);
        assert_eq!(app.fixture.resolves(), 0);
        assert_eq!(app.fixture.requests_for(ART).len(), 1);
    }
}

#[test]
fn an_expired_thumbnail_link_does_not_use_up_the_replacements() {
    let app = App::queued(4, &[VIDEO, AUDIO, ART]);
    app.fixture.world().refuse.insert(ART.into(), 403);
    app.fixture.world().expire_after_each = true;
    for _ in 0..20 {
        app.fixture.once(VIDEO, Once::Cut(10_000));
    }
    let mut now = 10;
    for _ in 0..20 {
        if app.row(JOB).unwrap().state == DownloadState::Failed {
            break;
        }
        app.run(JOB, now);
        now += LATER;
    }
    app.assert_failed(JOB, ErrorKind::HttpStatus);
    assert_eq!(app.fixture.resolves(), 8, "all of them went to the media");
}

#[test]
fn a_saved_thumbnail_is_kept_when_links_are_replaced() {
    let app = App::queued(1, &[VIDEO, AUDIO, ART]);
    app.fixture.once(VIDEO, Once::Cut(100_000));
    app.run(JOB, 10);
    assert_eq!(app.state(JOB), DownloadState::Failed);
    app.fixture.expire();

    assert!(app.control().retry(JOB.into()).updated);
    app.run(JOB, 20);

    app.assert_completed();
    app.assert_files(&[VIDEO, AUDIO, ART]);
    assert_eq!(app.fixture.resolves(), 1);
    assert_eq!(app.fixture.requests_for(ART), [0], "fetched once");
    assert_eq!(app.fixture.requests_for(VIDEO), [0, 100_000, 100_000]);
}

const SUBS_JOB: &str = "subtitle:en:.en@job";

/// A saved video, then a queued download of its subtitles alone.
fn queued_subtitles() -> App {
    let app = App::queued(4, &[VIDEO, AUDIO]);
    app.run(JOB, 1_000);
    app.assert_completed();
    app.enqueue_job(SUBS_JOB, &[SUBS]);
    app
}

#[test]
fn a_subtitle_download_replaces_an_expired_link_and_joins_the_video() {
    let app = queued_subtitles();
    app.fixture.expire();

    app.run(SUBS_JOB, 2_000);

    assert_eq!(app.state(SUBS_JOB), DownloadState::Completed);
    assert_eq!(app.fixture.resolves(), 1);
    app.assert_files(&[VIDEO, AUDIO, SUBS]);
}

#[test]
fn subtitles_dropped_by_the_source_fail_only_their_own_download() {
    let app = queued_subtitles();
    app.fixture.world().removed.insert(SUBS.into());
    app.fixture.expire();

    app.run(SUBS_JOB, 2_000);

    let error = app.assert_failed(SUBS_JOB, ErrorKind::SelectionUnavailable);
    assert_eq!(error.message, "The source no longer offers these subtitles");
    app.assert_completed();
    app.assert_files(&[VIDEO, AUDIO]);
}
