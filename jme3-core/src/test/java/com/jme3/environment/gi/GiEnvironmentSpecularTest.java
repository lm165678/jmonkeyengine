package com.jme3.environment.gi;

import com.jme3.export.binary.BinaryExporter;
import com.jme3.export.binary.BinaryImporter;
import com.jme3.light.LightProbe;
import com.jme3.math.Vector3f;
import com.jme3.math.Vector4f;
import com.jme3.renderer.Renderer;
import com.jme3.shader.Shader;
import com.jme3.texture.Texture2D;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.Arrays;
import org.junit.Test;
import static org.junit.Assert.*;

public class GiEnvironmentSpecularTest {
    @Test
    public void reflectionIntensityUsesExistingLightFieldIncludingOmittedDefault() throws Exception {
        LightProbe probe = new LightProbe();
        assertEquals(1f, probe.getIntensity(), 0f);
        for (float gain : new float[]{1f, 0f, 20f}) {
            probe.setIntensity(gain);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            BinaryExporter.getInstance().save(probe, bytes);
            LightProbe copy = (LightProbe) BinaryImporter.getInstance().load(new ByteArrayInputStream(bytes.toByteArray()));
            assertEquals(gain, copy.getIntensity(), 0f);
        }
    }

    @Test
    public void volumeDefaultValidationCloneAndJ3oRestoreWithoutChangingBake() throws Exception {
        GiProbeVolume volume = new GiProbeVolume();
        assertEquals(0.05f, volume.getEnvironmentSpecularIntensity(), 0f);
        GiProbeData bake = data();
        volume.configure(Vector3f.UNIT_XYZ, 2, 2, 2);
        volume.updateGeometricState();
        volume.publish(bake);
        for (float value : new float[]{0f, 0.05f, 1f, 1.5f}) {
            volume.setEnvironmentSpecularIntensity(value);
            assertSame(bake, volume.getData());
            assertEquals(value, ((GiProbeVolume) volume.clone()).getEnvironmentSpecularIntensity(), 0f);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            BinaryExporter.getInstance().save(volume, bytes);
            GiProbeVolume copy = (GiProbeVolume) BinaryImporter.getInstance().load(new ByteArrayInputStream(bytes.toByteArray()));
            assertEquals(value, copy.getEnvironmentSpecularIntensity(), 0f);
        }
        for (float value : new float[]{-1f, Float.NaN, Float.POSITIVE_INFINITY}) {
            try {
                volume.setEnvironmentSpecularIntensity(value);
                fail("Accepted " + value);
            } catch (IllegalArgumentException expected) {
                assertEquals(1.5f, volume.getEnvironmentSpecularIntensity(), 0f);
            }
        }
    }

    @Test
    public void generatedChildrenInheritWithoutChangingIndependentChildren() {
        GiProbeVolume parent = new GiProbeVolume();
        GiProbeVolume generated = new GiProbeVolume();
        generated.setUserData(GiAdaptiveProbeLayout.GENERATED, true);
        GiProbeVolume independent = new GiProbeVolume();
        parent.attachChild(generated);
        parent.attachChild(independent);
        parent.setEnvironmentSpecularIntensity(0.3f);
        assertEquals(0.3f, generated.getEnvironmentSpecularIntensity(), 0f);
        assertEquals(0.05f, independent.getEnvironmentSpecularIntensity(), 0f);
    }

    @Test
    public void commonGainsSkipInactiveSlotsAndOneDisablesMacro() {
        Texture2D texture = new Texture2D();
        GiEnvironmentSpecular.State state = GiEnvironmentSpecular.register(texture, null);
        try {
            assertFalse(GiEnvironmentSpecular.enabled(texture));
            state.set(0, 0.05f);
            state.set(4, 0.05f);
            assertTrue(GiEnvironmentSpecular.enabled(texture));
            assertEquals(0.05f, state.common, 0f);
            assertFalse(GiEnvironmentSpecular.hasMixedGains(texture));
            state.set(4, 1.5f);
            assertTrue(GiEnvironmentSpecular.hasMixedGains(texture));
            state.set(4, 1f, false);
            assertEquals(0.05f, state.common, 0f);
            state.set(0, 1f);
            assertFalse(GiEnvironmentSpecular.enabled(texture));
        } finally {
            GiEnvironmentSpecular.unregister(texture, null);
        }
        assertFalse(GiEnvironmentSpecular.enabled(texture));
    }

    @Test
    public void unchangedGlobalVectorsDoNotRepeatUploadsAndAliasesAreReleased() {
        Texture2D texture = new Texture2D();
        Texture2D alias = new Texture2D();
        GiEnvironmentSpecular.State state = GiEnvironmentSpecular.register(texture, alias);
        try {
            state.set(0, 0.05f);
            state.set(1, 0.3f);
            Shader shader = new Shader();
            GiEnvironmentSpecular.bind(shader, alias);
            assertEquals(-1f, (Float) shader.getUniform("g_GiEnvironmentSpecularCommon").getValue(), 0f);
            for (int index = 0; index < 4; index++) {
                shader.getUniform("g_GiEnvironmentSpecular" + index).clearUpdateNeeded();
            }
            shader.getUniform("g_GiEnvironmentSpecularCommon").clearUpdateNeeded();
            GiEnvironmentSpecular.bind(shader, texture);
            assertFalse(shader.getUniform("g_GiEnvironmentSpecularCommon").isUpdateNeeded());
            for (int index = 0; index < 4; index++) {
                assertFalse(shader.getUniform("g_GiEnvironmentSpecular" + index).isUpdateNeeded());
            }
            state.set(1, 0.7f);
            GiEnvironmentSpecular.bind(shader, texture);
            assertTrue(shader.getUniform("g_GiEnvironmentSpecular0").isUpdateNeeded());
            assertEquals(0.7f, ((Vector4f) shader.getUniform("g_GiEnvironmentSpecular0").getValue()).y, 0f);
        } finally {
            GiEnvironmentSpecular.unregister(texture, alias);
        }
        assertFalse(GiEnvironmentSpecular.enabled(alias));
    }

    @Test
    public void pageGainChangesUploadNoTextureBytesAndEvictionDisablesMacro() throws Exception {
        Renderer renderer = (Renderer) Proxy.newProxyInstance(Renderer.class.getClassLoader(), new Class[]{Renderer.class},
                (proxy, method, arguments) -> null);
        try (GiPagePool pool = new GiPagePool(renderer, 64, 150000)) {
            assertTrue(pool.offer("room", data(), Vector3f.ZERO, 0f));
            pool.upload(100000, Long.MAX_VALUE);
            Field field = GiProbeSet.class.getDeclaredField("metadata");
            field.setAccessible(true);
            Texture2D metadata = (Texture2D) field.get(pool.bindings());
            long bytes = pool.uploadedBytes();
            pool.environmentSpecularIntensity("room", 0.05f);
            assertTrue(GiEnvironmentSpecular.enabled(metadata));
            assertEquals(bytes, pool.uploadedBytes());
            pool.environmentSpecularIntensity("room", 1f);
            assertFalse(GiEnvironmentSpecular.enabled(metadata));
            assertEquals(bytes, pool.uploadedBytes());
            pool.environmentSpecularIntensity("room", 0.3f);
            pool.retain(java.util.Collections.emptySet());
            assertFalse(GiEnvironmentSpecular.enabled(metadata));
        }
    }

    private static GiProbeData data() {
        float[][] sh = new float[8][27];
        float[][] moments = new float[8][8];
        for (int index = 0; index < 8; index++) {
            sh[index][0] = 1f;
            Arrays.fill(moments[index], 1f);
        }
        return new GiProbeData(new GiProbeGrid(Vector3f.ZERO, Vector3f.UNIT_XYZ, 2, 2, 2),
                2, sh, moments, null, null, true, 1f);
    }
}
