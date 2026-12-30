package com.jme3.app;

import com.jme3.app.state.AbstractAppState;
import com.jme3.app.state.AppStateManager;
import com.jme3.environment.gi.*;
import com.jme3.material.Material;
import com.jme3.material.MaterialParams;
import com.jme3.math.Vector3f;
import com.jme3.post.WorldSettings;
import com.jme3.post.WorldSettings.DisplayOutput;
import com.jme3.post.WorldSettings.SdrOutput;
import com.jme3.renderer.Limits;
import com.jme3.scene.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/**
 * Automatic runtime services for the SimpleApplication world root. Loading an
 * asset alone has no side effects: attaching it to the root activates services
 * on the next application frame. Detached scenes release their registrations.
 * Attached WorldSettings automatically restore the main viewport post-processing
 * chain; manual FPPs take precedence. Removing the scene releases the owned chain.
 * Serialized GI volumes create a lazy page streamer. Static lightmap controls
 * stream their textures independently of the live probe atlas. PhysicsControl instances
 * create/reuse a BulletAppState when an optional Bullet implementation is present.
 * A selected {@link Start} supplies the initial main camera transform.
 * Existing physics-space assignments are never stolen. Custom controls, sounds
 * and animation clips are not automatically started. SkyLightControl and managed
 * light shadows retain their own existing renderer lifecycle.
 * Adaptive refinement children are ordinary serialized GiProbeVolume nodes:
 * discovery, external payload loading and shader binding are automatic too.
 * Regular baked grids can embed coarse data and a fine brick directory. The
 * attached world's GI settings default to one assembled full grid. Streaming
 * uses independent load and unload radii, CoarseOnly skips all fine reads.
 * See {@link WorldSettings#setGiStreaming} for setup and restoration.
 * Ship every referenced .giprobe asset with the J3O. Loading never rebakes GI.
 * Service membership is cached and refreshed after attachment, detachment,
 * material or control changes through normal scene APIs. Moving objects does not
 * rescan the world. Existing GI volumes still update their world positions and
 * payload preferences each frame, including volumes populated after attachment.
 * Disabling services releases discovery references and listeners; re-enabling
 * discovers the currently attached scene again on the next update.
 *
 * <p>Default GI budget is 256 MiB (including page CPU mirrors), preload distance
 * 200 world units for legacy chunks, unload multiplier 1.3 for those chunks,
 * upload budget 1 MiB / 2 ms (soft).
 * At most 16 volumes are active. External GI assets must ship alongside J3O.
 * Embedded bake payloads remain scene-owned even when evicted from GPU memory.
 * Headless renderers without texture limits leave GI inactive; physics still runs.
 * All configuration, attachment and queries below belong on the application
 * thread. Worker threads only load/decompress immutable external payloads.
 *
 * <pre>{@code
 * // 第一步：普通加载并挂载即可；不创建 GI 或物理管理器。
 * rootNode.attachChild(assetManager.loadModel("Scenes/World.j3o"));
 * // 挂载/移除、setMaterial、addControl/removeControl 自动刷新发现缓存。
 * // 仅移动模型不会扫描整棵场景树；已有 GI 体积的运行时属性仍逐帧检查。
 * // 第二步：下一帧服务按需创建后，可以读取并调整现有管理对象。
 * SceneServicesState services = getSceneServices();
 * GiProbeStreamer gi = services.getGiStreamer(); // 尚未出现 GI 时返回 null
 * if (gi != null) {
 *     gi.setUploadBudget(512 * 1024, 1_000_000);
 * }
 * // 若应用依赖 Bullet：stateManager.getState(BulletAppState.class)。
 * // 第三步：切回手动管理前禁用自动服务；恢复开启会重新扫描场景。
 * services.setEnabled(false);
 * services.setEnabled(true);
 * // 第四步：移除场景后自动注销；应用销毁时释放自建线程池和服务。
 * }</pre>
 * GI bindings exist only during rendering and are restored in a finally block,
 * so saving a J3O never serializes the transient multi-volume atlas. Physics
 * controls remain registered while attached; disabled controls remain disabled.
 */
public final class SceneServicesState extends AbstractAppState {
    private SimpleApplication app;
    private Start activeStart;
    private boolean startCameraEnabled = true;
    private WorldSettings activeWorld;
    private Consumer<Properties> sdfGiOverrideHandler;
    private long sdfGiVersion = -1;
    private final com.jme3.post.WorldSettingsRuntime worldSettings = new com.jme3.post.WorldSettingsRuntime();
    private boolean directionalLightmapsActive;
    private DisplayOutput displayOutput = DisplayOutput.Application;
    private SdrOutput sdrOutput = SdrOutput.APPLICATION;
    private final ScenePhysicsBridge physics = new ScenePhysicsBridge();
    private final SceneServiceCatalog catalog = new SceneServiceCatalog();
    private final Map<GiProbeVolume, Source> sources = new IdentityHashMap<>();
    private final Set<Material> bound = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Set<com.jme3.environment.gi.ProbeLightmapControl> lightmaps =
            Collections.newSetFromMap(new IdentityHashMap<>());
    private GiProbeStreamer gi;
    private WorldSettings.GiStreaming.Mode residencyMode;
    private ExecutorService io;
    private long sequence;
    private int giAtlasMiB;
    private boolean giBricks;

    private static final class Source {
        String id;
        GiProbeData data;
        GiProbeStreamingData bricks;
        String asset;
        Vector3f offset;
    }

    @Override
    public void initialize(AppStateManager manager, Application application) {
        super.initialize(manager, application);
        app = (SimpleApplication) application;
    }

    /** Created when a valid volume is attached. The scene keeps ownership of the bake data. */
    public GiProbeStreamer getGiStreamer() {
        return gi;
    }

    /**
     * Startup hook for the optional SDFGI project provider. Register on the
     * application thread before the first scene update. The handler receives
     * a copy only when the winning world or its SDFGI settings change. A null
     * or empty argument restores project settings. Games normally use
     * {@link WorldSettings#setSdfGiOverrides(Properties)} instead.
     *
     * @param handler consumer for the main viewport, null for no provider
     */
    public void setSdfGiOverrideHandler(Consumer<Properties> handler) {
        sdfGiOverrideHandler = handler;
        sdfGiVersion = -1;
    }

    private void syncSdfGi(WorldSettings world) {
        if (sdfGiOverrideHandler == null) {
            return;
        }
        long version = world != null && world.isEnabled() ? world.getSdfGiOverridesVersion() : -1;
        if (world != activeWorld || version != sdfGiVersion) {
            sdfGiVersion = version;
            sdfGiOverrideHandler.accept(version == -1 ? null : world.getSdfGiOverrides());
        }
    }

    @Override
    public void update(float tpf) {
        catalog.refresh(app.getRootNode());
        physics.update(app, catalog.controls);
        WorldSettings selected = selectWorld();
        syncSdfGi(selected);
        if (selected != activeWorld) {
            activeWorld = selected;
            if (selected != null && selected.getEditorOptions().containsKey(WorldSettings.GAME_VIRTUAL_TEXTURES)) {
                for (var provider : java.util.ServiceLoader.load(com.jme3.app.state.ProjectAppStateProvider.class)) {
                    provider.worldChanged(app, selected);
                }
            }
        }
        WorldSettings.applyLightmapIndirect(app.getViewPort(), selected);
        app.getViewPort().setGiSpecularOcclusionRoughnessRange(
                selected == null ? WorldSettings.DEFAULT_GI_SPECULAR_OCCLUSION_ROUGHNESS_START
                        : selected.getGiSpecularOcclusionRoughnessStart(),
                selected == null ? WorldSettings.DEFAULT_GI_SPECULAR_OCCLUSION_ROUGHNESS_END
                        : selected.getGiSpecularOcclusionRoughnessEnd());
        app.getViewPort().setGiSpecularOcclusionEnabled(selected != null && selected.isEnabled()
                && selected.isGiSpecularOcclusionEnabled());
        app.getViewPort().setTerrainDetailSettings(selected == null ? null
                : Boolean.valueOf(selected.isEnabled() && selected.isTerrainDetailPreservationEnabled()),
                selected == null ? 1f : selected.getTerrainDetailTileScale(),
                selected == null ? 0f : selected.getTerrainDetailRoughnessFloor());
        app.getViewPort().setHalfResolutionProbeGi(selected != null && selected.isHalfResolutionProbeGi());
        app.getViewPort().setProbeGiFullFallback(selected == null || selected.isProbeGiFullFallback());
        worldSettings.sync(selected, app.getAssetManager(), app.getViewPort(), app.getRenderer().getCaps());
        displayOutput = selected == null ? DisplayOutput.Application : selected.getDisplayOutput();
        sdrOutput = selected == null ? SdrOutput.APPLICATION : selected.getSdrOutput();
    }

    /**
     * Returns the winning world's SDR preferences after the scene update.
     * Detached worlds and disabled services leave application settings intact.
     * Query on the application thread at the window's output boundary.
     *
     * @return the current scene preferences, or the application fallback
     * @see WorldSettings#setPostProcessing
     */
    public SdrOutput getSdrOutput() {
        return sdrOutput;
    }

    private WorldSettings selectWorld() {
        WorldSettings selected = null;
        for (WorldSettings candidate : catalog.worlds) {
            if (selected == null || candidate.getPriority() > selected.getPriority()) {
                selected = candidate;
            }
        }
        return selected;
    }

    /**
     * Returns the attached world's display mode after scene services update.
     * With no configured world or disabled services, use the application's launch setting.
     *
     * @return current scene display mode on the application thread
     * @see com.jme3.post.WorldSettings#setDisplayOutput(DisplayOutput)
     */
    public DisplayOutput getDisplayOutput() {
        return displayOutput;
    }

    /**
     * Controls camera placement from attached Start nodes on the render thread.
     * Enabled by default. A different winning Start is applied once, before
     * drawing. Re-enabling applies the current winner on the next render.
     * See {@link com.jme3.scene.Start} for the editor and Java usage.
     */
    public void setStartCameraEnabled(boolean enabled) {
        if (startCameraEnabled != enabled) {
            startCameraEnabled = enabled;
            activeStart = null;
        }
    }

    private void updateStartCamera() {
        if (!startCameraEnabled) {
            return;
        }
        Start selected = null;
        for (Start candidate : catalog.starts) {
            if (selected == null || candidate.getPriorityId() >= selected.getPriorityId()) {
                selected = candidate;
            }
        }
        if (selected != activeStart) {
            activeStart = selected;
            if (selected != null) {
                selected.positionCamera(app.getCamera());
            }
        }
    }

    /** Called by SimpleApplication after the scene's geometric update. */
    void prepareRender() {
        if (!isEnabled() || !isInitialized()) {
            return;
        }
        catalog.refresh(app.getRootNode());
        updateStartCamera();
        Integer textureLimit = app.getRenderer().getLimits().get(Limits.TextureSize);
        if (textureLimit == null || textureLimit < 16) {
            closeGi();
            return;
        }
        Set<GiProbeVolume> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        boolean bricks = false;
        for (GiProbeVolume volume : catalog.volumes) {
            GiProbeStreamingData streaming = volume.getStreamingData();
            if (volume.getData() != null || volume.getStreamAsset() != null || streaming != null) {
                seen.add(volume);
            }
            bricks |= streaming != null;
        }
        lightmaps.removeIf(lightmap -> {
            if (!catalog.controls.contains(lightmap)) {
                lightmap.clearResidency();
                return true;
            }
            return false;
        });
        WorldSettings world = selectWorld();
        boolean lightmapMipEnabled = (world == null
                ? WorldSettings.DEFAULT_LIGHTMAP_MIP_ENABLED : world.isLightmapMipEnabled())
                && ProbeLightmapControl.supportsMipSampling(app.getRenderer());
        for (var control : catalog.controls) {
            if (control instanceof com.jme3.environment.gi.ProbeLightmapControl) {
                var lightmap = (com.jme3.environment.gi.ProbeLightmapControl) control;
                lightmaps.add(lightmap);
                lightmap.updateResidency(app.getAssetManager(), app.getCamera().getLocation(), true, lightmapMipEnabled);
            }
        }
        boolean useDirectional = world == null
                ? WorldSettings.DEFAULT_DIRECTIONAL_LIGHTMAP_ENABLED : world.isDirectionalLightmapEnabled();
        if (useDirectional || directionalLightmapsActive) {
            for (var lightmap : lightmaps) {
                lightmap.updateDirectionalResidency(app.getAssetManager(), useDirectional);
            }
            directionalLightmapsActive = useDirectional;
        }
        if (seen.isEmpty()) {
            closeGi();
            return;
        }
        WorldSettings.GiStreaming settings = world == null ? WorldSettings.GiStreaming.DEFAULTS : world.getGiStreaming();
        int atlasMiB = settings.getAtlasMiB();
        if (gi == null || residencyMode != settings.getMode() || giAtlasMiB != atlasMiB || (bricks && !giBricks)) {
            closeGi();
            io = Executors.newFixedThreadPool(2, runnable -> {
                Thread thread = new Thread(runnable, "jME GI streaming");
                thread.setDaemon(true);
                return thread;
            });
            long gpu = (long) atlasMiB << 20;
            long total = Math.max(256L << 20, gpu * 4);
            gi = new GiProbeStreamer(io, total, textureLimit, 200, app.getRenderer(),
                    bricks || atlasMiB != 64 ? gpu : 0);
            giAtlasMiB = atlasMiB;
            giBricks = bricks;
            residencyMode = settings.getMode();
            gi.setUnloadMultiplier(1.3);
        }
        gi.setPolicy(settings);
        gi.setSingleProbeVisibility(world == null ? WorldSettings.DEFAULT_SINGLE_PROBE_VISIBILITY : world.isSingleProbeVisibility());
        gi.setOctahedralProbeIrradiance(world == null ? WorldSettings.DEFAULT_OCTAHEDRAL_PROBE_IRRADIANCE : world.isOctahedralProbeIrradiance());
        Iterator<Map.Entry<GiProbeVolume, Source>> iterator = sources.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<GiProbeVolume, Source> entry = iterator.next();
            if (!seen.contains(entry.getKey())) {
                gi.unregister(entry.getValue().id);
                iterator.remove();
            }
        }
        for (GiProbeVolume volume : seen) {
            GiProbeData data = volume.getData();
            GiProbeStreamingData streaming = volume.getStreamingData();
            String asset = volume.getStreamAsset();
            Vector3f offset = volume.getWorldTranslation();
            Source old = sources.get(volume);
            if (old != null && old.data == data && old.bricks == streaming && Objects.equals(old.asset, asset)
                    && old.offset.equals(offset)) {
                gi.setAppearance(old.id, volume.getIntensity(), volume.getFadeDistance(), volume.isStabilizedBlending(), volume.isSmoothBlending(), volume.isWideProbeSampling(), volume.isCurvedReceiverCorrection());
                gi.setEnvironmentSpecularIntensity(old.id, volume.getEnvironmentSpecularIntensity());
                continue;
            }
            if (old != null) {
                gi.unregister(old.id);
            }
            Source source = new Source();
            source.id = "scene-volume-" + sequence++;
            source.data = data;
            source.bricks = streaming;
            source.asset = asset;
            source.offset = offset.clone();
            gi.registerVolume(source.id, volume, app.getAssetManager());
            sources.put(volume, source);
            gi.setAppearance(source.id, volume.getIntensity(), volume.getFadeDistance(), volume.isStabilizedBlending(), volume.isSmoothBlending(), volume.isWideProbeSampling(), volume.isCurvedReceiverCorrection());
            gi.setEnvironmentSpecularIntensity(source.id, volume.getEnvironmentSpecularIntensity());
        }
        gi.update(app.getCamera().getLocation(), 0, 0, 0);
        for (Material material : catalog.materials) {
            if (supportsGi(material)) {
                gi.addMaterial(material);
                bound.add(material);
            }
        }
    }

    private boolean supportsGi(Material material) {
        for (String name : new String[]{"GiIrradiance", "GiMoments", MaterialParams.GI_VOLUME_DATA,
                MaterialParams.GI_VOLUME_COUNT, "GiTextureSize", "GiBias", "GiEnabled", "GiSkyVisibility"}) {
            if (material.getMaterialDef().getMaterialParam(name) == null) {
                return false;
            }
        }
        return true;
    }

    void finishRender() {
        if (gi != null) {
            for (Material material : bound) {
                gi.removeMaterial(material);
            }
        }
        bound.clear();
    }

    private void closeGi() {
        finishRender();
        if (gi != null) {
            gi.close();
            gi = null;
        }
        if (io != null) {
            io.shutdownNow();
            io = null;
        }
        sources.clear();
    }

    @Override
    public void setEnabled(boolean enabled) {
        if (!enabled) {
            syncSdfGi(null);
            activeWorld = null;
            if (app != null) {
                WorldSettings.applyLightmapIndirect(app.getViewPort(), null);
                app.getViewPort().setGiSpecularOcclusionEnabled(false);
                app.getViewPort().setTerrainDetailSettings(null, 1f, 0f);
                app.getViewPort().setHalfResolutionProbeGi(false);
                app.getViewPort().setProbeGiFullFallback(true);
            }
            displayOutput = DisplayOutput.Application;
            sdrOutput = SdrOutput.APPLICATION;
            worldSettings.close();
            closeGi();
            clearLightmaps();
            physics.close();
            catalog.close();
            activeStart = null;
        }
        super.setEnabled(enabled);
    }

    @Override
    public void cleanup() {
        syncSdfGi(null);
        activeWorld = null;
        if (app != null) {
            WorldSettings.applyLightmapIndirect(app.getViewPort(), null);
            app.getViewPort().setGiSpecularOcclusionEnabled(false);
            app.getViewPort().setTerrainDetailSettings(null, 1f, 0f);
            app.getViewPort().setHalfResolutionProbeGi(false);
            app.getViewPort().setProbeGiFullFallback(true);
        }
        displayOutput = DisplayOutput.Application;
        sdrOutput = SdrOutput.APPLICATION;
        worldSettings.close();
        closeGi();
        clearLightmaps();
        physics.close();
        catalog.close();
        activeStart = null;
        app = null;
        super.cleanup();
    }

    private void clearLightmaps() {
        lightmaps.forEach(com.jme3.environment.gi.ProbeLightmapControl::clearResidency);
        lightmaps.clear();
        directionalLightmapsActive = false;
    }
}
