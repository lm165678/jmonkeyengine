package com.jme3.anim;

import com.jme3.anim.CharacterRig.Constraint;
import com.jme3.collision.CollisionResult;
import com.jme3.collision.CollisionResults;
import com.jme3.math.FastMath;
import com.jme3.math.Quaternion;
import com.jme3.math.Ray;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import com.jme3.scene.Spatial;

/** Contact detection in world units. Only visit the explicitly selected collision subtree. */
final class FootPlacement {
    final Joint pelvis;
    final Transform target = new Transform();
    private final CollisionResults hits = new CollisionResults();
    private final Vector3f anchor = new Vector3f();
    private final Ray ray = new Ray();
    private final Constraint c;
    private final Spatial skin;
    private boolean planted;
    private float correction;

    FootPlacement(Constraint c, Spatial skin, Joint upper) {
        this.c = c;
        this.skin = skin;
        pelvis = upper.getParent();
        if (c.source.isEmpty() || !(c.probeDistance > 0) || !(c.soleHeight >= 0)
                || !(c.liftThreshold >= 0) || !(c.pelvisDrop >= 0) || !(c.lockRadius >= 0)
                || !Float.isFinite(c.probeDistance + c.soleHeight + c.liftThreshold + c.pelvisDrop + c.lockRadius)
                || (c.pelvisDrop > 0 && pelvis == null)) {
            throw new IllegalArgumentException("Invalid ground settings or missing pelvis");
        }
        ray.setDirection(new Vector3f(0, -1, 0));
        ray.setLimit(c.probeDistance * 2);
    }

    boolean sample(Spatial surface, Joint tip, float weight, float tpf) {
        if (surface == null || weight <= 0) {
            planted = false;
            return false;
        }
        Transform pose = tip.getModelTransform();
        Vector3f foot = skin.localToWorld(pose.getTranslation(), null);
        // Reject the swing phase even if a long probe could reach a lower step.
        if (foot.y - skin.getWorldTranslation().y > c.soleHeight + c.liftThreshold) {
            planted = false;
            return false;
        }
        Vector3f probe = foot.clone();
        float dx = foot.x - anchor.x;
        float dz = foot.z - anchor.z;
        if (planted && c.lockRadius > 0 && dx * dx + dz * dz <= c.lockRadius * c.lockRadius) {
            probe.x = anchor.x;
            probe.z = anchor.z;
        } else {
            anchor.set(foot);
        }
        ray.setOrigin(probe.add(0, c.probeDistance - c.soleHeight, 0));
        hits.clear();
        surface.collideWith(ray, hits);
        CollisionResult hit = hits.getClosestCollision();
        if (hit == null || hit.getDistance() > ray.getLimit()) {
            planted = false;
            return false;
        }
        Vector3f normal = hit.getContactNormal();
        if (normal == null || !Vector3f.isValidVector(normal) || normal.y < 0.25f) {
            planted = false;
            return false;
        }
        float delta = hit.getContactPoint().y + c.soleHeight - foot.y;
        float blend = !planted || c.fade == 0 ? 1f : 1 - FastMath.exp(-Math.max(tpf, 0f) / c.fade);
        correction += (delta - correction) * blend;
        probe.y += correction;
        target.setTranslation(skin.worldToLocal(probe, null));
        Vector3f axis = Vector3f.UNIT_Y.cross(normal);
        Quaternion slope = new Quaternion();
        if (axis.lengthSquared() > 1e-10f) {
            slope.fromAngleNormalAxis(FastMath.acos(normal.y), axis.normalizeLocal());
        }
        Quaternion model = skin.getWorldRotation();
        target.setRotation(model.inverse().multLocal(slope).multLocal(model).multLocal(pose.getRotation()));
        planted = true;
        return true;
    }

    float drop() {
        return FastMath.clamp(-correction, 0, c.pelvisDrop);
    }

    void lowerPelvis(float distance) {
        Transform parent = pelvis.getParent() == null ? Transform.IDENTITY : pelvis.getParent().getModelTransform();
        Vector3f world = skin.localToWorld(pelvis.getModelTransform().getTranslation(), null);
        world.y -= distance;
        pelvis.setLocalTranslation(parent.transformInverseVector(skin.worldToLocal(world, null), null));
        pelvis.update();
    }
}
