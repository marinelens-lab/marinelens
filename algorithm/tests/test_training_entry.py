import json
import sys
from pathlib import Path
from types import SimpleNamespace

import yaml

from scripts import train


def invoke(monkeypatch, tmp_path, extra):
    data = tmp_path / "ruod10_smoke.yaml"
    data.write_text("train: smoke_train.txt\nval: smoke_val.txt\n")
    init = tmp_path / "init"
    init.mkdir()
    (init / "yolov8s.pt").write_bytes(b"explicit fake checkpoint for CLI metadata test")
    recipe = tmp_path / "recipe.yaml"
    recipe.write_text(
        yaml.safe_dump(
            {
                "common": {
                    "epochs": 50,
                    "batch": 4,
                    "imgsz": 640,
                    "workers": 4,
                    "seed": 2026,
                },
                "yolov8s": {},
            }
        )
    )
    captured = {}

    class FakeDetector:
        trainer = SimpleNamespace(save_dir=tmp_path / "runs" / "case")

        def train(self, **config):
            captured.update(config)

    monkeypatch.setattr(train, "load", lambda *_: FakeDetector())
    monkeypatch.setattr(
        train, "environment", lambda *_: {"purpose": "unit-test-fixture"}
    )
    monkeypatch.setattr(
        sys,
        "argv",
        [
            "train.py",
            "--model",
            "yolov8s",
            "--data",
            str(data),
            "--init-dir",
            str(init),
            "--recipe",
            str(recipe),
            "--project",
            str(tmp_path / "runs"),
            "--name",
            "case",
            *extra,
        ],
    )
    train.main()
    metadata = json.loads((tmp_path / "runs" / "case.invocation.json").read_text())
    return captured, metadata


def test_smoke_yaml_cannot_be_mislabeled_formal_without_flag(monkeypatch, tmp_path):
    _, metadata = invoke(monkeypatch, tmp_path, ["--epochs", "1"])
    assert metadata["purpose"] == "smoke"


def test_gpu_smoke_preserves_explicit_batch_and_resolution(monkeypatch, tmp_path):
    actual, metadata = invoke(
        monkeypatch,
        tmp_path,
        ["--smoke", "--batch", "4", "--imgsz", "640", "--workers", "2"],
    )
    assert (actual["batch"], actual["imgsz"], actual["workers"], actual["epochs"]) == (
        4,
        640,
        2,
        1,
    )
    assert metadata["purpose"] == "smoke"
