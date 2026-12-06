package com.neon.notes;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;

final class Prefs {
    static final int LAYOUT_PREVIEW = 0, LAYOUT_CARDS = 1;
    static final int THEME_SYSTEM = 0, THEME_LIGHT = 1, THEME_DARK = 2;

    private final SharedPreferences sp;

    Prefs(Context c) { sp = c.getSharedPreferences("neon_notes", Context.MODE_PRIVATE); }

    int layout() { return sp.getInt("layout", LAYOUT_PREVIEW); }
    void setLayout(int v) { sp.edit().putInt("layout", v).apply(); }
    int theme() { return sp.getInt("theme", THEME_SYSTEM); }
    void setTheme(int v) { sp.edit().putInt("theme", v).apply(); }
    boolean dynamic() { return sp.getBoolean("dynamic", true); }
    void setDynamic(boolean v) { sp.edit().putBoolean("dynamic", v).apply(); }
    boolean finger() { return sp.getBoolean("finger", true); }
    void setFinger(boolean v) { sp.edit().putBoolean("finger", v).apply(); }
    boolean degrees() { return sp.getBoolean("degrees", false); }
    void setDegrees(boolean v) { sp.edit().putBoolean("degrees", v).apply(); }
    int digits() { return sp.getInt("digits", 8); }
    void setDigits(int v) { sp.edit().putInt("digits", v).apply(); }
    String category() { return sp.getString("category", "Personal"); }
    void setCategory(String c) { sp.edit().putString("category", c).apply(); }
    int penTool() { return sp.getInt("penTool", 0); }
    int penColor() { return sp.getInt("penColor", 0); }
    float penSize() { return sp.getFloat("penSize", 3f); }
    void setPen(int tool, int color, float size) { sp.edit().putInt("penTool", tool).putInt("penColor", color).putFloat("penSize", size).apply(); }

    List<String> categories() {
        String s = sp.getString("categories", "Personal\nWork\nOthers");
        List<String> l = new ArrayList<>();
        for (String x : s.split("\n")) if (!x.trim().isEmpty()) l.add(x.trim());
        if (l.isEmpty()) l.add("Personal");
        return l;
    }

    void setCategories(List<String> l) {
        StringBuilder b = new StringBuilder();
        for (String s : l) { if (b.length() > 0) b.append('\n'); b.append(s); }
        sp.edit().putString("categories", b.toString()).apply();
    }
}
