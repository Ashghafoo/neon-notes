package com.neon.notes;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.hardware.biometrics.BiometricPrompt;
import android.os.Build;
import android.os.CancellationSignal;

/** Fingerprint / face / screen-lock authentication through Android's system biometric API. */
final class Auth {
    private Auth() { }

    static final int REQ_CREDENTIAL = 7001;
    private static Runnable pendingOk;

    static boolean deviceSecure(Context c) {
        KeyguardManager km = (KeyguardManager) c.getSystemService(Context.KEYGUARD_SERVICE);
        return km != null && km.isDeviceSecure();
    }

    interface Fail { void onFail(boolean noLock); }

    static void authenticate(final Activity a, String title, final Runnable ok, final Fail fail) {
        if (!deviceSecure(a)) { fail.onFail(true); return; }
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                // BIOMETRIC_WEAK (face on many phones) | DEVICE_CREDENTIAL (PIN, pattern, password fallback)
                BiometricPrompt p = new BiometricPrompt.Builder(a).setTitle(title).setDescription("Confirm it's you to open your locked notes")
                        .setAllowedAuthenticators(0xFF | 0x8000).build();
                p.authenticate(new CancellationSignal(), a.getMainExecutor(), new BiometricPrompt.AuthenticationCallback() {
                    @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult r) { ok.run(); }
                    @Override public void onAuthenticationError(int code, CharSequence msg) { fail.onFail(false); }
                });
                return;
            } catch (RuntimeException e) { /* fall through to the screen-lock prompt */ }
        }
        KeyguardManager km = (KeyguardManager) a.getSystemService(Context.KEYGUARD_SERVICE);
        Intent i = km.createConfirmDeviceCredentialIntent(title, "Confirm it's you to open your locked notes");
        if (i == null) { fail.onFail(true); return; }
        pendingOk = ok;
        a.startActivityForResult(i, REQ_CREDENTIAL);
    }

    static void onCredentialResult(int resultCode) {
        Runnable r = pendingOk;
        pendingOk = null;
        if (resultCode == Activity.RESULT_OK && r != null) r.run();
    }
}
