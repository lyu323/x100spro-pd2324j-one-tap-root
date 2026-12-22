package com.x100s.temproot;

import android.content.Context;

/**
 * 运行在 Shizuku 拉起的 shell 进程（uid 2000, u:r:shell:s0）中。
 * 99491 完整链、按 slide 生成 kernelsu.ko、su 收尾与验证都在这里执行。
 */
public class RootUserService extends IRootService.Stub {
    private final Context context;

    public RootUserService() {
        this(null);
    }

    public RootUserService(Context context) {
        this.context = context;
    }

    @Override public void destroy() {}

    @Override public String install() {
        try { return Toolkit.install(context); }
        catch (Throwable t) { Shell.appendLog("install failed: " + t); return "error " + t; }
    }

    @Override public String deviceInfo() {
        try { return Toolkit.deviceInfo(); }
        catch (Throwable t) { return "error " + t; }
    }

    @Override public String preflight() {
        try { return Toolkit.preflight(); }
        catch (Throwable t) { return "verdict=blocked\nreason=" + t; }
    }

    @Override public String probe() {
        try { return Toolkit.probe(); }
        catch (Throwable t) { return "error " + t; }
    }

    @Override public String leak() {
        try { return Toolkit.leak(); }
        catch (Throwable t) { return "error " + t; }
    }

    @Override public String makeKo(String slide) {
        try { return Toolkit.makeKo(slide); }
        catch (Throwable t) { return "error " + t; }
    }

    @Override public String runChain() {
        try { return Toolkit.runChain(); }
        catch (Throwable t) { return "error " + t; }
    }

    @Override public String lateLoad() {
        try { return Toolkit.lateLoad(); }
        catch (Throwable t) { return "error " + t; }
    }

    @Override public String loadSusfs() {
        try { return Toolkit.loadSusfs(); }
        catch (Throwable t) { return "error " + t; }
    }

    @Override public String verifyRoot() {
        try { return Toolkit.verifyRoot(); }
        catch (Throwable t) { return "error " + t; }
    }

    @Override public String readLog() {
        return TailReader.read(Paths.APP_LOG, 128 * 1024);
    }

    @Override public String readTimerLog() {
        return TailReader.read(Paths.TIMER_LOG, 256 * 1024);
    }

    @Override public String runShell(String command, int timeoutSec) {
        return Toolkit.runShell(command, timeoutSec);
    }

    @Override public String runRoot(String command, int timeoutSec) {
        return Toolkit.runRoot(command, timeoutSec);
    }

    @Override public String rebootDevice() {
        return Toolkit.rebootDevice();
    }

    @Override public String cleanRootTraces() {
        return Toolkit.cleanRootTraces();
    }

    @Override public String launchManager(String packageName) {
        return Toolkit.launchManager(packageName);
    }

    @Override public String inspectManager(String packageName) {
        try { return Toolkit.inspectManager(packageName); }
        catch (Throwable t) { return "error " + t; }
    }

    @Override public String stageManager(String packageName) {
        try { return Toolkit.stageManager(packageName); }
        catch (Throwable t) { return "error " + t; }
    }
}
