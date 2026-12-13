package com.jme3.post;

import com.jme3.app.SceneServicesState;
import com.jme3.app.SimpleApplication;
import com.jme3.export.binary.BinaryExporter;
import com.jme3.export.binary.BinaryImporter;
import com.jme3.post.WorldSettings.SdrOutput;
import com.jme3.renderer.Camera;
import com.jme3.renderer.Renderer;
import com.jme3.renderer.ViewPort;
import com.jme3.scene.Node;
import com.jme3.system.AppSettings;
import com.jme3.system.NullRenderer;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public class WorldSettingsSdrOutputTest {
    @Test
    public void missingKeysFollowTheLiveApplicationIndependently() throws IOException {
        WorldSettings world = new WorldSettings();
        AppSettings settings = new AppSettings(true);
        assertSame(SdrOutput.APPLICATION, world.getSdrOutput());
        world.setPostProcessing(new FilterPostProcessor(null), Collections.emptyMap());
        assertSame(SdrOutput.APPLICATION, world.getSdrOutput());

        world.setPostProcessing(new FilterPostProcessor(null), Collections.singletonMap("ShaderSrgbOutput", 0d));
        SdrOutput output = world.getSdrOutput();
        settings.setShaderSrgbOutput(true);
        settings.setSrgbOutputDithering(true);
        assertFalse(output.isShaderSrgbOutput(settings));
        assertTrue(output.isSrgbOutputDithering(settings));
        settings.setSrgbOutputDithering(false);
        assertFalse(output.isSrgbOutputDithering(settings));

        world.setPostProcessing(new FilterPostProcessor(null), Collections.singletonMap("SrgbOutputDithering", 0d));
        settings.setSrgbOutputDithering(true);
        assertFalse(world.getSdrOutput().isSrgbOutputDithering(settings));
        assertTrue(world.getSdrOutput().isShaderSrgbOutput(settings));
        settings.setShaderSrgbOutput(false);
        assertFalse(world.getSdrOutput().isShaderSrgbOutput(settings));
    }

    @Test
    public void serializedPreferencesFollowWorldSelectionAndRestoreOnDetach() throws IOException {
        Map<String, Double> options = new HashMap<>();
        options.put("ShaderSrgbOutput", 1d);
        options.put("SrgbOutputDithering", 1d);
        Node scene = new Node("scene");
        WorldSettings world = new WorldSettings();
        world.setEnabled(false);
        world.setPostProcessing(new FilterPostProcessor(null), options);
        options.clear();
        scene.addControl(world);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        new BinaryExporter().save(scene, bytes);
        Node loaded = (Node) new BinaryImporter().load(new ByteArrayInputStream(bytes.toByteArray()));
        SdrOutput saved = loaded.getControl(WorldSettings.class).getSdrOutput();
        AppSettings settings = new AppSettings(true);
        settings.setShaderSrgbOutput(false);
        settings.setSrgbOutputDithering(false);
        assertTrue(saved.isShaderSrgbOutput(settings));
        assertTrue(saved.isSrgbOutputDithering(settings));

        TestApplication app = new TestApplication();
        SceneServicesState services = app.getSceneServices();
        services.initialize(app.getStateManager(), app);
        try {
            app.getRootNode().attachChild(loaded);
            services.update(0f);
            assertSame(saved, services.getSdrOutput());
            services.update(0f);
            assertSame(saved, services.getSdrOutput());

            Node other = new Node("higher priority");
            WorldSettings selected = new WorldSettings();
            selected.setPriority(10);
            selected.setEnabled(false);
            other.addControl(selected);
            app.getRootNode().attachChild(other);
            services.update(0f);
            assertSame(SdrOutput.APPLICATION, services.getSdrOutput());
            selected.setPostProcessing(new FilterPostProcessor(null),
                    Collections.singletonMap("SrgbOutputDithering", 1d));
            services.update(0f);
            assertTrue(services.getSdrOutput().isSrgbOutputDithering(settings));
            assertFalse(services.getSdrOutput().isShaderSrgbOutput(settings));
            other.removeFromParent();
            services.update(0f);
            assertSame(saved, services.getSdrOutput());
            services.setEnabled(false);
            assertSame(SdrOutput.APPLICATION, services.getSdrOutput());
            services.setEnabled(true);
            services.update(0f);
            assertSame(saved, services.getSdrOutput());
            loaded.removeFromParent();
            services.update(0f);
            assertSame(SdrOutput.APPLICATION, services.getSdrOutput());
            assertFalse(services.getSdrOutput().isSrgbOutputDithering(settings));
            assertFalse(services.getSdrOutput().isShaderSrgbOutput(settings));
            app.getRootNode().attachChild(loaded);
            services.update(0f);
        } finally {
            services.cleanup();
        }
        assertSame(SdrOutput.APPLICATION, services.getSdrOutput());
    }

    private static final class TestApplication extends SimpleApplication {
        private final Renderer noGpu = new NullRenderer();
        private final ViewPort mainView = new ViewPort("main", new Camera(16, 16));

        @Override
        public Renderer getRenderer() {
            return noGpu;
        }

        @Override
        public ViewPort getViewPort() {
            return mainView;
        }

        @Override
        public void simpleInitApp() {
        }
    }
}
