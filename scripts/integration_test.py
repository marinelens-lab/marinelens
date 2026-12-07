"""Real MySQL + HTTP integration test. Use only the explicitly isolated *_test database."""

import argparse
import io
import json
import os
import time
import uuid
import zipfile
from datetime import datetime, timezone
from pathlib import Path

import httpx
import pymysql
from PIL import Image, ImageDraw
from email_fixture import EMAIL_TEST_HEADERS, fixture_email, get_fixture_code


def fixture_bundle(mid, accuracy, latency, run):
    metrics = {
        "map50": accuracy,
        "map50_95": accuracy - 0.1,
        "precision": 0.8,
        "recall": 0.7,
        "latency_ms": latency,
        "per_class_ap": {str(i): accuracy for i in range(10)},
        "missing_reasons": {},
    }
    if latency is None:
        metrics["missing_reasons"]["latency_ms"] = "explicit missing-metric fixture"
    return {
        "schema_version": 1,
        "evaluation": {
            "id": run + "-" + mid,
            "model_id": mid,
            "weight": {
                "id": mid + "-fixture-1",
                "version": "fixture-1",
                "sha256": "0" * 64,
                "metadata": {"provenance": "fixture"},
            },
            "dataset": {
                "id": "fixture-ten-class-v1",
                "name": "人工接口夹具 · 非 RUOD 实测",
                "fingerprint": "1" * 64,
                "metadata": {"provenance": "fixture"},
            },
            "protocol": {
                "id": "fixture-protocol-v1",
                "definition": {"provenance": "fixture", "ap": "not a model benchmark"},
            },
            "metrics": metrics,
            "metadata": {
                "provenance": "fixture",
                "timing_conditions": {
                    "hardware": "artificial test fixture",
                    "imgsz": 640,
                    "precision": "FP32",
                    "batch": 1,
                },
            },
        },
    }


def approved_login_handoff(client, account):
    first = client.post("/auth/login", json=account)
    first.raise_for_status()
    old_session = {"Authorization": "Bearer " + first.json()["token"]}
    pending = client.post("/auth/login", json=account)
    assert pending.status_code == 202 and "token" not in pending.json()
    attempt = {"request_token": pending.json()["request_token"]}
    assert client.post("/auth/login-request-status", json=attempt).status_code == 202
    assert client.get("/auth/me", headers=old_session).status_code == 200
    request_id = client.get("/auth/login-request", headers=old_session).json()["request_id"]
    decision = client.post("/auth/login-request/decision", headers=old_session, json={
        "request_id": request_id, "allow": True,
    })
    decision.raise_for_status()
    claimed = client.post("/auth/login-request-status", json=attempt)
    claimed.raise_for_status()
    assert claimed.status_code == 200
    assert client.get("/auth/me", headers=old_session).status_code == 401
    return old_session, {"Authorization": "Bearer " + claimed.json()["token"]}


def check_password_recovery(client):
    account = {"username": "recover_" + uuid.uuid4().hex[:12], "password": uuid.uuid4().hex}
    email = fixture_email()
    new_password = uuid.uuid4().hex
    registration_code = get_fixture_code(client, email)
    reset = {"email": email, "password": new_password}
    verify_path = "/auth/password-reset-verify"
    assert client.post(verify_path, json={"email": email, "code": registration_code}).status_code == 400
    user = client.post("/auth/register", json={**account, "email": email, "code": registration_code})
    user.raise_for_status()
    sessions = approved_login_handoff(client, account)
    active_session = sessions[-1]

    unknown = client.post("/auth/password-reset-code", json={"email": fixture_email()}, headers=EMAIL_TEST_HEADERS)
    unknown.raise_for_status()
    assert unknown.json() == {"retry_after_seconds": 60}
    code = get_fixture_code(client, email.upper(), "/auth/password-reset-code")
    wrong_code = f"{(int(code) + 1) % 1_000_000:06d}"
    assert client.post(verify_path, json={"email": email, "code": wrong_code}).status_code == 400
    assert client.get("/auth/me", headers=active_session).status_code == 200

    verification = {"email": email, "code": code}
    proof = client.post(verify_path, json=verification)
    proof.raise_for_status()
    assert client.post(verify_path, json=verification).status_code == 400
    reset["reset_token"] = proof.json()["reset_token"]
    assert client.get("/auth/me", headers=active_session).status_code == 200
    response = client.post("/auth/reset-password", json=reset)
    response.raise_for_status()
    assert response.json() == {"ok": True}
    for session in sessions:
        assert client.get("/auth/me", headers=session).status_code == 401
    assert client.post("/auth/reset-password", json=reset).status_code == 400
    assert client.post("/auth/login", json=account).status_code == 401
    login = client.post("/auth/login", json={**account, "password": new_password})
    login.raise_for_status()
    assert login.json()["user_id"] == user.json()["id"]


def check_password_change(client):
    account = {"username": "change_" + uuid.uuid4().hex[:12], "password": uuid.uuid4().hex}
    email = fixture_email()
    registration = client.post("/auth/register", json={
        **account, "email": email, "code": get_fixture_code(client, email),
    })
    registration.raise_for_status()
    old_session, active_session = approved_login_handoff(client, account)
    assert client.get("/auth/me", headers=old_session).status_code == 401

    code_path = "/auth/change-password/email-code"
    assert client.post(code_path, json={"email": email}).status_code == 401
    assert client.post(code_path, headers=active_session, json={"email": fixture_email()}).status_code == 400
    sent = client.post(code_path, json={"email": email}, headers={**active_session, **EMAIL_TEST_HEADERS})
    sent.raise_for_status()
    proof = client.post("/auth/change-password/email-verify", headers=active_session, json={
        "email": email, "code": sent.json()["test_code"],
    })
    proof.raise_for_status()
    path = "/auth/change-password"
    change = {"current_password": account["password"], "password": uuid.uuid4().hex}
    assert client.post(path, json=change).status_code == 401
    assert client.post(path, headers=active_session, json={
        **change, "current_password": "wrong-password",
    }).status_code == 400
    assert client.get("/auth/me", headers=active_session).status_code == 200

    response = client.post(path, headers=active_session, json=change)
    response.raise_for_status()
    assert response.json() == {"ok": True}
    assert client.get("/auth/me", headers=active_session).status_code == 200
    assert client.get("/auth/me", headers=old_session).status_code == 401
    assert client.post("/auth/change-password/with-email", headers=active_session, json={
        "email": email, "reset_token": proof.json()["reset_token"], "password": uuid.uuid4().hex,
    }).status_code == 400
    assert client.post("/auth/login", json=account).status_code == 401
    login = client.post("/auth/login", json={**account, "password": change["password"]})
    login.raise_for_status()
    assert login.json()["user_id"] == registration.json()["id"]


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--backend", default="http://127.0.0.1:8081")
    p.add_argument("--output", type=Path, required=True)
    args = p.parse_args()
    started = time.monotonic()
    checks = []
    run = "t" + uuid.uuid4().hex[:12]
    client = httpx.Client(base_url=args.backend.rstrip("/") + "/api", timeout=30)

    def check(condition, name):
        assert condition, name
        checks.append(name)
        print("PASS", name, flush=True)

    def request(method, path, expected=200, **kw):
        r = client.request(method, path, **kw)
        assert r.status_code == expected, (method, path, r.status_code, r.text[:600])
        return (
            r.json()
            if "application/json" in r.headers.get("content-type", "")
            else r.content
        )

    check(request("GET", "/health")["database"] == "mysql", "真实 MySQL 健康检查")
    request("GET", "/surveys", 401)
    check(True, "未登录访问受保护接口返回 401")
    check_password_recovery(client)
    check(True, "邮箱找回密码校验验证码用途、单次使用和旧会话撤销")
    check_password_change(client)
    check(True, "修改密码校验原密码，保留当前会话并撤销旧重置码和其他会话")
    user = run
    password = uuid.uuid4().hex
    credentials = {"username": user, "password": password}
    phone = "19900000000"
    request("POST", "/auth/register", 400, json={**credentials, "phone": phone, "code": "123456"})
    email = fixture_email()
    code = get_fixture_code(client, email)
    request(
        "POST", "/auth/registration-code", 429,
        json={"email": " " + email.upper() + " "}, headers=EMAIL_TEST_HEADERS,
    )
    request(
        "POST", "/auth/register", 400,
        json={**credentials, "email": email, "code": f"{(int(code) + 1) % 1_000_000:06d}"},
    )
    request("POST", "/auth/register", json={**credentials, "email": email, "code": code})
    request(
        "POST", "/auth/register", 409,
        json={**credentials, "username": user + "duplicate", "email": email.upper(), "code": code},
    )
    request(
        "POST", "/auth/login", 401, json={"username": user, "password": "wrong-pass"}
    )
    login = request(
        "POST", "/auth/login", json={"username": user, "password": password}
    )
    token = login["token"]
    client.headers["Authorization"] = "Bearer " + token
    check(True, "注册需邮箱验证，同一邮箱不能重复注册，密码错误时拒绝登录")

    current_profile = request("GET", "/profile")
    check(current_profile["email"] == email and current_profile["phone"] == "", "注册邮箱自动绑定")
    new_email = fixture_email()
    new_code = get_fixture_code(client, new_email, "/profile/email/code")
    request("PUT", "/profile/email", 400, json={"email": new_email})
    request(
        "POST", "/auth/register", 400,
        json={**credentials, "username": user + "scope", "email": new_email, "code": new_code},
    )
    updated = request("PUT", "/profile/email", json={"email": new_email, "code": new_code})
    profile_update = request("PUT", "/profile", json={"phone": phone, "email": email})
    public_profile = request("GET", "/profile/users/" + login["user_id"])
    check(
        updated["email"] == profile_update["email"] == new_email
        and profile_update["phone"] == phone
        and "email" not in public_profile and "phone" not in public_profile,
        "邮箱换绑需要验证，手机号可以作为私密联系方式单独保存",
    )
    s = request(
        "POST",
        "/surveys",
        json={
            "name": "接口测试调查 " + run,
            "survey_date": None,
            "location": "人工场景，仅软件测试",
            "description": "固定测试图片，不作为海洋调查证据",
        },
    )
    request(
        "PUT",
        "/surveys/" + s["id"],
        json={
            "name": "接口测试调查 " + run,
            "survey_date": "2026-11-21",
            "location": "人工场景，仅软件测试",
        },
    )
    check(request("GET", "/surveys")[0]["id"] == s["id"], "调查创建与编辑持久化")
    im = Image.new("RGB", (320, 200), "#174d65")
    draw = ImageDraw.Draw(im)
    draw.ellipse((60, 70, 200, 140), fill="#72c9b5")
    draw.polygon([(190, 100), (250, 70), (250, 130)], fill="#72c9b5")
    draw.text((15, 15), "SOFTWARE TEST FIXTURE", fill="white")
    buf = io.BytesIO()
    im.save(buf, format="PNG")
    png = buf.getvalue()
    uploaded = request(
        "POST",
        f"/surveys/{s['id']}/images",
        files=[
            ("files", ("fixture.png", png, "image/png")),
            ("files", ("broken.png", b"not png", "image/png")),
            ("files", ("wrong.txt", b"hello", "text/plain")),
        ],
    )
    check(
        [v["ok"] for v in uploaded] == [True, False, False],
        "批量上传逐文件报告成功、损坏和格式失败",
    )
    image = uploaded[0]["image"]
    check((image["width"], image["height"]) == (320, 200), "上传保存原始尺寸")
    check(
        request("GET", f"/images/{image['id']}/content").startswith(b"\x89PNG"),
        "带权限的图片读取",
    )
    # Dimension/size validation before decode.
    oversized = request(
        "POST",
        f"/surveys/{s['id']}/images",
        files=[("files", ("large.png", b"0" * (10 * 1024 * 1024 + 1), "image/png"))],
    )
    check(not oversized[0]["ok"], "拒绝超过 10MB 的单图")
    model_list = request("GET", "/models")
    check(
        all(
            not m["can_infer"] and m["state"] == "待登记权重"
            for m in model_list
            if m["id"] in ("yolov8s", "yolo11s", "rtdetr-l")
        ),
        "COCO 初始化不冒充可用 RUOD 模型",
    )
    children = request(
        "POST",
        "/tasks",
        json={"image_ids": [image["id"]], "model_ids": ["fixture-a", "fixture-fail"]},
    )["children"]
    task_a = children[0]["task"]["id"]
    task_fail = children[1]["task"]["id"]

    def wait(task_id, statuses=("COMPLETED", "FAILED")):
        for _ in range(100):
            rows = request("GET", "/tasks?size=100")["items"]
            task = next(t for t in rows if t["id"] == task_id)
            if task["status"] in statuses:
                return task
            time.sleep(0.2)
        raise AssertionError("task deadline exceeded " + task_id)

    done = wait(task_a)
    failed = wait(task_fail)
    check(
        done["status"] == "COMPLETED"
        and failed["status"] == "FAILED"
        and "503" in failed["error"],
        "批量子任务部分完成、算法服务 503 单独失败",
    )
    request("POST", f"/tasks/{task_fail}/retry", json={})
    check(wait(task_fail)["status"] == "FAILED", "失败任务可重试并记录再次失败")
    pending = request(
        "POST", "/tasks", json={"image_ids": [image["id"]], "model_ids": ["yolo11s"]}
    )["children"][0]["task"]
    check(
        pending["status"] == "FAILED" and "待训练" in pending["error"],
        "待训练模型给出可解释失败",
    )
    request("POST", f"/tasks/{pending['id']}/retry", 409, json={})
    check(True, "未就绪模型禁止无效重试")
    btask = request(
        "POST", "/tasks", json={"image_ids": [image["id"]], "model_ids": ["fixture-b"]}
    )["children"][0]["task"]
    done_b = wait(btask["id"])
    check(done_b["status"] == "COMPLETED", "同图第二个模型独立完成")
    first = request("GET", "/results/" + done["result_id"])
    second = request("GET", "/results/" + done_b["result_id"])
    check(
        first["image_id"] == second["image_id"]
        and first["model_id"] != second["model_id"],
        "同图双模型结果归属独立",
    )
    original = first["detections"]
    reviewed = json.loads(json.dumps(original))
    reviewed[0]["class_id"] = 3
    reviewed[0]["xyxy"] = [40.0, 50.0, 190.0, 150.0]
    reviewed.append(
        {
            "id": "manual-box",
            "class_id": 0,
            "xyxy": [5.0, 10.0, 25.0, 30.0],
            "source": "model",
            "confidence": 0.99,
        }
    )
    reviewed_result = request(
        "POST",
        f"/results/{first['id']}/reviews",
        json={"base_revision": 0, "detections": reviewed, "confirmed": True},
    )
    reopened = request("GET", "/results/" + first["id"])
    check(
        reopened["detections"] == original
        and reopened["review"]["detections"][0]["xyxy"] == [40.0, 50.0, 190.0, 150.0],
        "原始预测不变；复核像素框重新读取一致",
    )
    check(
        reopened["review"]["detections"][1]["confidence"] is None,
        "人工新增目标置信度强制为空",
    )
    request(
        "POST",
        f"/results/{first['id']}/reviews",
        409,
        json={"base_revision": 0, "detections": reviewed, "confirmed": True},
    )
    check(True, "并发复核版本冲突返回 409")
    invalid = json.loads(json.dumps(reviewed))
    invalid[0]["xyxy"] = [0, 0, 999, 999]
    request(
        "POST",
        f"/results/{first['id']}/reviews",
        400,
        json={"base_revision": 1, "detections": invalid, "confirmed": True},
    )
    check(True, "拒绝超出原图的复核框")
    request(
        "POST",
        f"/results/{first['id']}/reviews",
        json={"base_revision": 1, "detections": reviewed, "confirmed": False},
    )
    check(
        len(request("GET", "/results/" + first["id"])["reviews"]) == 2,
        "多版本复核与操作者历史",
    )
    stats = request("GET", f"/surveys/{s['id']}/stats?scope=reviewed")
    check(
        sum(c["count"] for c in stats["classes"]) == 2
        and stats["classes"][0]["count"] == 1
        and stats["classes"][3]["count"] == 1,
        "复核统计反映类别修改和漏检补充",
    )
    check(
        sum(
            c["count"]
            for c in request("GET", f"/surveys/{s['id']}/stats?scope=original")[
                "classes"
            ]
        )
        == 2,
        "原始统计独立保留双模型两份观测",
    )
    check(
        request("GET", f"/tasks?class_id=0&survey_id={s['id']}")["total"] == 1,
        "按复核类别筛选记录",
    )
    check(request("GET", "/tasks?page=1&size=1")["size"] == 1, "记录分页")
    exported = request("GET", f"/surveys/{s['id']}/export?scope=reviewed")
    with zipfile.ZipFile(io.BytesIO(exported)) as z:
        manifest = json.loads(z.read("manifest.json"))
        check(
            "details.csv" in z.namelist()
            and any(name.endswith(".png") for name in z.namelist())
            and manifest["records"][0]["result"]["weight_version"] == "fixture-1",
            "ZIP 包含明细、标注图和可追溯复核版本",
        )
    # Ownership checks with a second real account.
    other_email = fixture_email()
    other_code = get_fixture_code(client, other_email)
    other_registration = {"password": password, "email": other_email, "code": other_code}
    request(
        "POST", "/auth/register", 409, json={**other_registration, "username": user}
    )
    request(
        "POST", "/auth/register", json={**other_registration, "username": user + "b"}
    )
    other = request(
        "POST", "/auth/login", json={"username": user + "b", "password": password}
    )
    client.headers["Authorization"] = "Bearer " + other["token"]
    check(request("PUT", "/profile", json={"phone": phone})["phone"] == phone,
          "不同账号可填写相同的联系手机号")
    for path in (
        f"/images/{image['id']}/content",
        f"/surveys/{s['id']}/images",
        "/results/" + first["id"],
        f"/surveys/{s['id']}/export",
    ):
        request("GET", path, 404)
    request("POST", f"/tasks/{task_fail}/retry", 404, json={})
    request(
        "POST",
        f"/results/{first['id']}/reviews",
        404,
        json={"base_revision": 2, "detections": []},
    )
    check(
        request("GET", "/tasks")["total"] == 0,
        "其他用户不能读取、编辑、重试或导出他人资料",
    )
    client.headers["Authorization"] = "Bearer " + token
    # Expired leases injected ONLY into isolated integration database.
    database = os.environ.get("TEST_DB", "marinelens_test")
    assert database.endswith("_test")
    db = pymysql.connect(
        host="127.0.0.1",
        port=int(os.environ.get("DB_PORT", "3307")),
        user=os.environ.get("DB_USER", "marinelens"),
        password=os.environ.get("DB_PASSWORD", "local-development-only"),
        database=database,
        autocommit=True,
    )
    with db.cursor() as cur:
        recovery = str(uuid.uuid4())
        cur.execute(
            "INSERT INTO tasks(id,batch_id,user_id,image_id,model_id,weight_id,weight_version,status,attempts,parameters,lease_until,claim_token) VALUES(%s,%s,%s,%s,'fixture-a','fixture-a-fixture-1','fixture-1','RUNNING',1,'{\"confidence\":0.25}',UTC_TIMESTAMP()-INTERVAL 1 SECOND,'old-worker')",
            (recovery, str(uuid.uuid4()), login["user_id"], image["id"]),
        )
    recovered = wait(recovery)
    check(
        recovered["status"] == "COMPLETED" and recovered["attempts"] == 2,
        "工作进程中断后过期租约自动恢复",
    )
    time.sleep(1)
    with db.cursor() as cur:
        cur.execute("SELECT COUNT(*) FROM results WHERE task_id=%s", (recovery,))
        check(cur.fetchone()[0] == 1, "重复轮询不产生重复结果")
        exhausted = str(uuid.uuid4())
        cur.execute(
            "INSERT INTO tasks(id,batch_id,user_id,image_id,model_id,weight_id,weight_version,status,attempts,parameters,lease_until) VALUES(%s,%s,%s,%s,'fixture-a','fixture-a-fixture-1','fixture-1','RUNNING',3,'{}',UTC_TIMESTAMP()-INTERVAL 1 SECOND)",
            (exhausted, str(uuid.uuid4()), login["user_id"], image["id"]),
        )
    check(
        wait(exhausted)["status"] == "FAILED", "超出恢复次数进入失败，不长期显示处理中"
    )
    db.close()
    request("POST", "/import", 403, json={})
    check(True, "指标导入需要独立凭据")
    boards = []
    for mid, acc, latency in [
        ("fixture-a", 0.8, 20.0),
        ("fixture-b", 0.6, 10.0),
        ("fixture-fail", 0.7, None),
    ]:
        bundle = fixture_bundle(mid, acc, latency, run)
        headers = {
            "X-Import-Token": os.environ.get("IMPORT_TOKEN", "local-import-only")
        }
        imported = request("POST", "/import", headers=headers, json=bundle)
        boards.append(imported["leaderboard_id"])
        again = request("POST", "/import", headers=headers, json=bundle)
        check(again["idempotent"], "评测导入幂等 " + mid)
        changed = json.loads(json.dumps(bundle))
        changed["evaluation"]["metrics"]["precision"] = 0.1
        request("POST", "/import", 409, headers=headers, json=changed)
    ranked = request(
        "POST",
        "/leaderboards/" + boards[-1] + "/rank",
        json={"weights": {"map50": 3, "latency_ms": 1}},
    )
    check(
        ranked["items"][0]["model_id"] == "fixture-a"
        and len(ranked["excluded"]) == 1
        and ranked["weights"]["map50"] == 0.75,
        "真实 HTTP 综合计分方向、缺失排除与权重归一化",
    )
    only = request(
        "POST",
        "/leaderboards/" + boards[-1] + "/rank",
        json={
            "weights": {"map50": 3, "latency_ms": 1},
            "visible_model_ids": ["fixture-a"],
        },
    )
    check(
        only["bounds"] == ranked["bounds"]
        and only["items"][0]["score"] == ranked["items"][0]["score"],
        "筛选展示不改变完整榜单参照",
    )
    request(
        "POST",
        "/leaderboards/" + boards[-1] + "/rank",
        400,
        json={"weights": {"map50": 0}},
    )
    check(True, "拒绝全零权重")
    pending_id = "pending-" + run
    weight_bundle = {
        "schema_version": 1,
        "weight": {
            "id": pending_id,
            "model_id": "yolov8s",
            "version": run,
            "sha256": "0" * 64,
            "metadata": {"provenance": "fixture"},
        },
    }
    try:
        imported = request(
            "POST", "/weights/import", headers=headers, json=weight_bundle
        )
        again = request("POST", "/weights/import", headers=headers, json=weight_bundle)
        check(
            not imported["idempotent"] and again["idempotent"],
            "训练权重可在评测前单独登记且导入幂等",
        )
        state = request("GET", "/models/yolov8s")
        check(
            state["evaluation_status"] == "待评测"
            and not state["can_infer"]
            and state["state"] == "服务或权重未就绪"
            and bool(state["readiness_reason"]),
            "权重已登记但无评测时分别显示待评测与运行未就绪，未加载文件不能推理",
        )
        conflict = json.loads(json.dumps(weight_bundle))
        conflict["weight"]["sha256"] = "2" * 64
        request("POST", "/weights/import", 409, headers=headers, json=conflict)
        check(True, "已登记权重版本指纹冲突被拒绝")
    finally:
        cleanup = pymysql.connect(
            host="127.0.0.1",
            port=int(os.environ.get("DB_PORT", "3307")),
            user=os.environ.get("DB_USER", "marinelens"),
            password=os.environ.get("DB_PASSWORD", "local-development-only"),
            database=database,
            autocommit=True,
        )
        with cleanup.cursor() as cur:
            cur.execute("DELETE FROM weights WHERE id=%s", (pending_id,))
        cleanup.close()
    request("POST", "/auth/logout", json={})
    request("GET", "/surveys", 401)
    check(True, "退出后会话令牌撤销")
    result = {
        "started_at": datetime.now(timezone.utc).isoformat(),
        "backend": args.backend,
        "database": database,
        "provenance": "software test fixtures, not model performance",
        "passed": len(checks),
        "failed": 0,
        "elapsed_seconds": time.monotonic() - started,
        "checks": checks,
        "fixture_survey_id": s["id"],
        "fixture_image_id": image["id"],
    }
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n")
    print("PASS TOTAL", len(checks))


if __name__ == "__main__":
    main()
