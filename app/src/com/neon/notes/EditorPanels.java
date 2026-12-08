package com.neon.notes;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.view.Gravity;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import com.neon.notes.core.Model;

/** Sheets opened from the editor: menu, page sorter, background style, page settings, export, text size and colour. */
final class EditorPanels {
    private EditorPanels() { }

    static void menu(final EditorScreen ed) {
        final Sheets.Popover s = new Sheets.Popover(ed.getContext(), ed.pal, ed, ed.menuAnchor());
        s.row("Search on this page", null, new Runnable() { @Override public void run() { ed.openSearch(); } });
        s.row("Page sorter", ed.note.pages.size() + (ed.note.pages.size() == 1 ? " page" : " pages"), new Runnable() { @Override public void run() { sorter(ed); } });
        s.row("Note background style", null, new Runnable() { @Override public void run() { backgroundStyle(ed); } });
        s.row("Page settings", null, new Runnable() { @Override public void run() { pageSettings(ed); } });
        s.divider();
        s.row("Full screen", null, new Runnable() { @Override public void run() { ed.setFullscreen(true); } });
        s.divider();
        LinearLayout icons = s.iconRow();
        s.icon(icons, Icons.STAR, ed.note.favorite, true, ed.note.favorite ? "Remove from favourites" : "Add to favourites", new Runnable() { @Override public void run() { ed.toggleFavorite(); } });
        s.icon(icons, ed.currentPageLocked() ? Icons.UNLOCK : Icons.LOCK, ed.currentPageLocked(), false, ed.currentPageLocked() ? "Unlock page" : "Lock page", new Runnable() { @Override public void run() { ed.toggleLock(); } });
        if (ed.isVaultEditor()) {
            s.row("Save now", "Encrypted in the Vault", new Runnable() { @Override public void run() { ed.saveNow(); } });
        } else {
            s.icon(icons, Icons.SAVE, false, false, "Save as .neon, Word, PDF or text", new Runnable() { @Override public void run() { saveAs(ed); } });
        }
        s.show();
    }

    static void saveAs(final EditorScreen ed) {
        if (ed.isVaultEditor()) return;
        ed.saveNow();
        final Sheets.Sheet s = Sheets.sheet(ed.getContext(), ed.pal, "Save as");
        s.row(Icons.FILE, ".neon", "Native format. Keeps pages, ink and math so you can keep editing in neon Notes", fmt(ed, 0), false);
        s.row(Icons.FILE, "Word (.docx)", "Text with formatting, plus your drawings as images", fmt(ed, 1), false);
        s.row(Icons.FILE, "PDF (.pdf)", "Pages exactly as they look", fmt(ed, 2), false);
        s.row(Icons.FILE, "Text (.txt)", "Plain text and calculated results", fmt(ed, 3), false);
        s.show();
    }

    private static Runnable fmt(final EditorScreen ed, final int f) { return new Runnable() { @Override public void run() { ed.host.export(ed.note, f); } }; }

    // ------------------------------------------------------------------ page sorter
    static void sorter(final EditorScreen ed) {
        ed.saveNow();
        final Sheets.Sheet s = Sheets.sheet(ed.getContext(), ed.pal, "Page sorter");
        fillSorter(ed, s);
        s.show();
    }

    private static void fillSorter(final EditorScreen ed, final Sheets.Sheet s) {
        s.body.removeAllViews();
        final Context c = ed.getContext();
        int cols = c.getResources().getConfiguration().screenWidthDp >= 600 ? 4 : 3;
        int n = ed.note.pages.size();
        LinearLayout row = null;
        for (int i = 0; i < n; i++) {
            if (i % cols == 0) {
                row = new LinearLayout(c);
                row.setOrientation(LinearLayout.HORIZONTAL);
                s.body.addView(row);
            }
            final int idx = i;
            LinearLayout cell = new LinearLayout(c);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setGravity(Gravity.CENTER_HORIZONTAL);
            LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(0, ViewGroupWrap(), 1f);
            cl.setMargins(Fx.dpi(4), Fx.dpi(6), Fx.dpi(4), Fx.dpi(6));
            Thumb t = new Thumb(c, ed, ed.note.pages.get(i), idx == ed.currentIndex());
            LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-1, Fx.dpi(cols == 4 ? 150 : 130));
            cell.addView(t, tl);
            cell.addView(Widgets.text(c, String.valueOf(i + 1), 13, ed.pal.muted, Fx.medium));
            LinearLayout ctl = new LinearLayout(c);
            ctl.setGravity(Gravity.CENTER);
            Widgets.GlassButton l = new Widgets.GlassButton(c, ed.pal, Icons.ARROW_LEFT, 34).flat().desc("Move earlier");
            Widgets.GlassButton r = new Widgets.GlassButton(c, ed.pal, Icons.ARROW_RIGHT, 34).flat().desc("Move later");
            Widgets.GlassButton d = new Widgets.GlassButton(c, ed.pal, Icons.TRASH, 34).flat().desc("Delete page");
            l.setEnabled(i > 0); r.setEnabled(i < n - 1);
            ctl.addView(l); ctl.addView(d); ctl.addView(r);
            cell.addView(ctl);
            t.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { s.dismiss(); ed.scrollToPage(idx, true); } });
            l.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { ed.movePage(idx, idx - 1); fillSorter(ed, s); } });
            r.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { ed.movePage(idx, idx + 1); fillSorter(ed, s); } });
            d.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) {
                Sheets.confirm(c, ed.pal, "Delete page " + (idx + 1) + "?", ed.note.pages.size() == 1 ? "This is the only page, so it will be cleared." : "The page and everything on it will be removed.", "Delete", true,
                        new Runnable() { @Override public void run() { ed.deletePage(idx); fillSorter(ed, s); } });
            } });
            row.addView(cell, cl);
        }
        if (row != null) for (int k = n % cols; k != 0 && k < cols; k++) row.addView(new View(c), new LinearLayout.LayoutParams(0, 1, 1f));
        TextView add = Sheets.button(c, ed.pal, "Add page", true, false, new Runnable() { @Override public void run() {
            ed.syncToModel(); ed.note.pages.add(new Model.Page()); ed.changed(); ed.rebuildPages(); fillSorter(ed, s); } });
        LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(-1, -2);
        al.topMargin = Fx.dpi(10);
        add.setGravity(Gravity.CENTER);
        s.body.addView(add, al);
    }

    private static int ViewGroupWrap() { return android.view.ViewGroup.LayoutParams.WRAP_CONTENT; }

    /** Miniature of a page. */
    static final class Thumb extends View {
        private final EditorScreen ed; private final Model.Page page; private final boolean current;
        Thumb(Context c, EditorScreen ed, Model.Page p, boolean current) { super(c); this.ed = ed; page = p; this.current = current; setClickable(true); }
        @Override protected void onDraw(Canvas cv) {
            float w = getWidth(), h = getHeight();
            int bg = PageRenderer.pageColor(ed.note, ed.pal.dark), ink = PageRenderer.inkFor(bg);
            float s = w / Model.PAGE_W;
            RectF r = new RectF(0, 0, w, h);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            Path0 clip = new Path0(r, Fx.dp(10));
            cv.save();
            cv.clipPath(clip.path);
            cv.scale(s, s);
            PageRenderer.background(cv, Model.PAGE_W, h / s, ed.note.bgStyle, bg, ink);
            if (!page.text.trim().isEmpty()) {
                TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
                tp.setColor(ink); tp.setTypeface(Fx.regular); tp.setTextSize(24f);
                String t = page.text.length() > 600 ? page.text.substring(0, 600) : page.text;
                StaticLayout sl = StaticLayout.Builder.obtain(t, 0, t.length(), tp, (int) (Model.PAGE_W - 96)).setLineSpacing(16, 1f).build();
                cv.save(); cv.translate(48, 70); sl.draw(cv); cv.restore();
            }
            PageRenderer.strokes(cv, page, ink);
            PageRenderer.results(cv, page, ed.pal.accent);
            cv.restore();
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Fx.dp(current ? 2.5f : 1f));
            p.setColor(current ? ed.pal.accent : ed.pal.divider);
            cv.drawRoundRect(r.left + 1, r.top + 1, r.right - 1, r.bottom - 1, Fx.dp(10), Fx.dp(10), p);
        }
    }

    private static final class Path0 { final android.graphics.Path path = new android.graphics.Path(); Path0(RectF r, float rad) { path.addRoundRect(r, rad, rad, android.graphics.Path.Direction.CW); } }

    // ------------------------------------------------------------------ background style
    static void backgroundStyle(final EditorScreen ed) {
        final Sheets.Sheet s = Sheets.sheet(ed.getContext(), ed.pal, "Note background style");
        final Context c = ed.getContext();
        String[] names = {"Plain", "Lined", "Grid", "Dots", "Cornell"};
        HorizontalScrollView hv = new HorizontalScrollView(c);
        hv.setHorizontalScrollBarEnabled(false);
        final LinearLayout row = new LinearLayout(c);
        for (int i = 0; i < 5; i++) {
            final int style = i;
            View tile = new View(c) {
                @Override protected void onDraw(Canvas cv) {
                    float w = getWidth(), h = getHeight() - Fx.dp(22);
                    int bg = PageRenderer.pageColor(ed.note, ed.pal.dark), ink = PageRenderer.inkFor(bg);
                    cv.save();
                    cv.clipPath(new Path0(new RectF(0, 0, w, h), Fx.dp(14)).path);
                    float sc = w / Model.PAGE_W;
                    cv.scale(sc, sc);
                    PageRenderer.background(cv, Model.PAGE_W, h / sc, style, bg, ink);
                    cv.restore();
                    Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
                    boolean sel = ed.note.bgStyle == style;
                    p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(Fx.dp(sel ? 3 : 1)); p.setColor(sel ? ed.pal.accent : ed.pal.divider);
                    cv.drawRoundRect(2, 2, w - 2, h - 2, Fx.dp(14), Fx.dp(14), p);
                    p.setStyle(Paint.Style.FILL); p.setTypeface(Fx.medium); p.setTextSize(Fx.dp(13)); p.setTextAlign(Paint.Align.CENTER);
                    p.setColor(sel ? ed.pal.accent : ed.pal.muted);
                    cv.drawText(((String[]) getTag())[style], w / 2, getHeight() - Fx.dp(4), p);
                }
            };
            tile.setTag(names);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Fx.dpi(92), Fx.dpi(150));
            lp.rightMargin = Fx.dpi(10);
            tile.setClickable(true);
            tile.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) {
                ed.note.bgStyle = style; ed.changed(); ed.refreshStyle(); for (int k = 0; k < row.getChildCount(); k++) row.getChildAt(k).invalidate(); } });
            row.addView(tile, lp);
        }
        hv.addView(row);
        s.add(hv);
        s.show();
    }

    // ------------------------------------------------------------------ page settings
    static final int[] PAGE_COLORS = {0, 0xFFFFFFFF, 0xFFFFF8E7, 0xFFE3F6EC, 0xFFE3F0FF, 0xFFEDE7FF, 0xFFFFE8EE, 0xFFFFEBDD, 0xFFEFE6D8, 0xFF2B2F36, 0xFF14192B, 0xFF000000};

    static void pageSettings(final EditorScreen ed) {
        final Context c = ed.getContext();
        final Palette pal = ed.pal;
        final Sheets.Sheet s = Sheets.sheet(c, pal, "Page settings");
        s.add(Widgets.text(c, "Scrolling direction", 13.5f, pal.muted, Fx.medium));
        final LinearLayout seg = new LinearLayout(c);
        seg.setBackground(Widgets.round(pal.chip, 22));
        seg.setPadding(Fx.dpi(4), Fx.dpi(4), Fx.dpi(4), Fx.dpi(4));
        final TextView[] opts = new TextView[2];
        String[] names = {"Vertical", "Horizontal"};
        for (int i = 0; i < 2; i++) {
            final boolean vertical = i == 0;
            TextView t = Widgets.text(c, names[i], 15, pal.text, Fx.medium);
            t.setGravity(Gravity.CENTER);
            t.setPadding(0, Fx.dpi(10), 0, Fx.dpi(10));
            opts[i] = t;
            seg.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
            t.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) {
                if (ed.note.vertical == vertical) return;
                ed.note.vertical = vertical; ed.changed(); ed.rebuildPages(); segState(opts, ed, pal); } });
        }
        segState(opts, ed, pal);
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-1, -2);
        sl.topMargin = Fx.dpi(8); sl.bottomMargin = Fx.dpi(16);
        s.body.addView(seg, sl);

        s.add(Widgets.text(c, "Page background colour", 13.5f, pal.muted, Fx.medium));
        HorizontalScrollView hv = new HorizontalScrollView(c);
        hv.setHorizontalScrollBarEnabled(false);
        final LinearLayout colors = new LinearLayout(c);
        colors.setPadding(0, Fx.dpi(8), 0, Fx.dpi(8));
        for (final int col : PAGE_COLORS) colors.addView(swatch(c, ed, col, colors));
        View custom = new View(c) {
            @Override protected void onDraw(Canvas cv) {
                Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
                p.setShader(new android.graphics.SweepGradient(getWidth() / 2f, getHeight() / 2f, new int[]{0xFFFF5252, 0xFFFFEB3B, 0xFF69F0AE, 0xFF40C4FF, 0xFFE040FB, 0xFFFF5252}, null));
                cv.drawCircle(getWidth() / 2f, getHeight() / 2f, getWidth() / 2f - Fx.dp(5), p);
                Icons.draw(cv, Icons.PLUS, getWidth() / 2f, getHeight() / 2f, Fx.dp(20), 0xFFFFFFFF, 0xFFFFFFFF, false);
            }
        };
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(Fx.dpi(46), Fx.dpi(46));
        custom.setContentDescription("Custom colour");
        custom.setClickable(true);
        custom.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { customColor(ed, colors); } });
        colors.addView(custom, cl);
        hv.addView(colors);
        s.add(hv);

        LinearLayout sw = new LinearLayout(c);
        sw.setGravity(Gravity.CENTER_VERTICAL);
        sw.setPadding(0, Fx.dpi(12), 0, 0);
        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(Widgets.text(c, "Adjust color in dark mode", 16, pal.text, Fx.medium));
        TextView sub = Widgets.text(c, "Darkens your chosen colour when the device is in dark mode", 12.5f, pal.muted, Fx.regular);
        sub.setPadding(0, Fx.dpi(2), 0, 0);
        col.addView(sub);
        sw.addView(col, new LinearLayout.LayoutParams(0, -2, 1f));
        Widgets.NeonSwitch ns = new Widgets.NeonSwitch(c, pal, ed.note.adjustDark);
        ns.setListener(new Widgets.NeonSwitch.Listener() { @Override public void onChanged(boolean on) { ed.note.adjustDark = on; ed.changed(); ed.refreshStyle(); } });
        sw.addView(ns);
        s.add(sw);
        s.show();
    }

    private static void segState(TextView[] o, EditorScreen ed, Palette pal) {
        for (int i = 0; i < 2; i++) {
            boolean sel = (i == 0) == ed.note.vertical;
            o[i].setBackground(sel ? Widgets.round(pal.accentContainer, 18) : null);
            o[i].setTextColor(sel ? pal.onChipSel : pal.muted);
        }
    }

    private static View swatch(Context c, final EditorScreen ed, final int col, final LinearLayout parent) {
        final int shown = col == 0 ? PageRenderer.pageColor(blank(ed.note), ed.pal.dark) : col;
        View v = new View(c) {
            @Override protected void onDraw(Canvas cv) {
                Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
                float cx = getWidth() / 2f, cy = getHeight() / 2f, r = getWidth() / 2f - Fx.dp(5);
                p.setColor(shown);
                cv.drawCircle(cx, cy, r, p);
                p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(Fx.dp(1)); p.setColor(ed.pal.divider);
                cv.drawCircle(cx, cy, r, p);
                if (col == 0) { p.setColor(ed.pal.muted); p.setStyle(Paint.Style.FILL); p.setTextAlign(Paint.Align.CENTER); p.setTypeface(Fx.semibold); p.setTextSize(Fx.dp(11)); cv.drawText("Auto", cx, cy + Fx.dp(4), p); }
                if (ed.note.bgColor == col || (col != 0 && (ed.note.bgColor | 0xFF000000) == col)) {
                    p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(Fx.dp(3)); p.setColor(ed.pal.accent);
                    cv.drawCircle(cx, cy, r + Fx.dp(3), p);
                }
            }
        };
        v.setLayoutParams(new LinearLayout.LayoutParams(Fx.dpi(46), Fx.dpi(46)));
        v.setContentDescription(col == 0 ? "Automatic colour" : "Colour");
        v.setClickable(true);
        v.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View x) {
            ed.note.bgColor = col; ed.changed(); ed.refreshStyle();
            for (int i = 0; i < parent.getChildCount(); i++) parent.getChildAt(i).invalidate(); } });
        return v;
    }

    private static Model.Note blank(Model.Note n) { Model.Note b = new Model.Note(); b.adjustDark = n.adjustDark; return b; }

    private static void customColor(final EditorScreen ed, final LinearLayout parent) {
        final Context c = ed.getContext();
        final Sheets.Sheet s = new Sheets.Sheet(c, ed.pal, "Custom colour", true);
        int start = ed.note.bgColor == 0 ? 0xFFFFFFFF : ed.note.bgColor;
        final int[] rgb = {Color.red(start), Color.green(start), Color.blue(start)};
        final View preview = new View(c);
        final Runnable upd = new Runnable() { @Override public void run() {
            preview.setBackground(Widgets.round(Color.rgb(rgb[0], rgb[1], rgb[2]), 16)); } };
        upd.run();
        s.add(preview);
        preview.setLayoutParams(new LinearLayout.LayoutParams(-1, Fx.dpi(56)));
        String[] n = {"Red", "Green", "Blue"};
        for (int i = 0; i < 3; i++) {
            final int k = i;
            LinearLayout r = new LinearLayout(c);
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.addView(Widgets.text(c, n[i], 14, ed.pal.muted, Fx.medium), new LinearLayout.LayoutParams(Fx.dpi(52), -2));
            SeekBar sb = new SeekBar(c);
            sb.setMax(255); sb.setProgress(rgb[i]);
            sb.getProgressDrawable().setTint(ed.pal.accent); sb.getThumb().setTint(ed.pal.accent);
            sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar b, int p, boolean u) { rgb[k] = p; upd.run(); }
                @Override public void onStartTrackingTouch(SeekBar b) { }
                @Override public void onStopTrackingTouch(SeekBar b) { }
            });
            r.addView(sb, new LinearLayout.LayoutParams(0, Fx.dpi(44), 1f));
            s.add(r);
        }
        LinearLayout row = new LinearLayout(c);
        row.setGravity(Gravity.END);
        row.setPadding(0, Fx.dpi(12), 0, 0);
        row.addView(Sheets.button(c, ed.pal, "Apply", true, false, new Runnable() { @Override public void run() {
            ed.note.bgColor = Color.rgb(rgb[0], rgb[1], rgb[2]); ed.changed(); ed.refreshStyle(); s.dismiss();
            for (int i = 0; i < parent.getChildCount(); i++) parent.getChildAt(i).invalidate(); } }));
        s.add(row);
        s.show();
    }

    // ------------------------------------------------------------------ text size / colour
    static void textSize(final EditorScreen ed) {
        final EditorText e = ed.editor();
        if (e == null) return;
        final Context c = ed.getContext();
        final Sheets.Sheet s = new Sheets.Sheet(c, ed.pal, "Text size", true);
        final TextView val = Widgets.text(c, "", 34, ed.pal.text, Fx.semibold);
        val.setGravity(Gravity.CENTER);
        s.add(val);
        final SeekBar sb = new SeekBar(c);
        sb.setMax(56);
        sb.getProgressDrawable().setTint(ed.pal.accent); sb.getThumb().setTint(ed.pal.accent);
        double cur = e.sizeNow();
        sb.setProgress((int) Math.round(cur) - 8);
        val.setText(String.valueOf((int) Math.round(cur)));
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar b, int p, boolean u) { int v = p + 8; val.setText(String.valueOf(v)); if (u) e.setSize(v); }
            @Override public void onStartTrackingTouch(SeekBar b) { }
            @Override public void onStopTrackingTouch(SeekBar b) { }
        });
        s.add(sb);
        LinearLayout row = new LinearLayout(c);
        row.setGravity(Gravity.END);
        row.setPadding(0, Fx.dpi(10), 0, 0);
        row.addView(Sheets.button(c, ed.pal, "Reset", false, false, new Runnable() { @Override public void run() { e.setSize(e.defaultSize); sb.setProgress((int) e.defaultSize - 8); } }));
        row.addView(Widgets.space(c, 8));
        row.addView(Sheets.button(c, ed.pal, "Done", true, false, new Runnable() { @Override public void run() { s.dismiss(); } }));
        s.add(row);
        s.show();
    }

    static void fontPicker(final EditorScreen ed) {
        final EditorText e = ed.editor();
        if (e == null) return;
        final Context c = ed.getContext();
        final Sheets.Sheet s = new Sheets.Sheet(c, ed.pal, "Font", true);
        int cur = e.fontNow();
        for (int i = 0; i < RichText.FONT_NAMES.length; i++) {
            final int idx = i;
            LinearLayout row = new LinearLayout(c);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(Fx.dpi(16), Fx.dpi(10), Fx.dpi(16), Fx.dpi(10));
            row.setBackground(Widgets.round(i == cur ? ed.pal.accentContainer : 0x00000000, 20));
            TextView name = Widgets.text(c, RichText.FONT_NAMES[i], 22, ed.pal.text, Fx.medium);
            name.setTypeface(RichText.fontFace(i));
            row.addView(name, new LinearLayout.LayoutParams(0, -2, 1f));
            TextView sample = Widgets.text(c, "Aa 123", 16, ed.pal.muted, Fx.medium);
            sample.setTypeface(RichText.fontFace(i));
            row.addView(sample);
            row.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { e.setFont(idx); s.dismiss(); } });
            Widgets.press(row);
            s.add(row);
        }
        s.show();
    }

    static final int[] TEXT_COLORS = {0, 0xFFE53935, 0xFFFB8C00, 0xFFF9A825, 0xFF43A047, 0xFF00ACC1, 0xFF1E88E5, 0xFF8E24AA, 0xFFD81B60, 0xFF6D4C41};

    static void textColor(final EditorScreen ed) {
        final EditorText e = ed.editor();
        if (e == null) return;
        final Context c = ed.getContext();
        final Sheets.Sheet s = new Sheets.Sheet(c, ed.pal, "Text colour", true);
        LinearLayout row = new LinearLayout(c);
        row.setGravity(Gravity.CENTER);
        LinearLayout row2 = new LinearLayout(c);
        row2.setGravity(Gravity.CENTER);
        for (int i = 0; i < TEXT_COLORS.length; i++) {
            final int col = TEXT_COLORS[i];
            final int shown = col == 0 ? PageRenderer.inkFor(PageRenderer.pageColor(ed.note, ed.pal.dark)) : col;
            View v = new View(c) {
                @Override protected void onDraw(Canvas cv) {
                    Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
                    p.setColor(shown);
                    float cr = Math.min(getWidth(), getHeight()) / 2f - Fx.dp(6);
                    cv.drawCircle(getWidth() / 2f, getHeight() / 2f, cr, p);
                    p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(Fx.dp(1)); p.setColor(ed.pal.divider);
                    cv.drawCircle(getWidth() / 2f, getHeight() / 2f, cr, p);
                }
            };
            v.setContentDescription(col == 0 ? "Default colour" : "Colour");
            v.setLayoutParams(new LinearLayout.LayoutParams(0, Fx.dpi(52), 1f));
            v.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View x) { e.setColor(col); s.dismiss(); } });
            (i < 5 ? row : row2).addView(v);
        }
        s.add(row);
        s.add(row2);
        s.show();
    }
}
