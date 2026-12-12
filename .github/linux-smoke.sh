#!/usr/bin/env bash
set -euo pipefail

tmp=$(mktemp -d)
pids=()
cleanup() {
  if (( ${#pids[@]} )); then kill "${pids[@]}" 2>/dev/null || true; fi
}
trap cleanup EXIT
package=$(dpkg-deb -f build/packages/deb/*.deb Package)
client=$(dpkg -L "$package" | awk '/\/bin\/Newspaper$/')
server=$(dpkg -L "$package" | awk '/\/bin\/NewspaperServer$/')

"$server" --host 127.0.0.1 --port 17170 --data-dir "$tmp" >"$tmp/server.log" 2>&1 &
pids+=("$!")
for attempt in {1..100}; do
  if grep -q 'server listening' "$tmp/server.log"; then break; fi
  sleep .1
done
cat "$tmp/server.log"
grep -q 'server listening' "$tmp/server.log"

for role in EDITOR JOURNALIST LAYOUT_DESIGNER; do
  "$client" --connect=http://127.0.0.1:17170 --role="$role" >"$tmp/$role.log" 2>&1 &
  pids+=("$!")
  pid=$!
  if ! window=$(timeout 25s xdotool search --sync --onlyvisible --pid "$pid" --name 'Newspaper.*Connect'); then
    cat "$tmp/$role.log"; exit 1
  fi
  xdotool windowfocus --sync "$window" key Return
  for attempt in {1..100}; do
    title=$(xdotool getwindowname "$window")
    if [[ "$title" != *Connect ]]; then break; fi
    sleep .1
  done
  echo "$role window: $title"
  case "$role" in
    EDITOR) expected=Editor ;;
    JOURNALIST) expected=Journalist ;;
    LAYOUT_DESIGNER) expected='Layout Designer' ;;
  esac
  [[ "$title" == "Newspaper — $expected" ]] || { cat "$tmp/$role.log"; exit 1; }
done
sleep 3
for log in "$tmp"/{EDITOR,JOURNALIST,LAYOUT_DESIGNER}.log; do
  if grep -E 'Exception|Error' "$log"; then exit 1; fi
done
echo 'The installed server and all three JavaFX role windows are connected.'
