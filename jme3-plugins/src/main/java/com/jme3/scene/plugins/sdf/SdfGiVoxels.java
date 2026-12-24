package com.jme3.scene.plugins.sdf;

import com.jme3.asset.AssetManager;
import com.jme3.bounding.BoundingBox;
import com.jme3.material.Material;
import com.jme3.material.MaterialParams;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Matrix4f;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import com.jme3.math.Vector4f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.ViewPort;
import com.jme3.renderer.queue.RenderQueue;
import com.jme3.renderer.rgi.RGIBarrier;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mesh;
import com.jme3.scene.RayFluxMode;
import com.jme3.scene.SceneChangeListener;
import com.jme3.scene.Spatial;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.instancing.InstancedGeometry;
import com.jme3.scene.mesh.IndexBuffer;
import com.jme3.scene.shape.Quad;
import com.jme3.shader.VarType;
import com.jme3.shader.bufferobject.BufferObject;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture3D;
import com.jme3.texture.TextureImage;
import com.jme3.texture.VirtualTextureAtlas;
import com.jme3.texture.image.ColorSpace;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * Render-thread mesh snapshot with separate distance and visibility rings. No readbacks.
 * Streaming snapshots can reference a bounded RGB table in the VT_ENABLED voxel
 * variant. Only the plane writer resolves indices. All downstream passes receive
 * the original RGB24 surface layout. Unbinding the table selects the ordinary shader.
 */
final class SdfGiVoxels implements AutoCloseable {
    private static final String PATH = "Common/MatDefs/SdfGi/";
    static final int LIMIT = 1 << 20;

    // Cap both the expanded records and distinct vertex payloads. Never
    // let an unsupported distant mesh invalidate a working local snapshot.
    static boolean canCacheMeshes(List<Spatial> selected, Vector3f eye, int bias) {
        long triangles = 0;
        long vertices = 0;
        Set<Mesh> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Spatial spatial : selected) {
            if (spatial instanceof InstancedGeometry) {
                continue;
            }
            Geometry geometry = (Geometry) spatial;
            Mesh mesh = geometry.getMesh();
            if (seen.add(mesh)) {
                VertexBuffer positions = mesh.getBuffer(VertexBuffer.Type.Position);
                vertices += mesh.getVertexCount();
                if (positions == null || !(positions.getData() instanceof FloatBuffer)
                        || positions.getNumComponents() < 3 || vertices > 4L * LIMIT
                        || (mesh.getMode() != Mesh.Mode.TriangleStrip && mesh.getMode() != Mesh.Mode.Triangles)
                        || mesh.getBuffer(VertexBuffer.Type.BoneIndex) != null) {
                    return false;
                }
            }
            SdfGiMeshBudget.Entry entry = new SdfGiMeshBudget.Entry(geometry, eye);
            entry.addBias(bias);
            triangles += entry.triangles;
            if (triangles > 32L * LIMIT) {
                return false;
            }
        }
        return true;
    }

    private boolean spatialPages;
    private final Vector3f pageCenter = new Vector3f();
    private float pageReach;
    private final int visibilitySize;
    private final boolean halfVisibility;
    private final float yScale;
    private final int propagation;
    private final int firstStride;
    private final int distanceSize;
    private final boolean halfJump;
    private final int distanceBytes;
    private final AssetManager assets;
    private final RenderManager manager;
    private final Renderer renderer;
    private final Material raster;
    private final SdfGiShaderVoxels shader;
    private final Material assemble;
    private final Material patch;
    private final SdfGiDirtyRegion dirty = new SdfGiDirtyRegion();
    private final ArrayList<MeshInput> moved = new ArrayList<>();
    private boolean refreshStatic;
    private boolean snapshotRebuilt;
    private SurfaceAttributeAtlas snapshotCards;
    private final Vector3f snapshotEye = new Vector3f();
    private SdfGiTriangleSlots slots;
    private long selectionRevision;
    private long rawCount;
    private int localEdits;
    private boolean membershipChanged;
    private BufferObject editOrder;
    private int orderEpoch;
    private int orderEnd;
    private final boolean fragmentColor;
    private final BufferObject emptyInputs = new BufferObject();
    private BufferObject virtualColors;
    // Keep the existing single-dispatch path for snapshots that fit. Oversized
    // inputs use independent GPU ranges, never rebinding a rewritten buffer.
    private final class Batch {
        BufferObject triangles;
        SdfGiTriangleBlocks blocks;
        final Vector3f low = new Vector3f();
        final Vector3f high = new Vector3f();
        private final Vector3f corner = new Vector3f();
        boolean pinned;
        final SdfGiTriangleInputs source = shader == null ? null : new SdfGiTriangleInputs();
        int length;
        SdfGiTriangleInputs edits;
        int ranges;
        int changed;
        int firstEdit = LIMIT;
        int endEdit;
        BufferObject changes;

        void relocate(Transform transform, int descriptor, int first, int length) {
            firstEdit = Math.min(firstEdit, first);
            endEdit = Math.max(endEdit, first + length);
            if (changes == null) {
                changes = new BufferObject();
            }
            if (changed == 0) {
                ensureStorage(changes, Math.min(ranges, moved.size()) * 48);
            }
            Vector3f scale = transform.getScale();
            var rotation = transform.getRotation();
            Vector3f translation = transform.getTranslation();
            FloatBuffer data = changes.getData().asFloatBuffer();
            data.position(changed++ * 12);
            data.put(scale.x).put(scale.y).put(scale.z).put(descriptor);
            data.put(rotation.getX()).put(rotation.getY()).put(rotation.getZ()).put(rotation.getW());
            data.put(translation.x).put(translation.y).put(translation.z).put(length);
        }

        void applyChanges() {
            if (changed == 0) {
                return;
            }
            changes.setUpdateNeeded();
            uploaded += changes.getDataSize();
            patch.setShaderStorageBufferObject("TransformChanges", changes);
            patch.setShaderStorageBufferObject("RayFluxCells", source.source);
            patch.setShaderStorageBufferObject("RayFluxRecords", triangles);
            patch.setInt("RangeCount", ranges);
            patch.dispatchCompute(manager, changed, 1, 1);
            renderer.resourceBarrier(RGIBarrier.STORAGE_BUFFER);
            blocks.update(triangles, length, firstEdit, endEdit);
            firstEdit = LIMIT;
            endEdit = 0;
            changed = 0;
        }

        Batch(int length) {
            this.length = length;
            resetBounds();
        }

        void resetBounds() {
            low.set(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY);
            high.set(Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY);
        }

        // Pinning prevents eviction, not culling. Widen the envelope on
        // edits so that no per-instance rescan is needed on the next scroll.
        void include(BoundingBox box) {
            if (box == null) {
                low.set(Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY);
                high.set(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY);
            } else {
                low.minLocal(box.getMin(corner));
                high.maxLocal(box.getMax(corner));
            }
        }

        void allocate() {
            if (triangles != null) {
                return;
            }
            triangles = new BufferObject();
            blocks = new SdfGiTriangleBlocks(assets, manager);
            triangles.initializeEmpty(length * 48);
        }

        boolean overlaps(Vector3f origin, float pitch, float scaleY, int side) {
            float end = (side + 1) * pitch;
            return high.x >= origin.x - pitch && low.x <= origin.x + end
                    && high.y >= (origin.y - pitch) * scaleY && low.y <= (origin.y + end) * scaleY
                    && high.z >= origin.z - pitch && low.z <= origin.z + end;
        }

        boolean touchesStrip(Vector3f origin, float pitch, float scaleY, int size, Vector3f scroll) {
            if (!overlaps(origin, pitch, scaleY, size)) {
                return false;
            }
            if (dirty.active && dirty.intersects(low, high, origin, pitch, scaleY)) {
                return true;
            }
            // A multi-axis scroll exposes a union of slabs. Include one
            // extra cell at the seam for conservative voxelization.
            for (int axis = 0; axis < 3; axis++) {
                float shift = scroll.get(axis);
                float scale = axis == 1 ? scaleY : 1f;
                if (shift > 0 && high.get(axis) >= (origin.get(axis) + (size - shift - 1) * pitch) * scale) {
                    return true;
                }
                if (shift < 0 && low.get(axis) <= (origin.get(axis) + (1 - shift) * pitch) * scale) {
                    return true;
                }
            }
            return false;
        }

        // Only immutable pages can be reconstructed from their original
        // descriptors. Keep centroid captures and transform edits resident.
        void ensureResident() {
            if (triangles != null) {
                return;
            }
            for (Batch donor : batches) {
                if (!donor.pinned && donor.length == length && donor.triangles != null
                        && !donor.overlaps(pageCenter, pageReach, 1f, 0)) {
                    triangles = donor.triangles;
                    blocks = donor.blocks;
                    donor.triangles = null;
                    donor.blocks = null;
                    break;
                }
            }
            allocate();
            assembleTriangles();
            blocks.update(triangles, length);
        }

        void assembleTriangles() {
            assemble(source.source, ranges, length);
        }

        private void assemble(BufferObject data, int descriptors, int work) {
            assemble.setShaderStorageBufferObject("RayFluxCells", data);
            assemble.setShaderStorageBufferObject("RayFluxRecords", triangles);
            assemble.setInt("RangeCount", descriptors);
            assemble.setInt("TriangleCount", work);
            assemble.dispatchCompute(manager, (work + 63) / 64, 1, 1);
            renderer.resourceBarrier(RGIBarrier.STORAGE_BUFFER);
        }

        SdfGiTriangleInputs edit(SdfGiTriangleSlots.Span span) {
            pinned = true;
            ensureResident();
            if (edits == null) {
                edits = new SdfGiTriangleInputs();
            }
            firstEdit = Math.min(firstEdit, span.offset);
            endEdit = Math.max(endEdit, span.offset + span.length);
            return edits;
        }

        void scatter() {
            if (edits == null || edits.triangleCount() == 0) {
                return;
            }
            if (endEdit > triangles.getDataSize() / 48) {
                int capacity = Math.min(LIMIT, Math.max(4096, Math.max(endEdit, length + length / 2)));
                BufferObject old = triangles;
                triangles = new BufferObject();
                triangles.initializeEmpty(capacity * 48);
                assemble(old, 0, length);
                dispose(old);
            }
            length = Math.max(length, endEdit);
            int descriptors = edits.rangeCount();
            int work = edits.triangleCount();
            uploaded += edits.upload();
            assemble(edits.source, descriptors, work);
            blocks.update(triangles, length, firstEdit, endEdit);
            firstEdit = LIMIT;
            endEdit = 0;
        }

        void bind() {
            raster.setShaderStorageBufferObject("VoxelTriangles", triangles);
            raster.setShaderStorageBufferObject("TriangleBounds", blocks.bounds());
        }

        void release() {
            if (edits != null) {
                dispose(edits.source);
            }
            if (changes != null) {
                dispose(changes);
            }
            if (triangles != null) {
                blocks.close();
                dispose(triangles);
            }
            if (source != null) {
                dispose(source.source);
            }
        }
    }

    private final ArrayList<Batch> batches = new ArrayList<>();
    private final BufferObject[] surfacePages;
    private final Vector4f[] distanceGrids;
    private final boolean automatic;
    private boolean paged;
    private final BufferObject surfaces = new BufferObject();
    private final Vector3f surfaceOrigin = new Vector3f();
    private final BufferObject faces = new BufferObject();
    private TextureImage faceImage;
    private final TextureImage[] coarse = new TextureImage[2];
    private final BufferObject scratch = new BufferObject();
    private final BufferObject temporary = new BufferObject();
    // The jump passes must never overwrite the unpropagated ring of seeds.
    private final BufferObject[] seeds;
    private final TextureImage[] owners;
    private final boolean shared;
    private final float probeSpacing;
    private final Vector3f boundsMin = new Vector3f();
    private final Vector3f boundsMax = new Vector3f();
    private boolean planesReady;
    int rasterCells;
    private final TextureImage[] distances;
    private final Vector3f[] minima;
    private final Vector3f[] history;
    final boolean attributes;
    private long cardRevision = -1;
    private Material jump;
    private Material visibility;
    private TextureImage atlas;
    private Geometry debug;
    private int debugLayout;
    private long revision = -1;

    private final Vector3f center = new Vector3f(Float.NaN, 0, 0);
    private final IdentityHashMap<Spatial, GlobalDistanceField.Instance> nearRoots = new IdentityHashMap<>();
    private final ArrayList<Geometry> resident = new ArrayList<>();
    private final ArrayList<MeshInput> inputs = new ArrayList<>();
    private final InputChecks checks = new InputChecks();
    private final float[] checkColor = new float[3];
    private long count;
    long uploaded;
    String reason = "";
    String budgetStatus = "";
    private final SDFGISettings.NearBudgetPolicy policy;
    private final int lodBias;
    // SurfaceSceneIndex returns a new list per query. Reusing its identity
    // avoids walking the entire static catalogue on unchanged frames.
    private List<Spatial> candidates = Collections.emptyList();
    private final Vector3f priorityCenter = new Vector3f();
    private boolean limited;


    SdfGiVoxels(AssetManager assets, RenderManager manager, SDFGISettings options, boolean meshAttributes) {
        this(assets, manager, options, meshAttributes, null);
    }

    SdfGiVoxels(AssetManager assets, RenderManager manager, SDFGISettings options,
            boolean meshAttributes, ViewPort view) {
        automatic = options.isAutomaticVoxelLod();
        policy = options.getNearBudgetPolicy();
        lodBias = options.getVoxelLodBias();
        this.assets = assets;
        this.manager = manager;
        renderer = manager.getRenderer();
        int count = options.getEffectiveGpuDistanceFieldCascades();
        seeds = new BufferObject[count];
        owners = new TextureImage[count];
        distances = new TextureImage[count];
        minima = new Vector3f[count];
        distanceGrids = new Vector4f[count];
        surfacePages = new BufferObject[count];
        for (int i = 0; i < count; i++) {
            distanceGrids[i] = new Vector4f();
            surfacePages[i] = i == 0 ? surfaces : new BufferObject();
        }
        history = new Vector3f[options.getProbeCascades()];
        attributes = meshAttributes;
        shared = options.useSharedVoxelization();
        distanceSize = options.effectiveGpuGridSize();
        halfJump = options.useHalfJumpFlood();
        visibilitySize = options.getVisibilityGridSize();
        shader = view != null && attributes && options.isGpuDistanceField() && options.isShaderVoxelization()
                && SdfGiShaderVoxels.supported(renderer)
                ? new SdfGiShaderVoxels(manager, view, Math.max(distanceSize, visibilitySize)) : null;
        halfVisibility = options.isHalfVisibility() && visibilitySize == 128;
        yScale = options.getYScale();
        propagation = options.getPropagationCells() == 0
                ? (int) Math.ceil(distanceSize * Math.sqrt(3)) : options.getPropagationCells();
        firstStride = Math.min(distanceSize / 2, Integer.highestOneBit(propagation));
        distanceBytes = distanceSize * distanceSize * distanceSize * Integer.BYTES;
        probeSpacing = options.getBaseProbeSpacing();
        raster = new Material(assets, PATH + "Voxelize.j3md");
        assemble = shader == null ? null : new Material(assets, PATH + "TriangleInputs.j3md");
        fragmentColor = shader != null && !options.isTriangleColor();
        patch = shader != null && !fragmentColor && !shared && options.isIncrementalTransforms()
                ? new Material(assets, PATH + "TriangleInputs.j3md") : null;
        if (fragmentColor) {
            raster.setBoolean("BufferOwners", true);
            emptyInputs.initializeEmpty(64);
        }
        // The visibility-only raster writes a single facing mask per cell.
        faces.initializeEmpty(visibilitySize * visibilitySize * visibilitySize * Integer.BYTES);
        raster.setShaderStorageBufferObject("VoxelFaces", faces);
    }

    private static TextureImage volume(Image.Format format, int w, int h, int d, Texture.WrapMode wrap) {
        Texture3D texture = new Texture3D(new Image(format, w, h, d, new ArrayList<>(), ColorSpace.Linear));
        texture.setMinFilter(Texture.MinFilter.BilinearNoMipMaps);
        texture.setMagFilter(Texture.MagFilter.Bilinear);
        texture.setWrap(wrap);
        return new TextureImage(texture, TextureImage.Access.WriteOnly);
    }

    private static ColorRGBA color(Material material, ColorRGBA fallback, String... names) {
        if (material != null) {
            for (String name : names) {
                Object value = material.getParamValue(name);
                if (value instanceof ColorRGBA) {
                    return (ColorRGBA) value;
                }
            }
        }
        return fallback;
    }

    // Three spare floats carry RGB8 reflectance, RGB8 normalized emission and its HDR scale.
    private static int channel(float value) {
        return Math.max(0, Math.min(255, Math.round(255f * value)));
    }

    private static float rgb(ColorRGBA color, float scale) {
        return channel(color.r / scale) | channel(color.g / scale) << 8 | channel(color.b / scale) << 16;
    }

    // Physics can publish an unchanged pose, and streaming can update
    // unrelated texture parameters. Neither changes the triangle payload.
    static final class MeshInput {
        private final RayFluxMode modeAtCapture;
        private BoundingBox retainedPlacements;
        private final Mesh mesh;
        private final Transform transform;
        private final VertexBuffer positions;
        private final VertexBuffer indices;
        private final long positionRevision;
        private final long indexRevision;
        private final Texture emissionMap;
        private final Image emissionImage;
        private final long emissionRevision;
        private final float alphaPower;
        private final Texture baseMap;
        private final Image baseImage;
        private final long imageRevision;
        private final VertexBuffer uv;
        private final long uvRevision;
        private final boolean phong;
        private final int triangles;
        private final Mesh.Mode mode;
        private final int gridSide;
        private final int level;
        private final VertexBuffer lodIndex;
        private final long lodRevision;
        private final float[] color = new float[3];
        private BoundingBox placement;
        private Geometry source;
        private long firstTriangle;
        private int descriptor;
        private int length;
        private List<SdfGiTriangleSlots.Span> spans;
        private SdfGiMeshBudget.Entry entry;
        private int priority;
        private Material material;
        private long revision;

        MeshInput(Geometry geometry) {
            this(geometry, 0);
        }

        MeshInput(Geometry geometry, int level) {
            modeAtCapture = geometry.getRayFluxMode();
            this.level = level;
            lodIndex = level == 0 ? null : geometry.getMesh().getLodLevel(level);
            lodRevision = lodIndex == null ? 0 : lodIndex.getDataRevision();
            mesh = geometry.getMesh();
            transform = geometry.getWorldTransform().clone();
            positions = mesh.getBuffer(VertexBuffer.Type.Position);
            mode = mesh.getMode();
            gridSide = SdfGiTerrainIndices.side(geometry);
            indices = gridSide == 0 ? mesh.getBuffer(VertexBuffer.Type.Index) : null;
            positionRevision = positions.getDataRevision();
            indexRevision = indices == null ? 0 : indices.getDataRevision();
            triangles = mesh.getTriangleCount();
            material = geometry.getMaterial();
            phong = usesPhong(material);
            emissionMap = SdfGiAlbedo.emission(material);
            emissionImage = emissionMap == null ? null : emissionMap.getImage();
            emissionRevision = emissionImage == null ? 0 : emissionImage.getContentRevision();
            alphaPower = emissionPower(material);
            baseMap = SdfGiAlbedo.texture(material);
            baseImage = baseMap == null ? null : baseMap.getImage();
            imageRevision = baseImage == null ? 0 : baseImage.getContentRevision();
            uv = mesh.getBuffer(VertexBuffer.Type.TexCoord);
            uvRevision = uv == null ? 0 : uv.getDataRevision();
            revision = material == null ? 0 : material.getContentRevision();
            readColor(material, color);
        }

        boolean matches(Geometry geometry, float[] scratch) {
            return transform.equals(geometry.getWorldTransform()) && matchesData(geometry, scratch);
        }

        private boolean matchesData(Geometry geometry, float[] scratch) {
            if (geometry.getRayFluxMode() != modeAtCapture) {
                return false;
            }
            Mesh mesh = geometry.getMesh();
            if (level != 0 && (mesh.getNumLodLevels() <= level || mesh.getLodLevel(level) != lodIndex
                    || lodIndex.getDataRevision() != lodRevision)) {
                return false;
            }
            if (mesh.getBuffer(VertexBuffer.Type.Position) != positions
                    || mesh.getMode() != mode
                    || (gridSide != 0 && SdfGiTerrainIndices.side(geometry) != gridSide)
                    || (gridSide == 0 && (mesh.getBuffer(VertexBuffer.Type.Index) != indices
                            || mesh.getTriangleCount() != triangles))
                    || positions.getDataRevision() != positionRevision
                    || (indices != null && indices.getDataRevision() != indexRevision)
                    || mesh.getBuffer(VertexBuffer.Type.BoneIndex) != null) {
                return false;
            }
            Material next = geometry.getMaterial();
            if (baseMap != null && (baseMap.getImage() != baseImage
                    || (baseImage != null && imageRevision != baseImage.getContentRevision()))) {
                return false;
            }
            if (emissionMap != null && (emissionMap.getImage() != emissionImage
                    || (emissionImage != null && emissionRevision != emissionImage.getContentRevision()))) {
                return false;
            }
            if ((baseMap != null || emissionMap != null) && (mesh.getBuffer(VertexBuffer.Type.TexCoord) != uv
                    || (uv != null && uv.getDataRevision() != uvRevision))) {
                return false;
            }
            long version = next == null ? 0 : next.getContentRevision();
            if (next != material || version != revision) {
                readColor(next, scratch);
                if (usesPhong(next) != phong || SdfGiAlbedo.texture(next) != baseMap
                        || SdfGiAlbedo.emission(next) != emissionMap
                        || emissionPower(next) != alphaPower || !java.util.Arrays.equals(color, scratch)) {
                    return false;
                }
                material = next;
                revision = version;
            }
            return true;
        }

        private static boolean usesPhong(Material material) {
            return material != null && material.getMaterialDef() != null
                    && "Common/MatDefs/Light/Lighting.j3md".equals(material.getMaterialDef().getAssetName());
        }

        private static float emissionPower(Material material) {
            Float power = material == null ? null : material.getParamValue("EmissivePower");
            return power == null ? 0f : power;
        }

        private static void readColor(Material material, float[] payload) {
            ColorRGBA diffuse = color(material, ColorRGBA.White, "BaseColor", "Diffuse", "Color");
            ColorRGBA fallback = SdfGiAlbedo.emission(material) == null ? ColorRGBA.Black : ColorRGBA.White;
            ColorRGBA emission = color(material, fallback, "Emissive", "GlowColor");
            float peak = Math.max(1f, Math.max(emission.r, Math.max(emission.g, emission.b)));
            Float power = material == null ? null : material.getParamValue("EmissiveIntensity");
            payload[0] = rgb(diffuse, 1f);
            payload[1] = rgb(emission, peak);
            payload[2] = peak * (power == null ? 1f : power)
                    * (float) Math.pow(emission.a, emissionPower(material));
        }
    }

    private void copyMesh(Geometry geometry, boolean cardOwner, SdfGiMeshBudget.Entry entry,
            SnapshotWriter writer) {
        Mesh mesh = geometry.getMesh();
        IndexBuffer indices = entry == null ? mesh.getIndicesAsList() : entry.indices();
        FloatBuffer source = (FloatBuffer) mesh.getBuffer(VertexBuffer.Type.Position).getData();
        int stride = mesh.getBuffer(VertexBuffer.Type.Position).getNumComponents();
        Vector3f point = new Vector3f();
        Vector3f scale = geometry.getWorldScale();
        boolean flip = scale.x * scale.y * scale.z < 0;
        float[] payload = null;
        boolean phong = false;
        SdfGiAlbedo albedo = null;
        SdfGiAlbedo emission = null;
        if (attributes) {
            MeshInput input = new MeshInput(geometry, entry == null ? 0 : entry.level);
            inputs.add(input);
            payload = input.color;
            phong = input.phong;
            albedo = SdfGiAlbedo.create(input.baseMap, input.uv);
            if (albedo != null && input.material.getParamValue(MaterialParams.VT_TABLE) instanceof VirtualTextureAtlas
                    && (input.material.getParamValue("BaseColorMap") instanceof VirtualTextureAtlas
                    || input.material.getParamValue("DiffuseMap") instanceof VirtualTextureAtlas
                    || input.material.getParamValue("ColorMap") instanceof VirtualTextureAtlas)) {
                if (writer.colors == null) {
                    writer.colors = new SdfGiAlbedo.VirtualColors();
                }
                writer.colors.register(input.baseMap, (int) payload[0], albedo);
            }
            emission = SdfGiAlbedo.create(input.emissionMap, input.uv, input.alphaPower);
        }
        int triangleCount = entry == null ? mesh.getTriangleCount() : entry.triangles;
        for (int i = 0; i < triangleCount; i++) {
            FloatBuffer out = writer.nextTriangle();
            for (int corner = 0; corner < 3; corner++) {
                int offset = stride * indices.get(i * 3 + (flip ? 2 - corner : corner));
                point.set(source.get(offset), source.get(offset + 1), source.get(offset + 2));
                geometry.getWorldTransform().transformVector(point, point);
                float channel = payload == null ? 0f : payload[corner];
                if (corner == 0 && albedo != null) {
                    channel = albedo.triangle(indices, 3 * i, (int) channel);
                } else if (corner == 1 && emission != null) {
                    channel = emission.triangle(indices, 3 * i, (int) channel);
                }
                // The signed 24-bit RGB code fits exactly in a float, including
                // black. Voxelize unpacks the light convention before shading.
                if (corner == 0 && phong) {
                    channel = -1f - channel;
                }
                // Negative emission RGB tags a baked owner without widening the triangle record.
                if (corner == 1 && cardOwner) {
                    channel = -1f - channel;
                }
                out.put(point.x).put(point.y).put(point.z).put(channel);
            }
        }
    }

    // Page boundaries can fall inside one mesh. Keep a single MeshInput per
    // geometry so a split does not invalidate the static snapshot next frame.
    private final class SnapshotWriter {
        private SdfGiAlbedo.VirtualColors colors;
        private int page;
        private FloatBuffer output;

        FloatBuffer nextTriangle() {
            if (output == null || !output.hasRemaining()) {
                output = batches.get(page++).triangles.getData().asFloatBuffer();
            }
            return output;
        }
    }

    private void allocateBatches(long total) {
        int index = 0;
        for (long left = total; left > 0; left -= LIMIT) {
            int length = (int) Math.min(left, LIMIT);
            if (index == batches.size()) {
                batches.add(new Batch(length));
            } else if (batches.get(index).length != length) {
                batches.set(index, new Batch(length)).release();
            }
            Batch page = batches.get(index);
            page.resetBounds();
            page.pinned = !spatialPages || index == 0;
            if (page.pinned) {
                page.allocate();
            }
            index++;
        }
        while (batches.size() > index) {
            batches.remove(batches.size() - 1).release();
        }
        paged = attributes && (fragmentColor || batches.size() > 1);
        if (attributes) {
            // Two signed owners per ring cell. The largest 128^3 level uses
            // 128 MiB, independent of the number of source triangles.
            int bytes = paged ? distanceBytes * 16 : (int) total * 32;
            ensureStorage(surfaces, bytes);
            if (paged) {
                for (int i = 1; i < surfacePages.length; i++) {
                    ensureStorage(surfacePages[i], bytes);
                }
            }
        }
    }

    private static void ensureStorage(BufferObject buffer, int bytes) {
        if (buffer.getDataSize() < bytes) {
            buffer.initializeEmpty(bytes);
            buffer.setUpdateNeeded();
        }
    }

    // One listener per snapshot. Node propagates transform refreshes to its
    // descendants. Resource edits can bypass scene notifications, so poll one
    // representative per shared mesh/material/LOD and all custom geometries.
    static final class InputChecks implements SceneChangeListener {
        private final IdentityHashMap<Spatial, Integer> slots = new IdentityHashMap<>();
        private final Set<Spatial> leaving = Collections.newSetFromMap(new IdentityHashMap<>());
        private final IdentityHashMap<Mesh, java.util.LinkedHashSet<Geometry>> shared = new IdentityHashMap<>();
        private final BitSet resources = new BitSet();
        private final BitSet pending = new BitSet();
        private Spatial root;
        private boolean detached;

        void watch(List<Geometry> geometries, List<MeshInput> inputs) {
            for (int i = 0; i < geometries.size(); i++) {
                Geometry geometry = geometries.get(i);
                if (geometry.getClass() != Geometry.class) {
                    resources.set(i);
                    continue;
                }
                Spatial top = geometry;
                while (top.getParent() != null) {
                    top = top.getParent();
                }
                if (root == null) {
                    root = top;
                } else if (top != root) {
                    resources.set(i);
                    continue;
                }
                register(geometry, i, inputs);
            }
            if (root != null) {
                root.addSceneChangeListener(this);
            }
        }

        void register(Geometry geometry, int index, List<MeshInput> inputs) {
            slots.put(geometry, index);
            MeshInput input = inputs.get(index);
            Set<Geometry> group = shared.computeIfAbsent(input.mesh, key -> new java.util.LinkedHashSet<>());
            MeshInput previous = group.isEmpty() ? null : inputs.get(slots.get(group.iterator().next()));
            boolean sharesData = previous != null && previous.material == input.material
                    && previous.level == input.level;
            if (previous == null || sharesData) {
                group.add(geometry);
            }
            if (!sharesData) {
                resources.set(index);
            }
        }

        void remove(Geometry geometry, ArrayList<Geometry> geometries, ArrayList<MeshInput> inputs) {
            int index = slots.remove(geometry);
            leaving.remove(geometry);
            Mesh mesh = inputs.get(index).mesh;
            Set<Geometry> group = shared.get(mesh);
            if (group != null && group.remove(geometry)) {
                if (group.isEmpty()) {
                    shared.remove(mesh);
                } else if (resources.get(index)) {
                    resources.set(slots.get(group.iterator().next()));
                }
            }
            int last = geometries.size() - 1;
            Geometry tail = geometries.remove(last);
            MeshInput input = inputs.remove(last);
            if (last != index) {
                geometries.set(index, tail);
                inputs.set(index, input);
                slots.replace(tail, index);
                resources.set(index, resources.get(last));
                pending.set(index, pending.get(last));
            }
            resources.clear(last);
            pending.clear(last);
        }

        @Override
        public void sceneChanged(Spatial spatial, Change change) {
            if (change == Change.DETACHING && slots.containsKey(spatial)) {
                leaving.add(spatial);
            } else if (change == Change.DETACHING && !(spatial instanceof Geometry)) {
                // Notifications may no longer reach this root after reparenting.
                detached = true;
            } else if (change == Change.TRANSFORM || change == Change.RENDERING) {
                Integer index = slots.get(spatial);
                if (index != null) {
                    pending.set(index);
                } else if (change == Change.RENDERING && spatial instanceof com.jme3.scene.Node) {
                    // An inherited policy can change without a leaf transform event.
                    pending.set(0, slots.size() + resources.cardinality());
                }
            }
        }

        BitSet begin(List<Geometry> geometries, List<MeshInput> inputs) {
            if (detached || !leaving.isEmpty()) {
                clear();
                watch(geometries, inputs);
                pending.set(0, geometries.size());
            }
            if (root == null) {
                return null;
            }
            pending.or(resources);
            return pending;
        }

        void clear() {
            if (root != null) {
                root.removeSceneChangeListener(this);
                root = null;
            }
            slots.clear();
            leaving.clear();
            shared.clear();
            resources.clear();
            pending.clear();
            detached = false;
        }
    }

    private boolean snapshot(Iterable<Spatial> sources, SurfaceAttributeAtlas cards, Vector3f eye, boolean catalog) {
        refreshStatic = false;
        snapshotEye.set(eye);
        snapshotCards = cards;
        budgetStatus = "";
        limited = false;
        count = 0;
        reason = "";
        Set<Geometry> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        ArrayList<Geometry> meshes = new ArrayList<>();
        long size = 0;
        checks.clear();
        resident.clear();
        inputs.clear();
        for (Spatial root : sources) {
            int before = meshes.size();
            root.depthFirstTraversal(spatial -> {
                if (spatial instanceof Geometry && spatial.getQueueBucket() == RenderQueue.Bucket.Opaque
                        && SurfaceSceneIndex.contributes((Geometry) spatial)
                        && seen.add((Geometry) spatial)) {
                    meshes.add((Geometry) spatial);
                }
            });
            if (!attributes && before == meshes.size()) {
                reason = "no resident mesh";
                return false;
            }
        }
        boolean hasStrip = false;
        for (Geometry geometry : meshes) {
            Mesh mesh = geometry.getMesh();
            VertexBuffer positions = mesh.getBuffer(VertexBuffer.Type.Position);
            boolean strip = mesh.getMode() == Mesh.Mode.TriangleStrip;
            hasStrip |= strip;
            if (positions == null || !(positions.getData() instanceof FloatBuffer)
                    || positions.getNumComponents() < 3 || (!strip && mesh.getMode() != Mesh.Mode.Triangles)
                    || mesh.getBuffer(VertexBuffer.Type.BoneIndex) != null) {
                reason = "unsupported mesh";
                return false;
            }
            size += mesh.getTriangleCount();
        }
        rawCount = size;
        SdfGiMeshBudget plan = null;
        if (shader != null || hasStrip || !automatic || lodBias != 0 || size > LIMIT) {
            plan = new SdfGiMeshBudget(meshes, eye, LIMIT, policy, lodBias, automatic);
            limited = automatic && (plan.omitted != 0 || plan.reduced != 0 && size > LIMIT);
            priorityCenter.set(eye);
            budgetStatus = ", triangles " + size + " -> " + plan.triangles
                    + ", reduced " + plan.reduced + ", omitted " + plan.omitted;
            size = plan.triangles;
            spatialPages = catalog && patch != null && size > LIMIT && !automatic;
            if (spatialPages) {
                // Group nearby static objects once. Subsequent scrolls only
                // test page bounds, never walk the instances in a strip.
                plan.accepted.sort(java.util.Comparator.comparingLong(entry -> pageKey(entry.geometry)));
            }
            meshes.clear();
            for (SdfGiMeshBudget.Entry entry : plan.accepted) {
                meshes.add(entry.geometry);
            }
        }
        if (size == 0 || (automatic && size > LIMIT)) {
            reason = size == 0 ? "empty" : "triangle budget";
            return false;
        }
        if (attributes) {
            resident.addAll(meshes);
        }
        count = size;
        if (shader != null) {
            shader.reset();
            size = 0;
            for (SdfGiMeshBudget.Entry entry : plan.accepted) {
                if (!fragmentColor || !SdfGiShaderVoxels.masked(entry.geometry)) {
                    size += entry.triangles;
                }
            }
        }
        allocateBatches(size);
        long written = 0;
        SnapshotWriter writer = new SnapshotWriter();
        boundsMin.set(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY);
        boundsMax.set(Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY);
        Vector3f corner = new Vector3f();
        for (int i = 0; i < meshes.size(); i++) {
            Geometry geometry = meshes.get(i);
            boolean cardOwner = cards != null && cards.covers(geometry);
            SdfGiMeshBudget.Entry entry = plan == null ? null : plan.accepted.get(i);
            if (shader != null) {
                MeshInput input = new MeshInput(geometry, entry.level);
                inputs.add(input);
                if (fragmentColor && SdfGiShaderVoxels.accepts(geometry)) {
                    shader.add(entry, cardOwner);
                }
                if (!fragmentColor || !SdfGiShaderVoxels.masked(geometry)) {
                    int start = 0;
                    while (start < entry.triangles) {
                        Batch batch = batches.get((int) (written / LIMIT));
                        int length = Math.min(entry.triangles - start, batch.length - (int) (written % LIMIT));
                        // Conservative edge cells can lack a fragment. Give them the
                        // actual terrain blend even in the per-fragment mode.
                        boolean terrain = SdfGiShaderVoxels.centroidMaterial(geometry);
                        if (spatialPages) {
                            if (terrain || !(geometry.getWorldBound() instanceof BoundingBox)) {
                                batch.pinned = true;
                                batch.include(null);
                            } else {
                                batch.include((BoundingBox) geometry.getWorldBound());
                            }
                        }
                        int range = batch.source.add(entry, start, length, cardOwner, input.color, input.baseMap,
                                input.emissionMap, input.alphaPower, input.phong, terrain);
                        if (patch != null && start == 0 && !terrain && input.gridSide == 0
                                && geometry.getWorldBound() instanceof BoundingBox) {
                            input.placement = (BoundingBox) geometry.getWorldBound().clone();
                            input.source = geometry;
                            input.firstTriangle = written;
                            input.descriptor = range;
                            input.length = entry.triangles;
                        }
                        if (terrain) {
                            shader.addCentroids(geometry, batch.source, range, length, cardOwner);
                        }
                        written += length;
                        start += length;
                    }
                }
            } else {
                copyMesh(geometry, cardOwner, entry, writer);
            }
            if (geometry.getWorldBound() instanceof BoundingBox) {
                BoundingBox box = (BoundingBox) geometry.getWorldBound();
                boundsMin.minLocal(box.getMin(corner));
                boundsMax.maxLocal(box.getMax(corner));
            } else {
                boundsMin.set(Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY);
                boundsMax.set(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY);
            }
        }
        if (writer.colors != null) {
            if (virtualColors == null) {
                virtualColors = new BufferObject();
            }
            ensureStorage(virtualColors, writer.colors.bytes());
            writer.colors.write(virtualColors.getData());
            virtualColors.setUpdateNeeded();
            raster.setShaderStorageBufferObject("VtColors", virtualColors);
        } else if (virtualColors != null) {
            raster.clearParam("VtColors");
            dispose(virtualColors);
            virtualColors = null;
        }
        uploaded = 0;
        // Leave a small reserve of recyclable pages outside the initial
        // volume. Allocating a fresh 48 MiB buffer mid-scroll can stall.
        int spare = 2;
        for (Batch batch : batches) {
            if (shader == null) {
                batch.triangles.setUpdateNeeded();
                uploaded += batch.length * 48L;
            } else {
                int ranges = batch.source.rangeCount();
                batch.ranges = ranges;
                uploaded += batch.source.upload();
                if (!batch.pinned && batch.triangles == null && batch.length == LIMIT
                        && !batch.overlaps(eye, pageReach, 1f, 0)) {
                    if (spare == 0) {
                        continue;
                    }
                    spare--;
                }
                batch.allocate();
                batch.assembleTriangles();
                shader.captureCentroids(batch.source, ranges, batch.triangles);
            }
            batch.blocks.update(batch.triangles, batch.length);
        }
        planesReady = false;
        if (shader != null) {
            budgetStatus += ", shader meshes " + shader.size() + ", CPU triangles 0, shader batches "
                    + shader.finish() + ", GPU triangles " + written
                    + (fragmentColor ? ", fragment color" : ", triangle color");
        }
        if (writer.colors != null) {
            uploaded += writer.colors.bytes();
        }
        if (!automatic) {
            budgetStatus += ", GPU batches " + batches.size();
        }
        if (patch != null && !limited && !resident.isEmpty()) {
            checks.watch(resident, inputs);
            if (candidates instanceof SdfGiSelection && cards == null) {
                slots = new SdfGiTriangleSlots(LIMIT, count);
                orderEpoch = 0;
                orderEnd = (int) count;
            }
        }
        return true;
    }

    private boolean reuseInputs() {
        if (shader != null && !shader.inputsUnchanged()) {
            return false;
        }
        BitSet pending = checks.begin(resident, inputs);
        for (int i = pending == null ? 0 : pending.nextSetBit(0); i >= 0 && i < resident.size();
                i = pending == null ? i + 1 : pending.nextSetBit(i + 1)) {
            MeshInput input = inputs.get(i);
            // Shader parameters are checked once per shared material above.
            // Keep checking identity here because proxies share that material.
            if (shader != null && resident.get(i).getMaterial() != input.material) {
                return false;
            }
            Geometry geometry = resident.get(i);
            // Even a replacement mesh with identical buffers breaks sharing.
            if (pending != null && geometry.getMesh() != input.mesh) {
                return false;
            }
            if (!input.matchesData(geometry, checkColor)) {
                return false;
            }
            Transform current = geometry.getWorldTransform();
            if (!input.transform.equals(current)) {
                boolean dynamic = input.modeAtCapture == RayFluxMode.Dynamic;
                if (!dynamic && (patch == null || limited)) {
                    // CPU and fragment snapshots lack transform patches. Defer recapture
                    // until a ring actually needs geometry, keeping both ring histories.
                    refreshStatic = true;
                    continue;
                }
                if (patch == null || limited || input.placement == null || input.length == 0
                        || !(geometry.getWorldBound() instanceof BoundingBox)
                        || mirrored(input.transform) != mirrored(current)
                        || moved.size() >= 65535) {
                    return false;
                }
                if (dynamic && (!dirty.includeInterior(input.placement, boundsMin, boundsMax)
                        || !dirty.includeInterior((BoundingBox) geometry.getWorldBound(), boundsMin, boundsMax))) {
                    return false;
                }
                moved.add(input);
            }
        }
        if (pending != null) {
            pending.clear();
        }
        // Validate the entire snapshot before mutating any resident triangle.
        if (!moved.isEmpty()) {
            for (MeshInput input : moved) {
                if (input.modeAtCapture == RayFluxMode.Static) {
                    // Keep GPU triangles current for future slabs. Only explicit removal
                    // needs to clear any earlier poses still in the retained volume.
                    if (input.retainedPlacements == null) {
                        input.retainedPlacements = (BoundingBox) input.placement.clone();
                    } else {
                        input.retainedPlacements.mergeLocal(input.placement);
                    }
                }
                input.transform.set(input.source.getWorldTransform());
                input.source.getWorldBound().clone(input.placement);
                if (input.spans != null) {
                    continue;
                }
                long first = input.firstTriangle;
                int remaining = input.length;
                int descriptor = input.descriptor;
                while (remaining > 0) {
                    Batch batch = batches.get((int) (first / LIMIT));
                    int length = Math.min(remaining, batch.length - (int) (first % LIMIT));
                    batch.pinned = true;
                    batch.include(input.placement);
                    batch.ensureResident();
                    batch.relocate(input.transform, descriptor, (int) (first % LIMIT), length);
                    remaining -= length;
                    first += length;
                    descriptor = 0;
                }
            }
            for (Batch batch : batches) {
                batch.applyChanges();
            }
            for (MeshInput input : moved) {
                if (input.spans != null) {
                    writeRanges(input);
                }
            }
            if (!paged) {
                planesReady = false;
            }
        }
        return true;
    }

    private void writeRanges(MeshInput input) {
        int start = 0;
        for (SdfGiTriangleSlots.Span span : input.spans) {
            Batch batch = batches.get(span.page);
            batch.include(input.placement);
            SdfGiTriangleInputs edits = batch.edit(span);
            int descriptor = edits.add(input.entry, start, span.length, false, input.color, input.baseMap,
                    input.emissionMap, input.alphaPower, input.phong, false);
            edits.target(descriptor, span.offset, input.priority);
            start += span.length;
        }
    }

    // Only structure changed. Validate before publishing writes so an incompatible
    // edit or a changed LOD budget can still use the normal snapshot path.
    private boolean editMembership(SdfGiSelection selection, Vector3f eye) {
        if (slots == null || selection.revision != selectionRevision + 1 || selection.isEmpty()) {
            return false;
        }
        long live = count;
        long raw = rawCount;
        List<SdfGiTriangleSlots.Span> released = new ArrayList<>();
        List<MeshInput> additions = new ArrayList<>();
        Vector3f corner = new Vector3f();
        boolean refit = false;
        for (Geometry geometry : selection.removed) {
            Integer index = checks.slots.get(geometry);
            if (index == null) {
                return false;
            }
            MeshInput input = inputs.get(index);
            if (input.placement == null || input.length == 0) {
                return false;
            }
            input.placement.getMin(corner);
            refit |= corner.x <= boundsMin.x || corner.y <= boundsMin.y || corner.z <= boundsMin.z;
            input.placement.getMax(corner);
            refit |= corner.x >= boundsMax.x || corner.y >= boundsMax.y || corner.z >= boundsMax.z;
            if (input.retainedPlacements != null) {
                dirty.include(input.retainedPlacements);
            }
            dirty.include(input.placement);
            live -= input.length;
            raw -= input.triangles;
            released.addAll(input.spans == null ? slots.spans(input.firstTriangle, input.length) : input.spans);
        }
        for (Geometry geometry : selection.added) {
            Spatial top = geometry;
            while (top.getParent() != null) {
                top = top.getParent();
            }
            Mesh mesh = geometry.getMesh();
            VertexBuffer position = mesh.getBuffer(VertexBuffer.Type.Position);
            if (top != checks.root || geometry.getClass() != Geometry.class
                    || mesh.getMode() != Mesh.Mode.Triangles || position == null
                    || !(position.getData() instanceof FloatBuffer) || position.getNumComponents() < 3
                    || mesh.getBuffer(VertexBuffer.Type.BoneIndex) != null || mesh.getTriangleCount() <= 0
                    || !(geometry.getWorldBound() instanceof BoundingBox)
                    || SdfGiShaderVoxels.centroidMaterial(geometry)) {
                return false;
            }
            SdfGiMeshBudget.Entry entry = new SdfGiMeshBudget.Entry(geometry, eye);
            entry.addBias(lodBias);
            MeshInput input = new MeshInput(geometry, entry.level);
            input.source = geometry;
            input.entry = entry;
            input.length = entry.triangles;
            input.placement = (BoundingBox) geometry.getWorldBound().clone();
            dirty.include(input.placement);
            additions.add(input);
            live += input.length;
            raw += input.triangles;
        }
        if (live <= 0 || (!paged && live > LIMIT) || (automatic && raw > LIMIT)) {
            return false;
        }
        for (Geometry geometry : selection.removed) {
            checks.remove(geometry, resident, inputs);
        }
        for (MeshInput input : additions) {
            inputs.add(input);
            checks.register(input.source, resident.size(), inputs);
            resident.add(input.source);
        }
        for (SdfGiTriangleSlots.Span span : released) {
            slots.release(span);
        }
        for (MeshInput input : additions) {
            input.spans = slots.allocate(input.length);
            if (!paged) {
                // Spans for one mesh are allocated in ascending order. Start a
                // new rank only on wraparound. Nine bits remain above owner IDs.
                if (input.spans.get(0).offset < orderEnd) {
                    orderEpoch++;
                    if (orderEpoch >= 512) {
                        return false;
                    }
                }
                SdfGiTriangleSlots.Span last = input.spans.get(input.spans.size() - 1);
                orderEnd = last.offset + last.length;
                input.priority = orderEpoch << 23;
            }
        }
        if (!reuseInputs()) {
            return false;
        }
        if (refit) {
            boundsMin.set(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY);
            boundsMax.set(Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY);
            for (Geometry geometry : resident) {
                if (!(geometry.getWorldBound() instanceof BoundingBox)) {
                    boundsMin.set(Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY);
                    boundsMax.set(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY);
                    break;
                }
                BoundingBox box = (BoundingBox) geometry.getWorldBound();
                boundsMin.minLocal(box.getMin(corner));
                boundsMax.maxLocal(box.getMax(corner));
            }
        }
        for (MeshInput input : additions) {
            boundsMin.minLocal(input.placement.getMin(corner));
            boundsMax.maxLocal(input.placement.getMax(corner));
        }
        while (slots.end() > (long) batches.size() * LIMIT) {
            Batch page = new Batch((int) Math.min(LIMIT, slots.end() - (long) batches.size() * LIMIT));
            page.pinned = true;
            page.allocate();
            batches.add(page);
        }
        for (SdfGiTriangleSlots.Span span : released) {
            slots.eraseUnused(span, batches.get(span.page).edit(span));
        }
        for (MeshInput input : additions) {
            writeRanges(input);
        }
        if (!paged) {
            if (orderEpoch > 0 && editOrder == null) {
                editOrder = new BufferObject();
                editOrder.initializeEmpty(LIMIT * Integer.BYTES);
                editOrder.setUpdateNeeded();
                uploaded += editOrder.getDataSize();
                assemble.setShaderStorageBufferObject("EditOrder", editOrder);
            }
            planesReady = false;
        }
        count = live;
        rawCount = raw;
        membershipChanged = true;
        localEdits++;
        budgetStatus = ", triangles " + raw + " -> " + live + ", GPU batches " + batches.size()
                + ", local edits " + localEdits + ", slots " + slots.end();
        return true;
    }

    private static boolean mirrored(Transform transform) {
        Vector3f scale = transform.getScale();
        return scale.x * scale.y * scale.z < 0f;
    }

    private static boolean overlapsNearField(Spatial spatial, Vector3f eye, float extent) {
        if (!(spatial.getWorldBound() instanceof BoundingBox)) {
            return SurfaceSceneIndex.distance(spatial, eye) <= 1.733f * extent;
        }
        BoundingBox box = (BoundingBox) spatial.getWorldBound();
        Vector3f lo = box.getMin(null);
        Vector3f hi = box.getMax(null);
        return lo.x <= eye.x + extent && hi.x >= eye.x - extent
                && lo.y <= eye.y + extent && hi.y >= eye.y - extent
                && lo.z <= eye.z + extent && hi.z >= eye.z - extent;
    }

    private static long pageKey(Geometry geometry) {
        if (geometry.getMesh().getMode() == Mesh.Mode.TriangleStrip
                || !(geometry.getWorldBound() instanceof BoundingBox)) {
            return Long.MIN_VALUE;
        }
        Vector3f center = geometry.getWorldBound().getCenter();
        return ((long) Math.floor(center.x / 128f) << 32) | (Float.floatToIntBits(center.z) & 0xffffffffL);
    }

    boolean prepare(GlobalDistanceField fields, Vector3f eye, List<Spatial> selected, SurfaceAttributeAtlas cards,
            boolean catalog) {
        uploaded = 0;
        rasterCells = 0;
        snapshotRebuilt = false;
        membershipChanged = false;
        moved.clear();
        dirty.reset();
        Iterable<Spatial> sources;
        if (catalog) {
            pageCenter.set(eye);
            float pitch = fields.getCellSize(0) * (64f / distanceSize);
            pageReach = Math.max(Math.scalb(pitch * distanceSize, minima.length - 1),
                    Math.scalb(probeSpacing * SdfGiGrid.SIDE * Math.max(1f, yScale), history.length - 1));
        }
        float cell = Math.max(probeSpacing, fields.getCellSize(1));
        // Retain the same priority order during small movements. Revisit it
        // before the eye moves half the near window, even in a static catalog.
        boolean reprioritize = limited && priorityCenter.distanceSquared(eye) >= 256f * cell * cell;
        if (attributes) {
            long nextRevision = cards == null ? -1 : cards.instanceRevision();
            SdfGiSelection selection = selected instanceof SdfGiSelection ? (SdfGiSelection) selected : null;
            long revision = selection == null ? 0 : selection.revision;
            boolean changed = candidates instanceof SdfGiSelection
                    && selectionRevision != ((SdfGiSelection) candidates).revision;
            boolean reused = !reprioritize && cardRevision == nextRevision && count > 0
                    && (changed ? candidates == selected && editMembership(selection, eye)
                            : (candidates == selected || candidates.equals(selected)) && reuseInputs());
            selectionRevision = revision;
            if (selection != null) {
                selection.added.clear();
                selection.removed.clear();
            }
            if (reused) {
                if (membershipChanged || !moved.isEmpty()) {
                    for (Batch batch : batches) {
                        batch.scatter();
                    }
                }
                candidates = selected;
                return true;
            }
            moved.clear();
            dirty.reset();
            candidates = selected;
            cardRevision = nextRevision;
            sources = selected;
        } else {
            // Only inspect proxies that overlap the rolling near window.
            // A meshless proxy cannot provide GPU triangles.
            boolean stable = revision == fields.instanceRevision();
            if (stable && center.distanceSquared(eye) < 64 * cell * cell) {
                return count > 0;
            }
            center.set(eye);
            revision = fields.instanceRevision();
            IdentityHashMap<Spatial, GlobalDistanceField.Instance> next = new IdentityHashMap<>();
            for (Spatial candidate : fields.candidates()) {
                if (overlapsNearField(candidate, eye, 45 * Math.scalb(cell, Math.max(0, distances.length - 2)))) {
                    next.put(candidate, fields.snapshotOf(candidate));
                }
            }
            if (!reprioritize && nearRoots.equals(next)) {
                return count > 0;
            }
            nearRoots.clear();
            nearRoots.putAll(next);
            sources = nearRoots.keySet();
        }
        java.util.Arrays.fill(minima, null);
        slots = null;
        if (editOrder != null) {
            assemble.clearParam("EditOrder");
            raster.clearParam("EditOrder");
            dispose(editOrder);
            editOrder = null;
        }
        localEdits = 0;
        java.util.Arrays.fill(history, null);
        snapshotRebuilt = true;
        return snapshot(sources, cards, eye, catalog);
    }

    int meshCount() {
        return resident.size();
    }

    // A static transform upload only prepares later slabs. It must not
    // invalidate accumulated light at every live probe.
    boolean hasNewSurfaceData() {
        return uploaded != 0 && (snapshotRebuilt || membershipChanged || !dirty.isEmpty());
    }

    /** Read-only lower corner of the current mesh snapshot. */
    Vector3f boundsMin() {
        return boundsMin;
    }

    /** Read-only upper corner of the current mesh snapshot. */
    Vector3f boundsMax() {
        return boundsMax;
    }

    boolean sharedActive() {
        return shared && minima[0] != null && history[0] != null;
    }

    BufferObject seeds(int level) {
        return seeds[level];
    }

    TextureImage seedOwners(int level) {
        return owners[level];
    }

    private void rasterize(Vector3f origin, float step, Vector3f scroll, int level, Vector3f ring) {
        if (refreshStatic && !snapshot(candidates, snapshotCards, snapshotEye, false)) {
            throw new IllegalStateException("Cannot refresh static RayFlux meshes: " + reason);
        }
        boolean distanceField = level >= 0;
        int size = distanceField ? distanceSize : visibilitySize;
        boolean writePlanes = distanceField && attributes && !planesReady;
        boolean imageSeeds = distanceField && owners[level] != null;
        boolean imageFaces = !distanceField && faceImage != null;
        raster.setBoolean("ImageFaces", imageFaces);
        if (imageFaces) {
            raster.setParam("SeedOwners", VarType.Image3D, faceImage);
        } else if (imageSeeds) {
            raster.setParam("SeedOwners", VarType.Image3D, owners[level]);
        } else {
            raster.setShaderStorageBufferObject("VoxelFaces", distanceField ? seeds[level] : faces);
        }
        raster.setBoolean("LargeGrid", size == 128);
        raster.setVector3("SeedWrap", ring);
        boolean resolve = distanceField && paged;
        if (editOrder != null) {
            if (distanceField) {
                raster.setShaderStorageBufferObject("EditOrder", editOrder);
            } else {
                raster.clearParam("EditOrder");
            }
        }
        if (writePlanes && !resolve && slots != null) {
            ensureStorage(surfaces, (int) slots.end() * 32);
        }
        raster.setBoolean("WritePlanes", writePlanes && !resolve);
        raster.setBoolean("PagedSurface", resolve);
        if (writePlanes || resolve) {
            raster.setShaderStorageBufferObject("SurfaceRecords", surfaceBuffer(level));
        }
        raster.setBoolean("SharedCells", distanceField && shared);
        float scaleY = distanceField ? 1f : yScale;
        raster.setFloat("YMultiplier", 1f / scaleY);
        raster.setVector4("VoxelGrid", new Vector4f(origin.x, origin.y * scaleY, origin.z, 1f / step));
        raster.setVector3("VoxelScroll", scroll);
        dirty.bind(raster);
        if (writePlanes) {
            // Rebuilding at another eye must yield the same plane equations
            // as retaining a rolling window. Use a snapshot-relative origin.
            if (Vector3f.isValidVector(boundsMin) && Vector3f.isValidVector(boundsMax)) {
                surfaceOrigin.set(boundsMin).multLocal(0.5f).addLocal(boundsMax.mult(0.5f));
            } else {
                surfaceOrigin.set(origin);
            }
            raster.setVector3("PlaneOrigin", surfaceOrigin);
            planesReady = true;
        }
        raster.setBoolean("StoreSurface", distanceField && attributes);
        raster.setBoolean("DistanceSeeds", distanceField && !attributes);
        if (batches.isEmpty()) {
            // The clear dispatch never reads triangles, but its descriptors must be valid.
            raster.setShaderStorageBufferObject("VoxelTriangles", emptyInputs);
            raster.setShaderStorageBufferObject("TriangleBounds", emptyInputs);
        } else {
            batches.get(0).bind();
        }
        // Clear and resolve use the same 4x4x4 workgroups. Scrolls are
        // multiples of four cells. Flatten only disjoint multi-axis slabs.
        int groups = size / 4;
        int gx = groups;
        int gy = groups;
        int gz = groups;
        if (dirty.active) {
            gx = (dirty.width() + 3) / 4;
            gy = ((int) (dirty.end.y - dirty.begin.y) + 3) / 4;
            gz = (dirty.depth() + 3) / 4;
            if (scroll.lengthSquared() != 0f) {
                // Voxelize.comp packs the exposed slabs before the disjoint
                // edit blocks. Each page still needs just one resolve.
                gx = changedCells(scroll, size) / 64 + gx * gy * gz;
                gy = 1;
                gz = 1;
            }
        } else if (scroll.y == 0 && scroll.z == 0) {
            gx = Math.abs((int) scroll.x) / 4;
        } else if (scroll.x == 0 && scroll.z == 0) {
            gy = Math.abs((int) scroll.y) / 4;
        } else if (scroll.x == 0 && scroll.y == 0) {
            gz = Math.abs((int) scroll.z) / 4;
        } else {
            gx = changedCells(scroll, size) / 64;
            gy = 1;
            gz = 1;
        }
        // Sparse cascades reuse the GPU bounds. Never walk instance placements
        // per cascade or read back a candidate list to size the dispatch.
        // Spatial pages resolve planes separately. Use the same pipeline
        // for the initial fill and scrolls to avoid a first-motion compile.
        boolean compact = spatialPages || (batches.size() > 1 && !writePlanes
                && (dirty.active || gx * gy * gz < groups * groups * groups));
        raster.setBoolean("CompactBlocks", compact);
        raster.setInt("TriangleCount", 0);
        raster.dispatchCompute(manager, gx, gy, gz);
        int barrier = imageSeeds || imageFaces
                ? RGIBarrier.STORAGE_IMAGE | RGIBarrier.STORAGE_BUFFER : RGIBarrier.STORAGE_BUFFER;
        renderer.resourceBarrier(barrier);
        for (Batch batch : batches) {
            if (spatialPages && !batch.touchesStrip(origin, step, scaleY, size, scroll)) {
                continue;
            }
            if (!batch.pinned) {
                batch.ensureResident();
            }
            batch.bind();
            raster.setInt("TriangleCount", batch.length);
            raster.dispatchCompute(manager, SdfGiTriangleBlocks.rasterGroups(batch.length, compact), 1, 1);
            renderer.resourceBarrier(barrier);
            if (resolve) {
                // Resolve this page before its local triangle IDs can be reused.
                raster.setInt("TriangleCount", -1);
                raster.dispatchCompute(manager, gx, gy, gz);
                renderer.resourceBarrier(barrier);
            }
        }
        if (fragmentColor) {
            shader.draw(distanceField ? seeds[level] : faces, distanceField ? surfaceBuffer(level) : surfaces,
                    origin, step, scaleY, scroll, ring, surfaceOrigin, size, distanceField);
        }
    }

    private static float aligned(float eye, float cell, int size) {
        return ((float) Math.floor(eye / (cell * 8)) * 8 - (size / 2 - 4)) * cell;
    }

    // Keep an enclosed set of surfaces on one lattice when the camera backs
    // away. Leave the seven-cell jump-flood halo clear at both ends.
    static float fittedOrigin(float eye, float cell, float low, float high, int size) {
        float origin = aligned(eye, cell, size);
        float slab = 8f * cell;
        int offset = size / 2 - 4;
        float first = (float) Math.ceil((high / cell - (size - 1 - 7) + offset) / 8f) * slab - offset * cell;
        float last = (float) Math.floor((low / cell - 7 + offset) / 8f) * slab - offset * cell;
        if (first > last) {
            return origin;
        }
        float target = Math.max(first, Math.min(last, origin));
        float limit = size / 2 * cell;
        return Math.max(origin - limit, Math.min(origin + limit, target));
    }

    // Fit compact surfaces on the second grid too. Just enclosing the fine
    // window can crop the rest of a room as soon as its rear wall leaves it.
    // Reserve two scroll slabs for the eye and the snapped CPU far grid.
    static float enclosingOrigin(float eye, float cell, float fine, float low, float high, int size) {
        float origin = aligned(eye, cell, size);
        float slab = 8f * cell;
        int target = Math.round((fittedOrigin(eye, cell, low, high, size) - origin) / slab);
        int limit = size / 16 - 2;
        // A slab spans 16 fine cells. Both grids have size - 1 intervals.
        int offset = Math.round((fine - origin) * 2f / cell);
        int first = Math.max(-limit, -Math.floorDiv(size - 1 - offset, 16));
        int last = Math.min(limit, Math.floorDiv(offset, 16));
        return origin + Math.max(first, Math.min(last, target)) * slab;
    }

    static Vector3f wrap(Vector3f origin, float cell, int size) {
        int mask = size - 1;
        return new Vector3f(Math.round(origin.x / cell) & mask,
                Math.round(origin.y / cell) & mask, Math.round(origin.z / cell) & mask);
    }

    Texture3D distance(int level, float cell, Vector3f eye, Vector4f grid) {
        float x = aligned(eye.x, cell, distanceSize);
        float y = aligned(eye.y, cell, distanceSize);
        float z = aligned(eye.z, cell, distanceSize);
        if (!shared && level == 0) {
            x = fittedOrigin(eye.x, cell, boundsMin.x, boundsMax.x, distanceSize);
            y = fittedOrigin(eye.y, cell, boundsMin.y, boundsMax.y, distanceSize);
            z = fittedOrigin(eye.z, cell, boundsMin.z, boundsMax.z, distanceSize);
        } else if (!shared) {
            x = enclosingOrigin(eye.x, cell, minima[level - 1].x, boundsMin.x, boundsMax.x, distanceSize);
            y = enclosingOrigin(eye.y, cell, minima[level - 1].y, boundsMin.y, boundsMax.y, distanceSize);
            z = enclosingOrigin(eye.z, cell, minima[level - 1].z, boundsMin.z, boundsMax.z, distanceSize);
        }
        grid.set(x, y, z, cell);
        Vector3f previous = minima[level];
        if (dirty.isEmpty() && previous != null
                && previous.x == x && previous.y == y && previous.z == z) {
            return (Texture3D) distances[level].getTexture();
        }
        Vector3f min = new Vector3f(x, y, z);
        float shift = 0.5f * cell;
        Vector3f origin = min.subtract(shift, shift, shift);
        dirty.active = false;
        if (!dirty.isEmpty()) {
            dirty.clip(origin, cell, 1f, distanceSize, 1);
        }
        if (!dirty.active && min.equals(previous)) {
            return (Texture3D) distances[level].getTexture();
        }
        Vector3f scroll = scroll(previous, min, cell, 8, distanceSize);
        if (dirty.active && scroll.lengthSquared() != 0f) {
            dirty.retainOverlap(scroll, distanceSize);
        }
        Vector3f ring = wrap(min, cell, distanceSize);
        if (attributes && !shared && !fragmentColor) {
            // Both owner slabs stay on the GPU. The first jump reads up to
            // 27 pairs per cell, which is costly from a large mapped buffer.
            if (owners[level] == null) {
                owners[level] = atomicVolume(distanceSize, 2);
            }
        } else if (seeds[level] == null) {
            seeds[level] = new BufferObject();
            // The optional high-resolution layer packs 8 six-bit faces in two words.
            int words = (attributes ? 2 : 1) + (shared ? 2 : 0);
            seeds[level].initializeEmpty(distanceBytes * words);
        }
        if (jump == null) {
            jump = new Material(assets, PATH + "Distance.j3md");
            jump.setBoolean("StoreSurface", attributes);
            jump.setBoolean("SharedCells", shared || fragmentColor);
            jump.setBoolean("LargeGrid", distanceSize == 128);
            jump.setBoolean("HalfJump", halfJump);
            jump.setInt("FirstStride", firstStride);
            jump.setFloat("Propagation", propagation);
            if (halfJump) {
                // Keep the 64-cubed ping-pong grids in storage images. All
                // propagation and refinement reads stay on the GPU.
                int side = distanceSize / 2;
                for (int i = 0; i < coarse.length; i++) {
                    Texture3D texture = new Texture3D(new Image(Image.Format.R32UI, side,
                            side, side, new ArrayList<>(), ColorSpace.Linear));
                    texture.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
                    texture.setMagFilter(Texture.MagFilter.Nearest);
                    coarse[i] = new TextureImage(texture, TextureImage.Access.ReadWrite);
                }
            } else {
                scratch.initializeEmpty(distanceBytes);
                temporary.initializeEmpty(distanceBytes);
            }
        }
        if (distances[level] == null) {
            distances[level] = volume(attributes ? Image.Format.RGBA32F : Image.Format.R32F,
                    distanceSize, distanceSize, distanceSize, Texture.WrapMode.Repeat);
        }
        TextureImage target = distances[level];
        rasterize(origin, cell, scroll, level, ring);
        rasterCells += changedCells(scroll, distanceSize) + (dirty.active ? dirty.cells() : 0);
        if (attributes) {
            if (owners[level] == null) {
                jump.setShaderStorageBufferObject("TriangleIds", seeds[level]);
            } else {
                jump.setParam("SeedOwners", VarType.Image3D, owners[level]);
            }
            jump.setShaderStorageBufferObject("SurfaceRecords", surfaceBuffer(level));
            // All levels share the same snapshot-relative plane equations.
            jump.setVector3("FieldOffset", min.subtract(surfaceOrigin));
        }
        jump.setVector3("GridWrap", ring);
        jump.setFloat("CellSize", cell);
        jump.setParam("Distance", VarType.Image3D, target);
        if (halfJump && !attributes) {
            jump.setShaderStorageBufferObject("RawSeeds", seeds[level]);
        }
        int read = 0;
        BufferObject source = temporary;
        BufferObject destination = scratch;
        for (int stride = halfJump ? firstStride * 2 : firstStride; stride > 0; stride >>= 1) {
            if (!halfJump && stride == firstStride && !attributes) {
                source = seeds[level];
            }
            if (halfJump) {
                jump.setParam("CoarseSource", VarType.Image3D, coarse[read]);
                jump.setParam("CoarseTarget", VarType.Image3D, coarse[1 - read]);
                read = 1 - read;
            } else {
                jump.setShaderStorageBufferObject("SourceCells", source);
                jump.setShaderStorageBufferObject("TargetCells", destination);
            }
            jump.setInt("Stride", stride);
            target.setUpdateNeeded();
            dispatchJump(scroll, stride);
            renderer.resourceBarrier(stride == 1 ? RGIBarrier.STORAGE_IMAGE | RGIBarrier.SAMPLED_TEXTURE
                    : halfJump ? RGIBarrier.STORAGE_IMAGE : RGIBarrier.STORAGE_BUFFER);
            source = destination;
            destination = source == scratch ? temporary : scratch;
        }
        minima[level] = min;
        return (Texture3D) target.getTexture();
    }

    // A scroll expresses new logical coordinates in the preceding window.
    // Never wrap a teleport into a small translation.
    static Vector3f scroll(Vector3f previous, Vector3f origin, float cell, int quantum, int size) {
        if (previous == null) {
            return new Vector3f(size, 0, 0);
        }
        Vector3f delta = origin.subtract(previous).divideLocal(cell);
        for (int axis = 0; axis < 3; axis++) {
            int move = Math.round(delta.get(axis));
            // At large coordinates subtracting first can select a different
            // ring slot from the two absolute addresses used by the shaders.
            int oldCell = Math.round(previous.get(axis) / cell);
            int newCell = Math.round(origin.get(axis) / cell);
            if (move <= -size || move >= size || move % quantum != 0
                    || (long) newCell - oldCell != move
                    || (move == 0 && previous.get(axis) != origin.get(axis))) {
                return new Vector3f(size, 0, 0);
            }
            delta.set(axis, move);
        }
        return delta;
    }

    static int changedCells(Vector3f scroll, int size) {
        int overlap = 1;
        for (int axis = 0; axis < 3; axis++) {
            overlap *= size - Math.abs((int) scroll.get(axis));
        }
        return size * size * size - overlap;
    }

    static int retainedGroups(Vector3f scroll, int stride, int size, Vector3f first, Vector3f end) {
        // The output depends on at most 4+2+1 cells in either direction.
        // Scratch must additionally cover every read of the following passes.
        // Round the final seven-cell halo to two full workgroups before
        // expanding it by 1 and 3 for the intermediate reads.
        return retainedShell(scroll, size, first, end, 8 + stride - 1);
    }

    static int retainedShell(Vector3f scroll, int size, Vector3f first, Vector3f end, int halo) {
        first.zero();
        end.set(size / 4, size / 4, size / 4);
        int retained = 1;
        for (int axis = 0; axis < 3; axis++) {
            int move = (int) scroll.get(axis);
            if (move != 0) {
                first.set(axis, (Math.max(0, -move) + halo + 3) / 4);
                end.set(axis, (size - Math.max(0, move) - halo) / 4);
            }
            retained *= Math.max(0, (int) (end.get(axis) - first.get(axis)));
        }
        if (retained == 0) {
            // A full dispatch has no retained box. A negative end.x is
            // reserved for offset local edits in Distance.comp. Leaving the
            // halo here would skip the first X slabs after a rebuild.
            first.zero();
            end.zero();
        }
        return retained;
    }

    private void dispatchJump(Vector3f scroll, int stride) {
        // The last fine pass reads one half-grid neighbor on either side.
        // Round the maximum travel (2 * firstStride - 1) up for the shell.
        boolean coarse = halfJump && stride > 1;
        int size = coarse ? distanceSize / 2 : distanceSize;
        int groups = size / 4;
        Vector3f first = new Vector3f();
        Vector3f end = new Vector3f();
        if (dirty.active && scroll.lengthSquared() == 0f) {
            // Include all reachable seeds, plus the reads of subsequent passes.
            int halo = coarse ? firstStride + stride / 2 : 2 * firstStride + stride - 1;
            float factor = coarse ? 0.5f : 1f;
            for (int axis = 0; axis < 3; axis++) {
                first.set(axis, Math.max(0, (int) (dirty.begin.get(axis) * factor - halo) / 4));
                end.set(axis, Math.min(groups, (int) Math.ceil((dirty.end.get(axis) * factor + halo) / 4)));
            }
            jump.setVector3("RetainedBegin", first);
            jump.setVector3("RetainedEnd", new Vector3f(-1, -1, -1));
            jump.dispatchCompute(manager, (int) (end.x - first.x), (int) (end.y - first.y),
                    (int) (end.z - first.z));
            return;
        }
        // For a simultaneous scroll and edit, propagate from the combined
        // seed grid. Scratch is shared across levels and has no history.
        int retained = dirty.active ? 0 : coarse
                ? retainedShell(scroll.mult(0.5f), size, first, end, firstStride + stride / 2)
                : retainedShell(scroll, size, first, end, 2 * firstStride + stride - 1);
        // Unroll the six disjoint faces of the shell into a single dispatch.
        // On a teleport the shader uses ordinary 3D workgroup coordinates.
        jump.setVector3("RetainedBegin", first);
        jump.setVector3("RetainedEnd", end);
        if (retained == 0) {
            jump.dispatchCompute(manager, groups, groups, groups);
        } else {
            jump.dispatchCompute(manager, groups * groups * groups - retained, 1, 1);
        }
    }

    private BufferObject surfaceBuffer(int level) {
        return paged ? surfacePages[level] : surfaces;
    }

    // Keep the original three bindings for contact shadows and CPU far fields.
    // The probe tracer and voxel inspector additionally receive every GPU ring.
    void updateDistances(float pitch, Vector3f center, Texture[] active, Vector4f[] grids) {
        for (int i = 0; i < distances.length; i++) {
            distance(i, Math.scalb(pitch, i), center, distanceGrids[i]);
        }
        for (int i = 0; i < 3; i++) {
            int level = i == 2 ? distances.length - 1 : Math.min(i, distances.length - 1);
            active[i] = distances[level].getTexture();
            grids[i].set(distanceGrids[level]);
        }
    }

    void bindDistances(Material material) {
        // The editor may retain the same preview material across layout changes.
        var previous = material.getParam("GpuLevels");
        if (previous != null && (Integer) previous.getValue() != distances.length) {
            for (int i = Math.max(2, distances.length); i < (Integer) previous.getValue(); i++) {
                material.clearParam("GpuField" + i);
                material.clearParam("GpuSurfaces" + i);
            }
            if (distances.length <= 2) {
                material.clearParam("GpuGrids");
            }
            material.clearParam("GpuLevels");
        }
        if (distances.length != 2 && material.getParam("GpuLevels") == null) {
            material.setInt("GpuLevels", distances.length);
        }
        if (distances.length > 2) {
            material.setParam("GpuGrids", VarType.Vector4Array, distanceGrids);
            for (int i = 2; i < distances.length; i++) {
                material.setTexture("GpuField" + i, distances[i].getTexture());
            }
        }
    }

    void bindSurface(Material update) {
        update.setBoolean("PagedSurface", paged);
        if (paged) {
            update.setShaderStorageBufferObject("OuterSurfaces", surfacePages[Math.min(1, surfacePages.length - 1)]);
            for (int i = 2; i < surfacePages.length; i++) {
                update.setShaderStorageBufferObject("GpuSurfaces" + i, surfacePages[i]);
            }
        }
        update.setVector3("SurfaceOrigin", surfaceOrigin);
        update.setShaderStorageBufferObject("SdfSurfaces", surfaces);
    }

    private static TextureImage atomicVolume(int side, int layers) {
        Texture3D texture = new Texture3D(new Image(Image.Format.R32UI, side,
                side, layers * side, new ArrayList<>(), ColorSpace.Linear));
        texture.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
        texture.setMagFilter(Texture.MagFilter.Nearest);
        return new TextureImage(texture, TextureImage.Access.ReadWrite);
    }

    void updateVisibility(Vector3f[] origins, float spacing) {
        if (count == 0) {
            return;
        }
        if (visibility == null) {
            int pitch = visibilitySize + 2;
            atlas = volume(Image.Format.RGBA8, pitch * 3, pitch, pitch * origins.length, Texture.WrapMode.EdgeClamp);
            visibility = new Material(assets, PATH + "VoxelVisibility.j3md");
            visibility.setBoolean("LargeGrid", visibilitySize == 128);
            visibility.setBoolean("HalfVisibility", halfVisibility);
            visibility.setParam("VoxelAtlas", VarType.Image3D, atlas);
        }
        // Keep the high-contention atomic face mask on the GPU. Shared seeds
        // and fragment material writes still use the original buffer layout.
        if (faceImage == null && attributes && !fragmentColor && !shared && batches.size() > 1) {
            faceImage = atomicVolume(visibilitySize, 1);
            visibility.setParam("FaceImage", VarType.Image3D, faceImage);
        }
        for (int i = 0; i < origins.length; i++) {
            Vector3f origin = origins[i].mult(1f, 1f / yScale, 1f);
            float step = spacing * (1 << i) * (16f / visibilitySize);
            Vector3f previous = history[i];
            dirty.active = false;
            if (!dirty.isEmpty()) {
                dirty.clip(origin, step, yScale, visibilitySize, visibilitySize / 16);
            }
            if (!dirty.active && origin.equals(previous)) {
                continue;
            }
            Vector3f scroll = scroll(previous, origin, step, visibilitySize / 16, visibilitySize);
            if (dirty.active && scroll.lengthSquared() != 0f) {
                dirty.retainOverlap(scroll, visibilitySize);
            }
            dirty.bind(visibility);
            boolean useSeeds = shared && i < seeds.length && minima[i] != null
                    && containsVisibility(minima[i], origin, step);
            if (useSeeds) {
                // A distance sample at integer grid coordinates owns the two
                // half-sized voxels on either side of its center.
                visibility.setVector3("FineWrap", fineWrap(origin, step));
            } else {
                rasterize(origin, step, scroll, -1, Vector3f.ZERO);
            }
            visibility.setInt("FaceOffset", useSeeds ? (attributes ? 524288 : 262144) : 0);
            if (faceImage == null) {
                visibility.setShaderStorageBufferObject("VoxelFaces", useSeeds ? seeds[i] : faces);
            }
            atlas.setUpdateNeeded();
            visibility.setVector3("VoxelWrap", wrap(origin, step, visibilitySize));
            visibility.setVector3("VoxelScroll", scroll);
            visibility.setInt("Level", i);
            visibility.dispatchCompute(manager, 16, 16, 16);
            renderer.resourceBarrier(RGIBarrier.STORAGE_IMAGE | RGIBarrier.SAMPLED_TEXTURE | RGIBarrier.STORAGE_BUFFER);
            history[i] = origin.clone();
        }
    }

    static boolean containsVisibility(Vector3f minimum, Vector3f origin, float step) {
        for (int axis = 0; axis < 3; axis++) {
            int base = Math.round((origin.get(axis) - minimum.get(axis)) / step) + 1;
            int coarse = Math.round(minimum.get(axis) / (step * 2));
            int fine = Math.round(origin.get(axis) / step);
            if (base < 0 || base > 64 || fine - 2L * coarse + 1 != base) {
                return false;
            }
        }
        return true;
    }

    private static Vector3f fineWrap(Vector3f origin, float step) {
        return new Vector3f((Math.round(origin.x / step) + 1) & 127,
                (Math.round(origin.y / step) + 1) & 127, (Math.round(origin.z / step) + 1) & 127);
    }

    Texture3D atlas() {
        return atlas == null || history[0] == null ? null : (Texture3D) atlas.getTexture();
    }

    void drawSurface(Camera camera, Material material, SdfGiScene scene) {
        if (debug == null) {
            debug = new Geometry("SDFGI cells", new Quad(1, 1));
            debug.updateGeometricState();
        }
        scene.bind(material);
        material.setVector3("Eye", camera.getLocation());
        material.setMatrix4("Inverse", inverseViewRotation(camera));
        material.render(debug, null, manager);
    }

    private static Matrix4f inverseViewRotation(Camera camera) {
        Matrix4f rotation = camera.getViewMatrix().clone();
        rotation.setTranslation(Vector3f.ZERO);
        return camera.getProjectionMatrix().mult(rotation).invertLocal();
    }

    void draw(Camera camera, int mode, Vector4f[] fields) {
        boolean near = fields != null;
        boolean mesh = mode >= 10;
        if ((!near && atlas() == null) || (mesh && !attributes)
                || (near && minima[minima.length - 1] == null)) {
            return;
        }
        if (debug == null) {
            debug = new Geometry("SDFGI cells", new Quad(1, 1));
            debug.updateGeometricState();
        }
        // Keep the visibility atlas and surface buffer out of the other variants.
        int layout = Math.min(mode, 10);
        if (debugLayout != layout) {
            Material cells = new Material(assets, PATH + "Cells.j3md");
            cells.setBoolean("GpuDistance", near);
            cells.setBoolean("MeshSurface", mesh);
            debug.setMaterial(cells);
            debugLayout = layout;
        }
        Material material = debug.getMaterial();
        material.setMatrix4("Inverse", inverseViewRotation(camera));
        int levels = near ? distances.length : history.length;
        if (near) {
            material.setTexture("SdfField0", distances[0].getTexture());
            material.setTexture("SdfField1", distances[Math.min(1, distances.length - 1)].getTexture());
            bindDistances(material);
            if (mesh) {
                bindSurface(material);
                material.setVector4("SdfGrid0", fields[0]);
                material.setVector4("SdfGrid1", fields[1]);
                material.setVector4("SdfGrid2", fields[2]);
                material.setInt("Mode", mode);
            }
        } else {
            material.setTexture("VoxelAtlas", atlas());
            material.setFloat("YMultiplier", 1f / yScale);
        }
        material.setInt("Levels", levels);
        Vector4f[] grids = new Vector4f[levels];
        Vector3f[] wraps = new Vector3f[levels];
        for (int i = 0; i < levels; i++) {
            float step = near ? distanceGrids[i].w : probeSpacing * (1 << i) * (16f / visibilitySize);
            Vector3f origin = near ? minima[i] : history[i];
            Vector3f relative = origin.subtract(camera.getLocation());
            if (!near) {
                relative.y = origin.y - camera.getLocation().y / yScale;
            }
            if (near) {
                // Distance texels represent lattice points, visibility uses cell corners.
                float half = 0.5f * step;
                relative.subtractLocal(half, half, half);
            }
            grids[i] = new Vector4f(relative.x, relative.y, relative.z, 1f / step);
            wraps[i] = wrap(origin, step, near ? distanceSize : visibilitySize);
        }
        material.setParam("Grids", VarType.Vector4Array, grids);
        material.setParam("Wraps", VarType.Vector3Array, wraps);
        material.render(debug, null, manager);
    }

    private void dispose(BufferObject buffer) {
        if (buffer.getId() < 0) {
            renderer.deleteBuffer(buffer);
        }
        buffer.dispose();
    }

    @Override
    public void close() {
        checks.clear();
        if (shader != null) {
            shader.close();
            dispose(emptyInputs);
        }
        candidates = Collections.emptyList();
        snapshotCards = null;
        if (editOrder != null) {
            dispose(editOrder);
        }
        for (Batch batch : batches) {
            batch.release();
        }
        batches.clear();
        for (BufferObject buffer : seeds) {
            if (buffer != null) {
                dispose(buffer);
            }
        }
        for (int i = 1; i < surfacePages.length; i++) {
            dispose(surfacePages[i]);
        }
        if (virtualColors != null) {
            dispose(virtualColors);
        }
        dispose(surfaces);
        dispose(faces);
        dispose(scratch);
        dispose(temporary);
        releaseImages(distances);
        releaseImages(owners);
        releaseImages(coarse);
        releaseImages(atlas, faceImage);
    }

    private void releaseImages(TextureImage... images) {
        for (TextureImage target : images) {
            if (target != null) {
                Image image = target.getTexture().getImage();
                if (image.getId() < 0) {
                    renderer.deleteImage(image);
                }
                image.dispose();
            }
        }
    }
}
