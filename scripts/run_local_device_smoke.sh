#!/bin/sh
# Run the required Android smoke suite on a local emulator. Never on a phone
# that has the real app: each class run uninstalls it and deletes its Library
# (the run refuses unless --allow-uninstall-on-physical-device is passed).
#
#   ANDROID_SERIAL=<serial> sh scripts/run_local_device_smoke.sh [--landscape]
#       [--allow-uninstall-on-physical-device]
#
# Differences from CI (which calls run_required_android_smoke.sh directly):
# - The device's rotation settings are pinned for the run and restored afterwards.
#   Default: portrait. --landscape forces the device sideways as a stress pass;
#   the screen-test hosts are portrait-locked, so the suite must still pass.
# - The Home key is pressed first so a landscape app in the foreground cannot
#   rotate the display while the tests run.
# - "Failed to install APK" with no test results is retried (default 2 times,
#   override with ANDROID_SMOKE_INSTALL_RETRIES), for Samsung's slow install
#   verification. Test failures are never retried.
#
# Every class uninstalls the app, which deletes its data. A physical device is therefore refused
# unless --allow-uninstall-on-physical-device is given (scripts/physical_device_guard.py).
# To test on a phone and keep its Library, use scripts/run_a54_acceptance.sh.
set -eu

if [ -z "${ANDROID_SERIAL:-}" ]; then
    echo "Set ANDROID_SERIAL to the device to test (see 'adb devices')." >&2
    exit 2
fi
export ANDROID_SERIAL

orientation=portrait
allow=
for arg in "$@"; do
    case "$arg" in
        --landscape) orientation=landscape ;;
        --allow-uninstall-on-physical-device) allow=$arg ;;
        *) echo "usage: ANDROID_SERIAL=<serial> $0 [--landscape] [--allow-uninstall-on-physical-device]" >&2; exit 2 ;;
    esac
done

adb_bin=${ADB:-adb}
if ! command -v "$adb_bin" >/dev/null 2>&1; then
    adb_bin="${ANDROID_HOME:-$HOME/Android/Sdk}/platform-tools/adb"
fi
adb_cmd() { "$adb_bin" -s "$ANDROID_SERIAL" "$@"; }

if [ "$(adb_cmd get-state 2>/dev/null)" != "device" ]; then
    echo "Device $ANDROID_SERIAL is not connected and ready." >&2
    exit 2
fi

# Before any setting is touched. $allow is empty unless the flag was given.
ADB="$adb_bin" python3 scripts/physical_device_guard.py \
    --package "com.ekkus.offlineytplayer${OYP_APPLICATION_ID_SUFFIX:-}" $allow > /dev/null

read_setting() { adb_cmd shell settings get system "$1" | tr -d '\r'; }
saved_accelerometer=$(read_setting accelerometer_rotation)
saved_user_rotation=$(read_setting user_rotation)

restore_rotation() {
    for pair in "accelerometer_rotation $saved_accelerometer" "user_rotation $saved_user_rotation"; do
        set -- $pair
        if [ "$2" = "null" ]; then
            adb_cmd shell settings delete system "$1" >/dev/null 2>&1 || true
        else
            adb_cmd shell settings put system "$1" "$2" >/dev/null 2>&1 || true
        fi
    done
    echo "LOCAL_SMOKE_ROTATION_RESTORED accelerometer_rotation=$saved_accelerometer user_rotation=$saved_user_rotation"
}
trap restore_rotation EXIT
trap 'exit 130' INT TERM

adb_cmd shell settings put system accelerometer_rotation 0
if [ "$orientation" = landscape ]; then
    adb_cmd shell settings put system user_rotation 1
else
    adb_cmd shell settings put system user_rotation 0
fi
adb_cmd shell input keyevent KEYCODE_WAKEUP
adb_cmd shell input keyevent KEYCODE_HOME

echo "LOCAL_SMOKE_DEVICE serial=$ANDROID_SERIAL model=$(adb_cmd shell getprop ro.product.model | tr -d '\r') sdk=$(adb_cmd shell getprop ro.build.version.sdk | tr -d '\r') orientation=$orientation"

export ANDROID_SMOKE_INSTALL_RETRIES="${ANDROID_SMOKE_INSTALL_RETRIES:-2}"
sh scripts/run_required_android_smoke.sh $allow
echo "LOCAL_SMOKE_OK serial=$ANDROID_SERIAL orientation=$orientation"
