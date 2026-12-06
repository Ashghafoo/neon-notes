package com.neon.notes;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Handler;
import android.os.Looper;
import android.view.MotionEvent;
import android.view.View;

import com.neon.notes.core.MathEval;
import com.neon.notes.core.Model;
import com.neon.notes.core.Recognizer;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Ink layer of one page: pens, highlighter, eraser and always-on handwritten math recognition. */
final class DrawingView extends View {
    static final class Tool { boolean active; int tool = Model.TOOL_PEN; int color = Model.INK_AUTO; float size = 3f; }

    interface Host {
        Tool tool();
        boolean fingerAllowed();
        void strokeAdded(Model.Page p, Model.Stroke s);
        void strokesRemoved(Model.Page p, List<Model.Stroke> s, List<Integer> idx);
        void inkChanged();
        NeonApp app();
    }

    private static final ExecutorService RECOG = Executors.newSingleThreadExecutor();
    private static final Object NONE = new Object();

    final Model.Page page;
    float scale = 1f;
    int ink = 0xFF000000, accent = 0xFF00AA99;
    private final Host host;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ConcurrentHashMap<String, Object> cache = new ConcurrentHashMap<>();
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private Model.Stroke cur;
    private boolean drawing, erasing;
    private final List<Model.Stroke> erased = new ArrayList<>();
    private final List<Integer> erasedIdx = new ArrayList<>();
    private final Runnable recog = new Runnable() { @Override public void run() { recognizeNow(); } };

    DrawingView(Context c, Model.Page page, Host host) {
        super(c);
        this.page = page;
        this.host = host;
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeJoin(Paint.Join.ROUND);
    }

    @Override protected void onDraw(Canvas c) {
        c.save();
        c.scale(scale, scale);
        for (Model.Stroke s : page.strokes) PageRenderer.drawStroke(c, s, ink, paint);
        if (cur != null) PageRenderer.drawStroke(c, cur, ink, paint);
        PageRenderer.results(c, page, accent);
        c.restore();
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        Tool t = host.tool();
        int a = e.getActionMasked();
        if (a == MotionEvent.ACTION_DOWN) {
            if (!t.active || page.locked) return false;
            int tt = e.getToolType(0);
            boolean stylus = tt == MotionEvent.TOOL_TYPE_STYLUS || tt == MotionEvent.TOOL_TYPE_ERASER;
            if (!stylus && !host.fingerAllowed()) return false;
            erasing = t.tool == Model.TOOL_ERASER || tt == MotionEvent.TOOL_TYPE_ERASER;
            drawing = true;
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
            main.removeCallbacks(recog);
            if (erasing) { erase(e.getX() / scale, e.getY() / scale); }
            else {
                cur = new Model.Stroke();
                cur.tool = t.tool; cur.color = t.color; cur.width = t.size;
                cur.pts = new float[0];
                add(e.getX() / scale, e.getY() / scale, pressure(e));
            }
            invalidate();
            return true;
        }
        if (!drawing) return false;
        switch (a) {
            case MotionEvent.ACTION_POINTER_DOWN: // second finger: hand the gesture to the scroll view
                cancelStroke();
                if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(false);
                return true;
            case MotionEvent.ACTION_MOVE:
                for (int h = 0; h < e.getHistorySize(); h++) point(e.getHistoricalX(h) / scale, e.getHistoricalY(h) / scale, e.getHistoricalPressure(h));
                point(e.getX() / scale, e.getY() / scale, pressure(e));
                invalidate();
                return true;
            case MotionEvent.ACTION_UP:
                point(e.getX() / scale, e.getY() / scale, pressure(e));
                finish();
                return true;
            case MotionEvent.ACTION_CANCEL:
                cancelStroke();
                return true;
            default: return true;
        }
    }

    private static float pressure(MotionEvent e) { float p = e.getPressure(); return p <= 0 || p > 1.5f ? 0.5f : p; }

    private void point(float x, float y, float p) {
        if (erasing) { erase(x, y); return; }
        if (cur == null) return;
        int n = cur.count();
        if (n > 0) {
            float dx = x - cur.pts[3 * (n - 1)], dy = y - cur.pts[3 * (n - 1) + 1];
            if (dx * dx + dy * dy < 0.7f) return;
        }
        add(x, y, p);
    }

    private void add(float x, float y, float p) {
        int n = cur.pts.length;
        cur.pts = Arrays.copyOf(cur.pts, n + 3);
        cur.pts[n] = x; cur.pts[n + 1] = y; cur.pts[n + 2] = p;
        cur.cache = null;
    }

    private void cancelStroke() {
        if (erasing) { finish(); return; }
        cur = null; drawing = false; invalidate();
    }

    private void finish() {
        drawing = false;
        if (erasing) {
            erasing = false;
            if (!erased.isEmpty()) {
                host.strokesRemoved(page, new ArrayList<>(erased), new ArrayList<>(erasedIdx));
                erased.clear(); erasedIdx.clear();
                pruneResults();
                scheduleRecognition();
            }
        } else if (cur != null) {
            Model.Stroke s = cur;
            cur = null;
            s.cache = null;
            page.strokes.add(s);
            float[] b = s.bounds();
            if (b[3] + 300f > page.height) { page.height = b[3] + 500f; if (getParent() instanceof View) ((View) getParent()).requestLayout(); }
            host.strokeAdded(page, s);
            if (s.tool != Model.TOOL_HIGHLIGHTER) scheduleRecognition();
        }
        invalidate();
    }

    private void erase(float x, float y) {
        float r = 16f;
        for (int i = page.strokes.size() - 1; i >= 0; i--) {
            Model.Stroke s = page.strokes.get(i);
            float[] b = s.bounds();
            if (x < b[0] - r || x > b[2] + r || y < b[1] - r || y > b[3] + r) continue;
            if (hit(s, x, y, r + s.width)) {
                page.strokes.remove(i);
                erased.add(s); erasedIdx.add(i);
            }
        }
        // math results can be erased by touching them
        for (int i = page.results.size() - 1; i >= 0; i--) {
            Model.MathResult m = page.results.get(i);
            float w = m.text.length() * m.size * 0.6f;
            if (x >= m.x - r && x <= m.x + w + r && Math.abs(y - m.y) < m.size * 0.7f + r) { page.results.remove(i); host.inkChanged(); }
        }
        invalidate();
    }

    private static boolean hit(Model.Stroke s, float x, float y, float r) {
        int n = s.count();
        if (n == 1) return Math.hypot(s.pts[0] - x, s.pts[1] - y) <= r;
        for (int i = 0; i + 1 < n; i++) {
            float ax = s.pts[3 * i], ay = s.pts[3 * i + 1], bx = s.pts[3 * i + 3], by = s.pts[3 * i + 4];
            float vx = bx - ax, vy = by - ay, l2 = vx * vx + vy * vy;
            float t = l2 < 1e-6f ? 0 : Math.max(0, Math.min(1, ((x - ax) * vx + (y - ay) * vy) / l2));
            if (Math.hypot(x - (ax + t * vx), y - (ay + t * vy)) <= r) return true;
        }
        return false;
    }

    // ---------- math recognition (on-device)
    void scheduleRecognition() {
        main.removeCallbacks(recog);
        main.postDelayed(recog, 950);
    }

    /** Removes results whose handwriting no longer exists (erased or undone). */
    void pruneResults() {
        Set<String> ids = new HashSet<>();
        for (Model.Stroke s : page.strokes) ids.add(s.id);
        boolean changed = false;
        for (int i = page.results.size() - 1; i >= 0; i--) {
            if (!ids.containsAll(page.results.get(i).strokeIds)) { page.results.remove(i); changed = true; }
        }
        if (changed) { invalidate(); host.inkChanged(); }
    }

    private void recognizeNow() {
        if (page.strokes.isEmpty()) return;
        final List<Model.Stroke> snapshot = new ArrayList<>(page.strokes);
        final Recognizer r = host.app().recognizer();
        RECOG.execute(new Runnable() {
            @Override public void run() {
                final List<Recognizer.Result> out = new ArrayList<>();
                try {
                    for (List<Model.Stroke> cl : r.cluster(snapshot)) {
                        String sig = Recognizer.signature(cl);
                        Object c = cache.get(sig);
                        if (c == null) {
                            Recognizer.Result x = r.recognizeCluster(cl);
                            c = x == null ? NONE : x;
                            cache.put(sig, c);
                        }
                        if (c instanceof Recognizer.Result) out.add((Recognizer.Result) c);
                    }
                } catch (RuntimeException ex) { return; }
                main.post(new Runnable() { @Override public void run() { apply(out); } });
            }
        });
    }

    private void apply(List<Recognizer.Result> found) {
        Set<String> ids = new HashSet<>();
        for (Model.Stroke s : page.strokes) ids.add(s.id);
        List<Model.MathResult> next = new ArrayList<>();
        boolean changed = false;
        for (Recognizer.Result res : found) {
            if (!ids.containsAll(res.ids)) continue;
            Model.MathResult keep = null;
            for (Model.MathResult m : page.results) {
                List<String> a = new ArrayList<>(m.strokeIds);
                Collections.sort(a);
                if (a.equals(res.ids) && m.expr.equals(res.expr)) { keep = m; break; }
            }
            if (keep != null) { next.add(keep); continue; }
            String text;
            try { text = MathEval.format(MathEval.evaluate(res.expr, host.app().prefs.degrees()), host.app().prefs.digits()); }
            catch (RuntimeException ex) { continue; }
            Model.MathResult m = new Model.MathResult();
            m.expr = res.expr; m.text = text; m.size = res.size;
            m.x = res.right + res.size * 0.45f;
            m.y = res.midY;
            m.strokeIds = new ArrayList<>(res.ids);
            next.add(m);
            changed = true;
        }
        for (Model.MathResult m : page.results) if (!next.contains(m)) changed = true;
        if (changed) {
            page.results.clear();
            page.results.addAll(next);
            invalidate();
            host.inkChanged();
        }
    }
}
