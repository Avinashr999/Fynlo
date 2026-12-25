#!/bin/bash
set -euo pipefail
out=touch-results
mkdir -p "$out" obj dex
sdk=$(find "$ANDROID_HOME/build-tools" -name apksigner | sort -V | tail -1 | xargs dirname)
jar=$(find "$ANDROID_HOME/platforms" -name android.jar |sort -V | tail -1)
export PATH="$sdk:$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$ANDROID_HOME/cmdline-tools/latest/bin:$PATH"
echo "032c9f0b69f92451c28fe1d1f66e9c956a62564cffc51c0532ace1df6548ae75  delivery/Fynlo-Preview-2.apk" | sha256sum -c -
apksigner verify delivery/Fynlo-Preview-2.apk
image="system-images;android-35;google_apis;x86_64"
if [ -e /dev/kvm ] && [ ! -w /dev/kvm ]; then sudo setfacl -m "u:$(id -un):rw" /dev/kvm; fi
sdkmanager "platform-tools" "emulator" "$image" > sdk.log &
installpid=$!
javac -encoding UTF-8 -source 11 -target 11 -cp "$jar" -d obj touch/Taps.java
d8 --lib "$jar" --min-api 29 --output dex obj/qa/fynlo/probe/*.class
aapt package -f -M touch/AndroidManifest.xml -I "$jar" -F probe.apk
(cd dex && zip -q ../probe.apk classes.dex)
keytool -genkeypair -keystore runner.jks -storepass android -keypass android -alias local -dname "CN=QA" -keyalg RSA -validity 3
apksigner sign --ks runner.jks --ks-pass pass:android probe.apk
wait "$installpid"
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
emulator -list-avds | tee touch-results/devices.txt
grep -qx fynlotest touch-results/devices.txt
adb start-server
sed -i -e "s/^hw.lcd.width=.*/hw.lcd.width=640/" -e "s/^hw.lcd.height=.*/hw.lcd.height=1420/" -e "s/^hw.lcd.density=.*/hw.lcd.density=256/" -e "s/^hw.keyboard=.*/hw.keyboard=yes/" "$ANDROID_AVD_HOME/fynlotest.avd/config.ini"
emulator -avd fynlotest -no-window -no-audio -no-boot-anim -no-snapshot -gpu swiftshader_indirect -camera-back none -camera-front none -no-metrics >touch-results/emulator.log 2>&1 &
trap 'timeout 5 adb logcat -b crash -d >touch-results/crash.txt || :; timeout 5 adb logcat -d -t 2600 | grep -E "fynlo|AndroidRuntime|Exception" >touch-results/app.log || :; timeout 5 adb emu kill || :' EXIT
pid=$!
sleep 4
kill -0 "$pid" || { tail -n 50 touch-results/emulator.log; exit 1; }
timeout 95 adb wait-for-device
for i in {1..65}; do
    if [[ "$(timeout 5 adb shell getprop sys.boot_completed | tr -d '\r')" = "1" ]]; then break; fi
    sleep 2
done
sleep 5
adb shell input keyevent 82
adb shell settings put system screen_off_timeout 1800000
adb shell settings put secure show_ime_with_hard_keyboard 0
adb shell wm size
adb shell wm density
adb install delivery/Fynlo-Preview-2.apk
adb install probe.apk
if [[ "$1" == files* ]]; then
  printf 'Demo proof for UI testing' > PreviewProof.txt
  printf 'Date,Description,Amount,Category\n2026-12-22,Taxi,-85,Transport\n2026-12-23,Fee,1700,Salary\n' > Demo.csv
  for f in PreviewProof.txt Demo.csv; do
    adb push "$f" /sdcard/Download/
    adb shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d "file:///sdcard/Download/$f"
  done
fi
adb shell am start -W -n app.fynlo.preview.light2/app.fynlo.MainActivity
sleep 5
dir=/sdcard/Android/data/qa.fynlo.probe/files
adb shell mkdir -p "$dir"
adb push "touch/$1.plan" "$dir/plan.txt"
adb logcat -c
timeout 900 adb shell am instrument -w -r qa.fynlo.probe/.Taps |tee "$out/instrument.txt" || :
adb shell dumpsys activity lastanr |grep -E 'ANR in app.fynlo|Reason: Input dispatch|app.fynlo.preview.light2/app.fynlo.MainActivity' > "$out/stall.txt" || :
adb pull "$dir/checks/." "$out/" || :
grep -E '^(RESULT|BLOCKED|FINISHED)' "$out/trace.txt"
grep 'FINISHED' "$out/trace.txt"
