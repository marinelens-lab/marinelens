"""Train/resume any of the three fixed families; persist the complete invocation."""

import argparse
import json
import os
import subprocess
import sys
from datetime import datetime, timezone
from pathlib import Path
import yaml

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from algorithm.adapters import MODELS, environment, load, sha256


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--model", choices=MODELS, required=True)
    p.add_argument("--data", type=Path, required=True)
    p.add_argument("--init-dir", type=Path, default=Path("weights/init"))
    p.add_argument(
        "--recipe",
        type=Path,
        default=Path(__file__).resolve().parents[1] / "configs/train.yaml",
    )
    p.add_argument("--project", type=Path, default=Path("runs/train"))
    p.add_argument("--name")
    p.add_argument("--device", default="cpu")
    p.add_argument("--epochs", type=int)
    p.add_argument("--batch", type=int)
    p.add_argument("--workers", type=int)
    p.add_argument("--imgsz", type=int)
    p.add_argument("--seed", type=int)
    p.add_argument("--resume", type=Path)
    p.add_argument("--smoke", action="store_true")
    args = p.parse_args()
    if not args.data.is_file():
        p.error("dataset YAML missing")
    if args.resume:
        if not args.resume.is_file():
            p.error("resume checkpoint missing")
        model = load(args.model, args.resume)
        model.train(resume=True, device=args.device)
        return
    recipe = yaml.safe_load(args.recipe.read_text())
    config = {**recipe["common"], **recipe[args.model]}
    for key in ("epochs", "batch", "workers", "imgsz", "seed"):
        if getattr(args, key) is not None:
            config[key] = getattr(args, key)
    if args.smoke:
        config.update(
            epochs=1,
            batch=args.batch if args.batch is not None else 1,
            workers=args.workers if args.workers is not None else 0,
            imgsz=args.imgsz or 160,
            amp=False,
            plots=False,
        )
    init = args.init_dir / MODELS[args.model][1]
    if not init.is_file():
        p.error("download official initialization first: " + str(init))
    config.update(
        data=str(args.data.resolve()),
        device=args.device,
        project=str(args.project.resolve()),
        name=args.name
        or args.model + ("-smoke" if args.smoke else "-seed" + str(config["seed"])),
        exist_ok=False,
    )
    # Do not overwrite an earlier experiment. Keep metadata next to Ultralytics run directory.
    output = Path(config["project"]) / config["name"]
    if output.exists():
        p.error("Run directory exists; resume explicitly or choose another name")
    args.project.mkdir(parents=True, exist_ok=True)
    try:
        commit = subprocess.check_output(
            ["git", "rev-parse", "HEAD"],
            cwd=Path(__file__).resolve().parents[1],
            text=True,
        ).strip()
    except subprocess.CalledProcessError:
        commit = "unknown"
    dirty = bool(
        subprocess.check_output(
            ["git", "status", "--porcelain"],
            cwd=Path(__file__).resolve().parents[1],
            text=True,
        ).strip()
    )
    purpose = (
        "smoke"
        if args.smoke or args.data.stem.endswith("_smoke")
        else "pilot" if args.data.stem.endswith("_pilot") else "formal"
    )
    dataset_file = args.data.resolve().parent / "dataset_version.json"
    if purpose == "formal" and not dataset_file.is_file():
        p.error("run scripts/data_manifest.py first to lock dataset version")
    metadata = {
        "model_id": args.model,
        "purpose": purpose,
        "dataset": (
            json.loads(dataset_file.read_text()) if dataset_file.is_file() else None
        ),
        "config": config,
        "initialization": {
            "file": init.name,
            "sha256": sha256(init),
            "source": "https://github.com/ultralytics/assets/releases/tag/v8.3.0",
        },
        "created_at": datetime.now(timezone.utc).isoformat(),
        "environment": environment(args.device),
        "git_commit": commit,
        "git_dirty": dirty,
        "entry_sha256": sha256(Path(__file__)),
        "recipe_sha256": sha256(args.recipe),
        "smoke_only": args.smoke,
    }
    (args.project / (config["name"] + ".invocation.json")).write_text(
        json.dumps(metadata, indent=2) + "\n"
    )
    os.environ.setdefault("OMP_NUM_THREADS", "4")
    model = load(args.model, init)
    model.train(**config)
    print("Actual run directory:", model.trainer.save_dir)
    print(
        "Resume: python scripts/train.py --model",
        args.model,
        "--data",
        args.data,
        "--device",
        args.device,
        "--resume",
        model.trainer.save_dir / "weights/last.pt",
    )


if __name__ == "__main__":
    main()
