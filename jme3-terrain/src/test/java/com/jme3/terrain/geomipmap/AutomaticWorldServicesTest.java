package com.jme3.terrain.geomipmap;

import com.jme3.app.Application;
import com.jme3.app.state.AppStateManager;
import com.jme3.asset.DesktopAssetManager;
import com.jme3.renderer.Camera;
import com.jme3.scene.Node;
import com.jme3.scene.world.WorldNode;
import com.jme3.scene.world.WorldServicesState;
import com.jme3.scene.world.WorldStreamingState;
import java.lang.reflect.Proxy;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AutomaticWorldServicesTest {
    @Test
    void disablingBeforeFirstFrameDoesNotLeavePendingOwnedServices() {
        Fixture fixture = new Fixture();
        WorldNode world = new WorldNode("Early", 256);
        fixture.root.attachChild(world);
        assertNotNull(fixture.services.getStreaming(world));
        fixture.services.setEnabled(false);
        assertNull(fixture.services.getStreaming(world));
        fixture.tick();
        fixture.tick();
        assertNull(fixture.manager.getState(WorldStreamingState.idFor(world), WorldStreamingState.class));
        fixture.close();
    }

    @Test
    void discoversAndReleasesBothServicesWithoutManualSetup() {
        Fixture fixture = new Fixture();
        WorldNode world = new WorldNode("World", 256);
        assertNull(fixture.services.getStreaming(world));
        fixture.root.attachChild(world);
        fixture.tick();
        fixture.tick();
        WorldStreamingState streaming = fixture.services.getStreaming(world);
        assertNotNull(streaming);
        assertNotNull(fixture.services.getService(world, WorldTerrainState.class));
        assertSame(streaming, fixture.services.getStreaming(world));
        fixture.root.detachChild(world);
        fixture.tick();
        fixture.tick();
        assertNull(fixture.services.getStreaming(world));
        assertNull(fixture.manager.getState(WorldStreamingState.idFor(world), WorldStreamingState.class));
        fixture.close();
    }

    @Test
    void earlyQueryAndMultipleWorldsKeepIndependentConfiguration() {
        Fixture fixture = new Fixture();
        WorldNode first = new WorldNode("First", 128);
        WorldNode second = new WorldNode("Second", 512);
        fixture.root.attachChild(first);
        fixture.root.attachChild(second);
        WorldStreamingState a = fixture.services.getStreaming(first);
        WorldStreamingState b = fixture.services.getStreaming(second);
        assertNotNull(a);
        assertNotSame(a, b);
        a.selectCell(3, -2);
        fixture.tick();
        fixture.tick();
        assertNotNull(fixture.services.getService(first, WorldTerrainState.class));
        assertNotSame(fixture.services.getService(first, WorldTerrainState.class),
                fixture.services.getService(second, WorldTerrainState.class));
        fixture.services.setEnabled(false);
        fixture.tick();
        assertNull(fixture.services.getStreaming(first));
        fixture.services.setEnabled(true);
        fixture.tick();
        fixture.tick();
        assertNotSame(a, fixture.services.getStreaming(first));
        fixture.close();
    }

    @Test
    void manualPendingStreamRemainsOwnedByCaller() {
        Fixture fixture = new Fixture();
        WorldNode world = new WorldNode("Manual", 256);
        WorldStreamingState manual = new WorldStreamingState(world);
        manual.deselectRegions();
        fixture.manager.attach(manual);
        fixture.root.attachChild(world);
        assertSame(manual, fixture.services.getStreaming(world));
        fixture.tick();
        fixture.tick();
        assertNull(fixture.services.getService(world, WorldTerrainState.class));
        fixture.root.detachChild(world);
        fixture.tick();
        assertTrue(fixture.manager.hasState(manual));
        fixture.manager.detach(manual);
        fixture.close();
    }

    private static final class Fixture {
        final Node root = new Node("Scene");
        final DesktopAssetManager assets = new DesktopAssetManager(false);
        final Camera camera = new Camera(32, 32);
        final AppStateManager manager;
        final WorldServicesState services;

        Fixture() {
            AppStateManager[] holder = new AppStateManager[1];
            Application app = (Application) Proxy.newProxyInstance(Application.class.getClassLoader(),
                    new Class<?>[]{Application.class}, (proxy, method, arguments) -> {
                        if (method.getName().equals("getCamera")) {
                            return camera;
                        }
                        if (method.getName().equals("getAssetManager")) {
                            return assets;
                        }
                        if (method.getName().equals("getStateManager")) {
                            return holder[0];
                        }
                        return null;
                    });
            manager = new AppStateManager(app);
            holder[0] = manager;
            services = new WorldServicesState(root, manager);
            manager.attach(services);
        }

        void tick() {
            root.updateGeometricState();
            manager.update(.016f);
            root.updateLogicalState(.016f);
            root.updateGeometricState();
        }

        void close() {
            services.setEnabled(false);
            manager.update(.016f);
            manager.cleanup();
        }
    }
}
