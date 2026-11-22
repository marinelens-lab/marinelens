#!/usr/bin/env bash
set -euo pipefail
base=/root/autodl-tmp/marine
export OMP_NUM_THREADS=4 MKL_NUM_THREADS=4 OPENBLAS_NUM_THREADS=1 YOLO_CONFIG_DIR="$base/config"
cd "$base/code-gpu"
[[ -f "$base/logs/pilot-b8.complete" && -f "$base/logs/resume-check.complete" ]]
mkdir -p "$base/runs/formal-b8" "$base/eval" "$base/serving"
"$base/venv/bin/python" - <<'PY'
from pathlib import Path
import yaml
base=Path('/root/autodl-tmp/marine');cfg=yaml.safe_load((base/'code-gpu/configs/train.yaml').read_text());cfg['common'].update(batch=8,workers=4,epochs=50,save_period=5)
(base/'jobs/formal-recipe-b8.yaml').write_text(yaml.safe_dump(cfg))
PY
write_status(){ "$base/venv/bin/python" - "$1" "$2" <<'PY'
import json,sys,datetime
from pathlib import Path
p=Path('/root/autodl-tmp/marine/logs/formal-status.json');tmp=p.with_suffix('.tmp');tmp.write_text(json.dumps({'stage':sys.argv[1],'model':sys.argv[2],'updated_at':datetime.datetime.now(datetime.timezone.utc).isoformat()})+'\n');tmp.replace(p)
PY
}
on_exit(){ result=$?; if [[ $result != 0 ]]; then write_status failed "${model:-preflight}"; fi; if [[ -n ${monitor_pid:-} ]]; then kill "$monitor_pid" 2>/dev/null || true; fi; }
trap on_exit EXIT
nvidia-smi --query-gpu=timestamp,memory.used,utilization.gpu,power.draw --format=csv -l 5 > "$base/logs/formal-b8-resources.csv" & monitor_pid=$!
for model in yolov8s yolo11s rtdetr-l; do
  write_status training "$model"
  echo "$(date -Is) TRAIN $model 50 epochs batch8 640 FP32 seed2026"
  "$base/venv/bin/python" scripts/train.py --model "$model" --data "$base/ruod10/ruod10.yaml" --init-dir "$base/weights/init" --recipe "$base/jobs/formal-recipe-b8.yaml" --project "$base/runs/formal-b8" --name "$model-seed2026-b8-v1" --device 0 > "$base/logs/$model-formal-b8.log" 2>&1
  write_status evaluating "$model"
  echo "$(date -Is) EVALUATE $model full 4200-image test split"
  "$base/venv/bin/python" scripts/evaluate.py --model "$model" --weights "$base/runs/formal-b8/$model-seed2026-b8-v1/weights/best.pt" --weight-version ruod-gpu-b8-seed2026-v1 --data "$base/ruod10" --training-metadata "$base/runs/formal-b8/$model-seed2026-b8-v1.invocation.json" --output "$base/eval/$model-seed2026-b8-v1" --run-id "$model-ruod-gpu-b8-seed2026-eval1" --device 0 --warmup 10 --timing-samples 200 --repetitions 3 > "$base/logs/$model-formal-eval.log" 2>&1
  "$base/venv/bin/python" scripts/register_weight.py --evaluation "$base/eval/$model-seed2026-b8-v1/evaluation.json" --weights "$base/runs/formal-b8/$model-seed2026-b8-v1/weights/best.pt" --model-dir "$base/serving" > "$base/logs/$model-register.log" 2>&1
  echo "$(date -Is) COMPLETE $model training/evaluation/registration"
done
write_status serving all
setsid nohup env INFERENCE_DEVICE=0 MODEL_DIR="$base/serving" YOLO_CONFIG_DIR="$base/config" "$base/venv/bin/python" -m uvicorn algorithm.service:app --host 127.0.0.1 --port 8000 --workers 1 </dev/null > "$base/logs/algorithm-service.log" 2>&1 & echo $! > "$base/logs/algorithm-service.pid"
touch "$base/logs/formal-b8.complete"
write_status complete all
echo "$(date -Is) ALL COMPLETE. Website metric import and end-to-end acceptance remain."
