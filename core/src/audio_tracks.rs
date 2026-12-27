//! Provider-independent helpers for audio language tracks (ADR 0008).

use crate::{AudioTrack, LocalAsset, MediaFormat, MediaInfo, MediaKind, StreamRole};

/// Asset id of an item's original audio file.
pub const ORIGINAL_AUDIO_ASSET_ID: &str = "audio";
const EXTRA_AUDIO_ASSET_PREFIX: &str = "audio:";

/// Language and track id of an extra audio language stored with a Library item.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct LocalAudioTrackIdentity {
    pub language: String,
    pub track_id: String,
}

/// True for a stream of the item's original audio: either the source has one audio track,
/// or this stream belongs to the track the source marks as the original.
#[must_use]
pub fn is_original_audio(format: &MediaFormat) -> bool {
    format
        .audio
        .as_ref()
        .and_then(|audio| audio.track.as_ref())
        .is_none_or(|track| track.is_original)
}

/// The stream planned as the item's audio when the user picks no audio format: the
/// highest-bitrate playable stream of the original. The download plan and the size the app
/// shows before downloading both use it.
#[must_use]
pub fn default_original_audio(formats: &[MediaFormat]) -> Option<&MediaFormat> {
    formats
        .iter()
        // A dub is only ever an extra track, even when its stream has a higher bitrate.
        .filter(|format| {
            format.role == StreamRole::AudioOnly
                && format.compatible_direct_play
                && is_original_audio(format)
        })
        .max_by_key(|format| (format.bitrate_bps.unwrap_or(0), &format.format_id))
}

/// The stream that carries an audio track beside the original: the same container as the
/// original where the source offers it, else the closest compatible stream; the highest
/// bitrate within that. Planning and the size shown before downloading both use it.
#[must_use]
pub(crate) fn audio_track_stream<'a>(
    formats: &'a [MediaFormat],
    track_id: &str,
    original_container: Option<&str>,
) -> Option<&'a MediaFormat> {
    formats
        .iter()
        .filter(|format| {
            format.role == StreamRole::AudioOnly
                && format.compatible_direct_play
                && format
                    .audio
                    .as_ref()
                    .and_then(|audio| audio.track.as_ref())
                    .is_some_and(|track| track.track_id == track_id)
        })
        .max_by_key(|format| {
            (
                Some(format.container.as_str()) == original_container,
                format.bitrate_bps.unwrap_or(0),
                &format.format_id,
            )
        })
}

/// The size of the stream that carries `track_id` beside an original in each audio container:
/// what planning fetches for it (`audio_track_stream`), which depends on that container. The
/// containers are the two the app plays, and any other the source offers audio in.
#[must_use]
pub(crate) fn audio_track_sizes_by_container(
    formats: &[MediaFormat],
    track_id: &str,
) -> Vec<(String, Option<u64>)> {
    let containers: std::collections::BTreeSet<&str> = formats
        .iter()
        .filter(|format| format.role == StreamRole::AudioOnly && format.compatible_direct_play)
        .map(|format| format.container.as_str())
        .chain(["m4a", "webm"])
        .collect();
    containers
        .into_iter()
        .filter_map(|container| {
            audio_track_stream(formats, track_id, Some(container))
                .map(|stream| (container.to_owned(), stream.content_length))
        })
        .collect()
}

/// The audio languages a source offers, original first. Empty when the source has a single
/// audio track, so the app shows no language choice for it.
///
/// Each size is that of the stream a download fetches when the original keeps its default
/// format. An original in another container (a format picked by name, or the one a saved
/// video already has) brings the languages in that container where offered:
/// `audio_track_sizes_by_container` states those sizes.
#[must_use]
pub fn available_audio_tracks(media: &MediaInfo) -> Vec<AudioTrack> {
    let original = default_original_audio(&media.formats);
    let original_container = original.map(|format| format.container.as_str());
    let mut tracks: Vec<AudioTrack> = Vec::new();
    for format in &media.formats {
        if format.role != StreamRole::AudioOnly || !format.compatible_direct_play {
            continue;
        }
        let Some(audio) = format.audio.as_ref() else {
            continue;
        };
        let Some(track) = audio.track.as_ref() else {
            continue;
        };
        if tracks
            .iter()
            .any(|existing| existing.track_id == track.track_id)
        {
            continue;
        }
        // The original's file is the item's default audio, not chosen like a language.
        let downloaded = original
            .filter(|original| {
                original
                    .audio
                    .as_ref()
                    .and_then(|audio| audio.track.as_ref())
                    .is_some_and(|chosen| chosen.track_id == track.track_id)
            })
            .or_else(|| audio_track_stream(&media.formats, &track.track_id, original_container));
        tracks.push(AudioTrack {
            track_id: track.track_id.clone(),
            language: audio
                .language
                .clone()
                .unwrap_or_else(|| track.track_id.clone()),
            display_name: track.display_name.clone(),
            is_original: track.is_original,
            estimated_bytes: downloaded.and_then(|stream| stream.content_length),
        });
    }
    tracks.sort_by(|a, b| {
        b.is_original
            .cmp(&a.is_original)
            .then_with(|| a.display_name.cmp(&b.display_name))
            .then_with(|| a.track_id.cmp(&b.track_id))
    });
    tracks
}

/// Asset id for an extra audio language. It carries the language and the track id, as
/// subtitle asset ids do, so no provider URL or name has to be stored with the item.
#[must_use]
pub fn extra_audio_asset_id(language: &str, track_id: &str) -> String {
    format!("{EXTRA_AUDIO_ASSET_PREFIX}{language}:{track_id}")
}

/// The identity of an extra audio language asset; `None` for the original audio and for
/// every other kind of asset.
#[must_use]
pub fn local_audio_track_identity(asset: &LocalAsset) -> Option<LocalAudioTrackIdentity> {
    extra_audio_identity(asset.kind, &asset.asset_id)
}

/// The same check on a kind and asset id, for a planned asset that is not stored yet.
#[must_use]
pub fn extra_audio_identity(kind: MediaKind, asset_id: &str) -> Option<LocalAudioTrackIdentity> {
    if kind != MediaKind::Audio {
        return None;
    }
    let remainder = asset_id.strip_prefix(EXTRA_AUDIO_ASSET_PREFIX)?;
    let (language, track_id) = remainder.split_once(':')?;
    if language.is_empty() || track_id.is_empty() {
        return None;
    }
    Some(LocalAudioTrackIdentity {
        language: language.into(),
        track_id: track_id.into(),
    })
}

/// A download of one extra audio language for an item that is already in the Library.
/// The worker creates one when a language fails while the rest of a download succeeds,
/// so the language can be retried without touching the item.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct AudioLanguageJob {
    pub item_id: String,
    pub asset_id: String,
    pub language: String,
    pub track_id: String,
}

/// Job id of an audio language download: the asset id, `@`, then the item id. An item id
/// is a source link or an opaque id, and neither starts with `audio:`.
#[must_use]
pub fn audio_language_job_id(item_id: &str, asset_id: &str) -> String {
    format!("{asset_id}@{item_id}")
}

#[must_use]
pub fn parse_audio_language_job_id(job_id: &str) -> Option<AudioLanguageJob> {
    let (asset_id, item_id) = job_id.split_once('@')?;
    let identity = extra_audio_identity(MediaKind::Audio, asset_id)?;
    let token = |value: &str| {
        value
            .chars()
            .all(|c| c.is_ascii_alphanumeric() || matches!(c, '.' | '-' | '_'))
    };
    if item_id.is_empty() || !token(&identity.language) || !token(&identity.track_id) {
        return None;
    }
    Some(AudioLanguageJob {
        item_id: item_id.into(),
        asset_id: asset_id.into(),
        language: identity.language,
        track_id: identity.track_id,
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{AudioFormat, AudioTrackIdentity, SourceIdentity};

    fn audio(id: &str, track: Option<(&str, &str, bool)>, bitrate: u64, bytes: u64) -> MediaFormat {
        MediaFormat {
            format_id: id.into(),
            container: "m4a".into(),
            mime_type: Some("audio/mp4".into()),
            role: StreamRole::AudioOnly,
            bitrate_bps: Some(bitrate),
            content_length: Some(bytes),
            video: None,
            audio: Some(AudioFormat {
                codec: "aac".into(),
                bitrate_bps: Some(bitrate),
                channels: Some(2),
                language: track.map(|(id, _, _)| id.split('.').next().unwrap().to_owned()),
                track: track.map(|(id, name, original)| AudioTrackIdentity {
                    track_id: id.into(),
                    display_name: name.into(),
                    is_original: original,
                }),
            }),
            compatible_direct_play: true,
        }
    }

    fn media(formats: Vec<MediaFormat>) -> MediaInfo {
        MediaInfo {
            source: SourceIdentity::new("fixture", "one"),
            title: "Example".into(),
            duration_ms: None,
            thumbnail_url: None,
            formats,
            subtitles: Vec::new(),
        }
    }

    #[test]
    fn single_track_source_offers_no_language_choice() {
        let media = media(vec![audio("140", None, 128_000, 10)]);
        assert!(available_audio_tracks(&media).is_empty());
        assert!(is_original_audio(&media.formats[0]));
    }

    #[test]
    fn tracks_list_the_original_first_with_the_size_of_the_best_stream() {
        let media = media(vec![
            audio("139@fr.4", Some(("fr.4", "French", false)), 48_000, 100),
            audio("140@fr.4", Some(("fr.4", "French", false)), 128_000, 300),
            audio("140@en.4", Some(("en.4", "English", false)), 128_000, 310),
            audio(
                "140@en.5",
                Some(("en.5", "English descriptive", false)),
                128_000,
                320,
            ),
            audio("140", Some(("ko.2", "Korean", true)), 128_000, 330),
        ]);
        let tracks = available_audio_tracks(&media);
        let summary: Vec<_> = tracks
            .iter()
            .map(|track| {
                (
                    track.track_id.as_str(),
                    track.language.as_str(),
                    track.is_original,
                    track.estimated_bytes,
                )
            })
            .collect();
        assert_eq!(
            summary,
            vec![
                ("ko.2", "ko", true, Some(330)),
                ("en.4", "en", false, Some(310)),
                ("en.5", "en", false, Some(320)),
                ("fr.4", "fr", false, Some(300)),
            ]
        );
        assert!(!is_original_audio(&media.formats[0]));
        assert!(is_original_audio(&media.formats[4]));
    }

    #[test]
    fn the_default_audio_is_the_best_playable_stream_of_the_original() {
        let mut unplayable = audio("999", None, 512_000, 1);
        unplayable.compatible_direct_play = false;
        let formats = [
            audio("140", Some(("ko.2", "Korean", true)), 128_000, 330),
            audio("251", Some(("ko.2", "Korean", true)), 128_000, 340),
            audio("139", Some(("ko.2", "Korean", true)), 48_000, 100),
            audio("141@fr.4", Some(("fr.4", "French", false)), 256_000, 900),
            unplayable,
        ];
        assert_eq!(
            default_original_audio(&formats).map(|format| format.format_id.as_str()),
            Some("251")
        );
        assert_eq!(default_original_audio(&formats[3..]), None);
    }

    #[test]
    fn extra_audio_asset_ids_round_trip_and_the_original_has_no_track_identity() {
        let asset = |id: &str, kind| LocalAsset {
            audio_label: None,
            asset_id: id.into(),
            kind,
            relative_path: "items/one/audio/en.4.m4a".into(),
            bytes: 1,
            sha256: None,
            mime_type: None,
        };
        let id = extra_audio_asset_id("pt-BR", "pt-BR.3");
        assert_eq!(id, "audio:pt-BR:pt-BR.3");
        assert_eq!(
            local_audio_track_identity(&asset(&id, MediaKind::Audio)),
            Some(LocalAudioTrackIdentity {
                language: "pt-BR".into(),
                track_id: "pt-BR.3".into(),
            })
        );
        assert_eq!(
            local_audio_track_identity(&asset(ORIGINAL_AUDIO_ASSET_ID, MediaKind::Audio)),
            None
        );
        assert_eq!(
            local_audio_track_identity(&asset(&id, MediaKind::Video)),
            None
        );
        assert_eq!(
            local_audio_track_identity(&asset("audio::x", MediaKind::Audio)),
            None
        );
    }

    #[test]
    fn a_track_is_sized_from_the_stream_in_the_originals_container() {
        let stream = |id: &str, track: &str, original, container: &str, bitrate, bytes| {
            let mut stream = audio(id, Some((track, track, original)), bitrate, bytes);
            stream.container = container.into();
            stream
        };
        let sizes = |formats: Vec<MediaFormat>| -> Vec<Option<u64>> {
            available_audio_tracks(&media(formats))
                .into_iter()
                .map(|track| track.estimated_bytes)
                .collect()
        };
        let offered = |original_bitrate| {
            vec![
                stream("140", "ko", true, "m4a", original_bitrate, 1),
                stream("251", "ko", true, "webm", 140_000, 2),
                stream("140-fr", "fr", false, "m4a", 130_000, 3),
                stream("251-fr", "fr", false, "webm", 160_000, 4),
            ]
        };
        // The original is M4A, so French is too, although its Opus stream is larger.
        assert_eq!(sizes(offered(150_000)), [Some(1), Some(3)]);
        // The original is Opus, so French is too.
        assert_eq!(sizes(offered(128_000)), [Some(2), Some(4)]);
    }

    #[test]
    fn an_audio_language_job_id_round_trips_and_ordinary_ids_are_not_mistaken_for_one() {
        let item = "https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=1@2";
        let job_id = audio_language_job_id(item, &extra_audio_asset_id("pt-BR", "pt-BR.3"));
        assert_eq!(
            parse_audio_language_job_id(&job_id),
            Some(AudioLanguageJob {
                item_id: item.into(),
                asset_id: "audio:pt-BR:pt-BR.3".into(),
                language: "pt-BR".into(),
                track_id: "pt-BR.3".into(),
            })
        );
        for ordinary in [
            item,
            "job-1",
            "audio",
            "audio@item",
            "audio:fr:fr.4",
            "audio:fr:fr.4@",
            "audio::fr.4@item",
            "audio:fr:../x@item",
            "video:fr:fr.4@item",
        ] {
            assert_eq!(parse_audio_language_job_id(ordinary), None, "{ordinary}");
        }
    }
}
