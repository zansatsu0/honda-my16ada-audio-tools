package io.github.zansatsu0.headunitdiag;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Bounded, zero-SIGPIPE process runner for Android 4.2.2 (API 17+).
 *
 * Always drains child stdout (and stderr) all the way to EOF so child commands such as
 * {@code logcat -d} and {@code dumpsys} exit cleanly with code 0 instead of blocking on a full
 * pipe or receiving signal 13 (SIGPIPE) and triggering Android 4.2.2 {@code debuggerd} tombstones.
 */
public final class ShellRunner {
    private static final int DEFAULT_MAX_BYTES = 180_000;
    private static final long DEFAULT_TIMEOUT_MS = 12_000L;

    public static final class Result {
        public final int exitCode;
        public final String output;

        public Result(int exitCode, String output) {
            this.exitCode = exitCode;
            this.output = output != null ? output : "";
        }
    }

    public static final class ByteResult {
        public final int exitCode;
        public final byte[] data;
        public final boolean truncated;
        public final String error;

        public ByteResult(int exitCode, byte[] data, boolean truncated, String error) {
            this.exitCode = exitCode;
            this.data = data != null ? data : new byte[0];
            this.truncated = truncated;
            this.error = error != null ? error : "";
        }
    }

    private ShellRunner() {}

    public static boolean checkRoot() {
        Result r = run(true, "id", 4096);
        return r.exitCode == 0 && r.output.contains("uid=0");
    }

    public static Result run(boolean useRoot, String command) {
        return run(useRoot, command, DEFAULT_MAX_BYTES);
    }

    /**
     * Runs a shell command, keeping at most {@code maxBytes} of combined stdout+stderr while
     * continuing to drain the pipe all the way to EOF so the child never receives SIGPIPE.
     */
    public static Result run(boolean useRoot, String command, int maxBytes) {
        return runWithTimeout(useRoot, command, maxBytes, DEFAULT_TIMEOUT_MS);
    }

    /**
     * Runs a shell command with an explicit watchdog timeout, keeping at most {@code maxBytes}
     * of combined stdout+stderr while draining the pipe all the way to EOF.
     */
    public static Result runWithTimeout(boolean useRoot, String command, int maxBytes, long timeoutMs) {
        int cap = maxBytes > 0 ? maxBytes : DEFAULT_MAX_BYTES;
        long effTimeout = timeoutMs > 0L ? timeoutMs : DEFAULT_TIMEOUT_MS;
        Process process = null;
        Watchdog watchdog = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(buildArgv(useRoot, command));
            pb.redirectErrorStream(true);
            process = pb.start();
            watchdog = startWatchdog(process, effTimeout);

            InputStream is = process.getInputStream();
            ByteArrayOutputStream baos = new ByteArrayOutputStream(Math.min(cap, 32768));
            byte[] buf = new byte[8192];
            int captured = 0;
            boolean truncated = false;
            int n;
            while ((n = is.read(buf)) != -1) {
                if (captured < cap) {
                    int take = Math.min(n, cap - captured);
                    if (take > 0) {
                        baos.write(buf, 0, take);
                        captured += take;
                    }
                    if (take < n) {
                        truncated = true;
                    }
                } else {
                    truncated = true;
                }
            }
            closeQuietly(is);

            int code = waitForProcess(process, 3_000L);
            if (watchdog.timedOut.get()) {
                code = -2;
            }
            String text = new String(baos.toByteArray(), "UTF-8");
            if (truncated) {
                text = text + "\n... [truncated at " + cap + " bytes] ...\n";
            }
            return new Result(code, text.trim());
        } catch (Exception e) {
            return new Result(-1, "ERROR: " + e.getClass().getSimpleName() + ": " + e.getMessage());
        } finally {
            if (watchdog != null) {
                watchdog.cancel();
            }
            destroyQuietly(process);
        }
    }

    /**
     * Streams a shell command all the way to EOF into a fixed circular byte buffer of size
     * {@code keepTailBytes}, returning the UTF-8 tail aligned cleanly to the first newline when
     * wrapped. Replaces unsupported Android 4.2.2 {@code logcat -t} and missing toolbox {@code tail}.
     */
    public static Result runTail(boolean useRoot, String command, int keepTailBytes) {
        int cap = Math.max(4096, keepTailBytes);
        Process process = null;
        Watchdog watchdog = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(buildArgv(useRoot, command));
            pb.redirectErrorStream(true);
            process = pb.start();
            watchdog = startWatchdog(process, DEFAULT_TIMEOUT_MS);

            InputStream is = process.getInputStream();
            byte[] ring = new byte[cap];
            int pos = 0;
            boolean wrapped = false;
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) != -1) {
                if (n >= cap) {
                    System.arraycopy(buf, n - cap, ring, 0, cap);
                    pos = 0;
                    wrapped = true;
                } else {
                    int first = Math.min(n, cap - pos);
                    System.arraycopy(buf, 0, ring, pos, first);
                    pos += first;
                    if (pos == cap) {
                        pos = 0;
                        wrapped = true;
                    }
                    int rem = n - first;
                    if (rem > 0) {
                        System.arraycopy(buf, first, ring, 0, rem);
                        pos = rem;
                        wrapped = true;
                    }
                }
            }
            closeQuietly(is);

            int code = waitForProcess(process, 3_000L);
            if (watchdog.timedOut.get()) {
                code = -2;
            }

            byte[] ordered;
            if (!wrapped) {
                ordered = new byte[pos];
                if (pos > 0) {
                    System.arraycopy(ring, 0, ordered, 0, pos);
                }
            } else {
                ordered = new byte[cap];
                int tailLen = cap - pos;
                if (tailLen > 0) {
                    System.arraycopy(ring, pos, ordered, 0, tailLen);
                }
                if (pos > 0) {
                    System.arraycopy(ring, 0, ordered, tailLen, pos);
                }
            }

            int start = 0;
            if (wrapped) {
                for (int i = 0; i < ordered.length; i++) {
                    if (ordered[i] == '\n') {
                        start = i + 1;
                        break;
                    }
                }
                if (start >= ordered.length) {
                    start = 0;
                }
            }
            String text = new String(ordered, start, ordered.length - start, "UTF-8");
            return new Result(code, text);
        } catch (Exception e) {
            return new Result(-1, "ERROR: " + e.getClass().getSimpleName() + ": " + e.getMessage());
        } finally {
            if (watchdog != null) {
                watchdog.cancel();
            }
            destroyQuietly(process);
        }
    }

    /**
     * Runs a shell command with {@code redirectErrorStream(false)} and returns raw, uncorrupted
     * binary stdout up to {@code maxBytes} while draining any remaining stdout and stderr to EOF.
     * Essential for reading gzipped dropbox entries or binary artifacts safely via root.
     */
    public static ByteResult runBytes(boolean useRoot, String command, int maxBytes) {
        int cap = maxBytes > 0 ? maxBytes : DEFAULT_MAX_BYTES;
        Process process = null;
        Watchdog watchdog = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(buildArgv(useRoot, command));
            pb.redirectErrorStream(false);
            process = pb.start();
            watchdog = startWatchdog(process, DEFAULT_TIMEOUT_MS);

            final InputStream errStream = process.getErrorStream();
            final ByteArrayOutputStream errBuf = new ByteArrayOutputStream(256);
            Thread errDrainer = new Thread(new Runnable() {
                @Override
                public void run() {
                    byte[] eb = new byte[2048];
                    int errCap = 2048;
                    int errCaptured = 0;
                    try {
                        int m;
                        while ((m = errStream.read(eb)) != -1) {
                            if (errCaptured < errCap) {
                                int take = Math.min(m, errCap - errCaptured);
                                if (take > 0) {
                                    errBuf.write(eb, 0, take);
                                    errCaptured += take;
                                }
                            }
                        }
                    } catch (Throwable ignored) {
                    } finally {
                        closeQuietly(errStream);
                    }
                }
            }, "DiagErrDrain");
            errDrainer.setDaemon(true);
            errDrainer.start();

            InputStream is = process.getInputStream();
            ByteArrayOutputStream baos = new ByteArrayOutputStream(Math.min(cap, 32768));
            byte[] buf = new byte[8192];
            int captured = 0;
            boolean truncated = false;
            int n;
            while ((n = is.read(buf)) != -1) {
                if (captured < cap) {
                    int take = Math.min(n, cap - captured);
                    if (take > 0) {
                        baos.write(buf, 0, take);
                        captured += take;
                    }
                    if (take < n) {
                        truncated = true;
                    }
                } else {
                    truncated = true;
                }
            }
            closeQuietly(is);

            int code = waitForProcess(process, 3_000L);
            if (watchdog.timedOut.get()) {
                code = -2;
            }
            try {
                errDrainer.join(1_000L);
            } catch (InterruptedException ignored) {}
            String errText = "";
            try {
                errText = new String(errBuf.toByteArray(), "UTF-8").trim();
            } catch (Throwable ignored) {}
            return new ByteResult(code, baos.toByteArray(), truncated, errText);
        } catch (Exception e) {
            return new ByteResult(-1, new byte[0], false,
                    e.getClass().getSimpleName() + ": " + e.getMessage());
        } finally {
            if (watchdog != null) {
                watchdog.cancel();
            }
            destroyQuietly(process);
        }
    }

    private static String[] buildArgv(boolean useRoot, String command) {
        return useRoot
                ? new String[]{"su", "-c", command}
                : new String[]{"sh", "-c", command};
    }

    private static final class Watchdog {
        final AtomicBoolean done = new AtomicBoolean(false);
        final AtomicBoolean timedOut = new AtomicBoolean(false);
        final Object lock = new Object();

        void cancel() {
            done.set(true);
            synchronized (lock) {
                lock.notifyAll();
            }
        }
    }

    private static Watchdog startWatchdog(final Process p, final long timeoutMs) {
        final Watchdog wd = new Watchdog();
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                long deadline = System.currentTimeMillis() + timeoutMs;
                synchronized (wd.lock) {
                    while (!wd.done.get()) {
                        long rem = deadline - System.currentTimeMillis();
                        if (rem <= 0L) {
                            wd.timedOut.set(true);
                            destroyQuietly(p);
                            return;
                        }
                        try {
                            wd.lock.wait(rem);
                        } catch (InterruptedException ie) {
                            return;
                        }
                    }
                }
            }
        }, "DiagShellWatchdog");
        t.setDaemon(true);
        t.start();
        return wd;
    }

    private static int waitForProcess(final Process p, long timeoutMs) {
        final int[] code = new int[]{-1};
        Thread waiter = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    code[0] = p.waitFor();
                } catch (InterruptedException ignored) {}
            }
        }, "DiagShellWait");
        waiter.setDaemon(true);
        waiter.start();
        try {
            waiter.join(timeoutMs);
            if (waiter.isAlive()) {
                destroyQuietly(p);
                waiter.interrupt();
                return -2;
            }
        } catch (InterruptedException ignored) {
            destroyQuietly(p);
        }
        return code[0];
    }

    private static void closeQuietly(InputStream is) {
        if (is != null) {
            try { is.close(); } catch (Throwable ignored) {}
        }
    }

    private static void destroyQuietly(Process p) {
        if (p != null) {
            try { p.destroy(); } catch (Throwable ignored) {}
        }
    }
}
