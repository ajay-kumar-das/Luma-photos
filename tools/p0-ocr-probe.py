#!/usr/bin/env python3
"""Offline, scripted English OCR smoke test on synthetic images."""
import argparse
import hashlib
import json
import os
import resource
import statistics
import subprocess
import time
from io import BytesIO
from pathlib import Path

from PIL import Image, ImageDraw, ImageFilter, ImageFont

MODEL_SHA256 = "7d4322bd2a7749724879683fc3912cb542f19906c83bcc1a52132556427170b2"


def edit_distance(expected, actual):
    previous = list(range(len(actual) + 1))
    for row, left in enumerate(expected, 1):
        current = [row]
        for column, right in enumerate(actual, 1):
            current.append(min(
                current[-1] + 1,
                previous[column] + 1,
                previous[column - 1] + (left != right),
            ))
        previous = current
    return previous[-1]


def run_fixture(model, font, text, angle, blur, background, foreground):
    image = Image.new("L", (840, 110), background)
    ImageDraw.Draw(image).text((36, 26), text, font=font, fill=foreground)
    image = image.rotate(angle, fillcolor=background).filter(ImageFilter.GaussianBlur(blur))
    buffer = BytesIO()
    image.save(buffer, format="PNG")
    start = time.perf_counter()
    output = subprocess.run(
        ["tesseract", "stdin", "stdout", "--tessdata-dir", str(model.parent), "-l", "eng", "--psm", "7"],
        input=buffer.getvalue(), stdout=subprocess.PIPE, stderr=subprocess.PIPE, check=True,
        env={**os.environ, "OMP_THREAD_LIMIT": "1"},
    )
    elapsed_ms = (time.perf_counter() - start) * 1000
    actual = output.stdout.decode().strip()
    return {
        "expected": text, "actual": actual,
        "edits": edit_distance(text, actual), "elapsed_ms": round(elapsed_ms, 2),
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("model", type=Path, help="Pinned tessdata_fast 4.1.0 eng.traineddata")
    parser.add_argument("font", type=Path, help="Path to DejaVuSans.ttf")
    options = parser.parse_args()
    data = options.model.read_bytes()
    if options.model.name != "eng.traineddata" or hashlib.sha256(data).hexdigest() != MODEL_SHA256:
        parser.error("Expected the pinned English model artifact and filename")
    font = ImageFont.truetype(str(options.font), 32)
    fixtures = (
        ("Order 59382", 0, 0, 245, 15),
        ("Meet at Central Station", 2, 0.5, 245, 15),
        ("Total $36.81", -3, 0.8, 245, 15),
        ("Your appointment is Tuesday", 4, 1, 208, 110),
        ("Invoice ID AB-720", -5, 1.5, 178, 113),
        ("180 Baker Street", 12, 2.5, 162, 126),
    )
    results = [run_fixture(options.model.resolve(), font, *fixture) for fixture in fixtures]
    print(json.dumps({
        "model_bytes": len(data),
        "exact_matches": sum(row["actual"] == row["expected"] for row in results),
        "character_error_rate": sum(row["edits"] for row in results) /
                                sum(len(row["expected"]) for row in results),
        "median_process_ms": statistics.median(row["elapsed_ms"] for row in results),
        "peak_child_rss_kib_linux": resource.getrusage(resource.RUSAGE_CHILDREN).ru_maxrss,
        "fixtures": results,
    }, indent=2))


if __name__ == "__main__":
    main()
