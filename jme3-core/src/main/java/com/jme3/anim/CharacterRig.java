package com.jme3.anim;

import com.jme3.anim.graph.AnimationGraph;
import com.jme3.export.InputCapsule;
import com.jme3.export.JmeExporter;
import com.jme3.export.JmeImporter;
import com.jme3.export.OutputCapsule;
import com.jme3.export.Savable;
import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import com.jme3.scene.Node;
import com.jme3.scene.Spatial;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * An ordered IK preset. Can be saved by itself with BinaryExporter or embedded
 * in an AnimComposer. Only the definition travels with the model. Bindings,
 * pose history, cached joints and fades belong to the live composer.
 * Edit a detached copy, then install it on the application thread.
 * <pre>
 * // 第一步：在动画编辑器 Rig / IK 中选择末端、创建约束并保存角色。
 * Spatial actor = assetManager.loadModel("Models/Actor.j3o");
 * rootNode.attachChild(actor); // 第二步：下一次逻辑更新自动执行，无需创建 IK 对象。
 * // 第三步（可选）：若道具没有挂在角色的同名槽下，提供独立的实例。
 * AnimComposer composer = actor.getControl(AnimComposer.class); // 选实际的 Composer 节点
 * composer.bindRigTarget("Prop", prop);
 * composer.bindRigTarget("Prop", null); // 解绑，恢复按名称查找
 * // 第四步（可选）：临时停用并恢复。不会改动动画片段。
 * CharacterRig saved = composer.getRig();
 * composer.setRig(null);
 * composer.setRig(saved);
 * </pre>
 * Use one writer per bone when integrating external physics. Switch off the
 * corresponding constraints before handing those joints to a physics control.
 */
public final class CharacterRig implements Savable, Cloneable {
    public enum Kind { TWO_BONE, LOOK_AT, FABRIK }
    public enum Space { MODEL, WORLD, NODE, SLOT, GROUND }

    /**
     * Surface selection for a two-bone ankle in {@link Space#GROUND}.
     * The Foot IK wizard chooses AUTO. Older assets and hand-authored
     * constraints that only supply a path retain CUSTOM_NODE.
     */
    public enum GroundMode {
        /** Try the composer's physics query first, then scene collision on a miss. */
        AUTO,
        /** Only terrain surfaces, even below bridge or building meshes. */
        TERRAIN,
        /** Nearest walkable scene mesh or terrain outside this actor. */
        SCENE_COLLISION,
        /** Only the runtime query supplied by AnimComposer.setFootGroundQuery. */
        PHYSICS,
        /** Resolve source relative to the composer and query just that subtree. */
        CUSTOM_NODE
    }

    /** In execution order. An empty list turns off the solver. */
    public List<Constraint> constraints = new ArrayList<>();

    /**
     * Authoring values. Joint paths use AnimationGraph.jointPath, skin and
     * node paths start at the composer. MODEL means the skin's model space.
     * NODE uses a relative spatial path. SLOT looks for a bound instance or a
     * uniquely named descendant. marker is an optional path below that instance.
     * Target and orientation are local to the selected space, pole is always
     * in model space unless polePath selects a node-relative offset.
     * Look-at rotates the tip's local axis. No stretch by default.
     * GROUND casts down the world Y axis. Only CUSTOM_NODE requires a source.
     * Distances are in world units at the authored scale. The optional
     * pelvis adjustment lowers the parent of the upper leg once for both feet.
     * For legacy manual ground chains (referenceScale = 0), the solver also
     * drives matching sibling skins animated by the same imported FBX source
     * track. Explicit ankle constraints on a sibling, even disabled ones,
     * override this fallback. When adding these missing chains, the solver sizes
     * untouched Auto pairs from the rest pose as in the Foot IK wizard. Adjust
     * either ankle's ground settings to retain manual distances for both feet.
     * This does not edit the preset. Use {@link FootIkSetup#calibrateLegacyPairs}
     * when upgrading a draft explicitly. Generated pairs use their authored skins.
     * <pre>
     * // 第一步：在 Rig / IK 点 + Foot IK 并保存 J3O，加载后挂到地形所在场景。
     * // 第二步：若希望穿过桥面只检测地形，在应用更新线程修改角色的约束副本。
     * CharacterRig rig = composer.getRig();
     * for (Constraint foot : rig.constraints) {
     *     if (foot.space == Space.GROUND) {
     *         foot.groundMode = GroundMode.TERRAIN;
     *         foot.rotationWeight = 1f;
     *         // 第三步：恢复自动检测时改用 AUTO，指定地面时用 CUSTOM_NODE 并设置 source。
     *     }
     * }
     * composer.setRig(rig);
     * </pre>
     */
    public static final class Constraint implements Savable, Cloneable {
        public String name = "IK";
        public Kind kind = Kind.TWO_BONE;
        public boolean enabled = true;
        public String skin = ".";
        public String skeleton = "";
        public String root = "";
        public String mid = "";
        public String tip = "";
        public Space space = Space.MODEL;
        public GroundMode groundMode = GroundMode.CUSTOM_NODE;
        public String source = "";
        public String marker = "";
        public Vector3f target = new Vector3f();
        public Quaternion orientation = new Quaternion();
        public Vector3f pole = new Vector3f(0, 0, 1);
        public String polePath = "";
        public Vector3f axis = new Vector3f(0, 0, 1);
        public String parameter = "";
        public float weight = 1;
        public float positionWeight = 1;
        public float rotationWeight;
        public float fade = 0.15f;
        public float maxAngle = 180;
        public boolean maintainOffset;
        public boolean stretch;
        public float soleHeight = 0.08f;
        public float probeDistance = 0.5f;
        public float liftThreshold = 0.1f;
        public float lockRadius;
        public float pelvisDrop;
        /** Authored absolute skin Y scale. Zero keeps fixed world units unless a split pair is calibrated. */
        public float referenceScale;
        /** Rest sole plane relative to the skin origin, used only for swing detection. */
        public float groundReferenceY;

        @Override
        public Constraint clone() {
            try {
                Constraint copy = (Constraint) super.clone();
                copy.target = target.clone();
                copy.orientation = orientation.clone();
                copy.pole = pole.clone();
                copy.axis = axis.clone();
                return copy;
            } catch (CloneNotSupportedException impossible) {
                throw new AssertionError(impossible);
            }
        }

        @Override
        public void write(JmeExporter exporter) throws IOException {
            OutputCapsule out = exporter.getCapsule(this);
            out.write(name, "name", "IK");
            out.write(kind, "kind", Kind.TWO_BONE);
            out.write(enabled, "enabled", true);
            out.write(skin, "skin", ".");
            out.write(skeleton, "skeleton", "");
            out.write(root, "root", "");
            out.write(mid, "mid", "");
            out.write(tip, "tip", "");
            out.write(space, "space", Space.MODEL);
            out.write(groundMode, "groundMode", GroundMode.CUSTOM_NODE);
            out.write(referenceScale, "referenceScale", 0f);
            out.write(groundReferenceY, "groundReferenceY", 0f);
            out.write(source, "source", "");
            out.write(marker, "marker", "");
            out.write(target, "target", null);
            out.write(orientation, "orientation", null);
            out.write(pole, "pole", null);
            out.write(polePath, "polePath", "");
            out.write(axis, "axis", null);
            out.write(parameter, "parameter", "");
            out.write(weight, "weight", 1f);
            out.write(positionWeight, "positionWeight", 1f);
            out.write(rotationWeight, "rotationWeight", 0f);
            out.write(fade, "fade", 0.15f);
            out.write(maxAngle, "maxAngle", 180f);
            out.write(maintainOffset, "maintainOffset", false);
            out.write(stretch, "stretch", false);
            out.write(soleHeight, "soleHeight", 0.08f);
            out.write(probeDistance, "probeDistance", 0.5f);
            out.write(liftThreshold, "liftThreshold", 0.1f);
            out.write(lockRadius, "lockRadius", 0f);
            out.write(pelvisDrop, "pelvisDrop", 0f);
        }

        @Override
        public void read(JmeImporter importer) throws IOException {
            InputCapsule in = importer.getCapsule(this);
            name = in.readString("name", "IK");
            kind = in.readEnum("kind", Kind.class, Kind.TWO_BONE);
            enabled = in.readBoolean("enabled", true);
            skin = in.readString("skin", ".");
            skeleton = in.readString("skeleton", "");
            root = in.readString("root", "");
            mid = in.readString("mid", "");
            tip = in.readString("tip", "");
            space = in.readEnum("space", Space.class, Space.MODEL);
            groundMode = in.readEnum("groundMode", GroundMode.class, GroundMode.CUSTOM_NODE);
            referenceScale = in.readFloat("referenceScale", 0f);
            groundReferenceY = in.readFloat("groundReferenceY", 0f);
            source = in.readString("source", "");
            marker = in.readString("marker", "");
            target = (Vector3f) in.readSavable("target", new Vector3f());
            orientation = (Quaternion) in.readSavable("orientation", new Quaternion());
            pole = (Vector3f) in.readSavable("pole", new Vector3f(0, 0, 1));
            polePath = in.readString("polePath", "");
            axis = (Vector3f) in.readSavable("axis", new Vector3f(0, 0, 1));
            parameter = in.readString("parameter", "");
            weight = in.readFloat("weight", 1);
            positionWeight = in.readFloat("positionWeight", 1);
            rotationWeight = in.readFloat("rotationWeight", 0);
            fade = in.readFloat("fade", 0.15f);
            maxAngle = in.readFloat("maxAngle", 180);
            maintainOffset = in.readBoolean("maintainOffset", false);
            stretch = in.readBoolean("stretch", false);
            soleHeight = in.readFloat("soleHeight", 0.08f);
            probeDistance = in.readFloat("probeDistance", 0.5f);
            liftThreshold = in.readFloat("liftThreshold", 0.1f);
            lockRadius = in.readFloat("lockRadius", 0f);
            pelvisDrop = in.readFloat("pelvisDrop", 0f);
        }
    }

    /** Create a neutral constraint from the current, updated pose. */
    public static Constraint create(Spatial owner, Spatial skin, Joint tip, Kind kind) {
        Constraint c = new Constraint();
        c.kind = kind;
        c.skin = path(owner, skin);
        Armature armature = skin.getControl(SkinningControl.class).getArmature();
        c.skeleton = signature(armature);
        c.tip = AnimationGraph.jointPath(tip);
        c.name = tip.getName() + " " + kind;
        c.root = c.tip;
        Transform pose = tip.getModelTransform();
        c.target.set(pose.getTranslation());
        c.orientation.set(pose.getRotation());
        if (kind == Kind.LOOK_AT) {
            float distance = tip.getParent() == null ? 1f
                    : Math.max(0.01f, tip.getLocalTranslation().length());
            c.target.addLocal(c.orientation.mult(c.axis).multLocal(distance));
        } else {
            Joint mid = tip.getParent();
            if (mid == null || mid.getParent() == null) {
                throw new IllegalArgumentException("Select an end joint with two parents");
            }
            c.mid = AnimationGraph.jointPath(mid);
            c.root = AnimationGraph.jointPath(mid.getParent());
            c.pole.set(suggestPole(mid, tip));
        }
        return c;
    }

    /** Project the elbow away from the limb axis, with a stable straight-limb fallback. */
    public static Vector3f suggestPole(Joint mid, Joint tip) {
        Vector3f start = mid.getParent().getModelTransform().getTranslation();
        Vector3f elbow = mid.getModelTransform().getTranslation();
        Vector3f axis = tip.getModelTransform().getTranslation().subtract(start).normalizeLocal();
        return elbow.add(RigSolver.perpendicular(axis, elbow.subtract(start)).multLocal(elbow.distance(start)));
    }

    /** Match topology independently of import order. */
    static String signature(Armature armature) {
        List<String> paths = new ArrayList<>();
        for (Joint joint : armature.getJointList()) {
            paths.add(AnimationGraph.jointPath(joint));
        }
        java.util.Collections.sort(paths);
        return paths.size() + "-" + Integer.toHexString(paths.hashCode());
    }

    /** Relative path, including parent steps for other objects in a scene. */
    public static String path(Spatial owner, Spatial object) {
        String prefix = "";
        for (Spatial base = owner; base != null; base = base.getParent()) {
            String suffix = AnimationGraph.nodePath(base, object);
            if (suffix != null) {
                // A single unnamed first child has an empty graph path. Keep
                // it distinct from a blank offset relative to the owner.
                return prefix + (suffix.isEmpty() ? ":0" : suffix);
            }
            prefix += "../";
        }
        throw new IllegalArgumentException("Target belongs to another scene");
    }

    /** Resolve an escaped path without fuzzy bone or asset name matching. */
    public static Spatial resolve(Spatial base, String path) {
        if (path.isEmpty() || ".".equals(path)) {
            return base;
        }
        for (String part : path.split("/", -1)) {
            if (base == null) {
                return null;
            }
            if ("..".equals(part)) {
                base = base.getParent();
            } else if (!".".equals(part)) {
                if (!(base instanceof Node)) {
                    return null;
                }
                int colon = part.lastIndexOf(':');
                int ordinal = 0;
                String name = part;
                if (colon >= 0) {
                    try {
                        ordinal = Integer.parseInt(part.substring(colon + 1));
                        name = part.substring(0, colon);
                    } catch (NumberFormatException ignored) {
                        // Plain names, for example user-entered slot markers with a colon.
                    }
                }
                name = name.replace("%3A", ":").replace("%2E", ".").replace("%2F", "/").replace("%25", "%");
                Spatial found = null;
                for (Spatial child : ((Node) base).getChildren()) {
                    if (name.equals(child.getName() == null ? "" : child.getName()) && ordinal-- == 0) {
                        found = child;
                        break;
                    }
                }
                base = found;
            }
        }
        return base;
    }

    /** Resolve an attachment or runtime slot. Missing or ambiguous slots are inactive. */
    public static Spatial attachment(Spatial owner, Constraint c, Spatial binding) {
        if (c.space == Space.NODE || (c.space == Space.GROUND && c.groundMode == GroundMode.CUSTOM_NODE)) {
            return resolve(owner, c.source);
        }
        if (c.space != Space.SLOT || c.source.isEmpty()) {
            return null;
        }
        if (binding == null) {
            Spatial[] match = new Spatial[1];
            int[] count = new int[1];
            owner.depthFirstTraversal(node -> {
                if (c.source.equals(node.getName())) {
                    match[0] = node;
                    count[0]++;
                }
            });
            binding = count[0] == 1 ? match[0] : null;
        }
        return resolve(binding, c.marker);
    }

    /** World frame for the target offset. Null means the attachment is unavailable. */
    public static Transform frame(Spatial skin, Constraint c, Spatial attachment) {
        switch (c.space) {
            case MODEL:
                return skin.getWorldTransform();
            case WORLD:
                return Transform.IDENTITY;
            case GROUND:
                return null;
            default:
                return attachment == null ? null : attachment.getWorldTransform();
        }
    }

    /** Validate the ordered chains, dependencies and optional graph parameters before saving. */
    public void validate(Spatial owner, List<AnimationGraph.Parameter> parameters) {
        Set<String> names = new HashSet<>();
        for (Constraint c : constraints) {
            if (c.name.trim().isEmpty() || !names.add(c.name)) {
                throw new IllegalArgumentException("Empty or duplicate IK name: " + c.name);
            }
            if (!c.parameter.isEmpty() && parameters.stream().noneMatch(p ->
                    p.name.equals(c.parameter) && p.type != AnimationGraph.Type.TRIGGER)) {
                throw new IllegalArgumentException(c.name + " requires a Boolean or Float: " + c.parameter);
            }
        }
        new RigSolver(owner, this).validate();
    }

    @Override
    public CharacterRig clone() {
        CharacterRig copy = new CharacterRig();
        for (Constraint c : constraints) {
            copy.constraints.add(c.clone());
        }
        return copy;
    }

    @Override
    public void write(JmeExporter exporter) throws IOException {
        exporter.getCapsule(this).writeSavableArrayList(new ArrayList<>(constraints), "constraints", null);
    }

    @Override
    @SuppressWarnings("unchecked")
    public void read(JmeImporter importer) throws IOException {
        constraints = importer.getCapsule(this).readSavableArrayList("constraints", new ArrayList<>());
    }
}
