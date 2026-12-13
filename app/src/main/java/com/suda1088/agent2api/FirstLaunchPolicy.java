package com.suda1088.agent2api;

/** Persistent user choice, distinct from the process-local first-run marker. */
public final class FirstLaunchPolicy {
    private FirstLaunchPolicy() {}
    public static boolean shouldStart(boolean hasLaunched, boolean shouldRun, boolean explicitlyStopped) {
        return !shouldRun && !explicitlyStopped && !hasLaunched;
    }
    /** Mark only after the foreground service accepts the start request. */
    public static boolean markAccepted(boolean hasLaunched, boolean startAccepted) {
        return hasLaunched || startAccepted;
    }
    /** A completed, deliberate Stop is remembered; a crash/retryable failure is not. */
    public static boolean markExplicitStop(boolean current, boolean explicitStop) {
        return current || explicitStop;
    }
}