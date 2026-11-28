package com.tidechat.app;

import android.content.Context;

/** All colors used by the app, resolved for the active light/dark theme. */
public final class Palette {
    public final boolean dark;
    public final int bg;
    public final int surface;
    public final int surfaceAlt;
    public final int surfaceSunken;
    public final int text;
    public final int text2;
    public final int text3;
    public final int accent;
    public final int accentSoft;
    public final int accentBorder;
    public final int bubble;
    public final int divider;
    public final int codeBg;
    public final int codeHeader;
    public final int danger;
    public final int dangerSoft;
    public final int scrim;

    private Palette(boolean dark, int bg, int surface, int surfaceAlt, int surfaceSunken,
                    int text, int text2, int text3, int accent, int accentSoft, int accentBorder,
                    int bubble, int divider, int codeBg, int codeHeader, int danger, int dangerSoft,
                    int scrim) {
        this.dark = dark;
        this.bg = bg;
        this.surface = surface;
        this.surfaceAlt = surfaceAlt;
        this.surfaceSunken = surfaceSunken;
        this.text = text;
        this.text2 = text2;
        this.text3 = text3;
        this.accent = accent;
        this.accentSoft = accentSoft;
        this.accentBorder = accentBorder;
        this.bubble = bubble;
        this.divider = divider;
        this.codeBg = codeBg;
        this.codeHeader = codeHeader;
        this.danger = danger;
        this.dangerSoft = dangerSoft;
        this.scrim = scrim;
    }

    public static Palette light() {
        return new Palette(false,
                0xFFFFFFFF, 0xFFFFFFFF, 0xFFF5F6F8, 0xFFF7F7FA,
                0xFF101114, 0xFF63646B, 0xFF9A9BA1,
                0xFF4D6BFE, 0xFFEDF1FF, 0xFFDCE4FF,
                0xFFEFF3FF, 0xFFEFEFF2, 0xFFF7F7F9, 0xFFEFEFF3,
                0xFFE5484D, 0xFFFFECEC, 0x66000000);
    }

    public static Palette dark() {
        return new Palette(true,
                0xFF131416, 0xFF1C1D20, 0xFF242529, 0xFF1F2024,
                0xFFECECEE, 0xFFA0A1A8, 0xFF77787F,
                0xFF8AA0FF, 0xFF232B45, 0xFF39466F,
                0xFF26304A, 0xFF2A2B30, 0xFF17181B, 0xFF202126,
                0xFFFF6B6B, 0xFF3A2226, 0x99000000);
    }

    public static Palette of(boolean dark) {
        return dark ? dark() : light();
    }

    public static Palette of(Context c) {
        return of(ThemeManager.isDark(c));
    }
}
