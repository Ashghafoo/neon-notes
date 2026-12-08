package com.neon.notes.vault;

import com.neon.notes.core.Model;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;

/** Serial, snapshot-based Vault editor persistence. It never delegates to ordinary Store. */
public final class VaultNoteWriter implements AutoCloseable {
    public interface Callback { void complete(boolean success, VaultStorageException error); }

    private final VaultRepository repository;
    private final String recordId;
    private final boolean fresh;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final AtomicBoolean closed = new AtomicBoolean();
    private boolean created;
    private boolean lastWriteFailed;

    public VaultNoteWriter(VaultRepository repository, String recordId, boolean fresh) {
        if (repository == null || recordId == null || recordId.isEmpty()) throw new IllegalArgumentException("Repository and record ID are required");
        this.repository = repository;
        this.recordId = recordId;
        this.fresh = fresh;
        this.created = !fresh;
    }

    public static String newRecordId() { return VaultRepository.newNoteId(); }
    public String recordId() { return recordId; }

    /** Takes an in-memory deep snapshot before queuing work, then serializes writes in submission order. */
    public void save(Model.Note note, Callback callback) {
        if (closed.get() || note == null) { finish(callback, false, null); return; }
        final Model.Note snapshot;
        try { snapshot = Model.Note.fromJson(note.toJson()); }
        catch (RuntimeException e) { finish(callback, false, null); return; }
        try {
            worker.execute(() -> {
                try {
                    if (!created) {
                        List<String> ids = repository.listNoteIds();
                        if (ids.contains(recordId)) repository.update(recordId, snapshot);
                        else repository.create(recordId, snapshot);
                        created = true;
                    } else repository.update(recordId, snapshot);
                    lastWriteFailed = false;
                    finish(callback, true, null);
                } catch (VaultStorageException e) { lastWriteFailed = true; finish(callback, false, e); }
                finally { clearSnapshot(snapshot); }
            });
        } catch (RejectedExecutionException e) { clearSnapshot(snapshot); finish(callback, false, null); }
    }

    /** Completion is ordered after all previously submitted saves. */
    public void flush(Callback callback) {
        if (closed.get()) { finish(callback, false, null); return; }
        try { worker.execute(() -> finish(callback, !lastWriteFailed, null)); }
        catch (RejectedExecutionException e) { finish(callback, false, null); }
    }

    private static void clearSnapshot(Model.Note note) {
        if (note == null) return;
        note.name = null;
        for (Model.Page page : note.pages) {
            page.text = null;
            page.runs.clear();
            for (Model.Stroke stroke : page.strokes) java.util.Arrays.fill(stroke.pts, 0f);
            page.strokes.clear(); page.results.clear();
        }
        note.pages.clear();
    }

    private static void finish(Callback callback, boolean success, VaultStorageException error) {
        if (callback != null) callback.complete(success, error);
    }

    /** The VaultSession owns the repository and key; this writer only stops its queue. */
    @Override public void close() { if (closed.compareAndSet(false, true)) worker.shutdown(); }
}
