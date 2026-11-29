package com.jme3.anim.graph;

import com.jme3.anim.*;
import com.jme3.anim.graph.AnimationGraph.*;
import com.jme3.export.binary.BinaryExporter;
import com.jme3.export.binary.BinaryImporter;
import com.jme3.math.Vector3f;
import com.jme3.scene.Node;
import java.io.ByteArrayOutputStream;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AnimationLayersTest {
    private static final class Fixture {
        final Node actor = new Node("Actor");
        final Joint chest = new Joint("Chest");
        final Joint arm = new Joint("Arm");
        final Joint leg = new Joint("Leg");
        final AnimComposer composer = new AnimComposer();
        Fixture() {
            Joint hips = new Joint("Hips");
            hips.addChild(chest);
            hips.addChild(leg);
            chest.addChild(arm);
            Armature rig = new Armature(new Joint[]{hips, chest, arm, leg});
            rig.saveBindPose();
            rig.saveInitialPose();
            actor.addControl(composer);
            actor.addControl(new SkinningControl(rig));
            clip("Move", 2, 4);
            clip("Aim", 10, 99);
            clip("Fire", 20, 99);
            clip("Recoil", 3, 99);
        }
        void clip(String name, float upper, float lower) {
            AnimClip clip = new AnimClip(name);
            clip.setTracks(new AnimTrack[]{track(arm, upper), track(leg, lower)});
            composer.addAnimClip(clip);
        }
        TransformTrack track(Joint target, float value) {
            return new TransformTrack(target, new float[]{0, 1},
                    new Vector3f[]{new Vector3f(value, 0, 0), new Vector3f(value, 0, 0)}, null, null);
        }
        Layer layer(float fade) {
            return new Layer("UpperBody", "Empty", List.of(State.empty("Empty", 0, 0), state("Aim"), state("Fire")),
                    List.of(edge("Empty", "Fire", "Shot", Operator.TRIGGER, fade, -1),
                        edge("Empty", "Aim", "IsAiming", Operator.TRUE, fade, -1),
                        edge("Aim", "Fire", "Shot", Operator.TRIGGER, fade, -1),
                        edge("Aim", "Empty", "IsAiming", Operator.FALSE, fade, -1),
                        edge("Fire", "Aim", "IsAiming", Operator.TRUE, fade, AnimationGraph.EXIT_AT_END),
                        edge("Fire", "Empty", "IsAiming", Operator.FALSE, fade, AnimationGraph.EXIT_AT_END)),
                    List.of(AnimationGraph.jointPath(chest)), LayerMode.OVERRIDE, 1);
        }
        AnimationGraph graph(Layer... layers) {
            return new AnimationGraph("Move", List.of(new Parameter("IsAiming", Type.BOOLEAN, 0),
                    new Parameter("Shot", Type.TRIGGER, 0)), List.of(state("Move")), List.of(), null, null, List.of(layers));
        }
        void pose(float upper, float lower) {
            assertEquals(upper, arm.getLocalTranslation().x, .0001f);
            assertEquals(lower, leg.getLocalTranslation().x, .0001f);
        }
    }
    private static State state(String clip) {
        return new State(clip, "", List.of(clip), new float[]{0}, !clip.equals("Fire"), 0, 0);
    }
    private static Transition edge(String from, String to, String parameter, Operator op, float fade, float exit) {
        return new Transition(from, to, parameter, op, 0, fade, exit);
    }

    @Test
    void aimingSurvivesShotAndLegsRemainIndependent() {
        Fixture f = new Fixture();
        try (AnimationGraphPlayer player = new AnimationGraphPlayer(f.graph(f.layer(0)), f.composer)) {
            f.pose(2, 4);
            player.setBoolean("IsAiming", true);
            player.interpolate(.1);
            assertEquals("Aim", player.getLayerStateName("UpperBody"));
            f.pose(10, 4);
            player.trigger("Shot");
            player.interpolate(.2);
            f.pose(20, 4);
            player.interpolate(1.3);
            assertEquals("Aim", player.getLayerStateName("UpperBody"));
            f.pose(10, 4);
            player.interpolate(1.4);
            assertEquals("Aim", player.getLayerStateName("UpperBody"));
            player.trigger("Shot");
            player.interpolate(1.5);
            player.setBoolean("IsAiming", false);
            player.interpolate(2.6);
            assertEquals("Empty", player.getLayerStateName("UpperBody"));
            f.pose(2, 4);
        }
        f.pose(0, 0);
    }

    @Test
    void emptyFadesAgainstMovingBaseAndWeightZeroRestoresBase() {
        Fixture f = new Fixture();
        try (AnimationGraphPlayer player = new AnimationGraphPlayer(f.graph(f.layer(.5f)), f.composer)) {
            player.setBoolean("IsAiming", true);
            player.interpolate(.1);
            f.pose(2, 4);
            player.interpolate(.35);
            f.pose(6, 4);
            player.interpolate(.7);
            f.pose(10, 4);
            player.setLayerWeight("UpperBody", 0);
            player.interpolate(.8);
            f.pose(2, 4);
            player.setLayerWeight("UpperBody", 1);
            player.setBoolean("IsAiming", false);
            player.interpolate(.9);
            player.interpolate(1.15);
            f.pose(6, 4);
            player.interpolate(1.5);
            f.pose(2, 4);
            player.restart();
            f.pose(2, 4);
        }
    }

    @Test
    void orderedAdditiveAndSharedTriggers() {
        Fixture f = new Fixture();
        Layer recoil = new Layer("Recoil", "Empty", List.of(State.empty("Empty", 0, 0), state("Recoil")),
                List.of(edge("Empty", "Recoil", "Shot", Operator.TRIGGER, 0, -1)),
                List.of(AnimationGraph.jointPath(f.chest)), LayerMode.ADDITIVE, .5f);
        try (AnimationGraphPlayer player = new AnimationGraphPlayer(f.graph(f.layer(0), recoil), f.composer)) {
            player.trigger("Shot");
            player.interpolate(.1);
            assertEquals("Fire", player.getLayerStateName("UpperBody"));
            assertEquals("Recoil", player.getLayerStateName("Recoil"));
            f.pose(21.5f, 4);
        }
    }

    @Test
    void j3oRestoresLayersAndAutoStartsWithoutSdk() throws Exception {
        Fixture f = new Fixture();
        AnimationGraph graph = f.graph(f.layer(0));
        f.actor.setUserData(AnimationGraph.USER_DATA, graph.encode());
        assertEquals(graph.encode(), AnimationGraph.decode(graph.encode()).encode());
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        new BinaryExporter().save(f.actor, bytes);
        Node loaded = (Node) new BinaryImporter().load(bytes.toByteArray());
        loaded.updateLogicalState(.01f);
        AnimComposer composer = loaded.getControl(AnimComposer.class);
        assertTrue(composer.getCurrentAction() instanceof AnimationGraphPlayer);
        AnimationGraphPlayer player = (AnimationGraphPlayer) composer.getCurrentAction();
        player.setBoolean("IsAiming", true);
        loaded.updateLogicalState(.01f);
        assertEquals("Aim", player.getLayerStateName("UpperBody"));
        player.trigger("Shot");
        loaded.updateLogicalState(.01f);
        assertEquals("Fire", player.getLayerStateName("UpperBody"));
        loaded.updateLogicalState(1.1f);
        assertEquals("Aim", player.getLayerStateName("UpperBody"));
        player.close();
    }

    @Test
    void additiveUsesInitialReferenceRotationAndScale() {
        Fixture f = new Fixture();
        f.arm.setLocalTranslation(new Vector3f(2, 0, 0));
        f.arm.setLocalRotation(new com.jme3.math.Quaternion().fromAngleAxis(.3f, Vector3f.UNIT_Y));
        f.arm.setLocalScale(new Vector3f(2, 2, 2));
        AnimClip offset = new AnimClip("Offset");
        offset.setTracks(new AnimTrack[]{new TransformTrack(f.arm, new float[]{0},
            new Vector3f[]{new Vector3f(5, 0, 0)},
            new com.jme3.math.Quaternion[]{new com.jme3.math.Quaternion().fromAngleAxis(.5f, Vector3f.UNIT_Y)},
            new Vector3f[]{new Vector3f(4, 4, 4)})});
        f.composer.addAnimClip(offset);
        Layer layer = new Layer("Offset", "Offset", List.of(state("Offset")), List.of(),
                List.of(AnimationGraph.jointPath(f.chest)), LayerMode.ADDITIVE, .5f);
        try (AnimationGraphPlayer player = new AnimationGraphPlayer(f.graph(layer), f.composer)) {
            f.pose(3.5f, 4);
            assertEquals(3, f.arm.getLocalScale().x, .0001f);
            com.jme3.math.Quaternion expected = new com.jme3.math.Quaternion().fromAngleAxis(.4f, Vector3f.UNIT_Y);
            assertEquals(1, Math.abs(expected.dot(f.arm.getLocalRotation())), .0001f);
        }
        assertEquals(2, f.arm.getLocalTranslation().x, .0001f);
    }

    @Test
    void maskDoesNotOwnSceneNodeTracksFromLayerClips() {
        Fixture f = new Fixture();
        Node prop = new Node("Prop");
        f.actor.attachChild(prop);
        AnimClip aim = f.composer.getAnimClip("Aim");
        aim.setTracks(new AnimTrack[]{f.track(f.arm, 10), new TransformTrack(prop, new float[]{0},
            new Vector3f[]{new Vector3f(99, 0, 0)}, null, null)});
        try (AnimationGraphPlayer player = new AnimationGraphPlayer(f.graph(f.layer(0)), f.composer)) {
            prop.setLocalTranslation(7, 0, 0);
            player.setBoolean("IsAiming", true);
            player.interpolate(.1);
            assertEquals(7, prop.getLocalTranslation().x, .0001f);
        }
        assertEquals(7, prop.getLocalTranslation().x, .0001f);
    }

    @Test
    void emptyLayerCanBeSavedLoadedAndLeavesBasePoseUntouched() throws Exception {
        Fixture f = new Fixture();
        Layer layer = new Layer("UpperBody", "Empty", List.of(State.empty("Empty", 0, 0)),
                List.of(), List.of(AnimationGraph.jointPath(f.chest)), LayerMode.OVERRIDE, 1);
        AnimationGraph graph = f.graph(layer);
        graph.validate(f.composer);
        f.actor.setUserData(AnimationGraph.USER_DATA, graph.encode());
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        new BinaryExporter().save(f.actor, bytes);
        Node loaded = (Node) new BinaryImporter().load(bytes.toByteArray());
        loaded.updateLogicalState(.1f);
        try (AnimationGraphPlayer player = AnimationGraphPlayer.attach(loaded)) {
            assertEquals("Empty", player.getLayerStateName("UpperBody"));
            Armature rig = loaded.getControl(SkinningControl.class).getArmature();
            assertEquals(2, rig.getJoint("Arm").getLocalTranslation().x, .0001f);
            assertEquals(4, rig.getJoint("Leg").getLocalTranslation().x, .0001f);
            loaded.updateLogicalState(2);
            assertEquals(2, rig.getJoint("Arm").getLocalTranslation().x, .0001f);
        }
        Layer invalid = new Layer("Bad", "Empty", layer.states, List.of(), List.of("Missing"), LayerMode.OVERRIDE, 1);
        assertThrows(IllegalArgumentException.class, () -> f.graph(invalid).validate(f.composer));
    }

    @Test
    void rejectDuplicateNamesAndInvalidMasks() {
        Fixture f = new Fixture();
        assertThrows(IllegalArgumentException.class, () -> f.graph(f.layer(0), f.layer(0)));
        Layer broken = new Layer("Bad", "Aim", List.of(state("Aim")), List.of(), List.of("missing"), LayerMode.OVERRIDE, 1);
        assertThrows(IllegalArgumentException.class, () -> new AnimationGraphPlayer(f.graph(broken), f.composer));
        assertNull(f.composer.getCurrentAction());
    }
}
