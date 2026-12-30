use std::sync::{Arc, Mutex, MutexGuard};

use crate::audio_export::{self, Mp3ExportError, Mp3PcmEncoder};

/// Why the MP3 export encoder refused a format or a PCM chunk. The Android app
/// maps these to its own wording; export errors are user-visible.
#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum FfiMp3EncoderError {
    #[error("invalid input: {details}")]
    InvalidInput { details: String },
    #[error("unsupported: {details}")]
    Unsupported { details: String },
}

impl From<Mp3ExportError> for FfiMp3EncoderError {
    fn from(error: Mp3ExportError) -> Self {
        match error {
            Mp3ExportError::InvalidInput { message } => Self::InvalidInput { details: message },
            Mp3ExportError::Unsupported { message } => Self::Unsupported { details: message },
        }
    }
}

/// The default MP3 export bitrate in kbps for a sample rate: CBR 192 where
/// legal, else the largest legal MPEG-2/2.5 value (ADR 0009).
///
/// # Errors
/// [`FfiMp3EncoderError::InvalidInput`] when the sample rate is not a legal
/// MPEG Layer III rate.
#[uniffi::export]
pub fn ffi_mp3_default_bitrate_kbps(sample_rate_hz: u32) -> Result<u32, FfiMp3EncoderError> {
    audio_export::mp3_default_bitrate_kbps(sample_rate_hz).map_err(FfiMp3EncoderError::from)
}

/// A streaming MP3 encoder for audio export (ADR 0009).
///
/// The app decodes the stored track to interleaved 16-bit PCM with the platform
/// decoder, pushes it here in chunks, and writes what [`finish`](Self::finish)
/// returns to the file the viewer picked. The format is fixed at construction;
/// the encoder refuses a change of sample rate or channel count and illegal
/// bitrates instead of silently snapping or truncating.
///
/// The inner encoder is behind a mutex because uniffi objects are shared
/// through an `Arc`; PCM chunks are large, so the lock is never contended in
/// practice (one export at a time, one thread pushing).
#[derive(uniffi::Object)]
pub struct FfiMp3Encoder {
    inner: Mutex<Mp3PcmEncoder>,
}

#[uniffi::export]
impl FfiMp3Encoder {
    /// Create an encoder for one fixed format. CBR only.
    ///
    /// # Errors
    /// [`FfiMp3EncoderError::InvalidInput`] when the sample rate, channel count
    /// or CBR bitrate is not a legal MPEG Layer III value.
    #[uniffi::constructor]
    pub fn new(
        sample_rate_hz: u32,
        channels: u16,
        bitrate_kbps: u32,
    ) -> Result<Arc<Self>, FfiMp3EncoderError> {
        Ok(Arc::new(Self {
            inner: Mutex::new(Mp3PcmEncoder::new(sample_rate_hz, channels, bitrate_kbps)?),
        }))
    }

    /// Push one chunk of interleaved little-endian signed 16-bit PCM in the
    /// constructed format. The chunk must end on a whole 16-bit sample.
    ///
    /// # Errors
    /// [`FfiMp3EncoderError::InvalidInput`] after [`finish`](Self::finish) or on
    /// a partial trailing sample.
    pub fn push_pcm_s16le(&self, pcm_bytes: Vec<u8>) -> Result<(), FfiMp3EncoderError> {
        self.lock()
            .push_pcm_s16le(&pcm_bytes)
            .map_err(FfiMp3EncoderError::from)
    }

    /// End the stream and return the complete MP3 file bytes. The first frame is
    /// the completed LAME Info/Xing tag, so the file is gapless and seekable.
    /// The whole file is buffered in memory (about 1.4 MB per minute of audio at
    /// 192 kbps); PCM input is streamed, so this is the only large buffer.
    ///
    /// # Errors
    /// [`FfiMp3EncoderError::InvalidInput`] when called twice or when no PCM was
    /// pushed.
    pub fn finish(&self) -> Result<Vec<u8>, FfiMp3EncoderError> {
        self.lock().finish().map_err(FfiMp3EncoderError::from)
    }
}

impl FfiMp3Encoder {
    /// The encoder state survives a panic in an earlier call (the state machine
    /// keeps its invariants), so poisoning is recovered rather than propagated.
    fn lock(&self) -> MutexGuard<'_, Mp3PcmEncoder> {
        self.inner
            .lock()
            .unwrap_or_else(|poisoned| poisoned.into_inner())
    }
}
