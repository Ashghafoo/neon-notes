package com.neon.notes.core;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/** The native .neon document container: a ZIP with manifest.json and note.json. */
public final class NeonFile {
    private NeonFile() { }

    public static final String MAGIC = "neon-notes";

    public static byte[] write(Model.Note note) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(bo)) {
            Map<String, Object> man = new LinkedHashMap<>();
            man.put("format", MAGIC); man.put("version", Model.FORMAT_VERSION);
            man.put("pages", note.pages.size()); man.put("title", note.title());
            put(z, "manifest.json", Json.write(man));
            put(z, "note.json", note.toJson());
        }
        return bo.toByteArray();
    }

    /** Reads a .neon file. The imported note always receives a fresh id so it never overwrites an existing note. */
    public static Model.Note read(InputStream in) throws IOException {
        String manifest = null, note = null;
        try (ZipInputStream z = new ZipInputStream(in)) {
            ZipEntry e;
            while ((e = z.getNextEntry()) != null) {
                String name = e.getName();
                if (name.equals("manifest.json")) manifest = readAll(z);
                else if (name.equals("note.json")) note = readAll(z);
            }
        }
        if (manifest == null || note == null) throw new IOException("Not a neon Notes file");
        Map<String, Object> man = Json.obj(Json.parse(manifest));
        if (!MAGIC.equals(Json.str(man, "format", ""))) throw new IOException("Not a neon Notes file");
        if (Json.integer(man, "version", 1) > Model.FORMAT_VERSION) throw new IOException("This file was made by a newer neon Notes");
        Model.Note n = Model.Note.fromJson(note);
        n.id = Model.newId();
        n.trashedAt = 0;
        n.locked = false;
        return n;
    }

    public static Model.Note read(byte[] data) throws IOException { return read(new ByteArrayInputStream(data)); }

    private static void put(ZipOutputStream z, String name, String content) throws IOException {
        z.putNextEntry(new ZipEntry(name));
        z.write(content.getBytes(StandardCharsets.UTF_8));
        z.closeEntry();
    }

    private static String readAll(InputStream in) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
        return new String(b.toByteArray(), StandardCharsets.UTF_8);
    }
}
