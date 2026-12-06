package com.neon.notes.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Pure-Java document model. Page coordinates are logical units: every page is {@link #PAGE_W} units wide. */
public final class Model {
    private Model() { }

    public static final float PAGE_W = 800f;
    public static final float PAGE_H = 1131f; // A4 ratio
    public static final int FORMAT_VERSION = 1;

    public static String newId() { return UUID.randomUUID().toString().replace("-", "").substring(0, 16); }

    public static final int TOOL_PEN = 0, TOOL_PENCIL = 1, TOOL_MARKER = 2, TOOL_HIGHLIGHTER = 3, TOOL_ERASER = 4;
    public static final int BG_PLAIN = 0, BG_LINED = 1, BG_GRID = 2, BG_DOTS = 3, BG_CORNELL = 4;
    /** Colour value meaning "follow the page ink colour". */
    public static final int INK_AUTO = 0;

    public static final class Stroke {
        public String id = newId();
        public int tool = TOOL_PEN;
        public int color = INK_AUTO;
        public float width = 3f;
        public float[] pts = new float[0]; // x,y,pressure triples
        /** Renderer cache (android.graphics.Path); never serialised. */
        public transient Object cache;

        public int count() { return pts.length / 3; }

        public float[] bounds() {
            float l = Float.MAX_VALUE, t = Float.MAX_VALUE, r = -Float.MAX_VALUE, b = -Float.MAX_VALUE;
            for (int k = 0; k + 2 < pts.length; k += 3) {
                l = Math.min(l, pts[k]); r = Math.max(r, pts[k]);
                t = Math.min(t, pts[k + 1]); b = Math.max(b, pts[k + 1]);
            }
            if (l == Float.MAX_VALUE) return new float[]{0, 0, 0, 0};
            return new float[]{l, t, r, b};
        }

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", id); m.put("tool", tool); m.put("color", (double) color); m.put("w", (double) width); m.put("p", pts);
            return m;
        }

        public static Stroke fromMap(Map<String, Object> m) {
            Stroke s = new Stroke();
            s.id = Json.str(m, "id", newId());
            s.tool = Json.integer(m, "tool", TOOL_PEN);
            s.color = (int) Json.lng(m, "color", INK_AUTO);
            s.width = (float) Json.num(m, "w", 3);
            List<Object> p = Json.arr(m.get("p"));
            int n = p.size() - p.size() % 3;
            s.pts = new float[n];
            for (int k = 0; k < n; k++) s.pts[k] = ((Number) p.get(k)).floatValue();
            return s;
        }

        public Stroke copy() {
            Stroke s = new Stroke();
            s.id = id; s.tool = tool; s.color = color; s.width = width; s.pts = pts.clone();
            return s;
        }
    }

    /** A calculated result for handwritten math, drawn right of the expression. */
    public static final class MathResult {
        public String id = newId();
        public float x, y, size = 40f;
        public String expr = "";
        public String text = "";
        public List<String> strokeIds = new ArrayList<>();

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", id); m.put("x", (double) x); m.put("y", (double) y); m.put("size", (double) size);
            m.put("expr", expr); m.put("text", text); m.put("src", new ArrayList<Object>(strokeIds));
            return m;
        }

        public static MathResult fromMap(Map<String, Object> m) {
            MathResult r = new MathResult();
            r.id = Json.str(m, "id", newId());
            r.x = (float) Json.num(m, "x", 0); r.y = (float) Json.num(m, "y", 0); r.size = (float) Json.num(m, "size", 40);
            r.expr = Json.str(m, "expr", ""); r.text = Json.str(m, "text", "");
            for (Object o : Json.arr(m.get("src"))) if (o instanceof String) r.strokeIds.add((String) o);
            return r;
        }
    }

    public static final class Page {
        public String id = newId();
        public float height = PAGE_H;
        public String text = "";
        /** Style runs: [type, start, end, value]. Types: b i u s sz fg al bl mr */
        public List<Object> runs = new ArrayList<>();
        public List<Stroke> strokes = new ArrayList<>();
        public List<MathResult> results = new ArrayList<>();
        public boolean locked; // lock-page mode: read only

        public boolean hasContent() { return !text.trim().isEmpty() || !strokes.isEmpty(); }

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", id); m.put("h", (double) height); m.put("text", text); m.put("runs", runs); m.put("locked", locked);
            List<Object> ss = new ArrayList<>();
            for (Stroke s : strokes) ss.add(s.toMap());
            m.put("strokes", ss);
            List<Object> rs = new ArrayList<>();
            for (MathResult r : results) rs.add(r.toMap());
            m.put("results", rs);
            return m;
        }

        public static Page fromMap(Map<String, Object> m) {
            Page p = new Page();
            p.id = Json.str(m, "id", newId());
            p.height = Math.max(PAGE_H, (float) Json.num(m, "h", PAGE_H));
            p.text = Json.str(m, "text", "");
            p.runs = Json.arr(m.get("runs"));
            p.locked = Json.bool(m, "locked", false);
            for (Object o : Json.arr(m.get("strokes"))) p.strokes.add(Stroke.fromMap(Json.obj(o)));
            for (Object o : Json.arr(m.get("results"))) p.results.add(MathResult.fromMap(Json.obj(o)));
            return p;
        }
    }

    public static final class Note {
        public String id = newId();
        public String category = "Personal";
        public long created = System.currentTimeMillis();
        public long modified = created;
        public long trashedAt = 0;
        public boolean favorite;
        /** User-chosen title; empty means "derive from the text" (legacy) until the editor assigns Unnamed note. */
        public String name = "";
        public boolean locked; // biometric-protected
        public int bgStyle = BG_LINED;
        public int bgColor = 0;           // 0 = automatic (follows theme)
        public boolean adjustDark = true; // "Adjust color in dark mode"
        public boolean vertical = true;   // scrolling direction
        public boolean notebookLook = true;
        public List<Page> pages = new ArrayList<>();

        public Note() { pages.add(new Page()); }

        public boolean isEmpty() {
            for (Page p : pages) if (p.hasContent()) return false;
            return true;
        }

        public String title() {
            if (name != null && !name.trim().isEmpty()) return name.trim();
            for (Page p : pages) {
                for (String line : p.text.split("\n")) {
                    String t = line.replace("​", "").trim();
                    if (!t.isEmpty()) return t.length() > 80 ? t.substring(0, 80) : t;
                }
            }
            return "";
        }

        /** Plain-text preview, up to maxLines non-empty lines. */
        public String preview(int maxLines) {
            StringBuilder b = new StringBuilder();
            int n = 0;
            for (Page p : pages) {
                for (String line : p.text.split("\n")) {
                    String t = line.trim();
                    if (t.isEmpty()) continue;
                    if (n > 0) b.append('\n');
                    b.append(t);
                    if (++n >= maxLines) return b.toString();
                }
            }
            return b.toString();
        }

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("v", FORMAT_VERSION);
            m.put("id", id); m.put("category", category);
            m.put("created", (double) created); m.put("modified", (double) modified); m.put("trashedAt", (double) trashedAt);
            m.put("name", name); m.put("favorite", favorite); m.put("locked", locked);
            m.put("bgStyle", bgStyle); m.put("bgColor", (double) bgColor); m.put("adjustDark", adjustDark);
            m.put("vertical", vertical); m.put("notebookLook", notebookLook);
            List<Object> ps = new ArrayList<>();
            for (Page p : pages) ps.add(p.toMap());
            m.put("pages", ps);
            return m;
        }

        public String toJson() { return Json.write(toMap()); }

        public static Note fromJson(String json) { return fromMap(Json.obj(Json.parse(json))); }

        public static Note fromMap(Map<String, Object> m) {
            Note n = new Note();
            n.pages.clear();
            n.id = Json.str(m, "id", newId());
            n.category = Json.str(m, "category", "Personal");
            n.created = Json.lng(m, "created", System.currentTimeMillis());
            n.modified = Json.lng(m, "modified", n.created);
            n.trashedAt = Json.lng(m, "trashedAt", 0);
            n.favorite = Json.bool(m, "favorite", false);
            n.name = Json.str(m, "name", "");
            n.locked = Json.bool(m, "locked", false);
            n.bgStyle = Json.integer(m, "bgStyle", BG_LINED);
            n.bgColor = (int) Json.lng(m, "bgColor", 0);
            n.adjustDark = Json.bool(m, "adjustDark", true);
            n.vertical = Json.bool(m, "vertical", true);
            n.notebookLook = Json.bool(m, "notebookLook", true);
            for (Object o : Json.arr(m.get("pages"))) n.pages.add(Page.fromMap(Json.obj(o)));
            if (n.pages.isEmpty()) n.pages.add(new Page());
            return n;
        }
    }
}
