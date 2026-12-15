package com.jme3.jbullet.test;

import com.jme3.anim.AnimComposer;
import com.jme3.anim.Armature;
import com.jme3.anim.CharacterRig;
import com.jme3.anim.Joint;
import com.jme3.anim.SkinningControl;
import com.jme3.bullet.BulletFootGroundQuery;
import com.jme3.bullet.PhysicsSpace;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.collision.shapes.MeshCollisionShape;
import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.FastMath;
import com.jme3.math.Quaternion;
import com.jme3.math.Ray;
import com.jme3.math.Vector3f;
import com.jme3.scene.Mesh;
import com.jme3.scene.Node;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.shape.Box;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class BulletFootGroundQueryTest {
    private final PhysicsSpace space = new PhysicsSpace();
    private final BulletFootGroundQuery query = new BulletFootGroundQuery(space);
    private final Node actor = new Node("actor");
    private final Ray ray = new Ray(new Vector3f(0f, 2f, 0f), new Vector3f(0f, -1f, 0f));
    private final Vector3f point = new Vector3f();
    private final Vector3f normal = new Vector3f();

    @AfterEach
    void cleanup() {
        space.destroy();
    }

    private PhysicsRigidBody platform(float y, Object user) {
        PhysicsRigidBody body = new PhysicsRigidBody(new BoxCollisionShape(new Vector3f(2f, 0.1f, 2f)), 0f);
        body.setUserObject(user);
        body.setPhysicsLocation(new Vector3f(0f, y - 0.1f, 0f));
        space.add(body);
        return body;
    }

    @Test
    void closestEligibleBodyWinsAndMissReleasesOldHit() {
        Node wrapper = new Node("wrapper");
        Node attachment = new Node("boot");
        wrapper.attachChild(actor);
        actor.attachChild(attachment);
        platform(1.7f, wrapper);
        platform(1.5f, actor);
        platform(1.3f, attachment);
        platform(1.1f, null).setContactResponse(false);
        PhysicsRigidBody floor = platform(0f, new Node("terrain"));
        platform(0.5f, null);
        ray.setLimit(3f);
        assertTrue(query.cast(actor, ray, point, normal));
        assertEquals(0.5f, point.y, 0.001f);
        assertEquals(1f, normal.y, 0.001f);
        BulletFootGroundQuery filtered = new BulletFootGroundQuery(space, body -> body == floor);
        assertTrue(filtered.cast(actor, ray, point, normal));
        assertEquals(0f, point.y, 0.001f);
        ray.setLimit(1.2f);
        assertFalse(query.cast(actor, ray, point, normal));
        space.destroy();
        ray.setLimit(3f);
        assertFalse(query.cast(actor, ray, point, normal));
    }

    @Test
    void rotatedTriangleMeshReturnsWorldNormal() {
        PhysicsRigidBody slope = new PhysicsRigidBody(new MeshCollisionShape(new Box(2f, 0.1f, 2f)), 0f);
        Quaternion rotation = new Quaternion().fromAngleAxis(30f * FastMath.DEG_TO_RAD, Vector3f.UNIT_Z);
        slope.setPhysicsRotation(rotation);
        space.add(slope);
        ray.setLimit(3f);
        assertTrue(query.cast(actor, ray, point, normal));
        assertEquals(0f, rotation.mult(Vector3f.UNIT_Y).distance(normal), 0.001f);
        assertEquals(0.1f / normal.y, point.y, 0.001f);
    }

    @Test
    void steepTriangleDoesNotHideWalkableTriangleInSameMesh() {
        Mesh mesh = new Mesh();
        mesh.setBuffer(VertexBuffer.Type.Position, 3, new float[]{
            -0.1f, 0.2f, -1f, 0f, 0.8f, 1f, 0.1f, 1.4f, -1f,
            -1f, 0f, -1f, 0f, 0f, 1f, 1f, 0f, -1f
        });
        mesh.setBuffer(VertexBuffer.Type.Index, 3, new int[]{0, 1, 2, 3, 4, 5});
        mesh.updateBound();
        space.add(new PhysicsRigidBody(new MeshCollisionShape(mesh), 0f));
        ray.setLimit(3f);
        assertTrue(query.cast(actor, ray, point, normal));
        assertEquals(0f, point.y, 0.001f);
        assertEquals(1f, normal.y, 0.001f);
    }

    @Test
    void physicsRigFollowsUnrenderedPlatformAndReleasesWhenUnbound() {
        Joint upper = new Joint("upper");
        Joint knee = new Joint("knee");
        Joint ankle = new Joint("ankle");
        upper.addChild(knee);
        knee.addChild(ankle);
        upper.setLocalTranslation(new Vector3f(0f, 2.08f, 0f));
        knee.setLocalTranslation(new Vector3f(0f, -1f, 0f));
        ankle.setLocalTranslation(new Vector3f(0f, -1f, 0f));
        Armature armature = new Armature(new Joint[]{upper, knee, ankle});
        armature.saveBindPose();
        armature.saveInitialPose();
        AnimComposer composer = new AnimComposer();
        actor.addControl(composer);
        actor.addControl(new SkinningControl(armature));
        CharacterRig rig = new CharacterRig();
        CharacterRig.Constraint leg = CharacterRig.create(actor, actor, ankle, CharacterRig.Kind.TWO_BONE);
        leg.space = CharacterRig.Space.GROUND;
        leg.groundMode = CharacterRig.GroundMode.PHYSICS;
        leg.fade = 0f;
        rig.constraints.add(leg);
        composer.setRig(rig);
        PhysicsRigidBody platform = platform(0.2f, null);
        composer.setFootGroundQuery(query);
        actor.updateLogicalState(0.01f);
        assertEquals(0.28f, ankle.getModelTransform().getTranslation().y, 0.001f);
        platform.setPhysicsLocation(new Vector3f(0f, 0.2f, 0f));
        actor.updateLogicalState(0.01f);
        assertEquals(0.38f, ankle.getModelTransform().getTranslation().y, 0.001f);
        composer.setFootGroundQuery(null);
        actor.updateLogicalState(0.01f);
        assertEquals(0.08f, ankle.getModelTransform().getTranslation().y, 0.001f);
    }
}
