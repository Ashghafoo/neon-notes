package com.neon.notes.vault;

import com.neon.notes.core.Model;
import com.neon.notes.core.VaultCrypto;
import com.neon.notes.core.VaultCrypto.NewVault;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public final class VaultNoteWriterTest {
    private static int passed, failed;

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("vault-note-writer-");
        NewVault fresh = VaultCrypto.createVault("writer integration".toCharArray(), VaultCrypto.MIN_ITERATIONS);
        VaultRepository repository = VaultRepository.open(root.toFile());
        repository.initialize(fresh.header);
        repository.unlock(fresh.key);
        String recordId = VaultNoteWriter.newRecordId();
        VaultNoteWriter writer = new VaultNoteWriter(repository, recordId, true);

        Model.Note note = note();
        awaitSave(writer, note, true, "new encrypted note saved");
        note.name = "Edited encrypted title";
        note.modified = 1_700_000_123_456L;
        note.pages.get(1).text = "Updated text 🗝";
        awaitSave(writer, note, true, "existing record updated");
        check(repository.listNoteIds().size() == 1, "repeated save creates no duplicate record");
        Model.Note loaded = repository.load(recordId);
        check("Edited encrypted title".equals(loaded.name), "saved title is loaded from real repository");
        check(loaded.pages.size() == 2, "multiple pages survive reopen");
        check(loaded.pages.get(0).text.equals("Formatted text"), "text survives reopen");
        check(!loaded.pages.get(0).runs.isEmpty(), "formatting runs survive reopen");
        check(loaded.pages.get(0).strokes.size() == 1, "drawing stroke survives reopen");
        check(loaded.pages.get(0).results.size() == 1, "math result survives reopen");
        check(loaded.pages.get(1).text.equals("Updated text 🗝"), "newer serialized snapshot wins");

        repository.lock();
        note.name = "Recoverable failed-save edit";
        awaitSave(writer, note, false, "locked repository reports save failure");
        check("Recoverable failed-save edit".equals(note.name), "failed save leaves in-memory edits recoverable");
        AtomicBoolean failedFlushOk = new AtomicBoolean(true);
        CountDownLatch failedFlush = new CountDownLatch(1);
        writer.flush((ok, error) -> { failedFlushOk.set(ok); failedFlush.countDown(); });
        check(failedFlush.await(15, TimeUnit.SECONDS) && !failedFlushOk.get(), "flush reports last queued write failure");
        repository.unlock(fresh.key);
        awaitSave(writer, note, true, "failed save can be retried");
        check("Recoverable failed-save edit".equals(repository.load(recordId).name), "retry persists the recoverable edit");

        AtomicBoolean flushOk = new AtomicBoolean(false);
        CountDownLatch flush = new CountDownLatch(1);
        VaultSession session = VaultSession.adopt(repository, fresh.key);
        java.util.List<String> lockOrder = new java.util.concurrent.CopyOnWriteArrayList<>();
        writer.flush((ok, error) -> {
            flushOk.set(ok);
            lockOrder.add("flush");
            session.lock();
            lockOrder.add("lock");
            flush.countDown();
        });
        check(flush.await(15, TimeUnit.SECONDS) && flushOk.get(), "flush waits for queued repository writes");
        check(lockOrder.equals(java.util.Arrays.asList("flush", "lock")), "session lock happens only after flush completion");
        check(!session.isUnlocked() && fresh.key.isClosed(), "post-flush session lock closes its owned Vault Key");
        writer.close(); repository.close();
        deleteTree(root);
        System.out.println("VaultNoteWriterTest: " + passed + " passed, " + failed + " failed");
        if (failed != 0) throw new AssertionError("VaultNoteWriterTest failed");
    }

    private static Model.Note note() {
        Model.Note n = new Model.Note(); n.id = "writer-logical-id"; n.name = "Encrypted title";
        n.pages.get(0).text = "Formatted text";
        n.pages.get(0).runs.add(java.util.Arrays.<Object>asList("b", 0.0d, 9.0d, 1.0d));
        Model.Stroke stroke = new Model.Stroke(); stroke.pts = new float[] {1, 2, .75f, 3, 4, 1};
        n.pages.get(0).strokes.add(stroke);
        Model.MathResult result = new Model.MathResult(); result.expr = "1+1"; result.text = "2";
        n.pages.get(0).results.add(result);
        n.pages.add(new Model.Page()); n.pages.get(1).text = "Second page";
        return n;
    }

    private static void awaitSave(VaultNoteWriter writer, Model.Note note, boolean expected, String name) throws Exception {
        AtomicBoolean result = new AtomicBoolean(!expected);
        CountDownLatch latch = new CountDownLatch(1);
        writer.save(note, (ok, error) -> { result.set(ok); latch.countDown(); });
        check(latch.await(15, TimeUnit.SECONDS), name + " callback arrives");
        check(result.get() == expected, name + " result=" + result.get());
    }

    private static void check(boolean ok, String message) {
        if (ok) passed++; else { failed++; System.err.println("FAIL: " + message); }
    }

    private static void deleteTree(Path root) throws Exception {
        if (!Files.exists(root)) return;
        try (java.util.stream.Stream<Path> paths = Files.walk(root)) {
            for (Path path : (Iterable<Path>) paths.sorted((a, b) -> b.compareTo(a))::iterator) Files.deleteIfExists(path);
        }
    }
}
