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

    /**
     * Live frosted-glass backdrop: the view behind is re-captured at low resolution on every draw, run through a
     * multi-pass box blur (a close match for a gaussian), saturated and slightly magnified like a thick lens.
     */
    static final class Frost {
        private static final int DS = 8, PASSES = 3, RADIUS = 2;
        private Bitmap small;
        private Canvas sc;
        private int[] px, tmp;
        private final Paint bp = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        private final int[] a = new int[2], b = new int[2];
        private final Path clip = new Path();
        private final RectF dst = new RectF();

        Frost() {
            android.graphics.ColorMatrix m = new android.graphics.ColorMatrix();
            m.setSaturation(1.5f);
            bp.setColorFilter(new android.graphics.ColorMatrixColorFilter(m));
        }

        void draw(Canvas c, View self, View src, RectF rect, float rad, int bg) { draw(c, self, src, rect, rad, bg, 1.04f); }

        private GpuBlur gpu;
        private boolean gpuFailed;

        void draw(Canvas c, View self, View src, RectF rect, float rad, int bg, float lens) {
            int w = self.getWidth(), h = self.getHeight();
            if (src == null || w <= 0 || h <= 0 || src.getWidth() == 0) return;
            self.getLocationOnScreen(a);
            src.getLocationOnScreen(b);
            clip.reset();
            clip.addRoundRect(rect, rad, rad, Path.Direction.CW);
            // Android 12+: real GPU backdrop blur (RenderEffect) of the live view behind, every frame
            if (android.os.Build.VERSION.SDK_INT >= 31 && !gpuFailed && c.isHardwareAccelerated()) {
                int sv = c.save();
                try {
                    if (gpu == null) gpu = new GpuBlur();
                    c.clipPath(clip);
                    c.scale(lens, lens, w / 2f, h / 2f);
                    gpu.draw(c, src, a, b, w, h, bg);
                    return;
                } catch (RuntimeException e) {
                    gpuFailed = true;
                } finally {
                    c.restoreToCount(sv);
                }
            }
            int dw = Math.max(2, w / DS), dh = Math.max(2, h / DS);
            if (small == null || small.getWidth() != dw || small.getHeight() != dh) {
                small = Bitmap.createBitmap(dw, dh, Bitmap.Config.ARGB_8888);
                sc = new Canvas(small);
                px = new int[dw * dh];
                tmp = new int[dw * dh];
            }
            small.eraseColor(bg);
            sc.save();
            sc.scale(dw / (float) w, dh / (float) h);
            sc.translate(b[0] - a[0], b[1] - a[1]);
            try { src.draw(sc); } catch (RuntimeException ignored) { }
            sc.restore();
            blur(dw, dh);
            c.save();
            c.clipPath(clip);
            c.scale(lens, lens, w / 2f, h / 2f);
            dst.set(0, 0, w, h);
            c.drawBitmap(small, null, dst, bp);
            c.restore();
        }

        /** GPU blur + saturation (Android 12+). Records the source view into a RenderNode that carries the effect. */
        private static final class GpuBlur {
            private android.graphics.RenderNode node;
            private int effW = -1, effH = -1;

            void draw(Canvas c, View src, int[] a, int[] b, int w, int h, int bg) {
                float sigma = Fx.dp(11f);
                int pad = Math.round(sigma * 2.5f);
                int nw = w + pad * 2, nh = h + pad * 2;
                if (node == null) {
                    node = new android.graphics.RenderNode("neonFrost");
                    android.graphics.ColorMatrix m = new android.graphics.ColorMatrix();
                    m.setSaturation(1.7f);
                    android.graphics.RenderEffect blur = android.graphics.RenderEffect.createBlurEffect(sigma, sigma, Shader.TileMode.CLAMP);
                    android.graphics.RenderEffect sat = android.graphics.RenderEffect.createColorFilterEffect(new android.graphics.ColorMatrixColorFilter(m));
                    node.setRenderEffect(android.graphics.RenderEffect.createChainEffect(sat, blur));
                }
                node.setPosition(0, 0, nw, nh);
                Canvas rc = node.beginRecording(nw, nh);
                try {
                    rc.drawColor(bg);
                    // place the source so the glass' own screen rectangle (plus padding) lines up with the node
                    rc.translate(pad + b[0] - a[0], pad + b[1] - a[1]);
                    rc.clipRect(a[0] - b[0] - pad, a[1] - b[1] - pad, a[0] - b[0] - pad + nw, a[1] - b[1] - pad + nh);
                    src.draw(rc);
                } finally {
                    node.endRecording();
                }
                c.save();
                c.translate(-pad, -pad);
                c.drawRenderNode(node);
                c.restore();
            }
        }

        private void blur(int w, int h) {
            small.getPixels(px, 0, w, 0, 0, w, h);
            for (int i = 0; i < PASSES; i++) {
                pass(px, tmp, w, h, true);
                pass(tmp, px, w, h, false);
            }
            small.setPixels(px, 0, w, 0, 0, w, h);
        }

        /** One sliding-window box blur pass along rows (horizontal) or columns, with clamped edges. */
        private static void pass(int[] in, int[] out, int w, int h, boolean horizontal) {
            int len = horizontal ? w : h, lines = horizontal ? h : w;
            int step = horizontal ? 1 : w, lineStep = horizontal ? w : 1;
            int div = 2 * RADIUS + 1;
            for (int l = 0; l < lines; l++) {
                int base = l * lineStep;
                int r = 0, g = 0, bl = 0;
                for (int i = -RADIUS; i <= RADIUS; i++) {
                    int p = in[base + Math.max(0, Math.min(len - 1, i)) * step];
                    r += (p >> 16) & 255; g += (p >> 8) & 255; bl += p & 255;
                }
                for (int i = 0; i < len; i++) {
                    out[base + i * step] = 0xFF000000 | ((r / div) << 16) | ((g / div) << 8) | (bl / div);
                    int add = in[base + Math.min(len - 1, i + RADIUS + 1) * step];
                    int sub = in[base + Math.max(0, i - RADIUS) * step];
                    r += ((add >> 16) & 255) - ((sub >> 16) & 255);
                    g += ((add >> 8) & 255) - ((sub >> 8) & 255);
                    bl += (add & 255) - (sub & 255);
                }
            }
        }
    }

    /** Aura-style glass tint: the palette's container colour at about 30% (like the clock's --glass), over a faint neutral lift. */
    static int glassTint(Palette pal) {
        int base = Fx.alpha(pal.accentContainer, pal.dark ? 0.34f : 0.40f);
        return Fx.mix(base, pal.dark ? 0x22FFFFFF : 0x55FFFFFF, 0.35f);
    }

    /** Liquid-glass body: live blur, translucent tint, top sheen and a soft glow gathering along the bottom edge. */
    static void glassFill(Canvas c, Paint p, Frost frost, View self, View src, RectF r, float rad, Palette pal) {
        frost.draw(c, self, src, r, rad, pal.bg);
        p.setStyle(Paint.Style.FILL);
        p.setShader(null);
        p.setColor(glassTint(pal));
        c.drawRoundRect(r, rad, rad, p);
        p.setShader(new LinearGradient(0, r.top, 0, r.bottom, pal.dark ? 0x2EFFFFFF : 0x70FFFFFF, 0x00000000, Shader.TileMode.CLAMP));
        c.drawRoundRect(r, rad, rad, p);
        p.setShader(new LinearGradient(0, r.bottom - r.height() * 0.45f, 0, r.bottom, 0x00FFFFFF, pal.dark ? 0x16FFFFFF : 0x30FFFFFF, Shader.TileMode.CLAMP));
        c.drawRoundRect(r, rad, rad, p);
        p.setShader(null);
    }

    /** Liquid-glass edge: diagonal rim light plus a fine specular line just inside the top edge. */
    static void glassRim(Canvas c, Paint p, RectF r, float rad, Palette pal) {
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Fx.dp(1.4f));
        // hairline edge like the clock's glass: bright at the two opposite corners, clear through the middle
        p.setShader(new LinearGradient(r.left, r.top, r.right, r.bottom, new int[]{pal.rimHi, 0x00FFFFFF, 0x00FFFFFF, Fx.mix(pal.rimLo, pal.rimHi, 0.6f)}, new float[]{0f, 0.38f, 0.66f, 1f}, Shader.TileMode.CLAMP));
        c.drawRoundRect(r, rad, rad, p);
        float in = Fx.dp(2.4f);
        RectF q = new RectF(r.left + in, r.top + in, r.right - in, r.bottom - in);
        p.setStrokeWidth(Fx.dp(1f));
        p.setShader(new LinearGradient(0, q.top, 0, q.bottom, pal.dark ? 0x55FFFFFF : 0xB0FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP));
        float qr = Math.max(0f, rad - in);
        c.drawRoundRect(q, qr, qr, p);
        p.setShader(null);
    }

    /** Semi-transparent liquid-glass pill (used for the search bar): live blur, jelly squash and a glint that follows the finger. */
    static final class FrostPill extends FrameLayout {
        private final Palette pal;
        private final View source;
        private final float radius;
        private final Frost frost = new Frost();
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float press, tx = -1, ty = -1;
        private ValueAnimator pa;
        private final android.view.ViewTreeObserver.OnScrollChangedListener sl = new android.view.ViewTreeObserver.OnScrollChangedListener() {
            @Override public void onScrollChanged() { invalidate(); }
        };
        private final android.view.ViewTreeObserver.OnGlobalLayoutListener ll = new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
            @Override public void onGlobalLayout() { invalidate(); }
        };

        FrostPill(Context c, Palette pal, View source, float radiusDp) {
            super(c);
            this.pal = pal; this.source = source; this.radius = Fx.dp(radiusDp);
            setWillNotDraw(false);
        }

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            getViewTreeObserver().addOnScrollChangedListener(sl);
            getViewTreeObserver().addOnGlobalLayoutListener(ll);
        }

        @Override protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            getViewTreeObserver().removeOnScrollChangedListener(sl);
            getViewTreeObserver().removeOnGlobalLayoutListener(ll);
        }

        /** Watches touches without consuming them, so the search field keeps working exactly as before. */
        @Override public boolean dispatchTouchEvent(MotionEvent e) {
            int m = e.getActionMasked();
            if (m == MotionEvent.ACTION_DOWN || m == MotionEvent.ACTION_MOVE) { tx = e.getX(); ty = e.getY(); if (press > 0) invalidate(); }
            if (m == MotionEvent.ACTION_DOWN) to(1f);
            else if (m == MotionEvent.ACTION_UP || m == MotionEvent.ACTION_CANCEL) to(0f);
            boolean r = super.dispatchTouchEvent(e);
            if (m == MotionEvent.ACTION_DOWN && !r) to(0f);
            return r;
        }

        private void to(float v) {
            if (pa != null) pa.cancel();
            pa = Fx.animate(press, v, v > press ? 120 : 380, v > press ? Fx.STANDARD : Fx.SPRING, new Fx.Frame() {
                @Override public void apply(float x) { press = x; invalidate(); }
            }, null);
        }

        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            RectF r = new RectF(1.5f, 1.5f, w - 1.5f, h - 1.5f);
            c.save();
            // jelly: the glass squashes a touch and leans toward the finger
            float nx = tx < 0 ? 0 : Math.max(-1f, Math.min(1f, (tx - w / 2f) / (w / 2f)));
            c.translate(nx * press * Fx.dp(3f), 0);
            c.scale(1f + 0.018f * press, 1f - 0.06f * press, w / 2f, h / 2f);
            glassFill(c, p, frost, this, source, r, radius, pal);
            if (press > 0) glint(c, p, r, radius, tx < 0 ? w / 2f : tx, ty < 0 ? h / 2f : ty, press, pal.dark);
            glassRim(c, p, r, radius, pal);
            c.restore();
        }
    }

    /** A vertical container drawn as a liquid-glass panel with live blur (used by the compact editor menu). */
    static final class FrostPanel extends LinearLayout {
        private final Palette pal;
        private final View source;
        private final float radius;
        private final Frost frost = new Frost();
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        FrostPanel(Context c, Palette pal, View source, float radiusDp) {
            super(c);
            this.pal = pal; this.source = source; this.radius = Fx.dp(radiusDp);
            setOrientation(VERTICAL);
            setWillNotDraw(false);
        }

        @Override protected void onDraw(Canvas c) {
            RectF r = new RectF(1.5f, 1.5f, getWidth() - 1.5f, getHeight() - 1.5f);
            glassFill(c, p, frost, this, source, r, radius, pal);
            glassRim(c, p, r, radius, pal);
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
        private final android.view.ViewTreeObserver.OnScrollChangedListener fsl = new android.view.ViewTreeObserver.OnScrollChangedListener() {
            @Override public void onScrollChanged() { if (frost != null) invalidate(); }
        };
        private final android.view.ViewTreeObserver.OnGlobalLayoutListener fll = new android.view.ViewTreeObserver.OnGlobalLayoutListener() {
            @Override public void onGlobalLayout() { if (frost != null) invalidate(); }
        };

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

        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            if (frost != null) { getViewTreeObserver().addOnScrollChangedListener(fsl); getViewTreeObserver().addOnGlobalLayoutListener(fll); }
        }

        @Override protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            getViewTreeObserver().removeOnScrollChangedListener(fsl);
            getViewTreeObserver().removeOnGlobalLayoutListener(fll);
        }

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
                p.setColor(active ? pal.accentContainer : (frost != null ? glassTint(pal) : pal.glass));
                c.drawRoundRect(rect, r, r, p);
                if (!flat) {
                    p.setShader(new LinearGradient(0, rect.top, 0, rect.bottom, pal.dark ? 0x22FFFFFF : 0x55FFFFFF, 0x00000000, Shader.TileMode.CLAMP));
                    c.drawRoundRect(rect, r, r, p);
                    if (frost != null && !active) {
                        p.setShader(new LinearGradient(0, rect.bottom - rect.height() * 0.45f, 0, rect.bottom, 0x00FFFFFF, pal.dark ? 0x16FFFFFF : 0x30FFFFFF, Shader.TileMode.CLAMP));
                        c.drawRoundRect(rect, r, r, p);
                    }
                    if (frost != null && !active) { p.setShader(null); glassRim(c, p, rect, r, pal); }
                    else {
                        p.setShader(new LinearGradient(rect.left, rect.top, rect.right, rect.bottom, pal.rimHi, pal.rimLo, Shader.TileMode.CLAMP));
                        p.setStyle(Paint.Style.STROKE);
                        p.setStrokeWidth(Fx.dp(1.2f));
                        c.drawRoundRect(rect, r, r, p);
                    }
                    p.setShader(null);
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
            setElevation(0);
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
            if (logo == null) return;
            float w = getWidth(), h = getHeight(), sc = 1f - 0.12f * press;
            float pad = Fx.dp(3);
            c.save();
            c.scale(sc, sc, w / 2, h / 2);
            // the emblem sits directly on the bar: no disc, no rim
            p.setStyle(Paint.Style.FILL);
            p.setShader(null);
            p.setColorFilter(pal.dark ? null : new android.graphics.ColorMatrixColorFilter(new float[]{0.45f, 0, 0, 0, 0, 0, 0.45f, 0, 0, 0, 0, 0, 0.45f, 0, 0, 0, 0, 0, 1, 0}));
            c.drawBitmap(logo, null, new RectF(pad, pad, w - pad, h - pad), p);
            p.setColorFilter(null);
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
