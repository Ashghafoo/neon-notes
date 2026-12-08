package com.neon.notes.vault;

import android.content.Context;

import com.neon.notes.core.VaultCrypto;
import com.neon.notes.core.VaultCrypto.Header;
import com.neon.notes.core.VaultCrypto.VaultException;
import com.neon.notes.core.VaultCrypto.VaultKey;

import java.security.SecureRandom;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/** Owns the active VaultKey and repository for one authenticated Vault session. */
public final class VaultSession implements AutoCloseable {
    private static final AtomicReference<VaultSession> ACTIVE = new AtomicReference<>();

    private VaultKey ownedKey;
    private VaultRepository repository;
    private boolean locked;

    private VaultSession(VaultRepository repository, VaultKey key) {
        this.repository = repository;
        this.ownedKey = key;
    }

    /** Opens the production no-backup Vault and transfers key ownership only on success. */
    public static VaultSession open(Context context, VaultKey authorizedKey) throws VaultStorageException, SessionException {
        if (authorizedKey == null || authorizedKey.isClosed()) throw new SessionException(SessionException.Kind.INVALID_KEY);
        VaultRepository repository = VaultRepository.open(context);
        try {
            repository.unlock(authorizedKey);
            return adopt(repository, authorizedKey);
        } catch (VaultStorageException | SessionException e) {
            repository.close();
            throw e;
        }
    }

    /** Package-private adoption path for setup and isolated JVM tests. */
    static VaultSession adopt(VaultRepository repository, VaultKey key) throws SessionException {
        if (repository == null || key == null || key.isClosed() || !repository.isUnlocked()) {
            throw new SessionException(SessionException.Kind.INVALID_KEY);
        }
        VaultSession session = new VaultSession(repository, key);
        if (!ACTIVE.compareAndSet(null, session)) throw new SessionException(SessionException.Kind.ALREADY_UNLOCKED);
        return session;
    }

    /** Returns the active repository while this session is unlocked. The repository closes on lock. */
    public synchronized VaultRepository repository() throws VaultStorageException {
        requireUnlocked();
        return repository;
    }

    public synchronized boolean isUnlocked() {
        return !locked && ownedKey != null && !ownedKey.isClosed() && repository != null && repository.isUnlocked();
    }

    public static boolean hasActiveSession() {
        VaultSession session = ACTIVE.get();
        return session != null && session.isUnlocked();
    }

    static VaultSession activeSession() { return ACTIVE.get(); }

    /** Idempotently closes the owned key and repository and releases the process-wide session slot. */
    public void lock() {
        VaultKey key;
        VaultRepository store;
        synchronized (this) {
            if (locked) return;
            locked = true;
            key = ownedKey; ownedKey = null;
            store = repository; repository = null;
        }
        if (store != null) store.close();
        if (key != null) key.close();
        ACTIVE.compareAndSet(this, null);
    }

    @Override public void close() { lock(); }

    /** Proves equality with a password-unwrapped key by an in-memory authenticated challenge. */
    synchronized boolean matchesKey(VaultKey candidate) throws VaultException, VaultStorageException {
        requireUnlocked();
        if (candidate == null || candidate.isClosed()) return false;
        byte[] challenge = new byte[32];
        byte[] envelope = null;
        byte[] recovered = null;
        try {
            new SecureRandom().nextBytes(challenge);
            String id = "session-key-check-" + UUID.randomUUID();
            envelope = VaultCrypto.encryptNote(ownedKey, id, challenge);
            recovered = VaultCrypto.decryptNote(candidate, id, envelope);
            return constantTimeEquals(challenge, recovered);
        } catch (VaultException e) {
            if (e.kind() == VaultException.Kind.AUTH_FAILED) return false;
            throw e;
        } finally {
            wipe(challenge); wipe(envelope); wipe(recovered);
        }
    }

    /** Rewraps this session's same owned VaultKey without returning or copying it. */
    synchronized Header rewrapPassword(Header current, char[] newPassword, int iterations)
            throws VaultException, VaultStorageException {
        requireUnlocked();
        return VaultCrypto.rewrapPassword(current, ownedKey, newPassword, iterations);
    }

    private void requireUnlocked() throws VaultStorageException {
        if (!isUnlocked()) throw new VaultStorageException(VaultStorageException.Kind.LOCKED, "Vault session is locked");
    }

    private static boolean constantTimeEquals(byte[] a, byte[] b) {
        if (a == null || b == null) return false;
        int diff = a.length ^ b.length;
        int n = Math.max(a.length, b.length);
        for (int i = 0; i < n; i++) diff |= (i < a.length ? a[i] : 0) ^ (i < b.length ? b[i] : 0);
        return diff == 0;
    }

    private static void wipe(byte[] bytes) { if (bytes != null) Arrays.fill(bytes, (byte) 0); }

    public static final class SessionException extends Exception {
        public enum Kind { ALREADY_UNLOCKED, INVALID_KEY }
        private final Kind kind;
        SessionException(Kind kind) { super(kind.name()); this.kind = kind; }
        public Kind kind() { return kind; }
    }
}
