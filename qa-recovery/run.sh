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
for h in original candidate recovery; do
  apk=$(find "$h/app/build/outputs/apk/prod/debug" -name '*.apk' | head -1)
  "$sdk/apksigner" verify --print-certs "$apk" | grep 'certificate SHA-256' | awk '{print $NF}' | sort -u > "phone-check/$h.signer.txt"
  "$sdk/aapt" dump badging "$apk" > "/tmp/$h.badge"
  head -1 "/tmp/$h.badge" |tee "phone-check/$h.app.txt"
  grep -q "package: name='app.fynlo'" "/tmp/$h.badge"
  grep -q 'android.permission.INTERNET' "/tmp/$h.badge"
  sha256sum "$apk" >>phone-check/hashes.txt
done
cmp phone-check/{original,candidate}.signer.txt
grep -q "versionCode='279'" phone-check/original.app.txt
grep -q "versionCode='289'" phone-check/candidate.app.txt
cmp phone-check/{original,recovery}.signer.txt
grep -q "versionCode='290'" phone-check/recovery.app.txt
adb logcat -c
run_test(){
  adb shell 'iptables -C OUTPUT ! -o lo -j REJECT && ip6tables -C OUTPUT ! -o lo -j REJECT'
  timeout 150 adb shell am instrument -w -e class "app.fynlo.qa.InstallUpgradeTest#$1" app.fynlo.test/androidx.test.runner.AndroidJUnitRunner | tee "phone-check/$1.txt"
  adb logcat -d -s FynloUpgradeQA:I >phone-check/events.txt
  adb logcat -d -s FynloUpgradeQA:I | tail -n 5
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
if test -d laptop; then
  # Exercise the exact laptop utility in a separate, disposable directory with a normal shell.
  adb unroot
  adb wait-for-device
  test "$(adb shell id -u | tr -d '\r')" = 2000
  cp candidate/qa-upgrade/{FynloUpdate.java,Start.command} laptop/
  (
    cd laptop
    mkdir -p negative/.android
    keytool -genkeypair -alias androiddebugkey -keystore negative/.android/debug.keystore -storepass android -keypass android -keyalg RSA -keysize 2048 -validity 2 -dname "CN=Mismatch"
    if ANDROID_USER_HOME="$PWD/negative/.android" ANDROID_SDK_HOME="$PWD/negative" XDG_CONFIG_HOME="$PWD/negative" java -Duser.home="$PWD/negative" FynloUpdate.java > ../phone-check/rejected.txt 2>&1; then exit 1; fi
    cat ../phone-check/rejected.txt
    grep -q 'No matching Android debug signing key' ../phone-check/rejected.txt
    test ! -e Fynlo-3.3.46.apk
    bash Start.command 2>&1 | tee ../phone-check/kit.txt
    grep -q 'PASS' ../phone-check/kit.txt
  )
  cp recovery/qa-recovery/{FynloRecovery.java,Start.command} rescue/
  mkdir -p precheck
  cp rescue/{FynloRecovery.java,Start.command,Fynlo-3.3.47.unsigned} precheck/
  (cd precheck && bash Start.command 2>&1 |tee ../phone-check/prepared.txt)
  grep -q 'PASS' phone-check/prepared.txt
  adb root
  adb wait-for-device
  adb shell 'iptables -C OUTPUT ! -o lo -j REJECT && ip6tables -C OUTPUT ! -o lo -j REJECT'
  "$sdk/apksigner" verify --print-certs laptop/Fynlo-3.3.46.apk |grep 'certificate SHA-256' | awk '{print $NF}' | sort -u >phone-check/kit.signer.txt
  cmp phone-check/{original,kit}.signer.txt
  sha256sum laptop/Fynlo-3.3.46.{unsigned,apk} >>phone-check/hashes.txt
  adb install -r laptop/Fynlo-3.3.46.apk
else
  adb install -r candidate/app/build/outputs/apk/prod/debug/*.apk
fi
adb install -t -r candidate/app/build/outputs/apk/androidTest/prod/debug/*.apk
adb shell pm list packages -U app.fynlo | grep 'app.fynlo ' |tee phone-check/after-uid.txt
cmp phone-check/{before,after}-uid.txt
run_test compareAfterInstall
launch_check after
run_test verifyRestart
run_test addAfterUpgrade
launch_check added
run_test beforeRecovery
adb shell am force-stop app.fynlo
adb unroot
adb wait-for-device
test "$(adb shell id -u | tr -d '\r')" = 2000
(cd rescue && bash Start.command 2>&1 |tee ../phone-check/recovery-kit.txt)
grep -q 'PASS' phone-check/recovery-kit.txt
for k in precheck rescue; do
  "$sdk/apksigner" verify --print-certs "$k/Fynlo-3.3.47-Recovery.apk" | grep 'certificate SHA-256' | awk '{print $NF}' |sort -u >"phone-check/$k.signer.txt"
  cmp "phone-check/$k.signer.txt" phone-check/original.signer.txt
  sha256sum "$k/Fynlo-3.3.47.unsigned" "$k/Fynlo-3.3.47-Recovery.apk" >>phone-check/hashes.txt
done
adb root
adb wait-for-device
adb shell 'iptables -C OUTPUT ! -o lo -j REJECT && ip6tables -C OUTPUT ! -o lo -j REJECT'
# Exercise the recovery file prepared before the upgrade.
adb install -r precheck/Fynlo-3.3.47-Recovery.apk
adb install -t -r recovery/app/build/outputs/apk/androidTest/prod/debug/*.apk
adb shell pm list packages -U app.fynlo | grep 'app.fynlo ' | tee phone-check/recovered-uid.txt
cmp phone-check/{before,recovered}-uid.txt
run_test verifyRecovery
launch_check recovered
run_test verifyRecovery
run_test writeAfterRecovery
launch_check continued
run_test verifyContinued
run_test independentRestores
cat phone-check/events.txt
adb logcat -b crash -d > phone-check/crash.txt
test ! -s phone-check/crash.txt
