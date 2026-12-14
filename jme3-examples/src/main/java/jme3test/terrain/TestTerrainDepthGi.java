/* Copyright (c) 2026 jMonkeyEngine. All rights reserved. */
package jme3test.terrain;

import com.jme3.app.SimpleApplication;
import com.jme3.environment.gi.GiProbeData;
import com.jme3.environment.gi.GiProbeSet;
import com.jme3.environment.gi.GiProbeVolume;
import com.jme3.environment.gi.GiSceneBaker;
import com.jme3.light.EnvironmentLight;
import com.jme3.light.LightList;
import com.jme3.light.LightProbe;
import com.jme3.material.Material;
import com.jme3.material.MaterialParams;
import com.jme3.material.RenderState;
import com.jme3.material.TechniqueDef;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.renderer.DepthPrePassMode;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.RenderPath;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mobility;
import com.jme3.scene.Node;
import com.jme3.scene.shape.Box;
import com.jme3.system.AppSettings;
import com.jme3.terrain.geomipmap.TerrainQuad;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.texture.TextureArray;
import com.jme3.texture.TextureCubeMap;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * Five terrain materials share one probe set and a local reflection probe.
 * Requires desktop OpenGL 4.3 or Vulkan with seven color attachments and
 * twenty texture units. The window cycles automatically. Esc exits.
 * Run on the examples runtime classpath:
 * <pre>{@code
 * java -Dverify=true jme3test.terrain.TestTerrainDepthGi
 * java -Dverify=true -Dvulkan=true jme3test.terrain.TestTerrainDepthGi
 * java -Dverify=true -DsingleGrid=true -DmultiPass=true jme3test.terrain.TestTerrainDepthGi
 * }</pre>
 * EnvironmentLighting defaults to true and activates with a ready light.
 * Terrain and HeightBasedTerrain preserve their unlit base, adding indirect
 * illumination like Unshaded. Dynamic patches share deferred diffuse GI
 * when eligible. Static patches use authored UV2 lightmaps. Forward and
 * incompatible batches evaluate indirect lighting in the material.
 * Set up and close manual bindings on the render thread. In a normal scene
 * use the application's automatic GI services instead of binding a second set.
 */
public final class TestTerrainDepthGi extends SimpleApplication {
    private static final String[] MATERIALS = {"Terrain", "HeightBasedTerrain",
        "TerrainLighting", "PBRTerrain", "AdvancedPBRTerrain"};
    private static final RenderPath[] PATHS = {RenderPath.Forward, RenderPath.Deferred,
        RenderPath.TiledDeferredCPU, RenderPath.TiledDeferredGPU};
    private static final int ALL = (1 << MATERIALS.length) - 1;
    private static final Vector3f ORIGIN = new Vector3f(-4, -4, -4);
    private static final boolean VERIFY = Boolean.getBoolean("verify");
    private static final int FRAMES = VERIFY ? 3 : 90;
    private final EnvironmentLight sky = new EnvironmentLight();
    private final LightProbe reflection = new LightProbe();
    private final Material[] materials = new Material[MATERIALS.length];
    private final List<GiProbeSet.Binding> bindings = new ArrayList<>();
    private final List<GiProbeData.Binding> gridBindings = new ArrayList<>();
    private GiProbeData grid;
    private GiProbeSet probes;
    private int frame;
    private int depth;
    private int equal;
    private int gbuffer;
    private int receivers;
    private ByteBuffer pixels;
    private final int[][] samples = new int[8][MATERIALS.length];

    public static void main(String[] args) {
        TestTerrainDepthGi app = new TestTerrainDepthGi();
        AppSettings settings = new AppSettings(true);
        settings.setResolution(1600, 900);
        settings.setWindowSize(1600, 900);
        settings.setFullscreen(false);
        settings.setGpuSceneEnabled(false);
        settings.setAudioRenderer(null);
        settings.setRenderer(Boolean.getBoolean("vulkan") ? "Vulkan-1.0" : AppSettings.LWJGL_OPENGL43);
        app.setSettings(settings);
        app.setShowSettings(false);
        app.setPauseOnLostFocus(false);
        app.start();
    }

    @Override
    public void handleError(String message, Throwable failure) {
        if (VERIFY) {
            System.err.println(message);
            if (failure != null) {
                failure.printStackTrace();
            }
            System.exit(2);
        }
        super.handleError(message, failure);
    }

    @Override
    public void simpleInitApp() {
        // 第一步：只在手动绑定示例中暂停场景自动服务，避免两套绑定互相覆盖。
        getSceneServices().setEnabled(false);
        setDisplayFps(false);
        setDisplayStatView(false);
        flyCam.setEnabled(false);
        cam.setFrustumPerspective(40, 16f / 9f, 0.1f, 100);
        cam.setLocation(new Vector3f(0, 5, 0));
        cam.lookAt(Vector3f.ZERO, Vector3f.UNIT_Z.negate());
        viewPort.setBackgroundColor(ColorRGBA.Black);
        // 第二步：用封闭房间烘焙分离天光，运行时用可见性抑制天空漫反射。
        grid = bake();
        if (!Boolean.getBoolean("singleGrid")) {
            probes = new GiProbeSet(List.of(new GiProbeSet.Entry(grid, ORIGIN, 0)), 4096, 64L << 20);
        }
        if (Boolean.getBoolean("multiPass")) {
            renderManager.setPreferredLightMode(TechniqueDef.LightMode.MultiPass);
        }
        configureLights();
        for (int i = 0; i < materials.length; i++) {
            materials[i] = material(i);
            TerrainQuad terrain = new TerrainQuad(MATERIALS[i], 5, 9, new float[81]);
            terrain.setLocalScale(0.125f);
            terrain.setLocalTranslation((i - 2) * 1.1f, 0, 0);
            terrain.setMobility(Mobility.Dynamic);
            terrain.setMaterial(materials[i]);
            rootNode.attachChild(terrain);
        }
        if (VERIFY) {
            pixels = BufferUtils.createByteBuffer(cam.getWidth() * cam.getHeight() * 4);
        }
    }

    private Texture2D texture(int... colors) {
        ByteBuffer bytes = BufferUtils.createByteBuffer(colors.length * 4);
        for (int color : colors) {
            bytes.put((byte) (color >>> 24)).put((byte) (color >>> 16)).put((byte) (color >>> 8)).put((byte) color);
        }
        bytes.flip();
        Texture2D value = new Texture2D(new Image(Image.Format.RGBA8, colors.length, 1, bytes, ColorSpace.Linear));
        value.setMagFilter(Texture.MagFilter.Nearest);
        value.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
        return value;
    }

    private void configureLights() {
        ArrayList<ByteBuffer> faces = new ArrayList<>();
        for (int face = 0; face < 6; face++) {
            faces.add(texture(0x806040ff).getImage().getData(0));
        }
        TextureCubeMap cube = new TextureCubeMap(new Image(Image.Format.RGBA8, 1, 1, 0, faces, ColorSpace.Linear));
        cube.setMinFilter(Texture.MinFilter.BilinearNoMipMaps);
        Vector3f[] coefficients = new Vector3f[9];
        for (int i = 0; i < coefficients.length; i++) {
            coefficients[i] = new Vector3f();
        }
        coefficients[0].set(1, 1, 1);
        sky.setPrefilteredMap(cube);
        sky.setNbMipMaps(1);
        sky.setShCoeffs(coefficients);
        sky.setReady(true);
        rootNode.addLight(sky);
        reflection.setPrefilteredMap(cube);
        reflection.setNbMipMaps(1);
        reflection.setShCoeffs(coefficients);
        reflection.getArea().setRadius(10);
        reflection.setIntensity(3);
        reflection.setReady(true);
        rootNode.addLight(reflection);
    }

    private Material material(int index) {
        Material value = new Material(assetManager, "Common/MatDefs/Terrain/" + MATERIALS[index] + ".j3md") {
            @Override
            public void render(Geometry geometry, LightList lights, RenderManager manager) {
                super.render(geometry, lights, manager);
                int bit = 1 << index;
                RenderState state = manager.getForcedRenderState();
                if (TechniqueDef.SCENE_DEPTH.equals(manager.getForcedTechnique())) {
                    depth |= bit;
                } else if (state != null && !state.isDepthWrite()
                        && state.getDepthFunc() == RenderState.TestFunction.Equal) {
                    equal |= bit;
                }
                if (TechniqueDef.G_BUFFER.equals(getActiveTechnique().getDef().getName())) {
                    gbuffer |= bit;
                    int id = getActiveTechnique().getDef().getShaderParamDefineId(MaterialParams.DEFERRED_GI_IN_LIGHTING);
                    if (getActiveTechnique().getDynamicDefines().isSet(id)) {
                        receivers |= bit;
                    }
                }
            }
        };
        Texture2D surface = texture(0x685842ff);
        if (index == 0) {
            value.setTexture("Alpha", texture(0xff0000ff));
            for (int layer = 1; layer <= 3; layer++) {
                value.setTexture("Tex" + layer, surface);
                value.setFloat("Tex" + layer + "Scale", 1);
            }
        } else if (index == 1) {
            value.setFloat("terrainSize", 1);
            value.setTexture("slopeColorMap", surface);
            for (int layer = 1; layer <= 4; layer++) {
                value.setTexture("region" + layer + "ColorMap", surface);
                value.setVector3("region" + layer, new Vector3f(layer - 2, layer - 1, 1));
            }
        } else if (index == 2) {
            value.setTexture("DiffuseMap", surface);
        } else {
            // 第三步：挖洞地形显式标为 Masked，颜色和深度使用同一个首层权重。
            value.setOpaqueMasked(true);
            value.setBoolean("UseFirstLayerAsTransparency", true);
            value.setFloat("AlphaDiscardThreshold", 0.5f);
            value.setTexture("AlphaMap", texture(0xff0000ff, 0x00ff00ff));
            if (index == 4) {
                TextureArray array = new TextureArray(List.of(surface.getImage()));
                array.setMinFilter(Texture.MinFilter.BilinearNoMipMaps);
                value.setTexture("AlbedoTextureArray", array);
            }
            for (int layer = 0; layer < 2; layer++) {
                if (index == 3) {
                    value.setTexture("AlbedoMap_" + layer, surface);
                } else {
                    value.setInt("AlbedoMap_" + layer, 0);
                }
                value.setFloat("AlbedoMap_" + layer + "_scale", 1);
                value.setFloat("Roughness_" + layer, 0.45f);
            }
        }
        return value;
    }

    private GiProbeData bake() {
        Node scene = new Node("Uniform GI capture");
        Material unlit = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        unlit.setColor("Color", new ColorRGBA(0.0625f, 0.0625f, 0.0625f, 1));
        for (int axis = 0; axis < 3; axis++) {
            for (int sign : new int[]{-1, 1}) {
                Vector3f extent = new Vector3f(6, 6, 6);
                extent.set(axis, 0.1f);
                Geometry wall = new Geometry("Uniform radiance wall", new Box(extent.x, extent.y, extent.z));
                Vector3f position = new Vector3f();
                position.set(axis, sign * 6f);
                wall.setLocalTranslation(position);
                wall.setMaterial(unlit);
                scene.attachChild(wall);
            }
        }
        GiProbeVolume volume = new GiProbeVolume();
        volume.configure(new Vector3f(8, 8, 8), 2, 2, 2);
        volume.setLocalTranslation(ORIGIN);
        scene.attachChild(volume);
        scene.updateGeometricState();
        GiSceneBaker.Settings quality = new GiSceneBaker.Settings();
        quality.captureSize = 8;
        quality.radianceSamples = 256;
        quality.visibilityResolution = 4;
        quality.visibilitySamples = 16;
        quality.classifyProbes = false;
        quality.captureShadows = false;
        quality.captureSkyOcclusion = false;
        quality.separateSky = true;
        quality.compactStorage = false;
        return GiSceneBaker.bake(renderManager, scene, volume, quality, view -> { }, () -> false, count -> { });
    }
    @Override
    public void simpleUpdate(float tpf) {
        depth = 0;
        equal = 0;
        gbuffer = 0;
        receivers = 0;
        if (frame % FRAMES != 0) {
            return;
        }
        // 第四步：在帧边界依次验证天空、探针、局部反射、深度复用和回退。
        int stage = frame / FRAMES % samples.length;
        if (stage == 0) {
            restore();
            viewPort.setRenderPath(PATHS[frame / FRAMES / samples.length]);
        }
        if (stage == 2) {
            for (Material value : materials) {
                if (probes == null) {
                    gridBindings.add(grid.bind(value, ORIGIN, 0.05f));
                } else {
                    bindings.add(probes.bind(value, 0.05f));
                }
            }
        }
        sky.setEnabled(stage > 0);
        sky.setDiffuseEnabled(stage != 7);
        reflection.setEnabled(stage >= 3);
        renderManager.setDeferredProbeGiInLighting(stage != 5);
        viewPort.setHalfResolutionProbeGi(stage == 6);
        viewPort.setDepthPrePassMode(stage >= 4 ? DepthPrePassMode.OpaqueAndMasked : DepthPrePassMode.Disabled);
    }

    private int red(int index, float offset) {
        Vector3f point = cam.getScreenCoordinates(new Vector3f((index - 2) * 1.1f + offset, 0, 0));
        return pixels.get(((int) point.y * cam.getWidth() + (int) point.x) * 4) & 255;
    }

    @Override
    public void simpleRender(RenderManager manager) {
        int stage = frame / FRAMES % samples.length;
        RenderPath path = PATHS[frame / FRAMES / samples.length];
        if (++frame % FRAMES != 0) {
            return;
        }
        if (VERIFY) {
            boolean deferred = path != RenderPath.Forward;
            int expected = stage >= 4 ? ALL : 0;
            if (depth != expected || equal != expected || gbuffer != (deferred ? ALL : 0)
                    || receivers != (deferred && stage >= 2 && stage != 5 ? ALL : 0)) {
                throw new AssertionError(path + " stage=" + stage + " depth=" + depth + " equal=" + equal
                        + " gbuffer=" + gbuffer + " receivers=" + receivers);
            }
            pixels.clear();
            renderer.readFrameBufferWithFormat(renderer.getCurrentFrameBuffer(), pixels, Image.Format.RGBA8);
            for (int i = 0; i < materials.length; i++) {
                samples[stage][i] = red(i, 0.25f);
                if (i >= 3 && red(i, -0.25f) > 1) {
                    throw new AssertionError("Unexpected coverage " + MATERIALS[i]);
                }
            }
            System.out.println(path + " stage=" + stage + " receivers=" + receivers + " red="
                    + java.util.Arrays.toString(samples[stage]));
            if (stage == 7) {
                check(path);
            }
        }
        if (frame == FRAMES * PATHS.length * samples.length) {
            if (VERIFY) {
                System.out.println("TERRAIN_DEPTH_GI_PASS");
                stop();
            }
            frame = 0;
        }
    }

    private void check(RenderPath path) {
        for (int i = 0; i < materials.length; i++) {
            if (samples[1][i] <= samples[0][i] || samples[2][i] >= samples[1][i]
                    || samples[3][i] <= samples[2][i] || samples[3][i] != samples[4][i]
                    || Math.abs(samples[4][i] - samples[5][i]) > 2
                    || Math.abs(samples[4][i] - samples[6][i]) > 3
                    || Math.abs(samples[4][i] - samples[7][i]) > 2) {
                throw new AssertionError("Sky, visibility, reflection or GI mismatch " + path + " " + MATERIALS[i]);
            }
        }
    }

    private void restore() {
        // 第五步：释放绑定并清除视口覆盖，恢复场景的自动策略。
        for (GiProbeSet.Binding binding : bindings) {
            binding.close();
        }
        bindings.clear();
        for (GiProbeData.Binding binding : gridBindings) {
            binding.close();
        }
        gridBindings.clear();
        viewPort.setDepthPrePassMode(null);
        viewPort.setHalfResolutionProbeGi(false);
        renderManager.setDeferredProbeGiInLighting(true);
    }

    @Override
    public void destroy() {
        if (grid != null) {
            restore();
        }
        if (probes != null) {
            probes.close();
        }
        super.destroy();
    }
}
