#!/usr/bin/env bash
# The pre-push gate. Skips Gradle only when tools/docs_only_push.py answers that every changed file is a
# document verify.yml skips too. Any other end of that script, a crash or no Python included, runs the gate.
set -euo pipefail
cd "$(dirname "$0")/../.."
if python3 -I tools/docs_only_push.py; then
  exit 0
fi
exec ./gradlew --no-daemon -q verify
