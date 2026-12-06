package com.neon.notes;

import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;

import java.util.ArrayList;
import java.util.List;

/** Vector icon set drawn with thick rounded strokes (24 unit grid). No bitmap resources needed. */
final class Icons {
    private Icons() { }

    static final int BACK = 0, MENU = 1, BOOK = 2, ADD_PAGE = 3, STAR = 4, LOCK = 5, UNLOCK = 6, SAVE = 7, UNDO = 8, REDO = 9, TEXT_SIZE = 10,
            BOLD = 11, ITALIC = 12, UNDERLINE = 13, STRIKE = 14, BULLET = 15, ALIGN_L = 16, ALIGN_C = 17, ALIGN_R = 18, COLOR = 19, PEN = 20,
            PENCIL = 21, MARKER = 22, HIGHLIGHTER = 23, ERASER = 24, SEARCH = 25, COMPOSE = 26, TRASH = 27, RESTORE = 28, SETTINGS = 29, CHECK = 30,
            CLOSE = 31, FULLSCREEN = 32, EXIT_FULL = 33, NOTES = 34, SORT = 35, STYLE = 36, PAGE_SETTINGS = 37, PLUS = 38, CHEV_RIGHT = 39,
            ARROW_UP = 40, ARROW_DOWN = 41, ARROW_LEFT = 42, ARROW_RIGHT = 43, LAYOUT_CARDS = 44, LAYOUT_PREVIEW = 45, INFO = 46, IMPORT = 47,
            FILE = 48, KEYBOARD = 49, CHEV_DOWN = 50, CHEV_UP = 51, FONT = 52;

    private static final String[] D = new String[53];
    static {
        D[BACK] = "w1.45 M15 5 L8 12 L15 19";
        D[MENU] = "w1.45 M5 7 H19 M5 12 H19 M5 17 H19";
        D[BOOK] = "M3 6.5 Q7.5 4 12 6.5 V19.5 Q7.5 17 3 19.5 Z|M21 6.5 Q16.5 4 12 6.5 V19.5 Q16.5 17 21 19.5 Z";
        D[ADD_PAGE] = "M6 3 H14 L19 8 V21 H6 Z|M14 3 V8 H19|M12.5 12 V18 M9.5 15 H15.5";
        D[STAR] = "M12 3 L14.6 9 L21 9.6 L16.2 13.8 L17.7 20.2 L12 16.9 L6.3 20.2 L7.8 13.8 L3 9.6 L9.4 9 Z";
        D[LOCK] = "R6 11 12 9 2.5|M8.5 11 V8 C8.5 4.2 15.5 4.2 15.5 8 V11|O12 15.5 1.2";
        D[UNLOCK] = "R6 11 12 9 2.5|M8.5 11 V8 C8.5 4.2 15.5 4.2 15.5 6.2|O12 15.5 1.2";
        D[SAVE] = "M12 4 V15 M7.5 10.5 L12 15 L16.5 10.5 M5 19.5 H19";
        D[UNDO] = "M9 7 L4.5 11.5 L9 16 M5 11.5 H14 C18 11.5 20 14 20 17";
        D[REDO] = "M15 7 L19.5 11.5 L15 16 M19 11.5 H10 C6 11.5 4 14 4 17";
        D[TEXT_SIZE] = "M3 18 L8 6 L13 18 M4.8 14 H11.2 M15 18 L18 11 L21 18 M16.1 16 H19.9";
        D[BOLD] = "G";
        D[ITALIC] = "G";
        D[UNDERLINE] = "G";
        D[STRIKE] = "G";
        D[BULLET] = "O5 7 1.4 O5 12 1.4 O5 17 1.4|M9 7 H20 M9 12 H20 M9 17 H20";
        D[ALIGN_L] = "M4 6 H20 M4 10 H14 M4 14 H20 M4 18 H14";
        D[ALIGN_C] = "M4 6 H20 M7 10 H17 M4 14 H20 M7 18 H17";
        D[ALIGN_R] = "M4 6 H20 M10 10 H20 M4 14 H20 M10 18 H20";
        D[COLOR] = "o12 12 8.5|O8.5 10.5 1.3 O12 7.8 1.3 O15.5 10.5 1.3 O14.5 15 1.3";
        D[PEN] = "M4.5 19.5 L5.3 15.3 L16 4.6 Q17.6 3.2 19.4 4.8 Q21 6.4 19.6 8 L8.7 18.7 Z|M14 6.6 L17.4 10";
        D[PENCIL] = "M5 19 L6 15 L16 5 L19 8 L9 18 Z|M14 7 L17 10";
        D[MARKER] = "M6 20 V16.5 L14 8.5 L17.5 12 L9.5 20 Z|M13 9.5 L16.5 13|M15.5 6 L19 9.5";
        D[HIGHLIGHTER] = "M5.5 14 L12 7.5 L17.5 13 L11 19.5 H6.5 L5.5 18.5 Z|M12 7.5 L15 4.5 L20.5 10 L17.5 13|M3.5 21 H20.5";
        D[ERASER] = "M7.5 19.5 L3.8 15.8 Q3.2 15 3.9 14.2 L13 5 Q14 4 15 5 L19.2 9.2 Q20.2 10.2 19.2 11.2 L10.8 19.5 Z|M10 19.5 H20.5|M8 10 L14.5 16.5";
        D[SEARCH] = "o10.5 10.5 6|M15 15 L20 20";
        D[FONT] = "M2.5 19 L7.5 6 L12.5 19 M4.3 14.5 H10.7|M15.5 19 V9.5 Q15.5 5.5 19.5 5.5 M12.8 10.5 H19";
        D[COMPOSE] = "R3 7 14 14 3.5";
        D[TRASH] = "M5 7 H19 M9 7 V4.5 H15 V7 M7 7 L8 20 H16 L17 7 M10.5 11 V16 M13.5 11 V16";
        D[RESTORE] = "M4.5 9 V4.5 M4.5 9 H9 M4.8 9 C6.5 5.5 10 4 13.5 5 C18 6.3 20.5 11 18.7 15 C17 19 12 20.5 8.5 18.5";
        D[SETTINGS] = "o12 12 3|o12 12 7|M12 2.8 V5 M12 19 V21.2 M2.8 12 H5 M19 12 H21.2 M5.5 5.5 L7 7 M17 17 L18.5 18.5 M5.5 18.5 L7 17 M17 7 L18.5 5.5";
        D[CHECK] = "w1.45 M5 12.5 L10 17.5 L19 7";
        D[CLOSE] = "w1.2 M6 6 L18 18 M18 6 L6 18";
        D[FULLSCREEN] = "M4 9 V4 H9 M15 4 H20 V9 M20 15 V20 H15 M9 20 H4 V15";
        D[EXIT_FULL] = "M9 4 V9 H4 M15 4 V9 H20 M20 15 H15 V20 M4 15 H9 V20";
        D[NOTES] = "R4 4 16 16 4|M8 9 H16 M8 13 H16 M8 17 H12";
        D[SORT] = "R4 4 7 7 2|R13 4 7 7 2|R4 13 7 7 2|R13 13 7 7 2";
        D[STYLE] = "R4 4 16 16 3|M4 9.4 H20 M4 14.6 H20 M9.4 4 V20 M14.6 4 V20";
        D[PAGE_SETTINGS] = "M4 7 H20 M4 12 H20 M4 17 H20|O9 7 2.2 O15.5 12 2.2 O8 17 2.2";
        D[PLUS] = "w1.45 M12 5 V19 M5 12 H19";
        D[CHEV_RIGHT] = "w1.2 M9 5 L16 12 L9 19";
        D[ARROW_UP] = "M12 19 V5 M6 11 L12 5 L18 11";
        D[ARROW_DOWN] = "M12 5 V19 M6 13 L12 19 L18 13";
        D[ARROW_LEFT] = "M19 12 H5 M11 6 L5 12 L11 18";
        D[ARROW_RIGHT] = "M5 12 H19 M13 6 L19 12 L13 18";
        D[LAYOUT_CARDS] = "R4 5 16 6 2.5|R4 13 16 6 2.5";
        D[LAYOUT_PREVIEW] = "R4 4 7 9 2.5|R13 4 7 5 2.5|R4 15 7 5 2.5|R13 11 7 9 2.5";
        D[INFO] = "o12 12 8.5|M12 11 V16.5|O12 8 1";
        D[IMPORT] = "M12 15 V4.5 M7.5 8.5 L12 4 L16.5 8.5 M5 19.5 H19";
        D[FILE] = "M6 3 H14 L19 8 V21 H6 Z|M14 3 V8 H19|M9 13 H16 M9 17 H14";
        D[KEYBOARD] = "R3 6 18 12 3|M7 10 H7.5 M11.5 10 H12 M16.5 10 H17 M8 14 H16";
        D[CHEV_DOWN] = "w1.2 M5 9 L12 16 L19 9";
        D[CHEV_UP] = "w1.2 M5 15 L12 8 L19 15";
    }

    private static final class El { Path stroke = new Path(), fill = new Path(); float wm = 1f; }
    @SuppressWarnings("unchecked")
    private static final List<El>[] CACHE = new List[53];

    /**
     * Splits a compact path such as "M5 7 H19" into command letters and numbers: "M","5","7","H","19".
     * The icon strings glue the command letter to its first number ("M5", "H19", "w1.45"), so splitting on
     * whitespace alone leaves tokens that no command matches and every icon comes out empty.
     */
    private static String[] tokens(String part) {
        List<String> out = new ArrayList<>();
        int n = part.length(), i = 0;
        while (i < n) {
            char ch = part.charAt(i);
            if (Character.isLetter(ch)) { out.add(String.valueOf(ch)); i++; }
            else if (ch == '-' || ch == '.' || Character.isDigit(ch)) {
                int j = i + 1;
                while (j < n && (Character.isDigit(part.charAt(j)) || part.charAt(j) == '.')) j++;
                out.add(part.substring(i, j));
                i = j;
            } else i++;
        }
        return out.toArray(new String[0]);
    }

    private static List<El> parse(int id) {
        if (CACHE[id] != null) return CACHE[id];
        List<El> out = new ArrayList<>();
        for (String part : D[id].split("\\|")) {
            El e = new El();
            String[] t = tokens(part);
            int i = 0;
            float x = 0, y = 0, sx = 0, sy = 0;
            while (i < t.length) {
                String c = t[i++];
                switch (c) {
                    case "w": e.wm = f(t, i); i += 1; break;
                    case "M": x = sx = f(t, i); y = sy = f(t, i + 1); e.stroke.moveTo(x, y); i += 2; break;
                    case "L": x = f(t, i); y = f(t, i + 1); e.stroke.lineTo(x, y); i += 2; break;
                    case "H": x = f(t, i); e.stroke.lineTo(x, y); i += 1; break;
                    case "V": y = f(t, i); e.stroke.lineTo(x, y); i += 1; break;
                    case "C": e.stroke.cubicTo(f(t, i), f(t, i + 1), f(t, i + 2), f(t, i + 3), f(t, i + 4), f(t, i + 5)); x = f(t, i + 4); y = f(t, i + 5); i += 6; break;
                    case "Q": e.stroke.quadTo(f(t, i), f(t, i + 1), f(t, i + 2), f(t, i + 3)); x = f(t, i + 2); y = f(t, i + 3); i += 4; break;
                    case "Z": e.stroke.close(); x = sx; y = sy; break;
                    case "R": e.stroke.addRoundRect(new RectF(f(t, i), f(t, i + 1), f(t, i) + f(t, i + 2), f(t, i + 1) + f(t, i + 3)), f(t, i + 4), f(t, i + 4), Path.Direction.CW); i += 5; break;
                    case "O": e.fill.addCircle(f(t, i), f(t, i + 1), f(t, i + 2), Path.Direction.CW); i += 3; break;
                    case "o": e.stroke.addCircle(f(t, i), f(t, i + 1), f(t, i + 2), Path.Direction.CW); i += 3; break;
                    default: break;
                }
            }
            out.add(e);
        }
        CACHE[id] = out;
        return out;
    }

    private static float f(String[] t, int i) { return Float.parseFloat(t[i]); }

    private static final Paint P = new Paint(Paint.ANTI_ALIAS_FLAG);

    /** Draws an icon centred at (cx, cy) with the given size; hi/lo make a diagonal gradient like the Neon reference. */
    static void draw(Canvas c, int id, float cx, float cy, float size, int hi, int lo, boolean filled) {
        Paint p = P;
        p.reset();
        p.setAntiAlias(true);
        c.save();
        c.translate(cx - size / 2f, cy - size / 2f);
        float s = size / 24f;
        c.scale(s, s);
        p.setShader(new LinearGradient(0, 0, 24, 24, hi, lo, Shader.TileMode.CLAMP));
        if (id == COMPOSE) { drawCompose(c, p, hi, lo); c.restore(); return; }
        if (id == SEARCH) { drawGlassSearch(c, p, hi, lo); c.restore(); return; }
        if (id == BOLD || id == ITALIC || id == UNDERLINE || id == STRIKE) {
            p.setTypeface(id == ITALIC ? android.graphics.Typeface.create(Fx.semibold, android.graphics.Typeface.ITALIC) : Fx.semibold);
            p.setTextSize(21);
            p.setTextAlign(Paint.Align.CENTER);
            String g = id == BOLD ? "B" : id == ITALIC ? "I" : id == UNDERLINE ? "U" : "S";
            c.drawText(g, 12, 18.5f, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(2f);
            p.setStrokeCap(Paint.Cap.ROUND);
            if (id == UNDERLINE) c.drawLine(5.5f, 21.2f, 18.5f, 21.2f, p);
            if (id == STRIKE) c.drawLine(4, 12.5f, 20, 12.5f, p);
            c.restore();
            return;
        }
        for (El e : parse(id)) {
            if (!e.fill.isEmpty()) { p.setStyle(Paint.Style.FILL); c.drawPath(e.fill, p); }
            if (!e.stroke.isEmpty()) {
                if (filled && id == STAR) { p.setStyle(Paint.Style.FILL_AND_STROKE); }
                else p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(2.2f * e.wm);
                p.setStrokeCap(Paint.Cap.ROUND);
                p.setStrokeJoin(Paint.Join.ROUND);
                c.drawPath(e.stroke, p);
            }
        }
        c.restore();
    }

    // ---- glass magnifier (from the supplied SVG): a soft filled body plus a bright rim
    private static final String SEARCH_BODY = "M21.414,18.586c-0.287-0.287-1.942-1.942-2.801-2.801l0,0C19.487,14.398,20,12.76,20,11 c0-4.971-4.029-9-9-9s-9,4.029-9,9c0,4.971,4.029,9,9,9c1.761,0,3.398-0.513,4.785-1.387c0,0,0,0,0,0 c0.859,0.859,2.514,2.514,2.801,2.801c0.781,0.781,2.047,0.781,2.828,0C22.195,20.633,22.195,19.367,21.414,18.586z M11,16 c-2.761,0-5-2.239-5-5s2.239-5,5-5s5,2.239,5,5S13.761,16,11,16z";
    private static final String SEARCH_RIM = "M11,2.5c4.687,0,8.5,3.813,8.5,8.5 c0,1.595-0.453,3.158-1.31,4.518l-0.213,0.338l0.282,0.282l2.801,2.801C21.344,19.223,21.5,19.599,21.5,20 c0,0.401-0.156,0.777-0.439,1.061C20.777,21.344,20.401,21.5,20,21.5s-0.777-0.156-1.061-0.439l-2.801-2.801l-0.282-0.282 l-0.338,0.213C14.158,19.047,12.595,19.5,11,19.5c-4.687,0-8.5-3.813-8.5-8.5S6.313,2.5,11,2.5 M11,16.5 c3.033,0,5.5-2.467,5.5-5.5S14.033,5.5,11,5.5S5.5,7.967,5.5,11S7.967,16.5,11,16.5 M11,2c-4.971,0-9,4.029-9,9 c0,4.971,4.029,9,9,9c1.761,0,3.398-0.513,4.785-1.387c0,0,0,0,0,0c0,0,0,0,0,0c0,0,0,0,0,0c0.859,0.859,2.514,2.514,2.801,2.801 C18.976,21.805,19.488,22,20,22c0.512,0,1.024-0.195,1.414-0.586c0.781-0.781,0.781-2.047,0-2.828 c-0.287-0.287-1.942-1.942-2.801-2.801C19.487,14.398,20,12.76,20,11C20,6.029,15.971,2,11,2L11,2z M11,16c-2.761,0-5-2.239-5-5 c0-2.761,2.239-5,5-5c2.761,0,5,2.239,5,5C16,13.761,13.761,16,11,16L11,16z";
    private static Path searchBody, searchRim;

    private static Path build(String d) {
        final Path path = new Path();
        com.neon.notes.core.PathData.parse(d, new com.neon.notes.core.PathData.Sink() {
            @Override public void moveTo(float x, float y) { path.moveTo(x, y); }
            @Override public void lineTo(float x, float y) { path.lineTo(x, y); }
            @Override public void cubicTo(float a, float b, float c, float dd, float x, float y) { path.cubicTo(a, b, c, dd, x, y); }
            @Override public void close() { path.close(); }
        });
        return path;
    }

    private static void drawGlassSearch(Canvas c, Paint p, int hi, int lo) {
        if (searchBody == null) { searchBody = build(SEARCH_BODY); searchRim = build(SEARCH_RIM); }
        p.setStyle(Paint.Style.FILL);
        p.setShader(new LinearGradient(2, 2, 22, 22, (hi & 0xFFFFFF) | 0xA6000000, (lo & 0xFFFFFF) | 0x80000000, Shader.TileMode.CLAMP));
        c.drawPath(searchBody, p);
        p.setShader(new LinearGradient(2, 2, 22, 22, new int[]{(hi & 0xFFFFFF) | 0xFF000000, (hi & 0xFFFFFF), (hi & 0xFFFFFF) | 0xB0000000}, new float[]{0f, 0.5f, 1f}, Shader.TileMode.CLAMP));
        c.drawPath(searchRim, p);
    }

    /** Compose icon like the prototype: a filled glass square with a pen crossing its top-right corner. */
    private static void drawCompose(Canvas c, Paint p, int hi, int lo) {
        int layer = c.saveLayer(0, 0, 24, 24, null);
        p.setStyle(Paint.Style.FILL);
        p.setShader(new LinearGradient(3, 4, 19, 21, hi, lo, Shader.TileMode.CLAMP));
        c.drawRoundRect(new RectF(2.5f, 6.5f, 17.5f, 21.5f), 3.6f, 3.6f, p);
        // knock the pen out of the square first so it reads as a separate piece
        p.setShader(null);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(6.2f);
        p.setXfermode(new android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR));
        c.drawLine(11.2f, 13.2f, 18.6f, 5.8f, p);
        p.setXfermode(null);
        p.setShader(new LinearGradient(10, 14, 20, 4, hi, hi, Shader.TileMode.CLAMP));
        p.setStrokeWidth(3.6f);
        c.drawLine(11.2f, 13.2f, 18.4f, 6.0f, p);
        p.setStrokeWidth(0f);
        p.setStyle(Paint.Style.FILL);
        c.drawCircle(19.4f, 5f, 1.3f, p);
        c.restoreToCount(layer);
    }
}
