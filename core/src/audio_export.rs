//! MP3 export encoding (ADR 0009).
//!
//! A wrapper around the pinned `rusty_mp3` encoder that closes the hazards the
//! 2026-12-25 encoder trial found, so callers cannot hit them by accident:
//!
//! - The format is fixed at construction: only the nine legal MPEG Layer III
//!   sample rates (88.2 and 96 kHz have no resampler and are refused), 1 or 2
//!   channels (the encoder silently truncates more to the first two, so the app
//!   must downmix before pushing), and a CBR bitrate that is a legal Layer III
//!   value for the stream's MPEG version (the encoder silently snaps illegal
//!   ones to the nearest legal value).
//! - The sample rate and channel count cannot change part way through: every
//!   push carries the constructed format, and the encoder has no API to change
//!   it after the first push fixes the stream header.
//! - [`Mp3PcmEncoder::finish`] returns the whole file with the completed LAME
//!   Info/Xing tag frame first, so the output is gapless and seekable without
//!   the caller rewriting a packet.
//!
//! The encoder writes no ID3 tags; tagging is the app's job (ADR 0009 v1 scope).

use rusty_mp3::{Error as RustyMp3Error, Mp3Encoder, Mp3EncoderConfig};

/// The nine legal MPEG Layer III sample rates in Hz. 88.2 and 96 kHz are not
/// among them and have no resampler.
pub const MP3_LEGAL_SAMPLE_RATES_HZ: [u32; 9] = [
    8_000, 11_025, 12_000, 16_000, 22_050, 24_000, 32_000, 44_100, 48_000,
];

/// The export default the owner chose on 2026-12-30: CBR 192 kbps.
pub const MP3_DEFAULT_BITRATE_KBPS: u32 = 192;

/// Legal MPEG-1 (32/44.1/48 kHz) Layer III CBR bitrates in kbps.
const MP3_BITRATES_MPEG1_KBPS: [u32; 14] = [
    32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320,
];

/// Legal MPEG-2/2.5 (8–24 kHz) Layer III CBR bitrates in kbps; there is no
/// 192, 224, 256 or 320 here.
const MP3_BITRATES_MPEG2_KBPS: [u32; 14] =
    [8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160];

/// Why an MP3 export encode refused its input or configuration.
#[derive(Debug, Clone, PartialEq, Eq, thiserror::Error)]
pub enum Mp3ExportError {
    /// A sample rate, channel count, CBR bitrate or PCM chunk the encoder cannot
    /// take. The caller must fix it; retrying will not help.
    #[error("invalid input: {message}")]
    InvalidInput { message: String },
    /// The encoder itself refused something the wrapper let through. Should not
    /// happen: the wrapper validates everything it can up front.
    #[error("unsupported: {message}")]
    Unsupported { message: String },
}

impl Mp3ExportError {
    fn invalid(message: impl Into<String>) -> Self {
        Self::InvalidInput {
            message: message.into(),
        }
    }

    fn unsupported(message: impl Into<String>) -> Self {
        Self::Unsupported {
            message: message.into(),
        }
    }
}

fn legal_bitrates_kbps(sample_rate_hz: u32) -> Option<&'static [u32; 14]> {
    match sample_rate_hz {
        32_000 | 44_100 | 48_000 => Some(&MP3_BITRATES_MPEG1_KBPS),
        8_000 | 11_025 | 12_000 | 16_000 | 22_050 | 24_000 => Some(&MP3_BITRATES_MPEG2_KBPS),
        _ => None,
    }
}

/// The default export bitrate for a sample rate: [`MP3_DEFAULT_BITRATE_KBPS`]
/// (192) for MPEG-1 rates, else the largest legal MPEG-2/2.5 value (160).
///
/// # Errors
/// [`Mp3ExportError::InvalidInput`] when the sample rate is not a legal Layer III
/// rate.
pub fn mp3_default_bitrate_kbps(sample_rate_hz: u32) -> Result<u32, Mp3ExportError> {
    let table = legal_bitrates_kbps(sample_rate_hz).ok_or_else(|| {
        Mp3ExportError::invalid(format!(
            "{sample_rate_hz} Hz is not a legal MPEG Layer III sample rate"
        ))
    })?;
    Ok(*table
        .iter()
        .filter(|bitrate| **bitrate <= MP3_DEFAULT_BITRATE_KBPS)
        .max()
        .expect("both bitrate tables contain values at or below the default"))
}

/// A streaming MP3 encoder with the trial's hazards closed (module docs).
///
/// The format is fixed at construction. Push interleaved little-endian signed
/// 16-bit PCM in any chunk size, then [`finish`](Self::finish) for the complete
/// MP3 file bytes. v1 buffers the finished file in memory; PCM input is streamed.
pub struct Mp3PcmEncoder {
    encoder: Mp3Encoder,
    sample_rate_hz: u32,
    channels: u16,
    bitrate_kbps: u32,
    samples_pushed: u64,
    finished: bool,
}

impl Mp3PcmEncoder {
    /// Create an encoder for one fixed format. CBR only: export never uses VBR
    /// (ADR 0009).
    ///
    /// # Errors
    /// [`Mp3ExportError::InvalidInput`] when the sample rate is not one of the
    /// nine legal Layer III rates, the channel count is not 1 or 2, or the CBR
    /// bitrate is not a legal Layer III value for the sample rate's MPEG version.
    pub fn new(
        sample_rate_hz: u32,
        channels: u16,
        bitrate_kbps: u32,
    ) -> Result<Self, Mp3ExportError> {
        if !MP3_LEGAL_SAMPLE_RATES_HZ.contains(&sample_rate_hz) {
            return Err(Mp3ExportError::invalid(format!(
                "sample rate {sample_rate_hz} Hz is not a legal MPEG Layer III rate \
                 (legal: 8, 11.025, 12, 16, 22.05, 24, 32, 44.1, 48 kHz)"
            )));
        }
        if channels == 0 || channels > 2 {
            return Err(Mp3ExportError::invalid(format!(
                "channel count {channels} is not 1 (mono) or 2 (stereo); \
                 downmix more channels before encoding"
            )));
        }
        let legal = legal_bitrates_kbps(sample_rate_hz).expect("sample rate validated above");
        if !legal.contains(&bitrate_kbps) {
            return Err(Mp3ExportError::invalid(format!(
                "CBR {bitrate_kbps} kbps is not a legal Layer III bitrate at \
                 {sample_rate_hz} Hz (legal: {legal:?})"
            )));
        }
        Ok(Self {
            encoder: Mp3Encoder::new(Mp3EncoderConfig {
                bitrate_kbps,
                vbr_quality: None,
            }),
            sample_rate_hz,
            channels,
            bitrate_kbps,
            samples_pushed: 0,
            finished: false,
        })
    }

    #[must_use]
    pub const fn sample_rate_hz(&self) -> u32 {
        self.sample_rate_hz
    }

    #[must_use]
    pub const fn channels(&self) -> u16 {
        self.channels
    }

    #[must_use]
    pub const fn bitrate_kbps(&self) -> u32 {
        self.bitrate_kbps
    }

    /// Push one chunk of interleaved little-endian signed 16-bit PCM in the
    /// constructed format. Every push must use the same format; the encoder has
    /// no API to change it after the first push fixes the stream header, which
    /// is how the trial's "silent rate change" hazard is closed.
    ///
    /// # Errors
    /// [`Mp3ExportError::InvalidInput`] after [`finish`](Self::finish), or when
    /// the chunk ends with a partial 16-bit sample.
    pub fn push_pcm_s16le(&mut self, pcm_bytes: &[u8]) -> Result<(), Mp3ExportError> {
        if self.finished {
            return Err(Mp3ExportError::invalid("cannot push PCM after finish"));
        }
        if !pcm_bytes.len().is_multiple_of(2) {
            return Err(Mp3ExportError::invalid(
                "PCM chunk ends with a partial 16-bit sample",
            ));
        }
        self.encoder
            .push_pcm_s16le(pcm_bytes, self.channels, self.sample_rate_hz)
            .map_err(map_encoder_error)?;
        self.samples_pushed += (pcm_bytes.len() / 2 / usize::from(self.channels)) as u64;
        Ok(())
    }

    /// End the stream and return the complete MP3 file bytes. The first frame is
    /// the completed LAME Info/Xing tag, so the file is gapless and seekable.
    /// The whole file is buffered in memory (ADR 0009 v1).
    ///
    /// # Errors
    /// [`Mp3ExportError::InvalidInput`] when called twice or when nothing was
    /// pushed; [`Mp3ExportError::Unsupported`] if the encoder fails unexpectedly
    /// while draining.
    pub fn finish(&mut self) -> Result<Vec<u8>, Mp3ExportError> {
        if self.finished {
            return Err(Mp3ExportError::invalid("finish was already called"));
        }
        if self.samples_pushed == 0 {
            return Err(Mp3ExportError::invalid(
                "no PCM was pushed, so there is nothing to encode",
            ));
        }
        self.finished = true;
        self.encoder.finish();
        let mut file = Vec::new();
        loop {
            match self.encoder.next_packet() {
                Ok(packet) => file.extend_from_slice(&packet),
                Err(RustyMp3Error::Eof) => break,
                Err(error) => return Err(map_encoder_error(error)),
            }
        }
        if file.is_empty() {
            return Err(Mp3ExportError::unsupported(
                "the encoder produced no packets",
            ));
        }
        Ok(file)
    }
}

fn map_encoder_error(error: RustyMp3Error) -> Mp3ExportError {
    match error {
        RustyMp3Error::Unsupported(message) => Mp3ExportError::unsupported(message),
        other => Mp3ExportError::unsupported(format!("encoder failure: {other}")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// A 440 Hz sine at -6 dBFS, interleaved LE s16, `samples` per channel.
    fn sine_pcm(samples: usize, channels: u16, sample_rate_hz: u32) -> Vec<u8> {
        let mut bytes = Vec::with_capacity(samples * usize::from(channels) * 2);
        for index in 0..samples {
            let phase = 2.0 * std::f32::consts::PI * 440.0 * index as f32 / sample_rate_hz as f32;
            let value = (phase.sin() * 16_384.0) as i16;
            for _ in 0..channels {
                bytes.extend_from_slice(&value.to_le_bytes());
            }
        }
        bytes
    }

    fn assert_is_mp3_file(file: &[u8]) {
        assert!(
            file.len() > 1_000,
            "file is implausibly small: {} bytes",
            file.len()
        );
        assert_eq!(file[0], 0xFF, "missing MPEG frame sync");
        assert_eq!(file[1] & 0xE0, 0xE0, "missing MPEG frame sync");
        let tag = file
            .windows(4)
            .position(|window| window == b"Info")
            .expect("no LAME Info tag frame in the file");
        assert!(tag < 2_048, "Info tag is too far in: byte {tag}");
    }

    fn expected_bytes(bitrate_kbps: u32, seconds: u32) -> usize {
        (bitrate_kbps as usize) * 1_000 / 8 * (seconds as usize)
    }

    #[test]
    fn rejects_sample_rates_the_encoder_cannot_take() {
        for rate in [0, 7_999, 11_000, 43_200, 88_200, 96_000, u32::MAX] {
            assert!(
                matches!(
                    Mp3PcmEncoder::new(rate, 2, 192),
                    Err(Mp3ExportError::InvalidInput { .. })
                ),
                "{rate} Hz should be refused"
            );
        }
        for rate in MP3_LEGAL_SAMPLE_RATES_HZ {
            assert!(
                Mp3PcmEncoder::new(rate, 2, 128).is_ok(),
                "{rate} Hz should be accepted"
            );
        }
    }

    #[test]
    fn rejects_bitrates_that_are_not_legal_layer_iii_values() {
        // MPEG-1: 192 is legal; 0, 1 and 200 are not (the encoder snaps them).
        assert!(Mp3PcmEncoder::new(44_100, 2, 200).is_err());
        assert!(Mp3PcmEncoder::new(44_100, 2, 0).is_err());
        assert!(Mp3PcmEncoder::new(44_100, 2, 192).is_ok());
        assert!(Mp3PcmEncoder::new(48_000, 2, 320).is_ok());
        // MPEG-2/2.5: 192/224/256/320 do not exist; 160 is the top.
        assert!(Mp3PcmEncoder::new(16_000, 2, 192).is_err());
        assert!(Mp3PcmEncoder::new(22_050, 1, 320).is_err());
        assert!(Mp3PcmEncoder::new(8_000, 1, 160).is_ok());
        assert!(Mp3PcmEncoder::new(24_000, 2, 8).is_ok());
    }

    #[test]
    fn refuses_zero_and_multichannel_counts() {
        // 0 channels is the trial's "treated as mono" hazard; more than 2 is the
        // silent-truncation hazard. Both are refused instead.
        for channels in [0, 3, 6, u16::MAX] {
            assert!(
                Mp3PcmEncoder::new(44_100, channels, 192).is_err(),
                "{channels} channels should be refused"
            );
        }
        assert!(Mp3PcmEncoder::new(44_100, 1, 192).is_ok());
        assert!(Mp3PcmEncoder::new(44_100, 2, 192).is_ok());
    }

    #[test]
    fn default_bitrate_follows_the_mpeg_version() {
        assert_eq!(mp3_default_bitrate_kbps(44_100).unwrap(), 192);
        assert_eq!(mp3_default_bitrate_kbps(48_000).unwrap(), 192);
        assert_eq!(mp3_default_bitrate_kbps(32_000).unwrap(), 192);
        assert_eq!(mp3_default_bitrate_kbps(24_000).unwrap(), 160);
        assert_eq!(mp3_default_bitrate_kbps(16_000).unwrap(), 160);
        assert_eq!(mp3_default_bitrate_kbps(8_000).unwrap(), 160);
        assert!(mp3_default_bitrate_kbps(88_200).is_err());
    }

    #[test]
    fn encodes_one_second_of_stereo_sine() {
        let mut encoder = Mp3PcmEncoder::new(44_100, 2, 192).unwrap();
        // Push in chunks, the way the app streams decoded PCM.
        for chunk in sine_pcm(44_100, 2, 44_100).chunks(4_096) {
            encoder.push_pcm_s16le(chunk).unwrap();
        }
        let file = encoder.finish().unwrap();
        assert_is_mp3_file(&file);
        let expected = expected_bytes(192, 1);
        assert!(
            file.len() > expected * 3 / 4 && file.len() < expected * 5 / 4,
            "file size {} is far from the ~{expected} bytes 192 kbps implies",
            file.len()
        );
    }

    #[test]
    fn encoding_is_deterministic() {
        let pcm = sine_pcm(44_100, 2, 44_100);
        let mut first = Mp3PcmEncoder::new(44_100, 2, 192).unwrap();
        first.push_pcm_s16le(&pcm).unwrap();
        let first = first.finish().unwrap();
        let mut second = Mp3PcmEncoder::new(44_100, 2, 192).unwrap();
        second.push_pcm_s16le(&pcm).unwrap();
        let second = second.finish().unwrap();
        assert_eq!(first, second);
    }

    #[test]
    fn encodes_mono_and_low_sample_rate_streams() {
        let mut mono = Mp3PcmEncoder::new(48_000, 1, 128).unwrap();
        mono.push_pcm_s16le(&sine_pcm(48_000, 1, 48_000)).unwrap();
        let mono_file = mono.finish().unwrap();
        assert_is_mp3_file(&mono_file);

        // 22.05 kHz is MPEG-2: 576 samples per frame, 160 kbps top bitrate.
        let mut low = Mp3PcmEncoder::new(22_050, 2, 160).unwrap();
        low.push_pcm_s16le(&sine_pcm(22_050, 2, 22_050)).unwrap();
        let low_file = low.finish().unwrap();
        assert_is_mp3_file(&low_file);
    }

    #[test]
    fn very_short_input_still_produces_a_file() {
        let mut encoder = Mp3PcmEncoder::new(44_100, 2, 192).unwrap();
        // A handful of samples: rusty_mp3 primes and pads to at least two frames.
        encoder.push_pcm_s16le(&sine_pcm(64, 2, 44_100)).unwrap();
        let file = encoder.finish().unwrap();
        assert!(!file.is_empty());
        assert_eq!(file[0], 0xFF);
    }

    #[test]
    fn state_machine_errors() {
        let mut encoder = Mp3PcmEncoder::new(44_100, 2, 192).unwrap();
        // Finish with nothing pushed is a caller bug, not an empty file, and
        // leaves the encoder usable.
        assert!(matches!(
            encoder.finish(),
            Err(Mp3ExportError::InvalidInput { .. })
        ));
        encoder.push_pcm_s16le(&sine_pcm(1_024, 2, 44_100)).unwrap();
        assert!(encoder.finish().is_ok());
        // A second finish is refused.
        assert!(matches!(
            encoder.finish(),
            Err(Mp3ExportError::InvalidInput { .. })
        ));
        // Pushing after finish is refused.
        assert!(matches!(
            encoder.push_pcm_s16le(&[0; 4]),
            Err(Mp3ExportError::InvalidInput { .. })
        ));
    }

    #[test]
    fn partial_sample_chunk_is_refused_and_empty_chunk_is_a_no_op() {
        let mut encoder = Mp3PcmEncoder::new(44_100, 2, 192).unwrap();
        assert!(matches!(
            encoder.push_pcm_s16le(&[0, 1, 2]),
            Err(Mp3ExportError::InvalidInput { .. })
        ));
        assert!(encoder.push_pcm_s16le(&[]).is_ok());
        encoder.push_pcm_s16le(&sine_pcm(1_024, 2, 44_100)).unwrap();
        assert!(encoder.finish().is_ok());
    }

    #[test]
    fn accessors_report_the_constructed_format() {
        let encoder = Mp3PcmEncoder::new(22_050, 1, 160).unwrap();
        assert_eq!(encoder.sample_rate_hz(), 22_050);
        assert_eq!(encoder.channels(), 1);
        assert_eq!(encoder.bitrate_kbps(), 160);
    }
}
