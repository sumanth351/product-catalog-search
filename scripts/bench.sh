#!/usr/bin/env bash
set -euo pipefail
PROJECT_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$PROJECT_ROOT"
DOCS="${1:-10000}"
ZIPF_DOCS="${2:-50000}"
VOCAB="${3:-25000}"
ITERATIONS="${4:-500}"
WARMUP="${5:-100}"
MODE="${6:-both}"
if [[ ! -f out/bench/com/catalogsearch/SearchBenchmark.class ]]; then
  ./scripts/build.sh
fi
java -cp out/main:out/bench com.catalogsearch.SearchBenchmark --mode "$MODE" --docs "$DOCS" --zipf-docs "$ZIPF_DOCS" --vocab "$VOCAB" --iterations "$ITERATIONS" --warmup "$WARMUP"
