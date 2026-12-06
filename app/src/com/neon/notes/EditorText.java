package com.neon.notes;

import android.content.Context;
import android.text.Editable;
import android.text.Spannable;
import android.text.TextWatcher;
import android.util.AttributeSet;
import android.widget.EditText;

import com.neon.notes.core.TypedMath;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Rich text field with pending styles, bullet continuation and always-on typed math. */
final class EditorText extends EditText {
    interface Listener { void onEdited(EditorText t); void onCursorChanged(EditorText t); }

    static final class Snap {
        String text;
        List<Object> runs;
        int selStart, selEnd;
        boolean same(Snap o) { return o != null && text.equals(o.text) && runs.toString().equals(o.runs.toString()); }
    }

    Listener listener;
    float scale = 1f;
    int accent = 0xFF00AA99;
    double defaultSize = 24;
    boolean degrees;
    int digits = 8;
    private final Map<String, Object> pending = new HashMap<>();
    private boolean suppress, editedMark;
    private int expectedCursor = -1, lastStart, lastCount, lastBefore;
    private String dismissed;

    EditorText(Context c) {
        super(c);
        setBackground(null);
        setPadding(0, 0, 0, 0);
        setGravity(android.view.Gravity.TOP | android.view.Gravity.START);
        setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE | android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        setHorizontallyScrolling(false);
        setTextIsSelectable(false);
        setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {
                if (suppress) return;
                if (after < count) {
                    Editable e = getText();
                    for (RichText.MathMark m : e.getSpans(0, e.length(), RichText.MathMark.class)) {
                        int ms = e.getSpanStart(m), me = e.getSpanEnd(m);
                        if (start < me && start + count > ms && !(start <= ms && start + count >= me)) editedMark = true;
                    }
                }
            }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (suppress) return;
                lastStart = start; lastCount = count; lastBefore = before;
                expectedCursor = start + count;
            }
            @Override public void afterTextChanged(Editable e) {
                if (suppress) return;
                suppress = true;
                try {
                    if (lastCount > 0) applyPending(e, lastStart, lastStart + lastCount);
                    bulletContinue(e);
                    typedMath(e);
                } finally { suppress = false; }
                if (listener != null) listener.onEdited(EditorText.this);
            }
        });
    }

    // ---------- styles
    private void applyPending(Editable e, int s, int en) {
        String[] types = {"b", "i", "u", "s"};
        for (String t : types) {
            boolean want = pending.containsKey(t) ? (Boolean) pending.get(t) : (s > 0 && RichText.has(e, t, s - 1) && !isNewParagraph(e, s));
            if (want != RichText.has(e, t, s) || want != RichText.has(e, t, en - 1)) RichText.setFlag(e, t, s, en, want, 1, scale, accent);
        }
        double sz = pending.containsKey("sz") ? (Double) pending.get("sz") : (s > 0 ? RichText.valueAt(e, "sz", s - 1, scale, defaultSize) : defaultSize);
        if (Math.abs(sz - RichText.valueAt(e, "sz", s, scale, defaultSize)) > 0.01) RichText.setFlag(e, "sz", s, en, Math.abs(sz - defaultSize) > 0.01, sz, scale, accent);
        double ff = pending.containsKey("ff") ? (Double) pending.get("ff") : (s > 0 ? RichText.valueAt(e, "ff", s - 1, scale, 0) : 0);
        if (Math.abs(ff - RichText.valueAt(e, "ff", s, scale, 0)) > 0.01) RichText.setFlag(e, "ff", s, en, ff > 0.5, ff, scale, accent);
        if (pending.containsKey("fg")) RichText.setFlag(e, "fg", s, en, (Integer) pending.get("fg") != 0, (Integer) pending.get("fg"), scale, accent);
        else if (s > 0 && !RichText.has(e, "fg", s - 1) && RichText.has(e, "fg", s)) RichText.setFlag(e, "fg", s, en, false, 0, scale, accent);
    }

    private static boolean isNewParagraph(Editable e, int s) { return false; }

    private void bulletContinue(Editable e) {
        if (lastCount != 1 || lastBefore != 0 || lastStart >= e.length() || e.charAt(lastStart) != '\n') return;
        String t = e.toString();
        int ps = t.lastIndexOf('\n', lastStart - 1) + 1;
        if (!t.startsWith("• ", ps)) return;
        if (t.substring(ps, lastStart).equals("• ")) { e.delete(ps, lastStart + 1); setSelection(ps); return; }
        e.insert(lastStart + 1, "• ");
        setSelection(lastStart + 3);
    }

    private void typedMath(Editable e) {
        int sel = getSelectionStart();
        if (sel < 0) sel = Math.min(e.length(), lastStart + lastCount);
        String t = e.toString();
        int ls = t.lastIndexOf('\n', Math.max(0, sel) - 1) + 1;
        int le = t.indexOf('\n', sel);
        if (le < 0) le = t.length();
        if (ls > le) return;
        String line = t.substring(ls, le);
        RichText.MathMark mark = null;
        for (RichText.MathMark m : e.getSpans(ls, le, RichText.MathMark.class)) {
            if (e.getSpanEnd(m) <= e.getSpanStart(m)) { e.removeSpan(m); continue; }
            if (mark == null) mark = m;
        }
        int ms = mark == null ? -1 : e.getSpanStart(mark) - ls, me = mark == null ? -1 : e.getSpanEnd(mark) - ls;
        if (mark != null && editedMark) { // user backspaced the result: dismiss it until the expression changes
            editedMark = false;
            int eq = line.lastIndexOf('=', ms);
            dismissed = eq >= 0 ? TypedMath.extract(line, eq) : null;
            e.removeSpan(mark);
            e.delete(ls + ms, ls + me);
            return;
        }
        editedMark = false;
        TypedMath.Action a = TypedMath.forLine(line, ms, me, dismissed, degrees, digits);
        if (a == null) return;
        for (RichText.MathMark m : e.getSpans(ls, le, RichText.MathMark.class)) e.removeSpan(m);
        e.replace(ls + a.start, ls + a.end, a.insert);
        if (a.markStart >= 0) {
            e.setSpan(new RichText.MathMark(accent), ls + a.markStart, ls + a.markEnd, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            if (ms < 0) setSelection(ls + a.markEnd);
        }
    }

    // ---------- toolbar API
    boolean flag(String type) {
        int s = getSelectionStart(), en = getSelectionEnd();
        if (s != en) return RichText.has(getText(), type, Math.min(s, en));
        if (pending.containsKey(type)) return (Boolean) pending.get(type);
        return s > 0 && RichText.has(getText(), type, s - 1);
    }

    void toggle(String type) {
        int s = getSelectionStart(), en = getSelectionEnd();
        boolean on = !flag(type);
        if (s != en) {
            suppress = true;
            RichText.setFlag(getText(), type, Math.min(s, en), Math.max(s, en), on, 1, scale, accent);
            suppress = false;
            if (listener != null) listener.onEdited(this);
        } else { pending.put(type, on); expectedCursor = s; }
        if (listener != null) listener.onCursorChanged(this);
    }

    double sizeNow() {
        int s = getSelectionStart(), en = getSelectionEnd();
        if (s != en) return RichText.valueAt(getText(), "sz", Math.min(s, en), scale, defaultSize);
        if (pending.containsKey("sz")) return (Double) pending.get("sz");
        return s > 0 ? RichText.valueAt(getText(), "sz", s - 1, scale, defaultSize) : defaultSize;
    }

    void setSize(double v) {
        int s = getSelectionStart(), en = getSelectionEnd();
        if (s != en) {
            suppress = true;
            RichText.setFlag(getText(), "sz", Math.min(s, en), Math.max(s, en), Math.abs(v - defaultSize) > 0.01, v, scale, accent);
            suppress = false;
            if (listener != null) listener.onEdited(this);
        } else { pending.put("sz", v); expectedCursor = s; }
    }

    int fontNow() {
        int s = getSelectionStart(), en = getSelectionEnd();
        if (s != en) return (int) RichText.valueAt(getText(), "ff", Math.min(s, en), scale, 0);
        if (pending.containsKey("ff")) return (int) (double) (Double) pending.get("ff");
        return s > 0 ? (int) RichText.valueAt(getText(), "ff", s - 1, scale, 0) : 0;
    }

    void setFont(int index) {
        int s = getSelectionStart(), en = getSelectionEnd();
        if (s != en) {
            suppress = true;
            RichText.setFlag(getText(), "ff", Math.min(s, en), Math.max(s, en), index > 0, index, scale, accent);
            suppress = false;
            if (listener != null) listener.onEdited(this);
        } else { pending.put("ff", (double) index); expectedCursor = s; }
    }

    void setColor(int color) {
        int s = getSelectionStart(), en = getSelectionEnd();
        if (s != en) {
            suppress = true;
            RichText.setFlag(getText(), "fg", Math.min(s, en), Math.max(s, en), color != 0, color, scale, accent);
            suppress = false;
            if (listener != null) listener.onEdited(this);
        } else { pending.put("fg", color); expectedCursor = s; }
    }

    void cycleAlignment() {
        int s = Math.max(0, getSelectionStart()), en = Math.max(s, getSelectionEnd());
        int next = (RichText.alignmentAt(getText(), s) + 1) % 3;
        suppress = true;
        RichText.setAlignment(getText(), s, en, next);
        suppress = false;
        if (listener != null) { listener.onEdited(this); listener.onCursorChanged(this); }
    }

    int alignment() { return RichText.alignmentAt(getText(), Math.max(0, getSelectionStart())); }

    void toggleBullets() {
        Editable e = getText();
        int s = Math.max(0, Math.min(getSelectionStart(), getSelectionEnd())), en = Math.max(getSelectionStart(), getSelectionEnd());
        String t = e.toString();
        int ps = t.lastIndexOf('\n', s - 1) + 1;
        List<Integer> starts = new ArrayList<>();
        int p = ps;
        while (p <= Math.min(en, t.length())) {
            starts.add(p);
            int nl = t.indexOf('\n', p);
            if (nl < 0 || nl >= en) break;
            p = nl + 1;
        }
        boolean allBullets = true;
        for (int st : starts) if (!t.startsWith("• ", st)) allBullets = false;
        suppress = true;
        for (int i = starts.size() - 1; i >= 0; i--) {
            int st = starts.get(i);
            if (allBullets) e.delete(st, st + 2); else e.insert(st, "• ");
        }
        suppress = false;
        if (listener != null) listener.onEdited(this);
    }

    boolean bulletHere() {
        String t = getText().toString();
        int s = Math.max(0, getSelectionStart());
        return t.startsWith("• ", t.lastIndexOf('\n', s - 1) + 1);
    }

    // ---------- snapshots (undo/redo, saving)
    Snap snapshot() {
        Snap s = new Snap();
        s.text = getText().toString();
        s.runs = RichText.serialize(getText(), scale);
        s.selStart = getSelectionStart(); s.selEnd = getSelectionEnd();
        return s;
    }

    void restore(Snap s) {
        suppress = true;
        try {
            RichText.apply(getText(), s.text, s.runs, scale, accent);
            int n = getText().length();
            setSelection(Math.max(0, Math.min(n, s.selStart)), Math.max(0, Math.min(n, s.selEnd)));
        } finally { suppress = false; }
        pending.clear();
    }

    void load(String text, List<Object> runs) {
        suppress = true;
        try { RichText.apply(getText(), text, runs, scale, accent); } finally { suppress = false; }
    }

    @Override protected void onSelectionChanged(int selStart, int selEnd) {
        super.onSelectionChanged(selStart, selEnd);
        if (!suppress && expectedCursor >= 0 && selStart != expectedCursor && selStart == selEnd) { pending.clear(); expectedCursor = -1; }
        if (listener != null) listener.onCursorChanged(this);
    }
}
