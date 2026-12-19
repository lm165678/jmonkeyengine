package com.jme3.renderer.deferred;

import com.jme3.asset.AssetManager;
import com.jme3.export.*;
import com.jme3.material.Material;
import com.jme3.math.*;
import com.jme3.post.*;
import com.jme3.renderer.*;
import com.jme3.renderer.framegraph.*;
import com.jme3.texture.Image;
import com.jme3.renderer.gpuscene.HiZPyramid;
import java.io.IOException;

/**
 * Screen-space bounce and reflections for Lighting and PBR. Forward draws
 * reproject previous scene color and depth in the material. Deferred opaque
 * draws trace against the current GBuffer. History misses retain base lighting.
 * Deferred gather, denoising and trace use compute where available, independently
 * of Hi-Z. Use -Djme.ssgi.fragment=true to force the fragment fallback.
 * Both lobes default on. Use a single-sample HDR FPP on a perspective camera.
 * Deferred diffuse GI uses half-resolution targets for gathering and
 * optional denoising only with valid history. Lighting reconstructs
 * it using the receiver depth and normal before applying the material response.
 * Deferred SSR traces at half resolution and resolves in Lighting. Optional reflection
 * and diffuse histories each use two alternating half-size buffers for single-batch views.
 * Both histories default on. Reprojection uses camera matrices, previous depth and
 * existing GBuffer velocity when available. Large displacements reject history.
 * Multi-batch views use spatial reconstruction to avoid mixing unrelated surfaces.
 * The first frame and missing hits retain the existing lighting.
 * Configure one instance per view on the render thread. History belongs to FPP.
 * <pre>{@code
 * // 第一步：选择延迟渲染，或改为 RenderPath.Forward。创建单采样 HDR 后处理。
 * viewPort.setRenderPath(RenderPath.TiledDeferredGPU);
 * FilterPostProcessor fpp = new FilterPostProcessor(assetManager);
 * fpp.setFrameBufferFormat(Image.Format.RGBA16F);
 * fpp.setNumSamples(1);
 * // 第二步：仅启用反射。重新打开 Diffuse GI 即可同时使用两项。
 * SSGIFilter gi = new SSGIFilter();
 * gi.setDiffuseGI(false);
 * // 可选：用上一帧的线性深度跳过空区，无需深度预绘制。传 false 恢复普通步进。
 * gi.setHiZEnabled(true);
 * // 大半径下可增加延迟漫反射降噪次数，默认 1，设为 0 仅保留上采样。
 * gi.setDiffuseDenoisePasses(2);
 * // 时间累积默认开启。可在渲染线程分别传 false 关闭并释放对应历史。
 * gi.setTemporalDiffuse(true);
 * gi.setTemporalReflections(true);
 * fpp.addFilter(gi);
 * viewPort.addProcessor(fpp);
 * // 第三步：在渲染线程调用 gi.setEnabled(false) 恢复原光照。
 * }</pre>
 */
public final class SSGIFilter extends FrameGraphFilter {
    private boolean hiZ;
    private boolean temporalDiffuse = true;
    private boolean temporalReflections = true;
    private final transient History diffuseHistory = new History();
    private final transient History reflectionHistory = new History();

    // Per-view ping-pong. Only publish a completed draw. Multiple batches
    // have unrelated GBuffer surfaces and must never share a history.
    static final class History {
        private RenderTarget previous;
        private RenderTarget next;
        private boolean written;

        ResourceHandle<RenderTarget> target(FrameGraph graph, String name, SSGIFilter owner, boolean enabled) {
            if (!enabled) {
                release();
                return graph.createResource(name, HALF);
            }
            if (next == null) {
                next = HALF.create(owner.renderer, owner.width, owner.height);
            }
            return graph.importResource(name, RenderTarget.class, () -> next);
        }

        boolean valid() {
            return previous != null;
        }

        void bind(Renderer renderer, com.jme3.shader.Shader shader, int unit) {
            DeferredProbeGiPass.texture(renderer, shader, "PreviousTrace", unit, previous.getColorTexture(0));
        }

        void complete() {
            written = next != null;
        }

        void publish() {
            if (!written) {
                release();
                return;
            }
            RenderTarget swap = previous;
            previous = next;
            next = swap;
            written = false;
        }

        void release() {
            if (previous != null) {
                HALF.destroy(previous);
                previous = null;
            }
            if (next != null) {
                HALF.destroy(next);
                next = null;
            }
            written = false;
        }
    }

    private static final RenderTargetDefinition HALF = new RenderTargetDefinition(
            0.5f, 1, null, Image.Format.RGBA16F);
    private transient HiZPyramid pyramid;
    private transient AssetManager assets;
    private transient boolean requested;
    private boolean diffuse = true;
    private boolean specular = true;
    private int denoisePasses = 1;
    private float radius = 2f;
    private float intensity = 1f;
    private float distance = 50f;
    private int steps = 32;
    private transient ViewPort view;
    private transient RenderManager manager;
    private transient Renderer renderer;
    private transient int width;
    private transient int height;
    private transient Material copy;
    private transient RenderTargetDefinition definition;
    private transient RenderTarget history;
    private transient Matrix4f previous;
    private transient Matrix4f previousInverse;
    private transient Matrix4f current;

    public SSGIFilter() {
        super("SSGI");
    }

    /** Optional deferred SSR history traversal. Off by default, requires two spare samplers. */
    public void setHiZEnabled(boolean enabled) {
        hiZ = enabled;
        if (!enabled) {
            releasePyramid();
        }
    }

    public boolean isHiZEnabled() {
        return hiZ;
    }

    /** Enables depth-validated accumulation of SSR hits. On by default. */
    public void setTemporalReflections(boolean value) {
        temporalReflections = value;
        if (!value) {
            reflectionHistory.release();
        }
    }

    public boolean isTemporalReflections() {
        return temporalReflections;
    }

    /** Enables temporal reuse before deferred diffuse denoising. Defaults to true. */
    public void setTemporalDiffuse(boolean value) {
        temporalDiffuse = value;
        if (!value) {
            diffuseHistory.release();
        }
    }

    public boolean isTemporalDiffuse() {
        return temporalDiffuse;
    }

    History history(boolean trace) {
        return trace ? reflectionHistory : diffuseHistory;
    }

    ResourceHandle<RenderTarget> historyTarget(FrameGraph graph, String name, boolean singleBatch, boolean trace) {
        boolean enabled = singleBatch && (trace ? temporalReflections : temporalDiffuse);
        return history(trace).target(graph, name, this, enabled);
    }

    public boolean isDiffuseGI() {
        return diffuse;
    }

    public boolean isSpecularGI() {
        return specular;
    }

    public void setDiffuseGI(boolean value) {
        diffuse = value;
        if (!value) {
            diffuseHistory.release();
        }
        setEnabled(enabled);
    }

    public void setSpecularGI(boolean value) {
        specular = value;
        if (!value) {
            reflectionHistory.release();
            releasePyramid();
        }
        setEnabled(enabled);
    }

    /** Sets zero to three guided deferred diffuse passes. Defaults to one. */
    public void setDiffuseDenoisePasses(int count) {
        denoisePasses = Math.max(0, Math.min(3, count));
    }

    public int getDiffuseDenoisePasses() {
        return denoisePasses;
    }

    public void setRadius(float value) {
        radius = positive(value);
    }

    /** Nonnegative finite gain, default one. Feedback is bounded per receiver. */
    public void setIntensity(float value) {
        if (!Float.isFinite(value) || value < 0f) {
            throw new IllegalArgumentException("Invalid intensity");
        }
        intensity = value;
    }

    public void setMaxDistance(float value) {
        distance = positive(value);
    }

    public void setMaxSteps(int value) {
        steps = Math.max(1, Math.min(128, value));
    }

    private static float positive(float value) {
        if (!Float.isFinite(value) || value <= 0f) {
            throw new IllegalArgumentException("Expected a positive distance");
        }
        return value;
    }

    @Override
    public void setEnabled(boolean value) {
        if (!value || !(diffuse || specular)) {
            release();
        }
        previous = null;
        super.setEnabled(value);
    }

    @Override
    protected boolean isPipelineActive() {
        if (view == null) {
            return diffuse || specular;
        }
        SdfGiLighting lighting = view.getSdfGiLighting();
        boolean supported = (diffuse || specular) && !view.isEnvironmentCapture()
                && renderer.getCaps().contains(Caps.GLSL330)
                && !view.getCamera().isParallelProjection() && processor.getNumSamples() <= 1
                && (lighting == null || lighting.getDebugMode() == 0);
        if (!supported) {
            previous = null;
        }
        return supported;
    }

    @Override
    public int getPipelineOrder() {
        return -100;
    }

    @Override
    protected boolean isRequiresDepthTexture() {
        return isEnabled() && (diffuse || specular);
    }

    @Override
    protected void initFilter(AssetManager assets, RenderManager manager, ViewPort vp, int w, int h) {
        release();
        this.assets = assets;
        this.manager = manager;
        view = vp;
        renderer = manager.getRenderer();
        width = w;
        height = h;
        copy = new Material(assets, "Common/MatDefs/Post/SsgiHistory.j3md");
        definition = new RenderTargetDefinition(1f, 1, null, Image.Format.RGBA16F);
    }

    static SSGIFilter active(ViewPort vp) {
        for (SceneProcessor stage : vp.getProcessors().getArray()) {
            if (stage instanceof FilterPostProcessor) {
                FilterPostProcessor fpp = (FilterPostProcessor) stage;
                if (fpp.getNumSamples() > 1) {
                    continue;
                }
                SSGIFilter gi = fpp.getFilter(SSGIFilter.class);
                if (gi != null && gi.view == vp && gi.isEnabled() && gi.isPipelineActive()) {
                    return gi;
                }
            }
        }
        return null;
    }

    boolean useCompute() {
        var caps = renderer.getCaps();
        return caps.contains(Caps.GLSL430) && (caps.contains(Caps.ComputeShader) || caps.contains(Caps.OpenGL43))
                && !Boolean.getBoolean("jme.ssgi.fragment");
    }

    int forwardMode() {
        return previous == null ? 0 : (diffuse ? 1 : 0) | (specular ? 2 : 0);
    }

    Matrix4f previousInverse() {
        if (previousInverse == null) {
            previousInverse = previous.invert();
        }
        return previousInverse;
    }

    int mode(int attachments, int availableUnits) {
        int reflectionUnits = availableUnits - (diffuse ? 1 : 0);
        boolean reflections = specular && reflectionUnits >= 2
                && renderer.getLimits().get(Limits.FrameBufferMrtAttachments) > attachments;
        boolean accelerate = reflections && hiZ && reflectionUnits >= 4 && Math.max(width, height) > 8;
        requested |= accelerate;
        if (previous == null || availableUnits < 1) {
            return 0;
        }
        return (diffuse ? 1 : 0) | (reflections ? 2 : 0) | (accelerate && pyramid != null ? 4 : 0);
    }

    void bindPyramid(com.jme3.shader.Shader shader, int unit) {
        DeferredProbeGiPass.texture(renderer, shader, "SsgiMin4", unit, pyramid.level(2));
        DeferredProbeGiPass.texture(renderer, shader, "SsgiMin16", unit + 1, pyramid.level(4));
    }

    void prepare(Camera camera) {
        current = camera.getViewProjectionMatrix().clone();
        Matrix4f projection = camera.getProjectionMatrix();
        copy.setVector2("Projection", new Vector2f(projection.m22, projection.m23));
    }

    void bind(com.jme3.shader.Shader shader, int unit) {
        DeferredProbeGiPass.texture(renderer, shader, "SsgiHistory", unit, history.getColorTexture(0));
        DeferredRenderContext.uniform(shader, "SsgiPrevious", com.jme3.shader.VarType.Matrix4, previous);
        DeferredRenderContext.uniform(shader, "SsgiSettings", com.jme3.shader.VarType.Vector4,
                new Vector4f(radius, intensity, distance, steps));
    }

    @Override
    protected ResourceHandle<RenderTarget> build(FilterGraphContext context, ResourceHandle<RenderTarget> input) {
        if (active(view) != this) {
            previous = null;
            return input;
        }
        if (current == null) {
            prepare(view.getCamera());
        }
        if (history == null) {
            history = definition.create(renderer, width, height);
        }
        var target = context.getGraph().importResource(context.name("History"), RenderTarget.class, () -> history);
        context.draw("Capture", copy, input, target).sideEffect();
        context.getGraph().addPass(context.name("Publish"), pass -> {
            if (requested && current != null) {
                if (pyramid == null) {
                    pyramid = new HiZPyramid(assets, history.getColorTexture(0));
                }
                var saved = renderer.getCurrentFrameBuffer();
                try {
                    pyramid.reduce(manager);
                } finally {
                    renderer.setFrameBuffer(saved);
                    manager.setCamera(view.getCamera(), false, width, height);
                }
            } else {
                releasePyramid();
            }
            requested = false;
            diffuseHistory.publish();
            reflectionHistory.publish();
            previousInverse = null;
            previous = current;
            current = null;
        }).read(target).sideEffect();
        return input;
    }

    private void releasePyramid() {
        requested = false;
        if (pyramid != null) {
            pyramid.close();
            pyramid = null;
        }
    }

    private void release() {
        diffuseHistory.release();
        reflectionHistory.release();
        releasePyramid();
        if (history != null) {
            definition.destroy(history);
            history = null;
        }
        previous = null;
        current = null;
    }

    @Override
    protected void cleanUpFilter(Renderer renderer) {
        release();
        manager = null;
        view = null;
    }

    @Override
    public void write(JmeExporter exporter) throws IOException {
        super.write(exporter);
        var out = exporter.getCapsule(this);
        out.write(temporalDiffuse, "temporalDiffuse", true);
        out.write(temporalReflections, "temporalReflections", true);
        out.write(hiZ, "hiZ", false);
        out.write(diffuse, "diffuseGI", true);
        out.write(specular, "specularGI", true);
        out.write(denoisePasses, "diffuseDenoisePasses", 1);
        out.write(radius, "radius", 2f);
        out.write(intensity, "intensity", 1f);
        out.write(distance, "maxDistance", 50f);
        out.write(steps, "maxSteps", 32);
    }

    @Override
    public void read(JmeImporter importer) throws IOException {
        super.read(importer);
        var in = importer.getCapsule(this);
        temporalDiffuse = in.readBoolean("temporalDiffuse", true);
        temporalReflections = in.readBoolean("temporalReflections", true);
        hiZ = in.readBoolean("hiZ", false);
        diffuse = in.readBoolean("diffuseGI", true);
        specular = in.readBoolean("specularGI", true);
        setDiffuseDenoisePasses(in.readInt("diffuseDenoisePasses", 1));
        setRadius(in.readFloat("radius", 2f));
        setIntensity(in.readFloat("intensity", 1f));
        setMaxDistance(in.readFloat("maxDistance", 50f));
        setMaxSteps(in.readInt("maxSteps", 32));
    }
}
