package com.neon.notes;

import android.app.Application;
import android.content.Context;

import com.neon.notes.core.Recognizer;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;

public class NeonApp extends Application {
    Prefs prefs;
    Store store;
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
