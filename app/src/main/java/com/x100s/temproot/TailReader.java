package com.x100s.temproot;

import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;

/** 从文件尾部读取，保证看到的是最新日志而不是旧开头。 */
final class TailReader {
    private TailReader() {}

    static String read(String path, int maxBytes) {
        try (RandomAccessFile f = new RandomAccessFile(path, "r")) {
            long len = f.length();
            if (len <= 0) return "";
            long from = Math.max(0L, len - maxBytes);
            f.seek(from);
            byte[] data = new byte[(int) (len - from)];
            f.readFully(data);
            return new String(data, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }
}
