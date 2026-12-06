package com.neon.notes;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Settings: notes layout, appearance, writing and math, data. */
final class SettingsScreen extends FrameLayout {
    interface Host { void closeSettings(); void importNeon(); void appearanceChanged(); void layoutChanged(); }

    private final NeonApp app;
    private final Palette pal;
    private final Host host;
    private final LinearLayout col;
    private final LinearLayout header;
    private final ScrollView sv;

    SettingsScreen(final Context c, NeonApp app, Palette pal, Host host) {
        super(c);
        this.app = app; this.pal = pal; this.host = host;
        setBackgroundColor(pal.bg);
        sv = new ScrollView(c);
        sv.setVerticalScrollBarEnabled(false);
        sv.setClipToPadding(false);
        col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        sv.addView(col, new ViewGroup.LayoutParams(-1, -2));
        FrameLayout.LayoutParams sl = new FrameLayout.LayoutParams(-1, -1);
        sl.gravity = Gravity.CENTER_HORIZONTAL;
        addView(sv, sl);

        header = new LinearLayout(c);
        header.setGravity(Gravity.CENTER_VERTICAL);
        Widgets.GlassButton back = new Widgets.GlassButton(c, pal, Icons.BACK, 48).desc("Back");
        back.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) { SettingsScreen.this.host.closeSettings(); } });
        header.addView(back);
        TextView t = Widgets.text(c, "Settings", 26, pal.text, Fx.semibold);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(-2, -2);
        tl.leftMargin = Fx.dpi(14);
        header.addView(t, tl);
        addView(header, new LayoutParams(-1, -2, Gravity.TOP));
        build();
        setOnApplyWindowInsetsListener(new OnApplyWindowInsetsListener() {
            @Override public WindowInsets onApplyWindowInsets(View v, WindowInsets w) {
                int[] i = Compat.insets(w);
                header.setPadding(i[0] + Fx.dpi(14), i[1] + Fx.dpi(10), i[2] + Fx.dpi(14), 0);
                int maxW = Fx.dpi(640);
                int avail = getWidth() - i[0] - i[2];
                int side = Math.max(Fx.dpi(16) , (avail - maxW) / 2) ;
                sv.setPadding(i[0] + side, i[1] + Fx.dpi(10 + 48 + 14), i[2] + side, i[3] + Fx.dpi(24));
                return w;
            }
        });
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) { super.onSizeChanged(w, h, ow, oh); requestApplyInsets(); }

    private void section(String title) {
        TextView t = Widgets.text(getContext(), title, 14, pal.accent, Fx.semibold);
        t.setPadding(Fx.dpi(8), Fx.dpi(22), 0, Fx.dpi(8));
        col.addView(t);
    }

    private LinearLayout card() {
        LinearLayout l = new LinearLayout(getContext());
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(Widgets.round(pal.card, 26));
        l.setPadding(Fx.dpi(6), Fx.dpi(6), Fx.dpi(6), Fx.dpi(6));
        col.addView(l);
        return l;
    }

    private void build() {
        final Context c = getContext();
        col.removeAllViews();

        section("Notes layout");
        LinearLayout lay = new LinearLayout(c);
        lay.setOrientation(LinearLayout.HORIZONTAL);
        col.addView(lay);
        final int cur = app.prefs.layout();
        lay.addView(layoutOption(Icons.LAYOUT_PREVIEW, "Preview", "Default", cur == Prefs.LAYOUT_PREVIEW, Prefs.LAYOUT_PREVIEW), new LinearLayout.LayoutParams(0, -2, 1f));
        View sp = new View(c);
        lay.addView(sp, new LinearLayout.LayoutParams(Fx.dpi(12), 1));
        lay.addView(layoutOption(Icons.LAYOUT_CARDS, "Cards", "Swipe to delete", cur == Prefs.LAYOUT_CARDS, Prefs.LAYOUT_CARDS), new LinearLayout.LayoutParams(0, -2, 1f));

        section("Appearance");
        LinearLayout ap = card();
        ap.addView(Widgets.text(c, "Theme", 13.5f, pal.muted, Fx.medium));
        ((LinearLayout.LayoutParams) ap.getChildAt(0).getLayoutParams() == null ? new LinearLayout.LayoutParams(-2, -2) : (LinearLayout.LayoutParams) ap.getChildAt(0).getLayoutParams()).setMargins(Fx.dpi(12), Fx.dpi(10), 0, Fx.dpi(8));
        ap.getChildAt(0).setPadding(Fx.dpi(12), Fx.dpi(10), 0, Fx.dpi(8));
        ap.addView(segmented(new String[]{"System", "Light", "Dark"}, app.prefs.theme(), new IntResult() { @Override public void on(int i) { app.prefs.setTheme(i); host.appearanceChanged(); } }));
        if (Build.VERSION.SDK_INT >= 31) {
            ap.addView(switchRow("Dynamic colour", "Use your wallpaper's system colours", app.prefs.dynamic(), new Widgets.NeonSwitch.Listener() {
                @Override public void onChanged(boolean on) { app.prefs.setDynamic(on); host.appearanceChanged(); } }));
        } else {
            TextView n = Widgets.text(c, "Dynamic colour needs Android 12 or newer. The Neon colours are used instead.", 12.5f, pal.muted, Fx.regular);
            n.setPadding(Fx.dpi(12), Fx.dpi(8), Fx.dpi(12), Fx.dpi(10));
            ap.addView(n);
        }

        section("Writing and math");
        LinearLayout wm = card();
        wm.addView(switchRow("Draw with finger", "Turn off to draw only with a stylus", app.prefs.finger(), new Widgets.NeonSwitch.Listener() {
            @Override public void onChanged(boolean on) { app.prefs.setFinger(on); } }));
        wm.addView(switchRow("Angles in degrees", "sin, cos and tan use degrees instead of radians", app.prefs.degrees(), new Widgets.NeonSwitch.Listener() {
            @Override public void onChanged(boolean on) { app.prefs.setDegrees(on); } }));
        TextView pt = Widgets.text(c, "Result precision", 13.5f, pal.muted, Fx.medium);
        pt.setPadding(Fx.dpi(12), Fx.dpi(12), 0, Fx.dpi(8));
        wm.addView(pt);
        final int[] digits = {4, 6, 8, 10};
        int sel = 2;
        for (int i = 0; i < digits.length; i++) if (digits[i] == app.prefs.digits()) sel = i;
        wm.addView(segmented(new String[]{"4", "6", "8", "10"}, sel, new IntResult() { @Override public void on(int i) { app.prefs.setDigits(digits[i]); } }));
        TextView note = Widgets.text(c, "Math Notes is always on. Type or handwrite an expression followed by = and the result appears. Recognition runs entirely on this device.", 12.5f, pal.muted, Fx.regular);
        note.setPadding(Fx.dpi(12), Fx.dpi(12), Fx.dpi(12), Fx.dpi(8));
        note.setLineSpacing(0, 1.12f);
        wm.addView(note);

        section("Data");
        LinearLayout da = card();
        da.addView(actionRow(Icons.IMPORT, "Import .neon file", "Open a note saved from neon Notes", new Runnable() { @Override public void run() { host.importNeon(); } }));
        TextView auto = Widgets.text(c, "Notes are saved automatically while you write and stay on this device.", 12.5f, pal.muted, Fx.regular);
        auto.setPadding(Fx.dpi(12), Fx.dpi(6), Fx.dpi(12), Fx.dpi(10));
        da.addView(auto);

        section("About");
        LinearLayout ab = card();
        ab.addView(infoRow("neon Notes", "Version 1.0"));
        ab.addView(infoRow("EliteAI", "Iris will arrive in a future update. It will run on your device."));
    }

    interface IntResult { void on(int i); }

    private View layoutOption(int icon, String name, String sub, boolean selected, final int value) {
        Context c = getContext();
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setGravity(Gravity.CENTER_HORIZONTAL);
        GradientDrawable g = Widgets.round(selected ? pal.chipSel : pal.card, 26);
        g.setStroke(Fx.dpi(selected ? 2 : 1), selected ? pal.accent : pal.divider);
        l.setBackground(g);
        l.setPadding(Fx.dpi(10), Fx.dpi(18), Fx.dpi(10), Fx.dpi(16));
        Widgets.GlassButton b = new Widgets.GlassButton(c, pal, icon, 56).flat();
        b.setClickable(false);
        b.setActive(false);
        l.addView(b);
        TextView t = Widgets.text(c, name, 17, selected ? pal.onChipSel : pal.text, Fx.semibold);
        t.setPadding(0, Fx.dpi(6), 0, 0);
        l.addView(t);
        l.addView(Widgets.text(c, sub, 12.5f, selected ? pal.onChipSel : pal.muted, Fx.regular));
        l.setClickable(true);
        Widgets.press(l);
        l.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) {
            if (app.prefs.layout() == value) return;
            app.prefs.setLayout(value); host.layoutChanged(); build(); } });
        return l;
    }

    private View segmented(String[] names, int sel, final IntResult r) {
        Context c = getContext();
        final LinearLayout seg = new LinearLayout(c);
        seg.setBackground(Widgets.round(pal.chip, 22));
        seg.setPadding(Fx.dpi(4), Fx.dpi(4), Fx.dpi(4), Fx.dpi(4));
        final TextView[] ts = new TextView[names.length];
        final int[] cur = {sel};
        for (int i = 0; i < names.length; i++) {
            final int idx = i;
            TextView t = Widgets.text(c, names[i], 15, pal.text, Fx.medium);
            t.setGravity(Gravity.CENTER);
            t.setPadding(0, Fx.dpi(10), 0, Fx.dpi(10));
            ts[i] = t;
            seg.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
            t.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) {
                if (cur[0] == idx) return; cur[0] = idx; paintSeg(ts, idx); r.on(idx); } });
        }
        paintSeg(ts, sel);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(Fx.dpi(8), 0, Fx.dpi(8), Fx.dpi(8));
        seg.setLayoutParams(lp);
        return seg;
    }

    private void paintSeg(TextView[] ts, int sel) {
        for (int i = 0; i < ts.length; i++) {
            ts[i].setBackground(i == sel ? Widgets.round(pal.accentContainer, 18) : null);
            ts[i].setTextColor(i == sel ? pal.onChipSel : pal.muted);
        }
    }

    private View switchRow(String title, String sub, boolean on, Widgets.NeonSwitch.Listener l) {
        Context c = getContext();
        LinearLayout r = new LinearLayout(c);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(Fx.dpi(12), Fx.dpi(12), Fx.dpi(12), Fx.dpi(12));
        LinearLayout t = new LinearLayout(c);
        t.setOrientation(LinearLayout.VERTICAL);
        t.addView(Widgets.text(c, title, 16.5f, pal.text, Fx.medium));
        TextView s = Widgets.text(c, sub, 12.5f, pal.muted, Fx.regular);
        s.setPadding(0, Fx.dpi(2), 0, 0);
        t.addView(s);
        r.addView(t, new LinearLayout.LayoutParams(0, -2, 1f));
        Widgets.NeonSwitch sw = new Widgets.NeonSwitch(c, pal, on);
        sw.setListener(l);
        r.addView(sw);
        return r;
    }

    private View actionRow(int icon, String title, String sub, final Runnable run) {
        Context c = getContext();
        LinearLayout r = new LinearLayout(c);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(Fx.dpi(8), Fx.dpi(8), Fx.dpi(8), Fx.dpi(8));
        Widgets.GlassButton b = new Widgets.GlassButton(c, pal, icon, 44).flat();
        b.setClickable(false);
        r.addView(b);
        LinearLayout t = new LinearLayout(c);
        t.setOrientation(LinearLayout.VERTICAL);
        t.addView(Widgets.text(c, title, 16.5f, pal.text, Fx.medium));
        TextView s = Widgets.text(c, sub, 12.5f, pal.muted, Fx.regular);
        s.setPadding(0, Fx.dpi(2), 0, 0);
        t.addView(s);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0, -2, 1f);
        tl.leftMargin = Fx.dpi(8);
        r.addView(t, tl);
        r.setClickable(true);
        Widgets.press(r);
        r.setOnClickListener(new OnClickListener() { @Override public void onClick(View v) { run.run(); } });
        return r;
    }

    private View infoRow(String title, String sub) {
        Context c = getContext();
        LinearLayout t = new LinearLayout(c);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setPadding(Fx.dpi(12), Fx.dpi(12), Fx.dpi(12), Fx.dpi(12));
        t.addView(Widgets.text(c, title, 16.5f, pal.text, Fx.medium));
        TextView s = Widgets.text(c, sub, 12.5f, pal.muted, Fx.regular);
        s.setPadding(0, Fx.dpi(2), 0, 0);
        t.addView(s);
        return t;
    }
}
