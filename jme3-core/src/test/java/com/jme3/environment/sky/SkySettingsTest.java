/* Copyright (c) 2026 jMonkeyEngine. All rights reserved. */
package com.jme3.environment.sky;

import com.jme3.export.binary.BinaryExporter;
import com.jme3.export.binary.BinaryImporter;
import com.jme3.math.Vector3f;
import com.jme3.math.Quaternion;
import com.jme3.light.DirectionalLight;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import java.io.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class SkySettingsTest {
    private static SkySettings roundTrip(SkySettings settings) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        BinaryExporter.getInstance().save(settings, bytes);
        return (SkySettings) BinaryImporter.getInstance().load(new ByteArrayInputStream(bytes.toByteArray()));
    }

    private static Texture face(int value) {
        java.nio.ByteBuffer bytes = BufferUtils.createByteBuffer(4);
        bytes.putInt(value);
        bytes.flip();
        return new Texture2D(new Image(Image.Format.RGBA8, 1, 1, bytes, ColorSpace.Linear));
    }

    @Test
    public void nestedMutableValuesInvalidateRevision() {
        SkySettings settings = new SkySettings();
        long first = settings.getRevision();
        settings.getAtmosphere().getSunDirection().set(1, 0, 0);
        assertNotEquals(first, settings.getRevision());
        first = settings.getRevision();
        settings.getColor().r += 0.1f;
        assertNotEquals(first, settings.getRevision());
    }

    @Test
    public void opticalSignatureIgnoresSunButIncludesAllGeneratorInputs() {
        AtmosphereSettings air = new AtmosphereSettings();
        long optical = air.getOpticalRevision();
        air.setSunDirection(new Vector3f(1, 0, 0));
        air.setSunIntensity(1);
        air.setSunColor(new Vector3f(0.2f, 0.3f, 1));
        air.setSunAngularRadius(0.01f);
        air.setWorldUnitsPerKilometer(20);
        assertEquals(optical, air.getOpticalRevision());
        air.setScatteringSamples(air.getScatteringSamples() + 1);
        assertNotEquals(optical, air.getOpticalRevision());
        optical = air.getOpticalRevision();
        air.getOzoneAbsorption().multLocal(2);
        assertNotEquals(optical, air.getOpticalRevision());
    }

    @Test
    public void sixSourcesAndStableRevisionSurviveSerializationAndCloning() throws IOException {
        SkySettings settings = new SkySettings();
        settings.setMode(SkySettings.Mode.Texture);
        settings.setTextureMode(SkySettings.TextureMode.SixFaces);
        settings.setPositiveX(face(1));
        settings.setNegativeX(face(2));
        settings.setPositiveY(face(3));
        settings.setNegativeY(face(4));
        settings.setPositiveZ(face(5));
        settings.setNegativeZ(face(6));
        SkySettings restored = roundTrip(settings);
        assertEquals(settings.getRevision(), restored.getRevision());
        assertEquals(1, restored.getPositiveX().getImage().getData(0).getInt(0));
        assertEquals(2, restored.getNegativeX().getImage().getData(0).getInt(0));
        assertEquals(3, restored.getPositiveY().getImage().getData(0).getInt(0));
        assertEquals(4, restored.getNegativeY().getImage().getData(0).getInt(0));
        assertEquals(5, restored.getPositiveZ().getImage().getData(0).getInt(0));
        assertEquals(6, restored.getNegativeZ().getImage().getData(0).getInt(0));
        SkySettings copy = settings.clone();
        assertEquals(settings.getRevision(), copy.getRevision());
        copy.getAtmosphere().getGroundAlbedo().x = 0;
        assertNotEquals(settings.getRevision(), copy.getRevision());
        assertEquals(0.3f, settings.getAtmosphere().getGroundAlbedo().x, 0);
    }

    @Test
    public void rendererUploadDoesNotChangePersistentTextureSignature() {
        SkySettings settings = new SkySettings();
        settings.setTexture(face(5));
        long revision = settings.getRevision();
        settings.getTexture().getImage().clearUpdateNeeded();
        assertEquals(revision, settings.getRevision());
        settings.getTexture().getImage().getData(0).putInt(0, 6);
        settings.getTexture().getImage().setUpdateNeeded();
        assertNotEquals(revision, settings.getRevision());
    }

    @Test
    public void textureSamplerEditsParticipateInStableSourceSignature() throws IOException {
        SkySettings settings = new SkySettings();
        settings.setTexture(face(5));
        long revision = settings.getRevision();
        settings.getTexture().setMagFilter(Texture.MagFilter.Nearest);
        assertNotEquals(revision, settings.getRevision());
        assertEquals(settings.getRevision(), roundTrip(settings).getRevision());
    }

    @Test
    public void linkedSunAndNontrivialRotationRetainStableSavedRevision() throws IOException {
        SkySettings settings = new SkySettings();
        settings.setMode(SkySettings.Mode.Procedural);
        settings.setRotation(new Quaternion().fromAngles(0.2f, 0.7f, -0.4f));
        settings.getAtmosphere().setSunDirection(new Vector3f(0.37f, 0.51f, -0.92f));
        DirectionalLight light = new DirectionalLight(new Vector3f(0.41f, -0.73f, 0.21f).normalizeLocal());
        settings.setSunMode(SkySettings.SunMode.DirectionalLight);
        settings.setSunLight(light);
        settings.resolveSunLight(light);
        SkySettings restored = roundTrip(settings);
        assertEquals(settings.getRevision(), restored.getRevision());
        assertSame(restored.getSunLight(), restored.getResolvedSunLight());
        assertNotSame(light, restored.getSunLight());
        assertEquals(settings.getRevision(), settings.clone().getRevision());
    }

    @Test
    public void invalidPhysicalParametersAreRejectedAtomically() {
        AtmosphereSettings air = new AtmosphereSettings();
        long revision = air.getRevision();
        try {
            air.setPlanetRadius(Float.NaN);
            fail("NaN radius accepted");
        } catch (IllegalArgumentException expected) {
            assertEquals(revision, air.getRevision());
        }
        try {
            air.setMieG(1);
            fail("Singular phase accepted");
        } catch (IllegalArgumentException expected) {
            assertEquals(revision, air.getRevision());
        }
        try {
            air.setSunDirection(Vector3f.ZERO);
            fail("Zero sun accepted");
        } catch (IllegalArgumentException expected) {
            assertEquals(revision, air.getRevision());
        }
    }
}
