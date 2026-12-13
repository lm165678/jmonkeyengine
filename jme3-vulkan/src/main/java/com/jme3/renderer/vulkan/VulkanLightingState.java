/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.light.AmbientLight;
import com.jme3.light.DirectionalLight;
import com.jme3.light.EnvironmentLight;
import com.jme3.light.Light;
import com.jme3.light.LightList;
import com.jme3.light.LightProbe;
import com.jme3.light.PointLight;
import com.jme3.light.SpotLight;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Matrix4f;
import com.jme3.math.Vector3f;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.rgi.RGIResourceDependencies;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;

/** Owner-thread light inputs; does not retain the LightList's Geometry owner. */
final class VulkanLightingState implements AutoCloseable {
    private final Entry[] entries;
    private final Matrix4f view;
    private final boolean viewSpaceLights;
    private final int batchSize;
    private final float[] scratch = new float[64];
    private final RGIResourceDependencies resources = new RGIResourceDependencies();
    private final long resourceVersion;
    private Light[] remaining;

    static boolean supported(LightList lights) {
        if (lights == null) {
            return false;
        }
        for (int i = 0; i < lights.size(); i++) {
            Class<?> type = lights.get(i).getClass();
            if (type != AmbientLight.class && type != DirectionalLight.class
                    && type != PointLight.class && type != SpotLight.class
                    && type != LightProbe.class && type != EnvironmentLight.class) {
                return false;
            }
        }
        return true;
    }

    VulkanLightingState(LightList lights, RenderManager manager, boolean viewSpaceLights) {
        if (!supported(lights)) {
            throw new IllegalArgumentException("Custom light inputs require ordinary preparation");
        }
        batchSize = manager.getSinglePassLightBatchSize();
        this.viewSpaceLights = viewSpaceLights;
        view = viewSpaceLights && manager.getCurrentCamera() != null
                ? manager.getCurrentCamera().getViewMatrix().clone() : null;
        entries = new Entry[lights.size()];
        try {
            for (int i = 0; i < entries.length; i++) {
                entries[i] = new Entry(lights.get(i), manager);
                if (entries[i].image != null) {
                    resources.add(entries[i].image);
                }
            }
            resourceVersion = resources.version();
        } catch (RuntimeException | Error failure) {
            resources.close();
            throw failure;
        }
    }

    boolean matches(LightList lights, RenderManager manager) {
        if (lights == null || entries.length != lights.size()
                || manager.getSinglePassLightBatchSize() != batchSize
                || !resources.isCurrent(resourceVersion)
                || (viewSpaceLights && (view == null) != (manager.getCurrentCamera() == null))
                || (view != null && (manager.getCurrentCamera() == null
                    || !view.equals(manager.getCurrentCamera().getViewMatrix())))) {
            return false;
        }
        for (int i = 0; i < entries.length; i++) {
            if (!entries[i].matches(lights.get(i), manager, scratch)) {
                return false;
            }
        }
        return true;
    }

    void captureRemaining(LightList lights) {
        remaining = new Light[lights.size()];
        for (int i = 0; i < remaining.length; i++) {
            remaining[i] = lights.get(i);
        }
    }

    long estimatedBytes() {
        return 512L + entries.length * 512L;
    }

    void restoreRemaining(LightList lights) {
        if (remaining == null) {
            throw new IllegalStateException("Light callback has not completed");
        }
        boolean equal = lights.size() == remaining.length;
        for (int i = 0; equal && i < remaining.length; i++) {
            equal = lights.get(i) == remaining[i];
        }
        if (!equal) {
            // Some built-in lighting callbacks consume indirect entries. A cache
            // hit must preserve the list visible to the caller after rendering.
            lights.clear();
            for (Light light : remaining) {
                lights.add(light);
            }
        }
    }

    @Override
    public void close() {
        resources.close();
    }

    private static final class Entry {
        final Light light;
        final float[] values = new float[64];
        final int valueCount;
        final Texture texture;
        final Image image;
        final Texture.MinFilter min;
        final Texture.MagFilter mag;
        final Texture.WrapMode s;
        final Texture.WrapMode t;
        final Texture.WrapMode r;
        final Texture.ShadowCompareMode compare;
        final int anisotropy;

        Entry(Light light, RenderManager manager) {
            this.light = light;
            valueCount = values(light, manager, values);
            texture = texture(light);
            image = texture == null ? null : texture.getImage();
            min = texture == null ? null : texture.getMinFilter();
            mag = texture == null ? null : texture.getMagFilter();
            s = texture == null ? null : texture.getWrap(Texture.WrapAxis.S);
            t = texture == null ? null : texture.getWrap(Texture.WrapAxis.T);
            r = texture == null ? null : texture.getWrap(Texture.WrapAxis.R);
            compare = texture == null ? null : texture.getShadowCompareMode();
            anisotropy = texture == null ? 0 : texture.getAnisotropicFilter();
        }

        boolean matches(Light current, RenderManager manager, float[] scratch) {
            if (current != light || values(current, manager, scratch) != valueCount
                    || texture(current) != texture) {
                return false;
            }
            for (int i = 0; i < valueCount; i++) {
                if (Float.floatToIntBits(values[i]) != Float.floatToIntBits(scratch[i])) {
                    return false;
                }
            }
            return texture == null || (texture.getImage() == image
                    && texture.getMinFilter() == min && texture.getMagFilter() == mag
                    && texture.getWrap(Texture.WrapAxis.S) == s && texture.getWrap(Texture.WrapAxis.T) == t
                    && texture.getWrap(Texture.WrapAxis.R) == r && texture.getShadowCompareMode() == compare
                    && texture.getAnisotropicFilter() == anisotropy);
        }
    }

    private static Texture texture(Light light) {
        if (light instanceof EnvironmentLight) {
            return ((EnvironmentLight) light).getPrefilteredEnvMap();
        }
        return light instanceof LightProbe ? ((LightProbe) light).getPrefilteredEnvMap() : null;
    }

    private static int values(Light light, RenderManager manager, float[] result) {
        ColorRGBA color = light.getColor();
        result[0] = color.r;
        result[1] = color.g;
        result[2] = color.b;
        result[3] = color.a;
        result[4] = light.getIntensity();
        result[5] = light.isEnabled() ? 1 : 0;
        result[6] = manager.getShadowLightIndex(light);
        int next = 7;
        if (light instanceof DirectionalLight) {
            next = vector(((DirectionalLight) light).getDirection(), result, next);
        } else if (light instanceof PointLight) {
            PointLight point = (PointLight) light;
            next = vector(point.getPosition(), result, next);
            result[next++] = point.getInvRadius();
        } else if (light instanceof SpotLight) {
            SpotLight spot = (SpotLight) light;
            next = vector(spot.getPosition(), result, next);
            next = vector(spot.getDirection(), result, next);
            result[next++] = spot.getInvSpotRange();
            result[next++] = spot.getPackedAngleCos();
        } else if (light instanceof EnvironmentLight) {
            EnvironmentLight environment = (EnvironmentLight) light;
            result[next++] = environment.isReady() ? 1 : 0;
            result[next++] = environment.isDiffuseEnabled() ? 1 : 0;
            result[next++] = environment.getNbMipMaps();
            Vector3f[] coefficients = environment.getShCoeffs();
            result[next++] = coefficients == null ? -1 : coefficients.length;
            if (coefficients != null) {
                if (coefficients.length > 9) {
                    throw new IllegalArgumentException("Unexpected environment SH layout");
                }
                for (Vector3f coefficient : coefficients) {
                    next = vector(coefficient, result, next);
                }
            }
        } else if (light instanceof LightProbe) {
            LightProbe probe = (LightProbe) light;
            result[next++] = probe.isReady() ? 1 : 0;
            result[next++] = probe.getNbMipMaps();
            Matrix4f matrix = probe.getUniformMatrix();
            for (int row = 0; row < 4; row++) {
                for (int column = 0; column < 4; column++) {
                    result[next++] = matrix.get(row, column);
                }
            }
        }
        return next;
    }

    private static int vector(Vector3f value, float[] result, int next) {
        result[next++] = value == null ? Float.NaN : value.x;
        result[next++] = value == null ? Float.NaN : value.y;
        result[next++] = value == null ? Float.NaN : value.z;
        return next;
    }
}
