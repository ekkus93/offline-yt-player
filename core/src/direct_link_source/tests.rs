use super::*;
use futures::executor::block_on;
use std::sync::Arc;
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::thread;
use std::time::Duration;
use tiny_http::{Header, Method, Response, Server, StatusCode as TinyStatus};

/// How the fixture server answers a request.
#[derive(Clone, Copy)]
enum Behaviour {
    /// HEAD and GET both answer 200 with the given Content-Type.
    Media(&'static str),
    /// HEAD is refused with 405; a ranged GET answers 206 with Content-Range.
    HeadRefused,
    /// Every request answers with this status.
    Status(u16),
}

struct FixtureServer {
    base: String,
    requests: Arc<AtomicUsize>,
    stop: Arc<AtomicBool>,
    handle: Option<thread::JoinHandle<()>>,
}

const BODY_LEN: usize = 4096;

impl FixtureServer {
    fn start(behaviour: Behaviour) -> Self {
        let server = Server::http("127.0.0.1:0").unwrap();
        let base = format!("http://{}", server.server_addr());
        let stop = Arc::new(AtomicBool::new(false));
        let stop_thread = Arc::clone(&stop);
        let requests = Arc::new(AtomicUsize::new(0));
        let requests_thread = Arc::clone(&requests);
        let handle = thread::spawn(move || {
            while !stop_thread.load(Ordering::Relaxed) {
                let Ok(Some(request)) = server.recv_timeout(Duration::from_millis(50)) else {
                    continue;
                };
                requests_thread.fetch_add(1, Ordering::SeqCst);
                let is_head = *request.method() == Method::Head;
                let response = match behaviour {
                    Behaviour::Media(content_type) => Response::from_data(vec![7u8; BODY_LEN])
                        .with_header(Header::from_bytes("Content-Type", content_type).unwrap()),
                    Behaviour::HeadRefused if is_head => {
                        Response::from_data(Vec::new()).with_status_code(TinyStatus(405))
                    }
                    Behaviour::HeadRefused => Response::from_data(vec![7u8])
                        .with_status_code(TinyStatus(206))
                        .with_header(Header::from_bytes("Content-Type", "video/mp4").unwrap())
                        .with_header(
                            Header::from_bytes("Content-Range", format!("bytes 0-0/{BODY_LEN}"))
                                .unwrap(),
                        ),
                    Behaviour::Status(status) => {
                        Response::from_data(b"nope".to_vec()).with_status_code(TinyStatus(status))
                    }
                };
                let _ = request.respond(response);
            }
        });
        Self {
            base,
            requests,
            stop,
            handle: Some(handle),
        }
    }

    fn url(&self, path: &str) -> String {
        format!("{}{path}", self.base)
    }
}

impl Drop for FixtureServer {
    fn drop(&mut self) {
        self.stop.store(true, Ordering::Relaxed);
        if let Some(handle) = self.handle.take() {
            handle.join().unwrap();
        }
    }
}

#[test]
fn claims_only_supported_media_extensions_without_network() {
    let source = DirectLinkSource::default();
    for url in [
        "https://example.com/films/Night.mp4",
        "https://example.com/a/b/clip.M4V?token=abc#t=3",
        "http://192.168.1.20/media/talk.webm",
        "https://example.com/song.m4a",
        "https://example.com/podcast.MP3",
    ] {
        assert!(source.can_handle(url), "{url}");
    }
    for url in [
        "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
        "https://unsupported.invalid/watch?v=dQw4w9WgXcQ",
        "https://example.com/video",
        "https://example.com/page.html",
        "https://example.com/movie.mkv",
        "https://example.com/folder.mp4/",
        "ftp://example.com/clip.mp4",
        "https://user:pw@example.com/clip.mp4",
    ] {
        assert!(!source.can_handle(url), "{url}");
    }
}

#[test]
fn resolves_video_link_with_size_title_and_single_original_choice() {
    let server = FixtureServer::start(Behaviour::Media("video/mp4"));
    let url = server.url("/library/My_Holiday%20Film.mp4?sig=secret");
    let source = DirectLinkSource::default();
    let media = block_on(source.resolve(&url)).unwrap();
    assert_eq!(media.source.provider, DIRECT_LINK_PROVIDER);
    assert_eq!(media.source.canonical_url.as_deref(), Some(url.as_str()));
    assert_eq!(media.source.media_id.len(), 16);
    assert!(!media.source.media_id.contains("secret"));
    assert_eq!(media.title, "My Holiday Film");
    assert_eq!(media.formats.len(), 1);
    assert_eq!(media.formats[0].role, StreamRole::Combined);
    assert_eq!(media.formats[0].content_length, Some(BODY_LEN as u64));

    let choices = block_on(source.choices(&media)).unwrap();
    assert_eq!(choices.len(), 1);
    assert_eq!(choices[0].choice_id, "original");
    assert_eq!(choices[0].label, "Original file");
    assert!(!choices[0].audio_only);

    let plan = block_on(source.download_plan(&media, "original")).unwrap();
    assert_eq!(plan.assets.len(), 1);
    let asset = &plan.assets[0];
    assert_eq!(asset.kind, MediaKind::Video);
    assert_eq!(asset.url, url);
    assert_eq!(asset.expected_bytes, Some(BODY_LEN as u64));
    assert_eq!(asset.mime_type.as_deref(), Some("video/mp4"));
    assert!(asset.relative_path.ends_with(".mp4"));
    assert!(!asset.relative_path.contains("secret"));
    // The link is the stream, also for a plan saved before identities were kept.
    assert!(asset.stream_identity.is_some());
    assert_eq!(
        source.legacy_stream_identity(&plan, asset),
        asset.stream_identity
    );
    assert!(block_on(source.download_plan(&media, "720p")).is_err());
}

#[test]
fn audio_links_become_audio_only_assets() {
    let server = FixtureServer::start(Behaviour::Media("audio/mpeg"));
    let url = server.url("/talks/episode-12.mp3");
    let source = DirectLinkSource::default();
    let media = block_on(source.resolve(&url)).unwrap();
    assert_eq!(media.formats[0].role, StreamRole::AudioOnly);
    let choices = block_on(source.choices(&media)).unwrap();
    assert!(choices[0].audio_only);
    assert_eq!(choices[0].label, "Original audio file");
    let plan = block_on(source.download_plan(&media, "original")).unwrap();
    assert_eq!(plan.assets[0].kind, MediaKind::Audio);
    assert_eq!(plan.assets[0].mime_type.as_deref(), Some("audio/mpeg"));
}

#[test]
fn generic_binary_content_types_are_accepted() {
    for content_type in [
        "application/octet-stream",
        "binary/octet-stream",
        "video/webm; codecs=vp9",
    ] {
        let server = FixtureServer::start(Behaviour::Media(content_type));
        let media = block_on(DirectLinkSource::default().resolve(&server.url("/clip.webm")));
        assert!(media.is_ok(), "{content_type}");
    }
}

#[test]
fn an_html_page_with_a_media_extension_is_rejected_as_not_media() {
    let server = FixtureServer::start(Behaviour::Media("text/html; charset=utf-8"));
    let error =
        block_on(DirectLinkSource::default().resolve(&server.url("/login.mp4"))).unwrap_err();
    assert_eq!(error.kind, ErrorKind::NoCompatibleFormat);
    assert_eq!(error.message, NOT_MEDIA_MESSAGE);
    assert!(!error.retryable);
}

#[test]
fn servers_that_refuse_head_are_probed_with_a_one_byte_range() {
    let server = FixtureServer::start(Behaviour::HeadRefused);
    let media = block_on(DirectLinkSource::default().resolve(&server.url("/clip.mp4"))).unwrap();
    assert_eq!(media.formats[0].content_length, Some(BODY_LEN as u64));
}

#[test]
fn http_errors_map_to_typed_retryable_or_final_failures() {
    let missing = FixtureServer::start(Behaviour::Status(404));
    let error =
        block_on(DirectLinkSource::default().resolve(&missing.url("/gone.mp4"))).unwrap_err();
    assert_eq!(error.kind, ErrorKind::HttpStatus);
    assert!(!error.retryable);

    let busy = FixtureServer::start(Behaviour::Status(503));
    let error = block_on(DirectLinkSource::default().resolve(&busy.url("/busy.mp4"))).unwrap_err();
    assert_eq!(error.kind, ErrorKind::HttpStatus);
    assert!(error.retryable);
}

#[test]
fn unreachable_servers_are_retryable_network_failures() {
    // Bind and drop a listener so the port is very likely closed.
    let port = std::net::TcpListener::bind("127.0.0.1:0")
        .unwrap()
        .local_addr()
        .unwrap()
        .port();
    let url = format!("http://127.0.0.1:{port}/clip.mp4");
    let error = block_on(DirectLinkSource::default().resolve(&url)).unwrap_err();
    assert!(matches!(
        error.kind,
        ErrorKind::NetworkUnavailable | ErrorKind::NetworkTimeout
    ));
    assert!(error.retryable);
}

#[test]
fn titles_fall_back_when_the_file_name_is_unreadable() {
    assert_eq!(title_for("https://example.com/.mp4"), "Direct link");
    assert_eq!(
        title_for("https://example.com/caf%C3%A9_night.mp4"),
        "café night"
    );
    assert_eq!(title_for("https://example.com/bad%zz.mp4"), "bad%zz");
}

#[test]
fn enqueued_direct_link_downloads_into_the_library_through_the_production_pipeline() {
    let server = FixtureServer::start(Behaviour::Media("video/mp4"));
    let url = server.url("/films/Evening_Walk.mp4");
    let dir = tempfile::tempdir().unwrap();
    let database = dir.path().join("offline-yt-player.sqlite3");
    let database_path = database.to_string_lossy().into_owned();

    // Android enqueues with the canonical URL as the job id and the listed choice.
    let control = crate::FfiDownloadControlService::open(database_path.clone()).unwrap();
    let enqueued = control.enqueue_with_options(url.clone(), Some("original".into()), None, None);
    assert!(enqueued.updated && enqueued.error.is_none(), "{enqueued:?}");

    let worker = crate::FfiDownloadWorkerService::open(database_path).unwrap();
    let result = worker.execute_job(url.clone(), 1_700_000_000_000, 2);
    assert!(result.executed && result.completed, "{result:?}");

    let library = crate::LibraryStore::open(&database).unwrap();
    let item = library.get(&url).unwrap().expect("completed library item");
    assert_eq!(item.source.provider, DIRECT_LINK_PROVIDER);
    assert_eq!(item.display_title, "Evening Walk");
    assert_eq!(item.quality_label, "Original file");
    assert_eq!(item.assets.len(), 1);
    assert_eq!(item.assets[0].kind, MediaKind::Video);
    assert_eq!(item.assets[0].bytes, BODY_LEN as u64);
    let file = dir.path().join(&item.assets[0].relative_path);
    assert_eq!(std::fs::read(file).unwrap(), vec![7u8; BODY_LEN]);
}

fn refusal(result: &crate::FfiDownloadControlResult) -> Option<String> {
    assert!(!result.updated, "{result:?}");
    result.error.as_ref().map(|error| error.message.clone())
}

#[test]
fn a_removed_video_can_be_downloaded_again_from_the_same_link() {
    // A54 2026-12-15: Remove deleted the files and Library entry but kept the completed
    // download record, so the same link was refused for good ("Download was not queued.")
    // and Downloads still listed it as saved.
    let server = FixtureServer::start(Behaviour::Media("video/mp4"));
    let url = server.url("/films/Evening_Walk.mp4");
    let dir = tempfile::tempdir().unwrap();
    let database = dir.path().join("offline-yt-player.sqlite3");
    let database_path = database.to_string_lossy().into_owned();
    let control = crate::FfiDownloadControlService::open(database_path.clone()).unwrap();
    let worker = crate::FfiDownloadWorkerService::open(database_path.clone()).unwrap();
    let library = crate::LibraryStore::open(&database).unwrap();

    let first = control.enqueue_with_options(url.clone(), Some("original".into()), None, None);
    assert!(first.updated && first.error.is_none(), "{first:?}");
    assert!(
        worker
            .execute_job(url.clone(), 1_700_000_000_000, 2)
            .completed
    );

    // Still in the Library: refused with a reason, nothing rewritten.
    let before = library.load_download_snapshots().unwrap();
    let again = control.enqueue_with_options(url.clone(), Some("original".into()), None, None);
    assert_eq!(
        refusal(&again).as_deref(),
        Some(crate::ffi_download_control::ENQUEUE_ALREADY_IN_LIBRARY)
    );
    assert_eq!(library.load_download_snapshots().unwrap(), before);

    // Remove clears the completed download record as well as the item.
    let remover = crate::FfiLibraryRemoveService::open(database_path.clone()).unwrap();
    let removed =
        remover.remove_library_item(dir.path().to_string_lossy().into_owned(), url.clone(), true);
    assert!(removed.removed, "{removed:?}");
    assert!(library.load_download_snapshots().unwrap().is_empty());
    let work = crate::DurableDownloadWorkStore::open(&database).unwrap();
    assert!(work.load_presentations().unwrap().is_empty());

    // The same link now downloads again from scratch.
    let fresh = control.enqueue_with_options(url.clone(), Some("original".into()), None, None);
    assert!(fresh.updated && fresh.error.is_none(), "{fresh:?}");
    let queued = library.load_download_snapshots().unwrap();
    assert_eq!(queued.len(), 1);
    assert_eq!(queued[0].state, crate::DownloadState::Queued);
    assert_eq!(queued[0].attempt, 0);
    assert!(
        worker
            .execute_job(url.clone(), 1_700_000_100_000, 2)
            .completed
    );
    assert!(library.get(&url).unwrap().is_some());
}

#[test]
fn a_completed_download_whose_item_is_already_gone_is_replaced_on_re_add() {
    // Databases from before Remove cleared the record (the A54's "Evening Walk").
    let server = FixtureServer::start(Behaviour::Media("video/mp4"));
    let url = server.url("/films/Long_Walk.mp4");
    let dir = tempfile::tempdir().unwrap();
    let database = dir.path().join("offline-yt-player.sqlite3");
    let database_path = database.to_string_lossy().into_owned();
    let control = crate::FfiDownloadControlService::open(database_path.clone()).unwrap();
    let worker = crate::FfiDownloadWorkerService::open(database_path).unwrap();
    let library = crate::LibraryStore::open(&database).unwrap();
    assert!(
        control
            .enqueue_with_options(url.clone(), Some("original".into()), None, None)
            .updated
    );
    assert!(
        worker
            .execute_job(url.clone(), 1_700_000_000_000, 2)
            .completed
    );
    // The old removal: item gone, completed record left behind.
    library.delete(&url).unwrap();

    let re_added = control.enqueue_with_options(url.clone(), Some("original".into()), None, None);
    assert!(re_added.updated && re_added.error.is_none(), "{re_added:?}");
    assert_eq!(
        library.load_download_snapshots().unwrap()[0].state,
        crate::DownloadState::Queued
    );
}

#[test]
fn a_cancelled_link_starts_fresh_and_other_states_explain_the_refusal() {
    let server = FixtureServer::start(Behaviour::Media("video/mp4"));
    let url = server.url("/films/Retry_Walk.mp4");
    let dir = tempfile::tempdir().unwrap();
    let database = dir.path().join("offline-yt-player.sqlite3");
    let control =
        crate::FfiDownloadControlService::open(database.to_string_lossy().into_owned()).unwrap();
    let library = crate::LibraryStore::open(&database).unwrap();
    let enqueue = || control.enqueue_with_options(url.clone(), Some("original".into()), None, None);
    assert!(enqueue().updated);

    let set_state = |state: crate::DownloadState| {
        let mut row = library.load_download_snapshots().unwrap().remove(0);
        row.state = state;
        row.attempt = 3;
        row.bytes_downloaded = 1_000;
        library.save_download_snapshot(&row).unwrap();
    };
    for state in [
        crate::DownloadState::Resolving,
        crate::DownloadState::Downloading,
        crate::DownloadState::Verifying,
        crate::DownloadState::RetryWait,
        crate::DownloadState::Paused,
    ] {
        set_state(state);
        assert_eq!(
            refusal(&enqueue()).as_deref(),
            Some(crate::ffi_download_control::ENQUEUE_ALREADY_IN_DOWNLOADS),
            "{state:?}"
        );
        assert_eq!(library.load_download_snapshots().unwrap()[0].state, state);
    }
    set_state(crate::DownloadState::Failed);
    assert_eq!(
        refusal(&enqueue()).as_deref(),
        Some(crate::ffi_download_control::ENQUEUE_FAILED_EARLIER)
    );

    // Cancelled used to be a dead end too: Retry refuses it.
    set_state(crate::DownloadState::Canceled);
    let restarted = enqueue();
    assert!(
        restarted.updated && restarted.error.is_none(),
        "{restarted:?}"
    );
    let row = library.load_download_snapshots().unwrap().remove(0);
    assert_eq!(row.state, crate::DownloadState::Queued);
    assert_eq!((row.attempt, row.bytes_downloaded), (0, 0));
}

#[test]
fn production_analyze_probes_a_direct_link_once_and_returns_media_with_choices() {
    let server = FixtureServer::start(Behaviour::Media("video/mp4"));
    let service = crate::ffi_source::FfiProductionSourceService::new();
    let result = service.analyze(
        server.url("/films/Evening_Walk.mp4"),
        crate::FfiCancellationToken::new(),
    );
    assert!(result.error.is_none(), "{:?}", result.error);
    assert_eq!("Evening Walk", result.media.unwrap().title);
    assert_eq!(
        vec!["Original file".to_string()],
        result
            .choices
            .iter()
            .map(|c| c.label.clone())
            .collect::<Vec<_>>()
    );
    assert_eq!(1, server.requests.load(Ordering::SeqCst));
}
