#!/usr/bin/env python3
"""Regenerate the fixed public-domain/CC0 Phase 0 AI fixtures with Pillow 12.1.1."""
import argparse
from pathlib import Path

from PIL import Image, ImageDraw, ImageFilter, ImageFont, ImageOps

TEXT = ("LUMA PHOTOS", "Invoice 12345", "Read offline!", "Gallery at 120 Hz")
TEXT_SIZE = (640, 100)
FACE_EDGE = 112


def generate(scikit_data, hopper_path, font_path, output):
    output.mkdir(parents=True, exist_ok=True)
    font = ImageFont.truetype(font_path, 46)
    for index, value in enumerate(TEXT):
        image = Image.new("RGB", TEXT_SIZE, (248, 248, 248))
        ImageDraw.Draw(image).text((22, 16), value, font=font, fill=(35, 35, 35))
        if index == len(TEXT) - 1:
            image = image.filter(ImageFilter.GaussianBlur(1.5))
        image.save(output / f"text-{index}.png")

    collins = Image.open(scikit_data / "astronaut.png").convert("RGB")
    hopper = Image.open(hopper_path).convert("RGB")
    save_photo(collins, output / "portrait-a.jpg")
    save_photo(hopper, output / "portrait-b.jpg")
    face_a = collins.crop((169, 53, 279, 169)).resize((FACE_EDGE, FACE_EDGE))
    face_b = hopper.crop((149, 122, 374, 351)).resize((FACE_EDGE, FACE_EDGE))
    face_a.save(output / "face-a.png")
    ImageOps.mirror(face_a).save(output / "face-a-flip.png")
    face_b.save(output / "face-b.png")

    for name, source in (("cat", "chelsea.png"), ("coffee", "coffee.png"), ("rocket", "rocket.jpg")):
        image = Image.open(scikit_data / source).convert("RGB")
        save_photo(image, output / f"{name}.jpg")
        save_photo(ImageOps.mirror(image), output / f"{name}-flip.jpg")


def save_photo(image, destination):
    image.save(destination, quality=94, optimize=True, subsampling=0)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("scikit_data", type=Path, help="scikit-image 0.25.2 data directory")
    parser.add_argument("hopper_jpeg", type=Path, help="Matplotlib 3.10.8 public domain sample")
    parser.add_argument("font", type=Path, help="DejaVuSans.ttf")
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    generate(args.scikit_data, args.hopper_jpeg, args.font, args.output)
