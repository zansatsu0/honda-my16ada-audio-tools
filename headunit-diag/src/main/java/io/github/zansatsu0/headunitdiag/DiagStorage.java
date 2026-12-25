package io.github.zansatsu0.headunitdiag;

import android.content.Context;
import android.os.Environment;
import android.os.SystemClock;
import android.util.Log;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Persistent flight-recorder storage manager targeting {@code /sdcard/waa-diag/} with
 * early-boot fallback into app-private storage and automatic sync once {@code /sdcard} mounts.
 *
 * Guarantees:
 *   - Rolling {@code timeline.jsonl} capped at ~2 MB so head-unit flash never fills.
 *   - Atomic temp+rename writes for {@code latest_status.json}, {@code order_of_operations.json},
 *     and {@code focused_logcat.log} so {@code adb pull} or HTTP fetches never read torn JSON.
 *   - API 17 / Android 4.2.2 compatible (no java.nio.file or StandardCharsets).
 */
public final class DiagStorage {

    private final Context appCtx;
    private final File fallbackDir;
    private final File publicDir;
    private final Object ioLock = new Object();

    private volatile boolean pendingSyncFromFallback = false;
    private volatile String activeDirPath;
    private volatile boolean lastWriteUsedPublic = false;

    public DiagStorage(Context context) {
        this.appCtx = context.getApplicationContext();
        this.publicDir = new File(DiagContract.PUBLIC_DIAG_DIR);
        File ext = null;
        try {
            ext = appCtx.getExternalFilesDir("waa-diag");
        } catch (Throwable ignored) {}
        File priv = new File(appCtx.getFilesDir(), "waa-diag");
        this.fallbackDir = (ext != null && ensureDir(ext)) ? ext : priv;
        ensureDir(this.fallbackDir);
        this.activeDirPath = this.fallbackDir.getAbsolutePath();
    }

    public String getActiveDirPath() {
        return activeDirPath;
    }

    public boolean isUsingPublicDir() {
        return lastWriteUsedPublic;
    }

    public boolean isSdcardMounted() {
        try {
            String state = Environment.getExternalStorageState();
            if (!Environment.MEDIA_MOUNTED.equals(state)) {
                return false;
            }
            File sd = new File("/sdcard");
            return sd.exists() && sd.isDirectory();
        } catch (Throwable t) {
            return false;
        }
    }

    private boolean ensurePublicDirReady(boolean allowRootMkdir) {
        if (!isSdcardMounted()) return false;
        if (publicDir.exists() && publicDir.isDirectory() && publicDir.canWrite()) {
            return true;
        }
        if (ensureDir(publicDir) && publicDir.canWrite()) {
            return true;
        }
        if (allowRootMkdir) {
            try {
                ShellRunner.Result r = ShellRunner.run(true,
                        "mkdir -p '" + DiagContract.PUBLIC_DIAG_DIR + "' && chmod 777 '" + DiagContract.PUBLIC_DIAG_DIR + "'",
                        512);
                if (r.exitCode == 0 && publicDir.exists() && publicDir.canWrite()) {
                    return true;
                }
            } catch (Throwable ignored) {}
        }
        return false;
    }

    public void syncFallbackToPublicIfReady(boolean hasRoot) {
        synchronized (ioLock) {
            if (!ensurePublicDirReady(hasRoot)) {
                return;
            }
            activeDirPath = publicDir.getAbsolutePath();
            lastWriteUsedPublic = true;
            if (!pendingSyncFromFallback) {
                return;
            }
            String[] files = new String[]{
                    DiagContract.FILE_LATEST_STATUS,
                    DiagContract.FILE_ORDER_REPORT,
                    DiagContract.FILE_FOCUSED_LOGCAT
            };
            for (int i = 0; i < files.length; i++) {
                File src = new File(fallbackDir, files[i]);
                File dst = new File(publicDir, files[i]);
                if (src.exists() && src.length() > 0 && (!dst.exists() || src.lastModified() > dst.lastModified())) {
                    copyFileAtomic(src, dst);
                }
            }
            // Merge early-boot timeline entries from fallback into public timeline.jsonl
            File fbTimeline = new File(fallbackDir, DiagContract.FILE_TIMELINE);
            File pubTimeline = new File(publicDir, DiagContract.FILE_TIMELINE);
            if (fbTimeline.exists() && fbTimeline.length() > 0) {
                try {
                    byte[] early = readBytes(fbTimeline, (int) DiagContract.TIMELINE_KEEP_BYTES);
                    if (early.length > 0) {
                        appendBytesLocked(pubTimeline, early);
                        enforceRollingCapLocked(pubTimeline);
                    }
                    fbTimeline.delete();
                } catch (Throwable t) {
                    Log.w(DiagContract.LOG_TAG, "Fallback timeline sync warning: " + t.getMessage());
                }
            }
            // Merge early-boot session logcat entries from fallback into public session_logcat.log
            File fbSessionLog = new File(fallbackDir, DiagContract.FILE_SESSION_LOGCAT);
            File pubSessionLog = new File(publicDir, DiagContract.FILE_SESSION_LOGCAT);
            if (fbSessionLog.exists() && fbSessionLog.length() > 0) {
                try {
                    byte[] earlyLog = readBytes(fbSessionLog, (int) DiagContract.SESSION_LOGCAT_KEEP_BYTES);
                    if (earlyLog.length > 0) {
                        appendBytesLocked(pubSessionLog, earlyLog);
                        enforceRollingCapLocked(pubSessionLog,
                                DiagContract.SESSION_LOGCAT_MAX_BYTES,
                                DiagContract.SESSION_LOGCAT_KEEP_BYTES);
                    }
                    fbSessionLog.delete();
                } catch (Throwable t) {
                    Log.w(DiagContract.LOG_TAG, "Fallback session_logcat sync warning: " + t.getMessage());
                }
            }
            pendingSyncFromFallback = false;
            Log.i(DiagContract.LOG_TAG, "Synced early-boot fallback diagnostics -> " + publicDir.getAbsolutePath());
        }
    }

    public void appendTimelineEvent(int cycleId, String eventType, String source, JSONObject data, boolean hasRoot) {
        try {
            long nowEpoch = System.currentTimeMillis();
            long nowUptime = SystemClock.elapsedRealtime();
            JSONObject line = new JSONObject();
            line.put("ts_iso", formatIsoUtc(nowEpoch));
            line.put("epoch_ms", nowEpoch);
            line.put("uptime_ms", nowUptime);
            line.put("cycle_id", cycleId);
            line.put("event", eventType != null ? eventType : "unknown");
            line.put("source", source != null ? source : "diag");
            line.put("data", data != null ? data : new JSONObject());

            byte[] payload = (line.toString() + "\n").getBytes("UTF-8");
            synchronized (ioLock) {
                boolean pubReady = ensurePublicDirReady(hasRoot);
                if (pubReady && pendingSyncFromFallback) {
                    syncFallbackToPublicIfReady(hasRoot);
                }
                File targetDir = pubReady ? publicDir : fallbackDir;
                if (!pubReady) {
                    pendingSyncFromFallback = true;
                }
                lastWriteUsedPublic = pubReady;
                activeDirPath = targetDir.getAbsolutePath();
                File target = new File(targetDir, DiagContract.FILE_TIMELINE);
                appendBytesLocked(target, payload);
                enforceRollingCapLocked(target);
            }
        } catch (Throwable t) {
            Log.w(DiagContract.LOG_TAG, "appendTimelineEvent failed: " + t.getMessage());
        }
    }

    public void appendRollingArtifact(String filename, String text, long maxBytes, long keepBytes, boolean hasRoot) {
        if (filename == null || text == null || text.length() == 0) return;
        try {
            byte[] payload = text.getBytes("UTF-8");
            synchronized (ioLock) {
                boolean pubReady = ensurePublicDirReady(hasRoot);
                if (pubReady && pendingSyncFromFallback) {
                    syncFallbackToPublicIfReady(hasRoot);
                }
                File targetDir = pubReady ? publicDir : fallbackDir;
                if (!pubReady) {
                    pendingSyncFromFallback = true;
                }
                lastWriteUsedPublic = pubReady;
                activeDirPath = targetDir.getAbsolutePath();
                File target = new File(targetDir, filename);
                appendBytesLocked(target, payload);
                enforceRollingCapLocked(target, maxBytes, keepBytes);
            }
        } catch (Throwable t) {
            Log.w(DiagContract.LOG_TAG, "appendRollingArtifact(" + filename + ") failed: " + t.getMessage());
        }
    }

    public boolean writeTextArtifact(String filename, String content, boolean hasRoot) {
        if (filename == null || content == null) return false;
        synchronized (ioLock) {
            boolean pubReady = ensurePublicDirReady(hasRoot);
            if (pubReady && pendingSyncFromFallback) {
                syncFallbackToPublicIfReady(hasRoot);
            }
            boolean okFallback = writeAtomic(new File(fallbackDir, filename), content);
            if (pubReady) {
                boolean okPub = writeAtomic(new File(publicDir, filename), content);
                lastWriteUsedPublic = okPub;
                activeDirPath = okPub ? publicDir.getAbsolutePath() : fallbackDir.getAbsolutePath();
                if (!okPub) pendingSyncFromFallback = true;
                return okPub || okFallback;
            } else {
                pendingSyncFromFallback = true;
                lastWriteUsedPublic = false;
                activeDirPath = fallbackDir.getAbsolutePath();
                return okFallback;
            }
        }
    }

    public String readTextArtifact(String filename, int maxTailBytes) {
        synchronized (ioLock) {
            File pub = new File(publicDir, filename);
            File fb = new File(fallbackDir, filename);
            File chosen = (pub.exists() && pub.length() > 0) ? pub : fb;
            if (!chosen.exists()) {
                return "";
            }
            try {
                byte[] bytes = readTailBytes(chosen, maxTailBytes);
                return new String(bytes, "UTF-8");
            } catch (Throwable t) {
                return "";
            }
        }
    }

    public long getArtifactSize(String filename) {
        synchronized (ioLock) {
            File pub = new File(publicDir, filename);
            if (pub.exists()) return pub.length();
            File fb = new File(fallbackDir, filename);
            return fb.exists() ? fb.length() : 0L;
        }
    }

    private static boolean ensureDir(File d) {
        if (d == null) return false;
        if (d.exists()) return d.isDirectory();
        return d.mkdirs();
    }

    private static boolean writeAtomic(File target, String content) {
        File parent = target.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        File tmp = new File(parent, target.getName() + ".tmp");
        FileOutputStream fos = null;
        try {
            fos = new FileOutputStream(tmp, false);
            fos.write(content.getBytes("UTF-8"));
            fos.flush();
            fos.close();
            fos = null;
            if (target.exists() && !tmp.renameTo(target)) {
                // Fallback overwrite on FAT/FUSE /sdcard where rename-over-existing can fail
                FileOutputStream direct = new FileOutputStream(target, false);
                try {
                    direct.write(content.getBytes("UTF-8"));
                    direct.flush();
                } finally {
                    direct.close();
                }
                tmp.delete();
            } else if (!target.exists()) {
                if (!tmp.renameTo(target)) {
                    FileOutputStream direct = new FileOutputStream(target, false);
                    try {
                        direct.write(content.getBytes("UTF-8"));
                        direct.flush();
                    } finally {
                        direct.close();
                    }
                    tmp.delete();
                }
            }
            return true;
        } catch (Throwable t) {
            try { if (fos != null) fos.close(); } catch (Throwable ignored) {}
            try { tmp.delete(); } catch (Throwable ignored) {}
            return false;
        }
    }

    private static void copyFileAtomic(File src, File dst) {
        try {
            byte[] data = readBytes(src, (int) DiagContract.TIMELINE_MAX_BYTES);
            writeAtomic(dst, new String(data, "UTF-8"));
        } catch (Throwable ignored) {}
    }

    private static void appendBytesLocked(File f, byte[] data) throws Exception {
        File parent = f.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        FileOutputStream fos = new FileOutputStream(f, true);
        try {
            fos.write(data);
            fos.flush();
        } finally {
            fos.close();
        }
    }

    private static void enforceRollingCapLocked(File f) {
        enforceRollingCapLocked(f, DiagContract.TIMELINE_MAX_BYTES, DiagContract.TIMELINE_KEEP_BYTES);
    }

    private static void enforceRollingCapLocked(File f, long maxBytes, long keepBytes) {
        try {
            long len = f.length();
            if (len <= maxBytes) return;
            int keep = (int) Math.max(4096L, Math.min(keepBytes, maxBytes));
            byte[] tail = readTailBytes(f, keep);
            // Advance to first newline so the trimmed log starts on a clean line
            int start = 0;
            for (int i = 0; i < tail.length; i++) {
                if (tail[i] == '\n') {
                    start = i + 1;
                    break;
                }
            }
            if (start >= tail.length) start = 0;
            FileOutputStream fos = new FileOutputStream(f, false);
            try {
                fos.write(tail, start, tail.length - start);
                fos.flush();
            } finally {
                fos.close();
            }
        } catch (Throwable t) {
            Log.w(DiagContract.LOG_TAG, "rolling trim error (" + f.getName() + "): " + t.getMessage());
        }
    }

    private static byte[] readBytes(File f, int maxBytes) throws Exception {
        FileInputStream fis = new FileInputStream(f);
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int total = 0;
            int n;
            while ((n = fis.read(buf)) > 0) {
                int take = Math.min(n, maxBytes - total);
                if (take > 0) {
                    baos.write(buf, 0, take);
                    total += take;
                }
                if (total >= maxBytes) break;
            }
            return baos.toByteArray();
        } finally {
            fis.close();
        }
    }

    private static byte[] readTailBytes(File f, int maxTailBytes) throws Exception {
        long len = f.length();
        if (len <= maxTailBytes) {
            return readBytes(f, maxTailBytes);
        }
        RandomAccessFile raf = new RandomAccessFile(f, "r");
        try {
            raf.seek(len - maxTailBytes);
            byte[] out = new byte[maxTailBytes];
            int off = 0;
            while (off < maxTailBytes) {
                int n = raf.read(out, off, maxTailBytes - off);
                if (n < 0) break;
                off += n;
            }
            if (off == maxTailBytes) return out;
            byte[] exact = new byte[off];
            System.arraycopy(out, 0, exact, 0, off);
            return exact;
        } finally {
            raf.close();
        }
    }

    public static String formatIsoUtc(long epochMs) {
        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US);
        sdf.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
        return sdf.format(new Date(epochMs));
    }
}
