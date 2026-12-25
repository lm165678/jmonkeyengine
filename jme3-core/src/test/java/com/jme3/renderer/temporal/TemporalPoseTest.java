package com.jme3.renderer.temporal;

import com.jme3.asset.DesktopAssetManager;
import com.jme3.material.Material;
import com.jme3.material.MatParamOverride;
import com.jme3.math.Matrix4f;
import com.jme3.math.Vector2f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.Limits;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.ViewPort;
import com.jme3.scene.*;
import com.jme3.scene.instancing.ClusteredInstancedNode;
import com.jme3.scene.instancing.InstancedNode;
import com.jme3.scene.shape.Box;
import com.jme3.system.NullRenderer;
import com.jme3.shader.VarType;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.util.BufferUtils;
import java.nio.FloatBuffer;
import org.junit.Test;
import static org.junit.Assert.*;

public class TemporalPoseTest {
    private static final class Fixture {
        final DesktopAssetManager assets = new DesktopAssetManager(true);
        final FrameBuffer target = new FrameBuffer(64, 64, 1);
        final NullRenderer renderer = new NullRenderer() {
            @Override
            public FrameBuffer getCurrentFrameBuffer() {
                return target;
            }
        };
        final RenderManager manager = new RenderManager(renderer);
        final ViewPort view = new ViewPort("test", new Camera(64, 64));
        final Node root = new Node();
        final Matrix4f bone = new Matrix4f();
        final Matrix4f[] matrices = {bone};
        final Geometry actor;

        Fixture() {
            renderer.initialize();
            target.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.RGBA8));
            view.attachScene(root);
            root.addMatParamOverride(new MatParamOverride(VarType.Int, "NumberOfBones", 10));
            root.addMatParamOverride(new MatParamOverride(VarType.Matrix4Array, "BoneMatrices", matrices));
            actor = part();
        }

        Geometry part() {
            Mesh mesh = new Mesh();
            mesh.setBuffer(VertexBuffer.Type.Position, 3, new float[]{1, 2, 3});
            mesh.setBuffer(VertexBuffer.Type.HWBoneIndex, 4, BufferUtils.createByteBuffer(new byte[4]));
            mesh.setBuffer(VertexBuffer.Type.HWBoneWeight, 4, new float[]{1, 0, 0, 0});
            Geometry part = new Geometry("part", mesh);
            part.setMaterial(new Material(assets, "Common/MatDefs/Light/PBRLighting.j3md"));
            root.attachChild(part);
            return part;
        }

        void capture(TemporalScene scene) {
            root.updateGeometricState();
            scene.begin(64, 64, Vector2f.ZERO);
            scene.captureScene();
        }

        Object binding(String name) {
            for (MatParamOverride param : manager.getForcedMatParams()) {
                if (name.equals(param.getName())) {
                    return param.getValue();
                }
            }
            return null;
        }

        Matrix4f[] checkDraw(TemporalScene scene, Geometry part, boolean gpuSkin, boolean valid) {
            int count = manager.getForcedMatParams().size();
            try (TemporalScene.Draw draw = scene.beginGeometry(part)) {
                assertNotNull(draw);
                assertEquals(valid, binding("TemporalValid"));
                assertEquals(gpuSkin, Boolean.TRUE.equals(binding("TemporalSkinning")));
                VertexBuffer previous = part.getMesh().getBuffer(VertexBuffer.Type.PreviousPosition);
                assertEquals(gpuSkin, previous == null);
                return (Matrix4f[]) binding("TemporalPreviousBones");
            } finally {
                assertEquals(count, manager.getForcedMatParams().size());
                assertNull(binding("TemporalPreviousBones"));
                assertNull(part.getMesh().getBuffer(VertexBuffer.Type.PreviousPosition));
            }
        }
    }

    @Test
    public void previousBonesAreSharedByPartsAndIsolatedPerView() {
        Fixture a = new Fixture();
        Geometry second = a.part();
        ViewPort other = new ViewPort("other", new Camera(64, 64));
        other.attachScene(a.root);
        try (TemporalScene scene = new TemporalScene(a.assets, a.manager, a.view);
                TemporalScene alternate = new TemporalScene(a.assets, a.manager, other)) {
            a.bone.setTranslation(1, 0, 0);
            a.capture(scene);
            a.checkDraw(scene, a.actor, true, false);
            scene.commit();
            a.bone.setTranslation(2, 0, 0);
            a.capture(alternate);
            a.checkDraw(alternate, a.actor, true, false);
            alternate.commit();
            a.bone.setTranslation(3, 0, 0);
            a.capture(scene);
            Matrix4f[] previous = a.checkDraw(scene, a.actor, true, true);
            assertNotSame(a.bone, previous[0]);
            assertEquals(1f, previous[0].m03, 0f);
            assertSame(previous, a.checkDraw(scene, second, true, true));
            scene.commit();
            a.capture(alternate);
            assertEquals(2f, a.checkDraw(alternate, second, true, true)[0].m03, 0f);
            scene.resetHistory();
            a.capture(scene);
            a.checkDraw(scene, a.actor, true, false);
        }
    }

    @Test
    public void limitedUniformsAndMorphsUsePositionsAndRejectIncompatibleHistory() {
        Fixture f = new Fixture();
        try (TemporalScene scene = new TemporalScene(f.assets, f.manager, f.view)) {
            f.renderer.getLimits().put(Limits.VertexUniformVectors, 128);
            f.capture(scene);
            f.checkDraw(scene, f.actor, false, false);
            scene.commit();
            f.capture(scene);
            f.checkDraw(scene, f.actor, false, true);
            scene.commit();
            f.renderer.getLimits().put(Limits.VertexUniformVectors, 4096);
            f.capture(scene);
            f.checkDraw(scene, f.actor, true, false);
            scene.commit();
            f.actor.getMesh().setBuffer(VertexBuffer.Type.MorphTarget0, 3, new float[]{1, 0, 0});
            f.actor.getMaterial().setInt("NumberOfMorphTargets", 1);
            f.actor.getMaterial().setInt("NumberOfTargetsBuffers", 1);
            f.actor.getMaterial().setParam("MorphWeights", VarType.FloatArray, new float[]{.5f});
            f.capture(scene);
            f.checkDraw(scene, f.actor, false, false);
            scene.commit();
            f.capture(scene);
            f.checkDraw(scene, f.actor, false, true);
        }
    }

    @Test
    public void captureSkipsInstanceSourcesAndTheirDrawsButChecksStandaloneMeshes() {
        DesktopAssetManager assets = new DesktopAssetManager(true);
        Material material = new Material(assets, "Common/MatDefs/Misc/Unshaded.j3md");
        material.setBoolean("UseInstancing", true);
        ViewPort view = new ViewPort("Test", new Camera(64, 64));
        RenderManager manager = new RenderManager(new NullRenderer());
        Node root = new Node();
        view.attachScene(root);
        Box mesh = new Box(1, 1, 1);
        try (TemporalScene scene = new TemporalScene(assets, manager, view)) {
            for (InstancedNode group : new InstancedNode[]{
                    new InstancedNode("Instances"), new ClusteredInstancedNode("Clusters")}) {
                root.attachChild(group);
                Geometry first = new Geometry("Box", mesh);
                first.setMaterial(material);
                group.attachChild(first);
                group.attachChild(first.clone(false));
                group.instance();
                root.updateGeometricState();
                assertTrue(first.isGrouped());
                assertNotNull(group.getInstanceBatch(first));
                scene.captureScene();
                group.removeFromParent();
            }

            Geometry standalone = new Geometry("Standalone", mesh);
            standalone.setMaterial(material);
            root.attachChild(standalone);
            root.updateGeometricState();
            try {
                scene.captureScene();
                fail("Standalone instancing has no motion history provider");
            } catch (IllegalArgumentException expected) {
                assertTrue(expected.getMessage().contains("Standalone"));
            }
        }
    }

    @Test
    public void packedMorphAndHardwareSkinMatchModelPositions() {
        DesktopAssetManager assets = new DesktopAssetManager(true);
        Material material = new Material(assets, "Common/MatDefs/Misc/Unshaded.j3md");
        Mesh mesh = new Mesh();
        mesh.setBuffer(VertexBuffer.Type.Position, 3, new float[]{1, 2, 3});
        mesh.setBuffer(VertexBuffer.Type.MorphTarget0, 3, new float[]{2, 0, 0});
        mesh.setBuffer(VertexBuffer.Type.HWBoneIndex, 4, BufferUtils.createByteBuffer(new byte[]{0, 0, 0, 0}));
        mesh.setBuffer(VertexBuffer.Type.HWBoneWeight, 4, new float[]{1, 0, 0, 0});
        Geometry geometry = new Geometry("Animated", mesh);
        geometry.setMaterial(material);
        material.setParam("MorphWeights", com.jme3.shader.VarType.FloatArray, new float[]{.5f});
        material.setInt("NumberOfTargetsBuffers", 1);
        material.setInt("NumberOfMorphTargets", 1);
        material.setInt("NumberOfBones", 1);
        Matrix4f bone = new Matrix4f();
        bone.setTranslation(0, 4, 0);
        material.setParam("BoneMatrices", com.jme3.shader.VarType.Matrix4Array, new Matrix4f[]{bone});
        FloatBuffer first = TemporalScene.samplePositions(geometry);
        assertEquals(2, first.get(0), .00001f);
        assertEquals(6, first.get(1), .00001f);
        assertEquals(3, first.get(2), .00001f);
        bone.setTranslation(0, 5, 0);
        FloatBuffer second = TemporalScene.samplePositions(geometry);
        assertEquals(7, second.get(1), .00001f);
        assertEquals(6, first.get(1), .00001f);
        assertEquals(1, mesh.getFloatBuffer(VertexBuffer.Type.Position).get(0), .00001f);
        BufferUtils.destroyDirectBuffer(first);
        BufferUtils.destroyDirectBuffer(second);
    }
}
