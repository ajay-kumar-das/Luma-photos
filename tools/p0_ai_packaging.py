#!/usr/bin/env python3
"""Verify and measure the actual Phase 0 Android AI runtime and model assets."""
import argparse
import hashlib
import json
import struct
from pathlib import Path
from zipfile import ZipFile

BUDGET = 25_000_000
PAGE = 16_384
MODELS = {
    "ocr.onnx": (4462639, "9ef676d6ed3c88256a2d92c640c44f25b0c40947e111b14b8be8f594091563e6"),
    "yunet.onnx": (100416, "321aa5a6afabf7ecc46a3d06bfab2b579dc96eb5c3be7edd365fa04502ad9294"),
    "sface.onnx": (9896933, "2b0e941e6f16cc048c20aee0c8e31f569118f65d702914540f7bfdc14048d78a"),
    "mobilenet.onnx": (3655033, "cc028fe6cae7bc11a4ff53cfc9b79c920e8be65ce33a904ec3e2a8f66d77f95f"),
}
ASSETS = {
    "aiRuntime": {},
    "aiOcr": {"ocr.onnx": ("paddleocr-LICENSE.txt", "ocr-characters.txt")},
    "aiDetection": {"yunet.onnx": ("yu-net-LICENSE.txt", None)},
    "aiEmbedding": {"sface.onnx": ("sface-LICENSE.txt", None)},
    "aiLabels": {"mobilenet.onnx": ("mobilenet-LICENSE.txt", "imagenet-labels.txt")},
}
ASSETS["aiCombined"] = {model: specs for assets in list(ASSETS.values()) for model, specs in assets.items()}
AAR_SHA256 = "82048d1f462218adae4ba76477089ab0ba76093d84f733540066db1a8ba6b827"
LIBRARIES = {"libonnxruntime.so", "libonnxruntime4j_jni.so", "libandroidx.graphics.path.so"}
MODEL_PATH = "assets/ai/models/"
NOTICE_PATH = "assets/ai/notices/"


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def verify_elf(library):
    if library[:6] != b"\x7fELF\x02\x01" or struct.unpack_from("<H", library, 18)[0] != 183:
        raise ValueError("APK native section is not ARM64 ELF")
    ph_offset = struct.unpack_from("<Q", library, 32)[0]
    ph_size, ph_num = struct.unpack_from("<HH", library, 54)
    loads = 0
    for index in range(ph_num):
        kind, _, offset, address, _, _, _, alignment = struct.unpack_from(
            "<IIQQQQQQ", library, ph_offset + ph_size * index
        )
        if kind == 1:
            loads += 1
            if alignment < PAGE or (address - offset) % PAGE:
                raise ValueError("ELF load segment is incompatible with 16 KiB pages")
    if not loads:
        raise ValueError("ELF has no loadable segments")


def verify_notice(package, name):
    entry = package.getinfo(NOTICE_PATH + name)
    if not 0 < entry.file_size <= 512_000:
        raise ValueError(f"Missing or malformed notice {name}")


def verify_apk(apk, variant):
    size = apk.stat().st_size
    if size >= BUDGET:
        raise ValueError(f"{apk.name} exceeds the {BUDGET}-byte budget")
    with ZipFile(apk) as package:
        names = package.namelist()
        if len(set(names)) != len(names):
            raise ValueError("Duplicate APK entries")
        if variant not in ASSETS:
            if any(name.startswith("assets/ai/") or "libonnxruntime" in name for name in names):
                raise ValueError(f"AI files leaked into {variant}")
            return None
        assets = ASSETS[variant]
        dictionaries = {dictionary for _, dictionary in assets.values() if dictionary}
        native = {name for name in names if name.startswith("lib/") and name.endswith(".so")}
        if native != {"lib/arm64-v8a/" + library for library in LIBRARIES}:
            raise ValueError("Unexpected native libraries or ABI")
        model_files = {name.removeprefix(MODEL_PATH) for name in names if name.startswith(MODEL_PATH)}
        if model_files != set(assets) | dictionaries:
            raise ValueError(f"Unexpected AI models or dictionaries in {variant}")
        for name in ("provenance.txt", "onnx-runtime-LICENSE.txt", "onnx-runtime-ThirdPartyNotices.txt"):
            verify_notice(package, name)
        for filename, (license_name, _) in assets.items():
            entry = package.getinfo(MODEL_PATH + filename)
            expected_bytes, expected_digest = MODELS[filename]
            if entry.file_size != expected_bytes or hashlib.sha256(package.read(entry)).hexdigest() != expected_digest:
                raise ValueError(f"Unverified model {filename}")
            verify_notice(package, license_name)
        for name in native:
            verify_elf(package.read(name))
        details = {}
        for entry in package.infolist():
            if entry.filename.startswith(("lib/", "assets/ai/")) and not entry.is_dir():
                details[entry.filename] = {"compressed": entry.compress_size, "uncompressed": entry.file_size}
        return {"apk": apk.name, "bytes": size, "headroom": BUDGET - size, "sha256": digest(apk), "entries": details}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("variant")
    parser.add_argument("apk", type=Path)
    args = parser.parse_args()
    report = verify_apk(args.apk, args.variant)
    if report is not None:
        print(json.dumps(report, sort_keys=True))


if __name__ == "__main__":
    main()
