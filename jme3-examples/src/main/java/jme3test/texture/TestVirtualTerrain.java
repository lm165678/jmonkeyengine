package jme3test.texture;

import com.jme3.app.SimpleApplication;
import com.jme3.material.Material;
import com.jme3.math.ColorRGBA;
import com.jme3.math.FastMath;
import com.jme3.math.Vector3f;
import com.jme3.renderer.RenderPath;
import com.jme3.scene.Geometry;
import com.jme3.scene.Node;
import com.jme3.scene.shape.Quad;
import com.jme3.system.AppSettings;
import com.jme3.terrain.geomipmap.TerrainQuad;
import com.jme3.texture.Image;
import com.jme3.texture.Texture2D;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import com.jme3.vt.PagePack;
import com.jme3.vt.RuntimePages;
import com.jme3.vt.VirtualTextures;
import java.io.IOException;
import java.nio.file.Paths;

/**
 * Live terrain color pages. Requires desktop GL 4.3 or Vulkan with compute,
 * SSBO, BC1 and asynchronous buffer copies. Fly with WASD and the mouse.
 * A color patch changes after 120 frames and is locally invalidated.
 * <pre>{@code
 * java -Dverify=true jme3test.texture.TestVirtualTerrain
 * java -Dverify=true -Dvulkan=true -Dcoarse=terrain.dds jme3test.texture.TestVirtualTerrain
 * java -Dverify=true -Dresize=true jme3test.texture.TestVirtualTerrain
 * java -Dverify=true -Dcoarse=terrain.dds -Deditable=true jme3test.texture.TestVirtualTerrain
 * }</pre>
 * The optional matching linear BC1 DDS supplies mip 2 and coarser. Only
 * the finer levels react to edits by default. Editable mode also redraws
 * overlapping coarse regions for this session. No DDS selects live pages.
 * Resize mode needs a live source and cycles through 16K, 32K and 64K.
 * The adaptive quadtree follows the camera within a 61-page priority budget.
 */
public final class TestVirtualTerrain extends SimpleApplication {
    private int frame;
    private VirtualTextures vt;
    private RuntimePages pages;
    private Material patch;

    @Override
    public void handleError(String message, Throwable failure) {
        if (Boolean.getBoolean("verify")) {
            failure.printStackTrace();
            stop();
        } else {
            super.handleError(message, failure);
        }
    }

    public static void main(String[] args) throws IOException {
        if (System.getProperty("coarse") != null) {
            PagePack.build(Paths.get(System.getProperty("coarse")));
        }
        AppSettings settings = new AppSettings(true);
        settings.setResolution(1600, 900);
        settings.setWindowSize(1600, 900);
        settings.setFullscreen(false);
        settings.setAudioRenderer(null);
        settings.setRenderer(Boolean.getBoolean("vulkan") ? "Vulkan-1.0" : AppSettings.LWJGL_OPENGL43);
        settings.setRgiBypass(true);
        TestVirtualTerrain app = new TestVirtualTerrain();
        app.setSettings(settings);
        app.setShowSettings(false);
        app.start();
    }

    private Geometry surface(float size, float y, ColorRGBA color) {
        Geometry geometry = new Geometry("Page source", new Quad(size, size));
        geometry.rotate(-FastMath.HALF_PI, 0, 0);
        geometry.setLocalTranslation(-size / 2, y, size / 2);
        Material material = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
        material.setColor("Color", color);
        geometry.setMaterial(material);
        return geometry;
    }

    @Override
    public void simpleInitApp() {
        // 第一步：单独维护绘制到虚拟页的场景，避免地形自采样。
        Node source = new Node();
        source.attachChild(surface(160, 0, new ColorRGBA(.14f, .29f, .1f, 1)));
        Geometry square = surface(24, 1, ColorRGBA.Orange);
        patch = square.getMaterial();
        source.attachChild(square);
        source.updateGeometricState();

        // 第二步：建立普通地形材质和关闭流送时仍然有效的颜色纹理。
        TerrainQuad terrain = new TerrainQuad("Terrain", 33, 129, new float[129 * 129]);
        Material terrainMaterial = new Material(assetManager, "Common/MatDefs/Terrain/Terrain.j3md");
        Texture2D red = new Texture2D(new Image(Image.Format.RGBA8, 1, 1,
                BufferUtils.createByteBuffer(new byte[]{-1, 0, 0, -1}), ColorSpace.Linear));
        terrainMaterial.setTexture("Alpha", red);
        for (int i = 1; i <= 3; i++) {
            terrainMaterial.setTexture("Tex" + i, red);
            terrainMaterial.setFloat("Tex" + i + "Scale", 1f);
        }
        terrain.setMaterial(terrainMaterial);
        rootNode.attachChild(terrain);
        cam.setLocation(new Vector3f(0, 45, 50));
        cam.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
        flyCam.setMoveSpeed(25);
        viewPort.setRenderPath(RenderPath.Forward);

        // 第三步：可选磁盘粗页与实时细页共用一张自适应页表。
        String coarse = System.getProperty("coarse");
        try {
            if (coarse == null) {
                pages = RuntimePages.terrain(Boolean.getBoolean("resize") ? 65536 : 16384, source, 128, 32);
            } else {
                var pack = PagePack.open(Paths.get(coarse));
                var painter = RuntimePages.topDown(source, 128, 32);
                pages = Boolean.getBoolean("editable") ? RuntimePages.editable(pack, 2, painter)
                        : new RuntimePages(pack, 2, painter);
            }
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        vt = new VirtualTextures(assetManager, 16, 8, true);
        vt.bindTerrain(terrain, "Tex1", pages, ColorSpace.Linear);
        vt.trackTerrain(pages, 128f, 61);
        if (Boolean.getBoolean("resize")) {
            vt.setTerrainResolution(pages, 16384);
        }
        vt.attach(viewPort);
    }

    @Override
    public void simpleUpdate(float tpf) {
        frame++;
        if (Boolean.getBoolean("resize") && (frame == 40 || frame == 80 || frame == 200)) {
            // 远景压低有效分辨率，近景复用相同的稀疏目录并开放更细的层级。
            int size = frame == 40 ? 32768 : frame == 80 ? 65536 : 16384;
            vt.setTerrainResolution(pages, size);
            System.out.println("Terrain resolution " + size + " " + vt.statistics());
        }
        if (Boolean.getBoolean("verify") && (frame == 80 || frame == 200)) {
            cam.setLocation(frame == 80 ? new Vector3f(-24, 4, 12) : new Vector3f(24, 45, -50));
            cam.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
        }
        if (frame == 120) {
            // 第四步：只刷新变化区域。位于边界的相邻页也会重绘。
            patch.setColor("Color", ColorRGBA.Cyan);
            vt.invalidate(pages, .4f, .4f, .6f, .6f);
        }
        if (frame == 360 && Boolean.getBoolean("verify")) {
            System.out.println(vt.statistics());
            boolean valid = vt.isActive() && vt.uploadedPages() > 1 && vt.failedPages() == 0;
            viewPort.removeProcessor(vt);
            stop();
            if (!valid) {
                throw new IllegalStateException("No terrain page feedback");
            }
        }
    }
}
