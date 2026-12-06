#!/usr/bin/env bash
# Local task-one demo; keeps the original marinelens database and storage separate.
set -euo pipefail
repo_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
cd "$repo_dir"
# Load machine credentials/tool paths first. The demo's isolation settings below
# must win over both .env and inherited production configuration.
if [[ -f .env ]]; then set -a; source .env; set +a; fi
export MARINELENS_ENV_LOADED=true
runtime_dir=${MARINE_RUNTIME:-$HOME/marinelens-runtime}
export TEST_MODE=false
export ML_EMAIL_TEST_MODE=true
export BIND_ADDRESS=127.0.0.1
export BACKEND_PORT=8081
export ALGORITHM_PORT=8001
export ALGORITHM_URL='http://127.0.0.1:8001'
export DB_URL='jdbc:mysql://127.0.0.1:3307/marinelens_task1_demo?connectionTimeZone=UTC'
export STORAGE_DIR="$runtime_dir/task1/storage"
export MODEL_DIR="$runtime_dir/task1/weights"
export MODEL_MANIFEST="$MODEL_DIR/registry.json"
exec bash "$repo_dir/scripts/dev.sh"
