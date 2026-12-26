//! Planning a queued download's files a second time, for fresh links.
//!
//! This is the default behind `MediaSource::refresh_download_plan`. It uses only what every
//! adapter already offers, and what a persisted plan already says: the quality choice id and
//! the ids, containers and sizes of its assets.

use crate::{
    CoreError, DownloadPlan, DownloadPlanAsset, ErrorKind, MediaInfo, MediaKind, MediaSource,
    StreamRole,
};
use std::path::Path;

pub(crate) fn extension(relative_path: &str) -> &str {
    Path::new(relative_path)
        .extension()
        .and_then(|extension| extension.to_str())
        .unwrap_or_default()
}

fn extra_track_id(asset: &DownloadPlanAsset) -> Option<String> {
    crate::extra_audio_identity(asset.kind, &asset.asset_id).map(|identity| identity.track_id)
}

/// Whether `fresh` describes the asset `previous` does: the same track or format, of the
/// same kind, in the same container. Sizes may differ; the caller restarts such a file.
pub(crate) fn same_asset(previous: &DownloadPlanAsset, fresh: &DownloadPlanAsset) -> bool {
    let same_id = previous.asset_id == fresh.asset_id
        || extra_track_id(previous).is_some_and(|id| Some(id) == extra_track_id(fresh));
    same_id
        && previous.kind == fresh.kind
        && extension(&previous.relative_path) == extension(&fresh.relative_path)
}

/// For each asset of `previous`, in order: the same asset with a fresh link, or `None` when
/// the source no longer offers it.
pub(crate) async fn plan_again<S: MediaSource + ?Sized>(
    source: &S,
    media: &MediaInfo,
    previous: &DownloadPlan,
) -> Result<Vec<Option<DownloadPlanAsset>>, CoreError> {
    let fresh = if previous
        .assets
        .iter()
        .all(|asset| extra_track_id(asset).is_some())
    {
        // A download of extra languages alone adds them to a video saved earlier.
        let mut planned = Vec::new();
        for asset in &previous.assets {
            let track_id = extra_track_id(asset).unwrap_or_default();
            match source
                .plan_extra_audio_language(media, &track_id, extension(&asset.relative_path))
                .await
            {
                Ok(fresh) => planned.push(fresh),
                Err(error) if error.kind == ErrorKind::NoCompatibleFormat => {}
                Err(error) => return Err(error),
            }
        }
        planned
    } else if previous
        .assets
        .iter()
        .all(|asset| asset.kind == MediaKind::Subtitle)
    {
        // A download of subtitles alone adds them to a video saved earlier.
        let mut planned = Vec::new();
        for asset in &previous.assets {
            let track_id = crate::subtitle::subtitle_track_of(&asset.asset_id)
                .map(|(_, track_id)| track_id)
                .unwrap_or_default();
            match source.plan_subtitle(media, track_id).await {
                Ok(fresh) => planned.push(fresh),
                Err(error) if error.kind == ErrorKind::NoCompatibleFormat => {}
                Err(error) => return Err(error),
            }
        }
        planned
    } else {
        plan_whole_download(source, media, previous).await?.assets
    };
    Ok(previous
        .assets
        .iter()
        .map(|old| fresh.iter().find(|new| same_asset(old, new)).cloned())
        .collect())
}

/// The plan for the same quality, original audio, extra languages and subtitle track.
async fn plan_whole_download<S: MediaSource + ?Sized>(
    source: &S,
    media: &MediaInfo,
    previous: &DownloadPlan,
) -> Result<DownloadPlan, CoreError> {
    // Ask only for what is still listed, so that one dropped language does not lose the rest.
    let extras: Vec<String> = previous
        .assets
        .iter()
        .filter_map(extra_track_id)
        .filter(|id| {
            media.formats.iter().any(|format| {
                format
                    .audio
                    .as_ref()
                    .and_then(|audio| audio.track.as_ref())
                    .is_some_and(|track| &track.track_id == id)
            })
        })
        .collect();
    let subtitle = previous
        .assets
        .iter()
        .filter(|asset| asset.kind == MediaKind::Subtitle)
        // "subtitle:{language}:{track id}"
        .find_map(|asset| asset.asset_id.splitn(3, ':').nth(2))
        .filter(|id| media.subtitles.iter().any(|track| track.track_id == *id));
    // A separate original audio file may have been a format the viewer's choice named.
    // The plan does not keep its id, so it is found again by container and size.
    let has_video = previous.assets.iter().any(|a| a.kind == MediaKind::Video);
    let audio_only = previous.quality.audio_only;
    let original = previous.assets.iter().find(|asset| {
        (has_video || audio_only) && asset.asset_id == crate::ORIGINAL_AUDIO_ASSET_ID
    });
    let audio_format = original.and_then(|asset| {
        let same_container = || {
            media.formats.iter().filter(|format| {
                format.role == StreamRole::AudioOnly
                    && format.compatible_direct_play
                    && crate::is_original_audio(format)
                    && format.container == extension(&asset.relative_path)
            })
        };
        same_container()
            .find(|format| {
                asset.expected_bytes.is_some() && format.content_length == asset.expected_bytes
            })
            // With no video this file is the whole item: a stream in its container is
            // better than the default in another one, which would not replace it.
            .or_else(|| {
                same_container()
                    .max_by_key(|format| format.bitrate_bps.unwrap_or(0))
                    .filter(|_| audio_only)
            })
            .map(|format| format.format_id.as_str())
    });
    source
        .download_plan_with_audio_tracks(
            media,
            &previous.quality.choice_id,
            subtitle,
            audio_format,
            &extras,
        )
        .await
}
