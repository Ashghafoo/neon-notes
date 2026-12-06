package com.neon.notes;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.pdf.PdfDocument;
import android.text.SpannableStringBuilder;
import android.text.StaticLayout;
import android.text.TextPaint;

import com.neon.notes.core.DocxWriter;
import com.neon.notes.core.Model;
import com.neon.notes.core.NeonFile;
import com.neon.notes.core.TextExport;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

/** Builds the bytes of every export format. Runs off the main thread on a private copy of the note. */
final class Exporter {
    private Exporter() { }

    static final int NEON = 0, DOCX = 1, PDF = 2, TXT = 3;

    static String extension(int f) { return f == NEON ? ".neon" : f == DOCX ? ".docx" : f == PDF ? ".pdf" : ".txt"; }

    static String mime(int f) {
        switch (f) {
            case DOCX: return "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
            case PDF: return "application/pdf";
            case TXT: return "text/plain";
            default: return "application/octet-stream";
        }
    }

    static byte[] build(Model.Note n, int f, int accent) throws Exception {
        switch (f) {
            case NEON: return NeonFile.write(n);
            case TXT: return TextExport.export(n).getBytes("UTF-8");
            case DOCX: return docx(n);
            default: return pdf(n, accent);
        }
    }

    private static byte[] docx(Model.Note n) throws Exception {
        List<byte[]> imgs = new ArrayList<>();
        List<int[]> sizes = new ArrayList<>();
        for (Model.Page p : n.pages) {
            if (p.strokes.isEmpty()) { imgs.add(null); sizes.add(null); continue; }
            float maxY = 200;
            for (Model.Stroke s : p.strokes) maxY = Math.max(maxY, s.bounds()[3] + 40);
            for (Model.MathResult r : p.results) maxY = Math.max(maxY, r.y + r.size);
            float scale = 1.5f;
            int w = (int) (Model.PAGE_W * scale), h = (int) (Math.min(maxY, p.height) * scale);
            Bitmap bmp = Bitmap.createBitmap(w, Math.max(1, h), Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(bmp);
            c.drawColor(0xFFFFFFFF);
            c.scale(scale, scale);
            PageRenderer.strokes(c, p, 0xFF000000);
            PageRenderer.results(c, p, 0xFF0F766E);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            bmp.compress(Bitmap.CompressFormat.PNG, 100, bo);
            bmp.recycle();
            imgs.add(bo.toByteArray());
            sizes.add(new int[]{w, h});
        }
        return DocxWriter.write(n, imgs, sizes);
    }

    private static byte[] pdf(Model.Note n, int accent) throws Exception {
        PdfDocument doc = new PdfDocument();
        float pw = 595f, scale = pw / Model.PAGE_W;
        int bg = PageRenderer.pageColor(n, false), ink = PageRenderer.inkFor(bg);
        for (int i = 0; i < n.pages.size(); i++) {
            Model.Page p = n.pages.get(i);
            int ph = Math.round(p.height * scale);
            PdfDocument.Page page = doc.startPage(new PdfDocument.PageInfo.Builder((int) pw, ph, i + 1).create());
            Canvas c = page.getCanvas();
            c.save();
            c.scale(scale, scale);
            PageRenderer.background(c, Model.PAGE_W, p.height, n.bgStyle, bg, ink);
            c.restore();
            if (!p.text.isEmpty()) {
                SpannableStringBuilder sb = new SpannableStringBuilder();
                RichText.apply(sb, p.text, p.runs, scale, accent);
                TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
                tp.setTypeface(Fx.regular);
                tp.setColor(ink);
                tp.setTextSize(24f * scale);
                int fm = tp.getFontMetricsInt(null);
                StaticLayout sl = StaticLayout.Builder.obtain(sb, 0, sb.length(), tp, Math.round((Model.PAGE_W - 2 * PageView.MARGIN_X) * scale))
                        .setLineSpacing(Math.max(0f, PageRenderer.LINE * scale - fm), 1f).build();
                c.save();
                c.translate(PageView.MARGIN_X * scale, PageView.EDITOR_TOP * scale);
                sl.draw(c);
                c.restore();
            }
            c.save();
            c.scale(scale, scale);
            PageRenderer.strokes(c, p, ink);
            PageRenderer.results(c, p, accent);
            c.restore();
            doc.finishPage(page);
        }
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        doc.writeTo(bo);
        doc.close();
        return bo.toByteArray();
    }
}
