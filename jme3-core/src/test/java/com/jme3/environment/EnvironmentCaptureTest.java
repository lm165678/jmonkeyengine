package com.jme3.environment;

import com.jme3.asset.DesktopAssetManager;
import com.jme3.asset.plugins.ClasspathLocator;
import com.jme3.environment.sky.SkyControl;
import com.jme3.environment.sky.SkySettings;
import com.jme3.light.DirectionalLight;
import com.jme3.light.EnvironmentLight;
import com.jme3.light.SkyLight;
import com.jme3.material.Material;
import com.jme3.material.plugins.J3MLoader;
import com.jme3.math.ColorRGBA;
import com.jme3.renderer.Camera;
import com.jme3.renderer.ViewPort;
import com.jme3.scene.Geometry;
import com.jme3.scene.Node;
import com.jme3.scene.Spatial;
import com.jme3.texture.Image;
import com.jme3.texture.Texture2D;
import com.jme3.texture.TextureCubeMap;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import com.jme3.util.SkyFactory;
import com.jme3.system.JmeSystem;
import com.jme3.system.MockJmeSystemDelegate;
import com.jme3.system.NullRenderer;
import org.junit.BeforeClass;
import org.junit.Test;
import static org.junit.Assert.*;

public class EnvironmentCaptureTest {
    @BeforeClass
    public static void initializeResourceDelegate() {
        JmeSystem.setSystemDelegate(new MockJmeSystemDelegate());
    }

    @Test
    public void onlyPrivateCapturesOfLinkedSkiesExcludeTheSolarDisk() {
        DesktopAssetManager assets = assets();
        for (SkySettings.Mode mode : new SkySettings.Mode[]{
                SkySettings.Mode.Procedural, SkySettings.Mode.PhysicalAtmosphere}) {
            Node root = new Node();
            DirectionalLight sun = new DirectionalLight();
            root.addLight(sun);
            SkySettings settings = new SkySettings();
            settings.setMode(mode);
            Geometry visible = (Geometry) SkyFactory.createSky(assets, settings, true);
            root.attachChild(visible);
            root.updateLogicalState(0f);
            root.updateGeometricState();
            root.updateLogicalState(0f);
            EnvironmentLight light = visible.getControl(EnvironmentLightControl.class).getLight();
            light.setReady(true);
            assertSame(sun, settings.getResolvedSunLight());
            for (boolean diffuse : new boolean[]{false, true}) {
                try (EnvironmentCapture capture = EnvironmentCapture.create(root, assets, diffuse)) {
                    ViewPort viewport = view();
                    capture.apply(viewport);
                    Geometry sky = (Geometry) viewport.getEnvironmentBackground();
                    assertEquals(Boolean.TRUE, sky.getMaterial().getParamValue("ExcludeSunDisk"));
                    assertEquals(Boolean.FALSE, visible.getMaterial().getParamValue("ExcludeSunDisk"));
                }
            }
            settings.setSunMode(SkySettings.SunMode.Manual);
            try (EnvironmentCapture capture = EnvironmentCapture.create(root, assets, false)) {
                ViewPort viewport = view();
                capture.apply(viewport);
                Geometry sky = (Geometry) viewport.getEnvironmentBackground();
                assertEquals(Boolean.FALSE, sky.getMaterial().getParamValue("ExcludeSunDisk"));
            }
        }
    }

    @Test
    public void independentBackgroundScalesReflectionsAndGiExactlyOnce() {
        DesktopAssetManager assets = assets();
        Node root = new Node();
        SkySettings visibleSettings = new SkySettings();
        visibleSettings.setColor(ColorRGBA.Red);
        Spatial visible = SkyFactory.createSky(assets, visibleSettings, false);
        root.attachChild(visible);
        Material originalMaterial = ((Geometry) visible).getMaterial();
        SkySettings custom = new SkySettings();
        custom.setColor(ColorRGBA.Blue);
        custom.setIntensity(2f);
        EnvironmentLight light = new EnvironmentLight();
        light.setCustomSource(custom);
        light.setSourceMode(EnvironmentLight.SourceMode.Custom);
        light.setIntensity(0.25f);
        light.setReady(true);
        root.addLight(light);
        ViewPort view = view();
        try (EnvironmentCapture capture = EnvironmentCapture.create(root, assets, false)) {
            capture.apply(view);
            assertTrue(view.isEnvironmentCapture());
            assertTrue(view.hasEnvironmentBackgroundOverride());
            SkySettings reflected = view.getEnvironmentBackground().getControl(SkyControl.class).getSettings();
            assertNotSame(custom, reflected);
            assertEquals(0.5f, reflected.getIntensity(), 0f);
            assertEquals(ColorRGBA.Blue, reflected.getColor());
        }
        try (EnvironmentCapture capture = EnvironmentCapture.create(root, assets, true)) {
            capture.apply(view);
            SkySettings diffuse = view.getEnvironmentBackground().getControl(SkyControl.class).getSettings();
            assertSame(custom, diffuse);
            assertEquals(2f, diffuse.getIntensity(), 0f);
            assertEquals(0.25f, capture.getDiffuseScale(), 0f);
        }
        assertEquals(2f, custom.getIntensity(), 0f);
        assertSame(originalMaterial, ((Geometry) visible).getMaterial());
        assertEquals(ColorRGBA.Red, visibleSettings.getColor());
        assertEquals(1, root.getQuantity());
        assertSame(light, root.getLocalLightList().get(0));
    }

    @Test
    public void offDisabledAndIncompleteNewSourcesExplicitlyCaptureBlack() {
        for (int mode = 0; mode < 3; mode++) {
            Node root = new Node();
            EnvironmentLight light = new EnvironmentLight();
            light.setReady(true);
            root.addLight(light);
            if (mode == 0) {
                light.setSourceMode(EnvironmentLight.SourceMode.Off);
            } else if (mode == 1) {
                light.setEnabled(false);
            } else {
                light.setSourceMode(EnvironmentLight.SourceMode.Custom);
            }
            ViewPort view = view();
            try (EnvironmentCapture capture = EnvironmentCapture.create(root, null, false)) {
                capture.apply(view);
                assertTrue(view.hasEnvironmentBackgroundOverride());
                assertNull(view.getEnvironmentBackground());
                assertEquals(ColorRGBA.Black, view.getBackgroundColor());
                assertEquals(0f, capture.getDiffuseScale(), 0f);
            }
            assertSame(light, root.getLocalLightList().get(0));
        }
    }

    @Test
    public void invalidTextureLayoutsNeverCaptureTheVisibleColorFallback() {
        Texture2D face = new Texture2D(new Image(Image.Format.RGBA8, 1, 1,
                BufferUtils.createByteBuffer(4), ColorSpace.Linear));
        SkySettings wrongHdri = new SkySettings();
        wrongHdri.setMode(SkySettings.Mode.Texture);
        wrongHdri.setTexture(new TextureCubeMap(face.getImage()));
        SkySettings wrongCube = new SkySettings();
        wrongCube.setMode(SkySettings.Mode.Texture);
        wrongCube.setTextureMode(SkySettings.TextureMode.CubeMap);
        wrongCube.setTexture(face);
        SkySettings mismatchedFaces = new SkySettings();
        mismatchedFaces.setMode(SkySettings.Mode.Texture);
        mismatchedFaces.setTextureMode(SkySettings.TextureMode.SixFaces);
        mismatchedFaces.setPositiveX(face);
        mismatchedFaces.setNegativeX(face);
        mismatchedFaces.setPositiveY(face);
        mismatchedFaces.setNegativeY(face);
        mismatchedFaces.setPositiveZ(face);
        mismatchedFaces.setNegativeZ(new Texture2D(new Image(Image.Format.RGBA8, 2, 2,
                BufferUtils.createByteBuffer(16), ColorSpace.Linear)));
        SkySettings unreadableFaces = mismatchedFaces.clone();
        unreadableFaces.setNegativeZ(new Texture2D(new Image(Image.Format.RGBA8, 1, 1,
                (java.nio.ByteBuffer) null, ColorSpace.Linear)));
        for (SkySettings invalid : new SkySettings[]{wrongHdri, wrongCube, mismatchedFaces, unreadableFaces}) {
            Node root = new Node();
            Node owner = new Node();
            EnvironmentLightControl control = new EnvironmentLightControl(assets());
            owner.addControl(control);
            root.attachChild(owner);
            control.getLight().setCustomSource(invalid);
            control.getLight().setSourceMode(EnvironmentLight.SourceMode.Custom);
            control.getLight().setReady(true);
            owner.updateLogicalState(0f);
            assertFalse(control.getLight().isReady());
            // Invalid layouts return before accessing a renderer or allocating a baker.
            control.render(null, null);
            for (boolean diffuse : new boolean[]{false, true}) {
                ViewPort view = view();
                try (EnvironmentCapture capture = EnvironmentCapture.create(root, null, diffuse)) {
                    capture.apply(view);
                    assertTrue(view.hasEnvironmentBackgroundOverride());
                    assertNull(view.getEnvironmentBackground());
                    assertEquals(0f, capture.getDiffuseScale(), 0f);
                }
            }
        }
    }

    @Test
    public void legacyAndSourceOnlySkiesRetainTheirExistingBackground() {
        Node legacy = new Node();
        SkyLight old = new SkyLight();
        old.setIntensity(0.7f);
        old.setReady(true);
        legacy.addLight(old);
        ViewPort view = view();
        view.setBackgroundColor(ColorRGBA.Pink);
        try (EnvironmentCapture capture = EnvironmentCapture.create(legacy, null, false)) {
            capture.apply(view);
            assertFalse(view.hasEnvironmentBackgroundOverride());
            assertEquals(ColorRGBA.Pink, view.getBackgroundColor());
            assertEquals(0.7f, capture.getDiffuseScale(), 0f);
            capture.requireReady(null, view);
        }
        Spatial sky = SkyFactory.createSky(assets(), new SkySettings(), false);
        try (EnvironmentCapture capture = EnvironmentCapture.create(sky, null, false)) {
            capture.apply(view);
            assertFalse(view.hasEnvironmentBackgroundOverride());
            assertEquals(1f, capture.getDiffuseScale(), 0f);
            capture.requireReady(null, view);
        }
    }

    @Test
    public void displayOnlyWorldSkyIsNotAnImplicitEnvironmentSource() {
        Node world = new Node();
        Spatial sky = SkyFactory.createSky(assets(), new SkySettings(), false);
        world.attachChild(sky);
        for (boolean diffuse : new boolean[]{false, true}) {
            ViewPort view = view();
            try (EnvironmentCapture capture = EnvironmentCapture.create(world, null, diffuse)) {
                capture.apply(view);
                assertTrue(view.hasEnvironmentBackgroundOverride());
                assertNull(view.getEnvironmentBackground());
                assertEquals(0f, capture.getDiffuseScale(), 0f);
                capture.requireReady(null, view);
            }
        }
        assertEquals(1, world.getQuantity());
        assertSame(sky, world.getChild(0));
        sky.removeFromParent();
        try (EnvironmentCapture source = EnvironmentCapture.create(sky, null, false)) {
            ViewPort view = view();
            source.apply(view);
            assertFalse(view.hasEnvironmentBackgroundOverride());
            assertEquals(1f, source.getDiffuseScale(), 0f);
        }
    }

    @Test
    public void coldPhysicalGiFailsBeforeCreatingAColorBackground() {
        Node root = new Node();
        EnvironmentLight light = new EnvironmentLight();
        SkySettings settings = new SkySettings();
        settings.setMode(SkySettings.Mode.PhysicalAtmosphere);
        light.setCustomSource(settings);
        light.setSourceMode(EnvironmentLight.SourceMode.Custom);
        root.addLight(light);
        try {
            EnvironmentCapture.create(root, null, true);
            fail("Cold physical GI must not publish a procedural fallback");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("not ready for GI"));
        }
    }

    @Test
    public void coldConfiguredOrdinaryEnvironmentCannotSilentlyBakeZeroGi() {
        for (SkySettings.Mode mode : new SkySettings.Mode[]{SkySettings.Mode.SolidColor,
                SkySettings.Mode.Texture, SkySettings.Mode.Procedural}) {
            Node root = new Node();
            EnvironmentLight light = new EnvironmentLight();
            SkySettings source = new SkySettings();
            source.setMode(mode);
            if (mode == SkySettings.Mode.Texture) {
                source.setTexture(new Texture2D(new Image(Image.Format.RGBA8, 1, 1,
                        BufferUtils.createByteBuffer(4), ColorSpace.Linear)));
            }
            light.setCustomSource(source);
            light.setSourceMode(EnvironmentLight.SourceMode.Custom);
            root.addLight(light);
            try {
                EnvironmentCapture.create(root, null, true);
                fail("Configured environment must be captured before GI baking");
            } catch (IllegalStateException expected) {
                assertTrue(expected.getMessage().contains("not ready for GI"));
            }
        }
    }

    @Test
    public void pairedSceneResolvesItsOwnCaptureAssets() {
        DesktopAssetManager assets = assets();
        Node root = new Node();
        Spatial sky = SkyFactory.createSky(assets, new SkySettings(), true);
        root.attachChild(sky);
        EnvironmentLightControl control = sky.getControl(EnvironmentLightControl.class);
        control.getLight().setReady(true);
        ViewPort view = view();
        try (EnvironmentCapture capture = EnvironmentCapture.create(root, null, true)) {
            capture.apply(view);
            assertNotNull(view.getEnvironmentBackground());
            assertEquals(EnvironmentLight.DEFAULT_INTENSITY, capture.getDiffuseScale(), 0f);
        }
    }

    @Test
    public void physicalSourceOnlyCaptureRejectsAnUnpreparedRenderedView() {
        SkySettings settings = new SkySettings();
        settings.setMode(SkySettings.Mode.PhysicalAtmosphere);
        Spatial sky = SkyFactory.createSky(assets(), settings, false);
        com.jme3.renderer.RenderManager manager = new com.jme3.renderer.RenderManager(new NullRenderer()) {
            @Override
            public boolean isSkyReady(ViewPort view) {
                return false;
            }
        };
        ViewPort view = view();
        try (EnvironmentCapture capture = EnvironmentCapture.create(sky, null, false)) {
            capture.apply(view);
            try {
                capture.requireReady(manager, view);
                fail("Physical fallback must not be published as a completed environment capture");
            } catch (IllegalStateException expected) {
                assertTrue(expected.getMessage().contains("LUTs are not ready"));
            }
        }
    }

    @Test
    public void captureSrgbCopyDoesNotMutateOrRebindTheBorrowedSource() {
        DesktopAssetManager assets = assets();
        Image image = new Image(Image.Format.RGBA8, 1, 1,
                BufferUtils.createByteBuffer(new byte[]{64, 96, 127, (byte) 255}), ColorSpace.sRGB);
        Texture2D sourceTexture = new Texture2D(image);
        SkySettings settings = new SkySettings();
        settings.setMode(SkySettings.Mode.Texture);
        settings.setTexture(sourceTexture);
        EnvironmentLight light = new EnvironmentLight();
        light.setCustomSource(settings);
        light.setSourceMode(EnvironmentLight.SourceMode.Custom);
        light.setReady(true);
        Node root = new Node();
        root.addLight(light);
        ViewPort view = view();
        try (EnvironmentCapture capture = EnvironmentCapture.create(root, assets, false)) {
            capture.apply(view);
            Geometry background = (Geometry) view.getEnvironmentBackground();
            Image copied = background.getMaterial().getTextureParam("Texture").getTextureValue().getImage();
            assertNotSame(image, copied);
            assertEquals(ColorSpace.Linear, copied.getColorSpace());
            assertEquals(ColorSpace.sRGB, image.getColorSpace());
            background.updateLogicalState(0f);
            assertSame(copied, background.getMaterial().getTextureParam("Texture").getTextureValue().getImage());
        }
        assertSame(image, sourceTexture.getImage());
        assertEquals(ColorSpace.sRGB, image.getColorSpace());
    }

    private static DesktopAssetManager assets() {
        DesktopAssetManager assets = new DesktopAssetManager(false);
        assets.registerLocator("/", ClasspathLocator.class);
        assets.registerLoader(J3MLoader.class, "j3m", "j3md");
        return assets;
    }

    private static ViewPort view() {
        return new ViewPort("capture-test", new Camera(16, 16));
    }
}
