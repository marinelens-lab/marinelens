"""The only place that knows the Ultralytics model-family interfaces."""

import hashlib
import platform
import time
from pathlib import Path

import numpy as np
import torch
from ultralytics import RTDETR, YOLO, __version__ as ultra_version

CLASSES = (
    "holothurian",
    "echinus",
    "scallop",
    "starfish",
    "fish",
    "corals",
    "diver",
    "cuttlefish",
    "turtle",
    "jellyfish",
)
CHINESE = (
    "海参",
    "海胆",
    "扇贝",
    "海星",
    "鱼类",
    "珊瑚",
    "潜水员",
    "乌贼/墨鱼",
    "海龟",
    "水母",
)
MODELS = {
    "yolov8s": ("YOLO", "yolov8s.pt"),
    "yolo11s": ("YOLO", "yolo11s.pt"),
    "rtdetr-l": ("RTDETR", "rtdetr-l.pt"),
}
ADAPTERS = {"YOLO": YOLO, "RTDETR": RTDETR}


def sha256(path):
    h = hashlib.sha256()
    with Path(path).open("rb") as f:
        for block in iter(lambda: f.read(1024 * 1024), b""):
            h.update(block)
    return h.hexdigest()


def model_adapter(model_id, adapter=None):
    if model_id in MODELS:
        expected = MODELS[model_id][0]
        if adapter is not None and adapter != expected:
            raise ValueError(f"{model_id} requires the {expected} adapter")
        return expected
    if adapter not in ADAPTERS:
        raise ValueError(f"{model_id} requires an explicit YOLO or RTDETR adapter")
    return adapter


def load(model_id, weights, adapter=None):
    return ADAPTERS[model_adapter(model_id, adapter)](str(weights))


def environment(device="cpu"):
    cuda = str(device) != "cpu" and torch.cuda.is_available()
    return {
        "python": platform.python_version(),
        "torch": torch.__version__,
        "ultralytics": ultra_version,
        "device": str(device),
        "hardware": (
            torch.cuda.get_device_name(0)
            if cuda
            else platform.processor() or platform.machine()
        ),
        "platform": platform.platform(),
        "cuda_runtime": torch.version.cuda,
        "threads": torch.get_num_threads(),
    }


def predict(model, image_bgr, *, device="cpu", conf=0.25, imgsz=640, max_det=100):
    """In-memory BGR -> pixel xyxy; wall time includes preprocess, forward, postprocess.

    Caller warms the predictor and decodes images outside the timed region. Native
    family postprocessing is retained (YOLO NMS, RT-DETR query output).
    """
    cuda = str(device) != "cpu" and torch.cuda.is_available()
    if cuda:
        torch.cuda.synchronize()
    start = time.perf_counter()
    result = model.predict(
        source=image_bgr,
        device=device,
        conf=conf,
        iou=0.7,
        imgsz=imgsz,
        half=False,
        batch=1,
        rect=False,
        max_det=max_det,
        verbose=False,
    )[0]
    # Materialize tensors before stopping the clock; no delayed device transfer.
    raw = (
        result.boxes.data.detach().cpu().numpy()
        if result.boxes is not None
        else np.empty((0, 6))
    )
    if cuda:
        torch.cuda.synchronize()
    elapsed = (time.perf_counter() - start) * 1000
    raw = sorted(raw, key=lambda row: -float(row[4]))[:max_det]
    h, w = image_bgr.shape[:2]
    boxes = []
    for i, row in enumerate(raw):
        if float(row[4]) < conf:
            continue
        cls = int(row[5])
        names = result.names
        xyxy = [float(np.clip(row[j], 0, w if j % 2 == 0 else h)) for j in range(4)]
        if xyxy[2] <= xyxy[0] or xyxy[3] <= xyxy[1]:
            continue
        boxes.append(
            {
                "id": str(i),
                "class_id": cls,
                "class_name": names[cls],
                "confidence": float(row[4]),
                "xyxy": xyxy,
                "source": "model",
            }
        )
    return boxes, elapsed
