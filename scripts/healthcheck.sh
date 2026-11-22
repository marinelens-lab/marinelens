#!/usr/bin/env bash
set -euo pipefail
curl -fsS "${BACKEND_URL:-http://127.0.0.1:8080}/api/health"
curl -fsS "${ALGORITHM_URL:-http://127.0.0.1:8000}/health"
curl -fsS -o /dev/null "${FRONTEND_URL:-http://127.0.0.1:5173}"
echo ' All services reachable.'
