#!/bin/sh
# Device acceptance for FIX-33 (Diagnostics) and FIX-34 (real Library) on one pinned device.
#
#   ANDROID_SERIAL=<serial> sh scripts/run_a54_acceptance.sh [--fixture-core] [--no-build]
#
# Without --fixture-core: DiagnosticsPageInstrumentedTest and the two real-Library classes, which
# need default-feature Android libraries under target/<abi>/debug. With --fixture-core: the two
# successful-add classes, which need libraries built with `--features fixture-sources`. The APKs
# are checked for the flavor the flag claims.
#
# Both APKs are built as com.ekkus.offlineytplayer.bench (scripts/bench_application_id.gradle).
# Only that package and its test package are installed and uninstalled, so an installed personal
# app and its Library are left alone. No system setting is changed. --no-build reuses the APKs
# under app/build, which must be .bench ones.
#
# Each class runs on a fresh install. Every listed method must be reported as passed: a skipped
# method fails the run even though `am instrument` prints OK. Evidence goes to
# tmp/a54-acceptance/<time>-<flavor>/.
set -eu

usage="usage: ANDROID_SERIAL=<serial> $0 [--fixture-core] [--no-build]"

if [ -z "${ANDROID_SERIAL:-}" ]; then
    echo "Set ANDROID_SERIAL to the device to test (see 'adb devices')." >&2
    exit 2
fi
export ANDROID_SERIAL

flavor=default
build=yes
for arg in "$@"; do
    case "$arg" in
        --fixture-core) flavor=fixture ;;
        --no-build) build=no ;;
        *) echo "$usage" >&2; exit 2 ;;
    esac
done

adb_bin=${ADB:-adb}
if ! command -v "$adb_bin" >/dev/null 2>&1; then
    adb_bin="${ANDROID_HOME:-$HOME/Android/Sdk}/platform-tools/adb"
fi
export ADB="$adb_bin"
# The newest installed build-tools.
aapt2=${AAPT2:-$(ls -d "${ANDROID_HOME:-$HOME/Android/Sdk}"/build-tools/*/aapt2 2>/dev/null | sort -V | tail -n 1)}
adb_cmd() { "$adb_bin" -s "$ANDROID_SERIAL" "$@"; }
prop() { adb_cmd shell getprop "$1" | tr -d '\r'; }

# Documents under docs/ cannot change the APKs; anything else that differs from HEAD can.
dirty=$(git status --porcelain -- . ':!docs')
if [ -n "$dirty" ]; then
    echo "The tree is not clean; commit or remove these first:" >&2
    echo "$dirty" >&2
    exit 2
fi
head_sha=$(git rev-parse HEAD)
for ancestor in eba6d0e 999a923; do
    if ! git merge-base --is-ancestor "$ancestor" HEAD; then
        echo "HEAD $head_sha does not descend from $ancestor." >&2
        exit 2
    fi
done

if [ "$(adb_cmd get-state 2>/dev/null)" != "device" ]; then
    echo "Device $ANDROID_SERIAL is not connected and ready." >&2
    exit 2
fi

ui=com.ekkus.offlineytplayer.ui
if [ "$flavor" = fixture ]; then
    classes="LibraryAddAudioLanguageFixtureSourceInstrumentedTest
LibraryAddSubtitlesFixtureSourceInstrumentedTest"
else
    classes="DiagnosticsPageInstrumentedTest
LibraryAudioLanguagesRealLibraryInstrumentedTest
LibrarySubtitlesRealLibraryInstrumentedTest"
fi

required_methods() {
    case "$1" in
        DiagnosticsPageInstrumentedTest) echo "
            aboutLeadsToTheListOfVideosAndBackReturnsThroughEachPage
            openingAVideoShowsItsSourceAndEveryFileAndOnlyOneStaysOpen
            anEmptyLibrarySaysSoAndOffersNoExport
            aLibraryThatIsNotReadyIsNotCalledEmpty
            exportSharesTheFactsOfEveryVideoAsPlainText
            tappingTheRowUnderAnOpenVideoKeepsItsTitleInPlace
            tappingTheRowUnderAnOpenVideoInAShortListKeepsItsTitleInPlace
            aRowNearTheEndReturnsToItsPlaceOnceItsDetailsHaveLoaded
            tappingARowAboveTheOpenVideoKeepsItsTitleInPlace
            aTouchDragWhileLoadingIsKeptWhenTheDetailsArrive
            aSemanticsScrollByWhileLoadingIsKeptWhenTheDetailsArrive
            aSemanticsScrollToIndexWhileLoadingIsKeptWhenTheDetailsArrive
            detailsArrivingDuringAFlingDoNotStopIt
            detailsArrivingDuringASemanticsScrollDoNotStopIt
            theLaterTapWinsWhenTheEarlierDetailsArriveFirst
            theLaterTapWinsWhenTheEarlierDetailsArriveLast" ;;
        LibraryAudioLanguagesRealLibraryInstrumentedTest) echo "
            removingALanguageDeletesItFromThePageTheDatabaseAndTheDisk
            offeredSizesAreThoseBesideTheStoredOriginalsContainer
            aLanguageDownloadedForALibraryVideoArrivesOnThePageAndPlays
            aDeletedLanguageFileIsShownAsMissingAndItsStaleRecordCanBeRemoved
            aFailedReplacementKeepsTheOldLanguageAndTheFailureOutlivesTheActivity
            noKindOfFailedAdditionCostsTheViewerAStoredLanguage
            removingAReplacedLanguageNeedsEveryReplacementOnThisPhone
            cancelingARemovalOfLongNamedLanguagesKeepsEveryFileAndConfirmingRemovesThoseListed
            tracksWithTheReservedLookingIdsAreListedPlayedRememberedAndRemoved
            tracksWithOneNameAreToldApartAndTheOneChosenForRemovalIsRemoved
            oneTrackIdInTwoVideosKeepsItsOwnNameOnEveryScreenAndRemovingOneLeavesTheOther" ;;
        LibrarySubtitlesRealLibraryInstrumentedTest) echo "
            savedSubtitlesAreListedAndMoreNeedAConnection
            removingAsksFirstAndDeletesOnlyThatSubtitle
            aMissingFileStaysListedAndCanBeRemoved
            thePlayerFollowsARemovalOfTheSubtitlesItWasShowing
            atTheLargestTextTheRowsAndTheRemovalStepStayReachable" ;;
        LibraryAddAudioLanguageFixtureSourceInstrumentedTest) echo "
            addingALanguageFromThePageDownloadsItAndItPlays
            aDeletedLanguageFileIsRepairedAndPlaysOfflineAsTheRememberedChoice
            aReplacedLanguageStaysUntilItsReplacementIsSavedAndItsRemovalConfirmed
            anAudioOnlyDownloadFromTheAddPagePlaysWithoutAVideoFile" ;;
        LibraryAddSubtitlesFixtureSourceInstrumentedTest) echo "
            addingSubtitlesFromThePageDownloadsThemAndThePlayerShowsThem
            deletedSubtitlesAreRepairedFromThePage" ;;
    esac
}

suffix=.bench
package=com.ekkus.offlineytplayer$suffix
export OYP_APPLICATION_ID_SUFFIX="$suffix"
out=tmp/a54-acceptance/$(date -u +%Y%m%dT%H%M%SZ)-$flavor
mkdir -p "$out"
evidence=$out/evidence.txt
: > "$evidence"
note() { echo "$*" | tee -a "$evidence"; }

note "A54_ACCEPTANCE started=$(date -u +%Y-%m-%dT%H:%M:%SZ)"
note "serial=$ANDROID_SERIAL model=$(prop ro.product.model) android=$(prop ro.build.version.release) sdk=$(prop ro.build.version.sdk)"
note "device_build_type=$(prop ro.build.type) fingerprint=$(prop ro.build.fingerprint)"
note "app_build_type=debug package=$package rust_profile=debug core=$flavor"
note "git_head=$head_sha"

# A screen that is off or locked fails Compose tests; say so instead of changing anything.
note "screen=$(adb_cmd shell dumpsys power | grep -m1 'mWakefulness=' | tr -d ' \r')"

app_apk=app/build/outputs/apk/debug/app-debug.apk
test_apk=app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
if [ "$build" = yes ]; then
    if ! GITHUB_SHA=$head_sha ./gradlew --no-daemon --init-script scripts/bench_application_id.gradle \
        assembleDebug assembleDebugAndroidTest > "$out/build.log" 2>&1
    then
        note "A54_ACCEPTANCE_BUILD_FAILED see $out/build.log"
        tail -n 60 "$out/build.log"
        exit 1
    fi
fi

# A wrong package here would install over, and later uninstall, the personal app.
for pair in "$app_apk $package" "$test_apk $package.test"; do
    set -- $pair
    found=$("$aapt2" dump packagename "$1" | tr -d '\r') || found=unreadable
    if [ "$found" != "$2" ]; then
        note "A54_ACCEPTANCE_WRONG_PACKAGE $1 is $found, expected $2"
        exit 1
    fi
    note "apk_sha256=$(sha256sum "$1" | cut -d' ' -f1) $1"
done

has_fixture=$(python3 - "$app_apk" <<'PY'
import sys, zipfile
with zipfile.ZipFile(sys.argv[1]) as apk:
    libraries = [n for n in apk.namelist() if n.endswith("/liboffline_yt_core.so")]
    if not libraries:
        print("none")
    else:
        found = {b"oyp-fixture-dubbed-source" in apk.read(n) for n in libraries}
        print("mixed" if len(found) > 1 else "fixture" if found.pop() else "default")
PY
)
if [ "$has_fixture" != "$flavor" ]; then
    note "A54_ACCEPTANCE_WRONG_CORE the APK holds a $has_fixture core, this run needs $flavor"
    exit 1
fi

failed=0
for name in $classes; do
    class=$ui.$name
    note "--- $class"
    status=0
    # Remove prior reports so a stale XML cannot pass the assertion below.
    rm -rf app/build/outputs/androidTest-results/connected
    python3 scripts/run_instrumentation_class.py --class "$class" > "$out/$name.log" 2>&1 || status=$?
    note "runner_exit=$status instrumentation_log=$out/$name.log"
    set --
    for method in $(required_methods "$name"); do
        set -- "$@" --required-test "$class#$method"
    done
    checked=0
    python3 scripts/assert_android_smoke_execution.py \
        --results-dir app/build/outputs/androidTest-results/connected \
        --required-class "$class" --report-methods --forbid-skips "$@" > "$out/$name.assert.log" 2>&1 || checked=$?
    tee -a "$evidence" < "$out/$name.assert.log"
    note "assert_exit=$checked"
    if [ "$status" -ne 0 ] || [ "$checked" -ne 0 ]; then
        failed=1
    fi
done

if [ "$failed" -ne 0 ]; then
    note "A54_ACCEPTANCE_FAILED core=$flavor evidence=$evidence"
    exit 1
fi
note "A54_ACCEPTANCE_OK core=$flavor evidence=$evidence"
