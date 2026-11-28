/* Copyright (c) 2026 jMonkeyEngine. All rights reserved. */
package com.jme3.environment.sky;

import com.jme3.export.binary.*;
import com.jme3.math.Vector3f;
import java.io.*;
import java.util.concurrent.CancellationException;
import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;
import com.jme3.asset.AssetKey;
import com.jme3.asset.DesktopAssetManager;
import com.jme3.asset.plugins.FileLocator;
import static org.junit.Assert.*;

public class SkyLutGeneratorTest {
    @Rule
    public TemporaryFolder temporary = new TemporaryFolder();

    private static AtmosphereSettings small() {
        AtmosphereSettings air = new AtmosphereSettings();
        air.setTransmittanceWidth(8);
        air.setTransmittanceHeight(8);
        air.setMultiScatteringSize(4);
        air.setMultiScatteringSamples(8);
        air.setScatteringSamples(8);
        return air;
    }

    @Test
    public void vacuumIsTransparentAndPlanetRemainsOpaque() {
        AtmosphereSettings air = small();
        air.setRayleighScattering(Vector3f.ZERO);
        air.setOzoneAbsorption(Vector3f.ZERO);
        air.setMieScattering(0);
        air.setMieAbsorption(0);
        assertArrayEquals(new double[]{1, 1, 1}, SkyLutGenerator.transmittance(air, air.getPlanetRadius(), 1), 0);
        assertArrayEquals(new double[3], SkyLutGenerator.transmittance(air, air.getPlanetRadius(), -1), 0);
        air.setGroundAlbedo(Vector3f.ZERO);
        float[] ms = SkyLutGenerator.generateMultiScattering(air);
        for (int i = 0; i < ms.length; i += 4) {
            assertEquals(0, ms[i], 0);
            assertEquals(0, ms[i + 1], 0);
            assertEquals(0, ms[i + 2], 0);
        }
    }

    @Test
    public void opticalDepthMatchesIndependentVerticalIntegral() {
        AtmosphereSettings air = small();
        air.setMieScattering(0);
        air.setMieAbsorption(0);
        air.setOzoneAbsorption(Vector3f.ZERO);
        air.setTransmittanceSamples(128);
        double[] t = SkyLutGenerator.transmittance(air, air.getPlanetRadius(), 1);
        double rayleighColumn = air.getRayleighScaleHeight() * (1 - Math.exp(-air.getAtmosphereHeight() / air.getRayleighScaleHeight()));
        assertEquals(Math.exp(-air.getRayleighScattering().x * rayleighColumn), t[0], 0.0002);
        assertEquals(Math.exp(-air.getRayleighScattering().z * rayleighColumn), t[2], 0.0002);
        assertTrue(t[0] > t[2]);
    }

    @Test
    public void observerInSpaceSeesUnattenuatedSunUnlessRayCrossesAtmosphere() {
        AtmosphereSettings air = small();
        double top = air.getPlanetRadius() + air.getAtmosphereHeight();
        double radius = top + 500;
        assertArrayEquals(new double[]{1, 1, 1}, SkyLutGenerator.transmittance(air, radius, 1), 0);
        assertArrayEquals(new double[]{1, 1, 1}, SkyLutGenerator.transmittance(air, radius, 0), 0);
        assertArrayEquals(new double[3], SkyLutGenerator.transmittance(air, radius, -1), 0);
        double impact = air.getPlanetRadius() + 50;
        double outsideMu = -Math.sqrt(1 - impact * impact / (radius * radius));
        double entryMu = -Math.sqrt(1 - impact * impact / (top * top));
        double[] outside = SkyLutGenerator.transmittance(air, radius, outsideMu);
        double[] atEntry = SkyLutGenerator.transmittance(air, top, entryMu);
        assertArrayEquals(atEntry, outside, 1e-10);
        assertTrue(outside[2] < 1);
    }

    @Test
    public void ozoneAndGroundBounceAffectRealTransport() {
        AtmosphereSettings air = small();
        double[] withOzone = SkyLutGenerator.transmittance(air, air.getPlanetRadius(), 1);
        air.setOzoneAbsorption(Vector3f.ZERO);
        double[] withoutOzone = SkyLutGenerator.transmittance(air, air.getPlanetRadius(), 1);
        assertTrue(withOzone[1] < withoutOzone[1]);
        air.setGroundAlbedo(Vector3f.ZERO);
        float[] black = SkyLutGenerator.generateMultiScattering(air);
        air.setGroundAlbedo(new Vector3f(0.8f, 0.8f, 0.8f));
        float[] bright = SkyLutGenerator.generateMultiScattering(air);
        double sumBlack = 0;
        double sumBright = 0;
        for (int i = 0; i < black.length; i += 4) {
            assertTrue(Float.isFinite(bright[i]));
            sumBlack += black[i];
            sumBright += bright[i];
        }
        assertTrue(sumBright > sumBlack);
    }

    @Test
    public void portableAssetRejectsOpticalMismatchAndRetainsPayload() throws IOException {
        AtmosphereSettings air = small();
        SkyLutAsset asset = SkyLutGenerator.generate(air);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        BinaryExporter.getInstance().save(asset, bytes);
        SkyLutAsset restored = (SkyLutAsset) BinaryImporter.getInstance().load(new ByteArrayInputStream(bytes.toByteArray()));
        assertEquals(air.getOpticalRevision(), asset.getOpticalSignature());
        assertEquals(asset.getOpticalSignature(), restored.getOpticalSignature());
        assertTrue(restored.matches(air));
        assertArrayEquals(asset.getTransmittance(), restored.getTransmittance(), 0);
        assertArrayEquals(asset.getMultiScattering(), restored.getMultiScattering(), 0);
        air.setSunDirection(new Vector3f(1, 0, 0));
        assertTrue(restored.matches(air));
        air.setMieAbsorption(0.1f);
        assertFalse(restored.matches(air));
    }

    @Test
    public void toolCancellationStopsGeneration() {
        Thread.currentThread().interrupt();
        try {
            SkyLutGenerator.generate(small());
            fail("Interrupted generation did not stop");
        } catch (CancellationException expected) {
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    public void portableAssetLoadsThroughOrdinaryAssetManagerWithoutSceneCloneProcessor() throws IOException {
        AtmosphereSettings air = small();
        File file = temporary.newFile("earth.sky.j3o");
        BinaryExporter.getInstance().save(SkyLutGenerator.generate(air), file);
        DesktopAssetManager assets = new DesktopAssetManager(false);
        assets.registerLocator(file.getParent(), FileLocator.class);
        assets.registerLoader(BinaryLoader.class, "j3o");
        SkyLutAsset restored = assets.loadAsset(new AssetKey<SkyLutAsset>(file.getName()));
        assertTrue(restored.matches(air));
        assertSame(restored, assets.loadAsset(new AssetKey<SkyLutAsset>(file.getName())));
    }
}
