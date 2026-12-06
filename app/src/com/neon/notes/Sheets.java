package com.neon.notes;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Bottom sheets, confirm dialogs and option rows in the Neon style. */
final class Sheets {
    private Sheets() { }

    static final class Sheet {
        final Dialog dialog;
        final LinearLayout body;
        final Palette pal;
        final Context ctx;

        Sheet(Context c, Palette pal, String title, boolean center) {
            this.ctx = c; this.pal = pal;
            dialog = new Dialog(c, android.R.style.Theme_Translucent_NoTitleBar);
            Window w = dialog.getWindow();
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            w.setDimAmount(0.45f);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            final FrameLayout root = new FrameLayout(c);
            root.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { dismiss(); } });
            boolean wide = c.getResources().getConfiguration().screenWidthDp >= 600;
            final LinearLayout card = new LinearLayout(c);
            card.setOrientation(LinearLayout.VERTICAL);
            float r = 28;
            android.graphics.drawable.GradientDrawable bg = Widgets.round(pal.sheet, r);
            if (!(wide || center)) bg.setCornerRadii(new float[]{Fx.dp(r), Fx.dp(r), Fx.dp(r), Fx.dp(r), 0, 0, 0, 0});
            card.setBackground(bg);
            card.setClickable(true);
            card.setPadding(Fx.dpi(20), Fx.dpi(18), Fx.dpi(20), Fx.dpi(20));
            int maxW = wide || center ? Math.min(Fx.dpi(460), c.getResources().getDisplayMetrics().widthPixels - Fx.dpi(32)) : ViewGroup.LayoutParams.MATCH_PARENT;
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(maxW, ViewGroup.LayoutParams.WRAP_CONTENT, wide || center ? Gravity.CENTER : Gravity.BOTTOM);
            if (wide || center) { lp.leftMargin = lp.rightMargin = Fx.dpi(16); }
            ScrollView sv = new ScrollView(c);
            sv.setVerticalScrollBarEnabled(false);
            body = new LinearLayout(c);
            body.setOrientation(LinearLayout.VERTICAL);
            if (title != null) {
                TextView t = Widgets.text(c, title, 20, pal.text, Fx.semibold);
                t.setPadding(0, 0, 0, Fx.dpi(12));
                card.addView(t);
            }
            sv.addView(body);
            card.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            root.addView(card, lp);
            card.setPadding(card.getPaddingLeft(), card.getPaddingTop(), card.getPaddingRight(), card.getPaddingBottom() + (wide || center ? 0 : Fx.dpi(16)));
            dialog.setContentView(root);
            this.card = card;
        }

        private final View card;

        void show() {
            dialog.show();
            card.setTranslationY(Fx.dp(80));
            card.setAlpha(0f);
            card.animate().translationY(0).alpha(1f).setDuration(320).setInterpolator(Fx.EMPHASIZED).start();
        }

        void dismiss() {
            try { dialog.dismiss(); } catch (Exception ignored) { }
        }

        void add(View v) { body.addView(v); }

        /** An option row: icon, label, optional subtitle. */
        View row(int icon, String label, String sub, final Runnable onClick, boolean danger) {
            LinearLayout r = new LinearLayout(ctx);
            r.setOrientation(LinearLayout.HORIZONTAL);
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPadding(Fx.dpi(8), Fx.dpi(10), Fx.dpi(8), Fx.dpi(10));
            r.setBackground(Widgets.round(0x00000000, 16));
            if (icon >= 0) {
                Widgets.GlassButton g = new Widgets.GlassButton(ctx, pal, icon, 40).flat();
                g.setClickable(false);
                g.setActive(false);
                r.addView(g);
            }
            LinearLayout col = new LinearLayout(ctx);
            col.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            cl.leftMargin = Fx.dpi(icon >= 0 ? 12 : 4);
            TextView t = Widgets.text(ctx, label, 16.5f, danger ? pal.danger : pal.text, Fx.medium);
            col.addView(t);
            if (sub != null) { TextView s = Widgets.text(ctx, sub, 12.5f, pal.muted, Fx.regular); s.setPadding(0, Fx.dpi(2), 0, 0); col.addView(s); }
            r.addView(col, cl);
            if (onClick != null) {
                r.setClickable(true);
                Widgets.press(r);
                r.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { dismiss(); onClick.run(); } });
            }
            body.addView(r);
            return r;
        }
    }

    /** Compact Samsung-Notes-style popup menu anchored under a button, drawn as live liquid glass. */
    static final class Popover {
        final Dialog dialog;
        private final Context ctx;
        private final Palette pal;
        private final View anchor;
        private final FrameLayout root;
        private final Widgets.FrostPanel panel;

        Popover(Context c, Palette pal, View source, View anchor) {
            this.ctx = c; this.pal = pal; this.anchor = anchor;
            dialog = new Dialog(c, android.R.style.Theme_Translucent_NoTitleBar);
            Window w = dialog.getWindow();
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            w.setDimAmount(0.12f);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            root = new FrameLayout(c);
            root.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { dismiss(); } });
            panel = new Widgets.FrostPanel(c, pal, source, 26);
            panel.setPadding(Fx.dpi(8), Fx.dpi(8), Fx.dpi(8), Fx.dpi(8));
            panel.setClickable(true);
            panel.setVisibility(View.INVISIBLE);
            int pw = Math.min(Fx.dpi(252), c.getResources().getDisplayMetrics().widthPixels - Fx.dpi(24));
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(pw, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
            root.addView(panel, lp);
            dialog.setContentView(root);
        }

        void dismiss() {
            try { dialog.dismiss(); } catch (Exception ignored) { }
        }

        void show() {
            dialog.show();
            root.post(new Runnable() {
                @Override public void run() {
                    int[] ro = new int[2], an = new int[2];
                    root.getLocationOnScreen(ro);
                    anchor.getLocationOnScreen(an);
                    FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) panel.getLayoutParams();
                    lp.topMargin = Math.max(0, an[1] + anchor.getHeight() - ro[1] + Fx.dpi(6));
                    lp.rightMargin = Math.max(Fx.dpi(8), (ro[0] + root.getWidth()) - (an[0] + anchor.getWidth()));
                    panel.setLayoutParams(lp);
                    panel.setPivotX(lp.width);
                    panel.setPivotY(0f);
                    panel.setScaleX(0.84f);
                    panel.setScaleY(0.84f);
                    panel.setAlpha(0f);
                    panel.setVisibility(View.VISIBLE);
                    panel.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(300).setInterpolator(Fx.SPRING).withEndAction(new Runnable() {
                        @Override public void run() { panel.invalidate(); }
                    }).start();
                }
            });
        }

        /** A compact text row with an optional small trailing hint. */
        void row(String label, String trailing, final Runnable onClick) {
            final LinearLayout r = new LinearLayout(ctx);
            r.setOrientation(LinearLayout.HORIZONTAL);
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPadding(Fx.dpi(14), 0, Fx.dpi(14), 0);
            final android.graphics.drawable.GradientDrawable bg = Widgets.round(0x00000000, 16);
            r.setBackground(bg);
            r.addView(Widgets.text(ctx, label, 16, pal.text, Fx.medium), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            if (trailing != null) r.addView(Widgets.text(ctx, trailing, 12.5f, pal.muted, Fx.regular));
            r.setClickable(true);
            r.setOnTouchListener(new View.OnTouchListener() {
                @Override public boolean onTouch(View v, android.view.MotionEvent e) {
                    int m = e.getActionMasked();
                    if (m == android.view.MotionEvent.ACTION_DOWN) bg.setColor(Fx.alpha(pal.text, 0.12f));
                    else if (m == android.view.MotionEvent.ACTION_UP || m == android.view.MotionEvent.ACTION_CANCEL) bg.setColor(0x00000000);
                    return false;
                }
            });
            r.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { dismiss(); onClick.run(); } });
            panel.addView(r, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Fx.dpi(44)));
        }

        /** Thin dashed separator between groups of rows. */
        void divider() {
            final android.graphics.Paint dp = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            dp.setStyle(android.graphics.Paint.Style.STROKE);
            dp.setStrokeWidth(Fx.dp(1f));
            dp.setColor(Fx.alpha(pal.text, 0.22f));
            dp.setPathEffect(new android.graphics.DashPathEffect(new float[]{Fx.dp(3f), Fx.dp(3f)}, 0f));
            View d = new View(ctx) {
                @Override protected void onDraw(android.graphics.Canvas c) {
                    float y = getHeight() / 2f;
                    c.drawLine(0f, y, getWidth(), y, dp);
                }
            };
            LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Fx.dpi(9));
            dl.setMargins(Fx.dpi(6), 0, Fx.dpi(6), 0);
            panel.addView(d, dl);
        }

        /** A row of round icon actions, spread evenly. */
        void icon(LinearLayout row, int icon, boolean active, boolean filled, String desc, final Runnable onClick) {
            Widgets.GlassButton g = new Widgets.GlassButton(ctx, pal, icon, 44).flat().desc(desc);
            g.filledIcon = filled;
            g.setActive(active);
            g.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { dismiss(); onClick.run(); } });
            row.addView(g, new LinearLayout.LayoutParams(0, Fx.dpi(44), 1f));
        }

        LinearLayout iconRow() {
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER);
            panel.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Fx.dpi(48)));
            return row;
        }
    }

    static Sheet sheet(Context c, Palette p, String title) { return new Sheet(c, p, title, false); }

    static void confirm(Context c, Palette p, String title, String msg, String ok, boolean destructive, final Runnable yes) {
        final Sheet s = new Sheet(c, p, title, true);
        TextView m = Widgets.text(c, msg, 15, p.muted, Fx.regular);
        m.setLineSpacing(0, 1.15f);
        m.setPadding(0, 0, 0, Fx.dpi(18));
        s.add(m);
        LinearLayout row = new LinearLayout(c);
        row.setGravity(Gravity.END);
        row.addView(button(c, p, "Cancel", false, false, new Runnable() { @Override public void run() { s.dismiss(); } }));
        row.addView(Widgets.space(c, 8));
        row.addView(button(c, p, ok, true, destructive, new Runnable() { @Override public void run() { s.dismiss(); yes.run(); } }));
        s.add(row);
        s.show();
    }

    static void message(Context c, Palette p, String title, String msg) {
        final Sheet s = new Sheet(c, p, title, true);
        TextView m = Widgets.text(c, msg, 15, p.muted, Fx.regular);
        m.setLineSpacing(0, 1.15f);
        m.setPadding(0, 0, 0, Fx.dpi(16));
        s.add(m);
        LinearLayout row = new LinearLayout(c);
        row.setGravity(Gravity.END);
        row.addView(button(c, p, "OK", true, false, new Runnable() { @Override public void run() { s.dismiss(); } }));
        s.add(row);
        s.show();
    }

    static TextView button(Context c, Palette p, String label, boolean primary, boolean danger, final Runnable r) {
        TextView t = Widgets.text(c, label, 15.5f, primary ? (danger ? 0xFFFFFFFF : p.onAccent) : p.text, Fx.semibold);
        t.setGravity(Gravity.CENTER);
        t.setPadding(Fx.dpi(20), Fx.dpi(11), Fx.dpi(20), Fx.dpi(11));
        t.setBackground(Widgets.round(primary ? (danger ? p.danger : p.accent) : p.chip, 22));
        t.setClickable(true);
        Widgets.press(t);
        t.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { r.run(); } });
        return t;
    }

    interface TextResult { void onText(String s); }

    static void input(Context c, Palette p, String title, String hint, String initial, final TextResult res) {
        final Sheet s = new Sheet(c, p, title, true);
        final android.widget.EditText e = new android.widget.EditText(c);
        e.setText(initial);
        e.setHint(hint);
        e.setSingleLine(true);
        e.setTextColor(p.text);
        e.setHintTextColor(p.muted);
        e.setTypeface(Fx.medium);
        e.setBackground(Widgets.round(p.chip, 16));
        e.setPadding(Fx.dpi(16), Fx.dpi(12), Fx.dpi(16), Fx.dpi(12));
        s.add(e);
        s.add(Widgets.space(c, 12));
        LinearLayout row = new LinearLayout(c);
        row.setGravity(Gravity.END);
        row.addView(button(c, p, "Cancel", false, false, new Runnable() { @Override public void run() { s.dismiss(); } }));
        row.addView(Widgets.space(c, 8));
        row.addView(button(c, p, "OK", true, false, new Runnable() { @Override public void run() { String t = e.getText().toString().trim(); s.dismiss(); if (!t.isEmpty()) res.onText(t); } }));
        s.add(row);
        s.show();
        e.requestFocus();
        s.dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
    }
}
