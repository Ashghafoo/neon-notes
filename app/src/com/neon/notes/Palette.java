package com.neon.notes;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Color;
import android.os.Build;

/** Neon colours. Follows the system theme and Android dynamic colour (Material You) when available. */
final class Palette {
    boolean dark;
    int bg, card, cardHi, chip, chipSel, onChipSel, text, muted, accent, onAccent, accentContainer, danger, scrim, glass, rimHi, rimLo, iconHi, iconLo, divider, sheet;

    static Palette make(Context c, Prefs prefs) {
        Palette p = new Palette();
        int mode = prefs.theme();
        boolean night = (c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        p.dark = mode == Prefs.THEME_DARK || (mode == Prefs.THEME_SYSTEM && night);
        boolean dyn = prefs.dynamic() && Build.VERSION.SDK_INT >= 31;
        int a200 = dyn ? sys(c, "system_accent1_200", 0) : 0, a600 = dyn ? sys(c, "system_accent1_600", 0) : 0;
        int a100 = dyn ? sys(c, "system_accent1_100", 0) : 0, a700 = dyn ? sys(c, "system_accent1_700", 0) : 0;
        int n900 = dyn ? sys(c, "system_neutral1_900", 0) : 0, n50 = dyn ? sys(c, "system_neutral1_50", 0) : 0;
        int n100 = dyn ? sys(c, "system_neutral1_100", 0) : 0, n800 = dyn ? sys(c, "system_neutral1_800", 0) : 0;
        boolean ok = dyn && a200 != 0 && a600 != 0;
        if (p.dark) {
            p.bg = 0xFF000000;
            p.accent = ok ? a200 : 0xFF5EEAD4;
            p.accentContainer = ok ? a700 : 0xFF134E4A;
            p.card = ok ? Fx.mix(n900, Color.BLACK, 0.62f) : 0xFF0E0F10;
            p.cardHi = ok ? Fx.mix(n800, Color.BLACK, 0.55f) : 0xFF1A1C1D;
            p.chip = ok ? Fx.mix(n800, Color.BLACK, 0.25f) : 0xFF2B2D2E;
            p.text = 0xFFF2F2F5; p.muted = 0xFFA3A3AB;
            p.onAccent = 0xFF00201C;
            p.glass = 0x66202226; p.rimHi = 0x80FFFFFF; p.rimLo = 0x14FFFFFF;
            p.iconHi = 0xFFD2D2D6; p.iconLo = 0xFF76767C;
            p.sheet = ok ? Fx.mix(n900, Color.BLACK, 0.4f) : 0xFF17191A;
            p.divider = 0x22FFFFFF; p.scrim = 0x99000000;
        } else {
            p.bg = ok ? Fx.mix(n50, Color.WHITE, 0.4f) : 0xFFF4F5F7;
            p.accent = ok ? a600 : 0xFF0F766E;
            p.accentContainer = ok ? a100 : 0xFFCCFBF1;
            p.card = 0xFFFFFFFF;
            p.cardHi = ok ? Fx.mix(n50, Color.WHITE, 0.6f) : 0xFFF7F8FA;
            p.chip = ok ? n100 : 0xFFE3E5E8;
            p.text = 0xFF121316; p.muted = 0xFF666A72;
            p.onAccent = 0xFFFFFFFF;
            p.glass = 0x99FFFFFF; p.rimHi = 0xCCFFFFFF; p.rimLo = 0x30000000;
            p.iconHi = 0xFF5B5C63; p.iconLo = 0xFF26272B;
            p.sheet = 0xFFFFFFFF;
            p.divider = 0x1F000000; p.scrim = 0x66000000;
        }
        p.chipSel = p.accentContainer;
        p.onChipSel = p.dark ? 0xFFFFFFFF : 0xFF10131A;
        p.danger = p.dark ? 0xFFFF6B6B : 0xFFC62828;
        return p;
    }

    private static int sys(Context c, String name, int def) {
        try {
            int id = c.getResources().getIdentifier(name, "color", "android");
            return id == 0 ? def : c.getResources().getColor(id, c.getTheme());
        } catch (Exception e) { return def; }
    }
}
