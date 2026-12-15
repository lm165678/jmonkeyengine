package com.jme3.anim;

import com.jme3.anim.CharacterRig.Constraint;
import com.jme3.anim.graph.AnimationGraph;
import com.jme3.math.Vector3f;
import com.jme3.scene.Node;
import com.jme3.scene.Spatial;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Authors detached pairs of two-bone ground constraints for humanoid skins.
 * Run on the owning update thread after updating the pose and model scale.
 * Foot and ankle names may carry a left/right prefix or suffix, including
 * Mixamo, Bip01, foot.L and foot_r. Each ankle needs a knee and thigh as
 * direct ancestors. For unusual names or extra twist joints, inspect the
 * rig and author the chains manually. Check the estimated sole heights
 * against the footwear before saving.
 * <pre>
 * // 第一步：在角色更新线程找到承载 AnimComposer 的节点，先更新骨架姿态。
 * Spatial owner = actor; // 示例角色的 Composer 位于根节点
 * AnimComposer composer = owner.getControl(AnimComposer.class);
 * CharacterRig previous = composer.getRig();
 * CharacterRig draft = previous == null ? new CharacterRig() : previous.clone();
 * // 第二步：识别同一角色的左右脚，默认自动检测地面，多个骨架时可指定蒙皮节点。
 * List&lt;CharacterRig.Constraint&gt; feet = FootIkSetup.createForModel(owner, null);
 * // 第三步：确认该角色尚未设置脚部约束，再添加到草稿，保留原有手部等约束。
 * draft.constraints.addAll(feet);
 * composer.setRig(draft);
 * // 第四步：在斜坡上预览并调整鞋底高度，取消时调用 composer.setRig(previous)。
 * </pre>
 */
public final class FootIkSetup {
    private static final Pattern ANKLE = Pattern.compile(
            "(?:^|[.:|_\\s-]|mixamorig[0-9]*)(?:(left|right|l|r)[._\\s-]*(?:foot|ankle)"
            + "|(?:foot|ankle)[._\\s-]*(left|right|l|r))$", Pattern.CASE_INSENSITIVE);
    private static final Pattern HELPER = Pattern.compile(
            "(?:^|[.:|_\\s-])(?:ik|fk|ctrl|helper|target|binding|pole|twist|toe)[.:|_\\s-]",
            Pattern.CASE_INSENSITIVE);

    private FootIkSetup() {
    }

    /**
     * Find matching skins beneath one composer, skipping nested composers.
     * Some FBX imports duplicate the armature for each skinned part, with
     * different binding helpers. Match both complete ankle paths so the legs
     * and pelvis of each copy receive the same correction.
     *
     * @param owner the spatial holding the composer
     * @param selectedSkin optional skin to disambiguate different leg chains
     * @return a new list of left/right pairs, selected skin first
     * @throws IllegalArgumentException if the selection or legs are ambiguous or invalid
     */
    public static List<Constraint> createForModel(Spatial owner, Spatial selectedSkin) {
        List<Spatial> skins = new ArrayList<>();
        collectSkins(owner, owner, skins);
        if (selectedSkin != null) {
            if (!skins.remove(selectedSkin)) {
                throw new IllegalArgumentException("Select a skin under the current composer");
            }
            skins.add(0, selectedSkin);
        }
        List<Constraint> result = new ArrayList<>();
        Set<Armature> seen = new HashSet<>();
        for (Spatial skin : skins) {
            Armature armature = skin.getControl(SkinningControl.class).getArmature();
            if (!seen.add(armature)) {
                continue;
            }
            List<Constraint> pair = detect(owner, skin, armature, skin != selectedSkin);
            if (pair.isEmpty()) {
                continue;
            }
            if (!result.isEmpty()) {
                if (!pair.get(0).tip.equals(result.get(0).tip) || !pair.get(1).tip.equals(result.get(1).tip)) {
                    if (selectedSkin == null) {
                        throw new IllegalArgumentException("Multiple leg chains found. Select a joint on the desired skin");
                    }
                    continue;
                }
                for (Constraint foot : pair) {
                    foot.name += " " + (result.size() / 2 + 1);
                }
            }
            result.addAll(pair);
        }
        if (result.isEmpty()) {
            throw new IllegalArgumentException("No left/right foot pair found. Select each ankle and use + Two Bone");
        }
        return result;
    }

    private static void collectSkins(Spatial owner, Spatial node, List<Spatial> skins) {
        if (node != owner && node.getControl(AnimComposer.class) != null) {
            return;
        }
        if (node.getControl(SkinningControl.class) != null) {
            skins.add(node);
        }
        if (node instanceof Node) {
            for (Spatial child : ((Node) node).getChildren()) {
                collectSkins(owner, child, skins);
            }
        }
    }

    // Older manually-authored rigs sometimes target only the first FBX skin,
    // even if the vertices weighted to that ankle belong to a sibling mesh.
    // Expand once when building the solver. Never change the authored preset.
    static List<Constraint> solverConstraints(Spatial owner, List<Constraint> authored) {
        AnimComposer composer = owner.getControl(AnimComposer.class);
        if (!(owner instanceof Node) || composer == null) {
            return authored;
        }
        List<Constraint> result = authored;
        for (int index = 0; index < authored.size(); index++) {
            Constraint foot = authored.get(index);
            if (foot.space != CharacterRig.Space.GROUND || foot.kind != CharacterRig.Kind.TWO_BONE
                    || !foot.enabled || foot.referenceScale != 0) {
                continue;
            }
            Spatial source = CharacterRig.resolve(owner, foot.skin);
            if (source == null || source.getParent() != owner || source.getControl(AnimComposer.class) != null) {
                continue;
            }
            SkinningControl skin = source.getControl(SkinningControl.class);
            if (skin == null || (!foot.skeleton.isEmpty()
                    && !foot.skeleton.equals(CharacterRig.signature(skin.getArmature())))) {
                continue;
            }
            Joint ankle = uniqueAnkle(skin.getArmature(), foot.tip);
            if (ankle == null) {
                continue;
            }
            Constraint resolved = null;
            for (Spatial sibling : ((Node) owner).getChildren()) {
                SkinningControl peer = sibling.getControl(SkinningControl.class);
                if (peer == null || peer.getArmature() == skin.getArmature()
                        || sibling.getControl(AnimComposer.class) != null
                        || !sibling.getLocalTransform().equals(source.getLocalTransform())) {
                    continue;
                }
                String path = CharacterRig.path(owner, sibling);
                if (result.stream().anyMatch(c -> path.equals(c.skin) && c.tip.equals(foot.tip))) {
                    continue;
                }
                Joint other = uniqueAnkle(peer.getArmature(), foot.tip);
                if (other == null || !sameRestPose(ankle, other) || !sharesSource(composer, ankle, other)) {
                    continue;
                }
                if (result == authored) {
                    result = new ArrayList<>(authored);
                }
                if (resolved == null) {
                    resolved = legacySettings(owner, source, ankle, foot, authored);
                    result.set(index, resolved);
                }
                Constraint copy = resolved.clone();
                copy.skin = path;
                copy.skeleton = CharacterRig.signature(peer.getArmature());
                result.add(copy);
            }
        }
        return result;
    }

    // A generic Two Bone pair defaults to an 8 cm ankle and no ankle
    // rotation. On a slope a correct ankle target can still bury the toes.
    // Retain tuned values and only size untouched Auto pairs on split skins.
    private static Constraint legacySettings(Spatial owner, Spatial skin, Joint ankle, Constraint foot,
            List<Constraint> authored) {
        if (!defaultPair(foot, authored)) {
            return foot;
        }
        Constraint estimate;
        try {
            estimate = ground(owner, skin, ankle);
        } catch (IllegalArgumentException invalidPose) {
            return foot;
        }
        return calibrated(foot, estimate);
    }

    /**
     * Apply the detected ground settings to untouched manual Auto pairs when
     * explicitly upgrading a split character. Names, targets, poles and order
     * stay intact. A tuned or disabled ankle protects the entire pair.
     * Use a detached draft on the owning update thread, before adding missing
     * ankles. Calling again leaves calibrated pairs alone.
     * <pre>
     * // 第一步：在角色更新线程读取旧配置，复制一份供编辑，保留原配置用于撤销。
     * CharacterRig saved = composer.getRig();
     * CharacterRig draft = saved == null ? new CharacterRig() : saved.clone();
     * // 第二步：重新识别分离蒙皮的双脚，只升级未调过参数的旧 Auto 默认值。
     * List&lt;Constraint&gt; feet = FootIkSetup.createForModel(composer.getSpatial(), null);
     * FootIkSetup.calibrateLegacyPairs(draft, feet);
     * // 第三步：可继续补齐草稿中缺少的脚踝。安装后如需撤销，恢复 saved。
     * composer.setRig(draft);
     * composer.setRig(saved);
     * </pre>
     * @param draft editable preset
     * @param feet pairs returned by {@link #createForModel}
     * @return number of updated ankles
     */
    public static int calibrateLegacyPairs(CharacterRig draft, List<Constraint> feet) {
        if (feet.size() <= 2) {
            return 0;
        }
        List<Constraint> original = new ArrayList<>(draft.constraints);
        int changed = 0;
        for (int i = 0; i < original.size(); i++) {
            Constraint foot = original.get(i);
            if (!defaultPair(foot, original)) {
                continue;
            }
            for (Constraint detected : feet) {
                if (foot.skin.equals(detected.skin) && foot.tip.equals(detected.tip)
                        && foot.skeleton.equals(detected.skeleton)) {
                    Constraint replacement = calibrated(foot, detected);
                    if (replacement != foot) {
                        draft.constraints.set(i, replacement);
                        changed++;
                    }
                    break;
                }
            }
        }
        return changed;
    }

    private static Constraint calibrated(Constraint foot, Constraint estimate) {
        if (!estimate.mid.equals(foot.mid) || !estimate.root.equals(foot.root)) {
            return foot;
        }
        Constraint result = foot.clone();
        result.soleHeight = estimate.soleHeight;
        result.rotationWeight = estimate.rotationWeight;
        result.referenceScale = estimate.referenceScale;
        result.groundReferenceY = estimate.groundReferenceY;
        result.probeDistance = estimate.probeDistance;
        result.liftThreshold = estimate.liftThreshold;
        result.lockRadius = estimate.lockRadius;
        result.pelvisDrop = estimate.pelvisDrop;
        return result;
    }

    private static boolean defaultPair(Constraint foot, List<Constraint> authored) {
        if (!defaultAnkle(foot)) {
            return false;
        }
        int side = ankleSide(foot.tip);
        return side >= 0 && authored.stream().anyMatch(c -> c.skin.equals(foot.skin)
                && !c.root.equals(foot.root) && defaultAnkle(c) && ankleSide(c.tip) == 1 - side);
    }

    private static int ankleSide(String path) {
        Matcher match = ANKLE.matcher(path.substring(path.lastIndexOf('/') + 1));
        if (!match.find()) {
            return -1;
        }
        String side = match.group(1) == null ? match.group(2) : match.group(1);
        return Character.toLowerCase(side.charAt(0)) == 'l' ? 0 : 1;
    }

    private static boolean defaultAnkle(Constraint c) {
        return c.space == CharacterRig.Space.GROUND && c.kind == CharacterRig.Kind.TWO_BONE
                && c.enabled && c.groundMode == CharacterRig.GroundMode.AUTO
                && c.parameter.isEmpty() && c.weight == 1 && c.positionWeight == 1
                && c.rotationWeight == 0 && c.polePath.isEmpty() && c.fade == .15f
                && !c.stretch && !c.maintainOffset && c.maxAngle == 180f
                && c.referenceScale == 0 && c.groundReferenceY == 0 && c.soleHeight == .08f
                && c.probeDistance == .5f && c.liftThreshold == .1f && c.lockRadius == 0 && c.pelvisDrop == 0;
    }

    private static Joint uniqueAnkle(Armature armature, String path) {
        Joint found = null;
        for (Joint joint : armature.getJointList()) {
            if (AnimationGraph.jointPath(joint).equals(path)) {
                if (found != null) {
                    return null;
                }
                found = joint;
            }
        }
        return found;
    }

    private static boolean sameRestPose(Joint a, Joint b) {
        while (a != null && b != null) {
            if (!a.getInitialTransform().equals(b.getInitialTransform())) {
                return false;
            }
            a = a.getParent();
            b = b.getParent();
        }
        return a == null && b == null;
    }

    // The FBX importer emits one source spatial track immediately followed by
    // its joint tracks for each mesh. Identical names alone do not imply that
    // two skins in the same animation clip represent one actor.
    private static boolean sharesSource(AnimComposer composer, Joint a, Joint b) {
        boolean shared = false;
        for (AnimClip clip : composer.getEmbeddedAnimClips()) {
            Spatial source = null;
            Spatial first = null;
            Spatial second = null;
            for (AnimTrack<?> track : clip.getTracks()) {
                if (!(track instanceof TransformTrack)) {
                    source = null;
                    continue;
                }
                Object target = ((TransformTrack) track).getTarget();
                if (target instanceof Spatial) {
                    source = (Spatial) target;
                } else if (target == a || target == b) {
                    if (source == null || !Objects.equals(source.getName(), a.getName())) {
                        return false;
                    }
                    if (target == a) {
                        first = source;
                    } else {
                        second = source;
                    }
                }
            }
            if (first != second) {
                return false;
            }
            shared |= first != null;
        }
        return shared;
    }

    /**
     * Generate a pair for a single skin. The rig and current pose are untouched.
     *
     * @param owner the composer spatial
     * @param skin the spatial holding the skinning control
     * @param armature the armature of that control
     * @return detached left and right constraints, in that order
     * @throws IllegalArgumentException if either foot cannot be determined
     */
    public static List<Constraint> create(Spatial owner, Spatial skin, Armature armature) {
        SkinningControl control = skin.getControl(SkinningControl.class);
        if (control == null || control.getArmature() != armature) {
            throw new IllegalArgumentException("Select the armature of the desired skin");
        }
        return detect(owner, skin, armature, false);
    }

    private static List<Constraint> detect(Spatial owner, Spatial skin, Armature armature, boolean optional) {
        Joint[] feet = new Joint[2];
        for (Joint joint : armature.getJointList()) {
            String name = joint.getName();
            if (name == null || HELPER.matcher(name).find()) {
                continue;
            }
            int index = ankleSide(name);
            if (index < 0) {
                continue;
            }
            if (feet[index] != null) {
                throw new IllegalArgumentException("Ambiguous ankles " + feet[index].getName()
                        + " and " + name + ". Select the intended ankle and use + Two Bone");
            }
            feet[index] = joint;
        }
        if (feet[0] == null || feet[1] == null) {
            if (optional) {
                return List.of();
            }
            throw new IllegalArgumentException("Missing " + (feet[0] == null ? "left" : "right")
                    + " ankle. Select each ankle and use + Two Bone");
        }
        Constraint left = ground(owner, skin, feet[0]);
        Constraint right = ground(owner, skin, feet[1]);
        if (left.root.equals(right.root) || left.mid.equals(right.mid)) {
            throw new IllegalArgumentException("Feet must have separate hip and knee joints");
        }
        return List.of(left, right);
    }

    private static Constraint ground(Spatial owner, Spatial skin, Joint tip) {
        Constraint foot = CharacterRig.create(owner, skin, tip, CharacterRig.Kind.TWO_BONE);
        Joint knee = tip.getParent();
        Joint thigh = knee.getParent();
        // Size the probe from the initial pose, even when previewing a lifted foot.
        // Imported bind helper matrices and unskinned mesh bounds may use other units.
        boolean initial = !tip.getInitialTransform().getTranslation().equals(Vector3f.ZERO)
                && !knee.getInitialTransform().getTranslation().equals(Vector3f.ZERO);
        Vector3f ankle = offset(skin, tip, initial);
        Vector3f bend = offset(skin, knee, initial);
        float lower = ankle.distance(bend);
        float upper = bend.distance(offset(skin, thigh, initial));
        float length = upper + lower;
        foot.referenceScale = Math.abs(skin.getWorldScale().y);
        if (!(lower > 0 && upper > 0 && foot.referenceScale > 0 && Float.isFinite(length))) {
            throw new IllegalArgumentException("Check leg lengths and scale at " + tip.getName());
        }
        Joint toe = null;
        for (Joint child : tip.getChildren()) {
            if (child.getName() != null && child.getName().toLowerCase(Locale.ROOT).contains("toe")) {
                toe = child;
                break;
            }
        }
        float sole = ankle.y;
        if (sole < 0 || sole > 0.35f * length) {
            // A hip-relative origin puts both ankles below zero.
            sole = 0.1f * length;
            if (toe != null) {
                float drop = ankle.y - offset(skin, toe, initial).y;
                if (drop > 0 && drop < 0.35f * length) {
                    sole = drop;
                }
            }
        }
        if (toe != null) {
            useToeForStraightLeg(foot, thigh, knee, tip, toe);
        }
        foot.name = tip.getName() + " IK";
        foot.space = CharacterRig.Space.GROUND;
        foot.groundMode = CharacterRig.GroundMode.AUTO;
        foot.rotationWeight = 1f;
        foot.soleHeight = sole;
        foot.groundReferenceY = ankle.y - sole;
        foot.probeDistance = 0.55f * length;
        foot.liftThreshold = 0.16f * length;
        foot.lockRadius = 0.03f * length;
        foot.pelvisDrop = thigh.getParent() == null ? 0f : 0.22f * length;
        return foot;
    }

    // The generic two-bone pole is arbitrary on a straight leg. Use the
    // projected foot direction so that both knees bend toward the toes.
    private static void useToeForStraightLeg(Constraint foot, Joint thigh, Joint knee, Joint ankle, Joint toe) {
        Vector3f hip = thigh.getModelTransform().getTranslation();
        Vector3f mid = knee.getModelTransform().getTranslation();
        Vector3f end = ankle.getModelTransform().getTranslation();
        Vector3f axis = end.subtract(hip).normalizeLocal();
        Vector3f bend = mid.subtract(hip);
        float length = bend.length();
        bend.subtractLocal(axis.mult(axis.dot(bend)));
        if (bend.length() < 0.01f * length) {
            Vector3f forward = toe.getModelTransform().getTranslation().subtract(end);
            forward.subtractLocal(axis.mult(axis.dot(forward)));
            if (forward.length() > 0.001f * length) {
                foot.pole.set(mid).addLocal(forward.normalizeLocal().multLocal(length));
            }
        }
    }

    private static Vector3f offset(Spatial skin, Joint joint, boolean initial) {
        Vector3f result = new Vector3f();
        if (initial) {
            for (Joint current = joint; current != null; current = current.getParent()) {
                current.getInitialTransform().transformVector(result, result);
            }
        } else {
            result.set(joint.getModelTransform().getTranslation());
        }
        result.multLocal(skin.getWorldScale());
        return skin.getWorldRotation().multLocal(result);
    }
}
