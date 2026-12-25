#!/bin/bash
set -euo pipefail
out=touch-results
mkdir -p "$out" obj dex
sdk=$(find "$ANDROID_HOME/build-tools" -name apksigner | sort -V | tail -1 | xargs dirname)
jar=$(find "$ANDROID_HOME/platforms" -name android.jar |sort -V | tail -1)
export PATH="$sdk:$ANDROID_HOME/platform-tools:$ANDROID_HOME/emulator:$ANDROID_HOME/cmdline-tools/latest/bin:$PATH"
(cd delivery && sha256sum -c ../checks/SHA256SUMS)
sha256sum delivery/Fynlo-Preview-6.2.apk > "$out/apk.txt"
apksigner verify delivery/Fynlo-Preview-6.2.apk
api=35
if [[ "$1" == android17* ]]; then
  sdkmanager --list > "$out/images.txt"
  if grep -q "system-images;android-37.0;google_apis;x86_64" "$out/images.txt"; then api=37.0
  elif grep -q "system-images;android-37;google_apis;x86_64" "$out/images.txt"; then api=37
  elif grep -q 'system-images;android-36;google_apis;x86_64' "$out/images.txt"; then api=36; fi
fi
image="system-images;android-$api;google_apis;x86_64"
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
target=android-$api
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
if [[ "$1" == small* ]]; then adb shell wm size 576x1248; fi
if [[ "$1" == large* ]]; then
  adb shell settings put system font_scale 1.30
  adb shell settings put secure show_ime_with_hard_keyboard 1
fi
adb shell getprop ro.build.version.release > "$out/os.txt"
adb shell settings get system font_scale >> "$out/os.txt"
adb shell wm size
adb shell wm density
adb install probe.apk
if [[ "$1" == separate* ]]; then
  prior=prior/delivery/Fynlo-Preview-5.apk
  echo "fa60978ef761878d2b578828901e1785befd2a5340d72f1d7db34068a07d4a61  $prior" | sha256sum -c -
  adb install "$prior"
  adb shell am start -W -n app.fynlo.preview.light5/app.fynlo.MainActivity
  sleep 6
  dir=/sdcard/Android/data/qa.fynlo.probe/files
  adb shell mkdir -p "$dir"
  adb push touch/prior.plan "$dir/plan.txt"
  timeout 90 adb shell am instrument -w -r -e previous yes qa.fynlo.probe/.Taps
  adb pull "$dir/checks/trace.txt" "$out/previous.log"
  grep -q 'RESULT oldExpense LABEL' "$out/previous.log"
  adb shell am force-stop app.fynlo.preview.light5
fi
adb install delivery/Fynlo-Preview-6.2.apk
if [[ "$1" == separate* ]]; then
  adb shell pm list packages -U | grep 'app.fynlo.preview.light' | tee "$out/packages.txt"
  [[ "$(awk '{print $2}' "$out/packages.txt" | sort -u | wc -l)" == 2 ]]
fi
if [[ "$1" == files* ]]; then
  printf 'Demo proof for UI testing' > PreviewProof.txt
  printf 'Date,Description,Amount,Category\n2026-12-22,Taxi,-85,Transport\n2026-12-23,Fee,1700,Salary\n' > Demo.csv
  for f in PreviewProof.txt Demo.csv; do
    adb push "$f" /sdcard/Download/
    adb shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d "file:///sdcard/Download/$f"
  done
fi
adb shell am start -W -n app.fynlo.preview.light6round/app.fynlo.MainActivity
sleep 5
dir=/sdcard/Android/data/qa.fynlo.probe/files
adb shell mkdir -p "$dir"
adb push "touch/$1.plan" "$dir/plan.txt"
adb logcat -c
timeout 900 adb shell am instrument -w -r qa.fynlo.probe/.Taps |tee "$out/instrument.txt" || :
adb shell dumpsys activity lastanr |grep -E "ANR in |Reason: Input dispatch|app.fynlo.preview.light6round/app.fynlo.MainActivity" > "$out/stall.txt" || :
adb pull "$dir/checks/." "$out/" || :
grep -E '^(RESULT|BLOCKED|FINISHED)' "$out/trace.txt"
grep 'FINISHED' "$out/trace.txt"
