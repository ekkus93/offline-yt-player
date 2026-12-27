use super::*;
use std::sync::Mutex;

/// A loopback server that records every `Range` header it sees. With `honor_range` it answers
/// bounded (or open-ended) ranges with `206`; without it, it ignores `Range` like a plain server.
struct RangeServer {
    address: String,
    ranges: Arc<Mutex<Vec<String>>>,
    stop: Arc<AtomicBool>,
    handle: Option<thread::JoinHandle<()>>,
}

impl RangeServer {
    fn start(body: Vec<u8>, honor_range: bool) -> Self {
        let server = Server::http("127.0.0.1:0").unwrap();
        let address = format!("http://{}/media", server.server_addr());
        let ranges = Arc::new(Mutex::new(Vec::new()));
        let stop = Arc::new(AtomicBool::new(false));
        let (ranges_thread, stop_thread) = (Arc::clone(&ranges), Arc::clone(&stop));
        let handle = thread::spawn(move || {
            while !stop_thread.load(Ordering::Relaxed) {
                let Ok(Some(request)) = server.recv_timeout(Duration::from_millis(50)) else {
                    continue;
                };
                let range = request
                    .headers()
                    .iter()
                    .find(|header| header.field.equiv("Range"))
                    .map(|header| header.value.as_str().to_string());
                ranges_thread
                    .lock()
                    .unwrap()
                    .push(range.clone().unwrap_or_else(|| "none".into()));
                match range.filter(|_| honor_range) {
                    Some(range) => {
                        let spec = range.strip_prefix("bytes=").unwrap();
                        let (first, last) = spec.split_once('-').unwrap();
                        let first: usize = first.parse().unwrap();
                        let last: usize =
                            last.parse().unwrap_or(body.len() - 1).min(body.len() - 1);
                        let mut response = TinyResponse::from_data(body[first..=last].to_vec())
                            .with_status_code(StatusCode(206));
                        response.add_header(
                            Header::from_bytes(
                                b"Content-Range".as_slice(),
                                format!("bytes {first}-{last}/{}", body.len()),
                            )
                            .unwrap(),
                        );
                        request.respond(response).unwrap();
                    }
                    None => request
                        .respond(TinyResponse::from_data(body.clone()))
                        .unwrap(),
                }
            }
        });
        Self {
            address,
            ranges,
            stop,
            handle: Some(handle),
        }
    }

    fn ranges(&self) -> Vec<String> {
        self.ranges.lock().unwrap().clone()
    }
}

impl Drop for RangeServer {
    fn drop(&mut self) {
        self.stop.store(true, Ordering::Relaxed);
        if let Some(handle) = self.handle.take() {
            handle.join().unwrap();
        }
    }
}

fn body(len: usize) -> Vec<u8> {
    (0..len).map(|index| (index % 251) as u8).collect()
}

fn engine(root: &Path, chunk: u64) -> DownloadEngine {
    let mut engine = DownloadEngine::new(root, DownloadPolicy::default()).unwrap();
    engine.test_range_chunk_bytes = Some(chunk);
    engine
}

fn request(url: &str, bytes: u64) -> TransferRequest {
    TransferRequest {
        url: url.into(),
        relative_path: "items/x/video.mp4".into(),
        expected_bytes: Some(bytes),
        expected_sha256: None,
    }
}

#[test]
fn a_known_size_asset_is_fetched_in_bounded_ranges() {
    let data = body(25_000);
    let server = RangeServer::start(data.clone(), true);
    let root = tempfile::tempdir().unwrap();
    let mut seen = Vec::new();
    let result = engine(root.path(), 10_000)
        .transfer_with_progress(
            &request(&server.address, 25_000),
            &AtomicBool::new(false),
            |total| {
                seen.push(total);
                Ok(())
            },
        )
        .unwrap();
    assert_eq!(result.bytes, 25_000);
    assert!(!result.resumed);
    assert_eq!(
        fs::read(root.path().join("items/x/video.mp4")).unwrap(),
        data
    );
    assert_eq!(
        server.ranges(),
        ["bytes=0-9999", "bytes=10000-19999", "bytes=20000-24999"]
    );
    assert_eq!(seen.last(), Some(&25_000));
    assert!(seen.windows(2).all(|pair| pair[0] < pair[1]));
    assert!(!root.path().join("items/x/.video.mp4.partial").exists());
}

#[test]
fn a_leftover_partial_without_validators_is_discarded_and_the_asset_refetched() {
    let data = body(25_000);
    let server = RangeServer::start(data.clone(), true);
    let root = tempfile::tempdir().unwrap();
    let directory = root.path().join("items/x");
    fs::create_dir_all(&directory).unwrap();
    // Wrong bytes: it cannot be shown to match what the server serves now.
    fs::write(directory.join(".video.mp4.partial"), vec![9_u8; 12_345]).unwrap();
    let result = engine(root.path(), 10_000)
        .transfer(&request(&server.address, 25_000), &AtomicBool::new(false))
        .unwrap();
    assert!(!result.resumed);
    assert_eq!(fs::read(directory.join("video.mp4")).unwrap(), data);
    assert_eq!(
        server.ranges(),
        ["bytes=0-9999", "bytes=10000-19999", "bytes=20000-24999"]
    );
}

#[test]
fn a_server_that_ignores_range_is_served_by_a_single_ordinary_transfer() {
    let data = body(25_000);
    let server = RangeServer::start(data.clone(), false);
    let root = tempfile::tempdir().unwrap();
    let result = engine(root.path(), 10_000)
        .transfer(&request(&server.address, 25_000), &AtomicBool::new(false))
        .unwrap();
    assert_eq!(result.bytes, 25_000);
    assert_eq!(
        fs::read(root.path().join("items/x/video.mp4")).unwrap(),
        data
    );
    // The probing range request's whole-asset answer is used; no second request is made.
    assert_eq!(server.ranges(), ["bytes=0-9999"]);
}

#[test]
fn small_or_unsized_assets_do_not_use_ranges() {
    let data = body(5_000);
    let server = RangeServer::start(data.clone(), true);
    let root = tempfile::tempdir().unwrap();
    engine(root.path(), 10_000)
        .transfer(&request(&server.address, 5_000), &AtomicBool::new(false))
        .unwrap();
    let mut unsized_request = request(&server.address, 5_000);
    unsized_request.expected_bytes = None;
    unsized_request.relative_path = "items/y/video.mp4".into();
    engine(root.path(), 1_000)
        .transfer(&unsized_request, &AtomicBool::new(false))
        .unwrap();
    assert_eq!(server.ranges(), ["none", "none"]);
}

#[test]
fn a_range_answer_for_the_wrong_bytes_is_an_integrity_failure() {
    // Serves bytes 0-9999 for every request, whatever was asked.
    let server = Server::http("127.0.0.1:0").unwrap();
    let url = format!("http://{}/media", server.server_addr());
    let stop = Arc::new(AtomicBool::new(false));
    let stop_thread = Arc::clone(&stop);
    let handle = thread::spawn(move || {
        while !stop_thread.load(Ordering::Relaxed) {
            let Ok(Some(request)) = server.recv_timeout(Duration::from_millis(50)) else {
                continue;
            };
            let mut response =
                TinyResponse::from_data(vec![7_u8; 10_000]).with_status_code(StatusCode(206));
            response.add_header(
                Header::from_bytes(b"Content-Range".as_slice(), "bytes 0-9999/25000").unwrap(),
            );
            request.respond(response).unwrap();
        }
    });
    let root = tempfile::tempdir().unwrap();
    let error = engine(root.path(), 10_000)
        .transfer(&request(&url, 25_000), &AtomicBool::new(false))
        .unwrap_err();
    stop.store(true, Ordering::Relaxed);
    handle.join().unwrap();
    // The first chunk is right; the second asks for 10000-19999 but is answered 0-9999.
    assert_eq!(error.kind, ErrorKind::IntegrityFailure);
    assert!(error.retryable);
    assert!(!root.path().join("items/x/video.mp4").exists());
}

#[test]
fn cancel_stops_between_chunks_and_keeps_the_partial_for_resume() {
    let data = body(25_000);
    let server = RangeServer::start(data, true);
    let root = tempfile::tempdir().unwrap();
    let cancel = AtomicBool::new(false);
    let error = engine(root.path(), 10_000)
        .transfer_with_progress(&request(&server.address, 25_000), &cancel, |total| {
            if total >= 10_000 {
                cancel.store(true, Ordering::Relaxed);
            }
            Ok(())
        })
        .unwrap_err();
    assert_eq!(error.kind, ErrorKind::Canceled);
    let partial = root.path().join("items/x/.video.mp4.partial");
    assert!(fs::metadata(partial).unwrap().len() >= 10_000);
    assert!(!root.path().join("items/x/video.mp4").exists());
}

#[test]
fn a_staged_ranged_transfer_stays_in_the_partial_and_leaves_the_destination() {
    let data = body(25_000);
    let server = RangeServer::start(data.clone(), true);
    let root = tempfile::tempdir().unwrap();
    let destination = root.path().join("items/x/video.mp4");
    fs::create_dir_all(destination.parent().unwrap()).unwrap();
    fs::write(&destination, b"kept").unwrap();

    let result = engine(root.path(), 10_000)
        .transfer_to(
            &request(&server.address, 25_000),
            &AtomicBool::new(false),
            |_| Ok(()),
            Delivery::Stage,
        )
        .unwrap();

    assert_eq!(result.bytes, 25_000);
    assert_eq!(fs::read(&destination).unwrap(), b"kept");
    assert_eq!(fs::read(partial_path(&destination)).unwrap(), data);
}
