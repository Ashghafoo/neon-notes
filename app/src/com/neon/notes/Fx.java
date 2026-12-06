package com.neon.notes;

import android.animation.TimeInterpolator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.view.animation.PathInterpolator;

/** Shared units, fonts and motion helpers. */
final class Fx {
    private Fx() { }

    static float density = 3f;
    static Typeface regular = Typeface.DEFAULT, medium = Typeface.DEFAULT, semibold = Typeface.DEFAULT_BOLD;

    static final TimeInterpolator EMPHASIZED = new PathInterpolator(0.05f, 0.7f, 0.1f, 1f);
    static final TimeInterpolator STANDARD = new PathInterpolator(0.2f, 0f, 0f, 1f);
    static final TimeInterpolator SPRING = new Spring(0.72f, 11f);
    static final TimeInterpolator SPRING_SOFT = new Spring(0.82f, 9f);

    static void init(Context c) {
        density = c.getResources().getDisplayMetrics().density;
        try {
            regular = Typeface.createFromAsset(c.getAssets(), "fonts/fredoka400.ttf");
            medium = Typeface.createFromAsset(c.getAssets(), "fonts/fredoka500.ttf");
            semibold = Typeface.createFromAsset(c.getAssets(), "fonts/fredoka600.ttf");
        } catch (Exception ignored) { }
    }

    static float dp(float v) { return v * density; }
    static int dpi(float v) { return Math.round(v * density); }
    static float lerp(float a, float b, float t) { return a + (b - a) * t; }
    static float clamp(float v, float lo, float hi) { return Math.max(lo, Math.min(hi, v)); }
    static float smooth(float t, float a, float b) { float x = clamp((t - a) / (b - a), 0f, 1f); return x * x * (3 - 2 * x); }

    static int mix(int a, int b, float t) {
        return Color.argb((int) lerp(Color.alpha(a), Color.alpha(b), t), (int) lerp(Color.red(a), Color.red(b), t),
                (int) lerp(Color.green(a), Color.green(b), t), (int) lerp(Color.blue(a), Color.blue(b), t));
    }

    static int alpha(int c, float a) { return Color.argb(Math.round(255 * clamp(a, 0, 1)), Color.red(c), Color.green(c), Color.blue(c)); }

    static float luminance(int c) { return (0.2126f * Color.red(c) + 0.7152f * Color.green(c) + 0.0722f * Color.blue(c)) / 255f; }

    /** Damped spring response: overshoots slightly and settles, like a real spring. */
    static final class Spring implements TimeInterpolator {
        private final float zeta, wn, wd;
        Spring(float zeta, float wn) { this.zeta = zeta; this.wn = wn; this.wd = (float) (wn * Math.sqrt(1 - zeta * zeta)); }
        @Override public float getInterpolation(float t) {
            if (t >= 1f) return 1f;
            double e = Math.exp(-zeta * wn * t);
            return (float) (1 - e * (Math.cos(wd * t) + (zeta * wn / wd) * Math.sin(wd * t)));
        }
    }

    interface Frame { void apply(float v); }

    static ValueAnimator animate(float from, float to, long ms, TimeInterpolator ip, final Frame f, final Runnable end) {
        ValueAnimator a = ValueAnimator.ofFloat(from, to);
        a.setDuration(ms);
        a.setInterpolator(ip);
        a.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override public void onAnimationUpdate(ValueAnimator va) { f.apply((Float) va.getAnimatedValue()); }
        });
        if (end != null) a.addListener(new android.animation.AnimatorListenerAdapter() {
            private boolean done;
            @Override public void onAnimationEnd(android.animation.Animator an) { if (!done) { done = true; end.run(); } }
            @Override public void onAnimationCancel(android.animation.Animator an) { done = true; }
        });
        a.start();
        return a;
    }
}
