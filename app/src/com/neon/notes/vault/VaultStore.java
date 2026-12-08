package com.neon.notes.vault;

import android.content.Context;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;

import com.neon.notes.core.VaultCrypto;
import com.neon.notes.core.VaultCrypto.Header;
import com.neon.notes.core.VaultCrypto.VaultException;
import com.neon.notes.core.VaultCrypto.VaultKey;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Independent encrypted storage for a single vault. The supplied VaultKey is borrowed:
 * this object never closes or copies it and callers must close it when their session ends.
 *
 * Production callers should use {@link #open(Context)} so files live under
 * getNoBackupFilesDir()/vault. The package-private File constructor is for JVM tests.
 */
public final class VaultStore implements AutoCloseable {
    private static final Object PROCESS_LOCK = new Object();
    private static final byte[] RECORD_MAGIC = new byte[] { 'N', 'V', 'R', 'D' };
    private static final int RECORD_VERSION = 1;
    private static final int UUID_BYTES = 36;
    private static final int RECORD_FIXED_BYTES = 4 + 1 + 1 + UUID_BYTES + 1 + 4;
    private static final int MAX_HEADER_BYTES = 264;
    private static final int MIN_HEADER_BYTES = 88;
    private static final int MAX_ENVELOPE_BYTES = VaultCrypto.MAX_NOTE_BYTES + 34;
    private static final int MAX_RECORD_PLAINTEXT = VaultCrypto.MAX_NOTE_BYTES;
    private static final int MAX_PAYLOAD_BYTES = MAX_RECORD_PLAINTEXT - RECORD_FIXED_BYTES;

    private final File root;
    private final File recordsDirectory;
    private final CommitHook commitHook;
    private VaultKey borrowedKey;

    /** Opens the independent no-backup vault directory. The returned store is locked. */
    public static VaultStore open(Context context) throws VaultStorageException {
        if (context == null) throw error(VaultStorageException.Kind.INVALID_INPUT, "Context is null");
        File noBackup = context.getNoBackupFilesDir();
        if (noBackup == null) throw error(VaultStorageException.Kind.STORAGE_IO, "No-backup directory is unavailable");
        return new VaultStore(new File(noBackup, "vault"), null);
    }

    VaultStore(File vaultDirectory) {
        this(vaultDirectory, null);
    }

    VaultStore(File vaultDirectory, CommitHook hook) {
        if (vaultDirectory == null) throw new IllegalArgumentException("Vault directory is null");
        this.root = vaultDirectory.getAbsoluteFile();
        this.recordsDirectory = new File(root, "records");
        this.commitHook = hook;
    }

    /**
     * Borrows an already-authorized key. The caller retains ownership and must close it.
     * A closed key is detected on the next operation; it is never silently replaced.
     */
    public synchronized void unlock(VaultKey key) throws VaultStorageException {
        if (key == null || key.isClosed()) throw error(VaultStorageException.Kind.INVALID_INPUT, "Vault key is null or closed");
        if (borrowedKey != null && !borrowedKey.isClosed()) {
            throw error(VaultStorageException.Kind.INVALID_INPUT, "Lock the current borrowed key before unlocking with another key");
        }
        synchronized (PROCESS_LOCK) { readHeaderAndRecover(); }
        borrowedKey = key;
    }

    /** Drops this store's reference to the borrowed key and does not close the caller's key. */
    public synchronized void lock() {
        borrowedKey = null;
    }

    public synchronized boolean isUnlocked() {
        return borrowedKey != null && !borrowedKey.isClosed();
    }

    /** Creates the first header atomically. Existing data, including recovery artifacts, blocks creation. */
    public void initialize(Header header) throws VaultStorageException {
        byte[] encoded = encodeValidatedHeader(header);
        try {
            synchronized (this) {
                synchronized (PROCESS_LOCK) {
                    ensureDirectories();
                    recoverHeaderBackup();
                    File headerFile = headerFile();
                    if (existsNoFollow(headerFile)) throw error(VaultStorageException.Kind.ALREADY_INITIALIZED, "Vault header already exists");
                    if (!headerTemps().isEmpty() || hasNonHeaderData()) {
                        throw error(VaultStorageException.Kind.RECOVERY_REQUIRED, "Vault data exists without a committed header");
                    }
                    writeAtomic(headerFile, encoded, false);
                }
            }
        } finally { wipe(encoded); }
    }

    /** Loads and strictly validates the existing header. A corrupted header is never treated as a new vault. */
    public Header loadHeader() throws VaultStorageException {
        synchronized (PROCESS_LOCK) { return readHeaderAndRecover(); }
    }

    /**
     * Explicitly discards only uncommitted initial-header temporary files after recovery failed.
     * It refuses to run if a committed header or any record data exists. This is not a vault reset.
     */
    public void discardIncompleteInitialization() throws VaultStorageException {
        synchronized (PROCESS_LOCK) {
            ensureSafeDirectory(root, false);
            if (existsNoFollow(headerFile())) {
                throw error(VaultStorageException.Kind.ALREADY_INITIALIZED, "A committed header exists");
            }
            if (hasNonHeaderData()) {
                throw error(VaultStorageException.Kind.RECOVERY_REQUIRED, "Record data prevents discarding initialization state");
            }
            List<File> candidates = headerTemps();
            for (File candidate : candidates) {
                requireRegularFile(candidate, VaultStorageException.Kind.RECOVERY_REQUIRED);
                deleteTemp(candidate.toPath());
            }
            try { syncDirectory(root.toPath()); }
            catch (IOException e) { throw io("Could not sync incomplete initialization cleanup", e); }
        }
    }

    /**
     * Compare-and-swap header replacement. The caller must persist the exact current header it
     * previously loaded as expectedCurrent. HeaderUpdate alias cleanup remains the caller's
     * responsibility and must occur only after this call returns successfully.
     */
    public void replaceHeader(Header expectedCurrent, Header replacement) throws VaultStorageException {
        byte[] expected = encodeValidatedHeader(expectedCurrent);
        byte[] next = null;
        try {
            next = encodeValidatedHeader(replacement);
            synchronized (this) {
                requireUnlocked();
                synchronized (PROCESS_LOCK) {
                    Header current = readHeaderAndRecover();
                    byte[] actual = current.encode();
                    try {
                        if (!Arrays.equals(expected, actual)) {
                            throw error(VaultStorageException.Kind.RECOVERY_REQUIRED, "Header changed since it was loaded");
                        }
                    } finally { wipe(actual); }
                    writeAtomic(headerFile(), next, true);
                }
            }
        } finally { wipe(expected); wipe(next); }
    }

    /** Generates a collision-resistant opaque UUID v4 before a caller starts a create operation. */
    public static String newNoteId() {
        return UUID.randomUUID().toString();
    }

    /** Convenience creation API. Callers needing retry after ambiguous I/O should use the ID overload. */
    public String createNote(byte[] serializedNotePayload) throws VaultStorageException {
        return createNote(newNoteId(), serializedNotePayload);
    }

    /**
     * Creates a note at a caller-known opaque ID. Repeating the same ID and same authenticated
     * active payload is idempotent, so callers can safely resolve a lost success response.
     */
    public String createNote(String noteId, byte[] serializedNotePayload) throws VaultStorageException {
        String id = validateId(noteId);
        validatePayload(serializedNotePayload);
        synchronized (this) {
            requireUnlocked();
            synchronized (PROCESS_LOCK) {
                ensureReady();
                File target = noteFile(recordsDirectory, id);
                if (existsNoFollow(target)) {
                    requireRegularFile(target, VaultStorageException.Kind.RECORD_CORRUPT);
                    RecordData existing = decryptRecord(id, target);
                    try {
                        if (!existing.trashed && Arrays.equals(existing.payload, serializedNotePayload)) return id;
                        throw error(VaultStorageException.Kind.ALREADY_INITIALIZED, "Opaque note identifier already belongs to another record");
                    } finally { wipe(existing.payload); }
                }
                writeEncryptedRecord(id, false, serializedNotePayload, target, false);
                return id;
            }
        }
    }

    /** Replaces an active note without changing its opaque identity. */
    public void updateNote(String noteId, byte[] serializedNotePayload) throws VaultStorageException {
        validatePayload(serializedNotePayload);
        synchronized (this) {
            requireUnlocked();
            synchronized (PROCESS_LOCK) {
                ensureReady();
                String id = validateId(noteId);
                File record = noteFile(recordsDirectory, id);
                if (!existsNoFollow(record)) throw error(VaultStorageException.Kind.NOTE_NOT_FOUND, "Note does not exist");
                requireRegularFile(record, VaultStorageException.Kind.RECORD_CORRUPT);
                RecordData previous = decryptRecord(id, record);
                try {
                    if (previous.trashed) throw error(VaultStorageException.Kind.NOTE_NOT_FOUND, "Note is in trash");
                } finally { wipe(previous.payload); }
                writeEncryptedRecord(id, false, serializedNotePayload, record, true);
            }
        }
    }

    /** Decrypts and returns a copy of the stored serialized note payload. */
    public byte[] loadNote(String noteId) throws VaultStorageException {
        synchronized (this) {
            requireUnlocked();
            synchronized (PROCESS_LOCK) {
                ensureReady();
                String id = validateId(noteId);
                File file = noteFile(recordsDirectory, id);
                if (!existsNoFollow(file)) throw error(VaultStorageException.Kind.NOTE_NOT_FOUND, "Note does not exist");
                RecordData record = decryptRecord(id, file);
                if (record.trashed) {
                    wipe(record.payload);
                    throw error(VaultStorageException.Kind.NOTE_NOT_FOUND, "Note is in trash");
                }
                return record.payload;
            }
        }
    }

    /** Decrypts and returns a copy of a note that is currently in encrypted trash. */
    public byte[] loadTrashedNote(String noteId) throws VaultStorageException {
        synchronized (this) {
            requireUnlocked();
            synchronized (PROCESS_LOCK) {
                ensureReady();
                String id = validateId(noteId);
                File file = noteFile(recordsDirectory, id);
                if (!existsNoFollow(file)) throw error(VaultStorageException.Kind.NOTE_NOT_FOUND, "Note does not exist");
                requireRegularFile(file, VaultStorageException.Kind.RECORD_CORRUPT);
                RecordData record = decryptRecord(id, file);
                if (!record.trashed) {
                    wipe(record.payload);
                    throw error(VaultStorageException.Kind.NOTE_NOT_FOUND, "Note is not in trash");
                }
                return record.payload;
            }
        }
    }

    /** Lists only opaque active note identifiers; never reads or returns note content. */
    public List<String> listNoteIds() throws VaultStorageException {
        synchronized (this) {
            requireUnlocked();
            synchronized (PROCESS_LOCK) {
                ensureReady();
                return listIds(false);
            }
        }
    }

    /** Atomically changes the encrypted trash status; no trash-status filename or index is exposed. */
    public void moveToTrash(String noteId) throws VaultStorageException {
        setTrashed(noteId, true);
    }

    /** Atomically restores encrypted trash status and preserves the opaque identity. */
    public void restoreFromTrash(String noteId) throws VaultStorageException {
        setTrashed(noteId, false);
    }

    /** Lists only opaque identifiers in encrypted trash. */
    public List<String> listTrashIds() throws VaultStorageException {
        synchronized (this) {
            requireUnlocked();
            synchronized (PROCESS_LOCK) {
                ensureReady();
                return listIds(true);
            }
        }
    }

    /** Permanently removes the managed encrypted active or trashed record, if present. */
    public void permanentlyDelete(String noteId) throws VaultStorageException {
        synchronized (this) {
            requireUnlocked();
            synchronized (PROCESS_LOCK) {
                ensureReady();
                String id = validateId(noteId);
                File target = noteFile(recordsDirectory, id);
                if (target == null) throw error(VaultStorageException.Kind.NOTE_NOT_FOUND, "Note does not exist");
                if (!existsNoFollow(target)) throw error(VaultStorageException.Kind.NOTE_NOT_FOUND, "Note does not exist");
                requireRegularFile(target, VaultStorageException.Kind.RECORD_CORRUPT);
                try {
                    Files.delete(target.toPath());
                    syncDirectory(target.getParentFile().toPath());
                } catch (IOException e) { throw io("Could not permanently delete encrypted record", e); }
            }
        }
    }

    @Override public synchronized void close() {
        lock();
    }

    private void setTrashed(String noteId, boolean trashed) throws VaultStorageException {
        synchronized (this) {
            requireUnlocked();
            synchronized (PROCESS_LOCK) {
                ensureReady();
                String id = validateId(noteId);
                File record = noteFile(recordsDirectory, id);
                if (!existsNoFollow(record)) throw error(VaultStorageException.Kind.NOTE_NOT_FOUND, "Note does not exist");
                requireRegularFile(record, VaultStorageException.Kind.RECORD_CORRUPT);
                RecordData previous = decryptRecord(id, record);
                if (previous.trashed == trashed) { wipe(previous.payload); return; }
                byte[] framed = null, envelope = null;
                try {
                    framed = encodeRecord(id, trashed, previous.payload);
                    envelope = VaultCrypto.encryptNote(requireUnlocked(), id, framed);
                    writeAtomic(record, envelope, true);
                } catch (VaultException e) { throw mapCrypto(e, false); }
                catch (IllegalStateException e) { throw error(VaultStorageException.Kind.LOCKED, "Vault key is closed", e); }
                finally { wipe(previous.payload); wipe(framed); wipe(envelope); }
            }
        }
    }

    private void writeEncryptedRecord(String id, boolean trashed, byte[] payload, File target, boolean replace)
            throws VaultStorageException {
        byte[] framed = encodeRecord(id, trashed, payload);
        byte[] envelope = null;
        try {
            envelope = VaultCrypto.encryptNote(requireUnlocked(), id, framed);
            writeAtomic(target, envelope, replace);
        } catch (VaultException e) { throw mapCrypto(e, false); }
        catch (IllegalStateException e) { throw error(VaultStorageException.Kind.LOCKED, "Vault key is closed", e); }
        finally { wipe(framed); wipe(envelope); }
    }

    private void writeAtomic(File target, byte[] bytes, boolean replace) throws VaultStorageException {
        File parent = target.getParentFile();
        ensureDirectory(parent);
        Path targetPath = target.toPath();
        Path temporary = targetPath.resolveSibling(target.getName() + ".tmp-" + UUID.randomUUID());
        Path backup = targetPath.resolveSibling(target.getName() + ".bak");
        try {
            if (replace && Files.exists(backup, LinkOption.NOFOLLOW_LINKS)) {
                throw error(VaultStorageException.Kind.RECOVERY_REQUIRED, "A prior atomic replacement needs recovery");
            }
            if (existsNoFollow(target) && !replace) throw error(VaultStorageException.Kind.ALREADY_INITIALIZED, "Record already exists");
            if (existsNoFollow(target)) requireRegularFile(target, VaultStorageException.Kind.RECORD_CORRUPT);
            try (FileChannel channel = FileChannel.open(temporary,
                    StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                notifyHook(CommitStage.AFTER_TEMP_CREATE, target, temporary.toFile());
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) channel.write(buffer);
                channel.force(true);
            }
            notifyHook(CommitStage.AFTER_TEMP_SYNC, target, temporary.toFile());
            if (!replace && existsNoFollow(target)) throw error(VaultStorageException.Kind.ALREADY_INITIALIZED, "Record already exists");
            if (replace && !existsNoFollow(target)) throw error(VaultStorageException.Kind.RECOVERY_REQUIRED, "Replacement target disappeared");
            if (replace) {
                notifyHook(CommitStage.BEFORE_ATOMIC_MOVE, target, temporary.toFile());
                Files.move(targetPath, backup, StandardCopyOption.ATOMIC_MOVE);
                syncDirectory(parent.toPath());
                notifyHook(CommitStage.AFTER_BACKUP_SYNC, target, backup.toFile());
                Files.move(temporary, targetPath, StandardCopyOption.ATOMIC_MOVE);
                syncDirectory(parent.toPath());
                notifyHook(CommitStage.AFTER_ATOMIC_MOVE, target, backup.toFile());
                Files.delete(backup);
                syncDirectory(parent.toPath());
                notifyHook(CommitStage.AFTER_BACKUP_DELETE, target, backup.toFile());
            } else {
                notifyHook(CommitStage.BEFORE_ATOMIC_MOVE, target, temporary.toFile());
                Files.move(temporary, targetPath, StandardCopyOption.ATOMIC_MOVE);
                syncDirectory(parent.toPath());
                notifyHook(CommitStage.AFTER_ATOMIC_MOVE, target, temporary.toFile());
            }
        } catch (VaultStorageException e) {
            cleanupTemporaryUnlessInjectedCrash(temporary, e);
            throw e;
        } catch (InjectedCrash e) {
            // Simulates process death: deliberately leave an uncommitted encrypted temporary file.
            throw error(VaultStorageException.Kind.STORAGE_IO, "Interrupted encrypted file commit", e);
        } catch (AtomicMoveNotSupportedException e) {
            cleanupTemporary(temporary);
            throw error(VaultStorageException.Kind.STORAGE_IO, "Atomic replacement is unavailable on this filesystem", e);
        } catch (IOException e) {
            cleanupTemporary(temporary);
            throw io("Could not atomically write encrypted vault data", e);
        }
    }

    private void cleanupTemporaryUnlessInjectedCrash(Path temporary, VaultStorageException failure) {
        Throwable cause = failure.getCause();
        if (!(cause instanceof InjectedCrash)) cleanupTemporary(temporary);
    }

    private Header readHeaderAndRecover() throws VaultStorageException {
        ensureSafeDirectory(root, false);
        recoverHeaderBackup();
        File header = headerFile();
        if (existsNoFollow(header)) {
            requireRegularFile(header, VaultStorageException.Kind.HEADER_CORRUPT);
            byte[] encoded = readBounded(header, MAX_HEADER_BYTES);
            Header decoded;
            try { decoded = decodeHeader(encoded); }
            finally { wipe(encoded); }
            cleanupHeaderTemps();
            return decoded;
        }

        List<File> candidates = headerTemps();
        if (candidates.isEmpty()) {
            if (hasNonHeaderData()) {
                throw error(VaultStorageException.Kind.RECOVERY_REQUIRED, "Vault records exist without a committed header");
            }
            throw error(VaultStorageException.Kind.NOT_INITIALIZED, "Vault has no committed header");
        }
        if (candidates.size() != 1) throw error(VaultStorageException.Kind.RECOVERY_REQUIRED, "Multiple uncommitted header candidates exist");
        if (hasNonHeaderData()) {
            throw error(VaultStorageException.Kind.RECOVERY_REQUIRED, "Vault records prevent recovery of an uncommitted header");
        }
        File candidate = candidates.get(0);
        Header decoded;
        byte[] encodedCandidate = null;
        try {
            encodedCandidate = readBounded(candidate, MAX_HEADER_BYTES);
            decoded = decodeHeader(encodedCandidate);
        }
        catch (VaultStorageException e) {
            throw error(VaultStorageException.Kind.RECOVERY_REQUIRED, "An interrupted header cannot be safely recovered", e);
        } finally { wipe(encodedCandidate); }
        try {
            Files.move(candidate.toPath(), header.toPath(), StandardCopyOption.ATOMIC_MOVE);
            syncDirectory(root.toPath());
            return decoded;
        } catch (IOException e) { throw io("Could not recover the interrupted initial header", e); }
    }

    private void ensureReady() throws VaultStorageException {
        readHeaderAndRecover();
        ensureDirectories();
        recoverRecordBackups();
        cleanupRecordTemps(recordsDirectory);
    }

    private void recoverHeaderBackup() throws VaultStorageException {
        File header = headerFile();
        File backup = new File(root, header.getName() + ".bak");
        if (!existsNoFollow(backup)) return;
        requireRegularFile(backup, VaultStorageException.Kind.RECOVERY_REQUIRED);
        byte[] encoded;
        try { encoded = readBounded(backup, MAX_HEADER_BYTES); }
        catch (VaultStorageException e) {
            throw error(VaultStorageException.Kind.RECOVERY_REQUIRED, "Previous header backup cannot be read safely", e);
        }
        try { decodeHeader(encoded); }
        catch (VaultStorageException e) {
            throw error(VaultStorageException.Kind.RECOVERY_REQUIRED, "Previous header backup is malformed", e);
        } finally { wipe(encoded); }
        if (existsNoFollow(header)) requireRegularFile(header, VaultStorageException.Kind.HEADER_CORRUPT);
        try {
            if (existsNoFollow(header)) Files.move(backup.toPath(), header.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            else Files.move(backup.toPath(), header.toPath(), StandardCopyOption.ATOMIC_MOVE);
            syncDirectory(root.toPath());
        } catch (IOException e) { throw io("Could not restore the previous valid header", e); }
    }

    private void recoverRecordBackups() throws VaultStorageException {
        File[] children = recordsDirectory.listFiles();
        if (children == null) throw error(VaultStorageException.Kind.STORAGE_IO, "Could not inspect record backups");
        for (File backup : children) {
            if (!backup.getName().endsWith(".nv.bak")) continue;
            String id = backup.getName().substring(0, backup.getName().length() - ".nv.bak".length());
            try { validateId(id); }
            catch (VaultStorageException e) {
                throw error(VaultStorageException.Kind.RECOVERY_REQUIRED, "Encrypted backup has an invalid identifier", e);
            }
            requireRegularFile(backup, VaultStorageException.Kind.RECOVERY_REQUIRED);
            byte[] previous = decryptRecord(id, backup).payload;
            wipe(previous);
            File target = noteFile(recordsDirectory, id);
            if (existsNoFollow(target)) requireRegularFile(target, VaultStorageException.Kind.RECORD_CORRUPT);
            try {
                if (existsNoFollow(target)) Files.move(backup.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                else Files.move(backup.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE);
                syncDirectory(recordsDirectory.toPath());
            } catch (IOException e) { throw io("Could not restore the previous encrypted note record", e); }
        }
    }

    private Header decodeHeader(byte[] bytes) throws VaultStorageException {
        try { return Header.decode(bytes); }
        catch (VaultException e) {
            VaultStorageException.Kind kind = e.kind() == VaultException.Kind.UNSUPPORTED_VERSION
                    ? VaultStorageException.Kind.UNSUPPORTED_VERSION : VaultStorageException.Kind.HEADER_CORRUPT;
            throw error(kind, "Vault header is invalid", e);
        }
    }

    private byte[] encodeValidatedHeader(Header header) throws VaultStorageException {
        if (header == null) throw error(VaultStorageException.Kind.INVALID_INPUT, "Header is null");
        byte[] bytes;
        try { bytes = header.encode(); }
        catch (RuntimeException e) { throw error(VaultStorageException.Kind.INVALID_INPUT, "Header cannot be encoded", e); }
        if (bytes.length < MIN_HEADER_BYTES || bytes.length > MAX_HEADER_BYTES) {
            wipe(bytes);
            throw error(VaultStorageException.Kind.INVALID_INPUT, "Header exceeds format bounds");
        }
        try { Header.decode(bytes); }
        catch (VaultException e) {
            wipe(bytes);
            throw error(e.kind() == VaultException.Kind.UNSUPPORTED_VERSION
                    ? VaultStorageException.Kind.UNSUPPORTED_VERSION : VaultStorageException.Kind.INVALID_INPUT,
                    "Header is not valid for persistence", e);
        }
        return bytes;
    }

    private List<File> headerTemps() throws VaultStorageException {
        if (!existsNoFollow(root)) return Collections.emptyList();
        ensureSafeDirectory(root, false);
        List<File> found = new ArrayList<>();
        File[] children = root.listFiles();
        if (children == null) throw error(VaultStorageException.Kind.STORAGE_IO, "Could not inspect vault directory");
        for (File child : children) {
            if (child.getName().startsWith("header.bin.tmp-")) found.add(child);
        }
        found.sort(Comparator.comparing(File::getName));
        return found;
    }

    private boolean hasNonHeaderData() throws VaultStorageException {
        File[] children = root.listFiles();
        if (children == null) throw error(VaultStorageException.Kind.STORAGE_IO, "Could not inspect vault directory");
        for (File child : children) {
            if (child.equals(recordsDirectory)) {
                if (!child.isDirectory()) return true;
                File[] nested = child.listFiles();
                if (nested == null) throw error(VaultStorageException.Kind.STORAGE_IO, "Could not inspect vault records");
                if (nested.length != 0) return true;
            } else if (!child.getName().startsWith("header.bin.tmp-")) return true;
        }
        return false;
    }

    private void cleanupHeaderTemps() throws VaultStorageException {
        for (File file : headerTemps()) {
            requireRegularFile(file, VaultStorageException.Kind.RECOVERY_REQUIRED);
            deleteTemp(file.toPath());
        }
    }

    private void cleanupRecordTemps(File directory) throws VaultStorageException {
        File[] children = directory.listFiles();
        if (children == null) throw error(VaultStorageException.Kind.STORAGE_IO, "Could not inspect record directory");
        for (File file : children) {
            if (isRecordTemp(file.getName())) {
                requireRegularFile(file, VaultStorageException.Kind.RECOVERY_REQUIRED);
                deleteTemp(file.toPath());
            }
        }
    }

    private List<String> listIds(boolean trashed) throws VaultStorageException {
        if (!existsNoFollow(recordsDirectory)) return Collections.emptyList();
        ensureSafeDirectory(recordsDirectory, false);
        File[] children = recordsDirectory.listFiles();
        if (children == null) throw error(VaultStorageException.Kind.STORAGE_IO, "Could not list encrypted records");
        List<String> ids = new ArrayList<>();
        for (File child : children) {
            if (isRecordTemp(child.getName())) continue;
            if (!child.getName().endsWith(".nv")) {
                throw error(VaultStorageException.Kind.RECOVERY_REQUIRED, "Unexpected file in encrypted record directory");
            }
            String id = child.getName().substring(0, child.getName().length() - 3);
            try { validateId(id); }
            catch (VaultStorageException e) {
                throw error(VaultStorageException.Kind.RECOVERY_REQUIRED, "Stored record has an invalid opaque identifier", e);
            }
            requireRegularFile(child, VaultStorageException.Kind.RECORD_CORRUPT);
            RecordData record = decryptRecord(id, child);
            try { if (record.trashed == trashed) ids.add(id); }
            finally { wipe(record.payload); }
        }
        Collections.sort(ids);
        return Collections.unmodifiableList(ids);
    }

    private void ensureDirectories() throws VaultStorageException {
        ensureDirectory(root);
        ensureDirectory(recordsDirectory);
    }

    private void ensureDirectory(File directory) throws VaultStorageException {
        try {
            if (!existsNoFollow(directory)) Files.createDirectories(directory.toPath());
            ensureSafeDirectory(directory, false);
        } catch (IOException e) { throw io("Could not create vault directory", e); }
    }

    private static void ensureSafeDirectory(File directory, boolean allowMissing) throws VaultStorageException {
        if (!existsNoFollow(directory)) {
            if (allowMissing) return;
            throw error(VaultStorageException.Kind.NOT_INITIALIZED, "Vault directory does not exist");
        }
        if (Files.isSymbolicLink(directory.toPath()) || !Files.isDirectory(directory.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            throw error(VaultStorageException.Kind.RECOVERY_REQUIRED, "Vault path is not a safe directory");
        }
    }

    private static void requireRegularFile(File file, VaultStorageException.Kind kind) throws VaultStorageException {
        if (Files.isSymbolicLink(file.toPath()) || !Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
            throw error(kind, "Vault entry is not a regular file");
        }
    }

    private static boolean existsNoFollow(File file) {
        return Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS);
    }

    private byte[] readBounded(File file, int maxBytes) throws VaultStorageException {
        requireRegularFile(file, file.equals(headerFile()) ? VaultStorageException.Kind.HEADER_CORRUPT : VaultStorageException.Kind.RECORD_CORRUPT);
        try {
            long size = Files.size(file.toPath());
            if (size < 0 || size > maxBytes) throw error(file.equals(headerFile())
                    ? VaultStorageException.Kind.HEADER_CORRUPT : VaultStorageException.Kind.RECORD_CORRUPT,
                    "Vault file exceeds its size limit");
            ByteArrayOutputStream output = new ByteArrayOutputStream((int) size);
            try (InputStream input = Files.newInputStream(file.toPath(), StandardOpenOption.READ)) {
                byte[] buffer = new byte[8192];
                int count;
                int total = 0;
                while ((count = input.read(buffer)) != -1) {
                    total += count;
                    if (total > maxBytes) throw error(file.equals(headerFile())
                            ? VaultStorageException.Kind.HEADER_CORRUPT : VaultStorageException.Kind.RECORD_CORRUPT,
                            "Vault file grew beyond its size limit");
                    output.write(buffer, 0, count);
                }
                return output.toByteArray();
            }
        } catch (VaultStorageException e) { throw e; }
        catch (IOException e) { throw io("Could not read vault file", e); }
    }

    private RecordData decryptRecord(String id, File file) throws VaultStorageException {
        byte[] envelope = readBounded(file, MAX_ENVELOPE_BYTES);
        if (envelope.length < 34) {
            wipe(envelope);
            throw error(VaultStorageException.Kind.RECORD_CORRUPT, "Encrypted record is truncated");
        }
        byte[] framed = null;
        try {
            framed = VaultCrypto.decryptNote(requireUnlocked(), id, envelope);
            return decodeRecord(id, framed);
        } catch (VaultException e) { throw mapCrypto(e, true); }
        catch (IllegalStateException e) { throw error(VaultStorageException.Kind.LOCKED, "Vault key is closed", e); }
        finally { wipe(envelope); wipe(framed); }
    }

    private byte[] encodeRecord(String id, boolean trashed, byte[] payload) {
        byte[] idBytes = id.getBytes(StandardCharsets.US_ASCII);
        ByteBuffer output = ByteBuffer.allocate(RECORD_FIXED_BYTES + payload.length);
        output.put(RECORD_MAGIC).put((byte) RECORD_VERSION).put((byte) idBytes.length)
                .put(idBytes).put((byte) (trashed ? 1 : 0)).putInt(payload.length).put(payload);
        wipe(idBytes);
        return output.array();
    }

    private RecordData decodeRecord(String expectedId, byte[] framed) throws VaultStorageException {
        if (framed == null || framed.length < RECORD_FIXED_BYTES || framed.length > MAX_RECORD_PLAINTEXT) {
            throw error(VaultStorageException.Kind.RECORD_CORRUPT, "Decrypted record framing is invalid");
        }
        ByteBuffer input = ByteBuffer.wrap(framed);
        byte[] magic = new byte[4]; input.get(magic);
        if (!Arrays.equals(magic, RECORD_MAGIC)) throw error(VaultStorageException.Kind.RECORD_CORRUPT, "Bad record framing magic");
        int version = input.get() & 255;
        if (version != RECORD_VERSION) throw error(VaultStorageException.Kind.UNSUPPORTED_VERSION, "Unsupported record framing version");
        int idLength = input.get() & 255;
        if (idLength != UUID_BYTES || input.remaining() < idLength + 5) {
            throw error(VaultStorageException.Kind.RECORD_CORRUPT, "Invalid record identity length");
        }
        byte[] idBytes = new byte[idLength]; input.get(idBytes);
        String embeddedId = new String(idBytes, StandardCharsets.US_ASCII);
        wipe(idBytes);
        int status = input.get() & 255;
        if (status > 1) throw error(VaultStorageException.Kind.RECORD_CORRUPT, "Invalid encrypted trash status");
        int payloadLength = input.getInt();
        if (!expectedId.equals(embeddedId) || payloadLength < 0 || payloadLength > MAX_PAYLOAD_BYTES
                || input.remaining() != payloadLength) {
            throw error(VaultStorageException.Kind.RECORD_CORRUPT, "Record identity or payload length does not match");
        }
        byte[] payload = new byte[payloadLength]; input.get(payload);
        return new RecordData(status == 1, payload);
    }

    private static String validateId(String id) throws VaultStorageException {
        if (id == null || id.length() != UUID_BYTES) throw error(VaultStorageException.Kind.INVALID_INPUT, "Invalid opaque note identifier");
        try {
            UUID parsed = UUID.fromString(id);
            if (parsed.version() != 4 || parsed.variant() != 2 || !parsed.toString().equals(id)) {
                throw error(VaultStorageException.Kind.INVALID_INPUT, "Note identifier must be a canonical opaque UUID v4");
            }
            return id;
        } catch (IllegalArgumentException e) {
            throw error(VaultStorageException.Kind.INVALID_INPUT, "Invalid opaque note identifier", e);
        }
    }

    private static void validatePayload(byte[] payload) throws VaultStorageException {
        if (payload == null) throw error(VaultStorageException.Kind.INVALID_INPUT, "Note payload is null");
        if (payload.length > MAX_PAYLOAD_BYTES) throw error(VaultStorageException.Kind.INVALID_INPUT, "Note payload exceeds storage limit");
    }

    private VaultKey requireUnlocked() throws VaultStorageException {
        if (borrowedKey == null || borrowedKey.isClosed()) throw error(VaultStorageException.Kind.LOCKED, "Vault is locked");
        return borrowedKey;
    }

    private static File noteFile(File directory, String id) {
        return new File(directory, id + ".nv");
    }

    private File headerFile() { return new File(root, "header.bin"); }

    private static boolean isRecordTemp(String name) {
        return name.matches("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}\\.nv\\.tmp-[0-9a-f-]{36}");
    }

    private void deleteTemp(Path path) throws VaultStorageException {
        try { Files.delete(path); }
        catch (IOException e) { throw io("Could not remove uncommitted encrypted temporary file", e); }
    }

    private static void cleanupTemporary(Path path) {
        try { Files.deleteIfExists(path); } catch (IOException ignored) { }
    }

    private void notifyHook(CommitStage stage, File target, File temporary) throws IOException {
        if (commitHook != null) commitHook.at(stage, target, temporary);
    }

    private static void syncDirectory(Path directory) throws IOException {
        if (System.getProperty("java.vm.name", "").toLowerCase(Locale.ROOT).contains("dalvik")) {
            java.io.FileDescriptor descriptor = null;
            try {
                descriptor = Os.open(directory.toString(), OsConstants.O_RDONLY, 0);
                Os.fsync(descriptor);
                return;
            } catch (ErrnoException e) {
                throw new IOException("Could not sync vault directory", e);
            } finally {
                if (descriptor != null) {
                    try { Os.close(descriptor); }
                    catch (ErrnoException e) { throw new IOException("Could not close vault directory handle", e); }
                }
            }
        }
        try (FileChannel channel = FileChannel.open(directory, StandardOpenOption.READ)) {
            channel.force(true);
        } catch (UnsupportedOperationException e) {
            // Some Android filesystems do not expose directory fsync through FileChannel.
        } catch (IOException e) {
            // Windows JVM tests cannot open directory handles; Android/Linux errors are surfaced.
            if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("windows")) throw e;
        }
    }

    private static VaultStorageException mapCrypto(VaultException e, boolean readingRecord) {
        VaultException.Kind kind = e.kind();
        if (kind == VaultException.Kind.AUTH_FAILED) {
            return error(VaultStorageException.Kind.AUTHENTICATION_FAILED, "Vault authentication failed", e);
        }
        if (kind == VaultException.Kind.UNSUPPORTED_VERSION) {
            return error(VaultStorageException.Kind.UNSUPPORTED_VERSION, "Unsupported encrypted vault format", e);
        }
        if (kind == VaultException.Kind.BAD_FORMAT) {
            return error(readingRecord ? VaultStorageException.Kind.RECORD_CORRUPT : VaultStorageException.Kind.HEADER_CORRUPT,
                    "Encrypted vault format is malformed", e);
        }
        if (kind == VaultException.Kind.INVALID_ARGUMENT) {
            return error(VaultStorageException.Kind.INVALID_INPUT, "Invalid vault operation", e);
        }
        return error(VaultStorageException.Kind.CRYPTO_FAILURE, "Vault cryptographic operation failed", e);
    }

    private static VaultStorageException io(String message, IOException cause) {
        return error(VaultStorageException.Kind.STORAGE_IO, message, cause);
    }

    private static VaultStorageException error(VaultStorageException.Kind kind, String message) {
        return new VaultStorageException(kind, message);
    }

    private static VaultStorageException error(VaultStorageException.Kind kind, String message, Throwable cause) {
        return new VaultStorageException(kind, message, cause);
    }

    private static void wipe(byte[] bytes) {
        if (bytes != null) Arrays.fill(bytes, (byte) 0);
    }

    private static final class RecordData {
        final boolean trashed;
        final byte[] payload;
        RecordData(boolean trashed, byte[] payload) { this.trashed = trashed; this.payload = payload; }
    }

    enum CommitStage { AFTER_TEMP_CREATE, AFTER_TEMP_SYNC, BEFORE_ATOMIC_MOVE, AFTER_BACKUP_SYNC, AFTER_ATOMIC_MOVE, AFTER_BACKUP_DELETE }

    interface CommitHook {
        void at(CommitStage stage, File target, File temporary) throws IOException;
    }

    /** Test-only crash marker; production code never creates this exception. */
    static final class InjectedCrash extends IOException {
        InjectedCrash(String message) { super(message); }
    }
}
