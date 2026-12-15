package com.jme3.anim;

import com.jme3.anim.CharacterRig.Constraint;
import com.jme3.anim.CharacterRig.GroundMode;
import com.jme3.anim.CharacterRig.Kind;
import com.jme3.anim.CharacterRig.Space;
import com.jme3.anim.graph.AnimationGraph;
import com.jme3.anim.graph.AnimationGraphPlayer;
import com.jme3.math.FastMath;
import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import com.jme3.scene.Spatial;
import com.jme3.util.clone.Cloner;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;

/** Per-composer post-pose solver. Never shared with clones or written to J3O. */
final class RigSolver {
    private static final float EPS = 1e-6f;
    private static final Logger LOG = Logger.getLogger(RigSolver.class.getName());
    private final Spatial owner;
    private final List<Chain> chains = new ArrayList<>();
    private final Set<Armature> armatures = new LinkedHashSet<>();
    private final Map<Joint, Pose> poses = new IdentityHashMap<>();
    private final Map<Joint, Chain> hips = new IdentityHashMap<>();
    private final List<Chain> feet = new ArrayList<>();
    private boolean usesPhysics;
    private boolean applied;
    private String issue;
    private String currentIssue;

    String getIssue() {
        return currentIssue;
    }

    private void report(Chain chain, String reason) {
        if (currentIssue == null) {
            if (!reason.equals(chain.reason)) {
                chain.reason = reason;
                chain.warning = chain.c.name + ": " + reason;
            }
            currentIssue = chain.warning;
        }
    }

    RigSolver(Spatial owner, CharacterRig rig) {
        this.owner = owner;
        Map<String, FootPlacement> probes = new HashMap<>();
        for (Constraint c : FootIkSetup.solverConstraints(owner, rig.constraints)) {
            try {
                Chain chain = new Chain(owner, c);
                chains.add(chain);
                armatures.add(chain.armature);
                for (Joint joint : chain.joints) {
                    poses.computeIfAbsent(joint, ignored -> new Pose());
                }
                if (chain.foot != null) {
                    feet.add(chain);
                    if (c.enabled && (c.groundMode == GroundMode.PHYSICS || c.groundMode == GroundMode.AUTO)) {
                        usesPhysics = true;
                    }
                    if (c.groundMode != GroundMode.CUSTOM_NODE) {
                        chain.foot.sharedProbe = probes.putIfAbsent(c.tip, chain.foot);
                    }
                    if (c.pelvisDrop > 0) {
                        poses.computeIfAbsent(chain.foot.pelvis, ignored -> new Pose());
                    }
                }
            } catch (IllegalArgumentException ex) {
                issue = c.name + ": " + ex.getMessage();
                LOG.warning(issue);
            }
        }
    }

    void validate() {
        if (issue != null) {
            throw new IllegalArgumentException(issue);
        }
        for (Chain chain : chains) {
            Constraint c = chain.c;
            Spatial target = CharacterRig.attachment(owner, c, null);
            if (c.space == Space.NODE && target == null) {
                throw new IllegalArgumentException(c.name + ": target not found: " + c.source);
            }
            if (c.space == Space.GROUND && containsActor(target)) {
                throw new IllegalArgumentException(c.name + ": select a separate ground branch");
            }
            Spatial hint = c.polePath.isEmpty() ? null : CharacterRig.resolve(owner, c.polePath);
            if (!c.polePath.isEmpty() && hint == null) {
                throw new IllegalArgumentException(c.name + ": pole not found: " + c.polePath);
            }
            if (dependsOnLater(chain, target) || dependsOnLater(chain, hint)) {
                throw new IllegalArgumentException(c.name + ": target depends on this or a later IK chain");
            }
        }
    }

    private boolean containsActor(Spatial target) {
        for (Spatial node = owner; node != null; node = node.getParent()) {
            if (node == target) {
                return true;
            }
        }
        return false;
    }

    // A target attached to a joint must be read after the last writer of that joint.
    private boolean dependsOnLater(Chain current, Spatial target) {
        for (Spatial node = target; node != null; node = node.getParent()) {
            Object bone = node.getUserData("AttachedBone");
            if (!(bone instanceof Joint)) {
                continue;
            }
            for (int i = chains.indexOf(current); i < chains.size(); i++) {
                Chain writer = chains.get(i);
                if (!writer.c.enabled) {
                    continue;
                }
                for (Joint parent = (Joint) bone; parent != null; parent = parent.getParent()) {
                    if (parent == writer.joints[0]) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static final class Pose {
        final Transform before = new Transform();
        final Transform after = new Transform();

        void restore(Joint joint) {
            // Respect edits made by another controller between logical updates.
            if (joint.getLocalRotation().equals(after.getRotation())) {
                joint.setLocalRotation(before.getRotation());
            }
            if (joint.getLocalTranslation().equals(after.getTranslation())) {
                joint.setLocalTranslation(before.getTranslation());
            }
        }
    }

    // In particular, untracked or paused joints must never accumulate partial IK.
    void restore() {
        if (applied) {
            poses.forEach((joint, pose) -> pose.restore(joint));
            applied = false;
        }
    }

    void restoreClone(Cloner cloner) {
        if (applied) {
            poses.forEach((joint, pose) -> pose.restore(cloner.clone(joint)));
        }
    }

    void solve(float tpf, AnimationGraphPlayer player, Map<String, Spatial> bindings,
            FootGroundQuery physics) {
        currentIssue = issue;
        for (Armature armature : armatures) {
            armature.update();
        }
        poses.forEach((joint, pose) -> pose.before.set(joint.getLocalTransform()));
        // Sample both feet against the same animated pose. Apply the greater of
        // their drops only once, before solving either leg or the upper body.
        if (!feet.isEmpty()) {
            if (usesPhysics && physics == null) {
                physics = inheritedQuery();
            }
            hips.clear();
            for (Chain chain : feet) {
                float weight = chain.c.enabled ? chain.weight(player) : 0f;
                Spatial surface = null;
                if (weight > 0 && chain.c.groundMode == GroundMode.CUSTOM_NODE) {
                    surface = CharacterRig.attachment(owner, chain.c, null);
                    if (surface == null || containsActor(surface) || dependsOnLater(chain, surface)) {
                        report(chain, "Choose a separate ground branch");
                        weight = 0;
                    }
                } else if (weight > 0 && chain.c.groundMode == GroundMode.PHYSICS && physics == null) {
                    report(chain, "Physics ground requires AnimComposer.setFootGroundQuery");
                    weight = 0;
                }
                chain.contact = chain.foot.sample(surface, physics, chain.tip, weight, tpf);
                chain.fade(chain.contact ? weight : 0f, tpf);
                if (chain.contact) {
                    chain.drop = chain.foot.drop();
                }
                if (chain.drop > 0 && chain.influence > 0) {
                    hips.merge(chain.foot.pelvis, chain, (a, b) -> a.lowering() > b.lowering() ? a : b);
                }
            }
            for (Chain chain : hips.values()) {
                chain.foot.lowerPelvis(chain.lowering());
            }
        }
        for (Chain chain : chains) {
            Constraint c = chain.c;
            if (!c.enabled) {
                continue;
            }
            chain.pole.set(c.pole);
            if (!c.polePath.isEmpty()) {
                Spatial hint = CharacterRig.resolve(owner, c.polePath);
                if (hint == null || dependsOnLater(chain, hint)) {
                    report(chain, hint == null ? "Pole node missing" : "Pole depends on this or a later chain");
                    continue;
                }
                chain.skin.worldToLocal(hint.localToWorld(c.pole, null), chain.pole);
            }
            if (chain.foot != null) {
                if (chain.contact) {
                    chain.goal.set(chain.foot.target.getTranslation());
                    chain.orientation.set(chain.foot.target.getRotation());
                }
                chain.solve();
                continue;
            }
            Spatial target = CharacterRig.attachment(owner, c, bindings.get(c.source));
            boolean cycle = dependsOnLater(chain, target);
            if (cycle && !chain.cycle) {
                LOG.warning(c.name + ": ignored cyclic IK attachment or incorrect chain order");
            }
            chain.cycle = cycle;
            Transform frame = cycle ? null : CharacterRig.frame(chain.skin, c, target);
            if (cycle) {
                report(chain, "Target depends on this or a later IK chain. Change the attachment or solve order");
            } else if (frame == null) {
                report(chain, c.space == Space.SLOT ? "Waiting for slot or marker. Check Preview prop and Marker path"
                        : "Target node missing");
            }
            chain.prepare(frame, chain.weight(player), tpf);
            chain.solve();
        }
        poses.forEach((joint, pose) -> pose.after.set(joint.getLocalTransform()));
        applied = true;
    }

    // Resolve once per pose so a linked actor follows scene and physics-world changes.
    private FootGroundQuery inheritedQuery() {
        for (Spatial node = owner; node != null; node = node.getParent()) {
            for (int i = 0; i < node.getNumControls(); i++) {
                if (node.getControl(i) instanceof FootGroundQuery) {
                    return (FootGroundQuery) node.getControl(i);
                }
            }
        }
        return null;
    }

    private static Joint find(Armature armature, String path) {
        Joint found = null;
        for (Joint joint : armature.getJointList()) {
            if (AnimationGraph.jointPath(joint).equals(path)) {
                if (found != null) {
                    throw new IllegalArgumentException("Ambiguous joint " + path);
                }
                found = joint;
            }
        }
        if (found == null) {
            throw new IllegalArgumentException("Missing joint " + path);
        }
        return found;
    }

    static Vector3f perpendicular(Vector3f axis, Vector3f hint) {
        Vector3f result = hint.subtract(axis.mult(axis.dot(hint)));
        if (result.lengthSquared() < EPS * EPS) {
            result = axis.cross(Math.abs(axis.y) < 0.9f ? Vector3f.UNIT_Y : Vector3f.UNIT_Z);
        }
        return result.normalizeLocal();
    }

    private static Vector3f point(Joint joint) {
        return joint.getModelTransform().getTranslation();
    }

    private static Quaternion rotation(Joint joint) {
        return joint.getModelTransform().getRotation();
    }

    private static void rotate(Joint joint, Quaternion desired, float weight) {
        if (joint.getParent() != null) {
            desired = rotation(joint.getParent()).inverse().mult(desired);
        }
        Quaternion next = new Quaternion();
        next.slerp(joint.getLocalRotation(), desired, weight);
        joint.setLocalRotation(next.normalizeLocal());
        // Also refresh attachment nodes before any later constraint reads them.
        joint.update();
    }

    private static void aim(Joint joint, Vector3f from, Vector3f to, float weight, float maxAngle) {
        if (weight <= 0 || from.lengthSquared() < EPS * EPS || to.lengthSquared() < EPS * EPS) {
            return;
        }
        from.normalizeLocal();
        to.normalizeLocal();
        Vector3f axis = from.cross(to);
        float dot = FastMath.clamp(from.dot(to), -1, 1);
        float length = axis.length();
        if (length < EPS) {
            if (dot > 0) {
                return;
            }
            axis = perpendicular(from, Vector3f.UNIT_Y);
        } else {
            axis.divideLocal(length);
        }
        float angle = Math.min(FastMath.atan2(length, dot), maxAngle * FastMath.DEG_TO_RAD);
        Quaternion delta = new Quaternion().fromAngleNormalAxis(angle * weight, axis);
        rotate(joint, delta.mult(rotation(joint)), 1f);
    }

    private static final class Chain {
        final Constraint c;
        final Spatial skin;
        final Armature armature;
        final Joint[] joints;
        final Joint tip;
        final Vector3f goal = new Vector3f();
        final Vector3f pole = new Vector3f();
        final Quaternion orientation = new Quaternion();
        final Transform offset = new Transform();
        final Vector3f[] points;
        final float[] lengths;
        final FootPlacement foot;
        boolean contact;
        float drop;
        float influence;
        boolean active;
        boolean cycle;
        boolean initialized;
        String reason;
        String warning;

        Chain(Spatial owner, Constraint c) {
            this.c = c;
            skin = CharacterRig.resolve(owner, c.skin);
            SkinningControl control = skin == null ? null : skin.getControl(SkinningControl.class);
            if (control == null) {
                throw new IllegalArgumentException("Missing armature " + c.skin);
            }
            armature = control.getArmature();
            if (!c.skeleton.isEmpty() && !c.skeleton.equals(CharacterRig.signature(armature))) {
                throw new IllegalArgumentException("Skeleton changed, rebind the chain");
            }
            if (!Vector3f.isValidVector(c.target) || !Vector3f.isValidVector(c.pole)
                    || !Vector3f.isValidVector(c.axis) || c.axis.lengthSquared() < EPS * EPS
                    || !Quaternion.isValidQuaternion(c.orientation) || c.orientation.norm() < EPS
                    || !(c.fade >= 0 && Float.isFinite(c.fade))
                    || !(c.maxAngle >= 0 && c.maxAngle <= 180)
                    || !(c.weight >= 0 && c.weight <= 1)
                    || !(c.positionWeight >= 0 && c.positionWeight <= 1)
                    || !(c.rotationWeight >= 0 && c.rotationWeight <= 1)
                    || ((c.space == Space.NODE || c.space == Space.SLOT) && c.source.trim().isEmpty())) {
                throw new IllegalArgumentException("Check IK target, axis, weights and fade");
            }
            tip = find(armature, c.tip);
            Joint root = c.kind == Kind.LOOK_AT ? tip : find(armature, c.root);
            List<Joint> path = new ArrayList<>();
            for (Joint joint = tip; joint != null; joint = joint.getParent()) {
                path.add(joint);
                if (joint == root) {
                    break;
                }
            }
            Collections.reverse(path);
            joints = path.toArray(new Joint[0]);
            if (joints[0] != root || (c.kind == Kind.FABRIK && joints.length < 2)
                    || (c.space == Space.GROUND && c.kind != Kind.TWO_BONE)
                    || (c.kind == Kind.TWO_BONE && (joints.length != 3 || joints[1] != find(armature, c.mid)))) {
                throw new IllegalArgumentException("Invalid chain from " + c.root + " to " + c.tip);
            }
            foot = c.space == Space.GROUND ? new FootPlacement(c, owner, skin, root) : null;
            points = new Vector3f[joints.length];
            lengths = new float[joints.length - 1];
            for (int i = 0; i < points.length; i++) {
                points[i] = new Vector3f();
            }
        }

        float lowering() {
            return drop * influence * c.positionWeight;
        }

        float weight(AnimationGraphPlayer player) {
            if (c.parameter.isEmpty()) {
                return c.weight;
            }
            return player == null ? 0f : c.weight * player.getParameterWeight(c.parameter);
        }

        void prepare(Transform frame, float weight, float tpf) {
            if (frame == null) {
                weight = 0f;
            }
            if (frame != null && weight > 0) {
                Vector3f position = skin.worldToLocal(frame.transformVector(c.target, null), null);
                Quaternion rotation = skin.getWorldRotation().inverse().mult(frame.getRotation())
                        .multLocal(c.orientation).normalizeLocal();
                if (!Vector3f.isValidVector(position) || !Quaternion.isValidQuaternion(rotation)) {
                    fade(0, tpf);
                    return;
                }
                if (c.maintainOffset) {
                    if (!active) {
                        Quaternion inverse = rotation.inverse();
                        offset.setTranslation(inverse.mult(point(tip).subtract(position)));
                        offset.setRotation(inverse.mult(rotation(tip)));
                    }
                    position.addLocal(rotation.mult(offset.getTranslation()));
                    rotation.multLocal(offset.getRotation());
                }
                goal.set(position);
                orientation.set(rotation);
                active = true;
            }
            fade(weight, tpf);
        }

        void fade(float weight, float tpf) {
            float step = c.fade == 0 ? 1f : Math.max(0, tpf / c.fade);
            influence = !initialized ? weight : influence + FastMath.clamp(weight - influence, -step, step);
            initialized = true;
        }

        void solve() {
            if (influence <= 0) {
                influence = 0;
                active = false;
                return;
            }
            float blend = influence * c.positionWeight;
            if (c.kind == Kind.LOOK_AT) {
                aim(tip, rotation(tip).mult(c.axis), goal.subtract(point(tip)), blend, c.maxAngle);
                return;
            }
            if (blend > 0) {
                float reach = 0;
                for (int i = 0; i < lengths.length; i++) {
                    lengths[i] = point(joints[i]).distance(point(joints[i + 1]));
                    if (lengths[i] < EPS) {
                        return;
                    }
                    reach += lengths[i];
                }
                float distance = point(joints[0]).distance(goal);
                if (c.stretch && distance > reach) {
                    float scale = 1 + blend * (distance / reach - 1);
                    for (int i = 1; i < joints.length; i++) {
                        joints[i].setLocalTranslation(joints[i].getLocalTranslation().mult(scale));
                        lengths[i - 1] *= scale;
                    }
                    joints[0].update();
                }
                if (c.kind == Kind.TWO_BONE) {
                    twoBone(blend);
                } else {
                    fabrik(blend);
                }
            }
            if (c.rotationWeight > 0) {
                rotate(tip, orientation.clone(), influence * c.rotationWeight);
            }
        }

        void twoBone(float blend) {
            Joint root = joints[0];
            Joint mid = joints[1];
            Vector3f start = point(root);
            Vector3f axis = goal.subtract(start);
            float distance = axis.length();
            if (distance < EPS) {
                axis.set(point(tip)).subtractLocal(start);
                if (axis.lengthSquared() < EPS * EPS) {
                    axis.set(Vector3f.UNIT_X);
                }
            }
            axis.normalizeLocal();
            float a = lengths[0];
            float b = lengths[1];
            float d = FastMath.clamp(distance, Math.max(EPS, Math.abs(a - b)), a + b);
            float along = (d * d + (a - b) * (a + b)) / (2 * d);
            float height = FastMath.sqrt(Math.max(0f, a * a - along * along));
            Vector3f bend = perpendicular(axis, pole.subtract(start));
            Vector3f upper = axis.mult(along).addLocal(bend.multLocal(height));
            Vector3f lower = axis.mult(d).subtractLocal(upper);
            aim(root, point(mid).subtract(start), upper, blend, 180);
            aim(mid, point(tip).subtract(point(mid)), lower, blend, 180);
        }

        void fabrik(float blend) {
            for (int i = 0; i < joints.length; i++) {
                points[i].set(point(joints[i]));
            }
            int last = points.length - 1;
            // Break the collinear singularity on a straight, folded-back reach.
            Vector3f direction = goal.subtract(points[0]);
            if (last > 1 && direction.length() < points[last].distance(points[0])
                    && direction.cross(points[1].subtract(points[0])).lengthSquared() < EPS * EPS) {
                points[1].addLocal(perpendicular(direction.normalizeLocal(), pole.subtract(points[0]))
                        .multLocal(0.1f * lengths[0]));
            }
            for (int iteration = 0; iteration < 16; iteration++) {
                points[last].set(goal);
                for (int i = last - 1; i >= 0; i--) {
                    project(points[i], points[i + 1], lengths[i]);
                }
                points[0].set(point(joints[0]));
                for (int i = 1; i <= last; i++) {
                    project(points[i], points[i - 1], lengths[i - 1]);
                }
                if (points[last].distanceSquared(goal) < EPS * EPS) {
                    break;
                }
            }
            // Rotating each bend around its neighbors preserves both adjacent
            // lengths and the solved end point while honoring the pole.
            for (int i = 1; i < last; i++) {
                Vector3f axis = points[i + 1].subtract(points[i - 1]);
                if (axis.lengthSquared() < EPS * EPS) {
                    continue;
                }
                axis.normalizeLocal();
                Vector3f center = axis.mult(axis.dot(points[i].subtract(points[i - 1]))).addLocal(points[i - 1]);
                Vector3f bend = pole.subtract(center);
                bend.subtractLocal(axis.mult(bend.dot(axis)));
                if (bend.lengthSquared() > EPS * EPS) {
                    points[i].set(bend.normalizeLocal().multLocal(points[i].distance(center)).addLocal(center));
                }
            }
            for (int i = 0; i < last; i++) {
                aim(joints[i], point(joints[i + 1]).subtract(point(joints[i])),
                        points[i + 1].subtract(points[i]), blend, 180);
            }
        }

        private void project(Vector3f end, Vector3f anchor, float length) {
            end.subtractLocal(anchor);
            if (end.lengthSquared() < EPS * EPS) {
                end.set(Vector3f.UNIT_X);
            }
            end.normalizeLocal().multLocal(length).addLocal(anchor);
        }
    }
}
