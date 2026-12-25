package com.jme3.commonmats.fur;

import com.jme3.anim.AnimComposer;
import com.jme3.anim.SkinningControl;
import com.jme3.asset.DesktopAssetManager;
import com.jme3.bounding.BoundingBox;
import com.jme3.export.binary.BinaryExporter;
import com.jme3.export.binary.BinaryImporter;
import com.jme3.material.Material;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.ViewPort;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mesh;
import com.jme3.scene.Node;
import com.jme3.scene.VertexBuffer.Type;
import com.jme3.scene.shape.Quad;
import com.jme3.scene.shape.Sphere;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FurControlTest {
    private final DesktopAssetManager assets = new DesktopAssetManager(true);

    private Geometry geometry(Mesh mesh) {
        Geometry g = new Geometry("coat", mesh);
        g.setMaterial(new Material(assets, FurControl.DEFINITION));
        g.addControl(new FurControl(16));
        g.updateLogicalState(0f);
        g.updateGeometricState();
        return g;
    }

    @Test
    void bindingSharesSourceBuffersAndRestoresBounds() {
        Mesh source = new Quad(1f, 1f);
        Geometry g = geometry(source);
        FurControl fur = g.getControl(FurControl.class);
        assertTrue(g.getMaterial().getMaterialDef().supportsSdfGi(false));
        assertTrue(g.getMaterial().getMaterialDef().supportsSdfGi(true));
        assertTrue(g.getMaterial().getMaterialDef().supportsProbeGi());
        assertTrue(g.getMaterial().getMaterialDef().supportsProbeLightmapAtlas());
        assertTrue(g.getMaterial().getMaterialDef().supportsBakedDirect());
        assertNull(g.getMaterial().getMaterialDef().getMaterialParam("UseInstancing"));
        assertEquals(17, g.getMesh().getInstanceCount());
        assertSame(source.getBuffer(Type.Position), g.getMesh().getBuffer(Type.Position));
        assertNull(source.getBuffer(Type.TexCoord8));
        assertTrue(((BoundingBox) g.getMesh().getBound()).getZExtent() >= 0.08f);
        assertEquals(0f, ((BoundingBox) source.getBound()).getZExtent());
        Mesh stable = g.getMesh();
        g.updateLogicalState(0f);
        assertSame(stable, g.getMesh());
        fur.setEnabled(false);
        assertSame(source, g.getMesh());
        fur.setEnabled(true);
        fur.setLayers(4);
        g.updateLogicalState(0f);
        assertEquals(5, g.getMesh().getInstanceCount());
        g.removeControl(fur);
        assertSame(source, g.getMesh());
    }

    @Test
    void edgesAreSharedAndBothSidesAreVisible() {
        Mesh fins = FurFins.build(new Quad(1f, 1f));
        assertEquals(8, fins.getVertexCount());
        assertEquals(5 * 4, fins.getTriangleCount());
        assertEquals(1, fins.getInstanceCount());
    }

    @Test
    void cloneAndReloadDoNotStackLayers() throws IOException {
        Geometry g = geometry(new Sphere(10, 16, 1f));
        g.getControl(FurControl.class).setLodDistance(4f);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        BinaryExporter.getInstance().save(g, bytes);
        BinaryImporter importer = BinaryImporter.getInstance();
        importer.setAssetManager(assets);
        Geometry restored = (Geometry) importer.load(bytes.toByteArray());
        for (Geometry copy : new Geometry[]{restored, g.clone(), (Geometry) g.deepClone()}) {
            copy.updateLogicalState(0f);
            FurControl control = copy.getControl(FurControl.class);
            assertEquals(4f, control.getLodDistance());
            assertEquals(17, copy.getMesh().getInstanceCount());
            control.setEnabled(false);
            assertEquals(1, copy.getMesh().getInstanceCount());
            assertNull(copy.getMesh().getBuffer(Type.TexCoord8));
            assertEquals(17, g.getMesh().getInstanceCount());
        }
    }

    @Test
    void animatedClonesAndJ3oKeepPrivatePosesAndRestorableMeshes() throws IOException {
        Node model = FurSkinDemo.tail();
        Geometry original = (Geometry) model.getChild("Coat");
        original.setMaterial(new Material(assets, FurControl.DEFINITION));
        original.addControl(new FurControl());
        model.updateLogicalState(0f);
        model.updateGeometricState();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        BinaryExporter.getInstance().save(model, bytes);
        BinaryImporter importer = BinaryImporter.getInstance();
        importer.setAssetManager(assets);
        Node loaded = (Node) importer.load(bytes.toByteArray());
        Node early = model.clone(false);
        Geometry disabled = (Geometry) early.getChild("Coat");
        disabled.getControl(FurControl.class).setEnabled(false);
        assertNull(disabled.getMesh().getBuffer(Type.TexCoord8));
        assertNotSame(original.getMesh().getBuffer(Type.Position), disabled.getMesh().getBuffer(Type.Position));
        for (Node copy : new Node[]{model.clone(false), (Node) model.deepClone(), loaded}) {
            Geometry coat = (Geometry) copy.getChild("Coat");
            AnimComposer composer = copy.getControl(AnimComposer.class);
            composer.setCurrentAction("Swing");
            composer.setTime(0.5);
            copy.updateLogicalState(0f);
            copy.updateGeometricState();
            assertTrue(coat.getWorldBound().contains(new Vector3f(0.8f, 0.6f, 0)));
            assertFalse(original.getWorldBound().contains(new Vector3f(0.8f, 0.6f, 0)));
            Mesh layered = coat.getMesh();
            assertEquals(25, layered.getInstanceCount());
            assertNotSame(original.getMesh().getBuffer(Type.Position), layered.getBuffer(Type.Position));
            layered.prepareForAnim(false);
            FurControl control = coat.getControl(FurControl.class);
            control.setLayers(12);
            copy.updateLogicalState(0f);
            assertSame(layered.getBuffer(Type.HWBoneWeight), coat.getMesh().getBuffer(Type.HWBoneWeight));
            control.setEnabled(false);
            assertSame(layered.getBuffer(Type.Position), coat.getMesh().getBuffer(Type.Position));
            assertSame(layered.getBuffer(Type.HWBoneIndex), coat.getMesh().getBuffer(Type.HWBoneIndex));
            assertEquals(1, coat.getMesh().getInstanceCount());
            assertEquals(25, original.getMesh().getInstanceCount());
        }
    }

    @Test
    void softwareSkinningRefreshesBothFinRowsOncePerPose() {
        Node model = FurSkinDemo.tail();
        Geometry coat = (Geometry) model.getChild("Coat");
        Mesh source = coat.getMesh();
        FurFins fins = new FurFins(coat, source);
        Mesh mesh = fins.getMesh();
        int count = source.getVertexCount();
        assertEquals(2 * count, mesh.getBuffer(Type.HWBoneWeight).getNumElements());
        assertEquals(2 * count, mesh.getBuffer(Type.HWBoneIndex).getNumElements());
        assertNull(mesh.getBuffer(Type.BindPosePosition));
        SkinningControl skin = model.getControl(SkinningControl.class);
        skin.setHardwareSkinningPreferred(false);
        skin.getArmature().getJoint(0).setLocalTranslation(new Vector3f(3, 0, 0));
        model.updateLogicalState(0f);
        skin.render(null, null);
        float translated = source.getFloatBuffer(Type.BindPosePosition).get(0) + 3f;
        assertEquals(translated, fins.getMesh().getFloatBuffer(Type.Position).get(0), 0.001f);
        assertEquals(translated, mesh.getFloatBuffer(Type.Position).get(3 * count), 0.001f);
        long revision = mesh.getBuffer(Type.Position).getDataRevision();
        assertEquals(revision, fins.getMesh().getBuffer(Type.Position).getDataRevision());
    }

    @Test
    void lodRespondsOnNextUpdateAndRecovers() {
        Geometry g = geometry(new Quad(1f, 1f));
        FurControl control = g.getControl(FurControl.class);
        control.setLodDistance(2f);
        Camera camera = new Camera(100, 100);
        camera.setLocation(new com.jme3.math.Vector3f(0, 0, 40));
        control.render(null, new ViewPort("far", camera));
        g.updateLogicalState(0f);
        assertEquals(3, g.getMesh().getInstanceCount());
        control.setLodDistance(0f);
        g.updateLogicalState(0f);
        assertEquals(17, g.getMesh().getInstanceCount());
        assertThrows(IllegalArgumentException.class, () -> control.setLayers(0));
        assertThrows(IllegalArgumentException.class, () -> control.setLodDistance(Float.NaN));
    }
}
