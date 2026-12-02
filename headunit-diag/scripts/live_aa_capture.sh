#!/usr/bin/env bash
set -euo pipefail

if [[ $# -lt 1 ]]; then
    echo "Usage: $0 <headunit-ip[:port]> [output-dir]" >&2
    echo "Example: $0 192.168.1.100:5555 ./capture" >&2
    exit 1
fi

TARGET="$1"
if [[ "${TARGET}" != *:* ]]; then
    TARGET="${TARGET}:5555"
fi

OUT_DIR="${2:-./capture}"
LOG_FILE="${OUT_DIR}/live_aa_logcat.txt"
FLINGER_FILE="${OUT_DIR}/live_aa_flinger.txt"

mkdir -p "${OUT_DIR}"
: > "${LOG_FILE}"
: > "${FLINGER_FILE}"

echo "[$(date '+%H:%M:%S')] Connecting to ${TARGET}..." | tee -a "${LOG_FILE}"
adb connect "${TARGET}" >/dev/null
adb -s "${TARGET}" logcat -c

# Stream filtered Android Auto / audio routing logcat in the background
adb -s "${TARGET}" logcat -v time \
    | grep --line-buffered -i -E \
        "AndroidAuto|AHU\.|GAL|AvAp|AudioFlinger|AudioPolicy|AudioService|AudioTrack|AudioManager|Hft|CpuCom|Volume|Interrupt|DAINT|SPEAKER_INT|tegra|alsa|MediaCore|VoicePortal" \
    >> "${LOG_FILE}" 2>&1 &
LOG_PID=$!

cleanup() {
    kill "${LOG_PID}" 2>/dev/null || true
}
trap cleanup EXIT INT TERM

echo "[$(date '+%H:%M:%S')] Capturing to ${OUT_DIR} (Ctrl-C to stop)..."

# Poll AudioFlinger active tracks and Audio Focus every 1 second
while true; do
    {
        echo "===== $(date '+%H:%M:%S') ====="
        adb -s "${TARGET}" shell '
            dumpsys audio | grep -E "Audio Focus|pack:|STREAM_MUSIC|STREAM_DAINT|STREAM_VOICE_CALL|STREAM_BLUETOOTH_SCO|Current:"
            echo "--- FLINGER ---"
            dumpsys media.audio_flinger | grep -E "Output thread|io handle:|standby:|total writes:|active tracks|^      [0-9]|^   Name Client"
        ' 2>&1 || true
    } >> "${FLINGER_FILE}"
    sleep 1
done
