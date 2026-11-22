"""Convert the official RUOD COCO archive into a fixed ten-class YOLO dataset."""

import argparse
from collections import Counter, defaultdict
from concurrent.futures import ThreadPoolExecutor
import csv
from dataclasses import dataclass, field
import hashlib
import io
import json
import math
import os
from pathlib import Path
import random
import tempfile

import cv2
import numpy as np
from PIL import Image, ImageOps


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
SEED = 2026


@dataclass
class Record:
    official_split: str
    path: Path
    image: dict
    annotations: list = field(default_factory=list)
    tags: list = field(default_factory=list)
    sha256: str = ""
    phash: int = 0
    dhash: int = 0
    thumbnail: np.ndarray | None = None
    small_count: int = 0
    group: str = ""
    split: str = ""
    exclusion: str = ""

    @property
    def name(self):
        return self.path.name

    @property
    def dense(self):
        return len(self.annotations) >= 10

    @property
    def small(self):
        return len(self.annotations) >= 3 and self.small_count * 2 >= len(
            self.annotations
        )


def write_json(path, data):
    path.write_text(
        json.dumps(data, indent=2, ensure_ascii=False) + "\n", encoding="utf-8"
    )


def write_csv(path, columns, rows):
    with path.open("w", encoding="utf-8-sig", newline="") as stream:
        writer = csv.DictWriter(stream, fieldnames=columns)
        writer.writeheader()
        writer.writerows(rows)


def read_records(raw):
    records = {}
    totals = {}
    for split, expected in (("train", 9800), ("test", 4200)):
        document = json.loads(
            (raw / "RUOD_ANN" / f"instances_{split}.json").read_text()
        )
        categories = {
            category["id"]: category["name"] for category in document["categories"]
        }
        if categories != dict(enumerate(CLASSES, 1)):
            raise ValueError(f"Unexpected RUOD categories: {categories}")
        by_id = {}
        for image in document["images"]:
            name = image["file_name"]
            if name != Path(name).name or name in records or image["id"] in by_id:
                raise ValueError(f"Unsafe or duplicate image record: {image}")
            record = Record(split, raw / "RUOD_pic" / split / name, image)
            records[name] = by_id[image["id"]] = record
        actual_files = {
            p.name for p in (raw / "RUOD_pic" / split).iterdir() if p.is_file()
        }
        expected_files = {record.name for record in by_id.values()}
        if len(by_id) != expected or actual_files != expected_files:
            raise ValueError(
                f"{split}: expected {expected} annotated images, found {len(by_id)} records and {len(actual_files)} files. Examples of differences: {sorted(actual_files ^ expected_files)[:8]}"
            )
        seen_ids = set()
        for annotation in document["annotations"]:
            record = by_id[annotation["image_id"]]
            if (
                annotation["id"] in seen_ids
                or annotation["category_id"] not in categories
            ):
                raise ValueError(f"Invalid annotation ID or category: {annotation}")
            if annotation.get("ignore") or annotation.get("iscrowd"):
                raise ValueError(
                    f"Review ignore/crowd policy before exporting: {annotation}"
                )
            seen_ids.add(annotation["id"])
            record.annotations.append(annotation)
        totals[split] = {"images": len(by_id), "boxes": len(seen_ids)}

    for tag in ("blur", "color", "light"):
        sub = json.loads((raw / "Environmet_ANN" / f"instances_{tag}.json").read_text())
        for image in sub["images"]:
            record = records[image["file_name"]]
            if record.official_split != "test":
                raise ValueError(
                    f"Unexpected official environment split for {record.name}"
                )
            record.tags.append(tag)
    return sorted(records.values(), key=lambda record: record.name), totals


def image_fingerprint(record):
    content = record.path.read_bytes()
    record.sha256 = hashlib.sha256(content).hexdigest()
    try:
        with Image.open(io.BytesIO(content)) as image:
            width, height = image.size
            orientation = image.getexif().get(274, 1)
            display_size = (
                (height, width) if orientation in (5, 6, 7, 8) else (width, height)
            )
            expected = (record.image["width"], record.image["height"])
            if expected != display_size:
                return (
                    f"image_size_mismatch: annotation={expected}, image={display_size}"
                )
            if image.format == "JPEG" and not content.endswith(b"\xff\xd9"):
                return "jpeg_missing_end_marker"
            image.draft("L", (96, 96))
            gray = ImageOps.exif_transpose(image).convert("L")
            values = np.asarray(
                gray.resize((32, 32), Image.Resampling.LANCZOS), dtype=np.float32
            )
            coefficients = cv2.dct(values)[:8, :8].reshape(-1)
            bits = (coefficients > np.median(coefficients[1:])).astype(np.uint8)
            bits[0] = 0
            record.phash = int.from_bytes(np.packbits(bits).tobytes(), "big")
            thumb = np.asarray(gray.resize((9, 8), Image.Resampling.LANCZOS))
            record.dhash = int.from_bytes(
                np.packbits(thumb[:, 1:] > thumb[:, :-1]).tobytes(), "big"
            )
            record.thumbnail = np.asarray(
                gray.resize((16, 16), Image.Resampling.LANCZOS), dtype=np.int16
            )
    except (OSError, ValueError) as error:
        return f"decode_error: {error}"
    return ""


def normalize_boxes(record, corrections):
    width, height = record.image["width"], record.image["height"]
    scale = 640 / max(width, height)
    kept = []
    for annotation in record.annotations:
        x, y, w, h = annotation["bbox"]
        if not all(math.isfinite(value) for value in (x, y, w, h)) or w <= 0 or h <= 0:
            raise ValueError(f"Invalid box for {record.name}: {annotation}")
        clipped = [
            max(0, x),
            max(0, y),
            min(width, x + w) - max(0, x),
            min(height, y + h) - max(0, y),
        ]
        if clipped[2] <= 0 or clipped[3] <= 0:
            corrections.append(
                {
                    "image": record.name,
                    "annotation_id": annotation["id"],
                    "original_bbox": annotation["bbox"],
                    "action": "exclude_image: box completely outside",
                }
            )
            record.exclusion = "invalid_box_completely_outside"
            continue
        if clipped != annotation["bbox"]:
            corrections.append(
                {
                    "image": record.name,
                    "annotation_id": annotation["id"],
                    "original_bbox": annotation["bbox"],
                    "bbox": clipped,
                    "action": "clip",
                }
            )
            annotation = {
                **annotation,
                "bbox": clipped,
                "area": clipped[2] * clipped[3],
            }
        if clipped[2] * clipped[3] * scale**2 <= 32**2:
            record.small_count += 1
        kept.append(annotation)
    record.annotations = kept


def group_images(records):
    parents = list(range(len(records)))

    def find(index):
        while parents[index] != index:
            parents[index] = parents[parents[index]]
            index = parents[index]
        return index

    def join(a, b):
        first, second = sorted((find(a), find(b)))
        parents[second] = first

    exact = {}
    buckets = defaultdict(list)
    pairs = []
    for i, record in enumerate(records):
        prior = exact.get(record.sha256)
        if prior is not None:
            join(i, prior)
            pairs.append(
                {
                    "image": record.name,
                    "match": records[prior].name,
                    "kind": "sha256",
                    "phash_distance": 0,
                    "dhash_distance": 0,
                    "thumb_mae": 0,
                }
            )
            continue
        exact[record.sha256] = i
        if record.thumbnail is None:
            continue
        # Five disjoint bands guarantee a shared band at Hamming distance <= 4.
        bands = [(band, (record.phash >> (13 * band)) & 8191) for band in range(5)]
        candidates = set()
        for key in bands:
            candidates.update(buckets[key])
            buckets[key].append(i)
        for j in sorted(candidates):
            other = records[j]
            phash_distance = (record.phash ^ other.phash).bit_count()
            if phash_distance > 4:
                continue
            dhash_distance = (record.dhash ^ other.dhash).bit_count()
            if dhash_distance > 6:
                continue
            w1, h1 = record.image["width"], record.image["height"]
            w2, h2 = other.image["width"], other.image["height"]
            if not 0.95 <= (w1 * h2) / (h1 * w2) <= 1.05:
                continue
            distance = float(np.abs(record.thumbnail - other.thumbnail).mean())
            if distance <= 8:
                join(i, j)
                pairs.append(
                    {
                        "image": record.name,
                        "match": other.name,
                        "kind": "perceptual",
                        "phash_distance": phash_distance,
                        "dhash_distance": dhash_distance,
                        "thumb_mae": distance,
                    }
                )

    groups = defaultdict(list)
    for i, record in enumerate(records):
        record.group = Path(records[find(i)].name).stem
        groups[record.group].append(record)
    return groups, pairs


def assign_splits(groups):
    development_groups = []
    for group in groups.values():
        has_test = any(record.official_split == "test" for record in group)
        accepted = []
        seen = set()
        for record in sorted(group, key=lambda r: (-len(r.annotations), r.name)):
            if record.exclusion:
                continue
            if record.official_split == "test":
                record.split = "test"
            elif has_test:
                record.exclusion = "group_has_official_test_image"
            elif record.sha256 in seen:
                record.exclusion = "duplicate_bytes_within_official_train"
            else:
                accepted.append(record)
                seen.add(record.sha256)
        if accepted:
            development_groups.append(accepted)

    # Try fixed-seed group splits and keep the one with the closest image and class support.
    features = np.zeros((len(development_groups), 13), dtype=float)
    for index, group in enumerate(development_groups):
        for record in group:
            features[index, 0] += 1
            for class_id in {a["category_id"] for a in record.annotations}:
                features[index, class_id] += 1
            features[index, 11:] += (record.dense, record.small)
    target = 0.20 * features.sum(axis=0)
    rng = np.random.default_rng(SEED)
    best_score = math.inf
    validation = set()
    for _ in range(256):
        order = rng.permutation(len(development_groups))
        stop = int(np.searchsorted(features[order, 0].cumsum(), target[0])) + 1
        selected = order[:stop]
        difference = (features[selected].sum(axis=0) - target) / np.maximum(target, 1)
        difference[0] *= 4
        score = float(np.square(difference).sum())
        if score < best_score:
            best_score = score
            validation = set(selected)
    for index, group in enumerate(development_groups):
        for record in group:
            record.split = "val" if index in validation else "train"


def summarize(records):
    counts = Counter(a["category_id"] for record in records for a in record.annotations)
    return {
        "images": len(records),
        "groups": len({record.group for record in records}),
        "boxes": sum(counts.values()),
        "by_class": {name: counts[i] for i, name in enumerate(CLASSES, 1)},
        "no_boxes": sum(not record.annotations for record in records),
        "dense": sum(record.dense for record in records),
        "small": sum(record.small for record in records),
        "dense_small": sum(record.dense and record.small for record in records),
        "official_environment_tags": dict(
            Counter(tag for record in records for tag in record.tags)
        ),
    }


def make_subset(records, count, seed):
    rng = random.Random(seed)
    shuffled = rng.sample(records, len(records))
    selected = {}
    covered = set()
    for record in shuffled:
        present = {box["category_id"] for box in record.annotations}
        if present - covered:
            selected[record.name] = record
            covered.update(present)
        if len(covered) == len(CLASSES):
            break
    if len(covered) != len(CLASSES) or len(selected) > count:
        raise ValueError(f"Cannot represent all ten classes in a subset of {count}")
    for record in shuffled:
        if len(selected) == count:
            break
        selected.setdefault(record.name, record)
    return sorted(selected.values(), key=lambda record: record.name)


def export_data(output, records):
    categories = [{"id": i, "name": name} for i, name in enumerate(CLASSES, 1)]
    splits = {
        split: [r for r in records if r.split == split]
        for split in ("train", "val", "test")
    }
    (output / "annotations").mkdir()
    for split, members in splits.items():
        images = output / "images" / split
        labels = output / "labels" / split
        images.mkdir(parents=True)
        labels.mkdir(parents=True)
        for record in members:
            os.link(record.path, images / record.name)
            width, height = record.image["width"], record.image["height"]
            rows = []
            for annotation in record.annotations:
                x, y, w, h = annotation["bbox"]
                values = (
                    (x + w / 2) / width,
                    (y + h / 2) / height,
                    w / width,
                    h / height,
                )
                rows.append(
                    f'{annotation["category_id"] - 1} '
                    + " ".join(f"{value:.10f}" for value in values)
                    + "\n"
                )
            (labels / (record.path.stem + ".txt")).write_text(
                "".join(rows), encoding="utf-8"
            )
        write_json(
            output / "annotations" / f"instances_{split}.json",
            {
                "info": {"description": f"RUOD / MarineLens fixed split {split}"},
                "images": [r.image for r in members],
                "annotations": [a for r in members for a in r.annotations],
                "categories": categories,
            },
        )

    names = "names:\n" + "".join(f"  {i}: {name}\n" for i, name in enumerate(CLASSES))
    (output / "ruod10.yaml").write_text(
        "train: images/train\nval: images/val\ntest: images/test\n" + names
    )
    for size, train_count, val_count in (("pilot", 2000, 400), ("smoke", 32, 16)):
        for split, count in (("train", train_count), ("val", val_count)):
            members = make_subset(splits[split], count, SEED + count)
            (output / f"{size}_{split}.txt").write_text(
                "".join(f"./images/{split}/{r.name}\n" for r in members)
            )
        (output / f"ruod10_{size}.yaml").write_text(
            f"train: {size}_train.txt\nval: {size}_val.txt\n" + names
        )
    return splits


def export_review(output, validation):
    review = output / "scene_review"
    (review / "images").mkdir(parents=True)
    strata = defaultdict(list)
    for record in validation:
        strata[(record.dense, record.small)].append(record)
    rng = random.Random(SEED)
    chosen = []
    groups = set()
    for population in [strata[key] for key in sorted(strata)] + [validation]:
        target = 200 if population is validation else min(len(chosen) + 50, 200)
        for record in rng.sample(population, len(population)):
            if len(chosen) >= target:
                break
            if record.group not in groups:
                chosen.append(record)
                groups.add(record.group)
    if len(chosen) != 200:
        raise ValueError("Could not assemble 200 independent validation review images")
    rng.shuffle(chosen)
    fields = (
        "review_id",
        "image",
        "blur_0_1_2",
        "low_visibility_0_1_2",
        "occlusion_0_1_uncertain",
        "notes",
    )
    rows = []
    references = []
    for i, record in enumerate(chosen, 1):
        identifier = f"review_{i:03d}"
        filename = identifier + ".jpg"
        os.link(record.path, review / "images" / filename)
        rows.append({"review_id": identifier, "image": f"images/{filename}"})
        references.append(
            {
                "review_id": identifier,
                "dataset_filename": record.name,
                "source_group": record.group,
                "instances": len(record.annotations),
                "small_instances": record.small_count,
                "dense": int(record.dense),
                "small": int(record.small),
            }
        )
    for reviewer in ("a", "b"):
        write_csv(review / f"reviewer_{reviewer}.csv", fields, rows)
    write_csv(review / "reference.csv", tuple(references[0]), references)
    return len(chosen)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--raw", type=Path, required=True, help="Extracted directory named RUOD"
    )
    parser.add_argument(
        "--output",
        type=Path,
        required=True,
        help="New dataset directory on the same filesystem",
    )
    parser.add_argument("--workers", type=int, default=6)
    args = parser.parse_args()
    raw, output = args.raw.resolve(), args.output.resolve()
    if output.exists():
        parser.error(f"Output already exists: {output}")
    if output.is_relative_to(raw):
        parser.error("Output must be outside the extracted archive")
    output.parent.mkdir(parents=True, exist_ok=True)
    if raw.stat().st_dev != output.parent.stat().st_dev:
        parser.error("Raw and output must share a filesystem for hard links")
    cv2.setNumThreads(1)
    records, totals = read_records(raw)
    corrections = []
    with ThreadPoolExecutor(max_workers=args.workers) as pool:
        for i, (record, issue) in enumerate(
            zip(records, pool.map(image_fingerprint, records)), 1
        ):
            record.exclusion = issue
            normalize_boxes(record, corrections)
            if i % 2000 == 0:
                print(f"Audited {i}/{len(records)} images", flush=True)
    groups, pairs = group_images(records)
    assign_splits(groups)
    if any(record.official_split == "test" and record.exclusion for record in records):
        broken = [
            (record.name, record.exclusion)
            for record in records
            if record.official_split == "test" and record.exclusion
        ]
        raise ValueError(
            f"Official test data needs review before exporting: {broken[:20]}"
        )
    for group in groups.values():
        assert len({r.split for r in group if r.split}) <= 1

    with tempfile.TemporaryDirectory(prefix=".prepare-ruod-", dir=output.parent) as tmp:
        stage = Path(tmp) / "dataset"
        stage.mkdir()
        splits = export_data(stage, records)
        review_count = export_review(stage, splits["val"])
        manifest = [
            {
                "image_id": r.path.stem,
                "file_name": r.name,
                "sha256": r.sha256,
                "source_group": r.group,
                "official_split": r.official_split,
                "split": r.split,
                "width": r.image["width"],
                "height": r.image["height"],
                "boxes": len(r.annotations),
                "small_boxes": r.small_count,
                "dense": int(r.dense),
                "small": int(r.small),
                "official_environment_tags": "|".join(r.tags),
                "exclusion": r.exclusion,
            }
            for r in records
        ]
        write_csv(stage / "manifest.csv", tuple(manifest[0]), manifest)
        write_csv(
            stage / "duplicate_pairs.csv",
            ("image", "match", "kind", "phash_distance", "dhash_distance", "thumb_mae"),
            pairs,
        )
        summary = {
            "seed": SEED,
            "source_counts": totals,
            "splits": {name: summarize(rows) for name, rows in splits.items()},
            "exclusions": dict(Counter(r.exclusion for r in records if r.exclusion)),
            "box_corrections": corrections,
            "matched_pairs": dict(Counter(pair["kind"] for pair in pairs)),
            "groups_with_multiple_images": sum(
                len(rows) > 1 for rows in groups.values()
            ),
            "groups_spanning_official_train_test": sum(
                len({r.official_split for r in rows}) > 1 for rows in groups.values()
            ),
            "groups_spanning_exported_splits": 0,
            "visual_match_limits": {
                "phash_hamming_max": 4,
                "dhash_hamming_max": 6,
                "thumbnail_gray_mae_max": 8,
                "aspect_ratio_relative_range": [0.95, 1.05],
            },
            "review_images": review_count,
        }
        write_json(stage / "audit.json", summary)
        stage.rename(output)
    print(json.dumps(summary, indent=2), flush=True)


if __name__ == "__main__":
    main()
