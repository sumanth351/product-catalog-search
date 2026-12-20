#!/usr/bin/env bash
set -euo pipefail

PROJECT_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$PROJECT_ROOT"

mkdir -p out/main out/test out/bench

echo "Compiling main sources..."
find src/main/java -name "*.java" > out/main.sources
javac --release 17 -encoding UTF-8 -d out/main @out/main.sources

echo "Compiling test sources..."
find src/test/java -name "*.java" > out/test.sources
javac --release 17 -encoding UTF-8 -cp out/main -d out/test @out/test.sources

echo "Compiling benchmark sources..."
find src/bench/java -name "*.java" > out/bench.sources
javac --release 17 -encoding UTF-8 -cp out/main -d out/bench @out/bench.sources

echo "Build succeeded."
