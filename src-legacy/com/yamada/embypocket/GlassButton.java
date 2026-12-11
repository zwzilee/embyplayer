package com.yamada.embypocket;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.ViewOutlineProvider;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.widget.Button;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * Background-only version of the bottom bar material. All entry points are UI-thread APIs.
 * Bind a wallpaper/safe sibling, never a content root containing glass buttons.
 * One bounded scene draw is shared by the activity's buttons; button draws only crop it.
 * No touch/listener replacement, reflection, animation loop, or label styling.
 */
public final class GlassButton extends Drawable implements View.OnAttachStateChangeListener,
        View.OnLayoutChangeListener {
    private static final float SAMPLE = 0.65f;
    private static final int SCENE_EDGE = 1024, SCENE_PIXELS = 524288;
    private static final int BUTTON_EDGE = 1024, BUTTON_PIXELS = 262144;
    private static final WeakHashMap<Activity, Scene> SCENES = new WeakHashMap<>();
    private static final WeakHashMap<View, WeakReference<GlassButton>> OWNERS = new WeakHashMap<>();
    // Nested/off-screen draws must never request another scene draw.
    private static int captureDepth;

    private final WeakReference<View> owner;
    private final float density;
    private final RectF shape = new RectF();
    private final RectF imageBounds = new RectF();
    private final Path clip = new Path();
    private final Paint solid = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint composite = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int[] location = new int[2];
    private final int[] screenLocation = new int[2];
    private Scene binding;
    private Glass.Painter painter;
    private boolean gpu, gpuFailed, snapshotDirty = true;
    /** Frost material for this button; kept here so a renderer rebuild re-asserts it. */
    private boolean frost;
    private Bitmap snapshot;
    private float scaleX, scaleY, padding, radiusDp;
    private float hotspotX = -1f, hotspotY = -1f, pressure;
    private int alpha = 255;
    private ColorFilter colorFilter;
    private long revision = Long.MIN_VALUE, sceneVersion = Long.MIN_VALUE;
    private int oldX = Integer.MIN_VALUE, oldY, oldScreenX, oldScreenY;
    private int oldWidth, oldHeight;

    private GlassButton(View view, float radius) {
        owner = new WeakReference<>(view);
        density = view.getResources().getDisplayMetrics().density;
        radiusDp = radius;
    }

    /** Uses the global glass radius, clamped to half the button's short side. */
    public static void apply(View owner) { applyInternal(owner, -1f); }

    /** Radius is in dp; material parameters still come exclusively from Theme.get(). */
    public static void apply(View owner, float radiusDp) {
        applyInternal(owner, Glass.bounded(radiusDp, 0f, 120f));
    }

    private static void applyInternal(View view, float radius) {
        if (view == null) return;
        GlassButton existing = drawable(view);
        if (existing != null) {
            boolean changed=existing.radiusDp!=radius;
            existing.radiusDp = radius;
            prepareOutline(view);
            existing.join();
            if(changed)existing.dirty();
            return;
        }
        WeakReference<GlassButton> old = OWNERS.remove(view);
        GlassButton previous = old == null ? null : old.get();
        if (previous != null) previous.dispose();
        boolean relative = view.isPaddingRelative();
        int left = relative ? view.getPaddingStart() : view.getPaddingLeft();
        int right = relative ? view.getPaddingEnd() : view.getPaddingRight();
        int top = view.getPaddingTop(), bottom = view.getPaddingBottom();
        GlassButton value = new GlassButton(view, radius);
        // Native Button background tint otherwise replaces the optical material's colour.
        view.setBackgroundTintList(null);
        view.setBackgroundTintMode(null);
        view.setBackground(value);
        prepareOutline(view);
        if (relative) view.setPaddingRelative(left, top, right, bottom);
        else view.setPadding(left, top, right, bottom);
        value.setState(view.getDrawableState());
        OWNERS.put(view, new WeakReference<>(value));
        view.addOnAttachStateChangeListener(value);
        view.addOnLayoutChangeListener(value);
        value.join();
        value.dirty();
    }

    private static void prepareOutline(View view) {
        view.setOutlineProvider(ViewOutlineProvider.BACKGROUND);
        // Keep the owner's base elevation. Native Button pressed translationZ and
        // default rectangular focus highlight must not add a second material shadow.
        view.setStateListAnimator(null);
        view.setTranslationZ(0f);
        if (Build.VERSION.SDK_INT >= 26) view.setDefaultFocusHighlightEnabled(false);
        view.invalidateOutline();
    }

    public static boolean isGlass(View owner) { return drawable(owner) != null; }

    /**
     * Switch one button between optical glass and frost. Rendering decision, not a theme
     * value: the player drawer frosts its search buttons while the home bar stays glass.
     */
    public static void setFrost(View owner, boolean on) {
        GlassButton value = drawable(owner);
        if (value == null || value.frost == on) return;
        value.frost = on;
        if (value.painter != null) value.painter.setFrost(on);
        value.dirty();
    }

    /** Explicitly dirties the shared backdrop too, e.g. after asynchronous image loading. */
    public static void refresh(View owner) {
        GlassButton value = drawable(owner);
        if (value == null) return;
        value.join();
        if (value.binding != null) value.binding.changed();
        value.dirty();
    }

    /** Call after show(); preserves the native hierarchy, options, listeners and IME. */
    public static void styleDialog(Dialog dialog) {
        if (dialog == null) return;
        Window window = dialog.getWindow();
        Activity host = activity(dialog.getContext());
        if (host == null) host = dialog.getOwnerActivity();
        if (window != null) {
            View decor = window.getDecorView();
            View panel = alertPanel(decor);
            if (panel != null) {
                // Remove only framework container fills, not input/radio/ripple widgets.
                // No reparenting: AlertController keeps every option and button listener.
                clearDialogFills(panel);
                apply(panel, 22f);
                panel.setClipToOutline(true);
                panel.setElevation(2.2f * panel.getResources().getDisplayMetrics().density);
                joinDialog(panel, host);
                int left=decor.getPaddingLeft(),top=decor.getPaddingTop();
                int right=decor.getPaddingRight(),bottom=decor.getPaddingBottom();
                window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                window.setElevation(0f);
                decor.setPadding(left,top,right,bottom);
                // Only the rounded glass panel casts a shadow, not the Window rectangle.
                decor.setElevation(0f);
                decor.setTranslationZ(0f);
                decor.setStateListAnimator(null);
            }
        }
        if (dialog instanceof AlertDialog) {
            AlertDialog alert = (AlertDialog) dialog;
            apply(alert.getButton(AlertDialog.BUTTON_POSITIVE));
            apply(alert.getButton(AlertDialog.BUTTON_NEGATIVE));
            apply(alert.getButton(AlertDialog.BUTTON_NEUTRAL));
        } else {
            View positive = dialog.findViewById(android.R.id.button1);
            View negative = dialog.findViewById(android.R.id.button2);
            View neutral = dialog.findViewById(android.R.id.button3);
            if (positive instanceof Button) apply(positive);
            if (negative instanceof Button) apply(negative);
            if (neutral instanceof Button) apply(neutral);
        }
        joinDialog(dialog.findViewById(android.R.id.button1),host);
        joinDialog(dialog.findViewById(android.R.id.button2),host);
        joinDialog(dialog.findViewById(android.R.id.button3),host);
    }

    private static String frameworkName(View view) {
        if (view.getId() == View.NO_ID) return "";
        try { return view.getResources().getResourceEntryName(view.getId()); }
        catch (android.content.res.Resources.NotFoundException ex) { return ""; }
    }
    private static View alertPanel(View view) {
        if ("parentPanel".equals(frameworkName(view))) return view;
        if (view instanceof ViewGroup) {
            ViewGroup group=(ViewGroup)view;
            for (int i=0;i<group.getChildCount();i++) {
                View found=alertPanel(group.getChildAt(i));
                if(found!=null)return found;
            }
        }
        // A non-Alert Dialog may use a custom sheet directly under android.R.id.content.
        if(view.getId()==android.R.id.content&&view instanceof ViewGroup) {
            ViewGroup group=(ViewGroup)view;
            if(group.getChildCount()==1)return group.getChildAt(0);
        }
        return null;
    }
    private static void clearDialogFills(View view) {
        String name=frameworkName(view);
        if("parentPanel".equals(name)||"topPanel".equals(name)||"contentPanel".equals(name)
                ||"customPanel".equals(name)||"custom".equals(name)||"buttonPanel".equals(name)
                ||view instanceof android.widget.AbsListView) {
            int left=view.getPaddingLeft(),top=view.getPaddingTop();
            int right=view.getPaddingRight(),bottom=view.getPaddingBottom();
            view.setBackground(null);
            view.setPadding(left,top,right,bottom);
        }
        if(view instanceof ViewGroup) {
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++)clearDialogFills(group.getChildAt(i));
        }
    }
    private static void joinDialog(View view,Activity host) {
        GlassButton button=drawable(view);
        if(button==null||host==null)return;
        // Reuse the host's independently bound wallpaper/hero Scene, never dialog decor.
        Scene scene=SCENES.get(host);
        if(scene==null){scene=new Scene();SCENES.put(host,scene);}
        if(button.binding!=scene) {
            if(button.binding!=null)button.binding.remove(view);
            button.binding=scene;scene.owners.put(view,new WeakReference<>(button));
            scene.changed();
        }
        scene.watch();button.dirty();
        // The existing attach/detach callbacks release renderers/scene observers;
        // no OnDismiss/OnShow listener is installed or replaced here.
    }

    /**
     * Binds an independently drawable scene. A scene which contains any active owner
     * is rejected at capture time, including a detail stage/content root.
     * null unbinds the scene while retaining theme-filled material backgrounds.
     */
    public static void bindScene(Activity activity, View source) {
        if (activity == null) return;
        Scene scene = SCENES.get(activity);
        if (scene == null) { scene = new Scene(); SCENES.put(activity, scene); }
        scene.setSource(source);
        for (Map.Entry<View, WeakReference<GlassButton>> entry :
                new ArrayList<>(OWNERS.entrySet())) {
            View view = entry.getKey();
            GlassButton button = entry.getValue().get();
            if (view != null && button != null && activity(view.getContext()) == activity
                    && view.getBackground() == button) button.join();
        }
        scene.changed();
        scene.watch();
    }

    /** Call from Activity.onDestroy(); removes observers and drops renderer/bitmap refs. */
    public static void release(Activity activity) {
        Scene scene = SCENES.remove(activity);
        if (scene != null) scene.release();
        for (Map.Entry<View, WeakReference<GlassButton>> entry :
                new ArrayList<>(OWNERS.entrySet())) {
            View view = entry.getKey();
            GlassButton button = entry.getValue().get();
            if (view != null && activity(view.getContext()) == activity) {
                OWNERS.remove(view);
                if (button != null) button.dispose();
            }
        }
    }

    private static GlassButton drawable(View view) {
        if (view == null || !(view.getBackground() instanceof GlassButton)) return null;
        GlassButton button = (GlassButton) view.getBackground();
        return button.owner.get() == view ? button : null;
    }

    private static Activity activity(Context context) {
        for (int depth = 0; context != null && depth < 32; depth++) {
            if (context instanceof Activity) return (Activity) context;
            if (!(context instanceof ContextWrapper)) return null;
            Context next = ((ContextWrapper) context).getBaseContext();
            if (next == context) return null;
            context = next;
        }
        return null;
    }

    private void join() {
        View view = owner.get();
        if (view == null || view.getBackground() != this) return;
        Activity activity = activity(view.getContext());
        if (activity == null || activity.isDestroyed()) return;

        Scene next = SCENES.get(activity);
        if (next == null) { next = new Scene(); SCENES.put(activity, next); }
        if (binding != next) {
            if (binding != null) binding.remove(view);
            binding = next;
            next.owners.put(view, new WeakReference<>(this));
            next.changed();
        }
        next.watch();
    }



    private void dirty() {
        snapshotDirty = true;
        View view = owner.get();
        if (view != null) view.invalidateOutline();
        invalidateSelf();
    }

    private void dispose() {
        View view = owner.get();
        if (view != null) {
            view.removeOnAttachStateChangeListener(this);
            view.removeOnLayoutChangeListener(this);
            if (binding != null) binding.remove(view);
        }
        binding = null;
        dropRenderer();
    }

    private void dropRenderer() {
        if (painter != null) painter.release();
        painter = null; snapshot = null;
        gpu = false; gpuFailed = false; snapshotDirty = true;
        sceneVersion = Long.MIN_VALUE;
        // Never recycle a bitmap still referenced by RenderThread/BitmapShader.
    }

    @Override public void onViewAttachedToWindow(View view) { join(); dirty(); }
    @Override public void onViewDetachedFromWindow(View view) {
        dropRenderer();
        if (binding != null && !binding.active()) binding.unwatch();
    }
    @Override public void onLayoutChange(View view, int l, int t, int r, int b,
                                          int ol, int ot, int or, int ob) {
        if (l != ol || t != ot || r != or || b != ob) dirty();
    }

    @Override protected void onBoundsChange(Rect bounds) { dirty(); }
    @Override public boolean isStateful() { return true; }
    @Override protected boolean onStateChange(int[] state) {
        boolean enabled = false, pressed = false;
        for (int item : state) {
            if (item == android.R.attr.state_enabled) enabled = true;
            if (item == android.R.attr.state_pressed) pressed = true;
        }
        float next = enabled && pressed ? 1f : 0f;
        if (next == pressure) return false;
        pressure = next;
        invalidateSelf();
        return true;
    }
    @Override public void setHotspot(float x, float y) {
        if (hotspotX == x && hotspotY == y) return;
        hotspotX = x; hotspotY = y;
        if (pressure > 0f) invalidateSelf();
    }
    @Override public void setAlpha(int value) {
        value = Math.max(0, Math.min(255, value));
        if (alpha != value) {
            alpha = value;
            View view = owner.get();
            if (view != null) view.invalidateOutline();
            invalidateSelf();
        }
    }
    @Override public int getAlpha() { return alpha; }
    @Override public void setColorFilter(ColorFilter value) {
        colorFilter = value; invalidateSelf();
    }
    @Override public ColorFilter getColorFilter() { return colorFilter; }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    @Override public void getOutline(Outline outline) {
        Rect bounds = getBounds();
        if (bounds.isEmpty()) { outline.setEmpty(); return; }
        Theme theme = Theme.get();
        outline.setRoundRect(bounds, radius(theme, bounds.width(), bounds.height()));
        outline.setAlpha(alpha / 255f * (theme.glass
                ? 0.28f * Glass.bounded(theme.glassOpacity, 0f, 1f) : 0.28f));
    }

    private float radius(Theme theme, float width, float height) {
        return Glass.roundedRadius(Glass.bounded(radiusDp < 0f ? theme.glassRadius : radiusDp,
                0f, 120f) * density, width, height);
    }

    private boolean geometry() {
        View view = owner.get();
        if (view == null) return false;
        view.getLocationInWindow(location);
        view.getLocationOnScreen(screenLocation);
        Rect bounds = getBounds();
        boolean changed = oldX != location[0] || oldY != location[1]
                || oldScreenX != screenLocation[0] || oldScreenY != screenLocation[1]
                || oldWidth != bounds.width() || oldHeight != bounds.height();
        oldX = location[0]; oldY = location[1];
        oldScreenX = screenLocation[0]; oldScreenY = screenLocation[1];
        oldWidth = bounds.width(); oldHeight = bounds.height();
        if (changed) snapshotDirty = true;
        return changed;
    }

    @Override public void draw(Canvas canvas) {
        View view = owner.get();
        Rect bounds = getBounds();
        if (view == null || bounds.isEmpty() || alpha == 0) return;
        Theme theme = Theme.get();
        if (revision != Theme.revision()) {
            revision = Theme.revision(); snapshotDirty = true;
            view.invalidateOutline();
        }
        geometry();
        float radius = radius(theme, bounds.width(), bounds.height());
        shape.set(0f, 0f, bounds.width(), bounds.height());
        clip.reset(); clip.addRoundRect(shape, radius, radius, Path.Direction.CW);
        int save = canvas.save();
        canvas.translate(bounds.left, bounds.top);
        canvas.clipPath(clip);
        if (alpha != 255 || colorFilter != null) {
            composite.setAlpha(alpha); composite.setColorFilter(colorFilter);
            canvas.saveLayer(shape, composite);
        }
        solid.setColor(theme.glass ? theme.bg : theme.surface);
        try {
            if (!theme.glass) {
                canvas.drawRoundRect(shape, radius, radius, solid);
                Paint border = new Paint(Paint.ANTI_ALIAS_FLAG);
                border.setStyle(Paint.Style.STROKE);
                border.setStrokeWidth(Math.max(1f, density * 0.75f));
                border.setColor(theme.line);
                canvas.drawRoundRect(shape, radius, radius, border);
                return;
            }
            // Detachment/off-screen drawing never resurrects a renderer or captures a scene.
            // Background capture is software even on a hardware window. Never
            // replace the live GPU renderer with CPU/blur just to photograph it.
            if (!theme.glass || !view.isAttachedToWindow() || captureDepth != 0 || Glass.isCapturing()
                    || (view.isHardwareAccelerated() && !canvas.isHardwareAccelerated())) {
                canvas.drawRoundRect(shape, radius, radius, solid);
                return;
            }
            if (view.getBackground() != this) {
                canvas.drawRoundRect(shape, radius, radius, solid);
                dropRenderer();
                return;
            }
            if(binding==null)join();
            long version = binding == null ? -1L : binding.version;
            if (version != sceneVersion) snapshotDirty = true;
            ensurePainter(canvas, view);
            if(gpu&&binding!=null&&binding.image!=null&&binding.wasSafe){
                // Hardware buttons share the scene texture directly. Scrolling
                // changes only captureMap, never allocates/crops a button bitmap.
                View source=binding.source.get();
                boolean same=source!=null&&view.getWindowToken()==source.getWindowToken();
                float ox=(same?location[0]-binding.x:screenLocation[0]-binding.screenX)+bounds.left+binding.margin;
                float oy=(same?location[1]-binding.y:screenLocation[1]-binding.screenY)+bounds.top+binding.margin;
                ((LiquidGpu)painter).snapshotRegion(binding.image,binding.sx,binding.sy,ox,oy);
                sceneVersion=version;snapshotDirty=false;snapshot=null;
            }else{
                if(snapshotDirty||snapshot==null)makeSnapshot(theme);
                if(snapshot==null)return;
            }
            float x = hotspotX < 0f ? shape.centerX() :
                    Glass.bounded(hotspotX - bounds.left, 0f, shape.width());
            float y = hotspotY < 0f ? shape.centerY() :
                    Glass.bounded(hotspotY - bounds.top, 0f, shape.height());
            painter.draw(canvas, shape, radius, theme, pressure, x, y, false);
        } catch (RuntimeException ex) {
            drawCpu(canvas, theme, radius);
        } catch (LinkageError ex) {
            drawCpu(canvas, theme, radius);
        } catch (OutOfMemoryError ex) {
            dropRenderer();
        } finally {
            canvas.restoreToCount(save);
        }
    }

    private void ensurePainter(Canvas canvas, View view) {
        boolean hardware = Build.VERSION.SDK_INT >= 33 && canvas.isHardwareAccelerated();
        if (painter != null && ((gpu && !hardware) || (hardware && !gpu && !gpuFailed))) {
            painter.release(); painter = null; gpu = false;
        }
        if (painter == null) {
            if (hardware && !gpuFailed) {
                try { painter = new LiquidGpu(view.getContext()); gpu = true; }
                catch (RuntimeException ex) { gpuFailed = true; }
                catch (LinkageError ex) { gpuFailed = true; }
            }
            if (painter == null) { painter = new LiquidCpu(); gpu = false; }
            // A fresh renderer starts optical; re-assert the material this button asked for,
            // OR honor theme-wide frost (e.g. Frosted Glass preset).
            if (frost || Theme.get().glassFrost > 0.5f) painter.setFrost(true);
            snapshotDirty=true;
        } else {
            painter.setFrost(frost || Theme.get().glassFrost > 0.5f);
        }
    }

    private void drawCpu(Canvas canvas, Theme theme, float radius) {
        if (painter != null) painter.release();
        painter = new LiquidCpu(); gpu = false; gpuFailed = true;
        if (frost || theme.glassFrost > 0.5f) painter.setFrost(true);
        try {
            makeSnapshot(theme);
            if(snapshot==null)return;
            painter.snapshot(snapshot, scaleX, scaleY, padding);
            painter.draw(canvas, shape, radius, theme, pressure,
                    hotspotX < 0f ? shape.centerX() : hotspotX - getBounds().left,
                    hotspotY < 0f ? shape.centerY() : hotspotY - getBounds().top, false);
        } catch (RuntimeException ex) { dropRenderer(); }
        catch (OutOfMemoryError ex) { dropRenderer(); }
    }

    private static float sampling(float width, float height, int edge, int pixels) {
        return Math.min(SAMPLE, Math.min(edge / Math.max(width, height),
                (float) Math.sqrt(pixels / ((double) width * height))));
    }

    /** Crops the shared bitmap, never calls a View.draw(). */
    private void makeSnapshot(Theme theme) {
        View view = owner.get();
        Rect bounds = getBounds();
        float width = bounds.width(), height = bounds.height();
        float band = Math.min(width, height) * Glass.bounded(theme.glassEdge, 0.04f, 0.30f);
        float margin = Math.max(12f * density,
                band * Glass.bounded(theme.glassBend, 0f, 2f) + 8f * density);
        float sample = sampling(width + 2f * margin, height + 2f * margin,
                BUTTON_EDGE, BUTTON_PIXELS);
        int w = Math.max(1, (int) Math.floor((width + 2f * margin) * sample));
        int h = Math.max(1, (int) Math.floor((height + 2f * margin) * sample));
        Bitmap next = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas target = new Canvas(next);
        target.drawColor(theme.bg);
        scaleX = w / (width + 2f * margin);
        scaleY = h / (height + 2f * margin);
        padding = margin;
        target.scale(scaleX, scaleY);
        target.translate(margin, margin);
        if (binding != null && binding.image != null && binding.wasSafe) {
            View source = binding.source.get();
            boolean sameWindow = source != null && view.getWindowToken() == source.getWindowToken();
            float x = (sameWindow ? location[0] - binding.x : screenLocation[0] - binding.screenX)
                    + bounds.left;
            float y = (sameWindow ? location[1] - binding.y : screenLocation[1] - binding.screenY)
                    + bounds.top;
            imageBounds.set(-x - binding.margin, -y - binding.margin,
                    -x - binding.margin + binding.image.getWidth() / binding.sx,
                    -y - binding.margin + binding.image.getHeight() / binding.sy);
            target.drawBitmap(binding.image, null, imageBounds, binding.bitmapPaint);
        }
        snapshot = next;
        sceneVersion = binding == null ? -1L : binding.version;
        snapshotDirty = false;
        if (painter != null) painter.snapshot(snapshot, scaleX, scaleY, padding);
    }

    private static final class Scene implements ViewTreeObserver.OnPreDrawListener,
            ViewTreeObserver.OnScrollChangedListener, View.OnAttachStateChangeListener,
            View.OnLayoutChangeListener {
        WeakReference<View> source = new WeakReference<>(null);
        WeakReference<ViewTreeObserver> tree = new WeakReference<>(null);
        final WeakHashMap<View, WeakReference<GlassButton>> owners = new WeakHashMap<>();
        final Paint bitmapPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        final int[] position = new int[2], screen = new int[2];
        Bitmap image;
        boolean dirty = true, wasSafe;
        long version, revision = Long.MIN_VALUE, sourceRevision = Long.MIN_VALUE;
        int x, y, screenX, screenY, width, height;
        float sx, sy, margin;

        void setSource(View view) {
            View old = source.get();
            if (old == view) { changed(); return; }
            unwatch();
            if (old != null) {
                old.removeOnAttachStateChangeListener(this);
                old.removeOnLayoutChangeListener(this);
            }
            source = new WeakReference<>(view);
            sourceRevision=Long.MIN_VALUE;
            image = null; version++;
            if (view != null) {
                view.addOnAttachStateChangeListener(this);
                view.addOnLayoutChangeListener(this);
            }
            changed();
        }

        void remove(View view) {
            owners.remove(view);
            watch();
        }

        void changed() {
            if (captureDepth != 0) return;
            dirty = true;
            for (Map.Entry<View, WeakReference<GlassButton>> entry :
                    new ArrayList<>(owners.entrySet())) {
                View view = entry.getKey();
                GlassButton button = entry.getValue().get();
                if (view != null && button != null && view.getBackground() == button) button.dirty();
            }
        }

        boolean active() {
            boolean active = false;
            for (Map.Entry<View, WeakReference<GlassButton>> entry :
                    new ArrayList<>(owners.entrySet())) {
                View view = entry.getKey();
                GlassButton button = entry.getValue().get();
                if (view == null || button == null || view.getBackground() != button) {
                    if (view != null) owners.remove(view);
                } else if (view.isAttachedToWindow()) active = true;
            }
            return active;
        }

        void watch() {
            View view = source.get();
            ViewTreeObserver attached=tree.get();
            if(view!=null&&view.isAttachedToWindow()&&attached!=null&&attached.isAlive()
                    &&attached==view.getViewTreeObserver())return;
            ViewTreeObserver current = view != null && view.isAttachedToWindow() && active()
                    ? view.getViewTreeObserver() : null;
            ViewTreeObserver previous = tree.get();
            if (current == previous && current != null && current.isAlive()) return;
            unwatch();
            if (current == null || !current.isAlive()) return;
            current.addOnPreDrawListener(this);
            current.addOnScrollChangedListener(this);
            tree = new WeakReference<>(current);
        }

        void unwatch() {
            ViewTreeObserver value = tree.get();
            if (value != null && value.isAlive()) {
                value.removeOnPreDrawListener(this);
                value.removeOnScrollChangedListener(this);
            }
            tree.clear();
        }

        /** Check identity/ancestor relationships, not a recursive scene traversal. */
        boolean safe() {
            View scene = source.get();
            if (scene == null) return false;
            for (Map.Entry<View, WeakReference<GlassButton>> entry : OWNERS.entrySet()) {
                View button = entry.getKey();
                GlassButton drawable = entry.getValue().get();
                if (button == null || drawable == null || button.getBackground() != drawable) continue;
                View parent = button;
                for (int depth = 0; parent != null; depth++) {
                    if (parent == scene || depth >= 128) return false;
                    ViewParent next = parent.getParent();
                    parent = next instanceof View ? (View) next : null;
                }
            }
            return true;
        }

        @Override public boolean onPreDraw() {
            if (captureDepth != 0) return true;
            View scene = source.get();
            if (scene == null || !scene.isAttachedToWindow() || !active()) {
                unwatch(); return true;
            }
            boolean sourceSafe = safe();
            if (sourceSafe != wasSafe) { wasSafe = sourceSafe; dirty = true; }
            Theme theme = Theme.get();
            if (revision != Theme.revision()) { revision = Theme.revision(); dirty = true; }
            scene.getLocationInWindow(position);
            scene.getLocationOnScreen(screen);
            if (width != scene.getWidth() || height != scene.getHeight()
                    || x != position[0] || y != position[1]
                    || screenX != screen[0] || screenY != screen[1]) dirty = true;
            // Only the source's dirty flag, not root/decor dirty, triggers capture.
            if(sourceSafe&&theme.glass){
                if(scene instanceof WallpaperView){
                    long now=((WallpaperView)scene).visualRevision();
                    if(now!=sourceRevision){sourceRevision=now;dirty=true;}
                }else if(scene.isDirty())dirty=true;
            }
            for (Map.Entry<View, WeakReference<GlassButton>> entry :
                    new ArrayList<>(owners.entrySet())) {
                View view = entry.getKey();
                GlassButton button = entry.getValue().get();
                if (view != null && button != null && view.isShown()
                        && view.getBackground() == button && button.geometry()) button.invalidateSelf();
            }
            if (dirty) capture(theme);
            return true;
        }

        /** One scene View.draw per dirty pre-draw, not one per button. */
        void capture(Theme theme) {
            View scene = source.get();
            dirty = false;
            if (scene != null) {
                width = scene.getWidth(); height = scene.getHeight();
                x = position[0]; y = position[1]; screenX = screen[0]; screenY = screen[1];
            }
            if (!theme.glass || scene == null || !scene.isShown() || !wasSafe
                    || width <= 0 || height <= 0) {
                image = null;
                version++;
                invalidateOwners();
                return;
            }
            margin = 12f * scene.getResources().getDisplayMetrics().density;
            float totalW = width + margin * 2f, totalH = height + margin * 2f;
            float sample = sampling(totalW, totalH, SCENE_EDGE, SCENE_PIXELS);
            int w = Math.max(1, (int) Math.floor(totalW * sample));
            int h = Math.max(1, (int) Math.floor(totalH * sample));
            captureDepth++;
            try {
                Bitmap next = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                Canvas canvas = new Canvas(next);
                canvas.drawColor(theme.bg);
                sx = w / totalW; sy = h / totalH;
                canvas.scale(sx, sy);
                canvas.translate(margin, margin);
                canvas.clipRect(0f, 0f, width, height);
                scene.draw(canvas);
                image = next;
            } catch (RuntimeException ex) { image = null; }
            catch (OutOfMemoryError ex) { image = null; }
            finally { captureDepth--; }
            version++;
            invalidateOwners();
        }

        void invalidateOwners() {
            for (Map.Entry<View, WeakReference<GlassButton>> entry :
                    new ArrayList<>(owners.entrySet())) {
                View view = entry.getKey();
                GlassButton button = entry.getValue().get();
                if (view != null && button != null && view.getBackground() == button) button.dirty();
            }
        }

        @Override public void onScrollChanged() {
            // Wallpaper pixels have their own revision. A foreground list scroll
            // only changes each button crop, not this whole-screen input bitmap.
            if(!(source.get() instanceof WallpaperView))changed();
        }
        @Override public void onViewAttachedToWindow(View view) { changed(); watch(); }
        @Override public void onViewDetachedFromWindow(View view) {
            unwatch(); image = null; version++; changed();
        }
        @Override public void onLayoutChange(View v, int l, int t, int r, int b,
                                              int ol, int ot, int or, int ob) {
            if (l != ol || t != ot || r != or || b != ob) changed();
        }
        void release() {
            unwatch();
            View view = source.get();
            if (view != null) {
                view.removeOnAttachStateChangeListener(this);
                view.removeOnLayoutChangeListener(this);
            }
            source.clear(); image = null;
            for (WeakReference<GlassButton> reference : new ArrayList<>(owners.values())) {
                GlassButton button = reference.get();
                if (button != null) { button.binding = null; button.dropRenderer(); }
            }
            owners.clear();
        }
    }
}
