package com.jme3.environment.gi;

import com.jme3.environment.EnvironmentLightControl;
import com.jme3.environment.EnvironmentLighting;
import com.jme3.environment.SkyLightControl;
import com.jme3.environment.sky.SkySettings;
import com.jme3.asset.DesktopAssetManager;
import com.jme3.export.Savable;
import com.jme3.export.binary.BinaryExporter;
import com.jme3.export.binary.BinaryImporter;
import com.jme3.light.EnvironmentLight;
import com.jme3.light.Light;
import com.jme3.light.SkyLight;
import com.jme3.math.Vector3f;
import com.jme3.scene.Node;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import org.junit.Test;
import static org.junit.Assert.*;

public class EnvironmentLightLifecycleTest {
    @Test
    public void newEnvironmentUsesExistingRendererTypeAndIndependentSources() {
        EnvironmentLight light = new EnvironmentLight();
        assertEquals(1f, light.getIntensity(), 0f);
        assertEquals(Light.Type.Sky, light.getType());
        assertEquals(EnvironmentLight.SourceMode.FollowSky, light.getSourceMode());
        assertNull(light.getEffectiveSource());
        assertNotNull(light.getCustomSource());
        assertEquals(SkySettings.Mode.Texture, light.getCustomSource().getMode());
        light.setCustomSource(null);
        assertEquals(SkySettings.Mode.Texture, light.getCustomSource().getMode());
        SkySettings visible = new SkySettings();
        SkySettings custom = new SkySettings();
        light.setFollowSource(visible);
        light.setCustomSource(custom);
        assertSame(visible, light.getEffectiveSource());
        light.setSourceMode(EnvironmentLight.SourceMode.Custom);
        assertSame(custom, light.getEffectiveSource());
        assertSame(visible, light.getFollowSource());
    }

    @Test
    public void offPreservesBaseEnabledAndMembershipAcrossSaveLoad() throws IOException {
        for (boolean enabled : new boolean[]{false, true}) {
            Node root = new Node();
            EnvironmentLight light = new EnvironmentLight();
            light.setEnabled(enabled);
            root.addLight(light);
            light.setSourceMode(EnvironmentLight.SourceMode.Off);
            assertFalse(light.isEnabled());
            assertEquals(1, root.getLocalLightList().size());
            Node loaded = roundTrip(root);
            EnvironmentLight restored = (EnvironmentLight) loaded.getLocalLightList().get(0);
            assertFalse(restored.isEnabled());
            restored.setSourceMode(EnvironmentLight.SourceMode.FollowSky);
            assertEquals(enabled, restored.isEnabled());
        }
    }

    @Test
    public void sourceAndCapturedFieldsRoundTripWithoutChangingTheirValues() throws IOException {
        EnvironmentLight light = readyLight();
        SkySettings source = new SkySettings();
        light.setFollowSource(source);
        light.setCustomSource(source);
        light.setSourceMode(EnvironmentLight.SourceMode.Custom);
        light.setIntensity(2f);
        light.setDiffuseEnabled(false);
        String revision = light.getCaptureRevision();
        EnvironmentLight loaded = roundTrip(light);
        assertEquals(2f, loaded.getIntensity(), 0f);
        assertFalse(loaded.isDiffuseEnabled());
        assertTrue(loaded.isReady());
        assertEquals(3, loaded.getNbMipMaps());
        assertEquals(revision, loaded.getCaptureRevision());
        assertEquals(new Vector3f(9, 10, 11), loaded.getShCoeffs()[8]);
        assertSame(loaded.getFollowSource(), loaded.getCustomSource());
        assertSame(loaded.getCustomSource(), loaded.getEffectiveSource());
    }

    @Test
    public void cloningCopiesSettingsAndShButKeepsSharedSourceIdentity() {
        EnvironmentLight light = readyLight();
        SkySettings source = new SkySettings();
        light.setFollowSource(source);
        light.setCustomSource(source);
        EnvironmentLight copy = light.clone();
        assertNotSame(source, copy.getFollowSource());
        assertSame(copy.getFollowSource(), copy.getCustomSource());
        copy.getShCoeffs()[0].set(99, 99, 99);
        assertEquals(new Vector3f(1, 2, 3), light.getShCoeffs()[0]);
        assertTrue(new SkyLight().clone() instanceof SkyLight);
    }

    @Test
    public void sourceOffKeepsPairedComponentWhileControlDisableRetainsLegacyLifetime() {
        Node root = new Node();
        Node other = new Node();
        Node sky = new Node();
        EnvironmentLightControl control = new EnvironmentLightControl();
        sky.addControl(control);
        root.attachChild(sky);
        control.getLight().setSourceMode(EnvironmentLight.SourceMode.Off);
        assertSame(control.getLight(), root.getLocalLightList().get(0));
        control.setEnabled(false);
        assertEquals(0, root.getLocalLightList().size());
        control.setEnabled(true);
        assertSame(control.getLight(), root.getLocalLightList().get(0));
        assertFalse(control.getLight().isEnabled());
        control.getLight().setSourceMode(EnvironmentLight.SourceMode.FollowSky);
        assertTrue(control.getLight().isEnabled());
        other.attachChild(sky);
        assertEquals(0, root.getLocalLightList().size());
        assertSame(control.getLight(), other.getLocalLightList().get(0));
        sky.removeFromParent();
        assertEquals(0, other.getLocalLightList().size());
    }

    @Test
    public void importedPairsReleaseOnlyTheirOwnLightsBeforeTheirFirstUpdate() throws IOException {
        for (int operation = 0; operation < 3; operation++) {
            Node root = new Node();
            Node sky = new Node("sky");
            EnvironmentLightControl control = new EnvironmentLightControl();
            control.getLight().setSourceMode(EnvironmentLight.SourceMode.Off);
            sky.addControl(control);
            root.attachChild(sky);
            EnvironmentLight unrelated = new EnvironmentLight();
            unrelated.setName(control.getLight().getName());
            root.addLight(unrelated);
            Node loaded = roundTrip(root);
            Node restoredSky = (Node) loaded.getChild("sky");
            EnvironmentLightControl restored = restoredSky.getControl(EnvironmentLightControl.class);
            Light independent = loaded.getLocalLightList().get(1);
            if (operation == 0) {
                restoredSky.removeFromParent();
            } else if (operation == 1) {
                restoredSky.removeControl(restored);
            } else {
                restored.setEnabled(false);
            }
            assertEquals(1, loaded.getLocalLightList().size());
            assertSame(independent, loaded.getLocalLightList().get(0));
        }
    }

    @Test
    public void stableSourceAndIntensityChangesDoNotInvalidateCaptureAgain() {
        Node sky = new Node();
        EnvironmentLightControl control = new EnvironmentLightControl();
        sky.addControl(control);
        SkySettings source = new SkySettings();
        control.getLight().setFollowSource(source);
        sky.updateLogicalState(0);
        String stable = control.getLight().getCaptureRevision();
        for (int i = 0; i < 10; i++) {
            sky.updateLogicalState(0);
        }
        assertEquals(stable, control.getLight().getCaptureRevision());
        control.getLight().setIntensity(2f);
        sky.updateLogicalState(0);
        assertEquals(stable, control.getLight().getCaptureRevision());
        source.setMode(SkySettings.Mode.Texture);
        sky.updateLogicalState(0);
        String changed = control.getLight().getCaptureRevision();
        assertNotEquals(stable, changed);
        sky.updateLogicalState(0);
        assertEquals(changed, control.getLight().getCaptureRevision());
    }

    @Test
    public void environmentSelectionAndGiStalenessUseNewBaseType() {
        Node root = new Node();
        EnvironmentLight light = readyLight();
        root.addLight(light);
        assertTrue(EnvironmentLighting.available(root.getLocalLightList()));
        String original = GiSkyState.capture(root);
        light.setSourceMode(EnvironmentLight.SourceMode.Off);
        assertFalse(EnvironmentLighting.available(root.getLocalLightList()));
        assertNotEquals(original, GiSkyState.capture(root));
        light.setSourceMode(EnvironmentLight.SourceMode.FollowSky);
        light.setFollowSource(new SkySettings());
        String source = GiSkyState.capture(root);
        light.getFollowSource().setMode(SkySettings.Mode.Texture);
        assertNotEquals(source, GiSkyState.capture(root));
    }

    @Test
    public void configuredEnvironmentGiSignatureSurvivesSaveLoad() throws IOException {
        Node root = new Node();
        EnvironmentLight light = readyLight();
        SkySettings source = new SkySettings();
        source.setMode(SkySettings.Mode.PhysicalAtmosphere);
        light.setCustomSource(source);
        light.setSourceMode(EnvironmentLight.SourceMode.Custom);
        root.addLight(light);
        String signature = GiSkyState.capture(root);
        Node loaded = roundTrip(root);
        assertEquals(signature, GiSkyState.capture(loaded));
    }

    @Test
    public void offAndIncompleteCustomSourcesNeverNeedARenderer() {
        Node sky = new Node();
        EnvironmentLightControl control = new EnvironmentLightControl(new DesktopAssetManager(false));
        sky.addControl(control);
        control.getLight().setSourceMode(EnvironmentLight.SourceMode.Off);
        control.render(null, null);
        control.getLight().setSourceMode(EnvironmentLight.SourceMode.Custom);
        control.getLight().setReady(true);
        control.render(null, null);
        assertFalse(control.getLight().isReady());
        assertEquals(SkySettings.Mode.Texture, control.getLight().getCustomSource().getMode());
    }

    @Test
    public void pendingPhysicalCaptureRejectsMissingAndStaleLutReadiness() {
        final int[] preparations = {0};
        com.jme3.renderer.RenderManager manager = new com.jme3.renderer.RenderManager(new com.jme3.system.NullRenderer()) {
            @Override
            public boolean prepareEnvironmentSource(com.jme3.renderer.ViewPort view,
                    com.jme3.asset.AssetManager assets, SkySettings settings) {
                preparations[0]++;
                return false;
            }
        };
        Node sky = new Node();
        EnvironmentLightControl control = new EnvironmentLightControl(new DesktopAssetManager(false));
        sky.addControl(control);
        SkySettings physical = new SkySettings();
        physical.setMode(SkySettings.Mode.PhysicalAtmosphere);
        control.getLight().setCustomSource(physical);
        control.getLight().setSourceMode(EnvironmentLight.SourceMode.Custom);
        control.render(manager, null);
        assertTrue(control.isCapturePending());
        assertFalse(control.getLight().isReady());
        control.setCaptureSourceReady(new SkySettings(), true);
        control.render(manager, null);
        control.setCaptureSourceReady(physical, true);
        physical.getAtmosphere().setSunIntensity(physical.getAtmosphere().getSunIntensity() + 1f);
        control.render(manager, null);
        assertTrue(control.isCapturePending());
        assertFalse(control.getLight().isReady());
        assertEquals(3, preparations[0]);
    }

    @Test
    public void actualPreMigrationAssetsRetainOldClassAndOmittedIntensity() throws IOException {
        checkLegacyAsset("legacy-sky-unit.j3o", 1f);
        checkLegacyAsset("legacy-sky-scaled.j3o", 0.37f);
    }

    private static void checkLegacyAsset(String resource, float intensity) throws IOException {
        // These binary fixtures were written by pre-migration SkyLight extends
        // Light and SkyLightControl extends AbstractControl compiled classes.
        try (InputStream stream = EnvironmentLightLifecycleTest.class.getResourceAsStream(resource)) {
            assertNotNull(resource, stream);
            BinaryImporter importer = new BinaryImporter();
            importer.setAssetManager(new DesktopAssetManager(false));
            Node loaded = (Node) importer.load(stream);
            Node sky = (Node) loaded.getChild("legacy-sky");
            SkyLightControl legacy = sky.getControl(SkyLightControl.class);
            assertSame(legacy, sky.getControl(EnvironmentLightControl.class));
            assertTrue(legacy.getLight() instanceof SkyLight);
            assertSame(legacy.getLight(), loaded.getLocalLightList().get(0));
            assertEquals(intensity, legacy.getLight().getIntensity(), 0f);
            assertEquals(EnvironmentLight.SourceMode.FollowSky, legacy.getLight().getSourceMode());
            assertNull(legacy.getLight().getEffectiveSource());
            assertEquals(64, legacy.getResolution());
            assertFalse(legacy.isCapturePending());
            assertTrue(legacy.getLight().isReady());
            assertFalse(legacy.getLight().isDiffuseEnabled());
            assertEquals(new Vector3f(9, 10, 11), legacy.getLight().getShCoeffs()[8]);
            assertEquals(6, legacy.getLight().getPrefilteredEnvMap().getImage().getData().size());
            assertEquals(8, legacy.getLight().getPrefilteredEnvMap().getImage().getData(0).remaining());
            // A ready saved legacy capture must not touch a renderer or allocate
            // atmosphere work just because its control now has a new superclass.
            legacy.render(null, null);
            sky.removeFromParent();
            assertEquals(0, loaded.getLocalLightList().size());
        }
    }

    @Test
    public void liveGpuSnapshotsStayOutOfClonesAndSavedLighting() throws IOException {
        EnvironmentLight light = readyLight();
        Vector3f[] captured = light.getShCoeffs();
        Vector3f[] live = captured.clone();
        live[0] = new Vector3f(100, 200, 300);
        com.jme3.texture.TextureCubeMap map = new com.jme3.texture.TextureCubeMap(
                16, 16, com.jme3.texture.Image.Format.RGBA16F);
        map.getImage().setMipMapSizes(new int[]{2048, 512});
        light.setLiveSky(map, live, true);
        assertSame(live, light.getShCoeffs());
        assertSame(map, light.getPrefilteredEnvMap());
        assertEquals(2, light.getNbMipMaps());
        assertTrue(light.isLiveSkyComplete());
        for (EnvironmentLight copy : new EnvironmentLight[]{light.clone(), roundTrip(light)}) {
            assertArrayEquals(captured, copy.getShCoeffs());
            assertNull(copy.getPrefilteredEnvMap());
            assertEquals(3, copy.getNbMipMaps());
            assertFalse(copy.isLiveSkyComplete());
        }
        light.setLiveSky(null, null, false);
        assertSame(captured, light.getShCoeffs());
        assertTrue(light.isReady());
    }

    private static EnvironmentLight readyLight() {
        EnvironmentLight light = new EnvironmentLight();
        Vector3f[] sh = new Vector3f[9];
        for (int i = 0; i < sh.length; i++) {
            sh[i] = new Vector3f(i + 1, i + 2, i + 3);
        }
        light.setShCoeffs(sh);
        light.setNbMipMaps(3);
        light.setReady(true);
        return light;
    }

    @SuppressWarnings("unchecked")
    private static <T extends Savable> T roundTrip(T value) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        BinaryExporter.getInstance().save(value, bytes);
        return (T) new BinaryImporter().load(new ByteArrayInputStream(bytes.toByteArray()));
    }
}
