"""Exercise actual HTTP downloads without GitHub, model loading or business data."""

import copy
import functools
import hashlib
import importlib.util
import json
import os
import sys
import tempfile
import threading
import unittest
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from unittest.mock import patch

spec = importlib.util.spec_from_file_location(
    "download_weights", Path(__file__).with_name("download_weights.py")
)
d = importlib.util.module_from_spec(spec)
spec.loader.exec_module(d)


class QuietServer(SimpleHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_POST(self):
        body = self.rfile.read(int(self.headers["Content-Length"]))
        self.server.received.append(
            (self.path, self.headers.get("X-Import-Token"), json.loads(body))
        )
        self.send_response(200)
        self.end_headers()
        self.wfile.write(b'{"ok":true}')


class Downloads(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.source = self.root / "source"
        self.source.mkdir()
        self.target = self.root / "installed"
        self.doc = {"schema_version": 1, "files": []}
        for name, content in [
            ("model.pt", b"pinned test bytes, never loaded"),
            ("model.weight.json", b'{"unit_test":true}'),
            ("registry.json", b'{"schema_version":1,"models":[]}'),
        ]:
            (self.source / name).write_bytes(content)
            self.doc["files"].append(
                {
                    "name": name,
                    "bytes": len(content),
                    "sha256": hashlib.sha256(content).hexdigest(),
                }
            )
        self.server = ThreadingHTTPServer(
            ("127.0.0.1", 0), functools.partial(QuietServer, directory=str(self.source))
        )
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()
        self.addCleanup(self.stop)
        self.url = f"http://127.0.0.1:{self.server.server_port}"

    def stop(self):
        self.server.shutdown()
        self.server.server_close()
        self.thread.join()

    def install(self, doc=None):
        d.install(doc or self.doc, self.target, self.target / "registry.json", self.url)

    def test_download_places_verified_files_and_repeat_never_fetches(self):
        self.install()
        for e in self.doc["files"]:
            self.assertTrue(d.valid(self.target / e["name"], e))
        with patch.object(
            d.urllib.request,
            "urlopen",
            side_effect=AssertionError("already valid files must not download"),
        ):
            self.install()
        self.assertFalse(list(self.target.glob(".weight-download-*")))

    def test_downloads_independent_upstream_weight_under_its_local_name(self):
        payload = b"test enhancement checkpoint"
        (self.source / "upstream.pth").write_bytes(payload)
        self.doc["base_url"] = self.url
        upstream = "https://example.com/download?file=weight"
        self.doc["files"].append({
            "name": "wwe-uie-best-model.pth",
            "bytes": len(payload),
            "sha256": hashlib.sha256(payload).hexdigest(),
            "url": upstream,
        })
        manifest = self.root / "manifest.json"
        manifest.write_text(json.dumps(self.doc))
        real_open = d.urllib.request.urlopen

        def open_fixture(request, timeout):
            if request.full_url == upstream:
                return real_open(self.url + "/upstream.pth", timeout=timeout)
            return real_open(request, timeout=timeout)

        with patch.object(d.urllib.request, "urlopen", side_effect=open_fixture):
            d.install(d.load_manifest(manifest), self.target, self.target / "registry.json")

        self.assertEqual((self.target / "wwe-uie-best-model.pth").read_bytes(), payload)

    def test_corrupt_download_never_publishes_registry_or_partial_weights(self):
        (self.source / "model.weight.json").write_bytes(b"wrong")
        with self.assertRaisesRegex(ValueError, "SHA256"):
            self.install()
        self.assertEqual(list(self.target.iterdir()), [])

    def test_missing_release_has_actionable_error_and_no_partial_install(self):
        (self.source / "registry.json").unlink()
        with self.assertRaisesRegex(ValueError, "尚未发布"):
            self.install()
        self.assertEqual(list(self.target.iterdir()), [])

    def test_existing_wrong_checkpoint_is_not_overwritten(self):
        self.target.mkdir()
        p = self.target / "model.pt"
        p.write_bytes(b"old")
        with self.assertRaisesRegex(ValueError, "不会覆盖"):
            self.install()
        self.assertEqual(p.read_bytes(), b"old")

    def test_custom_registry_is_not_overwritten(self):
        self.target.mkdir()
        p = self.target / "registry.json"
        p.write_text('{"custom":true}')
        with self.assertRaisesRegex(ValueError, "不会覆盖"):
            self.install()
        self.assertEqual(p.read_text(), '{"custom":true}')

    def test_file_created_during_download_is_not_overwritten(self):
        publish_name = "rename" if sys.platform == "win32" else "link"
        publish = getattr(os, publish_name)

        def publish_after_external_write(source, destination):
            destination.write_bytes(b"external file")
            return publish(source, destination)

        with patch.object(d.os, publish_name, side_effect=publish_after_external_write):
            with self.assertRaisesRegex(ValueError, "下载期间改变"):
                self.install()

        self.assertEqual((self.target / "model.pt").read_bytes(), b"external file")
        self.assertFalse((self.target / "registry.json").exists())

    def test_manifest_rejects_path_traversal_and_duplicate_names(self):
        for name in ("../outside.pt", "model.pt"):
            doc = copy.deepcopy(self.doc)
            doc["files"][1]["name"] = name
            p = self.root / "manifest.json"
            p.write_text(json.dumps(doc))
            with self.assertRaisesRegex(ValueError, "文件名"):
                d.load_manifest(p)

    def test_dotenv_matches_project_precedence_without_executing_shell(self):
        (self.root / ".env").write_text(
            'MODEL_DIR="/tmp/test weight files"\nIMPORT_TOKEN="test-memory-only"\n'
        )
        with patch.object(d, "REPO", self.root), patch.dict(
            d.os.environ, {"MODEL_DIR": "/tmp/other"}
        ):
            env = d.configuration()
            self.assertEqual(env["MODEL_DIR"], "/tmp/test weight files")
            self.assertEqual(env["IMPORT_TOKEN"], "test-memory-only")

    def test_windows_default_and_unquoted_dotenv_path_match_the_launcher(self):
        windows_path = r"D:\MarineLens data\weights"
        (self.root / ".env").write_text(f"MODEL_DIR={windows_path}\n")
        with patch.object(d, "REPO", self.root), patch.object(d.sys, "platform", "win32"):
            self.assertEqual(d.default_model_dir({}), self.root / "weights")
            self.assertEqual(d.configuration()["MODEL_DIR"], windows_path)

    def test_relative_and_variable_paths_match_project_config(self):
        with patch.object(d, "REPO", self.root):
            self.assertEqual(
                d.configured_path("${CACHE}/weights", {"CACHE": str(self.root)}),
                self.root / "weights",
            )
            self.assertEqual(
                d.configured_path("runtime/weights", {}), self.root / "runtime/weights"
            )
            with self.assertRaises(ValueError):
                d.configured_path("$(pwd)/weights", {})

    def test_optional_import_posts_pinned_evaluations(self):
        content = b'{"evaluation":{"id":"unit-only"}}\n'
        (self.root / "evaluation.json").write_bytes(content.replace(b"\n", b"\r\n"))
        doc = {
            "evaluations": [
                {
                    "path": "evaluation.json",
                    "sha256": hashlib.sha256(content).hexdigest(),
                }
            ]
        }
        self.server.received = []
        with patch.object(d, "REPO", self.root):
            d.import_evaluations(doc, self.url, "unit-token-only")
        self.assertEqual(
            self.server.received,
            [("/api/import", "unit-token-only", json.loads(content))],
        )

    def test_changed_evaluation_is_refused_before_any_import(self):
        content = b'{"evaluation":{"id":"unit-only"}}\n'
        (self.root / "evaluation.json").write_bytes(content)
        doc = {
            "evaluations": [
                {"path": "evaluation.json", "sha256": hashlib.sha256(content).hexdigest()},
                {"path": "evaluation.json", "sha256": "0" * 64},
            ]
        }
        self.server.received = []
        with patch.object(d, "REPO", self.root), self.assertRaisesRegex(
            ValueError, "清单不符"
        ):
            d.import_evaluations(doc, self.url, "unit-token-only")
        self.assertEqual(self.server.received, [])


if __name__ == "__main__":
    unittest.main()
