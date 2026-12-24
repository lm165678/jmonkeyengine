package com.jme3.commonmats.fur;

import com.jme3.environment.gi.ProbeLightmapControl;
import com.jme3.light.LightList;
import com.jme3.material.GiReceiverState;
import com.jme3.material.MatParamOverride;
import com.jme3.renderer.ViewPort;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mesh;
import com.jme3.scene.Mobility;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.VertexBuffer.Type;
import com.jme3.scene.mesh.IndexBuffer;
import com.jme3.texture.Texture2D;
import com.jme3.util.BufferUtils;
import com.jme3.util.SafeArrayList;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.HashSet;
import java.util.Set;

/** A transient edge mesh. Only the owning Geometry participates in scene saves and picking. */
final class FurFins extends Geometry {
    private final Geometry owner;
    private final Mesh animatedSource;
    private long poseRevision;

    FurFins(Geometry owner, Mesh source) {
        super("Fur fins", build(source));
        this.owner = owner;
        animatedSource = source.isAnimated() ? source : null;
        poseRevision = source.getBuffer(Type.Position).getDataRevision();
    }

    static Mesh build(Mesh source) {
        Mesh mesh = new Mesh();
        int n = source.getVertexCount();
        for (VertexBuffer vb : source.getBufferList()) {
            Type type = vb.getBufferType();
            if (type == Type.Index || type == Type.HWBoneIndex || type == Type.HWBoneWeight
                    || type == Type.BindPosePosition || type == Type.BindPoseNormal
                    || type == Type.BindPoseTangent) {
                continue;
            }
            // Hardware slots can still be empty on the first frame of a J3O.
            // Expand the original influences once for both endpoints of each strand.
            if (type == Type.BoneIndex) {
                type = Type.HWBoneIndex;
            } else if (type == Type.BoneWeight) {
                type = Type.HWBoneWeight;
            }
            if (vb.getStride() != 0 || vb.getOffset() != 0 || vb.isInstanced() || vb.getNumElements() != n) {
                throw new IllegalArgumentException("Fur fins need separate per-vertex buffers: " + type);
            }
            VertexBuffer copy = new VertexBuffer(type);
            int size = vb.getNumComponents();
            boolean mutable = source.isAnimated()
                    && (type == Type.Position || type == Type.Normal || type == Type.Tangent);
            copy.setupData(mutable ? VertexBuffer.Usage.Stream : VertexBuffer.Usage.Static, size, vb.getFormat(),
                    VertexBuffer.createBuffer(vb.getFormat(), size, n * 2));
            copy.setNormalized(vb.isNormalized());
            vb.copyElements(0, copy, 0, n);
            vb.copyElements(0, copy, n, n);
            copy.getData().rewind();
            mesh.setBuffer(copy);
        }
        FloatBuffer heights = BufferUtils.createFloatBuffer(4 * n);
        for (int i = 0; i < 2 * n; i++) {
            heights.put(i < n ? 0f : 0.8f).put(1f);
        }
        heights.flip();
        mesh.setBuffer(Type.TexCoord8, 2, heights);

        // Index pairs keep UV seams separate and avoid emitting shared edges twice.
        IndexBuffer indices = source.getIndicesAsList();
        Set<Long> edges = new HashSet<>();
        for (int i = 0; i < indices.size(); i += 3) {
            for (int corner = 0; corner < 3; corner++) {
                int a = indices.get(i + corner);
                int b = indices.get(i + (corner + 1) % 3);
                if (a != b) {
                    edges.add(((long) Math.min(a, b) << 32) | Math.max(a, b));
                }
            }
        }
        // Both windings preserve the shared material's normal back-face culling.
        IntBuffer faces = BufferUtils.createIntBuffer(Math.multiplyExact(12, edges.size()));
        for (long edge : edges) {
            int a = (int) (edge >>> 32);
            int b = (int) edge;
            faces.put(a).put(b).put(b + n);
            faces.put(a).put(b + n).put(a + n);
            faces.put(b + n).put(b).put(a);
            faces.put(a + n).put(b + n).put(a);
        }
        faces.flip();
        mesh.setBuffer(Type.Index, 3, faces);
        mesh.updateBound();
        return mesh;
    }

    @Override
    public Mesh getMesh() {
        Mesh mesh = super.getMesh();
        if (animatedSource != null) {
            // Software skinning writes the pose during controlRender. Defer the
            // copy until draw access so later controls and multiple views are safe.
            long revision = animatedSource.getBuffer(Type.Position).getDataRevision();
            if (poseRevision != revision) {
                copyPose(mesh, Type.Position);
                copyPose(mesh, Type.Normal);
                if (animatedSource.getBuffer(Type.Tangent) != null) {
                    copyPose(mesh, Type.Tangent);
                }
                poseRevision = revision;
            }
        }
        return mesh;
    }

    private void copyPose(Mesh mesh, Type type) {
        VertexBuffer from = animatedSource.getBuffer(type);
        VertexBuffer to = mesh.getBuffer(type);
        int count = animatedSource.getVertexCount();
        from.copyElements(0, to, 0, count);
        from.copyElements(0, to, count, count);
        to.getData().rewind();
        to.setUpdateNeeded();
    }

    void enqueue(ViewPort view) {
        if (getMaterial() != owner.getMaterial()) {
            setMaterial(owner.getMaterial());
        }
        if (!getLocalTransform().equals(owner.getWorldTransform())) {
            setLocalTransform(owner.getWorldTransform());
        }
        if (getShadowMode() != owner.getShadowMode()) {
            setShadowMode(owner.getShadowMode());
        }
        updateGeometricState();
        view.getQueue().addToQueue(this, owner.getQueueBucket());
    }

    @Override
    public LightList getWorldLightList() {
        return owner.getWorldLightList();
    }

    @Override
    public Mobility getMobility() {
        return owner.getMobility();
    }

    // Streamed maps live on the scene receiver, not on its shared Material.
    // Keep both the pass selector and actual texture overrides in sync.
    @Override
    public GiReceiverState getGiReceiverState() {
        return owner.getGiReceiverState();
    }

    @Override
    public boolean usesResidentProbeLightmap() {
        return owner.usesResidentProbeLightmap();
    }

    @Override
    public Texture2D getResidentProbeLightmap() {
        return owner.getResidentProbeLightmap();
    }

    @Override
    public Texture2D getResidentDirectionalLightmap() {
        return owner.getResidentDirectionalLightmap();
    }

    @Override
    public ProbeLightmapControl getResidentDirectLightmap() {
        return owner.getResidentDirectLightmap();
    }

    @Override
    public SafeArrayList<MatParamOverride> getWorldMatParamOverrides() {
        return owner.getWorldMatParamOverrides();
    }
}
