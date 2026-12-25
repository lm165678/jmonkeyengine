package com.jme3.renderer.deferred;

import com.jme3.asset.AssetManager;
import com.jme3.export.JmeExporter;
import com.jme3.export.JmeImporter;
import com.jme3.post.FilterGraphContext;
import com.jme3.post.FilterPostProcessor;
import com.jme3.post.FrameGraphFilter;
import com.jme3.post.SceneProcessor;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.ViewPort;
import com.jme3.renderer.framegraph.RenderTarget;
import com.jme3.renderer.framegraph.ResourceHandle;
import java.io.IOException;

/**
 * Contact rays use the current deferred batch or the previous depth for
 * Forward materials. Forward requests depth on first use and falls back
 * to managed shadows until valid history is available. The filter
 * gates direct light evaluation in Lighting, without a separate color pass.
 * Valid hits retain their strength up to the viewport edge. The last visible
 * surface can close a grazing contact within one step. Fully hidden casters
 * still need a shadow map. Each ray step filters the hit confidence of four
 * neighboring depth pixels, with continuous transitions at the bias and
 * thickness boundaries. Depth is not interpolated across silhouettes.
 * Deferred perspective rays start at the source depth pixel without a
 * world-position reconstruction/projection round trip.
 * Deferred comparisons fade when perspective depth precision is insufficient
 * for the configured thickness. This softens subpixel contacts without a
 * separate temporal history; moving or off-screen casters can still change
 * screen-space visibility. Non-receivers retain normal lighting. Defaults
 * are 0.5 world units, 0.1 depth thickness, 12 steps and full strength.
 * Configure on the render thread. No shadow map or SSGI is required.
 * <pre>{@code
 * // 第一步：选择延迟渲染或 RenderPath.Forward，将接触阴影加入后处理链。
 * // Forward 在无 SSGI 时按需保存上一帧深度，历史就绪前保留原阴影。
 * viewPort.setRenderPath(com.jme3.renderer.RenderPath.TiledDeferredGPU);
 * FilterPostProcessor fpp = new FilterPostProcessor(assetManager);
 * ScreenSpaceShadowFilter shadows = new ScreenSpaceShadowFilter();
 * fpp.addFilter(shadows);
 * viewPort.addProcessor(fpp);
 * // 第二步：指定接收面，并仅开启需要投射短阴影的光源。
 * floor.setShadowMode(com.jme3.renderer.queue.RenderQueue.ShadowMode.Receive);
 * sun.setContactShadows(true);
 * // 第三步：用 shadows.setEnabled(false) 恢复所有灯原有的直接光照。
 * }</pre>
 */
public final class ScreenSpaceShadowFilter extends FrameGraphFilter {
    private transient ViewPort view;
    private transient RenderManager manager;
    // Forward draws request history after FPP has selected this frame's output.
    // Only capture once preFrame has secured a readable depth attachment.
    private transient boolean demand;
    private transient boolean armed;
    private transient com.jme3.material.Material capture;
    private transient RenderTarget depth;
    private transient com.jme3.math.Matrix4f previous;
    private static final com.jme3.renderer.framegraph.RenderTargetDefinition DEPTH =
            new com.jme3.renderer.framegraph.RenderTargetDefinition(1f, 1, null, com.jme3.texture.Image.Format.R32F);
    private float length = 0.5f;
    private float thickness = 0.1f;
    private float strength = 1f;
    private int steps = 12;

    public ScreenSpaceShadowFilter() {
        super("Screen Space Shadow");
    }

    public float getLength() {
        return length;
    }

    public void setLength(float value) {
        length = positive(value);
    }

    public float getThickness() {
        return thickness;
    }

    public void setThickness(float value) {
        thickness = positive(value);
    }

    public float getStrength() {
        return strength;
    }

    public void setStrength(float value) {
        if (!(value >= 0f && value <= 1f)) {
            throw new IllegalArgumentException("Contact strength must be in [0,1]");
        }
        strength = value;
    }

    public int getSteps() {
        return steps;
    }

    public void setSteps(int count) {
        steps = Math.min(64, Math.max(1, count));
    }

    private static float positive(float value) {
        if (!Float.isFinite(value) || value <= 0f) {
            throw new IllegalArgumentException("Expected a positive distance");
        }
        return value;
    }

    static ScreenSpaceShadowFilter active(ViewPort view) {
        if (view.isEnvironmentCapture() || view.getCamera().isParallelProjection()) {
            return null;
        }
        for (SceneProcessor stage : view.getProcessors().getArray()) {
            if (stage instanceof FilterPostProcessor) {
                ScreenSpaceShadowFilter filter = ((FilterPostProcessor) stage).getFilter(ScreenSpaceShadowFilter.class);
                if (filter != null && filter.isEnabled() && filter.strength > 0f) {
                    return filter;
                }
            }
        }
        return null;
    }

    @Override
    protected boolean isPipelineActive() {
        if (view == null || processor.getNumSamples() > 1 || active(view) != this || SSGIFilter.active(view) != null) {
            if (depth != null) {
                releaseDepth();
            }
            return false;
        }
        return demand || armed;
    }

    @Override
    protected void initFilter(AssetManager assets, RenderManager manager, ViewPort vp, int width, int height) {
        releaseDepth();
        this.manager = manager;
        view = vp;
        capture = new com.jme3.material.Material(assets, "Common/MatDefs/Post/SsgiHistory.j3md");
        capture.setBoolean("DepthOnly", true);
    }

    @Override
    protected void preFrame(float tpf) {
        armed = true;
        demand = false;
    }

    boolean requestDepth() {
        demand = true;
        return armed && previous != null;
    }

    com.jme3.math.Matrix4f bindDepth(com.jme3.shader.Shader shader, int unit) {
        DeferredProbeGiPass.texture(manager.getRenderer(), shader, "SsgiHistory", unit, depth.getColorTexture(0));
        return previous;
    }

    @Override
    protected boolean isRequiresDepthTexture() {
        return isEnabled() && isPipelineActive();
    }

    private void releaseDepth() {
        if (depth != null) {
            DEPTH.destroy(depth);
            depth = null;
        }
        previous = null;
        demand = false;
        armed = false;
    }

    @Override
    public void setEnabled(boolean value) {
        if (!value) {
            releaseDepth();
        }
        super.setEnabled(value);
    }

    @Override
    protected void cleanUpFilter(Renderer renderer) {
        releaseDepth();
        view = null;
        manager = null;
    }

    @Override
    protected ResourceHandle<RenderTarget> build(FilterGraphContext context, ResourceHandle<RenderTarget> input) {
        if (!armed) {
            return input;
        }
        armed = false;
        if (!demand) {
            releaseDepth();
            return input;
        }
        var camera = view.getCamera();
        if (depth == null) {
            depth = DEPTH.create(manager.getRenderer(), camera.getWidth(), camera.getHeight());
        }
        var projection = camera.getProjectionMatrix();
        capture.setVector2("Projection", new com.jme3.math.Vector2f(projection.m22, projection.m23));
        var output = context.getGraph().importResource(context.name("Depth"), RenderTarget.class, () -> depth);
        context.draw("ForwardDepth", capture, input, output).sideEffect();
        previous = camera.getViewProjectionMatrix().clone();
        return input;
    }

    @Override
    public void write(JmeExporter exporter) throws IOException {
        super.write(exporter);
        var out = exporter.getCapsule(this);
        out.write(length, "length", 0.5f);
        out.write(thickness, "thickness", 0.1f);
        out.write(strength, "strength", 1f);
        out.write(steps, "steps", 12);
    }

    @Override
    public void read(JmeImporter importer) throws IOException {
        super.read(importer);
        var in = importer.getCapsule(this);
        setLength(in.readFloat("length", 0.5f));
        setThickness(in.readFloat("thickness", 0.1f));
        setStrength(in.readFloat("strength", 1f));
        setSteps(in.readInt("steps", 12));
    }
}
