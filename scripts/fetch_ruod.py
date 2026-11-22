"""Download the author's RUOD release assets with resumable curl, then extract safely."""

import argparse
import hashlib
import json
import subprocess
import tarfile
import urllib.request
from pathlib import Path

RELEASE = "https://api.github.com/repos/xiaoDetection/RUOD/releases/tags/untagged-4f7c7ab75187d68b6449"


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--output", type=Path, required=True)
    args = p.parse_args()
    root = args.output.resolve()
    root.mkdir(parents=True, exist_ok=True)
    req = urllib.request.Request(
        RELEASE, headers={"User-Agent": "MarineLens-data-preparation"}
    )
    release = json.load(urllib.request.urlopen(req, timeout=60))
    assets = {a["name"]: a for a in release["assets"]}
    checks = []
    for name in ("RUOD.tar.partaa", "RUOD.tar.partab"):
        info = assets[name]
        path = root / name
        if not path.exists() or path.stat().st_size != info["size"]:
            subprocess.run(
                [
                    "curl",
                    "-fL",
                    "--retry",
                    "3",
                    "-C",
                    "-",
                    "-o",
                    str(path),
                    info["browser_download_url"],
                ],
                check=True,
            )
        if path.stat().st_size != info["size"]:
            raise ValueError("Incomplete release asset: " + name)
        h = hashlib.sha256()
        with path.open("rb") as f:
            for block in iter(lambda: f.read(1024 * 1024), b""):
                h.update(block)
        checks.append(
            {
                "name": name,
                "size": info["size"],
                "sha256": h.hexdigest(),
                "asset_id": info["id"],
                "url": info["browser_download_url"],
            }
        )
    combined = root / "RUOD.tar"
    with combined.open("wb") as out:
        for item in checks:
            with (root / item["name"]).open("rb") as src:
                import shutil

                shutil.copyfileobj(src, out)
    if (root / "RUOD").exists():
        raise ValueError("RUOD already exists; raw data will not be overwritten")
    with tarfile.open(combined) as archive:
        archive.extractall(root, filter="data")
    (root / "download_manifest.json").write_text(
        json.dumps({"release": RELEASE, "assets": checks}, indent=2) + "\n"
    )
    print(root / "RUOD")


if __name__ == "__main__":
    main()
