//! Bounded-range ("chunked") transfers.
//!
//! Some media hosts throttle a long or open-ended request to a crawl but serve short ranged
//! requests at full speed (YouTube's CDN: a 10 MiB range takes a second, the same file in one
//! request takes minutes). For an asset whose size the provider told us, fetch it as a series of
//! bounded `Range` requests instead. A server that ignores `Range` answers `200`; then nothing has
//! been written yet and the ordinary single-request transfer carries on from that response.

use super::*;
use reqwest::header::CONTENT_RANGE;

/// Largest range requested at once. Hosts that throttle serve ranges up to exactly this size
/// quickly; a bigger one is throttled part-way through.
pub(super) const RANGE_CHUNK_BYTES: u64 = 10 * 1024 * 1024;
/// Assets at or below this size are not worth a ranged probe: even throttled they finish quickly.
const RANGED_MIN_ASSET_BYTES: u64 = 1024 * 1024;

/// What the ranged path did with a request.
pub(super) enum ChunkedOutcome {
    /// The asset was fetched, verified and promoted.
    Done(TransferResult),
    /// Ranged transfer does not apply; nothing was written. Do the ordinary transfer.
    NotApplicable,
    /// The server ignored `Range` and answered the first request with the whole asset. Nothing
    /// was written; the ordinary transfer continues from this response instead of asking again.
    ServerIgnoresRange(Response),
}

impl DownloadEngine {
    fn range_chunk_bytes(&self) -> u64 {
        #[cfg(test)]
        if let Some(bytes) = self.test_range_chunk_bytes {
            return bytes;
        }
        RANGE_CHUNK_BYTES
    }

    fn request_range(&self, url: &str, first: u64, last: u64) -> Result<Response, CoreError> {
        self.client
            .get(url)
            .header(RANGE, format!("bytes={first}-{last}"))
            .send()
            .map_err(map_reqwest_error)
    }

    /// Transfers `request` in bounded ranges when that applies.
    pub(super) fn try_chunked_transfer(
        &self,
        request: &TransferRequest,
        cancel: &AtomicBool,
        on_progress: &mut impl FnMut(u64) -> Result<(), CoreError>,
        final_path: &Path,
        partial_path: &Path,
        existing: u64,
    ) -> Result<ChunkedOutcome, CoreError> {
        let chunk = self.range_chunk_bytes();
        let threshold = chunk.min(RANGED_MIN_ASSET_BYTES);
        let Some(expected) = request.expected_bytes.filter(|bytes| *bytes > threshold) else {
            return Ok(ChunkedOutcome::NotApplicable);
        };
        // A partial that came with resume validators was written by the ordinary path, which
        // knows how to check them; a partial longer than the asset is not ours to extend.
        if existing > expected
            || (existing > 0 && crate::resume::resume_metadata_path(partial_path).exists())
        {
            return Ok(ChunkedOutcome::NotApplicable);
        }
        // Ranged transfers record no validators, so a leftover partial cannot be shown to be the
        // same representation the server offers now. Like the ordinary path, start again and
        // require room for the whole asset, whatever the server would answer.
        if existing > 0 {
            self.preflight_transfer_space(request, 0)?;
        }
        let mut position = 0_u64;
        let mut file: Option<File> = None;
        let mut buffer = vec![0_u8; COPY_BUFFER_BYTES];
        while position < expected {
            let last = position.saturating_add(chunk).min(expected) - 1;
            let mut response = self.request_range(&request.url, position, last)?;
            if response.status() == reqwest::StatusCode::OK {
                if file.is_none() {
                    // The server ignores Range: let the ordinary transfer use this response.
                    return Ok(ChunkedOutcome::ServerIgnoresRange(response));
                }
                return Err(CoreError::new(
                    ErrorKind::IntegrityFailure,
                    "Server stopped honoring range requests mid-transfer",
                    true,
                ));
            }
            ensure_success(&response)?;
            let body_bytes = last - position + 1;
            if !range_matches(&response, position, last, expected, body_bytes) {
                return Err(CoreError::new(
                    ErrorKind::IntegrityFailure,
                    "Server returned an inconsistent range",
                    true,
                ));
            }
            if file.is_none() {
                if existing > 0 {
                    // No validators were recorded for it, so it cannot be shown to be the same
                    // representation the server offers now.
                    fs::remove_file(partial_path).map_err(io_error)?;
                }
                clear_resume_representation(partial_path)?;
                let mut opened = open_partial(partial_path, false)?;
                opened.set_len(0).map_err(io_error)?;
                opened.seek(SeekFrom::Start(0)).map_err(io_error)?;
                file = Some(opened);
            }
            let out = file.as_mut().expect("opened above");
            let mut received = 0_u64;
            loop {
                if cancel.load(Ordering::Relaxed) {
                    drop(file.take());
                    if !self.policy.retain_partial_on_cancel {
                        let _ = fs::remove_file(partial_path);
                        clear_resume_representation(partial_path)?;
                    }
                    return Err(CoreError::new(
                        ErrorKind::Canceled,
                        "Download canceled",
                        false,
                    ));
                }
                let count = response.read(&mut buffer).map_err(remote_body_read_error)?;
                if count == 0 {
                    break;
                }
                received += count as u64;
                if received > body_bytes {
                    return Err(CoreError::new(
                        ErrorKind::IntegrityFailure,
                        "Downloaded range exceeded the requested size",
                        true,
                    ));
                }
                out.write_all(&buffer[..count]).map_err(io_error)?;
                if let Err(error) = on_progress(position + received) {
                    drop(file.take());
                    if error.kind == ErrorKind::Canceled && !self.policy.retain_partial_on_cancel {
                        let _ = fs::remove_file(partial_path);
                        clear_resume_representation(partial_path)?;
                    }
                    return Err(error);
                }
            }
            if received != body_bytes {
                return Err(CoreError::new(
                    ErrorKind::IntegrityFailure,
                    "Response body was shorter than its declared content length",
                    true,
                ));
            }
            position += received;
        }
        if let Some(out) = file.take() {
            out.sync_all().map_err(io_error)?;
        }

        let digest = sha256_file(partial_path)?;
        if request
            .expected_sha256
            .as_ref()
            .is_some_and(|expected| !expected.eq_ignore_ascii_case(&digest))
        {
            return Err(CoreError::new(
                ErrorKind::IntegrityFailure,
                "Downloaded asset checksum did not match",
                false,
            ));
        }
        #[cfg(test)]
        test_hooks::before_publication(final_path);
        ensure_path_not_symlink(final_path)?;
        fs::rename(partial_path, final_path).map_err(io_error)?;
        clear_resume_representation(partial_path)?;
        Ok(ChunkedOutcome::Done(TransferResult {
            relative_path: request.relative_path.clone(),
            bytes: expected,
            sha256: digest,
            resumed: false,
        }))
    }
}

/// A `206` whose `Content-Range` is exactly `bytes first-last/total` and whose declared length
/// (when present) is the size of that range.
fn range_matches(response: &Response, first: u64, last: u64, total: u64, body_bytes: u64) -> bool {
    if response.status() != reqwest::StatusCode::PARTIAL_CONTENT {
        return false;
    }
    let Some(value) = response
        .headers()
        .get(CONTENT_RANGE)
        .and_then(|value| value.to_str().ok())
    else {
        return false;
    };
    let Some((range, complete)) = value
        .strip_prefix("bytes ")
        .and_then(|rest| rest.split_once('/'))
    else {
        return false;
    };
    let Some((got_first, got_last)) = range.split_once('-') else {
        return false;
    };
    let parsed = (
        got_first.parse::<u64>().ok(),
        got_last.parse::<u64>().ok(),
        complete.parse::<u64>().ok(),
    );
    if parsed != (Some(first), Some(last), Some(total)) {
        return false;
    }
    response
        .headers()
        .get(CONTENT_LENGTH)
        .and_then(|value| value.to_str().ok())
        .and_then(|value| value.parse::<u64>().ok())
        .is_none_or(|declared| declared == body_bytes)
}
