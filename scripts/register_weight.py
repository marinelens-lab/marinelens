"""Validate a fine-tuned checkpoint and atomically register it for the inference service."""

import argparse
import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from algorithm.adapters import ADAPTERS, CLASSES, model_adapter, sha256
from algorithm.registration import stage, activate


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
        document = json.loads(args.evaluation.read_text())
        e = document["evaluation"]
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
        document = {"schema_version": 1, "weight": {**w, "model_id": args.model}}
    model_id = e["model_id"]
    try:
        adapter = model_adapter(
            model_id, args.adapter or e.get("metadata", {}).get("adapter")
        )
    except ValueError as exc:
        p.error(str(exc))
    root = args.model_dir.resolve()
    root.mkdir(parents=True, exist_ok=True)
    # Single offline CLI operator; do not run alongside registration/import jobs.
    # Share the same validated publication and immutable history as the admin UI.
    try:
        with args.weights.open("rb") as stream:
            checked = stage(root, stream, document, model_id, adapter)
        activate(root, checked["stage_id"])
    except (ValueError, KeyError, TypeError, AttributeError, OSError) as exc:
        p.error(str(exc))
    print(root / "registry.json")
    print("Weight metadata import bundle:", root / (w["id"] + ".weight.json"))


if __name__ == "__main__":
    main()
