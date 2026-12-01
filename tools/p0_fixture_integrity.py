#!/usr/bin/env python3
"""Validate the exact dataset packaged in Phase 0 release probes."""
import argparse
import hashlib
import io
import re
from pathlib import Path
from zipfile import ZipFile

COUNT = 100
ASSET = "assets/luma-phase0-fixtures"
EXPECTED = {f"luma-p0-{index:05d}.jpg" for index in range(COUNT)}
MAX_IMAGE_BYTES = 256 * 1024


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def verify_payload(manifest, archive):
    rows = [line.split(" ") for line in manifest.decode("ascii").splitlines() if line]
    if len(rows) != COUNT or any(len(row) != 3 for row in rows):
        raise ValueError("Manifest must describe exactly 100 fixtures")
    if {row[2] for row in rows} != EXPECTED:
        raise ValueError("Unexpected or duplicate manifest fixture name")
    with ZipFile(io.BytesIO(archive)) as photos:
        names = [entry.filename for entry in photos.infolist() if not entry.is_dir()]
        if len(names) != COUNT or set(names) != {f"LumaPhase0/{name}" for name in EXPECTED}:
            raise ValueError("Unexpected or duplicate archive entry")
        for digest, length, name in rows:
            info = photos.getinfo(f"LumaPhase0/{name}")
            size = int(length)
            if not 0 < size <= MAX_IMAGE_BYTES or size != info.file_size:
                raise ValueError(f"Invalid size for {name}")
            if not re.fullmatch(r"[0-9a-f]{64}", digest) or sha256(photos.read(info)) != digest:
                raise ValueError(f"Invalid digest for {name}")
    return sha256(manifest)


def packaged_manifest(apk, baseline=False):
    with ZipFile(apk) as package:
        names = package.namelist()
        expected = [ASSET + ".manifest", ASSET + ".zip"]
        counts = [names.count(name) for name in expected]
        if baseline and counts == [0, 0]:
            return None
        if baseline or counts != [1, 1]:
            raise ValueError(f"Unexpected benchmark assets in {apk}")
        for name, limit in zip(expected, (16 * 1024, 2 * 1024 * 1024)):
            if package.getinfo(name).file_size > limit:
                raise ValueError(f"Oversized benchmark asset {name}")
        return verify_payload(*(package.read(name) for name in expected))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    parser.add_argument("--baseline", action="store_true")
    args = parser.parse_args()
    result = packaged_manifest(args.apk, args.baseline)
    if result:
        print(result)


if __name__ == "__main__":
    main()
