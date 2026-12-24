package com.jme3.scene;

import com.jme3.anim.Armature;
import com.jme3.anim.Joint;
import com.jme3.anim.SkinningControl;
import com.jme3.asset.DesktopAssetManager;
import com.jme3.effect.ParticleEmitter;
import com.jme3.effect.ParticleMesh;
import com.jme3.export.binary.BinaryExporter;
import com.jme3.scene.shape.Box;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RayFluxModeTest {
    @Test
    void inheritsAndPersistsIndependentlyOfMobility() {
        Node root = new Node("root");
        Geometry box = new Geometry("door", new Box(1, 1, 1));
        root.attachChild(box);
        box.setMobility(Mobility.Dynamic);
        assertEquals(RayFluxMode.Inherit, box.getLocalRayFluxMode());
        assertEquals(RayFluxMode.Static, box.getRayFluxMode());
        root.setRayFluxMode(RayFluxMode.Dynamic);
        assertEquals(RayFluxMode.Dynamic, box.getRayFluxMode());
        box.setRayFluxMode(RayFluxMode.Disabled);
        assertEquals(Mobility.Dynamic, box.getMobility());
        Node copy = BinaryExporter.saveAndLoad(new DesktopAssetManager(), root);
        Spatial saved = copy.getChild("door");
        assertEquals(RayFluxMode.Disabled, saved.getRayFluxMode());
        saved.setRayFluxMode(RayFluxMode.Inherit);
        assertEquals(RayFluxMode.Dynamic, saved.getRayFluxMode());
        new Node().attachChild(saved);
        assertEquals(RayFluxMode.Static, saved.getRayFluxMode());
        assertThrows(NullPointerException.class, () -> saved.setRayFluxMode(null));
    }

    @Test
    void defaultsExcludeParticlesAndSkeletons() {
        Node root = new Node();
        root.setRayFluxMode(RayFluxMode.Dynamic);
        ParticleEmitter emitter = new ParticleEmitter("smoke", ParticleMesh.Type.Triangle, 1);
        root.attachChild(emitter);
        assertEquals(RayFluxMode.Disabled, emitter.getRayFluxMode());
        Geometry skin = new Geometry("skin", new Box(1, 1, 1));
        root.attachChild(skin);
        skin.getMesh().setBuffer(VertexBuffer.Type.BoneIndex, 4, new byte[96]);
        assertEquals(RayFluxMode.Disabled, skin.getRayFluxMode());
        Node rig = new Node();
        root.attachChild(rig);
        rig.addControl(new SkinningControl(new Armature(new Joint[]{new Joint("joint")})));
        assertEquals(RayFluxMode.Disabled, rig.getRayFluxMode());
    }
}
