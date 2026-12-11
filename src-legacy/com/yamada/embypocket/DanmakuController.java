package com.yamada.embypocket;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.ImageView;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Owns one media item's requests. No Emby token or video bytes are ever sent to the source. */
final class DanmakuController {
    private final Context context;
    private final PlayerDrawer drawer;
    private final DanmakuView view;
    private final ImageView button;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final ExecutorService worker=Executors.newSingleThreadExecutor(r->new Thread(r,"danmaku-source"));
    private final SharedPreferences preferences;
    private final SharedPreferences.OnSharedPreferenceChangeListener changed=(p,key)->ui.post(()->{
        /* The panel pins the source itself and then refreshes once; reacting here too made a single
           tap search twice and let the two passes race for the same generation token. */
        if(DanmakuSources.KEY_ACTIVE.equals(key))return;
        if("app_id".equals(key)||"app_secret".equals(key)) {clientInvalid=true;identityChanged=true;}
        refresh();
    });
    private Future<?> job;
    private volatile int generation;
    private boolean destroyed,display=true,metadataReady,foreground=true;
    private String source="",keyword="",status="等待影片信息",selectedLabel="";
    /** Arc title from Emby's SeasonName ("长安"), used when a mirror names the season that way. */
    private String seasonAlias="";
    private int conversion=-1,episodeNumber,season;
    private long selectedId;
    private List<DanmakuApi.Episode> candidates=new ArrayList<>();
    private DanmakuApi apiClient;
    private String clientSource="";
    private boolean truncatedResults,wasEnabled,identityChanged;
    private volatile boolean clientInvalid;

    DanmakuController(Context context,PlayerDrawer drawer,DanmakuView view,ImageView button) {
        this.context=context.getApplicationContext();this.drawer=drawer;this.view=view;this.button=button;
        preferences=this.context.getSharedPreferences("danmaku",Context.MODE_PRIVATE);
        preferences.registerOnSharedPreferenceChangeListener(changed);
        button.setOnClickListener(v->show());refresh();
    }
    void metadata(String title,int episode,int season) {metadata(title,episode,season,"");}
    void metadata(String title,int episode,int season,String seasonTitle) {
        if(destroyed)return;
        keyword=title==null?"":title.trim();episodeNumber=Math.max(0,episode);this.season=Math.max(0,season);
        this.seasonAlias=aliasOf(keyword,seasonTitle);
        metadataReady=true;
        if(DanmakuPrefs.enabled(context)&&!recalled())search(keyword,false);
    }
    /** Mirrors name an arc after its own title ("唐朝诡事录之长安") instead of "第3季".
        A SeasonName that is just "Season 3"/"第三季" carries no alias, so it is ignored. */
    static String aliasOf(String series,String seasonTitle) {
        String[] all=aliasTerms(series,seasonTitle);
        return all.length==0?"":all[0];
    }
    /** Search terms to try for an arc-titled season, most likely first. Empty when the season
        title is useless. The connector differs per show ("之"/space/none), so all three are tried. */
    static String[] aliasTerms(String series,String seasonTitle) {
        String s=seasonTitle==null?"":seasonTitle.trim();
        if(s.isEmpty())return new String[0];
        String bare=normalized(s);
        if(bare.isEmpty())return new String[0];
        if(bare.matches("^(第[0-9一二三四五六七八九十]+[季部]|season[0-9]+|s[0-9]+|specials?)$"))return new String[0];
        String plain=series==null?"":series.trim();
        if(plain.isEmpty())return new String[0];
        String base=normalized(plain);
        /* The alias has to add something to the series name, otherwise it is the series itself. */
        if(base.length()>0&&bare.equals(base))return new String[0];
        /* Already a full title ("唐朝诡事录之长安"): use it as-is. */
        if(base.length()>0&&bare.startsWith(base)&&bare.length()>base.length())return new String[]{s};
        java.util.LinkedHashSet<String> out=new java.util.LinkedHashSet<>();
        if(s.startsWith("之"))out.add(plain+s);
        else out.add(plain+"之"+s);
        out.add(plain+" "+s);
        out.add(plain+s);
        return out.toArray(new String[0]);
    }
    /** Replays the episode remembered for this source/series/season/episode; false when there is none. */
    private boolean recalled() {
        String[] memo=DanmakuPrefs.memo(context,source,keyword,season,episodeNumber);
        if(memo==null)return false;
        long id;
        try {id=Long.parseLong(memo[0]);} catch(NumberFormatException invalid) {return false;}
        if(id<=0)return false;
        /* The remembered entry may belong to a mirror that has since dropped it; a failed load
           falls back to a fresh search instead of leaving the video without comments. */
        load(id,memo[1].isEmpty()?"已记住的弹幕":memo[1],false,true);
        return true;
    }
    private void refresh() {
        if(destroyed)return;
        boolean enabled=DanmakuPrefs.enabled(context);
        button.setVisibility(enabled?View.VISIBLE:View.GONE);
        view.setEnabled(enabled&&display);
        button.setAlpha(display?1f:.45f);
        String next=DanmakuSources.primary(context).url;int c=DanmakuPrefs.conversion(context);
        boolean changedSource=!source.equals(next)||identityChanged,changedConversion=conversion!=c;
        boolean newlyEnabled=enabled&&!wasEnabled;wasEnabled=enabled;identityChanged=false;
        source=next;conversion=c;
        if(!enabled) {
            cancel();view.clear();status="弹幕总开关已关闭";return;
        }
        if(changedSource||newlyEnabled) {
            cancel();selectedId=0;selectedLabel="";candidates=new ArrayList<>();view.clear();
            if(metadataReady&&!recalled())search(keyword,false);
        } else if(changedConversion&&selectedId>0)load(selectedId,selectedLabel,false);
        view.wake();
    }
    void foreground(boolean value) {foreground=value;view.foreground(value);if(value)refresh();}
    void wake() {view.wake();}
    void seek(long value) {view.seek(value);}
    void destroy() {
        destroyed=true;cancel();preferences.unregisterOnSharedPreferenceChangeListener(changed);
        worker.shutdownNow();ui.removeCallbacksAndMessages(null);view.release();
    }
    private void cancel() {++generation;if(job!=null)job.cancel(true);job=null;}
    private boolean valid(int token,String base) {
        return !destroyed&&token==generation&&DanmakuPrefs.enabled(context)&&source.equals(base);
    }
    private void show() {
        if(destroyed)return;
        final boolean enabled=DanmakuPrefs.enabled(context);
        String state=enabled?(selectedLabel.isEmpty()?status:selectedLabel+"\n"+status):"弹幕总开关已关闭";
        drawer.showDanmakuPanel(enabled,state,keyword,(button,on)->{
            DanmakuPrefs.setEnabled(context,on);
            refresh();
            if(on&&metadataReady&&selectedId==0)search(keyword,false);
        },query->search(query,true),which->{
            if(which>=PlayerDrawer.SOURCE_BASE) {
                /* Switching source re-runs the whole match on the new mirror, so the pinned source
                   survives for every later episode instead of only this one. */
                int index=which-PlayerDrawer.SOURCE_BASE;
                java.util.List<DanmakuSources.Source> all=DanmakuSources.list(context);
                if(index>=0&&index<all.size()) {
                    DanmakuSources.Source next=all.get(index);
                    String url=next.url==null?"":next.url.trim();
                    if(!url.isEmpty()&&!url.equals(source)) {
                        DanmakuSources.setActive(context,url);
                        selectedId=0;
                        selectedLabel="";
                        /* Rebind instead of clear(): candidates can point at the immutable list a
                           search result hands out, and clearing it throws UnsupportedOperationException
                           right in the middle of the tap handler -> instant crash. */
                        candidates=new ArrayList<>();
                        clientInvalid=true;
                        status="已切换到 "+((next.name==null||next.name.trim().isEmpty())
                                ?(next.host().isEmpty()?"该弹幕源":next.host()):next.name.trim());
                        /* refresh() already re-runs the match because the pinned source differs
                           from the previous one; searching again here fired two requests per tap. */
                        refresh();
                        show();
                        return;
                    }
                }
            }
            else if(which==0) {if(candidates.isEmpty())search(keyword,true);else choose();}
            else if(selectedId>0) {clientInvalid=true;load(selectedId,selectedLabel,true);}else search(keyword,true);
        },sourceLabels(),selectedIndex());
    }
    /** Labels for the danmaku sources configured in settings, one per entry. */
    private String[] sourceLabels() {
        java.util.List<DanmakuSources.Source> all=DanmakuSources.list(context);
        String[] out=new String[all.size()];
        for(int i=0;i<out.length;i++) {
            DanmakuSources.Source s=all.get(i);
            String name=s.name==null?"":s.name.trim();
            String host=s.host();
            out[i]=name.isEmpty()?(host.isEmpty()?"未命名弹幕源":host):(host.isEmpty()?name:name+" · "+host);
            if(out[i].length()>44)out[i]=out[i].substring(0,44)+"…";
        }
        return out;
    }
    /** Index of the source the controller is currently using, or 0 when nothing is pinned. */
    private int selectedIndex() {
        int i=DanmakuSources.indexOf(context,source);
        return i<0?0:i;
    }
    private void search(String query,boolean interactive) {
        if(destroyed||!DanmakuPrefs.enabled(context))return;
        query=query==null?"":query.trim();
        if(query.isEmpty()) {status="没有剧名，请手动搜索";if(interactive)show();return;}
        keyword=query;cancel();final int token=generation;final String base=source,text=query;
        /* Never let the server pre-filter by episode: it numbers episodes per release, so asking for
           "12" of a show whose third season continues from 125 returns season one's 12th comment set
           and the real episode is never reachable. The full list is grouped locally instead. */
        final String wanted="";
        status=interactive?"正在查找弹幕剧集…":"正在匹配第"+(season>1?season+"季第":"")+episodeNumber+"集弹幕…";
        if(interactive)drawer.showMessage("弹幕",status);
        job=worker.submit(()->{
            try {
                DanmakuApi.SearchResult result=client(base).searchDetailed(text,wanted);
                List<DanmakuApi.Episode> found=result.episodes;
                boolean more=result.hasMore;
                /* Mirrors match whole titles, so a season renamed to its arc ("唐朝诡事录之长安")
                   is invisible under the series name. Try each alias form, then merge. */
                String[] arcs=aliasTerms(text,seasonAlias);
                if(arcs.length>0) {
                    boolean need=found.isEmpty()
                            ||automatic(found,text,episodeNumber,season,seasonAlias)==null;
                    for(int a=0;need&&a<arcs.length;a++) {
                        final String term=arcs[a];
                        if(seriesKey(term).equals(seriesKey(text)))continue;
                        try {
                            DanmakuApi.SearchResult extra=client(base).searchDetailed(term,wanted);
                            if(extra!=null&&extra.episodes!=null&&!extra.episodes.isEmpty()) {
                                List<DanmakuApi.Episode> merged=new ArrayList<>(found);
                                java.util.Set<Long> seen=new java.util.HashSet<>();
                                for(DanmakuApi.Episode e:merged)seen.add(e.id);
                                for(DanmakuApi.Episode e:extra.episodes)
                                    if(seen.add(e.id))merged.add(e);
                                /* Only adopt the arc results once they actually contain this episode,
                                   otherwise a wrong pairing could outrank the real series. */
                                if(automatic(merged,text,episodeNumber,season,seasonAlias)!=null) {
                                    found=merged;
                                    more=more||extra.hasMore;
                                    break;
                                }
                            }
                        } catch(Exception ignored) {}
                    }
                }
                final List<DanmakuApi.Episode> list=found;final boolean truncated=more;
                ui.post(()->{
                    if(!valid(token,base))return;
                    truncatedResults=truncated;
                    candidates=new ArrayList<>(list);
                    if(interactive) {
                        status=list.isEmpty()?"未找到对应剧集，可换剧名搜索":"找到 "+list.size()+" 个剧集，选择后加载";
                        if(list.isEmpty())show();else choose();
                        return;
                    }
                    /* Auto path: play the best hit straight away; when nothing matches, stay silent
                       instead of opening a picker over the video. The user can still pick manually. */
                    DanmakuApi.Episode unique=automatic(list,text,episodeNumber,season,seasonAlias);
                    if(unique!=null) {
                        load(unique.id,label(unique),false);
                    } else {
                        status=list.isEmpty()?"未找到对应剧集弹幕"
                                :"第"+(season>1?season+"季第":"")+episodeNumber+"集无匹配弹幕，可在弹幕面板自选";
                    }
                });
            } catch(Exception e) {ui.post(()->{if(valid(token,base)){status=error(e);if(interactive)show();}});}
        });
    }
    private void choose() {
        if(candidates.isEmpty()){show();return;}
        final List<DanmakuApi.Episode> snapshot=new ArrayList<>(candidates);
        String[] labels=new String[snapshot.size()];int selected=-1;
        for(int i=0;i<labels.length;i++) {labels[i]=label(snapshot.get(i));if(snapshot.get(i).id==selectedId)selected=i;}
        drawer.showChoice("选择弹幕剧集",PlayerDrawer.choices(labels,selected),which->{
            if(which<0||which>=snapshot.size())return;
            DanmakuApi.Episode e=snapshot.get(which);load(e.id,label(e),true);
        });
    }
    private void load(long id,String label,boolean interactive) {load(id,label,interactive,false);}
    /** fallback=true means this came from the remembered table, so a failure re-searches by title. */
    private void load(long id,String label,boolean interactive,boolean fallback) {
        if(destroyed||!DanmakuPrefs.enabled(context))return;
        cancel();final int token=generation;final String base=source;final int convert=conversion;
        selectedId=id;selectedLabel=label;status="正在加载弹幕…";view.clear();
        if(interactive)drawer.showMessage("弹幕",label+"\n"+status);
        job=worker.submit(()->{
            try {
                List<DanmakuApi.Comment> comments=client(base).comments(id,convert);
                ui.post(()->{
                    if(!valid(token,base))return;
                    view.setComments(comments);status=comments.isEmpty()?"此集暂时没有弹幕":"已加载 "+comments.size()+" 条弹幕";
                    if(comments.isEmpty()&&fallback)forget();
                    if(interactive)show();
                });
                if(!comments.isEmpty())remember(id,label);
            } catch(Exception e) {
                ui.post(()->{
                    if(valid(token,base)) {
                        if(fallback) {forget();selectedId=0;selectedLabel="";search(keyword,false);return;}
                        status=error(e);if(interactive)show();
                    }
                });
            }
        });
    }
    /** Stores the episode currently loaded so the next play of the same one skips the search. */
    private void remember(long id,String label) {
        if(!DanmakuPrefs.remember(context)||keyword.isEmpty()||episodeNumber<=0)return;
        DanmakuPrefs.setMemo(context,source,keyword,season,episodeNumber,id,label);
    }
    /** Drops the stale entry for this episode after the mirror stopped serving it. */
    private void forget() {
        if(!DanmakuPrefs.remember(context)||keyword.isEmpty()||episodeNumber<=0)return;
        DanmakuPrefs.dropMemo(context,source,keyword,season,episodeNumber);
    }
    private DanmakuApi client(String base) throws Exception {
        if(apiClient==null||!base.equals(clientSource)||clientInvalid) {
            apiClient=new DanmakuApi(base);clientSource=base;clientInvalid=false;
            DanmakuSources.Source src=null;
            for(DanmakuSources.Source c:DanmakuSources.list(context))if(base.equals(c.url)){src=c;break;}
            String id=src==null?preferences.getString("app_id",""):src.appId;
            String secret=src==null?preferences.getString("app_secret",""):src.appSecret;
            if(id!=null&&!id.isEmpty()&&secret!=null&&!secret.isEmpty())apiClient.withCredentials(id,secret);
        }
        return apiClient;
    }
    private static String label(DanmakuApi.Episode e) {return e.animeTitle+"\n"+e.episodeTitle;}
    private static String normalized(String s) {return s==null?"":s.toLowerCase(java.util.Locale.ROOT).replaceAll("[\\s\\p{Punct}·：，。]","");}
    /** Strips the year tag and the "from <site>" tail so series names line up. */
    static String seriesKey(String value) {
        if(value==null)return "";
        String s=value;
        int bracket=s.indexOf('【');
        if(bracket>0)s=s.substring(0,bracket);
        s=s.replaceAll("\\([0-9]{4}\\)","").replaceAll("（[0-9]{4}）","");
        String lower=s.toLowerCase(java.util.Locale.ROOT);
        int from=lower.lastIndexOf("from ");
        if(from>0)s=s.substring(0,from);
        return normalized(s);
    }
    /** Chinese/Arabic season marker; returns 0 when the title carries none. */
    private static int seasonOf(String value) {
        String key = normalized(value);
        if (key.isEmpty()) return 0;
        java.util.regex.Matcher a = java.util.regex.Pattern
                .compile("第([0-9]{1,2}|[一二三四五六七八九十]{1,3})季").matcher(key);
        if (a.find()) return number(a.group(1));
        java.util.regex.Matcher b = java.util.regex.Pattern
                .compile("season([0-9]{1,2})").matcher(key);
        if (b.find()) return Integer.parseInt(b.group(1));
        return 0;
    }
    /** Arabic or CJK numeral, 1..99; 0 when unparseable. */
    static int number(String raw) {
        if (raw == null || raw.isEmpty()) return 0;
        if (raw.matches("[0-9]{1,3}")) return Integer.parseInt(raw);
        String digits = "零一二三四五六七八九";
        if (raw.equals("十")) return 10;
        int ten = raw.indexOf('十');
        if (ten >= 0) {
            int high = ten == 0 ? 1 : digits.indexOf(raw.charAt(0));
            int low = ten == raw.length() - 1 ? 0 : digits.indexOf(raw.charAt(ten + 1));
            if (high > 0 && low >= 0) return high * 10 + low;
            return 0;
        }
        int value = digits.indexOf(raw.charAt(0));
        return value > 0 ? value : 0;
    }
    /**
     * Picks the episode that belongs to the series being played.
     * Scores series similarity first, then the episode number, and only falls back to a best guess.
     */
    static DanmakuApi.Episode automatic(List<DanmakuApi.Episode> values,String title,int number,int season) {
        return automatic(values,title,number,season,"");
    }
    /** {@code alias} is Emby's SeasonName: mirrors often title an arc "唐朝诡事录之长安" instead of
        "第三季", so a release carrying the arc name is the real season N even without a marker. */
    static DanmakuApi.Episode automatic(List<DanmakuApi.Episode> values,String title,int number,int season,String alias) {
        if(values==null||values.isEmpty())return null;
        String want=seriesKey(title);
        if(want.isEmpty())return null;
        final String arcKey=seriesKey(alias==null?"":alias);
        /* Group by release, because one series is usually split into 正片/第二季/外传 groups. */
        java.util.LinkedHashMap<String,List<DanmakuApi.Episode>> groups=new java.util.LinkedHashMap<>();
        for(DanmakuApi.Episode e:values) {
            if(e==null)continue;
            String key=e.animeTitle==null?"":e.animeTitle;
            List<DanmakuApi.Episode> bucket=groups.get(key);
            if(bucket==null){bucket=new ArrayList<>();groups.put(key,bucket);}
            bucket.add(e);
        }
        /* Rank every release that carries the series name, best first. */
        final java.util.HashMap<String,Integer> scores=new java.util.HashMap<>();
        for(String key:groups.keySet()) {
            String have=seriesKey(key);
            if(have.isEmpty())continue;
            int score;
            if(have.equals(want))score=100;
            else if(have.contains(want)||want.contains(have)) {
                /* Length ratio: 凡人修仙传 ⊂ 凡人修仙传 第四季 still scores well. */
                int shorter=Math.min(have.length(),want.length()),longer=Math.max(have.length(),want.length());
                score=(int)(20+60.0*shorter/longer);
            } else continue;
            int marked=seasonOf(key);
            /* The arc title itself is the season marker when the mirror renames the season:
               "唐朝诡事录之长安" is season 3 of 唐朝诡事录, not an unrelated series. */
            boolean arc=arcKey.length()>0&&have.contains(arcKey);
            if(marked==0&&arc)marked=season>1?season:1;
            /* A plain-name release cannot be confirmed as season N, so it is not a candidate. */
            if(season>1&&marked==0)continue;
            /* A release naming its season is more trustworthy than a plain-name one: without
               this weight "凡人修仙传" would beat "凡人修仙传 第三季" for season 3. */
            if(marked>0) {
                if(season>0)score+=marked==season?60:-80;
                else score-=10;
            }
            /* The arc name is stronger evidence than the bare series name, so it outranks it. */
            if(arc)score+=20;
            scores.put(key,score);
        }
        List<String> ranked=new ArrayList<>(scores.keySet());
        final java.util.HashMap<String,Integer> order=new java.util.HashMap<>();
        int sequence=0;
        for(String key:groups.keySet())order.put(key,sequence++);
        java.util.Collections.sort(ranked,new java.util.Comparator<String>(){
            @Override public int compare(String a,String b) {
                int x=scores.get(a)==null?0:scores.get(a),y=scores.get(b)==null?0:scores.get(b);
                if(x!=y)return y-x;
                /* Equal score: keep the server's own order instead of sorting names, so the first
                   mirror listed stays the one that gets picked. */
                int i=order.get(a)==null?0:order.get(a),j=order.get(b)==null?0:order.get(b);
                return i-j;
            }
        });
        /* Walk the ranking: a release can match the name yet run out of episodes, so try the
           next one instead of giving up (第四季 has 52 entries while the franchise counts 176). */
        for(String key:ranked) {
            int score=scores.get(key)==null?0:scores.get(key);
            if(score<55)break;
            DanmakuApi.Episode hit=pick(groups.get(key),number);
            if(hit!=null)return hit;
        }
        return null;
    }
    /** Episode inside one release, honouring per-season vs whole-franchise numbering. */
    private static DanmakuApi.Episode pick(List<DanmakuApi.Episode> values,int number) {
        if(values==null||values.isEmpty()||number<=0)return null;
        List<DanmakuApi.Episode> bucket=new ArrayList<>(values);
        final java.util.HashMap<Long,Integer> order=new java.util.HashMap<>();
        for(DanmakuApi.Episode e:bucket)
            order.put(e.id,e.episodeNumber>0?e.episodeNumber:DanmakuApi.episodeNumber(e.episodeTitle));
        /* Unparsed entries (0) go last, otherwise they poison the "first number" probe. */
        java.util.Collections.sort(bucket,new java.util.Comparator<DanmakuApi.Episode>(){
            private int rank(DanmakuApi.Episode e) {
                Integer value=order.get(e.id);
                return value==null||value<=0?Integer.MAX_VALUE:value;
            }
            @Override public int compare(DanmakuApi.Episode a,DanmakuApi.Episode b) {
                int x=rank(a),y=rank(b);
                return x==y?0:x-y;
            }
        });
        /* An exact number wins. Several entries may claim it (one per stream source); take the
           first in the server's own order instead of making the user choose. */
        for(DanmakuApi.Episode e:bucket) {
            Integer value=order.get(e.id);
            if(value!=null&&value==number)return e;
        }
        /* Whole-franchise numbering (第三季 starts at 77) is positional; per-season numbering
           restarts at 1, where a miss means the episode simply is not there. */
        int first=0;
        for(DanmakuApi.Episode e:bucket) {
            Integer value=order.get(e.id);
            if(value!=null&&value>0){first=value;break;}
        }
        if(first<=1)return null;
        return number<=bucket.size()?bucket.get(number-1):null;
    }
    private static String error(Exception e) {
        if(e instanceof DanmakuApi.IdentityRequiredException)
            return "弹幕源暂时不可用，请稍后重试或更换弹幕源。";
        String message=e.getMessage();
        if(message==null||message.isEmpty())return "弹幕源请求失败，请重试或更换弹幕源";
        if(message.contains("http://")||message.contains("https://"))return "弹幕源请求失败，请检查自定义 API 和服务状态";
        String safe=hint(message);
        if(safe==null)return "弹幕源请求失败，请稍后重试或更换弹幕源";
        return "弹幕加载失败："+safe;
    }
    /** Player surface never advertises the upstream identity/credential requirements. */
    private static String hint(String message) {
        String lower=message.toLowerCase(java.util.Locale.ROOT);
        if(lower.contains("appid")||lower.contains("appsecret")||lower.contains("app id")
                ||lower.contains("identity")||lower.contains("signature")||lower.contains("authentic"))
            return null;
        return message.substring(0,Math.min(180,message.length()));
    }
}
