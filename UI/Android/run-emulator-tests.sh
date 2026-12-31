#!/bin/bash
#
# Runs the app's tests in src/androidTest on a running emulator:
#
#   UI/Android/run-emulator-tests.sh [<directory for what failed tests leave>]
#
# Needs the APKs of "./gradlew assembleDebug assembleDebugAndroidTest". Installs them, and runs each test by itself,
# starting from an app without data, so that a test that ends the app doesn't take the others with it. This erases the
# app's data, so it only runs on an emulator. ANDROID_SERIAL names the emulator if there are more devices.
#
# A test also fails when a process of the engine crashed in it, even if the app went on.
#
# The last one runs with the app moved to a memory card that Android uses as internal storage, which the emulator makes of
# a part of its own storage.
#
# A failed test leaves a directory (Build/android-test-failures/<test> by default) with the test's output, logcat, the
# engine's log (cache/ladybird.log), the tombstones of crashes and, unless the app itself ended, a screenshot.

set -u

SCRIPT_DIR=$(cd "$(dirname "$0")" && pwd)
FAILURES=${1:-$SCRIPT_DIR/../../Build/android-test-failures}
APKS="$SCRIPT_DIR/build/outputs/apk"
APP=org.unllock.ladybird.debug
RUNNER=$APP.test/androidx.test.runner.AndroidJUnitRunner
RESTART_TEST=org.serenityos.ladybird.RestartTest
# Starts nearly every process of the engine.
ADOPTED_TEST=org.serenityos.ladybird.IsolationTest#isolatesWhatReadsPages
TEST_TIMEOUT=240
ADB=$(command -v adb || echo "${ANDROID_HOME:-$HOME/Android/Sdk}/platform-tools/adb")

# Android 11 has the older of these properties.
if ! "$ADB" shell 'getprop ro.boot.qemu; getprop ro.kernel.qemu' | tr -d '\r' | grep -qx 1; then
    echo "There's no emulator, or the device is a phone, whose data this would erase." >&2
    exit 1
fi

"$ADB" install -r -t "$APKS/debug/Ladybird-debug.apk" > /dev/null || exit 1
"$ADB" install -r -t "$APKS/androidTest/debug/Ladybird-debug-androidTest.apk" > /dev/null || exit 1

# Tells the tests by name, without running them.
TESTS=$("$ADB" shell am instrument -w -r -e log true "$RUNNER" | tr -d '\r' | awk '
    /^INSTRUMENTATION_STATUS: class=/ { class = substr($0, 31) }
    /^INSTRUMENTATION_STATUS: test=/ { test = substr($0, 30) }
    /^INSTRUMENTATION_STATUS_CODE: 1$/ { print class "#" test }' | sort)
if [ -z "$TESTS" ]; then
    echo "The test APK told of no tests." >&2
    exit 1
fi

mkdir -p "$FAILURES"
SUMMARY=${GITHUB_STEP_SUMMARY:-/dev/null}
printf '### Android %s\n\n| Test | Result | Time | Crashes |\n|-|-|-|-|\n' "$("$ADB" shell getprop ro.build.version.release | tr -d '\r')" >> "$SUMMARY"
FAILED=0

run_test() {
    local test=$1 name=${2:-${1##*.}} start=$SECONDS output result=passed crashes
    "$ADB" logcat -c
    "$ADB" shell 'rm -f /data/tombstones/* 2>/dev/null'
    output=$(timeout "$TEST_TIMEOUT" "$ADB" shell am instrument -w -e class "$test" "$RUNNER" 2>&1 | tr -d '\r')
    # The exit code is 0 whatever happened, also when the app crashed.
    grep -q '^OK (1 test)$' <<< "$output" || result=FAILED
    crashes=$("$ADB" logcat -d -s Serenity | tr -d '\r' | awk '
        / Process: / { process = $NF }
        / Termination signal: / { print process, $NF }' | sort | uniq -c | sed 's/^ *//; s/ / x /')
    if [ -n "$crashes" ]; then
        result=FAILED
        output+=$'\n'"Processes crashed: $crashes"
    fi
    if [ "$result" = FAILED ]; then
        FAILED=$((FAILED + 1))
        collect "$FAILURES/${name/\#/.}" "$output"
        echo "$output"
    fi
    crashes=${crashes//$'\n'/, }
    echo "$result: $name ($((SECONDS - start)) s)${crashes:+, crashes: $crashes}"
    echo "| $name | $result | $((SECONDS - start)) s | $crashes |" >> "$SUMMARY"
}

collect() {
    local directory=$1
    mkdir -p "$directory"
    echo "$2" > "$directory/output.txt"
    "$ADB" logcat -d > "$directory/logcat.txt"
    "$ADB" logcat -d -b crash > "$directory/crashes.txt"
    "$ADB" exec-out "run-as $APP cat cache/ladybird.log 2> /dev/null" > "$directory/ladybird.log"
    "$ADB" exec-out "run-as $APP cat cache/failed-test.png 2> /dev/null" > "$directory/screenshot.png"
    # Only root can read the tombstones, which the emulator images without Google Play allow.
    if "$ADB" root > /dev/null 2>&1; then
        "$ADB" wait-for-device
        "$ADB" pull /data/tombstones "$directory/tombstones" > /dev/null 2>&1
    fi
    # An empty engine's log stays, to show that the engine wrote nothing there.
    find "$directory" -type f -empty ! -name ladybird.log -delete
}

# What the given command of the emulator prints, once it prints something.
wait_for() {
    local output
    for _ in $(seq 30); do
        output=$("$ADB" shell "$1" | tr -d '\r')
        if [ -n "$output" ]; then
            echo "$output"
            return
        fi
        sleep 1
    done
    echo "Nothing came of: $1" >&2
    return 1
}

# The system's linker has other settings for the programs of an app on such a card, under /mnt/expand, so the engine's
# processes can fail to start there.
run_on_adopted_storage() {
    local disk uuid
    "$ADB" shell sm set-virtual-disk true
    disk=$(wait_for 'sm list-disks adoptable') || return 1
    "$ADB" shell sm partition "$disk" private || return 1
    # The internal storage is "private", and the card "private:<device>".
    uuid=$(wait_for "sm list-volumes private | awk '/^private:.* mounted / { print \$3 }'") || return 1
    "$ADB" shell pm clear "$APP" > /dev/null
    "$ADB" shell pm move-package "$APP" "$uuid"
    if "$ADB" shell pm path "$APP" | grep -q '^package:/mnt/expand/'; then
        run_test "$ADOPTED_TEST" "${ADOPTED_TEST##*.} on adopted storage"
    else
        echo "The app didn't move to the card." >&2
        return 1
    fi
}

for test in $TESTS; do
    [ "${test%%#*}" = "$RESTART_TEST" ] && continue
    "$ADB" shell pm clear "$APP" > /dev/null
    run_test "$test"
done

# These keep the app's data from one to the next, and the app stops in between, as when Android needs its memory.
"$ADB" shell pm clear "$APP" > /dev/null
for test in $(grep "^$RESTART_TEST#" <<< "$TESTS"); do
    run_test "$test"
    "$ADB" shell am force-stop "$APP"
done

if ! run_on_adopted_storage; then
    FAILED=$((FAILED + 1))
    echo "FAILED: the tests on adopted storage couldn't run."
    echo "| adopted storage | FAILED | | |" >> "$SUMMARY"
fi
# Leaves the emulator as it was. Forgetting the card would take the app with it, so the app moves back first.
"$ADB" shell pm move-package "$APP" internal > /dev/null 2>&1
"$ADB" shell sm set-virtual-disk false

echo "$(($(wc -w <<< "$TESTS") + 1)) tests ran, $FAILED failed."
[ "$FAILED" -eq 0 ]
