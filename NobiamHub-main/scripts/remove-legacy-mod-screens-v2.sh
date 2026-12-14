#!/usr/bin/env sh
# Remove only the orphaned launcher mod-list/detail screens.
# Keep core mod loading, native hooks, and in-game overlays untouched.
set -eu
ROOT=$(git rev-parse --show-toplevel 2>/dev/null) || { echo 'Run inside the Git repository.' >&2; exit 1; }
cd "$ROOT"

FILES='
app/src/main/java/org/levimc/launcher/ui/activities/ModDetailActivity.java
app/src/main/java/org/levimc/launcher/ui/activities/ModsFullscreenActivity.java
app/src/main/res/layout/activity_mod_detail.xml
app/src/main/res/layout/activity_mods_fullscreen.xml
'

# Refuse to discard uncommitted edits in any target.
for f in $FILES; do
  if [ -f "$f" ] && git ls-files --error-unmatch "$f" >/dev/null 2>&1; then
    if ! git diff --quiet HEAD -- "$f"; then
      echo "ERROR: local edits found in $f; commit or back them up first." >&2
      exit 1
    fi
  fi
done

# Check references from all other source/resources. Exclude only the four files
# that this script is specifically removing.
PATTERN='ModDetailActivity|ModsFullscreenActivity|activity_mod_detail|activity_mods_fullscreen'
SEARCH_PATHS=''
for p in app/src/main app/src/test; do [ ! -e "$p" ] || SEARCH_PATHS="$SEARCH_PATHS $p"; done
# shellcheck disable=SC2086
HITS=$(grep -RInE "$PATTERN" $SEARCH_PATHS 2>/dev/null \
  | grep -vF 'app/src/main/java/org/levimc/launcher/ui/activities/ModDetailActivity.java:' \
  | grep -vF 'app/src/main/java/org/levimc/launcher/ui/activities/ModsFullscreenActivity.java:' \
  | grep -vF 'app/src/main/res/layout/activity_mod_detail.xml:' \
  | grep -vF 'app/src/main/res/layout/activity_mods_fullscreen.xml:' || true)
if [ -n "$HITS" ]; then
  echo 'ERROR: references exist outside the obsolete screen files; nothing removed:' >&2
  echo "$HITS" >&2
  exit 1
fi

for f in $FILES; do
  if [ -f "$f" ]; then
    if git ls-files --error-unmatch "$f" >/dev/null 2>&1; then git rm -- "$f"; else rm -- "$f"; fi
  fi
done

echo 'Removed the two obsolete launcher screens and their Activity classes.'
echo 'Kept ModManager, ModNativeLoader, built-in mods, HUD, and in-game overlay code unchanged.'
echo 'Review with: git status --short'
