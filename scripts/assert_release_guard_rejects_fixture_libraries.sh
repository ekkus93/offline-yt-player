#!/bin/sh
# Prove the release packaging guard still works: with Android libraries built
# with `--features fixture-sources` under target/<abi>/debug, the Gradle task
# that release builds depend on must fail, and for that reason.
set -eu

log=app/build/reports/androidFixtureSource/release-guard.log
mkdir -p "$(dirname "$log")"

if ./gradlew --no-daemon :app:verifyReleaseRustLibrariesHaveNoFixtureSources > "$log" 2>&1
then
    echo "RELEASE_FIXTURE_GUARD_ACCEPTED_A_FIXTURE_LIBRARY"
    exit 1
fi
if ! grep -F "was built with the fixture-sources feature" "$log"
then
    echo "RELEASE_FIXTURE_GUARD_FAILED_FOR_ANOTHER_REASON"
    tail -n 80 "$log"
    exit 1
fi
echo "RELEASE_FIXTURE_GUARD_OK"
