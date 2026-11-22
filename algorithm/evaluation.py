"""COCO AP and a separate fixed-confidence, one-to-one P/R implementation."""

import copy
import json
from collections import defaultdict

import numpy as np
from pycocotools.coco import COCO
from pycocotools.cocoeval import COCOeval

PROTOCOL = {
    "ap": {
        "implementation": "pycocotools==2.0.11",
        "iou": [0.5, 0.55, 0.6, 0.65, 0.7, 0.75, 0.8, 0.85, 0.9, 0.95],
        "recall_points": 101,
        "conf_min": 0.001,
        "max_dets": 100,
        "area": "all",
        "categories": list(range(1, 11)),
        "postprocess": {
            "YOLO": "native class-aware NMS IoU 0.7",
            "RTDETR": "native query output; no NMS",
        },
    },
    "working_point": {
        "confidence": 0.25,
        "match_iou": 0.5,
        "matching": "per image/class; descending confidence; best unmatched IoU >= threshold",
        "aggregation": "micro",
    },
    "timing": {
        "input": 640,
        "precision": "FP32",
        "batch": 1,
        "rect": False,
        "includes": [
            "preprocess",
            "forward",
            "native postprocess",
            "materialize outputs",
        ],
        "excludes": [
            "disk read",
            "image decode",
            "model load",
            "warmup",
            "upload",
            "queue",
        ],
    },
    "coordinates": "COCO category_id=internal+1; bbox=[x,y,width,height] original pixels",
}


def iou(a, b):
    x = max(a[0], b[0])
    y = max(a[1], b[1])
    right = min(a[0] + a[2], b[0] + b[2])
    bottom = min(a[1] + a[3], b[1] + b[3])
    inter = max(0, right - x) * max(0, bottom - y)
    union = a[2] * a[3] + b[2] * b[3] - inter
    return inter / union if union else 0.0


def fixed_pr(ground_truth, predictions, confidence=0.25, match_iou=0.5, max_dets=100):
    truth = defaultdict(list)
    pred = defaultdict(list)
    for a in ground_truth["annotations"]:
        if a.get("iscrowd") or a.get("ignore"):
            raise ValueError(
                "This protocol requires audited non-crowd, non-ignored annotations"
            )
        truth[(a["image_id"], a["category_id"])].append(a["bbox"])
    for p in predictions:
        if p["score"] >= confidence:
            pred[p["image_id"]].append(p)
    tp = fp = 0
    for image_id, items in pred.items():
        matched = defaultdict(set)
        for p in sorted(items, key=lambda x: -x["score"])[:max_dets]:
            candidates = truth[(image_id, p["category_id"])]
            available = [
                (iou(p["bbox"], box), j)
                for j, box in enumerate(candidates)
                if j not in matched[p["category_id"]]
            ]
            best = max(available, default=(0, -1))
            if best[0] >= match_iou:
                tp += 1
                matched[p["category_id"]].add(best[1])
            else:
                fp += 1
    total = sum(len(v) for v in truth.values())
    reasons = {}
    if not tp + fp:
        reasons["precision"] = "no predictions at working confidence"
    if not total:
        reasons["recall"] = "no ground-truth targets in evaluated set"
    return {
        "precision": tp / (tp + fp) if tp + fp else None,
        "recall": tp / total if total else None,
        "tp": tp,
        "fp": fp,
        "fn": total - tp,
        "missing_reasons": reasons,
    }


def evaluate_coco(ground_truth, predictions):
    coco = COCO()
    coco.dataset = copy.deepcopy(ground_truth)
    coco.createIndex()
    if predictions:
        dt = coco.loadRes(predictions)
    else:
        dt = COCO()
        dt.dataset = {
            "images": copy.deepcopy(ground_truth["images"]),
            "categories": copy.deepcopy(ground_truth["categories"]),
            "annotations": [],
        }
        dt.createIndex()
    evaluator = COCOeval(coco, dt, "bbox")
    evaluator.params.catIds = list(range(1, 11))
    evaluator.params.maxDets = [1, 10, 100]
    evaluator.params.imgIds = sorted(i["id"] for i in ground_truth["images"])
    evaluator.evaluate()
    evaluator.accumulate()
    precision = evaluator.eval[
        "precision"
    ]  # T,R,K,A,M; -1 means no valid ground truth.

    def average(array):
        valid = array[array >= 0]
        return float(valid.mean()) if valid.size else None

    metrics = {
        "map50": average(precision[0, :, :, 0, -1]),
        "map50_95": average(precision[:, :, :, 0, -1]),
        "per_class_ap": {str(i): average(precision[:, :, i, 0, -1]) for i in range(10)},
    }
    work = fixed_pr(ground_truth, predictions)
    metrics.update({k: work[k] for k in ("precision", "recall", "missing_reasons")})
    for key in ("map50", "map50_95"):
        if metrics[key] is None:
            metrics["missing_reasons"][key] = "no evaluated category with ground truth"
    for c, v in metrics["per_class_ap"].items():
        if v is None:
            metrics["missing_reasons"]["ap_" + c] = "category has no ground truth"
    return metrics, {k: work[k] for k in ("tp", "fp", "fn")}
