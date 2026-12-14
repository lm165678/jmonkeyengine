package com.jme3.vt;

import com.jme3.asset.DesktopAssetManager;
import com.jme3.asset.TextureKey;
import com.jme3.export.binary.BinaryExporter;
import com.jme3.material.Material;
import com.jme3.material.TechniqueDef;
import com.jme3.renderer.Camera;
import com.jme3.renderer.Caps;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.ViewPort;
import com.jme3.renderer.queue.RenderQueue;
import com.jme3.scene.Geometry;
import com.jme3.scene.Node;
import com.jme3.scene.shape.Quad;
import com.jme3.system.NullRenderer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture2D;
import com.jme3.texture.Texture;
import com.jme3.texture.image.ColorSpace;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class StreamedModelTest {
    @TempDir
    Path root;

    @Test
    void customSlotsAreSessionLocalAndSeparateAtlasPreservesTheOriginal() throws Exception {
        var assets = new DesktopAssetManager(true);
        var material = new Material(assets, "Common/MatDefs/Misc/Unshaded.j3md");
        var definition = material.getMaterialDef();
        definition.addMaterialParamTexture(com.jme3.shader.VarType.Texture2D, "LeafTex", ColorSpace.sRGB, null);
        definition.addMaterialParamTexture(com.jme3.shader.VarType.Texture2D, "LeafPages", ColorSpace.sRGB, null);
        definition.addMaterialParam(com.jme3.shader.VarType.Vector4, "PageInfo", null);
        var texture = new Texture2D(1, 1, Image.Format.RGBA8);
        texture.getImage().setColorSpace(ColorSpace.sRGB);
        texture.setKey(new TextureKey("leaf.dds", false));
        material.setTexture("LeafTex", texture);
        var leaf = new Geometry("Leaf", new Quad(1, 1));
        leaf.setMaterial(material);
        writeDds(root.resolve("leaf.dds"));
        assertTrue(PagePack.build(root.resolve("leaf.dds")));
        for (int mode = 0; mode < 3; mode++) {
            try (var vt = new VirtualTextures(assets, 4, 2, true)) {
                assertThrows(IllegalArgumentException.class, () -> vt.registerSlot("LeafTex", VtParams.STACK));
                assertThrows(IllegalArgumentException.class, () -> vt.registerSlot("ColorMap", "PageInfo"));
                if (mode == 0) {
                    vt.registerSlot("LeafTex", "PageInfo");
                } else if (mode == 1) {
                    vt.registerSlot("LeafTex", "PageInfo", "LeafPages");
                }
                vt.discover(leaf, new TextureCatalog(root));
                assertEquals(mode == 0, vt.replaces(leaf, "LeafTex"));
                assertTrue(vt.statistics().contains(mode == 2 ? "assets=0 " : "assets=1 "));
                assertSame(texture, material.getParamValue("LeafTex"));
            }
        }
    }

    @Test
    void originalDefinitionsOwnVirtualSamplingAndCustomPathsAreAllowed() throws Exception {
        var assets = new DesktopAssetManager(true);
        for (String path : Set.of("Light/PBRLighting", "Light/Lighting", "Misc/Unshaded")) {
            var material = new Material(assets, "Common/MatDefs/" + path + ".j3md");
            assertNull(material.getParam(VtParams.TABLE));
            var definition = material.getMaterialDef();
            for (String pass : Set.of(TechniqueDef.DEFAULT_TECHNIQUE_NAME, TechniqueDef.G_BUFFER)) {
                for (var technique : definition.getTechniqueDefs(pass)) {
                    assertEquals("VT_ENABLED", technique.getShaderParamDefine(VtParams.TABLE));
                }
            }
            for (var technique : definition.getTechniqueDefs(TechniqueDef.SCENE_DEPTH)) {
                assertNull(technique.getShaderParamDefine(VtParams.TABLE));
            }
        }
        // A project may place a compatible material at any asset key.
        try (var source = getClass().getResourceAsStream("/Common/MatDefs/Misc/Unshaded.j3md")) {
            Files.copy(source, root.resolve("ProjectSurface.j3md"));
        }
        assets.registerLocator(root.toString(), com.jme3.asset.plugins.FileLocator.class);
        var material = new Material(assets, "ProjectSurface.j3md");
        var texture = new Texture2D(1, 1, Image.Format.RGBA8);
        texture.getImage().setColorSpace(ColorSpace.sRGB);
        texture.setKey(new TextureKey("custom.dds", false));
        material.setTexture("ColorMap", texture);
        var quad = new Geometry("Custom", new Quad(1, 1));
        quad.setMaterial(material);
        writeDds(root.resolve("custom.dds"));
        assertTrue(PagePack.build(root.resolve("custom.dds")));
        try (var vt = new VirtualTextures(assets, 4, 2, true)) {
            vt.discover(quad, new TextureCatalog(root));
            assertTrue(vt.statistics().contains("assets=1 "));
            assertSame(material, quad.getMaterial());
            assertNull(material.getParam(VtParams.TABLE));
        }
    }

    @Test
    void sharedMaterialKeepsOriginalAlphaInEitherOrder() throws Exception {
        Path dds = root.resolve("glass.dds");
        writeDds(dds);
        assertTrue(PagePack.build(dds));
        var assets = new DesktopAssetManager(true);
        var material = new Material(assets, "Common/MatDefs/Misc/Unshaded.j3md");
        var texture = new Texture2D(1, 1, Image.Format.RGBA8);
        texture.getImage().setColorSpace(ColorSpace.sRGB);
        texture.setKey(new TextureKey("glass.dds", false));
        material.setTexture("ColorMap", texture);
        for (var bucket : new RenderQueue.Bucket[]{RenderQueue.Bucket.Transparent, RenderQueue.Bucket.Translucent}) {
            for (boolean alphaFirst : new boolean[]{true, false}) {
                var scene = new Node();
                var glass = new Geometry("Glass", new Quad(1, 1));
                var wall = new Geometry("Wall", new Quad(1, 1));
                glass.setQueueBucket(bucket);
                glass.setMaterial(material);
                wall.setMaterial(material);
                scene.attachChild(alphaFirst ? glass : wall);
                scene.attachChild(alphaFirst ? wall : glass);
                try (var vt = new VirtualTextures(assets, 4, 2, true)) {
                    vt.discover(scene, new TextureCatalog(root));
                    assertTrue(vt.statistics().contains("assets=1 "));
                    assertFalse(vt.replaces(glass, "ColorMap"));
                    assertFalse(vt.replaces(wall, "ColorMap"));
                    assertSame(texture, material.getParamValue("ColorMap"));
                }
            }
        }
    }

    private static void writeDds(Path dds) throws Exception {
        // 256x256 BC3 with two levels.
        ByteBuffer data = ByteBuffer.allocate(128 + 65536 + 16384).order(ByteOrder.LITTLE_ENDIAN);
        data.putInt(0x20534444).putInt(124).putInt(0xa1007);
        data.putInt(256).putInt(256).putInt(65536).putInt(0).putInt(2);
        data.position(76);
        data.putInt(32).putInt(4).putInt(0x35545844);
        data.putInt(108, 0x401008);
        Files.write(dds, data.array());
    }

    @Test
    void logicalAndPhysicalKeysShareOnePackAndRestoreOrdinaryDds() throws Exception {
        Path directory = Files.createDirectories(root.resolve("Textures/dds"));
        Path dds = directory.resolve("brick.png.dds");
        writeDds(dds);
        // The source is unreadable, so ordinary restoration must select the DDS.
        Path source = Files.createFile(root.resolve("Textures/brick.png"));
        String logical = "Textures/brick.png";
        String physical = "Textures/dds/brick.png.dds";
        Files.writeString(root.resolve(".jme-textures.properties"), "version=1\ns.source=" + logical
                + "\ns.key=" + logical + "\ns.output=" + physical
                + "\ns.profile=jsquish:BC3:mips-full:cpu:v1\ns.sourceHash=" + hash(source)
                + "\ns.outputHash=" + hash(dds) + "\n");
        assertTrue(PagePack.build(dds));
        var assets = new DesktopAssetManager(true);
        var scene = new Node();
        for (String key : new String[]{logical, physical}) {
            var quad = new Geometry(key, new Quad(1, 1));
            var material = new Material(assets, "Common/MatDefs/Misc/Unshaded.j3md");
            var texture = new Texture2D(1, 1, Image.Format.RGBA8);
            texture.getImage().setColorSpace(ColorSpace.sRGB);
            texture.setKey(new TextureKey(key, false));
            texture.setMinFilter(Texture.MinFilter.Trilinear);
            material.setTexture("ColorMap", texture);
            quad.setMaterial(material);
            scene.attachChild(quad);
        }
        BinaryExporter.getInstance().save(scene, root.resolve("model.j3o").toFile());
        Set<Caps> caps = Set.of(Caps.ShaderStorageBufferObject, Caps.GLSL430, Caps.TextureCompressionS3TC);
        try (StreamedModel model = StreamedModel.load(root, "model.j3o", caps, 4, 2, false)) {
            assertEquals(2, model.deferredTextures());
            assertTrue(model.statistics().contains("assets=1 "));
            verify((Node) model.scene(), 128);
            var view = new ViewPort("Lifecycle", new Camera(4, 4));
            model.attach(view);
            // Exercise the session lifecycle without issuing GPU commands.
            view.getProcessors().get(0).initialize(new RenderManager(new NullRenderer()), view);
            Runnable restore = model.prepareOrdinary(Runnable::run).join();
            verify((Node) model.scene(), 128);
            restore.run();
            assertTrue(view.getProcessors().isEmpty());
            assertEquals(0, model.deferredTextures());
            verify((Node) model.scene(), 256);
            model.resume();
            restore.run();
            assertEquals(1, view.getProcessors().size());
        }
    }

    private static String hash(Path path) throws Exception {
        StringBuilder text = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path))) {
            text.append(String.format("%02x", b & 255));
        }
        return text.toString();
    }

    private static void verify(Node scene, int width) {
        for (var child : scene.getChildren()) {
            Texture texture = ((Geometry) child).getMaterial().getParamValue("ColorMap");
            assertEquals(child.getName(), texture.getKey().getName());
            assertEquals(width, texture.getImage().getWidth());
            assertEquals(Image.Format.DXT5, texture.getImage().getFormat());
            if (width == 256) {
                assertEquals(Texture.MinFilter.Trilinear, texture.getMinFilter());
            }
        }
    }
}
