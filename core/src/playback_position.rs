use crate::{CoreError, LibraryStore};

pub const DEFAULT_PERSIST_INTERVAL_MS: u64 = 5_000;
/// The finished window is this fraction of the length (a tenth), within the bounds below.
pub const FINISHED_WINDOW_DIVISOR: u64 = 10;
/// However short the video, its last second counts as finished.
pub const MIN_FINISHED_WINDOW_MS: u64 = 1_000;
/// However long the video, no more than its last 30 seconds count as finished.
pub const MAX_FINISHED_WINDOW_MS: u64 = 30_000;

/// The one home of the playback-position rules; the app keeps none of its own.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct PlaybackPositionPolicy {
    pub persist_interval_ms: u64,
}

impl Default for PlaybackPositionPolicy {
    fn default() -> Self {
        Self {
            persist_interval_ms: DEFAULT_PERSIST_INTERVAL_MS,
        }
    }
}

impl PlaybackPositionPolicy {
    #[must_use]
    pub fn should_persist_periodically(&self, last_persisted_ms: u64, position_ms: u64) -> bool {
        position_ms.saturating_sub(last_persisted_ms) >= self.persist_interval_ms
    }

    /// Where a video watched up to `position_ms` starts next time, and what is stored for it:
    /// 0 once it is finished, otherwise the position.
    #[must_use]
    pub fn resume_position_ms(&self, position_ms: u64, duration_ms: Option<u64>) -> u64 {
        if self.is_finished(position_ms, duration_ms) {
            0
        } else {
            position_ms
        }
    }

    /// Finished means that no more than a tenth of the length is left, at least 1 second and at
    /// most 30. The start is never finished, nor is anything of an unknown or zero length.
    #[must_use]
    pub fn is_finished(&self, position_ms: u64, duration_ms: Option<u64>) -> bool {
        let Some(duration) = duration_ms.filter(|duration| *duration > 0) else {
            return false;
        };
        let window = (duration / FINISHED_WINDOW_DIVISOR)
            .clamp(MIN_FINISHED_WINDOW_MS, MAX_FINISHED_WINDOW_MS);
        position_ms > 0 && duration.saturating_sub(position_ms) <= window
    }
}

pub fn persist_playback_position(
    store: &LibraryStore,
    item_id: &str,
    position_ms: u64,
    duration_ms: Option<u64>,
    policy: PlaybackPositionPolicy,
) -> Result<bool, CoreError> {
    store.save_playback_position(item_id, policy.resume_position_ms(position_ms, duration_ms))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{LibraryItem, LocalAsset, MediaKind, SourceIdentity};

    fn item() -> LibraryItem {
        LibraryItem {
            item_id: "item-1".into(),
            source: SourceIdentity {
                provider: "fixture".into(),
                media_id: "source-1".into(),
                canonical_url: None,
            },
            display_title: "Fixture".into(),
            duration_ms: Some(60_000),
            quality_label: "720p".into(),
            assets: vec![LocalAsset {
                audio_label: None,
                asset_id: "combined".into(),
                kind: MediaKind::Video,
                relative_path: "items/item-1/video.mp4".into(),
                bytes: 1,
                sha256: None,
                mime_type: Some("video/mp4".into()),
            }],
            created_at_epoch_ms: 1,
            playback_position_ms: 0,
            completed: true,
        }
    }

    #[test]
    fn periodic_persistence_is_bounded() {
        let policy = PlaybackPositionPolicy::default();
        assert!(!policy.should_persist_periodically(10_000, 14_999));
        assert!(policy.should_persist_periodically(10_000, 15_000));
    }

    /// Length, and the earliest position that counts as finished.
    const BOUNDARIES: [(u64, u64); 8] = [
        (5_000, 4_000),
        (10_000, 9_000),
        (20_000, 18_000),
        (39_000, 35_100),
        (41_000, 36_900),
        (600_000, 570_000),
        (10_800_000, 10_770_000),
        (500, 1),
    ];

    #[test]
    fn a_position_is_finished_only_in_the_last_tenth_of_the_length() {
        let policy = PlaybackPositionPolicy::default();
        for (duration, first_finished) in BOUNDARIES {
            let length = Some(duration);
            for unfinished in [0, duration / 10, duration / 2, first_finished - 1] {
                if unfinished < first_finished {
                    assert_eq!(
                        policy.resume_position_ms(unfinished, length),
                        unfinished,
                        "{unfinished} of {duration}"
                    );
                }
            }
            for finished in [first_finished, duration - 1, duration, duration + 5_000] {
                assert_eq!(
                    policy.resume_position_ms(finished, length),
                    0,
                    "{finished} of {duration}"
                );
            }
        }
    }

    #[test]
    fn an_unknown_or_zero_length_is_never_finished() {
        let policy = PlaybackPositionPolicy::default();
        for duration in [None, Some(0)] {
            for position in [0, 1, 12_000, 10_800_000] {
                assert_eq!(policy.resume_position_ms(position, duration), position);
            }
        }
    }

    fn store_with(
        duration_ms: Option<u64>,
        playback_position_ms: u64,
    ) -> (tempfile::TempDir, LibraryStore) {
        let temp = tempfile::tempdir().unwrap();
        let store = LibraryStore::open(temp.path().join("library.sqlite3")).unwrap();
        let mut item = item();
        item.duration_ms = duration_ms;
        item.playback_position_ms = playback_position_ms;
        store.promote_completed("job-1", &item).unwrap();
        (temp, store)
    }

    fn read(store: &LibraryStore) -> u64 {
        let listed = store.list(None).unwrap()[0].playback_position_ms;
        let fetched = store.get("item-1").unwrap().unwrap().playback_position_ms;
        assert_eq!(listed, fetched);
        fetched
    }

    /// The column itself, without what reading it through the store does.
    fn stored(temp: &tempfile::TempDir) -> i64 {
        rusqlite::Connection::open(temp.path().join("library.sqlite3"))
            .unwrap()
            .query_row(
                "SELECT playback_position_ms FROM library_items",
                [],
                |row| row.get(0),
            )
            .unwrap()
    }

    #[test]
    fn a_finished_video_is_stored_as_the_start_and_others_as_they_are() {
        for (duration, first_finished) in BOUNDARIES {
            let (temp, store) = store_with(Some(duration), 0);
            let policy = PlaybackPositionPolicy::default();
            for position in [first_finished - 1, first_finished, duration] {
                assert!(
                    persist_playback_position(&store, "item-1", position, Some(duration), policy)
                        .unwrap()
                );
                let expected = if position < first_finished {
                    position
                } else {
                    0
                };
                assert_eq!(
                    stored(&temp),
                    i64::try_from(expected).unwrap(),
                    "{position} of {duration}"
                );
                assert_eq!(read(&store), expected, "{position} of {duration}");
            }
        }
    }

    #[test]
    fn an_unknown_or_zero_length_stores_the_position() {
        for duration in [None, Some(0)] {
            let (temp, store) = store_with(duration, 0);
            let policy = PlaybackPositionPolicy::default();
            assert!(persist_playback_position(&store, "item-1", 12_000, duration, policy).unwrap());
            assert_eq!(stored(&temp), 12_000);
            assert_eq!(read(&store), 12_000);
        }
    }

    /// Earlier builds stored the full length for anything in the last ten seconds.
    #[test]
    fn a_full_length_stored_by_an_earlier_build_reads_as_the_start() {
        for duration in [5_000, 20_000, 600_000] {
            assert_eq!(read(&store_with(Some(duration), duration).1), 0);
        }
        assert_eq!(read(&store_with(Some(20_000), 12_000).1), 12_000);
    }
}
