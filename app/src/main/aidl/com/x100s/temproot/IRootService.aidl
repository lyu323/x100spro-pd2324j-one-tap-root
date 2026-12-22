package com.x100s.temproot;

interface IRootService {
    // Shizuku 框架在用户服务停止时回调（框架保留事务号，勿改）。
    void destroy() = 16777114;

    String install() = 2;
    String deviceInfo() = 3;
    String preflight() = 4;
    String probe() = 5;
    String leak() = 6;
    String makeKo(String slide) = 7;
    String runChain() = 8;
    String lateLoad() = 9;
    String verifyRoot() = 10;
    String readLog() = 11;
    String readTimerLog() = 12;
    String runShell(String command, int timeoutSec) = 13;
    String runRoot(String command, int timeoutSec) = 14;
    String rebootDevice() = 15;
    String cleanRootTraces() = 16;
    String launchManager(String packageName) = 17;
    String inspectManager(String packageName) = 18;
    String stageManager(String packageName) = 19;
    String loadSusfs() = 20;
}
