package com.jme3.scene.plugins.sdf;

import com.jme3.asset.AssetManager;
import com.jme3.environment.sky.SkySettings;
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
import com.jme3.renderer.RenderPath;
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
import com.jme3.texture.TextureCubeMap;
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
    // Beyond Update.comp's 16-step window, including probes skipped on a cut.
    static final int LIGHT_CUT = 17;
    private SkySettings skySource;
    private TextureCubeMap integratedSky;
    private boolean matchingSky;
    private boolean openBoundary;
    private float traceRadius;
    private boolean resetOnThaw;
    private boolean automaticTraceSteps;
    private DirectionalLight skySun;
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
    private boolean refreshSampling;
    private SdfGiStream stream;
    private String streamFailure;
    private Material momentUpdate;
    private Material voxelUpdate;
    private Material fadeProbes;
    // Up to half a second at any refresh rate. Only the displayed result blends,
    // never the trace budget, feedback cache or an outgoing ring occupant.
    private static final float DISPLAY_SECONDS = 0.5f;
    private float frameSeconds = 1f / 60f;
    private float fadeRemaining;
    private boolean scrolling;
    private BufferObject jobs;
    private BufferObject scrollJobs;
    private BufferObject probeHistory;
    private BufferObject bounceCache;
    private BufferObject bounceBatch;
    private Material publishBounces;
    private int bounceRevision;
    private int bounceStride;
    private int historyRays;
    private int historySteps;
    private SdfGiGrid grid;
    private SdfGiLighting binding;
    private int lightCount;
    private final float[] previousLights = new float[LIGHT_FLOATS];
    private int previousTransport;
    private int lightHash;
    private int lightVersion;
    private int responsive;
    private float motion;
    private final Vector3f lastEye = new Vector3f();
    private SdfGiProbeOverlay overlay;
    private int publishedMode;
    private float publishedGain;
    private float publishedBias;
    private boolean publishedHalf;
    private boolean publishedFast;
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

    private void texture(int side, int index) {
        // The right half of metadata stores sky moments without a new sampler.
        int width = index == 2 ? side * 2 : side;
        Texture2D atlas = new Texture2D(width, side * grid.origins.length, Image.Format.RGBA16F);
        atlas.setMinFilter(Texture.MinFilter.BilinearNoMipMaps);
        atlas.setMagFilter(Texture.MagFilter.Bilinear);
        atlas.setWrap(Texture.WrapMode.EdgeClamp);
        images[index] = new TextureImage(atlas, TextureImage.Access.ReadWrite);
    }

    // Keep storage images before scene samplers in both variants. A voxel
    // update does not allocate or bind the distance-moment atlas on the GPU.
    private Material updateMaterial(boolean voxel) {
        Material compute = voxel ? voxelUpdate : momentUpdate;
        if (compute == null) {
            compute = new Material(assets, "Common/MatDefs/SdfGi/Update.j3md");
            compute.setBoolean("VoxelIrradiance", voxel);
            if (openBoundary) {
                compute.setBoolean("OpenBoundary", true);
            }
            if (automaticTraceSteps) {
                compute.setBoolean("AutomaticTraceSteps", true);
            }
            if (matchingSky) {
                compute.setBoolean("MatchSkyIntensity", true);
            }
            compute.setFloat("BaseSpacing", state.settings().getBaseProbeSpacing());
            if (bounceCache != null) {
                compute.setBoolean("CachedBounces", true);
                compute.setFloat("CacheYScale", state.settings().getYScale());
                compute.setShaderStorageBufferObject("BounceCache", bounceCache);
                compute.setShaderStorageBufferObject("BounceBatch", bounceBatch);
            }
            compute.setParam("ProbeIrradiance", VarType.Image2D, images[0]);
            if (voxel) {
                voxelUpdate = compute;
            } else {
                compute.setParam("ProbeMoments", VarType.Image2D, images[1]);
                momentUpdate = compute;
            }
            compute.setParam("ProbeMeta", VarType.Image2D, images[2]);
        }
        return compute;
    }

    private void allocate(SDFGISettings options) {
        int levels = options.getProbeCascades();
        float spacing = options.getBaseProbeSpacing();
        grid = new SdfGiGrid(levels, spacing, options.getYScale(), options.getUpdateFrames() > 0);
        texture(512, 0);
        texture(512, 1);
        texture(64, 2);
        float cpuCell = SdfGiScene.cpuCellSize(options);
        scene = new SdfGiScene(cpuCell, 1024);
        // Update.comp stores a header, two sets of nine SH records,
        // 36 directional moment sums, a display timer and nine target SHs.
        // Keep this stride in sync with ProbeDisplay.glsllib.
        probeHistory = new BufferObject();
        probeHistory.initializeEmpty(levels * SdfGiGrid.COUNT * 65 * 4 * Float.BYTES);
        changeBounceCache(options.cachedOrders());
        boolean onlyMesh = options.isGpuDistanceField() && !options.isSurfaceCards() && !options.isFarField();
        if (!onlyMesh && !options.getWorldIndex().isEmpty()) {
            try {
                SdfGiWorld index = SdfGiWorld.load(assets, options.getWorldIndex());
                float radius = (options.isFarField() ? 112f : 56f) * Math.max(spacing, 2f * cpuCell);
                if (options.isGpuDistanceField()) {
                    radius = Math.max(radius, Math.scalb(56f * Math.max(spacing, 2f * cpuCell),
                            options.getEffectiveGpuDistanceFieldCascades() - 2));
                }
                stream = new SdfGiStream(assets, index, radius, (long) options.getStreamMiB() << 20);
            } catch (IOException | IllegalArgumentException failure) {
                streamFailure = "Cannot load " + options.getWorldIndex();
                Logger.getLogger(SdfGiProcessor.class.getName()).log(Level.WARNING, streamFailure, failure);
            }
        }
        jobs = new BufferObject();
        scrollJobs = new BufferObject();
        scrollJobs.initializeEmpty((LIGHT_FLOATS + levels * SdfGiGrid.COUNT * 4) * Float.BYTES);
    }

    // A transport change invalidates probe pairs, but rebuilding the mesh,
    // cards or distance field would change the hit set and stall streaming.
    void changeBounceCache(int orders) {
        if (grid == null) {
            return;
        }
        releaseBounceCache();
        grid.reset();
        scrolling = false;
        fadeRemaining = 0f;
        if (orders > 0) {
            int levels = grid.origins.length;
            // Two headers and one raw/paired RGB L1 record per order.
            bounceStride = (2 + orders * 6) * 4 * Float.BYTES;
            bounceCache = new BufferObject();
            bounceCache.initializeEmpty(levels * SdfGiGrid.COUNT * bounceStride);
            bounceBatch = new BufferObject();
            publishBounces = new Material(assets, "Common/MatDefs/SdfGi/PublishBounces.j3md");
            publishBounces.setInt("RecordSize", bounceStride / 16);
            publishBounces.setShaderStorageBufferObject("BounceCache", bounceCache);
            publishBounces.setShaderStorageBufferObject("BounceBatch", bounceBatch);
            bounceRevision = 1;
        }
    }

    private void collect(Light light) {
        EnvironmentLight sky = light instanceof EnvironmentLight ? (EnvironmentLight) light : null;
        if (state.settings().isReadSkyLight() && sky != null && sky.isEnabled() && sky.isReady()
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
            if (state.settings().isUnifiedSkySH()) {
                integratedSky = sky.getPrefilteredEnvMap();
            }
            skySource = sky.getEffectiveSource();
            if (skySource != null && (skySource.getMode() == SkySettings.Mode.Procedural
                    || skySource.getMode() == SkySettings.Mode.PhysicalAtmosphere)) {
                skySun = skySource.getResolvedSunLight();
            }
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
        // Keep the last valid receiver while the moment producer catches
        // up. Even during a switch its visibility must follow grid scrolls.
        boolean cells = opts.isVoxelOcclusion() || state.getDebugMode() == 8
                || (binding != null && voxels != null && grid.needsMoments() && voxels.atlas() != null);
        if (state.isFrozen() && binding != null && cells && voxels == null) {
            voxels = new SdfGiVoxels(assets, manager, opts, false);
        }
        if (!cells && !opts.isGpuDistanceField() && voxels != null) {
            voxels.close();
            voxels = null;
        }
        if (state.isFrozen() && binding != null) {
            // Keep the snapshot, but switch the receiver and any missing
            // moment tiles together. Discard mixed history only on thaw.
            float radius = scene.traceRadius(opts);
            if (radius != traceRadius) {
                traceRadius = radius;
                momentUpdate = null;
                voxelUpdate = null;
                resetOnThaw = true;
            }
            if (cells && voxels.atlas() == null) {
                // A frozen GPU field owns the current mesh snapshot. A query
                // at the new camera would invalidate its seed coordinates.
                if (!scene.hasGpuDistance()) {
                    scene.prepareFrozen(voxels, scene.probeCenter);
                }
                voxels.updateVisibility(grid.origins, opts.getBaseProbeSpacing());
            }
            if (!useVoxelProducer() && grid.needsMoments()) {
                // A frozen field has no scheduled probes. Reconstruct only
                // missing distances, leaving radiance and relocation intact.
                Renderer renderer = manager.getRenderer();
                int count = budget.begin(renderer, opts);
                try {
                    dispatchProbes(opts, renderer, count, false, true);
                } finally {
                    budget.end(renderer);
                }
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
            updateField(opts, renderer, count, cells);
        } finally {
            budget.end(renderer);
        }
    }

    private void updateField(SDFGISettings opts, Renderer renderer, int count, boolean cells) {
        Vector3f camera = view.getCamera().getLocation();
        if (stream != null) {
            stream.update(camera);
        }
        var proxies = stream == null ? null : stream.getRoot();
        var dirty = scene.index(root, camera, renderer, proxies, opts);
        boolean attributes = scene.needsMeshAttributes();
        boolean resample = refreshSampling && attributes && voxels != null && voxels.attributes;
        refreshSampling = false;
        if (voxels != null && (voxels.attributes != attributes || resample)) {
            // Visibility and distance textures belong to the retiring snapshot.
            unpublish();
            if (!resample) {
                resetHistory();
            }
            voxels.close();
            voxels = null;
        }
        if (voxels == null && (cells || opts.isGpuDistanceField())) {
            voxels = new SdfGiVoxels(assets, manager, opts, attributes, view);
        }
        scene.updateIndexed(camera, renderer, proxies, voxels, opts, dirty);
        if ((opts.isGpuDistanceField() && !scene.hasGpuDistance())
                || scene.getInstanceCount() == 0 || !scene.hasSurface()) {
            unpublish();
            inactive = (opts.isGpuDistanceField() ? "GPU near field unavailable"
                    : "Enable GPU near field or bake geometry and surfaces")
                    + (voxels == null || voxels.reason.isEmpty() ? "" : " (" + voxels.reason + ")");
            resetHistory();
            return;
        }
        // A level switch at the same camera position never crosses a grid boundary.
        // Discard the old indirect light even if there was no intervening empty frame.
        if (scene.wasReplaced()) {
            resetHistory();
        } else if (resample) {
            // The replacement snapshot counts as an upload. Keep complementary
            // ray pairs at unchanged probes and prioritize visible receivers.
            grid.lightChanged();
        } else if (scene.hasNewSurfaceData()) {
            // Earlier hits may have sampled incomplete card or local SDF pages.
            grid.discardProvisionalHistory();
        }
        boolean hadIntegratedSky = integratedSky != null;
        integratedSky = null;
        SkySettings oldSource = skySource;
        DirectionalLight oldSun = skySun;
        skySource = null;
        skySun = null;
        lightCount = 0;
        lightData[SKY_START + 3] = 0f;
        manager.getShadowManager(view).forEachSceneLight(this::collect);
        boolean match = integratedSky != null && opts.isMatchSkyIntensity();
        float radius = scene.traceRadius(opts);
        if (hadIntegratedSky != (integratedSky != null) || matchingSky != match || traceRadius != radius || resetOnThaw
                || openBoundary != opts.isOpenBoundary() || automaticTraceSteps != opts.isAutomaticTraceSteps()) {
            traceRadius = radius;
            resetOnThaw = false;
            matchingSky = match;
            openBoundary = opts.isOpenBoundary();
            automaticTraceSteps = opts.isAutomaticTraceSteps();
            // Never expose an atlas to a receiver using the other RGB convention.
            unpublish();
            resetHistory();
            momentUpdate = null;
            voxelUpdate = null;
        }
        // A ray pair must not mix two transport settings, even when the
        // scene lights have stayed unchanged during a live settings edit.
        int signature = 31 * lightCount + opts.getBounceCount();
        signature = 31 * signature + Float.floatToIntBits(opts.getBounceFeedback());
        signature = 31 * signature + Float.floatToIntBits(opts.getProbeBias());
        int transport = signature;
        if (lightData[SKY_START + 3] != 0f) {
            for (int i = SKY_START; i < LIGHT_FLOATS; i++) {
                signature = 31 * signature + Float.floatToIntBits(lightData[i]);
            }
        }
        for (int i = 0; i < lightCount * 12; i++) {
            signature = 31 * signature + Float.floatToIntBits(lightData[i]);
        }
        if (signature != lightHash) {
            grid.lightChanged();
            int step = LIGHT_CUT;
            if (previousTransport == transport && skySource == oldSource && skySun == oldSun) {
                step = lightingStep(previousLights, lightData, lightCount,
                        opts.getBaseProbeSpacing(), opts.getRaysPerProbe(), linkedSunEnergy());
            }
            if (step != LIGHT_CUT) {
                grid.trackMovingLight();
            }
            lightVersion += step;
            // The cache stores a separate light stamp per cell. Preserve
            // recent orders across small steps, but never across a cut or
            // the exact-float stamp rollover, even for unvisited slots.
            if (bounceCache != null && (step == LIGHT_CUT || lightVersion >= (1 << 23))) {
                bounceRevision++;
            }
            if (lightVersion >= (1 << 23)) {
                grid.discardProvisionalHistory();
                lightVersion = 0;
            }
            previousTransport = transport;
            System.arraycopy(lightData, 0, previousLights, 0, LIGHT_FLOATS);
            lightHash = signature;
        }
        boolean moved = grid.move(scene.probeCenter);
        if (moved || scene.getUpdatedVoxelCount() != 0 || scene.getUploadedBytes() != 0) {
            // Budget one pass of the slowest cascade (4:2:1 at three levels).
            int levels = grid.origins.length;
            responsive = (levels > 4 ? 2 * levels : (1 << levels) - 1) * SdfGiGrid.COUNT;
            if (bounceCache != null) {
                // Each order needs a complete pair from the previous order.
                // Keep new returns responsive while this dependency settles.
                responsive *= 2 * opts.cachedOrders() + 5;
            }
        }
        if (cells) {
            voxels.updateVisibility(grid.origins, opts.getBaseProbeSpacing());
        }
        dispatchProbes(opts, renderer, count, moved, false);
        publish(moved);
    }

    // Compare sky changes in diffuse radiance units. Near black, a tiny
    // update in asynchronous SH can be a large fraction of sky alone.
    // Only include the sun that actually drives this sky projection.
    private float linkedSunEnergy() {
        if (skySun == null) {
            return 0f;
        }
        skySun.getEffectiveColor(color);
        return (color.r * color.r + color.g * color.g + color.b * color.b) / (float) (Math.PI * Math.PI);
    }

    // Spend the shader's history window in proportion to the largest
    // normalized squared change. Multiple edits in one frame do not stack.
    static int lightingStep(float[] previous, float[] current, int count, float spacing,
            int rays, float sunEnergy) {
        // A spherical cap covering one ray's share of 4*pi has squared
        // chord 4 / rays. Use the narrower beam footprint for a spotlight.
        float rayChordSquared = 4f / rays;
        float motion = 0f;
        for (int i = 0; i < count * 12; i += 12) {
            float oldRange = previous[i + 3];
            float range = current[i + 3];
            if ((oldRange == 0f) != (range == 0f)) {
                return LIGHT_CUT;
            }
            motion = Math.max(motion, relativeChange(previous, current, i + 4, 3, 1f, 1f, 0f));
            float delta = difference(previous, current, i);
            if (range == 0f) {
                motion = Math.max(motion, delta / rayChordSquared);
                continue;
            }

            // Limit travel by both the probe cell and the light's reach.
            // Zero authored range packs as MAX_VALUE for local lights.
            float radius = Math.min(oldRange, range);
            float distance = Math.min(radius, spacing);
            if (delta > 0f) {
                motion = Math.max(motion, delta / (distance * distance));
            }
            if (oldRange != range) {
                if (oldRange == Float.MAX_VALUE || range == Float.MAX_VALUE) {
                    return LIGHT_CUT;
                }
                float resize = (range - oldRange) / radius;
                motion = Math.max(motion, resize * resize);
            }
            boolean spot = current[i + 11] > -1f;
            if (spot != (previous[i + 11] > -1f)) {
                return LIGHT_CUT;
            }
            if (spot) {
                float rotation = difference(previous, current, i + 8);
                float inner = coneChord(previous[i + 7], current[i + 7]);
                float outer = coneChord(previous[i + 11], current[i + 11]);
                float angle = Math.max(rotation, Math.max(inner, outer));
                if (angle > 0f) {
                    float beam = 2f * (1f - Math.max(previous[i + 11], current[i + 11]));
                    motion = Math.max(motion, angle / Math.min(beam, rayChordSquared));
                }
            }
        }
        float before = previous[SKY_START + 3];
        float after = current[SKY_START + 3];
        if ((before == 0f) != (after == 0f)) {
            return LIGHT_CUT;
        }
        if (after > 0f) {
            motion = Math.max(motion, relativeChange(previous, current, SKY_START,
                    LIGHT_FLOATS - SKY_START, before, after, sunEnergy));
        }
        if (!(motion < 1f)) {
            return LIGHT_CUT;
        }
        return 1 + Math.round(motion * (LIGHT_CUT - 2));
    }

    // Compare the unit chords of the packed cone cosines without using acos.
    private static float coneChord(float a, float b) {
        if (a == b) {
            return 0f;
        }
        float x = a - b;
        float y = (float) (Math.sqrt(Math.max(0f, 1f - a * a)) - Math.sqrt(Math.max(0f, 1f - b * b)));
        return x * x + y * y;
    }

    private static float difference(float[] a, float[] b, int i) {
        float x = a[i] - b[i];
        float y = a[i + 1] - b[i + 1];
        float z = a[i + 2] - b[i + 2];
        return x * x + y * y + z * z;
    }

    private static float relativeChange(float[] a, float[] b, int start, int length,
            float before, float after, float sharedEnergy) {
        float oldEnergy = 0f;
        float newEnergy = 0f;
        float change = 0f;
        for (int i = start; i < start + length; i++) {
            if (i == SKY_START + 3) {
                continue;
            }
            float oldValue = a[i] * before;
            float newValue = b[i] * after;
            float delta = oldValue - newValue;
            change += delta * delta;
            oldEnergy += oldValue * oldValue;
            newEnergy += newValue * newValue;
        }
        return change == 0f ? 0f : change / (Math.max(oldEnergy, newEnergy) + sharedEnergy);
    }

    private boolean useVoxelProducer() {
        return state.settings().isVoxelOcclusion() && state.getDebugMode() != 7
                && voxels != null && voxels.atlas() != null;
    }

    private Texture3D receiverVisibility() {
        // The moment diagnostic explicitly shows the partial reconstruction.
        if (state.getDebugMode() == 7 || voxels == null) {
            return null;
        }
        return state.settings().isVoxelOcclusion() || grid.needsMoments()
                ? voxels.atlas() : null;
    }

    private void dispatchProbes(SDFGISettings opts, Renderer renderer, int count, boolean moved, boolean frozen) {
        boolean voxel = useVoxelProducer();
        Material compute = updateMaterial(voxel);
        if (integratedSky != null) {
            compute.setTexture("UnifiedSky", integratedSky);
        }
        // Never pair samples collected with incompatible quadrature.
        boolean accumulate = opts.getHysteresis() > 0f || opts.getConvergenceFrames() != 0;
        int rays = accumulate ? opts.getRaysPerProbe() : -opts.getRaysPerProbe();
        int traceSteps = opts.getMaxTraceSteps();
        if (!frozen && (historyRays != rays || historySteps != traceSteps)) {
            grid.discardProvisionalHistory();
            historyRays = rays;
            historySteps = traceSteps;
        }
        compute.setShaderStorageBufferObject("ProbeHistory", probeHistory);
        BufferObject buffer = moved ? scrollJobs : jobs;
        int required = (LIGHT_FLOATS + count * 4) * Float.BYTES;
        if (buffer.getDataSize() < required) {
            buffer.initializeEmpty(Math.max(required, (LIGHT_FLOATS + 4 * opts.getMaxProbesPerFrame()) * Float.BYTES));
        }
        FloatBuffer destination = buffer.getData().asFloatBuffer();
        destination.put(lightData);
        int groups;
        if (frozen) {
            groups = grid.prepareFrozen(destination, count);
        } else {
            groups = grid.prepare(destination, count, voxel, view.getCamera(), scene.relightBounds(root));
        }
        buffer.setUpdateNeeded();
        scene.bind(compute);
        if (traceRadius > 0f) {
            scene.bindTraceCenter(compute);
        }
        compute.setShaderStorageBufferObject("SdfJobs", buffer);
        if (bounceCache != null) {
            // Only the first count jobs are traces. Added clear jobs never
            // index the batch, even on a full atlas scroll.
            if (bounceBatch.getDataSize() < count * bounceStride) {
                bounceBatch.initializeEmpty(count * bounceStride);
                bounceBatch.setUpdateNeeded();
            }
            compute.setInt("CacheRevision", bounceRevision);
        }
        compute.setInt("Rays", opts.getRaysPerProbe());
        compute.setInt("MaxSteps", traceSteps);
        compute.setInt("Lights", lightCount);
        compute.setInt("LightVersion", lightVersion);
        // A moving field needs fresh hits as well. Ramp the temporal
        // response over several frames instead of snapping on the first
        // frame the camera happens to repeat its position.
        Vector3f eye = view.getCamera().getLocation();
        float travel = lastCount == 0 ? 0f : eye.distance(lastEye);
        if (!frozen) {
            float speed = travel / opts.getBaseProbeSpacing();
            if (speed > 0f && (moved || responsive > 0)) {
                scrolling = true;
            }
            float target = Math.min(1f, speed * 8f);
            motion += (target - motion) * 0.25f;
            lastEye.set(eye);
        }
        float history = opts.getHysteresis();
        if (responsive > 0) {
            history = Math.min(0.125f + 0.375f * motion, history);
        }
        if (opts.getConvergenceFrames() != 0) {
            float interval = (float) (SdfGiGrid.COUNT * grid.origins.length) / Math.max(1, count);
            history = (float) Math.pow(0.05, interval / opts.getConvergenceFrames());
        }
        compute.setFloat("History", history);
        float duration = scrolling && responsive > 0 && accumulate ? DISPLAY_SECONDS : 0f;
        if (grid.origins.length > 4 && duration > 0f && travel > 0f) {
            // At speed a new strip can cross the fine grid within half a
            // second. Blend while approaching, keeping a multi-frame ramp.
            duration = Math.min(duration, Math.max(0.15f, 3f * frameSeconds * opts.getBaseProbeSpacing() / travel));
        }
        compute.setFloat("FadeSeconds", duration);
        // Streaming caps geometry history. A compatible light step can still
        // soften the displayed radiance without reusing provisional samples.
        compute.setFloat("MovingHistory", opts.getConvergenceFrames() != 0 ? history : opts.getHysteresis());
        compute.setFloat("ProbeBias", opts.getProbeBias());
        compute.setInt("BounceCount", opts.getBounceCount());
        compute.setFloat("BounceFeedback", opts.getBounceFeedback());
        compute.setBoolean("MultiBounce", opts.getBounceCount() != 1 && opts.getBounceFeedback() > 0f);
        if (!frozen) {
            if (responsive > 0) {
                responsive = Math.max(0, responsive - count);
            }
            images[0].setUpdateNeeded();
        }
        if (!voxel) {
            images[1].setUpdateNeeded();
        }
        images[2].setUpdateNeeded();
        compute.dispatchCompute(manager, groups, 1, 1);
        renderer.resourceBarrier(RGIBarrier.STORAGE_IMAGE | RGIBarrier.SAMPLED_TEXTURE
                | RGIBarrier.STORAGE_BUFFER);
        if (publishBounces != null && !frozen) {
            // Publish only after every workgroup has finished gathering from
            // the old cache. The second barrier protects the next dispatch.
            publishBounces.setShaderStorageBufferObject("SdfJobs", buffer);
            publishBounces.dispatchCompute(manager, groups, 1, 1);
            renderer.resourceBarrier(RGIBarrier.STORAGE_BUFFER);
        }
        if (!frozen) {
            // The first dispatch initializes every fade timer to zero.
            // Bind the fade pipeline here so the first scroll stays warm.
            boolean warmFade = grid.origins.length > 4 && fadeProbes == null && accumulate;
            if (duration > 0f || fadeRemaining > 0f || warmFade) {
                advanceDisplay(renderer, duration, accumulate ? frameSeconds : 1f);
            }
            if (responsive == 0) {
                scrolling = false;
            }
        }
        lastCount = frozen ? groups : count;
    }

    // Only the receiver atlases fade. Feedback bounces and ray pairs continue
    // to see the latest transport solution, independent of the render path.
    private void advanceDisplay(Renderer renderer, float duration, float elapsed) {
        if (fadeProbes == null) {
            fadeProbes = new Material(assets, "Common/MatDefs/SdfGi/FadeProbes.j3md");
            fadeProbes.setFloat("Duration", DISPLAY_SECONDS);
            fadeProbes.setShaderStorageBufferObject("ProbeHistory", probeHistory);
            fadeProbes.setParam("ProbeIrradiance", VarType.Image2D, images[0]);
            fadeProbes.setParam("ProbeMeta", VarType.Image2D, images[2]);
        }
        fadeRemaining = Math.max(0f, Math.max(duration, fadeRemaining) - elapsed);
        fadeProbes.setFloat("Elapsed", elapsed);
        images[0].setUpdateNeeded();
        images[2].setUpdateNeeded();
        fadeProbes.dispatchCompute(manager, grid.origins.length * SdfGiGrid.COUNT, 1, 1);
        renderer.resourceBarrier(RGIBarrier.STORAGE_IMAGE | RGIBarrier.SAMPLED_TEXTURE
                | RGIBarrier.STORAGE_BUFFER);
    }

    private void publish(boolean moved) {
        SDFGISettings opts = state.settings();
        Texture3D visibility = receiverVisibility();
        if (binding == null || moved || visibility != publishedVisibility || publishedShadows != opts.isSdfShadows()
                || publishedMode != state.getDebugMode()
                || publishedGain != opts.getIntensity() || publishedBias != opts.getNormalBias()
                || publishedHalf != opts.isHalfResolution() || publishedFast != opts.isFastReconstruction()) {
            publishedMode = state.getDebugMode();
            publishedGain = opts.getIntensity();
            publishedBias = opts.getNormalBias();
            publishedHalf = opts.isHalfResolution();
            publishedFast = opts.isFastReconstruction();
            binding = new SdfGiLighting((Texture2D) images[0].getTexture(), (Texture2D) images[1].getTexture(),
                    (Texture2D) images[2].getTexture(), grid.origins, opts.getBaseProbeSpacing(),
                    publishedGain, publishedBias, publishedMode >= 8 ? 0 : publishedMode, publishedHalf);
            binding.setFastReconstruction(publishedFast && publishedMode == 0);
            binding.setProbeLayout(opts.getYScale(), opts.isUseOcclusion());
            binding.setUnifiedSkySH(integratedSky != null, matchingSky);
            publishedVisibility = visibility;
            publishedShadows = opts.isSdfShadows();
            binding.setSpatialFields(visibility, publishedShadows ? scene.active : null, scene.grids());
            view.setSdfGiLighting(binding);
        }
        binding.setCascadeCenter(scene.probeCenter, traceRadius);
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
        if (state.getDebugMode() >= 9) {
            if (!state.settings().isGpuDistanceField()) {
                return "Enable GPU near field to inspect its distance textures";
            }
            if (state.getDebugMode() >= 10 && scene != null && !scene.needsMeshAttributes()) {
                return "Disable Near surface cards to inspect GPU mesh attributes";
            }
            if (scene != null && !scene.hasGpuDistance()) {
                return "GPU near field unavailable " + (voxels == null ? "" : voxels.reason);
            }
            if (scene != null) {
                return "GPU near field " + state.settings().effectiveGpuGridSize() + "^3, "
                        + state.settings().getEffectiveGpuDistanceFieldCascades() + " levels, cell range "
                        + scene.grids()[0].w + " to " + (state.settings().getEffectiveGpuDistanceFieldCascades() > 2
                                ? scene.grids()[2].w : scene.grids()[1].w)
                        + (state.isFrozen() ? " (frozen)" : "") + ", " + scene.sources();
            }
        }
        if (binding == null) {
            return inactive + streaming;
        }
        return (state.isFrozen() ? "Frozen " : "RayFlux ") + grid.size() + "/" + grid.origins.length * SdfGiGrid.COUNT
                + " scheduled, " + scene.getInstanceCount() + " instances, " + scene.getResidentCardCount()
                + " cards, " + scene.getMissingCardCount() + " missing, " + scene.getCandidateOverflowCount()
                + " overflow, " + scene.getUpdatedVoxelCount() + " voxels, " + scene.getUploadedBytes()
                + " B uploaded, " + lastCount + " probes/update, " + scene.sources()
                + (publishedVisibility != null ? ", voxel visibility " + state.settings().getVisibilityGridSize()
                        + "^3" : ", moments")
                + (state.settings().isUseOcclusion() ? "" : ", weighting off")
                + (bounceCache == null ? "" : ", cached bounces")
                + (matchingSky ? ", unified sky SH (matched intensity)"
                        : integratedSky != null ? ", unified sky SH"
                        : state.settings().isUnifiedSkySH() ? ", separate sky (no active sky input)" : "")
                + (voxels == null ? "" : voxels.budgetStatus)
                + (voxels == null || voxels.reason.isEmpty() ? "" : " fallback " + voxels.reason)
                + (budget.lastMs < 0f ? "" : " GPU=" + budget.lastMs + " ms") + streaming;
    }

    void changeVoxelSampling() {
        refreshSampling = true;
    }

    void resetHistory() {
        scrolling = false;
        fadeRemaining = 0f;
        if (grid != null) {
            grid.reset();
            if (bounceCache != null) {
                bounceRevision++;
            }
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

    private void releaseBounceCache() {
        dispose(bounceCache);
        dispose(bounceBatch);
        bounceCache = null;
        bounceBatch = null;
        publishBounces = null;
        momentUpdate = null;
        voxelUpdate = null;
    }

    void release() {
        refreshSampling = false;
        resetOnThaw = false;
        integratedSky = null;
        matchingSky = false;
        unpublish();
        if (overlay != null) {
            overlay.close();
            overlay = null;
        }
        if (voxels != null) {
            voxels.close();
            voxels = null;
        }
        if (scene != null) {
            budget.release(manager.getRenderer());
            lastCount = 0;
            responsive = 0;
            fadeProbes = null;
            fadeRemaining = 0f;
            scrolling = false;
            motion = 0f;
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
            dispose(probeHistory);
            releaseBounceCache();
            probeHistory = null;
            historyRays = 0;
            jobs = null;
            scrollJobs = null;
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
        frameSeconds = Float.isFinite(tpf) && tpf > 0f ? Math.min(tpf, 0.05f) : 1f / 60f;
    }

    @Override
    public void postFrame(FrameBuffer out) {
        int mode = state.getDebugMode();
        if (mode >= 9 && scene != null && scene.hasGpuDistance()) {
            if (mode == 9 && state.distanceDebugMaterial() != null) {
                voxels.drawSurface(view.getCamera(), state.distanceDebugMaterial(), scene);
                return;
            }
            voxels.draw(view.getCamera(), mode, scene.grids());
            return;
        }
        if (binding == null) {
            return;
        }
        if (mode == 8 && voxels != null) {
            voxels.draw(view.getCamera(), mode, null);
        } else if (mode >= 5 && mode <= 7 && forward()) {
            if (overlay == null) {
                overlay = new SdfGiProbeOverlay(assets, grid.origins.length);
            }
            overlay.draw(manager, view.getCamera(), grid.origins, state.settings().getBaseProbeSpacing(),
                    state.settings().getYScale(), images, mode);
        }
    }

    private boolean forward() {
        RenderPath path = view.getRenderPath();
        return (path == RenderPath.Inherit ? manager.getRenderPath() : path) == RenderPath.Forward;
    }

    @Override
    public void appendPostFramePasses(FrameGraph graph, ViewPort vp) {
        int mode = state.getDebugMode();
        if (mode >= 8 || (mode >= 5 && mode <= 7 && forward())) {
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
