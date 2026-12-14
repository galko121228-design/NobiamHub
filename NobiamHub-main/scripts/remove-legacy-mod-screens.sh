#!/usr/bin/env sh
# Safely remove obsolete launcher-only mod screens when no code still references them.
set -eu

ROOT=$(git rev-parse --show-toplevel 2>/dev/null) || {
  echo "ERROR: run this inside the NobiamHub Git repository." >&2
  exit 1
}
cd "$ROOT"

DETAIL='app/src/main/res/layout/activity_mod_detail.xml'
FULL='app/src/main/res/layout/activity_mods_fullscreen.xml'
TEMP_STRINGS='app/src/main/res/values/mod_strings.xml'

found=0
for file in "$DETAIL" "$FULL"; do
  if [ -f "$file" ]; then found=1; fi
done
if [ "$found" -eq 0 ]; then
  echo "No legacy mod screen layouts found; nothing to remove."
  exit 0
fi

# Never discard local edits to tracked files being removed.
for file in "$DETAIL" "$FULL"; do
  if [ -f "$file" ] && git ls-files --error-unmatch "$file" >/dev/null 2>&1; then
    if ! git diff --quiet HEAD -- "$file"; then
      echo "ERROR: $file has local changes. Save/review them before applying this cleanup." >&2
      exit 1
    fi
  fi
done

# Ensure no source, resource, test or manifest still references either obsolete screen.
PATTERN='activity_mod_detail|activity_mods_fullscreen|ModDetailActivity|ModsFullscreenActivity|ModDetailFragment|ModsFullscreenFragment'
set --
for path in app/src/main/java app/src/main/kotlin app/src/main/res app/src/main/AndroidManifest.xml app/src/test; do
  if [ -e "$path" ]; then set -- "$@" "$path"; fi
done
HITS=$(grep -RInE "$PATTERN" "$@" 2>/dev/null \
  | grep -vE '/layout/(activity_mod_detail|activity_mods_fullscreen)\.xml:' || true)
if [ -n "$HITS" ]; then
  echo "ERROR: references to the old screens still exist; nothing was deleted:"
  echo "$HITS"
  exit 1
fi

remove_file() {
  file=$1
  [ -f "$file" ] || return 0
  if git ls-files --error-unmatch "$file" >/dev/null 2>&1; then
    git rm -- "$file"
  else
    rm -- "$file"
  fi
}

remove_file "$DETAIL"
remove_file "$FULL"

# Remove the optional file created by the earlier workaround only when it contains
# exactly those eight obsolete screen labels and no other string resources.
if [ -f "$TEMP_STRINGS" ]; then
  TARGET_COUNT=$(grep -Ec '<string[[:space:]]+name="(mod_detail_title|mod_icon_content_description|delete_mod|full_mods_title|mods_subtitle|total_mods|enabled_mods|add_mod)"' "$TEMP_STRINGS" || true)
  ALL_COUNT=$(grep -Ec '<string[[:space:]]+name="' "$TEMP_STRINGS" || true)
  if [ "$TARGET_COUNT" -eq 8 ] && [ "$ALL_COUNT" -eq 8 ]; then
    if git ls-files --error-unmatch "$TEMP_STRINGS" >/dev/null 2>&1; then
      if ! git diff --quiet HEAD -- "$TEMP_STRINGS"; then
        echo "Keeping modified $TEMP_STRINGS; review it manually."
      else
        git rm -- "$TEMP_STRINGS"
      fi
    else
      rm -- "$TEMP_STRINGS"
    fi
  else
    echo "Keeping $TEMP_STRINGS because it contains other or incomplete resources."
  fi
fi

echo "Cleanup applied. Review staged changes with: git status --short"
echo "No ModManager, native loader, built-in mod, or in-game overlay source was changed."
