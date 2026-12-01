package com.cybrdelic.antigravity;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.util.StateSet;

/**
 * Antigravity App multi-theme visual tokens:
 * - Black & Dark presets (Obsidian, OLED Pure Black, Black + Neon/Crimson/Emerald/Violet/Gold)
 * - Colored GUI themes (Midnight Blue, Aurora Teal, Emerald Pine, Amethyst Dusk, Crimson Velvet, Espresso, Nordic, Cyber)
 * - Light & Tinted Paper themes (Clean Paper, Warm Sand, Sky Mist, Mint Dew, Lavender, Rose Quartz)
 * - Independent GUI Accent override (Auto, Cobalt, Cyan, Emerald, Violet, Rose, Amber, Coral, Mint, Red, Monochrome)
 */
final class Theme {
    static final String CAT_ALL = "all";
    static final String CAT_BLACK = "black";
    static final String CAT_COLOR = "color";
    static final String CAT_LIGHT = "light";

    static final class ThemeSpec {
        final String id;
        final String name;
        final String subtitle;
        final String category;
        final boolean lightMode;
        final boolean pureBlack;
        final int bg;
        final int sidebarBg;
        final int surface;
        final int surfaceAlt;
        final int surfaceHover;
        final int chipBg;
        final int border;
        final int borderSubtle;
        final int ink;
        final int muted;
        final int faint;
        final String defaultAccentId;

        ThemeSpec(String id, String name, String subtitle, String category,
                  boolean lightMode, boolean pureBlack,
                  int bg, int sidebarBg, int surface, int surfaceAlt, int surfaceHover, int chipBg,
                  int border, int borderSubtle, int ink, int muted, int faint, String defaultAccentId) {
            this.id = id;
            this.name = name;
            this.subtitle = subtitle;
            this.category = category;
            this.lightMode = lightMode;
            this.pureBlack = pureBlack;
            this.bg = bg;
            this.sidebarBg = sidebarBg;
            this.surface = surface;
            this.surfaceAlt = surfaceAlt;
            this.surfaceHover = surfaceHover;
            this.chipBg = chipBg;
            this.border = border;
            this.borderSubtle = borderSubtle;
            this.ink = ink;
            this.muted = muted;
            this.faint = faint;
            this.defaultAccentId = defaultAccentId;
        }
    }

    static final class AccentSpec {
        final String id;
        final String name;
        final int darkFill;
        final int darkText;
        final int darkSubtle;
        final int lightFill;
        final int lightText;
        final int lightSubtle;

        AccentSpec(String id, String name,
                   int darkFill, int darkText, int darkSubtle,
                   int lightFill, int lightText, int lightSubtle) {
            this.id = id;
            this.name = name;
            this.darkFill = darkFill;
            this.darkText = darkText;
            this.darkSubtle = darkSubtle;
            this.lightFill = lightFill;
            this.lightText = lightText;
            this.lightSubtle = lightSubtle;
        }
    }

    static final ThemeSpec[] PRESETS = {
        // ---- Black & Matte Dark ("black with the GUI") ----
        new ThemeSpec("obsidian", "Obsidian", "Matte dark", CAT_BLACK, false, false,
            0xFF0F0F10, 0xFF121315, 0xFF18191C, 0xFF141518, 0xFF222328, 0xFF23252B,
            0xFF26272C, 0xFF1C1D21, 0xFFECECEE, 0xFF9CA3AF, 0xFF6B7280, "cobalt"),

        new ThemeSpec("oled_black", "Pure Black", "True OLED #000", CAT_BLACK, false, true,
            0xFF000000, 0xFF050507, 0xFF0C0C0F, 0xFF08080A, 0xFF17171C, 0xFF1A1B22,
            0xFF20212A, 0xFF14151B, 0xFFF3F4F6, 0xFF9CA3AF, 0xFF6B7280, "cobalt"),

        new ThemeSpec("black_cyan", "Black \u00b7 Cyan", "OLED + electric teal", CAT_BLACK, false, true,
            0xFF000000, 0xFF030709, 0xFF081217, 0xFF050C10, 0xFF0F2129, 0xFF122730,
            0xFF163340, 0xFF0D1F27, 0xFFE8FBFC, 0xFF8BB7BF, 0xFF537E87, "cyan"),

        new ThemeSpec("black_crimson", "Black \u00b7 Crimson", "OLED + rose red", CAT_BLACK, false, true,
            0xFF000000, 0xFF080305, 0xFF13080C, 0xFF0C0508, 0xFF220E15, 0xFF271119,
            0xFF391824, 0xFF200D14, 0xFFFFF0F3, 0xFFC98FA0, 0xFF8B5867, "rose"),

        new ThemeSpec("black_emerald", "Black \u00b7 Emerald", "OLED + matrix green", CAT_BLACK, false, true,
            0xFF000000, 0xFF030805, 0xFF08140D, 0xFF050D08, 0xFF0F2418, 0xFF122B1D,
            0xFF183C28, 0xFF0D2216, 0xFFECFCF2, 0xFF88BA9D, 0xFF528366, "emerald"),

        new ThemeSpec("black_violet", "Black \u00b7 Violet", "OLED + ultraviolet", CAT_BLACK, false, true,
            0xFF000000, 0xFF06030A, 0xFF10091B, 0xFF0A0612, 0xFF1C1130, 0xFF211538,
            0xFF311F52, 0xFF1A102C, 0xFFF5EEFF, 0xFFB09CD6, 0xFF77629D, "violet"),

        new ThemeSpec("black_amber", "Black \u00b7 Gold", "OLED + warm gold", CAT_BLACK, false, true,
            0xFF000000, 0xFF080602, 0xFF130E05, 0xFF0D0903, 0xFF22190A, 0xFF281E0C,
            0xFF3A2C13, 0xFF201809, 0xFFFFF7EA, 0xFFC8AF88, 0xFF8E7753, "amber"),

        // ---- Colored GUI Themes ("colors with the GUI") ----
        new ThemeSpec("midnight", "Midnight Blue", "Deep sapphire UI", CAT_COLOR, false, false,
            0xFF09111F, 0xFF0C1628, 0xFF122038, 0xFF0E192D, 0xFF1B2E50, 0xFF1F355C,
            0xFF274170, 0xFF172745, 0xFFEDF4FF, 0xFF95B3DC, 0xFF6080AA, "cobalt"),

        new ThemeSpec("aurora", "Aurora Teal", "Oceanic cyan UI", CAT_COLOR, false, false,
            0xFF051418, 0xFF071C22, 0xFF0B272F, 0xFF081F26, 0xFF133944, 0xFF16424F,
            0xFF1D5161, 0xFF0F2F39, 0xFFE7FBF9, 0xFF88BCC2, 0xFF53878E, "cyan"),

        new ThemeSpec("forest", "Emerald Pine", "Deep forest UI", CAT_COLOR, false, false,
            0xFF07140D, 0xFF091C12, 0xFF0F271A, 0xFF0B1F14, 0xFF163927, 0xFF1A422D,
            0xFF225339, 0xFF122F1F, 0xFFE9FAF0, 0xFF8CBCA1, 0xFF57866B, "emerald"),

        new ThemeSpec("amethyst", "Amethyst Dusk", "Rich plum UI", CAT_COLOR, false, false,
            0xFF110A1E, 0xFF160D26, 0xFF1F1436, 0xFF180F2B, 0xFF2B1D4A, 0xFF322255,
            0xFF422C6E, 0xFF251842, 0xFFF4EDFF, 0xFFB7A1DC, 0xFF7F68A8, "violet"),

        new ThemeSpec("crimson", "Crimson Velvet", "Burgundy noir UI", CAT_COLOR, false, false,
            0xFF17090D, 0xFF1F0C12, 0xFF2A121A, 0xFF210E14, 0xFF3B1A26, 0xFF441E2C,
            0xFF582638, 0xFF31151F, 0xFFFFECF1, 0xFFD299A9, 0xFF955E6E, "rose"),

        new ThemeSpec("espresso", "Espresso Gold", "Warm roast UI", CAT_COLOR, false, false,
            0xFF140F0A, 0xFF1B140E, 0xFF251B12, 0xFF1E160F, 0xFF35281C, 0xFF3D2E20,
            0xFF503C29, 0xFF2C2117, 0xFFFDF5E8, 0xFFC9B194, 0xFF90795E, "amber"),

        new ThemeSpec("nord", "Nordic Slate", "Arctic steel UI", CAT_COLOR, false, false,
            0xFF161B24, 0xFF1B212D, 0xFF222A39, 0xFF1D2432, 0xFF2C364A, 0xFF323E54,
            0xFF3E4B66, 0xFF262F41, 0xFFECEFF4, 0xFFA0ABC2, 0xFF6D7A93, "cobalt"),

        new ThemeSpec("synthwave", "Cyber Indigo", "Neon indigo UI", CAT_COLOR, false, false,
            0xFF0C0818, 0xFF100B21, 0xFF181031, 0xFF130D27, 0xFF241849, 0xFF2A1C54,
            0xFF3B2873, 0xFF1E143D, 0xFFF2EEFF, 0xFFAAA0E2, 0xFF7466B0, "cyan"),

        // ---- Light & Tinted Paper Themes ----
        new ThemeSpec("light", "Clean Paper", "Crisp white UI", CAT_LIGHT, true, false,
            0xFFFFFFFF, 0xFFF7F7F8, 0xFFF4F4F5, 0xFFFAFAFB, 0xFFEAECEF, 0xFFEAECEF,
            0xFFE4E4E7, 0xFFF0F0F3, 0xFF111113, 0xFF52525B, 0xFF71717A, "cobalt"),

        new ThemeSpec("warm_paper", "Warm Sand", "Cream sepia UI", CAT_LIGHT, true, false,
            0xFFFAF5EB, 0xFFF3ECE0, 0xFFEFE6D5, 0xFFF7F1E5, 0xFFE5DAC3, 0xFFE5DAC3,
            0xFFDDD0B8, 0xFFEAE1D0, 0xFF231C14, 0xFF6B5B47, 0xFF92806A, "amber"),

        new ThemeSpec("sky_mist", "Sky Mist", "Ice blue UI", CAT_LIGHT, true, false,
            0xFFF2F7FF, 0xFFEBF2FE, 0xFFE4EDFD, 0xFFF7FAFF, 0xFFD6E5FC, 0xFFD6E5FC,
            0xFFC5D7F6, 0xFFDDE9FB, 0xFF0F1A2E, 0xFF475E82, 0xFF6E85AB, "cobalt"),

        new ThemeSpec("mint_dew", "Mint Dew", "Botanical light UI", CAT_LIGHT, true, false,
            0xFFF1FBF6, 0xFFE7F6EE, 0xFFDFF1E7, 0xFFF6FCF9, 0xFFCEEBD9, 0xFFCEEBD9,
            0xFFBCE0CB, 0xFFD8EFE2, 0xFF0D2419, 0xFF3F6954, 0xFF668F7A, "emerald"),

        new ThemeSpec("lavender", "Lavender", "Soft lilac UI", CAT_LIGHT, true, false,
            0xFFF7F3FF, 0xFFEFE9FE, 0xFFE7DDF9, 0xFFFAF7FF, 0xFFDCD0F7, 0xFFDCD0F7,
            0xFFCEBEEE, 0xFFE3D9F7, 0xFF1C1230, 0xFF5A4A7A, 0xFF8171A1, "violet"),

        new ThemeSpec("rose_quartz", "Rose Quartz", "Blush paper UI", CAT_LIGHT, true, false,
            0xFFFFF4F6, 0xFFFDECEF, 0xFFF9DFE5, 0xFFFFF8F9, 0xFFF4CFD8, 0xFFF4CFD8,
            0xFFEABEC9, 0xFFF6DAE1, 0xFF2A1118, 0xFF784955, 0xFFA1707D, "rose")
    };

    static final AccentSpec[] ACCENTS = {
        new AccentSpec("auto", "Auto", 0, 0, 0, 0, 0, 0),
        new AccentSpec("cobalt", "Cobalt", 0xFF2F7CF6, 0xFF60A5FA, 0x243B82F6, 0xFF2563EB, 0xFF1D4ED8, 0x1A2563EB),
        new AccentSpec("cyan", "Cyan", 0xFF06B6D4, 0xFF22D3EE, 0x2406B6D4, 0xFF0891B2, 0xFF0E7490, 0x1A0891B2),
        new AccentSpec("emerald", "Emerald", 0xFF10B981, 0xFF34D399, 0x2410B981, 0xFF059669, 0xFF047857, 0x1A059669),
        new AccentSpec("violet", "Violet", 0xFF8B5CF6, 0xFFA78BFA, 0x248B5CF6, 0xFF7C3AED, 0xFF6D28D9, 0x1A7C3AED),
        new AccentSpec("rose", "Rose", 0xFFF43F5E, 0xFFFB7185, 0x24F43F5E, 0xFFE11D48, 0xFFBE123C, 0x1AE11D48),
        new AccentSpec("amber", "Amber", 0xFFF59E0B, 0xFFFBBF24, 0x24F59E0B, 0xFFD97706, 0xFFB45309, 0x1AD97706),
        new AccentSpec("coral", "Coral", 0xFFF97316, 0xFFFB923C, 0x24F97316, 0xFFEA580C, 0xFFC2410C, 0x1AEA580C),
        new AccentSpec("mint", "Mint", 0xFF14B8A6, 0xFF2DD4BF, 0x2414B8A6, 0xFF0D9488, 0xFF0F766E, 0x1A0D9488),
        new AccentSpec("red", "Crimson", 0xFFEF4444, 0xFFF87171, 0x24EF4444, 0xFFDC2626, 0xFFB91C1C, 0x1ADC2626),
        new AccentSpec("mono", "Mono", 0xFFECECEE, 0xFFE5E7EB, 0x20FFFFFF, 0xFF111113, 0xFF111113, 0x14000000)
    };

    String themeId = "obsidian";
    String accentId = "auto";
    String themeName = "Obsidian";
    boolean lightMode;
    boolean pureBlack;

    int BG;
    int SIDEBAR_BG;
    int SURFACE;
    int SURFACE_ALT;
    int SURFACE_HOVER;
    int CHIP_BG;
    int BORDER;
    int BORDER_SUBTLE;
    int INK;
    int ON_BLUE;
    int MUTED;
    int FAINT;
    int BLUE;
    int BLUE_TEXT;
    int BLUE_SUBTLE;
    int GREEN;
    int GREEN_BG;
    int RED;
    int RED_BG;
    int AMBER;
    int AMBER_BG;
    int STOPPED;
    int STOPPED_BG;
    int STOPPED_BORDER;
    int PURPLE;
    int PURPLE_BG;
    int ORANGE;
    int SCRIM;
    int SEND_BG;
    int SEND_FG;

    // Liquid Glass & Global Illumination tokens
    int GLASS_FILL;
    int GLASS_SHEET;
    int GLASS_BAR;
    int GLASS_RIM_TOP;
    int GLASS_RIM_BOT;
    int GLASS_HIGHLIGHT;
    int GI_KEY;
    int GI_BOUNCE;
    int GI_AMBIENT;

    Theme(boolean lightMode) {
        setTheme(lightMode ? "light" : "obsidian", "auto");
    }

    Theme(String themeId, String accentId) {
        setTheme(themeId, accentId);
    }

    static ThemeSpec findPreset(String id) {
        if (id != null) {
            for (ThemeSpec s : PRESETS) {
                if (s.id.equals(id)) return s;
            }
        }
        return PRESETS[0];
    }

    static AccentSpec findAccent(String id) {
        if (id != null) {
            for (AccentSpec a : ACCENTS) {
                if (a.id.equals(id)) return a;
            }
        }
        return ACCENTS[0];
    }

    void setLightMode(boolean light) {
        setTheme(light ? "light" : "obsidian", accentId);
    }

    void setTheme(String themeId, String accentId) {
        ThemeSpec spec = findPreset(themeId);
        AccentSpec reqAccent = findAccent(accentId);
        this.themeId = spec.id;
        this.accentId = reqAccent.id;
        this.themeName = spec.name;
        this.lightMode = spec.lightMode;
        this.pureBlack = spec.pureBlack;

        BG            = spec.bg;
        SIDEBAR_BG    = spec.sidebarBg;
        SURFACE       = spec.surface;
        SURFACE_ALT   = spec.surfaceAlt;
        SURFACE_HOVER = spec.surfaceHover;
        CHIP_BG       = spec.chipBg;
        BORDER        = spec.border;
        BORDER_SUBTLE = spec.borderSubtle;
        INK           = spec.ink;
        MUTED         = spec.muted;
        FAINT         = spec.faint;

        String resolvedAccId = "auto".equals(reqAccent.id) ? spec.defaultAccentId : reqAccent.id;
        AccentSpec acc = findAccent(resolvedAccId);
        if ("auto".equals(acc.id)) acc = findAccent("cobalt");

        if ("mono".equals(acc.id)) {
            BLUE        = lightMode ? 0xFF18181B : 0xFFECECEE;
            BLUE_TEXT   = lightMode ? 0xFF18181B : 0xFFF4F4F5;
            BLUE_SUBTLE = lightMode ? 0x16000000 : 0x22FFFFFF;
        } else {
            BLUE        = lightMode ? acc.lightFill : acc.darkFill;
            BLUE_TEXT   = lightMode ? acc.lightText : acc.darkText;
            BLUE_SUBTLE = lightMode ? acc.lightSubtle : acc.darkSubtle;
        }
        ON_BLUE = contrastOn(BLUE);

        // When explicit accent or colored/pure-black preset is used, send button embraces GUI accent!
        if ("mono".equals(acc.id) || ("obsidian".equals(spec.id) && "auto".equals(reqAccent.id))) {
            SEND_BG = INK;
            SEND_FG = BG;
        } else {
            SEND_BG = BLUE;
            SEND_FG = ON_BLUE;
        }

        if (lightMode) {
            GREEN          = 0xFF16A34A;
            GREEN_BG       = 0x1A16A34A;
            RED            = 0xFFDC2626;
            RED_BG         = 0x1ADC2626;
            AMBER          = 0xFFCA8A04;
            AMBER_BG       = 0x1ACA8A04;
            STOPPED        = 0xFFD97706;
            STOPPED_BG     = 0x1AD97706;
            STOPPED_BORDER = 0x55D97706;
            PURPLE         = 0xFF7C3AED;
            PURPLE_BG      = 0x1A7C3AED;
            ORANGE         = 0xFFEA580C;
            SCRIM          = 0x48000000;
        } else {
            GREEN          = 0xFF4ADE80;
            GREEN_BG       = 0x1F4ADE80;
            RED            = 0xFFF87171;
            RED_BG         = 0x1FF87171;
            AMBER          = 0xFFEAB308;
            AMBER_BG       = 0x1FEAB308;
            STOPPED        = 0xFFF59E0B;
            STOPPED_BG     = 0x1AF59E0B;
            STOPPED_BORDER = 0x55F59E0B;
            PURPLE         = 0xFFA855F7;
            PURPLE_BG      = 0x1FA855F7;
            ORANGE         = 0xFFFB923C;
            SCRIM          = pureBlack ? 0xB8000000 : 0x99000000;
        }

        boolean isMono = "mono".equals(acc.id);
        int keyBase = isMono ? (lightMode ? 0xFF94A3B8 : 0xFF5B82C4) : BLUE;
        if (lightMode) {
            GLASS_FILL      = withAlpha(blendColor(SURFACE_ALT, 0xFFFFFFFF, 0.35f), 196);
            GLASS_SHEET     = withAlpha(blendColor(SURFACE_ALT, 0xFFFFFFFF, 0.48f), 228);
            GLASS_BAR       = withAlpha(BG, 168);
            GLASS_RIM_TOP   = blendColor(0xF0FFFFFF, keyBase, isMono ? 0.08f : 0.18f);
            GLASS_RIM_BOT   = withAlpha(BORDER, 155);
            GLASS_HIGHLIGHT = 0x72FFFFFF;
            GI_KEY          = blendColor(BG, keyBase, 0.20f);
            GI_BOUNCE       = blendColor(BG, isMono ? 0xFF64748B : BLUE_TEXT, 0.14f);
            GI_AMBIENT      = blendColor(BG, SURFACE, 0.36f);
        } else {
            GLASS_FILL      = withAlpha(blendColor(BG, SURFACE, pureBlack ? 0.20f : 0.35f), pureBlack ? 186 : 176);
            GLASS_SHEET     = withAlpha(blendColor(BG, SURFACE, pureBlack ? 0.28f : 0.44f), pureBlack ? 222 : 210);
            GLASS_BAR       = withAlpha(BG, pureBlack ? 178 : 162);
            GLASS_RIM_TOP   = blendColor(0x36FFFFFF, keyBase, isMono ? 0.14f : 0.28f);
            GLASS_RIM_BOT   = withAlpha(0xFFFFFFFF, 16);
            GLASS_HIGHLIGHT = 0x1CFFFFFF;
            GI_KEY          = isMono ? 0xFF5B82C4 : BLUE;
            GI_BOUNCE       = isMono ? 0xFF3A4B70 : blendColor(BLUE, PURPLE, 0.35f);
            GI_AMBIENT      = isMono ? 0xFF1A2233 : blendColor(BG, BLUE, 0.24f);
        }
    }

    static int blendColor(int c1, int c2, float ratio) {
        float t = Math.max(0f, Math.min(1f, ratio));
        int a = Math.round(Color.alpha(c1) + (Color.alpha(c2) - Color.alpha(c1)) * t);
        int r = Math.round(Color.red(c1) + (Color.red(c2) - Color.red(c1)) * t);
        int g = Math.round(Color.green(c1) + (Color.green(c2) - Color.green(c1)) * t);
        int b = Math.round(Color.blue(c1) + (Color.blue(c2) - Color.blue(c1)) * t);
        return Color.argb(a, r, g, b);
    }

    static int accentSwatchColor(AccentSpec acc, boolean lightMode) {
        if ("auto".equals(acc.id)) return lightMode ? 0xFF64748B : 0xFF94A3B8;
        return lightMode ? acc.lightFill : acc.darkFill;
    }

    static int contrastOn(int bgColor) {
        int r = Color.red(bgColor);
        int g = Color.green(bgColor);
        int b = Color.blue(bgColor);
        double lum = (0.299 * r + 0.587 * g + 0.114 * b) / 255.0;
        return lum > 0.60 ? 0xFF0A0B0D : 0xFFFFFFFF;
    }

    static int withAlpha(int color, int alpha) {
        return Color.argb(Math.max(0, Math.min(255, alpha)),
            Color.red(color), Color.green(color), Color.blue(color));
    }

    static int dp(Context ctx, float d) {
        return Math.round(d * ctx.getResources().getDisplayMetrics().density);
    }

    static GradientDrawable rect(int fill, int stroke, int strokeWidthPx, float radiusPx) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fill);
        if (strokeWidthPx > 0 && stroke != Color.TRANSPARENT) {
            gd.setStroke(strokeWidthPx, stroke);
        }
        gd.setCornerRadius(radiusPx);
        return gd;
    }

    static GradientDrawable circle(int fill, int stroke, int strokeWidthPx) {
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.OVAL);
        gd.setColor(fill);
        if (strokeWidthPx > 0 && stroke != Color.TRANSPARENT) {
            gd.setStroke(strokeWidthPx, stroke);
        }
        return gd;
    }

    static StateListDrawable hoverBg(int normalColor, int pressedColor, float radiusPx) {
        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[]{android.R.attr.state_pressed}, rect(pressedColor, Color.TRANSPARENT, 0, radiusPx));
        sld.addState(StateSet.WILD_CARD, rect(normalColor, Color.TRANSPARENT, 0, radiusPx));
        return sld;
    }

    static StateListDrawable hoverBorderedBg(int normalColor, int pressedColor, int strokeColor, int strokePx, float radiusPx) {
        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[]{android.R.attr.state_pressed}, rect(pressedColor, strokeColor, strokePx, radiusPx));
        sld.addState(StateSet.WILD_CARD, rect(normalColor, strokeColor, strokePx, radiusPx));
        return sld;
    }
}
