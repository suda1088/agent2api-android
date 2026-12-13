#!/bin/sh
set -eu
ROOT=$(CDPATH= cd -- "$(dirname "$0")/../.." && pwd)
OUT=$(mktemp -d)
trap 'rm -rf "$OUT"' EXIT INT TERM
SRC="$ROOT/app/src/main/java/com/suda1088/agent2api"
"${JAVA_HOME:+$JAVA_HOME/bin/}javac" -encoding UTF-8 -d "$OUT" "$SRC/RunGeneration.java" "$SRC/RetryBudget.java" "$SRC/TunnelConnectionState.java" "$SRC/DiagnosticText.java" "$SRC/FirstLaunchPolicy.java" "$ROOT/tests/runtime/RuntimePolicyTest.java"
"${JAVA_HOME:+$JAVA_HOME/bin/}java" -cp "$OUT" com.suda1088.agent2api.RuntimePolicyTest