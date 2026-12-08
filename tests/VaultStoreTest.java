package com.neon.notes.vault;

import com.neon.notes.core.VaultCrypto;
import com.neon.notes.core.VaultCrypto.Header;
import com.neon.notes.core.VaultCrypto.NewVault;
import com.neon.notes.core.VaultCrypto.VaultException;
import com.neon.notes.core.VaultCrypto.VaultKey;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/** Standalone JVM checks for encrypted persistence and crash recovery. */
public final class VaultStoreTest {
    private static int passed;
    private static int failed;

    private interface CheckedAction { void run() throws Exception; }

    public static void main(String[] args) throws Exception {
        Path temp = Files.createTempDirectory("neon-vault-store-test-");
        try {
            testHeaders(temp.resolve("header-tests"));
            testNotesTrashAndCrashSafety(temp.resolve("record-tests"));
        } finally {
            deleteTree(temp);
        }
        System.out.println("VaultStoreTest: " + passed + " passed, " + failed + " failed");
        if (failed != 0) System.exit(1);
    }

    private static void testHeaders(Path root) throws Exception {
        NewVault fresh = createVault();
        VaultStore store = new VaultStore(root.resolve("normal").toFile());
        expect(store, VaultStorageException.Kind.NOT_INITIALIZED, store::loadHeader, "missing header is not initialized");
        store.initialize(fresh.header);
        Header loaded = store.loadHeader();
        check(Arrays.equals(fresh.header.encode(), loaded.encode()), "header round trip");
        expect(store, VaultStorageException.Kind.ALREADY_INITIALIZED,
                () -> store.initialize(fresh.header), "initialize refuses existing header");
        store.unlock(fresh.key);

        byte[] blob = new byte[61]; blob[0] = 12;
        Header withBio = loaded.withBiometric("test.alias", blob);
        store.replaceHeader(loaded, withBio);
        Header persistedBio = store.loadHeader();
        check(persistedBio.hasBiometric(), "biometric metadata flag persists");
        check("test.alias".equals(persistedBio.biometricAlias()), "biometric alias persists");
        check(Arrays.equals(blob, persistedBio.biometricBlob()), "biometric blob persists byte-for-byte");
        Header withoutBio = persistedBio.withoutBiometric();

        VaultStore crashBeforeCommit = new VaultStore(root.resolve("normal").toFile(), (stage, target, temporary) -> {
            if (stage == VaultStore.CommitStage.AFTER_TEMP_SYNC && target.getName().equals("header.bin")) {
                throw new VaultStore.InjectedCrash("stop before header rename");
            }
        });
        crashBeforeCommit.unlock(fresh.key);
        expect(crashBeforeCommit, VaultStorageException.Kind.STORAGE_IO,
                () -> crashBeforeCommit.replaceHeader(persistedBio, withoutBio), "header write interruption reported");
        Header afterInterruptedReplace = new VaultStore(root.resolve("normal").toFile()).loadHeader();
        check(Arrays.equals(persistedBio.encode(), afterInterruptedReplace.encode()), "old valid header survives interrupted replace");
        check(countHeaderTemps(root.resolve("normal")) == 0, "stale header candidate cleaned after valid header load");

        VaultStore crashAfterHeaderBackup = new VaultStore(root.resolve("normal").toFile(), (stage, target, temporary) -> {
            if (stage == VaultStore.CommitStage.AFTER_BACKUP_SYNC && target.getName().equals("header.bin")) {
                throw new VaultStore.InjectedCrash("stop after old header backup sync");
            }
        });
        crashAfterHeaderBackup.unlock(fresh.key);
        expect(crashAfterHeaderBackup, VaultStorageException.Kind.STORAGE_IO,
                () -> crashAfterHeaderBackup.replaceHeader(persistedBio, withoutBio), "header backup interruption reported");
        Header afterHeaderBackupCrash = new VaultStore(root.resolve("normal").toFile()).loadHeader();
        check(Arrays.equals(persistedBio.encode(), afterHeaderBackupCrash.encode()), "header backup restores prior header after crash");

        Path initCrashPath = root.resolve("init-crash");
        VaultStore initCrash = new VaultStore(initCrashPath.toFile(), (stage, target, temporary) -> {
            if (stage == VaultStore.CommitStage.AFTER_TEMP_SYNC) throw new VaultStore.InjectedCrash("stop before initial rename");
        });
        expect(initCrash, VaultStorageException.Kind.STORAGE_IO,
                () -> initCrash.initialize(fresh.header), "interrupted initial header write reported");
        Header recovered = new VaultStore(initCrashPath.toFile()).loadHeader();
        check(Arrays.equals(fresh.header.encode(), recovered.encode()), "complete interrupted initial header safely recovered");

        Path corruptPath = root.resolve("corrupt");
        VaultStore corruptStore = new VaultStore(corruptPath.toFile());
        corruptStore.initialize(fresh.header);
        File headerFile = new File(corruptPath.toFile(), "header.bin");
        byte[] good = Files.readAllBytes(headerFile.toPath());
        Files.write(headerFile.toPath(), Arrays.copyOf(good, good.length - 1));
        expect(corruptStore, VaultStorageException.Kind.HEADER_CORRUPT,
                corruptStore::loadHeader, "truncated header rejected");
        expect(corruptStore, VaultStorageException.Kind.ALREADY_INITIALIZED,
                () -> corruptStore.initialize(fresh.header), "corrupt existing header never initializes over itself");
        Files.write(headerFile.toPath(), good);
        byte[] unsupported = good.clone(); unsupported[4] = 99;
        Files.write(headerFile.toPath(), unsupported);
        expect(corruptStore, VaultStorageException.Kind.UNSUPPORTED_VERSION,
                corruptStore::loadHeader, "unsupported header version distinguished");
        Files.write(headerFile.toPath(), good);
        byte[] stray = Arrays.copyOf(good, good.length + 1);
        expectDecode(VaultStorageException.Kind.HEADER_CORRUPT, stray, "trailing header byte rejected");
        expectDecode(VaultStorageException.Kind.UNSUPPORTED_VERSION, unsupported, "Header.decode rejects unsupported version");

        Path unreadableCandidatePath = root.resolve("bad-init-temp");
        Files.createDirectories(unreadableCandidatePath);
        Files.write(new File(unreadableCandidatePath.toFile(), "header.bin.tmp-bad").toPath(), new byte[] { 1, 2, 3 });
        expect(new VaultStore(unreadableCandidatePath.toFile()), VaultStorageException.Kind.RECOVERY_REQUIRED,
                () -> new VaultStore(unreadableCandidatePath.toFile()).loadHeader(), "malformed interrupted header requires recovery");
        VaultStore incomplete = new VaultStore(unreadableCandidatePath.toFile());
        incomplete.discardIncompleteInitialization();
        incomplete.initialize(fresh.header);
        check(Arrays.equals(fresh.header.encode(), incomplete.loadHeader().encode()), "explicit incomplete-init discard permits safe retry");

        store.close();
        check(!store.isUnlocked(), "store lock drops borrowed key reference");
        check(!fresh.key.isClosed(), "store does not close caller-owned key");
        fresh.key.close();
        wipe(blob); wipe(good); wipe(unsupported); wipe(stray);
    }

    private static void testNotesTrashAndCrashSafety(Path root) throws Exception {
        NewVault fresh = createVault();
        File vaultDir = root.resolve("vault").toFile();
        VaultStore store = new VaultStore(vaultDir);
        store.initialize(fresh.header);
        expect(store, VaultStorageException.Kind.LOCKED, store::listNoteIds, "locked store refuses note operations");
        store.unlock(fresh.key);

        byte[] payload = "PRIVATE_TITLE_P3A|private note text and page data".getBytes("UTF-8");
        byte[] updatedPayload = "PRIVATE_TITLE_P3A|updated page data".getBytes("UTF-8");
        String id = store.createNote(payload);
        check(id.matches("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}"), "new note uses opaque UUIDv4");
        check(Arrays.equals(payload, store.loadNote(id)), "new note round trip");
        check(store.listNoteIds().equals(Arrays.asList(id)), "active listing returns only opaque identifier");
        check(id.equals(store.createNote(id, payload)), "same ID and same authenticated payload safely retries create");
        expect(store, VaultStorageException.Kind.INVALID_INPUT,
                () -> store.createNote("plain-title", payload), "non-opaque IDs rejected");

        File activeFile = new File(new File(vaultDir, "records"), id + ".nv");
        byte[] envelopeBeforeUpdate = Files.readAllBytes(activeFile.toPath());
        store.updateNote(id, updatedPayload);
        byte[] envelopeAfterUpdate = Files.readAllBytes(activeFile.toPath());
        check(Arrays.equals(updatedPayload, store.loadNote(id)), "note update round trip");
        check(!Arrays.equals(Arrays.copyOfRange(envelopeBeforeUpdate, 6, 18),
                Arrays.copyOfRange(envelopeAfterUpdate, 6, 18)), "note update uses a fresh nonce");

        byte[] secretAscii = "PRIVATE_TITLE_P3A".getBytes("US-ASCII");
        check(!contains(Files.readAllBytes(activeFile.toPath()), secretAscii), "encrypted record does not reveal title text");
        check(!treeContains(root, secretAscii), "no stored file or temporary file contains plaintext title");

        String secondId = store.createNote("second isolated note".getBytes("UTF-8"));
        check(store.listNoteIds().size() == 2, "multiple records remain independently listed");
        check(!Arrays.equals(store.loadNote(id), store.loadNote(secondId)), "multiple note payloads remain isolated");

        NewVault wrongVault = createVault();
        VaultStore wrongStore = new VaultStore(vaultDir);
        wrongStore.unlock(wrongVault.key);
        expect(wrongStore, VaultStorageException.Kind.AUTHENTICATION_FAILED,
                () -> wrongStore.loadNote(id), "incorrect key cannot decrypt record");
        wrongVault.key.close();

        byte[] soundRecord = Files.readAllBytes(activeFile.toPath());
        byte[] tampered = soundRecord.clone(); tampered[tampered.length - 1] ^= 1;
        Files.write(activeFile.toPath(), tampered);
        expect(store, VaultStorageException.Kind.AUTHENTICATION_FAILED,
                () -> store.loadNote(id), "tampered ciphertext rejected");
        expect(store, VaultStorageException.Kind.AUTHENTICATION_FAILED,
                () -> store.updateNote(id, payload), "update will not overwrite unauthenticated record");
        check(Arrays.equals(tampered, Files.readAllBytes(activeFile.toPath())), "failed update leaves tampered bytes untouched");
        Files.write(activeFile.toPath(), soundRecord);

        Files.write(activeFile.toPath(), Arrays.copyOf(soundRecord, 10));
        expect(store, VaultStorageException.Kind.RECORD_CORRUPT,
                () -> store.loadNote(id), "truncated envelope rejected");
        expect(store, VaultStorageException.Kind.RECORD_CORRUPT,
                () -> store.updateNote(id, payload), "truncated record is not overwritten");
        Files.write(activeFile.toPath(), soundRecord);

        byte[] unsupportedEnvelope = soundRecord.clone(); unsupportedEnvelope[4] = 99;
        Files.write(activeFile.toPath(), unsupportedEnvelope);
        expect(store, VaultStorageException.Kind.UNSUPPORTED_VERSION,
                () -> store.loadNote(id), "unsupported note envelope version rejected");
        Files.write(activeFile.toPath(), soundRecord);

        String transplantedId = UUIDs.randomUuid4();
        File transplantedFile = new File(new File(vaultDir, "records"), transplantedId + ".nv");
        Files.write(transplantedFile.toPath(), soundRecord);
        expect(store, VaultStorageException.Kind.AUTHENTICATION_FAILED,
                () -> store.loadNote(transplantedId), "envelope AAD binds ciphertext to note ID");
        byte[] mismatchedFraming = framedRecord(id, payload);
        byte[] authenticatedMismatch = VaultCrypto.encryptNote(fresh.key, transplantedId, mismatchedFraming);
        Files.write(transplantedFile.toPath(), authenticatedMismatch);
        expect(store, VaultStorageException.Kind.RECORD_CORRUPT,
                () -> store.loadNote(transplantedId), "decrypted embedded identity is validated");
        Files.delete(transplantedFile.toPath());

        Path crashTempPath = new File(vaultDir, "records").toPath();
        VaultStore crashDuringTemp = new VaultStore(vaultDir, (stage, target, temporary) -> {
            if (stage == VaultStore.CommitStage.AFTER_TEMP_CREATE) throw new VaultStore.InjectedCrash("partial encrypted temp");
        });
        crashDuringTemp.unlock(fresh.key);
        expect(crashDuringTemp, VaultStorageException.Kind.STORAGE_IO,
                () -> crashDuringTemp.createNote(payload), "interrupted temp write reported");
        VaultStore afterPartialTemp = new VaultStore(vaultDir);
        afterPartialTemp.unlock(fresh.key);
        check(afterPartialTemp.listNoteIds().size() == 2, "partial encrypted temp is not listed as a record");
        check(countRecordTemps(crashTempPath) == 0, "partial encrypted temp safely discarded");

        VaultStore crashBeforeRename = new VaultStore(vaultDir, (stage, target, temporary) -> {
            if (stage == VaultStore.CommitStage.AFTER_TEMP_SYNC && target.equals(activeFile)) {
                throw new VaultStore.InjectedCrash("stop before update rename");
            }
        });
        crashBeforeRename.unlock(fresh.key);
        expect(crashBeforeRename, VaultStorageException.Kind.STORAGE_IO,
                () -> crashBeforeRename.updateNote(id, payload), "interrupted update before rename reported");
        VaultStore afterCrash = new VaultStore(vaultDir);
        afterCrash.unlock(fresh.key);
        check(Arrays.equals(updatedPayload, afterCrash.loadNote(id)), "old record survives interruption before atomic rename");
        check(countRecordTemps(crashTempPath) == 0, "leftover encrypted temp safely cleaned");

        VaultStore crashAfterRename = new VaultStore(vaultDir, (stage, target, temporary) -> {
            if (stage == VaultStore.CommitStage.AFTER_ATOMIC_MOVE && target.equals(activeFile)) {
                throw new VaultStore.InjectedCrash("stop after update rename");
            }
        });
        crashAfterRename.unlock(fresh.key);
        expect(crashAfterRename, VaultStorageException.Kind.STORAGE_IO,
                () -> crashAfterRename.updateNote(id, payload), "post-rename interruption reported");
        VaultStore afterCommitCrash = new VaultStore(vaultDir);
        afterCommitCrash.unlock(fresh.key);
        check(Arrays.equals(updatedPayload, afterCommitCrash.loadNote(id)), "backup rollback restores old record after pre-commit crash");

        VaultStore crashAfterDurableCommit = new VaultStore(vaultDir, (stage, target, temporary) -> {
            if (stage == VaultStore.CommitStage.AFTER_BACKUP_DELETE && target.equals(activeFile)) {
                throw new VaultStore.InjectedCrash("stop after durable update commit");
            }
        });
        crashAfterDurableCommit.unlock(fresh.key);
        expect(crashAfterDurableCommit, VaultStorageException.Kind.STORAGE_IO,
                () -> crashAfterDurableCommit.updateNote(id, payload), "post-commit interruption reported");
        VaultStore afterDurableCrash = new VaultStore(vaultDir);
        afterDurableCrash.unlock(fresh.key);
        check(Arrays.equals(payload, afterDurableCrash.loadNote(id)), "durably committed new record survives later interruption");

        byte[] bytesBeforeTrash = Files.readAllBytes(activeFile.toPath());
        store.moveToTrash(id);
        byte[] trashedRecord = Files.readAllBytes(activeFile.toPath());
        check(activeFile.isFile(), "trash status retains a single encrypted record file");
        check(!Arrays.equals(bytesBeforeTrash, trashedRecord), "trash status is authenticated inside fresh ciphertext");
        check(!treeContains(root, secretAscii), "encrypted trash state leaks no title or text");
        check(store.listTrashIds().equals(Arrays.asList(id)), "trash list exposes opaque id only");
        expect(store, VaultStorageException.Kind.NOTE_NOT_FOUND,
                () -> store.loadNote(id), "trashed note is absent from active load");
        check(Arrays.equals(payload, store.loadTrashedNote(id)), "trashed note can be loaded for the Trash list");
        store.restoreFromTrash(id);
        check(!Arrays.equals(trashedRecord, Files.readAllBytes(activeFile.toPath())), "restore updates encrypted status");
        check(Arrays.equals(payload, store.loadNote(id)), "restore preserves identity and content");
        expect(store, VaultStorageException.Kind.NOTE_NOT_FOUND,
                () -> store.loadTrashedNote(id), "restored note is absent from trash load");

        VaultStore crashMoveBefore = new VaultStore(vaultDir, (stage, target, temporary) -> {
            if (stage == VaultStore.CommitStage.BEFORE_ATOMIC_MOVE && target.equals(activeFile)) {
                throw new VaultStore.InjectedCrash("stop before move");
            }
        });
        crashMoveBefore.unlock(fresh.key);
        expect(crashMoveBefore, VaultStorageException.Kind.STORAGE_IO,
                () -> crashMoveBefore.moveToTrash(id), "interrupted trash move before rename reported");
        check(store.listNoteIds().contains(id) && store.listTrashIds().isEmpty(), "active state retained when trash status did not commit");

        VaultStore crashMoveAfter = new VaultStore(vaultDir, (stage, target, temporary) -> {
            if (stage == VaultStore.CommitStage.AFTER_ATOMIC_MOVE && target.equals(activeFile)) {
                throw new VaultStore.InjectedCrash("stop after move");
            }
        });
        crashMoveAfter.unlock(fresh.key);
        expect(crashMoveAfter, VaultStorageException.Kind.STORAGE_IO,
                () -> crashMoveAfter.moveToTrash(id), "interrupted trash move after rename reported");
        check(store.listNoteIds().contains(id) && store.listNoteIds().contains(secondId)
                && store.listTrashIds().isEmpty(), "trash status rolls back before durable commit");

        store.moveToTrash(id);
        VaultStore crashRestoreBefore = new VaultStore(vaultDir, (stage, target, temporary) -> {
            if (stage == VaultStore.CommitStage.BEFORE_ATOMIC_MOVE && target.equals(activeFile)) {
                throw new VaultStore.InjectedCrash("stop before restore");
            }
        });
        crashRestoreBefore.unlock(fresh.key);
        expect(crashRestoreBefore, VaultStorageException.Kind.STORAGE_IO,
                () -> crashRestoreBefore.restoreFromTrash(id), "interrupted restore before rename reported");
        check(store.listTrashIds().contains(id) && !store.listNoteIds().contains(id)
                && store.listNoteIds().contains(secondId), "trash state retained when restore did not commit");

        VaultStore crashRestoreAfter = new VaultStore(vaultDir, (stage, target, temporary) -> {
            if (stage == VaultStore.CommitStage.AFTER_ATOMIC_MOVE && target.equals(activeFile)) {
                throw new VaultStore.InjectedCrash("stop after restore");
            }
        });
        crashRestoreAfter.unlock(fresh.key);
        expect(crashRestoreAfter, VaultStorageException.Kind.STORAGE_IO,
                () -> crashRestoreAfter.restoreFromTrash(id), "interrupted restore after rename reported");
        check(!store.listNoteIds().contains(id) && store.listNoteIds().contains(secondId)
                && store.listTrashIds().contains(id), "restore status rolls back before durable commit");

        VaultStore durableRestore = new VaultStore(vaultDir, (stage, target, temporary) -> {
            if (stage == VaultStore.CommitStage.AFTER_BACKUP_DELETE && target.equals(activeFile)) {
                throw new VaultStore.InjectedCrash("stop after durable restore commit");
            }
        });
        durableRestore.unlock(fresh.key);
        expect(durableRestore, VaultStorageException.Kind.STORAGE_IO,
                () -> durableRestore.restoreFromTrash(id), "post-restore-commit interruption reported");
        check(store.listNoteIds().contains(id) && store.listTrashIds().isEmpty(), "durably committed restore survives later interruption");

        store.permanentlyDelete(secondId);
        expect(store, VaultStorageException.Kind.NOTE_NOT_FOUND,
                () -> store.loadNote(secondId), "permanent delete removes encrypted record");
        store.moveToTrash(id);
        store.permanentlyDelete(id);
        check(!activeFile.exists(), "permanent delete removes trashed record");

        store.close();
        check(!fresh.key.isClosed(), "locking storage does not close borrowed key");
        fresh.key.close();
        wrongStore.close(); afterCrash.close(); afterCommitCrash.close(); afterPartialTemp.close();
        crashRestoreBefore.close(); crashRestoreAfter.close(); durableRestore.close();
        crashAfterDurableCommit.close(); afterDurableCrash.close();
        wipe(payload); wipe(updatedPayload); wipe(envelopeBeforeUpdate); wipe(envelopeAfterUpdate);
        wipe(secretAscii); wipe(soundRecord); wipe(tampered); wipe(unsupportedEnvelope); wipe(bytesBeforeTrash); wipe(trashedRecord);
        wipe(mismatchedFraming); wipe(authenticatedMismatch);
    }

    private static NewVault createVault() throws VaultException {
        char[] password = "test-password-for-vault-store".toCharArray();
        try { return VaultCrypto.createVault(password, VaultCrypto.MIN_ITERATIONS); }
        finally { Arrays.fill(password, '\0'); }
    }

    private static byte[] framedRecord(String id, byte[] payload) {
        byte[] idBytes = id.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        return ByteBuffer.allocate(47 + payload.length).put(new byte[] { 'N', 'V', 'R', 'D' })
                .put((byte) 1).put((byte) idBytes.length).put(idBytes).put((byte) 0).putInt(payload.length).put(payload).array();
    }

    private static void expectDecode(VaultStorageException.Kind kind, byte[] bytes, String name) {
        try { Header.decode(bytes); fail(name + " expected " + kind); }
        catch (VaultException e) {
            VaultStorageException.Kind actual = e.kind() == VaultException.Kind.UNSUPPORTED_VERSION
                    ? VaultStorageException.Kind.UNSUPPORTED_VERSION : VaultStorageException.Kind.HEADER_CORRUPT;
            check(actual == kind, name + " gets " + actual);
        }
    }

    private static void expect(VaultStore store, VaultStorageException.Kind kind,
            CheckedAction action, String name) {
        try { action.run(); fail(name + " expected " + kind); }
        catch (VaultStorageException e) { check(e.kind() == kind, name + " gets " + e.kind()); }
        catch (Exception e) { fail(name + " got unexpected " + e.getClass().getName()); }
    }

    private static void check(boolean condition, String name) {
        if (condition) passed++;
        else { failed++; System.out.println("FAIL: " + name); }
    }

    private static void fail(String name) {
        failed++; System.out.println("FAIL: " + name);
    }

    private static void wipe(byte[] bytes) {
        if (bytes != null) Arrays.fill(bytes, (byte) 0);
    }

    private static boolean contains(byte[] data, byte[] needle) {
        outer: for (int i = 0; i <= data.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) if (data[i + j] != needle[j]) continue outer;
            return true;
        }
        return false;
    }

    private static boolean treeContains(Path root, byte[] needle) throws IOException {
        if (!Files.exists(root)) return false;
        try (java.util.stream.Stream<Path> stream = Files.walk(root)) {
            for (Path path : (Iterable<Path>) stream.filter(Files::isRegularFile)::iterator) {
                if (contains(Files.readAllBytes(path), needle)) return true;
            }
        }
        return false;
    }

    private static int countHeaderTemps(Path root) throws IOException {
        if (!Files.isDirectory(root)) return 0;
        try (java.util.stream.Stream<Path> stream = Files.list(root)) {
            return (int) stream.filter(p -> p.getFileName().toString().startsWith("header.bin.tmp-")).count();
        }
    }

    private static int countRecordTemps(Path directory) throws IOException {
        if (!Files.isDirectory(directory)) return 0;
        try (java.util.stream.Stream<Path> stream = Files.list(directory)) {
            return (int) stream.filter(p -> p.getFileName().toString().contains(".nv.tmp-")).count();
        }
    }

    private static void deleteTree(Path root) throws IOException {
        if (!Files.exists(root)) return;
        try (java.util.stream.Stream<Path> stream = Files.walk(root)) {
            List<Path> paths = new ArrayList<>();
            stream.forEach(paths::add);
            paths.sort(Comparator.reverseOrder());
            for (Path path : paths) Files.deleteIfExists(path);
        }
    }

    private static final class UUIDs {
        static String randomUuid4() { return java.util.UUID.randomUUID().toString(); }
    }
}
