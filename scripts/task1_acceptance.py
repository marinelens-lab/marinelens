"""Local task-one acceptance against an explicitly disposable database.

Never runs against the normal marinelens database. Creates its own accounts and
recreates only the unreferenced seeded RT-DETR catalog entry to exercise the UI.
Passwords and session tokens are generated in memory, never written to evidence.
"""

import argparse
import json
import os
import uuid
from pathlib import Path

import httpx
import pymysql
from playwright.sync_api import expect, sync_playwright
from email_fixture import register_fixture_user


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--database", required=True)
    p.add_argument("--mysql-socket", required=True)
    p.add_argument("--backend", default="http://localhost:8081")
    p.add_argument("--url", default="http://localhost:5173")
    p.add_argument("--weights", type=Path, required=True)
    p.add_argument("--evaluation-root", type=Path, required=True)
    p.add_argument("--output", type=Path, required=True)
    p.add_argument("--chromium", required=True)
    args = p.parse_args()
    assert args.database.startswith("marinelens_task1_") and args.database.endswith(
        ("_test", "_demo")
    )
    args.output.mkdir(parents=True, exist_ok=True)
    client = httpx.Client(base_url=args.backend + "/api", timeout=180)
    checks, errors = [], []

    def check(ok, label):
        assert ok, label
        checks.append(label)
        print("PASS", label, flush=True)

    def req(method, path, **kwargs):
        r = client.request(method, path, **kwargs)
        r.raise_for_status()
        return r.json()

    username, password = "接入验收" + uuid.uuid4().hex[:8], uuid.uuid4().hex
    user = register_fixture_user(client, username, password)
    login = req(
        "POST", "/auth/login", json={"username": username, "password": password}
    )
    client.headers["Authorization"] = "Bearer " + login["token"]
    check(
        client.get("/admin/models/readiness").status_code == 403,
        "普通用户无法访问模型管理接口",
    )
    db = pymysql.connect(
        unix_socket=args.mysql_socket,
        user="root",
        database=args.database,
        autocommit=True,
    )
    with db.cursor() as c:
        c.execute("SELECT COUNT(*) FROM weights WHERE model_id='rtdetr-l'")
        assert (
            c.fetchone()[0] == 0
        ), "Use a fresh disposable database for catalog creation acceptance"
        c.execute("DELETE FROM model_registration_attempts WHERE model_id='rtdetr-l'")
        c.execute("DELETE FROM models WHERE id='rtdetr-l'")
        c.execute("UPDATE users SET account_role='ADMIN' WHERE id=%s", (user["id"],))
    db.close()
    rt_doc = json.loads((args.evaluation_root / "rtdetr-l-evaluation.json").read_text())
    weight = args.weights / (rt_doc["evaluation"]["weight"]["id"] + ".pt")
    proof = args.weights / (rt_doc["evaluation"]["weight"]["id"] + ".weight.json")
    with sync_playwright() as pw:
        browser = pw.chromium.launch(
            executable_path=args.chromium, headless=True, args=["--no-sandbox"]
        )
        page = browser.new_page(viewport={"width": 1440, "height": 1000})
        page.on("pageerror", lambda e: errors.append(str(e)))
        page.goto(args.url, wait_until="networkidle")
        page.get_by_label("用户名", exact=True).fill(username)
        page.get_by_label("密码", exact=True).fill(password)
        page.get_by_role("button", name="登录", exact=True).click()
        page.locator(".sidebar .nav-group").get_by_role(
            "button", name="管理后台", exact=True
        ).click()
        page.get_by_role("button", name="模型管理", exact=True).click()
        page.get_by_role("button", name="新增模型", exact=True).click()
        dialog = page.get_by_role("dialog").filter(has_text="第一步：基本资料")
        dialog.get_by_role("textbox", name="模型名称", exact=True).fill("RT-DETR-l")
        dialog.get_by_role("textbox", name="模型编号", exact=True).fill("rtdetr-l")
        dialog.locator(".el-select").click()
        page.get_by_role("option", name="RT-DETR", exact=True).click()
        dialog.get_by_role("button", name="保存并登记权重").click()
        register = page.get_by_role("dialog").filter(
            has_text="登记正式权重 · 校验与启用"
        )
        expect(register).to_be_visible()
        check(True, "管理员页面创建模型后自动进入权重登记")
        # A wrong checkpoint must fail without altering the working registry.
        before = (args.weights / "registry.json").read_bytes()
        with proof.open("rb") as f:
            failed = client.post(
                "/admin/models/rtdetr-l/weights",
                data={"trusted": "true"},
                files={
                    "file": ("invalid.pt", b"invalid"),
                    "proof": (proof.name, f, "application/json"),
                },
            )
        check(
            failed.status_code == 400 and "SHA256" in failed.json()["error"],
            "错误权重给出SHA256失败原因",
        )
        check(
            (args.weights / "registry.json").read_bytes() == before,
            "失败登记不改变当前运行权重",
        )
        register.get_by_label("正式权重文件").set_input_files(str(weight))
        register.get_by_label("权重来源JSON").set_input_files(str(proof))
        register.locator(".el-checkbox").click()
        expect(register.get_by_role("checkbox")).to_be_checked()
        register.get_by_role("button", name="校验并启用权重").click()
        expect(register.get_by_text("校验通过，权重已登记", exact=True)).to_be_visible(
            timeout=180000
        )
        page.screenshot(
            path=str(args.output / "admin-weight-validated.png"), full_page=True
        )
        check(True, "管理员页面完成真实权重上传、CPU试推理和启用")
        row = next(
            m for m in req("GET", "/admin/models/readiness") if m["id"] == "rtdetr-l"
        )
        check(
            row["can_infer"] and row["evaluation_status"] == "待评测",
            "可运行与已评测状态独立管理",
        )
        attempts = req("GET", "/admin/models/rtdetr-l/registrations")
        check(
            {a["status"] for a in attempts} == {"FAILED", "READY"},
            "登记失败原因和成功记录可追溯",
        )
        register.get_by_role("button", name="关闭", exact=True).click()
        for model in ("yolov8s", "yolo11s", "rtdetr-l"):
            doc = json.loads(
                (args.evaluation_root / f"{model}-evaluation.json").read_text()
            )
            req(
                "POST",
                "/import",
                json=doc,
                headers={"X-Import-Token": os.environ["IMPORT_TOKEN"]},
            )
        req("PATCH", "/admin/models/rtdetr-l/status", json={"active": False})
        check(
            "rtdetr-l" not in {m["id"] for m in req("GET", "/models")},
            "下架模型从新任务可选项移除",
        )
        req("PATCH", "/admin/models/rtdetr-l/status", json={"active": True})
        check(
            all(
                m["can_infer"] and m["evaluation_status"] == "已评测"
                for m in req("GET", "/models")
            ),
            "三份正式RUOD权重及真实评测一致就绪",
        )
        page.get_by_role("button", name="刷新状态", exact=True).click()
        page.screenshot(path=str(args.output / "admin-models.png"), full_page=True)
        # Invalid proof shapes must be actionable client errors, not server crashes.
        for malformed in (b"null", b'{"schema_version":1,"evaluation":[]}'):
            r = client.post(
                "/admin/models/rtdetr-l/weights",
                data={"trusted": "true"},
                files={
                    "file": ("invalid.pt", b"invalid"),
                    "proof": ("bad.json", malformed, "application/json"),
                },
            )
            check(r.status_code == 400, "异常来源JSON安全拒绝")
        page.set_viewport_size({"width": 390, "height": 844})
        page.get_by_role("button", name="展开导航").click()
        page.locator(".sidebar .nav-group").get_by_role(
            "button", name="模型库", exact=False
        ).click()
        expect(page.locator(".model-card")).to_have_count(3)
        check(
            page.evaluate("document.documentElement.scrollWidth <= innerWidth"),
            "手机模型库无页面横向溢出",
        )
        page.screenshot(path=str(args.output / "mobile-models.png"), full_page=True)
        page.get_by_role("button", name="展开导航").click()
        page.locator(".sidebar .nav-group").get_by_role(
            "button", name="个人主页", exact=True
        ).click()
        expect(page.locator(".profile-grid")).to_be_visible()
        check(True, "窄屏导航及原个人主页入口可用")
        check(not errors, "管理员页面无未捕获JavaScript错误")
        browser.close()
    (args.output / "registration-results.json").write_text(
        json.dumps(
            {
                "checks": checks,
                "passed": len(checks),
                "failed": 0,
                "errors": errors,
                "database": args.database,
                "model_id": "rtdetr-l",
                "weight_sha256": rt_doc["evaluation"]["weight"]["sha256"],
                "note": "Temporary isolated acceptance accounts; CPU smoke is a functional check, not an accuracy benchmark.",
            },
            ensure_ascii=False,
            indent=2,
        )
        + "\n"
    )
    client.close()


if __name__ == "__main__":
    main()
