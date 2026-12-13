/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are
 * met:
 *
 * * Redistributions of source code must retain the above copyright
 *   notice, this list of conditions and the following disclaimer.
 *
 * * Redistributions in binary form must reproduce the above copyright
 *   notice, this list of conditions and the following disclaimer in the
 *   documentation and/or other materials provided with the distribution.
 *
 * * Neither the name of 'jMonkeyEngine' nor the names of its contributors
 *   may be used to endorse or promote products derived from this software
 *   without specific prior written permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS
 * "AS IS" AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED
 * TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR
 * PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR
 * CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL,
 * EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO,
 * PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR
 * PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF
 * LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING
 * NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS
 * SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
 */
package com.jme3.renderer.opengl;

import com.jme3.renderer.Caps;
import com.jme3.renderer.TextureUnitException;
import com.jme3.renderer.rgi.*;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.texture.image.ColorSpace;
import com.jme3.util.BufferUtils;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/**
 * Lazy OpenGL implementation of the optional RGI resource commands. Instances
 * belong to one device context generation and its owner thread. A successful
 * close or context loss permanently invalidates the instance; obtain fresh
 * commands through the driver after recovery, rather than reusing an old reference.
 */
public final class OpenGLResourceCommands implements RGICommands {
    private final OpenGLDrv driver;
    private final Object generation;
    private final GL4 gl;
    private final Thread thread = Thread.currentThread();
    private final Set<Handle> resources = Collections.newSetFromMap(new IdentityHashMap<>());
    private final IntBuffer integer = BufferUtils.createIntBuffer(1);
    private final IntBuffer draw = BufferUtils.createIntBuffer(5);
    private int vao;
    private int previousVao;
    private int indirect;
    private Target target;
    private Pipeline pipeline;
    private Buffer vertex;
    private Buffer index;
    private long vertexOffset;
    private long indexOffset;
    private RGIIndexType indexType;
    private boolean textureBound;
    private boolean invalidated;

    boolean hasOpenPass() {
        return target != null;
    }

    public OpenGLResourceCommands(OpenGLDrv driver) {
        this.driver = driver;
        generation = driver.resourceCommandGeneration();
        gl = driver.RGIGetGl4();
        if (!RGISupportsResourceCommands()) {
            throw RGICommands.RGIUnsupported();
        }
    }

    /** Discards stale names after context loss without deleting them in the new context. */
    void invalidate() {
        invalidated = true;
        resources.clear();
        target = null;
        pipeline = null;
        vertex = null;
        index = null;
        vao = 0;
        indirect = 0;
    }

    private abstract static class Handle implements RGIResource {
    }
    private static final class Buffer extends Handle implements RGIBuffer {
        int id;
        RGIBuffer.Descriptor descriptor;
    }
    private static final class Sampled extends Handle implements RGITexture {
        Texture2D texture;
    }
    private static final class Target extends Handle implements RGIRenderTarget {
        FrameBuffer framebuffer;
        Texture2D texture;
        RGIAccess access = RGIAccess.COLOR_ATTACHMENT;
    }
    private static final class Pipeline extends Handle implements RGIPipeline {
        int program;
        int firstInstance;
        int stride;
        RGIPipeline.Attribute[] attributes;
    }

    Texture sampledTexture(RGITexture texture) {
        checkThread();
        return own(texture, Sampled.class).texture;
    }

    RGIBuffer.Descriptor bufferDescriptor(RGIBuffer buffer) {
        checkThread();
        return own(buffer, Buffer.class).descriptor;
    }

    int bufferId(RGIBuffer buffer) {
        checkThread();
        return own(buffer, Buffer.class).id;
    }

    private void checkThread() {
        if (Thread.currentThread() != thread) {
            throw new IllegalStateException("RGI resource commands belong to their creating thread");
        }
        if (invalidated || !driver.ownsResourceCommandGeneration(generation)) {
            throw new IllegalStateException("This resource-command context is closed or was lost");
        }
    }

    private void outsidePass() {
        checkThread();
        if (target != null) {
            throw new IllegalStateException("End the RGI resource pass first");
        }
    }

    private <T extends Handle> T own(RGIResource resource, Class<T> type) {
        checkThread();
        if (!type.isInstance(resource) || !resources.contains(resource)) {
            throw new IllegalArgumentException("Resource is destroyed or belongs to another driver");
        }
        return type.cast(resource);
    }

    private void pass() {
        checkThread();
        if (target == null) {
            throw new IllegalStateException("Begin an RGI resource pass first");
        }
    }

    private int newBuffer() {
        integer.clear();
        gl.glGenBuffers(integer);
        return integer.get(0);
    }

    private <T extends Handle> T register(T resource) {
        resources.add(resource);
        try {
            driver.registerRetainedResource(resource);
            return resource;
        } catch (RuntimeException | Error failure) {
            resources.remove(resource);
            throw failure;
        }
    }

    private void bindTexture(Texture2D texture) {
        try {
            driver.RGISetTexture(0, texture);
        } catch (TextureUnitException failure) {
            throw new IllegalStateException("RGI texture unit zero is unavailable", failure);
        }
    }

    @Override
    public boolean RGISupportsResourceCommands() {
        return !invalidated && driver.ownsResourceCommandGeneration(generation)
                && gl != null && driver.RGIGetCaps().contains(Caps.OpenGL43);
    }

    @Override
    public RGIBuffer RGICreateBufferResource(RGIBuffer.Descriptor descriptor, ByteBuffer data) {
        outsidePass();
        if (data != null && (!data.isDirect() || data.remaining() > descriptor.byteSize)) {
            throw new IllegalArgumentException("Initial buffer data exceeds capacity");
        }
        Buffer buffer = new Buffer();
        buffer.descriptor = descriptor;
        buffer.id = newBuffer();
        try {
            gl.glBindBuffer(GL.GL_ARRAY_BUFFER, buffer.id);
            gl.glBufferData(GL.GL_ARRAY_BUFFER, descriptor.byteSize, GL.GL_STATIC_DRAW);
            if (data != null) {
                gl.glBufferSubData(GL.GL_ARRAY_BUFFER, 0, data.duplicate());
            }
            return register(buffer);
        } catch (RuntimeException | Error failure) {
            integer.clear();
            integer.put(0, buffer.id);
            gl.glDeleteBuffers(integer);
            throw failure;
        } finally {
            gl.glBindBuffer(GL.GL_ARRAY_BUFFER, 0);
            driver.RGIInvalidateState();
        }
    }

    @Override
    public void RGIUpdateBufferResource(RGIBuffer resource, long offset, ByteBuffer data) {
        outsidePass();
        Buffer buffer = own(resource, Buffer.class);
        if (data == null || !data.isDirect() || offset < 0
                || offset > buffer.descriptor.byteSize - (long) data.remaining()) {
            throw new IllegalArgumentException("Buffer update exceeds capacity");
        }
        driver.updateRetainedResource(buffer, () -> {
            gl.glBindBuffer(GL.GL_ARRAY_BUFFER, buffer.id);
            try {
                gl.glBufferSubData(GL.GL_ARRAY_BUFFER, offset, data.duplicate());
            } finally {
                gl.glBindBuffer(GL.GL_ARRAY_BUFFER, 0);
                driver.RGIInvalidateState();
            }
        });
    }

    @Override
    public RGITexture RGICreateTextureResource(RGITexture.Descriptor descriptor, ByteBuffer data) {
        outsidePass();
        if (data == null || !data.isDirect() || data.remaining() != descriptor.RGIByteSize()) {
            throw new IllegalArgumentException("Texture upload must contain all RGBA8 texels");
        }
        ByteBuffer copy = BufferUtils.createByteBuffer(data.remaining());
        copy.put(data.duplicate()).flip();
        Sampled sampled = new Sampled();
        sampled.texture = new Texture2D(new Image(Image.Format.RGBA8, descriptor.width,
                descriptor.height, copy, ColorSpace.Linear));
        sampled.texture.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
        sampled.texture.setMagFilter(Texture.MagFilter.Nearest);
        sampled.texture.setWrap(Texture.WrapMode.EdgeClamp);
        try {
            bindTexture(sampled.texture);
            return register(sampled);
        } catch (RuntimeException | Error failure) {
            driver.RGIDeleteImage(sampled.texture.getImage());
            throw failure;
        }
    }

    @Override
    public RGIRenderTarget RGICreateRenderTargetResource(RGIRenderTarget.Descriptor descriptor) {
        outsidePass();
        Target result = new Target();
        result.texture = new Texture2D(descriptor.width, descriptor.height, Image.Format.RGBA8);
        result.framebuffer = new FrameBuffer(descriptor.width, descriptor.height, 1);
        result.framebuffer.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(result.texture));
        if (descriptor.depthFormat != null) {
            result.framebuffer.setDepthTarget(FrameBuffer.FrameBufferTarget.newTarget(descriptor.depthFormat));
        }
        return register(result);
    }

    private int compile(int stage, String source) {
        int shader = gl.glCreateShader(stage);
        gl.glShaderSource(shader, new String[]{source}, null);
        gl.glCompileShader(shader);
        integer.clear();
        gl.glGetShader(shader, GL.GL_COMPILE_STATUS, integer);
        if (integer.get(0) == 0) {
            String error = gl.glGetShaderInfoLog(shader, 8192);
            gl.glDeleteShader(shader);
            throw new IllegalArgumentException(error);
        }
        return shader;
    }

    @Override
    public RGIPipeline RGICreatePipelineResource(RGIPipeline.Descriptor descriptor) {
        outsidePass();
        if (descriptor.glVertex == null || descriptor.glFragment == null) {
            throw new IllegalArgumentException("OpenGL shader variants are required");
        }
        int vs = compile(GL.GL_VERTEX_SHADER, descriptor.glVertex);
        int fs = 0;
        int program = 0;
        try {
            fs = compile(GL.GL_FRAGMENT_SHADER, descriptor.glFragment);
            program = gl.glCreateProgram();
            gl.glAttachShader(program, vs);
            gl.glAttachShader(program, fs);
            gl.glLinkProgram(program);
            integer.clear();
            gl.glGetProgram(program, GL.GL_LINK_STATUS, integer);
            if (integer.get(0) == 0) {
                throw new IllegalArgumentException(gl.glGetProgramInfoLog(program, 8192));
            }
            Pipeline result = new Pipeline();
            result.program = program;
            result.firstInstance = gl.glGetUniformLocation(program, "m_RGI_FirstInstance");
            result.stride = descriptor.vertexStride;
            result.attributes = descriptor.RGIAttributes();
            return register(result);
        } catch (RuntimeException | Error exception) {
            if (program != 0) {
                gl.glDeleteProgram(program);
            }
            throw exception;
        } finally {
            gl.glDeleteShader(vs);
            if (fs != 0) {
                gl.glDeleteShader(fs);
            }
        }
    }

    @Override
    public void RGIBeginResourcePass(RGIRenderTarget resource, float r, float g, float b, float a) {
        outsidePass();
        Target next = own(resource, Target.class);
        if (next.access != RGIAccess.COLOR_ATTACHMENT) {
            throw new IllegalStateException("Transition the target to COLOR_ATTACHMENT first");
        }
        integer.clear();
        gl.glGetInteger(0x85B5, integer); // GL_VERTEX_ARRAY_BINDING
        previousVao = integer.get(0);
        driver.RGIInvalidateState();
        driver.RGISetFrameBuffer(next.framebuffer);
        driver.RGISetViewPort(0, 0, next.framebuffer.getWidth(), next.framebuffer.getHeight());
        gl.glDisable(GL.GL_SCISSOR_TEST);
        gl.glDisable(GLExt.GL_FRAMEBUFFER_SRGB_EXT);
        gl.glClearColor(r, g, b, a);
        driver.RGIClearBuffers(true, next.framebuffer.getDepthTarget() != null,
                next.framebuffer.getDepthTarget() != null
                && next.framebuffer.getDepthTarget().getFormat() == Image.Format.Depth24Stencil8);
        if (vao == 0) {
            integer.clear();
            gl.glGenVertexArrays(integer);
            vao = integer.get(0);
        }
        if (indirect == 0) {
            indirect = newBuffer();
        }
        gl.glBindVertexArray(vao);
        target = next;
        pipeline = null;
        vertex = null;
        index = null;
        textureBound = false;
    }

    @Override
    public void RGIBindPipelineResource(RGIPipeline resource) {
        pass();
        pipeline = own(resource, Pipeline.class);
        gl.glUseProgram(pipeline.program);
    }

    @Override
    public void RGIBindTextureResource(RGITexture resource) {
        pass();
        bindTexture(own(resource, Sampled.class).texture);
        textureBound = true;
    }

    @Override
    public void RGIBindVertexBufferResource(RGIBuffer resource, long offset) {
        pass();
        vertex = own(resource, Buffer.class);
        if (vertex.descriptor.usage != RGIBuffer.Descriptor.Usage.VERTEX
                || offset < 0 || offset >= vertex.descriptor.byteSize || (offset & 3) != 0) {
            throw new IllegalArgumentException("Invalid vertex buffer binding");
        }
        vertexOffset = offset;
    }

    @Override
    public void RGIBindIndexBufferResource(RGIBuffer resource, long offset, RGIIndexType type) {
        pass();
        index = own(resource, Buffer.class);
        if (type == null || index.descriptor.usage != RGIBuffer.Descriptor.Usage.INDEX
                || offset < 0 || offset >= index.descriptor.byteSize || offset % type.byteSize != 0) {
            throw new IllegalArgumentException("Invalid index buffer binding");
        }
        indexOffset = offset;
        indexType = type;
    }

    @Override
    public void RGIDrawIndexedResource(int count, int instances, int firstIndex, int baseVertex, int firstInstance) {
        pass();
        if (pipeline == null || vertex == null || index == null || !textureBound) {
            throw new IllegalStateException("Bind pipeline, vertex/index buffers and texture before drawing");
        }
        if (count < 0 || instances < 0 || firstIndex < 0 || firstInstance < 0
                || indexOffset + ((long) firstIndex + count) * indexType.byteSize > index.descriptor.byteSize) {
            throw new IllegalArgumentException("Invalid indexed draw range");
        }
        gl.glBindBuffer(GL.GL_ARRAY_BUFFER, vertex.id);
        for (RGIPipeline.Attribute attribute : pipeline.attributes) {
            gl.glEnableVertexAttribArray(attribute.location);
            gl.glVertexAttribPointer(attribute.location, attribute.components, GL.GL_FLOAT, false,
                    pipeline.stride, vertexOffset + attribute.byteOffset);
        }
        if (pipeline.firstInstance >= 0) {
            gl.glUniform1i(pipeline.firstInstance, firstInstance);
        }
        gl.glBindBuffer(GL.GL_ELEMENT_ARRAY_BUFFER, index.id);
        draw.clear();
        draw.put(count).put(instances).put((int) (indexOffset / indexType.byteSize) + firstIndex)
                .put(baseVertex).put(firstInstance).flip();
        gl.glBindBuffer(0x8F3F, indirect);
        gl.glBufferData(0x8F3F, draw, GL.GL_STREAM_DRAW);
        gl.glDrawElementsIndirect(GL.GL_TRIANGLES,
                indexType == RGIIndexType.UINT16 ? GL.GL_UNSIGNED_SHORT : GL.GL_UNSIGNED_INT, 0);
    }

    @Override
    public void RGIEndResourcePass() {
        pass();
        gl.glBindBuffer(0x8F3F, 0);
        gl.glBindVertexArray(previousVao);
        gl.glUseProgram(0);
        target = null;
        driver.RGIInvalidateState();
    }

    @Override
    public void RGITransitionResource(RGIRenderTarget resource, RGIAccess access) {
        outsidePass();
        if (access == null) {
            throw new IllegalArgumentException("Access is required");
        }
        own(resource, Target.class).access = access;
        // Framebuffer writes and subsequent transfer reads are ordered by OpenGL.
    }

    @Override
    public void RGIReadRenderTargetResource(RGIRenderTarget resource, ByteBuffer destination) {
        outsidePass();
        Target source = own(resource, Target.class);
        int bytes = source.framebuffer.getWidth() * source.framebuffer.getHeight() * 4;
        if (source.access != RGIAccess.TRANSFER_SOURCE || destination == null
                || !destination.isDirect() || destination.isReadOnly() || destination.remaining() < bytes) {
            throw new IllegalArgumentException("A transfer-source target and sufficient destination are required");
        }
        ByteBuffer output = destination.duplicate();
        output.limit(output.position() + bytes);
        driver.RGIReadFrameBufferWithFormat(source.framebuffer, output, Image.Format.RGBA8);
        driver.RGIInvalidateState();
    }

    @Override
    public void RGISubmitResourceCommands() {
        outsidePass();
        // OpenGL submits the immediate command stream in issue order.
    }

    @Override
    public void RGIWaitResourceCommands() {
        outsidePass();
        GLFence fence = gl.glFenceSync(GL4.GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
        try {
            int status;
            do {
                status = gl.glClientWaitSync(fence, 0x00000001, 1_000_000_000L); // GL_SYNC_FLUSH_COMMANDS_BIT
            } while (status == GL4.GL_TIMEOUT_EXPIRED);
            if (status == GL4.GL_WAIT_FAILED) {
                throw new IllegalStateException("OpenGL resource submission wait failed");
            }
        } finally {
            gl.glDeleteSync(fence);
        }
    }

    @Override
    public void RGIDestroyResource(RGIResource resource) {
        outsidePass();
        driver.RGIDestroyResource(resource);
    }

    void destroyResourceNow(RGIResource resource) {
        outsidePass();
        Handle handle = own(resource, Handle.class);
        RGIWaitResourceCommands();
        if (handle instanceof Buffer) {
            // Release any captured VAO references so deletion really retires storage.
            if (vao != 0) {
                integer.clear();
                integer.put(0, vao);
                gl.glDeleteVertexArrays(integer);
                vao = 0;
            }
            integer.clear();
            integer.put(0, ((Buffer) handle).id);
            gl.glDeleteBuffers(integer);
        } else if (handle instanceof Sampled) {
            driver.RGIDeleteImage(((Sampled) handle).texture.getImage());
        } else if (handle instanceof Target) {
            driver.RGIDeleteFrameBuffer(((Target) handle).framebuffer);
            driver.RGIDeleteImage(((Target) handle).texture.getImage());
        } else if (handle instanceof Pipeline) {
            gl.glDeleteProgram(((Pipeline) handle).program);
        }
        resources.remove(handle);
        driver.RGIInvalidateState();
    }

    @Override
    public void RGICloseResourceCommands() {
        checkThread();
        driver.RGICloseResourceCommands();
    }

    void closeNow() {
        checkThread();
        if (target != null) {
            RGIEndResourcePass();
        }
        for (Handle resource : resources.toArray(new Handle[0])) {
            destroyResourceNow(resource);
        }
        if (vao != 0) {
            integer.clear();
            integer.put(0, vao);
            gl.glDeleteVertexArrays(integer);
            vao = 0;
        }
        if (indirect != 0) {
            integer.clear();
            integer.put(0, indirect);
            gl.glDeleteBuffers(integer);
            indirect = 0;
        }
        driver.RGIInvalidateState();
        invalidated = true;
    }
}
