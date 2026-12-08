package com.neon.notes;

/**
 * Small process-local gate for Vault authentication callbacks and lifecycle locks.
 * It contains no Android objects or key material so its race rules can be tested on the JVM.
 */
public final class VaultLifecycleGate {
    public static final long NO_TICKET = -1L;

    private long generation;
    private boolean foreground;
    private boolean lockPending;

    /** The UI may capture this value when starting an authentication request. */
    public synchronized long beginAuthentication() {
        return foreground && !lockPending ? generation : NO_TICKET;
    }

    /** A result is usable only if it belongs to the current foreground lifecycle. */
    public synchronized boolean accepts(long ticket) {
        return ticket != NO_TICKET && foreground && !lockPending && ticket == generation;
    }

    /** Called from Activity.onResume. It does not undo a lock already in progress. */
    public synchronized void onForeground() {
        foreground = true;
    }

    /** Invalidates all older authentication results and starts one serialized lock operation. */
    public synchronized long requestLock() {
        if (lockPending) return NO_TICKET;
        generation++;
        lockPending = true;
        foreground = false;
        return generation;
    }

    /** Completes only the lock operation that owns this generation. */
    public synchronized boolean completeLock(long ticket) {
        if (!lockPending || ticket == NO_TICKET || ticket != generation) return false;
        lockPending = false;
        return true;
    }

    public synchronized boolean isLockPending() {
        return lockPending;
    }

    public synchronized boolean isForeground() {
        return foreground;
    }
}
