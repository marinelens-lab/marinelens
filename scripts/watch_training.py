"""Read-only periodic GPU training checks; runs independently of the SSH session."""

import argparse
import csv
import fcntl
import hashlib
import io
import json
import math
import os
from pathlib import Path
import shutil
import statistics
import subprocess
import time
from datetime import datetime
import urllib.request

MODELS = ("yolov8s", "yolo11s", "rtdetr-l")


def read_json(path, default=None):
    try:
        return json.loads(path.read_text())
    except (OSError, ValueError):
        return default


def atomic_json(path, value):
    temporary = path.with_suffix(path.suffix + ".tmp")
    temporary.write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n")
    temporary.replace(path)


def last_bytes(path, length=5000):
    try:
        with path.open("rb") as stream:
            stream.seek(max(0, path.stat().st_size - length))
            return stream.read().decode("utf-8", errors="replace")
    except OSError:
        return ""


def snapshot(base, stale_seconds):
    logs = base / "logs"
    status = read_json(logs / "formal-status.json", {})
    alerts = []
    stage, active = status.get("stage", "unknown"), status.get("model")
    models = []
    remaining_seconds = 0.0
    registry = read_json(base / "serving/registry.json", {}).get("models", [])
    for model in MODELS:
        run = base / "runs/formal-b8" / (model + "-seed2026-b8-v1")
        rows = []
        try:
            for row in csv.DictReader((run / "results.csv").open()):
                if row.get("epoch") and row.get("time") and None not in row.values():
                    rows.append(row)
        except (OSError, ValueError, csv.Error):
            pass
        epoch = int(float(rows[-1]["epoch"])) if rows else 0
        evaluation = read_json(
            base / "eval" / (model + "-seed2026-b8-v1") / "evaluation.json", {}
        )
        result = evaluation.get("evaluation", {})
        evaluated = (
            result.get("metadata", {}).get("provenance") == "real"
            and result.get("model_id") == model
        )
        weight = result.get("weight", {})
        registered = (
            any(
                e.get("model_id") == model
                and e.get("weight_version") == weight.get("version")
                and e.get("sha256") == weight.get("sha256")
                and (base / "serving" / e.get("artifact", "")).is_file()
                for e in registry
            )
            if evaluated
            else False
        )
        times = [float(row["time"]) for row in rows]
        deltas = [b - a for a, b in zip(times, times[1:]) if b > a]
        seconds_per_epoch = statistics.median(deltas[-5:]) if deltas else None
        if seconds_per_epoch is None and epoch < 50:
            pilot = base / "runs/pilot-b8" / (model + "-pilot-b8-v1") / "results.csv"
            try:
                with pilot.open() as stream:
                    pilot_times = [float(row["time"]) for row in csv.DictReader(stream)]
                pilot_deltas = [
                    b - a for a, b in zip(pilot_times, pilot_times[1:]) if b > a
                ]
                seconds_per_epoch = (
                    statistics.median(pilot_deltas) * (6822 + 1706) / (2000 + 400)
                )
            except (OSError, ValueError, statistics.StatisticsError):
                pass
        if epoch < 50:
            if seconds_per_epoch is None:
                remaining_seconds = None
            elif remaining_seconds is not None:
                remaining_seconds += (50 - epoch) * seconds_per_epoch
        if not evaluated and remaining_seconds is not None:
            remaining_seconds += (
                600  # Coarse allowance for each complete test-set evaluation.
            )
        losses = (
            {
                key: float(value)
                for key, value in rows[-1].items()
                if key.startswith("train/")
            }
            if rows
            else {}
        )
        if any(not math.isfinite(value) for value in losses.values()):
            alerts.append({"code": "nonfinite_loss", "model": model})
        models.append(
            {
                "model": model,
                "epoch": epoch,
                "target_epochs": 50,
                "evaluation_ready": evaluated,
                "weight_registered": registered,
                "latest_training_losses": losses,
                "seconds_per_epoch_estimate": (
                    round(seconds_per_epoch, 2)
                    if seconds_per_epoch is not None
                    else None
                ),
            }
        )

    pid = None
    alive = False
    try:
        pid = int((logs / "formal-b8-job.pid").read_text().strip())
        command = Path(f"/proc/{pid}/cmdline").read_bytes()
        alive = b"gpu-formal-b8.sh" in command
    except (OSError, ValueError):
        pass
    if stage == "failed":
        alerts.append({"code": "job_reported_failure", "model": active})
    elif stage != "complete" and not alive:
        alerts.append({"code": "job_process_missing", "model": active})

    activity_age = None
    if active in MODELS:
        current_log = logs / (
            active + ("-formal-eval.log" if stage == "evaluating" else "-formal-b8.log")
        )
        csv_path = (
            base / "runs/formal-b8" / (active + "-seed2026-b8-v1") / "results.csv"
        )
        existing = [
            p
            for p in (current_log, csv_path, logs / "formal-status.json")
            if p.is_file()
        ]
        if existing:
            activity_age = max(
                0, time.time() - max(p.stat().st_mtime for p in existing)
            )
            if stage in ("training", "evaluating") and activity_age > stale_seconds:
                alerts.append(
                    {
                        "code": "no_recent_progress",
                        "model": active,
                        "seconds": round(activity_age),
                    }
                )
        tail = last_bytes(current_log)
        for phrase in (
            "CUDA out of memory",
            "OutOfMemoryError",
            "No space left on device",
            "Traceback (most recent call last)",
        ):
            if phrase in tail:
                alerts.append(
                    {"code": "error_in_current_log", "model": active, "pattern": phrase}
                )

    gpu = {}
    try:
        res = subprocess.run(
            [
                "nvidia-smi",
                "--query-gpu=memory.used,memory.total,utilization.gpu,power.draw",
                "--format=csv,noheader,nounits",
            ],
            capture_output=True,
            text=True,
            timeout=15,
            check=True,
        )
        values = next(csv.reader(io.StringIO(res.stdout)))
        gpu = dict(
            zip(
                (
                    "memory_used_mib",
                    "memory_total_mib",
                    "utilization_percent",
                    "power_watts",
                ),
                (float(v.strip()) for v in values),
            )
        )
    except (OSError, ValueError, StopIteration, subprocess.SubprocessError):
        alerts.append({"code": "gpu_query_failed"})
    free_gib = shutil.disk_usage(base).free / 1024**3
    if free_gib < 5:
        alerts.append({"code": "low_disk_space", "free_gib": round(free_gib, 2)})

    complete = stage == "complete" and all(
        m["epoch"] == 50 and m["evaluation_ready"] and m["weight_registered"]
        for m in models
    )
    if stage == "complete" and not complete:
        alerts.append({"code": "completion_artifacts_incomplete"})
    if complete:
        try:
            request = urllib.request.Request(
                "http://127.0.0.1:8000/v1/models",
                headers={
                    "X-Internal-Token": os.environ.get(
                        "ALGORITHM_TOKEN", "local-internal-only"
                    )
                },
            )
            with urllib.request.urlopen(request, timeout=15) as response:
                served = json.load(response)
            complete = all(
                any(
                    item.get("model_id") == model and item.get("ready")
                    for item in served
                )
                for model in MODELS
            )
        except (OSError, ValueError):
            complete = False
        if not complete:
            alerts.append({"code": "algorithm_service_not_ready"})
    return {
        "checked_at": datetime.now().astimezone().isoformat(),
        "stage": stage,
        "active_model": active,
        "job_pid": pid,
        "job_alive": alive,
        "models": models,
        "gpu": gpu,
        "free_disk_gib": round(free_gib, 2),
        "last_activity_seconds_ago": (
            round(activity_age) if activity_age is not None else None
        ),
        "alerts": alerts,
        "all_server_work_complete": complete,
        "website_acceptance_pending": True,
        "estimated_remaining_seconds": (
            round(remaining_seconds) if remaining_seconds is not None else None
        ),
        "estimate_note": "Approximate: recent formal epoch times, scaled pilot times for future models, plus ten minutes per pending evaluation.",
    }


def schedule(result, args):
    delay = args.interval
    remaining = result.get("estimated_remaining_seconds")
    if result.get("alerts") or result.get("stage") in ("complete", "serving"):
        delay = min(delay, args.fast_interval)
    elif remaining is not None:
        if remaining <= args.near_finish_seconds:
            delay = min(delay, args.fast_interval)
        else:
            delay = min(
                delay,
                max(args.fast_interval, int(remaining - args.near_finish_seconds)),
            )
    next_check = time.time() + delay
    result.update(
        interval_seconds=delay,
        base_interval_seconds=args.interval,
        fast_interval_seconds=args.fast_interval,
        near_finish_threshold_seconds=args.near_finish_seconds,
        next_check_unix=next_check,
        next_check_at=datetime.fromtimestamp(next_check).astimezone().isoformat(),
    )
    return delay


def run(args):
    base = args.root.resolve()
    logs = base / "logs"
    logs.mkdir(parents=True, exist_ok=True)
    if args.once:
        result = snapshot(base, args.stale_seconds)
        schedule(result, args)
        print(json.dumps(result, ensure_ascii=False, indent=2))
        return
    lock = (logs / "training-watch.lock").open("a+")
    try:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
    except BlockingIOError:
        raise SystemExit("Another training watcher is already active")
    (logs / "training-watch.pid").write_text(str(os.getpid()) + "\n")
    previous_alert = None
    while True:
        try:
            result = snapshot(base, args.stale_seconds)
        except Exception as error:
            result = {
                "checked_at": datetime.now().astimezone().isoformat(),
                "all_server_work_complete": False,
                "alerts": [{"code": "watcher_check_failed", "error": str(error)}],
            }
        delay = schedule(result, args)
        atomic_json(logs / "progress-latest.json", result)
        with (logs / "progress-history.jsonl").open("a") as stream:
            stream.write(json.dumps(result, ensure_ascii=False) + "\n")
        signature = hashlib.sha256(
            json.dumps(result["alerts"], sort_keys=True).encode()
        ).hexdigest()
        if result["alerts"] and signature != previous_alert:
            with (logs / "progress-alerts.jsonl").open("a") as stream:
                stream.write(
                    json.dumps(
                        {
                            "checked_at": result["checked_at"],
                            "alerts": result["alerts"],
                        },
                        ensure_ascii=False,
                    )
                    + "\n"
                )
        previous_alert = signature
        print(json.dumps(result, ensure_ascii=False), flush=True)
        if result["all_server_work_complete"]:
            atomic_json(logs / "server-completion.json", result)
            return
        time.sleep(delay)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path("/root/autodl-tmp/marine"))
    parser.add_argument("--interval", type=int, default=7200)
    parser.add_argument("--fast-interval", type=int, default=900)
    parser.add_argument("--near-finish-seconds", type=int, default=3600)
    parser.add_argument("--stale-seconds", type=int, default=1800)
    parser.add_argument("--once", action="store_true")
    arguments = parser.parse_args()
    if (
        min(
            arguments.interval,
            arguments.fast_interval,
            arguments.near_finish_seconds,
            arguments.stale_seconds,
        )
        < 1
    ):
        parser.error("interval and stale threshold must be positive")
    run(arguments)
