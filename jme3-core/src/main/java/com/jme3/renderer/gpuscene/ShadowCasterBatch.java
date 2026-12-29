package com.jme3.renderer.gpuscene;

import com.jme3.asset.AssetManager;
import com.jme3.material.Material;
import com.jme3.material.MatParamOverride;
import com.jme3.math.Matrix4f;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.queue.GeometryList;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mesh;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.VertexBuffer.Type;
import com.jme3.scene.instancing.InstancedGeometry;
import com.jme3.scene.mesh.IndexBuffer;
import com.jme3.shader.bufferobject.BufferObject;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Internal draw packets for the managed shadow camera's already culled list.
 * Shares one mesh holding only positions and UVs across lights and cascades
 * of a viewport. Alpha-tested casters share draws by texture and cutoff.
 * @see com.jme3.shadow.ShadowManager#setIndirectDrawingEnabled(boolean)
 */
public final class ShadowCasterBatch implements AutoCloseable {
    private static final String LIGHTING = "Common/MatDefs/Light/Lighting.j3md";
    private static final String PBR = "Common/MatDefs/Light/PBRLighting.j3md";
    private static final String UNSHADED = "Common/MatDefs/Misc/Unshaded.j3md";
    private final Map<Mesh, Source> sources = new IdentityHashMap<>();
    private final Map<Material, Group> materials = new IdentityHashMap<>();
    private final List<Group> groups = new ArrayList<>();
    private final Mesh packed = new Mesh();
    private final AssetManager assetManager;
    private final ShadowInstanceBatch instances;
    private final Mesh[] casterMeshes;
    private final Material[] casterMaterials;
    private Renderer uploadRenderer;
    private TiledShadowBatch tiled;
    private boolean stale;

    private static final class Source {
        final VertexBuffer positions;
        final long positionRevision;
        final int baseVertex;
        final VertexBuffer uv;
        final long uvRevision;
        final VertexBuffer[] indices;
        final long[] indexRevisions;
        final int[] firstIndex;
        final int[] indexCount;

        Source(Mesh mesh, int baseVertex) {
            positions = mesh.getBuffer(Type.Position);
            positionRevision = positions.getDataRevision();
            this.baseVertex = baseVertex;
            uv = packableAttribute(mesh, Type.TexCoord, 2) ? mesh.getBuffer(Type.TexCoord) : null;
            uvRevision = uv == null ? 0 : uv.getDataRevision();
            int levels = Math.max(1, mesh.getNumLodLevels());
            indices = new VertexBuffer[levels];
            indexRevisions = new long[levels];
            firstIndex = new int[levels];
            indexCount = new int[levels];
        }
    }

    public ShadowCasterBatch(AssetManager assets, List<Geometry> casters) {
        assetManager = assets;
        instances = new ShadowInstanceBatch(assets, casters);
        casterMeshes = new Mesh[casters.size()];
        casterMaterials = new Material[casters.size()];
        int vertices = 0;
        int indices = 0;
        for (int i = 0; i < casters.size(); i++) {
            Geometry geometry = casters.get(i);
            if (!canPack(geometry)) {
                continue;
            }
            Mesh mesh = geometry.getMesh();
            Material material = geometry.getMaterial();
            casterMeshes[i] = mesh;
            casterMaterials[i] = material;
            Float cutoff = material.getParamValue("AlphaDiscardThreshold");
            Texture2D alpha = alphaTexture(material);
            materials.computeIfAbsent(material, key -> group(assets, cutoff, alpha));
            if (sources.containsKey(mesh)) {
                continue;
            }
            Source source = new Source(mesh, vertices);
            sources.put(mesh, source);
            vertices = Math.addExact(vertices, mesh.getVertexCount());
            for (int lod = 0; lod < source.indices.length; lod++) {
                VertexBuffer buffer = indices(mesh, lod);
                source.indices[lod] = buffer;
                source.indexRevisions[lod] = buffer.getDataRevision();
                source.firstIndex[lod] = indices;
                source.indexCount[lod] = buffer.getData().limit();
                indices = Math.addExact(indices, source.indexCount[lod]);
            }
        }
        if (sources.isEmpty()) {
            return;
        }
        FloatBuffer positionData = BufferUtils.createFloatBuffer(Math.multiplyExact(vertices, 3));
        FloatBuffer uvData = BufferUtils.createFloatBuffer(Math.multiplyExact(vertices, 2));
        IntBuffer indexData = BufferUtils.createIntBuffer(indices);
        sources.forEach((mesh, source) -> {
            positionData.position(source.baseVertex * 3);
            positionData.put((FloatBuffer) source.positions.getDataReadOnly());
            if (source.uv != null) {
                uvData.position(source.baseVertex * 2);
                uvData.put((FloatBuffer) source.uv.getDataReadOnly());
            }
            for (int lod = 0; lod < source.indices.length; lod++) {
                indexData.position(source.firstIndex[lod]);
                IndexBuffer input = IndexBuffer.wrapIndexBuffer(source.indices[lod].getData());
                for (int i = 0; i < source.indexCount[lod]; i++) {
                    indexData.put(input.get(i));
                }
            }
        });
        positionData.clear();
        uvData.clear();
        indexData.clear();
        packed.setBuffer(Type.Position, 3, positionData);
        packed.setBuffer(Type.TexCoord, 2, uvData);
        packed.setBuffer(Type.Index, 3, indexData);
    }

    private static boolean canPack(Geometry geometry) {
        if (!eligible(geometry) || !packable(geometry.getMesh())) {
            return false;
        }
        Material material = geometry.getMaterial();
        return material.getParam("AlphaDiscardThreshold") == null
                || alphaTexture(material) != null && packableAttribute(geometry.getMesh(), Type.TexCoord, 2);
    }

    /**
     * Checks the effective caster inputs after a scene notification. Preview
     * overrides can be removed and reapplied between identical shadow passes.
     * Draw still checks vertex data revisions and the selected LOD.
     * @return whether the render thread can keep this batch for the new catalog
     */
    public boolean matchesCatalog(AssetManager assets, List<Geometry> casters) {
        if (stale || assets != assetManager || casters.size() != casterMeshes.length
                || !instances.matches(casters)) {
            return false;
        }
        for (int i = 0; i < casters.size(); i++) {
            Geometry geometry = casters.get(i);
            if (!canPack(geometry)) {
                if (casterMeshes[i] != null) {
                    return false;
                }
                continue;
            }
            Material material = geometry.getMaterial();
            if (casterMeshes[i] != geometry.getMesh() || casterMaterials[i] != material
                    || !materials.get(material).matches(material.getParamValue("AlphaDiscardThreshold"),
                            alphaTexture(material))) {
                return false;
            }
        }
        return true;
    }

    private Group group(AssetManager assets, Float cutoff, Texture2D alpha) {
        for (Group group : groups) {
            if (group.matches(cutoff, alpha)) {
                return group;
            }
        }
        Group group = new Group(assets, cutoff, alpha);
        groups.add(group);
        return group;
    }

    private static Texture2D alphaTexture(Material material) {
        if (material.getParam("AlphaDiscardThreshold") == null) {
            return null;
        }
        String definition = material.getMaterialDef().getAssetName();
        String name = PBR.equals(definition) ? "BaseColorMap" : LIGHTING.equals(definition) ? "DiffuseMap" : "ColorMap";
        Texture texture = material.getParamValue(name);
        return texture instanceof Texture2D ? (Texture2D) texture : null;
    }

    private static boolean eligible(Geometry geometry) {
        Mesh mesh = geometry.getMesh();
        Material material = geometry.getMaterial();
        if (mesh == null || material == null || geometry.isGrouped()
                || geometry instanceof InstancedGeometry || mesh.getInstanceCount() != 1
                || mesh.isAnimated() || mesh.getMorphTargets().length > 0
                || material.getParam("NumberOfBones") != null
                || material.getParam("NumberOfMorphTargets") != null
                || Boolean.TRUE.equals(material.getParamValue("UseInstancing"))
                || hasShadowOverrides(geometry.getWorldMatParamOverrides())) {
            return false;
        }
        String definition = material.getMaterialDef().getAssetName();
        return LIGHTING.equals(definition) || PBR.equals(definition) || UNSHADED.equals(definition);
    }

    public static boolean hasShadowOverrides(Iterable<MatParamOverride> overrides) {
        for (MatParamOverride override : overrides) {
            if (!override.isEnabled()) {
                continue;
            }
            switch (override.getName()) {
                case "AlphaDiscardThreshold":
                case "NumberOfBones":
                case "NumberOfMorphTargets":
                case "UseInstancing":
                case "BaseColorMap":
                case "DiffuseMap":
                case "ColorMap":
                    return true;
                default:
                    break;
            }
        }
        return false;
    }

    private static boolean packable(Mesh mesh) {
        if (mesh.getMode() != Mesh.Mode.Triangles || mesh.getVertexCount() == 0
                || !packableAttribute(mesh, Type.Position, 3)) {
            return false;
        }
        for (int lod = 0; lod < Math.max(1, mesh.getNumLodLevels()); lod++) {
            VertexBuffer buffer = indices(mesh, lod);
            if (buffer == null || !packableUsage(buffer)
                    || buffer.getData() == null || buffer.getData().limit() == 0) {
                return false;
            }
        }
        return true;
    }

    private static boolean packableAttribute(Mesh mesh, Type type, int components) {
        VertexBuffer buffer = mesh.getBuffer(type);
        return buffer != null && packableUsage(buffer) && buffer.getFormat() == VertexBuffer.Format.Float
                && buffer.getData() instanceof FloatBuffer && buffer.getNumComponents() == components
                && buffer.getStride() == 0 && buffer.getOffset() == 0 && !buffer.isInstanced()
                && buffer.getData().limit() == mesh.getVertexCount() * components;
    }

    private static boolean packableUsage(VertexBuffer buffer) {
        return buffer.getUsage() == VertexBuffer.Usage.Static || buffer.getUsage() == VertexBuffer.Usage.Dynamic;
    }

    private static VertexBuffer indices(Mesh mesh, int lod) {
        return mesh.getNumLodLevels() == 0 ? mesh.getBuffer(Type.Index) : mesh.getLodLevel(lod);
    }

    public boolean isStale() {
        return stale || instances.isStale();
    }

    /** Called by the owning ShadowManager on the scene thread for bound or transform changes. */
    public void markInstancesDirty(com.jme3.scene.Spatial spatial) {
        if (!instances.isEmpty()) {
            instances.markDirty(spatial);
        }
    }

    /**
     * Draws compatible entries and leaves the rest in the queue, in their
     * original order, for the shadow renderer's usual PreShadow technique.
     * The caller owns culling and has already bound the shadow camera and state.
     *
     * @return number of casters sent through indexed indirect drawing
     */
    public int draw(RenderManager manager, GeometryList casters, GeometryList fallback) {
        var camera = manager.getCurrentCamera();
        return draw(manager, casters, fallback, camera == null ? 0f
                : camera.getHeight() * Math.abs(camera.getProjectionMatrix().m11) * .5f);
    }

    /**
     * ShadowManager entry point. On the render thread, pass the current light
     * camera's projection scale including its LOD bias. Only the projected
     * size test changes. Visibility uses the unmodified light frustum.
     * @see com.jme3.shadow.LightShadowSettings#setLodBias(float)
     */
    public int draw(RenderManager manager, GeometryList casters, GeometryList fallback, float projectionScale) {
        boolean drawInstances = instances.prepare(manager, casters, projectionScale);
        if (!drawInstances && (groups.isEmpty() || casters.size() < 2)) {
            return 0;
        }
        for (Group group : groups) {
            group.count = 0;
        }
        int count = 0;
        for (int i = 0; i < casters.size(); i++) {
            Geometry geometry = casters.get(i);
            if (drawInstances && instances.draw(manager, geometry)) {
                count++;
                continue;
            }
            if (geometry.isDistanceCulled(manager.getViewCamera())) {
                continue;
            }
            Mesh mesh = geometry.getMesh();
            Source source = sources.get(mesh);
            int lod = manager.getDrawLod(geometry);
            if (source == null || mesh.getMode() != Mesh.Mode.Triangles || !eligible(geometry)) {
                fallback.add(geometry);
                continue;
            }
            Material material = geometry.getMaterial();
            Group group = materials.get(material);
            Float cutoff = material.getParamValue("AlphaDiscardThreshold");
            Texture2D alpha = alphaTexture(material);
            if (group == null || !group.matches(cutoff, alpha)) {
                stale |= cutoff == null || (alpha != null && packableAttribute(mesh, Type.TexCoord, 2));
                fallback.add(geometry);
                continue;
            }
            if (cutoff != null && (source.uv == null || source.uv != mesh.getBuffer(Type.TexCoord)
                    || source.uvRevision != source.uv.getDataRevision())) {
                stale |= packableAttribute(mesh, Type.TexCoord, 2);
                fallback.add(geometry);
                continue;
            }
            if (lod >= source.indices.length || source.positions != mesh.getBuffer(Type.Position)
                    || source.positionRevision != source.positions.getDataRevision()
                    || source.indices[lod] != indices(mesh, lod)
                    || source.indexRevisions[lod] != source.indices[lod].getDataRevision()) {
                stale |= packable(mesh);
                fallback.add(geometry);
                continue;
            }
            group.append(source, lod, geometry);
            count++;
            geometry.queueDistance = Float.NEGATIVE_INFINITY;
        }
        // Explicit backends can finish uploads for every group before the first
        // draw; immediate backends keep their established lazy upload order.
        Renderer renderer = manager.getRenderer();
        uploadRenderer = renderer;
        for (Group group : groups) {
            if (group.count != 0) {
                group.prepare(renderer);
            }
        }
        for (Group group : groups) {
            if (group.count != 0) {
                group.draw(manager);
            }
        }
        return count;
    }

    /**
     * Internal PreShadow submission using one 20-float record per light face
     * (column-major clip matrix and pixel rectangle). Called by the viewport
     * shadow manager on the render thread. False means no draw was issued,
     * so the owner must draw every face with its regular camera and material.
     * @see com.jme3.shadow.ShadowManager#setTileBasedShadowsEnabled(boolean)
     */
    public boolean drawTiled(RenderManager manager, List<Geometry> casters, float[] faces,
            com.jme3.math.Vector2f atlasSize) {
        int views = faces.length / 20;
        if (!prepareTiled(manager, casters, views, false)) {
            return false;
        }
        // Legacy callers have no light bounds. A negative radius disables the coarse test.
        drawPreparedTiled(manager, faces, new float[]{0, 0, 0, -1, 0, views, 0, 0}, atlasSize);
        return true;
    }

    /**
     * Validates the whole caster set on the render thread before allocating tiles.
     * Only a successful reservation permits packing four faces in one square.
     * <pre>{@code
     * // 第一步：在图集装箱之前检查所有投影物，失败时用原有六面相机。
     * if (batch.prepareTiled(manager, casters, views.length / 20, true)) {
     *     // 第二步：同帧深度阶段提交与预检一致的矩阵和灯光范围。
     *     batch.drawPreparedTiled(manager, views, ranges, atlasSize);
     * }
     * }</pre>
     */
    public boolean prepareTiled(RenderManager manager, List<Geometry> casters, int views, boolean tetrahedral) {
        int count = casters.size();
        Renderer renderer = manager.getRenderer();
        var limits = renderer.getLimits();
        // One workgroup per caster, two exact float indices per visible pair.
        int block = limits.getOrDefault(com.jme3.renderer.Limits.ShaderStorageBufferObjectMaxBlockSize, 0);
        // The desktop GL 4.3 backend reports vertex limits but omits the
        // compute-stage entry. Use its minimum only when this entry is absent.
        int computeBlocks = limits.getOrDefault(com.jme3.renderer.Limits.ShaderStorageBufferObjectMaxComputeBlocks,
                renderer.getCaps().contains(com.jme3.renderer.Caps.OpenGL43) ? 8 : 0);
        if (count == 0 || count > 65535 || views <= 0 || views > (1 << 24)
                || count * 96L > block || views * 80L > block || manager.getRenderFilter() != null
                || hasShadowOverrides(manager.getForcedMatParams())
                || limits.getOrDefault(com.jme3.renderer.Limits.ShaderStorageBufferObjectMaxVertexBlocks, 0) < 2
                || computeBlocks < 5
                || count * 8L * views > Math.min(32L << 20, block)) {
            return false;
        }
        // Keep the regular path for animated, masked, instanced or LOD-dependent
        // draws. Validate the entire batch before allocating or submitting it.
        for (Geometry geometry : casters) {
            Mesh mesh = geometry.getMesh();
            Source source = sources.get(mesh);
            if (source == null || !eligible(geometry) || geometry.isIgnoreTransform()
                    || geometry.getMaterial().getParam("AlphaDiscardThreshold") != null
                    || mesh.getNumLodLevels() > 1 || geometry.getLodLevel() != 0
                    || mesh.getMode() != Mesh.Mode.Triangles || geometry.getDistanceCull() > 0f
                    || source.positions != mesh.getBuffer(Type.Position)
                    || source.positionRevision != source.positions.getDataRevision()
                    || source.indices[0] != indices(mesh, 0)
                    || source.indexRevisions[0] != source.indices[0].getDataRevision()
                    || !(geometry.getWorldBound() instanceof com.jme3.bounding.BoundingBox
                    || geometry.getWorldBound() instanceof com.jme3.bounding.BoundingSphere)) {
                return false;
            }
            for (com.jme3.scene.Spatial node = geometry; node != null; node = node.getParent()) {
                if (node.getCullHint() == com.jme3.scene.Spatial.CullHint.Always) {
                    return false;
                }
            }
        }
        uploadRenderer = renderer;
        if (tiled == null) {
            tiled = new TiledShadowBatch(assetManager, packed);
        }
        tiled.reserve(count, views, tetrahedral);
        for (int i = 0; i < count; i++) {
            Geometry geometry = casters.get(i);
            Source source = sources.get(geometry.getMesh());
            tiled.set(i, geometry, source.indexCount[0], source.firstIndex[0], source.baseVertex);
        }
        return true;
    }

    /**
     * Submits a successful {@link #prepareTiled} reservation in the same frame.
     * Each light has two vec4s: world sphere, then face offset/count and padding.
     * Face records contain a column-major matrix and pixel rectangle.
     */
    public void drawPreparedTiled(RenderManager manager, float[] faces, float[] ranges,
            com.jme3.math.Vector2f atlasSize) {
        tiled.draw(manager, faces, ranges, atlasSize);
    }

    /** Discards only the cross-light packet when its viewport stops tiling. */
    public void releaseTiled() {
        if (tiled != null) {
            tiled.release(uploadRenderer);
            tiled = null;
        }
    }

    /** Retire only batch-owned buffers on the render thread before replacing the renderer. */
    @Override
    public void close() {
        releaseTiled();
        if (uploadRenderer == null) {
            return;
        }
        instances.release(uploadRenderer);
        if (!sources.isEmpty()) {
            MeshDrawPlan.releaseBuffer(uploadRenderer, packed.getBuffer(Type.Position));
            MeshDrawPlan.releaseBuffer(uploadRenderer, packed.getBuffer(Type.TexCoord));
            MeshDrawPlan.releaseBuffer(uploadRenderer, packed.getBuffer(Type.Index));
        }
        for (Group group : groups) {
            MeshDrawPlan.releaseBuffer(uploadRenderer, group.commands);
            MeshDrawPlan.releaseBuffer(uploadRenderer, group.transforms);
        }
        uploadRenderer = null;
    }

    private final class Group {
        final Float cutoff;
        final Texture2D alpha;
        final BufferObject commands = new BufferObject();
        final BufferObject transforms = new BufferObject();
        final GpuSceneGeometry packet;
        int count;
        int capacity;
        IntBuffer commandData;
        FloatBuffer transformData;
        int[] sourceVertexCounts;

        Group(AssetManager assets, Float cutoff, Texture2D alpha) {
            this.cutoff = cutoff;
            this.alpha = alpha;
            commands.setAccessHint(BufferObject.AccessHint.Stream);
            transforms.setAccessHint(BufferObject.AccessHint.Stream);
            Geometry source = new Geometry("Managed shadow", packed);
            Material material = new Material(assets, PBR);
            if (cutoff != null) {
                material.setFloat("AlphaDiscardThreshold", cutoff);
                material.setTexture("BaseColorMap", alpha);
            }
            source.setMaterial(material);
            packet = new GpuSceneGeometry(source, commands, transforms, 0, 0);
        }

        boolean matches(Float candidateCutoff, Texture2D candidateAlpha) {
            return Objects.equals(cutoff, candidateCutoff) && alpha == candidateAlpha;
        }

        void append(Source source, int lod, Geometry geometry) {
            if (count == capacity) {
                capacity = Math.max(16, capacity * 2);
                commandData = grow(commands, count * 20, capacity * 20).asIntBuffer();
                transformData = grow(transforms, count * 64, capacity * 64).asFloatBuffer();
                sourceVertexCounts = sourceVertexCounts == null ? new int[capacity]
                        : Arrays.copyOf(sourceVertexCounts, capacity);
            }
            commandData.position(count * 5);
            commandData.put(source.indexCount[lod]).put(1).put(source.firstIndex[lod])
                    .put(source.baseVertex).put(count);
            Matrix4f world = geometry.isIgnoreTransform() ? Matrix4f.IDENTITY : geometry.getWorldMatrix();
            world.fillFloatBuffer(transformData.position(count * 16), true);
            sourceVertexCounts[count] = geometry.getVertexCount();
            count++;
        }

        void prepare(Renderer renderer) {
            commands.getData().position(0).limit(count * 20);
            transforms.getData().position(0).limit(count * 64);
            commands.setUpdateNeeded();
            transforms.setUpdateNeeded();
            renderer.prepareBufferObject(commands);
            renderer.prepareBufferObject(transforms);
        }

        void draw(RenderManager manager) {
            Renderer renderer = manager.getRenderer();
            if (transforms.isUpdateNeeded()) {
                renderer.updateShaderStorageBufferObjectData(transforms);
            }
            packet.enableMultiDraw(packed, count, renderer.getStatistics().isEnabled()
                    ? Arrays.copyOf(sourceVertexCounts, count) : null);
            manager.renderGeometry(packet);
        }
    }

    private static ByteBuffer grow(BufferObject target, int used, int size) {
        ByteBuffer data = BufferUtils.createByteBuffer(size);
        data.put(target.getData().limit(used)).clear();
        target.setData(data);
        BufferUtils.destroyDirectBuffer(data);
        return target.getData().clear();
    }
}
