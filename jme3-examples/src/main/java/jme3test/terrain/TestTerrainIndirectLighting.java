package jme3test.terrain;

import com.jme3.app.SimpleApplication;
import com.jme3.export.binary.BinaryExporter;
import com.jme3.export.binary.BinaryImporter;
import com.jme3.light.EnvironmentLight;
import com.jme3.material.Material;
import com.jme3.math.Vector3f;
import com.jme3.math.Vector4f;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.RenderPath;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mobility;
import com.jme3.scene.VertexBuffer;
import com.jme3.terrain.geomipmap.TerrainQuad;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.texture.Image;
import com.jme3.texture.Texture2D;
import com.jme3.terrain.TerrainTextureArray;
import com.jme3.texture.TextureCubeMap;
import com.jme3.texture.image.ColorSpace;
import com.jme3.texture.plugins.AWTLoader;
import com.jme3.util.BufferUtils;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Offscreen regression fixture for packed surface maps, sky, probe GI and baked diffuse Lightmap receivers
 * on PBRTerrain and AdvancedPBRTerrain in Forward and Deferred. Requires OpenGL 4.3
 * and float textures. No input controls. Run {@code ./gradlew :jme3-examples:terrainIndirectLightingSmoke}.
 *
 * <pre>{@code
 * // 第一步：在渲染线程创建地形材质并附加已就绪的 EnvironmentLight。
 * Material material = new Material(assetManager, "Common/MatDefs/Terrain/PBRTerrain.j3md");
 * terrain.setMaterial(material);
 * rootNode.addLight(environmentLight);
 * // 第二步：动态地形由场景 GI 服务绑定已烘焙探针。手动绑定时保存返回的 Binding。
 * terrain.setMobility(Mobility.Dynamic);
 * GiProbeData.Binding binding = bakedProbes.bind(material, Vector3f.ZERO, 0.05f);
 * // 第三步：静态地形使用已有 UV2 和每个地形块的已烘焙贴图，不再查询实时探针。
 * terrain.setMobility(Mobility.Static);
 * patch.setResidentProbeLightmap(bakedDiffuseTexture);
 * // 第四步：退出手动探针调试并恢复天空开关。开关默认开启。
 * binding.close();
 * material.setBoolean("EnvironmentLighting", true);
 * // 第五步：可为普通地形绑定线性打包图，RGBA 依次是 AO、粗糙度、金属度和自发光遮罩。
 * material.setTexture("MetallicRoughnessMap_0", packedSurfaceTexture);
 * material.setFloat("Roughness_0", 1f);
 * material.setFloat("Metallic_0", 1f);
 * // 第六步：Advanced 地形使用数组；兼容 DDS 的压缩格式和 mip 链会保持不变。
 * TerrainTextureArray layers = new TerrainTextureArray(List.of(colorTexture));
 * advancedMaterial.setTexture("AlbedoTextureArray", layers);
 * advancedMaterial.setInt("AlbedoMap_0", 0);
 * // 数组保存源贴图 key，运行时从工程 DDS 重建，不额外嵌入一份数组像素。
 * }</pre>
 */
public final class TestTerrainIndirectLighting extends SimpleApplication {

    private static final int SIZE = 64;
    private static final int FRAME_COUNT = 4;
    private static final int CASE_COUNT = 10;
    private final ByteBuffer readback = BufferUtils.createByteBuffer(SIZE * SIZE * 4);
    private final EnvironmentLight sky = new EnvironmentLight();
    private TerrainQuad terrain;
    private Material material;
    private Texture2D baked;
    private Texture2D probes;
    private Texture2D moments;
    private int frame;

    public static void main(String[] args) {
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(AppSettings.LWJGL_OPENGL43);
        settings.setAudioRenderer(null);
        settings.setGammaCorrection(false);
        settings.setResolution(SIZE, SIZE);
        TestTerrainIndirectLighting app = new TestTerrainIndirectLighting();
        app.setSettings(settings);
        app.setShowSettings(false);
        app.start(JmeContext.Type.OffscreenSurface);
    }

    @Override
    public void simpleInitApp() {
        setDisplayFps(false);
        setDisplayStatView(false);
        assetManager.registerLoader(AWTLoader.class, "png");
        getSceneServices().setEnabled(false);
        cam.setLocation(new Vector3f(0, 5, 0));
        cam.lookAt(Vector3f.ZERO, Vector3f.UNIT_Z);

        terrain = new TerrainQuad("Terrain receiver", 5, 9, new float[81]);
        terrain.depthFirstTraversal(spatial -> {
            if (spatial instanceof Geometry) {
                var mesh = ((Geometry) spatial).getMesh();
                mesh.setBuffer(VertexBuffer.Type.TexCoord2, 2,
                        mesh.getFloatBuffer(VertexBuffer.Type.TexCoord).duplicate());
            }
        });
        // Simulate a terrain saved before the EnvironmentLighting parameter existed.
        terrain.setMaterial(new Material(assetManager, "Common/MatDefs/Terrain/PBRTerrain.j3md"));
        terrain.getMaterial().clearParam("EnvironmentLighting");
        terrain = roundTrip(terrain);
        if (!Boolean.TRUE.equals(terrain.getMaterial().getParamValue("EnvironmentLighting"))) {
            throw new IllegalStateException("Legacy terrain did not inherit environment lighting");
        }
        terrain.getMaterial().setBoolean("EnvironmentLighting", false);
        terrain = roundTrip(terrain);
        if (!Boolean.FALSE.equals(terrain.getMaterial().getParamValue("EnvironmentLighting"))) {
            throw new IllegalStateException("Explicit environment opt-out was lost");
        }
        terrain.depthFirstTraversal(spatial -> {
            if (spatial instanceof Geometry && ((Geometry) spatial).getMesh()
                    .getBuffer(VertexBuffer.Type.TexCoord2) == null) {
                throw new IllegalStateException("Terrain UV2 was lost after reload");
            }
        });
        rootNode.attachChild(terrain);

        ArrayList<ByteBuffer> faces = new ArrayList<>();
        for (int face = 0; face < 6; face++) {
            faces.add(pixelBytes(1, 1, 0.2f, 0, 0, 1));
        }
        sky.setPrefilteredMap(new TextureCubeMap(new Image(Image.Format.RGBA32F,
                1, 1, 0, faces, ColorSpace.Linear)));
        sky.setNbMipMaps(1);
        Vector3f[] coefficients = new Vector3f[9];
        Arrays.fill(coefficients, Vector3f.ZERO);
        coefficients[0] = new Vector3f(0.25f, 0, 0);
        sky.setShCoeffs(coefficients);
        sky.setReady(true);
        rootNode.addLight(sky);

        baked = texture(1, 1, 0, 0, 1, 1);
        ByteBuffer atlas = BufferUtils.createByteBuffer(27 * 3 * 16);
        for (int pixel = 0; pixel < 27 * 3; pixel++) {
            boolean constantCoefficient = pixel % 9 == 0;
            atlas.putFloat(0).putFloat(constantCoefficient ? 1f : 0f)
                    .putFloat(0).putFloat(constantCoefficient ? 1f : 0f);
        }
        atlas.flip();
        probes = new Texture2D(new Image(Image.Format.RGBA32F, 27, 3, atlas, ColorSpace.Linear));
        moments = texture(6, 6, 10, 101, 1, 1);
    }

    private TerrainQuad roundTrip(TerrainQuad source) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            BinaryExporter.getInstance().save(source, bytes);
            BinaryImporter importer = BinaryImporter.getInstance();
            importer.setAssetManager(assetManager);
            return (TerrainQuad) importer.load(new ByteArrayInputStream(bytes.toByteArray()));
        } catch (IOException exception) {
            throw new IllegalStateException("Terrain serialization failed", exception);
        }
    }

    @Override
    public void simpleUpdate(float tpf) {
        if (frame % FRAME_COUNT != 0) {
            return;
        }
        int test = frame / FRAME_COUNT;
        int phase = test % CASE_COUNT;
        if (phase == 0) {
            boolean advanced = test / CASE_COUNT >= 2;
            viewPort.setRenderPath(test / CASE_COUNT % 2 == 0 ? RenderPath.Forward : RenderPath.Deferred);
            material = new Material(assetManager, advanced
                    ? "Common/MatDefs/Terrain/AdvancedPBRTerrain.j3md"
                    : "Common/MatDefs/Terrain/PBRTerrain.j3md");
            Texture2D white = texture(1, 1, 1, 1, 1, 1);
            if (advanced) {
                material.setTexture("AlbedoTextureArray", new TerrainTextureArray(List.of(white)));
                material.setInt("AlbedoMap_0", 0);
            } else {
                material.setTexture("AlbedoMap_0", white);
            }
            material.setTexture("AlphaMap", texture(1, 1, 1, 0, 0, 0));
            material.setFloat("Roughness_0", 0.75f);
            terrain.setMaterial(material);
        }
        terrain.setMobility(phase == 4 || phase == 5 ? Mobility.Static : Mobility.Dynamic);
        material.setBoolean("EnvironmentLighting", phase > 0 && phase < 6);
        sky.setDiffuseEnabled(phase != 2);
        if (phase == 3) {
            // Known constant SH and unoccluded moments for a legacy 2 x 2 x 2 probe grid.
            material.setTexture("GiIrradiance", probes);
            material.setTexture("GiMoments", moments);
            material.setTexture("GiSkyVisibility", probes);
            material.setVector3("GiOrigin", new Vector3f(-4, -4, -4));
            material.setVector3("GiSpacing", new Vector3f(8, 8, 8));
            material.setVector3("GiCounts", new Vector3f(2, 2, 2));
            material.setVector4("GiAtlas", new Vector4f(3, 3, 2, 1));
            material.setBoolean("GiEnabled", true);
        }
        if (phase >= 4) {
            terrain.depthFirstTraversal(spatial -> {
                if (spatial instanceof Geometry) {
                    ((Geometry) spatial).setResidentProbeLightmap(phase == 4 ? baked : null);
                }
            });
        }
        if (phase == 6) {
            material.setBoolean("GiEnabled", false);
            material.setColor("EmissiveColor_0", new com.jme3.math.ColorRGBA(0f, 0f, 0.5f, 1f));
            material.setFloat("Metallic_0", 0.5f);
            Texture2D surface = texture(1, 1, 0.6f, 0.8f, 0.4f, 0.5f);
            if (test / CASE_COUNT >= 2) {
                material.setTexture("MetallicRoughnessAoEiTextureArray", new TerrainTextureArray(List.of(surface)));
                material.setInt("MetallicRoughnessMap_0", 0);
            } else {
                material.setTexture("MetallicRoughnessMap_0", surface);
            }
        }
        if (phase >= 7) {
            material.setInt("DebugValuesMode", phase - 5);
        }
    }

    @Override
    public void simpleRender(RenderManager manager) {
        if (frame % FRAME_COUNT == FRAME_COUNT - 1) {
            readback.clear();
            renderer.readFrameBufferWithFormat(viewPort.getOutputFrameBuffer(), readback, Image.Format.RGBA8);
            int index = (SIZE / 2 * SIZE + SIZE / 2) * 4;
            int red = readback.get(index) & 255;
            int green = readback.get(index + 1) & 255;
            int blue = readback.get(index + 2) & 255;
            int phase = frame / FRAME_COUNT % CASE_COUNT;
            boolean valid;
            switch (phase) {
                case 0:
                    valid = red == 0 && green == 0 && blue == 0;
                    break;
                case 1:
                case 5:
                    valid = red > 12 && green == 0 && blue == 0;
                    break;
                case 2:
                    valid = red > 0 && green == 0 && blue == 0;
                    break;
                case 3:
                    valid = green > red && blue == 0;
                    break;
                case 4:
                    valid = blue > red && green == 0;
                    break;
                case 6:
                    valid = red == 0 && green == 0 && blue >= 62 && blue <= 66;
                    break;
                case 7:
                case 9:
                    valid = red >= 151 && red <= 155 && red == green && red == blue;
                    break;
                case 8:
                    valid = red >= 49 && red <= 53 && red == green && red == blue;
                    break;
                default:
                    throw new AssertionError(phase);
            }
            System.out.printf("Terrain indirect frame=%d path=%s rgb=%d,%d,%d%n",
                    frame, viewPort.getRenderPath(), red, green, blue);
            if (!valid) {
                handleError("Unexpected terrain lighting in phase " + phase, new AssertionError(phase));
            }
        }
        if (++frame == FRAME_COUNT * CASE_COUNT * 4) {
            System.out.println("TERRAIN_INDIRECT_LIGHTING_PASS");
            stop();
        }
    }

    private static ByteBuffer pixelBytes(int width, int height, float r, float g, float b, float a) {
        ByteBuffer pixels = BufferUtils.createByteBuffer(width * height * 16);
        for (int i = 0; i < width * height; i++) {
            pixels.putFloat(r).putFloat(g).putFloat(b).putFloat(a);
        }
        return pixels.flip();
    }

    private static Texture2D texture(int width, int height, float r, float g, float b, float a) {
        return new Texture2D(new Image(Image.Format.RGBA32F, width, height,
                pixelBytes(width, height, r, g, b, a), ColorSpace.Linear));
    }

    @Override
    public void handleError(String message, Throwable failure) {
        System.err.println(message);
        failure.printStackTrace();
        System.exit(1);
    }
}
