#!/usr/bin/env bash
set -euo pipefail

OUT_DIR="${1:-./captures}"
REMOTE_OVERRIDE="${2:-}"
mkdir -p "$OUT_DIR"
STAMP="$(date +%Y%m%d_%H%M%S)"

OPLUS_CFA_DIR="/data/misc/bluetooth/cached_hci"
DEFAULT_LOG_PATH="/data/misc/bluetooth/logs/btsnoop_hci.log"
REMOTE_PATH=""

if [ -n "$REMOTE_OVERRIDE" ]; then
  if adb shell "su -c 'test -s \"$REMOTE_OVERRIDE\"'" 2>/dev/null; then
    REMOTE_PATH="$REMOTE_OVERRIDE"
  else
    echo "ERROR: Specified remote capture does not exist or is empty: $REMOTE_OVERRIDE"
    exit 1
  fi
else
  # 1. ColorOS 17 / OnePlus 15 primary path: /data/misc/bluetooth/cached_hci/btsnoop_hci_*.cfa
  PICK_OPLUS_CFA='
    best=""; best_t=0;
    for f in /data/misc/bluetooth/cached_hci/btsnoop_hci_*.cfa; do
      [ -s "$f" ] || continue
      t=$(stat -c "%Y" "$f" 2>/dev/null || echo 0)
      if [ "$t" -ge "$best_t" ]; then best="$f"; best_t="$t"; fi
    done
    echo "$best"
  '
  REMOTE_PATH="$(adb shell "su -c '$PICK_OPLUS_CFA'" 2>/dev/null | tr -d '\r' | tail -n 1 || true)"

  # 2. Standard AOSP path: /data/misc/bluetooth/logs/btsnoop_hci.log
  if [ -z "$REMOTE_PATH" ] && adb shell "su -c 'test -s \"$DEFAULT_LOG_PATH\"'" 2>/dev/null; then
    REMOTE_PATH="$DEFAULT_LOG_PATH"
  fi

  # 3. Fallback search across /data for any *btsnoop* capture
  if [ -z "$REMOTE_PATH" ]; then
    echo "No capture in $OPLUS_CFA_DIR/btsnoop_hci_*.cfa or $DEFAULT_LOG_PATH; searching /data for *btsnoop*..."
    CANDIDATES_RAW="$(adb shell "su -c 'find /data -type f -name \"*btsnoop*\" 2>/dev/null'" | tr -d '\r' || true)"
    if [ -z "$CANDIDATES_RAW" ]; then
      echo "ERROR: No btsnoop files found under /data."
      echo "Enable 'Bluetooth HCI snoop log' in Developer Options, toggle Bluetooth off/on, reproduce, and retry."
      exit 1
    fi

    echo "Found candidate(s):"
    echo "$CANDIDATES_RAW" | sed 's/^/  - /'

    PICK_CMD='
      best_cap=""; best_cap_t=0;
      best_any=""; best_any_t=0;
      for f in $(find /data -type f -name "*btsnoop*" 2>/dev/null); do
        [ -s "$f" ] || continue
        t=$(stat -c "%Y" "$f" 2>/dev/null || echo 0)
        case "$f" in
          *.cfa|*.log)
            if [ "$t" -ge "$best_cap_t" ]; then best_cap="$f"; best_cap_t="$t"; fi ;;
        esac
        if [ "$t" -ge "$best_any_t" ]; then best_any="$f"; best_any_t="$t"; fi
      done
      if [ -n "$best_cap" ]; then echo "$best_cap"; else echo "$best_any"; fi
    '
    REMOTE_PATH="$(adb shell "su -c '$PICK_CMD'" | tr -d '\r' | tail -n 1 || true)"
    if [ -z "$REMOTE_PATH" ]; then
      echo "ERROR: Candidates were found, but none are non-empty."
      echo "Enable 'Bluetooth HCI snoop log' in Developer Options, toggle Bluetooth off/on, reproduce, and retry."
      exit 1
    fi
  fi
fi

EXT="log"
case "$REMOTE_PATH" in
  *.cfa) EXT="cfa" ;;
esac
OUT_FILE="$OUT_DIR/btsnoop_hci_${STAMP}.${EXT}"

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
