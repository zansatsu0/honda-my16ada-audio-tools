package io.github.zansatsu0.headunitdiag;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.concurrent.TimeUnit;

public final class ShellRunner {
    private static final int DEFAULT_MAX_BYTES = 180_000;

    public static final class Result {
        public final int exitCode;
        public final String output;

        public Result(int exitCode, String output) {
            this.exitCode = exitCode;
            this.output = output;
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

    public static Result run(boolean useRoot, String command, int maxBytes) {
        Process process = null;
        try {
            String[] argv = useRoot
                    ? new String[]{"su", "-c", command}
                    : new String[]{"sh", "-c", command};
            ProcessBuilder pb = new ProcessBuilder(argv);
            pb.redirectErrorStream(true);
            process = pb.start();

            StringBuilder sb = new StringBuilder();
            BufferedReader reader = new BufferedReader(
                    new InputStreamReader(process.getInputStream(), "UTF-8"));
            char[] buf = new char[4096];
            int n;
            boolean truncated = false;
            while ((n = reader.read(buf)) != -1) {
                if (sb.length() + n > maxBytes) {
                    int remain = Math.max(0, maxBytes - sb.length());
                    if (remain > 0) {
                        sb.append(buf, 0, remain);
                    }
                    truncated = true;
                    break;
                }
                sb.append(buf, 0, n);
            }
            if (truncated) {
                sb.append("\n... [truncated at ").append(maxBytes).append(" chars] ...\n");
            }

            // Wait briefly for completion; avoid API 26 waitFor(timeout) for minSdk 17 compatibility
            int code = waitForProcess(process, 15_000L);
            return new Result(code, sb.toString().trim());
        } catch (Exception e) {
            return new Result(-1, "ERROR: " + e.getClass().getSimpleName() + ": " + e.getMessage());
        } finally {
            if (process != null) {
                try {
                    process.destroy();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private static int waitForProcess(final Process p, long timeoutMs) {
        final int[] code = new int[]{-1};
        Thread waiter = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    code[0] = p.waitFor();
                } catch (InterruptedException ignored) {
                }
            }
        });
        waiter.start();
        try {
            waiter.join(timeoutMs);
            if (waiter.isAlive()) {
                p.destroy();
                waiter.interrupt();
                return -2;
            }
        } catch (InterruptedException ignored) {
            p.destroy();
        }
        return code[0];
    }
}
