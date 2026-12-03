#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

mkdir -p out/main out/test
find src/main/java -name "*.java" > out/main-sources.txt
javac --release 25 -d out/main @out/main-sources.txt

find src/test/java -name "*.java" > out/test-sources.txt
javac --release 25 -cp out/main -d out/test @out/test-sources.txt

java -ea -cp out/main:out/test io.github.sudhanshu.kvstore.TestSuite
