package com.yamada.embypocket;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Media-time lane scheduler: pure Java, shared by Exo and mpv. */
final class DanmakuTimeline {
    static final long ROLL_MS=6500, FIXED_MS=4000;
    static final class Entry {
        final long timeMs; final int mode,color; final String text; final float width;
        Entry(long timeMs,int mode,int color,String text,float width) {
            this.timeMs=Math.max(0,timeMs);this.mode=mode;this.color=color;
            this.text=text;this.width=Math.max(1,width);
        }
    }
    static final class Active {
        final Entry entry; final int lane; final long duration;
        Active(Entry entry,int lane,long roll) {this.entry=entry;this.lane=lane;duration=entry.mode==1?roll:FIXED_MS;}
        float x(long time,float screenWidth) {
            if(entry.mode!=1)return (screenWidth-entry.width)/2f;
            return screenWidth-(screenWidth+entry.width)*(time-entry.timeMs)/(float)duration;
        }
    }
    private List<Entry> entries=Collections.emptyList();
    private final List<Active> active=new ArrayList<>();
    private long last=-1; private int cursor, lanes=1; private float screenWidth=1,gap=14;
    /** Crossing time of one roll lane at 100% speed; scaled by the user's speed preference. */
    private long roll=ROLL_MS;
    void setRoll(long millis) {
        long next=Math.max(1500,Math.min(ROLL_MS*2,millis));
        if(next==roll)return;
        roll=next;reset();
    }
    long roll() {return roll;}
    void setEntries(List<Entry> values) {
        entries=new ArrayList<>(values);entries.sort((a,b)->Long.compare(a.timeMs,b.timeMs));reset();
    }
    void geometry(float width,int laneCount,float gap) {
        if(screenWidth!=width||lanes!=laneCount) {
            screenWidth=Math.max(1,width);lanes=Math.max(1,laneCount);reset();
        }
        this.gap=Math.max(1,gap);
    }
    void reset() {last=-1;cursor=0;active.clear();}
    List<Active> frame(long time) {
        time=Math.max(0,time);
        if(last<0||time<last||time-last>1500) rebuild(time);
        else advance(time);
        last=time;return active;
    }
    private int lowerBound(long time) {
        int lo=0,hi=entries.size();
        while(lo<hi) {int mid=(lo+hi)>>>1;if(entries.get(mid).timeMs<time)lo=mid+1;else hi=mid;}
        return lo;
    }
    private void rebuild(long time) {
        // Replay admission decisions, including entries already expired at the target time.
        // Skipping them would revive comments originally rejected by occupied fixed lanes.
        active.clear();cursor=0;
        advance(time);
    }
    private void advance(long time) {
        while(cursor<entries.size()&&entries.get(cursor).timeMs<=time) {
            Entry e=entries.get(cursor++);
            expire(e.timeMs);
            if(e.mode!=1&&e.mode!=4&&e.mode!=5)continue;
            for(int lane=0;lane<lanes;lane++) {
                if(free(e,lane)) {active.add(new Active(e,lane,roll));break;}
            }
        }
        expire(time);
    }
    private void expire(long time) {
        for(int i=active.size()-1;i>=0;i--) {
            Active a=active.get(i);if(time>=a.entry.timeMs+a.duration)active.remove(i);
        }
    }
    private boolean free(Entry e,int lane) {
        for(Active a:active) {
            if(a.lane!=lane||a.entry.mode!=e.mode)continue;
            if(e.mode!=1)return false;
            float right=a.x(e.timeMs,screenWidth)+a.entry.width;
            float distance=screenWidth-right-gap;
            if(distance<0)return false;
            float newSpeed=(screenWidth+e.width)/(float)roll;
            float oldSpeed=(screenWidth+a.entry.width)/(float)roll;
            long remaining=a.entry.timeMs+a.duration-e.timeMs;
            if(newSpeed>oldSpeed&&distance<(newSpeed-oldSpeed)*remaining)return false;
        }
        return true;
    }
    int size() {return entries.size();}
}
