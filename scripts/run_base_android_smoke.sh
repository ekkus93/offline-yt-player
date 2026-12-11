#!/bin/sh
# Execute the base Android smoke classes, one fresh connectedDebugAndroidTest
# invocation per class.
#
# Do not pass these as one comma-delimited
# -Pandroid.testInstrumentationRunnerArguments.class list: the Android Gradle
# Plugin runs only the first class of such a list and still reports success,
# so every other class was silently skipped. Each class must also leave a
# fresh JUnit XML report proving at least one executed, non-skipped test.
#
# Every class runs even after a failure so one CI run reports all failing
# classes; the script exits non-zero if any class failed or did not execute.
set -u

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
    com.ekkus.offlineytplayer.ui.Rmd1500AppPipelineFixtureTest
do
    class_name=${base_class##*.}
    report_dir="app/build/reports/androidSmokeLogs/base-${class_name}-results"
    log="app/build/reports/androidSmokeLogs/base-${class_name}.log"
    echo "ANDROID_BASE_SMOKE_RUNNING $base_class"

    # Remove prior reports before executing so a cached/stale XML cannot pass the gate.
    rm -rf app/build/outputs/androidTest-results/connected
    if ! ./gradlew --no-daemon connectedDebugAndroidTest \
        "-Pandroid.testInstrumentationRunnerArguments.class=$base_class" > "$log" 2>&1
    then
        echo "ANDROID_BASE_SMOKE_FAILED $base_class"
        tail -n 80 "$log" || true
        python3 scripts/summarize_android_test_failures.py || true
        failed="$failed $class_name"
        continue
    fi

    mkdir -p "$report_dir"
    cp -R app/build/outputs/androidTest-results/connected/. "$report_dir"/
    if ! python3 scripts/assert_android_smoke_execution.py \
        --results-dir "$report_dir" --required-class "$base_class"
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
