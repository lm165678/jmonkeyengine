/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.app.LegacyApplication;
import com.jme3.system.AppSettings;
import com.jme3.system.JmeContext;
import com.jme3.system.JmeDesktopSystem;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import static org.junit.jupiter.api.Assertions.*;

/** Peerless lifecycle checks. TestCanvas exercises actual native rendering. */
@Timeout(10)
class VulkanCanvasContextTest {
    @Test
    void onlyExplicitPanelHostsUseTheViewerContextAndRetainTheRequestedVersion() {
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(AppSettings.VULKAN_13);
        JmeDesktopSystem desktop = new JmeDesktopSystem();
        desktop.setLowPermissions(true);
        JmeContext ordinary = desktop.newContext(settings, JmeContext.Type.OffscreenSurface);
        assertEquals(VulkanOffscreenContext.class, ordinary.getClass());
        int version = settings.getVulkanApiVersion();
        settings.putInteger("VulkanApiVersion", version);
        settings.setCustomRenderer(VulkanPanelContext.class);
        JmeContext viewer = desktop.newContext(settings, JmeContext.Type.OffscreenSurface);
        assertInstanceOf(VulkanPanelContext.class, viewer);
        assertEquals(version, viewer.getSettings().getVulkanApiVersion());
        assertFalse(viewer.isCreated());
    }

    @Test
    void desktopSelectsAnUnmountedCanvasWithoutCreatingADisplay() {
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(AppSettings.VULKAN_13);
        JmeDesktopSystem desktop = new JmeDesktopSystem();
        // Context selection has no dependency on optional native physics.
        desktop.setLowPermissions(true);
        JmeContext context = desktop.newContext(settings, JmeContext.Type.Canvas);
        VulkanCanvasContext canvas = assertInstanceOf(VulkanCanvasContext.class, context);
        assertEquals(JmeContext.Type.Canvas, canvas.getType());
        assertEquals(AppSettings.VULKAN_13, canvas.getSettings().getRenderer());
        assertFalse(canvas.getCanvas().isDisplayable());
        assertFalse(canvas.isCreated());
        assertFalse(canvas.isRenderable());
        assertNull(canvas.getRGIPresent());
        assertNull(canvas.getRenderer());
        canvas.destroy(true);
    }

    @Test
    void cancellationBeforeMountDoesNotWaitForAWindowOrRunCallbacks() {
        VulkanCanvasContext context = new VulkanCanvasContext();
        context.getSettings().setRenderer(AppSettings.VULKAN_10);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        LegacyApplication listener = new LegacyApplication() {
            @Override
            public void initialize() {
                failure.set(new AssertionError("Cannot initialize before a peer exists"));
            }

            @Override
            public void destroy() {
                failure.set(new AssertionError("Cannot destroy an uninitialized listener"));
            }

            @Override
            public void handleError(String message, Throwable problem) {
                failure.set(problem);
            }
        };
        for (int attempt = 0; attempt < 2; attempt++) {
            context.setSystemListener(listener);
            context.create(false);
            context.create(true);
            context.destroy(true);
            assertNull(failure.get());
            assertFalse(context.isCreated());
            assertNull(context.getRGIPresent());
        }
    }
}
