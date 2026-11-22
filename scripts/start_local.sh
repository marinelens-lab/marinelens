#!/usr/bin/env bash
set -euo pipefail
repo_dir=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
cd "$repo_dir"
db_pid=''
cleanup(){ if [[ -n $db_pid ]]; then kill "$db_pid" 2>/dev/null || true; fi; }
trap cleanup EXIT INT TERM
if ! (echo >/dev/tcp/127.0.0.1/3307) 2>/dev/null; then
  bash scripts/mysql_local.sh & db_pid=$!
  for i in $(seq 1 40); do
    if (echo >/dev/tcp/127.0.0.1/3307) 2>/dev/null; then break; fi
    sleep .5
  done
fi
bash scripts/dev.sh
