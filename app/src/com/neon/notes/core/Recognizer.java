package com.neon.notes.core;

import com.neon.notes.core.Model.Stroke;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * On-device handwritten math recogniser. No network, no cloud: digits are matched against an embedded
 * k-nearest-neighbour digit set; operators, brackets, roots and fraction/power layout are analysed geometrically.
 */
public final class Recognizer {
    public static final class Result {
        public String expr;        // expression without the trailing '='
        public float right, midY, size;
        public List<String> ids = new ArrayList<>();
        public String signature;
    }

    public static boolean DEBUG = false;
    private static final int PER = 250, N = 28;
    private final float[] protos;

    public Recognizer(byte[] digitsBin) {
        protos = new float[digitsBin.length];
        for (int i = 0; i < digitsBin.length; i++) protos[i] = (digitsBin[i] & 0xff) / 255f;
    }

    // ------------------------------------------------------------------ geometry

    private static final class S {
        final Stroke src;
        final float[] p;      // resampled xy
        float l, t, r, b;
        float len;
        S(Stroke s) {
            src = s;
            float[] bb = s.bounds();
            l = bb[0]; t = bb[1]; r = bb[2]; b = bb[3];
            p = resample(s, 32);
            len = 0;
            for (int i = 2; i < p.length; i += 2) len += dist(p[i - 2], p[i - 1], p[i], p[i + 1]);
        }
        float w() { return r - l; }
        float h() { return b - t; }
        float cx() { return (l + r) / 2; }
        float cy() { return (t + b) / 2; }
        float straight() {
            if (len < 1e-3f) return 1;
            return dist(p[0], p[1], p[p.length - 2], p[p.length - 1]) / len;
        }
        boolean flat(float H) { return h() < 0.3f * Math.max(w(), 1f) && w() > 0.25f * H && straight() > 0.75f; }
    }

    private static float dist(float a, float b, float c, float d) { return (float) Math.hypot(c - a, d - b); }

    static float[] resample(Stroke s, int n) {
        int cnt = s.count();
        float[] out = new float[n * 2];
        if (cnt == 0) return out;
        if (cnt == 1) { for (int i = 0; i < n; i++) { out[2 * i] = s.pts[0]; out[2 * i + 1] = s.pts[1]; } return out; }
        float[] cum = new float[cnt];
        for (int i = 1; i < cnt; i++) cum[i] = cum[i - 1] + dist(s.pts[3 * (i - 1)], s.pts[3 * (i - 1) + 1], s.pts[3 * i], s.pts[3 * i + 1]);
        float total = cum[cnt - 1];
        int j = 0;
        for (int i = 0; i < n; i++) {
            float target = total * i / (n - 1);
            while (j < cnt - 2 && cum[j + 1] < target) j++;
            float seg = cum[j + 1] - cum[j];
            float f = seg < 1e-6f ? 0 : (target - cum[j]) / seg;
            out[2 * i] = s.pts[3 * j] + f * (s.pts[3 * (j + 1)] - s.pts[3 * j]);
            out[2 * i + 1] = s.pts[3 * j + 1] + f * (s.pts[3 * (j + 1) + 1] - s.pts[3 * j + 1]);
        }
        return out;
    }

    private static float segDist(float ax, float ay, float bx, float by, float cx, float cy, float dx, float dy) {
        if (segIntersect(ax, ay, bx, by, cx, cy, dx, dy)) return 0;
        return Math.min(Math.min(ptSeg(ax, ay, cx, cy, dx, dy), ptSeg(bx, by, cx, cy, dx, dy)),
                Math.min(ptSeg(cx, cy, ax, ay, bx, by), ptSeg(dx, dy, ax, ay, bx, by)));
    }

    private static boolean segIntersect(float ax, float ay, float bx, float by, float cx, float cy, float dx, float dy) {
        float d1 = cross(cx, cy, dx, dy, ax, ay), d2 = cross(cx, cy, dx, dy, bx, by);
        float d3 = cross(ax, ay, bx, by, cx, cy), d4 = cross(ax, ay, bx, by, dx, dy);
        return ((d1 > 0) != (d2 > 0)) && ((d3 > 0) != (d4 > 0));
    }

    private static float cross(float ax, float ay, float bx, float by, float px, float py) { return (bx - ax) * (py - ay) - (by - ay) * (px - ax); }

    private static float ptSeg(float px, float py, float ax, float ay, float bx, float by) {
        float vx = bx - ax, vy = by - ay, l2 = vx * vx + vy * vy;
        float t = l2 < 1e-6f ? 0 : Math.max(0, Math.min(1, ((px - ax) * vx + (py - ay) * vy) / l2));
        return dist(px, py, ax + t * vx, ay + t * vy);
    }

    private static float minDist(S a, S b) {
        float best = Float.MAX_VALUE;
        for (int i = 0; i + 3 < a.p.length; i += 2)
            for (int j = 0; j + 3 < b.p.length; j += 2)
                best = Math.min(best, segDist(a.p[i], a.p[i + 1], a.p[i + 2], a.p[i + 3], b.p[j], b.p[j + 1], b.p[j + 2], b.p[j + 3]));
        return best;
    }

    private static float overlap(float a1, float a2, float b1, float b2) { return Math.min(a2, b2) - Math.max(a1, b1); }

    // ------------------------------------------------------------------ clustering

    private static boolean isInk(Stroke s) { return s.tool != Model.TOOL_HIGHLIGHTER && s.tool != Model.TOOL_ERASER && s.count() > 0; }

    private static float nominalHeight(List<S> ss) {
        List<Float> hs = new ArrayList<>();
        float max = 0;
        for (S s : ss) max = Math.max(max, s.h());
        for (S s : ss) if (s.h() > 0.45f * max && s.h() > 10) hs.add(s.h());
        if (hs.isEmpty()) return Math.max(40f, max);
        Collections.sort(hs);
        return hs.get(hs.size() / 2);
    }

    /** Groups strokes into expressions (lines, plus stacked fractions). */
    public List<List<Stroke>> cluster(List<Stroke> strokes) {
        List<S> ss = new ArrayList<>();
        for (Stroke s : strokes) if (isInk(s)) ss.add(new S(s));
        int n = ss.size();
        List<List<Stroke>> out = new ArrayList<>();
        if (n == 0) return out;
        float H = nominalHeight(ss);
        int[] uf = new int[n];
        for (int i = 0; i < n; i++) uf[i] = i;
        Set<Integer> bars = fractionBars(ss, H);
        for (int k : bars) {
            S bar = ss.get(k);
            for (int j = 0; j < n; j++) {
                if (j == k) continue;
                S o = ss.get(j);
                if (o.cx() >= bar.l - 0.05f * bar.w() && o.cx() <= bar.r + 0.05f * bar.w() && Math.abs(o.cy() - bar.cy()) <= 1.8f * H) union(uf, k, j);
            }
        }
        float gap = Math.max(90f, 2.2f * H);
        for (int i = 0; i < n; i++) {
            for (int j = i + 1; j < n; j++) {
                S a = ss.get(i), b = ss.get(j);
                float ha = Math.max(a.h(), 0.3f * H), hb = Math.max(b.h(), 0.3f * H);
                float ov = overlap(a.cy() - ha / 2, a.cy() + ha / 2, b.cy() - hb / 2, b.cy() + hb / 2);
                if (ov / Math.min(ha, hb) < 0.3f) continue;
                if (-overlap(a.l, a.r, b.l, b.r) > gap) continue;
                union(uf, i, j);
            }
        }
        Map<Integer, List<Stroke>> groups = new HashMap<>();
        for (int i = 0; i < n; i++) {
            int root = find(uf, i);
            List<Stroke> g = groups.get(root);
            if (g == null) { g = new ArrayList<>(); groups.put(root, g); }
            g.add(ss.get(i).src);
        }
        out.addAll(groups.values());
        return out;
    }

    private static int find(int[] uf, int i) { while (uf[i] != i) { uf[i] = uf[uf[i]]; i = uf[i]; } return i; }
    private static void union(int[] uf, int a, int b) { uf[find(uf, a)] = find(uf, b); }

    private static Set<Integer> fractionBars(List<S> ss, float H) {
        Set<Integer> bars = new HashSet<>();
        for (int k = 0; k < ss.size(); k++) {
            S bar = ss.get(k);
            if (!bar.flat(H) || bar.w() < 0.8f * H) continue;
            float aboveL = Float.MAX_VALUE, aboveR = -Float.MAX_VALUE, belowL = Float.MAX_VALUE, belowR = -Float.MAX_VALUE;
            boolean above = false, below = false;
            for (int j = 0; j < ss.size(); j++) {
                if (j == k) continue;
                S o = ss.get(j);
                if (o.cx() < bar.l - 0.05f * bar.w() || o.cx() > bar.r + 0.05f * bar.w()) continue;
                if (o.b <= bar.cy() + 0.2f * H && bar.cy() - o.b < 1.2f * H) { above = true; aboveL = Math.min(aboveL, o.l); aboveR = Math.max(aboveR, o.r); }
                else if (o.t >= bar.cy() - 0.2f * H && o.t - bar.cy() < 1.2f * H) { below = true; belowL = Math.min(belowL, o.l); belowR = Math.max(belowR, o.r); }
            }
            if (above && below && bar.w() >= 1.05f * Math.max(aboveR - aboveL, belowR - belowL) * 0.9f) bars.add(k);
        }
        return bars;
    }

    // ------------------------------------------------------------------ symbols

    private static final class Sym {
        String t;
        float l, top, r, bot;
        boolean bar, sqrt;
        float w() { return r - l; }
        float h() { return bot - top; }
        float cx() { return (l + r) / 2; }
        float cy() { return (top + bot) / 2; }
    }

    private static Sym sym(String t, float l, float top, float r, float bot) {
        Sym s = new Sym(); s.t = t; s.l = l; s.top = top; s.r = r; s.bot = bot; return s;
    }

    private boolean mergeable(S a, S b, float H, Set<S> bars) {
        if (isSqrt(a) || isSqrt(b)) return false;
        float ox = overlap(a.l, a.r, b.l, b.r);
        float minw = Math.min(a.w(), b.w());
        if (ox <= 0) return false;
        boolean af = a.flat(H), bf = b.flat(H);
        if (af && bf) { // equals sign
            float vgap = Math.max(a.t, b.t) - Math.min(a.b, b.b);
            return ox > 0.6f * minw && vgap < 0.6f * H && Math.max(a.w(), b.w()) < 2.4f * Math.max(minw, 1f);
        }
        // crossing strokes: plus, times, four ...
        if (minDist(a, b) < 0.12f * H && ox >= 0.6f * Math.max(minw, 1f)) {
            S flat = af ? a : bf ? b : null;
            if (flat != null) {
                S o = flat == a ? b : a;
                if (bars.contains(flat)) return false;
                boolean straddle = o.t < flat.cy() - 0.1f * o.h() && o.b > flat.cy() + 0.1f * o.h();
                if (!straddle && flat.w() >= 0.7f * H) return false;
            }
            return true;
        }
        // top bar of a five / seven
        S flat = af ? a : bf ? b : null;
        if (flat != null && !bars.contains(flat)) {
            S o = flat == a ? b : a;
            if (!o.flat(H) && flat.w() <= 1.3f * o.w() + 4 && flat.cx() >= o.l - 4 && flat.cx() <= o.r + 4
                    && Math.abs(flat.cy() - o.t) < 0.22f * o.h() && o.h() > 0.5f * H) return true;
        }
        return false;
    }

    private List<List<S>> group(List<S> ss, float H, Set<S> bars) {
        List<S> sorted = new ArrayList<>(ss);
        Collections.sort(sorted, new Comparator<S>() { public int compare(S x, S y) { return Float.compare(x.l, y.l); } });
        List<List<S>> groups = new ArrayList<>();
        for (S s : sorted) {
            List<S> target = null;
            for (List<S> g : groups) {
                for (S m : g) if (mergeable(m, s, H, bars)) { target = g; break; }
                if (target != null) break;
            }
            if (target == null) { target = new ArrayList<>(); groups.add(target); }
            target.add(s);
        }
        return groups;
    }

    private Sym classify(List<S> g, float H) {
        float l = Float.MAX_VALUE, t = Float.MAX_VALUE, r = -Float.MAX_VALUE, b = -Float.MAX_VALUE;
        for (S s : g) { l = Math.min(l, s.l); t = Math.min(t, s.t); r = Math.max(r, s.r); b = Math.max(b, s.b); }
        float w = r - l, h = b - t;
        if (g.size() == 1) {
            S s = g.get(0);
            if (w < 0.25f * H && h < 0.25f * H) return sym(".", l, t, r, b);
            if (s.flat(H) && w >= 0.3f * H) { Sym m = sym("-", l, t, r, b); m.bar = true; return m; }
            if (isSqrt(s)) { Sym m = sym("sqrt", l, t, r, b); m.sqrt = true; return m; }
            if (h > 0.5f * H && s.straight() > 0.9f && h > 0.8f * w) {
                double tilt = Math.toDegrees(Math.atan2(w, Math.max(h, 1e-3)));
                float dx = s.p[s.p.length - 2] - s.p[0], dy = s.p[s.p.length - 1] - s.p[1];
                if (tilt >= 20 && tilt <= 70 && dx * dy < 0) return sym("/", l, t, r, b);
            }
            if (h > 1.7f * w && h > 0.5f * H) {
                String paren = paren(s, h);
                if (paren != null) return sym(paren, l, t, r, b);
            }
        } else if (g.size() == 2) {
            S a = g.get(0), c = g.get(1);
            if (a.flat(H) && c.flat(H)) return sym("=", l, t, r, b);
            S hor = a.w() > a.h() * 2 ? a : c.w() > c.h() * 2 ? c : null;
            S ver = a.h() > a.w() * 2 ? a : c.h() > c.w() * 2 ? c : null;
            if (hor != null && ver != null && hor != ver && ver.t < hor.cy() && ver.b > hor.cy()) return sym("+", l, t, r, b);
            if (isDiag(a) && isDiag(c) && minDist(a, c) < 0.12f * H) return sym("*", l, t, r, b);
        }
        // digit via kNN over the merged ink of the group
        int[] res = new int[1];
        float d = knn(g, res);
        if (DEBUG) System.out.println("  knn d=" + d + " -> " + res[0]);
        if (d < 0 || d > 120f) return null;
        return sym(Integer.toString(res[0]), l, t, r, b);
    }

    private static boolean isDiag(S s) {
        float ratio = s.w() / Math.max(s.h(), 1e-3f);
        return ratio > 0.4f && ratio < 2.5f && s.straight() > 0.8f;
    }

    private static boolean isSqrt(S s) {
        float w = s.w(), h = s.h();
        if (w < 0.6f * h || h < 12) return false;
        int n = s.p.length / 2, imax = 0;
        for (int i = 0; i < n; i++) if (s.p[2 * i + 1] > s.p[2 * imax + 1]) imax = i;
        float fx = (s.p[2 * imax] - s.l) / w;
        if (fx > 0.5f || imax < 2 || imax > n - 8) return false;
        float sy = (s.p[1] - s.t) / h, ey = (s.p[2 * n - 1] - s.t) / h, ex = (s.p[2 * n - 2] - s.l) / w;
        if (sy < 0.25f || sy > 0.9f || ey > 0.3f || ex < 0.8f) return false;
        int from = imax + (n - imax) / 2;
        float mn = Float.MAX_VALUE, mx = -Float.MAX_VALUE;
        for (int i = from; i < n; i++) { mn = Math.min(mn, s.p[2 * i + 1]); mx = Math.max(mx, s.p[2 * i + 1]); }
        return (mx - mn) < 0.25f * h;
    }

    private static String paren(S s, float h) {
        float x0 = s.p[0], y0 = s.p[1], x1 = s.p[s.p.length - 2], y1 = s.p[s.p.length - 1];
        float cl = dist(x0, y0, x1, y1);
        if (cl < 1e-3f) return null;
        float best = 0, side = 0;
        for (int i = 0; i < s.p.length; i += 2) {
            float d = cross(x0, y0, x1, y1, s.p[i], s.p[i + 1]) / cl;
            if (Math.abs(d) > Math.abs(best)) { best = d; side = s.p[i] - (x0 + (s.p[i + 1] - y0) / (y1 - y0 == 0 ? 1e-3f : (y1 - y0)) * (x1 - x0)); }
        }
        if (Math.abs(best) / h < 0.09f || s.straight() < 0.75f) return null;
        return side < 0 ? "(" : ")";
    }

    // ------------------------------------------------------------------ digit classifier

    private float knn(List<S> g, int[] out) {
        float[] img = raster(g);
        if (img == null) return -1;
        float[] bestD = new float[5];
        int[] bestL = new int[5];
        Arrays.fill(bestD, Float.MAX_VALUE);
        int total = protos.length / (N * N);
        for (int k = 0; k < total; k++) {
            int off = k * N * N;
            float d = 0;
            for (int i = 0; i < N * N && d < bestD[4]; i++) { float e = img[i] - protos[off + i]; d += e * e; }
            if (d < bestD[4]) {
                int pos = 4;
                while (pos > 0 && bestD[pos - 1] > d) { bestD[pos] = bestD[pos - 1]; bestL[pos] = bestL[pos - 1]; pos--; }
                bestD[pos] = d; bestL[pos] = k / PER;
            }
        }
        float[] vote = new float[10];
        for (int i = 0; i < 5; i++) if (bestD[i] < Float.MAX_VALUE) vote[bestL[i]] += 1f / (bestD[i] + 4f);
        int best = 0;
        for (int i = 1; i < 10; i++) if (vote[i] > vote[best]) best = i;
        out[0] = best;
        return bestD[0];
    }

    /** Public for tests: classify a prepared 28x28 image (values 0..1). */
    public int classifyImage(float[] img, float[] distOut) {
        float[] bestD = new float[5];
        int[] bestL = new int[5];
        Arrays.fill(bestD, Float.MAX_VALUE);
        int total = protos.length / (N * N);
        for (int k = 0; k < total; k++) {
            int off = k * N * N;
            float d = 0;
            for (int i = 0; i < N * N && d < bestD[4]; i++) { float e = img[i] - protos[off + i]; d += e * e; }
            if (d < bestD[4]) {
                int pos = 4;
                while (pos > 0 && bestD[pos - 1] > d) { bestD[pos] = bestD[pos - 1]; bestL[pos] = bestL[pos - 1]; pos--; }
                bestD[pos] = d; bestL[pos] = k / PER;
            }
        }
        float[] vote = new float[10];
        for (int i = 0; i < 5; i++) if (bestD[i] < Float.MAX_VALUE) vote[bestL[i]] += 1f / (bestD[i] + 4f);
        int best = 0;
        for (int i = 1; i < 10; i++) if (vote[i] > vote[best]) best = i;
        if (distOut != null) distOut[0] = bestD[0];
        return best;
    }

    private static float[] raster(List<S> g) {
        float l = Float.MAX_VALUE, t = Float.MAX_VALUE, r = -Float.MAX_VALUE, b = -Float.MAX_VALUE;
        for (S s : g) { l = Math.min(l, s.l); t = Math.min(t, s.t); r = Math.max(r, s.r); b = Math.max(b, s.b); }
        float side = Math.max(r - l, b - t);
        if (side < 1e-3f) return null;
        float sc = 20f / side;
        float ox = (N - (r - l) * sc) / 2f, oy = (N - (b - t) * sc) / 2f;
        float[] img = new float[N * N];
        draw(img, g, l, t, sc, ox, oy);
        float m = 0, cx = 0, cy = 0;
        for (int y = 0; y < N; y++) for (int x = 0; x < N; x++) { float v = img[y * N + x]; m += v; cx += v * (x + 0.5f); cy += v * (y + 0.5f); }
        if (m < 1e-3f) return null;
        cx /= m; cy /= m;
        Arrays.fill(img, 0);
        draw(img, g, l, t, sc, ox + (N / 2f - cx), oy + (N / 2f - cy));
        return img;
    }

    private static void draw(float[] img, List<S> g, float l, float t, float sc, float ox, float oy) {
        for (S s : g) {
            float[] raw = rawPoints(s.src);
            if (raw.length == 2) { stamp(img, (raw[0] - l) * sc + ox, (raw[1] - t) * sc + oy); continue; }
            for (int i = 0; i + 3 < raw.length; i += 2) {
                float x0 = (raw[i] - l) * sc + ox, y0 = (raw[i + 1] - t) * sc + oy, x1 = (raw[i + 2] - l) * sc + ox, y1 = (raw[i + 3] - t) * sc + oy;
                int steps = Math.max(1, (int) Math.ceil(dist(x0, y0, x1, y1) / 0.3f));
                for (int k = 0; k <= steps; k++) stamp(img, x0 + (x1 - x0) * k / steps, y0 + (y1 - y0) * k / steps);
            }
        }
    }

    private static float[] rawPoints(Stroke s) {
        int n = s.count();
        float[] xy = new float[n * 2];
        for (int i = 0; i < n; i++) { xy[2 * i] = s.pts[3 * i]; xy[2 * i + 1] = s.pts[3 * i + 1]; }
        return xy;
    }

    private static void stamp(float[] img, float px, float py) {
        int x0 = (int) Math.floor(px - 2), x1 = (int) Math.ceil(px + 2), y0 = (int) Math.floor(py - 2), y1 = (int) Math.ceil(py + 2);
        for (int y = y0; y <= y1; y++) {
            if (y < 0 || y >= N) continue;
            for (int x = x0; x <= x1; x++) {
                if (x < 0 || x >= N) continue;
                float d = dist(px, py, x + 0.5f, y + 0.5f);
                float v = Math.max(0f, Math.min(1f, 1.75f - d));
                if (v > img[y * N + x]) img[y * N + x] = v;
            }
        }
    }

    // ------------------------------------------------------------------ structure

    private String build(List<Sym> in, float H) {
        List<Sym> syms = new ArrayList<>(in);
        // fractions, widest bar first
        while (true) {
            Sym bar = null;
            for (Sym s : syms) {
                if (!s.bar || s.w() < 0.6f * H) continue;
                boolean up = false, down = false;
                for (Sym o : syms) {
                    if (o == s) continue;
                    if (o.cx() >= s.l - 0.05f * s.w() && o.cx() <= s.r + 0.05f * s.w()) { if (o.cy() < s.cy()) up = true; else down = true; }
                }
                if (up && down && (bar == null || s.w() > bar.w())) bar = s;
            }
            if (bar == null) break;
            List<Sym> num = new ArrayList<>(), den = new ArrayList<>();
            for (Sym o : syms) {
                if (o == bar) continue;
                if (o.cx() >= bar.l - 0.05f * bar.w() && o.cx() <= bar.r + 0.05f * bar.w()) { if (o.cy() < bar.cy()) num.add(o); else den.add(o); }
            }
            String ns = build(num, H), ds = build(den, H);
            if (ns == null || ds == null || ns.isEmpty() || ds.isEmpty()) return null;
            Sym atom = sym("((" + ns + ")/(" + ds + "))", bar.l, bar.top, bar.r, bar.bot);
            for (Sym o : num) { atom.l = Math.min(atom.l, o.l); atom.top = Math.min(atom.top, o.top); atom.r = Math.max(atom.r, o.r); }
            for (Sym o : den) { atom.l = Math.min(atom.l, o.l); atom.bot = Math.max(atom.bot, o.bot); atom.r = Math.max(atom.r, o.r); }
            syms.removeAll(num); syms.removeAll(den); syms.remove(bar);
            syms.add(atom);
        }
        // square roots, outermost first
        while (true) {
            Sym root = null;
            for (Sym s : syms) if (s.sqrt && (root == null || s.w() > root.w())) root = s;
            if (root == null) break;
            List<Sym> inner = new ArrayList<>();
            for (Sym o : syms) if (o != root && o.cx() >= root.l && o.cx() <= root.r && o.cy() >= root.top - 0.1f * H && o.cy() <= root.bot + 0.1f * H) inner.add(o);
            String is = build(inner, H);
            if (is == null || is.isEmpty()) return null;
            Sym atom = sym("sqrt(" + is + ")", root.l, root.top, root.r, root.bot);
            syms.removeAll(inner); syms.remove(root);
            syms.add(atom);
        }
        Collections.sort(syms, new Comparator<Sym>() { public int compare(Sym x, Sym y) { return Float.compare(x.l, y.l); } });
        StringBuilder sb = new StringBuilder();
        Sym base = null;
        boolean inExp = false;
        for (int i = 0; i < syms.size(); i++) {
            Sym s = syms.get(i);
            boolean raised = base != null && s.h() < 0.8f * base.h() && s.cy() < base.cy() - 0.2f * base.h() && s.l >= base.l
                    && !s.t.equals("=") && !s.t.equals("+") && !(s.t.equals("-") && s.cy() > base.top + 0.1f * base.h());
            if (inExp && base != null && s.cy() < base.cy() - 0.08f * base.h() && s.h() < 0.95f * base.h() && !s.t.equals("=")) raised = true;
            if (raised && !inExp) { sb.append("^("); inExp = true; }
            else if (!raised && inExp) { sb.append(')'); inExp = false; }
            sb.append(s.t);
            if (!raised) base = s;
        }
        if (inExp) sb.append(')');
        return sb.toString();
    }

    // ------------------------------------------------------------------ API

    /** Recognises one cluster. Returns null unless the cluster is a calculable expression ending in '='. */
    public Result recognizeCluster(List<Stroke> strokes) {
        List<S> ss = new ArrayList<>();
        for (Stroke s : strokes) if (isInk(s)) ss.add(new S(s));
        if (ss.isEmpty() || ss.size() > 80) return null;
        float H = nominalHeight(ss);
        Set<S> bars = new HashSet<>();
        for (int k : fractionBars(ss, H)) bars.add(ss.get(k));
        List<Sym> syms = new ArrayList<>();
        for (List<S> g : group(ss, H, bars)) {
            Sym s = classify(g, H);
            if (DEBUG) System.out.println("  group of " + g.size() + " -> " + (s == null ? "null" : s.t));
            if (s == null) return null;
            if (bars.containsAll(g) && s.t.equals("-")) s.bar = true;
            syms.add(s);
        }
        if (DEBUG) System.out.println("  syms=" + syms.size());
        if (syms.size() < 3) return null;
        Sym last = null;
        for (Sym s : syms) if (last == null || s.l > last.l) last = s;
        if (!last.t.equals("=")) return null;
        syms.remove(last);
        String expr = build(syms, H);
        if (expr == null || expr.indexOf('=') >= 0) return null;
        if (!MathEval.isCalculation(expr)) return null;
        Result res = new Result();
        res.expr = expr;
        float right = -Float.MAX_VALUE, cy = 0;
        int cn = 0;
        for (S s : ss) right = Math.max(right, s.r);
        for (Sym s : syms) if (s.t.length() == 1 && Character.isDigit(s.t.charAt(0))) { cy += s.cy(); cn++; }
        res.midY = cn > 0 ? cy / cn : last.cy();
        res.right = right;
        res.size = Math.max(26f, Math.min(80f, H * 0.85f));
        for (S s : ss) res.ids.add(s.src.id);
        Collections.sort(res.ids);
        res.signature = signature(strokes);
        return res;
    }

    public static String signature(List<Stroke> strokes) {
        List<String> ids = new ArrayList<>();
        for (Stroke s : strokes) if (isInk(s)) ids.add(s.id);
        Collections.sort(ids);
        StringBuilder b = new StringBuilder();
        for (String i : ids) b.append(i).append('|');
        return b.toString();
    }

    public List<Result> recognize(List<Stroke> strokes) {
        List<Result> out = new ArrayList<>();
        for (List<Stroke> c : cluster(strokes)) {
            Result r = recognizeCluster(c);
            if (r != null) out.add(r);
        }
        return out;
    }
}
