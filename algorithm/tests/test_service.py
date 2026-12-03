import io
import json
from fastapi.testclient import TestClient
from PIL import Image
from algorithm import service

client = TestClient(service.app)
headers = {"X-Internal-Token": service.TOKEN}


def image():
    out = io.BytesIO()
    Image.new("RGB", (100, 60), "blue").save(out, format="PNG")
    return out.getvalue()


def fields(mid="yolov8s"):
    return {
        "request_id": "fixture-request",
        "image_id": "fixture-image",
        "model_id": mid,
        "weight_version": "fixture-1",
        "confidence": 0.25,
    }


def test_private_service():
    assert client.get("/v1/models").status_code == 403


def test_untrained_default_state(monkeypatch, tmp_path):
    monkeypatch.setattr(service, "MANIFEST", tmp_path / "missing.json")
    monkeypatch.setattr(service, "TEST_MODE", False)
    result = client.get("/v1/models", headers=headers)
    assert len(result.json()) == 3 and all(not r["ready"] for r in result.json())


def test_missing_weight_refused(monkeypatch, tmp_path):
    monkeypatch.setattr(service, "MANIFEST", tmp_path / "missing.json")
    monkeypatch.setattr(service, "TEST_MODE", False)
    r = client.post(
        "/v1/infer",
        headers=headers,
        data=fields(),
        files={"file": ("fixture.png", image(), "image/png")},
    )
    assert r.status_code == 409


def test_damaged_image_refused():
    r = client.post(
        "/v1/infer",
        headers=headers,
        data=fields(),
        files={"file": ("bad.png", b"not png", "image/png")},
    )
    assert r.status_code == 422


def test_fixture_schema(monkeypatch):
    monkeypatch.setattr(service, "TEST_MODE", True)
    r = client.post(
        "/v1/infer",
        headers=headers,
        data=fields("fixture-a"),
        files={"file": ("fixture.png", image(), "image/png")},
    )
    assert r.status_code == 200
    result = r.json()
    assert result["width"] == 100 and result["height"] == 60
    assert result["provenance"] == "fixture" and result["weight_sha256"] == "0" * 64
    assert result["detections"][0]["xyxy"] == [10, 12, 60, 42]


def test_fixture_failure_and_version(monkeypatch):
    monkeypatch.setattr(service, "TEST_MODE", True)
    assert (
        client.post(
            "/v1/infer",
            headers=headers,
            data=fields("fixture-fail"),
            files={"file": ("fixture.png", image(), "image/png")},
        ).status_code
        == 503
    )
    data = fields("fixture-a")
    data["weight_version"] = "wrong"
    assert (
        client.post(
            "/v1/infer",
            headers=headers,
            data=data,
            files={"file": ("fixture.png", image(), "image/png")},
        ).status_code
        == 409
    )


def test_confidence_validation():
    data = fields()
    data["confidence"] = 1.5
    assert (
        client.post(
            "/v1/infer",
            headers=headers,
            data=data,
            files={"file": ("fixture.png", image(), "image/png")},
        ).status_code
        == 422
    )


def test_registry_path_and_digest_guard(monkeypatch, tmp_path):
    monkeypatch.setattr(service, "MODEL_DIR", tmp_path)
    entry = {
        "model_id": "yolov8s",
        "weight_version": "v1",
        "artifact": "../escape.pt",
        "sha256": "0" * 64,
        "classes": list(service.CLASSES),
        "provenance": "ruod-finetuned",
    }
    assert not service.state(entry)["ready"]
    (tmp_path / "bad.pt").write_bytes(b"not a checkpoint")
    entry["artifact"] = "bad.pt"
    assert not service.state(entry)["ready"]


def test_registered_custom_model_requires_matching_adapter(monkeypatch, tmp_path):
    artifact = tmp_path / "custom.pt"
    artifact.write_bytes(b"metadata validation only")
    entry = {
        "model_id": "yolov8m",
        "weight_version": "test-version",
        "artifact": artifact.name,
        "sha256": service.sha256(artifact),
        "classes": list(service.CLASSES),
        "provenance": "ruod-finetuned",
    }
    manifest = tmp_path / "registry.json"
    monkeypatch.setattr(service, "MODEL_DIR", tmp_path)
    monkeypatch.setattr(service, "MANIFEST", manifest)
    monkeypatch.setattr(service, "DEVICE", "cpu")
    monkeypatch.setattr(service, "TEST_MODE", False)

    assert not service.state(entry)["ready"]
    manifest.write_text(json.dumps({"models": [{**entry, "adapter": "YOLO"}]}))
    entries = client.get("/v1/models", headers=headers).json()
    custom = next(item for item in entries if item["model_id"] == "yolov8m")
    assert custom["ready"] and custom["adapter"] == "YOLO"
    assert not service.state({**entry, "model_id": "yolov8s", "adapter": "RTDETR"})["ready"]


def test_gpu_unavailable_blocks_registered_weight_before_inference(
    monkeypatch, tmp_path
):
    artifact = tmp_path / "registered.pt"
    artifact.write_bytes(b"registered artifact; loading must not be attempted")
    manifest = tmp_path / "registry.json"
    entry = {
        "model_id": "yolov8s",
        "weight_version": "fixture-1",
        "artifact": artifact.name,
        "sha256": service.sha256(artifact),
        "classes": list(service.CLASSES),
        "provenance": "ruod-finetuned",
    }
    manifest.write_text(json.dumps({"models": [entry]}))
    monkeypatch.setattr(service, "MODEL_DIR", tmp_path)
    monkeypatch.setattr(service, "MANIFEST", manifest)
    monkeypatch.setattr(service, "DEVICE", "0")
    monkeypatch.setattr(service.torch.cuda, "is_available", lambda: False)
    monkeypatch.setattr(service, "TEST_MODE", False)
    assert client.get("/health").json()["device_available"] is False
    model = next(
        r
        for r in client.get("/v1/models", headers=headers).json()
        if r["model_id"] == "yolov8s"
    )
    assert not model["ready"] and "GPU" in model["reason"]
    r = client.post(
        "/v1/infer",
        headers=headers,
        data=fields(),
        files={"file": ("image.png", image(), "image/png")},
    )
    assert r.status_code == 409 and "GPU" in r.json()["detail"]
