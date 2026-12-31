package com.jme3.renderer.temporal;

import com.jme3.asset.AssetManager;
import com.jme3.material.*;
import com.jme3.math.*;
import com.jme3.renderer.*;
import com.jme3.renderer.queue.RenderQueue;
import com.jme3.scene.*;
import com.jme3.scene.instancing.InstancedGeometry;
import com.jme3.shader.VarType;
import com.jme3.texture.*;
import com.jme3.util.BufferUtils;
import java.nio.FloatBuffer;
import java.util.*;

/**
 * Viewport-owned motion inputs. Render-thread only, not serialized. Velocity stores
 * current-minus-previous unjittered UV in RG, previous device depth in B, validity
 * in A. Zero validity rejects history, including newly visible/unsupported meshes.
 * Main-pass MRT and separate opaque rendering share identical position snapshots.
 * Translucency uses a nearest alpha-tested motion layer, not blended velocities.
 * Hardware-skinned draws on participating materials reuse the bind mesh and
 * evaluate the previous bone palette in the vertex shader. Morphs, software
 * skinning, legacy materials and small uniform budgets retain CPU positions.
 * Each view commits its own history after rendering, never on animation update.
 * Terrain materials declare TemporalRigid to reuse local positions in both frames.
 * A changed position buffer rejects history for one frame. Index-only LOD changes
 * retain history and use the current patch topology in both projections.
 * Grouped sources are not individual draws. GPU Scene registers their packets
 * with native previous instance transforms after capture. Legacy instance draws
 * lack previous transforms and cannot contribute a single CPU motion pose.
 * Applications use TemporalAAFilter, rather than invoking this internal lifecycle.
 */
public final class TemporalScene implements AutoCloseable {
    private final ViewPort view;
    private final RenderManager manager;
    private final Material velocityMaterial;
    private final IdentityHashMap<Geometry, Pose> poses = new IdentityHashMap<>();
    private final IdentityHashMap<Matrix4f[], Palette> palettes = new IdentityHashMap<>();
    private final List<MatParamOverride> overrides = new ArrayList<>();
    private final Matrix4f currentVP = new Matrix4f();
    private final Matrix4f previousVP = new Matrix4f();
    private final Matrix4f originalProjection = new Matrix4f();
    private Camera jitteredCamera;
    private Camera sceneCamera;
    private Texture2D velocity;
    private Texture2D velocityDepth;
    private FrameBuffer velocityBuffer;
    private boolean reset = true;
    private boolean basePass = true;
    private boolean gbufferPass = true;
    private boolean translucent = true;
    private boolean drawing;
    private int frame;
    private Camera lastCamera;
    private final List<Spatial> lastRoots = new ArrayList<>();
    private RenderPath lastPath;
    private int width;
    private int height;
    private float alphaThreshold = .5f;

    // SkinningControl shares a mutable matrix array across all parts of an armature.
    // Copy it once per viewport, after both main and supplementary draws consumed it.
    private static final class Palette {
        final Matrix4f[] current;
        final Matrix4f[] saved;
        int seen;
        int committed = -1;

        Palette(Matrix4f[] current) {
            this.current = current;
            saved = new Matrix4f[current.length];
            for (int i = 0; i < saved.length; i++) {
                saved[i] = new Matrix4f();
            }
        }

        void commit() {
            for (int i = 0; i < saved.length; i++) {
                saved[i].set(current[i]);
            }
            committed = seen;
        }
    }

    private static final class Pose {
        Mesh mesh;
        Matrix4f world = new Matrix4f();
        Matrix4f oldWorld = new Matrix4f();
        VertexBuffer previous;
        FloatBuffer positions;
        FloatBuffer sparePositions;
        VertexBuffer current;
        int frame;
        boolean valid;
        boolean mainWritten;
        boolean rigid;
        VertexBuffer source;
        long revision;
        Palette palette;
        Matrix4f[] previousBones;
        int boneCount;
        VertexBuffer indices;
        VertexBuffer weights;
        long indexRevision;
        long weightRevision;
    }

    public TemporalScene(AssetManager assets, RenderManager manager, ViewPort view) {
        this.view = view;
        this.manager = manager;
        velocityMaterial = new Material(assets, "Common/MatDefs/Temporal/Velocity.j3md");
    }

    /**
     * Applies the motion output preference on the render thread before begin.
     * A main pass without enough color attachments uses the separate pass.
     * GBuffer eligibility is also checked independently for installed pipelines.
     *
     * @param basePass whether to prefer writing motion in the main geometry pass
     * @param translucent whether transparent draws contribute motion
     * @param alphaThreshold minimum alpha for a transparent motion draw
     */
    public void configure(boolean basePass, boolean translucent, float alphaThreshold) {
        RenderPath path = view.getRenderPath();
        if (path == RenderPath.Inherit) {
            path = manager.getRenderPath();
        }
        int attachments = manager.getRenderer().getLimits().getOrDefault(Limits.FrameBufferMrtAttachments, 1);
        boolean supportedBasePass = basePass && attachments >= (path == RenderPath.Forward ? 2 : 6);
        boolean supportedGBufferPass = supportedBasePass && attachments >= 6;
        if (this.basePass != supportedBasePass || this.gbufferPass != supportedGBufferPass
                || this.translucent != translucent) {
            resetHistory();
        }
        this.basePass = supportedBasePass;
        gbufferPass = supportedGBufferPass;
        this.translucent = translucent;
        this.alphaThreshold = alphaThreshold;
    }

    public boolean isBasePass() {

        return basePass;

    }

    /** @return whether the active preference and renderer support a GBuffer motion attachment */
    public boolean isGBufferPass() {
        return gbufferPass;
    }

    public Texture2D getVelocity() {
        return velocity;
    }
    public Texture2D getVelocityDepth() {
        return velocityDepth;
    }
    public Matrix4f getCurrentViewProjection() {
        return currentVP;
    }
    public Matrix4f getPreviousViewProjection() {
        return previousVP;
    }
    public boolean isReset() {
        return reset;
    }
    public void resetHistory() {
        reset = true;
    }

    public void begin(int width, int height, Vector2f jitter) {
        restoreCamera();
        if (velocity == null || this.width != width || this.height != height) {
            releaseTarget();
            this.width = width;
            this.height = height;
            velocity = new Texture2D(width, height, Image.Format.RGBA16F);
            velocity.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
            velocity.setMagFilter(Texture.MagFilter.Nearest);
            velocityBuffer = new FrameBuffer(width, height, 1);
            velocityBuffer.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(velocity));
            velocityDepth = new Texture2D(width, height, Image.Format.Depth24);
            velocityBuffer.setDepthTarget(FrameBuffer.FrameBufferTarget.newTarget(velocityDepth));
            resetHistory();
        }
        Camera camera = view.getCamera();
        if (camera != lastCamera || !lastRoots.equals(view.getScenes()) || lastPath != view.getRenderPath()) {
            resetHistory();
        }
        lastCamera = camera;
        lastRoots.clear();
        lastRoots.addAll(view.getScenes());
        lastPath = view.getRenderPath();
        currentVP.set(camera.getViewProjectionMatrix());
        if (reset) {
            previousVP.set(currentVP);
        }
        frame++;
        Renderer renderer = manager.getRenderer();
        FrameBuffer old = renderer.getCurrentFrameBuffer();
        renderer.setFrameBuffer(velocityBuffer);
        renderer.setBackgroundColor(ColorRGBA.BlackNoAlpha);
        renderer.clearBuffers(true, true, false);
        renderer.setFrameBuffer(old);
        renderer.setBackgroundColor(view.getBackgroundColor());
        sceneCamera = camera;
        jitteredCamera = camera.clone();
        originalProjection.set(camera.getProjectionMatrix());
        Matrix4f projection = originalProjection.clone();
        for (int c = 0; c < 4; c++) {
            projection.set(0, c, projection.get(0, c) + 2f * jitter.x / width * projection.get(3, c));
            projection.set(1, c, projection.get(1, c) + 2f * jitter.y / height * projection.get(3, c));
        }
        jitteredCamera.setProjectionMatrix(projection);
        view.setCamera(jitteredCamera);
    }

    /** Capture after scene controlRender has updated skin/morph buffers, before main draws. */
    public void captureScene() {
        for (Spatial root : view.getScenes()) {
            capture(root);
        }
        Iterator<Pose> stale = poses.values().iterator();
        while (stale.hasNext()) {
            Pose pose = stale.next();
            if (pose.frame != frame) {
                releasePose(pose);
                stale.remove();
            }
        }
        if (!palettes.isEmpty()) {
            palettes.values().removeIf(palette -> palette.seen != frame);
        }
    }

    /** Registers native indirect packets; source instances never need CPU vertex snapshots. */
    public void registerGpuPackets(Set<Geometry> sources, List<Geometry> packets) {
        Iterator<Map.Entry<Geometry, Pose>> iterator = poses.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<Geometry, Pose> entry = iterator.next();
            if (sources.contains(entry.getKey())) {
                releasePose(entry.getValue());
                iterator.remove();
            }
        }
        for (Geometry packet : packets) {
            Pose pose = poses.computeIfAbsent(packet, key -> new Pose());
            pose.frame = frame;
            pose.valid = !reset && packet.getMaterial().getMaterialDef().getMaterialParam("TemporalVelocity") != null;
            pose.mainWritten = false;
        }
    }

    private void capture(Spatial spatial) {
        if (spatial instanceof Geometry && ((Geometry) spatial).isGrouped()) {
            return;
        }
        if (spatial.getCullHint() == Spatial.CullHint.Always) {
            return;
        }
        if (spatial instanceof Node) {
            List<Spatial> children = spatial instanceof GeometryGroupNode
                    ? ((GeometryGroupNode) spatial).getRenderChildren() : ((Node) spatial).getChildren();
            for (Spatial child : children) {
                capture(child);
            }
        } else if (spatial instanceof Geometry) {
            Geometry geometry = (Geometry) spatial;
            // A generated instanced draw represents many transforms. Capturing it or
            // its hidden sources would also replay the wrong mesh in the velocity pass.
            if (geometry instanceof InstancedGeometry) {
                return;
            }
            var pipeline = manager.getPipeline(view);
            if (pipeline instanceof com.jme3.renderer.gpuscene.GpuScenePipeline
                    && ((com.jme3.renderer.gpuscene.GpuScenePipeline) pipeline).ownsTemporalGeometry(geometry)) {
                return;
            }
            if (geometry.getQueueBucket() != RenderQueue.Bucket.Opaque
                    && geometry.getQueueBucket() != RenderQueue.Bucket.Transparent) {
                return;
            }
            if (Boolean.TRUE.equals(parameter(geometry, "UseInstancing"))) {
                throw new IllegalArgumentException("Temporal motion needs per-instance history; disable legacy UseInstancing for " + geometry.getName());
            }
            VertexBuffer source = geometry.getMesh().getBuffer(VertexBuffer.Type.Position);
            if (source == null) {
                return;
            }
            Pose pose = poses.computeIfAbsent(geometry, key -> new Pose());
            MaterialDef definition = geometry.getMaterial().getMaterialDef();
            boolean rigid = definition.getMaterialParam("TemporalRigid") != null;
            boolean compatible = pose.mesh == geometry.getMesh() && pose.frame == frame - 1
                    && pose.rigid == rigid && !reset;
            pose.rigid = rigid;
            int boneCount = rigid || geometry.getMesh().getBuffer(VertexBuffer.Type.HWBoneWeight) == null
                    ? 0 : temporalBoneCount(geometry, definition);
            if (boneCount != 0) {
                compatible = captureBones(geometry, pose, source, boneCount, compatible);
            } else {
                if (pose.palette != null) {
                    compatible = false;
                    pose.palette = null;
                    pose.previousBones = null;
                    pose.indices = null;
                    pose.weights = null;
                    pose.source = null;
                }
                if (rigid) {
                    compatible &= pose.source == source && pose.revision == source.getDataRevision();
                    pose.source = source;
                    pose.revision = source.getDataRevision();
                } else {
                    compatible = capturePositions(geometry, pose, compatible);
                }
            }
            pose.valid = compatible && definition.getMaterialParam("TemporalVelocity") != null;
            pose.oldWorld.set(pose.valid ? pose.world : geometry.getWorldMatrix());
            pose.world.set(geometry.isIgnoreTransform() ? Matrix4f.IDENTITY : geometry.getWorldMatrix());
            pose.mesh = geometry.getMesh();
            pose.frame = frame;
            pose.mainWritten = false;
        }
    }

    private int temporalBoneCount(Geometry geometry, MaterialDef definition) {
        if (definition.getMaterialParam("TemporalSkinning") == null
                || definition.getMaterialParam("TemporalPreviousBones") == null
                || definition.hasDeformationVelocity()) {
            return 0;
        }
        Object count = parameter(geometry, "NumberOfBones");
        if (!(count instanceof Number)) {
            return 0;
        }
        int bones = ((Number) count).intValue();
        // Two mat4 arrays plus headroom for transforms, lights and material uniforms.
        int vectors = manager.getRenderer().getLimits().getOrDefault(Limits.VertexUniformVectors, 0);
        if (bones <= 0 || bones > 255 || 8 * bones + 128 > vectors) {
            return 0;
        }
        Mesh mesh = geometry.getMesh();
        Object palette = parameter(geometry, "BoneMatrices");
        Object morphs = parameter(geometry, "NumberOfMorphTargets");
        if (!(palette instanceof Matrix4f[]) || ((Matrix4f[]) palette).length == 0
                || ((Matrix4f[]) palette).length > bones
                || (morphs instanceof Number && ((Number) morphs).intValue() > 0)
                || parameter(geometry, "MorphWeights") != null
                || mesh.getBuffer(VertexBuffer.Type.HWBoneIndex) == null) {
            return 0;
        }
        return bones;
    }

    private boolean captureBones(Geometry geometry, Pose pose, VertexBuffer source,
            int count, boolean compatible) {
        Matrix4f[] bones = (Matrix4f[]) parameter(geometry, "BoneMatrices");
        VertexBuffer indices = geometry.getMesh().getBuffer(VertexBuffer.Type.HWBoneIndex);
        VertexBuffer weights = geometry.getMesh().getBuffer(VertexBuffer.Type.HWBoneWeight);
        compatible &= pose.palette != null && pose.palette.committed == frame - 1
                && pose.boneCount == count && pose.palette.saved.length == bones.length
                && pose.source == source && pose.revision == source.getDataRevision()
                && pose.indices == indices && pose.indexRevision == indices.getDataRevision()
                && pose.weights == weights && pose.weightRevision == weights.getDataRevision();
        if (pose.previous != null) {
            releasePose(pose);
        }
        pose.source = source;
        pose.revision = source.getDataRevision();
        pose.indices = indices;
        pose.indexRevision = indices.getDataRevision();
        pose.weights = weights;
        pose.weightRevision = weights.getDataRevision();
        pose.boneCount = count;
        pose.previousBones = compatible ? pose.palette.saved : bones;
        pose.palette = palettes.computeIfAbsent(bones, Palette::new);
        pose.palette.seen = frame;
        return compatible;
    }

    private static boolean capturePositions(Geometry geometry, Pose pose, boolean compatible) {
        FloatBuffer current = samplePositions(geometry, pose.sparePositions);
        compatible &= pose.positions != null && pose.positions.limit() == current.limit();
        FloatBuffer old = compatible ? pose.positions : current;
        if (pose.previous == null) {
            pose.previous = new VertexBuffer(VertexBuffer.Type.PreviousPosition);
            pose.previous.setupData(VertexBuffer.Usage.Stream, 3, VertexBuffer.Format.Float, old);
        } else {
            pose.previous.updateData(old);
        }
        pose.sparePositions = pose.positions;
        pose.positions = current;
        if (pose.current == null) {
            pose.current = new VertexBuffer(VertexBuffer.Type.Position);
            pose.current.setupData(VertexBuffer.Usage.Stream, 3, VertexBuffer.Format.Float, current);
        } else {
            pose.current.updateData(current);
        }
        return compatible;
    }

    /** Samples the same packed position morphs and four skin weights as built-in shaders. */
    static FloatBuffer samplePositions(Geometry geometry) {
        return samplePositions(geometry, null);
    }

    private static FloatBuffer samplePositions(Geometry geometry, FloatBuffer reuse) {
        Mesh mesh = geometry.getMesh();
        VertexBuffer source = mesh.getBuffer(VertexBuffer.Type.Position);
        int size = source.getNumElements() * 3;
        FloatBuffer result = reuse != null && reuse.capacity() == size ? reuse : BufferUtils.createFloatBuffer(size);
        result.clear();
        Matrix4f[] bones = (Matrix4f[]) parameter(geometry, "BoneMatrices");
        Object count = parameter(geometry, "NumberOfBones");
        if (!(count instanceof Number) || ((Number) count).intValue() <= 0) {
            bones = null;
        }
        float[] weights = (float[]) parameter(geometry, "MorphWeights");
        Object strideParam = parameter(geometry, "NumberOfTargetsBuffers");
        int stride = strideParam instanceof Number ? ((Number) strideParam).intValue() : 0;
        if (bones == null && (weights == null || stride <= 0) && source.getData() instanceof FloatBuffer
                && source.getNumComponents() == 3 && source.getStride() == 0 && source.getOffset() == 0) {
            FloatBuffer original = ((FloatBuffer) source.getData()).duplicate();
            original.position(0);
            original.limit(size);
            result.put(original).flip();
            return result;
        }
        VertexBuffer indices = mesh.getBuffer(VertexBuffer.Type.HWBoneIndex);
        VertexBuffer skinWeights = mesh.getBuffer(VertexBuffer.Type.HWBoneWeight);
        Vector3f p = new Vector3f();
        Vector3f sum = new Vector3f();
        Vector3f transformed = new Vector3f();
        for (int v = 0; v < source.getNumElements(); v++) {
            p.set(component(source, v, 0), component(source, v, 1), component(source, v, 2));
            if (weights != null && stride > 0) {
                for (int t = 0; t < weights.length && t * stride < 14; t++) {
                    VertexBuffer delta = mesh.getBuffer(VertexBuffer.Type.values()[VertexBuffer.Type.MorphTarget0.ordinal() + t * stride]);
                    if (delta != null) {
                        p.addLocal(weights[t] * component(delta, v, 0), weights[t] * component(delta, v, 1), weights[t] * component(delta, v, 2));
                    }
                }
            }
            if (bones != null && indices != null && skinWeights != null && component(skinWeights, v, 0) != 0f) {
                sum.set(0, 0, 0);
                for (int k = 0; k < 4; k++) {
                    float weight = component(skinWeights, v, k);
                    int index = ((Number) indices.getElementComponent(v, k)).intValue();
                    if (indices.getFormat() == VertexBuffer.Format.UnsignedByte) {
                        index &= 255;
                    } else if (indices.getFormat() == VertexBuffer.Format.UnsignedShort) {
                        index &= 65535;
                    }
                    if (weight != 0 && index >= 0 && index < bones.length) {
                        bones[index].mult(p, transformed);
                        sum.addLocal(transformed.multLocal(weight));
                    }
                }
                p.set(sum);
            }
            result.put(p.x).put(p.y).put(p.z);
        }
        result.flip();
        return result;
    }

    private static float component(VertexBuffer buffer, int v, int c) {
        return ((Number) buffer.getElementComponent(v, c)).floatValue();
    }

    private static Object parameter(Geometry geometry, String name) {
        Object value = geometry.getMaterial().getParamValue(name);
        for (MatParamOverride override : geometry.getWorldMatParamOverrides()) {
            if (override.isEnabled() && name.equals(override.getName())) {
                value = override.getValue();
            }
        }
        return value;
    }

    private void override(VarType type, String name, Object value) {
        MatParamOverride param = new MatParamOverride(type, name, value);
        overrides.add(param);
        manager.addForcedMatParam(param);
    }

    /** Wraps main geometry draws. Shadow and capture draws use their original transforms. */
    public Draw beginGeometry(Geometry geometry) {
        if (drawing || !basePass || geometry.getQueueBucket() != RenderQueue.Bucket.Opaque
                || geometry.getMaterial().getMaterialDef().getMaterialParam("TemporalVelocity") == null) {
            return null;
        }
        Pose pose = poses.get(geometry);
        FrameBuffer target = manager.getRenderer().getCurrentFrameBuffer();
        if (pose == null || target == null || target.getSamples() != 1) {
            return null;
        }
        boolean gbuffer = TechniqueDef.G_BUFFER.equals(manager.getForcedTechnique());
        if (gbuffer ? !gbufferPass : pose.rigid) {
            return null;
        }
        // Multipass additive lighting would add velocity once per light. Use the
        // independent pass for that legacy forward mode instead.
        if (!gbuffer && (manager.getForcedTechnique() != null
                || manager.getPreferredLightMode() == TechniqueDef.LightMode.MultiPass)) {
            return null;
        }
        VertexBuffer previous = geometry.getMesh().getBuffer(VertexBuffer.Type.PreviousPosition);
        boolean gpu = geometry instanceof com.jme3.renderer.gpuscene.GpuSceneGeometry;
        boolean replacePosition = !gpu && !pose.rigid && pose.palette == null;
        if (replacePosition) {
            geometry.getMesh().setBuffer(pose.previous);
        }
        bind(pose, gpu);
        boolean attached = !gbuffer && target.getNumColorTargets() == 1;
        boolean multi = target.isMultiTarget();
        if (attached) {
            target.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(velocity));
            target.setMultiTarget(true);
            manager.getRenderer().setFrameBuffer(target);
        }
        pose.mainWritten = true;
        return new Draw(geometry, previous, target, attached, multi, replacePosition);
    }

    private void bind(Pose pose, boolean gpu) {
        if (pose.palette != null) {
            override(VarType.Boolean, "TemporalSkinning", true);
            override(VarType.Matrix4Array, "TemporalPreviousBones", pose.previousBones);
        }
        override(VarType.Boolean, "TemporalGpuInstances", gpu);
        override(VarType.Boolean, "TemporalVelocity", true);
        override(VarType.Matrix4, "TemporalCurrentVP", currentVP);
        override(VarType.Matrix4, "TemporalPreviousVP", previousVP);
        override(VarType.Matrix4, "TemporalPreviousWorld", pose.oldWorld);
        override(VarType.Boolean, "TemporalValid", pose.valid);
    }

    public final class Draw implements AutoCloseable {
        private final Geometry geometry;
        private final VertexBuffer previous;
        private final FrameBuffer target;
        private final boolean attached;
        private final boolean multi;
        private final boolean replacePosition;

        Draw(Geometry geometry, VertexBuffer previous, FrameBuffer target, boolean attached, boolean multi,
                boolean replacePosition) {
            this.replacePosition = replacePosition;
            this.geometry = geometry;
            this.previous = previous;
            this.target = target;
            this.attached = attached;
            this.multi = multi;
        }
        @Override
        public void close() {
            for (MatParamOverride override : overrides) {
                manager.removeForcedMatParam(override);
            }
            overrides.clear();
            if (replacePosition) {
                geometry.getMesh().clearBuffer(VertexBuffer.Type.PreviousPosition);
                if (previous != null) {
                    geometry.getMesh().setBuffer(previous);
                }
            }
            if (attached) {
                target.removeColorTarget(target.getNumColorTargets() - 1);
                target.setMultiTarget(multi);
                manager.getRenderer().setFrameBuffer(target);
            }
        }
    }

    /** Appends missing opaque and explicitly selected translucent motion after scene color. */
    public void renderSupplement(boolean transparentPass) {
        FrameBuffer source = view.getOutputFrameBuffer();
        Renderer renderer = manager.getRenderer();
        if (source == null || source.getSamples() != 1) {
            throw new IllegalStateException("Temporal AA requires single-sample offscreen scene color");
        }
        if (transparentPass && !translucent) {
            return;
        }
        renderer.copyFrameBuffer(source, velocityBuffer, false, true);
        renderer.setFrameBuffer(velocityBuffer);
        // The jittered camera still has logical dimensions under FSR2.
        // Match the physical scene and motion targets to reuse the scene depth.
        manager.setCamera(view.getCamera(), false, width, height);
        drawing = true;
        try {
            for (Map.Entry<Geometry, Pose> entry : poses.entrySet()) {
                Geometry geometry = entry.getKey();
                Pose pose = entry.getValue();
                boolean transparent = geometry.getQueueBucket() == RenderQueue.Bucket.Transparent;
                if (transparent != transparentPass || (!transparent && geometry.getQueueBucket() != RenderQueue.Bucket.Opaque)
                        || (!transparent && basePass && pose.mainWritten)
                        || geometry.getCullHint() == Spatial.CullHint.Always) {
                    continue;
                }
                if (pose.rigid && outsideView(geometry)) {
                    continue;
                }
                renderVelocity(geometry, pose, transparent);
            }
        } finally {
            drawing = false;
            renderer.setFrameBuffer(source);
        }
    }

    private boolean outsideView(Geometry geometry) {
        if (geometry.getCullHint() == Spatial.CullHint.Never || geometry.getWorldBound() == null) {
            return false;
        }
        Camera camera = view.getCamera();
        int state = camera.getPlaneState();
        try {
            camera.setPlaneState(0);
            return camera.contains(geometry.getWorldBound()) == Camera.FrustumIntersect.Outside;
        } finally {
            camera.setPlaneState(state);
        }
    }

    private void renderVelocity(Geometry geometry, Pose pose, boolean transparent) {
        // Optional material-owned GPU deformation. Ordinary materials retain the
        // existing velocity material and its exact bindings below.
        if (geometry.getMaterial().getMaterialDef().hasDeformationVelocity()) {
            renderDeformationVelocity(geometry, pose);
            return;
        }
        Mesh mesh = geometry.getMesh();
        VertexBuffer original = mesh.getBuffer(VertexBuffer.Type.Position);
        VertexBuffer originalPrevious = mesh.getBuffer(VertexBuffer.Type.PreviousPosition);
        VertexBuffer current = pose.current;
        Material material = geometry.getMaterial();
        Object map = parameter(geometry, "BaseColorMap");
        if (map == null) {
            map = parameter(geometry, "DiffuseMap");
        }
        if (map == null) {
            map = parameter(geometry, "ColorMap");
        }
        Object color = parameter(geometry, "BaseColor");
        if (color == null) {
            color = parameter(geometry, "Diffuse");
        }
        if (color == null) {
            color = parameter(geometry, "Color");
        }
        Object discard = parameter(geometry, "AlphaDiscardThreshold");
        boolean gpu = geometry instanceof com.jme3.renderer.gpuscene.GpuSceneGeometry;
        velocityMaterial.setBoolean("UseInstancing", gpu);
        velocityMaterial.setBoolean("TemporalGpuInstances", gpu);
        if (gpu && Boolean.TRUE.equals(parameter(geometry, "UseInstanceLightmap"))) {
            velocityMaterial.setBoolean("UseInstanceLightmap", true);
        } else if (velocityMaterial.getParam("UseInstanceLightmap") != null) {
            velocityMaterial.clearParam("UseInstanceLightmap");
        }
        velocityMaterial.setBoolean("TemporalRigid", pose.rigid);
        if (pose.palette != null) {
            velocityMaterial.setInt("TemporalBoneCount", pose.boneCount);
            velocityMaterial.setParam("BoneMatrices", VarType.Matrix4Array, pose.palette.current);
            velocityMaterial.setParam("TemporalPreviousBones", VarType.Matrix4Array, pose.previousBones);
        } else if (velocityMaterial.getParam("TemporalBoneCount") != null) {
            velocityMaterial.clearParam("TemporalBoneCount");
            velocityMaterial.clearParam("BoneMatrices");
            velocityMaterial.clearParam("TemporalPreviousBones");
        }
        velocityMaterial.setColor("Color", color instanceof ColorRGBA ? (ColorRGBA) color : ColorRGBA.White);
        if (map instanceof Texture) {
            velocityMaterial.setTexture("ColorMap", (Texture) map);
        } else {
            velocityMaterial.clearParam("ColorMap");
        }
        velocityMaterial.setFloat("AlphaThreshold", Math.max(transparent ? alphaThreshold : -1f,
                discard instanceof Number ? ((Number) discard).floatValue() : -1f));
        velocityMaterial.setBoolean("VertexColor", Boolean.TRUE.equals(parameter(geometry, "VertexColor"))
                || Boolean.TRUE.equals(parameter(geometry, "UseVertexColor")));
        velocityMaterial.setMatrix4("TemporalCurrentVP", currentVP);
        velocityMaterial.setMatrix4("TemporalPreviousVP", previousVP);
        velocityMaterial.setMatrix4("TemporalPreviousWorld", pose.oldWorld);
        velocityMaterial.setBoolean("TemporalValid", pose.valid);
        velocityMaterial.getAdditionalRenderState().setFaceCullMode(material.getAdditionalRenderState().getFaceCullMode());
        manager.setWorldMatrix(pose.world);
        if (gpu || pose.rigid || pose.palette != null) {
            velocityMaterial.render(geometry, geometry.getWorldLightList(), manager);
            return;
        }
        try {
            mesh.clearBuffer(VertexBuffer.Type.Position);
            mesh.setBuffer(current);
            mesh.setBuffer(pose.previous);
            velocityMaterial.render(geometry, geometry.getWorldLightList(), manager);
        } finally {
            mesh.clearBuffer(VertexBuffer.Type.Position);
            mesh.setBuffer(original);
            mesh.clearBuffer(VertexBuffer.Type.PreviousPosition);
            if (originalPrevious != null) {
                mesh.setBuffer(originalPrevious);
            }

        }
    }


    /** Uses the same current/previous pose inputs for a material-owned velocity shader. */
    private void renderDeformationVelocity(Geometry geometry, Pose pose) {
        Material material = geometry.getMaterial();
        String oldTechnique = material.getActiveTechnique() == null ? "Default"
                : material.getActiveTechnique().getDef().getName();
        Mesh mesh = geometry.getMesh();
        VertexBuffer position = mesh.getBuffer(VertexBuffer.Type.Position);
        VertexBuffer previous = mesh.getBuffer(VertexBuffer.Type.PreviousPosition);
        boolean gpu = geometry instanceof com.jme3.renderer.gpuscene.GpuSceneGeometry;
        int firstOverride = overrides.size();
        manager.setWorldMatrix(pose.world);
        try {
            if (!gpu) {
                mesh.clearBuffer(VertexBuffer.Type.Position);
                mesh.setBuffer(pose.current);
                mesh.setBuffer(pose.previous);
            }
            bind(pose, gpu);
            override(VarType.Boolean, "UseInstancing", gpu);
            material.selectTechnique("DeformationVelocity", manager);
            material.render(geometry, geometry.getWorldLightList(), manager);
        } finally {
            for (int i = overrides.size() - 1; i >= firstOverride; i--) {
                manager.removeForcedMatParam(overrides.remove(i));
            }
            if (!gpu) {
                mesh.clearBuffer(VertexBuffer.Type.Position);
                mesh.setBuffer(position);
                mesh.clearBuffer(VertexBuffer.Type.PreviousPosition);
                if (previous != null) {
                    mesh.setBuffer(previous);
                }
            }
            material.selectTechnique(oldTechnique, manager);
        }
    }

    public void restoreCamera() {
        if (jitteredCamera != null) {
            if (view.getCamera() == jitteredCamera) {
                view.setCamera(sceneCamera);
            }
            jitteredCamera = null;
        }
    }

    public void commit() {
        for (Palette palette : palettes.values()) {
            palette.commit();
        }
        previousVP.set(currentVP);
        reset = false;
    }

    private void releasePose(Pose pose) {
        if (pose.previous != null) {
            pose.previous.dispose();
        }
        if (pose.current != null) {
            pose.current.dispose();
        }
        if (pose.positions != null) {
            BufferUtils.destroyDirectBuffer(pose.positions);
        }
        if (pose.sparePositions != null && pose.sparePositions != pose.positions) {
            BufferUtils.destroyDirectBuffer(pose.sparePositions);
        }
        pose.previous = null;
        pose.current = null;
        pose.positions = null;
        pose.sparePositions = null;
    }

    private void releaseTarget() {
        if (velocityBuffer != null) {
            velocityBuffer.dispose();
        }
        if (velocity != null) {
            velocity.getImage().dispose();
        }
        if (velocityDepth != null) {
            velocityDepth.getImage().dispose();
        }
    }

    @Override
    public void close() {
        restoreCamera();
        releaseTarget();
        velocityBuffer = null;
        velocity = null;
        for (Pose pose : poses.values()) {
            releasePose(pose);
        }
        poses.clear();
        palettes.clear();
        if (view.getTemporalScene() == this) {
            view.setTemporalScene(null);
        }
    }
}
