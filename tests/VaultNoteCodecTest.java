package com.neon.notes.vault;

import com.neon.notes.core.Model;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/** Standalone JVM lossless round-trip and strict-input checks for VaultNoteCodec. */
public final class VaultNoteCodecTest {
    private static int passed;
    private static int failed;

    public static void main(String[] args) throws Exception {
        completeRoundTrip();
        nullAndEmptyValues();
        limitsAndMalformedInputs();
        System.out.println("VaultNoteCodecTest: " + passed + " passed, " + failed + " failed");
        if (failed != 0) System.exit(1);
    }

    private static void completeRoundTrip() throws Exception {
        String recordId = id();
        Model.Note note = new Model.Note();
        note.id = "logical-note-🌌";
        note.category = "École / Κατηγορία";
        note.created = Long.MIN_VALUE + 17;
        note.modified = 9_007_199_254_740_991L;
        note.trashedAt = 1_725_000_123_456L;
        note.favorite = true;
        note.name = "数学 🪐 / عنوان";
        note.locked = true;
        note.bgStyle = -2147483000;
        note.bgColor = 0x7f12ab34;
        note.adjustDark = false;
        note.vertical = false;
        note.notebookLook = false;
        note.pages.clear();

        Model.Page first = new Model.Page();
        first.id = "page-一";
        first.height = 917.12347f;
        first.text = "Καλημέρα 🌍\nनमस्ते\nمرحبا";
        first.locked = true;
        List<Object> run1 = new ArrayList<>();
        run1.add("fg"); run1.add(2.0d); run1.add(9.0d); run1.add(0x7fabcdef);
        List<Object> nested = new ArrayList<>();
        nested.add(null); nested.add((short) -123); nested.add((byte) 42); nested.add(1234567890123L);
        List<Object> run2 = new ArrayList<>();
        run2.add("custom-supported-run"); run2.add(1); run2.add(3); run2.add(nested);
        first.runs.add(run1); first.runs.add(null); first.runs.add(run2);

        Model.Stroke stroke1 = new Model.Stroke();
        stroke1.id = "stroke-α"; stroke1.tool = Model.TOOL_HIGHLIGHTER; stroke1.color = 0x80123456;
        stroke1.width = 3.1415925f;
        stroke1.pts = new float[] {0.1234567f, -12.765432f, 0.33333334f, 800.125f, 1129.875f, 1f};
        stroke1.cache = new Object();
        Model.Stroke stroke2 = new Model.Stroke();
        stroke2.id = "stroke-β"; stroke2.tool = Model.TOOL_ERASER; stroke2.color = Integer.MIN_VALUE;
        stroke2.width = -0.0f; stroke2.pts = new float[0];
        first.strokes.add(stroke1); first.strokes.add(stroke2);

        Model.MathResult result = new Model.MathResult();
        result.id = "result-π"; result.x = 123.45679f; result.y = -0.00000123f; result.size = 42.125f;
        result.expr = "∑(x²) = 𝛑"; result.text = "≈ 3.141592653589793";
        result.strokeIds.add("stroke-α"); result.strokeIds.add("stroke-β");
        first.results.add(result);

        Model.Page second = new Model.Page();
        second.id = "page-two"; second.height = Model.PAGE_H; second.text = "";
        second.runs = new ArrayList<>(); second.strokes = new ArrayList<>(); second.results = new ArrayList<>();
        Model.Page third = new Model.Page();
        third.id = "page-three"; third.text = null; third.runs = null; third.strokes = null; third.results = null;
        note.pages.add(first); note.pages.add(second); note.pages.add(third); note.pages.add(null);

        byte[] encoded = VaultNoteCodec.encode(note, recordId);
        byte[] repeated = VaultNoteCodec.encode(note, recordId);
        check(Arrays.equals(encoded, repeated), "repeated serialization is deterministic");
        Model.Note decoded = VaultNoteCodec.decode(encoded, recordId);
        assertAllFields(note, decoded);
        check(decoded.pages.get(0).strokes.get(0).cache == null, "renderer-only transient cache is not serialized");
        check(Arrays.equals(encoded, VaultNoteCodec.encode(decoded, recordId)), "decoded data serializes byte-identically");
        check(VaultNoteCodec.decode(encoded, recordId).id.equals(note.id), "embedded logical Model.Note ID survives");
        expect(VaultNoteCodec.ErrorKind.ID_MISMATCH,
                () -> VaultNoteCodec.decode(encoded, id()), "wrong authenticated storage ID rejected");
    }

    private static void nullAndEmptyValues() throws Exception {
        String recordId = id();
        Model.Note note = new Model.Note();
        note.id = "n"; note.category = null; note.name = null; note.pages.clear();
        Model.Page page = new Model.Page();
        page.id = "p"; page.text = ""; page.runs = new ArrayList<>(); page.strokes = new ArrayList<>(); page.results = new ArrayList<>();
        Model.Stroke stroke = new Model.Stroke();
        stroke.id = "s"; stroke.pts = null; stroke.width = 0f;
        page.strokes.add(stroke);
        Model.MathResult math = new Model.MathResult();
        math.id = "m"; math.expr = null; math.text = ""; math.strokeIds = null;
        page.results.add(math);
        note.pages.add(page);
        byte[] encoded = VaultNoteCodec.encode(note, recordId);
        Model.Note copy = VaultNoteCodec.decode(encoded, recordId);
        check(copy.category == null && copy.name == null, "nullable note strings preserved");
        check(copy.pages.get(0).text.isEmpty() && copy.pages.get(0).runs.isEmpty(), "empty text and runs preserved");
        check(copy.pages.get(0).strokes.get(0).pts == null, "null point array differs from empty array");
        check(copy.pages.get(0).results.get(0).expr == null && copy.pages.get(0).results.get(0).text.isEmpty(), "null and empty math strings preserved");
        check(copy.pages.get(0).results.get(0).strokeIds == null, "null math source list preserved");

        note.pages = null;
        copy = VaultNoteCodec.decode(VaultNoteCodec.encode(note, recordId), recordId);
        check(copy.pages == null, "null page list preserved");
    }

    private static void limitsAndMalformedInputs() throws Exception {
        String recordId = id();
        Model.Note note = new Model.Note(); note.id = "limits"; note.pages.clear();
        for (int i = 0; i < 4096; i++) {
            Model.Page page = new Model.Page(); page.id = "p" + i; page.runs = new ArrayList<>();
            note.pages.add(page);
        }
        byte[] atPageLimit = VaultNoteCodec.encode(note, recordId);
        check(VaultNoteCodec.decode(atPageLimit, recordId).pages.size() == 4096, "maximum page count accepted");

        Model.Note tooManyPages = new Model.Note(); tooManyPages.id = "too-many"; tooManyPages.pages.clear();
        for (int i = 0; i < 4097; i++) tooManyPages.pages.add(new Model.Page());
        expect(VaultNoteCodec.ErrorKind.TOO_LARGE,
                () -> VaultNoteCodec.encode(tooManyPages, recordId), "page count above limit rejected");

        Model.Note maxRuns = new Model.Note(); maxRuns.id = "max-runs";
        for (int i = 0; i < VaultNoteCodec.MAX_STYLE_RUNS; i++) maxRuns.pages.get(0).runs.add(null);
        Model.Note decodedRuns = VaultNoteCodec.decode(VaultNoteCodec.encode(maxRuns, recordId), recordId);
        check(decodedRuns.pages.get(0).runs.size() == VaultNoteCodec.MAX_STYLE_RUNS, "maximum style-run count accepted");

        Model.Note maxCollections = new Model.Note(); maxCollections.id = "max-collections";
        for (int i = 0; i < VaultNoteCodec.MAX_STROKES_PER_PAGE; i++) maxCollections.pages.get(0).strokes.add(null);
        for (int i = 0; i < VaultNoteCodec.MAX_MATH_RESULTS_PER_PAGE; i++) maxCollections.pages.get(0).results.add(null);
        Model.Note decodedCollections = VaultNoteCodec.decode(VaultNoteCodec.encode(maxCollections, recordId), recordId);
        check(decodedCollections.pages.get(0).strokes.size() == VaultNoteCodec.MAX_STROKES_PER_PAGE
                && decodedCollections.pages.get(0).results.size() == VaultNoteCodec.MAX_MATH_RESULTS_PER_PAGE,
                "maximum stroke and math-result counts accepted");

        Model.Note maxPoints = new Model.Note(); maxPoints.id = "max-points";
        Model.Stroke maxStroke = new Model.Stroke(); maxStroke.pts = new float[VaultNoteCodec.MAX_STROKE_POINTS];
        maxStroke.pts[maxStroke.pts.length - 3] = 123.4567f; maxStroke.pts[maxStroke.pts.length - 2] = -765.4321f;
        maxStroke.pts[maxStroke.pts.length - 1] = 0.9876543f; maxPoints.pages.get(0).strokes.add(maxStroke);
        Model.Note decodedPoints = VaultNoteCodec.decode(VaultNoteCodec.encode(maxPoints, recordId), recordId);
        check(decodedPoints.pages.get(0).strokes.get(0).pts.length == VaultNoteCodec.MAX_STROKE_POINTS
                && bits(decodedPoints.pages.get(0).strokes.get(0).pts[VaultNoteCodec.MAX_STROKE_POINTS - 3]) == bits(123.4567f),
                "maximum stroke point array and precise values accepted");

        char[] maxTitleChars = new char[VaultNoteCodec.MAX_STRING_UTF8_BYTES]; Arrays.fill(maxTitleChars, 'x');
        Model.Note maxString = new Model.Note(); maxString.id = "max-string"; maxString.name = new String(maxTitleChars);
        Model.Note decodedString = VaultNoteCodec.decode(VaultNoteCodec.encode(maxString, recordId), recordId);
        check(decodedString.name.length() == VaultNoteCodec.MAX_STRING_UTF8_BYTES, "maximum UTF-8 string size accepted");

        Model.Note malformedUnicode = new Model.Note(); malformedUnicode.id = "unicode"; malformedUnicode.name = "bad\ud800";
        expect(VaultNoteCodec.ErrorKind.INVALID_INPUT,
                () -> VaultNoteCodec.encode(malformedUnicode, recordId), "unpaired Unicode surrogate rejected");

        byte[] good = VaultNoteCodec.encode(new Model.Note(), recordId);
        expect(VaultNoteCodec.ErrorKind.BAD_FORMAT,
                () -> VaultNoteCodec.decode(Arrays.copyOf(good, good.length - 1), recordId), "truncated payload rejected");
        byte[] badMagic = good.clone(); badMagic[0] ^= 1;
        expect(VaultNoteCodec.ErrorKind.BAD_FORMAT,
                () -> VaultNoteCodec.decode(badMagic, recordId), "bad magic rejected");
        byte[] newer = good.clone(); newer[4] = 0; newer[5] = 2;
        expect(VaultNoteCodec.ErrorKind.UNSUPPORTED_VERSION,
                () -> VaultNoteCodec.decode(newer, recordId), "unsupported version rejected");
        byte[] trailing = Arrays.copyOf(good, good.length + 1);
        expect(VaultNoteCodec.ErrorKind.BAD_FORMAT,
                () -> VaultNoteCodec.decode(trailing, recordId), "trailing data rejected");
        byte[] malformedUtf8 = good.clone(); malformedUtf8[10] = (byte) 0xff;
        expect(VaultNoteCodec.ErrorKind.BAD_FORMAT,
                () -> VaultNoteCodec.decode(malformedUtf8, recordId), "malformed UTF-8 rejected");

        Model.Note nonFinite = new Model.Note(); nonFinite.id = "nonfinite";
        nonFinite.pages.get(0).strokes.add(new Model.Stroke());
        nonFinite.pages.get(0).strokes.get(0).pts = new float[] { Float.NaN, 0f, 0f };
        expect(VaultNoteCodec.ErrorKind.INVALID_INPUT,
                () -> VaultNoteCodec.encode(nonFinite, recordId), "non-finite drawing data rejected");

        Model.Note unsupportedRun = new Model.Note(); unsupportedRun.id = "unsupported";
        unsupportedRun.pages.get(0).runs.add(new Object());
        expect(VaultNoteCodec.ErrorKind.INVALID_INPUT,
                () -> VaultNoteCodec.encode(unsupportedRun, recordId), "unsupported run value rejected explicitly");
        byte[] oversized = new byte[VaultNoteCodec.MAX_ENCODED_BYTES + 1];
        expect(VaultNoteCodec.ErrorKind.TOO_LARGE,
                () -> VaultNoteCodec.decode(oversized, recordId), "oversized payload rejected before parsing");
    }

    private static void assertAllFields(Model.Note a, Model.Note b) {
        check(eq(a.id, b.id), "note ID"); check(eq(a.category, b.category), "note category");
        check(a.created == b.created && a.modified == b.modified && a.trashedAt == b.trashedAt, "all note timestamps exact");
        check(a.favorite == b.favorite && eq(a.name, b.name) && a.locked == b.locked, "note favorite/name/legacy locked fields");
        check(a.bgStyle == b.bgStyle && a.bgColor == b.bgColor && a.adjustDark == b.adjustDark
                && a.vertical == b.vertical && a.notebookLook == b.notebookLook, "all note appearance and layout fields");
        check(a.pages.size() == b.pages.size(), "page count and ordering");
        for (int i = 0; i < a.pages.size(); i++) {
            Model.Page x = a.pages.get(i), y = b.pages.get(i);
            if (x == null || y == null) { check(x == y, "nullable page element " + i); continue; }
            check(eq(x.id, y.id) && bits(x.height) == bits(y.height) && eq(x.text, y.text) && x.locked == y.locked, "page fields " + i);
            check(equalRuns(x.runs, y.runs), "page style runs and numeric wrapper precision " + i);
            check(equalStrokes(x.strokes, y.strokes), "page strokes and coordinate precision " + i);
            check(equalResults(x.results, y.results), "page math results " + i);
        }
    }

    private static boolean equalRuns(List<Object> a, List<Object> b) {
        if (a == null || b == null) return a == b;
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) if (!equalValue(a.get(i), b.get(i))) return false;
        return true;
    }

    private static boolean equalValue(Object a, Object b) {
        if (a == null || b == null) return a == b;
        if (a instanceof List && b instanceof List) return equalRuns((List<Object>) a, (List<Object>) b);
        if (a instanceof Float && b instanceof Float) return bits((Float) a) == bits((Float) b);
        if (a instanceof Double && b instanceof Double) return Double.doubleToRawLongBits((Double) a) == Double.doubleToRawLongBits((Double) b);
        return a.getClass() == b.getClass() && a.equals(b);
    }

    private static boolean equalStrokes(List<Model.Stroke> a, List<Model.Stroke> b) {
        if (a == null || b == null) return a == b;
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            Model.Stroke x = a.get(i), y = b.get(i);
            if (x == null || y == null) { if (x != y) return false; continue; }
            if (!eq(x.id, y.id) || x.tool != y.tool || x.color != y.color || bits(x.width) != bits(y.width)) return false;
            if (x.pts == null || y.pts == null) { if (x.pts != y.pts) return false; }
            else {
                if (x.pts.length != y.pts.length) return false;
                for (int k = 0; k < x.pts.length; k++) if (bits(x.pts[k]) != bits(y.pts[k])) return false;
            }
        }
        return true;
    }

    private static boolean equalResults(List<Model.MathResult> a, List<Model.MathResult> b) {
        if (a == null || b == null) return a == b;
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            Model.MathResult x = a.get(i), y = b.get(i);
            if (x == null || y == null) { if (x != y) return false; continue; }
            if (!eq(x.id, y.id) || bits(x.x) != bits(y.x) || bits(x.y) != bits(y.y) || bits(x.size) != bits(y.size)
                    || !eq(x.expr, y.expr) || !eq(x.text, y.text) || !eq(x.strokeIds, y.strokeIds)) return false;
        }
        return true;
    }

    private static int bits(float value) { return Float.floatToRawIntBits(value); }
    private static boolean eq(Object a, Object b) { return a == null ? b == null : a.equals(b); }
    private static String id() { return UUID.randomUUID().toString(); }
    private interface Action { void run() throws Exception; }
    private static void check(boolean condition, String name) {
        if (condition) passed++; else { failed++; System.err.println("FAIL: " + name); }
    }
    private static void expect(VaultNoteCodec.ErrorKind kind, Action action, String name) throws Exception {
        try { action.run(); failed++; System.err.println("FAIL: " + name + " did not throw"); }
        catch (VaultNoteCodec.CodecException e) { check(e.kind() == kind, name + " error kind"); }
    }
}

