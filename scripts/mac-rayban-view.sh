#!/usr/bin/env bash
# View Meta Ray-Ban Meeting Preview on macOS.
# Mode A: share the scrcpy window in Zoom/Meet/Teams.
# Mode B: pull the phone's localhost HEVC/H.264 stream over USB via adb forward.
set -euo pipefail

PORT="${RAYBAN_USB_PORT:-18554}"
CODEC="${RAYBAN_USB_CODEC:-hevc}"
SCRCPY_ARGS=(--window-title "Ray-Ban Meeting Preview" --no-audio --stay-awake)

usage() {
  cat <<'EOF'
Usage:
  scripts/mac-rayban-view.sh --scrcpy [--turn-screen-off]
  scripts/mac-rayban-view.sh --stream [--port 18554] [--h264]

Prerequisites:
  brew install scrcpy ffmpeg android-platform-tools
  Phone USB debugging enabled, glasses streaming in Meeting Preview.

Mode A (--scrcpy):
  Opens a clean scrcpy window of the phone. Share that window in the meeting app.
  Optional --turn-screen-off keeps the phone panel dark while the virtual display stays live.

Mode B (--stream):
  Forwards tcp:18554 and plays the glasses elementary stream with low-latency ffplay.
  In the Android app: Meeting Preview -> USB Stream.
  OBS: Media Source, uncheck Local File, Input tcp://127.0.0.1:18554, Input Format hevc
       (use h264 if the overlay shows H.264, e.g. MockDeviceKit).
EOF
}

need() {
  if ! command -v "$1" >/dev/null 2>&1; then
    echo "Missing '$1'. Install it and retry." >&2
    exit 1
  fi
}

if [[ $# -eq 0 ]]; then
  usage
  exit 1
fi

MODE=""
TURN_SCREEN_OFF=0
while [[ $# -gt 0 ]]; do
  case "$1" in
    --scrcpy) MODE="scrcpy" ;;
    --stream) MODE="stream" ;;
    --turn-screen-off) TURN_SCREEN_OFF=1 ;;
    --port) PORT="$2"; shift ;;
    --h264) CODEC="h264" ;;
    -h|--help) usage; exit 0 ;;
    *) echo "Unknown argument: $1" >&2; usage; exit 1 ;;
  esac
  shift
done

need adb
adb start-server >/dev/null
if ! adb devices | awk 'NR>1 && $2=="device" { found=1 } END { exit !found }'; then
  echo "No authorized Android device found. Connect the phone over USB and allow debugging." >&2
  exit 1
fi

case "$MODE" in
  scrcpy)
    need scrcpy
    if [[ "$TURN_SCREEN_OFF" -eq 1 ]]; then
      SCRCPY_ARGS+=(--turn-screen-off)
    fi
    echo "Starting scrcpy. Share the 'Ray-Ban Meeting Preview' window in your meeting app."
    exec scrcpy "${SCRCPY_ARGS[@]}"
    ;;
  stream)
    need ffplay
    echo "Forwarding localhost:${PORT} over USB..."
    adb forward "tcp:${PORT}" "tcp:${PORT}"
    echo "Waiting for Meeting Preview USB Stream (${CODEC}) on 127.0.0.1:${PORT}"
    echo "On the phone: open Meeting Preview, then tap USB Stream."
    exec ffplay \
      -fflags nobuffer \
      -flags low_delay \
      -framedrop \
      -probesize 32 \
      -analyzeduration 0 \
      -sync ext \
      -f "$CODEC" \
      -i "tcp://127.0.0.1:${PORT}"
    ;;
  *)
    usage
    exit 1
    ;;
esac
