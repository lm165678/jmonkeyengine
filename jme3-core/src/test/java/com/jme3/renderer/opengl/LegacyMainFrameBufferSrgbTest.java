/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 *
 * * Redistributions of source code must retain the above copyright notice,
 *   this list of conditions and the following disclaimer.
 *
 * * Redistributions in binary form must reproduce the above copyright notice,
 *   this list of conditions and the following disclaimer in the documentation
 *   and/or other materials provided with the distribution.
 *
 * * Neither the name of 'jMonkeyEngine' nor the names of its contributors may
 *   be used to endorse or promote products derived from this software without
 *   specific prior written permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS"
 * AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE
 * IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE
 * ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR CONTRIBUTORS BE
 * LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR
 * CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF
 * SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS
 * INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN
 * CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE)
 * ARISING IN ANY WAY OUT OF THE USE OF THIS SOFTWARE, EVEN IF ADVISED OF THE
 * POSSIBILITY OF SUCH DAMAGE.
 */
package com.jme3.renderer.opengl;

import com.jme3.renderer.Caps;
import com.jme3.renderer.rgi.RGICommandList;
import com.jme3.scene.Mesh;
import com.jme3.scene.VertexBuffer;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.util.BufferUtils;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LegacyMainFrameBufferSrgbTest {
    @Test
    void clearDrawAndFinallyRestoreFollowRecordedMainOutputState() {
        Mock gl = new Mock();
        try (LegacyIndirectRecordingTest.Fixture f = new LegacyIndirectRecordingTest.Fixture(true, gl)) {
            publish(f, true, true, 2);
            int calls = gl.nativeCalls;
            RGICommandList list = f.begin();
            boolean previous = f.renderer.isMainFrameBufferSrgb();
            f.renderer.setMainFrameBufferSrgb(false);
            f.renderer.clearBuffers(true, false, false);
            draw(f);
            f.renderer.setMainFrameBufferSrgb(previous);
            f.renderer.clearBuffers(true, false, false);
            draw(f);
            f.backend.end();
            assertEquals(calls, gl.nativeCalls, "Producer state never queries or modifies GL");
            assertTrue(f.renderer.isMainFrameBufferSrgb());
            f.execute(list);
            assertEquals(List.of("clear:main:false", "draw:main:false", "clear:main:true", "draw:main:true"), gl.operations);
            assertTrue(f.driver.RGIIsMainFrameBufferSrgb());
        }
    }

    @Test
    void mainSetterWhileOffscreenDoesNotOverrideTheFramebufferConversion() {
        Mock gl = new Mock();
        try (LegacyIndirectRecordingTest.Fixture f = new LegacyIndirectRecordingTest.Fixture(true, gl)) {
            publish(f, true, false, 2);
            FrameBuffer offscreen = new FrameBuffer(8, 8, 1);
            offscreen.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.RGBA8));
            offscreen.setSrgb(false);
            RGICommandList list = f.begin();
            f.renderer.setFrameBuffer(offscreen);
            f.renderer.setMainFrameBufferSrgb(true);
            assertTrue(f.renderer.isMainFrameBufferSrgb());
            f.renderer.clearBuffers(true, false, false);
            draw(f);
            f.renderer.setFrameBuffer(null);
            f.renderer.clearBuffers(true, false, false);
            draw(f);
            f.backend.end();
            f.execute(list);
            assertEquals(List.of("clear:offscreen:false", "draw:offscreen:false", "clear:main:true", "draw:main:true"), gl.operations);
            assertFalse(offscreen.isSrgb());
            assertEquals(-1, offscreen.getId());
        }
    }

    @Test
    void publishedInitialStateIsReplayedAndReplacementEpochReseedsProducer() {
        Mock gl = new Mock();
        try (LegacyIndirectRecordingTest.Fixture f = new LegacyIndirectRecordingTest.Fixture(true, gl)) {
            publish(f, true, true, 2);
            RGICommandList first = f.begin();
            f.renderer.clearBuffers(true, false, false);
            f.backend.end();
            // Device-side presentation may temporarily change state after capture.
            f.driver.RGISetMainFrameBufferSrgb(false);
            assertTrue(f.renderer.isMainFrameBufferSrgb());
            f.execute(first);
            assertEquals(List.of("clear:main:true"), gl.operations);

            publish(f, true, false, 3);
            assertFalse(f.renderer.isMainFrameBufferSrgb());
            RGICommandList second = f.begin();
            f.renderer.clearBuffers(true, false, false);
            f.backend.end();
            f.driver.RGISetMainFrameBufferSrgb(true);
            f.execute(second);
            assertEquals(List.of("clear:main:true", "clear:main:false"), gl.operations);
        }
    }

    @Test
    void unsupportedHardwareKeepsEffectiveStateFalse() {
        Mock gl = new Mock();
        try (LegacyIndirectRecordingTest.Fixture f = new LegacyIndirectRecordingTest.Fixture(true, gl)) {
            publish(f, false, false, 2);
            RGICommandList list = f.begin();
            f.renderer.setMainFrameBufferSrgb(true);
            assertFalse(f.renderer.isMainFrameBufferSrgb());
            f.renderer.clearBuffers(true, false, false);
            f.backend.end();
            f.execute(list);
            assertEquals(List.of("clear:main:false"), gl.operations);
            assertFalse(f.driver.RGIIsMainFrameBufferSrgb());
        }
    }

    @Test
    void cancelRestoresFrozenBatchInitialStateWithoutTouchingDevice() {
        Mock gl = new Mock();
        try (LegacyIndirectRecordingTest.Fixture f = new LegacyIndirectRecordingTest.Fixture(true, gl)) {
            publish(f, true, true, 2);
            int calls = gl.nativeCalls;
            RGICommandList list = f.begin();
            f.renderer.setMainFrameBufferSrgb(false);
            f.backend.cancel();
            assertTrue(f.renderer.isMainFrameBufferSrgb());
            assertTrue(f.driver.RGIIsMainFrameBufferSrgb());
            assertEquals(calls, gl.nativeCalls);
            assertEquals(RGICommandList.State.EMPTY, list.getState());
            assertThrows(IllegalStateException.class, f::begin,
                    "Existing cancelled history cannot silently continue");
        }
    }

    @Test
    void cancelledReadbackContinuationKeepsAlreadyExecutedPrefixState() {
        Mock gl = new Mock();
        try (LegacyIndirectRecordingTest.Fixture f = new LegacyIndirectRecordingTest.Fixture(true, gl)) {
            publish(f, true, false, 2);
            f.backend.setReadbackHost(f::execute);
            ByteBuffer result = BufferUtils.createByteBuffer(40 * 30 * 4);
            try {
                f.begin();
                f.renderer.setMainFrameBufferSrgb(true);
                f.renderer.readFrameBuffer(null, result);
                assertTrue(f.driver.RGIIsMainFrameBufferSrgb());
                f.renderer.setMainFrameBufferSrgb(false);
                f.backend.cancel();
                assertTrue(f.renderer.isMainFrameBufferSrgb());
                assertTrue(f.driver.RGIIsMainFrameBufferSrgb());
            } finally {
                BufferUtils.destroyDirectBuffer(result);
            }
        }
    }

    @Test
    void retiredEpochIsRejectedBeforeAnyNativeStateChange() {
        Mock gl = new Mock();
        try (LegacyIndirectRecordingTest.Fixture f = new LegacyIndirectRecordingTest.Fixture(true, gl)) {
            LegacyRenderTargets.Output output = publish(f, true, false, 2);
            RGICommandList list = f.begin();
            f.renderer.setMainFrameBufferSrgb(true);
            f.backend.end();
            f.playback.retireCallerOwnedOutput(output);
            assertThrows(IllegalStateException.class, () -> f.execute(list));
            assertFalse(f.driver.RGIIsMainFrameBufferSrgb());
            assertFalse(gl.hardwareSrgb);
            // Failed tracked execution quarantines the generation even before a
            // native operation; recover it using the existing context-loss path.
            f.driver.RGIResetGLObjects();
        }
    }

    @Test
    void stateQueriesAndUpdatesStayOnProducer() throws InterruptedException {
        Mock gl = new Mock();
        try (LegacyIndirectRecordingTest.Fixture f = new LegacyIndirectRecordingTest.Fixture(true, gl)) {
            publish(f, true, false, 2);
            assertThrows(IllegalStateException.class, () -> f.renderer.setMainFrameBufferSrgb(true));
            AtomicReference<Throwable> failure = new AtomicReference<>();
            Thread worker = new Thread(() -> {
                try {
                    f.renderer.isMainFrameBufferSrgb();
                } catch (Throwable problem) {
                    failure.set(problem);
                }
            });
            worker.start();
            worker.join(5000);
            assertFalse(worker.isAlive());
            assertInstanceOf(IllegalStateException.class, failure.get());
        }
    }

    private static LegacyRenderTargets.Output publish(LegacyIndirectRecordingTest.Fixture f,
            boolean supported, boolean initial, long epoch) {
        for (Caps cap : new Caps[]{Caps.Srgb, Caps.SrgbWriteControl}) {
            if (supported) {
                f.driver.RGIGetCaps().add(cap);
                f.backend.RGIGetCaps().add(cap);
            } else {
                f.driver.RGIGetCaps().remove(cap);
                f.backend.RGIGetCaps().remove(cap);
            }
        }
        f.driver.RGIGetCaps().add(Caps.FrameBuffer);
        f.backend.RGIGetCaps().add(Caps.FrameBuffer);
        f.driver.RGISetMainFrameBufferSrgb(initial);
        LegacyRenderTargets.Output output = f.playback.declareCallerOwnedOutput(null, 40, 30, epoch);
        f.backend.setOutputTarget(output);
        return output;
    }

    private static void draw(LegacyIndirectRecordingTest.Fixture f) {
        f.graphics();
        Mesh mesh = new Mesh();
        mesh.setBuffer(VertexBuffer.Type.Position, 3, new float[]{0, 0, 0, 1, 0, 0, 0, 1, 0});
        f.renderer.renderMesh(mesh, 0, 1, null);
    }

    private static final class Mock extends LegacyIndirectRecordingTest.Mock {
        final List<String> operations = new ArrayList<>();
        boolean hardwareSrgb;
        int framebuffer;

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            switch (method.getName()) {
                case "glEnable":
                case "glDisable":
                    if ((Integer) args[0] == GLExt.GL_FRAMEBUFFER_SRGB_EXT) {
                        hardwareSrgb = method.getName().equals("glEnable");
                    }
                    break;
                case "glBindFramebufferEXT":
                    framebuffer = (Integer) args[1];
                    break;
                case "glClear":
                    operations.add("clear:" + target() + ":" + hardwareSrgb);
                    break;
                case "glDrawArrays":
                    operations.add("draw:" + target() + ":" + hardwareSrgb);
                    break;
                default:
                    break;
            }
            return super.invoke(proxy, method, args);
        }

        private String target() {
            return framebuffer == 0 ? "main" : "offscreen";
        }
    }
}
