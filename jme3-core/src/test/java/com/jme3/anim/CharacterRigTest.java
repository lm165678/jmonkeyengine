package com.jme3.anim;

import com.jme3.anim.CharacterRig.Constraint;
import com.jme3.anim.CharacterRig.GroundMode;
import com.jme3.anim.CharacterRig.Kind;
import com.jme3.anim.CharacterRig.Space;
import com.jme3.anim.graph.AnimationGraph;
import com.jme3.anim.graph.AnimationGraphPlayer;
import com.jme3.asset.DesktopAssetManager;
import com.jme3.asset.ModelKey;
import com.jme3.asset.plugins.FileLocator;
import com.jme3.export.binary.BinaryExporter;
import com.jme3.export.binary.BinaryImporter;
import com.jme3.math.Quaternion;
import com.jme3.math.Ray;
import com.jme3.math.Vector3f;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.ViewPort;
import com.jme3.scene.AssetLinkNode;
import com.jme3.scene.Geometry;
import com.jme3.scene.Node;
import com.jme3.scene.Spatial;
import com.jme3.scene.control.AbstractControl;
import com.jme3.scene.shape.Box;
import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class CharacterRigTest {
    private final Node actor = new Node("actor");
    private final AnimComposer composer = new AnimComposer();
    private final Joint base = new Joint("base");
    private final Joint root = new Joint("upper");
    private final Joint mid = new Joint("lower");
    private final Joint tip = new Joint("tip");
    private final CharacterRig rig = new CharacterRig();
    private final Constraint c;
    private final Vector3f goal = new Vector3f(1, 1, 0);

    CharacterRigTest() {
        base.addChild(root);
        root.addChild(mid);
        mid.addChild(tip);
        mid.setLocalTranslation(Vector3f.UNIT_X);
        tip.setLocalTranslation(Vector3f.UNIT_X);
        Armature armature = new Armature(new Joint[]{base, root, mid, tip});
        armature.saveBindPose();
        armature.saveInitialPose();
        actor.addControl(composer);
        actor.addControl(new SkinningControl(armature));
        c = CharacterRig.create(actor, actor, tip, Kind.TWO_BONE);
        c.target.set(goal);
        c.pole.set(0, 0, 1);
        c.fade = 0;
        rig.constraints.add(c);
    }

    private static Vector3f tip(Spatial node) {
        return node.getControl(SkinningControl.class).getArmature().getJoint("tip")
                .getModelTransform().getTranslation().clone();
    }

    private static void near(Vector3f expected, Vector3f actual) {
        assertTrue(expected.distance(actual) < 0.0005f, expected + " vs " + actual);
    }

    @Test
    void loadModelAutomaticallyStartsGraphAndSolvesSeparateInstances(@TempDir Path temp) throws Exception {
        AnimClip clip = new AnimClip("Idle");
        clip.setTracks(new AnimTrack[]{new TransformTrack(mid, new float[]{0, 1},
                new Vector3f[]{Vector3f.UNIT_X.clone(), Vector3f.UNIT_X.clone()}, null, null)});
        composer.addAnimClip(clip);
        AnimationGraph graph = new AnimationGraph("Idle",
                List.of(new AnimationGraph.Parameter("Enabled", AnimationGraph.Type.BOOLEAN, 1)),
                List.of(new AnimationGraph.State("Idle", "", List.of("Idle"), new float[]{0}, true, 0, 0)),
                List.of());
        actor.setUserData(AnimationGraph.USER_DATA, graph.encode());
        c.parameter = "Enabled";
        c.rotationWeight = 1;
        composer.setRig(rig);
        new BinaryExporter().save(actor, temp.resolve("actor.j3o").toFile());
        DesktopAssetManager assets = new DesktopAssetManager(true);
        assets.registerLocator(temp.toString(), FileLocator.class);
        Spatial a = assets.loadModel("actor.j3o");
        Spatial b = assets.loadModel("actor.j3o");
        a.updateLogicalState(0.01f);
        b.updateLogicalState(0.01f);
        near(goal, tip(a));
        near(goal, tip(b));
        AnimComposer aComposer = a.getControl(AnimComposer.class);
        assertTrue(aComposer.getCurrentAction() instanceof AnimationGraphPlayer);
        ((AnimationGraphPlayer) aComposer.getCurrentAction()).setBoolean("Enabled", false);
        a.updateLogicalState(0.01f);
        b.updateLogicalState(0.01f);
        near(new Vector3f(2, 0, 0), tip(a));
        near(goal, tip(b));
        near(Vector3f.UNIT_X, tip.getInitialTransform().getTranslation());
    }

    @Test
    void twoScenesLinkOneActorWithIndependentIkAndClear(@TempDir Path temp) throws Exception {
        composer.setRig(rig);
        Node model = new Node("Shared");
        model.attachChild(actor);
        Path file = temp.resolve("actor.j3o");
        new BinaryExporter().save(model, file.toFile());
        byte[] source = java.nio.file.Files.readAllBytes(file);
        DesktopAssetManager assets = new DesktopAssetManager(true);
        assets.registerLocator(temp.toString(), FileLocator.class);
        for (int i = 0; i < 2; i++) {
            Node scene = new Node("Scene");
            AssetLinkNode link = new AssetLinkNode(new ModelKey("actor.j3o"));
            link.attachLinkedChildren(assets);
            scene.attachChild(link);
            Spatial instance = link.getChild("actor");
            Node target = new Node("Target" + i);
            target.setLocalTranslation(i, 1, 0);
            scene.attachChild(target);
            c.space = Space.NODE;
            c.target.zero();
            c.source = CharacterRig.path(instance, target);
            instance.getControl(AnimComposer.class).setRig(rig);
            new BinaryExporter().save(scene, temp.resolve("scene" + i + ".j3o").toFile());
        }
        Node a = (Node) assets.loadModel("scene0.j3o");
        Node b = (Node) assets.loadModel("scene1.j3o");
        a.updateLogicalState(0.01f);
        b.updateLogicalState(0.01f);
        near(Vector3f.UNIT_Y, tip(a.getChild("actor")));
        near(goal, tip(b.getChild("actor")));
        ((AssetLinkNode) a.getChild(0)).attachLinkedChildren(assets);
        a.updateLogicalState(0.01f);
        near(Vector3f.UNIT_Y, tip(a.getChild("actor")));
        a.getChild("actor").getControl(AnimComposer.class).setRig(null);
        new BinaryExporter().save(a, temp.resolve("cleared.j3o").toFile());
        Node cleared = (Node) assets.loadModel("cleared.j3o");
        cleared.updateLogicalState(0.01f);
        near(new Vector3f(2, 0, 0), tip(cleared.getChild("actor")));
        assertArrayEquals(source, java.nio.file.Files.readAllBytes(file));
        near(goal, tip(b.getChild("actor")));
    }

    @Test
    void poseAndPresetRoundTrip() throws Exception {
        c.rotationWeight = 1;
        c.orientation.fromAngles(0.5f, 0.2f, -0.75f);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        new BinaryExporter().save(rig, bytes);
        CharacterRig copy = (CharacterRig) BinaryImporter.getInstance().load(bytes.toByteArray());
        copy.validate(actor, List.of());
        composer.setRig(copy);
        copy.constraints.clear();
        actor.updateLogicalState(0);
        near(goal, tip(actor));
        near(c.orientation.mult(Vector3f.UNIT_Y), tip.getModelTransform().getRotation().mult(Vector3f.UNIT_Y));
        assertTrue(mid.getModelTransform().getTranslation().z > 0);
        c.pole.negateLocal();
        composer.setRig(rig);
        actor.updateLogicalState(0);
        assertTrue(mid.getModelTransform().getTranslation().z < 0);
    }

    @Test
    void partialUntrackedPoseDoesNotDriftAndRestoresOnDisableOrClone() {
        c.weight = 0.4f;
        composer.setRig(rig);
        actor.updateLogicalState(0);
        Vector3f expected = tip(actor);
        for (int i = 0; i < 120; i++) {
            actor.updateLogicalState(0.016f);
        }
        near(expected, tip(actor));
        Spatial copy = actor.clone();
        copy.updateLogicalState(0);
        near(expected, tip(copy));
        composer.setRig(null);
        actor.updateLogicalState(0);
        near(new Vector3f(2, 0, 0), tip(actor));
        near(expected, tip(copy));
    }

    @Test
    void dynamicSlotAndMissingMarkerFade() {
        c.space = Space.SLOT;
        c.source = "Prop";
        c.marker = "Handle";
        c.target.zero();
        c.fade = 0.2f;
        composer.setRig(rig);
        actor.updateLogicalState(0);
        assertTrue(composer.getRigIssue().contains("Waiting for slot"));
        Node prop = new Node("Prop");
        Node handle = new Node("Handle");
        prop.attachChild(handle);
        handle.setLocalTranslation(goal);
        actor.attachChild(prop);
        actor.updateLogicalState(0.1f);
        assertNull(composer.getRigIssue());
        assertTrue(tip(actor).distance(goal) > 0.01f);
        actor.updateLogicalState(0.1f);
        near(goal, tip(actor));
        prop.removeFromParent();
        actor.updateLogicalState(0.1f);
        assertTrue(tip(actor).distance(goal) > 0.01f);
        actor.updateLogicalState(0.1f);
        near(new Vector3f(2, 0, 0), tip(actor));
        handle.setLocalTranslation(0, 1, 0);
        composer.bindRigTarget("Prop", prop);
        actor.updateLogicalState(0.2f);
        near(Vector3f.UNIT_Y, tip(actor));
        composer.bindRigTarget("Prop", null);
        actor.updateLogicalState(0.2f);
        near(new Vector3f(2, 0, 0), tip(actor));
    }

    @Test
    void worldAndSiblingWithOffsetsAndScale() {
        Node scene = new Node("Scene");
        scene.attachChild(actor);
        actor.setLocalTranslation(3, 5, 6);
        actor.setLocalScale(2);
        actor.setLocalRotation(new Quaternion().fromAngles(0, 0.5f, 0.3f));
        c.space = Space.WORLD;
        c.target.set(actor.localToWorld(goal, null));
        composer.setRig(rig);
        actor.updateLogicalState(0);
        near(goal, tip(actor));
        Node sibling = new Node("point/a:b");
        scene.attachChild(sibling);
        sibling.setLocalTranslation(c.target);
        c.space = Space.NODE;
        c.source = CharacterRig.path(actor, sibling);
        c.target.zero();
        c.maintainOffset = true;
        composer.setRig(rig);
        actor.updateLogicalState(0);
        near(new Vector3f(2, 0, 0), tip(actor));
        sibling.move(actor.getWorldRotation().mult(new Vector3f(-2, 2, 0)));
        actor.updateLogicalState(0);
        near(goal, tip(actor));
    }

    @Test
    void unreachableStretchFoldAndLookAtLimit() {
        c.target.set(0, 3, 0);
        composer.setRig(rig);
        actor.updateLogicalState(0);
        near(new Vector3f(0, 2, 0), tip(actor));
        c.stretch = true;
        composer.setRig(rig);
        actor.updateLogicalState(0);
        near(c.target, tip(actor));
        c.target.zero();
        composer.setRig(rig);
        actor.updateLogicalState(0);
        near(Vector3f.ZERO, tip(actor));
        c.kind = Kind.LOOK_AT;
        c.tip = c.root;
        c.target.set(-1, 0, 0);
        c.axis.set(1, 0, 0);
        c.maxAngle = 90;
        composer.setRig(rig);
        actor.updateLogicalState(0);
        assertEquals(0, tip(actor).x, 0.0001f);
        assertEquals(2, tip(actor).length(), 0.0001f);
    }

    @Test
    void orderedConstraintsAndFeedbackGuard() {
        Constraint first = CharacterRig.create(actor, actor, base, Kind.LOOK_AT);
        first.axis.set(1, 0, 0);
        first.target.set(0, 1, 0);
        rig.constraints.add(0, first);
        composer.setRig(rig);
        actor.updateLogicalState(0);
        near(goal, tip(actor));
        assertTrue(base.getModelTransform().getRotation().mult(Vector3f.UNIT_X).y > 0.99f);
        Node feedback = new Node("feedback");
        feedback.setUserData("AttachedBone", tip);
        actor.attachChild(feedback);
        c.space = Space.NODE;
        c.source = "feedback";
        assertThrows(IllegalArgumentException.class, () -> rig.validate(actor, List.of()));
        c.space = Space.MODEL;
        c.skeleton = "stale";
        assertThrows(IllegalArgumentException.class, () -> rig.validate(actor, List.of()));
        c.parameter = "Unknown";
        assertThrows(IllegalArgumentException.class, () -> rig.validate(actor, List.of()));
    }

    @Test
    void namedPoleAndRebindingPropUseIndependentPathsAfterLoad(@TempDir Path temp) throws Exception {
        Node hint = new Node("Hint");
        actor.attachChild(hint);
        hint.setLocalTranslation(0, 0, 1);
        c.polePath = "Hint";
        c.pole.zero();
        c.space = Space.SLOT;
        c.source = "Prop";
        c.marker = "Handle";
        c.target.zero();
        rig.validate(actor, List.of());
        composer.setRig(rig);
        new BinaryExporter().save(actor, temp.resolve("actor.j3o").toFile());
        DesktopAssetManager assets = new DesktopAssetManager(true);
        assets.registerLocator(temp.toString(), FileLocator.class);
        Node copy = (Node) assets.loadModel("actor.j3o");
        copy.updateLogicalState(0.01f);
        near(new Vector3f(2, 0, 0), tip(copy));
        Node prop = new Node("Prop");
        Node marker = new Node("Handle");
        marker.setLocalTranslation(goal);
        prop.attachChild(marker);
        copy.attachChild(prop);
        copy.updateLogicalState(0.01f);
        near(goal, tip(copy));
        Joint elbow = copy.getControl(SkinningControl.class).getArmature().getJoint("lower");
        assertTrue(elbow.getModelTransform().getTranslation().z > 0);
        copy.getChild("Hint").setLocalTranslation(0, 0, -1);
        copy.updateLogicalState(0.01f);
        assertTrue(elbow.getModelTransform().getTranslation().z < 0);
        prop.removeFromParent();
        copy.updateLogicalState(0.01f);
        near(new Vector3f(2, 0, 0), tip(copy));
    }

    private void standingLeg(GroundMode mode) {
        base.setLocalTranslation(new Vector3f(0, 2.08f, 0));
        mid.setLocalTranslation(new Vector3f(0, -1, 0));
        tip.setLocalTranslation(new Vector3f(0, -1, 0));
        c.space = Space.GROUND;
        c.groundMode = mode;
        c.pelvisDrop = 0.3f;
        c.rotationWeight = 1;
    }

    @Test
    void autoIgnoresSelfFindsNestedMeshesAndReleasesAfterUnload() throws Exception {
        standingLeg(GroundMode.AUTO);
        actor.attachChild(new Geometry("boots", new Box(1, .35f, 1)));
        rig.validate(actor, List.of());
        composer.setRig(rig);
        Node scene = new Node("world");
        Node wrapper = new Node("characters");
        scene.attachChild(wrapper);
        wrapper.attachChild(actor);
        Node region = new Node("streamed");
        Geometry step = new Geometry("step", new Box(1, .1f, 1));
        step.setLocalTranslation(0, .1f, 0);
        region.attachChild(step);
        scene.updateLogicalState(.01f);
        near(new Vector3f(0, .08f, 0), tip(actor));
        scene.attachChild(region);
        scene.updateLogicalState(.01f);
        near(new Vector3f(0, .28f, 0), tip(actor));
        region.removeFromParent();
        scene.updateLogicalState(.01f);
        near(new Vector3f(0, .08f, 0), tip(actor));
        assertNull(composer.getRigIssue());

        for (GroundMode mode : GroundMode.values()) {
            c.groundMode = mode;
            c.source = "../step";
            c.referenceScale = 2;
            c.groundReferenceY = -.2f;
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            new BinaryExporter().save(rig, bytes);
            CharacterRig restored = (CharacterRig) new BinaryImporter().load(bytes.toByteArray());
            Constraint copy = restored.constraints.get(0);
            assertEquals(mode, copy.groundMode);
            assertEquals("../step", copy.source);
            assertEquals(2, copy.referenceScale);
            assertEquals(-.2f, copy.groundReferenceY);
        }
    }

    private static final class WorldQuery extends AbstractControl implements FootGroundQuery {
        @Override
        public boolean cast(Spatial owner, Ray ray, Vector3f point, Vector3f normal) {
            point.set(ray.getOrigin()).setY(.1f);
            normal.set(Vector3f.UNIT_Y);
            return true;
        }

        @Override
        protected void controlUpdate(float tpf) {
        }

        @Override
        protected void controlRender(RenderManager manager, ViewPort view) {
        }
    }

    @Test
    void physicsQueryFollowsWorldAndExplicitBindingTakesPriority() {
        standingLeg(GroundMode.AUTO);
        Node scene = new Node("world");
        scene.attachChild(actor);
        scene.attachChild(new Geometry("ground", new Box(1, .2f, 1)));
        WorldQuery query = new WorldQuery();
        scene.addControl(query);
        composer.setRig(rig);
        scene.updateLogicalState(.01f);
        near(new Vector3f(0, .18f, 0), tip(actor));
        composer.setFootGroundQuery((owner, ray, point, normal) -> false);
        scene.updateLogicalState(.01f);
        near(new Vector3f(0, .28f, 0), tip(actor));
        c.groundMode = GroundMode.PHYSICS;
        composer.setRig(rig);
        scene.updateLogicalState(.01f);
        near(new Vector3f(0, .08f, 0), tip(actor));
        composer.setFootGroundQuery(null);
        scene.updateLogicalState(.01f);
        near(new Vector3f(0, .18f, 0), tip(actor));
        scene.removeControl(query);
        scene.updateLogicalState(.01f);
        near(new Vector3f(0, .08f, 0), tip(actor));
        assertTrue(composer.getRigIssue().contains("setFootGroundQuery"));
    }

    @Test
    void groundProbeLocksFootLowersPelvisAndReleasesOnLift() {
        Node scene = new Node("scene");
        scene.attachChild(actor);
        var floor = new com.jme3.scene.Geometry("floor", new com.jme3.scene.shape.Box(4, 0.1f, 4));
        floor.setLocalTranslation(0, -0.3f, 0);
        scene.attachChild(floor);
        assertEquals(GroundMode.CUSTOM_NODE, c.groundMode);
        standingLeg(GroundMode.CUSTOM_NODE);
        c.source = "../floor";
        c.lockRadius = 0.2f;
        rig.validate(actor, List.of());
        composer.setRig(rig);
        scene.updateLogicalState(0.01f);
        near(new Vector3f(0, -0.12f, 0), tip(actor));
        assertEquals(1.88f, base.getLocalTranslation().y, 0.0001f);
        floor.setLocalTranslation(0, 0.1f, 0);
        actor.move(0.1f, 0, 0);
        scene.updateLogicalState(0.01f);
        near(new Vector3f(0, 0.28f, 0), actor.localToWorld(tip(actor), null));
        tip.setLocalTranslation(new Vector3f(0, -0.65f, 0));
        scene.updateLogicalState(0.01f);
        near(new Vector3f(0, 0.43f, 0), tip(actor));
        floor.removeFromParent();
        tip.setLocalTranslation(new Vector3f(0, -1, 0));
        scene.updateLogicalState(0.01f);
        near(new Vector3f(0, 0.08f, 0), tip(actor));
    }

    @Test
    void attachmentReadsEarlierSolvedJointInSameFrame() {
        Joint other = new Joint("other");
        base.addChild(other);
        actor.removeControl(SkinningControl.class);
        Armature armature = new Armature(new Joint[]{base, root, mid, tip, other});
        armature.saveInitialPose();
        SkinningControl control = new SkinningControl(armature);
        actor.addControl(control);
        Node mount = control.getAttachmentsNode("other");
        Node prop = new Node("Prop");
        prop.setLocalTranslation(1, 0, 0);
        mount.attachChild(prop);
        c.skeleton = CharacterRig.signature(armature);
        c.target.zero();
        c.space = Space.SLOT;
        c.source = "Prop";
        Constraint turn = CharacterRig.create(actor, actor, other, Kind.LOOK_AT);
        turn.axis.set(1, 0, 0);
        turn.target.set(0, 1, 0);
        rig.constraints.add(0, turn);
        rig.validate(actor, List.of());
        composer.setRig(rig);
        actor.updateLogicalState(0.01f);
        near(Vector3f.UNIT_Y, tip(actor));
        java.util.Collections.reverse(rig.constraints);
        assertThrows(IllegalArgumentException.class, () -> rig.validate(actor, List.of()));
        composer.setRig(rig);
        actor.updateLogicalState(0.01f);
        assertTrue(composer.getRigIssue().contains("later IK chain"));
    }

    @Test
    void maskedLayerAndFloatWeightFollowIdleToRunWithoutManualRigSetup() {
        List<AnimationGraph.State> states = new java.util.ArrayList<>();
        for (String name : List.of("Idle", "Run", "Reach")) {
            AnimClip clip = new AnimClip(name);
            float angle = name.equals("Reach") ? 1f : name.equals("Run") ? -0.5f : 0f;
            Quaternion rotation = new Quaternion().fromAngles(0, 0, angle);
            clip.setTracks(new AnimTrack[]{new TransformTrack(root, new float[]{0, 1}, null,
                    new Quaternion[]{rotation, rotation.clone()}, null)});
            composer.addAnimClip(clip);
            states.add(new AnimationGraph.State(name, "", List.of(name), new float[]{0}, true, 0, 0));
        }
        var layer = new AnimationGraph.Layer("Upper", "Reach", List.of(states.get(2)), List.of(),
                List.of(AnimationGraph.jointPath(root)), AnimationGraph.LayerMode.OVERRIDE, 1);
        var graph = new AnimationGraph("Idle", List.of(
                new AnimationGraph.Parameter("Move", AnimationGraph.Type.BOOLEAN, 0),
                new AnimationGraph.Parameter("Influence", AnimationGraph.Type.FLOAT, 1)),
                states.subList(0, 2), List.of(new AnimationGraph.Transition("Idle", "Run", "Move",
                AnimationGraph.Operator.TRUE, 0, 0, -1)), null, null, List.of(layer));
        actor.setUserData(AnimationGraph.USER_DATA, graph.encode());
        c.parameter = "Influence";
        composer.setRig(rig);
        actor.updateLogicalState(0.016f);
        AnimationGraphPlayer player = (AnimationGraphPlayer) composer.getCurrentAction();
        assertEquals("Idle", player.getStateName());
        near(goal, tip(actor));
        player.setBoolean("Move", true);
        actor.updateLogicalState(0.016f);
        assertEquals("Run", player.getStateName());
        near(goal, tip(actor));
        player.setFloat("Influence", 0);
        actor.updateLogicalState(0.016f);
        near(new Quaternion().fromAngles(0, 0, 1).mult(new Vector3f(2, 0, 0)), tip(actor));
        player.setFloat("Influence", 1);
        actor.updateLogicalState(0.016f);
        near(goal, tip(actor));
    }

    @Test
    void fabrikTracksPoleWhileKeepingTarget() {
        c.kind = Kind.FABRIK;
        composer.setRig(rig);
        actor.updateLogicalState(0);
        near(goal, tip(actor));
        assertTrue(mid.getModelTransform().getTranslation().z > 0.1f);
        c.pole.negateLocal();
        composer.setRig(rig);
        actor.updateLogicalState(0);
        near(goal, tip(actor));
        assertTrue(mid.getModelTransform().getTranslation().z < -0.1f);
    }

    @Test
    void fabrikUsesFullChain() {
        root.setLocalTranslation(Vector3f.UNIT_X);
        c.kind = Kind.FABRIK;
        c.root = "base";
        c.target.set(1, 1, 1);
        composer.setRig(rig);
        actor.updateLogicalState(0);
        near(c.target, tip(actor));
    }
}
