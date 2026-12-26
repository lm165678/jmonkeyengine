/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.math.Vector2f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.Caps;
import com.jme3.renderer.rgi.RGIRenderer;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.TextureUnitException;
import com.jme3.renderer.rgi.RGIBarrier;
import com.jme3.renderer.upscaling.TemporalUpscalingBackend;
import com.jme3.renderer.vulkan.Fsr2VulkanBackend.Surface;
import com.jme3.shader.Shader;
import com.jme3.shader.VarType;
import com.jme3.texture.Image;
import com.jme3.texture.Texture2D;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.logging.Logger;

/**
 * Vulkan temporal provider for AMD's signed ML upscaler. Use UpscalingPass in applications.
 * One instance belongs to one viewport on the device thread. A missing ML provider
 * is an unsupported operation. No other algorithm is selected. Dispatch failures propagate
 * because previously recorded commands cannot be rolled back.
 * <pre>{@code
 * // 第一步：在渲染线程为一个视口创建后端，使用 Vulkan 1.2 或更新版本。
 * Fsr4VulkanBackend backend = new Fsr4VulkanBackend();
 * if (backend.supports(manager.getRenderer())) {
 *     // 第二步：每帧提供同尺寸线性 HDR、普通深度和去抖动的 UV 速度。
 *     Texture2D output = backend.reconstruct(manager, color, depth, velocity, null, null,
 *             camera, jitterPixels, tpf, displayWidth, displayHeight, .2f, reset);
 *     // 第三步：本帧采样 output，后续帧复用后端。
 * }
 * // 第四步：切换算法或销毁视口时，在关闭渲染设备前释放。
 * backend.close();
 * }</pre>
 */
public final class Fsr4VulkanBackend implements TemporalUpscalingBackend {
    private static final Logger LOG = Logger.getLogger(Fsr4VulkanBackend.class.getName());
    private Renderer renderer;
    private Session session;
    private int width, height, outWidth, outHeight;

    @Override
    public String getAlgorithmId() {
        return "FSR4";
    }

    /** Explicit device-thread probe for editors. Never used by ordinary rendering or SPI discovery. */
    @Override
    public boolean supports(Renderer candidate) {
        try {
            requireSupported(candidate);
            return true;
        } catch (UnsupportedOperationException unavailable) {
            return false;
        }
    }

    /** Reject an unavailable device with a diagnostic before altering temporal history. */
    public void requireSupported(Renderer candidate) {
        try {
            checkDevice(candidate);
        } catch (LinkageError missingBackend) {
            throw new UnsupportedOperationException("FSR4 requires matching Vulkan and frame-gen libraries", missingBackend);
        }
    }

    private static void checkDevice(Renderer candidate) {
        if (!(candidate instanceof RGIRenderer)
                || !(((RGIRenderer) candidate).getRGI() instanceof VulkanLegacyAdapter)
                || !candidate.getCaps().contains(Caps.HalfFloatTextureFilter)) {
            throw new UnsupportedOperationException("FSR4 requires a direct Vulkan renderer with filtered FP16");
        }
        VulkanLegacyAdapter adapter = VulkanNativeCompute.adapter(candidate);
        if (!adapter.supportsTemporalReconstruction()) {
            throw new UnsupportedOperationException("FSR4 requires Vulkan extended storage image formats");
        }
        adapter.resolveTexture(false, (driver, unused) -> Fsr4Api.requireSupported(driver.nativeDevice()));
    }

    @Override
    public Texture2D reconstruct(RenderManager manager, Texture2D color, Texture2D depth,
            Texture2D velocity, Texture2D reactive, Texture2D composition, Camera camera,
            Vector2f jitterPixels, float deltaSeconds, int outputWidth, int outputHeight,
            float sharpness, boolean reset) {
        Renderer active = manager.getRenderer();
        if (renderer != null && renderer != active) {
            throw new UnsupportedOperationException("FSR4 requires its owning Vulkan renderer");
        }
        int w = color.getImage().getWidth();
        int h = color.getImage().getHeight();
        if (w < 1 || h < 1 || outputWidth < w || outputHeight < h || camera.isParallelProjection()) {
            throw new IllegalArgumentException("FSR4 requires perspective and output >= render size");
        }
        check(color, w, h);
        check(depth, w, h);
        check(velocity, w, h);
        if (reactive != null) {
            check(reactive, w, h);
        }
        if (composition != null) {
            check(composition, w, h);
        }
        if (renderer == null || w != width || h != height || outputWidth != outWidth || outputHeight != outHeight) {
            close();
            width = w;
            height = h;
            outWidth = outputWidth;
            outHeight = outputHeight;
            requireSupported(active);
            session = new Session(active, w, h, outWidth, outHeight);
            renderer = active;
            reset = true;
        }
        return session.record(color, depth, velocity, reactive, composition, camera, jitterPixels,
                deltaSeconds, sharpness, reset);
    }

    private static void check(Texture2D texture, int width, int height) {
        Image image = texture.getImage();
        if (image.getMultiSamples() != 1 || image.getWidth() != width || image.getHeight() != height) {
            throw new IllegalArgumentException("FSR4 inputs must be single-sample at render resolution");
        }
    }

    @Override
    public void close() {
        if (session != null) {
            session.close();
            session = null;
        }
        renderer = null;
    }

    // Keep references to native Vulkan types out of the service loader's initialization path.
    private static final class Session implements AutoCloseable {
        private final Renderer renderer;
        private final Shader prepare = new Shader();
        private final Surface velocity;
        private final Surface reactive;
        private final Surface black;
        private final Surface output;
        private final int width;
        private final int height;
        private Fsr4Api api;

        Session(Renderer renderer, int width, int height, int displayWidth, int displayHeight) {
            this.renderer = renderer;
            this.width = width;
            this.height = height;
            VulkanLegacyAdapter adapter = VulkanNativeCompute.adapter(renderer);
            adapter.resolveTexture(false, (driver, unused) -> api = Fsr4Api.create(Fsr4Library.load(),
                    driver.nativeDevice(), width, height, displayWidth, displayHeight, false));
            try {
                velocity = target(width, height, Image.Format.RG16F);
                reactive = target(width, height, Image.Format.RGBA8);
                black = target(1, 1, Image.Format.RGBA8);
                output = target(displayWidth, displayHeight, Image.Format.RGBA16F);
                prepare.addSource(Shader.ShaderType.Compute, "FSR4/Motion", shaderSource(), "", "GLSL430");
                prepare.getUniform("m_Velocity").setValue(VarType.Int, 0);
                prepare.getUniform("m_Reactive").setValue(VarType.Int, 1);
                prepare.getUniform("m_MotionOut").setValue(VarType.Int, 0);
                prepare.getUniform("m_ReactiveOut").setValue(VarType.Int, 1);
                adapter.clearStorageImage(black.point, 0, 0);
                LOG.info("Active AMD Vulkan ML provider " + api.version());
            } catch (RuntimeException | Error failure) {
                api.close();
                throw failure;
            }
        }

        private static String shaderSource() {
            String path = "/Common/MatDefs/Post/Upscaling/Fsr4Motion.comp";
            try (InputStream source = Session.class.getResourceAsStream(path)) {
                if (source == null) {
                    throw new IllegalStateException("Missing " + path);
                }
                return new String(source.readAllBytes(), StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new IllegalStateException("Cannot load " + path, e);
            }
        }

        private static Surface target(int width, int height, Image.Format format) {
            return new Surface(new Image(format, width, height, (ByteBuffer) null), false, true);
        }

        Texture2D record(Texture2D color, Texture2D depth, Texture2D motion, Texture2D userMask,
                Texture2D composition, Camera camera, Vector2f jitter, float seconds, float sharpness, boolean reset) {
            // Preserve JME's validity channel before passing two-channel vectors to the external SDK.
            try {
                renderer.setTexture(0, motion);
                renderer.setTexture(1, userMask != null ? userMask : black.point);
                renderer.setTextureImage(0, velocity.storage);
                renderer.setTextureImage(1, reactive.storage);
                renderer.prepareShader(prepare);
                renderer.dispatchCompute((width + 7) / 8, (height + 7) / 8, 1);
                renderer.resourceBarrier(RGIBarrier.STORAGE_IMAGE | RGIBarrier.SAMPLED_TEXTURE);
            } catch (TextureUnitException failure) {
                throw new IllegalStateException("Cannot prepare FSR4 motion", failure);
            }
            Texture2D[] inputs = composition == null
                    ? new Texture2D[]{color, depth, velocity.point, reactive.point}
                    : new Texture2D[]{color, depth, velocity.point, reactive.point, composition};
            // Current minus previous UV -> current to previous pixels, in JME texture orientation.
            float fov = 2f * (float) Math.atan(1f / camera.getProjectionMatrix().m11);
            VulkanNativeCompute.dispatch(renderer, inputs, new Texture2D[]{output.point},
                    (commands, read, write) -> api.dispatch(commands, read, write[0], jitter.x, jitter.y,
                            -width, -height, Math.max(0f, Math.min(1f, seconds)) * 1000f,
                            camera.getFrustumNear(), camera.getFrustumFar(), fov, sharpness, reset));
            return output.linear;
        }

        @Override
        public void close() {
            VulkanNativeCompute.retire(renderer, api::close);
            renderer.deleteShader(prepare);
            renderer.deleteImage(velocity.point.getImage());
            renderer.deleteImage(reactive.point.getImage());
            renderer.deleteImage(black.point.getImage());
            renderer.deleteImage(output.point.getImage());
        }
    }
}
