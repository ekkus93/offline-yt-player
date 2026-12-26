use crate::{CoreError, DurableDownloadWorkItem, ErrorKind, MediaSource, SourceRegistry};
use futures::executor::block_on;
use sha2::{Digest, Sha256};
use std::time::{SystemTime, UNIX_EPOCH};

/// Distinguish URL-like download requests from opaque legacy queue identifiers.
///
/// URLs require provider-approved executable work and must not silently become
/// queue-only rows. Opaque legacy IDs retain their existing compatibility path.
pub(crate) fn is_url_like_job_id(job_id: &str) -> bool {
    url::Url::parse(job_id).is_ok() || job_id.contains("://")
}

/// Build provider-neutral executable work for supported production source URLs.
///
/// Non-URL queue identifiers and unsupported source URLs remain valid durable queue identifiers for
/// tests and legacy control paths, but they intentionally do not produce executable worker plans.
pub fn build_download_work_if_supported_source_url(
    job_id: &str,
) -> Result<Option<DurableDownloadWorkItem>, CoreError> {
    build_download_work_if_supported_source_url_with_choice(job_id, None)
}

pub fn build_download_work_if_supported_source_url_with_choice(
    job_id: &str,
    choice_id: Option<&str>,
) -> Result<Option<DurableDownloadWorkItem>, CoreError> {
    build_download_work_if_supported_source_url_with_options(job_id, choice_id, None, None)
}

pub fn build_download_work_if_supported_source_url_with_options(
    job_id: &str,
    choice_id: Option<&str>,
    subtitle_track_id: Option<&str>,
    audio_format_id: Option<&str>,
) -> Result<Option<DurableDownloadWorkItem>, CoreError> {
    build_download_work_if_supported_source_url_with_audio_tracks(
        job_id,
        choice_id,
        subtitle_track_id,
        audio_format_id,
        &[],
    )
}

pub fn build_download_work_if_supported_source_url_with_audio_tracks(
    job_id: &str,
    choice_id: Option<&str>,
    subtitle_track_id: Option<&str>,
    audio_format_id: Option<&str>,
    extra_audio_track_ids: &[String],
) -> Result<Option<DurableDownloadWorkItem>, CoreError> {
    let registry = SourceRegistry::production();
    match registry.select(job_id) {
        Ok(source) => build_download_work_with_source_and_audio_tracks(
            job_id,
            source.as_ref(),
            choice_id,
            subtitle_track_id,
            audio_format_id,
            extra_audio_track_ids,
        )
        .map(Some),
        Err(error) => {
            if matches!(
                error.kind,
                ErrorKind::InvalidInput | ErrorKind::UnsupportedSource
            ) {
                Ok(None)
            } else {
                Err(error)
            }
        }
    }
}

#[cfg(test)]
pub(crate) fn build_download_work_with_source_and_options(
    job_id: &str,
    source: &dyn MediaSource,
    choice_id: Option<&str>,
    subtitle_track_id: Option<&str>,
    audio_format_id: Option<&str>,
) -> Result<DurableDownloadWorkItem, CoreError> {
    build_download_work_with_source_and_audio_tracks(
        job_id,
        source,
        choice_id,
        subtitle_track_id,
        audio_format_id,
        &[],
    )
}

pub(crate) fn build_download_work_with_source_and_audio_tracks(
    job_id: &str,
    source: &dyn MediaSource,
    choice_id: Option<&str>,
    subtitle_track_id: Option<&str>,
    audio_format_id: Option<&str>,
    extra_audio_track_ids: &[String],
) -> Result<DurableDownloadWorkItem, CoreError> {
    let media = block_on(source.resolve(job_id))?;
    let choices = block_on(source.choices(&media))?;
    let choice = match choice_id {
        Some(requested) => choices
            .into_iter()
            .find(|choice| choice.choice_id == requested)
            .ok_or_else(|| {
                CoreError::new(
                    ErrorKind::NoCompatibleFormat,
                    "requested download quality is not available",
                    false,
                )
            })?,
        None => {
            let recommended = source.recommended_choice_id(&media, &choices);
            choices
                .into_iter()
                .find(|choice| Some(&choice.choice_id) == recommended.as_ref())
                .ok_or_else(|| {
                    CoreError::new(
                        ErrorKind::NoCompatibleFormat,
                        "source did not provide an executable download choice",
                        false,
                    )
                })?
        }
    };
    let mut plan = block_on(source.download_plan_with_audio_tracks(
        &media,
        &choice.choice_id,
        subtitle_track_id,
        audio_format_id,
        extra_audio_track_ids,
    ))?;
    // Artwork for the Downloads and Library rows. A source without a usable one still
    // downloads; the worker treats the file as optional (worker/artwork.rs).
    if let Ok(Some(thumbnail)) = crate::thumbnail_download_asset(&media) {
        plan.assets.push(thumbnail);
    }
    // Provider media IDs are not durable job identities. Different source URLs may
    // resolve to the same media ID and must not overwrite one another's assets.
    let job_digest = format!("{:x}", Sha256::digest(job_id.as_bytes()));
    for asset in &mut plan.assets {
        crate::security::validate_relative_library_path(&asset.relative_path)?;
        let source_relative = asset
            .relative_path
            .strip_prefix("items/")
            .unwrap_or(&asset.relative_path);
        asset.relative_path = format!("items/by-job-{job_digest}/{source_relative}");
    }
    Ok(DurableDownloadWorkItem {
        job_id: job_id.to_owned(),
        plan,
        created_at_epoch_ms: current_epoch_ms()?,
    })
}

fn current_epoch_ms() -> Result<u64, CoreError> {
    let duration = SystemTime::now().duration_since(UNIX_EPOCH).map_err(|_| {
        CoreError::new(
            ErrorKind::Internal,
            "system clock is before the Unix epoch",
            true,
        )
    })?;
    u64::try_from(duration.as_millis()).map_err(|_| {
        CoreError::new(
            ErrorKind::Internal,
            "current time exceeds supported epoch range",
            false,
        )
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{DirectFixtureSource, ErrorKind, FixtureMedia};

    fn fixture_source() -> (String, DirectFixtureSource) {
        let source_url = "https://fixture.invalid/watch/one".to_owned();
        let source = DirectFixtureSource::with_entries([(
            source_url.clone(),
            FixtureMedia {
                media_id: "one".into(),
                title: "Fixture One".into(),
                duration_ms: 42_000,
                media_url: "https://fixture.invalid/media/one.mp4".into(),
                thumbnail_url: None,
                bytes: Some(1_024),
            },
        )]);
        (source_url, source)
    }

    #[test]
    fn a_source_thumbnail_is_planned_as_a_managed_file_of_the_job() {
        let source_url = "https://fixture.invalid/watch/art".to_owned();
        let source = DirectFixtureSource::with_entries([(
            source_url.clone(),
            FixtureMedia {
                media_id: "art".into(),
                title: "Fixture Art".into(),
                duration_ms: 42_000,
                media_url: "https://fixture.invalid/media/art.mp4".into(),
                thumbnail_url: Some("https://fixture.invalid/media/art.jpg".into()),
                bytes: Some(1_024),
            },
        )]);
        let work =
            build_download_work_with_source_and_options(&source_url, &source, None, None, None)
                .unwrap();

        let thumbnail = work
            .plan
            .assets
            .iter()
            .find(|asset| asset.kind == crate::MediaKind::Thumbnail)
            .expect("thumbnail is planned");
        assert!(thumbnail.relative_path.starts_with("items/by-job-"));
        assert!(
            thumbnail
                .relative_path
                .ends_with("/art/thumbnails/thumbnail.jpg")
        );
    }

    #[test]
    fn explicit_choice_id_is_persisted_into_the_executable_plan() {
        let (source_url, source) = fixture_source();
        let work = build_download_work_with_source_and_options(
            &source_url,
            &source,
            Some("fixture-720p"),
            None,
            None,
        )
        .unwrap();

        assert_eq!(work.plan.quality.choice_id, "fixture-720p");
        assert_eq!(work.plan.quality.label, "720p");
    }

    #[test]
    fn a_source_with_one_audio_track_refuses_extra_languages() {
        let (source_url, source) = fixture_source();
        let error = build_download_work_with_source_and_audio_tracks(
            &source_url,
            &source,
            Some("fixture-720p"),
            None,
            None,
            &["en.4".to_owned()],
        )
        .unwrap_err();

        assert_eq!(error.kind, ErrorKind::NoCompatibleFormat);
        assert_eq!(error.message, "This source offers no extra audio languages");
    }

    #[test]
    fn unavailable_explicit_choice_fails_closed() {
        let (source_url, source) = fixture_source();
        let error = build_download_work_with_source_and_options(
            &source_url,
            &source,
            Some("missing-choice"),
            None,
            None,
        )
        .unwrap_err();

        assert_eq!(error.kind, ErrorKind::NoCompatibleFormat);
        assert_eq!(error.message, "requested download quality is not available");
    }
    #[test]
    fn distinct_job_urls_with_same_media_id_have_isolated_asset_paths() {
        let first_url = "https://fixture.invalid/watch/one";
        let second_url = "https://fixture.invalid/watch/one?ref=alternate";
        let media = FixtureMedia {
            media_id: "one".into(),
            title: "Fixture One".into(),
            duration_ms: 42_000,
            media_url: "https://fixture.invalid/media/one.mp4".into(),
            thumbnail_url: None,
            bytes: Some(1_024),
        };
        let source = DirectFixtureSource::with_entries([
            (first_url.to_owned(), media.clone()),
            (second_url.to_owned(), media),
        ]);
        let first = build_download_work_with_source_and_options(
            first_url,
            &source,
            Some("fixture-720p"),
            None,
            None,
        )
        .unwrap();
        let second = build_download_work_with_source_and_options(
            second_url,
            &source,
            Some("fixture-720p"),
            None,
            None,
        )
        .unwrap();
        assert_eq!(first.plan.source.media_id, second.plan.source.media_id);
        assert_ne!(
            first.plan.assets[0].relative_path,
            second.plan.assets[0].relative_path
        );
        assert!(
            first.plan.assets[0]
                .relative_path
                .starts_with("items/by-job-")
        );
        assert!(
            second.plan.assets[0]
                .relative_path
                .starts_with("items/by-job-")
        );
    }
}
