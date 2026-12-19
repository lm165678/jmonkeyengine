/* Copyright (c) 2026 jMonkeyEngine. All rights reserved. */
package com.jme3.environment.sky;

import com.jme3.asset.DesktopAssetManager;
import com.jme3.material.Material;
import com.jme3.renderer.*;
import com.jme3.scene.Geometry;
import com.jme3.scene.Node;
import com.jme3.light.DirectionalLight;
import com.jme3.math.ColorRGBA;
import com.jme3.math.Vector3f;
import com.jme3.texture.Texture2D;
import com.jme3.texture.TextureCubeMap;
import com.jme3.texture.Image;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import com.jme3.scene.shape.Sphere;
import java.lang.reflect.Proxy;
import java.util.EnumSet;
import java.util.EnumMap;
import org.junit.Test;
import static org.junit.Assert.*;

public class SkyControlTest {
    @Test
    public void environmentCreationDefaultsDependOnSourceWithoutResettingAuthoredValues() {
        DesktopAssetManager assets = assets();
        for (SkySettings.Mode mode : SkySettings.Mode.values()) {
            SkySettings settings = new SkySettings();
            settings.setMode(mode);
            com.jme3.scene.Spatial sky = com.jme3.util.SkyFactory.createSky(assets, settings);
            com.jme3.light.EnvironmentLight light = sky.getControl(
                    com.jme3.environment.EnvironmentLightControl.class).getLight();
            assertEquals(mode == SkySettings.Mode.Texture ? 0.65f : 1f, light.getIntensity(), 0f);
            light.setIntensity(0.31f);
            settings.setMode(SkySettings.Mode.SolidColor);
            sky.getControl(SkyControl.class).applySettings();
            assertEquals(0.31f, light.getIntensity(), 0f);
        }
        TextureCubeMap texture = new TextureCubeMap(1, 1, Image.Format.RGBA8);
        com.jme3.scene.Spatial legacy = com.jme3.util.SkyFactory.createSky(
                assets, texture, com.jme3.util.SkyFactory.EnvMapType.CubeMap);
        assertEquals(0.65f, legacy.getControl(com.jme3.environment.SkyLightControl.class)
                .getLight().getIntensity(), 0f);
    }

    private static DesktopAssetManager assets() {
        DesktopAssetManager assets = new DesktopAssetManager(false);
        assets.registerLocator("/", com.jme3.asset.plugins.ClasspathLocator.class);
        assets.registerLoader(com.jme3.material.plugins.J3MLoader.class, "j3md");
        assets.registerLoader(com.jme3.shader.plugins.GLSLLoader.class, "vert", "frag", "glsllib");
        return assets;
    }

    @Test
    public void releasingOneSharedViewportCannotRestorePhysicalModeAfterAnAuthoringModeChange() throws Exception {
        DesktopAssetManager assets = assets();
        EnumSet<Caps> caps = EnumSet.of(Caps.OpenGL30, Caps.GLSL100, Caps.GLSL150,
                Caps.HalfFloatTexture, Caps.HalfFloatTextureFilter, Caps.HalfFloatColorBufferRGBA);
        Renderer renderer = (Renderer) Proxy.newProxyInstance(Renderer.class.getClassLoader(),
                new Class[]{Renderer.class}, (proxy, method, args) -> {
                    if (method.getName().equals("getCaps")) {
                        return caps;
                    }
                    if (method.getName().equals("getShaderUniformBindings")) {
                        return ((com.jme3.shader.Shader) args[0]).getBoundUniformsView();
                    }
                    if (method.getName().equals("getLimits")) {
                        return new EnumMap<Limits, Integer>(Limits.class);
                    }
                    if (method.getReturnType() == boolean.class) {
                        return false;
                    }
                    if (method.getReturnType() == int.class) {
                        return 0;
                    }
                    return null;
                });
        RenderManager manager = new RenderManager(renderer);
        SkyControl control = new SkyControl(assets);
        new Geometry("sky", new Sphere(4, 4, 10)).addControl(control);
        control.getSettings().setMode(SkySettings.Mode.PhysicalAtmosphere);
        AtmosphereSettings air = control.getSettings().getAtmosphere();
        air.setTransmittanceWidth(4);
        air.setTransmittanceHeight(4);
        air.setMultiScatteringSize(2);
        air.setMultiScatteringSamples(2);
        air.setScatteringSamples(2);
        air.setSkyViewWidth(4);
        air.setSkyViewHeight(4);
        ViewPort first = new ViewPort("first", new Camera(8, 8));
        ViewPort second = new ViewPort("second", new Camera(8, 8));
        first.setEnvironmentCapture(true);
        second.setEnvironmentCapture(true);
        try (SkyRenderer skies = new SkyRenderer(assets)) {
            skies.prepare(manager, first, control);
            try (com.jme3.renderer.framegraph.FrameGraph graph = new com.jme3.renderer.framegraph.FrameGraph()) {
                long deadline = System.nanoTime() + 5_000_000_000L;
                while (skies.appendLutPasses(graph, first) == null) {
                    if (System.nanoTime() > deadline) {
                        fail("Optical generation did not complete");
                    }
                    Thread.sleep(1);
                }
                graph.execute(manager, first);
            }
            assertTrue(skies.isReady(first));
            skies.prepare(manager, second, control);
            try (com.jme3.renderer.framegraph.FrameGraph graph = new com.jme3.renderer.framegraph.FrameGraph()) {
                skies.appendLutPasses(graph, second);
                graph.execute(manager, second);
            }
            assertTrue(skies.isReady(second));
            control.getSettings().setMode(SkySettings.Mode.Procedural);
            control.applySettings();
            skies.release(first);
            assertFalse((Boolean) control.getSkyMaterial().getParam("Physical").getValue());
            assertFalse(skies.isPhysical(second));
            assertFalse(skies.isReady(second));
            try (com.jme3.renderer.framegraph.FrameGraph graph = new com.jme3.renderer.framegraph.FrameGraph()) {
                assertNull(skies.appendAerialPerspectivePass(graph, second));
            }
        }
    }

    @Test
    public void materialDeclarationsAndModeSwitchingCreateNoLights() {
        DesktopAssetManager assets = assets();
        new Material(assets, "Common/MatDefs/Sky/Lut.j3md");
        new Material(assets, "Common/MatDefs/Sky/AerialPerspective.j3md");
        SkyControl control = new SkyControl(assets);
        Geometry geometry = new Geometry("sky", new Sphere(4, 4, 10));
        geometry.addControl(control);
        Material material = control.getSkyMaterial();
        assertTrue((Boolean) material.getParam("Solid").getValue());
        control.getSettings().setMode(SkySettings.Mode.Procedural);
        control.applySettings();
        assertFalse((Boolean) material.getParam("Solid").getValue());
        control.getSettings().setMode(SkySettings.Mode.SolidColor);
        control.applySettings();
        assertTrue((Boolean) material.getParam("Solid").getValue());
        assertEquals(0, geometry.getLocalLightList().size());
        assertEquals(1, geometry.getNumControls());
    }

    private static Texture2D face() {
        return new Texture2D(new Image(Image.Format.RGBA8, 1, 1,
                BufferUtils.createByteBuffer(4), ColorSpace.Linear));
    }

    @Test
    public void intermediateEditorTextureLayoutsFallBackAndRecoverWithoutRenderExceptions() {
        SkyControl control = new SkyControl(assets());
        Geometry geometry = new Geometry("sky", new Sphere(4, 4, 10));
        geometry.addControl(control);
        SkySettings settings = control.getSettings();
        settings.setMode(SkySettings.Mode.Texture);
        control.applySettings();
        assertNotNull(control.getFallbackReason());
        assertTrue((Boolean) control.getSkyMaterial().getParam("Solid").getValue());
        settings.setTexture(face());
        control.applySettings();
        assertNull(control.getFallbackReason());
        settings.setTextureMode(SkySettings.TextureMode.CubeMap);
        control.applySettings();
        assertNotNull(control.getFallbackReason());
        settings.setTexture(new TextureCubeMap(1, 1, Image.Format.RGBA8));
        control.applySettings();
        assertNull(control.getFallbackReason());
        settings.setTextureMode(SkySettings.TextureMode.SixFaces);
        settings.setPositiveX(new Texture2D(2, 1, Image.Format.RGBA8));
        control.applySettings();
        assertNotNull(control.getFallbackReason());
        settings.setPositiveX(face());
        settings.setNegativeX(face());
        settings.setPositiveY(face());
        settings.setNegativeY(face());
        settings.setPositiveZ(face());
        settings.setNegativeZ(face());
        control.applySettings();
        assertNull(control.getFallbackReason());
        assertTrue((Boolean) control.getSkyMaterial().getParam("Textured").getValue());
        assertEquals(0, geometry.getLocalLightList().size());
    }

    @Test
    public void unsupportedPhysicalModeUsesAnalyticMaterialAndNoGraphWork() {
        DesktopAssetManager assets = assets();
        Renderer renderer = (Renderer) Proxy.newProxyInstance(Renderer.class.getClassLoader(),
                new Class[]{Renderer.class}, (proxy, method, args) -> {
                    if (method.getName().equals("getCaps")) {
                        return EnumSet.noneOf(Caps.class);
                    }
                    if (method.getName().equals("getLimits")) {
                        return new EnumMap<Limits, Integer>(Limits.class);
                    }
                    if (method.getReturnType() == boolean.class) {
                        return false;
                    }
                    return null;
                });
        RenderManager manager = new RenderManager(renderer);
        ViewPort viewport = new ViewPort("sky", new Camera(32, 32));
        SkyControl control = new SkyControl(assets);
        Geometry geometry = new Geometry("sky", new Sphere(4, 4, 10));
        geometry.addControl(control);
        control.getSettings().setMode(SkySettings.Mode.PhysicalAtmosphere);
        try (SkyRenderer skies = new SkyRenderer(assets);
                com.jme3.renderer.framegraph.FrameGraph graph = new com.jme3.renderer.framegraph.FrameGraph()) {
            assertFalse(skies.prepare(manager, viewport, control));
            assertFalse(skies.isPhysical(viewport));
            assertFalse((Boolean) control.getSkyMaterial().getParam("Physical").getValue());
            assertNull(skies.appendLutPasses(graph, viewport));
            assertNull(skies.appendAerialPerspectivePass(graph, viewport));
        }
        assertEquals(0, geometry.getLocalLightList().size());
    }

    @Test
    public void automaticSunTracksLiveLightWithoutChangingAuthoringAndClearsRemovedSource() {
        Node root = new Node("scene");
        Geometry geometry = new Geometry("sky", new Sphere(4, 4, 10));
        SkyControl control = new SkyControl(assets());
        control.getSettings().setMode(SkySettings.Mode.Procedural);
        geometry.addControl(control);
        root.attachChild(geometry);
        DirectionalLight sun = new DirectionalLight();
        sun.setDirection(new Vector3f(1, -1, 0).normalizeLocal());
        sun.setColor(new ColorRGBA(1, 0.6f, 0.2f, 1));
        sun.setIntensity(3);
        root.addLight(sun);
        root.updateGeometricState();
        Vector3f authored = control.getSettings().getAtmosphere().getSunDirection().clone();
        AtmosphereSettings effective = control.getEffectiveAtmosphere();
        assertEquals(sun.getDirection().negate(), effective.getSunDirection());
        assertEquals(3, effective.getSunIntensity(), 0);
        assertEquals(authored, control.getSettings().getAtmosphere().getSunDirection());
        long revision = control.getSettings().getRevision();
        long optical = effective.getOpticalRevision();
        sun.setDirection(new Vector3f(0, -1, 0));
        effective = control.getEffectiveAtmosphere();
        assertNotEquals(revision, control.getSettings().getRevision());
        assertEquals(optical, effective.getOpticalRevision());
        assertEquals(0, Vector3f.UNIT_Y.distanceSquared(effective.getSunDirection()), 0);
        SkyControl privateCopy = new SkyControl(assets(), control.getSettings().clone());
        assertEquals(effective.getSunDirection(), privateCopy.getEffectiveAtmosphere().getSunDirection());
        root.removeLight(sun);
        root.updateGeometricState();
        assertEquals(authored, control.getEffectiveAtmosphere().getSunDirection());
        assertNull(control.getSettings().getResolvedSunLight());
    }

    @Test
    public void manualAndExplicitSunSelectionHonorScopeAndEnabledState() {
        Node root = new Node("scene");
        Geometry geometry = new Geometry("sky", new Sphere(4, 4, 10));
        SkyControl control = new SkyControl(assets());
        control.getSettings().setMode(SkySettings.Mode.PhysicalAtmosphere);
        geometry.addControl(control);
        root.attachChild(geometry);
        DirectionalLight first = new DirectionalLight(new Vector3f(1, -1, 0).normalizeLocal());
        DirectionalLight second = new DirectionalLight(new Vector3f(0, -1, 1).normalizeLocal());
        root.addLight(first);
        root.addLight(second);
        root.updateGeometricState();
        control.getSettings().setSunMode(SkySettings.SunMode.DirectionalLight);
        control.getSettings().setSunLight(second);
        assertEquals(second.getDirection().negate(), control.getEffectiveAtmosphere().getSunDirection());
        second.setEnabled(false);
        assertEquals(control.getSettings().getAtmosphere().getSunDirection(), control.getEffectiveAtmosphere().getSunDirection());
        control.getSettings().setSunMode(SkySettings.SunMode.Automatic);
        assertEquals(first.getDirection().negate(), control.getEffectiveAtmosphere().getSunDirection());
        control.getSettings().setSunMode(SkySettings.SunMode.Manual);
        assertEquals(control.getSettings().getAtmosphere().getSunDirection(), control.getEffectiveAtmosphere().getSunDirection());
        control.getSettings().setSunMode(SkySettings.SunMode.DirectionalLight);
        control.getSettings().setSunLight(new DirectionalLight(Vector3f.UNIT_X));
        assertEquals(control.getSettings().getAtmosphere().getSunDirection(), control.getEffectiveAtmosphere().getSunDirection());
    }
}
