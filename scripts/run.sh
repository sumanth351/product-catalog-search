#!/usr/bin/env bash
set -euo pipefail
PROJECT_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$PROJECT_ROOT"
PORT="${1:-8080}"
DATA="${2:-data/sample_catalog.json}"
RANKER="${3:-bm25f}"
if [[ ! -f out/main/com/catalogsearch/Main.class ]]; then
  ./scripts/build.sh
fi
exec java -cp out/main com.catalogsearch.Main --host 127.0.0.1 --port "$PORT" --data "$DATA" --ranker "$RANKER"
