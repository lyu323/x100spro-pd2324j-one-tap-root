package com.x100s.temproot;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** 只读扫描管理器 APK，按 ELF 与特征字符串识别真正的 ksud。 */
final class ManagerScanner {
    private static final long MIN_KSUD_SIZE = 1_000_000L;
    private static final long MAX_KSUD_SIZE = 32L * 1024 * 1024;
    private static final int HEAD_LIMIT = 64 * 1024;
    private static final String[] KNOWN_PATHS = {
            "lib/arm64-v8a/libksud.so",
            "lib/arm64/libksud.so",
            "lib/arm64-v8a/liblaapkjdiji.so",
            "lib/arm64/liblaapkjdiji.so",
            "lib/armeabi-v7a/libksud.so",
            "lib/armeabi-v7a/liblaapkjdiji.so",
            "lib/armeabi/libksud.so",
            "lib/arm/libksud.so"
    };

    static final class Candidate {
        final byte[] data;
        final String source;

        Candidate(byte[] data, String source) {
            this.data = data;
            this.source = source;
        }
    }

    static final class Result {
        final Candidate candidate;
        final int apkOpened;
        final int apkFailed;

        Result(Candidate candidate, int apkOpened, int apkFailed) {
            this.candidate = candidate;
            this.apkOpened = apkOpened;
            this.apkFailed = apkFailed;
        }
    }

    private ManagerScanner() {}

    static Result find(List<String> apkPaths) {
        int opened = 0;
        int failed = 0;
        for (String path : apkPaths) {
            if (path == null || path.trim().isEmpty()) continue;
            String apkPath = path.trim();
            try (ZipFile zip = new ZipFile(apkPath)) {
                opened++;
                Candidate candidate = findInZip(zip, apkPath);
                if (candidate != null) return new Result(candidate, opened, failed);
            } catch (Exception ignored) {
                failed++;
            }
        }
        for (String path : apkPaths) {
            if (path == null || path.trim().isEmpty()) continue;
            File parent = new File(path.trim()).getParentFile();
            Candidate candidate = findInExtractedLibs(parent);
            if (candidate != null) return new Result(candidate, opened, failed);
        }
        return new Result(null, opened, failed);
    }

    private static Candidate findInZip(ZipFile zip, String apkPath) {
        for (String name : KNOWN_PATHS) {
            ZipEntry entry = zip.getEntry(name);
            if (entry == null || entry.isDirectory()) continue;
            byte[] data = readCandidate(zip, entry);
            if (data != null && looksLikeKsud(data)) {
                return new Candidate(data, apkPath + "!" + name);
            }
        }
        Enumeration<? extends ZipEntry> entries = zip.entries();
        while (entries.hasMoreElements()) {
            ZipEntry entry = entries.nextElement();
            if (entry.isDirectory() || isKnownPath(entry.getName())) continue;
            if (!isArmLibrary(entry.getName())) continue;
            long size = entry.getSize();
            if (size >= 0 && (size < MIN_KSUD_SIZE || size > MAX_KSUD_SIZE)) continue;
            byte[] data = readCandidate(zip, entry);
            if (data != null && looksLikeKsud(data)) {
                return new Candidate(data, apkPath + "!" + entry.getName());
            }
        }
        return null;
    }

    private static Candidate findInExtractedLibs(File apkParent) {
        if (apkParent == null) return null;
        File libRoot = new File(apkParent, "lib");
        String[] dirs = {"arm64", "arm64-v8a", "arm", "armeabi-v7a"};
        for (String dirName : dirs) {
            File dir = new File(libRoot, dirName);
            File[] files = dir.listFiles();
            if (files == null) continue;
            for (File file : files) {
                if (!file.isFile()) continue;
                long size = file.length();
                if (size < MIN_KSUD_SIZE || size > MAX_KSUD_SIZE) continue;
                try (InputStream in = new FileInputStream(file)) {
                    byte[] data = readCandidate(in, size);
                    if (data != null && looksLikeKsud(data)) {
                        return new Candidate(data, file.getAbsolutePath());
                    }
                } catch (IOException ignored) {}
            }
        }
        return null;
    }

    private static byte[] readCandidate(ZipFile zip, ZipEntry entry) {
        try (InputStream in = zip.getInputStream(entry)) {
            return readCandidate(in, entry.getSize());
        } catch (IOException ignored) {
            return null;
        }
    }

    private static byte[] readCandidate(InputStream raw, long declaredSize) throws IOException {
        if (declaredSize >= 0 && (declaredSize < MIN_KSUD_SIZE || declaredSize > MAX_KSUD_SIZE)) {
            return null;
        }
        try (InputStream in = raw) {
            byte[] prefix = new byte[HEAD_LIMIT];
            int prefixLength = 0;
            while (prefixLength < prefix.length) {
                int read = in.read(prefix, prefixLength, prefix.length - prefixLength);
                if (read < 0) break;
                prefixLength += read;
            }
            if (!isArmExecutable(prefix, prefixLength)) return null;

            int expected = declaredSize >= 0
                    ? (int) Math.min(declaredSize, MAX_KSUD_SIZE)
                    : prefixLength;
            ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(prefixLength, expected));
            out.write(prefix, 0, prefixLength);
            long total = prefixLength;
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) >= 0) {
                total += read;
                if (total > MAX_KSUD_SIZE) return null;
                out.write(buffer, 0, read);
            }
            if (total < MIN_KSUD_SIZE) return null;
            return out.toByteArray();
        }
    }

    private static boolean isKnownPath(String name) {
        for (String path : KNOWN_PATHS) {
            if (path.equals(name)) return true;
        }
        return false;
    }

    private static boolean isArmLibrary(String name) {
        if (!name.endsWith(".so")) return false;
        return name.startsWith("lib/arm64-v8a/")
                || name.startsWith("lib/arm64/")
                || name.startsWith("lib/armeabi-v7a/")
                || name.startsWith("lib/armeabi/")
                || name.startsWith("lib/arm/");
    }

    /** 普通 Android .so 是 ET_DYN 但没有 PT_INTERP，先做头部快筛再读取全文。 */
    private static boolean isArmExecutable(byte[] data, int length) {
        if (length < 52 || data[0] != 0x7f || data[1] != 'E' || data[2] != 'L' || data[3] != 'F') {
            return false;
        }
        int bits = data[4] & 0xff;
        if ((bits != 1 && bits != 2) || data[5] != 1) return false;
        int type = readU16(data, 16);
        if (type != 2 && type != 3) return false;
        int machine = readU16(data, 18);
        if (machine != 40 && machine != 183) return false;

        long phoff;
        int phentsize;
        int phnum;
        if (bits == 2) {
            if (length < 64) return false;
            phoff = readU64(data, 32);
            phentsize = readU16(data, 54);
            phnum = readU16(data, 56);
        } else {
            phoff = readU32(data, 28);
            phentsize = readU16(data, 42);
            phnum = readU16(data, 44);
        }
        if (phentsize < 4 || phnum <= 0) return false;
        long end = phoff + (long) phentsize * phnum;
        if (phoff < 0 || phoff > length || end < phoff || end > length) return false;
        for (int i = 0; i < phnum; i++) {
            int offset = (int) (phoff + (long) i * phentsize);
            if (readU32(data, offset) == 3) return true;
        }
        return false;
    }

    private static int readU16(byte[] data, int offset) {
        return (data[offset] & 0xff) | ((data[offset + 1] & 0xff) << 8);
    }

    private static int readU32(byte[] data, int offset) {
        return (data[offset] & 0xff)
                | ((data[offset + 1] & 0xff) << 8)
                | ((data[offset + 2] & 0xff) << 16)
                | ((data[offset + 3] & 0xff) << 24);
    }

    private static long readU64(byte[] data, int offset) {
        return (readU32(data, offset) & 0xffffffffL)
                | ((long) readU32(data, offset + 4) << 32);
    }

    private static boolean looksLikeKsud(byte[] data) {
        if (containsAscii(data, "KernelSU userspace cli")
                || containsAscii(data, "KernelSU Next userspace cli")) {
            return true;
        }
        return containsAscii(data, "userspace cli")
                && containsAscii(data, "late-load")
                && containsAscii(data, "_kernelsu.ko");
    }

    private static boolean containsAscii(byte[] data, String needle) {
        byte[] target = needle.getBytes(StandardCharsets.US_ASCII);
        byte first = target[0];
        outer:
        for (int i = 0; i <= data.length - target.length; i++) {
            if (data[i] != first) continue;
            for (int j = 1; j < target.length; j++) {
                if (data[i + j] != target[j]) continue outer;
            }
            return true;
        }
        return false;
    }
}
