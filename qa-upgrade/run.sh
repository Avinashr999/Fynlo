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
# Only a fresh Android emulator on a hosted runner. Keep networking off before installing either APK.
test "${GITHUB_ACTIONS:-}" = true
[[ "$(adb get-serialno)" == emulator-* ]]
test "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" = 1
adb root
adb wait-for-device
test "$(adb shell id -u | tr -d '\r')" = 0
adb shell cmd connectivity airplane-mode enable
adb shell svc wifi disable
adb shell svc data disable
adb shell 'iptables -I OUTPUT 1 ! -o lo -j REJECT && ip6tables -I OUTPUT 1 ! -o lo -j REJECT'
adb shell 'iptables -C OUTPUT ! -o lo -j REJECT && ip6tables -C OUTPUT ! -o lo -j REJECT'
sleep 5
if adb shell pm path app.fynlo | grep -q package:; then exit 1; fi
sdk=$(find "$ANDROID_HOME/build-tools" -name apksigner | sort -V | tail -1 | xargs dirname)
for h in original candidate; do
  apk=$(find "$h/app/build/outputs/apk/prod/debug" -name '*.apk' | head -1)
  "$sdk/apksigner" verify --print-certs "$apk" | grep 'certificate SHA-256' > "phone-check/$h.signer.txt"
  "$sdk/aapt" dump badging "$apk" > "/tmp/$h.badge"
  head -1 "/tmp/$h.badge" |tee "phone-check/$h.app.txt"
  grep -q "package: name='app.fynlo'" "/tmp/$h.badge"
  grep -q 'android.permission.INTERNET' "/tmp/$h.badge"
  sha256sum "$apk" >>phone-check/hashes.txt
done
cmp phone-check/{original,candidate}.signer.txt
grep -q "versionCode='279'" phone-check/original.app.txt
grep -q "versionCode='287'" phone-check/candidate.app.txt
adb logcat -c
run_test(){
  adb shell 'iptables -C OUTPUT ! -o lo -j REJECT && ip6tables -C OUTPUT ! -o lo -j REJECT'
  timeout 150 adb shell am instrument -w -e class "app.fynlo.qa.InstallUpgradeTest#$1" app.fynlo.test/androidx.test.runner.AndroidJUnitRunner | tee "phone-check/$1.txt"
  adb logcat -d -s FynloUpgradeQA:I >phone-check/events.txt
  grep -Fq 'OK (1 test)' "phone-check/$1.txt"
}
launch_check(){
  adb shell am start -W -n app.fynlo/app.fynlo.MainActivity | tee "phone-check/$1.start.txt"
  sleep 12
  adb exec-out screencap -p >"phone-check/$1.png"
  adb shell dumpsys activity activities |grep -E 'topResumedActivity|mResumedActivity|ResumedActivity:' >"phone-check/$1.activity.txt" || true
  grep -q 'app.fynlo/' "phone-check/$1.activity.txt"
  timeout 22 adb shell uiautomator dump /sdcard/window.xml && adb pull /sdcard/window.xml "phone-check/$1.xml" || true
  adb shell am force-stop app.fynlo
}
adb install original/app/build/outputs/apk/prod/debug/*.apk
adb install -t original/app/build/outputs/apk/androidTest/prod/debug/*.apk
adb shell pm list packages -U app.fynlo | grep 'app.fynlo ' |tee phone-check/before-uid.txt
run_test seed
launch_check before
run_test captureOriginal
adb shell am force-stop app.fynlo
# Never uninstall, clear or allow a version downgrade.
adb install -r candidate/app/build/outputs/apk/prod/debug/*.apk
adb install -t -r candidate/app/build/outputs/apk/androidTest/prod/debug/*.apk
adb shell pm list packages -U app.fynlo | grep 'app.fynlo ' |tee phone-check/after-uid.txt
cmp phone-check/{before,after}-uid.txt
run_test compareAfterInstall
launch_check after
run_test verifyRestart
cat phone-check/events.txt
adb logcat -b crash -d > phone-check/crash.txt
test ! -s phone-check/crash.txt
