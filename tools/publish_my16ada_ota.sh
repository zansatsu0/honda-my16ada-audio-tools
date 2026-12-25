#!/usr/bin/env bash
set -euo pipefail

# Publishes locally built Honda MY16ADA Gradle APKs + atomic manifest.json to a
# Home Assistant host (<MY16ADA_OTA_HA_HOST>:/config/my16ada_ota/staged/) so the
# 24/7 Home Assistant watcher (or MY16ADA Companion phone app) installs them
# automatically when the head unit wakes up.

SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd -- "${SCRIPT_DIR}/.." && pwd)"
SDK_DIR="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
HA_HOST="${MY16ADA_OTA_HA_HOST:-}"
REMOTE_BASE="${MY16ADA_OTA_REMOTE_BASE:-/config/my16ada_ota}"
REMOTE_STAGED="${REMOTE_BASE}/staged"
OTA_TOKEN_FILE="${MY16ADA_OTA_TOKEN_FILE:-${HOME}/.config/my16ada-ota/ota.token}"
ADBKEY_PRIV="${HOME}/.android/adbkey"
ADBKEY_PUB="${HOME}/.android/adbkey.pub"
BUILD_VARIANT="${MY16ADA_BUILD_VARIANT:-release}"

QUIET_IF_OFFLINE=0
for arg in "$@"; do
    case "${arg}" in
        --quiet-if-offline) QUIET_IF_OFFLINE=1 ;;
        --debug) BUILD_VARIANT="debug" ;;
        --release) BUILD_VARIANT="release" ;;
        -h|--help)
            cat >&2 <<'EOF'
Usage: MY16ADA_OTA_HA_HOST=<ssh-host> [options] publish_my16ada_ota.sh

Options:
  --release           Publish release APKs (default; falls back to debug if missing)
  --debug             Publish debug APKs
  --quiet-if-offline  Exit 0 with warning if the Home Assistant SSH host is unreachable

Environment:
  ANDROID_HOME / ANDROID_SDK_ROOT  Android SDK path (used to locate aapt2)
  MY16ADA_OTA_HA_HOST              SSH host or ~/.ssh/config alias for Home Assistant
  MY16ADA_OTA_REMOTE_BASE          Remote OTA directory (default: /config/my16ada_ota)
  MY16ADA_OTA_TOKEN_FILE           Path to shared OTA token file (default: ~/.config/my16ada-ota/ota.token)
EOF
            exit 0
            ;;
        *)
            echo "Unknown option: ${arg}" >&2
            exit 2
            ;;
    esac
done

if [[ "${SKIP_OTA_PUBLISH:-0}" == "1" ]]; then
    echo "[OTA] SKIP_OTA_PUBLISH=1 set; skipping HA OTA staging." >&2
    exit 0
fi

if [[ -z "${HA_HOST}" ]]; then
    echo "[OTA] ERROR: Set MY16ADA_OTA_HA_HOST=<ssh-host-or-alias> before publishing." >&2
    exit 2
fi

AAPT2=""
if [[ -n "${SDK_DIR}" && -d "${SDK_DIR}/build-tools" ]]; then
    AAPT2="$(find "${SDK_DIR}/build-tools" -maxdepth 2 -name aapt2 -type f -executable 2>/dev/null | sort -V | tail -n 1 || true)"
fi
if [[ -z "${AAPT2}" || ! -x "${AAPT2}" ]]; then
    echo "[OTA] ERROR: aapt2 not found. Set ANDROID_HOME to your Android SDK directory." >&2
    exit 1
fi

find_module_apk() {
    local mod="$1"
    local base="${REPO_ROOT}/${mod}/build/outputs/apk"
    if [[ "${BUILD_VARIANT}" == "release" && -f "${base}/release/${mod}-release.apk" ]]; then
        printf '%s\n' "${base}/release/${mod}-release.apk"
    elif [[ -f "${base}/debug/${mod}-debug.apk" ]]; then
        printf '%s\n' "${base}/debug/${mod}-debug.apk"
    else
        printf '\n'
    fi
}

TMP_DIR="$(mktemp -d)"
cleanup() {
    rm -rf "${TMP_DIR}"
}
trap cleanup EXIT

# Verify & collect metadata for built head-unit APKs in safe install order (honda-dsp-studio LAST)
declare -a APK_SPECS=(
    "1|false|headunit-diag.apk|$(find_module_apk headunit-diag)"
    "2|false|carplay-wireless-receiver.apk|$(find_module_apk carplay-wireless-receiver)"
    "3|true|honda-dsp-studio.apk|$(find_module_apk honda-dsp-studio)"
)

MANIFEST_ITEMS="${TMP_DIR}/items.tsv"
: > "${MANIFEST_ITEMS}"
STAGED_COUNT=0

for spec in "${APK_SPECS[@]}"; do
    IFS='|' read -r order xposed_reboot filename apk_path <<< "${spec}"
    if [[ -z "${apk_path}" || ! -f "${apk_path}" ]]; then
        echo "[OTA] Skipping missing APK for ${filename}" >&2
        continue
    fi

    # Guard Android 4.2.2 Dalvik compatibility (dex\n035\0)
    python3 - "${apk_path}" <<'PY'
import sys, zipfile
p = sys.argv[1]
with zipfile.ZipFile(p) as z:
    hdr = z.read("classes.dex")[:8]
if hdr != b"dex\n035\x00":
    sys.stderr.write(f"[OTA] ERROR: {p} has non-API17 DEX header {hdr!r}\n")
    sys.exit(1)
PY

    badging="$("${AAPT2}" dump badging "${apk_path}" | head -n 5)"
    pkg="$(printf '%s\n' "${badging}" | sed -n "s/^package: name='\([^']*\)'.*/\1/p" | head -n 1)"
    vc="$(printf '%s\n' "${badging}" | sed -n "s/.*versionCode='\([^']*\)'.*/\1/p" | head -n 1)"
    vn="$(printf '%s\n' "${badging}" | sed -n "s/.*versionName='\([^']*\)'.*/\1/p" | head -n 1)"
    if [[ -z "${pkg}" || -z "${vc}" ]]; then
        echo "[OTA] ERROR: Failed to parse badging for ${apk_path}" >&2
        exit 1
    fi
    sha="$(sha256sum "${apk_path}" | awk '{print $1}')"
    sz="$(stat -c '%s' "${apk_path}")"
    cp "${apk_path}" "${TMP_DIR}/${filename}"
    printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\n' \
        "${order}" "${pkg}" "${filename}" "${vc}" "${vn}" "${sha}" "${sz}" "${xposed_reboot}" \
        >> "${MANIFEST_ITEMS}"
    STAGED_COUNT=$((STAGED_COUNT + 1))
done

if (( STAGED_COUNT == 0 )); then
    echo "[OTA] ERROR: No built APKs found to publish. Run ./gradlew assembleRelease first." >&2
    exit 1
fi

python3 - "${MANIFEST_ITEMS}" "${TMP_DIR}/manifest.json" <<'PY'
import datetime, json, sys

items_path, out_path = sys.argv[1], sys.argv[2]
packages = []
with open(items_path, "r", encoding="utf-8") as f:
    for line in f:
        line = line.rstrip("\n")
        if not line:
            continue
        order, pkg, fname, vc, vn, sha, sz, xposed = line.split("\t")
        packages.append({
            "order": int(order),
            "packageName": pkg,
            "filename": fname,
            "versionCode": int(vc),
            "versionName": vn,
            "sha256": sha,
            "sizeBytes": int(sz),
            "xposedRebootNeeded": (xposed == "true"),
        })

packages.sort(key=lambda x: x["order"])
manifest = {
    "schemaVersion": 1,
    "generatedAtUtc": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
    "packages": packages,
}
with open(out_path, "w", encoding="utf-8") as f:
    json.dump(manifest, f, indent=2)
    f.write("\n")
PY

if ! ssh -o BatchMode=yes -o ConnectTimeout=3 "${HA_HOST}" "mkdir -p '${REMOTE_STAGED}'" 2>/dev/null; then
    if (( QUIET_IF_OFFLINE == 1 )); then
        echo "[OTA] WARN: ${HA_HOST} unreachable right now; run publish_my16ada_ota.sh when back on home LAN." >&2
        exit 0
    fi
    echo "[OTA] ERROR: Cannot reach ${HA_HOST} over SSH." >&2
    exit 1
fi

upload_file_atomic() {
    local local_path="$1"
    local remote_path="$2"
    local mode="$3"
    ssh -o BatchMode=yes -o ConnectTimeout=5 "${HA_HOST}" \
        "umask 077; cat > '${remote_path}.tmp' && chmod '${mode}' '${remote_path}.tmp' && mv -f '${remote_path}.tmp' '${remote_path}'" \
        < "${local_path}"
}

while IFS=$'\t' read -r _order pkg fname vc vn sha _sz _xposed; do
    upload_file_atomic "${TMP_DIR}/${fname}" "${REMOTE_STAGED}/${fname}" 644
    echo "[OTA] Staged ${pkg} v${vn} (vc=${vc}, sha256=${sha:0:12}...) on ${HA_HOST}" >&2
done < "${MANIFEST_ITEMS}"

if [[ -s "${OTA_TOKEN_FILE}" ]]; then
    upload_file_atomic "${OTA_TOKEN_FILE}" "${REMOTE_BASE}/.ota_token" 600
fi

if [[ -s "${ADBKEY_PRIV}" && -s "${ADBKEY_PUB}" ]]; then
    if ! ssh -n -o BatchMode=yes -o ConnectTimeout=5 "${HA_HOST}" "test -s '${REMOTE_BASE}/.adbkey' && test -s '${REMOTE_BASE}/.adbkey.pub'"; then
        upload_file_atomic "${ADBKEY_PRIV}" "${REMOTE_BASE}/.adbkey" 600
        upload_file_atomic "${ADBKEY_PUB}" "${REMOTE_BASE}/.adbkey.pub" 644
        echo "[OTA] Provisioned trusted ADB bootstrap key (chmod 600) on ${HA_HOST}" >&2
    fi
fi

upload_file_atomic "${TMP_DIR}/manifest.json" "${REMOTE_STAGED}/manifest.json" 644
echo "[OTA] Published ${STAGED_COUNT} MY16ADA APK(s) + manifest.json to ${HA_HOST}:${REMOTE_STAGED}/" >&2
