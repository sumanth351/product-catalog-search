#!/usr/bin/env bash
set -euo pipefail
PROJECT_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$PROJECT_ROOT"
if [[ ! -f out/test/com/catalogsearch/TestRunner.class ]]; then
  ./scripts/build.sh
fi
java -cp out/main:out/test com.catalogsearch.TestRunner
