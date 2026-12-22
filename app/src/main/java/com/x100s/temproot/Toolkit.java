package com.x100s.temproot;

import android.content.Context;
import android.content.res.AssetManager;
import android.system.Os;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 运行在 Shizuku UserService（uid 2000, u:r:shell:s0）侧的 99491 链路实现：
 * 资产解压 → preflight → probe → leak → 按 slide 生成 kernelsu.ko →
 * 完整链 → late-load → 验证 → 清理。
 */
final class Toolkit {
    private Toolkit() {}

    /** ★ 与本机 X100S Pro / PD2324J_A_17.3.6.11 的 uname -r 逐字一致，不改。 */
    static final String RELEASE = "6.1.172-android14-11-maybe-dirty";
    /** vivo 私有 vermagic 尾串；上游已带，正好匹配本机。 */
    static final String VERMAGIC_SUFFIX = " SMP preempt mod_unload modversions vivo aarch64";

    /**
     * ★ PD2324J 适配（相对上游 99491 / 17.3.5.8 的唯一门槛改动）：
     *   上游把 model=V2359A / device=PD2309 / incremental=261204204332 写死，
     *   本机是 PD2324J / PD2324J_A_17.3.6.11.W10.V000L1，incremental 用户未提供，
     *   若照搬会 100% fail-closed 把「一键临时 Root」挡死。
     *   这里改成：内核串是唯一硬门槛（决定 99491/symbols/wacom 资产能不能用），
     *   机型与 incremental 只做展示 + warning，留空即不硬校验。
     *   需要恢复严格模式时，把下面三个常量填成 `adb shell getprop` 读到的实机值即可。
     */
    static final String TARGET_MODEL = "";         // ro.product.model
    static final String TARGET_DEVICE = "";        // ro.product.device
    static final String BUILD_INCREMENTAL = "";    // ro.build.version.incremental
    static final String TARGET_FIRMWARE = "PD2324J_A_17.3.6.11.W10.V000L1";
    static final String TARGET_DEVICE_LABEL = "vivo X100S Pro / PD2324J";

    /**
     * ★★ v1.1.0 标定闸门 —— 修「重启多少次都是 leak 未拿到 KASLR slide」。
     *
     * 根因（已核对上游 C 源码，不是竞态、不是重启能解决的）：
     *   src/target.h   TIMER_SITE_LOW21 0x1a1758 / TIMER_SITE_STATIC 0xffffffc0081a1758
     *                  TIMER_ALLOC 0x108 / TIMER_BURST 512
     *   src/trace.c:359 calibrate_slide() 要求 kmem_cache_alloc 记录的
     *                  (site & 0x1fffff) == TIMER_SITE_LOW21 且 bytes_req/alloc == 0x108；
     *                  找不到就打印 "timer call site not found (timers=512)"。
     *   这些常量是 17.3.5.8 内核镜像里 do_timer_create 内 kmem_cache_alloc 调用点的
     *   链接时地址（do_timer_create=0xffffffc0081a16b0，site=+0xa8）。
     *   本机 17.3.6.11 是另一份内核镜像：同 uname -r，但 .text 布局、调用点 low21、
     *   对象大小、113778 个符号地址全不同 → 必然 512 个 timer 全不匹配。
     *
     * v1.0.0 只校验内核串就给 verdict=ready，是**假就绪**：环境检查打勾、资产打勾，
     * 到第 4 步才失败，还提示"可重启后再试"，把人引向无效重启。
     * v1.1.0 改成 fail-closed：资产对应构建与本机实读值不一致 → blocked，
     * 中文原因直接指出需要现场标定，并禁止跑内核写原语（避免写偏 panic）。
     */
    static final String ASSET_MODEL = "V2359A";
    static final String ASSET_DEVICE = "PD2309";
    static final String ASSET_INCREMENTAL = "261204204332";
    static final String ASSET_BUILD_TAG = "x100s-17.3.5.8";
    static final String ASSET_TIMER_SITE_LOW21 = "0x1a1758";
    static final boolean CALIBRATION_REQUIRED = true;
    static final String MANAGER_PKG = Paths.MANAGER_PKG;

    /** asset path, target path, octal mode, sha256 */
    private static final String[][] ASSETS = {
            {"99491/ksh.sh", Paths.KSH, "755",
                    "5c1c2bfb0de20d5a4ca39003476fc89b3220739e2552cd6656d314f87113d502"},
            {"99491/modwalk", Paths.MODWALK, "755",
                    "2e587984425f2396b5a568a815cb0f9bb9a724309069c1ed1adf3701361703e7"},
            {"99491/rdtest", Paths.RDTEST, "755",
                    "59c5dfef73b0ed4d4bdd3e54441245914b9019e0cd69bd1ce7f2cbffd08c199b"},
            {"99491/w4n", Paths.W4N, "755",
                    "a1091c0bc46945a118b1380ba2865c21696d518594a07052b80ccb3b99f87c0a"},
            {"99491/x100s-post.dex", Paths.POST_DEX, "644",
                    "a942567013ddcc8aed30fc273c39107bbb65836989e23812a82b9297025a1797"},
            {"99491/local_hal_server.sh", Paths.HAL_SERVER, "755",
                    "efb9d4684558244b6b2f9268628a34caf13f13a1b4a2f26e91f50cc0ba3c2f9f"},
            {"99491/insmodp", Paths.INSMODP, "755",
                    "e722cc7ac1b8f813f9fe64156741b947ecfcebd38e38aefae590b333d22e3fea"},
            {"99491/symbols-17.3.5.8.txt", Paths.SYMBOLS, "644",
                    "ca09aa8df56f351272f6a6dbf78874256d0135b5dd5376a1c5c18e94666991dd"},
            {"99491/nomount.ko", Paths.NOMOUNT_KO, "644",
                    "a92c9f269f7827613849d5fce5b8863fc7b93f9b1b4709e9c2f7469b86f0b9a2"},
            {"99491/susfs_guard_lkm-android14-6.1.ko", Paths.SUSFS_KO, "644",
                    "1af203b71a7357148697b07166ff754b2e08d56974cfc4dae4f3d418043687ba"},
            {"99491/susfs_insmod", Paths.SUSFS_INSMOD, "755",
                    "9b841f03759049e48bc2cdb0d403386788f9fe63ad4f50df695fee1d9bc4cda8"},
            {"99491/load-susfs.sh", Paths.LOAD_SUSFS, "755",
                    "1c1ec5c9217373cc4ff131cc4890b3b4529dc2893c78a3f1252c20672f99da12"},
            {"99491/wacom-x100s-17.3.5.8", Paths.WACOM, "755",
                    "0ce2069bd79928979f6f35515630d8c9abe0b1f410c0481451df3dd486ed3a78"}
    };

    private static String managerScanStamp = "";
    private static ManagerScanner.Result managerScanCache;
    private static String managerKoStamp = "";
    private static byte[] managerKoCache;

    static Context appContext(Context context) throws Exception {
        if (context != null && BuildConfig.APPLICATION_ID.equals(context.getPackageName())) {
            return context;
        }
        if (context == null) throw new IllegalStateException("no Context");
        Context app = context.createPackageContext(BuildConfig.APPLICATION_ID, 0);
        if (app == null) throw new IllegalStateException("no app context");
        return app;
    }

    static String field(String text, String key) {
        if (text == null) return "";
        for (String line : text.split("\n")) {
            int eq = line.indexOf('=');
            if (eq > 0 && line.substring(0, eq).trim().equals(key)) {
                return line.substring(eq + 1).trim();
            }
        }
        return "";
    }

    // ---------------------------------------------------------------- install

    private static InputStream openAsset(Context app, String name) throws IOException {
        try {
            return app.getAssets().open(name);
        } catch (IOException first) {
            try (ZipFile zf = new ZipFile(app.getApplicationInfo().sourceDir)) {
                ZipEntry ent = zf.getEntry("assets/" + name);
                if (ent == null) throw first;
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                try (InputStream in = zf.getInputStream(ent)) {
                    copy(in, bos);
                }
                return new ByteArrayInputStream(bos.toByteArray());
            }
        }
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[1 << 16];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
    }

    private static void copyAsset(Context app, String asset, String target, String mode)
            throws Exception {
        File tmp = new File(target + ".new");
        try (InputStream in = openAsset(app, asset);
             OutputStream out = new FileOutputStream(tmp)) {
            copy(in, out);
        }
        Os.chmod(tmp.getAbsolutePath(), Integer.parseInt(mode, 8));
        try {
            Os.rename(tmp.getAbsolutePath(), target);
        } catch (Throwable t) {
            if (!tmp.renameTo(new File(target))) throw new IOException("rename failed: " + target);
        }
    }

    static String sha256File(String path) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new FileInputStream(path)) {
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        }
        StringBuilder sb = new StringBuilder();
        for (byte b : md.digest()) sb.append(String.format(Locale.US, "%02x", b & 0xff));
        return sb.toString();
    }

    static String install(Context context) throws Exception {
        Shell.mkdirs();
        Context app = appContext(context);
        int n = 0;
        for (String[] a : ASSETS) {
            copyAsset(app, a[0], a[1], a[2]);
            String got = sha256File(a[1]);
            if (!got.equals(a[3])) {
                throw new IOException("sha256 mismatch: " + a[1] + " got=" + got);
            }
            n++;
        }
        Shell.appendLog("install ok: assets=" + n);
        return "ok assets=" + n;
    }

    // ---------------------------------------------------------------- manager

    private static String packagePath(String pkg) {
        Proc.Out out = Proc.shell("pm path " + pkg + " 2>&1", 10_000L);
        List<String> paths = new ArrayList<>();
        if (out.output != null) {
            for (String line : out.output.split("\n")) {
                line = line.trim();
                if (line.startsWith("package:")) paths.add(line.substring(8));
            }
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < paths.size(); i++) {
            if (i > 0) sb.append(':');
            sb.append(paths.get(i));
        }
        return sb.toString();
    }

    private static List<String> splitApks(String joined) {
        List<String> apks = new ArrayList<>();
        for (String p : joined.split(":")) if (!p.isEmpty()) apks.add(p);
        return apks;
    }

    private static String managerFailure(String pkg, ManagerScanner.Result scan) {
        if (scan.apkOpened == 0) return pkg + " 无法打开 APK（未安装或无权限）";
        return pkg + " 的 APK 里没有找到 ksud（尝试 " + scan.apkOpened + " 个，失败 " + scan.apkFailed + "）";
    }

    private static String managerStamp(List<String> apks) {
        StringBuilder sb = new StringBuilder();
        for (String path : apks) {
            File file = new File(path);
            sb.append(path).append('|').append(file.length()).append('|')
                    .append(file.lastModified()).append(';');
        }
        return sb.toString();
    }

    private static synchronized ManagerScanner.Result scanManagerCached(
            List<String> apks, String stamp) {
        if (stamp.equals(managerScanStamp) && managerScanCache != null) {
            return managerScanCache;
        }
        ManagerScanner.Result scan = ManagerScanner.find(apks);
        managerScanStamp = stamp;
        managerScanCache = scan;
        managerKoStamp = "";
        managerKoCache = null;
        return scan;
    }

    private static synchronized byte[] extractManagerKoCached(byte[] lib, String stamp) {
        if (stamp.equals(managerKoStamp) && managerKoCache != null) return managerKoCache;
        byte[] ko = extractEmbeddedKo(lib);
        if (ko != null) {
            managerKoStamp = stamp;
            managerKoCache = ko;
        }
        return ko;
    }

    static String inspectManager(String pkg) {
        if (pkg == null || !pkg.matches("[A-Za-z0-9._]+")) return "error 非法包名：" + pkg;
        String joined = packagePath(pkg);
        if (joined.isEmpty()) return "error 未安装应用：" + pkg;
        List<String> apks = splitApks(joined);
        String stamp = managerStamp(apks);
        ManagerScanner.Result scan = scanManagerCached(apks, stamp);
        if (scan.candidate == null) return "error " + managerFailure(pkg, scan);
        return "ok " + pkg + " ksud=" + scan.candidate.data.length
                + " source=" + scan.candidate.source + " ko=deferred";
    }

    static String stageManager(String pkg) throws Exception {
        if (pkg == null || !pkg.matches("[A-Za-z0-9._]+")) throw new IllegalArgumentException("非法包名: " + pkg);
        String joined = packagePath(pkg);
        if (joined.isEmpty()) throw new IOException("未安装应用：" + pkg);
        List<String> apks = splitApks(joined);
        String stamp = managerStamp(apks);
        ManagerScanner.Result scan = scanManagerCached(apks, stamp);
        if (scan.candidate == null) throw new IOException(managerFailure(pkg, scan));
        byte[] lib = scan.candidate.data;
        byte[] ko = extractManagerKoCached(lib, stamp);
        if (ko == null) throw new IOException(pkg + " 的 ksud 里没有 6.1 版 kernelsu.ko");
        Shell.mkdirs();
        writeFile(Paths.KSUD, lib, 0755);
        writeFile(Paths.BASE_KO, ko, 0644);
        Shell.writeText(Paths.PKG_PTR, pkg + "\n");
        Shell.writeText(Paths.KSUD_PTR, Paths.KSUD + "\n");
        Proc.Out ver = Proc.shell(Shell.quote(Paths.KSUD) + " --version 2>&1", 10_000L);
        String version = ver.output == null ? "" : ver.output.trim();
        if (version.isEmpty() || !version.contains("uapi:")) {
            throw new IOException("ksud 版本校验失败：" + version);
        }
        Shell.appendLog("stage manager: " + pkg + " ksud=" + lib.length + " ko=" + ko.length);
        return "ok " + pkg + " ksud=" + lib.length + " ko=" + ko.length + " "
                + version.replace('\n', ' ');
    }

    private static void writeFile(String path, byte[] data, int mode) throws Exception {
        File tmp = new File(path + ".new");
        try (OutputStream os = new FileOutputStream(tmp)) { os.write(data); }
        Os.chmod(tmp.getAbsolutePath(), mode);
        try {
            Os.rename(tmp.getAbsolutePath(), path);
        } catch (Throwable t) {
            if (!tmp.renameTo(new File(path))) throw new IOException("rename failed: " + path);
        }
    }

    /**
     * 从 libksud.so 的 rust-embed 压缩资产里扫描 raw-deflate 流，
     * 找内嵌的 kernelsu.ko，并挑选 vermagic 以 6.1. 开头（android14-6.1）的那一个。
     */
    static byte[] extractEmbeddedKo(byte[] data) {
        java.util.zip.Inflater inf = new java.util.zip.Inflater(true);
        try {
            byte[] head = new byte[8];
            for (int i = 0; i < data.length - 16; i++) {
                inf.reset();
                inf.setInput(data, i, Math.min(data.length - i, 4096));
                int n;
                try {
                    n = inf.inflate(head, 0, 8);
                } catch (java.util.zip.DataFormatException e) {
                    continue;
                }
                if (n < 4 || head[0] != 0x7f || head[1] != 'E' || head[2] != 'L' || head[3] != 'F') continue;
                inf.reset();
                inf.setInput(data, i, data.length - i);
                ByteArrayOutputStream bos = new ByteArrayOutputStream(600_000);
                byte[] buf = new byte[1 << 16];
                try {
                    while (!inf.finished()) {
                        int m = inf.inflate(buf);
                        if (m == 0) break;
                        bos.write(buf, 0, m);
                    }
                } catch (java.util.zip.DataFormatException e) {
                    continue;
                }
                byte[] full = bos.toByteArray();
                if (!containsAscii(full, "kernelsu") || !containsAscii(full, "vermagic=")) continue;
                if (containsAscii(full, "vermagic=6.1.")) return full;
            }
        } finally {
            inf.end();
        }
        return null;
    }

    private static boolean containsAscii(byte[] hay, String needle) {
        byte[] p = needle.getBytes(StandardCharsets.US_ASCII);
        outer:
        for (int i = 0; i + p.length <= hay.length; i++) {
            for (int j = 0; j < p.length; j++) if (hay[i + j] != p[j]) continue outer;
            return true;
        }
        return false;
    }

    // ------------------------------------------------------------ device info

    static String ksuState() {
        String out = Shell.exec("grep -c '^kernelsu ' /proc/modules 2>/dev/null", 5000L).trim();
        return ("0".equals(out) || out.isEmpty()) ? "inactive" : "active";
    }

    static String managerState() {
        String sel = Shell.exec("head -n 1 " + Paths.PKG_PTR + " 2>/dev/null", 5000L).trim();
        return sel.isEmpty() ? "not selected" : sel;
    }

    static String deviceInfo() {
        StringBuilder sb = new StringBuilder();
        sb.append("model=").append(Shell.exec("getprop ro.product.model", 5000L).trim()).append('\n');
        sb.append("device=").append(Shell.exec("getprop ro.product.device", 5000L).trim()).append('\n');
        sb.append("firmware=").append(Shell.exec("getprop ro.build.version.incremental", 5000L).trim()).append('\n');
        sb.append("kernel=").append(Shell.exec("uname -r", 5000L).trim()).append('\n');
        sb.append("selinux=").append(Shell.exec("getenforce", 5000L).trim()).append('\n');
        sb.append("verity=").append(Shell.exec("getprop ro.boot.veritymode", 5000L).trim()).append('\n');
        sb.append("vbmstate=").append(Shell.exec("getprop ro.boot.vbmeta.device_state", 5000L).trim()).append('\n');
        sb.append("ksu=").append(ksuState()).append('\n');
        sb.append("manager=").append(managerState()).append('\n');
        return sb.toString();
    }

    static String preflight() {
        String info = deviceInfo();
        StringBuilder reason = new StringBuilder();   // 硬门槛：不满足则 blocked
        StringBuilder warn = new StringBuilder();     // 提示：不阻断，只是如实标注未验证
        // —— 内核侧硬门槛（决定 99491 链与预编译资产是否可用）——
        if (!RELEASE.equals(field(info, "kernel"))) {
            reason.append("内核不是 ").append(RELEASE).append("；");
        }
        if (!"Enforcing".equals(field(info, "selinux"))) {
            reason.append("SELinux 不是 Enforcing（请重启后重试）；");
        }
        if (!"enforcing".equals(field(info, "verity"))) reason.append("veritymode 不是 enforcing；");
        if (!"locked".equals(field(info, "vbmstate"))) reason.append("vbmeta 不是 locked；");
        if ("active".equals(field(info, "ksu"))) {
            reason.append("kernelsu 已加载（本 boot 已用过；请先重启再试）；");
        }
        // —— 机型门槛：填了常量才硬校验，否则只提示 ——
        String model = field(info, "model"), device = field(info, "device");
        String incr = field(info, "firmware");
        if (!TARGET_MODEL.isEmpty() && !TARGET_MODEL.equals(model)) {
            reason.append("model 不是 ").append(TARGET_MODEL).append("；");
        }
        if (!TARGET_DEVICE.isEmpty() && !TARGET_DEVICE.equals(device)) {
            reason.append("device 不是 ").append(TARGET_DEVICE).append("；");
        }
        if (!BUILD_INCREMENTAL.isEmpty() && !BUILD_INCREMENTAL.equals(incr)) {
            reason.append("incremental 不是 ").append(BUILD_INCREMENTAL).append("；");
        }
        // —— 未验证固件的如实提示 ——
        warn.append("target=").append(TARGET_DEVICE_LABEL).append(" / ").append(TARGET_FIRMWARE)
                .append("；内核=").append(RELEASE).append("；");
        if (TARGET_MODEL.isEmpty() && TARGET_DEVICE.isEmpty() && BUILD_INCREMENTAL.isEmpty()) {
            warn.append("机型/incremental 未硬校验（本机实读值见下方 device/firmware）；");
        }
        warn.append("上游资产来自 17.3.5.8 同内核串构建，本固件 17.3.6.11 未经上游真机验证；");
        warn.append("若 probe/leak 或 slide 异常，普通重启即可回到干净状态，不要同一 boot 重跑。");
        // —— ★ v1.1.0 标定闸门（fail-closed）——
        boolean uncalibrated = CALIBRATION_REQUIRED
                && (TARGET_MODEL.isEmpty() || TARGET_DEVICE.isEmpty()
                    || BUILD_INCREMENTAL.isEmpty()
                    || !ASSET_BUILD_TAG.equals("pd2324j-17.3.6.11"));
        if (uncalibrated) {
            reason.append("本机固件未标定：APK 内 13 个资产与 wacom 二进制按 ")
                    .append(ASSET_BUILD_TAG).append("（").append(ASSET_MODEL).append("/")
                    .append(ASSET_DEVICE).append("/").append(ASSET_INCREMENTAL)
                    .append("）编译；本机实读 model=").append(model)
                    .append(" device=").append(device).append(" incremental=").append(incr)
                    .append("。内核串相同但内核镜像不同，TIMER_SITE_LOW21=")
                    .append(ASSET_TIMER_SITE_LOW21)
                    .append(" 与本机 do_timer_create 调用点不匹配；重启无效、重试无效，")
                    .append("需从本机 OTA/boot.img 现场标定后重编译 wacom；");
        }
        String verdict = (reason.length() == 0) ? "ready" : "blocked";
        return "verdict=" + verdict + "\nreason=" + reason + "\nwarning=" + warn
                + "\ncalibration=" + (uncalibrated ? "required" : "ready")
                + "\nasset_build=" + ASSET_BUILD_TAG + " / " + ASSET_MODEL + " / "
                + ASSET_DEVICE + " / " + ASSET_INCREMENTAL
                + "\nasset_timer_site_low21=" + ASSET_TIMER_SITE_LOW21
                + "\nasset_symbols=symbols-17.3.5.8.txt (113778 行)"
                + "\n" + info;
    }

    // ------------------------------------------------------------ probe / leak

    static String probe() {
        return Shell.exec(Paths.WACOM + " probe 2>&1", 30_000L);
    }

    static String leak() {
        String first = Shell.exec(Paths.WACOM + " leak --cpu 0 2>&1", 60_000L);
        if (first.contains("slide=0x")) return first;
        String second = Shell.exec(Paths.WACOM + " leak --cpu 0 2>&1", 60_000L);
        return first + "\n--- retry ---\n" + second;
    }

    // ------------------------------------------------------------------ makeKo

    private static long u64(byte[] b, int off) {
        return ByteBuffer.wrap(b, off, 8).order(ByteOrder.LITTLE_ENDIAN).getLong();
    }

    private static int u32(byte[] b, int off) {
        return ByteBuffer.wrap(b, off, 4).order(ByteOrder.LITTLE_ENDIAN).getInt();
    }

    private static int u16(byte[] b, int off) {
        return ByteBuffer.wrap(b, off, 2).order(ByteOrder.LITTLE_ENDIAN).getShort() & 0xffff;
    }

    private static void putU64(byte[] b, int off, long v) {
        ByteBuffer.wrap(b, off, 8).order(ByteOrder.LITTLE_ENDIAN).putLong(v);
    }

    private static void putU16(byte[] b, int off, int v) {
        ByteBuffer.wrap(b, off, 2).order(ByteOrder.LITTLE_ENDIAN).putShort((short) (v & 0xffff));
    }

    private static byte[] readAll(String path) throws IOException {
        File f = new File(path);
        byte[] buf = new byte[(int) f.length()];
        try (InputStream in = new FileInputStream(f)) {
            int off = 0;
            while (off < buf.length) {
                int n = in.read(buf, off, buf.length - off);
                if (n < 0) break;
                off += n;
            }
            if (off != buf.length) throw new IOException("short read: " + path);
        }
        return buf;
    }

    private static HashMap<String, Long> loadSymbols(String path) throws IOException {
        HashMap<String, Long> map = new HashMap<>(262144);
        try (BufferedReader br = new BufferedReader(
                new java.io.InputStreamReader(new FileInputStream(path), StandardCharsets.US_ASCII))) {
            String line;
            while ((line = br.readLine()) != null) {
                String[] p = line.trim().split("\\s+");
                if (p.length < 3) continue;
                try {
                    long addr = Long.parseUnsignedLong(p[0], 16);
                    if (!map.containsKey(p[2])) map.put(p[2], addr);
                } catch (NumberFormatException ignored) {}
            }
        }
        return map;
    }

    static String makeKo(String slide) throws Exception {
        String s = (slide == null) ? "" : slide.trim().toLowerCase(Locale.US);
        if (s.startsWith("0x")) s = s.substring(2);
        if (s.isEmpty() || !s.matches("[0-9a-f]{1,10}")) throw new IOException("非法 slide: " + slide);
        long slideVal = Long.parseUnsignedLong(s, 16);
        if ((slideVal % 0x200000L) != 0 || slideVal > 0x3F00000000L) {
            throw new IOException("slide 不合法: " + slide);
        }

        byte[] ko = readAll(Paths.BASE_KO);
        HashMap<String, Long> syms = loadSymbols(Paths.SYMBOLS);
        long shoff = u64(ko, 0x28);
        int shentsize = u16(ko, 0x3A);
        int shnum = u16(ko, 0x3C);
        int shstrndx = u16(ko, 0x3E);

        int symIdx = -1;
        for (int i = 0; i < shnum; i++) {
            int h = (int) (shoff + (long) i * shentsize);
            if (u32(ko, h + 4) == 2) { symIdx = i; break; }
        }
        if (symIdx < 0) throw new IOException("no symtab in ko");
        int symH = (int) (shoff + (long) symIdx * shentsize);
        long symOff = u64(ko, symH + 0x18);
        long symSize = u64(ko, symH + 0x20);
        int link = u32(ko, symH + 0x28);
        long entSize = u64(ko, symH + 0x38);
        if (entSize == 0) entSize = 24;
        int strH = (int) (shoff + (long) link * shentsize);
        long strOff = u64(ko, strH + 0x18);
        long strSize = u64(ko, strH + 0x20);

        int total = 0, patched = 0, missing = 0;
        int count = (int) (symSize / entSize);
        for (int i = 0; i < count; i++) {
            int off = (int) (symOff + (long) i * entSize);
            int stName = u32(ko, off);
            int stShndx = u16(ko, off + 6);
            if (stShndx != 0) continue;
            int e = stName;
            while ((strOff + e) < (strOff + strSize) && ko[(int) (strOff + e)] != 0) e++;
            String name = new String(ko, (int) strOff + stName, e - stName, StandardCharsets.US_ASCII);
            if (name.isEmpty()) continue;
            total++;
            Long addr = syms.get(name);
            if (addr == null) { missing++; continue; }
            long value = addr + slideVal;
            putU64(ko, off + 8, value);
            putU16(ko, off + 6, 0xFFF1);
            patched++;
        }

        // locate .modinfo via shstrtab
        int shstrH = (int) (shoff + (long) shstrndx * shentsize);
        long shstrOff = u64(ko, shstrH + 0x18);
        long shstrSize = u64(ko, shstrH + 0x20);
        int modIdx = -1;
        for (int i = 0; i < shnum; i++) {
            int h = (int) (shoff + (long) i * shentsize);
            int nameOff = u32(ko, h);
            int e = nameOff;
            while ((shstrOff + e) < (shstrOff + shstrSize) && ko[(int) (shstrOff + e)] != 0) e++;
            String sn = new String(ko, (int) shstrOff + nameOff, e - nameOff, StandardCharsets.US_ASCII);
            if (".modinfo".equals(sn)) { modIdx = i; break; }
        }
        if (modIdx < 0) throw new IOException("no .modinfo in ko");
        int modH = (int) (shoff + (long) modIdx * shentsize);
        long modOff = u64(ko, modH + 0x18);
        long modSize = u64(ko, modH + 0x20);

        ByteArrayOutputStream entries = new ByteArrayOutputStream();
        List<byte[]> list = new ArrayList<>();
        int cursor = (int) modOff;
        int end = (int) (modOff + modSize);
        int start = cursor;
        for (int i = cursor; i <= end; i++) {
            if (i == end || ko[i] == 0) {
                int len = i - start;
                if (len > 0) {
                    byte[] ent = new byte[len];
                    System.arraycopy(ko, start, ent, 0, len);
                    list.add(ent);
                }
                start = i + 1;
            }
        }
        int nVerm = 0;
        for (int i = 0; i < list.size(); i++) {
            byte[] e = list.get(i);
            if (startsWith(e, "vermagic=")) {
                byte[] z = e.clone();
                z[0] = 'z';
                z[1] = 'e';
                z[2] = 'r';
                list.set(i, z);
                nVerm++;
            }
        }
        if (nVerm != 1) throw new IOException("unexpected vermagic entries: " + nVerm);
        byte[] newVerm = ("vermagic=" + RELEASE + VERMAGIC_SUFFIX).getBytes(StandardCharsets.US_ASCII);
        list.add(newVerm);
        for (byte[] e : list) { entries.write(e); entries.write(0); }
        byte[] blob = entries.toByteArray();

        int newOff = (ko.length + 7) & ~7;
        byte[] out = new byte[newOff + blob.length];
        System.arraycopy(ko, 0, out, 0, ko.length);
        System.arraycopy(blob, 0, out, newOff, blob.length);
        putU64(out, modH + 0x18, newOff);
        putU64(out, modH + 0x20, blob.length);

        File tmp = new File(Paths.FINAL_KO + ".new");
        try (OutputStream os = new FileOutputStream(tmp)) { os.write(out); }
        Os.chmod(tmp.getAbsolutePath(), 0644);
        try {
            Os.rename(tmp.getAbsolutePath(), Paths.FINAL_KO);
        } catch (Throwable t) {
            if (!tmp.renameTo(new File(Paths.FINAL_KO))) throw new IOException("rename failed");
        }
        String msg = "ok patched=" + patched + " missing=" + missing + " total=" + total
                + " slide=0x" + s;
        Shell.appendLog("makeKo: " + msg);
        if (missing > 0) throw new IOException("missing symbols: " + missing);
        return msg;
    }

    private static boolean startsWith(byte[] b, String prefix) {
        byte[] p = prefix.getBytes(StandardCharsets.US_ASCII);
        if (b.length < p.length) return false;
        for (int i = 0; i < p.length; i++) if (b[i] != p[i]) return false;
        return true;
    }

    // ---------------------------------------------------------------- chain

    static String runChain() {
        Proc.Out out = Proc.shell(Paths.WACOM + " run --cpu 0 --spray 4096 2>&1", 200_000L);
        String text = out.output == null ? "" : out.output;
        if (out.timedOut) text += "\n[timeout]";
        return text;
    }

    static String lateLoad() {
        StringBuilder script = new StringBuilder();
        script.append("FLOG='features successfully|No features to apply|init_features failed|late-load failed'\n")
                .append("B=$(logcat -d -t 1000 2>/dev/null | grep -Ec \"$FLOG\"); B=${B:-0}\n")
                .append("KSUD=").append(Shell.quote(Paths.KSUD)).append('\n')
                .append("\"$KSUD\" late-load --allow-shell --package-name \"\"; RC=$?\n")
                .append("echo \"[ksu] handoff late-load rc=$RC\"\n")
                .append("i=0; N=$B\n")
                .append("while [ $i -lt 75 ]; do\n")
                .append("  N=$(logcat -d -t 1000 2>/dev/null | grep -Ec \"$FLOG\"); N=${N:-0}\n")
                .append("  FV1=$(\"$KSUD\" feature get shell_su_adb_only 2>/dev/null | grep -i '^Value:' | awk '{print $2}')\n")
                .append("  if [ \"$N\" -gt \"$B\" ] || [ \"$FV1\" = \"1\" ]; then break; fi\n")
                .append("  sleep 0.2; i=$((i+1))\n")
                .append("done\n")
                .append("echo \"[ksu] feature-init wait=$i baseline=$B current=$N\"\n")
                .append("if [ \"$N\" -le \"$B\" ]; then sleep 5; fi\n")
                .append("i=0; FV=\n")
                .append("while [ $i -lt 25 ]; do\n")
                .append("  \"$KSUD\" feature set shell_su_adb_only 0 >/dev/null 2>&1\n")
                .append("  FV=$(\"$KSUD\" feature get shell_su_adb_only 2>/dev/null | grep -i '^Value:' | awk '{print $2}')\n")
                .append("  [ \"$FV\" = \"0\" ] && break\n")
                .append("  sleep 0.2; i=$((i+1))\n")
                .append("done\n")
                .append("sleep 0.5\n")
                .append("FG=$(\"$KSUD\" feature get shell_su_adb_only 2>&1)\n")
                .append("FV2=$(printf '%s\\n' \"$FG\" | grep -i '^Value:' | awk '{print $2}')\n")
                .append("echo \"[ksu] feature shell_su_adb_only=${FV2:-${FV:-unknown}} (after late-load)\"\n")
                .append("if [ \"$FV2\" = \"0\" ] || printf '%s\\n' \"$FG\" | grep -q 'not supported'; then\n")
                .append("  echo '[ksu] handoff_result=ok'\n")
                .append("else\n")
                .append("  echo '[ksu] handoff_result=error'\n")
                .append("fi\n")
                .append("echo \"[ksu] enforce=$(getenforce)\"\n");
        return rootExec(script.toString(), 50_000L);
    }

    static String loadSusfs() {
        return rootExec("sh " + Shell.quote(Paths.LOAD_SUSFS) + " 2>&1\n", 90_000L);
    }

    private static final String ROOT_BEGIN_MARKER = "__X100S_ROOT_BEGIN__";
    private static final String ROOT_RC_MARKER = "__X100S_ROOT_RC__";
    private static volatile Boolean debugSuUsable;

    private static String rootExec(String script, long timeoutMs) {
        String wrapped = "echo " + ROOT_BEGIN_MARKER + "\n" + script
                + "\necho " + ROOT_RC_MARKER + "=$?\n";
        String viaDebugSu = debugSu(wrapped, timeoutMs);
        if (viaDebugSu.contains(ROOT_BEGIN_MARKER)) {
            debugSuUsable = Boolean.TRUE;
            return viaDebugSu;
        }
        if (viaDebugSu.contains("[timeout]")) return viaDebugSu;

        debugSuUsable = Boolean.FALSE;
        Proc.Out su = Proc.shell("su -c " + Shell.quote(wrapped) + " 2>&1", timeoutMs);
        String fallback = su.output == null ? "" : su.output.trim();
        if (su.timedOut) fallback += "\n[timeout]";
        if (viaDebugSu.trim().isEmpty()) return "[su fallback]\n" + fallback;
        return "debug-su> " + viaDebugSu + "\n[su fallback]\n" + fallback;
    }

    static String debugSu(String script, long timeoutMs) {
        String cmd = "printf '%s\\n' " + Shell.quote(script)
                + " | " + Shell.quote(Paths.KSUD) + " debug su 2>&1";
        Proc.Out out = Proc.shell(cmd, timeoutMs);
        String text = out.output == null ? "" : out.output.trim();
        if (out.timedOut) text += "\n[timeout]";
        return text;
    }

    static String verifyRoot() {
        StringBuilder sb = new StringBuilder();
        sb.append("[modules]\n")
                .append(Shell.exec("grep -i '^kernelsu ' /proc/modules 2>/dev/null", 5000L)).append('\n');
        sb.append("[susfs]\n")
                .append(Shell.exec("grep -i '^susfs_guard_lkm ' /proc/modules 2>/dev/null", 5000L)).append('\n');
        sb.append("[su]\n")
                .append(rootExec("id\ncat /proc/self/attr/current\necho\ngetenforce", 20_000L)).append('\n');
        sb.append("[feature]\n")
                .append(Shell.exec(Shell.quote(Paths.KSUD)
                        + " feature get shell_su_adb_only 2>&1 | head -n 8",
                        10_000L)).append('\n');
        sb.append("[info]\n")
                .append(Shell.exec(Shell.quote(Paths.KSUD) + " debug info 2>&1 | head -n 30", 30_000L)).append('\n');
        sb.append("[ver]\n")
                .append(Shell.exec(Shell.quote(Paths.KSUD) + " debug version 2>&1 | head -n 3", 30_000L)).append('\n');
        return sb.toString();
    }

    static boolean verifyPassed(String out) {
        if (out == null) return false;
        boolean module = Pattern.compile("(?m)^kernelsu\\s+\\d+").matcher(out).find();
        boolean root = Pattern.compile("(?m)^uid=0(?:\\(root\\))?(?:\\s|$)").matcher(out).find();
        boolean context = out.contains("u:r:ksu:s0");
        boolean enforcing = Pattern.compile("(?m)(?:^|\\s)Enforcing\\s*$").matcher(out).find();
        return module && root && context && enforcing;
    }

    static String runShell(String command, int timeoutSec) {
        if (command == null || command.trim().isEmpty()) return "";
        long timeout = Math.max(1, Math.min(timeoutSec, 300)) * 1000L;
        return Shell.exec(command, timeout);
    }

    static String runRoot(String command, int timeoutSec) {
        if (command == null || command.trim().isEmpty()) return "";
        if (!"active".equals(ksuState())) return "error KernelSU 未加载，先执行一键临时 Root";
        long timeout = Math.max(1, Math.min(timeoutSec, 300)) * 1000L;
        if (Boolean.TRUE.equals(debugSuUsable)) return debugSu(command, timeout);
        if (Boolean.FALSE.equals(debugSuUsable)) {
            return Shell.exec("su -c " + Shell.quote(command) + " 2>&1", timeout);
        }
        return rootExec(command, timeout);
    }

    static String launchManager(String packageName) {
        if (packageName == null || !packageName.matches("[A-Za-z0-9._]+")) {
            return "error 非法包名";
        }
        Shell.exec("am force-stop " + packageName + " 2>/dev/null", 5000L);
        Proc.Out out = Proc.shell("monkey -p " + packageName
                + " -c android.intent.category.LAUNCHER 1 2>&1", 15_000L);
        String output = out.output == null ? "" : out.output.trim();
        String lower = output.toLowerCase(Locale.US);
        if (out.timedOut) {
            return "error 打开管理器超时" + (output.isEmpty() ? "" : "：" + output);
        }
        if (!out.ok() || lower.contains("no activities found")
                || lower.contains("monkey aborted")
                || lower.contains("unable to resolve intent")) {
            return "error 打开管理器失败" + (output.isEmpty() ? "" : "：" + output);
        }
        return output.isEmpty() ? "ok" : output;
    }

    static String rebootDevice() {
        String out = Shell.exec("svc power reboot 2>&1", 10_000L);
        if (out.toLowerCase(Locale.US).contains("error") || out.isEmpty()) {
            out += "\n" + Shell.exec("reboot 2>&1", 10_000L);
        }
        return out;
    }

    static String cleanRootTraces() {
        if (!"active".equals(ksuState())) return "error KernelSU 未加载，无法清理\nresult=error";
        StringBuilder script = new StringBuilder("ok=0; fail=0\nfor p in");
        for (String p : Paths.ROOT_TRACE_PATHS) script.append(' ').append(Shell.quote(p));
        script.append("; do\n")
                .append("  if [ -e \"$p\" ] || [ -L \"$p\" ]; then rm -rf -- \"$p\" 2>/dev/null; fi\n")
                .append("  if [ -e \"$p\" ] || [ -L \"$p\" ]; then echo \"FAIL $p\"; fail=$((fail+1)); ")
                .append("else echo \"OK $p\"; ok=$((ok+1)); fi\n")
                .append("done\n")
                .append("echo \"clean_ok=$ok clean_fail=$fail\"\n")
                .append("echo CLEAN_DONE\n");
        String text = rootExec(script.toString(), 30_000L);
        boolean ok = text.contains("CLEAN_DONE") && text.contains("clean_fail=0");
        return text + "\nresult=" + (ok ? "ok" : "error");
    }
}

