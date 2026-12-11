package com.yamada.embypocket;

import android.content.Context;
import android.content.res.Configuration;

/** 手机 / 平板共用的版式开关：平板上限制内容宽度、增加列数。 */
final class LayoutConfig {
    private LayoutConfig() {}

    static boolean isTablet(Context c) {
        if (c == null) return false;
        Configuration cfg = c.getResources().getConfiguration();
        return cfg.smallestScreenWidthDp >= 600;
    }

    /**
     * Android TV / 电视盒子：遥控器操作，离得远，字号和留白都要放大，
     * 「立体堆叠」这类靠触摸手势的版式在电视上没有意义。
     * 有些盒子把 uiMode 报成 normal，所以再看一眼「宽屏 + 没有触摸屏」。
     */
    static boolean isTv(Context c) {
        if (c == null) return false;
        Configuration cfg = c.getResources().getConfiguration();
        if ((cfg.uiMode & Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_TELEVISION) return true;
        boolean touch = c.getPackageManager().hasSystemFeature(android.content.pm.PackageManager.FEATURE_TOUCHSCREEN);
        return !touch && cfg.orientation == Configuration.ORIENTATION_LANDSCAPE
                && cfg.screenWidthDp >= 960;
    }

    /**
     * 电视上的主视觉高度（dp）。手机版 hero 能占八成屏高，电视上那样会把第一行内容
     * 顶到底部导航底下——遥控器用户一进来就该看见一整行，而不是半行。
     * 按面板高度取比例，再夹在合理区间，任何分辨率都留得下一行卡片。
     */
    static int tvHeroHeightDp(Context c) {
        if (c == null) return 216;
        android.util.DisplayMetrics dm = c.getResources().getDisplayMetrics();
        float screenDp = dm.heightPixels / Math.max(1f, dm.density);
        // 1080p 电视实测：hero 200dp(400px) + 栏目标题区 90px + 卡片 310px = 800px，
        // 落在底部导航（y≈820）上方，卡片标题不会被压；hero 正文 395px 也刚好放得下。
        return Math.round(Math.max(240f, Math.min(420f, screenDp * 0.48f)));
    }

    /** 内容最大宽度（px）；手机上不限制。 */
    static int contentMaxWidth(Context c) {
        return isTablet(c) ? Ui.dp(c, 820) : Integer.MAX_VALUE;
    }

    /** 把内容居中：返回左右应额外增加的留白。 */
    static int sideInset(Context c, int width) {
        int max = contentMaxWidth(c);
        if (max == Integer.MAX_VALUE || width <= max) return 0;
        return (width - max) / 2;
    }

    /** 网格列数：按可用宽度算，手机 3~4 列，平板自动铺开。 */
    static int gridColumns(Context c, int availableWidth, int minCellDp, int fallback) {
        if (availableWidth <= 0) return fallback;
        int cell = Math.max(1, Ui.dp(c, minCellDp));
        int count = Math.max(2, availableWidth / cell);
        return Math.max(fallback, Math.min(8, count));
    }
}
