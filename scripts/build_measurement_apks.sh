#!/bin/sh
# Build the pair of APKs scripts/measure_first_frame.py needs from one checkout.
#
#   sh scripts/build_measurement_apks.sh <checkout> <output-dir>
#
# Writes release.apk (not debuggable) and seed-debug.apk, both com.ekkus.offlineytplayer.bench and
# signed with the same key. The project has no release signing config, so the release APK is
# signed here with a local debug keystore (OYP_BENCH_KEYSTORE, default ~/.android/debug.keystore,
# password "android"). It is not a distributable build. The Android Rust libraries must already be
# under <checkout>/target/<abi>/debug with default features: the app's Gradle build packages the
# debug-profile libraries in release builds too.
set -eu

if [ "$#" -ne 2 ]; then
    echo "usage: $0 <checkout> <output-dir>" >&2
    exit 2
fi
scripts_dir=$(cd "$(dirname "$0")" && pwd)
checkout=$(cd "$1" && pwd)
mkdir -p "$2"
out=$(cd "$2" && pwd)
keystore=${OYP_BENCH_KEYSTORE:-$HOME/.android/debug.keystore}
# The newest installed build-tools.
apksigner=${APKSIGNER:-$(ls -d "${ANDROID_HOME:-$HOME/Android/Sdk}"/build-tools/*/apksigner 2>/dev/null | sort -V | tail -n 1)}

if [ ! -f "$keystore" ]; then
    echo "No keystore at $keystore." >&2
    exit 2
fi
# apksigner runs `java`. Fail before the long build if there is none.
if [ -n "${JAVA_HOME:-}" ]; then
    PATH=$JAVA_HOME/bin:$PATH
fi
if ! command -v java >/dev/null 2>&1; then
    echo "apksigner needs java; set JAVA_HOME to a JDK 17." >&2
    exit 2
fi
cd "$checkout"
sha=$(git rev-parse HEAD)
GITHUB_SHA=$sha ./gradlew --no-daemon --init-script "$scripts_dir/bench_application_id.gradle" \
    assembleDebug assembleRelease > "$out/build.log" 2>&1 || { tail -n 60 "$out/build.log"; exit 1; }
for pair in "release/app-release-unsigned.apk release.apk" "debug/app-debug.apk seed-debug.apk"; do
    set -- $pair
    "$apksigner" sign --ks "$keystore" --ks-pass pass:android --key-pass pass:android \
        --out "$out/$2" "app/build/outputs/apk/$1"
done
echo "$sha" > "$out/git-sha"
echo "MEASUREMENT_APKS_OK git=$sha out=$out"
