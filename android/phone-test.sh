#!/bin/bash
# Runs on CI with an emulator attached. $PWD is the repository root.
mkdir -p screens
adb install -r Tankbook-test.apk || exit 1
adb logcat -c
adb shell am start -W -n com.tankbook.car/.MainActivity
sleep 20
adb exec-out screencap -p > screens/overview.png
read -r W H < <(adb shell wm size | grep -oE '[0-9]+x[0-9]+' | tail -1 | tr x ' ')
adb shell input tap $((W * 70 / 100)) $((H * 91 / 100))
sleep 5
adb exec-out screencap -p > screens/trips.png
# The page's words, to prove the shrunken release build still talks to the Android side.
for i in 1 2 3; do adb shell uiautomator dump /sdcard/w.xml >/dev/null 2>&1; adb pull /sdcard/w.xml screens/trips.xml >/dev/null 2>&1; grep -q 'Find adapter' screens/trips.xml && break; sleep 4; done
echo "PAGE: $(grep -oE '(text|content-desc)="[^"]+"' screens/trips.xml | cut -d'"' -f2 | head -40 | tr '\n' '|')"
grep -q 'Find adapter' screens/trips.xml || { echo 'The adapter card is missing'; exit 1; }
adb logcat -d > screens/release-log.txt
grep -A30 'FATAL EXCEPTION' screens/release-log.txt && exit 1
adb shell pidof com.tankbook.car || exit 1
adb uninstall com.tankbook.car
(cd android && ./gradlew --no-daemon connectedDebugAndroidTest); R=$?
adb logcat -d > screens/test-log.txt
exit $R
