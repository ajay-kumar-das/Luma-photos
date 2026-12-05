set -eu
adb install -r "$(find app-src/app/build/outputs/apk/baseline/debug -name '*.apk' | head -1)"
adb install -r "$(find app-src/app/build/outputs/apk/androidTest/baseline/debug -name '*.apk' | head -1)"
runner=$(adb shell pm list instrumentation | sed -n 's/^instrumentation:\([^ ]*\).*target=com.luma.photos).*/\1/p' | tr -d '\r' | head -1)
test -n "$runner"
run_case() {
  adb shell am instrument -w -e class "com.luma.photos.$1" "$runner" | tee "admission-$2.txt"
}
run_case NativeAdmissionTest#fixedAdmissionSeries cold
run_case LibraryResumeTest preceding-launcher
run_case NativeAdmissionTest#fixedAdmissionSeries after-launcher
adb logcat -d -s AdmissionProbe:V | tee admission-trace.txt
for f in admission-cold.txt admission-preceding-launcher.txt admission-after-launcher.txt; do grep -q 'OK (1 test)' "$f"; done
