package com.yamada.embypocket;

/** Geometry for a horizontal deck: the front card leaves, the next one rises smoothly. */
final class CardDeckGeometry {
    private CardDeckGeometry() {}
    static final class Pose {
        final float x,y,scale,angle,alpha,depth;
        Pose(float x,float y,float scale,float angle,float alpha,float depth) {
            this.x=x;this.y=y;this.scale=scale;this.angle=angle;this.alpha=alpha;this.depth=depth;
        }
    }
    static Pose pose(float slot,float width,float step,float lift,float turn) {
        if(slot<0f) {
            float outgoing=Math.min(1.3f,-slot);
            return new Pose(-outgoing*(width+step),-lift*.45f*outgoing,
                    1f-outgoing*.035f,-turn*outgoing,Math.max(0f,1f-outgoing*.35f),4f+outgoing);
        }
        float depth=Math.min(4f,slot),scale=Math.max(.78f,1f-depth*.055f);
        return new Pose(step*depth+width*(1f-scale),lift*depth,scale,turn*.18f*depth,
                Math.max(0f,1f-Math.max(0f,slot-2f)*.36f),4f-depth);
    }
    static float clampPosition(float position,int count) {
        if(count<=1)return 0f;
        if(position<0f)return position*.25f;
        float last=count-1;
        if(position>last)return last+(position-last)*.25f;
        return position;
    }
}
