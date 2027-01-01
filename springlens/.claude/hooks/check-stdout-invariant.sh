#!/usr/bin/env bash
set -euo pipefail

# Claude Code PostToolUse hook: enforces SpringLens Invariant #1 (stdout = JSON-RPC only).
# Reads hook JSON payload from stdin and inspects edited files under src/main/java.

payload="$(cat || true)"

# Extract file_path without requiring jq (fallback to python3 if available)
file_path=""
if command -v jq >/dev/null 2>&1; then
  file_path="$(printf '%s' "$payload" | jq -r '.tool_input.file_path // .tool_input.path // empty' 2>/dev/null || true)"
elif command -v python3 >/dev/null 2>&1; then
  file_path="$(printf '%s' "$payload" | python3 -c 'import json,sys; d=json.load(sys.stdin); ti=d.get("tool_input",{}); print(ti.get("file_path") or ti.get("path") or "")' 2>/dev/null || true)"
fi

if [[ -z "$file_path" ]] || [[ ! -f "$file_path" ]]; then
  exit 0
fi

case "$file_path" in
  *src/main/java/*.java)
    ;;
  *)
    exit 0
    ;;
esac

if grep -nE '\bSystem\.out\b|\.printStackTrace\s*\(' "$file_path" >/dev/null 2>&1; then
  echo "BLOCKED by SpringLens Invariant #1: stdout is reserved exclusively for JSON-RPC." >&2
  echo "Forbidden System.out or printStackTrace() found in $file_path:" >&2
  grep -nE '\bSystem\.out\b|\.printStackTrace\s*\(' "$file_path" >&2
  echo "Use SLF4J Logger (stderr) instead." >&2
  exit 2
fi

exit 0
