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

import com.jme3.renderer.Caps;
import com.jme3.renderer.rgi.RGIBuffer;
import com.jme3.renderer.rgi.RGIResourceRetention;
import com.jme3.renderer.rgi.RGIShaderBindings;
import com.jme3.renderer.rgi.RGIShaderBindings.BufferBinding;
import com.jme3.renderer.rgi.RGIShaderProgram;
import com.jme3.shader.Shader;
import com.jme3.shader.Shader.ShaderType;
import com.jme3.shader.VarType;
import com.jme3.shader.bufferobject.BufferObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class OpenGLBufferBindingIntegrationTest {
    private LegacyUniformCaptureTest.Recording recording;
    private GLRenderer renderer;
    private OpenGLDrv driver;

    @BeforeEach
    void initialize() {
        recording = new LegacyUniformCaptureTest.Recording();
        renderer = new GLRenderer(recording.proxy(GL4.class), recording.proxy(GLExt.class),
                recording.proxy(GLFbo.class));
        renderer.initialize();
        renderer.getCaps().add(Caps.OpenGL43);
        renderer.getCaps().add(Caps.UniformBufferObject);
        renderer.getCaps().add(Caps.ShaderStorageBufferObject);
        driver = (OpenGLDrv) renderer.getRGI();
    }

    @AfterEach
    void cleanup() {
        renderer.cleanup();
    }

    @Test
    void rangesReachNativeBindingsAndInvalidateLegacyBaseCaches() {
        Resources resources = new Resources();
        BufferObject oldUniform = legacyBuffer(90001);
        BufferObject oldStorage = legacyBuffer(90002);
        driver.RGISetUniformBufferObject(3, oldUniform);
        driver.RGISetShaderStorageBufferObject(5, oldStorage);
        assertEquals(2, recording.baseBindings.size());
        dispatch(resources.bindings);
        assertEquals(2, recording.ranges.size());
        assertArrayEquals(new long[]{GL3.GL_UNIFORM_BUFFER, 3,
                recording.ranges.get(0)[2], 16, 16}, recording.ranges.get(0));
        assertArrayEquals(new long[]{GL4.GL_SHADER_STORAGE_BUFFER, 5,
                recording.ranges.get(1)[2], 32, 16}, recording.ranges.get(1));
        assertNotEquals(recording.ranges.get(0)[2], recording.ranges.get(1)[2]);
        assertTrue(recording.liveBuffers.contains((int) recording.ranges.get(0)[2]));
        assertTrue(recording.liveBuffers.contains((int) recording.ranges.get(1)[2]));
        assertEquals(0, recording.genericBuffers.get(GL3.GL_UNIFORM_BUFFER));
        assertEquals(0, recording.genericBuffers.get(GL4.GL_SHADER_STORAGE_BUFFER));
        driver.RGISetUniformBufferObject(3, oldUniform);
        driver.RGISetShaderStorageBufferObject(5, oldStorage);
        assertEquals(4, recording.baseBindings.size(), "Raw range binding must invalidate both legacy caches");
        assertArrayEquals(new int[]{GL3.GL_UNIFORM_BUFFER, 3, 90001}, recording.baseBindings.get(2));
        assertArrayEquals(new int[]{GL4.GL_SHADER_STORAGE_BUFFER, 5, 90002}, recording.baseBindings.get(3));
    }

    @Test
    void retainedBindingKeepsBothBufferAllocationsAndItsProgramAlive() {
        Resources resources = new Resources();
        RGIResourceRetention retention = driver.RGIGetResourceRetention();
        retention.retain(resources.bindings);
        driver.RGIDestroyResource(resources.uniform);
        driver.RGIDestroyResource(resources.storage);
        driver.RGIDestroyResource(resources.program);
        try {
            dispatch(resources.bindings);
            assertEquals(2, recording.liveBuffers.size());
            assertEquals(1, recording.livePrograms.size());
        } finally {
            retention.release(resources.bindings);
        }
        driver.RGIPostFrame();
        assertTrue(recording.liveBuffers.isEmpty());
        assertTrue(recording.livePrograms.isEmpty());
        assertThrows(IllegalStateException.class, () -> dispatch(resources.bindings));
        driver.RGIDestroyResource(resources.bindings);
    }

    @Test
    void unretainedBufferDestructionFailsBeforeBindingARecycledNativeName() {
        Resources resources = new Resources();
        driver.RGIDestroyResource(resources.uniform);
        assertThrows(IllegalArgumentException.class, () -> dispatch(resources.bindings));
        assertTrue(recording.ranges.isEmpty());
    }

    @Test
    void missingBlocksAndResourceValuesFailDuringBindingCreation() {
        Resources resources = new Resources();
        assertThrows(IllegalArgumentException.class, () -> driver.RGICreateShaderBindings(
                new RGIShaderBindings.Descriptor(resources.program)));
        assertThrows(IllegalArgumentException.class, () -> driver.RGICreateShaderBindings(
                new RGIShaderBindings.Descriptor(resources.program,
                        new RGIShaderBindings.Value("Params", VarType.UniformBufferObject, resources.uniform))));
        assertThrows(IllegalArgumentException.class, () -> driver.RGICreateShaderBindings(
                new RGIShaderBindings.Descriptor(resources.program,
                        new RGIShaderBindings.Value("Result", VarType.ShaderStorageBufferObject, resources.storage))));
        assertThrows(UnsupportedOperationException.class, () -> driver.RGICreateShaderBindings(
                new RGIShaderBindings.Descriptor(resources.program,
                        new RGIShaderBindings.Value("image", VarType.Image2D, resources.storage))));
        assertTrue(recording.ranges.isEmpty());
    }

    @Test
    void foreignBuffersAndMutableImportedProgramsCannotCreateCachedRanges() {
        Resources resources = new Resources();
        BufferBinding foreign = new BufferBinding(BufferBinding.Kind.UNIFORM, "Params", 3,
                new RGIBuffer() { }, 0, 16);
        assertThrows(IllegalArgumentException.class, () -> driver.RGICreateShaderBindings(
                new RGIShaderBindings.Descriptor(resources.program, new RGIShaderBindings.Value[0],
                        new BufferBinding[]{foreign, resources.storageBinding})));
        Shader imported = new Shader();
        imported.addSource(ShaderType.Compute, "legacy", source(), "", "GLSL430");
        driver.RGISetShader(imported);
        assertThrows(IllegalArgumentException.class, () -> driver.RGICreateShaderBindings(
                new RGIShaderBindings.Descriptor(driver.RGILegacyShader(imported),
                        new RGIShaderBindings.Value[0], resources.descriptions())));
    }

    private void dispatch(RGIShaderBindings bindings) {
        driver.RGISetShaderBindings(bindings);
        driver.RGIDispatch(1, 1, 1);
    }

    private static BufferObject legacyBuffer(int id) {
        BufferObject result = new BufferObject();
        result.initializeEmpty(16);
        result.setId(id);
        result.clearUpdateNeeded();
        return result;
    }

    private static String source() {
        return "layout(local_size_x=1) in; layout(std140) uniform Params { vec4 value; };"
                + " layout(std430) buffer Result { vec4 result; }; void main() { result=value; }";
    }

    private final class Resources {
        final RGIBuffer uniform = driver.RGICreateBufferResource(
                new RGIBuffer.Descriptor(64, RGIBuffer.Descriptor.Usage.UNIFORM), null);
        final RGIBuffer storage = driver.RGICreateBufferResource(
                new RGIBuffer.Descriptor(64, RGIBuffer.Descriptor.Usage.STORAGE), null);
        final RGIShaderProgram program = driver.RGICreateShaderProgram(new RGIShaderProgram.Descriptor(
                new RGIShaderProgram.Stage(ShaderType.Compute, "GLSL430", source(), "")));
        final BufferBinding uniformBinding = new BufferBinding(BufferBinding.Kind.UNIFORM,
                "Params", 3, uniform, 16, 16);
        final BufferBinding storageBinding = new BufferBinding(BufferBinding.Kind.STORAGE,
                "Result", 5, storage, 32, 16);
        final RGIShaderBindings bindings = driver.RGICreateShaderBindings(new RGIShaderBindings.Descriptor(
                program, new RGIShaderBindings.Value[0], descriptions()));

        BufferBinding[] descriptions() {
            return new BufferBinding[]{uniformBinding, storageBinding};
        }
    }
}
