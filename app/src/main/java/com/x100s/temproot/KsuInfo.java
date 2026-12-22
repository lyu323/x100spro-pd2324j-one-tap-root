package com.x100s.temproot;

/**
 * 解析 KernelSU 状态探针的原始输出，保持纯 Java 以便主机侧单测。
 */
final class KsuInfo {
    private KsuInfo() {}

    /**
     * 判断 `ksud debug info` 输出是否表示 KernelSU 已在内核中运行。
     * 3.x 成功输出包含 version: 32767、lkm: true、late_load: true、
     * runtime_mode: late-load 等字段（不含字面量 KernelSU）；未加载时 version 为 0。
     */
    static boolean debugInfoActive(String info) {
        if (info == null) return false;
        long version;
        try {
            version = Long.parseLong(field(info, "version"));
        } catch (NumberFormatException e) {
            return false;
        }
        if (version <= 0) return false;
        return "true".equalsIgnoreCase(field(info, "lkm"))
                || "true".equalsIgnoreCase(field(info, "late_load"))
                || "true".equalsIgnoreCase(field(info, "bundled"))
                || !field(info, "runtime_mode").isEmpty();
    }

    static String field(String info, String key) {
        if (info == null || key == null) return "";
        for (String line : info.split("\n")) {
            int colon = line.indexOf(':');
            if (colon <= 0) continue;
            if (key.equalsIgnoreCase(line.substring(0, colon).trim())) {
                return line.substring(colon + 1).trim();
            }
        }
        return "";
    }
}
