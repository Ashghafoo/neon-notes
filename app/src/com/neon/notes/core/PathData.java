package com.neon.notes.core;

/** Minimal SVG path-data parser (M m L l H h V v C c S s Z z) that feeds any path sink. */
public final class PathData {
    private PathData() { }

    public interface Sink {
        void moveTo(float x, float y);
        void lineTo(float x, float y);
        void cubicTo(float x1, float y1, float x2, float y2, float x, float y);
        void close();
    }

    public static void parse(String d, Sink s) {
        int[] pos = {0};
        char cmd = 0;
        float x = 0, y = 0, sx = 0, sy = 0, lcx = 0, lcy = 0;
        boolean lastCubic = false;
        int n = d.length();
        while (true) {
            skip(d, pos);
            if (pos[0] >= n) break;
            char ch = d.charAt(pos[0]);
            if (Character.isLetter(ch)) { cmd = ch; pos[0]++; if (cmd == 'z' || cmd == 'Z') { s.close(); x = sx; y = sy; lastCubic = false; continue; } }
            else if (cmd == 0) break;
            boolean rel = Character.isLowerCase(cmd);
            switch (Character.toUpperCase(cmd)) {
                case 'M': { float a = num(d, pos), b = num(d, pos); x = rel ? x + a : a; y = rel ? y + b : b; sx = x; sy = y; s.moveTo(x, y); cmd = rel ? 'l' : 'L'; lastCubic = false; break; }
                case 'L': { float a = num(d, pos), b = num(d, pos); x = rel ? x + a : a; y = rel ? y + b : b; s.lineTo(x, y); lastCubic = false; break; }
                case 'H': { float a = num(d, pos); x = rel ? x + a : a; s.lineTo(x, y); lastCubic = false; break; }
                case 'V': { float a = num(d, pos); y = rel ? y + a : a; s.lineTo(x, y); lastCubic = false; break; }
                case 'C': {
                    float x1 = num(d, pos), y1 = num(d, pos), x2 = num(d, pos), y2 = num(d, pos), a = num(d, pos), b = num(d, pos);
                    if (rel) { x1 += x; y1 += y; x2 += x; y2 += y; a += x; b += y; }
                    s.cubicTo(x1, y1, x2, y2, a, b); lcx = x2; lcy = y2; x = a; y = b; lastCubic = true; break;
                }
                case 'S': {
                    float x2 = num(d, pos), y2 = num(d, pos), a = num(d, pos), b = num(d, pos);
                    if (rel) { x2 += x; y2 += y; a += x; b += y; }
                    float x1 = lastCubic ? 2 * x - lcx : x, y1 = lastCubic ? 2 * y - lcy : y;
                    s.cubicTo(x1, y1, x2, y2, a, b); lcx = x2; lcy = y2; x = a; y = b; lastCubic = true; break;
                }
                default: return;
            }
        }
    }

    private static void skip(String d, int[] p) { while (p[0] < d.length() && (d.charAt(p[0]) == ' ' || d.charAt(p[0]) == ',' || d.charAt(p[0]) == '\n')) p[0]++; }

    private static float num(String d, int[] p) {
        skip(d, p);
        int s = p[0], i = s, n = d.length();
        if (i < n && (d.charAt(i) == '-' || d.charAt(i) == '+')) i++;
        boolean dot = false;
        while (i < n) {
            char c = d.charAt(i);
            if (c >= '0' && c <= '9') i++;
            else if (c == '.' && !dot) { dot = true; i++; }
            else break;
        }
        if (i < n && (d.charAt(i) == 'e' || d.charAt(i) == 'E')) { i++; if (i < n && (d.charAt(i) == '-' || d.charAt(i) == '+')) i++; while (i < n && Character.isDigit(d.charAt(i))) i++; }
        p[0] = i;
        return Float.parseFloat(d.substring(s, i));
    }
}
