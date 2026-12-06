package com.neon.notes;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Small custom controls shared across screens. */
final class Widgets {
    private Widgets() { }

    /** Frosted-glass backdrop: a heavily down-sampled copy of the view behind, scaled back up (cheap, soft blur). */
    static final class Frost {
        private static final int DS = 14;
        private Bitmap small;
        private Canvas sc;
        private final Paint bp = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        private final int[] a = new int[2], b = new int[2];

        void draw(Canvas c, View self, View src, RectF rect, float rad, int bg) {
            int w = self.getWidth(), h = self.getHeight();
            if (src == null || w <= 0 || h <= 0 || src.getWidth() == 0) return;
            int dw = Math.max(2, w / DS), dh = Math.max(2, h / DS);
            if (small == null || small.getWidth() != dw || small.getHeight() != dh) {
                small = Bitmap.createBitmap(dw, dh, Bitmap.Config.ARGB_8888);
                sc = new Canvas(small);
            }
            self.getLocationInWindow(a);
            src.getLocationInWindow(b);
            small.eraseColor(bg);
            sc.save();
            sc.scale(dw / (float) w, dh / (float) h);
            sc.translate(b[0] - a[0], b[1] - a[1]);
            try { src.draw(sc); } catch (RuntimeException ignored) { }
            sc.restore();
            Path clip = new Path();
            clip.addRoundRect(rect, rad, rad, Path.Direction.CW);
            c.save();
            c.clipPath(clip);
            c.drawBitmap(small, null, new RectF(0, 0, w, h), bp);
            c.restore();
        }
    }

    /** Semi-transparent frosted pill (used for the search bar). */
    static final class FrostPill extends FrameLayout {
        private final Palette pal;
        private final View source;
        private final float radius;
        private final Frost frost = new Frost();
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final android.view.ViewTreeObserver.OnScrollChangedListener sl = new android.view.ViewTreeObserver.OnScrollChangedListener() {
            @Override public void onScrollChanged() { invalidate(); }
        };

        FrostPill(Context c, Palette pal, View source, float radiusDp) {
            super(c);
            this.pal = pal; this.source = source; this.radius = Fx.dp(radiusDp);
            setWillNotDraw(false);
        }

        @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); getViewTreeObserver().addOnScrollChangedListener(sl); }
        @Override protected void onDetachedFromWindow() { super.onDetachedFromWindow(); getViewTreeObserver().removeOnScrollChangedListener(sl); }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            RectF r = new RectF(1f, 1f, w - 1f, h - 1f);
            frost.draw(c, this, source, r, radius, pal.bg);
            p.setStyle(Paint.Style.FILL);
            p.setShader(null);
            p.setColor(pal.dark ? 0x55202226 : 0x77FFFFFF);
            c.drawRoundRect(r, radius, radius, p);
            p.setShader(new LinearGradient(0, r.top, 0, r.bottom, pal.dark ? 0x26FFFFFF : 0x66FFFFFF, 0x00000000, Shader.TileMode.CLAMP));
            c.drawRoundRect(r, radius, radius, p);
            p.setShader(new LinearGradient(r.left, r.top, r.right, r.bottom, pal.rimHi, pal.rimLo, Shader.TileMode.CLAMP));
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Fx.dp(1.2f));
            c.drawRoundRect(r, radius, radius, p);
            p.setShader(null);
        }
    }

    /** Liquid highlight: a soft specular blob that follows the finger inside a rounded rect. */
    static void glint(Canvas c, Paint p, RectF rect, float rad, float tx, float ty, float amount, boolean dark) {
        if (amount <= 0.01f) return;
        float gr = Math.max(rect.width(), rect.height()) * 0.75f;
        int a = (int) ((dark ? 0x58 : 0x90) * Math.min(1f, amount));
        p.setStyle(Paint.Style.FILL);
        p.setShader(new RadialGradient(tx, ty, gr, (a << 24) | 0xFFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
        c.drawRoundRect(rect, rad, rad, p);
        p.setShader(null);
    }

    /** Liquid-glass circular (or pill) button with a spring press response. */
    static class GlassButton extends View {
        int icon;
        boolean filledIcon, active, flat, pill;
        final Palette pal;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float press, tx = -1, ty = -1;
        private ValueAnimator pa;
        private String label;
        View frostSrc;
        private Frost frost;

        GlassButton(Context c, Palette pal, int icon, float sizeDp) {
            super(c);
            this.pal = pal;
            this.icon = icon;
            setLayoutParams(new LinearLayout.LayoutParams(Fx.dpi(sizeDp), Fx.dpi(sizeDp)));
            setClickable(true);
            setFocusable(true);
        }

        GlassButton flat() { flat = true; return this; }
        GlassButton desc(String s) { setContentDescription(s); return this; }
        void setIcon(int i) { icon = i; invalidate(); }
        void setActive(boolean a) { active = a; invalidate(); }
        void setLabel(String s) { label = s; invalidate(); }
        GlassButton frosted(View source) { frostSrc = source; frost = new Frost(); return this; }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (!isEnabled()) return false;
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN || e.getActionMasked() == MotionEvent.ACTION_MOVE) { tx = e.getX(); ty = e.getY(); if (press > 0) invalidate(); }
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: anim(1f); break;
                case MotionEvent.ACTION_UP: anim(0f); if (isInside(e)) performClick(); break;
                case MotionEvent.ACTION_CANCEL: anim(0f); break;
                case MotionEvent.ACTION_MOVE: if (!isInside(e)) anim(0f); break;
                default: break;
            }
            return true;
        }

        private boolean isInside(MotionEvent e) { return e.getX() >= -20 && e.getY() >= -20 && e.getX() <= getWidth() + 20 && e.getY() <= getHeight() + 20; }

        private void anim(float to) {
            if (pa != null) pa.cancel();
            pa = Fx.animate(press, to, to > press ? 120 : 380, to > press ? Fx.STANDARD : Fx.SPRING, new Fx.Frame() {
                @Override public void apply(float v) { press = v; invalidate(); }
            }, null);
        }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), cx = w / 2, cy = h / 2;
            float sc = 1f - 0.1f * press;
            float nx = tx < 0 ? 0 : Math.max(-1f, Math.min(1f, (tx - cx) / (w / 2f))), ny = ty < 0 ? 0 : Math.max(-1f, Math.min(1f, (ty - cy) / (h / 2f)));
            c.save();
            // jelly: the glass leans toward the finger and squashes a little along that direction
            c.translate(nx * press * Fx.dp(2.2f), ny * press * Fx.dp(2.2f));
            c.scale(sc * (1f + 0.05f * press * Math.abs(ny)), sc * (1f + 0.05f * press * Math.abs(nx)), cx, cy);
            float r = Math.min(w, h) / 2f - 1.5f;
            RectF rect = new RectF(cx - (pill ? w / 2f - 1.5f : r), cy - r, cx + (pill ? w / 2f - 1.5f : r), cy + r);
            if (!flat || active) {
                if (frost != null && !active) frost.draw(c, this, frostSrc, rect, r, pal.bg);
                p.setStyle(Paint.Style.FILL);
                p.setShader(null);
                p.setColor(active ? pal.accentContainer : (frost != null ? (pal.dark ? 0x55202226 : 0x77FFFFFF) : pal.glass));
                c.drawRoundRect(rect, r, r, p);
                if (!flat) {
                    p.setShader(new LinearGradient(0, rect.top, 0, rect.bottom, pal.dark ? 0x22FFFFFF : 0x55FFFFFF, 0x00000000, Shader.TileMode.CLAMP));
                    c.drawRoundRect(rect, r, r, p);
                    p.setShader(new LinearGradient(rect.left, rect.top, rect.right, rect.bottom, pal.rimHi, pal.rimLo, Shader.TileMode.CLAMP));
                    p.setStyle(Paint.Style.STROKE);
                    p.setStrokeWidth(Fx.dp(1.2f));
                    c.drawRoundRect(rect, r, r, p);
                }
            }
            if (press > 0 && flat) {
                p.setShader(null); p.setStyle(Paint.Style.FILL); p.setColor(Fx.alpha(pal.text, 0.10f * press));
                c.drawRoundRect(rect, r, r, p);
            }
            if (press > 0) glint(c, p, rect, r, tx < 0 ? cx : tx, ty < 0 ? cy : ty, press, pal.dark);
            float is = Math.min(w, h) * (label != null ? 0.40f : 0.46f);
            int hi = active ? pal.accent : pal.iconHi, lo = active ? Fx.mix(pal.accent, pal.text, 0.25f) : pal.iconLo;
            if (!isEnabled()) { hi = Fx.alpha(hi, 0.35f); lo = Fx.alpha(lo, 0.35f); }
            Icons.draw(c, icon, cx, label != null ? cy - h * 0.08f : cy, is, hi, lo, filledIcon);
            if (label != null) {
                p.setShader(null); p.setStyle(Paint.Style.FILL); p.setColor(active ? pal.accent : pal.muted);
                p.setTypeface(Fx.medium); p.setTextSize(Fx.dp(9.5f)); p.setTextAlign(Paint.Align.CENTER);
                c.drawText(label, cx, h - Fx.dp(5f), p);
            }
            c.restore();
        }
    }

    /** The EliteAI entry point: the supplied logo inside a round glass button. */
    static class EliteButton extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Bitmap logo;
        private final Palette pal;
        private float press, sheen;
        private ValueAnimator pa, sa;

        EliteButton(Context c, Palette pal, float sizeDp) {
            super(c);
            this.pal = pal;
            setLayoutParams(new FrameLayout.LayoutParams(Fx.dpi(sizeDp), Fx.dpi(sizeDp)));
            Bitmap b = null;
            try { b = BitmapFactory.decodeResource(c.getResources(), R.drawable.elite_ai_logo); } catch (Exception ignored) { }
            logo = b;
            setClickable(true);
            setContentDescription("EliteAI");
            setElevation(Fx.dp(6));
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: to(1f); break;
                case MotionEvent.ACTION_UP: to(0f); performClick(); break;
                case MotionEvent.ACTION_CANCEL: to(0f); break;
                default: break;
            }
            return true;
        }

        /** Plays the light sweep once (on press, and when the button first appears). */
        void shimmer() {
            if (sa != null) sa.cancel();
            sa = Fx.animate(0f, 1f, 700, Fx.STANDARD, new Fx.Frame() { @Override public void apply(float x) { sheen = x; invalidate(); } }, null);
        }

        @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); postDelayed(new Runnable() { @Override public void run() { if (isAttachedToWindow()) shimmer(); } }, 500); }

        private void to(float v) {
            if (v > 0.5f) shimmer();
            if (pa != null) pa.cancel();
            pa = Fx.animate(press, v, v > press ? 110 : 360, v > press ? Fx.STANDARD : Fx.SPRING, new Fx.Frame() {
                @Override public void apply(float x) { press = x; invalidate(); }
            }, null);
        }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), r = Math.min(w, h) / 2f - Fx.dp(1.5f);
            c.save();
            float sc = 1f - 0.1f * press;
            c.scale(sc, sc, w / 2, h / 2);
            p.setStyle(Paint.Style.FILL);
            p.setColor(0xFF000000);
            c.drawCircle(w / 2, h / 2, r, p);
            if (logo != null) {
                Path clip = new Path();
                clip.addCircle(w / 2, h / 2, r - Fx.dp(1), Path.Direction.CW);
                c.save();
                c.clipPath(clip);
                c.drawBitmap(logo, null, new RectF(w / 2 - r, h / 2 - r, w / 2 + r, h / 2 + r), p);
                c.restore();
            }
            if (sheen > 0f && sheen < 1f) {
                // one soft light band glides across the logo
                float x = -w * 0.4f + sheen * w * 1.8f;
                Path clip2 = new Path();
                clip2.addCircle(w / 2, h / 2, r - Fx.dp(1), Path.Direction.CW);
                c.save();
                c.clipPath(clip2);
                p.setStyle(Paint.Style.FILL);
                p.setShader(new LinearGradient(x - w * 0.3f, 0, x + w * 0.3f, h * 0.4f, new int[]{0x00FFFFFF, 0x55FFFFFF, 0x00FFFFFF}, null, Shader.TileMode.CLAMP));
                c.drawRect(0, 0, w, h, p);
                p.setShader(null);
                c.restore();
            }
            p.setShader(new LinearGradient(0, 0, w, h, 0x99FFFFFF, 0x11FFFFFF, Shader.TileMode.CLAMP));
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Fx.dp(1.3f));
            c.drawCircle(w / 2, h / 2, r, p);
            p.setShader(null);
            c.restore();
        }
    }

    /** iOS-style switch with a spring knob. */
    static class NeonSwitch extends View {
        private boolean on;
        private float t;
        private final Palette pal;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private Listener l;
        interface Listener { void onChanged(boolean on); }

        NeonSwitch(Context c, Palette pal, boolean on) {
            super(c);
            this.pal = pal; this.on = on; this.t = on ? 1 : 0;
            setLayoutParams(new LinearLayout.LayoutParams(Fx.dpi(52), Fx.dpi(32)));
            setClickable(true);
            setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) { set(!NeonSwitch.this.on, true); }
            });
        }

        void setListener(Listener l) { this.l = l; }
        boolean isOn() { return on; }

        void set(boolean v, boolean notify) {
            on = v;
            Fx.animate(t, v ? 1 : 0, 420, Fx.SPRING, new Fx.Frame() { @Override public void apply(float x) { t = x; invalidate(); } }, null);
            if (notify && l != null) l.onChanged(v);
        }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            p.setStyle(Paint.Style.FILL);
            p.setColor(Fx.mix(pal.chip, pal.accent, Fx.clamp(t, 0, 1)));
            c.drawRoundRect(new RectF(0, 0, w, h), h / 2, h / 2, p);
            float kr = h / 2f - Fx.dp(4) + Fx.dp(1.5f) * Fx.clamp(t, 0, 1);
            float kx = Fx.lerp(h / 2f, w - h / 2f, t);
            p.setColor(on ? pal.onAccent : (pal.dark ? 0xFFD0D0D6 : 0xFFFFFFFF));
            c.drawCircle(kx, h / 2f, kr, p);
        }
    }

    // ---- text helpers
    static TextView text(Context c, String s, float sp, int color, Typeface tf) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setTypeface(tf);
        t.setIncludeFontPadding(false);
        return t;
    }

    static TextView label(Context c, Palette p, String s, float sp) { return text(c, s, sp, p.text, Fx.medium); }

    static LinearLayout.LayoutParams lp(int w, int h) { return new LinearLayout.LayoutParams(w, h); }

    static View space(Context c, float widthDp) { View v = new View(c); v.setLayoutParams(new LinearLayout.LayoutParams(Fx.dpi(widthDp), Fx.dpi(widthDp))); return v; }

    static View flexSpace(Context c) {
        View v = new View(c);
        v.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
        return v;
    }

    /** A rounded, optionally tinted background drawable made without XML. */
    static android.graphics.drawable.GradientDrawable round(int color, float radiusDp) {
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(Fx.dp(radiusDp));
        return g;
    }

    static void press(final View v) {
        v.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View view, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN: view.animate().scaleX(0.96f).scaleY(0.96f).setDuration(100).start(); break;
                    case MotionEvent.ACTION_UP: case MotionEvent.ACTION_CANCEL:
                        view.animate().scaleX(1f).scaleY(1f).setDuration(300).setInterpolator(Fx.SPRING).start(); break;
                    default: break;
                }
                return false;
            }
        });
    }
}
