package com.jme3.scene;

import com.jme3.asset.DesktopAssetManager;
import com.jme3.asset.ModelKey;
import com.jme3.asset.plugins.FileLocator;
import com.jme3.environment.gi.ProbeLightmapControl;
import com.jme3.export.binary.BinaryExporter;
import com.jme3.export.binary.BinaryImporter;
import com.jme3.material.Material;
import com.jme3.math.ColorRGBA;
import com.jme3.scene.shape.Quad;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
import static org.junit.Assert.*;

/** Scene-local Lightmap and UV persistence without changing the shared asset. */
public class AssetLinkLightmapTest {
    @Test
    public void independentScenesCloneClearAndSourceUpdate() throws Exception {
        Path folder = Files.createTempDirectory("linked-lightmap-test");
        DesktopAssetManager assets = new DesktopAssetManager(true);
        assets.registerLocator(folder.toString(), FileLocator.class);
        Node model = new Node("model");
        Geometry original = new Geometry("receiver", new Quad(1, 1));
        original.setMaterial(new Material(assets, "Common/MatDefs/Light/PBRLighting.j3md"));
        model.attachChild(original);
        save(model, folder.resolve("model.j3o"));
        byte[] source = Files.readAllBytes(folder.resolve("model.j3o"));

        Node a = scene(assets, "model.j3o", "GI/a.j3o", .25f);
        Node b = scene(assets, "model.j3o", "GI/b.j3o", .75f);
        save(a, folder.resolve("a.j3o"));
        save(b, folder.resolve("b.j3o"));
        assertArrayEquals(source, Files.readAllBytes(folder.resolve("model.j3o")));
        Node loadedA = load(assets, folder.resolve("a.j3o"));
        Node loadedB = load(assets, folder.resolve("b.j3o"));
        verify(loadedA, "GI/a.j3o", .25f);
        verify(loadedB, "GI/b.j3o", .75f);
        assertNotSame(receiver(loadedA), receiver(loadedB));
        assertNull(((Node) assets.loadModel("model.j3o")).getChild("receiver")
                .getControl(ProbeLightmapControl.class));

        Node clone = loadedA.clone(true);
        receiver(clone).removeControl(ProbeLightmapControl.class);
        receiver(clone).addControl(new ProbeLightmapControl("GI/clone.j3o",
                receiver(clone).getWorldTransform(), 100));
        save(clone, folder.resolve("clone.j3o"));
        verify(load(assets, folder.resolve("clone.j3o")), "GI/clone.j3o", .25f);
        verify(loadedA, "GI/a.j3o", .25f);
        ((AssetLinkNode) clone.getChild(0)).attachLinkedChildren(assets);
        verify(loadedA, "GI/a.j3o", .25f);
        assertNotSame(receiver(loadedA), receiver(clone));

        receiver(loadedA).removeControl(ProbeLightmapControl.class);
        save(loadedA, folder.resolve("cleared.j3o"));
        Node cleared = load(assets, folder.resolve("cleared.j3o"));
        assertNull(receiver(cleared).getControl(ProbeLightmapControl.class));
        assertEquals(.25f, receiver(cleared).getMesh().getFloatBuffer(VertexBuffer.Type.TexCoord2).get(0), 0f);

        // Linked material changes still come from the shared source.
        original.getMaterial().setColor("BaseColor", ColorRGBA.Red);
        save(model, folder.resolve("model.j3o"));
        assets.clearCache();
        Node materialUpdate = load(assets, folder.resolve("a.j3o"));
        verify(materialUpdate, "GI/a.j3o", .25f);
        assertEquals(ColorRGBA.Red, receiver(materialUpdate).getMaterial().getParamValue("BaseColor"));

        // Changed source topology/positions invalidate the previous bake.
        original.setMesh(new Quad(2, 1));
        save(model, folder.resolve("model.j3o"));
        assets.clearCache();
        Node changed = load(assets, folder.resolve("a.j3o"));
        assertNull(receiver(changed).getControl(ProbeLightmapControl.class));
        assertNull(receiver(changed).getMesh().getBuffer(VertexBuffer.Type.TexCoord2));
        original.setMesh(new Quad(1, 1));
        original.getMesh().addMorphTarget(new com.jme3.scene.mesh.MorphTarget("new-morph"));
        save(model, folder.resolve("model.j3o"));
        assets.clearCache();
        Node deformed = load(assets, folder.resolve("a.j3o"));
        assertTrue(receiver(deformed).getMesh().hasMorphTargets());
        assertNull(receiver(deformed).getControl(ProbeLightmapControl.class));
        System.out.println("ASSET_LINK_LIGHTMAP_INDEPENDENT_CLONE_CLEAR_UPDATE_PASS");
    }

    @Test
    public void nestedLinksAndCasterIdentitySurviveReload() throws Exception {
        Path folder = Files.createTempDirectory("nested-lightmap-test");
        DesktopAssetManager assets = new DesktopAssetManager(true);
        assets.registerLocator(folder.toString(), FileLocator.class);
        Node model = new Node("model");
        Geometry original = new Geometry("receiver", new Quad(1, 1));
        original.setMaterial(new Material(assets, "Common/MatDefs/Light/PBRLighting.j3md"));
        model.attachChild(original);
        save(model, folder.resolve("model.j3o"));
        Node outer = new Node("outer");
        AssetLinkNode inner = new AssetLinkNode("inner", new ModelKey("model.j3o"));
        inner.attachLinkedChildren(assets);
        outer.attachChild(inner);
        save(outer, folder.resolve("outer.j3o"));
        Node scene = scene(assets, "outer.j3o", "GI/nested.j3o", .5f);
        // BakedDirectionalShadow similarly serializes references to its casters.
        scene.setUserData("casterReference", receiver(scene));
        save(scene, folder.resolve("nested.j3o"));
        Node loaded = load(assets, folder.resolve("nested.j3o"));
        verify(loaded, "GI/nested.j3o", .5f);
        assertSame(receiver(loaded), loaded.getUserData("casterReference"));
        save(loaded, folder.resolve("nested-again.j3o"));
        verify(load(assets, folder.resolve("nested-again.j3o")), "GI/nested.j3o", .5f);
        System.out.println("ASSET_LINK_LIGHTMAP_NESTED_CASTER_IDENTITY_PASS");
    }

    @Test
    public void twoInstancesInOneSceneKeepDifferentBakes() throws Exception {
        Path folder = Files.createTempDirectory("two-linked-instances");
        DesktopAssetManager assets = new DesktopAssetManager(true);
        assets.registerLocator(folder.toString(), FileLocator.class);
        Node source = new Node("model");
        Geometry original = new Geometry("receiver", new Quad(1, 1));
        original.setMaterial(new Material(assets, "Common/MatDefs/Light/PBRLighting.j3md"));
        source.attachChild(original);
        save(source, folder.resolve("model.j3o"));
        Node first = scene(assets, "model.j3o", "GI/first.j3o", .2f);
        Node second = scene(assets, "model.j3o", "GI/second.j3o", .8f);
        first.attachChild(second.getChild(0));
        save(first, folder.resolve("both.j3o"));
        Node loaded = load(assets, folder.resolve("both.j3o"));
        Geometry a = receiver((Node) loaded.getChild(0));
        Geometry b = receiver((Node) loaded.getChild(1));
        assertNotSame(a, b);
        assertEquals("GI/first.j3o", a.getControl(ProbeLightmapControl.class).getAssetPath());
        assertEquals("GI/second.j3o", b.getControl(ProbeLightmapControl.class).getAssetPath());
        assertEquals(.2f, a.getMesh().getFloatBuffer(VertexBuffer.Type.TexCoord2).get(0), 0f);
        assertEquals(.8f, b.getMesh().getFloatBuffer(VertexBuffer.Type.TexCoord2).get(0), 0f);
        System.out.println("ASSET_LINK_LIGHTMAP_TWO_INSTANCES_PASS");
    }

    private static Node scene(DesktopAssetManager assets, String asset, String map, float uv) {
        Node scene = new Node("scene");
        AssetLinkNode link = new AssetLinkNode("linked", new ModelKey(asset));
        link.attachLinkedChildren(assets);
        scene.attachChild(link);
        scene.updateGeometricState();
        Geometry geometry = receiver(scene);
        Mesh mesh = geometry.getMesh().deepClone();
        mesh.setBuffer(VertexBuffer.Type.TexCoord2, 2, new float[]{uv, 0, 1, 0, 1, 1, uv, 1});
        geometry.setMesh(mesh);
        geometry.addControl(new ProbeLightmapControl(map, geometry.getWorldTransform(), 100));
        return scene;
    }

    private static Geometry receiver(Node scene) {
        Geometry[] result = new Geometry[1];
        scene.depthFirstTraversal(spatial -> {
            if (spatial instanceof Geometry && "receiver".equals(spatial.getName())) {
                result[0] = (Geometry) spatial;
            }
        });
        assertNotNull(result[0]);
        return result[0];
    }

    private static void verify(Node scene, String map, float uv) {
        Geometry geometry = receiver(scene);
        assertNotNull(geometry.getControl(ProbeLightmapControl.class));
        assertEquals(map, geometry.getControl(ProbeLightmapControl.class).getAssetPath());
        assertEquals(uv, geometry.getMesh().getFloatBuffer(VertexBuffer.Type.TexCoord2).get(0), 0f);
    }

    private static void save(Node node, Path path) throws Exception {
        BinaryExporter.getInstance().save(node, path.toFile());
    }

    private static Node load(DesktopAssetManager assets, Path path) throws Exception {
        BinaryImporter importer = new BinaryImporter();
        importer.setAssetManager(assets);
        return (Node) importer.load(path.toFile());
    }
}
