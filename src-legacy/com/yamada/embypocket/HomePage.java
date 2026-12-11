package com.yamada.embypocket;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Home page: recommendation carousel on top, resume rail, library grid below.
 *
 * Everything the web build assembled with innerHTML is built here as real
 * Views. The three requests still run in parallel and the carousel still
 * prefers resume entries, padding out with top-rated titles - same rule as
 * app.js renderHome().
 */
final class HomePage extends ScrollView {

    /**
     * Vertical section column that can skip children outside the glass capture rect.
     *
     * The home page's cost is not the wallpaper or the scrim - those are three children.
     * It is this column: eleven library rows, each holding a header and a rail of preview
     * cards. When the frosted tab bar samples the bottom strip, every one of those rows is
     * still walked by LinearLayout, calling draw() on children that cannot possibly
     * contribute a pixel. Skipping them here removes the calls, not just their output.
     */
    interface Host {
        Context ctx();
        Store store();
        void openItem(String serverId, String itemId, String name);
        /** Series detail with a season/episode preselected (Continue Watching on an episode). */
        default void openSeries(String serverId,String seriesId,String name,String seasonId,String episodeId){
            openItem(serverId,seriesId,name);
        }
        void openLibrary(String serverId, String libraryId, String name);
        void openServers();
        default void openServerSwitcher(){openServers();}
        void play(String serverId, String itemId, String name, long positionTicks);
    }

    private final Host host;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final LinearLayout root;
    private final LinearLayout sections;
    private final Map<String,LibraryPreview> previews=new LinkedHashMap<>();
    private final Map<String,LinearLayout> previewHosts=new LinkedHashMap<>();
    private final Map<String,TextView> previewCounts=new LinkedHashMap<>();
    private final java.util.Set<String> loadingLibraries=new java.util.HashSet<>();
    /** How many times a row's preview already failed; capped so an offline shelf cannot spin. */
    private final java.util.Map<String,Integer> previewFailures=new java.util.HashMap<>();
    private static final java.util.concurrent.ExecutorService LIBRARY_WORKERS=java.util.concurrent.Executors.newFixedThreadPool(3,r -> {
        Thread worker=new Thread(r,"home-library");worker.setDaemon(true);return worker;
    });
    private boolean active;
    private final Runnable preloadVisible=() -> loadVisibleLibraries();
    private int libraryGeneration;
    private LibraryDeck libraryDeck;
    private final HeroPager hero;
    private final View headerSpacer;
    private int headerSafeTop,headerSafeBottom;
    private int loadToken = 0;
    private Server renderedServer;
    private List<JSONObject> resumeItems = new ArrayList<>();
    private List<JSONObject> libraryItems = new ArrayList<>();
    private String layoutKey = "";
    private String contentKey = "";
    private String renderedAccount="",heroKey="";

    HomePage(Host host) {
        super(host.ctx());
        this.host = host;
        setFillViewport(true);
        setVerticalScrollBarEnabled(false);
        setBackgroundColor(Ui.pageSurface());
        setClipToPadding(false);
        UiStyle.role(this, "home");

        root = new LinearLayout(host.ctx());
        root.setOrientation(LinearLayout.VERTICAL);
        root.setClipToPadding(false);
        addView(root, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));

        hero = new HeroPager(host.ctx());
        hero.setCallback(new HeroPager.Callback() {
            @Override public void onPlay(HeroPager.Slide s, int index) {
                if (s == null) return;
                long ticks = 0;
                try { ticks = s.tag instanceof JSONObject ? ((JSONObject) s.tag).optLong("Ticks", 0) : 0; }
                catch (Exception ignored) {}
                host.play(s.sid, s.id, s.title, ticks);
            }
            @Override public void onInfo(HeroPager.Slide s, int index) {
                if (s != null) host.openItem(s.sid, s.id, s.title);
            }
            @Override public void onServer(HeroPager.Slide s,int index) { host.openServerSwitcher(); }
        });
        int heroStartH = Ui.dp(host.ctx(), LayoutConfig.isTv(host.ctx())
                ? LayoutConfig.tvHeroHeightDp(host.ctx()) : Theme.get().style.heroHeight);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, heroStartH);
        root.addView(hero, hlp);
        headerSpacer=new View(host.ctx());
        headerSpacer.setVisibility(View.GONE);UiStyle.protect(headerSpacer);
        root.addView(headerSpacer,new LinearLayout.LayoutParams(-1,0));
        headerSafeTop=Ui.statusBar(host.ctx());
        sections=new LinearLayout(host.ctx());
        sections.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams slp=new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,LinearLayout.LayoutParams.WRAP_CONTENT);
        // The carousel's last stretch is a fade, not artwork: pull the first
        // section up into it instead of leaving a band of nothing.
        slp.topMargin=-Ui.dp(host.ctx(),18);
        root.addView(sections,slp);
        UiStyle.role(sections,"home.sections");
        applyStyle();
    }

    void setHeaderInsets(int top,int bottom){
        headerSafeTop=Math.max(0,top);headerSafeBottom=Math.max(0,bottom);
        syncHeaderLayout(getWidth(),getHeight());requestLayout();
    }
    private void syncHeaderLayout(int width,int height){
        if(headerSpacer==null||sections==null)return;
        boolean hasHero=hero.getVisibility()!=View.GONE;
        int w=width>0?width:getResources().getDisplayMetrics().widthPixels;
        int h=height>0?height:getResources().getDisplayMetrics().heightPixels;
        int clearance=hasHero?0:HomeHeaderGeometry.clearance(w,h,headerSafeTop,headerSafeBottom,
                Math.round(getResources().getDisplayMetrics().density*100));
        int visibility=hasHero?View.GONE:View.VISIBLE;
        if(headerSpacer.getVisibility()!=visibility)headerSpacer.setVisibility(visibility);
        LinearLayout.LayoutParams spacerLp=(LinearLayout.LayoutParams)headerSpacer.getLayoutParams();
        if(spacerLp.height!=clearance){spacerLp.height=clearance;headerSpacer.setLayoutParams(spacerLp);}
        LinearLayout.LayoutParams contentLp=(LinearLayout.LayoutParams)sections.getLayoutParams();
        int margin=hasHero?-Ui.dp(host.ctx(),18):0;
        if(contentLp.topMargin!=margin){contentLp.topMargin=margin;sections.setLayoutParams(contentLp);}
    }
    @Override protected void onMeasure(int widthSpec,int heightSpec){
        syncHeaderLayout(View.MeasureSpec.getSize(widthSpec),View.MeasureSpec.getSize(heightSpec));
        super.onMeasure(widthSpec,heightSpec);
        if(sections.getChildCount()==1&&sections.getChildAt(0) instanceof EmptyStateView){
            EmptyStateView empty=(EmptyStateView)sections.getChildAt(0);
            int available=EmptyStateGeometry.available(getMeasuredHeight(),getPaddingTop(),getPaddingBottom(),
                    headerSpacer.getMeasuredHeight()+(hero.getVisibility()==View.GONE?0:hero.getMeasuredHeight()),sections.getPaddingBottom());
            if(empty.fit(available))super.onMeasure(widthSpec,heightSpec);
        }
    }
    void setServerMenuOpen(boolean open){hero.setActive(active&&!open);}
    void setActive(boolean on) {
        active=on;hero.setActive(on);
        if(!on){ui.removeCallbacks(preloadOnce);preloadPending=false;}
        else requestPreload(0);
    }
    /**
     * Scroll handler. This fires on every pixel of movement, so it must stay trivial: the
     * previous version cancelled and re-posted the preload runnable each time, which meant
     * a new message allocation per frame while the finger was down. Now the runnable is
     * only posted when none is pending, so a long fling schedules one pass instead of
     * hundreds of cancelled ones.
     */
    private boolean preloadPending;
    private final Runnable preloadOnce = () -> {
        preloadPending=false;
        ui.removeCallbacks(preloadVisible);
        preloadVisible.run();
    };
    /** Schedules one preload pass; repeated calls while one is pending are dropped. */
    private void requestPreload(long delayMs) {
        if(!active||preloadPending) return;
        preloadPending=true;
        ui.postDelayed(preloadOnce,delayMs);
    }

    @Override protected void onScrollChanged(int x,int y,int oldX,int oldY) {
        super.onScrollChanged(x,y,oldX,oldY);
        requestPreload(90);
        reportLayers();
    }

    /*
     * Self-check: how many descendants currently force their own hardware layer.
     *
     * The rails deliberately keep their 3D transforms, so this number is expected to be nonzero
     * (one layer per posed card). It is logged so a future change that silently adds or removes
     * layers shows up in logcat instead of as "feels smoother".
     */
    private long layerStatAt;
    private int layerStatMax;
    private void reportLayers() {
        long now=android.os.SystemClock.uptimeMillis();
        if(now-layerStatAt<1000L)return;
        layerStatAt=now;
        int layers=countLayers(this,0);
        if(layers>layerStatMax)layerStatMax=layers;
        android.util.Log.i("PocketHome","scroll layers: now=" + layers
                + " max=" + layerStatMax + " scrollY=" + getScrollY());
        layerStatMax=layers;
    }
    private static int countLayers(View view,int depth) {
        if(depth>64||view==null||view.getVisibility()!=VISIBLE)return 0;
        int count=0;
        if(view.getRotationY()!=0f||view.getRotationX()!=0f||view.getTranslationZ()!=0f)count++;
        if(view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group=(android.view.ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++)count+=countLayers(group.getChildAt(i),depth+1);
        }
        return count;
    }

    /** Geometry lives here; fonts/material and per-component overrides stay in UiStyle. */
    void applyStyle() {
        StyleTokens s = Theme.get().style;
        setBackgroundColor(Ui.pageSurface());
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) hero.getLayoutParams();
        int height = Ui.dp(host.ctx(), finite(s.heroHeight, 160f, 1000f)) + Ui.statusBar(host.ctx());
        if (LayoutConfig.isTv(host.ctx())) {
            // A saved style can carry a phone-sized hero; on a TV it pushes the first row of
            // content under the focus strip. Size it from the panel instead.
            height = Ui.dp(host.ctx(), LayoutConfig.tvHeroHeightDp(host.ctx())) + Ui.statusBar(host.ctx());
        }
        if (lp.height != height) { lp.height = height; hero.setLayoutParams(lp); }
        hero.applyStyle();
        sections.setBackgroundColor(Ui.contentSurface());
        // 电视上底部导航更高，多留一截，最后一行才不会压在导航按钮下面。
        sections.setPadding(0,0,0,UiStyle.navBottomSpace(host.ctx())+gap(LayoutConfig.isTv(host.ctx())?46:12));
        String key = s.pagePadding+":"+s.spacingScale+":"+s.cardGap+":"+s.posterWidth+":"+s.libraryPosterWidth+":"+s.posterAspect
                +":"+s.libraryCardWidth+":"+s.libraryCardHeight+":"+s.libraryMotion+":"+s.libraryStackOffset
                +":"+s.libraryStackLift+":"+s.libraryStackTilt+":"+s.showLibraryNames+":"+s.showLibraryRows
                +":"+s.showResume+":"+s.showLibraries+":"+s.showPosterTitles+":"+s.libraryPreviewCount;
        if (!key.equals(layoutKey)) {
            layoutKey = key;
            if (renderedServer != null) renderSections();
        }
        for(int i=0;i<sections.getChildCount();i++)if(sections.getChildAt(i) instanceof EmptyStateView)((EmptyStateView)sections.getChildAt(i)).applyStyle();
        UiStyle.applyTree(this, "home");
    }

    /** Views that exist on every server but never hold media on their own. */
    private static boolean emptyShelf(JSONObject view) {
        String type=view==null?"":view.optString("CollectionType","").trim().toLowerCase(Locale.US);
        if("playlists".equals(type)) return true;
        String name=view==null?"":view.optString("Name","").trim();
        return "播放列表".equals(name)||"playlist".equalsIgnoreCase(name)||"library".equalsIgnoreCase(name);
    }

    private static float finite(float value, float min, float max) {
        if (Float.isNaN(value) || Float.isInfinite(value)) return min;
        return Math.max(min, Math.min(max, value));
    }

    /** Called when the host activity pauses: no trailer audio may keep running. */
    void pauseHero() { hero.pauseTrailer(); }

    void resumeHero() { if (active && isShown()) hero.resumeTrailer(); }

    /**
     * Warm the trailer for upcoming slides in the background. Doing it only when a slide is
     * shown meant a visible pause; a couple of slides of look-ahead hides the lookup entirely.
     */
    private final java.util.Set<String> warmed = java.util.Collections.synchronizedSet(new java.util.HashSet<>());
    private void warmTrailers(Server server, List<HeroPager.Slide> slides, int from, int count) {
        if (!prefsTrailers(host.ctx()) || slides.isEmpty()) return;
        for (int i = 1; i <= count; i++) {
            final HeroPager.Slide slide = slides.get((from + i) % slides.size());
            if (slide == null || slide.id.isEmpty() || !warmed.add(slide.id)) continue;
            final Server srv = server;
            new Thread(() -> {
                try {
                    String name = slide.seriesName == null || slide.seriesName.isEmpty()
                            ? slide.title : slide.seriesName;
                    String url = DoubanTrailer.find(host.ctx().getApplicationContext(), name);
                    if (url.isEmpty() && slide.title != null && !slide.title.equals(name)) {
                        DoubanTrailer.find(host.ctx().getApplicationContext(), slide.title);
                    }
                    if (url.isEmpty()) warmed.remove(slide.id);   // allow a retry later
                    android.util.Log.i("EP_HERO", "warm \"" + name + "\": " + (url.isEmpty() ? "(none)" : "ok"));
                } catch (Throwable ignored) {}
            }, "hero-warm").start();
        }
    }

    private int pagePad() { return Math.max(0, Ui.pagePad(host.ctx())); }

    /** Home carousel mode: covers (default) or trailers, mirroring the reference client. */
    static boolean prefsTrailers(android.content.Context c) {
        return c.getSharedPreferences("player_prefs", android.content.Context.MODE_PRIVATE)
                .getBoolean("hero_trailers", true);
    }
    static void setPrefsTrailers(android.content.Context c, boolean on) {
        c.getSharedPreferences("player_prefs", android.content.Context.MODE_PRIVATE)
                .edit().putBoolean("hero_trailers", on).apply();
    }

    /** 预告片静音：默认开——首页只是背景，出声会干扰正在看别的页面。 */
    static boolean prefsTrailersMuted(android.content.Context c) {
        return c.getSharedPreferences("player_prefs", android.content.Context.MODE_PRIVATE)
                .getBoolean("hero_trailers_muted", true);
    }
    static void setPrefsTrailersMuted(android.content.Context c, boolean on) {
        c.getSharedPreferences("player_prefs", android.content.Context.MODE_PRIVATE)
                .edit().putBoolean("hero_trailers_muted", on).apply();
    }
    private int gap(float value) { return Ui.gap(host.ctx(), value); }
    private int cardGap() { return gap(finite(Theme.get().style.cardGap, 0f, 60f)); }

    /**
     * Cache first, network second. Whatever was painted last time is shown at
     * once, then the live fetch replaces it (or silently leaves it alone when
     * the server is unreachable).
     */
    void reload() {
        final int token = ++loadToken;

        List<Server> servers = host.store().servers();
        if (servers.isEmpty()) {
            clearAccount();
            hero.setSlides(null);
            sections.addView(emptyBlock("还没有配置服务器", null, null));
            return;
        }

        final Server s = pickServer(servers);
        if (s == null || s.token == null || s.token.isEmpty()) {
            clearAccount();
            hero.setSlides(null);
            sections.addView(emptyBlock("这个服务器还没有登录", "换个服务器", v -> host.openServerSwitcher()));
            return;
        }

        if(!ResumeData.accountKey(s).equals(renderedAccount)) {
            renderedServer=null;renderedAccount=ResumeData.accountKey(s);
            resumeItems.clear();libraryItems.clear();contentKey="";heroKey="";
            previews.clear();previewHosts.clear();previewCounts.clear();loadingLibraries.clear();previewFailures.clear();
            libraryGeneration++;sections.removeAllViews();hero.setSlides(null);scrollTo(0,0);
        }
        final JSONObject cached = HomeCache.read(host.ctx(), s);
        final boolean hadCache = cached != null || renderedServer!=null;
        if (cached!=null) {
            applyHome(s, cached.optJSONObject("resume"), cached.optJSONObject("views"), cached.optJSONObject("rated"));
        } else if(!hadCache) {
            sections.addView(loadingBlock());
        }

        new Thread(() -> {
            JSONObject resume = null, views = null, rated = null;
            try { resume = EmbyApi.resume(s, 24); } catch (Exception ignored) {}
            if(ResumeData.valid(resume)) {
                final JSONObject early=HomeCache.mergeWrite(host.ctx(),s,resume,null,null);
                ui.post(() -> {
                    if(token==loadToken) applyHome(s,early.optJSONObject("resume"),early.optJSONObject("views"),early.optJSONObject("rated"));
                });
            }
            try { views = EmbyApi.views(s); } catch (Exception ignored) {}
            try {
                rated = RecommendationData.fetch(s,views);
            } catch (Exception ignored) {}

            final boolean fresh=ResumeData.valid(resume)||ResumeData.valid(views)||ResumeData.valid(rated);
            final JSONObject merged=HomeCache.mergeWrite(host.ctx(),s,resume,views,rated);
            final JSONObject fr=merged.optJSONObject("resume"),fv=merged.optJSONObject("views"),fq=merged.optJSONObject("rated");
            ui.post(() -> {
                if (token != loadToken) return;
                if (!fresh) {
                    // Offline: keep the cached shelf instead of showing an empty state.
                    if (!hadCache) {
                        hero.setSlides(null);
                        sections.removeAllViews();
                        sections.addView(emptyBlock("读取失败，检查网络或服务器地址", "重试", v -> reload()));
                    }
                    return;
                }
                applyHome(s, fr, fv, fq);
            });
        }, "home-load").start();
    }

    private void clearAccount() {
        renderedServer=null;renderedAccount="";contentKey="";heroKey="";
        resumeItems.clear();libraryItems.clear();sections.removeAllViews();
        previews.clear();previewHosts.clear();previewCounts.clear();loadingLibraries.clear();previewFailures.clear();
        libraryGeneration++;
    }

    /** The store remembers the last used server; fall back to the first. */
    private Server pickServer(List<Server> servers) {
        try {
            String last = host.store().setting("last_server_id", "");
            for (Server s : servers) if (s.id.equals(last)) return s;
        } catch (Exception ignored) {}
        return servers.get(0);
    }

    private List<JSONObject> itemsOf(JSONObject resp) {
        List<JSONObject> out = new ArrayList<>();
        if (resp == null) return out;
        JSONObject j = resp.optJSONObject("json");
        if (j == null) return out;
        JSONArray a = j.optJSONArray("Items");
        if (a == null) return out;
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null) out.add(o);
        }
        return out;
    }

    private void applyHome(Server s, JSONObject resumeResp, JSONObject viewsResp, JSONObject ratedResp) {
        Context c = host.ctx();
        final int keepScroll = getScrollY();

        List<JSONObject> resume = itemsOf(resumeResp);
        List<JSONObject> rated = RecommendationData.select(ratedResp,5);
        List<JSONObject> allViews = itemsOf(viewsResp);
        // Every Emby account carries an empty "播放列表" (and sometimes a bare LIBRARY)
        // view. A row that can never hold a poster is just a dead heading, so it is
        // dropped here - one place, before both the shelf and the preview fetches.
        List<JSONObject> libs = new ArrayList<>();
        for(JSONObject view:allViews) if(!emptyShelf(view)) libs.add(view);

        if (resume.isEmpty() && rated.isEmpty() && libs.isEmpty()) {
            hero.setSlides(null);
            renderedServer = null;
            contentKey = "";
            sections.removeAllViews();
            sections.addView(emptyBlock("这个服务器还没有可显示的内容", null, null));
            return;
        }

        // A refresh that brought back the same shelf must not rebuild every card:
        // that would restart the carousel and re-decode the posters for nothing.
        final String key = shelfKey(s, resume, rated, libs);
        if (key.equals(contentKey)) { renderedServer = s; return; }
        contentKey = key;
        sections.removeAllViews();

        // Ordered server Suggestions only; no resume/rating/random/local curated substitutes.
        Map<String,String> headers=new LinkedHashMap<>();
        try {headers.put("X-Emby-Authorization",EmbyApi.authHeader(s));}catch(Exception ignored){}
        List<HeroPager.Slide> slides=new ArrayList<>();
        for(JSONObject item:rated) slides.add(slideOf(s,item,headers,false));
        StringBuilder heroSignature=new StringBuilder(ResumeData.accountKey(s));
        for(HeroPager.Slide slide:slides) heroSignature.append('|').append(slide.id).append(':').append(slide.imgUrl).append(':').append(slide.logoUrl).append(':').append(slide.title).append(':').append(slide.desc).append(':').append(slide.meta).append(':').append(slide.rating);
        if(!heroSignature.toString().equals(heroKey)) {heroKey=heroSignature.toString();hero.setSlides(slides);}
        // Trailer carousel: resolve each slide's RemoteTrailers lazily, on a worker thread.
        hero.setTrailerResolver((slide, done) -> new Thread(() -> {
            String url = "";
            try {
                Server live = PocketApp.store().server(s.id);
                org.json.JSONObject detail = EmbyApi.itemDetail(live == null ? s : live, slide.id);
                org.json.JSONObject json = detail == null ? null : detail.optJSONObject("json");
                org.json.JSONArray list = json == null ? null : json.optJSONArray("RemoteTrailers");
                String youtube = "";
                for (int i = 0; list != null && i < list.length(); i++) {
                    org.json.JSONObject row = list.optJSONObject(i);
                    String candidate = row == null || row.isNull("Url") ? "" : row.optString("Url", "");
                    String lower = candidate.toLowerCase(java.util.Locale.ROOT);
                    if (lower.contains(".mp4") || lower.contains(".m3u8") || lower.contains(".m4v")
                            || lower.contains(".webm") || lower.contains(".mkv") || lower.contains(".mov")
                            || lower.contains("/videos/") || lower.contains("format=mp4")
                            || lower.contains("/trailer") || lower.contains("/trailers/")) {
                        url = candidate; break;
                    }
                    // A YouTube page cannot feed ExoPlayer, but the hero plays it in a WebView
                    // exactly like a browser would, so keep the first one as a candidate.
                    if (youtube.isEmpty()
                            && (lower.contains("youtube.com") || lower.contains("youtu.be"))) {
                        youtube = candidate;
                    }
                }
                if (url.isEmpty()) url = youtube;
            } catch (Throwable ignored) {}
            // Nothing playable from the server (usually a YouTube watch page): search by title.
            String result = url;
            if (result.isEmpty()) {
                // Nothing on the server at all: search YouTube, which covers far more shows
                // than Douban and plays in the WebView layer.
                String series = slide.seriesName == null || slide.seriesName.isEmpty()
                        ? slide.title : slide.seriesName;
                try {
                    result = YouTubeTrailer.find(host.ctx().getApplicationContext(), series);
                } catch (Throwable ignored) {}
            }
            if (result.isEmpty()) {
                try {
                    result = DoubanTrailer.find(host.ctx().getApplicationContext(),
                            slide.title);
                    if (result.isEmpty()) result = DoubanTrailer.find(host.ctx().getApplicationContext(), slide.title);
                } catch (Throwable ignored) {}
            }
            android.util.Log.i("EP_HERO", "trailer for \"" + slide.title + "\": "
                    + (result.isEmpty() ? "(none)" : result));
            final String found = result;
            ui.post(() -> done.onUrl(found));
        }, "hero-trailer").start());
        hero.setTrailerMode(prefsTrailers(c));
        hero.setTrailerMuted(prefsTrailersMuted(c));
        warmTrailers(s, slides, 0, 3);
        renderedServer = s;
        // Filter locally as well: some servers ignore the resume reset for episodes and keep
        // returning them, which made "移除" look like it did nothing.
        List<JSONObject> visible = new ArrayList<>();
        for (JSONObject o : resume) {
            String id = o == null ? "" : o.optString("Id", "");
            if (!ResumeHidden.hidden(host.ctx(), s, id)) visible.add(o);
        }
        resume = visible;
        resumeItems = resume;
        libraryItems = libs;
        renderSections();
        applyStyle();
        if (keepScroll > 0) post(() -> scrollTo(0, keepScroll));
    }

    /** Identity of what the page is showing; cheap enough to run on every reply. */
    private static String shelfKey(Server s, List<JSONObject> resume, List<JSONObject> rated,
                                     List<JSONObject> libs) {
        StringBuilder b = new StringBuilder(128);
        b.append(s.id).append('|').append(s.userId).append('|');
        for (JSONObject o : libs) b.append(o.optString("Id", "")).append(',');
        b.append('|');
        for (JSONObject o : resume) {
            b.append(o.optString("Id", "")).append(':');
            JSONObject ud = o.optJSONObject("UserData");
            b.append(ud == null ? 0L : ud.optLong("PlaybackPositionTicks", 0L)).append(',');
        }
        b.append('|');
        for (JSONObject o : rated) {
            b.append(o.optString("Id", "")).append(':').append(o.optString("Name", ""))
                    .append(':').append(RecommendationData.artTag(o,"Backdrop"))
                    .append(':').append(RecommendationData.artTag(o,"Primary"))
                    .append(':').append(RecommendationData.artTag(o,"Logo"))
                    .append(':').append(o.optString("Overview", ""))
                    .append(':').append(o.optString("ProductionYear", ""))
                    .append(':').append(o.optString("CommunityRating", "")).append(',');
        }
        return b.toString();
    }

    /** Reflow cached UI only. Every library has one ordered deck entry and one optional rail. */
    private void renderSections() {
        if(renderedServer==null)return;
        Context c=host.ctx();StyleTokens style=Theme.get().style;
        final boolean tv=LayoutConfig.isTv(c);
        final Server server=renderedServer;
        sections.removeAllViews();previewHosts.clear();previewCounts.clear();
        // Server-owned resume rail belongs directly beneath recommendations.
        if(!resumeItems.isEmpty()) {
            sections.addView(sectionTitle("继续观看"));
            sections.addView(resumeRailOf(renderedServer,resumeItems));
        }
        if(!tv&&style.showLibraries&&!libraryItems.isEmpty()) {
            sections.addView(sectionTitle("媒体库"));
            // 立体堆叠靠拖动换张，遥控器做不了，电视上一律平铺。
            if(!tv&&prefsLibraryDeck(c)&&style.animations&&"stack".equals(style.libraryMotion)) {
                // 立体堆叠：卡片一叠，最近的一张在前，左右错位 + 抬起，拖动换张、松手回弹。
                final LibraryDeck deck=new LibraryDeck(c);
                libraryDeck=deck;
                List<View> entries=new ArrayList<>();
                for(int i=0;i<libraryItems.size();i++) {
                    final int slot=i;
                    final JSONObject library=libraryItems.get(i);
                    final String deckId=library.optString("Id","");
                    final String deckName=library.optString("Name","媒体库");
                    HomeLibraryCard card=libraryCard(renderedServer,library);
                    card.setOnClickListener(v -> deck.cardClicked(slot,
                            () -> host.openLibrary(renderedServer.id,deckId,deckName)));
                    entries.add(card);
                }
                deck.setCards(entries);
                sections.addView(deck,new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,LinearLayout.LayoutParams.WRAP_CONTENT));
            } else {
            libraryDeck=null;
            HorizontalScrollView chipScroll=new HorizontalScrollView(c);
            chipScroll.setHorizontalScrollBarEnabled(false);
            chipScroll.setClipToPadding(false);
            LinearLayout chipRow=new LinearLayout(c);
            chipRow.setOrientation(LinearLayout.HORIZONTAL);
            chipRow.setPadding(pagePad(),0,pagePad(),gap(8));
            chipScroll.addView(chipRow,new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT,FrameLayout.LayoutParams.WRAP_CONTENT));
            int cardW=Ui.dp(c,tv?196:184);
            int cardH=Ui.dp(c,tv?110:104);
            int rad=Ui.dp(c,tv?20:16);
            for(int i=0;i<libraryItems.size();i++) {
                final JSONObject library=libraryItems.get(i);
                final String libId=library.optString("Id","");
                final String libName=library.optString("Name","媒体库");
                LinearLayout itemCol=new LinearLayout(c);
                itemCol.setOrientation(LinearLayout.VERTICAL);
                FrameLayout card=new FrameLayout(c);
                card.setBackground(Ui.roundStroke(Ui.CARD,rad,Math.max(1,Ui.dp(c,0.7f)),Ui.alpha(Ui.TEXT,0.10f)));
                card.setClipToOutline(true);
                ImageView art=new ImageView(c);
                art.setScaleType(ImageView.ScaleType.CENTER_CROP);
                card.addView(art,new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,FrameLayout.LayoutParams.MATCH_PARENT));
                String tag=imageTag(library,"Primary");
                if(tag.isEmpty()) tag=imageTag(library,"Backdrop");
                if(tag.isEmpty()) tag=imageTag(library,"Thumb");
                if(!tag.isEmpty()) {
                    String imgType=!imageTag(library,"Primary").isEmpty()?"Primary":!imageTag(library,"Backdrop").isEmpty()?"Backdrop":"Thumb";
                    Map<String,String> headers=new LinkedHashMap<>();
                    try {headers.put("X-Emby-Authorization",EmbyApi.authHeader(server));}catch(Exception ignored){}
                    ImgLoader.load(EmbyApi.imageUrl(server,libId,imgType,tag,480),headers,cardW,art);
                }
                itemCol.addView(card,new LinearLayout.LayoutParams(cardW,cardH));
                TextView label=new TextView(c);
                label.setText(libName);
                label.setTextSize(13.5f);
                label.setTextColor(Ui.TEXT);
                label.setTypeface(null,Typeface.BOLD);
                label.setSingleLine(true);
                label.setEllipsize(TextUtils.TruncateAt.END);
                label.setGravity(Gravity.CENTER);
                label.setIncludeFontPadding(false);
                UiStyle.role(label,"home.libraryName");
                LinearLayout.LayoutParams llp=new LinearLayout.LayoutParams(cardW,LinearLayout.LayoutParams.WRAP_CONTENT);
                llp.topMargin=gap(7);
                itemCol.addView(label,llp);
                itemCol.setOnClickListener(v -> host.openLibrary(server.id,libId,libName));
                itemCol.setOnTouchListener((v, e) -> {
                    if (!Theme.get().style.animations) return false;
                    int act = e.getActionMasked();
                    if (act == android.view.MotionEvent.ACTION_DOWN) {
                        v.animate().cancel();
                        v.animate().scaleX(0.97f).scaleY(0.97f).setDuration(120)
                                .setInterpolator(new android.view.animation.PathInterpolator(0.23f, 1f, 0.32f, 1f)).start();
                    } else if (act == android.view.MotionEvent.ACTION_UP || act == android.view.MotionEvent.ACTION_CANCEL) {
                        v.animate().cancel();
                        v.animate().scaleX(1f).scaleY(1f).setDuration(160)
                                .setInterpolator(new android.view.animation.PathInterpolator(0.23f, 1f, 0.32f, 1f)).start();
                    }
                    return false;
                });
                LinearLayout.LayoutParams clp=new LinearLayout.LayoutParams(cardW,LinearLayout.LayoutParams.WRAP_CONTENT);
                if(i<libraryItems.size()-1) clp.rightMargin=Ui.dp(c,12);
                Ui.tvFocus(itemCol,tv);
                chipRow.addView(itemCol,clp);
            }
            sections.addView(chipScroll);
            libraryDeck=null;
            }
        }
        if(tv) {
            addDiscoverRow("最近添加", "DateCreated", "Movie,Series");
            addDiscoverRow("高分推荐", "CommunityRating,SortName", "Movie,Series");
            addDiscoverRow("最新剧集", "DateCreated", "Series");
        }
        if(style.showLibraryRows) {
            for(JSONObject library:libraryItems) {
                String id=library.optString("Id","");if(id.isEmpty())continue;
                addLibraryRow(library);
            }
        }
        View tail=new View(c);sections.addView(tail,new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,Ui.dp(c,tv?150:22)));
        UiStyle.applyTree(sections,"home");
        ui.removeCallbacks(preloadOnce);preloadPending=false;requestPreload(0);
    }

    /** 媒体库：立体堆叠货架（2.36.x 那版）还是平铺卡片。 */
    static boolean prefsLibraryDeck(android.content.Context c) {
        return c.getSharedPreferences("player_prefs", android.content.Context.MODE_PRIVATE)
                .getBoolean("library_deck", true);
    }
    static void setPrefsLibraryDeck(android.content.Context c, boolean on) {
        c.getSharedPreferences("player_prefs", android.content.Context.MODE_PRIVATE)
                .edit().putBoolean("library_deck", on).apply();
    }

    /** 继续观看的两种滑动手感：3D 立体卡片（2.36.x 那版）或平铺拖动。 */
    static boolean prefsResumeDepth(android.content.Context c) {
        return c.getSharedPreferences("player_prefs", android.content.Context.MODE_PRIVATE)
                .getBoolean("resume_depth", true);
    }
    static void setPrefsResumeDepth(android.content.Context c, boolean on) {
        c.getSharedPreferences("player_prefs", android.content.Context.MODE_PRIVATE)
                .edit().putBoolean("resume_depth", on).apply();
    }

    private View resumeRailOf(final Server server,List<JSONObject> items) {
        Context c=host.ctx();
        int screen=c.getResources().getDisplayMetrics().widthPixels;
        final boolean tv=LayoutConfig.isTv(c);
        // 128dp 左栏 + 58dp 安全边之后，196dp 卡一行只放得下 3 张；
        // 放第 4 张会被屏幕右缘切掉一半，违反 TV-OV。
        final int shown=tv?Math.min(items.size(),3):items.size();
        int cardWidth=tv?Ui.dp(c,196)
                :Math.max(Ui.dp(c,160),Math.min(Ui.dp(c,220),Math.round((screen-pagePad()*2)*.56f)));
        // 立体货架要靠左右拖动换卡，遥控器没有这个手势，电视上强制平铺。
        if (!tv&&prefsResumeDepth(c) && Theme.get().style.animations) {
            // 立体货架：中间一张正面全尺寸，左右按距离绕 Y 轴侧立，松手吸附到最近一张。
            ResumeRail rail=new ResumeRail(c);
            List<View> cards=new ArrayList<>();
            for (int i=0;i<shown;i++) cards.add(resumeCard(server,items.get(i),cardWidth,rail));
            rail.setCards(cards,cardWidth);
            return rail;
        }
        HorizontalScrollView sc=new HorizontalScrollView(c);
        sc.setHorizontalScrollBarEnabled(false);
        sc.setClipToPadding(false);
        LinearLayout strip=new LinearLayout(c);
        strip.setOrientation(LinearLayout.HORIZONTAL);
        strip.setPadding(pagePad(),0,pagePad(),gap(4));
        sc.addView(strip,new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,FrameLayout.LayoutParams.WRAP_CONTENT));
        for(int i=0;i<shown;i++) {
            View card=resumeCard(server,items.get(i),cardWidth,null);
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(cardWidth,LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.rightMargin=i==shown-1?0:cardGap();
            strip.addView(card,lp);
        }
        return sc;
    }

    private View resumeCard(final Server server,final JSONObject item,int width,final ResumeRail rail) {
        Context c=host.ctx();
        final String id=item.optString("Id","");
        final long ticks=ResumeData.ticks(item);
        LinearLayout card=new LinearLayout(c);card.setOrientation(LinearLayout.VERTICAL);
        FrameLayout picture=new FrameLayout(c);
        picture.setBackground(Ui.round(Ui.CARD,Ui.dp(c,Theme.get().style.cardRadius)));
        picture.setClipToOutline(true);
        UiStyle.role(picture,"home.resumeCard");
        card.addView(picture,new LinearLayout.LayoutParams(width,Math.round(width*9f/16f)));
        ImageView image=new ImageView(c);image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        picture.addView(image,new FrameLayout.LayoutParams(-1,-1));
        ResumeData.ImageRef ref=ResumeData.image(item);
        Map<String,String> headers=new LinkedHashMap<>();
        try {headers.put("X-Emby-Authorization",EmbyApi.authHeader(server));}catch(Exception ignored){}
        if(!ref.tag.isEmpty()) ImgLoader.load(EmbyApi.imageUrl(server,ref.id,ref.type,ref.tag,640),headers,width,image);
        float pct=ResumeData.fraction(item);
        long runtimeTicks=item.optLong("RunTimeTicks",0);
        if(pct>0) {
            FrameLayout track=new FrameLayout(c);track.setBackgroundColor(0x44FFFFFF);
            View fill=new View(c);fill.setBackgroundColor(Ui.ACCENT);
            track.addView(fill,new FrameLayout.LayoutParams(0,-1));
            picture.addView(track,new FrameLayout.LayoutParams(-1,Ui.dp(c,3),Gravity.BOTTOM));
            track.post(() -> {FrameLayout.LayoutParams p=(FrameLayout.LayoutParams)fill.getLayoutParams();
                p.width=Math.round(track.getWidth()*pct);fill.setLayoutParams(p);});
        }
        if(runtimeTicks>0&&ticks>0) {
            long leftMin=Math.max(1L,(runtimeTicks-ticks)/600_000_000L);
            TextView badge=new TextView(c);
            badge.setText("剩 "+leftMin+"m");
            badge.setTextSize(10f);
            badge.setTextColor(0xFFF3F5FA);
            badge.setTypeface(null,Typeface.BOLD);
            badge.setIncludeFontPadding(false);
            badge.setPadding(Ui.dp(c,7),Ui.dp(c,3),Ui.dp(c,7),Ui.dp(c,3));
            badge.setBackground(Ui.round(0xA60D0E12,Ui.dp(c,6)));
            FrameLayout.LayoutParams blp=new FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM|Gravity.END);
            blp.setMargins(0,0,Ui.dp(c,8),Ui.dp(c,pct>0?9:7));
            UiStyle.protect(badge);
            picture.addView(badge,blp);
        }
        TextView title=new TextView(c);title.setText(ResumeData.title(item));
        title.setTextColor(Ui.TEXT);title.setTextSize(14);title.setTypeface(null,Typeface.BOLD);
        title.setSingleLine(true);title.setEllipsize(TextUtils.TruncateAt.END);title.setGravity(Gravity.START);
        title.setShadowLayer(Ui.dp(c,3),0,Ui.dp(c,1),0xA0000000);UiStyle.role(title,"home.resumeTitle");
        LinearLayout.LayoutParams tlp=new LinearLayout.LayoutParams(-1,-2);tlp.topMargin=gap(7);card.addView(title,tlp);
        TextView episode=new TextView(c);episode.setText(ResumeData.subtitle(item));
        episode.setTextColor(Ui.TEXT_DIM);episode.setTextSize(12);episode.setSingleLine(true);
        episode.setEllipsize(TextUtils.TruncateAt.END);episode.setGravity(Gravity.START);
        UiStyle.role(episode,"home.resumeCaption");
        // 电视上一行大标题已经说明是哪一集；再挂一行副标题会把整行推出可视区，
        // 卡片底部正好压在底部导航上。
        if(LayoutConfig.isTv(c)) episode.setVisibility(View.GONE);
        LinearLayout.LayoutParams elp=new LinearLayout.LayoutParams(-1,-2);elp.topMargin=gap(3);card.addView(episode,elp);
        card.setContentDescription(ResumeData.title(item)+"，"+ResumeData.subtitle(item)+"，点击继续播放");
        // Tap opens the detail page; playing straight from the shelf made it impossible to
        // pick a source, an episode or a track first.
        final String seriesId=item.optString("SeriesId","");
        final String seasonId=item.optString("SeasonId","");
        card.setOnClickListener(v -> {
            if(rail!=null&&!rail.canActivate())return;
            Runnable open=() -> {
                if(seriesId.isEmpty()) host.openItem(server.id,id,displayTitle(item));
                else host.openSeries(server.id,seriesId,ResumeData.title(item),seasonId,id);
            };
            if(rail!=null) rail.cardClicked(card,open); else open.run();
        });
        // Long press offers the three shelf actions, same set the reference client shows.
        card.setOnLongClickListener(v -> {
            if(rail!=null&&!rail.canActivate()) return false;
            showResumeMenu(server,item);
            return true;
        });
        Ui.tvFocus(card,LayoutConfig.isTv(c));
        return card;
    }

    /**
     * Long-press menu of the Continue Watching shelf: drop it from the shelf, add it to
     * favourites, or mark it played. All three end in the same place - a fresh reload of
     * this shelf - so the row disappears (or the star fills) without a manual refresh.
     */
    private void showResumeMenu(final Server server, final JSONObject item) {
        final String id = item.optString("Id", "");
        if (id.isEmpty()) return;
        final String name = ResumeData.title(item);
        final JSONObject userData = item.optJSONObject("UserData");
        final boolean fav = userData != null && userData.optBoolean("IsFavorite", false);
        String[] actions = {
                "从最近播放中移除",
                fav ? "取消收藏" : "添加到收藏",
                "标记为已播放"
        };
        GlassSheet.showItems(host.ctx(), name, ResumeData.subtitle(item), actions, which -> {
            final Server target = EmbyApi.playbackServer(server);
            if (target == null) return;
            if (which == 0) {
                new Thread(() -> {
                    // Hide immediately: the server may refuse or ignore this for
                    // episodes, and the shelf must still lose the row.
                    ResumeHidden.hide(host.ctx().getApplicationContext(), target, id);
                    String seriesId = item.optString("SeriesId", "");
                    String seasonId = item.optString("SeasonId", "");
                    boolean ok = EmbyApi.clearResume(target, id);
                    // 父级只清续播位置：继续观看是按 series 推导的，不清就还会回来
                    if (!seriesId.isEmpty()) EmbyApi.clearPosition(target, seriesId);
                    if (!seasonId.isEmpty()) EmbyApi.clearPosition(target, seasonId);
                    final boolean cleared = ok;
                    ui.post(() -> {
                        toast("已从最近播放中移除");
                        dropCache(target);
                        reload();
                        if (!cleared) android.util.Log.i("EP_RESUME", "server kept the entry; hidden locally");
                    });
                }, "resume-clear").start();
            } else if (which == 1) {
                new Thread(() -> {
                    EmbyApi.setFavorite(target, id, !fav);
                    ui.post(() -> {
                        toast(!fav ? "已添加到收藏" : "已取消收藏");
                        dropCache(target);
                        reload();
                    });
                }, "resume-fav").start();
            } else {
                new Thread(() -> {
                    EmbyApi.setPlayed(target, id, true);
                    ui.post(() -> {
                        toast("已标记为已播放");
                        dropCache(target);
                        reload();
                    });
                }, "resume-played").start();
            }
        });
    }

    private void toast(String text) {
        android.widget.Toast.makeText(host.ctx(), text, android.widget.Toast.LENGTH_SHORT).show();
    }

    /**
     * Forget the cached shelf of one server before refreshing it.
     *
     * reload() paints the cache first, so without this the row we just removed would
     * reappear for a moment and then vanish again when the live reply lands.
     */
    private void dropCache(Server server) {
        try {
            java.io.File f = HomeCache.file(host.ctx(), server);
            if (f != null && f.exists()) f.delete();
        } catch (Throwable ignored) {}
    }

    private LinearLayout.LayoutParams weighted(int slot, int columns) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        int gap = cardGap();
        lp.leftMargin = slot == 0 ? 0 : gap / 2;
        lp.rightMargin = slot == columns - 1 ? 0 : gap - gap / 2;
        return lp;
    }

    private HeroPager.Slide slideOf(Server s, JSONObject it, Map<String, String> headers, boolean fromResume) {
        HeroPager.Slide sl = new HeroPager.Slide();
        sl.sid = s.id;
        sl.serverName=ServerLabels.displayName(s);
        sl.id = it.optString("Id", "");
        sl.title = displayTitle(it);
        sl.seriesName = it.optString("SeriesName", "");
        sl.desc = it.optString("Overview", "");

        String type = it.optString("Type", "");
        sl.kind = fromResume ? "继续观看" : ("Series".equals(type) ? "剧集" : "电影");

        StringBuilder meta=new StringBuilder();
        String year=it.optString("ProductionYear","");
        if(!year.isEmpty()&&!"0".equals(year))meta.append(year);
        JSONArray genres=it.optJSONArray("Genres");
        String genre=genres!=null&&genres.length()>0?genres.optString(0,""):"Series".equals(type)?"剧集":"电影";
        if(!genre.isEmpty()) {if(meta.length()>0)meta.append(" · ");meta.append(genre);}
        double score=it.optDouble("CommunityRating",0);
        sl.rating=score>0?String.format(java.util.Locale.US,"%.1f",score):"";
        if(fromResume) {
            long total=it.optLong("RunTimeTicks",0);JSONObject data=it.optJSONObject("UserData");
            long played=data==null?0:data.optLong("PlaybackPositionTicks",0);
            if(total>0) {if(meta.length()>0)meta.append(" · ");meta.append("剩余 ").append(Math.max(0,(total-played)/600_000_000L)).append(" 分钟");}
        }
        sl.meta=meta.toString();

        if (fromResume) {
            JSONObject ud = it.optJSONObject("UserData");
            long played = ud == null ? 0 : ud.optLong("PlaybackPositionTicks", 0);
            long total = it.optLong("RunTimeTicks", 0);
            sl.progress = total > 0 ? (float) (played * 100.0 / total) : 0f;
            sl.playLabel = "继续播放";
            sl.tag = it;
        } else {
            sl.playLabel = "播放";
        }

        String tag = RecommendationData.artTag(it, "Backdrop");
        if (!tag.isEmpty()) sl.imgUrl = EmbyApi.imageUrl(s, sl.id, "Backdrop", tag, 1080);
        else {
            String ptag = imageTag(it, "Primary");
            if (!ptag.isEmpty()) sl.imgUrl = EmbyApi.imageUrl(s, sl.id, "Primary", ptag, 1080);
        }
        String logoTag=RecommendationData.artTag(it,"Logo");
        if(!logoTag.isEmpty()) sl.logoUrl=EmbyApi.imageUrl(s,sl.id,"Logo",logoTag,800);
        sl.headers = headers;
        return sl;
    }

    private static String imageTag(JSONObject it, String type) {
        JSONObject tags = it.optJSONObject("ImageTags");
        if (tags == null) return "";
        return tags.optString(type, "");
    }

    static String displayTitle(JSONObject it) {
        String name = it.optString("Name", "");
        String series = it.optString("SeriesName", "");
        int idx = it.optInt("IndexNumber", 0);
        if (!series.isEmpty() && idx > 0) return series + " 第" + idx + "集";
        return name;
    }

    // ------------------------------------------------------------ widgets

    private View sectionTitle(String text) {
        Context c = host.ctx();
        boolean day = Theme.get().day;
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextColor(Ui.TEXT);
        t.setTextSize(18);
        t.setTypeface(null, Typeface.BOLD);
        if (!day || Ui.hasWallpaper()) {
            t.setShadowLayer(Ui.dp(c, day ? 2f : 5f), 0f, Ui.dp(c, 1f), day ? 0x44FFFFFF : 0xB0000000);
        }
        UiStyle.role(t, "home.sectionTitle");
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = pagePad();
        lp.rightMargin = pagePad();
        lp.topMargin = gap(LayoutConfig.isTv(c) ? 8 : 18);
        lp.bottomMargin = cardGap();
        t.setLayoutParams(lp);
        return t;
    }

    private View railOf(Server s,List<JSONObject> items) { return railOf(s,items,false); }
    private View railOf(Server s, List<JSONObject> items,boolean libraryRow) {
        Context c = host.ctx();
        HorizontalScrollView sc = new HorizontalScrollView(c);
        sc.setHorizontalScrollBarEnabled(false);
        sc.setClipToPadding(false);
        LinearLayout strip = new LinearLayout(c);
        strip.setOrientation(LinearLayout.HORIZONTAL);
        strip.setPadding(pagePad(), 0, pagePad(), 0);
        sc.addView(strip, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT));

        for (int i = 0; i < items.size(); i++) {
            View card = cardOf(s, items.get(i),libraryRow);
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) card.getLayoutParams();
            lp.rightMargin = i == items.size() - 1 ? 0 : cardGap();
            strip.addView(card, lp);
        }
        return sc;
    }

    private View cardOf(Server s, JSONObject it,boolean libraryRow) {
        Context c = host.ctx();
        StyleTokens style = Theme.get().style;
        float widthDp = finite(libraryRow?(LayoutConfig.isTv(c)?148f:style.libraryPosterWidth):style.posterWidth, 64f, 480f);
        float aspect = finite(style.posterAspect, 0.5f, 2.5f);
        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                Ui.dp(c, widthDp), LinearLayout.LayoutParams.WRAP_CONTENT);
        clp.rightMargin = cardGap();
        col.setLayoutParams(clp);

        final String id = it.optString("Id", "");
        final String title = displayTitle(it);

        FrameLayout poster = new FrameLayout(c);
        poster.setBackground(Ui.roundStroke(Ui.CARD, Ui.dp(c, style.cardRadius), Math.max(1, Ui.dp(c, 0.7f)), Ui.alpha(Ui.TEXT, 0.08f)));
        poster.setClipToOutline(true);
        UiStyle.role(poster, "home.poster");
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                Ui.dp(c, widthDp), Ui.dp(c, widthDp * aspect));
        poster.setLayoutParams(plp);

        ImageView img = new ImageView(c);
        img.setScaleType(ImageView.ScaleType.CENTER_CROP);
        poster.addView(img, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        String tag = imageTag(it, "Primary");
        if (tag.isEmpty()) tag = imageTag(it, "Thumb");
        if (!tag.isEmpty()) {
            String type = imageTag(it, "Primary").isEmpty() ? "Thumb" : "Primary";
            Map<String, String> h = new LinkedHashMap<>();
            try { h.put("X-Emby-Authorization", EmbyApi.authHeader(s)); } catch (Exception ignored) {}
            ImgLoader.load(EmbyApi.imageUrl(s, id, type, tag, 400), h, Ui.dp(c, widthDp), img);
        }

        JSONObject ud = it.optJSONObject("UserData");
        long played = ud == null ? 0 : ud.optLong("PlaybackPositionTicks", 0);
        long total = it.optLong("RunTimeTicks", 0);
        if (played > 0 && total > 0) {
            final View fill = new View(c);
            fill.setBackgroundColor(Ui.ACCENT);
            FrameLayout track = new FrameLayout(c);
            track.setBackgroundColor(0x33FFFFFF);
            track.addView(fill, new FrameLayout.LayoutParams(0, FrameLayout.LayoutParams.MATCH_PARENT));
            FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, Ui.dp(c, 3));
            tlp.gravity = Gravity.BOTTOM;
            poster.addView(track, tlp);
            final float pct = (float) (played * 100.0 / total);
            track.post(() -> {
                FrameLayout.LayoutParams p = (FrameLayout.LayoutParams) fill.getLayoutParams();
                p.width = Math.round(track.getWidth() * (pct / 100f));
                fill.setLayoutParams(p);
            });
        }

        poster.setOnClickListener(v -> host.openItem(s.id, id, title));
        col.addView(poster);

        TextView name = new TextView(c);
        name.setText(title);
        name.setTextColor(Ui.TEXT);
        name.setTextSize(12.5f);
        name.setMaxLines(1);
        name.setEllipsize(TextUtils.TruncateAt.END);
        name.setLineSpacing(Ui.dp(c, 1), 1f);
        name.setVisibility(style.showPosterTitles ? VISIBLE : GONE);
        UiStyle.role(name, "home.caption");
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        nlp.topMargin = gap(7);
        col.addView(name, nlp);
        if(libraryRow) {
            TextView year=new TextView(c);String value=it.optString("ProductionYear","");
            year.setText("0".equals(value)?"":value);year.setTextSize(10);year.setTextColor(Ui.TEXT_MUTE);
            year.setVisibility(style.showPosterTitles?VISIBLE:GONE);UiStyle.role(year,"home.posterYear");
            LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,LinearLayout.LayoutParams.WRAP_CONTENT);
            p.topMargin=gap(3);col.addView(year,p);
        }
        return col;
    }

    private HomeLibraryCard libraryCard(final Server server,final JSONObject library) {
        final String name=library.optString("Name","媒体库"),id=library.optString("Id","");
        final HomeLibraryCard card=new HomeLibraryCard(host.ctx(),name);
        String tag=imageTag(library,"Primary");
        if(!tag.isEmpty()) {
            Map<String,String> headers=new LinkedHashMap<>();
            try {headers.put("X-Emby-Authorization",EmbyApi.authHeader(server));}catch(Exception ignored){}
            ImgLoader.load(EmbyApi.imageUrl(server,id,"Primary",tag,Math.max(640,Ui.dp(host.ctx(),Theme.get().style.libraryCardWidth))),
                    headers,Math.max(320,Ui.dp(host.ctx(),Theme.get().style.libraryCardWidth)),card.image,new ImgLoader.Cb(){
                @Override public void ok(android.graphics.Bitmap bitmap){card.artworkReady();}
                @Override public void fail(){}
            });
        }
        card.setOnClickListener(v -> host.openLibrary(server.id,id,name));
        return card;
    }

    private View emptyBlock(String text, String action, View.OnClickListener click) {
        Context c = host.ctx();
        if(action==null)return new EmptyStateView(c,text,"还没有配置服务器".equals(text)?"请到服务器页右上角添加":"");
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setPadding(pagePad(),gap(28),pagePad(),gap(28));

        TextView t = new TextView(c);
        t.setText(text);
        t.setTextColor(Ui.TEXT_DIM);
        t.setTextSize(13.5f);
        t.setGravity(Gravity.CENTER);
        UiStyle.role(t, "home.body");
        box.addView(t);

        if (action != null) {
            TextView b = new TextView(c);
            b.setText(action);
            b.setTextColor(Ui.TEXT);
            b.setTextSize(13.5f);
            b.setTypeface(null, Typeface.BOLD);
            b.setGravity(Gravity.CENTER);
            int ph = Ui.dp(c, 22), pv = Ui.dp(c, 12);
            b.setPadding(ph, pv, ph, pv);
            GlassButton.apply(b, 999f); UiStyle.materialButton(b);
            b.setOnClickListener(click);
            UiStyle.role(b, "home.button.primary");
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            blp.topMargin = gap(18);
            box.addView(b, blp);
        }
        return box;
    }

    private static final class LibraryPreview {
        final List<JSONObject> items;final int total,requested;final boolean failed;
        LibraryPreview(List<JSONObject> items,int total,int requested,boolean failed) {
            this.items=items;this.total=total;this.requested=requested;this.failed=failed;
        }
    }
    /** TV 首页的「最近添加」分区：Streama 模板里那种按时间滚动的最新内容行。 */
    private void addDiscoverRow(final String heading, final String sortBy, final String types) {
        final Server server=renderedServer;
        if(server==null)return;
        LinearLayout block=new LinearLayout(host.ctx());block.setOrientation(LinearLayout.VERTICAL);
        UiStyle.role(block,"home.latestSection");
        LinearLayout header=new LinearLayout(host.ctx());header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);header.setPadding(pagePad(),gap(22),pagePad(),gap(10));
        TextView title=new TextView(host.ctx());title.setText(heading);title.setTextSize(21);
        title.setTypeface(null,Typeface.BOLD);title.setTextColor(Ui.TEXT);
        UiStyle.role(title,"home.sectionTitle");
        header.addView(title,new LinearLayout.LayoutParams(0,LinearLayout.LayoutParams.WRAP_CONTENT,1f));
        block.addView(header);
        final LinearLayout content=new LinearLayout(host.ctx());content.setOrientation(LinearLayout.VERTICAL);
        block.addView(content,new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,LinearLayout.LayoutParams.WRAP_CONTENT));
        showSkeleton(content);
        sections.addView(block);
        LIBRARY_WORKERS.execute(() -> {
            JSONObject response=null;
            try{response=EmbyApi.items(server,null,types,20,0,sortBy,null,"ProductionYear,CommunityRating");}catch(Exception ignored){}
            final JSONObject result=response;
            ui.post(() -> {
                if(!active||renderedServer!=server)return;
                content.removeAllViews();
                if(result!=null){
                    JSONArray items=result.optJSONArray("Items");
                    if(items!=null&&items.length()>0){
                        List<JSONObject> list=new ArrayList<>();
                        for(int i=0;i<items.length();i++){JSONObject o=items.optJSONObject(i);if(o!=null)list.add(o);}
                        if(!list.isEmpty())content.addView(railOf(server,list,false));
                    }
                }
                UiStyle.applyTree(content,"home");
            });
        });
    }

    private void addLibraryRow(final JSONObject library) {
        final String id=library.optString("Id",""),name=library.optString("Name","媒体库");
        final Server server=renderedServer;
        LinearLayout block=new LinearLayout(host.ctx());block.setOrientation(LinearLayout.VERTICAL);
        UiStyle.role(block,"home.librarySection");
        LinearLayout header=new LinearLayout(host.ctx());header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(pagePad(),gap(26),pagePad(),gap(12));
        boolean day = Theme.get().day;
        TextView title=new TextView(host.ctx());title.setText(name);title.setTextSize(LayoutConfig.isTv(host.ctx())?21:18);
        title.setTypeface(null,Typeface.BOLD);title.setTextColor(Ui.TEXT);title.setMaxLines(1);
        title.setEllipsize(TextUtils.TruncateAt.END);
        if(!day||Ui.hasWallpaper()) title.setShadowLayer(Ui.dp(host.ctx(),day?2f:5f),0f,Ui.dp(host.ctx(),1f),day?0x44FFFFFF:0xB0000000);
        UiStyle.role(title,"home.sectionTitle");
        header.addView(title,new LinearLayout.LayoutParams(0,LinearLayout.LayoutParams.WRAP_CONTENT,1f));
        TextView count=new TextView(host.ctx());count.setText("›");count.setTextSize(12);
        count.setTextColor(Ui.TEXT_DIM);count.setPadding(gap(12),gap(5),0,gap(5));
        if(!day||Ui.hasWallpaper()) count.setShadowLayer(Ui.dp(host.ctx(),day?2f:4f),0f,Ui.dp(host.ctx(),1f),day?0x44FFFFFF:0x99000000);
        UiStyle.role(count,"home.libraryCount");header.addView(count);
        header.setOnClickListener(v -> host.openLibrary(server.id,id,name));
        header.setContentDescription(name+"，查看全部");block.addView(header);
        LinearLayout content=new LinearLayout(host.ctx());content.setOrientation(LinearLayout.VERTICAL);
        block.addView(content,new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,LinearLayout.LayoutParams.WRAP_CONTENT));
        previewHosts.put(id,content);previewCounts.put(id,count);sections.addView(block);
        LibraryPreview cached=previews.get(id);
        if(cached==null)showSkeleton(content);else renderLibraryPreview(library,cached);
    }
    private void showSkeleton(LinearLayout content) {
        content.removeAllViews();
        HorizontalScrollView scroll=new HorizontalScrollView(host.ctx());scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout row=new LinearLayout(host.ctx());row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(pagePad(),0,pagePad(),gap(6));
        scroll.addView(row,new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT,FrameLayout.LayoutParams.WRAP_CONTENT));
        for(int i=0;i<3;i++) {
            View skeleton=new View(host.ctx());skeleton.setBackground(Ui.round(Ui.BG_ELEV,Ui.dp(host.ctx(),Theme.get().style.cardRadius)));
            LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(Ui.dp(host.ctx(),Theme.get().style.libraryPosterWidth),
                    Ui.dp(host.ctx(),Theme.get().style.libraryPosterWidth*Theme.get().style.posterAspect));
            p.rightMargin=cardGap();row.addView(skeleton,p);
        }
        content.addView(scroll);
    }
    private void renderLibraryPreview(final JSONObject library,LibraryPreview preview) {
        String id=library.optString("Id","");LinearLayout content=previewHosts.get(id);
        if(content==null)return;
        TextView count=previewCounts.get(id);
        if(count!=null)count.setText((preview.total>=0?String.valueOf(preview.total)+"  ":"")+"›");
        content.removeAllViews();
        if(!preview.items.isEmpty()) {
            int limit=Math.min(preview.items.size(),Theme.get().style.libraryPreviewCount);
            content.addView(railOf(renderedServer,new ArrayList<>(preview.items.subList(0,limit)),true));
        } else {
            TextView note=new TextView(host.ctx());note.setText(preview.failed?"点此重试读取预览":"进入媒体库查看全部内容");
            note.setTextColor(Ui.TEXT_DIM);note.setTextSize(13);note.setPadding(pagePad(),gap(10),pagePad(),gap(20));
            UiStyle.role(note,"home.body");content.addView(note);
            note.setOnClickListener(v -> {
                if(preview.failed) {previews.remove(id);showSkeleton(content);requestLibrary(library);}
                else host.openLibrary(renderedServer.id,id,library.optString("Name","媒体库"));
            });
        }
        UiStyle.applyTree(content,"home");
    }
    private void loadVisibleLibraries() {
        if(!active||renderedServer==null||!Theme.get().style.showLibraryRows)return;
        for(JSONObject library:libraryItems) {
            String id=library.optString("Id","");
            if(id.isEmpty()||previewHosts.get(id)==null)continue;
            LibraryPreview cached=previews.get(id);
            // A failed preview is retried on the next pass instead of being remembered as
            // broken: at cold start the first request often runs before the token or the
            // network is ready, and that row then stayed empty until the app was restarted.
            if(cached!=null&&!cached.failed&&cached.requested>=Theme.get().style.libraryPreviewCount)continue;
            if(loadingLibraries.contains(id))continue;
            if(cached!=null&&cached.failed){
                int tries=previewFailures.containsKey(id)?previewFailures.get(id):0;
                if(tries>=2)continue;
                previewFailures.put(id,tries+1);
                previews.remove(id);
            }
            // 以前只预取「靠近可视区」的前两个库，其余分组一直停在骨架块上，
            // 看着像黑卡。每个库只有一次小请求（limit 条），全部排队取回来更稳。
            requestLibrary(library);
        }
    }
    private void requestLibrary(final JSONObject library) {
        final String id=library.optString("Id","");final Server server=renderedServer;
        if(server==null||id.isEmpty()||loadingLibraries.contains(id))return;
        final int generation=libraryGeneration,limit=Theme.get().style.libraryPreviewCount;
        loadingLibraries.add(id);
        LIBRARY_WORKERS.execute(() -> {
            JSONObject response=null;
            String collection=library.optString("CollectionType","");
            String types="tvshows".equals(collection)?"Series":"movies".equals(collection)?"Movie,Video":"Movie,Series,Video";
            try {response=EmbyApi.items(server,id,types,limit,0,"DateCreated",null,
                    "PrimaryImageAspectRatio,ProductionYear,RunTimeTicks,UserData,SeriesName,IndexNumber,CommunityRating");}
            catch(Exception ignored){}
            List<JSONObject> items=itemsOf(response);
            JSONObject body=response==null?null:response.optJSONObject("json");
            final LibraryPreview preview=new LibraryPreview(items,body==null?-1:body.optInt("TotalRecordCount",items.size()),
                    limit,body==null);
            ui.post(() -> {
                // Clear the in-flight mark first, whatever happens next. Leaving it behind
                // when the generation moved on made that library unreachable for the rest of
                // the session: every later preload saw it as "already loading" and skipped it,
                // so its row stayed on the skeleton until a server switch cleared the set.
                boolean stale = generation != libraryGeneration || renderedServer != server;
                loadingLibraries.remove(id);
                if (stale) {
                    // The account or theme changed while this was in flight; ask again for
                    // the current generation instead of dropping the row.
                    ui.removeCallbacks(preloadOnce);preloadPending=false;requestPreload(0);
                    return;
                }
                previewFailures.remove(id);
                previews.put(id,preview);renderLibraryPreview(library,preview);
            });
        });
    }

    private View loadingBlock() {
        Context c = host.ctx();
        TextView t = new TextView(c);
        t.setText("正在读取…");
        t.setTextColor(Ui.TEXT_MUTE);
        t.setTextSize(13);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, gap(70), 0, 0);
        UiStyle.role(t, "home.caption");
        return t;
    }
}
