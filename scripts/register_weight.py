"""Validate a fine-tuned checkpoint and atomically register it for the inference service."""

import argparse
import json
import os
import re
import shutil
import sys
import tempfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from algorithm.adapters import ADAPTERS, CLASSES, load, model_adapter, sha256


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--evaluation", type=Path)
    p.add_argument("--training-metadata", type=Path)
    p.add_argument("--model")
    p.add_argument("--adapter", choices=ADAPTERS)
    p.add_argument("--weight-version")
    p.add_argument("--weights", type=Path, required=True)
    p.add_argument("--model-dir", type=Path, required=True)
    args = p.parse_args()
    if args.evaluation:
        e = json.loads(args.evaluation.read_text())["evaluation"]
        w = e["weight"]
        if e["metadata"]["provenance"] != "real":
            p.error(
                "Only full real training/evaluation can register production weights"
            )
    else:
        if not (args.training_metadata and args.model and args.weight_version):
            p.error(
                "provide --evaluation OR --training-metadata --model --weight-version"
            )
        train = json.loads(args.training_metadata.read_text())
        if (
            train.get("smoke_only")
            or train.get("purpose") != "formal"
            or train.get("model_id") != args.model
        ):
            p.error(
                "Only full real training/evaluation can register production weights"
            )
        w = {
            "id": args.model + "-" + args.weight_version,
            "version": args.weight_version,
            "sha256": sha256(args.weights),
            "metadata": {"training": train, "classes": list(CLASSES)},
        }
        e = {"model_id": args.model, "weight": w}
    model_id = e["model_id"]
    if (
        not re.fullmatch(r"[a-z0-9][a-z0-9_.-]{0,59}", model_id)
        or model_id.startswith("fixture-")
        or not re.fullmatch(r"[a-zA-Z0-9_.-]{1,100}", w["id"])
        or not re.fullmatch(r"[a-zA-Z0-9_.-]{1,80}", w["version"])
    ):
        p.error("invalid model/artifact/version identifier")
    try:
        adapter = model_adapter(model_id, args.adapter or e.get("metadata", {}).get("adapter"))
    except ValueError as exc:
        p.error(str(exc))
    if sha256(args.weights) != w["sha256"]:
        p.error("checkpoint SHA256 mismatch")
    model = load(model_id, args.weights, adapter)
    if list(model.names.values()) != list(CLASSES):
        p.error("COCO initialization cannot be registered as underwater model")
    root = args.model_dir.resolve()
    root.mkdir(parents=True, exist_ok=True)
    target = root / (w["id"] + ".pt")
    if target.exists() and sha256(target) != w["sha256"]:
        p.error("refuse to overwrite another artifact version")
    if not target.exists():
        with tempfile.NamedTemporaryFile(dir=root, delete=False) as tmp:
            tmp_path = Path(tmp.name)
        shutil.copyfile(args.weights, tmp_path)
        os.replace(tmp_path, target)
    registry = root / "registry.json"
    doc = (
        json.loads(registry.read_text())
        if registry.exists()
        else {"schema_version": 1, "models": []}
    )
    entry = {
        "model_id": model_id,
        "adapter": adapter,
        "weight_version": w["version"],
        "artifact": target.name,
        "sha256": w["sha256"],
        "classes": list(CLASSES),
        "provenance": "ruod-finetuned",
    }
    # Single CLI operator. Stop concurrent registration/import jobs during replacement.
    doc["models"] = [
        item for item in doc["models"] if item["model_id"] != e["model_id"]
    ] + [entry]
    with tempfile.NamedTemporaryFile(
        mode="w", encoding="utf-8", dir=root, delete=False
    ) as tmp:
        json.dump(doc, tmp, ensure_ascii=False, indent=2)
        tmp.write("\n")
        tmp_path = Path(tmp.name)
    os.replace(tmp_path, registry)
    bundle = root / (w["id"] + ".weight.json")
    bundle.write_text(
        json.dumps(
            {"schema_version": 1, "weight": {**w, "model_id": e["model_id"]}},
            ensure_ascii=False,
            indent=2,
        )
        + "\n"
    )
    print(registry)
    print("Weight metadata import bundle:", bundle)


if __name__ == "__main__":
    main()
