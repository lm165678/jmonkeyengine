/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package jme3test.renderer;

import com.jme3.app.SimpleApplication;
import com.jme3.material.Material;
import com.jme3.material.RenderState;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.rgi.RGIInterface;
import com.jme3.scene.Geometry;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.shape.Quad;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Retained pass inputs with live GPU-written render targets. Requires OpenGL4.3
 * and the optional Vulkan module; no controls. Uses unchanged Unshaded.j3md.
 * Checks repeated material/state setters, producer updates without CPU uploads,
 * image replacement, sampler changes, queued parameter versions and destination resize against GL and a
 * solid-color CPU oracle. All mutations and rendering stay on the owner thread.
 * <pre>{@code
 * // 第一步：用 examples runtimeClasspath 运行独立验证，不启动 SDK。
 * java -cp <runtime-classpath> jme3test.renderer.TestRGIRetainedPasses --verify
 * // 第二步：普通 Material 持有前一个 Pass 的 RT 纹理，shader 无需修改。
 * material.setTexture("ColorMap", producerTexture);
 * // 第三步：先绘制生产 Pass，再绘制消费 Pass；GPU 屏障仍由后端处理。
 * // 缓存只复用稳定绘制记录，不冻结 RT 内容；参数/图像变化仍需重新准备。
 * // 第四步：删除 jme.vulkan.retainedGeometry 属性并重启，恢复默认关闭状态。
 * }</pre>
 * Output defaults to build/rgi-retained-passes; override rgi.retainedPasses.output.
 * This is a correctness test, not full FrameGraph parallel recording or FPS proof.
 */
public final class TestRGIRetainedPasses extends SimpleApplication {
    public static void main(String[] args) {
        System.setProperty("jme.vulkan.retainedGeometry", "true");
        System.setProperty("jme.vulkan.preparedDrawDiagnostics", "true");
        TestRGIRetainedPasses app = new TestRGIRetainedPasses();
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(AppSettings.LWJGL_OPENGL43);
        settings.setAudioRenderer(null);
        settings.setResolution(64, 64);
        settings.setVSync(false);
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
            Path output = Path.of(System.getProperty("rgi.retainedPasses.output", "build/rgi-retained-passes"));
            Files.createDirectories(output);
            List<byte[]> reference = verify(renderer, "opengl", output);
            List<byte[]> actual = verify(backend, "vulkan", output);
            for (int i = 0; i < reference.size(); i++) {
                if (!Arrays.equals(reference.get(i), actual.get(i))) {
                    throw new AssertionError("Retained pass differs at frame " + i);
                }
            }
            System.out.println("RGI_RETAINED_PASSES_OK frames=" + actual.size() + " exact=true cpuOracle=true");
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

    private List<byte[]> verify(Renderer backend, String name, Path output) throws Exception {
        RenderManager manager = new RenderManager(backend);
        Camera camera = new Camera(32, 16);
        camera.setParallelProjection(true);
        camera.setFrustum(.1f, 10, -1, 1, 1, -1);
        camera.setLocation(new Vector3f(0, 0, 2));
        camera.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
        Texture2D texture = new Texture2D(16, 16, Image.Format.RGBA8);
        texture.setMinFilter(Texture.MinFilter.BilinearNoMipMaps);
        FrameBuffer producer = new FrameBuffer(16, 16, 1);
        producer.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(texture));
        producer.setMipMapsGenerationHint(false);
        FrameBuffer consumer = target(32, 16);
        Material material = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        material.getAdditionalRenderState().setFaceCullMode(RenderState.FaceCullMode.Off);
        com.jme3.ui.Picture geometry = new com.jme3.ui.Picture("Retained consumer");
        geometry.setWidth(2);
        geometry.setHeight(2);
        geometry.setLocalTranslation(-1, -1, 0);
        geometry.setMaterial(material);
        geometry.updateGeometricState();
        List<byte[]> results = new ArrayList<>();
        ColorRGBA[] colors = {ColorRGBA.Red, ColorRGBA.Green, ColorRGBA.Blue};
        for (int frame = 0; frame < 16; frame++) {
            if (frame == 6) {
                Image old = texture.getImage();
                texture.setImage(new Texture2D(16, 16, Image.Format.RGBA8).getImage());
                backend.deleteImage(old);
            }
            if (frame == 9) {
                backend.setFrameBuffer(null);
                backend.deleteFrameBuffer(consumer);
                consumer = target(48, 24);
                camera.resize(48, 24, false);
            }
            if (frame == 12) {
                texture.setMagFilter(Texture.MagFilter.Nearest);
            }
            ColorRGBA color = colors[frame % colors.length];
            backend.setFrameBuffer(producer);
            backend.setBackgroundColor(color);
            backend.clearBuffers(true, false, false);
            material.setTexture("ColorMap", texture);
            material.setColor("Color", ColorRGBA.White);
            material.getAdditionalRenderState().setDepthTest(false);
            material.getAdditionalRenderState().setDepthWrite(false);
            backend.setFrameBuffer(consumer);
            backend.setBackgroundColor(ColorRGBA.Black);
            backend.clearBuffers(true, false, false);
            manager.setCamera(camera, false);
            manager.renderGeometry(geometry);
            ByteBuffer data = BufferUtils.createByteBuffer(consumer.getWidth() * consumer.getHeight() * 4);
            backend.readFrameBuffer(consumer, data);
            byte[] pixels = new byte[data.capacity()];
            data.clear();
            data.get(pixels);
            for (int i = 0; i < pixels.length; i += 4) {
                if ((pixels[i] & 255) != (int) (color.r * 255)
                        || (pixels[i + 1] & 255) != (int) (color.g * 255)
                        || (pixels[i + 2] & 255) != (int) (color.b * 255)
                        || (pixels[i + 3] & 255) != 255) {
                    throw new AssertionError(name + " stale pass input or lost clear at frame " + frame + ", byte=" + i);
                }
            }
            results.add(pixels);
            Files.write(output.resolve(name + "-" + frame + ".rgba"), pixels);
            backend.postFrame();
        }
        backend.setFrameBuffer(null);
        backend.deleteFrameBuffer(producer);
        backend.deleteFrameBuffer(consumer);
        backend.deleteImage(texture.getImage());
        for (VertexBuffer buffer : geometry.getMesh().getBufferList()) {
            backend.deleteBuffer(buffer);
        }
        backend.postFrame();
        results.addAll(verifyQueuedParameters(backend, name, output));
        return results;
    }

    private List<byte[]> verifyQueuedParameters(Renderer backend, String name, Path output) throws Exception {
        RenderManager manager = new RenderManager(backend);
        Camera camera = new Camera(48, 8);
        camera.setParallelProjection(true);
        camera.setFrustum(.1f, 10, -1, 1, 1, -1);
        camera.setLocation(new Vector3f(0, 0, 2));
        camera.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
        Material material = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        material.getAdditionalRenderState().setFaceCullMode(RenderState.FaceCullMode.Off);
        material.getAdditionalRenderState().setDepthTest(false);
        material.getAdditionalRenderState().setDepthWrite(false);
        Geometry geometry = new Geometry("Queued values", new Quad(2, 2));
        geometry.setLocalTranslation(-1, -1, 0);
        geometry.setMaterial(material);
        geometry.updateGeometricState();
        ColorRGBA[] palette = {ColorRGBA.Red, ColorRGBA.Green, ColorRGBA.Blue,
            ColorRGBA.Yellow, ColorRGBA.Magenta, ColorRGBA.Cyan};
        FrameBuffer target = target(48, 8);
        FrameBuffer[] history = new FrameBuffer[8];
        // More updates than retained versions, without a readback between draws
        // or submissions: earlier commands must keep their original parameters.
        for (int frame = 0; frame < history.length; frame++) {
            history[frame] = target(48, 8);
            backend.setFrameBuffer(target);
            backend.clearClipRect();
            manager.setCamera(camera, false);
            for (int stripe = 0; stripe < palette.length; stripe++) {
                backend.setViewPort(stripe * 8, 0, 8, 8);
                material.setColor("Color", palette[(frame + stripe) % palette.length]);
                manager.renderGeometry(geometry);
            }
            backend.copyFrameBuffer(target, history[frame], true, false);
            backend.postFrame();
        }
        List<byte[]> results = new ArrayList<>();
        for (int frame = 0; frame < history.length; frame++) {
            ByteBuffer data = BufferUtils.createByteBuffer(48 * 8 * 4);
            backend.readFrameBuffer(history[frame], data);
            byte[] pixels = new byte[data.capacity()];
            data.clear();
            data.get(pixels);
            Files.write(output.resolve(name + "-queued-" + frame + ".rgba"), pixels);
            for (int y = 0; y < 8; y++) {
                for (int x = 0; x < 48; x++) {
                    ColorRGBA expected = palette[(frame + x / 8) % palette.length];
                    int at = (y * 48 + x) * 4;
                    if ((pixels[at] & 255) != (int) (expected.r * 255)
                            || (pixels[at + 1] & 255) != (int) (expected.g * 255)
                            || (pixels[at + 2] & 255) != (int) (expected.b * 255)
                            || (pixels[at + 3] & 255) != 255) {
                        throw new AssertionError(name + " queued values changed at frame " + frame + ", x=" + x
                                + ", rgba=" + (pixels[at] & 255) + "," + (pixels[at + 1] & 255)
                                + "," + (pixels[at + 2] & 255) + "," + (pixels[at + 3] & 255));
                    }
                }
            }
            results.add(pixels);
        }
        backend.setFrameBuffer(history[0]);
        backend.setViewPort(8, 0, 8, 8);
        backend.setFrameBuffer(history[0]);
        backend.copyFrameBuffer(history[0], target, true, false);
        ByteBuffer stripe = BufferUtils.createByteBuffer(8 * 8 * 4);
        backend.readFrameBuffer(history[0], stripe);
        for (int i = 0; i < stripe.capacity(); i += 4) {
            if (stripe.get(i) != 0 || (stripe.get(i + 1) & 255) != 255
                    || stripe.get(i + 2) != 0 || (stripe.get(i + 3) & 255) != 255) {
                throw new AssertionError(name + " rebinding/copy changed the current viewport");
            }
        }
        backend.setFrameBuffer(null);
        backend.deleteFrameBuffer(target);
        for (FrameBuffer completed : history) {
            backend.deleteFrameBuffer(completed);
        }
        for (VertexBuffer buffer : geometry.getMesh().getBufferList()) {
            backend.deleteBuffer(buffer);
        }
        backend.postFrame();
        return results;
    }

    private static FrameBuffer target(int width, int height) {
        FrameBuffer result = new FrameBuffer(width, height, 1);
        result.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.RGBA8));
        return result;
    }
}
