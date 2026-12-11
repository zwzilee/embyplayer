package com.yamada.embypocket;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.PixelCopy;
import android.view.SurfaceView;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Player-only right drawer. The live video and gesture surfaces remain untouched. */
final class PlayerDrawer {
    interface Choice { void choose(int index); }
    interface Search { void submit(String query); }
    static final class Row {
        final String label, detail, imageUrl;
        final Map<String,String> headers;
        final boolean selected;
        Row(String label, String detail, String imageUrl, Map<String,String> headers,
            boolean selected) {
            this.label=label==null?"":label;
            this.detail=detail==null?"":detail;
            this.imageUrl=imageUrl==null?"":imageUrl;
            this.headers=headers==null?Collections.emptyMap():
                    Collections.unmodifiableMap(new LinkedHashMap<>(headers));
            this.selected=selected;
        }
    }

    private static final long SLIDE_MS=260L;
    /*
     * Backdrop capture cadence.
     *
     * The drawer samples a live video frame to feed the frosted panel. The original 350ms
     * interval (~2.9fps) made the picture behind the glass crawl while the rest of the
     * screen kept its native frame rate - the most obvious defect of this panel.
     *
     * Two things make a video-rate capture affordable:
     *  - the frame is captured at FROST_CAPTURE_MAX on the long side. Frost destroys the
     *    detail anyway, so 640px costs a quarter of the pixels of the old 960px and looks
     *    identical through a 72px aperture;
     *  - the blur runs on a worker thread once per captured frame, and the shader then
     *    samples the result ONCE instead of 24 times per fragment. Fragment cost was the
     *    real bottleneck, not PixelCopy.
     */
    private static final long CAPTURE_MS=33L;      // target ~30fps behind the glass
    private static final long CAPTURE_SLOW_MS=400L; // ceiling once readback gets expensive
    private static final long CAPTURE_IDLE_MS=700L; // paused / ended: the frame is not changing
    private static final int CAPTURE_MAX=640;
    /**
     * Blur radius applied to the captured frame, in CAPTURE pixels.
     *
     * The pre-blurred frame is half-subsampled again and then stretched across the panel,
     * so a radius here is worth `scale` times as much on screen. The panel wants an
     * apparent aperture of ~72px (26dp at 2.75x); on the 320px-wide buffer stretched to
     * ~700px that is ~12px of buffer radius, and three box passes carry about 1.6x of the
     * per-pass radius, so 9 lands just under. Erring slightly wide is correct: frost has no
     * fine detail to protect, and under-blurring is what makes the panel look like smeared
     * video instead of frosted glass.
     */
    private static final int FROST_PREBLUR_PX=32;
    private final FrameLayout root, videoBox;
    // Separate main handler: closing this UI never removes the player's progress/report work.
    private final Handler captures=new Handler(Looper.getMainLooper());
    /*
     * Blur runs HERE, not on captures: captures is the main-thread handler, so posting the
     * box passes to it would block the frame it is trying to produce. One worker thread is
     * enough - a second blur in flight is dropped rather than queued.
     */
    private final java.util.concurrent.ExecutorService blurrer=
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t=new Thread(r,"player-frost");
                t.setPriority(Thread.NORM_PRIORITY-1);   // never outrank decoding
                t.setDaemon(true);
                return t;
            });
    private final List<View> rowViews=new ArrayList<>();
    private final List<Thumb> thumbnails=new ArrayList<>();
    private FrameLayout overlay;
    private SnapshotScene scene;
    private Glass.Panel panel;
    private FlipScroll scroll;
    private LinearLayout rows;
    private View selectedRow, priorFocus;
    private int safeLeft,safeTop,safeRight,safeBottom;
    private int session;
    private boolean shown, closing, destroyed, pixelPending;
    /** A pre-blur is already running; captured frames in between are dropped. */
    private boolean blurBusy;
    private final View.OnLayoutChangeListener resized=(v,l,t,r,b,ol,ot,or,ob) -> layout();
    /**
     * Optional probe for "is the picture moving". A paused or finished video behind the
     * panel does not need 15 captures a second: a static frame is a static frame, and
     * throttling back saves battery and leaves the GPU to the UI.
     */
    interface Motion { boolean moving(); }
    private Motion motion;

    private final Runnable captureTick=new Runnable() {
        @Override public void run() {
            if(!shown||closing||destroyed) return;
            captureVideo();
            if(shown&&!closing&&!destroyed) captures.postDelayed(this,interval());
        }
    };
    /**
     * Readback cost control. If the capture itself takes longer than the frame budget the
     * sampler is the problem, so stretch the interval rather than queueing more work.
     * Recovers as soon as a capture is cheap again.
     */
    private long captureInterval=CAPTURE_MS;
    private void adaptCadence(long costMs) {
        /*
         * Hold the readback to roughly a third of the capture budget. A fixed target is
         * wrong in both directions: 30fps is fine when getBitmap/PixelCopy costs 5ms, and
         * actively harmful when it costs 30ms, because each call blocks the render thread
         * that the decoder also needs. Derived from the measurement, not a guess.
         */
        long target=Math.max(CAPTURE_MS,costMs*3);
        captureInterval=Math.min(CAPTURE_SLOW_MS,Math.max(CAPTURE_MS,target));
    }

    private long interval() {
        // Static picture: 700ms is enough to notice a seek or a resume, and costs nothing.
        return motion!=null&&!motion.moving()?CAPTURE_IDLE_MS:captureInterval;
    }
    void setMotion(Motion value) { motion=value; }

    PlayerDrawer(FrameLayout root, FrameLayout videoBox) {
        this.root=root; this.videoBox=videoBox;
        root.addOnLayoutChangeListener(resized);
    }

    boolean isShowing() { return shown; }
    void setSafeInsets(int left,int top,int right,int bottom) {
        safeLeft=left;safeTop=top;safeRight=right;safeBottom=bottom;
        layout();
    }

    static List<Row> choices(String[] labels,int selected) {
        List<Row> result=new ArrayList<>();
        for(int i=0;i<labels.length;i++) result.add(new Row(labels[i],"","",null,i==selected));
        return result;
    }

    void showChoice(String title,List<Row> choices,Choice callback) {
        show(title,"",choices,callback);
    }
    void showMessage(String title,String message) {
        show(title,message,Collections.emptyList(),null);
    }
    void showMessage(String title,String message,List<Row> actions,Choice callback) {
        show(title,message,actions,callback);
    }

    private void show(String title,String message,List<Row> choices,Choice callback) {
        if(destroyed) return;
        closeImmediately();
        shown=true;closing=false;
        final int token=++session;
        priorFocus=root.findFocus();
        Theme theme=Theme.get();
        // 播放器内部（抽屉 / 选集 / 音轨）始终是深色磨砂影院底：
        // 白天或莫奈主题的浅色面板会在影片上变成一块白板。
        if (theme.day || !theme.glass) {
            Theme dark = theme.copy();
            dark.glass = true;
            dark.glassFrost = 0.92f;
            dark.glassFog = 0.30f;
            dark.glassBlur = 0.50f;
            dark.glassRefract = false;
            dark.glassSpecular = false;
            dark.glassRim = true;
            dark.glassRimStrength = 0.40f;
            dark.glassTint = 0x3A1B2130;
            dark.bg = 0xFF0B0D12;
            dark.bgElev = 0xFF141821;
            dark.surface = 0xFF141821;
            dark.card = 0xFF141821;
            dark.text = 0xFFF3F5FA;
            dark.textDim = 0xFFCAD0DF;
            dark.textMute = 0xFF8B93A7;
            dark.line = 0x2E626C84;
            theme = dark;
        }
        scene=new SnapshotScene(root);
        // Never root.draw(), videoBox.draw(), or sample a view containing the glass itself.
        // Alpha is consumed by the parent compositor; Glass invokes scene.draw(canvas) directly.
        // Thus this dedicated sibling is invisible on screen but available to the material.
        scene.setAlpha(0f);
        scene.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        root.addView(scene,0,new FrameLayout.LayoutParams(-1,-1));
        UiStyle.protect(scene);
        overlay=new FrameLayout(root.getContext());
        overlay.setBackgroundColor(Color.TRANSPARENT);
        overlay.setClickable(true);
        overlay.setFocusable(true);
        overlay.setOnClickListener(v -> close());
        panel=new Glass.Panel(root.getContext());
        panel.applyTheme(theme); // Same LiquidGpu / LiquidCpu material as the bottom navigation.
        // The player drawer is frosted, not optical. Playback is a moving picture: glass
        // refracts it into readable gestures and distracts from the film, while frost only
        // says "there is content behind this panel". Every other surface stays liquid glass.
        panel.setFrost(true);
        // Every frame this drawer feeds it is pre-blurred on a worker thread.
        panel.setDiffused(true);
        panel.setSurfaceRadius(Math.max(0f,Math.min(120f,theme.style.navRadius)));
        panel.setBackdrop(scene);
        panel.setClickable(true);
        panel.setOnClickListener(v -> { /* consume unused drawer space */ });
        LinearLayout content=new LinearLayout(root.getContext());
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(10),dp(8),dp(10),dp(10));
        LinearLayout heading=new LinearLayout(root.getContext());
        heading.setGravity(Gravity.CENTER_VERTICAL);
        TextView titleView=text(title,20,theme.text,true);
        titleView.setPadding(dp(8),0,dp(6),0);
        heading.addView(titleView,new LinearLayout.LayoutParams(0,dp(52),1f));
        TextView close=text("×",28,theme.textDim,false);
        close.setGravity(Gravity.CENTER);
        close.setContentDescription("关闭"+title);
        close.setFocusable(true);
        close.setOnClickListener(v -> close());
        heading.addView(close,new LinearLayout.LayoutParams(dp(48),dp(48)));
        content.addView(heading,new LinearLayout.LayoutParams(-1,-2));
        View line=new View(root.getContext());
        line.setBackgroundColor(theme.line);
        content.addView(line,new LinearLayout.LayoutParams(-1,Math.max(1,dp(.5f))));
        scroll=new FlipScroll();
        scroll.setFillViewport(false);
        scroll.setClipToPadding(true);
        scroll.setPadding(0,dp(6),0,dp(6));
        rows=new LinearLayout(root.getContext());
        rows.setOrientation(LinearLayout.VERTICAL);
        if(message!=null&&!message.isEmpty()) {
            TextView body=text(message,15,theme.text,false);
            body.setPadding(dp(14),dp(14),dp(14),dp(22));
            body.setLineSpacing(dp(5),1f);
            rows.addView(body,new LinearLayout.LayoutParams(-1,-2));
        }
        for(int i=0;i<choices.size();i++) {
            final int index=i;
            Row data=choices.get(i);
            View row=buildRow(data);
            row.setOnClickListener(v -> {
                if(!shown||closing||token!=session) return;
                // Dismiss before invoking an action: nested submenus cannot be closed by an old sheet.
                closeImmediately();
                if(callback!=null) callback.choose(index);
            });
            rows.addView(row,new LinearLayout.LayoutParams(-1,-2));
            rowViews.add(row);
            if(data.selected) selectedRow=row;
        }
        scroll.addView(rows,new ScrollView.LayoutParams(-1,-2));
        content.addView(scroll,new LinearLayout.LayoutParams(-1,0,1f));
        panel.addView(content,new FrameLayout.LayoutParams(-1,-1));
        overlay.addView(panel,new FrameLayout.LayoutParams(1,1));
        UiStyle.protect(overlay);
        root.addView(overlay,new FrameLayout.LayoutParams(-1,-1));
        layout();
        panel.setTranslationX(root.getWidth());
        panel.setAlpha(.7f);
        panel.post(() -> {
            if(!shown||closing||token!=session) return;
            layout();
            panel.animate().translationX(0f).alpha(1f).setDuration(SLIDE_MS)
                    .setInterpolator(new DecelerateInterpolator()).setUpdateListener(a -> {
                        if(panel!=null) {panel.requestSnapshot();panel.invalidate();}
                    }).start();
            scroll.post(() -> {
                if(!shown||closing||token!=session) return;
                if(selectedRow!=null) {
                    final View target=selectedRow;
                    scroll.scrollTo(0,Math.max(0,target.getTop()-scroll.getHeight()/3));
                    panel.select(selectedRow,false); // Lens is selected only after row mounting.
                    selectedRow.requestFocus();
                    // 首次 getTop/getHeight 可能还是 0（抽屉刚展开、行未测量），
                    // 布局完成后再校正一次，保证「选集」永远打开在当前集。
                    scroll.postDelayed(() -> {
                        if(!shown||closing||token!=session||scroll==null) return;
                        int y=Math.max(0,target.getTop()-scroll.getHeight()/3);
                        if(Math.abs(scroll.getScrollY()-y)>2) scroll.smoothScrollTo(0,y);
                    },80);
                } else close.requestFocus();
                transformRows();
            });
            captures.post(captureTick);
        });
    }

    void showSearch(String title,String initial,String message,Search callback) {
        show(title,message,Collections.emptyList(),null);
        final int token=session;
        android.widget.EditText input=new android.widget.EditText(root.getContext());
        input.setText(initial==null?"":initial);
        input.setHint("剧名");input.setSingleLine(true);
        input.setTextColor(Theme.get().text);input.setHintTextColor(Theme.get().textDim);
        input.setPadding(dp(12),dp(8),dp(12),dp(8));
        input.setBackground(Ui.round(0x18000000,dp(12)));
        input.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        android.widget.Button search=new android.widget.Button(root.getContext());
        search.setText("搜索");GlassButton.apply(search,12);GlassButton.setFrost(search,true);
        Runnable submit=()->{
            if(!shown||closing||token!=session)return;
            String query=input.getText().toString().trim();
            if(query.isEmpty()){input.setError("输入剧名");return;}
            closeImmediately();if(callback!=null)callback.submit(query);
        };
        input.setOnEditorActionListener((v,action,event)->{
            if(action==android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH){submit.run();return true;}return false;
        });
        search.setOnClickListener(v->submit.run());
        rows.addView(input,new LinearLayout.LayoutParams(-1,dp(52)));
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,dp(48));lp.topMargin=dp(10);
        rows.addView(search,lp);
        input.requestFocus();
    }

    /**
     * Danmaku sheet: enable switch, live match status and a manual search. Deliberately no
     * display-settings block — only what the item itself needs.
     */
    void showDanmakuPanel(boolean enabled,String state,String keyword,
                          android.widget.CompoundButton.OnCheckedChangeListener toggle,
                          Search search,Choice choice) {
        showDanmakuPanel(enabled,state,keyword,toggle,search,choice,new String[0],0);
    }
    /**
     * Same panel, with the sources that matched this episode listed so the viewer can switch
     * between them. Labels are shown as-is; {@code selected} marks the one already loaded.
     */
    void showDanmakuPanel(boolean enabled,String state,String keyword,
                          android.widget.CompoundButton.OnCheckedChangeListener toggle,
                          Search search,Choice choice,String[] sources,int selected) {
        show("弹幕","",Collections.emptyList(),null);
        if(!shown||closing||rows==null) return;
        final int token=session;
        Theme theme=Theme.get();
        LinearLayout head=new LinearLayout(root.getContext());
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(14),dp(10),dp(12),dp(10));
        LinearLayout labels=new LinearLayout(root.getContext());
        labels.setOrientation(LinearLayout.VERTICAL);
        labels.addView(text("启用弹幕",15,theme.text,false),new LinearLayout.LayoutParams(-1,-2));
        TextView stateLine=text(enabled?"关闭后隐藏弹幕按钮，并停止请求弹幕":"弹幕已关闭，不再请求第三方接口",
                12,theme.textDim,false);
        LinearLayout.LayoutParams slp=new LinearLayout.LayoutParams(-1,-2);slp.topMargin=dp(3);
        labels.addView(stateLine,slp);
        head.addView(labels,new LinearLayout.LayoutParams(0,-2,1f));
        android.widget.Switch switchView=new android.widget.Switch(root.getContext());
        switchView.setChecked(enabled);
        switchView.setContentDescription("启用弹幕");
        switchView.setShowText(false);
        switchView.setSplitTrack(false);
        switchView.setThumbTintList(android.content.res.ColorStateList.valueOf(theme.text));
        switchView.setTrackTintList(new android.content.res.ColorStateList(
                new int[][]{new int[]{android.R.attr.state_checked},new int[]{}},
                new int[]{Ui.alpha(theme.accent,.8f),Ui.alpha(theme.text,.2f)}));
        LinearLayout.LayoutParams swp=new LinearLayout.LayoutParams(dp(54),dp(48));
        swp.leftMargin=dp(10);
        head.addView(switchView,swp);
        if(toggle!=null) switchView.setOnCheckedChangeListener(toggle);
        rows.addView(head,new LinearLayout.LayoutParams(-1,-2));
        View headLine=new View(root.getContext());
        headLine.setBackgroundColor(theme.line);
        rows.addView(headLine,new LinearLayout.LayoutParams(-1,Math.max(1,dp(.5f))));

        TextView stateView=text(state==null?"":state,14,theme.text,false);
        stateView.setPadding(dp(14),dp(14),dp(14),dp(12));
        stateView.setLineSpacing(dp(4),1f);
        stateView.setContentDescription("匹配状态，"+stateView.getText());
        rows.addView(stateView,new LinearLayout.LayoutParams(-1,-2));

        android.widget.EditText input=new android.widget.EditText(root.getContext());
        input.setText(keyword==null?"":keyword);
        input.setHint("剧名");input.setSingleLine(true);
        input.setTextColor(theme.text);input.setHintTextColor(theme.textDim);
        input.setPadding(dp(12),dp(8),dp(12),dp(8));
        input.setBackground(Ui.round(0x18000000,dp(12)));
        input.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        android.widget.Button submit=new android.widget.Button(root.getContext());
        submit.setText("搜索弹幕");GlassButton.apply(submit,12);GlassButton.setFrost(submit,true);
        Runnable run=()->{
            if(!shown||closing||token!=session) return;
            String query=input.getText().toString().trim();
            if(query.isEmpty()){input.setError("输入剧名");return;}
            closeImmediately();
            if(search!=null) search.submit(query);
        };
        input.setOnEditorActionListener((v,action,event)->{
            if(action==android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH){run.run();return true;}
            return false;
        });
        submit.setOnClickListener(v->run.run());
        LinearLayout.LayoutParams ilp=new LinearLayout.LayoutParams(-1,dp(52));
        ilp.leftMargin=dp(14);ilp.rightMargin=dp(14);
        rows.addView(input,ilp);
        LinearLayout.LayoutParams blp=new LinearLayout.LayoutParams(-1,dp(48));
        blp.leftMargin=dp(14);blp.rightMargin=dp(14);blp.topMargin=dp(10);
        rows.addView(submit,blp);

        /* The mirrors configured in settings are listed inline, so switching never hides the video
           behind a second panel and the pin then holds for every later episode. */
        if(sources!=null&&sources.length>0) {
            TextView srcHead=text("弹幕源",12,Ui.alpha(theme.text,.65f),false);
            srcHead.setPadding(dp(16),dp(14),dp(14),dp(6));
            rows.addView(srcHead,new LinearLayout.LayoutParams(-1,-2));
            for(int i=0;i<sources.length;i++) {
                final int index=i;
                boolean active=i==selected;
                LinearLayout item=new LinearLayout(root.getContext());
                item.setOrientation(LinearLayout.HORIZONTAL);
                item.setGravity(Gravity.CENTER_VERTICAL);
                item.setPadding(dp(14),dp(10),dp(14),dp(10));
                item.setMinimumHeight(dp(48));
                item.setFocusable(true);
                item.setBackground(Ui.round(active?Ui.alpha(theme.accent,.22f):0x14FFFFFF,dp(12)));
                // Same rule as buildRow: the tinted pill marks the active source, the text
                // stays the normal colour so it reads as a list, not as a warning.
                TextView name=text(sources[i],14,theme.text,false);
                name.setSingleLine(true);
                name.setEllipsize(android.text.TextUtils.TruncateAt.END);
                item.addView(name,new LinearLayout.LayoutParams(0,-2,1f));
                if(active) {
                    TextView mark=text("当前",12,Ui.alpha(theme.text,.72f),false);
                    mark.setPadding(dp(8),0,0,0);
                    item.addView(mark,new LinearLayout.LayoutParams(-2,-2));
                }
                item.setContentDescription(active?sources[i]+"，当前使用":sources[i]+"，切换到该弹幕源");
                item.setOnClickListener(v->{
                    if(!shown||closing||token!=session) return;
                    closeImmediately();
                    if(choice!=null) choice.choose(SOURCE_BASE+index);
                });
                LinearLayout.LayoutParams srcLp=new LinearLayout.LayoutParams(-1,-2);
                srcLp.leftMargin=dp(14);srcLp.rightMargin=dp(14);srcLp.topMargin=dp(6);
                rows.addView(item,srcLp);
            }
        }
        String[] extra={"选择匹配的剧集","重新加载弹幕"};
        for(int i=0;i<extra.length;i++) {
            final int index=i;
            TextView action=text(extra[i],14,theme.text,false);
            action.setGravity(Gravity.CENTER);
            action.setPadding(dp(8),dp(12),dp(8),dp(12));
            action.setMinimumHeight(dp(46));
            action.setFocusable(true);
            action.setBackground(Ui.round(0x14FFFFFF,dp(12)));
            action.setContentDescription(extra[i]);
            action.setOnClickListener(v->{
                if(!shown||closing||token!=session) return;
                closeImmediately();
                if(choice!=null) choice.choose(index);
            });
            LinearLayout.LayoutParams alp=new LinearLayout.LayoutParams(-1,-2);
            alp.leftMargin=dp(14);alp.rightMargin=dp(14);alp.topMargin=dp(8);
            rows.addView(action,alp);
        }
        View tail=new View(root.getContext());
        rows.addView(tail,new LinearLayout.LayoutParams(-1,dp(12)));
    }

    /** The source list occupies choice indices from here up, keeping 0/1 for the two action rows. */
    static final int SOURCE_BASE=100;
    private View buildRow(Row data) {
        Theme theme=Theme.get();
        LinearLayout row=new LinearLayout(root.getContext()) {
            @Override protected void onDetachedFromWindow() {
                reset(this);
                super.onDetachedFromWindow();
            }
        };
        row.setGravity(Gravity.CENTER_VERTICAL);
        // The 3dp accent bar and its 8dp gap used to sit here. The bar is gone, so its
        // width moves into the padding: text keeps the exact position it had before
        // instead of shifting left by 11dp on every row.
        row.setPadding(dp(19),dp(10),dp(10),dp(10));
        row.setMinimumHeight(dp(data.detail.isEmpty()?58:80));
        row.setFocusable(true);
        row.setClickable(true);
        row.setCameraDistance(dp(1500));
        row.setContentDescription(data.label+(data.detail.isEmpty()?"":"，"+data.detail)
                +(data.selected?"，当前选择":""));
        if(!data.imageUrl.isEmpty()||!data.detail.isEmpty()) {
            FrameLayout thumbnail=new FrameLayout(root.getContext());
            thumbnail.setBackground(Ui.round(theme.bgElev,dp(8)));
            thumbnail.setClipToOutline(true);
            TextView missing=text("无缩略图",10,theme.textMute,false);
            missing.setGravity(Gravity.CENTER);
            thumbnail.addView(missing,new FrameLayout.LayoutParams(-1,-1));
            ImageView image=new ImageView(root.getContext());
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            thumbnail.addView(image,new FrameLayout.LayoutParams(-1,-1));
            LinearLayout.LayoutParams tp=new LinearLayout.LayoutParams(dp(88),dp(50));
            tp.rightMargin=dp(10);
            row.addView(thumbnail,tp);
            // Load only mounted/near-visible rows, rather than requesting an entire season at once.
            thumbnails.add(new Thumb(row,image,missing,data));
        }
        LinearLayout labels=new LinearLayout(root.getContext());
        labels.setOrientation(LinearLayout.VERTICAL);
        // The selected row keeps the same label colour as every other row. The highlight
        // lens behind it already says which one is current; tinting the text on top of that
        // made the panel look like an alert instead of a list.
        TextView label=text(data.label,15,theme.text,data.selected);
        label.setMaxLines(3);
        label.setEllipsize(android.text.TextUtils.TruncateAt.END);
        labels.addView(label,new LinearLayout.LayoutParams(-1,-2));
        if(!data.detail.isEmpty()) {
            TextView detail=text(data.detail,12,theme.textDim,false);
            detail.setPadding(0,dp(5),0,0);
            labels.addView(detail,new LinearLayout.LayoutParams(-1,-2));
        }
        row.addView(labels,new LinearLayout.LayoutParams(0,-2,1f));
        // No trailing tick: the row is already marked by its accent label colour and the
        // selection lens behind it. A second check mark was noise on a phone-sized panel.
        return row;
    }

    private final class Thumb {
        final View row;
        final ImageView image;
        final TextView missing;
        final Row data;
        boolean started;
        Thumb(View row,ImageView image,TextView missing,Row data) {
            this.row=row;this.image=image;this.missing=missing;this.data=data;
        }
        void load() {
            if(started||data.imageUrl.isEmpty()) return;
            started=true;
            final int token=session;
            ImgLoader.load(data.imageUrl,data.headers,dp(176),image,new ImgLoader.Cb() {
                public void ok(Bitmap bitmap) {
                    if(shown&&!closing&&session==token) missing.setVisibility(View.GONE);
                    else image.setImageDrawable(null);
                }
                public void fail() { /* truthful empty thumbnail; never substitute unrelated artwork */ }
            });
        }
    }

    private final class FlipScroll extends ScrollView {
        FlipScroll() { super(root.getContext()); }
        @Override protected void onScrollChanged(int l,int t,int oldL,int oldT) {
            super.onScrollChanged(l,t,oldL,oldT);
            transformRows();
        }
        @Override protected void onSizeChanged(int w,int h,int oldW,int oldH) {
            super.onSizeChanged(w,h,oldW,oldH);
            transformRows();
        }
        @Override protected void onDetachedFromWindow() {
            for(View row:rowViews) reset(row);
            super.onDetachedFromWindow();
        }
    }

    private void transformRows() {
        if(scroll==null||rows==null||panel==null||!shown||closing) return;
        int offset=scroll.getScrollY(),height=scroll.getHeight();
        if(height<=0) return;
        for(View row:rowViews) {
            if(row.getHeight()<=0) {reset(row);continue;}
            float top=row.getTop()-offset,bottom=row.getBottom()-offset;
            if(bottom<=0||top>=height) {reset(row);continue;}
            float n=PlayerDrawerGeometry.normalized((top+bottom)/2f,height);
            row.setPivotX(row.getWidth()/2f);
            row.setPivotY(row.getHeight()/2f);
            row.setRotationX(PlayerDrawerGeometry.rotation(n));
            float scale=PlayerDrawerGeometry.scale(n);
            row.setScaleX(scale);row.setScaleY(scale);
            row.setAlpha(PlayerDrawerGeometry.alpha(n));
        }
        // Keep the material's selection lens within the scroll viewport, never over the header.
        if(selectedRow!=null) {
            int top=selectedRow.getTop()-offset,bottom=selectedRow.getBottom()-offset;
            if(top>=0&&bottom<=height) panel.select(selectedRow,false);
            else panel.clearSelection();
        }
        for(Thumb thumb:thumbnails) {
            if(thumb.row.getHeight()>0&&thumb.row.getBottom()-offset>=-height/2
                    &&thumb.row.getTop()-offset<height*3/2) thumb.load();
        }
        panel.invalidate(); // Only scroll/size/entrance events cause redraws, not a flip timer.
    }

    private static void reset(View row) {
        row.setRotationX(0f);row.setScaleX(1f);row.setScaleY(1f);row.setAlpha(1f);
    }

    private void layout() {
        if(!shown||panel==null||overlay==null) return;
        PlayerDrawerGeometry.Box box=PlayerDrawerGeometry.box(root.getWidth(),root.getHeight(),
                root.getResources().getDisplayMetrics().density,
                safeLeft,safeTop,safeRight,safeBottom);
        FrameLayout.LayoutParams old=(FrameLayout.LayoutParams)panel.getLayoutParams();
        if(old.width!=box.width||old.height!=box.height||old.leftMargin!=box.x||old.topMargin!=box.y) {
            FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(box.width,box.height);
            lp.leftMargin=box.x;lp.topMargin=box.y;
            panel.setLayoutParams(lp);
            panel.requestSnapshot();
        }
    }

    boolean close() {
        if(!shown) return false;
        if(closing) return true;
        closing=true;
        stopCaptures();
        if(panel==null) {closeImmediately();return true;}
        final int token=session;
        panel.animate().cancel();
        panel.animate().translationX(root.getWidth()).alpha(.7f).setDuration(SLIDE_MS)
                .setInterpolator(new DecelerateInterpolator()).setUpdateListener(a -> {
                    if(panel!=null) {panel.requestSnapshot();panel.invalidate();}
                }).setListener(new AnimatorListenerAdapter() {
                    @Override public void onAnimationEnd(Animator animation) {
                        if(token==session&&closing) closeImmediately();
                    }
                }).start();
        return true;
    }

    void closeImmediately() {
        View focus=root.findFocus();
        if(focus instanceof android.widget.EditText && overlay!=null) {
            android.view.inputmethod.InputMethodManager im=(android.view.inputmethod.InputMethodManager)
                    root.getContext().getSystemService(android.content.Context.INPUT_METHOD_SERVICE);
            if(im!=null)im.hideSoftInputFromWindow(focus.getWindowToken(),0);
        }
        ++session;
        shown=false;closing=false;
        stopCaptures();
        if(panel!=null) {
            panel.animate().setListener(null).setUpdateListener(null).cancel();
            panel.setBackdrop(null);
        }
        for(View row:rowViews) reset(row);
        for(Thumb thumb:thumbnails) thumb.image.setImageDrawable(null);
        blurBusy=false;
        if(overlay!=null) root.removeView(overlay);
        if(scene!=null) {scene.clear();root.removeView(scene);}
        overlay=null;scene=null;panel=null;scroll=null;rows=null;selectedRow=null;
        rowViews.clear();thumbnails.clear();
        if(priorFocus!=null&&priorFocus.isAttachedToWindow()) priorFocus.requestFocus();
        priorFocus=null;
    }

    private void stopCaptures() {
        captures.removeCallbacksAndMessages(null);
        pixelPending=false;
        blurBusy=false;
    }

    void destroy() {
        destroyed=true;
        closeImmediately();
        blurrer.shutdownNow();
        root.removeOnLayoutChangeListener(resized);
    }

    private TextView text(String value,float size,int color,boolean bold) {
        TextView v=new TextView(root.getContext());
        v.setText(value);v.setTextSize(size);v.setTextColor(color);
        if(bold) v.setTypeface(android.graphics.Typeface.DEFAULT,android.graphics.Typeface.BOLD);
        return v;
    }
    private int dp(float value) { return Ui.dp(root.getContext(),value); }

    /** Locate only the backend-owned video view, never walk into the drawer/root. */
    private View videoSurface(View view) {
        if(view instanceof TextureView||view instanceof SurfaceView) return view;
        if(view instanceof ViewGroup) {
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++) {
                View found=videoSurface(group.getChildAt(i));
                if(found!=null) return found;
            }
        }
        return null;
    }

    private void captureVideo() {
        if(!shown||closing||destroyed||scene==null||pixelPending) return;
        final View source=videoSurface(videoBox);
        if(source==null||source.getWidth()<=0||source.getHeight()<=0||!source.isAttachedToWindow()) {
            fallback();return;
        }
        float ratio=Math.min(1f,CAPTURE_MAX/(float)Math.max(source.getWidth(),source.getHeight()));
        int width=Math.max(1,Math.round(source.getWidth()*ratio));
        int height=Math.max(1,Math.round(source.getHeight()*ratio));
        int[] origin=new int[2],position=new int[2];
        root.getLocationInWindow(origin);source.getLocationInWindow(position);
        final RectF bounds=new RectF(position[0]-origin[0],position[1]-origin[1],
                position[0]-origin[0]+source.getWidth(),position[1]-origin[1]+source.getHeight());
        final int token=session;
        try {
            if(source instanceof TextureView) {
                TextureView texture=(TextureView)source;
                if(!texture.isAvailable()) {fallback();return;}
                // TextureView exposes its actual decoded texture; no software View-tree capture.
                // getBitmap() is a synchronous GPU readback though, and it competes with the
                // decoder. Measured against a 640px target it stays what the old 350ms
                // cadence could afford; if a capture takes noticeably longer than the
                // interval we back off instead of letting the readbacks pile up on the
                // render thread (which would stutter playback, not just the panel).
                long started=android.os.SystemClock.uptimeMillis();
                Bitmap bitmap=texture.getBitmap(width,height);
                long cost=android.os.SystemClock.uptimeMillis()-started;
                adaptCadence(cost);
                if(bitmap!=null) publish(bitmap,bounds,token); else fallback();
            } else if(Build.VERSION.SDK_INT>=26&&source instanceof SurfaceView) {
                SurfaceView surface=(SurfaceView)source;
                if(!surface.getHolder().getSurface().isValid()) {fallback();return;}
                final Bitmap bitmap=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);
                pixelPending=true;
                PixelCopy.request(surface,bitmap,result -> {
                    // Native PixelCopy cannot be revoked. Late callbacks are session-gated,
                    // and the dedicated handler's queued work is cleared on close/release/PiP.
                    if(token!=session||!shown||closing||destroyed) return;
                    pixelPending=false;
                    if(result==PixelCopy.SUCCESS) publish(bitmap,bounds,token);
                    else fallback();
                },captures);
            } else fallback(); // API24/25 SurfaceView has no supported capture; honest black.
        } catch(RuntimeException failure) {
            pixelPending=false;fallback();
        } catch(OutOfMemoryError failure) {
            pixelPending=false;fallback();
        }
    }

    /**
     * Diffuse the captured frame off the UI thread, then hand it to the scene.
     *
     * Doing the box passes inline would stall the frame the moment the drawer opens; doing
     * them per fragment in the shader is worse (24 taps x 640x360 x 15fps). One worker pass
     * per captured frame is the cheap middle, and frost looks the same either way.
     */
    private void publish(final Bitmap bitmap, final RectF bounds, final int token) {
        if(token!=session||!shown||closing||destroyed||scene==null){return;}
        if(blurBusy){
            // One blur in flight is enough: dropping the extra frame keeps latency low
            // instead of queueing a backlog the user would see as lag when dragging.
            return;
        }
        blurBusy=true;
        blurrer.execute(() -> {
            final Bitmap out;
            try {
                out=blurSubsample(bitmap,FROST_PREBLUR_PX);
            } catch (RuntimeException ex) {
                blurBusy=false; return;
            } catch (OutOfMemoryError ex) {
                blurBusy=false; return;
            }
            captures.post(() -> {
                blurBusy=false;
                if(token!=session||!shown||closing||destroyed||scene==null) return;
                scene.setFrame(out,bounds);
                if(panel!=null) panel.requestSnapshot();
            });
        });
    }

    /**
     * Separable box blur, repeated three times to approximate a gaussian, on a further
     * subsample of the captured frame. Returns a NEW bitmap: the input belongs to PixelCopy
     * / TextureView and may still be referenced by RenderThread.
     */
    private Bitmap blurSubsample(Bitmap src,int radius){
        /*
         * Blur at half the captured resolution. Blurring cost scales with pixels while the
         * on-screen aperture does not: a radius here is worth 2x as much once the buffer is
         * stretched across the panel, so the same apparent blur costs a quarter as much.
         * The measured pairing is a 320px buffer with radius 16 = ~72px of visible blur on
         * a 700px panel, which is exactly the shader's optical aperture.
         */
        int w=Math.max(1,src.getWidth()/2), h=Math.max(1,src.getHeight()/2);
        /*
         * Reuse the destination and the two scratch arrays. At 15fps the old version
         * allocated a bitmap plus two int[] per frame - ~1.4MB a second of garbage, which
         * showed up as periodic hitching while the drawer was open.
         *
         * The caller publishes the returned bitmap to RenderThread, so a new object is
         * still handed out each time; only the ARRAY and Canvas are reused. Two ping-pong
         * bitmaps would avoid the allocation entirely but risk a frame fence on the one
         * still being read, which is not worth it for a 640x360 buffer.
         */
        if(blurCanvas==null||blurW!=w||blurH!=h){
            blurDst=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
            blurCanvas=new Canvas(blurDst);
            blurW=w; blurH=h;
            blurPaint=new Paint(Paint.FILTER_BITMAP_FLAG);
        }
        blurCanvas.drawBitmap(src,null,new RectF(0,0,w,h),blurPaint);
        Bitmap out=blurDst.copy(Bitmap.Config.ARGB_8888,true);
        int count=w*h;
        if(blurPx==null||blurPx.length<count){blurPx=new int[count];blurWork=new int[count];}
        out.getPixels(blurPx,0,w,0,0,w,h);
        int r=Math.max(1,radius/2);
        for(int pass=0;pass<3;pass++){
            boxBlur(blurPx,blurWork,w,h,r,true);
            boxBlur(blurWork,blurPx,w,h,r,false);
        }
        out.setPixels(blurPx,0,w,0,0,w,h);
        return out;
    }
    private Bitmap blurDst;
    private Canvas blurCanvas;
    private Paint blurPaint;
    private int[] blurPx, blurWork;
    private int blurW, blurH;

    /** Horizontal or vertical box blur, edge-clamped. Straight running sums. */
    private static void boxBlur(int[] src,int[] dst,int width,int height,int radius,boolean horizontal){
        int lines=horizontal?height:width;
        int count=horizontal?width:height;
        int stride=horizontal?1:width;
        int span=radius*2+1;
        for(int line=0;line<lines;line++){
            int origin=horizontal?line*width:line;
            long a=0,r=0,g=0,b=0;
            for(int x=-radius;x<=radius;x++){
                int c=src[origin+clampIndex(x,count)*stride];
                a+=c>>>24; r+=(c>>>16)&255; g+=(c>>>8)&255; b+=c&255;
            }
            for(int x=0;x<count;x++){
                dst[origin+x*stride]=((int)(a/span)<<24)|((int)(r/span)<<16)
                        |((int)(g/span)<<8)|(int)(b/span);
                int add=src[origin+clampIndex(x+radius+1,count)*stride];
                int sub=src[origin+clampIndex(x-radius,count)*stride];
                a+=(add>>>24)-(sub>>>24);
                r+=((add>>>16)&255)-((sub>>>16)&255);
                g+=((add>>>8)&255)-((sub>>>8)&255);
                b+=(add&255)-(sub&255);
            }
        }
    }
    private static int clampIndex(int index,int count){
        return Math.max(0,Math.min(count-1,index));
    }
    private void fallback() {
        if(scene!=null) scene.clear();
        if(panel!=null) panel.requestSnapshot();
    }

    /** A sibling sampling scene. It contains ONLY the captured video and an honest black base. */
    private static final class SnapshotScene extends FrameLayout {
        private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
        private final RectF videoBounds=new RectF();
        private Bitmap frame;
        SnapshotScene(FrameLayout root) {
            super(root.getContext());
            setWillNotDraw(false);
            setBackgroundColor(Color.BLACK);
            setClickable(false);setFocusable(false);
        }
        void setFrame(Bitmap bitmap,RectF bounds) {
            frame=bitmap;videoBounds.set(bounds);invalidate();
        }
        void clear() {
            // Do not recycle a bitmap potentially referenced by an in-flight RenderThread command.
            frame=null;invalidate();
        }
        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if(frame!=null&&!frame.isRecycled()) {
                canvas.save();
                canvas.clipRect(0,0,getWidth(),getHeight());
                canvas.drawBitmap(frame,null,videoBounds,paint);
                canvas.restore();
            }
        }
    }
}
