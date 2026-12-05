"""Check launch configuration without starting services or connecting to MySQL.

Copies the actual launch scripts into a temporary repository and replaces Java,
Python and npm with process stubs. All paths, dummy files and captures stay in
the temporary directory; the real .env and running preview are never accessed.
"""

import json
import os
import shlex
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path


REPO = Path(__file__).resolve().parents[1]
CONFIG_KEYS = (
    "MARINELENS_ENV_LOADED",
    "MARINE_RUNTIME",
    "TEST_MODE",
    "BACKEND_PORT",
    "ALGORITHM_PORT",
    "ALGORITHM_URL",
    "BACKEND_URL",
    "DB_URL",
    "DB_USER",
    "STORAGE_DIR",
    "MODEL_DIR",
    "MODEL_MANIFEST",
    "JAVA_HOME",
    "PYTHON",
)
CAPTURE = r"""
import json, os, sys, time
from pathlib import Path
target = Path(os.environ["MARINE_TEST_CAPTURES"])
name = Path(sys.argv[1]).name
keys = json.loads(os.environ["MARINE_TEST_KEYS"])
document = {key: os.environ.get(key) for key in keys}
document["arguments"] = sys.argv[2:]
temporary = target / (name + ".tmp")
temporary.write_text(json.dumps(document))
temporary.replace(target / (name + ".json"))
# Let every process record its configuration before dev.sh cleans up children.
deadline = time.monotonic() + 5
while not all((target / (p + ".json")).exists() for p in ("java", "npm", "python-launch")):
    if time.monotonic() > deadline:
        raise SystemExit("a mocked launcher did not start")
    time.sleep(0.01)
"""
STUB = """#!/bin/sh
exec "$MARINE_TEST_PYTHON" "$MARINE_TEST_CAPTURE" "$0" "$@"
"""


class LaunchConfigurationTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory(prefix="marine-launch-")
        self.addCleanup(self.temporary.cleanup)
        self.base = Path(self.temporary.name)
        self.repo = self.base / "repo"
        (self.repo / "scripts").mkdir(parents=True)
        (self.repo / "frontend").mkdir()
        (self.repo / "backend" / "target").mkdir(parents=True)
        (self.repo / "backend/target/marinelens-backend-0.1.0.jar").write_bytes(
            b"dummy archive; never executed"
        )
        for name in ("dev.sh", "task1_preview.sh"):
            shutil.copyfile(REPO / "scripts" / name, self.repo / "scripts" / name)
        self.bin = self.base / "bin"
        self.java_home = self.base / "fake-jdk"
        self.bin.mkdir()
        (self.java_home / "bin").mkdir(parents=True)
        for target in (
            self.bin / "python-launch",
            self.bin / "npm",
            self.java_home / "bin" / "java",
        ):
            target.write_text(STUB)
            target.chmod(0o755)
        capture = self.base / "capture.py"
        capture.write_text(CAPTURE)
        self.captures = self.base / "captures"
        self.captures.mkdir()
        self.runtime = self.base / "runtime with spaces"
        self.env = {k: v for k, v in os.environ.items() if k not in CONFIG_KEYS}
        self.env.update(
            {
                "MARINE_RUNTIME": str(self.runtime),
                "JAVA_HOME": str(self.java_home),
                "PYTHON": str(self.bin / "python-launch"),
                "PATH": str(self.bin) + os.pathsep + os.environ["PATH"],
                "MARINE_TEST_PYTHON": sys.executable,
                "MARINE_TEST_CAPTURE": str(capture),
                "MARINE_TEST_CAPTURES": str(self.captures),
                "MARINE_TEST_KEYS": json.dumps(CONFIG_KEYS),
            }
        )

    def production_config(self, runtime):
        return {
            "MARINE_RUNTIME": str(runtime),
            "JAVA_HOME": str(self.java_home),
            "PYTHON": str(self.bin / "python-launch"),
            "TEST_MODE": "false",
            "DB_URL": "jdbc:mysql://127.0.0.1:3307/marinelens?connectionTimeZone=UTC",
            "DB_USER": "local_fixture_user",
            "BACKEND_PORT": "18080",
            "ALGORITHM_PORT": "18000",
            "ALGORITHM_URL": "http://old-algorithm.invalid:18000",
            "STORAGE_DIR": str(self.base / "production-storage"),
            "MODEL_DIR": str(self.base / "production-weights"),
            "MODEL_MANIFEST": str(self.base / "production-weights/custom.json"),
        }

    def dotenv(self, config):
        (self.repo / ".env").write_text(
            "".join(f"{key}={shlex.quote(value)}\n" for key, value in config.items())
        )

    def launch(self, script):
        result = subprocess.run(
            ["bash", str(self.repo / "scripts" / script)],
            # Also exercise launch scripts resolving their own repository path.
            cwd=self.base,
            env=self.env,
            capture_output=True,
            text=True,
            timeout=15,
        )
        self.assertEqual(result.returncode, 0, result.stderr + result.stdout)
        captured = [
            json.loads((self.captures / (name + ".json")).read_text())
            for name in ("java", "npm", "python-launch")
        ]
        for key in CONFIG_KEYS:
            self.assertEqual(
                len({row[key] for row in captured}), 1, f"inconsistent {key}"
            )
        return captured[0]

    def assert_preview(self, row, runtime):
        self.assertEqual(row["TEST_MODE"], "false")
        self.assertEqual(row["BACKEND_PORT"], "8081")
        self.assertEqual(row["ALGORITHM_PORT"], "8001")
        self.assertEqual(row["ALGORITHM_URL"], "http://127.0.0.1:8001")
        self.assertEqual(row["BACKEND_URL"], "http://127.0.0.1:8081")
        self.assertEqual(
            row["DB_URL"],
            "jdbc:mysql://127.0.0.1:3307/marinelens_task1_demo?connectionTimeZone=UTC",
        )
        self.assertEqual(row["STORAGE_DIR"], str(runtime / "task1/storage"))
        self.assertEqual(row["MODEL_DIR"], str(runtime / "task1/weights"))
        self.assertEqual(
            row["MODEL_MANIFEST"], str(runtime / "task1/weights/registry.json")
        )
        self.assertEqual(row["JAVA_HOME"], str(self.java_home))
        self.assertEqual(row["PYTHON"], str(self.bin / "python-launch"))

    def test_preview_isolation_wins_over_dotenv_and_inherited_values(self):
        self.env.update(self.production_config(self.base / "inherited-runtime"))
        source = self.production_config(self.runtime)
        source["TEST_MODE"] = "true"
        self.dotenv(source)
        row = self.launch("task1_preview.sh")
        self.assert_preview(row, self.runtime)
        self.assertEqual(row["DB_USER"], source["DB_USER"])

    def test_preview_isolation_wins_without_dotenv(self):
        self.env.update(self.production_config(self.runtime))
        self.assert_preview(self.launch("task1_preview.sh"), self.runtime)

    def test_direct_dev_preserves_dotenv_configuration(self):
        self.env["TEST_MODE"] = "true"
        source = self.production_config(self.runtime)
        self.dotenv(source)
        row = self.launch("dev.sh")
        for key, value in source.items():
            self.assertEqual(row[key], value, key)
        self.assertEqual(row["BACKEND_URL"], "http://127.0.0.1:18080")

    def test_direct_dev_preserves_fixture_mode_defaults(self):
        self.env["TEST_MODE"] = "true"
        row = self.launch("dev.sh")
        self.assertEqual(row["BACKEND_PORT"], "8081")
        self.assertEqual(row["ALGORITHM_PORT"], "8001")
        self.assertEqual(row["ALGORITHM_URL"], "http://127.0.0.1:8001")
        self.assertEqual(
            row["DB_URL"],
            "jdbc:mysql://127.0.0.1:3307/marinelens_test?connectionTimeZone=UTC",
        )
        self.assertEqual(row["MODEL_DIR"], str(self.runtime / "weights"))


if __name__ == "__main__":
    unittest.main(verbosity=2)
