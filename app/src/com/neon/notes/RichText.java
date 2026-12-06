package com.neon.notes;

import android.graphics.Typeface;
import android.text.Editable;
import android.text.Layout;
import android.text.Spannable;
import android.text.Spanned;
import android.text.style.AbsoluteSizeSpan;
import android.text.style.AlignmentSpan;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.MetricAffectingSpan;
import android.text.TextPaint;
import android.text.style.StrikethroughSpan;
import android.text.style.StyleSpan;
import android.text.style.UnderlineSpan;

import java.util.ArrayList;
import java.util.List;

/** Converts between styled Editable text and the portable run list stored in the note file. */
final class RichText {
    private RichText() { }

    /** Marks an automatically inserted math result so it can be recalculated. */
    static final class MathMark extends ForegroundColorSpan { MathMark(int c) { super(c); } }
    /** Temporary search highlight (never saved). */
    static final class SearchSpan extends BackgroundColorSpan { SearchSpan(int c) { super(c); } }

    /** Fonts offered in the editor. Index 0 is the app font (Fredoka) and is stored as "no span". */
    static final String[] FONT_NAMES = {"Fredoka", "Sans", "Serif", "Monospace", "Handwriting", "Casual", "Condensed", "Rounded", "Typewriter"};
    private static final String[] FONT_FAMILY = {null, "sans-serif", "serif", "monospace", "cursive", "casual", "sans-serif-condensed", "sans-serif-medium", "serif-monospace"};

    static Typeface fontFace(int i) {
        if (i <= 0 || i >= FONT_FAMILY.length) return Fx.regular;
        Typeface t = Typeface.create(FONT_FAMILY[i], Typeface.NORMAL);
        return t == null ? Fx.regular : t;
    }

    /** Applies one of the fonts above while keeping bold / italic from other spans. */
    static final class FontSpan extends MetricAffectingSpan {
        final int index;
        FontSpan(int index) { this.index = index; }
        private void fix(TextPaint tp) {
            Typeface old = tp.getTypeface();
            int style = old == null ? 0 : old.getStyle();
            tp.setTypeface(Typeface.create(fontFace(index), style));
        }
        @Override public void updateDrawState(TextPaint tp) { fix(tp); }
        @Override public void updateMeasureState(TextPaint tp) { fix(tp); }
    }

    private static final int FLAGS = Spanned.SPAN_EXCLUSIVE_EXCLUSIVE;

    static Object make(String type, double value, float scale, int accent) {
        switch (type) {
            case "b": return new StyleSpan(Typeface.BOLD);
            case "i": return new StyleSpan(Typeface.ITALIC);
            case "u": return new UnderlineSpan();
            case "s": return new StrikethroughSpan();
            case "sz": return new AbsoluteSizeSpan(Math.max(1, Math.round((float) value * scale)), false);
            case "fg": return new ForegroundColorSpan((int) (long) value);
            case "mr": return new MathMark(accent);
            case "ff": return new FontSpan((int) value);
            default: return null;
        }
    }

    static String typeOf(Object o) {
        if (o instanceof MathMark) return "mr";
        if (o instanceof FontSpan) return "ff";
        if (o instanceof StyleSpan) { int s = ((StyleSpan) o).getStyle(); return s == Typeface.BOLD ? "b" : s == Typeface.ITALIC ? "i" : s == Typeface.BOLD_ITALIC ? "bi" : null; }
        if (o instanceof UnderlineSpan) return "u";
        if (o instanceof StrikethroughSpan) return "s";
        if (o instanceof AbsoluteSizeSpan) return "sz";
        if (o instanceof ForegroundColorSpan && !(o instanceof SearchSpan)) return "fg";
        return null;
    }

    private static double valueOf(Object o, float scale) {
        if (o instanceof AbsoluteSizeSpan) return ((AbsoluteSizeSpan) o).getSize() / scale;
        if (o instanceof FontSpan) return ((FontSpan) o).index;
        if (o instanceof ForegroundColorSpan) return ((ForegroundColorSpan) o).getForegroundColor();
        return 1;
    }

    static void apply(Editable e, String text, List<Object> runs, float scale, int accent) {
        e.replace(0, e.length(), text);
        for (Object s : e.getSpans(0, e.length(), Object.class)) if (typeOf(s) != null || s instanceof AlignmentSpan) e.removeSpan(s);
        int n = e.length();
        for (Object o : runs) {
            if (!(o instanceof List)) continue;
            List<?> r = (List<?>) o;
            if (r.size() < 4) continue;
            String type = String.valueOf(r.get(0));
            int s = Math.max(0, ((Number) r.get(1)).intValue()), en = Math.min(n, ((Number) r.get(2)).intValue());
            double v = ((Number) r.get(3)).doubleValue();
            if (en <= s) continue;
            if (type.equals("al")) {
                int al = (int) v;
                e.setSpan(new AlignmentSpan.Standard(al == 1 ? Layout.Alignment.ALIGN_CENTER : al == 2 ? Layout.Alignment.ALIGN_OPPOSITE : Layout.Alignment.ALIGN_NORMAL), s, en, Spanned.SPAN_PARAGRAPH);
                continue;
            }
            Object span = make(type, v, scale, accent);
            if (span != null) e.setSpan(span, s, en, FLAGS);
        }
    }

    static List<Object> serialize(Spanned e, float scale) {
        List<Object> out = new ArrayList<>();
        for (Object o : e.getSpans(0, e.length(), Object.class)) {
            int s = e.getSpanStart(o), en = e.getSpanEnd(o);
            if (en <= s) continue;
            if (o instanceof AlignmentSpan.Standard) {
                Layout.Alignment a = ((AlignmentSpan.Standard) o).getAlignment();
                out.add(run("al", s, en, a == Layout.Alignment.ALIGN_CENTER ? 1 : a == Layout.Alignment.ALIGN_OPPOSITE ? 2 : 0));
                continue;
            }
            String t = typeOf(o);
            if (t == null) continue;
            if (t.equals("bi")) { out.add(run("b", s, en, 1)); out.add(run("i", s, en, 1)); }
            else out.add(run(t, s, en, valueOf(o, scale)));
        }
        return out;
    }

    private static List<Object> run(String t, int s, int e, double v) {
        List<Object> r = new ArrayList<>(4);
        r.add(t); r.add((double) s); r.add((double) e); r.add(v);
        return r;
    }

    private static boolean matches(Object span, String type) {
        String t = typeOf(span);
        if (t == null) return false;
        if (t.equals("bi")) return type.equals("b") || type.equals("i");
        return t.equals(type);
    }

    static boolean has(Spanned e, String type, int pos) {
        for (Object o : e.getSpans(pos, pos + 1, Object.class)) if (matches(o, type) && e.getSpanStart(o) <= pos && e.getSpanEnd(o) > pos) return true;
        return false;
    }

    static double valueAt(Spanned e, String type, int pos, float scale, double def) {
        if (pos < 0 || pos >= e.length()) return def;
        for (Object o : e.getSpans(pos, pos + 1, Object.class)) if (matches(o, type) && e.getSpanStart(o) <= pos && e.getSpanEnd(o) > pos) return valueOf(o, scale);
        return def;
    }

    /** Turns a character style on or off over a range, splitting existing spans so nothing else changes. */
    static void setFlag(Editable e, String type, int s, int en, boolean on, double value, float scale, int accent) {
        if (en <= s) return;
        for (Object o : e.getSpans(s, en, Object.class)) {
            if (!matches(o, type)) continue;
            int os = e.getSpanStart(o), oe = e.getSpanEnd(o);
            String ot = typeOf(o);
            double ov = valueOf(o, scale);
            e.removeSpan(o);
            if (ot.equals("bi")) { // split bold-italic into the other half
                String keep = type.equals("b") ? "i" : "b";
                e.setSpan(make(keep, 1, scale, accent), os, oe, FLAGS);
                if (os < s) e.setSpan(make(type, 1, scale, accent), os, s, FLAGS);
                if (oe > en) e.setSpan(make(type, 1, scale, accent), en, oe, FLAGS);
                continue;
            }
            if (os < s) e.setSpan(make(ot, ov, scale, accent), os, s, FLAGS);
            if (oe > en) e.setSpan(make(ot, ov, scale, accent), en, oe, FLAGS);
        }
        if (on) e.setSpan(make(type, value, scale, accent), s, en, FLAGS);
    }

    static void setAlignment(Editable e, int s, int en, int align) {
        String t = e.toString();
        int ps = t.lastIndexOf('\n', Math.max(0, s) - 1) + 1;
        int pe = t.indexOf('\n', en);
        pe = pe < 0 ? t.length() : pe + 1;
        for (AlignmentSpan.Standard a : e.getSpans(ps, pe, AlignmentSpan.Standard.class)) e.removeSpan(a);
        if (align != 0 && pe > ps)
            e.setSpan(new AlignmentSpan.Standard(align == 1 ? Layout.Alignment.ALIGN_CENTER : Layout.Alignment.ALIGN_OPPOSITE), ps, pe, Spanned.SPAN_PARAGRAPH);
    }

    static int alignmentAt(Spanned e, int pos) {
        for (AlignmentSpan.Standard a : e.getSpans(Math.max(0, pos), Math.min(e.length(), pos + 1), AlignmentSpan.Standard.class)) {
            Layout.Alignment al = a.getAlignment();
            return al == Layout.Alignment.ALIGN_CENTER ? 1 : al == Layout.Alignment.ALIGN_OPPOSITE ? 2 : 0;
        }
        return 0;
    }
}
