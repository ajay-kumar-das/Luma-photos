#!/usr/bin/env python3
"""Create repeatable, synthetic media fixtures for Pictures/LumaPhase0."""
import argparse
from pathlib import Path
from random import Random

from PIL import Image, ImageDraw


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path, help="An empty output directory")
    parser.add_argument("--count", type=int, default=100)
    args = parser.parse_args()
    if args.count < 1:
        parser.error("--count must be positive")
    args.output.mkdir(parents=True, exist_ok=True)
    if any(args.output.iterdir()):
        parser.error("output directory must be empty")

    rng = Random(42)
    for index in range(args.count):
        image = Image.new("RGB", (640, 480), tuple(rng.randrange(256) for _ in range(3)))
        draw = ImageDraw.Draw(image)
        for _ in range(8):
            x, y = rng.randrange(540), rng.randrange(380)
            draw.rectangle((x, y, x + 100, y + 100), fill=tuple(rng.randrange(256) for _ in range(3)))
        draw.text((16, 16), f"Luma Phase 0 fixture {index:05d}", fill="white")
        image.save(args.output / f"luma-p0-{index:05d}.jpg", quality=86)


if __name__ == "__main__":
    main()
