#!/bin/bash
# Prints the scheduling group of each process of the app while tabs open, switch and leave the screen.
app=org.unllock.ladybird
page=https://raw.githack.com/jawsh207/ladybird-android/animation-test/speed.html
sleep 20
adb root; sleep 5; adb wait-for-device
adb install -r apks/Ladybird-debug.apk || exit 1
adb shell pidof surfaceflinger zygote64 system_server; adb logcat -G 16M; adb logcat -c
state() {
    echo; echo "=== $1"
    adb shell 'for p in $(ps -A -o PID,NAME,CMDLINE | grep -i ladybird | grep -v grep | awk "{print \$1}"); do
        echo "$p parent=$(awk "/^PPid/{print \$2}" /proc/$p/status) cpuset=$(cat /proc/$p/cpuset) cpu=$(grep -o "cpu:.*" /proc/$p/cgroup | head -1) nice=$(awk "{print \$19}" /proc/$p/stat) $(tr "\0" " " < /proc/$p/cmdline | cut -c1-90)"; done'
    adb shell dumpsys activity oom | grep -i ladybird
    adb logcat -d -v time | grep -E 'BOOST|LadybirdIsolated' | tail -30
    adb logcat -c
}
open_page() { adb shell am start -W -a android.intent.action.VIEW -d "$1" $app | tail -4; }
adb shell getprop ro.build.version.release
open_page "$page"; sleep 40; state 'First tab'
adb shell uiautomator dump /sdcard/ui.xml > /dev/null; adb shell cat /sdcard/ui.xml | grep -oE '(text|content-desc)="[^"]+"' | head -40
open_page 'https://example.com/'; sleep 20; state 'Second tab, example.com'
sleep 15; state 'The same, later'
adb shell input keyevent BACK; sleep 15; state 'Back'
adb shell uiautomator dump /sdcard/ui.xml > /dev/null; adb shell cat /sdcard/ui.xml | grep -oE '(text|content-desc)="[^"]+"' | head -40
adb shell input keyevent HOME; sleep 15; state 'App in the background'
open_page "$page?2"; sleep 25; state 'Another tab with the page'
adb shell dumpsys activity services $app | grep -E 'ServiceRecord|ConnectionRecord|flags=' | head -40
adb shell pidof surfaceflinger zygote64 system_server; adb logcat -d -b crash | tail -30
