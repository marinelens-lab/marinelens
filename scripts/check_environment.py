"""Print non-secret host/dependency/GPU diagnostics; no remote connection."""

import importlib.metadata as md
import json
import platform
import shutil
import subprocess


def main():
    result = {
        "platform": platform.platform(),
        "python": platform.python_version(),
        "tools": {},
        "packages": {},
    }
    for tool, args in [
        ("java", ["-version"]),
        ("mvn", ["-version"]),
        ("node", ["--version"]),
        ("npm", ["--version"]),
        ("nvidia-smi", []),
    ]:
        path = shutil.which(tool)
        if path:
            try:
                r = subprocess.run(
                    [path] + args, capture_output=True, text=True, timeout=20
                )
                result["tools"][tool] = {
                    "exit_code": r.returncode,
                    "output": (r.stdout + r.stderr)[:1600],
                }
            except subprocess.TimeoutExpired:
                result["tools"][tool] = {"error": "timeout"}
        else:
            result["tools"][tool] = {"error": "not on PATH"}
    for package in (
        "torch",
        "torchvision",
        "ultralytics",
        "fastapi",
        "pycocotools",
        "numpy",
        "Pillow",
    ):
        try:
            result["packages"][package] = md.version(package)
        except md.PackageNotFoundError:
            result["packages"][package] = None
    try:
        import torch

        result["cuda"] = {
            "available": torch.cuda.is_available(),
            "runtime": torch.version.cuda,
            "devices": [],
        }
        for i in range(torch.cuda.device_count()):
            result["cuda"]["devices"].append(
                {
                    "name": torch.cuda.get_device_name(i),
                    "capability": torch.cuda.get_device_capability(i),
                    "memory_gb": torch.cuda.get_device_properties(i).total_memory
                    / 1024**3,
                }
            )
        if torch.cuda.is_available():
            x = torch.ones((32, 32), device="cuda")
            result["cuda"]["matrix_smoke"] = float((x @ x)[0, 0].cpu())
    except Exception as e:
        result["cuda"] = {"error": str(e)}
    print(json.dumps(result, indent=2, ensure_ascii=False))


if __name__ == "__main__":
    main()
