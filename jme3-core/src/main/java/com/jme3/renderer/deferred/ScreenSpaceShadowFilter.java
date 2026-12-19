package com.jme3.renderer.deferred;

import com.jme3.asset.AssetManager;
import com.jme3.export.JmeExporter;
import com.jme3.export.JmeImporter;
import com.jme3.post.FilterGraphContext;
import com.jme3.post.FilterPostProcessor;
import com.jme3.post.FrameGraphFilter;
import com.jme3.post.SceneProcessor;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.ViewPort;
import com.jme3.renderer.framegraph.RenderTarget;
import com.jme3.renderer.framegraph.ResourceHandle;
import java.io.IOException;

/**
 * Short contact rays against the current opaque deferred batch. The filter
 * gates direct light evaluation in Lighting, without a separate color pass.
 * Valid hits retain their strength up to the viewport edge. The last visible
 * surface can close a grazing contact within one step. Fully hidden casters
 * still need a shadow map. Forward and non-receivers retain normal lighting. Defaults
 * are 0.5 world units, 0.1 depth thickness, 12 steps and full strength.
 * Configure on the render thread. No shadow map or SSGI is required.
 * <pre>{@code
 * // 第一步：选择延迟渲染，将接触阴影加入后处理链。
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
        // Lighting consumes the settings. Do not redirect the viewport just for this filter.
        return false;
    }

    @Override
    protected void initFilter(AssetManager assets, RenderManager manager, ViewPort vp, int width, int height) {
    }

    @Override
    protected ResourceHandle<RenderTarget> build(FilterGraphContext context, ResourceHandle<RenderTarget> input) {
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
