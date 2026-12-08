package com.neon.notes.vault;

import com.neon.notes.core.Model;
import com.neon.notes.core.VaultCrypto;
import com.neon.notes.core.VaultCrypto.NewVault;
import com.neon.notes.core.VaultCrypto.VaultKey;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;

/** Verifies Vault list delete wiring plus encrypted-trash/restore behavior without Android UI stubs. */
public final class VaultScreenDeleteTest {
    private static int passed;
    private static int failed;

    public static void main(String[] args) throws Exception {
        Path temp = Files.createTempDirectory("neon-vault-screen-delete-test-");
        try {
            String screenPath = args.length > 0 ? args[0] : "app/src/com/neon/notes/VaultScreen.java";
            sourceRoutesBothEntryPoints(screenPath);
            encryptedDeleteAndRestore(temp.resolve("repository"));
            failedDeleteStaysActiveAndCanRetry(temp.resolve("failed-move"));
        } finally { deleteTree(temp); }
        System.out.println("VaultScreenDeleteTest: " + passed + " passed, " + failed + " failed");
        if (failed != 0) System.exit(1);
    }

    private static void sourceRoutesBothEntryPoints(String screenPath) throws Exception {
        String screen = new String(Files.readAllBytes(Paths.get(screenPath)), StandardCharsets.UTF_8);
        check("Vault home exposes Move to Trash action", screen.contains("action(\"Move to Trash\", false)"));
        check("button routes through Vault trash handler", screen.contains("moveToTrash.setOnClickListener(v -> moveNoteToTrashFromButton(row.id))"));
        check("left swipe calls Vault trash handler directly", screen.contains("moveNoteToTrashFromSwipe(noteId);")
                && !screen.contains("withEndAction(() -> moveNoteToTrashFromSwipe(noteId))"));
        check("swipe uses the ordinary-card left-swipe threshold", screen.contains("dx < -getWidth() * 0.38f || speedX < -1800f"));
        check("swipe restores row visibility while persistence is pending", screen.contains("card.setTranslationX(0f);")
                && screen.contains("card.setAlpha(1f);"));
        check("button handler uses shared Vault trash operation", screen.contains("private void moveNoteToTrashFromButton(String id) { moveNoteToTrash(id); }"));
        check("swipe handler uses shared Vault trash operation", screen.contains("private void moveNoteToTrashFromSwipe(String id) { moveNoteToTrash(id); }"));
        check("shared operation moves through VaultRepository", screen.contains("repository.moveToTrash(id)"));
        check("failed repository move reports the error and leaves list refresh for success only",
                screen.contains("if (problem != null) setStatus(problem); else refreshNotes();"));
        check("swipe does not optimistically animate the row out", !screen.contains("translationX(-getWidth()).alpha(0f)"));
        check("Vault screen does not route notes through ordinary Store", !screen.contains("app.store"));
    }

    private static void encryptedDeleteAndRestore(Path root) throws Exception {
        Files.createDirectories(root);
        NewVault fresh = VaultCrypto.createVault("screen-delete-password".toCharArray(), VaultCrypto.MIN_ITERATIONS);
        VaultRepository repository = VaultRepository.open(root.toFile());
        try {
            repository.initialize(fresh.header);
            VaultKey key = fresh.key;
            repository.unlock(key);
            assertDeleteRestore(repository, completeNote("delete-button"), "button");
            assertDeleteRestore(repository, completeNote("delete-swipe"), "swipe");
            String id = repository.create(completeNote("delete-permanent"));
            repository.moveToTrash(id);
            check("permanent-delete fixture is persisted in Vault Trash", repository.listTrashIds().contains(id));
            repository.permanentlyDelete(id);
            check("permanent deletion removes the trashed encrypted record", !repository.listTrashIds().contains(id)
                    && !repository.listNoteIds().contains(id));
        } finally {
            repository.close();
            fresh.key.close();
        }
    }

    private static void failedDeleteStaysActiveAndCanRetry(Path root) throws Exception {
        Files.createDirectories(root);
        NewVault fresh = VaultCrypto.createVault("screen-delete-failure-password".toCharArray(), VaultCrypto.MIN_ITERATIONS);
        AtomicBoolean failBeforeCommit = new AtomicBoolean(false);
        VaultStore store = new VaultStore(root.toFile(), (stage, target, temporary) -> {
            if (failBeforeCommit.get() && stage == VaultStore.CommitStage.BEFORE_ATOMIC_MOVE) {
                throw new VaultStore.InjectedCrash("injected trash commit failure");
            }
        });
        byte[] payload = "complete encrypted note payload".getBytes(StandardCharsets.UTF_8);
        try {
            store.initialize(fresh.header);
            store.unlock(fresh.key);
            String id = store.createNote(payload);
            failBeforeCommit.set(true);
            boolean failed = false;
            try { store.moveToTrash(id); }
            catch (VaultStorageException e) { failed = e.kind() == VaultStorageException.Kind.STORAGE_IO; }
            check("failed encrypted-trash commit returns a storage error", failed);
            check("failed delete keeps note in active listing", store.listNoteIds().contains(id));
            check("failed delete does not publish note to trash", !store.listTrashIds().contains(id));

            failBeforeCommit.set(false);
            store.moveToTrash(id);
            check("retry persists note in encrypted trash", store.listTrashIds().contains(id)
                    && !store.listNoteIds().contains(id));
            store.restoreFromTrash(id);
            check("restore after retry returns full stored contents", Arrays.equals(payload, store.loadNote(id)));
            store.moveToTrash(id);
            store.permanentlyDelete(id);
            check("permanent delete removes note from active and trash listings", !store.listNoteIds().contains(id)
                    && !store.listTrashIds().contains(id));
        } finally {
            Arrays.fill(payload, (byte) 0);
            store.close();
            fresh.key.close();
        }
    }

    private static void assertDeleteRestore(VaultRepository repository, Model.Note note, String entryPoint) throws Exception {
        String id = repository.create(note);
        repository.moveToTrash(id);
        check(entryPoint + " moves note out of active list", !repository.listNoteIds().contains(id));
        check(entryPoint + " moves note into encrypted Vault Trash", repository.listTrashIds().contains(id));
        repository.restoreFromTrash(id);
        check(entryPoint + " restore removes note from trash", !repository.listTrashIds().contains(id));
        byte[] expected = VaultNoteCodec.encode(note, id);
        byte[] actual = VaultNoteCodec.encode(repository.load(id), id);
        try { check(entryPoint + " restore preserves full note contents", Arrays.equals(expected, actual)); }
        finally { Arrays.fill(expected, (byte) 0); Arrays.fill(actual, (byte) 0); }
    }

    private static Model.Note completeNote(String noteName) {
        Model.Note note = new Model.Note();
        note.id = noteName; note.name = noteName + " title"; note.category = "Vault";
        note.created = 1700000000000L; note.modified = 1700000000123L; note.favorite = true;
        note.bgStyle = Model.BG_GRID; note.bgColor = 0xff244466; note.vertical = false;
        Model.Page page = note.pages.get(0); page.id = noteName + "-page"; page.height = 1188f;
        page.text = "Restored encrypted note body — Καλημέρα";
        page.runs.add(Arrays.<Object>asList("b", 0d, 8d, 1d));
        Model.Stroke stroke = new Model.Stroke(); stroke.id = noteName + "-stroke"; stroke.color = 0xff1199aa;
        stroke.pts = new float[] {1.25f, 2.5f, .75f, 5f, 8f, 1f}; page.strokes.add(stroke);
        Model.MathResult result = new Model.MathResult(); result.id = noteName + "-math";
        result.expr = "6 * 7"; result.text = "42"; result.strokeIds.add(stroke.id); page.results.add(result);
        Model.Page second = new Model.Page(); second.id = noteName + "-page-two"; second.text = "Second page survives restore";
        note.pages.add(second);
        return note;
    }

    private static void check(String name, boolean ok) {
        if (ok) { passed++; System.out.println("PASS: " + name); }
        else { failed++; System.err.println("FAIL: " + name); }
    }

    private static void deleteTree(Path root) throws Exception {
        if (!Files.exists(root)) return;
        try (java.util.stream.Stream<Path> paths = Files.walk(root)) {
            for (Path path : (Iterable<Path>) paths.sorted((a, b) -> b.compareTo(a))::iterator) Files.deleteIfExists(path);
        }
    }
}
