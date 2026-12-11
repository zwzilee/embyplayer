package com.yamada.embypocket;

import android.app.Activity;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.WindowInsets;
import android.widget.FrameLayout;

/**
 * 秘密基地独立页面：同步主界面的全面屏安全区、壁纸/遮罩与液态玻璃取样背景。
 */
public class VaultActivity extends Activity {

    private ServersPage page;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (!Vault.unlocked()) {
            finish();
            return;
        }
        Theme.load(this);
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | Ui.systemBarIconFlags(this);
        getWindow().getDecorView().setSystemUiVisibility(flags);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Ui.BG);

        WallpaperView wallpaper = new WallpaperView(this);
        root.addView(wallpaper, new FrameLayout.LayoutParams(-1, -1));
        wallpaper.sync();

        View scrim = new View(this);
        scrim.setBackgroundColor(WallContrast.scrim());
        scrim.setClickable(false);
        scrim.setFocusable(false);
        root.addView(scrim, new FrameLayout.LayoutParams(-1, -1));

        page = new ServersPage(this, PocketApp.store(), new ServersPage.Done() {
            @Override public void onChanged() { }

            @Override public void onOpen(String serverId) {
                Vault.reveal(serverId);
                MainActivity.pendingOpenServer = serverId;
                try {
                    PocketApp.store().mergeSettings(
                            new org.json.JSONObject().put("last_server_id", serverId));
                } catch (Throwable ignored) { }
                startActivity(new android.content.Intent(VaultActivity.this, MainActivity.class)
                        .putExtra(MainActivity.EXTRA_OPEN_SERVER, serverId)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP
                                | android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP));
                finish();
            }
        }, true, () -> wallpaper);

        root.addView(page, new FrameLayout.LayoutParams(-1, -1));
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int top, bottom;
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets cut = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                top = cut.top;
                bottom = cut.bottom;
            } else {
                top = insets.getSystemWindowInsetTop();
                bottom = insets.getSystemWindowInsetBottom();
            }
            page.setPadding(0, top, 0, bottom + Ui.dp(this, 16));
            return insets;
        });
        setContentView(root);
        root.requestApplyInsets();
    }

    @Override protected void onPause() {
        Vault.lock();
        super.onPause();
    }
}
