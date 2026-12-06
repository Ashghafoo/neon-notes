import com.neon.notes.core.*;
import com.neon.notes.core.Model.*;
import java.nio.file.*;
import java.util.*;

public class CoreTest {
    static int fail = 0, pass = 0;
    static void check(boolean ok, String name) { if (ok) pass++; else { fail++; System.out.println("FAIL: " + name); } }
    static void eq(String got, String want, String name) { check(want.equals(got), name + " got=" + got + " want=" + want); }

    static String calc(String e) {
        try { return MathEval.format(MathEval.evaluate(e, false), 10); } catch (RuntimeException x) { return "ERR:" + x.getMessage(); }
    }

    static Stroke stroke(float[][] pts, float ox, float oy, float sx, float sy, Random rnd) {
        Stroke s = new Stroke();
        List<float[]> dense = new ArrayList<>();
        for (int i = 0; i + 1 < pts.length; i++) {
            int n = 12;
            for (int k = 0; k < n; k++) dense.add(new float[]{pts[i][0] + (pts[i + 1][0] - pts[i][0]) * k / n, pts[i][1] + (pts[i + 1][1] - pts[i][1]) * k / n});
        }
        dense.add(pts[pts.length - 1]);
        s.pts = new float[dense.size() * 3];
        for (int i = 0; i < dense.size(); i++) {
            s.pts[3 * i] = ox + dense.get(i)[0] * sx + (float) rnd.nextGaussian() * 0.4f;
            s.pts[3 * i + 1] = oy + dense.get(i)[1] * sy + (float) rnd.nextGaussian() * 0.4f;
            s.pts[3 * i + 2] = 0.5f;
        }
        return s;
    }

    static float[][] ellipse(float cx, float cy, float rx, float ry) {
        float[][] p = new float[25][];
        for (int i = 0; i <= 24; i++) { double a = -Math.PI / 2 + 2 * Math.PI * i / 24; p[i] = new float[]{(float) (cx + rx * Math.cos(a)), (float) (cy + ry * Math.sin(a))}; }
        return p;
    }

    static Map<Character, float[][][]> G = new HashMap<>();
    static {
        G.put('0', new float[][][]{ellipse(0.3f, 0.5f, 0.28f, 0.5f)});
        G.put('1', new float[][][]{{{0.2f, 0.15f}, {0.35f, 0f}, {0.35f, 1f}}});
        G.put('2', new float[][][]{{{0.05f, 0.2f}, {0.2f, 0.03f}, {0.4f, 0f}, {0.57f, 0.2f}, {0.45f, 0.45f}, {0.05f, 1f}, {0.6f, 1f}}});
        G.put('3', new float[][][]{{{0.05f, 0.12f}, {0.3f, 0f}, {0.55f, 0.15f}, {0.3f, 0.47f}, {0.58f, 0.7f}, {0.3f, 1f}, {0.03f, 0.88f}}});
        G.put('4', new float[][][]{{{0.45f, 0f}, {0f, 0.65f}, {0.6f, 0.65f}}, {{0.45f, 0.3f}, {0.45f, 1f}}});
        G.put('5', new float[][][]{{{0.55f, 0f}, {0.12f, 0f}, {0.08f, 0.45f}, {0.4f, 0.38f}, {0.58f, 0.62f}, {0.4f, 0.95f}, {0.05f, 0.9f}}});
        G.put('6', new float[][][]{{{0.5f, 0f}, {0.15f, 0.45f}, {0.05f, 0.75f}, {0.25f, 1f}, {0.5f, 0.85f}, {0.45f, 0.55f}, {0.2f, 0.55f}, {0.07f, 0.75f}}});
        G.put('7', new float[][][]{{{0.03f, 0f}, {0.58f, 0f}, {0.25f, 1f}}});
        G.put('8', new float[][][]{{{0.3f, 0.5f}, {0.05f, 0.3f}, {0.15f, 0.05f}, {0.3f, 0f}, {0.45f, 0.05f}, {0.55f, 0.3f}, {0.3f, 0.5f}, {0.03f, 0.75f}, {0.15f, 0.97f}, {0.3f, 1f}, {0.45f, 0.97f}, {0.57f, 0.75f}, {0.3f, 0.5f}}});
        G.put('9', new float[][][]{{{0.5f, 0.45f}, {0.3f, 0.5f}, {0.07f, 0.3f}, {0.2f, 0.03f}, {0.45f, 0.05f}, {0.55f, 0.3f}, {0.5f, 0.6f}, {0.3f, 1f}}});
        G.put('+', new float[][][]{{{0f, 0.5f}, {0.6f, 0.5f}}, {{0.3f, 0.15f}, {0.3f, 0.85f}}});
        G.put('=', new float[][][]{{{0f, 0.35f}, {0.6f, 0.35f}}, {{0f, 0.65f}, {0.6f, 0.65f}}});
        G.put('*', new float[][][]{{{0.05f, 0.2f}, {0.55f, 0.8f}}, {{0.55f, 0.2f}, {0.05f, 0.8f}}});
        G.put('-', new float[][][]{{{0f, 0.5f}, {0.55f, 0.5f}}});
        G.put('/', new float[][][]{{{0.1f, 1f}, {0.5f, 0f}}});
        G.put('(', new float[][][]{{{0.3f, 0f}, {0.1f, 0.2f}, {0.02f, 0.5f}, {0.1f, 0.8f}, {0.3f, 1f}}});
        G.put(')', new float[][][]{{{0.0f, 0f}, {0.2f, 0.2f}, {0.28f, 0.5f}, {0.2f, 0.8f}, {0.0f, 1f}}});
        G.put('.', new float[][][]{{{0.02f, 0.95f}, {0.06f, 1f}}});
    }

    static List<Stroke> text(String s, float x, float y, float H, Random rnd) {
        List<Stroke> out = new ArrayList<>();
        for (char c : s.toCharArray()) {
            if (c == ' ') { x += 0.4f * H; continue; }
            float w = c == '(' || c == ')' ? 0.3f : c == '.' ? 0.1f : c == '1' ? 0.4f : 0.6f;
            for (float[][] st : G.get(c)) {
                float sx = H, sy = H;
                out.add(stroke(st, x, y, sx, sy, rnd));
            }
            x += (w + 0.35f) * H;
        }
        return out;
    }

    static Stroke sqrtStroke(float x, float y, float w, float H, Random rnd) {
        float[][] p = {{0f, 0.55f * H}, {0.05f * H, 0.5f * H}, {0.2f * H, H}, {0.4f * H, 0f}, {w, 0f}};
        return stroke(p, x, y, 1, 1, rnd);
    }

    static String rec(Recognizer r, List<Stroke> st) {
        for (int i = 0; i < st.size(); i++) st.get(i).id = "s" + i;
        List<Recognizer.Result> res = r.recognize(st);
        if (res.isEmpty()) return "NONE";
        return res.get(0).expr;
    }

    public static void main(String[] a) throws Exception {
        // ---- math engine
        eq(calc("12+2"), "14", "add");
        eq(calc("12 + 2 ="), "14", "add eq");
        eq(calc("3×4"), "12", "times");
        eq(calc("(1+2)*3"), "9", "paren");
        eq(calc("2^10"), "1024", "pow");
        eq(calc("2^3^2"), "512", "pow right assoc");
        eq(calc("sqrt(16)"), "4", "sqrt");
        eq(calc("√16"), "4", "sqrt sign");
        eq(calc("1/4"), "0.25", "div");
        eq(calc("1/3"), "0.3333333333", "third");
        eq(calc("-5+2"), "-3", "unary");
        eq(calc("2(3+4)"), "14", "implicit");
        eq(calc("2π"), "6.283185307", "pi");
        eq(calc("50%"), "0.5", "percent");
        eq(calc("5!"), "120", "fact");
        eq(calc("sin(0)"), "0", "sin");
        eq(calc("0.1+0.2"), "0.3", "float");
        eq(calc("10/4+1/4"), "2.75", "frac sum");
        eq(calc("3²"), "9", "sq");
        eq(calc("1/0"), "ERR:division by zero", "div0");
        check(calc("2+").startsWith("ERR"), "incomplete");
        check(calc("hello").startsWith("ERR"), "words");
        check(MathEval.isCalculation("12+2") && !MathEval.isCalculation("12") && !MathEval.isCalculation("abc"), "isCalculation");
        eq(MathEval.format(1234567.891, 10), "1234567.891", "fmt1");
        eq(MathEval.format(1e20, 6), "1e20", "fmt2");
        eq(MathEval.format(0.000123456, 4), "0.0001235", "fmt3");
        eq(MathEval.format(MathEval.evaluate("sin(30deg)", false), 6), "0.5", "deg");

        // ---- json / model / neon file
        Note n = new Note();
        n.category = "Work";
        n.pages.get(0).text = "Hello \"quoted\"\nline 2";
        Stroke s = new Stroke(); s.pts = new float[]{1, 2, 0.5f, 3.25f, 4, 0.7f};
        n.pages.get(0).strokes.add(s);
        MathResult mr = new MathResult(); mr.expr = "1+1"; mr.text = "2"; mr.strokeIds.add(s.id);
        n.pages.get(0).results.add(mr);
        n.pages.add(new Page());
        n.favorite = true; n.bgColor = 0xFFAABBCC;
        byte[] bytes = NeonFile.write(n);
        Note m = NeonFile.read(bytes);
        eq(m.category, "Work", "cat"); check(m.pages.size() == 2, "pages"); check(m.favorite, "fav");
        eq(m.pages.get(0).text, n.pages.get(0).text, "text");
        check(m.pages.get(0).strokes.get(0).pts.length == 6 && Math.abs(m.pages.get(0).strokes.get(0).pts[3] - 3.25f) < 1e-3, "pts");
        check(m.bgColor == 0xFFAABBCC, "color roundtrip " + m.bgColor);
        eq(m.pages.get(0).results.get(0).text, "2", "result");
        check(!m.id.equals(n.id), "fresh id on import");
        boolean threw = false;
        try { NeonFile.read("nope".getBytes()); } catch (Exception e) { threw = true; }
        check(threw, "bad file rejected");

        // ---- recognizer: digit accuracy on held-out MNIST
        byte[] bin = Files.readAllBytes(Paths.get("app/assets/digits.bin"));
        Recognizer r = new Recognizer(bin);
        byte[] te = Files.readAllBytes(Paths.get("tests/digits_test.bin")), tl = Files.readAllBytes(Paths.get("tests/digits_test_labels.bin"));
        int ok = 0, tot = tl.length;
        float maxD = 0, sumD = 0;
        float[] d = new float[1];
        for (int i = 0; i < tot; i++) {
            float[] img = new float[784];
            for (int k = 0; k < 784; k++) img[k] = (te[i * 784 + k] & 0xff) / 255f;
            if (r.classifyImage(img, d) == tl[i]) ok++;
            maxD = Math.max(maxD, d[0]); sumD += d[0];
        }
        System.out.printf("MNIST held-out accuracy: %d/%d (%.1f%%), mean best dist %.1f, max %.1f%n", ok, tot, 100.0 * ok / tot, sumD / tot, maxD);
        check(ok > 0.9 * tot, "mnist accuracy");

        // ---- recognizer: synthetic handwriting
        int glyphOk = 0;
        for (char c = '0'; c <= '9'; c++) {
            Random rnd = new Random(c);
            String got = rec(r, text("" + c + "+1=", 50, 100, 60, rnd));
            // only the leading digit is of interest; build expected "c+1"
            if (got.equals(c + "+1")) glyphOk++; else System.out.println("  glyph " + c + " -> " + got);
        }
        System.out.println("synthetic digits recognised in context: " + glyphOk + "/10");
        check(glyphOk >= 8, "synthetic glyphs");

        Random rnd = new Random(1);
        eq(rec(r, text("12+2=", 50, 100, 60, rnd)), "12+2", "hw add");
        eq(rec(r, text("7*3=", 50, 100, 60, rnd)), "7*3", "hw times");
        eq(rec(r, text("(1+2)*3=", 50, 100, 60, rnd)), "(1+2)*3", "hw paren");
        eq(rec(r, text("9-4=", 50, 100, 60, rnd)), "9-4", "hw minus");
        eq(rec(r, text("8/2=", 50, 100, 60, rnd)), "8/2", "hw slash");
        eq(rec(r, text("3.5+1=", 50, 100, 60, rnd)), "3.5+1", "hw decimal");
        eq(rec(r, text("12+2", 50, 100, 60, rnd)), "NONE", "no equals no result");
        // two lines: only completed expression produces a result, lines stay separate
        List<Stroke> two = text("5+5=", 50, 100, 60, rnd);
        two.addAll(text("20-3=", 50, 220, 60, rnd));
        for (int i = 0; i < two.size(); i++) two.get(i).id = "t" + i;
        List<Recognizer.Result> rr = r.recognize(two);
        check(rr.size() == 2, "two lines -> " + rr.size());
        // fraction: 1 over 2, then + 1 =
        {
            List<Stroke> f = new ArrayList<>();
            f.addAll(text("6", 70, 40, 50, rnd));
            f.add(stroke(G.get('-')[0], 50, 90, 90, 1, rnd));
            f.addAll(text("3", 70, 110, 50, rnd));
            f.addAll(text("+2=", 160, 70, 50, rnd));
            eq(rec(r, f), "((6)/(3))+2", "fraction");
        }
        // exponent: 3 squared
        {
            List<Stroke> e = text("3", 50, 100, 60, rnd);
            e.addAll(text("2", 90, 92, 30, rnd));
            e.addAll(text("=", 130, 100, 60, rnd));
            eq(rec(r, e), "3^(2)", "exponent");
        }
        // sqrt of 16
        {
            List<Stroke> q = new ArrayList<>();
            q.add(sqrtStroke(50, 100, 150, 60, rnd));
            q.addAll(text("16", 95, 105, 50, rnd));
            q.addAll(text("=", 215, 100, 60, rnd));
            eq(rec(r, q), "sqrt(16)", "sqrt");
        }
        // random scribble must not produce a result
        {
            List<Stroke> sc = new ArrayList<>();
            Random rr2 = new Random(5);
            for (int i = 0; i < 6; i++) {
                float[][] p = new float[8][];
                for (int k = 0; k < 8; k++) p[k] = new float[]{rr2.nextFloat(), rr2.nextFloat()};
                sc.add(stroke(p, 50 + i * 40, 100, 60, 60, rr2));
            }
            eq(rec(r, sc), "NONE", "scribble");
        }
        // ---- typed math
        eq(TypedMath.extract("Total: 5 + 3 =", 13), "5 + 3", "extract words");
        eq(TypedMath.extract("12 + 2 =", 7), "12 + 2", "extract basic");
        eq(TypedMath.extract("3 x 4 =", 6), "3*4", "extract x");
        eq(TypedMath.extract("sqrt(16)+1=", 10), "sqrt(16)+1", "extract fn");
        eq(TypedMath.extract("buy 2 apples 4*2=", 16), "4*2", "extract after words");
        {
            TypedMath.Action ac = TypedMath.forLine("12 + 2 =", -1, -1, null, false, 10);
            check(ac != null && ac.insert.equals(" 14") && ac.start == 8, "typed insert");
            String line = "12 + 2 =" + ac.insert;
            check(line.substring(ac.markStart, ac.markEnd).equals("14"), "mark range");
            check(TypedMath.forLine(line, ac.markStart, ac.markEnd, null, false, 10) == null, "stable when unchanged");
            String edited = "12 + 3 = 14";
            TypedMath.Action up = TypedMath.forLine(edited, ac.markStart, ac.markEnd, null, false, 10);
            check(up != null && up.insert.equals("15"), "typed update");
            TypedMath.Action rm = TypedMath.forLine("12 + 2  14", ac.markStart, ac.markEnd, null, false, 10);
            check(rm != null && rm.insert.isEmpty(), "result removed when = removed");
            check(TypedMath.forLine("hello =", -1, -1, null, false, 10) == null, "no calc in words");
            check(TypedMath.forLine("5 + 5 =", -1, -1, "5 + 5", false, 10) == null, "dismissed");
            check(TypedMath.forLine("7 =", -1, -1, null, false, 10) == null, "plain number");
        }
        // ---- text + docx export
        {
            Note nn = new Note();
            nn.pages.get(0).text = "Title & <b>\nsecond";
            nn.pages.get(0).runs.add(Arrays.<Object>asList("b", 0.0, 5.0, 1.0));
            MathResult m2 = new MathResult(); m2.expr = "2+2"; m2.text = "4"; nn.pages.get(0).results.add(m2);
            check(TextExport.export(nn).contains("2+2 = 4"), "txt math");
            byte[] docx = DocxWriter.write(nn, null, null);
            java.util.zip.ZipInputStream zi = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(docx));
            java.util.zip.ZipEntry ze; boolean xmlOk = false;
            while ((ze = zi.getNextEntry()) != null) {
                byte[] buf = zi.readAllBytes();
                if (ze.getName().endsWith(".xml") || ze.getName().endsWith(".rels")) javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(new java.io.ByteArrayInputStream(buf));
                if (ze.getName().equals("word/document.xml")) xmlOk = new String(buf, "UTF-8").contains("&amp; &lt;b&gt;") && new String(buf, "UTF-8").contains("<w:b/>");
            }
            check(xmlOk, "docx xml valid and escaped");
        }
        System.out.println("passed " + pass + ", failed " + fail);
        if (fail > 0) System.exit(1);
    }
}
