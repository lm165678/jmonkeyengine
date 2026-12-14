/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package jme3test.texture;

import com.jme3.app.SimpleApplication;
import com.jme3.asset.AssetManager;
import com.jme3.asset.DesktopAssetManager;
import com.jme3.asset.TextureKey;
import com.jme3.asset.plugins.FileLocator;
import com.jme3.export.binary.BinaryExporter;
import com.jme3.light.AmbientLight;
import com.jme3.light.DirectionalLight;
import com.jme3.material.Material;
import com.jme3.math.ColorRGBA;
import com.jme3.math.FastMath;
import com.jme3.math.Vector3f;
import com.jme3.renderer.RenderPath;
import com.jme3.scene.Geometry;
import com.jme3.scene.Node;
import com.jme3.scene.Spatial;
import com.jme3.scene.shape.Box;
import com.jme3.scene.shape.Quad;
import com.jme3.scene.shape.Sphere;
import com.jme3.system.AppSettings;
import com.jme3.terrain.TerrainTextureArray;
import com.jme3.terrain.geomipmap.TerrainQuad;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import com.jme3.vt.ProjectPagePacks;
import com.jme3.vt.VirtualTerrain;
import com.jme3.vt.VirtualTextureAppState;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * Windowed VT stress scene. Run on the examples runtime classpath with
 * desktop OpenGL 4.3 or Vulkan, BC3, SSBO, and compute for RVT. WASD/mouse
 * and Escape work outside verification. Use a new directory for each layout.
 * The generated files are reusable by tools/vt/measure.py --world.
 * <pre>{@code
 * java -Dverify=true -DpageSize=64 jme3test.texture.TestVirtualWorld
 * java -Dverify=true -Dvulkan=true -DpageSize=256 jme3test.texture.TestVirtualWorld
 * java -DworldDir=build/world -DgenerateOnly=true jme3test.texture.TestVirtualWorld
 * }</pre>
 * The scripted camera visits all five terrain materials, climbs above an
 * adaptive runtime surface, turns, teleports, disables VT and restores it.
 * The cold phase clears VT fine pages only. OS file caches are unaffected.
 */
public final class TestVirtualWorld extends SimpleApplication {
    private static final String SCENE = "World.j3o";
    private static final String[] MATERIALS = {"Terrain", "HeightBasedTerrain", "TerrainLighting",
        "PBRTerrain", "AdvancedPBRTerrain", "PBRTerrain", "AdvancedPBRTerrain"};
    private static final int COUNT = 64;
    private static final int EDGE = 1024;
    private Path root;
    private VirtualTextureAppState streaming;
    private int frame;
    private volatile boolean passed;

    public static void main(String[] args) throws IOException {
        TestVirtualWorld app = new TestVirtualWorld();
        String path = System.getProperty("worldDir");
        int pageSize = Integer.getInteger("pageSize", 128);
        app.root = path == null ? Path.of("build", "vt-world-" + pageSize).toAbsolutePath()
                : Path.of(path).toAbsolutePath();
        if (!Files.exists(app.root.resolve(SCENE))) {
            generate(app.root, pageSize);
        }
        System.out.println("World assets " + app.root);
        if (Boolean.getBoolean("generateOnly")) {
            return;
        }
        AppSettings settings = new AppSettings(true);
        settings.setResolution(1600, 900);
        settings.setWindowSize(1600, 900);
        settings.setFullscreen(false);
        settings.setAudioRenderer(null);
        settings.setRenderer(Boolean.getBoolean("vulkan") ? "Vulkan-1.0" : AppSettings.LWJGL_OPENGL43);
        settings.setRgiBypass(true);
        app.setSettings(settings);
        app.setShowSettings(false);
        app.start(true);
        if (Boolean.getBoolean("verify")) {
            while (app.getContext().isCreated()) {
                try {
                    Thread.sleep(100);
                } catch (InterruptedException error) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
            if (!app.passed) {
                throw new IllegalStateException("World verification did not finish");
            }
        }
    }

    private static void writeTexture(Path file, int seed) throws IOException {
        int levels = 1 + Integer.numberOfTrailingZeros(EDGE);
        ByteBuffer data = ByteBuffer.allocate(128 + EDGE * EDGE * 2).order(ByteOrder.LITTLE_ENDIAN);
        data.putInt(0x20534444).putInt(124).putInt(0xa1007);
        data.putInt(EDGE).putInt(EDGE).putInt(EDGE * EDGE).putInt(0).putInt(levels);
        data.position(76);
        data.putInt(32).putInt(4).putInt(0x35545844);
        data.putInt(108, 0x401008);
        data.position(128);
        for (int size = EDGE; size > 0; size >>= 1) {
            for (int y = 0; y < size; y += 4) {
                for (int x = 0; x < size; x += 4) {
                    int checker = ((x * 16 / size) ^ (y * 16 / size)) & 1;
                    int color = (8 + seed % 16) << 11 | (18 + seed % 24 + checker * 10) << 5 | 7 + seed % 10;
                    data.putLong(255L).putShort((short) color).putShort((short) 0).putInt(0);
                }
            }
        }
        Files.write(file, java.util.Arrays.copyOf(data.array(), data.position()));
    }

    private static void generate(Path root, int size) throws IOException {
        Files.createDirectories(root);
        try (var entries = Files.list(root)) {
            if (entries.findAny().isPresent()) {
                throw new IOException("Use an empty world directory");
            }
        }
        // 第一步：生成带完整 mip 的独立 BC3 纹理，项目切页只需在离线阶段执行。
        ProjectPagePacks.apply(root, true, size, Float.parseFloat(System.getProperty("bias", "0")));
        var assets = new DesktopAssetManager(true);
        assets.registerLocator(root.toString(), FileLocator.class);
        Material[] materials = new Material[COUNT];
        Texture[] textures = new Texture[COUNT];
        for (int i = 0; i < COUNT; i++) {
            Path file = root.resolve("tile" + i + ".dds");
            writeTexture(file, i);
            ProjectPagePacks.build(root, file);
            textures[i] = assets.loadTexture(new TextureKey(file.getFileName().toString(), false));
            textures[i].setWrap(Texture.WrapMode.Repeat);
            materials[i] = new Material(assets, "Common/MatDefs/Misc/Unshaded.j3md");
            materials[i].setTexture("ColorMap", textures[i]);
        }
        Node world = new Node("World");
        Box ground = new Box(64, .5f, 64);
        Box tower = new Box(9, 24, 9);
        Sphere crown = new Sphere(6, 8, 6);
        for (int z = 0; z < 32; z++) {
            for (int x = 0; x < 32; x++) {
                int i = z * 32 + x;
                Node cell = new Node("Cell " + i);
                cell.setLocalTranslation((x - 15.5f) * 128, -1, (z - 15.5f) * 128);
                world.attachChild(cell);
                Geometry floor = new Geometry("Ground", ground);
                floor.setMaterial(materials[(x + 13 * z) % COUNT]);
                cell.attachChild(floor);
                Geometry building = new Geometry("Tower", tower);
                building.setLocalTranslation(32, 24, 30);
                building.setMaterial(materials[(i * 13 + 19) % COUNT]);
                cell.attachChild(building);
                Geometry tree = new Geometry("Canopy", crown);
                tree.setLocalTranslation(-35, 7, -35);
                tree.setMaterial(materials[(i * 7 + 3) % COUNT]);
                cell.attachChild(tree);
            }
        }
        // 第二步：七块地形覆盖五种内置材质和 PBR 表面分支。
        for (int i = 0; i < MATERIALS.length; i++) {
            TerrainQuad patch = new TerrainQuad("Terrain " + i, 17, 33, new float[33 * 33]);
            patch.setMaterial(material(assets, textures[i], i));
            patch.setLocalTranslation(i * 42f, 1, 0);
            world.attachChild(patch);
            if (i == 0) {
                VirtualTerrain.set(patch, "Tex1", "Roads", 32, 16, 8192, 45);
            }
        }
        Geometry writer = new Geometry("Roads", new Quad(48, 48));
        writer.rotate(-FastMath.HALF_PI, 0, 0);
        writer.setLocalTranslation(-24, 0, 24);
        Material color = new Material(assets, "Common/MatDefs/Misc/Unshaded.j3md");
        color.setColor("Color", ColorRGBA.Orange);
        writer.setMaterial(color);
        writer.setCullHint(Spatial.CullHint.Always);
        world.attachChild(writer);
        BinaryExporter.getInstance().save(world, root.resolve(SCENE).toFile());
    }

    private static Material material(AssetManager assets, Texture texture, int index) {
        Material value = new Material(assets, "Common/MatDefs/Terrain/" + MATERIALS[index] + ".j3md");
        Texture2D alpha = new Texture2D(new Image(Image.Format.RGBA8, 1, 1,
                BufferUtils.createByteBuffer(new byte[]{-1, 0, 0, -1}), ColorSpace.Linear));
        if (index == 0) {
            value.setTexture("Alpha", alpha);
            for (int i = 1; i <= 3; i++) {
                value.setTexture("Tex" + i, texture);
                value.setFloat("Tex" + i + "Scale", 1f);
            }
        } else if (index == 1) {
            value.setFloat("terrainSize", 32);
            value.setTexture("slopeColorMap", texture);
            for (int i = 1; i <= 4; i++) {
                value.setTexture("region" + i + "ColorMap", texture);
                value.setVector3("region" + i, new Vector3f(i - 2, i - 1, 1));
            }
        } else if (index == 2) {
            value.setTexture("DiffuseMap", texture);
            value.setFloat("DiffuseMap_0_scale", 1f);
        } else {
            value.setTexture("AlphaMap", alpha);
            if (index % 2 == 0) {
                value.setTexture("AlbedoTextureArray", new TerrainTextureArray(List.of(texture)));
                value.setInt("AlbedoMap_0", 0);
            } else {
                value.setTexture("AlbedoMap_0", texture);
            }
            value.setFloat("AlbedoMap_0_scale", 1);
            value.setFloat("Roughness_0", .5f);
            if (index >= 5) {
                value.setBoolean("TerrainSurfaceFeatures", true);
                value.setTexture("TerrainColorMap", texture);
            }
        }
        return value;
    }

    @Override
    public void simpleInitApp() {
        // 第三步：显式挂载后仍然使用标准 loadModel，项目自动挂载时直接取已有状态。
        assetManager.registerLocator(root.toString(), FileLocator.class);
        streaming = stateManager.getState(VirtualTextureAppState.class);
        if (streaming == null) {
            streaming = new VirtualTextureAppState(root).setPoolSide(16).setUploadsPerFrame(8);
            stateManager.attach(streaming);
        }
        rootNode.attachChild(assetManager.loadModel(SCENE));
        rootNode.addLight(new DirectionalLight(new Vector3f(1, -2, 1).normalizeLocal()));
        rootNode.addLight(new AmbientLight(ColorRGBA.White.mult(.3f)));
        flyCam.setMoveSpeed(100);
        cam.setLocation(new Vector3f(0, 15, 20));
        cam.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
    }

    @Override
    public void simpleUpdate(float tpf) {
        if (!Boolean.getBoolean("verify")) {
            return;
        }
        frame++;
        if (frame == 1 || frame == 280) {
            viewPort.setRenderPath(frame == 1 ? RenderPath.Forward : RenderPath.TiledDeferredGPU);
        }
        if (frame < 560) {
            float x = frame % 280 / 40 * 42f;
            cam.setLocation(new Vector3f(x, 12, 14));
            cam.lookAt(new Vector3f(x, 0, 0), Vector3f.UNIT_Y);
        } else {
            float x = frame < 670 ? 0f : ((frame / 17) % 13 - 6) * 256f;
            float angle = frame * .17f;
            cam.setLocation(new Vector3f(x, frame < 670 ? 180 : 35, x * .5f));
            cam.lookAtDirection(new Vector3f(FastMath.cos(angle), -.55f, FastMath.sin(angle)), Vector3f.UNIT_Y);
        }
        if (frame == 560 || frame == 900 || frame == 1100) {
            var vt = streaming.getSession(viewPort);
            System.out.println("Frame " + frame + " " + (vt == null ? "missing" : vt.statistics()));
            if (vt == null || !vt.isActive() || !vt.statistics().contains("failed=0 ")
                    || !vt.statistics().contains("adaptive=1 ") || vt.statistics().contains("gpuCopies=0 ")) {
                throw new IllegalStateException("Missing adaptive terrain or streaming failure");
            }
        }
        // 第四步：在帧边界恢复普通材质，然后重新启用。
        if (frame == 900 || frame == 920) {
            streaming.setEnabled(frame == 920);
        }
        if (frame == 1100) {
            passed = true;
            stop();
        }
    }

    @Override
    public void handleError(String message, Throwable failure) {
        failure.printStackTrace();
        stop();
    }
}
