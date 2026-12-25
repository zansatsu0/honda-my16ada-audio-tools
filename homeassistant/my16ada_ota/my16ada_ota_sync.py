#!/usr/local/bin/python3
"""
Home Assistant 24/7 Automated OTA Pusher for Honda MY16ADA (configured via MY16ADA_IP).

Primary transport:
  - Authenticated + signing-cert-verified HTTP POST to http://<MY16ADA_IP>:8088/api/ota/install
    (zero ADB needed once headunit-diag >= v2.3.0 is installed).

One-time bootstrap fallback:
  - If /api/ota/status returns HTTP 404 (headunit-diag still on pre-OTA v2.2.0/v2.2.1),
    uses a pure-Python Android 4.2.2 TCP :5555 ADB client authenticated with the workstation's
    already-trusted .adbkey to install headunit-wireless-diag.apk ONCE, waits for :8088/api/ota/status
    to come online, and pushes all remaining APKs over signed HTTP :8088.

Outputs a single compact JSON object to stdout for Home Assistant shell_command response_variable.
"""

from __future__ import annotations

import datetime
import fcntl
import hashlib
import json
import os
import socket
import struct
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path
from typing import Any

HEADUNIT_IP = os.environ.get("MY16ADA_IP", "192.0.2.10")
HEADUNIT_HTTP_PORT = int(os.environ.get("MY16ADA_HTTP_PORT", "8088"))
HEADUNIT_ADB_PORT = int(os.environ.get("MY16ADA_ADB_PORT", "5555"))
BASE_DIR = Path(os.environ.get("MY16ADA_OTA_DIR", str(Path(__file__).resolve().parent)))
STAGED_DIR = BASE_DIR / "staged"
MANIFEST_PATH = STAGED_DIR / "manifest.json"
TOKEN_PATH = BASE_DIR / ".ota_token"
ADBKEY_PATH = BASE_DIR / ".adbkey"
STATE_PATH = BASE_DIR / "state.json"
LOCK_PATH = BASE_DIR / ".sync.lock"

HEADUNIT_DIAG_PKG = "io.github.zansatsu0.headunitdiag"

# Android ADB wire protocol constants
A_CNXN = 0x4E584E43
A_AUTH = 0x48545541
A_OPEN = 0x4E45504F
A_OKAY = 0x59414B4F
A_CLSE = 0x45534C43
A_WRTE = 0x45545257
ADB_VERSION = 0x01000000
ADB_AUTH_TOKEN = 1
ADB_AUTH_SIGNATURE = 2
SHA1_DIGESTINFO_PREFIX = bytes.fromhex("3021300906052b0e03021a05000414")


def utc_now_iso() -> str:
    return datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        while True:
            chunk = f.read(65536)
            if not chunk:
                break
            h.update(chunk)
    return h.hexdigest()


def load_json_file(path: Path, default: Any) -> Any:
    try:
        with path.open("r", encoding="utf-8") as f:
            return json.load(f)
    except Exception:
        return default


def save_json_atomic(path: Path, data: Any) -> None:
    tmp = path.with_suffix(path.suffix + ".tmp")
    with tmp.open("w", encoding="utf-8") as f:
        json.dump(data, f, indent=2)
        f.write("\n")
    os.replace(tmp, path)


def http_get_json(url: str, timeout: float = 5.0) -> tuple[int, dict[str, Any]]:
    req = urllib.request.Request(url, method="GET")
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            raw = resp.read().decode("utf-8", errors="replace")
            return resp.status, json.loads(raw)
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8", errors="replace")
        try:
            body = json.loads(raw)
        except Exception:
            body = {"error": raw.strip()}
        return e.code, body


def fetch_installed_packages(base_url: str, timeout: float = 4.0) -> dict[str, dict[str, Any]]:
    qs = urllib.parse.urlencode({"grep": "io\\.github\\.zansatsu0\\.headunitdiag|io\\.github\\.zansatsu0\\.carplay|cn\\.autohack\\.coolui"})
    code, data = http_get_json(f"{base_url}/api/packages?{qs}", timeout=timeout)
    if code != 200 or not isinstance(data, dict):
        raise RuntimeError(f"/api/packages returned HTTP {code}")
    out: dict[str, dict[str, Any]] = {}
    for entry in data.get("packages", []):
        pn = entry.get("packageName")
        if pn:
            out[pn] = entry
    return out


def probe_online(timeout: float = 1.5) -> bool:
    """Zero-noise connectivity probe for HA command_line binary_sensor."""
    try:
        with socket.create_connection((HEADUNIT_IP, HEADUNIT_HTTP_PORT), timeout=timeout):
            return True
    except OSError:
        return False


def sign_adb_token_pkcs1_sha1(adbkey_path: Path, token_20b: bytes) -> bytes:
    """Signs a 20-byte ADB AUTH token using PKCS#1 v1.5 SHA-1 DigestInfo (matches AOSP RSA_sign)."""
    from cryptography.hazmat.primitives.serialization import load_pem_private_key

    key = load_pem_private_key(adbkey_path.read_bytes(), password=None)
    nums = key.private_numbers()
    n = nums.public_numbers.n
    d = nums.d
    k = (n.bit_length() + 7) // 8
    t = SHA1_DIGESTINFO_PREFIX + token_20b
    ps_len = k - len(t) - 3
    if ps_len < 8:
        raise ValueError("RSA key too small for ADB AUTH signing")
    em = b"\x00\x01" + (b"\xff" * ps_len) + b"\x00" + t
    sig_int = pow(int.from_bytes(em, "big"), d, n)
    return sig_int.to_bytes(k, "big")


class PurePythonAdbClient:
    """Minimal Android 4.2.2 TCP :5555 ADB client for one-time headunit-diag OTA bootstrap."""

    def __init__(self, host: str, port: int, adbkey_path: Path, timeout: float = 10.0) -> None:
        self.host = host
        self.port = port
        self.adbkey_path = adbkey_path
        self.timeout = timeout
        self.sock: socket.socket | None = None
        self.maxdata = 4096
        self._next_local_id = 1

    def __enter__(self) -> "PurePythonAdbClient":
        self.connect()
        return self

    def __exit__(self, exc_type: Any, exc: Any, tb: Any) -> None:
        self.close()

    def close(self) -> None:
        if self.sock is not None:
            try:
                self.sock.close()
            except Exception:
                pass
            self.sock = None

    def _recv_exact(self, n: int) -> bytes:
        assert self.sock is not None
        chunks = bytearray()
        while len(chunks) < n:
            part = self.sock.recv(n - len(chunks))
            if not part:
                raise EOFError("ADB socket closed unexpectedly")
            chunks.extend(part)
        return bytes(chunks)

    def _send_msg(self, cmd: int, arg0: int, arg1: int, data: bytes = b"") -> None:
        assert self.sock is not None
        csum = sum(data) & 0xFFFFFFFF
        hdr = struct.pack("<6I", cmd, arg0, arg1, len(data), csum, cmd ^ 0xFFFFFFFF)
        self.sock.sendall(hdr + data)

    def _recv_msg(self) -> tuple[int, int, int, bytes]:
        hdr = self._recv_exact(24)
        cmd, arg0, arg1, dlen, csum, magic = struct.unpack("<6I", hdr)
        if magic != (cmd ^ 0xFFFFFFFF):
            raise RuntimeError(f"Corrupt ADB packet magic: cmd=0x{cmd:08x}")
        data = self._recv_exact(dlen) if dlen > 0 else b""
        if (sum(data) & 0xFFFFFFFF) != csum:
            raise RuntimeError("Corrupt ADB payload checksum")
        return cmd, arg0, arg1, data

    def connect(self) -> None:
        self.sock = socket.create_connection((self.host, self.port), timeout=self.timeout)
        self.sock.settimeout(self.timeout)
        self._send_msg(A_CNXN, ADB_VERSION, 4096, b"host::\x00")
        cmd, arg0, arg1, data = self._recv_msg()
        if cmd == A_AUTH and arg0 == ADB_AUTH_TOKEN:
            if not self.adbkey_path.is_file():
                raise RuntimeError("ADB requires RSA AUTH but .adbkey is missing")
            sig = sign_adb_token_pkcs1_sha1(self.adbkey_path, data)
            self._send_msg(A_AUTH, ADB_AUTH_SIGNATURE, 0, sig)
            cmd, arg0, arg1, data = self._recv_msg()
            if cmd == A_AUTH:
                raise RuntimeError("ADB rejected trusted .adbkey (not authorized on head unit)")
        if cmd != A_CNXN:
            raise RuntimeError(f"Unexpected ADB handshake response 0x{cmd:08x}")
        self.maxdata = max(1024, min(arg1 or 4096, 65536))

    def _open_stream(self, destination: str) -> tuple[int, int]:
        local_id = self._next_local_id
        self._next_local_id += 1
        self._send_msg(A_OPEN, local_id, 0, destination.encode("utf-8") + b"\x00")
        while True:
            cmd, arg0, arg1, _ = self._recv_msg()
            if cmd == A_OKAY and arg1 == local_id:
                return local_id, arg0
            if cmd == A_CLSE and arg1 == local_id:
                raise RuntimeError(f"ADB refused stream: {destination}")

    def _write_stream(self, local_id: int, remote_id: int, payload: bytes) -> None:
        off = 0
        while off < len(payload):
            chunk = payload[off : off + self.maxdata]
            self._send_msg(A_WRTE, local_id, remote_id, chunk)
            while True:
                cmd, arg0, arg1, _ = self._recv_msg()
                if cmd == A_OKAY and arg0 == remote_id and arg1 == local_id:
                    break
                if cmd == A_CLSE and arg1 == local_id:
                    raise RuntimeError("ADB closed stream during write")
            off += len(chunk)

    def push_file(self, local_path: Path, remote_path: str, mode: int = 0o100644) -> None:
        local_id, remote_id = self._open_stream("sync:")
        try:
            spec = f"{remote_path},{mode}".encode("utf-8")
            self._write_stream(local_id, remote_id, b"SEND" + struct.pack("<I", len(spec)) + spec)
            with local_path.open("rb") as f:
                while True:
                    chunk = f.read(min(self.maxdata - 8, 4088))
                    if not chunk:
                        break
                    self._write_stream(local_id, remote_id, b"DATA" + struct.pack("<I", len(chunk)) + chunk)
            self._write_stream(local_id, remote_id, b"DONE" + struct.pack("<I", int(time.time())))

            # Read sync OKAY/FAIL status
            status_buf = bytearray()
            while len(status_buf) < 8:
                cmd, arg0, arg1, data = self._recv_msg()
                if cmd == A_WRTE and arg1 == local_id:
                    status_buf.extend(data)
                    self._send_msg(A_OKAY, local_id, remote_id)
                elif cmd == A_CLSE and arg1 == local_id:
                    break
            if not status_buf.startswith(b"OKAY"):
                raise RuntimeError(f"ADB sync push failed: {status_buf!r}")
        finally:
            self._send_msg(A_CLSE, local_id, remote_id)

    def shell(self, command: str, timeout: float = 60.0) -> str:
        assert self.sock is not None
        prev_timeout = self.sock.gettimeout()
        self.sock.settimeout(timeout)
        local_id, remote_id = self._open_stream(f"shell:{command}")
        out = bytearray()
        try:
            while True:
                cmd, arg0, arg1, data = self._recv_msg()
                if cmd == A_WRTE and arg1 == local_id:
                    out.extend(data)
                    self._send_msg(A_OKAY, local_id, remote_id)
                elif cmd == A_CLSE and arg1 == local_id:
                    self._send_msg(A_CLSE, local_id, remote_id)
                    break
        finally:
            self.sock.settimeout(prev_timeout)
        return out.decode("utf-8", errors="replace").strip()


def http_ota_install_and_verify(
    base_url: str,
    token: str,
    pkg_entry: dict[str, Any],
    apk_path: Path,
    prev_last_update: int,
) -> dict[str, Any]:
    pkg = pkg_entry["packageName"]
    expected_vc = int(pkg_entry["versionCode"])
    sha = pkg_entry["sha256"]
    apk_bytes = apk_path.read_bytes()

    qs = urllib.parse.urlencode({"pkg": pkg, "sha256": sha})
    url = f"{base_url}/api/ota/install?{qs}"
    req = urllib.request.Request(
        url,
        data=apk_bytes,
        method="POST",
        headers={
            "Content-Type": "application/vnd.android.package-archive",
            "Content-Length": str(len(apk_bytes)),
            "X-OTA-Token": token,
        },
    )
    try:
        with urllib.request.urlopen(req, timeout=30.0) as resp:
            resp_code = resp.status
            resp_body = json.loads(resp.read().decode("utf-8", errors="replace"))
    except urllib.error.HTTPError as e:
        raw = e.read().decode("utf-8", errors="replace")
        raise RuntimeError(f"HTTP OTA upload failed for {pkg} (HTTP {e.code}): {raw.strip()}")

    if resp_code not in (200, 202):
        raise RuntimeError(f"Unexpected HTTP OTA status {resp_code} for {pkg}: {resp_body}")

    # Poll until pm install finishes and package manager reflects the update
    deadline = time.monotonic() + 60.0
    time.sleep(3.0)
    last_log = ""
    while time.monotonic() < deadline:
        try:
            code, st = http_get_json(f"{base_url}/api/ota/status", timeout=4.0)
            if code == 200 and isinstance(st, dict):
                last_log = str(st.get("last_ota_log", ""))
                busy = bool(st.get("install_in_progress", False))
                inst = st.get("installed", {}).get(pkg, {})
                cur_vc = int(inst.get("versionCode", 0))
                cur_lut = int(inst.get("lastUpdateTime", 0))
                if not busy:
                    if cur_vc == expected_vc and (prev_last_update == 0 or cur_lut >= prev_last_update):
                        if "OTA_DONE" in last_log and "rc=0" in last_log and f"pkg={pkg}" in last_log:
                            return {
                                "packageName": pkg,
                                "versionCode": cur_vc,
                                "versionName": inst.get("versionName", pkg_entry["versionName"]),
                                "transport": "http_8088",
                            }
                        if cur_lut > prev_last_update or cur_vc == expected_vc:
                            return {
                                "packageName": pkg,
                                "versionCode": cur_vc,
                                "versionName": inst.get("versionName", pkg_entry["versionName"]),
                                "transport": "http_8088",
                            }
                    if "OTA_DONE" in last_log and f"pkg={pkg}" in last_log and "rc=0" not in last_log:
                        raise RuntimeError(f"pm install failed on MY16ADA: {last_log}")
        except urllib.error.URLError:
            # Expected briefly (~3-5s) while headunit-diag self-restarts
            pass
        except socket.timeout:
            pass
        time.sleep(2.0)

    raise RuntimeError(f"Timed out verifying OTA install of {pkg} (last_log={last_log!r})")


def bootstrap_headunit_diag_via_adb(
    base_url: str,
    diag_entry: dict[str, Any],
    apk_path: Path,
) -> dict[str, Any]:
    remote_tmp = "/data/local/tmp/ota_bootstrap_headunit_diag.apk"
    with PurePythonAdbClient(HEADUNIT_IP, HEADUNIT_ADB_PORT, ADBKEY_PATH, timeout=10.0) as adb:
        adb.push_file(apk_path, remote_tmp)
        out = adb.shell(f"pm install -r {remote_tmp}; rc=$?; rm -f {remote_tmp}; echo ADB_RC=$rc", timeout=60.0)
    if "Success" not in out or "ADB_RC=0" not in out:
        raise RuntimeError(f"One-time ADB bootstrap of headunit-diag failed: {out}")

    # Wait up to 25s for headunit-diag v2.3.1+ :8088/api/ota/status (ota_api_version >= 2) to come online
    deadline = time.monotonic() + 25.0
    while time.monotonic() < deadline:
        try:
            code, st = http_get_json(f"{base_url}/api/ota/status", timeout=3.0)
            if code == 200 and int(st.get("ota_api_version", 0)) >= 2:
                return {
                    "packageName": HEADUNIT_DIAG_PKG,
                    "versionCode": int(diag_entry["versionCode"]),
                    "versionName": diag_entry["versionName"],
                    "transport": "adb_bootstrap_once",
                }
        except Exception:
            pass
        time.sleep(2.0)

    raise RuntimeError("headunit-diag bootstrapped via ADB, but /api/ota/status (v2) did not come up in 25s")


def should_install(
    pkg_entry: dict[str, Any],
    installed_map: dict[str, dict[str, Any]],
    state_pkgs: dict[str, Any],
) -> tuple[bool, str, int]:
    pkg = pkg_entry["packageName"]
    staged_vc = int(pkg_entry["versionCode"])
    staged_sha = pkg_entry["sha256"]
    cur = installed_map.get(pkg)
    cur_vc = int(cur.get("versionCode", 0)) if cur else 0
    cur_lut = int(cur.get("lastUpdateTime", 0)) if cur else 0
    prev_state = state_pkgs.get(pkg, {})

    if cur_vc == 0:
        return True, "not_installed", 0
    if staged_vc > cur_vc:
        return True, f"upgrade_{cur_vc}_to_{staged_vc}", cur_lut
    if staged_vc == cur_vc:
        prev_sha = prev_state.get("sha256", "")
        prev_vc = int(prev_state.get("versionCode", 0))
        if prev_vc == staged_vc and prev_sha and prev_sha != staged_sha:
            return True, f"same_vc_{staged_vc}_rebuilt_sha", cur_lut
    return False, f"up_to_date_vc_{cur_vc}", cur_lut


def run_sync() -> dict[str, Any]:
    if not MANIFEST_PATH.is_file():
        return {"status": "up_to_date", "message": "No staged manifest.json yet", "installed": [], "skipped": []}

    manifest = load_json_file(MANIFEST_PATH, {})
    packages = sorted(manifest.get("packages", []), key=lambda x: int(x.get("order", 99)))
    if not packages:
        return {"status": "up_to_date", "message": "Manifest contains zero packages", "installed": [], "skipped": []}

    base_url = f"http://{HEADUNIT_IP}:{HEADUNIT_HTTP_PORT}"
    try:
        installed_map = fetch_installed_packages(base_url, timeout=4.0)
    except Exception as e:
        return {"status": "offline", "message": f"MY16ADA unreachable at {base_url}: {e}", "installed": [], "skipped": []}

    state = load_json_file(STATE_PATH, {"packages": {}})
    state_pkgs: dict[str, Any] = state.setdefault("packages", {})

    pending: list[tuple[dict[str, Any], Path, str, int]] = []
    skipped: list[str] = []
    for entry in packages:
        pkg = entry["packageName"]
        apk_path = STAGED_DIR / entry["filename"]
        if not apk_path.is_file():
            return {"status": "error", "message": f"Missing staged APK: {entry['filename']}", "installed": [], "skipped": skipped}
        actual_sha = sha256_file(apk_path)
        if actual_sha != entry["sha256"]:
            return {"status": "error", "message": f"Staged SHA-256 mismatch for {entry['filename']}", "installed": [], "skipped": skipped}

        need, reason, prev_lut = should_install(entry, installed_map, state_pkgs)
        if need:
            pending.append((entry, apk_path, reason, prev_lut))
        else:
            skipped.append(f"{pkg}@{entry['versionName']}")
            state_pkgs[pkg] = {
                "versionCode": int(entry["versionCode"]),
                "versionName": entry["versionName"],
                "sha256": entry["sha256"],
                "verifiedAtUtc": utc_now_iso(),
            }

    if not pending:
        save_json_atomic(STATE_PATH, state)
        return {
            "status": "up_to_date",
            "message": "All MY16ADA APKs already up to date",
            "installed": [],
            "skipped": skipped,
            "xposed_reboot_needed": False,
        }

    # Check if MY16ADA already has fixed /api/ota/status (headunit-diag >= v2.3.1, ota_api_version >= 2)
    ota_http_ready = False
    try:
        code, st = http_get_json(f"{base_url}/api/ota/status", timeout=4.0)
        ota_http_ready = (code == 200 and isinstance(st, dict) and int(st.get("ota_api_version", 0)) >= 2)
    except Exception:
        ota_http_ready = False

    installed_results: list[dict[str, Any]] = []
    xposed_reboot_needed = False

    # If pre-OTA headunit-diag is still installed, bootstrap headunit-diag ONCE via ADB :5555
    if not ota_http_ready:
        diag_item = next((p for p in pending if p[0]["packageName"] == HEADUNIT_DIAG_PKG), None)
        if diag_item is None:
            diag_manifest = next((e for e in packages if e["packageName"] == HEADUNIT_DIAG_PKG), None)
            if diag_manifest is not None:
                diag_item = (diag_manifest, STAGED_DIR / diag_manifest["filename"], "bootstrap_ota_api", 0)
        if diag_item is None:
            return {
                "status": "error",
                "message": "MY16ADA lacks /api/ota/status and no headunit-diag APK is staged to bootstrap",
                "installed": [],
                "skipped": skipped,
            }
        try:
            boot_res = bootstrap_headunit_diag_via_adb(base_url, diag_item[0], diag_item[1])
            installed_results.append(boot_res)
            state_pkgs[HEADUNIT_DIAG_PKG] = {
                "versionCode": int(diag_item[0]["versionCode"]),
                "versionName": diag_item[0]["versionName"],
                "sha256": diag_item[0]["sha256"],
                "verifiedAtUtc": utc_now_iso(),
            }
            save_json_atomic(STATE_PATH, state)
            pending = [p for p in pending if p[0]["packageName"] != HEADUNIT_DIAG_PKG]
            ota_http_ready = True
        except Exception as e:
            return {
                "status": "error",
                "message": f"Pre-OTA bootstrap via ADB :5555 failed: {e}",
                "installed": [],
                "skipped": skipped,
            }

    token = TOKEN_PATH.read_text(encoding="utf-8").strip() if TOKEN_PATH.is_file() else ""
    if pending and len(token) < 16:
        return {
            "status": "error",
            "message": "Missing .ota_token on Home Assistant — re-run publish_my16ada_ota.sh on workstation",
            "installed": installed_results,
            "skipped": skipped,
        }

    for entry, apk_path, _reason, prev_lut in pending:
        try:
            res = http_ota_install_and_verify(base_url, token, entry, apk_path, prev_lut)
            installed_results.append(res)
            if entry.get("xposedRebootNeeded"):
                xposed_reboot_needed = True
            state_pkgs[entry["packageName"]] = {
                "versionCode": int(entry["versionCode"]),
                "versionName": entry["versionName"],
                "sha256": entry["sha256"],
                "verifiedAtUtc": utc_now_iso(),
            }
            save_json_atomic(STATE_PATH, state)
        except Exception as e:
            return {
                "status": "error",
                "message": f"Failed installing {entry['packageName']}: {e}",
                "installed": installed_results,
                "skipped": skipped,
                "xposed_reboot_needed": xposed_reboot_needed,
            }

    summary_list = [f"{r['packageName']} v{r['versionName']} (vc={r['versionCode']})" for r in installed_results]
    msg = "Installed: " + ", ".join(summary_list)
    if xposed_reboot_needed:
        msg += " — Xposed hooks reload on next ignition/reboot."
    return {
        "status": "updated",
        "message": msg,
        "installed": installed_results,
        "skipped": skipped,
        "xposed_reboot_needed": xposed_reboot_needed,
        "timestamp_utc": utc_now_iso(),
    }


def main() -> int:
    if len(sys.argv) >= 2 and sys.argv[1] == "--probe":
        online = probe_online(timeout=1.5)
        if not online and STATE_PATH.is_file():
            state = load_json_file(STATE_PATH, {"packages": {}})
            if "last_error" in state:
                state.pop("last_error", None)
                try:
                    save_json_atomic(STATE_PATH, state)
                except Exception:
                    pass
        print("ON" if online else "OFF")
        return 0

    BASE_DIR.mkdir(parents=True, exist_ok=True)
    with LOCK_PATH.open("w", encoding="utf-8") as lock_f:
        try:
            fcntl.flock(lock_f.fileno(), fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            print(json.dumps({"status": "busy", "message": "OTA sync already running"}))
            return 0
        try:
            result = run_sync()
        except Exception as e:
            result = {"status": "error", "message": f"Unhandled OTA sync error: {e}"}

        # Deduplicate repeated identical errors within 30 minutes to avoid phone alert spam
        if result.get("status") == "error":
            state = load_json_file(STATE_PATH, {"packages": {}})
            now_ts = int(time.time())
            last_err = state.get("last_error", {})
            if (
                last_err.get("message") == result.get("message")
                and (now_ts - int(last_err.get("ts", 0))) < 1800
            ):
                result["status"] = "error_suppressed"
            else:
                state["last_error"] = {"message": result.get("message", ""), "ts": now_ts}
                save_json_atomic(STATE_PATH, state)
        elif result.get("status") in ("updated", "up_to_date"):
            state = load_json_file(STATE_PATH, {"packages": {}})
            if "last_error" in state:
                state.pop("last_error", None)
                save_json_atomic(STATE_PATH, state)

        print(json.dumps(result))
        return 0


if __name__ == "__main__":
    sys.exit(main())
