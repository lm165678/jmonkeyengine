package com.jme3.anim;

import com.jme3.anim.CharacterRig.Constraint;
import com.jme3.anim.util.HasLocalTransform;
import com.jme3.math.Vector3f;
import com.jme3.scene.Node;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FootIkSetupTest {
    private static Node skin(String name, String left, String right, float hipsY) {
        Joint hips = new Joint("Hips");
        hips.setLocalTranslation(new Vector3f(0, hipsY, 0));
        Joint leftThigh = child(hips, "LeftUpLeg", .1f, 0, 0);
        Joint leftKnee = child(leftThigh, "LeftLeg", 0, -.5f, 0);
        Joint leftFoot = child(leftKnee, left, 0, -.5f, 0);
        Joint toe = child(leftFoot, "LeftToeBase", 0, -.1f, -.2f);
        Joint binding = child(leftFoot, left + " binding " + name, 0, 0, 0);
        Joint rightThigh = child(hips, "RightUpLeg", -.1f, 0, 0);
        Joint rightKnee = child(rightThigh, "RightLeg", 0, -.5f, 0);
        Joint rightFoot = child(rightKnee, right, 0, -.5f, 0);
        Joint helper = child(hips, "ik_foot_l", 0, 0, 0);
        Armature rig = new Armature(new Joint[]{hips, leftThigh, leftKnee, leftFoot,
            toe, binding, rightThigh, rightKnee, rightFoot, helper});
        rig.saveBindPose();
        rig.saveInitialPose();
        Node skin = new Node(name);
        skin.addControl(new SkinningControl(rig));
        return skin;
    }

    private static Joint child(Joint parent, String name, float x, float y, float z) {
        Joint joint = new Joint(name);
        joint.setLocalTranslation(new Vector3f(x, y, z));
        parent.addChild(joint);
        return joint;
    }

    @Test
    void matchesPaladinPartsDespiteDifferentBindingNamesAndSkipsOtherComposers() {
        Node actor = new Node("actor");
        actor.addControl(new AnimComposer());
        Node body = skin("Body", "mixamorig:LeftFoot", "mixamorig:RightFoot", 1.1f);
        Node armor = skin("Armor", "mixamorig:LeftFoot", "mixamorig:RightFoot", 1.1f);
        Node other = skin("Other", "foot.L", "foot.R", 1.1f);
        other.addControl(new AnimComposer());
        actor.attachChild(body);
        actor.attachChild(armor);
        actor.attachChild(other);
        CharacterRig draft = new CharacterRig();
        draft.constraints.addAll(FootIkSetup.createForModel(actor, null));
        assertEquals(4, draft.constraints.size());
        draft.validate(actor, List.of());
        assertNotEquals(draft.constraints.get(0).skeleton, draft.constraints.get(2).skeleton);
        assertEquals("Body", draft.constraints.get(0).skin);
        assertEquals("Armor", draft.constraints.get(2).skin);
        assertEquals("Armor", FootIkSetup.createForModel(actor, armor).get(0).skin);
        assertNull(actor.getControl(AnimComposer.class).getRig());
        for (Constraint foot : draft.constraints) {
            assertEquals(CharacterRig.Space.GROUND, foot.space);
            assertEquals(CharacterRig.GroundMode.AUTO, foot.groundMode);
            assertEquals(CharacterRig.Kind.TWO_BONE, foot.kind);
            assertEquals(1f, foot.rotationWeight);
            assertTrue(foot.tip.endsWith("Foot"));
        }
    }

    @Test
    void matchingArmaturesShareOnlyIdenticalRaysWithinOnePose() {
        Node actor = new Node("actor");
        AnimComposer composer = new AnimComposer();
        actor.addControl(composer);
        for (int i = 0; i < 4; i++) {
            actor.attachChild(skin("Part" + i, "LeftFoot", "RightFoot", 1.1f));
        }
        CharacterRig rig = new CharacterRig();
        rig.constraints.addAll(FootIkSetup.createForModel(actor, null));
        composer.setRig(rig);
        int[] queries = {0};
        composer.setFootGroundQuery((owner, ray, point, normal) -> {
            queries[0]++;
            return false;
        });
        actor.updateLogicalState(.016f);
        assertEquals(2, queries[0]);
        actor.updateLogicalState(.016f);
        assertEquals(4, queries[0]);
        actor.getChild("Part3").move(1f, 0f, 0f);
        actor.updateLogicalState(.016f);
        assertEquals(8, queries[0]);
    }

    private static TransformTrack track(HasLocalTransform target) {
        return new TransformTrack(target, new float[]{0}, new Vector3f[]{new Vector3f()}, null, null);
    }

    private static Joint joint(Node node, String name) {
        return node.getControl(SkinningControl.class).getArmature().getJoint(name);
    }

    @Test
    void legacySplitFeetFollowOnlyTheSameSourceAndKeepExplicitOverrides() {
        Node owner = new Node("Actor");
        AnimComposer composer = new AnimComposer();
        owner.addControl(composer);
        Node gear = skin("A", "LeftFoot", "RightFoot", 1.1f);
        Node body = skin("B", "LeftFoot", "RightFoot", 1.1f);
        Node other = skin("C", "LeftFoot", "RightFoot", 1.1f);
        Node taller = skin("D", "LeftFoot", "RightFoot", 1.2f);
        Node nested = skin("E", "LeftFoot", "RightFoot", 1.1f);
        nested.addControl(new AnimComposer());
        for (Node node : List.of(gear, body, other, taller, nested)) {
            owner.attachChild(node);
        }
        CharacterRig manual = new CharacterRig();
        for (String name : List.of("LeftFoot", "RightFoot")) {
            Constraint c = CharacterRig.create(owner, gear, joint(gear, name), CharacterRig.Kind.TWO_BONE);
            c.space = CharacterRig.Space.GROUND;
            c.groundMode = CharacterRig.GroundMode.AUTO;
            manual.constraints.add(c);
            Node source = new Node(name);
            Node independent = new Node(name);
            owner.attachChild(source);
            owner.attachChild(independent);
            AnimClip clip = new AnimClip(name);
            clip.setTracks(new AnimTrack<?>[]{track(source), track(joint(gear, name)),
                track(joint(body, name)), track(joint(taller, name)), track(joint(nested, name)),
                track(independent), track(joint(other, name))});
            composer.addAnimClip(clip);
        }
        composer.setFootGroundQuery((actor, ray, point, normal) -> {
            point.set(ray.getOrigin()).setY(.2f);
            normal.set(Vector3f.UNIT_Y);
            return true;
        });
        composer.setRig(manual);
        owner.updateLogicalState(.016f);
        assertEquals(2, composer.getRig().constraints.size());
        assertEquals(0, composer.getRig().constraints.get(0).referenceScale);
        for (Node driven : List.of(gear, body)) {
            assertEquals(.3f, joint(driven, "LeftFoot").getModelTransform().getTranslation().y, .0001f);
        }
        assertEquals(.1f, joint(other, "LeftFoot").getModelTransform().getTranslation().y, .0001f);
        assertEquals(.1f, joint(nested, "LeftFoot").getModelTransform().getTranslation().y, .0001f);
        assertEquals(.2f, joint(taller, "LeftFoot").getModelTransform().getTranslation().y, .0001f);

        CharacterRig draft = manual.clone();
        List<Constraint> detected = FootIkSetup.createForModel(owner, gear);
        assertEquals(2, FootIkSetup.calibrateLegacyPairs(draft, detected));
        assertEquals(0, FootIkSetup.calibrateLegacyPairs(draft, detected));
        assertEquals(.1f, draft.constraints.get(0).soleHeight, .0001f);
        manual.constraints.get(0).soleHeight = .06f;
        assertEquals(0, FootIkSetup.calibrateLegacyPairs(manual, detected));
        Constraint disabled = detected.stream().filter(c -> c.skin.equals("B")
                && c.tip.endsWith("RightFoot")).findFirst().orElseThrow();
        disabled.enabled = false;
        manual.constraints.add(disabled);
        composer.setRig(manual);
        owner.updateLogicalState(.016f);
        assertEquals(.26f, joint(body, "LeftFoot").getModelTransform().getTranslation().y, .0001f);
        assertEquals(.1f, joint(body, "RightFoot").getModelTransform().getTranslation().y, .0001f);
        body.move(1, 0, 0);
        composer.setRig(manual);
        owner.updateLogicalState(.016f);
        assertEquals(.1f, joint(body, "LeftFoot").getModelTransform().getTranslation().y, .0001f);
    }

    @Test
    void usesInitialPoseAndWorldScaleWithoutChangingCurrentPose() {
        Node actor = skin("Body", "foot_l", "foot_r", 1.1f);
        actor.setLocalScale(2f);
        actor.setLocalTranslation(5, 90, -3);
        Armature rig = actor.getControl(SkinningControl.class).getArmature();
        Joint left = rig.getJoint("foot_l");
        left.setLocalTranslation(new Vector3f(0, -.2f, 0));
        rig.update();
        Constraint foot = FootIkSetup.create(actor, actor, rig).get(0);
        assertEquals(2f, foot.referenceScale);
        assertEquals(.2f, foot.soleHeight, .0001f);
        assertEquals(0f, foot.groundReferenceY, .0001f);
        assertEquals(1.1f, foot.probeDistance, .0001f);
        assertTrue(foot.pole.z < 0f);
        assertEquals(-.2f, left.getLocalTranslation().y);
    }

    @Test
    void handlesHipPivotAndSeparatesDifferentLegChains() {
        Node actor = new Node("actor");
        Node first = skin("A", "foot.L", "foot.R", 0f);
        Node second = skin("B", "L_Ankle", "R_Ankle", 0f);
        actor.attachChild(first);
        actor.attachChild(second);
        assertThrows(IllegalArgumentException.class, () -> FootIkSetup.createForModel(actor, null));
        List<Constraint> pair = FootIkSetup.createForModel(actor, second);
        assertEquals(2, pair.size());
        assertTrue(pair.get(0).tip.endsWith("L_Ankle"));
        assertEquals(.1f, pair.get(0).soleHeight, .0001f);
        assertEquals(-1.1f, pair.get(0).groundReferenceY, .0001f);
    }

    @Test
    void rejectsAmbiguousOrIncompletePairsAndZeroScale() {
        Node skin = skin("A", "LeftFoot", "LeftAnkle", 1.1f);
        assertThrows(IllegalArgumentException.class, () -> FootIkSetup.createForModel(skin, null));
        Joint second = skin.getControl(SkinningControl.class).getArmature().getJoint("LeftAnkle");
        second.setName("RightToe");
        assertThrows(IllegalArgumentException.class, () -> FootIkSetup.createForModel(skin, null));
        second.setName("RightFoot");
        skin.setLocalScale(0);
        assertThrows(IllegalArgumentException.class, () -> FootIkSetup.createForModel(skin, null));
    }
}
