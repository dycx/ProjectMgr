#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
BUILD_DIR="$SCRIPT_DIR/build/classes"
TEST_BUILD_DIR="$SCRIPT_DIR/build/test-classes"

rm -rf "$BUILD_DIR" "$TEST_BUILD_DIR"
mkdir -p "$BUILD_DIR" "$TEST_BUILD_DIR"

echo "==> Compiling main sources..."
find "$SCRIPT_DIR/src/main/java" -name "*.java" > "$SCRIPT_DIR/build/main-sources.txt"
javac -encoding UTF-8 -d "$BUILD_DIR" @"$SCRIPT_DIR/build/main-sources.txt"

echo "==> Compiling test sources..."
find "$SCRIPT_DIR/src/test/java" -name "*.java" > "$SCRIPT_DIR/build/test-sources.txt"
javac -encoding UTF-8 -cp "$BUILD_DIR" -d "$TEST_BUILD_DIR" @"$SCRIPT_DIR/build/test-sources.txt"

echo "==> Running architecture test suite..."
java -cp "$BUILD_DIR:$TEST_BUILD_DIR" com.demo.xmlconsumer.XmlConsumerArchitectureTest "$SCRIPT_DIR"

echo ""
echo "==> Running end-to-end demo & 20MB x 50 consumers x 200 columns benchmark..."
java -cp "$BUILD_DIR" com.demo.xmlconsumer.demo.DemoMain "$SCRIPT_DIR"
