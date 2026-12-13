package com.suda1088.agent2api;

/** Finite retry budget per explicit user start. Success does not refill it. */
public final class RetryBudget {
    private static final long[] DELAYS = {2000, 5000, 15000, 30000};
    private int used;
    public long nextDelay() { return used < DELAYS.length ? DELAYS[used++] : -1; }
    public int used() { return used; }
    public void reset() { used = 0; }
    public static String exitDescription(int code) {
        if (code == 139) return "原生进程段错误（139）；需要原生日志，重试不能修复根因";
        if (code == 134) return "原生进程中止（134）；需要原生日志";
        if (code == 137) return "进程被 SIGKILL（137）；可能是系统终止，不能仅凭退出码认定内存不足";
        return "进程意外退出（code=" + code + "）";
    }
}