#!/usr/bin/env python3
"""Corroborate fixture outputs with ONNX Runtime CPU on the host."""
import json
from pathlib import Path

import numpy as np
import onnxruntime as ort
from PIL import Image

ROOT = Path(__file__).resolve().parents[1] / "app/src/aiProbe/model-sets"


def session(scope, model):
    options = ort.SessionOptions()
    options.intra_op_num_threads = 1
    options.inter_op_num_threads = 1
    options.enable_cpu_mem_arena = False
    options.enable_mem_pattern = False
    options.use_deterministic_compute = True
    options.log_severity_level = 3
    return ort.InferenceSession(
        ROOT / scope / "ai/models" / model, options, providers=["CPUExecutionProvider"]
    )


def image(scope, name, resize, bgr=False):
    ext = ".jpg" if scope in ("detection", "labels") else ".png"
    with Image.open(ROOT / scope / "ai/fixtures" / (name + ext)) as source:
        pixels = np.array(source.resize(resize, Image.Resampling.BILINEAR), dtype=np.float32)
    return pixels[:, :, ::-1] if bgr else pixels


def run(runtime, pixels, outputs=None):
    return runtime.run(outputs, {runtime.get_inputs()[0].name: pixels.transpose(2, 0, 1)[None]})


def edit_distance(expected, actual):
    previous = list(range(len(actual) + 1))
    for row, value in enumerate(expected, start=1):
        current = [row]
        for index, token in enumerate(actual):
            current.append(min(previous[index] + (token != value), current[-1] + 1, previous[index + 1] + 1))
        previous = current
    return previous[-1]


def ocr():
    scope = "ocr"
    runtime = session(scope, "ocr.onnx")
    expected = ("LUMA PHOTOS", "Invoice 12345", "Read offline!", "Gallery at 120 Hz")
    dictionary = [""] + (ROOT / scope / "ai/models/ocr-characters.txt").read_text().splitlines() + [" "]
    predicted = []
    for index in range(len(expected)):
        pixels = image(scope, f"text-{index}", (308, 48), bgr=True)
        padded = np.zeros((48, 320, 3), dtype=np.float32)
        padded[:, :308] = (pixels - 127.5) / 127.5
        steps = run(runtime, padded)[0][0].argmax(axis=1)
        decoded = "".join(dictionary[token] for step, token in enumerate(steps)
                          if token and (step == 0 or token != steps[step - 1]))
        predicted.append(decoded.strip())
    pairs = zip(expected, predicted, strict=True)
    counts = list((edit_distance(want, got), edit_distance(want.split(), got.split())) for want, got in pairs)
    return {
        "expected": expected, "actual": predicted,
        "character_error_rate": sum(x[0] for x in counts) / sum(map(len, expected)),
        "word_error_rate": sum(x[1] for x in counts) / sum(len(x.split()) for x in expected),
    }


def iou(box, reference):
    left, top, right, bottom = box
    r_left, r_top, r_right, r_bottom = reference
    cross = max(0, min(right, r_right) - max(left, r_left)) * max(0, min(bottom, r_bottom) - max(top, r_top))
    return cross / ((right-left)*(bottom-top) + (r_right-r_left)*(r_bottom-r_top) - cross) if cross else 0


def detect_boxes(runtime, pixels):
    names = [f"{kind}_{stride}" for stride in (8, 16, 32) for kind in ("cls", "obj", "bbox")]
    tensors = run(runtime, pixels, names)
    proposals = []
    for level, stride in enumerate((8, 16, 32)):
        cls, obj, positions = (tensor[0] for tensor in tensors[level * 3:level * 3 + 3])
        grid = 640 // stride
        confidence = np.sqrt(np.clip(cls[:, 0], 0, 1) * np.clip(obj[:, 0], 0, 1))
        for cell in np.flatnonzero(confidence >= 0.65):
            cx, cy, w, h = positions[cell]
            x, y = cell % grid + cx, cell // grid + cy
            half_w, half_h = np.exp(w) / 2, np.exp(h) / 2
            box = ((x-half_w)/grid, (y-half_h)/grid, (x+half_w)/grid, (y+half_h)/grid)
            if iou(box, (0, 0, 1, 1)):
                proposals.append((float(confidence[cell]), box))
    kept = []
    for _, box in sorted(proposals, key=lambda item: -item[0])[:200]:
        if all(iou(box, previous) <= 0.3 for previous in kept):
            kept.append(box)
        if len(kept) >= 16:
            break
    return kept


def detection():
    scope = "detection"
    runtime = session(scope, "yunet.onnx")
    references = {"portrait-a": (0.33, 0.13, 0.54, 0.34), "portrait-b": (0.30, 0.24, 0.72, 0.58)}
    boxes = {name: detect_boxes(runtime, image(scope, name, (640, 640), bgr=True)) for name in references}
    blank = detect_boxes(runtime, np.zeros((640, 640, 3), dtype=np.float32))
    overlaps = {name: float(max((iou(box, references[name]) for box in group), default=0))
                for name, group in boxes.items()}
    true_positive = sum(value >= 0.5 for value in overlaps.values())
    return {
        "positives": {name: len(group) for name, group in boxes.items()}, "empty_frame_detections": len(blank),
        "iou": overlaps, "precision": true_positive / max(1, sum(map(len, boxes.values())) + len(blank)),
        "recall": true_positive / len(references),
    }


def cosine(first, second):
    return float(first @ second / (np.linalg.norm(first) * np.linalg.norm(second)))


def embeddings():
    scope = "embedding"
    runtime = session(scope, "sface.onnx")
    first, same, other = (run(runtime, image(scope, name, (112, 112)))[0][0]
                          for name in ("face-a", "face-a-flip", "face-b"))
    return {"same_source_cosine": cosine(first, same), "different_subject_cosine": cosine(first, other)}


def labels():
    scope = "labels"
    runtime = session(scope, "mobilenet.onnx")
    dictionary = (ROOT / scope / "ai/models/imagenet-labels.txt").read_text().splitlines()
    expected = {
        "cat": {"Egyptian cat", "tabby", "tiger cat"}, "coffee": {"espresso", "cup", "coffee mug"},
        "rocket": {"projectile", "missile", "space shuttle"},
    }

    def scores(name):
        pixels = image(scope, name, (224, 224))
        mean = np.array((0.485, 0.456, 0.406), dtype=np.float32)
        std = np.array((0.229, 0.224, 0.225), dtype=np.float32)
        return run(runtime, (pixels / 255 - mean) / std)[0][0]

    gallery = {name: scores(name) for name in expected}
    predicted = {name: dictionary[float_scores.argmax()] for name, float_scores in gallery.items()}
    hits = sum(label in expected[name] for name, label in predicted.items())
    retrieved = {}
    for name in gallery:
        query = scores(name + "-flip")
        retrieved[name] = max(gallery, key=lambda candidate: cosine(query, gallery[candidate]))
    return {
        "predictions": predicted, "top1": hits, "sample_count": len(expected),
        "image_only_retrieval": retrieved, "recall_at_1": sum(name == match for name, match in retrieved.items()),
    }


if __name__ == "__main__":
    print(json.dumps({
        "onnxruntime": ort.__version__, "provider": "CPUExecutionProvider",
        "ocr": ocr(), "detection": detection(), "embedding": embeddings(), "labels": labels(),
    }, indent=2, ensure_ascii=False))
