package com.jme3.environment.gi;

import com.jme3.environment.SkyLightControl;
import com.jme3.light.LightProbe;
import com.jme3.light.DirectionalLight;
import com.jme3.light.SkyLight;
import com.jme3.scene.Node;
import com.jme3.export.binary.BinaryExporter;
import com.jme3.export.binary.BinaryImporter;
import java.io.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class SkyLightLifecycleTest {
    @Test
    public void newSkyAndControlUseLowerIntensityWithoutChangingOtherLights() {
        assertEquals(0.05f, SkyLight.DEFAULT_INTENSITY, 0f);
        assertEquals(0.05f, new SkyLight().getIntensity(), 0f);
        assertEquals(0.05f, new SkyLightControl().getLight().getIntensity(), 0f);
        assertEquals(1f, new DirectionalLight().getIntensity(), 0f);
        assertEquals(1f, new LightProbe().getIntensity(), 0f);
    }

    @Test
    public void skyIntensityRoundTripPreservesNewAndHistoricalValues() throws IOException {
        assertEquals(0.05f, roundTrip(new SkyLight()).getIntensity(), 0f);
        for (float intensity : new float[]{0f, 0.7f, 2f, 1f}) {
            SkyLight sky = new SkyLight();
            sky.setIntensity(intensity);
            // Unit intensity is omitted by Light.write, as in historical J3O files.
            assertEquals(intensity, roundTrip(sky).getIntensity(), 0f);
        }
    }

    @Test
    public void legacyPreviewConversionKeepsUnitIntensity() {
        LightProbe legacy = new LightProbe();
        assertEquals(1f, SkyLight.fromEnvironment(legacy).getIntensity(), 0f);
    }

    private static SkyLight roundTrip(SkyLight light) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        BinaryExporter.getInstance().save(light, bytes);
        return (SkyLight) new BinaryImporter().load(new ByteArrayInputStream(bytes.toByteArray()));
    }

    @Test
    public void preloadWithoutLightsDoesNotDisableLaterEnvironmentDraws() {
        assertFalse(com.jme3.environment.EnvironmentLighting.available(null));
        Node node = new Node();
        assertFalse(com.jme3.environment.EnvironmentLighting.available(node.getLocalLightList()));
        LightProbe probe = new LightProbe();
        node.addLight(probe);
        assertFalse(com.jme3.environment.EnvironmentLighting.available(node.getLocalLightList()));
        probe.setReady(true);
        assertTrue(com.jme3.environment.EnvironmentLighting.available(node.getLocalLightList()));
        probe.setEnabled(false);
        assertFalse(com.jme3.environment.EnvironmentLighting.available(node.getLocalLightList()));
    }

    @Test
    public void skyTracksParentAndDisableWithoutOrphanLights() {
        Node root = new Node();
        Node other = new Node();
        Node sky = new Node();
        SkyLightControl control = new SkyLightControl();
        sky.addControl(control);
        root.attachChild(sky);
        assertEquals(1, root.getLocalLightList().size());
        assertSame(control.getLight(), root.getLocalLightList().get(0));
        control.setEnabled(false);
        assertEquals(0, root.getLocalLightList().size());
        control.setEnabled(true);
        assertEquals(1, root.getLocalLightList().size());
        other.attachChild(sky);
        assertEquals(0, root.getLocalLightList().size());
        assertEquals(1, other.getLocalLightList().size());
        sky.removeFromParent();
        assertEquals(0, other.getLocalLightList().size());
    }

    @Test
    public void reflectionRoleSurvivesSerializationWithoutChangingLegacyDefault() throws IOException {
        LightProbe probe = new LightProbe();
        assertTrue(probe.isDiffuseEnabled());
        probe.setDiffuseEnabled(false);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        BinaryExporter.getInstance().save(probe, bytes);
        LightProbe loaded = (LightProbe) new BinaryImporter().load(new ByteArrayInputStream(bytes.toByteArray()));
        assertFalse(loaded.isDiffuseEnabled());
    }
}
