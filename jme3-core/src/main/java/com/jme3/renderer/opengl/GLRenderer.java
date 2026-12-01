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

import com.jme3.material.RenderState;
import com.jme3.material.RenderState.BlendFunc;
import com.jme3.material.RenderState.BlendMode;
import com.jme3.material.RenderState.StencilOperation;
import com.jme3.material.RenderState.TestFunction;
import com.jme3.math.*;
import com.jme3.renderer.*;
import com.jme3.renderer.rgi.RGIRenderer;
import com.jme3.scene.Mesh;
import com.jme3.scene.Mesh.Mode;
import com.jme3.scene.VertexBuffer;
import com.jme3.scene.VertexBuffer.Format;
import com.jme3.scene.VertexBuffer.Type;
import com.jme3.scene.VertexBuffer.Usage;
import com.jme3.shader.*;
import com.jme3.shader.Shader.ShaderSource;
import com.jme3.shader.Shader.ShaderType;
import com.jme3.system.JmeSystem;
import com.jme3.system.Platform;
import com.jme3.shader.ShaderBufferBlock.BufferType;
import com.jme3.shader.bufferobject.BufferObject;
import com.jme3.shader.bufferobject.BufferRegion;
import com.jme3.shader.bufferobject.DirtyRegionsIterator;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.FrameBuffer.RenderBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.Texture2D;
import com.jme3.texture.Texture.ShadowCompareMode;
import com.jme3.texture.Texture.WrapAxis;
import com.jme3.texture.TextureImage;
import com.jme3.texture.image.ColorSpace;
import com.jme3.texture.image.LastTextureState;
import com.jme3.util.ByteBufferUtils;
import com.jme3.util.BufferUtils;
import com.jme3.util.IntMap;
import com.jme3.util.ListMap;
import com.jme3.util.MipMapGenerator;
import com.jme3.util.NativeObject;
import com.jme3.util.NativeObjectManager;

import jme3tools.shader.ShaderDebug;

import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;
import java.util.*;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;


/**
 * Compatibility entry point for the established OpenGL Renderer API.
 * Native state and execution belong to {@link OpenGLDrv}; forwarding allocates
 * no command objects. Existing constructors and helper calls remain supported.
 * Use the same rendering thread and cleanup lifecycle as before migration.
 * <pre>{@code
 * // 第一步：现有程序继续从上下文取得 Renderer，无需修改材质或 FrameGraph。
 * Renderer renderer = context.getRenderer();
 * // 第二步：低层扩展通过稳定适配器取得 RGI，不能跨渲染线程调用。
 * RGIInterface rgi = ((RGIRenderer) renderer).getRGI();
 * // 第三步：继续沿用原有材质、J3M/J3MD 和 Renderer 生命周期。
 * // 上下文负责 initialize/cleanup；扩展不能重复初始化或释放驱动。
 * }</pre>
 */
public final class GLRenderer extends RGIRenderer {
    private final OpenGLDrv driver;

    /**
     * Creates the compatibility adapter and its context-owned OpenGL driver.
     * @param gl base OpenGL bindings
     * @param glext extension bindings
     * @param glfbo framebuffer bindings
     */
    public GLRenderer(GL gl, GLExt glext, GLFbo glfbo) {
        super(new OpenGLDrv(gl, glext, glfbo));
        driver = (OpenGLDrv) getRGI();
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIGetBindlessShader}. */
    public Shader getBindlessShader(Shader original) {
        return driver.RGIGetBindlessShader(original);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGISetTextureParameter}. */
    public int setTextureParameter(int unit, Texture texture, Uniform uniform, boolean bindless) throws TextureUnitException  {
        return driver.RGISetTextureParameter(unit, texture, uniform, bindless);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIGetBindlessTextureCount}. */
    public int getBindlessTextureCount() {
        return driver.RGIGetBindlessTextureCount();
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIGetBindlessTextureBytes}. */
    public long getBindlessTextureBytes() {
        return driver.RGIGetBindlessTextureBytes();
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGISetGenerateMipmapsForFrameBuffer}. */
    public void setGenerateMipmapsForFrameBuffer(boolean v) {
        driver.RGISetGenerateMipmapsForFrameBuffer(v);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGISetDebugEnabled}. */
    public void setDebugEnabled(boolean v) {
        driver.RGISetDebugEnabled(v);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIPopDebugGroup}. */
    public void popDebugGroup() {
        driver.RGIPopDebugGroup();
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIPushDebugGroup}. */
    public void pushDebugGroup(String name) {
        driver.RGIPushDebugGroup(name);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIGetStatistics}. */
    public Statistics getStatistics() {
        return driver.RGIGetStatistics();
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIGetCaps}. */
    public EnumSet<Caps> getCaps() {
        return driver.RGIGetCaps();
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIIsWebGL}. */
    public static boolean isWebGL(String version) {
        return OpenGLDrv.RGIIsWebGL(version);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIExtractVersion}. */
    public static int extractVersion(String version) {
        return OpenGLDrv.RGIExtractVersion(version);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIInitialize}. */
    public void initialize() {
        driver.RGIInitialize();
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIInvalidateState}. */
    public void invalidateState() {
        super.invalidateState();
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIResetGLObjects}. */
    public void resetGLObjects() {
        driver.RGIResetGLObjects();
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGICleanup}. */
    public void cleanup() {
        driver.RGICleanup();
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGISetDepthRange}. */
    public void setDepthRange(float start, float end) {
        driver.RGISetDepthRange(start, end);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIClearBuffers}. */
    public void clearBuffers(boolean color, boolean depth, boolean stencil) {
        driver.RGIClearBuffers(color, depth, stencil);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGISetBackgroundColor}. */
    public void setBackgroundColor(ColorRGBA color) {
        driver.RGISetBackgroundColor(color);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGISetDefaultAnisotropicFilter}. */
    public void setDefaultAnisotropicFilter(int level) {
        driver.RGISetDefaultAnisotropicFilter(level);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGISetAlphaToCoverage}. */
    public void setAlphaToCoverage(boolean value) {
        driver.RGISetAlphaToCoverage(value);
    }

    /**
     * @deprecated Use {@link #prepareRenderState} before drawing; this compatibility call submits immediately.
     */
    @Deprecated
    public void applyRenderState(RenderState state) {
        super.applyRenderState(state);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGISetViewPort}. */
    public void setViewPort(int x, int y, int w, int h) {
        driver.RGISetViewPort(x, y, w, h);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGISetClipRect}. */
    public void setClipRect(int x, int y, int width, int height) {
        driver.RGISetClipRect(x, y, width, height);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIClearClipRect}. */
    public void clearClipRect() {
        driver.RGIClearClipRect();
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIPostFrame}. */
    public void postFrame() {
        driver.RGIPostFrame();
    }

    /** Compatibility forwarding to {@link OpenGLDrv#bindProgram}. */
    protected void bindProgram(Shader shader) {
        driver.bindProgram(shader);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#updateUniformLocation}. */
    protected void updateUniformLocation(Shader shader, Uniform uniform) {
        driver.updateUniformLocation(shader, uniform);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#updateUniform}. */
    protected void updateUniform(Shader shader, Uniform uniform) {
        driver.updateUniform(shader, uniform);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#updateShaderBufferBlock}. */
    protected void updateShaderBufferBlock(final Shader shader, final ShaderBufferBlock bufferBlock) {
        driver.updateShaderBufferBlock(shader, bufferBlock);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#updateShaderUniforms}. */
    protected void updateShaderUniforms(Shader shader) {
        driver.updateShaderUniforms(shader);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#updateShaderBufferBlocks}. */
    protected void updateShaderBufferBlocks(final Shader shader) {
        driver.updateShaderBufferBlocks(shader);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#resetUniformLocations}. */
    protected void resetUniformLocations(Shader shader) {
        driver.resetUniformLocations(shader);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIConvertShaderType}. */
    public int convertShaderType(ShaderType type) {
        return driver.RGIConvertShaderType(type);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIUpdateShaderSourceData}. */
    public void updateShaderSourceData(ShaderSource source) {
        driver.RGIUpdateShaderSourceData(source);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIUpdateShaderData}. */
    public void updateShaderData(Shader shader) {
        driver.RGIUpdateShaderData(shader);
    }

    /**
     * @deprecated Use {@link #prepareShader} before drawing; this compatibility call submits immediately.
     */
    @Deprecated
    public void setShader(Shader shader) {
        super.setShader(shader);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIDispatchCompute}. */
    public void dispatchCompute(int x, int y, int z) {
        super.dispatchCompute(x, y, z);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIMemoryBarrier}. */
    public void memoryBarrier(int barriers) {
        driver.RGIMemoryBarrier(barriers);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIGetCurrentFrameBufferSamples}. */
    public int getCurrentFrameBufferSamples() {
        return driver.RGIGetCurrentFrameBufferSamples();
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIDeleteShaderSource}. */
    public void deleteShaderSource(ShaderSource source) {
        driver.RGIDeleteShaderSource(source);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIDeleteShader}. */
    public void deleteShader(Shader shader) {
        driver.RGIDeleteShader(shader);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGICopyFrameBuffer}. */
    public void copyFrameBuffer(FrameBuffer src, FrameBuffer dst) {
        driver.RGICopyFrameBuffer(src, dst);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGICopyFrameBuffer}. */
    public void copyFrameBuffer(FrameBuffer src, FrameBuffer dst, boolean copyDepth) {
        driver.RGICopyFrameBuffer(src, dst, copyDepth);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGICopyFrameBuffer}. */
    public void copyFrameBuffer(FrameBuffer src, FrameBuffer dst, boolean copyColor,boolean copyDepth) {
        driver.RGICopyFrameBuffer(src, dst, copyColor, copyDepth);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIUpdateRenderTexture}. */
    public void updateRenderTexture(FrameBuffer fb, RenderBuffer rb) {
        driver.RGIUpdateRenderTexture(fb, rb);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIUpdateFrameBufferAttachment}. */
    public void updateFrameBufferAttachment(FrameBuffer fb, RenderBuffer rb) {
        driver.RGIUpdateFrameBufferAttachment(fb, rb);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIUpdateFrameBuffer}. */
    public void updateFrameBuffer(FrameBuffer fb) {
        driver.RGIUpdateFrameBuffer(fb);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIGetFrameBufferSamplePositions}. */
    public Vector2f[] getFrameBufferSamplePositions(FrameBuffer fb) {
        return driver.RGIGetFrameBufferSamplePositions(fb);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGISetMainFrameBufferOverride}. */
    public void setMainFrameBufferOverride(FrameBuffer fb) {
        driver.RGISetMainFrameBufferOverride(fb);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIGetCurrentFrameBuffer}. */
    public FrameBuffer getCurrentFrameBuffer() {
        return driver.RGIGetCurrentFrameBuffer();
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGISetReadDrawBuffers}. */
    public void setReadDrawBuffers(FrameBuffer fb) {
        driver.RGISetReadDrawBuffers(fb);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGISetFrameBuffer}. */
    public void setFrameBuffer(FrameBuffer fb) {
        driver.RGISetFrameBuffer(fb);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIReadFrameBuffer}. */
    public void readFrameBuffer(FrameBuffer fb, ByteBuffer byteBuf) {
        driver.RGIReadFrameBuffer(fb, byteBuf);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIReadFrameBufferWithFormat}. */
    public void readFrameBufferWithFormat(FrameBuffer fb, ByteBuffer byteBuf, Image.Format format) {
        driver.RGIReadFrameBufferWithFormat(fb, byteBuf, format);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIDeleteFrameBuffer}. */
    public void deleteFrameBuffer(FrameBuffer fb) {
        driver.RGIDeleteFrameBuffer(fb);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIUpdateTexImageData}. */
    public void updateTexImageData(Image img, Texture.Type type, int unit, boolean scaleToPot) {
        driver.RGIUpdateTexImageData(img, type, unit, scaleToPot);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGISetTexture}. */
    public void setTexture(int unit, Texture tex) throws TextureUnitException  {
        driver.RGISetTexture(unit, tex);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGISetTextureImage}. */
    public void setTextureImage(int unit, TextureImage tex) throws TextureUnitException  {
        driver.RGISetTextureImage(unit, tex);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGISetUniformBufferObject}. */
    public void setUniformBufferObject(int bindingPoint, BufferObject bufferObject) {
        driver.RGISetUniformBufferObject(bindingPoint, bufferObject);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGISetShaderStorageBufferObject}. */
    public void setShaderStorageBufferObject(int bindingPoint, BufferObject bufferObject) {
        driver.RGISetShaderStorageBufferObject(bindingPoint, bufferObject);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIModifyTexture}. */
    public void modifyTexture(Texture tex, Image pixels, int x, int y) {
        driver.RGIModifyTexture(tex, pixels, x, y);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIModifyTexture}. */
    public void modifyTexture(Texture2D dest, Image src, int destX, int destY,
            int srcX, int srcY, int areaW, int areaH) {
        driver.RGIModifyTexture(dest, src, destX, destY, srcX, srcY, areaW, areaH);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIUpdateTexture3DRegion}. */
    public void updateTexture3DRegion(com.jme3.texture.Texture3D texture,
            int x, int y, int z, int width, int height, int depth, ByteBuffer pixels) {
        driver.RGIUpdateTexture3DRegion(texture, x, y, z, width, height, depth, pixels);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIDeleteImage}. */
    public void deleteImage(Image image) {
        driver.RGIDeleteImage(image);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIUpdateBufferData}. */
    public void updateBufferData(VertexBuffer vb) {
        driver.RGIUpdateBufferData(vb);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIUpdateShaderStorageBufferObjectData}. */
    public void updateShaderStorageBufferObjectData(BufferObject bo) {
        driver.RGIUpdateShaderStorageBufferObjectData(bo);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIUpdateUniformBufferObjectData}. */
    public void updateUniformBufferObjectData(BufferObject bo) {
        driver.RGIUpdateUniformBufferObjectData(bo);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIReadBufferData}. */
    public void readBufferData(BufferObject buffer, long byteOffset, ByteBuffer destination) {
        driver.RGIReadBufferData(buffer, byteOffset, destination);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIDeleteBuffer}. */
    public void deleteBuffer(VertexBuffer vb) {
        driver.RGIDeleteBuffer(vb);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIDeleteBuffer}. */
    public void deleteBuffer(final BufferObject bo) {
        driver.RGIDeleteBuffer(bo);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIClearVertexAttribs}. */
    public void clearVertexAttribs() {
        driver.RGIClearVertexAttribs();
    }

    /**
     * @deprecated Bind RGI vertex input and issue Draw through {@code getRGI().RGIGetCommandContext()}.
     */
    @Deprecated
    public void setVertexAttrib(VertexBuffer vb, VertexBuffer idb) {
        driver.RGISetVertexAttrib(vb, idb);
    }

    /**
     * @deprecated Bind RGI vertex input and issue Draw through {@code getRGI().RGIGetCommandContext()}.
     */
    @Deprecated
    public void setVertexAttrib(VertexBuffer vb) {
        driver.RGISetVertexAttrib(vb);
    }

    /**
     * @deprecated Bind RGI vertex input and issue Draw through {@code getRGI().RGIGetCommandContext()}.
     */
    @Deprecated
    public void drawTriangleArray(Mesh.Mode mode, int count, int vertCount) {
        driver.RGIDrawTriangleArray(mode, count, vertCount);
    }

    /**
     * @deprecated Bind RGI vertex input and issue Draw through {@code getRGI().RGIGetCommandContext()}.
     */
    @Deprecated
    public void drawTriangleList(VertexBuffer indexBuf, Mesh mesh, int count) {
        driver.RGIDrawTriangleList(indexBuf, mesh, count);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIConvertElementMode}. */
    public int convertElementMode(Mesh.Mode mode) {
        return driver.RGIConvertElementMode(mode);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIUpdateVertexArray}. */
    public void updateVertexArray(Mesh mesh, VertexBuffer instanceData) {
        driver.RGIUpdateVertexArray(mesh, instanceData);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIGetTextureHandle}. */
    public long getTextureHandle(Texture texture) {
        return driver.RGIGetTextureHandle(texture);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGISetTextureHandleResident}. */
    public void setTextureHandleResident(long handle, boolean resident) {
        driver.RGISetTextureHandleResident(handle, resident);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIRenderMeshIndirect}. */
    public void renderMeshIndirect(Mesh mesh, int lod, BufferObject commands, long byteOffset) {
        super.renderMeshIndirect(mesh, lod, commands, byteOffset);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIRenderMeshIndirect}. */
    public void renderMeshIndirect(Mesh mesh, int lod, BufferObject commands, long byteOffset, VertexBuffer[] instanceData) {
        super.renderMeshIndirect(mesh, lod, commands, byteOffset, instanceData);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIRenderMeshCompactedIndirect}. */
    public void renderMeshCompactedIndirect(Mesh mesh, BufferObject compacted,
            BufferObject count, BufferObject original, int maxDraws,
            VertexBuffer[] attributes, int[] sourceVertexCounts) {
        super.renderMeshCompactedIndirect(mesh, compacted, count, original, maxDraws, attributes, sourceVertexCounts);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIRenderMeshMultiDrawIndirect}. */
    public void renderMeshMultiDrawIndirect(Mesh mesh, BufferObject commands, long byteOffset,
            int drawCount, VertexBuffer[] instanceData) {
        super.renderMeshMultiDrawIndirect(mesh, commands, byteOffset, drawCount, instanceData);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIRenderMeshMultiDrawIndirect}. */
    public void renderMeshMultiDrawIndirect(Mesh mesh, BufferObject commands, long byteOffset,
            int drawCount, VertexBuffer[] instanceData, int[] sourceVertexCounts) {
        super.renderMeshMultiDrawIndirect(mesh, commands, byteOffset, drawCount, instanceData, sourceVertexCounts);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIRenderMesh}. */
    public void renderMesh(Mesh mesh, int lod, int count, VertexBuffer[] instanceData) {
        super.renderMesh(mesh, lod, count, instanceData);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGISetMainFrameBufferSrgb}. */
    public void setMainFrameBufferSrgb(boolean enableSrgb) {
        driver.RGISetMainFrameBufferSrgb(enableSrgb);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGISetLinearizeSrgbImages}. */
    public void setLinearizeSrgbImages(boolean linearize) {
        driver.RGISetLinearizeSrgbImages(linearize);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIGenerateProfilingTasks}. */
    public int[] generateProfilingTasks(int numTasks) {
        return driver.RGIGenerateProfilingTasks(numTasks);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIDeleteProfilingTasks}. */
    public void deleteProfilingTasks(int... taskIds) {
        driver.RGIDeleteProfilingTasks(taskIds);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIRequestBufferReadback}. */
    public com.jme3.renderer.BufferReadback requestBufferReadback(BufferObject source, long offset, int size) {
        return driver.RGIRequestBufferReadback(source, offset, size);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIStartProfiling}. */
    public void startProfiling(int taskId) {
        driver.RGIStartProfiling(taskId);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIStopProfiling}. */
    public void stopProfiling() {
        driver.RGIStopProfiling();
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIIsProfilingActive}. */
    public boolean isProfilingActive() {
        return driver.RGIIsProfilingActive();
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIGetProfilingTime}. */
    public long getProfilingTime(int taskId) {
        return driver.RGIGetProfilingTime(taskId);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIIsTaskResultAvailable}. */
    public boolean isTaskResultAvailable(int taskId) {
        return driver.RGIIsTaskResultAvailable(taskId);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIIsGpuTimingDisjoint}. */
    public boolean isGpuTimingDisjoint() {
        return driver.RGIIsGpuTimingDisjoint();
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIGetAlphaToCoverage}. */
    public boolean getAlphaToCoverage() {
        return driver.RGIGetAlphaToCoverage();
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIGetDefaultAnisotropicFilter}. */
    public int getDefaultAnisotropicFilter() {
        return driver.RGIGetDefaultAnisotropicFilter();
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIGetMaxLineWidth}. */
    public float getMaxLineWidth() {
        return driver.RGIGetMaxLineWidth();
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIIsLinearizeSrgbImages}. */
    public boolean isLinearizeSrgbImages() {
        return driver.RGIIsLinearizeSrgbImages();
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIIsMainFrameBufferSrgb}. */
    public boolean isMainFrameBufferSrgb() {
        return driver.RGIIsMainFrameBufferSrgb();
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIGetGl4}. */
    public GL4 getGl4() {
        return driver.RGIGetGl4();
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIDeleteFence}. */
    public void deleteFence(GLFence fence) {
        driver.RGIDeleteFence(fence);
    }

    /** Compatibility forwarding to {@link OpenGLDrv#RGIRegisterNativeObject}. */
    public void registerNativeObject(NativeObject nativeObject) {
        driver.RGIRegisterNativeObject(nativeObject);
    }

    static int generatedMipMaxLevel(int width, int height, int depth) {
        return OpenGLDrv.generatedMipMaxLevel(width, height, depth);
    }

    static int textureMaxLevelForUpload(boolean canSetTextureMaxLevel, boolean needsMipmaps,
            boolean hwMipmapSupported, boolean hasUploadMipmaps, int[] uploadMipMapSizes,
            int generatedMipMaxLevel) {
        return OpenGLDrv.textureMaxLevelForUpload(canSetTextureMaxLevel, needsMipmaps,
                hwMipmapSupported, hasUploadMipmaps, uploadMipMapSizes, generatedMipMaxLevel);
    }
}
