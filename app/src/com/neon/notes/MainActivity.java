package com.neon.notes;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.RectF;
import android.net.Uri;
import android.os.Bundle;
import android.os.Build;
import android.view.View;
import android.window.BackEvent;
import android.window.OnBackAnimationCallback;
import android.window.OnBackInvokedDispatcher;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import com.neon.notes.core.Model;
import com.neon.notes.core.NeonFile;
import com.neon.notes.vault.VaultAuthController;
import com.neon.notes.vault.VaultNoteWriter;
import com.neon.notes.vault.VaultRepository;
import com.neon.notes.vault.VaultSession;
import com.neon.notes.vault.VaultStorageException;

import java.io.InputStream;
import java.io.OutputStream;

/** Single activity: home, editor and settings. Back uses the standard back button (predictive back is left out for now). */
public class MainActivity extends Activity implements HomeScreen.Host, EditorScreen.Host, SettingsScreen.Host, VaultScreen.Host {
    private static final int REQ_EXPORT = 7101, REQ_IMPORT = 7102;

    private NeonApp app;
    private Palette pal;
    private FrameLayout stage;
    private HomeScreen home;
    private EditorScreen editor;      // full-screen editor (phone / medium tablet)
    private SettingsScreen settings;
    private VaultScreen vaultScreen;
    private VaultAuthController vaultAuth;
    private VaultNoteWriter vaultWriter;
    private boolean vaultClosePending;
    private View vaultLifecycleCover;
    private long vaultLifecycleLockTicket = VaultLifecycleGate.NO_TICKET;
    private boolean screenOffReceiverRegistered;
    private boolean unlocked;
    private Model.Note pendingExport;
    private int pendingFormat;
    private boolean animating;
    private Object backCb;            // OnBackAnimationCallback (API 34+) or OnBackInvokedCallback (API 33)
    private boolean backRegistered;
    private View backTarget;
    private float backGestureT = -1f;
    // card <-> note transition
    private RectF revealFrom;
    private float revealT = 1f, rl, rt, rr, rb, rrad;
    private float cornerFrom;
    private android.animation.ValueAnimator revealAnim;
    private final BroadcastReceiver screenOffReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (intent != null && Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) beginVaultLifecycleLock();
        }
    };

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        app = NeonApp.of(this);
        registerScreenOffReceiver();
        pal = Palette.make(this, app.prefs);
        Compat.edgeToEdge(this, !pal.dark);
        stage = new FrameLayout(this);
        stage.setBackgroundColor(pal.bg);
        setContentView(stage);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        home = new HomeScreen(this, app, pal, this);
        stage.addView(home, new FrameLayout.LayoutParams(-1, -1));
        home.requestApplyInsets();
        if (b != null) {
            home.mode = b.getInt("mode", HomeScreen.ALL) == HomeScreen.TRASH ? HomeScreen.TRASH : HomeScreen.ALL;
            String id = b.getString("noteId");
            Model.Note n = id == null ? null : app.store.byId(id);
            boolean savedVaultOpen = b.getBoolean("vaultOpen");
            boolean lifecycleLockPending = app.vaultLifecycleGate.isLockPending();
            if (savedVaultOpen) { if (!lifecycleLockPending) openVault(); }
            else if (b.getBoolean("settings")) showSettings(false);
            else if (n != null && !n.locked && n.trashedAt == 0) openEditor(n, null, false, false);
            if (savedVaultOpen && !lifecycleLockPending && app.retainedVaultDraft != null) {
                NeonApp.VaultDraft draft = app.retainedVaultDraft;
                openVaultEditor(draft.note, draft.recordId, draft.fresh, draft.writer);
            }
        }
        handleIntent(getIntent());
    }

    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); setIntent(i); handleIntent(i); }

    private void handleIntent(Intent i) {
        if (i == null || !Intent.ACTION_VIEW.equals(i.getAction()) || i.getData() == null) return;
        importFrom(i.getData());
        setIntent(new Intent());
    }

    @Override protected void onSaveInstanceState(Bundle b) {
        super.onSaveInstanceState(b);
        b.putInt("mode", home.mode);
        if (editor != null && !editor.isVaultEditor()) b.putString("noteId", editor.note.id);
        b.putBoolean("settings", settings != null);
        b.putBoolean("vaultOpen", vaultScreen != null);
        if (editor != null && editor.isVaultEditor() && vaultWriter != null) {
            app.retainedVaultDraft = new NeonApp.VaultDraft(editor.note, vaultWriter.recordId(), editor.fresh, vaultWriter);
            editor.saveNow();
        }
    }

    @Override protected void onResume() {
        super.onResume();
        app.vaultLifecycleGate.onForeground();
        app.setCurrentMainActivity(this);
        home.onShown();
        if (app.vaultLifecycleGate.isLockPending()) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
            showVaultLifecycleCover();
        }
        updateBackCallback();
    }

    // ------------------------------------------------------------------ predictive back (API 33+)
    private boolean backHasWork() {
        if (editor != null || settings != null || vaultScreen != null) return true;
        return (home.pane() != null && home.pane().canConsumeBack()) || home.canConsumeBack();
    }

    /** The system back-to-home animation is kept when nothing in the app needs the back gesture. */
    private void updateBackCallback() {
        if (Build.VERSION.SDK_INT < 33) return;
        boolean want = backHasWork();
        if (want == backRegistered) return;
        OnBackInvokedDispatcher d = getOnBackInvokedDispatcher();
        if (want) {
            if (backCb == null) backCb = Build.VERSION.SDK_INT >= 34 ? makeAnimCallback() : makeSimpleCallback();
            d.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, (android.window.OnBackInvokedCallback) backCb);
        } else if (backCb != null) d.unregisterOnBackInvokedCallback((android.window.OnBackInvokedCallback) backCb);
        backRegistered = want;
    }

    private Object makeSimpleCallback() {
        return new android.window.OnBackInvokedCallback() { @Override public void onBackInvoked() { onBackPressed(); } };
    }

    private Object makeAnimCallback() {
        return new OnBackAnimationCallback() {
            @Override public void onBackStarted(BackEvent e) { backTarget = editor != null && !editor.canConsumeBack() ? editor : settings; if (backTarget != null) backTarget.setPivotY(backTarget.getHeight() / 2f); }
            @Override public void onBackProgressed(BackEvent e) {
                View v = backTarget;
                if (v == null) return;
                float p = e.getProgress();
                if (v == editor && revealFrom != null) {
                    if (v.getOutlineProvider() == null || !v.getClipToOutline()) initReveal(v);
                    backGestureT = 1f - 0.45f * p;
                    cornerFrom = Fx.dp(34);
                    applyReveal(editor, backGestureT);
                    return;
                }
                float sc = 1f - 0.1f * p;
                v.setPivotX(e.getSwipeEdge() == BackEvent.EDGE_LEFT ? v.getWidth() : 0f);
                v.setScaleX(sc); v.setScaleY(sc);
                v.setTranslationX((e.getSwipeEdge() == BackEvent.EDGE_LEFT ? 1 : -1) * p * Fx.dp(24));
                v.setAlpha(1f - 0.25f * p);
            }
            @Override public void onBackInvoked() {
                View v = backTarget;
                backTarget = null;
                if (v != null && v != editor && animating) { v.setScaleX(1f); v.setScaleY(1f); v.setTranslationX(0f); v.setAlpha(1f); }
                onBackPressed();
            }
            @Override public void onBackCancelled() {
                final View v = backTarget;
                backTarget = null;
                if (v != null && v == editor && backGestureT >= 0f) {
                    backGestureT = -1f;
                    final EditorScreen es = editor;
                    Fx.animate(revealT, 1f, 220, Fx.STANDARD, new Fx.Frame() { @Override public void apply(float t) { applyReveal(es, t); } }, new Runnable() { @Override public void run() { finishReveal(es); } });
                    return;
                }
                if (v != null) v.animate().scaleX(1f).scaleY(1f).translationX(0f).alpha(1f).setDuration(220).setInterpolator(Fx.STANDARD).start();
            }
        };
    }

    @Override protected void onPause() {
        super.onPause();
        saveAll();
    }

    @Override protected void onStop() {
        super.onStop();
        saveAll();
        if (!isChangingConfigurations()) beginVaultLifecycleLock();
        // locked content must not stay open once the app leaves the screen
        unlocked = false;
        if (editor != null && !editor.isVaultEditor() && editor.note.locked) closeEditorNow();
        if (home.mode == HomeScreen.LOCKED) home.setMode(HomeScreen.ALL);
    }

    @Override protected void onDestroy() {
        super.onDestroy(); home.onHidden();
        app.clearCurrentMainActivity(this);
        unregisterScreenOffReceiver();
        if (vaultScreen != null) vaultScreen.destroy();
        if (vaultAuth != null) vaultAuth.close();
        if (vaultWriter != null && (app.retainedVaultDraft == null || app.retainedVaultDraft.writer != vaultWriter)) vaultWriter.close();
    }

    private void saveAll() {
        // Once the lifecycle lock owns the Vault writer, do not enqueue later snapshots behind its flush barrier.
        if (editor != null && (!editor.isVaultEditor() || !app.vaultLifecycleGate.isLockPending())) editor.saveNow();
        if (home.pane() != null) home.pane().saveNow();
        app.store.flush();
    }

    // ------------------------------------------------------------------ HomeScreen.Host
    @Override public void openNote(Model.Note n, RectF origin, boolean fresh) { openEditor(n, origin, fresh, true); }
    @Override public void openSettings() { showSettings(true); }
    @Override public boolean unlocked() { return unlocked; }
    @Override public boolean canLock() { return Auth.deviceSecure(this); }
    @Override public void backStateChanged() { updateBackCallback(); }
    @Override public Activity activity() { return this; }
    @Override public EditorScreen.Host editorHost() { return this; }
    @Override public void openVault() {
        if (vaultScreen != null || editor != null || settings != null) return;
        if (app.vaultLifecycleGate.isLockPending()) { showVaultLifecycleCover(); return; }
        vaultAuth = new VaultAuthController(this);
        vaultScreen = new VaultScreen(this, app, pal, vaultAuth, this);
        stage.addView(vaultScreen, new FrameLayout.LayoutParams(-1, -1));
        vaultScreen.requestApplyInsets();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        updateBackCallback();
    }

    @Override public void openVaultEditor(Model.Note note, String recordId, boolean fresh) {
        openVaultEditor(note, recordId, fresh, null);
    }

    private void openVaultEditor(Model.Note note, String recordId, boolean fresh, VaultNoteWriter retainedWriter) {
        if (vaultScreen == null || editor != null || app.vaultSession == null || !app.vaultSession.isUnlocked()) return;
        try {
            String stableId = recordId == null ? VaultNoteWriter.newRecordId() : recordId;
            vaultWriter = retainedWriter == null ? new VaultNoteWriter(app.vaultSession.repository(), stableId, fresh) : retainedWriter;
            final VaultNoteWriter writer = vaultWriter;
            EditorScreen.SaveHandler saves = new EditorScreen.SaveHandler() {
                @Override public void save(Model.Note model, EditorScreen.SaveCallback callback) {
                    writer.save(model, (ok, error) -> runOnUiThread(() -> {
                        if (ok && vaultScreen != null && !isChangingConfigurations() && !isDestroyed()) vaultScreen.refreshNotes();
                        callback.complete(ok);
                    }));
                }
                @Override public void flush(EditorScreen.SaveCallback callback) {
                    writer.flush((ok, error) -> runOnUiThread(() -> callback.complete(ok)));
                }
                @Override public void release() { writer.close(); }
            };
            editor = new EditorScreen(this, app, pal, note, fresh, this, saves);
            stage.addView(editor, new FrameLayout.LayoutParams(-1, -1));
            editor.requestApplyInsets();
            updateBackCallback();
        } catch (VaultStorageException e) { toast("The Vault is locked. Unlock it again to edit."); }
    }

    @Override public void lockVaultSession() {
        VaultSession session = app.vaultSession;
        app.vaultSession = null;
        if (session != null) session.lock();
        if (vaultScreen != null) vaultScreen.lockAfterSave();
        home.refreshNav();
    }

    private void registerScreenOffReceiver() {
        if (screenOffReceiverRegistered) return;
        IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(screenOffReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(screenOffReceiver, filter);
        screenOffReceiverRegistered = true;
    }

    private void unregisterScreenOffReceiver() {
        if (!screenOffReceiverRegistered) return;
        try { unregisterReceiver(screenOffReceiver); } catch (IllegalArgumentException ignored) { }
        screenOffReceiverRegistered = false;
    }

    /** Locks after the Vault writer has drained, while a secure cover prevents interim display. */
    private void beginVaultLifecycleLock() {
        boolean hasVaultState = vaultScreen != null || (editor != null && editor.isVaultEditor())
                || app.vaultSession != null;
        if (!hasVaultState) return;
        long ticket = app.vaultLifecycleGate.requestLock();
        if (ticket == VaultLifecycleGate.NO_TICKET) { showVaultLifecycleCover(); return; }
        vaultLifecycleLockTicket = ticket;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        showVaultLifecycleCover();

        EditorScreen vaultEditor = editor != null && editor.isVaultEditor() ? editor : null;
        try {
            if (vaultEditor != null) {
                vaultEditor.saveNow(saved -> finishVaultLifecycleLock(ticket, saved));
            } else if (vaultWriter != null) {
                vaultWriter.flush((saved, error) -> runOnUiThread(() -> finishVaultLifecycleLock(ticket, saved)));
            } else {
                finishVaultLifecycleLock(ticket, true);
            }
        } catch (RuntimeException e) {
            finishVaultLifecycleLock(ticket, false);
        }
    }

    private void showVaultLifecycleCover() {
        if (stage == null || vaultLifecycleCover != null) return;
        FrameLayout cover = new FrameLayout(this);
        cover.setBackgroundColor(pal.bg);
        cover.setClickable(true);
        cover.setFocusable(true);
        TextView message = Widgets.text(this, "Locking Vault…", 16, pal.text, Fx.semibold);
        message.setGravity(android.view.Gravity.CENTER);
        cover.addView(message, new FrameLayout.LayoutParams(-1, -1));
        stage.addView(cover, new FrameLayout.LayoutParams(-1, -1));
        vaultLifecycleCover = cover;
    }

    private void finishVaultLifecycleLock(long ticket, boolean saved) {
        if (!saved) app.vaultLifecycleSaveFailed = true;
        clearVaultLifecycleUi();
        VaultSession session = app.vaultSession;
        app.vaultSession = null;
        if (session != null) session.lock();

        app.vaultLifecycleGate.completeLock(ticket);
        if (vaultLifecycleLockTicket == ticket) vaultLifecycleLockTicket = VaultLifecycleGate.NO_TICKET;
        clearVaultLifecycleCover();
        app.notifyVaultLifecycleLockCompleted();
    }

    /** Drops all decrypted views and transient editor models after their queued save has finished. */
    private void clearVaultLifecycleUi() {
        EditorScreen vaultEditor = editor != null && editor.isVaultEditor() ? editor : null;
        if (vaultEditor != null) {
            editor = null;
            vaultClosePending = false;
            vaultEditor.release();
            stage.removeView(vaultEditor);
            clearVaultNote(vaultEditor.note);
        }

        NeonApp.VaultDraft draft = app.retainedVaultDraft;
        app.retainedVaultDraft = null;
        if (draft != null) clearVaultNote(draft.note);

        VaultNoteWriter writer = vaultWriter;
        vaultWriter = null;
        if (writer != null) writer.close();

        VaultScreen screen = vaultScreen;
        vaultScreen = null;
        if (screen != null) { screen.destroy(); stage.removeView(screen); }
        VaultAuthController auth = vaultAuth;
        vaultAuth = null;
        if (auth != null) auth.close();
    }

    private void clearVaultLifecycleCover() {
        View cover = vaultLifecycleCover;
        vaultLifecycleCover = null;
        if (cover != null && stage != null) stage.removeView(cover);
        if (vaultScreen == null && (editor == null || !editor.isVaultEditor())) {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
        }
    }

    private void onVaultLifecycleLockCompleted() {
        if (isFinishing() || app.vaultLifecycleGate.isLockPending()) return;
        clearVaultLifecycleUi();
        clearVaultLifecycleCover();
        home.refreshNav();
    }

    private static void clearVaultNote(Model.Note note) {
        if (note == null) return;
        note.name = null;
        for (Model.Page page : note.pages) {
            page.text = null;
            page.runs.clear();
            for (Model.Stroke stroke : page.strokes) {
                if (stroke.pts != null) java.util.Arrays.fill(stroke.pts, 0f);
            }
            page.strokes.clear();
            for (Model.MathResult result : page.results) {
                result.expr = null;
                result.text = null;
                result.strokeIds.clear();
            }
            page.results.clear();
        }
        note.pages.clear();
    }

    void onVaultLifecycleLockCompletedFromApplication() {
        onVaultLifecycleLockCompleted();
    }

    @Override public void closeVaultScreen() {
        if (editor != null && editor.isVaultEditor()) { closeEditor(editor); return; }
        VaultSession session = app.vaultSession;
        app.vaultSession = null;
        if (session != null) session.lock();
        VaultScreen v = vaultScreen; vaultScreen = null;
        if (v != null) { v.destroy(); stage.removeView(v); }
        if (vaultAuth != null) { vaultAuth.close(); vaultAuth = null; }
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
        home.refreshNav(); updateBackCallback();
    }

    @Override public void authenticate(String title, final Runnable ok) {
        Auth.authenticate(this, title, new Runnable() { @Override public void run() { unlocked = true; ok.run(); } }, new Auth.Fail() {
            @Override public void onFail(boolean noLock) {
                if (noLock) Sheets.message(MainActivity.this, pal, "Set up a screen lock", "Locked Notes use your fingerprint, face or screen lock. Set a screen lock in Android settings first.");
            }
        });
    }

    // ------------------------------------------------------------------ screens
    private void openEditor(Model.Note n, RectF origin, boolean fresh, boolean animate) {
        if (editor != null || animating) return;
        editor = new EditorScreen(this, app, pal, n, fresh, this);
        stage.addView(editor, new FrameLayout.LayoutParams(-1, -1));
        editor.requestApplyInsets();
        if (n.locked) getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        updateBackCallback();
        if (!animate) return;
        animating = true;
        final EditorScreen v = editor;
        if (origin != null && origin.width() > 0 && origin.height() > 0) {
            revealFrom = new RectF(origin);
            cornerFrom = Math.min(Fx.dp(34), Math.min(origin.width(), origin.height()) / 2f);
            initReveal(v);
            v.post(new Runnable() { @Override public void run() {
                revealAnim = Fx.animate(0f, 1f, 480, Fx.EMPHASIZED, new Fx.Frame() { @Override public void apply(float t) { applyReveal(v, t); } },
                        new Runnable() { @Override public void run() { finishReveal(v); animating = false; } });
            } });
            applyReveal(v, 0f);
            return;
        }
        v.setAlpha(0f);
        v.setScaleX(0.94f); v.setScaleY(0.94f);
        v.setTranslationY(Fx.dp(36));
        v.animate().alpha(1f).scaleX(1f).scaleY(1f).translationY(0).setDuration(340).setInterpolator(Fx.EMPHASIZED)
                .withEndAction(new Runnable() { @Override public void run() { animating = false; } }).start();
    }

    private void initReveal(final View v) {
        v.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override public void getOutline(View view, android.graphics.Outline o) { o.setRoundRect((int) rl, (int) rt, (int) rr, (int) rb, rrad); }
        });
        v.setClipToOutline(true);
    }

    /** t = 0: the note is the size of its card. t = 1: full screen. */
    private void applyReveal(EditorScreen v, float t) {
        revealT = t;
        float W = stage.getWidth(), H = stage.getHeight();
        RectF o = revealFrom;
        rl = o.left * (1 - t); rt = o.top * (1 - t);
        rr = o.right + (W - o.right) * t; rb = o.bottom + (H - o.bottom) * t;
        rrad = cornerFrom * (1 - t) + Fx.dp(2) * (1 - t);
        v.invalidateOutline();
        v.setSurface(Fx.mix(pal.card, pal.bg, Math.min(1f, t * 1.4f)));
        v.setContentAlpha(Math.max(0f, Math.min(1f, (t - 0.18f) / 0.6f)));
        home.setPivotX(W / 2f); home.setPivotY(H / 2f);
        home.setScaleX(1f - 0.05f * t); home.setScaleY(1f - 0.05f * t);
        home.setAlpha(1f - 0.4f * t);
    }

    private void finishReveal(View v) {
        v.setClipToOutline(false);
        v.setOutlineProvider(android.view.ViewOutlineProvider.BACKGROUND);
        if (v instanceof EditorScreen) { ((EditorScreen) v).setSurface(pal.bg); ((EditorScreen) v).setContentAlpha(1f); }
        home.setScaleX(1f); home.setScaleY(1f); home.setAlpha(1f);
        revealT = 1f;
    }

    @Override public void closeEditor(final EditorScreen s) {
        if (s != editor || animating) return;
        if (s.isVaultEditor()) {
            if (vaultClosePending) return;
            vaultClosePending = true; s.setVaultClosePending(true);
            s.saveNow(success -> {
                if (s != editor) return;
                vaultClosePending = false; s.setVaultClosePending(false);
                if (success) closeVaultEditorNow(s); else showVaultSaveFailure(s);
            });
            return;
        }
        animating = true;
        s.saveNow();
        Compat.hideKeyboard(s);
        RectF target = home.cardRect(s.note.id);
        if (target == null) target = revealFrom;
        if (target != null && target.width() > 0) {
            revealFrom = new RectF(target);
            cornerFrom = Math.min(Fx.dp(34), Math.min(target.width(), target.height()) / 2f);
            initReveal(s);
            s.setScaleX(1f); s.setScaleY(1f); s.setTranslationX(0f); s.setAlpha(1f);
            float start = backGestureT >= 0f ? backGestureT : 1f;
            backGestureT = -1f;
            revealAnim = Fx.animate(start, 0f, 420, Fx.STANDARD, new Fx.Frame() { @Override public void apply(float t) { applyReveal(s, t); } },
                    new Runnable() { @Override public void run() { finishReveal(s); animating = false; closeEditorNow(); } });
            return;
        }
        s.animate().alpha(0f).scaleX(0.96f).scaleY(0.96f).translationY(Fx.dp(30)).setDuration(240).setInterpolator(Fx.STANDARD)
                .withEndAction(new Runnable() { @Override public void run() { animating = false; closeEditorNow(); } }).start();
    }

    private void closeEditorNow() {
        EditorScreen e = editor;
        if (e == null) return;
        if (e.isVaultEditor()) { closeEditor(e); return; }
        editor = null;
        vaultClosePending = false;
        e.saveNow();
        e.release();
        Model.Note n = e.note;
        stage.removeView(e);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
        updateBackCallback();
        home.setScaleX(1f); home.setScaleY(1f); home.setAlpha(1f);
        if (e.isFullscreen()) Compat.immersive(this, false, !pal.dark);
        if (e.fresh && n.pages.size() == 1 && n.isEmpty()) app.store.deleteForever(n);
        app.store.flush();
        home.rebuildList(true);
    }

    private void closeVaultEditorNow(EditorScreen e) {
        if (e != editor) return;
        editor = null;
        vaultClosePending = false;
        e.release();
        stage.removeView(e);
        if (app.retainedVaultDraft != null && app.retainedVaultDraft.writer == vaultWriter) app.retainedVaultDraft = null;
        vaultWriter = null;
        if (vaultScreen != null) vaultScreen.refreshNotes();
        updateBackCallback();
    }

    private void showVaultSaveFailure(final EditorScreen e) {
        if (isFinishing() || e != editor) return;
        new android.app.AlertDialog.Builder(this)
                .setTitle("Vault note was not saved")
                .setMessage("Your edits are still open. Retry saving or keep editing; the Vault will stay unlocked.")
                .setNegativeButton("Keep editing", (dialog, which) -> dialog.dismiss())
                .setPositiveButton("Retry", (dialog, which) -> {
                    if (vaultClosePending) return;
                    vaultClosePending = true; e.setVaultClosePending(true);
                    e.saveNow(success -> {
                        vaultClosePending = false; e.setVaultClosePending(false);
                        if (success) closeVaultEditorNow(e); else showVaultSaveFailure(e);
                    });
                }).show();
    }

    private void showSettings(boolean animate) {
        if (settings != null) return;
        settings = new SettingsScreen(this, app, pal, this);
        stage.addView(settings, new FrameLayout.LayoutParams(-1, -1));
        settings.requestApplyInsets();
        updateBackCallback();
        if (!animate) return;
        settings.setTranslationX(Fx.dp(80));
        settings.setAlpha(0f);
        settings.animate().translationX(0).alpha(1f).setDuration(320).setInterpolator(Fx.EMPHASIZED).start();
    }

    @Override public void closeSettings() {
        final SettingsScreen s = settings;
        if (s == null) return;
        settings = null;
        updateBackCallback();
        s.animate().translationX(Fx.dp(80)).alpha(0f).setDuration(220).setInterpolator(Fx.STANDARD)
                .withEndAction(new Runnable() { @Override public void run() { stage.removeView(s); updateBackCallback(); } }).start();
    }

    @Override public void appearanceChanged() { recreate(); }
    @Override public void layoutChanged() { home.rebuildList(false); }
    @Override public void importNeon() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        startActivityForResult(i, REQ_IMPORT);
    }

    @Override public void setFullscreen(boolean on) { Compat.immersive(this, on, !pal.dark); }

    // ------------------------------------------------------------------ back
    @Override public void onBackPressed() {
        if (editor != null) {
            if (editor.handleBack()) return;
            closeEditor(editor);
            return;
        }
        if (vaultScreen != null) { vaultScreen.handleBack(); return; }
        if (settings != null) { closeSettings(); return; }
        if (home.pane() != null && home.pane().handleBack()) return;
        if (home.handleBack()) return;
        super.onBackPressed();
    }

    // ------------------------------------------------------------------ export / import
    @Override public void export(Model.Note n, int format) {
        pendingExport = n;
        pendingFormat = format;
        String name = n.title().replaceAll("[^\\p{L}\\p{N} ._-]", "").trim();
        if (name.isEmpty()) name = "Note";
        if (name.length() > 40) name = name.substring(0, 40).trim();
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType(Exporter.mime(format));
        i.putExtra(Intent.EXTRA_TITLE, name + Exporter.extension(format));
        startActivityForResult(i, REQ_EXPORT);
    }

    @Override protected void onActivityResult(int req, int res, final Intent data) {
        super.onActivityResult(req, res, data);
        if (req == Auth.REQ_CREDENTIAL) { Auth.onCredentialResult(res); return; }
        if (res != RESULT_OK || data == null || data.getData() == null) return;
        final Uri uri = data.getData();
        if (req == REQ_EXPORT && pendingExport != null) {
            if (editor != null) editor.saveNow();
            if (home.pane() != null) home.pane().saveNow();
            final Model.Note copy;
            try { copy = Model.Note.fromJson(pendingExport.toJson()); } catch (RuntimeException e) { toast("Could not export this note"); return; }
            final int f = pendingFormat;
            final int accent = pal.accent;
            new Thread(new Runnable() { @Override public void run() {
                try {
                    byte[] bytes = Exporter.build(copy, f, accent);
                    try (OutputStream out = getContentResolver().openOutputStream(uri, "wt")) { out.write(bytes); }
                    toast("Saved " + Exporter.extension(f).substring(1).toUpperCase() + " file");
                } catch (Exception e) { toast("Export failed"); }
            } }).start();
        } else if (req == REQ_IMPORT) importFrom(uri);
    }

    private void importFrom(final Uri uri) {
        new Thread(new Runnable() { @Override public void run() {
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                final Model.Note n = NeonFile.read(in);
                runOnUiThread(new Runnable() { @Override public void run() {
                    n.category = app.prefs.category();
                    app.store.importNote(n, null);
                    toast("Imported note");
                    if (settings != null) closeSettings();
                    home.rebuildList(false);
                } });
            } catch (Exception e) { toast("That file isn't a neon Notes note"); }
        } }).start();
    }

    private void toast(final String s) {
        runOnUiThread(new Runnable() { @Override public void run() { Toast.makeText(MainActivity.this, s, Toast.LENGTH_SHORT).show(); } });
    }
}
