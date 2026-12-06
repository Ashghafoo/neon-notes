package com.neon.notes;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import com.neon.notes.core.Model;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/** Persistent note store. One JSON file per note, written atomically; autosave is debounced. */
final class Store {
    interface Listener { void onNotesChanged(); }

    private final File dir;
    private final List<Model.Note> notes = new ArrayList<>();
    private final List<Listener> listeners = new ArrayList<>();
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Set<String> dirty = new HashSet<>();
    private final java.util.Map<String, Runnable> syncers = new java.util.HashMap<>();
    private final Runnable saveRunnable = new Runnable() { @Override public void run() { saveDirty(); } };
    private final Runnable notifyRunnable = new Runnable() { @Override public void run() { fire(); } };

    Store(Context c) {
        dir = new File(c.getFilesDir(), "notes");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
    }

    void load() {
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (!f.getName().endsWith(".json")) continue;
            try {
                notes.add(Model.Note.fromJson(read(f)));
            } catch (Exception e) {
                // keep the damaged file for recovery instead of deleting user data
                //noinspection ResultOfMethodCallIgnored
                f.renameTo(new File(dir, f.getName() + ".damaged"));
            }
        }
    }

    private static String read(File f) throws IOException {
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] b = new byte[(int) f.length()];
            int off = 0;
            while (off < b.length) { int n = in.read(b, off, b.length - off); if (n < 0) break; off += n; }
            return new String(b, 0, off, StandardCharsets.UTF_8);
        }
    }

    /** An open editor registers a hook that copies its live text into the model right before saving. */
    void setSyncer(String noteId, Runnable r) { if (r == null) syncers.remove(noteId); else syncers.put(noteId, r); }

    void addListener(Listener l) { if (!listeners.contains(l)) listeners.add(l); }
    void removeListener(Listener l) { listeners.remove(l); }
    private void fire() { for (Listener l : new ArrayList<>(listeners)) l.onNotesChanged(); }

    Model.Note byId(String id) {
        for (Model.Note n : notes) if (n.id.equals(id)) return n;
        return null;
    }

    List<Model.Note> all() { return notes; }

    /** "Unnamed note", then "Unnamed note 2", "Unnamed note 3" ... first name no other note uses. */
    String nextUnnamed(Model.Note self) {
        java.util.Set<String> used = new java.util.HashSet<>();
        for (Model.Note n : notes) if (n != self && n.name != null) used.add(n.name.trim());
        if (!used.contains("Unnamed note")) return "Unnamed note";
        for (int i = 2; ; i++) if (!used.contains("Unnamed note " + i)) return "Unnamed note " + i;
    }

    /** Notes for a list. favourites first, then newest. */
    List<Model.Note> list(boolean trashed, Boolean locked, String category) {
        List<Model.Note> out = new ArrayList<>();
        for (Model.Note n : notes) {
            if ((n.trashedAt > 0) != trashed) continue;
            if (locked != null && n.locked != locked) continue;
            if (category != null && !category.equals(n.category)) continue;
            out.add(n);
        }
        final boolean t = trashed;
        Collections.sort(out, new Comparator<Model.Note>() {
            @Override public int compare(Model.Note a, Model.Note b) {
                if (!t && a.favorite != b.favorite) return a.favorite ? -1 : 1;
                return Long.compare(t ? b.trashedAt : b.modified, t ? a.trashedAt : a.modified);
            }
        });
        return out;
    }

    int countAll() { int c = 0; for (Model.Note n : notes) if (n.trashedAt == 0) c++; return c; }
    int countLocked() { int c = 0; for (Model.Note n : notes) if (n.trashedAt == 0 && n.locked) c++; return c; }
    int countTrash() { int c = 0; for (Model.Note n : notes) if (n.trashedAt > 0) c++; return c; }

    Model.Note create(String category) {
        Model.Note n = new Model.Note();
        n.category = category == null ? "Personal" : category;
        notes.add(n);
        markDirty(n);
        scheduleNotify();
        return n;
    }

    Model.Note importNote(Model.Note n, String category) {
        if (category != null && n.category == null) n.category = category;
        n.modified = System.currentTimeMillis();
        notes.add(n);
        markDirty(n);
        flush();
        scheduleNotify();
        return n;
    }

    /** Called after any edit; schedules an autosave and refreshes lists. */
    void changed(Model.Note n) {
        n.modified = System.currentTimeMillis();
        markDirty(n);
        scheduleNotify();
    }

    void trash(Model.Note n) { n.trashedAt = System.currentTimeMillis(); markDirty(n); flush(); scheduleNotify(); }
    void restore(Model.Note n) { n.trashedAt = 0; n.modified = System.currentTimeMillis(); markDirty(n); flush(); scheduleNotify(); }

    void deleteForever(Model.Note n) {
        notes.remove(n);
        dirty.remove(n.id);
        final File f = new File(dir, n.id + ".json");
        io.submit(new Runnable() { @Override public void run() { //noinspection ResultOfMethodCallIgnored
            f.delete(); } });
        scheduleNotify();
    }

    void purgeTrash(long olderThanMs) {
        long now = System.currentTimeMillis();
        for (Model.Note n : new ArrayList<>(notes)) if (n.trashedAt > 0 && now - n.trashedAt > olderThanMs) deleteForever(n);
    }

    private void markDirty(Model.Note n) {
        dirty.add(n.id);
        main.removeCallbacks(saveRunnable);
        main.postDelayed(saveRunnable, 700);
    }

    private void scheduleNotify() {
        main.removeCallbacks(notifyRunnable);
        main.postDelayed(notifyRunnable, 120);
    }

    private void saveDirty() {
        for (String id : new ArrayList<>(dirty)) {
            Model.Note n = byId(id);
            if (n == null) continue;
            Runnable sy = syncers.get(id);
            if (sy != null) sy.run();
            write(n);
        }
        dirty.clear();
    }

    private void write(Model.Note n) {
        final String json = n.toJson();
        final File target = new File(dir, n.id + ".json");
        io.submit(new Runnable() {
            @Override public void run() {
                File tmp = new File(dir, target.getName() + ".tmp");
                try (FileOutputStream out = new FileOutputStream(tmp)) {
                    out.write(json.getBytes(StandardCharsets.UTF_8));
                    out.getFD().sync();
                } catch (IOException e) { return; }
                if (!tmp.renameTo(target)) { //noinspection ResultOfMethodCallIgnored
                    target.delete(); //noinspection ResultOfMethodCallIgnored
                    tmp.renameTo(target); }
            }
        });
    }

    /** Persists everything pending and waits for the disk write (used when the app goes to the background). */
    void flush() {
        main.removeCallbacks(saveRunnable);
        saveDirty();
        Future<?> f = io.submit(new Runnable() { @Override public void run() { } });
        try { f.get(3, TimeUnit.SECONDS); } catch (Exception ignored) { }
    }
}
