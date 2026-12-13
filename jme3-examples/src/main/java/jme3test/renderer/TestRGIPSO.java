/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package jme3test.renderer;

import com.jme3.asset.AssetManager;
import com.jme3.asset.DesktopAssetManager;
import com.jme3.material.Material;
import com.jme3.material.RenderState;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.rgi.RGIAccess;
import com.jme3.renderer.rgi.RGIBarrier;
import com.jme3.renderer.rgi.RGIBuffer;
import com.jme3.renderer.rgi.RGICommandContext;
import com.jme3.renderer.rgi.RGIGraphicsPipeline;
import com.jme3.renderer.rgi.RGIInterface;
import com.jme3.renderer.rgi.RGIRenderTarget;
import com.jme3.renderer.rgi.RGIRenderer;
import com.jme3.renderer.rgi.RGIShaderBindings;
import com.jme3.renderer.rgi.RGIShaderProgram;
import com.jme3.renderer.rgi.RGIVertexInput;
import com.jme3.renderer.rgi.RGIVertexLayout;
import com.jme3.renderer.rgi.pso.RGIPSOManager;
import com.jme3.scene.Geometry;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.shape.Quad;
import com.jme3.shader.Shader.ShaderType;
import com.jme3.shader.bufferobject.BufferObject;
import com.jme3.system.AppSettings;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.util.BufferUtils;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

/**
 * Run {@link #main} on a Vulkan graphics/compute device with shaderc. Include
 * the examples runtime classpath and rgiVulkanRuntime. No window or controls.
 * Two independent device lifetimes render ordinary materials. The second
 * preloads the first one's list before creating the scene. Each run checks a
 * compute result and every RGBA8 pixel against CPU expectations. The second
 * also checks reuse of both graphics and compute pipelines. Native driver
 * cache import is optional and cannot establish individual pipeline hits.
 * With --verify a third device also reads the project settings and lists
 * directly from an assets JAR, with no explicit load or preload options.
 * A separate low-level probe exercises non-sorted attributes, independent
 * shader ownership, transfer, retirement, and release before first use.
 *
 * <pre>{@code
 * // 第一步：在设备创建前指定可写的采集目录和清单名，正常绘制并执行计算。
 * AppSettings settings = new AppSettings(true);
 * settings.setRenderer(AppSettings.VULKAN_13);
 * settings.setPsoDirectory("build/pso");
 * settings.setPsoCollection("Scenes/Example");
 * VulkanDrv device = new VulkanDrv(settings);
 * // 用 device.RGICreateRenderer() 创建普通 Renderer，场景绘制见下方 render 方法。
 * // 第二步：在设备线程结束绘制后保存清单，再关闭设备。
 * device.RGIGetPSOManager().finishCollection();
 * device.RGICloseResourceCommands();
 * // 第三步：下次创建设备前改为加载模式。进入场景前在设备线程调用预热。
 * settings.setPsoCollection("");
 * settings.setPsoLoadEnabled(true);
 * VulkanDrv nextDevice = new VulkanDrv(settings);
 * RGIPSOManager manager = nextDevice.RGIGetPSOManager();
 * manager.preloadPSOList("Scenes/Example");
 * // 第四步：退出场景后释放引用。移除 PSO 配置并重建设备可恢复默认关闭状态。
 * manager.releasePSOList("Scenes/Example");
 * nextDevice.RGICloseResourceCommands();
 * // 自动验证：独立进程中运行，目录可用 -Drgi.pso.output=PATH 更改。
 * ./gradlew :jme3-examples:rgiVulkanPSOSmoke
 * }</pre>
 * Applications can also call {@code settings.setPsoPreload("Scenes/Example")}
 * before startup for automatic preload. Unavailable entries use ordinary
 * creation. This diagnostic requires actual reuse and enables counters for
 * that purpose. The default output root is build/rgi-pso.
 */
public final class TestRGIPSO {
    private static final String LIST = "Scenes/Example";
    private static final int WIDTH = 128;
    private static final int HEIGHT = 64;

    private TestRGIPSO() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length > 1 || (args.length == 1 && !"--verify".equals(args[0]))) {
            throw new IllegalArgumentException("Expected --verify or no arguments");
        }
        Path root = Path.of(System.getProperty("rgi.pso.output", "build/rgi-pso"));
        Path output = Files.createTempDirectory(Files.createDirectories(root), "run-");
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(AppSettings.VULKAN_10);
        settings.setPsoDirectory(output.resolve("lists").toString());
        settings.setPsoCacheDirectory(output.resolve("driver").toString());
        settings.setPsoDiagnostics(true);
        settings.setPsoPreload("");
        settings.setPsoLoadEnabled(false);
        settings.setPsoCollection(LIST);
        Result captured = render(settings, true);
        Files.write(output.resolve("capture.rgba"), captured.pixels);

        settings.setPsoCollection("");
        settings.setPsoLoadEnabled(true);
        Result warm = render(settings, false);
        Files.write(output.resolve("preloaded.rgba"), warm.pixels);
        if (captured.count != warm.count || !Arrays.equals(captured.pixels, warm.pixels)) {
            throw new AssertionError("PSO count or image changed after preload in " + output);
        }
        if (args.length == 1) {
            verifyPackagedProject(output, captured.pixels);
        }
        System.out.println("RGI_PSO_OK collected=" + captured.count + " prepared=" + warm.count
                + " computeHits=" + warm.computeHits + " graphicsHits=" + warm.graphicsHits
                + " compute=42 exact=true output=" + output);
    }

    private static void verifyPackagedProject(Path output, byte[] expected) throws Exception {
        // 第一步：模拟发布包，只分发项目配置和通用描述，不带开发机的原生缓存。
        Path jar = output.resolve("assets.jar");
        Path lists = output.resolve("lists");
        try (JarOutputStream stream = new JarOutputStream(Files.newOutputStream(jar));
                var files = Files.walk(lists)) {
            stream.putNextEntry(new JarEntry("PSO/project.properties"));
            stream.write(("load=true\npreload=" + LIST + "\n").getBytes(StandardCharsets.UTF_8));
            stream.closeEntry();
            var entries = files.filter(Files::isRegularFile).iterator();
            while (entries.hasNext()) {
                Path file = entries.next();
                String entry = lists.relativize(file).toString().replace('\\', '/');
                stream.putNextEntry(new JarEntry("PSO/" + entry));
                Files.copy(file, stream);
                stream.closeEntry();
            }
        }
        // 第二步：独立游戏只设置后端，清单从项目配置自动读取。这里同时启用验证计数。
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(AppSettings.VULKAN_10);
        settings.setPsoDiagnostics(true);
        settings.setPsoCacheDirectory("");
        Thread thread = Thread.currentThread();
        ClassLoader previous = thread.getContextClassLoader();
        try (URLClassLoader assets = new URLClassLoader(new URL[]{jar.toUri().toURL()}, previous)) {
            thread.setContextClassLoader(assets);
            Result result = render(settings, false);
            // 第三步：同一清单再次加载时无新增任务，直接复用启动期创建的管线。
            if (result.count != 0 || !Arrays.equals(expected, result.pixels)) {
                throw new AssertionError("Expected automatic project preload and unchanged output");
            }
            System.out.println("RGI_PSO_PACKAGED_OK graphicsHits=" + result.graphicsHits
                    + " computeHits=" + result.computeHits + " exact=true");
        } finally {
            thread.setContextClassLoader(previous);
        }
    }

    private static final class Result {
        int count;
        long computeHits;
        long graphicsHits;
        byte[] pixels;
    }

    private static Result render(AppSettings settings, boolean capture) throws Exception {
        RGIInterface device = (RGIInterface) Class.forName("com.jme3.renderer.vulkan.VulkanDrv")
                .getConstructor(AppSettings.class).newInstance(settings);
        try {
            Renderer renderer = (Renderer) device.getClass().getMethod("RGICreateRenderer").invoke(device);
            RGIPSOManager manager = ((RGIRenderer) renderer).getRGI().RGIGetPSOManager();
            if (manager == null || manager != device.RGIGetPSOManager()
                    || manager.isCollecting() != capture) {
                throw new AssertionError("Expected PSO " + (capture ? "collection" : "loading"));
            }
            Result result = new Result();
            if (!capture) {
                result.count = manager.preloadPSOList(LIST);
                if (manager.failureCount() != 0 || manager.pendingCount() != 0) {
                    throw new AssertionError("Incomplete PSO preload");
                }
            }
            AssetManager assets = new DesktopAssetManager(true);
            RenderManager renderManager = new RenderManager(renderer);
            long before = manager.hitCount();
            verifyCompute(assets, renderManager);
            long afterCompute = manager.hitCount();
            result.pixels = draw(assets, renderManager);
            renderer.postFrame();
            if (capture) {
                result.count = manager.finishCollection();
                if (result.count < 3) {
                    throw new AssertionError("Expected two graphics states and compute, collected " + result.count);
                }
            } else {
                result.computeHits = afterCompute - before;
                result.graphicsHits = manager.hitCount() - afterCompute;
                if (result.computeHits < 1 || result.graphicsHits < 2) {
                    throw new AssertionError("Preloaded pipeline hits for compute=" + result.computeHits
                            + ", graphics=" + result.graphicsHits);
                }
                manager.releasePSOList(LIST);
            }
            verifyExplicit(device, manager, capture);
            return result;
        } finally {
            device.RGICloseResourceCommands();
        }
    }

    // Low-level extension test only. Application materials use .j3md as above.
    private static void verifyExplicit(RGIInterface device, RGIPSOManager manager, boolean capture) throws Exception {
        String list = "Probe/Explicit";
        if (capture) {
            manager.beginCollection(list);
        } else if (manager.preloadPSOList(list) != 1) {
            throw new AssertionError("Missing explicit graphics pipeline");
        }
        RGIShaderProgram.Descriptor shader = new RGIShaderProgram.Descriptor(
                new RGIShaderProgram.Stage(ShaderType.Vertex, "GLSL430",
                        "layout(location=0) in vec2 inPosition; layout(location=1) in vec2 inTexCoord;\n"
                        + "layout(location=0) out vec2 uv;\n"
                        + "void main(){uv=inTexCoord;gl_Position=vec4(inPosition,0,1);}", ""),
                new RGIShaderProgram.Stage(ShaderType.Fragment, "GLSL430",
                        "layout(location=0) in vec2 uv; layout(location=0) out vec4 color;\n"
                        + "void main(){color=vec4(uv,0,1);}", ""));
        long before = manager.hitCount();
        RGIShaderProgram program = device.RGICreateShaderProgram(shader);
        RenderState state = new RenderState();
        state.setDepthTest(false);
        state.setDepthWrite(false);
        state.setFaceCullMode(RenderState.FaceCullMode.Off);
        // Location 1 precedes location 0. The portable key normalizes that order.
        RGIVertexLayout layout = new RGIVertexLayout(
                new RGIVertexLayout.Attribute(1, 0, VertexBuffer.Type.TexCoord, VertexBuffer.Format.Float, 2, 16, 8, 0, false),
                new RGIVertexLayout.Attribute(0, 0, VertexBuffer.Type.Position, VertexBuffer.Format.Float, 2, 16, 0, 0, false));
        RGIGraphicsPipeline pipeline = device.RGICreateGraphicsPipeline(new RGIGraphicsPipeline.Descriptor(
                program, layout, state, RGIGraphicsPipeline.Topology.TRIANGLES, 0,
                new Image.Format[]{Image.Format.RGBA8}, null, 1));
        if (!capture && manager.hitCount() != before + 1) {
            throw new AssertionError("Expected transfer of the explicit pipeline");
        }
        RGIShaderBindings bindings = device.RGICreateShaderBindings(new RGIShaderBindings.Descriptor(program));
        ByteBuffer bytes = BufferUtils.createByteBuffer(48);
        bytes.asFloatBuffer().put(new float[]{-1, -1, 1, 1, 3, -1, 1, 1, -1, 3, 1, 1});
        RGIBuffer buffer = device.RGICreateBufferResource(
                new RGIBuffer.Descriptor(bytes.remaining(), RGIBuffer.Descriptor.Usage.VERTEX), bytes);
        RGIVertexInput input = device.RGICreateVertexInput(new RGIVertexInput.Descriptor(null, null, 0,
                new RGIVertexInput.Attribute(buffer, VertexBuffer.Type.TexCoord, VertexBuffer.Format.Float, 2, 16, 8, 0, false),
                new RGIVertexInput.Attribute(buffer, VertexBuffer.Type.Position, VertexBuffer.Format.Float, 2, 16, 0, 0, false)));
        RGIRenderTarget target = device.RGICreateRenderTargetResource(new RGIRenderTarget.Descriptor(4, 4));
        RGICommandContext commands = device.RGIGetCommandContext();
        device.RGITransitionResource(target, RGIAccess.COLOR_ATTACHMENT);
        device.RGIBeginResourcePass(target, 0, 0, 0, 1);
        commands.RGISetGraphicsPipeline(pipeline);
        commands.RGISetVertexInput(input);
        commands.RGISetShaderBindings(bindings);
        commands.RGIDrawPrimitive(0, 3, 1);
        device.RGIEndResourcePass();
        device.RGITransitionResource(target, RGIAccess.TRANSFER_SOURCE);
        ByteBuffer result = BufferUtils.createByteBuffer(64);
        device.RGIReadRenderTargetResource(target, result);
        for (int i = 0; i < 64; i += 4) {
            if (result.get(i) != -1 || result.get(i + 1) != -1 || result.get(i + 2) != 0 || result.get(i + 3) != -1) {
                throw new AssertionError("Unexpected explicit pipeline output");
            }
        }
        if (capture && manager.finishCollection() != 1) {
            throw new AssertionError("Expected one explicit pipeline");
        }
        device.RGIDestroyResource(bindings);
        device.RGIDestroyResource(pipeline);
        device.RGIDestroyResource(program);
        if (!capture) {
            if (manager.preloadPSOList(list) != 1) {
                throw new AssertionError("Retired pipeline was still marked ready");
            }
            manager.releasePSOList(list);
            // The device continues to work after optional preloading is shut down.
            manager.close();
            RGIShaderProgram first = device.RGICreateShaderProgram(shader);
            RGIShaderProgram second = device.RGICreateShaderProgram(shader);
            if (first == second) {
                throw new AssertionError("Two independent shader owners shared a destroyable handle");
            }
            device.RGIDestroyResource(first);
            device.RGIDestroyResource(second);
        }
    }

    private static void verifyCompute(AssetManager assets, RenderManager manager) {
        Renderer renderer = manager.getRenderer();
        BufferObject values = new BufferObject();
        values.initializeEmpty(64);
        Material compute = new Material(assets, "Materials/FrameGraph/VersionCompute.j3md");
        compute.setShaderStorageBufferObject("Values", values);
        compute.setBoolean("Increment", false);
        compute.dispatchCompute(manager, 1, 1, 1);
        renderer.resourceBarrier(RGIBarrier.STORAGE_BUFFER);
        compute.setBoolean("Increment", true);
        compute.dispatchCompute(manager, 1, 1, 1);
        renderer.resourceBarrier(RGIBarrier.BUFFER_TRANSFER | RGIBarrier.STORAGE_BUFFER);
        ByteBuffer result = BufferUtils.createByteBuffer(64);
        renderer.readBufferData(values, 0, result);
        if (result.getInt(0) != 42) {
            throw new AssertionError("Incorrect compute result " + result.getInt(0));
        }
        renderer.deleteBuffer(values);
    }

    private static byte[] draw(AssetManager assets, RenderManager manager) {
        Renderer renderer = manager.getRenderer();
        FrameBuffer target = new FrameBuffer(WIDTH, HEIGHT, 1);
        target.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.RGBA8));
        target.setDepthTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.Depth32F));
        Camera camera = new Camera(WIDTH, HEIGHT);
        camera.setParallelProjection(true);
        camera.setFrustum(.1f, 10, -2, 2, 1, -1);
        camera.setLocation(new Vector3f(0, 0, 2));
        camera.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
        renderer.setFrameBuffer(target);
        manager.setCamera(camera, false);
        renderer.setBackgroundColor(ColorRGBA.Black);
        renderer.clearBuffers(true, true, false);
        manager.renderGeometry(quad(assets, ColorRGBA.Red, -1.5f, true));
        manager.renderGeometry(quad(assets, ColorRGBA.Green, .5f, true));
        // The blue bar is farther away. Its disabled depth test must survive preload.
        manager.renderGeometry(quad(assets, ColorRGBA.Blue, -1, false));
        ByteBuffer data = BufferUtils.createByteBuffer(WIDTH * HEIGHT * 4);
        renderer.readFrameBufferWithFormat(target, data, Image.Format.RGBA8);
        byte[] pixels = new byte[data.capacity()];
        data.clear().get(pixels);
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < WIDTH; x++) {
                boolean side = y >= 16 && y < 48;
                boolean blue = x >= 32 && x < 96 && y >= 24 && y < 40;
                boolean red = !blue && side && x >= 16 && x < 48;
                boolean green = !blue && side && x >= 80 && x < 112;
                int index = (y * WIDTH + x) * 4;
                if ((pixels[index] & 255) != (red ? 255 : 0)
                        || (pixels[index + 1] & 255) != (green ? 255 : 0)
                        || (pixels[index + 2] & 255) != (blue ? 255 : 0)
                        || (pixels[index + 3] & 255) != 255) {
                    throw new AssertionError("Unexpected pixel at " + x + ", " + y + " RGBA="
                            + (pixels[index] & 255) + "," + (pixels[index + 1] & 255) + ","
                            + (pixels[index + 2] & 255) + "," + (pixels[index + 3] & 255));
                }
            }
        }
        return pixels;
    }

    private static Geometry quad(AssetManager assets, ColorRGBA color, float x, boolean depthTest) {
        Material material = new Material(assets, "Common/MatDefs/Misc/Unshaded.j3md");
        material.setColor("Color", color);
        material.getAdditionalRenderState().setFaceCullMode(RenderState.FaceCullMode.Off);
        material.getAdditionalRenderState().setDepthTest(depthTest);
        Quad mesh = depthTest ? new Quad(1, 1) : new Quad(2, .5f);
        Geometry geometry = new Geometry("PSO quad", mesh);
        geometry.setMaterial(material);
        geometry.setLocalTranslation(x, -mesh.getHeight() / 2, depthTest ? 0 : -.5f);
        geometry.updateGeometricState();
        return geometry;
    }
}
