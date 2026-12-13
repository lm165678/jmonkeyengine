package jme3test.post;

import com.jme3.app.LostFocusBehavior;
import com.jme3.app.SimpleApplication;
import com.jme3.asset.ModelKey;
import com.jme3.export.binary.BinaryExporter;
import com.jme3.math.ColorRGBA;
import com.jme3.post.FilterPostProcessor;
import com.jme3.post.WorldSettings;
import com.jme3.renderer.rgi.RGICustomPresent;
import com.jme3.renderer.rgi.RGIPresent;
import com.jme3.scene.Node;
import com.jme3.scene.Spatial;
import com.jme3.system.AppSettings;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.util.BufferUtils;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;

/**
 * Verifies a saved scene's SDR settings on an 8-bit window. Requires desktop
 * OpenGL 4.3 or Vulkan 1.0 with presentation support. Run this class directly
 * or use {@code gradlew :jme3-examples:sceneSdrOutputSmoke} and repeat with
 * {@code -PvulkanDisplay}. No controls. The example checks the output of a
 * uniform linear gray background and exits. Hardware sRGB is optional.
 * <pre>{@code
 * // 第一步：应用启用伽马校正，默认不抖动。
 * settings.setGammaCorrection(true);
 * settings.setSrgbOutputDithering(false);
 * // 第二步：在 simpleInitApp 中加载 SDK 保存了输出选项的场景。
 * Spatial scene = assetManager.loadModel("Scenes/MyScene.j3o");
 * rootNode.attachChild(scene);
 * // 第三步：之后在应用线程移除场景，恢复应用默认值。
 * scene.removeFromParent();
 * }</pre>
 */
public final class TestSceneSdrOutput extends SimpleApplication {
    private boolean vulkan;
    private int frame;
    private int checks;
    private long initialGeneration;
    private Spatial scene;
    private final ByteBuffer pixels = BufferUtils.createByteBuffer(4 * 4 * 4);

    public static void main(String[] args) {
        TestSceneSdrOutput app = new TestSceneSdrOutput();
        app.vulkan = Arrays.asList(args).contains("--vulkan");
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(app.vulkan ? AppSettings.VULKAN_10 : AppSettings.LWJGL_OPENGL43);
        settings.setResolution(320, 180);
        settings.setAudioRenderer(null);
        settings.setGammaCorrection(true);
        settings.setShaderSrgbOutput(true);
        settings.setSrgbOutputDithering(false);
        settings.setHdrDisplayOutput(false);
        app.setSettings(settings);
        app.setShowSettings(false);
        app.setLostFocusBehavior(LostFocusBehavior.Disabled);
        app.start();
    }

    @Override
    public void simpleInitApp() {
        flyCam.setEnabled(false);
        setDisplayFps(false);
        setDisplayStatView(false);
        viewPort.setBackgroundColor(new ColorRGBA(0.5f, 0.5f, 0.5f, 1f));
        if (!vulkan) {
            // The GL final blit has already run when the native swap is requested.
            context.getRGIPresent().setCustomPresent(present -> {
                if (frame % 10 == 0 && frame > 0) {
                    readGlBackBuffer();
                    checkPixels();
                }
                return RGICustomPresent.Action.NATIVE;
            });
        }
    }

    private Spatial loadScene(boolean shader, boolean dither) {
        Node node = new Node("SDR");
        WorldSettings world = new WorldSettings();
        Map<String, Double> options = new HashMap<>();
        options.put("ShaderSrgbOutput", shader ? 1d : 0d);
        options.put("SrgbOutputDithering", dither ? 1d : 0d);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try {
            world.setPostProcessing(new FilterPostProcessor(assetManager), options);
            world.setEnabled(false);
            node.addControl(world);
            new BinaryExporter().save(node, bytes);
        } catch (IOException error) {
            throw new AssertionError(error);
        }
        return assetManager.loadAssetFromStream(new ModelKey("SDR.j3o"), new ByteArrayInputStream(bytes.toByteArray()));
    }

    @Override
    public void simpleUpdate(float tpf) {
        frame++;
        if (vulkan && frame % 10 == 0) {
            // Vulkan composes after custom present. Inspect the previous settled frame.
            checkVulkanOutput();
        }
        switch (frame) {
            case 11:
                scene = loadScene(true, true);
                rootNode.attachChild(scene);
                break;
            case 21:
                scene.removeFromParent();
                scene = loadScene(false, false);
                rootNode.attachChild(scene);
                break;
            case 31:
                scene.removeFromParent();
                break;
            case 41:
                if (checks != 4) {
                    throw new AssertionError("Expected four completed output checks, got " + checks);
                }
                System.out.println("SCENE_SDR_OUTPUT_OK " + context.getRGIPresent().getSurface().backend);
                stop();
                break;
            default:
                break;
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

    private void readGlBackBuffer() {
        int previous = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, 0);
        int buffer = GL11.glGetInteger(GL11.GL_READ_BUFFER);
        try {
            GL11.glReadBuffer(GL11.GL_BACK);
            pixels.clear();
            GL11.glReadPixels(0, 0, 4, 4, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixels);
        } finally {
            GL11.glReadBuffer(buffer);
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, previous);
        }
    }

    private void checkVulkanOutput() {
        RGIPresent endpoint = context.getRGIPresent();
        if (frame == 10) {
            initialGeneration = endpoint.getSurface().generation;
        } else if (frame == 20 && endpoint.getSurface().generation != initialGeneration) {
            throw new AssertionError("Dithering alone replaced the Vulkan surface");
        }
        FrameBuffer output;
        boolean hardware;
        try {
            Class<?> type = Class.forName("com.jme3.renderer.vulkan.RGIVulkanPresentAccess");
            Object access = endpoint.getNativeAccess(type);
            hardware = (boolean) type.getMethod("isHardwareSrgbOutputActive").invoke(access);
            output = (FrameBuffer) type.getMethod("getNativeOutputFrameBuffer").invoke(access);
        } catch (ReflectiveOperationException error) {
            throw new AssertionError(error);
        }
        if (hardware) {
            if (frame != 30 || output.getColorTarget(0).getFormat() != Image.Format.RGBA16F) {
                throw new AssertionError("Unexpected hardware sRGB at frame " + frame);
            }
            checks++;
            System.out.println("SCENE_SDR frame=" + frame + " hardware sRGB");
            return;
        }
        FrameBuffer previous = renderer.getCurrentFrameBuffer();
        try {
            renderer.setFrameBuffer(output);
            renderer.setViewPort(0, 0, 4, 4);
            pixels.clear();
            renderer.readFrameBufferWithFormat(output, pixels, Image.Format.RGBA8);
        } finally {
            renderer.setFrameBuffer(previous);
            renderer.setViewPort(0, 0, cam.getWidth(), cam.getHeight());
        }
        checkPixels();
    }

    private void checkPixels() {
        int low = 255;
        int high = 0;
        for (int i = 0; i < 16; i++) {
            int value = pixels.get(i * 4) & 255;
            low = Math.min(low, value);
            high = Math.max(high, value);
        }
        System.out.println("SCENE_SDR frame=" + frame + " range=" + low + ".." + high);
        if (low < 187 || high > 188 || (frame == 20) != (high != low)
                || context.getSettings().isSrgbOutputDithering() || !context.getSettings().isShaderSrgbOutput()) {
            throw new AssertionError("Incorrect scene encoding, dithering or application fallback at frame " + frame);
        }
        checks++;
    }
}
