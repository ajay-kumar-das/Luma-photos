#!/usr/bin/env python3
"""Install the isolated signed release probe and validate real inference on an offline emulator."""
import argparse
import json
import re
import subprocess
import time
import uuid
from pathlib import Path

PACKAGE = "com.luma.photos.aicombined"
COMPONENT = PACKAGE + "/com.luma.photos.ai.AiProbeActivity"
METRICS = {
    "ocr_cer", "ocr_wer", "ocr_lines", "face_precision", "face_recall", "native_face_count",
    "face_negative", "face_same", "face_different", "labels_top1", "labels_count",
    "image_retrieval_at1", "queries",
}


def validate_record(line, run_id):
    parts = line.strip().split()
    if not parts or parts[0] != f"run_id={run_id}":
        return None
    if parts[1:3] != ["result=ok", "runtime=1.23.2"]:
        raise ValueError(f"Android fixture inference failed: {line.strip()}")
    metrics = {}
    for part in parts[3:]:
        name, value = part.split("=", 1)
        if name in metrics or not re.fullmatch(r"-?[0-9]+(?:\.[0-9]+)?", value):
            raise ValueError("Invalid Android fixture metric")
        metrics[name] = float(value)
    if set(metrics) != METRICS:
        raise ValueError("Android fixture result is incomplete")
    acceptable = (
        metrics["ocr_lines"] == 4 and 0 <= metrics["ocr_cer"] <= 5 and 0 <= metrics["ocr_wer"] <= 20
        and metrics["face_precision"] == 100 and metrics["face_recall"] == 100 and metrics["face_negative"] == 0
        and 0 <= metrics["native_face_count"] <= 32
        and 0.8 <= metrics["face_same"] <= 1 and -1 <= metrics["face_different"] <= 0.35
        and metrics["labels_count"] == 3 and 2 <= metrics["labels_top1"] <= 3
        and metrics["queries"] == 3 and metrics["image_retrieval_at1"] == 3
    )
    if not acceptable:
        raise ValueError(f"Unexpected Android fixture results: {metrics}")
    return metrics


def adb(*args):
    return subprocess.run(["adb", *args], text=True, capture_output=True, check=True, timeout=30).stdout.strip()


def execute(apk):
    if adb("shell", "getprop", "ro.kernel.qemu") != "1":
        raise ValueError("This test only changes connectivity on dedicated Android emulators")
    if adb("shell", "getprop", "ro.product.cpu.abi") != "x86_64":
        raise ValueError("The executable functional probe expects an x86_64 Android guest")
    adb("shell", "cmd", "connectivity", "airplane-mode", "enable")
    adb("shell", "svc", "wifi", "disable")
    adb("shell", "svc", "data", "disable")
    if adb("shell", "settings", "get", "global", "airplane_mode_on") != "1":
        raise ValueError("Android emulator is not in airplane mode")
    installed = adb("shell", "pm", "list", "packages", PACKAGE).splitlines()
    if f"package:{PACKAGE}" in installed:
        raise ValueError("Use a fresh emulator without the offline probe installed")
    adb("install", str(apk))
    permissions = adb("shell", "dumpsys", "package", PACKAGE)
    if "android.permission.INTERNET" in permissions:
        raise ValueError("Installed AI probe requests network permission")
    run_id = uuid.uuid4().hex
    adb("shell", "am", "start", "-W", "-n", COMPONENT, "--es", "com.luma.photos.ai.FIXTURE_RUN", run_id)
    deadline = time.monotonic() + 120
    while time.monotonic() < deadline:
        log = adb("logcat", "-d", "-v", "raw", "-s", "LumaAiProbe:I", "*:S")
        for line in log.splitlines():
            metrics = validate_record(line, run_id)
            if metrics is not None:
                return {
                    "environment": "Android emulator x86_64",
                    "sdk": adb("shell", "getprop", "ro.build.version.sdk"),
                    "airplane_mode": True,
                    "run_id": run_id,
                    "metrics": metrics,
                }
        time.sleep(2)
    evidence = adb("logcat", "-d", "-t", "40", "-v", "raw", "-s", "AndroidRuntime:E", "LumaAiProbe:I", "*:S")
    raise TimeoutError(f"Minified Android APK never reported a matching inference result: {evidence}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("signed_apk", type=Path)
    args = parser.parse_args()
    print(json.dumps(execute(args.signed_apk), indent=2))
