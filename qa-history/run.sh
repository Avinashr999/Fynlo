#!/bin/bash
set -euo pipefail
test "${GITHUB_ACTIONS:-}" = true
mkdir -p phone-check
export PATH="$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$ANDROID_HOME/cmdline-tools/latest/bin:$PATH"
image="system-images;android-35;google_apis;x86_64"
if [ -e /dev/kvm ] && [ ! -w /dev/kvm ]; then
    sudo setfacl -m "u:$(id -un):rw" /dev/kvm || sudo chown "$(id -u)" /dev/kvm
fi
sdkmanager "platform-tools" "emulator" "$image" >phone-check/sdk.log
test -s "$ANDROID_HOME/system-images/android-35/google_apis/x86_64/kernel-ranchu"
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
test -z "$(adb devices | tail -n +2 | tr -d '[:space:]')"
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
[[ "$(adb get-serialno)" == emulator-* ]]
test "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" = 1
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
test "$FIRESTORE_EMULATOR_HOST" = "127.0.0.1:8080"
test "$FIREBASE_AUTH_EMULATOR_HOST" = "127.0.0.1:9099"
adb reverse tcp:8080 tcp:8080
adb reverse tcp:9099 tcp:9099
for target in candidate recovery; do
  if [ "$target" = candidate ]; then path=laptop; v=3.3.46; else path=rescue; v=3.3.47; fi
  (cd "$path" && sha256sum -c SHA256SUMS)
  sha256sum "$path/Fynlo-$v.unsigned" | tee -a phone-check/hashes.txt
  "$sdk/apksigner" sign --ks "$HOME/.android/debug.keystore" --ks-pass pass:android --key-pass pass:android --out "$target.apk" "$path/Fynlo-$v.unsigned"
  "$sdk/apksigner" verify "$target.apk"
  adb shell 'iptables -C OUTPUT ! -o lo -j REJECT && ip6tables -C OUTPUT ! -o lo -j REJECT'
  adb install -r "$target.apk"
  adb install -t -r "$target"/app/build/outputs/apk/androidTest/prod/debug/*.apk
  adb logcat -c
  timeout 210 adb shell am instrument -w -e class "app.fynlo.qa.HistoryIntegrationTest#ledgerRoundTrip" app.fynlo.test/androidx.test.runner.AndroidJUnitRunner | tee "phone-check/$target.txt"
  adb logcat -d -s FynloLedgerQA:I | tee "phone-check/$target.events.txt"
  if ! grep -Fq 'OK (1 test)' "phone-check/$target.txt"; then
      adb logcat -d -s Firestore:W FirebaseAuth:W AndroidRuntime:E | tail -50 | sed -E "s/(Bearer|token)[^ ]* .*/[hidden]/Ig"
      exit 1
  fi
  adb shell am force-stop app.fynlo
done
adb logcat -b crash -d >phone-check/crash.txt
test ! -s phone-check/crash.txt
