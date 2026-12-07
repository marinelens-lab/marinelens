"""Download pinned release weights using Python's standard library only."""

import argparse
import hashlib
import json
import os
import re
import shlex
import shutil
import sys
import tempfile
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path

REPO = Path(__file__).resolve().parents[1]


def configuration():
    env = dict(os.environ)
    dotenv = REPO / ".env"
    if dotenv.exists():
        for line in dotenv.read_text(encoding="utf-8-sig").splitlines():
            line = line.strip()
            if not line or line.startswith("#"):
                continue
            if line.startswith("export "):
                line = line[7:]
            key, sep, value = line.partition("=")
            if not sep or not re.fullmatch(r"[A-Za-z_][A-Za-z0-9_]*", key.strip()):
                raise ValueError(
                    ".env 只支持 KEY=value 配置，请将 shell 运算结果写成实际路径"
                )
            if sys.platform == "win32":
                value = value.strip()
                if len(value) > 1 and value[0] == value[-1] and value[0] in "\"'":
                    value = value[1:-1]
                env[key.strip()] = value
                continue
            parts = shlex.split(value, comments=True)
            if len(parts) > 1:
                raise ValueError(".env 含空格的值需要引号")
            env[key.strip()] = parts[0] if parts else ""
    return env


def digest(path):
    h = hashlib.sha256()
    with path.open("rb") as f:
        for block in iter(lambda: f.read(1024 * 1024), b""):
            h.update(block)
    return h.hexdigest()


def configured_path(value, env):
    def substitute(match):
        key = match.group(1) or match.group(2)
        if key not in env:
            raise ValueError(f"路径变量 {key} 未设置，请配置实际目录")
        return env[key]

    value = re.sub(
        r"\$\{([A-Za-z_][A-Za-z0-9_]*)\}|\$([A-Za-z_][A-Za-z0-9_]*)",
        substitute,
        str(value),
    )
    if "$" in value or "`" in value:
        raise ValueError("路径只支持普通变量引用，请将shell表达式改为实际目录")
    path = Path(value).expanduser()
    return (path if path.is_absolute() else REPO / path).resolve()


def default_model_dir(env):
    if sys.platform == "win32":
        return REPO / "weights"
    runtime = env.get("MARINE_RUNTIME") or Path.home() / "marinelens-runtime"
    return configured_path(runtime, env) / "weights"


def valid(path, entry):
    return (
        path.is_file()
        and path.stat().st_size == entry["bytes"]
        and digest(path) == entry["sha256"]
    )


def load_manifest(path):
    doc = json.loads(path.read_text(encoding="utf-8"))
    if (
        not isinstance(doc, dict)
        or doc.get("schema_version") != 1
        or not isinstance(doc.get("files"), list)
    ):
        raise ValueError("下载清单版本无效")
    names = set()
    for item in doc["files"]:
        if not isinstance(item, dict) or not isinstance(item.get("name"), str):
            raise ValueError("下载清单文件格式无效")
        name = item["name"]
        if (
            not re.fullmatch(r"[A-Za-z0-9_.-]+", name)
            or name in (".", "..")
            or name in names
        ):
            raise ValueError("下载清单包含不安全或重复文件名")
        if (
            not re.fullmatch(r"[0-9a-f]{64}", item["sha256"])
            or not isinstance(item["bytes"], int)
            or item["bytes"] <= 0
        ):
            raise ValueError("下载清单大小或SHA256无效")
        if "url" in item:
            if not isinstance(item["url"], str):
                raise ValueError("权重下载地址格式无效")
            source = urllib.parse.urlsplit(item["url"])
            if (
                source.scheme != "https"
                or not source.hostname
                or source.username is not None
                or source.fragment
            ):
                raise ValueError("权重的独立下载地址须为 HTTPS")
        names.add(name)
    if "registry.json" not in names:
        raise ValueError("下载清单缺少registry.json")
    return doc


def install(doc, root, registry, base_url=None):
    entries = {entry["name"]: entry for entry in doc["files"]}
    destinations = {
        name: registry if name == "registry.json" else root / name for name in entries
    }
    # Refuse destructive repairs or replacement of a customized active registry.
    for name, e in entries.items():
        dest = destinations[name]
        if dest.exists() and not valid(dest, e):
            raise ValueError(
                f"{dest} 已存在但内容不同。请使用空的 --model-dir，或先人工备份并移走冲突文件；不会覆盖。"
            )
    root.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix=".weight-download-", dir=root) as staging:
        staged = {}
        for name, e in entries.items():
            dest = destinations[name]
            if valid(dest, e):
                print("已校验，跳过：", e["name"], flush=True)
                continue
            path = Path(staging) / e["name"]
            source_url = None if base_url else e.get("url")
            url = source_url or (base_url or doc["base_url"]).rstrip("/") + "/" + name
            print("下载：", e["name"], flush=True)
            try:
                request = urllib.request.Request(
                    url, headers={"User-Agent": "MarineLens-weight-downloader/1"}
                )
                with urllib.request.urlopen(request, timeout=60) as response, path.open(
                    "wb"
                ) as f:
                    count = 0
                    while block := response.read(1024 * 1024):
                        count += len(block)
                        if count > e["bytes"]:
                            raise ValueError(f"{e['name']} 超过清单大小")
                        f.write(block)
            except urllib.error.HTTPError as exc:
                if exc.code == 404:
                    if source_url:
                        raise ValueError(f"{name} 的上游权重不可用（HTTP 404），请核对清单或使用镜像。") from exc
                    raise ValueError(
                        "Release 或附件尚未发布（HTTP404）。请先发布 ruod-weights-v1 的全部附件，再重新运行。"
                    ) from exc
                raise ValueError(f"下载失败 HTTP{exc.code}：{e['name']}") from exc
            if not valid(path, e):
                raise ValueError(
                    f"{e['name']} 文件不完整或SHA256不符，未启用任何新文件"
                )
            staged[e["name"]] = path
        # Publish the registry only after all checkpoint files have been verified.
        for name in sorted(staged, key=lambda n: n == "registry.json"):
            dest = destinations[name]
            dest.parent.mkdir(parents=True, exist_ok=True)
            with tempfile.NamedTemporaryFile(dir=dest.parent, delete=False) as f:
                temp = Path(f.name)
            try:
                shutil.copyfile(staged[name], temp)
                # Publish atomically without overwriting a concurrent registration.
                try:
                    if sys.platform == "win32":
                        os.rename(temp, dest)
                    else:
                        os.link(temp, dest)
                except FileExistsError:
                    if not valid(dest, entries[name]):
                        raise ValueError(f"{dest} 在下载期间改变，拒绝覆盖") from None
            finally:
                temp.unlink(missing_ok=True)


def import_evaluations(doc, backend, token):
    evaluations = []
    for item in doc["evaluations"]:
        source = REPO / item["path"]
        data = source.read_bytes()
        if hashlib.sha256(data).hexdigest() != item["sha256"]:
            # A Windows Git checkout can add carriage returns to tracked JSON.
            data = data.replace(b"\r\n", b"\n")
            if hashlib.sha256(data).hexdigest() != item["sha256"]:
                raise ValueError(f"{source} 与发布清单不符")
        evaluations.append((source, data))

    for source, data in evaluations:
        request = urllib.request.Request(
            backend.rstrip("/") + "/api/import",
            data=data,
            headers={"Content-Type": "application/json", "X-Import-Token": token},
            method="POST",
        )
        try:
            with urllib.request.urlopen(request, timeout=60) as response:
                response.read()
        except urllib.error.HTTPError as exc:
            raise ValueError(
                f"评测登记失败 HTTP{exc.code}，权重已保留；检查后端地址和IMPORT_TOKEN后重跑"
            ) from exc
        print("已登记正式评测：", source.name, flush=True)


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument(
        "--model-dir", type=Path, help="覆盖MODEL_DIR；指定后registry也放入该目录"
    )
    p.add_argument(
        "--manifest", type=Path, default=REPO / "configs/weights-release.json"
    )
    p.add_argument("--base-url", help="可选镜像地址；下载内容仍须匹配固定清单")
    p.add_argument(
        "--import-evaluations",
        action="store_true",
        help="后端启动后同步登记三份评测，需要IMPORT_TOKEN",
    )
    p.add_argument("--backend", help="默认按BACKEND_URL或BACKEND_PORT配置")
    args = p.parse_args()
    try:
        env = configuration()
        doc = load_manifest(args.manifest)
        root = configured_path(
            args.model_dir or env.get("MODEL_DIR") or default_model_dir(env), env
        )
        registry = (
            root / "registry.json"
            if args.model_dir
            else configured_path(
                env.get("MODEL_MANIFEST") or str(root / "registry.json"), env
            )
        )
        if args.import_evaluations and not env.get("IMPORT_TOKEN"):
            raise ValueError("登记评测需在.env或环境中配置IMPORT_TOKEN")
        install(doc, root, registry, args.base_url)
        print("权重及元数据已校验并放置到：", root)
        if args.import_evaluations:
            import_evaluations(
                doc,
                args.backend
                or env.get(
                    "BACKEND_URL", f"http://127.0.0.1:{env.get('BACKEND_PORT','8080')}"
                ),
                env["IMPORT_TOKEN"],
            )
        else:
            print(
                "首次部署还需启动后端，再使用 --import-evaluations 登记数据库；文件存在不等于数据库已登记。"
            )
    except (OSError, ValueError, KeyError, urllib.error.URLError) as exc:
        p.exit(1, f"失败：{exc}\n")


if __name__ == "__main__":
    main()
