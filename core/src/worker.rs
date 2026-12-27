use crate::download::Delivery;
use crate::{
    CoreError, CoreEvent, DownloadEngine, DownloadPlan, DownloadPolicy, DownloadState,
    DownloadStateMachine, DurableDownloadSnapshot, DurableStopReason, ErrorKind, LibraryItem,
    LibraryStore, LocalAsset, MediaSource, PAUSE_POLL_INTERVAL, ProgressCoalescer,
    TransferMetricEstimator, TransferRequest, bounded_download_concurrency, propagate_durable_stop,
    retry_delay,
};
use std::collections::{HashMap, HashSet};
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::Instant;

mod artwork;
mod language;
mod refresh;
mod settlement;
#[cfg(test)]
mod tests;

pub(crate) use refresh::saved_asset;

#[derive(Debug, Clone)]
pub struct DownloadWorkItem {
    pub job_id: String,
    pub plan: DownloadPlan,
    pub created_at_epoch_ms: u64,
}

#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct DownloadWorkerReport {
    pub claimed: Vec<String>,
    pub completed: Vec<String>,
    pub paused: Vec<String>,
    pub failed: Vec<String>,
    pub retry_wait: Vec<String>,
    pub canceled: Vec<String>,
    pub repaired: Vec<String>,
    pub progress_events: Vec<CoreEvent>,
}

pub struct DownloadWorker {
    library: LibraryStore,
    library_root: PathBuf,
    policy: DownloadPolicy,
    max_concurrent: usize,
    source_selector: Option<refresh::SourceSelector>,
}

impl DownloadWorker {
    #[must_use]
    pub fn new(
        library: LibraryStore,
        library_root: impl Into<PathBuf>,
        policy: DownloadPolicy,
        max_concurrent: usize,
    ) -> Self {
        Self {
            library,
            library_root: library_root.into(),
            policy,
            max_concurrent: bounded_download_concurrency(max_concurrent),
            source_selector: None,
        }
    }

    pub fn execute_ready_at(
        &self,
        work_items: &[DownloadWorkItem],
        cancel: &AtomicBool,
        now_epoch_ms: u64,
    ) -> Result<DownloadWorkerReport, CoreError> {
        self.execute_ready_with_platform_stop_at(
            work_items,
            cancel,
            &AtomicBool::new(false),
            now_epoch_ms,
        )
    }

    /// A platform stop is not a user cancellation. Preserve the durable work
    /// and settle the original attempt as retryable, never as Canceled.
    pub fn execute_ready_with_platform_stop_at(
        &self,
        work_items: &[DownloadWorkItem],
        cancel: &AtomicBool,
        platform_stop: &AtomicBool,
        now_epoch_ms: u64,
    ) -> Result<DownloadWorkerReport, CoreError> {
        self.execute_ready_with_engine_and_platform_stop_at(
            work_items,
            cancel,
            platform_stop,
            now_epoch_ms,
            DownloadEngine::new(&self.library_root, self.policy.clone()),
        )
    }

    #[cfg(test)]
    fn execute_ready_with_engine_at(
        &self,
        work_items: &[DownloadWorkItem],
        cancel: &AtomicBool,
        now_epoch_ms: u64,
        engine: Result<DownloadEngine, CoreError>,
    ) -> Result<DownloadWorkerReport, CoreError> {
        self.execute_ready_with_engine_and_platform_stop_at(
            work_items,
            cancel,
            &AtomicBool::new(false),
            now_epoch_ms,
            engine,
        )
    }

    fn execute_ready_with_engine_and_platform_stop_at(
        &self,
        work_items: &[DownloadWorkItem],
        cancel: &AtomicBool,
        platform_stop: &AtomicBool,
        now_epoch_ms: u64,
        engine: Result<DownloadEngine, CoreError>,
    ) -> Result<DownloadWorkerReport, CoreError> {
        let engine = engine?;
        if platform_stop.load(Ordering::Acquire) {
            return Ok(DownloadWorkerReport::default());
        }
        let mut report = DownloadWorkerReport::default();
        let claimed = self.claim_eligible(work_items, now_epoch_ms)?;

        for (mut snapshot, item) in claimed {
            report.claimed.push(snapshot.job_id.clone());
            if platform_stop.load(Ordering::Acquire) {
                if self.finish_platform_stopped(&mut snapshot, now_epoch_ms)? {
                    report.retry_wait.push(snapshot.job_id.clone());
                }
                continue;
            }
            if cancel.load(Ordering::Relaxed) {
                if self.finish_canceled(&mut snapshot)? {
                    report.canceled.push(snapshot.job_id.clone());
                }
                continue;
            }
            // Durable position before this attempt; progress past it earns a fresh budget.
            let claimed_bytes = snapshot.bytes_downloaded;
            let outcome = self.execute_one(
                &engine,
                item,
                &mut snapshot,
                cancel,
                platform_stop,
                now_epoch_ms,
            );
            self.clear_removed_item_language(item);
            self.clear_removed_download(item);
            // The running attempt may have written after the cancellation cleaned up.
            if outcome.is_err()
                && (cancel.load(Ordering::Acquire)
                    || self.durable_stop_for_claim(&snapshot)? == Some(DurableStopReason::Cancel))
            {
                crate::audio_language_add::discard_canceled(
                    &self.library,
                    &self.library_root,
                    &item.job_id,
                );
            }
            match outcome {
                Ok(progress_events) => {
                    report.progress_events.extend(progress_events);
                    report.completed.push(snapshot.job_id.clone());
                }
                Err(error) if error.kind == ErrorKind::Canceled => {
                    match self.durable_stop_for_claim(&snapshot)? {
                        Some(DurableStopReason::Pause) => {
                            report.paused.push(snapshot.job_id.clone())
                        }
                        Some(DurableStopReason::Cancel) => {
                            report.canceled.push(snapshot.job_id.clone())
                        }
                        None if platform_stop.load(Ordering::Acquire) => {
                            if self.finish_platform_stopped(&mut snapshot, now_epoch_ms)? {
                                report.retry_wait.push(snapshot.job_id.clone());
                            }
                        }
                        None => {
                            if self.finish_canceled(&mut snapshot)? {
                                report.canceled.push(snapshot.job_id.clone());
                            }
                        }
                    }
                }
                Err(error) => {
                    if platform_stop.load(Ordering::Acquire) {
                        if self.finish_platform_stopped(&mut snapshot, now_epoch_ms)? {
                            report.retry_wait.push(snapshot.job_id.clone());
                        }
                        continue;
                    }
                    // `attempt` fences claims and never goes back, so the budget is counted
                    // from an offset. An attempt that moved the transfer past its starting
                    // position counts as the first of a fresh budget: ordinary network drops
                    // during a long download must not exhaust it while each resume succeeds.
                    // A server that keeps failing at the same point still exhausts it.
                    let progressed = snapshot.bytes_downloaded > claimed_bytes;
                    let offset = if progressed {
                        snapshot.attempt.saturating_sub(1)
                    } else {
                        self.library.retry_budget_offset(&snapshot.job_id)?
                    };
                    let used = snapshot.attempt.saturating_sub(offset);
                    let retryable = error.retryable
                        && used < self.policy.max_attempts
                        && !language::is_publication_conflict(&error);
                    if self.finish_failed_or_retry(&mut snapshot, error, retryable, now_epoch_ms)? {
                        if progressed {
                            self.library
                                .set_retry_budget_offset(&snapshot.job_id, offset)?;
                        }
                        if retryable {
                            report.retry_wait.push(snapshot.job_id.clone());
                        } else {
                            report.failed.push(snapshot.job_id.clone());
                        }
                    }
                }
            }
        }
        Ok(report)
    }

    pub fn repair_interrupted_claims_at(
        &self,
        now_epoch_ms: u64,
    ) -> Result<DownloadWorkerReport, CoreError> {
        let mut report = DownloadWorkerReport::default();
        for mut snapshot in self.library.load_download_snapshots()? {
            if matches!(
                snapshot.state,
                DownloadState::Resolving | DownloadState::Downloading | DownloadState::Verifying
            ) {
                let previous = snapshot.clone();
                transition_snapshot(&mut snapshot, DownloadState::RetryWait)?;
                snapshot.retry_at_epoch_ms = Some(now_epoch_ms);
                snapshot.last_error = Some(CoreError::new(
                    ErrorKind::NetworkUnavailable,
                    "Download was interrupted before completion",
                    true,
                ));
                // A concurrent worker may have completed, paused, or canceled
                // this row since the recovery scan. Never resurrect stale work.
                if self
                    .library
                    .replace_download_snapshot_if_unchanged(&previous, &snapshot)?
                {
                    report.repaired.push(snapshot.job_id);
                }
            }
        }
        Ok(report)
    }

    fn claim_eligible<'a>(
        &self,
        work_items: &'a [DownloadWorkItem],
        now_epoch_ms: u64,
    ) -> Result<Vec<(DurableDownloadSnapshot, &'a DownloadWorkItem)>, CoreError> {
        // Reject ambiguous work identities before claiming or mutating any durable queue rows.
        // Collecting directly into a HashMap silently picks the last conflicting plan.
        let mut by_id: HashMap<&str, &DownloadWorkItem> = HashMap::with_capacity(work_items.len());
        for item in work_items {
            if item.job_id.trim().is_empty() {
                return Err(CoreError::new(
                    ErrorKind::InvalidInput,
                    "download work job id must not be empty",
                    false,
                ));
            }
            if by_id.insert(item.job_id.as_str(), item).is_some() {
                return Err(CoreError::new(
                    ErrorKind::InvalidInput,
                    "duplicate download work job id",
                    false,
                ));
            }
        }
        let mut claimed = Vec::new();
        for mut snapshot in self.library.load_download_snapshots()? {
            if claimed.len() >= self.max_concurrent {
                break;
            }
            let eligible = match snapshot.state {
                DownloadState::Queued => true,
                DownloadState::RetryWait => snapshot
                    .retry_at_epoch_ms
                    .is_none_or(|retry_at| retry_at <= now_epoch_ms),
                _ => false,
            };
            if !eligible {
                continue;
            }
            let Some(item) = by_id.get(snapshot.job_id.as_str()).copied() else {
                continue;
            };
            let previous = snapshot.clone();
            transition_snapshot(&mut snapshot, DownloadState::Resolving)?;
            snapshot.attempt = snapshot.attempt.saturating_add(1);
            snapshot.last_error = None;
            // A second Android runtime may have claimed or paused this row
            // since our read; only the first exact-state claimant may execute.
            if self
                .library
                .replace_download_snapshot_if_unchanged(&previous, &snapshot)?
            {
                claimed.push((snapshot, item));
            }
        }
        Ok(claimed)
    }

    fn execute_one(
        &self,
        engine: &DownloadEngine,
        item: &DownloadWorkItem,
        snapshot: &mut DurableDownloadSnapshot,
        cancel: &AtomicBool,
        platform_stop: &AtomicBool,
        now_epoch_ms: u64,
    ) -> Result<Vec<CoreEvent>, CoreError> {
        if !item.plan.assets.iter().any(|asset| {
            matches!(
                asset.kind,
                crate::MediaKind::Video | crate::MediaKind::Audio
            )
        }) && crate::parse_subtitle_job_id(&item.job_id).is_none()
        {
            return Err(CoreError::new(
                ErrorKind::NoCompatibleFormat,
                "download plan contains no playable media assets",
                false,
            ));
        }
        // Fail closed before any transfer or staging when asset identities collide.
        // Path components normalize aliases such as repeated separators and "./".
        let mut asset_ids = HashSet::new();
        let mut output_paths = HashSet::new();
        for asset in &item.plan.assets {
            if asset.asset_id.trim().is_empty() {
                return Err(CoreError::new(
                    ErrorKind::InvalidInput,
                    "download plan asset id must not be empty",
                    false,
                ));
            }
            if !asset_ids.insert(asset.asset_id.as_str()) {
                return Err(CoreError::new(
                    ErrorKind::InvalidInput,
                    "duplicate download plan asset id",
                    false,
                ));
            }
            if asset.relative_path.trim().is_empty() {
                return Err(CoreError::new(
                    ErrorKind::InvalidInput,
                    "download plan asset path must not be empty",
                    false,
                ));
            }
            crate::security::validate_relative_library_path(&asset.relative_path)?;
            let normalized_path: PathBuf = std::path::Path::new(&asset.relative_path)
                .components()
                .filter_map(|component| match component {
                    std::path::Component::Normal(name) => Some(name),
                    _ => None,
                })
                .collect();
            if normalized_path.as_os_str().is_empty() {
                return Err(CoreError::new(
                    ErrorKind::InvalidInput,
                    "download plan asset path must contain a filename",
                    false,
                ));
            }
            if !output_paths.insert(normalized_path) {
                return Err(CoreError::new(
                    ErrorKind::InvalidInput,
                    "duplicate download plan asset path",
                    false,
                ));
            }
        }
        // A download of one file for a video already in the Library: an audio language or
        // subtitles.
        let language_job = crate::subtitle::parse_attached_job_id(&item.job_id);
        let is_repair = crate::audio_language_add::is_repair_choice(&item.plan.quality.choice_id)
            || item.plan.quality.choice_id == crate::subtitle_add::REPAIR_CHOICE_ID;
        if let Some(job) = &language_job {
            let owns_its_file = matches!(
                item.plan.assets.as_slice(),
                [asset] if asset.kind == job.kind && asset.asset_id == job.asset_id
            );
            if !owns_its_file {
                return Err(CoreError::new(
                    ErrorKind::InvalidInput,
                    "a download added to a video must hold exactly its own file",
                    false,
                ));
            }
            let Some(parent) = self
                .library
                .get(&job.item_id)?
                .filter(|parent| parent.completed)
            else {
                return Err(attached_item_missing(job.kind));
            };
            if is_repair && !parent.assets.iter().any(|a| a.asset_id == job.asset_id) {
                return Err(attached_file_removed(job.kind));
            }
        }
        // In a full download an extra audio language is optional: its failure must not
        // cost the user the video. Required files transfer first.
        let is_optional = |asset: &crate::DownloadPlanAsset| {
            language_job.is_none()
                && crate::extra_audio_identity(asset.kind, &asset.asset_id).is_some()
        };
        let mut failed_languages: Vec<(crate::DownloadPlanAsset, CoreError)> = Vec::new();
        if platform_stop.load(Ordering::Acquire) {
            return Err(CoreError::new(
                ErrorKind::Canceled,
                "platform stopped download",
                false,
            ));
        }
        let prior_claim = snapshot.clone();
        transition_snapshot(snapshot, DownloadState::Downloading)?;
        snapshot.total_bytes = total_expected_bytes(&item.plan.assets);
        // Keep the last durable position until this attempt reports progress. Resetting it
        // here left a failed connect showing "Stopped at 0%" while Retry resumed from a
        // retained partial. Asset accounting uses its own counter below.
        // Pause/cancel can race the period between claim and execution startup.
        // A stale worker must not change that durable decision back to Downloading.
        if !self
            .library
            .replace_download_snapshot_if_unchanged(&prior_claim, snapshot)?
        {
            return Err(CoreError::new(
                ErrorKind::Canceled,
                "download execution was superseded by a concurrent queue update",
                false,
            ));
        }

        let mut assets = Vec::new();
        let mut coalescer = ProgressCoalescer::default();
        let mut metric_estimator = TransferMetricEstimator::default();
        // Record transfer time from a monotonic clock, not synthetic fixed
        // one-second steps per asset. Speed/ETA must reflect real elapsed time.
        let transfer_started = Instant::now();
        let mut progress_events = Vec::new();
        metric_estimator.observe(
            now_epoch_ms,
            snapshot.bytes_downloaded,
            snapshot.total_bytes,
        );

        // First, so the queue row has art while the media transfers. Not part of progress.
        for local in self.fetch_artwork(engine, item, cancel, platform_stop)? {
            self.library.stage_asset(&item.job_id, &local)?;
            assets.push(local);
        }

        // An audio language for a saved video is published only after its destination has
        // been checked again, here and when the transferred file is committed.
        let audio = language_job
            .as_ref()
            .filter(|job| job.kind == crate::MediaKind::Audio)
            .map(|job| language::AudioTarget {
                job_id: &item.job_id,
                job,
                planned: &item.plan.assets[0],
                choice_id: &item.plan.quality.choice_id,
                is_repair,
            });
        if let Some(target) = &audio {
            self.recover_set_aside(target)?;
            // Nothing is removed between this check and the completion it may lead to.
            let _publication = crate::publication::lock();
            match self.destination(target) {
                Ok(language::Destination::Keep) => {
                    let previous = snapshot.clone();
                    transition_snapshot(snapshot, DownloadState::Verifying)?;
                    let mut completed = snapshot.clone();
                    transition_snapshot(&mut completed, DownloadState::Completed)?;
                    completed.bytes_downloaded = completed.total_bytes.unwrap_or(0);
                    completed.retry_at_epoch_ms = None;
                    completed.last_error = None;
                    let kept = self
                        .library
                        .replace_download_snapshot_if_unchanged(&previous, snapshot)?
                        && self.keep_current(target, snapshot, &completed)?;
                    if !kept {
                        return Err(CoreError::new(
                            ErrorKind::Canceled,
                            "download was superseded before Library completion",
                            false,
                        ));
                    }
                    *snapshot = completed;
                    return Ok(progress_events);
                }
                Ok(_) => {}
                Err(error) => {
                    if language::ends_the_download(&error) {
                        self.discard_staged(target)?;
                    }
                    return Err(error);
                }
            }
        }

        let mut accounted_bytes: u64 = 0;
        // Links may be replaced part-way, so the plan in hand can move on from the queued one.
        let mut plan = item.plan.clone();
        let mut unavailable: HashSet<String> = HashSet::new();
        // The artwork was dealt with above, outside progress and link replacement.
        let mut ordered_assets: Vec<usize> = (0..plan.assets.len())
            .filter(|index| !artwork::is_artwork(&plan.assets[*index]))
            .collect();
        ordered_assets.sort_by_key(|index| is_optional(&plan.assets[*index]));
        for index in ordered_assets {
            if cancel.load(Ordering::Relaxed) || platform_stop.load(Ordering::Acquire) {
                return Err(CoreError::new(
                    ErrorKind::Canceled,
                    "Download execution stopped",
                    false,
                ));
            }
            // Retry replays assets; transfer results report full sizes, not byte deltas.
            let bytes_before_asset = accounted_bytes;
            // A file an earlier attempt saved is not fetched again.
            let mut saved = self.completed_asset(&item.job_id, &plan.assets[index])?;
            if saved.is_none()
                && let Some(target) = &audio
            {
                saved = self.staged_bytes(target)?;
            }
            if let Some(saved) = saved {
                accounted_bytes = bytes_before_asset.saturating_add(saved.bytes);
                assets.push(saved);
                continue;
            }
            let mut last_persisted = snapshot.clone();
            let mut refreshed = false;
            let result = loop {
                let plan_asset = plan.assets[index].clone();
                let request = TransferRequest {
                    url: plan_asset.url.clone(),
                    relative_path: plan_asset.relative_path.clone(),
                    expected_bytes: plan_asset.expected_bytes,
                    expected_sha256: plan_asset.expected_sha256.clone(),
                };
                let mut received = false;
                let result = if unavailable.contains(&plan_asset.asset_id) {
                    Err(refresh::no_longer_offered(&plan_asset))
                } else {
                    self.transfer_with_durable_stop(
                        engine,
                        &item.job_id,
                        &request,
                        if audio.is_some() {
                            Delivery::Stage
                        } else {
                            Delivery::Promote
                        },
                        cancel,
                        platform_stop,
                        |written| {
                            received = true;
                            snapshot.bytes_downloaded = bytes_before_asset.saturating_add(written);
                            let elapsed_ms = u64::try_from(transfer_started.elapsed().as_millis())
                                .unwrap_or(u64::MAX);
                            let tick_ms = now_epoch_ms.saturating_add(elapsed_ms);
                            let metrics = metric_estimator.observe(
                                tick_ms,
                                snapshot.bytes_downloaded,
                                snapshot.total_bytes,
                            );
                            if coalescer.should_emit(tick_ms, snapshot.bytes_downloaded, false) {
                                if !self.library.replace_download_snapshot_if_unchanged(
                                    &last_persisted,
                                    snapshot,
                                )? {
                                    return Err(CoreError::new(
                                        ErrorKind::Canceled,
                                        "download was superseded during transfer progress",
                                        false,
                                    ));
                                }
                                last_persisted = snapshot.clone();
                                progress_events.push(CoreEvent::DownloadProgress {
                                    job_id: snapshot.job_id.clone(),
                                    bytes_downloaded: snapshot.bytes_downloaded,
                                    total_bytes: snapshot.total_bytes,
                                    metrics,
                                });
                            }
                            Ok(())
                        },
                    )
                };
                // One new link per refusal: a link that was just replaced and is refused
                // before giving a byte has not expired.
                let refused = result
                    .as_ref()
                    .is_err_and(crate::download::is_refused_media_link);
                if refused && (received || !refreshed) {
                    match self.refresh_links(
                        engine,
                        item,
                        &mut plan,
                        index,
                        snapshot,
                        &mut unavailable,
                        cancel,
                        platform_stop,
                    ) {
                        Ok(true) => {
                            refreshed = true;
                            let total = total_expected_bytes(plan.assets.iter().filter(|asset| {
                                !failed_languages
                                    .iter()
                                    .any(|(failed, _)| failed.asset_id == asset.asset_id)
                            }));
                            if total != snapshot.total_bytes {
                                snapshot.total_bytes = total;
                                if !self.library.replace_download_snapshot_if_unchanged(
                                    &last_persisted,
                                    snapshot,
                                )? {
                                    return Err(CoreError::new(
                                        ErrorKind::Canceled,
                                        "download was superseded after its links were replaced",
                                        false,
                                    ));
                                }
                                last_persisted = snapshot.clone();
                            }
                            continue;
                        }
                        Ok(false) => break result,
                        Err(error) => break Err(error),
                    }
                }
                break result;
            };
            let plan_asset = &plan.assets[index];
            let result = match result {
                Ok(result) => result,
                // A pause, cancel or platform stop ends the whole download as before.
                Err(error)
                    if is_optional(plan_asset)
                        && error.kind != ErrorKind::Canceled
                        && !platform_stop.load(Ordering::Acquire) =>
                {
                    // Take the language out of this download's progress and size. Its
                    // partial file stays for the language's own download to resume.
                    snapshot.bytes_downloaded = bytes_before_asset;
                    if let (Some(total), Some(expected)) =
                        (snapshot.total_bytes, plan_asset.expected_bytes)
                    {
                        snapshot.total_bytes = Some(total.saturating_sub(expected));
                    }
                    if !self
                        .library
                        .replace_download_snapshot_if_unchanged(&last_persisted, snapshot)?
                    {
                        return Err(CoreError::new(
                            ErrorKind::Canceled,
                            "download was superseded after an audio language failed",
                            false,
                        ));
                    }
                    failed_languages.push((plan_asset.clone(), error));
                    continue;
                }
                Err(error) => return Err(error),
            };
            // A server can answer with something that is not the subtitle file.
            if language_job.is_some() && plan_asset.kind == crate::MediaKind::Subtitle {
                let path = self.library_root.join(&result.relative_path);
                if !crate::subtitle::subtitle_file_is_readable(
                    &path,
                    plan_asset.mime_type.as_deref(),
                ) {
                    let _ = std::fs::remove_file(path);
                    return Err(CoreError::new(
                        ErrorKind::CorruptAsset,
                        "The subtitle file could not be read",
                        false,
                    ));
                }
            }
            accounted_bytes = bytes_before_asset.saturating_add(result.bytes);
            snapshot.bytes_downloaded = accounted_bytes;
            // A short transfer may not reach the coalescer interval/byte threshold.
            // Persist its final bytes and emit the final event before asset staging.
            if last_persisted.bytes_downloaded != snapshot.bytes_downloaded {
                let elapsed_ms =
                    u64::try_from(transfer_started.elapsed().as_millis()).unwrap_or(u64::MAX);
                let tick_ms = now_epoch_ms.saturating_add(elapsed_ms);
                let metrics = metric_estimator.observe(
                    tick_ms,
                    snapshot.bytes_downloaded,
                    snapshot.total_bytes,
                );
                if !self
                    .library
                    .replace_download_snapshot_if_unchanged(&last_persisted, snapshot)?
                {
                    return Err(CoreError::new(
                        ErrorKind::Canceled,
                        "download was superseded before asset staging",
                        false,
                    ));
                }
                coalescer.should_emit(tick_ms, snapshot.bytes_downloaded, true);
                progress_events.push(CoreEvent::DownloadProgress {
                    job_id: snapshot.job_id.clone(),
                    bytes_downloaded: snapshot.bytes_downloaded,
                    total_bytes: snapshot.total_bytes,
                    metrics,
                });
            }
            let local = LocalAsset {
                asset_id: plan_asset.asset_id.clone(),
                kind: plan_asset.kind,
                relative_path: result.relative_path,
                bytes: result.bytes,
                sha256: Some(result.sha256),
                mime_type: plan_asset.mime_type.clone(),
                audio_label: plan_asset.audio_label.clone(),
            };
            self.library.stage_asset(&item.job_id, &local)?;
            assets.push(local);
        }

        if platform_stop.load(Ordering::Acquire) {
            return Err(CoreError::new(
                ErrorKind::Canceled,
                "platform stopped before verification",
                false,
            ));
        }
        let previous_downloading = snapshot.clone();
        transition_snapshot(snapshot, DownloadState::Verifying)?;
        if !self
            .library
            .replace_download_snapshot_if_unchanged(&previous_downloading, snapshot)?
        {
            return Err(CoreError::new(
                ErrorKind::Canceled,
                "download was superseded before verification",
                false,
            ));
        }
        if platform_stop.load(Ordering::Acquire) {
            return Err(CoreError::new(
                ErrorKind::Canceled,
                "platform stopped before completion",
                false,
            ));
        }
        let previous_verifying = snapshot.clone();
        transition_snapshot(snapshot, DownloadState::Completed)?;
        snapshot.bytes_downloaded = snapshot.total_bytes.unwrap_or(snapshot.bytes_downloaded);
        snapshot.retry_at_epoch_ms = None;
        snapshot.last_error = None;
        let completed = match &language_job {
            None => {
                let follow_ups: Vec<_> = failed_languages
                    .into_iter()
                    .map(|(asset, error)| {
                        audio_language_follow_up(item, asset, error, now_epoch_ms)
                    })
                    .collect();
                let library_item = LibraryItem {
                    item_id: item.job_id.clone(),
                    source: item.plan.source.clone(),
                    display_title: item.plan.title.clone(),
                    duration_ms: item.plan.duration_ms,
                    quality_label: item.plan.quality.label.clone(),
                    assets,
                    created_at_epoch_ms: item.created_at_epoch_ms,
                    playback_position_ms: 0,
                    completed: true,
                };
                self.library
                    .promote_completed_with_follow_ups_if_unchanged(
                        &item.job_id,
                        &library_item,
                        &previous_verifying,
                        snapshot,
                        &follow_ups,
                    )?
            }
            Some(job) => {
                let asset = assets.first().ok_or_else(|| {
                    CoreError::new(ErrorKind::Internal, "added file missing", false)
                })?;
                match &audio {
                    Some(target) => {
                        let committed =
                            self.commit_audio(target, asset, &previous_verifying, snapshot);
                        if let Err(error) = &committed
                            && language::ends_the_download(error)
                        {
                            self.discard_staged(target)?;
                        }
                        committed?
                    }
                    None => {
                        self.attach_subtitle(job, asset, &previous_verifying, snapshot, is_repair)?
                    }
                }
            }
        };
        if !completed {
            return Err(CoreError::new(
                ErrorKind::Canceled,
                "download was superseded before Library completion",
                false,
            ));
        }
        Ok(progress_events)
    }

    fn attach_subtitle(
        &self,
        job: &crate::subtitle::AttachedJob,
        asset: &LocalAsset,
        previous_verifying: &DurableDownloadSnapshot,
        completed: &DurableDownloadSnapshot,
        is_repair: bool,
    ) -> Result<bool, CoreError> {
        // A repair may move the file; the one it replaces must not be left over.
        let replaced = self.library.get(&job.item_id)?.and_then(|parent| {
            parent
                .assets
                .into_iter()
                .find(|a| a.asset_id == job.asset_id)
                .map(|a| a.relative_path)
                .filter(|path| *path != asset.relative_path)
        });
        Ok(
            match self.library.attach_asset_completed_if_unchanged(
                &job.item_id,
                asset,
                previous_verifying,
                completed,
                is_repair,
            )? {
                crate::AttachOutcome::Attached => {
                    if let Some(path) = replaced {
                        let _ = crate::deletion::delete_language_download_files(
                            &self.library_root,
                            &job.item_id,
                            &[path],
                        );
                    }
                    crate::startup_reconciliation::discard_asset_recovery_record_if_healthy(
                        &self.library,
                        &self.library_root,
                        &job.item_id,
                    );
                    true
                }
                crate::AttachOutcome::LanguageRemoved => {
                    let _ = crate::deletion::delete_language_download_files(
                        &self.library_root,
                        &job.item_id,
                        std::slice::from_ref(&asset.relative_path),
                    );
                    return Err(attached_file_removed(job.kind));
                }
                crate::AttachOutcome::Superseded => false,
                crate::AttachOutcome::ItemMissing => {
                    // The video was removed while its subtitles downloaded.
                    let _ = std::fs::remove_file(self.library_root.join(&asset.relative_path));
                    return Err(attached_item_missing(job.kind));
                }
            },
        )
    }

    /// A video removed while its audio language was downloading leaves nothing that would
    /// use what this attempt wrote, including anything written after the removal cleaned
    /// up. Best effort: the startup cleanup covers whatever cannot be removed here.
    fn clear_removed_item_language(&self, item: &DownloadWorkItem) {
        let Some(job) = crate::subtitle::parse_attached_job_id(&item.job_id) else {
            return;
        };
        if !matches!(self.library.get(&job.item_id), Ok(None)) {
            return;
        }
        // The same link added again downloads into the same directory.
        let added_again = self.library.load_download_snapshots().map_or(true, |rows| {
            rows.iter()
                .any(|row| row.job_id == job.item_id && row.state != DownloadState::Completed)
        });
        if added_again {
            return;
        }
        let paths: Vec<_> = item
            .plan
            .assets
            .iter()
            .map(|asset| asset.relative_path.clone())
            .collect();
        let _ = crate::deletion::delete_language_download_files(
            &self.library_root,
            &job.item_id,
            &paths,
        );
        let _ = self.library.discard_staged_assets(&item.job_id);
    }

    /// A download removed while its attempt was still stopping leaves nothing that would
    /// use what the attempt wrote after the removal cleaned up. Best effort: the startup
    /// cleanup covers whatever cannot be removed here.
    fn clear_removed_download(&self, item: &DownloadWorkItem) {
        let removed = self
            .library
            .load_download_snapshots()
            .is_ok_and(|rows| rows.iter().all(|row| row.job_id != item.job_id));
        if !removed {
            return;
        }
        let files: Vec<_> = item
            .plan
            .assets
            .iter()
            .map(|asset| {
                let path = asset.relative_path.clone();
                let stored = self.library.stores_asset_path(&path).unwrap_or(true);
                (path, stored)
            })
            .collect();
        let _ = crate::deletion::delete_removed_download_files(
            &self.library_root,
            &item.job_id,
            &files,
        );
    }

    #[allow(clippy::too_many_arguments)]
    fn transfer_with_durable_stop(
        &self,
        engine: &DownloadEngine,
        job_id: &str,
        request: &TransferRequest,
        delivery: Delivery,
        external_cancel: &AtomicBool,
        platform_stop: &AtomicBool,
        on_progress: impl FnMut(u64) -> Result<(), CoreError>,
    ) -> Result<crate::TransferResult, CoreError> {
        let transfer_stop = AtomicBool::new(false);
        let polling_done = AtomicBool::new(false);
        let poll_error = std::sync::Mutex::new(None);
        // A language or subtitle download also stops when its video leaves the Library.
        let parent_item_id = crate::subtitle::parse_attached_job_id(job_id).map(|job| job.item_id);

        let result = std::thread::scope(|scope| {
            scope.spawn(|| {
                while !polling_done.load(Ordering::Acquire) {
                    if external_cancel.load(Ordering::Acquire)
                        || platform_stop.load(Ordering::Acquire)
                    {
                        transfer_stop.store(true, Ordering::Release);
                        break;
                    }
                    let removed = parent_item_id.as_deref().map_or(Ok(false), |item_id| {
                        self.library.get(item_id).map(|item| item.is_none())
                    });
                    if let Err(error) = removed
                        .map(|removed| {
                            if removed {
                                transfer_stop.store(true, Ordering::Release);
                            }
                        })
                        .and_then(|()| {
                            propagate_durable_stop(&self.library, job_id, &transfer_stop)
                        })
                    {
                        *poll_error.lock().expect("pause poll error mutex poisoned") = Some(error);
                        transfer_stop.store(true, Ordering::Release);
                        break;
                    }
                    if transfer_stop.load(Ordering::Acquire) {
                        break;
                    }
                    std::thread::sleep(PAUSE_POLL_INTERVAL);
                }
            });
            let transfer_result =
                engine.transfer_to(request, &transfer_stop, on_progress, delivery);
            polling_done.store(true, Ordering::Release);
            transfer_result
        });

        if let Some(error) = poll_error
            .into_inner()
            .expect("pause poll error mutex poisoned")
        {
            return Err(error);
        }
        result
    }
}

fn transition_snapshot(
    snapshot: &mut DurableDownloadSnapshot,
    next: DownloadState,
) -> Result<(), CoreError> {
    if snapshot.state == next {
        return Ok(());
    }
    let mut machine = DownloadStateMachine::new(snapshot.state);
    machine.transition(next)?;
    snapshot.state = machine.state();
    Ok(())
}

fn attached_file_removed(kind: crate::MediaKind) -> CoreError {
    let message = if kind == crate::MediaKind::Subtitle {
        "These subtitles were removed from the video"
    } else {
        "This audio language was removed from the video"
    };
    CoreError::new(ErrorKind::MissingAsset, message, false)
}

fn attached_item_missing(kind: crate::MediaKind) -> CoreError {
    let message = if kind == crate::MediaKind::Subtitle {
        "The video for these subtitles is no longer in the Library"
    } else {
        "The video for this audio language is no longer in the Library"
    };
    CoreError::new(ErrorKind::MissingAsset, message, false)
}

/// The download that carries a failed audio language on its own. A retryable failure
/// waits and retries like any download; a permanent one is listed as failed.
fn audio_language_follow_up(
    item: &DownloadWorkItem,
    asset: crate::DownloadPlanAsset,
    error: CoreError,
    now_epoch_ms: u64,
) -> crate::FollowUpDownload {
    let (state, retry_at_epoch_ms) = if error.retryable {
        let delay_ms = u64::try_from(retry_delay(1, 0).as_millis()).unwrap_or(u64::MAX);
        (
            DownloadState::RetryWait,
            Some(now_epoch_ms.saturating_add(delay_ms)),
        )
    } else {
        (DownloadState::Failed, None)
    };
    let mut quality = item.plan.quality.clone();
    quality.estimated_bytes = asset.expected_bytes;
    crate::FollowUpDownload {
        snapshot: DurableDownloadSnapshot {
            job_id: crate::audio_language_job_id(&item.job_id, &asset.asset_id),
            state,
            bytes_downloaded: 0,
            total_bytes: asset.expected_bytes,
            attempt: 0,
            retry_at_epoch_ms,
            last_error: Some(error),
        },
        plan: DownloadPlan {
            source: item.plan.source.clone(),
            title: item.plan.title.clone(),
            duration_ms: item.plan.duration_ms,
            quality,
            assets: vec![asset],
        },
        created_at_epoch_ms: now_epoch_ms,
    }
}

pub(crate) fn total_expected_bytes<'a>(
    assets: impl IntoIterator<Item = &'a crate::DownloadPlanAsset>,
) -> Option<u64> {
    let mut total = 0_u64;
    for asset in assets
        .into_iter()
        .filter(|asset| !artwork::is_artwork(asset))
    {
        total = total.checked_add(asset.expected_bytes?)?;
    }
    Some(total)
}
