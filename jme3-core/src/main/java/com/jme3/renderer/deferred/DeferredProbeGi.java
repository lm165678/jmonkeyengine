package com.jme3.renderer.deferred;

import com.jme3.environment.EnvironmentLighting;
import com.jme3.light.Light;
import com.jme3.light.EnvironmentLight;
import com.jme3.material.MaterialParams;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.RendererException;
import com.jme3.renderer.TextureUnitException;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mobility;
import com.jme3.shader.Shader;
import com.jme3.shader.VarType;
import com.jme3.texture.Texture;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Objects;
import java.util.Set;
import static com.jme3.renderer.deferred.DeferredRenderContext.uniform;

/** Snapshot of one shared probe atlas and sky for compatible draws in a deferred batch. */
final class DeferredProbeGi {
    private static final String[] TEXTURES = {"GiIrradiance", "GiMoments", "GiSkyVisibility", MaterialParams.GI_VOLUME_DATA};
    private static final String[] VALUES = {"GiBias", "GiOrigin", "GiSpacing", "GiCounts", "GiAtlas",
        "GiEncoding", MaterialParams.GI_VOLUME_COUNT, "GiVolumeDataHeight", "GiTextureSize", "GiFadeDistance"};
    private static final VarType[] TYPES = {VarType.Float, VarType.Vector3, VarType.Vector3, VarType.Vector3,
        VarType.Vector4, VarType.Vector2, VarType.Int, VarType.Int, VarType.Vector4, VarType.Float};
    private final Set<Geometry> eligible = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Texture[] textures = new Texture[TEXTURES.length];
    private final Object[] values = new Object[VALUES.length];
    private EnvironmentLight sky;

    static DeferredProbeGi select(DeferredBatch batch) {
        DeferredProbeGi selected = new DeferredProbeGi();
        for (Geometry geometry : batch.geometries) {
            var definition = geometry.getMaterial().getMaterialDef();
            if (definition.getMaterialParam(MaterialParams.DEFERRED_GI_PAYLOAD) == null) {
                // Every draw must initialize the payload for the winning surface.
                return null;
            }
            if (geometry.getMobility() == Mobility.Static
                    || !Boolean.TRUE.equals(GBufferPass.parameter(geometry, "GiEnabled"))
                    || !(GBufferPass.parameter(geometry, "GiIrradiance") instanceof Texture)
                    || !(GBufferPass.parameter(geometry, "GiMoments") instanceof Texture)
                    || Boolean.TRUE.equals(GBufferPass.parameter(geometry, "GiBakeBounce"))
                    || Boolean.TRUE.equals(GBufferPass.parameter(geometry, "VertexLighting"))
                    || GBufferPass.parameter(geometry, "DebugValuesMode") != null) {
                continue;
            }
            EnvironmentLight sky = null;
            for (Light light : geometry.getWorldLightList()) {
                // Local reflections are resolved per draw. Only the diffuse sky
                // coefficients and volume data need to agree across receivers.
                if (light instanceof EnvironmentLight && light.isEnabled() && ((EnvironmentLight) light).isReady()) {
                    sky = (EnvironmentLight) light;
                    break;
                }
            }
            if (selected.accept(geometry, sky)) {
                selected.eligible.add(geometry);
            }
        }
        return selected.eligible.isEmpty() ? null : selected;
    }

    private static Texture texture(Geometry geometry, String name) {
        // With a single legacy grid the shader never reads the metadata sampler.
        // Array materials may bind a dummy 2D texture to avoid aliasing unit 0.
        if (MaterialParams.GI_VOLUME_DATA.equals(name)
                && Integer.valueOf(0).equals(GBufferPass.parameter(geometry, MaterialParams.GI_VOLUME_COUNT))) {
            return null;
        }
        return (Texture) GBufferPass.parameter(geometry, name);
    }

    private boolean accept(Geometry geometry, EnvironmentLight candidateSky) {
        if (eligible.isEmpty()) {
            sky = candidateSky;
            for (int i = 0; i < textures.length; ++i) {
                textures[i] = texture(geometry, TEXTURES[i]);
            }
            for (int i = 0; i < values.length; ++i) {
                values[i] = GBufferPass.parameter(geometry, VALUES[i]);
            }
            return true;
        }
        // A positive receiver header skips the batch sky, regardless of draw order.
        if (sky != null && candidateSky != null && sky != candidateSky) {
            return false;
        }
        for (int i = 0; i < textures.length; ++i) {
            if (textures[i] != texture(geometry, TEXTURES[i])) {
                return false;
            }
        }
        for (int i = 0; i < values.length; ++i) {
            if (!Objects.equals(values[i], GBufferPass.parameter(geometry, VALUES[i]))) {
                return false;
            }
        }
        if (sky == null) {
            sky = candidateSky;
        }
        return true;
    }

    boolean includes(Geometry geometry) {
        return eligible.contains(geometry);
    }

    boolean environmentSpecular() {
        return sky != null && com.jme3.environment.gi.GiEnvironmentSpecular.enabled(textures[3]);
    }

    void bindResolved(Renderer renderer, Shader shader, Texture receivers,
            com.jme3.renderer.framegraph.RenderTarget resolved,
            com.jme3.renderer.framegraph.RenderTarget fallback, int unit) {
        if (fallback == null) {
            // No fallback pass/targets; the reconstruction mask never selects these.
            fallback = resolved;
        }
        DeferredProbeGiPass.texture(renderer, shader, "DeferredGiReceivers", unit, receivers);
        DeferredProbeGiPass.texture(renderer, shader, "GiResolvedIrradiance", unit + 1, resolved.getColorTexture(0));
        DeferredProbeGiPass.texture(renderer, shader, "GiResolvedSky", unit + 2, resolved.getColorTexture(1));
        DeferredProbeGiPass.texture(renderer, shader, "GiReconstructionMask", unit + 3, resolved.getColorTexture(2));
        DeferredProbeGiPass.texture(renderer, shader, "GiFallbackIrradiance", unit + 4, fallback.getColorTexture(0));
        DeferredProbeGiPass.texture(renderer, shader, "GiFallbackSky", unit + 5, fallback.getColorTexture(1));
        bindSky(shader);
        if (environmentSpecular()) {
            com.jme3.environment.gi.GiEnvironmentSpecular.bind(shader, textures[3]);
            if (com.jme3.environment.gi.GiEnvironmentSpecular.hasMixedGains(textures[3])) {
                DeferredProbeGiPass.texture(renderer, shader, MaterialParams.GI_VOLUME_DATA, unit + 6, textures[3]);
                for (int index = 0; index < values.length; index++) {
                    if (values[index] != null) {
                        uniform(shader, VALUES[index], TYPES[index], values[index]);
                    }
                }
            }
        }
    }

    void bind(Renderer renderer, Shader shader, Texture receivers, int unit) {
        try {
            renderer.setTexture(unit, receivers);
            uniform(shader, "DeferredGiReceivers", VarType.Int, unit++);
            for (int i = 0; i < textures.length; ++i) {
                renderer.setTexture(unit, textures[i] == null ? textures[0] : textures[i]);
                uniform(shader, TEXTURES[i], VarType.Int, unit++);
            }
        } catch (TextureUnitException exception) {
            throw new RendererException(exception);
        }
        for (int i = 0; i < values.length; ++i) {
            if (values[i] != null) {
                uniform(shader, VALUES[i], TYPES[i], values[i]);
            } else {
                shader.getUniform("m_" + VALUES[i]).clearValue();
            }
        }
        uniform(shader, "GiEnabled", VarType.Boolean, true);
        uniform(shader, "GiBakeBounce", VarType.Boolean, false);
        if (environmentSpecular()) {
            com.jme3.environment.gi.GiEnvironmentSpecular.bind(shader, textures[3]);
        }
        bindSky(shader);
    }

    private void bindSky(Shader shader) {
        uniform(shader, "DeferredGiSky", VarType.Vector3Array,
                sky != null && sky.isDiffuseEnabled() ? sky.getShCoeffs() : EnvironmentLighting.ZERO_SH);
        uniform(shader, "DeferredGiSkyIntensity", VarType.Float, sky == null ? 0f : sky.getIntensity());
    }
}
