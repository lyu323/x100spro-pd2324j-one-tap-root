package com.x100s.temproot;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** 链路语义层：执行命令、写日志、转义参数。 */
final class Shell {
    private Shell() {}

    private static final SimpleDateFormat CLOCK =
            new SimpleDateFormat("HH:mm:ss", Locale.US);

    static Proc.Out run(String command, long timeoutMs) {
        return Proc.shell(command, timeoutMs);
    }

    static String exec(String command, long timeoutMs) {
        Proc.Out out = Proc.shell(command, timeoutMs);
        String text = out.output;
        if (out.timedOut) text = text + "\n[timeout after " + (timeoutMs / 1000) + "s]";
        return text;
    }

    static String quote(String value) {
        if (value == null) return "''";
        return "'" + value.replace("'", "'\\''") + "'";
    }

    static void writeText(String path, String text) {
        try (FileOutputStream out = new FileOutputStream(path)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {}
    }

    static void appendLog(String text) {
        try (FileOutputStream out = new FileOutputStream(Paths.APP_LOG, true)) {
            String stamp;
            synchronized (CLOCK) { stamp = CLOCK.format(new Date()); }
            for (String line : text.split("\n")) {
                out.write((stamp + "  " + line + "\n").getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) {}
    }

    static void mkdirs() {
        try {
            new File(Paths.HAL_DIR).mkdirs();
            new File(Paths.BIN_DIR).mkdirs();
        } catch (Exception ignored) {}
    }
}
