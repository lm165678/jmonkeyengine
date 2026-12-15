package com.jme3.bullet;

import com.bulletphysics.collision.dispatch.CollisionWorld.LocalRayResult;
import com.bulletphysics.collision.dispatch.CollisionWorld.RayResultCallback;
import com.bulletphysics.dynamics.DynamicsWorld;
import com.jme3.anim.FootGroundQuery;
import com.jme3.bullet.animation.PhysicsLink;
import com.jme3.bullet.control.KinematicRagdollControl;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.bullet.util.Converter;
import com.jme3.math.Matrix3f;
import com.jme3.math.Ray;
import com.jme3.math.Vector3f;
import com.jme3.scene.Spatial;
import java.util.Objects;
import java.util.function.Predicate;

/**
 * Samples the closest walkable rigid body in a world-space JBullet simulation.
 * The composer's spatial, its parents and descendants are identified through
 * the body's user object and excluded. Ragdoll links, ghosts and bodies without
 * contact response are also ignored. For detached or untagged actor bodies,
 * supply a predicate excluding those bodies. Moving platforms are supported.
 * AUTO falls back to scene collisions on a miss. PHYSICS releases the foot.
 * <p>
 * Bind on the application thread after loading each character. The query is
 * transient and reuses scratch data. Run it during logical update between
 * physics steps, never concurrently with a step or a second query. A destroyed
 * space returns no contact. Replace the binding when replacing the space.
 * <pre>{@code
 * // 第一步：在 SDK 为双脚选择 Physics 并保存角色。在应用中启用 JBullet。
 * BulletAppState physics = new BulletAppState();
 * stateManager.attach(physics);
 * // 第二步：注册地面碰撞体。这里用一个静态平台，顶面位于 Y = 0。
 * PhysicsSpace space = physics.getPhysicsSpace();
 * PhysicsRigidBody floor = new PhysicsRigidBody(
 *         new BoxCollisionShape(new Vector3f(5f, 0.1f, 5f)), 0f);
 * floor.setPhysicsLocation(new Vector3f(0f, -0.1f, 0f));
 * space.add(floor);
 * // 第三步：给实际持有 AnimComposer 的节点绑定查询器，此例为角色根节点。
 * Spatial actor = assetManager.loadModel("Models/Actor.j3o");
 * AnimComposer composer = actor.getControl(AnimComposer.class);
 * composer.setFootGroundQuery(new BulletFootGroundQuery(space));
 * rootNode.attachChild(actor);
 * // 第四步（可选）：只允许脚踩指定平台，可用过滤器替换默认查询。
 * composer.setFootGroundQuery(new BulletFootGroundQuery(space, body -> body == floor));
 * // 第五步：退出场景时解绑，Physics 模式随后释放脚部约束。
 * composer.setFootGroundQuery(null);
 * }</pre>
 */
public final class BulletFootGroundQuery implements FootGroundQuery {
    private final PhysicsSpace space;
    private final javax.vecmath.Vector3f from = new javax.vecmath.Vector3f();
    private final javax.vecmath.Vector3f to = new javax.vecmath.Vector3f();
    private final WalkableHit hit;

    /**
     * Accept all solid platforms subject to the exclusions above.
     * @param space simulation containing the ground
     */
    public BulletFootGroundQuery(PhysicsSpace space) {
        this(space, body -> true);
    }

    /**
     * Restrict the test to selected platforms, for example a collision group.
     * @param space simulation containing the ground
     * @param accepts additional eligibility test, called during the ray cast
     *                and required to leave the scene and physics space untouched
     */
    public BulletFootGroundQuery(PhysicsSpace space, Predicate<PhysicsRigidBody> accepts) {
        this.space = Objects.requireNonNull(space, "space");
        hit = new WalkableHit(Objects.requireNonNull(accepts, "accepts"));
    }

    @Override
    public boolean cast(Spatial owner, Ray ray, Vector3f point, Vector3f normal) {
        DynamicsWorld world = space.getDynamicsWorld();
        float length = ray.getLimit();
        if (world == null || !Float.isFinite(length) || length <= 0f) {
            return false;
        }
        Converter.convert(ray.getOrigin(), from);
        Converter.convert(ray.getDirection(), to);
        to.scaleAdd(length, to, from);
        hit.owner = owner;
        hit.closestHitFraction = 1f;
        try {
            world.rayTest(from, to, hit);
            if (!hit.hasHit()) {
                return false;
            }
            point.set(ray.getDirection()).multLocal(length * hit.closestHitFraction).addLocal(ray.getOrigin());
            normal.set(hit.normal);
            return true;
        } finally {
            hit.owner = null;
            hit.collisionObject = null;
        }
    }

    // Reject invalid triangles before shrinking the ray. A steep face must
    // not hide a walkable surface farther down in the same terrain mesh.
    private static final class WalkableHit extends RayResultCallback {
        private final Predicate<PhysicsRigidBody> accepts;
        private final Matrix3f rotation = new Matrix3f();
        private final Vector3f candidate = new Vector3f();
        private final Vector3f normal = new Vector3f();
        private Spatial owner;

        WalkableHit(Predicate<PhysicsRigidBody> accepts) {
            this.accepts = accepts;
        }

        @Override
        public float addSingleResult(LocalRayResult result, boolean worldNormal) {
            Object object = result.collisionObject.getUserPointer();
            if (!(object instanceof PhysicsRigidBody)
                    || !(result.hitFraction >= 0f && result.hitFraction <= closestHitFraction)) {
                return closestHitFraction;
            }
            PhysicsRigidBody body = (PhysicsRigidBody) object;
            if (!body.isContactResponse() || excluded(body.getUserObject()) || !accepts.test(body)) {
                return closestHitFraction;
            }
            Converter.convert(result.hitNormalLocal, candidate);
            if (!worldNormal) {
                body.getPhysicsRotationMatrix(rotation).multLocal(candidate);
            }
            candidate.normalizeLocal();
            if (!Vector3f.isValidVector(candidate) || candidate.y < 0.25f) {
                return closestHitFraction;
            }
            normal.set(candidate);
            closestHitFraction = result.hitFraction;
            collisionObject = result.collisionObject;
            return closestHitFraction;
        }

        // A saved character can still have the legacy ragdoll's bone links.
        @SuppressWarnings("deprecation")
        private boolean excluded(Object user) {
            if (user instanceof PhysicsLink || user instanceof KinematicRagdollControl.PhysicsBoneLink) {
                return true;
            }
            if (!(user instanceof Spatial)) {
                return false;
            }
            Spatial spatial = (Spatial) user;
            return contains(owner, spatial) || contains(spatial, owner);
        }

        private static boolean contains(Spatial parent, Spatial child) {
            for (Spatial current = child; current != null; current = current.getParent()) {
                if (current == parent) {
                    return true;
                }
            }
            return false;
        }
    }
}
