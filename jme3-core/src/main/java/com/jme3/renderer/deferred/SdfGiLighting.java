/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.deferred;

import com.jme3.environment.EnvironmentLighting;
import com.jme3.light.EnvironmentLight;
import com.jme3.light.Light;
import com.jme3.material.MaterialParams;
import com.jme3.material.ShadingModel;
import com.jme3.math.Matrix4f;
import com.jme3.math.Vector3f;
import com.jme3.math.Vector4f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.Renderer;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mobility;
import com.jme3.shader.Shader;
import com.jme3.shader.VarType;
import com.jme3.texture.Texture2D;
import java.util.Objects;
import static com.jme3.renderer.deferred.DeferredRenderContext.uniform;

/**
 * Render-thread publication of a rolling diffuse probe field for deferred PBR.
 * The producer owns the textures and must finish updating them before rendering
 * the viewport. The renderer copies the origins, borrows the textures and never
 * disposes them. Forward draws, resident lightmaps and dynamic receivers with
 * baked probe data keep their existing lighting. A batch with multiple skies
 * retains the material path for skies other than the first receiving sky.
 *
 * <p>Each cascade contains 16 x 16 x 16 probes. For each world grid coordinate
 * modulo 16, the tile index is x + 16*y + 256*z. Stack 64 by 64 tiles per
 * cascade vertically. Both linear-filtered atlases contain 6 by 6 octahedral
 * texels plus a mirrored one-texel border. Metadata uses one texel per tile.
 * Use linear color space and no mipmaps. The producer must invalidate recycled
 * slots before moving the window. The moments atlas can store the variance
 * before quantization in blue (zero when absent). It is used as a lower bound
 * when the half-precision moments nearly cancel.
 *
 * <p>Debug modes 1 through 4 display indirect response, cascade, visibility
 * and coverage. Modes 5 through 7 draw depth-tested probe spheres over the
 * scene. Mode 5 colors valid positions by cascade, relocated positions orange,
 * their original centers white and invalid slots red. Mode 6 displays stored
 * E/pi by direction. Mode 7 maps mean distance to red, standard deviation to
 * green and second moment to blue, normalized to the six-cell trace range.
 * The overlay hides coarse probes inside finer grids. It is a diagnostic
 * traversal and must be disabled when profiling the normal rendering path.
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
 * // 第四步：停用时先恢复旧绑定，再由纹理所有者释放资源。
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
    private final Matrix4f relativeView = new Matrix4f();
    private final Matrix4f inverse = new Matrix4f();
    private final float intensity;
    private final float normalBias;
    private final int debugMode;
    private final boolean halfResolution;

    /**
     * Creates a binding without uploading data or changing texture filters.
     *
     * @param irradiance RGB stores cosine-convolved radiance (E/pi) excluding
     * direct sky, alpha stores the visible fraction of diffuse sky
     * @param moments RG stores mean distance and mean squared distance in grid units
     * @param metadata XYZ stores relocation in grid units, W is one for valid probes
     * @param origins minimum world grid points of one to eight cascades, finest first
     * @param baseSpacing first grid spacing in world units, doubled at each level
     * @param intensity bounce gain, zero restores the original material path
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
     * @param intensity bounce gain, zero disables sampling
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
        this.metadata = atlas(metadata, 64);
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
        var image = Objects.requireNonNull(texture).getImage();
        if (image == null || image.getWidth() != width || image.getHeight() != width * cascadeCount) {
            throw new IllegalArgumentException("Expected SDFGI atlas " + width + " x " + (width * cascadeCount));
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

    boolean enabled(int units, boolean mixedProbeGi) {
        // 9 base + 3 managed shadows + 1 velocity + 3 SDFGI + up to 7 baked GI.
        return intensity > 0f && units >= (mixedProbeGi ? 23 : 16);
    }

    boolean useHalf(int units, boolean mixedProbeGi) {
        return halfResolution && debugMode == 0 && enabled(units - 2, mixedProbeGi);
    }

    static boolean accepts(Geometry geometry, DeferredBatch batch) {
        var definition = geometry.getMaterial().getMaterialDef();
        if (definition.getShadingId() != ShadingModel.PBRLighting.getId()
                || definition.getDeferredLightingShader() != null
                || definition.getMaterialParam(MaterialParams.DEFERRED_SDF_GI) == null
                || geometry.getResidentProbeLightmap() != null
                || GBufferPass.parameter(geometry, "GiStaticLightmap") != null
                || GBufferPass.parameter(geometry, "DebugValuesMode") != null
                || Boolean.TRUE.equals(GBufferPass.parameter(geometry, "GiBakeBounce"))) {
            return false;
        }
        if (geometry.getMobility() != Mobility.Static
                && Boolean.TRUE.equals(GBufferPass.parameter(geometry, "GiEnabled"))
                && GBufferPass.parameter(geometry, "GiIrradiance") != null
                && GBufferPass.parameter(geometry, "GiMoments") != null) {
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

    void bind(Renderer renderer, Shader shader, Camera camera, EnvironmentLight sky, int unit) {
        // Reconstruct relative to the camera. Subtracting two large world
        // positions after inverting a translated view matrix loses cell detail.
        relativeView.set(camera.getViewMatrix());
        relativeView.setTranslation(0f, 0f, 0f);
        camera.getProjectionMatrix().mult(relativeView, inverse).invertLocal();
        Vector3f eye = camera.getLocation();
        for (int i = 0; i < cascadeCount; i++) {
            Vector3f point = origins[i];
            relativeGrids[i].set(point.x - eye.x, point.y - eye.y, point.z - eye.z, relativeGrids[i].w);
        }
        uniform(shader, "SdfGiInverse", VarType.Matrix4, inverse);
        uniform(shader, "SdfGiGrids", VarType.Vector4Array, relativeGrids);
        uniform(shader, "SdfGiWraps", VarType.Vector3Array, wraps);
        uniform(shader, "SdfGiCount", VarType.Int, cascadeCount);
        uniform(shader, "SdfGiIntensity", VarType.Float, intensity);
        uniform(shader, "SdfGiBias", VarType.Float, normalBias);
        uniform(shader, "SdfGiDebug", VarType.Int, debugMode >= 5 ? 0 : debugMode);
        if (debugMode >= 5) {
            uniform(shader, "SdfGiProbeMode", VarType.Int, debugMode);
        }
        uniform(shader, "SdfGiSky", VarType.Vector3Array,
                sky != null && sky.isDiffuseEnabled() ? sky.getShCoeffs() : EnvironmentLighting.ZERO_SH);
        uniform(shader, "SdfGiSkyIntensity", VarType.Float, sky == null ? 0f : sky.getIntensity());
        DeferredProbeGiPass.texture(renderer, shader, "SdfGiIrradiance", unit, irradiance);
        DeferredProbeGiPass.texture(renderer, shader, "SdfGiMoments", unit + 1, moments);
        DeferredProbeGiPass.texture(renderer, shader, "SdfGiMetadata", unit + 2, metadata);
    }
}
