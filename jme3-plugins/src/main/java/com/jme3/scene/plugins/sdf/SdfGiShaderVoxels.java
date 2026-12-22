package com.jme3.scene.plugins.sdf;

import com.jme3.bounding.BoundingBox;
import com.jme3.material.Material;
import com.jme3.material.MatParam;
import com.jme3.material.MatParamOverride;
import com.jme3.material.RenderState;
import com.jme3.math.Vector3f;
import com.jme3.math.Vector4f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.Caps;
import com.jme3.renderer.Limits;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.ViewPort;
import com.jme3.renderer.rgi.RGIBarrier;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mesh;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.instancing.InstancedGeometry;
import com.jme3.scene.mesh.IndexBuffer;
import com.jme3.shader.VarType;
import com.jme3.shader.bufferobject.BufferObject;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.util.BufferUtils;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Orthographic material draws for dirty regions of the two mesh distance rings. */
final class SdfGiShaderVoxels {
    private static final String TECHNIQUE = "Voxelization";
    private static final Vector3f[] AXES = {Vector3f.UNIT_X, Vector3f.UNIT_Y, Vector3f.UNIT_Z};

    private final RenderManager manager;
    private final ViewPort view;
    private final RenderState state = new RenderState();
    private final FrameBuffer target;
    private final Camera camera;
    private final ArrayList<Geometry> draws = new ArrayList<>();
    private final ArrayList<Geometry> cutouts = new ArrayList<>();
    private final Map<Material, Material> regular = new IdentityHashMap<>();
    private final Map<Material, Material> covered = new IdentityHashMap<>();
    private final Map<Integer, VertexBuffer> grids = new HashMap<>();
    private final Map<List<?>, ArrayList<Geometry>> groups = new LinkedHashMap<>();
    private final Map<Material, SurfaceInputs> surfaces = new IdentityHashMap<>();
    private final Map<Texture, Image> textures = new IdentityHashMap<>();
    private final Map<Image, Long> revisions = new IdentityHashMap<>();
    private final Map<Integer, Mesh> points = new HashMap<>();
    private final Map<SdfGiTriangleInputs, List<Geometry>> centroids = new IdentityHashMap<>();
    private int instances;

    static boolean supported(Renderer renderer) {
        return renderer.getCaps().contains(Caps.GLSL430)
                && renderer.getCaps().contains(Caps.ShaderStorageBufferObject)
                && renderer.getLimits().getOrDefault(Limits.ShaderStorageBufferObjectMaxFragmentBlocks, 2) >= 2;
    }

    SdfGiShaderVoxels(RenderManager manager, ViewPort view, int size) {
        this.manager = manager;
        this.view = view;
        // Two samples per cell in each projected dimension reduce cracks on slopes.
        int resolution = size * 2;
        camera = new Camera(resolution, resolution);
        camera.setParallelProjection(true);
        target = new FrameBuffer(resolution, resolution, 1);
        target.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.RGBA8));
        state.setColorWrite(false);
        state.setDepthWrite(false);
        state.setDepthTest(false);
        state.setFaceCullMode(RenderState.FaceCullMode.Off);
    }

    void reset() {
        draws.clear();
        cutouts.clear();
        centroids.clear();
        regular.clear();
        covered.clear();
        groups.clear();
        surfaces.clear();
        textures.clear();
        revisions.clear();
        instances = 0;
    }

    // GiProbeSet.Binding installs these receiver inputs for the draw and
    // restores them afterwards. Neither operation changes the voxel surface.
    private static boolean probeBinding(String name) {
        switch (name) {
            case "GiIrradiance":
            case "GiMoments":
            case "GiVolumeData":
            case "GiVolumeCount":
            case "GiTextureSize":
            case "GiBias":
            case "GiEnabled":
            case "GiSkyVisibility":
            case "GiVolumeDataHeight":
                return true;
            default:
                return false;
        }
    }

    static final class SurfaceInputs {
        private final IdentityHashMap<MatParam, Long> parameters = new IdentityHashMap<>();
        private long revision;

        SurfaceInputs(Material material) {
            revision = material.getInputChangeTracker().getRevision();
            for (MatParam param : material.getParams()) {
                if (!probeBinding(param.getName())) {
                    parameters.put(param, param.getChangeTracker().getRevision());
                }
            }
        }

        boolean matches(Material material) {
            long current = material.getInputChangeTracker().getRevision();
            if (current == revision) {
                return true;
            }
            int count = 0;
            var values = material.getParamsMap();
            for (int i = 0; i < values.size(); i++) {
                MatParam param = values.getValue(i);
                if (probeBinding(param.getName())) {
                    continue;
                }
                Long previous = parameters.get(param);
                if (previous == null || previous != param.getChangeTracker().getRevision()) {
                    return false;
                }
                count++;
            }
            if (count != parameters.size()) {
                return false;
            }
            revision = current;
            return true;
        }
    }

    boolean inputsUnchanged() {
        for (var entry : surfaces.entrySet()) {
            if (!entry.getValue().matches(entry.getKey())) {
                return false;
            }
        }
        // Terrain weights and layer maps can change without replacing the
        // material. Inspect shared resources once, independent of instance count.
        for (Map.Entry<Texture, Image> entry : textures.entrySet()) {
            if (entry.getKey().getImage() != entry.getValue()) {
                return false;
            }
        }
        for (Map.Entry<Image, Long> entry : revisions.entrySet()) {
            if (entry.getKey().getContentRevision() != entry.getValue()) {
                return false;
            }
        }
        return true;
    }

    int size() {
        return instances;
    }

    int finish() {
        for (ArrayList<Geometry> group : groups.values()) {
            Geometry first = group.get(0);
            if (group.size() == 1) {
                draws.add(first);
                continue;
            }
            InstancedGeometry batch = new InstancedGeometry(first.getName());
            batch.setMaxNumInstances(group.size());
            batch.setMesh(first.getMesh());
            batch.setMaterial(first.getMaterial());
            batch.addMatParamOverride(new MatParamOverride(VarType.Boolean, "UseInstancing", true));
            if (first.getLodLevel() > 0) {
                batch.setLodLevel(first.getLodLevel());
            }
            for (Geometry proxy : group) {
                batch.addInstance(proxy);
            }
            batch.updateGeometricState();
            batch.updateInstances(null);
            draws.add(batch);
        }
        groups.clear();
        // The compute raster keeps the last triangle in a cell. Material draws
        // use a first-writer claim, so visit batches in reverse source order.
        Collections.reverse(draws);
        for (Geometry proxy : draws) {
            if (masked(proxy.getMaterial())) {
                cutouts.add(proxy);
            }
        }
        return draws.size();
    }

    static boolean centroidMaterial(Geometry geometry) {
        return accepts(geometry) && geometry.getMaterial().getMaterialDef()
                .getMaterialParam("RayFluxTriangle") != null;
    }

    static boolean masked(Geometry geometry) {
        return accepts(geometry) && masked(geometry.getMaterial());
    }

    private static boolean masked(Material material) {
        String name = material.getMaterialDef().getAssetName();
        return material.getParam("AlphaDiscardThreshold") != null || name != null && name.contains("Foliage");
    }

    static boolean accepts(Geometry source) {
        Material material = source.getMaterial();
        return material != null && material.getMaterialDef().getTechniqueDefs(TECHNIQUE) != null;
    }

    private static VertexBuffer indexBuffer(IndexBuffer indices) {
        IntBuffer data = BufferUtils.createIntBuffer(indices.size());
        for (int i = 0; i < indices.size(); i++) {
            data.put(indices.get(i));
        }
        data.flip();
        VertexBuffer buffer = new VertexBuffer(VertexBuffer.Type.Index);
        buffer.setupData(VertexBuffer.Usage.Static, 3, VertexBuffer.Format.UnsignedInt, data);
        return buffer;
    }

    void add(SdfGiMeshBudget.Entry entry, boolean cardOwner) {
        Geometry source = entry.geometry;
        Mesh mesh = source.getMesh();
        int side = SdfGiTerrainIndices.side(source);
        if (side != 0) {
            mesh = mesh.clone();
            mesh.clearBuffer(VertexBuffer.Type.Index);
            mesh.setMode(Mesh.Mode.Triangles);
            mesh.setBuffer(grids.computeIfAbsent(side, key -> indexBuffer(entry.indices())));
        }
        // Keep world-space transforms, but never change the live technique, LOD,
        // instancing or storage bindings of objects already in the render queue.
        Geometry proxy = new Geometry(source.getName(), mesh);
        proxy.setLocalTransform(source.getWorldTransform().clone());
        Material material = material(source, cardOwner);
        proxy.setMaterial(material);
        for (var override : source.getWorldMatParamOverrides()) {
            if (!"UseInstancing".equals(override.getName())) {
                proxy.addMatParamOverride(override);
            }
        }
        if (entry.level > 0) {
            proxy.setLodLevel(entry.level);
        }
        proxy.updateGeometricState();
        instances++;
        if (side == 0 && proxy.getWorldMatParamOverrides().isEmpty()
                && material.getMaterialDef().getMaterialParam("UseInstancing") != null
                && material.getMaterialDef().getTechniqueDefs(TECHNIQUE).get(0)
                        .getShaderParamDefine("UseInstancing") != null) {
            List<?> group = List.of(mesh, material, entry.level);
            groups.computeIfAbsent(group, key -> new ArrayList<>()).add(proxy);
        } else {
            draws.add(proxy);
        }
    }

    private Material material(Geometry source, boolean cardOwner) {
        return (cardOwner ? covered : regular).computeIfAbsent(source.getMaterial(), original -> {
            surfaces.computeIfAbsent(original, SurfaceInputs::new);
            for (var param : original.getParams()) {
                // Streaming page residency and light probe updates do not edit
                // the source surface. Do not invalidate both rings for those.
                if (param.getValue() instanceof Texture && !param.getName().startsWith("Gi")
                        && !param.getName().startsWith("Vt")) {
                    Texture texture = (Texture) param.getValue();
                    Image image = texture.getImage();
                    textures.put(texture, image);
                    if (image != null) {
                        revisions.put(image, image.getContentRevision());
                    }
                }
            }
            Material copy = original.clone();
            if (copy.getParam("UseInstancing") != null) {
                copy.clearParam("UseInstancing");
            }
            return copy;
        });
    }

    // One point invokes the terrain material once per GI triangle, independent
    // of camera projection and of the terrain's live strip LOD.
    void addCentroids(Geometry geometry, SdfGiTriangleInputs source, int range, int length, boolean card) {
        int width = target.getWidth();
        int capacity = width * width;
        for (int start = 0; start < length; start += capacity) {
            Mesh mesh = points.computeIfAbsent(Math.min(capacity, length - start), count -> {
                Mesh result = new Mesh();
                result.setMode(Mesh.Mode.Points);
                result.setBuffer(VertexBuffer.Type.Position, 3, BufferUtils.createFloatBuffer(count * 3));
                result.updateBound();
                return result;
            });
            Geometry proxy = new Geometry(geometry.getName(), mesh);
            proxy.setLocalTransform(geometry.getWorldTransform().clone());
            Material copy = material(geometry, card).clone();
            copy.setBoolean("RayFluxTriangle", true);
            copy.setVector4("RayFluxOrigin", new Vector4f(0, 0, 0, card ? 1f : 0f));
            copy.setVector4("RayFluxWrap", new Vector4f(range, 0, start, width));
            proxy.setMaterial(copy);
            for (var override : geometry.getWorldMatParamOverrides()) {
                if (!"UseInstancing".equals(override.getName())) {
                    proxy.addMatParamOverride(override);
                }
            }
            proxy.updateGeometricState();
            centroids.computeIfAbsent(source, ignored -> new ArrayList<>()).add(proxy);
        }
    }

    void captureCentroids(SdfGiTriangleInputs source, int ranges, BufferObject triangles) {
        List<Geometry> jobs = centroids.remove(source);
        if (jobs == null) {
            return;
        }
        render(() -> {
            manager.setCamera(camera, false);
            for (Geometry job : jobs) {
                Material copy = job.getMaterial();
                copy.setShaderStorageBufferObject("RayFluxCells", source.source);
                copy.setShaderStorageBufferObject("RayFluxRecords", triangles);
                Vector4f range = copy.getParamValue("RayFluxWrap");
                range.y = ranges * SdfGiTriangleInputs.STRIDE;
                manager.renderGeometry(job);
            }
        });
    }

    void draw(BufferObject cells, BufferObject records, Vector3f origin, float step,
            float scaleY, Vector3f scroll, Vector3f ring, Vector3f planeOrigin, int size, boolean distance) {
        // Compute already wrote visibility for opaque surfaces.
        List<Geometry> active = distance ? draws : cutouts;
        if (active.isEmpty()) {
            return;
        }
        Vector4f grid = new Vector4f(origin.x, origin.y * scaleY, origin.z, 1f / step);
        Vector4f wrap = new Vector4f(ring.x, ring.y, ring.z, distance ? size : -size);
        Vector4f shift = new Vector4f(scroll.x, scroll.y, scroll.z, 1f / scaleY);
        for (Map<Material, Material> group : List.of(regular, covered)) {
            Vector4f base = new Vector4f(planeOrigin.x, planeOrigin.y, planeOrigin.z, group == covered ? 1f : 0f);
            for (Material material : group.values()) {
                material.setShaderStorageBufferObject("RayFluxCells", cells);
                material.setShaderStorageBufferObject("RayFluxRecords", records);
                material.setVector4("RayFluxGrid", grid);
                material.setVector4("RayFluxWrap", wrap);
                material.setVector4("RayFluxScroll", shift);
                material.setVector4("RayFluxOrigin", masked(material) ? base
                        : new Vector4f(base.x, base.y, base.z, base.w + 2f));
            }
        }
        float half = step * size * 0.5f;
        Vector3f center = new Vector3f(grid.x + half, grid.y + half * scaleY, grid.z + half);
        BoundingBox box = new BoundingBox(center, half, half * scaleY, half);
        render(() -> {
            for (Vector3f axis : AXES) {
                boolean vertical = axis == Vector3f.UNIT_Y;
                float h = vertical ? half : half * scaleY;
                float d = vertical ? half * scaleY : half;
                camera.setFrustum(0f, 2f * d, -half, half, h, -h);
                camera.setLocation(center.subtract(axis.mult(d)));
                camera.lookAtDirection(axis, vertical ? Vector3f.UNIT_Z : Vector3f.UNIT_Y);
                manager.setCamera(camera, false);
                for (Geometry proxy : active) {
                    if (proxy.getWorldBound() == null || box.intersects(proxy.getWorldBound())) {
                        manager.renderGeometry(proxy);
                    }
                }
            }
        });
    }

    private void render(Runnable command) {
        Renderer renderer = manager.getRenderer();
        FrameBuffer previous = renderer.getCurrentFrameBuffer();
        Camera saved = manager.getCurrentCamera();
        String technique = manager.getForcedTechnique();
        Material material = manager.getForcedMaterial();
        RenderState forced = manager.getForcedRenderState();
        boolean priority = manager.isForcedRenderStateOverridesTechnique();
        try {
            manager.setForcedMaterial(null);
            manager.setForcedTechnique(TECHNIQUE);
            manager.setForcedRenderState(state);
            manager.setForcedRenderStateOverridesTechnique(true);
            renderer.setFrameBuffer(target);
            command.run();
            renderer.resourceBarrier(RGIBarrier.STORAGE_BUFFER);
        } finally {
            manager.setForcedRenderStateOverridesTechnique(priority);
            manager.setForcedRenderState(forced);
            manager.setForcedTechnique(technique);
            manager.setForcedMaterial(material);
            renderer.setFrameBuffer(previous);
            manager.setCamera(saved == null ? view.getCamera() : saved, false,
                    view.getRenderTargetWidth(), view.getRenderTargetHeight());
        }
    }

    void close() {
        reset();
        grids.clear();
        points.clear();
        target.dispose();
    }
}
