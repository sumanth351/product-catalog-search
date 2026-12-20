#!/usr/bin/env bash
set -euo pipefail
PROJECT_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$PROJECT_ROOT"
DOCS="${1:-10000}"
ITERATIONS="${2:-500}"
WARMUP="${3:-100}"
if [[ ! -f out/bench/com/catalogsearch/SearchBenchmark.class ]]; then
  ./scripts/build.sh
fi
java -cp out/main:out/bench com.catalogsearch.SearchBenchmark --docs "$DOCS" --iterations "$ITERATIONS" --warmup "$WARMUP"
