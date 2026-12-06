package com.neon.notes;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.Paint;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;

import com.neon.notes.core.Model;

/** One notebook page: background, rich-text layer and ink layer share the same logical 800-unit coordinate space. */
final class PageView extends FrameLayout {
    static final float MARGIN_X = 48f, EDITOR_TOP = 70f;

    final Model.Note note;
    final Model.Page page;
    final EditorText editor;
    final DrawingView draw;
    final float scale;
    private final boolean dark;
    private final boolean paper;
    private int bg, ink;

    PageView(Context c, Palette pal, Model.Note note, Model.Page page, float widthPx, DrawingView.Host host, boolean paper) {
        super(c);
        this.note = note; this.page = page; this.paper = paper; this.dark = pal.dark;
        this.scale = widthPx / Model.PAGE_W;
        setWillNotDraw(false);
        editor = new EditorText(c);
        editor.scale = scale;
        editor.accent = pal.accent;
        editor.setTypeface(Fx.regular);
        editor.setHint("Start writing, or draw and handwrite math anywhere");
        draw = new DrawingView(c, page, host);
        draw.scale = scale;
        addView(editor, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        addView(draw, new LayoutParams(0, 0));
        editor.load(page.text, page.runs);
        applyStyle();
        if (paper) {
            setElevation(Fx.dp(3));
            setOutlineProvider(new ViewOutlineProvider() {
                @Override public void getOutline(View v, Outline o) { o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), Fx.dp(16)); }
            });
            setClipToOutline(true);
        }
    }

    void applyStyle() {
        bg = PageRenderer.pageColor(note, dark);
        ink = PageRenderer.inkFor(bg);
        editor.setTextColor(ink);
        editor.setHintTextColor(Fx.alpha(ink, 0.35f));
        editor.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, (float) editor.defaultSize * scale);
        int fm = editor.getPaint().getFontMetricsInt(null);
        editor.setLineSpacing(Math.max(0f, PageRenderer.LINE * scale - fm), 1f);
        editor.setHighlightColor(Fx.alpha(editor.accent, 0.35f));
        draw.ink = ink;
        draw.accent = editor.accent;
        boolean locked = page.locked;
        editor.setEnabled(!locked);
        editor.setTextColor(ink);
        invalidate();
        draw.invalidate();
    }

    void setLocked(boolean l) { page.locked = l; applyStyle(); }

    @Override protected void onMeasure(int wSpec, int hSpec) {
        int w = MeasureSpec.getSize(wSpec);
        int ew = Math.max(1, Math.round(w - 2 * MARGIN_X * scale));
        editor.measure(MeasureSpec.makeMeasureSpec(ew, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
        float needed = EDITOR_TOP + editor.getMeasuredHeight() / scale + 140f;
        if (needed > page.height) page.height = needed;
        int h = Math.round(page.height * scale);
        draw.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY));
        setMeasuredDimension(w, h);
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int ex = Math.round(MARGIN_X * scale), ey = Math.round(EDITOR_TOP * scale);
        editor.layout(ex, ey, ex + editor.getMeasuredWidth(), ey + editor.getMeasuredHeight());
        draw.layout(0, 0, r - l, b - t);
    }

    @Override protected void onDraw(Canvas c) {
        c.save();
        c.scale(scale, scale);
        PageRenderer.background(c, Model.PAGE_W, getHeight() / scale, note.bgStyle, bg, ink);
        c.restore();
        if (page.locked) {
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setColor(Fx.alpha(ink, 0.35f));
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Fx.dp(2));
            c.drawRoundRect(Fx.dp(6), Fx.dp(6), getWidth() - Fx.dp(6), getHeight() - Fx.dp(6), Fx.dp(12), Fx.dp(12), p);
        }
    }

    void syncToModel() {
        page.text = editor.getText().toString();
        page.runs = RichText.serialize(editor.getText(), scale);
    }

    /** Vertical position (px, inside this view) of a character offset. */
    int yOfOffset(int off) {
        android.text.Layout l = editor.getLayout();
        if (l == null) return 0;
        return editor.getTop() + l.getLineTop(l.getLineForOffset(Math.min(off, editor.length())));
    }
}
