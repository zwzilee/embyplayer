package com.yamada.embypocket;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Finger-driven recommendation deck. Clicks, horizontal paging and vertical scrolling are separate. */
public class HeroPager extends FrameLayout {
    public static class Slide {
        public String sid,id,title,seriesName,desc,kind,meta,playLabel,rating,serverName;
        public String imgUrl,logoUrl;
        public Map<String,String> headers;
        public float progress;
        public Object tag;
    }
    public interface Callback {
        void onPlay(Slide slide,int index);
        void onInfo(Slide slide,int index);
        default void onServer(Slide slide,int index) {}
    }
    private static final long INTERVAL=6000L,HOLD=3500L;
    private final List<Slide> slides=new ArrayList<>();
    private final List<View> cards=new ArrayList<>();
    private final List<ImageView> artwork=new ArrayList<>();
    private final List<View> dots=new ArrayList<>();
    /** Per-card dark gradient; lightened while a trailer plays so the video stays visible. */
    private final List<View> scrims=new ArrayList<>();
    /** Bottom fades that blend the hero into the page below. */
    private final List<View> seams=new ArrayList<>();
    private final FrameLayout stage;
    private final GlassFlipLayer flip;
    private final LinearLayout dotBar;
    private int flipDestination=-1;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final CarouselGesture gesture;
    private final int minFling;
    private Callback callback;
    private ValueAnimator settling;
    private VelocityTracker velocity;
    private int index,dragNeighbour=-1;
    private float dragOffset;
    private boolean active=true,touchHeld;
    private long holdUntil;
    /** When on, the hero plays each item's trailer instead of only rotating artwork. */
    private boolean trailerMode;
    /** 静音播放预告片（默认开）。 */
    private boolean trailerMuted = true;

    void setTrailerMuted(boolean muted) {
        trailerMuted = muted;
        try {
            if (trailerPlayer != null) trailerPlayer.setVolume(muted ? 0f : 1f);
        } catch (Throwable ignored) {}
        try {
            if (trailerWeb != null) trailerWeb.evaluateJavascript(
                    muted ? "try{pl&&pl.mute&&pl.mute();}catch(e){}"
                          : "try{pl&&pl.unMute&&pl.unMute();}catch(e){}", null);
        } catch (Throwable ignored) {}
    }
    private android.view.SurfaceView trailerSurface;
    /** YouTube (and other page-based) trailers play in a WebView, exactly like a browser. */
    private android.webkit.WebView trailerWeb;
    private boolean trailerBridgeAdded;
    /** True once the embedded player reported PLAYING; until then the cover stays visible. */
    private boolean webPlaying;
    private View trailerBar;
    private final Runnable trailerTick = new Runnable() {
        @Override public void run() {
            if (trailerPlayer == null || trailerBar == null) return;
            long dur = trailerPlayer.getDuration();
            long pos = trailerPlayer.getCurrentPosition();
            if (dur > 0) {
                int w = getWidth();
                ViewGroup.LayoutParams lp = trailerBar.getLayoutParams();
                if (lp != null) {
                    lp.width = Math.max(0, Math.round(w * Math.min(1f, pos / (float) dur)));
                    trailerBar.setLayoutParams(lp);
                }
            }
            main.postDelayed(this, 200);
        }
    };
    private androidx.media3.exoplayer.ExoPlayer trailerPlayer;
    private String playingTrailer = "";
    /** HomePage supplies this: (slide, callback) -> callback.accept(urlOrNull). */
    interface TrailerResolver { void resolve(Slide slide, java.util.function.Consumer<String> done); }
    private TrailerResolver trailerResolver;
    private String styleKey="";
    private float downX,downY;

    public HeroPager(Context c) { this(c,null); }
    public HeroPager(Context c,AttributeSet a) {
        super(c,a);
        setClipChildren(true); setClipToPadding(true); setClickable(true);
        UiStyle.role(this,"home.hero");
        ViewConfiguration config=ViewConfiguration.get(c);
        gesture=new CarouselGesture(config.getScaledTouchSlop());
        minFling=config.getScaledMinimumFlingVelocity()*4;
        stage=new FrameLayout(c);
        addView(stage,new LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.MATCH_PARENT));
        flip=new GlassFlipLayer(c);
        addView(flip,new LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.MATCH_PARENT));
        UiStyle.protect(flip);
        dotBar=new LinearLayout(c);dotBar.setOrientation(LinearLayout.HORIZONTAL);
        dotBar.setGravity(Gravity.CENTER);
        LayoutParams lp=new LayoutParams(LayoutParams.WRAP_CONTENT,Ui.dp(c,24),Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL);
        lp.bottomMargin=Ui.dp(c,10);addView(dotBar,lp);
    }
    public void setCallback(Callback cb) { callback=cb; }
    public void setActive(boolean on) {
        active=on;
        if(!on) {
            cancelSettle();normalize();touchHeld=false;
            // Leaving the home tab must silence the trailer; it is re-armed on return.
            stopTrailer();
        }
        schedule();
    }
    @Override protected void onAttachedToWindow() { super.onAttachedToWindow();schedule(); }

    @Override protected void onVisibilityChanged(View changed, int visibility) {
        super.onVisibilityChanged(changed, visibility);
        if (changed == this && visibility != VISIBLE) stopTrailer();
        else if (changed == this && visibility == VISIBLE && active) playTrailerForCurrent();
    }

    /** Home page scrolled away or app backgrounded: stop sound and release the player. */
    void pauseTrailer() { stopTrailer(); }

    void resumeTrailer() { if (active) playTrailerForCurrent(); }
    @Override protected void onDetachedFromWindow() {
        main.removeCallbacks(tick);cancelSettle();normalize();recycleVelocity();touchHeld=false;
        stopTrailer();
        super.onDetachedFromWindow();
    }
    private final Runnable tick=() -> {
        // Trailer mode: a playing clip runs to its end and advances itself; the timer must not
        // cut it off halfway. It only acts as a fallback while nothing is playing.
        boolean trailerRunning = trailerMode && trailerPlayer != null;
        if(!trailerRunning && active&&!touchHeld&&settling==null&&isShown()&&slides.size()>1&&onScreen()
                &&android.os.SystemClock.uptimeMillis()>=holdUntil) change(1,true);
        schedule();
    };
    private boolean onScreen() {
        android.graphics.Rect visible=new android.graphics.Rect();
        return getGlobalVisibleRect(visible)&&visible.height()>Ui.dp(getContext(),40);
    }
    private void schedule() {
        main.removeCallbacks(tick);
        if(active&&isAttachedToWindow()&&slides.size()>1) main.postDelayed(tick,INTERVAL);
    }
    void setTrailerResolver(TrailerResolver resolver) { this.trailerResolver = resolver; }

    /** Cover carousel or trailer carousel; the artwork animation stays either way. */
    void setTrailerMode(boolean on) {
        if (trailerMode == on) return;
        trailerMode = on;
        if (!on) stopTrailer();
        else playTrailerForCurrent();
    }

    boolean trailerMode() { return trailerMode; }

    private void ensureTrailerWeb() {
        if (trailerWeb != null) return;
        android.webkit.WebView web = new android.webkit.WebView(getContext());
        android.webkit.WebSettings ws = web.getSettings();
        ws.setJavaScriptEnabled(true);
        ws.setDomStorageEnabled(true);
        // Without this the clip would wait for a tap; we start it ourselves.
        ws.setMediaPlaybackRequiresUserGesture(false);
        ws.setLoadWithOverviewMode(true);
        ws.setUseWideViewPort(true);
        web.setBackgroundColor(0xFF000000);
        web.setVisibility(GONE);
        // 预告片 WebView 只是展示层：可聚焦会让它与左侧导航形成双焦点。
        web.setFocusable(false);
        web.setFocusableInTouchMode(false);
        web.setDescendantFocusability(android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        addView(web, 0, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        trailerWeb = web;
    }

    /** YouTube watch/short links carry the id in different shapes; pull it out. */
    static String youtubeIdOf(String url) { return youtubeId(url); }

    private static String youtubeId(String url) {
        if (url == null) return "";
        String u = url;
        int i = u.indexOf("youtu.be/");
        if (i >= 0) {
            String rest = u.substring(i + 9);
            int cut = rest.indexOf('?');
            if (cut < 0) cut = rest.indexOf('&');
            return cut < 0 ? rest : rest.substring(0, cut);
        }
        i = u.indexOf("v=");
        if (i >= 0) {
            String rest = u.substring(i + 2);
            int cut = rest.indexOf('&');
            return cut < 0 ? rest : rest.substring(0, cut);
        }
        i = u.indexOf("/embed/");
        if (i >= 0) {
            String rest = u.substring(i + 7);
            int cut = rest.indexOf('?');
            return cut < 0 ? rest : rest.substring(0, cut);
        }
        return "";
    }

    private static boolean isYouTube(String url) {
        return url != null && (url.contains("youtube.com") || url.contains("youtu.be"));
    }

    /** Bridge the embedded player uses to report progress and completion. */
    private final class TrailerBridge {
        @android.webkit.JavascriptInterface
        public void state(final String value) {
            main.post(() -> {
                if ("playing".equals(value)) {
                    // Only now is the video actually on screen, so only now hide the artwork.
                    webPlaying = true;
                    main.removeCallbacks(webWatchdog);
                    for (ImageView art : artwork) art.setAlpha(0f);
                } else if ("ended".equals(value)) {
                    stopTrailer();
                    change(1, true);
                } else if ("error".equals(value)) {
                    // Blocked or unavailable: give up on YouTube and let the next slide come,
                    // the cover art is restored by stopTrailer().
                    stopTrailer();
                    main.postDelayed(() -> change(1, true), 1200);
                }
            });
        }

        @android.webkit.JavascriptInterface
        public void progress(final float time, final float duration) {
            if (trailerBar == null || duration <= 0.5f) return;
            main.post(() -> {
                ViewGroup.LayoutParams lp = trailerBar.getLayoutParams();
                if (lp != null) {
                    lp.width = Math.max(0, Math.round(getWidth() * Math.min(1f, time / duration)));
                    trailerBar.setLayoutParams(lp);
                }
            });
        }
    }

    /**
     * Plays a YouTube clip through the official IFrame API, with sound.
     *
     * The page is loaded with {@code https://www.youtube.com} as its base URL: without a
     * matching origin YouTube refuses to start the embed (error 153), and the same origin is
     * what allows the player callbacks to reach the bridge above.
     */
    private void playYouTubeTrailer(String id) {
        ensureTrailerWeb();
        if (trailerBridgeAdded) {
            trailerWeb.removeJavascriptInterface("AndroidTrailer");
        }
        trailerWeb.addJavascriptInterface(new TrailerBridge(), "AndroidTrailer");
        trailerBridgeAdded = true;

        String html = "<!DOCTYPE html><html><head><meta name=\"viewport\" "
                + "content=\"width=device-width,initial-scale=1\">"
                + "<style>html,body{margin:0;padding:0;background:#000;overflow:hidden;height:100%}"
                + "#p{width:100%;height:100%}</style></head><body><div id=\"p\"></div>"
                + "<script src=\"https://www.youtube.com/iframe_api\"></script>"
                + "<script>var pl=null;function onYouTubeIframeAPIReady(){"
                + "pl=new YT.Player('p',{videoId:'" + id + "',"
                + "playerVars:{autoplay:1,mute:" + (trailerMuted ? 1 : 0)
                + ",controls:0,modestbranding:1,rel:0,"
                + "playsinline:1,origin:'https://www.youtube.com'},"
                + "events:{onReady:function(e){e.target.playVideo();},"
                + "onStateChange:function(e){"
                + "if(e.data===1){AndroidTrailer.state('playing');}"
                + "else if(e.data===0){AndroidTrailer.state('ended');}"
                + "},onError:function(){AndroidTrailer.state('error');}}});"
                + "setInterval(function(){if(pl&&pl.getDuration&&pl.getDuration()>0){"
                + "AndroidTrailer.progress(pl.getCurrentTime(),pl.getDuration());}},500);}"
                + "</script></body></html>";

        webPlaying = false;
        trailerWeb.loadDataWithBaseURL("https://www.youtube.com", html, "text/html", "UTF-8", null);
        trailerWeb.setVisibility(VISIBLE);
        // The cover stays until the player reports PLAYING; a grey/blank iframe must never
        // leave an empty hero behind.
        for (ImageView art : artwork) art.setAlpha(1f);
        main.removeCallbacks(webTick);
        main.removeCallbacks(webWatchdog);
        main.postDelayed(webWatchdog, 9000);
    }

    /** Plays a resolved YouTube clip: video and audio arrive as two separate URLs. */
    private void playResolved(final YouTubeStream.Resolved clip) {
        ensureTrailerSurface();
        try {
            androidx.media3.datasource.DefaultDataSource.Factory data =
                    new androidx.media3.datasource.DefaultDataSource.Factory(getContext());
            androidx.media3.exoplayer.source.DefaultMediaSourceFactory factory =
                    new androidx.media3.exoplayer.source.DefaultMediaSourceFactory(data);

            androidx.media3.common.MediaItem videoItem = new androidx.media3.common.MediaItem.Builder()
                    .setUri(clip.videoUrl)
                    .setMimeType(androidx.media3.common.MimeTypes.VIDEO_MP4)
                    .build();
            androidx.media3.exoplayer.source.MediaSource videoSource =
                    factory.createMediaSource(videoItem);

            androidx.media3.exoplayer.source.MediaSource merged = videoSource;
            if (clip.audioUrl != null && !clip.audioUrl.isEmpty()) {
                androidx.media3.common.MediaItem audioItem = new androidx.media3.common.MediaItem.Builder()
                        .setUri(clip.audioUrl)
                        .setMimeType(androidx.media3.common.MimeTypes.AUDIO_AAC)
                        .build();
                merged = new androidx.media3.exoplayer.source.MergingMediaSource(
                        videoSource, factory.createMediaSource(audioItem));
            }

            androidx.media3.exoplayer.ExoPlayer player =
                    new androidx.media3.exoplayer.ExoPlayer.Builder(getContext()).build();
            player.setAudioAttributes(
                    new androidx.media3.common.AudioAttributes.Builder()
                            .setUsage(androidx.media3.common.C.USAGE_MEDIA)
                            .setContentType(androidx.media3.common.C.AUDIO_CONTENT_TYPE_MOVIE)
                            .build(), false);
            player.setVolume(trailerMuted ? 0f : 1f);
            player.addListener(new androidx.media3.common.Player.Listener() {
                @Override public void onPlaybackStateChanged(int state) {
                    if (state == androidx.media3.common.Player.STATE_ENDED) {
                        main.post(() -> { stopTrailer(); change(1, true); });
                    }
                }
                @Override public void onPlayerError(androidx.media3.common.PlaybackException e) {
                    main.post(() -> stopTrailer());
                }
            });
            player.setMediaSource(merged);
            player.setVideoScalingMode(androidx.media3.common.C.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING);
            player.setVideoSurfaceView(trailerSurface);
            player.prepare();
            player.setPlayWhenReady(true);
            trailerPlayer = player;
            trailerSurface.setVisibility(VISIBLE);
            for (ImageView art : artwork) art.setAlpha(0f);
            for (View v : scrims) v.setAlpha(0.72f);
            if (trailerBar != null) {
                trailerBar.setVisibility(VISIBLE);
                main.removeCallbacks(trailerTick);
                main.post(trailerTick);
            }
        } catch (Throwable ignored) {
            stopTrailer();
        }
    }

    private void ensureTrailerSurface() {
        if (trailerSurface != null) return;
        trailerSurface = new android.view.SurfaceView(getContext());
        trailerSurface.setVisibility(GONE);
        trailerBar = new View(getContext());
        trailerBar.setBackgroundColor(0xCCFFFFFF);
        trailerBar.setVisibility(GONE);
        addView(trailerBar, new LayoutParams(0, Ui.dp(getContext(), 2), Gravity.BOTTOM));
        // Behind the cards: the artwork fades out while a trailer plays.
        addView(trailerSurface, 0, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
    }

    /** Replaces the artwork with the current slide's trailer; advances when it ends. */
    void playTrailerForCurrent() {
        if (!trailerMode || slides.isEmpty() || trailerResolver == null) return;
        final Slide slide = slides.get(index);
        final int token = ++trailerToken;
        trailerResolver.resolve(slide, url -> {
            if (token != trailerToken || !trailerMode) return;
            if (url == null || url.isEmpty()) {
                // No trailer for this slide: keep the cover and let the timer move on.
                stopTrailer();
                return;
            }
            playTrailer(url);
        });
    }

    private int trailerToken;

    private void playTrailer(String url) {
        // 页面已经不可见 / 已切走时，任何迟到的回调都不许出声。
        if (!active || !isShown() || getWindowVisibility() != VISIBLE) return;
        if (url.equals(playingTrailer) && (trailerPlayer != null || trailerWeb != null)) return;
        stopTrailer();
        if (isYouTube(url)) {
            final String id = youtubeId(url);
            if (!id.isEmpty()) {
                playingTrailer = url;
                // Resolve first: NewPipeExtractor turns the page into plain progressive URLs,
                // which play in ExoPlayer like any other file. The WebView remains the fallback
                // for videos YouTube refuses to hand out.
                new Thread(() -> {
                    YouTubeStream.Resolved resolved =
                            YouTubeStream.resolve(getContext().getApplicationContext(), id);
                    main.post(() -> {
                        if (!url.equals(playingTrailer)) return;   // slide changed meanwhile
                        if (resolved != null && !resolved.videoUrl.isEmpty()) playResolved(resolved);
                        else playYouTubeTrailer(id);
                    });
                }, "yt-resolve").start();
                return;
            }
        }
        ensureTrailerSurface();
        try {
            // Douban's video CDN answers 418 without a Referer, so always send it.
            java.util.Map<String,String> extra = new java.util.HashMap<>();
            extra.put("Referer", com.yamada.embypocket.DoubanTrailer.REFERER);
            androidx.media3.datasource.DefaultHttpDataSource.Factory http =
                    new androidx.media3.datasource.DefaultHttpDataSource.Factory()
                            .setDefaultRequestProperties(extra);
            androidx.media3.exoplayer.ExoPlayer player =
                    new androidx.media3.exoplayer.ExoPlayer.Builder(getContext())
                            .setMediaSourceFactory(
                                    new androidx.media3.exoplayer.source.DefaultMediaSourceFactory(
                                            new androidx.media3.datasource.DefaultDataSource.Factory(getContext(), http)))
                            .build();
            // Trailers play with sound: the point is to preview the show, so keep full volume.
            // Audio focus is not requested, so a running music app is not interrupted abruptly.
            player.setAudioAttributes(
                    new androidx.media3.common.AudioAttributes.Builder()
                            .setUsage(androidx.media3.common.C.USAGE_MEDIA)
                            .setContentType(androidx.media3.common.C.AUDIO_CONTENT_TYPE_MOVIE)
                            .build(), false);
            player.setVolume(trailerMuted ? 0f : 1f);
            player.setWakeMode(androidx.media3.common.C.WAKE_MODE_NETWORK);
            player.addListener(new androidx.media3.common.Player.Listener() {
                @Override public void onPlaybackStateChanged(int state) {
                    if (state == androidx.media3.common.Player.STATE_ENDED) {
                        // Trailer finished: rotate to the next slide, like the reference client.
                        main.post(() -> change(1, true));
                    }
                }
                @Override public void onPlayerError(androidx.media3.common.PlaybackException error) {
                    main.post(() -> stopTrailer());
                }
            });
            androidx.media3.common.MediaItem.Builder item =
                    new androidx.media3.common.MediaItem.Builder()
                            .setUri(android.net.Uri.parse(url));
            if (url.toLowerCase(java.util.Locale.ROOT).contains(".m3u8")) {
                item.setMimeType(androidx.media3.common.MimeTypes.APPLICATION_M3U8);
            }
            player.setMediaItem(item.build());
            // Fill the hero area like the cover art does; FIT would letterbox, plain stretch
            // would squash the frame.
            player.setVideoScalingMode(androidx.media3.common.C.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING);
            player.setVideoSurfaceView(trailerSurface);
            player.prepare();
            player.setPlayWhenReady(true);
            trailerPlayer = player;
            playingTrailer = url;
            trailerSurface.setVisibility(VISIBLE);
            if (trailerBar != null) {
                trailerBar.setVisibility(VISIBLE);
                main.removeCallbacks(trailerTick);
                main.post(trailerTick);
            }
            for (ImageView art : artwork) art.setAlpha(0f);
            // Keep the logo/description readable without burying the trailer under the gradient.
            for (View v : scrims) v.setAlpha(0.72f);
        } catch (Throwable ignored) {
            stopTrailer();
        }
    }

    /** Polls the embedded player: drives the thin progress line and advances when it ends. */
    private final Runnable webWatchdog = () -> {
        if (!webPlaying) stopTrailer();
    };

    private final Runnable webTick = new Runnable() {
        @Override public void run() {
            if (trailerWeb == null || trailerWeb.getVisibility() != VISIBLE) return;
            trailerWeb.evaluateJavascript(
                    "(function(){var v=document.querySelector('video');"
                            + "if(!v)return '';"
                            + "return v.currentTime+'|'+v.duration+'|'+(v.paused?1:0);})()",
                    value -> {
                        if (value == null) return;
                        String cleaned = value.replace("\"", "").trim();
                        String[] parts = cleaned.split("\\|");
                        if (parts.length < 2) return;
                        try {
                            float t = Float.parseFloat(parts[0]);
                            float d = Float.parseFloat(parts[1]);
                            if (d > 0.5f) {
                                if (trailerBar != null) {
                                    ViewGroup.LayoutParams lp = trailerBar.getLayoutParams();
                                    if (lp != null) {
                                        lp.width = Math.max(0, Math.round(getWidth() * Math.min(1f, t / d)));
                                        trailerBar.setLayoutParams(lp);
                                    }
                                }
                                if (t >= d - 0.6f) {
                                    // Clip finished: rotate, same as the ExoPlayer path.
                                    main.post(() -> { stopTrailer(); change(1, true); });
                                    return;
                                }
                            }
                        } catch (NumberFormatException ignored) {}
                    });
            main.postDelayed(this, 500);
        }
    };

    private void stopTrailer() {
        // 关键：把 token 也推进一格。否则「切走页面时仍在解析中的预告片」
        // 解析完会回调到 playTrailer()，于是声音在别的界面上响起来（偶发）。
        trailerToken++;
        playingTrailer = "";
        if (trailerPlayer != null) {
            try { trailerPlayer.stop(); trailerPlayer.release(); } catch (Throwable ignored) {}
            trailerPlayer = null;
        }
        if (trailerSurface != null) trailerSurface.setVisibility(GONE);
        main.removeCallbacks(webTick);
        main.removeCallbacks(webWatchdog);
        webPlaying = false;
        if (trailerWeb != null) {
            // Ask the player to stop first; loadUrl alone leaves the audio running briefly.
            try {
                trailerWeb.evaluateJavascript(
                        "try{pl&&pl.pauseVideo&&pl.pauseVideo();}catch(e){}", null);
            } catch (Throwable ignored) {}
            trailerWeb.stopLoading();
            try { trailerWeb.onPause(); } catch (Throwable ignored) {}
            trailerWeb.loadUrl("about:blank");
            trailerWeb.setVisibility(GONE);
        }
        if (trailerBar != null) {
            main.removeCallbacks(trailerTick);
            trailerBar.setVisibility(GONE);
        }
        for (ImageView art : artwork) art.setAlpha(1f);
        for (View v : scrims) v.setAlpha(1f);
    }

    public void setSlides(List<Slide> data) {
        cancelSettle(); slides.clear();if(data!=null) slides.addAll(data);
        index=0;dragOffset=0f;holdUntil=0;touchHeld=false;
        rebuild();schedule();playTrailerForCurrent();
    }
    void applyStyle() {
        StyleTokens s=Theme.get().style;
        String key=Theme.revision()+":"+s.heroLayout+":"+s.pagePadding+":"+s.spacingScale;
        for(ImageView art:artwork) if(art instanceof FadeImageView) ((FadeImageView)art).setFade(s.heroArtFade);
        if(!key.equals(styleKey)) { styleKey=key;cancelSettle();rebuild(); }
        setVisibility(s.showHero&&!slides.isEmpty()?VISIBLE:GONE);
    }
    private void rebuild() {
        stage.removeAllViews();cards.clear();artwork.clear();dots.clear();scrims.clear();seams.clear();dotBar.removeAllViews();
        index=CarouselGesture.wrap(index,slides.size());
        for(int i=0;i<slides.size();i++) {
            View card=buildCard(slides.get(i),i);
            stage.addView(card,new LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.MATCH_PARENT));
            cards.add(card);
            final int page=i;
            FrameLayout hit=new FrameLayout(getContext());
            hit.setContentDescription("第 "+(i+1)+" 个推荐");hit.setFocusable(true);
            View dot=new View(getContext());
            FrameLayout.LayoutParams dp=new FrameLayout.LayoutParams(Ui.dp(getContext(),6),Ui.dp(getContext(),6),Gravity.CENTER);
            hit.addView(dot,dp);dotBar.addView(hit,new LinearLayout.LayoutParams(Ui.dp(getContext(),24),Ui.dp(getContext(),24)));
            dots.add(dot);
            hit.setOnClickListener(v -> {
                if(page==index)return;
                int delta=page-index;
                change(delta,true);holdUntil=android.os.SystemClock.uptimeMillis()+HOLD;
            });
        }
        setVisibility(Theme.get().style.showHero&&!slides.isEmpty()?VISIBLE:GONE);
        dotBar.setVisibility(slides.size()>1?VISIBLE:GONE);
        normalize();updateDots();
        UiStyle.applyTree(this,"home");
    }
    private void updateDots() {
        int color=Theme.get().text;
        for(int i=0;i<dots.size();i++) {
            View dot=dots.get(i);FrameLayout.LayoutParams lp=(FrameLayout.LayoutParams)dot.getLayoutParams();
            lp.width=Ui.dp(getContext(),i==index?20:5);
            lp.height=Ui.dp(getContext(),4);
            dot.setLayoutParams(lp);
            dot.setBackground(Ui.round(i==index?Ui.ACCENT:Ui.alpha(color,0.34f),Ui.dp(getContext(),2)));
            ((View)dot.getParent()).setSelected(i==index);
        }
    }
    private void normalize() {
        for(int i=0;i<cards.size();i++) {
            View card=cards.get(i);card.setVisibility(i==index?VISIBLE:INVISIBLE);
            card.setAlpha(1f);card.setTranslationX(0);card.setTranslationY(0);
            card.setRotationY(0);card.setScaleX(1);card.setScaleY(1);
            card.setTranslationZ(0);card.setEnabled(i==index);
            artwork.get(i).setTranslationX(0);
        }
        dragNeighbour=-1;dragOffset=0f;
    }

    @Override public boolean dispatchTouchEvent(MotionEvent e) {
        int action=e.getActionMasked();
        if(action==MotionEvent.ACTION_DOWN) {
            cancelSettle();normalize();gesture.begin(e.getX(),e.getY());
            downX=e.getX();downY=e.getY();touchHeld=true;
            recycleVelocity();velocity=VelocityTracker.obtain();
        }
        if(velocity!=null) velocity.addMovement(e);
        if(action==MotionEvent.ACTION_DOWN&&getParent()!=null)getParent().requestDisallowInterceptTouchEvent(true);
        if(action==MotionEvent.ACTION_MOVE&&getParent()!=null) {
            int axis=gesture.move(e.getX(),e.getY());
            getParent().requestDisallowInterceptTouchEvent(axis!=CarouselGesture.VERTICAL);
        }
        if(action==MotionEvent.ACTION_UP&&settling==null&&flipDestination<0&&gesture.axis()==CarouselGesture.PENDING) {
            gesture.move(e.getX(),e.getY());
            if(gesture.axis()==CarouselGesture.HORIZONTAL)gesture.cancel();
        }
        if(action==MotionEvent.ACTION_POINTER_DOWN)gesture.cancel();
        boolean result=super.dispatchTouchEvent(e);
        if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL) {
            touchHeld=false;holdUntil=android.os.SystemClock.uptimeMillis()+HOLD;
            if(getParent()!=null) getParent().requestDisallowInterceptTouchEvent(false);
            recycleVelocity();schedule();
        }
        return result;
    }
    @Override public boolean onInterceptTouchEvent(MotionEvent e) {
        if(slides.size()<2)return false;
        if(e.getActionMasked()==MotionEvent.ACTION_MOVE) {
            int axis=gesture.move(e.getX(),e.getY());
            if(axis==CarouselGesture.HORIZONTAL) {
                if(getParent()!=null)getParent().requestDisallowInterceptTouchEvent(true);
                return true;
            }
        }
        return false;
    }
    @Override public boolean onTouchEvent(MotionEvent e) {
        if(slides.isEmpty())return false;
        switch(e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:return true;
            case MotionEvent.ACTION_MOVE:
                if(gesture.move(e.getX(),e.getY())==CarouselGesture.HORIZONTAL&&slides.size()>1) {
                    if(getParent()!=null)getParent().requestDisallowInterceptTouchEvent(true);
                    dragOffset=Math.max(-getWidth(),Math.min(getWidth(),gesture.offset()));
                    drawDrag(dragOffset,-1);
                }
                return true;
            case MotionEvent.ACTION_UP:
                if(gesture.axis()==CarouselGesture.HORIZONTAL) {
                    float vx=0;
                    if(velocity!=null) { velocity.computeCurrentVelocity(1000);vx=velocity.getXVelocity(); }
                    int direction=gesture.finish(getWidth(),vx,minFling);
                    settle(direction,dragOffset,true);
                } else if(gesture.axis()==CarouselGesture.PENDING) performClick();
                return true;
            case MotionEvent.ACTION_CANCEL:
                if(gesture.axis()==CarouselGesture.HORIZONTAL)settle(0,dragOffset,true);
                else {flip.clear();flipDestination=-1;normalize();}
                gesture.cancel();return true;
            default:return true;
        }
    }
    @Override public boolean performClick() {
        super.performClick();
        if(!slides.isEmpty()&&gesture.axis()==CarouselGesture.PENDING&&callback!=null)
            callback.onInfo(slides.get(index),index);
        return true;
    }
    private void recycleVelocity() {
        if(velocity!=null) { velocity.recycle();velocity=null; }
    }
    private void cancelSettle() {
        if(settling!=null) { ValueAnimator old=settling;settling=null;old.cancel(); }
        if(flip!=null)flip.clear();
        flipDestination=-1;
    }
    private void change(int delta,boolean animate) {
        if(slides.size()<2||delta==0)return;
        cancelSettle();normalize();settle(delta,0f,animate);
    }
    private void settle(final int delta,float start,boolean animate) {
        if(cards.isEmpty())return;
        final int destination=delta==0?index:CarouselGesture.wrap(index+delta,slides.size());
        final float end=delta==0?0f:delta>0?-getWidth():getWidth();
        final int neighbour=delta==0?dragNeighbour:destination;
        StyleTokens style=Theme.get().style;
        if(!animate||!style.animations||getWidth()<=0) {
            flip.clear();flipDestination=-1;
            index=destination;normalize();updateDots();playTrailerForCurrent();return;
        }
        int opticalTarget=delta==0&&dragNeighbour>=0?dragNeighbour:destination;
        if("glass-flip".equals(style.heroTransition) && beginFlip(opticalTarget)) {
            float begin=Math.min(1f,Math.abs(start)/Math.max(1f,getWidth()));
            animateFlip(delta,begin,destination);return;
        }
        flip.clear();flipDestination=-1;
        final ValueAnimator animation=ValueAnimator.ofFloat(start,end);
        settling=animation;
        animation.setDuration(Math.round((delta==0?300f:340f)/Math.max(.5f,Math.min(2f,style.animationSpeed))));
        animation.setInterpolator(delta==0?new OvershootInterpolator(.55f)
                :new android.view.animation.PathInterpolator(.20f,.82f,.20f,1f));
        animation.addUpdateListener(a -> drawDrag((Float)a.getAnimatedValue(),neighbour));
        animation.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator a) {
                if(settling!=animation)return;
                settling=null;index=destination;normalize();updateDots();schedule();playTrailerForCurrent();
            }
        });
        animation.start();
    }
    private void drawDrag(float offset,int forceNeighbour) {
        if(cards.size()<2||getWidth()<=0)return;
        int next=forceNeighbour>=0?forceNeighbour:CarouselGesture.wrap(index+(offset<=0?1:-1),cards.size());
        if(next==index)next=CarouselGesture.wrap(index+(offset<=0?1:-1),cards.size());
        dragNeighbour=next;
        if(Theme.get().style.animations&&"glass-flip".equals(Theme.get().style.heroTransition)
                &&beginFlip(next)) {
            for(View card:cards)card.setVisibility(INVISIBLE);
            float progress=Math.min(1f,Math.abs(offset)/Math.max(1f,getWidth()));
            StyleTokens s=Theme.get().style;
            flip.progress(progress,offset<=0?1:-1,s.flipDuration,s.flipStagger,s.flipLight);
            return;
        }
        flip.clear();flipDestination=-1;
        for(int i=0;i<cards.size();i++)cards.get(i).setVisibility(i==index||i==next?VISIBLE:INVISIBLE);
        float neighbourOffset=offset+(offset<=0?getWidth():-getWidth());
        transform(next,neighbourOffset);transform(index,offset);
        cards.get(index).bringToFront();
    }
    private void transform(int cardIndex,float offset) {
        View card=cards.get(cardIndex);
        card.setCameraDistance(getResources().getDisplayMetrics().density*10000f);
        card.setTranslationX(offset);
        card.setRotationY(0f);
        card.setScaleX(1f);
        card.setScaleY(1f);
        card.setAlpha(1f);
        card.setTranslationZ(0f);
        artwork.get(cardIndex).setTranslationX(0f);
    }
    @Override protected void onSizeChanged(int w,int h,int ow,int oh) {
        super.onSizeChanged(w,h,ow,oh);cancelSettle();normalize();
    }

    private boolean beginFlip(int destination) {
        if(destination<0||destination>=cards.size())return false;
        if(flipDestination==destination&&flip.getVisibility()==VISIBLE)return true;
        // Snapshot before hiding: texture views keep live dimensions, fonts and artwork.
        for(View card:cards) {
            card.setTranslationX(0f);card.setRotationY(0f);card.setScaleX(1f);card.setScaleY(1f);card.setAlpha(1f);
        }
        boolean ready=flip.begin(cards.get(index),cards.get(destination),getWidth(),getHeight());
        if(ready)flip.progress(0f,1,Theme.get().style.flipDuration,Theme.get().style.flipStagger,Theme.get().style.flipLight);
        flipDestination=ready?destination:-1;
        return ready;
    }
    private void animateFlip(final int delta,float start,final int destination) {
        final StyleTokens s=Theme.get().style;
        final int direction=delta==0?(dragOffset<=0?1:-1):delta>0?1:-1;
        final float end=delta==0?0f:1f;
        for(View card:cards)card.setVisibility(INVISIBLE);
        final ValueAnimator animation=ValueAnimator.ofFloat(start,end);settling=animation;
        float base=s.flipDuration+4f*s.flipStagger;
        long duration=Math.max(180,Math.round(base*Math.max(.30f,Math.abs(end-start))
                /Math.max(.5f,Math.min(2f,s.animationSpeed))));
        animation.setDuration(duration);
        animation.setInterpolator(new android.view.animation.PathInterpolator(.20f,.75f,.20f,1f));
        animation.addUpdateListener(a -> flip.progress((Float)a.getAnimatedValue(),direction,
                s.flipDuration,s.flipStagger,s.flipLight));
        animation.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator a) {
                if(settling!=animation)return;
                settling=null;index=destination;flip.clear();flipDestination=-1;playTrailerForCurrent();
                normalize();updateDots();schedule();
            }
        });animation.start();
    }

    private View buildCard(final Slide slide,final int position) {
        final Context c=getContext();
        final FrameLayout root=new FrameLayout(c);
        root.setClickable(true);root.setFocusable(true);
        root.setContentDescription((slide.title==null?"推荐":slide.title)+"，点击查看详情");
        root.setOnClickListener(v -> {
            if(callback!=null&&settling==null&&gesture.axis()==CarouselGesture.PENDING)callback.onInfo(slide,position);
        });
        FadeImageView background=new FadeImageView(c);
        background.setScaleType(ImageView.ScaleType.CENTER_CROP);
        background.setFade(Theme.get().style.heroArtFade);
        root.addView(background,new LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.MATCH_PARENT));
        artwork.add(background);
        if(slide.imgUrl!=null)ImgLoader.load(slide.imgUrl,slide.headers,Math.max(640,c.getResources().getDisplayMetrics().widthPixels),background);
        View scrim=new View(c);scrim.setBackground(Ui.heroScrim(Theme.get().style.heroScrim));
        root.addView(scrim,new LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.MATCH_PARENT));
        scrims.add(scrim);
        /*
         * Soft seam at the bottom: the hero used to end on a hard horizontal line where the
         * video met the page. A short gradient into the page colour makes the two blend, like
         * the carousel does, while staying only partly opaque so the artwork still shows.
         */
        View seam=new View(c);
        boolean day = Theme.get().day;
        int page=Ui.pageSurface();
        seam.setBackground(new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{page, Ui.alpha(page, 0.72f), page & 0x00FFFFFF}));
        LayoutParams seamLp=new LayoutParams(LayoutParams.MATCH_PARENT,Ui.dp(c,210),Gravity.BOTTOM);
        root.addView(seam,seamLp);
        seams.add(seam);
        // 顶部留出安全区渐变，避免服务器胶囊和状态栏与高对比封面/Logo冲突
        View topShade=new View(c);
        topShade.setBackground(new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{Ui.alpha(Theme.get().bg, day ? 0.72f : 0.82f), Ui.alpha(Theme.get().bg, 0.25f), 0x00000000}));
        root.addView(topShade,new LayoutParams(LayoutParams.MATCH_PARENT,Ui.statusBar(c)+Ui.dp(c,64),Gravity.TOP));
        boolean centered=false;
        // Server selection is a sibling liquid-glass overlay owned by the home shell.
        LinearLayout body=new LinearLayout(c);body.setOrientation(LinearLayout.VERTICAL);
        body.setGravity(Gravity.START);
        LayoutParams bodyLp=new LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT,Gravity.BOTTOM);
        bodyLp.leftMargin=bodyLp.rightMargin=Ui.dp(c,20);bodyLp.bottomMargin=Ui.gap(c,LayoutConfig.isTv(c)?20:38);
        root.addView(body,bodyLp);
        TextView heading=text(slide.title==null?"推荐":slide.title,25,"home.heroTitle",centered,true);
        heading.setMaxLines(2);
        body.addView(heading,new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT));
        if(slide.logoUrl!=null&&!slide.logoUrl.isEmpty()) {
            ImageView logo=new ImageView(c);logo.setScaleType(ImageView.ScaleType.FIT_START);
            logo.setAdjustViewBounds(true);
            logo.setContentDescription(slide.title);logo.setVisibility(GONE);
            LinearLayout.LayoutParams logoLp=new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, Ui.dp(c,52));
            logoLp.bottomMargin=Ui.dp(c,4);
            logo.setMaxWidth(Math.round(c.getResources().getDisplayMetrics().widthPixels*0.58f));
            body.addView(logo,0,logoLp);
            ImgLoader.load(slide.logoUrl,slide.headers,800,logo,new ImgLoader.Cb() {
                public void ok(android.graphics.Bitmap b) {logo.setVisibility(VISIBLE);heading.setVisibility(GONE);}
                public void fail() {logo.setVisibility(GONE);heading.setVisibility(VISIBLE);}
            });
        }
        LinearLayout metaRow=new LinearLayout(c);
        metaRow.setOrientation(LinearLayout.HORIZONTAL);
        metaRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams mrp=new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT);
        mrp.topMargin=Ui.gap(c,8);
        if(slide.rating!=null&&!slide.rating.isEmpty()) {
            TextView rating=text("★ "+slide.rating,12,"home.heroRating",false,true);
            rating.setTextColor(Ui.ACCENT);
            LinearLayout.LayoutParams rp=new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT,LayoutParams.WRAP_CONTENT);
            rp.rightMargin=Ui.dp(c,10);
            metaRow.addView(rating,rp);
        }
        if(slide.meta!=null&&!slide.meta.isEmpty()) {
            TextView meta=text(slide.meta,12,"home.heroMeta",false,false);
            meta.setMaxLines(1);
            metaRow.addView(meta,new LinearLayout.LayoutParams(0,LayoutParams.WRAP_CONTENT,1f));
        }
        if(metaRow.getChildCount()>0) body.addView(metaRow,mrp);
        if(slide.desc!=null&&!slide.desc.trim().isEmpty()) {
            TextView description=text(slide.desc.trim().replaceAll("\\s+"," "),12.5f,"home.heroBody",centered,false);
            description.setMaxLines(2);
            LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT,LayoutParams.WRAP_CONTENT);
            p.topMargin=Ui.gap(c,6);body.addView(description,p);
        }
        LinearLayout actions=new LinearLayout(c);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams alp=new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT,LayoutParams.WRAP_CONTENT);
        alp.topMargin=Ui.dp(c,12);
        TextView playBtn=new TextView(c);
        playBtn.setText("▶  "+(slide.playLabel==null||slide.playLabel.isEmpty()?"立即播放":slide.playLabel));
        playBtn.setTextSize(13.5f);
        playBtn.setTextColor(UiStyle.colorContrast(Ui.ACCENT));
        playBtn.setTypeface(null,android.graphics.Typeface.BOLD);
        playBtn.setIncludeFontPadding(false);
        playBtn.setGravity(Gravity.CENTER);
        playBtn.setPadding(Ui.dp(c,18),Ui.dp(c,10),Ui.dp(c,20),Ui.dp(c,10));
        playBtn.setBackground(Ui.round(Ui.ACCENT,Ui.dp(c,99)));
        playBtn.setOnClickListener(v -> { if(callback!=null) callback.onPlay(slide,position); });
        attachPressScale(playBtn);
        UiStyle.protect(playBtn);
        actions.addView(playBtn);
        TextView infoBtn=new TextView(c);
        infoBtn.setText("详情");
        infoBtn.setTextSize(13.5f);
        infoBtn.setTextColor(day ? Ui.TEXT : 0xFFF3F5FA);
        infoBtn.setTypeface(null,android.graphics.Typeface.BOLD);
        infoBtn.setIncludeFontPadding(false);
        infoBtn.setGravity(Gravity.CENTER);
        infoBtn.setPadding(Ui.dp(c,16),Ui.dp(c,10),Ui.dp(c,16),Ui.dp(c,10));
        infoBtn.setBackground(Ui.roundStroke(
                day ? Ui.alpha(Ui.CARD, 0.88f) : 0x4D16181E,
                Ui.dp(c,99),
                Math.max(1,Ui.dp(c,0.8f)),
                day ? Ui.LINE : 0x44FFFFFF));
        infoBtn.setOnClickListener(v -> { if(callback!=null) callback.onInfo(slide,position); });
        attachPressScale(infoBtn);
        LinearLayout.LayoutParams ilp=new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT,LayoutParams.WRAP_CONTENT);
        ilp.leftMargin=Ui.dp(c,10);
        UiStyle.protect(infoBtn);
        actions.addView(infoBtn,ilp);
        body.addView(actions,alp);
        return root;
    }
    private static void attachPressScale(final View view) {
        final android.view.animation.PathInterpolator ease = new android.view.animation.PathInterpolator(0.23f, 1f, 0.32f, 1f);
        view.setOnTouchListener((v, e) -> {
            if (!Theme.get().style.animations) return false;
            int action = e.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                v.animate().cancel();
                v.animate().scaleX(0.97f).scaleY(0.97f).setDuration(120).setInterpolator(ease).start();
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                v.animate().cancel();
                v.animate().scaleX(1f).scaleY(1f).setDuration(160).setInterpolator(ease).start();
            }
            return false;
        });
    }

    private TextView text(String value,float size,String role,boolean centered,boolean bold) {
        boolean day = Theme.get().day;
        TextView text=new TextView(getContext());text.setText(value);text.setTextSize(size);
        text.setTextColor(Theme.get().text);text.setTypeface(null,bold?android.graphics.Typeface.BOLD:android.graphics.Typeface.NORMAL);
        text.setGravity(centered?Gravity.CENTER_HORIZONTAL:Gravity.START);
        text.setIncludeFontPadding(false);text.setEllipsize(TextUtils.TruncateAt.END);
        text.setShadowLayer(Ui.dp(getContext(),day?3f:7f),0f,Ui.dp(getContext(),1f),day?0x55FFFFFF:0xCC000000);
        UiStyle.role(text,role);return text;
    }
}
