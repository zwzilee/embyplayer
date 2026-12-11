package com.yamada.embypocket;

import android.content.Context;
import android.os.*;
import android.view.*;
import android.widget.*;
import org.json.*;
import java.util.*;
import java.util.concurrent.*;

/** The same all-server grouping as HistoryPage, with wide resume rows and bounded work. */
final class WatchResume extends LinearLayout {
    interface Cards { View card(Server server,JSONObject item); }
    private final WatchPage.Host host;
    private final Cards cards;
    private final Handler main=new Handler(Looper.getMainLooper());
    private ExecutorService worker;
    private final Map<String,Boolean> expanded=new HashMap<>();
    private int generation;
    private boolean active;
    WatchResume(WatchPage.Host host,Cards cards) { super(host.ctx()); this.host=host; this.cards=cards; setOrientation(1); }
    void stop() { active=false; generation++; main.removeCallbacksAndMessages(null); if(worker!=null)worker.shutdownNow(); worker=null; }
    void reload() {
        stop(); active=true; final int token=++generation; worker=Executors.newFixedThreadPool(3);
        removeAllViews(); List<Server> servers=host.store().servers();
        setVisibility(GONE);TextView heading=WatchViews.text(getContext(),"继续观看",16,Ui.TEXT);heading.setTypeface(null,1);heading.setPadding(Ui.dp(getContext(),14),Ui.dp(getContext(),8),Ui.dp(getContext(),14),Ui.dp(getContext(),8));heading.setBackground(Ui.round(Ui.CARD,Ui.dp(getContext(),22)));addView(heading,new LinearLayout.LayoutParams(-2,-2));
        for(Server server:servers){LinearLayout rows=WatchViews.column(getContext());rows.setVisibility(GONE);addView(rows,new LinearLayout.LayoutParams(-1,-2));
            JSONObject cache=HomeCache.read(host.ctx(),server); JSONObject resume=cache==null?null:cache.optJSONObject("resume");
            render(rows,server,resume,server.token==null||server.token.isEmpty()?"这个服务器还没有登录":"正在读取观看进度…");
            if(server.token==null||server.token.isEmpty())continue;
            worker.submit(()-> {
                JSONObject response=null; try { response=EmbyApi.resume(server,24); } catch(Exception ignored) { }
                final JSONObject fresh=ResumeData.valid(response)?response:null;
                if(Thread.currentThread().isInterrupted())return;
                if(fresh!=null)try { HomeCache.mergeWrite(host.ctx(),server,fresh,null,null); } catch(Exception ignored){}
                main.post(()-> { if(!active||token!=generation)return; if(fresh!=null){if(resume!=null&&String.valueOf(resume.optJSONObject("json")).equals(String.valueOf(fresh.optJSONObject("json"))))return;render(rows,server,fresh,"这个服务器还没有观看记录");}  });
            });
        }
    }
    private void render(LinearLayout rows,Server server,JSONObject response,String empty) {
        rows.removeAllViews(); JSONObject json=response==null?null:response.optJSONObject("json"); JSONArray items=json==null?null:json.optJSONArray("Items");
        int count=0; if(items!=null)for(int i=0;i<items.length();i++) { JSONObject item=items.optJSONObject(i); if(item==null||item.optString("Id").isEmpty())continue; WatchViews.add(rows,cards.card(server,item)); count++; }
        rows.setVisibility(count>0?VISIBLE:GONE);boolean any=false;for(int j=1;j<getChildCount();j++)if(getChildAt(j).getVisibility()==VISIBLE){any=true;break;}setVisibility(any?VISIBLE:GONE);
    }
    @Override protected void onDetachedFromWindow() { stop(); super.onDetachedFromWindow(); }
}
