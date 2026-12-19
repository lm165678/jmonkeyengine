package com.jme3.environment.gi;

import com.jme3.asset.DesktopAssetManager;
import com.jme3.export.binary.BinaryExporter;
import com.jme3.export.binary.BinaryImporter;
import com.jme3.material.Material;
import com.jme3.math.Vector3f;
import com.jme3.texture.Texture;
import java.io.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class GiProbeDataTest {
    @Test
    public void reassemblePartialAndAlignedBricksWithoutChangingTexels() throws IOException {
        for (boolean compact : new boolean[]{false, true}) {
            GiProbeGrid grid = new GiProbeGrid(new Vector3f(-10, 2, 1),
                    new Vector3f(0.25f, 1.2f, 3), 9, 6, 7);
            int count = grid.getProbeCount();
            float[][] sh = new float[count][27];
            float[][] moments = new float[count][32];
            float[][] oct = new float[count][8 * 8 * 3];
            Vector3f[] offsets = new Vector3f[count];
            boolean[] valid = new boolean[count];
            for (int i = 0; i < count; i++) {
                sh[i][i % 27] = i * 0.1f;
                moments[i][i % 32] = i * 0.01f;
                oct[i][i % 192] = i;
                offsets[i] = new Vector3f(i * 0.0001f, 0.1f, -0.1f);
                valid[i] = i % 3 != 0;
            }
            GiProbeData source = new GiProbeData(grid, 4, sh, moments, offsets, valid, compact, 8, sh);
            source.setOctahedral(oct);
            GiProbeData packed = source.resample(0, 0, 0, 9, 6, 7, 9, 6, 7, 4);
            java.util.Map<String, ByteArrayOutputStream> files = new java.util.HashMap<>();
            GiProbeStreamingData directory = GiProbeStreamingData.build(source, "GI/test", key -> {
                ByteArrayOutputStream file = new ByteArrayOutputStream();
                files.put(key, file);
                return file;
            });
            GiProbeData full = null;
            for (int i = 0; i < directory.size(); i++) {
                byte[] bytes = files.get("GI/test-" + i + ".giprobe").toByteArray();
                GiProbeData part = GiProbeData.loadCompressed(new ByteArrayInputStream(bytes));
                if (full == null) {
                    full = part.emptyGrid(directory.getFineGrid(), directory.fullReservation());
                }
                full.copyInterior(part, i % 2 * 4, i / 2 % 2 * 4, i / 4 * 4, 2, 4);
                part.dispose();
            }
            assertNotNull(full);
            assertEquals(packed.getTextureBytes(), full.getTextureBytes());
            assertEquals(packed.irradiance().getImage().getData(0), full.irradiance().getImage().getData(0));
            assertEquals(packed.moments().getImage().getData(0), full.moments().getImage().getData(0));
            assertEquals(packed.skyVisibility().getImage().getData(0), full.skyVisibility().getImage().getData(0));
            assertEquals(packed.selectedIrradiance(true).getData(0), full.selectedIrradiance(true).getData(0));
            full.dispose();
            directory.getCoarseData().dispose();
            packed.dispose();
            source.dispose();
        }
    }

    private GiProbeData data() {
        GiProbeGrid grid = new GiProbeGrid(Vector3f.ZERO, Vector3f.UNIT_XYZ, 3, 2, 2);
        float[][] sh = new float[12][27];
        float[][] moments = new float[12][8];
        for (int p = 0; p < 12; p++) {
            for (int c = 0; c < 27; c++) {
                sh[p][c] = p * 100 + c;
            }
            for (int c = 0; c < 8; c++) {
                moments[p][c] = p * 10 + c;
            }
        }
        return new GiProbeData(grid, 2, sh, moments);
    }

    @Test
    public void atlasSurvivesSerializationAndBindingsRestoreParameters() throws IOException {
        GiProbeData original = data();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        BinaryExporter.getInstance().save(original, bytes);
        GiProbeData copy = (GiProbeData) BinaryImporter.getInstance().load(
                new ByteArrayInputStream(bytes.toByteArray()));
        DesktopAssetManager assets = new DesktopAssetManager(true);
        for (String definition : new String[]{"Light/PBRLighting", "Light/Lighting", "Misc/Unshaded"}) {
            Material material = new Material(assets, "Common/MatDefs/" + definition + ".j3md");
            material.setFloat("GiBias", 0.75f);
            GiProbeData.Binding binding = copy.bind(material, new Vector3f(10, 20, 30), 0.1f);
            assertEquals(new Vector3f(10, 20, 30), material.getParam("GiOrigin").getValue());
            Texture atlas = (Texture) material.getParam("GiIrradiance").getValue();
            // Probe 9 sits in tile (1,2) of a four-column atlas, coefficient 8.
            int pixel = (2 * 36 + 9 + 8) * 16;
            assertEquals(926f, atlas.getImage().getData(0).getFloat(pixel + 8), 0f);
            binding.close();
            binding.close();
            assertNull(material.getParam("GiIrradiance"));
            assertEquals(0.75f, (Float) material.getParam("GiBias").getValue(), 0f);
            assertEquals(false, material.getParam("GiEnabled").getValue());
        }
    }

    @Test
    public void streamedPayloadLoadsOnlyTheRequestedIrradiance() throws IOException {
        GiProbeData original = data();
        ByteArrayOutputStream legacy = new ByteArrayOutputStream();
        original.saveCompressed(legacy);
        assertFalse(GiProbeData.loadCompressed(new ByteArrayInputStream(legacy.toByteArray()))
                .hasOctahedralIrradiance());

        float[][] oct = new float[12][8 * 8 * 3];
        java.util.Arrays.fill(oct[2], .25f);
        original.setOctahedral(oct);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        original.saveCompressed(bytes);
        GiProbeData sh = GiProbeData.loadCompressed(new ByteArrayInputStream(bytes.toByteArray()), false);
        GiProbeData both = GiProbeData.loadCompressed(new ByteArrayInputStream(bytes.toByteArray()), true);
        assertFalse(sh.hasOctahedralIrradiance());
        assertTrue(both.hasOctahedralIrradiance());
    }

    @Test
    public void cloneEditsDoNotChangeOriginalVolume() {
        GiProbeVolume original = new GiProbeVolume();
        original.publish(data());
        GiProbeVolume copy = (GiProbeVolume) original.clone();
        assertSame(original.getData(), copy.getData());
        copy.configure(new Vector3f(4, 5, 6), 3, 4, 5);
        assertEquals(new Vector3f(5, 5, 5), original.getProbeCounts());
        assertEquals(new Vector3f(16, 16, 16), original.getCoverage());
        assertNull(copy.getData());
        assertNotNull(original.getData());
    }
}
