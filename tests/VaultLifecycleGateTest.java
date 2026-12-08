import com.neon.notes.VaultLifecycleGate;

/** JVM checks for process visibility, lock tickets, and stale authentication results. */
public final class VaultLifecycleGateTest {
    private static int passed;
    private static int failed;

    private static void check(String name, boolean ok) {
        if (ok) { passed++; System.out.println("PASS  " + name); }
        else { failed++; System.out.println("FAIL  " + name); }
    }

    public static void main(String[] args) {
        VaultLifecycleGate gate = new VaultLifecycleGate();
        check("new process starts outside foreground", !gate.isForeground());
        check("new process cannot authenticate before resume", gate.beginAuthentication() == VaultLifecycleGate.NO_TICKET);

        gate.onForeground();
        long auth = gate.beginAuthentication();
        check("foreground allows authentication token", gate.accepts(auth));

        long lock = gate.requestLock();
        check("background starts a lock ticket", lock != VaultLifecycleGate.NO_TICKET);
        check("background invalidates in-flight auth", !gate.accepts(auth));
        check("lock remains pending after immediate return", gate.isLockPending());
        check("no new authentication during flush-and-lock", gate.beginAuthentication() == VaultLifecycleGate.NO_TICKET);
        check("second lifecycle event does not start a competing lock", gate.requestLock() == VaultLifecycleGate.NO_TICKET);

        gate.onForeground();
        check("foreground return does not cancel pending lock", gate.isLockPending());
        check("pending lock still rejects authentication", gate.beginAuthentication() == VaultLifecycleGate.NO_TICKET);
        check("wrong generation cannot complete lock", !gate.completeLock(lock + 1));
        check("owner completes lock", gate.completeLock(lock));
        check("completed lock clears pending state", !gate.isLockPending());
        check("old authentication stays stale after lock", !gate.accepts(auth));

        long freshAuth = gate.beginAuthentication();
        check("new foreground authentication receives fresh token", gate.accepts(freshAuth) && freshAuth != auth);

        // Activity configuration recreation deliberately does not request a lock.
        gate.onForeground();
        check("configuration recreation can retain current lifecycle token", gate.accepts(freshAuth));

        long screenOff = gate.requestLock();
        check("screen-off uses same invalidating lock path", screenOff != VaultLifecycleGate.NO_TICKET && !gate.accepts(freshAuth));
        check("screen-off lock completes", gate.completeLock(screenOff));

        VaultLifecycleGate restarted = new VaultLifecycleGate();
        restarted.onForeground();
        long afterRestart = restarted.beginAuthentication();
        check("process recreation has no inherited authenticated token", restarted.accepts(afterRestart) && afterRestart != freshAuth);

        System.out.println("VaultLifecycleGateTest: " + passed + " passed, " + failed + " failed");
        if (failed != 0) System.exit(1);
    }
}
