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
 * Compares actual user-provided color/normal/packed DDS on PBRLighting and terrain.
 * Read-only reference usage: PBRLighting and shared renderer code are not modified.
 * Requires OpenGL4.3 and three compatible DDS files named prefix-color.dds,
 * prefix-normal.dds and prefix-surface.dds. No input controls.
 * 第一步：准备同组颜色、线性 OpenGL 法线和 AO/Roughness/Metallic 打包 DDS。
 * 第二步：以 -Dterrain.textureFolder=/path -Dterrain.texturePrefix=prefix 运行本类。
 * 第三步：可用 -Dterrain.quality=true 检查地形可选表面路径；默认检查旧路径。
 * 第四步：用 -Dterrain.deferred=true 检查 Deferred；无此参数时是 Forward。
 * Includes real tangent-space normal response, rotated planes and nonuniform scale.
 * This isolated comparison does not export engine assets or build/start SDK.
 * Automated entry: {@code ./gradlew :jme3-examples:terrainTexturedParitySmoke
 * -PterrainTextureFolder=/path -PterrainTexturePrefix=prefix}.
 */
public final class TestTerrainTexturedParity extends SimpleApplication {
    private static final int SIZE = 64;
    private static final int FRAMES = 4;
    private static final int CASES = 36;
    private final DirectionalLight sun = new DirectionalLight();
    private final EnvironmentLight sky = new EnvironmentLight();
    private final int[][] reference = new int[12][SIZE * SIZE * 3];
    private final ByteBuffer pixels = BufferUtils.createByteBuffer(SIZE * SIZE * 4);
    private TerrainQuad terrain;
    private final com.jme3.scene.Node referencePlane = new com.jme3.scene.Node("Independent PBR reference");
    private int frame;

    public static void main(String[] args) {
        TestTerrainTexturedParity application = new TestTerrainTexturedParity();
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
        String directory = System.getProperty("terrain.textureFolder");
        if (directory == null) {
            throw new IllegalArgumentException("Set -Dterrain.textureFolder and -Dterrain.texturePrefix");
        }
        assetManager.registerLocator(directory, com.jme3.asset.plugins.FileLocator.class);
        viewPort.setRenderPath(Boolean.getBoolean("terrain.deferred")
                ? com.jme3.renderer.RenderPath.Deferred : com.jme3.renderer.RenderPath.Forward);
        setDisplayFps(false);
        setDisplayStatView(false);
        terrain = new TerrainQuad("Lighting comparison", 5, 9, new float[81]);
        terrain.setLocalScale(2f, 0.5f, 1.5f);
        // Independent analytic quad: U is +X, V is -Z, N is +Y.
        // Avoid inheriting terrain mesh buffers or terrain-control lifecycle.
        com.jme3.scene.Mesh referenceMesh = new com.jme3.scene.Mesh();
        referenceMesh.setBuffer(com.jme3.scene.VertexBuffer.Type.Position, 3,
                new float[]{-4, 0, -4, 4, 0, -4, -4, 0, 4, 4, 0, 4});
        referenceMesh.setBuffer(com.jme3.scene.VertexBuffer.Type.Normal, 3,
                new float[]{0, 1, 0, 0, 1, 0, 0, 1, 0, 0, 1, 0});
        referenceMesh.setBuffer(com.jme3.scene.VertexBuffer.Type.Tangent, 4,
                new float[]{1, 0, 0, 1, 1, 0, 0, 1, 1, 0, 0, 1, 1, 0, 0, 1});
        referenceMesh.setBuffer(com.jme3.scene.VertexBuffer.Type.TexCoord, 2,
                new float[]{0, 1, 1, 1, 0, 0, 1, 0});
        referenceMesh.setBuffer(com.jme3.scene.VertexBuffer.Type.Index, 3, new int[]{0, 2, 1, 1, 2, 3});
        referenceMesh.updateBound();
        com.jme3.scene.Geometry referenceGeometry = new com.jme3.scene.Geometry("PBR quad", referenceMesh);
        referenceGeometry.setLocalScale(terrain.getLocalScale());
        referencePlane.attachChild(referenceGeometry);
        rootNode.attachChild(referencePlane);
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
        boolean triplanar = false;
        boolean vertical = group / 6 != 0;
        terrain.setLocalRotation(vertical ? new Quaternion().fromAngleAxis(-FastMath.HALF_PI, Vector3f.UNIT_X)
                : Quaternion.IDENTITY);
        referencePlane.setLocalRotation(terrain.getLocalRotation());
        referencePlane.setCullHint(model == 0 ? com.jme3.scene.Spatial.CullHint.Inherit : com.jme3.scene.Spatial.CullHint.Always);
        terrain.setCullHint(model == 0 ? com.jme3.scene.Spatial.CullHint.Always : com.jme3.scene.Spatial.CullHint.Inherit);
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
        String prefix = System.getProperty("terrain.texturePrefix", "poliigon_forest003_var1");
        Texture colorMap = assetManager.loadTexture(prefix + "-color.dds").clone();
        Texture normalMap = assetManager.loadTexture(prefix + "-normal.dds").clone();
        Texture packedMap = assetManager.loadTexture(prefix + "-surface.dds").clone();
        normalMap.setImage(normalMap.getImage().clone());
        packedMap.setImage(packedMap.getImage().clone());
        normalMap.getImage().setColorSpace(ColorSpace.Linear);
        packedMap.getImage().setColorSpace(ColorSpace.Linear);
        if (Boolean.getBoolean("terrain.constantNormal")) {
            normalMap = pixel(0.5f, 0.7f, 0.95f);
        }
        material.setFloat("NormalType", 1f);
        if (model == 0) {
            material.setTexture("BaseColorMap", colorMap);
            material.setTexture("NormalMap", normalMap);
            material.setTexture("MetallicRoughnessMap", packedMap);
            material.setBoolean("AoPackedInMRMap", true);
            material.setColor("BaseColor", ColorRGBA.White);
            material.setFloat("Roughness", 0.6f);
            material.setFloat("Metallic", 0f);
        } else {
            material.setBoolean("TerrainSurfaceFeatures", Boolean.getBoolean("terrain.quality"));
            Texture color = colorMap;
            Texture normal = normalMap;
            if (model == 2) {
                material.setTexture("AlbedoTextureArray", new TerrainTextureArray(List.of(color)));
                material.setTexture("NormalParallaxTextureArray", new TerrainTextureArray(List.of(normal)));
                material.setTexture("MetallicRoughnessAoEiTextureArray", new TerrainTextureArray(List.of(packedMap)));
                material.setInt("MetallicRoughnessMap_0", 0);
                material.setInt("AlbedoMap_0", 0);
                material.setInt("NormalMap_0", 0);
            } else {
                material.setTexture("AlbedoMap_0", color);
                material.setTexture("NormalMap_0", normal);
                material.setTexture("MetallicRoughnessMap_0", packedMap);
            }
            material.setFloat("AlbedoMap_0_scale", 1f);
            material.setFloat("Roughness_0", 0.6f);
            material.setFloat("Metallic_0", 0f);
            material.setFloat("NormalType", 1f);
            material.setBoolean("UseTriPlanarMapping_0", triplanar);
        }
        if (Integer.getInteger("terrain.debugChannel", -1) >= 0) {
            material.setInt("DebugValuesMode", Integer.getInteger("terrain.debugChannel"));
        }
        if (model == 0) {
            referencePlane.setMaterial(material);
        } else {
            terrain.setMaterial(material);
        }
    }

    @Override
    public void simpleRender(com.jme3.renderer.RenderManager manager) {
        if (frame % FRAMES == FRAMES - 1) {
            renderer.readFrameBufferWithFormat(viewPort.getOutputFrameBuffer(), pixels, Image.Format.RGBA8);
            int index = frame / FRAMES;
            int group = index / 3;
            int model = index % 3;
            int center = (SIZE / 2 * SIZE + SIZE / 2) * 4;
            if (Integer.getInteger("terrain.debugChannel", -1) == 1 && group == 0) {
                java.awt.image.BufferedImage image = new java.awt.image.BufferedImage(SIZE, SIZE,
                        java.awt.image.BufferedImage.TYPE_INT_RGB);
                for (int y = 0; y < SIZE; y++) {
                    for (int x = 0; x < SIZE; x++) {
                        int offset = (y * SIZE + x) * 4;
                        image.setRGB(x, SIZE - y - 1, ((pixels.get(offset) & 255) << 16)
                                | ((pixels.get(offset + 1) & 255) << 8) | (pixels.get(offset + 2) & 255));
                    }
                }
                try {
                    java.nio.file.Path output = java.nio.file.Path.of(System.getProperty(
                            "terrain.captureDirectory", "build/terrain-textured-parity"));
                    java.nio.file.Files.createDirectories(output);
                    javax.imageio.ImageIO.write(image, "png", output.resolve("normal-reference-" + model + ".png").toFile());
                } catch (java.io.IOException failure) {
                    throw new RuntimeException(failure);
                }
            }
            int maximum = 0;
            long total = 0;
            for (int pixelIndex = 0; pixelIndex < SIZE * SIZE; pixelIndex++) {
                for (int channel = 0; channel < 3; channel++) {
                    int value = pixels.get(pixelIndex * 4 + channel) & 255;
                    int sampleIndex = pixelIndex * 3 + channel;
                    if (model == 0) {
                        reference[group][sampleIndex] = value;
                    } else {
                        int difference = Math.abs(reference[group][sampleIndex] - value);
                        maximum = Math.max(maximum, difference);
                        total += difference;
                    }
                }
            }
            double mean = total / (double) (SIZE * SIZE * 3);
            System.out.println("TEXTURED_DIFFERENCE group=" + group + " model=" + model
                    + " mean=" + mean + " max=" + maximum);
            if (maximum > 2 || mean > 0.05) {
                handleError("Textured PBR/terrain mismatch group=" + group + " model=" + model,
                        new AssertionError());
                return;
            }
            System.out.println("TERRAIN_PARITY_CASE " + index);
        }
        if (++frame == FRAMES * CASES) {
            System.out.println("TERRAIN_TEXTURED_PARITY_PASS");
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
