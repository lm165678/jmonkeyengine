package com.jme3.scene.plugins.sdf;

import com.jme3.asset.AssetManager;
import com.jme3.bounding.BoundingBox;
import com.jme3.material.Material;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Matrix4f;
import com.jme3.math.Vector3f;
import com.jme3.math.Vector4f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.queue.RenderQueue;
import com.jme3.renderer.rgi.RGIBarrier;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mesh;
import com.jme3.scene.Spatial;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.mesh.IndexBuffer;
import com.jme3.scene.shape.Quad;
import com.jme3.shader.VarType;
import com.jme3.shader.bufferobject.BufferObject;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture3D;
import com.jme3.texture.TextureImage;
import com.jme3.texture.image.ColorSpace;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/** Render-thread mesh snapshot and shared 64^3 raster scratch. No readbacks. */
final class SdfGiVoxels implements AutoCloseable {
    private static final String PATH = "Common/MatDefs/SdfGi/";
    private static final int LIMIT = 1 << 20;
    private static final int BYTES = 64 * 64 * 64 * Integer.BYTES;
    private static final Vector3f ALL = new Vector3f(64, 0, 0);
    private final AssetManager assets;
    private final RenderManager manager;
    private final Renderer renderer;
    private final Material raster;
    private final BufferObject triangles = new BufferObject();
    private final BufferObject surfaces = new BufferObject();
    private final Vector3f surfaceOrigin = new Vector3f();
    private final BufferObject faces = new BufferObject();
    private final BufferObject scratch = new BufferObject();
    private final BufferObject temporary = new BufferObject();
    // The jump passes must never overwrite the unpropagated ring of seeds.
    private final BufferObject[] seeds = new BufferObject[2];
    private final SdfGiTriangleBlocks blocks;
    private final boolean shared;
    private final float probeSpacing;
    private final Vector3f boundsMin = new Vector3f();
    private final Vector3f boundsMax = new Vector3f();
    private boolean planesReady;
    int rasterCells;
    private final TextureImage[] distances = new TextureImage[2];
    private final Vector3f[] minima = new Vector3f[2];
    private final Vector3f[] history;
    private final boolean attributes;
    private Material jump;
    private Material visibility;
    private TextureImage atlas;
    private Geometry debug;
    private long revision = -1;
    private SurfaceSceneIndex meshIndex;
    private final Vector3f center = new Vector3f(Float.NaN, 0, 0);
    private final IdentityHashMap<Spatial, GlobalDistanceField.Instance> nearRoots = new IdentityHashMap<>();
    private final ArrayList<Geometry> resident = new ArrayList<>();
    private long[] colors = new long[0];
    private int count;
    long uploaded;
    String reason = "";

    SdfGiVoxels(AssetManager assets, RenderManager manager, SDFGISettings options) {
        this.assets = assets;
        this.manager = manager;
        renderer = manager.getRenderer();
        history = new Vector3f[options.getProbeCascades()];
        attributes = options.isGpuDistanceField() && !options.isSurfaceCards();
        shared = options.useSharedVoxelization();
        probeSpacing = options.getBaseProbeSpacing();
        blocks = new SdfGiTriangleBlocks(assets, manager);
        raster = new Material(assets, PATH + "Voxelize.j3md");
        faces.initializeEmpty(attributes ? 2 * BYTES : BYTES);
        raster.setShaderStorageBufferObject("VoxelFaces", faces);
        raster.setShaderStorageBufferObject("VoxelTriangles", triangles);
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

    private void copyMesh(Geometry geometry, FloatBuffer out) {
        Mesh mesh = geometry.getMesh();
        IndexBuffer indices = mesh.getIndicesAsList();
        FloatBuffer source = (FloatBuffer) mesh.getBuffer(VertexBuffer.Type.Position).getData();
        int stride = mesh.getBuffer(VertexBuffer.Type.Position).getNumComponents();
        Vector3f point = new Vector3f();
        Vector3f scale = geometry.getWorldScale();
        boolean flip = scale.x * scale.y * scale.z < 0;
        float[] payload = new float[3];
        if (attributes) {
            Material material = geometry.getMaterial();
            ColorRGBA diffuse = color(material, ColorRGBA.White, "BaseColor", "Diffuse", "Color");
            ColorRGBA emission = color(material, ColorRGBA.Black, "Emissive", "GlowColor");
            float peak = Math.max(1f, Math.max(emission.r, Math.max(emission.g, emission.b)));
            Float power = material == null ? null : material.getParamValue("EmissiveIntensity");
            payload[0] = rgb(diffuse, 1f);
            payload[1] = rgb(emission, peak);
            payload[2] = peak * (power == null ? 1f : power);
        }
        for (int i = 0; i < mesh.getTriangleCount(); i++) {
            for (int corner = 0; corner < 3; corner++) {
                int offset = stride * indices.get(i * 3 + (flip ? 2 - corner : corner));
                point.set(source.get(offset), source.get(offset + 1), source.get(offset + 2));
                geometry.getWorldTransform().transformVector(point, point);
                out.put(point.x).put(point.y).put(point.z).put(payload[corner]);
            }
        }
    }

    private boolean snapshot(Iterable<Spatial> sources) {
        count = 0;
        reason = "";
        Set<Geometry> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        ArrayList<Geometry> meshes = new ArrayList<>();
        long size = 0;
        resident.clear();
        for (Spatial root : sources) {
            int before = meshes.size();
            root.depthFirstTraversal(spatial -> {
                if (spatial instanceof Geometry && spatial.getQueueBucket() == RenderQueue.Bucket.Opaque
                        && seen.add((Geometry) spatial)) {
                    meshes.add((Geometry) spatial);
                }
            });
            if (!attributes && before == meshes.size()) {
                reason = "no resident mesh";
                return false;
            }
        }
        for (Geometry geometry : meshes) {
            Mesh mesh = geometry.getMesh();
            VertexBuffer positions = mesh.getBuffer(VertexBuffer.Type.Position);
            if (positions == null || !(positions.getData() instanceof FloatBuffer)
                    || positions.getNumComponents() < 3 || mesh.getMode() != Mesh.Mode.Triangles
                    || mesh.getBuffer(VertexBuffer.Type.BoneIndex) != null) {
                reason = "unsupported mesh";
                return false;
            }
            size += mesh.getTriangleCount();
        }
        if (size == 0 || size > LIMIT) {
            reason = size == 0 ? "empty" : "triangle budget";
            return false;
        }
        if (attributes) {
            resident.addAll(meshes);
            colors = new long[resident.size()];
            for (int i = 0; i < resident.size(); i++) {
                colors[i] = materialVersion(resident.get(i));
            }
        }
        count = (int) size;
        int bytes = count * 48;
        if (attributes && surfaces.getDataSize() < count * 32) {
            surfaces.initializeEmpty(count * 32);
            surfaces.setUpdateNeeded();
            raster.setShaderStorageBufferObject("SurfaceRecords", surfaces);
        }
        if (triangles.getDataSize() < bytes) {
            triangles.initializeEmpty(bytes);
        }
        FloatBuffer destination = triangles.getData().asFloatBuffer();
        boundsMin.set(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY);
        boundsMax.set(Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY);
        Vector3f corner = new Vector3f();
        for (Geometry geometry : meshes) {
            copyMesh(geometry, destination);
            if (geometry.getWorldBound() instanceof BoundingBox) {
                BoundingBox box = (BoundingBox) geometry.getWorldBound();
                boundsMin.minLocal(box.getMin(corner));
                boundsMax.maxLocal(box.getMax(corner));
            } else {
                boundsMin.set(Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY);
                boundsMax.set(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY);
            }
        }
        triangles.setUpdateNeeded();
        blocks.update(triangles, count);
        raster.setShaderStorageBufferObject("TriangleBounds", blocks.bounds());
        planesReady = false;
        uploaded = triangles.getData().capacity();
        return true;
    }

    private static long materialVersion(Geometry geometry) {
        Material material = geometry.getMaterial();
        return material == null ? 0L : ((long) System.identityHashCode(material) << 32)
                ^ material.getContentRevision();
    }

    private boolean colorsChanged() {
        for (int i = 0; i < resident.size(); i++) {
            if (colors[i] != materialVersion(resident.get(i))) {
                return true;
            }
        }
        return false;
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

    boolean prepare(GlobalDistanceField fields, Spatial root, Vector3f eye) {
        uploaded = 0;
        rasterCells = 0;
        Iterable<Spatial> sources;
        if (attributes) {
            float cell = Math.max(probeSpacing, fields.getCellSize(1));
            if (meshIndex == null) {
                meshIndex = new SurfaceSceneIndex(root, 16 * cell, null);
            } else {
                meshIndex.synchronize();
            }
            // The extra margin keeps the snapshot valid over small camera scrolls.
            boolean stable = meshIndex.getVisitedNodeCount() == 0 && !colorsChanged();
            if (stable && center.distanceSquared(eye) < 64 * cell * cell) {
                return count > 0;
            }
            center.set(eye);
            List<Spatial> selected = meshIndex.query(eye, 72 * cell);
            selected.removeIf(spatial -> spatial.getQueueBucket() != RenderQueue.Bucket.Opaque);
            // Preserve seed IDs across a query refresh only for the same ordered meshes.
            if (stable && count > 0 && resident.equals(selected)) {
                return true;
            }
            sources = selected;
        } else {
            // Keep meshless streamed proxies in the far CPU field. Only a
            // proxy overlapping the rolling near window needs CPU fallback.
            float cell = Math.max(probeSpacing, fields.getCellSize(1));
            boolean stable = revision == fields.instanceRevision();
            if (stable && center.distanceSquared(eye) < 64 * cell * cell) {
                return count > 0;
            }
            center.set(eye);
            revision = fields.instanceRevision();
            IdentityHashMap<Spatial, GlobalDistanceField.Instance> next = new IdentityHashMap<>();
            for (Spatial candidate : fields.candidates()) {
                if (overlapsNearField(candidate, eye, 45 * cell)) {
                    next.put(candidate, fields.snapshotOf(candidate));
                }
            }
            if (nearRoots.equals(next)) {
                return count > 0;
            }
            nearRoots.clear();
            nearRoots.putAll(next);
            sources = nearRoots.keySet();
        }
        java.util.Arrays.fill(minima, null);
        java.util.Arrays.fill(history, null);
        return snapshot(sources);
    }

    int meshCount() {
        return resident.size();
    }

    boolean sharedActive() {
        return shared && minima[0] != null && history[0] != null;
    }

    BufferObject seeds(int level) {
        return seeds[level];
    }

    private void rasterize(Vector3f origin, float step, Vector3f scroll, int level, Vector3f ring) {
        boolean distanceField = level >= 0;
        boolean writePlanes = distanceField && attributes && !planesReady;
        raster.setShaderStorageBufferObject("VoxelFaces", distanceField ? seeds[level] : faces);
        raster.setVector3("SeedWrap", ring);
        raster.setBoolean("WritePlanes", writePlanes);
        raster.setBoolean("SharedCells", distanceField && shared);
        raster.setVector4("VoxelGrid", new Vector4f(origin.x, origin.y, origin.z, 1f / step));
        raster.setVector3("VoxelScroll", scroll);
        if (writePlanes) {
            surfaceOrigin.set(origin);
            planesReady = true;
        }
        raster.setBoolean("StoreSurface", distanceField && attributes);
        raster.setBoolean("DistanceSeeds", distanceField && !attributes);
        raster.setInt("TriangleCount", 0);
        raster.dispatchCompute(manager, 4096, 1, 1);
        renderer.resourceBarrier(RGIBarrier.STORAGE_BUFFER);
        raster.setInt("TriangleCount", count);
        raster.dispatchCompute(manager, (count + 63) / 64, 1, 1);
        renderer.resourceBarrier(RGIBarrier.STORAGE_BUFFER);
    }

    private static float aligned(float eye, float cell) {
        return ((float) Math.floor(eye / (cell * 8)) * 8 - 28) * cell;
    }

    // Keep an enclosed set of surfaces on one lattice when the camera backs
    // away. Leave the seven-cell jump-flood halo clear at both ends.
    static float fittedOrigin(float eye, float cell, float low, float high) {
        float origin = aligned(eye, cell);
        float slab = 8f * cell;
        float first = (float) Math.ceil((high / cell - (63 - 7) + 28) / 8f) * slab - 28f * cell;
        float last = (float) Math.floor((low / cell - 7 + 28) / 8f) * slab - 28f * cell;
        if (first > last) {
            return origin;
        }
        float target = Math.max(first, Math.min(last, origin));
        return Math.max(origin - 4f * slab, Math.min(origin + 4f * slab, target));
    }

    // A fitted fine window spans 32 middle cells. At the maximum offset
    // one additional scroll slab suffices to keep it inside the middle grid.
    static float enclosingOrigin(float eye, float cell, float fine) {
        float origin = aligned(eye, cell);
        if (fine < origin) {
            return origin - 8f * cell;
        }
        if (fine > origin + 32f * cell) {
            return origin + 8f * cell;
        }
        return origin;
    }

    private static Vector3f wrap(Vector3f origin, float cell) {
        return new Vector3f(Math.round(origin.x / cell) & 63,
                Math.round(origin.y / cell) & 63, Math.round(origin.z / cell) & 63);
    }

    Texture3D distance(int level, float cell, Vector3f eye, Vector4f grid) {
        float x = aligned(eye.x, cell);
        float y = aligned(eye.y, cell);
        float z = aligned(eye.z, cell);
        if (!shared && level == 0) {
            x = fittedOrigin(eye.x, cell, boundsMin.x, boundsMax.x);
            y = fittedOrigin(eye.y, cell, boundsMin.y, boundsMax.y);
            z = fittedOrigin(eye.z, cell, boundsMin.z, boundsMax.z);
        } else if (!shared) {
            x = enclosingOrigin(eye.x, cell, minima[0].x);
            y = enclosingOrigin(eye.y, cell, minima[0].y);
            z = enclosingOrigin(eye.z, cell, minima[0].z);
        }
        grid.set(x, y, z, cell);
        Vector3f previous = minima[level];
        if (previous != null && previous.x == x && previous.y == y && previous.z == z) {
            return (Texture3D) distances[level].getTexture();
        }
        Vector3f min = new Vector3f(x, y, z);
        Vector3f scroll = scroll(previous, min, cell, 8);
        Vector3f ring = wrap(min, cell);
        if (seeds[level] == null) {
            seeds[level] = new BufferObject();
            // The optional high-resolution layer packs 8 six-bit faces in two words.
            int words = (attributes ? 2 : 1) + (shared ? 2 : 0);
            seeds[level].initializeEmpty(BYTES * words);
        }
        if (jump == null) {
            jump = new Material(assets, PATH + "Distance.j3md");
            jump.setBoolean("StoreSurface", attributes);
            scratch.initializeEmpty(BYTES);
            temporary.initializeEmpty(BYTES);
        }
        if (distances[level] == null) {
            distances[level] = volume(attributes ? Image.Format.RGBA32F : Image.Format.R32F,
                    64, 64, 64, Texture.WrapMode.Repeat);
        }
        TextureImage target = distances[level];
        float shift = 0.5f * cell;
        rasterize(min.subtract(shift, shift, shift), cell, scroll, level, ring);
        rasterCells += changedCells(scroll);
        if (attributes) {
            jump.setShaderStorageBufferObject("TriangleIds", seeds[level]);
        }
        jump.setVector3("GridWrap", ring);
        jump.setFloat("CellSize", cell);
        jump.setParam("Distance", VarType.Image3D, target);
        for (int stride = 4; stride > 0; stride >>= 1) {
            jump.setShaderStorageBufferObject("SourceCells", stride == 4 ? seeds[level] : stride == 2 ? scratch : temporary);
            jump.setShaderStorageBufferObject("TargetCells", stride == 2 ? temporary : scratch);
            jump.setInt("Stride", stride);
            target.setUpdateNeeded();
            dispatchJump(scroll, stride);
            renderer.resourceBarrier(stride == 1 ? RGIBarrier.STORAGE_IMAGE | RGIBarrier.SAMPLED_TEXTURE
                    : RGIBarrier.STORAGE_BUFFER);
        }
        minima[level] = min;
        return (Texture3D) target.getTexture();
    }

    // A scroll expresses new logical coordinates in the preceding window.
    // Never wrap a teleport into a small translation.
    static Vector3f scroll(Vector3f previous, Vector3f origin, float cell, int quantum) {
        if (previous == null) {
            return ALL;
        }
        Vector3f delta = origin.subtract(previous).divideLocal(cell);
        for (int axis = 0; axis < 3; axis++) {
            int move = Math.round(delta.get(axis));
            // At large coordinates subtracting first can select a different
            // ring slot from the two absolute addresses used by the shaders.
            int oldCell = Math.round(previous.get(axis) / cell);
            int newCell = Math.round(origin.get(axis) / cell);
            if (move <= -64 || move >= 64 || move % quantum != 0
                    || (long) newCell - oldCell != move
                    || (move == 0 && previous.get(axis) != origin.get(axis))) {
                return ALL;
            }
            delta.set(axis, move);
        }
        return delta;
    }

    static int changedCells(Vector3f scroll) {
        int overlap = 1;
        for (int axis = 0; axis < 3; axis++) {
            overlap *= 64 - Math.abs((int) scroll.get(axis));
        }
        return 64 * 64 * 64 - overlap;
    }

    private void dispatchJump(Vector3f scroll, int stride) {
        // The output depends on at most 4+2+1 cells in either direction.
        // Scratch must additionally cover every read of the following passes.
        // Round the final seven-cell halo to two full workgroups before
        // expanding it by 1 and 3 for the intermediate reads.
        int halo = 8 + stride - 1;
        Vector3f first = new Vector3f();
        Vector3f end = new Vector3f(16, 16, 16);
        int retained = 1;
        for (int axis = 0; axis < 3; axis++) {
            int move = (int) scroll.get(axis);
            if (move != 0) {
                first.set(axis, (Math.max(0, -move) + halo + 3) / 4);
                end.set(axis, (64 - Math.max(0, move) - halo) / 4);
            }
            retained *= Math.max(0, (int) (end.get(axis) - first.get(axis)));
        }
        // Unroll the six disjoint faces of the shell into a single dispatch.
        // On a teleport the shader uses ordinary 3D workgroup coordinates.
        jump.setVector3("RetainedBegin", first);
        jump.setVector3("RetainedEnd", end);
        if (retained == 0) {
            jump.dispatchCompute(manager, 16, 16, 16);
        } else {
            jump.dispatchCompute(manager, 4096 - retained, 1, 1);
        }
    }

    void bindSurface(Material update) {
        update.setVector3("SurfaceOrigin", surfaceOrigin);
        update.setShaderStorageBufferObject("SdfSurfaces", surfaces);
    }

    void updateVisibility(Vector3f[] origins, float spacing) {
        if (count == 0) {
            return;
        }
        if (visibility == null) {
            atlas = volume(Image.Format.RGBA8, 198, 66, 66 * origins.length, Texture.WrapMode.EdgeClamp);
            visibility = new Material(assets, PATH + "VoxelVisibility.j3md");
            visibility.setShaderStorageBufferObject("VoxelFaces", faces);
            visibility.setParam("VoxelAtlas", VarType.Image3D, atlas);
        }
        for (int i = 0; i < origins.length; i++) {
            Vector3f origin = origins[i];
            if (origin.equals(history[i])) {
                continue;
            }
            float step = spacing * (1 << i) * 0.25f;
            Vector3f scroll = scroll(history[i], origin, step, 4);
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
            visibility.setShaderStorageBufferObject("VoxelFaces", useSeeds ? seeds[i] : faces);
            atlas.setUpdateNeeded();
            visibility.setVector3("VoxelWrap", wrap(origin, step));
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

    void draw(Camera camera, float spacing) {
        if (atlas() == null) {
            return;
        }
        if (debug == null) {
            debug = new Geometry("SDFGI cells", new Quad(1, 1));
            debug.setMaterial(new Material(assets, PATH + "Cells.j3md"));
            debug.updateGeometricState();
        }
        Material material = debug.getMaterial();
        Matrix4f rotation = camera.getViewMatrix().clone();
        rotation.setTranslation(Vector3f.ZERO);
        material.setMatrix4("Inverse", camera.getProjectionMatrix().mult(rotation).invertLocal());
        material.setTexture("VoxelAtlas", atlas());
        material.setInt("Levels", history.length);
        Vector4f[] grids = new Vector4f[history.length];
        Vector3f[] wraps = new Vector3f[history.length];
        for (int i = 0; i < history.length; i++) {
            float step = spacing * (1 << i) * 0.25f;
            Vector3f relative = history[i].subtract(camera.getLocation());
            grids[i] = new Vector4f(relative.x, relative.y, relative.z, 1f / step);
            wraps[i] = wrap(history[i], step);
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
        if (meshIndex != null) {
            meshIndex.close();
        }
        blocks.close();
        for (BufferObject buffer : seeds) {
            if (buffer != null) {
                dispose(buffer);
            }
        }
        dispose(triangles);
        dispose(surfaces);
        dispose(faces);
        dispose(scratch);
        dispose(temporary);
        for (TextureImage target : new TextureImage[]{atlas, distances[0], distances[1]}) {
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
