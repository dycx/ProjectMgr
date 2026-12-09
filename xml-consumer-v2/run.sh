#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
BUILD_DIR="$SCRIPT_DIR/build/classes"
TEST_BUILD_DIR="$SCRIPT_DIR/build/test-classes"

rm -rf "$BUILD_DIR" "$TEST_BUILD_DIR"
mkdir -p "$BUILD_DIR" "$TEST_BUILD_DIR"

echo "==> Compiling xml-consumer-v2 main sources..."
find "$SCRIPT_DIR/src/main/java" -name "*.java" | sort > "$SCRIPT_DIR/build/main-sources.txt"
javac -encoding UTF-8 -Xlint:unchecked,deprecation -d "$BUILD_DIR" @"$SCRIPT_DIR/build/main-sources.txt"

echo "==> Compiling xml-consumer-v2 test sources..."
find "$SCRIPT_DIR/src/test/java" -name "*.java" | sort > "$SCRIPT_DIR/build/test-sources.txt"
javac -encoding UTF-8 -Xlint:unchecked,deprecation -cp "$BUILD_DIR" -d "$TEST_BUILD_DIR" @"$SCRIPT_DIR/build/test-sources.txt"

echo "==> Running V2 architecture & P0/P1 regression test suite..."
java -cp "$BUILD_DIR:$TEST_BUILD_DIR" com.demo.xmlconsumerv2.XmlConsumerV2ArchitectureTest "$SCRIPT_DIR"

echo ""
echo "==> Running end-to-end demo, lineage analyzer & 20MB x 50 consumers x 200 columns Super-DAG benchmark..."
java -cp "$BUILD_DIR" com.demo.xmlconsumerv2.demo.DemoMain "$SCRIPT_DIR"
