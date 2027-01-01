#!/usr/bin/env bash
set -euo pipefail

# Lightweight reminder/check on session stop.
# Only runs if pom.xml exists in current directory and Java files were modified.

if [[ ! -f "pom.xml" ]]; then
  exit 0
fi

if command -v git >/dev/null 2>&1 && git rev-parse --is-inside-work-tree >/dev/null 2>&1; then
  changed_java="$(git status --porcelain -- 'src/main/java/*.java' 'src/test/java/*.java' 2>/dev/null || true)"
  if [[ -z "$changed_java" ]]; then
    exit 0
  fi
fi

# Verify no System.out / printStackTrace leaked into src/main/java
if grep -rnE '\bSystem\.out\b|\.printStackTrace\s*\(' src/main/java >/dev/null 2>&1; then
  echo "SpringLens Invariant #1 violation detected in src/main/java:" >&2
  grep -rnE '\bSystem\.out\b|\.printStackTrace\s*\(' src/main/java >&2
  exit 2
fi

exit 0
