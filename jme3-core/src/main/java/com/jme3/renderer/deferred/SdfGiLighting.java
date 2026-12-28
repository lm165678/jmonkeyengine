/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.deferred;

import com.jme3.environment.EnvironmentLighting;
import com.jme3.light.EnvironmentLight;
import com.jme3.light.Light;
import com.jme3.light.LightList;
import com.jme3.light.LightProbe;
import com.jme3.material.MatParamOverride;
import com.jme3.material.ShadingModel;
import com.jme3.math.Matrix4f;
import com.jme3.math.Vector3f;
import com.jme3.math.Vector4f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.Limits;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.Renderer;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mobility;
import com.jme3.shader.Shader;
import com.jme3.shader.VarType;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.texture.Texture3D;
import java.util.Objects;
import static com.jme3.renderer.deferred.DeferredRenderContext.uniform;

/**
 * Render-thread publication of a rolling diffuse probe field for Lighting,
 * PBRLighting and custom receivers in Forward and deferred views.
 * The default technique maps Boolean ForwardSdfGi to FORWARD_SDF_GI.
 * The GBuffer technique maps Boolean DeferredSdfGi to DEFERRED_SDF_GI
 * and supplies a matching lighting decoder for the receiver flags.
 * The producer owns the textures and must finish updating them before rendering
 * the viewport. The renderer copies the origins, borrows the textures and never
 * disposes them. Deferred vertex lighting, resident lightmaps and dynamic receivers with
 * baked probe data keep their existing lighting. A batch with multiple skies
 * retains the material path for skies other than the first receiving sky.
 *
 * <p>Each cascade contains 16 x 16 x 16 probes. For each world grid coordinate
 * modulo 16, the tile index is x + 16*y + 256*z. Stack 64 by 64 tiles per
 * cascade vertically. Both linear-filtered atlases contain 6 by 6 octahedral
 * texels plus a mirrored one-texel border. The 64-wide metadata atlas uses
 * one texel per tile. A 128-wide atlas additionally stores the mean unit
 * direction of escaping rays (XYZ, weighted by solid angle, zero if none)
 * and the fraction of visible solid angle (W) at X + 64. This optional
 * strip steers separate diffuse sky and attenuates reflections away from
 * openings. With unified sky SH, covered diffuse includes the probe share
 * of sky radiance. Matching adds only its complement at the receiver.
 * The visibility channel still guides distant reflections.
 * A 64-wide producer retains normal-based lookup and scalar visibility.
 * Use linear color space and no mipmaps. The producer must invalidate recycled
 * slots before moving the window. The moments atlas can store the variance
 * before quantization in blue (zero when absent). Interpolate it directly to
 * avoid inflating variance across silhouettes. RG-only producers use moments.
 * Metadata W is zero for invalid slots. A positive stamp up to 1024 denotes
 * a valid tile, including the original value one. Larger stamps mark valid
 * irradiance with voxel visibility only. These tiles are ignored by moment
 * receivers until their directional distances have been refreshed.
 *
 * <p>Debug modes 1 through 4 display indirect response, cascade, visibility
 * and coverage. Modes 5 through 7 draw depth-tested probe spheres over the
 * scene. Mode 5 colors valid positions by cascade, relocated positions orange,
 * their original centers white and invalid slots red. Mode 6 displays stored
 * E/pi by direction. Mode 7 maps mean distance to red, standard deviation to
 * green and second moment to blue, normalized to the six-cell trace range.
 * The overlay hides coarse probes inside finer grids. It is a diagnostic
 * traversal and must be disabled when profiling the normal rendering path.
 * Forward fragments sample at their own world position, even on transparent
 * surfaces. They use full resolution and debug views 1-4. SDFGIAppState
 * draws the depth-tested sphere overlays in Forward after scene rendering.
 *
 * <pre>{@code
 * // 第一步：在渲染线程准备一个级联的三张纹理，填入探针后发布。
 * Texture2D irradiance = new Texture2D(512, 512, Image.Format.RGBA16F);
 * Texture2D moments = new Texture2D(512, 512, Image.Format.RGBA16F);
 * Texture2D metadata = new Texture2D(64, 64, Image.Format.RGBA16F);
 * // 第二步：设置覆盖区最小格点、间距、强度、法线偏移和调试模式。
 * Vector3f[] origins = {new Vector3f(-8, -8, -8)};
 * SdfGiLighting lighting = new SdfGiLighting(irradiance, moments, metadata,
 *         origins, 1f, 1f, 0.1f, 0, true);
 * SdfGiLighting previous = viewPort.getSdfGiLighting();
 * viewPort.setSdfGiLighting(lighting);
 * // 第三步：调试时用模式 6 查看探针球面的方向光照。
 * viewPort.setSdfGiLighting(new SdfGiLighting(irradiance, moments, metadata,
 *         origins, 1f, 1f, 0.1f, 6));
 * // 第四步：切换到 Forward，共用同一组探针。半透明材质使用自己的表面位置。
 * RenderPath original = viewPort.getRenderPath();
 * viewPort.setRenderPath(RenderPath.Forward);
 * // 在后续帧恢复原路径。关闭前恢复旧绑定并由纹理所有者释放资源。
 * viewPort.setRenderPath(original);
 * viewPort.setSdfGiLighting(previous);
 * }</pre>
 */
public final class SdfGiLighting {
    private static final int MAX_CASCADES = 8;
    private final Texture2D irradiance;
    private final Texture2D moments;
    private final Texture2D metadata;
    private final int cascadeCount;
    private final Vector3f[] origins;
    private final Vector4f[] relativeGrids = new Vector4f[MAX_CASCADES];
    private final Vector3f[] wraps = new Vector3f[MAX_CASCADES];
    private final Vector3f cascadeCenter = new Vector3f();
    private final Vector3f cascadeOffset = new Vector3f();
    private float traceRadius;
    private boolean useCenter;
    private final Matrix4f relativeView = new Matrix4f();
    private final Matrix4f inverse = new Matrix4f();
    private final float intensity;
    private boolean unifiedSkySH;
    private boolean matchSkyIntensity;
    private final float normalBias;
    private final Vector3f probeLayout = new Vector3f(1f, 1f, 1f);
    private final int debugMode;
    private final boolean halfResolution;
    private boolean fastReconstruction;
    private Texture3D visibility;
    private Texture[] distance;
    private Vector4f[] distanceGrids;
    private final Vector4f[] shadowGrids = {new Vector4f(), new Vector4f(), new Vector4f()};
    private final Vector3f[] shadowWraps = {new Vector3f(), new Vector3f(), new Vector3f()};

    int cascadeCount() {
        return cascadeCount;
    }

    /**
     * Configures vertical spacing and visibility weighting before publishing
     * this binding on the render thread. Defaults are cubic and occluded.
     * <pre>{@code
     * // 第一步：发布到视口前调整探针垂直间距并使用遮挡
     * lighting.setProbeLayout(0.75f, true);
     * viewPort.setSdfGiLighting(lighting);
     * // 第二步：移除绑定，恢复常规光照
     * viewPort.setSdfGiLighting(null);
     * }</pre>
     * @param yScale vertical to horizontal spacing ratio
     * @param occlusion whether to weight probes by visibility
     */
    public void setProbeLayout(float yScale, boolean occlusion) {
        if (!(yScale > 0f) || !Float.isFinite(yScale)) {
            throw new IllegalArgumentException("Invalid probe scale");
        }
        probeLayout.set(yScale, 1f / yScale, occlusion ? 1f : 0f);
        for (int i = 0; i < cascadeCount; i++) {
            wraps[i].y = Math.round(origins[i].y * relativeGrids[i].w / yScale) & 15;
        }
    }

    /**
     * Optional render-thread bindings borrowed until unpublication. Each null disables
     * that feature. Call before ViewPort.setSdfGiLighting. The producer owns the
     * circular distance textures (64 or 128 per axis) and updates their world
     * minima and spacing in place.
     * The visibility volume packs eight filtered corner channels in two
     * RGBA8 slabs. In the third slab, R holds the six-bit cell mask. GBA
     * encode signed X/Y/Z face coverage as 160 + 95 * (positive - negative)
     * in byte units. Repeat all three slabs into the wrap gutters. Legacy
     * replicated masks (0..63) omit the extra contact test for sky light.
     * Only the distance sphere view requires a switch to the moments atlas.
     * <pre>{@code
     * // 第一步：发布前指定可见性纹理和三级阴影场，关闭时传 null。
     * binding.setSpatialFields(visibility, fields, grids);
     * // 第二步：视口停用后解除发布，再由生产者释放纹理。
     * viewPort.setSdfGiLighting(binding);
     * viewPort.setSdfGiLighting(null);
     * }</pre>
     */
    public void setSpatialFields(Texture3D visibility, Texture[] fields, Vector4f[] grids) {
        if (fields != null && (grids == null || fields.length != 3 || grids.length != 3)) {
            throw new IllegalArgumentException("Expected three distance textures and their grids");
        }
        this.visibility = debugMode == 7 ? null : visibility;
        this.distance = fields;
        this.distanceGrids = grids;
    }

    /**
     * Copies the continuous world point used to scroll the probe grid. Update
     * it on the render thread before drawing, even between whole-cell scrolls.
     * A null center restores camera tracking, the default for manual bindings.
     * <pre>{@code
     * // 第一步：用生成探针网格时的连续中心计算级联过渡。
     * binding.setCascadeCenter(probeCenter);
     * // 第二步：恢复以相机为中心的级联过渡。
     * binding.setCascadeCenter(null);
     * }</pre>
     * @param center tracking point in world units, or null to follow the eye
     */
    public void setCascadeCenter(Vector3f center) {
        setCascadeCenter(center, 0f);
    }

    /**
     * Limits probe confidence to the common support of successive distance
     * fields. Update on the render thread with the continuous tracking point.
     * A zero radius leaves coverage to the probe grids alone.
     * <pre>{@code
     * // 第一步：在发布前传入连续中心和距离场滚动前后都有效的半径。
     * binding.setCascadeCenter(probeCenter, 59f * outerCellSize);
     * // 第二步：切回没有滚动边界的场景时恢复默认覆盖。
     * binding.setCascadeCenter(probeCenter);
     * }</pre>
     * @param center tracking point in world units, or null to follow the eye
     * @param radius half extent of the supported cube in world units, or zero
     */
    public void setCascadeCenter(Vector3f center, float radius) {
        if (!(radius >= 0f) || !Float.isFinite(radius)) {
            throw new IllegalArgumentException("Invalid trace radius");
        }
        traceRadius = radius;
        useCenter = center != null;
        if (useCenter) {
            cascadeCenter.set(center);
        }
    }

    /**
     * Declare that the producer already integrated sky in the diffuse atlas.
     * Default false. Set before publishing a new binding on the render thread.
     * <pre>{@code
     * // 第一步：使用与探针生产端相同的积分模式，独立天光模式传 false。
     * lighting.setUnifiedSkySH(integrated);
     * // 第二步：发布新图集，切换模式时重新生成探针并更换绑定。
     * viewPort.setSdfGiLighting(lighting);
     * }</pre>
     * @param integrated whether diffuse RGB includes sky radiance
     */
    public void setUnifiedSkySH(boolean integrated) {
        setUnifiedSkySH(integrated, false);
    }

    /**
     * Declare how the producer split diffuse sky between probes and receivers.
     * Set on the render thread before publishing. The default is separate sky.
     * <pre>{@code
     * // 第一步：与更新探针时的模式一致。关闭匹配时传 false。
     * lighting.setUnifiedSkySH(integrated, matchSkyIntensity);
     * // 第二步：切换时使用重新生成的图集并发布新绑定。
     * viewPort.setSdfGiLighting(lighting);
     * }</pre>
     * @param integrated whether RGB includes sky radiance
     * @param match whether the receiver supplies the complementary sky share
     *              defined in SdfGiSky.glsllib, ignored for separate sky
     */
    public void setUnifiedSkySH(boolean integrated, boolean match) {
        unifiedSkySH = integrated;
        matchSkyIntensity = integrated && match;
    }

    /** Internal shader variant mask. Zero keeps the default three-sampler receiver. */
    public int features() {
        return (visibility == null ? 0 : 1) | (distance == null ? 0 : 2)
                | (unifiedSkySH ? 4 : 0) | (matchSkyIntensity ? 8 : 0);
    }

    int units() {
        return distance == null ? 3 : 6;
    }

    /**
     * Creates a binding without uploading data or changing texture filters.
     *
     * @param irradiance RGB stores cosine-convolved radiance (E/pi) excluding
     * direct sky by default (see setUnifiedSkySH), alpha stores the visible fraction of diffuse sky
     * @param moments RG stores mean distance and mean squared distance in grid units
     * @param metadata XYZ stores relocation in grid units, W is a validity stamp as described above
     * @param origins minimum world grid points of one to eight cascades, finest first
     * @param baseSpacing first grid spacing in world units, doubled at each level
     * @param intensity gain for bounced light and diffuse sky within coverage,
     *                  zero restores the original material path
     * @param normalBias receiver offset in grid units, non-negative
     * @param debugMode 0 normal, 1-4 receiver views, 5-7 probe views
     */
    public SdfGiLighting(Texture2D irradiance, Texture2D moments, Texture2D metadata,
            Vector3f[] origins, float baseSpacing, float intensity, float normalBias, int debugMode) {
        this(irradiance, moments, metadata, origins, baseSpacing, intensity, normalBias, debugMode, false);
    }

    /**
     * Optionally computes incoming diffuse light at half width and height.
     * Lighting reconstructs it before applying full-resolution material response.
     * Depth or normal discontinuities with no compatible sample use a full probe
     * query. Debug views and devices without two spare samplers always use full
     * resolution. Neither path changes probe update frequency.
     *
     * @param irradiance diffuse atlas with visible sky fraction in alpha
     * @param moments distance moments atlas
     * @param metadata relocation and validity atlas
     * @param origins minimum grid points, finest cascade first
     * @param baseSpacing first grid spacing in world units
     * @param intensity gain for bounced light and diffuse sky within coverage,
     *                  zero disables sampling
     * @param normalBias receiver offset in grid units
     * @param debugMode 0 normal, 1-4 receiver views, 5-7 probe views
     * @param halfResolution request half-resolution evaluation (default false)
     */
    public SdfGiLighting(Texture2D irradiance, Texture2D moments, Texture2D metadata,
            Vector3f[] origins, float baseSpacing, float intensity, float normalBias, int debugMode,
            boolean halfResolution) {
        cascadeCount = origins.length;
        if (cascadeCount < 1 || cascadeCount > MAX_CASCADES || !(baseSpacing > 0f)
                || !Float.isFinite(1f / baseSpacing)
                || !Float.isFinite(Math.scalb(baseSpacing, cascadeCount - 1))
                || !Float.isFinite(intensity) || intensity < 0f
                || !Float.isFinite(normalBias) || normalBias < 0f || debugMode < 0 || debugMode > 7) {
            throw new IllegalArgumentException("Invalid SDFGI grid or lighting settings");
        }
        this.irradiance = atlas(irradiance, 512);
        this.moments = atlas(moments, 512);
        this.metadata = atlas(metadata, 64, 128);
        this.intensity = intensity;
        this.normalBias = normalBias;
        this.debugMode = debugMode;
        this.halfResolution = halfResolution;
        this.origins = new Vector3f[cascadeCount];
        for (int i = 0; i < MAX_CASCADES; i++) {
            relativeGrids[i] = new Vector4f();
            wraps[i] = new Vector3f();
            if (i < cascadeCount) {
                Vector3f origin = origins[i];
                if (!Vector3f.isValidVector(origin)) {
                    throw new IllegalArgumentException("Invalid SDFGI origin");
                }
                this.origins[i] = origin.clone();
                double spacing = Math.scalb((double) baseSpacing, i);
                relativeGrids[i].w = (float) (1.0 / spacing);
                wraps[i].set(Math.round(origin.x / spacing) & 15, Math.round(origin.y / spacing) & 15,
                        Math.round(origin.z / spacing) & 15);
            }
        }
    }

    private Texture2D atlas(Texture2D texture, int width) {
        return atlas(texture, width, width);
    }

    private Texture2D atlas(Texture2D texture, int side, int extendedWidth) {
        var image = Objects.requireNonNull(texture).getImage();
        if (image == null || (image.getWidth() != side && image.getWidth() != extendedWidth)
                || image.getHeight() != side * cascadeCount) {
            String width = side == extendedWidth ? Integer.toString(side) : side + " or " + extendedWidth;
            throw new IllegalArgumentException("Expected SDFGI atlas " + width + " x " + (side * cascadeCount));
        }
        return texture;
    }

    /** @return the selected debug mode, zero for normal shading */
    public int getDebugMode() {
        return debugMode;
    }

    /** @return whether the producer requests half-resolution incident lighting */
    public boolean isHalfResolution() {
        return halfResolution;
    }

    /** @return whether fast deferred reconstruction was requested */
    public boolean isFastReconstruction() {
        return fastReconstruction;
    }

    /**
     * Configure a new binding before publishing it on the render thread.
     * Applications normally set sdfgi.fastReconstruction on the producer.
     * Both modes respect the constructor's resolution choice. Debug views
     * retain the standard receiver. False (default) restores regular sampling.
     * <pre>{@code
     * // 第一步：在新绑定发布前设置重建方式。
     * SdfGiLighting previous = view.getSdfGiLighting();
     * lighting.setFastReconstruction(true);
     * view.setSdfGiLighting(lighting);
     * // 第二步：恢复先前保存的绑定，避免复用已发布的对象。
     * view.setSdfGiLighting(previous);
     * }</pre>
     * @param enabled request fast reconstruction at the selected resolution
     */
    public void setFastReconstruction(boolean enabled) {
        fastReconstruction = enabled;
    }

    boolean enabled(int units, boolean mixedProbeGi) {
        // 9 base + 3 managed shadows + 1 velocity + 3 SDFGI + up to 7 baked GI.
        return intensity > 0f && units >= (mixedProbeGi ? 20 : 13) + units();
    }

    boolean useHalf(int units, boolean mixedProbeGi) {
        return halfResolution && debugMode == 0 && enabled(units - 2, mixedProbeGi);
    }

    private static boolean acceptsSurface(Geometry geometry, boolean deferred) {
        var definition = geometry.getMaterial().getMaterialDef();
        if (!definition.supportsSdfGi(deferred) || geometry.getResidentProbeLightmap() != null) {
            return false;
        }
        var state = geometry.getGiReceiverState();
        return state.allowsSdfGi(deferred, definition.getShadingId() == ShadingModel.Lighting.getId())
                && (!state.hasProbes() || geometry.getMobility() == Mobility.Static);
    }

    static boolean accepts(Geometry geometry, DeferredBatch batch) {
        if (!acceptsSurface(geometry, true)) {
            return false;
        }
        for (Light light : geometry.getWorldLightList()) {
            if (light instanceof EnvironmentLight && light.isEnabled() && ((EnvironmentLight) light).isReady()) {
                EnvironmentLight sky = (EnvironmentLight) light;
                if (batch.sdfGiSky != null && batch.sdfGiSky != sky) {
                    return false;
                }
                batch.sdfGiSky = sky;
                break;
            }
        }
        return true;
    }

    /**
     * Internal Forward variant selection before shader compilation. Reserve
     * units for shadows, optional fog and the filtered environment light list.
     * A draw that may exceed the sampler budget retains ordinary lighting.
     * The render thread calls this after selecting the current viewport.
     */
    public boolean acceptsForward(Geometry geometry, RenderManager manager, LightList lights) {
        if (intensity <= 0f || !acceptsSurface(geometry, false)) {
            return false;
        }
        int units = manager.getRenderer().getLimits().getOrDefault(Limits.FragmentTextureUnits, 0);
        // Three field textures, up to three shadow textures and one fog texture.
        int shadowUnits = manager.hasTileBasedShadows() && manager.hasBakedShadowRecords() ? 4 : 3;
        int available = units - shadowUnits - units() - (manager.hasTransparentVolumetricFog() ? 1 : 0);
        if (lights != null) {
            boolean sky = false;
            int probes = 0;
            for (int i = 0; i < lights.size(); i++) {
                Light light = lights.get(i);
                if (light instanceof EnvironmentLight) {
                    sky = true;
                } else if (light instanceof LightProbe) {
                    probes++;
                }
            }
            // EnvironmentLighting reserves unit zero and binds up to two cubemaps.
            if (sky || probes != 0) {
                available -= sky && probes != 0 ? 3 : 2;
                available -= Math.min(3, probes);
            }
        }
        var params = geometry.getMaterial().getParamsMap();
        if (params.size() <= available && geometry.getWorldMatParamOverrides().isEmpty()
                && manager.getForcedMatParams().isEmpty()) {
            return true;
        }
        for (int i = 0; i < params.size(); i++) {
            if (params.getValue(i).getVarType().isTextureType()) {
                available--;
            }
        }
        for (MatParamOverride param : geometry.getWorldMatParamOverrides().getArray()) {
            if (param.isEnabled() && param.getVarType().isTextureType()) {
                available--;
            }
        }
        for (MatParamOverride param : manager.getForcedMatParams().getArray()) {
            if (param.isEnabled() && param.getVarType().isTextureType()) {
                available--;
            }
        }
        return available >= 0;
    }

    void bind(Renderer renderer, Shader shader, Camera camera, EnvironmentLight sky, int unit) {
        // Reconstruct relative to the camera. Subtracting two large world
        // positions after inverting a translated view matrix loses cell detail.
        relativeView.set(camera.getViewMatrix());
        relativeView.setTranslation(0f, 0f, 0f);
        camera.getProjectionMatrix().mult(relativeView, inverse).invertLocal();
        uniform(shader, "SdfGiInverse", VarType.Matrix4, inverse);
        if (debugMode >= 5) {
            uniform(shader, "SdfGiProbeMode", VarType.Int, debugMode);
        }
        uniform(shader, "SdfGiSky", VarType.Vector3Array,
                sky != null && sky.isDiffuseEnabled() ? sky.getShCoeffs() : EnvironmentLighting.ZERO_SH);
        uniform(shader, "SdfGiSkyIntensity", VarType.Float, sky == null ? 0f : sky.getIntensity());
        bindField(renderer, shader, camera, unit);
    }

    /**
     * Internal render-thread binding for an accepted Forward draw. The material
     * supplies its own sky and world position. Returns the next free sampler unit.
     */
    public int bindForward(Renderer renderer, Shader shader, Camera camera, int unit) {
        bindField(renderer, shader, camera, unit);
        return unit + units();
    }

    private void bindField(Renderer renderer, Shader shader, Camera camera, int unit) {
        Vector3f eye = camera.getLocation();
        for (int i = 0; i < cascadeCount; i++) {
            Vector3f point = origins[i];
            relativeGrids[i].set(point.x - eye.x, point.y - eye.y, point.z - eye.z, relativeGrids[i].w);
        }
        uniform(shader, "SdfGiGrids", VarType.Vector4Array, relativeGrids);
        if (useCenter) {
            cascadeCenter.subtract(eye, cascadeOffset);
        } else {
            cascadeOffset.zero();
        }
        uniform(shader, "SdfGiCascadeOffset", VarType.Vector3, cascadeOffset);
        uniform(shader, "SdfGiTraceRadius", VarType.Float, traceRadius);
        uniform(shader, "SdfGiWraps", VarType.Vector3Array, wraps);
        uniform(shader, "SdfGiCount", VarType.Int, cascadeCount);
        uniform(shader, "SdfGiIntensity", VarType.Float, intensity);
        uniform(shader, "SdfGiLayout", VarType.Vector3, probeLayout);
        uniform(shader, "SdfGiBias", VarType.Float, normalBias);
        uniform(shader, "SdfGiDebug", VarType.Int, debugMode >= 5 ? 0 : debugMode);
        DeferredProbeGiPass.texture(renderer, shader, "SdfGiIrradiance", unit, irradiance);
        if (visibility != null) {
            DeferredProbeGiPass.texture(renderer, shader, "SdfGiVoxels", unit + 1, visibility);
        } else {
            DeferredProbeGiPass.texture(renderer, shader, "SdfGiMoments", unit + 1, moments);
        }
        if (distance != null) {
            for (int i = 0; i < 3; i++) {
                Vector4f grid = distanceGrids[i];
                shadowGrids[i].set(grid.x - eye.x, grid.y - eye.y, grid.z - eye.z, grid.w);
                int mask = distance[i].getImage().getWidth() - 1;
                shadowWraps[i].set(Math.round(grid.x / grid.w) & mask,
                        Math.round(grid.y / grid.w) & mask, Math.round(grid.z / grid.w) & mask);
                DeferredProbeGiPass.texture(renderer, shader, "SdfGiDistance" + i, unit + 3 + i, distance[i]);
            }
            uniform(shader, "SdfGiShadowGrid", VarType.Vector4Array, shadowGrids);
            uniform(shader, "SdfGiShadowWrap", VarType.Vector3Array, shadowWraps);
        }
        DeferredProbeGiPass.texture(renderer, shader, "SdfGiMetadata", unit + 2, metadata);
    }
}
