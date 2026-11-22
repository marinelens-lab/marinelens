"""Idempotent metric import. Secret is read from environment, never command arguments."""

import argparse
import json
import os
import urllib.error
import urllib.request
from pathlib import Path


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument(
        "--evaluation", "--bundle", dest="evaluation", type=Path, required=True
    )
    p.add_argument("--backend", default="http://127.0.0.1:8080")
    args = p.parse_args()
    token = os.environ.get("IMPORT_TOKEN")
    if not token:
        p.error("set IMPORT_TOKEN in environment")
    data = args.evaluation.read_bytes()
    document = json.loads(data)
    endpoint = "/api/import" if "evaluation" in document else "/api/weights/import"
    request = urllib.request.Request(
        args.backend + endpoint,
        data=data,
        headers={"Content-Type": "application/json", "X-Import-Token": token},
        method="POST",
    )
    try:
        with urllib.request.urlopen(request, timeout=60) as response:
            print(response.read().decode())
    except urllib.error.HTTPError as exc:
        raise SystemExit(f"Import failed HTTP {exc.code}: " + exc.read().decode())


if __name__ == "__main__":
    main()
