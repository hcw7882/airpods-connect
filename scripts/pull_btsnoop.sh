#!/usr/bin/env bash
set -euo pipefail

OUT_DIR="${1:-./captures}"
REMOTE_OVERRIDE="${2:-}"
mkdir -p "$OUT_DIR"
STAMP="$(date +%Y%m%d_%H%M%S)"
OUT_FILE="$OUT_DIR/btsnoop_hci_${STAMP}.log"

DEFAULT_PATH="/data/misc/bluetooth/logs/btsnoop_hci.log"
REMOTE_PATH=""

if [ -n "$REMOTE_OVERRIDE" ]; then
  if adb shell "su -c 'test -s \"$REMOTE_OVERRIDE\"'" 2>/dev/null; then
    REMOTE_PATH="$REMOTE_OVERRIDE"
  else
    echo "ERROR: Specified remote capture does not exist or is empty: $REMOTE_OVERRIDE"
    exit 1
  fi
elif adb shell "su -c 'test -s \"$DEFAULT_PATH\"'" 2>/dev/null; then
  REMOTE_PATH="$DEFAULT_PATH"
else
  echo "Default $DEFAULT_PATH not found or empty; searching /data for *btsnoop*..."
  CANDIDATES_RAW="$(adb shell "su -c 'find /data -type f -name \"*btsnoop*\" 2>/dev/null'" | tr -d '\r' || true)"
  if [ -z "$CANDIDATES_RAW" ]; then
    echo "ERROR: No btsnoop files found under /data."
    echo "Enable 'Bluetooth HCI snoop log' in Developer Options, toggle Bluetooth off/on, reproduce, and retry."
    exit 1
  fi

  echo "Found candidate(s):"
  echo "$CANDIDATES_RAW" | sed 's/^/  - /'

  # Pick most recently modified non-empty .log file first, then any non-empty match
  PICK_CMD='
    best_log=""; best_log_t=0;
    best_any=""; best_any_t=0;
    for f in $(find /data -type f -name "*btsnoop*" 2>/dev/null); do
      [ -s "$f" ] || continue
      t=$(stat -c "%Y" "$f" 2>/dev/null || echo 0)
      case "$f" in
        *.log)
          if [ "$t" -ge "$best_log_t" ]; then best_log="$f"; best_log_t="$t"; fi ;;
      esac
      if [ "$t" -ge "$best_any_t" ]; then best_any="$f"; best_any_t="$t"; fi
    done
    if [ -n "$best_log" ]; then echo "$best_log"; else echo "$best_any"; fi
  '
  REMOTE_PATH="$(adb shell "su -c '$PICK_CMD'" | tr -d '\r' | tail -n 1 || true)"
  if [ -z "$REMOTE_PATH" ]; then
    echo "ERROR: Candidates were found, but none are non-empty."
    echo "Enable 'Bluetooth HCI snoop log' in Developer Options, toggle Bluetooth off/on, reproduce, and retry."
    exit 1
  fi
fi

echo "Pulling $REMOTE_PATH via root exec-out..."
adb exec-out "su -c 'cat \"$REMOTE_PATH\"'" > "$OUT_FILE"

if [ ! -s "$OUT_FILE" ]; then
  rm -f "$OUT_FILE"
  echo "ERROR: Pulled capture is empty."
  exit 1
fi

MAGIC="$(python3 -c 'import sys; d=open(sys.argv[1],"rb").read(8); print("OK" if d==b"btsnoop\x00" else repr(d))' "$OUT_FILE")"
if [ "$MAGIC" != "OK" ]; then
  echo "ERROR: Pulled file does not start with valid btsnoop\\0 header (got: $MAGIC)"
  echo "Check that su is not printing banners to stdout, or pull manually from: $REMOTE_PATH"
  exit 1
fi

SIZE="$(wc -c < "$OUT_FILE" | tr -d ' ')"
echo "Saved: $OUT_FILE ($SIZE bytes)"
echo "Parse sanitized report with:"
echo "  python3 scripts/parse_btsnoop.py \"$OUT_FILE\" --sanitize"
