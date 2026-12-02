package io.github.zansatsu0.headunitdiag;

import android.content.Context;
import android.os.Build;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class DiagHttpServer {
    public static final int PORT = 8088;

    private final Context appContext;
    private volatile boolean running = false;
    private volatile boolean hasRoot = false;
    private volatile String cachedReport = "";
    private ServerSocket serverSocket;
    private ExecutorService pool;

    public DiagHttpServer(Context context) {
        this.appContext = context.getApplicationContext();
    }

    public void setHasRoot(boolean hasRoot) {
        this.hasRoot = hasRoot;
    }

    public void setCachedReport(String report) {
        this.cachedReport = report == null ? "" : report;
    }

    public boolean isRunning() {
        return running;
    }

    public synchronized void start() throws Exception {
        if (running) return;
        serverSocket = new ServerSocket(PORT);
        running = true;
        pool = Executors.newCachedThreadPool();
        pool.execute(new Runnable() {
            @Override
            public void run() {
                while (running) {
                    try {
                        final Socket client = serverSocket.accept();
                        pool.execute(new Runnable() {
                            @Override
                            public void run() {
                                handleClient(client);
                            }
                        });
                    } catch (Exception ignored) {
                        if (!running) break;
                    }
                }
            }
        });
    }

    public synchronized void stop() {
        running = false;
        if (serverSocket != null) {
            try {
                serverSocket.close();
            } catch (Exception ignored) {
            }
            serverSocket = null;
        }
        if (pool != null) {
            pool.shutdownNow();
            pool = null;
        }
    }

    private void handleClient(Socket socket) {
        try {
            socket.setSoTimeout(10_000);
            BufferedReader in = new BufferedReader(
                    new InputStreamReader(socket.getInputStream(), "UTF-8"));
            String requestLine = in.readLine();
            if (requestLine == null) return;

            String path = "/";
            String[] parts = requestLine.split(" ");
            if (parts.length >= 2) {
                path = parts[1];
                int q = path.indexOf('?');
                if (q >= 0) path = path.substring(0, q);
            }

            // Drain headers
            String line;
            while ((line = in.readLine()) != null && !line.isEmpty()) {
                // ignore
            }

            OutputStream out = socket.getOutputStream();
            if ("/".equals(path)) {
                sendResponse(out, "200 OK", "text/html; charset=utf-8", null, buildIndexHtml());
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
                sendResponse(out, "404 Not Found", "text/plain; charset=utf-8", null, "Not Found");
            }
        } catch (Exception ignored) {
        } finally {
            try {
                socket.close();
            } catch (Exception ignored) {
            }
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
                + "<title>HeadUnit Wireless Diag</title>"
                + "<style>"
                + "body{background:#111418;color:#e6edf3;font-family:system-ui,sans-serif;margin:0;padding:16px;}"
                + "h1{font-size:20px;margin:0 0 8px;} .meta{color:#8b949e;font-size:13px;margin-bottom:16px;}"
                + ".btns{display:flex;flex-wrap:wrap;gap:10px;margin-bottom:16px;}"
                + "a,button{background:#1f6feb;color:#fff;border:0;border-radius:8px;padding:12px 16px;font-size:15px;text-decoration:none;cursor:pointer;}"
                + "a.sec,button.sec{background:#238636;} a.dl{background:#8957e5;}"
                + "pre{background:#0d1117;border:1px solid #30363d;border-radius:8px;padding:12px;overflow:auto;font-size:12px;white-space:pre-wrap;word-break:break-word;max-height:70vh;}"
                + "</style></head><body>"
                + "<h1>HeadUnit Wireless Audio Diagnostics</h1>"
                + "<div class='meta'>Model: " + esc(Build.MANUFACTURER + " " + Build.MODEL)
                + " | Android " + esc(Build.VERSION.RELEASE) + " (SDK " + Build.VERSION.SDK_INT + ")"
                + " | Root: " + (hasRoot ? "YES" : "NO")
                + " | Wireless ADB: <code>" + esc(adbPort) + "</code> (<code>adb connect " + esc(ip) + ":5555</code>)</div>"
                + "<div class='btns'>"
                + "<button class='sec' onclick=\"loadUrl('/snapshot')\">Live Audio Snapshot (Tap while Gemini talks)</button>"
                + "<button onclick=\"loadUrl('/refresh')\">Run Full Audio &amp; BT Report</button>"
                + "<a class='dl' href='/download'>Download .txt Report</a>"
                + "</div>"
                + "<pre id='out'>Tap 'Live Audio Snapshot' while Gemini is speaking over Bluetooth or Android Auto, or tap 'Run Full Audio &amp; BT Report'.</pre>"
                + "<script>"
                + "async function loadUrl(u){const o=document.getElementById('out');o.textContent='Running '+u+' ...';"
                + "try{const r=await fetch(u);o.textContent=await r.text();}catch(e){o.textContent='Error: '+e;}}"
                + "</script></body></html>";
    }

    private static String esc(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
