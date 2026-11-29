package jme3test.animation;

import com.jme3.anim.*;
import com.jme3.anim.graph.AnimationGraph;
import com.jme3.anim.graph.AnimationGraph.*;
import com.jme3.anim.graph.AnimationGraphPlayer;
import com.jme3.math.Vector3f;
import com.jme3.scene.Node;
import java.util.List;

/**
 * Runnable, asset-free masked state-machine example. No graphics/native capabilities
 * are required. Run this main class directly; it drives aiming and one-shot firing
 * and prints the resulting layer state. It exits with an assertion on failure.
 * Automated verification: run jme3test.animation.TestMaskedAnimationLayers.
 * Parameters and layer weights must be changed on the scene update thread.
 * <pre>
 * 第一步：保留 Base 移动图，在共享参数中定义 IsAiming 和 Shot。
 * 第二步：创建 UpperBody，遮罩选择 Chest（包括手臂，不包括腿）。
 * 第三步：Empty 不覆盖下层；Aim 循环；Fire 使用 EXIT_AT_END 自动等待结束。
 * 第四步：保存 graph.encode() 到 Composer 节点；J3O 加载后首次更新自动启动。
 * 第五步：setBoolean 控制持续瞄准；trigger 每次请求一次开枪。
 * 第六步：setLayerWeight("UpperBody", 0) 恢复基础动作；close 恢复原动作及姿态。
 * 额外后坐力可使用 ADDITIVE 层，参考为启动时局部姿态，权重默认为定义值。
 * </pre>
 * Empty states affect only their own layer. Triggers are shared for the current
 * update, then consumed if any machine accepted them. Edges are ordered by priority;
 * crossfades cannot be interrupted. Fire requests during a fade remain pending.
 */
public final class TestMaskedAnimationLayers {
    public static void main(String[] args) {
        Node actor = new Node("Actor");
        AnimComposer composer = new AnimComposer();
        actor.addControl(composer);
        Joint hips = new Joint("Hips");
        Joint chest = new Joint("Chest");
        Joint arm = new Joint("Arm");
        Joint leg = new Joint("Leg");
        hips.addChild(chest);
        hips.addChild(leg);
        chest.addChild(arm);
        Armature rig = new Armature(new Joint[]{hips, chest, arm, leg});
        rig.saveBindPose();
        rig.saveInitialPose();
        actor.addControl(new SkinningControl(rig));
        clip(composer, "Move", arm, 2, leg, 4);
        clip(composer, "Aim", arm, 10, leg, 99);
        clip(composer, "Fire", arm, 20, leg, 99);
        Layer upper = new Layer("UpperBody", "Empty", List.of(State.empty("Empty", 20, 20),
                state("Aim", true), state("Fire", false)),
                List.of(edge("Empty", "Fire", "Shot", Operator.TRIGGER, -1),
                    edge("Empty", "Aim", "IsAiming", Operator.TRUE, -1),
                    edge("Aim", "Fire", "Shot", Operator.TRIGGER, -1),
                    edge("Aim", "Empty", "IsAiming", Operator.FALSE, -1),
                    edge("Fire", "Aim", "IsAiming", Operator.TRUE, AnimationGraph.EXIT_AT_END),
                    edge("Fire", "Empty", "IsAiming", Operator.FALSE, AnimationGraph.EXIT_AT_END)),
                List.of(AnimationGraph.jointPath(chest)), LayerMode.OVERRIDE, 1);
        AnimationGraph graph = new AnimationGraph("Move", List.of(new Parameter("IsAiming", Type.BOOLEAN, 0),
                new Parameter("Shot", Type.TRIGGER, 0)), List.of(state("Move", true)), List.of(), null, null, List.of(upper));
        actor.setUserData(AnimationGraph.USER_DATA, graph.encode());
        actor.updateLogicalState(.01f);
        try (AnimationGraphPlayer player = AnimationGraphPlayer.attach(actor)) {
            player.setBoolean("IsAiming", true);
            actor.updateLogicalState(.01f);
            check(player, "Aim", leg);
            player.trigger("Shot");
            actor.updateLogicalState(.01f);
            check(player, "Fire", leg);
            actor.updateLogicalState(1.1f);
            check(player, "Aim", leg);
            player.setBoolean("IsAiming", false);
            actor.updateLogicalState(.01f);
            check(player, "Empty", leg);
        }
        System.out.println("MASKED_ANIMATION_LAYERS_PASS");
    }

    private static void check(AnimationGraphPlayer player, String expected, Joint leg) {
        if (!expected.equals(player.getLayerStateName("UpperBody")) || leg.getLocalTranslation().x != 4) {
            throw new AssertionError("Upper-body state or lower-body isolation failed: " + expected);
        }
        System.out.println("UpperBody=" + expected + ", lower body remains Move");
    }

    private static State state(String name, boolean loop) {
        return new State(name, "", List.of(name), new float[]{0}, loop, 240, 20);
    }

    private static Transition edge(String from, String to, String parameter, Operator operator, float exit) {
        return new Transition(from, to, parameter, operator, 0, 0, exit);
    }

    private static void clip(AnimComposer composer, String name, Joint arm, float upper, Joint leg, float lower) {
        AnimClip clip = new AnimClip(name);
        clip.setTracks(new AnimTrack[]{track(arm, upper), track(leg, lower)});
        composer.addAnimClip(clip);
    }

    private static TransformTrack track(Joint joint, float x) {
        return new TransformTrack(joint, new float[]{0, 1}, new Vector3f[]{new Vector3f(x, 0, 0), new Vector3f(x, 0, 0)}, null, null);
    }
}
