package com.neon.notes;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;

import com.neon.notes.core.Model;

/** Draws page backgrounds, strokes and math results in logical page units (canvas must be pre-scaled). */
final class PageRenderer {
    private PageRenderer() { }

    static final float LINE = 40f, TOP = 96f;

    static int pageColor(Model.Note n, boolean dark) {
        if (n.bgColor == 0) return dark ? 0xFF161618 : 0xFFFFFFFF;
        if (dark && n.adjustDark) {
            float[] hsv = new float[3];
            Color.colorToHSV(n.bgColor, hsv);
            hsv[1] = Math.min(1f, hsv[1] * 0.7f);
            hsv[2] = Math.max(0.07f, Math.min(0.2f, hsv[2] * 0.18f));
            return Color.HSVToColor(hsv);
        }
        return n.bgColor | 0xFF000000;
    }

    static int inkFor(int bg) { return Fx.luminance(bg) > 0.5f ? 0xFF1B1C20 : 0xFFF1F1F4; }

    static void background(Canvas c, float w, float h, int style, int bg, int ink) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.FILL);
        p.setColor(bg);
        c.drawRect(0, 0, w, h, p);
        int line = Fx.alpha(ink, 0.13f);
        p.setColor(line);
        p.setStrokeWidth(1.2f);
        switch (style) {
            case Model.BG_LINED:
                for (float y = TOP; y < h - 20; y += LINE) c.drawLine(40, y, w - 40, y, p);
                break;
            case Model.BG_GRID:
                for (float y = 40; y < h; y += 32) c.drawLine(0, y, w, y, p);
                for (float x = 40; x < w; x += 32) c.drawLine(x, 0, x, h, p);
                break;
            case Model.BG_DOTS:
                p.setStyle(Paint.Style.FILL);
                p.setColor(Fx.alpha(ink, 0.28f));
                for (float y = 48; y < h; y += 32) for (float x = 48; x < w; x += 32) c.drawCircle(x, y, 1.9f, p);
                break;
            case Model.BG_CORNELL:
                for (float y = TOP; y < h - 200; y += LINE) c.drawLine(40, y, w - 40, y, p);
                p.setColor(Fx.alpha(ink, 0.22f));
                c.drawLine(230, 40, 230, h - 200, p);
                c.drawLine(40, h - 200, w - 40, h - 200, p);
                break;
            default: break;
        }
    }

    static void strokes(Canvas c, Model.Page page, int ink) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeJoin(Paint.Join.ROUND);
        for (Model.Stroke s : page.strokes) drawStroke(c, s, ink, p);
    }

    static void drawStroke(Canvas c, Model.Stroke s, int ink, Paint p) {
        int n = s.count();
        if (n == 0) return;
        int col = s.color == Model.INK_AUTO ? ink : s.color;
        float w = s.width;
        switch (s.tool) {
            case Model.TOOL_HIGHLIGHTER: p.setColor(Fx.alpha(col, 0.38f)); p.setStrokeWidth(w * 4.5f); p.setStrokeCap(Paint.Cap.BUTT); break;
            case Model.TOOL_MARKER: p.setColor(col); p.setStrokeWidth(w * 2.4f); p.setStrokeCap(Paint.Cap.ROUND); break;
            case Model.TOOL_PENCIL: p.setColor(Fx.alpha(col, 0.82f)); p.setStrokeWidth(w * 0.8f); p.setStrokeCap(Paint.Cap.ROUND); break;
            default: {
                float pr = 0;
                for (int i = 0; i < n; i++) pr += s.pts[3 * i + 2];
                pr /= n;
                p.setColor(col);
                p.setStrokeWidth(w * (0.75f + 0.5f * Math.min(1f, pr)));
                p.setStrokeCap(Paint.Cap.ROUND);
            }
        }
        if (n == 1) {
            p.setStyle(Paint.Style.FILL);
            c.drawCircle(s.pts[0], s.pts[1], p.getStrokeWidth() / 2f, p);
            p.setStyle(Paint.Style.STROKE);
            return;
        }
        Path path = (Path) s.cache;
        if (path == null) {
            path = new Path();
            path.moveTo(s.pts[0], s.pts[1]);
            for (int i = 1; i < n - 1; i++) {
                float x = s.pts[3 * i], y = s.pts[3 * i + 1];
                float nx = (x + s.pts[3 * (i + 1)]) / 2f, ny = (y + s.pts[3 * (i + 1) + 1]) / 2f;
                path.quadTo(x, y, nx, ny);
            }
            path.lineTo(s.pts[3 * (n - 1)], s.pts[3 * (n - 1) + 1]);
            s.cache = path;
        }
        c.drawPath(path, p);
    }

    static void results(Canvas c, Model.Page page, int accent) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setTypeface(Fx.medium);
        p.setColor(accent);
        p.setTextAlign(Paint.Align.LEFT);
        for (Model.MathResult r : page.results) {
            p.setTextSize(r.size);
            Paint.FontMetrics fm = p.getFontMetrics();
            c.drawText(r.text, r.x, r.y - (fm.ascent + fm.descent) / 2f, p);
        }
    }
}
