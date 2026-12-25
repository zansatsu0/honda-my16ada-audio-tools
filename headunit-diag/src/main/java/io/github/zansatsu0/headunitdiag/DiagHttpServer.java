package io.github.zansatsu0.headunitdiag;

import android.content.Context;
import android.os.Build;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Lightweight zero-dependency HTTP server on :8088 for single-curl head-unit diagnostics.
 *
 * Endpoints:
 *   GET /               -> Interactive HTML console
 *   GET /latest.json    -> Consolidated live state (/sdcard/waa-diag/latest_status.json)
 *   GET /order.json     -> Order-of-operations report (/sdcard/waa-diag/order_of_operations.json)
 *   GET /timeline.jsonl -> Rolling project timeline (/sdcard/waa-diag/timeline.jsonl, tail 256 KB)
 *   GET /logcat.txt     -> Project-scoped focused logcat (/sdcard/waa-diag/focused_logcat.log)
 *   GET /run-probe      -> Triggers safe active readiness probe and returns updated order.json
 *   GET /snapshot       -> Live AudioManager + audio_flinger snapshot
 *   GET /report         -> Cached full audio/BT/ap0 text report
 *   GET /refresh        -> Re-captures full audio/BT/ap0 report and saves to disk
 *   GET /download           -> Downloads full text report as attachment
 *   GET /api/help           -> JSON API reference
 *   GET /api/forensics      -> Single-call crash/reboot/package/dropbox/tombstone JSON analyzer
 *   GET /api/logcat         -> Pure-Java tail/grep/exclude logcat (zero -t flag)
 *   GET /api/session-logcat -> Rolling non-TelemaApp session_logcat.log query
 *   GET /api/kmsg           -> Full /proc/last_kmsg or dmesg query
 *   GET /api/dropbox        -> Newest-first /data/system/dropbox listing
 *   GET /api/dropbox/read   -> Auto-gunzipped dropbox reader + text query
 *   GET /api/tombstones     -> Parsed /data/tombstones JSON summary
 *   GET /api/tombstones/read-> Specific tombstone text reader + query
 *   GET /api/dumpsys        -> Whitelisted dumpsys query (incl. bt_all for Android 4.2.2)
 *   GET /api/proc           -> Whitelisted /proc/<name> reader + query
 *   GET /api/ps             -> Pure-Java /proc/[0-9]* + optional thread/wchan scanner
 *   GET /api/props          -> Filtered getprop query
 *   GET /api/packages       -> Pure-Java PackageManager JSON report
 *   GET /api/xposed-log     -> Xposed Installer error.log query
 *   GET /api/waa-files      -> Whitelisted WAA files reader (wpa_passphrase redacted)
 *   GET /api/timeline       -> Rolling timeline.jsonl query (optional cycle filter)
 */
public final class DiagHttpServer {
    public static final int PORT = 8088;

    private final Context appContext;
    private final DiagStorage storage;
    private final OrderOfOperationsProfiler profiler;
    private volatile boolean running = false;
    private volatile boolean hasRoot = false;
    private volatile String cachedReport = "";
    private volatile ServerSocket serverSocket;
    private ExecutorService pool;

    public DiagHttpServer(Context context) {
        this(context, new DiagStorage(context), null);
    }

    public DiagHttpServer(Context context, DiagStorage storage, OrderOfOperationsProfiler profiler) {
        this.appContext = context.getApplicationContext();
        this.storage = storage != null ? storage : new DiagStorage(this.appContext);
        this.profiler = profiler;
    }

    public void setHasRoot(boolean hasRoot) {
        this.hasRoot = hasRoot;
    }

    public void setCachedReport(String report) {
        this.cachedReport = report == null ? "" : report;
    }

    public boolean isRunning() {
        return running && serverSocket != null && !serverSocket.isClosed();
    }

    public synchronized void start() throws Exception {
        if (isRunning()) return;
        ServerSocket ss = new ServerSocket();
        ss.setReuseAddress(true);
        ss.bind(new InetSocketAddress(PORT));
        serverSocket = ss;
        running = true;
        pool = Executors.newCachedThreadPool();
        final ServerSocket bound = ss;
        pool.execute(new Runnable() {
            @Override
            public void run() {
                while (running && !bound.isClosed()) {
                    try {
                        final Socket client = bound.accept();
                        ExecutorService p = pool;
                        if (p != null && !p.isShutdown()) {
                            p.execute(new Runnable() {
                                @Override
                                public void run() {
                                    handleClient(client);
                                }
                            });
                        } else {
                            try { client.close(); } catch (Exception ignored) {}
                        }
                    } catch (Exception ignored) {
                        if (!running) break;
                    }
                }
            }
        });
    }

    public synchronized void stop() {
        running = false;
        ServerSocket ss = serverSocket;
        serverSocket = null;
        if (ss != null) {
            try { ss.close(); } catch (Exception ignored) {}
        }
        if (pool != null) {
            pool.shutdownNow();
            pool = null;
        }
    }

    private void handleClient(Socket socket) {
        try {
            socket.setSoTimeout(30_000);
            BufferedInputStream in = new BufferedInputStream(socket.getInputStream(), 16384);
            String requestLine = readHttpLine(in);
            if (requestLine == null) return;

            String method = "GET";
            String rawTarget = "/";
            String[] parts = requestLine.split(" ");
            if (parts.length >= 2) {
                method = parts[0].toUpperCase(Locale.US);
                rawTarget = parts[1];
            }
            String path = rawTarget;
            String query = "";
            int q = rawTarget.indexOf('?');
            if (q >= 0) {
                path = rawTarget.substring(0, q);
                query = rawTarget.substring(q + 1);
            }

            // Read HTTP headers byte-accurately so binary POST bodies remain intact
            Map<String, String> headers = new HashMap<String, String>();
            String line;
            while ((line = readHttpLine(in)) != null && !line.isEmpty()) {
                int colon = line.indexOf(':');
                if (colon > 0) {
                    String k = line.substring(0, colon).trim().toLowerCase(Locale.US);
                    String v = line.substring(colon + 1).trim();
                    headers.put(k, v);
                }
            }

            OutputStream out = socket.getOutputStream();
            if ("POST".equals(method) && "/api/ota/install".equals(path)) {
                boolean rootNow = resolveRootStatus();
                Map<String, String> qMap = DiagInspector.parseQuery(query);
                long contentLen = parseContentLength(headers.get("content-length"));
                String token = headers.get("x-ota-token");
                DiagInspector.ApiResponse apiResp = OtaInstaller.handleInstall(
                        appContext, qMap, token, contentLen, in, rootNow);
                sendResponse(out, apiResp.status, apiResp.contentType, null, apiResp.body);
            } else if (path.startsWith("/api/")) {
                boolean rootNow = resolveRootStatus();
                Map<String, String> qMap = DiagInspector.parseQuery(query);
                DiagInspector.ApiResponse apiResp = dispatchApi(path, qMap, rootNow);
                sendResponse(out, apiResp.status, apiResp.contentType, null, apiResp.body);
            } else if ("/".equals(path)) {
                sendResponse(out, "200 OK", "text/html; charset=utf-8", null, buildIndexHtml());
            } else if ("/latest.json".equals(path)) {
                String json = storage.readTextArtifact(DiagContract.FILE_LATEST_STATUS, 256 * 1024);
                if (json.isEmpty() && profiler != null) {
                    json = profiler.getCachedStatusJson();
                }
                if (json.isEmpty()) json = "{}";
                sendResponse(out, "200 OK", "application/json; charset=utf-8", null, json);
            } else if ("/order.json".equals(path)) {
                String json = storage.readTextArtifact(DiagContract.FILE_ORDER_REPORT, 256 * 1024);
                if (json.isEmpty() && profiler != null) {
                    json = profiler.getCachedOrderJson();
                }
                if (json.isEmpty()) json = "{}";
                sendResponse(out, "200 OK", "application/json; charset=utf-8", null, json);
            } else if ("/timeline.jsonl".equals(path)) {
                String data = storage.readTextArtifact(DiagContract.FILE_TIMELINE, 256 * 1024);
                sendResponse(out, "200 OK", "application/x-ndjson; charset=utf-8", null, data);
            } else if ("/logcat.txt".equals(path)) {
                String data = storage.readTextArtifact(DiagContract.FILE_FOCUSED_LOGCAT, 128 * 1024);
                if (data.isEmpty()) {
                    data = DiagCollector.captureFocusedLogcat(hasRoot, 250);
                }
                sendResponse(out, "200 OK", "text/plain; charset=utf-8", null, data);
            } else if ("/run-probe".equals(path)) {
                boolean micTest = query.contains("mic=1") || query.contains("mic=true");
                String result;
                if (profiler != null) {
                    result = profiler.runActiveProbe("http:/run-probe", micTest);
                    hasRoot = profiler.hasRoot();
                } else {
                    OrderOfOperationsProfiler tmp = new OrderOfOperationsProfiler(appContext, storage);
                    result = tmp.runActiveProbe("http:/run-probe", micTest);
                }
                sendResponse(out, "200 OK", "application/json; charset=utf-8", null, result);
            } else if ("/snapshot".equals(path)) {
                String snap = DiagCollector.captureLiveSnapshot(appContext, hasRoot);
                sendResponse(out, "200 OK", "text/plain; charset=utf-8", null, snap);
            } else if ("/report".equals(path)) {
                String rep = cachedReport;
                if (rep.isEmpty()) {
                    rep = DiagCollector.captureFullReport(appContext, hasRoot);
                    cachedReport = rep;
                }
                sendResponse(out, "200 OK", "text/plain; charset=utf-8", null, rep);
            } else if ("/refresh".equals(path)) {
                String rep = DiagCollector.captureFullReport(appContext, hasRoot);
                cachedReport = rep;
                DiagCollector.saveReport(appContext, rep, hasRoot);
                sendResponse(out, "200 OK", "text/plain; charset=utf-8", null, rep);
            } else if ("/download".equals(path)) {
                String rep = cachedReport;
                if (rep.isEmpty()) {
                    rep = DiagCollector.captureFullReport(appContext, hasRoot);
                    cachedReport = rep;
                }
                sendResponse(out, "200 OK", "text/plain; charset=utf-8",
                        "attachment; filename=\"headunit_audio_diag.txt\"", rep);
            } else {
                sendResponse(out, "404 Not Found", "text/plain; charset=utf-8", null, "Not Found: " + path);
            }
        } catch (Exception ignored) {
        } finally {
            try { socket.close(); } catch (Exception ignored) {}
        }
    }

    private boolean resolveRootStatus() {
        if (hasRoot) return true;
        if (profiler != null && profiler.hasRoot()) {
            hasRoot = true;
            return true;
        }
        boolean checked = ShellRunner.checkRoot();
        hasRoot = checked;
        if (profiler != null) {
            profiler.setHasRoot(checked);
        }
        return checked;
    }

    private DiagInspector.ApiResponse dispatchApi(String path, Map<String, String> q, boolean rootNow) {
        if ("/api/help".equals(path)) {
            return DiagInspector.handleHelp();
        } else if ("/api/forensics".equals(path)) {
            return DiagInspector.handleForensics(appContext, rootNow);
        } else if ("/api/logcat".equals(path)) {
            return DiagInspector.handleLogcat(q, rootNow);
        } else if ("/api/session-logcat".equals(path)) {
            return DiagInspector.handleSessionLogcat(storage, q, rootNow);
        } else if ("/api/kmsg".equals(path)) {
            return DiagInspector.handleKmsg(q, rootNow);
        } else if ("/api/dropbox".equals(path)) {
            return DiagInspector.handleDropboxList(q, rootNow);
        } else if ("/api/dropbox/read".equals(path)) {
            return DiagInspector.handleDropboxRead(q, rootNow);
        } else if ("/api/tombstones".equals(path)) {
            return DiagInspector.handleTombstonesList(rootNow);
        } else if ("/api/tombstones/read".equals(path)) {
            return DiagInspector.handleTombstonesRead(q, rootNow);
        } else if ("/api/dumpsys".equals(path)) {
            return DiagInspector.handleDumpsys(q, rootNow);
        } else if ("/api/proc".equals(path)) {
            return DiagInspector.handleProc(q, rootNow);
        } else if ("/api/ps".equals(path)) {
            return DiagInspector.handlePs(q, rootNow);
        } else if ("/api/props".equals(path)) {
            return DiagInspector.handleProps(q, rootNow);
        } else if ("/api/packages".equals(path)) {
            return DiagInspector.handlePackages(appContext, q);
        } else if ("/api/xposed-log".equals(path)) {
            return DiagInspector.handleXposedLog(q, rootNow);
        } else if ("/api/waa-files".equals(path)) {
            return DiagInspector.handleWaaFiles(q, rootNow);
        } else if ("/api/timeline".equals(path)) {
            return DiagInspector.handleTimeline(storage, q);
        } else if ("/api/steering-key".equals(path)) {
            return DiagInspector.handleSteeringKey(appContext, q);
        } else if ("/api/media-key".equals(path)) {
            return DiagInspector.handleMediaKey(appContext, q);
        } else if ("/api/ota/status".equals(path)) {
            return OtaInstaller.handleStatus(appContext, rootNow);
        } else if ("/api/ota/install".equals(path)) {
            return new DiagInspector.ApiResponse("405 Method Not Allowed", "application/json; charset=utf-8",
                    "{\"status\":\"error\",\"error\":\"use_post_method\"}");
        }
        return new DiagInspector.ApiResponse("404 Not Found", "text/plain; charset=utf-8",
                "Unknown API endpoint: " + path + " (see /api/help)");
    }

    private static String readHttpLine(BufferedInputStream in) throws Exception {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(128);
        int b;
        while ((b = in.read()) != -1) {
            if (b == '\n') {
                break;
            }
            if (b != '\r') {
                baos.write(b);
                if (baos.size() > 8192) {
                    break;
                }
            }
        }
        if (b == -1 && baos.size() == 0) {
            return null;
        }
        return new String(baos.toByteArray(), "UTF-8");
    }

    private static long parseContentLength(String raw) {
        if (raw == null || raw.length() == 0) return -1L;
        try {
            return Long.parseLong(raw.trim());
        } catch (Throwable t) {
            return -1L;
        }
    }

    private void sendResponse(OutputStream out, String status, String contentType,
                              String contentDisposition, String body) throws Exception {
        byte[] bytes = body.getBytes("UTF-8");
        StringBuilder hdr = new StringBuilder();
        hdr.append("HTTP/1.1 ").append(status).append("\r\n");
        hdr.append("Content-Type: ").append(contentType).append("\r\n");
        hdr.append("Content-Length: ").append(bytes.length).append("\r\n");
        if (contentDisposition != null) {
            hdr.append("Content-Disposition: ").append(contentDisposition).append("\r\n");
        }
        hdr.append("Cache-Control: no-store\r\n");
        hdr.append("Connection: close\r\n\r\n");
        out.write(hdr.toString().getBytes("UTF-8"));
        out.write(bytes);
        out.flush();
    }

    private String buildIndexHtml() {
        String ip = DiagCollector.getPrimaryIp();
        String adbPort = DiagCollector.getAdbTcpPort();
        return "<!doctype html><html><head><meta charset='utf-8'>"
                + "<meta name='viewport' content='width=device-width,initial-scale=1'>"
                + "<title>HeadUnit Wireless Diag v" + DiagContract.VERSION_NAME + "</title>"
                + "<style>"
                + "body{background:#111418;color:#e6edf3;font-family:system-ui,sans-serif;margin:0;padding:16px;}"
                + "h1{font-size:20px;margin:0 0 8px;} .meta{color:#8b949e;font-size:13px;margin-bottom:14px;}"
                + ".btns{display:flex;flex-wrap:wrap;gap:8px;margin-bottom:14px;}"
                + "a,button{background:#1f6feb;color:#fff;border:0;border-radius:8px;padding:10px 14px;font-size:14px;text-decoration:none;cursor:pointer;}"
                + "a.sec,button.sec{background:#238636;} a.warn,button.warn{background:#9e6a03;} a.dl,button.dl{background:#8957e5;}"
                + "pre{background:#0d1117;border:1px solid #30363d;border-radius:8px;padding:12px;overflow:auto;font-size:12px;white-space:pre-wrap;word-break:break-word;max-height:70vh;}"
                + "</style></head><body>"
                + "<h1>HeadUnit Flight Recorder &amp; Order Profiler (v" + DiagContract.VERSION_NAME + ")</h1>"
                + "<div class='meta'>Model: " + esc(Build.MANUFACTURER + " " + Build.MODEL)
                + " | Android " + esc(Build.VERSION.RELEASE) + " (SDK " + Build.VERSION.SDK_INT + ")"
                + " | Root: " + (hasRoot ? "YES" : "NO")
                + " | Storage: <code>" + esc(storage.getActiveDirPath()) + "</code>"
                + " | ADB: <code>" + esc(adbPort) + "</code> (<code>adb connect " + esc(ip) + ":5555</code>)</div>"
                + "<div class='btns'>"
                + "<button class='sec' onclick=\"loadUrl('/run-probe')\">Run Readiness Probe</button>"
                + "<button class='sec' onclick=\"loadUrl('/api/steering-key?dir=prev')\">SW Skip Prev</button>"
                + "<button class='sec' onclick=\"loadUrl('/api/media-key?key=play_pause')\">AA Play/Pause</button>"
                + "<button class='sec' onclick=\"loadUrl('/api/steering-key?dir=next')\">SW Skip Next</button>"
                + "<button onclick=\"loadUrl('/order.json')\">Order Report (/order.json)</button>"
                + "<button onclick=\"loadUrl('/latest.json')\">Latest Status (/latest.json)</button>"
                + "<button class='sec' onclick=\"loadUrl('/api/forensics')\">Forensics (/api/forensics)</button>"
                + "<button onclick=\"loadUrl('/api/help')\">API Help (/api/help)</button>"
                + "<button class='warn' onclick=\"loadUrl('/api/logcat?tail=200&exclude=TelemaApp')\">Logcat (-TelemaApp)</button>"
                + "<button class='warn' onclick=\"loadUrl('/api/session-logcat?tail=200')\">Session Logcat</button>"
                + "<button class='warn' onclick=\"loadUrl('/api/kmsg?source=last_kmsg&tail=120')\">Last Kmsg</button>"
                + "<button class='warn' onclick=\"loadUrl('/api/dropbox')\">Dropbox (/api/dropbox)</button>"
                + "<button class='warn' onclick=\"loadUrl('/api/tombstones')\">Tombstones (/api/tombstones)</button>"
                + "<button class='dl' onclick=\"loadUrl('/api/dumpsys?service=media.audio_flinger')\">AudioFlinger Dumpsys</button>"
                + "<button class='warn' onclick=\"loadUrl('/timeline.jsonl')\">Timeline (/timeline.jsonl)</button>"
                + "<button class='warn' onclick=\"loadUrl('/logcat.txt')\">Focused Logcat (/logcat.txt)</button>"
                + "<button class='dl' onclick=\"loadUrl('/snapshot')\">Live Audio Snapshot</button>"
                + "<a class='dl' href='/download'>Download Full .txt</a>"
                + "</div>"
                + "<pre id='out'>Loading /order.json ...</pre>"
                + "<script>"
                + "async function loadUrl(u){const o=document.getElementById('out');o.textContent='Fetching '+u+' ...';"
                + "try{const r=await fetch(u);o.textContent=await r.text();}catch(e){o.textContent='Error: '+e;}}"
                + "loadUrl('/order.json');"
                + "</script></body></html>";
    }

    private static String esc(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
