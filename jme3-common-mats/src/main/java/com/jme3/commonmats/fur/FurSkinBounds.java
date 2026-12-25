package com.jme3.commonmats.fur;

import com.jme3.anim.Armature;
import com.jme3.bounding.BoundingBox;
import com.jme3.math.Matrix4f;
import com.jme3.math.Vector3f;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mesh;
import com.jme3.scene.VertexBuffer.Type;
import com.jme3.scene.mesh.IndexBuffer;
import java.nio.FloatBuffer;

/** Conservative bounds for linear blend skinning, evaluated before view culling. */
final class FurSkinBounds {
    final Armature armature;
    private final BoundingBox[] joints;
    private final BoundingBox pose = new BoundingBox();
    private final BoundingBox transformed = new BoundingBox();
    private final Mesh source;

    static void validate(Mesh mesh) {
        if (mesh.getBuffer(Type.BoneIndex) == null || mesh.getBuffer(Type.BoneWeight) == null
                || mesh.getBuffer(Type.BindPosePosition) == null || mesh.getBuffer(Type.BindPoseNormal) == null
                || mesh.getBuffer(Type.BoneIndex).getNumComponents() != 4
                || mesh.getBuffer(Type.BoneWeight).getNumComponents() != 4) {
            throw new IllegalArgumentException("Skinned fur requires a bind pose and four bone slots per vertex");
        }
    }

    FurSkinBounds(Mesh mesh, Armature armature) {
        this.armature = armature;
        source = mesh;
        joints = new BoundingBox[armature.getJointCount()];
        IndexBuffer indices = IndexBuffer.wrapIndexBuffer(mesh.getBuffer(Type.BoneIndex).getDataReadOnly());
        FloatBuffer weights = mesh.getFloatBuffer(Type.BoneWeight);
        FloatBuffer positions = mesh.getFloatBuffer(Type.BindPosePosition);
        Vector3f point = new Vector3f();
        for (int i = 0; i < mesh.getVertexCount(); i++) {
            point.set(positions.get(i * 3), positions.get(i * 3 + 1), positions.get(i * 3 + 2));
            transformed.setCenter(point);
            for (int j = 4 * i; j < 4 * i + 4; j++) {
                if (weights.get(j) > 0f) {
                    int index = indices.get(j);
                    if (index < 0 || index >= joints.length) {
                        throw new IllegalArgumentException("Bone index outside the fur armature: " + index);
                    }
                    if (joints[index] == null) {
                        joints[index] = new BoundingBox(point, 0f, 0f, 0f);
                    } else {
                        joints[index].mergeLocal(transformed);
                    }
                }
            }
        }
    }

    void update(Geometry owner, float margin) {
        // Keep any artist-provided bounds and vertices without joint weights.
        // A weighted vertex lies inside the union's AABB for normalized weights.
        pose.setCenter(source.getBound().getCenter());
        pose.setXExtent(0f);
        pose.setYExtent(0f);
        pose.setZExtent(0f);
        pose.mergeLocal(source.getBound());
        Matrix4f[] matrices = armature.computeSkinningMatrices();
        for (int i = 0; i < joints.length; i++) {
            if (joints[i] != null) {
                joints[i].transform(matrices[i], transformed);
                pose.mergeLocal(transformed);
            }
        }
        pose.setXExtent(pose.getXExtent() + margin);
        pose.setYExtent(pose.getYExtent() + margin);
        pose.setZExtent(pose.getZExtent() + margin);
        if (owner.getMesh().getBound() == pose) {
            owner.forceRefresh(false, true, false);
        } else {
            owner.setModelBound(pose);
        }
    }
}
