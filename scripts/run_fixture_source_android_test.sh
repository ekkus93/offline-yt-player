#!/bin/sh
# Run the fixture-source classes on the connected device.
#
# The Android libraries under target/<abi>/debug must have been built with
# `--features fixture-sources`. With default libraries every method skips by an
# assumption and `am instrument` still reports OK, so each method is required to
# pass by name and any skip in a class fails. Every class runs even after a
# failure so one run reports all of them.
#
# Arguments are passed on to run_instrumentation_class.py, which refuses a physical device
# without --allow-uninstall-on-physical-device.
set -eu

ui=com.ekkus.offlineytplayer.ui
logs=app/build/reports/androidFixtureSource
results=app/build/outputs/androidTest-results/connected
mkdir -p "$logs"

if ! ./gradlew --no-daemon assembleDebug assembleDebugAndroidTest > "$logs/build.log" 2>&1
then
    echo "ANDROID_FIXTURE_SOURCE_BUILD_FAILED"
    tail -n 80 "$logs/build.log" || true
    exit 1
fi

failed=0
for name in \
    LibraryAddAudioLanguageFixtureSourceInstrumentedTest \
    LibraryAudioReplacementFlowFixtureSourceInstrumentedTest \
    LibraryAddSubtitlesFixtureSourceInstrumentedTest \
    ChooseAgainFixtureSourceInstrumentedTest \
    AddRefusedLinkFixtureSourceInstrumentedTest
do
    test_class=$ui.$name
    case "$name" in
        LibraryAddAudioLanguageFixtureSourceInstrumentedTest) methods="
            addingALanguageFromThePageDownloadsItAndItPlays
            aDeletedLanguageFileIsRepairedAndPlaysOfflineAsTheRememberedChoice
            aReplacedLanguageStaysUntilItsReplacementIsSavedAndItsRemovalConfirmed
            anAudioOnlyDownloadFromTheAddPagePlaysWithoutAVideoFile" ;;
        LibraryAudioReplacementFlowFixtureSourceInstrumentedTest) methods="
            aReplacedLanguageGoesOnlyAfterFailuresLossAndRepairAreBehindIt" ;;
        LibraryAddSubtitlesFixtureSourceInstrumentedTest) methods="
            addingSubtitlesFromThePageDownloadsThemAndThePlayerShowsThem
            deletedSubtitlesAreRepairedFromThePage" ;;
        ChooseAgainFixtureSourceInstrumentedTest) methods="
            theStoppedDownloadFinishesWithTheChosenAudioAndTheSavedVideo
            cancelChangesNothingAndAnUnreachableSourceCanBeTriedAgain" ;;
        AddRefusedLinkFixtureSourceInstrumentedTest) methods="
            anUnavailableVideoSaysItIsUnavailable
            anOfflineLiveStreamSaysTheSame
            aVideoThatNeedsSignInSaysSo" ;;
    esac
    set_of_required=""
    for method in $methods; do
        set_of_required="$set_of_required --required-test $test_class#$method"
    done

    # Remove prior reports before executing so a cached/stale XML cannot pass the gate.
    rm -rf "$results"
    status=0
    python3 scripts/run_instrumentation_class.py --class "$test_class" "$@" \
        > "$logs/$name.log" 2>&1 || status=$?
    if [ "$status" -ne 0 ]; then
        tail -n 80 "$logs/$name.log" || true
        python3 scripts/summarize_android_test_failures.py || true
        failed=1
    fi
    # Keep each class's report: the next class clears the results directory.
    if [ -d "$results" ]; then
        mkdir -p "$logs/$name-results"
        cp -R "$results"/. "$logs/$name-results"/
    fi

    # shellcheck disable=SC2086
    python3 scripts/assert_android_smoke_execution.py \
        --results-dir "$results" --required-class "$test_class" \
        --report-methods --forbid-skips $set_of_required || failed=1
done
exit "$failed"
