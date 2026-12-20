package jme3test.texture;

import com.jme3.app.SimpleApplication;
import com.jme3.asset.AssetManager;
import com.jme3.asset.TextureKey;
import com.jme3.asset.plugins.FileLocator;
import com.jme3.environment.baker.IBLGLEnvBakerLight;
import com.jme3.foliage.FoliageMaterials;
import com.jme3.input.KeyInput;
import com.jme3.input.controls.ActionListener;
import com.jme3.input.controls.KeyTrigger;
import com.jme3.light.DirectionalLight;
import com.jme3.material.Material;
import com.jme3.material.RenderState;
import com.jme3.math.Vector3f;
import com.jme3.post.FilterPostProcessor;
import com.jme3.post.filters.FXAAFilter;
import com.jme3.renderer.DepthPrePassMode;
import com.jme3.renderer.RenderPath;
import com.jme3.scene.Geometry;
import com.jme3.scene.shape.Box;
import com.jme3.scene.shape.Quad;
import com.jme3.system.AppSettings;
import com.jme3.texture.Texture;
import com.jme3.texture.Image;
import com.jme3.vt.PagePack;
import com.jme3.vt.AtlasBudget;
import com.jme3.vt.TextureCatalog;
import com.jme3.vt.VirtualTextures;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;

/**
 * Desktop GL 4.3 or Vulkan with SSBOs, asynchronous buffer transfers and BC
 * sampling. Use a power-of-two 2D DDS with supplied mips. V restores the
 * ordinary material or resumes the warmed VT session. B toggles the GPU Scene
 * bindless policy while parked. P toggles the page grid on live VT samples.
 * WASD and mouse navigate. The overlay labels resolved virtual X,Y at the
 * first resident mip. Orange denotes a fallback to a coarser page.
 * Run from an examples runtime classpath:
 * <pre>{@code
 * java -Dverify=true -Ddds=road.dds jme3test.texture.TestVirtualTextures
 * java -Dverify=true -Ddds=road.dds -DpoolSide=2 -DautoGrow=true -DmaxPoolSide=16 -DverifyGrowth=true jme3test.texture.TestVirtualTextures
 * java -Dverify=true -DpageOverlay=true -Ddds=road.dds jme3test.texture.TestVirtualTextures
 * java -Dverify=true -DpageOverlay=true -Dpath=TiledDeferredGPU -Dmodel=PBRLighting -Dfxaa=true -Ddds=road.dds jme3test.texture.TestVirtualTextures
 * java -Dverify=true -Dmodel=FoliagePBRLighting -Dpath=TiledDeferredGPU -Dstack=true -Ddds=leaf.dds jme3test.texture.TestVirtualTextures
 * java -Dverify=true -Ddds=road.dds -Dmodel=Custom jme3test.texture.TestVirtualTextures
 * java -Dverify=true -Ddds=road.dds -DasyncDiscovery=true jme3test.texture.TestVirtualTextures
 * }</pre>
 * The verification run stops after 240 frames and prints residency statistics.
 * Use a 1024x1024 or larger DDS for the fixed-camera overlay pixel check.
 * Add -DverifyCapture=true with the default Unshaded fixture and a nonuniform
 * 4K DDS to compare two six-face environment bakes using frozen residency.
 * Add -DverifyBatches=true with a 4K DDS to partition the finest level
 * across a 16x16 pool, verify coverage and check budget release in 1200 frames.
 * Set -Dcompute=false for CPU feedback, -Dmodel=PBRLighting for PBR.
 * For foliage use a cutout DDS with a visible center. To test all three
 * maps, place normal.dds and orm.dds next to it and set -Dstack=true.
 * <pre>{@code
 * // 第一步：用原有植被材质绑定普通 DDS，保留透明裁切。
 * Material leaves = FoliageMaterials.create(assets, FoliageMaterials.Kind.LEAF);
 * leaves.setTexture("BaseColorMap", assets.loadTexture("leaf.dds"));
 * quad.setMaterial(leaves);
 * // 第二步：离线运行 PagePack.build 生成每张 DDS 的页包。
 * // 第三步：在渲染线程发现资源并挂到主视口，缺少页包时保留常规采样。
 * vt.discover(quad, new TextureCatalog(assetRoot));
 * vt.attach(viewPort);
 * // 第四步：退出预览时在渲染线程调用 vt.close() 恢复原材质。
 * }</pre>
 * Add -Dprofile=true for F6 metrics. With a 4K DDS, use the growth command
 * above to require a resize. This fixture uses 16 pages per side and 64 MiB
 * unless overridden. It passes the same keys as VT/project.properties to
 * VirtualTextures.forProject, including poolSide.DXT5 and uploadsPerFrame.
 * Restart without overrides to restore the fixed pool.
 * Set -DsparseHits=true to reduce resident-page feedback from 1/8 to 1/32.
 * Use -DvtBindless=true to request resident samplers where supported.
 * Add -Dstack=true to include normal.dds and orm.dds from the same directory.
 * -Dvulkan=true selects the Vulkan desktop renderer.
 * With -DasyncDiscovery=true, beginDiscovery collects keys during startup
 * and finishDiscovery polls in simpleUpdate while ordinary materials draw.
 * The default uses synchronous discovery. Both paths release pending work
 * on shutdown and use the same park/resume controls after initialization.
 */
public final class TestVirtualTextures extends SimpleApplication {
    private static final Path DDS = Paths.get(System.getProperty("dds", "road.dds")).toAbsolutePath();
    private Geometry ground;
    private VirtualTextures vt;
    private boolean discovering;
    private boolean parked;
    private boolean showPages = Boolean.getBoolean("pageOverlay");
    private byte[] originalFrame;
    private VirtualTextures.Region capture;
    private final long memoryLimit = (long) Integer.getInteger("budgetMiB", 64) << 20;
    private final AtlasBudget memory = new AtlasBudget(memoryLimit);
    private VirtualTextures.BakeBatch batch;
    private float coverage;
    private int sectors;
    private int frames;

    public static void main(String[] args) throws IOException {
        // 第一步：离线生成页包。重复执行时复用有效文件。
        prepare(DDS);
        TestVirtualTextures app = new TestVirtualTextures();
        if (Boolean.getBoolean("verify")) {
            com.jme3.system.JmeSystem.setErrorMessageHandler(System.err::println);
            app.setPauseOnLostFocus(false);
        }
        AppSettings settings = new AppSettings(true);
        settings.setResolution(1600, 900);
        settings.setWindowSize(1600, 900);
        settings.setFullscreen(false);
        settings.setGpuSceneEnabled(true);
        settings.setAudioRenderer(null);
        settings.setRenderer(Boolean.getBoolean("vulkan") ? "Vulkan-1.0" : AppSettings.LWJGL_OPENGL43);
        app.setSettings(settings);
        app.setShowSettings(false);
        app.start();
    }

    /** Build the test material's input packs outside the timed interval. */
    public static void prepare(Path file) throws IOException {
        PagePack.build(file);
        if (Boolean.getBoolean("stack")) {
            PagePack.build(file.resolveSibling("normal.dds"));
            PagePack.build(file.resolveSibling("orm.dds"));
        }
    }

    /** Create a normal, restorable material, also used by the benchmark. */
    public static Geometry fixture(AssetManager assets, Path file) {
        assets.registerLocator(file.getParent().toString(), FileLocator.class);
        String model = System.getProperty("model", "Unshaded");
        String path = model.equals("Unshaded") ? "Misc/" : "Light/";
        Material material;
        if (model.equals("FoliagePBRLighting")) {
            material = FoliageMaterials.create(assets, FoliageMaterials.Kind.LEAF);
        } else {
            material = new Material(assets, model.equals("Custom")
                    ? "MatDefs/VirtualTexture/Custom.j3md" : "Common/MatDefs/" + path + model + ".j3md");
        }
        Texture texture = assets.loadTexture(new TextureKey(file.getFileName().toString(), false));
        texture.setWrap(Texture.WrapMode.Repeat);
        String slot = model.equals("Unshaded") ? "ColorMap" : model.equals("Lighting") ? "DiffuseMap" : "BaseColorMap";
        material.setTexture(model.equals("Custom") ? "SurfaceTex" : slot, texture);
        Geometry quad = new Geometry("Streaming surface", new Quad(32, 32));
        quad.setMaterial(material);
        if (Boolean.getBoolean("stack")) {
            Texture normal = assets.loadTexture(new TextureKey("normal.dds", false));
            Texture packed = assets.loadTexture(new TextureKey("orm.dds", false));
            normal.setWrap(Texture.WrapMode.Repeat);
            packed.setWrap(Texture.WrapMode.Repeat);
            material.setTexture("NormalMap", normal);
            material.setTexture("MetallicRoughnessMap", packed);
            com.jme3.util.mikktspace.MikktspaceTangentGenerator.generate(quad);
        }
        quad.setLocalTranslation(-16, -16, 0);
        quad.addLight(new DirectionalLight(new Vector3f(0, 0, -1)));
        return quad;
    }

    @Override
    public void simpleInitApp() {
        if (Boolean.getBoolean("profile")) {
            // 第一步：按 F6 查看每个视口的物理池使用率和流送指标。
            stateManager.attach(new com.jme3.app.DetailedProfilerState());
        }
        if (Boolean.getBoolean("verify")) {
            System.out.println("VT_WINDOW " + getContext().getClass().getSimpleName()
                    + " " + getContext().getType() + " " + cam.getWidth() + "x" + cam.getHeight());
        }
        // 第二步：先创建普通材质。VT 只管理本视口的预览副本。
        ground = fixture(assetManager, DDS);
        if (showPages) {
            // 斜视纹理，确认网格随表面透视变化，远处仍可回退到粗页。
            ground.rotate(-0.75f, 0, 0);
            ground.setLocalTranslation(ground.getLocalRotation().mult(new Vector3f(-16, -16, 0)));
        }
        if (System.getProperty("path") != null) {
            viewPort.setRenderPath(RenderPath.valueOf(System.getProperty("path")));
        }
        if (Boolean.getBoolean("fxaa")) {
            // 先挂载滤镜，确认 VT 网格仍在后处理之前合成。
            FilterPostProcessor filters = new FilterPostProcessor(assetManager);
            filters.addFilter(new FXAAFilter());
            viewPort.addProcessor(filters);
        }
        rootNode.attachChild(ground);
        cam.setLocation(new Vector3f(0, 0, showPages ? 18 : 6));
        cam.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
        flyCam.setMoveSpeed(10);
        if (Boolean.getBoolean("verify")) {
            flyCam.setEnabled(false);
        }
        toggle();
        inputManager.addMapping("VT pages", new KeyTrigger(KeyInput.KEY_P));
        inputManager.addListener((ActionListener) (name, pressed, tpf) -> {
            if (pressed) {
                // 第一步：按 P 查看场景颜色上的虚拟页坐标，再按一次关闭。
                showPages = !showPages;
                vt.setPageOverlayEnabled(showPages);
            }
        }, "VT pages");
        inputManager.addMapping("VT", new KeyTrigger(KeyInput.KEY_V));
        inputManager.addMapping("OrdinaryBindings", new KeyTrigger(KeyInput.KEY_B));
        inputManager.addListener((ActionListener) (name, pressed, tpf) -> {
            if (pressed && parked) {
                renderManager.setGpuSceneBindlessEnabled(!renderManager.isGpuSceneBindlessEnabled());
            }
        }, "OrdinaryBindings");
        inputManager.addListener((ActionListener) (name, pressed, tpf) -> {
            if (pressed && vt != null && vt.isInitialized()) {
                toggle();
            }
        }, "VT");
    }

    private void toggle() {
        if (vt == null) {
            // 第三步：复用项目配置解析器，命令行可覆盖各格式的初始边长、预算与扩容上限。
            var settings = new java.util.Properties(System.getProperties());
            settings.setProperty("poolSide", System.getProperty("poolSide", "16"));
            settings.setProperty("budgetMiB", Long.toString(memoryLimit >> 20));
            vt = VirtualTextures.forProject(assetManager, settings);
            vt.shareBudget(memory);
            vt.setPageOverlayEnabled(showPages);
            vt.useBindless(Boolean.getBoolean("vtBindless"));
            if ("Custom".equals(System.getProperty("model"))) {
                // 自定义纹理槽使用自己的 Vector4 名称，着色器显式选择采样路径。
                vt.registerSlot("SurfaceTex", "PageInfo");
            }
            vt.warmFallback(8);
            try {
                TextureCatalog catalog = new TextureCatalog(DDS.getParent());
                if (Boolean.getBoolean("asyncDiscovery")) {
                    // 第四步：后台校验页包，准备期间继续绘制普通材质。
                    vt.beginDiscovery(ground, catalog);
                    discovering = true;
                    return;
                }
                vt.discover(ground, catalog);
            } catch (IOException e) {
                vt.close();
                throw new IllegalStateException(e);
            }
            vt.attach(viewPort);
        } else if (parked) {
            vt.resume();
            parked = false;
        } else {
            // 第五步：在帧边界临时恢复原材质，保留已经上传的页。
            vt.park();
            parked = true;
        }
    }

    @Override
    public void simpleUpdate(float tpf) {
        if (discovering) {
            // 第五步：每帧只轮询一次，在渲染线程完成绑定。
            if (!vt.finishDiscovery()) {
                return;
            }
            discovering = false;
            vt.attach(viewPort);
        }
        if (!Boolean.getBoolean("verify")) {
            return;
        }
        frames++;
        if (Boolean.getBoolean("pageOverlay")) {
            // 第二步：固定机位先取普通帧，再验证显示和恢复，读回仅用于验收。
            if (frames == 90 || frames == 180) {
                vt.setPageOverlayEnabled(false);
            } else if (frames == 130) {
                vt.setPageOverlayEnabled(true);
            }
        }
        if (Boolean.getBoolean("verifyCapture")) {
            if (frames == 60) {
                // 预取六面共用的纹理范围。在后续帧检查驻留，不等待磁盘。
                capture = vt.prefetch(ground, 3, 0, 0, 1, 1);
            }
            if (capture != null && capture.isReady()) {
                try (VirtualTextures.Region lock = capture) {
                    lock.capture(this::verifyBakes);
                }
                capture = null;
            }
        }
        boolean batches = Boolean.getBoolean("verifyBatches");
        if (batches && frames == 100) {
            // 第一步：整张 4K 纹理无法同时锁定，按物理页池余量自动划分。
            batch = vt.bakeRegions(ground, 0, (u0, v0, u1, v1) -> {
                coverage += (u1 - u0) * (v1 - v0);
                sectors++;
            });
        }
        // 第二步：每帧只推进一个区域，等待期间继续正常绘制。
        if (batch != null && batch.advance()) {
            batch.close();
            batch = null;
            System.out.println("VT_BATCHES sectors=" + sectors + " coverage=" + coverage);
        }
        if (frames == (batches ? 1200 : 240)) {
            System.out.println(vt.statistics());
            boolean valid = capture == null && vt.isActive() && vt.uploadedPages() > 0 && vt.failedPages() == 0;
            if (Boolean.getBoolean("verifyGrowth")) {
                valid &= vt.poolGrowthCount() > 0;
            }
            if ("Custom".equals(System.getProperty("model"))) {
                valid &= ground.getMaterial().getParam("PageInfo") != null && vt.uploadedPages() > 1;
            }
            checkDepth(DepthPrePassMode.OpaqueAndMasked);
            viewPort.setDepthPrePassMode(DepthPrePassMode.Disabled);
            checkDepth(DepthPrePassMode.Disabled);
            vt.park();
            viewPort.setDepthPrePassMode(null);
            checkDepth(DepthPrePassMode.Disabled);
            vt.resume();
            checkDepth(DepthPrePassMode.OpaqueAndMasked);
            vt.close();
            checkDepth(DepthPrePassMode.Disabled);
            stop();
            if (memory.remaining() != memoryLimit || batches && (batch != null || sectors < 2 || coverage != 1f)) {
                throw new AssertionError("Incomplete partitioned capture or leaked atlas reservation");
            }
            if (!valid) {
                throw new IllegalStateException("No VT pages loaded");
            }
        }
    }

    @Override
    public void simpleRender(com.jme3.renderer.RenderManager manager) {
        if (!Boolean.getBoolean("pageOverlay") || !Boolean.getBoolean("verify")
                || frames != 120 && frames != 160 && frames != 220) {
            return;
        }
        int width = cam.getWidth();
        int height = cam.getHeight();
        ByteBuffer pixels = com.jme3.util.BufferUtils.createByteBuffer(width * height * 4);
        manager.getRenderer().readFrameBufferWithFormat(null, pixels, Image.Format.RGBA8);
        int changed = 0;
        int grid = 0;
        int labels = 0;
        if (frames == 120) {
            originalFrame = new byte[pixels.capacity()];
            pixels.clear();
            pixels.get(originalFrame);
            return;
        }
        // Exclude the FPS and statistics widgets along the edges of the window.
        for (int y = height / 5; y < 4 * height / 5; y++) {
            for (int x = width / 4; x < 3 * width / 4; x++) {
                int i = 4 * (y * width + x);
                if (pixels.get(i) == originalFrame[i] && pixels.get(i + 1) == originalFrame[i + 1]
                        && pixels.get(i + 2) == originalFrame[i + 2]) {
                    continue;
                }
                changed++;
                int red = pixels.get(i) & 255;
                int green = pixels.get(i + 1) & 255;
                int blue = pixels.get(i + 2) & 255;
                if (red > 170 && green > 200 && blue < 115) {
                    grid++;
                } else if (red > 200 && green < 130 || green > 170 && red < 130) {
                    labels++;
                }
            }
        }
        System.out.println("VT_OVERLAY frame=" + frames + " changed=" + changed + " grid=" + grid + " labels=" + labels);
        if (frames == 160 && (grid < 100 || labels < 16) || frames == 220 && changed != 0) {
            throw new AssertionError("Page grid, labels or restoration failed");
        }
    }

    private void checkDepth(DepthPrePassMode expected) {
        if (viewPort.getDepthPrePassMode() != expected) {
            throw new AssertionError("Expected depth policy " + expected);
        }
    }

    private void verifyBakes() {
        // 两次实际捕获都使用同一份锁定页表。仅验收时读取六面像素。
        var chamber = new Geometry("Capture chamber", new Box(2, 2, 2));
        chamber.setMaterial(ground.getMaterial().clone());
        chamber.getMaterial().getAdditionalRenderState().setFaceCullMode(RenderState.FaceCullMode.Off);
        long uploads = vt.uploadedPages();
        int[] first = bakeFaces(chamber);
        int[] second = bakeFaces(chamber);
        if (!Arrays.equals(first, second) || uploads != vt.uploadedPages()) {
            throw new AssertionError("Residency or cube face data changed between bakes");
        }
        System.out.println("VT_CAPTURE_PASS " + Arrays.toString(first));
    }

    private int[] bakeFaces(Geometry chamber) {
        var baker = new IBLGLEnvBakerLight(renderManager, assetManager,
                Image.Format.RGBA16F, Image.Format.Depth, 128, 128);
        baker.setTexturePulling(true);
        try {
            baker.bakeEnvironment(chamber, Vector3f.ZERO, .1f, 20f, null);
            int[] checksums = new int[6];
            for (int face = 0; face < checksums.length; face++) {
                ByteBuffer data = baker.getEnvMap().getImage().getData(face).duplicate();
                if (data.remaining() != 128 * 128 * 8) {
                    throw new AssertionError("Incomplete face " + face);
                }
                int offset = 8;
                while (offset < data.limit() && data.getLong(offset) == data.getLong(0)) {
                    offset += 8;
                }
                if (offset >= data.limit()) {
                    throw new AssertionError("Empty or uniform face " + face);
                }
                checksums[face] = data.hashCode();
            }
            return checksums;
        } finally {
            baker.clean();
            baker.getEnvMap().getImage().dispose();
        }
    }

    @Override
    public void destroy() {
        // 第六步：释放常驻资源，包括临时关闭期间保留的页池。
        if (batch != null) {
            batch.close();
        }
        if (vt != null) {
            vt.close();
        }
        super.destroy();
    }
}
