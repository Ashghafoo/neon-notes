package com.neon.notes.vault;

import com.neon.notes.core.Model;
import com.neon.notes.core.VaultCrypto;
import com.neon.notes.core.VaultCrypto.NewVault;
import com.neon.notes.core.VaultCrypto.VaultKey;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Standalone JVM integration checks for Model serialization through encrypted VaultStore records. */
public final class VaultRepositoryTest {
    private static int passed;
    private static int failed;

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("neon-vault-repository-test-");
        try {
            lifecycleAndIsolation(root.resolve("lifecycle"));
            embeddedIdMismatch(root.resolve("id-mismatch"));
            corruptedRecord(root.resolve("corrupted"));
        } finally { deleteTree(root); }
        System.out.println("VaultRepositoryTest: " + passed + " passed, " + failed + " failed");
        if (failed != 0) System.exit(1);
    }

    private static void lifecycleAndIsolation(Path root) throws Exception {
        Path vaultPath = root.resolve("vault");
        Path ordinary = root.resolve("notes");
        Files.createDirectories(ordinary);
        byte[] ordinarySentinel = "existing ordinary note remains untouched".getBytes(StandardCharsets.UTF_8);
        Files.write(ordinary.resolve("ordinary.json"), ordinarySentinel);

        NewVault fresh = VaultCrypto.createVault("repo password".toCharArray(), VaultCrypto.MIN_ITERATIONS);
        VaultRepository repository = VaultRepository.open(vaultPath.toFile());
        repository.initialize(fresh.header);
        check(Arrays.equals(fresh.header.encode(), repository.loadHeader().encode()), "empty vault initialized with caller header");
        repository.unlock(fresh.key);
        check(repository.isUnlocked(), "repository borrows authorized key");

        Model.Note first = completeNote("repo-note-one");
        String firstId = repository.create(first);
        check(isUuidV4(firstId), "repository returns opaque UUIDv4 storage ID");
        check(repository.create(firstId, first).equals(firstId), "stable-ID create retry is idempotent");
        Model.Note second = completeNote("repo-note-two");
        second.name = "Deuxième note 🛡";
        String secondId = repository.create(second);
        check(!firstId.equals(secondId), "multiple notes receive distinct opaque IDs");
        Set<String> active = new HashSet<>(repository.listNoteIds());
        check(active.equals(new HashSet<>(Arrays.asList(firstId, secondId))), "active list contains opaque IDs only");

        byte[] firstEnvelopeBeforeFailure = readRecord(vaultPath, firstId);
        String firstHashBeforeFailure = sha256(firstEnvelopeBeforeFailure);
        Model.Note invalid = completeNote(first.id);
        invalid.pages.get(0).runs.add(new Object());
        final VaultRepository beforeReopen = repository;
        expect(VaultStorageException.Kind.INVALID_INPUT,
                () -> beforeReopen.update(firstId, invalid), "invalid update rejected before storage mutation");
        check(firstHashBeforeFailure.equals(sha256(readRecord(vaultPath, firstId))), "failed update preserves existing encrypted record");

        repository.close();
        check(!fresh.key.isClosed(), "repository close does not close caller-owned VaultKey");
        repository = VaultRepository.open(vaultPath.toFile());
        repository.unlock(fresh.key);
        checkNotesEqual(first, repository.load(firstId), firstId, "close/reopen/load first note");
        checkNotesEqual(second, repository.load(secondId), secondId, "close/reopen/load second note");

        Model.Note changed = completeNote(first.id);
        changed.name = "Updated title 🧭";
        changed.modified = Long.MAX_VALUE - 10;
        changed.pages.get(0).text = "updated encrypted body — Καλημέρα";
        repository.update(firstId, changed);
        checkNotesEqual(changed, repository.load(firstId), firstId, "update and reload");

        repository.moveToTrash(firstId);
        check(repository.listNoteIds().equals(Arrays.asList(secondId)), "trashed note removed from active list");
        check(repository.listTrashIds().equals(Arrays.asList(firstId)), "trash list contains opaque identifier");
        final VaultRepository activeRepository = repository;
        expect(VaultStorageException.Kind.NOTE_NOT_FOUND,
                () -> activeRepository.load(firstId), "trashed record cannot load as active");
        repository.restoreFromTrash(firstId);
        check(repository.listTrashIds().isEmpty(), "restore removes ID from trash listing");
        checkNotesEqual(changed, repository.load(firstId), firstId, "restored note fields remain intact");

        byte[] wrongKeyBytes = new byte[VaultCrypto.KEY_BYTES]; Arrays.fill(wrongKeyBytes, (byte) 0x6d);
        VaultKey wrongKey = VaultKey.fromBytes(wrongKeyBytes); Arrays.fill(wrongKeyBytes, (byte) 0);
        VaultRepository wrong = VaultRepository.open(vaultPath.toFile());
        wrong.unlock(wrongKey);
        String beforeWrongKey = sha256(readRecord(vaultPath, firstId));
        expect(VaultStorageException.Kind.AUTHENTICATION_FAILED,
                () -> wrong.load(firstId), "wrong VaultKey cannot decrypt note");
        check(beforeWrongKey.equals(sha256(readRecord(vaultPath, firstId))), "wrong-key failure leaves encrypted record unchanged");
        wrong.close(); wrongKey.close();

        checkNoPlaintext(vaultPath, firstId, "repo-note-one", "repo-note-two", "Vault title 🔐",
                "Secret note content — Καλημέρα 🌌", "Updated encrypted body — Καλημέρα",
                "Updated title 🧭", "Deuxième note 🛡");
        check(Arrays.equals(ordinarySentinel, Files.readAllBytes(ordinary.resolve("ordinary.json"))), "ordinary note file unchanged");
        check(!Files.exists(vaultPath.resolve("notes")), "repository did not create ordinary-note directory under vault");

        repository.permanentlyDelete(secondId);
        check(!repository.listNoteIds().contains(secondId), "permanent delete removes active record");
        repository.permanentlyDelete(firstId);
        check(repository.listNoteIds().isEmpty(), "permanent delete removes restored record");
        repository.close();
        check(!fresh.key.isClosed(), "repository lock/close leaves caller key ownership unchanged");
        fresh.key.close();
    }

    private static void embeddedIdMismatch(Path root) throws Exception {
        Files.createDirectories(root);
        NewVault fresh = VaultCrypto.createVault("id mismatch pass".toCharArray(), VaultCrypto.MIN_ITERATIONS);
        String recordId = VaultRepository.newNoteId();
        String embeddedId = VaultRepository.newNoteId();
        Model.Note note = completeNote("different-logical-id");
        byte[] payload = VaultNoteCodec.encode(note, embeddedId);
        VaultStore raw = new VaultStore(root.toFile());
        raw.initialize(fresh.header);
        raw.unlock(fresh.key);
        raw.createNote(recordId, payload); Arrays.fill(payload, (byte) 0);

        VaultRepository repository = VaultRepository.open(root.toFile());
        repository.unlock(fresh.key);
        expect(VaultStorageException.Kind.RECORD_CORRUPT,
                () -> repository.load(recordId), "authenticated payload with mismatched embedded storage ID rejected");
        repository.close(); raw.close(); fresh.key.close();
    }

    private static void corruptedRecord(Path root) throws Exception {
        Files.createDirectories(root);
        NewVault fresh = VaultCrypto.createVault("corrupt record pass".toCharArray(), VaultCrypto.MIN_ITERATIONS);
        VaultRepository repository = VaultRepository.open(root.toFile());
        repository.initialize(fresh.header); repository.unlock(fresh.key);
        String id = repository.create(completeNote("corrupt-me"));
        repository.close();

        Path file = root.resolve("records").resolve(id + ".nv");
        byte[] bytes = Files.readAllBytes(file);
        bytes[18] ^= 0x40; // authenticated ciphertext begins after the 18-byte NVNT header/nonce
        Files.write(file, bytes);
        repository = VaultRepository.open(root.toFile()); repository.unlock(fresh.key);
        final VaultRepository corruptedRepository = repository;
        expect(VaultStorageException.Kind.AUTHENTICATION_FAILED,
                () -> corruptedRepository.load(id), "tampered encrypted record rejected by GCM authentication");
        repository.close(); fresh.key.close();
    }

    private static Model.Note completeNote(String id) {
        Model.Note note = new Model.Note();
        note.id = id; note.category = "Vault category"; note.created = 1_700_000_123_456L;
        note.modified = 1_700_000_123_789L; note.trashedAt = 0; note.favorite = true;
        note.name = "Vault title 🔐"; note.locked = true; note.bgStyle = Model.BG_GRID;
        note.bgColor = 0xff234567; note.adjustDark = false; note.vertical = false; note.notebookLook = true;
        Model.Page page = note.pages.get(0); page.id = "page-vault"; page.height = 1177.1234f;
        page.text = "Secret note content — Καλημέρα 🌌"; page.locked = true;
        page.runs.clear(); page.runs.add(Arrays.<Object>asList("b", 0.0d, 6.0d, 1.0d));
        Model.Stroke stroke = new Model.Stroke(); stroke.id = "stroke-vault"; stroke.tool = Model.TOOL_PENCIL;
        stroke.color = 0xff1199aa; stroke.width = 2.987654f; stroke.pts = new float[] {1.123456f, 2.654321f, .75f};
        page.strokes.add(stroke);
        Model.MathResult math = new Model.MathResult(); math.id = "math-vault"; math.x = 75.1234f;
        math.y = 222.9876f; math.size = 37.125f; math.expr = "1 + 1"; math.text = "2";
        math.strokeIds.add(stroke.id); page.results.add(math);
        return note;
    }

    private static void checkNotesEqual(Model.Note expected, Model.Note actual, String recordId, String name) throws Exception {
        byte[] a = VaultNoteCodec.encode(expected, recordId);
        byte[] b = VaultNoteCodec.encode(actual, recordId);
        check(Arrays.equals(a, b), name + " complete model equality");
        Arrays.fill(a, (byte) 0); Arrays.fill(b, (byte) 0);
    }

    private static byte[] readRecord(Path vault, String id) throws Exception {
        return Files.readAllBytes(vault.resolve("records").resolve(id + ".nv"));
    }

    private static void checkNoPlaintext(Path vault, String... secrets) throws Exception {
        try (java.util.stream.Stream<Path> paths = Files.walk(vault)) {
            paths.filter(Files::isRegularFile).forEach(path -> {
                try {
                    byte[] content = Files.readAllBytes(path);
                    for (String secret : secrets) check(!contains(content, secret.getBytes(StandardCharsets.UTF_8)), "plaintext absent from " + path.getFileName() + ": " + secret);
                } catch (Exception e) { failed++; System.err.println("FAIL: read encrypted vault file: " + e); }
            });
        }
    }

    private static boolean contains(byte[] haystack, byte[] needle) {
        outer: for (int i = 0; i <= haystack.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) if (haystack[i + j] != needle[j]) continue outer;
            return true;
        }
        return false;
    }

    private static String sha256(byte[] bytes) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
        StringBuilder out = new StringBuilder();
        for (byte value : digest) out.append(String.format("%02x", value & 255));
        return out.toString();
    }

    private static boolean isUuidV4(String id) {
        UUID parsed = UUID.fromString(id);
        return parsed.version() == 4 && parsed.variant() == 2 && parsed.toString().equals(id);
    }

    private interface Action { void run() throws Exception; }
    private static void check(boolean ok, String name) {
        if (ok) passed++; else { failed++; System.err.println("FAIL: " + name); }
    }
    private static void expect(VaultStorageException.Kind kind, Action action, String name) throws Exception {
        try { action.run(); failed++; System.err.println("FAIL: " + name + " did not throw"); }
        catch (VaultStorageException e) { check(e.kind() == kind, name + " kind=" + e.kind()); }
    }
    private static void deleteTree(Path path) throws Exception {
        if (!Files.exists(path)) return;
        try (java.util.stream.Stream<Path> paths = Files.walk(path)) {
            for (Path item : (Iterable<Path>) paths.sorted((a, b) -> b.compareTo(a))::iterator) Files.deleteIfExists(item);
        }
    }
}
