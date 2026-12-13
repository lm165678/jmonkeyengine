/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 *
 * * Redistributions of source code must retain the above copyright notice,
 *   this list of conditions and the following disclaimer.
 * * Redistributions in binary form must reproduce the above copyright notice,
 *   this list of conditions and the following disclaimer in the documentation
 *   and/or other materials provided with the distribution.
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

import com.jme3.renderer.rgi.RGISampler;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class OpenGLSamplerBindingsTest {
    @Test
    void createsNativeStateForFiltersAndEveryAddressingMode() {
        MockGL mock = new MockGL();
        OpenGLSamplerBindings helper = new OpenGLSamplerBindings(mock.gl, 4);
        assertEquals(7, helper.create(new RGISampler.Descriptor()));
        assertEquals(Arrays.asList("gen:7", "param:7:10241:9728", "param:7:10240:9728",
                "param:7:10242:33071", "param:7:10243:33071"), mock.calls);
        mock.calls.clear();
        assertEquals(8, helper.create(new RGISampler.Descriptor(RGISampler.Filter.LINEAR,
                RGISampler.Filter.LINEAR, RGISampler.Wrap.REPEAT, RGISampler.Wrap.MIRRORED_REPEAT)));
        assertEquals(Arrays.asList("gen:8", "param:8:10241:9729", "param:8:10240:9729",
                "param:8:10242:10497", "param:8:10243:33648"), mock.calls);
    }

    @Test
    void bindsChangesAndRestoresOnlyTouchedUnits() {
        MockGL mock = new MockGL();
        OpenGLSamplerBindings helper = new OpenGLSamplerBindings(mock.gl, 4);
        int first = helper.create(new RGISampler.Descriptor());
        int second = helper.create(new RGISampler.Descriptor());
        mock.calls.clear();
        helper.bind(3, first);
        helper.bind(3, first);
        helper.bind(1, second);
        helper.bind(3, second);
        helper.clear();
        helper.clear();
        assertEquals(Arrays.asList("bind:3:7", "bind:1:8", "bind:3:8", "bind:1:0", "bind:3:0"), mock.calls);
    }

    @Test
    void partialClearFailureRetainsOnlyFailedUnitsForRetry() {
        MockGL mock = new MockGL();
        OpenGLSamplerBindings helper = new OpenGLSamplerBindings(mock.gl, 4);
        int sampler = helper.create(new RGISampler.Descriptor());
        helper.bind(0, sampler);
        helper.bind(1, sampler);
        helper.bind(2, sampler);
        mock.calls.clear();
        mock.failClearUnit = 1;
        assertThrows(IllegalStateException.class, helper::clear);
        assertEquals(Arrays.asList("bind:2:0", "bind:1:0", "bind:0:0"), mock.calls);
        mock.calls.clear();
        helper.clear();
        assertEquals(Arrays.asList("bind:1:0"), mock.calls);
    }

    @Test
    void failedBindStillRestoresNativeStateInFinally() {
        MockGL mock = new MockGL();
        OpenGLSamplerBindings helper = new OpenGLSamplerBindings(mock.gl, 4);
        int sampler = helper.create(new RGISampler.Descriptor());
        mock.calls.clear();
        mock.failBind = true;
        assertThrows(IllegalStateException.class, () -> helper.bind(1, sampler));
        helper.clear();
        assertEquals(Arrays.asList("bind:1:7", "bind:1:0"), mock.calls);
    }

    @Test
    void creationFailureDeletesNameEvenWhenGenerationThrowsAfterWritingIt() {
        MockGL mock = new MockGL();
        OpenGLSamplerBindings helper = new OpenGLSamplerBindings(mock.gl, 4);
        mock.failParameter = true;
        assertThrows(IllegalStateException.class, () -> helper.create(new RGISampler.Descriptor()));
        assertEquals("delete:7", mock.calls.get(mock.calls.size() - 1));
        assertThrows(IllegalArgumentException.class, () -> helper.bind(0, 7));
        mock.calls.clear();
        mock.failGeneration = true;
        assertThrows(IllegalStateException.class, () -> helper.create(new RGISampler.Descriptor()));
        assertEquals(Arrays.asList("gen:8", "delete:8"), mock.calls);
    }

    @Test
    void nativeDuplicateNameCannotDeleteAnExistingLiveSampler() {
        MockGL mock = new MockGL();
        OpenGLSamplerBindings helper = new OpenGLSamplerBindings(mock.gl, 4);
        int sampler = helper.create(new RGISampler.Descriptor());
        mock.next = sampler;
        mock.calls.clear();
        assertThrows(IllegalStateException.class, () -> helper.create(new RGISampler.Descriptor()));
        helper.bind(0, sampler);
        assertEquals(Arrays.asList("gen:7", "bind:0:7"), mock.calls);
    }

    @Test
    void deleteUnbindsMatchingUnitsAndRetainsOtherSamplers() {
        MockGL mock = new MockGL();
        OpenGLSamplerBindings helper = new OpenGLSamplerBindings(mock.gl, 4);
        int first = helper.create(new RGISampler.Descriptor());
        int second = helper.create(new RGISampler.Descriptor());
        helper.bind(0, first);
        helper.bind(1, second);
        helper.bind(2, first);
        mock.calls.clear();
        helper.delete(first);
        assertEquals(Arrays.asList("bind:2:0", "bind:0:0", "delete:7"), mock.calls);
        assertThrows(IllegalArgumentException.class, () -> helper.bind(0, first));
        assertThrows(IllegalArgumentException.class, () -> helper.delete(first));
        mock.calls.clear();
        helper.clear();
        assertEquals(Arrays.asList("bind:1:0"), mock.calls);
    }

    @Test
    void deleteFailureLeavesResourceRegisteredForRetry() {
        MockGL mock = new MockGL();
        OpenGLSamplerBindings helper = new OpenGLSamplerBindings(mock.gl, 4);
        int sampler = helper.create(new RGISampler.Descriptor());
        mock.failDelete = true;
        assertThrows(IllegalStateException.class, () -> helper.delete(sampler));
        helper.delete(sampler);
        assertThrows(IllegalArgumentException.class, () -> helper.bind(0, sampler));
    }

    @Test
    void contextLossForgetsOldNamesWithoutNativeDeletion() {
        MockGL mock = new MockGL();
        OpenGLSamplerBindings helper = new OpenGLSamplerBindings(mock.gl, 4);
        int sampler = helper.create(new RGISampler.Descriptor());
        helper.bind(1, sampler);
        mock.calls.clear();
        helper.invalidate();
        helper.clear();
        assertThrows(IllegalArgumentException.class, () -> helper.bind(1, sampler));
        assertThrows(IllegalArgumentException.class, () -> helper.delete(sampler));
        assertTrue(mock.calls.isEmpty());
    }

    @Test
    void rejectsWrongThreadAndInvalidUnitBeforeNativeCalls() throws InterruptedException {
        MockGL mock = new MockGL();
        OpenGLSamplerBindings helper = new OpenGLSamplerBindings(mock.gl, 4);
        int sampler = helper.create(new RGISampler.Descriptor());
        mock.calls.clear();
        assertThrows(IllegalArgumentException.class, () -> helper.bind(-1, sampler));
        assertThrows(IllegalArgumentException.class, () -> helper.bind(4, sampler));
        assertThrows(IllegalArgumentException.class, () -> helper.bind(0, 99));
        for (Runnable action : new Runnable[]{() -> helper.create(new RGISampler.Descriptor()),
            () -> helper.bind(0, sampler), helper::clear, () -> helper.delete(sampler), helper::invalidate}) {
            AtomicReference<Throwable> failure = new AtomicReference<>();
            Thread other = new Thread(() -> {
                try {
                    action.run();
                } catch (Throwable expected) {
                    failure.set(expected);
                }
            });
            other.start();
            other.join();
            assertTrue(failure.get() instanceof IllegalStateException);
        }
        assertTrue(mock.calls.isEmpty());
    }

    @Test
    void optionalGlMethodsThrowOnBindingsWithoutSamplerSupport() throws NoSuchMethodException {
        GL gl = (GL) Proxy.newProxyInstance(GL.class.getClassLoader(), new Class<?>[]{GL.class},
                (proxy, method, args) -> MethodHandles.privateLookupIn(GL.class, MethodHandles.lookup())
                        .unreflectSpecial(method, GL.class).bindTo(proxy).invokeWithArguments(args));
        assertTrue(GL.class.getMethod("glGenSamplers", IntBuffer.class).isDefault());
        assertTrue(GL.class.getMethod("glDeleteSamplers", IntBuffer.class).isDefault());
        assertTrue(GL.class.getMethod("glBindSampler", int.class, int.class).isDefault());
        assertTrue(GL.class.getMethod("glSamplerParameteri", int.class, int.class, int.class).isDefault());
        assertThrows(UnsupportedOperationException.class, () -> gl.glGenSamplers(null));
        assertThrows(UnsupportedOperationException.class, () -> gl.glDeleteSamplers(null));
        assertThrows(UnsupportedOperationException.class, () -> gl.glBindSampler(0, 7));
        assertThrows(UnsupportedOperationException.class, () -> gl.glSamplerParameteri(7, GL.GL_TEXTURE_MIN_FILTER, GL.GL_NEAREST));
    }

    private static final class MockGL implements InvocationHandler {
        final GL gl = (GL) Proxy.newProxyInstance(GL.class.getClassLoader(), new Class<?>[]{GL.class}, this);
        final List<String> calls = new ArrayList<>();
        int next = 7;
        int failClearUnit = -1;
        boolean failGeneration;
        boolean failParameter;
        boolean failBind;
        boolean failDelete;

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            switch (method.getName()) {
                case "glGenSamplers":
                    IntBuffer output = (IntBuffer) args[0];
                    assertTrue(output.isDirect());
                    assertEquals(1, output.remaining());
                    output.put(output.position(), next);
                    calls.add("gen:" + next++);
                    if (failGeneration) {
                        failGeneration = false;
                        throw new IllegalStateException("Generation debug wrapper failure");
                    }
                    return null;
                case "glDeleteSamplers":
                    IntBuffer input = (IntBuffer) args[0];
                    assertTrue(input.isDirect());
                    assertEquals(1, input.remaining());
                    calls.add("delete:" + input.get(input.position()));
                    if (failDelete) {
                        failDelete = false;
                        throw new IllegalStateException("Deletion failure");
                    }
                    return null;
                case "glSamplerParameteri":
                    calls.add("param:" + args[0] + ":" + args[1] + ":" + args[2]);
                    if (failParameter) {
                        failParameter = false;
                        throw new IllegalStateException("Parameter failure");
                    }
                    return null;
                case "glBindSampler":
                    int unit = (int) args[0];
                    int sampler = (int) args[1];
                    calls.add("bind:" + unit + ":" + sampler);
                    if (sampler == 0 && unit == failClearUnit) {
                        failClearUnit = -1;
                        throw new IllegalStateException("Unbind failure");
                    }
                    if (sampler != 0 && failBind) {
                        failBind = false;
                        throw new IllegalStateException("Bind failure");
                    }
                    return null;
                default:
                    throw new AssertionError("Unexpected GL call " + method.getName());
            }
        }
    }
}
