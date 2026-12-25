#!/bin/bash
set -euo pipefail
mkdir -p phone-check
export PATH="$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$ANDROID_HOME/cmdline-tools/latest/bin:$PATH"
image="system-images;android-35;google_apis;x86_64"
if [ -e /dev/kvm ] && [ ! -w /dev/kvm ]; then
    sudo setfacl -m "u:$(id -un):rw" /dev/kvm || sudo chown "$(id -u)" /dev/kvm
fi
sdkmanager "platform-tools" "emulator" "$image" >phone-check/sdk.log
export ANDROID_USER_HOME="$HOME/.android"
export ANDROID_EMULATOR_HOME="$ANDROID_USER_HOME"
export ANDROID_AVD_HOME="$ANDROID_USER_HOME/avd"
mkdir -p "$ANDROID_AVD_HOME"
avdmanager create avd -p "$ANDROID_AVD_HOME/fynlotest.avd" --force -n fynlotest -k "$image" -d pixel_6 <<< no
test -s "$ANDROID_AVD_HOME/fynlotest.avd/config.ini"
cat > "$ANDROID_AVD_HOME/fynlotest.ini" <<INI
avd.ini.encoding=UTF-8
path=$ANDROID_AVD_HOME/fynlotest.avd
path.rel=avd/fynlotest.avd
target=android-35
INI
emulator -list-avds | tee phone-check/devices.txt
grep -qx fynlotest phone-check/devices.txt
adb start-server
emulator -avd fynlotest -no-window -no-audio -no-boot-anim -no-snapshot -gpu swiftshader_indirect -camera-back none -camera-front none -no-metrics >phone-check/emulator.log 2>&1 &
trap 'timeout 5 adb logcat -b crash -d >phone-check/crash.txt || :; timeout 5 adb logcat -d -t 2600 | grep -E "fynlo|AndroidRuntime|Exception" >phone-check/app.log || :; timeout 5 adb emu kill || :' EXIT
pid=$!
sleep 4
kill -0 "$pid" || { tail -n 50 phone-check/emulator.log; exit 1; }
timeout 95 adb wait-for-device
for i in {1..65}; do
    if [[ "$(timeout 5 adb shell getprop sys.boot_completed | tr -d '\r')" = "1" ]]; then break; fi
    sleep 2
done
sleep 14
adb shell input keyevent 82
adb shell settings put system screen_off_timeout 600000
timeout 40 adb install delivery/Fynlo-Preview-6.3.apk
adb shell am start -W -n app.fynlo.preview.light6paisa/app.fynlo.MainActivity
sleep 9
tap=ok
python3 preview/tap.py || tap=failed
pkg=app.fynlo.preview.light6paisa
adb shell am force-stop "$pkg"
adb install app/build/outputs/apk/androidTest/prod/debug/*.apk
adb logcat -G 8M || :
adb logcat -c
timeout 570 adb shell am instrument -w -r -e class app.fynlo.PreviewReceiptTest,app.fynlo.PreviewScreensTest "$pkg.test/androidx.test.runner.AndroidJUnitRunner" | tee phone-check/test.txt || true
adb logcat -d -s FynloCheck:I FynloScreen:I >phone-check/receipts.log
mkdir -p phone-check/evidence
adb pull "/sdcard/Android/data/$pkg/files/." phone-check/evidence/ || :
cat phone-check/receipts.log
grep -F 'OK (' phone-check/test.txt
test "$tap" = ok
