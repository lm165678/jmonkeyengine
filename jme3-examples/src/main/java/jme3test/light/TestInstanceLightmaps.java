package jme3test.light;

import com.jme3.app.SimpleApplication;
import com.jme3.asset.AssetManager;
import com.jme3.environment.gi.ProbeLightmapAsset;
import com.jme3.material.Material;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mesh;
import com.jme3.scene.Node;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.instancing.*;
import com.jme3.scene.shape.Quad;
import com.jme3.texture.Image;
import com.jme3.texture.Texture2D;
import com.jme3.texture.image.ColorSpace;
import com.jme3.texture.image.ImageRaster;
import com.jme3.util.BufferUtils;

/**
 * Desktop hardware instancing and linear HDR textures. Runs two static rows,
 * each split into two internal atlases. The diagnostic inputs are constant
 * irradiance patches, so each tile can be identified without loading a bake.
 * Use flyCam to move and Esc to exit. Run with -Dverify=true to check both
 * layouts and automatically exit. Requires desktop PBR instancing support.
 * <pre>{@code
 * // 第一步：构建常规或 Fast 实例节点。
 * Node row = row(assetManager, false);
 * // 第二步：应用图集，保留源对象和 ID。
 * InstanceLightmaps.install(row, bake(row, 16));
 * // 第三步：临时停用和恢复。传入 null 完全清除。
 * InstanceLightmaps.setEnabled(row, false);
 * InstanceLightmaps.setEnabled(row, true);
 * InstanceLightmaps.install(row, null);
 * }</pre>
 * Run jme3test.light.TestInstanceLightmaps with the examples runtime classpath.
 * Automated command: java -Dverify=true -cp &lt;classpath&gt; jme3test.light.TestInstanceLightmaps
 */
public final class TestInstanceLightmaps extends SimpleApplication {
    public static void main(String[] args) {
        TestInstanceLightmaps app = new TestInstanceLightmaps();
        app.setShowSettings(false);
        app.start();
    }

    @Override
    public void simpleInitApp() {
        cam.setLocation(new Vector3f(0, 0, 8));
        for (boolean fast : new boolean[]{false, true}) {
            Node row = row(assetManager, fast);
            rootNode.attachChild(row);
            row.setLocalTranslation(0, fast ? .12f : -1.12f, 0);
            InstanceLightmaps.install(row, bake(row, 16));
            if (InstanceLightmaps.get(row).size() != 2) {
                throw new AssertionError("Expected two atlases per row");
            }
        }
    }

    @Override
    public void simpleUpdate(float tpf) {
        if (Boolean.getBoolean("verify") && timer.getTimeInSeconds() > 5) {
            stop();
        }
    }

    static Node row(AssetManager assets, boolean fast) {
        Mesh mesh = new Quad(1f, 1f);
        mesh.setBuffer(VertexBuffer.Type.TexCoord2, 2, new float[]{0, 0, 1, 0, 1, 1, 0, 1});
        Material mat = new Material(assets, "Common/MatDefs/Light/PBRLighting.j3md");
        mat.setBoolean("UseInstancing", true);
        mat.setFloat("Metallic", 0f);
        mat.setFloat("Roughness", 1f);
        Node row = fast ? new FastInstancedNode("Fast", mesh, mat) : new InstancedNode("Regular");
        for (int id = 0; id < 6; id++) {
            Transform transform = new Transform(new Vector3f((id - 2.5f) * 1.15f - .5f, 0, 0));
            if (row instanceof FastInstancedNode) {
                ((FastInstancedNode) row).addInstance(transform);
            } else {
                Geometry receiver = new Geometry("Tile" + id, mesh);
                receiver.setLocalTransform(transform);
                receiver.setMaterial(mat);
                receiver.setUserData("index", id);
                row.attachChild(receiver);
            }
        }
        if (row instanceof InstancedNode) {
            ((InstancedNode) row).instance();
        }
        return row;
    }

    static InstanceLightmaps bake(Node row, int side) {
        InstanceLightmapBuilder builder = new InstanceLightmapBuilder(row, side);
        for (int id = 0; id < 6; id++) {
            Texture2D texture = new Texture2D(new Image(Image.Format.RGBA16F, 8, 8,
                    BufferUtils.createByteBuffer(8 * 8 * 8), ColorSpace.Linear));
            ImageRaster raster = ImageRaster.create(texture.getImage());
            ColorRGBA color = new ColorRGBA(id % 3 == 0 ? 1f : .03f, id % 3 == 1 ? 1f : .03f,
                    id % 3 == 2 ? 1f : .03f, 1f);
            for (int y = 0; y < 8; y++) {
                for (int x = 0; x < 8; x++) {
                    raster.setPixel(x, y, color);
                }
            }
            ProbeLightmapAsset tile = new ProbeLightmapAsset(texture, false);
            if (row instanceof FastInstancedNode) {
                builder.add(id, ((Geometry) row.getChild(0)).getMesh(), tile, null);
            } else {
                Geometry receiver = (Geometry) row.getChild("Tile" + id);
                builder.add(receiver, receiver.getMesh(), tile, null);
            }
        }
        return builder.build();
    }
}
