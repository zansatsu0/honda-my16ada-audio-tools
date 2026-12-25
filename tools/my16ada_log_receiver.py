#!/usr/bin/env python3
"""Authenticated LAN HTTP ingest receiver for MY16ADA head-unit log bundles.

Receives compressed .zip / .tar.gz log bundles pushed by the MY16ADA Companion
phone app (or drained from a Home Assistant fallback dropbox), deduplicates by
SHA-256, unpacks the newest bundle safely into <dest_dir>/latest/, advertises
`_my16ada-log._tcp` over Avahi mDNS when available, and enforces a bounded FIFO
ring buffer on <dest_dir>/bundles/.
"""

from __future__ import annotations

import argparse
import hashlib
import hmac
import json
import os
import re
import shutil
import signal
import sys
import tempfile
import threading
import time
import zipfile
from datetime import datetime, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Any

SAFE_NAME_RE = re.compile(r"[^A-Za-z0-9._-]+")
MAX_UNPACK_BYTES = 16 * 1024 * 1024
ALLOWED_EXTS = (".log", ".json", ".jsonl", ".txt")


def utc_iso_now() -> str:
    return datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")


def utc_stamp_now() -> str:
    return datetime.now(timezone.utc).strftime("%Y%m%d_%H%M%S")


class LogStore:
    def __init__(
        self,
        dest_dir: Path,
        token_file: Path,
        max_bundle_bytes: int,
        max_store_bytes: int,
    ) -> None:
        self.dest_dir = dest_dir
        self.bundles_dir = dest_dir / "bundles"
        self.latest_dir = dest_dir / "latest"
        self.index_file = dest_dir / "index.json"
        self.token_file = token_file
        self.max_bundle_bytes = max_bundle_bytes
        self.max_store_bytes = max_store_bytes
        self.lock = threading.Lock()
        self.bundles_dir.mkdir(parents=True, exist_ok=True)
        self.latest_dir.mkdir(parents=True, exist_ok=True)
        self.index: dict[str, dict[str, Any]] = self._load_index()

    def _load_index(self) -> dict[str, dict[str, Any]]:
        if not self.index_file.is_file():
            return {}
        try:
            raw = json.loads(self.index_file.read_text(encoding="utf-8"))
            if isinstance(raw, dict):
                cleaned: dict[str, dict[str, Any]] = {}
                for sha, meta in raw.items():
                    if not isinstance(meta, dict):
                        continue
                    fname = str(meta.get("filename", ""))
                    if fname and (self.bundles_dir / fname).is_file():
                        cleaned[sha] = meta
                return cleaned
        except Exception as exc:
            print(f"[my16ada-log-receiver] index load warning: {exc}", file=sys.stderr, flush=True)
        return {}

    def _save_index_locked(self) -> None:
        tmp = self.dest_dir / ".index.json.tmp"
        tmp.write_text(json.dumps(self.index, indent=2, sort_keys=True), encoding="utf-8")
        os.replace(tmp, self.index_file)

    def verify_bearer(self, auth_header: str | None) -> bool:
        if not auth_header or not auth_header.startswith("Bearer "):
            return False
        supplied = auth_header[7:].strip()
        if not supplied:
            return False
        try:
            expected = self.token_file.read_text(encoding="utf-8").strip()
        except OSError:
            return False
        if not expected:
            return False
        return hmac.compare_digest(supplied, expected)

    def stats(self) -> dict[str, Any]:
        with self.lock:
            total = sum(int(m.get("bytes", 0)) for m in self.index.values())
            return {
                "ok": True,
                "service": "my16ada-log-receiver",
                "bundles": len(self.index),
                "total_bytes": total,
                "max_store_bytes": self.max_store_bytes,
                "dest_dir": str(self.dest_dir),
            }

    def list_bundles(self) -> list[dict[str, Any]]:
        with self.lock:
            items = list(self.index.values())
        items.sort(key=lambda x: str(x.get("received_at_utc", "")), reverse=True)
        return items

    def _sanitize_name(self, raw_name: str | None, sha256: str) -> str:
        if raw_name:
            base = os.path.basename(raw_name.strip())
            clean = SAFE_NAME_RE.sub("_", base).lstrip(".")
            if clean and (clean.endswith(".zip") or clean.endswith(".tar.gz")) and len(clean) <= 128:
                return clean
        return f"my16ada_{utc_stamp_now()}_{sha256[:12]}.zip"

    def _unpack_latest_zip(self, zip_path: Path) -> list[str]:
        unpacked: list[str] = []
        if not zip_path.name.endswith(".zip") or not zipfile.is_zipfile(zip_path):
            return unpacked
        stage_dir = Path(tempfile.mkdtemp(prefix=".latest_stage_", dir=str(self.dest_dir)))
        try:
            total_unpacked = 0
            with zipfile.ZipFile(zip_path, "r") as zf:
                for info in zf.infolist():
                    if info.is_dir():
                        continue
                    base = os.path.basename(info.filename)
                    if not base or not base.lower().endswith(ALLOWED_EXTS):
                        continue
                    safe_base = SAFE_NAME_RE.sub("_", base).lstrip(".")
                    if not safe_base:
                        continue
                    if info.file_size > MAX_UNPACK_BYTES or (total_unpacked + info.file_size) > MAX_UNPACK_BYTES:
                        continue
                    data = zf.read(info)
                    total_unpacked += len(data)
                    if total_unpacked > MAX_UNPACK_BYTES:
                        break
                    (stage_dir / safe_base).write_bytes(data)
                    unpacked.append(safe_base)
            # Atomic directory swap (best-effort rollback safety)
            old_dir = self.dest_dir / ".latest_old"
            if old_dir.exists():
                shutil.rmtree(old_dir, ignore_errors=True)
            if self.latest_dir.exists():
                os.replace(self.latest_dir, old_dir)
            os.replace(stage_dir, self.latest_dir)
            shutil.rmtree(old_dir, ignore_errors=True)
            return unpacked
        except Exception as exc:
            print(f"[my16ada-log-receiver] unpack warning: {exc}", file=sys.stderr, flush=True)
            shutil.rmtree(stage_dir, ignore_errors=True)
            return []

    def _prune_fifo_locked(self) -> int:
        pruned = 0
        total = sum(int(m.get("bytes", 0)) for m in self.index.values())
        if total <= self.max_store_bytes:
            return 0
        ordered = sorted(
            self.index.items(),
            key=lambda kv: (float(kv[1].get("received_epoch", 0.0)), str(kv[1].get("filename", ""))),
        )
        for sha, meta in ordered:
            if total <= self.max_store_bytes or len(self.index) <= 1:
                break
            fname = str(meta.get("filename", ""))
            fpath = self.bundles_dir / fname
            sz = int(meta.get("bytes", 0))
            try:
                if fpath.is_file():
                    fpath.unlink()
            except OSError:
                pass
            del self.index[sha]
            total -= sz
            pruned += 1
        return pruned

    def ingest_bundle(self, body: bytes, raw_name: str | None, source_ip: str) -> tuple[int, dict[str, Any]]:
        sha256 = hashlib.sha256(body).hexdigest()
        with self.lock:
            existing = self.index.get(sha256)
            if existing is not None:
                ef = self.bundles_dir / str(existing.get("filename", ""))
                if ef.is_file():
                    return 200, {
                        "ok": True,
                        "duplicate": True,
                        "sha256": sha256,
                        "filename": existing["filename"],
                        "bytes": existing["bytes"],
                    }

            fname = self._sanitize_name(raw_name, sha256)
            dest = self.bundles_dir / fname
            if dest.exists():
                stem = fname[:-7] if fname.endswith(".tar.gz") else fname[:-4]
                ext = ".tar.gz" if fname.endswith(".tar.gz") else ".zip"
                fname = f"{stem}_{sha256[:8]}{ext}"
                dest = self.bundles_dir / fname

            fd, tmp_path = tempfile.mkstemp(prefix=".bundle_", dir=str(self.bundles_dir))
            try:
                with os.fdopen(fd, "wb") as f:
                    f.write(body)
                    f.flush()
                    os.fsync(f.fileno())
                os.replace(tmp_path, dest)
            except Exception:
                try:
                    os.unlink(tmp_path)
                except OSError:
                    pass
                raise

            unpacked = self._unpack_latest_zip(dest)
            now_iso = utc_iso_now()
            self.index[sha256] = {
                "sha256": sha256,
                "filename": fname,
                "bytes": len(body),
                "received_at_utc": now_iso,
                "received_epoch": time.time(),
                "source_ip": source_ip,
                "unpacked_files": unpacked,
            }
            pruned = self._prune_fifo_locked()
            self._save_index_locked()

        print(
            f"[my16ada-log-receiver] Stored {fname} ({len(body)} B, sha={sha256[:12]}, "
            f"unpacked={len(unpacked)}, pruned={pruned}, from={source_ip})",
            file=sys.stderr,
            flush=True,
        )
        return 201, {
            "ok": True,
            "duplicate": False,
            "sha256": sha256,
            "filename": fname,
            "bytes": len(body),
            "unpacked_files": unpacked,
            "pruned": pruned,
        }


def make_handler(store: LogStore) -> type[BaseHTTPRequestHandler]:
    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def log_message(self, format: str, *args: Any) -> None:
            return

        def _send_json(self, status: int, payload: Any) -> None:
            raw = json.dumps(payload).encode("utf-8")
            self.send_response(status)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(raw)))
            self.send_header("Cache-Control", "no-store")
            self.send_header("Connection", "close")
            self.end_headers()
            self.wfile.write(raw)

        def do_GET(self) -> None:
            path = self.path.split("?", 1)[0]
            if path == "/health":
                self._send_json(200, store.stats())
                return
            if path == "/api/v1/my16ada-logs/list":
                if not store.verify_bearer(self.headers.get("Authorization")):
                    self._send_json(401, {"ok": False, "error": "unauthorized"})
                    return
                self._send_json(200, {"ok": True, "bundles": store.list_bundles()})
                return
            self._send_json(404, {"ok": False, "error": "not_found"})

        def do_POST(self) -> None:
            path = self.path.split("?", 1)[0]
            if path != "/api/v1/my16ada-logs/upload":
                self._send_json(404, {"ok": False, "error": "not_found"})
                return
            if not store.verify_bearer(self.headers.get("Authorization")):
                self._send_json(401, {"ok": False, "error": "unauthorized"})
                return

            cl_raw = self.headers.get("Content-Length")
            try:
                content_len = int(cl_raw) if cl_raw is not None else -1
            except ValueError:
                content_len = -1
            if content_len <= 0:
                self._send_json(400, {"ok": False, "error": "invalid_content_length"})
                return
            if content_len > store.max_bundle_bytes:
                self._send_json(413, {"ok": False, "error": "payload_too_large", "max_bytes": store.max_bundle_bytes})
                return

            body = self.rfile.read(content_len)
            if len(body) != content_len:
                self._send_json(400, {"ok": False, "error": "truncated_body"})
                return

            try:
                status, res = store.ingest_bundle(
                    body=body,
                    raw_name=self.headers.get("X-Bundle-Name"),
                    source_ip=self.client_address[0] if self.client_address else "",
                )
                self._send_json(status, res)
            except Exception as exc:
                print(f"[my16ada-log-receiver] ingest error: {exc}", file=sys.stderr, flush=True)
                self._send_json(500, {"ok": False, "error": "internal_error"})

    return Handler


def register_avahi_service(port: int) -> Any:
    """Advertise _my16ada-log._tcp over local Avahi D-Bus (best-effort, zero root)."""
    try:
        import dbus  # type: ignore

        bus = dbus.SystemBus()
        server = dbus.Interface(
            bus.get_object("org.freedesktop.Avahi", "/"),
            "org.freedesktop.Avahi.Server",
        )
        group_path = server.EntryGroupNew()
        group = dbus.Interface(
            bus.get_object("org.freedesktop.Avahi", group_path),
            "org.freedesktop.Avahi.EntryGroup",
        )
        hostname = os.uname().nodename
        group.AddService(
            dbus.Int32(-1),          # AVAHI_IF_UNSPEC
            dbus.Int32(0),           # AVAHI_PROTO_INET (IPv4)
            dbus.UInt32(0),          # flags
            f"my16ada-log-{hostname}",
            "_my16ada-log._tcp",
            "",                      # default domain (.local)
            "",                      # default host
            dbus.UInt16(port),
            dbus.Array([], signature="ay"),
        )
        group.Commit()
        print(
            f"[my16ada-log-receiver] Advertised mDNS _my16ada-log._tcp on port {port} via Avahi D-Bus",
            file=sys.stderr,
            flush=True,
        )
        return (bus, group)
    except Exception as exc:
        print(f"[my16ada-log-receiver] Avahi mDNS advertise skipped: {exc}", file=sys.stderr, flush=True)
        return None


def main() -> int:
    default_dest = str(Path.home() / ".local" / "share" / "my16ada-logs")
    default_token = str(Path.home() / ".config" / "my16ada-log-relay" / "relay.token")

    parser = argparse.ArgumentParser(description="MY16ADA LAN log bundle ingest receiver")
    parser.add_argument("--host", default="0.0.0.0")
    parser.add_argument("--port", type=int, default=8766)
    parser.add_argument("--dest-dir", default=default_dest)
    parser.add_argument("--token-file", default=default_token)
    parser.add_argument("--max-bundle-bytes", type=int, default=4 * 1024 * 1024)
    parser.add_argument("--max-store-bytes", type=int, default=64 * 1024 * 1024)
    args = parser.parse_args()

    store = LogStore(
        dest_dir=Path(args.dest_dir),
        token_file=Path(args.token_file),
        max_bundle_bytes=args.max_bundle_bytes,
        max_store_bytes=args.max_store_bytes,
    )
    httpd = ThreadingHTTPServer((args.host, args.port), make_handler(store))
    httpd.daemon_threads = True
    avahi_handle = register_avahi_service(args.port)

    def _shutdown(_signum: int, _frame: Any) -> None:
        threading.Thread(target=httpd.shutdown, daemon=True).start()

    signal.signal(signal.SIGINT, _shutdown)
    signal.signal(signal.SIGTERM, _shutdown)

    print(
        f"[my16ada-log-receiver] Listening on http://{args.host}:{args.port} "
        f"(dest={args.dest_dir}, max_bundle={args.max_bundle_bytes}, max_store={args.max_store_bytes})",
        file=sys.stderr,
        flush=True,
    )
    try:
        httpd.serve_forever()
    finally:
        httpd.server_close()
        if avahi_handle is not None:
            try:
                avahi_handle[1].Reset()
            except Exception:
                pass
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
