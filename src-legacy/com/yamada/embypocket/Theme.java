package com.yamada.embypocket;

import android.content.Context;
import android.graphics.Color;

/**
 * 主题材质与莫奈动态取色：
 * - liquid：液态玻璃（清晰折射高光）
 * - frost：磨砂玻璃（柔雾扩散）
 * - monet：莫奈取色（Android 12+ 系统壁纸取色 / 柔和影院莫奈色阶）
 * - cinema：影院暗室（克制低干扰暗灰）
 */
final class Theme {
    static final String PRESET_LIQUID = "liquid";
    static final String PRESET_FROST  = "frost";
    static final String PRESET_MONET  = "monet";
    static final String PRESET_CINEMA = "cinema";

    private static final String PREFS = "lumen";
    private static final String KEY_PRESET = "preset";

    final String name;
    final String preset;
    final boolean day;
    int bg, bgElev, surface, card, text, textDim, textMute, accent, accentText, line;
    final String wallpaper = "", wallSize = "cover";
    final boolean wallFixed = true;
    final float wallDim = 0.35f, wallBlur = 0f;

    boolean glass = true, glassRim = true, glassRefract = true, glassSpecular = true;
    int glassTint = 0x10EEF5FF;
    float glassBlur = 0.18f, glassRadius = 31f, glassOpacity = 1f;
    float glassRimStrength = 0.78f, glassEdge = 0.14f, glassBend = 0.72f, glassChroma = 0.18f;
    float glassFrost = 0f, glassFog = 0f;
    final boolean glassEdgeAA = false;
    final float cardRadius = 18f, pillRadius = 999f, gap = 12f;
    final StyleTokens style = new StyleTokens();

    Theme copy() {
        Theme c = new Theme(day, preset, null);
        c.bg = bg; c.bgElev = bgElev; c.surface = surface; c.card = card;
        c.text = text; c.textDim = textDim; c.textMute = textMute;
        c.accent = accent; c.accentText = accentText; c.line = line;
        c.glass = glass; c.glassRim = glassRim; c.glassRefract = glassRefract; c.glassSpecular = glassSpecular;
        c.glassTint = glassTint; c.glassBlur = glassBlur; c.glassRadius = glassRadius; c.glassOpacity = glassOpacity;
        c.glassRimStrength = glassRimStrength; c.glassEdge = glassEdge; c.glassBend = glassBend;
        c.glassChroma = glassChroma; c.glassFrost = glassFrost; c.glassFog = glassFog;
        return c;
    }

    private Theme(boolean day, String preset, Context ctx) {
        this.day = day;
        this.preset = validPreset(preset);
        this.name = labelOf(this.preset);

        // 1) 基准影院玻璃色板
        bg = day ? 0xFFF4F2EE : 0xFF0D0E12;
        bgElev = day ? 0xFFFAF8F4 : 0xFF16181E;
        surface = bgElev;
        card = day ? 0xFFFFFFFF : 0xFF1F222A;
        text = day ? 0xFF1B1C20 : 0xFFF3F5FA;
        textDim = day ? 0xFF5A564C : 0xFFCBD0DB;
        textMute = day ? 0xFF7D786C : 0xFF8C92A3;
        accent = day ? 0xFFFFBE43 : 0xFF99A3FF;
        accentText = day ? 0xFF755000 : accent;
        line = day ? 0x225A564C : 0x224E5466;

        // 2) 根据风格覆盖材质与色调
        if (PRESET_FROST.equals(this.preset)) {
            glassFrost = 0.90f;
            glassFog = 0.28f;
            glassBlur = 0.48f;
            glassRefract = false;
            glassSpecular = false;
            glassRimStrength = 0.45f;
            glassTint = day ? 0x36FFFFFF : 0x361B1F2A;
        } else if (PRESET_MONET.equals(this.preset)) {
            applyMonet(ctx, day);
        } else if (PRESET_CINEMA.equals(this.preset)) {
            bg = day ? 0xFFEFECE6 : 0xFF08090C;
            bgElev = day ? 0xFFF7F4EE : 0xFF121318;
            surface = bgElev;
            card = day ? 0xFFFFFFFF : 0xFF191B22;
            accent = day ? 0xFFD97724 : 0xFFE8B04B;
            accentText = day ? 0xFF8C460A : accent;
            glassFrost = 0.18f;
            glassBlur = 0.24f;
            glassRimStrength = 0.55f;
            glassChroma = 0.08f;
            glassTint = day ? 0x16FFF4E2 : 0x1415171E;
        }

        // 3) 电视：坐得远、用手柄/遥控器，整体放大字号、加宽页面留白。
        //    只动 StyleTokens，不碰色板，所以所有预设（液态/磨砂/莫奈/影院）都受益。
        if (ctx != null && LayoutConfig.isTv(ctx)) {
            style.fontScale = 1.30f;
            style.spacingScale = 1.12f;
            style.pagePadding = 58f;
            style.cardGap = 20f;
            style.cardRadius = 20f;
            // 854x480 的电视上 hero 占八成屏高时，下面第一行标题会被底部导航压住。
            // 按屏幕高度取比例，再夹在合理区间，任何分辨率都留得下一行内容。
            style.heroHeight = LayoutConfig.tvHeroHeightDp(ctx);
        }
    }

    private void applyMonet(Context ctx, boolean day) {
        int seedAccent = day ? 0xFF4F6B94 : 0xFFAEC6FF;
        int seedNeutral = day ? 0xFFF2F4F8 : 0xFF11141B;
        int seedSurface = day ? 0xFFFFFFFF : 0xFF1C212C;
        int seedContainer = day ? 0xFFE5EAF2 : 0xFF232936;
        if (ctx != null && android.os.Build.VERSION.SDK_INT >= 31) {
            try {
                seedAccent = ctx.getColor(day ? android.R.color.system_accent1_600 : android.R.color.system_accent1_200);
                seedNeutral = ctx.getColor(day ? android.R.color.system_neutral1_50 : android.R.color.system_neutral1_900);
                seedSurface = ctx.getColor(day ? android.R.color.system_neutral1_10 : android.R.color.system_neutral1_800);
                seedContainer = ctx.getColor(day ? android.R.color.system_neutral2_100 : android.R.color.system_neutral2_800);
            } catch (Throwable ignored) {}
        } else if (ctx != null) {
            try {
                android.app.WallpaperManager wm = android.app.WallpaperManager.getInstance(ctx);
                if (wm != null && android.os.Build.VERSION.SDK_INT >= 27) {
                    android.app.WallpaperColors wc = wm.getWallpaperColors(android.app.WallpaperManager.FLAG_SYSTEM);
                    if (wc != null) {
                        int p = wc.getPrimaryColor().toArgb();
                        seedAccent = mixColor(p, day ? 0xFF2B4C7E : 0xFFD6E4FF, day ? 0.25f : 0.45f);
                        seedNeutral = mixColor(p, day ? 0xFFF6F6F9 : 0xFF0F1117, 0.88f);
                        seedSurface = mixColor(p, day ? 0xFFFFFFFF : 0xFF1A1E28, 0.84f);
                        seedContainer = mixColor(p, day ? 0xFFEAECEF : 0xFF232836, 0.80f);
                    }
                }
            } catch (Throwable ignored) {}
        }
        bg = seedNeutral;
        // Material You 层级：页面最浅，容器/底栏/卡片用 tonal container 而不是纯白，
        // 避免「白底白卡看不出边界」和刺眼的纯白大块。
        bgElev = seedContainer;
        surface = seedContainer;
        card = mixColor(seedSurface, seedContainer, 0.75f);
        accent = seedAccent;
        accentText = day ? mixColor(seedAccent, 0xFF000000, 0.28f) : seedAccent;
        text = day ? 0xFF191C22 : 0xFFF2F4FA;
        textDim = day ? 0xFF525866 : 0xFFCAD0DF;
        textMute = day ? 0xFF747B8A : 0xFF8B93A7;
        line = day ? 0x26464D5E : 0x2E626C84;
        // 莫奈取色彻底脱离液态玻璃折射，采用 Android 原生 Material You 纯净雾面容器（无边缘弯曲/高光）
        glass = false;
        glassFrost = 0f;
        glassFog = 0f;
        glassBlur = 0f;
        glassRefract = false;
        glassSpecular = false;
        glassRim = false;
        glassTint = (day ? 0xE6 << 24 : 0xE6 << 24) | (seedContainer & 0x00FFFFFF);
    }

    private static int mixColor(int a, int b, float t) {
        float k = Math.max(0f, Math.min(1f, t));
        int r = Math.round(Color.red(a) * (1f - k) + Color.red(b) * k);
        int g = Math.round(Color.green(a) * (1f - k) + Color.green(b) * k);
        int bl = Math.round(Color.blue(a) * (1f - k) + Color.blue(b) * k);
        return Color.rgb(r, g, bl);
    }

    static String validPreset(String p) {
        if (PRESET_FROST.equals(p) || PRESET_MONET.equals(p) || PRESET_CINEMA.equals(p)) return p;
        return PRESET_LIQUID;
    }

    static String labelOf(String p) {
        if (PRESET_FROST.equals(p)) return "磨砂玻璃";
        if (PRESET_MONET.equals(p)) return "莫奈取色";
        if (PRESET_CINEMA.equals(p)) return "影院暗室";
        return "液态玻璃";
    }

    static String preset(Context ctx) {
        return validPreset(ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_PRESET, PRESET_LIQUID));
    }

    static void setPreset(Context ctx, String preset) {
        String clean = validPreset(preset);
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_PRESET, clean).apply();
        select(current != null && current.day, clean, ctx);
    }

    private static Theme current;
    private static long revision;
    private static Context appCtx;

    static long revision() { return revision; }
    static Theme get() { return current == null ? select(false) : current; }
    static Theme load(Context context) {
        if (context != null) appCtx = context.getApplicationContext();
        return select(UiStyle.isLumenDay(context), preset(context), context);
    }

    static Theme select(boolean day) {
        String p = current != null ? current.preset : (appCtx != null ? preset(appCtx) : PRESET_LIQUID);
        return select(day, p, appCtx);
    }

    static Theme select(boolean day, String preset, Context ctx) {
        if (ctx != null) appCtx = ctx.getApplicationContext();
        String p = validPreset(preset);
        if (current != null && current.day == day && p.equals(current.preset)) return current;
        Theme t = new Theme(day, p, ctx != null ? ctx : appCtx);
        Ui.BG = t.bg;
        Ui.BG_ELEV = t.bgElev;
        Ui.CARD = t.card;
        Ui.TEXT = t.text;
        Ui.TEXT_DIM = t.textDim;
        Ui.TEXT_MUTE = t.textMute;
        Ui.ACCENT = t.accent;
        Ui.LINE = t.line;
        current = t;
        revision++;
        return t;
    }
}
