package com.yamada.embypocket;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * Native shell: four-tab chrome around a FrameLayout page stack.
 *
 * This replaces the WebView host. Pages are plain Views added/removed by
 * {@link #show(String)}; there is no fragment manager and no androidx, so the
 * tab switch is a straight removeAllViews + addView. Only the home tab keeps
 * its state (the carousel would otherwise restart on every switch), the rest
 * rebuild on entry - they are cheap and always want fresh data.
 */
public class MainActivity extends android.app.Activity
        implements HomePage.Host, ServersPage.ViewGroupHost, WatchPage.Host {

    static final String TAB_HOME    = "home";
    static final String TAB_FAV     = "fav";
    static final String TAB_SERVERS = "servers";
    static final String TAB_SETTINGS = "settings";

    private Store store;

    private FrameLayout pageHost;
    private LinearLayout tabBar;
    private Glass.Panel glassBar;
    private ServerSwitcher serverSwitcher;
    private Glass.Panel searchButton;
    private ImageView searchIcon;
    private boolean searchBackdropBound;
    private boolean navCollapsed, navAnimating, snapSelectionOnLayout;
    private float navPhase = 1f;
    private NavChromeGeometry navGeometry;
    private ValueAnimator navTransition;
    private SearchPanel searchPanel;
    private int searchImeBottomPx, searchNavInsetPx;
    private ServerConnections connections;
    private ServerLinesPage linesPage;
    private ServersPage serversPage;
    private long lastProbeAt;
    private HomePage home;
    private WatchPage watch;
    private SettingsPage settingsPage;
    private WallpaperView wallpaper;
    private View wallScrim;
    private FrameLayout bgLayer;
    private int topInsetPx = 0;
    private int navInsetPx = 0;
    private TvNavRail tvRail;
    private int tvRailWidthPx;
    private int leftInsetPx, rightInsetPx, navOccupiedBottom, navAllowedCount;
    private String current = TAB_HOME;

    private final List<View> tabButtons = new ArrayList<>();
    private final List<TextView> tabLabels = new ArrayList<>();
    private final List<ImageView> tabIcons = new ArrayList<>();
    private final List<LucideNavGlyph> defaultIcons = new ArrayList<>();
    private final String[] iconCache = { null, null, null, null };
    private final boolean[] rasterIcons = new boolean[4];
    private String appliedOrder = "";

    private FrameLayout shellRef;
    private final SettingsPage.Host settingsHost = day -> {
        UiStyle.setLumenDay(this, day);
        home = null; // Inactive while settings is visible; rebuild in the new palette on entry.
        refreshAppearance(false);
    };

    private static final String[] TAB_IDS = { TAB_HOME, TAB_FAV, TAB_SERVERS, TAB_SETTINGS };
    private static final String[] TAB_NAMES = { "首页", "观看", "服务器", "设置" };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        store = PocketApp.store();
        connections=new ServerConnections(store,(id,state)->onServerConnectionChanged(id,state));
        // Load the theme before any view is built: Ui colours are read at draw
        // time, so the very first frame already uses the user's palette.
        Theme.load(this);
        String tab = savedInstanceState == null ? TAB_HOME : savedInstanceState.getString("studio.tab", TAB_HOME);
        navCollapsed = TAB_HOME.equals(tab) && savedInstanceState != null
                && savedInstanceState.getBoolean("studio.navCollapsed");
        navPhase = navCollapsed ? 0f : 1f;
        setContentView(buildShell());

        applyInsets();
        show(validTab(tab) ? tab : TAB_HOME);
        applyOpenServer(getIntent());
        if (savedInstanceState == null) handleTraktIntent(getIntent());
        connections.startAll();DanmakuSources.probeAll(this,() -> {if(settingsPage!=null)settingsPage.refreshSources();});
        getWindow().getDecorView().post(this::restoreFocus);
    }

    /** Sent by the vault page: switch to that server and land on the home tab. */
    static final String EXTRA_OPEN_SERVER = "open_server";

    /** Set by the vault page before it returns; picked up even if the intent extra is lost. */
    static String pendingOpenServer = null;

    private void applyOpenServer(Intent intent) {
        if (intent == null) return;
        String id = intent.getStringExtra(EXTRA_OPEN_SERVER);
        if (id == null || id.isEmpty()) return;
        intent.removeExtra(EXTRA_OPEN_SERVER);
        switchServerInPlace(id);
        if (!TAB_HOME.equals(current)) show(TAB_HOME);
        else if (home != null) { home.setActive(true); home.reload(); }
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleTraktIntent(intent);
        applyOpenServer(intent);
    }

    private void handleTraktIntent(Intent intent) {
        if (intent == null || !Intent.ACTION_VIEW.equals(intent.getAction())) return;
        Uri uri = intent.getData();
        if (uri == null || !"bp-player".equals(uri.getScheme())
                || !"trakt".equals(uri.getEncodedAuthority())
                || !"/callback".equals(uri.getEncodedPath()) || uri.getEncodedFragment() != null) return;
        // Do not retain the authorization response as the Activity's current intent.
        setIntent(new Intent(Intent.ACTION_MAIN));
        if (uri.getEncodedQuery() != null && !uri.getEncodedQuery().isEmpty()) {
            TraktSync.get(this).handleBrowserCallback(uri);
        }
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("studio.tab", current);
        out.putBoolean("studio.navCollapsed", navCollapsed);
    }

    private boolean firstResume=true;
    @Override protected void onPause() {
        if (home != null) home.pauseHero();
        super.onPause();
    }

    @Override protected void onResume() {
        super.onResume();
        if (pendingOpenServer != null) {
            String id = pendingOpenServer;
            pendingOpenServer = null;
            switchServerInPlace(id);
            if (!TAB_HOME.equals(current)) show(TAB_HOME);
        }
        if (home != null && TAB_HOME.equals(current)) home.resumeHero();
        KeepAliveJobs.restore(this);
        if(firstResume) {firstResume=false;return;}
        long now=System.currentTimeMillis();
        // Background re-auth only for accounts that are not already known-good; a healthy
        // token is not worth another login (the server would send a fresh login alert).
        if(now-lastProbeAt>60000L){lastProbeAt=now;connections.refreshStale();DanmakuSources.probeAll(this,() -> {if(settingsPage!=null)settingsPage.refreshSources();});}
        store.load();
        if(serverSwitcher!=null){if(TAB_HOME.equals(current))serverSwitcher.refresh();serverSwitcher.refreshIcons();}
        if(TAB_SERVERS.equals(current)&&serversPage!=null){serversPage.refreshConnections();serversPage.refreshIcons();}
        // Player queues its final Stopped in onPause before this Activity resumes.
        // Only read server records after that queued HTTP attempt has completed.
        PlaybackReport.runAfterPending(() -> runOnUiThread(() -> {
            if(isFinishing()||isDestroyed()) return;
            if(TAB_HOME.equals(current)&&home!=null) home.reload();
            else if(TAB_FAV.equals(current)&&watch!=null) watch.reload();
        }));
    }

    /** File picker results for backup export / restore. */
    @Override protected void onActivityResult(int requestCode, int resultCode, android.content.Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        if (requestCode == SettingsPage.REQ_BACKUP_SAVE || requestCode == SettingsPage.REQ_BACKUP_OPEN) {
            if (settingsPage != null) settingsPage.onBackupPicked(requestCode, data.getData());
        } else if (requestCode == SettingsPage.REQ_FOREIGN_SAVE
                || requestCode == SettingsPage.REQ_FOREIGN_OPEN) {
            if (settingsPage != null) settingsPage.onForeignPicked(requestCode, data.getData());
        } else if (requestCode == SettingsPage.REQ_FONT) {
            if (settingsPage != null) settingsPage.onFontPicked(data.getData());
        }
    }

    @Override protected void onDestroy() {
        cancelNavTransition();
        closeSearch();
        for (ImageView icon : tabIcons) NavIconMotion.stop(icon);
        if(searchButton!=null){searchButton.setBackdrop(null);searchButton=null;}
        if (serverSwitcher != null) {serverSwitcher.dispose();serverSwitcher=null;}
        if (connections != null) connections.close();
        GlassButton.release(this);
        if(home!=null)home.setActive(false);
        if(watch!=null)watch.release();
        if(linesPage!=null)linesPage.release();
        if(settingsPage!=null)settingsPage.release();
        if(serversPage!=null)serversPage.release();
        super.onDestroy();
    }

    // ------------------------------------------------------------ layout

    private View buildShell() {
        FrameLayout shell = new FrameLayout(this);
        shellRef = shell;
        shell.setBackgroundColor(Ui.BG);
        shell.setClipChildren(false);

        // bgLayer = wallpaper + pages. Glass samples bgLayer, not pageHost:
        // pages paint transparent so the wallpaper shows through, and sampling
        // pageHost alone would hand the blur a blank sheet.
        bgLayer = new Glass.Backdrop(this);
        bgLayer.setClipChildren(false);
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT);
        shell.addView(bgLayer, blp);

        wallpaper = new WallpaperView(this);
        bgLayer.addView(wallpaper, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        wallpaper.sync();
        GlassButton.bindScene(this,wallpaper);

        wallScrim = new View(this);
        wallScrim.setBackgroundColor(WallContrast.scrim());
        wallScrim.setClickable(false);
        wallScrim.setFocusable(false);
        bgLayer.addView(wallScrim, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        pageHost = new FrameLayout(this);
        pageHost.setClipChildren(false);
        bgLayer.addView(pageHost, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // Floating glass pill instead of a full-width bar: the page scrolls
        // behind it, so the blur has something to chew on.
        tabBar = new NavBubbleStrip(this) {
            @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
                super.onLayout(changed, l, t, r, b);
                paintDrawer(navPhase);
                if (snapSelectionOnLayout) {
                    snapSelectionOnLayout = false;
                    selectCurrentTab(false);
                }
            }
        };
        tabBar.setOrientation(LinearLayout.HORIZONTAL);
        tabBar.setGravity(Gravity.CENTER_VERTICAL);
        tabBar.setClipToOutline(false);

        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 62));
        tlp.gravity = Gravity.BOTTOM | Gravity.START;

        final float chromeClearDensity = 0.27f;
        glassBar = new Glass.Panel(this);
        // 导航条是浮层，但它的空白区域原本不消费触摸，手指/鼠标点在图标之间的
        // 空隙会直接落到下面那张卡片上（电视盒子上配了触摸板就会误触）。
        // 子按钮照样先收事件，只有落到面板本身时才在这里被吃掉。
        glassBar.setClickable(true);
        glassBar.setClearDensity(chromeClearDensity);
        glassBar.setClipChildren(false);
        glassBar.applyTheme(Theme.get());
        glassBar.addView(tabBar, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        shell.addView(glassBar, tlp);
        if (LayoutConfig.isTv(this)) {
            glassBar.setVisibility(View.GONE);
            tvRailWidthPx = Ui.dp(this, TvNavRail.WIDTH_DP);
            tvRail = new TvNavRail(this, new TvNavRail.Host() {
                public String tvCurrent() { return current == null ? TAB_HOME : current; }
                public String tvLabel(int index) { return navLabel(index); }
                public void tvPick(String id) { onNavClick(id); }
                public void tvSearch() { openSearch(); }
            });
            shell.addView(tvRail, new FrameLayout.LayoutParams(tvRailWidthPx,
                    FrameLayout.LayoutParams.MATCH_PARENT, Gravity.START));
        }

        for (int i = 0; i < TAB_IDS.length; i++) buildTab(i);
        ((NavBubbleStrip)tabBar).bind(new NavBubbleStrip.Selection(){
            public View selected(){return tabButtons.get(tabIndex(current));}
            public boolean canDrag(){return !navCollapsed&&!navAnimating&&searchPanel==null&&glassBar.isShown();}
            public void preview(View target){previewNavBubble(target);}
            public void commit(View target){
                int i=tabButtons.indexOf(target);
                if(i<0||TAB_IDS[i].equals(current))return;
                show(TAB_IDS[i]);
                NavIconMotion.respond(tabIcons.get(i),i,1,Theme.get().style);
            }
        });

        glassBar.setBackdrop(bgLayer);
        // 1) 顶部状态栏：左侧服务器切换胶囊 + 右侧搜索圆形玻璃钮（把底部空间让给纯导航）
        serverSwitcher=new ServerSwitcher(this,bgLayer,new ServerSwitcher.Host(){
            public List<Server> servers(){return store.servers();}
            public String activeServerId(){return activeServer();}
            public boolean failed(String id){return connections!=null&&connections.failed(id);}
            public void selectServer(String id){switchServerInPlace(id);}
            public void expansionChanged(boolean open){if(home!=null)home.setServerMenuOpen(open);}
        });
        shell.addView(serverSwitcher,new FrameLayout.LayoutParams(-1,-1));
        searchButton = new Glass.Panel(this);
        searchButton.setClearDensity(chromeClearDensity);
        searchButton.applyTheme(Theme.get());
        searchButton.setSurfaceRadius(100);
        searchButton.setBackdrop(bgLayer);
        searchBackdropBound = true;
        searchIcon = new ImageView(this);
        searchIcon.setImageDrawable(new LucideNavGlyph(LucideNavGlyph.SEARCH, 1.8f));
        searchIcon.setColorFilter(Ui.TEXT);
        searchButton.addView(searchIcon, new FrameLayout.LayoutParams(Ui.dp(this, 20), Ui.dp(this, 20), Gravity.CENTER));
        searchButton.setContentDescription("聚合搜索");
        searchButton.setFocusable(true);
        searchButton.setOnTouchListener((v, event) -> {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                NavIconMotion.pressSearch(searchIcon, Theme.get().style);
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                NavIconMotion.releaseSearch(searchIcon, Theme.get().style);
            }
            if (action == MotionEvent.ACTION_UP) v.performClick();
            return true;
        });
        searchButton.setOnClickListener(v -> openSearch());
        UiStyle.protect(searchButton);
        FrameLayout.LayoutParams searchLp = new FrameLayout.LayoutParams(Ui.dp(this, 44), Ui.dp(this, 44),
                Gravity.TOP | Gravity.END);
        shell.addView(searchButton, searchLp);
        shell.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l != or - ol) applyChromePadding();
        });
        UiStyle.role(shell, "app.shell");
        UiStyle.role(tabBar, "nav.bar");
        refreshNavigation(false);
        return shell;
    }

    private void buildTab(final int index) {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER);
        col.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 8));

        ImageView icon = new ImageView(this);
        LucideNavGlyph glyph = new LucideNavGlyph(index, Theme.get().style.navIconStroke);
        defaultIcons.add(glyph);
        icon.setImageDrawable(glyph);
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        UiStyle.role(icon, "nav." + TAB_IDS[index] + ".icon");
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                Ui.dp(this, 21), Ui.dp(this, 21));
        col.addView(icon, ilp);
        tabIcons.add(icon);

        TextView label = new TextView(this);
        label.setText(TAB_NAMES[index]);
        label.setTextSize(10.5f);
        label.setTextColor(Ui.TEXT_MUTE);
        label.setGravity(Gravity.CENTER);
        label.setMaxLines(1);
        label.setEllipsize(android.text.TextUtils.TruncateAt.END);
        UiStyle.role(label, "nav.label");
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        llp.topMargin = Ui.dp(this, 3);
        col.addView(label, llp);
        tabLabels.add(label);

        UiStyle.role(col, "nav." + TAB_IDS[index]);
        col.setFocusable(true);
        col.setOnClickListener(v -> {
            if (!v.isClickable()) return;
            if (Theme.get().style.haptic) v.performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
            onNavClick(TAB_IDS[index]);
        });
        tabButtons.add(col);
    }

    void compactPreview(int bg,float p){if(wallpaper!=null)wallpaper.previewBackground(bg);if(glassBar!=null)glassBar.refresh();if(searchButton!=null)searchButton.refresh();if(shellRef!=null)shellRef.setBackgroundColor(bg);for(int i=0;i<tabLabels.size();i++){int color=TAB_IDS[i].equals(current)?LumenPreview.mix(0xff99a3ff,0xff755000,p):LumenPreview.mix(0xffd7d4cf,0xff595040,p);tabLabels.get(i).setTextColor(color);if(!rasterIcons[i])tabIcons.get(i).setColorFilter(color);}}
    private void refreshAppearance(boolean animateSelection) {
        if (shellRef == null) return;
        updateSystemBars();
        shellRef.setBackgroundColor(Ui.BG);
        if (wallpaper != null) wallpaper.sync();
        if (wallScrim != null) wallScrim.setBackgroundColor(WallContrast.scrim());
        if (glassBar != null) glassBar.applyTheme(Theme.get());
        if (serverSwitcher != null) serverSwitcher.applyTheme();
        if (searchButton != null) {
            searchButton.applyTheme(Theme.get());
            searchIcon.setColorFilter(Ui.TEXT);
        }
        if (navTransition != null) {
            cancelNavTransition();
            navAnimating = false;
            navPhase = navCollapsed ? 0f : 1f;
        }
        if (!NavIconMotion.enabled(Theme.get().style)) {
            for (ImageView icon : tabIcons) NavIconMotion.stop(icon);
            NavIconMotion.stop(searchIcon);
        }
        if (pageHost != null && pageHost.getChildCount() > 0) {
            View page = pageHost.getChildAt(0);
            if (page != settingsPage) page.setBackgroundColor(Ui.veil());
            if (page instanceof HomePage) ((HomePage) page).applyStyle();
            else if (page instanceof ServersPage) ((ServersPage) page).applyStyle();
            else if (page instanceof WatchPage) ((WatchPage) page).applyStyle();
            else if (page instanceof SettingsPage) ((SettingsPage)page).refresh();
            else if (page instanceof SimpleListPage) ((SimpleListPage) page).applyStyle();
        }
        if (searchPanel != null) searchPanel.applyAppearance();
        // setLumenDay already restyles registered trees; do not walk the shell twice.
        refreshNavigation(animateSelection);
        applyChromePadding();
        syncWallpaperScroll();
    }

    private static boolean validTab(String key) {
        for (String id : TAB_IDS) if (id.equals(key)) return true;
        return false;
    }

    /** Malformed or duplicate tab sets fall back to all four tabs in default order. */
    private static String[] navOrder(String raw) {
        if (raw == null) return TAB_IDS.clone();
        String[] order = raw.split(",", -1);
        if (order.length != TAB_IDS.length) return TAB_IDS.clone();
        java.util.HashSet<String> seen = new java.util.HashSet<>();
        for (int i = 0; i < order.length; i++) {
            order[i] = order[i].trim();
            if (!validTab(order[i]) || !seen.add(order[i])) return TAB_IDS.clone();
        }
        return order;
    }

    private int tabIndex(String key) {
        for (int i = 0; i < TAB_IDS.length; i++) if (TAB_IDS[i].equals(key)) return i;
        return 0;
    }

    private String navLabel(int index) {
        StyleTokens s = Theme.get().style;
        String[] values = { s.homeLabel, s.watchLabel, s.serversLabel, s.settingsLabel };
        String text = values[index] == null ? "" : values[index].trim();
        return text.isEmpty() ? TAB_NAMES[index] : text;
    }

    private void refreshNavigation(boolean animateSelection) {
        if (tvRail != null) { tvRail.sync(); applyNavigationGeometry(); return; }
        if (glassBar == null || tabButtons.size() != TAB_IDS.length) return;
        StyleTokens s = Theme.get().style;
        String[] order = navOrder(s.navOrder);
        String normalized = android.text.TextUtils.join(",", order);
        if (!normalized.equals(appliedOrder)) {
            tabBar.removeAllViews();
            for (String id : order) tabBar.addView(tabButtons.get(tabIndex(id)),
                    new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));
            appliedOrder = normalized;
            snapSelectionOnLayout = true;
        }

        String[] paths = { s.homeIcon, s.watchIcon, s.serversIcon, s.settingsIcon };
        String[] keys = { "style.homeIcon", "style.watchIcon", "style.serversIcon", "style.settingsIcon" };
        int iconSize = Ui.dp(this, bounded(s.navIconSize, 10f, 72f));
        for (int i = 0; i < TAB_IDS.length; i++) {
            LucideNavGlyph glyph = defaultIcons.get(i);
            glyph.setStrokeWidth(s.navIconStroke);
            ImageView icon = tabIcons.get(i);
            String path = paths[i] == null ? "" : paths[i];
            java.io.File file = path.isEmpty() ? null : new java.io.File(path);
            String cache = path + ":" + (file == null ? 0 : file.lastModified());
            if (!cache.equals(iconCache[i])) {
                Drawable drawable = UiStyle.icon(this, keys[i], glyph);
                rasterIcons[i] = drawable != glyph;
                icon.setImageDrawable(drawable);
                iconCache[i] = cache;
            }
            LinearLayout.LayoutParams ilp = (LinearLayout.LayoutParams) icon.getLayoutParams();
            if (ilp.width != iconSize || ilp.height != iconSize) {
                ilp.width = ilp.height = iconSize;
                icon.setLayoutParams(ilp);
            }
            TextView label = tabLabels.get(i);
            String text = navLabel(i);
            if (!text.contentEquals(label.getText())) label.setText(text);
            label.setVisibility(s.navLabels ? View.VISIBLE : View.GONE);
            int pad = Ui.dp(this, s.navLabels ? 4f : 2f);
            tabButtons.get(i).setPadding(0, pad, 0, pad);
        }
        applyDrawerVisibility();
        applyNavigationGeometry();
        paintTabs(animateSelection);
    }

    private boolean compactNav() { return tvRail == null && navCollapsed && !navAnimating; }

    private void onNavClick(String tab) {
        if (searchPanel != null) return;
        int index = tabIndex(tab), direction = 1;
        if (TAB_HOME.equals(tab) && tvRail == null) {
            if (!TAB_HOME.equals(current)) {
                show(TAB_HOME);
            } else {
                boolean collapse = !navCollapsed;
                direction = collapse ? -1 : 1;
                setNavCollapsed(collapse, tabBar.isAttachedToWindow());
            }
            if (serverSwitcher != null && serverSwitcher.isExpanded()) serverSwitcher.collapse(false);
        } else {
            if (navCollapsed || navAnimating) return;
            show(tab);
        }
        NavIconMotion.respond(tabIcons.get(index), index, direction, Theme.get().style);
    }

    private void previewNavBubble(View hovered) {
        for (int i=0; i<tabButtons.size(); i++) {
            boolean on = hovered == null ? TAB_IDS[i].equals(current) : tabButtons.get(i)==hovered;
            if (!rasterIcons[i]) tabIcons.get(i).setColorFilter(on ? Ui.ACCENT : Ui.TEXT_DIM);
            TextView label=tabLabels.get(i);
            if (hovered!=null) label.setTextColor(on ? Ui.ACCENT : Ui.TEXT_DIM);
            else { UiStyle.role(label,"nav.label"); UiStyle.applyTree(label,"app"); }
        }
    }

    private void cancelNavTransition() {
        ValueAnimator previous = navTransition;
        navTransition = null;
        if (previous != null) previous.cancel();
    }

    private void setNavCollapsed(boolean collapse, boolean withMotion) {
        if (navCollapsed == collapse) return;
        cancelNavTransition();
        float start = navPhase, target = collapse ? 0f : 1f;
        StyleTokens style = Theme.get().style;
        boolean animate = withMotion && NavIconMotion.enabled(style) && Math.abs(target - start) > .001f;
        navCollapsed = collapse;
        navAnimating = animate;
        navPhase = animate ? start : target;
        applyDrawerVisibility();
        applyNavigationGeometry();
        paintTabs(false);
        if (!animate) return;

        ValueAnimator run = ValueAnimator.ofFloat(start, target);
        navTransition = run;
        // Time runs linearly in either direction; paintDrawer evaluates one shared spatial curve.
        run.setDuration(NavIconMotion.duration(240f * Math.abs(target - start), style));
        run.setInterpolator(new android.view.animation.LinearInterpolator());
        run.addUpdateListener(a -> paintDrawer((float) a.getAnimatedValue()));
        run.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) {
                if (navTransition != run) return;
                navTransition = null;
                navAnimating = false;
                navPhase = target;
                applyDrawerVisibility();
                applyNavigationGeometry();
            }
        });
        run.start();
    }

    private void applyDrawerVisibility() {
        navAllowedCount = 0;
        for (int i = 0; i < TAB_IDS.length; i++) {
            boolean isHome = TAB_HOME.equals(TAB_IDS[i]);
            boolean allowed = UiStyle.navItemVisible("nav." + TAB_IDS[i]);
            if (allowed) navAllowedCount++;
            boolean active = allowed && (isHome || !navCollapsed && !navAnimating);
            View item = tabButtons.get(i);
            item.setClickable(active);
            item.setFocusable(active);
            item.setImportantForAccessibility(active ? View.IMPORTANT_FOR_ACCESSIBILITY_YES
                    : View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            int visibility = allowed && (isHome || !compactNav()) ? View.VISIBLE : View.GONE;
            if (item.getVisibility() != visibility) {
                item.setVisibility(visibility);
                snapSelectionOnLayout = true;
            }
        }
    }

    /** The glass rim and the tab positions follow the same curve, without per-frame layout. */
    private void paintDrawer(float phase) {
        navPhase = phase;
        tabBar.invalidate();
        NavChromeGeometry g = navGeometry;
        if (g == null) return;
        float reveal = NavChromeGeometry.ease(phase);
        float radius = bounded(Theme.get().style.navRadius, 0f, 120f);
        float round = g.barHeight / (2f * getResources().getDisplayMetrics().density);
        int width = shellRef != null && shellRef.getWidth() > 0 ? shellRef.getWidth() : getResources().getDisplayMetrics().widthPixels;
        int fullBarWidth = Math.max(g.compactWidth, width - g.barStart - g.barStart);
        int opticalW = Math.round(g.compactWidth + (fullBarWidth - g.compactWidth) * reveal);
        glassBar.setNavSurface(opticalW, round + (radius - round) * reveal);
        float landing = g.compactCenter(tabBar.getWidth());
        float otherAlpha = bounded((reveal - .24f) / .64f, 0f, 1f);
        for (int i = 0; i < TAB_IDS.length; i++) {
            View item = tabButtons.get(i);
            float center = (item.getLeft() + item.getRight()) * .5f;
            boolean isHome = TAB_HOME.equals(TAB_IDS[i]);
            item.setTranslationX((landing - center) * (1f - reveal));
            item.setAlpha(isHome ? 1f : otherAlpha);
            float size = isHome ? 1f : .84f + .16f * reveal;
            item.setScaleX(size); item.setScaleY(size);
        }
    }

    /** Only layout at a drawer endpoint or when the theme/window geometry changes. */
    private void applyNavigationGeometry() {
        if (glassBar == null || searchButton == null) return;
        if (tvRail != null) {
            navOccupiedBottom = 0;
            int tSize = Ui.dp(this, 44);
            int tTop = topInsetPx + Ui.dp(this, 12);
            int tEnd = rightInsetPx + Ui.dp(this, 18);
            FrameLayout.LayoutParams tlp = (FrameLayout.LayoutParams) searchButton.getLayoutParams();
            if (tlp.width != tSize || tlp.height != tSize || tlp.topMargin != tTop
                    || tlp.getMarginEnd() != tEnd) {
                tlp.width = tSize; tlp.height = tSize;
                tlp.gravity = Gravity.TOP | Gravity.END;
                tlp.topMargin = tTop; tlp.setMarginEnd(tEnd);
                searchButton.setLayoutParams(tlp);
            }
            return;
        }
        StyleTokens s = Theme.get().style;
        boolean full = "full".equals(s.navStyle);
        boolean rtl = shellRef.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
        int width = shellRef.getWidth();
        if (width <= 0) width = getResources().getDisplayMetrics().widthPixels;
        NavChromeGeometry g = new NavChromeGeometry(getResources().getDisplayMetrics().density,
                width, rtl ? rightInsetPx : leftInsetPx, rtl ? leftInsetPx : rightInsetPx, navInsetPx,
                full, bounded(s.navHeight, 48f, 160f), bounded(s.navMargin, 0f, 80f),
                bounded(s.navBottom, 0f, 80f), navAllowedCount, rtl);
        navGeometry = g;
        navOccupiedBottom = g.occupiedBottom;
        int fullBarWidth = Math.max(g.compactWidth, width - g.barStart - g.barStart);
        int barW = compactNav() ? g.compactWidth : fullBarWidth;
        applyBottomLayout(glassBar, barW, g.barHeight, g.barStart, g.barStart, g.barBottom);
        FrameLayout.LayoutParams slp = (FrameLayout.LayoutParams) searchButton.getLayoutParams();
        int sSize = Ui.dp(this, 44);
        int sTop = topInsetPx + Ui.dp(this, 12);
        int sEnd = (rtl ? leftInsetPx : rightInsetPx) + Ui.dp(this, 18);
        if (slp.width != sSize || slp.height != sSize || slp.topMargin != sTop || slp.getMarginEnd() != sEnd) {
            slp.width = sSize; slp.height = sSize;
            slp.gravity = Gravity.TOP | Gravity.END;
            slp.topMargin = sTop; slp.setMarginEnd(sEnd);
            searchButton.setLayoutParams(slp);
        }
        paintDrawer(navPhase);
    }

    private static void applyBottomLayout(View view, int width, int height, int start, int end, int bottom) {
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) view.getLayoutParams();
        if (lp.width == width && lp.height == height && lp.isMarginRelative()
                && lp.getMarginStart() == start && lp.getMarginEnd() == end && lp.bottomMargin == bottom) return;
        lp.width = width; lp.height = height;
        lp.setMarginStart(start); lp.setMarginEnd(end); lp.bottomMargin = bottom;
        view.setLayoutParams(lp);
    }

    private static float bounded(float value, float min, float max) {
        if (Float.isNaN(value) || Float.isInfinite(value)) return min;
        return Math.max(min, Math.min(max, value));
    }

    private void syncWallpaperScroll() {
        if (wallpaper == null || pageHost == null || pageHost.getChildCount() == 0) return;
        wallpaper.setScrollOffset(pageHost.getChildAt(0).getScrollY());
    }

    private void updateSystemBars() {
        View decor = getWindow().getDecorView();
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        getWindow().setNavigationBarColor(Color.TRANSPARENT);
        int flags = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
        if (UiStyle.isLumenDay(this)) {
            if (android.os.Build.VERSION.SDK_INT >= 23) flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            if (android.os.Build.VERSION.SDK_INT >= 26) flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        }
        decor.setSystemUiVisibility(flags);
    }

    private void applyInsets() {
        updateSystemBars();
        View decor = getWindow().getDecorView();
        decor.setOnApplyWindowInsetsListener((v, insets) -> {
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets in = insets.getInsets(android.view.WindowInsets.Type.systemBars()
                        | android.view.WindowInsets.Type.displayCutout());
                topInsetPx = in.top; navInsetPx = in.bottom;
                leftInsetPx = in.left; rightInsetPx = in.right;
                searchNavInsetPx = navInsetPx;
                searchImeBottomPx = insets.getInsets(android.view.WindowInsets.Type.ime()).bottom;
            } else {
                topInsetPx = insets.getSystemWindowInsetTop();
                navInsetPx = insets.getSystemWindowInsetBottom();
                leftInsetPx = insets.getSystemWindowInsetLeft();
                rightInsetPx = insets.getSystemWindowInsetRight();
                if (android.os.Build.VERSION.SDK_INT >= 28 && insets.getDisplayCutout() != null) {
                    android.view.DisplayCutout cutout = insets.getDisplayCutout();
                    topInsetPx = Math.max(topInsetPx, cutout.getSafeInsetTop());
                    navInsetPx = Math.max(navInsetPx, cutout.getSafeInsetBottom());
                    leftInsetPx = Math.max(leftInsetPx, cutout.getSafeInsetLeft());
                    rightInsetPx = Math.max(rightInsetPx, cutout.getSafeInsetRight());
                }
                searchNavInsetPx = Math.max(insets.getStableInsetBottom(),
                        android.os.Build.VERSION.SDK_INT >= 28 && insets.getDisplayCutout() != null
                            ? insets.getDisplayCutout().getSafeInsetBottom() : 0);
                searchImeBottomPx = 0; // Search uses the visible window frame on legacy Android.
            }
            applyChromePadding();
            return insets;
        });
    }

    private void applyChromePadding() {
        if (pageHost == null || glassBar == null) return;
        applyNavigationGeometry();
        if(serverSwitcher!=null)serverSwitcher.setInsets(topInsetPx,navInsetPx);
        if(serverSwitcher!=null&&tvRail!=null)serverSwitcher.setStartInset(tvRailWidthPx);
        if (searchPanel != null)
            searchPanel.setInsets(topInsetPx, searchNavInsetPx, leftInsetPx, rightInsetPx, searchImeBottomPx);
        if (pageHost.getChildCount() > 0) {
            View page = pageHost.getChildAt(0);
            int bottom = navOccupiedBottom + Ui.dp(this, 18);
            // Home runs its hero artwork behind the status bar: the strip above
            // the card was showing wallpaper and reading as a dead band.
            if(page instanceof WatchPage){((WatchPage)page).setBottomClearance(bottom);bottom=0;}
            int top = page instanceof HomePage ? 0 : topInsetPx;
            if (page.getPaddingTop() != top || page.getPaddingBottom() != bottom
                    || page.getPaddingLeft() != tvRailWidthPx)
                page.setPadding(tvRailWidthPx, top, 0, bottom);
            if(page instanceof HomePage)((HomePage)page).setHeaderInsets(topInsetPx,navInsetPx);
            if (page instanceof android.widget.ScrollView)
                ((android.widget.ScrollView) page).setClipToPadding(true);
        }
    }

    // ------------------------------------------------------------- tabs

    void show(String tab) {
        if(wallpaper!=null)wallpaper.previewBackground(0);
        if (!validTab(tab)) tab = TAB_HOME;
        closeSearch();
        if(serverSwitcher!=null)serverSwitcher.collapse(false);
        String prev = current;
        current = tab;
        if (!TAB_HOME.equals(tab) && (navCollapsed || navTransition != null)) {
            cancelNavTransition();
            navCollapsed = navAnimating = false;
            navPhase = 1f;
        }
        if(serverSwitcher!=null){serverSwitcher.setVisibility(TAB_HOME.equals(tab)?View.VISIBLE:View.GONE);serverSwitcher.refresh();}
        if(searchButton!=null){
            searchButton.setVisibility(TAB_HOME.equals(tab)?View.VISIBLE:View.GONE);
        }
        if (serversPage != null) serversPage.release();
        if (linesPage != null) linesPage.release();
        serversPage=null;

        if (TAB_HOME.equals(prev) && home != null && !TAB_HOME.equals(tab)) {
            home.setActive(false);
        }

        pageHost.removeAllViews();
        linesPage=null;
        View page;
        if (TAB_HOME.equals(tab)) {
            if (home == null) home = new HomePage(this);
            page = home;
            home.setActive(true);
            home.reload();
        } else if (TAB_SERVERS.equals(tab)) {
            serversPage = new ServersPage(this,store,new ServersPage.Done(){
                public void onChanged(){
                    if(connections!=null)connections.manualSuccess(activeServer());
                    show(TAB_HOME);
                }
                public void onRemoved(){
                    if(serverSwitcher!=null)serverSwitcher.refresh();
                    if(home!=null){home.reload();home.setActive(false);}
                    if(watch!=null)watch.reload();
                }
                public void onOpen(String id){
                    switchServerInPlace(id);
                    if(serverSwitcher!=null)serverSwitcher.refresh();
                    show(TAB_HOME);
                }
            },connections,()->wallpaper);
            serversPage.setPageHost(this::openLinesPage);
            page=serversPage;
        } else if (TAB_FAV.equals(tab)) {
            // One page, all servers: nothing to navigate into, nothing to lose on a tab switch.
            if (watch == null) watch = new WatchPage(this);
            page = watch;
            watch.applyStyle();
            watch.reload();
        } else {
            if(settingsPage==null){settingsPage=new SettingsPage(this,settingsHost);settingsPage.setBackdrop(wallpaper);}
            else settingsPage.refresh();
            page=settingsPage;
        }

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT);
        pageHost.addView(page, lp);
        if (!prev.equals(tab) && Theme.get().style.animations) {
            page.setAlpha(0f);
            page.setTranslationY(Ui.dp(this, 10));
            page.animate().alpha(1f).translationY(0f).setDuration(220)
                    .setInterpolator(new android.view.animation.PathInterpolator(0.2f, 0.8f, 0.2f, 1f)).start();
        }
        page.setOnScrollChangeListener((v, x, y, ox, oy) -> syncWallpaperScroll());
        refreshNavigation(true);
        applyChromePadding();
        syncWallpaperScroll();
        UiStyle.applyTree(page, TAB_SERVERS.equals(tab) ? "servers" : TAB_HOME.equals(tab) ? "home" : "app");
    }

    /** 线路页换进页面栈，和设置分组页同一套：整页、带安全区、不盖底部导航。 */
    private void openLinesPage(Server server){
        if(server==null)return;
        if(!TAB_SERVERS.equals(current))show(TAB_SERVERS);
        linesPage=new ServerLinesPage(this,store,server,new ServerLinesPage.Done(){
            public void onChanged(){
                if(serversPage!=null)serversPage.refreshConnections();
                if(serverSwitcher!=null)serverSwitcher.refresh();
            }
            public void onSwitched(){
                if(connections!=null&&server.id!=null&&!server.id.isEmpty())connections.retry(server.id);
            }
        });
        pageHost.removeAllViews();
        pageHost.addView(linesPage,new FrameLayout.LayoutParams(-1,-1));
        applyChromePadding();
        UiStyle.applyTree(linesPage,"servers");
        if(wallpaper!=null)wallpaper.setScrollOffset(0);
    }

    private void closeLinesPage(){
        if(linesPage!=null)linesPage.release();
        linesPage=null;
        show(TAB_SERVERS);
    }
    private void paintTabs(boolean animateSelection) {
        StyleTokens s = Theme.get().style;
        for (int i = 0; i < TAB_IDS.length; i++) {
            boolean on = TAB_IDS[i].equals(current);
            View col = tabButtons.get(i); // Identity is stable even after a visual reorder.
            boolean changed = col.isSelected() != on;
            col.setSelected(on);
            ImageView icon = tabIcons.get(i);
            if (rasterIcons[i]) icon.clearColorFilter();
            else icon.setColorFilter(on ? Ui.ACCENT : Ui.TEXT_DIM);
            String action = TAB_HOME.equals(TAB_IDS[i])
                    ? (navCollapsed ? "，展开底栏" : "，收起底栏") : "";
            col.setContentDescription(navLabel(i) + (on ? "，已选中" : "") + action);
            if (changed) UiStyle.role(tabLabels.get(i), "nav.label");
        }
        selectCurrentTab(animateSelection && NavIconMotion.enabled(s));
        ((NavBubbleStrip)tabBar).selectionChanged();
        UiStyle.applyTree(tabBar, "app");
    }

    private void selectCurrentTab(boolean animate) {
        View active = tabButtons.get(tabIndex(current));
        if (active.getVisibility() == View.VISIBLE) glassBar.select(active, animate);
        else glassBar.clearSelection();
    }

    @Override
    public void onBackPressed() {
        if(searchPanel!=null){closeSearch();return;}
        if(serverSwitcher!=null&&serverSwitcher.isExpanded()){serverSwitcher.collapse(true);return;}
        if(linesPage!=null){if(linesPage.back())return;closeLinesPage();return;}
        if(TAB_SETTINGS.equals(current)&&settingsPage!=null&&settingsPage.back())return;
        if(TAB_SERVERS.equals(current)&&serversPage!=null&&serversPage.back())return;
        if (!TAB_HOME.equals(current)) { show(TAB_HOME); return; }
        // 官方导航指南：从内容区返回应先激活左侧导航、焦点落在当前项。
        if (!focusInRail() && activeTabButton() != null) { activeTabButton().requestFocus(); return; }
        super.onBackPressed();
    }

    // ------------------------------------------------------- HomePage.Host

    @Override public Context ctx() { return this; }
    @Override public Store store() { return store; }

    @Override public void openItem(String serverId, String itemId, String name) {
        DetailActivity.open(this, serverId, itemId, name);
    }
    @Override public void openSeries(String serverId,String seriesId,String name,String seasonId,String episodeId){
        DetailActivity.open(this,serverId,seriesId,name,seasonId,episodeId);
    }

    @Override public void openLibrary(String serverId, String libraryId, String name) {
        LibraryActivity.open(this, serverId, libraryId, name);
    }

    @Override public void openServers() { show(TAB_SERVERS); }
    @Override public void openServerSwitcher(){if(serverSwitcher!=null&&TAB_HOME.equals(current)&&!serverSwitcher.isExpanded())serverSwitcher.toggle();}
    private void syncSearchButton() {
        if (searchButton == null) return;
        // 搜索入口只在首页出现：返回编辑页/关掉搜索时不能无条件显示，
        // 否则在「服务器」页右上角会多出一个搜索按钮。
        boolean on = searchPanel == null && TAB_HOME.equals(current);
        int visibility = on ? View.VISIBLE : View.GONE;
        if (searchButton.getVisibility() != visibility) searchButton.setVisibility(visibility);
        if (searchBackdropBound != on) {
            searchBackdropBound = on;
            // A hidden panel must not keep a per-frame backdrop recorder registered.
            searchButton.setBackdrop(on ? bgLayer : null);
        }
        if (!on) NavIconMotion.stop(searchIcon);
    }

    @Override public void searchTitle(String term){openSearch();if(searchPanel!=null)searchPanel.searchAll(term);}
    private void openSearch() {
        if (searchPanel != null) return;
        if (serverSwitcher != null && serverSwitcher.isExpanded()) serverSwitcher.collapse(false);
        searchPanel = new SearchPanel(this, store, activeServer(), this::closeSearch);
        // Keep the original page mounted with its scroll state. Leave just the
        // home's wallpaper and contrast scrim visible and available for the three lenses.
        pageHost.setVisibility(View.INVISIBLE);
        glassBar.setVisibility(View.INVISIBLE);
        if (serverSwitcher != null) serverSwitcher.setVisibility(View.INVISIBLE);
        if (home != null && TAB_HOME.equals(current)) home.setServerMenuOpen(true);
        searchPanel.setBackdrop(bgLayer);
        searchPanel.setTranslationZ(Math.max(glassBar.getZ(), searchButton.getZ()) + Ui.dp(this, 1));
        shellRef.addView(searchPanel, new FrameLayout.LayoutParams(-1, -1));
        syncSearchButton();
        applyChromePadding();
        searchPanel.show();
        if (searchPanel.isAttachedToWindow()) searchPanel.requestApplyInsets();
    }

    private void closeSearch() {
        if (searchPanel == null) { scheduleFocus(); return; }
        SearchPanel old = searchPanel;
        searchPanel = null;
        old.dispose();
        if (old.getParent() instanceof ViewGroup) ((ViewGroup) old.getParent()).removeView(old);
        pageHost.setVisibility(View.VISIBLE);
        glassBar.setVisibility(View.VISIBLE);
        if (serverSwitcher != null) serverSwitcher.setVisibility(TAB_HOME.equals(current) ? View.VISIBLE : View.GONE);
        if (home != null && TAB_HOME.equals(current)) home.setServerMenuOpen(false);
        syncSearchButton();
        scheduleFocus();
    }

    /** A remote needs a focus owner on the page; without one every key press is dropped. */
    private void scheduleFocus() {
        View anchor = shellRef != null ? shellRef : getWindow().getDecorView();
        anchor.post(this::restoreFocus);
    }

    /** 官方指南：启动后立刻让可操作项获得焦点 —— TV 上就是左侧导航的当前页。 */
    private void restoreFocus() {
        if (searchPanel != null && searchPanel.isOpen()) return;
        View target = activeTabButton();
        if (target == null) target = firstClickable(pageHost);
        if (target == null && searchButton != null && searchButton.isShown()) target = searchButton;
        if (target == null) target = firstClickable(tabBar);
        if (target != null && !target.isFocused()) target.requestFocus();
    }

    private View activeTabButton() {
        if (tvRail != null) {
            View row = tvRail.rowFor(current);
            if (row != null) return row;
        }
        int i = tabIndex(current);
        if (i < 0 || i >= tabButtons.size()) return null;
        View v = tabButtons.get(i);
        // 布局完成前 isShown() 还是 false，这里只按 visibility 判断，靠 onWindowFocusChanged 兜底。
        return v != null && v.getVisibility() == View.VISIBLE ? v : null;
    }

    private boolean startupFocusDone;

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (!hasFocus || startupFocusDone) return;
        startupFocusDone = true;
        View t = activeTabButton();
        if (t == null) return;
        t.post(() -> { if (!focusInRail()) t.requestFocus(); });
    }

    /** 焦点当前是否停在左侧导航里。 */
    private boolean focusInRail() {
        if (tvRail == null) return false;
        View f = getWindow().getDecorView().findFocus();
        while (f != null) {
            if (f == tvRail) return true;
            android.view.ViewParent p = f.getParent();
            f = p instanceof View ? (View) p : null;
        }
        return false;
    }

    /** Containers such as ScrollView take focus but swallow the D-pad, so only real targets count. */
    private static View firstClickable(View root) {
        if (root == null || root.getVisibility() != View.VISIBLE) return null;
        if (root.isFocusable() && root.isClickable() && root.isShown()) return root;
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = firstClickable(group.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }
    private String activeServer(){
        String remembered=store.setting("last_server_id","");List<Server> all=store.servers();
        for(Server server:all)if(server.id.equals(remembered))return remembered;
        return all.isEmpty()?"":all.get(0).id;
    }
    private void switchServerInPlace(String id){
        Server visited=store.server(id);if(visited==null)return;
        visited.lastVisitedAt=System.currentTimeMillis();store.putServer(visited);
        try{store.mergeSettings(new org.json.JSONObject().put("last_server_id",id));}catch(Exception ignored){}
        if(home!=null){home.setActive(true);home.reload();}
        if(serverSwitcher!=null)serverSwitcher.refresh();
        if(connections!=null&&connections.failed(id))connections.retry(id);
    }
    private void onServerConnectionChanged(String id,int state){
        if(isFinishing()||isDestroyed())return;
        if(serverSwitcher!=null)serverSwitcher.refresh();
        if(serversPage!=null&&TAB_SERVERS.equals(current))serversPage.refreshConnections();
        if(state==ServerConnections.READY&&id.equals(activeServer())){
            if(TAB_HOME.equals(current)&&home!=null)home.reload();
            else if(TAB_FAV.equals(current)&&watch!=null)watch.reload();
        }
    }

    @Override public void play(String serverId, String itemId, String name, long positionTicks) {
        Server s = store.server(serverId);
        if (s == null) return;
        Playback.start(this, s, itemId, name, positionTicks);
    }

    void toastMsg(String m) {
        android.widget.Toast.makeText(this, m, android.widget.Toast.LENGTH_SHORT).show();
    }

    /** Container guess for the proxy / FileProvider path. */
    static String guessMime(String url) {
        return Playback.guessMime(url);
    }

    // --------------------------------------------- ServersPage.ViewGroupHost

    private FrameLayout overlayLayer;

    @Override public void attach(android.view.View v) {
        if (overlayLayer == null) {
            overlayLayer = new FrameLayout(this);
            ((android.view.ViewGroup) findViewById(android.R.id.content)).addView(overlayLayer,
                    new FrameLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                            android.view.ViewGroup.LayoutParams.MATCH_PARENT));
        }
        if(Boolean.TRUE.equals(v.getTag("server.editor.fullscreen".hashCode()))){
            pageHost.setVisibility(View.INVISIBLE);glassBar.setVisibility(View.INVISIBLE);searchButton.setVisibility(View.INVISIBLE);
            if(serverSwitcher!=null)serverSwitcher.setVisibility(View.INVISIBLE);
        }
        overlayLayer.addView(v, new FrameLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.MATCH_PARENT));

        UiStyle.applyTree(v, "servers");
    }

    @Override public void detach(android.view.View v) {
        if(Boolean.TRUE.equals(v.getTag("server.editor.fullscreen".hashCode()))){
            pageHost.setVisibility(View.VISIBLE);glassBar.setVisibility(View.VISIBLE);syncSearchButton();
            if(serverSwitcher!=null)serverSwitcher.setVisibility(TAB_HOME.equals(current)?View.VISIBLE:View.GONE);
        }
        if (overlayLayer != null) {
            overlayLayer.removeView(v);
            if (overlayLayer.getChildCount() == 0) {
                ((android.view.ViewGroup) findViewById(android.R.id.content)).removeView(overlayLayer);
                overlayLayer = null;
            }
        }
    }
}
