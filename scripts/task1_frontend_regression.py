"""Browser regression for task-one version selection, comparison races and mobile navigation.

All /api/** requests are intercepted. No accounts, tasks or database records are
created. By default serves the already-built frontend/dist on a private temporary
port, leaving the user's preview server unchanged. Run npm --prefix frontend run
build first. Fixture responses test UI behavior, never detection accuracy.
"""

import argparse
import base64
import copy
import json
import threading
from contextlib import contextmanager
from datetime import datetime, timezone
from functools import partial
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urlparse

from playwright.sync_api import expect, sync_playwright

REPO = Path(__file__).resolve().parents[1]
SHA1, SHA2 = "1" * 64, "2" * 64
PNG = base64.b64decode(
    "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aX1cAAAAASUVORK5CYII="
)
CLASSES = [
    "holothurian",
    "echinus",
    "scallop",
    "starfish",
    "fish",
    "corals",
    "diver",
    "cuttlefish",
    "turtle",
    "jellyfish",
]
NAMES = [("yolo11s", "YOLO11s"), ("yolov8s", "YOLOv8s"), ("rtdetr-l", "RT-DETR-l")]


def weight(model_id, version="v1", sha=SHA1):
    return {
        "id": f"{model_id}-{version}",
        "model_id": model_id,
        "version": version,
        "sha256": sha,
        "metadata": {},
    }


def model(model_id, name):
    w = weight(model_id)
    return {
        "id": model_id,
        "name": name,
        "family": "test",
        "adapter": "RTDETR" if model_id == "rtdetr-l" else "YOLO",
        "scale": "s",
        "can_infer": True,
        "state": "可用",
        "evaluation_status": "已评测",
        "active_weight": copy.deepcopy(w),
        "weights": [copy.deepcopy(w)],
        "classes": CLASSES,
    }


class MockAPI:
    def __init__(self):
        self.models = [model(*item) for item in NAMES]
        self.survey = {
            "id": "review-survey",
            "name": "隔离回归样本",
            "description": "UI fixture only",
            "survey_date": None,
            "location": None,
        }
        self.image = {
            "id": "review-image",
            "survey_id": self.survey["id"],
            "original_name": "fixture.png",
            "width": 320,
            "height": 180,
        }
        self.tasks = [
            {
                "id": f"task-{i}",
                "result_id": f"result-{i}",
                "image_id": self.image["id"],
                "model_id": mid,
                "weight_version": "v1",
                "status": "COMPLETED",
                "original_name": self.image["original_name"],
                "attempts": 1,
                "created_at": "2026-12-05T00:00:00Z",
            }
            for i, (mid, _) in enumerate(NAMES)
        ]
        self.task_posts = []
        self.created_tasks = 0
        self.held = []
        self.hold_results = False
        self.unhandled = []

    def advance(self):
        w = weight("yolo11s", "v2", SHA2)
        self.models[0]["weights"].append(copy.deepcopy(w))
        self.models[0]["active_weight"] = w

    def rank(self):
        return {
            "version": "review-board",
            "context": {
                "dataset": {"name": "RUOD mock", "id": "review-dataset"},
                "protocol": {"id": "review-protocol"},
                "timing_conditions": {"imgsz": 640, "hardware": "UI fixture"},
            },
            "items": [
                {
                    "model_id": "yolo11s",
                    "weight_id": "yolo11s-v1",
                    "weight_version": "v1",
                    "rank": 1,
                    "score": 100,
                    "metrics": {
                        "map50": 0.8,
                        "map50_95": 0.6,
                        "precision": 0.7,
                        "recall": 0.8,
                        "latency_ms": 12,
                        "per_class_ap": {"4": 0.6},
                    },
                }
            ],
            "excluded": [],
            "weights": {"map50_95": 1},
            "bounds": {},
            "explanation": "Isolated UI fixture",
        }

    def result(self, result_id):
        task = next(t for t in self.tasks if t["result_id"] == result_id)
        return {
            "id": result_id,
            "image_id": self.image["id"],
            "survey_id": self.survey["id"],
            "model_id": task["model_id"],
            "weight_version": "v1",
            "width": 320,
            "height": 180,
            "detections": [],
            "elapsed_ms": 1,
            "provenance": "fixture",
            "review": None,
        }

    def release(self):
        pending, self.held = self.held, []
        for route, data in pending:
            self.respond(route, data)

    @staticmethod
    def respond(route, data):
        route.fulfill(
            status=200, content_type="application/json", body=json.dumps(data)
        )

    def route(self, route):
        req = route.request
        path = urlparse(req.url).path.removeprefix("/api")
        if path.endswith("/content"):
            route.fulfill(status=200, content_type="image/png", body=PNG)
            return
        if path.startswith("/results/") and req.method == "GET":
            data = self.result(path.rsplit("/", 1)[1])
            if self.hold_results:
                self.held.append((route, data))
            else:
                self.respond(route, data)
            return
        if path == "/tasks" and req.method == "POST":
            body = req.post_data_json
            self.task_posts.append(copy.deepcopy(body))
            children = []
            for mid in body["model_ids"]:
                current = next(m for m in self.models if m["id"] == mid)[
                    "active_weight"
                ]
                wanted = body.get("expected_weights", {}).get(mid)
                if wanted != {k: current[k] for k in ("version", "sha256")}:
                    children.append(
                        {
                            "ok": False,
                            "status": 409,
                            "error": "所选权重已更新，请重新选择",
                        }
                    )
                else:
                    self.created_tasks += 1
                    children.append(
                        {
                            "ok": True,
                            "task": {
                                "id": f"created-{self.created_tasks}",
                                "status": "QUEUED",
                            },
                        }
                    )
            self.respond(route, {"children": children})
            return
        values = {
            "/auth/me": {"role": "USER", "user_id": "review-user"},
            "/auth/login": {
                "token": "isolated-ui-fixture",
                "username": "review",
                "role": "USER",
                "user_id": "review-user",
            },
            "/auth/logout": {"ok": True},
            "/notifications/unread-count": {"unread": 0},
            "/chat/overview": {
                "contacts": [],
                "incomingRequests": [],
                "outgoingRequests": [],
                "aiConfigured": False,
            },
            "/community/users/review-user/stats": {
                "following": 0, "followers": 0, "posts": 0, "views": 0, "likes_received": 0,
            },
            "/community/users/review-user/posts": {"items": [], "has_more": False},
            "/profile": {
                "username": "review",
                "display_name": "隔离测试",
                "has_avatar": False,
                "signature": "",
                "bio": "",
                "phone": "",
                "wechat": "",
                "qq": "",
            },
            "/surveys": [self.survey],
            "/surveys/review-survey/images": [self.image],
            "/surveys/review-survey/stats": {
                "classes": [],
                "tasks": [],
                "confirmed": 0,
                "per_image": [],
            },
            "/models": self.models,
            "/classes": [
                {"id": i, "english": name, "chinese": name}
                for i, name in enumerate(CLASSES)
            ],
            "/leaderboards": [
                {"id": "review-board", "member_count": 1, "dataset_name": "RUOD mock"}
            ],
            "/leaderboards/review-board/rank": self.rank(),
            "/tasks": {"items": self.tasks, "total": len(self.tasks)},
        }
        if path not in values:
            self.unhandled.append((req.method, path))
            route.fulfill(
                status=500,
                content_type="application/json",
                body='{"error":"Unhandled mock API"}',
            )
        else:
            self.respond(route, values[path])


class QuietHandler(SimpleHTTPRequestHandler):
    def log_message(self, *args):
        pass


@contextmanager
def frontend_url(args):
    if args.url:
        yield args.url
        return
    assert (args.dist / "index.html").exists(), "Build the frontend first or pass --url"
    server = ThreadingHTTPServer(
        ("127.0.0.1", 0), partial(QuietHandler, directory=str(args.dist))
    )
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    try:
        yield f"http://127.0.0.1:{server.server_port}"
    finally:
        server.shutdown()
        server.server_close()
        thread.join(timeout=5)


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument(
        "--url",
        help="Existing frontend URL; otherwise use a private server for frontend/dist",
    )
    p.add_argument("--dist", type=Path, default=REPO / "frontend/dist")
    p.add_argument(
        "--chromium", help="Existing Chromium executable, otherwise Playwright default"
    )
    p.add_argument(
        "--output",
        type=Path,
        help="Optional JSON report; never contains real credentials",
    )
    args = p.parse_args()
    checks, errors = [], []
    with frontend_url(args) as url, sync_playwright() as pw:
        browser = pw.chromium.launch(
            executable_path=args.chromium, args=["--no-sandbox"]
        )

        @contextmanager
        def case(mock=None, mobile=False):
            mock = mock or MockAPI()
            context = browser.new_context(
                viewport=(
                    {"width": 390, "height": 844}
                    if mobile
                    else {"width": 1440, "height": 1000}
                )
            )
            context.add_init_script(
                'localStorage.setItem("marine-token","isolated-ui-fixture");localStorage.setItem("marine-user","review")'
            )
            page = context.new_page()
            page.on("pageerror", lambda e: errors.append(str(e)))
            context.route("**/api/**", mock.route)
            try:
                page.goto(url, wait_until="networkidle")
                expect(page.locator(".image-card")).to_have_count(1)
                yield page, mock
                assert not mock.unhandled, mock.unhandled
            finally:
                for route, _ in mock.held:
                    route.abort()
                context.close()

        def passed(label):
            checks.append(label)
            print("PASS", label, flush=True)

        def nav(page, name):
            page.locator(".sidebar nav").get_by_role(
                "button", name=name, exact=False
            ).click()

        def manual_model(page):
            page.locator(".inference-bar .el-select").click()
            page.get_by_role("option").filter(has_text="YOLO11s").click()
            page.get_by_role("heading", name="调查工作台", exact=True).click()

        def pick_image(page):
            page.locator(".image-card .el-checkbox").click()

        for variant in ("version", "sha256", "missing_identity"):
            mock = MockAPI()
            if variant == "version":
                mock.advance()
            elif variant == "sha256":
                mock.models[0]["active_weight"]["sha256"] = SHA2
            else:
                mock.models[0]["weights"][0].pop("sha256")
            with case(mock) as (page, _):
                nav(page, "模型排行榜")
                expect(
                    page.get_by_role("button", name="用于识别", exact=True)
                ).to_be_disabled()
                assert not mock.task_posts
            passed("排行榜拒绝不一致或不完整权重身份：" + variant)

        for selection in ("leaderboard", "library", "manual"):
            with case() as (page, mock):
                if selection == "leaderboard":
                    nav(page, "模型排行榜")
                    page.get_by_role("button", name="用于识别", exact=True).click()
                elif selection == "library":
                    nav(page, "模型库")
                    page.locator(".model-card").filter(has_text="YOLO11s").get_by_role(
                        "button", name="用于识别", exact=True
                    ).click()
                else:
                    manual_model(page)
                pick_image(page)
                page.get_by_role("button", name="开始识别", exact=True).click()
                expect(
                    page.get_by_role("heading", name="识别记录", exact=True)
                ).to_be_visible()
                assert mock.task_posts[-1]["expected_weights"] == {
                    "yolo11s": {"version": "v1", "sha256": SHA1}
                }
            passed("选模时绑定权重并随任务提交：" + selection)

        with case() as (page, mock):
            manual_model(page)
            pick_image(page)
            mock.advance()
            nav(page, "模型库")
            expect(
                page.locator(".model-card").filter(has_text="YOLO11s")
            ).to_contain_text("v2")
            nav(page, "调查工作台")
            expect(
                page.get_by_role("button", name="开始识别", exact=True)
            ).to_be_disabled()
            expect(
                page.get_by_text(
                    "模型权重已变化。请移除并重新选择模型，确认当前版本后再识别。"
                )
            ).to_be_visible()
            assert not mock.task_posts
        passed("刷新模型列表不将旧选择静默绑定到新权重")

        with case() as (page, mock):
            manual_model(page)
            pick_image(page)
            mock.advance()
            page.get_by_role("button", name="开始识别", exact=True).click()
            expect(
                page.get_by_text(
                    "模型权重已变化。请移除并重新选择模型，确认当前版本后再识别。"
                )
            ).to_be_visible()
            assert mock.task_posts[-1]["expected_weights"]["yolo11s"]["version"] == "v1"
            assert mock.created_tasks == 0
            page.locator(".inference-bar .el-tag__close").click()
            manual_model(page)
            page.get_by_role("button", name="开始识别", exact=True).click()
            expect(
                page.get_by_role("heading", name="识别记录", exact=True)
            ).to_be_visible()
            assert mock.task_posts[-1]["expected_weights"]["yolo11s"] == {
                "version": "v2",
                "sha256": SHA2,
            }
            assert mock.created_tasks == 1
        passed("提交时服务端拒绝失配快照，显式重选后才使用新版本")

        with case() as (page, mock):
            page.locator(".compare-button").click()
            dialog = page.get_by_role("dialog").filter(has_text="同图双模型对比")
            expect(dialog.locator(".box-canvas")).to_have_count(2)
            mock.hold_results = True
            dialog.locator(".comparison-toolbar .el-tag__close").last.click()
            dialog.locator(".comparison-toolbar .el-select").click()
            page.get_by_role("option").filter(has_text="RT-DETR-l").click()
            dialog.locator(".el-dialog__title").click()
            assert len(mock.held) == 2
            dialog.locator(".comparison-toolbar .el-tag__close").last.click()
            mock.release()
            page.wait_for_load_state("networkidle")
            expect(dialog.locator(".box-canvas")).to_have_count(0)
            expect(
                dialog.get_by_text("请选择两份不同模型的结果进行对比")
            ).to_be_visible()
        passed("取消对比选择后，延迟响应不能恢复旧组合")

        with case() as (page, mock):
            page.locator(".compare-button").click()
            dialog = page.get_by_role("dialog").filter(has_text="同图双模型对比")
            expect(dialog.locator(".box-canvas")).to_have_count(2)
            mock.hold_results = True
            dialog.locator(".comparison-toolbar .el-tag__close").last.click()
            dialog.locator(".comparison-toolbar .el-select").click()
            page.get_by_role("option").filter(has_text="RT-DETR-l").click()
            dialog.locator(".el-dialog__title").click()
            assert len(mock.held) == 2
            old, mock.held = mock.held, []
            dialog.locator(".comparison-toolbar .el-tag__close").last.click()
            dialog.locator(".comparison-toolbar .el-select").click()
            page.get_by_role("option").filter(has_text="YOLOv8s").click()
            dialog.locator(".el-dialog__title").click()
            assert len(mock.held) == 2
            mock.release()
            expect(dialog.locator(".compare-grid")).to_contain_text("yolov8s")
            for route, data in old:
                mock.respond(route, data)
            page.wait_for_load_state("networkidle")
            expect(dialog.locator(".compare-grid")).to_contain_text("yolov8s")
            expect(dialog.locator(".compare-grid")).not_to_contain_text("rtdetr-l")
        passed("对比请求乱序返回时只保留最新选择")

        with case(mobile=True) as (page, mock):
            page.get_by_role("button", name="展开导航").click()
            page.locator(".sidebar .account-profile").click()
            expect(page.get_by_role("region", name="资料概览")).to_be_visible()
            expect(page.locator(".sidebar")).not_to_have_class(
                __import__("re").compile(r"\bopen\b")
            )
            expect(page.locator(".sidebar-backdrop")).to_have_count(0)
        passed("手机侧栏头像进入主页后关闭导航和遮罩")

        with case(mobile=True) as (page, mock):
            page.get_by_role("button", name="展开导航").click()
            page.locator(".sidebar .account").get_by_role(
                "button", name="退出", exact=True
            ).click()
            expect(page.get_by_role("heading", name="登录工作台")).to_be_visible()
            page.get_by_label("用户名", exact=True).fill("review")
            page.get_by_label("密码", exact=True).fill("isolated-fixture-password")
            page.get_by_role("button", name="登录", exact=True).click()
            expect(page.locator(".image-card")).to_have_count(1)
            expect(page.locator(".sidebar-backdrop")).to_have_count(0)
            expect(page.locator(".sidebar")).not_to_have_class(
                __import__("re").compile(r"\bopen\b")
            )
        passed("退出和重新登录后不保留已打开的手机菜单")
        browser.close()
    assert not errors, errors
    report = {
        "checked_at": datetime.now(timezone.utc).isoformat(),
        "passed": len(checks),
        "failed": 0,
        "checks": checks,
        "console_errors": errors,
        "provenance": "All API responses are isolated UI fixtures; no database writes, real account or accuracy claims.",
    }
    if args.output:
        args.output.parent.mkdir(parents=True, exist_ok=True)
        args.output.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n")
    print(json.dumps(report, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
