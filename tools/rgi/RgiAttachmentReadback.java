package jme3tools.rgi;

import com.jme3.app.SimpleApplication;
import com.jme3.math.ColorRGBA;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.rgi.RGIInterface;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.system.NativeLibraryLoader;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.Arrays;

/**
 * Finite RGB8 readback, unset sampler and byte-index upload comparison.
 * Uses existing materials without changing their authored shaders.
 * Requires GL4.3 and the optional Vulkan module. All native calls run on the
 * application thread; isolated Vulkan resources close before the GL context.
 * <pre>{@code
 * // 第一步：以 examples/native classpath 编译本工具。
 * // 第二步：设置 nativeFolder 指向已解压的 native 库，运行本类。
 * // 第三步：检查 RGB/RGBA 输出、裁剪区域、缓冲区哨兵和 Alpha=1。
 * }</pre>
 * This is resource correctness, not window or FPS acceptance. Controls: none.
 */
public final class RgiAttachmentReadback extends SimpleApplication {
    public static void main(String[] args) {
        String natives = Path.of(System.getProperty("nativeFolder", "build/rgi-execution-20261204/natives"))
                .toAbsolutePath().toString();
        NativeLibraryLoader.setCustomExtractionFolder(natives);
        NativeLibraryLoader.setExtractNativeLibraries(false);
        System.setProperty("org.lwjgl.librarypath", natives);
        RgiAttachmentReadback app = new RgiAttachmentReadback();
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(AppSettings.LWJGL_OPENGL43);
        settings.setResolution(32, 32);
        settings.setAudioRenderer(null);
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
            org.lwjgl.opengl.GL11.glPixelStorei(org.lwjgl.opengl.GL11.GL_PACK_ALIGNMENT, 1);
            device = (RGIInterface) Class.forName("com.jme3.renderer.vulkan.VulkanDrv").getConstructor().newInstance();
            Renderer vk = (Renderer) device.getClass().getMethod("RGICreateRenderer").invoke(device);
            int cases = 0;
            for (int width : new int[]{1, 3, 8}) {
                for (Image.Format output : new Image.Format[]{Image.Format.RGB8, Image.Format.RGBA8}) {
                    byte[] reference = read(renderer, width, output);
                    byte[] actual = read(vk, width, output);
                    if (!Arrays.equals(reference, actual)) {
                        throw new AssertionError("RGB8 readback differs: width=" + width + " output=" + output);
                    }
                    if (output == Image.Format.RGBA8) {
                        for (int alpha = 3; alpha < actual.length; alpha += 4) {
                            if ((actual[alpha] & 255) != 255) {
                                throw new AssertionError("RGB8 readback alpha must be opaque");
                            }
                        }
                    }
                    cases++;
                }
            }
            System.out.println("RGB_ATTACHMENT_READBACK_OK cases=" + cases);
            for (String material : new String[]{"Common/MatDefs/Misc/reflect.j3md", "jme3test/texture/tex3D.j3md"}) {
                byte[] reference = readUnbound(renderer, material);
                byte[] actual = readUnbound(vk, material);
                if (!Arrays.equals(reference, actual)) {
                    throw new AssertionError("Unbound sampler differs: " + material);
                }
                int middle = (16 * 32 + 16) * 4;
                if (actual[middle] != 0 || actual[middle + 1] != 0 || actual[middle + 2] != 0) {
                    throw new AssertionError("Unbound sampler must draw black: " + material);
                }
                System.out.println("UNBOUND_SAMPLER_OK material=" + material);
            }
            byte[][] reference = readByteIndices(renderer);
            byte[][] actual = readByteIndices(vk);
            for (int frame = 0; frame < reference.length; frame++) {
                if (!Arrays.equals(reference[frame], actual[frame])) {
                    throw new AssertionError("Unsigned-byte index rendering differs: frame=" + frame);
                }
            }
            if (!Arrays.equals(actual[0], actual[1]) || !Arrays.equals(actual[2], actual[3])
                    || Arrays.equals(actual[0], actual[2])) {
                throw new AssertionError("Index mutation must change the image and stable reuse must preserve it");
            }
            System.out.println("UNSIGNED_BYTE_INDICES_OK frames=" + actual.length);
            checkBufferSnapshots(renderer, true);
            checkBufferSnapshots(vk, false);
            System.out.println("ASYNC_BUFFER_SNAPSHOT_OK backends=2");
            byte[] halfReference = readHalfColor(renderer);
            byte[] halfActual = readHalfColor(vk);
            if (!Arrays.equals(halfReference, halfActual)) {
                throw new AssertionError("Half-float color readback to float differs");
            }
            System.out.println("HALF_COLOR_FLOAT_READBACK_OK");
            for (Image.Format depth : new Image.Format[]{Image.Format.Depth16, Image.Format.Depth24,
                Image.Format.Depth32F, Image.Format.Depth24Stencil8}) {
                float[] glDepth = readDepth(renderer, depth);
                float[] vkDepth = readDepth(vk, depth);
                float tolerance = depth == Image.Format.Depth16 ? 1f / 65535f : 0.000001f;
                for (int i = 0; i < glDepth.length; i++) {
                    if (!Float.isFinite(vkDepth[i]) || Math.abs(glDepth[i] - vkDepth[i]) > tolerance) {
                        throw new AssertionError("Depth32F readback differs: source=" + depth + " pixel=" + i
                                + " gl=" + glDepth[i] + " vk=" + vkDepth[i]);
                    }
                }
                int middle = 15 * 30 + 15;
                if (vkDepth[0] != 1 || vkDepth[middle] <= 0 || vkDepth[middle] >= 1) {
                    throw new AssertionError("Depth readback must include clear and rendered samples");
                }
                System.out.println("DEPTH_FLOAT_READBACK_OK source=" + depth);
            }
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

    private static byte[] readHalfColor(Renderer renderer) {
        FrameBuffer target = new FrameBuffer(3, 2, 1);
        target.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.RGBA16F));
        ByteBuffer pixels = BufferUtils.createByteBuffer(48);
        try {
            renderer.setFrameBuffer(target);
            renderer.setViewPort(0, 0, 3, 2);
            renderer.setBackgroundColor(new ColorRGBA(0.25f, 0.5f, 2.5f, -0.125f));
            renderer.clearBuffers(true, false, false);
            for (int i = 0; i < pixels.capacity(); i++) {
                pixels.put(i, (byte) 73);
            }
            pixels.position(8).limit(40);
            renderer.setViewPort(1, 0, 1, 2);
            renderer.readFrameBufferWithFormat(target, pixels, Image.Format.RGBA32F);
            ByteBuffer all = pixels.duplicate().clear().order(java.nio.ByteOrder.nativeOrder());
            for (int i = 0; i < 8; i++) {
                if (all.get(i) != 73 || all.get(40 + i) != 73) {
                    throw new AssertionError("Half-color readback overwrote destination guards");
                }
            }
            if (all.getFloat(8) != 0.25f || all.getFloat(12) != 0.5f
                    || all.getFloat(16) != 2.5f || all.getFloat(20) != -0.125f) {
                throw new AssertionError("Half-color readback must preserve HDR and negative values");
            }
            byte[] result = new byte[32];
            all.position(8).get(result);
            return result;
        } finally {
            BufferUtils.destroyDirectBuffer(pixels);
            renderer.deleteFrameBuffer(target);
            renderer.postFrame();
        }
    }

    private float[] readDepth(Renderer renderer, Image.Format depth) {
        com.jme3.renderer.RenderManager manager = new com.jme3.renderer.RenderManager(renderer);
        com.jme3.renderer.Camera camera = new com.jme3.renderer.Camera(32, 32);
        camera.setParallelProjection(true);
        camera.setFrustum(0.1f, 10, -1, 1, 1, -1);
        camera.setLocation(new com.jme3.math.Vector3f(0, 0, 3));
        camera.lookAt(com.jme3.math.Vector3f.ZERO, com.jme3.math.Vector3f.UNIT_Y);
        manager.setCamera(camera, false);
        com.jme3.scene.Geometry geometry = new com.jme3.scene.Geometry("depth-readback", new com.jme3.scene.shape.Quad(1, 1));
        geometry.setLocalTranslation(-0.5f, -0.5f, 0);
        geometry.setMaterial(new com.jme3.material.Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md"));
        geometry.updateGeometricState();
        FrameBuffer target = new FrameBuffer(32, 32, 1);
        target.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.RGBA8));
        target.setDepthTarget(FrameBuffer.FrameBufferTarget.newTarget(depth));
        ByteBuffer pixels = BufferUtils.createByteBuffer(30 * 30 * 4 + 16);
        try {
            renderer.setFrameBuffer(target);
            renderer.setViewPort(0, 0, 32, 32);
            renderer.clearBuffers(true, true, true);
            manager.renderGeometry(geometry);
            for (int i = 0; i < pixels.capacity(); i++) {
                pixels.put(i, (byte) 73);
            }
            pixels.position(8).limit(pixels.capacity() - 8);
            renderer.setViewPort(1, 1, 30, 30);
            renderer.readFrameBufferWithFormat(target, pixels, Image.Format.Depth32F);
            ByteBuffer all = pixels.duplicate().clear().order(java.nio.ByteOrder.nativeOrder());
            for (int i = 0; i < 8; i++) {
                if (all.get(i) != 73 || all.get(all.capacity() - 8 + i) != 73) {
                    throw new AssertionError("Depth readback overwrote destination guards");
                }
            }
            float[] values = new float[30 * 30];
            all.position(8).asFloatBuffer().get(values);
            return values;
        } finally {
            BufferUtils.destroyDirectBuffer(pixels);
            renderer.deleteFrameBuffer(target);
            renderer.postFrame();
        }
    }

    private static void checkBufferSnapshots(Renderer renderer, boolean gl) throws InterruptedException {
        com.jme3.shader.bufferobject.BufferObject source = new com.jme3.shader.bufferobject.BufferObject();
        source.initializeEmpty(32);
        source.getData().putInt(8, 1234).putInt(12, 5678);
        source.setUpdateNeeded();
        renderer.updateShaderStorageBufferObjectData(source);
        com.jme3.renderer.BufferReadback first = renderer.requestBufferReadback(source, 8, 8);
        com.jme3.renderer.BufferReadback second = null;
        ByteBuffer bytes = BufferUtils.createByteBuffer(16);
        try {
            source.getData().putInt(8, 77).putInt(12, 88);
            source.setUpdateNeeded();
            renderer.updateShaderStorageBufferObjectData(source);
            second = renderer.requestBufferReadback(source, 8, 8);
            com.jme3.renderer.BufferReadback abandoned = renderer.requestBufferReadback(source, 0, 4);
            abandoned.close();
            abandoned.close();
            renderer.deleteBuffer(source);
            renderer.postFrame();
            if (gl) {
                org.lwjgl.opengl.GL11.glFlush();
            }
            long deadline = System.nanoTime() + 5_000_000_000L;
            while (!first.isReady() || !second.isReady()) {
                if (System.nanoTime() >= deadline) {
                    throw new AssertionError("Asynchronous snapshot did not complete");
                }
                Thread.sleep(1);
            }
            for (int pass = 0; pass < 2; pass++) {
                for (int i = 0; i < bytes.capacity(); i++) {
                    bytes.put(i, (byte) 73);
                }
                bytes.position(4);
                (pass == 0 ? first : second).read(bytes);
                if (bytes.position() != 4 || bytes.get(3) != 73 || bytes.get(12) != 73
                        || bytes.getInt(4) != (pass == 0 ? 1234 : 77)
                        || bytes.getInt(8) != (pass == 0 ? 5678 : 88)) {
                    throw new AssertionError("Snapshot must survive later updates/deletion and preserve output bounds");
                }
            }
        } finally {
            first.close();
            if (second != null) {
                second.close();
            }
            source.setData(null);
            BufferUtils.destroyDirectBuffer(bytes);
        }
    }

    private byte[][] readByteIndices(Renderer renderer) {
        com.jme3.renderer.RenderManager manager = new com.jme3.renderer.RenderManager(renderer);
        com.jme3.renderer.Camera camera = new com.jme3.renderer.Camera(32, 32);
        camera.setParallelProjection(true);
        camera.setFrustum(0.1f, 10, -1, 1, 1, -1);
        camera.setLocation(new com.jme3.math.Vector3f(0, 0, 3));
        camera.lookAt(com.jme3.math.Vector3f.ZERO, com.jme3.math.Vector3f.UNIT_Y);
        manager.setCamera(camera, false);
        float[] positions = new float[256 * 3];
        int[] vertices = {0, 128, 255, 1, 129, 254};
        float[] coordinates = {-1, -1, 0, 1, -1, 0, 0, 1, 0, -1, 1, 0, 0, -1, 0, 1, 1, 0};
        for (int i = 0; i < vertices.length; i++) {
            System.arraycopy(coordinates, i * 3, positions, vertices[i] * 3, 3);
        }
        ByteBuffer indices = BufferUtils.createByteBuffer(new byte[]{0, (byte) 128, (byte) 255});
        com.jme3.scene.Mesh mesh = new com.jme3.scene.Mesh();
        mesh.setBuffer(com.jme3.scene.VertexBuffer.Type.Position, 3, positions);
        mesh.setBuffer(com.jme3.scene.VertexBuffer.Type.Index, 3, indices);
        mesh.updateBound();
        com.jme3.scene.Geometry geometry = new com.jme3.scene.Geometry("byte-indices", mesh);
        com.jme3.material.Material material = new com.jme3.material.Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        material.setColor("Color", ColorRGBA.White);
        geometry.setMaterial(material);
        geometry.updateGeometricState();
        FrameBuffer target = new FrameBuffer(32, 32, 1);
        target.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.RGBA8));
        ByteBuffer pixels = BufferUtils.createByteBuffer(32 * 32 * 4);
        byte[][] images = new byte[4][];
        try {
            for (int frame = 0; frame < images.length; frame++) {
                if (frame == 2) {
                    indices.put(0, (byte) 1);
                    indices.put(1, (byte) 129);
                    indices.put(2, (byte) 254);
                    mesh.getBuffer(com.jme3.scene.VertexBuffer.Type.Index).updateData(indices);
                }
                renderer.setFrameBuffer(target);
                renderer.setViewPort(0, 0, 32, 32);
                renderer.setBackgroundColor(ColorRGBA.Black);
                renderer.clearBuffers(true, false, false);
                manager.renderGeometry(geometry);
                pixels.clear();
                renderer.readFrameBufferWithFormat(target, pixels, Image.Format.RGBA8);
                images[frame] = new byte[pixels.capacity()];
                pixels.clear();
                pixels.get(images[frame]);
                renderer.postFrame();
            }
            return images;
        } finally {
            BufferUtils.destroyDirectBuffer(pixels);
            renderer.deleteFrameBuffer(target);
        }
    }

    private byte[] readUnbound(Renderer renderer, String materialPath) {
        com.jme3.renderer.RenderManager manager = new com.jme3.renderer.RenderManager(renderer);
        com.jme3.renderer.Camera camera = new com.jme3.renderer.Camera(32, 32);
        camera.setParallelProjection(true);
        camera.setFrustum(0.1f, 10, -1, 1, 1, -1);
        camera.setLocation(new com.jme3.math.Vector3f(0, 0, 3));
        camera.lookAt(com.jme3.math.Vector3f.ZERO, com.jme3.math.Vector3f.UNIT_Y);
        manager.setCamera(camera, false);
        com.jme3.scene.Geometry quad = new com.jme3.scene.Geometry("unbound-sampler", new com.jme3.scene.shape.Quad(2, 2));
        quad.setLocalTranslation(-1, -1, 0);
        quad.setMaterial(new com.jme3.material.Material(assetManager, materialPath));
        quad.updateGeometricState();
        FrameBuffer target = new FrameBuffer(32, 32, 1);
        target.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.RGBA8));
        ByteBuffer pixels = BufferUtils.createByteBuffer(32 * 32 * 4);
        try {
            renderer.setFrameBuffer(target);
            renderer.setViewPort(0, 0, 32, 32);
            renderer.setBackgroundColor(new ColorRGBA(1, 0, 1, 1));
            renderer.clearBuffers(true, false, false);
            manager.renderGeometry(quad);
            renderer.readFrameBufferWithFormat(target, pixels, Image.Format.RGBA8);
            byte[] result = new byte[pixels.capacity()];
            pixels.clear();
            pixels.get(result);
            return result;
        } finally {
            BufferUtils.destroyDirectBuffer(pixels);
            renderer.deleteFrameBuffer(target);
            renderer.postFrame();
        }
    }

    private static byte[] read(Renderer renderer, int width, Image.Format format) {
        FrameBuffer target = new FrameBuffer(width + 2, 4, 1);
        target.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.RGB8));
        renderer.setFrameBuffer(target);
        renderer.setBackgroundColor(new ColorRGBA(0.25f, 0.5f, 0.75f, 0.125f));
        renderer.clearBuffers(true, false, false);
        int bytes = width * 2 * format.getBitsPerPixel() / 8;
        ByteBuffer buffer = BufferUtils.createByteBuffer(bytes + 16);
        for (int i = 0; i < buffer.capacity(); i++) {
            buffer.put(i, (byte) 73);
        }
        buffer.position(8).limit(8 + bytes);
        try {
            renderer.setViewPort(1, 1, width, 2);
            renderer.readFrameBufferWithFormat(target, buffer, format);
            ByteBuffer all = buffer.duplicate().clear();
            for (int i = 0; i < 8; i++) {
                if (all.get(i) != 73 || all.get(8 + bytes + i) != 73) {
                    throw new AssertionError("Readback overwrote destination guards");
                }
            }
            byte[] result = new byte[bytes];
            all.position(8).get(result);
            return result;
        } finally {
            BufferUtils.destroyDirectBuffer(buffer);
            renderer.deleteFrameBuffer(target);
        }
    }
}
