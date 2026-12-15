package jme3test.sdf;

import com.jme3.app.SimpleApplication;
import com.jme3.asset.plugins.FileLocator;
import com.jme3.light.DirectionalLight;
import com.jme3.material.Material;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.RenderPath;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mesh;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.plugins.sdf.SDFGIAppState;
import com.jme3.scene.plugins.sdf.SDFGISettings;
import com.jme3.scene.plugins.sdf.SdfGenerator;
import com.jme3.scene.plugins.sdf.SdfGiWorld;
import com.jme3.scene.plugins.sdf.SdfSettings;
import com.jme3.scene.plugins.sdf.SurfaceAttributeBaker;
import com.jme3.scene.shape.Box;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.terrain.geomipmap.TerrainQuad;
import com.jme3.texture.Image;
import com.jme3.util.BufferUtils;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import javax.imageio.ImageIO;

/**
 * TestSdfGiTerrain shows how to export optional static height-field proxies.
 * Run {@code gradlew :jme3-examples:sdfGiTerrainSmoke} for desktop GL 4.3,
 * or {@code gradlew :jme3-examples:sdfGiTerrainVulkanSmoke} for Vulkan playback
 * of the GL-generated cache. Both require compute, float textures and deferred
 * opaque PBR. With no arguments use the ordinary fly camera (WASD and mouse).
 * The automated --verify path crosses two adjoining 160-unit terrain tiles,
 * unloads them over empty space, jumps to a third tile at X=8192 and returns.
 * The white panels are receivers only. Their color in indirect-only mode
 * verifies which of the three differently colored terrain caches contributed.
 *
 * <pre>{@code
 * // 第一步：在离线 GL 工具的渲染线程上，读取已经完成变换的 TerrainQuad 根。
 * terrain.updateGeometricState();
 * // 第二步：每四个高度样本保留一个，保留两端点。相邻块必须使用一致的边界采样。
 * Geometry proxy = TestSdfGiTerrain.proxy(terrain, 4, averagePbrMaterial);
 * SdfGenerator.bake(proxy, new SdfSettings(64, 48, 64, .025f,
 *         SdfSettings.SignMode.UNSIGNED), null).attachTo(proxy);
 * SurfaceAttributeBaker.bake(proxy, "terrain-v1", renderManager, viewPort, 64, null).attachTo(proxy);
 * // 第三步：每块只登记一次，代理不挂到场景树。全部登记完成后发布一个新索引。
 * SdfGiWorld index = new SdfGiWorld();
 * index.add(proxy, assets, "GI/Terrain");
 * index.save(assets.resolve("GI/Terrain-v1.j3o"));
 * // 第四步：在运行时给已有状态设置索引，空字符串恢复为仅使用场景内的烘焙数据。
 * SDFGISettings options = gi.getEffectiveSettings();
 * options.setWorldIndex("GI/Terrain-v1.j3o");
 * options.setStreamMiB(64);
 * gi.setSettings(options);
 * // 第五步：切回仅场景内缓存，或调用 gi.clearOverrides() 恢复启动配置。
 * options.setWorldIndex("");
 * gi.setSettings(options);
 * }</pre>
 *
 * A simplified open mesh uses unsigned distances. Choose a representative
 * diffuse material, or provide a compatible surface-capture material for the
 * actual terrain layers. This example does not model holes, overhangs or live
 * sculpting. Re-export changed tiles. The original terrain stays drawable and
 * never holds SDFGI bake data. No terrain dependency is added to core or plugins.
 */
public final class TestSdfGiTerrain extends SimpleApplication {
    private static final Path OUTPUT = Path.of("build", "sdfgi", "terrain");
    private static final int SIZE = 65;
    private static final float[] CENTERS = {-80, 80, 8192};
    private static final float[] ROUTE = {-80, 0, 80, 2048, 8192, -80};
    private static final int[] ACTIVE = {1, 2, 1, 0, 1, 1};
    private static final int[] CHANNEL = {0, -1, 1, -1, 2, 0};
    private static final ColorRGBA[] COLORS = {
        new ColorRGBA(.95f, .04f, .02f, 1),
        new ColorRGBA(.04f, .95f, .03f, 1),
        new ColorRGBA(.03f, .06f, .95f, 1)
    };

    private boolean verify;
    private boolean vulkan;
    private SDFGIAppState gi;
    private int stage;
    private int frames;
    private int stable;
    private float x = ROUTE[0];

    public static void main(String[] args) {
        TestSdfGiTerrain app = new TestSdfGiTerrain();
        app.verify = Arrays.asList(args).contains("--verify");
        app.vulkan = Arrays.asList(args).contains("--vulkan");
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(app.vulkan ? AppSettings.VULKAN_10 : AppSettings.LWJGL_OPENGL43);
        settings.setResolution(640, 360);
        settings.setAudioRenderer(null);
        settings.setSamples(0);
        settings.setVSync(false);
        settings.setFrameRate(-1);
        settings.setTitle("SDFGI terrain stream");
        app.setSettings(settings);
        app.setShowSettings(false);
        app.setPauseOnLostFocus(false);
        app.start(app.verify ? JmeContext.Type.OffscreenSurface : JmeContext.Type.Display);
    }

    /**
     * Sample a standard unit-step TerrainQuad root into a detached static mesh.
     * Set scale through the scene transform, not the deprecated step-scale
     * constructor. The output inherits the current world transform.
     * @param terrain tile with up-to-date world transform
     * @param stride positive integer dividing the number of grid intervals
     * @param material PBR material supporting the SurfaceCapture technique
     * @return detached proxy, to be baked and then discarded
     */
    public static Geometry proxy(TerrainQuad terrain, int stride, Material material) {
        int side = terrain.getTotalSize();
        float[] heights = terrain.getHeightMap();
        if (stride <= 0 || (side - 1) % stride != 0 || heights.length != side * side) {
            throw new IllegalArgumentException("Expected a complete terrain root and a stride dividing size - 1");
        }
        int width = (side - 1) / stride + 1;
        float[] positions = new float[width * width * 3];
        float[] normals = new float[positions.length];
        float[] texCoords = new float[width * width * 2];
        int[] indices = new int[(width - 1) * (width - 1) * 6];
        int offset = 0;
        for (int row = 0; row < width; row++) {
            int z = row * stride;
            int north = Math.max(0, z - stride);
            int south = Math.min(side - 1, z + stride);
            for (int col = 0; col < width; col++) {
                int x = col * stride;
                int west = Math.max(0, x - stride);
                int east = Math.min(side - 1, x + stride);
                int v = col + width * row;
                positions[3 * v] = x - (side - 1) * .5f;
                positions[3 * v + 1] = heights[z * side + x];
                positions[3 * v + 2] = z - (side - 1) * .5f;
                float dx = (heights[z * side + east] - heights[z * side + west]) / (east - west);
                float dz = (heights[south * side + x] - heights[north * side + x]) / (south - north);
                Vector3f normal = new Vector3f(-dx, 1, -dz).normalizeLocal();
                normals[3 * v] = normal.x;
                normals[3 * v + 1] = normal.y;
                normals[3 * v + 2] = normal.z;
                texCoords[2 * v] = (float) x / (side - 1);
                texCoords[2 * v + 1] = (float) z / (side - 1);
                if (col + 1 < width && row + 1 < width) {
                    indices[offset++] = v;
                    indices[offset++] = v + width;
                    indices[offset++] = v + 1;
                    indices[offset++] = v + 1;
                    indices[offset++] = v + width;
                    indices[offset++] = v + width + 1;
                }
            }
        }
        Mesh mesh = new Mesh();
        mesh.setBuffer(VertexBuffer.Type.Position, 3, positions);
        mesh.setBuffer(VertexBuffer.Type.Normal, 3, normals);
        mesh.setBuffer(VertexBuffer.Type.TexCoord, 2, texCoords);
        mesh.setBuffer(VertexBuffer.Type.Index, 3, indices);
        mesh.updateBound();
        mesh.setStatic();
        Geometry result = new Geometry("GI " + terrain.getName(), mesh);
        result.setLocalTransform(terrain.getWorldTransform().clone());
        result.setMaterial(material);
        result.updateGeometricState();
        return result;
    }

    private Material matte(ColorRGBA color) {
        Material material = new Material(assetManager, "Common/MatDefs/Light/PBRLighting.j3md");
        material.setColor("BaseColor", color);
        material.setFloat("Roughness", .95f);
        material.setFloat("Metallic", 0);
        return material;
    }

    private TerrainQuad terrain(int index) {
        float[] heights = new float[SIZE * SIZE];
        for (int z = 0; z < SIZE; z++) {
            for (int col = 0; col < SIZE; col++) {
                double wave = Math.sin(2 * Math.PI * col / (SIZE - 1)) * Math.cos(.27 * z);
                heights[col + z * SIZE] = (float) (.12 * Math.sin(.22 * z) + (.36 + .1 * index) * wave);
            }
        }
        TerrainQuad terrain = new TerrainQuad("Tile " + index, 17, SIZE, heights);
        terrain.setLocalTranslation(CENTERS[index], 0, 0);
        terrain.setLocalScale(2.5f, 1, 2.5f);
        terrain.setMaterial(matte(COLORS[index]));
        rootNode.attachChild(terrain);
        Geometry panel = new Geometry("White receiver " + index, new Box(1f, 1f, .1f));
        panel.setMaterial(matte(ColorRGBA.White));
        panel.setLocalTranslation(CENTERS[index], 1, 0);
        rootNode.attachChild(panel);
        return terrain;
    }

    private String prepareTiles() throws IOException {
        Files.createDirectories(OUTPUT);
        Path pointer = OUTPUT.resolve("latest-index.txt");
        SdfGiWorld index = new SdfGiWorld();
        for (int i = 0; i < CENTERS.length; i++) {
            TerrainQuad tile = terrain(i);
            rootNode.updateGeometricState();
            if (!vulkan) {
                Geometry surface = proxy(tile, 4, matte(COLORS[i]));
                SdfGenerator.bake(surface, new SdfSettings(64, 48, 64, .025f,
                        SdfSettings.SignMode.UNSIGNED), null).attachTo(surface);
                SurfaceAttributeBaker.bake(surface, "terrain-v1", renderManager, viewPort, 64, null)
                        .attachTo(surface);
                index.add(surface, OUTPUT, "chunks");
            }
        }
        if (!vulkan) {
            Path folder = Files.createTempDirectory(OUTPUT, "set-");
            index.save(folder.resolve("terrain.j3o"));
            Files.writeString(pointer, folder.getFileName() + "/terrain.j3o");
        }
        assetManager.registerLocator(OUTPUT.toAbsolutePath().toString(), FileLocator.class);
        return Files.readString(pointer).trim();
    }

    @Override
    public void simpleInitApp() {
        setDisplayFps(false);
        setDisplayStatView(false);
        flyCam.setEnabled(!verify);
        flyCam.setMoveSpeed(35);
        cam.setFrustumPerspective(50, (float) cam.getWidth() / cam.getHeight(), .1f, 400);
        moveCamera();
        viewPort.setRenderPath(RenderPath.TiledDeferredGPU);
        DirectionalLight sun = new DirectionalLight();
        sun.setDirection(new Vector3f(-.2f, -1, -.25f).normalizeLocal());
        sun.setColor(new ColorRGBA(3, 3, 3, 1));
        rootNode.addLight(sun);
        SDFGISettings options = new SDFGISettings();
        try {
            options.setWorldIndex(prepareTiles());
        } catch (IOException failure) {
            throw new IllegalStateException("Prepare the terrain cache on OpenGL before Vulkan playback", failure);
        }
        options.setEnabled(true);
        options.setStreamMiB(8);
        options.setBaseProbeSpacing(.5f);
        options.setProbeCascades(2);
        options.setMaxProbesPerFrame(512);
        options.setRaysPerProbe(64);
        gi = stateManager.getState(SDFGIAppState.class);
        if (gi == null) {
            gi = new SDFGIAppState(rootNode, viewPort, options);
            stateManager.attach(gi);
        } else {
            gi.setSettings(options);
        }
        if (verify) {
            gi.setDebugMode(1);
        }
    }

    private void moveCamera() {
        cam.setLocation(new Vector3f(x, 1.8f, 3.2f));
        cam.lookAt(new Vector3f(x, .8f, 0), Vector3f.UNIT_Y);
    }

    @Override
    public void simpleUpdate(float tpf) {
        if (verify && stage < ROUTE.length) {
            x = stage == 1 || stage == 2 ? Math.min(ROUTE[stage], x + 2) : ROUTE[stage];
            moveCamera();
        }
    }

    @Override
    public void simpleRender(RenderManager manager) {
        if (!verify || stage >= ROUTE.length) {
            return;
        }
        String status = gi.getStatus();
        if (++frames > 3000 || status.contains(" failed=") && !status.contains(" failed=0 ")) {
            throw new AssertionError("Terrain streaming failed at stage " + stage + " " + status);
        }
        boolean ready = x == ROUTE[stage] && status.contains(" active=" + ACTIVE[stage] + " pending=0 ")
                && status.contains(" failed=0 limited=0 ") && (ACTIVE[stage] == 0
                ? viewPort.getSdfGiLighting() == null : viewPort.getSdfGiLighting() != null);
        stable = ready ? stable + 1 : 0;
        if (stable >= (ACTIVE[stage] == 0 ? 5 : 90)) {
            System.out.println("SDFGI_TERRAIN stage=" + stage + " x=" + x + " " + status);
            if (CHANNEL[stage] >= 0) {
                capture(CHANNEL[stage]);
            }
            stable = 0;
            stage++;
            if (stage == ROUTE.length) {
                System.out.println("SDFGI_TERRAIN_PASS");
                stop();
            }
        }
    }

    private void capture(int channel) {
        int width = cam.getWidth();
        int height = cam.getHeight();
        ByteBuffer pixels = BufferUtils.createByteBuffer(width * height * 4);
        renderer.readFrameBufferWithFormat(viewPort.getOutputFrameBuffer(), pixels, Image.Format.RGBA8);
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        long[] sum = new long[3];
        for (int y = 0; y < height; y++) {
            for (int col = 0; col < width; col++) {
                int i = 4 * (col + width * y);
                int r = pixels.get(i) & 255;
                int g = pixels.get(i + 1) & 255;
                int b = pixels.get(i + 2) & 255;
                image.setRGB(col, height - 1 - y, (r << 16) | (g << 8) | b);
                if (Math.abs(col - width / 2) < 40 && Math.abs(y - height / 2) < 40) {
                    sum[0] += r;
                    sum[1] += g;
                    sum[2] += b;
                }
            }
        }
        String label = (vulkan ? "vk-" : "gl-") + stage + ".png";
        try {
            ImageIO.write(image, "png", OUTPUT.resolve(label).toFile());
        } catch (IOException error) {
            throw new IllegalStateException(error);
        }
        System.out.println("SDFGI_TERRAIN panel RGB " + Arrays.toString(sum));
        if (sum[channel] < 6400 || sum[channel] <= 1.2 * Math.max(sum[(channel + 1) % 3], sum[(channel + 2) % 3])) {
            throw new AssertionError("Missing or stale bounce light at " + label);
        }
    }

    @Override
    public void handleError(String message, Throwable failure) {
        if (verify) {
            failure.printStackTrace();
            System.exit(1);
        }
        super.handleError(message, failure);
    }
}
