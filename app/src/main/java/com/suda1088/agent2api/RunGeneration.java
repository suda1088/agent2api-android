package com.suda1088.agent2api;

/** Small Android-free lifetime gate. A late callback can never affect a newer run. */
public final class RunGeneration {
    private long generation;
    private boolean active;

    public synchronized long begin() { active = true; return ++generation; }
    public synchronized void cancel() { active = false; ++generation; }
    public synchronized boolean isCurrent(long value) { return active && generation == value; }
}