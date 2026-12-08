package com.neon.notes;

import android.app.Application;
import android.content.Context;

import com.neon.notes.core.Recognizer;
import com.neon.notes.core.Model;
import com.neon.notes.vault.VaultNoteWriter;
import com.neon.notes.vault.VaultSession;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;

public class NeonApp extends Application {
    Prefs prefs;
    Store store;
    /** Process-memory session owner; never serialized to preferences or disk. */
    VaultSession vaultSession;
    /** Transient editor handoff across Activity recreation; never written to saved state or disk. */
    VaultDraft retainedVaultDraft;

    static final class VaultDraft {
        final Model.Note note;
        final String recordId;
        final boolean fresh;
        final VaultNoteWriter writer;
        VaultDraft(Model.Note note, String recordId, boolean fresh, VaultNoteWriter writer) {
            this.note=note; this.recordId=recordId; this.fresh=fresh; this.writer=writer;
        }
    }
    private Recognizer recognizer;

    static NeonApp of(Context c) { return (NeonApp) c.getApplicationContext(); }

    @Override public void onCreate() {
        super.onCreate();
        Fx.init(this);
        prefs = new Prefs(this);
        store = new Store(this);
        store.load();
        store.purgeTrash(30L * 24 * 3600 * 1000);
    }

    /** Loads the on-device handwriting model lazily (first use) so start-up stays fast. */
    synchronized Recognizer recognizer() {
        if (recognizer == null) {
            try (InputStream in = getAssets().open("digits.bin")) {
                ByteArrayOutputStream b = new ByteArrayOutputStream(2_000_000);
                byte[] buf = new byte[65536];
                int n;
                while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
                recognizer = new Recognizer(b.toByteArray());
            } catch (Exception e) {
                recognizer = new Recognizer(new byte[784 * 10]);
            }
        }
        return recognizer;
    }
}
