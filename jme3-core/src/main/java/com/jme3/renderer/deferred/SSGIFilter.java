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
 * Both lobes default on. Use a single-sample HDR FPP on a perspective camera.
 * Deferred diffuse GI uses half-resolution transient targets for gathering and
 * optional denoising only with valid history. Lighting reconstructs
 * it using the receiver depth and normal before applying the material response.
 * Deferred SSR traces at half resolution and resolves in Lighting. Optional reflection
 * history uses two alternating half-size buffers for single-batch views.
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
 * // 可选：在渲染线程打开反射历史累积，传 false 恢复默认并释放历史。
 * gi.setTemporalReflections(true);
 * fpp.addFilter(gi);
 * viewPort.addProcessor(fpp);
 * // 第三步：在渲染线程调用 gi.setEnabled(false) 恢复原光照。
 * }</pre>
 */
public final class SSGIFilter extends FrameGraphFilter {
    private boolean hiZ;
    private boolean temporalReflections;
    private transient RenderTarget priorTrace;
    private transient RenderTarget nextTrace;
    private transient boolean traceWritten;
    private static final RenderTargetDefinition TRACE = new RenderTargetDefinition(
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

    /** Enables depth-validated accumulation of SSR hits. Off by default. */
    public void setTemporalReflections(boolean value) {
        temporalReflections = value;
        if (!value) {
            releaseTrace();
        }
    }

    public boolean isTemporalReflections() {
        return temporalReflections;
    }

    ResourceHandle<RenderTarget> traceTarget(FrameGraph graph, String name, boolean singleBatch) {
        if (!temporalReflections || !singleBatch) {
            releaseTrace();
            return graph.createResource(name, TRACE);
        }
        if (nextTrace == null) {
            nextTrace = TRACE.create(renderer, width, height);
        }
        return graph.importResource(name, RenderTarget.class, () -> nextTrace);
    }

    boolean hasTraceHistory() {
        return priorTrace != null;
    }

    void bindTraceHistory(com.jme3.shader.Shader shader, int unit) {
        DeferredProbeGiPass.texture(renderer, shader, "PreviousTrace", unit, priorTrace.getColorTexture(0));
    }

    void traceComplete() {
        traceWritten = nextTrace != null;
    }

    private void releaseTrace() {
        if (priorTrace != null) {
            TRACE.destroy(priorTrace);
            priorTrace = null;
        }
        if (nextTrace != null) {
            TRACE.destroy(nextTrace);
            nextTrace = null;
        }
        traceWritten = false;
    }

    public boolean isDiffuseGI() {
        return diffuse;
    }

    public boolean isSpecularGI() {
        return specular;
    }

    public void setDiffuseGI(boolean value) {
        diffuse = value;
        setEnabled(enabled);
    }

    public void setSpecularGI(boolean value) {
        specular = value;
        if (!value) {
            releaseTrace();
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
            if (traceWritten && current != null) {
                RenderTarget swap = priorTrace;
                priorTrace = nextTrace;
                nextTrace = swap;
                traceWritten = false;
            } else {
                releaseTrace();
            }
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
        releaseTrace();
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
        out.write(temporalReflections, "temporalReflections", false);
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
        temporalReflections = in.readBoolean("temporalReflections", false);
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
