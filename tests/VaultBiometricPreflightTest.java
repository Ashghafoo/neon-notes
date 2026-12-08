package com.neon.notes.vault;

import android.app.Activity;

import com.neon.notes.core.VaultCrypto;
import com.neon.notes.core.VaultCrypto.Header;
import com.neon.notes.vault.VaultBiometric.Availability;

public final class VaultBiometricPreflightTest {
    private static int passed, failed;

    public static void main(String[] args) throws Exception {
        Header plain = VaultCrypto.createVault("preflight test".toCharArray(), VaultCrypto.MIN_ITERATIONS).header;
        Header configured = plain.withBiometric("neon.vault.bio.test", blob());
        check(VaultBiometric.preflightForTests(null, null, new Fake()) == Availability.INVALID_METADATA, "null header rejected");
        check(VaultBiometric.preflightForTests(null, plain, new Fake()) == Availability.NOT_CONFIGURED, "missing wrapper reported");
        verify(configured, Availability.AVAILABLE, Availability.AVAILABLE, "available");
        verify(configured, Availability.KEY_MISSING, Availability.AVAILABLE, "missing key");
        verify(configured, Availability.KEY_INVALIDATED, Availability.AVAILABLE, "invalidated key");
        verify(configured, Availability.UNSUPPORTED_SECURITY_LEVEL, Availability.AVAILABLE, "unsupported key security");
        verify(configured, Availability.AVAILABLE, Availability.NO_HARDWARE, "no biometric hardware");
        verify(configured, Availability.AVAILABLE, Availability.NO_ENROLLED_BIOMETRICS, "no enrolled biometric");
        verify(configured, Availability.AVAILABLE, Availability.TEMPORARILY_UNAVAILABLE, "temporary platform unavailability");
        verify(configured, Availability.AVAILABLE, Availability.STRONG_AVAILABILITY_UNVERIFIABLE, "strong availability cannot be verified");
        verify(configured, Availability.AVAILABLE, Availability.CHECK_FAILED, "platform check failure");
        Fake keyMissing = new Fake(); keyMissing.key = Availability.KEY_MISSING;
        check(VaultBiometric.preflightForTests(null, configured, keyMissing) == Availability.KEY_MISSING && !keyMissing.authChecked,
                "missing key prevents platform availability check");
        System.out.println("VaultBiometricPreflightTest: " + passed + " passed, " + failed + " failed");
        if (failed != 0) throw new AssertionError("VaultBiometricPreflightTest failed");
    }

    private static void verify(Header header, Availability key, Availability auth, String name) {
        Fake fake = new Fake(); fake.key = key; fake.auth = auth;
        Availability result = VaultBiometric.preflightForTests(null, header, fake);
        check(result == (key == Availability.AVAILABLE ? auth : key), name + " maps to " + result);
        check(fake.keyChecked, name + " checks key");
        if (key == Availability.AVAILABLE) check(fake.authChecked, name + " checks authenticator");
    }

    private static byte[] blob() {
        byte[] b = new byte[61]; b[0] = 12;
        for (int i = 1; i < b.length; i++) b[i] = (byte) (i * 3);
        return b;
    }

    private static void check(boolean ok, String message) {
        if (ok) passed++; else { failed++; System.err.println("FAIL: " + message); }
    }

    private static final class Fake implements VaultBiometric.PreflightBackend {
        Availability key = Availability.AVAILABLE, auth = Availability.AVAILABLE;
        boolean keyChecked, authChecked;
        @Override public Availability checkKey(String alias, byte[] blob) { keyChecked = true; return key; }
        @Override public Availability checkAuthenticators(Activity activity, int apiLevel) { authChecked = true; return auth; }
        @Override public int apiLevel() { return 35; }
    }
}
