"""Weight publication must not replace the working artifact on failed validation."""

import copy
import hashlib
import io
import json
import pickle
from types import SimpleNamespace

import pytest
from fastapi.testclient import TestClient
from algorithm import registration as reg, service


def proof(content=b"checkpoint"):
    return {
        "schema_version": 1,
        "weight": {
            "id": "custom-v1",
            "model_id": "custom",
            "version": "v1",
            "sha256": hashlib.sha256(content).hexdigest(),
            "metadata": {
                "classes": list(reg.CLASSES),
                "training": {"model_id": "custom", "purpose": "formal"},
            },
        },
    }


def fake_loader(monkeypatch):
    monkeypatch.setattr(
        reg,
        "load",
        lambda *args: SimpleNamespace(
            names=dict(enumerate(reg.CLASSES)), task="detect"
        ),
    )
    monkeypatch.setattr(reg, "predict", lambda *args, **kwargs: ([], 0))


def test_stage_does_not_publish_until_activation(tmp_path, monkeypatch):
    fake_loader(monkeypatch)
    old = {"schema_version": 1, "models": [{"model_id": "other"}]}
    registry = tmp_path / "registry.json"
    registry.write_text(json.dumps(old))
    staged = reg.stage(tmp_path, io.BytesIO(b"checkpoint"), proof(), "custom", "YOLO")
    assert json.loads(registry.read_text()) == old
    assert not (tmp_path / "custom-v1.pt").exists()
    reg.activate(tmp_path, staged["stage_id"])
    published = json.loads(registry.read_text())["models"]
    assert published[0] == old["models"][0]
    assert published[1]["sha256"] == proof()["weight"]["sha256"]
    assert (tmp_path / "custom-v1.pt").read_bytes() == b"checkpoint"
    assert not list((tmp_path / ".staging").iterdir())


def test_bad_digest_cannot_touch_published_registry(tmp_path):
    registry = tmp_path / "registry.json"
    registry.write_text('{"models":[]}')
    with pytest.raises(ValueError, match="SHA256"):
        reg.stage(tmp_path, io.BytesIO(b"wrong"), proof(), "custom", "YOLO")
    assert registry.read_text() == '{"models":[]}'
    assert not list((tmp_path / ".staging").iterdir())


def test_activation_rejects_tamper_and_immutable_collision(tmp_path, monkeypatch):
    fake_loader(monkeypatch)
    staged = reg.stage(tmp_path, io.BytesIO(b"checkpoint"), proof(), "custom", "YOLO")
    artifact = tmp_path / ".staging" / (staged["stage_id"] + ".pt")
    artifact.write_bytes(b"tampered")
    with pytest.raises(ValueError, match="发生变化"):
        reg.activate(tmp_path, staged["stage_id"])
    artifact.write_bytes(b"checkpoint")
    (tmp_path / "custom-v1.pt").write_bytes(b"old-version")
    with pytest.raises(ValueError, match="禁止覆盖"):
        reg.activate(tmp_path, staged["stage_id"])
    assert (tmp_path / "custom-v1.pt").read_bytes() == b"old-version"
    assert not (tmp_path / "registry.json").exists()


@pytest.mark.parametrize("alter", ["classes", "pilot", "owner", "adapter"])
def test_reject_incompatible_provenance(alter):
    doc = copy.deepcopy(proof())
    model, adapter = "custom", "YOLO"
    if alter == "classes":
        doc["weight"]["metadata"]["classes"] = ["fish"]
    if alter == "pilot":
        doc["weight"]["metadata"]["training"]["purpose"] = "pilot"
    if alter == "owner":
        model = "different"
    if alter == "adapter":
        adapter = "unsupported"
    with pytest.raises(ValueError):
        reg.validate_proof(doc, model, adapter)


def test_corrupt_checkpoint_is_actionable_http400(tmp_path, monkeypatch):
    monkeypatch.setattr(service, "MODEL_DIR", tmp_path)

    def corrupt(*args):
        raise pickle.UnpicklingError("invalid checkpoint")

    monkeypatch.setattr(reg, "load", corrupt)
    client = TestClient(service.app)
    fields = {"model_id": "custom", "adapter": "YOLO", "proof": json.dumps(proof())}
    assert (
        client.post(
            "/v1/weights/validate",
            data=fields,
            files={"file": ("model.pt", b"checkpoint")},
        ).status_code
        == 403
    )
    response = client.post(
        "/v1/weights/validate",
        data=fields,
        headers={"X-Internal-Token": service.TOKEN},
        files={"file": ("model.pt", b"checkpoint")},
    )
    assert response.status_code == 400 and "加载及试推理" in response.json()["detail"]
    assert not list((tmp_path / ".staging").iterdir())


def test_queued_old_version_remains_inferable_after_activation(tmp_path, monkeypatch):
    """A queued task keeps v1 even when new tasks will select v2."""
    from PIL import Image

    fake_loader(monkeypatch)
    first = reg.stage(tmp_path, io.BytesIO(b"checkpoint"), proof(), "custom", "YOLO")
    reg.activate(tmp_path, first["stage_id"])
    second_doc = proof(b"new-checkpoint")
    second_doc["weight"].update(id="custom-v2", version="v2")
    second = reg.stage(
        tmp_path, io.BytesIO(b"new-checkpoint"), second_doc, "custom", "YOLO"
    )
    reg.activate(tmp_path, second["stage_id"])
    monkeypatch.setattr(service, "MODEL_DIR", tmp_path)
    monkeypatch.setattr(service, "MANIFEST", tmp_path / "registry.json")
    monkeypatch.setattr(service, "TEST_MODE", False)
    monkeypatch.setattr(service, "DEVICE", "cpu")
    monkeypatch.setattr(service, "_cache", {})
    monkeypatch.setattr(service, "_verified", {})
    monkeypatch.setattr(service, "load", reg.load)
    monkeypatch.setattr(service, "predict", reg.predict)
    client = TestClient(service.app)
    headers = {"X-Internal-Token": service.TOKEN}
    current = next(
        m
        for m in client.get("/v1/models", headers=headers).json()
        if m["model_id"] == "custom"
    )
    assert current["weight_version"] == "v2" and current["ready"]
    assert {
        v["weight_version"] for v in current["available_versions"] if v["ready"]
    } == {"v1", "v2"}
    image = io.BytesIO()
    Image.new("RGB", (40, 40)).save(image, format="PNG")
    for version, digest in [
        ("v1", proof()["weight"]["sha256"]),
        ("v2", second_doc["weight"]["sha256"]),
    ]:
        response = client.post(
            "/v1/infer",
            headers=headers,
            data={
                "request_id": "queued",
                "image_id": "sample",
                "model_id": "custom",
                "weight_version": version,
            },
            files={"file": ("image.png", image.getvalue(), "image/png")},
        )
        assert response.status_code == 200, response.text
        assert response.json()["weight_version"] == version
        assert response.json()["weight_sha256"] == digest


def test_activation_cannot_rebind_a_historical_version(tmp_path, monkeypatch):
    fake_loader(monkeypatch)
    first = reg.stage(tmp_path, io.BytesIO(b"checkpoint"), proof(), "custom", "YOLO")
    reg.activate(tmp_path, first["stage_id"])
    conflict = proof(b"new-checkpoint")
    conflict["weight"]["id"] = "different-id-same-version"
    second = reg.stage(
        tmp_path, io.BytesIO(b"new-checkpoint"), conflict, "custom", "YOLO"
    )
    original = (tmp_path / "registry.json").read_bytes()
    with pytest.raises(ValueError, match="同一模型权重版本"):
        reg.activate(tmp_path, second["stage_id"])
    assert (tmp_path / "registry.json").read_bytes() == original
    assert not (tmp_path / "different-id-same-version.pt").exists()


def test_offline_cli_uses_the_same_version_history(tmp_path, monkeypatch):
    from scripts import register_weight

    fake_loader(monkeypatch)
    root = tmp_path / "serving"
    checkpoint = tmp_path / "source.pt"
    metadata = tmp_path / "training.json"
    metadata.write_text(json.dumps({"model_id": "custom", "purpose": "formal"}))
    for version, content in [("v1", b"checkpoint"), ("v2", b"new-checkpoint")]:
        checkpoint.write_bytes(content)
        monkeypatch.setattr(
            "sys.argv",
            [
                "register_weight.py",
                "--training-metadata",
                str(metadata),
                "--model",
                "custom",
                "--adapter",
                "YOLO",
                "--weight-version",
                version,
                "--weights",
                str(checkpoint),
                "--model-dir",
                str(root),
            ],
        )
        register_weight.main()
    doc = json.loads((root / "registry.json").read_text())
    assert doc["models"][0]["weight_version"] == "v2"
    assert {v["weight_version"] for v in doc["artifacts"]} == {"v1", "v2"}
    assert (root / "custom-v1.pt").read_bytes() == b"checkpoint"
