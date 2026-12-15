"""Exercise the required Android smoke driver without an emulator or Gradle download."""

import os
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path


REPO = Path(__file__).resolve().parents[1]
DRIVER = REPO / "scripts/run_required_android_smoke.sh"
CHECKER = REPO / "scripts/assert_android_smoke_execution.py"


class RequiredSmokeDriverTests(unittest.TestCase):
    def run_driver(
        self,
        omit_class: str | None = None,
        omit_method: str | None = None,
        install_failures: int = 0,
        test_failure_with_install_text: bool = False,
        install_retries: str | None = None,
    ):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            scripts = root / "scripts"
            scripts.mkdir()
            shutil.copy2(DRIVER, scripts / DRIVER.name)
            shutil.copy2(CHECKER, scripts / CHECKER.name)
            (root / "gradlew").write_text(
                """#!/usr/bin/env python3
import pathlib
import sys
assert sys.argv[1:] == ['--no-daemon', 'assembleDebug', 'assembleDebugAndroidTest'], sys.argv
with pathlib.Path('build-calls.log').open('a') as out:
    out.write('build\\n')
""",
                encoding="utf-8",
            )
            (root / "gradlew").chmod(0o755)
            (scripts / "run_instrumentation_class.py").write_text(
                """#!/usr/bin/env python3
import pathlib
import sys
import xml.etree.ElementTree as ET
assert pathlib.Path('build-calls.log').exists(), 'APKs must be built before any class runs'
assert len(sys.argv) == 3 and sys.argv[1] == '--class', sys.argv
name = sys.argv[2]
classname, _, selected_method = name.partition('#')
with pathlib.Path('gradle-calls.log').open('a') as out:
    out.write(name + '\\n')
root = pathlib.Path('app/build/outputs/androidTest-results/connected')
root.mkdir(parents=True, exist_ok=True)
if name.endswith('Rmd1504ShareE2EInstrumentedTest'):
    counter = pathlib.Path('install-failures-left')
    left = int(counter.read_text()) if counter.exists() else __INSTALL_FAILURES__
    if left > 0:
        counter.write_text(str(left - 1))
        print('Failed to install APK app-debug.apk: Performing Streamed Install')
        sys.exit(1)
    if __TEST_FAILURE__:
        (root / 'debug').mkdir(exist_ok=True)
        (root / 'debug' / 'TEST-failed.xml').write_text('<testsuite/>')
        print('Failed to install APK earlier, then a test failed')
        sys.exit(1)
if name != '__OMITTED__':
    suite = ET.Element('testsuite')
    if name == 'com.ekkus.offlineytplayer.ui.MainActivityStartupOrderingInstrumentedTest':
        for method in (
            'reconcileRunsBeforeEveryLibraryAndDownloadsRead',
            'failedReconcileResultYieldsNoLibraryOrDownloadsReads',
            'throwingReconcileYieldsNoLibraryOrDownloadsReads',
        ):
            ET.SubElement(suite, 'testcase', classname=classname, name=method)
        ET.ElementTree(suite).write(root / 'TEST-mock.xml', encoding='unicode')
        sys.exit(0)
    method = selected_method or {
        'com.ekkus.offlineytplayer.Rmd1504ShareE2EInstrumentedTest':
            'actionSendFlowsThroughAnalyzeSetupRealSchedulerWorkerLibraryAndBackStack',
        'com.ekkus.offlineytplayer.Rmd1802SettingsObserverInstrumentedTest':
            'backgroundStoreUpdatePublishesAppearanceToComposeOnMainThread',
        'com.ekkus.offlineytplayer.ui.StorageSettingsRecoveryInstrumentedTest':
            'initialScanFailureCanRetryWithoutLeavingSettings',
    }.get(name, 'runs')
    if name == '__OMITTED_METHOD__':
        method = 'runs'
    ET.SubElement(suite, 'testcase', classname=classname, name=method)
    ET.ElementTree(suite).write(root / 'TEST-mock.xml', encoding='unicode')
""".replace("__OMITTED__", omit_class or "NO_CLASS_OMITTED").replace(
                "__OMITTED_METHOD__", omit_method or "NO_METHOD_OMITTED"
            ).replace("__INSTALL_FAILURES__", str(install_failures)).replace(
                "__TEST_FAILURE__", str(test_failure_with_install_text)
            ),
                encoding="utf-8",
            )
            env = {k: v for k, v in os.environ.items() if k != "ANDROID_SMOKE_INSTALL_RETRIES"}
            if install_retries is not None:
                env["ANDROID_SMOKE_INSTALL_RETRIES"] = install_retries
            result = subprocess.run(
                ["sh", "scripts/run_required_android_smoke.sh"],
                cwd=root,
                env=env,
                capture_output=True,
                text=True,
                check=False,
            )
            calls = (root / "gradle-calls.log").read_text().splitlines()
            self.assertEqual(["build"], (root / "build-calls.log").read_text().splitlines())
            kept = list((root / "app/build/reports/androidSmokeLogs").rglob("TEST-mock.xml"))
            return result, calls, kept

    def test_all_required_classes_run_individually_and_keep_evidence(self):
        result, calls, reports = self.run_driver()
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertEqual(27, len(calls))
        self.assertEqual(27, len(set(calls)))
        self.assertTrue(any("GeneratedUniffiCoreGatewaySmokeTest" in c for c in calls))
        self.assertTrue(any("GeneratedUniffiSourceGatewaySmokeTest#packagedYouTubeResolverInitializesWithoutNetwork" in c for c in calls))
        self.assertTrue(any("AddResolverAvailabilityInstrumentedTest#validYouTubeUrlCanShowUnavailableResolverError" in c for c in calls))
        self.assertTrue(any("AddResolverAvailabilityInstrumentedTest#userUrlParametersAreCanonicalizedBeforeAnalysis" in c for c in calls))
        self.assertTrue(any("Rmd1504ShareE2EInstrumentedTest" in c for c in calls))
        self.assertTrue(any("Rmd1506ConnectivityE2EInstrumentedTest" in c for c in calls))
        self.assertTrue(any("MainActivityStartupOrderingInstrumentedTest" in c for c in calls))
        self.assertTrue(any("StorageSettingsRecoveryInstrumentedTest" in c for c in calls))
        self.assertTrue(any("StorageSettingsRecoveryInstrumentedTest#initialScanFailureCanRetryWithoutLeavingSettings" in c for c in calls))
        self.assertTrue(any("StorageSettingsRecoveryInstrumentedTest#cleanupRefreshFailureInvalidatesStaleSummaryAndCanRetry" in c for c in calls))
        self.assertTrue(any("DuplicateProviderOptionsInstrumentedTest#duplicateAudioAndSubtitleLabelsEnqueueSelectedOriginalIds" in c for c in calls))
        self.assertTrue(any("DuplicateProviderOptionsInstrumentedTest#duplicateQualityLabelsEnqueueTheSelectedOriginalChoiceId" in c for c in calls))
        self.assertTrue(any("DownloadSetupSingleFlightInstrumentedTest#enqueueCannotBeSubmittedTwiceWhileFirstRequestIsPending" in c for c in calls))
        self.assertTrue(any("DownloadSchedulerStartupInstrumentedTest#aTapDuringStartupWaitsAndSchedulesOnceTheSchedulerArrives" in c for c in calls))
        self.assertTrue(any("DownloadSchedulerStartupInstrumentedTest#startupFinishingWithoutASchedulerReportsItUnavailable" in c for c in calls))
        self.assertTrue(any("DownloadSchedulerStartupInstrumentedTest#aTapDuringStartupSurvivesLeavingAndReturningToAdd" in c for c in calls))
        self.assertTrue(any("ShareRequestNavigationInstrumentedTest#aNewShareFromAnotherTabOpensAFreshAddScreenForThatLink" in c for c in calls))
        self.assertTrue(any("ShareRequestNavigationInstrumentedTest#aRecreatedScreenDoesNotReplayTheLastShare" in c for c in calls))
        self.assertTrue(any(c.endswith("PlayerFullscreenInstrumentedTest") for c in calls))
        self.assertTrue(any(c.endswith("PlayerSurfaceAndSystemBarsInstrumentedTest") for c in calls))
        self.assertTrue(any(c.endswith("DirectLinkSourceGatewayInstrumentedTest") for c in calls))
        self.assertEqual(27, len(reports))

    def test_missing_packaged_resolver_preflight_fails_closed(self):
        selector = (
            "com.ekkus.offlineytplayer.coregateway.GeneratedUniffiSourceGatewaySmokeTest"
            "#packagedYouTubeResolverInitializesWithoutNetwork"
        )
        result, calls, _ = self.run_driver(omit_method=selector)
        self.assertNotEqual(0, result.returncode)
        self.assertIn("ANDROID_SMOKE_MISSING_REQUIRED_TEST " + selector, result.stdout)
        self.assertEqual(2, len(calls))

    def test_missing_real_user_url_emulator_case_fails_closed(self):
        selector = (
            "com.ekkus.offlineytplayer.ui.AddResolverAvailabilityInstrumentedTest"
            "#userUrlParametersAreCanonicalizedBeforeAnalysis"
        )
        result, calls, _ = self.run_driver(omit_method=selector)
        self.assertNotEqual(0, result.returncode)
        self.assertIn("ANDROID_SMOKE_MISSING_REQUIRED_TEST " + selector, result.stdout)
        self.assertEqual(4, len(calls))

    def test_missing_executed_class_fails_instead_of_false_green(self):
        omitted = "com.ekkus.offlineytplayer.Rmd1504ShareE2EInstrumentedTest"
        result, calls, _ = self.run_driver(omit_class=omitted)
        self.assertNotEqual(0, result.returncode)
        self.assertIn("ANDROID_SMOKE_MISSING_REQUIRED " + omitted, result.stdout)
        self.assertEqual(5, len(calls))

    def test_missing_isolated_downloads_method_fails_closed(self):
        selector = (
            "com.ekkus.offlineytplayer.ui.Rmd1802DownloadsControlThreadingInstrumentedTest"
            "#visibleDownloadsPauseInvokesControlOffMainAndReportsDurableUpdate"
        )
        result, calls, _ = self.run_driver(omit_method=selector)
        self.assertNotEqual(0, result.returncode)
        self.assertIn("ANDROID_SMOKE_MISSING_REQUIRED_TEST " + selector, result.stdout)
        self.assertEqual(14, len(calls))

    def test_missing_storage_cleanup_recovery_method_fails_closed(self):
        selector = (
            "com.ekkus.offlineytplayer.ui.StorageSettingsRecoveryInstrumentedTest"
            "#cleanupRefreshFailureInvalidatesStaleSummaryAndCanRetry"
        )
        result, calls, _ = self.run_driver(omit_method=selector)
        self.assertNotEqual(0, result.returncode)
        self.assertIn("ANDROID_SMOKE_MISSING_REQUIRED_TEST " + selector, result.stdout)
        self.assertEqual(16, len(calls))

    def test_missing_duplicate_quality_method_fails_closed(self):
        selector = (
            "com.ekkus.offlineytplayer.ui.DuplicateProviderOptionsInstrumentedTest"
            "#duplicateQualityLabelsEnqueueTheSelectedOriginalChoiceId"
        )
        result, calls, _ = self.run_driver(omit_method=selector)
        self.assertNotEqual(0, result.returncode)
        self.assertIn("ANDROID_SMOKE_MISSING_REQUIRED_TEST " + selector, result.stdout)
        self.assertEqual(18, len(calls))

    def test_missing_single_flight_method_fails_closed(self):
        selector = (
            "com.ekkus.offlineytplayer.ui.DownloadSetupSingleFlightInstrumentedTest"
            "#enqueueCannotBeSubmittedTwiceWhileFirstRequestIsPending"
        )
        result, calls, _ = self.run_driver(omit_method=selector)
        self.assertNotEqual(0, result.returncode)
        self.assertIn("ANDROID_SMOKE_MISSING_REQUIRED_TEST " + selector, result.stdout)
        self.assertEqual(19, len(calls))

    def test_missing_required_method_fails_even_when_class_executed(self):
        isolated = "com.ekkus.offlineytplayer.Rmd1504ShareE2EInstrumentedTest"
        result, calls, _ = self.run_driver(omit_method=isolated)
        self.assertNotEqual(0, result.returncode)
        self.assertIn(
            "ANDROID_SMOKE_MISSING_REQUIRED_TEST " + isolated
            + "#actionSendFlowsThroughAnalyzeSetupRealSchedulerWorkerLibraryAndBackStack",
            result.stdout,
        )
        self.assertEqual(5, len(calls))

    def test_install_failure_fails_without_opt_in_retries(self):
        result, calls, _ = self.run_driver(install_failures=1)
        self.assertNotEqual(0, result.returncode)
        self.assertNotIn("ANDROID_SMOKE_INSTALL_RETRY", result.stdout)
        self.assertEqual(5, len(calls))

    def test_opt_in_retry_recovers_from_install_failure_and_keeps_evidence(self):
        result, calls, reports = self.run_driver(install_failures=2, install_retries="2")
        self.assertEqual(0, result.returncode, result.stdout + result.stderr)
        self.assertEqual(
            2, result.stdout.count("ANDROID_SMOKE_INSTALL_RETRY com.ekkus.offlineytplayer.Rmd1504ShareE2EInstrumentedTest")
        )
        self.assertEqual(29, len(calls))
        self.assertEqual(27, len(reports))

    def test_retries_are_bounded(self):
        result, calls, _ = self.run_driver(install_failures=3, install_retries="2")
        self.assertNotEqual(0, result.returncode)
        self.assertEqual(7, len(calls))

    def test_test_failure_is_never_retried_even_with_install_text(self):
        result, calls, _ = self.run_driver(test_failure_with_install_text=True, install_retries="2")
        self.assertNotEqual(0, result.returncode)
        self.assertNotIn("ANDROID_SMOKE_INSTALL_RETRY", result.stdout)
        self.assertEqual(5, len(calls))


if __name__ == "__main__":
    unittest.main()
