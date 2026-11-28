#!/usr/bin/env bash
set -euo pipefail

case "${1:-}" in
    native) package=com.luma.photos.nativeprobe ;;
    coil) package=com.luma.photos.coilprobe ;;
    *) printf 'Usage: ANDROID_SERIAL=SERIAL %s native|coil OUTPUT_DIR\n' "$0" >&2; exit 1 ;;
esac
: "${ANDROID_SERIAL:?Select a physical Android test device}"
output=${2:?Supply an output directory}
mkdir -p "$output"
activity=com.luma.photos.probe.ThumbnailProbeActivity
trace="/data/misc/perfetto-traces/luma-p0-$package-$$.perfetto-trace"
adb get-state
[[ $(adb shell getprop ro.kernel.qemu | tr -d '\r') != 1 ]]
adb shell pm path "$package" | grep '^package:'
adb shell getprop ro.product.model > "$output/model.txt"
adb shell getprop ro.build.fingerprint > "$output/build-fingerprint.txt"
adb shell getprop ro.product.cpu.abilist > "$output/abi.txt"
adb shell dumpsys thermalservice > "$output/thermal-before.txt"
adb shell dumpsys batterystats "$package" > "$output/battery-before.txt"
adb shell am force-stop "$package"

cat <<TRACE | adb shell perfetto --txt -c - -o "$trace" --background-wait
buffers { size_kb: 32768 fill_policy: RING_BUFFER }
data_sources {
  config {
    name: "linux.ftrace"
    ftrace_config {
      ftrace_events: "sched/sched_switch"
      ftrace_events: "power/cpu_frequency"
      atrace_categories: "gfx"
      atrace_categories: "view"
      atrace_apps: "$package"
    }
  }
}
data_sources {
  config {
    name: "android.power"
    android_power_config {
      battery_poll_ms: 1000
      battery_counters: BATTERY_COUNTER_CHARGE
      battery_counters: BATTERY_COUNTER_CURRENT
      collect_power_rails: true
    }
  }
}
duration_ms: 70000
TRACE
adb shell am start -W -n "$package/$activity" | tee "$output/startup.txt"
sleep 5
adb shell dumpsys meminfo -d "$package" > "$output/meminfo-after-batch.txt"
adb shell dumpsys gfxinfo "$package" framestats > "$output/frames.txt"
pid=$(adb shell pidof "$package" | tr -d '\r')
adb logcat --pid="$pid" -d -s 'LumaPhase0:I' '*:S' | tee "$output/batch.txt"
grep -Eq 'fixture_count=100 loaded=100 elapsed_ms=[0-9]+' "$output/batch.txt"
sleep 60
adb shell dumpsys meminfo -d "$package" > "$output/meminfo-after-idle.txt"
adb shell dumpsys thermalservice > "$output/thermal-after.txt"
adb shell dumpsys batterystats "$package" > "$output/battery-after.txt"
sleep 6
adb pull "$trace" "$output/"
