/* Copyright (c) 2026 jMonkeyEngine. All rights reserved. */
package jme3test.environment;

import com.jme3.app.SimpleApplication;
import com.jme3.environment.sky.SkySettings;
import com.jme3.math.FastMath;
import com.jme3.math.Vector3f;
import com.jme3.post.FilterPostProcessor;
import com.jme3.post.filters.CinematicBloomFilter;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.RenderPath;
import com.jme3.scene.Spatial;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture2D;
import com.jme3.util.BufferUtils;
import com.jme3.util.SkyFactory;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Fixed-sun camera-rotation regression. Requires GL3 and filtered FP16 targets
 * for PhysicalAtmosphere; rendering and readback run on the owning render thread.
 * Entry point: {@code jme3test.environment.TestSkySunStability}.
 * Automated command: {@code ./gradlew :jme3-examples:skySunStabilitySmoke}.
 * This automatic fixture has no interactive input controls.
 * Use {@code --mode PhysicalAtmosphere|Procedural --results directory}; add
 * {@code --bloom} to exercise the existing CinematicBloom without temporal AA.
 * Captures linear HDR solar flux, area and peak while the camera rotates through
 * subpixel phases. Flux is weighted by each pixel's solid angle so ordinary
 * perspective projection does not count as flicker. The 97-frame range must be
 * below 3 percent without Bloom or 5 percent with Bloom. Use {@code --record-only}
 * to record an old implementation without these regression assertions.
 * There is no Windows presentation/FPS measurement here.
 * <pre>{@code
 * // 第一步：创建有固定太阳方向的天空，排除任何环境捕获。
 * SkySettings sky = new SkySettings();
 * sky.setSunMode(SkySettings.SunMode.Manual);
 * sky.setMode(SkySettings.Mode.PhysicalAtmosphere);
 * Spatial background = SkyFactory.createSky(assetManager, sky, false);
 * rootNode.attachChild(background);
 * // 第二步：仅旋转相机，保持太阳方向、强度和相机高度不变。
 * cam.lookAtDirection(new Vector3f(0, 0.4f, -1), Vector3f.UNIT_Y);
 * // 第三步：--results 导出 CSV，比较同一太阳在不同像素相位的能量。
 * }</pre>
 */
public class TestSkySunStability extends SimpleApplication {
    private final SkySettings sky = new SkySettings();
    private final Vector3f towardsSun = new Vector3f(0, 0.5f, -1).normalizeLocal();
    private final StringBuilder csv = new StringBuilder("frame,pitch,solidAngleFlux,screenFlux,peak,area,cx,cy\n");
    private SkySettings.Mode mode = SkySettings.Mode.PhysicalAtmosphere;
    private Path results = Path.of("build/sun-flicker-check/native");
    private boolean bloom;
    private boolean recordOnly;
    private FrameBuffer output;
    private ByteBuffer pixels;
    private int frame = -30;
    private float pitch;
    private double minimum = Double.POSITIVE_INFINITY;
    private double maximum;
    private double sum;

    public static void main(String[] arguments) {
        TestSkySunStability app = new TestSkySunStability();
        for (int index = 0; index < arguments.length; index++) {
            if (arguments[index].equals("--mode")) {
                app.mode = SkySettings.Mode.valueOf(arguments[++index]);
            } else if (arguments[index].equals("--results")) {
                app.results = Path.of(arguments[++index]);
            } else if (arguments[index].equals("--bloom")) {
                app.bloom = true;
            } else if (arguments[index].equals("--record-only")) {
                app.recordOnly = true;
            }
        }
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(AppSettings.LWJGL_OPENGL33);
        settings.setAudioRenderer(null);
        settings.setGammaCorrection(false);
        settings.setResolution(1280, 720);
        settings.setFrameRate(-1);
        settings.setVSync(false);
        app.setSettings(settings);
        app.setShowSettings(false);
        Thread timeout = new Thread(() -> {
            try {
                Thread.sleep(120000);
                System.err.println("SUN_STABILITY_TIMEOUT");
                System.exit(2);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
        });
        timeout.setDaemon(true);
        timeout.start();
        app.start(JmeContext.Type.OffscreenSurface);
    }

    @Override
    public void simpleInitApp() {
        flyCam.setEnabled(false);
        setDisplayFps(false);
        setDisplayStatView(false);
        viewPort.setRenderPath(RenderPath.Forward);
        cam.setLocation(new Vector3f(0, 100, 0));
        cam.setFrustumPerspective(45, 1280f / 720f, 0.1f, 10000);
        sky.setMode(mode);
        sky.setSunMode(SkySettings.SunMode.Manual);
        sky.getAtmosphere().setSunDirection(towardsSun);
        sky.getAtmosphere().setTransmittanceWidth(64);
        sky.getAtmosphere().setTransmittanceHeight(16);
        sky.getAtmosphere().setMultiScatteringSize(8);
        sky.getAtmosphere().setMultiScatteringSamples(8);
        sky.getAtmosphere().setSkyViewWidth(96);
        sky.getAtmosphere().setSkyViewHeight(54);
        sky.getAtmosphere().setAerialPerspectiveSize(16);
        rootNode.attachChild(SkyFactory.createSky(assetManager, sky, false));
        output = new FrameBuffer(1280, 720, 1);
        output.addColorTexture(new Texture2D(1280, 720, Image.Format.RGBA32F));
        output.setDepthTexture(new Texture2D(1280, 720, Image.Format.Depth24));
        viewPort.setOutputFrameBuffer(output);
        pixels = BufferUtils.createByteBuffer(1280 * 720 * 16).order(ByteOrder.nativeOrder());
        if (bloom) {
            FilterPostProcessor processor = new FilterPostProcessor(assetManager);
            processor.addFilter(new CinematicBloomFilter());
            viewPort.addProcessor(processor);
        }
    }

    @Override
    public void simpleUpdate(float tpf) {
        pitch = -12 + Math.max(0, frame) * 0.25f;
        float angle = FastMath.atan2(towardsSun.y, -towardsSun.z) + pitch * FastMath.DEG_TO_RAD;
        cam.lookAtDirection(new Vector3f(0, FastMath.sin(angle), -FastMath.cos(angle)), Vector3f.UNIT_Y);
    }

    @Override
    public void simpleRender(RenderManager manager) {
        if (mode == SkySettings.Mode.PhysicalAtmosphere && !manager.isPhysicalSkyReady(viewPort)) {
            return;
        }
        if (frame < 0) {
            frame++;
            return;
        }
        try {
            pixels.clear();
            manager.getRenderer().readFrameBufferWithFormat(output, pixels, Image.Format.RGBA32F);
            Vector3f center = cam.getScreenCoordinates(cam.getLocation().add(towardsSun.mult(1000)));
            double flux = 0;
            double screenFlux = 0;
            double focal = 360.0 / Math.tan(Math.toRadians(22.5));
            float peak = 0;
            int area = 0;
            for (int y = Math.max(0, (int) center.y - 64); y < Math.min(720, (int) center.y + 64); y++) {
                for (int x = Math.max(0, (int) center.x - 64); x < Math.min(1280, (int) center.x + 64); x++) {
                    int offset = (y * 1280 + x) * 16;
                    float luminance = pixels.getFloat(offset) * 0.2126f
                            + pixels.getFloat(offset + 4) * 0.7152f + pixels.getFloat(offset + 8) * 0.0722f;
                    if (!Float.isFinite(luminance)) {
                        throw new IllegalStateException("Nonfinite solar pixel");
                    }
                    peak = Math.max(peak, luminance);
                    if (luminance > 100) {
                        double dx = (x + 0.5 - 640.0) / focal;
                        double dy = (y + 0.5 - 360.0) / focal;
                        double solidAngle = 1.0 / (focal * focal * Math.pow(1.0 + dx * dx + dy * dy, 1.5));
                        flux += luminance * solidAngle;
                        screenFlux += luminance;
                    }
                    if (luminance > 1000) {
                        area++;
                    }
                }
            }
            minimum = Math.min(minimum, flux);
            maximum = Math.max(maximum, flux);
            sum += flux;
            csv.append(frame).append(',').append(pitch).append(',').append(flux).append(',').append(screenFlux).append(',')
                    .append(peak).append(',').append(area).append(',').append(center.x).append(',').append(center.y).append('\n');
            frame++;
            if (frame == 97) {
                Files.createDirectories(results);
                Files.writeString(results.resolve("sun.csv"), csv);
                double relativeRange = (maximum - minimum) / (sum / 97);
                if (!recordOnly && (!(minimum > 0) || relativeRange > (bloom ? 0.05 : 0.03))) {
                    throw new IllegalStateException("Solar flux is unstable: " + relativeRange);
                }
                System.out.println("SUN_STABILITY_PASS mode=" + mode + " bloom=" + bloom + " min=" + minimum
                        + " max=" + maximum + " relativeRange=" + relativeRange + " recordOnly=" + recordOnly);
                stop();
            }
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    @Override
    public void handleError(String message, Throwable failure) {
        failure.printStackTrace();
        System.exit(1);
    }
}
