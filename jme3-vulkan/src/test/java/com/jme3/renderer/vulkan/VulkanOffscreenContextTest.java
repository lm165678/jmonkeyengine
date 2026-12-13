/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.vulkan;

import com.jme3.renderer.Renderer;
import com.jme3.system.AppSettings;
import com.jme3.system.NullRenderer;
import com.jme3.system.SystemListener;
import com.jme3.texture.FrameBuffer;
import com.jme3.util.BufferAllocatorFactory;
import com.jme3.util.LWJGLBufferAllocator;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(10)
class VulkanOffscreenContextTest {
    @Test
    void onlyExplicitHostSetupSelectsTheAllocatorAndHonorsAnExistingChoice() {
        String key = BufferAllocatorFactory.PROPERTY_BUFFER_ALLOCATOR_IMPLEMENTATION;
        String previous = System.clearProperty(key);
        try {
            new VulkanOffscreenContext();
            assertNull(System.getProperty(key));
            new VulkanOffscreenContext(true);
            assertNull(System.getProperty(key));
            VulkanOffscreenContext.configureBufferAllocator();
            assertEquals(LWJGLBufferAllocator.class.getName(), System.getProperty(key));
            System.setProperty(key, "example.CustomAllocator");
            VulkanOffscreenContext.configureBufferAllocator();
            new VulkanOffscreenContext();
            assertEquals("example.CustomAllocator", System.getProperty(key));
        } finally {
            if (previous == null) {
                System.clearProperty(key);
            } else {
                System.setProperty(key, previous);
            }
        }
    }

    @Test
    void captureRejectsForeignRendererBeforeNativeAccess() {
        assertThrows(IllegalStateException.class,
                () -> VulkanOffscreenContext.synchronizeForCapture(new NullRenderer()));
    }

    @Test
    void initializationFailureReleasesWaiterAndCleansRenderer() {
        FakeBackend backend = new FakeBackend();
        VulkanOffscreenContext context = new VulkanOffscreenContext(() -> backend);
        IllegalArgumentException problem = new IllegalArgumentException("initialize");
        Listener listener = new Listener() {
            @Override
            public void initialize() {
                assertTrue(context.isCreated());
                throw problem;
            }
        };
        context.setSystemListener(listener);
        IllegalStateException failure = assertThrows(IllegalStateException.class, () -> context.create(true));
        assertSame(problem, failure.getCause());
        assertSame(problem, listener.failure.get());
        assertEquals(1, listener.destroyed.get());
        assertEquals(1, backend.cleaned.get());
        assertFalse(context.isCreated());
        assertNull(context.getRenderer());
        context.destroy(true);
    }

    @Test
    void factoryFailureAndUnsupportedModesDoNotStartApplication() {
        AtomicInteger allocations = new AtomicInteger();
        VulkanOffscreenContext context = new VulkanOffscreenContext(() -> {
            allocations.incrementAndGet();
            throw new IllegalStateException("No device");
        });
        Listener listener = new Listener();
        context.setSystemListener(listener);
        context.getSettings().setRgiBypass(false);
        assertThrows(IllegalStateException.class, () -> context.create(true));
        assertEquals(0, allocations.get());
        context.getSettings().setRgiBypass(true);
        context.getSettings().setHdrDisplayOutput(true);
        assertThrows(IllegalStateException.class, () -> context.create(true));
        assertEquals(0, allocations.get());
        context.getSettings().setHdrDisplayOutput(false);
        assertThrows(IllegalStateException.class, () -> context.create(true));
        assertEquals(1, allocations.get());
        assertEquals(0, listener.destroyed.get());
    }

    @Test
    void callbackShutdownDoesNotJoinItselfAndContextCanBeRecreated() throws Exception {
        List<FakeBackend> backends = new ArrayList<>();
        VulkanOffscreenContext context = new VulkanOffscreenContext(() -> {
            FakeBackend backend = new FakeBackend();
            backends.add(backend);
            return backend;
        });
        for (int run = 0; run < 2; run++) {
            CountDownLatch updated = new CountDownLatch(1);
            Listener listener = new Listener() {
                @Override
                public void update() {
                    context.destroy(true);
                    updated.countDown();
                }
            };
            context.setSystemListener(listener);
            context.create(true);
            assertTrue(updated.await(5, TimeUnit.SECONDS));
            context.destroy(true);
            assertNull(listener.failure.get());
            assertEquals(1, listener.destroyed.get());
            assertEquals(1, backends.get(run).posted.get());
            assertEquals(1, backends.get(run).cleaned.get());
        }
        assertEquals(2, backends.size());
    }

    @Test
    void resizeRetainsDeviceAndNotifiesBeforeNextUpdate() throws Exception {
        FakeBackend backend = new FakeBackend();
        VulkanOffscreenContext context = new VulkanOffscreenContext(() -> backend);
        context.getSettings().setResolution(640, 480);
        CountDownLatch finished = new CountDownLatch(1);
        List<String> events = new ArrayList<>();
        Listener listener = new Listener() {
            int frame;

            @Override
            public void reshape(int width, int height, int physicalWidth, int physicalHeight) {
                assertEquals(width, physicalWidth);
                assertEquals(height, physicalHeight);
                events.add("resize:" + width + ":" + height);
            }

            @Override
            @SuppressWarnings("deprecation")
            public void reshape(int width, int height) {
                events.add("legacy:" + width + ":" + height);
            }

            @Override
            public void update() {
                if (frame++ == 0) {
                    context.getSettings().setResolution(320, 180);
                    context.getSettings().setSamples(4);
                    context.restart();
                } else {
                    assertEquals(320, context.getFramebufferWidth());
                    assertEquals(180, context.getFramebufferHeight());
                    assertSame(backend.renderer, context.getRenderer());
                    assertEquals(4, backend.targets.get(1).getSamples());
                    context.destroy(true);
                    finished.countDown();
                }
            }
        };
        context.setSystemListener(listener);
        context.create(true);
        assertTrue(finished.await(5, TimeUnit.SECONDS));
        context.destroy(true);
        assertNull(listener.failure.get());
        assertEquals(List.of("resize:640:480", "legacy:640:480", "resize:320:180", "legacy:320:180"), events);
        assertEquals(2, backend.targets.size());
        assertEquals(List.of(backend.targets.get(0)), backend.deleted);
        assertEquals(1, backend.cleaned.get());
    }

    @Test
    void callbackFailurePreservesPrimaryErrorAndStillCleansBackend() {
        FakeBackend backend = new FakeBackend();
        VulkanOffscreenContext context = new VulkanOffscreenContext(() -> backend);
        AssertionError problem = new AssertionError("update");
        Listener listener = new Listener() {
            @Override
            public void update() {
                throw problem;
            }

            @Override
            public void destroy() {
                throw new IllegalArgumentException("destroy");
            }
        };
        context.setSystemListener(listener);
        context.create(true);
        // Wait for the callback, rather than requesting shutdown before it runs.
        assertTrue(await(listener.errorReported));
        context.destroy(true);
        assertSame(problem, listener.failure.get());
        assertEquals("destroy", problem.getSuppressed()[0].getMessage());
        assertEquals(1, backend.cleaned.get());
    }

    @Test
    void externalStopWakesFrameLimiterAndSettingsAreCopied() {
        FakeBackend backend = new FakeBackend();
        VulkanOffscreenContext context = new VulkanOffscreenContext(() -> backend);
        AppSettings settings = new AppSettings(true);
        settings.setFrameRate(1);
        settings.setResolution(96, 64);
        context.setSettings(settings);
        settings.setResolution(1, 1);
        Listener listener = new Listener();
        context.setSystemListener(listener);
        context.create(true);
        assertEquals(96, context.getFramebufferWidth());
        context.destroy(true);
        assertEquals(1, backend.cleaned.get());
        assertNull(listener.failure.get());
        assertEquals(0, context.getFramebufferWidth());
    }

    private static boolean await(CountDownLatch latch) {
        try {
            return latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new AssertionError(failure);
        }
    }

    private static class Listener implements SystemListener {
        final AtomicInteger destroyed = new AtomicInteger();
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final CountDownLatch errorReported = new CountDownLatch(1);

        @Override
        public void initialize() {
        }

        @Override
        public void update() {
        }

        @Override
        public void requestClose(boolean esc) {
        }

        @Override
        public void gainFocus() {
        }

        @Override
        public void loseFocus() {
        }

        @Override
        public void handleError(String message, Throwable problem) {
            failure.set(problem);
            errorReported.countDown();
        }

        @Override
        public void destroy() {
            destroyed.incrementAndGet();
        }
    }

    private static final class FakeBackend implements VulkanOffscreenContext.Backend {
        final AtomicInteger cleaned = new AtomicInteger();
        final AtomicInteger posted = new AtomicInteger();
        final List<FrameBuffer> targets = new ArrayList<>();
        final List<FrameBuffer> deleted = new ArrayList<>();
        final Renderer renderer = new NullRenderer() {
            @Override
            public void cleanup() {
                cleaned.incrementAndGet();
            }

            @Override
            public void postFrame() {
                posted.incrementAndGet();
            }

            @Override
            public void deleteFrameBuffer(FrameBuffer target) {
                deleted.add(target);
            }
        };

        @Override
        public Renderer renderer() {
            return renderer;
        }

        @Override
        public void setDefaultTarget(FrameBuffer target) {
            targets.add(target);
        }
    }
}
