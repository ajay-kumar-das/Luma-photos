#!/usr/bin/env python3
"""Measure host CPU inference for the pinned OpenCV Zoo candidate weights."""
import argparse
import hashlib
import json
import statistics
import time
from pathlib import Path

import cv2
import numpy as np

REVISION = "48b10fa505aeb51fbd127fc60a5c660040e823b7"
MODELS = {
    "detector": (
        "face_detection_yunet", "face_detection_yunet_2023mar_int8.onnx",
        "321aa5a6afabf7ecc46a3d06bfab2b579dc96eb5c3be7edd365fa04502ad9294",
    ),
    "embedding": (
        "face_recognition_sface", "face_recognition_sface_2021dec_int8.onnx",
        "2b0e941e6f16cc048c20aee0c8e31f569118f65d702914540f7bfdc14048d78a",
    ),
    "classifier": (
        "image_classification_mobilenet", "image_classification_mobilenetv2_2022apr_int8.onnx",
        "cc028fe6cae7bc11a4ff53cfc9b79c920e8be65ce33a904ec3e2a8f66d77f95f",
    ),
}


def prepare(directory):
    paths = {}
    for capability, (folder, filename, digest) in MODELS.items():
        path = directory / filename
        if not path.is_file():
            raise ValueError(f"Missing {path}. Get it from "
                             f"https://media.githubusercontent.com/media/opencv/opencv_zoo/"
                             f"{REVISION}/models/{folder}/{filename}")
        if hashlib.sha256(path.read_bytes()).hexdigest() != digest:
            raise ValueError(f"SHA-256 mismatch for {path}")
        paths[capability] = path
    return paths


def measure(inference):
    for _ in range(3):
        result = inference()
    times = []
    for _ in range(20):
        start = time.process_time_ns()
        inference()
        times.append((time.process_time_ns() - start) / 1e6)
    return result, {"median_cpu_ms": statistics.median(times), "p95_cpu_ms": float(np.percentile(times, 95))}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("model_directory", type=Path)
    args = parser.parse_args()
    paths = prepare(args.model_directory)
    cv2.setNumThreads(1)

    detector = cv2.FaceDetectorYN.create(str(paths["detector"]), "", (320, 320))
    blank = np.zeros((320, 320, 3), dtype=np.uint8)
    (_, faces), detection_timing = measure(lambda: detector.detect(blank))
    assert faces is None, "YuNet reported a face on a blank image"

    recognizer = cv2.FaceRecognizerSF.create(str(paths["embedding"]), "")
    aligned = np.zeros((112, 112, 3), dtype=np.uint8)
    embedding, embedding_timing = measure(lambda: recognizer.feature(aligned))
    assert embedding.shape == (1, 128) and np.isfinite(embedding).all()

    classifier = cv2.dnn.readNet(str(paths["classifier"]))
    input_tensor = np.zeros((1, 3, 224, 224), dtype=np.float32)
    classifier.setInput(input_tensor)
    logits, classification_timing = measure(classifier.forward)
    assert logits.size == 1000 and np.isfinite(logits).all()

    print(json.dumps({
        "opencv": cv2.__version__,
        "threads": 1,
        "detector": detection_timing,
        "embedding": embedding_timing,
        "classifier": classification_timing,
    }, indent=2))


if __name__ == "__main__":
    main()
