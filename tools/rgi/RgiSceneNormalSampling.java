package jme3tools.rgi;

import com.jme3.app.SimpleApplication;
import com.jme3.asset.plugins.FileLocator;
import com.jme3.material.Material;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.rgi.RGIInterface;
import com.jme3.scene.Geometry;
import com.jme3.scene.Spatial;
import com.jme3.scene.shape.Quad;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.system.NativeLibraryLoader;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Finite diagnostic of actual scene NormalMap samples through unchanged
 * Unshaded.j3md on two explicit RGBA8 targets. Unlike a compressed-image readback,
 * both references use shader texture sampling. No original scene is saved.
 * This is not a normal-lighting, perspective interpolation or FPS acceptance test.
 * <pre>{@code
 * // 第一步：使用 examples/native classpath 编译本工具，指定已有 nativeFolder。
 * // 第二步：设置 -DassetRoot=... -Dscene=Scenes/TestScene6.j3o 后运行此类。
 * // 第三步：检查每张 NormalMap 的 nearest / trilinear 结果，不把异常当作通过。
 * }</pre>
 * All renderer operations run on the application callback thread. The isolated
 * Vulkan device is closed before the OpenGL context exits. Controls: none.
 */
public final class RgiSceneNormalSampling extends SimpleApplication {
    public static void main(String[] args) {
        String natives = Path.of(System.getProperty("nativeFolder",
                "build/rgi-execution-20261204/natives")).toAbsolutePath().toString();
        NativeLibraryLoader.setCustomExtractionFolder(natives);
        NativeLibraryLoader.setExtractNativeLibraries(false);
        System.setProperty("org.lwjgl.librarypath", natives);
        RgiSceneNormalSampling app = new RgiSceneNormalSampling();
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(AppSettings.LWJGL_OPENGL43);
        settings.setResolution(32, 32);
        settings.setAudioRenderer(null);
        settings.setGammaCorrection(true);
        app.setSettings(settings);
        app.setShowSettings(false);
        app.start(JmeContext.Type.OffscreenSurface);
    }

    @Override
    public void simpleInitApp() {
        RGIInterface device = null;
        boolean failed = false;
        try {
            getSceneServices().setEnabled(false);
            assetManager.registerLocator(System.getProperty("assetRoot"), FileLocator.class);
            Spatial scene = assetManager.loadModel(System.getProperty("scene", "Scenes/TestScene6.j3o"));
            Map<Image, Texture> normals = new IdentityHashMap<>();
            scene.depthFirstTraversal(spatial -> {
                if (spatial instanceof Geometry) {
                    Material material = ((Geometry) spatial).getMaterial();
                    if (material != null && material.getParam("NormalMap") != null) {
                        Texture texture = (Texture) material.getParam("NormalMap").getValue();
                        normals.put(texture.getImage(), texture);
                    }
                }
            });
            device = (RGIInterface) Class.forName("com.jme3.renderer.vulkan.VulkanDrv").getConstructor().newInstance();
            Renderer vk = (Renderer) device.getClass().getMethod("RGICreateRenderer").invoke(device);
            RenderManager vkManager = new RenderManager(vk);
            Camera camera = new Camera(512, 512);
            camera.setParallelProjection(true);
            camera.setFrustum(0.1f, 10, -1, 1, 1, -1);
            camera.setLocation(new Vector3f(0, 0, 3));
            camera.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
            FrameBuffer glTarget = target();
            FrameBuffer vkTarget = target();
            Geometry quad = new Geometry("normal-sampling", new Quad(2, 2));
            quad.setLocalTranslation(-1, -1, 0);
            Material material = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
            material.getAdditionalRenderState().setDepthTest(false);
            material.getAdditionalRenderState().setDepthWrite(false);
            quad.setMaterial(material);
            quad.updateGeometricState();
            int cases = 0;
            int mismatches = 0;
            int nonuniformCases = 0;
            for (Map.Entry<Image, Texture> entry : normals.entrySet()) {
                for (Texture.MinFilter filter : new Texture.MinFilter[]{
                        Texture.MinFilter.NearestNoMipMaps, Texture.MinFilter.Trilinear}) {
                    Texture2D sampled = new Texture2D(entry.getKey());
                    sampled.setMinFilter(filter);
                    sampled.setMagFilter(Texture.MagFilter.Nearest);
                    sampled.setAnisotropicFilter(1);
                    material.setTexture("ColorMap", sampled);
                    byte[] gl = draw(renderer, renderManager, camera, glTarget, quad);
                    byte[] actual = draw(vk, vkManager, camera, vkTarget, quad);
                    int changed = 0;
                    int maximum = 0;
                    for (int i = 0; i < gl.length; i++) {
                        int delta = Math.abs((gl[i] & 255) - (actual[i] & 255));
                        if (delta != 0) {
                            changed++;
                        }
                        maximum = Math.max(maximum, delta);
                    }
                    cases++;
                    boolean nonuniform = false;
                    for (int i = 4; i < gl.length; i += 4) {
                        if (gl[i] != gl[0] || gl[i + 1] != gl[1] || gl[i + 2] != gl[2]) {
                            nonuniform = true;
                            break;
                        }
                    }
                    if (nonuniform) {
                        nonuniformCases++;
                    }
                    if (changed != 0) {
                        mismatches++;
                    }
                    System.out.println("NORMAL_SAMPLE key=" + entry.getValue().getKey() + " filter=" + filter
                            + " changedChannels=" + changed + " max=" + maximum + " nonuniform=" + nonuniform);
                    renderer.postFrame();
                    vk.postFrame();
                }
            }
            renderer.deleteFrameBuffer(glTarget);
            vk.deleteFrameBuffer(vkTarget);
            if (cases == 0 || nonuniformCases == 0) {
                throw new IllegalStateException("No nonuniform scene normal sampling was exercised");
            }
            System.out.println("NORMAL_SAMPLE_COMPLETE images=" + normals.size() + " cases=" + cases
                    + " mismatched=" + mismatches + " nonuniform=" + nonuniformCases + " acceptance=false");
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

    private static FrameBuffer target() {
        FrameBuffer target = new FrameBuffer(512, 512, 1);
        target.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.RGBA8));
        return target;
    }

    private static byte[] draw(Renderer renderer, RenderManager manager, Camera camera,
            FrameBuffer target, Geometry geometry) {
        renderer.setFrameBuffer(target);
        renderer.setViewPort(0, 0, 512, 512);
        renderer.clearClipRect();
        manager.setCamera(camera, false);
        renderer.setBackgroundColor(ColorRGBA.Black);
        renderer.clearBuffers(true, false, false);
        manager.renderGeometry(geometry);
        ByteBuffer pixels = BufferUtils.createByteBuffer(512 * 512 * 4);
        try {
            renderer.readFrameBufferWithFormat(target, pixels, Image.Format.RGBA8);
            pixels.clear();
            byte[] result = new byte[pixels.remaining()];
            pixels.get(result);
            return result;
        } finally {
            BufferUtils.destroyDirectBuffer(pixels);
        }
    }
}
