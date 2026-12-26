/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are
 * met:
 *
 * * Redistributions of source code must retain the above copyright
 *   notice, this list of conditions and the following disclaimer.
 *
 * * Redistributions in binary form must reproduce the above copyright
 *   notice, this list of conditions and the following disclaimer in the
 *   documentation and/or other materials provided with the distribution.
 *
 * * Neither the name of 'jMonkeyEngine' nor the names of its contributors
 *   may be used to endorse or promote products derived from this software
 *   without specific prior written permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS
 * "AS IS" AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED
 * TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR
 * PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR
 * CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL,
 * EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO,
 * PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR
 * PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF
 * LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING
 * NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS
 * SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
 */
package jme3test.post;

import com.jme3.app.SimpleApplication;
import com.jme3.material.Material;
import com.jme3.math.*;
import com.jme3.post.FilterPostProcessor;
import com.jme3.post.Filter;
import com.jme3.post.filters.*;
import com.jme3.renderer.*;
import com.jme3.renderer.upscaling.TemporalUpscalingBackend;
import com.jme3.scene.Geometry;
import com.jme3.scene.shape.Quad;
import com.jme3.system.*;
import com.jme3.texture.*;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.List;
import java.util.ServiceLoader;

/**
 * Offscreen FSR1 and temporal upscaling regression across all four render paths.
 * Include jme3-frame-gen on the runtime classpath for the FSR1 materials,
 * temporal providers and shaders. Both backends require float render targets.
 * Use LWJGL3 OpenGL 4.3 (default) or Vulkan with jme3-vulkan. The Vulkan
 * FSR2 and FSR3 compute paths require extended storage image formats.
 * No interactive input. Gradle upscalingSmoke exercises FSR2 on OpenGL.
 * Use --fsr3 with --vulkan for FSR3, or --sgsr2 on either desktop backend
 * for Snapdragon GSR 2 with the two fragment passes. Use --vulkan --fsr4
 * for Vulkan 1.2 with AMD's ML upscaler on supported Windows x86-64 systems.
 * FSR4 requires an actual ML provider and throws UnsupportedOperationException
 * when unavailable. Use --vulkan --expect-fsr4-unavailable on an unsupported
 * device to check both provider discovery and rejection by the active filter.
 * Checks both opaque velocity modes, disocclusion, alpha preservation,
 * render scale, AA restoration, native-size GUI and jitter-free offline capture.
 * The static edge check samples frames 64 through 95 (per-channel range
 * at most .25). This synthetic test does not measure frame generation or FPS.
 * <pre>{@code
 * java -cp <examples-runtime-classpath> jme3test.post.TestUpscaling --verify --vulkan
 * java -cp <examples-runtime-classpath> jme3test.post.TestUpscaling --verify --vulkan --fsr3
 * java -cp <examples-runtime-classpath> jme3test.post.TestUpscaling --verify --vulkan --fsr4
 * java -cp <examples-runtime-classpath> jme3test.post.TestUpscaling --verify --vulkan --expect-fsr4-unavailable
 * java -cp <examples-runtime-classpath> jme3test.post.TestUpscaling --verify --sgsr2
 * java -cp <examples-runtime-classpath> jme3test.post.TestUpscaling --verify --vulkan --sgsr2
 * }</pre>
 * Success prints UPSCALING_GPU_PASS, FSR3_UPSCALING_GPU_PASS or SGSR2_UPSCALING_GPU_PASS.
 * For an FSR4 request only FSR4_UPSCALING_GPU_PASS confirms actual FSR4.
 * The negative test prints FSR4_UNAVAILABLE_OK only after the expected exception.
 * <pre>{@code
 * // 第一步：在渲染线程创建单采样浮点 FPP，已有 FPP 可直接复用。
 * FilterPostProcessor fpp = new FilterPostProcessor(assetManager);
 * fpp.setFrameBufferFormat(Image.Format.RGBA16F);
 * fpp.setNumSamples(1);
 * // 第二步：选择 SGSR2，FPP 在色调映射前执行转换和时域重建，并旁路 TAA 和 FXAA。
 * // Vulkan 上也可选择 UpscalingPass.Algorithm.FSR3。省略算法设置时默认为 FSR1。
 * UpscalingPass upscale = new UpscalingPass();
 * upscale.setAlgorithm(UpscalingPass.Algorithm.SGSR2);
 * upscale.setRenderScale(2f / 3f);
 * fpp.addFilter(upscale);
 * viewPort.addProcessor(fpp);
 * // 第三步：切换到独立速度 Pass，再恢复默认主绘制输出。切换会重置历史。
 * upscale.setBasePassOutputsVelocity(false);
 * upscale.setBasePassOutputsVelocity(true);
 * // 第四步：GUI 留在 guiViewPort。切换相机后重置超分历史。
 * upscale.resetHistory();
 * // 第五步：烘焙前暂停超分，若存在 TAA 也要暂停。等待一个正常帧再采样。
 * Filter.CaptureSuspension scope = upscale.suspendForCapture();
 * // 完成、取消或异常后在渲染线程释放暂停句柄。
 * scope.close();
 * // 第六步：需要时切回 FSR2，或禁用超分以恢复原生尺寸和原抗锯齿。
 * upscale.setAlgorithm(UpscalingPass.Algorithm.FSR2);
 * upscale.setEnabled(false);
 * }</pre>
 * <pre>{@code
 * // 第一步：在应用启动前指定 Vulkan 1.2，创建上例中的单采样 FPP。
 * settings.setRenderer(AppSettings.VULKAN_12);
 * // 第二步：在渲染线程请求 FSR4。不支持时抛出 UnsupportedOperationException。
 * upscale.setAlgorithm(UpscalingPass.Algorithm.FSR4);
 * upscale.setEnabled(true);
 * // 第三步：在 simpleRender 中检查本帧实际使用的算法，首次重建前可能为 null。
 * UpscalingPass.Algorithm active = upscale.getEffectiveAlgorithm();
 * }</pre>
 */
public class TestUpscaling extends SimpleApplication {
    private static final int SEPARATE_VELOCITY_STAGE = 7;
    private final RenderPath[] paths = {RenderPath.Forward, RenderPath.Deferred,
            RenderPath.TiledDeferredCPU, RenderPath.TiledDeferredGPU};
    private UpscalingPass.Algorithm temporalAlgorithm = UpscalingPass.Algorithm.FSR2;
    private boolean expectFsr4Unavailable;
    private FilterPostProcessor fpp;
    private UpscalingPass upscale = new UpscalingPass();
    private TemporalAAFilter taa = new TemporalAAFilter();
    private FXAAFilter fxaa = new FXAAFilter();
    private FrameBuffer output;
    private Geometry moving;
    private final float[] minimum = new float[80 * 90 * 3];
    private final float[] maximum = new float[80 * 90 * 3];
    private int path, stage, frame;
    private Filter.CaptureSuspension upscaleCapture;
    private Filter.CaptureSuspension taaCapture;

    public static void main(String[] args) {
        TestUpscaling app = new TestUpscaling();
        List<String> options = Arrays.asList(args);
        boolean vulkan = options.contains("--vulkan");
        app.expectFsr4Unavailable = options.contains("--expect-fsr4-unavailable");
        boolean fsr4 = options.contains("--fsr4") || app.expectFsr4Unavailable;
        boolean fsr3 = options.contains("--fsr3");
        boolean sgsr2 = options.contains("--sgsr2");
        if ((fsr4 && (fsr3 || sgsr2)) || (fsr3 && sgsr2)) {
            throw new IllegalArgumentException("Choose only one of --fsr3, --fsr4 or --sgsr2");
        }
        if ((fsr3 || fsr4) && !vulkan) {
            throw new IllegalArgumentException((fsr4 ? "--fsr4" : "--fsr3") + " requires --vulkan");
        }
        if (fsr4) {
            app.temporalAlgorithm = UpscalingPass.Algorithm.FSR4;
        } else if (fsr3) {
            app.temporalAlgorithm = UpscalingPass.Algorithm.FSR3;
        } else if (sgsr2) {
            app.temporalAlgorithm = UpscalingPass.Algorithm.SGSR2;
        }
        AppSettings settings = new AppSettings(true);
        String vulkanVersion = fsr4 ? AppSettings.VULKAN_12 : AppSettings.VULKAN_10;
        settings.setRenderer(vulkan ? vulkanVersion : AppSettings.LWJGL_OPENGL43);
        settings.setResolution(256, 192);
        settings.setAudioRenderer(null);
        settings.setGammaCorrection(false);
        app.setSettings(settings);
        app.setShowSettings(false);
        app.start(JmeContext.Type.OffscreenSurface);
    }

    private Geometry quad(String name, float width, float height, ColorRGBA color) {
        Geometry geometry = new Geometry(name, new Quad(width, height));
        Material material = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        material.setColor("Color", color);
        geometry.setMaterial(material);
        return geometry;
    }

    @Override
    public void simpleInitApp() {
        getSceneServices().setEnabled(false);
        setDisplayFps(false);
        setDisplayStatView(false);
        flyCam.setEnabled(false);
        if (expectFsr4Unavailable) {
            verifyFsr4Unavailable();
            stop();
            return;
        }
        cam.setLocation(new Vector3f(0, 0, 4));
        cam.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
        output = new FrameBuffer(256, 192, 1);
        output.setSrgb(false);
        output.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.RGBA16F));
        output.setDepthTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.Depth));
        viewPort.setOutputFrameBuffer(output);
        guiViewPort.setOutputFrameBuffer(output);
        Geometry scene = quad("Scene", 5, 5, new ColorRGBA(.18f, .2f, .4f, .4f));
        scene.setLocalTranslation(-2.5f, -2.5f, 0);
        rootNode.attachChild(scene);
        moving = quad("MovingFeature", .25f, .6f, ColorRGBA.White);
        moving.setLocalTranslation(-1.2f, -.3f, .1f);
        rootNode.attachChild(moving);
        Geometry edge = quad("StaticEdge", .7f, .7f, ColorRGBA.White);
        edge.setLocalTranslation(.55f, -.45f, .12f);
        edge.rotate(0, 0, .3f);
        rootNode.attachChild(edge);
        Geometry gui = quad("NativeGUI", 24, 24, ColorRGBA.Red);
        gui.setLocalTranslation(10, 10, 0);
        guiNode.attachChild(gui);
        fpp = new FilterPostProcessor(assetManager);
        fpp.setFrameBufferFormat(Image.Format.RGBA16F);
        fpp.setNumSamples(1);
        // Add the filters in reverse order to exercise FPP's stage ordering.
        fpp.addFilter(upscale);
        fpp.addFilter(fxaa);
        fpp.addFilter(taa);
        viewPort.addProcessor(fpp);
        configure();
    }

    private boolean isTemporalStage() {
        return stage == 1 || stage == 2 || stage >= 5;
    }

    private void verifyFsr4Unavailable() {
        boolean registered = false;
        for (TemporalUpscalingBackend candidate : ServiceLoader.load(TemporalUpscalingBackend.class)) {
            try (candidate) {
                if ("FSR4".equals(candidate.getAlgorithmId())) {
                    registered = true;
                    if (candidate.supports(renderer)) {
                        throw new AssertionError("FSR4 is available on this renderer");
                    }
                }
            }
        }
        if (!registered) {
            throw new AssertionError("Missing FSR4 service registration");
        }
        FilterPostProcessor probe = new FilterPostProcessor(assetManager);
        probe.setFrameBufferFormat(Image.Format.RGBA16F);
        probe.setNumSamples(1);
        upscale.setAlgorithm(UpscalingPass.Algorithm.FSR4);
        upscale.setEnabled(true);
        probe.addFilter(upscale);
        try {
            probe.initialize(renderManager, viewPort);
            probe.preFrame(1f / 60f);
            throw new AssertionError("FSR4 unexpectedly accepted an unsupported renderer");
        } catch (UnsupportedOperationException expected) {
            if (expected.getMessage() == null || !expected.getMessage().contains("FSR4")) {
                throw expected;
            }
            System.out.println("FSR4_REJECTED " + expected.getMessage());
        } finally {
            probe.cleanup();
        }
        System.out.println("FSR4_UNAVAILABLE_OK");
    }

    private void configure() {
        if (taaCapture != null) {
            taaCapture.close();
            upscaleCapture.close();
            taaCapture = null;
            upscaleCapture = null;
        }
        viewPort.setRenderPath(paths[path]);
        upscale.setAlgorithm(isTemporalStage() ? temporalAlgorithm : UpscalingPass.Algorithm.FSR1);
        upscale.setBasePassOutputsVelocity(stage != SEPARATE_VELOCITY_STAGE);
        upscale.setRenderScale(stage == 2 ? 2f / 3f : .5f);
        upscale.setEnabled(stage != 3);
        if (stage == 5) {
            taaCapture = taa.suspendForCapture();
            upscaleCapture = upscale.suspendForCapture();
        }
        frame = 0;
        Arrays.fill(minimum, Float.POSITIVE_INFINITY);
        Arrays.fill(maximum, Float.NEGATIVE_INFINITY);
    }

    @Override
    public void simpleUpdate(float tpf) {
        if (moving != null) {
            moving.setLocalTranslation(-1.2f + .01f * ((frame + 1) % 48), -.3f, .1f);
        }
    }

    @Override
    public void simpleRender(RenderManager manager) {
        frame++;
        boolean accumulating = upscale.isEnabled() && upscale.replacesAntiAliasing();
        if (accumulating != (isTemporalStage() && stage != 5)
                || (accumulating && upscale.getAlgorithm() != temporalAlgorithm)) {
            throw new AssertionError("Unexpected temporal stage for " + temporalAlgorithm
                    + " at " + paths[path] + "/" + stage);
        }
        if (accumulating && temporalAlgorithm == UpscalingPass.Algorithm.FSR4
                && upscale.getEffectiveAlgorithm() != UpscalingPass.Algorithm.FSR4) {
            throw new AssertionError("Expected FSR4 at " + paths[path] + "/" + stage + " frame " + frame
                    + ", got " + upscale.getEffectiveAlgorithm());
        }
        if (accumulating && frame >= 64 && frame <= 95) {
            ByteBuffer sample = BufferUtils.createByteBuffer(256 * 192 * 16);
            renderer.readFrameBufferWithFormat(output, sample, Image.Format.RGBA32F);
            int index = 0;
            for (int y = 60; y < 150; y++) {
                for (int x = 140; x < 220; x++) {
                    for (int c = 0; c < 3; c++) {
                        float value = sample.getFloat(((y * 256 + x) * 4 + c) * 4);
                        minimum[index] = Math.min(minimum[index], value);
                        maximum[index] = Math.max(maximum[index], value);
                        index++;
                    }
                }
            }
        }
        if (frame < (accumulating ? 95 : 12)) {
            return;
        }
        if (accumulating) {
            float worst = 0;
            for (int i = 0; i < minimum.length; i++) {
                worst = Math.max(worst, maximum[i] - minimum[i]);
            }
            if (!Float.isFinite(worst) || worst > .25f) {
                throw new AssertionError(temporalAlgorithm + " static edge discontinuity: " + worst);
            }
            System.out.println(temporalAlgorithm + "_STABILITY_PASS " + paths[path] + "/" + stage + " range=" + worst);
        }
        float scale = upscale.isEnabled() ? upscale.getRenderScale() : 1;
        int expectedWidth = Math.round(256 * scale);
        if (viewPort.getOutputFrameBuffer().getWidth() != expectedWidth) {
            throw new AssertionError("Scene scale was not applied: " + viewPort.getOutputFrameBuffer().getWidth());
        }
        if (stage == 5 && viewPort.getTemporalScene() != null) {
            throw new AssertionError("Capture preview still has temporal jitter/history");
        }
        if (fpp.isFilterBypassed(taa) != accumulating || fpp.isFilterBypassed(fxaa) != accumulating
                || taa.isEnabled() != (stage != 5) || !fxaa.isEnabled()) {
            throw new AssertionError("AA bypass/restoration changed user preferences");
        }
        ByteBuffer pixels = BufferUtils.createByteBuffer(256 * 192 * 4);
        renderer.readFrameBuffer(output, pixels);
        ByteBuffer floatPixels = BufferUtils.createByteBuffer(256 * 192 * 16);
        renderer.readFrameBufferWithFormat(output, floatPixels, Image.Format.RGBA32F);
        for (int i = 0; i < 256 * 192 * 4; i++) {
            if (!Float.isFinite(floatPixels.getFloat(i * 4))) {
                throw new AssertionError("Non-finite reconstructed output");
            }
        }
        int center = (96 * 256 + 128) * 4;
        int[] expected = {46, 51, 102};
        for (int i = 0; i < 3; i++) {
            if (Math.abs((pixels.get(center + i) & 255) - expected[i]) > 5) {
                throw new AssertionError("Reconstruction color " + paths[path] + "/" + stage + ": " + (pixels.get(center + i) & 255));
            }
        }
        if (Math.abs((pixels.get(center + 3) & 255) - 102) > 2) {
            throw new AssertionError("Source alpha was not preserved across reconstruction");
        }
        int inside = (20 * 256 + 20) * 4;
        int outside = (20 * 256 + 36) * 4;
        if ((pixels.get(inside) & 255) < 250 || (pixels.get(inside + 1) & 255) > 2
                || (pixels.get(outside + 1) & 255) < 10) {
            throw new AssertionError("GUI did not retain native output size");
        }
        if (accumulating) {
            if (viewPort.getTemporalScene().isBasePass() != (stage != SEPARATE_VELOCITY_STAGE)) {
                throw new AssertionError(temporalAlgorithm + " did not use the requested opaque velocity pass");
            }
            Texture2D velocity = viewPort.getTemporalScene().getVelocity();
            FrameBuffer velocityBuffer = new FrameBuffer(velocity.getImage().getWidth(), velocity.getImage().getHeight(), 1);
            velocityBuffer.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(velocity));
            ByteBuffer motionPixels = BufferUtils.createByteBuffer(velocity.getImage().getWidth() * velocity.getImage().getHeight() * 16);
            renderer.readFrameBufferWithFormat(velocityBuffer, motionPixels, Image.Format.RGBA32F);
            Vector3f screen = cam.getScreenCoordinates(moving.getLocalTranslation().add(.125f, .3f, 0));
            int x = Math.min(velocity.getImage().getWidth() - 1, Math.max(0, (int) (screen.x / 256 * velocity.getImage().getWidth())));
            int y = Math.min(velocity.getImage().getHeight() - 1, Math.max(0, (int) (screen.y / 192 * velocity.getImage().getHeight())));
            float motionX = motionPixels.getFloat((y * velocity.getImage().getWidth() + x) * 16);
            velocityBuffer.dispose();
            if (!Float.isFinite(motionX) || motionX <= .00001f) {
                throw new AssertionError("Moving " + temporalAlgorithm
                        + " input lacks current-minus-previous motion: " + motionX);
            }
            Vector3f oldPosition = cam.getScreenCoordinates(new Vector3f(-1.05f, 0, .1f));
            int oldPixel = ((int) oldPosition.y * 256 + (int) oldPosition.x) * 4;
            if (Math.abs((pixels.get(oldPixel) & 255) - expected[0]) > 20) {
                throw new AssertionError(temporalAlgorithm + " retained a bright disoccluded moving feature");
            }
        }
        String marker = temporalAlgorithm == UpscalingPass.Algorithm.FSR2
                ? "UPSCALING" : temporalAlgorithm + "_UPSCALING";
        System.out.println(marker + "_STAGE_PASS " + paths[path] + "/" + stage);
        if (++stage > SEPARATE_VELOCITY_STAGE) {
            stage = 0;
            if (++path == paths.length) {
                System.out.println(marker + "_GPU_PASS");
                stop();
                return;
            }
        }
        configure();
    }

    @Override
    public void handleError(String message, Throwable error) {
        error.printStackTrace();
        System.exit(1);
    }
}
