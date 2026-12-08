package com.neon.notes;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.view.KeyEvent;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.neon.notes.core.Model;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** The notebook workspace: pages with text, ink and always-on math, plus the command bar and pen tools. */
final class EditorScreen extends FrameLayout implements DrawingView.Host, EditorText.Listener {
    interface SaveCallback { void complete(boolean success); }
    interface SaveHandler {
        void save(Model.Note note, SaveCallback callback);
        void flush(SaveCallback callback);
        void release();
    }

    interface Host {
        void closeEditor(EditorScreen s);
        void setFullscreen(boolean on);
        void export(Model.Note n, int format);
        Activity activity();
    }

    // ---- history
    abstract static class Cmd { abstract void undo(); abstract void redo(); }

    final Host host;
    final NeonApp app;
    final Palette pal;
    final Model.Note note;
    final boolean fresh;
    private final SaveHandler saveHandler;
    final DrawingView.Tool drawTool = new DrawingView.Tool();
    final List<PageView> pages = new ArrayList<>();
    final Handler main = new Handler(Looper.getMainLooper());

    private final ArrayList<Cmd> undo = new ArrayList<>(), redo = new ArrayList<>();
    private final Map<String, EditorText.Snap> lastSnap = new HashMap<>();
    private final Runnable commitRun = new Runnable() { @Override public void run() { commitAll(); } };
    private final Runnable vaultSaveRun = new Runnable() { @Override public void run() { saveNow(); } };

    final ScrollView vs;
    private SnapHScroll hs;
    private final LinearLayout pagesBox;
    private final LinearLayout topBar;
    private final EditText titleField;
    private final FrameLayout cmdBar;
    private final PenPanel penPanel;
    private final Widgets.EliteButton elite;
    private final Widgets.GlassButton back, book, addPage, menu, fav, lock, save, exitFull, undoBtn, redoBtn, boldBtn, italicBtn, underBtn, strikeBtn, bulletBtn, alignBtn, penBtn;
    private final TextView pageIndicator;
    private TextView vaultSaveStatus;
    private final LinearLayout searchBar;
    private EditText searchField;
    private TextView searchCount;
    private final List<int[]> matches = new ArrayList<>();
    private int matchIdx = -1;
    int insetL, insetT, insetR, insetB;
    boolean embedded;
    private boolean dirty, fullscreen, built;
    private int builtWidth = -1;
    private EditorText activeEditor;

    EditorScreen(Context c, NeonApp app, Palette pal, Model.Note note, boolean fresh, Host host) {
        this(c, app, pal, note, fresh, host, null);
    }

    EditorScreen(Context c, NeonApp app, Palette pal, Model.Note note, boolean fresh, Host host, SaveHandler saveHandler) {
        super(c);
        this.app = app; this.pal = pal; this.note = note; this.fresh = fresh; this.host = host; this.saveHandler = saveHandler;
        setBackgroundColor(pal.bg);
        drawTool.tool = app.prefs.penTool(); drawTool.color = app.prefs.penColor(); drawTool.size = app.prefs.penSize();
        if (drawTool.tool == Model.TOOL_ERASER) drawTool.tool = Model.TOOL_PEN;

        vs = new ScrollView(c);
        vs.setFillViewport(true);
        vs.setVerticalScrollBarEnabled(false);
        vs.setClipToPadding(false);
        vs.setOverScrollMode(OVER_SCROLL_NEVER);
        pagesBox = new LinearLayout(c);
        addView(vs, new LayoutParams(-1, -1));

        // top bar
        topBar = new LinearLayout(c);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        back = new Widgets.GlassButton(c, pal, Icons.BACK, 48).desc("Back");
        book = new Widgets.GlassButton(c, pal, Icons.BOOK, 48).desc("Notebook style");
        addPage = new Widgets.GlassButton(c, pal, Icons.ADD_PAGE, 48).desc("Add page");
        menu = new Widgets.GlassButton(c, pal, Icons.MENU, 48).desc("Menu");
        topBar.addView(back);
        titleField = new EditText(c);
        titleField.setBackground(null);
        titleField.setHint("Title");
        titleField.setHintTextColor(Fx.alpha(pal.text, 0.38f));
        titleField.setTextColor(pal.text);
        titleField.setTypeface(Fx.semibold);
        titleField.setTextSize(19);
        titleField.setSingleLine(true);
        titleField.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titleField.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        titleField.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        titleField.setPadding(Fx.dpi(10), 0, Fx.dpi(8), 0);
        titleField.setText(note.name == null ? "" : note.name);
        LinearLayout.LayoutParams tfl = new LinearLayout.LayoutParams(0, Fx.dpi(48), 1f);
        topBar.addView(titleField, tfl);
        if (saveHandler != null) {
            vaultSaveStatus = Widgets.text(c, "Saved", 11.5f, pal.muted, Fx.medium);
            vaultSaveStatus.setContentDescription("Vault save status");
            topBar.addView(vaultSaveStatus);
        }
        topBar.addView(book);
        topBar.addView(gap(c, 10));
        topBar.addView(addPage);
        topBar.addView(gap(c, 10));
        topBar.addView(menu);
        addView(topBar, new LayoutParams(-1, -2, Gravity.TOP));

        // favourite / lock / save-as now live in the menu; the buttons only carry state
        fav = new Widgets.GlassButton(c, pal, Icons.STAR, 46).desc("Favourite");
        lock = new Widgets.GlassButton(c, pal, Icons.LOCK, 46).desc("Lock page");
        save = new Widgets.GlassButton(c, pal, Icons.SAVE, 46).desc("Save as");

        // search bar
        searchBar = buildSearchBar(c);
        searchBar.setVisibility(GONE);
        addView(searchBar, new LayoutParams(-1, -2, Gravity.TOP));

        exitFull = new Widgets.GlassButton(c, pal, Icons.EXIT_FULL, 44).desc("Exit full screen");
        exitFull.setVisibility(GONE);
        addView(exitFull, new LayoutParams(Fx.dpi(44), Fx.dpi(44), Gravity.TOP | Gravity.END));

        pageIndicator = Widgets.text(c, "", 12.5f, pal.text, Fx.medium);
        pageIndicator.setPadding(Fx.dpi(12), Fx.dpi(6), Fx.dpi(12), Fx.dpi(6));
        pageIndicator.setBackground(Widgets.round(Fx.alpha(pal.sheet, 0.9f), 14));
        addView(pageIndicator, new LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.START));

        elite = new Widgets.EliteButton(c, pal, 44);

        // command bar
        cmdBar = new FrameLayout(c);
        GradientDrawable cb = Widgets.round(Fx.alpha(pal.sheet, pal.dark ? 0.94f : 0.96f), 32);
        cb.setStroke(Fx.dpi(1), pal.rimLo);
        cmdBar.setBackground(cb);
        cmdBar.setElevation(Fx.dp(8));
        HorizontalScrollView cs = new HorizontalScrollView(c);
        cs.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(c);
        row.setGravity(Gravity.CENTER_VERTICAL);
        undoBtn = tool(c, Icons.UNDO, "Undo"); redoBtn = tool(c, Icons.REDO, "Redo");
        Widgets.GlassButton size = tool(c, Icons.TEXT_SIZE, "Text size");
        Widgets.GlassButton font = tool(c, Icons.FONT, "Font");
        boldBtn = tool(c, Icons.BOLD, "Bold"); italicBtn = tool(c, Icons.ITALIC, "Italic"); underBtn = tool(c, Icons.UNDERLINE, "Underline"); strikeBtn = tool(c, Icons.STRIKE, "Strikethrough");
        bulletBtn = tool(c, Icons.BULLET, "Bullet list"); alignBtn = tool(c, Icons.ALIGN_L, "Alignment");
        Widgets.GlassButton color = tool(c, Icons.COLOR, "Text colour");
        for (View v : new View[]{undoBtn, redoBtn, size, font, boldBtn, italicBtn, underBtn, strikeBtn, bulletBtn, alignBtn, color}) row.addView(v);
        cs.addView(row);
        penBtn = new Widgets.GlassButton(c, pal, Icons.PEN, 46).desc("Pen and drawing tools");
        FrameLayout.LayoutParams csl = new FrameLayout.LayoutParams(-1, -1);
        csl.rightMargin = Fx.dpi(56);
        csl.leftMargin = Fx.dpi(50);
        cmdBar.addView(cs, csl);
        FrameLayout.LayoutParams ell = new FrameLayout.LayoutParams(Fx.dpi(44), Fx.dpi(44), Gravity.START | Gravity.CENTER_VERTICAL);
        ell.leftMargin = Fx.dpi(6);
        cmdBar.addView(elite, ell);
        FrameLayout.LayoutParams pl = new FrameLayout.LayoutParams(Fx.dpi(46), Fx.dpi(46), Gravity.END | Gravity.CENTER_VERTICAL);
        pl.rightMargin = Fx.dpi(5);
        cmdBar.addView(penBtn, pl);
        addView(cmdBar, new LayoutParams(-1, Fx.dpi(56), Gravity.BOTTOM));

        penPanel = new PenPanel(c, this);
        penPanel.setVisibility(GONE);
        addView(penPanel, new LayoutParams(-1, -2, Gravity.BOTTOM));

        wire(size, font, color);
        fav.filledIcon = true;
        updateActionStates();
        setOnApplyWindowInsetsListener(new OnApplyWindowInsetsListener() {
            @Override public WindowInsets onApplyWindowInsets(View v, WindowInsets w) {
                int[] i = Compat.insets(w);
                setInsets(embedded ? 0 : i[0], i[1], i[2], i[3]);
                return w;
            }
        });
        if (saveHandler == null) app.store.setSyncer(note.id, new Runnable() { @Override public void run() { syncToModel(); } });
        // everything except the background lives in one group so the open/close transition can fade the content separately
        List<View> kids = new ArrayList<>();
        for (int i = 0; i < getChildCount(); i++) kids.add(getChildAt(i));
        removeAllViews();
        body = new FrameLayout(c);
        for (View v : kids) body.addView(v, v.getLayoutParams());
        addView(body, new LayoutParams(-1, -1));
        // keep the title field from grabbing focus (and the keyboard) when a note opens
        body.setFocusable(true);
        body.setFocusableInTouchMode(true);
        body.requestFocus();
        titleField.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c2) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c2) { }
            @Override public void afterTextChanged(Editable s) { note.name = s.toString(); changed(); }
        });
        titleField.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override public boolean onEditorAction(TextView v, int actionId, KeyEvent ev) { titleField.clearFocus(); body.requestFocus(); Compat.hideKeyboard(titleField); return true; }
        });
    }

    private FrameLayout body;
    private View vaultSaveBlocker;

    /** Used by the container transform: content fades in after the surface has started to grow. */
    void setContentAlpha(float a) { if (body != null) body.setAlpha(a); }
    void setSurface(int color) { setBackgroundColor(color); }

    private static View gap(Context c, float dp) { View v = new View(c); v.setLayoutParams(new LinearLayout.LayoutParams(Fx.dpi(dp), 1)); return v; }

    private Widgets.GlassButton tool(Context c, int icon, String desc) {
        Widgets.GlassButton b = new Widgets.GlassButton(c, pal, icon, 44).flat().desc(desc);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Fx.dpi(44), Fx.dpi(44));
        lp.setMargins(Fx.dpi(2), Fx.dpi(6), Fx.dpi(2), Fx.dpi(6));
        if (icon == Icons.UNDO) lp.leftMargin = Fx.dpi(10);
        b.setLayoutParams(lp);
        return b;
    }

    // ------------------------------------------------------------------ wiring
    private void wire(Widgets.GlassButton size, Widgets.GlassButton font, Widgets.GlassButton color) {
        back.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) { host.closeEditor(EditorScreen.this); } });
        book.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) {
            note.notebookLook = !note.notebookLook; changed(); rebuildPages(); } });
        addPage.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) { addPageAfterCurrent(); } });
        menu.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) { EditorPanels.menu(EditorScreen.this); } });
        fav.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) { note.favorite = !note.favorite; changed(); updateActionStates(); } });
        lock.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) {
            PageView pv = currentPage();
            if (pv == null) return;
            commitAll();
            pv.setLocked(!pv.page.locked);
            if (pv.page.locked) { pv.editor.clearFocus(); Compat.hideKeyboard(pv); }
            changed(); updateActionStates();
        } });
        save.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) { EditorPanels.saveAs(EditorScreen.this); } });
        exitFull.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) { setFullscreen(false); } });
        undoBtn.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) { doUndo(); } });
        redoBtn.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) { doRedo(); } });
        size.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) { EditorPanels.textSize(EditorScreen.this); } });
        font.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) { EditorPanels.fontPicker(EditorScreen.this); } });
        color.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) { EditorPanels.textColor(EditorScreen.this); } });
        boldBtn.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) { EditorText e = editor(); if (e != null) e.toggle("b"); } });
        italicBtn.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) { EditorText e = editor(); if (e != null) e.toggle("i"); } });
        underBtn.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) { EditorText e = editor(); if (e != null) e.toggle("u"); } });
        strikeBtn.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) { EditorText e = editor(); if (e != null) e.toggle("s"); } });
        bulletBtn.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) { EditorText e = editor(); if (e != null) { e.toggleBullets(); onCursorChanged(e); } } });
        alignBtn.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) { EditorText e = editor(); if (e != null) e.cycleAlignment(); } });
        penBtn.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) { togglePenPanel(); } });
        elite.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) {
            Sheets.message(getContext(), pal, "EliteAI", "Iris and the on-device EliteAI features are coming in a future update. Your notes will always be processed on this device."); } });
        vs.setOnScrollChangeListener(new OnScrollChangeListener() { @Override public void onScrollChange(View v, int x, int y, int ox, int oy) { updateIndicator(); } });
        updateUndoButtons();
    }

    // ------------------------------------------------------------------ layout & insets
    void setInsets(int l, int t, int r, int b) {
        insetL = l; insetT = t; insetR = r; insetB = b;
        int side = Fx.dpi(12);
        topBar.setPadding(l + side, t + Fx.dpi(8), r + side, 0);
        FrameLayout.LayoutParams sb = (LayoutParams) searchBar.getLayoutParams();
        sb.topMargin = t + Fx.dpi(8);
        sb.leftMargin = l + side; sb.rightMargin = r + side;
        searchBar.setLayoutParams(sb);
        FrameLayout.LayoutParams ep = (LayoutParams) exitFull.getLayoutParams();
        ep.topMargin = t + Fx.dpi(8); ep.rightMargin = r + side;
        exitFull.setLayoutParams(ep);
        FrameLayout.LayoutParams cp = (LayoutParams) cmdBar.getLayoutParams();
        int cw = Math.min(getWidth() > 0 ? getWidth() - l - r - 2 * side : Fx.dpi(640), Fx.dpi(640));
        cp.width = cw; cp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        cp.bottomMargin = b + Fx.dpi(12);
        cmdBar.setLayoutParams(cp);
        FrameLayout.LayoutParams pp = (LayoutParams) penPanel.getLayoutParams();
        pp.width = cw; pp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        pp.bottomMargin = b + Fx.dpi(12 + 56 + 10);
        penPanel.setLayoutParams(pp);
        FrameLayout.LayoutParams pi = (LayoutParams) pageIndicator.getLayoutParams();
        pi.leftMargin = l + side; pi.bottomMargin = b + Fx.dpi(12 + 56 + 14 + 8);
        pageIndicator.setLayoutParams(pi);
        vs.setPadding(l, fullscreen ? t + Fx.dpi(8) : t + Fx.dpi(8 + 48 + 6), r, b + Fx.dpi(12 + 56 + 8));
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        if (w > 0 && w != builtWidth) {
            builtWidth = w;
            setInsets(insetL, insetT, insetR, insetB);
            // Building inside the layout pass left the new page views unmeasured (blank screen until the next rebuild), so defer it.
            post(new Runnable() { @Override public void run() { if (getWidth() > 0) { rebuildPages(); vs.requestLayout(); requestLayout(); } } });
        }
    }

    SnapHScroll hscroll() { return hs; }

    void rebuildPages() {
        int w = getWidth();
        if (w <= 0) return;
        if (built) syncToModel();
        built = true;
        boolean paper = note.notebookLook;
        int avail = w - insetL - insetR;
        int pw = paper ? Math.min(avail - Fx.dpi(8), Fx.dpi(1000)) : Math.min(avail, Fx.dpi(1000));
        int scrollY = vs.getScrollY();
        vs.removeAllViews();
        pagesBox.removeAllViews();
        if (hs != null) hs.removeAllViews();
        pages.clear();
        boolean vertical = note.vertical;
        pagesBox.setOrientation(vertical ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        pagesBox.setGravity(vertical ? Gravity.CENTER_HORIZONTAL : Gravity.TOP);
        int pad = Math.max(0, (avail - pw) / 2);
        pagesBox.setPadding(vertical ? 0 : pad, Fx.dpi(paper ? 2 : 0), vertical ? 0 : pad, Fx.dpi(12));
        for (int i = 0; i < note.pages.size(); i++) {
            Model.Page p = note.pages.get(i);
            PageView pv = new PageView(getContext(), pal, note, p, pw, this, paper);
            pv.editor.listener = this;
            pv.editor.defaultSize = 24;
            pv.editor.degrees = app.prefs.degrees();
            pv.editor.digits = app.prefs.digits();
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(pw, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (paper) { if (vertical) lp.topMargin = Fx.dpi(i == 0 ? 2 : 10); else lp.rightMargin = Fx.dpi(10); }
            pagesBox.addView(pv, lp);
            pages.add(pv);
            lastSnap.put(p.id, pv.editor.snapshot());
        }
        if (vertical) {
            vs.addView(pagesBox, new ViewGroup.LayoutParams(-1, -2));
        } else {
            if (hs == null) hs = new SnapHScroll(getContext());
            hs.setHorizontalScrollBarEnabled(false);
            hs.setFillViewport(true);
            hs.addView(pagesBox, new ViewGroup.LayoutParams(-2, -2));
            vs.addView(hs, new ViewGroup.LayoutParams(-1, -2));
            hs.setPages(pages, pw + Fx.dpi(10));
            hs.setOnScrollChangeListener(new OnScrollChangeListener() { @Override public void onScrollChange(View v, int x, int y, int ox, int oy) { updateIndicator(); } });
        }
        setInsets(insetL, insetT, insetR, insetB);
        vs.post(new Runnable() { @Override public void run() { updateIndicator(); } });
        final int sy = scrollY;
        vs.post(new Runnable() { @Override public void run() { vs.scrollTo(0, sy); } });
        updateActionStates();
    }

    PageView currentPage() {
        if (pages.isEmpty()) return null;
        for (PageView p : pages) if (p.editor.hasFocus()) return p;
        return pages.get(currentIndex());
    }

    int currentIndex() {
        if (pages.isEmpty()) return 0;
        if (note.vertical) {
            int y = vs.getScrollY() + vs.getHeight() / 3 - pagesBox.getTop();
            for (int i = 0; i < pages.size(); i++) if (pages.get(i).getBottom() >= y) return i;
            return pages.size() - 1;
        }
        int x = hs == null ? 0 : hs.getScrollX() + hs.getWidth() / 2;
        for (int i = 0; i < pages.size(); i++) if (pages.get(i).getRight() >= x) return i;
        return pages.size() - 1;
    }

    private void updateIndicator() {
        if (pages.size() < 2) { pageIndicator.setVisibility(GONE); return; }
        pageIndicator.setVisibility(fullscreen && false ? GONE : VISIBLE);
        pageIndicator.setText((currentIndex() + 1) + " / " + pages.size());
        updateActionStates();
    }

    void scrollToPage(final int idx, final boolean smooth) {
        vs.post(new Runnable() { @Override public void run() {
            if (idx < 0 || idx >= pages.size()) return;
            PageView pv = pages.get(idx);
            if (note.vertical) {
                int y = pagesBox.getTop() + pv.getTop() - Fx.dpi(6);
                if (smooth) vs.smoothScrollTo(0, y); else vs.scrollTo(0, y);
            } else if (hs != null) {
                int x = pv.getLeft() - Math.max(0, (hs.getWidth() - pv.getWidth()) / 2);
                if (smooth) hs.smoothScrollTo(x, 0); else hs.scrollTo(x, 0);
            }
        } });
    }

    private void addPageAfterCurrent() {
        syncToModel();
        commitAll();
        int idx = currentIndex();
        note.pages.add(Math.min(note.pages.size(), idx + 1), new Model.Page());
        changed();
        rebuildPages();
        scrollToPage(idx + 1, true);
    }

    void movePage(int from, int to) {
        if (from < 0 || to < 0 || from >= note.pages.size() || to >= note.pages.size() || from == to) return;
        syncToModel();
        Model.Page p = note.pages.remove(from);
        note.pages.add(to, p);
        changed();
        rebuildPages();
    }

    void deletePage(int idx) {
        syncToModel();
        if (note.pages.size() <= 1) { note.pages.set(0, new Model.Page()); }
        else note.pages.remove(idx);
        changed();
        rebuildPages();
    }

    void refreshStyle() {
        for (PageView p : pages) p.applyStyle();
        updateActionStates();
    }

    // ------------------------------------------------------------------ editor state
    EditorText editor() {
        for (PageView p : pages) if (p.editor.hasFocus()) { activeEditor = p.editor; return activeEditor; }
        if (activeEditor != null && pages.contains(parentPage(activeEditor))) return activeEditor;
        PageView cp = currentPage();
        return cp == null ? null : cp.editor;
    }

    private PageView parentPage(EditorText e) { return e.getParent() instanceof PageView ? (PageView) e.getParent() : null; }

    @Override public void onEdited(EditorText t) {
        activeEditor = t;
        dirty = true;
        main.removeCallbacks(commitRun);
        main.postDelayed(commitRun, 600);
        if (saveHandler == null) app.store.changed(note);
        else scheduleVaultSave();
        onCursorChanged(t);
    }

    @Override public void onCursorChanged(EditorText t) {
        if (t != editor()) return;
        boldBtn.setActive(t.flag("b")); italicBtn.setActive(t.flag("i")); underBtn.setActive(t.flag("u")); strikeBtn.setActive(t.flag("s"));
        bulletBtn.setActive(t.bulletHere());
        int a = t.alignment();
        alignBtn.setIcon(a == 1 ? Icons.ALIGN_C : a == 2 ? Icons.ALIGN_R : Icons.ALIGN_L);
    }

    /** The top-bar menu button, used to anchor the compact menu popup. */
    View menuAnchor() { return menu; }

    void toggleFavorite() { note.favorite = !note.favorite; changed(); updateActionStates(); }

    boolean currentPageLocked() {
        PageView pv = pages.isEmpty() ? null : pages.get(Math.min(currentIndex(), pages.size() - 1));
        return pv != null && pv.page.locked;
    }

    void toggleLock() {
        PageView pv = currentPage();
        if (pv == null) return;
        commitAll();
        pv.setLocked(!pv.page.locked);
        if (pv.page.locked) { pv.editor.clearFocus(); Compat.hideKeyboard(pv); }
        changed(); updateActionStates();
    }

    void updateActionStates() {
        fav.setActive(note.favorite);
        PageView pv = pages.isEmpty() ? null : pages.get(Math.min(currentIndex(), pages.size() - 1));
        boolean l = pv != null && pv.page.locked;
        lock.setIcon(l ? Icons.LOCK : Icons.UNLOCK);
        lock.setActive(l);
        book.setActive(note.notebookLook);
    }

    void changed() {
        dirty = true;
        if (saveHandler == null) app.store.changed(note);
        else scheduleVaultSave();
        updateUndoButtons();
    }

    private void scheduleVaultSave() {
        main.removeCallbacks(vaultSaveRun);
        if (vaultSaveStatus != null) { vaultSaveStatus.setText("Unsaved"); vaultSaveStatus.setTextColor(pal.muted); }
        main.postDelayed(vaultSaveRun, 650);
    }

    boolean isVaultEditor() { return saveHandler != null; }

    void setVaultClosePending(boolean pending) {
        if (saveHandler == null || pending == (vaultSaveBlocker != null)) return;
        if (!pending) { removeView(vaultSaveBlocker); vaultSaveBlocker = null; return; }
        FrameLayout overlay = new FrameLayout(getContext());
        overlay.setBackgroundColor(pal.scrim); overlay.setClickable(true); overlay.setFocusable(true);
        TextView message = Widgets.text(getContext(), "Saving Vault note…", 15, 0xFFFFFFFF, Fx.semibold);
        message.setGravity(Gravity.CENTER);
        overlay.addView(message, new FrameLayout.LayoutParams(-1, -1));
        vaultSaveBlocker = overlay; addView(overlay, new LayoutParams(-1, -1));
    }

    void syncToModel() { for (PageView p : pages) p.syncToModel(); }

    /** Called when the app leaves the foreground or the editor closes. */
    void saveNow() {
        saveNow(null);
    }

    void saveNow(final SaveCallback callback) {
        commitAll();
        main.removeCallbacks(vaultSaveRun);
        if (dirty) syncToModel();
        if (saveHandler != null) {
            if (!dirty) { saveHandler.flush(callback == null ? new SaveCallback() { @Override public void complete(boolean success) { } } : callback); return; }
            dirty = false;
            note.modified = System.currentTimeMillis();
            if (vaultSaveStatus != null) { vaultSaveStatus.setText("Saving…"); vaultSaveStatus.setTextColor(pal.muted); }
            saveHandler.save(note, new SaveCallback() {
                @Override public void complete(boolean success) {
                    if (vaultSaveStatus != null) {
                        boolean current = success && !dirty;
                        vaultSaveStatus.setText(!success ? "Save failed" : current ? "Saved" : "Unsaved");
                        vaultSaveStatus.setTextColor(!success ? pal.danger : current ? pal.accent : pal.muted);
                    }
                    if (!success) dirty = true;
                    if (callback != null) callback.complete(success);
                }
            });
            return;
        }
        if (dirty) { app.store.changed(note); dirty = false; }
        if (callback != null) callback.complete(true);
    }

    /** Leaves a blank title as "Unnamed note", numbering further unnamed notes (Unnamed note 2, 3, ...). */
    void finalizeTitle() {
        if (saveHandler != null) return;
        if (note.name != null && !note.name.trim().isEmpty()) return;
        if (fresh && note.pages.size() == 1 && note.isEmpty()) return;
        note.name = app.store.nextUnnamed(note);
        app.store.changed(note);
    }

    void release() {
        finalizeTitle(); main.removeCallbacksAndMessages(null);
        if (saveHandler == null) app.store.setSyncer(note.id, null); else saveHandler.release();
    }

    // ------------------------------------------------------------------ undo / redo
    void commitAll() {
        main.removeCallbacks(commitRun);
        for (PageView pv : pages) {
            EditorText.Snap now = pv.editor.snapshot();
            EditorText.Snap last = lastSnap.get(pv.page.id);
            if (last != null && !now.same(last)) push(new TextCmd(pv.page.id, last, now));
            lastSnap.put(pv.page.id, now);
        }
    }

    private void push(Cmd c) {
        undo.add(c);
        redo.clear();
        if (undo.size() > 300) undo.remove(0);
        updateUndoButtons();
    }

    void doUndo() { commitAll(); if (undo.isEmpty()) return; Cmd c = undo.remove(undo.size() - 1); c.undo(); redo.add(c); changed(); }
    void doRedo() { commitAll(); if (redo.isEmpty()) return; Cmd c = redo.remove(redo.size() - 1); c.redo(); undo.add(c); changed(); }

    private void updateUndoButtons() {
        undoBtn.setEnabled(!undo.isEmpty()); redoBtn.setEnabled(!redo.isEmpty());
        undoBtn.invalidate(); redoBtn.invalidate();
    }

    PageView pageById(String id) { for (PageView p : pages) if (p.page.id.equals(id)) return p; return null; }

    private final class TextCmd extends Cmd {
        final String pageId; final EditorText.Snap before, after;
        TextCmd(String id, EditorText.Snap b, EditorText.Snap a) { pageId = id; before = b; after = a; }
        @Override void undo() { apply(before); }
        @Override void redo() { apply(after); }
        private void apply(EditorText.Snap s) {
            PageView pv = pageById(pageId);
            if (pv == null) return;
            pv.editor.restore(s);
            lastSnap.put(pageId, pv.editor.snapshot());
        }
    }

    private final class StrokeCmd extends Cmd {
        final String pageId; final List<Model.Stroke> strokes; final List<Integer> idx; final boolean added;
        StrokeCmd(String id, List<Model.Stroke> s, List<Integer> i, boolean added) { pageId = id; strokes = s; idx = i; this.added = added; }
        @Override void undo() { if (added) remove(); else reinsert(); }
        @Override void redo() { if (added) reinsert(); else remove(); }
        private void remove() {
            PageView pv = pageById(pageId);
            if (pv == null) return;
            for (Model.Stroke s : strokes) for (int i = pv.page.strokes.size() - 1; i >= 0; i--) if (pv.page.strokes.get(i).id.equals(s.id)) pv.page.strokes.remove(i);
            pv.draw.pruneResults(); pv.draw.invalidate(); pv.draw.scheduleRecognition();
        }
        private void reinsert() {
            PageView pv = pageById(pageId);
            if (pv == null) return;
            if (added) pv.page.strokes.addAll(strokes);
            else for (int k = strokes.size() - 1; k >= 0; k--) pv.page.strokes.add(Math.min(idx.get(k), pv.page.strokes.size()), strokes.get(k));
            pv.draw.invalidate(); pv.draw.scheduleRecognition();
        }
    }

    // ------------------------------------------------------------------ DrawingView.Host
    @Override public DrawingView.Tool tool() { return drawTool; }
    @Override public boolean fingerAllowed() { return app.prefs.finger(); }
    @Override public NeonApp app() { return app; }
    @Override public void strokeAdded(Model.Page p, Model.Stroke s) {
        List<Model.Stroke> l = new ArrayList<>(); l.add(s);
        commitAll();
        push(new StrokeCmd(p.id, l, new ArrayList<Integer>(), true));
        changed();
    }
    @Override public void strokesRemoved(Model.Page p, List<Model.Stroke> s, List<Integer> idx) { commitAll(); push(new StrokeCmd(p.id, s, idx, false)); changed(); }
    @Override public void inkChanged() { changed(); }

    // ------------------------------------------------------------------ pen panel
    private void togglePenPanel() {
        if (penPanel.getVisibility() == VISIBLE) { hidePenPanel(); return; }
        Compat.hideKeyboard(this);
        drawTool.active = true;
        penBtn.setActive(true);
        penPanel.refresh();
        penPanel.setVisibility(VISIBLE);
        penPanel.setAlpha(0f);
        penPanel.setTranslationY(Fx.dp(40));
        penPanel.animate().alpha(1f).translationY(0).setDuration(300).setInterpolator(Fx.EMPHASIZED).start();
    }

    void hidePenPanel() {
        penPanel.animate().alpha(0f).translationY(Fx.dp(30)).setDuration(200).setInterpolator(Fx.STANDARD).withEndAction(new Runnable() {
            @Override public void run() { penPanel.setVisibility(GONE); } }).start();
    }

    void drawingStateChanged() {
        penBtn.setActive(drawTool.active);
        penBtn.setIcon(drawTool.active ? iconForTool(drawTool.tool) : Icons.PEN);
        app.prefs.setPen(drawTool.tool == Model.TOOL_ERASER ? app.prefs.penTool() : drawTool.tool, drawTool.color, drawTool.size);
    }

    static int iconForTool(int t) {
        switch (t) {
            case Model.TOOL_PENCIL: return Icons.PENCIL;
            case Model.TOOL_MARKER: return Icons.MARKER;
            case Model.TOOL_HIGHLIGHTER: return Icons.HIGHLIGHTER;
            case Model.TOOL_ERASER: return Icons.ERASER;
            default: return Icons.PEN;
        }
    }

    // ------------------------------------------------------------------ fullscreen
    void setFullscreen(boolean on) {
        if (fullscreen == on) return;
        fullscreen = on;
        host.setFullscreen(on);
        if (on) {
            exitFull.setVisibility(VISIBLE);
            exitFull.setAlpha(0f);
            exitFull.animate().alpha(1f).setDuration(250).start();
            topBar.animate().alpha(0f).translationY(-Fx.dp(30)).setDuration(250).start();
        } else {
            exitFull.setVisibility(GONE);
            topBar.animate().alpha(1f).translationY(0).setDuration(250).start();
        }
        topBar.setEnabled(!on);
        back.setClickable(!on); book.setClickable(!on); addPage.setClickable(!on); menu.setClickable(!on);
        fav.setClickable(!on); lock.setClickable(!on); save.setClickable(!on);
        setInsets(insetL, insetT, insetR, insetB);
    }

    boolean isFullscreen() { return fullscreen; }

    /** Consumes back for in-editor layers (search, pen panel, full screen). */
    boolean handleBack() {
        if (searchBar.getVisibility() == VISIBLE) { closeSearch(); return true; }
        if (penPanel.getVisibility() == VISIBLE) { hidePenPanel(); return true; }
        if (fullscreen) { setFullscreen(false); return true; }
        return false;
    }

    boolean canConsumeBack() { return searchBar.getVisibility() == VISIBLE || penPanel.getVisibility() == VISIBLE || fullscreen; }

    // ------------------------------------------------------------------ search
    private LinearLayout buildSearchBar(Context c) {
        LinearLayout bar = new LinearLayout(c);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable g = Widgets.round(Fx.alpha(pal.sheet, 0.96f), 28);
        g.setStroke(Fx.dpi(1), pal.rimLo);
        bar.setBackground(g);
        bar.setPadding(Fx.dpi(14), 0, Fx.dpi(6), 0);
        bar.setElevation(Fx.dp(6));
        Widgets.GlassButton ic = new Widgets.GlassButton(c, pal, Icons.SEARCH, 36).flat();
        ic.setClickable(false);
        bar.addView(ic);
        searchField = new EditText(c);
        searchField.setBackground(null);
        searchField.setHint("Search on this page");
        searchField.setHintTextColor(pal.muted);
        searchField.setTextColor(pal.text);
        searchField.setTypeface(Fx.medium);
        searchField.setSingleLine(true);
        searchField.setTextSize(16);
        bar.addView(searchField, new LinearLayout.LayoutParams(0, Fx.dpi(52), 1f));
        searchCount = Widgets.text(c, "", 13, pal.muted, Fx.medium);
        bar.addView(searchCount);
        Widgets.GlassButton up = new Widgets.GlassButton(c, pal, Icons.CHEV_UP, 40).flat().desc("Previous");
        Widgets.GlassButton down = new Widgets.GlassButton(c, pal, Icons.CHEV_DOWN, 40).flat().desc("Next");
        Widgets.GlassButton close = new Widgets.GlassButton(c, pal, Icons.CLOSE, 40).flat().desc("Close search");
        bar.addView(up); bar.addView(down); bar.addView(close);
        up.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) { stepMatch(-1); } });
        down.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) { stepMatch(1); } });
        close.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) { closeSearch(); } });
        searchField.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int d) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int d) { }
            @Override public void afterTextChanged(Editable e) { runSearch(e.toString()); }
        });
        return bar;
    }

    void openSearch() {
        searchBar.setVisibility(VISIBLE);
        searchBar.setAlpha(0f);
        searchBar.animate().alpha(1f).setDuration(220).start();
        topBar.animate().alpha(0f).setDuration(150).start();
        searchField.requestFocus();
        android.view.inputmethod.InputMethodManager m = (android.view.inputmethod.InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (m != null) m.showSoftInput(searchField, 0);
    }

    private void closeSearch() {
        searchBar.setVisibility(GONE);
        clearHighlights();
        searchField.setText("");
        Compat.hideKeyboard(searchField);
        topBar.animate().alpha(fullscreen ? 0f : 1f).setDuration(200).start();
    }

    private void clearHighlights() {
        for (PageView p : pages) {
            Editable e = p.editor.getText();
            for (RichText.SearchSpan s : e.getSpans(0, e.length(), RichText.SearchSpan.class)) e.removeSpan(s);
        }
        matches.clear();
        matchIdx = -1;
    }

    private void runSearch(String q) {
        clearHighlights();
        searchCount.setText("");
        if (q.isEmpty()) return;
        String lq = q.toLowerCase();
        for (int i = 0; i < pages.size(); i++) {
            Editable e = pages.get(i).editor.getText();
            String t = e.toString().toLowerCase();
            int from = 0;
            while (matches.size() < 800) {
                int at = t.indexOf(lq, from);
                if (at < 0) break;
                matches.add(new int[]{i, at, at + lq.length()});
                e.setSpan(new RichText.SearchSpan(Fx.alpha(pal.accent, 0.35f)), at, at + lq.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                from = at + Math.max(1, lq.length());
            }
        }
        if (matches.isEmpty()) { searchCount.setText("0"); return; }
        matchIdx = 0;
        showMatch();
    }

    private void stepMatch(int d) {
        if (matches.isEmpty()) return;
        matchIdx = (matchIdx + d + matches.size()) % matches.size();
        showMatch();
    }

    private void showMatch() {
        searchCount.setText((matchIdx + 1) + "/" + matches.size());
        int[] m = matches.get(matchIdx);
        for (PageView p : pages) {
            Editable e = p.editor.getText();
            for (RichText.SearchSpan s : e.getSpans(0, e.length(), RichText.SearchSpan.class)) {
                e.removeSpan(s);
            }
        }
        for (int k = 0; k < matches.size(); k++) {
            int[] x = matches.get(k);
            Editable e = pages.get(x[0]).editor.getText();
            if (x[2] <= e.length()) e.setSpan(new RichText.SearchSpan(Fx.alpha(pal.accent, k == matchIdx ? 0.75f : 0.3f)), x[1], x[2], android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        PageView pv = pages.get(m[0]);
        scrollToPage(m[0], false);
        final int y = pv.yOfOffset(m[1]);
        final PageView target = pv;
        vs.post(new Runnable() { @Override public void run() {
            vs.smoothScrollTo(0, Math.max(0, pagesBox.getTop() + target.getTop() + y - vs.getHeight() / 3));
        } });
    }

    // ------------------------------------------------------------------ misc
    void setPenCheck() { }

    /** Horizontal pager with snapping for the "horizontal scrolling" page setting. */
    static final class SnapHScroll extends HorizontalScrollView {
        private List<PageView> pv = new ArrayList<>();
        private int step = 1;
        private final Runnable snap = new Runnable() { @Override public void run() { snapNearest(); } };
        SnapHScroll(Context c) { super(c); }
        void setPages(List<PageView> p, int step) { pv = p; this.step = Math.max(1, step); }
        @Override public void fling(int v) { super.fling(v / 3); postDelayed(snap, 160); }
        @Override public boolean onTouchEvent(MotionEvent e) {
            boolean r = super.onTouchEvent(e);
            if (e.getActionMasked() == MotionEvent.ACTION_UP || e.getActionMasked() == MotionEvent.ACTION_CANCEL) { removeCallbacks(snap); postDelayed(snap, 120); }
            return r;
        }
        private void snapNearest() {
            if (pv.isEmpty()) return;
            int best = 0, bd = Integer.MAX_VALUE;
            int center = getScrollX() + getWidth() / 2;
            for (int i = 0; i < pv.size(); i++) {
                int d = Math.abs(pv.get(i).getLeft() + pv.get(i).getWidth() / 2 - center);
                if (d < bd) { bd = d; best = i; }
            }
            PageView p = pv.get(best);
            smoothScrollTo(p.getLeft() + p.getWidth() / 2 - getWidth() / 2, 0);
        }
    }

    /** Floating drawing-tools panel: pens, highlighter, eraser, colour and stroke size. */
    static final class PenPanel extends LinearLayout {
        private final EditorScreen ed;
        private final Widgets.GlassButton[] toolBtns = new Widgets.GlassButton[5];
        private final int[] toolIds = {Model.TOOL_PEN, Model.TOOL_PENCIL, Model.TOOL_MARKER, Model.TOOL_HIGHLIGHTER, Model.TOOL_ERASER};
        private final LinearLayout colorRow;
        private final android.widget.SeekBar size;
        private final Widgets.NeonSwitch finger;
        private final Widgets.GlassButton textMode;
        private final View preview;

        PenPanel(Context c, EditorScreen ed) {
            super(c);
            this.ed = ed;
            final Palette pal = ed.pal;
            setOrientation(VERTICAL);
            GradientDrawable g = Widgets.round(Fx.alpha(pal.sheet, 0.97f), 28);
            g.setStroke(Fx.dpi(1), pal.rimLo);
            setBackground(g);
            setElevation(Fx.dp(10));
            setPadding(Fx.dpi(14), Fx.dpi(12), Fx.dpi(14), Fx.dpi(14));
            setClickable(true);

            LinearLayout tools = new LinearLayout(c);
            tools.setGravity(Gravity.CENTER_VERTICAL);
            for (int i = 0; i < 5; i++) {
                final int tool = toolIds[i];
                Widgets.GlassButton b = new Widgets.GlassButton(c, pal, iconForTool(tool), 48).flat();
                toolBtns[i] = b;
                LayoutParams lp = new LayoutParams(0, Fx.dpi(48), 1f);
                b.setLayoutParams(lp);
                b.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) {
                    ed.drawTool.tool = tool; ed.drawTool.active = true; refresh(); ed.drawingStateChanged(); } });
                tools.addView(b);
            }
            textMode = new Widgets.GlassButton(c, pal, Icons.KEYBOARD, 48).flat().desc("Type instead");
            textMode.setLayoutParams(new LayoutParams(0, Fx.dpi(48), 1f));
            textMode.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) {
                ed.drawTool.active = false; refresh(); ed.drawingStateChanged(); ed.hidePenPanel(); } });
            tools.addView(textMode);
            addView(tools);

            colorRow = new LinearLayout(c);
            colorRow.setGravity(Gravity.CENTER_VERTICAL);
            colorRow.setPadding(0, Fx.dpi(8), 0, Fx.dpi(4));
            addView(colorRow);

            LinearLayout sz = new LinearLayout(c);
            sz.setGravity(Gravity.CENTER_VERTICAL);
            sz.addView(Widgets.text(c, "Size", 13.5f, pal.muted, Fx.medium));
            size = new android.widget.SeekBar(c);
            size.setMax(100);
            size.getProgressDrawable().setTint(pal.accent);
            size.getThumb().setTint(pal.accent);
            LayoutParams sl = new LayoutParams(0, Fx.dpi(40), 1f);
            sl.leftMargin = Fx.dpi(8); sl.rightMargin = Fx.dpi(8);
            sz.addView(size, sl);
            preview = new View(c);
            sz.addView(preview, new LayoutParams(Fx.dpi(34), Fx.dpi(34)));
            addView(sz);
            size.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(android.widget.SeekBar s, int p, boolean user) {
                    if (!user) return;
                    ed.drawTool.size = 1.2f + p * 0.12f; updatePreview(); ed.drawingStateChanged(); }
                @Override public void onStartTrackingTouch(android.widget.SeekBar s) { }
                @Override public void onStopTrackingTouch(android.widget.SeekBar s) { }
            });

            LinearLayout fr = new LinearLayout(c);
            fr.setGravity(Gravity.CENTER_VERTICAL);
            TextView ft = Widgets.text(c, "Draw with finger", 14.5f, pal.text, Fx.medium);
            fr.addView(ft, new LayoutParams(0, -2, 1f));
            finger = new Widgets.NeonSwitch(c, pal, ed.app.prefs.finger());
            finger.setListener(new Widgets.NeonSwitch.Listener() { @Override public void onChanged(boolean on) { ed.app.prefs.setFinger(on); } });
            fr.addView(finger);
            LayoutParams frl = new LayoutParams(-1, -2);
            frl.topMargin = Fx.dpi(4);
            addView(fr, frl);
        }

        private static final int[] SWATCH = {Model.INK_AUTO, 0xFFE53935, 0xFFFB8C00, 0xFFFDD835, 0xFF43A047, 0xFF00ACC1, 0xFF1E88E5, 0xFF8E24AA, 0xFFD81B60};

        void refresh() {
            final Palette pal = ed.pal;
            for (int i = 0; i < 5; i++) toolBtns[i].setActive(ed.drawTool.active && ed.drawTool.tool == toolIds[i]);
            textMode.setActive(!ed.drawTool.active);
            colorRow.removeAllViews();
            for (final int col : SWATCH) {
                final int shown = col == Model.INK_AUTO ? PageRenderer.inkFor(PageRenderer.pageColor(ed.note, pal.dark)) : col;
                View v = new View(getContext()) {
                    @Override protected void onDraw(android.graphics.Canvas cv) {
                        android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
                        float r = Math.min(getWidth(), getHeight()) / 2f;
                        boolean sel = ed.drawTool.color == col;
                        p.setColor(shown);
                        cv.drawCircle(getWidth() / 2f, getHeight() / 2f, r - Fx.dp(sel ? 5 : 7), p);
                        if (sel) { p.setStyle(android.graphics.Paint.Style.STROKE); p.setStrokeWidth(Fx.dp(2)); p.setColor(pal.accent); cv.drawCircle(getWidth() / 2f, getHeight() / 2f, r - Fx.dp(2), p); }
                    }
                };
                v.setLayoutParams(new LayoutParams(0, Fx.dpi(38), 1f));
                v.setOnClickListener(new OnClickListener() { @Override public void onClick(View x) { ed.drawTool.color = col; refresh(); ed.drawingStateChanged(); } });
                colorRow.addView(v);
            }
            size.setProgress(Math.round((ed.drawTool.size - 1.2f) / 0.12f));
            size.setEnabled(ed.drawTool.tool != Model.TOOL_ERASER);
            updatePreview();
            colorRow.setAlpha(ed.drawTool.tool == Model.TOOL_ERASER ? 0.35f : 1f);
        }

        private void updatePreview() {
            final float w = Math.max(2f, ed.drawTool.size * (ed.drawTool.tool == Model.TOOL_HIGHLIGHTER ? 4.5f : ed.drawTool.tool == Model.TOOL_MARKER ? 2.4f : 1f));
            final int col = ed.drawTool.color == Model.INK_AUTO ? ed.pal.text : ed.drawTool.color;
            preview.setBackground(new android.graphics.drawable.Drawable() {
                @Override public void draw(android.graphics.Canvas c) {
                    android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
                    p.setColor(col);
                    c.drawCircle(getBounds().exactCenterX(), getBounds().exactCenterY(), Math.min(Fx.dp(w / 1.4f), getBounds().width() / 2f), p);
                }
                @Override public void setAlpha(int a) { }
                @Override public void setColorFilter(android.graphics.ColorFilter f) { }
                @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
            });
        }
    }
}
