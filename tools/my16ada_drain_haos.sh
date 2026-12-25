#!/usr/bin/env bash
set -euo pipefail

# my16ada_drain_haos.sh — Drain any MY16ADA head-unit log bundles buffered on a
# 24/7 Home Assistant host (/share/my16ada-logs/bundles) into a workstation's
# local log receiver (http://127.0.0.1:8766/api/v1/my16ada-logs/upload).

readonly HA_HOST="${MY16ADA_HA_HOST:-}"
readonly HA_DIR="${MY16ADA_HA_DIR:-/share/my16ada-logs/bundles}"
readonly RECEIVER_URL="${MY16ADA_RECEIVER_URL:-http://127.0.0.1:8766/api/v1/my16ada-logs/upload}"
readonly TOKEN_FILE="${MY16ADA_TOKEN_FILE:-${HOME}/.config/my16ada-log-relay/relay.token}"
readonly DEST_DIR="${MY16ADA_DEST_DIR:-${HOME}/.local/share/my16ada-logs}"

if [[ -z "${HA_HOST}" ]]; then
    echo "Usage: MY16ADA_HA_HOST=<ssh-host-or-alias> $0" >&2
    exit 2
fi

if [[ ! -r "${TOKEN_FILE}" ]]; then
    echo "[my16ada-drain] Relay token missing (${TOKEN_FILE}); skipping." >&2
    exit 0
fi

RELAY_BEARER="$(tr -d '[:space:]' < "${TOKEN_FILE}")"
if [[ -z "${RELAY_BEARER}" ]]; then
    echo "[my16ada-drain] Relay token empty; skipping." >&2
    exit 0
fi

# Bail out quietly if Home Assistant is unreachable (e.g. workstation away from home LAN)
if ! mapfile -t REMOTE_FILES < <(
    ssh -o BatchMode=yes -o ConnectTimeout=3 "${HA_HOST}" \
        "ls -1tr ${HA_DIR}/*.zip 2>/dev/null || true" 2>/dev/null
); then
    exit 0
fi

if [[ "${#REMOTE_FILES[@]}" -eq 0 ]]; then
    exit 0
fi

TMP_DIR="$(mktemp -d "${TMPDIR:-/tmp}/my16ada_drain_XXXXXX")"
cleanup() {
    rm -rf "${TMP_DIR}"
}
trap cleanup EXIT

drained=0
for rpath in "${REMOTE_FILES[@]}"; do
    [[ -n "${rpath}" ]] || continue
    fname="$(basename -- "${rpath}")"
    lfile="${TMP_DIR}/${fname}"

    if ! ssh -o BatchMode=yes -o ConnectTimeout=5 "${HA_HOST}" "cat -- '${rpath}'" > "${lfile}"; then
        echo "[my16ada-drain] Failed fetching ${fname} from ${HA_HOST}" >&2
        continue
    fi
    if [[ ! -s "${lfile}" ]]; then
        continue
    fi

    local_sha="$(sha256sum "${lfile}" | awk '{print $1}')"
    http_code="$(
        curl -sS -m 15 -o /dev/null -w '%{http_code}' \
            -X POST "${RECEIVER_URL}" \
            -H "Authorization: Bearer ${RELAY_BEARER}" \
            -H "Content-Type: application/zip" \
            -H "X-Bundle-Name: ${fname}" \
            -H "X-Bundle-Sha256: ${local_sha}" \
            --data-binary "@${lfile}" || echo "000"
    )"

    if [[ "${http_code}" == "200" || "${http_code}" == "201" ]]; then
        ssh -o BatchMode=yes -o ConnectTimeout=5 "${HA_HOST}" "rm -f -- '${rpath}'" || true
        drained=$((drained + 1))
        echo "[my16ada-drain] Drained ${fname} (sha=${local_sha:0:12}, HTTP ${http_code}) -> ${DEST_DIR}" >&2
    else
        echo "[my16ada-drain] Receiver returned HTTP ${http_code} for ${fname}; keeping on ${HA_HOST}" >&2
    fi
done

if [[ "${drained}" -gt 0 ]]; then
    echo "[my16ada-drain] Completed: drained ${drained} bundle(s) from ${HA_HOST}" >&2
fi
