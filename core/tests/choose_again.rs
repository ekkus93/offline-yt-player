//! Choosing again for a whole-video download whose selected stream is gone (ADR 0008).
//!
//! A loopback server serves media under tokenized paths and refuses tokens the test has
//! expired. The fixture source finds each file by its own stream identity, as the YouTube
//! adapter does, so a stream that is no longer offered ends the download until the viewer
//! chooses another.

use offline_yt_core::{
    AudioFormat, AudioTrackIdentity, AudioTrackLabel, Compatibility, CoreError, DownloadPlan,
    DownloadPlanAsset, DownloadPolicy, DownloadState, DownloadWorkItem, DownloadWorker,
    DurableDownloadSnapshot, DurableDownloadWorkItem, DurableDownloadWorkStore, ErrorKind,
    FfiDownloadChoices, FfiDownloadControlService, FfiPlanFileKind, FfiStreamSelection,
    LibraryStore, LocalAsset, MediaFormat, MediaInfo, MediaKind, MediaSource, NO_SUBTITLES_OPTION,
    QualityChoice, SourceFuture, SourceIdentity, StreamRole, SubtitleFormat, SubtitleTrack,
    VideoFormat, choose_download_again, download_choices,
};
use sha2::{Digest, Sha256};
use std::collections::{HashMap, HashSet, VecDeque};
use std::io::{Read, Write};
use std::net::{TcpListener, TcpStream};
use std::path::PathBuf;
use std::sync::atomic::AtomicBool;
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::SystemTime;

const LATER: u64 = 1_000_000;

/// Streams by name. The two videos without sound and the two audio files of the original
/// have equal sizes, so that size cannot tell them apart.
const V1080: &str = "v1080";
const V720: &str = "v720";
const COMBINED: &str = "c360";
const AUDIO: &str = "a128";
const AUDIO_LOW: &str = "a48";
const AUDIO_DRC: &str = "a128drc";
const DUB: &str = "fr";
const EN: &str = ".en";
const DE: &str = ".de";

const VIDEO_ID: &str = "video";
const AUDIO_ID: &str = "audio";
const DUB_ID: &str = "audio:fr:fr.4";
const SUBS_ID: &str = "subtitle:en:.en";

type Hook = Box<dyn FnOnce() + Send>;

enum Once {
    /// Declare the whole body, send this many bytes and close.
    Cut(usize),
    Status(u16),
}

#[derive(Default)]
struct World {
    generation: u32,
    offered: HashSet<String>,
    once: HashMap<String, VecDeque<Once>>,
    /// `(name, range start)` of every request.
    requests: Vec<(String, u64)>,
    on_resolve: VecDeque<Hook>,
    resolve_failures: VecDeque<CoreError>,
}

fn size(name: &str) -> usize {
    match name {
        V1080 | V720 => 300_000,
        COMBINED => 250_000,
        AUDIO | AUDIO_DRC => 120_000,
        AUDIO_LOW => 60_000,
        DUB => 90_000,
        _ => 500,
    }
}

fn body(name: &str) -> Vec<u8> {
    let seed = name
        .bytes()
        .fold(7_u8, |a, b| a.wrapping_mul(31).wrapping_add(b));
    let mut body: Vec<u8> = (0..size(name)).map(|i| (i % 251) as u8 ^ seed).collect();
    if name.starts_with('.') {
        body[..6].copy_from_slice(b"WEBVTT");
    }
    body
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
            offered: [V1080, V720, COMBINED, AUDIO, AUDIO_LOW, DUB, EN, DE]
                .map(str::to_owned)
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

    fn withdraw(&self, name: &str) {
        self.world().offered.remove(name);
    }

    fn once(&self, name: &str, behavior: Once) {
        self.world()
            .once
            .entry(name.into())
            .or_default()
            .push_back(behavior);
    }

    /// Range starts of the requests for `name`.
    fn requests_for(&self, name: &str) -> Vec<u64> {
        self.world()
            .requests
            .iter()
            .filter(|(requested, _)| requested == name)
            .map(|(_, start)| *start)
            .collect()
    }

    fn forget_requests(&self) {
        self.world().requests.clear();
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
    let path = head.split_whitespace().nth(1).unwrap_or_default();
    let range = head
        .lines()
        .find_map(|line| line.strip_prefix("range: bytes="))
        .and_then(|value| value.trim().split_once('-'))
        .map(|(a, b)| (a.parse::<usize>().unwrap(), b.parse::<usize>().ok()));
    let mut parts = path.trim_start_matches('/').splitn(2, '/');
    let token: u32 = parts.next().unwrap().parse().unwrap();
    let name = parts.next().unwrap().to_owned();
    let (expired, once) = {
        let mut world = world.lock().unwrap();
        world
            .requests
            .push((name.clone(), range.map_or(0, |r| r.0 as u64)));
        let expired = token < world.generation;
        let once = world.once.get_mut(&name).and_then(VecDeque::pop_front);
        (expired, once)
    };
    let refusal = match once {
        _ if expired => Some(403),
        Some(Once::Status(status)) => Some(status),
        _ => None,
    };
    if let Some(status) = refusal {
        let _ = write!(
            stream,
            "HTTP/1.1 {status} No\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
        );
        return;
    }
    let body = body(&name);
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
        "HTTP/1.1 {status}\r\nETag: \"{name}\"\r\nContent-Length: {}\r\nConnection: close\r\n\r\n",
        slice.len()
    );
    let sent = match once {
        Some(Once::Cut(sent)) => sent.min(slice.len()),
        _ => slice.len(),
    };
    let _ = stream.write_all(&slice[..sent]);
}

fn identity(name: &str) -> String {
    format!("choose-fixture:{name}")
}

fn original_track() -> AudioTrackIdentity {
    AudioTrackIdentity {
        track_id: "ko.2".into(),
        display_name: "Korean".into(),
        is_original: true,
    }
}

fn format(name: &str) -> Option<MediaFormat> {
    let (role, container, height, codec, bitrate) = match name {
        V1080 => (StreamRole::VideoOnly, "mp4", Some(1080), "h264", 3_000_000),
        V720 => (StreamRole::VideoOnly, "mp4", Some(720), "h264", 1_500_000),
        COMBINED => (StreamRole::Combined, "mp4", Some(360), "h264", 600_000),
        AUDIO | AUDIO_DRC => (StreamRole::AudioOnly, "m4a", None, "aac", 128_000),
        AUDIO_LOW => (StreamRole::AudioOnly, "m4a", None, "aac", 48_000),
        DUB => (StreamRole::AudioOnly, "m4a", None, "aac", 256_000),
        _ => return None,
    };
    let audio = (role != StreamRole::VideoOnly).then(|| AudioFormat {
        codec: "aac".into(),
        bitrate_bps: Some(bitrate),
        channels: Some(2),
        language: Some(if name == DUB { "fr" } else { "ko" }.into()),
        track: Some(if name == DUB {
            AudioTrackIdentity {
                track_id: "fr.4".into(),
                display_name: "French".into(),
                is_original: false,
            }
        } else {
            original_track()
        }),
    });
    Some(MediaFormat {
        format_id: name.into(),
        container: container.into(),
        mime_type: None,
        role,
        bitrate_bps: Some(bitrate),
        content_length: Some(size(name) as u64),
        video: height.map(|height| VideoFormat {
            width: height * 16 / 9,
            height,
            fps: Some(30),
            codec: codec.into(),
        }),
        audio,
        compatible_direct_play: true,
    })
}

/// The directory of the job's files, as enqueueing names it.
fn directory(job: &str) -> String {
    format!("items/by-job-{:x}/film", Sha256::digest(job.as_bytes()))
}

fn asset(fixture: &Fixture, asset_id: &str, name: &str) -> DownloadPlanAsset {
    let (kind, file) = match asset_id {
        VIDEO_ID => (MediaKind::Video, "video.mp4".to_owned()),
        AUDIO_ID => (MediaKind::Audio, "audio.m4a".to_owned()),
        DUB_ID => (MediaKind::Audio, "audio/fr.4.m4a".to_owned()),
        _ => (MediaKind::Subtitle, format!("subtitles/{}.vtt", &name[1..])),
    };
    let label = match asset_id {
        AUDIO_ID => Some(("ko", "ko.2", "Korean")),
        DUB_ID => Some(("fr", "fr.4", "French")),
        _ => None,
    };
    DownloadPlanAsset {
        stream_identity: Some(identity(name)),
        asset_id: asset_id.into(),
        kind,
        url: fixture.link(name),
        relative_path: format!("{}/{file}", directory(&fixture.watch())),
        expected_bytes: (kind != MediaKind::Subtitle).then(|| size(name) as u64),
        expected_sha256: None,
        mime_type: (kind == MediaKind::Subtitle).then(|| "text/vtt".into()),
        audio_label: label.map(|(language, track_id, name)| AudioTrackLabel {
            language: language.into(),
            track_id: track_id.into(),
            display_name: name.into(),
            auto_generated: false,
        }),
    }
}

struct Source {
    fixture: Fixture,
}

impl Source {
    /// What an adapter plans: a path under the media id.
    fn planned(&self, name: &str) -> DownloadPlanAsset {
        let video = format(name).is_some_and(|format| format.video.is_some());
        let mut planned = asset(&self.fixture, if video { VIDEO_ID } else { AUDIO_ID }, name);
        planned.relative_path = format!(
            "items/film/{}",
            if video { "video.mp4" } else { "audio.m4a" }
        );
        planned
    }

    fn offers(&self, name: &str) -> bool {
        self.fixture.world().offered.contains(name)
    }
}

impl MediaSource for Source {
    fn id(&self) -> &'static str {
        "choose-fixture"
    }

    fn can_handle(&self, url: &str) -> bool {
        url == self.fixture.watch()
    }

    fn resolve<'a>(&'a self, url: &'a str) -> SourceFuture<'a, MediaInfo> {
        Box::pin(async move {
            let (hook, failure) = {
                let mut world = self.fixture.world();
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
            Ok(MediaInfo {
                source: SourceIdentity {
                    provider: "choose-fixture".into(),
                    media_id: "film".into(),
                    canonical_url: Some(url.into()),
                },
                title: "Film".into(),
                duration_ms: Some(1_000),
                thumbnail_url: None,
                formats: [V1080, V720, COMBINED, AUDIO, AUDIO_LOW, AUDIO_DRC, DUB]
                    .into_iter()
                    .filter(|name| self.offers(name))
                    .filter_map(format)
                    .collect(),
                subtitles: [(EN, "English"), (DE, "German")]
                    .into_iter()
                    .filter(|(name, _)| self.offers(name))
                    .map(|(name, label)| SubtitleTrack {
                        track_id: name.into(),
                        format: SubtitleFormat {
                            language: name[1..].into(),
                            label: Some(label.into()),
                            format: "vtt".into(),
                            auto_generated: false,
                        },
                        estimated_bytes: None,
                    })
                    .collect(),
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
        Box::pin(async { unreachable!("a download is never planned anew") })
    }

    fn legacy_stream_identity(
        &self,
        plan: &DownloadPlan,
        asset: &DownloadPlanAsset,
    ) -> Option<String> {
        if asset.kind == MediaKind::Video {
            return plan.quality.choice_id.strip_prefix("format:").map(identity);
        }
        asset
            .asset_id
            .strip_prefix("subtitle:")
            .and_then(|rest| rest.split_once(':'))
            .map(|(_, track)| identity(track))
    }

    fn refresh_download_plan<'a>(
        &'a self,
        _media: &'a MediaInfo,
        previous: &'a DownloadPlan,
    ) -> SourceFuture<'a, Vec<Option<DownloadPlanAsset>>> {
        Box::pin(async move {
            Ok(previous
                .assets
                .iter()
                .map(|old| {
                    let wanted = old
                        .stream_identity
                        .clone()
                        .or_else(|| self.legacy_stream_identity(previous, old))?;
                    let name = wanted.strip_prefix("choose-fixture:")?;
                    self.offers(name).then(|| {
                        let mut fresh = old.clone();
                        fresh.stream_identity = Some(wanted.clone());
                        fresh.url = self.fixture.link(name);
                        fresh
                    })
                })
                .collect())
        })
    }

    fn plan_formats<'a>(
        &'a self,
        media: &'a MediaInfo,
    ) -> SourceFuture<'a, Vec<(String, DownloadPlanAsset)>> {
        Box::pin(async move {
            Ok(media
                .formats
                .iter()
                .map(|format| (format.format_id.clone(), self.planned(&format.format_id)))
                .collect())
        })
    }

    fn plan_subtitle<'a>(
        &'a self,
        _media: &'a MediaInfo,
        track_id: &'a str,
    ) -> SourceFuture<'a, DownloadPlanAsset> {
        Box::pin(async move {
            let mut planned = asset(
                &self.fixture,
                &format!("subtitle:{}:{track_id}", &track_id[1..]),
                track_id,
            );
            planned.relative_path = format!("items/film/subtitles/{}.vtt", &track_id[1..]);
            Ok(planned)
        })
    }
}

/// One library directory and database; every helper opens them afresh, as a new process does.
struct App {
    directory: tempfile::TempDir,
    fixture: Fixture,
    job: String,
}

impl App {
    fn queued(files: &[(&str, &str)]) -> Self {
        Self::queued_with(files, |_| {})
    }

    fn queued_with(files: &[(&str, &str)], change: impl FnOnce(&mut DownloadPlan)) -> Self {
        let fixture = Fixture::start();
        let job = fixture.watch();
        let app = Self {
            directory: tempfile::tempdir().unwrap(),
            job: job.clone(),
            fixture,
        };
        let audio_only = files.iter().all(|(id, _)| *id != VIDEO_ID);
        let video = files.iter().find(|(id, _)| *id == VIDEO_ID);
        let mut plan = DownloadPlan {
            source: SourceIdentity {
                provider: "choose-fixture".into(),
                media_id: "film".into(),
                canonical_url: Some(job.clone()),
            },
            title: "Film".into(),
            duration_ms: Some(1_000),
            quality: QualityChoice {
                choice_id: video
                    .map_or_else(|| "audio-only".into(), |(_, name)| format!("format:{name}")),
                label: if audio_only { "Audio only" } else { "1080p" }.into(),
                estimated_bytes: None,
                video_height: (!audio_only).then_some(1080),
                audio_only,
                compatibility: Compatibility::Preferred,
            },
            assets: files
                .iter()
                .map(|(id, name)| asset(&app.fixture, id, name))
                .collect(),
        };
        change(&mut plan);
        app.library();
        assert!(
            DurableDownloadWorkStore::open(app.database())
                .unwrap()
                .enqueue_if_absent(&DurableDownloadWorkItem {
                    job_id: job,
                    plan,
                    created_at_epoch_ms: 1,
                })
                .unwrap()
        );
        app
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
        FfiDownloadControlService::open(self.database().to_string_lossy().into_owned()).unwrap()
    }

    fn plan(&self) -> DownloadPlan {
        DurableDownloadWorkStore::open(self.database())
            .unwrap()
            .load_one(&self.job)
            .unwrap()
            .expect("executable work")
            .plan
    }

    fn run(&self, now: u64) {
        let work = DurableDownloadWorkStore::open(self.database())
            .unwrap()
            .load_one(&self.job)
            .unwrap()
            .expect("executable work");
        let fixture = self.fixture.clone();
        DownloadWorker::new(self.library(), self.root(), DownloadPolicy::default(), 1)
            .with_source_selector(move |_| {
                Ok(Arc::new(Source {
                    fixture: fixture.clone(),
                }) as Arc<dyn MediaSource>)
            })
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

    fn row(&self) -> DurableDownloadSnapshot {
        self.library()
            .load_download_snapshots()
            .unwrap()
            .into_iter()
            .find(|row| row.job_id == self.job)
            .expect("row")
    }

    /// Fails for a moment on `at`, then the links expire, `gone` is withdrawn and the next
    /// attempt finds out.
    fn lose(&self, at: &str, gone: &[&str]) {
        self.fixture.once(at, Once::Status(503));
        self.run(10);
        assert_eq!(self.row().state, DownloadState::RetryWait);
        self.expire_and_withdraw(gone);
    }

    fn expire_and_withdraw(&self, gone: &[&str]) {
        self.fixture.expire();
        for name in gone {
            self.fixture.withdraw(name);
        }
        self.run(LATER);
        let row = self.row();
        assert_eq!(row.state, DownloadState::Failed, "{:?}", row.last_error);
        assert_eq!(
            row.last_error.unwrap().kind,
            ErrorKind::SelectionUnavailable
        );
        self.fixture.forget_requests();
    }

    fn selecting(&self) -> impl FnOnce(&str) -> Result<Arc<dyn MediaSource>, CoreError> + use<> {
        let fixture = self.fixture.clone();
        move |_| Ok(Arc::new(Source { fixture }) as Arc<dyn MediaSource>)
    }

    fn choices(&self) -> FfiDownloadChoices {
        download_choices(&self.library(), &self.root(), &self.job, self.selecting()).unwrap()
    }

    fn choose(
        &self,
        choices: &FfiDownloadChoices,
        picks: &[(&str, &str)],
    ) -> Result<bool, CoreError> {
        let selections: Vec<_> = picks
            .iter()
            .map(|(piece, option)| FfiStreamSelection {
                piece_id: (*piece).into(),
                option_id: (*option).into(),
            })
            .collect();
        choose_download_again(
            &self.library(),
            &self.root(),
            &self.job,
            choices.revision.as_deref().expect("something to choose"),
            &selections,
            self.selecting(),
        )
    }

    fn file(&self, relative: &str) -> PathBuf {
        self.root()
            .join(directory(&self.fixture.watch()))
            .join(relative)
    }

    fn modified(&self, relative: &str) -> SystemTime {
        std::fs::metadata(self.file(relative))
            .unwrap()
            .modified()
            .unwrap()
    }

    fn assert_completed(&self, files: &[(&str, &str)]) {
        let row = self.row();
        assert_eq!(row.state, DownloadState::Completed, "{:?}", row.last_error);
        let item = self
            .library()
            .get(&self.job)
            .unwrap()
            .expect("library item");
        let mut stored: Vec<&str> = item.assets.iter().map(|a| a.asset_id.as_str()).collect();
        let mut expected: Vec<&str> = files.iter().map(|(id, _)| *id).collect();
        stored.sort_unstable();
        expected.sort_unstable();
        assert_eq!(stored, expected);
        for (id, name) in files {
            let asset = item.assets.iter().find(|a| a.asset_id == *id).unwrap();
            assert_eq!(
                std::fs::read(self.root().join(&asset.relative_path)).unwrap(),
                body(name),
                "bytes of {id}"
            );
        }
    }

    /// Everything a refusal must leave as it was.
    fn record(
        &self,
    ) -> (
        DurableDownloadSnapshot,
        DownloadPlan,
        Vec<(PathBuf, Vec<u8>)>,
    ) {
        let mut files = Vec::new();
        let mut directories = vec![self.root().join("items")];
        while let Some(path) = directories.pop() {
            for entry in std::fs::read_dir(path).into_iter().flatten().flatten() {
                if entry.path().is_dir() {
                    directories.push(entry.path());
                } else {
                    files.push((entry.path(), std::fs::read(entry.path()).unwrap()));
                }
            }
        }
        files.sort();
        (self.row(), self.plan(), files)
    }
}

fn option_ids(choices: &FfiDownloadChoices, piece: &str) -> Vec<String> {
    choices
        .missing
        .iter()
        .find(|missing| missing.piece_id == piece)
        .unwrap_or_else(|| panic!("piece {piece}"))
        .options
        .iter()
        .map(|option| option.option_id.clone())
        .collect()
}

fn missing_ids(choices: &FfiDownloadChoices) -> Vec<&str> {
    choices
        .missing
        .iter()
        .map(|piece| piece.piece_id.as_str())
        .collect()
}

const VIDEO_AND_AUDIO: &[(&str, &str)] = &[(VIDEO_ID, V1080), (AUDIO_ID, AUDIO)];

/// The video is saved and the chosen audio stream is gone.
fn lost_audio() -> App {
    let app = App::queued(VIDEO_AND_AUDIO);
    app.lose(AUDIO, &[AUDIO]);
    app
}

#[test]
fn losing_the_audio_keeps_the_saved_video_and_fetches_only_the_chosen_audio() {
    let app = lost_audio();
    let saved_at = app.modified("video.mp4");

    let choices = app.choices();
    assert_eq!(missing_ids(&choices), [AUDIO_ID]);
    assert_eq!(choices.missing[0].file.kind, FfiPlanFileKind::OriginalAudio);
    assert_eq!(option_ids(&choices, AUDIO_ID), [identity(AUDIO_LOW)]);
    let option = &choices.missing[0].options[0];
    assert_eq!(option.bytes, Some(60_000));
    assert_eq!(option.bitrate_bps, Some(48_000));
    assert!(!option.adds_audio);
    assert_eq!(choices.kept.len(), 1);
    assert_eq!(choices.kept[0].kind, FfiPlanFileKind::Video);
    assert_eq!(choices.kept[0].bytes, Some(300_000));
    assert!(choices.to_download.is_empty() && choices.on_their_own.is_empty());

    assert!(
        app.choose(&choices, &[(AUDIO_ID, &identity(AUDIO_LOW))])
            .unwrap()
    );
    let row = app.row();
    assert_eq!(row.state, DownloadState::Queued);
    assert_eq!(row.total_bytes, Some(360_000));
    assert_eq!(row.bytes_downloaded, 300_000);
    assert!(row.last_error.is_none());
    app.run(LATER * 2);

    app.assert_completed(&[(VIDEO_ID, V1080), (AUDIO_ID, AUDIO_LOW)]);
    assert!(
        app.fixture.requests_for(V1080).is_empty(),
        "video untouched"
    );
    assert!(app.fixture.requests_for(AUDIO).is_empty());
    assert_eq!(app.fixture.requests_for(AUDIO_LOW), [0]);
    assert_eq!(app.modified("video.mp4"), saved_at);
}

#[test]
fn losing_the_video_keeps_the_saved_audio_and_offers_videos_without_sound() {
    let app = App::queued(&[(AUDIO_ID, AUDIO), (VIDEO_ID, V1080)]);
    app.lose(V1080, &[V1080]);
    let saved_at = app.modified("audio.m4a");

    let choices = app.choices();
    assert_eq!(missing_ids(&choices), [VIDEO_ID]);
    // Not the combined format: its own sound would sit beside the file that is kept.
    assert_eq!(option_ids(&choices, VIDEO_ID), [identity(V720)]);
    assert_eq!(choices.missing[0].options[0].video_height, Some(720));
    assert_eq!(choices.kept[0].kind, FfiPlanFileKind::OriginalAudio);

    assert!(
        app.choose(&choices, &[(VIDEO_ID, &identity(V720))])
            .unwrap()
    );
    assert_eq!(app.plan().quality.label, "720p");
    assert_eq!(app.plan().quality.choice_id, format!("format:{V720}"));
    app.run(LATER * 2);

    app.assert_completed(&[(VIDEO_ID, V720), (AUDIO_ID, AUDIO)]);
    assert_eq!(
        app.library().get(&app.job).unwrap().unwrap().quality_label,
        "720p"
    );
    assert!(app.fixture.requests_for(AUDIO).is_empty());
    assert_eq!(app.fixture.requests_for(V720), [0]);
    assert_eq!(app.modified("audio.m4a"), saved_at);
}

#[test]
fn partial_bytes_of_the_replaced_stream_are_never_appended_to() {
    let app = App::queued(VIDEO_AND_AUDIO);
    app.fixture.once(V1080, Once::Cut(100_000));
    app.run(10);
    let partial = app.file(".video.mp4.partial");
    assert_eq!(std::fs::metadata(&partial).unwrap().len(), 100_000);
    app.expire_and_withdraw(&[V1080]);

    let choices = app.choices();
    // The audio's own stream is still offered: it only gets a fresh link.
    assert_eq!(missing_ids(&choices), [VIDEO_ID]);
    assert_eq!(choices.to_download[0].kind, FfiPlanFileKind::OriginalAudio);
    assert!(
        app.choose(&choices, &[(VIDEO_ID, &identity(V720))])
            .unwrap()
    );
    assert!(!partial.exists(), "the old stream's bytes are gone");
    app.run(LATER * 2);

    app.assert_completed(&[(VIDEO_ID, V720), (AUDIO_ID, AUDIO)]);
    assert_eq!(app.fixture.requests_for(V720), [0]);
    assert_eq!(app.fixture.requests_for(AUDIO), [0]);
}

#[test]
fn an_unchanged_stream_resumes_its_partial_under_the_new_link() {
    let app = App::queued(&[(AUDIO_ID, AUDIO), (VIDEO_ID, V1080)]);
    app.fixture.once(AUDIO, Once::Cut(40_000));
    app.run(10);
    app.expire_and_withdraw(&[V1080]);
    // The audio is refused first, and then the download fails for the video.
    let choices = app.choices();
    assert!(
        app.choose(&choices, &[(VIDEO_ID, &identity(V720))])
            .unwrap()
    );
    app.run(LATER * 2);

    app.assert_completed(&[(VIDEO_ID, V720), (AUDIO_ID, AUDIO)]);
    assert_eq!(app.fixture.requests_for(AUDIO), [40_000]);
}

#[test]
fn a_combined_video_that_is_gone_offers_others_with_the_audio_they_need() {
    let app = App::queued(&[(VIDEO_ID, COMBINED)]);
    app.fixture.once(COMBINED, Once::Cut(100_000));
    app.run(10);
    app.expire_and_withdraw(&[COMBINED]);

    let choices = app.choices();
    let both = |video: &str| format!("{}\n{}", identity(video), identity(AUDIO));
    assert_eq!(option_ids(&choices, VIDEO_ID), [both(V1080), both(V720)]);
    let option = &choices.missing[0].options[0];
    assert!(option.adds_audio);
    assert_eq!(option.bytes, Some(300_000));
    assert_eq!(option.added_audio_bytes, Some(120_000));
    assert!(app.choose(&choices, &[(VIDEO_ID, &both(V720))]).unwrap());
    app.run(LATER * 2);

    app.assert_completed(&[(VIDEO_ID, V720), (AUDIO_ID, AUDIO)]);
}

#[test]
fn an_audio_only_download_offers_the_other_streams_of_the_original_only() {
    let app = App::queued(&[(AUDIO_ID, AUDIO)]);
    app.lose(AUDIO, &[AUDIO]);
    app.fixture.world().offered.insert(AUDIO_DRC.into());

    let choices = app.choices();
    // Best first, and never the French dub, although its bitrate is the highest.
    assert_eq!(
        option_ids(&choices, AUDIO_ID),
        [identity(AUDIO_DRC), identity(AUDIO_LOW)]
    );
    assert!(choices.kept.is_empty());
    assert!(
        app.choose(&choices, &[(AUDIO_ID, &identity(AUDIO_LOW))])
            .unwrap()
    );
    app.run(LATER * 2);

    app.assert_completed(&[(AUDIO_ID, AUDIO_LOW)]);
    assert!(app.fixture.requests_for(DUB).is_empty());
}

#[test]
fn a_plan_without_identities_asks_only_for_what_it_cannot_name() {
    let app = App::queued_with(VIDEO_AND_AUDIO, |plan| {
        for asset in &mut plan.assets {
            asset.stream_identity = None;
        }
    });
    // Nothing is gone: a plan from before identities cannot say which audio it meant.
    app.lose(AUDIO, &[]);

    let choices = app.choices();
    assert_eq!(missing_ids(&choices), [AUDIO_ID]);
    assert_eq!(
        option_ids(&choices, AUDIO_ID),
        [identity(AUDIO), identity(AUDIO_LOW)]
    );
    assert_eq!(choices.kept[0].kind, FfiPlanFileKind::Video);
    assert!(
        app.choose(&choices, &[(AUDIO_ID, &identity(AUDIO))])
            .unwrap()
    );
    app.run(LATER * 2);

    app.assert_completed(VIDEO_AND_AUDIO);
    assert!(app.fixture.requests_for(V1080).is_empty());
    assert_eq!(app.fixture.requests_for(AUDIO), [0]);
}

#[test]
fn a_plan_without_identities_and_audio_only_is_chosen_again() {
    let app = App::queued_with(&[(AUDIO_ID, AUDIO)], |plan| {
        plan.assets[0].stream_identity = None;
    });
    app.fixture.once(AUDIO, Once::Cut(40_000));
    app.run(10);
    app.expire_and_withdraw(&[]);

    let choices = app.choices();
    assert!(
        app.choose(&choices, &[(AUDIO_ID, &identity(AUDIO))])
            .unwrap()
    );
    app.run(LATER * 2);

    app.assert_completed(&[(AUDIO_ID, AUDIO)]);
    // Nothing shows the partial is of this stream, so it starts over.
    assert_eq!(app.fixture.requests_for(AUDIO), [0]);
}

const WITH_DUB: &[(&str, &str)] = &[(VIDEO_ID, V1080), (AUDIO_ID, AUDIO), (DUB_ID, DUB)];

/// An earlier attempt saved this file.
fn stage(app: &App, asset_id: &str, name: &str) {
    let planned = app
        .plan()
        .assets
        .into_iter()
        .find(|asset| asset.asset_id == asset_id)
        .unwrap();
    let path = app.root().join(&planned.relative_path);
    std::fs::create_dir_all(path.parent().unwrap()).unwrap();
    std::fs::write(&path, body(name)).unwrap();
    app.library()
        .stage_asset(
            &app.job,
            &LocalAsset {
                asset_id: planned.asset_id,
                kind: planned.kind,
                relative_path: planned.relative_path,
                bytes: size(name) as u64,
                sha256: Some(format!("{:x}", Sha256::digest(body(name)))),
                mime_type: planned.mime_type,
                audio_label: planned.audio_label,
            },
        )
        .unwrap();
}

#[test]
fn a_saved_dub_stays() {
    let app = App::queued(WITH_DUB);
    stage(&app, DUB_ID, DUB);
    app.lose(AUDIO, &[AUDIO, DUB]);
    let saved_at = app.modified("audio/fr.4.m4a");

    let choices = app.choices();
    assert_eq!(missing_ids(&choices), [AUDIO_ID]);
    assert_eq!(
        choices
            .kept
            .iter()
            .map(|file| file.kind)
            .collect::<Vec<_>>(),
        [FfiPlanFileKind::Video, FfiPlanFileKind::AudioLanguage]
    );
    assert_eq!(choices.kept[1].name.as_deref(), Some("French"));
    assert!(
        app.choose(&choices, &[(AUDIO_ID, &identity(AUDIO_LOW))])
            .unwrap()
    );
    app.run(LATER * 2);

    app.assert_completed(&[(VIDEO_ID, V1080), (AUDIO_ID, AUDIO_LOW), (DUB_ID, DUB)]);
    assert!(app.fixture.requests_for(DUB).is_empty());
    assert_eq!(app.modified("audio/fr.4.m4a"), saved_at);
}

#[test]
fn a_dub_that_is_gone_too_becomes_its_own_download() {
    let app = App::queued(WITH_DUB);
    app.lose(AUDIO, &[AUDIO, DUB]);

    let choices = app.choices();
    assert_eq!(missing_ids(&choices), [AUDIO_ID]);
    assert_eq!(choices.on_their_own[0].language.as_deref(), Some("fr"));
    assert!(
        app.choose(&choices, &[(AUDIO_ID, &identity(AUDIO_LOW))])
            .unwrap()
    );
    app.run(LATER * 2);

    app.assert_completed(&[(VIDEO_ID, V1080), (AUDIO_ID, AUDIO_LOW)]);
    let dub = app
        .library()
        .load_download_snapshots()
        .unwrap()
        .into_iter()
        .find(|row| row.job_id == format!("{DUB_ID}@{}", app.job))
        .expect("the dub's own download");
    assert_eq!(dub.state, DownloadState::Failed);
}

const WITH_SUBTITLES: &[(&str, &str)] = &[(VIDEO_ID, V1080), (AUDIO_ID, AUDIO), (SUBS_ID, EN)];

#[test]
fn gone_subtitles_can_be_replaced_by_another_track() {
    let app = App::queued(WITH_SUBTITLES);
    app.lose(EN, &[EN]);

    let choices = app.choices();
    assert_eq!(missing_ids(&choices), [SUBS_ID]);
    assert_eq!(option_ids(&choices, SUBS_ID), [DE, NO_SUBTITLES_OPTION]);
    assert_eq!(choices.kept.len(), 2);
    assert!(app.choose(&choices, &[(SUBS_ID, DE)]).unwrap());
    app.run(LATER * 2);

    app.assert_completed(&[
        (VIDEO_ID, V1080),
        (AUDIO_ID, AUDIO),
        ("subtitle:de:.de", DE),
    ]);
    assert!(app.fixture.requests_for(V1080).is_empty());
    assert!(app.fixture.requests_for(AUDIO).is_empty());
}

#[test]
fn gone_subtitles_can_be_left_out() {
    let app = App::queued(WITH_SUBTITLES);
    app.lose(EN, &[EN]);

    let choices = app.choices();
    assert!(
        app.choose(&choices, &[(SUBS_ID, NO_SUBTITLES_OPTION)])
            .unwrap()
    );
    app.run(LATER * 2);

    app.assert_completed(VIDEO_AND_AUDIO);
}

#[test]
fn a_kept_file_that_no_longer_verifies_is_fetched_again() {
    let app = lost_audio();
    let mut damaged = body(V1080);
    damaged[123] ^= 1;
    std::fs::write(app.file("video.mp4"), damaged).unwrap();

    let choices = app.choices();
    assert!(choices.kept.is_empty());
    assert_eq!(choices.to_download[0].kind, FfiPlanFileKind::Video);
    assert!(
        app.choose(&choices, &[(AUDIO_ID, &identity(AUDIO_LOW))])
            .unwrap()
    );
    app.run(LATER * 2);

    app.assert_completed(&[(VIDEO_ID, V1080), (AUDIO_ID, AUDIO_LOW)]);
    assert_eq!(app.fixture.requests_for(V1080), [0]);
}

#[test]
fn a_kept_file_damaged_after_it_was_shown_asks_again_when_its_stream_is_gone() {
    let app = lost_audio();
    let choices = app.choices();
    app.fixture.withdraw(V1080);
    std::fs::write(app.file("video.mp4"), b"short").unwrap();
    let before = app.record();

    let error = app
        .choose(&choices, &[(AUDIO_ID, &identity(AUDIO_LOW))])
        .unwrap_err();

    assert_eq!(error.kind, ErrorKind::SelectionUnavailable);
    assert!(error.message.contains("changed"), "{error:?}");
    assert_eq!(app.record(), before);
    let again = app.choices();
    assert_eq!(missing_ids(&again), [VIDEO_ID, AUDIO_ID]);
    assert!(
        app.choose(
            &again,
            &[
                (VIDEO_ID, &identity(V720)),
                (AUDIO_ID, &identity(AUDIO_LOW))
            ]
        )
        .unwrap()
    );
    app.run(LATER * 2);
    app.assert_completed(&[(VIDEO_ID, V720), (AUDIO_ID, AUDIO_LOW)]);
}

#[test]
fn nothing_compatible_offers_nothing_and_changes_nothing() {
    let app = App::queued(VIDEO_AND_AUDIO);
    app.lose(AUDIO, &[AUDIO, AUDIO_LOW]);
    let before = app.record();

    let choices = app.choices();

    assert_eq!(missing_ids(&choices), [AUDIO_ID]);
    assert!(choices.missing[0].options.is_empty());
    assert!(app.choose(&choices, &[]).is_err());
    assert!(
        app.choose(&choices, &[(AUDIO_ID, &identity(AUDIO))])
            .is_err()
    );
    assert_eq!(app.record(), before);
}

#[test]
fn a_stream_that_was_not_offered_is_refused() {
    let app = lost_audio();
    let choices = app.choices();
    let before = app.record();
    for picks in [
        vec![(AUDIO_ID, identity(DUB))],
        vec![(AUDIO_ID, identity(AUDIO))],
        vec![(VIDEO_ID, identity(V720))],
        vec![(AUDIO_ID, identity(AUDIO_LOW)), (VIDEO_ID, identity(V720))],
        vec![],
    ] {
        let picks: Vec<_> = picks.iter().map(|(a, b)| (*a, b.as_str())).collect();
        assert!(app.choose(&choices, &picks).is_err(), "{picks:?}");
        assert_eq!(app.record(), before);
    }
}

#[test]
fn the_chosen_stream_vanishing_before_it_is_applied_substitutes_nothing() {
    let app = App::queued(&[(AUDIO_ID, AUDIO)]);
    app.lose(AUDIO, &[AUDIO]);
    app.fixture.world().offered.insert(AUDIO_DRC.into());
    let choices = app.choices();
    app.fixture.withdraw(AUDIO_LOW);
    let before = app.record();

    let error = app
        .choose(&choices, &[(AUDIO_ID, &identity(AUDIO_LOW))])
        .unwrap_err();

    assert_eq!(error.kind, ErrorKind::SelectionUnavailable);
    assert_eq!(app.record(), before);
}

#[test]
fn a_second_tap_does_nothing() {
    let app = lost_audio();
    let choices = app.choices();
    let pick = identity(AUDIO_LOW);
    assert!(app.choose(&choices, &[(AUDIO_ID, &pick)]).unwrap());
    let before = app.record();

    assert!(!app.choose(&choices, &[(AUDIO_ID, &pick)]).unwrap());

    assert_eq!(app.record(), before);
    assert!(app.choices().revision.is_none());
}

#[test]
fn two_taps_at_once_write_once() {
    let app = lost_audio();
    let choices = app.choices();
    let pick = identity(AUDIO_LOW);
    let outcomes: Vec<bool> = thread::scope(|scope| {
        let taps: Vec<_> = (0..2)
            .map(|_| scope.spawn(|| app.choose(&choices, &[(AUDIO_ID, &pick)]).unwrap()))
            .collect();
        taps.into_iter().map(|tap| tap.join().unwrap()).collect()
    });
    assert_eq!(outcomes.iter().filter(|written| **written).count(), 1);
    app.run(LATER * 2);
    app.assert_completed(&[(VIDEO_ID, V1080), (AUDIO_ID, AUDIO_LOW)]);
}

#[test]
fn a_download_that_failed_anew_refuses_the_earlier_choice() {
    let app = lost_audio();
    let choices = app.choices();
    // Retried and failed again, this time on another plan.
    app.fixture.world().offered.insert(AUDIO.into());
    assert!(app.control().retry(app.job.clone()).updated);
    app.expire_and_withdraw(&[AUDIO]);
    let before = app.record();

    assert!(
        !app.choose(&choices, &[(AUDIO_ID, &identity(AUDIO_LOW))])
            .unwrap()
    );

    assert_eq!(app.record(), before);
}

fn during_resolve(
    action: impl FnOnce(&FfiDownloadControlService, String, String) + Send + 'static,
) -> (App, bool) {
    let app = lost_audio();
    let choices = app.choices();
    let control = app.control();
    let job = app.job.clone();
    let root = app.root().to_string_lossy().into_owned();
    app.fixture
        .world()
        .on_resolve
        .push_back(Box::new(move || action(&control, root, job)));
    let written = app
        .choose(&choices, &[(AUDIO_ID, &identity(AUDIO_LOW))])
        .unwrap();
    (app, written)
}

#[test]
fn a_download_removed_while_choosing_stays_removed() {
    let (app, written) = during_resolve(|control, root, job| {
        assert!(control.remove(root, job).updated);
    });
    assert!(!written);
    assert!(app.library().load_download_snapshots().unwrap().is_empty());
    assert!(!app.file("video.mp4").exists());
    assert!(!app.file("audio.m4a").exists());
}

#[test]
fn a_download_retried_while_choosing_is_left_to_the_retry() {
    let (app, written) = during_resolve(|control, _, job| {
        assert!(control.retry(job).updated);
    });
    assert!(!written);
    assert_eq!(app.row().state, DownloadState::Queued);
    assert_eq!(app.plan().assets[1].stream_identity, Some(identity(AUDIO)));
}

#[test]
fn an_unreachable_source_changes_nothing_and_choosing_can_be_tried_again() {
    let app = lost_audio();
    let offline = || CoreError::new(ErrorKind::NetworkUnavailable, "offline", true);
    let before = app.record();

    app.fixture.world().resolve_failures.push_back(offline());
    let error =
        download_choices(&app.library(), &app.root(), &app.job, app.selecting()).unwrap_err();
    assert_eq!(error.kind, ErrorKind::NetworkUnavailable);
    assert_eq!(app.record(), before);

    let choices = app.choices();
    app.fixture.world().resolve_failures.push_back(offline());
    assert!(
        app.choose(&choices, &[(AUDIO_ID, &identity(AUDIO_LOW))])
            .is_err()
    );
    assert_eq!(app.record(), before);

    assert!(
        app.choose(&choices, &[(AUDIO_ID, &identity(AUDIO_LOW))])
            .unwrap()
    );
}

#[test]
fn the_choice_survives_a_restart_and_an_interrupted_transfer() {
    let app = lost_audio();
    let choices = app.choices();
    assert!(
        app.choose(&choices, &[(AUDIO_ID, &identity(AUDIO_LOW))])
            .unwrap()
    );
    app.fixture.once(AUDIO_LOW, Once::Cut(20_000));
    app.run(LATER * 2);
    assert_eq!(app.row().state, DownloadState::RetryWait);

    // Every helper reopens the database, so this is what a new process does.
    app.run(LATER * 3);

    app.assert_completed(&[(VIDEO_ID, V1080), (AUDIO_ID, AUDIO_LOW)]);
    assert_eq!(app.fixture.requests_for(AUDIO_LOW), [0, 20_000]);
    assert!(app.fixture.requests_for(V1080).is_empty());
}

#[test]
fn other_downloads_have_nothing_to_choose() {
    let app = App::queued(VIDEO_AND_AUDIO);
    // Queued, then failed for another reason.
    assert!(app.choices().revision.is_none());
    app.fixture.once(V1080, Once::Status(404));
    app.run(10);
    assert_eq!(app.row().state, DownloadState::Failed);
    assert!(app.choices().revision.is_none());
    for job in ["no-such-job", &format!("{DUB_ID}@{}", app.job)] {
        let choices = download_choices(&app.library(), &app.root(), job, app.selecting()).unwrap();
        assert!(choices.revision.is_none() && choices.error.is_none());
    }
}
