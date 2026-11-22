"""CPU/GPU initialization checks. COCO predictions are NOT RUOD detection results."""

import argparse
import json
import sys
from pathlib import Path
import cv2
import torch
from ultralytics.nn.tasks import DetectionModel, RTDETRDetectionModel

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from algorithm.adapters import CLASSES, MODELS, environment, load, predict, sha256


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--init-dir", type=Path, required=True)
    p.add_argument("--image", type=Path, required=True)
    p.add_argument("--output", type=Path, required=True)
    p.add_argument("--device", default="cpu")
    args = p.parse_args()
    torch.set_num_threads(4)
    image = cv2.imread(str(args.image))
    if image is None:
        p.error("cannot decode image")
    output = {
        "purpose": "initialization/CPU compatibility only; COCO predictions never imported into business data",
        "environment": environment(args.device),
        "image_sha256": sha256(args.image),
        "models": [],
    }
    for mid, (adapter, filename) in MODELS.items():
        path = args.init_dir / filename
        model = load(mid, path)
        cls = RTDETRDetectionModel if adapter == "RTDETR" else DetectionModel
        ruod_head = cls(cfg=model.model.yaml, nc=10, verbose=False)
        ruod_head.names = dict(enumerate(CLASSES))
        construct = {
            "nc": ruod_head.yaml["nc"],
            "classes": list(ruod_head.names.values()),
            "parameters": sum(p.numel() for p in ruod_head.parameters()),
        }
        del ruod_head
        predict(model, image, device=args.device, imgsz=160)
        boxes, elapsed = predict(model, image, device=args.device, imgsz=160)
        output["models"].append(
            {
                "model_id": mid,
                "adapter": adapter,
                "initialization_sha256": sha256(path),
                "ten_class_construction": construct,
                "coco_predictions": len(boxes),
                "cpu_check_imgsz": 160,
                "processing_ms": elapsed,
                "status": "passed",
            }
        )
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(json.dumps(output, indent=2, ensure_ascii=False) + "\n")
        print(mid, "passed", elapsed, "ms", flush=True)
    print(args.output)


if __name__ == "__main__":
    main()
