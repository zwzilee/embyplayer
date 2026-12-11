package com.yamada.embypocket;

import android.app.Activity;
import android.content.Context;
import android.net.Uri;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

/**
 * 用户导入的字体：复制到 App 私有目录后按路径加载。
 *
 * 只存一份（custom.ttf / custom.otf），换字体就覆盖，删掉就回到系统默认。
 * 字体文件不参与备份：体积大，而且换设备时路径也没意义。
 */
final class FontStore {
    private FontStore() {}

    private static final String PREFS = "player_prefs";
    private static final String K_PATH = "custom_font_path";
    private static final String K_NAME = "custom_font_name";

    static File dir(Context c) {
        File d = new File(c.getFilesDir(), "fonts");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    /** 已导入字体的本地路径；没导入时返回空串。 */
    static String path(Context c) {
        if (c == null) return "";
        String p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(K_PATH, "");
        if (p == null || p.isEmpty()) return "";
        return new File(p).isFile() ? p : "";
    }

    /** 字体显示名（导入时的文件名，去掉扩展名）。 */
    static String name(Context c) {
        if (c == null) return "";
        if (path(c).isEmpty()) return "";
        String n = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(K_NAME, "");
        return n == null || n.isEmpty() ? "自定义字体" : n;
    }

    /**
     * 把用户选的字体复制进来。
     * @return 成功返回字体名，失败抛异常让调用方提示。
     */
    static String importFrom(Activity activity, Uri uri) throws Exception {
        if (activity == null || uri == null) throw new IllegalArgumentException("没有选择文件");
        String display = displayName(activity, uri);
        String ext = display.toLowerCase(java.util.Locale.US).endsWith(".otf") ? ".otf" : ".ttf";
        File target = new File(dir(activity), "custom" + ext);
        File tmp = new File(dir(activity), "custom.tmp");
        try (InputStream in = activity.getContentResolver().openInputStream(uri);
             FileOutputStream out = new FileOutputStream(tmp)) {
            if (in == null) throw new IllegalArgumentException("无法读取这个文件");
            byte[] buf = new byte[64 * 1024];
            int n;
            long total = 0;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                total += n;
                if (total > 40L * 1024 * 1024) throw new IllegalArgumentException("字体文件超过 40MB");
            }
            out.flush();
        }
        // 换扩展名时把另一份删掉，保证只有一份自定义字体
        File other = new File(dir(activity), "custom" + (".otf".equals(ext) ? ".ttf" : ".otf"));
        //noinspection ResultOfMethodCallIgnored
        if (other.exists()) other.delete();
        //noinspection ResultOfMethodCallIgnored
        if (target.exists()) target.delete();
        if (!tmp.renameTo(target)) throw new IllegalStateException("保存字体失败");
        String pretty = display;
        int dot = pretty.lastIndexOf('.');
        if (dot > 0) pretty = pretty.substring(0, dot);
        activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(K_PATH, target.getAbsolutePath())
                .putString(K_NAME, pretty)
                .apply();
        UiStyle.forgetFonts();
        return pretty;
    }

    static void clear(Context c) {
        if (c == null) return;
        File d = dir(c);
        File[] files = d.listFiles();
        if (files != null) for (File f : files) {
            //noinspection ResultOfMethodCallIgnored
            f.delete();
        }
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .remove(K_PATH).remove(K_NAME).apply();
        UiStyle.forgetFonts();
    }

    private static String displayName(Context c, Uri uri) {
        String fallback = "custom.ttf";
        try (android.database.Cursor cur = c.getContentResolver().query(uri, null, null, null, null)) {
            if (cur != null && cur.moveToFirst()) {
                int idx = cur.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) {
                    String name = cur.getString(idx);
                    if (name != null && !name.isEmpty()) return name;
                }
            }
        } catch (Throwable ignored) {}
        String last = uri.getLastPathSegment();
        return last == null || last.isEmpty() ? fallback : last;
    }
}
