package com.jme3.scene.plugins.sdf;

import com.jme3.asset.AssetManager;
import com.jme3.light.DirectionalLight;
import com.jme3.light.EnvironmentLight;
import com.jme3.light.Light;
import com.jme3.light.PointLight;
import com.jme3.light.SpotLight;
import com.jme3.material.Material;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.post.SceneProcessor;
import com.jme3.profile.AppProfiler;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.ViewPort;
import com.jme3.renderer.deferred.SdfGiLighting;
import com.jme3.renderer.framegraph.FrameGraph;
import com.jme3.renderer.queue.RenderQueue;
import com.jme3.renderer.rgi.RGIBarrier;
import com.jme3.scene.Spatial;
import com.jme3.shader.VarType;
import com.jme3.shader.bufferobject.BufferObject;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.texture.Texture3D;
import com.jme3.texture.TextureImage;
import java.io.IOException;
import java.nio.FloatBuffer;
import java.util.logging.Level;
import java.util.logging.Logger;

/** A single update before opaque batch expansion, independent of screen size and draw count. */
final class SdfGiProcessor implements SceneProcessor {
    private static final int LIGHTS = 8;
    // Three vec4 records per punctual light followed by the nine diffuse sky bands.
    private static final int SKY_START = LIGHTS * 12;
    private static final int LIGHT_FLOATS = SKY_START + 9 * 4;
    private final SDFGIAppState state;
    private final Spatial root;
    private final ViewPort view;
    private final AssetManager assets;
    private final ColorRGBA color = new ColorRGBA();
    private final TextureImage[] images = new TextureImage[3];
    private final float[] lightData = new float[LIGHT_FLOATS];
    private final SdfGiBudget budget = new SdfGiBudget();
    private int lastCount;
    private RenderManager manager;
    private SdfGiScene scene;
    private SdfGiVoxels voxels;
    private SdfGiStream stream;
    private String streamFailure;
    private Material compute;
    private BufferObject jobs;
    private BufferObject scrollJobs;
    private SdfGiGrid grid;
    private SdfGiLighting binding;
    private int lightCount;
    private int lightHash;
    private int lightVersion;
    private int responsive;
    private int sequence;
    private int publishedMode;
    private float publishedGain;
    private float publishedBias;
    private boolean publishedHalf;
    private Texture3D publishedVisibility;
    private boolean publishedShadows;
    private String inactive = "Waiting for first frame";

    SdfGiProcessor(SDFGIAppState state, Spatial root, ViewPort view, AssetManager assets) {
        this.state = state;
        this.root = root;
        this.view = view;
        this.assets = assets;
    }

    @Override
    public void initialize(RenderManager rm, ViewPort vp) {
        manager = rm;
    }

    private void texture(String name, int side, int index) {
        Texture2D atlas = new Texture2D(side, side * grid.origins.length, Image.Format.RGBA16F);
        atlas.setMinFilter(Texture.MinFilter.BilinearNoMipMaps);
        atlas.setMagFilter(Texture.MagFilter.Bilinear);
        atlas.setWrap(Texture.WrapMode.EdgeClamp);
        images[index] = new TextureImage(atlas, TextureImage.Access.ReadWrite);
        compute.setParam(name, VarType.Image2D, images[index]);
    }

    private void allocate(SDFGISettings options) {
        int levels = options.getProbeCascades();
        float spacing = options.getBaseProbeSpacing();
        grid = new SdfGiGrid(levels, spacing);
        compute = new Material(assets, "Common/MatDefs/SdfGi/Update.j3md");
        compute.setFloat("BaseSpacing", spacing);
        texture("ProbeIrradiance", 512, 0);
        texture("ProbeMoments", 512, 1);
        texture("ProbeMeta", 64, 2);
        scene = new SdfGiScene(spacing * 0.5f, 1024);
        boolean onlyMesh = options.isGpuDistanceField() && !options.isSurfaceCards() && !options.isFarField();
        if (!onlyMesh && !options.getWorldIndex().isEmpty()) {
            try {
                SdfGiWorld index = SdfGiWorld.load(assets, options.getWorldIndex());
                float radius = (options.isFarField() ? 112f : 56f) * spacing;
                stream = new SdfGiStream(assets, index, radius, (long) options.getStreamMiB() << 20);
            } catch (IOException | IllegalArgumentException failure) {
                streamFailure = "Cannot load " + options.getWorldIndex();
                Logger.getLogger(SdfGiProcessor.class.getName()).log(Level.WARNING, streamFailure, failure);
            }
        }
        jobs = new BufferObject();
        scrollJobs = new BufferObject();
        scrollJobs.initializeEmpty((LIGHT_FLOATS + levels * SdfGiGrid.COUNT * 4) * Float.BYTES);
        sequence = 0;
    }

    private void collect(Light light) {
        EnvironmentLight sky = light instanceof EnvironmentLight ? (EnvironmentLight) light : null;
        if (sky != null && sky.isEnabled() && sky.isReady()
                && sky.isDiffuseEnabled() && sky.getIntensity() > 0f && lightData[SKY_START + 3] == 0f
                && sky.getShCoeffs() != null && sky.getShCoeffs().length == 9) {
            for (int i = 0; i < 9; i++) {
                int offset = SKY_START + 4 * i;
                Vector3f band = sky.getShCoeffs()[i];
                lightData[offset] = band.x;
                lightData[offset + 1] = band.y;
                lightData[offset + 2] = band.z;
            }
            lightData[SKY_START + 3] = sky.getIntensity();
            return;
        }
        if (!light.isEnabled() || lightCount >= LIGHTS) {
            return;
        }
        Vector3f vector;
        Vector3f axis = Vector3f.ZERO;
        float range = 0f;
        float inner = 0f;
        float outer = -1f;
        if (light instanceof DirectionalLight) {
            vector = ((DirectionalLight) light).getDirection();
        } else if (light instanceof PointLight) {
            PointLight point = (PointLight) light;
            vector = point.getPosition();
            range = point.getRadius() > 0f ? point.getRadius() : Float.MAX_VALUE;
        } else if (light instanceof SpotLight) {
            SpotLight spot = (SpotLight) light;
            vector = spot.getPosition();
            range = spot.getSpotRange() > 0f ? spot.getSpotRange() : Float.MAX_VALUE;
            axis = spot.getDirection();
            inner = (float) Math.cos(spot.getSpotInnerAngle());
            outer = (float) Math.cos(spot.getSpotOuterAngle());
        } else {
            return;
        }
        light.getEffectiveColor(color);
        int start = 12 * lightCount++;
        float scale = range == 0f ? -1f : 1f;
        lightData[start] = vector.x * scale;
        lightData[start + 1] = vector.y * scale;
        lightData[start + 2] = vector.z * scale;
        lightData[start + 3] = range;
        lightData[start + 4] = color.r;
        lightData[start + 5] = color.g;
        lightData[start + 6] = color.b;
        lightData[start + 7] = inner;
        lightData[start + 8] = axis.x;
        lightData[start + 9] = axis.y;
        lightData[start + 10] = axis.z;
        lightData[start + 11] = outer;
    }

    @Override
    public void appendPostQueuePasses(FrameGraph graph, RenderQueue queue) {
        graph.addPass("SDFGI/Update", context -> postQueue(queue)).sideEffect();
    }

    @Override
    public void postQueue(RenderQueue queue) {
        SDFGISettings opts = state.settings();
        if (opts.getIntensity() == 0f) {
            release();
            inactive = "Inactive (zero intensity)";
            return;
        }
        boolean cells = opts.isVoxelOcclusion() || state.getDebugMode() == 8;
        if (voxels == null && (cells || opts.isGpuDistanceField())) {
            voxels = new SdfGiVoxels(assets, manager, opts);
        }
        if (!cells && !opts.isGpuDistanceField() && voxels != null) {
            voxels.close();
            voxels = null;
        }
        if (state.isFrozen() && binding != null) {
            if (cells && voxels.atlas() == null) {
                scene.prepareFrozen(voxels, root, view.getCamera().getLocation());
                voxels.updateVisibility(grid.origins, opts.getBaseProbeSpacing());
            }
            publish(false);
            return;
        }
        if (scene == null) {
            allocate(opts);
        }
        Renderer renderer = manager.getRenderer();
        int count = budget.begin(renderer, opts);
        try {
            updateField(opts, renderer, count);
        } finally {
            budget.end(renderer);
        }
    }

    private void updateField(SDFGISettings opts, Renderer renderer, int count) {
        Vector3f camera = view.getCamera().getLocation();
        if (stream != null) {
            stream.update(camera);
        }
        scene.update(root, camera, renderer, stream == null ? null : stream.getRoot(), voxels, opts);
        if (scene.getInstanceCount() == 0 || !scene.hasSurface()) {
            unpublish();
            inactive = "Waiting for SDFGI geometry and surfaces"
                    + (voxels == null || voxels.reason.isEmpty() ? "" : " (" + voxels.reason + ")");
            grid.reset();
            return;
        }
        // A level switch at the same camera position never crosses a grid boundary.
        // Discard the old indirect light even if there was no intervening empty frame.
        if (scene.wasReplaced()) {
            grid.reset();
        }
        lightCount = 0;
        lightData[SKY_START + 3] = 0f;
        manager.getShadowManager(view).forEachSceneLight(this::collect);
        int signature = lightCount;
        if (lightData[SKY_START + 3] != 0f) {
            for (int i = SKY_START; i < LIGHT_FLOATS; i++) {
                signature = 31 * signature + Float.floatToIntBits(lightData[i]);
            }
        }
        for (int i = 0; i < lightCount * 12; i++) {
            signature = 31 * signature + Float.floatToIntBits(lightData[i]);
        }
        if (signature != lightHash) {
            lightVersion = (lightVersion + 1) & 1023;
            lightHash = signature;
        }
        if (scene.getUpdatedVoxelCount() != 0 || scene.getUploadedBytes() != 0) {
            responsive = grid.origins.length * SdfGiGrid.COUNT;
        }
        boolean moved = grid.move(camera);
        if (opts.isVoxelOcclusion() || state.getDebugMode() == 8) {
            voxels.updateVisibility(grid.origins, opts.getBaseProbeSpacing());
        }
        BufferObject buffer = moved ? scrollJobs : jobs;
        int required = (LIGHT_FLOATS + count * 4) * Float.BYTES;
        if (buffer.getDataSize() < required) {
            buffer.initializeEmpty(Math.max(required, (LIGHT_FLOATS + 4 * opts.getMaxProbesPerFrame()) * Float.BYTES));
        }
        FloatBuffer destination = buffer.getData().asFloatBuffer();
        destination.put(lightData);
        int groups = grid.prepare(destination, count);
        buffer.setUpdateNeeded();
        scene.bind(compute);
        compute.setShaderStorageBufferObject("SdfJobs", buffer);
        compute.setInt("Rays", opts.getRaysPerProbe());
        compute.setInt("MaxSteps", opts.getMaxTraceSteps());
        compute.setInt("Lights", lightCount);
        compute.setInt("LightVersion", lightVersion);
        compute.setInt("Sequence", sequence++ & 65535);
        compute.setFloat("History", responsive > 0 ? Math.min(0.25f, opts.getHysteresis()) : opts.getHysteresis());
        responsive = Math.max(0, responsive - count);
        for (TextureImage image : images) {
            image.setUpdateNeeded();
        }
        compute.dispatchCompute(manager, groups, 1, 1);
        renderer.resourceBarrier(RGIBarrier.STORAGE_IMAGE | RGIBarrier.SAMPLED_TEXTURE);
        lastCount = count;
        publish(moved);
    }

    private void publish(boolean moved) {
        SDFGISettings opts = state.settings();
        var visibility = opts.isVoxelOcclusion() && voxels != null ? voxels.atlas() : null;
        if (binding == null || moved || visibility != publishedVisibility || publishedShadows != opts.isSdfShadows()
                || publishedMode != state.getDebugMode()
                || publishedGain != opts.getIntensity() || publishedBias != opts.getNormalBias()
                || publishedHalf != opts.isHalfResolution()) {
            publishedMode = state.getDebugMode();
            publishedGain = opts.getIntensity();
            publishedBias = opts.getNormalBias();
            publishedHalf = opts.isHalfResolution();
            binding = new SdfGiLighting((Texture2D) images[0].getTexture(), (Texture2D) images[1].getTexture(),
                    (Texture2D) images[2].getTexture(), grid.origins, opts.getBaseProbeSpacing(),
                    publishedGain, publishedBias, publishedMode == 8 ? 0 : publishedMode, publishedHalf);
            publishedVisibility = visibility;
            publishedShadows = opts.isSdfShadows();
            binding.setSpatialFields(visibility, publishedShadows ? scene.active : null, scene.grids());
            view.setSdfGiLighting(binding);
        }
    }

    private void unpublish() {
        if (binding != null && view.getSdfGiLighting() == binding) {
            view.setSdfGiLighting(null);
        }
        binding = null;
        publishedVisibility = null;
    }

    int lastCount() {
        return lastCount;
    }

    float lastUpdateMs() {
        return budget.lastMs;
    }

    String status() {
        String streaming = streamFailure == null ? "" : " " + streamFailure;
        if (stream != null) {
            streaming = " active=" + stream.getActiveCount() + " pending=" + stream.getPendingCount()
                    + " failed=" + stream.getFailedCount() + " limited=" + stream.getBudgetLimitedCount()
                    + " reserved=" + stream.getReservedBytes();
        }
        if (binding == null) {
            return inactive + streaming;
        }
        return (state.isFrozen() ? "Frozen " : "SDFGI ") + grid.size() + "/" + grid.origins.length * SdfGiGrid.COUNT
                + " scheduled, " + scene.getInstanceCount() + " instances, " + scene.getResidentCardCount()
                + " cards, " + scene.getMissingCardCount() + " missing, " + scene.getCandidateOverflowCount()
                + " overflow, " + scene.getUpdatedVoxelCount() + " voxels, " + scene.getUploadedBytes()
                + " B uploaded, " + lastCount + " probes/update, " + scene.sources()
                + (publishedVisibility != null ? ", voxel visibility" : ", moments")
                + (voxels == null || voxels.reason.isEmpty() ? "" : " fallback " + voxels.reason)
                + (budget.lastMs < 0f ? "" : " GPU=" + budget.lastMs + " ms") + streaming;
    }

    void resetHistory() {
        if (grid != null) {
            grid.reset();
        }
    }

    private void dispose(BufferObject buffer) {
        if (buffer == null) {
            return;
        }
        if (buffer.getId() < 0) {
            manager.getRenderer().deleteBuffer(buffer);
        }
        buffer.dispose();
    }

    void release() {
        unpublish();
        if (voxels != null) {
            voxels.close();
            voxels = null;
        }
        if (scene != null) {
            budget.release(manager.getRenderer());
            lastCount = 0;
            responsive = 0;
            scene.close();
            if (stream != null) {
                stream.close();
                stream = null;
            }
            streamFailure = null;
            scene = null;
            for (int i = 0; i < images.length; i++) {
                Image image = images[i].getTexture().getImage();
                if (image.getId() < 0) {
                    manager.getRenderer().deleteImage(image);
                }
                image.dispose();
                images[i] = null;
            }
            dispose(jobs);
            dispose(scrollJobs);
            jobs = null;
            scrollJobs = null;
            compute = null;
            grid = null;
        }
    }

    @Override
    public void cleanup() {
        release();
        manager = null;
    }

    @Override
    public boolean isInitialized() {
        return manager != null;
    }

    @Override
    public void preFrame(float tpf) {
    }

    @Override
    public void postFrame(FrameBuffer out) {
        if (state.getDebugMode() == 8 && voxels != null && binding != null) {
            voxels.draw(view.getCamera(), state.settings().getBaseProbeSpacing());
        }
    }

    @Override
    public void appendPostFramePasses(FrameGraph graph, ViewPort vp) {
        if (state.getDebugMode() == 8) {
            SceneProcessor.super.appendPostFramePasses(graph, vp);
        }
    }

    @Override
    public void reshape(ViewPort vp, int width, int height) {
    }

    @Override
    public void setProfiler(AppProfiler profiler) {
    }
}
