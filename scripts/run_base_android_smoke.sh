#!/bin/sh
# Execute the base Android smoke classes, one fresh install and instrumentation
# run per class (scripts/run_instrumentation_class.py, which mirrors what
# connectedDebugAndroidTest does per invocation without Gradle's startup cost).
# The APKs are built once up front.
#
# Never pass a comma-delimited class list: the Android Gradle Plugin ran only
# the first class of such a list and still reported success, so every other
# class was silently skipped. Each class must also leave a fresh JUnit XML
# report proving at least one executed, non-skipped test. A class that could
# pass that way without its main test also names the methods that must pass.
#
# AudioSwitchTimingInstrumentedTest is deliberately not in the list: its timing thresholds fail when
# the host is busy, so it is a local and phone measurement
# (tests/test_android_instrumentation_coverage.py records the exclusion).
#
# Every class runs even after a failure so one CI run reports all failing
# classes; the script exits non-zero if any class failed or did not execute.
#
# Arguments are passed on to run_instrumentation_class.py, which refuses a physical device
# without --allow-uninstall-on-physical-device.
set -u

mkdir -p app/build/reports/androidSmokeLogs
if ! ./gradlew --no-daemon assembleDebug assembleDebugAndroidTest \
    > app/build/reports/androidSmokeLogs/base-build.log 2>&1
then
    echo "ANDROID_BASE_SMOKE_BUILD_FAILED"
    tail -n 80 app/build/reports/androidSmokeLogs/base-build.log || true
    exit 1
fi

failed=""
for base_class in \
    com.ekkus.offlineytplayer.AndroidRuntimeSmokeTest \
    com.ekkus.offlineytplayer.coregateway.GeneratedUniffiCoreGatewaySmokeTest \
    com.ekkus.offlineytplayer.NetworkCapabilityInstrumentedTest \
    com.ekkus.offlineytplayer.downloads.DownloadForegroundTimeoutInstrumentedTest \
    com.ekkus.offlineytplayer.downloads.DownloadNotificationPermissionInstrumentedTest \
    com.ekkus.offlineytplayer.downloads.NotificationPermissionStateInstrumentationTest \
    com.ekkus.offlineytplayer.downloads.DownloadConnectivityObserverInstrumentedTest \
    com.ekkus.offlineytplayer.downloads.Rmd1501AndroidRuntimeFixtureInstrumentedTest \
    com.ekkus.offlineytplayer.downloads.Rmd1502SplitAvOfflineInstrumentedTest \
    com.ekkus.offlineytplayer.downloads.Rmd1503SubtitleOfflineInstrumentedTest \
    com.ekkus.offlineytplayer.downloads.Rmd1505StorageFailureInstrumentedTest \
    com.ekkus.offlineytplayer.downloads.Rmd1507NotificationControlInstrumentedTest \
    com.ekkus.offlineytplayer.playback.PlaybackSessionBehaviorInstrumentedTest \
    com.ekkus.offlineytplayer.ui.ProductionComposeBehaviorTest \
    com.ekkus.offlineytplayer.ui.ProductionLibraryDetailsBehaviorTest \
    com.ekkus.offlineytplayer.ui.ProductionDownloadSetupBehaviorTest \
    com.ekkus.offlineytplayer.ui.ProductionRedactionBehaviorTest \
    com.ekkus.offlineytplayer.ui.LifecycleStateRestorationComposeTest \
    com.ekkus.offlineytplayer.ui.MainActivityQueryRecreationInstrumentedTest \
    com.ekkus.offlineytplayer.ui.Rmd1500AppPipelineFixtureTest \
    com.ekkus.offlineytplayer.ui.DiagnosticsPageInstrumentedTest \
    com.ekkus.offlineytplayer.ui.LibraryAudioLanguagesRealLibraryInstrumentedTest \
    com.ekkus.offlineytplayer.ui.LibrarySubtitlesRealLibraryInstrumentedTest \
    com.ekkus.offlineytplayer.ui.SettingsLargeTextReachInstrumentedTest \
    com.ekkus.offlineytplayer.ui.RemovalReviewInstrumentedTest \
    com.ekkus.offlineytplayer.ui.AddDefaultQualityInstrumentedTest \
    com.ekkus.offlineytplayer.ui.LibraryAudioOnlyInstrumentedTest \
    com.ekkus.offlineytplayer.ui.PlayerAudioLanguageInstrumentedTest \
    com.ekkus.offlineytplayer.ui.PlayerPlayPauseDuringLoadingInstrumentedTest \
    com.ekkus.offlineytplayer.ui.DubLengthInstrumentedTest \
    com.ekkus.offlineytplayer.ui.LibraryResumePositionInstrumentedTest \
    com.ekkus.offlineytplayer.ui.LibraryDamagedDatabaseRecoveryInstrumentedTest \
    com.ekkus.offlineytplayer.coregateway.GeneratedUniffiCoreGatewayInstrumentedTest \
    com.ekkus.offlineytplayer.downloads.DownloadConnectivityInstrumentationTest \
    com.ekkus.offlineytplayer.downloads.DownloadForegroundStopRaceInstrumentedTest \
    com.ekkus.offlineytplayer.downloads.DownloadRebootReceiverInstrumentedTest \
    com.ekkus.offlineytplayer.downloads.DownloadSchedulerExtrasInstrumentedTest \
    com.ekkus.offlineytplayer.NetworkCapabilitySmokeTest \
    com.ekkus.offlineytplayer.playback.PlaybackServiceMediaButtonStartInstrumentedTest \
    com.ekkus.offlineytplayer.export.AudioExportInstrumentedTest \
    com.ekkus.offlineytplayer.settings.AppSettingsStoreInstrumentedTest \
    com.ekkus.offlineytplayer.settings.SettingsPagesRuntimeInstrumentedTest \
    com.ekkus.offlineytplayer.ui.AddKeyboardInstrumentedTest \
    com.ekkus.offlineytplayer.ui.AddPasteComposeTest \
    com.ekkus.offlineytplayer.ui.AddThumbnailInstrumentedTest \
    com.ekkus.offlineytplayer.ui.AudioLanguageSummaryRowInstrumentedTest \
    com.ekkus.offlineytplayer.ui.ChooseAgainScreenInstrumentedTest \
    com.ekkus.offlineytplayer.ui.CollectionScreensInstrumentedTest \
    com.ekkus.offlineytplayer.ui.DownloadsBadgeInstrumentedTest \
    com.ekkus.offlineytplayer.ui.DownloadsDetailsMessageInstrumentedTest \
    com.ekkus.offlineytplayer.ui.DownloadsQueuedRowInstrumentedTest \
    com.ekkus.offlineytplayer.ui.DownloadsRemoveInstrumentedTest \
    com.ekkus.offlineytplayer.ui.DownloadsThumbnailInstrumentedTest \
    com.ekkus.offlineytplayer.ui.LibraryDetailsNoticeInstrumentedTest \
    com.ekkus.offlineytplayer.ui.LibraryFeaturedLineInstrumentedTest
do
    class_name=${base_class##*.}
    report_dir="app/build/reports/androidSmokeLogs/base-${class_name}-results"
    log="app/build/reports/androidSmokeLogs/base-${class_name}.log"
    # Split A/V playback must be proven by name: the file identity check alone
    # would satisfy the class gate. Its two coldStart methods skip here by design
    # (android-cold-start.yml runs them), so they are reported but not required.
    case "$base_class" in
        com.ekkus.offlineytplayer.downloads.Rmd1502SplitAvOfflineInstrumentedTest)
            method_args="--report-methods
                --required-test $base_class#scheduledSeparateVideoAndAudioPlayOfflineThroughCanonicalSession
                --required-test $base_class#fileIdentityRejectsDeviceProtectedLookalike" ;;
        *) method_args="" ;;
    esac
    echo "ANDROID_BASE_SMOKE_RUNNING $base_class"

    # Remove prior reports before executing so a cached/stale XML cannot pass the gate.
    rm -rf app/build/outputs/androidTest-results/connected "$report_dir"
    status=0
    python3 scripts/run_instrumentation_class.py --class "$base_class" "$@" > "$log" 2>&1 || status=$?
    # This class turns a device setting on, which outlives the uninstall and would put the
    # on-screen keyboard up in later classes and lanes.
    if [ "$class_name" = AddKeyboardInstrumentedTest ]; then
        "${ADB:-adb}" shell settings delete secure show_ime_with_hard_keyboard > /dev/null 2>&1 \
            || echo "ANDROID_BASE_SMOKE_SETTING_NOT_RESTORED show_ime_with_hard_keyboard"
    fi
    if [ "$status" -ne 0 ]
    then
        echo "ANDROID_BASE_SMOKE_FAILED $base_class"
        tail -n 80 "$log" || true
        python3 scripts/summarize_android_test_failures.py || true
        if [ -n "$method_args" ] && [ -d app/build/outputs/androidTest-results/connected ]; then
            # shellcheck disable=SC2086
            python3 scripts/assert_android_smoke_execution.py \
                --results-dir app/build/outputs/androidTest-results/connected \
                --required-class "$base_class" $method_args || true
        fi
        failed="$failed $class_name"
        continue
    fi

    mkdir -p "$report_dir"
    cp -R app/build/outputs/androidTest-results/connected/. "$report_dir"/
    # shellcheck disable=SC2086
    if ! python3 scripts/assert_android_smoke_execution.py \
        --results-dir "$report_dir" --required-class "$base_class" $method_args
    then
        echo "ANDROID_BASE_SMOKE_NOT_EXECUTED $base_class"
        failed="$failed $class_name"
    fi
done

if [ -n "$failed" ]; then
    echo "ANDROID_BASE_SMOKE_FAILURES$failed"
    exit 1
fi
echo "ANDROID_BASE_SMOKE_OK"
