/*
 * Copyright (c) 2009-2024 jMonkeyEngine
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
package com.jme3.renderer.rgi;

import com.jme3.material.RenderState;
import com.jme3.math.ColorRGBA;
import com.jme3.renderer.opengl.GLFence;
import com.jme3.renderer.*;
import java.util.Objects;
import com.jme3.scene.Mesh;
import com.jme3.scene.VertexBuffer;
import com.jme3.shader.bufferobject.BufferObject;
import com.jme3.shader.Shader;
import com.jme3.shader.Shader.ShaderSource;
import com.jme3.system.AppSettings;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.Image.Format;
import com.jme3.texture.Texture;
import com.jme3.texture.TextureImage;
import com.jme3.util.NativeObject;
import java.nio.ByteBuffer;
import java.util.EnumMap;
import java.util.EnumSet;

/**
 * Allocation-free adapter from the established Renderer API to an RGI driver.
 * Resources, state caching and execution belong to the driver. The adapter owns
 * no graphics handles and must only be used on its driver's rendering thread.
 * Application contexts create it automatically; use {@link #getRGI()} for
 * low-level extensions. See {@link RGIInterface} for a complete usage example.
 */
public class RGIRenderer implements Renderer {
    @Override
    public void resourceBarrier(int domains) {
        rgi.RGIResourceBarrier(domains);
    }

    private final RGILegacyBackend rgi;
    private final RGIMeshSubmission submission;

    /**
     * Creates an adapter without initializing or taking ownership of the driver.
     * The context remains responsible for initialize, context loss and cleanup.
     * @param rgi driver belonging to this rendering context
     */
    public RGIRenderer(RGIInterface rgi) {
        Objects.requireNonNull(rgi, "rgi");
        if (!(rgi instanceof RGILegacyBackend)) {
            throw new IllegalArgumentException("This device does not implement the engine asset adapter");
        }
        this.rgi = (RGILegacyBackend) rgi;
        submission = new RGIMeshSubmission(this.rgi);
    }

    /**
     * Returns this context's driver without creating a resource or wrapper.
     * @return the same driver supplied at construction
     */
    public final RGIInterface getRGI() {
        return rgi;
    }

    /**
     * Creates the compatibility shadow fitting service on the rendering thread.
     * The owning shadow filter closes it before renderer cleanup.
     * @param assetManager shader assets
     * @return the driver-owned fitting implementation
     */
    public RGISdsmFitter createSdsmFitter(com.jme3.asset.AssetManager assetManager) {
        return rgi.RGICreateSdsmFitter(assetManager);
    }

    @Override
    public void pushDebugGroup(String name) {
        rgi.RGIPushDebugGroup(name);
    }

    @Override
    public void popDebugGroup() {
        rgi.RGIPopDebugGroup();
    }

    @Override
    public void initialize() {
        rgi.RGIInitialize();
    }

    @Override
    public EnumSet<Caps> getCaps() {
        return rgi.RGIGetCaps();
    }

    @Override
    public EnumMap<Limits, Integer> getLimits() {
        return rgi.RGIGetLimits();
    }

    @Override
    public Statistics getStatistics() {
        return rgi.RGIGetStatistics();
    }

    @Override
    public void invalidateState() {
        submission.invalidate();
        rgi.RGIInvalidateState();
    }

    @Override
    public void clearBuffers(boolean color, boolean depth, boolean stencil) {
        rgi.RGIClearBuffers(color, depth, stencil);
    }

    @Override
    public void setBackgroundColor(ColorRGBA color) {
        rgi.RGISetBackgroundColor(color);
    }

    @Override
    @Deprecated
    public void applyRenderState(RenderState state) {
        submission.prepareState(state);
        rgi.RGIApplyRenderState(state);
    }

    @Override
    public void prepareRenderState(RenderState state) {
        submission.prepareState(state);
    }

    @Override
    public void setDepthRange(float start, float end) {
        rgi.RGISetDepthRange(start, end);
    }

    @Override
    public void postFrame() {
        rgi.RGIPostFrame();
    }

    @Override
    public void setViewPort(int x, int y, int width, int height) {
        rgi.RGISetViewPort(x, y, width, height);
    }

    @Override
    public void setClipRect(int x, int y, int width, int height) {
        rgi.RGISetClipRect(x, y, width, height);
    }

    @Override
    public void clearClipRect() {
        rgi.RGIClearClipRect();
    }

    @Override
    @Deprecated
    public void setShader(Shader shader) {
        submission.prepareShader(shader);
        rgi.RGISetShader(shader);
    }

    @Override
    public void prepareShader(Shader shader) {
        submission.prepareShader(shader);
    }

    @Override
    public long getTextureHandle(Texture texture) {
        return rgi.RGIGetTextureHandle(texture);
    }

    @Override
    public void setTextureHandleResident(long handle, boolean resident) {
        rgi.RGISetTextureHandleResident(handle, resident);
    }

    @Override
    public void renderMeshIndirect(com.jme3.scene.Mesh mesh, int lod, BufferObject commands, long byteOffset) {
        renderMeshIndirect(mesh, lod, commands, byteOffset, null);
    }

    @Override
    public void renderMeshIndirect(com.jme3.scene.Mesh mesh, int lod, BufferObject commands, long byteOffset, com.jme3.scene.VertexBuffer[] instanceData) {
        submission.drawIndirect(mesh, lod, commands, byteOffset, 1, instanceData, null, null, null);
    }

    @Override
    public void dispatchCompute(int groupsX, int groupsY, int groupsZ) {
        submission.dispatch(groupsX, groupsY, groupsZ);
    }

    @Override
    public void memoryBarrier(int barriers) {
        rgi.RGIMemoryBarrier(barriers);
    }

    @Override
    public com.jme3.texture.FrameBuffer getCurrentFrameBuffer() {
        return rgi.RGIGetCurrentFrameBuffer();
    }

    @Override
    public int getCurrentFrameBufferSamples() {
        return rgi.RGIGetCurrentFrameBufferSamples();
    }

    @Override
    public void deleteShader(Shader shader) {
        rgi.RGIDeleteShader(shader);
    }

    @Override
    public void deleteShaderSource(ShaderSource source) {
        rgi.RGIDeleteShaderSource(source);
    }

    @Override
    public void copyFrameBuffer(FrameBuffer src, FrameBuffer dst, boolean copyDepth) {
        rgi.RGICopyFrameBuffer(src, dst, copyDepth);
    }

    @Override
    public void copyFrameBuffer(FrameBuffer src, FrameBuffer dst, boolean copyColor, boolean copyDepth) {
        rgi.RGICopyFrameBuffer(src, dst, copyColor, copyDepth);
    }

    @Override
    public void setFrameBuffer(FrameBuffer fb) {
        rgi.RGISetFrameBuffer(fb);
    }

    @Override
    public void setMainFrameBufferOverride(FrameBuffer fb) {
        rgi.RGISetMainFrameBufferOverride(fb);
    }

    @Override
    public void readFrameBuffer(FrameBuffer fb, ByteBuffer byteBuf) {
        rgi.RGIReadFrameBuffer(fb, byteBuf);
    }

    @Override
    public void readFrameBufferWithFormat(FrameBuffer fb, ByteBuffer byteBuf, Image.Format format) {
        rgi.RGIReadFrameBufferWithFormat(fb, byteBuf, format);
    }

    @Override
    public void deleteFrameBuffer(FrameBuffer fb) {
        rgi.RGIDeleteFrameBuffer(fb);
    }

    @Override
    public void setTexture(int unit, Texture tex) throws TextureUnitException {
        rgi.RGISetTexture(unit, tex);
    }

    @Override
    public void setTextureImage(int unit, TextureImage tex) throws TextureUnitException {
        rgi.RGISetTextureImage(unit, tex);
    }

    @Override
    public void modifyTexture(Texture tex, Image pixels, int x, int y) {
        rgi.RGIModifyTexture(tex, pixels, x, y);
    }

    @Override
    public void modifyTexture(com.jme3.texture.Texture2D dest, Image src, int destX, int destY, int srcX, int srcY, int areaW, int areaH) {
        rgi.RGIModifyTexture(dest, src, destX, destY, srcX, srcY, areaW, areaH);
    }

    @Override
    public void updateTexture3DRegion(com.jme3.texture.Texture3D texture, int x, int y, int z, int width, int height, int depth, java.nio.ByteBuffer pixels) {
        rgi.RGIUpdateTexture3DRegion(texture, x, y, z, width, height, depth, pixels);
    }

    @Override
    public void deleteImage(Image image) {
        rgi.RGIDeleteImage(image);
    }

    @Override
    public void updateBufferData(VertexBuffer vb) {
        rgi.RGIUpdateBufferData(vb);
    }

    @Override
    public void updateShaderStorageBufferObjectData(BufferObject bo) {
        rgi.RGIUpdateShaderStorageBufferObjectData(bo);
    }

    @Override
    public void updateUniformBufferObjectData(BufferObject bo) {
        rgi.RGIUpdateUniformBufferObjectData(bo);
    }

    @Override
    public void readBufferData(BufferObject buffer, long byteOffset, ByteBuffer destination) {
        rgi.RGIReadBufferData(buffer, byteOffset, destination);
    }

    @Override
    public void deleteBuffer(VertexBuffer vb) {
        rgi.RGIDeleteBuffer(vb);
    }

    @Override
    public void deleteBuffer(BufferObject bo) {
        rgi.RGIDeleteBuffer(bo);
    }

    @Override
    public void renderMesh(Mesh mesh, int lod, int count, VertexBuffer[] instanceData) {
        submission.draw(mesh, lod, count, instanceData);
    }

    @Override
    public void resetGLObjects() {
        rgi.RGIResetGLObjects();
    }

    @Override
    public void cleanup() {
        rgi.RGICleanup();
    }

    @Override
    public void setDefaultAnisotropicFilter(int level) {
        rgi.RGISetDefaultAnisotropicFilter(level);
    }

    @Override
    public void setAlphaToCoverage(boolean value) {
        rgi.RGISetAlphaToCoverage(value);
    }

    @Override
    public void setMainFrameBufferSrgb(boolean srgb) {
        rgi.RGISetMainFrameBufferSrgb(srgb);
    }

    @Override
    public void setLinearizeSrgbImages(boolean linearize) {
        rgi.RGISetLinearizeSrgbImages(linearize);
    }

    @Override
    public int[] generateProfilingTasks(int numTasks) {
        return rgi.RGIGenerateProfilingTasks(numTasks);
    }

    @Override
    public void deleteProfilingTasks(int... taskIds) {
        rgi.RGIDeleteProfilingTasks(taskIds);
    }

    @Override
    public BufferReadback requestBufferReadback(com.jme3.shader.bufferobject.BufferObject source, long offset, int size) {
        return rgi.RGIRequestBufferReadback(source, offset, size);
    }

    @Override
    public void startProfiling(int taskId) {
        rgi.RGIStartProfiling(taskId);
    }

    @Override
    public boolean isProfilingActive() {
        return rgi.RGIIsProfilingActive();
    }

    @Override
    public void stopProfiling() {
        rgi.RGIStopProfiling();
    }

    @Override
    public long getProfilingTime(int taskId) {
        return rgi.RGIGetProfilingTime(taskId);
    }

    @Override
    public boolean isTaskResultAvailable(int taskId) {
        return rgi.RGIIsTaskResultAvailable(taskId);
    }

    @Override
    public boolean isGpuTimingDisjoint() {
        return rgi.RGIIsGpuTimingDisjoint();
    }

    @Override
    public boolean getAlphaToCoverage() {
        return rgi.RGIGetAlphaToCoverage();
    }

    @Override
    public int getDefaultAnisotropicFilter() {
        return rgi.RGIGetDefaultAnisotropicFilter();
    }

    @Override
    public float getMaxLineWidth() {
        return rgi.RGIGetMaxLineWidth();
    }

    @Override
    public boolean isLinearizeSrgbImages() {
        return rgi.RGIIsLinearizeSrgbImages();
    }

    @Override
    public boolean isMainFrameBufferSrgb() {
        return rgi.RGIIsMainFrameBufferSrgb();
    }

    @Override
    public void setShaderStorageBufferObject(int bindingPoint, BufferObject bufferObject) {
        rgi.RGISetShaderStorageBufferObject(bindingPoint, bufferObject);
    }

    @Override
    public void setUniformBufferObject(int bindingPoint, BufferObject bufferObject) {
        rgi.RGISetUniformBufferObject(bindingPoint, bufferObject);
    }

    @Override
    public void deleteFence(GLFence fence) {
        rgi.RGIDeleteFence(fence);
    }

    @Override
    public void registerNativeObject(NativeObject nativeObject) {
        rgi.RGIRegisterNativeObject(nativeObject);
    }

    @Override
    public Format getBestColorTargetFormat(boolean floatingPoint) {
        return rgi.RGIGetBestColorTargetFormat(floatingPoint);
    }

    @Override
    public Format getBestColorTargetFormat(boolean floatingPoint, boolean highPrecision, boolean withAlpha) {
        return rgi.RGIGetBestColorTargetFormat(floatingPoint, highPrecision, withAlpha);
    }

    @Override
    public Format getBestColorTargetFormat(boolean floatingPoint, boolean highPrecision, boolean withAlpha, boolean supportPackedFloat) {
        return rgi.RGIGetBestColorTargetFormat(floatingPoint, highPrecision, withAlpha, supportPackedFloat);
    }

    @Override
    public Format getBestDepthTargetFormat() {
        return rgi.RGIGetBestDepthTargetFormat();
    }

    @Override
    public Format getBestDepthTargetFormat(boolean floatingPoint, boolean highPrecision, boolean withStencil) {
        return rgi.RGIGetBestDepthTargetFormat(floatingPoint, highPrecision, withStencil);
    }

    @Override
    public void renderMeshCompactedIndirect(com.jme3.scene.Mesh mesh, com.jme3.shader.bufferobject.BufferObject compacted, com.jme3.shader.bufferobject.BufferObject count, com.jme3.shader.bufferobject.BufferObject original, int maxDraws, com.jme3.scene.VertexBuffer[] attributes, int[] sourceVertexCounts) {
        if (rgi.RGIGetCaps().contains(Caps.IndirectDrawCount)) {
            submission.drawIndirect(mesh, 0, compacted, 0, maxDraws, attributes, count, original, sourceVertexCounts);
        } else {
            submission.drawIndirect(mesh, 0, original, 0, maxDraws, attributes, null, null, sourceVertexCounts);
        }
    }

    @Override
    public void renderMeshMultiDrawIndirect(com.jme3.scene.Mesh mesh, com.jme3.shader.bufferobject.BufferObject commands, long byteOffset, int drawCount, com.jme3.scene.VertexBuffer[] instanceData) {
        submission.drawIndirect(mesh, 0, commands, byteOffset, drawCount, instanceData, null, null, null);
    }

    @Override
    public com.jme3.shader.Shader getBindlessShader(com.jme3.shader.Shader original) {
        return rgi.RGIGetBindlessShader(original);
    }

    @Override
    public int setTextureParameter(int unit, com.jme3.texture.Texture texture, com.jme3.shader.Uniform uniform, boolean bindless) throws TextureUnitException {
        return rgi.RGISetTextureParameter(unit, texture, uniform, bindless);
    }

    @Override
    public int getBindlessTextureCount() {
        return rgi.RGIGetBindlessTextureCount();
    }

    @Override
    public long getBindlessTextureBytes() {
        return rgi.RGIGetBindlessTextureBytes();
    }

    @Override
    public void renderMeshMultiDrawIndirect(com.jme3.scene.Mesh mesh, com.jme3.shader.bufferobject.BufferObject commands, long byteOffset, int drawCount, com.jme3.scene.VertexBuffer[] instanceData, int[] sourceVertexCounts) {
        submission.drawIndirect(mesh, 0, commands, byteOffset, drawCount, instanceData, null, null, sourceVertexCounts);
    }

    @Override
    public void shareVertexBufferStorage(VertexBuffer view, BufferObject source) {
        rgi.RGIShareVertexBufferStorage(view, source);
    }
}
