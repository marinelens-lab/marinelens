"""Validate an exported RUOD split; emit a portable, content-addressed version."""

import argparse
import csv
import hashlib
import json
import sys
from collections import Counter, defaultdict
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from algorithm.adapters import CLASSES, sha256
from PIL import Image


def audit(root, full=False):
    rows = list(csv.DictReader((root / "manifest.csv").open(encoding="utf-8-sig")))
    selected = [r for r in rows if r["split"]]
    hashes, groups = defaultdict(set), defaultdict(set)
    counts, boxes = Counter(), Counter()
    for row in selected:
        split = row["split"]
        assert split in ("train", "val", "test")
        image = root / "images" / split / row["file_name"]
        label = root / "labels" / split / (Path(row["file_name"]).stem + ".txt")
        assert image.is_file() and label.is_file(), row["file_name"]
        targets = label.read_text().splitlines()
        assert len(targets) == int(row["boxes"])
        for target in targets:
            cls, x, y, w, h = map(float, target.split())
            assert cls.is_integer() and 0 <= cls < 10 and w > 0 and h > 0
            assert 0 <= x <= 1 and 0 <= y <= 1 and w <= 1 and h <= 1
            assert (
                x - w / 2 >= -1e-5
                and y - h / 2 >= -1e-5
                and x + w / 2 <= 1 + 1e-5
                and y + h / 2 <= 1 + 1e-5
            )
        if full:
            assert sha256(image) == row["sha256"], str(image)
            with Image.open(image) as im:
                assert im.size == (int(row["width"]), int(row["height"]))
                im.verify()
        hashes[row["sha256"]].add(split)
        groups[row["source_group"]].add(split)
        counts[split] += 1
        boxes[split] += len(targets)
    assert all(len(v) == 1 for v in hashes.values()), "exact duplicate leakage"
    assert all(len(v) == 1 for v in groups.values()), "source-group leakage"
    for split in ("train", "val", "test"):
        coco = json.loads(
            (root / "annotations" / f"instances_{split}.json").read_text()
        )
        assert {c["id"]: c["name"] for c in coco["categories"]} == dict(
            enumerate(CLASSES, 1)
        )
        assert (
            len(coco["images"]) == counts[split]
            and len(coco["annotations"]) == boxes[split]
        )
        assert not any(
            a.get("iscrowd", 0) or a.get("ignore", 0) for a in coco["annotations"]
        )
    # Include labels and COCO annotations in fingerprint, not machine-specific paths.
    entries = sorted(
        (
            r["split"],
            r["file_name"],
            r["sha256"],
            r["source_group"],
            sha256(root / "labels" / r["split"] / (Path(r["file_name"]).stem + ".txt")),
        )
        for r in selected
    )
    annotations = {
        s: sha256(root / "annotations" / f"instances_{s}.json")
        for s in ("train", "val", "test")
    }
    digest = hashlib.sha256(
        json.dumps(
            {"entries": entries, "annotations": annotations},
            sort_keys=True,
            separators=(",", ":"),
        ).encode()
    ).hexdigest()
    result = {
        "id": "ruod10-" + digest[:16],
        "name": "RUOD 十类固定测试集",
        "fingerprint": digest,
        "metadata": {
            "classes": list(CLASSES),
            "seed": 2026,
            "images": dict(counts),
            "boxes": dict(boxes),
            "annotations_sha256": annotations,
            "split_policy": "official test kept; train duplicates/test overlaps/damaged images excluded; grouped train/val 80/20",
            "source": "https://github.com/xiaoDetection/RUOD",
        },
    }
    (root / "dataset_version.json").write_text(
        json.dumps(result, ensure_ascii=False, indent=2) + "\n"
    )
    return result


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--data", type=Path, required=True)
    p.add_argument("--full", action="store_true", help="Rehash and verify every image")
    args = p.parse_args()
    print(
        json.dumps(audit(args.data.resolve(), args.full), ensure_ascii=False, indent=2)
    )
