package com.neon.notes.vault;

import com.neon.notes.core.Model;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/** Strict, deterministic, versioned binary serialization for complete {@link Model.Note} values. */
public final class VaultNoteCodec {
    private static final byte[] MAGIC = new byte[] { 'N', 'V', 'N', 'C' };
    public static final int FORMAT_VERSION = 1;
    public static final int MAX_ENCODED_BYTES = 60 * 1024 * 1024;
    public static final int MAX_STRING_UTF8_BYTES = 4 * 1024 * 1024;
    public static final int MAX_PAGES = 4096;
    public static final int MAX_STROKES_PER_PAGE = 100_000;
    public static final int MAX_MATH_RESULTS_PER_PAGE = 100_000;
    /** Maximum float count in a stroke array; kept divisible by the x/y/pressure triple width. */
    public static final int MAX_STROKE_POINTS = 1_999_998;
    public static final int MAX_STYLE_RUNS = 100_000;
    private static final int MAX_LIST_ITEMS = 1_000_000;
    private static final int MAX_VALUE_DEPTH = 16;
    private static final int MAX_VALUES = 2_000_000;

    private VaultNoteCodec() { }

    public enum ErrorKind { INVALID_INPUT, BAD_FORMAT, UNSUPPORTED_VERSION, TOO_LARGE, ID_MISMATCH }

    public static final class CodecException extends Exception {
        private final ErrorKind kind;
        CodecException(ErrorKind kind, String message) { super(message); this.kind = kind; }
        CodecException(ErrorKind kind, String message, Throwable cause) { super(message, cause); this.kind = kind; }
        public ErrorKind kind() { return kind; }
    }

    /** Encodes the logical note ID and the opaque VaultStore record ID separately. */
    public static byte[] encode(Model.Note note, String vaultRecordId) throws CodecException {
        if (note == null) throw invalid("Note is null");
        validateRecordId(vaultRecordId);
        if (note.id == null || note.id.isEmpty()) throw invalid("Model note ID is null or empty");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(new LimitedOutputStream(bytes, MAX_ENCODED_BYTES));
        try {
            out.write(MAGIC);
            out.writeShort(FORMAT_VERSION);
            writeString(out, vaultRecordId, false);
            writeString(out, note.id, false);
            writeString(out, note.category, true);
            out.writeLong(note.created);
            out.writeLong(note.modified);
            out.writeLong(note.trashedAt);
            out.writeBoolean(note.favorite);
            writeString(out, note.name, true);
            out.writeBoolean(note.locked);
            out.writeInt(note.bgStyle);
            out.writeInt(note.bgColor);
            out.writeBoolean(note.adjustDark);
            out.writeBoolean(note.vertical);
            out.writeBoolean(note.notebookLook);
            writePages(out, note.pages);
            out.flush();
            return bytes.toByteArray();
        } catch (LimitIOException e) {
            throw new CodecException(ErrorKind.TOO_LARGE, "Serialized note exceeds the codec size limit", e);
        } catch (IOException e) {
            throw new CodecException(ErrorKind.INVALID_INPUT, "Could not serialize note", e);
        }
    }

    /** Decodes a note only when its embedded opaque record ID matches the authenticated record ID. */
    public static Model.Note decode(byte[] encoded, String expectedVaultRecordId) throws CodecException {
        validateRecordId(expectedVaultRecordId);
        if (encoded == null) throw invalid("Serialized note is null");
        if (encoded.length > MAX_ENCODED_BYTES) throw tooLarge("Serialized note exceeds the codec size limit");
        if (encoded.length < 6) throw bad("Serialized note is truncated");
        try {
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(encoded));
            byte[] magic = new byte[4]; in.readFully(magic);
            if (!Arrays.equals(magic, MAGIC)) throw bad("Invalid note payload magic");
            int version = in.readUnsignedShort();
            if (version != FORMAT_VERSION) throw new CodecException(ErrorKind.UNSUPPORTED_VERSION, "Unsupported note payload version: " + version);
            String recordId = readString(in, false);
            if (!expectedVaultRecordId.equals(recordId)) throw new CodecException(ErrorKind.ID_MISMATCH, "Embedded Vault record ID does not match the encrypted record");

            Model.Note note = new Model.Note();
            note.id = readRequiredId(in, "note ID");
            note.category = readString(in, true);
            note.created = in.readLong();
            note.modified = in.readLong();
            note.trashedAt = in.readLong();
            note.favorite = readBoolean(in);
            note.name = readString(in, true);
            note.locked = readBoolean(in);
            note.bgStyle = in.readInt();
            note.bgColor = in.readInt();
            note.adjustDark = readBoolean(in);
            note.vertical = readBoolean(in);
            note.notebookLook = readBoolean(in);
            note.pages = readPages(in);
            if (in.available() != 0) throw bad("Trailing bytes after note payload");
            return note;
        } catch (CodecException e) { throw e; }
        catch (IOException | RuntimeException e) { throw new CodecException(ErrorKind.BAD_FORMAT, "Malformed or truncated note payload", e); }
    }

    private static void writePages(DataOutputStream out, List<Model.Page> pages) throws IOException, CodecException {
        if (pages == null) { out.writeInt(-1); return; }
        writeCount(out, pages.size(), MAX_PAGES, "pages");
        for (Model.Page page : pages) {
            out.writeBoolean(page != null);
            if (page == null) continue;
            writeString(out, page.id, false);
            writeFiniteFloat(out, page.height, "page height");
            writeString(out, page.text, true);
            out.writeBoolean(page.locked);
            writeRuns(out, page.runs);
            writeStrokes(out, page.strokes);
            writeResults(out, page.results);
        }
    }

    private static List<Model.Page> readPages(DataInputStream in) throws IOException, CodecException {
        int count = readNullableCount(in, MAX_PAGES, "pages");
        if (count < 0) return null;
        List<Model.Page> pages = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            if (!readBoolean(in)) { pages.add(null); continue; }
            Model.Page page = new Model.Page();
            page.id = readRequiredId(in, "page ID");
            page.height = readFiniteFloat(in, "page height");
            page.text = readString(in, true);
            page.locked = readBoolean(in);
            page.runs = readRuns(in);
            page.strokes = readStrokes(in);
            page.results = readResults(in);
            pages.add(page);
        }
        return pages;
    }

    private static void writeRuns(DataOutputStream out, List<Object> runs) throws IOException, CodecException {
        if (runs == null) { out.writeInt(-1); return; }
        writeCount(out, runs.size(), MAX_STYLE_RUNS, "style runs");
        ValueBudget budget = new ValueBudget();
        for (Object value : runs) writeValue(out, value, 0, budget);
    }

    private static List<Object> readRuns(DataInputStream in) throws IOException, CodecException {
        int count = readNullableCount(in, MAX_STYLE_RUNS, "style runs");
        if (count < 0) return null;
        List<Object> runs = new ArrayList<>(count);
        ValueBudget budget = new ValueBudget();
        for (int i = 0; i < count; i++) runs.add(readValue(in, 0, budget));
        return runs;
    }

    private static void writeStrokes(DataOutputStream out, List<Model.Stroke> strokes) throws IOException, CodecException {
        if (strokes == null) { out.writeInt(-1); return; }
        writeCount(out, strokes.size(), MAX_STROKES_PER_PAGE, "strokes");
        for (Model.Stroke stroke : strokes) {
            out.writeBoolean(stroke != null);
            if (stroke == null) continue;
            writeString(out, stroke.id, false);
            out.writeInt(stroke.tool);
            out.writeInt(stroke.color);
            writeFiniteFloat(out, stroke.width, "stroke width");
            if (stroke.pts == null) out.writeInt(-1);
            else {
                if (stroke.pts.length > MAX_STROKE_POINTS) throw tooLarge("Stroke point array exceeds the limit");
                if (stroke.pts.length % 3 != 0) throw invalid("Stroke point array must contain x/y/pressure triples");
                out.writeInt(stroke.pts.length);
                for (float point : stroke.pts) writeFiniteFloat(out, point, "stroke point");
            }
        }
    }

    private static List<Model.Stroke> readStrokes(DataInputStream in) throws IOException, CodecException {
        int count = readNullableCount(in, MAX_STROKES_PER_PAGE, "strokes");
        if (count < 0) return null;
        List<Model.Stroke> strokes = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            if (!readBoolean(in)) { strokes.add(null); continue; }
            Model.Stroke stroke = new Model.Stroke();
            stroke.id = readRequiredId(in, "stroke ID");
            stroke.tool = in.readInt();
            stroke.color = in.readInt();
            stroke.width = readFiniteFloat(in, "stroke width");
            int points = readNullableCount(in, MAX_STROKE_POINTS, "stroke points");
            if (points >= 0 && points % 3 != 0) throw bad("Stroke point count is not a multiple of three");
            if (points < 0) stroke.pts = null;
            else {
                if (points > in.available() / 4) throw bad("Truncated stroke point array");
                stroke.pts = new float[points];
                for (int k = 0; k < points; k++) stroke.pts[k] = readFiniteFloat(in, "stroke point");
            }
            stroke.cache = null;
            strokes.add(stroke);
        }
        return strokes;
    }

    private static void writeResults(DataOutputStream out, List<Model.MathResult> results) throws IOException, CodecException {
        if (results == null) { out.writeInt(-1); return; }
        writeCount(out, results.size(), MAX_MATH_RESULTS_PER_PAGE, "math results");
        for (Model.MathResult result : results) {
            out.writeBoolean(result != null);
            if (result == null) continue;
            writeString(out, result.id, false);
            writeFiniteFloat(out, result.x, "math result x");
            writeFiniteFloat(out, result.y, "math result y");
            writeFiniteFloat(out, result.size, "math result size");
            writeString(out, result.expr, true);
            writeString(out, result.text, true);
            if (result.strokeIds == null) out.writeInt(-1);
            else {
                writeCount(out, result.strokeIds.size(), MAX_LIST_ITEMS, "math source stroke IDs");
                for (String id : result.strokeIds) writeString(out, id, true);
            }
        }
    }

    private static List<Model.MathResult> readResults(DataInputStream in) throws IOException, CodecException {
        int count = readNullableCount(in, MAX_MATH_RESULTS_PER_PAGE, "math results");
        if (count < 0) return null;
        List<Model.MathResult> results = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            if (!readBoolean(in)) { results.add(null); continue; }
            Model.MathResult result = new Model.MathResult();
            result.id = readRequiredId(in, "math result ID");
            result.x = readFiniteFloat(in, "math result x");
            result.y = readFiniteFloat(in, "math result y");
            result.size = readFiniteFloat(in, "math result size");
            result.expr = readString(in, true);
            result.text = readString(in, true);
            int ids = readNullableCount(in, MAX_LIST_ITEMS, "math source stroke IDs");
            if (ids < 0) result.strokeIds = null;
            else {
                result.strokeIds = new ArrayList<>(ids);
                for (int k = 0; k < ids; k++) result.strokeIds.add(readString(in, true));
            }
            results.add(result);
        }
        return results;
    }

    private static void writeValue(DataOutputStream out, Object value, int depth, ValueBudget budget) throws IOException, CodecException {
        checkValue(depth, budget);
        if (value == null) { out.writeByte(0); }
        else if (value instanceof String) { out.writeByte(1); writeString(out, (String) value, false); }
        else if (value instanceof Boolean) { out.writeByte(2); out.writeBoolean((Boolean) value); }
        else if (value instanceof Integer) { out.writeByte(3); out.writeInt((Integer) value); }
        else if (value instanceof Long) { out.writeByte(4); out.writeLong((Long) value); }
        else if (value instanceof Double) {
            double number = (Double) value;
            if (!Double.isFinite(number)) throw invalid("Style run number is not finite");
            out.writeByte(5); out.writeLong(Double.doubleToRawLongBits(number));
        }
        else if (value instanceof Float) {
            float number = (Float) value;
            if (!Float.isFinite(number)) throw invalid("Style run number is not finite");
            out.writeByte(6); out.writeInt(Float.floatToRawIntBits(number));
        }
        else if (value instanceof Short) { out.writeByte(7); out.writeShort((Short) value); }
        else if (value instanceof Byte) { out.writeByte(8); out.writeByte((Byte) value); }
        else if (value instanceof List) {
            List<?> list = (List<?>) value;
            out.writeByte(9);
            writeCount(out, list.size(), MAX_LIST_ITEMS, "style run values");
            for (Object child : list) writeValue(out, child, depth + 1, budget);
        } else throw invalid("Unsupported value in style run: " + value.getClass().getName());
    }

    private static Object readValue(DataInputStream in, int depth, ValueBudget budget) throws IOException, CodecException {
        checkValue(depth, budget);
        switch (in.readUnsignedByte()) {
            case 0: return null;
            case 1: return readString(in, false);
            case 2: return readBoolean(in);
            case 3: return in.readInt();
            case 4: return in.readLong();
            case 5: {
                double value = Double.longBitsToDouble(in.readLong());
                if (!Double.isFinite(value)) throw bad("Non-finite style run number");
                return value;
            }
            case 6: return readFiniteFloat(in, "style run number");
            case 7: return in.readShort();
            case 8: return in.readByte();
            case 9: {
                int count = readCount(in, MAX_LIST_ITEMS, "style run values");
                List<Object> values = new ArrayList<>(count);
                for (int i = 0; i < count; i++) values.add(readValue(in, depth + 1, budget));
                return values;
            }
            default: throw bad("Unknown style run value tag");
        }
    }

    private static void checkValue(int depth, ValueBudget budget) throws CodecException {
        if (depth > MAX_VALUE_DEPTH) throw tooLarge("Style run nesting exceeds the limit");
        if (++budget.count > MAX_VALUES) throw tooLarge("Style run value count exceeds the limit");
    }

    private static void writeString(DataOutputStream out, String value, boolean nullable) throws IOException, CodecException {
        if (value == null) {
            if (!nullable) throw invalid("Required string is null");
            out.writeInt(-1);
            return;
        }
        byte[] utf8 = encodeUtf8(value);
        try {
            if (utf8.length > MAX_STRING_UTF8_BYTES) throw tooLarge("String exceeds the UTF-8 size limit");
            out.writeInt(utf8.length);
            out.write(utf8);
        } finally { Arrays.fill(utf8, (byte) 0); }
    }

    private static String readString(DataInputStream in, boolean nullable) throws IOException, CodecException {
        int length = in.readInt();
        if (length == -1 && nullable) return null;
        if (length < 0) throw bad("Invalid string length");
        if (length > MAX_STRING_UTF8_BYTES) throw tooLarge("String exceeds the UTF-8 size limit");
        if (length > in.available()) throw bad("Truncated UTF-8 string");
        byte[] utf8 = new byte[length];
        in.readFully(utf8);
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(utf8)).toString();
        } catch (CharacterCodingException e) { throw new CodecException(ErrorKind.BAD_FORMAT, "Malformed UTF-8 string", e); }
        finally { Arrays.fill(utf8, (byte) 0); }
    }

    private static byte[] encodeUtf8(String value) throws CodecException {
        try {
            ByteBuffer encoded = StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).encode(java.nio.CharBuffer.wrap(value));
            byte[] bytes = new byte[encoded.remaining()]; encoded.get(bytes); return bytes;
        } catch (CharacterCodingException e) { throw new CodecException(ErrorKind.INVALID_INPUT, "String contains malformed Unicode", e); }
    }

    private static String readRequiredId(DataInputStream in, String field) throws IOException, CodecException {
        String id = readString(in, false);
        if (id.isEmpty()) throw bad(field + " is empty");
        return id;
    }

    private static void validateRecordId(String id) throws CodecException {
        if (id == null || id.length() != 36) throw invalid("Vault record ID is not a canonical UUID v4");
        try {
            UUID parsed = UUID.fromString(id);
            if (parsed.version() != 4 || parsed.variant() != 2 || !parsed.toString().equals(id)) throw invalid("Vault record ID is not a canonical UUID v4");
        } catch (IllegalArgumentException e) { throw new CodecException(ErrorKind.INVALID_INPUT, "Vault record ID is not a canonical UUID v4", e); }
    }

    private static void writeFiniteFloat(DataOutputStream out, float value, String field) throws IOException, CodecException {
        if (!Float.isFinite(value)) throw invalid(field + " is not finite");
        out.writeInt(Float.floatToRawIntBits(value));
    }

    private static float readFiniteFloat(DataInputStream in, String field) throws IOException, CodecException {
        float value = Float.intBitsToFloat(in.readInt());
        if (!Float.isFinite(value)) throw bad(field + " is not finite");
        return value;
    }

    private static boolean readBoolean(DataInputStream in) throws IOException, CodecException {
        int value = in.readUnsignedByte();
        if (value > 1) throw bad("Invalid boolean encoding");
        return value == 1;
    }

    private static void writeCount(DataOutputStream out, int count, int maximum, String field) throws IOException, CodecException {
        if (count < 0) throw invalid("Negative " + field + " count");
        if (count > maximum) throw tooLarge(field + " count exceeds the limit");
        out.writeInt(count);
    }

    private static int readNullableCount(DataInputStream in, int maximum, String field) throws IOException, CodecException {
        int count = in.readInt();
        if (count == -1) return -1;
        if (count < 0) throw bad("Invalid " + field + " count");
        if (count > maximum) throw tooLarge(field + " count exceeds the limit");
        return count;
    }

    private static int readCount(DataInputStream in, int maximum, String field) throws IOException, CodecException {
        int count = in.readInt();
        if (count < 0) throw bad("Invalid " + field + " count");
        if (count > maximum) throw tooLarge(field + " count exceeds the limit");
        return count;
    }

    private static CodecException invalid(String text) { return new CodecException(ErrorKind.INVALID_INPUT, text); }
    private static CodecException bad(String text) { return new CodecException(ErrorKind.BAD_FORMAT, text); }
    private static CodecException tooLarge(String text) { return new CodecException(ErrorKind.TOO_LARGE, text); }

    private static final class ValueBudget { int count; }

    private static final class LimitIOException extends IOException {
        LimitIOException() { super("Output limit exceeded"); }
    }

    private static final class LimitedOutputStream extends OutputStream {
        private final OutputStream delegate;
        private final int maximum;
        private int written;
        LimitedOutputStream(OutputStream delegate, int maximum) { this.delegate = delegate; this.maximum = maximum; }
        @Override public void write(int value) throws IOException {
            ensure(1); delegate.write(value); written++;
        }
        @Override public void write(byte[] bytes, int offset, int length) throws IOException {
            ensure(length); delegate.write(bytes, offset, length); written += length;
        }
        private void ensure(int length) throws LimitIOException {
            if (length < 0 || written > maximum - length) throw new LimitIOException();
        }
        @Override public void flush() throws IOException { delegate.flush(); }
        @Override public void close() throws IOException { delegate.close(); }
    }
}
