package com.x100s.temproot;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * 子进程唯一出口。输出一定要排空，否则子进程会阻塞在 write 上永不退出。
 * 超时后杀进程树，并保留已经读到的日志。
 */
final class Proc {
    private Proc() {}

    static final class Out {
        final int code;
        final boolean timedOut;
        final boolean failed;
        final String output;

        Out(int code, boolean timedOut, boolean failed, String output) {
            this.code = code;
            this.timedOut = timedOut;
            this.failed = failed;
            this.output = output;
        }

        boolean ok() {
            return !timedOut && !failed && code == 0;
        }
    }

    static Out run(List<String> command, File dir, Map<String, String> env,
                   String stdin, long timeoutMs, int maxBytes) {
        Process process = null;
        Collector collector = null;
        Thread reader = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(command);
            if (dir != null) pb.directory(dir);
            if (env != null && !env.isEmpty()) pb.environment().putAll(env);
            pb.redirectErrorStream(true);
            process = pb.start();
            collector = new Collector(process.getInputStream(), maxBytes);
            reader = new Thread(collector, "proc-reader");
            reader.setDaemon(true);
            reader.start();

            if (stdin != null) {
                try (OutputStream os = process.getOutputStream()) {
                    os.write(stdin.getBytes(StandardCharsets.UTF_8));
                    os.flush();
                }
            } else {
                try { process.getOutputStream().close(); } catch (IOException ignored) {}
            }

            boolean finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
            boolean timedOut = false;
            if (!finished) {
                timedOut = true;
                killTree(process);
                try { process.waitFor(2, TimeUnit.SECONDS); } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
            }
            try { reader.join(2000); } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
            int code = process.isAlive() ? -1 : process.exitValue();
            return new Out(code, timedOut, false, collector.text());
        } catch (Exception e) {
            return new Out(-1, false, true, "[proc error] " + e);
        } finally {
            if (process != null && process.isAlive()) killTree(process);
        }
    }

    static Out shell(String command, long timeoutMs) {
        return run(List.of("/system/bin/sh", "-c", command), null, null, null, timeoutMs, 256 * 1024);
    }

    static void killTree(Process process) {
        // Android 的 java.lang.Process 没有 Java 9 的 descendants()，
        // 这里先 destroy 主进程；timer/ksud 自己会处理子进程退出。
        process.destroyForcibly();
    }

    private static final class Collector implements Runnable {
        private final InputStream in;
        private final int maxBytes;
        private final ByteArrayOutputStream buf = new ByteArrayOutputStream();

        Collector(InputStream in, int maxBytes) {
            this.in = in;
            this.maxBytes = maxBytes;
        }

        @Override
        public void run() {
            byte[] tmp = new byte[8192];
            int n;
            try {
                while ((n = in.read(tmp)) >= 0) {
                    synchronized (this) {
                        if (buf.size() < maxBytes) {
                            int keep = Math.min(n, maxBytes - buf.size());
                            buf.write(tmp, 0, keep);
                        }
                    }
                }
            } catch (IOException ignored) {}
        }

        synchronized String text() {
            return new String(buf.toByteArray(), StandardCharsets.UTF_8).trim();
        }
    }
}
