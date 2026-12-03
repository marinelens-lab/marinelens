"""Unified offline RUOD evaluation and comparable in-memory latency benchmark."""

import argparse
import copy
import hashlib
import json
import platform
import random
import re
import subprocess
import sys
from datetime import datetime, timezone
from pathlib import Path
import cv2
import torch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from algorithm.adapters import ADAPTERS, CLASSES, environment, load, model_adapter, predict, sha256
from algorithm.evaluation import PROTOCOL, evaluate_coco


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--model", required=True)
    p.add_argument("--adapter", choices=ADAPTERS)
    p.add_argument("--weights", type=Path, required=True)
    p.add_argument("--weight-version", required=True)
    p.add_argument("--data", type=Path, required=True)
    p.add_argument("--output", type=Path, required=True)
    p.add_argument("--device", default="cpu")
    p.add_argument("--threads", type=int, default=4)
    p.add_argument("--warmup", type=int, default=10)
    p.add_argument("--timing-samples", type=int, default=200)
    p.add_argument("--repetitions", type=int, default=3)
    p.add_argument(
        "--limit",
        type=int,
        help="Smoke only: imported as smoke, never a real leaderboard",
    )
    p.add_argument("--training-metadata", type=Path, required=True)
    p.add_argument("--run-id", required=True)
    args = p.parse_args()
    if not re.fullmatch(r"[a-z0-9][a-z0-9_.-]{0,59}", args.model) or args.model.startswith("fixture-"):
        p.error("invalid model identifier")
    try:
        adapter = model_adapter(args.model, args.adapter)
    except ValueError as exc:
        p.error(str(exc))
    torch.set_num_threads(args.threads)
    if args.output.exists():
        p.error("output already exists; choose a new evaluation run")
    if args.warmup < 1 or args.timing_samples < 1 or args.repetitions < 1:
        p.error("positive timing settings required")
    data = args.data.resolve()
    version = json.loads((data / "dataset_version.json").read_text())
    gt = json.loads((data / "annotations/instances_test.json").read_text())
    assert {c["id"]: c["name"] for c in gt["categories"]} == dict(enumerate(CLASSES, 1))
    if args.limit:
        gt["images"] = sorted(gt["images"], key=lambda i: i["id"])[: args.limit]
        ids = {i["id"] for i in gt["images"]}
        gt["annotations"] = [a for a in gt["annotations"] if a["image_id"] in ids]
    model = load(args.model, args.weights, adapter)
    if list(model.names.values()) != list(CLASSES):
        p.error("evaluation requires a RUOD ten-class trained checkpoint")
    images = sorted(gt["images"], key=lambda i: i["id"])
    first = cv2.imread(str(data / "images/test" / images[0]["file_name"]))
    for _ in range(args.warmup):
        predict(model, first, device=args.device)
    predictions = []
    for index, image in enumerate(images):
        bgr = cv2.imread(str(data / "images/test" / image["file_name"]))
        if bgr is None:
            raise ValueError("image decode failed: " + image["file_name"])
        boxes, _ = predict(model, bgr, device=args.device, conf=0.001)
        for box in boxes:
            x1, y1, x2, y2 = box["xyxy"]
            predictions.append(
                {
                    "image_id": image["id"],
                    "category_id": box["class_id"] + 1,
                    "bbox": [x1, y1, x2 - x1, y2 - y1],
                    "score": box["confidence"],
                }
            )
        if index % 100 == 0:
            print(f"AP predictions {index+1}/{len(images)}", flush=True)
    metrics, working_counts = evaluate_coco(gt, predictions)
    sample = random.Random(2026).sample(images, min(args.timing_samples, len(images)))
    latencies = []
    # Decode outside the measured region. Fixed manifest and repetitions for every family.
    for image in sample:
        bgr = cv2.imread(str(data / "images/test" / image["file_name"]))
        for repetition in range(args.repetitions):
            _, elapsed = predict(model, bgr, device=args.device, conf=0.25)
            latencies.append(
                {"image_id": image["id"], "repetition": repetition, "ms": elapsed}
            )
    metrics["latency_ms"] = sum(t["ms"] for t in latencies) / len(latencies)
    env = environment(args.device)
    if args.device == "cpu":
        try:
            env["hardware"] = next(
                line.split(":", 1)[1].strip()
                for line in Path("/proc/cpuinfo").read_text().splitlines()
                if line.startswith("model name")
            )
        except (OSError, StopIteration):
            pass
    conditions = {
        **env,
        "imgsz": 640,
        "precision": "FP32",
        "batch": 1,
        "warmup": args.warmup,
        "repetitions": args.repetitions,
        "sample_ids": sorted(i["id"] for i in sample),
        "work_confidence": 0.25,
        "max_det": 100,
    }
    try:
        commit = subprocess.check_output(
            ["git", "rev-parse", "HEAD"],
            cwd=Path(__file__).resolve().parents[1],
            text=True,
        ).strip()
    except subprocess.CalledProcessError:
        commit = "unknown"
    train = json.loads(args.training_metadata.read_text())
    digest = sha256(args.weights)
    if train.get("model_id") != args.model:
        p.error("training metadata model identity mismatch")
    if (
        train.get("dataset") is not None
        and train["dataset"]["fingerprint"] != version["fingerprint"]
    ):
        p.error("training/evaluation dataset fingerprint mismatch")
    source_root = Path(__file__).resolve().parents[1]
    code_files = ("algorithm/evaluation.py", "algorithm/adapters.py", "scripts/evaluate.py")
    implementation = {name: sha256(source_root / name) for name in code_files}
    implementation_id = hashlib.sha256(json.dumps(implementation, sort_keys=True).encode()).hexdigest()[:12]
    definition = copy.deepcopy(PROTOCOL)
    definition["implementation_sha256"] = implementation
    definition["preprocess"] = {"YOLO": "square letterbox", "RTDETR": "square scale_fill resize"}
    protocol = {"id": "ruod-coco100-v1-" + implementation_id, "definition": definition}
    bundle = {
        "schema_version": 1,
        "evaluation": {
            "id": args.run_id,
            "model_id": args.model,
            "weight": {
                "id": args.model + "-" + args.weight_version,
                "version": args.weight_version,
                "sha256": digest,
                "metadata": {"training": train, "classes": list(CLASSES)},
            },
            "dataset": version,
            "protocol": protocol,
            "metrics": metrics,
            "metadata": {
                "adapter": adapter,
                "provenance": (
                    "smoke"
                    if args.limit
                    or train.get("smoke_only")
                    or train.get("purpose") != "formal"
                    else "real"
                ),
                "created_at": datetime.now(timezone.utc).isoformat(),
                "timing_conditions": conditions,
                "code_commit": commit,
                "working_counts": working_counts,
                "training_metadata_file": args.training_metadata.name,
                "prediction_count": len(predictions),
                "logs": "See evaluation stdout and training run files",
                "timing_range": PROTOCOL["timing"],
            },
        },
    }
    args.output.mkdir(parents=True)
    for filename, value in [
        ("evaluation.json", bundle),
        ("predictions.coco.json", predictions),
        ("timing.json", latencies),
        ("evaluated_images.json", images),
    ]:
        (args.output / filename).write_text(
            json.dumps(value, ensure_ascii=False, indent=2) + "\n"
        )
    print(json.dumps(metrics, indent=2))
    print("Export:", args.output / "evaluation.json")


if __name__ == "__main__":
    main()
