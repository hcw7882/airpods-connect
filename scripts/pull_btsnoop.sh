#!/usr/bin/env bash
set -euo pipefail

OUT_DIR="${1:-./captures}"
mkdir -p "$OUT_DIR"
STAMP="$(date +%Y%m%d_%H%M%S)"
OUT_FILE="$OUT_DIR/btsnoop_hci_${STAMP}.log"

echo "Pulling btsnoop_hci.log via root shell..."
adb shell "su -c 'cat /data/misc/bluetooth/logs/btsnoop_hci.log'" > "$OUT_FILE"
echo "Saved: $OUT_FILE (open in Wireshark with pabloaul/apple-wireshark Lua plugins)"
