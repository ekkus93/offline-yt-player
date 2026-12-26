#!/bin/sh
# Execute mandatory behavioral tests in separate fresh instrumentation invocations:
# one fresh install and `am instrument` process per entry via
# scripts/run_instrumentation_class.py (which mirrors connectedDebugAndroidTest
# without Gradle's per-invocation startup). The APKs are built once up front.
# The Compose ACTION_SEND/settings tests have also intermittently hit
# SnapshotStateObserver cross-thread state in the bulk suite; isolate their
# ActivityScenario lifecycle and require executable-method evidence.
# Each fresh XML report must prove a non-skipped test from that exact class.
#
# Arguments are passed on to run_instrumentation_class.py, which refuses a physical device
# without --allow-uninstall-on-physical-device.
set -eu

mkdir -p app/build/reports/androidSmokeLogs
if ! ./gradlew --no-daemon assembleDebug assembleDebugAndroidTest \
    > app/build/reports/androidSmokeLogs/required-build.log 2>&1
then
    echo "ANDROID_SMOKE_BUILD_FAILED"
    tail -n 80 app/build/reports/androidSmokeLogs/required-build.log || true
    exit 1
fi

for required_class in \
    com.ekkus.offlineytplayer.coregateway.GeneratedUniffiCoreGatewaySmokeTest \
    com.ekkus.offlineytplayer.coregateway.GeneratedUniffiSourceGatewaySmokeTest#packagedYouTubeResolverInitializesWithoutNetwork \
    com.ekkus.offlineytplayer.ui.AddResolverAvailabilityInstrumentedTest#validYouTubeUrlCanShowUnavailableResolverError \
    com.ekkus.offlineytplayer.ui.AddResolverAvailabilityInstrumentedTest#userUrlParametersAreCanonicalizedBeforeAnalysis \
    com.ekkus.offlineytplayer.Rmd1504ShareE2EInstrumentedTest \
    com.ekkus.offlineytplayer.Rmd1802SettingsObserverInstrumentedTest \
    com.ekkus.offlineytplayer.downloads.DownloadConnectivityObserverInstrumentedTest \
    com.ekkus.offlineytplayer.downloads.Rmd1506ConnectivityE2EInstrumentedTest#activeTransferPausesForConnectivityAndWifiOnlyResumesOnlyOnUnmeteredNetwork \
    com.ekkus.offlineytplayer.downloads.Rmd1506ConnectivityE2EInstrumentedTest#secondScheduleIntentDispatchesWorkWithAlreadyRegisteredConnectivityObserver \
    com.ekkus.offlineytplayer.downloads.Rmd1506ConnectivityE2EInstrumentedTest#secondScheduleDuringActiveTransferDispatchesAfterFirstWorkerWithoutNewNetworkCallback \
    com.ekkus.offlineytplayer.downloads.Rmd1507NotificationControlInstrumentedTest \
    com.ekkus.offlineytplayer.ui.MainActivityStartupOrderingInstrumentedTest \
    com.ekkus.offlineytplayer.ui.Rmd1802DownloadsControlThreadingInstrumentedTest#throwingLibraryDetailsGatewayShowsUnavailableWithoutCrashingComposition \
    com.ekkus.offlineytplayer.ui.Rmd1802DownloadsControlThreadingInstrumentedTest#visibleDownloadsPauseInvokesControlOffMainAndReportsDurableUpdate \
    com.ekkus.offlineytplayer.ui.StorageSettingsRecoveryInstrumentedTest#initialScanFailureCanRetryWithoutLeavingSettings \
    com.ekkus.offlineytplayer.ui.StorageSettingsRecoveryInstrumentedTest#cleanupRefreshFailureInvalidatesStaleSummaryAndCanRetry \
    com.ekkus.offlineytplayer.ui.DuplicateProviderOptionsInstrumentedTest#duplicateAudioAndSubtitleLabelsEnqueueSelectedOriginalIds \
    com.ekkus.offlineytplayer.ui.DuplicateProviderOptionsInstrumentedTest#duplicateQualityLabelsEnqueueTheSelectedOriginalChoiceId \
    com.ekkus.offlineytplayer.ui.DownloadSetupSingleFlightInstrumentedTest#enqueueCannotBeSubmittedTwiceWhileFirstRequestIsPending \
    com.ekkus.offlineytplayer.ui.DownloadSchedulerStartupInstrumentedTest#aTapDuringStartupWaitsAndSchedulesOnceTheSchedulerArrives \
    com.ekkus.offlineytplayer.ui.DownloadSchedulerStartupInstrumentedTest#startupFinishingWithoutASchedulerReportsItUnavailable \
    com.ekkus.offlineytplayer.ui.DownloadSchedulerStartupInstrumentedTest#aTapDuringStartupSurvivesLeavingAndReturningToAdd \
    com.ekkus.offlineytplayer.ui.ShareRequestNavigationInstrumentedTest#aNewShareFromAnotherTabOpensAFreshAddScreenForThatLink \
    com.ekkus.offlineytplayer.ui.ShareRequestNavigationInstrumentedTest#aRecreatedScreenDoesNotReplayTheLastShare \
    com.ekkus.offlineytplayer.ui.PlayerFullscreenInstrumentedTest \
    com.ekkus.offlineytplayer.ui.PlayerSurfaceAndSystemBarsInstrumentedTest \
    com.ekkus.offlineytplayer.coregateway.DirectLinkSourceGatewayInstrumentedTest
do
    class_ref=${required_class%%#*}
    class_name=${class_ref##*.}
    case "$required_class" in
        *"#"*) explicit_method=${required_class#*#}; report_tag="${class_name}-${explicit_method}" ;;
        *) explicit_method=""; report_tag="$class_name" ;;
    esac
    report_dir="app/build/reports/androidSmokeLogs/required-${report_tag}-results"
    log="app/build/reports/androidSmokeLogs/required-${report_tag}.log"

    mkdir -p "$(dirname "$log")"
    install_attempt=0
    while :; do
        # Remove prior reports before executing so a cached/stale XML cannot pass the gate.
        rm -rf app/build/outputs/androidTest-results/connected
        if python3 scripts/run_instrumentation_class.py --class "$required_class" "$@" > "$log" 2>&1
        then
            break
        fi
        # Opt-in for local devices only (CI leaves it at 0): Samsung's install
        # verification can make the install fail ("Failed to install APK") although
        # no test ran. Retry only that case, never a test failure.
        if [ "$install_attempt" -lt "${ANDROID_SMOKE_INSTALL_RETRIES:-0}" ] \
            && grep -q "Failed to install APK" "$log" \
            && [ -z "$(find app/build/outputs/androidTest-results/connected -name '*.xml' 2>/dev/null)" ]
        then
            install_attempt=$((install_attempt + 1))
            echo "ANDROID_SMOKE_INSTALL_RETRY $required_class attempt=$install_attempt"
            mv "$log" "$log.install-failure-$install_attempt"
            sleep 5
            continue
        fi
        cat "$log"
        python3 scripts/summarize_android_test_failures.py || true
        exit 1
    done

    rm -rf "$report_dir"
    mkdir -p "$report_dir"
    cp -R app/build/outputs/androidTest-results/connected/. "$report_dir"/
    case "$required_class" in
        com.ekkus.offlineytplayer.Rmd1504ShareE2EInstrumentedTest)
            required_method="actionSendFlowsThroughAnalyzeSetupRealSchedulerWorkerLibraryAndBackStack" ;;
        com.ekkus.offlineytplayer.Rmd1802SettingsObserverInstrumentedTest)
            required_method="backgroundStoreUpdatePublishesAppearanceToComposeOnMainThread" ;;
        com.ekkus.offlineytplayer.ui.StorageSettingsRecoveryInstrumentedTest)
            required_method="initialScanFailureCanRetryWithoutLeavingSettings" ;;
        *) required_method="" ;;
    esac
    if [ -n "$explicit_method" ]; then required_method=$explicit_method; fi
    if [ "$class_ref" = "com.ekkus.offlineytplayer.ui.MainActivityStartupOrderingInstrumentedTest" ]; then
        python3 scripts/assert_android_smoke_execution.py \
            --results-dir "$report_dir" --required-class "$class_ref" \
            --required-test "$class_ref#reconcileRunsBeforeEveryLibraryAndDownloadsRead" \
            --required-test "$class_ref#failedReconcileResultYieldsNoLibraryOrDownloadsReads" \
            --required-test "$class_ref#throwingReconcileYieldsNoLibraryOrDownloadsReads"
    elif [ -n "$required_method" ]; then
        python3 scripts/assert_android_smoke_execution.py \
            --results-dir "$report_dir" --required-class "$class_ref" \
            --required-test "$class_ref#$required_method"
    else
        python3 scripts/assert_android_smoke_execution.py \
            --results-dir "$report_dir" --required-class "$class_ref"
    fi
done
