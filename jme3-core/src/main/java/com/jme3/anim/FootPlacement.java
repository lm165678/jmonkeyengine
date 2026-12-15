package com.jme3.anim;

import com.jme3.anim.CharacterRig.Constraint;
import com.jme3.anim.CharacterRig.GroundMode;
import com.jme3.bounding.BoundingVolume;
import com.jme3.collision.CollisionResult;
import com.jme3.collision.CollisionResults;
import com.jme3.collision.TerrainSurface;
import com.jme3.math.FastMath;
import com.jme3.math.Quaternion;
import com.jme3.math.Ray;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import com.jme3.renderer.queue.RenderQueue.Bucket;
import com.jme3.scene.Geometry;
import com.jme3.scene.Node;
import com.jme3.scene.Spatial;

/** Per-ankle state. Probe the animated pose before either leg moves the pelvis. */
final class FootPlacement {
    final Joint pelvis;
    final Transform target = new Transform();
    FootPlacement sharedProbe;
    private boolean queried;
    private boolean hasHit;
    private final CollisionResults hits = new CollisionResults();
    private final Vector3f anchor = new Vector3f();
    private final Vector3f foot = new Vector3f();
    private final Vector3f probe = new Vector3f();
    private final Vector3f point = new Vector3f();
    private final Vector3f normal = new Vector3f();
    private final Ray ray = new Ray();
    private final Constraint c;
    private final Spatial owner;
    private final Spatial skin;
    private boolean planted;
    private float correction;
    private float groundHeight;
    private float scale = 1f;

    FootPlacement(Constraint c, Spatial owner, Spatial skin, Joint upper) {
        this.c = c;
        this.owner = owner;
        this.skin = skin;
        pelvis = upper.getParent();
        if (c.groundMode == null || (c.groundMode == GroundMode.CUSTOM_NODE && c.source.trim().isEmpty())
                || !(c.referenceScale >= 0) || !Float.isFinite(c.referenceScale)
                || !Float.isFinite(c.groundReferenceY)
                || !(c.probeDistance > 0) || !(c.soleHeight >= 0)
                || !(c.liftThreshold >= 0) || !(c.pelvisDrop >= 0) || !(c.lockRadius >= 0)
                || !Float.isFinite(c.probeDistance + c.soleHeight + c.liftThreshold + c.pelvisDrop + c.lockRadius)
                || (c.pelvisDrop > 0 && pelvis == null)) {
            throw new IllegalArgumentException("Invalid ground settings or missing pelvis");
        }
        ray.setDirection(new Vector3f(0, -1, 0));
    }

    boolean sample(Spatial surface, FootGroundQuery physics, Joint tip, float weight, float tpf) {
        queried = false;
        float nextScale = c.referenceScale > 0 ? Math.abs(skin.getWorldScale().y) / c.referenceScale : 1f;
        if (weight <= 0 || !(nextScale > 0) || !Float.isFinite(nextScale)) {
            planted = false;
            return false;
        }
        if (scale != nextScale) {
            scale = nextScale;
            planted = false;
        }
        Transform pose = tip.getModelTransform();
        skin.localToWorld(pose.getTranslation(), foot);
        // Reject the swing phase even if a long probe could reach a lower step.
        if (foot.y - skin.getWorldTranslation().y > (c.groundReferenceY + c.soleHeight + c.liftThreshold) * scale) {
            planted = false;
            return false;
        }
        probe.set(foot);
        float dx = foot.x - anchor.x;
        float dz = foot.z - anchor.z;
        float radius = c.lockRadius * scale;
        if (planted && radius > 0 && dx * dx + dz * dz <= radius * radius) {
            probe.x = anchor.x;
            probe.z = anchor.z;
        } else {
            anchor.set(foot);
        }
        ray.getOrigin().set(probe).addLocal(0, (c.probeDistance - c.soleHeight) * scale, 0);
        ray.setLimit(2 * c.probeDistance * scale);
        // FBX characters often repeat the same skeleton for armor and accessories.
        // Share only exact matches from a preceding chain in this solve.
        if (sharedProbe != null && sharedProbe.queried && sharedProbe.c.groundMode == c.groundMode
                && ray.getOrigin().equals(sharedProbe.ray.getOrigin()) && ray.getLimit() == sharedProbe.ray.getLimit()) {
            hasHit = sharedProbe.hasHit;
            point.set(sharedProbe.point);
            normal.set(sharedProbe.normal);
        } else {
            hasHit = findGround(surface, physics);
        }
        queried = true;
        if (!hasHit) {
            planted = false;
            return false;
        }
        // Smooth the ground, not the animated ankle: idle motion must not lift a planted foot.
        float blend = !planted || c.fade == 0 ? 1f : 1 - FastMath.exp(-Math.max(tpf, 0f) / c.fade);
        groundHeight += (point.y - groundHeight) * blend;
        probe.y = groundHeight + c.soleHeight * scale;
        correction = probe.y - foot.y;
        skin.worldToLocal(probe, target.getTranslation());
        Vector3f axis = Vector3f.UNIT_Y.cross(normal);
        Quaternion slope = new Quaternion();
        if (axis.lengthSquared() > 1e-10f) {
            slope.fromAngleNormalAxis(FastMath.acos(Math.min(1f, normal.y)), axis.normalizeLocal());
        }
        Quaternion model = skin.getWorldRotation();
        target.setRotation(model.inverse().multLocal(slope).multLocal(model).multLocal(pose.getRotation()));
        planted = true;
        return true;
    }

    private boolean findGround(Spatial surface, FootGroundQuery physics) {
        GroundMode mode = c.groundMode;
        if (mode == GroundMode.PHYSICS || mode == GroundMode.AUTO) {
            if (physics != null && physics.cast(owner, ray, point, normal) && validContact()) {
                return true;
            }
            if (mode == GroundMode.PHYSICS) {
                return false;
            }
        }
        if (mode == GroundMode.CUSTOM_NODE) {
            surface.collideWith(ray, hits);
        } else {
            // Visit siblings at each level. Never collide with our own skin,
            // attached props or helpers, even when nested under an asset link.
            for (Spatial branch = owner; branch.getParent() != null; branch = branch.getParent()) {
                Node parent = branch.getParent();
                for (int i = 0; i < parent.getQuantity(); i++) {
                    Spatial candidate = parent.getChild(i);
                    if (candidate != branch) {
                        collect(candidate);
                    }
                }
            }
        }
        boolean found = false;
        for (int i = 0; i < hits.size(); i++) {
            CollisionResult hit = hits.getCollision(i);
            if (hit.getDistance() > ray.getLimit()) {
                break;
            }
            if (hit.getContactPoint() != null && hit.getContactNormal() != null) {
                point.set(hit.getContactPoint());
                normal.set(hit.getContactNormal());
                if (validContact()) {
                    found = true;
                    break;
                }
            }
        }
        hits.clear();
        return found;
    }

    private boolean validContact() {
        float distance = ray.getOrigin().y - point.y;
        return distance >= 0 && distance <= ray.getLimit() && Vector3f.isValidVector(point)
                && Vector3f.isValidVector(normal) && normal.normalizeLocal().y >= 0.25f;
    }

    private void collect(Spatial candidate) {
        BoundingVolume bounds = candidate.getWorldBound();
        if (bounds == null || !bounds.intersects(ray)) {
            return;
        }
        Bucket bucket = candidate.getQueueBucket();
        if (bucket == Bucket.Gui || bucket == Bucket.Sky || candidate.getControl(SkinningControl.class) != null) {
            return;
        }
        if (candidate instanceof TerrainSurface) {
            candidate.collideWith(ray, hits);
        } else if (candidate instanceof Node) {
            Node node = (Node) candidate;
            for (int i = 0; i < node.getQuantity(); i++) {
                collect(node.getChild(i));
            }
        } else if (c.groundMode != GroundMode.TERRAIN && candidate instanceof Geometry) {
            Geometry geometry = (Geometry) candidate;
            if (geometry.getMesh() != null && !geometry.getMesh().isAnimated()) {
                geometry.collideWith(ray, hits);
            }
        }
    }

    float drop() {
        return FastMath.clamp(-correction, 0, c.pelvisDrop * scale);
    }

    void lowerPelvis(float distance) {
        Transform parent = pelvis.getParent() == null ? Transform.IDENTITY : pelvis.getParent().getModelTransform();
        Vector3f world = skin.localToWorld(pelvis.getModelTransform().getTranslation(), null);
        world.y -= distance;
        pelvis.setLocalTranslation(parent.transformInverseVector(skin.worldToLocal(world, null), null));
        pelvis.update();
    }
}
