import hmac
import io
import json
import logging
import os
import threading
from contextlib import contextmanager
from pathlib import Path

import numpy as np
import torch
from fastapi import (
    Depends, FastAPI, File, Form, Header, HTTPException, Request, Response, UploadFile,
)
from PIL import Image, UnidentifiedImageError
from starlette.concurrency import run_in_threadpool

from algorithm.adapters import (
    CLASSES,
    MODELS,
    environment,
    load,
    model_adapter,
    predict,
    sha256,
)
from algorithm import enhancement, registration

app = FastAPI(title="MarineLens algorithm", version="0.1.0")
LOCK = threading.Lock()  # One controlled inference at a time per process.
LOG = logging.getLogger(__name__)
MODEL_DIR = Path(os.environ.get("MODEL_DIR", "weights")).resolve()
MANIFEST = Path(os.environ.get("MODEL_MANIFEST", str(MODEL_DIR / "registry.json")))
WWE_UIE_WEIGHTS = Path(
    os.environ.get("WWE_UIE_WEIGHTS", str(MODEL_DIR / "wwe-uie-best-model.pth"))
).expanduser().resolve()
DEVICE = os.environ.get("INFERENCE_DEVICE", "cpu")
TEST_MODE = os.environ.get("TEST_MODE", "false").lower() == "true"
TOKEN = os.environ.get("ALGORITHM_TOKEN", "local-internal-only")
torch.set_num_threads(int(os.environ.get("TORCH_THREADS", "4")))
_cache = {}  # Single resident weight; prevents three large models exhausting GPU.
_verified = {}
MAX_UPLOAD_BYTES = 10 * 1024 * 1024
MAX_STORED_IMAGE_BYTES = 128 * 1024 * 1024
MAX_IMAGE_PIXELS = 25_000_000
IMAGE_MEDIA_TYPES = {"JPEG": "image/jpeg", "PNG": "image/png"}


def authorized(x_internal_token: str = Header(default="")):
    if not hmac.compare_digest(TOKEN, x_internal_token):
        raise HTTPException(403, "invalid internal token")


def entries(include_history=False):
    try:
        document = json.loads(MANIFEST.read_text())
        active = document["models"]
        history = document.get("artifacts", []) if include_history else []
        if (
            not isinstance(active, list)
            or not isinstance(history, list)
            or not all(isinstance(e, dict) for e in [*active, *history])
        ):
            raise ValueError("invalid registry entries")
        return [*active, *history]
    except FileNotFoundError:
        return []
    except (ValueError, KeyError, TypeError):
        raise HTTPException(503, "model registry invalid; inspect registry.json")


def state(entry):
    result = {
        "model_id": entry.get("model_id"),
        "weight_version": entry.get("weight_version"),
        "sha256": entry.get("sha256"),
        "ready": False,
    }
    if DEVICE != "cpu" and not torch.cuda.is_available():
        result["reason"] = "配置的 GPU 当前不可用，请恢复 GPU 或将推理设备配置为 cpu"
        return result
    try:
        path = (MODEL_DIR / entry["artifact"]).resolve()
        if not path.is_relative_to(MODEL_DIR) or not path.is_file():
            raise ValueError("weight file missing or outside model directory")
        if (
            entry.get("classes") != list(CLASSES)
            or entry.get("provenance") != "ruod-finetuned"
        ):
            raise ValueError("expected registered RUOD ten-class fine-tuned model")
        adapter = model_adapter(entry["model_id"], entry.get("adapter"))
        signature = (
            str(path),
            path.stat().st_mtime_ns,
            path.stat().st_size,
            entry["sha256"],
        )
        if signature not in _verified:
            if sha256(path) != entry["sha256"]:
                raise ValueError("weight sha256 mismatch")
            _verified[signature] = True
        result.update(ready=True, path=str(path), adapter=adapter)
    except (KeyError, TypeError, ValueError, OSError) as exc:
        result["reason"] = str(exc)
    return result


@app.get("/health")
def health():
    return {
        "status": "ok",
        "device": DEVICE,
        "device_available": DEVICE == "cpu" or torch.cuda.is_available(),
        "test_mode": TEST_MODE,
    }


@app.get("/v1/models", dependencies=[Depends(authorized)])
def models():
    result = []
    configured = {e["model_id"]: e for e in entries()}
    versions = {}
    for entry in entries(include_history=True):
        key = (entry.get("model_id"), entry.get("weight_version"))
        if key not in versions:
            version = state(entry)
            version.pop("path", None)
            versions[key] = version
    for mid in dict.fromkeys((*MODELS, *configured)):
        item = (
            state(configured[mid])
            if mid in configured
            else {"model_id": mid, "ready": False, "reason": "待训练：未注册 RUOD 权重"}
        )
        item.pop("path", None)
        item["available_versions"] = [
            v for (model_id, _), v in versions.items() if model_id == mid
        ]
        result.append(item)
    if TEST_MODE:
        result.extend(
            {
                "model_id": mid,
                "weight_version": "fixture-1",
                "sha256": "0" * 64,
                "ready": True,
                "provenance": "fixture",
                "adapter": "fixture",
                "available_versions": [
                    {
                        "weight_version": "fixture-1",
                        "sha256": "0" * 64,
                        "ready": True,
                        "adapter": "fixture",
                    }
                ],
            }
            for mid in ("fixture-a", "fixture-b", "fixture-fail")
        )
    return result


@contextmanager
def decoded_image(raw: bytes):
    try:
        with Image.open(io.BytesIO(raw)) as image:
            if (
                image.format not in IMAGE_MEDIA_TYPES
                or image.width * image.height > MAX_IMAGE_PIXELS
            ):
                raise HTTPException(422, "unsupported format or dimensions")
            image.load()
            yield image
    except (UnidentifiedImageError, OSError, Image.DecompressionBombError):
        raise HTTPException(422, "damaged image") from None


def prepare_upload(raw: bytes, content_type: str):
    with LOCK, decoded_image(raw) as image:
        if content_type != IMAGE_MEDIA_TYPES[image.format]:
            raise HTTPException(422, "image format does not match its media type")
        if TEST_MODE:
            return Response(raw, media_type=content_type)
        try:
            prepared = enhancement.enhance(image, WWE_UIE_WEIGHTS, DEVICE)
            if not 0 < len(prepared) <= MAX_STORED_IMAGE_BYTES:
                raise ValueError("prepared image byte size exceeds storage limits")
        except Exception as exc:
            LOG.exception("WWE-UIE could not prepare the survey image")
            raise HTTPException(503, "image processing unavailable") from exc
    return Response(prepared, media_type=content_type)


@app.post("/v1/enhance", dependencies=[Depends(authorized)], response_class=Response)
async def enhance_upload(request: Request):
    content_type = (
        request.headers.get("content-type", "").partition(";")[0].strip().lower()
    )
    if content_type not in IMAGE_MEDIA_TYPES.values():
        raise HTTPException(415, "supported image formats are JPEG and PNG")
    raw = bytearray()
    async for chunk in request.stream():
        if len(raw) + len(chunk) > MAX_UPLOAD_BYTES:
            raise HTTPException(413, "oversized image")
        raw.extend(chunk)
    if not raw:
        raise HTTPException(413, "empty image")
    return await run_in_threadpool(prepare_upload, bytes(raw), content_type)


@app.post("/v1/infer", dependencies=[Depends(authorized)])
def infer(
    request_id: str = Form(...),
    image_id: str = Form(...),
    model_id: str = Form(...),
    weight_version: str = Form(...),
    confidence: float = Form(0.25),
    file: UploadFile = File(...),
):
    if not 0 <= confidence <= 1:
        raise HTTPException(422, "confidence outside [0,1]")
    raw = file.file.read(MAX_STORED_IMAGE_BYTES + 1)
    if not raw or len(raw) > MAX_STORED_IMAGE_BYTES:
        raise HTTPException(413, "empty or oversized image")
    with decoded_image(raw) as image:
        w, h = image.size
        bgr = np.array(image.convert("RGB"))[:, :, ::-1].copy()
    fixture = TEST_MODE and model_id in ("fixture-a", "fixture-b", "fixture-fail")
    with LOCK:
        if fixture:
            if weight_version != "fixture-1":
                raise HTTPException(409, "fixture weight version mismatch")
            if model_id == "fixture-fail":
                raise HTTPException(503, "explicit service failure fixture")
            boxes = [
                {
                    "id": "fixture-box",
                    "class_id": 4 if model_id == "fixture-a" else 3,
                    "class_name": "fish" if model_id == "fixture-a" else "starfish",
                    "confidence": 0.8,
                    "xyxy": [w * 0.1, h * 0.2, w * 0.6, h * 0.7],
                    "source": "model",
                }
            ]
            elapsed, digest, provenance = 1.0, "0" * 64, "fixture"
            adapter = "fixture"
        else:
            match = next(
                (
                    e
                    for e in entries(include_history=True)
                    if e.get("model_id") == model_id
                    and e.get("weight_version") == weight_version
                ),
                None,
            )
            if not match:
                raise HTTPException(409, "model/weight not registered")
            status = state(match)
            if not status["ready"]:
                raise HTTPException(409, status.get("reason", "weight not ready"))
            adapter = status["adapter"]
            key = (model_id, weight_version, status["sha256"], adapter)
            if key not in _cache:
                _cache.clear()
                if torch.cuda.is_available():
                    torch.cuda.empty_cache()
                model = load(model_id, status["path"], adapter)
                names = [model.names[i] for i in range(len(model.names))]
                if names != list(CLASSES):
                    raise HTTPException(
                        409,
                        "checkpoint classes are not RUOD ten classes; COCO initialization cannot serve underwater detection",
                    )
                predict(model, bgr, device=DEVICE)  # Warm-up excluded from result time.
                _cache[key] = model
            boxes, elapsed = predict(_cache[key], bgr, device=DEVICE, conf=confidence)
            digest, provenance = status["sha256"], "real"
    return {
        "request_id": request_id,
        "image_id": image_id,
        "width": w,
        "height": h,
        "model_id": model_id,
        "weight_version": weight_version,
        "weight_sha256": digest,
        "detections": boxes,
        "elapsed_ms": elapsed,
        "status": "completed",
        "error": None,
        "provenance": provenance,
        "metadata": {
            "coordinate_format": "xyxy-original-pixels",
            "adapter": adapter,
            "runtime": environment(DEVICE),
            "note": "Live task processing time, not an offline leaderboard benchmark",
        },
    }


@app.post("/v1/weights/validate", dependencies=[Depends(authorized)])
def validate_weight(
    model_id: str = Form(...),
    adapter: str = Form(...),
    proof: str = Form(...),
    file: UploadFile = File(...),
):
    if len(proof.encode()) > 2 * 1024 * 1024:
        raise HTTPException(413, "元数据不能超过2MB")
    try:
        with LOCK:
            return registration.stage(
                MODEL_DIR, file.file, json.loads(proof), model_id, adapter
            )
    except (
        ValueError,
        KeyError,
        TypeError,
        AttributeError,
        IndexError,
        OSError,
        RuntimeError,
    ) as exc:
        raise HTTPException(400, "权重校验失败：" + str(exc)[:400])


@app.post("/v1/weights/activate", dependencies=[Depends(authorized)])
def activate_weight(body: dict):
    try:
        with LOCK:
            result = registration.activate(
                MODEL_DIR, str(body.get("stage_id", "")), MANIFEST
            )
            _cache.clear()
            _verified.clear()
            return result
    except (ValueError, KeyError, TypeError, OSError) as exc:
        raise HTTPException(400, "权重启用失败：" + str(exc)[:400])
