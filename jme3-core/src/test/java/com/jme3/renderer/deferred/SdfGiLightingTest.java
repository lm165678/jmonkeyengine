/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.deferred;

import com.jme3.asset.DesktopAssetManager;
import com.jme3.light.EnvironmentLight;
import com.jme3.material.Material;
import com.jme3.material.MaterialParams;
import com.jme3.material.TechniqueDef;
import com.jme3.math.Vector3f;
import com.jme3.renderer.Camera;
import com.jme3.renderer.Limits;
import com.jme3.renderer.RenderManager;
import com.jme3.renderer.ViewPort;
import com.jme3.scene.Geometry;
import com.jme3.scene.Mobility;
import com.jme3.scene.shape.Box;
import com.jme3.shader.Shader;
import com.jme3.system.NullRenderer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture2D;
import java.nio.FloatBuffer;
import org.junit.Test;
import static org.junit.Assert.*;

public class SdfGiLightingTest {
    private static Texture2D texture(int width, int levels) {
        return new Texture2D(width, width * levels, Image.Format.RGBA16F);
    }

    private static SdfGiLighting field(float intensity, Vector3f... origins) {
        return new SdfGiLighting(texture(512, origins.length), texture(512, origins.length),
                texture(64, origins.length), origins, 0.5f, intensity, 0.1f, 0);
    }

    @Test
    public void skyMatchingIsAnIndependentUnifiedVariant() {
        SdfGiLighting gi = field(1f, new Vector3f());
        int units = gi.units();
        gi.setUnifiedSkySH(false, true);
        assertEquals(0, gi.features());
        gi.setUnifiedSkySH(true, true);
        assertEquals(12, gi.features());
        assertEquals(units, gi.units());
        gi.setUnifiedSkySH(true);
        assertEquals(4, gi.features());
        gi.setUnifiedSkySH(false);
        assertEquals(0, gi.features());
    }

    @Test
    public void fastReconstructionDoesNotChangeResolution() {
        SdfGiLighting gi = field(1f, new Vector3f());
        int features = gi.features();
        gi.setFastReconstruction(true);
        assertTrue(gi.isFastReconstruction());
        assertFalse(gi.isHalfResolution());
        assertFalse(gi.useHalf(32, false));
        assertEquals(features, gi.features());
        gi.setFastReconstruction(false);
        assertFalse(gi.isFastReconstruction());
    }

    @Test
    public void gridsUseSignedWorldSlotsAndCameraRelativeCoordinates() {
        Vector3f near = new Vector3f(-8.5f, -1.5f, 1000000.5f);
        SdfGiLighting gi = field(1f, near, new Vector3f(-9, -5, 999997));
        near.zero();
        Camera camera = new Camera(640, 480);
        camera.setLocation(new Vector3f(-7, -1, 1000001));
        ViewPort view = new ViewPort("world", camera);
        assertNull(view.getSdfGiLighting());
        view.setSdfGiLighting(gi);
        Shader shader = new Shader();
        NullRenderer renderer = new NullRenderer();
        renderer.initialize();
        view.getSdfGiLighting().bind(renderer, shader, camera, null, 13);
        FloatBuffer wraps = shader.getUniform("m_SdfGiWraps").getMultiData();
        assertEquals(15, wraps.get(0), 0);
        assertEquals(13, wraps.get(1), 0);
        assertEquals(1, wraps.get(2), 0);
        assertEquals(7, wraps.get(3), 0);
        FloatBuffer grids = shader.getUniform("m_SdfGiGrids").getMultiData();
        assertEquals(-1.5f, grids.get(0), 0);
        assertEquals(-0.5f, grids.get(2), 0);
        assertEquals(2, grids.get(3), 0);
        assertEquals(1, grids.get(7), 0);
        assertEquals(2, shader.getUniform("m_SdfGiCount").getValue());
        assertEquals(15, shader.getUniform("m_SdfGiMetadata").getValue());
        assertEquals(0f, shader.getUniform("m_SdfGiTraceRadius").getValue());
        gi.setCascadeCenter(camera.getLocation(), 69.140625f);
        gi.bind(renderer, shader, camera, null, 13);
        assertEquals(69.140625f, shader.getUniform("m_SdfGiTraceRadius").getValue());
        gi.setCascadeCenter(null);
        gi.bind(renderer, shader, camera, null, 13);
        assertEquals(0f, shader.getUniform("m_SdfGiTraceRadius").getValue());
        view.setSdfGiLighting(null);
        assertNull(view.getSdfGiLighting());
    }

    @Test
    public void resourceAndGainFallbacks() {
        SdfGiLighting gi = field(1f, new Vector3f());
        assertFalse(gi.enabled(15, false));
        assertTrue(gi.enabled(16, false));
        assertFalse(gi.enabled(22, true));
        assertTrue(gi.enabled(23, true));
        assertFalse(field(0f, new Vector3f()).enabled(32, false));
        assertFalse(gi.useHalf(32, false));
        assertTrue(half(0).useHalf(18, false));
        assertFalse(half(0).useHalf(17, false));
        assertFalse(half(0).useHalf(24, true));
        assertTrue(half(0).useHalf(25, true));
        assertFalse(half(1).useHalf(32, false));
    }

    private static SdfGiLighting half(int debug) {
        return new SdfGiLighting(texture(512, 1), texture(512, 1), texture(64, 1),
                new Vector3f[]{new Vector3f()}, 1f, 1f, 0.1f, debug, true);
    }

    private static class TrackingRenderer extends NullRenderer {
        int width;
        int height;
        int halfPasses;
        boolean sdfGiGBuffer;
        boolean sdfGiLighting;
        boolean halfLighting;
        boolean fastLighting;
        int probeMode;

        @Override
        public void setViewPort(int x, int y, int width, int height) {
            this.width = width;
            this.height = height;
        }

        @Override
        public void prepareShader(Shader shader) {
            for (Shader.ShaderSource source : shader.getSources()) {
                if (source.getType() != Shader.ShaderType.Fragment) {
                    continue;
                }
                boolean enabled = source.getDefines().contains("#define DEFERRED_SDF_GI");
                if (source.getName().endsWith("SdfGiHalf.frag")) {
                    halfPasses++;
                    assertFalse(source.getDefines().contains("#define DEFERRED_SDF_GI_FAST"));
                    assertEquals(33, width);
                    assertEquals(25, height);
                } else if (source.getName().endsWith("Tiled/Lighting.frag")) {
                    sdfGiLighting = enabled;
                    halfLighting = source.getDefines().contains("#define DEFERRED_SDF_GI_HALF");
                    fastLighting = source.getDefines().contains("#define DEFERRED_SDF_GI_FAST");
                    if (source.getDefines().contains("#define DEFERRED_SDF_GI_PROBES")) {
                        probeMode = (int) shader.getUniform("m_SdfGiProbeMode").getValue();
                        assertEquals(0, shader.getUniform("m_SdfGiDebug").getValue());
                    } else {
                        probeMode = 0;
                    }
                    assertEquals(65, width);
                    assertEquals(49, height);
                } else if (source.getName().endsWith("PBRLighting.frag")) {
                    sdfGiGBuffer = enabled;
                }
            }
        }
    }

    @Test
    public void frameGraphRestoresFullExtentAndMaterialAfterSwitches() {
        TrackingRenderer renderer = new TrackingRenderer();
        renderer.initialize();
        RenderManager manager = new RenderManager(renderer);
        ViewPort view = manager.createMainView("sdfgi", new Camera(65, 49));
        view.setClearFlags(true, true, true);
        DesktopAssetManager assets = new DesktopAssetManager(true);
        DeferredPipeline pipeline = new DeferredPipeline(assets);
        pipeline.setLightCullingMode(LightCullingMode.None);
        pipeline.initialize(manager, view);
        Geometry geometry = new Geometry("receiver", new Box(1f, 1f, 1f));
        Material material = new Material(assets, "Common/MatDefs/Light/PBRLighting.j3md");
        geometry.setMaterial(material);
        geometry.updateGeometricState();
        try {
            view.setSdfGiLighting(half(0));
            for (int units : new int[]{18, 16, 15, 18}) {
                renderer.getLimits().put(Limits.FragmentTextureUnits, units);
                view.getQueue().getOpaqueQueue().add(geometry);
                pipeline.render(view.getQueue());
                assertEquals(1, pipeline.getDeferredGeometryCount());
                assertEquals(units >= 16, renderer.sdfGiGBuffer);
                assertEquals(units >= 16, renderer.sdfGiLighting);
                assertEquals(units >= 18, renderer.halfLighting);
            }
            for (boolean fast : new boolean[]{true, false}) {
                for (SdfGiLighting gi : new SdfGiLighting[]{field(1f, new Vector3f()), half(0)}) {
                    gi.setFastReconstruction(fast);
                    view.setSdfGiLighting(gi);
                    view.getQueue().getOpaqueQueue().add(geometry);
                    pipeline.render(view.getQueue());
                    assertEquals(fast, renderer.fastLighting);
                    assertEquals(gi.isHalfResolution(), renderer.halfLighting);
                }
            }
            for (int mode = 5; mode <= 7; mode++) {
                SdfGiLighting debug = half(mode);
                debug.setFastReconstruction(true);
                view.setSdfGiLighting(debug);
                view.getQueue().getOpaqueQueue().add(geometry);
                pipeline.render(view.getQueue());
                assertEquals(mode, renderer.probeMode);
                assertFalse(renderer.fastLighting);
                assertFalse(renderer.halfLighting);
            }
            view.setSdfGiLighting(null);
            view.getQueue().getOpaqueQueue().add(geometry);
            pipeline.render(view.getQueue());
            assertFalse(renderer.sdfGiGBuffer);
            assertFalse(renderer.sdfGiLighting);
            assertEquals(0, renderer.probeMode);
            assertEquals(4, renderer.halfPasses);
            assertNull(material.getParam(MaterialParams.DEFERRED_SDF_GI));
        } finally {
            pipeline.cleanup();
        }
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsUnknownVisualization() {
        half(8);
    }

    @Test
    public void acceptsSkyMomentsBesideRelocationWithoutAddingASampler() {
        Texture2D metadata = new Texture2D(128, 2 * 64, Image.Format.RGBA16F);
        SdfGiLighting gi = new SdfGiLighting(texture(512, 2), texture(512, 2), metadata,
                new Vector3f[]{new Vector3f(), new Vector3f()}, 1f, 1f, 0f, 0);
        Shader shader = new Shader();
        NullRenderer renderer = new NullRenderer();
        renderer.initialize();
        gi.bind(renderer, shader, new Camera(64, 64), null, 5);
        assertEquals(7, shader.getUniform("m_SdfGiMetadata").getValue());
        assertEquals(2, shader.getUniform("m_SdfGiCount").getValue());
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsIncompleteSkyMomentStrip() {
        Texture2D partial = new Texture2D(127, 64, Image.Format.RGBA16F);
        new SdfGiLighting(texture(512, 1), texture(512, 1), partial,
                new Vector3f[]{new Vector3f()}, 1f, 1f, 0f, 0);
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsMismatchedMetadataAtlas() {
        new SdfGiLighting(texture(512, 1), texture(512, 1), texture(64, 2),
                new Vector3f[]{new Vector3f()}, 1f, 1f, 0f, 0);
    }

    @Test
    public void lightingReceiversKeepForwardAndGBufferSwitchesSeparate() {
        DesktopAssetManager assets = new DesktopAssetManager(true);
        TrackingRenderer renderer = new TrackingRenderer();
        renderer.initialize();
        renderer.getLimits().put(Limits.FragmentTextureUnits, 16);
        RenderManager manager = new RenderManager(renderer);
        Geometry geometry = new Geometry("receiver", new Box(1f, 1f, 1f));
        geometry.updateGeometricState();
        SdfGiLighting field = half(1);
        for (String name : new String[]{"Lighting", "PBRLighting"}) {
            Material material = new Material(assets, "Common/MatDefs/Light/" + name + ".j3md");
            geometry.setMaterial(material);
            var definition = material.getMaterialDef();
            for (var technique : definition.getTechniqueDefs(TechniqueDef.DEFAULT_TECHNIQUE_NAME)) {
                assertEquals("FORWARD_SDF_GI", technique.getShaderParamDefine(MaterialParams.FORWARD_SDF_GI));
                assertNull(technique.getShaderParamDefine(MaterialParams.DEFERRED_SDF_GI));
            }
            var gbuffer = definition.getTechniqueDefs(TechniqueDef.G_BUFFER).get(0);
            assertEquals("DEFERRED_SDF_GI", gbuffer.getShaderParamDefine(MaterialParams.DEFERRED_SDF_GI));
            assertNull(gbuffer.getShaderParamDefine(MaterialParams.FORWARD_SDF_GI));
            assertTrue(SdfGiLighting.accepts(geometry, new DeferredBatch()));
            assertTrue(field.acceptsForward(geometry, manager, geometry.getWorldLightList()));
            geometry.setResidentProbeLightmap(texture(1, 1));
            assertFalse(field.acceptsForward(geometry, manager, null));
            assertFalse(SdfGiLighting.accepts(geometry, new DeferredBatch()));
            geometry.setResidentProbeLightmap(null);
            geometry.setMobility(Mobility.Dynamic);
            material.setBoolean("GiEnabled", true);
            material.setTexture("GiIrradiance", texture(1, 1));
            material.setTexture("GiMoments", texture(1, 1));
            assertFalse(field.acceptsForward(geometry, manager, null));
            geometry.setMobility(Mobility.Static);
            assertTrue(field.acceptsForward(geometry, manager, null));
            renderer.getLimits().put(Limits.FragmentTextureUnits, 7);
            assertFalse(field.acceptsForward(geometry, manager, null));
            renderer.getLimits().put(Limits.FragmentTextureUnits, 16);
            if (name.equals("Lighting")) {
                material.setBoolean("VertexLighting", true);
                assertFalse(SdfGiLighting.accepts(geometry, new DeferredBatch()));
            }
        }
    }

    @Test
    public void sharedPbrMaterialKeepsBakedAndUncoveredReceiversSeparate() {
        DesktopAssetManager assets = new DesktopAssetManager(true);
        Material pbr = new Material(assets, "Common/MatDefs/Light/PBRLighting.j3md");
        var technique = pbr.getMaterialDef().getTechniqueDefs(TechniqueDef.G_BUFFER).get(0);
        assertEquals("DEFERRED_SDF_GI", technique.getShaderParamDefine(MaterialParams.DEFERRED_SDF_GI));
        Geometry geometry = new Geometry("receiver", new Box(1f, 1f, 1f));
        geometry.setMaterial(pbr);
        geometry.updateGeometricState();
        DeferredBatch batch = new DeferredBatch();
        assertTrue(SdfGiLighting.accepts(geometry, batch));
        geometry.setResidentProbeLightmap(texture(1, 1));
        assertFalse(SdfGiLighting.accepts(geometry, batch));
        geometry.setResidentProbeLightmap(null);
        geometry.setMobility(Mobility.Dynamic);
        assertTrue(SdfGiLighting.accepts(geometry, batch));
        pbr.setBoolean("GiEnabled", true);
        pbr.setTexture("GiIrradiance", texture(1, 1));
        pbr.setTexture("GiMoments", texture(1, 1));
        assertFalse(SdfGiLighting.accepts(geometry, batch));
        geometry.setMobility(Mobility.Static);
        assertTrue(SdfGiLighting.accepts(geometry, batch));
        EnvironmentLight sky = new EnvironmentLight();
        sky.setReady(true);
        geometry.addLight(sky);
        geometry.updateGeometricState();
        assertTrue(SdfGiLighting.accepts(geometry, batch));
        assertSame(sky, batch.sdfGiSky);
        batch.sdfGiSky = new EnvironmentLight();
        assertFalse(SdfGiLighting.accepts(geometry, batch));
        batch.reset();
        assertNull(batch.sdfGiSky);
        assertNull(pbr.getParam(MaterialParams.DEFERRED_SDF_GI));
        geometry.setMaterial(new Material(assets, "Common/MatDefs/Misc/Unshaded.j3md"));
        assertFalse(SdfGiLighting.accepts(geometry, batch));
    }

    @Test
    public void lightingVariantCoexistsWithAllBakedGiAndCustomModelDefines() {
        DesktopAssetManager assets = new DesktopAssetManager(true);
        DeferredResources resources = new DeferredResources(assets, new NullRenderer());
        ShadingModelRegistry models = new ShadingModelRegistry();
        models.register(91, "vec4 deferredSurfaceModel91() { return getGBuffer3(); }");
        try {
            Shader normal = resources.lightingShader(true, models, true, true, true, true, true, true);
            Shader combined = resources.lightingShader(true, models, true, true, true, true, true, true, true, false);
            assertNotSame(normal, combined);
            assertSame(normal, resources.lightingShader(true, models, true, true, true, true, true, true, false, false));
            for (Shader.ShaderSource source : combined.getSources()) {
                if (source.getType() == Shader.ShaderType.Fragment) {
                    assertTrue(source.getDefines().contains("#define DEFERRED_SDF_GI"));
                    assertTrue(source.getDefines().contains("#define DEFERRED_GI_HALF"));
                    assertTrue(source.getSource().contains("vec4 sdfGiCell("));
                    assertTrue(source.getSource().contains("return deferredSurfaceModel91();"));
                    return;
                }
            }
            fail("Missing deferred fragment shader");
        } finally {
            resources.cleanup();
        }
    }
}
