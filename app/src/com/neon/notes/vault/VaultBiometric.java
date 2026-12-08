package com.neon.notes.vault;

import android.app.Activity;
import android.annotation.TargetApi;
import android.content.Context;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.hardware.fingerprint.FingerprintManager;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyInfo;
import android.security.keystore.KeyPermanentlyInvalidatedException;
import android.security.keystore.KeyProperties;

import com.neon.notes.core.VaultCrypto;
import com.neon.notes.core.VaultCrypto.BiometricBlob;
import com.neon.notes.core.VaultCrypto.Header;
import com.neon.notes.core.VaultCrypto.VaultException;
import com.neon.notes.core.VaultCrypto.VaultKey;

import java.lang.ref.WeakReference;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.Executor;
import java.util.regex.Pattern;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;

/** Android Keystore and framework biometric adapter for VaultCrypto. */
public final class VaultBiometric {
    private static final String KEYSTORE = "AndroidKeyStore";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final String ALIAS_PREFIX = "neon.vault.bio.";
    private static final int ALIAS_RANDOM_BYTES = 16;
    private static final Pattern ALIAS_PATTERN = Pattern.compile("[A-Za-z0-9._-]{1,64}");
    private static volatile Handler mainHandler;

    private VaultBiometric() { }

    /** Terminal causes. A failed match attempt is reported separately and may be retried. */
    public enum Reason {
        CANCELLED, NO_HARDWARE, NO_ENROLLED_BIOMETRICS, LOCKED_OUT,
        LOCKED_OUT_PERMANENT, KEY_INVALIDATED, KEY_NOT_FOUND,
        AUTH_FAILED, UNSUPPORTED_SECURITY_LEVEL, CRYPTO_UNAVAILABLE,
        INVALID_STATE, PROMPT_ERROR
    }

    /** Advisory, non-authenticating result used to decide whether the UI should offer biometric unlock. */
    public enum Availability {
        AVAILABLE,
        NOT_CONFIGURED,
        INVALID_METADATA,
        NO_HARDWARE,
        NO_ENROLLED_BIOMETRICS,
        KEY_MISSING,
        KEY_INVALIDATED,
        UNSUPPORTED_SECURITY_LEVEL,
        STRONG_AVAILABILITY_UNVERIFIABLE,
        TEMPORARILY_UNAVAILABLE,
        CHECK_FAILED
    }

    public static final class Failure {
        private final Reason reason;
        private final Throwable cause;
        private Failure(Reason reason, Throwable cause) { this.reason = reason; this.cause = cause; }
        public Reason reason() { return reason; }
        /** May be null. The exception message should not be shown directly to users. */
        public Throwable cause() { return cause; }
    }

    public interface Callback<T> {
        void onSuccess(T result);
        void onFailure(Failure failure);
        /** A nonterminal biometric mismatch. The framework prompt remains active. */
        default void onAuthenticationAttemptFailed() { }
    }

    /** Handle for one prompt and one Cipher operation. It cannot be reused. */
    public interface Request {
        void cancel();
        boolean isComplete();
    }

    /**
     * One-shot proof that the caller reauthenticated with the vault password.
     * Obtain it with reauthenticateWithPassword, preferably off the UI thread.
     * It owns a temporary VaultKey and must be consumed or closed promptly.
     */
    public static final class PasswordAuthorization implements AutoCloseable {
        private final Header header;
        private VaultKey key;
        private PasswordAuthorization(Header header, VaultKey key) { this.header = header; this.key = key; }
        private synchronized VaultKey consume() {
            if (key == null) throw new IllegalStateException("Password authorization already consumed or closed");
            VaultKey result = key; key = null; return result;
        }
        @Override public synchronized void close() {
            if (key != null) { key.close(); key = null; }
        }
    }

    /**
     * A replacement Header plus deferred alias cleanup instructions.
     * Persist header() before calling onHeaderPersisted(). If persistence fails,
     * call discardIfHeaderNotPersisted() to delete a newly generated, unreferenced key.
     */
    public static final class HeaderUpdate {
        private final Header header;
        private final String retireAfterPersist;
        private final String discardIfNotPersisted;
        private boolean finalized;
        private HeaderUpdate(Header header, String retireAfterPersist, String discardIfNotPersisted) {
            this.header = header; this.retireAfterPersist = retireAfterPersist;
            this.discardIfNotPersisted = discardIfNotPersisted;
        }
        public Header header() { return header; }
        /** Call only after the future storage layer confirms the Header is durable. */
        public synchronized void onHeaderPersisted() throws GeneralSecurityException {
            if (finalized) throw new IllegalStateException("Header update already finalized");
            if (retireAfterPersist != null) deleteAlias(retireAfterPersist);
            finalized = true;
        }
        /** Call if the Header will not be stored; removes a newly created orphan key. */
        public synchronized void discardIfHeaderNotPersisted() throws GeneralSecurityException {
            if (finalized) throw new IllegalStateException("Header update already finalized");
            if (discardIfNotPersisted != null) deleteAlias(discardIfNotPersisted);
            finalized = true;
        }
    }

    /** Reauthenticates independently through the password wrapper and returns a one-shot token. */
    public static PasswordAuthorization reauthenticateWithPassword(Header header, char[] password)
            throws VaultException {
        if (header == null || password == null) throw new IllegalArgumentException("Header/password is null");
        return new PasswordAuthorization(header, VaultCrypto.unlockWithPassword(header, password));
    }

    /**
     * Starts enrollment after password reauthentication. The token is consumed on invocation;
     * the temporary VaultKey is closed on success, failure, or cancellation.
     */
    public static Request enroll(Activity activity, PasswordAuthorization authorization,
            String promptTitle, Callback<HeaderUpdate> callback) {
        EnrollmentOperation op = new EnrollmentOperation(activity, promptTitle, callback);
        if (authorization == null) { op.fail(Reason.INVALID_STATE, null); return op; }
        try {
            op.header = authorization.header;
            op.vaultKey = authorization.consume();
            op.start();
        } catch (RuntimeException e) {
            authorization.close(); op.fail(Reason.INVALID_STATE, e);
        }
        return op;
    }

    /** Starts password-independent biometric unlock using the Header's alias and wrapper blob. */
    public static Request unlock(Activity activity, Header header, String promptTitle,
            Callback<VaultKey> callback) {
        UnlockOperation op = new UnlockOperation(activity, promptTitle, callback, header);
        op.start();
        return op;
    }

    /**
     * Reauthenticates with the password and returns a Header without biometric metadata.
     * The Keystore alias is deliberately not deleted here. Persist the returned Header first,
     * then call HeaderUpdate.onHeaderPersisted(); on storage failure call discardIfHeaderNotPersisted().
     */
    public static HeaderUpdate disableAfterPasswordReauthentication(Header header, char[] password)
            throws VaultException {
        PasswordAuthorization authorization = reauthenticateWithPassword(header, password);
        try {
            VaultKey key = authorization.consume();
            try {
                String alias = header.hasBiometric() ? header.biometricAlias() : null;
                return new HeaderUpdate(header.withoutBiometric(), alias, null);
            } finally { key.close(); }
        } finally { authorization.close(); }
    }

    /**
     * Performs a noninteractive and advisory preflight. It never launches a prompt, authenticates,
     * calls doFinal, changes the Header, or creates/deletes a Keystore key. UI code should display
     * its biometric action only for AVAILABLE, and must still handle every failure from a later
     * CryptoObject operation because availability can change immediately after this check.
     *
     * Call from a worker thread. Cipher initialization is used only to detect a missing or
     * permanently invalidated per-operation key. The initialized Cipher is discarded without use.
     */
    public static Availability preflight(Activity activity, Header header) {
        return preflightForTests(activity, header, new AndroidPreflightBackend());
    }

    interface PreflightBackend {
        Availability checkKey(String alias, byte[] blob);
        Availability checkAuthenticators(Activity activity, int apiLevel);
        int apiLevel();
    }

    static Availability preflightForTests(Activity activity, Header header, PreflightBackend backend) {
        if (header == null || backend == null) return Availability.INVALID_METADATA;
        if (!header.hasBiometric()) return Availability.NOT_CONFIGURED;
        String alias = header.biometricAlias();
        byte[] blob = header.biometricBlob();
        BiometricBlob parsed;
        try {
            if (alias == null || !ALIAS_PATTERN.matcher(alias).matches()) return Availability.INVALID_METADATA;
            parsed = VaultCrypto.parseBiometricBlob(blob);
            if (parsed == null) return Availability.INVALID_METADATA;
        } catch (VaultException | RuntimeException e) {
            return Availability.INVALID_METADATA;
        } finally {
            if (blob != null) Arrays.fill(blob, (byte) 0);
        }
        Availability key = backend.checkKey(alias, header.biometricBlob());
        if (key != Availability.AVAILABLE) return key;
        try { return backend.checkAuthenticators(activity, backend.apiLevel()); }
        catch (Throwable e) { return Availability.CHECK_FAILED; }
    }

    private static final class AndroidPreflightBackend implements PreflightBackend {
        @Override public int apiLevel() { return Build.VERSION.SDK_INT; }

        @Override public Availability checkKey(String alias, byte[] blob) {
            try {
                BiometricBlob parsed = VaultCrypto.parseBiometricBlob(blob);
                SecretKey key = loadHardwareKey(alias);
                Cipher check = Cipher.getInstance(TRANSFORMATION);
                check.init(Cipher.DECRYPT_MODE, key, parsed.gcmSpec());
                return Availability.AVAILABLE;
            } catch (Throwable e) {
                return availabilityForKeyFailure(e);
            } finally {
                if (blob != null) Arrays.fill(blob, (byte) 0);
            }
        }

        @Override @TargetApi(29) public Availability checkAuthenticators(Activity activity, int apiLevel) {
            if (activity == null || activity.isFinishing() || activity.isDestroyed()) return Availability.CHECK_FAILED;
            if (apiLevel <= 28) {
                // FingerprintManager is the only public noninteractive query on API 26–28.
                // For API 28 devices without an enrolled fingerprint we cannot safely infer
                // strong face/iris availability without showing a prompt, so fail closed.
                try {
                    FingerprintManager manager = activity.getSystemService(FingerprintManager.class);
                    if (manager == null || !manager.isHardwareDetected()) return apiLevel <= 27
                            ? Availability.NO_HARDWARE : Availability.STRONG_AVAILABILITY_UNVERIFIABLE;
                    return manager.hasEnrolledFingerprints()
                            ? Availability.AVAILABLE : (apiLevel <= 27
                                ? Availability.NO_ENROLLED_BIOMETRICS
                                : Availability.STRONG_AVAILABILITY_UNVERIFIABLE);
                } catch (SecurityException e) { return Availability.CHECK_FAILED; }
            }
            try {
                BiometricManager manager = activity.getSystemService(BiometricManager.class);
                if (manager == null) return Availability.NO_HARDWARE;
                final int status;
                if (apiLevel >= 30) status = strongBiometricStatus(manager);
                else status = manager.canAuthenticate(); // API 29 reports general biometric readiness.
                if (status == BiometricManager.BIOMETRIC_SUCCESS) return Availability.AVAILABLE;
                if (status == BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE) return Availability.NO_HARDWARE;
                if (status == BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED) return Availability.NO_ENROLLED_BIOMETRICS;
                return Availability.TEMPORARILY_UNAVAILABLE;
            } catch (SecurityException e) { return Availability.CHECK_FAILED; }
            catch (RuntimeException e) { return Availability.TEMPORARILY_UNAVAILABLE; }
        }

        @TargetApi(30)
        private static int strongBiometricStatus(BiometricManager manager) {
            return manager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG);
        }
    }

    private static Availability availabilityForKeyFailure(Throwable error) {
        Throwable current = error;
        while (current != null) {
            if (current instanceof KeyPermanentlyInvalidatedException) return Availability.KEY_INVALIDATED;
            if (current instanceof MissingKeyException || current instanceof java.security.UnrecoverableKeyException) return Availability.KEY_MISSING;
            if (current instanceof UnsupportedSecurityException) return Availability.UNSUPPORTED_SECURITY_LEVEL;
            current = current.getCause();
        }
        return Availability.CHECK_FAILED;
    }

    private static void postToMain(Runnable task) {
        Handler handler = mainHandler;
        if (handler == null) {
            synchronized (VaultBiometric.class) {
                handler = mainHandler;
                if (handler == null) mainHandler = handler = new Handler(Looper.getMainLooper());
            }
        }
        handler.post(task);
    }

    private static final class EnrollmentOperation extends Operation<HeaderUpdate> {
        Header header;
        VaultKey vaultKey;
        SecretKey keystoreKey;
        String newAlias;

        EnrollmentOperation(Activity activity, String title, Callback<HeaderUpdate> callback) {
            super(activity, title, callback);
        }

        void start() {
            if (vaultKey == null || header == null) { fail(Reason.INVALID_STATE, null); return; }
            try {
                requireActivity();
                checkEnrollmentAvailable(requireActivity());
                newAlias = newUniqueAlias();
                keystoreKey = generateHardwareKey(newAlias);
                Cipher cipher = Cipher.getInstance(TRANSFORMATION);
                cipher.init(Cipher.ENCRYPT_MODE, keystoreKey);
                if (cipher.getIV() == null || cipher.getIV().length != VaultCrypto.NONCE_BYTES) {
                    throw new GeneralSecurityException("Keystore returned an invalid GCM IV");
                }
                launch(cipher);
            } catch (Throwable e) { fail(reasonFor(e), e); }
        }

        @Override void authenticated(Cipher authenticatedCipher) throws Exception {
            byte[] blob = VaultCrypto.sealVaultKeyBiometric(authenticatedCipher, newAlias, vaultKey);
            Header replacement;
            try { replacement = header.withBiometric(newAlias, blob); }
            finally { Arrays.fill(blob, (byte) 0); }
            String oldAlias = header.hasBiometric() ? header.biometricAlias() : null;
            complete(new HeaderUpdate(replacement, oldAlias, newAlias));
        }

        @Override void cleanup() {
            if (vaultKey != null) { vaultKey.close(); vaultKey = null; }
            keystoreKey = null; preparedCipher = null;
        }

        @Override void cleanupOnFailure() {
            if (newAlias != null) {
                try { deleteAlias(newAlias); } catch (GeneralSecurityException ignored) { }
            }
        }
    }

    private static final class UnlockOperation extends Operation<VaultKey> {
        final Header header;
        String alias;
        byte[] blob;
        SecretKey keystoreKey;

        UnlockOperation(Activity activity, String title, Callback<VaultKey> callback, Header header) {
            super(activity, title, callback); this.header = header;
        }

        void start() {
            try {
                requireActivity();
                if (header == null || !header.hasBiometric()) { fail(Reason.INVALID_STATE, null); return; }
                alias = header.biometricAlias();
                blob = header.biometricBlob();
                BiometricBlob parsed = VaultCrypto.parseBiometricBlob(blob);
                keystoreKey = loadHardwareKey(alias);
                Cipher cipher = Cipher.getInstance(TRANSFORMATION);
                GCMParameterSpec spec = parsed.gcmSpec();
                cipher.init(Cipher.DECRYPT_MODE, keystoreKey, spec);
                launch(cipher);
            } catch (Throwable e) { fail(reasonFor(e), e); }
        }

        @Override void authenticated(Cipher authenticatedCipher) throws Exception {
            VaultKey result = VaultCrypto.openVaultKeyBiometric(authenticatedCipher, alias, blob);
            complete(result);
        }

        @Override void cleanup() {
            if (blob != null) { Arrays.fill(blob, (byte) 0); blob = null; }
            keystoreKey = null; preparedCipher = null;
        }
    }

    private abstract static class Operation<T> implements Request {
        private final WeakReference<Activity> activity;
        private final String title;
        private final Callback<T> callback;
        private final CancellationSignal cancellation = new CancellationSignal();
        volatile boolean complete;
        Cipher preparedCipher;

        Operation(Activity activity, String title, Callback<T> callback) {
            this.activity = new WeakReference<>(activity); this.title = title; this.callback = callback;
        }

        @Override public final void cancel() {
            if (complete) return;
            try { cancellation.cancel(); } catch (RuntimeException ignored) { }
            fail(Reason.CANCELLED, null);
        }

        @Override public final boolean isComplete() { return complete; }

        final Activity requireActivity() {
            Activity a = activity.get();
            if (a == null || a.isFinishing() || a.isDestroyed()) {
                throw new IllegalStateException("Activity is not available");
            }
            return a;
        }

        final void launch(Cipher cipher) throws Exception {
            if (complete) throw new IllegalStateException("Operation already completed");
            Activity a = activity.get();
            if (a == null) throw new IllegalStateException("Activity is not available");
            preparedCipher = cipher;
            if (Build.VERSION.SDK_INT <= 27) {
                FingerprintManager manager = a.getSystemService(FingerprintManager.class);
                if (manager == null || !manager.isHardwareDetected()) { fail(Reason.NO_HARDWARE, null); return; }
                if (!manager.hasEnrolledFingerprints()) { fail(Reason.NO_ENROLLED_BIOMETRICS, null); return; }
                manager.authenticate(new FingerprintManager.CryptoObject(cipher), cancellation, 0,
                        new FingerprintManager.AuthenticationCallback() {
                            @Override public void onAuthenticationSucceeded(FingerprintManager.AuthenticationResult result) {
                                FingerprintManager.CryptoObject crypto = result == null ? null : result.getCryptoObject();
                                useAuthenticatedCipher(crypto == null ? null : crypto.getCipher());
                            }
                            @Override public void onAuthenticationFailed() { notifyAttemptFailed(); }
                            @Override public void onAuthenticationError(int code, CharSequence message) {
                                fail(mapFingerprintError(code), null);
                            }
                        }, new Handler(Looper.getMainLooper()));
                return;
            }

            BiometricPrompt.Builder builder = new BiometricPrompt.Builder(a)
                    .setTitle(promptTitle());
            if (Build.VERSION.SDK_INT >= 30) {
                builder.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG);
                BiometricManager manager = a.getSystemService(BiometricManager.class);
                if (manager == null) { fail(Reason.NO_HARDWARE, null); return; }
                int status = manager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG);
                if (status != BiometricManager.BIOMETRIC_SUCCESS) { fail(mapBiometricStatus(status), null); return; }
            }
            BiometricPrompt prompt = builder.build();
            Executor executor = a.getMainExecutor();
            prompt.authenticate(new BiometricPrompt.CryptoObject(cipher), cancellation, executor,
                    new BiometricPrompt.AuthenticationCallback() {
                        @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                            BiometricPrompt.CryptoObject crypto = result == null ? null : result.getCryptoObject();
                            useAuthenticatedCipher(crypto == null ? null : crypto.getCipher());
                        }
                        @Override public void onAuthenticationFailed() { notifyAttemptFailed(); }
                        @Override public void onAuthenticationError(int code, CharSequence message) {
                            fail(mapBiometricError(code), null);
                        }
                    });
        }

        private String promptTitle() { return title == null || title.trim().isEmpty() ? "Unlock vault" : title; }

        private void useAuthenticatedCipher(Cipher cipher) {
            if (complete) return;
            if (cipher == null) { fail(Reason.PROMPT_ERROR, null); return; }
            try { authenticated(cipher); }
            catch (Throwable e) { fail(reasonFor(e), e); }
        }

        final synchronized void complete(T value) {
            if (complete) {
                closeResult(value);
                if (value instanceof HeaderUpdate) {
                    try { ((HeaderUpdate) value).discardIfHeaderNotPersisted(); } catch (GeneralSecurityException ignored) { }
                }
                return;
            }
            complete = true;
            cleanup();
            postToMain(() -> {
                if (callback == null) {
                    closeResult(value);
                    if (value instanceof HeaderUpdate) {
                        try { ((HeaderUpdate) value).discardIfHeaderNotPersisted(); } catch (GeneralSecurityException ignored) { }
                    }
                    return;
                }
                try { callback.onSuccess(value); }
                catch (Throwable e) {
                    closeResult(value);
                    if (value instanceof HeaderUpdate) {
                        try { ((HeaderUpdate) value).discardIfHeaderNotPersisted(); } catch (GeneralSecurityException ignored) { }
                    }
                }
            });
        }

        final synchronized void fail(Reason reason, Throwable cause) {
            if (complete) return;
            complete = true;
            cleanupOnFailure(); cleanup();
            Failure failure = new Failure(reason, cause);
            postToMain(() -> { if (callback != null) callback.onFailure(failure); });
        }

        private void notifyAttemptFailed() {
            postToMain(() -> { if (!complete && callback != null) callback.onAuthenticationAttemptFailed(); });
        }

        private static void closeResult(Object value) {
            if (value instanceof VaultKey) ((VaultKey) value).close();
        }

        abstract void authenticated(Cipher cipher) throws Exception;
        abstract void cleanup();
        void cleanupOnFailure() { }
    }

    private static SecretKey generateHardwareKey(String alias) throws GeneralSecurityException, VaultException {
        KeyGenParameterSpec.Builder builder = new KeyGenParameterSpec.Builder(alias,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .setUserAuthenticationRequired(true)
                .setInvalidatedByBiometricEnrollment(true);
        if (Build.VERSION.SDK_INT >= 30) {
            builder.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG);
        } else {
            // -1 means auth is required for every use; zero is not the legacy per-use value.
            builder.setUserAuthenticationValidityDurationSeconds(-1);
        }
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE);
        generator.init(builder.build());
        SecretKey key = generator.generateKey();
        try { requireHardwareBacked(key); return key; }
        catch (GeneralSecurityException | VaultException e) {
            try { deleteAlias(alias); } catch (GeneralSecurityException cleanup) { e.addSuppressed(cleanup); }
            throw e;
        }
    }

    private static SecretKey loadHardwareKey(String alias) throws Exception {
        if (alias == null || !ALIAS_PATTERN.matcher(alias).matches()) throw new GeneralSecurityException("Invalid Keystore alias");
        KeyStore store = KeyStore.getInstance(KEYSTORE); store.load(null);
        if (!store.containsAlias(alias)) throw new MissingKeyException();
        java.security.Key raw = store.getKey(alias, null);
        if (!(raw instanceof SecretKey)) throw new MissingKeyException();
        SecretKey key = (SecretKey) raw;
        requireHardwareBacked(key);
        return key;
    }

    private static void requireHardwareBacked(SecretKey key) throws GeneralSecurityException, VaultException {
        SecretKeyFactory factory = SecretKeyFactory.getInstance(key.getAlgorithm(), KEYSTORE);
        KeyInfo info = (KeyInfo) factory.getKeySpec(key, KeyInfo.class);
        boolean hardware;
        if (Build.VERSION.SDK_INT >= 31) {
            int level = info.getSecurityLevel();
            hardware = level == KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT
                    || level == KeyProperties.SECURITY_LEVEL_STRONGBOX;
        } else {
            hardware = info.isInsideSecureHardware();
        }
        if (!hardware) throw new UnsupportedSecurityException();
    }

    private static String newUniqueAlias() throws Exception {
        KeyStore store = KeyStore.getInstance(KEYSTORE); store.load(null);
        SecureRandom random = new SecureRandom(); byte[] bytes = new byte[ALIAS_RANDOM_BYTES];
        try {
            for (int tries = 0; tries < 8; tries++) {
                random.nextBytes(bytes);
                StringBuilder b = new StringBuilder(ALIAS_PREFIX);
                for (byte value : bytes) b.append(String.format(Locale.US, "%02x", value & 255));
                String alias = b.toString();
                if (!store.containsAlias(alias) && ALIAS_PATTERN.matcher(alias).matches()) return alias;
            }
            throw new GeneralSecurityException("Could not allocate a unique Keystore alias");
        } finally { Arrays.fill(bytes, (byte) 0); }
    }

    private static void checkEnrollmentAvailable(Activity activity) throws Exception {
        // API 26–27 expose only the fingerprint API. Its CryptoObject is mandatory.
        // API 28–29 have no strong-authenticator preflight API; the CryptoObject path is the gate.
        if (Build.VERSION.SDK_INT <= 27) return;
        if (Build.VERSION.SDK_INT >= 30) {
            BiometricManager manager = activity.getSystemService(BiometricManager.class);
            if (manager == null) throw new NoHardwareException();
            int status = manager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG);
            if (status != BiometricManager.BIOMETRIC_SUCCESS) throw statusException(status);
        }
    }

    /* Enrollment preflight uses the operation's Activity, avoiding any process-global Activity. */
    private static Exception statusException(int status) {
        if (status == BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE) return new NoHardwareException();
        if (status == BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED) return new NoEnrollmentException();
        return new GeneralSecurityException("Strong biometric authentication is unavailable (status " + status + ")");
    }

    private static void deleteAlias(String alias) throws GeneralSecurityException {
        if (alias == null) return;
        try { KeyStore store = KeyStore.getInstance(KEYSTORE); store.load(null); if (store.containsAlias(alias)) store.deleteEntry(alias); }
        catch (GeneralSecurityException e) { throw e; }
        catch (Exception e) { throw new GeneralSecurityException("Could not delete Keystore alias", e); }
    }

    private static Reason reasonFor(Throwable e) {
        Throwable t = e;
        while (t != null) {
            if (t instanceof KeyPermanentlyInvalidatedException) return Reason.KEY_INVALIDATED;
            if (t instanceof MissingKeyException || t instanceof java.security.UnrecoverableKeyException) return Reason.KEY_NOT_FOUND;
            if (t instanceof UnsupportedSecurityException) return Reason.UNSUPPORTED_SECURITY_LEVEL;
            if (t instanceof NoHardwareException) return Reason.NO_HARDWARE;
            if (t instanceof NoEnrollmentException) return Reason.NO_ENROLLED_BIOMETRICS;
            if (t instanceof VaultException) {
                VaultException.Kind kind = ((VaultException) t).kind();
                if (kind == VaultException.Kind.AUTH_FAILED) return Reason.AUTH_FAILED;
                if (kind == VaultException.Kind.CRYPTO_UNAVAILABLE) return Reason.CRYPTO_UNAVAILABLE;
                return Reason.INVALID_STATE;
            }
            t = t.getCause();
        }
        if (e instanceof IllegalArgumentException || e instanceof IllegalStateException) return Reason.INVALID_STATE;
        return Reason.CRYPTO_UNAVAILABLE;
    }

    private static Reason mapBiometricStatus(int code) {
        if (code == BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE) return Reason.NO_HARDWARE;
        if (code == BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED) return Reason.NO_ENROLLED_BIOMETRICS;
        return Reason.PROMPT_ERROR;
    }

    private static Reason mapBiometricError(int code) {
        if (code == 5 || code == 10) return Reason.CANCELLED;
        if (code == 7) return Reason.LOCKED_OUT;
        if (code == 9) return Reason.LOCKED_OUT_PERMANENT;
        if (code == 12) return Reason.NO_HARDWARE;
        if (code == 11) return Reason.NO_ENROLLED_BIOMETRICS;
        return Reason.PROMPT_ERROR;
    }

    private static Reason mapFingerprintError(int code) {
        if (code == FingerprintManager.FINGERPRINT_ERROR_CANCELED) return Reason.CANCELLED;
        if (code == FingerprintManager.FINGERPRINT_ERROR_LOCKOUT) return Reason.LOCKED_OUT;
        if (code == FingerprintManager.FINGERPRINT_ERROR_LOCKOUT_PERMANENT) return Reason.LOCKED_OUT_PERMANENT;
        if (code == FingerprintManager.FINGERPRINT_ERROR_HW_NOT_PRESENT) return Reason.NO_HARDWARE;
        if (code == FingerprintManager.FINGERPRINT_ERROR_NO_FINGERPRINTS) return Reason.NO_ENROLLED_BIOMETRICS;
        return Reason.PROMPT_ERROR;
    }

    private static final class MissingKeyException extends GeneralSecurityException { }
    private static final class UnsupportedSecurityException extends GeneralSecurityException { }
    private static final class NoHardwareException extends GeneralSecurityException { }
    private static final class NoEnrollmentException extends GeneralSecurityException { }
}
