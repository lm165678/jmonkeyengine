package com.jme3.environment.gi;

import com.jme3.asset.DesktopAssetManager;
import com.jme3.export.binary.BinaryExporter;
import com.jme3.light.DirectionalLight;
import com.jme3.material.Material;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.post.FilterPostProcessor;
import com.jme3.post.WorldSettings;
import com.jme3.post.filters.TemporalAAFilter;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mobility;
import com.jme3.scene.Node;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.shape.Box;
import com.jme3.texture.Image;
import com.jme3.texture.Texture2D;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import java.io.File;
import java.util.Collections;

/** Complete embedded-resource PBR-only fixture, including live GI, two Lightmaps and TAA. */
public final class FoliageLegacyFixture {
    public static void main(String[] args) throws Exception {
        DesktopAssetManager assets = new DesktopAssetManager(true);
        Node root = new Node("Legacy PBR only");
        Material[] materials = new Material[3];
        float[][] sh = new float[8][27];
        float[][] moments = new float[8][8];
        for (int p = 0; p < 8; p++) {
            sh[p][0] = 0.6f;
            sh[p][1] = 0.7f;
            sh[p][2] = 0.8f;
            for (int i = 0; i < 8; i += 2) {
                moments[p][i] = 100;
                moments[p][i + 1] = 10000;
            }
        }
        GiProbeData probes = new GiProbeData(new GiProbeGrid(new Vector3f(-20, -20, -20),
                new Vector3f(40, 40, 40), 2, 2, 2), 2, sh, moments);
        for (int i = 0; i < materials.length; i++) {
            Material material = new Material(assets, "Common/MatDefs/Light/PBRLighting.j3md");
            material.setColor("BaseColor", new ColorRGBA(0.3f + i * 0.2f, 0.5f, 0.6f - i * 0.2f, 1));
            material.setFloat("Metallic", 0f);
            material.setFloat("Roughness", 0.55f);
            material.setBoolean("EnvironmentLighting", false);
            materials[i] = material;
        }
        probes.bind(materials[0], Vector3f.ZERO, 0f);
        java.nio.ByteBuffer bytes = BufferUtils.createByteBuffer(16);
        for (int i = 0; i < 4; i++) {
            bytes.put((byte) 64).put((byte) 96).put((byte) 128).put((byte) 255);
        }
        bytes.flip();
        Texture2D texture = new Texture2D(new Image(Image.Format.RGBA8, 2, 2, bytes, ColorSpace.Linear));
        materials[1].setTexture("LightMap", texture);
        materials[2].setTexture("GiStaticLightmap", texture);
        Box mesh = new Box(0.35f, 0.35f, 0.35f);
        mesh.setBuffer(VertexBuffer.Type.TexCoord2, 2, mesh.getFloatBuffer(VertexBuffer.Type.TexCoord).duplicate());
        for (int i = 0; i < 120; i++) {
            Geometry geometry = new Geometry("PBR " + i, mesh);
            geometry.setMaterial(materials[i % 3]);
            geometry.setLocalTranslation((i % 12 - 5.5f) * 0.85f, (i / 12 % 2 - 0.5f) * 1.5f, -i / 24f);
            geometry.setMobility(i % 3 == 0 ? Mobility.Dynamic : Mobility.Static);
            root.attachChild(geometry);
        }
        DirectionalLight sun = new DirectionalLight();
        sun.setDirection(new Vector3f(-0.4f, -0.5f, -1).normalizeLocal());
        sun.setColor(ColorRGBA.White.mult(2));
        sun.setCastShadow(false);
        root.addLight(sun);
        FilterPostProcessor processor = new FilterPostProcessor(assets);
        TemporalAAFilter temporal = new TemporalAAFilter();
        temporal.setBasePassOutputsVelocity(false);
        processor.addFilter(temporal);
        WorldSettings world = new WorldSettings();
        world.setPostProcessing(processor, Collections.emptyMap());
        root.addControl(world);
        File file = new File(args[0]);
        file.getParentFile().mkdirs();
        BinaryExporter.getInstance().save(root, file);
        System.out.println("FOLIAGE_LEGACY_FIXTURE_READY " + file);
    }
}
