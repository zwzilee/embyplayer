package com.yamada.embypocket;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.RippleDrawable;
import android.net.VpnService;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;


import com.grack.nanojson.JsonObject;
import com.grack.nanojson.JsonParser;
import com.yamada.embypocket.vpn.VpnCore;
import com.yamada.embypocket.vpn.VpnPrefs;
import com.yamada.embypocket.vpn.VpnServiceTv;

import java.util.ArrayList;
import java.util.List;

/**
 * Full-screen tunnel settings, reachable from the settings list and from a
 * dedicated entry on the home shell. Everything is focusable so a remote-only
 * device can drive it with the d-pad.
 */
public class VpnActivity extends Activity {

    private static final int REQ_VPN = 0x7a01;
    private static final int REQ_DOC = 0x7a02;

    private final List<Glass.Panel> panels = new ArrayList<>();
    private FrameLayout host;
    private ScrollView scroll;
    private TextView stateView;
    private TextView subView;
    private Switch toggle;
    private TextView exitHint;
    private String exitInfo;
    private BroadcastReceiver receiver;

    private int dp(float v) { return Ui.dp(this, v); }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        UiStyle.observe(this);
        VpnCore.ensureDefaultConfig(this);
        host = new FrameLayout(this);
        setContentView(host);
        build();
        Tv.install(this);
        getWindow().getDecorView().post(() -> {
            Tv.install(this);
            Tv.focusFirst(scroll);
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                refreshState();
            }
        };
        IntentFilter f = new IntentFilter(VpnServiceTv.ACTION_STATE);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, f, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(receiver, f);
        refreshState();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (receiver != null) {
            try { unregisterReceiver(receiver); } catch (Throwable ignored) {}
            receiver = null;
        }
    }

    /* -- view construction ---------------------------------------------- */

    private TextView text(String value, float size, int color, boolean title) {
        TextView v = new TextView(this);
        v.setText(value);
        v.setTextColor(color);
        v.setTextSize(size * Math.max(.8f, Math.min(1.35f, Theme.get().style.fontScale)));
        v.setTypeface(UiStyle.typeface(this, title));
        v.setIncludeFontPadding(false);
        return v;
    }

    private Glass.Panel panel() {
        Glass.Panel p = new Glass.Panel(this);
        p.setSurfaceRadius(18);
        p.applyTheme(Theme.get());
        p.setBackground(Ui.round(Color.TRANSPARENT, dp(18)));
        p.setClipToOutline(true);
        panels.add(p);
        return p;
    }

    private void build() {
        for (Glass.Panel p : panels) p.setBackdrop(null);
        host.removeAllViews();
        panels.clear();
        host.setBackgroundColor(Ui.pageSurface());

        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int pad = Math.max(dp(24), Ui.pagePad(this));
        content.setPadding(pad, dp(22), pad, dp(30));

        content.addView(header(), new LinearLayout.LayoutParams(-1, -2));

        // Two columns on a TV (>= 840dp wide), one column on a phone. On a 1080p
        // television the single-column list leaves half the screen empty, so the
        // tunnel card and the subscription card sit left while the tuning and
        // diagnostics cards sit right.
        int widthDp = Math.round(getResources().getDisplayMetrics().widthPixels
                / getResources().getDisplayMetrics().density);
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);

        buildHero(left);
        buildSubscription(left);
        buildExit(left);
        buildTuning(right);
        buildDiagnostics(right);

        if (widthDp >= 840) {
            LinearLayout cols = new LinearLayout(this);
            cols.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams la = new LinearLayout.LayoutParams(0, -2, 1f);
            la.rightMargin = dp(7);
            LinearLayout.LayoutParams lb = new LinearLayout.LayoutParams(0, -2, 1f);
            lb.leftMargin = dp(7);
            cols.addView(left, la);
            cols.addView(right, lb);
            content.addView(cols, new LinearLayout.LayoutParams(-1, -2));
        } else {
            content.addView(left, new LinearLayout.LayoutParams(-1, -2));
            content.addView(right, new LinearLayout.LayoutParams(-1, -2));
        }

        scroll.addView(content, new ScrollView.LayoutParams(-1, -2));
        host.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
    }

    private View header() {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(56));
        lp.bottomMargin = dp(18);

        TextView back = text("‹  返回", 15, Ui.TEXT_DIM, false);
        back.setFocusable(true);
        back.setPadding(dp(10), dp(8), dp(14), dp(8));
        back.setOnClickListener(v -> finish());
        row.addView(back, new LinearLayout.LayoutParams(-2, dp(44)));

        TextView title = text("网络加速", 24, Ui.TEXT, true);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, -2, 1f);
        tp.leftMargin = dp(12);
        row.addView(title, tp);
        return row;
    }

    /** On/off card with the live state line under the switch. */
    private void buildHero(LinearLayout parent) {
        Glass.Panel p = panel();
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(20), dp(18), dp(20), dp(18));

        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView label = text("内置隧道", 17, Ui.TEXT, true);
        top.addView(label, new LinearLayout.LayoutParams(0, -2, 1f));

        toggle = new Switch(this);
        toggle.setShowText(false);
        toggle.setSplitTrack(false);
        toggle.setFocusable(true);
        toggle.setContentDescription("内置隧道开关");
        toggle.setThumbTintList(ColorStateList.valueOf(Ui.TEXT));
        toggle.setTrackTintList(new ColorStateList(
                new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}},
                new int[]{Ui.alpha(Ui.ACCENT, .8f), Ui.alpha(Ui.TEXT, .2f)}));
        toggle.setOnCheckedChangeListener((b, on) -> {
            if (b.isPressed() || on != VpnServiceTv.isRunning()) onToggle(on);
        });
        top.addView(toggle, new LinearLayout.LayoutParams(dp(56), dp(48)));
        body.addView(top, new LinearLayout.LayoutParams(-1, -2));

        stateView = text(stateText(), 13, Ui.TEXT_DIM, false);
        stateView.setLineSpacing(dp(2), 1f);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(-1, -2);
        sp.topMargin = dp(8);
        body.addView(stateView, sp);

        p.addView(body, new FrameLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(14);
        parent.addView(p, lp);
    }

    private void buildSubscription(LinearLayout parent) {
        Glass.Panel p = panel();
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);

        LinearLayout row = row(body, "订阅地址", subSummary(), () -> askSubscription());
        row.setContentDescription("订阅地址");
        divider(body);
        row(body, "立即更新", "从订阅地址拉取节点配置", this::pullSubscription);
        divider(body);
        subView = null;

        p.addView(body, new FrameLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(14);
        parent.addView(p, lp);
    }

    /** Live check: asks ip-api.com through the tunnel's own SOCKS port. */
    private void buildExit(LinearLayout parent) {
        Glass.Panel p = panel();
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        LinearLayout r = row(body, "出口检测", exitSummary(), this::testExit);
        exitHint = r.getChildCount() > 1 ? (TextView) r.getChildAt(1) : null;

        p.addView(body, new FrameLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(14);
        parent.addView(p, lp);
    }

    private String exitSummary() {
        if (!VpnServiceTv.isRunning()) return "隧道未运行 · 打开后可测出口 IP";
        if (exitInfo != null && !exitInfo.isEmpty()) return exitInfo;
        return "点这里测一次出口 IP";
    }

    private void testExit() {
        if (!VpnServiceTv.isRunning()) {
            Toast.makeText(this, "先打开内置隧道", Toast.LENGTH_SHORT).show();
            return;
        }
        final int port = VpnPrefs.socksPort(this);
        if (exitHint != null) exitHint.setText("正在连接 ip-api.com …");
        new Thread(() -> {
            String out;
            try {
                java.net.Proxy proxy = new java.net.Proxy(java.net.Proxy.Type.SOCKS,
                        new java.net.InetSocketAddress("127.0.0.1", port));
                java.net.HttpURLConnection c = (java.net.HttpURLConnection) new java.net.URL(
                        "http://ip-api.com/json/?fields=query,country,city,isp&lang=zh-CN")
                        .openConnection(proxy);
                c.setConnectTimeout(8000);
                c.setReadTimeout(8000);
                String payload;
                try (java.io.InputStream in = c.getInputStream()) {
                    java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                    byte[] buf = new byte[4096];
                    int n;
                    while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
                    payload = new String(bo.toByteArray(), "UTF-8");
                }
                JsonObject o = JsonParser.object().from(payload);
                String q = o.getString("query", "?");
                String city = o.getString("city", "");
                String country = o.getString("country", "");
                String isp = o.getString("isp", "");
                out = "出口 " + q
                        + (city.isEmpty() ? "" : " · " + city)
                        + (country.isEmpty() ? "" : "，" + country)
                        + (isp.isEmpty() ? "" : " · " + isp);
            } catch (Throwable t) {
                out = "测试失败：" + (t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage());
            }
            final String res = out;
            runOnUiThread(() -> {
                exitInfo = res;
                if (exitHint != null) exitHint.setText(res);
            });
        }, "vpn-exit").start();
    }

    private void buildTuning(LinearLayout parent) {
        Glass.Panel p = panel();
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);

        row(body, "分流模式", modeLabel(), this::pickMode);
        divider(body);
        row(body, "本地端口", "SOCKS5 / HTTP 混合端口 " + VpnPrefs.socksPort(this), this::editPort);
        divider(body);
        row(body, "启动时自动连接", VpnPrefs.autoOnLaunch(this) ? "开 · 打开应用就连隧道" : "关",
                this::toggleAutoLaunch);
        divider(body);
        row(body, "开机自启", VpnPrefs.autoStart(this) ? "开" : "关", this::toggleAutoStart);
        divider(body);
        row(body, "本机绕行", VpnPrefs.bypassSelf(this) ? "开 · 播放器自身不走隧道" : "关",
                this::toggleBypass);

        p.addView(body, new FrameLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(14);
        parent.addView(p, lp);
    }

    private void buildDiagnostics(LinearLayout parent) {
        Glass.Panel p = panel();
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(20), dp(16), dp(20), dp(16));

        TextView head = text("诊断", 15, Ui.TEXT, true);
        body.addView(head, new LinearLayout.LayoutParams(-1, -2));

        String bin = VpnCore.hasBinaries(this) ? "内核就位" : "缺少内核（libmihomo.so / libtun2socks.so）";
        TextView info = text(bin + "\n配置：" + VpnPrefs.configFile(this).getAbsolutePath(),
                12, Ui.TEXT_DIM, false);
        info.setLineSpacing(dp(3), 1f);
        LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(-1, -2);
        ip.topMargin = dp(8);
        body.addView(info, ip);

        String tail = VpnCore.tail(this, 8).trim();
        if (!tail.isEmpty()) {
            TextView log = text(tail, 11, Ui.TEXT_MUTE, false);
            log.setLineSpacing(dp(2), 1f);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.topMargin = dp(10);
            body.addView(log, lp);
        }

        p.addView(body, new FrameLayout.LayoutParams(-1, -2));
        parent.addView(p, new LinearLayout.LayoutParams(-1, -2));
    }

    /* -- row helpers ----------------------------------------------------- */

    private interface Action { void run(); }

    private LinearLayout row(LinearLayout parent, String title, String description, Action action) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.VERTICAL);
        r.setPadding(dp(18), dp(13), dp(18), dp(13));
        r.setMinimumHeight(dp(64));

        // Title on its own line with a chevron on the right: a d-pad user needs
        // to see at a glance which rows open something.
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView label = text(title, 16, Ui.TEXT, false);
        top.addView(label, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView chevron = text("›", 20, Ui.alpha(Ui.TEXT, .32f), false);
        top.addView(chevron, new LinearLayout.LayoutParams(-2, -2));
        r.addView(top, new LinearLayout.LayoutParams(-1, -2));

        if (!TextUtils.isEmpty(description)) {
            TextView hint = text(description, 12, Ui.TEXT_DIM, false);
            hint.setLineSpacing(dp(2), 1f);
            LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(-1, -2);
            hp.topMargin = dp(4);
            r.addView(hint, hp);
        }
        r.setBackground(new RippleDrawable(ColorStateList.valueOf(Ui.alpha(Ui.TEXT, .08f)),
                Ui.round(Color.TRANSPARENT, 0), Ui.round(Color.WHITE, 0)));
        r.setFocusable(true);
        r.setContentDescription(title);
        r.setOnClickListener(v -> {
            if (VpnServiceTv.isRunning() && (action == null)) return;
            action.run();
        });
        parent.addView(r, new LinearLayout.LayoutParams(-1, -2));
        return r;
    }

    private void divider(LinearLayout parent) {
        View line = new View(this);
        line.setBackgroundColor(Ui.alpha(Ui.TEXT, .09f));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(1));
        lp.leftMargin = lp.rightMargin = dp(18);
        parent.addView(line, lp);
    }

    /* -- state ----------------------------------------------------------- */

    private String stateText() {
        if (VpnServiceTv.isRunning()) {
            return "运行中 · 全流量经 " + VpnPrefs.socksPort(this) + " 端口转发";
        }
        String e = VpnServiceTv.lastError();
        if (e != null && !e.isEmpty()) return "启动失败：" + e;
        return VpnPrefs.subscription(this).isEmpty()
                ? "未运行 · 内置台湾节点已就绪，可直接打开"
                : "未运行";
    }

    private String subSummary() {
        String s = VpnPrefs.subscription(this);
        if (s.isEmpty()) return "未设置 · 使用内置台湾节点（3 条，自动选最快）";
        long at = VpnPrefs.lastUpdate(this);
        String when = at <= 0 ? "从未更新"
                : android.text.format.DateFormat.format("MM-dd HH:mm", at).toString();
        return s.length() > 46 ? s.substring(0, 46) + "…" : s + "\n上次更新：" + when;
    }

    private String modeLabel() {
        String m = VpnPrefs.mode(this);
        if ("global".equals(m)) return "全局 · 所有流量走节点";
        if ("direct".equals(m)) return "直连 · 只做端口转发";
        return "规则 · 按订阅规则分流";
    }

    private void refreshState() {
        if (toggle != null) {
            boolean on = VpnServiceTv.isRunning();
            if (toggle.isChecked() != on) toggle.setChecked(on);
        }
        if (stateView != null) stateView.setText(stateText());
        if (isFinishing()) return;
    }

    /* -- actions --------------------------------------------------------- */

    private void onToggle(boolean on) {
        if (on) {
            Intent prep = VpnService.prepare(this);
            if (prep != null) {
                try {
                    startActivityForResult(prep, REQ_VPN);
                } catch (Throwable t) {
                    Toast.makeText(this, "无法请求 VPN 授权", Toast.LENGTH_SHORT).show();
                    refreshState();
                }
            } else {
                VpnServiceTv.start(this);
                scroll.postDelayed(this::refreshState, 600);
            }
        } else {
            VpnServiceTv.stop(this);
            scroll.postDelayed(this::refreshState, 400);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_VPN) {
            if (resultCode == RESULT_OK) {
                VpnServiceTv.start(this);
                scroll.postDelayed(this::refreshState, 800);
            } else {
                Toast.makeText(this, "没有拿到 VPN 授权", Toast.LENGTH_SHORT).show();
                refreshState();
            }
        }
    }

    private void askSubscription() {
        EditText input = new EditText(this);
        input.setText(VpnPrefs.subscription(this));
        input.setSingleLine(false);
        input.setMaxLines(3);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        input.setHint("https://example.com/sub?token=…");
        input.setTextSize(13);
        input.setPadding(dp(14), dp(12), dp(14), dp(12));
        input.setBackground(Ui.roundStroke(Ui.BG_ELEV, dp(14), 1, Ui.alpha(Ui.TEXT, 0.10f)));

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(12), dp(20), dp(4));
        TextView tip = text("Clash / Mihomo 订阅链接，导入后会替换本地配置", 11, Ui.TEXT_DIM, false);
        tip.setPadding(0, 0, 0, dp(10));
        box.addView(tip);
        box.addView(input, new LinearLayout.LayoutParams(-1, dp(92)));

        new AlertDialog.Builder(this, Ui.alertTheme(this))
                .setTitle("订阅地址")
                .setView(box)
                .setPositiveButton("保存", (d, w) -> {
                    VpnPrefs.subscription(this, input.getText().toString());
                    build();
                    Tv.install(this);
                })
                .setNeutralButton("清空", (d, w) -> {
                    VpnPrefs.subscription(this, "");
                    build();
                    Tv.install(this);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void pullSubscription() {
        final String url = VpnPrefs.subscription(this);
        if (url.isEmpty()) {
            Toast.makeText(this, "先填订阅地址", Toast.LENGTH_SHORT).show();
            return;
        }
        Toast.makeText(this, "正在拉取订阅…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            String err = null;
            try {
                VpnCore.fetchSubscription(this, url);
            } catch (Throwable t) {
                err = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
            }
            final String message = err;
            runOnUiThread(() -> {
                Toast.makeText(this, message == null ? "订阅已更新" : "更新失败：" + message,
                        Toast.LENGTH_LONG).show();
                build();
                Tv.install(this);
            });
        }, "vpn-sub").start();
    }

    private void pickMode() {
        final String[] items = {"规则 · 按订阅规则分流", "全局 · 所有流量走节点", "直连 · 只做端口转发"};
        final String[] keys = {"rule", "global", "direct"};
        int checked = 0;
        for (int i = 0; i < keys.length; i++) if (keys[i].equals(VpnPrefs.mode(this))) checked = i;
        new AlertDialog.Builder(this, Ui.alertTheme(this))
                .setTitle("分流模式")
                .setSingleChoiceItems(items, checked, (d, which) -> {
                    VpnPrefs.mode(this, keys[which]);
                    if (VpnServiceTv.isRunning()) VpnCore.setMode(VpnPrefs.apiPort(this), keys[which]);
                    d.dismiss();
                    build();
                    Tv.install(this);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void editPort() {
        EditText input = new EditText(this);
        input.setText(String.valueOf(VpnPrefs.socksPort(this)));
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setTextSize(14);
        input.setPadding(dp(14), dp(12), dp(14), dp(12));
        input.setBackground(Ui.roundStroke(Ui.BG_ELEV, dp(14), 1, Ui.alpha(Ui.TEXT, 0.10f)));

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(12), dp(20), dp(4));
        box.addView(text("改完需要重启隧道才生效", 11, Ui.TEXT_DIM, false));
        box.addView(input, new LinearLayout.LayoutParams(-1, dp(52)));

        new AlertDialog.Builder(this, Ui.alertTheme(this))
                .setTitle("本地端口")
                .setView(box)
                .setPositiveButton("保存", (d, w) -> {
                    try {
                        int port = Integer.parseInt(input.getText().toString().trim());
                        VpnPrefs.socksPort(this, port);
                    } catch (Throwable ignored) {}
                    build();
                    Tv.install(this);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void toggleAutoLaunch() {
        VpnPrefs.autoOnLaunch(this, !VpnPrefs.autoOnLaunch(this));
        com.yamada.embypocket.vpn.VpnAuto.forget();
        build();
        Tv.install(this);
    }

    private void toggleAutoStart() {
        VpnPrefs.autoStart(this, !VpnPrefs.autoStart(this));
        build();
        Tv.install(this);
    }

    private void toggleBypass() {
        VpnPrefs.bypassSelf(this, !VpnPrefs.bypassSelf(this));
        build();
        Tv.install(this);
    }

    @Override
    public void onBackPressed() {
        super.onBackPressed();
    }
}
