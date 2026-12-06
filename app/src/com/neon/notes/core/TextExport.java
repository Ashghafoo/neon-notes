package com.neon.notes.core;

/** Plain-text (.txt) export. */
public final class TextExport {
    private TextExport() { }

    public static String export(Model.Note note) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < note.pages.size(); i++) {
            Model.Page p = note.pages.get(i);
            if (note.pages.size() > 1) { if (i > 0) b.append("\n\n"); b.append("--- Page ").append(i + 1).append(" ---\n\n"); }
            b.append(p.text.replace("​", "").replaceAll("\\s+$", ""));
            if (!p.results.isEmpty()) {
                b.append("\n\n[Handwritten math]\n");
                for (Model.MathResult r : p.results) b.append(r.expr).append(" = ").append(r.text).append('\n');
            }
        }
        return b.toString().trim() + "\n";
    }
}
