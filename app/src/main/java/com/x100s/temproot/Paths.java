package com.x100s.temproot;

/** 99491（17.3.5.8 / 6.1.172）链路唯一的路径真相源。 */
final class Paths {
    private Paths() {}

    static final String HAL_DIR = "/data/local/tmp/tr99491-hal-v2";
    static final String BIN_DIR = "/data/local/tmp/cve99491-x100s-17.3.5.8";
    static final String WACOM = BIN_DIR + "/wacom-runcon";
    static final String KSUD = HAL_DIR + "/ksud";
    static final String INSMODP = HAL_DIR + "/insmodp";
    static final String KSH = HAL_DIR + "/ksh.sh";
    static final String MODWALK = HAL_DIR + "/modwalk";
    static final String RDTEST = HAL_DIR + "/rdtest";
    static final String W4N = HAL_DIR + "/w4n";
    static final String POST_DEX = HAL_DIR + "/x100s-post.dex";
    static final String HAL_SERVER = HAL_DIR + "/local_hal_server.sh";
    static final String SYMBOLS = HAL_DIR + "/symbols.txt";
    static final String BASE_KO = HAL_DIR + "/kernelsu-3.3.2-android14-6.1.ko";
    static final String FINAL_KO = HAL_DIR + "/kernelsu-332-final.ko";
    static final String NOMOUNT_KO = HAL_DIR + "/nomount.ko";
    static final String NOMOUNT_LIVE = HAL_DIR + "/nomount-live.ko";
    static final String SUSFS_KO = HAL_DIR + "/susfs_guard_lkm-android14-6.1.ko";
    static final String SUSFS_INSMOD = HAL_DIR + "/susfs_insmod";
    static final String LOAD_SUSFS = HAL_DIR + "/load-susfs.sh";
    static final String SUSFS_LOG = HAL_DIR + "/susfs_guard-load.log";
    static final String SLIDE = HAL_DIR + "/slide";
    static final String TIMER_LOG = "/data/local/tmp/timer.log";
    static final String STAGE = "/data/local/tmp/ksu_stage.sh";
    static final String PKG_PTR = "/data/local/tmp/su_manager_pkg";
    static final String KSUD_PTR = "/data/local/tmp/ksud_path";
    static final String APP_LOG = HAL_DIR + "/app.log";
    static final String MANAGER_PKG = "me.weishu.kernelsu";

    /** 临时 root 成功后清理的已知痕迹（只清这些固定路径）。 */
    static final String[] ROOT_TRACE_PATHS = {
            "/data/local/rms",
            "/data/local/vdat",
            "/data/local/tmp/timer_last.log",
            "/data/local/tmp/ksu_stage.sh",
            "/data/local/tmp/trshm",
            "/data/local/tmp/root_proof.txt",
            "/data/local/tmp/child_step.txt",
            TIMER_LOG,
            SLIDE,
            FINAL_KO,
            NOMOUNT_LIVE,
            HAL_DIR + "/root",
            PKG_PTR,
            KSUD_PTR
    };
}
