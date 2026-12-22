#!/usr/bin/env bash
# View Meta Ray-Ban Meeting Preview on macOS.
# Mode A: share the scrcpy window in Zoom/Meet/Teams.
# Mode B: pull the phone's localhost HEVC/H.264 stream over USB via adb forward.
set -euo pipefail

export PATH="/opt/homebrew/bin:/usr/local/bin:${PATH}"

PORT="${RAYBAN_USB_PORT:-18554}"
CODEC="${RAYBAN_USB_CODEC:-hevc}"
SERIAL="${ANDROID_SERIAL:-}"
SCRCPY_ARGS=(--window-title "Ray-Ban Meeting Preview" --no-audio --stay-awake)
FORWARD_SET=0

usage() {
  cat <<'EOF'
Usage:
  scripts/mac-rayban-view.sh --scrcpy [--turn-screen-off] [-s SERIAL]
  scripts/mac-rayban-view.sh --stream [--port 18554] [--h264] [-s SERIAL]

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

cleanup() {
  if [[ "$FORWARD_SET" -eq 1 ]]; then
    adb_cmd forward --remove "tcp:${PORT}" >/dev/null 2>&1 || true
  fi
}

adb_cmd() {
  if [[ -n "$SERIAL" ]]; then
    adb -s "$SERIAL" "$@"
  else
    adb "$@"
  fi
}

select_device() {
  local devices=()
  local line serial state
  while IFS= read -r line; do
    serial="${line%%$'\t'*}"
    state="${line##*$'\t'}"
    if [[ "$state" == "device" ]]; then
      devices+=("$serial")
    fi
  done < <(adb devices | awk 'NR>1 && NF>=2 { print $1 "\t" $2 }')

  if [[ -n "$SERIAL" ]]; then
    local found=0
    local device
    for device in "${devices[@]+"${devices[@]}"}"; do
      if [[ "$device" == "$SERIAL" ]]; then
        found=1
        break
      fi
    done
    if [[ "$found" -ne 1 ]]; then
      echo "Device '$SERIAL' is not connected/authorized." >&2
      exit 1
    fi
    return
  fi

  if [[ "${#devices[@]}" -eq 0 ]]; then
    echo "No authorized Android device found. Connect the phone over USB and allow debugging." >&2
    exit 1
  fi
  if [[ "${#devices[@]}" -gt 1 ]]; then
    echo "Multiple Android devices are attached:" >&2
    printf '  %s\n' "${devices[@]}" >&2
    echo "Re-run with -s <serial> to pick one." >&2
    exit 1
  fi
  SERIAL="${devices[0]}"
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
    --port)
      if [[ $# -lt 2 || -z "${2:-}" ]]; then
        echo "--port requires a value" >&2
        exit 1
      fi
      PORT="$2"
      shift
      ;;
    -s)
      if [[ $# -lt 2 || -z "${2:-}" ]]; then
        echo "-s requires a device serial" >&2
        exit 1
      fi
      SERIAL="$2"
      shift
      ;;
    --h264) CODEC="h264" ;;
    -h|--help) usage; exit 0 ;;
    *) echo "Unknown argument: $1" >&2; usage; exit 1 ;;
  esac
  shift
done

need adb
adb start-server >/dev/null
select_device
SCRCPY_ARGS+=(-s "$SERIAL")
trap cleanup EXIT INT TERM

case "$MODE" in
  scrcpy)
    need scrcpy
    if [[ "$TURN_SCREEN_OFF" -eq 1 ]]; then
      SCRCPY_ARGS+=(--turn-screen-off)
    fi
    echo "Starting scrcpy on ${SERIAL}. Share the 'Ray-Ban Meeting Preview' window in your meeting app."
    scrcpy "${SCRCPY_ARGS[@]}"
    ;;
  stream)
    need ffplay
    echo "Forwarding localhost:${PORT} over USB (${SERIAL})..."
    adb_cmd forward "tcp:${PORT}" "tcp:${PORT}"
    FORWARD_SET=1
    echo "Waiting for Meeting Preview USB Stream (${CODEC}) on 127.0.0.1:${PORT}"
    echo "On the phone: open Meeting Preview, then tap USB Stream."
    ffplay \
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
