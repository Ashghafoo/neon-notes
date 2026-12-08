package com.neon.notes;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.format.DateUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.neon.notes.core.Model;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/** Notes home: preview or card layout, categories, search, navigation drawer; adaptive for phones and tablets. */
final class HomeScreen extends FrameLayout implements Store.Listener {
    interface Host {
        void openNote(Model.Note n, RectF origin, boolean fresh);
        void openSettings();
        void openVault();
        void authenticate(String title, Runnable ok);
        boolean unlocked();
        boolean canLock();
        void backStateChanged();
        Activity activity();
        EditorScreen.Host editorHost();
    }

    static final int ALL = 0, LOCKED = 1, TRASH = 2;

    final Host host;
    final NeonApp app;
    final Palette pal;
    int mode = ALL;
    private String category;
    private String query = "";
    private final int widthDp;
    private final boolean rail, expanded, wideNav;
    private int insetL, insetT, insetR, insetB;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable rebuild = new Runnable() { @Override public void run() { rebuildList(true); refreshNav(); } };

    private final FrameLayout listPane;
    private final FrameLayout editorPane;
    private final ScrollView scroll;
    private final Masonry masonry;
    private final LinearLayout topRow;
    private final TextView title;
    private final Widgets.GlassButton burger;
    private final LinearLayout chips;
    private final HorizontalScrollView chipScroll;
    private final LinearLayout bottomRow;
    private final EditText searchField;
    private final Widgets.GlassButton compose;
    private final LinearLayout emptyState;
    private final TextView emptyText;
    private final TextView trashBanner;
    private final TextView undoBar;
    private NavPanel nav;
    private FrameLayout drawerLayer;
    private boolean drawerOpen;
    private EditorScreen paneEditor;
    private String paneNoteId;

    HomeScreen(Context c, NeonApp app, Palette pal, Host host) {
        super(c);
        this.app = app; this.pal = pal; this.host = host;
        setBackgroundColor(pal.bg);
        widthDp = c.getResources().getConfiguration().screenWidthDp;
        expanded = false;                 // no third (editor) pane: notes always open full screen
        wideNav = widthDp >= 840;
        rail = widthDp >= 600;
        category = app.prefs.category();
        if (!app.prefs.categories().contains(category)) category = app.prefs.categories().get(0);

        LinearLayout root = new LinearLayout(c);
        root.setOrientation(LinearLayout.HORIZONTAL);
        addView(root, new LayoutParams(-1, -1));
        if (rail) {
            nav = new NavPanel(c, this, !wideNav);
            root.addView(nav, new LinearLayout.LayoutParams(Fx.dpi(wideNav ? 280 : 88), -1));
        }
        listPane = new FrameLayout(c);
        root.addView(listPane, expanded ? new LinearLayout.LayoutParams(Fx.dpi(Math.min(440, Math.max(340, widthDp / 3))), -1) : new LinearLayout.LayoutParams(0, -1, 1f));
        editorPane = new FrameLayout(c);
        editorPane.setBackground(Widgets.round(pal.card, 0));
        if (expanded) {
            root.addView(editorPane, new LinearLayout.LayoutParams(0, -1, 1f));
            showPanePlaceholder();
        }

        scroll = new ScrollView(c);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setClipToPadding(false);
        masonry = new Masonry(c);
        scroll.addView(masonry, new ViewGroup.LayoutParams(-1, -2));
        listPane.addView(scroll, new LayoutParams(-1, -1));

        topRow = new LinearLayout(c);
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        burger = new Widgets.GlassButton(c, pal, Icons.MENU, 52).flat().desc("Menu");
        burger.setVisibility(rail ? GONE : VISIBLE);
        topRow.addView(burger);
        title = Widgets.text(c, "", 26, pal.text, Fx.semibold);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-2, -2);
        tl.leftMargin = Fx.dpi(rail ? 8 : 14);
        topRow.addView(title, tl);
        listPane.addView(topRow, new LayoutParams(-1, -2, Gravity.TOP));

        chipScroll = new HorizontalScrollView(c);
        chipScroll.setHorizontalScrollBarEnabled(false);
        chips = new LinearLayout(c);
        chips.setGravity(Gravity.CENTER_VERTICAL);
        chipScroll.addView(chips);
        listPane.addView(chipScroll, new LayoutParams(-1, Fx.dpi(64), Gravity.TOP));

        trashBanner = Widgets.text(c, "Notes in the Trash are deleted after 30 days.", 13.5f, pal.muted, Fx.medium);
        trashBanner.setGravity(Gravity.CENTER);
        trashBanner.setVisibility(GONE);
        listPane.addView(trashBanner, new LayoutParams(-1, -2, Gravity.TOP));

        emptyState = new LinearLayout(c);
        emptyState.setOrientation(LinearLayout.VERTICAL);
        emptyState.setGravity(Gravity.CENTER);
        emptyText = Widgets.text(c, "", 16, pal.muted, Fx.medium);
        emptyText.setGravity(Gravity.CENTER);
        emptyText.setLineSpacing(0, 1.2f);
        listPane.addView(emptyState, new LayoutParams(-1, -2, Gravity.CENTER));

        bottomRow = new LinearLayout(c);
        bottomRow.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout pill = new Widgets.FrostPill(c, pal, scroll, 34);
        searchField = new EditText(c);
        searchField.setBackground(null);
        searchField.setHint("search");
        searchField.setHintTextColor(pal.muted);
        searchField.setTextColor(pal.text);
        searchField.setTypeface(Fx.semibold);
        searchField.setTextSize(21);
        searchField.setGravity(Gravity.CENTER);
        searchField.setHintTextColor(Fx.alpha(pal.muted, 0.9f));
        searchField.setSingleLine(true);
        searchField.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        searchField.setPadding(Fx.dpi(56), 0, Fx.dpi(60), 0);
        pill.addView(searchField, new FrameLayout.LayoutParams(-1, Fx.dpi(68)));
        Widgets.GlassButton sicon = new Widgets.GlassButton(c, pal, Icons.SEARCH, 44).flat();
        sicon.setClickable(false);
        pill.addView(sicon, new FrameLayout.LayoutParams(Fx.dpi(44), Fx.dpi(44), Gravity.END | Gravity.CENTER_VERTICAL));
        ((FrameLayout.LayoutParams) sicon.getLayoutParams()).rightMargin = Fx.dpi(10);
        bottomRow.addView(pill, new LinearLayout.LayoutParams(0, Fx.dpi(68), 1f));
        compose = new Widgets.GlassButton(c, pal, Icons.COMPOSE, 68).desc("New note").frosted(scroll);
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(Fx.dpi(68), Fx.dpi(68));
        cl.leftMargin = Fx.dpi(10);
        bottomRow.addView(compose, cl);
        listPane.addView(bottomRow, new LayoutParams(-1, -2, Gravity.BOTTOM));

        undoBar = Widgets.text(c, "", 14.5f, pal.dark ? 0xFF111111 : 0xFFFFFFFF, Fx.medium);
        undoBar.setBackground(Widgets.round(pal.dark ? 0xFFEDEDED : 0xFF202124, 26));
        undoBar.setPadding(Fx.dpi(20), Fx.dpi(13), Fx.dpi(20), Fx.dpi(13));
        undoBar.setVisibility(GONE);
        undoBar.setElevation(Fx.dp(8));
        listPane.addView(undoBar, new LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));

        burger.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) { openDrawer(); } });
        compose.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) { if (mode == TRASH) emptyTrash(); else newNote(compose); } });
        searchField.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int d) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int d) { }
            @Override public void afterTextChanged(Editable e) { query = e.toString().trim(); rebuildList(false); host.backStateChanged(); }
        });
        setOnApplyWindowInsetsListener(new OnApplyWindowInsetsListener() {
            @Override public WindowInsets onApplyWindowInsets(View v, WindowInsets w) {
                int[] i = Compat.insets(w);
                setInsets(i[0], i[1], i[2], i[3]);
                return w;
            }
        });
        buildChips();
        updateMode();
        rebuildList(false);
    }

    void onShown() { app.store.addListener(this); rebuildList(false); refreshNav(); }
    void onHidden() { app.store.removeListener(this); }
    boolean isExpanded() { return expanded; }

    @Override public void onNotesChanged() { main.removeCallbacks(rebuild); main.postDelayed(rebuild, 350); }

    // ------------------------------------------------------------------ layout
    private void setInsets(int l, int t, int r, int b) {
        insetL = l; insetT = t; insetR = r; insetB = b;
        int side = Fx.dpi(rail ? 20 : 16);
        if (nav != null) nav.setPadding(l, t, 0, b);
        ((LayoutParams) topRow.getLayoutParams()).topMargin = t + Fx.dpi(10);
        topRow.setPadding((rail ? 0 : l) + side, 0, side, 0);
        if (!rail) { topRow.setPadding(l + side, 0, r + side, 0); }
        int topHeader = Fx.dpi(10 + 52 + 6);
        ((LayoutParams) chipScroll.getLayoutParams()).topMargin = t + topHeader;
        chipScroll.setPadding((rail ? 0 : l) + side, 0, side, 0);
        ((LayoutParams) trashBanner.getLayoutParams()).topMargin = t + topHeader + Fx.dpi(6);
        bottomRow.setPadding((rail ? 0 : l) + side, 0, (expanded ? 0 : r) + side, b + Fx.dpi(14));
        ((LayoutParams) undoBar.getLayoutParams()).bottomMargin = b + Fx.dpi(14 + 68 + 14);
        applyScrollPadding();
        requestLayoutAll();
    }

    private void requestLayoutAll() { listPane.requestLayout(); }

    private void applyScrollPadding() {
        int topPad = insetT + Fx.dpi(10 + 52 + 6) + (mode == ALL ? Fx.dpi(64 + 18) : Fx.dpi(mode == TRASH ? 40 : 8));
        boolean preview = app.prefs.layout() != Prefs.LAYOUT_CARDS;
        int side = Fx.dpi(rail ? 18 : (preview ? 36 : 12));
        scroll.setPadding((rail ? 0 : insetL) + side, topPad, (expanded ? 0 : insetR) + side, insetB + Fx.dpi(14 + 68 + 24));
    }

    // ------------------------------------------------------------------ mode & chips
    void setMode(final int m) {
        if (m == LOCKED && !host.unlocked()) {
            host.authenticate("Locked Notes", new Runnable() { @Override public void run() { applyMode(LOCKED); } });
            return;
        }
        applyMode(m);
    }

    private void applyMode(int m) {
        mode = m;
        if (m != LOCKED && !host.unlocked()) { }
        searchField.setText("");
        query = "";
        updateMode();
        rebuildList(false);
        refreshNav();
        host.backStateChanged();
    }

    private void updateMode() {
        title.setText(mode == ALL ? "" : mode == LOCKED ? "Locked Notes" : "Trash Bin");
        title.setVisibility(mode == ALL ? GONE : VISIBLE);
        chipScroll.setVisibility(mode == ALL ? VISIBLE : GONE);
        trashBanner.setVisibility(mode == TRASH ? VISIBLE : GONE);
        compose.setIcon(mode == TRASH ? Icons.TRASH : Icons.COMPOSE);
        compose.setContentDescription(mode == TRASH ? "Empty trash" : "New note");
        compose.setVisibility(mode == TRASH && app.store.countTrash() == 0 ? INVISIBLE : VISIBLE);
        applyScrollPadding();
    }

    private void buildChips() {
        chips.removeAllViews();
        final Context c = getContext();
        for (final String cat : app.prefs.categories()) {
            TextView t = Widgets.text(c, cat, 20, cat.equals(category) ? pal.onChipSel : pal.text, Fx.semibold);
            t.setPadding(Fx.dpi(26), Fx.dpi(13), Fx.dpi(26), Fx.dpi(13));
            GradientDrawable g = Widgets.round(cat.equals(category) ? pal.chipSel : pal.chip, 18);
            g.setStroke(Fx.dpi(1), pal.rimLo);
            t.setBackground(g);
            t.setClickable(true);
            Widgets.press(t);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.rightMargin = Fx.dpi(10);
            t.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) {
                category = cat; app.prefs.setCategory(cat); buildChips(); rebuildList(false); } });
            t.setOnLongClickListener(new OnLongClickListener() { @Override public boolean onLongClick(View v) { categoryMenu(cat); return true; } });
            chips.addView(t, lp);
        }
        TextView plus = Widgets.text(c, "+", 20, pal.text, Fx.semibold);
        plus.setGravity(Gravity.CENTER);
        plus.setPadding(Fx.dpi(20), Fx.dpi(13), Fx.dpi(20), Fx.dpi(13));
        GradientDrawable pg = Widgets.round(pal.chip, 18);
        pg.setStroke(Fx.dpi(1), pal.rimLo);
        plus.setBackground(pg);
        plus.setContentDescription("Add category");
        plus.setClickable(true);
        Widgets.press(plus);
        chips.addView(plus, new LinearLayout.LayoutParams(-2, -2));
        plus.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) {
            Sheets.input(c, pal, "New category", "Name", "", new Sheets.TextResult() { @Override public void onText(String s) {
                List<String> l = app.prefs.categories();
                if (!l.contains(s)) { l.add(s); app.prefs.setCategories(l); }
                category = s; app.prefs.setCategory(s); buildChips(); rebuildList(false);
            } }); } });
    }

    private void categoryMenu(final String cat) {
        if (app.prefs.categories().size() <= 1) return;
        Sheets.Sheet s = Sheets.sheet(getContext(), pal, cat);
        s.row(Icons.TRASH, "Delete category", "Its notes move to " + otherCategory(cat), new Runnable() { @Override public void run() {
            List<String> l = app.prefs.categories();
            String dest = otherCategory(cat);
            for (Model.Note n : app.store.all()) if (cat.equals(n.category)) { n.category = dest; app.store.changed(n); }
            l.remove(cat);
            app.prefs.setCategories(l);
            if (cat.equals(category)) { category = l.get(0); app.prefs.setCategory(category); }
            buildChips(); rebuildList(false);
        } }, true);
        s.show();
    }

    private String otherCategory(String cat) { for (String s : app.prefs.categories()) if (!s.equals(cat)) return s; return "Personal"; }

    // ------------------------------------------------------------------ list
    List<Model.Note> visibleNotes() {
        List<Model.Note> src;
        if (mode == TRASH) src = app.store.list(true, null, null);
        else if (mode == LOCKED) src = app.store.list(false, true, null);
        else src = app.store.list(false, null, category);
        if (query.isEmpty() || mode == LOCKED) return src;
        List<Model.Note> out = new ArrayList<>();
        String q = query.toLowerCase();
        for (Model.Note n : src) {
            if (n.locked) continue;
            StringBuilder b = new StringBuilder();
            for (Model.Page p : n.pages) { b.append(p.text.toLowerCase()).append('\n'); for (Model.MathResult r : p.results) b.append(r.text); }
            if (b.indexOf(q) >= 0) out.add(n);
        }
        return out;
    }

    void rebuildList(boolean keepScroll) {
        int sy = scroll.getScrollY();
        masonry.removeAllViews();
        boolean cards = app.prefs.layout() == Prefs.LAYOUT_CARDS;
        int cols = cards ? (widthDp >= 600 ? 2 : 1) : (widthDp >= 840 ? 4 : widthDp >= 600 ? 3 : 2);
        masonry.setColumns(cols, Fx.dpi(cards ? 12 : (rail ? 8 : 20)));
        applyScrollPadding();
        List<Model.Note> notes = visibleNotes();
        int i = 0;
        for (final Model.Note n : notes) {
            View v = cards ? new SwipeFrame(getContext(), this, n) : new NoteCard(getContext(), this, n, false);
            masonry.addView(v);
            if (!keepScroll && i < 14) {
                v.setAlpha(0f);
                v.setTranslationY(Fx.dp(24));
                v.animate().alpha(1f).translationY(0).setStartDelay(i * 22L).setDuration(360).setInterpolator(Fx.EMPHASIZED).start();
            }
            i++;
        }
        updateEmpty(notes.isEmpty());
        if (keepScroll) scroll.post(new Runnable() { @Override public void run() { scroll.scrollTo(0, sy); } });
        else scroll.scrollTo(0, 0);
    }

    private void updateEmpty(boolean empty) {
        emptyState.removeAllViews();
        emptyState.setVisibility(empty ? VISIBLE : GONE);
        if (!empty) return;
        final Context c = getContext();
        boolean searching = !query.isEmpty();
        if (mode == ALL && !searching && app.store.countAll() == 0) {
            emptyText.setText("No notes yet\nTap the new note button below to write your first note");
        } else if (searching) emptyText.setText("No notes match “" + query + "”");
        else if (mode == ALL) emptyText.setText("No notes in " + category + "\nTap the button to add one");
        else if (mode == LOCKED) emptyText.setText("No locked notes\nTouch and hold a note to lock it");
        else emptyText.setText("The Trash is empty");
        if (emptyText.getParent() != null) ((ViewGroup) emptyText.getParent()).removeView(emptyText);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.topMargin = Fx.dpi(20);
        emptyState.addView(emptyText, lp);
    }

    String dateLabel(long t) {
        if (DateUtils.isToday(t)) return android.text.format.DateFormat.getTimeFormat(getContext()).format(new Date(t));
        return new SimpleDateFormat("MMM d", Locale.getDefault()).format(new Date(t));
    }

    // ------------------------------------------------------------------ actions
    void newNote(View from) {
        Model.Note n = app.store.create(category);
        host.openNote(n, rectOf(from), true);
    }

    RectF rectOf(View v) {
        int[] loc = new int[2];
        v.getLocationInWindow(loc);
        return new RectF(loc[0], loc[1], loc[0] + v.getWidth(), loc[1] + v.getHeight());
    }

    /** Where a note's card currently sits in the window, or null when it is not on screen. */
    RectF cardRect(String id) { return findCard(this, id); }

    private RectF findCard(View v, String id) {
        if (v instanceof NoteCard) {
            NoteCard nc = (NoteCard) v;
            if (!nc.note.id.equals(id) || !nc.isShown() || nc.getWidth() == 0) return null;
            RectF r = rectOf(nc);
            return r.bottom < 0 || r.top > getHeight() ? null : r;
        }
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup g = (android.view.ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) { RectF r = findCard(g.getChildAt(i), id); if (r != null) return r; }
        }
        return null;
    }

    void openNote(final Model.Note n, final View from) {
        if (mode == TRASH) { trashMenu(n); return; }
        if (n.locked && !host.unlocked()) {
            host.authenticate("Unlock note", new Runnable() { @Override public void run() { dispatchOpen(n, from); } });
            return;
        }
        dispatchOpen(n, from);
    }

    private void dispatchOpen(Model.Note n, View from) {
        if (expanded) showInPane(n, false);
        else host.openNote(n, from == null ? new RectF(0, 0, getWidth(), getHeight()) : rectOf(from), false);
    }

    void noteMenu(final Model.Note n) {
        if (mode == TRASH) { trashMenu(n); return; }
        final Context c = getContext();
        Sheets.Sheet s = Sheets.sheet(c, pal, n.locked ? "Locked note" : (n.title().isEmpty() ? "Untitled note" : n.title()));
        s.row(Icons.STAR, n.favorite ? "Remove from favourites" : "Add to favourites", null, new Runnable() { @Override public void run() { n.favorite = !n.favorite; app.store.changed(n); } }, false);
        if (n.locked) {
            s.row(Icons.UNLOCK, "Remove lock", null, new Runnable() { @Override public void run() {
                if (host.unlocked()) { n.locked = false; app.store.changed(n); }
                else host.authenticate("Unlock note", new Runnable() { @Override public void run() { n.locked = false; app.store.changed(n); } });
            } }, false);
        } else {
            s.row(Icons.LOCK, "Lock note", "Protected with fingerprint, face or screen lock", new Runnable() { @Override public void run() {
                if (!host.canLock()) { Sheets.message(c, pal, "Set up a screen lock", "Locked Notes use your fingerprint, face or screen lock. Set a screen lock in Android settings first."); return; }
                n.locked = true; app.store.changed(n);
            } }, false);
        }
        s.row(Icons.TRASH, "Move to Trash", null, new Runnable() { @Override public void run() { trashWithUndo(n); } }, true);
        s.show();
    }

    private void trashMenu(final Model.Note n) {
        final Context c = getContext();
        Sheets.Sheet s = Sheets.sheet(c, pal, n.title().isEmpty() ? "Untitled note" : n.title());
        s.row(Icons.RESTORE, "Restore", null, new Runnable() { @Override public void run() { app.store.restore(n); } }, false);
        s.row(Icons.TRASH, "Delete permanently", "This cannot be undone", new Runnable() { @Override public void run() {
            Sheets.confirm(c, pal, "Delete permanently?", "This note will be erased and cannot be recovered.", "Delete", true, new Runnable() { @Override public void run() { app.store.deleteForever(n); } });
        } }, true);
        s.show();
    }

    void emptyTrash() {
        Sheets.confirm(getContext(), pal, "Empty the Trash?", "All " + app.store.countTrash() + " notes will be erased and cannot be recovered.", "Empty Trash", true, new Runnable() { @Override public void run() {
            for (Model.Note n : app.store.list(true, null, null)) app.store.deleteForever(n); } });
    }

    void trashWithUndo(final Model.Note n) {
        if (paneNoteId != null && paneNoteId.equals(n.id)) closePane();
        app.store.trash(n);
        showUndo("Moved to Trash", new Runnable() { @Override public void run() { app.store.restore(n); } });
    }

    private final Runnable hideUndo = new Runnable() { @Override public void run() { undoBar.animate().alpha(0f).translationY(Fx.dp(20)).setDuration(220).withEndAction(new Runnable() { @Override public void run() { undoBar.setVisibility(GONE); } }).start(); } };

    void showUndo(String msg, final Runnable undo) {
        SpannableHelper.set(undoBar, msg + "      Undo", "Undo", pal.dark ? 0xFF00695C : pal.accent);
        undoBar.setClickable(true);
        undoBar.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) { undo.run(); main.removeCallbacks(hideUndo); hideUndo.run(); } });
        undoBar.setVisibility(VISIBLE);
        undoBar.setAlpha(0f);
        undoBar.setTranslationY(Fx.dp(20));
        undoBar.animate().alpha(1f).translationY(0).setDuration(300).setInterpolator(Fx.EMPHASIZED).start();
        main.removeCallbacks(hideUndo);
        main.postDelayed(hideUndo, 4500);
    }

    // ------------------------------------------------------------------ tablet pane
    private void showPanePlaceholder() {
        editorPane.removeAllViews();
        LinearLayout l = new LinearLayout(getContext());
        l.setOrientation(LinearLayout.VERTICAL);
        l.setGravity(Gravity.CENTER);
        Widgets.GlassButton g = new Widgets.GlassButton(getContext(), pal, Icons.NOTES, 84);
        g.setClickable(false);
        l.addView(g);
        TextView t = Widgets.text(getContext(), "Select a note or create a new one", 17, pal.muted, Fx.medium);
        t.setPadding(0, Fx.dpi(18), 0, 0);
        l.addView(t);
        editorPane.addView(l, new LayoutParams(-1, -1));
    }

    void showInPane(Model.Note n, boolean fresh) {
        if (!expanded) return;
        if (paneEditor != null) closePane();
        paneNoteId = n.id;
        final EditorScreen.Host eh = host.editorHost();
        paneEditor = new EditorScreen(getContext(), app, pal, n, fresh, new EditorScreen.Host() {
            @Override public void closeEditor(EditorScreen s) { closePane(); }
            @Override public void setFullscreen(boolean on) { eh.setFullscreen(on); }
            @Override public void export(Model.Note note, int f) { eh.export(note, f); }
            @Override public Activity activity() { return eh.activity(); }
        });
        paneEditor.embedded = true;
        editorPane.removeAllViews();
        editorPane.addView(paneEditor, new LayoutParams(-1, -1));
        paneEditor.setAlpha(0f);
        paneEditor.animate().alpha(1f).setDuration(260).start();
        rebuildList(true);
    }

    void closePane() {
        if (paneEditor == null) return;
        EditorScreen e = paneEditor;
        paneEditor = null;
        String id = paneNoteId;
        paneNoteId = null;
        e.saveNow();
        e.release();
        Model.Note n = e.note;
        if (e.fresh && n.pages.size() == 1 && n.isEmpty()) app.store.deleteForever(n);
        editorPane.removeAllViews();
        showPanePlaceholder();
        rebuildList(true);
    }

    EditorScreen pane() { return paneEditor; }
    String paneNoteId() { return paneNoteId; }

    // ------------------------------------------------------------------ drawer / nav
    void refreshNav() { if (nav != null) nav.refresh(); }

    void openDrawer() {
        if (rail || drawerOpen) return;
        drawerOpen = true;
        final Context c = getContext();
        drawerLayer = new FrameLayout(c);
        final View scrim = new View(c);
        scrim.setBackgroundColor(pal.scrim);
        scrim.setAlpha(0f);
        drawerLayer.addView(scrim, new LayoutParams(-1, -1));
        final NavPanel panel = new NavPanel(c, this, false);
        panel.setPadding(insetL, insetT, 0, insetB);
        panel.frostFrom(getChildAt(0));
        final int w = Math.min(Fx.dpi(320), (int) (getWidth() * 0.84f));
        LayoutParams pl = new LayoutParams(w, -1);
        drawerLayer.addView(panel, pl);
        panel.setTranslationX(-w);
        panel.setElevation(Fx.dp(16));
        scrim.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) { closeDrawer(); } });
        addView(drawerLayer, new LayoutParams(-1, -1));
        panel.refresh();
        final View p = panel;
        Fx.animate(0f, 1f, 380, Fx.EMPHASIZED, new Fx.Frame() { @Override public void apply(float t) { scrim.setAlpha(t); p.setTranslationX(-w * (1 - t)); p.invalidate(); } }, null);
        drawerLayer.setTag(panel);
        host.backStateChanged();
    }

    /** Progress 0..1 while the user drags back; 1 = fully open. */
    void setDrawerProgress(float open) {
        if (drawerLayer == null) return;
        View scrim = drawerLayer.getChildAt(0), panel = drawerLayer.getChildAt(1);
        scrim.setAlpha(open);
        panel.setTranslationX(-panel.getWidth() * (1 - open));
        panel.invalidate();
    }

    void closeDrawer() {
        if (!drawerOpen) return;
        drawerOpen = false;
        final FrameLayout layer = drawerLayer;
        drawerLayer = null;
        final View scrim = layer.getChildAt(0), panel = layer.getChildAt(1);
        final float s0 = scrim.getAlpha();
        final float t0 = panel.getTranslationX();
        Fx.animate(0f, 1f, 260, Fx.STANDARD, new Fx.Frame() { @Override public void apply(float t) { scrim.setAlpha(s0 * (1 - t)); panel.setTranslationX(t0 + (-panel.getWidth() - t0) * t); panel.invalidate(); } },
                new Runnable() { @Override public void run() { removeView(layer); } });
        host.backStateChanged();
    }

    boolean drawerOpen() { return drawerOpen; }

    boolean canConsumeBack() { return drawerOpen || mode != ALL || !query.isEmpty(); }

    boolean handleBack() {
        if (drawerOpen) { closeDrawer(); return true; }
        if (!query.isEmpty()) { searchField.setText(""); Compat.hideKeyboard(searchField); return true; }
        if (mode != ALL) { applyMode(ALL); return true; }
        return false;
    }

    // ------------------------------------------------------------------ nav panel
    static final class NavPanel extends LinearLayout {
        private final HomeScreen home;
        private final boolean compact;
        private final LinearLayout items;
        private Widgets.Frost frost;
        private View frostSrc;
        private final Paint fp = new Paint(Paint.ANTI_ALIAS_FLAG);

        /** Turns the panel into live liquid glass that blurs whatever is behind it (used by the slide-in drawer only). */
        void frostFrom(View src) {
            frostSrc = src;
            frost = new Widgets.Frost();
            setBackground(null);
            setWillNotDraw(false);
        }

        @Override protected void onDraw(Canvas c) {
            if (frost == null) { super.onDraw(c); return; }
            float w = getWidth(), h = getHeight();
            RectF r = new RectF(0, 0, w, h);
            Widgets.glassFill(c, fp, frost, this, frostSrc, r, 0f, home.pal);
            fp.setStyle(Paint.Style.STROKE);
            fp.setStrokeWidth(Fx.dp(1.4f));
            fp.setShader(new android.graphics.LinearGradient(0, 0, 0, h, home.pal.rimHi, home.pal.rimLo, android.graphics.Shader.TileMode.CLAMP));
            c.drawLine(w - Fx.dp(0.7f), 0, w - Fx.dp(0.7f), h, fp);
            fp.setShader(null);
        }

        NavPanel(Context c, HomeScreen home, boolean compact) {
            super(c);
            this.home = home; this.compact = compact;
            setOrientation(VERTICAL);
            setBackgroundColor(compact || home.wideNav ? home.pal.bg : home.pal.sheet);
            if (!compact) {
                TextView t = Widgets.text(c, "neon Notes", 24, home.pal.text, Fx.semibold);
                t.setPadding(Fx.dpi(24), Fx.dpi(28), Fx.dpi(24), Fx.dpi(20));
                addView(t);
            } else addView(Widgets.space(c, 24));
            items = new LinearLayout(c);
            items.setOrientation(VERTICAL);
            addView(items, new LayoutParams(-1, -2));
            refresh();
        }

        void refresh() {
            items.removeAllViews();
            add(Icons.NOTES, "All Notes", home.app.store.countAll(), HomeScreen.ALL, false);
            addVault();
            add(Icons.LOCK, "Locked Notes", home.app.store.countLocked(), HomeScreen.LOCKED, false);
            add(Icons.TRASH, "Trash Bin", home.app.store.countTrash(), HomeScreen.TRASH, false);
            View d = new View(getContext());
            d.setBackgroundColor(home.pal.divider);
            LayoutParams dl = new LayoutParams(-1, Fx.dpi(1));
            dl.setMargins(Fx.dpi(20), Fx.dpi(10), Fx.dpi(20), Fx.dpi(10));
            items.addView(d, dl);
            add(Icons.SETTINGS, "Settings", -1, -1, true);
        }

        private void addVault() {
            final Context c = getContext();
            final Palette pal = home.pal;
            final boolean unlocked = home.app.vaultSession != null && home.app.vaultSession.isUnlocked();
            LinearLayout r = new LinearLayout(c);
            r.setOrientation(compact ? VERTICAL : HORIZONTAL);
            r.setGravity(compact ? Gravity.CENTER : Gravity.CENTER_VERTICAL);
            r.setBackground(Widgets.round(0x00000000, 28));
            r.setPadding(Fx.dpi(compact ? 4 : 18), Fx.dpi(compact ? 10 : 6), Fx.dpi(compact ? 4 : 18), Fx.dpi(compact ? 10 : 6));
            Widgets.GlassButton g = new Widgets.GlassButton(c, pal, unlocked ? Icons.UNLOCK : Icons.LOCK, 44).flat();
            g.setClickable(false); g.setActive(unlocked); r.addView(g);
            if (compact) r.addView(Widgets.text(c, "Vault", 11, pal.muted, Fx.medium));
            else {
                TextView label = Widgets.text(c, "Vault", 18, pal.text, Fx.medium);
                LayoutParams lp = new LayoutParams(0, -2, 1f); lp.leftMargin = Fx.dpi(8); r.addView(label, lp);
                r.addView(Widgets.text(c, unlocked ? "Unlocked" : "Locked", 12, unlocked ? pal.accent : pal.muted, Fx.medium));
            }
            LayoutParams lp = new LayoutParams(-1, -2);
            lp.setMargins(Fx.dpi(compact ? 8 : 12), Fx.dpi(2), Fx.dpi(compact ? 8 : 12), Fx.dpi(2));
            r.setClickable(true); Widgets.press(r);
            r.setOnClickListener(v -> { home.closeDrawer(); home.host.openVault(); });
            items.addView(r, lp);
        }

        private void add(int icon, String label, int count, final int mode, final boolean settings) {
            final Context c = getContext();
            final Palette pal = home.pal;
            LinearLayout r = new LinearLayout(c);
            r.setOrientation(compact ? VERTICAL : HORIZONTAL);
            r.setGravity(compact ? Gravity.CENTER : Gravity.CENTER_VERTICAL);
            boolean sel = !settings && home.mode == mode;
            r.setBackground(Widgets.round(sel ? pal.chipSel : 0x00000000, 28));
            r.setPadding(Fx.dpi(compact ? 4 : 18), Fx.dpi(compact ? 10 : 6), Fx.dpi(compact ? 4 : 18), Fx.dpi(compact ? 10 : 6));
            Widgets.GlassButton g = new Widgets.GlassButton(c, pal, icon, 44).flat();
            g.setClickable(false);
            g.setActive(false);
            r.addView(g);
            if (compact) {
                TextView t = Widgets.text(c, count >= 0 ? label.split(" ")[0] : label, 11, sel ? pal.onChipSel : pal.muted, Fx.medium);
                r.addView(t);
                if (count > 0) { TextView n = Widgets.text(c, String.valueOf(count), 11, pal.accent, Fx.semibold); r.addView(n); }
            } else {
                TextView t = Widgets.text(c, label, 18, sel ? pal.onChipSel : pal.text, Fx.medium);
                LayoutParams tl = new LayoutParams(0, -2, 1f);
                tl.leftMargin = Fx.dpi(8);
                r.addView(t, tl);
                if (count >= 0) r.addView(Widgets.text(c, String.valueOf(count), 16, sel ? pal.onChipSel : pal.muted, Fx.semibold));
            }
            LayoutParams lp = new LayoutParams(-1, -2);
            lp.setMargins(Fx.dpi(compact ? 8 : 12), Fx.dpi(2), Fx.dpi(compact ? 8 : 12), Fx.dpi(2));
            r.setClickable(true);
            Widgets.press(r);
            r.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) {
                if (settings) { home.closeDrawer(); home.host.openSettings(); }
                else { home.closeDrawer(); home.setMode(mode); }
            } });
            items.addView(r, lp);
        }
    }

    // ------------------------------------------------------------------ note card
    static final class NoteCard extends View {
        private final HomeScreen home;
        final Model.Note note;
        private final boolean cardStyle;
        private StaticLayout title, body;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG), bp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        private float press;
        private final boolean thumb;

        NoteCard(Context c, final HomeScreen home, final Model.Note n, boolean cardStyle) {
            super(c);
            this.home = home; this.note = n; this.cardStyle = cardStyle;
            boolean hasText = !n.preview(1).isEmpty();
            thumb = !hasText && !n.locked && n.pages.get(0).strokes.size() > 0;
            setClickable(true);
            setLongClickable(true);
            setOnClickListener(new OnClickListener() { @Override public void onClick(View v) { home.openNote(n, NoteCard.this); } });
            setOnLongClickListener(new OnLongClickListener() { @Override public boolean onLongClick(View v) { home.noteMenu(n); return true; } });
            Widgets.press(this);
        }

        @Override protected void onMeasure(int ws, int hs) {
            int w = MeasureSpec.getSize(ws);
            float pad = Fx.dp(cardStyle ? 20 : 22);
            boolean phonePreview = !cardStyle && !home.rail;
            float padX = phonePreview ? Fx.dp(16) : pad, padY = phonePreview ? Fx.dp(24) : pad;
            int tw = (int) (w - 2 * padX);
            Palette pal = home.pal;
            bp.setTypeface(cardStyle ? Fx.regular : Fx.medium);
            bp.setTextSize(Fx.dp(cardStyle ? 14.5f : 17f));
            bp.setColor(cardStyle ? pal.muted : pal.text);
            tp.setTypeface(Fx.semibold);
            tp.setTextSize(Fx.dp(18.5f));
            tp.setColor(pal.text);
            float h;
            if (note.locked) {
                title = null; body = null;
                h = Fx.dp(cardStyle ? 96 : 120);
            } else if (cardStyle) {
                String t = note.title();
                String full = note.preview(4);
                String rest = full.contains("\n") ? full.substring(full.indexOf('\n') + 1) : "";
                title = StaticLayout.Builder.obtain(t.isEmpty() ? "Untitled note" : t, 0, (t.isEmpty() ? "Untitled note" : t).length(), tp, tw).setMaxLines(1).setEllipsize(TextUtils.TruncateAt.END).build();
                body = rest.isEmpty() ? null : StaticLayout.Builder.obtain(rest, 0, rest.length(), bp, tw).setMaxLines(2).setEllipsize(TextUtils.TruncateAt.END).build();
                h = pad + title.getHeight() + (body == null ? 0 : Fx.dp(6) + body.getHeight()) + Fx.dp(14) + Fx.dp(22) + pad * 0.8f;
            } else {
                String t = note.preview(8);
                if (t.isEmpty()) t = thumb ? "" : "Empty note";
                body = t.isEmpty() ? null : StaticLayout.Builder.obtain(t, 0, t.length(), bp, tw).setMaxLines(7).setEllipsize(TextUtils.TruncateAt.END).setLineSpacing(0, 1.05f).build();
                h = (body == null ? Fx.dp(130) : body.getHeight()) + 2 * padY;
                h = Math.max(h, Fx.dp(112));
            }
            setMeasuredDimension(w, (int) h);
        }

        @Override protected void onDraw(Canvas c) {
            Palette pal = home.pal;
            float w = getWidth(), h = getHeight();
            float r = Fx.dp(cardStyle ? 28 : (home.rail ? 34 : 42));
            RectF rect = new RectF(0.5f, 0.5f, w - 0.5f, h - 0.5f);
            p.setStyle(Paint.Style.FILL);
            p.setShader(new android.graphics.LinearGradient(0, 0, 0, h, pal.cardHi, pal.card, android.graphics.Shader.TileMode.CLAMP));
            c.drawRoundRect(rect, r, r, p);
            p.setShader(null);
            boolean selected = home.paneNoteId != null && home.paneNoteId.equals(note.id);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Fx.dp(selected ? 2.2f : 1f));
            p.setColor(selected ? pal.accent : pal.rimLo);
            c.drawRoundRect(rect, r, r, p);
            float pad = Fx.dp(cardStyle ? 20 : 22);
            if (note.locked) {
                Icons.draw(c, Icons.LOCK, cardStyle ? pad + Fx.dp(18) : w / 2, cardStyle ? h / 2 : h / 2 - Fx.dp(10), Fx.dp(cardStyle ? 34 : 38), pal.iconHi, pal.iconLo, false);
                p.setStyle(Paint.Style.FILL);
                p.setColor(pal.muted); p.setTypeface(Fx.medium); p.setTextSize(Fx.dp(15));
                p.setTextAlign(cardStyle ? Paint.Align.LEFT : Paint.Align.CENTER);
                c.drawText("Locked note", cardStyle ? pad + Fx.dp(52) : w / 2, cardStyle ? h / 2 + Fx.dp(5) : h / 2 + Fx.dp(36), p);
                p.setTextAlign(Paint.Align.LEFT);
                return;
            }
            if (cardStyle) {
                c.save();
                c.translate(pad, pad);
                title.draw(c);
                float y = title.getHeight();
                if (body != null) { c.translate(0, y + Fx.dp(6)); body.draw(c); y = body.getHeight(); }
                c.restore();
                float by = h - pad * 0.8f - Fx.dp(6);
                p.setStyle(Paint.Style.FILL);
                p.setColor(pal.muted); p.setTypeface(Fx.medium); p.setTextSize(Fx.dp(13));
                String meta = home.dateLabel(note.modified) + (note.pages.size() > 1 ? "  ·  " + note.pages.size() + " pages" : "") + "  ·  " + note.category;
                c.drawText(meta, pad, by + Fx.dp(8), p);
                if (note.favorite) Icons.draw(c, Icons.STAR, w - pad - Fx.dp(10), pad + Fx.dp(10), Fx.dp(22), pal.accent, pal.accent, true);
            } else {
                boolean phonePreview = !home.rail;
                float padX = phonePreview ? Fx.dp(16) : pad, padY = phonePreview ? Fx.dp(24) : pad;
                if (body != null) { c.save(); c.translate(padX, (h - body.getHeight()) / 2f); body.draw(c); c.restore(); }
                else if (thumb) drawThumb(c, padX, padY, w - 2 * padX, h - 2 * padY);
                if (note.favorite) Icons.draw(c, Icons.STAR, w - Fx.dp(22), Fx.dp(24), Fx.dp(18), pal.accent, pal.accent, true);
            }
        }

        private void drawThumb(Canvas c, float x, float y, float w, float h) {
            Model.Page pg = note.pages.get(0);
            int bg = PageRenderer.pageColor(note, home.pal.dark), ink = PageRenderer.inkFor(bg);
            float s = w / Model.PAGE_W;
            c.save();
            c.clipRect(x, y, x + w, y + h);
            c.translate(x, y);
            c.scale(s, s);
            float[] bb = {Float.MAX_VALUE, Float.MAX_VALUE};
            for (Model.Stroke st : pg.strokes) { float[] b = st.bounds(); bb[0] = Math.min(bb[0], b[0]); bb[1] = Math.min(bb[1], b[1]); }
            c.translate(-Math.max(0, bb[0] - 20), -Math.max(0, bb[1] - 20));
            Paint sp = new Paint(Paint.ANTI_ALIAS_FLAG);
            sp.setStyle(Paint.Style.STROKE);
            for (Model.Stroke st : pg.strokes) PageRenderer.drawStroke(c, st, home.pal.text, sp);
            PageRenderer.results(c, pg, home.pal.accent);
            c.restore();
        }
    }

    // ------------------------------------------------------------------ swipe to delete (card layout)
    static final class SwipeFrame extends FrameLayout {
        private final HomeScreen home;
        private final Model.Note note;
        private final NoteCard card;
        private final View bg;
        private float downX, downY, dx;
        private boolean dragging;
        private final int slop;
        private VelocityTracker vt;

        SwipeFrame(Context c, HomeScreen home, Model.Note n) {
            super(c);
            this.home = home; this.note = n;
            slop = ViewConfiguration.get(c).getScaledTouchSlop();
            bg = new View(c) {
                private final Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
                @Override protected void onDraw(Canvas cv) {
                    boolean dark = SwipeFrame.this.home.pal.dark;
                    float w = getWidth(), h = getHeight();
                    // the card slides left; the Delete tile fills the space it uncovers, with a small gap (as in neon Clock)
                    float left = w + dx + Fx.dp(8);
                    float tw = w - left;
                    if (tw < Fx.dp(6)) return;
                    float armed = Fx.smooth(-dx / w, 0.30f, 0.38f);
                    tp.setStyle(Paint.Style.FILL);
                    tp.setColor(Fx.mix(dark ? 0xFF33120F : 0xFFF1C9C6, dark ? 0xFFB3261E : 0xFFC62828, armed));
                    float r = Math.min(Fx.dp(28), Math.min(tw, h) / 2f);
                    cv.drawRoundRect(left, 0, w, h, r, r, tp);
                    float fade = Fx.clamp((tw - Fx.dp(48)) / Fx.dp(40), 0f, 1f);
                    if (fade > 0f) {
                        tp.setColor(Fx.alpha(Fx.mix(dark ? 0xFFFFFFFF : 0xFF7A1C16, 0xFFFFFFFF, armed), fade));
                        tp.setTypeface(Fx.semibold);
                        tp.setTextSize(Fx.dp(17f));
                        tp.setTextAlign(Paint.Align.CENTER);
                        cv.drawText("Delete", left + tw / 2f, h / 2f + Fx.dp(6f), tp);
                    }
                }
            };
            bg.setAlpha(0f);
            addView(bg, new LayoutParams(-1, -1));
            card = new NoteCard(c, home, n, true);
            addView(card, new LayoutParams(-1, -2));
        }

        @Override protected void onMeasure(int ws, int hs) {
            super.onMeasure(ws, hs);
            bg.measure(MeasureSpec.makeMeasureSpec(getMeasuredWidth(), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(card.getMeasuredHeight(), MeasureSpec.EXACTLY));
        }

        @Override public boolean onInterceptTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: downX = e.getX(); downY = e.getY(); dragging = false; dx = 0; break;
                case MotionEvent.ACTION_MOVE: {
                    float mx = e.getX() - downX, my = e.getY() - downY;
                    if (!dragging && Math.abs(mx) > slop && Math.abs(mx) > Math.abs(my) * 1.6f && mx < 0) {
                        dragging = true;
                        card.setPressed(false);
                        getParent().requestDisallowInterceptTouchEvent(true);
                        vt = VelocityTracker.obtain();
                        return true;
                    }
                    break;
                }
                default: break;
            }
            return dragging;
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (!dragging) return false;
            if (vt != null) vt.addMovement(e);
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_MOVE:
                    dx = Math.min(0, e.getX() - downX);
                    card.setTranslationX(dx);
                    bg.setAlpha(1f);
                    bg.invalidate();
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    float vx = 0;
                    if (vt != null) { vt.computeCurrentVelocity(1000); vx = vt.getXVelocity(); vt.recycle(); vt = null; }
                    boolean delete = e.getActionMasked() == MotionEvent.ACTION_UP && (dx < -getWidth() * 0.38f || vx < -1800);
                    dragging = false;
                    if (delete) {
                        card.animate().translationX(-getWidth()).alpha(0f).setDuration(220).setInterpolator(Fx.STANDARD).withEndAction(new Runnable() {
                            @Override public void run() { home.trashWithUndo(note); } }).start();
                    } else {
                        Fx.animate(dx, 0f, 420, Fx.SPRING, new Fx.Frame() { @Override public void apply(float v) { dx = v; card.setTranslationX(v); bg.invalidate(); if (v > -2) bg.setAlpha(0f); } }, null);
                    }
                    return true;
                }
                default: return true;
            }
        }
    }

    // ------------------------------------------------------------------ masonry
    static final class Masonry extends ViewGroup {
        private int cols = 2, gap;
        Masonry(Context c) { super(c); }
        void setColumns(int c, int gap) { cols = c; this.gap = gap; requestLayout(); }

        @Override protected void onMeasure(int ws, int hs) {
            int w = MeasureSpec.getSize(ws);
            int cw = (w - getPaddingLeft() - getPaddingRight() - (cols - 1) * gap) / cols;
            int[] h = new int[cols];
            for (int i = 0; i < getChildCount(); i++) {
                View v = getChildAt(i);
                v.measure(MeasureSpec.makeMeasureSpec(cw, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
                int k = 0;
                for (int j = 1; j < cols; j++) if (h[j] < h[k]) k = j;
                h[k] += v.getMeasuredHeight() + gap;
            }
            int max = 0;
            for (int x : h) max = Math.max(max, x);
            setMeasuredDimension(w, max + getPaddingTop() + getPaddingBottom());
        }

        @Override protected void onLayout(boolean ch, int l, int t, int r, int b) {
            int cw = (r - l - getPaddingLeft() - getPaddingRight() - (cols - 1) * gap) / cols;
            int[] h = new int[cols];
            for (int i = 0; i < getChildCount(); i++) {
                View v = getChildAt(i);
                int k = 0;
                for (int j = 1; j < cols; j++) if (h[j] < h[k]) k = j;
                int x = getPaddingLeft() + k * (cw + gap), y = getPaddingTop() + h[k];
                v.layout(x, y, x + v.getMeasuredWidth(), y + v.getMeasuredHeight());
                h[k] += v.getMeasuredHeight() + gap;
            }
        }
    }

    /** Small helper: colour one word of a TextView. */
    static final class SpannableHelper {
        static void set(TextView t, String full, String word, int color) {
            android.text.SpannableString s = new android.text.SpannableString(full);
            int i = full.lastIndexOf(word);
            if (i >= 0) {
                s.setSpan(new android.text.style.ForegroundColorSpan(color), i, i + word.length(), 0);
                s.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD), i, i + word.length(), 0);
            }
            t.setText(s);
        }
    }
}
