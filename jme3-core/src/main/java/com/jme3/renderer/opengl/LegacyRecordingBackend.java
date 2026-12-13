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

import com.jme3.material.RenderState;
import com.jme3.renderer.Caps;
import com.jme3.renderer.Limits;
import com.jme3.renderer.Statistics;
import com.jme3.renderer.rgi.RGIBuffer;
import com.jme3.renderer.rgi.RGICommandContext;
import com.jme3.renderer.rgi.RGICommandList;
import com.jme3.renderer.rgi.RGIGraphicsPipeline;
import com.jme3.renderer.rgi.RGILegacyBackend;
import com.jme3.renderer.rgi.RGILegacyBridge;
import com.jme3.renderer.rgi.RGIShaderBindings;
import com.jme3.renderer.rgi.RGIShaderProgram;
import com.jme3.renderer.rgi.RGIVertexInput;
import com.jme3.scene.Mesh;
import com.jme3.scene.VertexBuffer;
import com.jme3.shader.Shader;
import com.jme3.shader.Uniform;
import com.jme3.shader.VarType;
import com.jme3.shader.bufferobject.BufferObject;
import com.jme3.texture.FrameBuffer;
import com.jme3.texture.Image;
import com.jme3.texture.Texture;
import com.jme3.texture.TextureImage;
import java.nio.ByteBuffer;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.HashMap;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Objects;
import java.util.WeakHashMap;

/**
 * Internal producer-side adapter for ordinary Material draw and compute submissions.
 * Construct on the producing thread from safely published device capabilities,
 * then give it to RGIRenderer and RenderManager. Material/Geometry never cross
 * into playback: commands reference immutable numerical, program-source, raster
 * and mesh-input versions. CPU-owned 2D/3D/cube/array uploads freeze pixels and sampling
 * state; external GPU-written contents require a separate explicit import. Static mesh versions are reused independently of
 * the original buffer's dirty flag. Image and sampling caches use weak identity
 * keys (4096 live source keys each), avoiding mutable pixel-based Image.hashCode.
 * Repeated dirty notifications for CPU-only images up to 64 KiB reuse storage
 * only after comparing every captured byte and layout field. Any framebuffer/
 * shader-image exposure or ordered GPU patch disables that reuse; changed pixels
 * still create independent versions. Source dirty flags/cursors stay untouched.
 * Samplers reused on another unit validate their complete mutable source state
 * and current storage identity before bypassing image-cache lookup. Retained
 * superseded allocations cannot become current merely because metadata matches.
 * No method invokes GL.
 *
 * <p>This slice records ordinary draws plus ordered framebuffer binds, independent
 * clears and color/depth rectangle copies. Publish a caller-owned output epoch
 * with setOutputTarget before recording: null framebuffer means that declared
 * output (or the producer main override), never an implicit window/FBO choice.
 * Offscreen attachment allocations are shared with subsequent texture sampling.
 * Target command descriptors retain the existing layout/output lease directly
 * in their command scope instead of registering another native resource version.
 * Scope ownership still checks the exact descriptor identity. Readback requests
 * keep their independently registered target dependency and prefix lifetime.
 * Ordered local raster writes also permit legacy sampling of their subresources,
 * including partial atlas updates. This records GPU production, not proof of
 * fragment or UV coverage: unwritten texels retain OpenGL's undefined contents.
 * Copy/load dependencies still require complete initialization; raster production
 * never promotes those initialization bits. Complete clears/copies or cold CPU
 * initialization define subresources. A new local allocation with no CPU pixels
 * may be bound without promising initialized contents, as in ordinary OpenGL;
 * external native contents cannot be imported this way. Unknown GPU LOAD,
 * attachment feedback, integer/multisample samplers, sampler arrays and bindless work are
 * unsupported. Explicit mip/face/layer views retain their captured attachment
 * layout. Scissor is captured for clear and emitted before copy even without a
 * draw. Copy does not switch the current target or generate mipmaps.</p>
 *
 * <p>Create a device-owned recording session, safely publish it to its one
 * producer, and create lists through this adapter. Sealed lists retain immutable
 * versions independently of source unload or producer close. The device's shared
 * completion tracker holds native resource versions until GPU completion. CPU
 * draw/pipeline descriptors belong to their command batch rather than separate
 * native resource registry entries. Superseded resource versions return credits
 * only after successful native and CPU cleanup. At most eight producer sessions
 * share playback-wide budgets. Exhaustion is explicit backpressure: finish and
 * drain completed work before retrying outside the failed recording; recording
 * never waits for GPU work. Constructors without a session retain their older
 * caller-owned, cumulative-budget behavior solely for isolated diagnostics.</p>
 *
 * <p>After a session's immutable program is linked, the device publishes active
 * uniform names. Numerical capture then uses only those names, preserving prefix
 * history and link-time defaults. Cold programs and non-session diagnostics still
 * capture every typed value. Source-layout changes rebuild the capture plan;
 * source-definition changes create a new program version. This optimization does
 * not mutate source uniforms. Producer texture/sampler state remains complete;
 * linked draws retain/replay only active sampler units and wrappers sharing their
 * storage, in original binding order. Cold programs retain all units. Shared-image
 * sampling effects and link/import default units remain intact. Shader-image
 * views independently retain only their linked active units, including captured
 * access, mip and layer state. Unrelated prior compute bindings do not invalidate
 * a graphics binding cache entry. Unchanged numerical snapshots reuse their
 * retained state; comparison includes raw floating-point bits and both the Java
 * matrix and packed upload storage, regardless of source dirty flags. A session
 * caches up to 4096 capture positions per program from its preceding batch, with
 * aggregate limits of 8192 retained positions and 8 MiB payload per producer.
 * Reuse checks current values during the source-layout traversal, including
 * inactive handle flags after an earlier mismatch. Changed ordering or array
 * prefixes fall back to normal capture. Unused
 * positions are retired at batch end; program replacement, deletion and close
 * drop the cache. GPU ownership still delays actual reclamation. Consecutive
 * draws reuse unchanged pipeline and vertex-input commands inside one batch;
 * an intervening command or a new batch forces complete state publication.
 * Each program reuses its last unchanged fixed-state descriptor; a caller's
 * mutable render state is compared before reuse and cloned when its effective
 * state changes.
 * Compatible binding descriptors are weakly cached at those positions; matching
 * checks resource identity, unit order and buffer layout. A collected descriptor
 * is rebuilt, so this cache cannot prolong obsolete texture-payload ownership.
 * Optional {@code -Djme3.rgi.reportUniformCache=true} prints producer-only reuse
 * counts and first mismatching names at close. Set it before constructing the
 * backend; it defaults off and its diagnostic overhead is not FPS evidence.</p>
 *
 * <p>Material-owned CPU UBO parameters freeze whole-buffer versions and block
 * names/slots. A shared live 64 MiB/1024-version budget bounds these payloads. Complete CPU contents are required; GPU-written buffers and
 * SSBO aliases with these CPU-only UBO versions are rejected in either order.
 * Shared buffers/slots preserve the
 * legacy block traversal and final binding state. The original driver supports
 * eight UBO slots; native reflection validates complete active-block coverage
 * and minimum storage size before any playback upload.</p>
 *
 * <p>Compute uses frozen bindings without a graphics pipeline, vertex input or
 * framebuffer. Cold SSBOs establish one canonical execution allocation from a
 * complete CPU baseline; later uploads contain only notified dirty ranges.
 * GPU writes remain in that allocation between bindings. Successful command
 * recording consumes source dirty flags, while native IDs remain source-owned.
 * A changed byte length or usage hint with a notified complete CPU update creates
 * another retained allocation; earlier commands keep their previous allocation.
 * Partial/unnotified replacements and external native imports are rejected.
 * Debug-name changes do not replace GPU contents; this slice keeps the allocation's
 * initial native debug label. A 64 MiB/1024-storage budget and bounded upload payloads
 * participate in the same CPU/GPU retention as draws. Images share the existing
 * texture/attachment storage; typed views freeze access, level and layer.
 * Shader writes record production intent without claiming invocation coverage.
 * Caller barriers are recorded as neutral commands and executed on the device.
 * Buffer reads use the same synchronous prefix host as framebuffer reads.</p>
 *
 * <p>Shared vertex attributes and indirect commands use those same canonical
 * SSBO allocations. Attribute layouts freeze without copying their CPU placeholder
 * data; execution aliases own no native allocation. Command, count and statistics
 * byte ranges are validated, while GPU-produced index/instance/base-instance values
 * retain the ordinary OpenGL command-validity contract. They are never inferred
 * from a CPU shadow or from buffer capacity. Indirect work does not establish
 * initialized attachment coverage. Single, multiple and count-buffer indirect
 * submissions preserve the original device capability checks.</p>
 *
 * <p>CPU vertex/index payloads are interned per source buffer revision and layout,
 * independently of input views. Different shadow cascades, selected index buffers
 * and GPU instance-storage epochs reuse unchanged CPU buffers and their one device
 * mirror. The vertex-byte budget charges these unique versions; input views have
 * a separate bounded count. Current views and recorded/GPU work retain their
 * dependencies, so superseding a version does not delete an in-flight buffer.
 * Diagnostics distinguish capturedVertexVersions (input views),
 * capturedVertexBufferVersions (unique CPU buffers) and capturedVertexBytes
 * (cumulative unique payload copies). Session VERTEX_BUFFER credits represent
 * live payload bytes, returned only after successful native and CPU cleanup.</p>
 *
 * <p>Explicit deletion of a CPU source retires its recorded versions and detaches
 * affected producer bindings; sealed lists and GPU work retain the old versions
 * until completion. Reusing the source creates new versions. Deleting a framebuffer
 * does not delete its independently owned attachment textures; deleting a borrowed
 * vertex alias does not delete its canonical buffer. A deleted alias must be shared
 * again before reuse. These operations never issue native calls on the producer.</p>
 * <p>In a retained session, {@code source.dispose()} also queues retirement even
 * for sources without native IDs. The next producer API call drains these notices;
 * a disposing worker only enqueues metadata. Reusing the source subscribes its new
 * versions again. Session shutdown removes subscriptions; in-flight versions still
 * obey the same completion rules.</p>
 *
 * <p>Destructible clones carry native names, not CPU source identity. An unknown
 * unuploaded object/clone (ID -1) is a no-op, never an identity match with another
 * unuploaded source. Objects or clones with native names require deletion on their
 * existing device owner and are rejected here; native import/cross-mode transfer
 * is not provided. Private execution mirrors remain registered with the original
 * native object manager and are deleted/unregistered by their device owner once.</p>
 *
 * <pre>{@code
 * // 第一步：生产线程结束本批录制；已封存的命令仍持有原资源版本。
 * backend.end();
 * // 第二步：删除源的录制版本；无需等待 GPU，也不会删除源的 CPU 数据。
 * backend.RGIDeleteBuffer(mesh.getBuffer(VertexBuffer.Type.Position));
 * // 也可沿用普通源对象的释放入口；后续 producer 调用会处理退休通知。
 * mesh.getBuffer(VertexBuffer.Type.Position).dispose();
 * backend.RGIDeleteFrameBuffer(offscreen); // 附件纹理由其独立所有者管理。
 * // 第三步：下一批正常重新 prepare/bind/render，会建立新的资源版本。
 * // 设备线程按原有 completion 退休协议回收旧镜像；不要把原生销毁副本交给 producer。
 * }</pre>
 *
 * <pre>{@code
 * // 第一步：在已打开的录制 scope 中，沿用 Material 的计算路径生成矩阵和命令。
 * cullingMaterial.dispatchCompute(renderManager, groups, 1, 1);
 * Renderer renderer = renderManager.getRenderer();
 * // 第二步：保留原来的 GPU 写入屏障，不同步读回实例数量。
 * renderer.resourceBarrier(RGIBarrier.STORAGE_BUFFER | RGIBarrier.VERTEX_BUFFER
 *         | RGIBarrier.INDIRECT_COMMAND);
 * // 第三步：原绘制材质已绑定后，将属性布局关联同一 GPU 存储并提交间接绘制。
 * renderer.shareVertexBufferStorage(instanceLayout, transformBuffer);
 * renderer.renderMeshIndirect(mesh, 0, commandBuffer, 0, new VertexBuffer[]{instanceLayout});
 * // 第四步：封存并执行本批，等待完成后回收；不单独 dispose 共享属性视图。
 * // 完整真实场景入口见 TestRGISceneRecording 的 GPUScene 对照诊断。
 * }</pre>
 *
 * <p>Texture2D modifyTexture records a frozen level-zero rectangle and the
 * legacy unit-zero binding side effect. Complete CPU initialization or preceding
 * defining commands establish untouched pixels; unknown partial destinations
 * reject. Sampling, patches and later framebuffer views share one allocation
 * for that source revision. GPU writes do not mutate its CPU initialization or
 * other revision snapshots. Batches containing patches and their successors
 * must execute in producer order; cancellation requires a new producer/seed.
 * Transfers use the existing driver conversions and do not regenerate mips.</p>
 *
 * <p>Each program version accumulates numerical array-prefix uploads. Every
 * draw freezes the effective history, including earlier longer-array tails.
 * Cold programs resolve never-written elements from mirror link-time defaults.
 * Already-native source programs require an explicit device-owner UniformSeed;
 * importing it starts a new program version, outside an active recording. Source
 * native writes must not interleave with that logical version; seed again at
 * the next direct-to-recording ownership boundary. Seed/history payload capture
 * has a shared live 64 MiB budget, with 1 MiB per effective state, 64 live program
 * versions and 1024 pending batches. The session returns retired state credits
 * after its dependent GPU uses finish; seed imports remain capped per producer.</p>
 *
 * <p>Cancellation or failure invalidates dependent successors. Recreate the
 * producer and establish a new cold/seeded history; an earlier independent batch
 * can still execute. Do not reuse a pending list outside this adapter. Closing
 * the producer releases its caches without invalidating earlier sealed values.</p>
 *
 * <pre>{@code
 * // 第一步：设备线程 playback.createRecordingSession(producerThread)，安全发布 session。
 * // 生产线程创建适配器；caps/limits 来自设备线程安全发布的副本。
 * LegacyRecordingBackend backend = new LegacyRecordingBackend(
 *         session, caps, limits, true, 16 * 1024 * 1024L, 64 * 1024 * 1024L);
 * RenderManager manager = new RenderManager(new RGIRenderer(backend));
 * RGICommandList list = backend.newCommandList();
 * // 中途切换时：设备线程先 captureUniformSeed(sourceShader)，再安全发布 seed。
 * // producer 调用 backend.importUniformSeed(sourceShader, seed)；从启动录制无需 seed。
 * // 第二步：仍从正常 Material/Geometry 入口录制，矩阵由 RenderManager 更新。
 * // 设备线程先 declareCallerOwnedOutput(target, width, height, epoch)，安全发布 output。
 * backend.setOutputTarget(output);
 * backend.begin(list);
 * try {
 *     manager.setCamera(camera, false);
 *     manager.renderGeometry(geometry);
 *     backend.end();
 * } catch (RuntimeException | Error failure) {
 *     backend.cancel();
 *     throw failure;
 * }
 * // 第三步：发布封存列表，设备线程调用 list.tryExecuteTrackedResources(driver, playback)。
 * // 返回 null 表示 GPU 持有预算背压；列表仍封存，由调用方稍后重试。
 * // 可录制 backend.RGISetFrameBuffer(offscreen)、RGIClearBuffers、RGICopyFrameBuffer。
 * // 切回 backend.RGISetFrameBuffer(null) 后，普通 Material 可采样刚写入的附件。
 * // atlas 可用局部 viewport/scissor 绘制后采样，无需隐式清空；材质须避开未写 texel。
 * // 这种写来源不等于全图已初始化，后续 copy/load 和局部 CPU patch 仍要求完整定义。
 * // 第四步：源 Geometry 可以继续修改；producer.close() 后安全发布停止状态。
 * // 设备线程 poll/retire completion，再 playback.drainRetiredResources()，最后 close。
 * // backend.close() 仅清生产侧缓存，不销毁已封存列表的数值或设备资源。
 * // 可选：material.setTexture("ColorMap", cpuOwnedTexture2D); 使用原有 J3MD。
 * // Texture3D/CubeMap/TextureArray 同样通过原材质声明录制；每层/面都需完整 CPU 数据。
 * // 局部上传：renderer.modifyTexture(atlas, cpuPixels, dstX, dstY, srcX, srcY, w, h);
 * // 已初始化 atlas 的 patch、采样及后续 FBO 视图共享同一执行 allocation，按生产顺序消费。
 * // UBO：material.setUniformBufferObject("TestStruct1", cpuOwnedBuffer);
 * // 使用现有 J3MD UniformBufferObject 声明；修改后调用 setUpdateNeeded() 或结构 update()。
 * // Compute 示例使用 jme3-examples 的既有 J3MD；同样从普通 Material 入口录制。
 * Material compute = new Material(assetManager, "Materials/FrameGraph/VersionCompute.j3md");
 * compute.setShaderStorageBufferObject("Values", cpuInitializedBuffer);
 * compute.setBoolean("Increment", false);
 * compute.dispatchCompute(manager, 1, 1, 1);
 * manager.getRenderer().resourceBarrier(RGIBarrier.STORAGE_BUFFER | RGIBarrier.BUFFER_TRANSFER);
 * // 已安装 readback host 时可同步读取；实际传递到设备的是独立结果缓冲。
 * manager.getRenderer().readBufferData(cpuInitializedBuffer, 0, directResult);
 * // 局部 CPU 写入只标记对应 region 并 setUpdateNeeded(false)，不重传 GPU 已改写的其余字节。
 * }</pre>
 */
final class LegacyRecordingBackend implements RGILegacyBackend, RGILegacyBridge, AutoCloseable {
    private static final boolean REPORT_UNIFORM_CACHE = Boolean.getBoolean("jme3.rgi.reportUniformCache");
    private final Map<String, Long> uniformCacheMisses = REPORT_UNIFORM_CACHE ? new java.util.HashMap<>() : null;
    private long uniformCacheHits;
    private final Thread producer = Thread.currentThread();
    private final EnumSet<Caps> caps;
    private final EnumMap<Limits, Integer> limits;
    private final Statistics statistics = new Statistics();
    private final boolean linearizeSrgb;
    private final long maximumVertexBytes;
    private final long maximumImageBytes;
    private final WeakHashMap<Shader, Program> programs = new WeakHashMap<>();
    private final WeakHashMap<VertexBuffer[], java.util.List<Input>> inputs = new WeakHashMap<>();
    private final WeakIdentityMap<VertexBuffer, LegacyVertexBufferSnapshot[]> cpuVertices = new WeakIdentityMap<>();
    private final WeakIdentityMap<Image, EnumMap<Texture.Type, LegacyImageVersion>> images = new WeakIdentityMap<>();
    // Access order moves an existing binding to the tail without allocating a new map node.
    private final Map<Integer, LegacyTextureSnapshot<LegacyTextureStorage>> textures = new LinkedHashMap<>(16, 0.75f, true);
    private final Map<Integer, TextureSlot> textureSlots = new HashMap<>();
    private final Map<Integer, TextureSlot> imageSlots = new HashMap<>();
    private final java.util.Set<LegacyTextureStorage> pendingStorageChanges =
            java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
    private final WeakIdentityMap<Texture, LegacyTextureSnapshot<LegacyTextureStorage>> samplingVersions = new WeakIdentityMap<>();
    private long imageVersions;
    private long imageBytes;
    private long patchBytes;
    private LegacyRenderTargets.Output output;
    private boolean mainFrameBufferSrgb;
    private boolean initialMainFrameBufferSrgb;
    private FrameBuffer frameBuffer;
    private FrameBuffer mainOverride;
    private LegacyRenderTargets.Target boundTarget;
    private boolean targetBound;
    private final WeakIdentityMap<FrameBuffer, LegacyRenderTargets.Layout> targets = new WeakIdentityMap<>();
    private final WeakIdentityMap<Image, EnumMap<Texture.Type, LegacyTextureStorage>> gpuImages = new WeakIdentityMap<>();
    private long gpuBytes;
    private long renderbufferBytes;
    private int gpuVersions;
    private int targetVersions;
    private final float[] clearColor = {0, 0, 0, 0};
    private long bufferBytes;
    private long bufferVersions;
    private final WeakIdentityMap<BufferObject, LegacyBufferObjectSnapshot> uniformBuffers = new WeakIdentityMap<>();
    private final WeakIdentityMap<BufferObject, Boolean> uniformRoles = new WeakIdentityMap<>();
    private final WeakIdentityMap<BufferObject, LegacyBufferStorage> storageBuffers = new WeakIdentityMap<>();
    private final WeakIdentityMap<VertexBuffer, SharedVertex> sharedVertices = new WeakIdentityMap<>();
    private final WeakIdentityMap<VertexBuffer, Boolean> detachedAliases = new WeakIdentityMap<>();
    private Object vertexAliasLayout = new Object();
    private final WeakHashMap<com.jme3.renderer.rgi.RGIResource, Boolean> deletedVersions = new WeakHashMap<>();
    private final WeakHashMap<LegacyBufferStorage, Boolean> storageVersions = new WeakHashMap<>();
    private final Map<Integer, ImageBinding> imageBindings = new LinkedHashMap<>();
    private Map<Integer, LegacyTextureSnapshot<LegacyTextureStorage>> capturedTextures = java.util.Collections.emptyMap();
    private Map<Integer, ImageBinding> capturedImages = java.util.Collections.emptyMap();
    private long storageBufferBytes;
    private long storageUploadBytes;
    private int storageBufferVersions;
    private final RecordingContext commands = new RecordingContext();
    private RGICommandList active;
    private boolean closed;
    private boolean synchronousBoundary;
    private boolean drainingDisposals;
    private ReadbackHost readbackHost;
    private com.jme3.renderer.rgi.RGIResource continuationRoots;
    final LegacyRecordingSession session;
    private final java.util.IdentityHashMap<Program, LegacyRecordingSession.UniformState> states = new java.util.IdentityHashMap<>();
    private static final int MAX_CACHED_UNIFORMS_PER_PROGRAM = 4096;
    private static final int MAX_CACHED_UNIFORM_POSITIONS = 8192;
    private static final long MAX_CACHED_UNIFORM_BYTES = 8 * 1024 * 1024L;
    private int cachedUniformPositions;
    private long cachedUniformBytes;
    private final WeakHashMap<Shader, UniformSeed> seeds = new WeakHashMap<>();
    private final java.util.IdentityHashMap<Program, LegacyUniformSnapshot> uniformHistory = new java.util.IdentityHashMap<>();
    final UniformChain uniformChain = new UniformChain();
    private long sequence;
    private long uniformBytes;
    private int programVersions;
    private int seedImports;
    private long vertexVersions;
    private long vertexBufferVersions;
    private long vertexBytes;
    private int x;
    private int y;
    private int width;
    private int height;
    private boolean clipped;
    private int clipX;
    private int clipY;
    private int clipWidth;
    private int clipHeight;
    private float depthStart;
    private float depthEnd = 1;
    private float lineWidth = 1;

    LegacyRecordingBackend(EnumSet<Caps> caps, EnumMap<Limits, Integer> limits,
            boolean linearizeSrgb, long maximumVertexBytes) {
        this(caps, limits, linearizeSrgb, maximumVertexBytes, 64 * 1024 * 1024L);
    }

    LegacyRecordingBackend(EnumSet<Caps> caps, EnumMap<Limits, Integer> limits,
            boolean linearizeSrgb, long maximumVertexBytes, long maximumImageBytes) {
        this(null, caps, limits, linearizeSrgb, maximumVertexBytes, maximumImageBytes);
    }

    LegacyRecordingBackend(LegacyRecordingSession session, EnumSet<Caps> caps, EnumMap<Limits, Integer> limits,
            boolean linearizeSrgb, long maximumVertexBytes, long maximumImageBytes) {
        this.session = session;
        this.caps = Objects.requireNonNull(caps, "caps").clone();
        this.limits = new EnumMap<>(Objects.requireNonNull(limits, "limits"));
        if (!this.caps.contains(Caps.OpenGL43) || maximumVertexBytes < 0 || maximumImageBytes < 0) {
            throw new IllegalArgumentException("This recording slice requires GL 4.3 and non-negative payload budgets");
        }
        this.linearizeSrgb = linearizeSrgb;
        this.maximumVertexBytes = maximumVertexBytes;
        this.maximumImageBytes = maximumImageBytes;
        if (session != null) {
            session.attachProducer();
        }
    }

    /** A host must finish this sealed prefix and retire its GPU completion before returning. */
    @FunctionalInterface
    interface ReadbackHost {
        void executePrefix(RGICommandList prefix);
    }

    /**
     * Installs an optional synchronous boundary; no host means readback is rejected.
     * The host receives only a sealed list whose final command owns its read result.
     * It must finish in producer order, with tracked execution and successful GPU
     * retirement, before returning. A queued host must acknowledge cancellation or
     * terminal execution before returning; it must not abandon an executing list.
     * The caller's ByteBuffer stays on the producer thread. Each request is bounded
     * to 16 MiB and rows must be four-byte aligned, matching the driver's pack state.
     * The playback-wide 64 MiB readback pool accounts for both native staging and
     * published result bytes. Invalid arguments fail before the host is invoked;
     * a failed prefix invalidates its history instead of resuming partially.
     * Readback also accepts a recorded full-viewport color-producing draw without
     * an implicit clear. This preserves legacy GPU production semantics, not a
     * guarantee of per-pixel coverage; arbitrary shader discard or uncovered
     * fragments remain undefined. Local raster production separately permits
     * legacy sampling, including partial atlas writes, but never authorizes
     * copying or loading an otherwise uninitialized attachment.
     *
     * <pre>{@code
     * // 第一步：在生产线程安装同步 host；device 和 playback 始终由设备线程拥有。
     * backend.setReadbackHost(prefix -> {
     *     // 第二步：同线程 host 暂挂当前 facade scope，使用真实设备消费 prefix。
     *     try (var suspended = recordingScope.suspend()) {
     *         RGIGpuCompletion done = prefix.tryExecuteTrackedResources(device, playback);
     *         if (done == null) {
     *             // 通用 host 可先处理旧完成信号并重试；这个最小示例明确报错。
     *             throw new IllegalStateException("Drain older submissions before readback");
     *         }
     *         long deadline = System.nanoTime() + 5_000_000_000L;
     *         while (done.getStatus() == RGIGpuCompletion.Status.PENDING
     *                 && System.nanoTime() < deadline) {
     *             device.RGIWaitGpuCompletion(done, 1_000_000L);
     *         }
     *         if (done.getStatus() == RGIGpuCompletion.Status.PENDING) {
     *             throw new IllegalStateException("Timed out waiting for the readback prefix");
     *         }
     *         if (done.getStatus() != RGIGpuCompletion.Status.SUCCEEDED) {
     *             throw new IllegalStateException("Readback prefix failed", done.getFailure());
     *         }
     *         device.RGIRetireGpuCompletion(done);
     *         playback.drainRetiredResources();
     *     }
     * });
     * // 第三步：原 Material/Control 继续调用 renderer.readFrameBufferWithFormat。
     * // host 成功后原 list 从新序号续录；pending 材质状态和共享附件存储保持有效。
     * // 独立生产线程的 host 可发布 prefix 并等待设备结果，但不得跨线程传入源 FB/缓冲。
     * }</pre>
     */
    void setReadbackHost(ReadbackHost host) {
        checkProducer();
        readbackHost = host;
    }

    RGICommandList newCommandList() {
        checkProducer();
        return session == null ? new RGICommandList(com.jme3.renderer.rgi.RGIResourceRetention.callerOwned())
                : session.newCommandList();
    }

    private boolean live(com.jme3.renderer.rgi.RGIResource resource) {
        return !deletedVersions.containsKey(resource) && (session == null || session.live(resource));
    }

    private void retire(com.jme3.renderer.rgi.RGIResource resource) {
        if (session != null && resource != null) {
            session.retire(resource);
        }
    }

    private void requireProducerDeletion(com.jme3.util.NativeObject source) {
        checkProducer();
        java.util.Objects.requireNonNull(source, "source");
        if (source.getId() >= 0) {
            throw new UnsupportedOperationException("Delete external native objects and destructible native clones on their device owner; recorded deletion only retires CPU source versions");
        }
    }

    private java.util.Set<com.jme3.renderer.rgi.RGIResource> deletionVersions(Object source) {
        return session == null ? java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>())
                : session.versionsForSource(source);
    }

    @Override
    public void RGIDeleteBuffer(VertexBuffer source) {
        checkProducer();
        java.util.Objects.requireNonNull(source, "source");
        SharedVertex alias = sharedVertices.get(source);
        // A registered alias is a borrowed layout, never an owner of a native buffer.
        if (alias == null && detachedAliases.get(source) == null) {
            requireProducerDeletion(source);
        }
        java.util.Set<com.jme3.renderer.rgi.RGIResource> versions = deletionVersions(source);
        LegacyVertexBufferSnapshot[] cpu = cpuVertices.remove(source);
        if (cpu != null) {
            for (LegacyVertexBufferSnapshot version : cpu) {
                if (version != null) {
                    versions.add(version);
                }
            }
        }
        if (alias != null) {
            sharedVertices.remove(source);
            detachedAliases.put(source, Boolean.TRUE);
            vertexAliasLayout = new Object();
        }
        for (java.util.List<Input> variants : inputs.values()) {
            variants.removeIf(input -> {
                if (input.snapshot.referencesSource(source)) {
                    versions.add(input);
                    return true;
                }
                return false;
            });
        }
        finishDeletion(versions, new java.util.ArrayList<>());
    }

    @Override
    public void RGIDeleteBuffer(BufferObject source) {
        requireProducerDeletion(source);
        java.util.Set<com.jme3.renderer.rgi.RGIResource> versions = deletionVersions(source);
        LegacyBufferStorage storage = storageBuffers.remove(source);
        LegacyBufferObjectSnapshot uniform = uniformBuffers.remove(source);
        if (storage != null) {
            versions.add(storage);
            storageVersions.remove(storage);
        }
        if (uniform != null) {
            versions.add(uniform);
        }
        uniformRoles.remove(source);
        sharedVertices.removeIf((view, alias) -> {
            if (alias.source == source) {
                detachedAliases.put(view, Boolean.TRUE);
                vertexAliasLayout = new Object();
                return true;
            }
            return false;
        });
        finishDeletion(versions, new java.util.ArrayList<>());
    }

    @Override
    public void RGIDeleteShader(Shader source) {
        requireProducerDeletion(source);
        java.util.Set<com.jme3.renderer.rgi.RGIResource> versions = deletionVersions(source);
        Program program = programs.remove(source);
        if (program != null) {
            versions.add(program);
            for (LegacyRecordingSession.UniformState cached : program.uniformCache) {
                if (cached != null) {
                    versions.add(cached);
                }
            }
            trimUniformCache(program, 0);
            LegacyRecordingSession.UniformState state = states.remove(program);
            if (state != null) {
                versions.add(state);
            }
            uniformHistory.remove(program);
        }
        seeds.remove(source);
        states.entrySet().removeIf(entry -> versions.contains(entry.getKey()) || versions.contains(entry.getValue()));
        uniformHistory.keySet().removeIf(versions::contains);
        finishDeletion(versions, new java.util.ArrayList<>());
    }

    @Override
    public void RGIDeleteFrameBuffer(FrameBuffer source) {
        requireProducerDeletion(source);
        java.util.Set<com.jme3.renderer.rgi.RGIResource> versions = deletionVersions(source);
        LegacyRenderTargets.Layout layout = targets.remove(source);
        if (layout != null) {
            versions.add(layout);
        }
        if (frameBuffer == source) {
            frameBuffer = null;
            boundTarget = null;
            targetBound = false;
        }
        if (mainOverride == source) {
            mainOverride = null;
            boundTarget = null;
            targetBound = false;
        }
        finishDeletion(versions, new java.util.ArrayList<>());
    }

    @Override
    public void RGIDeleteImage(Image source) {
        requireProducerDeletion(source);
        java.util.Set<com.jme3.renderer.rgi.RGIResource> versions = deletionVersions(source);
        EnumMap<Texture.Type, LegacyImageVersion> cpu = images.remove(source);
        EnumMap<Texture.Type, LegacyTextureStorage> gpu = gpuImages.remove(source);
        if (cpu != null) {
            versions.addAll(cpu.values());
        }
        if (gpu != null) {
            versions.addAll(gpu.values());
        }
        java.util.List<LegacyRecordingSession.ProducerPin> pins = new java.util.ArrayList<>();
        removeImageSlots(source, textureSlots, textures, versions, pins);
        removeImageSlots(source, imageSlots, null, versions, pins);
        samplingVersions.removeIf((texture, snapshot) -> {
            if (versions.contains(snapshot) || versions.contains(snapshot.version)) {
                versions.add(snapshot);
                return true;
            }
            return false;
        });
        pendingStorageChanges.removeIf(versions::contains);
        finishDeletion(versions, pins);
    }

    private void removeImageSlots(Image source, Map<Integer, TextureSlot> slots,
            Map<Integer, LegacyTextureSnapshot<LegacyTextureStorage>> sampled,
            java.util.Set<com.jme3.renderer.rgi.RGIResource> versions,
            java.util.List<LegacyRecordingSession.ProducerPin> pins) {
        for (var iterator = slots.entrySet().iterator(); iterator.hasNext();) {
            var entry = iterator.next();
            TextureSlot slot = entry.getValue();
            if (slot.image == source) {
                versions.add(slot.snapshot);
                versions.add(slot.snapshot.version);
                if (slot.pin != null) {
                    pins.add(slot.pin);
                }
                if (sampled != null) {
                    sampled.remove(entry.getKey());
                } else {
                    imageBindings.remove(entry.getKey());
                }
                iterator.remove();
            }
        }
    }

    private void finishDeletion(java.util.Set<com.jme3.renderer.rgi.RGIResource> versions,
            java.util.List<LegacyRecordingSession.ProducerPin> pins) {
        capturedTextures = java.util.Collections.emptyMap();
        capturedImages = java.util.Collections.emptyMap();
        if (session != null) {
            session.includeDependents(versions);
        }
        for (com.jme3.renderer.rgi.RGIResource version : versions) {
            deletedVersions.put(version, Boolean.TRUE);
        }
        commands.detach(versions, pins);
        for (java.util.List<Input> variants : inputs.values()) {
            variants.removeIf(versions::contains);
        }
        targets.removeIf((source, layout) -> versions.contains(layout));
        if (boundTarget != null && (versions.contains(boundTarget) || versions.contains(boundTarget.layout))) {
            boundTarget = null;
            targetBound = false;
        }
        Throwable failure = null;
        for (LegacyRecordingSession.ProducerPin pin : pins) {
            try {
                pin.close();
            } catch (RuntimeException | Error problem) {
                failure = accumulateDeletionFailure(failure, problem);
            }
        }
        for (com.jme3.renderer.rgi.RGIResource version : versions) {
            try {
                retire(version);
            } catch (RuntimeException | Error problem) {
                failure = accumulateDeletionFailure(failure, problem);
            }
        }
        if (failure instanceof Error) {
            throw (Error) failure;
        }
        if (failure != null) {
            throw (RuntimeException) failure;
        }
    }

    private static Throwable accumulateDeletionFailure(Throwable failure, Throwable problem) {
        if (failure == null) {
            return problem;
        }
        if (failure != problem) {
            failure.addSuppressed(problem);
        }
        return failure;
    }

    private static boolean intersects(java.util.Set<com.jme3.renderer.rgi.RGIResource> resources,
            com.jme3.renderer.rgi.RGIResource[] candidates) {
        for (com.jme3.renderer.rgi.RGIResource candidate : candidates) {
            if (resources.contains(candidate)) {
                return true;
            }
        }
        return false;
    }

    private boolean hasDeletedDependency(com.jme3.renderer.rgi.RGIResource[] resources) {
        for (com.jme3.renderer.rgi.RGIResource resource : resources) {
            if (deletedVersions.containsKey(resource)) {
                return true;
            }
        }
        return false;
    }

    private final class TextureSlot implements AutoCloseable {
        final Texture source;
        final Image image;
        final LegacyTextureSnapshot<LegacyTextureStorage> snapshot;
        final LegacyRecordingSession.ProducerPin pin;

        TextureSlot(Texture source, Image image, LegacyTextureSnapshot<LegacyTextureStorage> snapshot) {
            this.source = source;
            this.image = image;
            this.snapshot = snapshot;
            pin = session == null ? null : session.pin(snapshot);
        }

        @Override
        public void close() {
            if (pin != null) {
                pin.close();
            }
        }
    }

    private void bindTextureSlot(int unit, Texture source, Image image,
            LegacyTextureSnapshot<LegacyTextureStorage> snapshot) {
        TextureSlot current = textureSlots.get(unit);
        if (current != null && current.source == source && current.image == image && current.snapshot == snapshot) {
            // Preserve legacy binding order without replacing an identical live pin.
            textures.put(unit, snapshot);
            return;
        }
        TextureSlot replacement = new TextureSlot(source, image, snapshot);
        TextureSlot previous = textureSlots.put(unit, replacement);
        textures.put(unit, snapshot);
        if (previous != null) {
            try {
                if (previous.snapshot != snapshot && samplingVersions.get(previous.source) != previous.snapshot) {
                    retire(previous.snapshot);
                }
            } finally {
                previous.close();
            }
        }
    }

    /** A legacy upload changes one image allocation visible from every currently bound unit. */
    private void replaceBoundStorage(Image source, Texture.Type type, LegacyTextureStorage version) {
        java.util.IdentityHashMap<LegacyTextureSnapshot<LegacyTextureStorage>,
                LegacyTextureSnapshot<LegacyTextureStorage>> replacements = new java.util.IdentityHashMap<>();
        for (Map.Entry<Integer, TextureSlot> entry : textureSlots.entrySet()) {
            TextureSlot old = entry.getValue();
            if (old.image == source && old.snapshot.type == type && old.snapshot.version != version) {
                LegacyTextureSnapshot<LegacyTextureStorage> snapshot = replacementSampler(old, version, replacements);
                TextureSlot replacement = new TextureSlot(old.source, source, snapshot);
                entry.setValue(replacement);
                // Replacing shared storage is not a sampler bind. Preserve each
                // slot's existing order; put() would move it in this access map.
                for (Map.Entry<Integer, LegacyTextureSnapshot<LegacyTextureStorage>> bound : textures.entrySet()) {
                    if (bound.getKey().equals(entry.getKey())) {
                        bound.setValue(snapshot);
                        break;
                    }
                }
                old.close();
            }
        }
        for (Map.Entry<Integer, TextureSlot> entry : imageSlots.entrySet()) {
            TextureSlot old = entry.getValue();
            if (old.image == source && old.snapshot.type == type && old.snapshot.version != version) {
                LegacyTextureSnapshot<LegacyTextureStorage> snapshot = replacementSampler(old, version, replacements);
                ImageBinding previous = imageBindings.get(entry.getKey());
                TextureImage viewSource = new TextureImage(snapshot.createExecutionTexture(storage -> source),
                        previous.view.mip(), previous.view.layer(), previous.view.access());
                LegacyImageBindings<LegacyTextureStorage> view = LegacyImageBindings.capture(entry.getKey(),
                        viewSource, (image, textureType) -> version, storage -> storage.imageSnapshot().mipCount(),
                        limits.getOrDefault(Limits.FragmentTextureUnits, 0));
                TextureSlot replacement = new TextureSlot(old.source, source, snapshot);
                entry.setValue(replacement);
                imageBindings.put(entry.getKey(), new ImageBinding(view, snapshot));
                old.close();
            }
        }
    }

    private void finishStorageChange(Image source, Texture.Type type, LegacyTextureStorage version) {
        if (pendingStorageChanges.contains(version)) {
            replaceBoundStorage(source, type, version);
            pendingStorageChanges.remove(version);
        }
    }

    private void requireCompleteStorageChanges() {
        if (!pendingStorageChanges.isEmpty()) {
            throw new IllegalStateException("Retry the failed shared-image binding before recording more work");
        }
    }

    private LegacyTextureSnapshot<LegacyTextureStorage> replacementSampler(TextureSlot old,
            LegacyTextureStorage version,
            java.util.IdentityHashMap<LegacyTextureSnapshot<LegacyTextureStorage>,
                    LegacyTextureSnapshot<LegacyTextureStorage>> replacements) {
        LegacyTextureSnapshot<LegacyTextureStorage> replacement = replacements.get(old.snapshot);
        if (replacement == null) {
            replacement = old.snapshot.withStorage(version, old.image);
            if (session != null) {
                session.register(replacement, old.source, LegacyRecordingSession.Kind.SAMPLER, 0, version);
            }
            replacements.put(old.snapshot, replacement);
            if (samplingVersions.get(old.source) == old.snapshot) {
                samplingVersions.put(old.source, replacement);
            }
            retire(old.snapshot);
        }
        return replacement;
    }

    void begin(RGICommandList list) {
        checkProducer();
        if (active != null) {
            throw new IllegalStateException("A recording is already active");
        }
        uniformChain.check(Long.MAX_VALUE);
        if (session != null) {
            session.requireList(list);
            session.sweepWeakSources();
            programs.size();
            inputs.size();
            cpuVertices.sweep();
            images.sweep();
            gpuImages.sweep();
            targets.sweep();
            samplingVersions.sweep();
            uniformBuffers.sweep();
            storageBuffers.sweep();
            sharedVertices.sweep();
            detachedAliases.sweep();
            states.entrySet().removeIf(entry -> {
                if (!session.live(entry.getKey()) || !session.live(entry.getValue())) {
                    trimUniformCache(entry.getKey(), 0);
                    retire(entry.getValue());
                    return true;
                }
                entry.getKey().uniformCursor = 0;
                return false;
            });
        }
        sequence++;
        Objects.requireNonNull(list, "list").begin();
        active = list;
        initialMainFrameBufferSrgb = mainFrameBufferSrgb;
        targetBound = false;
        commands.reset();
    }

    void end() {
        recording().seal();
        uniformChain.add(sequence, active);
        active = null;
        commands.reset();
        releaseContinuationRoots();
        for (Program program : states.keySet()) {
            trimUniformCache(program, program.uniformCursor);
        }
    }

    void cancel() {
        if (Thread.currentThread() != producer || closed || synchronousBoundary) {
            throw new IllegalStateException("Cancellation belongs to the inactive-boundary producer thread");
        }
        if (active != null) {
            try {
                active.discard();
            } finally {
                mainFrameBufferSrgb = initialMainFrameBufferSrgb;
            }
            uniformChain.invalidate(sequence);
            active = null;
            commands.reset();
        }
        releaseContinuationRoots();
    }

    private void releaseContinuationRoots() {
        com.jme3.renderer.rgi.RGIResource roots = continuationRoots;
        if (roots != null) {
            if (session == null || !session.isLost()) {
                retire(roots);
            }
            continuationRoots = null;
        }
    }

    private void preserveContinuationRoots() {
        java.util.List<com.jme3.renderer.rgi.RGIResource> dependencies = new java.util.ArrayList<>();
        if (commands.pipeline != null) {
            dependencies.add(commands.pipeline.program);
        }
        if (commands.bindings != null) {
            dependencies.add(commands.bindings.program);
            dependencies.add(commands.bindings.state);
            dependencies.addAll(commands.bindings.textures.values());
            for (LegacyUniformBufferBindings.Entry entry : commands.bindings.uniformBuffers.entries()) {
                dependencies.add(entry.storage);
            }
            for (LegacyStorageBufferBindings.Entry<LegacyBufferStorage> entry : commands.bindings.storageBuffers.entries()) {
                dependencies.add(entry.storage);
            }
            for (ImageBinding image : commands.bindings.images.values()) {
                dependencies.add(image.texture);
            }
        }
        if (commands.input != null) {
            dependencies.add(commands.input);
        }
        com.jme3.renderer.rgi.RGIResource roots = new com.jme3.renderer.rgi.RGIResource() { };
        session.register(roots, null, LegacyRecordingSession.Kind.TRANSIENT, 0,
                dependencies.toArray(new com.jme3.renderer.rgi.RGIResource[0]));
        releaseContinuationRoots();
        continuationRoots = roots;
    }

    @Override
    public void RGIReadFrameBuffer(FrameBuffer source, ByteBuffer destination) {
        RGIReadFrameBufferWithFormat(source, destination, Image.Format.RGBA8);
    }

    @Override
    public void RGIReadFrameBufferWithFormat(FrameBuffer source, ByteBuffer destination, Image.Format format) {
        RGICommandList prefix = recording();
        if (readbackHost == null || session == null) {
            throw new UnsupportedOperationException("Synchronous readback requires a retained session and readback host");
        }
        if (destination == null || !destination.isDirect() || destination.isReadOnly()) {
            throw new IllegalArgumentException("Readback requires a writable direct destination");
        }
        FrameBuffer effective = source == null ? mainOverride : source;
        LegacyRenderTargets.Layout previous = effective == null ? null : targets.get(effective);
        LegacyRenderTargets.Target readTarget = target(source, false);
        boolean changed = frameBuffer != effective || previous != readTarget.layout;
        int readX = changed && effective != null ? 0 : x;
        int readY = changed && effective != null ? 0 : y;
        int readWidth = changed && effective != null ? effective.getWidth() : width;
        int readHeight = changed && effective != null ? effective.getHeight() : height;
        int bytes = LegacyReadbackRequest.byteSize(caps, format, readWidth, readHeight);
        if (destination.remaining() < bytes) {
            throw new IllegalArgumentException("Readback destination is smaller than the frozen viewport");
        }
        if (readTarget.layout != null) {
            readTarget.layout.requireReadback(format.isDepthFormat() ? 2 : 1);
        }
        LegacyReadbackRequest request = new LegacyReadbackRequest(session, readTarget,
                format, readX, readY, readWidth, readHeight, bytes);
        performReadback(request, destination, () -> {
            frameBuffer = effective;
            x = readX;
            y = readY;
            width = readWidth;
            height = readHeight;
            if (changed) {
                targetBound = false;
            }
            bindTarget();
            registerTarget(readTarget);
        });
    }

    @Override
    public void RGIReadBufferData(BufferObject source, long offset, ByteBuffer destination) {
        recording();
        if (readbackHost == null || session == null) {
            throw new UnsupportedOperationException("Synchronous buffer reads require a retained session and readback host");
        }
        if (destination == null || !destination.isDirect() || destination.isReadOnly()
                || offset < 0 || destination.remaining() < 1
                || destination.remaining() > LegacyReadbackRequest.MAXIMUM_BYTES) {
            throw new IllegalArgumentException("Invalid recorded buffer read range");
        }
        if (offset > source.getDataSize() - (long) destination.remaining()) {
            throw new IllegalArgumentException("Recorded buffer read exceeds storage capacity");
        }
        LegacyBufferStorage storage = storageBuffer(source);
        LegacyReadbackRequest request = new LegacyReadbackRequest(session, storage, offset,
                destination.remaining(), uniformChain, sequence);
        performReadback(request, destination, () -> { });
    }

    private void performReadback(LegacyReadbackRequest request, ByteBuffer destination, Runnable prepareTarget) {
        RGICommandList prefix = recording();
        LegacyRenderTargets.Target readTarget = request.target;
        boolean requestRegistered = false;
        boolean held = false;
        Throwable failure = null;
        long prefixSequence = sequence;
        try {
            preserveContinuationRoots();
            prepareTarget.run();
            session.register(request, null, LegacyRecordingSession.Kind.READBACK, request.byteSize * 2L,
                    readTarget == null ? request.buffer : readTarget);
            requestRegistered = true;
            session.retention.retain(request);
            held = true;
            prefix.RGIReadback(request);
            retire(readTarget);
            retire(request);
            prefix.seal();
            uniformChain.requireOrdered(prefixSequence);
            uniformChain.add(prefixSequence, prefix);
            active = null;
            synchronousBoundary = true;
            readbackHost.executePrefix(prefix);
            if (prefix.getState() != RGICommandList.State.EXECUTED) {
                throw new IllegalStateException("Readback host must finish the sealed prefix before returning");
            }
            session.requireList(prefix);
            // Prune the old sequence before reusing its list; otherwise the next
            // RECORDING state would be mistaken for cancellation of that prefix.
            uniformChain.check(Long.MAX_VALUE);
            request.copyResult(destination);
            sequence++;
            prefix.begin();
            active = prefix;
            initialMainFrameBufferSrgb = mainFrameBufferSrgb;
            targetBound = false;
        } catch (RuntimeException | Error problem) {
            failure = problem;
            uniformChain.invalidate(prefixSequence);
            if (prefix.getState() == RGICommandList.State.RECORDING
                    || prefix.getState() == RGICommandList.State.SEALED) {
                try {
                    prefix.discard();
                } catch (RuntimeException | Error cleanup) {
                    if (cleanup != problem) {
                        problem.addSuppressed(cleanup);
                    }
                }
            }
            active = null;
            commands.reset();
            throw problem;
        } finally {
            synchronousBoundary = false;
            Throwable cleanupFailure = null;
            try {
                if (!session.isLost()) {
                    if (requestRegistered) {
                        retire(request);
                    }
                    retire(readTarget);
                }
            } catch (RuntimeException | Error cleanup) {
                cleanupFailure = cleanup;
            }
            try {
                if (held) {
                    session.retention.release(request);
                }
            } catch (RuntimeException | Error cleanup) {
                if (cleanupFailure == null) {
                    cleanupFailure = cleanup;
                } else if (cleanup != cleanupFailure) {
                    cleanupFailure.addSuppressed(cleanup);
                }
            }
            try {
                if (failure != null) {
                    releaseContinuationRoots();
                }
            } catch (RuntimeException | Error cleanup) {
                if (cleanupFailure == null) {
                    cleanupFailure = cleanup;
                } else if (cleanup != cleanupFailure) {
                    cleanupFailure.addSuppressed(cleanup);
                }
            }
            if (cleanupFailure != null) {
                if (failure != null) {
                    if (cleanupFailure != failure) {
                        failure.addSuppressed(cleanupFailure);
                    }
                } else if (cleanupFailure instanceof Error) {
                    throw (Error) cleanupFailure;
                } else {
                    throw (RuntimeException) cleanupFailure;
                }
            }
        }
    }

    long capturedVertexVersions() {
        checkProducer();
        return vertexVersions;
    }

    long capturedVertexBytes() {
        checkProducer();
        return vertexBytes;
    }

    /** Unique CPU buffer versions; input/alias layout changes alone do not increment this counter. */
    long capturedVertexBufferVersions() {
        checkProducer();
        return vertexBufferVersions;
    }

    long capturedImageVersions() {
        checkProducer();
        return imageVersions;
    }

    long capturedImageBytes() {
        checkProducer();
        return imageBytes;
    }

    @Override
    public void RGISetTexture(int unit, Texture texture) {
        checkProducer();
        Integer count = limits.get(Limits.FragmentTextureUnits);
        if (unit < 0 || count == null || unit >= count) {
            throw new IllegalArgumentException("Texture unit outside device limits");
        }
        if (texture.getType() == Texture.Type.TwoDimensionalArray && !caps.contains(Caps.TextureArray)) {
            throw new UnsupportedOperationException("Recorded texture arrays require the device TextureArray capability");
        }
        TextureSlot current = textureSlots.get(unit);
        if (current != null && current.source == texture && current.image == texture.getImage()
                && pendingStorageChanges.isEmpty()
                && current.snapshot.matches(texture, current.snapshot.version)
                && matchesCurrentStorage(current.snapshot.version, current.image, texture.getType())
                && live(current.snapshot) && live(current.snapshot.version)) {
            // The slot already pins this validated version. Shared storage
            // replacements update every slot, and deletion removes it before
            // releasing the pin. Its live ownership needs no registry lookups.
            requireSampledTexture(current.snapshot.version, texture);
            textures.put(unit, current.snapshot);
            return;
        }
        LegacyTextureSnapshot<LegacyTextureStorage> frozen = samplingVersions.get(texture);
        if (frozen != null && pendingStorageChanges.isEmpty()
                && frozen.matches(texture, frozen.version)
                && matchesCurrentStorage(frozen.version, texture.getImage(), texture.getType())
                && live(frozen) && live(frozen.version)) {
            requireSampledTexture(frozen.version, texture);
            bindTextureSlot(unit, texture, texture.getImage(), frozen);
            return;
        }
        LegacyTextureStorage version = textureStorage(texture.getImage(), texture.getType());
        requireSampledTexture(version, texture);
        frozen = samplingVersions.get(texture);
        if (frozen == null || !live(frozen) || !frozen.matches(texture, version)) {
            LegacyTextureSnapshot<LegacyTextureStorage> previous = frozen;
            frozen = LegacyTextureSnapshot.capture(texture, (source, type) -> version);
            if (session != null) {
                session.register(frozen, texture, LegacyRecordingSession.Kind.SAMPLER, 0, version);
                retire(previous);
            }
            samplingVersions.put(texture, frozen);
        }
        bindTextureSlot(unit, texture, texture.getImage(), frozen);
    }

    private static void requireSampledTexture(LegacyTextureStorage version, Texture texture) {
        if (!(version instanceof LegacyRenderTargets.Storage)
                || !((LegacyRenderTargets.Storage) version).localUndefinedAllocation) {
            version.requireSampled(texture.getMinFilter().usesMipMapLevels());
        }
    }

    @Override
    public void RGISetTextureImage(int unit, TextureImage image) {
        checkProducer();
        if (!caps.contains(Caps.OpenGL43)) {
            throw new UnsupportedOperationException("Recorded image bindings require OpenGL 4.3");
        }
        LegacyImageBindings<LegacyTextureStorage> view = LegacyImageBindings.capture(unit, image,
                this::gpuStorage, storage -> storage.imageSnapshot().mipCount(),
                limits.getOrDefault(Limits.FragmentTextureUnits, 0));
        if (view.reads() && view.storage() instanceof LegacyRenderTargets.Storage) {
            ((LegacyRenderTargets.Storage) view.storage()).requireImageRead(view.mip(), view.layer());
        }
        TextureSlot previousSlot = imageSlots.get(unit);
        ImageBinding previous = imageBindings.get(unit);
        boolean unchangedTexture = previousSlot != null && previous != null
                && previousSlot.source == image.getTexture() && previousSlot.image == image.getTexture().getImage()
                && previous.texture.matches(image.getTexture(), view.storage())
                && live(previous.texture) && live(view.storage());
        LegacyTextureSnapshot<LegacyTextureStorage> texture = unchangedTexture ? previous.texture
                : LegacyTextureSnapshot.capture(image.getTexture(), (source, type) -> view.storage());
        if (session != null && !unchangedTexture) {
            session.register(texture, image.getTexture(), LegacyRecordingSession.Kind.SAMPLER, 0, view.storage());
        }
        TextureSlot imageSlot = unchangedTexture ? previousSlot
                : new TextureSlot(image.getTexture(), image.getTexture().getImage(), texture);
        imageSlots.put(unit, imageSlot);
        // A fresh TextureImage wrapper need not replace unchanged retained state.
        // Storage/view/access are still validated above on every binding call.
        boolean unchangedView = unchangedTexture && previous.view.unit() == view.unit()
                && previous.view.mip() == view.mip() && previous.view.layer() == view.layer()
                && previous.view.type() == view.type() && previous.view.format() == view.format()
                && previous.view.access() == view.access();
        imageBindings.put(unit, unchangedView ? previous : new ImageBinding(view, texture));
        try {
            if (previous != null && previous.texture != texture) {
                retire(previous.texture);
            }
            // The immediate image binder also changes this texture unit's sampling wrapper.
            bindTextureSlot(unit, image.getTexture(), image.getTexture().getImage(), texture);
        } finally {
            if (previousSlot != null && previousSlot != imageSlot) {
                previousSlot.close();
            }
        }
    }

    @Override
    public void RGISetShaderStorageBufferObject(int bindingPoint, BufferObject buffer) {
        checkProducer();
        if (!caps.contains(Caps.OpenGL43) || bindingPoint < 0
                || bindingPoint >= com.jme3.renderer.RenderContext.maxBufferObjectUnits) {
            throw new IllegalArgumentException("Recorded SSBO binding is unavailable");
        }
        storageBuffer(buffer);
        buffer.setBinding(bindingPoint);
    }

    @Override
    public void RGIUpdateShaderStorageBufferObjectData(BufferObject buffer) {
        storageBuffer(buffer);
    }

    /**
     * Records an explicit full CPU vertex/index upload even when no draw follows.
     * The call is an update notification, so direct NIO writes need no separate
     * setUpdateNeeded call. Validation and byte-budget preflight precede that
     * notification; later failures preserve it for retry. The producer exclusively
     * owns the source, whose native ID and buffer cursors are not changed. Its
     * dirty flag remains producer state, not a claim that GPU submission finished.
     * Shared GPU aliases are rejected instead of uploading their stale CPU shadow.
     *
     * <pre>{@code
     * // 第一步：在生产线程已打开的录制 scope 内更新 CPU 数据。
     * FloatBuffer positions = (FloatBuffer) vertexBuffer.getData();
     * positions.put(0, newX);
     * // 第二步：显式调用即通知新版本，冻结整段 0..limit；无需随后绘制。
     * renderer.updateBufferData(vertexBuffer);
     * // 第三步：封存后可以继续修改源，设备线程上传的是封存版本。
     * // 第四步：CPU/GPU 使用结束后按共享 VB token 退休；失败可保留通知重试。
     * // GPU 共享属性请更新其 canonical BufferObject，不能用本入口覆盖。
     * }</pre>
     */
    @Override
    public void RGIUpdateBufferData(VertexBuffer buffer) {
        RGICommandList list = recording();
        Objects.requireNonNull(buffer, "vertex buffer");
        if (sharedVertices.get(buffer) != null || detachedAliases.get(buffer) != null
                || LegacyVertexBufferAlias.isExecutionView(buffer)) {
            throw new UnsupportedOperationException("Shared GPU vertex storage cannot be overwritten by a CPU preload");
        }
        if (buffer.getUsage() == VertexBuffer.Usage.CpuOnly) {
            throw new IllegalArgumentException("CPU-only vertex buffers cannot be preloaded to the device");
        }
        LegacyVertexBufferSnapshot.Plan preflight = LegacyVertexBufferSnapshot.plan(buffer, false);
        switch (buffer.getFormat()) {
            case Byte:
            case UnsignedByte:
            case Short:
            case UnsignedShort:
            case Int:
            case UnsignedInt:
            case Float:
                break;
            default:
                throw new UnsupportedOperationException("Vertex format is unavailable to the legacy upload path");
        }
        long remaining = session == null ? maximumVertexBytes - vertexBytes
                : session.remaining(LegacyRecordingSession.Kind.VERTEX_BUFFER);
        LegacyVertexBufferSnapshot.requireBudget(preflight.byteSize(), remaining);
        buffer.setUpdateNeeded();
        LegacyVertexBufferSnapshot snapshot = captureVertexBuffers(
                new LegacyVertexBufferSnapshot.Plan[]{LegacyVertexBufferSnapshot.plan(buffer, false)}, remaining)[0];
        LegacyVertexUpload upload = new LegacyVertexUpload(session, uniformChain, sequence, snapshot);
        boolean registered = false;
        try {
            if (session != null) {
                session.register(upload, null, LegacyRecordingSession.Kind.TRANSIENT, 0, snapshot);
                registered = true;
            }
            list.RGIUploadBuffer(upload);
            // Each CPU vertex revision owns separate storage; unlike an in-place
            // texture/SSBO write, this upload adds no cross-batch FIFO dependency.
            retire(upload);
        } catch (RuntimeException | Error failure) {
            if (registered) {
                retireFailedCapture(upload, failure);
            }
            throw failure;
        }
    }

    private static final class SharedVertex {
        final BufferObject source;
        final LegacyVertexBufferAlias<LegacyBufferStorage> alias;

        SharedVertex(BufferObject source, LegacyVertexBufferAlias<LegacyBufferStorage> alias) {
            this.source = source;
            this.alias = alias;
        }
    }

    @Override
    public void RGIShareVertexBufferStorage(VertexBuffer view, BufferObject source) {
        recording();
        Objects.requireNonNull(view, "shared vertex view");
        LegacyBufferStorage storage = storageBuffer(Objects.requireNonNull(source, "shared buffer storage"));
        SharedVertex previous = sharedVertices.get(view);
        if (previous == null || previous.source != source
                || !previous.alias.matches(view, storage, storage.byteSize())) {
            if (session != null) {
                session.observeDisposal(view);
            }
            sharedVertices.put(view, new SharedVertex(source,
                    LegacyVertexBufferAlias.capture(view, storage, storage.byteSize())));
            vertexAliasLayout = new Object();
        }
        if (detachedAliases.remove(view) != null) {
            vertexAliasLayout = new Object();
        }
    }

    private LegacyVertexBufferAlias<LegacyBufferStorage> vertexAlias(VertexBuffer view) {
        if (detachedAliases.get(view) != null) {
            throw new IllegalStateException("Rebind a deleted shared vertex layout before using it again");
        }
        SharedVertex shared = sharedVertices.get(view);
        if (shared == null) {
            return null;
        }
        LegacyBufferStorage storage = storageBuffer(shared.source);
        if (!shared.alias.matches(view, storage, storage.byteSize())) {
            shared = new SharedVertex(shared.source, LegacyVertexBufferAlias.capture(view, storage, storage.byteSize()));
            sharedVertices.put(view, shared);
        }
        return shared.alias;
    }

    private LegacyBufferStorage storageBuffer(BufferObject source) {
        recording();
        if (source.getId() >= 0) {
            throw new UnsupportedOperationException("Native GPU buffer contents require an explicit import");
        }
        if (uniformRoles.get(source) != null || uniformBuffers.get(source) != null) {
            throw new UnsupportedOperationException("Recorded UBO/SSBO aliases need a shared storage transition");
        }
        LegacyBufferStorage previous = storageBuffers.get(source);
        boolean changed = previous != null && !previous.matches(source);
        if (changed && !previous.permitsReplacement(source)) {
            throw new UnsupportedOperationException("Storage replacement needs a notified complete CPU baseline: "
                    + previous.describeMismatch(source));
        }
        boolean initialize = previous == null || !live(previous) || changed;
        if (initialize && session == null && storageBufferVersions >= 1024) {
            throw new IllegalStateException("Recorded storage-buffer version budget exhausted");
        }
        LegacyBufferStorage storage = initialize ? LegacyBufferStorage.capture(source, session == null
                ? 64 * 1024 * 1024L - storageBufferBytes
                : session.remaining(LegacyRecordingSession.Kind.STORAGE_BUFFER)) : previous;
        LegacyBufferUploadSnapshot.Capture capture = LegacyBufferUploadSnapshot.capture(storage, source, initialize,
                session == null ? 64 * 1024 * 1024L - storageUploadBytes
                        : session.remaining(LegacyRecordingSession.Kind.TRANSIENT), 4096);
        LegacyBufferUploadSnapshot snapshot = capture.snapshot();
        BufferUpload upload = snapshot == null ? null : new BufferUpload(session, uniformChain, sequence, snapshot);
        boolean registeredStorage = false;
        boolean registeredUpload = false;
        boolean appended = false;
        boolean published = false;
        try {
            if (initialize && session != null) {
                session.register(storage, source, LegacyRecordingSession.Kind.STORAGE_BUFFER, storage.byteSize());
                registeredStorage = true;
            }
            if (upload != null) {
                if (session != null) {
                    session.register(upload, null, LegacyRecordingSession.Kind.TRANSIENT, snapshot.byteSize(), storage);
                    registeredUpload = true;
                }
                recording().RGIUploadBuffer(upload);
                appended = true;
            }
            capture.acknowledge(source);
            if (initialize) {
                // Publish only after the new baseline is retained and recorded.
                // Earlier inputs/commands keep the old epoch through their holds.
                storageBuffers.put(source, storage);
                storageVersions.put(storage, Boolean.TRUE);
                storageBufferBytes += storage.byteSize();
                storageBufferVersions++;
            }
            published = true;
            if (snapshot != null) {
                storageUploadBytes += snapshot.byteSize();
                uniformChain.requireOrdered(sequence);
                retire(upload);
            }
            if (initialize) {
                if (changed) {
                    previous.markSuperseded();
                }
                retire(previous);
            }
            return storage;
        } catch (RuntimeException | Error failure) {
            if (!published && appended) {
                uniformChain.invalidate(sequence);
            }
            if (registeredUpload) {
                retireFailedCapture(upload, failure);
            }
            if (registeredStorage && !published) {
                retireFailedCapture(storage, failure);
            }
            throw failure;
        }
    }

    private void retireFailedCapture(com.jme3.renderer.rgi.RGIResource resource, Throwable failure) {
        try {
            retire(resource);
        } catch (RuntimeException | Error cleanup) {
            if (cleanup != failure) {
                failure.addSuppressed(cleanup);
            }
        }
    }
    @Override
    public void RGIResourceBarrier(int domains) {
        // Validate and append on the producer; the list's device target executes it.
        recording().RGIResourceBarrier(domains);
    }

    @Override
    public void RGIMemoryBarrier(int barriers) {
        int[] nativeBits = {0x400, 0x8, 0x20, 0x2000, 0x1, 0x2, 0x4, 0x40, 0x100, 0x200};
        int domains = 0;
        int remaining = barriers;
        if (barriers == -1) {
            domains = com.jme3.renderer.rgi.RGIBarrier.ALL;
            remaining = 0;
        } else {
            for (int i = 0; i < nativeBits.length; i++) {
                if ((barriers & nativeBits[i]) != 0) {
                    domains |= 1 << i;
                    remaining &= ~nativeBits[i];
                }
            }
        }
        if (remaining != 0) {
            throw new UnsupportedOperationException("Recorded memory barrier contains unsupported domains");
        }
        RGIResourceBarrier(domains);
    }

    @Deprecated
    @Override
    public void RGIModifyTexture(Texture destination, Image pixels, int x, int y) {
        if (!(destination instanceof com.jme3.texture.Texture2D)) {
            throw new UnsupportedOperationException("Recorded texture patches require Texture2D");
        }
        RGIModifyTexture((com.jme3.texture.Texture2D) destination, pixels, x, y,
                0, 0, pixels.getWidth(), pixels.getHeight());
    }

    @Override
    public void RGIModifyTexture(com.jme3.texture.Texture2D destination, Image source,
            int destinationX, int destinationY, int sourceX, int sourceY, int patchWidth, int patchHeight) {
        recording();
        LegacyTextureRegionSnapshot patch = LegacyTextureRegionSnapshot.capture(source,
                sourceX, sourceY, patchWidth, patchHeight, session == null ? maximumImageBytes - patchBytes
                : session.remaining(LegacyRecordingSession.Kind.TRANSIENT));
        patch.validateDestination(destination.getImage(), destinationX, destinationY);
        LegacyTextureStorage storage = gpuStorage(destination.getImage(), Texture.Type.TwoDimensional);
        boolean full = destinationX == 0 && destinationY == 0
                && patchWidth == storage.imageSnapshot().width() && patchHeight == storage.imageSnapshot().height();
        if (!full) {
            // Sampling provenance does not prove that untouched pixels are defined.
            storage.require(0, 0, -1, -1);
        }
        uniformChain.requireOrdered(sequence);
        storage.define(0, 0, -1, -1);
        // The original driver also changes texture unit zero and its binding order.
        RGISetTexture(0, destination);
        Upload upload = new Upload(session, uniformChain, sequence, textures.get(0), patch, destinationX, destinationY);
        if (session != null) {
            session.register(upload, null, LegacyRecordingSession.Kind.TRANSIENT, patch.byteSize(), upload.destination);
        }
        recording().RGIUploadTexture(upload);
        patchBytes += patch.byteSize();
        retire(upload);
    }

    void setOutputTarget(LegacyRenderTargets.Output output) {
        checkProducer();
        if (active != null || output == null || !output.active) {
            throw new IllegalArgumentException("Publish an active caller-owned output outside recording");
        }
        this.output = output;
        mainFrameBufferSrgb = output.mainFrameBufferSrgb;
    }

    /**
     * Records native main-output conversion independently of shader/sampler state.
     * The effective state is false without both sRGB capabilities. Publishing an
     * output initializes it from a device-owned snapshot; no device query occurs
     * here. Cancellation restores this batch's initial logical state. A cancelled
     * history still requires recreating this producer, as for other legacy state.
     *
     * <pre>{@code
     * // 第一步：设备线程 declareCallerOwnedOutput；producer 在批次外 setOutputTarget。
     * backend.begin(list);
     * boolean previous = renderer.isMainFrameBufferSrgb();
     * try {
     *     // 第二步：呈现 shader 已编码颜色时，仅关闭原生主输出转换。
     *     renderer.setMainFrameBufferSrgb(false);
     *     renderer.setFrameBuffer(null);
     *     // 通过原 Material/RenderManager 绘制；不修改材质或 shader。
     * } finally {
     *     renderer.setMainFrameBufferSrgb(previous);
     * }
     * backend.end();
     * // 第三步：设备按序回放。resize 后发布新 epoch 会重新载入冻结的初始值。
     * }</pre>
     */
    @Override
    public void RGISetMainFrameBufferSrgb(boolean enabled) {
        RGICommandList list = recording();
        if (output == null || !output.active) {
            throw new IllegalStateException("Publish an active output epoch before changing main framebuffer sRGB");
        }
        boolean effective = enabled && caps.contains(Caps.Srgb) && caps.contains(Caps.SrgbWriteControl);
        LegacyRenderTargets.Target target = new LegacyRenderTargets.Target(null, output, uniformChain, sequence, session, true);
        registerTarget(target);
        try {
            list.RGISetMainFrameBufferSrgb(target, effective);
            mainFrameBufferSrgb = effective;
            retire(target);
        } catch (RuntimeException | Error failure) {
            retireFailedCapture(target, failure);
            throw failure;
        }
    }

    /** Returns producer logical state, initially false until an output is published. */
    @Override
    public boolean RGIIsMainFrameBufferSrgb() {
        checkProducer();
        return mainFrameBufferSrgb;
    }

    private LegacyTextureStorage textureStorage(Image image, Texture.Type type) {
        EnumMap<Texture.Type, LegacyTextureStorage> types = gpuImages.get(image);
        if (types != null && types.containsKey(type)) {
            return gpuStorage(image, type);
        }
        boolean empty = true;
        if (image.getData() != null) {
            for (ByteBuffer data : image.getData()) {
                empty &= data == null;
            }
        }
        if (empty) {
            if (image.getId() >= 0) {
                throw new UnsupportedOperationException("External native image contents need an explicit import");
            }
            return gpuStorage(image, type);
        }
        return image(image, type);
    }

    private LegacyTextureStorage gpuStorage(Image image, Texture.Type type) {
        EnumMap<Texture.Type, LegacyTextureStorage> types = gpuImages.get(image);
        if (types == null) {
            types = new EnumMap<>(Texture.Type.class);
            gpuImages.put(image, types);
        }
        LegacyTextureStorage storage = types.get(type);
        if (storage == null || !live(storage) || !matchesStorage(storage, image, type)) {
            EnumMap<Texture.Type, LegacyImageVersion> captured = images.get(image);
            LegacyImageVersion cpu = captured == null ? null : captured.get(type);
            if (cpu != null && live(cpu) && cpu.matches(image, type)) {
                retire(storage);
                types.put(type, cpu);
                setCurrentStorage(storage, false);
                cpu.currentVersion = true;
                pendingStorageChanges.remove(storage);
                pendingStorageChanges.add(cpu);
                finishStorageChange(image, type, cpu);
                return cpu;
            }
            if (session == null && gpuVersions >= 128) {
                throw new IllegalStateException("GPU image allocation-version budget exhausted");
            }
            LegacyTextureStorage previous = storage;
            LegacyRenderTargets.Storage allocation = new LegacyRenderTargets.Storage(image, type,
                    session == null ? 64 * 1024 * 1024L - gpuBytes
                    : session.remaining(LegacyRecordingSession.Kind.GPU_IMAGE));
            storage = allocation;
            if (session != null) {
                session.register(storage, image, LegacyRecordingSession.Kind.GPU_IMAGE, allocation.estimatedBytes);
                retire(previous);
            }
            gpuBytes += allocation.estimatedBytes;
            gpuVersions++;
            types.put(type, storage);
            setCurrentStorage(previous, false);
            setCurrentStorage(cpu, false);
            setCurrentStorage(storage, true);
            pendingStorageChanges.remove(previous);
            pendingStorageChanges.add(storage);
        }
        finishStorageChange(image, type, storage);
        return storage;
    }

    private static boolean matchesStorage(LegacyTextureStorage storage, Image image, Texture.Type type) {
        return storage instanceof LegacyImageVersion ? ((LegacyImageVersion) storage).matches(image, type)
                : ((LegacyRenderTargets.Storage) storage).matches(image, type);
    }

    private static boolean matchesCurrentStorage(LegacyTextureStorage storage, Image image, Texture.Type type) {
        boolean current = storage instanceof LegacyImageVersion ? ((LegacyImageVersion) storage).currentVersion
                : ((LegacyRenderTargets.Storage) storage).currentVersion;
        return current && matchesStorage(storage, image, type);
    }

    private static void setCurrentStorage(LegacyTextureStorage storage, boolean current) {
        if (storage instanceof LegacyImageVersion) {
            ((LegacyImageVersion) storage).currentVersion = current;
        } else if (storage != null) {
            ((LegacyRenderTargets.Storage) storage).currentVersion = current;
        }
    }

    private LegacyRenderTargets.Target target(FrameBuffer source) {
        return target(source, true);
    }

    private LegacyRenderTargets.Target target(FrameBuffer source, boolean inline) {
        FrameBuffer effective = source == null ? mainOverride : source;
        if (effective == null) {
            if (output == null || !output.active) {
                throw new IllegalStateException("Declare and publish the caller-owned output epoch before recording");
            }
            return new LegacyRenderTargets.Target(null, output, uniformChain, sequence, session, inline);
        }
        LegacyRenderTargets.Layout layout = targets.get(effective);
        if (layout == null || !live(layout) || !layout.snapshot.matches(effective, this::gpuStorage)) {
            if (session == null && targetVersions >= 256) {
                throw new IllegalStateException("Framebuffer layout-version budget exhausted");
            }
            LegacyRenderTargets.Layout previous = layout;
            layout = new LegacyRenderTargets.Layout(LegacyFrameBufferSnapshot.capture(effective, this::gpuStorage),
                    output == null || output.generateMipmaps);
            if (session == null && layout.renderbufferBytes > 64 * 1024 * 1024L - renderbufferBytes) {
                throw new IllegalStateException("Recorded renderbuffer budget exhausted");
            }
            if (session != null) {
                java.util.List<com.jme3.renderer.rgi.RGIResource> dependencies = new java.util.ArrayList<>();
                for (LegacyFrameBufferSnapshot.Attachment<LegacyTextureStorage> attachment : layout.snapshot.colors()) {
                    if (attachment.version != null) {
                        dependencies.add(attachment.version);
                    }
                }
                if (layout.snapshot.depth() != null && layout.snapshot.depth().version != null) {
                    dependencies.add(layout.snapshot.depth().version);
                }
                session.register(layout, effective, LegacyRecordingSession.Kind.LAYOUT, layout.renderbufferBytes,
                        dependencies.toArray(new com.jme3.renderer.rgi.RGIResource[0]));
                retire(previous);
            }
            renderbufferBytes += layout.renderbufferBytes;
            targets.put(effective, layout);
            targetVersions++;
        }
        return new LegacyRenderTargets.Target(layout, null, uniformChain, sequence, session, inline);
    }

    private void registerTarget(LegacyRenderTargets.Target target) {
        if (session != null && target.inlineRoot == null) {
            session.register(target, null, LegacyRecordingSession.Kind.TRANSIENT, 0,
                    target.output == null ? target.layout : session.outputLease(target.output));
        }
    }

    private void bindTarget() {
        if (!targetBound) {
            bindTarget(target(frameBuffer));
        }
    }

    private void bindTarget(LegacyRenderTargets.Target next) {
        if (boundTarget != null && boundTarget.layout != null && boundTarget.layout != next.layout) {
            boundTarget.layout.finish();
        }
        boundTarget = next;
        registerTarget(boundTarget);
        if (boundTarget.output != null) {
            recording().RGISetMainFrameBufferSrgb(boundTarget, mainFrameBufferSrgb);
        }
        recording().RGISetRenderTarget(boundTarget);
        retire(boundTarget);
        targetBound = true;
    }

    @Override
    public void RGISetFrameBuffer(FrameBuffer source) {
        checkProducer();
        FrameBuffer next = source == null ? mainOverride : source;
        LegacyRenderTargets.Layout previousLayout = next == null ? null : targets.get(next);
        LegacyRenderTargets.Target validated = next == null ? null : target(next);
        LegacyRenderTargets.Layout nextLayout = validated == null ? null : validated.layout;
        // Snapshot validation virtually consumes source layout changes; the
        // source's native dirty bit stays untouched by this CPU-only adapter.
        boolean changed = frameBuffer != next || previousLayout != nextLayout;
        frameBuffer = next;
        if (changed && frameBuffer != null) {
            x = 0;
            y = 0;
            width = frameBuffer.getWidth();
            height = frameBuffer.getHeight();
        }
        if (changed) {
            targetBound = false;
        }
        if (active != null && !targetBound) {
            bindTarget(validated == null ? target(next) : validated);
        }
    }

    @Override
    public void RGISetMainFrameBufferOverride(FrameBuffer source) {
        checkProducer();
        mainOverride = source;
    }

    @Override
    public void RGISetBackgroundColor(com.jme3.math.ColorRGBA color) {
        checkProducer();
        clearColor[0] = color.r;
        clearColor[1] = color.g;
        clearColor[2] = color.b;
        clearColor[3] = color.a;
    }

    @Override
    public void RGIClearBuffers(boolean color, boolean depth, boolean stencil) {
        bindTarget();
        int mask = (color ? 1 : 0) | (depth ? 2 : 0) | (stencil ? 4 : 0);
        if (boundTarget.layout != null) {
            boundTarget.layout.clear(mask, clipped, clipX, clipY, clipWidth, clipHeight);
        }
        recording().RGIClearAttachments(mask, clearColor[0], clearColor[1], clearColor[2], clearColor[3],
                clipped, clipX, clipY, clipWidth, clipHeight);
    }

    @Override
    public void RGICopyFrameBuffer(FrameBuffer source, FrameBuffer destination, boolean color, boolean depth) {
        bindTarget();
        LegacyRenderTargets.Target src = target(source);
        LegacyRenderTargets.Target dst = target(destination);
        int mask = (color ? 1 : 0) | (depth ? 2 : 0);
        if (src.layout != null) {
            src.layout.require(mask);
        }
        int sx = src.output == null ? 0 : x;
        int sy = src.output == null ? 0 : y;
        int sw = src.output == null ? src.width() : width;
        int sh = src.output == null ? src.height() : height;
        int dx = dst.output == null ? 0 : x;
        int dy = dst.output == null ? 0 : y;
        int dw = dst.output == null ? dst.width() : width;
        int dh = dst.output == null ? dst.height() : height;
        if (dst.layout != null && dx == 0 && dy == 0 && dw == dst.width() && dh == dst.height()) {
            dst.layout.clear(mask, clipped, clipX, clipY, clipWidth, clipHeight);
        }
        recording().RGISetScissor(clipped, clipX, clipY, clipWidth, clipHeight);
        registerTarget(src);
        registerTarget(dst);
        if (src.output != null || dst.output != null) {
            recording().RGISetMainFrameBufferSrgb(src.output != null ? src : dst, mainFrameBufferSrgb);
        }
        recording().RGICopyRenderTarget(src, dst, sx, sy, sx + sw, sy + sh, dx, dy, dx + dw, dy + dh, mask);
        retire(src);
        retire(dst);
    }

    @Override
    public void RGICopyFrameBuffer(FrameBuffer source, FrameBuffer destination, boolean depth) {
        RGICopyFrameBuffer(source, destination, true, depth);
    }

    private LegacyImageVersion image(Image source, Texture.Type type) {
        Objects.requireNonNull(source, "CPU-owned texture image");
        EnumMap<Texture.Type, LegacyImageVersion> shapes = images.get(source);
        if (shapes == null) {
            shapes = new EnumMap<>(Texture.Type.class);
            images.put(source, shapes);
        }
        LegacyImageVersion version = shapes.get(type);
        if (version == null || !live(version) || !version.matches(source, type)
                && (gpuImages.get(source) != null || !version.reuseUnchangedPixels(source, type))) {
            LegacyImageVersion previous = version;
            version = LegacyImageVersion.capture(source, type, session == null ? maximumImageBytes - imageBytes
                    : session.remaining(LegacyRecordingSession.Kind.IMAGE));
            LegacyImageSnapshot snapshot = version.snapshot;
            if (snapshot.samples() != 1 || snapshot.format().name().endsWith("I")) {
                throw new UnsupportedOperationException("Recorded textures require CPU-owned non-integer single-sample storage; GPU-written targets are unsupported");
            }
            for (int plane = 0; plane < snapshot.planeCount(); plane++) {
                if (!snapshot.hasData(plane)) {
                    throw new UnsupportedOperationException("Every recorded texture face/layer/volume needs CPU upload data");
                }
            }
            if (session != null) {
                session.register(version, source, LegacyRecordingSession.Kind.IMAGE, snapshot.byteSize());
                retire(previous);
            }
            shapes.put(type, version);
            setCurrentStorage(previous, false);
            version.currentVersion = true;
            imageVersions++;
            imageBytes += snapshot.byteSize();
            pendingStorageChanges.remove(previous);
            pendingStorageChanges.add(version);
        }
        finishStorageChange(source, type, version);
        return version;
    }

    @Override
    public void close() {
        if (Thread.currentThread() != producer || synchronousBoundary) {
            throw new IllegalStateException("Only the producer may close the recording adapter");
        }
        if (!closed) {
            cancel();
            if (REPORT_UNIFORM_CACHE) {
                System.out.println("RGI_UNIFORM_CACHE hits=" + uniformCacheHits + " misses=" + uniformCacheMisses
                        + " bytes=" + cachedUniformBytes);
            }
            programs.clear();
            seeds.clear();
            uniformHistory.clear();
            for (Program program : states.keySet()) {
                trimUniformCache(program, 0);
            }
            states.clear();
            for (TextureSlot slot : textureSlots.values()) {
                slot.close();
            }
            textureSlots.clear();
            for (TextureSlot slot : imageSlots.values()) {
                slot.close();
            }
            imageSlots.clear();
            pendingStorageChanges.clear();
            if (session != null) {
                session.producerStopped();
            }
            inputs.clear();
            cpuVertices.clear();
            images.clear();
            textures.clear();
            capturedTextures = java.util.Collections.emptyMap();
            capturedImages = java.util.Collections.emptyMap();
            samplingVersions.clear();
            uniformBuffers.clear();
            uniformRoles.clear();
            storageBuffers.clear();
            storageVersions.clear();
            sharedVertices.clear();
            detachedAliases.clear();
            deletedVersions.clear();
            imageBindings.clear();
            targets.clear();
            gpuImages.clear();
            frameBuffer = null;
            mainOverride = null;
            boundTarget = null;
            targetBound = false;
            closed = true;
        }
    }

    private void checkProducer() {
        if (Thread.currentThread() != producer || closed || synchronousBoundary || session != null && session.isLost()) {
            throw new IllegalStateException("Recording adapter belongs to its active producer thread");
        }
        if (session != null && session.hasDisposedSources() && !drainingDisposals) {
            drainingDisposals = true;
            try {
                com.jme3.util.NativeObject source;
                while ((source = session.pollDisposedSource()) != null) {
                    if (source instanceof VertexBuffer) {
                        RGIDeleteBuffer((VertexBuffer) source);
                    } else if (source instanceof BufferObject) {
                        RGIDeleteBuffer((BufferObject) source);
                    } else if (source instanceof Image) {
                        RGIDeleteImage((Image) source);
                    } else if (source instanceof Shader) {
                        RGIDeleteShader((Shader) source);
                    } else if (source instanceof FrameBuffer) {
                        RGIDeleteFrameBuffer((FrameBuffer) source);
                    }
                }
            } finally {
                drainingDisposals = false;
            }
        }
    }

    private RGICommandList recording() {
        checkProducer();
        if (active == null) {
            throw new IllegalStateException("Begin a recording before submitting geometry");
        }
        return active;
    }

    @Override
    public RGICommandContext RGIGetCommandContext() {
        checkProducer();
        return commands;
    }

    /**
     * Records an ordered GPU snapshot without waiting on the producer. Poll/read/close
     * belong to this producer; only playback's device pump polls the native fence.
     * The retained session reserves three times the range for GPU copy, temporary
     * direct staging and the private CPU result (16 MiB per request, 64 MiB total
     * and at most 1024 asynchronous tickets, separate from synchronous readbacks). Closing a ticket requests retirement, with native cleanup and
     * budget refund performed on the device. Source deletion does not cancel the
     * independent snapshot. List cancellation/failure or context/owner cleanup makes
     * polling fail explicitly. Caller-owned diagnostic adapters without sessions
     * reject this operation.
     *
     * <pre>{@code
     * // 第一步：生产线程在 GPU 写入之后申请快照，再封存并发布当前命令列表。
     * BufferReadback ticket = renderer.requestBufferReadback(buffer, 0, byteCount);
     * // 第二步：设备线程回放，并在每帧的安全边界推进非阻塞读回和资源回收。
     * playback.drainRetiredResources();
     * // 第三步：生产线程在后续帧轮询；这里不等待 GPU，也不调用 GL。
     * if (ticket.isReady()) {
     *     ticket.read(destination); // direct writable buffer；position/limit 保持不变。
     *     ticket.close();
     * }
     * // 取消工作时也要 close；设备线程继续 pump，最后关闭 session/playback。
     * }</pre>
     */
    @Override
    public com.jme3.renderer.BufferReadback RGIRequestBufferReadback(BufferObject source, long offset, int size) {
        RGICommandList list = recording();
        if (session == null) {
            throw new UnsupportedOperationException("Asynchronous recorded readback requires a retained recording session");
        }
        if (source == null || offset < 0 || size <= 0 || size > LegacyReadbackRequest.MAXIMUM_BYTES
                || offset > source.getDataSize() || size > source.getDataSize() - offset) {
            throw new IllegalArgumentException("Invalid recorded asynchronous readback range (maximum 16 MiB)");
        }
        long reservation = 3L * size;
        if (reservation > session.remaining(LegacyRecordingSession.Kind.ASYNC_READBACK)) {
            throw new IllegalStateException("Asynchronous readback budget exhausted; close and drain completed tickets");
        }
        LegacyBufferStorage storage = storageBuffer(source);
        LegacyAsyncBufferReadback request = new LegacyAsyncBufferReadback(session, storage, offset, size,
                uniformChain, sequence, list.getRecordingStatus());
        session.register(request, null, LegacyRecordingSession.Kind.ASYNC_READBACK, reservation);
        LegacyAsyncBufferReadback.Command command = new LegacyAsyncBufferReadback.Command(request);
        boolean commandRegistered = false;
        try {
            session.register(command, null, LegacyRecordingSession.Kind.TRANSIENT, 0, request, storage);
            commandRegistered = true;
            list.RGIReadback(command);
            retire(command);
            uniformChain.requireOrdered(sequence);
            return request;
        } catch (RuntimeException | Error failure) {
            request.fail(failure);
            if (commandRegistered) {
                retireFailedCapture(command, failure);
            }
            retireFailedCapture(request, failure);
            throw failure;
        }
    }

    /**
     * Creates a producer handle for the existing device SDSM implementation.
     * The default frame lag is three; this adapter accepts1..64. Fits freeze
     * matrix/scalars and retain a single-sample depth texture version. Hardware
     * below GL4.3, unretained adapters and multisample depth fail explicitly.
     * No fit shader is changed. Device drain publishes asynchronous results;
     * getResult(true) needs the synchronous prefix host and a finite device wait.
     * Close on the producer before session shutdown; native cleanup is deferred.
     *
     * <pre>{@code
     * // 第一步：在生产线程创建服务，保留默认三帧延迟或显式设置。
     * RGISdsmFitter fitter = rgi.RGICreateSdsmFitter(assetManager);
     * // 第二步：在已打开的录制 scope 内提交深度和拟合参数。
     * fitter.RGIFit(depthTexture, 4, cameraToLight, cameraNear, cameraFar);
     * // 第三步：优先读取异步结果；首次需要等待时由 host 提交有序前缀。
     * SdsmFitter.SplitFitResult result = fitter.RGIGetResult(false);
     * if (result == null) {
     *     result = fitter.RGIGetResult(true);
     * }
     * // 第四步：视口关闭时释放句柄，设备完成在途批次后回收服务。
     * fitter.RGICleanup();
     * }</pre>
     */
    @Override
    public com.jme3.renderer.rgi.RGISdsmFitter RGICreateSdsmFitter(com.jme3.asset.AssetManager assets) {
        checkProducer();
        if (session == null || !caps.contains(Caps.OpenGL43) || session.sdsmServices.size() >= 64) {
            throw new UnsupportedOperationException("Recorded SDSM requires GL4.3, a retained session and service capacity");
        }
        LegacySdsmService service = new LegacySdsmService(this, session, assets);
        session.register(service, null, LegacyRecordingSession.Kind.TRANSIENT, 0);
        session.sdsmServices.add(service);
        return service;
    }

    void recordSdsmFit(LegacySdsmService service, Texture depth, com.jme3.math.Matrix4f matrix,
            int splits, float near, float far, int lag) {
        RGICommandList list = recording();
        if (depth.getImage().getMultiSamples() != 1 || !depth.getImage().getFormat().isDepthFormat()) {
            throw new UnsupportedOperationException("Recorded SDSM currently requires a single-sample depth texture");
        }
        LegacyTextureStorage storage = textureStorage(depth.getImage(), depth.getType());
        storage.requireSampled(false);
        LegacyTextureSnapshot<LegacyTextureStorage> snapshot = LegacyTextureSnapshot.capture(depth, (image, type) -> storage);
        session.register(snapshot, depth, LegacyRecordingSession.Kind.SAMPLER, 0, storage);
        LegacySdsmService.Operation operation = new LegacySdsmService.Operation(service, snapshot,
                matrix, splits, near, far, lag, uniformChain, sequence);
        boolean registered = false;
        try {
            session.register(operation, null, LegacyRecordingSession.Kind.TRANSIENT, 0, service, snapshot);
            registered = true;
            list.RGIReadback(operation);
            service.lastFit = list.getRecordingStatus();
            uniformChain.requireOrdered(sequence);
        } finally {
            if (registered) {
                retire(operation);
            }
            retire(snapshot);
        }
    }

    void waitSdsm(LegacySdsmService service) {
        RGICommandList prefix = recording();
        if (readbackHost == null) {
            throw new UnsupportedOperationException("Blocking SDSM result requires a synchronous submission host");
        }
        LegacySdsmService.Operation operation = new LegacySdsmService.Operation(service, null,
                null, 0, 0, 0, 0, uniformChain, sequence);
        session.register(operation, null, LegacyRecordingSession.Kind.TRANSIENT, 0, service);
        long oldSequence = sequence;
        try {
            preserveContinuationRoots();
            prefix.RGIReadback(operation);
            retire(operation);
            prefix.seal();
            uniformChain.requireOrdered(sequence);
            uniformChain.add(sequence, prefix);
            active = null;
            synchronousBoundary = true;
            readbackHost.executePrefix(prefix);
            if (prefix.getState() != RGICommandList.State.EXECUTED) {
                throw new IllegalStateException("SDSM host must finish its submitted prefix");
            }
            uniformChain.check(Long.MAX_VALUE);
            sequence++;
            prefix.begin();
            active = prefix;
            initialMainFrameBufferSrgb = mainFrameBufferSrgb;
            targetBound = false;
        } catch (RuntimeException | Error failure) {
            uniformChain.invalidate(oldSequence);
            if (prefix.getState() == RGICommandList.State.RECORDING || prefix.getState() == RGICommandList.State.SEALED) {
                prefix.discard();
            }
            active = null;
            commands.reset();
            releaseContinuationRoots();
            throw failure;
        } finally {
            synchronousBoundary = false;
            retire(operation);
        }
    }

    /** Uses producer-owned virtual tasks; native query operations run only on playback. */
    private LegacyProfilingQueries profiling() {
        checkProducer();
        if (session == null) {
            throw new UnsupportedOperationException("Recorded profiling requires a retained session");
        }
        return session.profiling;
    }

    @Override
    public int[] RGIGenerateProfilingTasks(int count) {
        return profiling().generateTasks(count);
    }

    @Override
    public void RGIDeleteProfilingTasks(int... ids) {
        for (LegacyProfilingQueries.Measurement measurement : profiling().deleteTasks(ids)) {
            retire(measurement);
        }
    }

    /**
     * Starts one retained elapsed-time measurement on the producer. Query IDs
     * are session-local virtual handles; each measurement gets its own device
     * query. No producer poll calls GL or waits for GPU completion. Unsupported
     * timer hardware fails explicitly. Do not nest queries or reuse a task until
     * its result is available. The device must continue pumping retired resources.
     *
     * <pre>{@code
     * // 第一步：在生产线程创建任务，在已开始的命令列表内启动测量。
     * int[] tasks = renderer.generateProfilingTasks(1);
     * renderer.startProfiling(tasks[0]);
     * renderManager.renderGeometry(geometry);
     * renderer.stopProfiling();
     * // 第二步：封存并提交，由设备线程回放和推进 query 的非阻塞轮询。
     * // 第三步：后续帧读取已发布结果，不能把命令执行完成当成计时完成。
     * if (renderer.isTaskResultAvailable(tasks[0])) {
     *     long nanoseconds = renderer.getProfilingTime(tasks[0]);
     * }
     * // 第四步：关闭诊断前删除任务；所有在途命令仍持有自己的计时版本。
     * renderer.deleteProfilingTasks(tasks);
     * }</pre>
     */
    @Override
    public void RGIStartProfiling(int id) {
        RGICommandList list = recording();
        LegacyProfilingQueries.Measurement measurement = profiling().start(id, list.getRecordingStatus());
        try {
            session.register(measurement, null, LegacyRecordingSession.Kind.TRANSIENT, 0);
            list.RGIBeginProfilingQuery(measurement);
        } catch (RuntimeException | Error failure) {
            uniformChain.invalidate(sequence);
            throw failure;
        }
    }

    @Override
    public void RGIStopProfiling() {
        RGICommandList list = recording();
        LegacyProfilingQueries.Measurement measurement = profiling().stop(list.getRecordingStatus());
        if (measurement != null) {
            list.RGIEndProfilingQuery(measurement);
            retire(measurement);
        }
    }

    @Override
    public boolean RGIIsProfilingActive() {
        return profiling().isActive();
    }

    @Override
    public boolean RGIIsTaskResultAvailable(int id) {
        return profiling().isReady(id);
    }

    @Override
    public long RGIGetProfilingTime(int id) {
        return profiling().time(id);
    }

    @Override
    public boolean RGIIsGpuTimingDisjoint() {
        return profiling().consumeDisjoint();
    }

    @Override
    public void RGIInitialize() {
        checkProducer();
    }

    @Override
    public void RGICleanup() {
        close();
    }

    @Override
    public EnumSet<Caps> RGIGetCaps() {
        checkProducer();
        return caps;
    }

    @Override
    public EnumMap<Limits, Integer> RGIGetLimits() {
        checkProducer();
        return limits;
    }

    @Override
    public Statistics RGIGetStatistics() {
        checkProducer();
        return statistics;
    }

    @Override
    public boolean RGIIsLinearizeSrgbImages() {
        checkProducer();
        return linearizeSrgb;
    }

    @Override
    public FrameBuffer RGIGetCurrentFrameBuffer() {
        checkProducer();
        return frameBuffer;
    }

    @Override
    public void RGISetViewPort(int x, int y, int width, int height) {
        checkProducer();
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("A positive recording viewport is required");
        }
        this.x = x;
        this.y = y;
        this.width = width;
        this.height = height;
    }

    @Override
    public void RGISetClipRect(int x, int y, int width, int height) {
        checkProducer();
        if (width < 0 || height < 0) {
            throw new IllegalArgumentException("Invalid scissor size");
        }
        clipped = true;
        clipX = x;
        clipY = y;
        clipWidth = width;
        clipHeight = height;
    }

    @Override
    public void RGIClearClipRect() {
        checkProducer();
        clipped = false;
    }

    @Override
    public void RGISetDepthRange(float start, float end) {
        checkProducer();
        if (!Float.isFinite(start) || !Float.isFinite(end) || start < 0 || start > 1 || end < 0 || end > 1) {
            throw new IllegalArgumentException("Depth range must be finite and normalized");
        }
        depthStart = start;
        depthEnd = end;
    }

    @Override
    public RGIGraphicsPipeline RGILegacyPipeline(Shader shader, RenderState state,
            Mesh.Mode topology, int patchVertices, FrameBuffer target) {
        checkProducer();
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(topology, "topology");
        Program program = program(shader);
        Pipeline previous = program.cachedPipeline;
        if (previous != null && previous.topology == topology && previous.patchVertices == patchVertices
                && previous.state.equals(state)) {
            return previous;
        }
        Pipeline captured = new Pipeline(this, program, state.clone(), topology, patchVertices);
        program.cachedPipeline = captured;
        return captured;
    }

    @Override
    public RGIShaderProgram RGILegacyShader(Shader shader) {
        checkProducer();
        return program(shader);
    }

    @Override
    public RGIShaderBindings RGILegacyShaderBindings(Shader shader) {
        checkProducer();
        requireCompleteStorageChanges();
        Objects.requireNonNull(shader, "shader");
        Program previousProgram = programs.get(shader);
        LegacyUniformSnapshot.CapturePlan previousPlan = previousProgram == null ? null : previousProgram.capturePlan;
        LegacyRecordingSession.UniformState candidate = active != null && previousProgram != null
                && previousProgram.uniformCursor < previousProgram.uniformCache.size()
                ? previousProgram.uniformCache.get(previousProgram.uniformCursor) : null;
        boolean matchingLayout = false;
        boolean matchingValues = false;
        if (previousPlan == null) {
            LegacyUniformSnapshot.validateNumerical(shader);
        } else {
            int match = previousPlan.validateAndMatch(shader, candidate == null ? null : candidate.values);
            matchingLayout = (match & LegacyUniformSnapshot.CapturePlan.MATCH_LAYOUT) != 0;
            matchingValues = (match & LegacyUniformSnapshot.CapturePlan.MATCH_VALUES) != 0;
        }
        // Producer state is already ordered; only playback must wait for prior batches.
        uniformChain.check(Long.MAX_VALUE);
        Program program = program(shader, previousProgram);
        int cacheSlot = active == null ? MAX_CACHED_UNIFORMS_PER_PROGRAM : program.uniformCursor;
        Bindings cachedBindings = cacheSlot < program.bindingCache.size()
                && program.bindingCache.get(cacheSlot) != null ? program.bindingCache.get(cacheSlot).get() : null;
        LegacyRecordingSession.UniformState previousState = states.get(program);
        LegacyUniformSnapshot history = previousState == null ? uniformHistory.getOrDefault(program, program.seed) : previousState.values;
        LegacyUniformSnapshot updated;
        LegacyRecordingSession.UniformState reused = null;
        java.util.Set<String> activeNames = session == null ? null : program.activeUniformNames;
        if (activeNames == null) {
            updated = LegacyUniformSnapshot.capture(shader, history).overPrefixes(history);
        } else {
            if (program.capturePlan == null || program.capturePlan.activeNames != activeNames
                    || program.capturePlan != previousPlan || !matchingLayout) {
                program.capturePlan = new LegacyUniformSnapshot.CapturePlan(shader, activeNames);
                history = history.activeValues(activeNames);
                candidate = active != null && program.uniformCursor < program.uniformCache.size()
                        ? program.uniformCache.get(program.uniformCursor) : null;
                matchingValues = candidate != null && program.capturePlan.matchesValues(shader, candidate.values);
            }
            if (candidate != null && matchingValues && live(candidate)) {
                reused = candidate;
                updated = candidate.values;
                if (REPORT_UNIFORM_CACHE) {
                    uniformCacheHits++;
                }
            } else {
                if (REPORT_UNIFORM_CACHE) {
                    String mismatch = candidate == null ? "<empty>"
                            : program.capturePlan.firstValueMismatch(shader, candidate.values);
                    uniformCacheMisses.merge(mismatch == null ? "<retired>" : mismatch, 1L, Long::sum);
                }
                updated = program.capturePlan.captureMatched(shader, history).overPrefixes(history);
            }
        }
        long bytes = updated.byteSize();
        if (bytes > 1024 * 1024L) {
            throw new IllegalStateException("Producer uniform-state budget exhausted");
        }
        chargeUniformBytes(bytes);
        LegacyRecordingSession.UniformState state = null;
        if (session != null) {
            if (reused != null) {
                state = reused;
            } else if (previousState != null && previousState.values == updated && live(previousState)) {
                state = previousState;
            } else {
                state = new LegacyRecordingSession.UniformState(updated);
                session.register(state, shader, LegacyRecordingSession.Kind.UNIFORM, bytes);
            }
            states.put(program, state);
            if (active != null) {
                cacheUniformState(program, state, bytes);
            }
            if (previousState != null && previousState != state && previousState.cachedReferences == 0) {
                retire(previousState);
            }
        } else {
            uniformHistory.put(program, updated);
        }
        LegacyUniformBufferBindings buffers = LegacyUniformBufferBindings.capture(shader, this::uniformBuffer, true);
        LegacyStorageBufferBindings<LegacyBufferStorage> storage = LegacyStorageBufferBindings.capture(
                shader, this::storageBuffer, LegacyBufferStorage::byteSize);
        if (cachedBindings != null && cachedBindings.state == state && cachedBindings.uniforms == updated
                && cachedBindings.samplerSelection == program.samplerSelection
                && (cachedBindings.samplerSelection == null ? sameOrderedBindings(textures, cachedBindings.textures)
                : cachedBindings.samplerPlan.matches(textures))
                && cachedBindings.imageSelection == program.imageSelection
                && (cachedBindings.imageSelection == null ? sameOrderedBindings(imageBindings, cachedBindings.images)
                : cachedBindings.imageSelection.matchesImages(cachedBindings.imageUnits, imageBindings, cachedBindings.images))
                && sameBufferBindings(buffers, storage, cachedBindings)) {
            capturedTextures = cachedBindings.textures;
            capturedImages = cachedBindings.images;
            return cachedBindings;
        }
        capturedTextures = freezeOrderedBindings(textures, capturedTextures);
        capturedImages = freezeOrderedBindings(imageBindings, capturedImages);
        Bindings result = new Bindings(this, program, updated, state, capturedTextures, buffers, storage, capturedImages);
        if (session != null && cacheSlot < MAX_CACHED_UNIFORMS_PER_PROGRAM) {
            while (program.bindingCache.size() <= cacheSlot) {
                program.bindingCache.add(null);
            }
            program.bindingCache.set(cacheSlot, new WeakReference<>(result));
        }
        return result;
    }

    private static boolean sameBufferBindings(LegacyUniformBufferBindings uniforms,
            LegacyStorageBufferBindings<LegacyBufferStorage> storage, Bindings previous) {
        if (uniforms.entries().size() != previous.uniformBuffers.entries().size()
                || storage.entries().size() != previous.storageBuffers.entries().size()) {
            return false;
        }
        for (int i = 0; i < uniforms.entries().size(); i++) {
            LegacyUniformBufferBindings.Entry a = uniforms.entries().get(i);
            LegacyUniformBufferBindings.Entry b = previous.uniformBuffers.entries().get(i);
            if (a.storage != b.storage || a.binding != b.binding || !a.name.equals(b.name)) {
                return false;
            }
        }
        for (int i = 0; i < storage.entries().size(); i++) {
            LegacyStorageBufferBindings.Entry<LegacyBufferStorage> a = storage.entries().get(i);
            LegacyStorageBufferBindings.Entry<LegacyBufferStorage> b = previous.storageBuffers.entries().get(i);
            if (a.storage != b.storage || a.binding != b.binding || !a.name.equals(b.name)) {
                return false;
            }
        }
        return true;
    }

    private void cacheUniformState(Program program, LegacyRecordingSession.UniformState state, long bytes) {
        int slot = program.uniformCursor;
        if (slot >= MAX_CACHED_UNIFORMS_PER_PROGRAM) {
            return;
        }
        program.uniformCursor++;
        LegacyRecordingSession.UniformState previous = slot < program.uniformCache.size()
                ? program.uniformCache.get(slot) : null;
        if (previous == state) {
            return;
        }
        if (slot == program.uniformCache.size()) {
            program.uniformCache.add(null);
        } else {
            program.uniformCache.set(slot, null);
        }
        releaseCachedUniform(program, previous);
        if (cachedUniformPositions < MAX_CACHED_UNIFORM_POSITIONS
                && bytes <= MAX_CACHED_UNIFORM_BYTES - cachedUniformBytes) {
            state.cachedReferences++;
            cachedUniformPositions++;
            cachedUniformBytes += bytes;
            program.uniformCache.set(slot, state);
        }
    }

    private void releaseCachedUniform(Program program, LegacyRecordingSession.UniformState state) {
        if (state != null) {
            state.cachedReferences--;
            cachedUniformPositions--;
            cachedUniformBytes -= state.values.byteSize();
            if (state.cachedReferences == 0 && states.get(program) != state && !session.isLost()) {
                retire(state);
            }
        }
    }

    private void trimUniformCache(Program program, int size) {
        while (program.bindingCache.size() > size) {
            program.bindingCache.remove(program.bindingCache.size() - 1);
        }
        while (program.uniformCache.size() > size) {
            releaseCachedUniform(program, program.uniformCache.remove(program.uniformCache.size() - 1));
        }
    }

    /** Resource identity and order both matter for shared-image sampler state. */
    private static <T> Map<Integer, T> freezeOrderedBindings(Map<Integer, T> current, Map<Integer, T> previous) {
        if (current.isEmpty()) {
            return java.util.Collections.emptyMap();
        }
        return sameOrderedBindings(current, previous) ? previous
                : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(current));
    }

    private static <T> boolean sameOrderedBindings(Map<Integer, T> current, Map<Integer, T> previous) {
        if (current.size() == previous.size()) {
            java.util.Iterator<Map.Entry<Integer, T>> old = previous.entrySet().iterator();
            for (Map.Entry<Integer, T> entry : current.entrySet()) {
                Map.Entry<Integer, T> prior = old.next();
                if (!entry.getKey().equals(prior.getKey()) || entry.getValue() != prior.getValue()) {
                    return false;
                }
            }
            return true;
        }
        return false;
    }

    @Override
    public void RGISetUniformBufferObject(int bindingPoint, BufferObject buffer) {
        checkProducer();
        if (storageBuffers.get(buffer) != null) {
            throw new UnsupportedOperationException("Recorded SSBO/UBO aliases need a shared storage transition");
        }
        if (!caps.contains(Caps.UniformBufferObject) || bindingPoint < 0 || bindingPoint >= com.jme3.renderer.RenderContext.maxBufferObjectUnits) {
            throw new IllegalArgumentException("A supported UBO and non-negative bounded binding point are required");
        }
        Objects.requireNonNull(buffer, "buffer").setBinding(bindingPoint);
        uniformRoles.put(buffer, Boolean.TRUE);
    }

    private LegacyBufferObjectSnapshot uniformBuffer(BufferObject source) {
        if (storageBuffers.get(source) != null) {
            throw new UnsupportedOperationException("Recorded SSBO/UBO aliases need a shared storage transition");
        }
        LegacyBufferObjectSnapshot snapshot = uniformBuffers.get(source);
        if (snapshot == null || !live(snapshot) || !snapshot.matches(source)) {
            if (session == null && bufferVersions >= 1024) {
                throw new IllegalStateException("Producer uniform-buffer version budget exhausted");
            }
            LegacyBufferObjectSnapshot previous = snapshot;
            snapshot = LegacyBufferObjectSnapshot.capture(source, session == null ? 64 * 1024 * 1024L - bufferBytes
                    : session.remaining(LegacyRecordingSession.Kind.UBO));
            if (session != null) {
                session.register(snapshot, source, LegacyRecordingSession.Kind.UBO, snapshot.byteSize());
                retire(previous);
            }
            uniformBuffers.put(source, snapshot);
            bufferVersions++;
            bufferBytes += snapshot.byteSize();
        }
        return snapshot;
    }

    long capturedBufferVersions() {
        checkProducer();
        return bufferVersions;
    }

    long capturedBufferBytes() {
        checkProducer();
        return bufferBytes;
    }

    private Program program(Shader source) {
        return program(source, programs.get(Objects.requireNonNull(source, "shader")));
    }

    private Program program(Shader source, Program result) {
        Objects.requireNonNull(source, "shader");
        if (result == null || !live(result) || !result.source.matches(source, linearizeSrgb)) {
            if (session == null && programVersions >= 64) {
                throw new IllegalStateException("Producer program-version lifetime budget exhausted");
            }
            UniformSeed seed = seeds.get(source);
            if (source.getId() >= 0 && (seed == null || !seed.matches(source, linearizeSrgb))) {
                throw new IllegalStateException("An existing native shader requires an owner-thread uniform seed");
            }
            Program previous = result;
            result = new Program(this, new LegacyShaderSourceSnapshot(source, linearizeSrgb),
                    source.getId(), seed == null ? LegacyUniformSnapshot.empty() : seed.values);
            if (session != null) {
                session.register(result, source, LegacyRecordingSession.Kind.PROGRAM, result.seed.byteSize());
                retire(previous);
                retire(states.remove(previous));
                if (previous != null) {
                    trimUniformCache(previous, 0);
                }
            }
            programs.put(source, result);
            programVersions++;
        }
        if (result.nativeId != source.getId()) {
            throw new IllegalStateException("Source program identity changed; rebuild the producer with a new seed");
        }
        return result;
    }

    /** Starts a new logical version at an explicit direct/record ownership boundary. */
    void importUniformSeed(Shader source, UniformSeed seed) {
        checkProducer();
        uniformChain.check(Long.MAX_VALUE);
        if (active != null || !seed.matches(source, linearizeSrgb)) {
            throw new IllegalArgumentException("Import a matching native shader seed outside recording");
        }
        if (session == null && seedImports >= 64) {
            throw new IllegalStateException("Producer seed-import lifetime budget exhausted");
        }
        chargeUniformBytes(seed.values.byteSize());
        seedImports++;
        Program previous = programs.remove(source);
        if (previous != null) {
            retire(previous);
            retire(states.remove(previous));
            trimUniformCache(previous, 0);
            uniformHistory.remove(previous);
        }
        seeds.put(source, seed);
    }

    private void chargeUniformBytes(long bytes) {
        if (session == null && bytes > 64 * 1024 * 1024L - uniformBytes) {
            throw new IllegalStateException("Producer uniform-history lifetime budget exhausted");
        }
        uniformBytes += bytes;
    }

    static final class UniformSeed {
        private final WeakReference<Shader> source;
        private final LegacyShaderSourceSnapshot definition;
        private final int nativeId;
        final LegacyUniformSnapshot values;

        UniformSeed(Shader source, boolean linearizeSrgb, LegacyUniformSnapshot values) {
            this.source = new WeakReference<>(source);
            definition = new LegacyShaderSourceSnapshot(source, linearizeSrgb);
            nativeId = source.getId();
            this.values = values;
        }

        private boolean matches(Shader shader, boolean linearizeSrgb) {
            return source.get() == shader && nativeId >= 0 && nativeId == shader.getId()
                    && definition.matches(shader, linearizeSrgb);
        }
    }

    static final class Upload implements com.jme3.renderer.rgi.RGITextureUpload {
        final LegacyRecordingSession session;
        final UniformChain chain;
        final long sequence;
        final LegacyTextureSnapshot<LegacyTextureStorage> destination;
        final LegacyTextureRegionSnapshot patch;
        final int x;
        final int y;

        Upload(LegacyRecordingSession session, UniformChain chain, long sequence,
                LegacyTextureSnapshot<LegacyTextureStorage> destination, LegacyTextureRegionSnapshot patch, int x, int y) {
            this.session = session;
            this.chain = chain;
            this.sequence = sequence;
            this.destination = destination;
            this.patch = patch;
            this.x = x;
            this.y = y;
        }
    }

    static final class BufferUpload implements com.jme3.renderer.rgi.RGIBufferUpload {
        final LegacyRecordingSession session;
        final UniformChain chain;
        final long sequence;
        final LegacyBufferUploadSnapshot snapshot;

        BufferUpload(LegacyRecordingSession session, UniformChain chain, long sequence,
                LegacyBufferUploadSnapshot snapshot) {
            this.session = session;
            this.chain = chain;
            this.sequence = sequence;
            this.snapshot = snapshot;
        }
    }

    static final class ImageBinding {
        final LegacyImageBindings<LegacyTextureStorage> view;
        final LegacyTextureSnapshot<LegacyTextureStorage> texture;

        ImageBinding(LegacyImageBindings<LegacyTextureStorage> view,
                LegacyTextureSnapshot<LegacyTextureStorage> texture) {
            this.view = view;
            this.texture = texture;
        }
    }

    /** Failed/discarded batches invalidate only their dependent successors. */
    static final class UniformChain {
        private final java.util.TreeMap<Long, RGICommandList.RecordingStatus> pending = new java.util.TreeMap<>();
        private long firstInvalid = Long.MAX_VALUE;
        private long orderedFrom = Long.MAX_VALUE;

        synchronized void requireOrdered(long sequence) {
            orderedFrom = Math.min(orderedFrom, sequence);
        }

        synchronized void add(long sequence, RGICommandList list) {
            // A completed list may be discarded/reused before its history is checked.
            pending.put(sequence, Objects.requireNonNull(list.getRecordingStatus(), "recording status"));
        }

        synchronized void invalidate(long sequence) {
            firstInvalid = Math.min(firstInvalid, sequence);
        }

        synchronized void check(long sequence) {

            for (var iterator = pending.entrySet().iterator(); iterator.hasNext();) {
                var entry = iterator.next();
                RGICommandList.State state = entry.getValue().getState();
                if (state == RGICommandList.State.EXECUTED) {
                    iterator.remove();
                } else if (state != RGICommandList.State.SEALED && state != RGICommandList.State.EXECUTING) {
                    invalidate(entry.getKey());
                    iterator.remove();
                }
            }
            if (firstInvalid != Long.MAX_VALUE && sequence >= firstInvalid) {
                throw new IllegalStateException("Uniform history chain was cancelled or failed; recreate producer and seed");
            }
            if (sequence != Long.MAX_VALUE && sequence >= orderedFrom && !pending.headMap(sequence).isEmpty()) {
                throw new IllegalStateException("Recorded texture writes require producer-order batch execution");
            }
            if (sequence == Long.MAX_VALUE && pending.size() >= 1024) {
                throw new IllegalStateException("Uniform history pending-batch budget exhausted");
            }

}
    }

    static boolean numerical(VarType type) {
        return type == VarType.IntArray || LegacyUniformSnapshot.packedComponents(type) > 0
                || type == VarType.Boolean || type == VarType.Int || type == VarType.Float
                || type == VarType.Vector2 || type == VarType.Vector3 || type == VarType.Vector4
                || type == VarType.Matrix3 || type == VarType.Matrix4;
    }

    @Override
    public RGIVertexInput RGILegacyVertexInput(VertexBuffer[] attributes, VertexBuffer interleaved,
            VertexBuffer[] instanceData, VertexBuffer indices) {
        checkProducer();
        java.util.List<Input> variants = inputs.get(attributes);
        if (variants == null) {
            variants = new java.util.ArrayList<>();
            inputs.put(attributes, variants);
        }
        Input previous = null;
        for (var iterator = variants.iterator(); iterator.hasNext();) {
            Input candidate = iterator.next();
            if (!live(candidate)) {
                iterator.remove();
            } else if (candidate.snapshot.sameSources(attributes, interleaved, instanceData, indices)) {
                if (candidate.snapshot.matchesKnownSources(attributes, interleaved, instanceData, indices,
                        this::vertexAlias, candidate.aliasLayout == vertexAliasLayout)) {
                    candidate.aliasLayout = vertexAliasLayout;
                    return candidate;
                }
                previous = candidate;
                break;
            }
        }
        if (previous == null && variants.size() >= 1024) {
            throw new IllegalStateException("Producer vertex-input variant budget exhausted");
        }
        LegacyRecordedVertexInput snapshot = LegacyRecordedVertexInput.capture(attributes, interleaved,
                instanceData, indices, this::vertexAlias, session == null ? maximumVertexBytes - vertexBytes
                        : session.remaining(LegacyRecordingSession.Kind.VERTEX_BUFFER), this::captureVertexBuffers);
        Input input = new Input(this, snapshot);
        if (session != null) {
            session.register(input, attributes, LegacyRecordingSession.Kind.INPUT, 0, input.dependencies);
            retire(previous);
        }
        variants.remove(previous);
        variants.add(input);
        vertexVersions++;
        return input;
    }

    /** Interns payload versions independently of alias epochs, LOD index selection and input layouts. */
    private LegacyVertexBufferSnapshot[] captureVertexBuffers(LegacyVertexBufferSnapshot.Plan[] plans,
            long maximumBytes) {
        LegacyVertexBufferSnapshot[] result = new LegacyVertexBufferSnapshot[plans.length];
        LegacyVertexBufferSnapshot[] previous = new LegacyVertexBufferSnapshot[plans.length];
        long missingBytes = 0;
        int missingCount = 0;
        for (int i = 0; i < plans.length; i++) {
            LegacyVertexBufferSnapshot.Plan plan = plans[i];
            LegacyVertexBufferSnapshot[] versions = cpuVertices.get(plan.source);
            previous[i] = versions == null ? null : versions[plan.layoutOnly() ? 1 : 0];
            if (previous[i] != null && live(previous[i]) && previous[i].matches(plan.source)) {
                result[i] = previous[i];
            } else {
                missingBytes += plan.byteSize();
                missingCount++;
            }
        }
        if (missingBytes > maximumBytes) {
            throw new IllegalArgumentException("Shared vertex snapshot budget exhausted: newBytes=" + missingBytes
                    + ", remaining=" + maximumBytes + ", newBuffers=" + missingCount
                    + ", capturedUniqueBytes=" + vertexBytes + ", inputViews=" + vertexVersions);
        }
        java.util.List<LegacyVertexBufferSnapshot> registered = new java.util.ArrayList<>();
        try {
            // Preflight the complete input before copying any missing buffer.
            for (int i = 0; i < plans.length; i++) {
                if (result[i] == null) {
                    result[i] = plans[i].capture();
                }
            }
            for (LegacyVertexBufferSnapshot.Plan plan : plans) {
                if (!plan.isCurrent()) {
                    throw new java.util.ConcurrentModificationException("Vertex input changed before shared publication");
                }
            }
            if (session != null) {
                for (int i = 0; i < plans.length; i++) {
                    if (result[i] != previous[i]) {
                        session.register(result[i], plans[i].source, LegacyRecordingSession.Kind.VERTEX_BUFFER,
                                result[i].byteSize());
                        registered.add(result[i]);
                    }
                }
            }
        } catch (RuntimeException | Error failure) {
            for (LegacyVertexBufferSnapshot snapshot : registered) {
                retireFailedCapture(snapshot, failure);
            }
            throw failure;
        }
        for (int i = 0; i < plans.length; i++) {
            if (result[i] != previous[i]) {
                LegacyVertexBufferSnapshot.Plan plan = plans[i];
                LegacyVertexBufferSnapshot[] versions = cpuVertices.get(plan.source);
                if (versions == null) {
                    versions = new LegacyVertexBufferSnapshot[2];
                    cpuVertices.put(plan.source, versions);
                }
                versions[plan.layoutOnly() ? 1 : 0] = result[i];
                vertexBytes += result[i].byteSize();
                vertexBufferVersions++;
            }
        }
        Throwable retirementFailure = null;
        for (int i = 0; i < plans.length; i++) {
            if (result[i] != previous[i]) {
                try {
                    retire(previous[i]);
                } catch (RuntimeException | Error failure) {
                    if (retirementFailure == null) {
                        retirementFailure = failure;
                    } else if (retirementFailure != failure) {
                        retirementFailure.addSuppressed(failure);
                    }
                }
            }
        }
        if (retirementFailure instanceof Error) {
            throw (Error) retirementFailure;
        }
        if (retirementFailure != null) {
            throw (RuntimeException) retirementFailure;
        }
        return result;
    }

    @Override
    public RGIBuffer RGILegacyBuffer(BufferObject buffer) {
        checkProducer();
        return buffer == null ? null : storageBuffer(buffer);
    }

    private LegacyBufferStorage indirectBuffer(RGIBuffer buffer, boolean optional) {
        if (buffer == null && optional) {
            return null;
        }
        if (!(buffer instanceof LegacyBufferStorage) || !storageVersions.containsKey(buffer) || !live(buffer)) {
            throw new IllegalArgumentException("Indirect buffers must belong to this producer's canonical storage");
        }
        return (LegacyBufferStorage) buffer;
    }

    static void validateIndirectRange(LegacyBufferStorage commands, long offset, int drawCount,
            LegacyBufferStorage count, long countOffset, LegacyBufferStorage statistics,
            int[] sourceVertexCounts, int maxVertex) {
        if (commands == null || offset < 0 || (offset & 3) != 0 || drawCount < 0 || maxVertex < 0
                || countOffset < 0 || (countOffset & 3) != 0
                || sourceVertexCounts != null && sourceVertexCounts.length != drawCount) {
            throw new IllegalArgumentException("Invalid recorded indexed indirect range");
        }
        long bytes = (long) drawCount * 20;
        if (offset > commands.byteSize() || bytes > commands.byteSize() - offset
                || statistics != null && (offset > statistics.byteSize() || bytes > statistics.byteSize() - offset)
                || count != null && (countOffset > count.byteSize() || 4 > count.byteSize() - countOffset)) {
            throw new IllegalArgumentException("Indirect command/count/statistics range exceeds canonical storage");
        }
        if (sourceVertexCounts != null) {
            for (int vertices : sourceVertexCounts) {
                if (vertices < 0) {
                    throw new IllegalArgumentException("Indirect statistics vertex counts must be nonnegative");
                }
            }
        }
    }

    @Override
    public void RGILegacyDrawState(float lineWidth) {
        checkProducer();
        if (!Float.isFinite(lineWidth) || lineWidth <= 0) {
            throw new IllegalArgumentException("Line width must be positive and finite");
        }
        this.lineWidth = lineWidth;
    }

    /** Image.hashCode traverses mutable pixel bytes; cache keys must use identity. */
    static final class WeakIdentityMap<K, V> {
        private final ReferenceQueue<K> collected = new ReferenceQueue<>();
        private final Map<IdentityKey<K>, V> entries = new HashMap<>();
        private final IdentityLookup lookup = new IdentityLookup();
        private final int maximumKeys;

        WeakIdentityMap() {
            this(4096);
        }

        WeakIdentityMap(int maximumKeys) {
            if (maximumKeys <= 0) {
                throw new IllegalArgumentException("Weak identity cache capacity must be positive");
            }
            this.maximumKeys = maximumKeys;
        }

        V get(K source) {
            drain();
            lookup.source = source;
            try {
                return entries.get(lookup);
            } finally {
                lookup.source = null;
            }
        }

        V remove(K source) {
            drain();
            lookup.source = source;
            try {
                return entries.remove(lookup);
            } finally {
                lookup.source = null;
            }
        }

        void removeIf(java.util.function.BiPredicate<K, V> predicate) {
            drain();
            entries.entrySet().removeIf(entry -> {
                K source = entry.getKey().get();
                return source == null || predicate.test(source, entry.getValue());
            });
        }

        void put(K source, V value) {
            drain();
            if (entries.size() >= maximumKeys) {
                lookup.source = source;
                try {
                    if (!entries.containsKey(lookup)) {
                        throw new IllegalStateException("Producer weak identity-cache budget exhausted");
                    }
                } finally {
                    lookup.source = null;
                }
            }
            entries.put(new IdentityKey<>(source, collected), value);
        }

        void clear() {
            entries.clear();
            drain();
        }

        void forEachValue(java.util.function.Consumer<? super V> action) {
            entries.values().forEach(action);
        }

        void sweep() {
            drain();
            entries.entrySet().removeIf(entry -> entry.getKey().get() == null);
        }

        private void drain() {
            java.lang.ref.Reference<? extends K> dead;
            while ((dead = collected.poll()) != null) {
                entries.remove(dead);
            }
        }
    }

    /** Producer-only lookup, never stored in a map or left holding its source. */
    private static final class IdentityLookup {
        Object source;

        @Override
        public int hashCode() {
            return System.identityHashCode(source);
        }

        @Override
        public boolean equals(Object other) {
            return this == other || source != null && other instanceof IdentityKey
                    && source == ((IdentityKey<?>) other).get();
        }
    }

    private static final class IdentityKey<K> extends WeakReference<K> {
        private final int hash;

        IdentityKey(K source, ReferenceQueue<K> queue) {
            super(source, queue);
            hash = System.identityHashCode(source);
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            Object source = get();
            return source != null && (other instanceof IdentityKey && source == ((IdentityKey<?>) other).get()
                    || other instanceof IdentityLookup && source == ((IdentityLookup) other).source);
        }
    }

    abstract static class Handle {
        final LegacyRecordingBackend owner;

        Handle(LegacyRecordingBackend owner) {
            this.owner = owner;
        }
    }

    static final class Program extends Handle implements RGIShaderProgram {
        final LegacyShaderSourceSnapshot source;
        final boolean linearizeSrgb;
        final int nativeId;
        final LegacyUniformSnapshot seed;
        // Device publishes only immutable names; source shader objects stay producer-owned.
        volatile java.util.Set<String> activeUniformNames;
        volatile LegacyTextureUnitSelection samplerSelection;
        volatile LegacyTextureUnitSelection imageSelection;
        LegacyUniformSnapshot.CapturePlan capturePlan;
        // Producer-only cursor; playback consumes immutable Bindings instead.
        final java.util.ArrayList<LegacyRecordingSession.UniformState> uniformCache = new java.util.ArrayList<>();
        // Weak descriptors never keep obsolete texture payloads alive after native retirement.
        final java.util.ArrayList<WeakReference<Bindings>> bindingCache = new java.util.ArrayList<>();
        int uniformCursor;
        private Pipeline cachedPipeline;

        Program(LegacyRecordingBackend owner, LegacyShaderSourceSnapshot source, int nativeId, LegacyUniformSnapshot seed) {
            super(owner);
            this.source = source;
            linearizeSrgb = owner.linearizeSrgb;
            this.nativeId = nativeId;
            this.seed = seed;
        }
    }

    static class Bindings extends Handle implements RGIShaderBindings {
        final Program program;
        final long sequence;
        final LegacyUniformSnapshot uniforms;
        final LegacyRecordingSession.UniformState state;
        final LegacyUniformBufferBindings uniformBuffers;
        final LegacyStorageBufferBindings<LegacyBufferStorage> storageBuffers;
        final Map<Integer, ImageBinding> images;
        final Map<Integer, LegacyTextureSnapshot<LegacyTextureStorage>> textures;
        final LegacyTextureUnitSelection samplerSelection;
        final LegacyTextureUnitSelection.SamplerPlan samplerPlan;
        final LegacyTextureUnitSelection imageSelection;
        final long samplerUnits;
        final long imageUnits;
        final Map<Integer, LegacyTextureSnapshot<LegacyTextureStorage>> playbackTextures;
        final com.jme3.renderer.rgi.RGIResource[] dependencies;
        final OpenGLResourceRetention.BindingPlan retentionPlan;
        private LegacyRecordingSession.PinPlan producerPlan;

        Bindings(LegacyRecordingBackend owner, Program program, LegacyUniformSnapshot uniforms,
                LegacyRecordingSession.UniformState state,
                Map<Integer, LegacyTextureSnapshot<LegacyTextureStorage>> textures,
                LegacyUniformBufferBindings uniformBuffers) {
            this(owner, program, uniforms, state, textures, uniformBuffers,
                    LegacyStorageBufferBindings.<LegacyBufferStorage>capture(new Shader(), source -> null, storage -> 0), java.util.Collections.emptyMap());
        }

        Bindings(LegacyRecordingBackend owner, Program program, LegacyUniformSnapshot uniforms,
                LegacyRecordingSession.UniformState state,
                Map<Integer, LegacyTextureSnapshot<LegacyTextureStorage>> textures,
                LegacyUniformBufferBindings uniformBuffers, LegacyStorageBufferBindings<LegacyBufferStorage> storageBuffers,
                Map<Integer, ImageBinding> images) {
            super(owner);
            this.program = program;
            this.sequence = owner.sequence;
            this.uniforms = uniforms;
            this.state = state;
            this.uniformBuffers = uniformBuffers;
            this.storageBuffers = storageBuffers;
            imageSelection = program.imageSelection;
            imageUnits = imageSelection == null ? -1L : imageSelection.resolveUnits(uniforms);
            this.images = imageSelection == null ? images : imageSelection.selectImages(uniforms, images);
            samplerSelection = program.samplerSelection;
            samplerUnits = samplerSelection == null ? -1L : samplerSelection.resolveUnits(uniforms);
            Map<Integer, LegacyTextureSnapshot<LegacyTextureStorage>> complete = java.util.Collections.unmodifiableMap(textures);
            this.textures = samplerSelection == null ? complete : samplerSelection.select(uniforms, complete);
            samplerPlan = samplerSelection == null ? null
                    : new LegacyTextureUnitSelection.SamplerPlan(samplerUnits, this.textures);
            playbackTextures = this.textures;
            dependencies = collectBindingDependencies(this);
            retentionPlan = new OpenGLResourceRetention.BindingPlan();
        }

        /** Producer-only metadata; cached plans do not acquire ownership by themselves. */
        LegacyRecordingSession.ProducerPin pinResources() {
            if (producerPlan == null) {
                com.jme3.renderer.rgi.RGIResource[] resources =
                        new com.jme3.renderer.rgi.RGIResource[dependencies.length - 1];
                resources[0] = dependencies[0];
                System.arraycopy(dependencies, 2, resources, 1, dependencies.length - 2);
                producerPlan = owner.session.planPins(resources);
            }
            return producerPlan.acquire();
        }
    }

    /** Shares immutable bindings while preserving this draw's batch ordering. */
    static final class DrawBindings implements RGIShaderBindings {
        final Bindings snapshot;
        final long sequence;

        DrawBindings(Bindings source) {
            snapshot = source;
            sequence = source.owner.sequence;
        }
    }

    private static com.jme3.renderer.rgi.RGIResource[] bindingDependencies(Bindings bindings) {
        return bindings.dependencies;
    }

    private static com.jme3.renderer.rgi.RGIResource[] collectBindingDependencies(Bindings bindings) {
        int size = 2 + bindings.playbackTextures.size() + bindings.uniformBuffers.entries().size()
                + bindings.storageBuffers.entries().size() + bindings.images.size();
        com.jme3.renderer.rgi.RGIResource[] dependencies = new com.jme3.renderer.rgi.RGIResource[size];
        int index = 0;
        dependencies[index++] = bindings.program;
        dependencies[index++] = bindings.state;
        for (LegacyTextureSnapshot<LegacyTextureStorage> texture : bindings.playbackTextures.values()) {
            dependencies[index++] = texture;
        }
        for (LegacyUniformBufferBindings.Entry entry : bindings.uniformBuffers.entries()) {
            dependencies[index++] = entry.storage;
        }
        for (LegacyStorageBufferBindings.Entry<LegacyBufferStorage> entry : bindings.storageBuffers.entries()) {
            dependencies[index++] = entry.storage;
        }
        for (ImageBinding image : bindings.images.values()) {
            dependencies[index++] = image.texture;
        }
        return dependencies;
    }

    static final class Input extends Handle implements RGIVertexInput {
        final LegacyRecordedVertexInput snapshot;
        // The snapshot's dependency identities never change. Rebinding still
        // validates each version; it need not rebuild the same dependency set.
        final com.jme3.renderer.rgi.RGIResource[] dependencies;
        // Producer-only table generation. Device execution never reads this field.
        private Object aliasLayout;

        Input(LegacyRecordingBackend owner, LegacyRecordedVertexInput snapshot) {
            super(owner);
            this.snapshot = snapshot;
            dependencies = snapshot.dependencies();
            aliasLayout = owner.vertexAliasLayout;
        }
    }

    static class Pipeline extends Handle implements RGIGraphicsPipeline {
        final Program program;
        final RenderState state;
        final Mesh.Mode topology;
        final int patchVertices;

        Pipeline(LegacyRecordingBackend owner, Program program, RenderState state, Mesh.Mode topology, int patchVertices) {
            super(owner);
            this.program = program;
            this.state = state;
            this.topology = topology;
            this.patchVertices = patchVertices;
        }
    }

    /** CPU command payload; its recording scope retains the native program separately. */
    static final class DrawPipeline extends Pipeline {
        final int x;
        final int y;
        final int width;
        final int height;
        final boolean clipped;
        final int clipX;
        final int clipY;
        final int clipWidth;
        final int clipHeight;
        final float depthStart;
        final float depthEnd;
        final float lineWidth;

        DrawPipeline(Pipeline pipeline) {
            super(pipeline.owner, pipeline.program, pipeline.state, pipeline.topology, pipeline.patchVertices);
            LegacyRecordingBackend source = pipeline.owner;
            x = source.x;
            y = source.y;
            width = source.width;
            height = source.height;
            clipped = source.clipped;
            clipX = source.clipX;
            clipY = source.clipY;
            clipWidth = source.clipWidth;
            clipHeight = source.clipHeight;
            depthStart = source.depthStart;
            depthEnd = source.depthEnd;
            lineWidth = source.lineWidth;
        }

        boolean matches(Pipeline current) {
            LegacyRecordingBackend source = current.owner;
            return program == current.program && topology == current.topology
                    && patchVertices == current.patchVertices && state.equals(current.state)
                    && x == source.x && y == source.y && width == source.width && height == source.height
                    && clipped == source.clipped && clipX == source.clipX && clipY == source.clipY
                    && clipWidth == source.clipWidth && clipHeight == source.clipHeight
                    && depthStart == source.depthStart && depthEnd == source.depthEnd
                    && lineWidth == source.lineWidth;
        }
    }

    private final class RecordingContext implements RGICommandContext {
        private Pipeline pipeline;
        private Bindings bindings;
        private Input input;
        private DrawPipeline emittedPipeline;
        private Input emittedInput;
        private int lastDrawCommandCount = -1;
        private LegacyRecordingSession.ProducerPin pipelinePin;
        private LegacyRecordingSession.ProducerPin bindingsPin;
        private LegacyRecordingSession.ProducerPin uniformPin;
        private LegacyRecordingSession.ProducerPin inputPin;

        void detach(java.util.Set<com.jme3.renderer.rgi.RGIResource> deleted,
                java.util.List<LegacyRecordingSession.ProducerPin> pins) {
            if (pipeline != null && deleted.contains(pipeline.program)) {
                pipeline = null;
                if (pipelinePin != null) {
                    pins.add(pipelinePin);
                    pipelinePin = null;
                }
            }
            if (bindings != null && intersects(deleted, bindingDependencies(bindings))) {
                bindings = null;
                if (bindingsPin != null) {
                    pins.add(bindingsPin);
                    bindingsPin = null;
                }
                if (uniformPin != null) {
                    pins.add(uniformPin);
                    uniformPin = null;
                }
            }
            if (input != null && (deleted.contains(input) || intersects(deleted, input.dependencies))) {
                input = null;
                if (inputPin != null) {
                    pins.add(inputPin);
                    inputPin = null;
                }
            }
        }

        void reset() {
            emittedPipeline = null;
            emittedInput = null;
            lastDrawCommandCount = -1;
            LegacyRecordingSession.ProducerPin[] released = {pipelinePin, bindingsPin, uniformPin, inputPin};
            pipelinePin = null;
            bindingsPin = null;
            uniformPin = null;
            inputPin = null;
            pipeline = null;
            bindings = null;
            input = null;
            Throwable failure = null;
            for (LegacyRecordingSession.ProducerPin pin : released) {
                if (pin != null) {
                    try {
                        pin.close();
                    } catch (RuntimeException | Error problem) {
                        if (failure == null) {
                            failure = problem;
                        } else if (failure != problem) {
                            failure.addSuppressed(problem);
                        }
                    }
                }
            }
            if (failure instanceof Error) {
                throw (Error) failure;
            }
            if (failure != null) {
                throw (RuntimeException) failure;
            }
        }

        private <T extends Handle> T handle(Object value, Class<T> type) {
            recording();
            if (!type.isInstance(value) || type.cast(value).owner != LegacyRecordingBackend.this) {
                throw new IllegalArgumentException("Foreign recording handle");
            }
            T result = type.cast(value);
            if (deletedVersions.containsKey(result)
                    || result instanceof Pipeline && !live(((Pipeline) result).program)
                    || result instanceof Bindings && hasDeletedDependency(bindingDependencies((Bindings) result))
                    || result instanceof Input && (!live((Input) result)
                    || hasDeletedDependency(((Input) result).dependencies))) {
                throw new IllegalStateException("A deleted recording version cannot be rebound");
            }
            return result;
        }

        @Override
        public void RGISetGraphicsPipeline(RGIGraphicsPipeline pipeline) {
            if (session != null && pipeline != null && this.pipeline == pipeline) {
                recording();
                // Pending pins protect this version; explicit deletion detaches it.
                return;
            }
            Pipeline replacement = handle(pipeline, Pipeline.class);
            if (this.pipeline != null && this.pipeline.program == replacement.program) {
                this.pipeline = replacement;
                return;
            }
            LegacyRecordingSession.ProducerPin pin = session == null ? null : session.pin(replacement.program);
            LegacyRecordingSession.ProducerPin previous = pipelinePin;
            pipelinePin = pin;
            this.pipeline = replacement;
            if (previous != null) {
                previous.close();
            }
        }

        @Override
        public void RGISetShaderBindings(RGIShaderBindings bindings) {
            if (session != null && bindings != null && this.bindings == bindings) {
                recording();
                return;
            }
            Bindings replacement = handle(bindings, Bindings.class);
            if (this.bindings == replacement) {
                return;
            }
            if (session == null) {
                this.bindings = replacement;
                return;
            }
            boolean sameResources = this.bindings != null && sameBindingResources(this.bindings, replacement);
            boolean sameUniforms = this.bindings != null && this.bindings.state == replacement.state;
            LegacyRecordingSession.ProducerPin nextResources = bindingsPin;
            LegacyRecordingSession.ProducerPin nextUniforms;
            if (!sameResources) {
                nextResources = replacement.pinResources();
            }
            try {
                nextUniforms = sameUniforms ? uniformPin : session.pin(replacement.state);
            } catch (RuntimeException | Error failure) {
                if (!sameResources) {
                    try {
                        nextResources.close();
                    } catch (RuntimeException | Error cleanup) {
                        failure.addSuppressed(cleanup);
                    }
                }
                throw failure;
            }
            LegacyRecordingSession.ProducerPin previousResources = sameResources ? null : bindingsPin;
            LegacyRecordingSession.ProducerPin previousUniforms = sameUniforms ? null : uniformPin;
            bindingsPin = nextResources;
            uniformPin = nextUniforms;
            this.bindings = replacement;
            try {
                if (previousResources != null) {
                    previousResources.close();
                }
            } finally {
                if (previousUniforms != null) {
                    previousUniforms.close();
                }
            }
        }

        private boolean sameBindingResources(Bindings first, Bindings second) {
            com.jme3.renderer.rgi.RGIResource[] a = bindingDependencies(first);
            com.jme3.renderer.rgi.RGIResource[] b = bindingDependencies(second);
            if (a.length != b.length) {
                return false;
            }
            for (int i = 0; i < a.length; i++) {
                // collectBindingDependencies puts numerical state at index 1.
                if (i != 1 && a[i] != b[i]) {
                    return false;
                }
            }
            return true;
        }

        @Override
        public void RGISetVertexInput(RGIVertexInput input) {
            if (session != null && input != null && this.input == input) {
                recording();
                return;
            }
            Input replacement = handle(input, Input.class);
            if (this.input == replacement) {
                return;
            }
            LegacyRecordingSession.ProducerPin pin = session == null ? null : session.pin(replacement);
            LegacyRecordingSession.ProducerPin previous = inputPin;
            inputPin = pin;
            this.input = replacement;
            if (previous != null) {
                previous.close();
            }
        }

        private RGICommandList bind() {
            RGICommandList list = recording();
            if (list.getCommandCount() != lastDrawCommandCount) {
                // Uploads, compute, passes and caller-inserted commands may
                // change playback state. Only fold uninterrupted draw runs.
                emittedPipeline = null;
                emittedInput = null;
            }
            requireCompleteStorageChanges();
            if (pipeline == null || bindings == null || input == null || pipeline.program != bindings.program
                    || width <= 0 || height <= 0) {
                throw new IllegalStateException("Draw requires matching shader/input state and a recording viewport");
            }
            bindTarget();
            if (boundTarget.layout != null) {
                int reads = (pipeline.state.isDepthTest() ? 2 : 0) | (pipeline.state.isStencilTest() ? 4 : 0)
                        | (pipeline.state.getBlendMode() != RenderState.BlendMode.Off ? 1 : 0);
                boundTarget.layout.require(reads);
            }
            RGIShaderBindings drawBindings = bindings;
            if (session != null) {
                drawBindings = new DrawBindings(bindings);
            }
            if (emittedPipeline == null || !emittedPipeline.matches(pipeline)) {
                DrawPipeline drawPipeline = new DrawPipeline(pipeline);
                list.RGISetGraphicsPipeline(drawPipeline);
                emittedPipeline = drawPipeline;
            }
            list.RGISetShaderBindings(drawBindings);
            if (emittedInput != input) {
                list.RGISetVertexInput(input);
                emittedInput = input;
            }
            return list;
        }

        @Override
        public void RGIDrawPrimitive(int firstVertex, int vertexCount, int instanceCount) {
            if (input != null) {
                input.snapshot.validateDirectDraw(firstVertex, vertexCount, instanceCount, 0, false, 0);
            }
            bind().RGIDrawPrimitive(firstVertex, vertexCount, instanceCount);
            recordDrawProduction(vertexCount, instanceCount);
        }

        @Override
        public void RGIDrawIndexedPrimitive(int firstIndex, int indexCount, int baseVertex,
                int instanceCount, int firstInstance, int maxVertex) {
            if (input != null) {
                input.snapshot.validateDirectDraw(0, indexCount, instanceCount, firstInstance, true, maxVertex);
            }
            bind().RGIDrawIndexedPrimitive(firstIndex, indexCount, baseVertex, instanceCount, firstInstance, maxVertex);
            recordDrawProduction(indexCount, instanceCount);
        }

        private void recordDrawProduction(int count, int instances) {
            lastDrawCommandCount = recording().getCommandCount();
            if (boundTarget.layout != null) {
                boundTarget.layout.recordDraw(pipeline.state, pipeline.topology, count, instances,
                        x, y, width, height, clipped, clipX, clipY, clipWidth, clipHeight);
                // Later sampling/readback must never precede this producing batch.
                uniformChain.requireOrdered(sequence);
            }
        }

        @Override
        public void RGIDrawIndexedIndirect(RGIBuffer commands, long byteOffset, int drawCount,
                RGIBuffer countBuffer, long countOffset, RGIBuffer statisticsSource,
                int[] sourceVertexCounts, int maxVertex) {
            recording();
            LegacyBufferStorage commandStorage = indirectBuffer(commands, false);
            LegacyBufferStorage countStorage = indirectBuffer(countBuffer, true);
            LegacyBufferStorage statisticsStorage = indirectBuffer(statisticsSource, true);
            validateIndirectRange(commandStorage, byteOffset, drawCount, countStorage, countOffset,
                    statisticsStorage, sourceVertexCounts, maxVertex);
            if (countStorage != null && !caps.contains(Caps.IndirectDrawCount)) {
                throw new UnsupportedOperationException("The device does not support indirect draw counts");
            }
            if (drawCount == 0) {
                return;
            }
            if (pipeline == null || pipeline.topology != Mesh.Mode.Triangles
                    || input == null || !input.snapshot.hasIndices()) {
                throw new IllegalStateException("Recorded indirect draws require indexed triangle input");
            }
            bind().RGIDrawIndexedIndirect(commandStorage, byteOffset, drawCount, countStorage,
                    countOffset, statisticsStorage, sourceVertexCounts, maxVertex);
            lastDrawCommandCount = recording().getCommandCount();
            // GPU-generated index/instance counts retain the ordinary GL command
            // validity contract. No CPU shadow is read and no coverage is inferred.
            uniformChain.requireOrdered(sequence);
        }

        @Override
        public void RGIDispatch(int x, int y, int z) {
            RGICommandList list = recording();
            requireCompleteStorageChanges();
            if (!caps.contains(Caps.OpenGL43) || bindings == null || !bindings.program.source.isComputeOnly()
                    || x < 1 || y < 1 || z < 1 || x > 65535 || y > 65535 || z > 65535) {
                throw new IllegalArgumentException("Dispatch needs compute-only bindings and valid group counts");
            }
            DrawBindings frozen = new DrawBindings(bindings);
            list.RGISetShaderBindings(frozen);
            list.RGIDispatch(x, y, z);
            for (ImageBinding image : frozen.snapshot.images.values()) {
                if (image.view.writes() && image.view.storage() instanceof LegacyRenderTargets.Storage) {
                    ((LegacyRenderTargets.Storage) image.view.storage()).recordImageWrite(image.view.mip(), image.view.layer());
                }
            }
            uniformChain.requireOrdered(sequence);
        }
    }
}
