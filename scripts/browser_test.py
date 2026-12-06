"""Browser acceptance test against the isolated fixture environment, not production."""

import argparse
import io
import json
import time
import uuid
from pathlib import Path
import httpx
from PIL import Image, ImageDraw
from playwright.sync_api import sync_playwright, expect


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--url", default="http://127.0.0.1:5173")
    p.add_argument("--backend", default="http://127.0.0.1:8081")
    p.add_argument("--output", type=Path, required=True)
    p.add_argument(
        "--chromium",
        default=None,
    )
    args = p.parse_args()
    args.output.mkdir(parents=True, exist_ok=True)
    checks = []
    errors = []
    run = "browser" + uuid.uuid4().hex[:10]
    password = uuid.uuid4().hex

    def check(v, name):
        assert v, name
        checks.append(name)
        print("PASS", name, flush=True)

    with httpx.Client(base_url=args.backend, timeout=30) as client:
        r = client.post(
            "/api/auth/register", json={"username": run, "password": password}
        )
        r.raise_for_status()
    with sync_playwright() as pw:
        browser = pw.chromium.launch(
            executable_path=args.chromium, headless=True, args=["--no-sandbox"]
        )
        context = browser.new_context(
            viewport={"width": 1440, "height": 1000}, device_scale_factor=1
        )
        page = context.new_page()
        page.on("pageerror", lambda e: errors.append(str(e)))
        page.goto(args.url, wait_until="networkidle")
        page.screenshot(path=str(args.output / "login.png"), full_page=True)
        page.get_by_placeholder("3–40 字：中文、字母、数字或下划线").fill(run)
        page.get_by_placeholder("至少 8 个字符").fill(password)
        page.get_by_role("button", name="登录", exact=True).click()
        expect(page.get_by_role("heading", name="调查工作台")).to_be_visible()
        check(True, "浏览器登录并加载工作台")
        page.get_by_role("button", name="新建调查", exact=True).click()
        dialog = page.get_by_role("dialog")
        dialog.locator("input").nth(0).fill("浏览器验收 · 人工接口夹具")
        dialog.get_by_role("button", name="保存调查").click()
        expect(page.locator(".survey-toolbar")).to_be_visible()
        check(True, "浏览器创建调查")
        image = Image.new("RGB", (640, 400), "#13465c")
        draw = ImageDraw.Draw(image)
        draw.ellipse((120, 145, 405, 275), fill="#75c6b3")
        draw.polygon([(385, 210), (505, 150), (505, 280)], fill="#75c6b3")
        draw.text((25, 25), "ARTIFICIAL SOFTWARE FIXTURE", fill="white")
        out = io.BytesIO()
        image.save(out, format="PNG")
        page.locator("input[type=file]").set_input_files(
            {
                "name": "browser-fixture.png",
                "mimeType": "image/png",
                "buffer": out.getvalue(),
            }
        )
        expect(page.locator(".image-card")).to_have_count(1, timeout=20000)
        check(True, "浏览器上传图片与缩略图")
        page.locator(".image-card .el-checkbox").click()
        select = page.locator(".inference-bar .el-select")
        select.click()
        page.get_by_role("option").filter(has_text="fixture-a").click()
        page.get_by_role("option").filter(has_text="fixture-b").click()
        page.locator(".page-heading h1").click()
        page.get_by_role("button", name="开始识别").click()
        expect(page.get_by_role("heading", name="每一次判断，都有记录")).to_be_visible()
        expect(page.get_by_role("button", name="查看与复核").first).to_be_visible(
            timeout=30000
        )
        expect(page.get_by_role("button", name="查看与复核")).to_have_count(
            2, timeout=30000
        )
        check(True, "浏览器双模型异步任务与刷新查询")
        page.get_by_role("button", name="查看与复核").first.click()
        dialog = page.get_by_role("dialog").filter(has_text="识别结果与人工复核")
        expect(dialog.locator(".box-canvas")).to_be_visible()
        token = page.evaluate("localStorage.getItem('marine-token')")
        client = httpx.Client(
            base_url=args.backend,
            headers={"Authorization": "Bearer " + token},
            timeout=30,
        )
        tasks = client.get("/api/tasks?size=100").json()["items"]
        task = tasks[0]
        rid = task["result_id"]
        before = client.get("/api/results/" + rid).json()
        dialog.get_by_role("button", name="编辑复核", exact=True).click()
        canvas = dialog.locator(".box-canvas")
        rect = canvas.locator("g rect").first
        box = rect.bounding_box()
        assert box
        # Convert intended +24,+12 original pixels to CSS displacement using the SVG matrix.
        matrix = canvas.evaluate("(s) => ({a:s.getScreenCTM().a,d:s.getScreenCTM().d})")
        cx = box["x"] + box["width"] * 0.4
        cy = box["y"] + box["height"] * 0.4
        page.mouse.move(cx, cy)
        page.mouse.down()
        page.mouse.move(cx + 24 * matrix["a"], cy + 12 * matrix["d"], steps=8)
        page.mouse.up()
        dialog.get_by_role("button", name="确认复核", exact=True).click()
        expect(dialog.get_by_text("复核 v1 已确认", exact=True)).to_be_visible(
            timeout=15000
        )
        after = client.get("/api/results/" + rid).json()
        a = before["detections"][0]["xyxy"]
        b = after["review"]["detections"][0]["xyxy"]
        check(
            abs(b[0] - a[0] - 24) < 1 and abs(b[1] - a[1] - 12) < 1,
            "缩放视图拖动后原图像素位移正确",
        )
        check(after["detections"] == before["detections"], "浏览器复核保留原始预测")
        dialog.get_by_role("button", name="编辑复核", exact=True).click()
        dialog.get_by_role("button", name="补充漏检框", exact=True).click()
        point = canvas.evaluate(
            "(s)=>{const m=s.getScreenCTM(); const a=new DOMPoint(20,20).matrixTransform(m);const b=new DOMPoint(70,65).matrixTransform(m);return {x:a.x,y:a.y,x2:b.x,y2:b.y}}"
        )
        page.mouse.move(point["x"], point["y"])
        page.mouse.down()
        page.mouse.move(point["x2"], point["y2"], steps=8)
        page.mouse.up()
        expect(dialog.locator(".box-list article")).to_have_count(2)
        dialog.get_by_role("button", name="确认复核", exact=True).click()
        expect(dialog.get_by_text("复核 v2 已确认", exact=True)).to_be_visible()
        after = client.get("/api/results/" + rid).json()
        check(
            len(after["review"]["detections"]) == 2
            and after["review"]["detections"][1]["confidence"] is None,
            "浏览器绘制漏检框并保存人工来源",
        )
        page.screenshot(path=str(args.output / "review.png"), full_page=True)
        dialog.get_by_role("button", name="关闭", exact=True).click()
        page.reload(wait_until="networkidle")
        page.get_by_role("button", name="识别记录", exact=False).click()
        page.get_by_role("button", name="查看与复核").first.click()
        dialog = page.get_by_role("dialog").filter(has_text="识别结果与人工复核")
        expect(dialog.locator(".box-list article")).to_have_count(2)
        check(True, "刷新页面重新打开复核恢复两框")
        dialog.get_by_role("button", name="编辑复核", exact=True).click()
        canvas = dialog.locator(".box-canvas")
        rect = canvas.locator("g rect").first
        position = rect.bounding_box()
        assert position
        page.mouse.click(
            position["x"] + position["width"] * 0.5,
            position["y"] + position["height"] * 0.5,
        )
        handle = canvas.locator(".resize-handle")
        position = handle.bounding_box()
        assert position
        matrix = canvas.evaluate("(s)=>({a:s.getScreenCTM().a,d:s.getScreenCTM().d})")
        page.mouse.move(
            position["x"] + position["width"] / 2,
            position["y"] + position["height"] / 2,
        )
        page.mouse.down()
        page.mouse.move(
            position["x"] + position["width"] / 2 + 20 * matrix["a"],
            position["y"] + position["height"] / 2 + 10 * matrix["d"],
            steps=8,
        )
        page.mouse.up()
        dialog.locator(".box-list article").first.locator(".el-select").click()
        page.get_by_role("option", name="珊瑚", exact=True).click()
        dialog.locator(".box-list article").nth(1).get_by_role(
            "button", name="删除误检"
        ).click()
        dialog.get_by_role("button", name="确认复核", exact=True).click()
        expect(dialog.get_by_text("复核 v3 已确认", exact=True)).to_be_visible()
        final = client.get("/api/results/" + rid).json()
        box = final["review"]["detections"][0]
        check(
            len(final["review"]["detections"]) == 1 and box["class_id"] == 5,
            "浏览器类别修改与删除误检持久化",
        )
        check(
            abs(box["xyxy"][2] - b[2] - 20) < 1 and abs(box["xyxy"][3] - b[3] - 10) < 1,
            "浏览器右下角缩放回传原图像素尺寸",
        )
        with page.expect_download() as single:
            dialog.get_by_role("button", name="导出本结果", exact=True).click()
        check(single.value.suggested_filename.endswith(".zip"), "浏览器单份结果导出")
        page.screenshot(path=str(args.output / "review.png"), full_page=True)
        dialog.get_by_role("button", name="关闭", exact=True).click()
        page.get_by_role("button", name="对比", exact=True).first.click()
        compare = page.get_by_role("dialog").filter(has_text="同图双模型对比")
        expect(compare.locator(".box-canvas")).to_have_count(2)
        check(True, "浏览器同图双模型并排展示")
        page.screenshot(path=str(args.output / "compare.png"), full_page=True)
        compare.locator(".el-dialog__headerbtn").click()
        page.get_by_role("button", name="调查工作台", exact=False).click()
        expect(page.locator(".image-card")).to_have_count(1)
        with page.expect_download() as download:
            page.get_by_role("button", name="导出 ZIP", exact=True).click()
        check(
            download.value.suggested_filename.endswith(".zip"), "浏览器下载统计结果 ZIP"
        )
        page.screenshot(path=str(args.output / "workspace.png"), full_page=True)
        page.get_by_role("button", name="模型库", exact=False).click()
        expect(page.get_by_role("heading", name="认识模型，再作选择")).to_be_visible()
        unregistered = page.locator(".model-card").filter(
            has=page.get_by_role("heading", name="YOLOv8s", exact=True)
        )
        expect(unregistered).to_have_count(1)
        expect(unregistered).to_contain_text("待登记权重")
        expect(
            unregistered.get_by_role("button", name="用于识别", exact=True)
        ).to_be_disabled()
        check(True, "模型卡片显示未登记权重，且禁止用于识别")
        page.get_by_role("button", name="模型排行榜", exact=False).click()
        expect(page.locator(".ranking-controls")).to_be_visible()
        page.get_by_text("自选综合排名", exact=True).click()
        page.get_by_role("button", name="应用权重").click()
        expect(page.locator(".bounds")).to_be_visible()
        check(True, "浏览器综合排名与完整参照说明")
        page.screenshot(path=str(args.output / "rankings.png"), full_page=True)
        page.set_viewport_size({"width": 390, "height": 844})
        page.get_by_role("button", name="展开导航", exact=True).click()
        page.locator(".sidebar nav").get_by_role(
            "button", name="调查工作台", exact=True
        ).click()
        expect(page.locator(".image-card img")).to_have_count(1)
        page.locator(".image-card img").evaluate("async e => { await e.decode(); }")
        page.screenshot(
            path=str(args.output / "mobile.png"),
            full_page=True,
            animations="disabled",
        )
        check(
            page.evaluate(
                "document.documentElement.scrollWidth <= window.innerWidth + 1"
            ),
            "移动端页面无横向溢出",
        )
        check(not errors, "浏览器运行无未捕获 JS 错误")
        client.close()
        browser.close()
    result = {
        "passed": len(checks),
        "failed": 0,
        "checks": checks,
        "console_errors": errors,
        "provenance": "artificial fixtures; UI/system validation only",
    }
    (args.output / "results.json").write_text(
        json.dumps(result, ensure_ascii=False, indent=2) + "\n"
    )
    print("PASS TOTAL", len(checks))


if __name__ == "__main__":
    main()
