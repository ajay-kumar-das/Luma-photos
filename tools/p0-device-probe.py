#!/usr/bin/env python3
"""Capture a verified bundled-fixture run on an explicitly selected Android handset."""
import argparse
import hashlib
import json
import os
import re
import select
import subprocess
import time
import uuid
from pathlib import Path

from p0_fixture_integrity import COUNT, packaged_manifest

PACKAGES = {"native": "com.luma.photos.nativeprobe", "coil": "com.luma.photos.coilprobe"}
ACTIVITY = "com.luma.photos.probe.ThumbnailProbeActivity"
DATASET = "bundled-v1"
TRACE_SECONDS = 180
BATCH_TIMEOUT = 45
IDLE_SECONDS = 60
CONFIG = """
buffers: { size_kb: 65536 fill_policy: RING_BUFFER }
data_sources: {
  config: {
    name: "linux.ftrace"
    ftrace_config: {
      ftrace_events: "sched/sched_switch"
      ftrace_events: "power/cpu_frequency"
      atrace_categories: "gfx"
      atrace_categories: "view"
      atrace_apps: "PACKAGE"
    }
  }
}
data_sources: {
  config: {
    name: "android.power"
    android_power_config: {
      battery_poll_ms: 1000
      battery_counters: BATTERY_COUNTER_CHARGE
      battery_counters: BATTERY_COUNTER_CURRENT
      collect_power_rails: true
    }
  }
}
"""


def parse_outcome(line, run_id, manifest):
    record = line.strip()
    if not record.startswith(f"run_id={run_id} "):
        return None
    prefix = f"run_id={run_id} dataset={DATASET}"
    if re.fullmatch(rf"{re.escape(prefix)} result=invalid reason=[A-Z_]+", record):
        raise ValueError(record)
    header = f"{prefix} manifest={manifest} result=valid fixture_count={COUNT} loaded={COUNT}"
    match = re.fullmatch(rf"{re.escape(header)} elapsed_ms=(\d+)", record)
    if match is None:
        raise ValueError("The run did not report a verified complete dataset")
    return {"log": record, "elapsed_ms": int(match[1])}


def wait_for_outcome(adb_command, pid, run_id, manifest):
    command = adb_command + ["logcat", "--pid=" + pid, "-v", "raw", "-s", "LumaPhase0:I", "*:S"]
    with subprocess.Popen(command, stdout=subprocess.PIPE) as process:
        try:
            return read_outcome(process.stdout, run_id, manifest)
        finally:
            if process.poll() is None:
                process.terminate()
                try:
                    process.wait(timeout=5)
                except subprocess.TimeoutExpired:
                    process.kill()


def read_outcome(stream, run_id, manifest):
    deadline = time.monotonic() + BATCH_TIMEOUT
    buffer = b""
    while time.monotonic() < deadline:
        ready, _, _ = select.select([stream], [], [], max(0, deadline - time.monotonic()))
        if not ready:
            break
        chunk = os.read(stream.fileno(), 4096)
        if not chunk:
            break
        lines = (buffer + chunk).split(b"\n")
        buffer = lines.pop()[-4096:]
        for line in lines:
            outcome = parse_outcome(line.decode("utf-8", errors="replace"), run_id, manifest)
            if outcome is not None:
                return outcome
    raise TimeoutError("The selected device did not report an outcome for this run")


def sha256_file(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def run_probe(adb_command, package, apk, output):
    def adb(*args, input_text=None):
        return subprocess.run(
            adb_command + list(args), input=input_text, capture_output=True,
            text=True, check=True, timeout=30,
        ).stdout

    def capture(name, *args):
        (output / name).write_text(adb(*args))

    if adb("get-state").strip() != "device" or adb("shell", "getprop", "ro.kernel.qemu").strip() == "1":
        raise ValueError("Select a physical Android device")
    manifest = packaged_manifest(apk)
    local_digest = sha256_file(apk)
    installed = adb("shell", "pm", "path", package).strip()
    if not re.fullmatch(r"package:/data/app/[A-Za-z0-9_./=~+-]+/base\.apk", installed):
        raise ValueError("Install the specified standalone signed probe APK first")
    output.mkdir(parents=True)
    extracted = output / ".installed.apk"
    try:
        adb("pull", installed.removeprefix("package:"), str(extracted))
        if sha256_file(extracted) != local_digest:
            raise ValueError("Installed APK differs from the supplied APK")
    finally:
        extracted.unlink(missing_ok=True)

    run_id = str(uuid.uuid4())
    metadata = {
        "run_id": run_id, "manifest_sha256": manifest, "apk_sha256": local_digest,
        "package": package, "sdk": adb("shell", "getprop", "ro.build.version.sdk").strip(),
        "model": adb("shell", "getprop", "ro.product.model").strip(),
        "fingerprint": adb("shell", "getprop", "ro.build.fingerprint").strip(),
        "abi": adb("shell", "getprop", "ro.product.cpu.abilist").strip(),
        "checkout_sha": subprocess.check_output(["git", "rev-parse", "HEAD"], text=True).strip(),
    }
    (output / "run.json").write_text(json.dumps(metadata, indent=2) + "\n")
    capture("thermal-before.txt", "shell", "dumpsys", "thermalservice")
    capture("battery-before.txt", "shell", "dumpsys", "batterystats", package)
    adb("shell", "am", "force-stop", package)
    trace = f"/data/misc/perfetto-traces/luma-p0-{run_id}.pftrace"
    config = CONFIG.replace("PACKAGE", package) + f"duration_ms: {TRACE_SECONDS * 1000}\n"
    started = time.monotonic()
    try:
        adb("shell", "perfetto", "--txt", "-c", "-", "-o", trace, "--background-wait", input_text=config)
        capture(
            "startup.txt", "shell", "am", "start", "-W", "-n", f"{package}/{ACTIVITY}",
            "--es", "com.luma.photos.probe.DATASET", DATASET,
            "--es", "com.luma.photos.probe.RUN_ID", run_id,
        )
        pid = adb("shell", "pidof", package).strip()
        if not re.fullmatch(r"[1-9]\d*", pid):
            raise ValueError("Could not identify a single probe process")
        outcome = wait_for_outcome(adb_command, pid, run_id, manifest)
        (output / "batch.json").write_text(json.dumps(outcome, indent=2) + "\n")
        capture("meminfo-after-batch.txt", "shell", "dumpsys", "meminfo", "-d", package)
        capture("frames.txt", "shell", "dumpsys", "gfxinfo", package, "framestats")
        time.sleep(IDLE_SECONDS)
        capture("meminfo-after-idle.txt", "shell", "dumpsys", "meminfo", "-d", package)
        if time.monotonic() - started >= TRACE_SECONDS:
            raise TimeoutError("Perfetto did not cover the entire batch and idle observation")
        capture("thermal-after.txt", "shell", "dumpsys", "thermalservice")
        capture("battery-after.txt", "shell", "dumpsys", "batterystats", package)
        time.sleep(max(0, TRACE_SECONDS + 2 - (time.monotonic() - started)))
        capture("perfetto-pull.txt", "pull", trace, str(output / "trace.pftrace"))
        if not (output / "trace.pftrace").stat().st_size:
            raise ValueError("Perfetto output is empty")
        (output / "complete").touch()
    finally:
        # Unique, tool-owned path on the selected handset.
        try:
            adb("shell", "rm", "-f", trace)
        except (subprocess.CalledProcessError, subprocess.TimeoutExpired):
            print(f"Could not remove the temporary trace {trace}", file=os.sys.stderr)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("variant", choices=PACKAGES)
    parser.add_argument("apk", type=Path, help="Exact signed APK installed on the handset")
    parser.add_argument("output", type=Path, help="New output directory")
    args = parser.parse_args()
    serial = os.environ.get("ANDROID_SERIAL")
    if not serial:
        parser.error("Select a handset with ANDROID_SERIAL")
    try:
        run_probe(["adb", "-s", serial], PACKAGES[args.variant], args.apk, args.output)
    except (OSError, ValueError, TimeoutError, subprocess.SubprocessError) as problem:
        parser.exit(1, f"Probe failed: {problem}\n")


if __name__ == "__main__":
    main()
