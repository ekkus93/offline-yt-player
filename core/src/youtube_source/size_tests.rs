//! FIX-31: the size the app is given for a download against the bytes the download fetches.
//!
//! The production YouTube adapter resolves and plans; only its network fetch is replaced by
//! the streams a loopback server serves. The real engine then downloads every planned file.

use super::*;
use crate::{DownloadEngine, DownloadPolicy, FfiMediaSummary, TransferRequest};
use std::collections::BTreeMap;
use std::sync::atomic::AtomicBool;
use std::thread;
use tiny_http::{Response, Server};

const PAGE: &str = "https://www.youtube.com/watch?v=abcdefghijk";

// The sizes are all different, so that no stream can stand in for another.
const VIDEO: usize = 300_000;
const M4A: usize = 120_000;
const WEBM: usize = 150_000;
const FRENCH_M4A: usize = 90_000;
const FRENCH_WEBM: usize = 110_000;
/// German comes in one container only.
const GERMAN_WEBM: usize = 70_000;

/// Serves as many bytes as the last path segment says.
fn serve() -> String {
    let server = Server::http("127.0.0.1:0").unwrap();
    let address = format!("http://{}", server.server_addr());
    thread::spawn(move || {
        for request in server.incoming_requests() {
            let size: usize = request.url().rsplit('/').next().unwrap().parse().unwrap();
            let _ = request.respond(Response::from_data(vec![7_u8; size]));
        }
    });
    address
}

/// `(itag, container, language track, original, bitrate, bytes)`
type Audio = (&'static str, &'static str, &'static str, bool, u64, usize);

fn source(address: &str, stated: bool) -> YouTubeSource {
    // The webm original has the highest bitrate, so it is the default beside an MP4 video.
    let audio: [Audio; 5] = [
        ("140", "m4a", "ko.2", true, 128, M4A),
        ("251", "webm", "ko.2", true, 160, WEBM),
        ("140@fr.4", "m4a", "fr.4", false, 128, FRENCH_M4A),
        ("251@fr.4", "webm", "fr.4", false, 160, FRENCH_WEBM),
        ("251@de.1", "webm", "de.1", false, 160, GERMAN_WEBM),
    ];
    let stream = |id: &str, container: &str, bitrate: u64, size: usize| ExtractedStream {
        id: id.into(),
        url: format!("{address}/{id}/{size}"),
        container: container.into(),
        mime_type: None,
        bitrate_bps: Some(bitrate),
        content_length: stated.then_some(size as u64),
        width: None,
        height: None,
        fps: None,
        video_codec: None,
        audio_codec: Some(if container == "webm" { "opus" } else { "aac" }.into()),
        audio_channels: Some(2),
        audio_track: None,
        drc: false,
    };
    let mut video = stream("137", "mp4", 1_000, VIDEO);
    (video.width, video.height, video.audio_codec) = (Some(1920), Some(1080), None);
    video.video_codec = Some("h264".into());
    let mut streams = vec![video];
    streams.extend(
        audio.into_iter().map(
            |(id, container, track, original, bitrate, size)| ExtractedStream {
                audio_track: Some(ExtractedAudioTrack {
                    id: track.into(),
                    language: track[..2].into(),
                    display_name: track.into(),
                    is_original: original,
                }),
                ..stream(id, container, bitrate, size)
            },
        ),
    );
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

fn block<T>(future: impl std::future::Future<Output = T>) -> T {
    futures::executor::block_on(future)
}

/// Downloads every file of `plan` and returns the bytes that arrived, by asset id.
fn fetched(plan: &DownloadPlan) -> BTreeMap<String, u64> {
    let directory = tempfile::tempdir().unwrap();
    let engine = DownloadEngine::new(directory.path(), DownloadPolicy::default()).unwrap();
    plan.assets
        .iter()
        .map(|asset| {
            let result = engine
                .transfer(
                    &TransferRequest {
                        url: asset.url.clone(),
                        relative_path: asset.relative_path.clone(),
                        expected_bytes: asset.expected_bytes,
                        expected_sha256: None,
                    },
                    &AtomicBool::new(false),
                )
                .unwrap();
            let on_disk = std::fs::metadata(directory.path().join(&asset.relative_path)).unwrap();
            assert_eq!(on_disk.len(), result.bytes);
            (asset.asset_id.clone(), result.bytes)
        })
        .collect()
}

/// What the summary says `track` costs beside an original audio file in `container`.
fn shown_beside(summary: &FfiMediaSummary, track: &str, container: &str) -> Option<u64> {
    let track = summary
        .audio_tracks
        .iter()
        .find(|offered| offered.track_id == track)
        .unwrap();
    track
        .container_sizes
        .iter()
        .find(|size| size.container == container)
        .unwrap_or_else(|| panic!("no size beside {container}"))
        .estimated_bytes
}

fn shown_format(summary: &FfiMediaSummary, format_id: &str) -> Option<u64> {
    summary
        .audio_options
        .iter()
        .find(|option| option.format_id == format_id)
        .unwrap()
        .estimated_bytes
}

/// Every planned file's size, as given to the app, is the number of bytes that arrive.
#[test]
fn shown_sizes_are_the_fetched_bytes_for_default_and_alternate_containers() {
    let source = source(&serve(), true);
    let media = block(source.resolve(PAGE)).unwrap();
    let summary = FfiMediaSummary::from(&media);
    let choices = block(source.choices(&media)).unwrap();
    let extras = ["fr.4".to_owned(), "de.1".to_owned()];
    let default_format = &summary
        .audio_options
        .iter()
        .find(|option| option.is_default)
        .unwrap()
        .format_id;
    assert_eq!(default_format, "251");

    let mut wrong = Vec::new();
    for (choice_id, selected, container) in [
        ("format:137", None, "webm"),
        ("format:137", Some("251"), "webm"),
        ("format:137", Some("140"), "m4a"),
        (AUDIO_ONLY_CHOICE_ID, None, "webm"),
        (AUDIO_ONLY_CHOICE_ID, Some("140"), "m4a"),
    ] {
        let plan = block(
            source.download_plan_with_audio_tracks(&media, choice_id, None, selected, &extras),
        )
        .unwrap();
        let actual = fetched(&plan);
        let audio_only = choice_id == AUDIO_ONLY_CHOICE_ID;
        // The plan's own figure for "Audio only" is that of the format it fetches.
        if audio_only {
            assert_eq!(plan.quality.estimated_bytes, Some(actual["audio"]));
        }
        let original = shown_format(&summary, selected.unwrap_or(default_format));
        let mut shown = BTreeMap::from([
            ("audio".to_owned(), original),
            (
                "audio:fr:fr.4".to_owned(),
                shown_beside(&summary, "fr.4", container),
            ),
            (
                "audio:de:de.1".to_owned(),
                shown_beside(&summary, "de.1", container),
            ),
        ]);
        if !audio_only {
            let quality = choices.iter().find(|c| c.choice_id == choice_id).unwrap();
            shown.insert("video".to_owned(), quality.estimated_bytes);
        }
        assert_eq!(actual.len(), shown.len());
        for (asset, bytes) in actual {
            if shown[&asset] != Some(bytes) {
                wrong.push(format!(
                    "{choice_id} {selected:?} {asset}: shown {:?}, fetched {bytes}",
                    shown[&asset]
                ));
            }
        }
    }
    assert!(wrong.is_empty(), "{wrong:#?}");
}

/// A language added later follows the stored original's container, which need not be the
/// one the source defaults to now.
#[test]
fn a_language_added_later_states_the_size_beside_the_stored_original() {
    let source = source(&serve(), true);
    let media = block(source.resolve(PAGE)).unwrap();
    let summary = FfiMediaSummary::from(&media);
    let mut wrong = Vec::new();
    for container in ["m4a", "webm"] {
        for track in ["fr.4", "de.1"] {
            let asset = block(source.plan_extra_audio_language(&media, track, container)).unwrap();
            let plan = DownloadPlan {
                source: media.source.clone(),
                title: media.title.clone(),
                duration_ms: media.duration_ms,
                quality: block(source.choices(&media)).unwrap().remove(0),
                assets: vec![asset],
            };
            let bytes = fetched(&plan).into_values().next().unwrap();
            let shown = shown_beside(&summary, track, container);
            if shown != Some(bytes) {
                wrong.push(format!(
                    "{track} beside {container}: shown {shown:?}, fetched {bytes}"
                ));
            }
        }
    }
    assert!(wrong.is_empty(), "{wrong:#?}");
}

#[test]
fn an_unstated_size_is_given_as_none_and_does_not_stop_the_download() {
    let source = source(&serve(), false);
    let media = block(source.resolve(PAGE)).unwrap();
    let summary = FfiMediaSummary::from(&media);
    assert!(summary.audio_tracks.iter().all(|track| {
        track.estimated_bytes.is_none()
            && track
                .container_sizes
                .iter()
                .all(|size| size.estimated_bytes.is_none())
    }));
    let plan = block(source.download_plan_with_audio_tracks(
        &media,
        "format:137",
        None,
        Some("140"),
        &["fr.4".to_owned()],
    ))
    .unwrap();
    assert!(
        plan.assets
            .iter()
            .all(|asset| asset.expected_bytes.is_none())
    );
    assert_eq!(fetched(&plan)["audio:fr:fr.4"], FRENCH_M4A as u64);
}

/// The space check before a file is that of the stream the plan fetches: here only the
/// language beside an m4a original is too large for the device, the default one is not.
#[test]
fn the_free_space_check_uses_the_planned_containers_size() {
    let mut source = source(&serve(), true);
    let extraction = source.extraction.as_mut().unwrap();
    for stream in &mut extraction.streams {
        if stream.id == "140@fr.4" {
            stream.content_length = Some(i64::MAX as u64);
        }
    }
    let media = block(source.resolve(PAGE)).unwrap();
    let directory = tempfile::tempdir().unwrap();
    let engine = DownloadEngine::new(
        directory.path(),
        DownloadPolicy {
            max_asset_bytes: u64::MAX,
            ..DownloadPolicy::default()
        },
    )
    .unwrap();
    let preflight = |selected: Option<&str>| {
        let plan = block(source.download_plan_with_audio_tracks(
            &media,
            "format:137",
            None,
            selected,
            &["fr.4".to_owned()],
        ))
        .unwrap();
        let french = plan.assets.last().unwrap();
        engine.transfer(
            &TransferRequest {
                url: french.url.clone(),
                relative_path: french.relative_path.clone(),
                expected_bytes: french.expected_bytes,
                expected_sha256: None,
            },
            &AtomicBool::new(false),
        )
    };
    assert_eq!(preflight(None).unwrap().bytes, FRENCH_WEBM as u64);
    assert_eq!(
        preflight(Some("140")).unwrap_err().kind,
        ErrorKind::InsufficientStorage
    );
}
