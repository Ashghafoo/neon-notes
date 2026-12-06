package com.neon.notes.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Writes a minimal but valid Word (.docx) file from a note. Page drawings are embedded as PNG images. */
public final class DocxWriter {
    private DocxWriter() { }

    /** @param images optional PNG per page (null = none) that is embedded below the page text. */
    public static byte[] write(Model.Note note, List<byte[]> images, List<int[]> imageSizes) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(bo)) {
            put(z, "[Content_Types].xml", "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">"
                    + "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/><Default Extension=\"xml\" ContentType=\"application/xml\"/><Default Extension=\"png\" ContentType=\"image/png\"/>"
                    + "<Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/></Types>");
            put(z, "_rels/.rels", "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">"
                    + "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"word/document.xml\"/></Relationships>");
            StringBuilder rels = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">");
            StringBuilder body = new StringBuilder();
            for (int pi = 0; pi < note.pages.size(); pi++) {
                Model.Page p = note.pages.get(pi);
                paragraphs(body, p);
                for (Model.MathResult r : p.results) body.append(para("", run(r.expr + " = " + r.text, false, false, false, false, 0, 0), false));
                byte[] img = images != null && pi < images.size() ? images.get(pi) : null;
                if (img != null) {
                    String rid = "rImg" + pi;
                    rels.append("<Relationship Id=\"").append(rid).append("\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/image\" Target=\"media/page").append(pi).append(".png\"/>");
                    z.putNextEntry(new ZipEntry("word/media/page" + pi + ".png"));
                    z.write(img);
                    z.closeEntry();
                    int[] sz = imageSizes.get(pi);
                    long cx = 5760000L; // 16 cm
                    long cy = cx * sz[1] / Math.max(1, sz[0]);
                    body.append("<w:p><w:r><w:drawing><wp:inline distT=\"0\" distB=\"0\" distL=\"0\" distR=\"0\"><wp:extent cx=\"").append(cx).append("\" cy=\"").append(cy).append("\"/>")
                            .append("<wp:docPr id=\"").append(pi + 1).append("\" name=\"Page ").append(pi + 1).append("\"/><a:graphic xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\"><a:graphicData uri=\"http://schemas.openxmlformats.org/drawingml/2006/picture\">")
                            .append("<pic:pic xmlns:pic=\"http://schemas.openxmlformats.org/drawingml/2006/picture\"><pic:nvPicPr><pic:cNvPr id=\"0\" name=\"page").append(pi).append(".png\"/><pic:cNvPicPr/></pic:nvPicPr>")
                            .append("<pic:blipFill><a:blip r:embed=\"").append(rid).append("\"/><a:stretch><a:fillRect/></a:stretch></pic:blipFill>")
                            .append("<pic:spPr><a:xfrm><a:off x=\"0\" y=\"0\"/><a:ext cx=\"").append(cx).append("\" cy=\"").append(cy).append("\"/></a:xfrm><a:prstGeom prst=\"rect\"><a:avLst/></a:prstGeom></pic:spPr></pic:pic>")
                            .append("</a:graphicData></a:graphic></wp:inline></w:drawing></w:r></w:p>");
                }
                if (pi < note.pages.size() - 1) body.append("<w:p><w:r><w:br w:type=\"page\"/></w:r></w:p>");
            }
            rels.append("</Relationships>");
            put(z, "word/_rels/document.xml.rels", rels.toString());
            put(z, "word/document.xml", "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\" "
                    + "xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\" xmlns:wp=\"http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing\"><w:body>"
                    + body + "<w:sectPr><w:pgSz w:w=\"11906\" w:h=\"16838\"/><w:pgMar w:top=\"1134\" w:right=\"1134\" w:bottom=\"1134\" w:left=\"1134\" w:header=\"708\" w:footer=\"708\" w:gutter=\"0\"/></w:sectPr></w:body></w:document>");
        }
        return bo.toByteArray();
    }

    private static final int B = 1, I = 2, U = 4, S = 8;

    private static void paragraphs(StringBuilder out, Model.Page p) {
        String t = p.text;
        int n = t.length();
        int[] flags = new int[n];
        double[] size = new double[n];
        int[] color = new int[n];
        int[] align = new int[n];
        boolean[] bullet = new boolean[n];
        for (Object o : p.runs) {
            java.util.List<Object> r = Json.arr(o);
            if (r.size() < 4) continue;
            String type = String.valueOf(r.get(0));
            int s = ((Number) r.get(1)).intValue(), e = Math.min(n, ((Number) r.get(2)).intValue());
            double v = ((Number) r.get(3)).doubleValue();
            for (int k = Math.max(0, s); k < e; k++) {
                switch (type) {
                    case "b": flags[k] |= B; break;
                    case "i": flags[k] |= I; break;
                    case "u": flags[k] |= U; break;
                    case "s": flags[k] |= S; break;
                    case "sz": size[k] = v; break;
                    case "fg": color[k] = (int) (long) v; break;
                    case "al": align[k] = (int) v; break;
                    case "bl": bullet[k] = true; break;
                    default: break;
                }
            }
        }
        int ls = 0;
        while (ls <= n) {
            int le = t.indexOf('\n', ls);
            if (le < 0) le = n;
            StringBuilder runs = new StringBuilder();
            if (le > ls && bullet[ls]) runs.append(run("• ", false, false, false, false, 0, 0));
            int k = ls;
            while (k < le) {
                int j = k + 1;
                while (j < le && flags[j] == flags[k] && size[j] == size[k] && color[j] == color[k]) j++;
                String seg = t.substring(k, j).replace("​", "");
                if (!seg.isEmpty()) runs.append(run(seg, (flags[k] & B) != 0, (flags[k] & I) != 0, (flags[k] & U) != 0, (flags[k] & S) != 0, size[k], color[k]));
                k = j;
            }
            int al = le > ls ? align[ls] : 0;
            out.append(para(al == 1 ? "center" : al == 2 ? "right" : "", runs.toString(), true));
            if (le >= n) break;
            ls = le + 1;
        }
    }

    private static String para(String jc, String runs, boolean x) {
        return "<w:p>" + (jc.isEmpty() ? "" : "<w:pPr><w:jc w:val=\"" + jc + "\"/></w:pPr>") + runs + "</w:p>";
    }

    private static String para(String jc, String runs) { return para(jc, runs, true); }

    private static String run(String text, boolean b, boolean i, boolean u, boolean s, double logicalSize, int color) {
        StringBuilder r = new StringBuilder("<w:r><w:rPr>");
        if (b) r.append("<w:b/>");
        if (i) r.append("<w:i/>");
        if (s) r.append("<w:strike/>");
        if (u) r.append("<w:u w:val=\"single\"/>");
        if (color != 0) r.append("<w:color w:val=\"").append(String.format("%06X", color & 0xFFFFFF)).append("\"/>");
        if (logicalSize > 0) r.append("<w:sz w:val=\"").append(Math.max(8, (int) Math.round(logicalSize * 0.744 * 2))).append("\"/>");
        r.append("</w:rPr><w:t xml:space=\"preserve\">").append(esc(text)).append("</w:t></w:r>");
        return r.toString();
    }

    private static String esc(String s) {
        StringBuilder b = new StringBuilder();
        for (int k = 0; k < s.length(); k++) {
            char c = s.charAt(k);
            if (c == '&') b.append("&amp;"); else if (c == '<') b.append("&lt;"); else if (c == '>') b.append("&gt;");
            else if (c < 0x20 && c != '\t') continue; else b.append(c);
        }
        return b.toString();
    }

    private static void put(ZipOutputStream z, String name, String content) throws IOException {
        z.putNextEntry(new ZipEntry(name));
        z.write(content.getBytes(StandardCharsets.UTF_8));
        z.closeEntry();
    }
}
