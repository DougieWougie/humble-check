#!/usr/bin/env bash
# Removes the humble-check skill from ~/.claude/skills. Backups are left alone.
set -euo pipefail

CLAUDE_DIR="${CLAUDE_DIR:-$HOME/.claude}"
DEST="$CLAUDE_DIR/skills/humble-check"

if [ ! -e "$DEST" ]; then
  echo "nothing to remove at $DEST"
  exit 0
fi

rm -rf "$DEST"
echo "removed $DEST"

shopt -s nullglob
backups=("$DEST".bak.*)
if [ ${#backups[@]} -gt 0 ]; then
  echo "backups left in place:"
  printf '  %s\n' "${backups[@]}"
fi
