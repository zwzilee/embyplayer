package com.yamada.embypocket;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;

/**
 * One live material surface per panel, plus a selection indicator that is ink rather than
 * glass. There is deliberately no second optical pass under the selected row: the tab bar is a
 * single sheet of glass, and stacking a lens on top of it reads as two surfaces.
 */
final class Glass {
    private Glass() {}

    // Shared by all off-screen scene draws. Optical surfaces must not sample themselves
    // or let a software capture select/downgrade their on-screen GPU renderer.
    /**
     * Hardware glass master switch.
     *
     * ON: RenderNode + RenderEffect, the structure the reference client uses. The software
     * material stays compiled and reachable - if the AGSL program fails to build or the
     * effect throws, that panel drops back to it instead of painting a flat rectangle.
     *
     * Confirmed working on the user's device as of 2.33.4 (glass rendered; it was the per-panel
     * full-page recording that janked, not the shader).
     */
    static final boolean HW_MATERIAL_ENABLED = true;

    private static int captureDepth;
    static boolean isCapturing() { return captureDepth != 0; }
    /** Raise/lower the software capture guard. Kept for the CPU sampler only - the hardware
     * recording pass uses GlassHw.isRecording() instead, because that flag also blanks every
     * GlassButton and once turned all the entry pills black. */
    static void beginCapture() { if (HW_MATERIAL_ENABLED) captureDepth++; }
    static void endCapture() { if (HW_MATERIAL_ENABLED && captureDepth > 0) captureDepth--; }

    interface Painter {
        void snapshot(Bitmap bitmap, float scaleX, float scaleY, float padding);
        void draw(Canvas canvas, RectF bounds, float radius, Theme theme,
                  float pressure, float touchX, float touchY, boolean selection);
        void release();

        /**
         * Switches the same surface between optical glass (meniscus refraction, spectral
         * edge) and frost (heavy diffusion, desaturated milk). The material lives with the
         * painter rather than in Theme because it is a rendering decision, not a user
         * colour: the player drawer asks for frost, the home bar keeps liquid glass.
         */
        default void setFrost(boolean on) { }

        /**
         * Tells the painter the input texture is ALREADY diffused, so it can skip its own
         * multi-tap aperture and sample once. The player drawer blurs each captured video
         * frame on a background thread: 24 taps per fragment at video rate is far too
         * expensive on a phone GPU, while one tap on a pre-blurred 640px frame is free.
         */
        default void setDiffused(boolean on) { }
    }

    /** A source revision, not the decor/root dirty flag, identifies scene changes. */
    /**
     * Anything that can prune its own children during a clipped capture. Backdrop and the
     * home page's section column both implement it, because the expensive walk happens in
     * whichever container actually holds the hundreds of leaf views.
     */
    interface ClipHost {
        void beginClip(Rect clipInHostCoords);
        void endClip();
    }

    /*
     * The capture rect, in WINDOW coordinates, readable by any container that wants to prune.
     *
     * The old contract pushed a rect down through ClipHost implementations, which only works
     * while every level in between implements it. The real chain is
     * Backdrop -> pageHost(FrameLayout) -> HomePage(ScrollView) -> root(LinearLayout) -> sections,
     * so the push died at the first plain container and the pruning never happened at all.
     *
     * Window coordinates need no cooperation: a child's own window rect is comparable no matter
     * how many containers sit in between, and it stays correct while scrolling because a
     * scrolling view translates the canvas instead of moving its children.
     */
    static final class Backdrop extends FrameLayout implements ClipHost {
        private long revision;
        private boolean descendantPropagation;
        private Sampler sampler;
        /**
         * Clip rect in this container's coordinates while a backdrop capture is running.
         * Children that cannot intersect it are skipped before their draw() is called.
         *
         * Why this matters: ViewGroup.dispatchDraw() walks EVERY child and relies on
         * Canvas.quickReject() to drop the pixels. The pixel work disappears, but the Java
         * call, the drawable state lookup and the render-node lookup still happen - on a
         * home page that is ~220 children per captured frame. Skipping the subtree here
         * removes that work instead of only its output.
         */
        private final Rect captureClip = new Rect();
        private boolean clipActive;
        private final Rect childRect = new Rect();
        /** Children actually drawn in the last clipped pass; diagnostic only. */
        static int lastDrawnChildren;
        Backdrop(Context context) { super(context); }

        /** Set by the sampler / recorder around a capture; cleared afterwards. */
        @Override public void beginClip(Rect clip) {
            if (clip == null) { clipActive = false; return; }
            captureClip.set(clip);
            clipActive = true;
        }
        @Override public void endClip() { clipActive = false; }

        @Override protected void dispatchDraw(Canvas canvas) {
            if (!clipActive) { super.dispatchDraw(canvas); return; }
            lastDrawnChildren = 0;
            final int count = getChildCount();
            for (int i = 0; i < count; i++) {
                View child = getChildAt(i);
                if (child == null || child.getVisibility() != VISIBLE) continue;
                childRect.set(child.getLeft(), child.getTop(), child.getRight(), child.getBottom());
                if (!Rect.intersects(captureClip, childRect)) continue;
                lastDrawnChildren++;
                drawChild(canvas, child, getDrawingTime());
            }
        }

        /**
         * The clip must travel down the tree, not just apply at this level.
         *
         * Every direct child of a backdrop is MATCH_PARENT (wallpaper, scrim, the page
         * host), so a clip check at the top decides nothing - all three intersect any
         * rect. The real win is deeper: of eleven library rows only the two near the
         * bottom edge intersect the tab-bar rect, and each skipped row removes eleven
         * child draw() entries. So the rect is offset into each child's coordinate space
         * and pushed down while the capture is running.
         */
        @Override protected boolean drawChild(Canvas canvas, View child, long drawingTime) {
            if (!clipActive) return super.drawChild(canvas, child, drawingTime);
            boolean pushed = pushClip(child);
            try {
                return super.drawChild(canvas, child, drawingTime);
            } finally {
                if (pushed) popClip();
            }
        }

        /**
         * Push the capture rect into a child's coordinate space.
         *
         * Allocation-free on purpose. The first version did `new Rect()` per child per
         * capture; with three levels of nesting at 60fps that is a steady stream of small
         * objects, and the measured capture time (13ms against a 0.6ms real draw) was
         * mostly the collector paying for them. The stack is a fixed array because the
         * View-tree depth here is bounded and known.
         */
        private boolean pushClip(View child) {
            int dx = child.getLeft() + Math.round(child.getTranslationX());
            int dy = child.getTop() + Math.round(child.getTranslationY());
            scratchClip.set(captureClip);
            scratchClip.offset(-dx, -dy);
            if (scratchClip.isEmpty()) return false;
            // Nothing escapes when the rect already covers this child entirely.
            childRect.set(0, 0, child.getWidth(), child.getHeight());
            if (scratchClip.contains(childRect)) return false;
            if (clipDepth >= clipStack.length) return false;   // depth guard, never expected
            clipStack[clipDepth++].set(captureClip);
            captureClip.set(scratchClip);
            return true;
        }

        private void popClip() {
            if (clipDepth == 0) return;
            captureClip.set(clipStack[--clipDepth]);
        }

        private final Rect scratchClip = new Rect();
        private final Rect[] clipStack = new Rect[]{
                new Rect(), new Rect(), new Rect(), new Rect(),
                new Rect(), new Rect(), new Rect(), new Rect()};
        private int clipDepth;

        void watch(Panel panel) { if (panel != null) Sampler.join(panel, this); }
        void unwatch(Panel panel) { if (panel != null && panel.sampler != null) panel.sampler.remove(panel); }
        private void changed(View target) {
            if (isCapturing() || target instanceof Panel) return;
            revision++;
            if (sampler != null) sampler.changed();
        }
        @Override public void onDescendantInvalidated(View child, View target) {
            changed(target);
            if (Build.VERSION.SDK_INT >= 26) {
                descendantPropagation=true;
                try{super.onDescendantInvalidated(child,target);}finally{descendantPropagation=false;}
            }
        }
        @Override public android.view.ViewParent invalidateChildInParent(int[] location, Rect dirty) {
            if(!descendantPropagation)changed(null);
            return super.invalidateChildInParent(location, dirty);
        }
        @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            if (w != ow || h != oh) changed(null);
        }
    }

    /** One clipped source draw for all active panels sharing a source. UI-thread only. */
    private static final class Sampler implements ViewTreeObserver.OnPreDrawListener,
            ViewTreeObserver.OnScrollChangedListener, View.OnLayoutChangeListener {
        private static final java.util.WeakHashMap<View, Sampler> SOURCES = new java.util.WeakHashMap<>();
        private static final int EDGE = 1536, PIXELS = 786432;
        private final java.lang.ref.WeakReference<View> source;
        private final java.util.ArrayList<java.lang.ref.WeakReference<Panel>> panels = new java.util.ArrayList<>();
        private final int[] sourceLocation = new int[2];
        private final RectF area = new RectF();
        private final RectF crop = new RectF();
        private final Paint copy = new Paint(Paint.FILTER_BITMAP_FLAG);
        private ViewTreeObserver tree;
        private Bitmap staging;
        private Canvas stagingCanvas;
        private boolean sceneDirty = true, laterPosted;
        private long lastCapture, seenRevision;
        private int oldWidth, oldHeight, oldX, oldY, oldScrollX, oldScrollY;
        // Readable in debugger/tests; real source costs, not an FPS estimate.
        long sourceDraws, sourceNanos, sourceMaxNanos, stagingAllocations, outputBytes;
        long lastSlotNs, lastClearNs, lastSaveNs, lastDrawNs, lastPublishNs, lastWholeNs;
        long statWindowWholeNs, statWindowMaxWholeNs;
        int statWindowCount;
        int lastChildren;
        String lastRect = "";
        /** Per-second summary so a build on a real device can report its own cost. */
        private long statWindowStart, statWindowDraws, statWindowNanos;
        private final Runnable later = new Runnable() {
            @Override public void run() {
                laterPosted = false;
                View view = source.get();
                if (view != null && view.isAttachedToWindow()) invalidatePanels();
            }
        };
        private Sampler(View view) { source = new java.lang.ref.WeakReference<>(view); }
        static void join(Panel panel, View view) {
            Sampler value = SOURCES.get(view);
            if (value == null) { value = new Sampler(view); SOURCES.put(view, value); }
            if (panel.sampler != value) {
                if (panel.sampler != null) panel.sampler.remove(panel);
                panel.sampler = value;
                value.panels.add(new java.lang.ref.WeakReference<>(panel));
            }
            if (view instanceof Backdrop) ((Backdrop) view).sampler = value;
            value.watch();
        }
        void remove(Panel panel) {
            for (int i = panels.size() - 1; i >= 0; i--) {
                Panel p = panels.get(i).get();
                if (p == null || p == panel) panels.remove(i);
            }
            if (panel.sampler == this) panel.sampler = null;
            if (!panels.isEmpty()) return;
            View view = source.get();
            if (tree != null && tree.isAlive()) {
                tree.removeOnPreDrawListener(this);
                tree.removeOnScrollChangedListener(this);
            }
            if (view != null) {
                view.removeOnLayoutChangeListener(this);
                view.removeCallbacks(later);
                if (view instanceof Backdrop && ((Backdrop) view).sampler == this) ((Backdrop) view).sampler = null;
                SOURCES.remove(view);
            }
            tree = null; stagingCanvas = null; staging = null; laterPosted = false;
        }
        void watch() {
            View view = source.get();
            if (view == null || !view.isAttachedToWindow()) return;
            ViewTreeObserver current = view.getViewTreeObserver();
            if (tree == current && tree.isAlive()) return;
            if (tree != null && tree.isAlive()) {
                tree.removeOnPreDrawListener(this); tree.removeOnScrollChangedListener(this);
            }
            tree = current;
            if (!tree.isAlive()) return;
            tree.addOnPreDrawListener(this); tree.addOnScrollChangedListener(this);
            view.removeOnLayoutChangeListener(this); view.addOnLayoutChangeListener(this);
        }
        void changed() {
            if (isCapturing()) return;
            boolean first = !sceneDirty;
            sceneDirty = true;
            if (first) invalidatePanels();
        }
        private void invalidatePanels() {
            for (int i = 0; i < panels.size(); i++) {
                Panel panel = panels.get(i).get();
                if (panel != null && panel.enabled && panel.isShown()) panel.postInvalidateOnAnimation();
            }
        }
        @Override public void onScrollChanged() {
            View view = source.get();
            if(view instanceof WallpaperView)return;
            if (view != null && (view.isDirty() || view.getScrollX() != oldScrollX
                    || view.getScrollY() != oldScrollY)) changed();
        }
        @Override public void onLayoutChange(View v, int l, int t, int r, int b,
                int ol, int ot, int or, int ob) {
            if (l != ol || t != ot || r != or || b != ob) changed();
        }
        @Override public boolean onPreDraw() {
            View view = source.get();
            if (isCapturing() || view == null || !view.isAttachedToWindow()) return true;
            view.getLocationInWindow(sourceLocation);
            if (oldWidth != view.getWidth() || oldHeight != view.getHeight()
                    || oldX != sourceLocation[0] || oldY != sourceLocation[1]
                    || oldScrollX != view.getScrollX() || oldScrollY != view.getScrollY()) sceneDirty = true;
            if (view instanceof Backdrop) {
                long revision = ((Backdrop) view).revision;
                if (revision != seenRevision) sceneDirty = true;
                seenRevision = revision;
            } else if(view instanceof WallpaperView){
                long revision=((WallpaperView)view).visualRevision();
                if(revision!=seenRevision)sceneDirty=true;seenRevision=revision;
            } else if (view.isDirty()) sceneDirty = true;
            oldWidth = view.getWidth(); oldHeight = view.getHeight();
            oldX = sourceLocation[0]; oldY = sourceLocation[1];
            oldScrollX = view.getScrollX(); oldScrollY = view.getScrollY();
            area.setEmpty();
            boolean wanted = false, missing = false;
            for (int i = 0; i < panels.size(); i++) {
                Panel panel = panels.get(i).get();
                if (panel == null || !panel.enabled || !panel.isShown() || !panel.isAttachedToWindow()) continue;
                panel.updateCaptureGeometry(view, sourceLocation);
                if (sceneDirty) panel.dirty = true;
                if(panel.getWidth()<=0||panel.getHeight()<=0)continue;
                wanted|=panel.dirty;missing|=panel.captured==null;
            }
            if (!wanted || oldWidth <= 0 || oldHeight <= 0) return true;
            long age = SystemClock.uptimeMillis() - lastCapture;
            /*
             * Follow the frame. The material is what the user is looking at, and a
             * throttled backdrop reads as the glass lagging the page - which is exactly
             * the complaint a cap was supposed to fix.
             *
             * This is affordable now because every capture stopped being wasteful:
             *   - a single dirty panel captures only its own rect (not the union, which
             *     spanned the whole viewport when the tab bar and the search pill both
             *     existed);
             *   - that path draws straight into the panel's own reusable buffer, so there
             *     is no second bitmap and no full-bitmap copy per frame.
             * The remaining fixed cost is the View-tree walk, which is why a hard floor
             * still exists - but it is now a safety net for pathological trees, not the
             * normal operating mode.
             */
            int interval=Panel.CAPTURE_MIN_INTERVAL_MS;
            if (!missing && age < interval) {
                if (!laterPosted) { laterPosted = true; view.postDelayed(later, interval - age); }
                return true;
            }
            if (laterPosted) { view.removeCallbacks(later); laterPosted = false; }
            capture(view);
            return true;
        }
        /**
         * Draw the source with an optional early-out for children outside the capture rect.
         * Only a Backdrop can prune (it knows its children); any other source falls back to
         * a plain draw, which is what the CPU cost model was written against.
         */
        /**
         * Draw the source, telling a ClipHost which slice is worth drawing.
         *
         * `region` is already in the source's own coordinate space: Panel.captureBounds is
         * built as `getLocationInWindow() - sourcePosition`, so it is the panel rect
         * expressed relative to the sampled view. Offsetting it again by the view's window
         * position would push it negative and make every child "not intersect", which
         * silently blanks the glass.
         */
        private void drawSource(View view, Canvas canvas, RectF region) {
            clipRect.set(Math.round(region.left), Math.round(region.top),
                    Math.round(region.right), Math.round(region.bottom));
            if (view instanceof ClipHost) {
                ((ClipHost) view).beginClip(clipRect);
                try { view.draw(canvas); } finally { ((ClipHost) view).endClip(); }
                return;
            }
            view.draw(canvas);
        }

        private final Rect clipRect = new Rect();

        /**
         * Capture each dirty panel's own rect instead of the union of all panels.
         *
         * The union was the real cost on the home screen: the tab bar sits at the bottom
         * and the search pill at the top, so their union is the whole viewport - every
         * capture redrew and re-cropped the entire page even though the glass only ever
         * shows a strip of it. Capturing per panel keeps the work proportional to the
         * glass area, which is a few percent of the screen.
         */
        private void capture(View view) {
            long wholeStart = System.nanoTime();
            captureDepth++;
            try {
                int dirty = 0;
                for (int i = 0; i < panels.size(); i++) {
                    Panel panel = panels.get(i).get();
                    if (panel == null || !panel.dirty || !panel.enabled || !panel.isShown()
                            || !panel.isAttachedToWindow() || panel.captureBounds.isEmpty()) continue;
                    dirty++;
                }
                if (dirty == 0) return;
                if (dirty == 1) {
                    // One panel: draw once for its own rect. This is the home-screen case
                    // (tab bar), where the union used to cover the entire viewport.
                    for (int i = 0; i < panels.size(); i++) {
                        Panel panel = panels.get(i).get();
                        if (panel == null || !panel.dirty || !panel.enabled || !panel.isShown()
                                || !panel.isAttachedToWindow() || panel.captureBounds.isEmpty()) continue;
                        area.setEmpty();
                        capturePanels(view, java.util.Collections.singletonList(panel));
                        return;
                    }
                    return;
                }
                /*
                 * Several panels are dirty at once (for example the tab bar and the search
                 * pill share a frame). Drawing the tree once per panel would multiply the
                 * cost, so take one union capture and crop each panel out of it - the old
                 * behaviour, but only in the case where it actually pays off.
                 */
                java.util.List<Panel> group = new java.util.ArrayList<>();
                area.setEmpty();
                for (int i = 0; i < panels.size(); i++) {
                    Panel panel = panels.get(i).get();
                    if (panel == null || !panel.dirty || !panel.enabled || !panel.isShown()
                            || !panel.isAttachedToWindow() || panel.captureBounds.isEmpty()) continue;
                    group.add(panel);
                    area.union(panel.captureBounds);
                }
                capturePanels(view, group);
            } finally {
                captureDepth--; sceneDirty = false; lastCapture = SystemClock.uptimeMillis();
                lastWholeNs = System.nanoTime() - wholeStart;
                statWindowCount++;
                statWindowWholeNs += lastWholeNs;
                if (lastWholeNs > statWindowMaxWholeNs) statWindowMaxWholeNs = lastWholeNs;
                reportStats();
            }
        }

        /**
         * One tree draw, cropped out to each panel in the group.
         *
         * For a single panel the union IS that panel's rect, so the cheap path and the
         * grouped path share this code; `area` is only widened when more than one panel
         * is dirty.
         */
        private void capturePanels(View view, java.util.List<Panel> group) {
            boolean single = group.size() == 1;
            RectF region = single ? group.get(0).captureBounds
                                  : (area.isEmpty() ? unionOf(group) : area);
            float sample = Math.min(Panel.CAPTURE_SCALE, Math.min(EDGE / Math.max(region.width(), region.height()),
                    (float) Math.sqrt(PIXELS / ((double) region.width() * region.height()))));
            int w = Math.max(1, (int) Math.floor(region.width() * sample));
            int h = Math.max(1, (int) Math.floor(region.height() * sample));
            float sx = w / region.width(), sy = h / region.height();
            try {
                if (single) {
                    /*
                     * Zero-copy path: draw the source straight into the panel's own buffer.
                     * The old code always went through a shared staging bitmap and then
                     * cropped it into a freshly allocated one - two allocations and a full
                     * bitmap copy per capture, for a region that is already exactly the
                     * panel's rect.
                     */
                    Panel panel = group.get(0);
                    long probeStart = System.nanoTime();
                    Canvas target = panel.slot(w, h);
                    Bitmap slotBitmap = panel.ring[panel.ringAt];
                    long probeSlot = System.nanoTime();
                    panel.clearSlot(target, panel.theme.bg);
                    long probeClear = System.nanoTime();
                    int save = target.save();
                    long probeSave = System.nanoTime();
                    long started = System.nanoTime();
                    try {
                        target.scale(sx, sy);
                        target.translate(-region.left, -region.top);
                        target.clipRect(region);
                        drawSource(view, target, region);
                    } finally { target.restoreToCount(save); }
                    long probeDraw = System.nanoTime();
                    long elapsed = probeDraw - started;
                    sourceDraws++; sourceNanos += elapsed; sourceMaxNanos = Math.max(sourceMaxNanos, elapsed);
                    publish(panel, slotBitmap, sx, sy, w, h);
                    long probePublish = System.nanoTime();
                    lastSlotNs = probeSlot - probeStart;
                    lastClearNs = probeClear - probeSlot;
                    lastSaveNs = probeSave - probeClear;
                    lastDrawNs = elapsed;
                    lastPublishNs = probePublish - probeDraw;
                    lastChildren = Backdrop.lastDrawnChildren;
                    lastRect = Math.round(region.width()) + "x" + Math.round(region.height());
                    return;
                }
                // Only this SOFTWARE scratch buffer is reused. It is never a shader
                // input and never submitted to RenderThread, so no frame fence is needed.
                if (staging == null || staging.getWidth() != w || staging.getHeight() != h) {
                    staging = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                    stagingCanvas = new Canvas(staging); stagingAllocations++;
                }
                staging.eraseColor(Color.TRANSPARENT);
                int save = stagingCanvas.save();
                try {
                    stagingCanvas.scale(sx, sy); stagingCanvas.translate(-region.left, -region.top);
                    stagingCanvas.clipRect(region);
                    long started = System.nanoTime();
                    drawSource(view, stagingCanvas, region);
                    long elapsed = System.nanoTime() - started;
                    sourceDraws++; sourceNanos += elapsed; sourceMaxNanos = Math.max(sourceMaxNanos, elapsed);
                } finally { stagingCanvas.restoreToCount(save); }
                for (int i = 0; i < group.size(); i++) {
                    Panel panel = group.get(i);
                    RectF bounds = panel.captureBounds;
                    int pw = Math.max(1, (int) Math.floor(bounds.width() * sample));
                    int ph = Math.max(1, (int) Math.floor(bounds.height() * sample));
                    float psx = pw / bounds.width(), psy = ph / bounds.height();
                    Canvas target = panel.slot(pw, ph);
                    panel.clearSlot(target, panel.theme.bg);
                    crop.set((region.left - bounds.left) * psx, (region.top - bounds.top) * psy,
                            (region.right - bounds.left) * psx, (region.bottom - bounds.top) * psy);
                    target.drawBitmap(staging, null, crop, copy);
                    publish(panel, panel.ring[panel.ringAt], psx, psy, pw, ph);
                }
            } catch (RuntimeException ex) {
                Log.w("PocketGlass", "Shared backdrop capture deferred", ex);
                for (int i = 0; i < group.size(); i++) group.get(i).dirty = false;
            } catch (OutOfMemoryError ex) {
                Log.w("PocketGlass", "Bounded backdrop allocation deferred");
                stagingCanvas = null; staging = null;
                for (int i = 0; i < group.size(); i++) group.get(i).dirty = false;
            }
        }

        /**
         * The shader keeps a reference to the bitmap it was handed, so the buffer cannot be
         * mutated while a draw using it may still be in flight. Hand over a copy only when
         * the panel already published this exact bitmap; on the very first capture the
         * fresh buffer can be published directly.
         */
        /**
         * Publish the slot that was just drawn and advance the ring.
         *
         * No copy: the painter keeps this bitmap, and the next capture draws into the
         * following slot, which RenderThread released several frames ago.
         */
        private void publish(Panel panel, Bitmap drawn, float psx, float psy, int pw, int ph) {
            panel.captured = drawn;
            panel.ringAt = (panel.ringAt + 1) % panel.ring.length;
            panel.scaleX = psx; panel.scaleY = psy; panel.padding = panel.captureMargin;
            panel.needsSnapshotBind = true; panel.dirty = false;
            panel.snapshotCount++; panel.snapshotBytes += (long) pw * ph * 4;
            outputBytes += (long) pw * ph * 4;
            panel.invalidate();
        }

        private static RectF unionOf(java.util.List<Panel> group) {
            RectF out = new RectF();
            for (int i = 0; i < group.size(); i++) out.union(group.get(i).captureBounds);
            return out;
        }

        /**
         * Log the real capture cost once a second, so the smoothness work can be judged on
         * measurements from the device instead of on assumptions. Cheap: one log line per
         * second, no timers in the draw path.
         */
        private void reportStats() {
            long now = SystemClock.uptimeMillis();
            if (statWindowStart == 0L) { statWindowStart = now; return; }
            long elapsed = now - statWindowStart;
            if (elapsed < 1000L) return;
            long draws = sourceDraws - statWindowDraws;
            long nanos = sourceNanos - statWindowNanos;
            if (draws > 0) {
                // Distinguish which panel dominated the window: the tab bar (bottom strip)
                // and the search pill (top) have completely different capture rects, and
                // mixing their timings in one average hides which one is expensive.
                Log.i("PocketGlass", "capture: " + draws + "/s"
                        + " draw-avg " + (nanos / draws / 1000L) + "us"
                        + " whole-avg " + (statWindowCount > 0 ? statWindowWholeNs / statWindowCount / 1000L : 0) + "us"
                        + " whole-max " + (statWindowMaxWholeNs / 1000L) + "us"
                        + " children " + lastChildren
                        + " rect " + lastRect);
            }
            statWindowStart = now; statWindowDraws = sourceDraws; statWindowNanos = sourceNanos;
            statWindowCount = 0; statWindowWholeNs = 0; statWindowMaxWholeNs = 0;
        }

        private void deferFailedCapture() {
            // Keep the last good texture; retry on the next real scene/geometry change.
            for (int i = 0; i < panels.size(); i++) {
                Panel panel = panels.get(i).get();
                if (panel != null) panel.dirty = false;
            }
        }
    }

    static final class Panel extends FrameLayout {
        private static final float CAPTURE_SCALE = 0.50f;
        /**
         * Floor between captures, in ms. Zero means "capture on every frame the glass is
         * dirty", which is what makes the material feel attached to the page. The value is
         * a guard against a source tree so heavy that software redrawing it every frame
         * would starve the hardware pass, not a way to trade smoothness for battery.
         *
         * `missing` (a panel with no texture yet) always bypasses it, so a newly opened
         * page never shows an empty panel for a frame.
         */
        private static final int CAPTURE_MIN_INTERVAL_MS = 0;
        private final RectF surface = new RectF();
        private final RectF target = new RectF();
        private final Rect selectionRect = new Rect();
        private View selectedChild;
        private final Paint solid = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int[] location = new int[2];
        private final int[] sceneLocation = new int[2];
        private final float[] motion = new float[8];
        private final float[] velocity = new float[8];
        private final float[] destination = new float[8];
        private View scene;
        private Sampler sampler;
        /** Hardware material (API 33+). When non-null the CPU sampler is never started. */
        private GlassHw hardware;
        private boolean hardwareTried;
        private boolean hardwareMaterialPending = true;
        private boolean deepTint;
        private float clearDensityOverride = -1f;
        private boolean probeLogged;
        private boolean drewOnce;
        private boolean hwWhyLogged;
        /**
         * Floor between hardware re-recordings while the scene is changing, in ms.
         *
         * 0 would record on every frame of a fling. 16 is NOT a throttle: frames are ~16.7ms
         * apart, so a 16ms floor lets every single frame through and changes nothing.
         *
         * 0 means "follow the frame", which is what 2.33.3 did and what liquid glass needs: the
         * texture must track the page, or the refraction visibly lags the content behind it.
         *
         * Cheap enough now because the recording is pruned to the panel rect: the tree walk only
         * visits what can appear in the glass, which 2.33.3 did not do at all.
         *
         * Nothing is paid at rest: a static scene short-circuits on the revision check long
         * before this interval is consulted.
         */
        private static final int RECORD_MIN_INTERVAL_MS = 0;
        /** One-shot proof that a real material (not the flat fill) was painted. */
        private boolean materialLogged;
        private final Path materialClipPath = new Path();
        private final RectF materialClip = new RectF();
        private float materialClipRadius = -1f;
        private final RectF captureBounds = new RectF();
        private float captureMargin;
        private Bitmap captured;
        /**
         * Reusable output buffer for the single-panel fast path. Allocating a bitmap per
         * capture (60/s x 2 panels) was pure garbage: same size, same format, every frame.
         * A panel only ever needs one texture at a time, so it can own its buffer.
         */
        /**
         * Ring of capture buffers. Three, not two: RenderThread can still hold a bitmap for
         * a frame or two after it was published, so drawing into a buffer two frames old
         * risks tearing. Rotating through three means the object we draw into was last
         * shown long enough ago, and nothing is ever copied or allocated after warmup.
         */
        private final Bitmap[] ring = new Bitmap[3];
        private final Canvas[] ringCanvas = new Canvas[3];
        private int ringAt;
        private float scaleX, scaleY, padding;
        private Theme theme = Theme.get();
        private Painter painter;
        private LiquidCpu cpu;
        private boolean dirty = true;
        private boolean motionPosted;
        private boolean hasSelection;
        private boolean enabled = true;
        /** Frost diffusion instead of optical refraction; survives painter rebuilds. */
        private boolean frost;
        /** The bound texture already carries the diffusion; skip the shader aperture. */
        private boolean diffused;
        private boolean needsSnapshotBind;
        private boolean gpu, gpuFailed;
        long snapshotCount, snapshotBytes, materialDraws, gpuCreates, cpuFallbacks;
        private long lastMotion;
        private float touchX = -1f, touchY = -1f;
        private float pressureTarget;
        private float radiusOverride = -1f;
        // Optional optical aperture for the nav strip; not the measured/captured View size.
        private int navSurfaceWidth;
        private final java.util.List<View> failureRegions=new java.util.ArrayList<>();
        private final Rect failureRect=new Rect();
        private final RectF failureBounds=new RectF();
        /**
         * Wipe a ring slot so the previous frame cannot bleed through. drawColor() defaults
         * to SRC_OVER, which would composite the old capture under the new one and leave
         * faint ghosting of whatever was behind the glass two frames ago.
         */
        void clearSlot(Canvas canvas, int color) {
            canvas.drawColor(color, android.graphics.PorterDuff.Mode.SRC);
        }

        /** Canvas of the current ring slot at the given size, allocated on first use. */
        Canvas slot(int w, int h) {
            Bitmap b = ring[ringAt];
            if (b == null || b.getWidth() != w || b.getHeight() != h) {
                ring[ringAt] = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
                ringCanvas[ringAt] = new Canvas(ring[ringAt]);
            }
            return ringCanvas[ringAt];
        }

        void clearSelection(){selectedChild=null;hasSelection=false;invalidate();}
        void setFailureRegions(java.util.List<View> views){failureRegions.clear();if(views!=null)failureRegions.addAll(views);invalidate();}


        /** True when this panel paints the optical material (as opposed to a flat fill). */
        void setSurfaceRadius(float dp) {
            float next = bounded(dp, 0f, 120f);
            if (radiusOverride == next) return;
            radiusOverride = next;
            hardwareMaterialPending = true;
            invalidateOutline();
            invalidate();
        }

        /** Shape the nav pill in place without resizing the backdrop on each animation frame. */
        void setNavSurface(int widthPx, float radiusDp) {
            float next = bounded(radiusDp, 0f, 120f);
            if (navSurfaceWidth == widthPx && radiusOverride == next) return;
            navSurfaceWidth = widthPx;
            radiusOverride = next;
            hardwareMaterialPending = true;
            invalidateOutline();
            invalidate();
        }

        private void opticalBounds(RectF out) {
            int w = getWidth();
            int span = navSurfaceWidth > 0 ? Math.min(w, navSurfaceWidth) : w;
            int left = getLayoutDirection() == View.LAYOUT_DIRECTION_RTL ? w - span : 0;
            out.set(left, 0f, left + span, getHeight());
        }

        @Override public void onRtlPropertiesChanged(int layoutDirection) {
            super.onRtlPropertiesChanged(layoutDirection);
            if (navSurfaceWidth <= 0) return;
            hardwareMaterialPending = true;
            invalidateOutline();
            invalidate();
        }

        private float surfaceRadius(RectF bounds) {
            return roundedRadius(bounded(radiusOverride >= 0f ? radiusOverride : theme.glassRadius,
                    0f, 120f) * getResources().getDisplayMetrics().density,
                    bounds.width(), bounds.height());
        }

        // The render and platform shadow must describe the SAME animated geometry.
        // A transparent/absent background must never fall back to a rectangular outline.
        private void surfaceBounds(RectF out) {
            opticalBounds(out);
            if (enabled && motion[4] > 0.001f) {
                float dx = motion[5] * out.width() * 0.08f;
                float dy = motion[5] * out.height() * 0.5f;
                out.inset(-dx, dy);
                out.offset(motion[6], motion[7]);
            }
        }
        private final RectF outlineSurface = new RectF();
        private final ViewOutlineProvider surfaceOutline = new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline outline) {
                surfaceBounds(outlineSurface);
                if (outlineSurface.isEmpty()) { outline.setEmpty(); return; }
                outline.setRoundRect(Math.round(outlineSurface.left), Math.round(outlineSurface.top),
                        Math.round(outlineSurface.right), Math.round(outlineSurface.bottom),
                        surfaceRadius(outlineSurface));
                outline.setAlpha(enabled ? 0.28f * bounded(theme.glassOpacity, 0f, 1f) : 0.28f);
            }
        };

        Panel(Context context) {
            super(context);
            setWillNotDraw(false);
            setClipChildren(false);
            setClipToPadding(false);
            setLayerType(View.LAYER_TYPE_NONE, null);
            setOutlineProvider(surfaceOutline);
            // The outer surface casts ONE soft platform shadow (also on CPU fallback).
            setElevation(2.2f * getResources().getDisplayMetrics().density);
            setStateListAnimator(null);
            setTranslationZ(0f);
            if (Build.VERSION.SDK_INT >= 26) setDefaultFocusHighlightEnabled(false);
        }

        void setBackdrop(View view) {
            if (view == this) throw new IllegalArgumentException("Glass cannot sample itself");
            View parent = this;
            while (parent.getParent() instanceof View) {
                parent = (View) parent.getParent();
                if (parent == view) throw new IllegalArgumentException("Use a sibling backdrop");
            }
            if (scene == view) { invalidate(); return; }
            unwatch();
            releaseHardware();
            scene = view;
            captured = null; needsSnapshotBind = true; captureBounds.setEmpty();
            // Resolve the material up front: joining the CPU sampler and then discovering the
            // hardware path would leave the sampler running a per-frame software redraw that
            // nothing consumes.
            hardwareTried = false;
            if (isAttachedToWindow()) {
                if (hardwarePath(null)) getViewTreeObserver().addOnPreDrawListener(hwRecorder);
                watch();
            }
            requestSnapshot();
        }

        void applyTheme(Theme value) {
            if (value == null) return;
            theme = value;
            enabled = value.glass;
            hardwareMaterialPending = true;
            invalidateOutline();
            requestSnapshot();
            invalidate();
        }

        void setRadiusDp(float radius) {
            Theme value = theme.copy();
            value.glassRadius = Math.max(0f, radius);
            applyTheme(value);
        }
        void setTint(int tint) {
            Theme value = theme.copy(); value.glassTint = tint; applyTheme(value);
        }
        void setLiquid(boolean on) {
            Theme value = theme.copy(); value.glassRefract = on; applyTheme(value);
        }
        /** The compact server pill uses a deeper neutral transmission, not another effect. */
        void setDeepTint(boolean on) {
            if (deepTint == on) return;
            deepTint = on;
            hardwareMaterialPending = true;
            invalidate();
        }

        /** Adjust only clear transmission; keep the optical shape and frost behavior. */
        void setClearDensity(float value) {
            float next = bounded(value, 0f, 0.6f);
            if (clearDensityOverride == next) return;
            clearDensityOverride = next;
            hardwareMaterialPending = true;
            invalidate();
        }

        /** Frost the surface: same geometry, diffusion instead of refraction. */
        void setFrost(boolean on) {
            if (frost == on) return;
            frost = on;
            hardwareMaterialPending = true;
            if (painter != null) painter.setFrost(on);
            // The CPU fallback prefiltered its texture at the old radius, so the snapshot has
            // to be rebuilt; the GPU path only reads a new uniform and reuses the texture.
            invalidate();
        }
        /** Mark the bound backdrop as already diffused by the caller. */
        void setDiffused(boolean on) {
            if (diffused == on) return;
            diffused = on;
            if (painter != null) painter.setDiffused(on);
            invalidate();
        }
        void refresh() { requestSnapshot(); }

        void requestSnapshot() {
            /*
             * Do not swallow the request during a capture.
             *
             * The old early-return existed to stop recursion, but it also dropped every
             * refresh issued while a capture was in flight - including the ones the server
             * switcher fires on each animation frame while it grows from a 150x44 pill into
             * a tall panel. The captured texture stayed at the old size and got stretched
             * across the new one, which is the streaking/rainbow banding visible mid-animation.
             * Setting dirty is harmless during a capture; the next preDraw picks it up.
             */
            /*
             * A refresh request is NOT "the scene changed".
             *
             * This is called on every invalidate of a glass panel - size changes, theme
             * repaints, drawer animations. Treating it as a re-record request threw away the
             * revision short-circuit and put the full tree walk back into every frame, which is
             * precisely the scrolling stutter. What actually changes the recorded content is
             * the scene revision, checked in hwRecorder; this method only needs to repaint.
             */
            dirty = true;
            if (isAttachedToWindow() && enabled) postInvalidateOnAnimation();
        }
        private void watch() {
            // The hardware path records the backdrop itself; the CPU fallback still needs the
            // sampler. Joining only in the fallback keeps the fast path free of per-frame
            // software redraws without removing the safety net.
            if (hardware != null) return;
            if(scene!=null&&isAttachedToWindow())Sampler.join(this,scene);
        }
        private void unwatch() { if(sampler!=null)sampler.remove(this); }
        @Override protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            // The window (and therefore hardware acceleration) exists only now; re-run the
            // material probe that setBackdrop() had to skip.
            hardwareTried = false;
            hardwarePath(null);
            if (hardware != null) {
                getViewTreeObserver().addOnPreDrawListener(hwRecorder);
            }
            watch();
            requestSnapshot();
        }
        @Override protected void onDetachedFromWindow() {
            unwatch();removeCallbacks(animate);motionPosted=false;
            if(painter!=null)painter.release();
            painter=null;cpu=null;gpu=false;gpuFailed=false;
            releaseHardware();
            hardwareTried = false;
            captured=null;needsSnapshotBind=true;captureBounds.setEmpty();
            // Drop the ring too, or a destroyed panel keeps three full-size bitmaps alive.
            for(int i=0;i<ring.length;i++){ring[i]=null;ringCanvas[i]=null;}
            ringAt=0;
            super.onDetachedFromWindow();
        }
        @Override protected void onSizeChanged(int w,int h,int oldW,int oldH) {
            super.onSizeChanged(w,h,oldW,oldH);
            if (w != oldW || h != oldH) {
                hardwareMaterialPending = true;
                invalidateOutline();
                requestSnapshot();
            }
        }
        private void updateCaptureGeometry(View source,int[] sourcePosition) {
            float density=getResources().getDisplayMetrics().density;
            float band=Math.min(getWidth(),getHeight())*bounded(theme.glassEdge,.04f,.30f);
            float margin=Math.max(12f*density,band*bounded(theme.glassBend,0f,2f)+8f*density);
            getLocationInWindow(location);
            float x=location[0]-sourcePosition[0],y=location[1]-sourcePosition[1];
            if(getParent() instanceof ViewGroup&&getParent()==source.getParent()){
                x=getLeft()+getTranslationX()-source.getLeft()-source.getTranslationX();
                y=getTop()+getTranslationY()-source.getTop()-source.getTranslationY();
            }
            float l=x-margin,t=y-margin,r=x+getWidth()+margin,b=y+getHeight()+margin;
            if(Math.abs(captureBounds.left-l)>.1f||Math.abs(captureBounds.top-t)>.1f
                ||Math.abs(captureBounds.right-r)>.1f||Math.abs(captureBounds.bottom-b)>.1f)dirty=true;
            captureBounds.set(l,t,r,b);captureMargin=margin;
        }

        /** Selection is drawn by this material, not by the text/icon containers. */
        void select(View child, boolean animated) {
            if (child == null) return;
            selectedChild = child;
            if (child.getWidth() <= 0 || child.getHeight() <= 0) return;
            selectionRect.set(0, 0, child.getWidth(), child.getHeight());
            offsetDescendantRectToMyCoords(child, selectionRect);
            target.set(selectionRect);
            float inset = 5f * getResources().getDisplayMetrics().density;
            target.inset(Math.min(inset, target.width() * 0.12f),
                    Math.min(inset, target.height() * 0.12f));
            float x = target.centerX(), y = target.centerY();
            float width = Math.max(1f, target.width()), height = Math.max(1f, target.height());
            boolean changed = Math.abs(destination[0] - x) + Math.abs(destination[1] - y)
                    + Math.abs(destination[2] - width) + Math.abs(destination[3] - height) > 0.05f;
            destination[0] = x; destination[1] = y;
            destination[2] = width; destination[3] = height;
            if (!hasSelection || !animated || !theme.style.animations) {
                for (int i = 0; i < 4; i++) { motion[i] = destination[i]; velocity[i] = 0f; }
                hasSelection = true;
                invalidate();
            } else if (changed) startMotion();
        }

        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            super.onLayout(changed, left, top, right, bottom);
            if (selectedChild != null && (changed || !hasSelection)) select(selectedChild, false);
        }

        @Override public boolean dispatchTouchEvent(MotionEvent event) {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) {
                touchX = event.getX(); touchY = event.getY();
                pressureTarget = 1f;
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                pressureTarget = 0f;
            }
            if (action == MotionEvent.ACTION_DOWN && theme.style.haptic)
                performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY);
            if (theme.style.animations) startMotion();
            else { motion[4] = 0f; motion[5] = 0f; motion[6] = 0f; motion[7] = 0f; invalidate(); }
            return super.dispatchTouchEvent(event);
        }

        private void startMotion() {
            if (!isAttachedToWindow()) return;
            if (!motionPosted) {
                motionPosted = true;
                lastMotion = SystemClock.uptimeMillis();
                postOnAnimation(animate);
            }
        }

        private final Runnable animate = new Runnable() {
            @Override public void run() {
                long now = SystemClock.uptimeMillis();
                float dt = bounded((now - lastMotion) / 1000f, 0.001f, 0.032f);
                dt = Math.min(0.035f, dt * bounded(theme.style.animationSpeed, 0.5f, 2f));
                lastMotion = now;
                destination[4] = pressureTarget;
                float density = getResources().getDisplayMetrics().density;
                destination[5] = pressureTarget * 0.026f;
                destination[6] = touchX >= 0f ? bounded((touchX - getWidth() * 0.5f) / Math.max(1f, getWidth() * 0.5f), -1f, 1f)
                        * pressureTarget * 1.25f * density : 0f;
                destination[7] = touchY >= 0f ? bounded((touchY - getHeight() * 0.5f) / Math.max(1f, getHeight() * 0.5f), -1f, 1f)
                        * pressureTarget * 0.7f * density : 0f;
                boolean active = false;
                for (int i = 0; i < motion.length; i++) {
                    float stiffness = i < 4 ? 270f : 340f;
                    float damping = i < 4 ? 28f : 32f;
                    velocity[i] += ((destination[i] - motion[i]) * stiffness - velocity[i] * damping) * dt;
                    motion[i] += velocity[i] * dt;
                    float tolerance = i == 4 || i == 5 ? 0.0005f : 0.06f;
                    if (Math.abs(motion[i] - destination[i]) > tolerance || Math.abs(velocity[i]) > tolerance * 8f) active = true;
                    else { motion[i] = destination[i]; velocity[i] = 0f; }
                }
                invalidateOutline();
                invalidate();
                motionPosted = active && isAttachedToWindow();
                if (motionPosted) postOnAnimation(this);
            }
        };

        /**
         * Phase 1 for the hardware path: record the backdrop before the tree is drawn.
         *
         * The reference implementation does exactly this - record in onPreDraw, replay in
         * onDraw. Recording inside dispatchDraw (the earlier attempt) captured a half-drawn
         * backdrop, because this panel is itself a descendant of the backdrop.
         */
        /** Records the backdrop once per frame, before the tree is drawn. */
        private final android.view.ViewTreeObserver.OnPreDrawListener hwRecorder =
                new android.view.ViewTreeObserver.OnPreDrawListener() {
                    @Override public boolean onPreDraw() {
                        if (!HW_MATERIAL_ENABLED) return true;
                        if (hardware == null || scene == null || !enabled) return true;
                        if (!Panel.this.isAttachedToWindow() || !Panel.this.isShown() || Panel.this.getWidth() <= 0
                                || Panel.this.getHeight() <= 0) return true;
                        /*
                         * Record every frame, exactly like 2.33.3.
                         *
                         * Later versions tried to skip unchanged frames: revision counters, a
                         * geometry signature, a dirty flag, a throttle with catch-up. Each one
                         * added a way for the recorded texture and the real tree to disagree,
                         * and one of them shipped a build whose home page drew half blank. The
                         * unconditional record is a handful of microseconds and cannot go stale.
                         */
                        try {
                            hardware.record(scene, Panel.this);
                            // Attachment can precede layout. Learn the real size and bleed
                            // from the first recording, not from the 0x0 attached view.
                            // Layout or appearance edits update the effect; scrolling never does.
                            if (hardwareMaterialPending) {
                                prepareHardwareUniforms();
                                if (!hardware.shaderReady()) {
                                    Log.w("PocketGlass", "no hw material; using software");
                                    abandonHardware();
                                } else {
                                    hardwareMaterialPending = false;
                                }
                            }
                        } catch (Throwable t) {
                            android.util.Log.e("PocketGlass", "hw record failed: " + t);
                            abandonHardware();
                        }
                        return true;
                    }
                };

        /**
         * Phase 2: replay the recorded backdrop through the material.
         *
         * Drawing the material in onDraw (after the background children) is what keeps the
         * glass on top of the content; the previous dispatchDraw placement mixed the two.
         */
        @Override protected void onDraw(Canvas canvas) {
            /*
             * Never paint into a recording pass.
             *
             * This panel's node references the scene node that is being recorded right now, so
             * drawing it there is recursive node recording. Skipping leaves a transparent hole,
             * which is what the material wants to sample anyway.
             */
            if (GlassHw.isRecording(scene)) return;
            surfaceBounds(surface);
            if (enabled && HW_MATERIAL_ENABLED && hardware != null && hardware.shaderReady()
                    && canvas.isHardwareAccelerated()) {
                try {
                    /*
                     * Clip to the rounded surface before replaying the node.
                     *
                     * The recorded backdrop fills the whole rectangle, so without this the
                     * material is a square slab: the outline only shapes the platform shadow,
                     * it does not clip drawing. The shader's cornerRadius shapes its own
                     * optics, but the pixels outside the corner still land on screen.
                     */
                    float hwRadius = surfaceRadius(surface);
                    int hwSave = canvas.save();
                    try {
                        if (materialClipRadius != hwRadius || !materialClip.equals(surface)) {
                            materialClipRadius = hwRadius;
                            materialClip.set(surface);
                            materialClipPath.reset();
                            materialClipPath.addRoundRect(surface, hwRadius, hwRadius, Path.Direction.CW);
                        }
                        canvas.clipPath(materialClipPath);
                        hardware.draw(canvas);
                    } finally {
                        canvas.restoreToCount(hwSave);
                    }
                    if (!drewOnce) {
                        drewOnce = true;
                        android.util.Log.i("PocketGlass", "hw draw ok: panel="
                                + getWidth() + "x" + getHeight());
                    }
                    return;
                } catch (Throwable t) {
                    android.util.Log.e("PocketGlass", "hw draw failed: " + t);
                    abandonHardware();
                }
            }
            // Software material (or the hardware path just failed): paint it here too, so the
            // panel always has a surface regardless of which path is active.
            if (!enabled) {
                float r = surfaceRadius(surface);
                solid.setColor(theme.surface);
                canvas.drawRoundRect(surface, r, r, solid);
                Paint rim = new Paint(Paint.ANTI_ALIAS_FLAG);
                rim.setStyle(Paint.Style.STROKE);
                rim.setStrokeWidth(Math.max(1f, getResources().getDisplayMetrics().density * 0.75f));
                rim.setColor(theme.line);
                canvas.drawRoundRect(surface, r, r, rim);
                return;
            }
            float radius = surfaceRadius(surface);
            if (painter == null && !gpuFailed) ensurePainter(canvas);
            if (painter == null) {
                solid.setColor(theme.surface);
                canvas.drawRoundRect(surface, radius, radius, solid);
            } else {
                drawMaterial(canvas, surface, radius, false);
                if (!materialLogged) {
                    materialLogged = true;
                    android.util.Log.i("PocketGlass", "material drawn: "
                            + (gpu ? "gpu" : "cpu") + " panel=" + getWidth() + "x" + getHeight());
                }
            }
        }

        @Override protected void dispatchDraw(Canvas canvas) {
            float density = getResources().getDisplayMetrics().density;
            surfaceBounds(surface);
            float radius = surfaceRadius(surface);
            /*
             * Recursion guard, and it is load-bearing.
             *
             * The hardware path records the scene by calling scene.draw(), and this panel is a
             * descendant of that scene. Replaying this panel's own node during that pass would
             * reference the display list currently being built - recursive node recording,
             * which kills the frame.
             *
             * So during the pass this panel draws NOTHING: not its material, not its children.
             * The hole that leaves is exactly right - the recorded texture then holds the page
             * behind the glass, which is what the material wants to refract. The real material
             * and the icons are drawn on screen afterwards.
             */
            if (GlassHw.isRecording(scene)) return;
            if(isCapturing()||(isHardwareAccelerated()&&!canvas.isHardwareAccelerated())){
                solid.setColor(theme.surface);canvas.drawRoundRect(surface,radius,radius,solid);
                super.dispatchDraw(canvas);return;
            }
            /*
             * API 33+: record the backdrop into a RenderNode and let RenderEffect run the
             * material on the GPU. This replaces the entire software capture pipeline for
             * this panel - no bitmap is produced, so the sampler is never started for it.
             */
            /*
             * Hardware material is OFF by default.
             *
             * The RenderNode + RenderEffect path is implemented but has never been confirmed
             * to render on a real device: three attempts produced flat panels, and I cannot
             * compile AGSL in this sandbox to find out why. Rather than ship a fourth guess,
             * it stays behind this flag while the software material - which demonstrably
             * works - remains the default. Flip HW_MATERIAL_ENABLED to true to experiment.
             */
            /*
             * Children only. The material is painted in onDraw, which runs BEFORE
             * dispatchDraw for a FrameLayout - so the glass sits underneath the icons
             * instead of on top of them. The hardware path needs no work here at all.
             */
            /*
             * No second material pass for the selected row.
             *
             * This used to paint an independent optical lens under the active tab: a second
             * drawMaterial() with `selected = true`, which also raised the refraction bend by
             * 15%. The result was two glass surfaces stacked on one bar - the bar's own
             * refraction plus a circular pucker around the selected icon - and nothing in the
             * reference client looks like that. Its selection is a plain accent-tinted icon on
             * the single bar.
             *
             * The animated `motion[]` target is still tracked: the selected title tint and the
             * accessibility state read from it. Only the extra material pass is gone.
             */
            if (!failureRegions.isEmpty()) {
                Theme red = ServerConnections.failureTheme(theme);
                for (View view : failureRegions) {
                    if (view == null || !view.isShown() || !view.getLocalVisibleRect(failureRect)) continue;
                    offsetDescendantRectToMyCoords(view, failureRect);
                    failureBounds.set(failureRect);
                    if (failureBounds.intersect(0, 0, getWidth(), getHeight()))
                        drawMaterial(canvas, failureBounds,
                                Math.min(14 * density, failureBounds.height() / 2), false, red);
                }
            }
            // Content stays sharp: no RenderEffect or shader is applied to this View.
            super.dispatchDraw(canvas);
        }

        /**
         * Decide which material this panel uses. Called from setBackdrop and onAttached.
         *
         * Never latches on an unattached view: isHardwareAccelerated() answers false before a
         * window exists, and treating that as "no hardware material" pinned every panel to a
         * flat fill for the rest of the session.
         */
        private boolean hardwarePath(Canvas canvas) {
            if (!HW_MATERIAL_ENABLED) { hardwareTried = true; hardware = null; return false; }
            if (hardwareTried) return hardware != null;
            if (scene == null || !GlassHw.supported()) {
                hardwareTried = true;
                return false;
            }
            if (!isAttachedToWindow() || !isHardwareAccelerated()) return false;
            hardwareTried = true;
            try {
                hardware = new GlassHw(GlassHw.source(getContext()));
                hardwareMaterialPending = true;
                if (!hardware.compiled()) {
                    releaseHardware();
                    return false;
                }
                return true;
            } catch (Throwable t) {
                // AGSL did not compile here: drop the hardware path entirely so the software
                // material keeps rendering. A half-built hardware object is what produced the
                // flat black panels.
                android.util.Log.w("PocketGlass", "hw material unavailable, using software: " + t);
                releaseHardware();
                return false;
            }
        }

        /**
         * Give up on the hardware material and make the software path usable again.
         *
         * Dropping the GlassHw is not enough: watch() skips the sampler while hardware exists,
         * so a panel that falls back here would have no captured texture and paint a flat
         * rectangle - the exact symptom users reported. Re-joining is mandatory.
         */
        private void abandonHardware() {
            releaseHardware();
            hardwareTried = true;   // do not retry this session; the program did not work
            if (scene != null && isAttachedToWindow()) {
                Sampler.join(this, scene);
                dirty = true;
                postInvalidateOnAnimation();
            }
        }

        private void releaseHardware() {
            if (hardware == null) return;
            ViewTreeObserver tree = getViewTreeObserver();
            if (tree.isAlive()) tree.removeOnPreDrawListener(hwRecorder);
            hardware.release();
            hardware = null;
            drewOnce = false;
        }

        /** Push measured geometry and material, after the padded node has been recorded. */
        private void prepareHardwareUniforms() {
            final float density = getResources().getDisplayMetrics().density;
            opticalBounds(surface);
            final float w = surface.width(), h = surface.height(), left = surface.left;
            final float r = surfaceRadius(surface);
            final boolean frosted = frost || theme.glassFrost > 0.5f;
            final float frostMix = bounded(theme.glassFrost, 0f, 1f);
            // Full-surface diffusion is reserved for the explicit frost mode (player drawer).
            final float fogSigma = Math.max(0f, theme.glassFog) * density;
            final float frostSigma = frosted
                    ? frostAperturePx(Math.min(w, h), density) * (0.6f + 1.5f * frostMix)
                    : 0f;
            hardware.apply(w, h, r, Math.max(fogSigma, frostSigma), () -> {
                android.graphics.RuntimeShader sh = hardware.shader();
                if (sh == null) return;
                final float k = hardware.scale();
                final float bl = hardware.bleed() * k;
                float shortSide = Math.min(w, h) * k;
                float fraction = bounded(0.12f + 1.5f * theme.glassEdge, 0.18f, 0.42f);
                float bevel = Math.min(r * k, Math.min(22f * density * k, shortSide * fraction));
                boolean refracting = !frosted && theme.glassRefract;
                float bend = refracting ? bounded(theme.glassBend, 0f, 2f) : 0f;
                float spread = bend > 0f ? Math.min(4.6f * density * k, bevel * 0.22f) : 0f;
                // Leave space for the outer aperture tap and bilinear sampling, too.
                float maxDisp = Math.max(0f, bl - spread - k);
                sh.setFloatUniform("size", w * k, h * k);
                // The SDF starts at the visible edge. content.eval remains in unshifted
                // node coordinates, so the page behind the animated (including RTL) pill stays put.
                sh.setFloatUniform("bleed", bl + left * k, bl);
                sh.setFloatUniform("cornerRadius", r * k);
                sh.setFloatUniform("bevelWidth", bevel);
                sh.setFloatUniform("refractionAmount", Math.min(bevel * (1.85f * bend), maxDisp));
                sh.setFloatUniform("transmissionSpread", spread);
                sh.setFloatUniform("dispersionMix", bend > 0f ? 0.32f * bounded(theme.glassChroma, 0f, 1f) : 0f);
                sh.setFloatUniform("rimWidth", Math.max(0.65f, 1.05f * density * k));
                sh.setFloatUniform("rimStrength", theme.glassRim
                        ? bounded(theme.glassRimStrength, 0f, 1f) * (1f - 0.55f * frostMix) : 0f);
                sh.setFloatUniform("frostAlpha", frosted ? 0.30f + 0.34f * frostMix : deepTint ? 0.012f : 0.025f);
                float clearDensity = clearDensityOverride >= 0f ? clearDensityOverride
                        : (deepTint ? 0.14f : 0.08f);
                sh.setFloatUniform("density", frosted ? 0.10f : clearDensity);
                sh.setFloatUniform("saturation", frosted ? 1.22f - 0.30f * frostMix : 1.12f);
                sh.setFloatUniform("surfaceSheen", 0.008f,
                        !theme.glassSpecular || frosted ? 0f : deepTint ? 0.075f : 0.12f);
                sh.setFloatUniform("aaWidth", theme.glassEdgeAA ? Math.max(0.6f, 1.25f * k) : 0f);
            });
        }

        private void ensurePainter(Canvas canvas) {
            if (painter == null) {
                if (Build.VERSION.SDK_INT >= 33 && canvas.isHardwareAccelerated()&&!gpuFailed) {
                    try { painter = new LiquidGpu(getContext());gpu=true;gpuCreates++; }
                    catch (RuntimeException ex) { Log.w("PocketGlass", "GPU material unavailable; using CPU material", ex); }
                    catch (LinkageError ex) { Log.w("PocketGlass", "GPU API unavailable; using CPU material", ex); }
                }
                if (painter == null) { cpu = new LiquidCpu(); painter = cpu; gpu = false; cpuFallbacks++; }
                // A rebuilt painter starts optical; re-assert the requested material.
                // Effective frost, not just the panel's own flag: the theme can turn the whole
                // material dense, and the software fallback has to match the shader.
                if (frost || theme.glassFrost > 0.5f) painter.setFrost(true);
                if (diffused) painter.setDiffused(true);
                needsSnapshotBind = true;
            }
            if (needsSnapshotBind && captured != null) {
                try { painter.snapshot(captured, scaleX, scaleY, padding); }
                catch (RuntimeException ex) {
                    Log.w("PocketGlass", "GPU input unavailable; using CPU material", ex);
                    painter.release();
                    cpu = new LiquidCpu(); painter = cpu; gpu = false; gpuFailed = true; cpuFallbacks++;
                    cpu.snapshot(captured, scaleX, scaleY, padding);
                }
                needsSnapshotBind = false;
            }
        }

        private void drawMaterial(Canvas canvas, RectF bounds, float radius, boolean selected) {
            drawMaterial(canvas,bounds,radius,selected,theme);
        }
        private void drawMaterial(Canvas canvas,RectF bounds,float radius,boolean selected,Theme appearance) {
            radius = roundedRadius(radius, bounds.width(), bounds.height());
            if (painter == null || captured == null) {
                solid.setColor(appearance!=theme?appearance.surface:selected?0x18FFFFFF:((theme.bg & 0xFFFFFF)|0xD0000000));
                canvas.drawRoundRect(bounds, radius, radius, solid);
                return;
            }
            try {
                materialDraws++;painter.draw(canvas, bounds, radius, appearance, bounded(motion[4], 0f, 1f), touchX, touchY, selected);
            } catch (RuntimeException ex) {
                if (painter == cpu) return;
                Log.w("PocketGlass", "GPU draw deferred; using CPU material", ex);
                painter.release(); cpu = new LiquidCpu(); painter = cpu; gpu = false; gpuFailed = true; cpuFallbacks++;
                cpu.snapshot(captured, scaleX, scaleY, padding);
                cpu.draw(canvas, bounds, radius, appearance, bounded(motion[4], 0f, 1f), touchX, touchY, selected);
            }
        }
    }

    /**
     * Apparent frost aperture in screen pixels for a surface of the given short side.
     * Shared by the shader path and by the drawer's pre-blur so both land on the same
     * footprint - if they disagree the panel either stays legible or turns to mud.
     */
    static float frostAperturePx(float shortSidePx, float density) {
        float dp = shortSidePx / Math.max(density, 0.5f) * 0.16f;
        return Math.min(26f, Math.max(8f, dp)) * density;
    }

    /** Pixel radius shared by outline, CPU paths and AGSL's rounded-box SDF. */
    static float roundedRadius(float radius, float width, float height) {
        float limit = Math.max(0f, Math.min(width, height) * 0.5f);
        return bounded(radius, 0f, limit);
    }

    static float bounded(float value, float min, float max) {
        if (Float.isNaN(value) || Float.isInfinite(value)) return min;
        return Math.max(min, Math.min(max, value));
    }

    /** Used by wallpaper processing only; this is not the GPU material pipeline. */
    static void blur(Bitmap bitmap, int radius, int passes) {
        LiquidCpu.blur(bitmap, radius, passes);
    }
}
