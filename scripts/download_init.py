"""Fetch fixed official initialization assets (never production RUOD weights)."""

import argparse
import json
import subprocess
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from algorithm.adapters import MODELS, load, sha256


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--output", type=Path, required=True)
    args = p.parse_args()
    args.output.mkdir(parents=True, exist_ok=True)
    manifest = []
    for mid, (_, name) in MODELS.items():
        path = args.output / name
        url = "https://github.com/ultralytics/assets/releases/download/v8.3.0/" + name
        if not path.exists():
            partial = path.with_suffix(".part")
            subprocess.run(
                ["curl", "-fL", "--retry", "3", "-C", "-", "-o", str(partial), url],
                check=True,
            )
            load(mid, partial) if partial.suffix == ".pt" else None
            partial.rename(path)
        load(mid, path)
        manifest.append(
            {
                "model_id": mid,
                "filename": name,
                "sha256": sha256(path),
                "url": url,
                "purpose": "COCO pretrained initialization only",
            }
        )
    (args.output / "initialization_manifest.json").write_text(
        json.dumps(manifest, indent=2) + "\n"
    )
    print(json.dumps(manifest, indent=2))


if __name__ == "__main__":
    main()
