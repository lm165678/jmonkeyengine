/* Copyright (c) 2009-2026 jMonkeyEngine. Licensed under the BSD 3-Clause license. */
package com.jme3.renderer.rgi;

import com.jme3.texture.FrameBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RGIPresentControllerTest {
    private static final class Driver implements RGIPresentDriver {
        final List<String> calls = new ArrayList<>();
        boolean visible = true;
        int interval = 1;
        RuntimeException idleFailure;
        RuntimeException closeFailure;
        boolean recordRestoration;

        @Override
        public int getSyncInterval() {
            return interval;
        }

        @Override
        public FrameBuffer getSourceFrameBuffer() {
            return null;
        }

        @Override
        public <T> T getNativeAccess(Class<T> type) {
            return type == Driver.class ? type.cast(this) : null;
        }

        @Override
        public boolean present(int syncInterval) {
            calls.add("present:" + syncInterval);
            return visible;
        }

        @Override
        public void awaitIdle() {
            calls.add("idle");
            if (idleFailure != null) {
                throw idleFailure;
            }
        }

        @Override
        public void customPresentDetached() {
            if (recordRestoration) {
                calls.add("restore");
            }
        }

        @Override
        public void advanceBackbuffer() {
            calls.add("advance");
        }

        @Override
        public void close() {
            calls.add("close");
            if (closeFailure != null) {
                throw closeFailure;
            }
        }
    }

    private static RGIPresent.Surface surface(long generation) {
        return new RGIPresent.Surface(RGIPresent.Backend.OPENGL, 320, 240,
                RGIPresent.ColorEncoding.SRGB, generation);
    }

    @Test
    void failedDetachStillRestoresNativeOwnership() {
        Driver driver = new Driver();
        driver.recordRestoration = true;
        RGIPresentController output = new RGIPresentController(driver, surface(0));
        output.setCustomPresent(new RGICustomPresent() {
            @Override
            public Action present(RGIPresent.Frame frame) {
                return Action.HANDLED;
            }

            @Override
            public void detached() {
                throw new IllegalStateException("Provider detach failed");
            }
        });
        assertThrows(IllegalStateException.class, () -> output.setCustomPresent(null));
        assertNull(output.getCustomPresent());
        assertEquals(RGIPresent.Outcome.NATIVE_PRESENTED, output.present());
        assertEquals(List.of("idle", "idle", "restore", "present:1"), driver.calls);
    }

    @Test
    void closePreservesDrainFailureAndStillReleasesHost() {
        Driver driver = new Driver();
        RGIPresentController output = new RGIPresentController(driver, surface(0));
        output.setCustomPresent(frame -> RGICustomPresent.Action.HANDLED);
        driver.idleFailure = new IllegalStateException("GPU drain failed");
        driver.closeFailure = new IllegalStateException("Native close failed");
        RuntimeException problem = assertThrows(RuntimeException.class, output::close);
        assertSame(driver.idleFailure, problem);
        assertArrayEquals(new Throwable[] {driver.closeFailure}, problem.getSuppressed());
        assertEquals(List.of("idle", "idle", "close"), driver.calls);
        output.close();
    }

    @Test
    void ordinaryFramesOnlyInvokeNativePresentAndRespectSkipping() {
        Driver driver = new Driver();
        RGIPresentController output = new RGIPresentController(driver, surface(0));
        assertEquals(RGIPresent.Outcome.NATIVE_PRESENTED, output.present());
        assertEquals(RGIPresent.Outcome.NATIVE_PRESENTED, output.present());
        driver.visible = false;
        assertEquals(RGIPresent.Outcome.SKIPPED, output.present());
        assertEquals(List.of("present:1", "present:1", "present:1"), driver.calls);
    }

    @Test
    void providerCanAdjustOneFrameThenRestoreDefaultWithoutDuplicatingSwaps() {
        Driver driver = new Driver();
        RGIPresentController output = new RGIPresentController(driver, surface(0));
        output.setCustomPresent(frame -> {
            assertSame(driver, frame.getNativeAccess(Driver.class));
            assertNull(frame.getNativeAccess(String.class));
            assertEquals(1, frame.getRenderedFrameNumber());
            frame.setSyncInterval(0);
            return RGICustomPresent.Action.NATIVE;
        });
        output.present();
        output.setCustomPresent(null);
        output.present();
        assertEquals(List.of("idle", "present:0", "idle", "present:1"), driver.calls);
    }

    @Test
    void handledFrameDoesNotPresentNativelyAndAdvancesOnlyOnRequest() {
        Driver driver = new Driver();
        RGIPresentController output = new RGIPresentController(driver, surface(0));
        output.setCustomPresent(new RGICustomPresent() {
            @Override
            public Action present(RGIPresent.Frame frame) {
                return Action.HANDLED;
            }

            @Override
            public boolean needsBackbufferAdvance() {
                return true;
            }

            @Override
            public void afterPresent(RGIPresent.Frame frame, RGIPresent.Outcome outcome) {
                assertEquals(RGIPresent.Outcome.CUSTOM_HANDLED, outcome);
                driver.calls.add("after");
            }
        });
        output.present();
        assertEquals(List.of("idle", "advance", "after"), driver.calls);
    }

    @Test
    void surfaceReplacementOrdersQuiescenceAndCallbacks() {
        Driver driver = new Driver();
        RGIPresentController output = new RGIPresentController(driver, surface(0));
        output.setCustomPresent(new RGICustomPresent() {
            @Override
            public void attached(RGIPresent endpoint) {
                assertSame(driver, endpoint.getNativeAccess(Driver.class));
                assertThrows(IllegalStateException.class, () -> endpoint.setCustomPresent(null));
                driver.calls.add("attach");
            }

            @Override
            public void beforeSurfaceChange(RGIPresent.Surface previous) {
                driver.calls.add("before:" + previous.generation);
            }

            @Override
            public void surfaceChanged(RGIPresent.Surface current) {
                driver.calls.add("surface:" + current.generation);
            }

            @Override
            public Action present(RGIPresent.Frame frame) {
                return Action.NATIVE;
            }

            @Override
            public void detached() {
                driver.calls.add("detach");
            }
        });
        output.surfaceChanging();
        assertThrows(IllegalStateException.class, output::present);
        assertThrows(IllegalArgumentException.class, () -> output.surfaceChanged(surface(0)));
        output.surfaceChanged(surface(1));
        output.close();
        output.close();
        assertEquals(List.of("idle", "attach", "surface:0", "idle", "before:0",
                "surface:1", "idle", "detach", "close"), driver.calls);
    }

    @Test
    void failedAttachReleasesProviderAndKeepsNativeDefault() {
        Driver driver = new Driver();
        RGIPresentController output = new RGIPresentController(driver, surface(0));
        assertThrows(IllegalArgumentException.class, () -> output.setCustomPresent(new RGICustomPresent() {
            @Override
            public void attached(RGIPresent endpoint) {
                throw new IllegalArgumentException("Unsupported provider");
            }

            @Override
            public Action present(RGIPresent.Frame frame) {
                fail("Failed provider must not be installed");
                return Action.HANDLED;
            }

            @Override
            public void detached() {
                driver.calls.add("failed-detach");
            }
        }));
        assertNull(output.getCustomPresent());
        output.present();
        assertEquals(List.of("idle", "failed-detach", "present:1"), driver.calls);
    }

    @Test
    void frameCannotBeReenteredReconfiguredOrUsedAfterCallback() {
        Driver driver = new Driver();
        RGIPresentController output = new RGIPresentController(driver, surface(0));
        AtomicReference<RGIPresent.Frame> borrowed = new AtomicReference<>();
        output.setCustomPresent(frame -> {
            borrowed.set(frame);
            assertThrows(IllegalStateException.class, output::present);
            assertThrows(IllegalStateException.class, () -> output.setCustomPresent(null));
            assertThrows(IllegalArgumentException.class, () -> frame.setSyncInterval(-1));
            return RGICustomPresent.Action.NATIVE;
        });
        output.present();
        assertThrows(IllegalStateException.class, () -> borrowed.get().getNativeAccess(Driver.class));
        assertThrows(IllegalStateException.class, () -> borrowed.get().getSurface());
    }

    @Test
    void crossThreadAccessRejectsWithoutNativeCalls() throws Exception {
        Driver driver = new Driver();
        RGIPresentController output = new RGIPresentController(driver, surface(0));
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread thread = new Thread(() -> {
            try {
                output.present();
            } catch (Throwable expected) {
                failure.set(expected);
            }
        });
        thread.start();
        thread.join();
        assertInstanceOf(IllegalStateException.class, failure.get());
        assertTrue(driver.calls.isEmpty());
    }
}
