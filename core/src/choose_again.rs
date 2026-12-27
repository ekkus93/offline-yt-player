//! Choosing again for a whole-video download whose selected stream is gone (ADR 0008).
//!
//! The files already saved are kept, files whose stream is still offered only get fresh links,
//! and the viewer picks a replacement for the rest. [`download_choices`] changes nothing.
//! [`choose_download_again`] reads the source afresh and writes only if the download is still
//! the one the viewer was shown.
//!
//! A download of one audio language or subtitle file is not handled here: its Retry resolves
//! that file afresh.

use crate::persistence::{PlanReplacement, StoppedPlan};
use crate::{
    CoreError, DownloadEngine, DownloadPlan, DownloadPlanAsset, DownloadPolicy, DownloadState,
    DurableDownloadSnapshot, ErrorKind, LibraryStore, MediaFormat, MediaInfo, MediaKind,
    MediaSource, ORIGINAL_AUDIO_ASSET_ID, StreamRole,
};
use futures::executor::block_on;
use sha2::{Digest, Sha256};
use std::collections::{HashMap, HashSet};
use std::path::{Path, PathBuf};
use std::sync::Arc;

/// The option id of "No subtitles".
pub const NO_SUBTITLES_OPTION: &str = "";

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiPlanFileKind {
    Video,
    OriginalAudio,
    AudioLanguage,
    Subtitles,
}

/// One file of a download.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiPlanFile {
    pub kind: FfiPlanFileKind,
    /// Of an audio or subtitle track, where the plan names it.
    pub language: Option<String>,
    pub name: Option<String>,
    /// The saved size of a kept file, the expected size of one still to download.
    pub bytes: Option<u64>,
}

/// One replacement the source offers for a missing file.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiStreamOption {
    /// Names the stream under any link. Hand it back in an `FfiStreamSelection`.
    pub option_id: String,
    pub video_height: Option<u32>,
    pub container: Option<String>,
    pub codec: Option<String>,
    pub bitrate_bps: Option<u64>,
    pub language: Option<String>,
    pub name: Option<String>,
    pub auto_generated: bool,
    /// Download size, where the source states it.
    pub bytes: Option<u64>,
    /// This video has no sound of its own, so the original audio is downloaded with it.
    pub adds_audio: bool,
    /// The size of that audio, where the source states it.
    pub added_audio_bytes: Option<u64>,
}

/// A file that can only go on with another stream. No options means the source offers nothing
/// that works with the files the download keeps.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiMissingPiece {
    pub piece_id: String,
    pub file: FfiPlanFile,
    pub options: Vec<FfiStreamOption>,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiStreamSelection {
    pub piece_id: String,
    pub option_id: String,
}

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct FfiDownloadChoices {
    /// What the viewer is shown; absent with no error when there is nothing to choose again
    /// for this download any more.
    pub revision: Option<String>,
    pub title: String,
    pub missing: Vec<FfiMissingPiece>,
    /// Saved files, checked by size and SHA-256, which are not downloaded again.
    pub kept: Vec<FfiPlanFile>,
    /// Files whose stream is still offered and which are downloaded as before.
    pub to_download: Vec<FfiPlanFile>,
    /// Audio languages whose stream is gone. Each becomes a download of its own, with Retry.
    pub on_their_own: Vec<FfiPlanFile>,
    pub error: Option<crate::ffi::FfiError>,
}

impl FfiDownloadChoices {
    fn nothing() -> Self {
        Self {
            revision: None,
            title: String::new(),
            missing: Vec::new(),
            kept: Vec::new(),
            to_download: Vec::new(),
            on_their_own: Vec::new(),
            error: None,
        }
    }

    pub(crate) fn failed(error: &CoreError) -> Self {
        Self {
            error: Some(crate::ffi::FfiError::from(error)),
            ..Self::nothing()
        }
    }
}

pub type SourceSelect<'a> = dyn FnOnce(&str) -> Result<Arc<dyn MediaSource>, CoreError> + 'a;

/// What becomes of one file of the plan.
enum Fate {
    /// Saved and verified; holds the saved size.
    Keep(u64),
    /// The same stream under a current link.
    Refresh(Box<DownloadPlanAsset>),
    Choose,
    /// An audio language whose stream is gone.
    OnItsOwn,
    /// Artwork: optional, and fetched by the link it has.
    Leave,
}

/// A replacement and the assets that fetch it: none for "No subtitles", a video with its
/// audio when the video has no sound of its own.
struct Replacement {
    option: FfiStreamOption,
    assets: Vec<DownloadPlanAsset>,
    quality: Option<crate::QualityChoice>,
    subtitle_track: Option<String>,
}

struct Survey {
    stored: StoppedPlan,
    plan: DownloadPlan,
    source: Arc<dyn MediaSource>,
    media: MediaInfo,
    fates: Vec<Fate>,
    options: HashMap<usize, Vec<Replacement>>,
}

/// What `job_id` still needs chosen, and what it keeps. `revision` is absent when there is
/// no such failed download.
pub fn download_choices(
    library: &LibraryStore,
    library_root: &Path,
    job_id: &str,
    select: impl FnOnce(&str) -> Result<Arc<dyn MediaSource>, CoreError>,
) -> Result<FfiDownloadChoices, CoreError> {
    let Some(mut survey) = survey(library, library_root, job_id, Box::new(select))? else {
        return Ok(FfiDownloadChoices::nothing());
    };
    let mut choices = FfiDownloadChoices {
        revision: Some(revision(&survey.stored)),
        title: survey.plan.title.clone(),
        ..FfiDownloadChoices::nothing()
    };
    for (index, (asset, fate)) in survey.plan.assets.iter().zip(&survey.fates).enumerate() {
        match fate {
            Fate::Keep(bytes) => choices.kept.push(plan_file(asset, Some(*bytes))),
            Fate::Refresh(fresh) => choices
                .to_download
                .push(plan_file(asset, fresh.expected_bytes)),
            Fate::OnItsOwn => choices
                .on_their_own
                .push(plan_file(asset, asset.expected_bytes)),
            Fate::Choose => choices.missing.push(FfiMissingPiece {
                piece_id: asset.asset_id.clone(),
                file: plan_file(asset, asset.expected_bytes),
                options: survey
                    .options
                    .remove(&index)
                    .unwrap_or_default()
                    .into_iter()
                    .map(|replacement| replacement.option)
                    .collect(),
            }),
            Fate::Leave => {}
        }
    }
    Ok(choices)
}

/// Writes the viewer's choice into `job_id` and queues it. `false` means the download is no
/// longer the one `revision` was read from, and nothing was written.
pub fn choose_download_again(
    library: &LibraryStore,
    library_root: &Path,
    job_id: &str,
    revision_shown: &str,
    selections: &[FfiStreamSelection],
    select: impl FnOnce(&str) -> Result<Arc<dyn MediaSource>, CoreError>,
) -> Result<bool, CoreError> {
    let Some(mut survey) = survey(library, library_root, job_id, Box::new(select))? else {
        return Ok(false);
    };
    if revision(&survey.stored) != revision_shown {
        return Ok(false);
    }
    let chosen: HashMap<&str, &str> = selections
        .iter()
        .map(|selection| (selection.piece_id.as_str(), selection.option_id.as_str()))
        .collect();
    let missing: HashSet<&str> = survey
        .plan
        .assets
        .iter()
        .zip(&survey.fates)
        .filter(|(_, fate)| matches!(fate, Fate::Choose))
        .map(|(asset, _)| asset.asset_id.as_str())
        .collect();
    if chosen.len() != selections.len() || chosen.keys().copied().collect::<HashSet<_>>() != missing
    {
        return Err(unavailable("What is missing has changed. Look again."));
    }

    // Everything new goes beside the video or audio already planned, inside the job's own
    // directory.
    let directory = survey
        .plan
        .assets
        .iter()
        .find(|asset| matches!(asset.kind, MediaKind::Video | MediaKind::Audio))
        .and_then(|asset| Path::new(&asset.relative_path).parent())
        .map(Path::to_path_buf)
        .ok_or_else(|| unavailable("This download has no media file to choose for."))?;

    let mut next = survey.plan.clone();
    next.assets.clear();
    let mut replaced = Vec::new();
    let mut rebind = Vec::new();
    let mut kept_bytes = 0_u64;
    for (index, (asset, fate)) in survey.plan.assets.iter().zip(&survey.fates).enumerate() {
        match fate {
            Fate::Keep(bytes) => {
                kept_bytes = kept_bytes.saturating_add(*bytes);
                next.assets.push(asset.clone());
            }
            Fate::OnItsOwn | Fate::Leave => next.assets.push(asset.clone()),
            Fate::Refresh(fresh) => {
                crate::security::validate_http_url(&fresh.url)?;
                let mut updated = asset.clone();
                updated.stream_identity.clone_from(&fresh.stream_identity);
                updated.url.clone_from(&fresh.url);
                updated.expected_bytes = fresh.expected_bytes;
                updated.expected_sha256.clone_from(&fresh.expected_sha256);
                updated.mime_type.clone_from(&fresh.mime_type);
                if fresh.expected_bytes == asset.expected_bytes
                    && fresh.expected_sha256 == asset.expected_sha256
                {
                    rebind.push((next.assets.len(), asset.url.clone()));
                }
                next.assets.push(updated);
            }
            Fate::Choose => {
                let option_id = chosen[asset.asset_id.as_str()];
                let replacement = survey
                    .options
                    .remove(&index)
                    .unwrap_or_default()
                    .into_iter()
                    .find(|replacement| replacement.option.option_id == option_id)
                    .ok_or_else(|| unavailable("That choice is no longer offered."))?;
                replaced.push((asset.asset_id.clone(), asset.relative_path.clone()));
                if let Some(quality) = replacement.quality {
                    next.quality = quality;
                }
                if let Some(track_id) = replacement.subtitle_track {
                    let planned = block_on(survey.source.plan_subtitle(&survey.media, &track_id))?;
                    next.assets.push(placed(planned, &directory)?);
                }
                for (position, mut planned) in replacement.assets.into_iter().enumerate() {
                    // The first takes the missing file's place; a second is the audio that
                    // goes with a video.
                    if position == 0 {
                        planned.asset_id.clone_from(&asset.asset_id);
                    }
                    next.assets.push(placed(planned, &directory)?);
                }
            }
        }
    }
    let mut ids = HashSet::new();
    let mut paths = HashSet::new();
    if !next.assets.iter().all(|asset| {
        ids.insert(asset.asset_id.as_str()) && paths.insert(asset.relative_path.as_str())
    }) {
        return Err(unavailable("These files cannot be saved together."));
    }
    crate::ffi_download_worker::validate_url_job_asset_ownership(job_id, &next.assets)?;

    let mut snapshot = survey.stored.snapshot.clone();
    snapshot.state = DownloadState::Queued;
    snapshot.attempt = 0;
    snapshot.retry_at_epoch_ms = None;
    snapshot.last_error = None;
    snapshot.bytes_downloaded = kept_bytes;
    snapshot.total_bytes = crate::worker::total_expected_bytes(&next.assets);

    let engine = DownloadEngine::new(library_root, DownloadPolicy::default())?;
    // Publication lock, then the store's connection, then its write transaction.
    let _publication = crate::publication::lock();
    // A partial may carry over only for the same stream; the server's validator then decides.
    // Should the write below not happen, the partial no longer matches and starts over.
    for (index, old_url) in &rebind {
        engine.rebind_partial(old_url, &next.assets[*index])?;
    }
    library.replace_chosen_plan(
        job_id,
        &PlanReplacement {
            plan: &next,
            snapshot: &snapshot,
            replaced: &replaced,
        },
        |stored| needs_choice(&stored.snapshot) && revision(stored) == revision_shown,
        // The replaced stream's file and partial go, so nothing is ever appended to them.
        |files| crate::deletion::delete_removed_download_files(library_root, job_id, files),
    )
}

fn needs_choice(snapshot: &DurableDownloadSnapshot) -> bool {
    snapshot.state == DownloadState::Failed
        && snapshot
            .last_error
            .as_ref()
            .is_some_and(|error| error.kind == ErrorKind::SelectionUnavailable)
}

/// Changes whenever the download is planned or claimed again.
fn revision(stored: &StoppedPlan) -> String {
    let mut hasher = Sha256::new();
    hasher.update(stored.plan_json.as_bytes());
    hasher.update(stored.snapshot.attempt.to_be_bytes());
    format!("{:x}", hasher.finalize())
}

fn survey(
    library: &LibraryStore,
    library_root: &Path,
    job_id: &str,
    select: Box<SourceSelect<'_>>,
) -> Result<Option<Survey>, CoreError> {
    if crate::subtitle::parse_attached_job_id(job_id).is_some() {
        return Ok(None);
    }
    let Some(stored) = library.stopped_plan(job_id)? else {
        return Ok(None);
    };
    if !needs_choice(&stored.snapshot) {
        return Ok(None);
    }
    let plan: DownloadPlan = serde_json::from_str(&stored.plan_json).map_err(|_| {
        CoreError::new(
            ErrorKind::Persistence,
            "This download's record cannot be read",
            false,
        )
    })?;

    let mut saved = Vec::with_capacity(plan.assets.len());
    for asset in &plan.assets {
        let kept = crate::worker::saved_asset(library, library_root, job_id, asset)?;
        if kept.is_none() {
            refuse_unreadable(&library_root.join(&asset.relative_path))?;
        }
        saved.push(kept.map(|asset| asset.bytes));
    }

    let url = if crate::security::validate_http_url(job_id).is_ok() {
        job_id
    } else {
        plan.source.canonical_url.as_deref().ok_or_else(|| {
            CoreError::new(
                ErrorKind::UnsupportedSource,
                "This download has no link to look up",
                false,
            )
        })?
    };
    let source = select(url)?;
    let media = block_on(source.resolve(url))?;
    if media.source.provider != plan.source.provider
        || media.source.media_id != plan.source.media_id
    {
        return Err(CoreError::new(
            ErrorKind::SourceChanged,
            "The link now leads to different media",
            false,
        ));
    }
    let fresh = match block_on(source.refresh_download_plan(&media, &plan)) {
        Ok(fresh) => fresh,
        // An adapter that plans the download as a whole cannot say which file it lost.
        Err(error) if error.kind == ErrorKind::NoCompatibleFormat => Vec::new(),
        Err(error) => return Err(error),
    };

    let fates: Vec<Fate> = plan
        .assets
        .iter()
        .enumerate()
        .map(|(index, asset)| {
            // Artwork is not a file the viewer knows of.
            if asset.kind == MediaKind::Thumbnail {
                return Fate::Leave;
            }
            if let Some(bytes) = saved[index] {
                return Fate::Keep(bytes);
            }
            let identity = asset
                .stream_identity
                .clone()
                .or_else(|| source.legacy_stream_identity(&plan, asset));
            let current = fresh.get(index).and_then(Option::as_ref).filter(|fresh| {
                identity.is_some()
                    && fresh.stream_identity == identity
                    && crate::link_refresh::same_asset(asset, fresh)
            });
            match current {
                Some(fresh) => Fate::Refresh(Box::new(fresh.clone())),
                None if crate::extra_audio_identity(asset.kind, &asset.asset_id).is_some() => {
                    Fate::OnItsOwn
                }
                None => Fate::Choose,
            }
        })
        .collect();

    let needs_formats = plan.assets.iter().zip(&fates).any(|(asset, fate)| {
        matches!(fate, Fate::Choose) && matches!(asset.kind, MediaKind::Video | MediaKind::Audio)
    });
    let planned: HashMap<String, DownloadPlanAsset> = if needs_formats {
        block_on(source.plan_formats(&media))?.into_iter().collect()
    } else {
        HashMap::new()
    };
    let has_audio_file = plan
        .assets
        .iter()
        .any(|asset| asset.asset_id == ORIGINAL_AUDIO_ASSET_ID && asset.kind == MediaKind::Audio);
    let mut options = HashMap::new();
    for (index, (asset, fate)) in plan.assets.iter().zip(&fates).enumerate() {
        if !matches!(fate, Fate::Choose) {
            continue;
        }
        let offered = match asset.kind {
            MediaKind::Video => video_options(&media, &planned, has_audio_file),
            MediaKind::Audio => audio_options(&media, &planned),
            MediaKind::Subtitle => subtitle_options(&media),
            MediaKind::Thumbnail => Vec::new(),
        };
        options.insert(index, offered);
    }
    Ok(Some(Survey {
        stored,
        plan,
        source,
        media,
        fates,
        options,
    }))
}

/// A saved file that is there but cannot be read is not given up as lost.
fn refuse_unreadable(path: &Path) -> Result<(), CoreError> {
    match std::fs::File::open(path) {
        Err(error) if error.kind() != std::io::ErrorKind::NotFound => Err(CoreError::new(
            ErrorKind::Persistence,
            "A saved file cannot be checked right now",
            true,
        )),
        _ => Ok(()),
    }
}

/// The qualities Add would offer (`curate_quality_choices`) that go with what the download
/// keeps: beside a separate audio file only videos without sound of their own.
fn video_options(
    media: &MediaInfo,
    planned: &HashMap<String, DownloadPlanAsset>,
    has_audio_file: bool,
) -> Vec<Replacement> {
    let mut candidates = media.clone();
    if has_audio_file {
        candidates
            .formats
            .retain(|format| format.role != StreamRole::Combined);
    }
    crate::youtube_extract::curate_quality_choices(&candidates)
        .into_iter()
        .filter_map(|choice| {
            let id = choice.choice_id.strip_prefix("format:")?;
            let format = media.formats.iter().find(|format| format.format_id == id)?;
            let video = planned
                .get(id)
                .filter(|asset| asset.kind == MediaKind::Video)?;
            let audio = if !has_audio_file && format.role == StreamRole::VideoOnly {
                let original = crate::default_original_audio(&media.formats)?;
                Some(planned.get(&original.format_id)?)
            } else {
                None
            };
            let mut option = stream_option(format, video)?;
            let mut assets = vec![video.clone()];
            if let Some(audio) = audio {
                option.option_id.push('\n');
                option.option_id.push_str(audio.stream_identity.as_deref()?);
                option.adds_audio = true;
                option.added_audio_bytes = audio.expected_bytes;
                assets.push(audio.clone());
            }
            Some(Replacement {
                option,
                assets,
                quality: Some(choice),
                subtitle_track: None,
            })
        })
        .collect()
}

/// The streams of the original audio that play as they are, best first.
fn audio_options(
    media: &MediaInfo,
    planned: &HashMap<String, DownloadPlanAsset>,
) -> Vec<Replacement> {
    let mut formats: Vec<&MediaFormat> = media
        .formats
        .iter()
        .filter(|format| {
            format.role == StreamRole::AudioOnly
                && format.compatible_direct_play
                && crate::is_original_audio(format)
        })
        .collect();
    formats.sort_by_key(|format| {
        std::cmp::Reverse((format.bitrate_bps.unwrap_or(0), &format.format_id))
    });
    let mut seen = HashSet::new();
    formats
        .into_iter()
        .filter_map(|format| {
            let asset = planned
                .get(&format.format_id)
                .filter(|asset| asset.kind == MediaKind::Audio)?;
            let option = stream_option(format, asset)?;
            seen.insert(option.option_id.clone()).then(|| Replacement {
                option,
                assets: vec![asset.clone()],
                quality: None,
                subtitle_track: None,
            })
        })
        .collect()
}

fn subtitle_options(media: &MediaInfo) -> Vec<Replacement> {
    let option = |option_id: &str| FfiStreamOption {
        option_id: option_id.into(),
        video_height: None,
        container: None,
        codec: None,
        bitrate_bps: None,
        language: None,
        name: None,
        auto_generated: false,
        bytes: None,
        adds_audio: false,
        added_audio_bytes: None,
    };
    let replacement = |option: FfiStreamOption, track: Option<String>| Replacement {
        option,
        assets: Vec::new(),
        quality: None,
        subtitle_track: track,
    };
    let mut offered: Vec<Replacement> = media
        .subtitles
        .iter()
        .filter(|track| track.track_id != NO_SUBTITLES_OPTION)
        .map(|track| {
            replacement(
                FfiStreamOption {
                    language: Some(track.format.language.clone()),
                    name: track.format.label.clone(),
                    auto_generated: track.format.auto_generated,
                    bytes: track.estimated_bytes,
                    ..option(&track.track_id)
                },
                Some(track.track_id.clone()),
            )
        })
        .collect();
    offered.push(replacement(option(NO_SUBTITLES_OPTION), None));
    offered
}

/// `None` for a stream without an identity, which could not be found again.
fn stream_option(format: &MediaFormat, asset: &DownloadPlanAsset) -> Option<FfiStreamOption> {
    let codec = format
        .video
        .as_ref()
        .map(|video| video.codec.clone())
        .or_else(|| format.audio.as_ref().map(|audio| audio.codec.clone()));
    Some(FfiStreamOption {
        option_id: asset.stream_identity.clone()?,
        video_height: format.video.as_ref().map(|video| video.height),
        container: Some(format.container.clone()),
        codec,
        bitrate_bps: format.bitrate_bps,
        language: None,
        name: None,
        auto_generated: false,
        bytes: asset.expected_bytes,
        adds_audio: false,
        added_audio_bytes: None,
    })
}

fn plan_file(asset: &DownloadPlanAsset, bytes: Option<u64>) -> FfiPlanFile {
    let kind = match asset.kind {
        MediaKind::Video | MediaKind::Thumbnail => FfiPlanFileKind::Video,
        MediaKind::Subtitle => FfiPlanFileKind::Subtitles,
        MediaKind::Audio if crate::extra_audio_identity(asset.kind, &asset.asset_id).is_some() => {
            FfiPlanFileKind::AudioLanguage
        }
        MediaKind::Audio => FfiPlanFileKind::OriginalAudio,
    };
    let label = asset.audio_label.as_ref();
    let language = label
        .map(|label| label.language.clone())
        .or_else(|| {
            crate::extra_audio_identity(asset.kind, &asset.asset_id)
                .map(|identity| identity.language)
        })
        .or_else(|| {
            crate::subtitle::subtitle_track_of(&asset.asset_id)
                .map(|(language, _)| language.to_owned())
        });
    FfiPlanFile {
        kind,
        language,
        name: label
            .map(|label| label.display_name.clone())
            .filter(|name| !name.is_empty()),
        bytes,
    }
}

/// An adapter plans under `items/<media id>/`; the file joins the ones the download has.
fn placed(mut asset: DownloadPlanAsset, directory: &Path) -> Result<DownloadPlanAsset, CoreError> {
    let file: PathBuf = Path::new(&asset.relative_path)
        .components()
        .skip(2)
        .collect();
    if file.as_os_str().is_empty() {
        return Err(unavailable("That choice has no place in this download."));
    }
    asset.relative_path = directory.join(file).to_string_lossy().into_owned();
    crate::security::validate_relative_library_path(&asset.relative_path)?;
    crate::security::validate_http_url(&asset.url)?;
    Ok(asset)
}

fn unavailable(message: &str) -> CoreError {
    CoreError::new(ErrorKind::SelectionUnavailable, message, false)
}
