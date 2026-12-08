package com.neon.notes.vault;

import android.content.Context;

import com.neon.notes.core.Model;
import com.neon.notes.core.VaultCrypto.Header;
import com.neon.notes.core.VaultCrypto.VaultKey;

import java.io.File;
import java.util.Arrays;
import java.util.List;

/**
 * Vault-only bridge between the existing note model and encrypted {@link VaultStore} records.
 * It never delegates to, or writes through, the ordinary note Store.
 */
public final class VaultRepository implements AutoCloseable {
    private final VaultStore store;
    private boolean closed;

    private VaultRepository(VaultStore store) { this.store = store; }

    /** Opens the independent vault under Context.getNoBackupFilesDir()/vault, initially locked. */
    public static VaultRepository open(Context context) throws VaultStorageException {
        return new VaultRepository(VaultStore.open(context));
    }

    /** Package-private file entry point used only by standalone JVM tests. */
    static VaultRepository open(File vaultDirectory) {
        return new VaultRepository(new VaultStore(vaultDirectory));
    }

    /** Creates the empty vault header. Header creation does not implicitly unlock the vault. */
    public synchronized void initialize(Header validHeader) throws VaultStorageException {
        requireOpen();
        store.initialize(validHeader);
    }

    public synchronized Header loadHeader() throws VaultStorageException {
        requireOpen();
        return store.loadHeader();
    }

    /**
     * Persists an exact caller-prepared header replacement using VaultStore's atomic CAS.
     * Callers must use approved VaultCrypto wrapper/rewrap APIs and ensure the replacement
     * protects the same VaultKey. This method cannot prove that relationship. Keystore alias
     * deletion, if any, belongs after this method returns successfully and header durability is
     * confirmed by VaultStore.
     */
    public synchronized void replaceHeader(Header expected, Header replacement) throws VaultStorageException {
        requireOpen();
        store.replaceHeader(expected, replacement);
    }

    /** Borrows an already-authorized key. The caller retains ownership and must close it. */
    public synchronized void unlock(VaultKey authorizedKey) throws VaultStorageException {
        requireOpen();
        store.unlock(authorizedKey);
    }

    /** Drops the repository's borrowed-key reference; it never closes the caller's key. */
    public synchronized void lock() {
        if (!closed) store.lock();
    }

    public synchronized boolean isUnlocked() { return !closed && store.isUnlocked(); }

    /** Returns a fresh opaque UUID v4 suitable for retry-safe {@link #create(String, Model.Note)}. */
    public static String newNoteId() { return VaultStore.newNoteId(); }

    /** Creates an active Vault record and returns its opaque storage ID. */
    public synchronized String create(Model.Note note) throws VaultStorageException {
        return create(newNoteId(), note);
    }

    /** Stable-ID creation overload for callers that must retry after an ambiguous I/O result. */
    public synchronized String create(String opaqueRecordId, Model.Note note) throws VaultStorageException {
        requireOpen();
        requireUnlocked();
        byte[] payload = encode(note, opaqueRecordId);
        try {
            return store.createNote(opaqueRecordId, payload);
        } finally { wipe(payload); }
    }

    /** Loads an active record and returns a new, caller-owned model object. No note is cached. */
    public synchronized Model.Note load(String opaqueRecordId) throws VaultStorageException {
        requireOpen();
        requireUnlocked();
        byte[] payload = store.loadNote(opaqueRecordId);
        try { return decode(payload, opaqueRecordId); }
        finally { wipe(payload); }
    }

    /** Loads a note that is in Vault Trash (read-only, for the Trash list). */
    public synchronized Model.Note loadTrashed(String opaqueRecordId) throws VaultStorageException {
        requireOpen();
        requireUnlocked();
        byte[] payload = store.loadTrashedNote(opaqueRecordId);
        try { return decode(payload, opaqueRecordId); }
        finally { wipe(payload); }
    }

    /** Updates an existing active record without permitting its logical Model.Note ID to change. */
    public synchronized void update(String opaqueRecordId, Model.Note note) throws VaultStorageException {
        requireOpen();
        requireUnlocked();
        byte[] oldPayload = store.loadNote(opaqueRecordId);
        try {
            Model.Note previous = decode(oldPayload, opaqueRecordId);
            if (note == null || previous.id == null || !previous.id.equals(note.id)) {
                throw invalid("An update must preserve the existing logical note ID");
            }
        } finally { wipe(oldPayload); }

        byte[] payload = encode(note, opaqueRecordId);
        try { store.updateNote(opaqueRecordId, payload); }
        finally { wipe(payload); }
    }

    public synchronized List<String> listNoteIds() throws VaultStorageException {
        requireOpen(); requireUnlocked(); return store.listNoteIds();
    }

    public synchronized void moveToTrash(String opaqueRecordId) throws VaultStorageException {
        requireOpen(); requireUnlocked(); store.moveToTrash(opaqueRecordId);
    }

    public synchronized List<String> listTrashIds() throws VaultStorageException {
        requireOpen(); requireUnlocked(); return store.listTrashIds();
    }

    public synchronized void restoreFromTrash(String opaqueRecordId) throws VaultStorageException {
        requireOpen(); requireUnlocked(); store.restoreFromTrash(opaqueRecordId);
    }

    public synchronized void permanentlyDelete(String opaqueRecordId) throws VaultStorageException {
        requireOpen(); requireUnlocked(); store.permanentlyDelete(opaqueRecordId);
    }

    /** Drops borrowed references and closes only the VaultStore owned by this repository. */
    @Override public synchronized void close() {
        if (closed) return;
        store.lock();
        store.close();
        closed = true;
    }

    private static byte[] encode(Model.Note note, String recordId) throws VaultStorageException {
        try { return VaultNoteCodec.encode(note, recordId); }
        catch (VaultNoteCodec.CodecException e) { throw mapCodec(e, false); }
    }

    private static Model.Note decode(byte[] payload, String recordId) throws VaultStorageException {
        try { return VaultNoteCodec.decode(payload, recordId); }
        catch (VaultNoteCodec.CodecException e) { throw mapCodec(e, true); }
    }

    private static VaultStorageException mapCodec(VaultNoteCodec.CodecException e, boolean reading) {
        VaultStorageException.Kind kind;
        switch (e.kind()) {
            case ID_MISMATCH:
            case BAD_FORMAT: kind = VaultStorageException.Kind.RECORD_CORRUPT; break;
            case UNSUPPORTED_VERSION: kind = VaultStorageException.Kind.UNSUPPORTED_VERSION; break;
            case TOO_LARGE: kind = reading ? VaultStorageException.Kind.RECORD_CORRUPT : VaultStorageException.Kind.INVALID_INPUT; break;
            case INVALID_INPUT: kind = VaultStorageException.Kind.INVALID_INPUT; break;
            default: kind = VaultStorageException.Kind.RECORD_CORRUPT;
        }
        return new VaultStorageException(kind, "Vault note payload could not be " + (reading ? "decoded" : "encoded"), e);
    }

    private void requireOpen() throws VaultStorageException {
        if (closed) throw new VaultStorageException(VaultStorageException.Kind.LOCKED, "Vault repository is closed");
    }

    private void requireUnlocked() throws VaultStorageException {
        if (!store.isUnlocked()) throw new VaultStorageException(VaultStorageException.Kind.LOCKED, "Vault repository is locked");
    }

    private static VaultStorageException invalid(String message) {
        return new VaultStorageException(VaultStorageException.Kind.INVALID_INPUT, message);
    }

    private static void wipe(byte[] bytes) { if (bytes != null) Arrays.fill(bytes, (byte) 0); }
}
