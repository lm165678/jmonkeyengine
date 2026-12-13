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
import com.jme3.light.AmbientLight;
import com.jme3.light.DirectionalLight;
import com.jme3.material.Material;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.rgi.RGIInterface;
import com.jme3.scene.Geometry;
import com.jme3.scene.shape.Box;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Paired complete RenderManager/FrameGraph viewport diagnostic, starting with a
 * deterministic small scene. Unlike material-only draws this invokes viewport
 * culling, queues, selected pipeline and its intermediate targets. Requires
 * desktop OpenGL4.3, the optional Vulkan module and the selected path's features.
 * No controls; exact images and selected-path diagnostics are written. A fallback
 * is a failure, not an accepted implementation of the requested path. This is
 * correctness coverage, not an FPS benchmark or complete scene-service acceptance.
 * Set rgi.path.gpuScene=true to require active indirect batches on both backends;
 * bindless is disabled in this diagnostic. rgi.path.gamma selects matching image
 * linearization/compile policy (default true). rgi.path.dumpSurfaces=true captures
 * GBuffer floating-point bits for localization, outside performance measurements.
 * rgi.path.floatTarget=true additionally captures float output bits and converts
 * the final target for comparison; it is a separate configuration, not acceptance
 * of the default RGBA8 output when that output differs.
 * For read-only external assets, set rgi.path.assets and rgi.path.model.
 * rgi.path.frameScene=true frames finite non-sky geometry bounds; the camera
 * configuration is logged. rgi.path.dumpEnvironment=true records first-frame
 * CPU SH coefficients and captured cubemap faces for backend diagnosis.
 * rgi.path.diagnosticNoShadows=true disables shadow casting on the loaded copy;
 * rgi.path.diagnosticSurface selects an existing material debug mode. Both are
 * localization tools, default off, and cannot replace unmodified scene acceptance.
 * rgi.path.samples selects output MSAA (default 1); color readback resolves to a
 * matching single-sample target. The selected engine pipeline must support MSAA.
 *
 * <pre>{@code
 * // 第一步：用引擎 examples runtimeClasspath 启动离屏验证，不启动 SDK。
 * java -Drgi.path=Forward -cp <runtime-classpath> jme3test.renderer.TestRGIRenderPaths --verify
 * // 第二步：分别改为 Deferred、TiledDeferredCPU、TiledDeferredGPU 运行。
 * // 第三步：核对实际活动路径，逐帧对照两个后端，不允许回退后算通过。
 * // 第四步：可设置 rgi.path.assets 和 rgi.path.model 加载外部只读场景；默认不修改资产。
 * //         此入口不安装应用的自动场景服务，不能替代其 GI/阴影/流送验收。
 * // 第五步：GPU 完成后清理视口和资源；输出目录用 rgi.path.output 设置。
 * // 第六步：验证整批 Pass 在两个 Vulkan worker 录制（仍与 OpenGL 逐帧对照）。
 * java -Djme.vulkan.parallelPasses=true -Djme.vulkan.recordingThreads=2 -Drgi.path=Forward -cp <runtime-classpath> jme3test.renderer.TestRGIRenderPaths --verify
 * // 分别替换为其余三条路径并设置 rgi.path.gpuScene=true 覆盖间接绘制。
 * // 可选：同时加 reusePassCommands=true 和 reusePassDispatch=true，检查已完成命令复用。
 * // 把这两个 jme.vulkan 属性设 false 并重建设备，恢复普通工作线程派发。
 * // parallelPasses=false 后重启可恢复仅在 Pass 内分批；线程数为0时恢复串行。
 * }</pre>
 */
public final class TestRGIRenderPaths extends SimpleApplication {
    private static final int WIDTH = 160;
    private static final int HEIGHT = 112;

    public static void main(String[] args) {
        TestRGIRenderPaths app = new TestRGIRenderPaths();
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(AppSettings.LWJGL_OPENGL43);
        settings.setAudioRenderer(null);
        settings.setResolution(WIDTH, HEIGHT);
        settings.setVSync(false);
        settings.setGammaCorrection(Boolean.parseBoolean(System.getProperty("rgi.path.gamma", "true")));
        app.setSettings(settings);
        app.setShowSettings(false);
        app.start(JmeContext.Type.OffscreenSurface);
    }

    @Override
    public void simpleInitApp() {
        RGIInterface device = null;
        try {
            getSceneServices().setEnabled(false);
            device = (RGIInterface) Class.forName("com.jme3.renderer.vulkan.VulkanDrv").getConstructor().newInstance();
            Renderer backend = (Renderer) device.getClass().getMethod("RGICreateRenderer").invoke(device);
            backend.setLinearizeSrgbImages(renderer.isLinearizeSrgbImages());
            RenderManager referenceManager = new RenderManager(renderer);
            RenderManager manager = new RenderManager(backend);
            FixedTimer clock = new FixedTimer();
            referenceManager.setTimer(clock);
            manager.setTimer(clock);
            com.jme3.renderer.RenderPath path = com.jme3.renderer.RenderPath.valueOf(System.getProperty("rgi.path", "Forward"));
            referenceManager.setRenderPath(path);
            manager.setRenderPath(path);
            if (Boolean.getBoolean("rgi.path.gpuScene")) {
                AppSettings gpuSettings = new AppSettings(true);
                gpuSettings.setGpuSceneEnabled(true);
                gpuSettings.setGpuSceneBindlessEnabled(false);
                referenceManager.configureGpuScene(assetManager, gpuSettings);
                manager.configureGpuScene(assetManager, gpuSettings);
            }
            Camera camera = new Camera(WIDTH, HEIGHT);
            camera.setFrustumPerspective(50, (float) WIDTH / HEIGHT, .1f, 100);
            camera.setLocation(new Vector3f(0, 1, 7));
            camera.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
            com.jme3.scene.Spatial scene = createScene();
            com.jme3.scene.Spatial referenceScene = createScene();
            if (Boolean.getBoolean("rgi.path.frameScene")) {
                scene.updateGeometricState();
                com.jme3.bounding.BoundingBox bounds = new com.jme3.bounding.BoundingBox();
                int[] geometryCount = {0};
                scene.depthFirstTraversal(spatial -> {
                    if (spatial instanceof Geometry && spatial.getQueueBucket() != com.jme3.renderer.queue.RenderQueue.Bucket.Sky
                            && spatial.getWorldBound() != null && Vector3f.isValidVector(spatial.getWorldBound().getCenter())) {
                        bounds.mergeLocal(spatial.getWorldBound());
                        geometryCount[0]++;
                    }
                });
                float radius = Math.max(bounds.getXExtent(), Math.max(bounds.getYExtent(), bounds.getZExtent()));
                if (geometryCount[0] == 0 || !Float.isFinite(radius) || radius <= 0) {
                    throw new AssertionError("Cannot frame a scene without finite geometry bounds");
                }
                camera.setFrustumPerspective(50, (float) WIDTH / HEIGHT, Math.max(.01f, radius / 1000), radius * 20);
                camera.setLocation(bounds.getCenter().add(radius * 1.8f, radius * 1.1f, radius * 2.4f));
                camera.lookAt(bounds.getCenter(), Vector3f.UNIT_Y);
                System.out.println("RGI_SCENE_BOUNDS geometry=" + geometryCount[0] + " bounds=" + bounds + " camera=" + camera.getLocation());
            }
            FrameBuffer reference = target();
            FrameBuffer destination = target();
            com.jme3.renderer.ViewPort referenceView = view(referenceManager, camera, referenceScene, reference);
            com.jme3.renderer.ViewPort view = view(manager, camera.clone(), scene, destination);
            Path output = Path.of(System.getProperty("rgi.path.output", "build/rgi-render-paths"), path.name());
            Files.createDirectories(output);
            boolean exact = true;
            StringBuilder report = new StringBuilder();
            int[] currentFrame = {0};
            if (Boolean.getBoolean("rgi.path.dumpSurfaces")) {
                referenceView.setGBufferObserver((batch, buffer) -> dumpSurfaces(renderer, buffer, output, "opengl-" + currentFrame[0] + "-" + batch));
                view.setGBufferObserver((batch, buffer) -> dumpSurfaces(backend, buffer, output, "vulkan-" + currentFrame[0] + "-" + batch));
            }
            for (int frame = 0; frame < 4; frame++) {
                currentFrame[0] = frame;
                clock.update();
                scene.setLocalRotation(new com.jme3.math.Quaternion().fromAngles(0, frame * .12f, 0));
                scene.updateLogicalState(1f / 60);
                scene.updateGeometricState();
                referenceScene.setLocalRotation(scene.getLocalRotation());
                referenceScene.updateLogicalState(1f / 60);
                referenceScene.updateGeometricState();
                referenceManager.render(1f / 60, true);
                if (frame == 0 && Boolean.getBoolean("rgi.path.dumpEnvironment")) {
                    dumpEnvironment(referenceScene, output, "opengl");
                }
                byte[] expected = read(renderer, reference);
                if (Boolean.getBoolean("rgi.path.floatTarget")) {
                    dumpTextures(renderer, new com.jme3.texture.Texture[]{reference.getColorTarget(0).getTexture()}, output, "opengl-" + frame + "-final");
                }
                Files.write(output.resolve("opengl-" + frame + ".rgba"), expected);
                checkPath(referenceManager, referenceView, path);
                manager.render(1f / 60, true);
                if (frame == 0 && Boolean.getBoolean("rgi.path.dumpEnvironment")) {
                    dumpEnvironment(scene, output, "vulkan");
                }
                byte[] actual = read(backend, destination);
                if (Boolean.getBoolean("rgi.path.floatTarget")) {
                    dumpTextures(backend, new com.jme3.texture.Texture[]{destination.getColorTarget(0).getTexture()}, output, "vulkan-" + frame + "-final");
                }
                Files.write(output.resolve("vulkan-" + frame + ".rgba"), actual);
                checkPath(manager, view, path);
                int covered = 0;
                for (int i = 0; i < expected.length; i += 4) {
                    if ((expected[i] & 255) > 40 || (expected[i + 1] & 255) > 40 || (expected[i + 2] & 255) > 40) {
                        covered++;
                    }
                }
                if (covered < 500) {
                    throw new AssertionError("Viewport reference has insufficient coverage: " + path + " frame=" + frame);
                }
                int mismatched = 0;
                int maximum = 0;
                for (int i = 0; i < expected.length; i += 4) {
                    boolean different = false;
                    for (int channel = 0; channel < 4; channel++) {
                        int difference = Math.abs((expected[i + channel] & 255) - (actual[i + channel] & 255));
                        maximum = Math.max(maximum, difference);
                        different |= difference != 0;
                    }
                    mismatched += different ? 1 : 0;
                }
                exact &= mismatched == 0;
                report.append("frame=").append(frame).append(" differingPixels=").append(mismatched)
                        .append(" maxChannelError=").append(maximum).append(" coveredPixels=").append(covered).append('\n');
                backend.postFrame();
            }
            Files.writeString(output.resolve("parity.txt"), report.toString());
            referenceManager.removeMainView(referenceView);
            manager.removeMainView(view);
            renderer.setFrameBuffer(null);
            backend.setFrameBuffer(null);
            renderer.deleteFrameBuffer(reference);
            backend.deleteFrameBuffer(destination);
            if (!exact) {
                throw new AssertionError("Viewport pixels differ: " + path + "\n" + report);
            }
            System.out.println("RGI_RENDER_PATH_OK path=" + path + " frames=4 exact=true sceneServices=false");
            stop();
        } catch (Throwable failure) {
            failure.printStackTrace();
            System.exit(1);
        } finally {
            if (device != null) {
                device.RGICloseResourceCommands();
            }
        }
    }

    private com.jme3.scene.Spatial createScene() {
        String assets = System.getProperty("rgi.path.assets");
        if (assets != null) {
            assetManager.registerLocator(assets, com.jme3.asset.plugins.FileLocator.class);
            com.jme3.scene.Spatial loaded = assetManager.loadModel(System.getProperty("rgi.path.model", "Scenes/TestScene6.j3o"));
            if (Boolean.getBoolean("rgi.path.diagnosticNoShadows")) {
                loaded.depthFirstTraversal(spatial -> {
                    for (com.jme3.light.Light light : spatial.getLocalLightList()) {
                        light.setCastShadow(false);
                    }
                });
                System.out.println("RGI_DIAGNOSTIC_NO_SHADOWS acceptance=false");
            }
            int debugValues = Integer.getInteger("rgi.path.diagnosticSurface", -1);
            if (debugValues >= 0) {
                loaded.depthFirstTraversal(spatial -> {
                    if (spatial instanceof Geometry) {
                        Geometry geometry = (Geometry) spatial;
                        Material material = geometry.getMaterial();
                        if (material.getMaterialDef().getMaterialParam("DebugValuesMode") != null) {
                            material = material.clone();
                            material.setInt("DebugValuesMode", debugValues);
                            geometry.setMaterial(material);
                        }
                    }
                });
                System.out.println("RGI_DIAGNOSTIC_SURFACE mode=" + debugValues + " acceptance=false");
            }
            return loaded;
        }
        com.jme3.scene.Node scene = new com.jme3.scene.Node("Path fixture");
        scene.addLight(new AmbientLight(new ColorRGBA(.12f, .12f, .12f, 1)));
        scene.addLight(new DirectionalLight(new Vector3f(-1, -2, -1).normalizeLocal(), ColorRGBA.White));
        for (int i = 0; i < 12; i++) {
            boolean pbr = (i & 1) == 0;
            Material material = new Material(assetManager, pbr ? "Common/MatDefs/Light/PBRLighting.j3md" : "Common/MatDefs/Light/Lighting.j3md");
            ColorRGBA color = new ColorRGBA(.2f + (i % 3) * .3f, .3f + (i % 2) * .3f, .2f, 1);
            if (pbr) {
                material.setColor("BaseColor", color);
                material.setFloat("Metallic", .1f);
                material.setFloat("Roughness", .65f);
            } else {
                material.setBoolean("UseMaterialColors", true);
                material.setColor("Diffuse", color);
                material.setColor("Ambient", color);
                material.setColor("Specular", ColorRGBA.White);
                material.setFloat("Shininess", 16);
            }
            Geometry geometry = new Geometry("Box " + i, new Box(.3f, .35f, .3f));
            geometry.setMaterial(material);
            geometry.setLocalTranslation((i % 4 - 1.5f) * .85f, (i / 4 - 1) * .8f, (i % 3) * -.35f);
            scene.attachChild(geometry);
        }
        for (int i = 0; i < 4; i++) {
            com.jme3.light.PointLight light = new com.jme3.light.PointLight();
            light.setPosition(new Vector3f((i - 1.5f) * .8f, .4f, 1));
            light.setRadius(2);
            light.setColor(new ColorRGBA(.2f, .15f + i * .04f, .1f, 1));
            scene.addLight(light);
        }
        Geometry glass = new Geometry("Transparent overlay", new Box(.7f, .6f, .1f));
        Material transparent = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        transparent.setColor("Color", new ColorRGBA(.15f, .55f, 1, .35f));
        transparent.getAdditionalRenderState().setBlendMode(com.jme3.material.RenderState.BlendMode.Alpha);
        transparent.getAdditionalRenderState().setDepthWrite(false);
        glass.setMaterial(transparent);
        glass.setLocalTranslation(0, 0, .7f);
        glass.setQueueBucket(com.jme3.renderer.queue.RenderQueue.Bucket.Transparent);
        scene.attachChild(glass);
        return scene;
    }

    private static void dumpEnvironment(com.jme3.scene.Spatial scene, Path output, String backend) {
        java.util.Set<com.jme3.light.EnvironmentLight> seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        scene.depthFirstTraversal(spatial -> {
            for (com.jme3.light.Light light : spatial.getLocalLightList()) {
                if (!(light instanceof com.jme3.light.EnvironmentLight) || !seen.add((com.jme3.light.EnvironmentLight) light)) {
                    continue;
                }
                com.jme3.light.EnvironmentLight environment = (com.jme3.light.EnvironmentLight) light;
                String prefix = backend + "-environment-" + seen.size();
                try {
                    if (environment.getShCoeffs() != null) {
                        try (java.io.DataOutputStream bytes = new java.io.DataOutputStream(Files.newOutputStream(output.resolve(prefix + "-sh.bin")))) {
                            for (Vector3f coefficient : environment.getShCoeffs()) {
                                bytes.writeFloat(coefficient.x);
                                bytes.writeFloat(coefficient.y);
                                bytes.writeFloat(coefficient.z);
                            }
                        }
                    }
                    if (environment.getPrefilteredEnvMap() != null) {
                        int face = 0;
                        for (ByteBuffer data : environment.getPrefilteredEnvMap().getImage().getData()) {
                            if (data != null) {
                                ByteBuffer copy = data.duplicate();
                                copy.position(0);
                                byte[] bytes = new byte[copy.remaining()];
                                copy.get(bytes);
                                Files.write(output.resolve(prefix + "-face" + face + ".bin"), bytes);
                            }
                            face++;
                        }
                    }
                } catch (java.io.IOException failure) {
                    throw new java.io.UncheckedIOException(failure);
                }
            }
        });
    }

    private static void checkPath(RenderManager manager, com.jme3.renderer.ViewPort view, com.jme3.renderer.RenderPath requested) {
        if (Boolean.getBoolean("rgi.path.gpuScene")) {
            com.jme3.renderer.pipeline.OpaquePipeline selected = manager.getPipeline(view);
            if (!(selected instanceof com.jme3.renderer.gpuscene.GpuScenePipeline)) {
                throw new AssertionError("GPU Scene was not selected");
            }
            com.jme3.renderer.gpuscene.GpuScenePipeline gpu = (com.jme3.renderer.gpuscene.GpuScenePipeline) selected;
            if (!gpu.isActive() || gpu.getInstanceCount() < 1 || gpu.getBatchCount() < 1) {
                throw new AssertionError("GPU Scene did not register any indirect batches");
            }
        }
        if (requested == com.jme3.renderer.RenderPath.Forward) {
            return;
        }
        com.jme3.renderer.deferred.TiledDeferredProcessor pipeline = manager.getRenderPipeline(view);
        if (pipeline == null || !pipeline.getActiveMode().name().equals(requested.name())) {
            throw new AssertionError("Requested path fell back: " + requested + ", active="
                    + (pipeline == null ? "none" : pipeline.getActiveMode() + " reason=" + pipeline.getFallbackReason()));
        }
    }

    private static void dumpSurfaces(Renderer renderer, com.jme3.renderer.framegraph.RenderTarget source, Path output, String name) {
        com.jme3.texture.Texture[] textures = new com.jme3.texture.Texture[6];
        for (int i = 0; i < 5; i++) {
            textures[i] = source.getColorTexture(i);
        }
        textures[5] = source.getDepthTexture();
        dumpTextures(renderer, textures, output, name);
    }

    private static void dumpTextures(Renderer renderer, com.jme3.texture.Texture[] textures, Path output, String name) {
        FrameBuffer previous = renderer.getCurrentFrameBuffer();
        FrameBuffer capture = new FrameBuffer(WIDTH, HEIGHT, 1);
        capture.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.RGBA8));
        com.jme3.shader.Shader shader = new com.jme3.shader.Shader();
        shader.addSource(com.jme3.shader.Shader.ShaderType.Vertex, "SurfaceBits.vert",
                "in vec3 inPosition; void main() { gl_Position=vec4(inPosition.xy*2.0-1.0,0,1); }", "", "GLSL430");
        shader.addSource(com.jme3.shader.Shader.ShaderType.Fragment, "SurfaceBits.frag",
                "uniform sampler2D m_Source; uniform int m_Component; out vec4 result;\n"
                + "void main() { uint bits=floatBitsToUint(texelFetch(m_Source,ivec2(gl_FragCoord.xy),0)[m_Component]);\n"
                + "result=vec4(uvec4(bits,bits>>8,bits>>16,bits>>24)&uvec4(255))/255.0; }", "", "GLSL430");
        shader.getUniform("m_Source").setValue(com.jme3.shader.VarType.Int, 0);
        com.jme3.scene.Mesh quad = new com.jme3.scene.shape.Quad(1, 1);
        try {
            renderer.setFrameBuffer(capture);
            renderer.prepareRenderState(com.jme3.material.RenderState.NULL);
            for (int surface = 0; surface < textures.length; surface++) {
                renderer.setTexture(0, textures[surface]);
                for (int component = 0; component < (textures[surface].getImage().getFormat().isDepthFormat() ? 1 : 4); component++) {
                    shader.getUniform("m_Component").setValue(com.jme3.shader.VarType.Int, component);
                    renderer.prepareShader(shader);
                    renderer.renderMesh(quad, 0, 1, null);
                    Files.write(output.resolve(name + "-surface" + surface + "-c" + component + ".bits"), read(renderer, capture));
                }
            }
        } catch (Exception failure) {
            throw new IllegalStateException("Surface capture failed", failure);
        } finally {
            renderer.setFrameBuffer(previous);
            renderer.deleteFrameBuffer(capture);
            renderer.deleteShader(shader);
        }
    }

    private static com.jme3.renderer.ViewPort view(RenderManager manager, Camera camera, com.jme3.scene.Spatial scene, FrameBuffer target) {
        com.jme3.renderer.ViewPort view = manager.createMainView("RGI viewport", camera);
        view.setOutputFrameBuffer(target);
        view.setClearFlags(true, true, true);
        view.setBackgroundColor(new ColorRGBA(.02f, .03f, .04f, 1));
        view.attachScene(scene);
        return view;
    }

    private static FrameBuffer target() {
        int samples = Integer.getInteger("rgi.path.samples", 1);
        FrameBuffer target = new FrameBuffer(WIDTH, HEIGHT, samples);
        if (Boolean.getBoolean("rgi.path.floatTarget")) {
            target.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(new com.jme3.texture.Texture2D(WIDTH, HEIGHT, samples, Image.Format.RGBA32F)));
        } else {
            target.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.RGBA8));
        }
        target.setDepthTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.Depth32F));
        return target;
    }

    private static byte[] read(Renderer renderer, FrameBuffer target) {
        if (target.getSamples() > 1) {
            FrameBuffer previous = renderer.getCurrentFrameBuffer();
            FrameBuffer resolved = new FrameBuffer(WIDTH, HEIGHT, 1);
            resolved.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(target.getColorTarget(0).getFormat()));
            try {
                renderer.copyFrameBuffer(target, resolved, true, false);
                return read(renderer, resolved);
            } finally {
                renderer.setFrameBuffer(previous);
                renderer.deleteFrameBuffer(resolved);
            }
        }
        if (target.getColorTarget(0).getFormat() != Image.Format.RGBA8) {
            FrameBuffer previous = renderer.getCurrentFrameBuffer();
            FrameBuffer converted = new FrameBuffer(WIDTH, HEIGHT, 1);
            converted.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.RGBA8));
            try {
                renderer.copyFrameBuffer(target, converted, true, false);
                return read(renderer, converted);
            } finally {
                renderer.setFrameBuffer(previous);
                renderer.deleteFrameBuffer(converted);
            }
        }
        ByteBuffer bytes = BufferUtils.createByteBuffer(WIDTH * HEIGHT * 4);
        renderer.readFrameBufferWithFormat(target, bytes, Image.Format.RGBA8);
        byte[] result = new byte[bytes.remaining()];
        bytes.get(result);
        return result;
    }

    private static final class FixedTimer extends com.jme3.system.Timer {
        private long ticks;

        @Override
        public long getTime() {
            return ticks;
        }

        @Override
        public long getResolution() {
            return 60;
        }

        @Override
        public float getFrameRate() {
            return 60;
        }

        @Override
        public float getTimePerFrame() {
            return 1f / 60;
        }

        @Override
        public void update() {
            ticks++;
        }

        @Override
        public void reset() {
            ticks = 0;
        }
    }
}
