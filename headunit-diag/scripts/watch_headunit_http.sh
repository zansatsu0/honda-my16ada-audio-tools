#!/usr/bin/env bash
set -euo pipefail

# Live zero-ADB HTTP monitor for Honda MY16ADA (headunit-diag v2.1.0+ on :8088).
# Runs the event/socket loop directly in Python 3 so SIGINT (Ctrl+C), SIGTERM,
# and 'q' interrupt even in-flight offline TCP connects immediately (<50 ms)
# and cleanly restore TTY state.

usage() {
    cat >&2 <<'EOF'
Usage: watch_headunit_http.sh [options]

Options:
  --host IP          Head-unit IPv4 address (default: $MY16ADA_IP or 192.168.49.1)
  --port PORT        Diag HTTP port (default: 8088)
  --interval SEC     Refresh interval in seconds (default: 2)
  --lines N          Number of timeline/logcat lines to display (default: 8)
  --probe            Trigger /run-probe once at startup to refresh live state
  --once             Render one snapshot to stdout and exit
  -h, --help         Show this help message
EOF
}

main() {
    local host="${MY16ADA_IP:-192.168.49.1}"
    local port="8088"
    local interval="2"
    local tail_lines="8"
    local run_probe="0"
    local once="0"

    while (( $# > 0 )); do
        case "$1" in
            --host)
                host="${2:?missing value for --host}"
                shift 2
                ;;
            --port)
                port="${2:?missing value for --port}"
                shift 2
                ;;
            --interval)
                interval="${2:?missing value for --interval}"
                shift 2
                ;;
            --lines)
                tail_lines="${2:?missing value for --lines}"
                shift 2
                ;;
            --probe)
                run_probe="1"
                shift
                ;;
            --once)
                once="1"
                shift
                ;;
            -h|--help)
                usage
                return 0
                ;;
            *)
                printf 'Unknown option: %s\n' "$1" >&2
                usage
                return 2
                ;;
        esac
    done

    exec python3 - "${host}" "${port}" "${interval}" "${tail_lines}" "${run_probe}" "${once}" <<'PY'
import atexit
import json
import select
import signal
import sys
import termios
import time
import tty
import urllib.request

host, port, interval_s, tail_s, probe_s, once_s = sys.argv[1:7]
base_url = f"http://{host}:{port}"
interval = max(0.5, float(interval_s))
tail_lines = max(1, int(tail_s))
run_probe = probe_s == "1"
once = once_s == "1"

def _sigterm_handler(_signum, _frame):
    raise KeyboardInterrupt

signal.signal(signal.SIGTERM, _sigterm_handler)

orig_tty = None
if not once and sys.stdin.isatty():
    try:
        fd = sys.stdin.fileno()
        orig_tty = termios.tcgetattr(fd)
        def _restore_tty():
            try:
                termios.tcsetattr(fd, termios.TCSADRAIN, orig_tty)
            except Exception:
                pass
        atexit.register(_restore_tty)
        tty.setcbreak(fd)
    except Exception:
        orig_tty = None

def fetch_text(path: str, timeout: float = 1.5) -> str:
    with urllib.request.urlopen(f"{base_url}{path}", timeout=timeout) as resp:
        return resp.read().decode("utf-8", errors="replace")

def build_frame() -> str:
    now_str = time.strftime("%Y-%m-%d %H:%M:%S")
    try:
        raw = fetch_text("/latest.json", timeout=1.5)
    except (OSError, ValueError):
        return f"[{now_str}] OFFLINE — waiting for {base_url}/latest.json ... (press q or Ctrl+C to quit)"

    try:
        j = json.loads(raw)
    except Exception as exc:
        return f"[{now_str}] Invalid JSON from {base_url}/latest.json: {exc}"

    try:
        timeline_txt = fetch_text(f"/api/timeline?tail={tail_lines}", timeout=1.5).strip()
    except Exception:
        timeline_txt = ""
    try:
        logcat_txt = fetch_text("/logcat.txt", timeout=1.5).strip()
    except Exception:
        logcat_txt = ""

    up_s = int(j.get("uptime_ms", 0)) // 1000
    up_m, up_rem = divmod(up_s, 60)
    up_h, up_m = divmod(up_m, 60)

    wlan = j.get("wlan0", {})
    ap0 = j.get("ap0_5ghz", {})
    waa = j.get("waa_service", {})
    hook = j.get("aa_hook", {})
    bt = j.get("bluetooth", {})
    amp = j.get("avap_amp", {})
    aud = j.get("audio_manager", {})
    v4a = j.get("viper4android", {})

    rx_mb = float(waa.get("rx_bytes", 0)) / (1024.0 * 1024.0)
    tx_mb = float(waa.get("tx_bytes", 0)) / (1024.0 * 1024.0)

    out = [
        f"=== MY16ADA Live HTTP Monitor ({base_url}) @ {now_str} [q / Ctrl+C to quit] ===",
        f"Uptime : {up_h:02d}:{up_m:02d}:{up_rem:02d} ({up_s}s) | Probe: {j.get('last_probe_reason', '?')} @ {j.get('timestamp_iso', '?')} | LP0: {j.get('lp0_suspended', False)}",
        f"wlan0  : {wlan.get('wpa_state', '?')} | SSID={wlan.get('ssid', '?')} | IP={wlan.get('ip', '?')} | scan_suppressed={wlan.get('scan_suppressed', False)}",
        f"5G ap0 : up={ap0.get('ap0_up', False)} | SSID={ap0.get('ssid', '?')} Ch={ap0.get('channel', '?')} | hostapd={ap0.get('hostapd_alive', False)}(pid={ap0.get('hostapd_pid', 0)}) dnsmasq={ap0.get('dnsmasq_alive', False)} | clients={ap0.get('leased_clients_count', 0)}",
        f"WAA Brg: state={waa.get('svc_state', '?')} | :5288_listen={waa.get('tcp_5288_listening', False)} est={waa.get('tcp_5288_established', False)} | peer={waa.get('active_peer', '') or '-'} | RX={rx_mb:.2f}MB TX={tx_mb:.2f}MB",
        f"AA Hook: alive={hook.get('hook_alive', False)} | wireless={hook.get('wireless_active', False)} | aa_state={hook.get('aa_state', '?')} | msg={hook.get('hook_msg', '') or '-'}",
        f"BT/WPP : enabled={bt.get('adapter_enabled', False)} | WPP_4de17a00={bt.get('wpp_4de17a00_detected', False)} | HFP={bt.get('hfp_headset_state', '?')} | A2DP={bt.get('a2dp_state', '?')} | {bt.get('waa_bt_status', '')}",
        f"RS-485 : src={amp.get('current_source_name', '?')} | vol={amp.get('volume', '?')}/40 (mute={amp.get('mute', False)}) | mic={amp.get('ceiling_mic_state', '?')} | music_active={aud.get('music_active', False)} | V4A={v4a.get('enabled', False)}",
        "\n--- Recent Timeline (/api/timeline) ---",
    ]
    if timeline_txt:
        for line in timeline_txt.splitlines()[-tail_lines:]:
            try:
                ev = json.loads(line)
                data = ev.get("data", {})
                summary = ", ".join(f"{k}={v}" for k, v in list(data.items())[:6]) if isinstance(data, dict) else str(data)
                out.append(f"  {ev.get('ts_iso', '?')} [{ev.get('event', '?')}] {summary}")
            except Exception:
                out.append(f"  {line}")
    else:
        out.append("  (no timeline entries)")

    out.append("\n--- Recent Project Logcat (/logcat.txt) ---")
    if logcat_txt:
        for line in logcat_txt.splitlines()[-tail_lines:]:
            out.append(f"  {line}")
    else:
        out.append("  (no focused logcat lines yet)")
    return "\n".join(out)

try:
    if run_probe:
        sys.stderr.write(f"Triggering active readiness probe on {base_url}/run-probe ...\n")
        try:
            fetch_text("/run-probe", timeout=5.0)
        except Exception:
            pass

    if once:
        print(build_frame(), flush=True)
        sys.exit(0)

    while True:
        frame = build_frame()
        sys.stdout.write("\033[H\033[2J" + frame + "\n")
        sys.stdout.flush()
        deadline = time.monotonic() + interval
        while time.monotonic() < deadline:
            rem = max(0.0, min(0.15, deadline - time.monotonic()))
            if orig_tty is not None:
                rlist, _, _ = select.select([sys.stdin], [], [], rem)
                if rlist:
                    ch = sys.stdin.read(1)
                    if ch in ("q", "Q", "\x03", "\x04"):
                        raise KeyboardInterrupt
            else:
                time.sleep(rem)
except KeyboardInterrupt:
    sys.stdout.write("\nStopped.\n")
    sys.stdout.flush()
    sys.exit(0)
PY
}

main "$@"
