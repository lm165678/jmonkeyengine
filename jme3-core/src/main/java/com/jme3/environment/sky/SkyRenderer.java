/* Copyright (c) 2026 jMonkeyEngine. All rights reserved. */
package com.jme3.environment.sky;

import com.jme3.asset.AssetManager;
import com.jme3.asset.AssetKey;
import com.jme3.light.LightList;
import com.jme3.material.Material;
import com.jme3.material.MaterialParams;
import com.jme3.material.RenderState;
import com.jme3.math.*;
import com.jme3.renderer.*;
import com.jme3.renderer.framegraph.*;
import com.jme3.scene.Geometry;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.shape.Quad;
import com.jme3.texture.*;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.util.*;
import java.util.logging.Logger;
import java.util.concurrent.*;

/**
 * Render-thread physical sky service, owned by one RenderManager. Global optical
 * textures are shared only inside that renderer; SkyView and aerial-perspective
 * atlases are viewport-owned. No work executes outside declared FrameGraph passes.
 * GL3 or GLSL 150 with half-float sampling/filtering/render targets is required. Unsupported
 * devices use the analytic sky and allocate no physical atmosphere resources.
 * Global tables are generated asynchronously. The analytic sky remains visible
 * while generation is pending; a compatible SkyLutAsset skips that generation.
 * <pre>{@code
 * // 第一步：在 SceneQueue 找到天空后准备当前视口。
 * SkyRenderer skies = new SkyRenderer(assetManager);
 * skies.prepare(renderManager, viewPort, skyControl);
 * // 第二步：在主图 Sky pass 前声明 LUT 更新及依赖。
 * FrameGraph.PassBuilder ready = skies.appendLutPasses(graph, viewPort);
 * if (ready != null) {
 *     skyPass.after(ready);
 * }
 * // 第三步：在场景 HDR/Depth 完成后合成空气透视，输出交给后处理。
 * hdr = skies.appendAerialPerspectivePass(graph, viewPort, hdr, depth);
 * // 第四步：移除视口时释放；关闭渲染器时关闭整个服务。
 * skies.release(viewPort);
 * skies.close();
 * }</pre>
 */
public final class SkyRenderer implements AutoCloseable {
    private static final Logger LOG = Logger.getLogger(SkyRenderer.class.getName());
    private final AssetManager assets;
    private final Map<ViewPort, State> viewports = new IdentityHashMap<>();
    private final Map<Long, Optical> optics = new HashMap<>();
    // Retain a bounded CPU payload for later reflection/GI captures after GPU
    // warm-up views have been released. Turning a sky off retains no GPU LUTs.
    private final Map<Long, SkyLutAsset> completedOptics = new LinkedHashMap<Long, SkyLutAsset>(4, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, SkyLutAsset> eldest) {
            return size() > 4;
        }
    };
    private Geometry quad;
    private boolean fallbackReported;
    private boolean outputFallbackReported;
    private ExecutorService generator;

    private static final class Target {
        final Texture2D texture;
        final FrameBuffer buffer;
        final Texture2D depth;

        Target(int width, int height) {
            this(width, height, Image.Format.RGBA16F, null);
        }

        Target(int width, int height, Image.Format colorFormat, Image.Format depthFormat) {
            texture = new Texture2D(width, height, colorFormat);
            texture.setMinFilter(Texture.MinFilter.BilinearNoMipMaps);
            texture.setMagFilter(Texture.MagFilter.Bilinear);
            texture.setWrap(Texture.WrapMode.EdgeClamp);
            buffer = new FrameBuffer(width, height, 1);
            buffer.addColorTexture(texture);
            depth = depthFormat == null ? null : new Texture2D(width, height, depthFormat);
            if (depth != null) {
                depth.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
                depth.setMagFilter(Texture.MagFilter.Nearest);
                buffer.setDepthTexture(depth);
            }
        }

        void dispose() {
            buffer.dispose();
            texture.getImage().dispose();
            if (depth != null) {
                depth.getImage().dispose();
            }
        }
    }

    private static final class Optical {
        final long signature;
        final AtmosphereSettings air;
        final Texture2D transmittance;
        final Texture2D multiple;
        int users;
        boolean ready;
        SkyLutAsset baked;
        Future<SkyLutAsset> pending;

        Optical(AtmosphereSettings settings) {
            air = settings.clone();
            signature = settings.getOpticalRevision();
            transmittance = new Texture2D(settings.getTransmittanceWidth(), settings.getTransmittanceHeight(), Image.Format.RGBA16F);
            multiple = new Texture2D(settings.getMultiScatteringSize(), settings.getMultiScatteringSize(), Image.Format.RGBA16F);
            for (Texture texture : new Texture[]{transmittance, multiple}) {
                texture.setMinFilter(Texture.MinFilter.BilinearNoMipMaps);
                texture.setMagFilter(Texture.MagFilter.Bilinear);
                texture.setWrap(Texture.WrapMode.EdgeClamp);
            }
        }

        void dispose() {
            if (pending != null) {
                pending.cancel(true);
            }
            transmittance.getImage().dispose();
            multiple.getImage().dispose();
        }
    }

    private static final class State {
        SkyControl control;
        Optical optical;
        Target sky;
        Target aerialRadiance;
        Target aerialTransmittance;
        Target sceneCopy;
        Material lut;
        Material composite;
        long skyRevision = Long.MIN_VALUE;
        long aerialRevision = Long.MIN_VALUE;
        long wantedSky;
        long wantedAerial;
        long wantedAttenuation;
        long attenuationRevision = Long.MIN_VALUE;
        long sourceRevision;
        boolean capture;
    }

    public SkyRenderer(AssetManager assets) {
        this.assets = Objects.requireNonNull(assets);
    }

    public static boolean isSupported(Renderer renderer) {
        EnumSet<Caps> caps = renderer.getCaps();
        // Vulkan advertises its supported shader profiles without OpenGL context flags.
        return (caps.contains(Caps.OpenGL30) || caps.contains(Caps.GLSL150))
                && caps.contains(Caps.HalfFloatTexture)
                && caps.contains(Caps.HalfFloatTextureFilter) && caps.contains(Caps.HalfFloatColorBufferRGBA);
    }

    /** Call once for this viewport after scene-queue collection; null releases its resources. */
    public boolean prepare(RenderManager manager, ViewPort viewport, SkyControl control) {
        if (control == null || !control.isEnabled()
                || control.getSettings().getMode() != SkySettings.Mode.PhysicalAtmosphere) {
            release(viewport);
            if (control != null) {
                control.applySettings();
            }
            return false;
        }
        control.applySettings();
        if (!isSupported(manager.getRenderer())) {
            release(viewport);
            if (!fallbackReported) {
                LOG.warning("Physical atmosphere requires GL3 or GLSL 150 and filtered FP16 color targets; using analytic sky.");
                fallbackReported = true;
            }
            return false;
        }
        AtmosphereSettings air = control.getEffectiveAtmosphere();
        boolean capture = viewport.isEnvironmentCapture();
        State state = viewports.get(viewport);
        if (state != null && (state.capture != capture
                || state.sky.texture.getImage().getWidth() != air.getSkyViewWidth()
                || state.sky.texture.getImage().getHeight() != air.getSkyViewHeight()
                || !capture && state.aerialRadiance.texture.getImage().getHeight() != air.getAerialPerspectiveSize()
                || state.optical.signature != air.getOpticalRevision())) {
            release(viewport);
            state = null;
        }
        if (state == null) {
            state = new State();
            state.capture = capture;
            state.optical = optics.get(air.getOpticalRevision());
            if (state.optical == null) {
                state.optical = new Optical(air);
                SkyLutAsset cached = completedOptics.get(state.optical.signature);
                if (cached != null && cached.matches(air)) {
                    state.optical.baked = cached;
                }
                String path = control.getSettings().getLutAssetPath();
                if (path != null && !path.isEmpty()) {
                    try {
                        Object payload = assets.loadAsset(new AssetKey<SkyLutAsset>(path));
                        if (payload instanceof SkyLutAsset && ((SkyLutAsset) payload).matches(air)) {
                            state.optical.baked = (SkyLutAsset) payload;
                        } else {
                            LOG.warning("Ignoring incompatible atmosphere LUT: " + path);
                        }
                    } catch (RuntimeException exception) {
                        LOG.warning("Cannot load atmosphere LUT " + path + "; generating optical tables: " + exception.getMessage());
                    }
                }
                if (state.optical.baked == null) {
                    if (generator == null) {
                        generator = Executors.newSingleThreadExecutor(task -> {
                            Thread thread = new Thread(task, "jME Atmosphere optical LUT");
                            thread.setDaemon(true);
                            return thread;
                        });
                    }
                    AtmosphereSettings snapshot = air.clone();
                    state.optical.pending = generator.submit(() -> SkyLutGenerator.generate(snapshot));
                    LOG.info("Generating atmosphere optical LUTs in background; analytic sky is used until they are ready.");
                }
                optics.put(state.optical.signature, state.optical);
            }
            state.optical.users++;
            state.sky = new Target(air.getSkyViewWidth(), air.getSkyViewHeight());
            state.sky.texture.setWrap(Texture.WrapAxis.S, Texture.WrapMode.Repeat);
            state.lut = new Material(assets, "Common/MatDefs/Sky/Lut.j3md");
            if (!capture) {
                int size = air.getAerialPerspectiveSize();
                state.aerialRadiance = new Target(size * size, size);
                state.aerialTransmittance = new Target(size * size, size);
                state.composite = new Material(assets, "Common/MatDefs/Sky/AerialPerspective.j3md");
            }
            viewports.put(viewport, state);
        }
        state.control = control;
        Vector3f world = viewport.getCamera().getLocation();
        state.sourceRevision = control.getSettings().getRevision();
        state.wantedSky = state.sourceRevision * 31 + world.hashCode();
        int viewHash = viewport.getCamera().getViewProjectionMatrix().hashCode();
        state.wantedAerial = state.wantedSky * 31 + viewHash;
        // Extinction along the camera ray is independent of solar direction and color.
        long attenuation = state.optical.signature * 31 + world.hashCode();
        attenuation = attenuation * 31 + viewHash;
        attenuation = attenuation * 31 + Float.floatToIntBits(air.getWorldUnitsPerKilometer());
        attenuation = attenuation * 31 + Float.floatToIntBits(air.getAerialPerspectiveDistance());
        state.wantedAttenuation = attenuation * 31 + air.getScatteringSamples();
        if (available(state.optical)) {
            bind(state, viewport);
        } else {
            control.getSkyMaterial().setBoolean("Physical", false);
        }
        return true;
    }

    private boolean available(Optical optical) {
        return optical.ready || optical.baked != null || optical.pending != null && optical.pending.isDone();
    }

    private void bindOptical(Material material, State state) {
        AtmosphereSettings air = state.control.getEffectiveAtmosphere();
        SkyControl.bindAtmosphere(material, air);
        material.setVector3("SunDirection", state.control.getSettings().getRotation().inverse()
                .mult(air.getSunDirection()).normalizeLocal());
        material.setTexture("Transmittance", state.optical.transmittance);
        material.setTexture("MultiScattering", state.optical.multiple);
        material.setVector2("TransmittanceSize", new Vector2f(air.getTransmittanceWidth(), air.getTransmittanceHeight()));
        material.setFloat("MultiScatteringSize", air.getMultiScatteringSize());
    }

    private void bind(State state, ViewPort viewport) {
        AtmosphereSettings air = state.control.getEffectiveAtmosphere();
        Vector3f world = viewport.getCamera().getLocation();
        Vector3f planet = world.divide(air.getWorldUnitsPerKilometer()).addLocal(0, air.getPlanetRadius(), 0);
        // Keep the observer above solid ground without changing its scene transform.
        if (planet.length() < air.getPlanetRadius() + 0.001f) {
            planet.normalizeLocal().multLocal(air.getPlanetRadius() + 0.001f);
        }
        Material sky = state.control.getSkyMaterial();
        bindOptical(sky, state);
        sky.setBoolean("Physical", true);
        sky.setTexture("SkyView", state.sky.texture);
        sky.setVector3("PlanetCamera", planet);
        bindOptical(state.lut, state);
        state.lut.setVector3("PlanetCamera", planet);
        Material[] materials = state.capture ? new Material[]{state.lut} : new Material[]{state.lut, state.composite};
        for (Material material : materials) {
            material.setMatrix4("InverseViewProjection", viewport.getCamera().getViewProjectionMatrix().invert());
            material.setVector3("WorldCamera", world);
            material.setFloat("UnitsPerKilometer", air.getWorldUnitsPerKilometer());
            material.setFloat("AerialDistance", air.getAerialPerspectiveDistance());
            material.setFloat("AtlasSize", air.getAerialPerspectiveSize());
        }
        if (!state.capture) {
            state.composite.setFloat("Intensity", state.control.getSettings().getIntensity());
            Camera camera = viewport.getCamera();
            float width = viewport.getRenderTargetWidth();
            float height = viewport.getRenderTargetHeight();
            int x = (int) (camera.getViewPortLeft() * width);
            int y = (int) (camera.getViewPortBottom() * height);
            int right = (int) (camera.getViewPortRight() * width);
            int top = (int) (camera.getViewPortTop() * height);
            state.composite.setVector4("SceneViewport", new Vector4f(x / width, y / height,
                    (right - x) / width, (top - y) / height));
            state.composite.setTexture("AerialRadiance", state.aerialRadiance.texture);
            state.composite.setTexture("AerialTransmittance", state.aerialTransmittance.texture);
        }
    }

    private static void upload(Texture2D texture, float[] values) {
        ByteBuffer data = BufferUtils.createByteBuffer(values.length * 2);
        for (float value : values) {
            data.putShort(FastMath.convertFloatToHalf(value));
        }
        data.flip();
        texture.getImage().setData(data);
        texture.getImage().setColorSpace(ColorSpace.Linear);
    }

    /** Returns the last update pass or null for unchanged/analytic skies. */
    public FrameGraph.PassBuilder appendLutPasses(FrameGraph graph, ViewPort viewport) {
        State state = viewports.get(viewport);
        if (state == null || !available(state.optical)) {
            return null;
        }
        Optical optical = state.optical;
        ResourceHandle<Texture2D> transmittance = graph.importResource("Sky.Transmittance", Texture2D.class, optical.transmittance, () -> optical.transmittance);
        ResourceHandle<Texture2D> multiple = graph.importResource("Sky.MultiScattering", Texture2D.class, optical.multiple, () -> optical.multiple);
        FrameGraph.PassBuilder last = null;
        if (!optical.ready) {
            last = graph.addPass("Sky.Transmittance", context -> {
                if (optical.baked == null) {
                    try {
                        optical.baked = optical.pending.get();
                    } catch (InterruptedException exception) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException("Atmosphere LUT interrupted", exception);
                    } catch (ExecutionException exception) {
                        throw new IllegalStateException("Atmosphere LUT generation failed", exception.getCause());
                    }
                }
                upload(optical.transmittance, optical.baked.getTransmittance());
            }).write(transmittance);
            last = graph.addPass("Sky.MultiScattering", context -> {
                upload(optical.multiple, optical.baked.getMultiScattering());
                optical.ready = true;
            }).read(transmittance).write(multiple).after(last);
        }
        if (state.skyRevision != state.wantedSky) {
            ResourceHandle<Texture2D> sky = graph.importResource("Sky.SkyView", Texture2D.class, state.sky.texture, () -> state.sky.texture);
            FrameGraph.PassBuilder update = graph.addPass("Sky.SkyView", context -> {
                bind(state, viewport);
                state.lut.setInt("LutMode", 0);
                draw(context.getRenderManager(), context.getViewPort(), state.lut, state.sky.buffer);
                state.skyRevision = state.wantedSky;
            }).read(transmittance).read(multiple).write(sky);
            if (last != null) {
                update.after(last);
            }
            last = update;
        }
        if (!state.capture && state.aerialRevision != state.wantedAerial) {
            ResourceHandle<Texture2D> radiance = graph.importResource("Sky.AerialRadiance", Texture2D.class, state.aerialRadiance.texture, () -> state.aerialRadiance.texture);
            ResourceHandle<Texture2D> attenuation = graph.importResource("Sky.AerialTransmittance", Texture2D.class, state.aerialTransmittance.texture, () -> state.aerialTransmittance.texture);
            boolean updateAttenuation = state.attenuationRevision != state.wantedAttenuation;
            FrameGraph.PassBuilder update = graph.addPass("Sky.AerialPerspectiveVolume", context -> {
                bind(state, viewport);
                state.lut.setInt("LutMode", 1);
                draw(context.getRenderManager(), context.getViewPort(), state.lut, state.aerialRadiance.buffer);
                if (updateAttenuation) {
                    state.lut.setInt("LutMode", 2);
                    draw(context.getRenderManager(), context.getViewPort(), state.lut, state.aerialTransmittance.buffer);
                    state.attenuationRevision = state.wantedAttenuation;
                }
                state.aerialRevision = state.wantedAerial;
            }).read(transmittance).read(multiple).write(radiance);
            if (updateAttenuation) {
                update.write(attenuation);
            }
            if (last != null) {
                update.after(last);
            }
            last = update;
        }
        return last;
    }

    /** Scene depth must be a single-sample standard OpenGL depth texture. */
    public ResourceHandle<RenderTarget> appendAerialPerspectivePass(FrameGraph graph, ViewPort viewport,
            ResourceHandle<RenderTarget> hdr, ResourceHandle<Texture2D> depth) {
        State state = viewports.get(viewport);
        if (state == null || state.capture || !available(state.optical) || depth == null) {
            return hdr;
        }
        ResourceHandle<Texture2D> radiance = graph.importResource("Sky.AerialRadiance.Sample", Texture2D.class, state.aerialRadiance.texture, () -> state.aerialRadiance.texture);
        ResourceHandle<Texture2D> attenuation = graph.importResource("Sky.AerialTransmittance.Sample", Texture2D.class, state.aerialTransmittance.texture, () -> state.aerialTransmittance.texture);
        ResourceHandle<RenderTarget> result = graph.createResource("Sky.AfterAerialPerspective",
                new RenderTargetDefinition(1f, 1, null, Image.Format.RGBA16F));
        graph.addPass("Sky.ApplyAerialPerspective", context -> {
            state.composite.setTexture("SceneColor", context.get(hdr).getColorTexture(0));
            state.composite.setTexture(MaterialParams.SCENE_DEPTH, context.get(depth));
            draw(context.getRenderManager(), viewport, state.composite, context.get(result).getFrameBuffer());
        }).read(hdr).read(depth).read(radiance).read(attenuation).write(result);
        return result;
    }

    /**
     * Integrates existing Forward/deferred output before post-processing. Color and
     * depth are resolved together into a sampled target with the source depth format;
     * fullscreen composition preserves the original depth attachment. A null/default
     * framebuffer or an output without depth leaves AP disabled and reports why once.
     * Declare this helper inside a planning expansion ordered after scene drawing;
     * that boundary orders both the resolve and the composition before post effects.
     * <pre>{@code
     * // 第一步：在同一个主图中，先完成场景绘制。
     * FrameGraph.PassBuilder sceneReady = graph.addPass("Scene", context -> drawScene()).sideEffect();
     * // 第二步：规划边界约束复制与合成的完整顺序。
     * FrameGraph.PassBuilder atmosphere = graph.addExpansionPass("Atmosphere", frame -> {
     *     skies.appendAerialPerspectivePass(frame, viewPort);
     * }).after(sceneReady);
     * // 第三步：原 HDR 后处理读取完成空气透视的场景输出。
     * postProcessing.after(atmosphere);
     * }</pre>
     *
     * @return composition pass, or null when pending, unsupported or not physical
     */
    public FrameGraph.PassBuilder appendAerialPerspectivePass(FrameGraph graph, ViewPort viewport) {
        State state = viewports.get(viewport);
        if (state == null || state.capture || !available(state.optical)) {
            return null;
        }
        FrameBuffer output = viewport.getOutputFrameBuffer();
        if (output == null || output.getDepthTarget() == null || output.getColorTarget() == null) {
            if (!outputFallbackReported) {
                LOG.warning("Atmosphere aerial perspective needs a viewport color/depth framebuffer; sky rendering remains active.");
                outputFallbackReported = true;
            }
            return null;
        }
        Image.Format depthFormat = output.getDepthTarget().getFormat();
        Image.Format colorFormat = output.getColorTarget().getFormat();
        if (state.sceneCopy == null || state.sceneCopy.buffer.getWidth() != output.getWidth()
                || state.sceneCopy.buffer.getHeight() != output.getHeight()
                || state.sceneCopy.texture.getImage().getFormat() != colorFormat
                || state.sceneCopy.depth.getImage().getFormat() != depthFormat) {
            if (state.sceneCopy != null) {
                state.sceneCopy.dispose();
            }
            state.sceneCopy = new Target(output.getWidth(), output.getHeight(), colorFormat, depthFormat);
        }
        Target sceneCopy = state.sceneCopy;
        ResourceHandle<FrameBuffer> scene = graph.importResource("Sky.SceneOutput", FrameBuffer.class, () -> output);
        ResourceHandle<RenderTarget> copy = graph.importResource("Sky.SceneColorDepth", RenderTarget.class,
                sceneCopy.buffer, () -> RenderTarget.borrowed(sceneCopy.buffer, sceneCopy.texture, sceneCopy.depth));
        FrameGraph.PassBuilder resolve = graph.addPass("Sky.ResolveSceneColorDepth", context -> {
            Renderer renderer = context.getRenderManager().getRenderer();
            try {
                renderer.clearClipRect();
                renderer.copyFrameBuffer(context.get(scene), context.get(copy).getFrameBuffer(), true, true);
            } finally {
                restoreViewportRect(renderer, viewport);
            }
        }).read(scene).write(copy);
        ResourceHandle<Texture2D> radiance = graph.importResource("Sky.AerialRadiance.Compose", Texture2D.class,
                state.aerialRadiance.texture, () -> state.aerialRadiance.texture);
        ResourceHandle<Texture2D> attenuation = graph.importResource("Sky.AerialTransmittance.Compose", Texture2D.class,
                state.aerialTransmittance.texture, () -> state.aerialTransmittance.texture);
        ResourceHandle<FrameBuffer> composed = graph.nextVersion("Sky.AfterAtmosphere", scene);
        return graph.addPass("Sky.ApplyAerialPerspective", context -> {
            RenderTarget source = context.get(copy);
            state.composite.setTexture("SceneColor", source.getColorTexture(0));
            state.composite.setTexture(MaterialParams.SCENE_DEPTH, source.getDepthTexture());
            draw(context.getRenderManager(), viewport, state.composite, context.get(composed), true);
        }).read(copy).read(radiance).read(attenuation).write(composed).after(resolve);
    }

    private void draw(RenderManager manager, ViewPort viewport, Material material, FrameBuffer target) {
        draw(manager, viewport, material, target, false);
    }

    private void draw(RenderManager manager, ViewPort viewport, Material material, FrameBuffer target, boolean viewportOnly) {
        Renderer renderer = manager.getRenderer();
        FrameBuffer previous = renderer.getCurrentFrameBuffer();
        RenderState forcedState = manager.getForcedRenderState();
        try {
            manager.setForcedRenderState(null);
            renderer.setFrameBuffer(target);
            if (viewportOnly) {
                Camera camera = viewport.getCamera();
                int x = (int) (camera.getViewPortLeft() * target.getWidth());
                int y = (int) (camera.getViewPortBottom() * target.getHeight());
                renderer.setViewPort(x, y, (int) (camera.getViewPortRight() * target.getWidth()) - x,
                        (int) (camera.getViewPortTop() * target.getHeight()) - y);
                renderer.setClipRect(x, y, (int) (camera.getViewPortRight() * target.getWidth()) - x,
                        (int) (camera.getViewPortTop() * target.getHeight()) - y);
            } else {
                renderer.setViewPort(0, 0, target.getWidth(), target.getHeight());
                renderer.setClipRect(0, 0, target.getWidth(), target.getHeight());
            }
            if (quad == null) {
                quad = new Geometry("AtmosphereFullscreen", new Quad(1, 1));
            }
            quad.setMaterial(material);
            material.render(quad, new LightList(null), manager);
        } finally {
            manager.setForcedRenderState(forcedState);
            renderer.setFrameBuffer(previous);
            restoreViewportRect(renderer, viewport);
        }
    }

    private static void restoreViewportRect(Renderer renderer, ViewPort viewport) {
        Camera camera = viewport.getCamera();
        int width = viewport.getRenderTargetWidth();
        int height = viewport.getRenderTargetHeight();
        int x = (int) (camera.getViewPortLeft() * width);
        int y = (int) (camera.getViewPortBottom() * height);
        int w = (int) (camera.getViewPortRight() * width) - x;
        int h = (int) (camera.getViewPortTop() * height) - y;
        renderer.setViewPort(x, y, w, h);
        renderer.setClipRect(x, y, w, h);
    }

    public boolean isPhysical(ViewPort viewport) {
        return viewports.containsKey(viewport);
    }

    /** True only after the current physical sky and optical textures have executed. */
    public boolean isReady(ViewPort viewport) {
        State state = viewports.get(viewport);
        return state != null && state.control.isEnabled()
                && state.control.getSettings().getMode() == SkySettings.Mode.PhysicalAtmosphere
                && state.control.getSettings().getRevision() == state.sourceRevision
                && state.optical.ready && state.skyRevision == state.wantedSky;
    }

    public void release(ViewPort viewport) {
        State state = viewports.remove(viewport);
        if (state == null) {
            return;
        }
        disposeState(state);
        boolean physical = state.control != null && state.control.isEnabled()
                && state.control.getSettings().getMode() == SkySettings.Mode.PhysicalAtmosphere;
        if (!physical) {
            Iterator<Map.Entry<ViewPort, State>> entries = viewports.entrySet().iterator();
            while (entries.hasNext()) {
                State remaining = entries.next().getValue();
                if (remaining.control == state.control) {
                    entries.remove();
                    disposeState(remaining);
                }
            }
        }
        if (viewports.isEmpty()) {
            disposeQuad();
        }
        Material material = state.control == null ? null : state.control.getSkyMaterial();
        if (physical) {
            for (Map.Entry<ViewPort, State> entry : viewports.entrySet()) {
                State remaining = entry.getValue();
                if (remaining.control == state.control) {
                    if (isReady(entry.getKey()) && remaining.sourceRevision == state.control.getSettings().getRevision()) {
                        bind(remaining, entry.getKey());
                    } else if (material != null) {
                        material.setBoolean("Physical", false);
                    }
                    return;
                }
            }
        }
        if (material != null) {
            material.setBoolean("Physical", false);
            material.clearParam("SkyView");
            material.clearParam("Transmittance");
            material.clearParam("MultiScattering");
        }
    }

    private void disposeState(State state) {
        state.sky.dispose();
        if (!state.capture) {
            state.aerialRadiance.dispose();
            state.aerialTransmittance.dispose();
            if (state.sceneCopy != null) {
                state.sceneCopy.dispose();
            }
        }
        if (--state.optical.users == 0) {
            optics.remove(state.optical.signature);
            if (state.optical.baked != null) {
                completedOptics.put(state.optical.signature, state.optical.baked);
            }
            state.optical.dispose();
        }
    }

    private void disposeQuad() {
        if (quad != null) {
            quad.setMaterial(null);
            for (VertexBuffer buffer : quad.getMesh().getBufferList()) {
                buffer.dispose();
            }
            quad = null;
        }
    }

    @Override
    public void close() {
        for (ViewPort viewport : new ArrayList<>(viewports.keySet())) {
            release(viewport);
        }
        completedOptics.clear();
        disposeQuad();
        if (generator != null) {
            generator.shutdownNow();
            generator = null;
        }
    }
}
