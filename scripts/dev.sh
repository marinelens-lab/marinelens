#!/usr/bin/env bash
set -euo pipefail
repo_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
cd "$repo_dir"
# Wrappers may load .env before applying their final isolated configuration.
# Direct dev.sh startup keeps the existing .env behavior.
if [[ ${MARINELENS_ENV_LOADED:-false} != true && -f .env ]]; then
  set -a; source .env; set +a
fi
runtime_dir=${MARINE_RUNTIME:-$HOME/marinelens-runtime}
export JAVA_HOME=${JAVA_HOME:-$runtime_dir/tools/jdk-17.0.21.1+2}
export PATH="$JAVA_HOME/bin:$PATH"
export PYTHON=${PYTHON:-$runtime_dir/venv/bin/python}
export STORAGE_DIR=${STORAGE_DIR:-$runtime_dir/storage}
export MODEL_DIR=${MODEL_DIR:-$runtime_dir/weights}
export MODEL_MANIFEST=${MODEL_MANIFEST:-$MODEL_DIR/registry.json}
export TEST_MODE=${TEST_MODE:-false}
mkdir -p "$runtime_dir" "$STORAGE_DIR" "$MODEL_DIR"
if [[ $TEST_MODE == true ]]; then
  export DB_URL=${DB_URL:-jdbc:mysql://127.0.0.1:3307/marinelens_test?connectionTimeZone=UTC}
  export BACKEND_PORT=${BACKEND_PORT:-8081}
  export ALGORITHM_PORT=${ALGORITHM_PORT:-8001}
fi
export BACKEND_PORT=${BACKEND_PORT:-8080}
export ALGORITHM_PORT=${ALGORITHM_PORT:-8000}
export ALGORITHM_URL=${ALGORITHM_URL:-http://127.0.0.1:$ALGORITHM_PORT}
export BACKEND_URL="http://127.0.0.1:$BACKEND_PORT"
owned_pids=()
run_jar=$(mktemp "$runtime_dir/backend-run-XXXXXXXX.jar")
cp backend/target/marinelens-backend-0.1.0.jar "$run_jar"
cleanup(){ for pid in "${owned_pids[@]}"; do kill "$pid" 2>/dev/null || true; done; if [[ -f $run_jar ]]; then unlink "$run_jar"; fi; }
trap cleanup EXIT INT TERM
"$PYTHON" -m uvicorn algorithm.service:app --host 127.0.0.1 --port "$ALGORITHM_PORT" > "$runtime_dir/algorithm-dev.log" 2>&1 & owned_pids+=("$!")
java -Xmx512m -jar "$run_jar" > "$runtime_dir/backend-dev.log" 2>&1 & owned_pids+=("$!")
(cd frontend && npm run dev) & owned_pids+=("$!")
echo "Frontend http://localhost:5173 · backend :$BACKEND_PORT · algorithm :$ALGORITHM_PORT"
echo "Logs: $runtime_dir/{backend,algorithm}-dev.log. Ctrl+C stops this script's services."
wait -n
