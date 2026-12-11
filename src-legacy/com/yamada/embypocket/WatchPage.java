package com.yamada.embypocket;

import android.app.AlertDialog;
import android.content.Context;
import android.view.*;
import android.widget.*;
import org.json.*;
import java.util.*;

/** Native watch hub. Authentication belongs exclusively to Settings. */
final class WatchPage extends FrameLayout implements TraktSync.Listener {
    interface Host {
        Context ctx(); Store store();
        void play(String serverId,String itemId,String name,long positionTicks);
        void openItem(String serverId,String itemId,String name);
        void openServers();void searchTitle(String term);
    }
    private final Host host;
    private final EntryPills entries;
    private final LinearLayout body;
    private final ScrollView contentScroll;
    private final WatchResume resume;
    private final TrackingStore follows;
    private final TraktSync trakt;
    private List<TraktModels.Item> calendarItems=Collections.emptyList();
    private int selected,year,month,generation;
    private int calendarFlipDir=0; // 0=首次打开掀页动画, 1=下月, -1=上月
    private String day,calendarError="";
    private boolean attached,released,refreshing,calendarLoading;
    private android.app.Dialog dialog;
    private final int[] scrolls=new int[4];

    WatchPage(Host host) {
        super(host.ctx()); this.host=host; follows=new TrackingStore(host.ctx()); trakt=TraktSync.get(host.ctx());
        Calendar today=Calendar.getInstance(); year=today.get(Calendar.YEAR); month=today.get(Calendar.MONTH)+1; day=WatchDates.date(today);
        setClipChildren(false); setClipToPadding(false); setBackgroundColor(Ui.pageSurface());
        LinearLayout column=WatchViews.column(host.ctx());column.setClipChildren(false);column.setClipToPadding(false);
        entries=new EntryPills(host.ctx(),this::select); column.addView(entries.row,new LinearLayout.LayoutParams(-1,-2));
        entries.row.setTranslationZ(Ui.dp(host.ctx(),3));
        contentScroll=new ScrollView(host.ctx());contentScroll.setFillViewport(true);contentScroll.setVerticalScrollBarEnabled(false);contentScroll.setClipToPadding(false);
        // The host insets this page; the measured header places the ScrollView below it.
        contentScroll.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->updateViewportClip());
        column.addView(contentScroll,new LinearLayout.LayoutParams(-1,0,1));
        body=WatchViews.column(host.ctx()); int pad=Ui.pagePad(host.ctx()); body.setPadding(pad,Ui.dp(host.ctx(),10),pad,bottomClearance+Ui.dp(host.ctx(),12));
        contentScroll.addView(body,new FrameLayout.LayoutParams(-1,-2));
        addView(column,new FrameLayout.LayoutParams(-1,-1));
        resume=new WatchResume(host,(server,item)->ContinueRow.make(host.ctx(),server,item,()->host.openItem(server.id,item.optString("Id"),ResumeData.title(item)),v->{localActions(server.id,item,false);return true;}));
    }
    private int bottomClearance;
    void setBottomClearance(int px){bottomClearance=px;int b=px+Ui.dp(host.ctx(),12);if(body.getPaddingBottom()!=b)body.setPadding(body.getPaddingLeft(),body.getPaddingTop(),body.getPaddingRight(),b);}
    private void updateViewportClip() {
        contentScroll.setClipBounds((selected==2||selected==0) ? new android.graphics.Rect(0,0,contentScroll.getWidth(),contentScroll.getHeight()) : null);
    }
    private void select(int index) {
        if(index<0||index>3||released)return;
        scrolls[selected]=contentScroll.getScrollY(); if(selected==0)resume.stop();
        selected=index; updateViewportClip(); generation++; calendarLoading=false; entries.setSelected(index);
        if(index==2)calendarFlipDir=0;
        render();
        post(()->contentScroll.scrollTo(0,scrolls[selected]));
        if(index==2)loadCalendar();
    }
    void applyStyle() {
        if(released)return; setBackgroundColor(Ui.pageSurface()); entries.applyStyle(host.ctx());
        int pad=Ui.pagePad(host.ctx()); body.setPadding(pad,Ui.dp(host.ctx(),10),pad,bottomClearance+Ui.dp(host.ctx(),12));
        // Rebuild text ink without resetting the chosen section/date. Resume rows are refreshed on entry.
        if(selected!=0)render(); else WatchViews.style(body);
    }
    void reload() {
        if(released)return; host.store().load(); applyStyle(); if(attached) { render(); if(selected==2)loadCalendar(); refreshTrakt(); }
    }
    private void refreshTrakt() {
        if(!attached||refreshing||!trakt.isConnected())return; refreshing=true;
        trakt.refresh(()-> { refreshing=false; if(attached&&!released&&selected!=0&&selected!=2)render(); });
    }
    @Override public void onTraktChanged(TraktSync sync) { if(!attached||released)return; if(selected==0){syncPlayback();}else if(selected!=2)render();else if(!sync.isConnected()&&!calendarItems.isEmpty()){generation++;calendarItems=Collections.emptyList();renderCalendarBody();} }
    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow(); if(released)return; attached=true; trakt.addListener(this); applyStyle(); render(); if(selected==2)loadCalendar(); refreshTrakt();
    }
    @Override protected void onDetachedFromWindow() {
        attached=false; generation++; calendarLoading=false; resume.stop(); trakt.removeListener(this); closeDialog(); super.onDetachedFromWindow();
    }
    void release() { if(released)return; released=true; attached=false; generation++; trakt.removeListener(this); resume.stop(); closeDialog(); body.removeAllViews(); }
    private void closeDialog() { if(dialog!=null) { dialog.dismiss(); dialog=null; } }
    private void note(String text) { WatchViews.add(body,WatchViews.text(host.ctx(),text,12,Ui.TEXT_MUTE)); }
    private List<TraktModels.Item> shownPlayback;
    private void syncPlayback(){List<TraktModels.Item> cloud=trakt.cachedPlayback();if(cloud==shownPlayback)return;shownPlayback=cloud;if(cloud.isEmpty()){while(body.getChildCount()>1)body.removeViewAt(body.getChildCount()-1);return;}if(body.getChildCount()==1)WatchViews.add(body,WatchViews.section(host.ctx(),"Trakt 观看进度","云端"));int at=2;for(TraktModels.Item i:cloud){String sig=i.toJson().toString();View old=body.getChildAt(at);if(old==null||!sig.equals(old.getTag())){View card=traktCard(i);card.setTag(sig);if(old!=null){ViewGroup.LayoutParams lp=old.getLayoutParams();body.removeViewAt(at);body.addView(card,at,lp);}else WatchViews.add(body,card);}at++;}while(body.getChildCount()>at)body.removeViewAt(body.getChildCount()-1);}

    private void render() {
        if(released)return;
        if(selected==0) {
            if(resume.getParent()!=body) { body.removeAllViews(); body.addView(resume); }
            shownPlayback=null;if(attached)resume.reload();syncPlayback();
            return;
        }
        body.removeAllViews();
        if(selected==1)renderFavorites(); else if(selected==2)renderCalendar(); else renderFollows();
    }
    private void renderFavorites() {
        WatchViews.add(body,WatchViews.section(host.ctx(),"我的收藏","媒体库")); int count=0;
        JSONObject favorites=host.store().favorites(); Iterator<String> keys=favorites.keys();
        while(keys.hasNext()) { String sid=keys.next(); JSONArray items=favorites.optJSONArray(sid); if(items==null)continue;
            Server server=host.store().server(sid); note(server==null?"已移除的服务器":ServerLabels.displayName(server));
            for(int i=items.length()-1;i>=0;i--) { JSONObject item=items.optJSONObject(i); if(item==null||item.optString("Id").isEmpty())continue; WatchViews.add(body,localCard(sid,item,true)); count++; }
        }
        List<TraktModels.Item> remote=trakt.cachedFavorites(); if(!remote.isEmpty())WatchViews.add(body,WatchViews.section(host.ctx(),"Trakt 收藏",remote.size()+" 项"));
        for(TraktModels.Item item:remote) { WatchViews.add(body,traktCard(item)); count++; }
        if(count==0)WatchViews.empty(body,"还没有收藏","在影片详情页点收藏，即可在这里找到它。");
        traktStatus();
    }
    private void renderFollows() {
        WatchViews.add(body,WatchViews.section(host.ctx(),"正在追更","本机")); int count=0;
        Set<String> identities=new HashSet<>();
        for(JSONObject item:follows.items()) { identities.add(item.optString("_tracking_key")); WatchViews.add(body,localCard(item.optString("_server_id"),item,false)); count++; }
        List<TraktModels.Item> watchlist=trakt.cachedWatchlist(); if(!watchlist.isEmpty())WatchViews.add(body,WatchViews.section(host.ctx(),"Trakt 待看","云端"));
        for(TraktModels.Item item:watchlist) { if(identities.contains(TrackingStore.key("",fromTrakt(item))))continue; WatchViews.add(body,traktCard(item)); count++; }
        if(count==0)WatchViews.empty(body,"还没有追更的剧集","长按观看或收藏里的卡片，选择加入追更。");
        traktStatus();
    }
    private void traktStatus() { if(!trakt.isConnected())note("未连接 Trakt"); else if(refreshing)note("正在刷新 Trakt…"); else if(!trakt.error().isEmpty())note(trakt.error()); }
    private View localCard(String sid,JSONObject item,boolean favorite) {
        if(item.has("_trakt_metadata")) { try { return traktCard(new TraktModels.Item(item.getJSONObject("_trakt_metadata"))); } catch(Exception ignored){} }
        Server server=host.store().server(sid); String subtitle;
        boolean resumeItem=ResumeData.ticks(item)>0;
        if(resumeItem||"Episode".equals(item.optString("Type")))subtitle=ResumeData.subtitle(item);
        else subtitle=item.optInt("ProductionYear")>0?String.valueOf(item.optInt("ProductionYear")):"Series".equals(item.optString("Type"))?"剧集":"影片";
        String origin=server==null?"服务器已移除":ServerLabels.displayName(server);
        if(follows.contains(sid,item))origin+=" · 已追更";
        if(selected!=2&&subtitle.matches("S[0-9]+E[0-9]+ · 第 *[0-9]+ *集"))subtitle="第"+item.optInt("ParentIndexNumber")+"季 · 第"+item.optInt("IndexNumber")+"集";
        if(resumeItem)origin+=" · "+Math.round(ResumeData.fraction(item)*100)+"%";
        return WatchViews.card(host.ctx(),server,item,ResumeData.title(item),subtitle,origin,ResumeData.fraction(item),()-> {
            if(server==null)toast("原服务器已移除，无法打开此条目"); else host.openItem(sid,item.optString("Id"),ResumeData.title(item));
        },v->{ localActions(sid,item,favorite); return true; });
    }
    private void localActions(String sid,JSONObject item,boolean favorite) {
        boolean on=follows.contains(sid,item); String[] options=favorite?new String[]{on?"取消追更":"加入追更","取消本地收藏"}:new String[]{on?"取消追更":"加入追更"};
        closeDialog();
        GlassSheet.showItems(host.ctx(), ResumeData.title(item), null, options, index -> {
            try {
                if(index==0) { follows.set(sid,item,!on); toast(on?"已取消追更":"已加入追更"); }
                else host.store().toggleFavorite(sid,item.optString("Id"),item,false);
                if(selected!=0)render();
            } catch(Exception e) { toast("保存失败，请重试"); }
        });
    }
    private JSONObject fromTrakt(TraktModels.Item item) {
        JSONObject out=new JSONObject(),ids=new JSONObject(); try {
            if(item.tmdbId>0)ids.put("Tmdb",String.valueOf(item.tmdbId)); if(item.tvdbId>0)ids.put("Tvdb",String.valueOf(item.tvdbId)); if(item.traktId>0)ids.put("Trakt",String.valueOf(item.traktId)); if(!item.imdbId.isEmpty())ids.put("Imdb",item.imdbId);
            out.put("Id",item.key).put("Type","movie".equals(item.type)?"Movie":"Series").put("Name",item.showTitle.isEmpty()?item.title:item.showTitle).put("ProviderIds",ids).put("_trakt_metadata",item.toJson());
        } catch(JSONException ignored){} return out;
    }
    private String calendarEpisode(TraktModels.Item item) {
        String title=item.title.trim();
        if(title.isEmpty() || title.matches("(?i)episode(?:\\s*#?\\d+)?"))
            return item.episode>=0 ? "第"+item.episode+"集" : "剧集";
        return title;
    }
    private View traktCard(TraktModels.Item item) {
        String title=item.showTitle.isEmpty()?item.title:item.showTitle;
        String meta=item.season>=0?"S"+item.season+"E"+item.episode+" · "+item.title:(item.year>0?item.year+" · ":"")+("movie".equals(item.type)?"电影":"剧集");
        if("episode".equals(item.type)) {
            String episode=calendarEpisode(item);
            title=item.showTitle.isEmpty()?episode:item.showTitle;
            meta=(item.season>=0?"第"+item.season+"季 · ":"")+
                (item.episode>=0 && !episode.equals("第"+item.episode+"集")?"第"+item.episode+"集 · ":"")+episode;
        }
        if(selected!=2&&!item.firstAired.isEmpty())meta+=" · "+TraktModels.localDate(item.firstAired,TimeZone.getDefault());
        JSONObject follow=fromTrakt(item); boolean on=follows.contains("",follow);
        String source=(selected==2?"Trakt · 元数据":"Trakt")+(on?" · 已追更":""); if(item.progress>0)source+=" · "+Math.round(item.progress)+"%";
        return WatchViews.card(host.ctx(),item.posterUrl,null,null,title,meta,source,(float)item.progress/100f,()->{if(selected==2||selected==0)host.searchTitle(item.showTitle.trim().isEmpty()?item.title:item.showTitle);else metadata(item);},v->{ if(selected==2)calendarMenu(item,follow,false);else if(selected==0)progressMenu(item,follow);else localActions("",follow,false); return true; });
    }
    private String hideKey(TraktModels.Item i){return Util.md5(trakt.username()+"|"+i.key+"|"+i.firstAired);}
    private boolean calendarHidden(TraktModels.Item i){return host.ctx().getSharedPreferences("calendar_removed",0).getBoolean(hideKey(i),false);}
    private void calendarMenu(TraktModels.Item i,JSONObject follow,boolean confirm){closeDialog();Context c=host.ctx();android.app.Dialog pop=new android.app.Dialog(c);dialog=pop;pop.requestWindowFeature(Window.FEATURE_NO_TITLE);LinearLayout box=WatchViews.column(c);int pad=Ui.dp(c,16);box.setPadding(pad,pad,pad,pad);box.setBackground(Ui.round(Ui.CARD,Ui.dp(c,22)));String name=i.showTitle.isEmpty()?i.title:i.showTitle;TextView label=WatchViews.text(c,confirm?"从日历删除这一集？":name,18,Ui.TEXT);label.setTypeface(null,1);box.addView(label);TextView sub=WatchViews.text(c,confirm?"仅从本机日历移除，不更改 Trakt 观看历史。":"第"+i.season+"季 · 第"+i.episode+"集",13,Ui.TEXT_DIM);sub.setPadding(0,Ui.dp(c,5),0,Ui.dp(c,9));box.addView(sub);boolean on=follows.contains("",follow);String[] actions=confirm?new String[]{"确认删除","取消"}:new String[]{on?"取消追更":"加入追更","从日历删除","取消"};for(String action:actions){boolean del=action.contains("删除");TextView btn=WatchViews.text(c,action,15,del?Ui.errorText(c):Ui.TEXT);btn.setGravity(Gravity.CENTER);btn.setFocusable(true);btn.setBackground(Ui.round(Ui.alpha(del?Ui.errorText(c):Ui.TEXT,.075f),Ui.dp(c,14)));LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,Ui.dp(c,46));lp.topMargin=Ui.dp(c,5);box.addView(btn,lp);btn.setOnClickListener(v->{closeDialog();if(action.equals("取消"))return;if(del&&!confirm){calendarMenu(i,follow,true);return;}if(confirm){c.getSharedPreferences("calendar_removed",0).edit().putBoolean(hideKey(i),true).apply();renderCalendarBody();return;}try{follows.set("",follow,!on);renderCalendarBody();toast(on?"已取消追更":"已加入追更");}catch(Exception ex){toast("保存失败");}});}pop.setContentView(box);Window w=pop.getWindow();w.setBackgroundDrawableResource(android.R.color.transparent);w.setGravity(Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL);pop.show();w.setLayout(Math.min(Ui.dp(c,400),getResources().getDisplayMetrics().widthPixels-pad*2),-2);}
    private void progressMenu(TraktModels.Item item,JSONObject follow){
        Context c=host.ctx();boolean on=follows.contains("",follow);String name=item.showTitle.isEmpty()?item.title:item.showTitle;closeDialog();
        dialog=new AlertDialog.Builder(c,Ui.alertTheme(c)).setTitle(name).setItems(new String[]{on?"取消追更":"加入追更","删除这条观看进度"},(d,index)->{if(index==0){try{follows.set("",follow,!on);shownPlayback=null;syncPlayback();toast(on?"已取消追更":"已加入追更");}catch(Exception ex){toast("保存失败");}}else{dialog=new AlertDialog.Builder(c,Ui.alertTheme(c)).setTitle("删除这条观看进度？").setMessage("只移除 Trakt 中这条断点记录，不删除影片或已看历史。").setNegativeButton("取消",null).setPositiveButton("删除",(q,w)->trakt.removePlayback(item.playbackId,(ok,err)->{if(!released)toast(ok?"已删除观看进度":err);})).show();GlassButton.styleDialog(dialog);}}).setNegativeButton("取消",null).show();GlassButton.styleDialog(dialog);
    }
    private void metadata(TraktModels.Item item) {
        String title=item.showTitle.isEmpty()?item.title:item.showTitle;
        String message=(item.season>=0?"S"+item.season+"E"+item.episode+" · "+item.title+"\n\n":"")+(item.overview.isEmpty()?"暂无剧情简介":item.overview)+"\n\nTrakt 元数据，未匹配本地片源。请在资源库选择服务器查找。";
        closeDialog(); dialog=new AlertDialog.Builder(host.ctx(),Ui.alertTheme(host.ctx())).setTitle(title).setMessage(message).setPositiveButton("知道了",null).setNeutralButton(follows.contains("",fromTrakt(item))?"取消追更":"加入追更",(d,w)-> {
            try { follows.toggle("",fromTrakt(item)); if(selected!=0)render(); }catch(Exception e){toast("保存失败，请重试");}
        }).show();
    }
    private void loadCalendar() {
        if(!attached||released||selected!=2)return;
        final int token=++generation, requestedYear=year, requestedMonth=month;
        calendarItems=trakt.cachedCalendar(year,month); calendarError="";
        calendarLoading=trakt.isConnected(); renderCalendarBody();
        if(!calendarLoading)return;
        trakt.calendar(year,month,(items,error)-> {
            if(!attached||released||selected!=2||token!=generation||year!=requestedYear||month!=requestedMonth)return;
            String before=visibleCalendarStamp();calendarLoading=false; calendarError=error==null?"":error;
            if(calendarError.isEmpty())calendarItems=items;
            if(!before.equals(visibleCalendarStamp()))renderCalendarBody();
        });
    }
    private String visibleCalendarStamp(){StringBuilder s=new StringBuilder().append(calendarLoading).append(calendarError);for(TraktModels.Item i:calendarItems){s.append('|').append(i.firstAired);if(day.equals(i.localDate))s.append(i.showTitle).append(i.title).append(i.posterUrl).append(i.overview);}return s.toString();}
    private void renderCalendarBody() { body.removeAllViews(); renderCalendar(); }
    private void moveMonth(int delta) {
        calendarFlipDir = delta >= 0 ? 1 : -1;
        Calendar next=WatchDates.month(year,month); next.add(Calendar.MONTH,delta);
        year=next.get(Calendar.YEAR); month=next.get(Calendar.MONTH)+1; day=WatchDates.date(next);
        loadCalendar();
    }
    private TextView action(String label,Runnable run) {
        TextView v=WatchViews.text(host.ctx(),label,14,Ui.TEXT); v.setGravity(Gravity.CENTER);
        v.setMinHeight(Ui.dp(host.ctx(),48)); v.setFocusable(true); v.setClickable(true); v.setOnClickListener(w->run.run()); return v;
    }
    private void renderCalendar() {
        Context c=host.ctx(); Glass.Panel panel=WatchViews.panel(c); LinearLayout content=WatchViews.column(c);
        int pad=Ui.dp(c,12); content.setPadding(pad,pad,pad,pad); panel.addView(content,new FrameLayout.LayoutParams(-1,-2)); WatchViews.add(body,panel);
        if (Theme.get().style.animations && calendarFlipDir != Integer.MIN_VALUE) {
            final int dir = calendarFlipDir;
            calendarFlipDir = Integer.MIN_VALUE;
            panel.setCameraDistance(c.getResources().getDisplayMetrics().density * 9500f);
            panel.post(() -> {
                if (dir == 0) {
                    // 首次打开：从顶部装订线向下掀开日历本
                    panel.setPivotX(panel.getWidth() * 0.5f);
                    panel.setPivotY(0f);
                    panel.setRotationX(-24f);
                    panel.setAlpha(0f);
                    panel.setTranslationY(-Ui.dp(c, 16));
                    panel.animate().rotationX(0f).alpha(1f).translationY(0f).setDuration(380)
                            .setInterpolator(new android.view.animation.OvershootInterpolator(0.6f)).start();
                } else {
                    // 切换月份：沿书脊左右翻页
                    panel.setPivotX(dir > 0 ? panel.getWidth() : 0f);
                    panel.setPivotY(panel.getHeight() * 0.5f);
                    panel.setRotationY(dir > 0 ? 18f : -18f);
                    panel.setAlpha(0f);
                    panel.setTranslationX(dir * Ui.dp(c, 22));
                    panel.animate().rotationY(0f).alpha(1f).translationX(0f).setDuration(300)
                            .setInterpolator(new android.view.animation.PathInterpolator(0.2f, 0.85f, 0.25f, 1f)).start();
                }
            });
        }
        LinearLayout header=new LinearLayout(c); header.setGravity(Gravity.CENTER_VERTICAL);
        TextView label=WatchViews.text(c,year+"年"+month+"月",21,Ui.TEXT); label.setTypeface(null,1);
        header.addView(label,new LinearLayout.LayoutParams(0,-2,1));
        TextView prev=action("‹",()->moveMonth(-1)),next=action("›",()->moveMonth(1));
        prev.setContentDescription("上个月"); next.setContentDescription("下个月");
        header.addView(prev,new LinearLayout.LayoutParams(Ui.dp(c,48),Ui.dp(c,48))); header.addView(next,new LinearLayout.LayoutParams(Ui.dp(c,48),Ui.dp(c,48))); content.addView(header);
        LinearLayout weekdays=new LinearLayout(c); for(String s:new String[]{"一","二","三","四","五","六","日"}) {
            TextView t=WatchViews.text(c,s,12,Ui.TEXT_DIM); t.setGravity(Gravity.CENTER); weekdays.addView(t,new LinearLayout.LayoutParams(0,Ui.dp(c,36),1));
        } content.addView(weekdays);
        Map<String,Integer> counts=new HashMap<>(); for(TraktModels.Item item:calendarItems) { if(calendarHidden(item))continue;
            String date=TraktModels.localDate(item.firstAired,TimeZone.getDefault()); if(date.isEmpty())continue;
            counts.put(date,counts.containsKey(date)?counts.get(date)+1:1);
        }
        List<Calendar> cells=WatchDates.cells(year,month); String today=WatchDates.date(Calendar.getInstance());
        for(int week=0;week<6;week++) { LinearLayout row=new LinearLayout(c);
            for(int col=0;col<7;col++) { Calendar cell=cells.get(week*7+col); final String date=WatchDates.date(cell);
                boolean inMonth=cell.get(Calendar.MONTH)+1==month; int count=counts.containsKey(date)?counts.get(date):0;
                boolean chosen=date.equals(day);
                int accent=Ui.ACCENT, white=android.graphics.Color.WHITE;
                int accentInk=UiStyle.colorContrast(accent);
                LinearLayout t=WatchViews.column(c); t.setGravity(Gravity.CENTER);
                if(chosen) t.setBackground(Ui.round(accent,Ui.dp(c,12)));
                else if(count>0) t.setBackground(Ui.roundStroke(Ui.alpha(accent,UiStyle.isLumenDay(c)?.15f:.20f),Ui.dp(c,12),Math.max(1,Ui.dp(c,.6f)),Ui.alpha(accent,.35f)));
                else if(date.equals(today)) t.setBackground(Ui.roundStroke(android.graphics.Color.TRANSPARENT,Ui.dp(c,12),Math.max(1,Ui.dp(c,1f)),Ui.alpha(Ui.TEXT,.38f)));
                TextView number=WatchViews.text(c,String.valueOf(cell.get(Calendar.DAY_OF_MONTH)),15,chosen?accentInk:inMonth?Ui.TEXT:Ui.TEXT_MUTE);
                number.setGravity(Gravity.CENTER); number.setTypeface(null,chosen||date.equals(today)?1:0); t.addView(number);
                if(count>0) {
                    TextView badge=WatchViews.text(c,count+"集",10,chosen?accent:accentInk);
                    badge.setSingleLine(); badge.setGravity(Gravity.CENTER); badge.setPadding(Ui.dp(c,4),0,Ui.dp(c,4),0);
                    badge.setBackground(Ui.round(chosen?accentInk:accent,Ui.dp(c,10)));
                    LinearLayout.LayoutParams bp=new LinearLayout.LayoutParams(-2,-2); bp.topMargin=Ui.dp(c,3); t.addView(badge,bp);
                }
                if(!inMonth&&!chosen)t.setAlpha(.62f);
                t.setContentDescription(date+(date.equals(today)?"，今天":"")+(chosen?"，已选择":"")+"，"+count+"集播出");
                t.setClickable(true); t.setFocusable(true); t.setOnClickListener(v->{ day=date; if(!inMonth) {year=cell.get(Calendar.YEAR); month=cell.get(Calendar.MONTH)+1; loadCalendar();} else renderCalendarBody(); });
                LinearLayout.LayoutParams cp=new LinearLayout.LayoutParams(0,Ui.dp(c,48),1);
                int gap=Ui.dp(c,1); cp.setMargins(gap,gap,gap,gap); row.addView(t,cp);
            } content.addView(row);
        }
        LinearLayout tools=new LinearLayout(c); tools.setGravity(Gravity.END); tools.addView(action("今天",()-> { Calendar now=Calendar.getInstance(); year=now.get(Calendar.YEAR); month=now.get(Calendar.MONTH)+1; day=WatchDates.date(now); loadCalendar(); }),new LinearLayout.LayoutParams(Ui.dp(c,68),-2));
        tools.addView(action(calendarLoading?"刷新中…":"刷新",()-> {if(!calendarLoading)loadCalendar();}),new LinearLayout.LayoutParams(Ui.dp(c,68),-2)); body.addView(tools);
        TextView summary=WatchViews.text(c,month+"月"+Integer.parseInt(day.substring(8))+"日 · "+(counts.containsKey(day)?counts.get(day):0)+"集",16,Ui.TEXT);
        summary.setTypeface(null,1); WatchViews.add(body,summary); int count=0;
        for(TraktModels.Item item:calendarItems)if(!calendarHidden(item)&&day.equals(TraktModels.localDate(item.firstAired,TimeZone.getDefault()))) {
            View card=traktCard(item);
            if(Theme.get().style.animations){
                final int idx=count;
                card.setAlpha(0f);
                card.setTranslationY(Ui.dp(c,14));
                card.animate().alpha(1f).translationY(0f).setStartDelay(Math.min(idx*40L,200L)).setDuration(240)
                        .setInterpolator(new android.view.animation.PathInterpolator(0.2f,0.85f,0.25f,1f)).start();
            }
            WatchViews.add(body,card);count++;
        }
        if(count==0)note(calendarLoading?"正在读取播出日历…":"该日期暂无已缓存的播出条目");
        if(!calendarError.isEmpty())note(calendarError+" · 保留已有缓存");
        traktStatus();
    }
    private void toast(String s) { Toast.makeText(host.ctx(),s,Toast.LENGTH_SHORT).show(); }
}

