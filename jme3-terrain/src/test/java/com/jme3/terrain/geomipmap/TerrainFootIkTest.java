package com.jme3.terrain.geomipmap;

import com.jme3.anim.AnimComposer;
import com.jme3.anim.Armature;
import com.jme3.anim.CharacterRig;
import com.jme3.anim.FootIkSetup;
import com.jme3.anim.Joint;
import com.jme3.anim.SkinningControl;
import com.jme3.math.Vector3f;
import com.jme3.scene.Geometry;
import com.jme3.scene.Node;
import com.jme3.scene.shape.Box;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TerrainFootIkTest {
    private static Joint joint(Joint parent, String name, float x, float y) {
        Joint child = new Joint(name);
        parent.addChild(child);
        child.setLocalTranslation(new Vector3f(x, y, 0));
        return child;
    }

    @Test
    void wizardFollowsTerrainAcrossScalesAndDistinguishesBridge() {
        Node actor = new Node("model");
        AnimComposer composer = new AnimComposer();
        actor.addControl(composer);
        Joint hips = new Joint("hips");
        hips.setLocalTranslation(new Vector3f(0, 1.1f, 0));
        Joint left = joint(hips, "LeftUpLeg", .2f, 0);
        Joint knee = joint(left, "LeftLeg", 0, -.5f);
        Joint foot = joint(knee, "LeftFoot", 0, -.5f);
        Joint right = joint(hips, "RightUpLeg", -.2f, 0);
        Joint otherKnee = joint(right, "RightLeg", 0, -.5f);
        Joint otherFoot = joint(otherKnee, "RightFoot", 0, -.5f);
        Armature armature = new Armature(new Joint[]{hips, left, knee, foot, right, otherKnee, otherFoot});
        armature.saveBindPose();
        armature.saveInitialPose();
        actor.addControl(new SkinningControl(armature));
        CharacterRig rig = new CharacterRig();
        rig.constraints.addAll(FootIkSetup.createForModel(actor, null));
        composer.setRig(rig);

        float[] heights = new float[17 * 17];
        for (int i = 0; i < heights.length; i++) {
            heights[i] = (i % 17 - 8) * .25f;
        }
        Node scene = new Node("scene");
        scene.attachChild(new TerrainQuad("hill", 9, 17, heights));
        scene.attachChild(actor);
        scene.updateGeometricState();
        Vector3f slope = new Vector3f(-.25f, 1, 0).normalizeLocal();
        for (float scale : new float[]{1, 2, .5f}) {
            actor.setLocalScale(scale);
            scene.updateLogicalState(.016f);
            assertNull(composer.getRigIssue());
            assertEquals(.15f, foot.getModelTransform().getTranslation().y, .0001f);
            assertEquals(.05f, otherFoot.getModelTransform().getTranslation().y, .0001f);
            assertTrue(foot.getModelTransform().getRotation().mult(Vector3f.UNIT_Y).distance(slope) < .0001f);
        }

        actor.setLocalScale(1);
        scene.attachChild(new Geometry("bridge", new Box(2, .2f, 2)));
        composer.setFootGroundQuery((owner, ray, point, normal) -> {
            fail("Explicit scene and terrain modes must ignore physics");
            return false;
        });
        rig.constraints.get(0).groundMode = CharacterRig.GroundMode.TERRAIN;
        rig.constraints.get(1).groundMode = CharacterRig.GroundMode.SCENE_COLLISION;
        composer.setRig(rig);
        scene.updateLogicalState(.016f);
        assertEquals(.15f, foot.getModelTransform().getTranslation().y, .0001f);
        assertEquals(.3f, otherFoot.getModelTransform().getTranslation().y, .0001f);
    }
}
