package com.jme3.scene.instancing;

import com.jme3.asset.DesktopAssetManager;
import com.jme3.environment.gi.ProbeLightmapAsset;
import com.jme3.export.binary.BinaryExporter;
import com.jme3.export.binary.BinaryImporter;
import com.jme3.material.Material;
import com.jme3.math.Ray;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mesh;
import com.jme3.scene.Node;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.shape.Quad;
import com.jme3.texture.Image;
import com.jme3.texture.Texture2D;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class InstanceLightmapsTest {
    private final DesktopAssetManager assets = new DesktopAssetManager(true);
    private final Material material = new Material(assets, "Common/MatDefs/Light/PBRLighting.j3md");
    private final Mesh mesh = new Quad(1, 1);

    private Node create(boolean fast) {
        mesh.setBuffer(VertexBuffer.Type.TexCoord2, 2, new float[]{0, 0, 1, 0, 1, 1, 0, 1});
        material.setBoolean("UseInstancing", true);
        Node row = fast ? new FastInstancedNode("fast", mesh, material) : new InstancedNode("regular");
        for (int i = 0; i < 6; i++) {
            Transform t = new Transform(new Vector3f(i * 5, 0, 0));
            if (row instanceof FastInstancedNode layer) {
                layer.addInstance(t);
            } else {
                Geometry g = new Geometry("g" + i, mesh);
                g.setMaterial(material);
                g.setLocalTransform(t);
                g.setUserData("id", i);
                row.attachChild(g);
            }
        }
        if (row instanceof InstancedNode node) {
            node.instance();
        }
        return row;
    }

    private InstanceLightmaps build(Node row, int side) {
        InstanceLightmapBuilder builder = new InstanceLightmapBuilder(row, side);
        for (int i = 0; i < 6; i++) {
            var data = BufferUtils.createByteBuffer(4 * 8 * 8);
            data.putShort(0, (short) (0x3000 + i));
            data.putShort(128, (short) (0x3800 + i));
            Texture2D texture = new Texture2D(new Image(Image.Format.RGBA16F, 4, 8, data, ColorSpace.Linear));
            ProbeLightmapAsset tile = new ProbeLightmapAsset(texture, true);
            if (row instanceof FastInstancedNode) {
                builder.add(i, mesh, tile, null);
            } else {
                builder.add((Geometry) row.getChild("g" + i), mesh, tile, null);
            }
        }
        return builder.build();
    }

    private List<InstancedGeometry> batches(Node row) {
        return row.getChildren().stream().filter(InstancedGeometry.class::isInstance)
                .map(InstancedGeometry.class::cast).toList();
    }

    private Node reload(Node row) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        new BinaryExporter().save(row, bytes);
        BinaryImporter reader = new BinaryImporter();
        reader.setAssetManager(assets);
        return (Node) reader.load(new ByteArrayInputStream(bytes.toByteArray()));
    }

    private static Texture2D patternedTile(int height, int seed) {
        var pixels = BufferUtils.createByteBuffer(2 * height * 8);
        for (int i = 0; i < pixels.capacity(); i++) {
            pixels.put(i, (byte) (seed + i));
        }
        pixels.position(5);
        return new Texture2D(new Image(Image.Format.RGBA16F, 2, height, pixels, ColorSpace.Linear));
    }

    private static void assertPackedTile(Texture2D source, Texture2D atlas, int column) {
        var input = source.getImage().getData(0);
        var output = atlas.getImage().getData(0);
        assertEquals(5, input.position());
        assertEquals(input.capacity(), input.limit());
        assertEquals(0, output.position());
        assertEquals(input.limit() * 2, output.limit());
        int rowBytes = source.getImage().getWidth() * 8;
        for (int i = 0; i < input.limit(); i++) {
            int offset = (i / rowBytes * 2 + column) * rowBytes + i % rowBytes;
            assertEquals(input.get(i), output.get(offset));
        }
    }

    @Test
    public void interleavedSkyAndDirectionTilesKeepSeparatePagesAndSourcePositions() {
        InstanceLightmapBuilder builder = new InstanceLightmapBuilder(create(true), 8);
        Texture2D[] energy = new Texture2D[6];
        Texture2D[] direction = new Texture2D[6];
        for (int id = 0; id < 6; id++) {
            boolean sky = id % 3 != 0;
            energy[id] = patternedTile(sky ? 4 : 2, id * 23);
            direction[id] = id % 3 == 1 ? null : patternedTile(2, 128 + id * 13);
            builder.add(id, mesh, new ProbeLightmapAsset(energy[id], sky), direction[id]);
        }
        InstanceLightmaps layout = builder.build();
        assertEquals(3, layout.size());
        for (int i = 0; i < layout.size(); i++) {
            InstanceLightmaps.Page page = layout.pages[i];
            assertArrayEquals(new int[]{i, i + 3}, page.ids);
            assertEquals(i != 0, page.sky);
            for (int column = 0; column < page.ids.length; column++) {
                int id = page.ids[column];
                assertPackedTile(energy[id], page.atlas, column);
                if (direction[id] != null) {
                    assertPackedTile(direction[id], page.directional, column);
                } else {
                    assertNull(page.directional);
                }
            }
        }
    }

    @Test
    public void bothKindsRestoreLayoutAndIdentity() throws Exception {
        for (boolean fast : new boolean[]{false, true}) {
            Node row = create(fast);
            InstanceLightmaps old = build(row, 8);
            InstanceLightmaps.install(row, old);
            var initial = batches(row);
            assertEquals(3, initial.size());
            InstanceLightmaps.install(row, build(row, 8));
            assertEquals(initial, batches(row));
            InstanceLightmaps.setEnabled(row, false);
            assertEquals(fast ? 1 : 3, batches(row).size());
            assertEquals(3, InstanceLightmaps.get(row).size());
            for (var batch : initial) {
                assertFalse(batch.hasInstanceLightmap());
                assertNull(batch.getMaterial().getParam("GiStaticLightmap"));
            }
            Node restored = reload(row);
            assertFalse(InstanceLightmaps.get(restored).isEnabled());
            InstanceLightmaps.setEnabled(restored, true);
            assertEquals(3, batches(restored).size());
            var images = InstanceLightmaps.get(restored).pages;
            for (int i = 0; i < 6; i++) {
                var data = images[i / 2].atlas.getImage().getData(0);
                assertEquals(0x3000 + i, data.getShort(i % 2 * 32));
                assertEquals(0x3800 + i, data.getShort(256 + i % 2 * 32));
                if (restored instanceof FastInstancedNode layer) {
                    assertEquals(i * 5, layer.getInstanceTransform(i, null).getTranslation().x, 0);
                } else {
                    assertEquals(Integer.valueOf(i), restored.getChild("g" + i).getUserData("id"));
                }
            }
            InstanceLightmaps.setEnabled(row, true);
            assertEquals(initial, batches(row));
            var next = build(row, 16);
            InstanceLightmaps.install(row, next);
            assertEquals(1, batches(row).size());
            InstanceLightmaps.install(row, old);
            assertEquals(3, batches(row).size());
            InstanceLightmaps.install(row, null);
            assertEquals(1, batches(row).size());
            assertNull(InstanceLightmaps.get(row));
            assertFalse(batches(row).get(0).hasInstanceLightmap());
        }
    }

    @Test
    public void removalAndDuplicationCannotStealAnotherTile() throws Exception {
        InstancedNode row = (InstancedNode) create(false);
        InstanceLightmaps.install(row, build(row, 8));
        Geometry first = (Geometry) row.getChild("g0");
        Geometry duplicate = first.clone(false);
        row.attachChild(duplicate);
        row.instance(duplicate);
        assertFalse(row.getInstanceBatch(duplicate).hasInstanceLightmap());
        row.detachChild(first);
        assertSame(material, first.getMaterial());
        assertEquals(1, InstanceLightmaps.get(row).slot((Geometry) row.getChild("g1")));
        Node restored = reload(row);
        assertEquals(1, InstanceLightmaps.get(restored).slot((Geometry) restored.getChild("g1")));
    }

    @Test
    public void fastPickingAndRecycledIdUseAuthoredStorage() {
        FastInstancedNode row = (FastInstancedNode) create(true);
        InstanceLightmaps.install(row, build(row, 8));
        row.setLocalTranslation(100, 0, 0);
        row.updateGeometricState();
        List<Integer> hits = new ArrayList<>();
        Vector3f eye = new Vector3f(110.5f, .5f, 4);
        row.forEachInstanceAlongRay(new Ray(eye, new Vector3f(0, 0, -1)), eye, hits::add);
        assertEquals(List.of(2), hits);
        row.removeInstance(2);
        assertEquals(2, row.addInstance(new Transform()));
        assertEquals(1, batches(row).stream().filter(b -> !b.hasInstanceLightmap()).count());
        assertEquals(1, InstanceLightmaps.get(row).pages[1].tileAt(0));
    }
}
