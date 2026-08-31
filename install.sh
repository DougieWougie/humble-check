#!/usr/bin/env bash
# Installs the humble-check skill into ~/.claude/skills.
# Safe to re-run: an existing install is backed up with a timestamp first.
#
# Prefer the plugin route if you use plugins:
#   /plugin marketplace add ~/Projects/humble-check
#   /plugin install humble-check@dougie
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
CLAUDE_DIR="${CLAUDE_DIR:-$HOME/.claude}"
SRC="$SCRIPT_DIR/skills/humble-check"
DEST="$CLAUDE_DIR/skills/humble-check"
STAMP="$(date +%s)"

if [ ! -f "$SRC/SKILL.md" ]; then
  echo "error: $SRC/SKILL.md not found" >&2
  exit 1
fi

command -v python3 >/dev/null 2>&1 || echo "warning: python3 not on PATH (required at run time)" >&2

mkdir -p "$CLAUDE_DIR/skills"

if [ -e "$DEST" ]; then
  mv "$DEST" "$DEST.bak.$STAMP"
  echo "backed up existing install -> $DEST.bak.$STAMP"
fi

cp -r "$SRC" "$DEST"
chmod +x "$DEST"/scripts/*.py

echo "installed -> $DEST"
echo "run it from Claude Code with: /humble-check"
