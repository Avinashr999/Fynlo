#!/bin/bash
set -euo pipefail
mkdir -p phone-check
export PATH="$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$ANDROID_HOME/cmdline-tools/latest/bin:$PATH"
image="system-images;android-35;google_apis;x86_64"
if [ -e /dev/kvm ] && [ ! -w /dev/kvm ]; then
    sudo setfacl -m "u:$(id -un):rw" /dev/kvm || sudo chown "$(id -u)" /dev/kvm
fi
sdkmanager "platform-tools" "emulator" "$image" >phone-check/sdk.log
avdmanager create avd --force -n fynlotest -k "$image" -d pixel_6 <<< no
adb start-server
emulator -avd fynlotest -no-window -no-audio -no-boot-anim -no-snapshot -gpu swiftshader_indirect -camera-back none -camera-front none -no-metrics >phone-check/emulator.log 2>&1 &
trap 'adb logcat -b crash -d >phone-check/crash.txt || :; adb logcat -d -t 2600 | grep -E "fynlo|AndroidRuntime|Exception" >phone-check/app.log || :; adb emu kill || :' EXIT
timeout 120 adb wait-for-device
for i in {1..65}; do
    if [[ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = "1" ]]; then break; fi
    sleep 2
done
sleep 5
adb shell input keyevent 82
adb shell settings put system screen_off_timeout 600000
adb install delivery/Fynlo-Preview.apk
adb shell am start -W -n app.fynlo.preview.light/app.fynlo.MainActivity
sleep 9
python3 preview/tap.py
