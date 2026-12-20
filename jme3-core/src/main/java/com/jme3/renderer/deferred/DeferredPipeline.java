/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are
 * met:
 *
 * * Redistributions of source code must retain the above copyright
 *   notice, this list of conditions and the following disclaimer.
 *
 * * Redistributions in binary form must reproduce the above copyright
 *   notice, this list of conditions and the following disclaimer in the
 *   documentation and/or other materials provided with the distribution.
 *
 * * Neither the name of 'jMonkeyEngine' nor the names of its contributors
 *   may be used to endorse or promote products derived from this software
 *   without specific prior written permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS
 * "AS IS" AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED
 * TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR
 * PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR
 * CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL,
 * EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO,
 * PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR
 * PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF
 * LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING
 * NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS
 * SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
 */
package com.jme3.renderer.deferred;

import com.jme3.asset.AssetManager;
import com.jme3.light.AmbientLight;
import com.jme3.light.DefaultLightFilter;
import com.jme3.light.DirectionalLight;
import com.jme3.light.Light;
import com.jme3.light.LightList;
import com.jme3.light.LightProbe;
import com.jme3.light.PointLight;
import com.jme3.light.SpotLight;
import com.jme3.material.Material;
import com.jme3.material.MatParamOverride;
import com.jme3.material.MaterialDef;
import com.jme3.material.MaterialParams;
import com.jme3.material.RenderState;
import com.jme3.material.ShadingModel;
import com.jme3.material.TechniqueDef;
import com.jme3.renderer.Camera;
import com.jme3.renderer.Caps;
import com.jme3.renderer.Limits;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.RenderPath;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.ViewPort;
import com.jme3.renderer.pipeline.OpaquePipeline;
import com.jme3.renderer.framegraph.FrameGraph;
import com.jme3.renderer.framegraph.ResourceHandle;
import com.jme3.renderer.framegraph.ResourceAccess;
import com.jme3.renderer.framegraph.RenderTarget;
import com.jme3.renderer.framegraph.RenderTargetDefinition;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.renderer.queue.GeometryList;
import com.jme3.renderer.queue.RenderQueue;
import com.jme3.scene.Geometry;
import com.jme3.texture.Texture;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;

/**
 * Draws opaque geometry with deferred lighting. Passes operate on borrowed frame data; resources
 * belong to this viewport alone. Culling policy is separate from pipeline type.
 * GBuffer allocation and light tiles use physical render-target pixels, including
 * HiDPI outputs, while preserving the application's logical camera dimensions.
 *
 * <p>Install from {@code SimpleApplication.simpleInitApp()} or another render-thread
 * callback. Share the manager's registry to reuse its custom shading models:</p>
 * <pre>{@code
 * DeferredPipeline pipeline = new DeferredPipeline(
 *         assetManager, renderManager.getDeferredShadingModels());
 * pipeline.setLightCullingMode(LightCullingMode.GPU);
 * pipeline.setTileSize(16);
 * renderManager.setPipeline(viewPort, pipeline);
 *
 * // Change the backend without replacing the pipeline.
 * pipeline.setLightCullingMode(LightCullingMode.CPU);
 * pipeline.setLightCullingMode(LightCullingMode.Auto);
 *
 * // Explicitly use Forward for this viewport.
 * renderManager.setPipeline(viewPort, new OpaqueForwardPipeline());
 *
 * // Or return control to RenderPath selection and select Forward.
 * renderManager.setPipeline(viewPort, null);
 * viewPort.setRenderPath(RenderPath.Inherit);
 * renderManager.setRenderPath(RenderPath.Forward);
 * }</pre>
 * <p>{@code OpaqueForwardPipeline} is in {@code com.jme3.renderer.pipeline};
 * {@code RenderPath} is in {@code com.jme3.renderer}. The manager initializes,
 * resizes and cleans up the installed pipeline. Do not call these lifecycle
 * methods yourself while it is installed, or share an instance across viewports.
 * A directly installed pipeline takes precedence over RenderPath selection.</p>
 * @see RenderManager#setPipeline(ViewPort, OpaquePipeline)
 */
public final class DeferredPipeline implements OpaquePipeline {
    private final AssetManager assets;
    private final ShadingModelRegistry models;
    private final List<Geometry> forward = new ArrayList<>();
    private final List<DeferredBatch> batches = new ArrayList<>();
    private final DeferredPass cullingPass = new LightCullingPass();
    private final DeferredPass surfacePass = new GBufferPass();
    private final DeferredLightingPass lightingPass = new DeferredLightingPass();
    private final DeferredProbeGiPass probeGiPass = new DeferredProbeGiPass();
    private DeferredRenderContext frame;
    private FrameGraph graph;
    private RenderManager rm;
    private ViewPort vp;
    private Renderer renderer;
    private int batchCount, deferredCount, forwardCount;
    private int tileSize = 16;
    private boolean enabled = true;
    private LightCullingMode cullingMode = LightCullingMode.Auto;
    private RenderPath activePath = RenderPath.Forward;
    private String fallbackReason = "";

    /**
     * Creates a pipeline with a private model registry, default Auto culling and
     * 16-pixel tiles. Use the two-argument constructor to share custom models.
     * @param assets non-null asset manager used to load pipeline shaders
     */
    public DeferredPipeline(AssetManager assets) {
        this(assets, new ShadingModelRegistry());
    }
    /**
     * Creates a pipeline using an existing registry, without allocating GPU resources.
     * Example: {@code new DeferredPipeline(assetManager,
     * renderManager.getDeferredShadingModels())}. Install with RenderManager.setPipeline; the
     * manager owns its lifecycle.
     * @param assets non-null asset manager
     * @param models non-null registry, which may be shared by multiple pipelines
     */
    public DeferredPipeline(AssetManager assets, ShadingModelRegistry models) {
        this.assets = Objects.requireNonNull(assets);
        this.models = Objects.requireNonNull(models);
    }
    /**
     * Returns the shared viewport graph for read-only execution-order/pool diagnostics.
     * Do not execute, clear or close it while this pipeline is installed.
     * @return shared graph after pass registration, otherwise null
     */
    public FrameGraph getFrameGraph() {
        return graph;
    }
    public ShadingModelRegistry getShadingModels() {
        return models;
    }
    /**
     * Selects light-list construction on the render thread, for example
     * {@code pipeline.setLightCullingMode(LightCullingMode.GPU)}.
     * GPU and Auto can fall back to CPU; unsupported deferred viewport states
     * use Forward. After rendering, inspect {@link #getActivePath()} and
     * {@link #getFallbackReason()} rather than assuming the request was used.
     * None still uses deferred lighting, but does not build tiled light lists.
     * @param mode non-null requested culling policy
     */
    public void setLightCullingMode(LightCullingMode mode) {
        cullingMode = Objects.requireNonNull(mode);
    }
    public LightCullingMode getLightCullingMode() {
        return cullingMode;
    }
    /**
     * Enables deferred rendering or leaves the opaque queue to Forward when false.
     * Example: {@code pipeline.setEnabled(false)} temporarily bypasses this pipeline
     * without releasing its resources or removing its viewport override.
     * @param enabled true to render supported opaque geometry through deferred passes
     */
    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }
    /**
     * Sets tile width and height in pixels on the render thread.
     * Example: {@code pipeline.setTileSize(16)}. Values need not be powers of two.
     * Tune against representative scenes; smaller tiles can increase CPU binning
     * cost. RenderManager.setDeferredTileSize does not configure this directly
     * installed pipeline.
     * @param size tile dimension, from 1 through 256 inclusive
     */
    public void setTileSize(int size) {
        if (size < 1 || size > 256) {
            throw new IllegalArgumentException("Tile size must be 1..256");
        }
        tileSize = size;
    }
    public int getTileSize() {
        return tileSize;
    }
    /**
     * Returns the last reported concrete path, initially Forward. Query after the
     * viewport has rendered (for example in a SceneProcessor.postFrame callback).
     * This is not a per-geometry report: unsupported geometry can still use Forward,
     * and multiple independent light scopes can choose different culling backends.
     * @return most recently reported rendering path
     */
    public RenderPath getActivePath() {
        return activePath;
    }
    /** @return opaque geometries consumed by deferred passes in the latest render */
    public int getDeferredGeometryCount() {
        return deferredCount;
    }
    /** @return opaque geometries left for Forward; excludes transparent/GUI queues */
    public int getForwardGeometryCount() {
        return forwardCount;
    }
    /**
     * Returns the current diagnostic text, or an empty string if none was recorded.
     * Query after rendering alongside getActivePath and the geometry counts.
     * This is not an aggregate reason list for all geometry/light scopes, and an
     * empty string does not imply every geometry was rendered through deferred.
     * @return fallback diagnostic, never null
     */
    public String getFallbackReason() {
        return fallbackReason;
    }

    @Override
    public void initialize(RenderManager manager, ViewPort viewport) {
        if (frame != null) {
            throw new IllegalStateException("Pipeline already initialized");
        }
        rm = Objects.requireNonNull(manager);
        vp = Objects.requireNonNull(viewport);
        renderer = manager.getRenderer();
        frame = new DeferredRenderContext(rm, vp, new DeferredResources(assets, renderer), models);
    }
    @Override
    public boolean isInitialized() {
        return frame != null;
    }
    @Override
    public void reshape(int width, int height) {
        if (frame != null) {
            frame.resources.releaseTargets();
        }

    }
    private boolean hasApplicationOverrides() {
        // Upstream always supplies BoundDrawBuffer for framebuffer routing.
        // It is also required by the GBuffer techniques and is not a user override.
        int internalOverrides = rm.getPassDrawBufferTargetIdToShaders() ? 1 : 0;
        for (MatParamOverride override : rm.getForcedMatParams()) {
            if (rm.getShadowManager(vp).isManagedOverride(override)) {
                internalOverrides++;
            }
        }
        return rm.getForcedMatParams().size() > internalOverrides;
    }

    private boolean supported(Geometry geometry) {
        Material material = geometry.getMaterial();
        MaterialDef def = material.getMaterialDef();
        int id = models.resolve(def, assets);
        if (id == 0 || !models.supports(id) || def.getTechniqueDefs(TechniqueDef.G_BUFFER) == null
            || material.isTransparent()) {
            return false;
        }
        RenderState state = material.getAdditionalRenderState();
        if (state.getBlendMode() != RenderState.BlendMode.Off || state.isWireframe()
            || !state.isDepthTest() || !state.isDepthWrite() || !state.isColorWrite()
            || state.isStencilTest() || state.isPolyOffset()
            || state.getDepthFunc() != RenderState.TestFunction.LessOrEqual) {
            return false;
        }
        if (material.getActiveTechnique() != null
            && !TechniqueDef.DEFAULT_TECHNIQUE_NAME.equals(
                material.getActiveTechnique().getDef().getName())) {
            return false;
        }
        // A GBuffer technique explicitly opts into the surface contract for its model ID.
        return true;
    }

    private boolean supportedLights(LightList list) {
        for (int i = 0; i < list.size(); i++) {
            Light l = list.get(i);
            if (!(l instanceof AmbientLight || l instanceof DirectionalLight
                    || l instanceof PointLight || l instanceof SpotLight
                    || l instanceof LightProbe || l instanceof com.jme3.light.EnvironmentLight)) {
                return false;
            }
        }
        return true;
    }

    @Override
    public void render(RenderQueue queue) {
        try (FrameGraph standalone = new FrameGraph()) {
            standalone.addExpansionPass("Deferred", current -> appendPasses(current, queue));
            standalone.execute(rm, vp, queue);
        }
        graph = null;
    }

    @Override
    public void appendPasses(FrameGraph graph, RenderQueue queue) {
        if (frame == null) {
            throw new IllegalStateException("Pipeline not initialized");
        }
        this.graph = graph; // Borrowed viewport graph; never close/clear it from this pipeline.
        renderFrame(queue);
        graph.addPass("ReleaseFrameReferences", context -> {
            for (DeferredBatch batch : batches) {
                batch.reset();
            }
            forward.clear();
            frame.lights.clear();
        }).sideEffect();
    }

    private void renderFrame(RenderQueue queue) {
        deferredCount = 0;
        forwardCount = queue.getOpaqueQueue().size();
        activePath = RenderPath.Forward;
        fallbackReason = "";
        if (!enabled) {
            frame.resources.releaseTargets();
            return;
        }
        renderer.setFrameBuffer(vp.getOutputFrameBuffer());
        if (renderer.getCurrentFrameBufferSamples() > 1) {
            fallbackReason = "Multisampled targets retain forward rendering; use FXAA for deferred";
            return;
        }
        Camera camera = vp.getCamera();
        if (camera.getWidth() <= 0 || camera.getHeight() <= 0) {
            fallbackReason = "Viewport has no drawable area";
            return;
        }
        EnumSet<Caps> caps = renderer.getCaps();
        if (!caps.containsAll(EnumSet.of(Caps.GLSL330, Caps.FrameBufferMRT, Caps.FloatColorBuffer))
            || renderer.getLimits().get(Limits.FrameBufferMrtAttachments) < 5) {
            fallbackReason = "Requires GLSL330 and five floating-point MRT attachments";
            return;
        }
        if (camera.getViewPortLeft() != 0 || camera.getViewPortBottom() != 0
            || camera.getViewPortRight() != 1 || camera.getViewPortTop() != 1 || !vp.isClearDepth()
            || rm.getForcedTechnique() != null || rm.getForcedMaterial() != null
            || (vp.getOutputFrameBuffer() != null && vp.getOutputFrameBuffer().getSamples() > 1)
            || rm.getForcedRenderState() != null || hasApplicationOverrides()
            || rm.getLightFilter() == null
            || rm.getLightFilter().getClass() != DefaultLightFilter.class) {
            fallbackReason = "Viewport or render overrides require forward rendering";
            return;
        }
        forward.clear();
        batchCount = 0;
        boolean specularOcclusion = rm.isGiSpecularOcclusionEnabled();
        GeometryList opaque = queue.getOpaqueQueue();
        for (Geometry geometry : opaque) {
            LightList worldLights = geometry.getWorldLightList();
            var direct = geometry.getResidentDirectLightmap();
            String directId = null;
            if (direct != null) {
                // A single band fits the GBuffer when the writer handles baked direct coverage.
                var writers = geometry.getMaterial().getMaterialDef().getTechniqueDefs(TechniqueDef.G_BUFFER);
                if (direct.getDirectBandCount() != 1 || writers == null || writers.isEmpty()
                        || !"BAKED_DIRECT_LIGHTMAP".equals(writers.get(0).getShaderParamDefine("GiBakedDirect"))
                        || GBufferPass.parameter(geometry, "DebugValuesMode") != null) {
                    forward.add(geometry);
                    continue;
                }
                String id = direct.getDirectShadowId(0);
                if (rm.findBakedDirectLight(id) != null) {
                    directId = id;
                }
            }
            if (!supported(geometry) || !supportedLights(worldLights)) {
                forward.add(geometry);
                continue;
            }
            Texture ramp = (Texture) GBufferPass.parameter(geometry, "ColorRamp");
            float strength = 1f;
            float luminance = 0.125f;
            if (specularOcclusion) {
                Object strengthValue = GBufferPass.parameter(geometry, "GiSpecularOcclusionStrength");
                Object luminanceValue = GBufferPass.parameter(geometry, "GiSpecularOcclusionLuminance");
                if (strengthValue instanceof Float) {
                    strength = (Float) strengthValue;
                }
                if (luminanceValue instanceof Float) {
                    luminance = (Float) luminanceValue;
                }
            }
            DeferredBatch selected = null;
            for (int i = 0; i < batchCount; i++) {
                DeferredBatch candidate = batches.get(i);
                boolean matches = specularOcclusion
                        ? candidate.matches(worldLights, ramp, strength, luminance)
                        : candidate.matches(worldLights, ramp);
                if (matches) {
                    selected = candidate;
                    break;
                }
            }
            if (selected == null) {
                if (batchCount == batches.size()) {
                    batches.add(new DeferredBatch());
                }
                selected = batches.get(batchCount++);
                selected.reset();
                selected.colorRamp = ramp;
                if (specularOcclusion) {
                    selected.giSpecularOcclusionStrength = strength;
                    selected.giSpecularOcclusionLuminance = luminance;
                }
                for (Light light : worldLights) {
                    if (!(light instanceof LightProbe) && !(light instanceof com.jme3.light.EnvironmentLight)) {
                        selected.lights.add(light);
                        selected.identities.add(light);
                    }
                }
            }
            if (directId != null) {
                if (selected.directShadowId != null && !selected.directShadowId.equals(directId)) {
                    // Keep the original light scope in a single fullscreen pass.
                    forward.add(geometry);
                    continue;
                }
                selected.directShadowId = directId;
            }
            selected.geometries.add(geometry);
        }
        com.jme3.renderer.DepthPrePass depthPass = vp.getDepthPrePass();
        if (graph.needsSceneNormals() && !canDecodeNormals(queue)) {
            graph.planSceneNormals(null, null);
        }
        ResourceHandle<FrameBuffer> sharedDepth = null;
        ResourceHandle<RenderTarget> commonDepth = null;
        if (depthPass != null && batchCount > 0) {
            depthPass.preserveDeferredDepth();
        }
        if (depthPass != null && depthPass.pyramidSource() != null) {
            sharedDepth = graph.importResource(MaterialParams.SCENE_DEPTH + "/HiZ", FrameBuffer.class, depthPass::pyramidSource);
        } else if (depthPass != null && batchCount > 1) {
            // Separate lighting scopes must agree on visibility. Keep the
            // prepass immutable while each batch writes its own attachments.
            ResourceHandle<RenderTarget> sceneDepth = graph.createResource(MaterialParams.SCENE_DEPTH,
                    new RenderTargetDefinition(1f, 1, Image.Format.Depth24));
            int count = batchCount;
            graph.addPass("DepthPrePass", context -> {
                renderer.setFrameBuffer(context.get(sceneDepth).getFrameBuffer());
                renderer.clearBuffers(false, true, false);
                rm.setCamera(frame.camera(), false);
                for (int i = 0; i < count; i++) {
                    for (Geometry geometry : batches.get(i).geometries) {
                        depthPass.draw(rm, geometry);
                    }
                }
            }).write(sceneDepth);
            commonDepth = sceneDepth;
        }
        for (int i = 0; i < batchCount; i++) {
            appendBatch(batches.get(i), i, sharedDepth, commonDepth);
        }
        graph.addPass("ForwardFallbackQueue", context -> {
            opaque.clear();
            for (Geometry geometry : forward) {
                opaque.add(geometry);
            }
            forwardCount = forward.size();
        }).sideEffect();
    }

    private boolean canDecodeNormals(RenderQueue queue) {
        // Different light batches own different transient surfaces. Do not
        // decode a partial image or interpret a custom payload as a normal.
        if (batchCount != 1 || !forward.isEmpty()
                || !queue.isQueueEmpty(RenderQueue.Bucket.Transparent)
                || !queue.isQueueEmpty(RenderQueue.Bucket.Gui)
                || !queue.isQueueEmpty(RenderQueue.Bucket.Sky)) {
            return false;
        }
        for (Geometry geometry : batches.get(0).geometries) {
            MaterialDef definition = geometry.getMaterial().getMaterialDef();
            int model = definition.getShadingId();
            boolean builtIn = definition.getDeferredLightingShader() == null
                    && (model == ShadingModel.Lighting.getId() || model == ShadingModel.PBRLighting.getId());
            boolean custom = definition.hasGBufferWorldNormal()
                    && (model > ShadingModel.Unshaded.getId() || definition.getDeferredLightingShader() != null);
            if ((!builtIn && !custom) || Boolean.TRUE.equals(GBufferPass.parameter(geometry, "VertexLighting"))) {
                return false;
            }
        }
        return true;
    }

    private void appendBatch(DeferredBatch batch, int index, ResourceHandle<FrameBuffer> sharedDepth,
            ResourceHandle<RenderTarget> commonDepth) {
        String name = "Batch[" + index + "]/";
        boolean[] ready = {false};
        boolean temporal = vp.getTemporalScene() != null && vp.getTemporalScene().isGBufferPass();
        if (rm.isDeferredProbeGiInLighting()
                && renderer.getLimits().get(Limits.FrameBufferMrtAttachments) >= 7
                && renderer.getLimits().get(Limits.FragmentTextureUnits) >= 20) {
            batch.probeGi = DeferredProbeGi.select(batch);
        }
        SdfGiLighting sdfGi = vp.getSdfGiLighting();
        if (sdfGi != null && sdfGi.enabled(renderer.getLimits().get(Limits.FragmentTextureUnits),
                batch.probeGi != null)) {
            // Write the nearest sphere depth once. Subsequent batches and
            // Forward draws occlude it through the ordinary depth test.
            if (index == 0 && sdfGi.getDebugMode() >= 5) {
                batch.visualizeSdfGi = true;
                batch.sdfGi = sdfGi;
            } else {
                for (Geometry geometry : batch.geometries) {
                    if (SdfGiLighting.accepts(geometry, batch)) {
                        batch.sdfGi = sdfGi;
                        break;
                    }
                }
            }
        }
        batch.ssgi = SSGIFilter.active(vp);
        Image.Format[] colors = temporal
                ? new Image.Format[]{Image.Format.RGBA32F, Image.Format.RGBA16F, Image.Format.RGBA16F,
                    Image.Format.RGBA16F, Image.Format.RGBA16F, Image.Format.RGBA16F}
                : new Image.Format[]{Image.Format.RGBA32F, Image.Format.RGBA16F, Image.Format.RGBA16F,
                    Image.Format.RGBA16F, Image.Format.RGBA16F};
        if (batch.probeGi != null) {
            colors = java.util.Arrays.copyOf(colors, 7);
            colors[5] = temporal ? Image.Format.RGBA16F : Image.Format.RGBA8;
            colors[6] = Image.Format.RGBA32F;
        }
        if (batch.ssgi != null && !batch.visualizeSdfGi) {
            // Preserve the existing GI and shadow bindings on smaller GPUs.
            int units = renderer.getLimits().get(Limits.FragmentTextureUnits);
            int reserved = batch.probeGi == null ? 13 : 20;
            if (batch.sdfGi != null) {
                reserved += batch.sdfGi.units();
                if (batch.sdfGi.useHalf(units, batch.probeGi != null)) {
                    reserved += 2;
                }
            }
            batch.screenMode = batch.ssgi.mode(colors.length, units - reserved);
            if ((batch.screenMode & 2) != 0) {
                colors = java.util.Arrays.copyOf(colors, colors.length + 1);
                colors[colors.length - 1] = Image.Format.RGBA16F;
            }
        }
        com.jme3.renderer.DepthPrePass depthPass = vp.getDepthPrePass();
        ResourceHandle<RenderTarget> target = graph.createResource(name + (depthPass == null ? TechniqueDef.G_BUFFER : MaterialParams.SCENE_DEPTH),
            new RenderTargetDefinition(1f, 1, Image.Format.Depth24, colors));
        ResourceHandle<RenderTarget> surfaces = depthPass == null ? target : graph.nextVersion(name + TechniqueDef.G_BUFFER, target);
        ResourceHandle<FrameBuffer> output = graph.importResource(name + "Output",
            FrameBuffer.class, () -> vp.getOutputFrameBuffer());
        graph.addPass(name + "LightCulling", context -> {
            frame.batch = batch;
            frame.tileSize = tileSize;
            frame.cullingMode = cullingMode;
            ready[0] = cullingPass.execute(frame);
            if (!frame.fallbackReason.isEmpty()) {
                fallbackReason = frame.fallbackReason;
            }
            if (!ready[0]) {
                forward.addAll(batch.geometries);
            }
        }).sideEffect();
        if (depthPass != null) {
            String pass = sharedDepth == null && commonDepth == null ? "DepthPrePass" : "LoadSceneDepth";
            FrameGraph.PassBuilder prepare = graph.addPass(name + pass, context -> {
                if (!ready[0]) {
                    return;
                }
                FrameBuffer buffer = context.get(target).getFrameBuffer();
                if (sharedDepth != null) {
                    renderer.copyFrameBuffer(context.get(sharedDepth), buffer, false, true);
                } else if (commonDepth != null) {
                    renderer.copyFrameBuffer(context.get(commonDepth).getFrameBuffer(), buffer, false, true);
                } else {
                    renderer.setFrameBuffer(buffer);
                    renderer.clearBuffers(false, true, false);
                    rm.setCamera(frame.camera(), false);
                    for (Geometry geometry : batch.geometries) {
                        depthPass.draw(rm, geometry);
                    }
                }
            }).write(target);
            if (sharedDepth != null) {
                prepare.read(sharedDepth);
            } else if (commonDepth != null) {
                prepare.read(commonDepth);
            }
        }
        // nextVersion orders attachment loads. A read here would instead mean sampling
        // a texture while rendering to it, which is invalid on both backends.
        graph.addScenePass(name + TechniqueDef.G_BUFFER, context -> {
            if (ready[0]) {
                frame.resources.borrowTargets(context.get(surfaces), temporal);
                surfacePass.execute(frame);
                vp.notifyGBuffer(index, context.get(surfaces));
            }
        }).write(surfaces);
        if (graph.needsSceneNormals()) {
            // Declare the consumer in the same scope as the transient.
            // Culling readiness is known only at execution time.
            graph.planSceneNormals(surfaces, () -> ready[0]);
        }
        boolean halfGi = vp.isHalfResolutionProbeGi() && batch.probeGi != null
                && renderer.getLimits().get(Limits.FragmentTextureUnits) >= 24;
        ResourceHandle<RenderTarget> resolvedGi;
        ResourceHandle<RenderTarget> fallbackGi;
        if (halfGi) {
            ResourceHandle<RenderTarget> half = graph.createResource(name + "GI/Half",
                    new RenderTargetDefinition(0.5f, 1, null, Image.Format.RGBA32F,
                            Image.Format.RGBA32F, Image.Format.RGBA32F));
            resolvedGi = graph.createResource(name + "GI/Resolved",
                    new RenderTargetDefinition(1f, 1, null, Image.Format.RGBA32F,
                            Image.Format.RGBA32F, Image.Format.RGBA8));
            fallbackGi = vp.isProbeGiFullFallback() ? graph.createResource(name + "GI/Fallback",
                    new RenderTargetDefinition(1f, 1, null, Image.Format.RGBA32F, Image.Format.RGBA32F)) : null;
            graph.addPass(name + "GI/HalfEvaluate", context -> {
                if (ready[0]) {
                    context.get(surfaces);
                    probeGiPass.execute(frame, context.get(half), null);
                }
            }).read(surfaces).write(half);
            graph.addPass(name + "GI/Reconstruct", context -> {
                if (ready[0]) {
                    context.get(surfaces);
                    RenderTarget samples = context.get(half);
                    RenderTarget resolved = context.get(resolvedGi);
                    probeGiPass.execute(frame, resolved, samples);
                    if (fallbackGi == null) {
                        vp.notifyProbeGi(index, samples, resolved);
                    }
                }
            }).read(surfaces).read(half).write(resolvedGi);
            if (fallbackGi != null) {
                graph.addPass(name + "GI/FullFallback", context -> {
                    if (ready[0]) {
                        context.get(surfaces);
                        probeGiPass.fallback(frame, context.get(fallbackGi), context.get(resolvedGi));
                        vp.notifyProbeGi(index, context.get(half), context.get(resolvedGi));
                    }
                }).read(surfaces).read(half).read(resolvedGi).write(fallbackGi);
            }
        } else {
            resolvedGi = null;
            fallbackGi = null;
        }
        ResourceHandle<RenderTarget> halfSdfGi;
        if (batch.sdfGi != null && batch.sdfGi.useHalf(renderer.getLimits().get(Limits.FragmentTextureUnits),
                batch.probeGi != null)) {
            halfSdfGi = graph.createResource(name + "SDFGI/Half", new RenderTargetDefinition(
                    0.5f, 1, null, Image.Format.RGBA16F, Image.Format.RGBA16F));
            graph.addPass(name + "SDFGI/HalfEvaluate", context -> {
                if (ready[0]) {
                    context.get(surfaces);
                    probeGiPass.evaluateSdfGi(frame, context.get(halfSdfGi));
                }
            }).read(surfaces).write(halfSdfGi);
        } else {
            halfSdfGi = null;
        }
        boolean screenCompute = (batch.screenMode & 3) != 0 && batch.ssgi.useCompute();
        ResourceAccess screenWrite = screenCompute ? ResourceAccess.STORAGE_IMAGE : ResourceAccess.FRAMEBUFFER;
        ResourceHandle<RenderTarget> diffuseGi;
        if ((batch.screenMode & 1) != 0) {
            ResourceHandle<RenderTarget> raw = batch.ssgi.historyTarget(graph,
                    name + "SSGI/Incident", batchCount == 1, false);
            graph.addPass(name + "SSGI/Gather", context -> {
                if (ready[0]) {
                    context.get(surfaces);
                    lightingPass.gatherScreen(frame, context.get(raw), null, false, 0, screenCompute);
                    batch.ssgi.history(false).complete();
                }
            }).read(surfaces).write(raw, screenWrite);
            ResourceHandle<RenderTarget> filtered = raw;
            for (int i = 0; i < batch.ssgi.getDiffuseDenoisePasses(); ++i) {
                // Keep neighboring kernels overlapping near silhouettes.
                int stride = 1 << Math.min(i, 2);
                ResourceHandle<RenderTarget> input = filtered;
                ResourceHandle<RenderTarget> result = graph.createResource(name + "SSGI/Diffuse" + i,
                        batch.ssgi.screenDefinition());
                graph.addPass(name + "SSGI/Denoise" + i, context -> {
                    if (ready[0]) {
                        context.get(surfaces);
                        lightingPass.gatherScreen(frame, context.get(result),
                                context.get(input).getColorTexture(0), false, stride, screenCompute);
                    }
                }).read(surfaces).read(input, ResourceAccess.SAMPLED_TEXTURE).write(result, screenWrite);
                filtered = result;
            }
            diffuseGi = filtered;
        } else {
            diffuseGi = null;
        }
        ResourceHandle<RenderTarget> trace;
        if ((batch.screenMode & 2) != 0) {
            trace = batch.ssgi.historyTarget(graph, name + "SSGI/Reflections", batchCount == 1, true);
            graph.addPass(name + "SSGI/Trace", context -> {
                if (ready[0]) {
                    context.get(surfaces);
                    lightingPass.gatherScreen(frame, context.get(trace), null, true, 0, screenCompute);
                    batch.ssgi.history(true).complete();
                }
            }).read(surfaces).write(trace, screenWrite);
        } else {
            trace = null;
        }
        FrameGraph.PassBuilder lighting = graph.addPass(name + "Lighting", context -> {
            if (ready[0]) {
                context.get(surfaces);
                context.get(output);
                frame.resources.resolvedProbeGi = resolvedGi == null ? null : context.get(resolvedGi);
                frame.resources.fallbackProbeGi = fallbackGi == null ? null : context.get(fallbackGi);
                frame.resources.halfSdfGi = halfSdfGi == null ? null : context.get(halfSdfGi);
                frame.resources.screenTrace = trace == null ? null : context.get(trace).getColorTexture(0);
                frame.resources.screenDiffuse = diffuseGi == null ? null : context.get(diffuseGi).getColorTexture(0);
                lightingPass.execute(frame);
                deferredCount += batch.geometries.size();
                activePath = frame.untiled ? RenderPath.Deferred
                    : frame.gpu ? RenderPath.TiledDeferredGPU : RenderPath.TiledDeferredCPU;
            }
        }).read(surfaces).write(output);
        if (trace != null) {
            lighting.read(trace, ResourceAccess.SAMPLED_TEXTURE);
        }
        if (diffuseGi != null) {
            lighting.read(diffuseGi, ResourceAccess.SAMPLED_TEXTURE);
        }
        if (halfSdfGi != null) {
            lighting.read(halfSdfGi);
        }
        if (resolvedGi != null) {
            lighting.read(resolvedGi);
            if (fallbackGi != null) {
                lighting.read(fallbackGi);
            }
        }
        graph.addPass(name + "Restore", context -> {
            renderer.setFrameBuffer(vp.getOutputFrameBuffer());
            renderer.setBackgroundColor(vp.getBackgroundColor());
            rm.setCamera(vp.getCamera(), false,
                    vp.getRenderTargetWidth(), vp.getRenderTargetHeight());
            frame.resources.releaseTargets();
            frame.batch = null;
        }).sideEffect();
    }
    @Override
    public void cleanup() {
        graph = null;
        if (frame != null) {
            frame.resources.cleanup();
        }
        surfacePass.reset();
        cullingPass.reset();
        frame = null;
        rm = null;
        vp = null;
        renderer = null;
        batches.clear();
        forward.clear();
        batchCount = deferredCount = forwardCount = 0;
        activePath = RenderPath.Forward;
        fallbackReason = "";
    }
}
