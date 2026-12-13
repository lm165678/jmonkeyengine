/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package jme3test.renderer;

import com.jme3.app.SimpleApplication;
import com.jme3.input.KeyInput;
import com.jme3.input.controls.ActionListener;
import com.jme3.input.controls.KeyTrigger;
import com.jme3.material.Material;
import com.jme3.math.ColorRGBA;
import com.jme3.math.FastMath;
import com.jme3.renderer.rgi.RGIPresent;
import com.jme3.scene.Geometry;
import com.jme3.scene.shape.Quad;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.util.Arrays;

/**
 * Standalone Vulkan display output demo. Run main with jme3-vulkan on the
 * runtime classpath and a Vulkan display with an 8-bit UNORM surface. The
 * lower strip contains linear gray patches from black to 4 times white.
 * Press 1 for shader sRGB (default), 2 to prefer hardware sRGB, 3 to toggle
 * HDR, R to restart in SDR, or Escape to quit. HDR requires an active Windows
 * HDR display and an FP16 scRGB surface. Fallback keeps the previous SDR
 * preference. Unavailable hardware sRGB falls back to shader encoding.
 *
 * <pre>{@code
 * // 第一步：启动前选择 Vulkan，打开伽马校正，默认用 shader 输出 SDR。
 * AppSettings settings = new AppSettings(true);
 * settings.setRenderer(AppSettings.VULKAN_10);
 * settings.setGammaCorrection(true);
 * app.setSettings(settings);
 * app.setShowSettings(false);
 * app.start();
 * // 第二步：运行中在渲染线程切换输出，后续帧查看 RGIPresent.getSurface().encoding。
 * app.enqueue(() -> {
 *     AppSettings live = app.getContext().getSettings();
 *     live.setShaderSrgbOutput(false);
 *     live.setHdrDisplayOutput(true);
 * });
 * // 第三步：恢复默认 SDR，可实时切换，也可结合窗口尺寸调整重启上下文。
 * app.enqueue(() -> {
 *     AppSettings live = app.getContext().getSettings();
 *     live.setHdrDisplayOutput(false);
 *     live.setShaderSrgbOutput(true);
 *     app.getContext().restart();
 * });
 * }</pre>
 *
 * Run {@code ./gradlew :jme3-examples:rgiVulkanDisplayOutputSmoke} for a
 * finite check of live switches, restart, native presents and the host image
 * before the WSI blit. This does not measure panel brightness. For strict
 * hardware verification add {@code --args="--verify --require-hardware-srgb --require-hdr"}.
 */
public final class TestVulkanDisplayOutput extends SimpleApplication {
    private static final ColorRGBA BACKGROUND = new ColorRGBA(.18f, .5f, 1.5f, 1f);
    private boolean verify;
    private boolean requireHardware;
    private boolean requireHdr;
    private boolean hardwareAvailable;
    private int frame;
    private long lastPresents;
    private long lastGeneration;

    public static void main(String[] args) {
        TestVulkanDisplayOutput app = new TestVulkanDisplayOutput();
        var options = Arrays.asList(args);
        app.requireHardware = options.contains("--require-hardware-srgb");
        app.requireHdr = options.contains("--require-hdr");
        app.verify = app.requireHardware || app.requireHdr || options.contains("--verify");
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(AppSettings.VULKAN_10);
        settings.setRgiBypass(true);
        settings.setGammaCorrection(true);
        settings.setTitle("Vulkan display output | 1 shader, 2 hardware, 3 HDR, R restart");
        settings.setResolution(640, 360);
        settings.setAudioRenderer(null);
        app.setSettings(settings);
        app.setShowSettings(false);
        app.setPauseOnLostFocus(false);
        app.start();
    }

    @Override
    public void simpleInitApp() {
        getSceneServices().setEnabled(false);
        setDisplayFps(false);
        setDisplayStatView(false);
        flyCam.setEnabled(false);
        viewPort.setBackgroundColor(BACKGROUND);
        for (int i = 0; i <= 16; i++) {
            float gray = i * .25f;
            Material material = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
            material.setColor("Color", new ColorRGBA(gray, gray, gray, 1f));
            Geometry patch = new Geometry("Linear gray " + gray, new Quad(36, 80));
            patch.setMaterial(material);
            patch.setLocalTranslation(14 + i * 36, 16, 0);
            guiNode.attachChild(patch);
        }
        if (!verify) {
            inputManager.addMapping("Shader", new KeyTrigger(KeyInput.KEY_1));
            inputManager.addMapping("Hardware", new KeyTrigger(KeyInput.KEY_2));
            inputManager.addMapping("HDR", new KeyTrigger(KeyInput.KEY_3));
            inputManager.addMapping("Restart", new KeyTrigger(KeyInput.KEY_R));
            ActionListener controls = (name, pressed, tpf) -> {
                if (pressed) {
                    select(name);
                }
            };
            inputManager.addListener(controls, "Shader", "Hardware", "HDR", "Restart");
        }
    }

    private void select(String name) {
        AppSettings live = context.getSettings();
        if ("HDR".equals(name)) {
            live.setHdrDisplayOutput(!live.isHdrDisplayOutput());
            return;
        }
        live.setHdrDisplayOutput(false);
        live.setShaderSrgbOutput(!"Hardware".equals(name));
        if ("Restart".equals(name)) {
            live.setResolution(704, 396);
            context.restart();
        }
    }

    @Override
    public void simpleUpdate(float tpf) {
        if (!verify) {
            return;
        }
        switch (++frame) {
            case 12:
                checkOutput("shader", true, false);
                select("Hardware");
                break;
            case 24:
                hardwareAvailable = checkOutput("hardware", false, false);
                select("HDR");
                break;
            case 36:
                checkOutput("hdr-request", false, true);
                select("HDR");
                break;
            case 48:
                checkOutput("sdr-restored", false, false);
                select("Restart");
                break;
            case 60:
                checkOutput("restart", true, false);
                System.out.println("VULKAN_DISPLAY_OUTPUT_OK");
                stop();
                break;
            default:
                break;
        }
    }

    private boolean checkOutput(String step, boolean shader, boolean requestHdr) {
        RGIPresent endpoint = context.getRGIPresent();
        if (context.getType() != JmeContext.Type.Display || endpoint == null || endpoint.getCustomPresent() != null) {
            throw new AssertionError("Expected ordinary native Display presentation");
        }
        RGIPresent.Surface surface = endpoint.getSurface();
        boolean hdr = surface.encoding == RGIPresent.ColorEncoding.SCRGB;
        if (surface.backend != RGIPresent.Backend.VULKAN || (!hdr && surface.encoding != RGIPresent.ColorEncoding.SRGB)
                || (hdr && !requestHdr) || (!hdr && requestHdr && requireHdr)) {
            throw new AssertionError(step + " unexpected surface " + surface.backend + " " + surface.encoding);
        }
        if (context.getSettings().isHdrDisplayOutput() != requestHdr
                || context.getSettings().isShaderSrgbOutput() != shader) {
            throw new AssertionError(step + " lost output preferences");
        }
        // The optional Vulkan module is loaded only by the Vulkan example tasks.
        try {
            Class<?> type = Class.forName("com.jme3.renderer.vulkan.RGIVulkanPresentAccess");
            Object access = endpoint.getNativeAccess(type);
            long presents = (long) type.getMethod("getNativePresentCount").invoke(access);
            boolean hardware = (boolean) type.getMethod("isHardwareSrgbOutputActive").invoke(access);
            float white = (float) type.getMethod("getSdrWhiteLevel").invoke(access);
            float headroom = (float) type.getMethod("getHdrHeadroom").invoke(access);
            FrameBuffer output = (FrameBuffer) type.getMethod("getNativeOutputFrameBuffer").invoke(access);
            if (presents <= lastPresents || output == null || output.getWidth() != surface.width
                    || output.getHeight() != surface.height || surface.generation < lastGeneration
                    || ("restart".equals(step) && surface.generation == lastGeneration)) {
                throw new AssertionError(step + " native frame did not advance or match the active surface");
            }
            if ((hardware && (shader || hdr)) || (!hardware && !shader && !hdr && requireHardware)
                    || (!hdr && !shader && frame > 24 && hardware != hardwareAvailable)) {
                throw new AssertionError(step + " incorrect hardware sRGB state " + hardware);
            }
            if (hdr && (!Float.isFinite(white) || white <= 0f || !Float.isFinite(headroom) || headroom <= 1f)) {
                throw new AssertionError("Invalid HDR display metadata");
            }
            checkPixel(output, hardware, hdr, white, headroom);
            System.out.println("VULKAN_DISPLAY_OUTPUT step=" + step + " encoding=" + surface.encoding
                    + " hardwareSrgb=" + hardware + " white=" + white + " headroom=" + headroom
                    + " generation=" + surface.generation + " presents=" + presents);
            lastPresents = presents;
            lastGeneration = surface.generation;
            return hardware;
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError("Vulkan presentation access unavailable", failure);
        }
    }

    private void checkPixel(FrameBuffer output, boolean hardware, boolean hdr, float white, float headroom) {
        // Hardware sRGB conversion happens during the blit. Its input must still be linear.
        Image.Format format = hardware || hdr ? Image.Format.RGBA16F : Image.Format.RGBA8;
        if (output.getColorTarget(0).getFormat() != format) {
            throw new AssertionError("Expected native source format " + format);
        }
        FrameBuffer previous = renderer.getCurrentFrameBuffer();
        ByteBuffer pixel = BufferUtils.createByteBuffer(format.getBitsPerPixel() / 8);
        try {
            renderer.setFrameBuffer(output);
            renderer.setViewPort(output.getWidth() / 2, output.getHeight() / 2, 1, 1);
            renderer.readFrameBufferWithFormat(output, pixel, format);
        } finally {
            renderer.setFrameBuffer(previous);
            renderer.setViewPort(0, 0, cam.getWidth(), cam.getHeight());
        }
        float scale = 1f;
        if (hdr) {
            float available = headroom - 1f;
            float aboveWhite = BACKGROUND.b - 1f;
            scale = white * (1f + available * aboveWhite / (available + aboveWhite)) / BACKGROUND.b;
        }
        float[] expected = format == Image.Format.RGBA8 ? new float[] {118, 188, 255}
                : new float[] {BACKGROUND.r * scale, BACKGROUND.g * scale, BACKGROUND.b * scale};
        for (int c = 0; c < expected.length; c++) {
            float value = format == Image.Format.RGBA8 ? pixel.get(c) & 255
                    : FastMath.convertHalfToFloat(pixel.getShort(c * 2));
            float tolerance = format == Image.Format.RGBA8 ? 1f : .002f * Math.max(1f, expected[c]);
            if (!Float.isFinite(value) || Math.abs(value - expected[c]) > tolerance) {
                throw new AssertionError(format + " channel " + c + " expected " + expected[c] + ", got " + value);
            }
        }
    }

    @Override
    public void handleError(String message, Throwable failure) {
        failure.printStackTrace();
        System.exit(1);
    }
}
