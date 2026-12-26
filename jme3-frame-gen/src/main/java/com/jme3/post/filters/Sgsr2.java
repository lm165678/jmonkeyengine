package com.jme3.post.filters;

import com.jme3.asset.AssetManager;
import com.jme3.material.Material;
import com.jme3.math.Matrix4f;
import com.jme3.math.Vector2f;
import com.jme3.post.FilterGraphContext;
import com.jme3.renderer.Camera;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.framegraph.RenderTarget;
import com.jme3.renderer.framegraph.RenderTargetDefinition;
import com.jme3.renderer.framegraph.ResourceAccess;
import com.jme3.renderer.framegraph.ResourceHandle;
import com.jme3.renderer.temporal.TemporalScene;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;

/** Qualcomm's two-pass fragment variant. Each viewport owns two alternating scene colors. */
final class Sgsr2 implements AutoCloseable {
    private final Material convert;
    private final Material upscale;
    private final RenderTarget[] history = new RenderTarget[2];
    private RenderTargetDefinition target;
    private int index;
    private int stillFrames;

    Sgsr2(AssetManager assets) {
        convert = new Material(assets, "Common/MatDefs/Post/Upscaling/Sgsr2Convert.j3md");
        upscale = new Material(assets, "Common/MatDefs/Post/Upscaling/Sgsr2Upscale.j3md");
    }

    private void allocate(Renderer renderer, int width, int height, Image.Format format) {
        target = new RenderTargetDefinition(1f, 1, null, format);
        try {
            for (int i = 0; i < history.length; i++) {
                history[i] = target.create(renderer, width, height);
                Texture2D color = history[i].getColorTexture(0);
                color.setMagFilter(Texture.MagFilter.Bilinear);
                color.setMinFilter(Texture.MinFilter.BilinearNoMipMaps);
                color.setWrap(Texture.WrapMode.EdgeClamp);
            }
        } catch (RuntimeException e) {
            close();
            throw e;
        }
    }

    private static boolean still(Matrix4f previous, Matrix4f current) {
        float difference = 0;
        for (int row = 0; row < 4; row++) {
            for (int column = 0; column < 4; column++) {
                difference += Math.abs(previous.get(row, column) - current.get(row, column));
            }
        }
        return difference < 1e-5f;
    }

    private static void checkMask(Texture2D mask, int width, int height) {
        if (mask != null && (mask.getImage().getWidth() != width || mask.getImage().getHeight() != height
                || mask.getImage().getMultiSamples() != 1)) {
            throw new IllegalArgumentException("SGSR2 masks must be single-sample and match render size");
        }
    }

    ResourceHandle<RenderTarget> build(FilterGraphContext context, ResourceHandle<RenderTarget> input,
            TemporalScene temporal, Renderer renderer, Camera camera, Vector2f jitter,
            int width, int height, int outWidth, int outHeight, Image.Format format,
            Texture2D reactive, Texture2D composition) {
        if (camera.isParallelProjection()) {
            throw new UnsupportedOperationException("SGSR2 requires perspective depth");
        }
        checkMask(reactive, width, height);
        checkMask(composition, width, height);
        if (target == null || history[0].getFrameBuffer().getWidth() != outWidth
                || history[0].getFrameBuffer().getHeight() != outHeight
                || history[0].getColorTexture(0).getImage().getFormat() != format) {
            close();
            allocate(renderer, outWidth, outHeight, format);
            temporal.resetHistory();
        }
        boolean reset = temporal.isReset();
        boolean same = !reset && still(temporal.getPreviousViewProjection(), temporal.getCurrentViewProjection());
        float ratio = (float) outWidth / width;
        float area = ratio * outHeight / height;
        float fov = 1f / Math.abs(camera.getProjectionMatrix().get(0, 0));
        convert.setFloat("DepthThreshold", (float) (1.37e-5 * fov * Math.hypot(width, height)));
        upscale.setVector2("ScaleRatio", new Vector2f(ratio, Math.min(20f, area * area * area)));
        upscale.setVector2("Jitter", jitter);
        upscale.setVector2("OutputSize", new Vector2f(outWidth, outHeight));
        upscale.setFloat("MinLerp", same && stillFrames >= 5 ? .3f : 0f);
        upscale.setBoolean("Reset", reset);

        var graph = context.getGraph();
        var velocity = graph.importResource(context.name("Velocity"), Texture2D.class, temporal::getVelocity);
        var depth = graph.importResource(context.name("MotionDepth"), Texture2D.class, temporal::getVelocityDepth);
        var motion = context.createColor("SGSR2/MotionDepthClip", width, height, Image.Format.RGBA16F);
        var mask = graph.importResource(context.name("ReactiveMask"), Texture2D.class, () -> reactive);
        var comp = graph.importResource(context.name("CompositionMask"), Texture2D.class, () -> composition);
        graph.addPass(context.name("SGSR2/Convert"), pass -> {
            convert.setTexture("Velocity", pass.get(velocity));
            convert.setTexture("Reactive", pass.get(mask));
            convert.setTexture("Composition", pass.get(comp));
            context.drawResolved(convert, pass.get(depth), pass.get(motion).getFrameBuffer());
        }).read(depth, ResourceAccess.SAMPLED_TEXTURE).read(velocity, ResourceAccess.SAMPLED_TEXTURE)
                .read(mask).read(comp).write(motion, ResourceAccess.FRAMEBUFFER);

        // Capture physical targets before advancing the index. Subsequent filters
        // sample the very same output that will become next frame's history.
        RenderTarget source = history[index];
        RenderTarget destination = history[1 - index];
        var previous = graph.importResource(context.name("SGSR2/Previous"), RenderTarget.class, () -> source);
        var output = graph.importResource(context.name("SGSR2/Output"), RenderTarget.class, () -> destination);
        var resolve = graph.addPass(context.name("SGSR2/Upscale"), pass -> {
            Texture2D scene = pass.get(input).getColorTexture(0);
            if (scene.getImage().getWidth() != width || scene.getImage().getHeight() != height) {
                throw new IllegalArgumentException("SGSR2 scene input must match render size");
            }
            upscale.setTexture("MotionDepthClip", pass.get(motion).getColorTexture(0));
            upscale.setTexture("History", reset ? scene : pass.get(previous).getColorTexture(0));
            context.drawResolved(upscale, scene, pass.get(output).getFrameBuffer());
            temporal.commit();
            index = 1 - index;
            stillFrames = same ? Math.min(stillFrames + 1, 6) : 0;
        }).read(input, ResourceAccess.SAMPLED_TEXTURE).read(motion, ResourceAccess.SAMPLED_TEXTURE)
                .write(output, ResourceAccess.FRAMEBUFFER);
        if (!reset) {
            resolve.read(previous, ResourceAccess.SAMPLED_TEXTURE);
        }
        return output;
    }

    @Override
    public void close() {
        for (int i = 0; i < history.length; i++) {
            if (history[i] != null) {
                target.destroy(history[i]);
                history[i] = null;
            }
        }
        target = null;
        index = 0;
        stillFrames = 0;
    }
}
