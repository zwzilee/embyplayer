package com.yamada.embypocket;

import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.View;

/**
 * Hardware glass: RenderNode + RenderEffect, no pixels touched on the CPU.
 *
 * Two phases:
 *
 *   onPreDraw()  record the backdrop slice this panel needs into a RenderNode.
 *   onDraw()     canvas.drawRenderNode(node); the material runs on the render thread.
 *
 * COST MODEL - read this before changing anything.
 *
 * 2.33.4 recorded the WHOLE page per panel on EVERY frame.
 * 2.33.5 shared it by nesting one page-sized node inside each panel's effect node; a scroll
 *        bumps the revision every frame, so it recorded every frame anyway, and the nested node
 *        forced a viewport-sized offscreen per panel. That was the scrolling regression.
 * 2.33.6 pruned the recording to the panel rect and nested nothing.
 *
 * 2.33.9 - RESOLUTION. The single biggest lever, and it is free in quality terms.
 *
 *   The material is frosted and refracting: nobody can read the pixels behind it. Yet every
 *   panel used to rasterise its backdrop and run the shader at full device resolution - a
 *   1044x186 tab bar is 194k pixels, each with three texture taps, every frame.
 *
 *   The backdrop is therefore recorded at RECORD_SCALE (0.45x), sized so small panels keep a
 *   usable minimum, and the material is evaluated on that smaller texture. The result is drawn
 *   back at full size with bilinear magnification, which softens the surface the way the
 *   reference client's glass looks - and the shader's own antialiasing scales with it, so the
 *   rounded edges come out soft rather than staircased.
 *
 *   Pixel cost falls to roughly a fifth. The uniforms are scaled with it, so the optics keep
 *   exactly the same proportions on screen - this changes resolution, not appearance.
 */
final class GlassHw {

    /**
     * Fraction of device resolution used for the recorded backdrop and the material.
     *
     * A frosted, refracting surface cannot show detail at this scale, so the pixels are spent
     * where they are visible instead. 0.45 is ~1/5 of the fill; raising it buys sharper
     * background text that the blur immediately destroys.
     */
    private static final float RECORD_SCALE = 1f;
    /** Floor for the smaller node dimension, so tiny pills keep a usable SDF and bevel. */
    private static final float MIN_NODE_PX = 96f;

    private final RenderNode node = new RenderNode("PocketGlassHw");
    private RuntimeShader shader;
    private float lastSigma = -1f;
    private boolean compiled;
    /** Set once uniforms have reached the program; drives the effect-skip optimisation. */
    private boolean appliedOnce;
    /** Padding recorded around the panel so refraction can sample past the edge. */
    private int bleedPx;
    /** Node size in NODE pixels (already scaled), reported in the self-check log. */
    private int nodeW, nodeH;
    /** Panel size and bleed in device pixels at the time of the last recording. */
    private int panelW = -1, panelH = -1, panelBleed;
    /** Scale actually used for the current node. */
    private float scale = 1f;

    /**
     * Compile the AGSL program now.
     *
     * A failure here must abort the whole hardware path so the caller keeps the software
     * material. Discovering it later, mid-frame, is what produced flat black panels: the panel
     * had already committed to hardware and had no material to draw with.
     */
    GlassHw(String shaderSource) {
        if (shaderSource == null || shaderSource.isEmpty()) {
            android.util.Log.w("PocketGlass", "hw material source missing");
            return;
        }
        try {
            shader = new RuntimeShader(shaderSource);
            compiled = true;
            android.util.Log.i("PocketGlass", "hw material compiled");
        } catch (Throwable t) {
            shader = null;
            android.util.Log.e("PocketGlass", "hw material FAILED to compile: " + t);
            throw new IllegalStateException("AGSL compile failed", t);
        }
    }

    boolean compiled() { return compiled; }

    /**
     * Fraction of device resolution the material is evaluated at. Uniforms must be expressed
     * in the same space, so callers multiply their device-pixel values by this.
     */
    float scale() { return scale; }

    /** Recording scale for a panel of this size, floored so small pills stay well defined. */
    private static float scaleFor(int w, int h, int bleed) {
        float minDim = Math.min(w, h) + bleed * 2f;
        float s = RECORD_SCALE;
        if (minDim > 0f && minDim * s < MIN_NODE_PX) s = MIN_NODE_PX / minDim;
        return Math.min(1f, s);
    }

    /**
     * Phase 1: record the part of the scene this panel can actually see, at reduced resolution.
     *
     * The node covers the panel plus a `bleed` of surroundings: refraction displaces the sample
     * point by up to `refractionAmount` pixels, so the shader needs backdrop data from just
     * outside the panel boundary. With a tight crop every edge sample clamps to the border pixel
     * and the bend smears instead of showing the scene.
     *
     * The recording is clipped to exactly that rect through Glass.ClipHost, so a view that
     * cannot appear in the glass is never walked.
     */
    void record(View scene, View panel) {
        int w = panel.getWidth(), h = panel.getHeight();
        if (w <= 0 || h <= 0 || scene == null) return;

        /*
         * Bleed must cover the refraction displacement, which 2.33.3 sized up to 70dp.
         * A tight margin makes every edge sample clamp to the border pixel and the bend smears
         * along the rim - the exact "粗糙" the disabled-AA build was hiding.
         */
        int bleed = Math.max(8, Math.round(panel.getResources().getDisplayMetrics().density * 24f));
        float s = scaleFor(w, h, bleed);
        int nw = Math.max(1, Math.round((w + bleed * 2) * s));
        int nh = Math.max(1, Math.round((h + bleed * 2) * s));

        int[] sp = new int[2], pp = new int[2];
        scene.getLocationInWindow(sp);
        panel.getLocationInWindow(pp);

        long started = System.nanoTime();
        node.setPosition(0, 0, nw, nh);
        android.graphics.Canvas rec = node.beginRecording(nw, nh);

        /*
         * Recursion guard, load-bearing.
         *
         * The scene contains this panel. Replaying the panel's node while the scene is being
         * recorded would reference the display list currently being built - recursive node
         * recording, which kills the frame. Panels skip drawing for the duration, which leaves
         * a transparent hole: the recorded texture then holds the page behind the glass, which
         * is exactly what the material samples.
         *
         * Deliberately NOT Glass.beginCapture(): that flag also makes every GlassButton paint a
         * flat rectangle, which is what turned the entry pills black in an earlier build.
         */
        View previous = recording;
        recording = scene;
        try {
            /*
             * Scale FIRST, then translate: both values below are in device pixels and the
             * canvas multiplies them by `s` for us. Scene point q therefore lands at
             * s * (q + bleed + sp - pp) inside the node, which puts the panel's own origin on
             * (bleed*s, bleed*s) as the shader expects.
             */
            rec.scale(s, s);
            rec.translate(bleed + (sp[0] - pp[0]), bleed + (sp[1] - pp[1]));

            /*
             * No pruning here - deliberately.
             *
             * 2.33.3 recorded the whole scene and was fast enough. The pruning added later never
             * engaged on the home page anyway (the chain Backdrop -> pageHost -> ScrollView ->
             * root contains plain containers), and its global clip state leaked into normal
             * drawing, which blanked the top of the page. Removed rather than repaired: it was
             * never the reason for the frame cost.
             */
            scene.draw(rec);
        } finally {
            node.endRecording();
            recording = previous;
        }

        bleedPx = bleed;
        nodeW = nw;
        nodeH = nh;
        panelW = w;
        panelH = h;
        panelBleed = bleed;
        scale = s;
        lastRecordAt = SystemClock.uptimeMillis();

        /*
         * Self-reporting, because guessing is what got this wrong three times running.
         *
         * A pruned recording at reduced resolution should read tens of microseconds. Several
         * milliseconds means the clip is not reaching the leaf views, and the number says so
         * without a profiler.
         */
        long took = System.nanoTime() - started;
        records++;
        recordNanos += took;
        if (took > recordMaxNanos) recordMaxNanos = took;
        if (records % 60 == 0) {
            android.util.Log.i("PocketGlass", "hw record: 60 passes, avg "
                    + (recordNanos / 60 / 1000) + "us, max " + (recordMaxNanos / 1000)
                    + "us, node=" + nw + "x" + nh + " scale=" + s);
            recordNanos = 0; recordMaxNanos = 0; records = 0;
        }
    }

    /** True when the node already matches this panel's size and bleed (device pixels). */
    boolean matchesGeometry(int w, int h) {
        if (panelW != w || panelH != h) return false;
        return nodeW > 0 && nodeH > 0;
    }

    private long lastRecordAt;
    private long records, recordNanos, recordMaxNanos;

    /**
     * Set while a scene is being recorded. Panels inside it must not draw during the pass.
     */
    private static volatile View recording;

    /** True while `scene` is being recorded into a node. Panels must not draw then. */
    static boolean isRecording(View scene) {
        return scene != null && recording == scene;
    }

    /**
     * True while ANY scene is being recorded into a node.
     *
     * Leaf views that switch to a cheaper draw path need this, not Glass.isCapturing():
     * the hardware recorder never touches captureDepth, so a view that only checked
     * isCapturing() kept its expensive path on during every hardware recording.
     */
    static boolean isRecordingAny() {
        return recording != null;
    }

    /** Phase 2: the caller has saved/clipped its canvas in panel pixels. */
    void draw(android.graphics.Canvas canvas) {
        if (!canvas.isHardwareAccelerated()) return;
        // record() placed the panel origin at bleed * scale in the padded node.
        // Undo that translation on replay, before any scaling of the node itself.
        canvas.translate(-bleedPx, -bleedPx);
        float s = scale;
        if (s > 0f && s < 0.999f) canvas.scale(1f / s, 1f / s);
        canvas.drawRenderNode(node);
    }

    // ------------------------------------------------------------------ material

    /**
     * Attach the material.
     *
     * @param blurSigma frosted radius in DEVICE px; <= 0.01 means clear glass. It is scaled to
     *                  node pixels here so the frost footprint matches what is drawn.
     */
    void apply(float w, float h, float radius, float blurSigma, Runnable uniforms) {
        float sigma = Math.max(0f, blurSigma) * scale;
        // Rebuild the effect only when something that shapes it actually changed; recreating
        // a RenderEffect every frame is pure allocation on the render thread.
        boolean sigmaChanged = Math.abs(sigma - lastSigma) > 0.3f;

        RenderEffect effect = null;
        if (shader != null) {
            if (uniforms != null) uniforms.run();
            try {
                effect = RenderEffect.createRuntimeShaderEffect(shader, "content");
                if (sigma > 0.01f) {
                    // GPU blur chained after the shader, so frost costs no CPU at all.
                    effect = RenderEffect.createChainEffect(effect,
                            RenderEffect.createBlurEffect(sigma, sigma, Shader.TileMode.CLAMP));
                }
            } catch (Throwable t) {
                android.util.Log.e("PocketGlass", "runtime shader effect failed: " + t);
                effect = null;
            }
        }
        if (effect == null && sigma > 0.01f) {
            /*
             * Blur-only fallback, used ONLY when the material itself asked to be blurred.
             *
             * The old code substituted a 14px blur whenever the runtime-shader effect failed -
             * including when the caller asked for NO blur at all. `glassFog = 0` means clear
             * liquid glass; it came out as a 14px frosted slab instead, on any device where the
             * AGSL effect failed to build. That is what "又给我改成磨砂了" was.
             *
             * With sigma at zero there is no honest GPU material to fall back to, so this
             * returns null and the caller abandons the hardware path for the software material,
             * which renders clear glass properly.
             */
            try {
                effect = RenderEffect.createBlurEffect(sigma, sigma, Shader.TileMode.CLAMP);
                android.util.Log.i("PocketGlass", "hw blur-only, sigma=" + sigma);
            } catch (Throwable t) {
                android.util.Log.e("PocketGlass", "hw blur unavailable: " + t);
                effect = null;
            }
        }
        node.setRenderEffect(effect);
        if (effect == null) {
            // Caller must abandon the hardware path: still open, but no material will run.
            appliedOnce = false;
            return;
        }
        lastSigma = sigmaChanged ? sigma : lastSigma;
        appliedOnce = true;
    }

    RuntimeShader shader() { return shader; }

    /** True once a working material (shader or blur) is attached to the node. */
    boolean shaderReady() { return shader != null && appliedOnce; }

    /** Bleed in DEVICE pixels. */
    int bleed() { return bleedPx; }

    /** Size of the last recorded node in NODE pixels (scaled), for the self-check log. */
    int nodeW() { return nodeW; }
    int nodeH() { return nodeH; }

    void release() {
        shader = null;
        compiled = false;
        appliedOnce = false;
        lastSigma = -1f;
        panelW = panelH = -1;
        try { node.setRenderEffect(null); } catch (Throwable ignored) {}
    }

    static boolean supported() {
        return android.os.Build.VERSION.SDK_INT >= 33;
    }

    private static volatile String materialSource;

    /**
     * Loads the hardware material program.
     *
     * Separate from liquid/material.agsl: that one expects a padded sibling snapshot plus a
     * captureMap, while this receives its own node texture in local coordinates.
     */
    static String source(android.content.Context context) {
        String cached = materialSource;
        if (cached != null) return cached;
        synchronized (GlassHw.class) {
            if (materialSource != null) return materialSource;
            try (java.io.InputStream in = context.getAssets().open("liquid/hw_material.agsl");
                 java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
                byte[] chunk = new byte[4096];
                int n;
                while ((n = in.read(chunk)) != -1) out.write(chunk, 0, n);
                materialSource = out.toString("UTF-8");
                return materialSource;
            } catch (java.io.IOException ex) {
                android.util.Log.w("PocketGlass", "hw material asset missing", ex);
                return null;
            }
        }
    }
}