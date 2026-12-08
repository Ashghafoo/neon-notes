package com.neon.notes.vault;

import com.neon.notes.core.VaultCrypto;
import com.neon.notes.core.VaultCrypto.NewVault;
import com.neon.notes.core.VaultCrypto.VaultKey;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/** JVM lifecycle checks for VaultSession ownership and locking. */
public final class VaultSessionTest {
    private static int passed;
    private static int failed;

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("neon-vault-session-test-");
        try { ownershipAndSingleSession(root); }
        finally { deleteTree(root); }
        System.out.println("VaultSessionTest: " + passed + " passed, " + failed + " failed");
        if (failed != 0) System.exit(1);
    }

    private static void ownershipAndSingleSession(Path root) throws Exception {
        NewVault first = VaultCrypto.createVault("session password".toCharArray(), VaultCrypto.MIN_ITERATIONS);
        VaultRepository firstRepository = VaultRepository.open(root.resolve("first").toFile());
        firstRepository.initialize(first.header);
        firstRepository.unlock(first.key);
        VaultSession session = VaultSession.adopt(firstRepository, first.key);
        check(session.isUnlocked() && VaultSession.hasActiveSession(), "adopt creates active unlocked session");
        check(!first.key.isClosed(), "session owns key without closing it at adoption");
        check(session.repository() == firstRepository, "session exposes only its active repository");

        VaultKey matching = VaultCrypto.unlockWithPassword(first.header, "session password".toCharArray());
        NewVault otherVault = VaultCrypto.createVault("other password".toCharArray(), VaultCrypto.MIN_ITERATIONS);
        VaultKey wrong = VaultCrypto.unlockWithPassword(otherVault.header, "other password".toCharArray());
        check(session.matchesKey(matching), "password proof matches the owned session key");
        check(!session.matchesKey(wrong), "different key fails the in-memory authenticated proof");
        matching.close(); wrong.close(); otherVault.key.close();

        NewVault second = VaultCrypto.createVault("second password".toCharArray(), VaultCrypto.MIN_ITERATIONS);
        VaultRepository secondRepository = VaultRepository.open(root.resolve("second").toFile());
        secondRepository.initialize(second.header); secondRepository.unlock(second.key);
        try {
            VaultSession.adopt(secondRepository, second.key);
            check(false, "second simultaneous session rejected");
        } catch (VaultSession.SessionException e) {
            check(e.kind() == VaultSession.SessionException.Kind.ALREADY_UNLOCKED, "duplicate session has typed failure");
        }
        check(!second.key.isClosed(), "failed adoption leaves caller ownership intact");
        secondRepository.close(); second.key.close();

        session.lock();
        check(first.key.isClosed(), "locking closes the VaultKey owned by session");
        check(!session.isUnlocked() && !VaultSession.hasActiveSession(), "locking releases active session state");
        check(!firstRepository.isUnlocked(), "locking closes repository access");
        expectLocked(() -> firstRepository.listNoteIds(), "repository operations unavailable after lock");
        session.lock(); session.close();
        check(!VaultSession.hasActiveSession(), "repeated lock/close is safe");

        VaultKey reopenedKey = VaultCrypto.unlockWithPassword(first.header, "session password".toCharArray());
        VaultRepository reopenedRepository = VaultRepository.open(root.resolve("first").toFile());
        reopenedRepository.unlock(reopenedKey);
        VaultSession reopened = VaultSession.adopt(reopenedRepository, reopenedKey);
        check(reopened.isUnlocked(), "a new session can start after the prior session locks");
        reopened.lock();
    }

    private interface Action { void run() throws Exception; }
    private static void expectLocked(Action action, String name) throws Exception {
        try { action.run(); check(false, name + " did not throw"); }
        catch (VaultStorageException e) { check(e.kind() == VaultStorageException.Kind.LOCKED, name); }
    }
    private static void check(boolean ok, String name) { if (ok) passed++; else { failed++; System.err.println("FAIL: " + name); } }
    private static void deleteTree(Path root) throws Exception {
        if (!Files.exists(root)) return;
        try (java.util.stream.Stream<Path> paths = Files.walk(root)) {
            for (Path path : (Iterable<Path>) paths.sorted((a,b) -> b.compareTo(a))::iterator) Files.deleteIfExists(path);
        }
    }
}
