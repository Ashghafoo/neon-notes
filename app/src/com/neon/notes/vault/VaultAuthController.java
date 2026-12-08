package com.neon.notes.vault;

import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;

import com.neon.notes.core.VaultCrypto;
import com.neon.notes.core.VaultCrypto.Header;
import com.neon.notes.core.VaultCrypto.NewVault;
import com.neon.notes.core.VaultCrypto.VaultException;
import com.neon.notes.core.VaultCrypto.VaultKey;

import java.io.File;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

/** Asynchronous authentication, header management, and permanent reset coordinator. */
public final class VaultAuthController implements AutoCloseable {
    private static final Object REQUEST_LOCK = new Object();
    private static RequestImpl activeRequest;
    private static final String BIO_ALIAS_PREFIX = "neon.vault.bio.";
    private static final String RESET_MARKER = ".neon-vault-reset.pending";
    private static final String RESET_PREFIX = ".neon-vault-reset-";

    public enum Status {
        SUCCESS,
        NOT_INITIALIZED,
        ALREADY_INITIALIZED,
        AUTHENTICATION_FAILED,
        INCORRECT_PASSWORD,
        BIOMETRIC_CANCELLED,
        BIOMETRIC_LOCKED_OUT,
        BIOMETRIC_UNAVAILABLE,
        BIOMETRIC_KEY_INVALIDATED,
        STORAGE_FAILURE,
        HEADER_CORRUPT,
        RESET_INCOMPLETE,
        SESSION_ALREADY_UNLOCKED,
        SESSION_LOCKED,
        INVALID_INPUT,
        UNSUPPORTED_VERSION,
        RECOVERY_REQUIRED,
        REQUEST_IN_PROGRESS,
        CANCELLED,
        CRYPTO_FAILURE
    }

    public interface Callback<T> {
        void onResult(Result<T> result);
        default void onBiometricAttemptFailed() { }
    }

    public interface Request {
        /** Returns false once completion or an irreversible header/reset commit has begun. */
        boolean cancel();
        boolean isComplete();
    }

    public static final class Result<T> {
        private final Status status;
        private final T value;
        private Result(Status status, T value) { this.status = status; this.value = value; }
        public Status status() { return status; }
        public T value() { return status == Status.SUCCESS ? value : null; }
        public boolean isSuccess() { return status == Status.SUCCESS; }
        static <T> Result<T> success(T value) { return new Result<>(Status.SUCCESS, value); }
        static <T> Result<T> failure(Status status) { return new Result<>(status, null); }
    }

    private final Context applicationContext;
    private final File noBackupDirectory;
    private final ExecutorService worker;
    private final Executor mainExecutor;
    private final BiometricBridge biometrics;
    private final VaultStoreOpener storeOpener;
    private final VaultRepositoryOpener repositoryOpener;
    private final HeaderPersister headerPersister;
    private final AliasCleaner aliasCleaner;
    private final ResetFiles resetFiles;
    private final int iterations;
    private final boolean allowNullActivityForTests;
    private final AtomicBoolean closed = new AtomicBoolean();

    public VaultAuthController(Context context) {
        if (context == null || context.getApplicationContext() == null) throw new IllegalArgumentException("Application context is required");
        applicationContext = context.getApplicationContext();
        File noBackup = applicationContext.getNoBackupFilesDir();
        if (noBackup == null) throw new IllegalArgumentException("No-backup storage is unavailable");
        noBackupDirectory = noBackup.getAbsoluteFile();
        worker = Executors.newSingleThreadExecutor(r -> {
            Thread thread = new Thread(r, "NeonVaultAuth"); thread.setDaemon(true); return thread;
        });
        Handler handler = new Handler(Looper.getMainLooper());
        mainExecutor = command -> handler.post(command);
        biometrics = new FrameworkBiometricBridge();
        storeOpener = directory -> VaultStore.open(applicationContext);
        repositoryOpener = directory -> VaultRepository.open(applicationContext);
        headerPersister = VaultRepository::replaceHeader;
        aliasCleaner = new AndroidKeystoreAliasCleaner();
        resetFiles = new AtomicResetFiles();
        iterations = VaultCrypto.DEFAULT_ITERATIONS;
        allowNullActivityForTests = false;
    }

    /** Isolated constructor for JVM tests; fake biometrics make no device-security claim. */
    VaultAuthController(File noBackupDirectory, ExecutorService worker, Executor mainExecutor,
            BiometricBridge biometrics, VaultStoreOpener storeOpener, VaultRepositoryOpener repositoryOpener,
            HeaderPersister headerPersister, AliasCleaner aliasCleaner, ResetFiles resetFiles, int iterations,
            boolean allowNullActivityForTests) {
        if (noBackupDirectory == null || worker == null || mainExecutor == null || biometrics == null
                || storeOpener == null || repositoryOpener == null || headerPersister == null
                || aliasCleaner == null || resetFiles == null) throw new IllegalArgumentException("Controller dependency is null");
        this.applicationContext = null;
        this.noBackupDirectory = noBackupDirectory.getAbsoluteFile();
        this.worker = worker;
        this.mainExecutor = mainExecutor;
        this.biometrics = biometrics;
        this.storeOpener = storeOpener;
        this.repositoryOpener = repositoryOpener;
        this.headerPersister = headerPersister;
        this.aliasCleaner = aliasCleaner;
        this.resetFiles = resetFiles;
        this.iterations = iterations;
        this.allowNullActivityForTests = allowNullActivityForTests;
    }

    /** First-time setup. Password buffers are copied at call time and wiped when the task ends. */
    public Request setup(char[] password, char[] confirmation, Callback<VaultSession> callback) {
        RequestImpl request = begin(callback);
        if (!request.canContinue()) return request;
        if (password == null || confirmation == null || password.length == 0
                || password.length > VaultCrypto.MAX_PASSWORD_CHARS || confirmation.length > VaultCrypto.MAX_PASSWORD_CHARS) {
            request.finish(Result.failure(Status.INVALID_INPUT)); return request;
        }
        char[] first = password.clone(), second = confirmation.clone();
        request.registerSecret(first); request.registerSecret(second);
        execute(request, () -> {
            NewVault fresh = null;
            VaultStore initializer = null;
            VaultRepository repository = null;
            boolean initializationAttempted = false;
            boolean transferred = false;
            try {
                if (isResetPending()) { request.finish(Result.failure(Status.RESET_INCOMPLETE)); return; }
                if (!Arrays.equals(first, second)) { request.finish(Result.failure(Status.INVALID_INPUT)); return; }
                if (first.length == 0 || first.length > VaultCrypto.MAX_PASSWORD_CHARS) {
                    request.finish(Result.failure(Status.INVALID_INPUT)); return;
                }
                initializer = storeOpener.open(vaultDirectory());
                try {
                    initializer.loadHeader();
                    request.finish(Result.failure(Status.ALREADY_INITIALIZED));
                    return;
                } catch (VaultStorageException e) {
                    if (e.kind() != VaultStorageException.Kind.NOT_INITIALIZED) throw e;
                }
                if (VaultSession.hasActiveSession()) { request.finish(Result.failure(Status.SESSION_ALREADY_UNLOCKED)); return; }
                if (!request.canContinue()) return;
                fresh = VaultCrypto.createVault(first, iterations);
                if (!request.markIrreversible()) return;
                initializationAttempted = true;
                initializer.initialize(fresh.header);
                initializer.close(); initializer = null;
                repository = repositoryOpener.open(vaultDirectory());
                repository.unlock(fresh.key);
                if (!request.canContinue()) return;
                VaultSession session = VaultSession.adopt(repository, fresh.key);
                transferred = true; repository = null;
                request.finish(Result.success(session));
            } catch (Throwable e) {
                Status status = mapFailure(e, true);
                if (initializationAttempted && fresh != null && !transferred) {
                    try { cleanupFailedSetup(fresh.header); }
                    catch (Throwable cleanup) { status = Status.RESET_INCOMPLETE; }
                }
                request.finish(Result.failure(status));
            } finally {
                if (initializer != null) initializer.close();
                if (repository != null) repository.close();
                if (fresh != null && !transferred) fresh.key.close();
                wipe(first); wipe(second);
            }
        });
        return request;
    }

    public Request unlockWithPassword(char[] password, Callback<VaultSession> callback) {
        RequestImpl request = begin(callback);
        if (!request.canContinue()) return request;
        if (password == null || password.length == 0 || password.length > VaultCrypto.MAX_PASSWORD_CHARS) {
            request.finish(Result.failure(Status.INVALID_INPUT)); return request;
        }
        char[] copy = password.clone();
        request.registerSecret(copy);
        execute(request, () -> {
            VaultKey key = null; VaultRepository repository = null;
            try {
                if (VaultSession.hasActiveSession()) { request.finish(Result.failure(Status.SESSION_ALREADY_UNLOCKED)); return; }
                if (isResetPending()) { request.finish(Result.failure(Status.RESET_INCOMPLETE)); return; }
                repository = repositoryOpener.open(vaultDirectory());
                Header header = repository.loadHeader();
                key = VaultCrypto.unlockWithPassword(header, copy);
                if (!request.canContinue()) return;
                repository.unlock(key);
                if (!request.canContinue()) return;
                VaultSession session = VaultSession.adopt(repository, key);
                repository = null; key = null;
                request.finish(Result.success(session));
            } catch (Throwable e) { request.finish(Result.failure(mapFailure(e, true))); }
            finally { if (repository != null) repository.close(); if (key != null) key.close(); wipe(copy); }
        });
        return request;
    }

    /** Changes only the password wrapper and verifies that the old password unwraps this session's key. */
    public Request changePassword(char[] oldPassword, char[] newPassword, char[] confirmation,
            int newIterations, Callback<Void> callback) {
        RequestImpl request = begin(callback);
        if (!request.canContinue()) return request;
        if (oldPassword == null || newPassword == null || confirmation == null
                || oldPassword.length == 0 || oldPassword.length > VaultCrypto.MAX_PASSWORD_CHARS
                || newPassword.length == 0 || newPassword.length > VaultCrypto.MAX_PASSWORD_CHARS
                || confirmation.length > VaultCrypto.MAX_PASSWORD_CHARS) {
            request.finish(Result.failure(Status.INVALID_INPUT)); return request;
        }
        char[] oldCopy = oldPassword.clone(), next = newPassword.clone(), confirm = confirmation.clone();
        request.registerSecret(oldCopy); request.registerSecret(next); request.registerSecret(confirm);
        execute(request, () -> {
            VaultKey verified = null;
            try {
                VaultSession session = VaultSession.activeSession();
                if (session == null || !session.isUnlocked()) { request.finish(Result.failure(Status.SESSION_LOCKED)); return; }
                if (!Arrays.equals(next, confirm) || next.length == 0 || next.length > VaultCrypto.MAX_PASSWORD_CHARS) {
                    request.finish(Result.failure(Status.INVALID_INPUT)); return;
                }
                VaultRepository repository = session.repository();
                Header current = repository.loadHeader();
                verified = VaultCrypto.unlockWithPassword(current, oldCopy);
                if (!session.matchesKey(verified)) { request.finish(Result.failure(Status.INCORRECT_PASSWORD)); return; }
                Header replacement = session.rewrapPassword(current, next, newIterations);
                if (!request.markIrreversible()) return;
                headerPersister.replace(repository, current, replacement);
                request.finish(Result.success(null));
            } catch (Throwable e) { request.finish(Result.failure(mapFailure(e, true))); }
            finally { if (verified != null) verified.close(); wipe(oldCopy); wipe(next); wipe(confirm); }
        });
        return request;
    }

    /** Password reauthentication and CryptoObject biometrics are coordinated without blocking the UI thread. */
    public Request enrollBiometrics(Activity activity, char[] password, String promptTitle, Callback<Void> callback) {
        RequestImpl request = begin(callback);
        if (!request.canContinue()) return request;
        if ((activity == null && !allowNullActivityForTests) || password == null || password.length == 0
                || password.length > VaultCrypto.MAX_PASSWORD_CHARS) { request.finish(Result.failure(Status.INVALID_INPUT)); return request; }
        char[] copy = password.clone();
        request.registerSecret(copy);
        execute(request, () -> {
            VaultBiometricToken authorization = null;
            try {
                VaultSession session = VaultSession.activeSession();
                if (session == null || !session.isUnlocked()) { request.finish(Result.failure(Status.SESSION_LOCKED)); return; }
                VaultRepository repository = session.repository();
                Header header = repository.loadHeader();
                VaultKey verified = null;
                try {
                    verified = VaultCrypto.unlockWithPassword(header, copy);
                    if (!session.matchesKey(verified)) { request.finish(Result.failure(Status.INCORRECT_PASSWORD)); return; }
                } finally { if (verified != null) verified.close(); }
                authorization = biometrics.reauthenticateForEnrollment(header, copy);
                if (!request.canContinue()) { closeQuietly(authorization); return; }
                final VaultBiometricToken token = authorization;
                if (!request.trackCleanup(token, () -> closeQuietly(token))) { closeQuietly(token); return; }
                execute(request, () -> {
                    if (!request.claimCleanup(token)) return;
                    try {
                        if (!request.canContinue()) { closeQuietly(token); return; }
                        VaultBiometricRequest prompt = biometrics.enroll(activity, token, promptTitle, new BioCallback<VaultHeaderUpdate>() {
                            @Override public void onSuccess(VaultHeaderUpdate update) {
                                if (!request.trackCleanup(update, () -> discardUpdate(update))) { discardUpdate(update); return; }
                                execute(request, () -> {
                                    if (!request.claimCleanup(update)) return;
                                    persistHeaderUpdate(request, repository, header, update);
                                });
                            }
                            @Override public void onFailure(BioReason reason) { request.finish(Result.failure(mapBiometric(reason))); }
                            @Override public void onAttemptFailed() { request.notifyBiometricAttemptFailed(); }
                        });
                        request.setBiometricRequest(prompt);
                    } catch (Throwable e) { closeQuietly(token); request.finish(Result.failure(mapFailure(e, false))); }
                });
                authorization = null;
            } catch (Throwable e) { request.finish(Result.failure(mapFailure(e, true))); }
            finally { closeQuietly(authorization); wipe(copy); }
        });
        return request;
    }

    public Request unlockWithBiometrics(Activity activity, String promptTitle, Callback<VaultSession> callback) {
        RequestImpl request = begin(callback);
        if (!request.canContinue()) return request;
        if (activity == null && !allowNullActivityForTests) { request.finish(Result.failure(Status.INVALID_INPUT)); return request; }
        execute(request, () -> {
            VaultRepository headerReader = null;
            try {
                if (VaultSession.hasActiveSession()) { request.finish(Result.failure(Status.SESSION_ALREADY_UNLOCKED)); return; }
                if (isResetPending()) { request.finish(Result.failure(Status.RESET_INCOMPLETE)); return; }
                headerReader = repositoryOpener.open(vaultDirectory());
                Header header = headerReader.loadHeader();
                if (!header.hasBiometric()) { request.finish(Result.failure(Status.BIOMETRIC_UNAVAILABLE)); return; }
                headerReader.close(); headerReader = null;
                if (!request.canContinue()) return;
                execute(request, () -> {
                    if (!request.canContinue()) return;
                    try {
                        VaultBiometricRequest prompt = biometrics.unlock(activity, header, promptTitle, new BioCallback<VaultKey>() {
                            @Override public void onSuccess(VaultKey key) {
                                if (key == null || !request.trackCleanup(key, key::close)) { if (key != null) key.close(); return; }
                                execute(request, () -> {
                                    if (!request.claimCleanup(key)) return;
                                    adoptBiometricKey(request, key);
                                });
                            }
                            @Override public void onFailure(BioReason reason) { request.finish(Result.failure(mapBiometric(reason))); }
                            @Override public void onAttemptFailed() { request.notifyBiometricAttemptFailed(); }
                        });
                        request.setBiometricRequest(prompt);
                    } catch (Throwable e) { request.finish(Result.failure(mapFailure(e, false))); }
                });
            } catch (Throwable e) { request.finish(Result.failure(mapFailure(e, false))); }
            finally { if (headerReader != null) headerReader.close(); }
        });
        return request;
    }

    public Request disableBiometrics(char[] password, Callback<Void> callback) {
        RequestImpl request = begin(callback);
        if (!request.canContinue()) return request;
        if (password == null || password.length == 0 || password.length > VaultCrypto.MAX_PASSWORD_CHARS) {
            request.finish(Result.failure(Status.INVALID_INPUT)); return request;
        }
        char[] copy = password.clone();
        request.registerSecret(copy);
        execute(request, () -> {
            VaultHeaderUpdate update = null;
            VaultKey verified = null;
            try {
                VaultSession session = VaultSession.activeSession();
                if (session == null || !session.isUnlocked()) { request.finish(Result.failure(Status.SESSION_LOCKED)); return; }
                VaultRepository repository = session.repository();
                Header current = repository.loadHeader();
                verified = VaultCrypto.unlockWithPassword(current, copy);
                if (!session.matchesKey(verified)) { request.finish(Result.failure(Status.INCORRECT_PASSWORD)); return; }
                update = biometrics.disableAfterPasswordReauthentication(current, copy);
                persistHeaderUpdate(request, repository, current, update);
                update = null;
            } catch (Throwable e) { request.finish(Result.failure(mapFailure(e, true))); }
            finally { if (verified != null) verified.close(); if (update != null) discardUpdate(update); wipe(copy); }
        });
        return request;
    }

    /**
     * Permanently resets the app's one Vault after password reauthentication and explicit caller
     * confirmation. A pending marker means an earlier, authenticated reset already crossed its
     * durable commit point; retries continue that reset and need confirmation, but no longer have
     * a usable header against which to verify the password.
     */
    public Request reset(char[] password, boolean explicitlyConfirmed, Callback<Void> callback) {
        RequestImpl request = begin(callback);
        if (!explicitlyConfirmed) { request.finish(Result.failure(Status.INVALID_INPUT)); return request; }
        char[] copy = null;
        if (password != null) {
            if (password.length == 0 || password.length > VaultCrypto.MAX_PASSWORD_CHARS) {
                request.finish(Result.failure(Status.INVALID_INPUT)); return request;
            }
            copy = password.clone();
            request.registerSecret(copy);
        }
        final char[] passwordCopy = copy;
        execute(request, () -> {
            VaultKey verified = null;
            VaultRepository repository = null;
            boolean ownsRepository = false;
            boolean resetFilesInvoked = false;
            try {
                // Recheck inside the serialized worker. Only a durable marker written after
                // successful password authentication permits an authentication-free continuation.
                if (!isResetPending()) {
                    if (passwordCopy == null) { request.finish(Result.failure(Status.INVALID_INPUT)); return; }
                    VaultSession active = VaultSession.activeSession();
                    if (active == null) {
                        repository = repositoryOpener.open(vaultDirectory());
                        ownsRepository = true;
                    } else repository = active.repository();
                    Header header = repository.loadHeader();
                    verified = VaultCrypto.unlockWithPassword(header, passwordCopy);
                    if (active != null && !active.matchesKey(verified)) {
                        request.finish(Result.failure(Status.INCORRECT_PASSWORD)); return;
                    }
                }
                if (!request.canContinue()) return;
                if (ownsRepository && repository != null) {
                    repository.close();
                    repository = null;
                    ownsRepository = false;
                }
                if (!request.markIrreversible()) return;
                VaultSession session = VaultSession.activeSession();
                if (session != null) session.lock();
                resetFilesInvoked = true;
                resetFiles.reset(noBackupDirectory, aliasCleaner);
                request.finish(Result.success(null));
            } catch (Throwable e) {
                if (isResetPending()) request.finish(Result.failure(Status.RESET_INCOMPLETE));
                else if (resetFilesInvoked && !Files.exists(vaultDirectory().toPath(), LinkOption.NOFOLLOW_LINKS)) {
                    request.finish(Result.success(null));
                } else request.finish(Result.failure(mapFailure(e, true)));
            } finally {
                if (ownsRepository && repository != null) repository.close();
                if (verified != null) verified.close();
                wipe(passwordCopy);
            }
        });
        return request;
    }

    @Override public void close() {
        if (!closed.compareAndSet(false, true)) return;
        synchronized (REQUEST_LOCK) {
            if (activeRequest != null && activeRequest.owner == this) activeRequest.cancel();
        }
        worker.shutdown();
    }

    private RequestImpl begin(Callback<?> callback) {
        RequestImpl request = new RequestImpl(this, callback);
        if (closed.get()) { request.finish(Result.failure(Status.CANCELLED)); return request; }
        synchronized (REQUEST_LOCK) {
            if (activeRequest != null && !activeRequest.isComplete()) {
                request.finish(Result.failure(Status.REQUEST_IN_PROGRESS));
            } else activeRequest = request;
        }
        return request;
    }

    private void execute(RequestImpl request, Runnable operation) {
        if (!request.canContinue()) return;
        try {
            Future<?> future = worker.submit(() -> {
                request.workerStarted();
                try { if (request.canContinue()) operation.run(); }
                finally { request.workerFinished(); }
            });
            request.setFuture(future);
        } catch (RuntimeException e) { request.clearSecretsIfWorkerIdle(); request.finish(Result.failure(Status.STORAGE_FAILURE)); }
    }

    private void adoptBiometricKey(RequestImpl request, VaultKey key) {
        VaultRepository repository = null;
        boolean transferred = false;
        try {
            if (key == null || key.isClosed()) { request.finish(Result.failure(Status.AUTHENTICATION_FAILED)); return; }
            if (!request.canContinue()) return;
            repository = repositoryOpener.open(vaultDirectory());
            repository.unlock(key);
            if (!request.canContinue()) return;
            VaultSession session = VaultSession.adopt(repository, key);
            repository = null; transferred = true;
            request.finish(Result.success(session));
        } catch (Throwable e) { request.finish(Result.failure(mapFailure(e, false))); }
        finally { if (repository != null) repository.close(); if (!transferred && key != null) key.close(); }
    }

    private void persistHeaderUpdate(RequestImpl request, VaultRepository repository, Header oldHeader, VaultHeaderUpdate update) {
        if (update == null) { request.finish(Result.failure(Status.INVALID_INPUT)); return; }
        try {
            if (!request.markIrreversible()) { discardUpdate(update); return; }
            headerPersister.replace(repository, oldHeader, update.header());
            update.onHeaderPersisted();
            request.finish(Result.success(null));
        } catch (Throwable e) {
            boolean definitelyOld = false;
            try { definitelyOld = sameHeader(repository.loadHeader(), oldHeader); }
            catch (Throwable ignored) { }
            if (definitelyOld) discardUpdate(update);
            request.finish(Result.failure(mapFailure(e, false)));
        }
    }

    private void discardUpdate(VaultHeaderUpdate update) {
        try { update.discardIfHeaderNotPersisted(); } catch (Throwable ignored) { }
    }

    private void cleanupFailedSetup(Header expected) throws Exception {
        VaultStore cleanup = storeOpener.open(vaultDirectory());
        try {
            try {
                Header actual = cleanup.loadHeader();
                if (!sameHeader(actual, expected)) return;
                resetFiles.reset(noBackupDirectory, aliasCleaner);
            } catch (VaultStorageException e) {
                if (e.kind() == VaultStorageException.Kind.NOT_INITIALIZED) cleanup.discardIncompleteInitialization();
                else throw e;
            }
        } finally { cleanup.close(); }
    }

    /** Read-only indicator used to offer a retry after an authenticated reset was interrupted. */
    public boolean hasPendingReset() {
        return resetFiles.isPending(noBackupDirectory);
    }

    private boolean isResetPending() { return hasPendingReset(); }

    private File vaultDirectory() { return new File(noBackupDirectory, "vault"); }

    private static boolean sameHeader(Header a, Header b) {
        if (a == null || b == null) return false;
        byte[] left = null, right = null;
        try { left = a.encode(); right = b.encode(); return Arrays.equals(left, right); }
        finally { wipe(left); wipe(right); }
    }

    private static Status mapFailure(Throwable error, boolean passwordOperation) {
        Throwable current = error;
        while (current != null) {
            if (current instanceof VaultException) {
                VaultException.Kind kind = ((VaultException) current).kind();
                if (kind == VaultException.Kind.AUTH_FAILED) return passwordOperation ? Status.INCORRECT_PASSWORD : Status.AUTHENTICATION_FAILED;
                if (kind == VaultException.Kind.INVALID_ARGUMENT) return Status.INVALID_INPUT;
                if (kind == VaultException.Kind.BAD_FORMAT) return Status.HEADER_CORRUPT;
                if (kind == VaultException.Kind.UNSUPPORTED_VERSION) return Status.UNSUPPORTED_VERSION;
                return Status.CRYPTO_FAILURE;
            }
            if (current instanceof VaultStorageException) {
                switch (((VaultStorageException) current).kind()) {
                    case NOT_INITIALIZED: return Status.NOT_INITIALIZED;
                    case ALREADY_INITIALIZED: return Status.ALREADY_INITIALIZED;
                    case AUTHENTICATION_FAILED: return passwordOperation ? Status.INCORRECT_PASSWORD : Status.AUTHENTICATION_FAILED;
                    case HEADER_CORRUPT: return Status.HEADER_CORRUPT;
                    case INVALID_INPUT: return Status.INVALID_INPUT;
                    case UNSUPPORTED_VERSION: return Status.UNSUPPORTED_VERSION;
                    case RECOVERY_REQUIRED: return Status.RECOVERY_REQUIRED;
                    case LOCKED: return Status.SESSION_LOCKED;
                    default: return Status.STORAGE_FAILURE;
                }
            }
            if (current instanceof VaultSession.SessionException) {
                return ((VaultSession.SessionException) current).kind() == VaultSession.SessionException.Kind.ALREADY_UNLOCKED
                        ? Status.SESSION_ALREADY_UNLOCKED : Status.AUTHENTICATION_FAILED;
            }
            if (current instanceof IllegalArgumentException) return Status.INVALID_INPUT;
            current = current.getCause();
        }
        return Status.STORAGE_FAILURE;
    }

    private static Status mapBiometric(BioReason reason) {
        if (reason == null) return Status.BIOMETRIC_UNAVAILABLE;
        switch (reason) {
            case CANCELLED: return Status.BIOMETRIC_CANCELLED;
            case LOCKED_OUT: return Status.BIOMETRIC_LOCKED_OUT;
            case KEY_INVALIDATED: return Status.BIOMETRIC_KEY_INVALIDATED;
            case AUTH_FAILED: return Status.AUTHENTICATION_FAILED;
            case NO_HARDWARE: case NO_ENROLLED_BIOMETRICS: case KEY_NOT_FOUND:
            case UNSUPPORTED_SECURITY_LEVEL: case CRYPTO_UNAVAILABLE: case PROMPT_ERROR:
            case INVALID_STATE: return Status.BIOMETRIC_UNAVAILABLE;
            default: return Status.BIOMETRIC_UNAVAILABLE;
        }
    }

    interface VaultStoreOpener { VaultStore open(File directory) throws VaultStorageException; }
    interface VaultRepositoryOpener { VaultRepository open(File directory) throws VaultStorageException; }
    interface HeaderPersister { void replace(VaultRepository repository, Header oldHeader, Header replacement) throws Exception; }
    interface AliasCleaner { void deleteVaultAliases() throws Exception; }
    interface ResetFiles {
        boolean isPending(File parent);
        void reset(File parent, AliasCleaner aliases) throws Exception;
    }

    interface VaultBiometricToken extends AutoCloseable { @Override void close(); }
    interface VaultHeaderUpdate {
        Header header();
        void onHeaderPersisted() throws Exception;
        void discardIfHeaderNotPersisted() throws Exception;
    }
    interface VaultBiometricRequest { void cancel(); }
    interface BioCallback<T> {
        void onSuccess(T value);
        void onFailure(BioReason reason);
        default void onAttemptFailed() { }
    }
    enum BioReason { CANCELLED, NO_HARDWARE, NO_ENROLLED_BIOMETRICS, LOCKED_OUT, LOCKED_OUT_PERMANENT,
        KEY_INVALIDATED, KEY_NOT_FOUND, AUTH_FAILED, UNSUPPORTED_SECURITY_LEVEL, CRYPTO_UNAVAILABLE, INVALID_STATE, PROMPT_ERROR }
    interface BiometricBridge {
        VaultBiometricToken reauthenticateForEnrollment(Header header, char[] password) throws Exception;
        VaultBiometricRequest enroll(Activity activity, VaultBiometricToken authorization, String title, BioCallback<VaultHeaderUpdate> callback);
        VaultBiometricRequest unlock(Activity activity, Header header, String title, BioCallback<VaultKey> callback);
        VaultHeaderUpdate disableAfterPasswordReauthentication(Header header, char[] password) throws Exception;
    }

    private final class FrameworkBiometricBridge implements BiometricBridge {
        @Override public VaultBiometricToken reauthenticateForEnrollment(Header header, char[] password) throws VaultException {
            return new FrameworkToken(VaultBiometric.reauthenticateWithPassword(header, password));
        }
        @Override public VaultBiometricRequest enroll(Activity activity, VaultBiometricToken authorization, String title, BioCallback<VaultHeaderUpdate> callback) {
            VaultBiometric.PasswordAuthorization token = ((FrameworkToken) authorization).authorization;
            VaultBiometric.Request request = VaultBiometric.enroll(activity, token, title, new VaultBiometric.Callback<VaultBiometric.HeaderUpdate>() {
                @Override public void onSuccess(VaultBiometric.HeaderUpdate update) { callback.onSuccess(new FrameworkHeaderUpdate(update)); }
                @Override public void onFailure(VaultBiometric.Failure failure) { callback.onFailure(mapFailure(failure)); }
                @Override public void onAuthenticationAttemptFailed() { callback.onAttemptFailed(); }
            });
            return request::cancel;
        }
        @Override public VaultBiometricRequest unlock(Activity activity, Header header, String title, BioCallback<VaultKey> callback) {
            VaultBiometric.Request request = VaultBiometric.unlock(activity, header, title, new VaultBiometric.Callback<VaultKey>() {
                @Override public void onSuccess(VaultKey key) { callback.onSuccess(key); }
                @Override public void onFailure(VaultBiometric.Failure failure) { callback.onFailure(mapFailure(failure)); }
                @Override public void onAuthenticationAttemptFailed() { callback.onAttemptFailed(); }
            });
            return request::cancel;
        }
        @Override public VaultHeaderUpdate disableAfterPasswordReauthentication(Header header, char[] password) throws VaultException {
            return new FrameworkHeaderUpdate(VaultBiometric.disableAfterPasswordReauthentication(header, password));
        }
        private BioReason mapFailure(VaultBiometric.Failure failure) {
            return failure == null ? BioReason.PROMPT_ERROR : mapReason(failure.reason());
        }
        private BioReason mapReason(VaultBiometric.Reason reason) {
            if (reason == null) return BioReason.PROMPT_ERROR;
            switch (reason) {
                case CANCELLED: return BioReason.CANCELLED;
                case NO_HARDWARE: return BioReason.NO_HARDWARE;
                case NO_ENROLLED_BIOMETRICS: return BioReason.NO_ENROLLED_BIOMETRICS;
                case LOCKED_OUT: case LOCKED_OUT_PERMANENT: return BioReason.LOCKED_OUT;
                case KEY_INVALIDATED: return BioReason.KEY_INVALIDATED;
                case KEY_NOT_FOUND: return BioReason.KEY_NOT_FOUND;
                case AUTH_FAILED: return BioReason.AUTH_FAILED;
                case UNSUPPORTED_SECURITY_LEVEL: return BioReason.UNSUPPORTED_SECURITY_LEVEL;
                case CRYPTO_UNAVAILABLE: return BioReason.CRYPTO_UNAVAILABLE;
                case INVALID_STATE: return BioReason.INVALID_STATE;
                default: return BioReason.PROMPT_ERROR;
            }
        }
    }

    private static final class FrameworkToken implements VaultBiometricToken {
        final VaultBiometric.PasswordAuthorization authorization;
        FrameworkToken(VaultBiometric.PasswordAuthorization authorization) { this.authorization = authorization; }
        @Override public void close() { authorization.close(); }
    }

    private static final class FrameworkHeaderUpdate implements VaultHeaderUpdate {
        final VaultBiometric.HeaderUpdate update;
        FrameworkHeaderUpdate(VaultBiometric.HeaderUpdate update) { this.update = update; }
        @Override public Header header() { return update.header(); }
        @Override public void onHeaderPersisted() throws GeneralSecurityException { update.onHeaderPersisted(); }
        @Override public void discardIfHeaderNotPersisted() throws GeneralSecurityException { update.discardIfHeaderNotPersisted(); }
    }

    private static final class AndroidKeystoreAliasCleaner implements AliasCleaner {
        @Override public void deleteVaultAliases() throws Exception {
            KeyStore keyStore = KeyStore.getInstance("AndroidKeyStore"); keyStore.load(null);
            Enumeration<String> aliases = keyStore.aliases();
            while (aliases.hasMoreElements()) {
                String alias = aliases.nextElement();
                if (alias.startsWith(BIO_ALIAS_PREFIX)) keyStore.deleteEntry(alias);
            }
        }
    }

    static final class AtomicResetFiles implements ResetFiles {
        @Override public boolean isPending(File parent) {
            if (parent == null) return true;
            if (new File(parent, RESET_MARKER).exists()) return true;
            File[] children = parent.listFiles();
            if (children == null) return false;
            for (File child : children) if (child.getName().startsWith(RESET_PREFIX)) return true;
            return false;
        }

        @Override public void reset(File parent, AliasCleaner aliases) throws Exception {
            if (parent == null) throw new IOException("Reset parent unavailable");
            Files.createDirectories(parent.toPath());
            Path parentPath = parent.getCanonicalFile().toPath();
            Path marker = parentPath.resolve(RESET_MARKER);
            if (!Files.exists(marker, LinkOption.NOFOLLOW_LINKS)) {
                try (FileChannel channel = FileChannel.open(marker, java.nio.file.StandardOpenOption.CREATE_NEW, java.nio.file.StandardOpenOption.WRITE)) {
                    channel.force(true);
                }
                syncDirectory(parentPath);
            }
            Path vault = parentPath.resolve("vault");
            if (Files.exists(vault, LinkOption.NOFOLLOW_LINKS)) {
                Path quarantine = parentPath.resolve(RESET_PREFIX + java.util.UUID.randomUUID());
                Files.move(vault, quarantine, StandardCopyOption.ATOMIC_MOVE);
                syncDirectory(parentPath);
            }
            File[] children = parent.listFiles();
            if (children == null) throw new IOException("Cannot enumerate no-backup directory");
            for (File child : children) {
                if (child.getName().startsWith(RESET_PREFIX)) deleteTree(child.toPath());
            }
            if (Files.exists(vault, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Vault path remains after reset");
            // Make removal of the Vault directory durable before deleting its biometric keys.
            syncDirectory(parentPath);
            aliases.deleteVaultAliases();
            Files.delete(marker);
            syncDirectory(parentPath);
        }

        private static void deleteTree(Path path) throws IOException {
            Files.walkFileTree(path, new SimpleFileVisitor<Path>() {
                @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    Files.delete(file); return FileVisitResult.CONTINUE;
                }
                @Override public FileVisitResult postVisitDirectory(Path dir, IOException error) throws IOException {
                    if (error != null) throw error;
                    Files.delete(dir); return FileVisitResult.CONTINUE;
                }
            });
        }

        private static void syncDirectory(Path directory) throws IOException {
            if ("Dalvik".equalsIgnoreCase(System.getProperty("java.vm.name", ""))) {
                java.io.FileDescriptor descriptor = null;
                try {
                    descriptor = Os.open(directory.toString(), OsConstants.O_RDONLY, 0);
                    Os.fsync(descriptor);
                    return;
                } catch (ErrnoException e) { throw new IOException("Could not sync reset directory", e); }
                finally {
                    if (descriptor != null) try { Os.close(descriptor); }
                    catch (ErrnoException e) { throw new IOException("Could not close reset directory handle", e); }
                }
            }
            try (FileChannel channel = FileChannel.open(directory, java.nio.file.StandardOpenOption.READ)) { channel.force(true); }
            catch (IOException e) {
                if (!System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).contains("windows")) throw e;
            }
        }
    }

    private static void closeQuietly(AutoCloseable closeable) {
        if (closeable != null) try { closeable.close(); } catch (Exception ignored) { }
    }

    private static void wipe(char[] value) { if (value != null) Arrays.fill(value, '\0'); }
    private static void wipe(byte[] value) { if (value != null) Arrays.fill(value, (byte) 0); }

    private static final class RequestImpl implements Request {
        final VaultAuthController owner;
        final Callback<Object> callback;
        private volatile Future<?> future;
        private volatile VaultBiometricRequest biometricRequest;
        private volatile boolean complete;
        private volatile boolean cancelled;
        private volatile boolean irreversible;
        private volatile boolean workerStarted;
        private final java.util.List<char[]> secrets = new java.util.ArrayList<>();
        private final java.util.IdentityHashMap<Object, Runnable> pendingCleanup = new java.util.IdentityHashMap<>();

        @SuppressWarnings("unchecked") RequestImpl(VaultAuthController owner, Callback<?> callback) {
            this.owner = owner; this.callback = (Callback<Object>) callback;
        }

        void setFuture(Future<?> value) {
            future = value;
        }

        void setBiometricRequest(VaultBiometricRequest value) {
            biometricRequest = value;
            if (cancelled && value != null) value.cancel();
        }

        boolean canContinue() { return !complete && !cancelled; }
        synchronized void registerSecret(char[] value) {
            if (value == null) return;
            if (complete || cancelled) wipe(value); else secrets.add(value);
        }
        synchronized boolean trackCleanup(Object resource, Runnable cleanup) {
            if (resource == null || cleanup == null || complete || cancelled) return false;
            pendingCleanup.put(resource, cleanup); return true;
        }
        synchronized boolean claimCleanup(Object resource) {
            if (!canContinue()) return false;
            return pendingCleanup.remove(resource) != null;
        }
        void workerStarted() { workerStarted = true; }
        void workerFinished() { clearSecrets(); }
        void clearSecretsIfWorkerIdle() { if (!workerStarted) clearSecrets(); }
        private synchronized void clearSecrets() {
            for (char[] secret : secrets) wipe(secret);
            secrets.clear();
        }
        boolean markIrreversible() {
            synchronized (this) { if (!canContinue()) return false; irreversible = true; return true; }
        }

        @Override public boolean cancel() {
            VaultBiometricRequest prompt;
            java.util.List<Runnable> cleanup;
            synchronized (this) {
                if (complete || irreversible) return false;
                cancelled = true;
                prompt = biometricRequest;
                cleanup = new java.util.ArrayList<>(pendingCleanup.values());
                pendingCleanup.clear();
            }
            if (prompt != null) prompt.cancel();
            clearSecretsIfWorkerIdle();
            for (Runnable action : cleanup) try { action.run(); } catch (Throwable ignored) { }
            finish(Result.failure(Status.CANCELLED));
            return true;
        }

        @Override public boolean isComplete() { return complete; }

        @SuppressWarnings("unchecked") <T> void finish(Result<T> requested) {
            Result<Object> result = (Result<Object>) requested;
            Callback<Object> listener;
            java.util.List<Runnable> cleanup;
            synchronized (this) {
                if (complete) { closeResult(result.value); return; }
                if (cancelled) { closeResult(result.value); result = Result.failure(Status.CANCELLED); }
                complete = true;
                listener = callback;
                cleanup = new java.util.ArrayList<>(pendingCleanup.values());
                pendingCleanup.clear();
            }
            for (Runnable action : cleanup) try { action.run(); } catch (Throwable ignored) { }
            clearSecretsIfWorkerIdle();
            synchronized (REQUEST_LOCK) { if (activeRequest == this) activeRequest = null; }
            Result<Object> finalResult = result;
            if (listener != null) owner.mainExecutor.execute(() -> {
                try { listener.onResult(finalResult); }
                catch (Throwable e) { closeResult(finalResult.value); }
            });
        }

        void notifyBiometricAttemptFailed() {
            Callback<Object> listener = callback;
            if (listener != null && canContinue()) owner.mainExecutor.execute(() -> {
                if (canContinue()) listener.onBiometricAttemptFailed();
            });
        }

        private static void closeResult(Object value) {
            if (value instanceof AutoCloseable) closeQuietly((AutoCloseable) value);
        }
    }
}
