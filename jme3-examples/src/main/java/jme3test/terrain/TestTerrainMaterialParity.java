package jme3test.terrain;

import com.jme3.app.SimpleApplication;
import com.jme3.light.DirectionalLight;
import com.jme3.light.EnvironmentLight;
import com.jme3.material.Material;
import com.jme3.math.ColorRGBA;
import com.jme3.math.FastMath;
import com.jme3.math.Quaternion;
import com.jme3.math.Vector3f;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.terrain.TerrainTextureArray;
import com.jme3.terrain.geomipmap.TerrainQuad;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.texture.TextureCubeMap;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Offscreen comparison of PBRLighting and the two terrain materials under direct,
 * environment and combined lighting. Tests neutral normal maps on horizontal and
 * negative-Z surfaces, UV and triplanar frames, and nonuniform world scale.
 * Requires OpenGL 4.3 and texture arrays; no input controls. Run
 * {@code ./gradlew :jme3-examples:terrainMaterialParitySmoke}.
 * <pre>{@code
 * // 第一步：默认创建 Advanced 地形；数组层的格式、尺寸和 mip 布局必须相同。
 * Material material = new Material(assets, "Common/MatDefs/Terrain/AdvancedPBRTerrain.j3md");
 * material.setTexture("AlbedoTextureArray", new TerrainTextureArray(List.of(colorTexture)));
 * material.setInt("AlbedoMap_0", 0);
 * material.setFloat("Roughness_0", 0.6f);
 * material.setBoolean("EnvironmentLighting", true);
 * // 第二步：法线数据使用线性空间，按源图选择 OpenGL +Y 或 DirectX -Y。
 * material.setFloat("NormalType", 1f);
 * material.setBoolean("UseTriPlanarMapping_0", true);
 * terrain.setMaterial(material); // 在拥有场景的渲染线程执行。
 * // 第三步：同一场景附加 DirectionalLight 和已完成预过滤的 EnvironmentLight。
 * // 第四步：不支持 TextureArray 时创建 PBRTerrain，并把图层直接绑定到 AlbedoMap_0。
 * // 关闭三平面映射可恢复网格 UV；此设置不启用材质位移或视差。
 * }</pre>
 */
public final class TestTerrainMaterialParity extends SimpleApplication {
    private static final int SIZE = 64;
    private static final int FRAMES = 4;
    private static final int CASES = 36;
    private final DirectionalLight sun = new DirectionalLight();
    private final EnvironmentLight sky = new EnvironmentLight();
    private final int[][] reference = new int[12][3];
    private final ByteBuffer pixels = BufferUtils.createByteBuffer(SIZE * SIZE * 4);
    private TerrainQuad terrain;
    private int frame;

    public static void main(String[] args) {
        TestTerrainMaterialParity application = new TestTerrainMaterialParity();
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(AppSettings.LWJGL_OPENGL43);
        settings.setAudioRenderer(null);
        settings.setResolution(SIZE, SIZE);
        settings.setGammaCorrection(false);
        application.setSettings(settings);
        application.setShowSettings(false);
        application.start(JmeContext.Type.OffscreenSurface);
    }

    private static Texture2D pixel(float r, float g, float b) {
        ByteBuffer bytes = BufferUtils.createByteBuffer(16);
        bytes.putFloat(r).putFloat(g).putFloat(b).putFloat(1f).flip();
        return new Texture2D(new Image(Image.Format.RGBA32F, 1, 1, bytes, ColorSpace.Linear));
    }

    @Override
    public void simpleInitApp() {
        getSceneServices().setEnabled(false);
        viewPort.setRenderPath(Boolean.getBoolean("terrain.deferred")
                ? com.jme3.renderer.RenderPath.Deferred : com.jme3.renderer.RenderPath.Forward);
        setDisplayFps(false);
        setDisplayStatView(false);
        terrain = new TerrainQuad("Lighting comparison", 5, 9, new float[81]);
        terrain.setLocalScale(2f, 0.5f, 1.5f);
        rootNode.attachChild(terrain);
        rootNode.addLight(sun);
        ArrayList<ByteBuffer> faces = new ArrayList<>();
        for (int face = 0; face < 6; face++) {
            faces.add(pixel(0.1f, 0.1f, 0.1f).getImage().getData(0));
        }
        sky.setPrefilteredMap(new TextureCubeMap(new Image(Image.Format.RGBA32F,
                1, 1, 0, faces, ColorSpace.Linear)));
        sky.setNbMipMaps(1);
        Vector3f[] sh = new Vector3f[9];
        Arrays.fill(sh, Vector3f.ZERO);
        sh[0] = new Vector3f(0.25f, 0.25f, 0.25f);
        sky.setShCoeffs(sh);
        sky.setReady(true);
        rootNode.addLight(sky);
    }

    @Override
    public void simpleUpdate(float tpf) {
        if (frame % FRAMES != 0) {
            return;
        }
        int index = frame / FRAMES;
        int model = index % 3;
        int group = index / 3;
        int lighting = group % 3;
        boolean triplanar = group / 3 % 2 != 0;
        boolean vertical = group / 6 != 0;
        terrain.setLocalRotation(vertical ? new Quaternion().fromAngleAxis(-FastMath.HALF_PI, Vector3f.UNIT_X)
                : Quaternion.IDENTITY);
        cam.setLocation(vertical ? new Vector3f(0, 0, -10) : new Vector3f(0, 10, 0));
        cam.lookAt(Vector3f.ZERO, vertical ? Vector3f.UNIT_Y : Vector3f.UNIT_Z);
        sun.setDirection(vertical ? new Vector3f(-0.2f, 0.1f, 1f).normalizeLocal()
                : new Vector3f(-0.2f, -1f, -0.1f).normalizeLocal());
        sun.setCastShadow(false);
        sun.setColor(lighting == 1 ? ColorRGBA.Black : ColorRGBA.White);
        String definition = model == 0 ? "Common/MatDefs/Light/PBRLighting.j3md"
                : model == 1 ? "Common/MatDefs/Terrain/PBRTerrain.j3md"
                : "Common/MatDefs/Terrain/AdvancedPBRTerrain.j3md";
        Material material = new Material(assetManager, definition);
        material.setBoolean("EnvironmentLighting", lighting != 0);
        material.setBoolean("UseSpecularAA", false);
        if (model == 0) {
            material.setColor("BaseColor", new ColorRGBA(0.45f, 0.3f, 0.15f, 1f));
            material.setFloat("Roughness", 0.6f);
            material.setFloat("Metallic", 0f);
        } else {
            material.setBoolean("TerrainSurfaceFeatures", Boolean.getBoolean("terrain.quality"));
            Texture color = pixel(0.45f, 0.3f, 0.15f);
            Texture normal = pixel(0.5f, 0.5f, 1f);
            if (model == 2) {
                material.setTexture("AlbedoTextureArray", new TerrainTextureArray(List.of(color)));
                material.setTexture("NormalParallaxTextureArray", new TerrainTextureArray(List.of(normal)));
                material.setInt("AlbedoMap_0", 0);
                material.setInt("NormalMap_0", 0);
            } else {
                material.setTexture("AlbedoMap_0", color);
                material.setTexture("NormalMap_0", normal);
            }
            material.setFloat("AlbedoMap_0_scale", 1f);
            material.setFloat("Roughness_0", 0.6f);
            material.setFloat("Metallic_0", 0f);
            material.setFloat("NormalType", 1f);
            material.setBoolean("UseTriPlanarMapping_0", triplanar);
        }
        terrain.setMaterial(material);
    }

    @Override
    public void simpleRender(com.jme3.renderer.RenderManager manager) {
        if (frame % FRAMES == FRAMES - 1) {
            renderer.readFrameBufferWithFormat(viewPort.getOutputFrameBuffer(), pixels, Image.Format.RGBA8);
            int index = frame / FRAMES;
            int group = index / 3;
            int model = index % 3;
            int center = (SIZE / 2 * SIZE + SIZE / 2) * 4;
            for (int channel = 0; channel < 3; channel++) {
                int value = pixels.get(center + channel) & 255;
                if (model == 0) {
                    reference[group][channel] = value;
                } else if (Math.abs(reference[group][channel] - value) > 2) {
                    handleError("Terrain/PBR mismatch group=" + group + " model=" + model
                            + " channel=" + channel + " expected=" + reference[group][channel]
                            + " actual=" + value, new AssertionError());
                    return;
                }
            }
            System.out.println("TERRAIN_PARITY_CASE " + index);
        }
        if (++frame == FRAMES * CASES) {
            System.out.println("TERRAIN_MATERIAL_PARITY_PASS");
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
