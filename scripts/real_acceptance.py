"""Exercise the first release with registered RUOD weights and real images.

Uses a registered acceptance account and retains the new survey and its records.
Review edits test software persistence; they are not expert annotation or accuracy evidence.
"""

import argparse
import copy
import io
import json
import math
import os
import re
import time
import uuid
import zipfile
from datetime import datetime, timezone
from pathlib import Path

import httpx
from PIL import Image
from playwright.sync_api import expect, sync_playwright


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--backend", default="http://127.0.0.1:8080")
    p.add_argument("--url", default="http://127.0.0.1:5173")
    p.add_argument("--evaluation-root", type=Path, required=True)
    p.add_argument("--image", type=Path, action="append", required=True)
    p.add_argument("--output", type=Path, required=True)
    p.add_argument(
        "--chromium", default=None, help="Optional existing Chromium executable"
    )
    args = p.parse_args()
    username = os.environ.get("ACCEPTANCE_USERNAME")
    password = os.environ.get("ACCEPTANCE_PASSWORD")
    if not username or not password:
        p.error("请使用已注册的普通验收账号设置 ACCEPTANCE_USERNAME 和 ACCEPTANCE_PASSWORD")
    args.output.mkdir(parents=True, exist_ok=True)
    checks, errors, result_records = [], [], []
    client = httpx.Client(base_url=args.backend + "/api", timeout=180)

    def check(value, name):
        assert value, name
        checks.append(name)
        print("PASS", name, flush=True)

    def request(method, path, **kw):
        response = client.request(method, path, **kw)
        response.raise_for_status()
        return response.json()

    def wait_for_canvas_images(scope):
        for image in scope.locator(".box-canvas image").all():
            expect(image).to_have_attribute("href", re.compile(r"^blob:"))
            image.evaluate(
                "async (e) => { const i = new Image(); i.src = e.getAttribute('href'); await i.decode(); }"
            )

    check(request("GET", "/health")["database"] == "mysql", "真实MySQL健康检查")
    board = None
    expected = {}
    for model in ("yolov8s", "yolo11s", "rtdetr-l"):
        source = args.evaluation_root / f"{model}-seed2026-b8-v1/evaluation.json"
        if not source.exists():
            source = args.evaluation_root / f"{model}-evaluation.json"
        document = json.loads(source.read_text())
        ev = document["evaluation"]
        assert ev["metadata"]["provenance"] == "real"
        expected[model] = ev
        headers = {"X-Import-Token": os.environ["IMPORT_TOKEN"]}
        imported = request("POST", "/import", json=document, headers=headers)
        board = imported.get("leaderboard_id", board)
        check(
            request("POST", "/import", json=document, headers=headers)["idempotent"],
            model + "正式评测导入及幂等重导",
        )
    login = request(
        "POST", "/auth/login", json={"username": username, "password": password}
    )
    client.headers["Authorization"] = "Bearer " + login["token"]
    if board is None:
        board = request("GET", "/leaderboards")[0]["id"]
    models = request("GET", "/models")
    check(
        len(models) == 3 and all(m["can_infer"] for m in models),
        "生产环境三模型真实权重就绪且无fixture模型",
    )
    rankings = {}
    for metric in ("map50_95", "precision", "latency_ms"):
        ranked = request(
            "POST", f"/leaderboards/{board}/rank", json={"weights": {metric: 1}}
        )
        check(len(ranked["items"]) == 3, metric + "榜单包含三模型")
        for row in ranked["items"]:
            actual = row["metrics"]
            source = expected[row["model_id"]]["metrics"]
            assert actual.keys() == source.keys()
            for key in source:
                if key == "per_class_ap":
                    assert actual[key].keys() == source[key].keys()
                    assert all(
                        math.isclose(
                            actual[key][c], source[key][c], rel_tol=1e-12, abs_tol=1e-12
                        )
                        for c in source[key]
                    )
                elif key == "missing_reasons" or source[key] is None:
                    assert actual[key] == source[key]
                else:
                    assert math.isclose(
                        actual[key], source[key], rel_tol=1e-12, abs_tol=1e-12
                    )
        rankings[metric] = [r["model_id"] for r in ranked["items"]]
    composite = request(
        "POST",
        f"/leaderboards/{board}/rank",
        json={"weights": {"map50_95": 3, "latency_ms": 1}},
    )
    check(
        len(composite["items"]) == 3 and composite["weights"]["map50_95"] == 0.75,
        "真实指标综合排名与权重归一化",
    )
    survey_name = "首版真实模型验收 · RUOD公开图片 · " + uuid.uuid4().hex[:8]
    survey = request(
        "POST",
        "/surveys",
        json={
            "name": survey_name,
            "description": "软件验收演示；非现场调查。复核编辑为功能检查，不作专家标注或精度证据。",
            "location": None,
            "survey_date": None,
        },
    )
    files = [
        ("files", (path.name, path.read_bytes(), "image/jpeg")) for path in args.image
    ]
    uploaded = request("POST", f"/surveys/{survey['id']}/images", files=files)
    check(
        len(uploaded) == len(files) and all(r["ok"] for r in uploaded),
        "批量上传真实RUOD图片",
    )
    image_ids = [r["image"]["id"] for r in uploaded]
    children = request(
        "POST",
        "/tasks",
        json={"image_ids": image_ids, "model_ids": ["yolov8s", "yolo11s"]},
    )["children"]
    children += request(
        "POST", "/tasks", json={"image_ids": image_ids[:1], "model_ids": ["rtdetr-l"]}
    )["children"]
    pending = {r["task"]["id"] for r in children}
    deadline = time.monotonic() + 240
    while pending and time.monotonic() < deadline:
        tasks = request("GET", f"/tasks?survey_id={survey['id']}&size=100")["items"]
        for task in tasks:
            assert task["status"] != "FAILED", task.get("error")
            if task["id"] in pending and task["status"] == "COMPLETED":
                result_records.append(request("GET", "/results/" + task["result_id"]))
                pending.remove(task["id"])
        time.sleep(0.4)
    check(
        not pending and len(result_records) == len(children),
        "三模型真实异步推理任务全部完成",
    )
    for result in result_records:
        assert result["provenance"] == "real"
        assert (
            result["weight_version"]
            == expected[result["model_id"]]["weight"]["version"]
        )
        assert result[
            "detections"
        ], "Selected acceptance image should produce detections"
        for box in result["detections"]:
            x1, y1, x2, y2 = box["xyxy"]
            assert 0 <= x1 < x2 <= result["width"] and 0 <= y1 < y2 <= result["height"]
    check(True, "真实预测来源、权重版本、十类坐标及非空检测核查")
    same_image = [r for r in result_records if r["image_id"] == image_ids[0]]
    check(
        len(same_image) == 3 and len({r["model_id"] for r in same_image}) == 3,
        "同图三模型独立结果与归属",
    )
    first = result_records[0]
    original = copy.deepcopy(first["detections"])
    review = copy.deepcopy(original)
    review[0]["class_id"] = (review[0]["class_id"] + 1) % 10
    review[0]["xyxy"] = [1, 2, min(80, first["width"]), min(70, first["height"])]
    review.append(
        {
            "id": "acceptance-manual",
            "class_id": 0,
            "xyxy": [2, 2, 12, 12],
            "confidence": None,
            "source": "manual",
        }
    )
    request(
        "POST",
        f"/results/{first['id']}/reviews",
        json={"base_revision": 0, "detections": review, "confirmed": True},
    )
    reopened = request("GET", "/results/" + first["id"])
    check(
        reopened["detections"] == original
        and reopened["review"]["detections"][0]["xyxy"] == review[0]["xyxy"],
        "真实预测保留、复核类别/坐标修改及重新读取",
    )
    check(
        reopened["review"]["detections"][-1]["confidence"] is None,
        "真实结果补充漏检保存人工来源",
    )
    for scope in ("original", "reviewed"):
        stats = request(
            "GET", f"/surveys/{survey['id']}/stats?scope={scope}&include_diver=true"
        )
        expected_count = (
            sum(len(r["detections"]) for r in result_records)
            if scope == "original"
            else len(review)
        )
        check(
            sum(c["count"] for c in stats["classes"]) == expected_count,
            scope + "统计与真实/复核目标数一致",
        )
    response = client.get(
        f"/surveys/{survey['id']}/export?scope=reviewed&result_id={first['id']}"
    )
    response.raise_for_status()
    (args.output / "reviewed-result.zip").write_bytes(response.content)
    with zipfile.ZipFile(io.BytesIO(response.content)) as z:
        manifest = json.loads(z.read("manifest.json"))
        pngs = [n for n in z.namelist() if n.endswith(".png")]
        check(
            "details.csv" in z.namelist()
            and len(pngs) == 1
            and len(manifest["records"]) == 1,
            "真实结果导出CSV、标注PNG、可追溯JSON",
        )
        with Image.open(io.BytesIO(z.read(pngs[0]))) as image:
            check(
                image.size == (first["width"], first["height"]),
                "导出标注图保持原图尺寸",
            )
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
        expect(page.get_by_role("heading", name="调查工作台")).to_be_visible()
        expect(page.locator(".image-card")).to_have_count(len(image_ids))
        expect(page.locator(".image-card img")).to_have_count(len(image_ids))
        for thumbnail in page.locator(".image-card img").all():
            thumbnail.evaluate("async e => { await e.decode(); }")
        check(True, "浏览器登录、调查和真实图片持久化展示")
        page.screenshot(path=str(args.output / "workspace.png"), full_page=True)
        page.locator(".image-card .el-checkbox").first.click()
        page.locator(".inference-bar .el-select").click()
        page.get_by_role("option").filter(has_text="YOLOv8s").click()
        page.get_by_role("option").filter(has_text="RT-DETR").click()
        page.locator(".page-heading h1").click()
        page.get_by_role("button", name="开始识别", exact=True).click()
        expected_tasks = len(children) + 2
        expect(page.get_by_role("button", name="查看与复核")).to_have_count(
            expected_tasks, timeout=90000
        )
        check(True, "浏览器选择真实模型并完成同图双模型异步识别")
        page.get_by_role("button", name="模型库", exact=False).click()
        expect(page.get_by_role("button", name="用于识别")).to_have_count(3)
        check(
            page.get_by_role("button", name="用于识别").all()[0].is_enabled(),
            "浏览器正式模型可用于识别",
        )
        page.screenshot(path=str(args.output / "models.png"), full_page=True)
        page.get_by_role("button", name="模型排行榜", exact=False).click()
        expect(page.locator(".ranking-controls")).to_be_visible()
        expect(page.locator(".benchmark-context")).to_contain_text("RTX 4080 SUPER")
        check(
            "61.71" in page.locator(".el-table").inner_text(),
            "浏览器展示真实RUOD指标与GPU条件",
        )
        page.get_by_text("自选综合排名", exact=True).click()
        page.get_by_role("button", name="应用权重").click()
        expect(page.locator(".bounds")).to_be_visible()
        check(True, "浏览器真实综合排名和归一化参照")
        page.screenshot(path=str(args.output / "rankings.png"), full_page=True)
        page.get_by_role("button", name="识别记录", exact=False).click()
        expect(page.get_by_role("button", name="查看与复核")).to_have_count(
            expected_tasks
        )
        page.get_by_role("button", name="对比", exact=True).first.click()
        compare = page.get_by_role("dialog").filter(has_text="同图双模型对比")
        expect(compare.locator(".box-canvas")).to_have_count(2)
        for canvas in compare.locator(".box-canvas").all():
            expect(canvas.locator("g rect").first).to_be_visible()
        check(True, "浏览器同图真实模型预测并排对比")
        compare.locator(".comparison-toolbar .el-tag__close").last.click()
        expect(compare.locator(".box-canvas")).to_have_count(0)
        compare.locator(".comparison-toolbar .el-select").click()
        page.get_by_role("option").filter(has_text="yolo11s").click()
        compare.locator(".el-dialog__title").click()
        expect(compare.locator(".box-canvas")).to_have_count(2)
        expect(compare.locator(".compare-grid")).to_contain_text("yolo11s")
        check(True, "三模型同图结果中切换所对比的两份结果")
        wait_for_canvas_images(compare)
        page.screenshot(
            path=str(args.output / "compare.png"), full_page=True, animations="disabled"
        )
        compare.locator(".el-dialog__headerbtn").click()
        page.get_by_role("button", name="查看与复核").first.click()
        dialog = page.get_by_role("dialog").filter(has_text="识别结果与人工复核")
        expect(dialog.locator(".box-canvas")).to_be_visible()
        wait_for_canvas_images(dialog)
        page.screenshot(
            path=str(args.output / "detections.png"),
            full_page=True,
            animations="disabled",
        )
        before_count = dialog.locator(".box-list article").count()
        dialog.get_by_role("button", name="编辑复核", exact=True).click()
        dialog.get_by_role("button", name="补充漏检框", exact=True).click()
        canvas = dialog.locator(".box-canvas")
        point = canvas.evaluate(
            "(s)=>{const m=s.getScreenCTM();const a=new DOMPoint(20,20).matrixTransform(m);"
            "const b=new DOMPoint(70,65).matrixTransform(m);return {x:a.x,y:a.y,x2:b.x,y2:b.y}}"
        )
        page.mouse.move(point["x"], point["y"])
        page.mouse.down()
        page.mouse.move(point["x2"], point["y2"], steps=8)
        page.mouse.up()
        expect(dialog.locator(".box-list article")).to_have_count(before_count + 1)
        dialog.get_by_role("button", name="确认复核", exact=True).click()
        expect(dialog.get_by_text("复核 v1 已确认", exact=True)).to_be_visible()
        check(True, "浏览器真实结果补框并保存人工复核")
        page.screenshot(path=str(args.output / "review.png"), full_page=True)
        with page.expect_download() as download:
            dialog.get_by_role("button", name="导出本结果", exact=True).click()
        download.value.save_as(str(args.output / "browser-reviewed-result.zip"))
        check(True, "浏览器下载真实复核结果ZIP")
        page.reload(wait_until="networkidle")
        page.get_by_role("button", name="识别记录", exact=False).click()
        page.locator(".filter-grid .el-select").first.click()
        page.get_by_role("option", name=survey_name, exact=True).click()
        page.get_by_role("button", name="筛选", exact=True).click()
        expect(page.get_by_role("button", name="查看与复核")).to_have_count(
            expected_tasks
        )
        page.get_by_role("button", name="查看与复核").first.click()
        dialog = page.get_by_role("dialog").filter(has_text="识别结果与人工复核")
        expect(dialog.locator(".box-list article")).to_have_count(before_count + 1)
        check(True, "浏览器刷新后真实任务与结果仍可读取")
        check(not errors, "真实模型页面无未捕获JavaScript错误")
        browser.close()
    tasks = request("GET", f"/tasks?survey_id={survey['id']}&size=100")["items"]
    result_records = [request("GET", "/results/" + task["result_id"]) for task in tasks]
    check(
        len(result_records) == expected_tasks
        and all(r["provenance"] == "real" for r in result_records),
        "接口和浏览器创建的结果均为真实模型输出",
    )
    report = {
        "checked_at": datetime.now(timezone.utc).isoformat(),
        "passed": len(checks),
        "failed": 0,
        "checks": checks,
        "console_errors": errors,
        "survey_id": survey["id"],
        "leaderboard_id": board,
        "rankings": rankings,
        "source_images": [
            {"name": r["image"]["original_name"], "sha256": r["image"]["sha256"]}
            for r in uploaded
        ],
        "results": [
            {
                k: r[k]
                for k in ("id", "model_id", "image_id", "weight_version", "provenance")
            }
            | {
                "detections": len(r["detections"]),
                "runtime": r["metadata"].get("runtime"),
            }
            for r in result_records
        ],
        "provenance": "real RUOD fine-tuned weights; public RUOD images; synthetic review edits for software acceptance only",
    }
    (args.output / "results.json").write_text(
        json.dumps(report, ensure_ascii=False, indent=2) + "\n"
    )
    client.close()
    print("PASS TOTAL", len(checks), flush=True)


if __name__ == "__main__":
    main()
