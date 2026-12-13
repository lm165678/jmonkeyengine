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
package jme3test.renderer;

import com.jme3.app.SimpleApplication;
import com.jme3.material.Material;
import com.jme3.math.Matrix4f;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.rgi.RGIInterface;
import com.jme3.scene.Geometry;
import com.jme3.scene.shape.Quad;
import com.jme3.shadow.SdsmFitter;
import com.jme3.shadow.SdsmFitter.SplitBounds;
import com.jme3.shadow.SdsmFitter.SplitFitResult;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture2D;

/**
 * Finite SDSM backend parity using the unchanged engine compute shaders.
 * Entry: main; controls: none. Requires OpenGL4.3, the optional Vulkan module,
 * shaderc and a Vulkan graphics/compute device. Run
 * {@code gradlew :jme3-examples:rgiSdsmSmoke}; success prints SDSM_PARITY_OK.
 * Covers single-sample depth with one/four cascades, empty splits, bounds and
 * view-depth ranges; not MSAA, presentation or FPS acceptance. Both device
 * contexts and all service operations belong to this application's owner thread.
 * Bypass is explicitly true. Native GL flush below is a low-level verification
 * step, not application rendering setup. Unsupported optional dependencies fail;
 * no implicit renderer substitution is made.
 * <pre>{@code
 * // 第一步：普通材质渲染得到相机深度纹理，再创建当前后端的拟合服务。
 * SdsmFitter fitter = new SdsmFitter(renderer, assetManager);
 * fitter.fit(depthTexture, 4, cameraToLight, cameraNear, cameraFar);
 * // 第二步：后续帧非阻塞轮询；正常提交本帧命令，不忙等。
 * SdsmFitter.SplitFitResult result = fitter.getResult(false);
 * // 第三步：默认允许三帧延迟，可按需求调整；true仅用于明确允许阻塞的诊断。
 * fitter.setMaxFrameLag(3);
 * // 第四步：移除过滤器时在同一渲染线程释放；新上下文需重新创建服务。
 * fitter.cleanup();
 * }</pre>
 * Optional {@code -PrgiNativeFolder=/preextracted/native/path} on the Gradle task
 * uses existing native libraries; omit it to restore normal native discovery.
 */
public final class TestRGISdsm extends SimpleApplication {
    public static void main(String[] args) {
        String nativeFolder = System.getProperty("nativeFolder");
        if (nativeFolder != null) {
            String natives = java.nio.file.Path.of(nativeFolder).toAbsolutePath().toString();
            com.jme3.system.NativeLibraryLoader.setCustomExtractionFolder(natives);
            com.jme3.system.NativeLibraryLoader.setExtractNativeLibraries(false);
            System.setProperty("org.lwjgl.librarypath", natives);
        }
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(AppSettings.LWJGL_OPENGL43);
        settings.setAudioRenderer(null);
        settings.setRgiBypass(true);
        settings.setResolution(64, 64);
        TestRGISdsm app = new TestRGISdsm();
        app.setSettings(settings);
        app.setShowSettings(false);
        app.start(JmeContext.Type.OffscreenSurface);
    }

    @Override
    public void simpleInitApp() {
        getSceneServices().setEnabled(false);
        RGIInterface device = null;
        boolean failed = false;
        try {
            device = (RGIInterface) Class.forName("com.jme3.renderer.vulkan.VulkanDrv").getConstructor().newInstance();
            Renderer vk = (Renderer) device.getClass().getMethod("RGICreateRenderer").invoke(device);
            SplitFitResult[] reference = runFits(renderer, true);
            SplitFitResult[] actual = runFits(vk, false);
            for (int i = 0; i < reference.length; i++) {
                compare(reference[i], actual[i]);
            }
            System.out.println("SDSM_PARITY_OK splits=1,4");
        } catch (Throwable failure) {
            failed = true;
            failure.printStackTrace();
        } finally {
            if (device != null) {
                device.RGICloseResourceCommands();
            }
            stop();
        }
        if (failed) {
            System.exit(2);
        }
    }

    private SplitFitResult[] runFits(Renderer backend, boolean gl) {
        Camera camera = new Camera(64, 64);
        camera.setFrustumPerspective(60, 1, 0.1f, 10);
        camera.setLocation(new Vector3f(0, 0, 3));
        camera.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
        RenderManager manager = new RenderManager(backend);
        manager.setCamera(camera, false);
        Texture2D depth = new Texture2D(64, 64, Image.Format.Depth32F);
        FrameBuffer target = new FrameBuffer(64, 64, 1);
        target.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.RGBA8));
        target.setDepthTexture(depth);
        SdsmFitter fitter = null;
        try {
            backend.setFrameBuffer(target);
            backend.setViewPort(0, 0, 64, 64);
            backend.clearBuffers(true, true, false);
            for (int i = 0; i < 2; i++) {
                Geometry geometry = new Geometry("depth-plane", new Quad(i + 1, i + 1));
                geometry.setLocalTranslation(i == 0 ? -1 : 0, i == 0 ? -0.5f : -1, -3 * i);
                geometry.setMaterial(new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md"));
                geometry.updateGeometricState();
                manager.renderGeometry(geometry);
            }
            fitter = new SdsmFitter(backend, assetManager);
            SplitFitResult[] results = new SplitFitResult[2];
            int[] splits = {1, 4};
            for (int i = 0; i < splits.length; i++) {
                fitter.fit(depth, splits[i], new Matrix4f(), 0.1f, 10);
                if (gl) {
                    try {
                        Class.forName("org.lwjgl.opengl.GL11").getMethod("glFlush").invoke(null);
                    } catch (ReflectiveOperationException failure) {
                        throw new IllegalStateException("Cannot flush the diagnostic GL context", failure);
                    }
                }
                results[i] = fitter.getResult(true);
                if (results[i] == null || results[i].result == null
                        || Math.abs(results[i].result.minDepth - 3) > 0.001f
                        || Math.abs(results[i].result.maxDepth - 6) > 0.001f) {
                    throw new AssertionError("SDSM must return real near/far samples: " + results[i]);
                }
            }
            return results;
        } finally {
            if (fitter != null) {
                fitter.cleanup();
            }
            backend.deleteFrameBuffer(target);
            backend.postFrame();
        }
    }

    private static void close(float reference, float actual) {
        if (!Float.isFinite(actual) || Math.abs(reference - actual) > 0.00002f) {
            throw new AssertionError("SDSM result differs: gl=" + reference + " vk=" + actual);
        }
    }

    private static void compare(SplitFitResult reference, SplitFitResult actual) {
        close(reference.result.minDepth, actual.result.minDepth);
        close(reference.result.maxDepth, actual.result.maxDepth);
        for (int i = 0; i < reference.result.splits.size(); i++) {
            SplitBounds a = reference.result.splits.get(i);
            SplitBounds b = actual.result.splits.get(i);
            if (a == null || b == null) {
                if (a != b) {
                    throw new AssertionError("SDSM empty cascade differs");
                }
                continue;
            }
            close(a.minX, b.minX);
            close(a.minY, b.minY);
            close(a.maxX, b.maxX);
            close(a.maxY, b.maxY);
            close(a.minZ, b.minZ);
            close(a.maxZ, b.maxZ);
        }
        for (int i = 0; i < reference.result.cascadeStarts.size(); i++) {
            close(reference.result.cascadeStarts.get(i).start, actual.result.cascadeStarts.get(i).start);
            close(reference.result.cascadeStarts.get(i).end, actual.result.cascadeStarts.get(i).end);
        }
    }
}
