"""Stage trusted administrator checkpoints before publishing an immutable artifact."""

import json
import os
import re
import tempfile
import uuid
from pathlib import Path

import numpy as np

from algorithm.adapters import CLASSES, load, model_adapter, predict, sha256

MAX_WEIGHT_BYTES = 128 * 1024 * 1024


def validate_proof(document, model_id, adapter):
    if not isinstance(document, dict):
        raise ValueError("来源JSON必须为对象")
    if document.get("schema_version") != 1:
        raise ValueError("需要版本为1的训练权重元数据或评测JSON")
    evaluation = document.get("evaluation")
    weight = dict(evaluation["weight"] if evaluation else document["weight"])
    owner = evaluation["model_id"] if evaluation else weight["model_id"]
    if owner != model_id:
        raise ValueError("元数据中的模型编号与当前模型不一致")
    if not re.fullmatch(r"[a-z0-9][a-z0-9_.-]{0,59}", model_id) or model_id.startswith(
        "fixture-"
    ):
        raise ValueError("模型编号无效")
    model_adapter(model_id, adapter)
    if not re.fullmatch(r"[a-zA-Z0-9_.-]{1,100}", weight["id"]):
        raise ValueError("权重编号无效")
    if not re.fullmatch(r"[a-zA-Z0-9_.-]{1,80}", weight["version"]):
        raise ValueError("权重版本无效")
    if not re.fullmatch(r"[0-9a-f]{64}", weight["sha256"]):
        raise ValueError("权重SHA256格式无效")
    meta = weight["metadata"]
    train = meta["training"]
    if (
        meta.get("classes") != list(CLASSES)
        or train.get("model_id") != model_id
        or train.get("purpose") != "formal"
        or train.get("smoke_only")
    ):
        raise ValueError(
            "只接受有正式训练来源的RUOD十类权重，不能使用COCO初始化、smoke或pilot权重"
        )
    if evaluation and evaluation["metadata"].get("provenance") != "real":
        raise ValueError("评测JSON必须来自正式测试")
    weight["model_id"] = model_id
    return weight


def atomic_json(path, data):
    with tempfile.NamedTemporaryFile(
        mode="w", encoding="utf-8", dir=path.parent, delete=False
    ) as f:
        json.dump(data, f, ensure_ascii=False, indent=2)
        f.write("\n")
        temp = Path(f.name)
    os.replace(temp, path)


def stage(root, stream, document, model_id, adapter):
    weight = validate_proof(document, model_id, adapter)
    staging = root / ".staging"
    staging.mkdir(parents=True, exist_ok=True)
    # Expired, unactivated uploads are never part of the model registry.
    import time

    for old in staging.iterdir():
        if old.is_file() and time.time() - old.stat().st_mtime > 86400:
            old.unlink(missing_ok=True)
    stage_id = uuid.uuid4().hex
    artifact = staging / (stage_id + ".pt")
    try:
        total = 0
        with artifact.open("wb") as target:
            while chunk := stream.read(1024 * 1024):
                total += len(chunk)
                if total > MAX_WEIGHT_BYTES:
                    raise ValueError("权重文件不能超过128MB")
                target.write(chunk)
        if not total:
            raise ValueError("权重文件为空")
        if sha256(artifact) != weight["sha256"]:
            raise ValueError("权重文件SHA256与元数据不匹配，请选择对应版本")
        try:
            model = load(model_id, artifact, adapter)
            names = [model.names[i] for i in range(len(model.names))]
            if names != list(CLASSES) or model.task != "detect":
                raise ValueError("权重不是RUOD十类目标检测模型")
            # Functional loading check only. Never imported as a benchmark.
            predict(
                model, np.zeros((192, 192, 3), dtype=np.uint8), device="cpu", imgsz=192
            )
        except Exception as exc:
            raise ValueError("模型无法通过加载及试推理：" + str(exc)[:300]) from exc
        entry = {
            "model_id": model_id,
            "adapter": adapter,
            "weight_version": weight["version"],
            "artifact": weight["id"] + ".pt",
            "sha256": weight["sha256"],
            "classes": list(CLASSES),
            "provenance": "ruod-finetuned",
        }
        atomic_json(staging / (stage_id + ".json"), {"entry": entry, "weight": weight})
        return {
            "stage_id": stage_id,
            "weight_id": weight["id"],
            "weight_version": weight["version"],
            "sha256": weight["sha256"],
            "classes": list(CLASSES),
            "checks": ["SHA256", "adapter", "RUOD10", "CPU inference"],
        }
    except Exception:
        artifact.unlink(missing_ok=True)
        (staging / (stage_id + ".json")).unlink(missing_ok=True)
        raise


def activate(root, stage_id, manifest=None):
    if not re.fullmatch(r"[0-9a-f]{32}", stage_id):
        raise ValueError("校验会话编号无效")
    staging = root / ".staging"
    metadata = staging / (stage_id + ".json")
    artifact = staging / (stage_id + ".pt")
    document = json.loads(metadata.read_text())
    entry, weight = document["entry"], document["weight"]
    if sha256(artifact) != entry["sha256"]:
        raise ValueError("暂存文件发生变化，请重新上传")
    registry = manifest or root / "registry.json"
    data = (
        json.loads(registry.read_text())
        if registry.exists()
        else {"schema_version": 1, "models": []}
    )
    # Keep the active selection separate from immutable, addressable versions.
    # Existing schema-1 registries are upgraded on their first activation.
    history = {}
    for previous in [*data.get("artifacts", []), *data["models"], entry]:
        key = (previous.get("model_id"), previous.get("weight_version"))
        if not all(key):
            continue
        if key in history and history[key].get("sha256") != previous.get("sha256"):
            raise ValueError("同一模型权重版本已绑定其他文件，禁止覆盖")
        history[key] = previous
    target = root / entry["artifact"]
    if target.exists() and sha256(target) != entry["sha256"]:
        raise ValueError("同一权重版本已绑定其他文件，禁止覆盖")
    if not target.exists():
        os.replace(artifact, target)
    else:
        artifact.unlink()
    atomic_json(
        root / (weight["id"] + ".weight.json"), {"schema_version": 1, "weight": weight}
    )
    data["artifacts"] = list(history.values())
    data["models"] = [
        m for m in data["models"] if m["model_id"] != entry["model_id"]
    ] + [entry]
    atomic_json(registry, data)
    metadata.unlink()
    return {
        "ok": True,
        "model_id": entry["model_id"],
        "weight_version": entry["weight_version"],
        "sha256": entry["sha256"],
    }
