#!/bin/sh
# Run LibraryAddAudioLanguageFixtureSourceInstrumentedTest on the connected device.
#
# The Android libraries under target/<abi>/debug must have been built with
# `--features fixture-sources`. With default libraries every method skips by an
# assumption and `am instrument` still reports OK, so each method is required to
# pass by name and any skip in the class fails.
#
# Arguments are passed on to run_instrumentation_class.py, which refuses a physical device
# without --allow-uninstall-on-physical-device.
set -eu

test_class=com.ekkus.offlineytplayer.ui.LibraryAddAudioLanguageFixtureSourceInstrumentedTest
logs=app/build/reports/androidFixtureSource
results=app/build/outputs/androidTest-results/connected
mkdir -p "$logs"

if ! ./gradlew --no-daemon assembleDebug assembleDebugAndroidTest > "$logs/build.log" 2>&1
then
    echo "ANDROID_FIXTURE_SOURCE_BUILD_FAILED"
    tail -n 80 "$logs/build.log" || true
    exit 1
fi

# Remove prior reports before executing so a cached/stale XML cannot pass the gate.
rm -rf "$results"
status=0
python3 scripts/run_instrumentation_class.py --class "$test_class" "$@" > "$logs/instrumentation.log" 2>&1 || status=$?
if [ "$status" -ne 0 ]; then
    tail -n 80 "$logs/instrumentation.log" || true
    python3 scripts/summarize_android_test_failures.py || true
fi

python3 scripts/assert_android_smoke_execution.py \
    --results-dir "$results" --required-class "$test_class" \
    --report-methods --forbid-skips \
    --required-test "$test_class#addingALanguageFromThePageDownloadsItAndItPlays" \
    --required-test "$test_class#aDeletedLanguageFileIsRepairedAndPlaysOfflineAsTheRememberedChoice" \
    --required-test "$test_class#aReplacedLanguageStaysUntilItsReplacementIsSavedAndItsRemovalConfirmed" \
    --required-test "$test_class#anAudioOnlyDownloadFromTheAddPagePlaysWithoutAVideoFile"
exit "$status"
