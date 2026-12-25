package com.jme3.commonmats.fur;

import com.jme3.app.SimpleApplication;
import com.jme3.environment.gi.GiProbeData;
import com.jme3.environment.gi.GiProbeVolume;
import com.jme3.environment.gi.GiSceneBaker;
import com.jme3.environment.gi.ProbeLightmapBaker;
import com.jme3.material.Material;
import com.jme3.math.ColorRGBA;
import com.jme3.math.FastMath;
import com.jme3.math.Vector3f;
import com.jme3.post.WorldSettings;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.RenderPath;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mobility;
import com.jme3.scene.VertexBuffer.Type;
import com.jme3.scene.plugins.sdf.SDFGIAppState;
import com.jme3.scene.plugins.sdf.SDFGISettings;
import com.jme3.scene.shape.Box;
import com.jme3.scene.shape.Sphere;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.texture.Image;
import com.jme3.texture.Texture2D;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;

/**
 * OpenGL 4.3 offscreen integration test. Run gradlew -I jme3-common-mats/include.gradle :jme3-common-mats:furGiSmoke.
 * No inputs. A red baked lightmap and a blue volume must never cross over.
 * The last phase runs the live RayFlux processor with an off-camera emitter.
 */
public final class FurGiSmoke extends SimpleApplication {
    private static final RenderPath[] PATHS = {RenderPath.Forward, RenderPath.Deferred,
        RenderPath.TiledDeferredCPU, RenderPath.TiledDeferredGPU};
    private static final int STEPS = 5;
    private static final int LIVE_START = PATHS.length * STEPS * 4;
    private final GiProbeVolume volume = new GiProbeVolume();
    private final FurControl fur = new FurControl(24);
    private Geometry ball;
    private Texture2D map;
    private SDFGIAppState live;
    private FurComparison comparison;
    private int frame;
    private int waitingFrames;
    private int shells;

    public static void main(String[] args) {
        FurGiSmoke app = new FurGiSmoke();
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(AppSettings.LWJGL_OPENGL43);
        settings.setResolution(384, 288);
        settings.setAudioRenderer(null);
        app.setSettings(settings);
        app.setShowSettings(false);
        app.start(JmeContext.Type.OffscreenSurface);
    }

    @Override
    public void simpleInitApp() {
        setDisplayFps(false);
        setDisplayStatView(false);
        viewPort.setBackgroundColor(ColorRGBA.Black);
        comparison = new FurComparison(cam, 3, "fur-gi.png");
        cam.setLocation(new Vector3f(0, 0, 3.6f));
        cam.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
        rootNode.addControl(new WorldSettings());
        volume.configure(new Vector3f(6, 6, 6), 2, 2, 2);
        volume.setLocalTranslation(-3, -3, -3);
        rootNode.attachChild(volume);
        rootNode.updateGeometricState();

        // 第一步：在空场景烘焙红色光场，用独立 UV2 将它写入静态接收体。
        GiProbeData red = bake(ColorRGBA.Red);
        Sphere mesh = new Sphere(32, 48, 1f);
        mesh.setBuffer(Type.TexCoord2, 2, BufferUtils.clone(mesh.getFloatBuffer(Type.TexCoord)));
        ball = new Geometry("Fur GI receiver", mesh);
        ball.setMobility(Mobility.Static);
        ball.rotate(FastMath.HALF_PI, 0f, 0f);
        Material material = new Material(assetManager, FurControl.DEFINITION);
        material.setFloat("FurLength", 0.22f);
        material.setFloat("FurDensity", 96f);
        ball.setMaterial(material);
        ball.updateGeometricState();
        map = ProbeLightmapBaker.bake(renderManager, assetManager, ball, red,
                volume.getWorldTranslation(), 64, 64);
        // 第二步：把探针改为蓝色。动态接收体由引擎自动使用当前体积。
        bake(ColorRGBA.Blue);
        ball.addControl(fur);
        rootNode.attachChild(ball);
    }

    private GiProbeData bake(ColorRGBA color) {
        GiSceneBaker.Settings recipe = new GiSceneBaker.Settings();
        recipe.captureSize = 16;
        recipe.radianceSamples = 64;
        recipe.visibilityResolution = 4;
        recipe.visibilitySamples = 16;
        recipe.classifyProbes = false;
        recipe.captureShadows = false;
        recipe.background = color;
        return GiSceneBaker.bake(renderManager, rootNode, volume, recipe, v -> { }, () -> false, n -> { });
    }

    @Override
    public void simpleUpdate(float tpf) {
        if (frame % 4 != 0 || frame > LIVE_START) {
            return;
        }
        if (frame == LIVE_START) {
            startRayFlux();
            return;
        }
        int phase = frame / 4 % STEPS;
        renderManager.setRenderPath(PATHS[frame / 4 / STEPS]);
        ball.setMobility(phase < 2 || phase == 4 ? Mobility.Static : Mobility.Dynamic);
        ball.setResidentProbeLightmap(phase == 4 ? null : map);
        fur.setFinsEnabled(phase == 1 || phase >= 3);
    }

    private void startRayFlux() {
        // 第三步：移除烘焙数据，使用实际 RayFlux 处理器测试屏幕外绿色自发光物体。
        volume.removeFromParent();
        ball.setMobility(Mobility.Dynamic);
        renderManager.setRenderPath(RenderPath.Forward);
        Geometry wall = new Geometry("Emitter", new Box(5, 5, 0.25f));
        wall.setLocalTranslation(0, 0, 4.2f);
        Material glow = new Material(assetManager, "Common/MatDefs/Light/PBRLighting.j3md");
        glow.setColor("Emissive", ColorRGBA.Green);
        glow.setFloat("EmissiveIntensity", 6f);
        wall.setMaterial(glow);
        rootNode.attachChild(wall);
        SDFGISettings settings = new SDFGISettings();
        settings.setEnabled(true);
        settings.setBaseProbeSpacing(1f);
        settings.setGpuGridSize(64);
        settings.setVisibilityGridSize(64);
        settings.setProbeCascades(1);
        settings.setMaxProbesPerFrame(512);
        settings.setShaderVoxelization(true);
        live = stateManager.getState(SDFGIAppState.class);
        if (live == null) {
            live = new SDFGIAppState(rootNode, viewPort, settings);
            stateManager.attach(live);
        } else {
            live.setSettings(settings);
        }
    }

    @Override
    public void simpleRender(RenderManager manager) {
        // Publication is asynchronous. Do not advance to the dynamic receiver
        // until both static phases can also see the competing volume.
        if (frame == 1) {
            var streamer = getSceneServices().getGiStreamer();
            if (streamer == null || streamer.getPublishedCount() == 0) {
                if (++waitingFrames > 600) {
                    throw new AssertionError("Timed out waiting for the baked probe volume");
                }
                return;
            }
        }
        frame++;
        if (frame % 4 != 0 || (frame > LIVE_START && frame < LIVE_START + 48)) {
            return;
        }
        ByteBuffer pixels = BufferUtils.createByteBuffer(cam.getWidth() * cam.getHeight() * 4);
        renderer.readFrameBufferWithFormat(viewPort.getOutputFrameBuffer(), pixels, Image.Format.RGBA8);
        int[] counts = new int[3];
        for (int i = 0; i < pixels.capacity(); i += 4) {
            for (int c = 0; c < 3; c++) {
                if ((pixels.get(i + c) & 255) > 12) {
                    counts[c]++;
                }
            }
        }
        if (frame > LIVE_START) {
            System.out.println("FUR_LIVE " + live.getStatus() + " green=" + counts[1]);
            if (viewPort.getSdfGiLighting() == null || live.getLastProbeCount() == 0 || counts[1] < 500) {
                throw new AssertionError("Missing live indirect light");
            }
            comparison.append(pixels);
            System.out.println("FUR_GI_PASS");
            stop();
            return;
        }
        int phase = (frame - 1) / 4 % STEPS;
        if (frame <= STEPS * 4 && (phase == 1 || phase == 3)) {
            comparison.append(pixels);
        }
        int expected = phase < 2 ? counts[0] : counts[2];
        int unexpected = phase < 2 ? counts[2] : counts[0];
        System.out.println("FUR_BAKED " + PATHS[(frame - 1) / 4 / STEPS] + " phase=" + phase
                + " red=" + counts[0] + " blue=" + counts[2]);
        if (phase == 0 || phase == 2) {
            shells = expected;
        }
        if (unexpected > 10 || (phase == 4 ? expected > 10 : expected < 1000)
                || ((phase == 1 || phase == 3) && expected < shells + 10)) {
            throw new AssertionError("Wrong GI source or missing lit fins");
        }
    }

    @Override
    public void handleError(String message, Throwable error) {
        error.printStackTrace();
        System.exit(1);
    }
}
