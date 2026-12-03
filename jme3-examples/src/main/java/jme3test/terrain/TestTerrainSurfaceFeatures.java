package jme3test.terrain;

import com.jme3.app.SimpleApplication;
import com.jme3.material.Material;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.renderer.RenderPath;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.terrain.TerrainTextureArray;
import com.jme3.terrain.geomipmap.TerrainQuad;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.util.List;

/**
 * Runnable terrain-only surface authoring example and offscreen regression check.
 * Requires OpenGL 4.3 / texture arrays. No input controls. Run
 * {@code ./gradlew :jme3-examples:terrainSurfaceFeaturesSmoke} and optionally
 * launch this class with {@code -Dterrain.deferred=true} for GBuffer coverage.
 * The check compares ordinary and array materials, known normalized/height blends,
 * missing-height and zero-weight fallbacks, macro tint, roughness/AO controls,
 * neutral detail normals, and optional distance/POM/stochastic variants.
 * <pre>{@code
 * // 第一步：创建材质；所有修改在场景所属的渲染线程执行。
 * Material material = new Material(assetManager, "Common/MatDefs/Terrain/PBRTerrain.j3md");
 * Texture colorTexture = assetManager.loadTexture("Textures/Terrain/grass-color.dds");
 * Texture linearNormalTexture = assetManager.loadTexture("Textures/Terrain/grass-normal.dds");
 * Texture linearHeightTexture = assetManager.loadTexture("Textures/Terrain/grass-height.dds");
 * colorTexture.setWrap(Texture.WrapMode.Repeat);
 * linearNormalTexture.setWrap(Texture.WrapMode.Repeat);
 * linearHeightTexture.setWrap(Texture.WrapMode.Repeat);
 * material.setTexture("AlbedoMap_0", colorTexture);
 * material.setTexture("NormalMap_0", linearNormalTexture);
 * material.setTexture("HeightMap_0", linearHeightTexture); // disp 的线性 R 通道。
 * // 第二步：旧场景默认不启用这些表面功能；开启后可选择归一化或高度混合。
 * material.setBoolean("TerrainSurfaceFeatures", true);
 * material.setBoolean("TerrainWorldMapping", true);
 * material.setFloat("WorldTileSize_0", 4f); // 每次平铺覆盖 4 个世界单位。
 * material.setInt("TerrainBlendMode", 2); // 0 旧顺序混合，1 权重归一化，2 高度混合。
 * material.setFloat("TerrainHeightTransition", 0.2f);
 * // 第三步：远近双尺度和宏观色差可单独切换；不修改光照模型或 GI。
 * material.setBoolean("TerrainDualScale", true);
 * material.setFloat("TerrainNearDistance", 60f);
 * material.setFloat("TerrainFarDistance", 180f);
 * material.setFloat("TerrainFarScale", 0.25f);
 * material.setBoolean("TerrainMacroVariation", true);
 * material.setFloat("TerrainMacroStrength", 0.25f);
 * // 第四步：按需开启近处 POM 或随机去平铺，二者默认关闭且会增加采样。
 * material.setBoolean("TerrainParallax", true);
 * material.setInt("TerrainParallaxSteps", 16); // 限制为 8..32。
 * material.setFloat("TerrainParallaxDistance", 25f);
 * material.setFloat("ParallaxDepth_0", 0.035f); // 世界单位，不改变几何、轮廓或碰撞。
 * material.setBoolean("TerrainDetile", true);
 * material.setFloat("TerrainDetileDistance", 64f);
 * // 远景也需要去平铺时开启此项；默认关闭，保持旧有近景限定的采样成本。
 * material.setBoolean("TerrainDetileFar", true);
 * // 可选细节保留：不增加纹理或 pass；默认 false 保留旧路径。
 * // 第一步：缩窄随机采样交叠区，并使用重定向细节法线及表面斜率混合。
 * material.setBoolean("TerrainDetailPreservation", true);
 * // 第二步：干燥材质可设置粗糙度下限，避免数据贴图的低值形成塑料反光。
 * // 0 不限制；湿泥/水面不应使用干燥地面的下限。
 * material.setFloat("RoughnessFloor_0", 0.6f);
 * // 第三步：WorldTileSize_0 仍由贴图的实际覆盖尺寸决定，不自动改旧场景。
 * // 第四步：关闭该宏开关，即恢复原混合和粗糙度计算，无新增采样。
 * material.setBoolean("TerrainDetailPreservation", false);
 * // 场景全局入口：J3O 内的 WorldSettings 保存策略，由 SceneServicesState 自动应用。
 * com.jme3.scene.Node scene = rootNode;
 * com.jme3.post.WorldSettings world = scene.getControl(com.jme3.post.WorldSettings.class);
 * if (world == null) {
 *     world = new com.jme3.post.WorldSettings();
 *     scene.addControl(world);
 * }
 * world.setTerrainDetailSettings(true, 0.5f, 0.55f);
 * // 可选：绑定编辑器导出的独立近景细节图，RGB 法线，A 为以 0.5 为中心的粗糙度变化。
 * // 此处普通 PBRTerrain 使用 Texture2D；AdvancedPBRTerrain 使用 DetailTextureArray 和整数下标。
 * Texture micro = assetManager.loadTexture("Textures/TerrainDetails/example/detail-normal-roughness.png");
 * micro.setWrap(Texture.WrapMode.Repeat);
 * material.setTexture("DetailMap_0", micro);
 * material.setFloat("MicroDetailTiling_0", 6f); // 原图覆盖 3 米，新图覆盖 0.5 米。
 * material.setFloat("MicroNormalStrength_0", 1f);
 * material.setFloat("DetailRoughnessStrength_0", 0.15f);
 * material.setFloat("TerrainMicroDetailDistance", 12f); // 近景淡出，远处不采样。
 * // 关闭全局开关跳过新采样和细节纹理绑定；资源引用保留以便重新开启。
 * world.setTerrainDetailSettings(false, 0.5f, 0.55f);
 * // 若独立替换了原 HeightMap/POM，需撤销该次材质编辑，不能靠全局细节开关恢复被替换的贴图。
 * // 第五步：整块地形的颜色/法线贴图使用 0..1 网格 UV，不随各层平铺重复。
 * // 颜色图由资产系统按 sRGB 读取，法线图由 .j3md 的 -LINEAR 声明读取。
 * // 无需宏观贴图时不绑定，无额外采样；旧材质默认 TerrainSurfaceFeatures=false。
 * Texture macroColor = assetManager.loadTexture("Textures/Terrain/terrain-color.dds");
 * Texture macroNormal = assetManager.loadTexture("Textures/Terrain/terrain-normal.dds");
 * macroColor.setWrap(Texture.WrapMode.EdgeClamp);
 * macroNormal.setWrap(Texture.WrapMode.EdgeClamp);
 * material.setTexture("TerrainColorMap", macroColor); // 乘到地表颜色，不是替代光照。
 * material.setTexture("TerrainNormalMap", macroNormal); // RGB 切线法线，服从 NormalType。
 * material.setFloat("TerrainColorMapStrength", 1f); // 0..1；0 恢复原颜色。
 * material.setFloat("TerrainNormalMapStrength", 1f); // XY 扰动强度；0 恢复原法线。
 * // 第六步：移除地图可恢复原表面并去掉对应 shader 采样；在渲染线程操作。
 * material.clearParam("TerrainColorMap");
 * material.clearParam("TerrainNormalMap");
 * // 第五步：恢复旧路径只需关闭 TerrainSurfaceFeatures；原网格 UV/顺序权重仍保留。
 * // 缺失高度图使用 0.5；总权重为零时使用首个已绑定层。
 * // AdvancedPBRTerrain 使用 HeightTextureArray + Int HeightMap_N，并保持各层格式/mip 一致。
 * terrain.setMaterial(material);
 * }</pre>
 */
public final class TestTerrainSurfaceFeatures extends SimpleApplication {
    private static final int SIZE = 64;
    private static final int SCENARIOS = 30;
    private static final int FRAMES = 4;
    private final ByteBuffer pixels = BufferUtils.createByteBuffer(SIZE * SIZE * 4);
    private final int[][] reference = new int[SCENARIOS][];
    private TerrainQuad terrain;
    private int frame;

    public static void main(String[] args) {
        TestTerrainSurfaceFeatures app = new TestTerrainSurfaceFeatures();
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(AppSettings.LWJGL_OPENGL43);
        settings.setAudioRenderer(null);
        settings.setResolution(SIZE, SIZE);
        settings.setGammaCorrection(false);
        app.setSettings(settings);
        app.setShowSettings(false);
        app.start(JmeContext.Type.OffscreenSurface);
    }

    private static Texture2D pixel(float r, float g, float b, float a) {
        ByteBuffer bytes = BufferUtils.createByteBuffer(16);
        bytes.putFloat(r).putFloat(g).putFloat(b).putFloat(a).flip();
        Texture2D result = new Texture2D(new Image(Image.Format.RGBA32F, 1, 1, bytes, ColorSpace.Linear));
        result.setWrap(Texture.WrapMode.Repeat);
        return result;
    }

    private static Texture2D pattern() {
        ByteBuffer bytes = BufferUtils.createByteBuffer(16 * 16 * 4);
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                bytes.put((byte) (x * 17)).put((byte) (y * 17)).put((byte) 60).put((byte) 255);
            }
        }
        bytes.flip();
        Texture2D result = new Texture2D(new Image(Image.Format.RGBA8, 16, 16, bytes, ColorSpace.Linear));
        result.setWrap(Texture.WrapMode.Repeat);
        result.setMagFilter(Texture.MagFilter.Bilinear);
        return result;
    }

    @Override
    public void simpleInitApp() {
        getSceneServices().setEnabled(false);
        setDisplayFps(false);
        setDisplayStatView(false);
        viewPort.setRenderPath(Boolean.getBoolean("terrain.deferred") ? RenderPath.Deferred : RenderPath.Forward);
        terrain = new TerrainQuad("Surface checks", 5, 9, new float[81]);
        rootNode.attachChild(terrain);
        cam.setLocation(new Vector3f(0, 5, 3));
        cam.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
    }

    private void bind(Material material, boolean advanced, String slot, String array, List<Texture> textures) {
        if (advanced) {
            material.setTexture(array, new TerrainTextureArray(textures));
        }
        for (int i = 0; i < textures.size(); i++) {
            if (advanced) {
                material.setInt(slot + i, i);
            } else {
                material.setTexture(slot + i, textures.get(i));
            }
        }
    }

    @Override
    public void simpleUpdate(float tpf) {
        if (frame % FRAMES != 0) {
            return;
        }
        int scenario = frame / FRAMES % SCENARIOS;
        boolean advanced = frame / FRAMES >= SCENARIOS;
        Material material = new Material(assetManager, advanced
                ? "Common/MatDefs/Terrain/AdvancedPBRTerrain.j3md" : "Common/MatDefs/Terrain/PBRTerrain.j3md");
        material.setBoolean("EnvironmentLighting", false);
        material.setBoolean("TerrainSurfaceFeatures", true);
        material.setBoolean("TerrainWorldMapping", true);
        material.setBoolean("UseSpecularAA", false);
        material.setFloat("NormalType", 1f);
        material.setInt("TerrainBlendMode", scenario == 1 || scenario == 3 ? 2 : 1);
        material.setInt("DebugValuesMode", scenario == 5 || scenario == 20 || scenario == 24 || scenario == 25 || scenario == 27 || scenario == 28 ? 2 : scenario == 6 ? 4
                : scenario == 10 || scenario == 11 || scenario == 16 || scenario == 17 || scenario == 21 || scenario == 22 || scenario == 26 ? 1 : 0);
        List<Texture> colors = (scenario >= 12 && scenario <= 14) || scenario == 23 || scenario == 29 ? List.of(pattern(), pattern())
                : List.of(pixel(1, 0, 0, 1), pixel(0, 1, 0, 1));
        bind(material, advanced, "AlbedoMap_", "AlbedoTextureArray", colors);
        bind(material, advanced, "NormalMap_", "NormalParallaxTextureArray",
                scenario == 21 || scenario == 22
                        ? List.of(pixel(0.8f, 0.5f, 0.9f, 1), pixel(0.8f, 0.5f, 0.9f, 1))
                        : List.of(pixel(0.5f, 0.5f, 1, 1), pixel(0.5f, 0.5f, 1, 1)));
        bind(material, advanced, "MetallicRoughnessMap_", "MetallicRoughnessAoEiTextureArray",
                List.of(pixel(0.2f, 0.3f, 0, 1), pixel(0.2f, 0.3f, 0, 1)));
        if (scenario != 3) {
            bind(material, advanced, "HeightMap_", "HeightTextureArray",
                    scenario == 29 ? List.of(pattern(), pattern()) : List.of(pixel(0.2f, 0, 0, 1), pixel(0.8f, 0, 0, 1)));
        }
        material.setTexture("AlphaMap", scenario == 2 ? pixel(0, 0, 0, 0) : pixel(0.5f, 0.5f, 0, 0));
        for (int i = 0; i < 2; i++) {
            material.setFloat("WorldTileSize_" + i, 1f);
            material.setFloat("Roughness_" + i, 1f);
            material.setFloat("Metallic_" + i, 0f);
            material.setBoolean("UseTriPlanarMapping_" + i, scenario < 19 && (scenario & 1) != 0);
            if (scenario == 20 || scenario == 24) {
                material.setFloat("RoughnessFloor_" + i, .7f);
            }
            if (scenario == 21 || scenario == 22) {
                material.setFloat("DetailNormalStrength_" + i, .5f);
            }
            if (scenario == 5) {
                material.setFloat("RoughnessContrast_" + i, 2f);
                material.setFloat("RoughnessBias_" + i, 0.1f);
            }
            if (scenario == 6) {
                material.setFloat("AoStrength_" + i, 0.25f);
            }
            if (scenario == 10) {
                material.setFloat("DetailNormalStrength_" + i, 1f);
            }
            if (scenario == 11) {
                material.setFloat("NormalStrength_" + i, 0f);
            }
            if (scenario == 13) {
                material.setFloat("ParallaxDepth_" + i, 0.3f);
            }
        }
        if (scenario == 4) {
            material.setBoolean("TerrainMacroVariation", true);
            material.setFloat("TerrainMacroStrength", 1f);
            material.setColor("TerrainMacroColorA", new ColorRGBA(0.5f, 0.5f, 0.5f, 1));
            material.setColor("TerrainMacroColorB", new ColorRGBA(0.5f, 0.5f, 0.5f, 1));
        }
        material.setBoolean("TerrainDetailPreservation", scenario == 19 || scenario == 20 || scenario == 22 || scenario == 23 || scenario == 25 || scenario == 26 || scenario == 28);
        if (scenario >= 25 && scenario <= 28) {
            bind(material, advanced, "DetailMap_", "DetailTextureArray",
                    List.of(pixel(scenario == 26 ? .8f : .5f, .5f, scenario == 26 ? .9f : 1f, 1f),
                            pixel(scenario == 26 ? .8f : .5f, .5f, scenario == 26 ? .9f : 1f, 1f)));
            material.setFloat("TerrainMicroDetailDistance", scenario == 28 ? .001f : 1000f);
            for (int i = 0; i < 2; i++) {
                material.setFloat("MicroNormalStrength_" + i, 1f);
                material.setFloat("DetailRoughnessStrength_" + i, .2f);
            }
        }
        material.setBoolean("TerrainDetile", scenario == 7 || scenario == 14 || scenario == 23);
        material.setBoolean("TerrainDetileFar", scenario == 14 || scenario == 23);
        if (scenario == 14) {
            // Beyond the near-only cutoff, stochastic sampling must remain visible.
            material.setFloat("TerrainDetileDistance", 0.001f);
        }
        material.setBoolean("TerrainParallax", scenario == 8 || scenario == 13 || scenario == 29);
        material.setBoolean("TerrainDualScale", scenario == 9);
        material.setBoolean("TerrainDetailNormals", scenario == 10 || scenario == 21 || scenario == 22);
        if (scenario == 15 || scenario == 18) {
            material.setTexture("TerrainColorMap", pixel(0.4f, 0.8f, 1f, 1f));
            material.setFloat("TerrainColorMapStrength", scenario == 18 ? 0f : 1f);
        }
        if (scenario == 16 || scenario == 17) {
            material.setTexture("TerrainNormalMap", pixel(0.8f, 0.5f, 0.9f, 1f));
            material.setFloat("TerrainNormalMapStrength", scenario == 16 ? 0f : 1f);
        }
        if (scenario == 9) {
            material.setFloat("TerrainNearDistance", 0f);
            material.setFloat("TerrainFarDistance", 1f);
        }
        if (scenario == 29) {
            material.setFloat("HeightMapTiling_0", 4f);
            material.setFloat("HeightMapTiling_1", 4f);
            material.setFloat("ParallaxDepth_0", .3f);
            material.setFloat("ParallaxDepth_1", .3f);
        }
        terrain.setMaterial(material);
    }

    @Override
    public void simpleRender(com.jme3.renderer.RenderManager manager) {
        if (frame % FRAMES == FRAMES - 1) {
            renderer.readFrameBufferWithFormat(viewPort.getOutputFrameBuffer(), pixels, Image.Format.RGBA8);
            int scenario = frame / FRAMES % SCENARIOS;
            boolean advanced = frame / FRAMES >= SCENARIOS;
            int[] actual = new int[SIZE * SIZE * 3];
            for (int i = 0; i < SIZE * SIZE; i++) {
                for (int c = 0; c < 3; c++) {
                    actual[i * 3 + c] = pixels.get(i * 4 + c) & 255;
                }
            }
            if (!advanced) {
                reference[scenario] = actual;
            } else {
                for (int i = 0; i < actual.length; i++) {
                    if (Math.abs(reference[scenario][i] - actual[i]) > 2) {
                        handleError("Array parity scenario=" + scenario + " pixel=" + i, new AssertionError());
                        return;
                    }
                }
            }
            float[] expected;
            switch (scenario) {
                case 1:
                    expected = new float[]{0, 1, 0};
                    break;
                case 2:
                    expected = new float[]{1, 0, 0};
                    break;
                case 4:
                    expected = new float[]{0.25f, 0.25f, 0};
                    break;
                case 5:
                    expected = new float[]{0.2f, 0.2f, 0.2f};
                    break;
                case 6:
                    expected = new float[]{0.8f, 0.8f, 0.8f};
                    break;
                case 10:
                case 11:
                case 16:
                    expected = new float[]{0, 1, 0};
                    break;
                case 15:
                    expected = new float[]{0.2f, 0.4f, 0};
                    break;
                case 26:
                case 17:
                    expected = new float[]{0.6f, 0.8f, 0};
                    break;
                case 25:
                    expected = new float[]{.4f, .4f, .4f};
                    break;
                case 20:
                    expected = new float[]{.7f, .7f, .7f};
                    break;
                case 27:
                case 28:
                case 24:
                    expected = new float[]{.3f, .3f, .3f};
                    break;
                default:
                    expected = new float[]{0.5f, 0.5f, 0};
                    break;
            }
            if (scenario < 12 || (scenario >= 15 && scenario <= 20) || scenario == 24 || (scenario >= 25 && scenario <= 28)) {
                int center = (SIZE / 2 * SIZE + SIZE / 2) * 3;
                for (int c = 0; c < 3; c++) {
                    if (Math.abs(actual[center + c] - expected[c] * 255f) > 2f) {
                        handleError("Surface result scenario=" + scenario + " channel=" + c
                                + " actual=" + actual[center + c], new AssertionError());
                        return;
                    }
                }
            } else if (scenario > 12 && scenario != 21) {
                int differences = 0;
                int baseline = scenario == 22 ? 21 : scenario == 23 ? 14 : 12;
                for (int i = 0; i < actual.length; i++) {
                    if (Math.abs(actual[i] - reference[baseline][i]) > 2) {
                        differences++;
                    }
                }
                if (differences < 20) {
                    handleError("Optional surface effect had no visible influence " + scenario, new AssertionError());
                    return;
                }
            }
            System.out.println("TERRAIN_SURFACE_CASE " + scenario + " advanced=" + advanced);
        }
        if (++frame == FRAMES * SCENARIOS * 2) {
            System.out.println("TERRAIN_SURFACE_FEATURES_PASS");
            stop();
        }
    }

    @Override
    public void handleError(String message, Throwable failure) {
        System.err.println(message);
        failure.printStackTrace();
        System.exit(1);
    }
}
