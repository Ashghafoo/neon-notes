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
        } finally { deleteTree(temp); }
        System.out.println("VaultScreenDeleteTest: " + passed + " passed, " + failed + " failed");
        if (failed != 0) System.exit(1);
    }

    private static void sourceRoutesBothEntryPoints(String screenPath) throws Exception {
        String screen = new String(Files.readAllBytes(Paths.get(screenPath)), StandardCharsets.UTF_8);
        check("Vault home exposes Move to Trash action", screen.contains("action(\"Move to Trash\", false)"));
        check("button routes through Vault trash handler", screen.contains("moveToTrash.setOnClickListener(v -> moveNoteToTrashFromButton(row.id))"));
        check("left swipe commits through Vault trash handler", screen.contains("withEndAction(() -> moveNoteToTrashFromSwipe(noteId))"));
        check("swipe uses the ordinary-card left-swipe threshold", screen.contains("dx < -getWidth() * 0.38f || speedX < -1800f"));
        check("button handler uses shared Vault trash operation", screen.contains("private void moveNoteToTrashFromButton(String id) { moveNoteToTrash(id); }"));
        check("swipe handler uses shared Vault trash operation", screen.contains("private void moveNoteToTrashFromSwipe(String id) { moveNoteToTrash(id); }"));
        check("shared operation moves through VaultRepository", screen.contains("repository.moveToTrash(id)"));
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
        } finally {
            repository.close();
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
