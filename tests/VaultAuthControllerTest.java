package com.neon.notes.vault;

import android.app.Activity;

import com.neon.notes.core.Model;
import com.neon.notes.core.VaultCrypto;
import com.neon.notes.core.VaultCrypto.Header;
import com.neon.notes.core.VaultCrypto.VaultException;
import com.neon.notes.core.VaultCrypto.VaultKey;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** JVM controller tests use a fake biometric bridge and do not simulate Android biometric security. */
public final class VaultAuthControllerTest {
    private static int passed;
    private static int failed;

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("neon-vault-auth-controller-test-");
        try {
            setupPasswordChangeAndBiometrics(root.resolve("lifecycle"));
            failedHeaderPersistence(root.resolve("failed-setup"));
            corruptHeader(root.resolve("corrupt-header"));
            resetLifecycle(root.resolve("reset"));
            enrollmentPersistenceFailure(root.resolve("enrollment-failure"));
        } finally {
            if (VaultSession.activeSession() != null) VaultSession.activeSession().lock();
            deleteTree(root);
        }
        System.out.println("VaultAuthControllerTest: " + passed + " passed, " + failed + " failed");
        if (failed != 0) System.exit(1);
    }

    private static void setupPasswordChangeAndBiometrics(Path root) throws Exception {
        Fixture f = new Fixture(root, null, false, false);
        try {
            char[] mismatchA = "alpha".toCharArray(), mismatchB = "beta".toCharArray();
            check(awaitSession(cb -> f.controller.setup(mismatchA, mismatchB, cb)).status() == VaultAuthController.Status.INVALID_INPUT,
                    "password confirmation mismatch rejected");
            check(!VaultSession.hasActiveSession(), "no session after mismatch");
            check(awaitSession(cb -> f.controller.setup(new char[0], new char[0], cb)).status() == VaultAuthController.Status.INVALID_INPUT,
                    "empty setup password rejected");

            char[] password = "correct horse".toCharArray(), confirmation = password.clone();
            VaultAuthController.Result<VaultSession> setup = awaitSession(cb -> f.controller.setup(password, confirmation, cb));
            check(setup.isSuccess(), "first-time setup succeeds");
            check(Arrays.equals(password, "correct horse".toCharArray()) && Arrays.equals(confirmation, password),
                    "caller password arrays are not modified");
            VaultSession session = setup.value();
            check(awaitSession(cb -> f.controller.unlockWithPassword("correct horse".toCharArray(), cb)).status()
                    == VaultAuthController.Status.SESSION_ALREADY_UNLOCKED, "second authentication cannot create another session");
            String noteId = session.repository().create(sampleNote("controller-note"));
            byte[] headerBeforeRepeat = readHeader(root);
            check(awaitSession(cb -> f.controller.setup("other pass".toCharArray(), "other pass".toCharArray(), cb)).status()
                    == VaultAuthController.Status.ALREADY_INITIALIZED, "setup refuses to overwrite existing Vault");
            check(Arrays.equals(headerBeforeRepeat, readHeader(root)), "repeated setup leaves existing header unchanged");

            check(awaitVoid(cb -> f.controller.changePassword("wrong".toCharArray(), "next".toCharArray(), "next".toCharArray(),
                    VaultCrypto.MIN_ITERATIONS, cb)).status() == VaultAuthController.Status.INCORRECT_PASSWORD,
                    "wrong old password cannot change password");
            check(awaitVoid(cb -> f.controller.changePassword("correct horse".toCharArray(), "one".toCharArray(), "two".toCharArray(),
                    VaultCrypto.MIN_ITERATIONS, cb)).status() == VaultAuthController.Status.INVALID_INPUT,
                    "new password confirmation mismatch rejected");

            f.bio.passwordForUnlock = "correct horse".toCharArray();
            check(awaitVoid(cb -> f.controller.enrollBiometrics(null, "correct horse".toCharArray(), "Enroll", cb)).status()
                    == VaultAuthController.Status.SUCCESS, "password reauthentication and biometric enrollment complete");
            Header withBio = readHeaderObject(root);
            check(withBio.hasBiometric() && "fake.alias".equals(withBio.biometricAlias()), "enrollment header contains test adapter metadata");
            check(indexOf(f.events, "persist") >= 0 && indexOf(f.events, "alias-cleanup") > indexOf(f.events, "persist"),
                    "header persistence precedes biometric alias cleanup");
            byte[] biometricBlob = withBio.biometricBlob();

            check(awaitVoid(cb -> f.controller.changePassword("correct horse".toCharArray(), "new pass".toCharArray(), "new pass".toCharArray(),
                    VaultCrypto.MIN_ITERATIONS, cb)).isSuccess(), "password change succeeds");
            Header afterChange = readHeaderObject(root);
            check(afterChange.hasBiometric() && afterChange.biometricAlias().equals(withBio.biometricAlias())
                    && Arrays.equals(afterChange.biometricBlob(), biometricBlob), "password rewrap preserves biometric wrapper");
            checkNotes(session, noteId, "existing note remains readable during password change");

            session.lock();
            check(awaitSession(cb -> f.controller.unlockWithPassword("correct horse".toCharArray(), cb)).status()
                    == VaultAuthController.Status.INCORRECT_PASSWORD, "old password rejected after change");
            check(!VaultSession.hasActiveSession(), "incorrect password creates no session");
            VaultSession unlocked = awaitSession(cb -> f.controller.unlockWithPassword("new pass".toCharArray(), cb)).value();
            check(unlocked != null, "new password unlocks Vault");
            checkNotes(unlocked, noteId, "existing encrypted note readable after password unlock");
            unlocked.lock();

            f.bio.passwordForUnlock = "new pass".toCharArray();
            f.bio.nextUnlockFailure = VaultAuthController.BioReason.LOCKED_OUT;
            check(awaitSession(cb -> f.controller.unlockWithBiometrics(null, "Unlock", cb)).status()
                    == VaultAuthController.Status.BIOMETRIC_LOCKED_OUT, "biometric lockout is a distinct result");
            check(!VaultSession.hasActiveSession(), "lockout creates no session");
            f.bio.nextUnlockFailure = VaultAuthController.BioReason.KEY_INVALIDATED;
            check(awaitSession(cb -> f.controller.unlockWithBiometrics(null, "Unlock", cb)).status()
                    == VaultAuthController.Status.BIOMETRIC_KEY_INVALIDATED, "invalidated biometric key is distinct");
            f.bio.nextUnlockFailure = VaultAuthController.BioReason.CANCELLED;
            check(awaitSession(cb -> f.controller.unlockWithBiometrics(null, "Unlock", cb)).status()
                    == VaultAuthController.Status.BIOMETRIC_CANCELLED, "biometric cancellation is distinct");
            f.bio.nextUnlockFailure = VaultAuthController.BioReason.NO_HARDWARE;
            check(awaitSession(cb -> f.controller.unlockWithBiometrics(null, "Unlock", cb)).status()
                    == VaultAuthController.Status.BIOMETRIC_UNAVAILABLE, "missing biometric hardware is distinct from password failure");
            check(awaitSession(cb -> f.controller.unlockWithPassword("new pass".toCharArray(), cb)).value() != null,
                    "password remains available when biometric hardware is unavailable");
            VaultSession fallbackSession = VaultSession.activeSession(); fallbackSession.lock();
            f.bio.nextUnlockFailure = null;
            VaultSession bioSession = awaitSession(cb -> f.controller.unlockWithBiometrics(null, "Unlock", cb)).value();
            check(bioSession != null, "fake successful biometric proof creates a session");
            checkNotes(bioSession, noteId, "fake biometric session opens existing encrypted note");
            bioSession.lock();

            f.bio.holdUnlock = true;
            f.bio.nextUnlockStarted = new CountDownLatch(1);
            CountDownLatch promptStarted = f.bio.nextUnlockStarted;
            AtomicReference<VaultAuthController.Result<VaultSession>> cancelledResult = new AtomicReference<>();
            CountDownLatch cancelledDone = new CountDownLatch(1);
            VaultAuthController.Request request = f.controller.unlockWithBiometrics(null, "Unlock", result -> {
                cancelledResult.set(result); cancelledDone.countDown();
            });
            check(promptStarted.await(10, TimeUnit.SECONDS), "fake biometric prompt begins");
            check(awaitSession(cb -> f.controller.unlockWithPassword("new pass".toCharArray(), cb)).status()
                    == VaultAuthController.Status.REQUEST_IN_PROGRESS, "parallel authentication attempt is rejected");
            check(request.cancel(), "active biometric request can be cancelled");
            check(cancelledDone.await(10, TimeUnit.SECONDS)
                    && cancelledResult.get().status() == VaultAuthController.Status.CANCELLED,
                    "cancelled biometric request returns cancellation");
            VaultKey staleKey = VaultCrypto.unlockWithPassword(readHeaderObject(root), "new pass".toCharArray());
            f.bio.completeHeldUnlock(staleKey);
            check(staleKey.isClosed() && !VaultSession.hasActiveSession(), "late success after cancellation closes key and creates no session");

            VaultSession forDisable = awaitSession(cb -> f.controller.unlockWithPassword("new pass".toCharArray(), cb)).value();
            check(awaitVoid(cb -> f.controller.disableBiometrics("wrong".toCharArray(), cb)).status()
                    == VaultAuthController.Status.INCORRECT_PASSWORD, "biometric disable requires correct password reauthentication");
            check(readHeaderObject(root).hasBiometric(), "failed disable leaves biometric wrapper intact");
            int persistAt = f.events.size();
            check(awaitVoid(cb -> f.controller.disableBiometrics("new pass".toCharArray(), cb)).isSuccess(), "biometric disable succeeds");
            Header noBio = readHeaderObject(root);
            check(!noBio.hasBiometric(), "biometric metadata removed from persisted header");
            check(indexOfFrom(f.events, "persist", persistAt) >= 0
                    && indexOfFrom(f.events, "alias-cleanup", persistAt) > indexOfFrom(f.events, "persist", persistAt),
                    "biometric disable persists header before alias deletion");
            checkNotes(forDisable, noteId, "disabling biometrics preserves the password session and note");
            forDisable.lock();
            VaultSession passwordFallback = awaitSession(cb -> f.controller.unlockWithPassword("new pass".toCharArray(), cb)).value();
            check(passwordFallback != null, "password unlock remains available after biometric removal");
            passwordFallback.lock();
        } finally { f.close(); }
    }

    private static void failedHeaderPersistence(Path root) throws Exception {
        VaultStore.CommitHook hook = (stage, target, temporary) -> {
            if (target.getName().equals("header.bin") && stage == VaultStore.CommitStage.AFTER_ATOMIC_MOVE)
                throw new IOException("injected initialization persistence failure");
        };
        Fixture f = new Fixture(root, hook, false, false);
        try {
            VaultAuthController.Result<VaultSession> result = awaitSession(cb -> f.controller.setup("persist fail".toCharArray(), "persist fail".toCharArray(), cb));
            check(result.status() == VaultAuthController.Status.STORAGE_FAILURE, "failed initial header persistence is reported");
            check(!VaultSession.hasActiveSession(), "failed header persistence creates no usable session");
            check(!Files.exists(root.resolve("vault")), "failed first-time setup removes its committed partial header");
            check(!Files.exists(root.resolve(".neon-vault-reset.pending")), "successful cleanup leaves no reset-pending marker");
        } finally { f.close(); }
    }

    private static void corruptHeader(Path root) throws Exception {
        Files.createDirectories(root.resolve("vault"));
        Files.write(root.resolve("vault/header.bin"), new byte[] { 1, 2, 3, 4 });
        Fixture f = new Fixture(root, null, false, false);
        try {
            VaultAuthController.Result<VaultSession> result = awaitSession(cb -> f.controller.unlockWithPassword("x".toCharArray(), cb));
            check(result.status() == VaultAuthController.Status.HEADER_CORRUPT, "corrupt header has typed result");
            check(!VaultSession.hasActiveSession(), "corrupt header creates no session");
        } finally { f.close(); }
    }

    private static void resetLifecycle(Path root) throws Exception {
        Fixture f = new Fixture(root, null, false, false);
        try {
            VaultSession session = awaitSession(cb -> f.controller.setup("reset me".toCharArray(), "reset me".toCharArray(), cb)).value();
            String trashedId = session.repository().create(sampleNote("before-reset-trash"));
            String activeId = session.repository().create(sampleNote("before-reset-active"));
            session.repository().moveToTrash(trashedId);
            check(awaitVoid(cb -> f.controller.reset("reset me".toCharArray(), false, cb)).status()
                    == VaultAuthController.Status.INVALID_INPUT, "reset cancellation requires explicit confirmation");
            check(session.isUnlocked() && Files.exists(root.resolve("vault/header.bin")),
                    "cancelled reset leaves Vault and session untouched");
            check(awaitVoid(cb -> f.controller.reset("wrong password".toCharArray(), true, cb)).status()
                    == VaultAuthController.Status.INCORRECT_PASSWORD, "incorrect password cannot reset Vault");
            check(session.isUnlocked() && session.repository().load(activeId) != null
                    && session.repository().listTrashIds().contains(trashedId),
                    "failed password check preserves active and trashed encrypted notes");
            f.bio.passwordForUnlock = "reset me".toCharArray();
            check(awaitVoid(cb -> f.controller.enrollBiometrics(null, "reset me".toCharArray(), "Enroll", cb)).isSuccess(),
                    "reset fixture has an enrolled biometric alias");
            check(awaitVoid(cb -> f.controller.reset("reset me".toCharArray(), true, cb)).isSuccess(),
                    "correct password and explicit confirmation reset Vault");
            check(!session.isUnlocked() && !VaultSession.hasActiveSession(), "reset locks active session and closes its key");
            check(!Files.exists(root.resolve("vault")), "reset removes header, records, and trash directory");
            check(f.aliasDeletes.get() == 1, "reset requests biometric Keystore alias cleanup");
            check(f.events.contains("reset-data-removed-before-alias-cleanup"),
                    "persistent Vault data is removed before biometric aliases");
            check(awaitSession(cb -> f.controller.unlockWithPassword("reset me".toCharArray(), cb)).status()
                    == VaultAuthController.Status.NOT_INITIALIZED, "old password cannot reopen after reset");
            VaultSession fresh = awaitSession(cb -> f.controller.setup("fresh vault".toCharArray(), "fresh vault".toCharArray(), cb)).value();
            check(fresh != null, "new vault can be initialized after completed reset");
            fresh.lock();
        } finally { f.close(); }

        Fixture cancelled = new Fixture(root.resolve("cancelled"), null, false, false);
        try {
            VaultSession session = awaitSession(cb -> cancelled.controller.setup("cancel reset".toCharArray(), "cancel reset".toCharArray(), cb)).value();
            CountDownLatch workerHeld = new CountDownLatch(1), releaseWorker = new CountDownLatch(1);
            cancelled.worker.execute(() -> {
                workerHeld.countDown();
                try { releaseWorker.await(10, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            });
            check(workerHeld.await(10, TimeUnit.SECONDS), "reset cancellation fixture holds controller worker");
            AtomicReference<VaultAuthController.Result<Void>> cancelledResult = new AtomicReference<>();
            CountDownLatch cancelledDone = new CountDownLatch(1);
            VaultAuthController.Request resetRequest = cancelled.controller.reset("cancel reset".toCharArray(), true, result -> {
                cancelledResult.set(result); cancelledDone.countDown();
            });
            check(resetRequest.cancel(), "reset can be cancelled before password verification and commit");
            releaseWorker.countDown();
            check(cancelledDone.await(10, TimeUnit.SECONDS)
                    && cancelledResult.get().status() == VaultAuthController.Status.CANCELLED,
                    "cancelled reset returns a cancellation result");
            check(session.isUnlocked() && Files.exists(cancelled.root.resolve("vault/header.bin"))
                    && !cancelled.controller.hasPendingReset(), "cancelled request creates no reset state and preserves the session");
        } finally { cancelled.close(); }

        Fixture partial = new Fixture(root.resolve("partial"), null, false, true);
        try {
            VaultSession session = awaitSession(cb -> partial.controller.setup("partial reset".toCharArray(), "partial reset".toCharArray(), cb)).value();
            String record = session.repository().create(sampleNote("partial"));
            check(record != null, "partial-reset fixture contains encrypted record");
            session.lock();
            check(awaitVoid(cb -> partial.controller.reset("wrong".toCharArray(), true, cb)).status()
                    == VaultAuthController.Status.INCORRECT_PASSWORD,
                    "reset also checks the current password when the Vault is already locked");
            check(Files.exists(partial.root.resolve("vault/header.bin")), "locked-state password failure leaves Vault files intact");
            partial.failAliasDelete.set(true);
            check(awaitVoid(cb -> partial.controller.reset("partial reset".toCharArray(), true, cb)).status() == VaultAuthController.Status.RESET_INCOMPLETE,
                    "Keystore cleanup failure reports reset incomplete");
            check(!Files.exists(partial.root.resolve("vault")), "failed reset leaves normal Vault path inaccessible");
            check(partial.controller.hasPendingReset(), "partial reset leaves a durable pending marker");
            check(awaitSession(cb -> partial.controller.unlockWithPassword("partial reset".toCharArray(), cb)).status()
                    == VaultAuthController.Status.RESET_INCOMPLETE, "pending reset blocks reopening old Vault");
            check(awaitVoid(cb -> partial.controller.reset(null, true, cb)).isSuccess(),
                    "explicit retry completes previously authenticated reset without a deleted header");
            check(awaitSession(cb -> partial.controller.unlockWithPassword("partial reset".toCharArray(), cb)).status()
                    == VaultAuthController.Status.NOT_INITIALIZED, "completed retry leaves no old header");
            check(awaitSession(cb -> partial.controller.setup("after partial reset".toCharArray(), "after partial reset".toCharArray(), cb)).value() != null,
                    "Vault can be initialized after retried reset");
        } finally { partial.close(); }

        Fixture interrupted = new Fixture(root.resolve("interrupted"), null, false, false);
        try {
            VaultSession session = awaitSession(cb -> interrupted.controller.setup("interrupted reset".toCharArray(), "interrupted reset".toCharArray(), cb)).value();
            session.repository().create(sampleNote("interrupted"));
            session.lock(); // Simulate the process stopping after the authenticated reset's directory rename.
            Path quarantine = interrupted.root.resolve(".neon-vault-reset-interrupted");
            Files.move(interrupted.root.resolve("vault"), quarantine, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            Files.createFile(interrupted.root.resolve(".neon-vault-reset.pending"));
            check(interrupted.controller.hasPendingReset(), "interrupted reset state is detected after restart");
            check(awaitVoid(cb -> interrupted.controller.reset(null, true, cb)).isSuccess(),
                    "confirmed retry removes quarantined encrypted data and finishes interrupted reset");
            check(!Files.exists(quarantine) && !interrupted.controller.hasPendingReset(),
                    "retry clears quarantine and reset marker");
            VaultSession fresh = awaitSession(cb -> interrupted.controller.setup("fresh after interruption".toCharArray(),
                    "fresh after interruption".toCharArray(), cb)).value();
            check(fresh != null, "fresh Vault initialization succeeds after interrupted reset recovery");
            fresh.lock();
        } finally { interrupted.close(); }
    }

    private static void enrollmentPersistenceFailure(Path root) throws Exception {
        Fixture f = new Fixture(root, null, true, false);
        try {
            VaultSession session = awaitSession(cb -> f.controller.setup("enroll fail".toCharArray(), "enroll fail".toCharArray(), cb)).value();
            check(awaitVoid(cb -> f.controller.enrollBiometrics(null, "enroll fail".toCharArray(), "Enroll", cb)).status()
                    == VaultAuthController.Status.STORAGE_FAILURE, "failed biometric-header persistence is surfaced");
            check(!readHeaderObject(root).hasBiometric(), "failed biometric update does not change header");
            check(f.events.contains("alias-discard"), "unreferenced newly created biometric alias is discarded after confirmed old header");
            check(session.isUnlocked(), "enrollment storage failure preserves password session");
            session.lock();
        } finally { f.close(); }
    }

    private static void checkNotes(VaultSession session, String id, String name) throws Exception {
        Model.Note note = session.repository().load(id);
        check("controller note content".equals(note.pages.get(0).text), name);
    }

    private static Model.Note sampleNote(String id) {
        Model.Note note = new Model.Note(); note.id = id; note.name = "controller title";
        note.pages.get(0).text = "controller note content";
        return note;
    }

    private static byte[] readHeader(Path root) throws Exception { return Files.readAllBytes(root.resolve("vault/header.bin")); }
    private static Header readHeaderObject(Path root) throws Exception { return Header.decode(readHeader(root)); }
    private static int indexOf(java.util.List<String> values, String value) { return values.indexOf(value); }
    private static int indexOfFrom(java.util.List<String> values, String value, int start) {
        for (int i = start; i < values.size(); i++) if (value.equals(values.get(i))) return i;
        return -1;
    }

    private interface Start<T> { VaultAuthController.Request start(VaultAuthController.Callback<T> callback); }
    private static VaultAuthController.Result<VaultSession> awaitSession(Start<VaultSession> start) throws Exception { return await(start); }
    private static VaultAuthController.Result<Void> awaitVoid(Start<Void> start) throws Exception { return await(start); }
    private static <T> VaultAuthController.Result<T> await(Start<T> start) throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<VaultAuthController.Result<T>> result = new AtomicReference<>();
        start.start(value -> { result.set(value); done.countDown(); });
        if (!done.await(30, TimeUnit.SECONDS)) throw new AssertionError("Controller operation timed out");
        return result.get();
    }

    private static final class Fixture implements AutoCloseable {
        final Path root;
        final FakeBiometrics bio = new FakeBiometrics();
        final java.util.List<String> events = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        final AtomicInteger aliasDeletes = new AtomicInteger();
        final AtomicBoolean failAliasDelete = new AtomicBoolean();
        final VaultAuthController controller;
        final ExecutorService worker = Executors.newSingleThreadExecutor();
        Fixture(Path root, VaultStore.CommitHook hook, boolean failHeaderReplace, boolean failAliasDeleteOnce) throws IOException {
            this.root = root; Files.createDirectories(root);
            this.failAliasDelete.set(failAliasDeleteOnce);
            VaultAuthController.VaultStoreOpener storeOpener = directory -> new VaultStore(directory, hook);
            VaultAuthController.VaultRepositoryOpener repositoryOpener = VaultRepository::open;
            VaultAuthController.HeaderPersister persister = (repository, oldHeader, replacement) -> {
                if (failHeaderReplace) throw new IOException("injected header replacement failure");
                repository.replaceHeader(oldHeader, replacement); events.add("persist");
            };
            VaultAuthController.AliasCleaner aliases = () -> {
                aliasDeletes.incrementAndGet();
                if (failAliasDelete.compareAndSet(true, false)) throw new GeneralSecurityException("injected alias cleanup failure");
                if (Files.exists(root.resolve("vault"))) throw new IOException("Vault path still exists before alias cleanup");
                events.add("reset-data-removed-before-alias-cleanup");
                events.add("alias-cleanup");
            };
            controller = new VaultAuthController(root.toFile(), worker, Runnable::run, bio, storeOpener, repositoryOpener,
                    persister, aliases, new VaultAuthController.AtomicResetFiles(), VaultCrypto.MIN_ITERATIONS, true);
            bio.events = events;
        }
        @Override public void close() { controller.close(); if (VaultSession.activeSession() != null) VaultSession.activeSession().lock(); bio.close(); }
    }

    private static final class FakeBiometrics implements VaultAuthController.BiometricBridge, AutoCloseable {
        char[] passwordForUnlock = "test-password".toCharArray();
        java.util.List<String> events = new java.util.ArrayList<>();
        VaultAuthController.BioReason nextUnlockFailure;
        boolean holdUnlock;
        CountDownLatch nextUnlockStarted = new CountDownLatch(1);
        VaultAuthController.BioCallback<VaultKey> heldCallback;

        @Override public VaultAuthController.VaultBiometricToken reauthenticateForEnrollment(Header header, char[] password) throws Exception {
            VaultKey key = VaultCrypto.unlockWithPassword(header, password);
            return new FakeToken(header, key);
        }

        @Override public VaultAuthController.VaultBiometricRequest enroll(Activity activity,
                VaultAuthController.VaultBiometricToken authorization, String title,
                VaultAuthController.BioCallback<VaultAuthController.VaultHeaderUpdate> callback) {
            events.add("prompt-enroll");
            FakeToken token = (FakeToken) authorization;
            authorization.close();
            byte[] blob = new byte[61]; blob[0] = 12;
            try { callback.onSuccess(new FakeHeaderUpdate(token.header.withBiometric("fake.alias", blob), events)); }
            catch (VaultException e) { callback.onFailure(VaultAuthController.BioReason.PROMPT_ERROR); }
            return () -> { };
        }

        @Override public VaultAuthController.VaultBiometricRequest unlock(Activity activity, Header header, String title,
                VaultAuthController.BioCallback<VaultKey> callback) {
            events.add("prompt-unlock");
            if (holdUnlock) { heldCallback = callback; nextUnlockStarted.countDown(); return () -> { }; }
            if (nextUnlockFailure != null) {
                VaultAuthController.BioReason reason = nextUnlockFailure; nextUnlockFailure = null;
                callback.onFailure(reason); return () -> { };
            }
            try { callback.onSuccess(VaultCrypto.unlockWithPassword(header, passwordForUnlock)); }
            catch (VaultException e) { callback.onFailure(VaultAuthController.BioReason.AUTH_FAILED); }
            return () -> { };
        }

        @Override public VaultAuthController.VaultHeaderUpdate disableAfterPasswordReauthentication(Header header, char[] password) throws Exception {
            VaultKey key = VaultCrypto.unlockWithPassword(header, password); key.close();
            return new FakeHeaderUpdate(header.withoutBiometric(), events);
        }

        void completeHeldUnlock(VaultKey key) {
            VaultAuthController.BioCallback<VaultKey> callback = heldCallback;
            heldCallback = null; holdUnlock = false;
            if (callback != null) callback.onSuccess(key);
        }

        @Override public void close() { wipe(passwordForUnlock); }
    }

    private static final class FakeToken implements VaultAuthController.VaultBiometricToken {
        final Header header;
        final VaultKey key;
        FakeToken(Header header, VaultKey key) { this.header = header; this.key = key; }
        @Override public void close() { key.close(); }
    }

    private static final class FakeHeaderUpdate implements VaultAuthController.VaultHeaderUpdate {
        private final Header header;
        private final java.util.List<String> events;
        private boolean finalized;
        FakeHeaderUpdate(Header header, java.util.List<String> events) { this.header = header; this.events = events; }
        @Override public Header header() { return header; }
        @Override public void onHeaderPersisted() throws Exception {
            if (finalized) throw new IllegalStateException(); finalized = true; events.add("alias-cleanup");
        }
        @Override public void discardIfHeaderNotPersisted() { if (!finalized) { finalized = true; events.add("alias-discard"); } }
    }

    private static void check(boolean ok, String name) { if (ok) passed++; else { failed++; System.err.println("FAIL: " + name); } }
    private static void wipe(char[] value) { if (value != null) Arrays.fill(value, '\0'); }
    private static void deleteTree(Path root) throws Exception {
        if (!Files.exists(root)) return;
        try (java.util.stream.Stream<Path> paths = Files.walk(root)) {
            for (Path path : (Iterable<Path>) paths.sorted((a,b) -> b.compareTo(a))::iterator) Files.deleteIfExists(path);
        }
    }
}


