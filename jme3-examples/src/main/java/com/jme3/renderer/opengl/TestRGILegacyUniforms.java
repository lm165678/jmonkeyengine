/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 *
 * * Redistributions of source code must retain the above copyright notice,
 *   this list of conditions and the following disclaimer.
 * * Redistributions in binary form must reproduce the above copyright notice,
 *   this list of conditions and the following disclaimer in the documentation
 *   and/or other materials provided with the distribution.
 * * Neither the name of 'jMonkeyEngine' nor the names of its contributors may
 *   be used to endorse or promote products derived from this software without
 *   specific prior written permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS"
 * AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE
 * IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE
 * ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR CONTRIBUTORS BE
 * LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR
 * CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF
 * SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS
 * INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN
 * CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE)
 * ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF THE
 * POSSIBILITY OF SUCH DAMAGE.
 */
package com.jme3.renderer.opengl;

import com.jme3.app.SimpleApplication;
import com.jme3.material.Material;
import com.jme3.material.RenderState;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.Caps;
import com.jme3.renderer.RenderPath;
import com.jme3.renderer.rgi.RGICommandList;
import com.jme3.renderer.rgi.RGIGraphicsPipeline;
import com.jme3.renderer.rgi.RGIRenderer;
import com.jme3.renderer.rgi.RGIResourceRetention;
import com.jme3.renderer.rgi.RGIShaderBindings;
import com.jme3.renderer.rgi.RGIVertexInput;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mesh;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.shape.Quad;
import com.jme3.shader.Shader;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture2D;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;

/**
 * Native numerical-uniform snapshot diagnostic using the existing
 * {@code Common/MatDefs/Misc/Unshaded.j3md}. Two geometries share one Material,
 * Mesh and actual Shader but have different colors and world transforms. Recorded
 * A/B/A draws must match normal Material rendering byte-for-byte, including after
 * source parameter changes, source program deletion and source recompilation.
 * No shader files or shader logic are replaced by this example.
 *
 * <p>Entry: {@link #main(String[])}; OpenGL 4.3 is required. There are no input
 * controls. The example runs offscreen, exits automatically and reports errors
 * with a nonzero process exit. Unsupported capabilities fail instead of skipping.
 * Run with the jme3-examples runtime classpath and native libraries:</p>
 * <pre>{@code
 * java -ea -cp "<jme3-examples runtime classpath>" com.jme3.renderer.opengl.TestRGILegacyUniforms --verify
 * }</pre>
 *
 * <p>Set {@code rgi.debug=true} for native OpenGL error checking (default off).
 * Properties {@code rgi.uniform.width} and {@code rgi.uniform.height} select
 * capture dimensions (defaults 160 by 112, minimum 32). Raw RGBA captures and
 * SHA-256 output go to {@code rgi.uniform.output}, defaulting to
 * {@code build/rgi-legacy-uniforms}. All readbacks are synchronous correctness
 * checks. This is not an FPS benchmark or proof of a threaded application path;
 * performance comparisons must separately measure preparation, GPU work and
 * presentation using the Windows P0 baseline.</p>
 *
 * <pre>{@code
 * // 第一步：普通应用继续使用 Material/J3MD；先正常绘制完成参数与矩阵更新。
 * renderManager.renderGeometry(geometry);
 * Shader source = driver.currentLegacyShader();
 * // 第二步：本包的内部验证入口捕获数值，副本自有程序，不借用源 uniform 或原生 ID。
 * RGIShaderBindings frozen = driver.captureLegacyUniforms(source);
 * // 第三步：本示例在同一个 GL 线程回放，并明确保活固定 Mesh、目标和导入的管线。
 * RGICommandList list = new RGICommandList(RGIResourceRetention.callerOwned());
 * list.begin();
 * list.RGISetGraphicsPipeline(importedPipeline);
 * list.RGISetShaderBindings(frozen);
 * list.RGISetVertexInput(importedInput);
 * list.RGIDrawIndexedPrimitive(0, indexCount, 0, 1, 0, vertexCount);
 * list.seal();
 * list.execute(driver.RGIGetCommandContext());
 * // 第四步：可恢复普通 Material 绘制；等待 GPU 后释放快照和固定资源。
 * driver.RGIWaitResourceCommands();
 * driver.RGIDestroyResource(frozen);
 * }</pre>
 *
 * <p>Only numerical bindings are captured. Mesh buffers, framebuffer, viewport,
 * imported pipeline and camera are held unchanged by this example until GPU
 * completion. The caller-owned policy does not provide automatic retention for
 * legacy imports. Native reflection distinguishes numerical integers from
 * sampler/image uniforms. Numerical arrays require values for the linked
 * program's complete active span; shorter inputs are rejected and inactive
 * trailing elements are ignored. Textures, samplers, buffer blocks, mutable
 * mesh uploads and cross-thread legacy state capture are outside this diagnostic.</p>
 */
public final class TestRGILegacyUniforms extends SimpleApplication {
    private final int width = Integer.getInteger("rgi.uniform.width", 160);
    private final int height = Integer.getInteger("rgi.uniform.height", 112);
    private final Path output = Path.of(System.getProperty("rgi.uniform.output", "build/rgi-legacy-uniforms"));
    private final RGICommandList recorded = new RGICommandList(RGIResourceRetention.callerOwned());
    private final ColorRGBA materialColor = new ColorRGBA();
    private OpenGLDrv driver;
    private Camera captureCamera;
    private FrameBuffer target;
    private Texture2D color;
    private Mesh mesh;
    private Material material;
    private Geometry first;
    private Geometry second;
    private Shader sourceShader;
    private RGIShaderBindings firstBindings;
    private RGIShaderBindings secondBindings;
    private RGIGraphicsPipeline pipeline;
    private RGIVertexInput input;

    public static void main(String[] args) {
        for (String argument : args) {
            if (!"--verify".equals(argument)) {
                throw new IllegalArgumentException("Only --verify is supported");
            }
        }
        TestRGILegacyUniforms app = new TestRGILegacyUniforms();
        if (app.width < 32 || app.height < 32) {
            throw new IllegalArgumentException("Capture dimensions must be at least 32 pixels");
        }
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(AppSettings.LWJGL_OPENGL43);
        settings.setGraphicsDebug(Boolean.getBoolean("rgi.debug"));
        settings.setResolution(app.width, app.height);
        settings.setAudioRenderer(null);
        settings.setGammaCorrection(false);
        settings.setGpuSceneEnabled(false);
        settings.setSamples(0);
        settings.setVSync(false);
        settings.setFrameRate(-1);
        app.setSettings(settings);
        app.setShowSettings(false);
        app.start(JmeContext.Type.OffscreenSurface);
    }

    @Override
    public void simpleInitApp() {
        Throwable failure = null;
        try {
            initializeFixture();
            verifySnapshots();
        } catch (Throwable problem) {
            failure = problem;
        } finally {
            try {
                releaseFixture();
            } catch (Throwable cleanup) {
                if (failure == null) {
                    failure = cleanup;
                } else if (failure != cleanup) {
                    failure.addSuppressed(cleanup);
                }
            }
        }
        if (failure != null) {
            handleError("RGI legacy uniform verification failed", failure);
        } else {
            System.out.println("RGI_LEGACY_UNIFORMS_PASS width=" + width + " height=" + height);
            stop();
        }
    }

    @Override
    public void handleError(String message, Throwable failure) {
        System.err.println(message);
        if (failure != null) {
            failure.printStackTrace();
        }
        System.exit(1);
    }

    private void initializeFixture() throws Exception {
        getSceneServices().setEnabled(false);
        setDisplayFps(false);
        setDisplayStatView(false);
        flyCam.setEnabled(false);
        if (!(renderer instanceof RGIRenderer)
                || !(((RGIRenderer) renderer).getRGI() instanceof OpenGLDrv)
                || !renderer.getCaps().contains(Caps.OpenGL43)) {
            throw new UnsupportedOperationException("This diagnostic requires the OpenGL 4.3 RGI backend");
        }
        driver = (OpenGLDrv) ((RGIRenderer) renderer).getRGI();
        renderManager.setRenderPath(RenderPath.Forward);
        color = new Texture2D(width, height, Image.Format.RGBA8);
        target = new FrameBuffer(width, height, 1);
        target.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(color));
        target.setDepthTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.Depth));
        captureCamera = new Camera(width, height);
        captureCamera.setParallelProjection(true);
        captureCamera.setFrustum(0.1f, 10, -2, 2, 1.4f, -1.4f);
        captureCamera.setLocation(new Vector3f(0, 0, 3));
        captureCamera.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
        mesh = new Quad(1, 1);
        material = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        material.getAdditionalRenderState().setDepthTest(false);
        material.getAdditionalRenderState().setDepthWrite(false);
        material.getAdditionalRenderState().setFaceCullMode(RenderState.FaceCullMode.Off);
        first = new Geometry("A: red, left", mesh);
        second = new Geometry("B: blue, right", mesh);
        first.setMaterial(material);
        second.setMaterial(material);
        restoreTransforms();
        Files.createDirectories(output);
    }

    private void restoreTransforms() {
        first.setLocalTranslation(-1.3f, -0.4f, 0);
        first.setLocalScale(0.75f, 0.8f, 1);
        second.setLocalTranslation(0.5f, -0.5f, 0);
        second.setLocalScale(0.6f, 1, 1);
        first.updateGeometricState();
        second.updateGeometricState();
    }

    private void beginTarget() {
        renderer.setFrameBuffer(target);
        renderer.setViewPort(0, 0, width, height);
        renderer.clearClipRect();
        renderer.setBackgroundColor(ColorRGBA.Black);
        renderer.clearBuffers(true, true, false);
        renderManager.setCamera(captureCamera, false);
    }

    private Shader draw(Geometry geometry, ColorRGBA value) {
        materialColor.set(value);
        material.setColor("Color", materialColor);
        renderManager.renderGeometry(geometry);
        Shader actual = driver.currentLegacyShader();
        if (actual == null || actual.getId() < 0) {
            throw new AssertionError("Material did not leave its linked shader bound");
        }
        if (sourceShader != null && actual != sourceShader) {
            throw new AssertionError("The two geometries must share the same actual Shader instance");
        }
        return actual;
    }

    private byte[] directFrame() {
        beginTarget();
        draw(first, ColorRGBA.Red);
        draw(second, ColorRGBA.Blue);
        draw(first, ColorRGBA.Red);
        return readPixels();
    }

    private void verifySnapshots() throws Exception {
        byte[] reference = directFrame();
        requireDistinctGeometry(reference);
        save("direct", reference);

        beginTarget();
        sourceShader = draw(first, ColorRGBA.Red);
        firstBindings = driver.captureLegacyUniforms(sourceShader);
        draw(second, ColorRGBA.Blue);
        secondBindings = driver.captureLegacyUniforms(sourceShader);
        draw(first, ColorRGBA.Red);
        compare("capture-does-not-change-direct", reference, readPixels());
        pipeline = driver.RGILegacyPipeline(sourceShader, material.getAdditionalRenderState(),
                mesh.getMode(), mesh.getPatchVertexCount(), target);
        input = driver.RGILegacyVertexInput(mesh.getBufferList().getArray(),
                mesh.getBuffer(VertexBuffer.Type.InterleavedData), null, mesh.getBuffer(VertexBuffer.Type.Index));

        // Change both actual material uniforms and the actual world/view/projection
        // upload after capture. A deliberately different image proves this change ran.
        first.setLocalTranslation(-0.2f, 0.3f, 0);
        first.setLocalScale(0.4f, 0.3f, 1);
        first.updateGeometricState();
        beginTarget();
        draw(first, ColorRGBA.Green);
        byte[] changed = readPixels();
        if (Arrays.equals(reference, changed)) {
            throw new AssertionError("The source mutation control image did not change");
        }
        save("changed-source-control", changed);
        recordBatch();
        compare("replay-after-source-mutation", reference, replay());

        recordBatch();
        driver.RGIDeleteShader(sourceShader);
        if (sourceShader.getId() != -1) {
            throw new AssertionError("Source shader deletion did not reset its native ID");
        }
        compare("replay-after-source-delete", reference, replay());
        if (sourceShader.getId() != -1) {
            throw new AssertionError("Snapshot replay recompiled the deleted source instead of using its own program");
        }

        restoreTransforms();
        compare("direct-after-source-recompile", reference, directFrame());
        if (sourceShader.getId() < 0) {
            throw new AssertionError("Ordinary Material rendering did not recompile the source");
        }
        recordBatch();
        compare("old-snapshot-after-source-recompile", reference, replay());
        compare("direct-after-replay", reference, directFrame());

        driver.RGIWaitResourceCommands();
        destroyBindings();
        compare("direct-after-snapshot-destroy", reference, directFrame());
    }

    private void recordBatch() {
        recorded.begin();
        recorded.RGISetGraphicsPipeline(pipeline);
        recorded.RGISetVertexInput(input);
        recordDraw(firstBindings);
        recordDraw(secondBindings);
        recordDraw(firstBindings);
        recorded.seal();
    }

    private void recordDraw(RGIShaderBindings bindings) {
        recorded.RGISetShaderBindings(bindings);
        recorded.RGIDrawIndexedPrimitive(0, mesh.getBuffer(VertexBuffer.Type.Index).getData().limit(),
                0, 1, 0, mesh.getVertexCount());
    }

    private byte[] replay() {
        beginTarget();
        recorded.execute(driver.RGIGetCommandContext());
        return readPixels();
    }

    private byte[] readPixels() {
        ByteBuffer pixels = BufferUtils.createByteBuffer(Math.multiplyExact(Math.multiplyExact(width, height), 4));
        renderer.readFrameBufferWithFormat(target, pixels, Image.Format.RGBA8);
        byte[] result = new byte[pixels.capacity()];
        pixels.clear();
        pixels.get(result);
        return result;
    }

    private void requireDistinctGeometry(byte[] pixels) {
        int red = 0;
        int blue = 0;
        int black = 0;
        for (int pixel = 0; pixel < pixels.length / 4; pixel++) {
            int offset = pixel * 4;
            int r = pixels[offset] & 255;
            int g = pixels[offset + 1] & 255;
            int b = pixels[offset + 2] & 255;
            if (r > 240 && g < 8 && b < 8 && pixel % width < width / 2) {
                red++;
            }
            if (b > 240 && r < 8 && g < 8 && pixel % width > width / 2) {
                blue++;
            }
            if (r == 0 && g == 0 && b == 0) {
                black++;
            }
        }
        if (red < 16 || blue < 16 || black < 16) {
            throw new AssertionError("Reference must show a red left quad, blue right quad and background: "
                    + red + "/" + blue + "/" + black);
        }
    }

    private void compare(String name, byte[] expected, byte[] actual) throws Exception {
        save(name, actual);
        if (!Arrays.equals(expected, actual)) {
            int differences = 0;
            int firstDifference = -1;
            for (int index = 0; index < expected.length; index++) {
                if (expected[index] != actual[index]) {
                    if (firstDifference == -1) {
                        firstDifference = index;
                    }
                    differences++;
                }
            }
            throw new AssertionError(name + ": differing bytes=" + differences
                    + ", first=" + firstDifference);
        }
        System.out.println("RGI_LEGACY_UNIFORMS_EQUAL stage=" + name);
    }

    private void save(String name, byte[] pixels) throws Exception {
        Files.write(output.resolve(name + ".rgba"), pixels);
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(pixels);
        StringBuilder text = new StringBuilder(hash.length * 2);
        for (byte value : hash) {
            text.append(Character.forDigit((value >>> 4) & 15, 16));
            text.append(Character.forDigit(value & 15, 16));
        }
        System.out.println("RGI_LEGACY_UNIFORMS_CAPTURE stage=" + name + " width=" + width
                + " height=" + height + " sha256=" + text);
    }

    private void destroyBindings() {
        if (firstBindings != null) {
            driver.RGIDestroyResource(firstBindings);
            firstBindings = null;
        }
        if (secondBindings != null) {
            driver.RGIDestroyResource(secondBindings);
            secondBindings = null;
        }
    }

    private void releaseFixture() {
        recorded.discard();
        if (driver != null) {
            driver.RGIWaitResourceCommands();
            destroyBindings();
        }
        if (renderer != null) {
            renderer.setFrameBuffer(null);
            renderManager.setCamera(cam, false);
            if (target != null) {
                renderer.deleteFrameBuffer(target);
            }
            if (color != null) {
                renderer.deleteImage(color.getImage());
            }
            if (mesh != null) {
                for (VertexBuffer buffer : mesh.getBufferList().getArray()) {
                    if (buffer.getId() >= 0) {
                        renderer.deleteBuffer(buffer);
                    }
                }
            }
            if (sourceShader != null && sourceShader.getId() >= 0) {
                renderer.deleteShader(sourceShader);
            }
        }
    }
}
