#!/bin/bash
adb root; sleep 4; adb wait-for-device
for attempt in $(seq 8); do
a=$(adb shell pidof surfaceflinger system_server); sleep 20; b=$(adb shell pidof surfaceflinger system_server); echo "attempt $attempt: $a / $b"
[ -n "$a" ] && [ "$a" = "$b" ] || continue
adb install -r b.apk > /dev/null 2>&1 || continue
adb shell am force-stop t.b
adb logcat -c; adb shell am start -W -n t.b/.Main | tail -2; start=$(date +%s)
at() { while [ $(( $(date +%s) - start )) -lt $1 ]; do sleep 0.3; done
    echo "=== $2 (${1}s)"
    adb shell 'for p in $(pidof -s t.b; ps -A -o PID,NAME | grep "t.b:" | awk "{print \$1}"); do
        kids=$(for c in $(ps -A -o PID,PPID | awk -v p=$p "\$2==p{print \$1}"); do cat /proc/$c/cpuset; done | tr "\n" " ")
        echo "$(tr "\0" "\n" < /proc/$p/cmdline | head -1 | sed "s/.*Helper//") $(cat /proc/$p/cpuset) child: $kids"; done' | sort; }
at 15 'Boosted'; at 34 'Released'; at 43 'Raised'; at 60 'Raised, later'
adb shell input keyevent HOME; at 72 'App in the background'
adb shell am start -W -n t.b/.Main > /dev/null; at 76 'done'
adb logcat -d -s BT AndroidRuntime | tail -20

[ "$a" = "$(adb shell pidof surfaceflinger system_server)" ] && { echo "=== system stayed up"; break; }
done
