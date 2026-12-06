#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."

: "${JSON_JAR:?Set JSON_JAR to the path to org.json:json:20250517.}"
mkdir -p .build/preview-classes
mapfile -t sources < <(find core/src preview/src -name '*.java' | sort)

if [[ -n "${ECJ_JAR:-}" ]]; then
    java -jar "$ECJ_JAR" -proc:none -source 8 -target 8 -classpath "$JSON_JAR" -d .build/preview-classes "${sources[@]}"
else
    javac --add-modules jdk.httpserver -classpath "$JSON_JAR" -d .build/preview-classes "${sources[@]}"
fi

exec java --add-modules jdk.httpserver -classpath ".build/preview-classes:$JSON_JAR" com.signallab.preview.Preview "${1:-3000}"
