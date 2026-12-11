package com.yamada.embypocket;

import android.content.Context;
import android.app.AlertDialog;
import android.widget.ImageView;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.drawable.RippleDrawable;
import android.view.KeyEvent;
import android.view.ViewGroup;
import android.graphics.Typeface;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup.LayoutParams;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Server list plus the add / edit sheet - the only way in, same as the web
 * build after the text-import button was removed. Login happens on save; a
 * failed login keeps the sheet open with the server still unsaved.
 */
final class ServersPage extends ScrollView {

    interface Done {
        void onChanged();
        default void onRemoved(){onChanged();}
        /** Tap a server card: make it current and show the home page. */
        default void onOpen(String serverId){onChanged();}
    }

    private final Context ctx;
    private final Store store;
    private final Done done;
    private PageHost pageHost;
    private final LinearLayout list;
    private LinearLayout header;
    /** false = 服务器, true = 秘密基地. */
    private boolean vaultMode;
    private android.view.View capsule;
    private TextView capsuleLabel;
    private android.view.View addButton;
    private android.view.View refreshButton;
    private TextView pageTitle;
    interface Scene {View backdrop();}
    private final ServerConnections connections;
    private final Scene scene;
    private final java.util.List<Glass.Panel> serverPanels=new java.util.ArrayList<>();
    private final java.util.List<String> panelIds=new java.util.ArrayList<>();
    private final java.util.List<TextView> panelLabels=new java.util.ArrayList<>();
    private final java.util.List<ServerIconView> panelIcons=new java.util.ArrayList<>();
    private final java.util.List<Card> cards=new java.util.ArrayList<>();
    private static final class Card {
        final Glass.Panel panel;final TextView name;final LinearLayout labels;final View more;
        String detail;boolean styled,failed;
        Card(Glass.Panel panel,TextView name,LinearLayout labels,View more){this.panel=panel;this.name=name;this.labels=labels;this.more=more;}
    }
    private FrameLayout menuOverlay;
    private Glass.Panel menuPanel;
    private View menuAnchor;
    private boolean released;
    private FrameLayout editorOverlay;
    /** 编辑浮层里挂着的扫码服务，关浮层时按这个 tag 取出来停掉。 */
    private static final int SCAN_TAG = "server.scan".hashCode();
    private long statsGeneration;
    /** Long press lifts one card; dragging it past others reorders the list. */
    private boolean dragging;
    private String draggingId="";
    private View draggingView;
    private final java.util.List<View> dragCards=new java.util.ArrayList<>();
    private int dragFrom,dragTo,dragStep;
    private float dragDownRawY,dragTopInList;
    private boolean dragMoved;
    private final android.os.Handler dragHandler=new android.os.Handler(android.os.Looper.getMainLooper());
    private Runnable dragPending;
    private TextView summary;
    private final java.util.concurrent.ExecutorService statsWork = java.util.concurrent.Executors.newFixedThreadPool(2,
            r -> { Thread t = new Thread(r, "server-summary"); t.setDaemon(true); return t; });
    private final View.OnLayoutChangeListener menuLayout=(v,l,t,r,b,ol,ot,or,ob)->positionMenu();
    void refreshConnections(){if(!released)render();}
    void refreshIcons(){for(ServerIconView icon:panelIcons)icon.refresh();}

    void setPageHost(PageHost host){this.pageHost=host;}

    void applyStyle() {
        if(released)return;
        dismissMenu();
        setBackgroundColor(Ui.veil());
        int pad = Math.max(Ui.dp(ctx,20), Ui.pagePad(ctx));
        pad += LayoutConfig.sideInset(ctx, getResources().getDisplayMetrics().widthPixels);
        if (header != null) header.setPadding(pad, Ui.gap(ctx, 16), pad, Ui.gap(ctx, 8));
        list.setPadding(pad, Ui.gap(ctx, 6), pad, Ui.gap(ctx, 40));
        for(int i=0;i<serverPanels.size();i++){
            boolean failed=connections!=null&&connections.failed(panelIds.get(i));
            serverPanels.get(i).applyTheme(failed?ServerConnections.failureTheme(Theme.get()):Theme.get());
            TextView label=panelLabels.get(i);UiStyle.applyTree(label,"servers");
            label.setBackground(null);label.setTextColor(failed?Ui.errorText(ctx):Ui.TEXT);
            panelIcons.get(i).setDefaultTint(failed?Ui.errorText(ctx):Ui.TEXT_DIM);
            cards.get(i).detail=null;
            Server live=store.server(panelIds.get(i));if(live!=null)updateCard(cards.get(i),live,panelIcons.get(i));
        }
        for(int i=0;i<list.getChildCount();i++)if(list.getChildAt(i) instanceof EmptyStateView)((EmptyStateView)list.getChildAt(i)).applyStyle();
        UiStyle.applyTree(this, "servers");
    }
    @Override protected void onMeasure(int widthSpec,int heightSpec){
        super.onMeasure(widthSpec,heightSpec);
        if(list.getChildCount()==1&&list.getChildAt(0) instanceof EmptyStateView){
            int available=EmptyStateGeometry.available(getMeasuredHeight(),getPaddingTop(),getPaddingBottom(),header.getMeasuredHeight()+list.getPaddingTop(),list.getPaddingBottom());
            if(((EmptyStateView)list.getChildAt(0)).fit(available))super.onMeasure(widthSpec,heightSpec);
        }
    }

    ServersPage(Context ctx, Store store, Done done) {this(ctx,store,done,null,null);}
    /** Opens straight into the vault list (used by VaultActivity). */
    ServersPage(Context ctx, Store store, Done done, boolean vault, Scene scene) {
        this(ctx, store, done, null, scene);
        vaultMode = vault;
        if (vault) Vault.unlock();
        render();
    }
    ServersPage(Context ctx,Store store,Done done,ServerConnections connections,Scene scene) {
        super(ctx);
        this.connections=connections;this.scene=scene;
        this.ctx = ctx;
        this.store = store;
        this.done = done;
        setBackgroundColor(Ui.veil());
        setFillViewport(true);
        setClipToPadding(false);
        UiStyle.role(this, "servers");

        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        addView(root, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        LinearLayout head = new LinearLayout(ctx);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(Ui.dp(ctx, 17), Ui.dp(ctx, 16), Ui.dp(ctx, 12), Ui.dp(ctx, 8));
        header = head;
        root.addView(head);

        // Capsule on the left: shows the current list and expands into a floating menu.
        capsule=buildCapsule();
        head.addView(capsule);

        TextView title = new TextView(ctx);
        pageTitle = title;
        title.setText("服务器");
        title.setTextColor(Ui.TEXT);
        title.setTextSize(24);
        title.setTypeface(null, Typeface.BOLD);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = Ui.dp(ctx, 10);
        UiStyle.role(title, "servers.title");
        head.addView(title, tlp);

        Glass.Panel add=chromeButton(0,"添加服务器");
        addButton=add;
        add.setOnClickListener(v->editSheet(null));
        head.addView(add,new LinearLayout.LayoutParams(Ui.dp(ctx,44),Ui.dp(ctx,44)));
        Glass.Panel refresh=chromeButton(1,"刷新服务器状态与媒体数量");
        refreshButton=refresh;
        LinearLayout.LayoutParams refreshLp=new LinearLayout.LayoutParams(Ui.dp(ctx,44),Ui.dp(ctx,44));
        refreshLp.leftMargin=Ui.dp(ctx,8);head.addView(refresh,refreshLp);
        refresh.setOnClickListener(v->refreshAll());
        UiStyle.protect(head);
        summary = new TextView(ctx); summary.setTextSize(12); summary.setTextColor(Ui.TEXT_DIM);
        int sumPad = Math.max(Ui.dp(ctx, 20), Ui.pagePad(ctx));
        summary.setPadding(sumPad, 0, sumPad, Ui.dp(ctx, 8));
        UiStyle.protect(summary); root.addView(summary,new LinearLayout.LayoutParams(-1,-2));

        list = new LinearLayout(ctx);
        list.setOrientation(LinearLayout.VERTICAL);
        // A dragged card may travel below the last row; nothing on this path may clip it.
        setClipChildren(false);
        setClipToPadding(false);
        list.setClipChildren(false);
        list.setClipToPadding(false);
        list.setPadding(Ui.dp(ctx, 12), Ui.dp(ctx, 6), Ui.dp(ctx, 12), Ui.dp(ctx, 40));
        root.setClipChildren(false);
        root.addView(list);
        render();
        applyStyle();
    }

    /** Pill showing which list is open; tap expands the menu in the reference style. */
    private android.view.View buildCapsule(){
        // Same glass as the + / refresh buttons: a fixed 44dp pane with the label inside.
        Glass.Panel shell=new Glass.Panel(ctx);
        shell.setSurfaceRadius(100);
        shell.setClearDensity(.27f);
        shell.applyTheme(Theme.get());
        if(scene!=null)shell.setBackdrop(scene.backdrop());
        TextView pill=new TextView(ctx);
        pill.setText(vaultMode?"秘密基地":"服务器");
        pill.setTextSize(14);
        pill.setTextColor(Ui.TEXT);
        pill.setAlpha(1f);
        pill.setGravity(Gravity.CENTER);
        pill.setSingleLine(true);
        pill.setIncludeFontPadding(false);
        pill.setPadding(Ui.dp(ctx,18),0,Ui.dp(ctx,18),0);
        shell.addView(pill,new FrameLayout.LayoutParams(-1,Ui.dp(ctx,44),Gravity.CENTER));
        // Reserve the width of the longest label up front, otherwise the pill is
        // measured against the short text and "秘密基地 ▾" gets clipped when shown.
        String longest = "秘密基地 ▾";
        pill.setText(longest);
        pill.measure(android.view.View.MeasureSpec.makeMeasureSpec(0,android.view.View.MeasureSpec.UNSPECIFIED),
                android.view.View.MeasureSpec.makeMeasureSpec(Ui.dp(ctx,44),android.view.View.MeasureSpec.EXACTLY));
        int w=pill.getMeasuredWidth();
        pill.setText(vaultMode?"秘密基地 ▾":"服务器 ▾");
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(Math.max(w,Ui.dp(ctx,72))+Ui.dp(ctx,6),Ui.dp(ctx,44));
        lp.rightMargin=Ui.dp(ctx,10);
        shell.setLayoutParams(lp);
        shell.setContentDescription("切换服务器 / 秘密基地");
        shell.setFocusable(true);
        capsuleLabel = pill;
        shell.setOnClickListener(v->showListMenu(shell));
        return shell;
    }

    /** Floating menu: switch between Servers and Vault via GlassSheet. */
    private void showListMenu(android.view.View anchor){
        if(released)return;
        String[] options={"服务器（常规列表）","秘密基地（加密隐私空间）"};
        int checked=vaultMode?1:0;
        GlassSheet.showSingleChoice(ctx,"空间切换","选择要管理的服务器空间",options,checked,which->{
            if(which==0 && vaultMode && ctx instanceof android.app.Activity){
                ((android.app.Activity)ctx).finish();
            } else if(which==1 && !vaultMode){
                openVault();
            }
        });
    }

    private android.widget.PopupWindow listMenu;

    private void dismissListMenu(){
        if(listMenu!=null){ listMenu.dismiss(); listMenu=null; }
    }

    private TextView menuRow(String label,boolean active){
        TextView t=new TextView(ctx);
        t.setText(label);
        t.setTextSize(15);
        t.setTextColor(active?Ui.ACCENT:Ui.TEXT);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setPadding(Ui.dp(ctx,12),Ui.dp(ctx,12),Ui.dp(ctx,12),Ui.dp(ctx,12));
        return t;
    }

    /** Password first, then the vault's own page; cancelling simply leaves this screen. */
    private void openVault(){
        if(vaultMode)return;
        if(!Vault.hasPassword(ctx)){ askNewVaultPassword(); return; }
        askVaultPassword();
    }

    /** Switches between the normal list and the vault, gating the vault behind its password. */
    private void toggleVault(){
        if(released)return;
        if(vaultMode){ vaultMode=false; Vault.lock(); render(); return; }
        if(!Vault.hasPassword(ctx)){ askNewVaultPassword(); return; }
        askVaultPassword();
    }


    /** Password field with explicit colours: the dialog is light, defaults wash out. */
    private android.widget.EditText passwordField(String hint){
        android.widget.EditText e=new android.widget.EditText(ctx);
        e.setHint(hint);
        e.setSingleLine(true);
        e.setTextSize(15);
        e.setTextColor(Ui.TEXT);
        e.setHintTextColor(Ui.TEXT_MUTE);
        e.setPadding(Ui.dp(ctx,14),Ui.dp(ctx,12),Ui.dp(ctx,14),Ui.dp(ctx,12));
        e.setBackground(Ui.roundStroke(Ui.alpha(Ui.CARD,0.85f),Ui.dp(ctx,12),Math.max(1,Ui.dp(ctx,0.7f)),Ui.LINE));
        e.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        return e;
    }

    private void askNewVaultPassword(){
        final android.widget.EditText first=passwordField("设置秘密基地密码");
        final android.widget.EditText again=passwordField("再输一次");
        LinearLayout box=new LinearLayout(ctx);box.setOrientation(LinearLayout.VERTICAL);
        box.addView(first);
        LinearLayout.LayoutParams gap=new LinearLayout.LayoutParams(-1,-2);gap.topMargin=Ui.dp(ctx,10);
        box.addView(again,gap);
        final android.app.Dialog[] sheet=new android.app.Dialog[1];
        android.widget.Button btn=new android.widget.Button(ctx);
        btn.setText("确定设置密码");
        btn.setTextSize(14f);
        btn.setAllCaps(false);
        btn.setTextColor(UiStyle.colorContrast(Ui.ACCENT));
        btn.setBackground(Ui.round(Ui.ACCENT,Ui.dp(ctx,14)));
        btn.setOnClickListener(v->{
            String a=first.getText().toString(), b=again.getText().toString();
            if(a.length()<4){ first.setError("至少 4 位"); return; }
            if(!a.equals(b)){ again.setError("两次输入不一致"); return; }
            Vault.setPassword(ctx,a);
            Vault.unlock();
            if(sheet[0]!=null)sheet[0].dismiss();
            launchVault();
        });
        LinearLayout.LayoutParams bp=new LinearLayout.LayoutParams(-1,Ui.dp(ctx,46));bp.topMargin=Ui.dp(ctx,16);
        box.addView(btn,bp);
        sheet[0]=GlassSheet.showCustom(ctx,"设置秘密基地密码","首次进入需设密码，忘记只能清空数据",box);
    }

    private void askVaultPassword(){
        final android.widget.EditText input=passwordField("秘密基地密码");
        LinearLayout box=new LinearLayout(ctx);box.setOrientation(LinearLayout.VERTICAL);
        box.addView(input);
        final android.app.Dialog[] sheet=new android.app.Dialog[1];
        android.widget.Button btn=new android.widget.Button(ctx);
        btn.setText("解锁进入");
        btn.setTextSize(14f);
        btn.setAllCaps(false);
        btn.setTextColor(UiStyle.colorContrast(Ui.ACCENT));
        btn.setBackground(Ui.round(Ui.ACCENT,Ui.dp(ctx,14)));
        btn.setOnClickListener(v->{
            if(!Vault.check(ctx,input.getText().toString())){ input.setError("密码不对"); return; }
            Vault.unlock();
            if(sheet[0]!=null)sheet[0].dismiss();
            launchVault();
        });
        LinearLayout.LayoutParams bp=new LinearLayout.LayoutParams(-1,Ui.dp(ctx,46));bp.topMargin=Ui.dp(ctx,16);
        box.addView(btn,bp);
        sheet[0]=GlassSheet.showCustom(ctx,"进入秘密基地",null,box);
    }

    private void launchVault(){
        try{ ctx.startActivity(new android.content.Intent(ctx, VaultActivity.class)); }
        catch(Throwable ignored){}
    }

    private void render() {
        if(released)return;
        List<Server> servers=new ArrayList<>();
        for(Server s:store.servers()){
            boolean want = vaultMode ? s.vault : !s.vault;
            if(want) servers.add(s);
        }
        if(vaultMode && !Vault.unlocked()) servers.clear();
        boolean same=servers.size()==panelIds.size()&&list.getChildCount()>0;
        for(int i=0;same&&i<servers.size();i++)same=servers.get(i).id.equals(panelIds.get(i));
        if(same){for(int i=0;i<servers.size();i++)updateCard(cards.get(i),servers.get(i),panelIcons.get(i));return;}
        dismissMenu();
        for(Glass.Panel panel:serverPanels)panel.setBackdrop(null);
        serverPanels.clear();panelIds.clear();panelLabels.clear();panelIcons.clear();cards.clear();
        list.removeAllViews();
        if(pageTitle!=null){
            pageTitle.setText(vaultMode?"秘密基地":"服务器");
            // Keep title visible and aligned; in vault mode capsule acts as back/switch pill.
            pageTitle.setVisibility(VISIBLE);
        }
        if(addButton!=null) addButton.setVisibility(VISIBLE);
        if(refreshButton!=null) refreshButton.setVisibility(VISIBLE);
        if(capsuleLabel!=null) capsuleLabel.setText(vaultMode?"秘密基地 ▾":"服务器 ▾");
        if(summary!=null) summary.setText(servers.isEmpty() ? ""
                : servers.size()+(vaultMode?" 个秘密服务器 · 点击切换回首页":" 个服务器"));
        if(servers.isEmpty()){
            if(vaultMode) list.addView(new EmptyStateView(ctx,"秘密基地是空的",
                    Vault.unlocked()?"在服务器编辑里点「加入秘密基地」":"输入密码后查看"));
            else list.addView(new EmptyStateView(ctx,"还没有配置服务器","点击右上角添加"));
            requestLayout();return;
        }
        for (Server s : servers) list.addView(row(s));
    }

    private void addMeta(LinearLayout parent,String value,int color){
        TextView text=new TextView(ctx);text.setText(value);text.setTextColor(color);text.setTextSize(11);
        text.setSingleLine(true);text.setEllipsize(TextUtils.TruncateAt.END);text.setIncludeFontPadding(false);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=Ui.dp(ctx,5);
        parent.addView(text,lp);
    }
    private String visitText(long stamp){
        if(stamp<=0)return "还没播放过";
        long elapsed=Math.max(0,System.currentTimeMillis()-stamp);
        if(elapsed<60000)return "刚刚播放";
        if(elapsed<3600000)return elapsed/60000+" 分钟前";
        if(elapsed<86400000)return elapsed/3600000+" 小时前";
        return elapsed/86400000+" 天前";
    }
    /**
     * Pull 电影/剧集 counts for every signed-in server.
     *
     * Deliberately does NOT call connections.retry(): that forces a fresh AuthenticateByName for
     * all servers, which spams the owner with "new login" alerts (and used to leave 48 imported
     * servers stuck on "—" because the old code returned before fetching anything).
     */
    private void refreshAll(){
        if(released)return;
        if(connections!=null)connections.refreshStale();
        final long revision=++statsGeneration;
        for(Server source:store.servers()){
            if(!source.signedIn()||source.userId.isEmpty())continue;
            final String identity=ServerConnections.identity(source);
            final Server probe=Server.fromJson(source.toJson());
            statsWork.execute(()->{
                boolean alive=ServerDiscovery.probeCounts(probe);
                post(()->{
                    if(released||revision!=statsGeneration)return;
                    Server live=store.server(source.id);
                    if(live==null||!ServerConnections.identity(live).equals(identity))return;
                    if(alive){
                        live.movieCount=probe.movieCount;
                        live.seriesCount=probe.seriesCount;
                        store.putServer(live);
                    }
                    render();
                });
            });
        }
    }

    private View row(final Server s) {
        boolean failed=connections!=null&&connections.failed(s.id);
        Glass.Panel bubble=new Glass.Panel(ctx);
        bubble.setSurfaceRadius(20);bubble.setClearDensity(.27f);
        bubble.setBackground(Ui.round(Color.TRANSPARENT,Ui.dp(ctx,20)));
        bubble.setClipToOutline(true);
        if(scene!=null)bubble.setBackdrop(scene.backdrop());
        UiStyle.protect(bubble);
        LinearLayout content=new LinearLayout(ctx);content.setGravity(Gravity.CENTER_VERTICAL);
        content.setMinimumHeight(Ui.dp(ctx,70));
        content.setPadding(Ui.dp(ctx,16),Ui.dp(ctx,10),Ui.dp(ctx,8),Ui.dp(ctx,10));
        content.setBackgroundColor(android.graphics.Color.TRANSPARENT);
        ServerIconView glyph=new ServerIconView(ctx);glyph.bindServer(s.id);
        LinearLayout.LayoutParams iconLp=new LinearLayout.LayoutParams(Ui.dp(ctx,30),Ui.dp(ctx,30));
        iconLp.rightMargin=Ui.dp(ctx,14);content.addView(glyph,iconLp);
        TextView name=new TextView(ctx);name.setText(ServerLabels.displayName(s));
        name.setTextColor(failed?Ui.errorText(ctx):Ui.TEXT);name.setTextSize(15);name.setIncludeFontPadding(false);
        name.setTypeface(UiStyle.typeface(ctx,true));name.setMaxLines(1);name.setEllipsize(TextUtils.TruncateAt.END);
        UiStyle.role(name,"servers.title");UiStyle.applyTree(name,"servers");name.setBackground(null);
        LinearLayout labels = new LinearLayout(ctx); labels.setOrientation(LinearLayout.VERTICAL);
        labels.addView(name,new LinearLayout.LayoutParams(-1,-2));
        UiStyle.protect(content);
        content.addView(labels,new LinearLayout.LayoutParams(0,LayoutParams.WRAP_CONTENT,1f));
        FrameLayout more=new FrameLayout(ctx);ImageView dots=new ImageView(ctx);dots.setImageDrawable(new MoreDots(Ui.TEXT_DIM));
        more.addView(dots,new FrameLayout.LayoutParams(Ui.dp(ctx,22),Ui.dp(ctx,22),Gravity.CENTER));
        more.setContentDescription(ServerLabels.displayName(s)+"，编辑或删除服务器");
        more.setOnClickListener(v->{Server live=store.server(s.id);if(live!=null)serverMenu(live,more);});content.addView(more,new LinearLayout.LayoutParams(Ui.dp(ctx,44),Ui.dp(ctx,44)));
        content.setOnClickListener(v->{if(!dragging)done.onOpen(s.id);});
        content.setOnTouchListener(new DragPress(content,s.id));
        bubble.addView(content,new FrameLayout.LayoutParams(-1,-2));
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=Ui.dp(ctx,10);bubble.setLayoutParams(lp);
        Card card=new Card(bubble,name,labels,more);cards.add(card);updateCard(card,s,glyph);
        serverPanels.add(bubble);panelIds.add(s.id);panelLabels.add(name);panelIcons.add(glyph);
        return bubble;
    }
    /** Hold a card to lift it, then drag: neighbours slide aside and the list commits on release. */
    private final class DragPress implements View.OnTouchListener {
        private final View card;private final String id;
        private float downX,downY;private boolean active;
        DragPress(View card,String id){this.card=card;this.id=id;}
        @Override public boolean onTouch(View v,android.view.MotionEvent e){
            switch(e.getActionMasked()){
                case android.view.MotionEvent.ACTION_DOWN:
                    if(dragging)return false;
                    downX=e.getRawX();downY=e.getRawY();active=true;dragMoved=false;
                    dragPending=()->beginDrag(card,id,downY);
                    dragHandler.postDelayed(dragPending,360);
                    return true;
                case android.view.MotionEvent.ACTION_MOVE:
                    if(!active)return false;
                    if(dragging){dragTo(e.getRawY());return true;}
                    if(Math.abs(e.getRawX()-downX)>Ui.dp(ctx,10)||Math.abs(e.getRawY()-downY)>Ui.dp(ctx,10))cancelPending();
                    return true;
                case android.view.MotionEvent.ACTION_UP:
                    cancelPending();
                    if(dragging){drop();}
                    else if(active&&!dragMoved)v.performClick();
                    active=false;return true;
                case android.view.MotionEvent.ACTION_CANCEL:
                    cancelPending();
                    if(dragging)abortDrag();
                    active=false;return true;
            }
            return false;
        }
        private void cancelPending(){if(dragPending!=null){dragHandler.removeCallbacks(dragPending);dragPending=null;}}
    }

    private void beginDrag(View card,String id,float rawY){
        List<Server> servers=store.servers();
        dragCards.clear();
        for(int i=0;i<cards.size()&&i<servers.size();i++)dragCards.add(cards.get(i).panel);
        dragFrom=-1;
        for(int i=0;i<servers.size();i++)if(servers.get(i).id.equals(id)){dragFrom=i;break;}
        if(dragFrom<0||dragFrom>=dragCards.size())return;
        dragging=true;dragMoved=false;draggingId=id;draggingView=dragCards.get(dragFrom);
        dragDownRawY=rawY;dragTopInList=draggingView.getTop();
        dragStep=draggingView.getHeight()+Ui.dp(ctx,8);
        dragTo=dragFrom;
        draggingView.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
        draggingView.setElevation(Ui.dp(ctx,14));
        draggingView.setTranslationZ(Ui.dp(ctx,10));
        draggingView.animate().scaleX(1.02f).scaleY(1.02f).alpha(.96f).setDuration(120).start();
        // The scroll view must not steal the gesture once the card is lifted.
        draggingView.getParent().requestDisallowInterceptTouchEvent(true);
        if(summary!=null)summary.setText("上下拖动，松手落位");
    }

    private void dragTo(float rawY){
        if(!dragging||draggingView==null)return;
        autoScroll(rawY);
        float dy=rawY-dragDownRawY;
        // Free vertical travel: the lifted card follows the finger past the list edges.
        draggingView.setTranslationY(dy);
        if(Math.abs(dy)>Ui.dp(ctx,4))dragMoved=true;
        float center=dragTopInList+draggingView.getHeight()/2f+dy;
        int target=dragFrom;
        if(dragCards.size()>1){
            // Anything below the last card's midpoint snaps to the end, and vice versa.
            View last=dragCards.get(dragCards.size()-1);
            View first=dragCards.get(0);
            float lastCenter=last.getTop()+last.getHeight()/2f;
            float firstCenter=first.getTop()+first.getHeight()/2f;
            if(center>lastCenter){target=dragCards.size()-1;}
            else if(center<firstCenter){target=0;}
            else for(int i=0;i<dragCards.size();i++){
                if(i==dragFrom)continue;
                View other=dragCards.get(i);
                float otherCenter=other.getTop()+other.getHeight()/2f;
                if(i<dragFrom&&center<otherCenter){target=i;break;}
                if(i>dragFrom&&center>otherCenter)target=i;
            }
        }
        if(target==dragTo)return;
        dragTo=target;
        for(int i=0;i<dragCards.size();i++){
            if(i==dragFrom)continue;
            int shift=0;
            if(i<dragFrom&&i>=dragTo)shift=1;
            else if(i>dragFrom&&i<=dragTo)shift=-1;
            View other=dragCards.get(i);
            other.animate().translationY(shift*dragStep).setDuration(150).start();
        }
    }

    /** Scroll the page when the finger nears an edge, so a long drag can reach any position. */
    private void autoScroll(float rawY){
        int[] origin=new int[2];getLocationOnScreen(origin);
        int top=origin[1],bottom=top+getHeight();
        int edge=Ui.dp(ctx,72);
        int step=Ui.dp(ctx,14);
        int before=getScrollY();
        if(rawY>bottom-edge)scrollBy(0,step);
        else if(rawY<top+edge)scrollBy(0,-step);
        int scrolled=getScrollY()-before;
        if(scrolled!=0){
            // The card is positioned in list space; a scroll moves that space under it.
            dragTopInList-=scrolled;
            dragDownRawY=rawY;
            draggingView.setTranslationY(0);
        }
    }

    private void drop(){
        List<Server> servers=store.servers();
        int target=Math.max(0,Math.min(servers.size()-1,dragTo));
        final View lift=draggingView;
        if(target!=dragFrom&&target>=0&&target<servers.size()){
            List<String> ids=new java.util.ArrayList<>();
            for(Server server:servers)ids.add(server.id);
            String moved=ids.remove(dragFrom);
            ids.add(target,moved);
            store.reorder(ids);
        }
        // Let the card snap into its slot before the list is rebuilt.
        if(lift!=null){
            float settle=0;
            if(target>=0&&target<dragCards.size()){
                settle=(target-dragFrom)*(float)dragStep;
            }
            lift.animate().translationY(settle).scaleX(1f).scaleY(1f).alpha(1f)
                    .setDuration(160).start();
        }
        dragHandler.postDelayed(()->{resetDrag();render();},170);
    }
    private void abortDrag(){resetDrag();render();}
    private void resetDrag(){
        dragging=false;draggingId="";
        for(View view:dragCards){
            view.animate().cancel();
            view.setTranslationY(0);view.setTranslationZ(0);view.setElevation(0);
            view.setScaleX(1f);view.setScaleY(1f);view.setAlpha(1f);
        }
        dragCards.clear();draggingView=null;dragTo=dragFrom;
        if(getParent()!=null)getParent().requestDisallowInterceptTouchEvent(false);
        if(summary!=null){
            List<Server> servers=store.servers();
            summary.setText(servers.isEmpty()?"":servers.size()+" 个服务器");
        }
    }

    private void updateCard(Card card,Server s,ServerIconView icon){
        boolean failed=connections!=null&&connections.failed(s.id);
        String name=ServerLabels.displayName(s);
        if(!TextUtils.equals(card.name.getText(),name))card.name.setText(name);
        card.more.setContentDescription(name+"，编辑或删除服务器");
        card.panel.setContentDescription(name+(failed?"，登录失败":""));
        if(!card.styled||card.failed!=failed){
            card.styled=true;card.failed=failed;
            card.panel.applyTheme(failed?ServerConnections.failureTheme(Theme.get()):Theme.get());
            card.name.setTextColor(failed?Ui.errorText(ctx):Ui.TEXT);
            icon.setDefaultTint(failed?Ui.errorText(ctx):Ui.TEXT_DIM);
        }
        String counts=(s.movieCount<0?"电影 —":"电影 "+s.movieCount)+"   "+(s.seriesCount<0?"剧集 —":"剧集 "+s.seriesCount);
        counts+=" · "+visitText(s.lastPlayedAt);
        String detail=(failed?"1":"0")+counts+'\u0001'+s.notes;
        if(detail.equals(card.detail))return;
        card.detail=detail;
        // Keep the card and animated icon attached while only the metadata changes.
        if(card.labels.getChildCount()>1)card.labels.removeViews(1,card.labels.getChildCount()-1);
        if(failed)addMeta(card.labels,"● 连接异常",Ui.errorText(ctx));
        else addMeta(card.labels,"● 在线就绪",Ui.ACCENT);
        addMeta(card.labels,counts,Ui.TEXT_DIM);
        if(!s.notes.trim().isEmpty())addMeta(card.labels,s.notes,Ui.TEXT_MUTE);
    }
    /** Main must consult back() before navigating away from the servers tab. */
    private void serverMenu(final Server server,View anchor){
        if(released||!isAttachedToWindow())return;
        dismissMenu();
        LinearLayout actionSheet=new LinearLayout(ctx);actionSheet.setOrientation(LinearLayout.VERTICAL);
        final android.app.Dialog[] sheetRef=new android.app.Dialog[1];
        Runnable closeSheet=()->{if(sheetRef[0]!=null&&sheetRef[0].isShowing())sheetRef[0].dismiss();};
        String[] labels={"编辑服务器","切换线路","重新登录","修改图标","自动保号","修改密码",server.vault?"移出秘密基地":"加入秘密基地","删除服务器"};
        for(int i=0;i<labels.length;i++){
            final int idx=i;
            boolean danger=idx==labels.length-1;
            TextView item=new TextView(ctx);
            item.setText(labels[i]);
            item.setTextSize(15f);
            item.setTextColor(danger?Ui.errorText(ctx):Ui.TEXT);
            item.setTypeface(UiStyle.typeface(ctx,danger));
            item.setGravity(Gravity.CENTER_VERTICAL|Gravity.START);
            item.setPadding(Ui.dp(ctx,16),Ui.dp(ctx,14),Ui.dp(ctx,16),Ui.dp(ctx,14));
            item.setBackground(new RippleDrawable(ColorStateList.valueOf(Ui.alpha(Ui.TEXT,.08f)),
                    Ui.round(Color.TRANSPARENT,Ui.dp(ctx,14)),Ui.round(Color.WHITE,Ui.dp(ctx,14))));
            item.setOnClickListener(v->{
                closeSheet.run();
                if(idx==0)editSheet(server);
                else if(idx==1)openLines(server);
                else if(idx==2){if(connections!=null)connections.retry(server.id);else editSheet(server);}
                else if(idx==3){android.content.Intent icon=new android.content.Intent(ctx,ServerIconsActivity.class);icon.putExtra("server_id",server.id);ctx.startActivity(icon);}
                else if(idx==4)KeepAliveSettings.show(ctx,server);
                else if(idx==5)changePassword(server);
                else if(idx==6){
                    if(server.vault){Vault.moveOutOfVault(ctx,server);render();}
                    else{if(!Vault.hasPassword(ctx)){askNewVaultPassword();return;}Vault.moveToVault(ctx,server);render();android.widget.Toast.makeText(ctx,"已移入秘密基地",android.widget.Toast.LENGTH_SHORT).show();}
                } else confirmDelete(server);
            });
            UiStyle.protect(item);
            actionSheet.addView(item,new LinearLayout.LayoutParams(-1,-2));
        }
        sheetRef[0]=GlassSheet.showCustom(ctx,ServerLabels.displayName(server),server.url,actionSheet);
    }
    private void addMenuAction(LinearLayout parent,String title,int glyph,int color,Runnable action){
        LinearLayout row=new LinearLayout(ctx);row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(ctx,12),Ui.dp(ctx,8),Ui.dp(ctx,12),Ui.dp(ctx,8));row.setMinimumHeight(Ui.dp(ctx,44));
        row.addView(new MenuGlyph(ctx,glyph,color),new LinearLayout.LayoutParams(Ui.dp(ctx,20),Ui.dp(ctx,20)));
        TextView label=new TextView(ctx);label.setText(title);label.setTextColor(color);label.setTextSize(14*Math.max(.8f,Math.min(1.35f,Theme.get().style.fontScale)));
        label.setTypeface(UiStyle.typeface(ctx,false));label.setIncludeFontPadding(false);label.setMaxLines(2);
        LinearLayout.LayoutParams text=new LinearLayout.LayoutParams(0,-2,1f);text.leftMargin=Ui.dp(ctx,12);row.addView(label,text);
        row.setBackground(new RippleDrawable(ColorStateList.valueOf(Ui.alpha(Ui.TEXT,.12f)),null,Ui.round(Color.WHITE,0)));
        row.setFocusable(true);row.setContentDescription(title);row.setOnClickListener(v->{dismissMenu();if(!released)action.run();});
        parent.addView(row,new LinearLayout.LayoutParams(-1,-2));
    }
    private void addMenuDivider(LinearLayout parent){
        View divider=new View(ctx);divider.setBackgroundColor(Ui.alpha(Ui.TEXT,.1f));
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,Math.max(1,Ui.dp(ctx,.5f)));lp.leftMargin=lp.rightMargin=Ui.dp(ctx,14);parent.addView(divider,lp);
    }
    /** All positions are screen coordinates converted once into overlay coordinates. */
    private void positionMenu(){
        FrameLayout overlay=menuOverlay;Glass.Panel panel=menuPanel;View anchor=menuAnchor;
        if(overlay==null||panel==null||anchor==null||overlay.getWidth()==0||overlay.getHeight()==0)return;
        if(!anchor.isAttachedToWindow()||!anchor.isShown()){dismissMenu();return;}
        int[] origin=new int[2],point=new int[2];overlay.getLocationOnScreen(origin);anchor.getLocationOnScreen(point);
        Rect visible=new Rect();overlay.getWindowVisibleDisplayFrame(visible);
        Rect bounds=new Rect(origin[0],origin[1],origin[0]+overlay.getWidth(),origin[1]+overlay.getHeight());
        if(!bounds.intersect(visible)){dismissMenu();return;}
        int margin=Ui.dp(ctx,8),left=bounds.left-origin[0]+margin,top=bounds.top-origin[1]+margin;
        int right=bounds.right-origin[0]-margin,bottom=bounds.bottom-origin[1]-margin;
        int availableW=right-left,availableH=bottom-top;if(availableW<=0||availableH<=0){dismissMenu();return;}
        int width=Math.min(Ui.dp(ctx,224),availableW);
        panel.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(availableH,View.MeasureSpec.AT_MOST));
        int height=Math.min(panel.getMeasuredHeight(),availableH);
        int x=point[0]+anchor.getWidth()-origin[0]-width;
        int below=point[1]+anchor.getHeight()-origin[1]+Ui.dp(ctx,4);
        int above=point[1]-origin[1]-height-Ui.dp(ctx,4);
        int y=below+height<=bottom?below:above;
        x=Math.max(left,Math.min(x,right-width));y=Math.max(top,Math.min(y,bottom-height));
        FrameLayout.LayoutParams lp=(FrameLayout.LayoutParams)panel.getLayoutParams();
        if(lp.width!=width||lp.height!=height||lp.leftMargin!=x||lp.topMargin!=y){
            lp.width=width;lp.height=height;lp.leftMargin=x;lp.topMargin=y;panel.setLayoutParams(lp);
        }
    }
    private void dismissMenu(){clearMenu(true);}
    private void clearMenu(boolean detach){
        FrameLayout old=menuOverlay;Glass.Panel surface=menuPanel;View anchor=menuAnchor;
        menuOverlay=null;menuPanel=null;menuAnchor=null;
        if(anchor!=null)anchor.removeOnLayoutChangeListener(menuLayout);
        if(surface!=null)surface.setBackdrop(null);
        if(old!=null){
            old.removeOnLayoutChangeListener(menuLayout);old.setOnKeyListener(null);
            if(detach){
                ViewGroupHost host=findHost();if(host!=null)host.detach(old);
                else if(old.getParent() instanceof ViewGroup)((ViewGroup)old.getParent()).removeView(old);
            }
        }
    }
    /** True only when the glass menu was closed; does not change server/session state. */
    public boolean back(){
        if(editorOverlay!=null){close(editorOverlay);return true;}
        if(menuOverlay==null)return false;dismissMenu();return true;
    }
    @Override protected void onDetachedFromWindow(){dismissMenu();super.onDetachedFromWindow();}
    public void release(){
        statsGeneration++; statsWork.shutdownNow();
        if(editorOverlay!=null)close(editorOverlay);
        if(released)return;released=true;dismissMenu();for(Glass.Panel panel:serverPanels)panel.setBackdrop(null);
        serverPanels.clear();panelIds.clear();panelLabels.clear();panelIcons.clear();cards.clear();
    }
    /** Small theme-aware vector glyphs, with no bitmap or platform menu dependency. */
    private static final class MenuGlyph extends View{
        private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);private final int kind,color;
        MenuGlyph(Context context,int kind,int color){super(context);this.kind=kind;this.color=color;setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);}
        @Override protected void onDraw(Canvas canvas){
            super.onDraw(canvas);int save=canvas.save();canvas.scale(getWidth()/24f,getHeight()/24f);
            paint.setColor(color);paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(1.7f);paint.setStrokeCap(Paint.Cap.ROUND);paint.setStrokeJoin(Paint.Join.ROUND);
            if(kind==0){
                android.graphics.Path pencil=new android.graphics.Path();pencil.moveTo(5,15);pencil.lineTo(15,5);pencil.lineTo(19,9);pencil.lineTo(9,19);pencil.lineTo(4,20);pencil.close();canvas.drawPath(pencil,paint);
                canvas.drawLine(12.5f,7.5f,16.5f,11.5f,paint);
            }else if(kind==1){
                canvas.drawArc(4,4,20,20,40,280,false,paint);canvas.drawLine(19,4,19,9,paint);canvas.drawLine(19,9,14,9,paint);
            }else if(kind==3){
                // 分叉：一条主线拐出两条支线，正好是「一个服务器多条入口」。
                canvas.drawLine(6,20,6,11,paint);canvas.drawLine(6,11,18,5,paint);canvas.drawLine(6,11,18,17,paint);
                canvas.drawCircle(18,5,2.2f,paint);canvas.drawCircle(18,17,2.2f,paint);canvas.drawCircle(6,20,1.6f,paint);
            }else{
                canvas.drawLine(4,6,20,6,paint);canvas.drawLine(9,3,15,3,paint);canvas.drawLine(6,7,7.5f,21,paint);canvas.drawLine(18,7,16.5f,21,paint);
                canvas.drawLine(7.5f,21,16.5f,21,paint);canvas.drawLine(10,10,10.5f,17,paint);canvas.drawLine(14,10,13.5f,17,paint);
            }
            canvas.restoreToCount(save);
        }
    }
    private void changePassword(Server server){
        if(!server.signedIn()||server.userId.isEmpty()){android.widget.Toast.makeText(ctx,"请先登录这个服务器",0).show();return;}
        LinearLayout fields=new LinearLayout(ctx);fields.setOrientation(1);int pad=Ui.dp(ctx,18);fields.setPadding(pad,0,pad,0);EditText old=field(fields,"当前密码","",true),next=field(fields,"新密码","",true),again=field(fields,"确认新密码","",true);
        android.app.Dialog dlg=new android.app.Dialog(ctx,Ui.alertTheme(ctx));dlg.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        LinearLayout sheet=new LinearLayout(ctx);sheet.setOrientation(1);sheet.setPadding(pad,pad,pad,pad);sheet.setBackground(Ui.round(Ui.BG_ELEV,Ui.dp(ctx,24)));sheet.setFocusableInTouchMode(true);
        TextView account=new TextView(ctx);account.setText(ServerLabels.displayName(server)+"  /  "+server.username);account.setTextSize(12);account.setTextColor(Theme.get().accentText);sheet.addView(account);
        TextView head=new TextView(ctx);head.setText("修改密码");head.setTypeface(null,1);head.setTextSize(22);head.setTextColor(Ui.TEXT);head.setPadding(0,Ui.dp(ctx,5),0,Ui.dp(ctx,8));sheet.addView(head);
        fields.setPadding(0,0,0,0);for(EditText e:new EditText[]{old,next,again}){TextView cap=new TextView(ctx);cap.setText(e.getHint());cap.setTextColor(Ui.TEXT_DIM);cap.setTextSize(12);cap.setPadding(0,Ui.dp(ctx,7),0,0);fields.addView(cap,fields.indexOfChild(e));e.setHint("请输入"+cap.getText());e.setSaveEnabled(false);}sheet.addView(fields);
        LinearLayout buttons=new LinearLayout(ctx);buttons.setPadding(0,pad,0,0);sheet.addView(buttons);TextView cancel=new TextView(ctx),save=new TextView(ctx);for(TextView btn:new TextView[]{cancel,save}){btn.setGravity(Gravity.CENTER);btn.setTextSize(15);btn.setFocusable(true);LinearLayout.LayoutParams bl=new LinearLayout.LayoutParams(0,Ui.dp(ctx,46),1);if(btn==save)bl.leftMargin=Ui.dp(ctx,10);buttons.addView(btn,bl);}cancel.setText("取消");cancel.setTextColor(Ui.TEXT);cancel.setBackground(Ui.inputSurface(ctx));cancel.setOnClickListener(v->dlg.dismiss());save.setText("保存新密码");save.setTypeface(null,1);save.setTextColor(0xff23232c);save.setBackground(Ui.round(Ui.ACCENT,Ui.dp(ctx,16)));
        ScrollView wrapper=new ScrollView(ctx);wrapper.addView(sheet);dlg.setContentView(wrapper);android.view.Window win=dlg.getWindow();win.setBackgroundDrawableResource(android.R.color.transparent);win.setGravity(Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL);win.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE|android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);dlg.show();win.setLayout(Math.min(Ui.dp(ctx,480),ctx.getResources().getDisplayMetrics().widthPixels-Ui.dp(ctx,24)),-2);
        save.setOnClickListener(v->{String a=old.getText().toString(),b=next.getText().toString();if(b.isEmpty()||!b.equals(again.getText().toString())){again.setError("请输入相同的非空新密码");return;}if(!EmbyApi.base(server).startsWith("https://")){old.setError("请先切换 HTTPS 线路再修改密码");return;}v.setEnabled(false);new Thread(()->{int code=-1;java.net.HttpURLConnection con=null;try{con=(java.net.HttpURLConnection)new java.net.URL(EmbyApi.url(server,"Users/"+EmbyApi.enc(server.userId)+"/Password",null)).openConnection();con.setInstanceFollowRedirects(false);con.setRequestMethod("POST");con.setConnectTimeout(12000);con.setReadTimeout(15000);con.setDoOutput(true);for(java.util.Map.Entry<String,String> h:EmbyApi.headers(server,true).entrySet())con.setRequestProperty(h.getKey(),h.getValue());con.setRequestProperty("Content-Type","application/json");byte[] bytes=new JSONObject().put("CurrentPw",a).put("NewPw",b).toString().getBytes("UTF-8");try(java.io.OutputStream os=con.getOutputStream()){os.write(bytes);}code=con.getResponseCode();}catch(Exception ignored){}finally{if(con!=null)con.disconnect();}final int status=code;new android.os.Handler(android.os.Looper.getMainLooper()).post(()->{if(status>=200&&status<300){Server now=store.server(server.id);if(now!=null&&now.userId.equals(server.userId)&&now.passwordStored){now.password=b;store.putServer(now);}if(dlg.isShowing())dlg.dismiss();android.widget.Toast.makeText(ctx,"密码已修改",0).show();}else if(dlg.isShowing()){v.setEnabled(true);old.setError(status==401||status==403?"请检查当前密码或账号权限":"修改未获确认，请检查服务器连接");}});},"server-password").start();});
    }
    private void confirmDelete(final Server server){
        LinearLayout box=new LinearLayout(ctx);box.setOrientation(LinearLayout.VERTICAL);
        TextView msg=new TextView(ctx);
        msg.setText("将删除“"+ServerLabels.displayName(server)+"”在本机保存的连接与账号配置，不会影响 Emby 服务器上的媒体文件。");
        msg.setTextSize(14f);msg.setTextColor(Ui.TEXT_DIM);msg.setLineSpacing(Ui.dp(ctx,3),1f);
        box.addView(msg,new LinearLayout.LayoutParams(-1,-2));

        final int danger=Ui.errorText(ctx);
        final FrameLayout holdBtn=new FrameLayout(ctx);
        holdBtn.setBackground(Ui.roundStroke(Ui.alpha(danger,0.14f),Ui.dp(ctx,16),Math.max(1,Ui.dp(ctx,0.8f)),Ui.alpha(danger,0.40f)));
        holdBtn.setClipToOutline(true);
        final View fill=new View(ctx);
        final android.graphics.drawable.ClipDrawable sweep=new android.graphics.drawable.ClipDrawable(
                Ui.round(danger,Ui.dp(ctx,16)),Gravity.LEFT,android.graphics.drawable.ClipDrawable.HORIZONTAL);
        fill.setBackground(sweep);
        sweep.setLevel(0);
        holdBtn.addView(fill,new FrameLayout.LayoutParams(-1,-1));

        final TextView label=new TextView(ctx);
        label.setText("长按 1.5 秒确认删除");
        label.setTextSize(14.5f);label.setTextColor(danger);label.setTypeface(null,Typeface.BOLD);
        label.setGravity(Gravity.CENTER);
        holdBtn.addView(label,new FrameLayout.LayoutParams(-1,-1));

        final android.app.Dialog[] sheet=new android.app.Dialog[1];
        final android.animation.ValueAnimator[] anim=new android.animation.ValueAnimator[1];
        final boolean[] fired={false};
        holdBtn.setOnTouchListener((v,e)->{
            int act=e.getActionMasked();
            if(act==android.view.MotionEvent.ACTION_DOWN){
                if(fired[0])return true;
                if(anim[0]!=null)anim[0].cancel();
                label.setText("继续按住以删除…");
                android.animation.ValueAnimator a=android.animation.ValueAnimator.ofInt(sweep.getLevel(),10000);
                a.setDuration(1500L);
                a.setInterpolator(new android.view.animation.LinearInterpolator());
                a.addUpdateListener(val->{
                    int lvl=(Integer)val.getAnimatedValue();
                    sweep.setLevel(lvl);
                    if(lvl>4500)label.setTextColor(0xFFFFFFFF);
                    if(lvl>=10000&&!fired[0]){
                        fired[0]=true;
                        try{holdBtn.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);}catch(Throwable ignored){}
                        if(sheet[0]!=null&&sheet[0].isShowing())sheet[0].dismiss();
                        if(store.server(server.id)!=null){
                            if(connections!=null)connections.forget(server.id);
                            KeepAliveJobs.removed(ctx,server);
                            store.removeServer(server.id);
                            String remembered=store.setting("last_server_id","");
                            List<Server> remaining=store.servers();
                            String next=EmptyStateGeometry.remainingServer(remaining,remembered);
                            if(!next.equals(remembered))try{store.mergeSettings(new JSONObject().put("last_server_id",next));}catch(Exception ignored){}
                            render();applyStyle();if(done!=null)done.onRemoved();
                        }
                    }
                });
                anim[0]=a;a.start();
                return true;
            }else if(act==android.view.MotionEvent.ACTION_UP||act==android.view.MotionEvent.ACTION_CANCEL){
                if(fired[0])return true;
                if(anim[0]!=null)anim[0].cancel();
                label.setText("长按 1.5 秒确认删除");
                label.setTextColor(danger);
                android.animation.ValueAnimator back=android.animation.ValueAnimator.ofInt(sweep.getLevel(),0);
                back.setDuration(200L);
                back.setInterpolator(new android.view.animation.PathInterpolator(0.23f,1f,0.32f,1f));
                back.addUpdateListener(val->sweep.setLevel((Integer)val.getAnimatedValue()));
                anim[0]=back;back.start();
                return true;
            }
            return false;
        });

        LinearLayout.LayoutParams bp=new LinearLayout.LayoutParams(-1,Ui.dp(ctx,50));
        bp.topMargin=Ui.dp(ctx,18);
        box.addView(holdBtn,bp);
        TextView cancel=new TextView(ctx);
        cancel.setText("取消");cancel.setTextSize(14.5f);cancel.setTextColor(Ui.TEXT_DIM);cancel.setGravity(Gravity.CENTER);
        cancel.setMinimumHeight(Ui.dp(ctx,46));
        cancel.setBackground(Ui.round(Ui.alpha(Ui.TEXT,0.06f),Ui.dp(ctx,14)));
        cancel.setOnClickListener(v->{if(sheet[0]!=null)sheet[0].dismiss();});
        LinearLayout.LayoutParams cp=new LinearLayout.LayoutParams(-1,-2);cp.topMargin=Ui.dp(ctx,8);
        box.addView(cancel,cp);
        sheet[0]=GlassSheet.showCustom(ctx,"删除服务器？",null,box);
    }
    private static final class MoreDots extends android.graphics.drawable.Drawable {
        private final android.graphics.Paint paint=new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        MoreDots(int color){paint.setColor(color);}
        @Override public void draw(android.graphics.Canvas canvas){int saved=canvas.save();canvas.translate(getBounds().left,getBounds().top);canvas.scale(getBounds().width()/24f,getBounds().height()/24f);for(int i=0;i<3;i++)canvas.drawCircle(5+i*7,12,1.8f,paint);canvas.restoreToCount(saved);}
        @Override public void setAlpha(int alpha){paint.setAlpha(alpha);invalidateSelf();}
        @Override public void setColorFilter(android.graphics.ColorFilter filter){paint.setColorFilter(filter);invalidateSelf();}
        @Override public int getOpacity(){return android.graphics.PixelFormat.TRANSLUCENT;}
    }

    // ------------------------------------------------------------- sheet

    /**
     * 剪贴板识别出的其余地址自动写入备用线路。
     * 主线路 / 已有线路出现过的同源地址直接跳过，避免重复。
     */
    private void applyExtraLines(Server target, java.util.List<String> extra) {
        if (target == null || extra == null || extra.isEmpty()) return;
        if (target.lines == null) target.lines = new java.util.ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        try {
            seen.add(ServerAddress.parse(target.url, true).origin().toLowerCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException ignored) {}
        for (Server.Line line : target.lines) {
            if (line == null || line.url == null) continue;
            try {
                seen.add(ServerAddress.parse(line.url, true).origin().toLowerCase(java.util.Locale.ROOT));
            } catch (IllegalArgumentException ignored) {}
        }
        for (String raw : extra) {
            try {
                ServerAddress.Address a = ServerAddress.parse(raw, true);
                if (!seen.add(a.origin().toLowerCase(java.util.Locale.ROOT))) continue;
                Server.Line line = new Server.Line();
                line.id = UUID.randomUUID().toString().replace("-", "");
                line.name = "备用线路 " + (target.lines.size() + 1);
                line.url = a.origin();
                line.path = a.path;
                line.reverseProxy = false;
                line.latencyMs = -1;
                target.lines.add(line);
            } catch (IllegalArgumentException ignored) {}
        }
    }

    private void editSheet(final Server existing) {
        if(editorOverlay!=null)close(editorOverlay);
        final FrameLayout overlay=new FrameLayout(ctx);editorOverlay=overlay;
        overlay.setTag(Boolean.TRUE);overlay.setTag("server.editor.fullscreen".hashCode(),Boolean.TRUE);overlay.setClickable(true);overlay.setBackgroundColor(Color.TRANSPARENT);
        UiStyle.protect(overlay);
        LinearLayout page=new LinearLayout(ctx);page.setOrientation(LinearLayout.VERTICAL);
        int pad = Math.max(Ui.dp(ctx, 20), Ui.pagePad(ctx));
        page.setPadding(pad, Ui.statusBar(ctx) + Ui.dp(ctx, 12), pad, Ui.dp(ctx, 32));
        ScrollView scroll=new ScrollView(ctx);scroll.setFillViewport(false);scroll.setClipToPadding(false);
        scroll.addView(page,new FrameLayout.LayoutParams(-1,-2));
        final LinearLayout split;
        if(existing==null){
            // 添加模式：左边常驻二维码，右边表单；手机每改一个字段就同步到右边。
            split=new LinearLayout(ctx);split.setOrientation(LinearLayout.HORIZONTAL);
            split.addView(scroll,new LinearLayout.LayoutParams(0,-1,1));
            overlay.addView(split,new FrameLayout.LayoutParams(-1,-1));
        }else{
            split=null;
            overlay.addView(scroll,new FrameLayout.LayoutParams(-1,-1));
        }
        LinearLayout heading=new LinearLayout(ctx);heading.setGravity(Gravity.CENTER_VERTICAL);
        TextView title=new TextView(ctx);title.setText(existing==null?"添加服务器":"编辑服务器");
        title.setTextColor(Ui.TEXT);title.setTextSize(24);title.setTypeface(UiStyle.typeface(ctx,true));
        LinearLayout.LayoutParams titleLp=new LinearLayout.LayoutParams(0,-2,1);heading.addView(title,titleLp);
        Glass.Panel paste=chromeButton(3,"从剪贴板识别服务器地址");
        heading.addView(paste,new LinearLayout.LayoutParams(Ui.dp(ctx,46),Ui.dp(ctx,46)));
        page.addView(heading,new LinearLayout.LayoutParams(-1,-2));
        LinearLayout fields=editorSection(page,"连接");
        final EditText fName=field(fields,"名称（可选）",existing==null?"":existing.name,false);
        final EditText fUrl=field(fields,"域名、IP 或完整 URL",existing==null?"":existing.url,false);
        LinearLayout addressExtras=new LinearLayout(ctx);addressExtras.setOrientation(LinearLayout.HORIZONTAL);
        fields.addView(addressExtras,new LinearLayout.LayoutParams(-1,-2));
        LinearLayout pathColumn=new LinearLayout(ctx);pathColumn.setOrientation(LinearLayout.VERTICAL);
        LinearLayout portColumn=new LinearLayout(ctx);portColumn.setOrientation(LinearLayout.VERTICAL);
        addressExtras.addView(pathColumn,new LinearLayout.LayoutParams(0,-2,2));
        LinearLayout.LayoutParams portLp=new LinearLayout.LayoutParams(0,-2,1);portLp.leftMargin=Ui.dp(ctx,10);addressExtras.addView(portColumn,portLp);
        final EditText fPath=field(pathColumn,"路径（可选）",existing==null?"":existing.path,false);
        final EditText fPort=field(portColumn,"端口（可选）","",false);fPort.setInputType(InputType.TYPE_CLASS_NUMBER);
        if(existing!=null)try{
            ServerAddress.Address parsed=ServerAddress.parse(existing.url);
            if(parsed.path.isEmpty()){
                fUrl.setText(parsed.origin());fPort.setText("");
            }else fUrl.setText(existing.url);
            if(existing.path.isEmpty()&&parsed.path.isEmpty())fPath.setText("");
        }catch(Exception ignored){}
        final java.util.List<String> extraLines = new java.util.ArrayList<>();
        final android.widget.Switch[] revealRef = new android.widget.Switch[1];
        LinearLayout account=editorSection(page,"账号");
        final EditText fUser=field(account,"用户名",existing==null?"":existing.username,false);
        final boolean hadPassword=existing!=null&&existing.passwordStored;
        final EditText fPass=field(account,hadPassword?"密码（留空保留当前密码）":"密码（可为空）",
                hadPassword?(existing.password==null?"":existing.password):"",true);
        if(hadPassword){
            TextView savedHint=new TextView(ctx);savedHint.setText(existing.password==null||existing.password.isEmpty()
                    ?"本机保存的是空密码（该账号没有密码）。"
                    :"已填入本机保存的密码，点「显示密码」可核对，也可以直接改。");
            savedHint.setTextSize(11);savedHint.setTextColor(Ui.TEXT_MUTE);
            savedHint.setPadding(Ui.dp(ctx,2),Ui.dp(ctx,6),0,0);
            account.addView(savedHint,new LinearLayout.LayoutParams(-1,-2));
        }
        final android.widget.Switch reveal=editorSwitch(account,"显示密码",false);
        revealRef[0]=reveal;
        reveal.setOnCheckedChangeListener((button,checked)->{
            int at=fPass.getSelectionStart();fPass.setTransformationMethod(checked?null:android.text.method.PasswordTransformationMethod.getInstance());
            fPass.setSelection(Math.max(0,Math.min(at,fPass.length())));
        });
        // 右上角「粘贴」：从任意分享文本里识别 服务器 / 端口 / 账号 / 密码；
        // 无标签时按「先账号、后密码」；多余地址自动写入备用线路。
        paste.setOnClickListener(v->{
            android.content.ClipboardManager clipboard=(android.content.ClipboardManager)ctx.getSystemService(Context.CLIPBOARD_SERVICE);
            if(clipboard==null||!clipboard.hasPrimaryClip()||clipboard.getPrimaryClip().getItemCount()==0){
                android.widget.Toast.makeText(ctx,"剪贴板是空的",android.widget.Toast.LENGTH_SHORT).show();return;
            }
            CharSequence value=clipboard.getPrimaryClip().getItemAt(0).coerceToText(ctx);
            if(value==null)return;
            ServerClip clip=ServerClip.parse(value.toString());
            if(!clip.reached()){
                fUrl.setError("剪贴板里没有识别到服务器地址或账号");
                android.widget.Toast.makeText(ctx,"没有识别到可用信息",android.widget.Toast.LENGTH_SHORT).show();
                return;
            }
            if(!clip.urls.isEmpty()){
                try{
                    ServerAddress.Address first=ServerAddress.parse(clip.urls.get(0),true);
                    fUrl.setText(first.origin());
                    fPort.setText(first.port>=0?String.valueOf(first.port):"");
                    fPath.setText(first.path==null?"":first.path.replaceFirst("^/",""));
                }catch(Exception ignored){}
                extraLines.clear();
                for(int i=1;i<clip.urls.size()&&i<=8;i++) extraLines.add(clip.urls.get(i));
            }
            if(!clip.username.isEmpty()) fUser.setText(clip.username);
            if(!clip.password.isEmpty()){fPass.setText(clip.password);if(revealRef[0]!=null)revealRef[0].setChecked(true);}
            if(!clip.name.isEmpty()&&fName.getText().toString().trim().isEmpty()) fName.setText(clip.name);
            StringBuilder msg=new StringBuilder("已识别");
            if(!clip.urls.isEmpty()) msg.append(" · ").append(clip.urls.size()).append(" 条地址");
            if(!clip.username.isEmpty()) msg.append(" · 账号 ").append(clip.username);
            if(!clip.password.isEmpty()) msg.append(" · 密码已填入");
            if(!extraLines.isEmpty()) msg.append(" · ").append(extraLines.size()).append(" 条存入备用线路");
            android.widget.Toast.makeText(ctx,msg.toString(),android.widget.Toast.LENGTH_LONG).show();
        });
        LinearLayout misc=editorSection(page,"偏好");
        final EditText notes=field(misc,"备注（可选）",existing==null?"":existing.notes,false);
        final android.widget.Switch failover=editorSwitch(misc,"线路故障时自动切换",existing!=null&&existing.autoFailover);
        final android.widget.Switch skipCert=editorSwitch(misc,"跳过证书校验（过期/自签名证书）",
                existing!=null&&existing.insecure);
        if(existing!=null){
            TextView lines=editorAction("线路管理  ·  "+(existing.lines.size()+1)+" 条  ›",()->{
                close(overlay);Server live=store.server(existing.id);if(live!=null)openLines(live);
            });LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,Ui.dp(ctx,50));lp.topMargin=Ui.dp(ctx,14);page.addView(lines,lp);
        }
        TextView status=new TextView(ctx);status.setTextColor(Ui.errorText(ctx));status.setTextSize(12);status.setVisibility(View.GONE);
        page.addView(status,new LinearLayout.LayoutParams(-1,-2));
        TextView save=editorAction("保存并登录",null);
        LinearLayout.LayoutParams saveLp=new LinearLayout.LayoutParams(-1,Ui.dp(ctx,54));saveLp.topMargin=Ui.dp(ctx,18);page.addView(save,saveLp);
        final TextView localSave=editorAction("仅保存到本机",null);
        LinearLayout.LayoutParams localLp=new LinearLayout.LayoutParams(-1,Ui.dp(ctx,48));localLp.topMargin=Ui.dp(ctx,10);page.addView(localSave,localLp);
        localSave.setVisibility(View.GONE);
        if(split!=null){
            final SetupServer scan=new SetupServer(new SetupServer.Listener(){
                @Override public void onSubmitted(final String address,final String username,final String password){
                    post(()->{
                        if(address!=null&&!address.isEmpty())fUrl.setText(address);
                        if(username!=null&&!username.isEmpty())fUser.setText(username);
                        fPass.setText(password==null?"":password);
                        save.performClick();
                    });
                }
                @Override public void onField(final String key,final String value){
                    post(()->{
                        if("name".equals(key))fName.setText(value);
                        else if("url".equals(key))fUrl.setText(value);
                        else if("port".equals(key))fPort.setText(value);
                        else if("path".equals(key))fPath.setText(value);
                        else if("user".equals(key))fUser.setText(value);
                        else if("pass".equals(key))fPass.setText(value);
                    });
                }
            });
            scan.start();
            split.addView(buildScanColumn(scan),0,new LinearLayout.LayoutParams(Ui.dp(ctx,368),-1));
            overlay.setTag(SCAN_TAG,scan);
        }
        save.setOnClickListener(v->{
            String user=fUser.getText().toString().trim();
            // 有些分享文本只给密码、不给用户名：允许留空先保存，登录时再补。
            if(user.isEmpty()&&fPass.getText().toString().isEmpty()){fUser.setError("填写用户名或密码");return;}
            final Server target=existing==null?new Server():Server.fromJson(existing.toJson());
            try{
                String raw=fUrl.getText().toString().trim();ServerAddress.Address addr=ServerAddress.parse(raw,existing==null||existing.url.startsWith("https://"));String port=fPort.getText().toString().trim();String joined=ServerAddress.build(addr.host,port.isEmpty()&&addr.port>=0?String.valueOf(addr.port):port,addr.path.isEmpty()?fPath.getText().toString().trim():addr.path,addr.https);
                ServerAddress.Address parsed=ServerAddress.parse(joined);
                target.url=parsed.origin();target.path=parsed.path;
                String extra=fPath.getText().toString().trim();
                if(!addr.path.isEmpty()&&!extra.isEmpty()){
                    target.url=parsed.url();target.path=extra;
                }
            }catch(Exception ex){fUrl.setError("检查地址、端口和路径");return;}
            if(ServerBlock.blocked(target.url)){status.setText(ServerBlock.message());status.setVisibility(View.VISIBLE);return;}
            target.username=user;String typed=fPass.getText().toString();
            target.password=typed.isEmpty()&&hadPassword?existing.password:typed;
            target.passwordStored=true;target.notes=notes.getText().toString().trim();
            target.autoFailover=failover.isChecked();target.userAgent=PlaybackUa.current();
            target.insecure=skipCert.isChecked();
            final String displayName=fName.getText().toString().trim();
            save.setEnabled(false);save.setText("登录中…");status.setVisibility(View.GONE);
            new Thread(()->{
                JSONObject response=null;try{response=EmbyApi.login(target,user,target.password);}catch(Exception ignored){}
                final JSONObject result=response;
                final String resolved=result!=null&&result.optBoolean("ok",false)?ServerLabels.resolve(target,displayName):"";
                post(()->{
                    if(released||!Boolean.TRUE.equals(overlay.getTag()))return;
                    Server live=existing==null?null:store.server(existing.id);
                    if(existing!=null&&live==null){close(overlay);return;}
                    if(result==null||!result.optBoolean("ok",false)){
                        save.setEnabled(true);save.setText("保存并登录");
                        String why=result==null?"登录失败":result.optString("error","登录失败");
                        if(!target.passwordStored)localSave.setVisibility(View.VISIBLE);
                        // A dead/expired certificate looks like a generic failure to most users.
                        // Point them at the switch instead of leaving them stuck.
                        if(Util.isTlsProblem(why)){
                            why="服务器证书无效（可能已过期或为自签名）";
                            status.setText(why+"。把上面「跳过证书校验」打开后再试一次。");
                        }else{
                            status.setText(why+"。密码未改动；可用下方「仅保存到本机」保留账号信息，之后再登录。");
                        }
                        status.setVisibility(View.VISIBLE);return;
                    }
                    if(live!=null){target.lines=live.lines;target.activeLineId=live.activeLineId;target.movieCount=live.movieCount;target.seriesCount=live.seriesCount;}
                    applyExtraLines(target,extraLines);
                    if(target.id==null||target.id.isEmpty())target.id=UUID.randomUUID().toString().replace("-","");
                    target.name=resolved;store.putServer(target);
                    try{store.mergeSettings(new JSONObject().put("last_server_id",target.id));}catch(Exception ignored){}
                    close(overlay);render();if(done!=null)done.onChanged();
                });
            },"server-login").start();
        });
        localSave.setOnClickListener(v->{
            String user=fUser.getText().toString().trim();
            // 有些分享文本只给密码、不给用户名：允许留空先保存，登录时再补。
            if(user.isEmpty()&&fPass.getText().toString().isEmpty()){fUser.setError("填写用户名或密码");return;}
            Server target;
            try{
                target=existing==null?new Server():Server.fromJson(existing.toJson());
                String raw=fUrl.getText().toString().trim();
                ServerAddress.Address addr=ServerAddress.parse(raw,existing==null||existing.url.startsWith("https://"));
                String port=fPort.getText().toString().trim();
                String joined=ServerAddress.build(addr.host,port.isEmpty()&&addr.port>=0?String.valueOf(addr.port):port,
                        addr.path.isEmpty()?fPath.getText().toString().trim():addr.path,addr.https);
                ServerAddress.Address parsed=ServerAddress.parse(joined);
                target.url=parsed.origin();target.path=parsed.path;
                String extra=fPath.getText().toString().trim();
                if(!addr.path.isEmpty()&&!extra.isEmpty()){target.url=parsed.url();target.path=extra;}
            }catch(Exception ex){fUrl.setError("检查地址、端口和路径");return;}
            target.username=user;
            String typed=fPass.getText().toString();
            target.password=typed.isEmpty()&&hadPassword?existing.password:typed;
            target.passwordStored=true;
            target.notes=notes.getText().toString().trim();
            target.autoFailover=failover.isChecked();
            target.insecure=skipCert.isChecked();
            String displayName=fName.getText().toString().trim();
            if(!displayName.isEmpty())target.name=displayName;
            if(target.id==null||target.id.isEmpty())target.id=UUID.randomUUID().toString().replace("-","");
            applyExtraLines(target,extraLines);
            store.putServer(target);
            close(overlay);render();if(done!=null)done.onChanged();
            android.widget.Toast.makeText(ctx,"已保存到本机，尚未登录",0).show();
        });
        overlay.getViewTreeObserver().addOnGlobalLayoutListener(()->{
            android.graphics.Rect visible=new android.graphics.Rect();overlay.getWindowVisibleDisplayFrame(visible);
            int[] pos=new int[2];overlay.getLocationOnScreen(pos);
            int overlap=visible.isEmpty()?0:Math.max(0,pos[1]+overlay.getHeight()-visible.bottom);
            if(scroll.getPaddingBottom()!=overlap)scroll.setPadding(0,0,0,overlap);
        });
        ViewGroupHost host=findHost();if(host==null){editorOverlay=null;return;}host.attach(overlay);
        overlay.setFocusableInTouchMode(true);overlay.requestFocus();
        overlay.setOnKeyListener((v,key,event)->{if(key!=KeyEvent.KEYCODE_BACK)return false;if(event.getAction()==KeyEvent.ACTION_UP)close(overlay);return true;});
    }
    private Glass.Panel chromeButton(int kind,String description){
        Glass.Panel panel=new Glass.Panel(ctx);panel.setSurfaceRadius(100);panel.setClearDensity(.27f);panel.applyTheme(Theme.get());
        if(scene!=null)panel.setBackdrop(scene.backdrop());
        ImageView icon=new ImageView(ctx);icon.setImageDrawable(new ChromeGlyph(kind));icon.setColorFilter(Ui.TEXT);
        panel.addView(icon,new FrameLayout.LayoutParams(Ui.dp(ctx,21),Ui.dp(ctx,21),Gravity.CENTER));
        panel.setContentDescription(description);panel.setFocusable(true);UiStyle.protect(panel);
        return panel;
    }
    private static final class ChromeGlyph extends android.graphics.drawable.Drawable{
        final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);final android.graphics.Path path=new android.graphics.Path();
        ChromeGlyph(int kind){
            paint.setColor(Color.WHITE);paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(1.8f);paint.setStrokeCap(Paint.Cap.ROUND);paint.setStrokeJoin(Paint.Join.ROUND);
            if(kind==0){path.moveTo(12,5);path.lineTo(12,19);path.moveTo(5,12);path.lineTo(19,12);}
            else if(kind==1){path.addArc(4,4,20,20,40,280);path.moveTo(19,4);path.lineTo(19,9);path.lineTo(14,9);}
            else if(kind==2){path.moveTo(15,5);path.lineTo(8,12);path.lineTo(15,19);}
            else if(kind==3){path.addRoundRect(6,5,20,21,2,2,android.graphics.Path.Direction.CW);path.moveTo(15,5);path.lineTo(15,3);path.lineTo(3,3);path.lineTo(3,17);}
            else {
                // 扫码：三个定位角 + 中心方块
                path.moveTo(4,9);path.lineTo(4,4);path.lineTo(9,4);
                path.moveTo(15,4);path.lineTo(20,4);path.lineTo(20,9);
                path.moveTo(4,15);path.lineTo(4,20);path.lineTo(9,20);
                path.moveTo(20,15);path.lineTo(20,20);path.lineTo(15,20);
                path.addRect(10,10,14,14,android.graphics.Path.Direction.CW);
            }
        }
        public void draw(Canvas canvas){int save=canvas.save();canvas.translate(getBounds().left,getBounds().top);canvas.scale(getBounds().width()/24f,getBounds().height()/24f);canvas.drawPath(path,paint);canvas.restoreToCount(save);}
        public void setAlpha(int a){paint.setAlpha(a);invalidateSelf();}
        public void setColorFilter(android.graphics.ColorFilter f){paint.setColorFilter(f);invalidateSelf();}
        public int getOpacity(){return android.graphics.PixelFormat.TRANSLUCENT;}
    }
    private TextView editorAction(String text,Runnable action){
        TextView view=new TextView(ctx);view.setText(text);view.setTextSize(14);view.setTextColor(Ui.TEXT);
        view.setTypeface(UiStyle.typeface(ctx,true));view.setGravity(Gravity.CENTER);view.setMinHeight(Ui.dp(ctx,46));
        UiStyle.materialButton(view);UiStyle.protect(view);if(action!=null)view.setOnClickListener(v->action.run());return view;
    }
    private LinearLayout editorSection(LinearLayout parent,String label){
        TextView heading=new TextView(ctx);heading.setText(label);heading.setTextSize(12);heading.setTextColor(Ui.ACCENT);
        LinearLayout.LayoutParams hp=new LinearLayout.LayoutParams(-1,-2);hp.topMargin=Ui.dp(ctx,22);hp.bottomMargin=Ui.dp(ctx,8);parent.addView(heading,hp);
        LinearLayout section=new LinearLayout(ctx);section.setOrientation(LinearLayout.VERTICAL);
        section.setPadding(Ui.dp(ctx,14),Ui.dp(ctx,6),Ui.dp(ctx,14),Ui.dp(ctx,12));
        Glass.Panel panel=new Glass.Panel(ctx);panel.setSurfaceRadius(20);panel.setClearDensity(.27f);panel.applyTheme(Theme.get());
        if(scene!=null)panel.setBackdrop(scene.backdrop());
        panel.addView(section,new FrameLayout.LayoutParams(-1,-2));
        panel.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener(){
            public void onViewAttachedToWindow(View v){if(scene!=null)panel.setBackdrop(scene.backdrop());}
            public void onViewDetachedFromWindow(View v){panel.setBackdrop(null);}
        });
        parent.addView(panel,new LinearLayout.LayoutParams(-1,-2));return section;
    }
    private android.widget.Switch editorSwitch(LinearLayout parent,String label,boolean checked){
        android.widget.Switch toggle=new android.widget.Switch(ctx);toggle.setText(label);toggle.setTextSize(13);toggle.setTextColor(Ui.TEXT);
        toggle.setChecked(checked);toggle.setPadding(0,Ui.dp(ctx,12),0,Ui.dp(ctx,8));toggle.setMinHeight(Ui.dp(ctx,48));
        toggle.setThumbTintList(ColorStateList.valueOf(Ui.TEXT));
        toggle.setTrackTintList(new ColorStateList(new int[][]{new int[]{android.R.attr.state_checked},new int[]{}},new int[]{Ui.ACCENT,Ui.LINE}));
        parent.addView(toggle,new LinearLayout.LayoutParams(-1,-2));return toggle;
    }

    private LinearLayout.LayoutParams weight(float w, float leftMarginDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, w);
        if (leftMarginDp > 0) lp.leftMargin = Ui.dp(ctx, leftMarginDp);
        return lp;
    }

    private EditText field(LinearLayout parent, String hint, String value, boolean password) {
        EditText e = new EditText(ctx);
        e.setHint(hint);
        e.setText(value);
        e.setHintTextColor(Ui.TEXT_MUTE);
        e.setTextColor(Ui.TEXT);
        e.setTextSize(13.5f);
        UiStyle.role(e, "servers.input");
        e.setSingleLine(true);
        e.setBackground(Ui.inputSurface(ctx));
        e.setPadding(Ui.dp(ctx, 12), Ui.dp(ctx, 11), Ui.dp(ctx, 12), Ui.dp(ctx, 11));
        if (password) e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(ctx, 9);
        parent.addView(e, lp);
        return e;
    }

    /** 「⋯」菜单里的线路页：交给宿主当新页面打开，不在这里叠浮层。 */
    private void openLines(final Server server) {
        if (pageHost != null) {
            pageHost.openLines(server);
        }
    }

    /** 添加服务器页左栏：二维码 + 地址 + 状态。 */
    private View buildScanColumn(SetupServer scan) {
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.setPadding(Ui.dp(ctx, 24), Ui.statusBar(ctx) + Ui.dp(ctx, 26), Ui.dp(ctx, 24), Ui.dp(ctx, 24));

        TextView title = new TextView(ctx);
        title.setText("手机扫码配置");
        title.setTextColor(Ui.TEXT);
        title.setTextSize(20);
        title.setTypeface(UiStyle.typeface(ctx, true));
        title.setGravity(Gravity.CENTER);
        col.addView(title, new LinearLayout.LayoutParams(-1, -2));

        TextView sub = new TextView(ctx);
        sub.setText("连同一个 Wi-Fi 扫下面这个码\n边填边同步到右边");
        sub.setTextColor(Ui.TEXT_MUTE);
        sub.setTextSize(12);
        sub.setGravity(Gravity.CENTER);
        sub.setLineSpacing(0, 1.35f);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(-1, -2);
        subLp.topMargin = Ui.dp(ctx, 8);
        col.addView(sub, subLp);

        ImageView qr = new ImageView(ctx);
        int qs = Ui.dp(ctx, 288);
        qr.setImageBitmap(QrCode.encode(scan.address(), qs));
        qr.setScaleType(ImageView.ScaleType.FIT_CENTER);
        LinearLayout.LayoutParams qrLp = new LinearLayout.LayoutParams(qs, qs);
        qrLp.topMargin = Ui.dp(ctx, 16);
        col.addView(qr, qrLp);

        TextView addr = new TextView(ctx);
        addr.setText(scan.address());
        addr.setTextColor(0xFFE8B04B);
        addr.setTextSize(12);
        addr.setTypeface(Typeface.MONOSPACE);
        addr.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams addrLp = new LinearLayout.LayoutParams(-1, -2);
        addrLp.topMargin = Ui.dp(ctx, 12);
        col.addView(addr, addrLp);

        TextView state = new TextView(ctx);
        state.setText(scan.port() > 0 ? "等服务连接 · 手机还没打开" : "启动失败：" + scan.lastError());
        state.setTextColor(Ui.TEXT_MUTE);
        state.setTextSize(11);
        state.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams stateLp = new LinearLayout.LayoutParams(-1, -2);
        stateLp.topMargin = Ui.dp(ctx, 8);
        col.addView(state, stateLp);
        return col;
    }

    private void close(View overlay) {
        if(editorOverlay==overlay)editorOverlay=null;
        Object scan=overlay.getTag(SCAN_TAG);
        if(scan instanceof SetupServer)((SetupServer)scan).stop();
        overlay.setTag(SCAN_TAG,null);
        overlay.setTag(Boolean.FALSE);
        android.view.inputmethod.InputMethodManager ime=(android.view.inputmethod.InputMethodManager)ctx.getSystemService(Context.INPUT_METHOD_SERVICE);
        if(ime!=null&&overlay.getWindowToken()!=null)ime.hideSoftInputFromWindow(overlay.getWindowToken(),0);
        ViewGroupHost host = findHost();
        if (host != null) host.detach(overlay);
    }

    /** The activity that owns this page supplies the overlay layer. */
    interface ViewGroupHost {
        void attach(View v);
        void detach(View v);
    }

    /** 页面栈宿主：线路页是正式页面，走这里而不是浮层。 */
    interface PageHost {
        void openLines(Server server);
    }

    private ViewGroupHost findHost() {
        Context c = getContext();
        while (c instanceof android.content.ContextWrapper) {
            if (c instanceof ViewGroupHost) return (ViewGroupHost) c;
            c = ((android.content.ContextWrapper) c).getBaseContext();
        }
        // Pages opened outside MainActivity (the vault) have no shell, so use the window root.
        final android.view.ViewGroup root = this;
        return new ViewGroupHost() {
            @Override public void attach(android.view.View v) {
                android.view.View parent = root.getRootView() instanceof android.view.ViewGroup
                        ? (android.view.ViewGroup) root.getRootView() : root;
                if (v.getParent() instanceof android.view.ViewGroup) {
                    ((android.view.ViewGroup) v.getParent()).removeView(v);
                }
                ((android.view.ViewGroup) parent).addView(v, new android.view.ViewGroup.LayoutParams(-1, -1));
            }
            @Override public void detach(android.view.View v) {
                if (v.getParent() instanceof android.view.ViewGroup) {
                    ((android.view.ViewGroup) v.getParent()).removeView(v);
                }
            }
        };
    }
}
