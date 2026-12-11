package com.yamada.embypocket;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Route management. Every write starts from the live account, never the opening snapshot. */
final class ServerLinesPage extends FrameLayout {
    interface Done { void onChanged(); void onSwitched(); }
    private final Context ctx;
    private final Store store;
    private final String serverId;
    private final Done done;
    private Server target;
    private LinearLayout listBody;
    private TextView status;
    private Switch failover;
    private boolean binding, released;
    private FrameLayout sheetLayer;
    private ViewTreeObserver.OnGlobalLayoutListener keyboardListener;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Map<String, Long> results = new HashMap<>();
    private final Set<String> pending = new HashSet<>();
    private volatile int testGeneration;
    private volatile Thread worker;
    private final List<Glass.Panel> panels = new ArrayList<>();
    private View backdrop;

    ServerLinesPage(Context ctx, Store store, Server target, Done done) {
        super(ctx); this.ctx=ctx; this.store=store; this.target=target;
        this.serverId=target.id; this.done=done; build();
    }

    void build() {
        // Keep the user's home wallpaper; a translucent veil is not a replacement image.
        setBackgroundColor(Ui.veil());
        LinearLayout column = new LinearLayout(ctx); column.setOrientation(LinearLayout.VERTICAL);
        int pad=Math.max(Ui.dp(ctx,16),Ui.pagePad(ctx));
        column.setPadding(pad,Ui.dp(ctx,14),pad,Ui.dp(ctx,14));
        addView(column,new FrameLayout.LayoutParams(-1,-1));
        LinearLayout head=new LinearLayout(ctx); head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title=label("服务器线路",22,Ui.TEXT);title.setTypeface(null,Typeface.BOLD);
        head.addView(title,new LinearLayout.LayoutParams(0,-2,1));
        TextView test=action("全部测延迟",false); test.setOnClickListener(v->measure(null));
        head.addView(test); column.addView(head);
        status=label("",12,Ui.TEXT_MUTE); status.setPadding(0,Ui.dp(ctx,8),0,Ui.dp(ctx,12));
        column.addView(status);
        ScrollView scroll=new ScrollView(ctx);scroll.setVerticalScrollBarEnabled(false);scroll.setFillViewport(true);
        column.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout body=new LinearLayout(ctx);body.setOrientation(LinearLayout.VERTICAL);scroll.addView(body);
        LinearLayout options=vertical(); options.setPadding(Ui.dp(ctx,14),Ui.dp(ctx,8),Ui.dp(ctx,14),Ui.dp(ctx,8));
        GlassButton.apply(options,18);UiStyle.protect(options);
        failover=toggle(options,"自动故障切换","连接失败时由连接管理器尝试已有备用线路");
        body.addView(options,new LinearLayout.LayoutParams(-1,-2));
        failover.setOnCheckedChangeListener((b,on)->{if(!binding) change(s->s.autoFailover=on,false,"已更新故障切换设置");});
        TextView hint=label("线路列表  ·  点击卡片切换",12,Ui.TEXT_MUTE);hint.setPadding(0,Ui.dp(ctx,18),0,Ui.dp(ctx,9));body.addView(hint);
        listBody=vertical();body.addView(listBody,new LinearLayout.LayoutParams(-1,-2));
        TextView note=label("连接延迟检测不等于下载速度。备用入口须属于同一服务器；检测不会发送账号令牌。",11,Ui.TEXT_MUTE);
        note.setPadding(0,Ui.dp(ctx,14),0,Ui.dp(ctx,14));body.addView(note);
        TextView add=action("＋ 添加线路",true);add.setOnClickListener(v->editSheet(null));column.addView(add,new LinearLayout.LayoutParams(-1,-2));
        renderLines();
    }

    private LinearLayout vertical(){LinearLayout v=new LinearLayout(ctx);v.setOrientation(LinearLayout.VERTICAL);return v;}
    private TextView label(String text,float size,int color){TextView v=new TextView(ctx);v.setText(text);v.setTextSize(size);v.setTextColor(color);return v;}
    private TextView action(String text,boolean primary){
        TextView v=label(text,13,primary?Ui.ACCENT:Ui.TEXT_DIM);v.setGravity(Gravity.CENTER);
        v.setMinHeight(Ui.dp(ctx,44));v.setPadding(Ui.dp(ctx,12),Ui.dp(ctx,8),Ui.dp(ctx,12),Ui.dp(ctx,8));
        GlassButton.apply(v,12);UiStyle.protect(v);return v;
    }
    private Switch toggle(LinearLayout box,String title,String hint){
        Switch v=new Switch(ctx);v.setText(title);v.setTextColor(Ui.TEXT);v.setTextSize(14);v.setMinHeight(Ui.dp(ctx,48));
        android.content.res.ColorStateList tint=new android.content.res.ColorStateList(new int[][]{new int[]{android.R.attr.state_checked},new int[]{}},new int[]{Ui.ACCENT,Ui.TEXT_DIM});
        v.setThumbTintList(tint);box.addView(v,new LinearLayout.LayoutParams(-1,-2));
        TextView subtitle=label(hint,11,Ui.TEXT_MUTE);box.addView(subtitle);return v;
    }
    private Server live(){return store.server(serverId);}
    private String id(Server.Line line){return line.id==null?"":line.id;}
    private Server.Line line(Server s,String id){if(s.lines!=null)for(Server.Line l:s.lines)if(id.equals(l.id))return l;return null;}
    private List<Server.Line> routes(Server s){
        List<Server.Line> out=new ArrayList<>();Server.Line primary=new Server.Line();primary.id="";primary.name="主线路";primary.url=s.url;primary.path=s.path;
        out.add(primary);if(s.lines!=null)out.addAll(s.lines);return out;
    }
    private String root(Server s,Server.Line line){Server copy=Server.fromJson(s.toJson());copy.activeLineId=id(line);return copy.root();}
    private String signature(Server s,Server.Line line){return id(line)+"\n"+root(s,line);}
    private void renderLines(){
        Server now=live();if(now!=null)target=now;
        for(Glass.Panel p:panels)p.setBackdrop(null);panels.clear();listBody.removeAllViews();
        binding=true;failover.setChecked(now!=null&&now.autoFailover);binding=false;
        failover.setEnabled(now!=null);
        if(now==null){status.setText("服务器已删除，无法继续操作");cancelTests();return;}
        status.setText(target.label()+" · "+routes(target).size()+" 条线路");
        List<Server.Line> all=routes(target);for(int i=0;i<all.size();i++)listBody.addView(row(all.get(i),i,all.size()));
    }
    private View row(Server.Line line,int index,int count){
        String key=id(line);boolean active=key.equals(target.activeLineId==null?"":target.activeLineId);
        Glass.Panel panel=new Glass.Panel(ctx);panel.setSurfaceRadius(18);panel.setClearDensity(.27f);panel.applyTheme(Theme.get());panel.setBackdrop(backdrop);panels.add(panel);
        panel.setBackground(Ui.round(Color.TRANSPARENT,Ui.dp(ctx,18)));panel.setClipToOutline(true);UiStyle.protect(panel);
        LinearLayout card=vertical();card.setPadding(Ui.dp(ctx,14),Ui.dp(ctx,12),Ui.dp(ctx,14),Ui.dp(ctx,10));panel.addView(card,new FrameLayout.LayoutParams(-1,-2));
        LinearLayout heading=new LinearLayout(ctx);heading.setGravity(Gravity.CENTER_VERTICAL);
        TextView name=label((active?"●  ":"")+(line.name==null||line.name.trim().isEmpty()?"备用线路":line.name),16,active?Ui.ACCENT:Ui.TEXT);
        name.setTypeface(null,Typeface.BOLD);heading.addView(name,new LinearLayout.LayoutParams(0,-2,1));
        String sig=signature(target,line);Long ms=results.get(sig);
        String latency=pending.contains(sig)?"检测中…":ms==null?"未检测":ms<0?"连接失败":ms+" ms";
        heading.addView(label(latency,12,ms!=null&&ms<0?Ui.errorText(ctx):Ui.TEXT_MUTE));card.addView(heading);
        TextView address=label(root(target,line),12,Ui.TEXT_DIM);address.setMaxLines(2);address.setEllipsize(TextUtils.TruncateAt.MIDDLE);address.setPadding(0,Ui.dp(ctx,6),0,Ui.dp(ctx,5));card.addView(address);
        TextView meta=label(index==0?"主线路 · 不可删除":(line.reverseProxy?"反向代理":"备用入口")+(active?" · 当前使用":""),11,Ui.TEXT_MUTE);card.addView(meta);
        LinearLayout tools=new LinearLayout(ctx);tools.setPadding(0,Ui.dp(ctx,8),0,0);card.addView(tools);
        tool(tools,"测延迟",()->measure(key));tool(tools,"编辑",()->editSheet(key));
        if(index>0){tool(tools,"更多",()->routeMenu(key,index,count));}
        panel.setOnClickListener(v->pick(key));card.setOnClickListener(v->pick(key));
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.bottomMargin=Ui.dp(ctx,10);panel.setLayoutParams(lp);return panel;
    }
    private void tool(LinearLayout parent,String text,Runnable click){TextView b=action(text,false);LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-2,1);lp.rightMargin=Ui.dp(ctx,5);parent.addView(b,lp);b.setOnClickListener(v->click.run());}
    private interface Mutation {void apply(Server s);}
    private boolean change(Mutation mutation,boolean switched,String message){
        if(released)return false;
        synchronized(store){Server s=live();if(s==null){renderLines();return false;}if(ServerBlock.blocked(s)){setStatus(ServerBlock.message());return false;}mutation.apply(s);store.putServer(s);target=s;}
        cancelTests();renderLines();setStatus(message);if(done!=null){done.onChanged();if(switched)done.onSwitched();}return true;
    }
    private void pick(String key){
        Server now=live();if(now==null){renderLines();return;}Server.Line l=key.isEmpty()?routes(now).get(0):line(now,key);
        if(l==null){renderLines();return;}if(ServerBlock.blocked(root(now,l))||ServerBlock.blocked(l.path)){setStatus(ServerBlock.message());return;}
        if(key.equals(now.activeLineId==null?"":now.activeLineId)){setStatus("已在使用此线路");return;}
        change(s->{if(key.isEmpty()||line(s,key)!=null)s.activeLineId=key;},true,"已切换线路");
    }

    private void routeMenu(String key,int index,int count){
        LinearLayout box=openSheet("线路操作");if(box==null)return;
        TextView up=action("上移",false);up.setEnabled(index>1);up.setAlpha(index>1?1f:0.35f);box.addView(up);up.setOnClickListener(v->{closeSheet();move(key,-1);});
        TextView down=action("下移",false);down.setEnabled(index<count-1);down.setAlpha(index<count-1?1f:0.35f);box.addView(down);down.setOnClickListener(v->{closeSheet();move(key,1);});
        TextView del=action("删除线路…",false);del.setTextColor(Ui.errorText(ctx));box.addView(del);del.setOnClickListener(v->confirmRemove(key));
        TextView cancel=action("取消",false);box.addView(cancel);cancel.setOnClickListener(v->closeSheet());
    }
    private void move(String key,int delta){change(s->{if(s.lines==null)return;for(int i=0;i<s.lines.size();i++)if(key.equals(s.lines.get(i).id)){int to=i+delta;if(to>=0&&to<s.lines.size())java.util.Collections.swap(s.lines,i,to);break;}},false,"已调整线路顺序");}
    private void confirmRemove(String key){
        if(key.isEmpty())return;LinearLayout box=openSheet("删除这条备用线路？");if(box==null)return;
        box.addView(label("如正在使用，将恢复主线路。此操作不会删除服务器账号。",12,Ui.TEXT_MUTE));
        TextView del=action("确认删除",true);box.addView(del);del.setOnClickListener(v->{
            Server s=live();boolean switched=s!=null&&key.equals(s.activeLineId);
            if(change(now->{if(now.lines!=null)for(int i=now.lines.size()-1;i>=0;i--)if(key.equals(now.lines.get(i).id))now.lines.remove(i);if(key.equals(now.activeLineId))now.activeLineId="";},switched,"已删除线路"))closeSheet();
        });TextView cancel=action("取消",false);box.addView(cancel);cancel.setOnClickListener(v->closeSheet());
    }

    private void editSheet(String key){
        Server s=live();if(s==null){renderLines();return;}
        final boolean adding=key==null, primary="".equals(key);
        final Server.Line old=adding?null:primary?routes(s).get(0):line(s,key);
        if(!adding&&old==null){renderLines();return;}
        // Compare only the edited route, not unrelated account/token changes.
        final String before=old==null?"":editableSignature(old);
        LinearLayout box=openSheet(adding?"添加线路":primary?"编辑主线路":"编辑线路");if(box==null)return;
        box.addView(label("仅用于同一服务器的入口；切换线路沿用此账号，不向检测接口发送令牌。",11,Ui.TEXT_MUTE));
        EditText name=field(box,"线路名称",adding?"":old.name);
        name.setEnabled(!primary);if(primary)name.setText("主线路");
        String formPath=adding?"":old.path;
        if(!adding&&!primary&&!old.reverseProxy&&(formPath==null||formPath.trim().isEmpty()))formPath=s.path;
        ServerLineAddress parsed=null;
        if(old!=null)try{parsed=ServerLineAddress.parse(old.url,formPath,true);}catch(IllegalArgumentException ignored){}
        Switch https=toggle(box,"HTTPS","粘贴完整 HTTP(S) 地址时，以地址中的协议为准");
        https.setChecked(parsed==null||parsed.https);
        EditText address=field(box,"主机:端口 / [IPv6]:端口 / 完整地址",parsed==null?(adding?"":old.url):parsed.hostPort);
        address.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_URI);
        EditText path=field(box,"独立路径（留空按下方反代开关处理）",parsed==null?formPath:parsed.path);
        Switch proxy=toggle(box,"反向代理","空路径：开启时使用入口根路径；关闭时继承主线路路径");proxy.setChecked(!adding&&!primary&&old.reverseProxy);
        if(primary){proxy.setEnabled(false);proxy.setChecked(s.path!=null&&!s.path.isEmpty());}
        TextView error=label("",12,Ui.errorText(ctx));error.setVisibility(GONE);box.addView(error);
        TextView save=action(adding?"添加线路":"保存更改",true);box.addView(save);
        save.setOnClickListener(v->{
            final ServerLineAddress a;
            try{a=ServerLineAddress.parse(address.getText().toString(),path.getText().toString(),https.isChecked());}
            catch(IllegalArgumentException e){error.setText(e.getMessage());error.setVisibility(VISIBLE);return;}
            if(ServerBlock.blocked(a.origin)||ServerBlock.blocked(a.path)){error.setText(ServerBlock.message());error.setVisibility(VISIBLE);return;}
            String newName=name.getText().toString().trim();
            boolean switched=false;
            synchronized(store){
                Server now=live();if(now==null){error.setText("服务器已删除，不能保存");error.setVisibility(VISIBLE);return;}
                if(ServerBlock.blocked(now)){error.setText(ServerBlock.message());error.setVisibility(VISIBLE);return;}
                Server.Line current=adding?null:primary?routes(now).get(0):line(now,key);
                if(!adding&&(current==null||!before.equals(editableSignature(current)))){error.setText("此线路已在其他位置修改或删除，请关闭后重新编辑");error.setVisibility(VISIBLE);return;}
                Server candidate=Server.fromJson(now.toJson());
                String full;
                if(primary){candidate.url=a.origin;candidate.path=a.path;candidate.activeLineId="";full=candidate.root();}
                else{Server.Line draft=new Server.Line();draft.id="form-validation";draft.url=a.origin;draft.path=a.path;draft.reverseProxy=proxy.isChecked();candidate.lines=new ArrayList<>();candidate.lines.add(draft);candidate.activeLineId=draft.id;full=candidate.root();}
                for(Server.Line other:routes(now)){
                    if(!adding&&id(other).equals(key))continue;
                    if(full.equals(root(now,other))){error.setText("已有相同入口和路径的线路");error.setVisibility(VISIBLE);return;}
                }
                if(primary){now.url=a.origin;now.path=a.path;switched=now.activeLineId==null||now.activeLineId.isEmpty();}
                else{
                    if(now.lines==null)now.lines=new ArrayList<>();
                    if(adding){current=new Server.Line();current.id=UUID.randomUUID().toString();now.lines.add(current);}
                    current.name=newName.isEmpty()?"备用线路":newName;current.url=a.origin;current.path=a.path;current.reverseProxy=proxy.isChecked();current.latencyMs=-1;
                    switched=id(current).equals(now.activeLineId);
                }
                // No credential fields are copied from the stale opening record or form.
                store.putServer(now);target=now;
            }
            cancelTests();closeSheet();renderLines();setStatus(adding?"已添加线路，点击卡片使用":"已保存线路");
            if(done!=null){done.onChanged();if(switched)done.onSwitched();}
        });
        TextView cancel=action("取消",false);box.addView(cancel);cancel.setOnClickListener(v->closeSheet());
    }
    private String editableSignature(Server.Line l){return l.name+"\n"+l.url+"\n"+l.path+"\n"+l.reverseProxy;}
    private EditText field(LinearLayout box,String hint,String value){
        TextView caption=label(hint,12,Ui.TEXT_MUTE);caption.setPadding(0,Ui.dp(ctx,10),0,Ui.dp(ctx,3));box.addView(caption);
        EditText e=new EditText(ctx);e.setText(value==null?"":value);e.setHint(hint);e.setTextColor(Ui.TEXT);e.setHintTextColor(Ui.TEXT_MUTE);e.setTextSize(14);e.setSingleLine(true);
        e.setInputType(InputType.TYPE_CLASS_TEXT);e.setPadding(Ui.dp(ctx,12),Ui.dp(ctx,10),Ui.dp(ctx,12),Ui.dp(ctx,10));
        e.setBackground(Ui.inputSurface(ctx));UiStyle.role(e,"servers.input");
        box.addView(e,new LinearLayout.LayoutParams(-1,-2));return e;
    }
    private LinearLayout openSheet(String title){
        if(released)return null;closeSheet();cancelTests();
        FrameLayout layer=new FrameLayout(ctx);layer.setBackgroundColor(Ui.BG);layer.setClickable(true);sheetLayer=layer;
        ScrollView scroll=new ScrollView(ctx);scroll.setFillViewport(false);scroll.setVerticalScrollBarEnabled(false);
        FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM);lp.setMargins(Ui.dp(ctx,12),Ui.dp(ctx,16),Ui.dp(ctx,12),Ui.dp(ctx,12));
        layer.addView(scroll,lp);
        LinearLayout box=vertical();box.setPadding(Ui.dp(ctx,18),Ui.dp(ctx,16),Ui.dp(ctx,18),Ui.dp(ctx,12));box.setClickable(true);GlassButton.apply(box,22);UiStyle.protect(box);scroll.addView(box);
        TextView heading=label(title,19,Ui.ACCENT);heading.setTypeface(null,Typeface.BOLD);box.addView(heading);
        layer.setOnClickListener(v->closeSheet());addView(layer,new FrameLayout.LayoutParams(-1,-1));
        keyboardListener=()->{
            android.graphics.Rect visible=new android.graphics.Rect();layer.getWindowVisibleDisplayFrame(visible);
            int hidden=Math.max(0,layer.getRootView().getHeight()-visible.bottom);
            int margin=Ui.dp(ctx,12)+(hidden>Ui.dp(ctx,100)?hidden:0);
            int max=Math.max(Ui.dp(ctx,120),layer.getHeight()-margin-Ui.dp(ctx,24));
            if(lp.bottomMargin!=margin||lp.height!=Math.min(max,box.getMeasuredHeight())){
                lp.bottomMargin=margin;lp.height=Math.min(max,Math.max(Ui.dp(ctx,80),box.getMeasuredHeight()));scroll.setLayoutParams(lp);
            }
        };layer.getViewTreeObserver().addOnGlobalLayoutListener(keyboardListener);
        return box;
    }
    private void closeSheet(){
        if(sheetLayer==null)return;
        if(keyboardListener!=null&&sheetLayer.getViewTreeObserver().isAlive())sheetLayer.getViewTreeObserver().removeOnGlobalLayoutListener(keyboardListener);
        keyboardListener=null;
        InputMethodManager ime=(InputMethodManager)ctx.getSystemService(Context.INPUT_METHOD_SERVICE);
        if(ime!=null)ime.hideSoftInputFromWindow(sheetLayer.getWindowToken(),0);
        removeView(sheetLayer);sheetLayer=null;
    }

    /** Token-free System/Info/Public round trip, serial to avoid request floods. */
    private void measure(String only){
        if(released)return;Server now=live();if(now==null){renderLines();return;}
        if(worker!=null&&worker.isAlive()){setStatus("正在检测，请稍候；返回可取消");return;}
        cancelTests();final int generation=testGeneration;final List<Server.Line> jobs=new ArrayList<>();
        for(Server.Line l:routes(now))if(only==null||only.equals(id(l))){
            if(!ServerBlock.blocked(now)&&!ServerBlock.blocked(root(now,l))&&!ServerBlock.blocked(l.path)){jobs.add(l);pending.add(signature(now,l));}
        }
        if(jobs.isEmpty()){setStatus("没有可检测的线路");return;}
        final Server snapshot=Server.fromJson(now.toJson());renderLines();setStatus("连接延迟检测中…");
        worker=new Thread(()->{
            for(Server.Line l:jobs){
                if(generation!=testGeneration||Thread.currentThread().isInterrupted())return;
                final String sig=signature(snapshot,l);final String key=id(l);
                // Recheck before starting another request; deleted servers/routes never get probed next.
                Server latest=live();Server.Line latestLine=latest==null?null:key.isEmpty()?routes(latest).get(0):line(latest,key);
                if(latestLine==null||!sig.equals(signature(latest,latestLine)))continue;
                long elapsed=-1;long start=SystemClock.elapsedRealtime();
                try{org.json.JSONObject r=EmbyApi.publicInfo(root(snapshot,l));
                    if(r!=null&&r.optBoolean("ok")&&!r.optString("id","").isEmpty()&&(snapshot.serverId==null||snapshot.serverId.isEmpty()||snapshot.serverId.equals(r.optString("id"))))elapsed=Math.max(0,SystemClock.elapsedRealtime()-start);
                }catch(Exception ignored){}
                final long ms=elapsed;
                handler.post(()->{
                    if(released||generation!=testGeneration)return;
                    Server current=live();if(current==null){renderLines();return;}
                    Server.Line currentLine=key.isEmpty()?routes(current).get(0):line(current,key);
                    if(currentLine!=null&&sig.equals(signature(current,currentLine)))results.put(sig,ms);
                    pending.remove(sig);renderLines();
                });
            }
            handler.post(()->{if(!released&&generation==testGeneration){pending.clear();worker=null;renderLines();setStatus("连接延迟检测完成");}});
        },"server-line-latency");worker.start();
    }
    private void cancelTests(){testGeneration++;if(worker!=null)worker.interrupt();pending.clear();handler.removeCallbacksAndMessages(null);}
    private void setStatus(String text){if(status!=null)status.setText(text);}
    static String join(String base,String path){return ServerLineAddress.join(base,path);}

    /** Optional caller binding, plus safe discovery of the existing wallpaper sibling. */
    void setBackdrop(View source){backdrop=source;for(Glass.Panel p:panels)p.setBackdrop(source);}
    private View wallpaper(View v){if(v instanceof WallpaperView)return v;if(v instanceof ViewGroup){ViewGroup g=(ViewGroup)v;for(int i=0;i<g.getChildCount();i++){View found=wallpaper(g.getChildAt(i));if(found!=null)return found;}}return null;}
    @Override protected void onAttachedToWindow(){super.onAttachedToWindow();if(!released){if(backdrop==null)setBackdrop(wallpaper(getRootView()));renderLines();}}
    @Override protected void onDetachedFromWindow(){cancelTests();closeSheet();for(Glass.Panel p:panels)p.setBackdrop(null);backdrop=null;super.onDetachedFromWindow();}
    boolean back(){cancelTests();if(sheetLayer!=null){closeSheet();renderLines();return true;}return false;}
    public void release(){if(released)return;released=true;cancelTests();closeSheet();for(Glass.Panel p:panels)p.setBackdrop(null);panels.clear();backdrop=null;}
}
