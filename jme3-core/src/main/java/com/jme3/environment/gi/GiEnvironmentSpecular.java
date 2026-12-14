package com.jme3.environment.gi;

import com.jme3.material.MatParamOverride;
import com.jme3.material.MaterialParams;
import com.jme3.math.Vector4f;
import com.jme3.renderer.RenderManager;
import com.jme3.scene.Geometry;
import com.jme3.shader.Shader;
import com.jme3.shader.VarType;
import com.jme3.texture.Texture;
import com.jme3.util.SafeArrayList;
import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Internal, render-thread uniform state for resident probe sets. No authored
 * material parameter carries these gains. Existing volume descriptors retain
 * their format; four global vec4 uniforms match the sixteen root slots.
 * Application setup and restoration are documented by GiProbeVolume.
 */
public final class GiEnvironmentSpecular {
    private static final Map<Texture, State> STATES = new IdentityHashMap<>();
    private static int scaledStates;
    private static final String[] UNIFORMS = {"g_GiEnvironmentSpecular0", "g_GiEnvironmentSpecular1",
        "g_GiEnvironmentSpecular2", "g_GiEnvironmentSpecular3"};

    static final class State {
        final Vector4f[] gains = {new Vector4f(1, 1, 1, 1), new Vector4f(1, 1, 1, 1),
            new Vector4f(1, 1, 1, 1), new Vector4f(1, 1, 1, 1)};
        int different;
        final boolean[] active = new boolean[16];
        float common = 1f;

        void set(int slot, float gain) {
            set(slot, gain, true);
        }

        void set(int slot, float gain, boolean present) {
            Vector4f vector = gains[slot / 4];
            int component = slot % 4;
            float old = vector.get(component);
            if (old == gain && active[slot] == present) {
                return;
            }
            if (different > 0) {
                scaledStates--;
            }
            different += (present && gain != 1f ? 1 : 0) - (active[slot] && old != 1f ? 1 : 0);
            vector.set(component, gain);
            active[slot] = present;
            common = 1f;
            boolean first = true;
            for (int index = 0; index < 16; index++) {
                if (active[index]) {
                    float value = gains[index / 4].get(index % 4);
                    if (first) {
                        common = value;
                        first = false;
                    } else if (common != value) {
                        common = -1f;
                        break;
                    }
                }
            }
            if (different > 0) {
                scaledStates++;
            }
        }
    }

    private GiEnvironmentSpecular() {
    }

    static State register(Texture metadata, Texture legacy) {
        State state = new State();
        STATES.put(metadata, state);
        if (legacy != null) {
            STATES.put(legacy, state);
        }
        return state;
    }

    static void unregister(Texture metadata, Texture legacy) {
        State state = STATES.remove(metadata);
        if (legacy != null) {
            STATES.remove(legacy);
        }
        if (state != null && state.different > 0) {
            scaledStates--;
        }
    }

    /** Internal macro selector; all-one sets avoid the extra shader variant. */
    public static boolean enabled(Texture metadata) {
        if (scaledStates == 0) {
            return false;
        }
        State state = STATES.get(metadata);
        return state != null && state.different > 0;
    }

    /** Internal selector with normal world/forced-override precedence. */
    public static boolean enabled(Geometry geometry, RenderManager manager) {
        boolean eligible = scaledStates != 0 && geometry != null && manager.allowsGiEnvironmentSpecular()
                && Boolean.TRUE.equals(parameter(geometry, manager, "GiEnabled"))
                && !Boolean.TRUE.equals(parameter(geometry, manager, "GiBakeBounce"))
                && (parameter(geometry, manager, "GiIrradiance") instanceof Texture
                    || parameter(geometry, manager, "GiStaticLightmap") instanceof Texture)
                && enabled((Texture) parameter(geometry, manager, MaterialParams.GI_VOLUME_DATA));
        if (eligible) {
            for (com.jme3.light.Light light : geometry.getWorldLightList()) {
                if (light instanceof com.jme3.light.EnvironmentLight && light.isEnabled()
                        && ((com.jme3.light.EnvironmentLight) light).isReady()) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Internal rare heterogeneous-volume selector. Common gains need no descriptor reads. */
    public static boolean hasMixedGains(Texture metadata) {
        State state = STATES.get(metadata);
        return state != null && state.common < 0f;
    }

    private static Object parameter(Geometry geometry, RenderManager manager, String name) {
        Object value = geometry.getMaterial().getParamValue(name);
        value = override(value, name, geometry.getWorldMatParamOverrides());
        return override(value, name, manager.getForcedMatParams());
    }

    private static Object override(Object value, String name, SafeArrayList<MatParamOverride> overrides) {
        if (overrides != null) {
            for (MatParamOverride override : overrides.getArray()) {
                if (override.isEnabled() && name.equals(override.getName())) {
                    value = override.getValue();
                }
            }
        }
        return value;
    }

    /** Internal draw hook. Vector equality avoids unchanged global uploads. */
    public static void bind(Shader shader, Geometry geometry, RenderManager manager) {
        bind(shader, (Texture) parameter(geometry, manager, MaterialParams.GI_VOLUME_DATA));
    }

    /** Internal deferred-batch hook, also used with half-resolution GI. */
    public static void bind(Shader shader, Texture metadata) {
        State state = STATES.get(metadata);
        if (state != null) {
            shader.getUniform("g_GiEnvironmentSpecularCommon").setValue(VarType.Float, state.common);
            if (state.common < 0f) {
                for (int index = 0; index < state.gains.length; index++) {
                    shader.getUniform(UNIFORMS[index]).setValue(VarType.Vector4, state.gains[index]);
                }
            }
        }
    }
}
