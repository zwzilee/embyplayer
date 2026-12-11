package com.yamada.embypocket;

import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.WeakHashMap;

/** One idempotent style pass for every native screen, including asynchronously built rows. */
public final class UiStyle {
    private UiStyle() {}

    private static final String PREFS = "lumen", DAY = "day";

    public static boolean isLumenDay(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(DAY, false);
    }

    /** Call on the UI thread: registered view trees are restyled immediately. */
    public static void setLumenDay(Context context, boolean day) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(DAY, day).apply();
        long before = Theme.revision();
        Theme.select(day);
        if (Theme.revision() != before) refreshAll();
    }
    private static final WeakHashMap<View, Record> RECORDS = new WeakHashMap<>();
    private static final WeakHashMap<TextView, Integer> LIVE_TEXT_SIZES = new WeakHashMap<>();
    private static final WeakHashMap<View, String> ROLES = new WeakHashMap<>();
    private static final WeakHashMap<View, Boolean> PROTECTED = new WeakHashMap<>();
    private static final WeakHashMap<View, String> ROOTS = new WeakHashMap<>();
    private static final WeakHashMap<Activity, Observer> OBSERVED = new WeakHashMap<>();
    private static long changes;
    private static final WeakHashMap<View, Material> MATERIAL_BUTTONS = new WeakHashMap<>();
    private static final class Material {
        float radius = -1f;
        long revision = -1;
    }
    static void materialButton(View view) {
        if(view==null)return;
        Material material=MATERIAL_BUTTONS.get(view);
        if(material==null) { material=new Material(); MATERIAL_BUTTONS.put(view,material); changes++; }
        updateMaterial(view,material);
    }
    private static void buttonMaterial(View view,float radius) {
        Material material=MATERIAL_BUTTONS.get(view);
        if(material==null) { material=new Material(); MATERIAL_BUTTONS.put(view,material); }
        boolean resized=material.radius!=radius;
        material.radius=radius;
        if(resized||!GlassButton.isGlass(view)) GlassButton.apply(view,radius);
        updateMaterial(view,material);
    }
    private static void updateMaterial(View view,Material material) {
        if(!GlassButton.isGlass(view)) {
            if(material.radius<0f) GlassButton.apply(view);
            else GlassButton.apply(view,material.radius);
        }
        long revision=Theme.revision();
        if(material.revision!=revision) {
            material.revision=revision;
            // The drawable checks Theme.revision() on draw; do not rejoin/recapture the scene.
            view.invalidate();
        }
    }
    private static boolean inside(View view,View root) {
        for(View node=view;node!=null;) {
            if(node==root)return true;
            android.view.ViewParent parent=node.getParent();
            node=parent instanceof View?(View)parent:null;
        }
        return false;
    }
    private static void refreshButtonMaterials(View root,String scope) {
        if("player".equals(scope))return;
        // Also includes explicitly opted-in buttons under protected subtrees.
        for(Map.Entry<View,Material> entry:MATERIAL_BUTTONS.entrySet()) {
            View view=entry.getKey();
            if(view!=null&&inside(view,root))updateMaterial(view,entry.getValue());
        }
    }
    private static final Map<String, Typeface> FONTS = new HashMap<>();

    /** 换了字体文件后必须清缓存，否则旧 Typeface 一直被复用。 */
    static void forgetFonts() { FONTS.clear(); }

    private static final class Record {
        final float fontSp, spacingExtra;
        final int textColor, gravity, colorSlot;
        final Typeface typeface;
        long revision = -1;
        String scope = "", role = "";
        TextState textState;
        int backgroundKind, backgroundColor, backgroundBorder, backgroundWidth;
        float backgroundRadius;
        java.lang.ref.WeakReference<Drawable> styledBackground;
        Record(View view) {
            if(view instanceof TextView) {
                TextView text=(TextView)view;
                float scaled=view.getResources().getDisplayMetrics().scaledDensity;
                fontSp=text.getTextSize()/Math.max(0.01f,scaled);
                textColor=text.getCurrentTextColor();
                typeface=text.getTypeface(); gravity=text.getGravity();
                spacingExtra=text.getLineSpacingExtra();
                colorSlot=slot(textColor);
            } else {
                fontSp=0; textColor=0; typeface=null; gravity=0;
                spacingExtra=0; colorSlot=0;
            }
        }
    }

    static void role(View view,String key) {
        if(view==null) return;
        // Explicit callers also use the same role to signal a changed navigation selection.
        if(key==null) ROLES.remove(view); else ROLES.put(view,key);
        Record record=RECORDS.get(view); if(record!=null) record.revision=-1;
        changes++;
    }
    static void protect(View subtree) {
        if(subtree!=null&&PROTECTED.put(subtree,Boolean.TRUE)==null) changes++;
    }
    static String roleOf(View view) { return ROLES.get(view); }
    static void followTextSize(TextView text) {
        if(text!=null) { LIVE_TEXT_SIZES.put(text,text.getText().length()); changes++; }
    }

    /** Weak, ordered child identities catch replacement/reparenting even at the same child count.
     * No hierarchy listener is installed: screens retain their existing listeners. */
    private static final class Children {
        final java.lang.ref.WeakReference<View>[] views;
        @SuppressWarnings("unchecked") Children(ViewGroup group) {
            views=new java.lang.ref.WeakReference[group.getChildCount()];
            for(int i=0;i<views.length;i++)views[i]=new java.lang.ref.WeakReference<>(group.getChildAt(i));
        }
        boolean matches(ViewGroup group) {
            if(views.length!=group.getChildCount())return false;
            for(int i=0;i<views.length;i++)if(views[i].get()!=group.getChildAt(i))return false;
            return true;
        }
    }
    private static final class TextState {
        final float size, letter, extra, multiplier;
        final Typeface face;
        final int color, hint, gravity, length;
        TextState(TextView text) {
            size=text.getTextSize(); letter=text.getLetterSpacing(); extra=text.getLineSpacingExtra();
            multiplier=text.getLineSpacingMultiplier(); face=text.getTypeface();
            color=text.getCurrentTextColor(); hint=text.getCurrentHintTextColor(); gravity=text.getGravity();
            int n=text.getText().length(); length=LIVE_TEXT_SIZES.containsKey(text)?n:Math.min(3,n);
        }
        boolean matches(TextView text,Record base) {
            if(!sameTypeface(face,text.getTypeface()))return false;
            // Player OSD geometry/colours are live and are not owned by UiStyle.
            if("player".equals(base.scope)&&!"player.subtitle".equals(base.role))return true;
            int n=text.getText().length(); n=LIVE_TEXT_SIZES.containsKey(text)?n:Math.min(3,n);
            return size==text.getTextSize()&&letter==text.getLetterSpacing()
                    &&extra==text.getLineSpacingExtra()&&multiplier==text.getLineSpacingMultiplier()
                    &&color==text.getCurrentTextColor()&&hint==text.getCurrentHintTextColor()
                    &&gravity==text.getGravity()&&length==n;
        }
    }
    private static final class Observer implements ViewTreeObserver.OnGlobalLayoutListener {
        final java.lang.ref.WeakReference<Activity> activity;
        final java.lang.ref.WeakReference<View> root;
        final String scope;
        final WeakHashMap<ViewGroup,Children> groups=new WeakHashMap<>();
        final WeakHashMap<TextView,Boolean> texts=new WeakHashMap<>();
        final WeakHashMap<View,Material> materials=new WeakHashMap<>();
        long revision=-1, generation=-1;
        Observer(Activity activity,View root,String scope) {
            this.activity=new java.lang.ref.WeakReference<>(activity);
            this.root=new java.lang.ref.WeakReference<>(root);
            this.scope=scope;
        }
        private void collect(View view) {
            if(PROTECTED.containsKey(view))return;
            if(view instanceof TextView)texts.put((TextView)view,Boolean.TRUE);
            if(view instanceof ViewGroup) {
                ViewGroup group=(ViewGroup)view;
                groups.put(group,new Children(group));
                for(int i=0;i<group.getChildCount();i++)collect(group.getChildAt(i));
            }
        }
        private void rebuild(View view) {
            applyTree(view,scope);
            groups.clear(); texts.clear(); materials.clear();
            collect(view);
            if(!"player".equals(scope))for(Map.Entry<View,Material> entry:MATERIAL_BUTTONS.entrySet()) {
                View button=entry.getKey();
                if(button!=null&&inside(button,view))materials.put(button,entry.getValue());
            }
            revision=Theme.revision(); generation=changes;
        }
        @Override public void onGlobalLayout() {
            Activity owner=activity.get(); View view=root.get();
            if(owner==null||view==null||owner.isFinishing())return;
            boolean dirty=revision!=Theme.revision()||generation!=changes;
            if(!dirty)for(Map.Entry<ViewGroup,Children> entry:groups.entrySet()) {
                ViewGroup group=entry.getKey();
                if(group!=null&&!entry.getValue().matches(group)) { dirty=true; break; }
            }
            if(dirty) { rebuild(view); return; }
            // Stable layout: no recursive style/material pass, no drawable allocation.
            // Only views whose externally changed text metrics/state affect styling are reapplied.
            for(TextView text:texts.keySet()) {
                Record base=RECORDS.get(text);
                if(base!=null&&base.textState!=null&&!base.textState.matches(text,base)) {
                    base.revision=-1;
                    applyOne(text,base.scope);
                }
            }
            for(Map.Entry<View,Material> entry:materials.entrySet()) {
                View button=entry.getKey();
                if(button!=null&&!GlassButton.isGlass(button))updateMaterial(button,entry.getValue());
            }
        }
    }
    static void observe(final Activity activity) {
        if(OBSERVED.containsKey(activity)) return;
        final View root=activity.findViewById(android.R.id.content);
        if(root==null) return;
        final String scope=activity instanceof PlayerActivity?"player":activity instanceof LibraryActivity?"library"
                :activity instanceof DetailActivity?"detail":"app";
        Observer observer=new Observer(activity,root,scope);
        OBSERVED.put(activity,observer);
        ROOTS.put(root,scope);
        root.getViewTreeObserver().addOnGlobalLayoutListener(observer);
        observer.rebuild(root);
    }
    static void forget(Activity activity) {
        Observer observer=OBSERVED.remove(activity);
        if(observer==null) return;
        View root=observer.root.get();
        if(root!=null) {
            if(root.getViewTreeObserver().isAlive()) root.getViewTreeObserver().removeOnGlobalLayoutListener(observer);
            ROOTS.remove(root);
        }
    }
    static void refreshAll() {
        for(Map.Entry<View,String> entry:new ArrayList<>(ROOTS.entrySet())) {
            View root=entry.getKey(); if(root!=null) applyTree(root,entry.getValue());
        }
    }
    static void applyTree(View root,String scope) {
        if(root==null) return;
        scope=scope==null?"app":scope;
        apply(root,scope);
        refreshButtonMaterials(root,scope);
    }
    private static void apply(View view,String scope) {
        if(PROTECTED.containsKey(view)) return;
        scope=applyOne(view,scope);
        if(view instanceof ViewGroup) {
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++) apply(group.getChildAt(i),scope);
        }
    }
    private static String applyOne(View view,String scope) {
        if(PROTECTED.containsKey(view)) return scope;
        Record base=RECORDS.get(view);
        if(base==null) { base=new Record(view); RECORDS.put(view,base); }
        String role=ROLES.get(view);
        if(role==null) role=infer(view,base);
        if(role.equals("home")||role.equals("library")||role.equals("detail")||role.equals("servers")||role.equals("player")) scope=role;
        long revision=Theme.revision();
        if(view instanceof TextView && base.textState!=null&&!base.textState.matches((TextView)view,base)) base.revision=-1;
        if(view instanceof TextView && LIVE_TEXT_SIZES.containsKey((TextView)view)) {
            TextView live=(TextView)view;
            int length=live.getText().length();
            if(LIVE_TEXT_SIZES.get(live)!=length) {
                LIVE_TEXT_SIZES.put(live,length); base.revision=-1;
            }
        }
        if(base.revision!=revision||!base.scope.equals(scope)||!base.role.equals(role)) {
            Theme theme=Theme.get();
            style(view,base,theme,scope,role);
            base.revision=revision; base.scope=scope; base.role=role;
            if(view instanceof TextView)base.textState=new TextState((TextView)view);
        }
        return scope;
    }
    private static String infer(View view,Record base) {
        if(view instanceof EditText) return "input";
        if(view instanceof SeekBar) return "slider";
        if(view instanceof CompoundButton) return "switch";
        if(view instanceof TextView) {
            if(view.isClickable()) return "button.secondary";
            if(base.fontSp>=18f||(base.fontSp>=15f&&base.typeface!=null&&base.typeface.isBold())) return "title";
            if(base.fontSp<=12.5f) return "caption";
            return "body";
        }
        return "";
    }

    static boolean navItemVisible(String role) { return true; }

    private static void style(View view,Record base,Theme theme,String scope,String role) {
        StyleTokens s=theme.style;
        String category=role;
        if(role.startsWith("home.")||role.startsWith("library.")||role.startsWith("detail.")||role.startsWith("servers.")
                ||role.startsWith("player.")&&!role.equals("player.subtitle")&&!role.equals("player.chrome")&&!role.equals("player.glyph"))
            category=role.substring(role.indexOf('.')+1);
        boolean button=category.startsWith("button");
        boolean input=view instanceof EditText||category.equals("input");
        boolean title=category.equals("title")||category.equals("heroTitle")||category.equals("sectionTitle");
        boolean caption=category.equals("caption")||category.equals("heroMeta")||category.equals("heroRating")
                ||category.equals("libraryCount")||category.equals("deckCounter")||category.equals("posterYear")||category.equals("serverLabel");
        boolean structural=category.startsWith("hero")||category.equals("libraryName")||category.equals("sectionTitle")
                ||category.equals("libraryCount")||category.equals("deckCounter")||category.equals("serverLabel");
        boolean nav=category.equals("nav.label")||role.equals("nav.label");
        boolean subtitle=role.equals("player.subtitle");
        boolean glyphRole=category.equals("glyph")||role.equals("player.glyph");
        boolean card=category.equals("card")||category.equals("poster")||category.equals("sheet")||category.equals("libraryCard");
        float density=view.getResources().getDisplayMetrics().density;
        // Video OSD owns its transparent materials and screenshot-relative geometry.
        // The global theme must not turn its bars into bgElev sheets or tint the
        // timeline orange. Allow font-family/weight only; subtitle settings stay live.
        if (scope.equals("player") && !subtitle) {
            if(view instanceof TextView) {
                TextView text=(TextView)view;
                boolean fixed=glyphRole||role.equals("player.time");
                if(s.playerCustomFont&&!fixed) {
                    font(text,typeface(view.getContext(),title));
                } else font(text,base.typeface);
            }
            haptic(view,s.haptic);
            return;
        }
        if(view instanceof TextView) {
            TextView text=(TextView)view;
            boolean glyph=glyphRole||(base.fontSp>=24f&&text.getText().length()<=2&&!title&&!subtitle);
            boolean playerOriginal=scope.equals("player")&&!s.playerCustomFont;
            float font=subtitle?s.subtitleSize:base.fontSp;
            if(!playerOriginal&&!glyph) {
                if(subtitle) font=s.subtitleSize;
                else if(nav) font=s.navTextSize;
                else if(title) font=s.titleSize*Math.max(0.70f,Math.min(1.20f,base.fontSp/24f));
                else if(caption) font=s.captionSize*Math.max(0.85f,Math.min(1.18f,base.fontSp/11f));
                else font=s.bodySize*Math.max(0.85f,Math.min(1.15f,base.fontSp/14f));
                font*=bounded(s.fontScale,0.7f,1.8f);
            }
            text.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP,font);
            if(!playerOriginal&&!glyph||subtitle) {
                int weight=subtitle?Math.round(s.subtitleWeight):title?s.titleWeight:
                        category.equals("libraryName")||category.equals("heroRating")?Math.max(s.fontWeight,600):s.fontWeight;
                String fontFile = s.fontFile;
                if (fontFile == null || fontFile.isEmpty()) {
                    String custom = FontStore.path(view.getContext());
                    if (!custom.isEmpty()) fontFile = custom;
                }
                font(text,resolveTypeface(view.getContext(),s.fontFamily,fontFile,weight,s.italic));
            } else font(text,base.typeface);
            text.setLetterSpacing(s.letterSpacing);
            text.setLineSpacing(base.spacingExtra,s.lineHeight);
            int textColor=base.colorSlot==1?theme.text:base.colorSlot==2?theme.textDim
                    :base.colorSlot==3?theme.textMute:base.colorSlot==4?theme.accentText:base.textColor;
            if(title) textColor=theme.text;
            else if(caption&&!glyph) textColor=base.colorSlot==3?theme.textMute:theme.textDim;
            if(nav) {
                boolean selected=view.getParent() instanceof View && ((View)view.getParent()).isSelected();
                textColor=selected?theme.accentText:theme.textDim;
            }
            if(subtitle) textColor=s.subtitleText;
            text.setTextColor(textColor);
            if(input) text.setHintTextColor(theme.textMute);
            if(!button&&!nav&&!glyph&&!subtitle&&!structural) {
                int horizontal="center".equals(s.textAlignment)?Gravity.CENTER_HORIZONTAL
                        :"end".equals(s.textAlignment)?Gravity.END:Gravity.START;
                text.setGravity((base.gravity&Gravity.VERTICAL_GRAVITY_MASK)|horizontal);
            } else text.setGravity(base.gravity);
        }
        if(button) {
            buttonMaterial(view,s.buttonRadius);
            view.setMinimumHeight(Math.round(s.buttonHeight*s.controlScale*density));
            view.setPadding(Math.round(16f*s.controlScale*density),Math.round(8f*s.controlScale*density),
                    Math.round(16f*s.controlScale*density),Math.round(8f*s.controlScale*density));
            if(view instanceof TextView) {
                int foreground=base.colorSlot==4?theme.accentText:theme.text;
                ((TextView)view).setTextColor(foreground);
            }
        } else if(input) {
            int color=s.inputColor!=0?s.inputColor:theme.bgElev;
            roundBackground(view,base,color,s.inputRadius*density,Math.round(density),theme.line);
            view.setMinimumHeight(Math.round(s.inputHeight*s.controlScale*density));
            view.setPadding(Math.round(14f*density),Math.round(9f*density),Math.round(14f*density),Math.round(9f*density));
        } else if(card) {
            float radius=s.cardRadius*density;
            int color=category.equals("sheet")?theme.bgElev:theme.card;
            // Opacity belongs to the full card, not only to its covered background.
            view.setAlpha(bounded(s.cardOpacity,0.2f,1));
            float border=s.cardBorder;
            if(s.cardStyle.equals("outline")) border=Math.max(1f,border);
            roundBackground(view,base,color,radius,Math.round(border*density),theme.line);
            view.setClipToOutline(true);
            float elevation=s.cardElevation;
            if(s.cardStyle.equals("raised")) elevation=Math.max(4f,elevation);
            elevation(view,elevation*density);
        } else if(subtitle) solidBackground(view,base,s.subtitleBackground);
        if(view instanceof SeekBar) {
            SeekBar seek=(SeekBar)view;
            int thickness=Math.max(1,Math.round(s.sliderThickness*density));
            GradientDrawable track=Ui.round(theme.line,thickness/2f);
            track.setSize(1,thickness);
            GradientDrawable fill=Ui.round(theme.accent,thickness/2f);
            fill.setSize(1,thickness);
            android.graphics.drawable.ClipDrawable clipped=new android.graphics.drawable.ClipDrawable(fill,Gravity.START,
                    android.graphics.drawable.ClipDrawable.HORIZONTAL);
            android.graphics.drawable.LayerDrawable layers=new android.graphics.drawable.LayerDrawable(new Drawable[]{track,clipped});
            layers.setId(0,android.R.id.background); layers.setId(1,android.R.id.progress);
            layers.setLayerHeight(0,thickness); layers.setLayerHeight(1,thickness);
            layers.setLayerGravity(0,Gravity.CENTER_VERTICAL); layers.setLayerGravity(1,Gravity.CENTER_VERTICAL);
            seek.setProgressDrawable(layers);
            seek.setThumbTintList(ColorStateList.valueOf(theme.accent));
            seek.setMinimumHeight(Math.round(Math.max(32f,s.sliderThickness+24f)*density));
        } else if(view instanceof Switch) {
            Switch sw=(Switch)view;
            int tw=Math.round(s.switchWidth*s.controlScale*density);
            int th=Math.round(s.switchHeight*s.controlScale*density);
            GradientDrawable track=Ui.round(theme.line,th/2f); track.setSize(tw,th);
            android.graphics.drawable.StateListDrawable stateTrack=new android.graphics.drawable.StateListDrawable();
            GradientDrawable checked=Ui.round(theme.accent,th/2f); checked.setSize(tw,th);
            stateTrack.addState(new int[]{android.R.attr.state_checked},checked);
            stateTrack.addState(new int[]{},track);
            GradientDrawable thumb=Ui.round(colorContrast(theme.accent),th/2f);
            thumb.setSize(Math.max(1,th-6),Math.max(1,th-6));
            sw.setTrackDrawable(stateTrack); sw.setThumbDrawable(thumb);
            sw.setSplitTrack(false);
            sw.setSwitchMinWidth(tw);
            sw.setMinimumHeight(Math.round(Math.max(44f,s.switchHeight*s.controlScale)*density));
        } else if(view instanceof CompoundButton) {
            ((CompoundButton)view).setButtonTintList(ColorStateList.valueOf(theme.accent));
        } else if(view instanceof ProgressBar) {
            ((ProgressBar)view).setProgressTintList(ColorStateList.valueOf(theme.accent));
        }
        if(subtitle&&view.getLayoutParams() instanceof android.widget.FrameLayout.LayoutParams) {
            android.widget.FrameLayout.LayoutParams layout=(android.widget.FrameLayout.LayoutParams)view.getLayoutParams();
            int bottom=Math.round(s.subtitleBottom*density);
            if(layout.bottomMargin!=bottom) { layout.bottomMargin=bottom; view.setLayoutParams(layout); }
        }
        if(view instanceof WatchPage)view.setBackgroundColor(Ui.pageSurface());
        else if(role.equals("watch.list"))view.setBackgroundColor(Color.TRANSPARENT);
        haptic(view,s.haptic);
    }

    private static boolean sameTypeface(Typeface a,Typeface b) {
        return a==b||a!=null&&a.equals(b);
    }
    private static void font(TextView text,Typeface face) {
        if(!sameTypeface(text.getTypeface(),face))text.setTypeface(face);
    }
    private static void elevation(View view,float value) {
        if(view.getElevation()!=value)view.setElevation(value);
    }
    private static void haptic(View view,boolean value) {
        if(view.isHapticFeedbackEnabled()!=value)view.setHapticFeedbackEnabled(value);
    }
    private static boolean backgroundMatches(View view,Record base,int kind,int color,float radius,int width,int border) {
        return base.backgroundKind==kind&&base.backgroundColor==color&&base.backgroundRadius==radius
                &&base.backgroundWidth==width&&base.backgroundBorder==border&&base.styledBackground!=null
                &&base.styledBackground.get()==view.getBackground();
    }
    private static void backgroundStamp(View view,Record base,int kind,int color,float radius,int width,int border) {
        base.backgroundKind=kind; base.backgroundColor=color; base.backgroundRadius=radius;
        base.backgroundWidth=width; base.backgroundBorder=border;
        base.styledBackground=new java.lang.ref.WeakReference<>(view.getBackground());
    }
    private static void roundBackground(View view,Record base,int color,float radius,int width,int border) {
        if(backgroundMatches(view,base,1,color,radius,width,border))return;
        view.setBackground(Ui.roundStroke(color,radius,width,border));
        backgroundStamp(view,base,1,color,radius,width,border);
    }
    private static void solidBackground(View view,Record base,int color) {
        if(backgroundMatches(view,base,2,color,0f,0,0))return;
        view.setBackgroundColor(color); backgroundStamp(view,base,2,color,0f,0,0);
    }

    static Typeface typeface(Context context,boolean title) {
        StyleTokens s=Theme.get().style;
        String file = s.fontFile;
        if (file == null || file.isEmpty()) {
            // 用户导入的字体统一替换正文字体（标题也用同一份，只多套一层加粗）
            String custom = FontStore.path(context == null ? PocketApp.ctx() : context);
            if (!custom.isEmpty()) file = custom;
        }
        return resolveTypeface(context,s.fontFamily,file,title?s.titleWeight:s.fontWeight,s.italic);
    }
    static Typeface resolveTypeface(Context context,String family,String file,int weight,boolean italic) {
        if(family==null||family.isEmpty()) family="sans-serif";
        if(file==null) file="";
        weight=Math.max(100,Math.min(900,weight));
        String key=family+"|"+file+"|"+weight+"|"+italic;
        Typeface found=FONTS.get(key);
        if(found!=null) return found;
        Typeface base;
        try {
            base=!file.isEmpty()&&new File(file).isFile()?Typeface.createFromFile(file):Typeface.create(family,Typeface.NORMAL);
        } catch(RuntimeException ex) { base=Typeface.create(family,Typeface.NORMAL); }
        Typeface result=Build.VERSION.SDK_INT>=28?Typeface.create(base,weight,italic)
                :Typeface.create(base,(weight>=600?Typeface.BOLD:Typeface.NORMAL)|(italic?Typeface.ITALIC:0));
        if(FONTS.size()>48) FONTS.clear();
        FONTS.put(key,result); return result;
    }
    static Drawable icon(Context context,String key,Drawable fallback) { return fallback; }
    static int colorContrast(int color) {
        double r=linear(Color.red(color)/255.0), g=linear(Color.green(color)/255.0), b=linear(Color.blue(color)/255.0);
        return r*0.2126+g*0.7152+b*0.0722>0.40?0xFF10131A:0xFFFFFFFF;
    }
    private static double linear(double x) { return x<=0.04045?x/12.92:Math.pow((x+0.055)/1.055,2.4); }
    static int navBottomSpace(Context context) {
        StyleTokens s=Theme.get().style;
        return Ui.dp(context,s.navHeight+("floating".equals(s.navStyle)?s.navBottom:0f)+18f);
    }
    private static float bounded(float value,float min,float max) {
        if(Float.isNaN(value)||Float.isInfinite(value)) return min;
        return Math.max(min,Math.min(max,value));
    }
    private static int slot(int color) {
        if(color==Ui.TEXT||color==0xFFF2F4F7||color==0xFFEEF2FB) return 1;
        if(color==Ui.TEXT_DIM||color==0xFF9BA3AE) return 2;
        if(color==Ui.TEXT_MUTE||color==0xFF6B737E) return 3;
        if(color==Ui.ACCENT||color==Theme.get().accentText||color==0xFFE8B04B) return 4;
        return 0;
    }

}
