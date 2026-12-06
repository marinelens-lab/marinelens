"""Check task-one navigation, UI uploads and desktop/mobile layouts in the isolated demo."""

import argparse
import json
import uuid
from pathlib import Path
import httpx
import pymysql
from playwright.sync_api import sync_playwright, expect
from email_fixture import register_fixture_user


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--image", type=Path, required=True)
    p.add_argument("--chromium", required=True)
    p.add_argument("--output", type=Path, required=True)
    p.add_argument("--database", required=True)
    p.add_argument("--mysql-socket", required=True)
    p.add_argument("--backend", default="http://localhost:8081")
    p.add_argument("--url", default="http://localhost:5173")
    args = p.parse_args()
    assert args.database.startswith("marinelens_task1_") and args.database.endswith(
        "_demo"
    )
    args.output.mkdir(parents=True, exist_ok=True)
    client = httpx.Client(base_url=args.backend + "/api", timeout=60)
    username, password = "界面验收" + uuid.uuid4().hex[:8], uuid.uuid4().hex
    user = register_fixture_user(client, username, password)
    auth = client.post(
        "/auth/login", json={"username": username, "password": password}
    ).json()
    client.headers["Authorization"] = "Bearer " + auth["token"]
    survey = client.post(
        "/surveys",
        json={
            "name": "近岸样本整理 · 界面验收",
            "description": "RUOD公开样本；软件流程验收，非现场调查。",
            "location": "公开数据示例",
            "survey_date": None,
        },
    ).json()
    checks, errors = [], []

    def check(ok, label):
        assert ok, label
        checks.append(label)
        print("PASS", label, flush=True)

    with sync_playwright() as pw:
        b = pw.chromium.launch(executable_path=args.chromium, args=["--no-sandbox"])
        page = b.new_page(viewport={"width": 1440, "height": 1000})
        page.on("pageerror", lambda e: errors.append(str(e)))
        page.goto(args.url, wait_until="networkidle")
        page.evaluate(
            '(a)=>{localStorage.setItem("marine-token",a.token);localStorage.setItem("marine-user",a.username)}',
            auth,
        )
        page.reload(wait_until="networkidle")
        expect(page.locator(".upload-empty")).to_be_visible()
        page.locator("input[type=file]").set_input_files(str(args.image))
        expect(page.locator(".image-card")).to_have_count(1, timeout=30000)
        expect(page.locator(".image-card img")).to_have_count(1)
        page.locator(".image-card img").evaluate("async e=>await e.decode()")
        check(True, "浏览器上传真实图片并显示缩略图")
        page.locator(".image-card .el-checkbox").click()

        def nav(name):
            page.locator(".sidebar nav").get_by_role(
                "button", name=name, exact=False
            ).click()

        nav("模型库")
        page.get_by_placeholder("搜索模型名称或家族").fill("YOLO11")
        expect(page.locator(".model-card")).to_have_count(1)
        page.get_by_placeholder("搜索模型名称或家族").fill("")
        expect(page.locator(".model-card")).to_have_count(3)
        page.screenshot(
            path=str(args.output / "models.png"), full_page=True, animations="disabled"
        )
        check(True, "模型库搜索和正式权重状态展示")
        nav("模型排行榜")
        expect(page.locator(".el-table__body-wrapper tbody tr")).to_have_count(3)
        full = client.post(
            "/leaderboards/" + client.get("/leaderboards").json()[0]["id"] + "/rank",
            json={"weights": {"map50_95": 1}},
        ).json()
        board = full["version"]
        filtered = client.post(
            f"/leaderboards/{board}/rank",
            json={"weights": {"map50_95": 1}, "visible_model_ids": ["yolo11s"]},
        ).json()
        check(
            filtered["bounds"] == full["bounds"] and len(filtered["items"]) == 1,
            "筛选榜单保留同一归一化参照",
        )
        page.locator(".ranking-display-filter .el-select").click()
        page.get_by_role("option", name="YOLO11s", exact=True).click()
        page.get_by_role("heading", name="按指标，选择适合的模型").click()
        expect(page.locator(".el-table__body-wrapper tbody tr")).to_have_count(1)
        page.get_by_role("button", name="用于识别", exact=True).click()
        expect(page.locator(".image-card .el-checkbox")).to_have_class(
            __import__("re").compile("is-checked")
        )
        expect(page.locator(".inference-bar")).to_contain_text("YOLO11s")
        check(True, "排行榜选择模型返回工作台且保留已选图片")
        page.screenshot(
            path=str(args.output / "workspace-selection.png"),
            full_page=True,
            animations="disabled",
        )
        # Test normal empty/history pages and original collaboration entrances.
        nav("识别记录")
        expect(page.get_by_role("heading", name="识别记录", exact=True)).to_be_visible()
        nav("社区")
        expect(page.locator(".community")).to_be_visible()
        nav("个人主页")
        expect(page.locator(".profile-grid")).to_be_visible()
        check(True, "识别记录、社区、个人主页入口保持可用")
        page.set_viewport_size({"width": 390, "height": 844})
        for name in ("调查工作台", "模型库", "模型排行榜", "识别记录"):
            page.get_by_role("button", name="展开导航").click()
            nav(name)
            expect(page.locator(".sidebar")).not_to_have_class(
                __import__("re").compile(r"\bopen\b")
            )
            check(
                page.evaluate("document.documentElement.scrollWidth<=innerWidth"),
                f"手机{name}无页面横向溢出",
            )
            if page.locator(".image-card").count():
                expect(page.locator(".image-card img")).to_have_count(
                    page.locator(".image-card").count()
                )
                for im in page.locator(".image-card img").all():
                    im.evaluate("async e=>await e.decode()")
            page.screenshot(
                path=str(
                    args.output
                    / f'mobile-{dict(调查工作台="workspace",模型库="models",模型排行榜="rankings",识别记录="records")[name]}.png'
                ),
                full_page=True,
                animations="disabled",
            )
        # Promote only this generated disposable account, to capture the final admin state.
        db = pymysql.connect(
            unix_socket=args.mysql_socket,
            user="root",
            database=args.database,
            autocommit=True,
        )
        with db.cursor() as c:
            c.execute(
                "UPDATE users SET account_role='ADMIN' WHERE id=%s", (user["id"],)
            )
        db.close()
        page.set_viewport_size({"width": 1440, "height": 1000})
        page.reload(wait_until="networkidle")
        nav("管理后台")
        page.get_by_role("button", name="模型管理", exact=True).click()
        expect(page.get_by_text("可用于识别", exact=True)).to_have_count(3)
        expect(page.get_by_text("已评测", exact=True)).to_have_count(3)
        page.screenshot(
            path=str(args.output / "admin-models.png"),
            full_page=True,
            animations="disabled",
        )
        check(not errors, "补充界面验收无未捕获JavaScript错误")
        b.close()
    (args.output / "ui-results.json").write_text(
        json.dumps(
            {
                "passed": len(checks),
                "failed": 0,
                "checks": checks,
                "console_errors": errors,
            },
            ensure_ascii=False,
            indent=2,
        )
        + "\n"
    )


if __name__ == "__main__":
    main()
