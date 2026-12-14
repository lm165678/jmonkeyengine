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
 * Adapter from the established Renderer API to an RGI driver. Ordinary forwarding
 * and mesh submission do not allocate routing objects.
 * Resources, state caching and execution belong to the driver. The adapter owns
 * no graphics handles and must only be used on its driver's rendering thread.
 * Application contexts create it automatically; use {@link #getRGI()} for
 * low-level extensions. See {@link RGIInterface} for a complete usage example.
 */
public class RGIRenderer implements Renderer {
    @Override
    public boolean renderRetainedMaterial(com.jme3.scene.Geometry geometry, com.jme3.light.LightList lights,
            RenderManager manager, Shader shader) {
        return rgi instanceof RGILegacyBridge
                && ((RGILegacyBridge) rgi).RGILegacyRetainedMaterialDraw(geometry, lights, manager, shader);
    }

    @Override
    public void materialLightingPrepared(Shader shader, com.jme3.material.Material.BindUnits units) {
        if (rgi instanceof RGILegacyBridge) {
            ((RGILegacyBridge) rgi).RGILegacyMaterialLightingPrepared(shader, units);
        }
    }

    @Override
    public void materialDrawCompleted(Shader shader) {
        if (rgi instanceof RGILegacyBridge) {
            ((RGILegacyBridge) rgi).RGILegacyMaterialDrawCompleted(shader);
        }
    }

    @Override
    public boolean prepareRetainedMaterial(com.jme3.scene.Geometry geometry, RenderManager manager,
            Shader shader, com.jme3.material.Material.BindUnits units) {
        return rgi instanceof RGILegacyBridge
                && ((RGILegacyBridge) rgi).RGILegacyRetainedMaterial(geometry, manager, shader, units);
    }

    @Override
    public void materialInputsPrepared(Shader shader, com.jme3.material.Material.BindUnits units) {
        if (rgi instanceof RGILegacyBridge) {
            ((RGILegacyBridge) rgi).RGILegacyMaterialInputsPrepared(shader, units);
        }
    }

    @Override
    public boolean renderRetainedGeometry(com.jme3.scene.Geometry geometry,
            com.jme3.renderer.RenderManager manager) {
        return rgi instanceof RGILegacyBridge
                && ((RGILegacyBridge) rgi).RGILegacyRetainedGeometry(geometry, manager);
    }

    @Override
    public GeometryScope beginGeometrySource(com.jme3.scene.Geometry geometry) {
        return rgi instanceof RGILegacyBridge
                ? ((RGILegacyBridge) rgi).RGILegacyGeometrySource(geometry) : null;
    }

    @Override
    public GeometryScope beginGeometrySource(com.jme3.scene.Geometry geometry, String technique) {
        return rgi instanceof RGILegacyBridge
                ? ((RGILegacyBridge) rgi).RGILegacyGeometrySource(geometry, technique) : null;
    }

    @Override
    public java.util.List<com.jme3.shader.Uniform> getShaderUniformBindings(Shader shader) {
        return rgi instanceof RGILegacyBridge
                ? ((RGILegacyBridge) rgi).RGILegacyUniformBindings(shader) : shader.getBoundUniformsView();
    }

    @Override
    public void resourceBarrier(int domains) {
        rgi.RGIResourceBarrier(domains);
    }

    private RGILegacyBackend rgi;
    private RGIMeshSubmission submission;
    private Thread routingOwner = Thread.currentThread();
    private RecordingScope activeScope;
    private boolean routeTransition;
    private boolean routingClosed;
    private long routeGeneration;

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
     * Returns the active backend without creating a resource or wrapper. During
     * an explicit recording scope this is its recorder, including for low-level
     * FrameGraph callers. Do not cache this result across routing boundaries.
     * @return active backend, or the original driver outside recording scopes
     */
    public final RGIInterface getRGI() {
        return rgi;
    }

    /**
     * Reconnects a long-lived editor facade after its former device was closed.
     * Call only on its owner thread between frames. Old recording routes and
     * native resources cannot be carried across this boundary.
     * <pre>{@code
     * // 第一步：在渲染线程释放旧设备的渲染路径和资源。
     * manager.cleanupRenderPaths();
     * cleanup();
     * // 第二步：接入新设备后重新设置主帧缓冲，再恢复渲染。
     * initializeReplacement(nextBackend);
     * setMainFrameBufferOverride(panelTarget);
     * }</pre>
     * @param backend fresh, uninitialized backend owned by this facade
     */
    protected final void initializeReplacement(RGILegacyBackend backend) {
        checkRoutingThread();
        requireRoutingBoundary();
        if (!routingClosed || backend == rgi) {
            throw new IllegalStateException("Close the old device before installing a new backend");
        }
        rgi = Objects.requireNonNull(backend, "backend");
        submission = new RGIMeshSubmission(backend);
        initialize();
    }

    /**
     * Prepares an optional, explicitly owned recording route for this fixed facade.
     * RenderManager and initialized processors keep the same Renderer object.
     * Each route has independent mesh-submission bindings; the ordinary driver's
     * pending bindings are restored when its scope ends. No native state is saved,
     * replayed, initialized, or destroyed by this API.
     *
     * <p>Create/open/close on this facade's current initialization thread (its
     * construction thread before initialize). Open only at a controlled frame
     * boundary after direct submissions have ended. Nesting is rejected. The
     * caller must begin/seal/cancel the recorder's command list separately, and
     * finish or explicitly suspend the scope before device replay/readback.
     * Presentation, profiling and cleanup remain outside the recording scope.
     * A recorder may reject unsupported operations; this facade never silently
     * forwards them to the original driver.</p>
     *
     * <p>One route and one mesh adapter are allocated here; each open allocates a
     * one-use scope. There is no per-draw lookup, synchronization or allocation.
     * Routes own no backend/native resources. Close a route after its scopes end
     * to release its adapter references. Initialize/reset/cleanup invalidate old
     * routes; create new routes for the new device generation. This is a low-level
     * diagnostic boundary, not a Bypass option or application thread migration.</p>
     *
     * <pre>{@code
     * // 第一步：在设备线程保存设备接口，创建固定 facade 的录制路由。
     * RGIRenderer facade = (RGIRenderer) renderManager.getRenderer();
     * RGIInterface device = facade.getRGI();
     * try (RGIRenderer.RecordingRoute route = facade.createRecordingRoute(recorder)) {
     *     // 第二步：由 recorder 自己开始本批录制，然后进入受控帧边界。
     *     // recorder.begin(list);  // 使用所选 recorder 的批次 API。
     *     try (RGIRenderer.RecordingScope ignored = route.open()) {
     *         // 已初始化的 processor 和 FrameGraph 仍使用同一个 facade。
     *         renderManager.renderViewPort(viewPort, tpf);
     *         // facade.getRGI() 此时是 recorder，不是 device。
     *     }
     *     // 第三步：即使上面抛异常，finally 也先恢复原 driver 的路由。
     *     // 成功则 recorder.seal/end，失败则 cancel/discard，均由调用者负责。
     *     // 第四步：在原设备线程回放，恢复所需目标/状态后再呈现和查询。
     *     // list.execute(playback);  // 取决于 recorder 的资源/回放契约。
     * }
     * // route.close 不会关闭 recorder；其 CPU/GPU 资源由所属模块另行退休。
     * }</pre>
     * @param recorder a different backend implementing the legacy asset bridge
     * @return reusable route, owned by this facade and its routing thread
     */
    public final RecordingRoute createRecordingRoute(RGIInterface recorder) {
        checkRoutingThread();
        requireRoutingBoundary();
        if (routingClosed) {
            throw new IllegalStateException("Initialize the renderer before creating another recording route");
        }
        if (!(recorder instanceof RGILegacyBackend) || recorder == rgi) {
            throw new IllegalArgumentException("A distinct legacy recording backend is required");
        }
        routeTransition = true;
        try {
            RGILegacyBackend backend = (RGILegacyBackend) recorder;
            return new RecordingRoute(backend, new RGIMeshSubmission(backend), routeGeneration);
        } finally {
            routeTransition = false;
        }
    }

    private void checkRoutingThread() {
        if (Thread.currentThread() != routingOwner) {
            throw new IllegalStateException("Recording routes belong to the facade's device thread");
        }
    }

    private void requireRoutingBoundary() {
        if (activeScope != null || routeTransition) {
            throw new IllegalStateException("Recording routes cannot be nested or changed during a transition");
        }
    }

    /** Explicit route ownership; closing does not close its backend or native resources. */
    public final class RecordingRoute implements AutoCloseable {
        private RGILegacyBackend backend;
        private RGIMeshSubmission meshSubmission;
        private final long generation;
        private boolean closed;

        private RecordingRoute(RGILegacyBackend backend, RGIMeshSubmission submission, long generation) {
            this.backend = backend;
            meshSubmission = submission;
            this.generation = generation;
        }

        /**
         * Activates this route at a frame boundary; only the owning thread may
         * open/close it. Closed or previous-generation routes cannot be reused.
         * @return one-use scope whose close restores the original facade pointers
         */
        public RecordingScope open() {
            checkRoutingThread();
            requireRoutingBoundary();
            if (closed || routingClosed || generation != routeGeneration) {
                throw new IllegalStateException("Recording route is closed or belongs to an old generation");
            }
            RecordingScope scope = new RecordingScope(this, rgi, submission);
            rgi = backend;
            submission = meshSubmission;
            activeScope = scope;
            return scope;
        }

        /** Releases route references after its active scope ends; idempotent on its owner thread. */
        @Override
        public void close() {
            checkRoutingThread();
            requireRoutingBoundary();
            closed = true;
            backend = null;
            meshSubmission = null;
        }
    }

    /** One-use frame routing scope; close restores pointers even when recording threw. */
    public final class RecordingScope implements AutoCloseable {
        private final RecordingRoute route;
        private final RGILegacyBackend previousBackend;
        private final RGIMeshSubmission previousSubmission;
        private RecordingSuspension suspension;
        private boolean closed;

        private RecordingScope(RecordingRoute route, RGILegacyBackend previousBackend,
                RGIMeshSubmission previousSubmission) {
            this.route = route;
            this.previousBackend = previousBackend;
            this.previousSubmission = previousSubmission;
        }

        /**
         * Temporarily restores the original device route for a synchronous
         * boundary, then resumes this same recording scope when the returned
         * token closes. Its recording adapter's pending shader and render state
         * remain independent from direct device submissions during suspension.
         * No command is sealed, executed, flushed or waited by this operation.
         *
         * <p>Use only on the owning thread after the recorder has established a
         * command boundary. The caller must execute preceding commands before
         * reading their results and resume through its adapter's continuation
         * protocol, preserving pending draw state and resource ownership.
         * There is at most one suspension per scope at a time. While suspended,
         * other routes, scopes and renderer lifecycle changes remain forbidden;
         * the original scope still owns this facade. One token is allocated per
         * boundary, with no change to ordinary draw forwarding. This is a
         * same-thread diagnostic API, not cross-thread context transfer.</p>
         *
         * <pre>{@code
         * // 第一步：已有受控录制 scope，在同步读回点先封存当前批次。
         * // 使用适配器的前缀封存协议，保留续录所需的 pending state 和资源。
         * try (RGIRenderer.RecordingSuspension ignored = scope.suspend()) {
         *     // 第二步：facade.getRGI() 暂时返回原 driver，仍在原设备线程。
         *     // 先通过 tracked replay 提交此前命令，并处理完成与资源退休。
         *     facade.readFrameBuffer(target, pixels);
         *     // 第三步：成功读回后，由适配器恢复续录；不能清空仍在使用的绘制状态。
         * }
         * // 第四步：同一个 scope 恢复录制，前后 processor/Renderer 身份不变。
         * // 若上传/回放/读回抛异常，token 仍恢复路由；外层 scope 的 finally
         * // 再恢复原 driver，调用者取消失败批次。此 API 不重试失败命令。
         * }</pre>
         *
         * @return owner-thread token whose close resumes this scope
         * @throws IllegalStateException if this scope is closed, suspended,
         *         stale, or accessed on another thread
         */
        public RecordingSuspension suspend() {
            checkRoutingThread();
            requireActive();
            if (suspension != null) {
                throw new IllegalStateException("Recording suspension cannot be nested");
            }
            RecordingSuspension token = new RecordingSuspension(this);
            rgi = previousBackend;
            submission = previousSubmission;
            suspension = token;
            return token;
        }

        private void requireActive() {
            if (closed || activeScope != this || route.closed || routingClosed
                    || routeTransition || route.generation != routeGeneration) {
                throw new IllegalStateException("Recording scope is closed or no longer owns this generation");
            }
        }

        /**
         * Restores the original route without backend callbacks; idempotent on
         * its owner thread. An outstanding suspension is invalidated as well;
         * closing that token later cannot revive this scope.
         */
        @Override
        public void close() {
            checkRoutingThread();
            if (closed) {
                return;
            }
            if (activeScope != this || route.closed) {
                throw new IllegalStateException("Recording scope no longer owns the active route");
            }
            rgi = previousBackend;
            submission = previousSubmission;
            activeScope = null;
            closed = true;
            if (suspension != null) {
                suspension.closed = true;
                suspension = null;
            }
        }
    }

    /** One-use synchronous device boundary owned by a recording scope and its thread. */
    public final class RecordingSuspension implements AutoCloseable {
        private final RecordingScope scope;
        private boolean closed;

        private RecordingSuspension(RecordingScope scope) {
            this.scope = scope;
        }

        /**
         * Resumes the same recorder without backend calls. Idempotent on its
         * owning thread, including after the outer scope has already closed.
         */
        @Override
        public void close() {
            checkRoutingThread();
            if (closed) {
                return;
            }
            scope.requireActive();
            if (scope.suspension != this) {
                throw new IllegalStateException("Suspension no longer owns this recording scope");
            }
            rgi = scope.route.backend;
            submission = scope.route.meshSubmission;
            scope.suspension = null;
            closed = true;
        }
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
        requireRoutingBoundary();
        routeTransition = true;
        routeGeneration++;
        try {
            rgi.RGIInitialize();
            routingOwner = Thread.currentThread();
            routingClosed = false;
        } finally {
            routeTransition = false;
        }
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
    public void prepareBufferObject(BufferObject buffer) {
        if (rgi instanceof RGILegacyBridge) {
            ((RGILegacyBridge) rgi).RGILegacyPrepareBuffer(buffer);
        }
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
        requireRoutingBoundary();
        routeTransition = true;
        routeGeneration++;
        try {
            rgi.RGIResetGLObjects();
        } finally {
            routeTransition = false;
        }
    }

    @Override
    public void cleanup() {
        requireRoutingBoundary();
        routeTransition = true;
        routingClosed = true;
        routeGeneration++;
        try {
            rgi.RGICleanup();
        } finally {
            routeTransition = false;
        }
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
    public boolean copyCompressedBlocks(com.jme3.shader.bufferobject.BufferObject source,
            com.jme3.texture.Texture2D atlas, int x, int y, int width, int height) {
        com.jme3.texture.Image image = atlas.getImage();
        if (image.hasMipmaps() || atlas.getMinFilter().usesMipMapLevels() || image.getMultiSamples() > 1
                || width <= 0 || height <= 0 || x < 0 || y < 0 || ((x | y | width | height) & 3) != 0
                || x > image.getWidth() - width || y > image.getHeight() - height) {
            throw new IllegalArgumentException("Expected an aligned block region in a single-level atlas");
        }
        switch (image.getFormat()) {
            case DXT1:
            case DXT5:
            case RGTC2:
                break;
            default:
                throw new IllegalArgumentException("Expected BC1, BC3 or unsigned BC5");
        }
        int bytes = Math.multiplyExact(Math.multiplyExact(width / 4, height / 4),
                2 * image.getFormat().getBitsPerPixel());
        if (bytes > source.getDataSize()) {
            throw new IllegalArgumentException("Truncated GPU block buffer");
        }
        return rgi.RGICopyCompressedBlocks(source, atlas, x, y, width, height, bytes);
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
