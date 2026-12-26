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
package com.jme3.renderer.vulkan;

import com.jme3.renderer.rgi.*;
import com.jme3.renderer.rgi.pso.RGIPSODescriptor;
import com.jme3.renderer.rgi.pso.RGIPSOManager;
import com.jme3.material.RenderState;
import com.jme3.scene.VertexBuffer;
import com.jme3.shader.Shader.ShaderType;
import com.jme3.shader.VarType;
import com.jme3.system.AppSettings;
import com.jme3.texture.Image;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.*;
import static org.lwjgl.vulkan.VK10.*;

/**
 * Optional Vulkan 1.0 offscreen driver using the same RGICommandContext contract
 * as OpenGL. Native parallel recording defaults to two workers, configured before
 * construction with {@code jme.vulkan.recordingThreads=0..8}; zero selects serial
 * recording. Batches contain {@code jme.vulkan.recordingBatchDraws} draw calls
 * (default512, range1..4096), or split earlier at the bounded command-storage limit;
 * short tails record on the device thread. A pass that publishes no worker batch
 * replays directly into the primary buffer, avoiding a local secondary buffer.
 * A target observed only below the batch threshold records directly on subsequent
 * passes, avoiding packet encoding/replay. It still draws everything if work grows;
 * reaching the threshold enables packet recording on its next use. The target's
 * maximum is retained until destruction, so repeated large passes keep workers.
 * Once parallel recording starts, remaining tails use ordered secondaries.
 * This is independent of RGIBypass.
 * GameThread still runs scene updates and FrameGraph callbacks in dependency order.
 * Workers record fixed native bindings into secondary command buffers; they never
 * read mutable Material/Geometry or invoke FrameGraph callbacks. Only the device
 * thread executes secondaries and submits. Each worker owns a pool per in-flight
 * slot; reuse waits for that slot's GPU fence. Pending CPU batches are bounded to
 * twice the worker count. Each worker/slot has a4096-secondary safety limit.
 * Pass termination joins recording, preserving draw/clear/transparent order;
 * resource updates and barriers remain ordered on the primary command buffer.
 * Changing the mode requires closing and recreating the driver. This experimental
 * option does not imply a performance gain or complete Vulkan scene acceptance.
 *
 * {@code jme.vulkan.parallelPasses=true} (default true) instead
 * groups complete native graphics passes in worker-owned primary buffers.
 * {@code jme.vulkan.recordingBatchPasses=1..64} limits each group (default10).
 * Reaching the draw/packet threshold also publishes a group after its current pass.
 * Targets observed at or above the draw threshold retain independently recorded
 * secondary chunks within each pass. Unknown targets use that path initially;
 * this keeps a large single pass from occupying only one recording worker.
 * Intervening image transitions, compute dispatches and memory barriers are
 * recorded with the group. Larger resource uploads, queries and copies end the
 * group and use device-thread buffers;
 * submission joins the workers and submits all buffers in their original order.
 * GPU dependencies remain intact even when host recording overlaps. This does
 * not parallelize material preparation or arbitrary FrameGraph Java callbacks.
 * It requires at least one recording worker; zero retains serial behavior.
 * A previously short pass that grows publishes bounded continuations at the
 * draw/packet threshold. Continuations LOAD preserved color/depth/stencil and
 * restore native bindings, viewport and scissor; logical draw order is unchanged.
 * A packet is limited to65536 commands between draws/clears, and a submission
 * to4096 owner segments and4096 buffers per worker. Exceeding these bounds fails explicitly;
 * set parallelPasses=false before recreating the driver to restore batch recording.
 * This selection is independent of pass names: shadow, velocity and custom
 * graphics passes use the same target/command-size routing. It does not create
 * a persistent FrameGraph Draw list or enable native command-buffer reuse.
 * TestRGIRenderPaths documents automated four-path checks for this option.
 * Small aligned buffer updates up to4096 bytes copy their payload into bounded
 * worker packets (128KiB per group) and retain their transfer barriers.
 * Optional {@code jme.vulkan.reusePassCommands=true} (default false) compares the
 * complete group before reusing its native command buffer. The option requires
 * parallelPasses. Draws, transitions, clear values and update payloads must match;
 * native deletion or descriptor rewrites conservatively invalidate reuse.
 * Each worker/submission slot retains at most4MiB of comparison snapshots.
 * Slots are reused only after GPU completion. Changed/oversized groups record
 * normally; mutable scene preparation is never skipped by this native cache.
 * TestRGIParallelPasses checks dependent passes against a CPU pixel oracle.
 * Optional {@code jme.vulkan.reusePassDispatch=true} (default false) also skips
 * dispatching a recording task for a matching completed native group. It requires
 * reusePassCommands. The owner compares immutable snapshots only after successful
 * host completion and submission-slot GPU completion. Changed groups keep worker
 * recording, and all groups retain their original queue order.
 * Optional {@code jme.vulkan.submitOnWorker=true} (default false) submits ordered
 * groups on the first existing recorder, without enabling RGIThread. It requires
 * parallelPasses and at least one worker. Submission slots remain unavailable
 * until both host submission and GPU completion; polling never treats an old
 * signaled fence as completion of a queued submission. Bounded waits include host
 * submission time, and close drains host tasks before waiting for device idle.
 * Optional {@code jme.vulkan.preparedReadOnlyBuffers=true} (default false)
 * extends the prepared-draw cache to reflected read-only UBO/SSBO inputs.
 * It requires preparedDraws or retainedGeometry. Each draw still imports changed
 * buffer contents and validates the current binding; shader writes and storage
 * images keep ordinary preparation. Select before device creation, and recreate
 * the device with the option false to restore the previous eligibility rules.
 *
 * <pre>{@code
 * // 第一步：在创建设备／应用上下文之前配置 Vulkan 原生命令录制工作线程。
 * System.setProperty("jme.vulkan.recordingThreads", "2");
 * System.setProperty("jme.vulkan.recordingBatchDraws", "512");
 * // 默认开启整批 Pass 并发录制，不改变 FrameGraph 回调所属线程。
 * // 设为 false 并重建设备可恢复仅在 Pass 内分批的录制方式。
 * System.setProperty("jme.vulkan.parallelPasses", "true");
 * System.setProperty("jme.vulkan.recordingBatchPasses", "10");
 * // 可选：整组原生命令和资源版本未变时，复用该 GPU 帧槽的命令缓冲。
 * System.setProperty("jme.vulkan.reusePassCommands", "true");
 * // 可选：GPU 帧槽完成且整组记录未变时，直接复用完成结果，省掉录制任务派发。
 * System.setProperty("jme.vulkan.reusePassDispatch", "true");
 * // 可选：由同一个 Vulkan worker 顺序提交，GPU 完成信号仍控制帧槽复用。
 * System.setProperty("jme.vulkan.submitOnWorker", "true");
 * // 可选：缓存只读 UBO/SSBO 绘制的稳定绑定，缓冲内容仍逐次按需更新。
 * System.setProperty("jme.vulkan.preparedDraws", "true");
 * System.setProperty("jme.vulkan.preparedReadOnlyBuffers", "true");
 * // 第二步：仍使用普通 FrameGraph / Material；RGIBypass 可保持 true。
 * VulkanDrv driver = new VulkanDrv();
 * // 第三步：按正常顺序录入资源和绘制命令，不在工作线程操作场景。
 * // 第四步：完成验收后关闭设备；恢复串行录制需重建设备。
 * driver.RGICloseResourceCommands();
 * System.setProperty("jme.vulkan.recordingThreads", "0");
 * System.clearProperty("jme.vulkan.recordingBatchDraws");
 * System.clearProperty("jme.vulkan.parallelPasses");
 * System.clearProperty("jme.vulkan.recordingBatchPasses");
 * System.clearProperty("jme.vulkan.reusePassCommands");
 * System.clearProperty("jme.vulkan.reusePassDispatch");
 * System.clearProperty("jme.vulkan.submitOnWorker");
 * System.clearProperty("jme.vulkan.preparedReadOnlyBuffers");
 * // 第五步：再次启用默认两个工作线程，清除属性后创建新的设备。
 * System.clearProperty("jme.vulkan.recordingThreads");
 * }</pre>
 *
 * GPU-consumed mapped buffers prefer device-local coherent memory when compatible;
 * unavailable or exhausted local heaps fall back to another coherent host-visible
 * type. Upload and readback allocations retain their host-oriented selection.
 * This memory placement does not change resource ownership or completion rules.
 *
 * The current subset accepts single/multisample 2D color/depth attachments,
 * triangle lists/strips/fans, multiple vertex/instance streams, named sampled
 * resources, independent samplers, uniform/storage blocks and compute images
 * in descriptor set 0. Writable graphics storage blocks require device support.
 * Fixed state includes blending, culling, color writes, depth and stencil;
 * optional depth formats are Depth16, Depth24, Depth32F and Depth24Stencil8.
 * Vertex storage supports Float/Half and signed/unsigned 8/16-bit conversion
 * to float inputs, with optional normalization. Imported legacy meshes with
 * missing shader inputs use the GL default (0, 0, 0, 1) from one shared
 * zero-stride binding. Supplying the mesh attribute overrides that default.
 * Explicit RGI layouts still require matching stream declarations.
 * Instance divisors above one and 32-bit integer conversion remain unsupported.
 * Line lists/strips and wireframe
 * use Bresenham rasterization when EXT_line_rasterization is available; otherwise
 * they use native default lines. Wireframe requires fillModeNonSolid. Width1 is
 * the default, wider lines are clamped to the enabled device range. See
 * TestRGILines for switching/restoration and verification. Polygon offset maps
 * to native depth bias.
 * Programmable point pipelines currently require largePoints. Generated vertex
 * wrappers initialize point size to1 before application writes; the fragment
 * adapter preserves OpenGL point-coordinate orientation with positive viewports.
 * Multisample color resolves and equal-sample copies require matching extents
 * and formats. sampler2DMS reads individual color/depth samples. CPU readback
 * requires a resolved single-sample target. Depth resolve uses sample zero through
 * KHR_depth_stencil_resolve when available; packed depth/stencil resolve is not
 * yet supported. OpenGL driver-specific depth resolve selection may differ.
 * See TestRGIMultisample for construction, switching and lifetime examples.
 * The ordinary renderer preserves alpha-to-coverage as pipeline state, default
 * disabled; callers can toggle it with Renderer.setAlphaToCoverage and restore
 * their previous value after the affected draws.
 * Ordinary anisotropic texture filtering uses the enabled device feature and
 * clamps to its queried limit. Texture level zero inherits the renderer default
 * (initially1); level1 disables anisotropy for that texture. Devices without the
 * feature retain isotropic sampling. TestRGIMaterialPrograms documents paired
 * global-default, per-texture override and stretched-UV verification.
 * Renderer framebuffer changes select the full target viewport, matching OpenGL;
 * rebinding an unchanged current target and framebuffer copies retain the caller's
 * viewport. Set a sub-viewport after switching targets. Readback uses that current
 * viewport. TestRGIRetainedPasses verifies queued draws and target-switch readback.
 * Empty vertex declarations allow shader-generated vertices. Zero vertex stride
 * means tightly packed, as in OpenGL. Program creation reflects sparse bindings and block
 * byte extents from SPIR-V; descriptor arrays and unsupported resource dimensions
 * are rejected explicitly. Uniform/storage ranges are checked against device limits.
 * ShaderBindings are immutable and use reusable descriptor-pool pages. Plain
 * numeric data uses aligned slices of persistently mapped uniform pages (256KiB
 * minimum). Live bindings own distinct slices; an entire page is reusable only
 * after all its bindings retire behind GPU completion. Completed pages are cached
 * within64 pages /16MiB actual native allocation bytes. No application changes
 * or shader modifications are required; explicit bindings keep their lifetime.
 * Completed descriptor sets are recycled within their program (at most8192
 * cached across the device), fully rewritten before reuse and drained when the
 * program is destroyed. No in-flight descriptor is overwritten.
 * Generated numeric blocks use one aligned dynamic uniform offset per binding.
 * Immutable descriptor contents are shared across draws within a2048-entry LRU;
 * parameter values and offsets are not part of that cache. Resource identities,
 * native views and logical ranges are checked, and eviction waits for all live
 * binding leases. Serial and worker-recorded commands carry the same offsets.
 * Ordinary materials retain one immutable binding per live program when packed
 * numeric values and resource bindings are unchanged. Changes allocate a new
 * slice; replacement/program deletion retires the prior binding after GPU use.
 * These live slices may pin arena pages in addition to the empty-page cache.
 * Complete retained records reuse Uniform identity/binding validation while
 * mapping and binding revisions remain unchanged. Numeric values still update.
 * Escaped mutable map views and custom Uniform subclasses use ordinary checks;
 * no authored shader declaration or material setup change is required.
 * Optional -Djme.vulkan.preparedVertexDependencies=true uses resource-change
 * notifications for imported vertex-input validity, avoiding repeated layout and
 * content-version inspection. Default false preserves the field-check path while
 * performance acceptance is pending. The setting is captured at device creation;
 * restore false before creating the next device. Mutable array membership is
 * still checked; custom VertexBuffer subclasses fall back to field checks.
 * Source updates and layout setters stay on their established owner thread.
 * Eviction/program deletion/device close unsubscribe; GPU retirement is unchanged.
 * This is vertex-input reuse, not a complete persistent Material draw cache.
 * See TestRGIVertexStreams for the paired verification command.
 *
 * Optional -Djme.vulkan.preparedDraws=true (default false) retains complete direct
 * draw records by weak Geometry identity, program, target and draw ordinal.
 * Each record keeps its pipeline, resource bindings, vertex/index input and
 * draw range. Effective scalar/matrix values are checked against that source's
 * own packed state, so another object using the same Shader does not force a new
 * upload. Dynamic values still update; arrays compare their effective values,
 * including zeroed tails after shortening. Each source retains at most three
 * parameter versions. Changing values may rewrite a version only after its entire
 * recorded GPU prefix has completed; unchanged values may share in-flight storage.
 * If all versions are busy, a transient binding preserves the draw without waiting.
 * Completion is observed at ordinary queue boundaries, not polled per draw.
 * Continuously changing sources share CPU packing storage; staggered probes at
 * most16 frames apart restore source-local value reuse when data stabilizes.
 * Staging identity and revision are both checked; probes never throttle updates.
 * Application-visible explicit bindings remain immutable snapshots. Texture
 * import/hazard checks and mutable input membership checks remain in this first
 * compatibility integration. Writable blocks/images, hybrid topology and draws
 * without a Geometry source use the original path. Scoped indexed-indirect
 * draws also reuse prepared pipeline/binding/vertex-input records, independently
 * per target and shader. Their command offsets, counts and buffer contents remain
 * dynamic; GPU-write barriers and range validation still apply. Shader callbacks
 * still execute for these draws. TestRGIMaterialCompute covers changing commands,
 * count buffers and GPU-written vertex aliases. Draw order is unchanged.
 * Cached submissions reuse native input compatibility instead of re-entering
 * each public binding API. Resource destruction, pass compatibility and draw
 * ranges are still checked on every submission, including command-buffer changes.
 * Limits are8192 records,32MiB estimated CPU record storage, and32MiB of actual
 * native parameter pages referenced by cached bindings (shared pages counted once).
 * Native page trimming runs at frame end; in-flight retirement can temporarily
 * retain additional pages. Existing empty-page and transient resource pools have
 * their own budgets. Source collection, eviction, shader/target deletion and
 * device shutdown retire records; GPU storage waits for its submitted prefix.
 * Read the option before creating a device; remove it and create a new device to
 * restore the ordinary path. All source preparation remains on the owner thread.
 * -Djme.vulkan.preparedDrawDiagnostics=true enables draw, worker and texture
 * table counters before first use and prints hit/miss counts at shutdown,
 * counting complete binding reuse; dynamic parameter updates count as misses even
 * when their pipeline and vertex-input records are reused. Omit it in a fresh JVM
 * for performance runs. See TestRGIPreparedDraws for a runnable parity check.
 *
 * Optional -Djme.vulkan.retainedGeometry=true (default false) also attempts reuse
 * before Material preparation and implies preparedDraws. Standard direct
 * Geometry (including the built-in Picture)/Material/DefaultTechniqueDefLogic
 * draws can retain their shader,
 * pipeline, material bindings and input. View/object automatic uniforms update
 * separately in draw-owned Uniform objects, without modifying a shared Shader.
 * Unchanged owned values reuse their revisions; changed values update packed
 * bytes and use the existing GPU-completion-safe parameter versions. This does
 * not skip camera/transform updates or allow writes into an in-flight allocation.
 * Complete material values, technique/render-state configuration, mutable legacy
 * parameters, overrides, inputs and replacement resources validate the record.
 * Repeating an equal material or additional render-state setter preserves reuse;
 * real configuration changes, including inherited-state override flags, invalidate it.
 * Unrelated texture uploads only trigger validation of this draw's image handles.
 * GPU writes still require ordinary sampling transitions before the consuming
 * draw, without discarding its stable bindings or prematurely clearing its target.
 * A cache hit never removes those hazards. TestRGIRetainedPasses checks render-target
 * updates, replacement and resize against OpenGL and a CPU pixel oracle.
 * Built-in Lighting/PBR and generated shader nodes can reuse complete ordered
 * draw sequences after ordinary shader selection. Changed light inputs rebuild
 * the sequence; automatic/view values and shadow/GI bindings continue to update.
 * Custom Java callbacks require TechniqueDrawCache to declare external inputs;
 * custom shader asset names are not restricted. TestRGIRetainedLighting and
 * TestRGIRetainedCustom demonstrate edits, changing lights and callback policies.
 * Transparent fog, storage writes and raw Buffer material parameters use ordinary
 * preparation. A record reserves estimated
 * snapshot bytes at creation; a later snapshot
 * exceeding that reservation falls back until another record is prepared.
 * This is retained CPU preparation, not cross-frame native command-buffer replay.
 * All preparation/mutation stays on the owner thread; recording workers and
 * RGIThread are independent options. Remove the option before creating the next
 * device to restore the previous path. TestRGIRetainedGeometry demonstrates usage
 * and 48-frame OpenGL/Vulkan mutation comparisons without changing shaders.
 *
 * scalar/vector/matrix uniforms and their constant arrays are placed in a
 * generated std140 block; omitted numeric values start at zero in each binding.
 * Unqualified sampler bindings and stage locations are assigned consistently
 * across stages after preprocessing. Unsupported declaration syntax is rejected.
 * This changes generated declarations, not authored shader files. Common GLSL
 * is compiled at program creation; no compiler work occurs at draw submission.
 * Tessellated materials require a control/evaluation shader pair, patch topology
 * and a positive input patch size within the device limit. To retain OpenGL
 * domain winding, this path requires Vulkan 1.1 or VK_KHR_maintenance2 in
 * addition to the tessellationShader feature. Check {@code Caps.TesselationShader}
 * before selecting a patch mesh. See TestTessellationShader for usage.
 * RGICreateRenderer exposes an initial ordinary Material/Geometry adapter for
 * offscreen draws, selected/multiple framebuffer outputs and main-target override.
 * {@link VulkanWindowContext} and {@link VulkanCanvasContext} provide native
 * SDR presentation. Legacy format and FrameGraph coverage remains partial.
 * No Vulkan or shaderc code is loaded by ordinary OpenGL scenes.
 * A platform Vulkan loader and a graphics device are required. macOS additionally
 * needs a Vulkan portability implementation; that platform is not validated here.
 *
 * <p>Three reusable submission slots allow queue submission without a queue-idle
 * wait. Recording waits only when reusing an unfinished slot. Dependencies must
 * remain valid until recorded. Destruction invalidates handles immediately and
 * retires native storage after its recorded/submitted prefix completes.
 * Legacy BufferReadback snapshots instead record a private GPU copy and poll
 * submitted-prefix completion without flushing or waiting. Normal frame submission
 * makes progress; later source updates and deletion preserve the snapshot. Follow
 * BufferReadback request/poll/close usage on the requesting thread; abandoned
 * requests retire after their recorded use and become invalid at device cleanup.
 * Synchronous readback still drains outstanding submissions. Buffer updates
 * record ordered transfers; small aligned updates copy their source into command
 * storage, while other ranges use retained staging. GPU-written bytes outside
 * the updated range are preserved. Vertex, index and storage buffers prefer
 * coherent mapped device memory. Outside a render pass they can fall back to
 * device-local storage with a transfer before using mapped system memory.
 * Initial bulk transfers retire with their command prefix and do not occupy
 * the cache used for recurring updates. No application changes are required.
 * Texture uploads retain staging storage until GPU completion without waiting
 * during creation. Completed staging buffers are persistently mapped and reused
 * within a separate 512-allocation / 16 MiB native-memory cache. Compatible 2D/3D
 * image updates reuse storage with transfer barriers between earlier and later
 * draws; format/extent/mip changes replace storage. Compute dispatch publishes
 * SSBO writes for subsequent shader storage accesses, matching OpenGL; other
 * consumer domains require an explicit resource barrier. Host-only shader,
 * pipeline, vertex-input and binding creation can preserve the active render
 * pass. Uploads, image transitions and compute operations still end it first.
 * All native operations
 * remain on the creating thread; no RGIThread is required. Optional completion
 * and GPU timing queries use queue-prefix completion. A reused timestamp task
 * cannot expose its previous generation before the queued reset executes.
 * Timing uses the selected queue's valid bit width and timestamp period;
 * check Caps.GpuTimerQuery, and follow TestRGIMaterialCompute for polling and
 * cleanup. There are at most 4096 live timestamp pairs, including pending deletion.
 * GPU intervals exclude presentation but can include idle gaps while awaiting
 * later submissions; they do not isolate shader execution cost. Optional completion
 * tokens are bounded to 256 live tokens and must be retired. A native submission
 * error poisons this device generation; close and recreate it rather than reuse
 * uncertain resources. No automatic fallback or device recovery is attempted.</p>
 * <p>PSO collection and loading are opt-in per device. For setup, capture
 * and restoration see {@link RGIPSOManager} and TestRGIPSO. The optional
 * jme.rgi.pso.preload property accepts comma-separated startup list ids.
 * jme.rgi.pso.cache selects a machine-local driver cache directory (default
 * ~/.jme3/vulkan-pso, empty for memory only). Set jme.rgi.pso.idleEntries
 * to keep unused preload entries after list release (default zero).
 * Missing lists and incompatible cache data fall back to runtime creation.</p>
 *
 * <pre>{@code
 * // 第一步：在独立渲染线程创建驱动；当前 OpenGL 上下文不受影响。
 * VulkanDrv driver = new VulkanDrv();
 * try {
 *     // 第二步：通过 RGICommands 创建/提交资源；完整示例见 TestRGIResources。
 *     // 多纹理和块绑定见 TestRGIDescriptorBindings，范围对齐见 TestRGIBufferBindings。
 *     // 混合/深度/模板见 TestRGIRenderStates；实例与顶点格式见 TestRGIVertexStreams。
 *     RGIRenderTarget target = driver.RGICreateRenderTargetResource(
 *             new RGIRenderTarget.Descriptor(128, 128));
 *     driver.RGIBeginResourcePass(target, 0, 0, 0, 1);
 *     driver.RGIEndResourcePass();
 *     // 第三步：提交不等待 GPU；生产线程可读取 token，但只能由设备线程查询/退休。
 *     RGIGpuCompletion completion = driver.RGISubmitGpuCompletion();
 *     // 此处可准备后续工作；需要同步读回或覆盖资源时才等待。
 *     driver.RGIWaitResourceCommands();
 *     driver.RGIRetireGpuCompletion(completion);
 *     driver.RGIDestroyResource(target);
 * } finally {
 *     // 第四步：同一线程等待使用完成并释放设备；重复关闭是安全的。
 *     driver.RGICloseResourceCommands();
 * }
 * }</pre>
 */
public final class VulkanDrv implements RGIInterface, RGICommandContext {
    // A class constant lets the JIT discard even the counter branches in production.
    static final boolean DRAW_DIAGNOSTICS = Boolean.getBoolean("jme.vulkan.preparedDrawDiagnostics");
    private final Thread thread = Thread.currentThread();
    // The device is thread-confined; worker command pools use their own stacks.
    private final MemoryStack deviceStack = MemoryStack.stackGet();
    private final VulkanResourceRegistry<Handle> resources = new VulkanResourceRegistry<>();
    private final Object resourceOwner = new Object();
    private long[] boundVertexBuffers = new long[16];
    private VertexInput boundVertexInput;
    private Buffer defaultVertex;
    private Pipeline boundVertexPipeline;
    private long[] boundVertexOffsets = new long[16];
    private long boundGraphicsPipeline;
    private long boundIndexBuffer;
    private long boundIndexOffset;
    private RGIIndexType boundIndexType;
    private long boundGraphicsDescriptor;
    private int boundGraphicsOffset = -1;
    private long boundGraphicsLayout;
    private int boundViewportX;
    private int boundViewportY;
    private int boundViewportWidth;
    private int boundViewportHeight;
    private float boundViewportNear;
    private float boundViewportFar;
    private static final Object IMPORTED_DESCRIPTOR_KEY = new Object();
    private VkInstance instance;
    private VkPhysicalDevice physical;
    private VkDevice device;
    private VulkanPSOBackend psoService;
    private final VulkanPSOBackend collector;
    private long pipelineCache;
    private VkQueue queue;
    private VulkanComputeQueue computeQueue;
    private final VulkanSurfaceProvider surfaceProvider;
    private final int requestedApiVersion;
    private long presentationSurface;
    private boolean swapchainColorSpace;
    private int presentationFamily;
    private VkCommandBuffer commands;
    private final CommandSlot[] commandSlots = new CommandSlot[3];
    private VulkanCommandQueue commandQueue;
    private final int recordingThreads = Integer.getInteger("jme.vulkan.recordingThreads", 2);
    private final int recordingBatchDraws = Integer.getInteger("jme.vulkan.recordingBatchDraws", 512);
    private final boolean parallelPasses = Boolean.parseBoolean(
            System.getProperty("jme.vulkan.parallelPasses", "true"));
    private final int recordingBatchPasses = Integer.getInteger("jme.vulkan.recordingBatchPasses", 10);
    private final boolean submitOnWorker = Boolean.getBoolean("jme.vulkan.submitOnWorker");
    // Recorded native buffers become invalid when referenced native objects are
    // freed or descriptor sets are overwritten, even if a handle value is reused.
    private long nativeCommandGeneration;
    private VulkanParallelRecorder parallelRecorder;
    private VulkanTextureTable textureTable;
    private boolean parallelPass;
    private boolean primaryParallelPass;
    private int passDrawCalls;
    private int bufferContentBytes;
    private static final int BUFFER_CONTENT_BUDGET = 8 * 1024 * 1024;
    private static final int BUFFER_CONTENT_LIMIT = 256 * 1024;
    private int recordingSlot;
    private long recordingEpoch;
    private final Map<VulkanAttachmentLayout, Long> renderPasses = new HashMap<>();
    private final Map<VulkanAttachmentLayout, Long> preservedRenderPasses = new HashMap<>();
    private final Map<VulkanAttachmentLayout, Long> depthResolvePasses = new HashMap<>();
    private final List<Long> pendingResolveFramebuffers = new ArrayList<>();
    private static final String MAINTENANCE_2 = "VK_KHR_maintenance2";
    private static final String[] DEPTH_RESOLVE_EXTENSIONS = {"VK_KHR_multiview", MAINTENANCE_2,
        "VK_KHR_create_renderpass2", "VK_KHR_depth_stencil_resolve"};
    private long setLayout;
    private long pipelineLayout;
    private final ShaderProgram singleTextureLayout = new ShaderProgram();
    private final List<DescriptorPage> descriptorPages = new ArrayList<>();
    private final VulkanDescriptorCache<VulkanDescriptorKey, ShaderBindings> descriptorCache =
            new VulkanDescriptorCache<>(2048, this::retireDescriptor);
    private int cachedDescriptorSets;
    private boolean recycleDescriptorSets = true;
    private VulkanParameterArena<Buffer> parameterArena;
    private final VulkanParameterPool<Buffer> uploadPool = new VulkanParameterPool<>(16L * 1024 * 1024, 512);
    private ByteBuffer parameterScratch;
    private long uniformAlignment;
    private long storageAlignment;
    private long maxUniformRange;
    private long maxStorageRange;
    private final long[] perStageDescriptors = new long[4];
    private final long[] perSetDescriptors = new long[5];
    private long perStageResources;
    private long maxVertexAttributes;
    private long maxVertexBindings;
    private long maxVertexStride;
    private long maxVertexOffset;
    private int maxColorAttachments;
    private final long[] maxComputeGroups = new long[3];
    private boolean indirectFirstInstance;
    private boolean multiDrawIndirect;
    private boolean indirectCount;
    private boolean shaderDrawParameters;
    private boolean nativeClipDepth;
    private boolean depthResolve;
    private boolean vertexStorageWrites;
    private boolean fragmentStorageWrites;
    private boolean extendedStorageFormats;
    private boolean blockCompression;
    private float maxSamplerAnisotropy = 1;
    private boolean wireframe;
    private boolean bresenhamLines;
    private boolean largePoints;
    private boolean geometryShaders;
    private boolean tessellationShaders;
    private int maxPatchVertices;
    private int shaderPipelineStages;
    private float maxLineWidth = 1;
    private int timestampValidBits;
    private float timestampPeriod;
    private VulkanTimingQueries timingQueries;
    private final Set<Sampled> storageImages = new HashSet<>();
    private final java.util.EnumMap<com.jme3.renderer.Limits, Integer> legacyLimits =
            new java.util.EnumMap<>(com.jme3.renderer.Limits.class);
    private long maxDrawIndirectCount;
    private boolean closed;
    private Target target;
    private Pipeline pipeline;
    private Buffer vertex;
    private Buffer index;
    private long indexOffset;
    private RGIIndexType indexType;
    private boolean textureBound;
    private int clipX;
    private int clipY;
    private int clipWidth;
    private int clipHeight;
    private String deviceName;
    private Pipeline pendingPipeline;
    private ShaderBindings pendingBindings;
    private VertexInput pendingInput;
    private VulkanLegacyAdapter legacyAdapter;

    /**
     * Creates the optional ordinary Material/Geometry adapter on this device's
     * thread. Its current offscreen capability set is intentionally limited;
     * unsupported framebuffer/texture/mesh descriptions fail explicitly. This
     * does not create a window or change the application's OpenGL renderer.
     * Repeated calls return the same facade. Closing the facade closes this driver.
     * Configure image linearization before material import; the standalone default
     * is false. It also selects the existing SRGB shader definition. Shader/source
     * deletion retires device imports without changing another backend's IDs.
     * Texture import supports 8-bit RGB/BGR and RGBA channel layouts for 2D,
     * cube and 2D-array textures, supplied mip chains and native mip generation.
     * BC1..7 storage requires the native BC feature and supplied compressed mips;
     * Region updates accept complete block-aligned BC tiles. Runtime BC mip
     * encoding is not implemented.
     * Repeated CPU buffer uploads may be omitted when their bytes are unchanged.
     * A device-local CPU mirror is limited to 256 KiB per imported buffer and
     * 8 MiB total; other buffers use the ordinary upload path. Possible shader
     * writes invalidate the mirror, and partial uploads establish validity only
     * for the written range. Callers must still report CPU updates normally.
     * Automatic sRGB mip generation has a known byte-parity difference from GL;
     * supplied identical mip data matches. Matrix instance attributes, float/volume
     * textures, mixed single-sample color attachments and depth sampling are supported.
     * Use FrameBuffer.setMultiTarget(true) for multiple outputs. Framebuffers borrow
     * canonical texture images; deleting a framebuffer preserves caller-owned textures.
     * FrameBuffer targets may select a 2D mip, cube face or array layer.
     * When a multi-target framebuffer uses a legacy Material with a single
     * implicit gl_FragColor, its color is broadcast to all targets, as in
     * TestRenderToCubemap. Explicit shader locations keep their own routing. Set the
     * mip-generation hint to false for manually rendered chains. Matching-format
     * readback honors the current viewport and leaves the destination cursor intact.
     * Generic Depth maps to Depth24, matching the desktop OpenGL default.
     * Clear newly allocated images before sampling. Rendered mip chains regenerate
     * on mip sampling. Depth comparison samplers use Texture.ShadowCompareMode and
     * existing PostShadow materials. Multisampling, full FrameGraph and performance parity
     * remain incomplete. See TestRGIMaterialPrograms, TestRGILightingMaterials,
     * TestRGIAttachmentViews and TestRGICompressedTextures for complete usage.
     * <pre>{@code
     * // 第一步：在渲染线程创建 Vulkan 设备与普通 Renderer 外观。
     * VulkanDrv device = new VulkanDrv();
     * Renderer renderer = device.RGICreateRenderer();
     * // 与应用颜色配置一致；独立外观默认不线性化 sRGB 图像。
     * renderer.setLinearizeSrgbImages(true);
     * try {
     *     // 第二步：使用独立 RenderManager、Camera 和离屏 FrameBuffer。
     *     RenderManager manager = new RenderManager(renderer);
     *     Camera camera = new Camera(256, 256);
     *     camera.setLocation(new Vector3f(0, 0, 3));
     *     camera.lookAt(Vector3f.ZERO, Vector3f.UNIT_Y);
     *     camera.setFrustumPerspective(45, 1, 0.1f, 100);
     *     FrameBuffer frameBuffer = new FrameBuffer(256, 256, 1);
     *     frameBuffer.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.RGBA8));
     *     frameBuffer.setDepthTarget(FrameBuffer.FrameBufferTarget.newTarget(Image.Format.Depth32F));
     *     renderer.setFrameBuffer(frameBuffer);
     *     manager.setCamera(camera, false);
     *     renderer.setBackgroundColor(ColorRGBA.Black);
     *     renderer.clearBuffers(true, true, false);
     *     // 第三步：照常创建 Material/Geometry，无需改写 shader。
     *     Geometry geometry = new Geometry("Quad", new Quad(1, 1));
     *     Material material = new Material(assetManager, "Common/MatDefs/Misc/Unshaded.j3md");
     *     material.setColor("Color", ColorRGBA.Red);
     *     geometry.setMaterial(material);
     *     geometry.updateGeometricState();
     *     manager.renderGeometry(geometry);
     *     ByteBuffer pixels = BufferUtils.createByteBuffer(256 * 256 * 4);
     *     renderer.readFrameBufferWithFormat(frameBuffer, pixels, Image.Format.RGBA8);
     *     renderer.postFrame();
     *     // postFrame 提交并轮询完成状态；临时资源到 GPU 完成后再释放，不强制等帧。
     * } finally {
     *     // 第四步：同一线程清理，同时关闭底层设备，不再使用原句柄。
     *     renderer.cleanup();
     * }
     * }</pre>
     * <pre>{@code
     * // 多目标用法：先建立与 shader 输出 location 对应的附件，再打开 MRT。
     * FrameBuffer gbuffer = new FrameBuffer(256, 256, 1);
     * Texture2D first = new Texture2D(256, 256, Image.Format.RGBA16F);
     * Texture2D second = new Texture2D(256, 256, Image.Format.R32F);
     * first.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
     * second.setMinFilter(Texture.MinFilter.NearestNoMipMaps);
     * gbuffer.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(first));
     * gbuffer.addColorTarget(FrameBuffer.FrameBufferTarget.newTarget(second));
     * gbuffer.setMultiTarget(true);
     * renderer.setFrameBuffer(gbuffer);
     * renderer.clearBuffers(true, true, false);
     * manager.renderGeometry(geometryWithTwoOutputs);
     * // 切换到另一目标后，通过普通 Material 采样 first/second；不要读写同一附件。
     * renderer.setFrameBuffer(output);
     * // 结束使用后 deleteFrameBuffer，postFrame 回收已完成 GPU 使用的存储。
     * renderer.deleteFrameBuffer(gbuffer);
     * renderer.postFrame();
     * }</pre>
     * @return the device-owned ordinary renderer facade
     */
    public com.jme3.renderer.Renderer RGICreateRenderer() {
        checkThread();
        if (legacyAdapter == null) {
            legacyAdapter = new VulkanLegacyAdapter(this);
        }
        return legacyAdapter.renderer();
    }

    void setDefaultFrameBuffer(com.jme3.texture.FrameBuffer target) {
        checkThread();
        if (legacyAdapter == null) {
            throw new IllegalStateException("Create the ordinary renderer before its default target");
        }
        legacyAdapter.setDefaultFrameBuffer(target);
    }

    boolean supportsTiming() {
        return timestampValidBits > 0;
    }

    VulkanTimingQueries timingQueries() {
        checkThread();
        if (!supportsTiming()) {
            throw new UnsupportedOperationException("The selected Vulkan queue does not support timestamps");
        }
        if (timingQueries == null) {
            timingQueries = new VulkanTimingQueries(new VulkanTimingQueries.Native() {
                @Override
                public long create() {
                    try (MemoryStack stack = deviceStack.push()) {
                        org.lwjgl.vulkan.VkQueryPoolCreateInfo info = org.lwjgl.vulkan.VkQueryPoolCreateInfo.calloc(stack)
                                .sType(VK_STRUCTURE_TYPE_QUERY_POOL_CREATE_INFO).queryType(VK_QUERY_TYPE_TIMESTAMP).queryCount(2);
                        LongBuffer result = stack.mallocLong(1);
                        check(vkCreateQueryPool(device, info, null, result), "vkCreateQueryPool");
                        return result.get(0);
                    }
                }

                @Override
                public void destroy(long pool) {
                    vkDestroyQueryPool(device, pool, null);
                }

                @Override
                public void begin(long pool) {
                    outsidePass();
                    record();
                    vkCmdResetQueryPool(commands, pool, 0, 2);
                    vkCmdWriteTimestamp(commands, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, pool, 0);
                }

                @Override
                public long end(long pool) {
                    outsidePass();
                    record();
                    vkCmdWriteTimestamp(commands, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, pool, 1);
                    return commandQueue.currentPrefix();
                }

                @Override
                public boolean completed(long prefix) {
                    return commandQueue.isPrefixComplete(prefix);
                }

                @Override
                public long[] read(long pool) {
                    try (MemoryStack stack = deviceStack.push()) {
                        LongBuffer result = stack.callocLong(4);
                        check(vkGetQueryPoolResults(device, pool, 0, 2, result, 16,
                                VK_QUERY_RESULT_64_BIT | VK_QUERY_RESULT_WITH_AVAILABILITY_BIT), "vkGetQueryPoolResults");
                        if (result.get(1) == 0 || result.get(3) == 0) {
                            throw new IllegalStateException("Completed Vulkan timestamp pair is unavailable");
                        }
                        return new long[]{result.get(0), result.get(2)};
                    }
                }

                @Override
                public void waitForCommands() {
                    RGIWaitResourceCommands();
                }

                @Override
                public void retire(Runnable release) {
                    commandQueue.releaseAfterCurrentCommands(release);
                }
            }, timestampValidBits, timestampPeriod);
        }
        return timingQueries;
    }

    private static final class CommandSlot {
        VkCommandBuffer commands;
        final ArrayList<VkCommandBuffer> prefixes = new ArrayList<>();
        final ArrayList<Object> orderedCommands = new ArrayList<>();
        java.util.concurrent.CompletableFuture<Void> submission;
        int usedPrefixes;
        long pool;
        long fence;
    }

    /** Immutable native input compatibility; resource liveness is checked at submission. */
    static final class PreparedSubmission {
        private final Object owner;
        private final Pipeline pipeline;
        private final VertexInput input;
        private final Buffer indices;
        private final Buffer[] streams;
        private final long[] streamOffsets;

        private PreparedSubmission(Object owner, Pipeline pipeline, VertexInput input, Buffer indices) {
            this.owner = owner;
            this.pipeline = pipeline;
            this.input = input;
            this.indices = indices;
            this.streams = input.streams;
            this.streamOffsets = input.offsets;
        }
    }

    private abstract static class Handle extends VulkanResourceRegistry.Entry implements RGIResource {
        Object owner;
        boolean retired;
    }
    private static final class Buffer extends Handle implements RGIBuffer, VulkanParameterPool.Allocation {
        VulkanBufferContents contents;
        boolean staging;
        boolean requiresTransfer;
        long mapped;
        long allocationBytes;
        long buffer;
        long memory;
        int size;
        int nativeUsage;
        RGIBuffer.Descriptor.Usage usage;

        @Override
        public int capacity() {
            return size;
        }

        @Override
        public long allocationBytes() {
            return allocationBytes;
        }
    }
    private static class ImageResource extends Handle {
        long image;
        long memory;
        long view;
        boolean luminance;
        boolean opaqueAlpha;
        boolean srgbWriteControl;
        int width;
        int height;
        int depthExtent = 1;
        int layout = VK_IMAGE_LAYOUT_UNDEFINED;
        int format = VK_FORMAT_R8G8B8A8_UNORM;
        int aspect = VK_IMAGE_ASPECT_COLOR_BIT;
        int levels = 1;
        int samples = 1;
        int layers = 1;
        int viewType = VK_IMAGE_VIEW_TYPE_2D;
        int usage;
    }
    private static class Sampled extends ImageResource implements RGITexture {
        long sampler;
        ShaderBindings bindings;
        final Map<Long, Long> attachmentViews = new HashMap<>();
        boolean mipmapsDirty;
        Sampled depthSnapshot;
        boolean depthSnapshotValid;
        final Map<Long, Long> storageViews = new HashMap<>();
    }
    private static final class Target extends Handle implements RGIRenderTarget {
        int maximumDrawCalls = -1;
        long framebuffer;
        int width;
        int height;
        Sampled[] colors;
        int[] levels;
        int[] layers;
        boolean generateMipmaps = true;
        VulkanAttachmentLayout attachments;
        boolean ownsImages;
        RGIAccess access = RGIAccess.COLOR_ATTACHMENT;
        Sampled depth;
        Image.Format depthFormat;
        long renderPass;
    }
    private static final class Pipeline extends Handle implements RGIGraphicsPipeline {
        long pipeline;
        ShaderProgram program;
        boolean depthWrite;
        RGIVertexLayout.Attribute[] layout;
        VulkanVertexLayout vertexLayout;
        Image.Format depthFormat;
        VulkanAttachmentLayout attachments;
        VulkanAttachmentLayout compatibleAttachments;
    }
    private static final class ShaderProgram extends Handle implements RGIShaderProgram {
        long vertex;
        long tessellationControl;
        long tessellationEvaluation;
        long geometry;
        int geometryOutputTopology;
        long fragment;
        String broadcastColor;
        String broadcastSource;
        long[] broadcastModules;
        long compute;
        long computePipeline;
        long setLayout;
        long pipelineLayout;
        List<VulkanShaderReflection.Binding> bindings;
        final Map<String, Integer> bindingNames = new HashMap<>();
        final Map<String, VulkanTextureTable.Input> indexedInputs = new java.util.LinkedHashMap<>();
        long tableSet;
        final int[] descriptorCounts = new int[5];
        final ArrayDeque<ShaderBindings> availableDescriptors = new ArrayDeque<>();
        VulkanParameterLayout parameters;
        Set<String> usedParameters;
        int parameterSlot = -1;
        Map<String, Integer> vertexLocations;
        Map<Integer, Integer> vertexDefaults;
        Buffer importedParameterBuffer;
        VulkanDescriptorKey importedKey;
        Object importedBindingOwner;
        long importedBindingRevision;
        VulkanDescriptorKey retainedDescriptorKey;
        VulkanDescriptorCache.Entry<ShaderBindings> retainedDescriptor;
        Handle[] importedDependencies;
        RGIShaderBindings.BufferBinding[] importedBlocks;
        RGIShaderBindings.SampledTextureBinding[] importedSamples;
    }
    private static final class ShaderBindings extends Handle implements RGIShaderBindings {
        private static final Buffer[] NO_WRITES = new Buffer[0];
        Buffer[] writableBuffers = NO_WRITES;
        private static final RGIShaderBindings.StorageImageBinding[] NO_IMAGES = new RGIShaderBindings.StorageImageBinding[0];
        ShaderProgram program;
        long descriptor;
        DescriptorPage page;
        Handle[] dependencies;
        VulkanParameterArena.Slice<Buffer> parameters;
        boolean reusableParameters;
        long lastParameterUse;
        VulkanDescriptorCache.Entry<ShaderBindings> sharedDescriptor;
        RGIShaderBindings.StorageImageBinding[] images = NO_IMAGES;
    }
    private static final class Sampler extends Handle implements RGISampler {
        long sampler;
        boolean comparison;
        boolean filtered;
    }
    private static final class DescriptorPage {
        long pool;
        int sets = 64;
        final int[] available = new int[5];
        boolean fragmented;
    }
    private static final class VertexInput extends Handle implements RGIVertexInput {
        RGIVertexInput.Descriptor descriptor;
        RGIVertexInput.Attribute[] attributes;
        Pipeline preparedPipeline;
        Buffer[] streams;
        long[] offsets;
    }

    @Override
    public RGICommandContext RGIGetCommandContext() {
        checkThread();
        return this;
    }

    @Override
    public RGIShaderProgram RGICreateShaderProgram(RGIShaderProgram.Descriptor descriptor) {
        return createShaderProgram(descriptor, false);
    }

    /** Legacy material uniforms, like GL active uniforms, need no unused samplers. */
    RGIShaderProgram createImportedShaderProgram(RGIShaderProgram.Descriptor descriptor) {
        return createShaderProgram(descriptor, true);
    }

    RGIShaderProgram createIndexedShaderProgram(RGIShaderProgram.Descriptor descriptor) {
        return createShaderProgram(descriptor, true, textureTable.capacity());
    }

    private static final int[] SHADER_STAGE_FLAGS = {
        VK_SHADER_STAGE_VERTEX_BIT, VK_SHADER_STAGE_TESSELLATION_CONTROL_BIT,
        VK_SHADER_STAGE_TESSELLATION_EVALUATION_BIT, VK_SHADER_STAGE_GEOMETRY_BIT,
        VK_SHADER_STAGE_FRAGMENT_BIT, VK_SHADER_STAGE_COMPUTE_BIT
    };

    private static int shaderStage(ShaderType type) {
        switch (type) {
            case Vertex:
                return VK_SHADER_STAGE_VERTEX_BIT;
            case TessellationControl:
                return VK_SHADER_STAGE_TESSELLATION_CONTROL_BIT;
            case TessellationEvaluation:
                return VK_SHADER_STAGE_TESSELLATION_EVALUATION_BIT;
            case Geometry:
                return VK_SHADER_STAGE_GEOMETRY_BIT;
            case Fragment:
                return VK_SHADER_STAGE_FRAGMENT_BIT;
            case Compute:
                return VK_SHADER_STAGE_COMPUTE_BIT;
            default:
                throw new UnsupportedOperationException("Unsupported Vulkan shader stage " + type);
        }
    }

    private RGIShaderProgram createShaderProgram(RGIShaderProgram.Descriptor descriptor, boolean imported) {
        return createShaderProgram(descriptor, imported, 0);
    }

    private RGIShaderProgram createShaderProgram(RGIShaderProgram.Descriptor descriptor, boolean imported,
            int tableCapacity) {
        checkThread();
        RGIPSODescriptor.Program sourceKey = null;
        if (psoService != null) {
            sourceKey = psoService.describe(descriptor, imported, tableCapacity);
            RGIShaderProgram prepared = psoService.takeProgram(sourceKey);
            if (prepared != null) {
                return prepared;
            }
        }
        ShaderProgram program = new ShaderProgram();
        VulkanGlslAdapter.Program adapted = VulkanGlslAdapter.prepare(descriptor, nativeClipDepth, tableCapacity);
        if (adapted.usesDrawParameters && !shaderDrawParameters) {
            throw new UnsupportedOperationException("GL instance IDs require VK_KHR_shader_draw_parameters");
        }
        program.parameters = adapted.parameters;
        program.usedParameters = new HashSet<>();
        program.vertexLocations = Collections.unmodifiableMap(adapted.vertexLocations);
        program.vertexDefaults = imported ? adapted.vertexDefaults : Collections.emptyMap();
        List<VulkanShaderReflection.Binding> declarations = new ArrayList<>();
        try (MemoryStack stack = deviceStack.push()) {
            for (RGIShaderProgram.Stage stage : descriptor.RGIStages()) {
                // prepare() already checked stage uniqueness and the GLSL stage set.
                int flag = shaderStage(stage.type);
                if (stage.type == ShaderType.Geometry && !geometryShaders) {
                    throw new UnsupportedOperationException("Device does not support geometry shaders");
                }
                if ((stage.type == ShaderType.TessellationControl || stage.type == ShaderType.TessellationEvaluation)
                        && !tessellationShaders) {
                    throw new UnsupportedOperationException("Tessellation requires tessellationShader and Vulkan 1.1 or VK_KHR_maintenance2");
                }
                String source = adapted.sources.get(stage.type);
                try (VulkanShaderCompiler.Compilation compiled = VulkanShaderCompiler.compile(source, stage.type)) {
                    program.usedParameters.addAll(VulkanShaderReflection.usedParameters(compiled.code(), adapted.parameters));
                    declarations.addAll(VulkanShaderReflection.read(compiled.code(), flag, !adapted.indexedSamplers.isEmpty()));
                    long module = shader(compiled.code(), stack);
                    if (stage.type == ShaderType.Compute) {
                        program.compute = module;
                    } else if (stage.type == ShaderType.Vertex) {
                        program.vertex = module;
                    } else if (stage.type == ShaderType.TessellationControl) {
                        program.tessellationControl = module;
                    } else if (stage.type == ShaderType.TessellationEvaluation) {
                        program.tessellationEvaluation = module;
                    } else if (stage.type == ShaderType.Geometry) {
                        program.geometry = module;
                        program.geometryOutputTopology = VulkanShaderReflection.geometryOutputTopology(compiled.code());
                    } else {
                        program.fragment = module;
                        if (imported && adapted.broadcastColor != null) {
                            program.broadcastColor = adapted.broadcastColor;
                            program.broadcastSource = source;
                        }
                    }
                }
            }
            if (program.compute == 0 && (program.vertex == 0 || program.fragment == 0)) {
                throw new IllegalArgumentException("A compute stage or vertex/fragment pair is required");
            }
            if ((program.tessellationControl == 0) != (program.tessellationEvaluation == 0)) {
                throw new IllegalArgumentException("Tessellation control and evaluation shaders must be supplied together");
            }
            for (Map.Entry<String, String> entry : adapted.indexedSamplers.entrySet()) {
                if (program.usedParameters.remove(entry.getValue())) {
                    program.indexedInputs.put(entry.getKey(), new VulkanTextureTable.Input(
                            adapted.indexedTypes.get(entry.getKey()), program.parameters.members.get(entry.getValue()).offset));
                }
            }
            program.bindings = VulkanShaderReflection.merge(declarations);
            if (imported) {
                // Vulkan requires layout entries only for statically used resources.
                // Keep explicit API validation unchanged and never modify SPIR-V.
                program.bindings.removeIf(binding -> binding.descriptorType == VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER
                        && !binding.staticallyUsed);
            }
            createProgramLayout(program, stack);
            if (program.compute != 0) {
                VkComputePipelineCreateInfo.Buffer pipeline = VkComputePipelineCreateInfo.calloc(1, stack);
                pipeline.get(0).sType(VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO).layout(program.pipelineLayout);
                pipeline.get(0).stage().sType(VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO)
                        .stage(VK_SHADER_STAGE_COMPUTE_BIT).module(program.compute).pName(stack.UTF8("main"));
                LongBuffer result = stack.mallocLong(1);
                check(vkCreateComputePipelines(device, pipelineCache, pipeline, null, result), "vkCreateComputePipelines");
                program.computePipeline = result.get(0);
            }
            track(program);
            if (psoService != null) {
                psoService.createdProgram(sourceKey, program);
            }
            return program;
        } catch (RuntimeException | Error failure) {
            freeProgram(program);
            throw failure;
        }
    }

    private void freeProgram(ShaderProgram program) {
        nativeCommandGeneration++;
        descriptorCache.removeIf(key -> key.program == program);
        if (program.retainedDescriptor != null) {
            descriptorCache.release(program.retainedDescriptor);
            program.retainedDescriptor = null;
            program.retainedDescriptorKey = null;
        }
        while (!program.availableDescriptors.isEmpty()) {
            freeDescriptor(program.availableDescriptors.removeLast());
            cachedDescriptorSets--;
        }
        if (program.computePipeline != 0) {
            vkDestroyPipeline(device, program.computePipeline, null);
        }
        if (program.compute != 0) {
            vkDestroyShaderModule(device, program.compute, null);
        }
        if (program.pipelineLayout != 0) {
            vkDestroyPipelineLayout(device, program.pipelineLayout, null);
        }
        if (program.setLayout != 0) {
            vkDestroyDescriptorSetLayout(device, program.setLayout, null);
        }
        if (program.vertex != 0) {
            vkDestroyShaderModule(device, program.vertex, null);
        }
        if (program.tessellationControl != 0) {
            vkDestroyShaderModule(device, program.tessellationControl, null);
        }
        if (program.tessellationEvaluation != 0) {
            vkDestroyShaderModule(device, program.tessellationEvaluation, null);
        }
        if (program.geometry != 0) {
            vkDestroyShaderModule(device, program.geometry, null);
        }
        if (program.fragment != 0) {
            vkDestroyShaderModule(device, program.fragment, null);
        }
        if (program.broadcastModules != null) {
            for (long module : program.broadcastModules) {
                if (module != 0) {
                    vkDestroyShaderModule(device, module, null);
                }
            }
        }
    }

    private static int descriptorIndex(int type) {
        switch (type) {
            case VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER:
                return 0;
            case VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER:
                return 1;
            case VK_DESCRIPTOR_TYPE_STORAGE_BUFFER:
                return 2;
            case VK_DESCRIPTOR_TYPE_STORAGE_IMAGE:
                return 3;
            default:
                throw new UnsupportedOperationException("Unsupported Vulkan descriptor type " + type);
        }
    }

    private void createProgramLayout(ShaderProgram program, MemoryStack stack) {
        VkDescriptorSetLayoutBinding.Buffer bindings = VkDescriptorSetLayoutBinding.calloc(program.bindings.size(), stack);
        int[][] counts = new int[SHADER_STAGE_FLAGS.length][4];
        int vertexStages = VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_GEOMETRY_BIT
                | VK_SHADER_STAGE_TESSELLATION_CONTROL_BIT | VK_SHADER_STAGE_TESSELLATION_EVALUATION_BIT;
        for (int i = 0; i < program.bindings.size(); i++) {
            VulkanShaderReflection.Binding declaration = program.bindings.get(i);
            if (declaration.storageWrite && ((declaration.stages & vertexStages) != 0 && !vertexStorageWrites
                    || (declaration.stages & VK_SHADER_STAGE_FRAGMENT_BIT) != 0 && !fragmentStorageWrites)) {
                throw new UnsupportedOperationException("Device does not support writable storage buffers in this graphics stage");
            }
            int kind = descriptorIndex(declaration.descriptorType);
            for (int stage = 0; stage < counts.length; stage++) {
                if ((declaration.stages & SHADER_STAGE_FLAGS[stage]) != 0) {
                    counts[stage][kind]++;
                }
            }
            for (String name : declaration.names) {
                program.bindingNames.put(name, i);
                if (VulkanParameterLayout.BLOCK_NAME.equals(name)) {
                    program.parameterSlot = i;
                }
            }
            int nativeType = i == program.parameterSlot ? VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER_DYNAMIC : declaration.descriptorType;
            program.descriptorCounts[i == program.parameterSlot ? 4 : kind]++;
            bindings.get(i).binding(declaration.binding).descriptorType(nativeType)
                    .descriptorCount(1).stageFlags(declaration.stages);
        }
        if (program.descriptorCounts[4] > perSetDescriptors[4]) {
            throw new UnsupportedOperationException("Generated parameters exceed the dynamic uniform buffer limit");
        }
        for (int stage = 0; stage < counts.length; stage++) {
            int total = 0;
            for (int kind = 0; kind < 4; kind++) {
                total += counts[stage][kind];
                if (counts[stage][kind] > perStageDescriptors[kind]
                        || program.descriptorCounts[kind] > perSetDescriptors[kind]) {
                    throw new UnsupportedOperationException("Shader descriptors exceed Vulkan device limits");
                }
            }
            if (total > perStageResources) {
                throw new UnsupportedOperationException("Shader resources exceed Vulkan device limits");
            }
        }
        LongBuffer result = stack.mallocLong(1);
        VkDescriptorSetLayoutCreateInfo info = VkDescriptorSetLayoutCreateInfo.calloc(stack)
                .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO).pBindings(bindings);
        check(vkCreateDescriptorSetLayout(device, info, null, result), "vkCreateDescriptorSetLayout");
        program.setLayout = result.get(0);
        LongBuffer sets;
        if (program.indexedInputs.isEmpty()) {
            sets = stack.longs(program.setLayout);
        } else {
            sets = stack.longs(program.setLayout, textureTable.layout(stack));
            program.tableSet = textureTable.descriptor();
        }
        VkPipelineLayoutCreateInfo layout = VkPipelineLayoutCreateInfo.calloc(stack)
                .sType(VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO).pSetLayouts(sets);
        check(vkCreatePipelineLayout(device, layout, null, result), "vkCreatePipelineLayout");
        program.pipelineLayout = result.get(0);
    }

    private void allocateBindings(ShaderBindings bindings, MemoryStack stack) {
        ShaderBindings recycled = bindings.program.availableDescriptors.pollLast();
        if (recycled != null) {
            bindings.descriptor = recycled.descriptor;
            bindings.page = recycled.page;
            recycled.descriptor = 0;
            cachedDescriptorSets--;
            return;
        }
        int[] needed = bindings.program.descriptorCounts;
        for (DescriptorPage page : descriptorPages) {
            if (!page.fragmented && page.sets > 0 && page.available[0] >= needed[0]
                    && page.available[1] >= needed[1] && page.available[2] >= needed[2]
                    && page.available[3] >= needed[3] && page.available[4] >= needed[4]
                    && allocateFromPage(bindings, page, stack)) {
                return;
            }
        }
        DescriptorPage page = new DescriptorPage();
        VkDescriptorPoolSize.Buffer sizes = VkDescriptorPoolSize.calloc(5, stack);
        int[] types = {VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER,
            VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER_DYNAMIC};
        for (int i = 0; i < types.length; i++) {
            page.available[i] = Math.multiplyExact(Math.max(1, needed[i]), page.sets);
            sizes.get(i).type(types[i]).descriptorCount(page.available[i]);
        }
        VkDescriptorPoolCreateInfo info = VkDescriptorPoolCreateInfo.calloc(stack)
                .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO)
                .flags(VK_DESCRIPTOR_POOL_CREATE_FREE_DESCRIPTOR_SET_BIT).maxSets(page.sets).pPoolSizes(sizes);
        LongBuffer result = stack.mallocLong(1);
        check(vkCreateDescriptorPool(device, info, null, result), "vkCreateDescriptorPool");
        page.pool = result.get(0);
        descriptorPages.add(page);
        if (!allocateFromPage(bindings, page, stack)) {
            throw new IllegalStateException("A fresh Vulkan descriptor pool cannot satisfy its declared capacity");
        }
    }

    private boolean allocateFromPage(ShaderBindings bindings, DescriptorPage page, MemoryStack stack) {
        VkDescriptorSetAllocateInfo info = VkDescriptorSetAllocateInfo.calloc(stack)
                .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO).descriptorPool(page.pool)
                .pSetLayouts(stack.longs(bindings.program.setLayout));
        LongBuffer result = stack.mallocLong(1);
        int status = vkAllocateDescriptorSets(device, info, result);
        if (status == VK_ERROR_FRAGMENTED_POOL) {
            page.fragmented = true;
            return false;
        }
        check(status, "vkAllocateDescriptorSets");
        bindings.descriptor = result.get(0);
        bindings.page = page;
        page.sets--;
        for (int i = 0; i < page.available.length; i++) {
            page.available[i] -= bindings.program.descriptorCounts[i];
        }
        return true;
    }

    private void freeBindings(ShaderBindings bindings) {
        // Only called after GPU completion (or before an unsuccessful creation
        // escaped). A reused set receives a complete write before the next bind.
        if (bindings.sharedDescriptor != null) {
            descriptorCache.release(bindings.sharedDescriptor);
            bindings.sharedDescriptor = null;
            bindings.descriptor = 0;
        } else if (bindings.descriptor != 0) {
            retireDescriptor(bindings);
        }
        if (bindings.parameters != null) {
            parameterArena.release(bindings.parameters);
            bindings.parameters = null;
        }
        bindings.dependencies = null;
        bindings.images = null;
    }

    private void freeDescriptor(ShaderBindings bindings) {
        nativeCommandGeneration++;
        check(vkFreeDescriptorSets(device, bindings.page.pool, bindings.descriptor), "vkFreeDescriptorSets");
        bindings.descriptor = 0;
        bindings.page.sets++;
        for (int i = 0; i < bindings.page.available.length; i++) {
            bindings.page.available[i] += bindings.program.descriptorCounts[i];
        }
        if (bindings.page.fragmented && bindings.page.sets == 64) {
            check(vkResetDescriptorPool(device, bindings.page.pool, 0), "vkResetDescriptorPool");
            bindings.page.fragmented = false;
        }
    }

    private void retireDescriptor(ShaderBindings bindings) {
        if (recycleDescriptorSets && !bindings.program.retired && cachedDescriptorSets < 8192) {
            bindings.program.availableDescriptors.addLast(bindings);
            cachedDescriptorSets++;
        } else {
            freeDescriptor(bindings);
        }
    }

    @Override
    public RGISampler RGICreateSamplerResource(RGISampler.Descriptor descriptor) {
        // Zero forces magnification even when the footprint requires minification.
        // NEAREST mip selection with maxLod 0.25 preserves GL's base-level filters.
        return createSampler(descriptor, false, 0.25f);
    }

    RGISampler createSampler(RGISampler.Descriptor descriptor, boolean linearMip, float maxLod) {
        return createSampler(descriptor, linearMip, maxLod, RGISampler.Wrap.CLAMP_TO_EDGE);
    }

    RGISampler createSampler(RGISampler.Descriptor descriptor, boolean linearMip, float maxLod, RGISampler.Wrap wrapR) {
        return createSampler(descriptor, linearMip, maxLod, wrapR, com.jme3.texture.Texture.ShadowCompareMode.Off);
    }

    RGISampler createSampler(RGISampler.Descriptor descriptor, boolean linearMip, float maxLod, RGISampler.Wrap wrapR,
            com.jme3.texture.Texture.ShadowCompareMode comparison) {
        return createSampler(descriptor, linearMip, maxLod, wrapR, comparison, 1);
    }

    RGISampler createSampler(RGISampler.Descriptor descriptor, boolean linearMip, float maxLod, RGISampler.Wrap wrapR,
            com.jme3.texture.Texture.ShadowCompareMode comparison, int anisotropy) {
        checkThread();
        if (anisotropy < 1 || anisotropy > maxSamplerAnisotropy) {
            throw new IllegalArgumentException("Sampler anisotropy exceeds the enabled device range");
        }
        Sampler sampler = new Sampler();
        sampler.comparison = comparison != com.jme3.texture.Texture.ShadowCompareMode.Off;
        sampler.filtered = descriptor.minFilter == RGISampler.Filter.LINEAR
                || descriptor.magFilter == RGISampler.Filter.LINEAR || linearMip || anisotropy > 1;
        try (MemoryStack stack = deviceStack.push()) {
            VkSamplerCreateInfo info = VkSamplerCreateInfo.calloc(stack).sType(VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO)
                    .minFilter(descriptor.minFilter == RGISampler.Filter.LINEAR ? VK_FILTER_LINEAR : VK_FILTER_NEAREST)
                    .magFilter(descriptor.magFilter == RGISampler.Filter.LINEAR ? VK_FILTER_LINEAR : VK_FILTER_NEAREST)
                    .mipmapMode(linearMip ? VK_SAMPLER_MIPMAP_MODE_LINEAR : VK_SAMPLER_MIPMAP_MODE_NEAREST).maxLod(maxLod)
                    .addressModeU(addressMode(descriptor.wrapU)).addressModeV(addressMode(descriptor.wrapV))
                    .addressModeW(addressMode(wrapR)).compareEnable(sampler.comparison)
                    .anisotropyEnable(anisotropy > 1).maxAnisotropy(anisotropy)
                    .compareOp(comparison == com.jme3.texture.Texture.ShadowCompareMode.GreaterOrEqual
                            ? VK_COMPARE_OP_GREATER_OR_EQUAL : VK_COMPARE_OP_LESS_OR_EQUAL);
            LongBuffer result = stack.mallocLong(1);
            check(vkCreateSampler(device, info, null, result), "vkCreateSampler");
            sampler.sampler = result.get(0);
            track(sampler);
            return sampler;
        }
    }

    private static int addressMode(RGISampler.Wrap wrap) {
        switch (wrap) {
            case REPEAT:
                return VK_SAMPLER_ADDRESS_MODE_REPEAT;
            case MIRRORED_REPEAT:
                return VK_SAMPLER_ADDRESS_MODE_MIRRORED_REPEAT;
            default:
                return VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
        }
    }

    @Override
    public RGIGraphicsPipeline RGICreateGraphicsPipeline(RGIGraphicsPipeline.Descriptor descriptor) {
        return createGraphicsPipeline(descriptor, false);
    }

    RGIGraphicsPipeline createGraphicsPipeline(RGIGraphicsPipeline.Descriptor descriptor, boolean alphaToCoverage) {
        return createGraphicsPipeline(descriptor, alphaToCoverage, false);
    }

    RGIGraphicsPipeline createGraphicsPipeline(RGIGraphicsPipeline.Descriptor descriptor,
            boolean alphaToCoverage, boolean srgbWrite) {
        checkThread();
        ShaderProgram program = own(descriptor.program, ShaderProgram.class);
        RenderState state = descriptor.RGIRenderState();
        if (program.compute != 0) {
            throw new IllegalArgumentException("Compute programs cannot create graphics pipelines");
        }
        Image.Format[] formats = descriptor.RGIColorFormats();
        int topology = primitiveTopology(descriptor.topology);
        boolean patches = topology == VK_PRIMITIVE_TOPOLOGY_PATCH_LIST;
        if (patches != (program.tessellationControl != 0)) {
            throw new IllegalArgumentException("Patch topology and tessellation shader stages must be used together");
        }
        if (patches && (descriptor.patchVertices < 1 || descriptor.patchVertices > maxPatchVertices)) {
            throw new IllegalArgumentException("Input patch vertex count must be in 1.." + maxPatchVertices);
        }
        if (topology == VK_PRIMITIVE_TOPOLOGY_POINT_LIST && !largePoints) {
            throw new UnsupportedOperationException("Programmable point pipelines require the largePoints feature");
        }
        if (state.isWireframe() && !wireframe) {
            throw new UnsupportedOperationException("Device does not support non-solid polygon modes");
        }
        if (descriptor.vertexLayout == null) {
            throw new IllegalArgumentException("Vulkan pipelines require an explicit vertex layout");
        }
        RGIVertexLayout.Attribute[] layout = descriptor.vertexLayout.RGIAttributes();
        VulkanVertexLayout vertexLayout = new VulkanVertexLayout(layout, program.vertexDefaults);
        validateVertexLayout(vertexLayout);
        RGIPSODescriptor description = null;
        if (psoService != null) {
            description = psoService.describe(descriptor, alphaToCoverage, srgbWrite);
            Pipeline prepared = (Pipeline) psoService.takeGraphics(program, description);
            if (prepared != null) {
                // Native bindings are numbered. The CPU stream arrays must follow
                // this caller's declaration order, not the persisted location order.
                prepared.layout = layout;
                prepared.vertexLayout = vertexLayout;
                return prepared;
            }
        }
        Pipeline result = createPipeline(program.vertex, fragmentModule(program, formats.length), program, descriptor.patchVertices,
                vertexLayout, program.pipelineLayout, state,
                new VulkanAttachmentLayout(formats, descriptor.depthFormat, descriptor.samples, srgbWrite),
                nativeClipDepth, topology, alphaToCoverage);
        result.program = program;
        result.layout = layout;
        result.depthFormat = descriptor.depthFormat;
        if (psoService != null) {
            psoService.createdGraphics(description, result);
        }
        return result;
    }

    /** Attachment count is already part of the pipeline key. Reuse the same
     * fragment module across compatible vertex layouts, states and formats. */
    private long fragmentModule(ShaderProgram program, int colorCount) {
        if (colorCount < 2 || program.broadcastColor == null) {
            return program.fragment;
        }
        if (colorCount > maxColorAttachments) {
            throw new IllegalArgumentException("Color target count exceeds the device limit");
        }
        if (program.broadcastModules == null) {
            program.broadcastModules = new long[maxColorAttachments + 1];
        }
        if (program.broadcastModules[colorCount] == 0) {
            String source = VulkanGlslAdapter.broadcastFragment(program.broadcastSource, program.broadcastColor, colorCount);
            try (VulkanShaderCompiler.Compilation compiled = VulkanShaderCompiler.compile(source, ShaderType.Fragment);
                    MemoryStack stack = deviceStack.push()) {
                program.broadcastModules[colorCount] = shader(compiled.code(), stack);
            }
        }
        return program.broadcastModules[colorCount];
    }

    private static int primitiveTopology(RGIGraphicsPipeline.Topology topology) {
        switch (topology) {
            case POINTS:
                return VK_PRIMITIVE_TOPOLOGY_POINT_LIST;
            case LINES:
                return VK_PRIMITIVE_TOPOLOGY_LINE_LIST;
            case LINE_STRIP:
                return VK_PRIMITIVE_TOPOLOGY_LINE_STRIP;
            case TRIANGLES:
                return VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST;
            case TRIANGLE_STRIP:
                return VK_PRIMITIVE_TOPOLOGY_TRIANGLE_STRIP;
            case TRIANGLE_FAN:
                return VK_PRIMITIVE_TOPOLOGY_TRIANGLE_FAN;
            case PATCHES:
                return VK_PRIMITIVE_TOPOLOGY_PATCH_LIST;
            default:
                throw new UnsupportedOperationException("Vulkan topology is not implemented: " + topology);
        }
    }

    private void validateVertexLayout(VulkanVertexLayout layout) {
        if (layout.nativeAttributes.size() > maxVertexAttributes || layout.streams.size() > maxVertexBindings) {
            throw new IllegalArgumentException("Vertex declaration exceeds device limits");
        }
        try (MemoryStack stack = deviceStack.push()) {
            VkFormatProperties properties = VkFormatProperties.calloc(stack);
            for (int i = 0; i < layout.nativeAttributes.size(); i++) {
                VulkanVertexLayout.NativeAttribute attribute = layout.nativeAttributes.get(i);
                if (attribute.location >= maxVertexAttributes || attribute.binding >= maxVertexBindings
                        || attribute.offset > maxVertexOffset) {
                    throw new IllegalArgumentException("Vertex location, binding or offset exceeds device limits");
                }
                vkGetPhysicalDeviceFormatProperties(physical, attribute.format, properties);
                if ((properties.bufferFeatures() & VK_FORMAT_FEATURE_VERTEX_BUFFER_BIT) == 0) {
                    throw new UnsupportedOperationException("Device does not support vertex format " + attribute.format);
                }
            }
        }
        for (VulkanVertexLayout.Stream stream : layout.streams) {
            if (stream.stride > maxVertexStride) {
                throw new IllegalArgumentException("Vertex stride exceeds device limits");
            }
        }
    }

    @Override
    public RGIShaderBindings RGICreateShaderBindings(RGIShaderBindings.Descriptor descriptor) {
        return createShaderBindings(descriptor.program, descriptor.RGIValues(), descriptor.RGIBufferBindings(),
                descriptor.RGISampledTextures(), descriptor.RGIImages(), null);
    }

    /** Legacy draws already packed numeric values on this thread; copy once into a GPU lease. */
    RGIShaderBindings createShaderBindings(RGIShaderProgram shaderProgram, RGIShaderBindings.Value[] values,
            RGIShaderBindings.BufferBinding[] blocks, RGIShaderBindings.SampledTextureBinding[] samples,
            RGIShaderBindings.StorageImageBinding[] images, ByteBuffer packedParameters) {
        checkThread();
        ShaderBindings bindings = new ShaderBindings();
        bindings.program = own(shaderProgram, ShaderProgram.class);
        return initializeShaderBindings(bindings, values, blocks, samples, images, packedParameters, null);
    }

    /** Adapter-owned binding arrays advance revision whenever a resource or range changes. */
    RGIShaderBindings createImportedShaderBindings(RGIShaderProgram shaderProgram,
            RGIShaderBindings.BufferBinding[] blocks, RGIShaderBindings.SampledTextureBinding[] samples,
            RGIShaderBindings.StorageImageBinding[] images, ByteBuffer parameters, Object bindingOwner, long revision) {
        if (parameters == null || images.length != 0) {
            return createShaderBindings(shaderProgram, NO_IMPORTED_VALUES, blocks, samples, images, parameters);
        }
        checkThread();
        ShaderBindings bindings = new ShaderBindings();
        bindings.program = own(shaderProgram, ShaderProgram.class);
        VulkanDescriptorKey key;
        try {
            allocateParameters(bindings, parameters);
            key = importedDescriptorKey(bindings, blocks, samples, bindingOwner, revision);
            ShaderProgram program = bindings.program;
            bindings.sharedDescriptor = program.retainedDescriptorKey == key && program.retainedDescriptor != null
                    ? descriptorCache.retain(program.retainedDescriptor) : descriptorCache.acquireExisting(key);
            if (bindings.sharedDescriptor != null) {
                retainImportedDescriptor(program, key, bindings.sharedDescriptor);
                bindings.descriptor = bindings.sharedDescriptor.value.descriptor;
                bindings.writableBuffers = bindings.sharedDescriptor.value.writableBuffers;
                track(bindings);
                return bindings;
            }
        } catch (RuntimeException | Error failure) {
            freeBindings(bindings);
            throw failure;
        }
        // Keep native descriptor construction off the common imported-draw path.
        // Cache hits need neither a native stack scope nor descriptor write structs.
        return initializeShaderBindings(bindings, NO_IMPORTED_VALUES, blocks, samples, images, parameters, key);
    }

    private static final RGIShaderBindings.Value[] NO_IMPORTED_VALUES = new RGIShaderBindings.Value[0];

    /** Internal source-owned binding; never published as an application snapshot. */
    RGIShaderBindings createPreparedShaderBindings(RGIShaderProgram shaderProgram,
            RGIShaderBindings.BufferBinding[] blocks, RGIShaderBindings.SampledTextureBinding[] samples,
            RGIShaderBindings.StorageImageBinding[] images, ByteBuffer parameters, Object bindingOwner, long revision) {
        ShaderBindings result = (ShaderBindings) createImportedShaderBindings(shaderProgram,
                blocks, samples, images, parameters, bindingOwner, revision);
        result.reusableParameters = true;
        return result;
    }

    /** Rewrites only storage whose entire recorded GPU prefix has completed. */
    boolean updatePreparedParameters(RGIShaderBindings value, ByteBuffer parameters) {
        ShaderBindings bindings = own(value, ShaderBindings.class);
        if (!bindings.reusableParameters || bindings.parameters == null
                || !commandQueue.wasPrefixCompleted(bindings.lastParameterUse)) {
            return false;
        }
        if (parameters.remaining() != bindings.program.parameters.byteSize()) {
            throw new IllegalArgumentException("Packed parameters do not match the program layout");
        }
        write(bindings.parameters.buffer, bindings.parameters.offset, parameters);
        return true;
    }

    private void markParameterUse(ShaderBindings bindings) {
        // A recorded draw/dispatch may execute after another CPU upload. Drop
        // mirrors now, including aliases, before comparing any subsequent upload.
        for (Buffer buffer : bindings.writableBuffers) {
            if (buffer.contents != null) {
                buffer.contents.invalidate();
            }
        }
        if (bindings.reusableParameters) {
            bindings.lastParameterUse = commandQueue.currentPrefix();
        }
    }

    private RGIShaderBindings initializeShaderBindings(ShaderBindings bindings, RGIShaderBindings.Value[] values,
            RGIShaderBindings.BufferBinding[] blocks, RGIShaderBindings.SampledTextureBinding[] samples,
            RGIShaderBindings.StorageImageBinding[] images, ByteBuffer packedParameters, VulkanDescriptorKey importedKey) {
        ShaderProgram program = bindings.program;
        int count = program.bindings.size();
        ByteBuffer parameters = packedParameters;
        try (MemoryStack stack = deviceStack.push()) {
            boolean[] assigned = new boolean[count];
            List<Handle> dependencies = new ArrayList<>();
            List<Buffer> writableBuffers = new ArrayList<>();
            VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(count, stack);
            for (int i = 0; i < count; i++) {
                VulkanShaderReflection.Binding declaration = program.bindings.get(i);
                writes.get(i).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                        .dstBinding(declaration.binding).descriptorType(i == program.parameterSlot
                                ? VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER_DYNAMIC : declaration.descriptorType).descriptorCount(1);
            }
            if (!program.parameters.members.isEmpty()) {
                if (program.parameters.byteSize() > maxUniformRange) {
                    throw new UnsupportedOperationException("Default uniform block exceeds device range limit");
                }
                int size = program.parameters.byteSize();
                if (parameters == null) {
                    if (parameterScratch == null || parameterScratch.capacity() < size) {
                        ByteBuffer replacement = MemoryUtil.memAlloc(VulkanParameterPool.capacityFor(size));
                        MemoryUtil.memFree(parameterScratch);
                        parameterScratch = replacement;
                    }
                    parameterScratch.clear().limit(size);
                    MemoryUtil.memSet(MemoryUtil.memAddress(parameterScratch), 0, size);
                    parameters = parameterScratch;
                } else if (parameters.remaining() != size) {
                    throw new IllegalArgumentException("Packed parameters do not match the program layout");
                }
            }
            Set<String> numericalNames = new HashSet<>();
            for (RGIShaderBindings.Value value : values) {
                if (value.type == VarType.Texture2D && value.value instanceof RGITexture) {
                    int slot = bindingSlot(program, assigned, value.name, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER);
                    Sampled image = own((RGITexture) value.value, Sampled.class);
                    validateSampledType(program, slot, image);
                    if (program.bindings.get(slot).shadow) {
                        throw new IllegalArgumentException("Shadow sampling requires an explicit comparison sampler");
                    }
                    writeSampled(writes.get(slot), image, image.sampler, stack);
                    dependencies.add(image);
                } else {
                    if (parameters == null || !numericalNames.add(value.name)) {
                        throw new IllegalArgumentException("Unknown or duplicate numerical uniform: " + value.name);
                    }
                    program.parameters.write(parameters, value);
                }
            }
            int descriptorSamples = samples.length - program.indexedInputs.size();
            for (int i = 0; i < samples.length; i++) {
                RGIShaderBindings.SampledTextureBinding sample = samples[i];
                if (i >= descriptorSamples) {
                    // Indexed samples still participate in lifetime validation.
                    dependencies.add(own(sample.texture, Sampled.class));
                    dependencies.add(own(sample.sampler, Sampler.class));
                    continue;
                }
                int slot = bindingSlot(program, assigned, sample.name, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER);
                Sampled image = own(sample.texture, Sampled.class);
                validateSampledType(program, slot, image);
                Sampler sampler = own(sample.sampler, Sampler.class);
                if (image.format == VK_FORMAT_R32_UINT && sampler.filtered) {
                    throw new IllegalArgumentException("Unsigned texture sampling requires nearest filtering");
                }
                if (program.bindings.get(slot).shadow != sampler.comparison) {
                    throw new IllegalArgumentException("Sampler comparison mode does not match the shader declaration");
                }
                writeSampled(writes.get(slot), image, sampler.sampler, stack);
                dependencies.add(image);
                dependencies.add(sampler);
            }
            for (RGIShaderBindings.BufferBinding range : blocks) {
                boolean uniform = range.kind == RGIShaderBindings.BufferBinding.Kind.UNIFORM;
                int type = uniform ? VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER : VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
                int slot = bindingSlot(program, assigned, range.blockName, type);
                VulkanShaderReflection.Binding declaration = program.bindings.get(slot);
                Buffer buffer = own(range.buffer, Buffer.class);
                long alignment = uniform ? uniformAlignment : storageAlignment;
                long maximum = uniform ? maxUniformRange : maxStorageRange;
                int usage = uniform ? VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT : VK_BUFFER_USAGE_STORAGE_BUFFER_BIT;
                if (range.bindingPoint != declaration.binding || (buffer.nativeUsage & usage) == 0
                        || range.byteOffset % alignment != 0 || range.byteSize > maximum
                        || range.byteSize < declaration.minimumBytes
                        || range.byteOffset > buffer.size - range.byteSize) {
                    throw new IllegalArgumentException("Invalid buffer range for " + range.blockName);
                }
                VkDescriptorBufferInfo.Buffer info = VkDescriptorBufferInfo.calloc(1, stack);
                info.get(0).buffer(buffer.buffer).offset(range.byteOffset).range(range.byteSize);
                writes.get(slot).pBufferInfo(info);
                dependencies.add(buffer);
                if (declaration.storageWrite) {
                    writableBuffers.add(buffer);
                }
            }
            bindings.images = images;
            Set<Sampled> imageAliases = new HashSet<>();
            for (RGIShaderBindings.StorageImageBinding view : bindings.images) {
                int slot = bindingSlot(program, assigned, view.name, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE);
                VulkanShaderReflection.Binding declaration = program.bindings.get(slot);
                Sampled image = own(view.texture, Sampled.class);
                if (dependencies.contains(image)) {
                    throw new UnsupportedOperationException("Cannot sample and bind the same storage image");
                }
                if (!imageAliases.add(image)) {
                    // Distinct storage mips share GENERAL layout, with independent views.
                    for (RGIShaderBindings.StorageImageBinding prior : bindings.images) {
                        if (prior == view) {
                            break;
                        }
                        if (prior.texture == view.texture && prior.level == view.level) {
                            throw new UnsupportedOperationException("Overlapping storage image aliases");
                        }
                    }
                }
                if (declaration.imageFormat != image.format || declaration.imageRead && !view.access.isRead()
                        || declaration.imageWrite && !view.access.isWrite()) {
                    throw new IllegalArgumentException("Image format/access does not match shader declaration: " + view.name);
                }
                long nativeView = storageView(image, view, declaration.imageViewType, stack);
                VkDescriptorImageInfo.Buffer info = VkDescriptorImageInfo.calloc(1, stack);
                info.get(0).imageView(nativeView).imageLayout(VK_IMAGE_LAYOUT_GENERAL);
                writes.get(slot).pImageInfo(info);
            }
            dependencies.addAll(imageAliases);
            if (parameters != null) {
                int slot = program.parameterSlot;
                if (slot < 0 || assigned[slot]
                        || program.bindings.get(slot).descriptorType != VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER) {
                    throw new IllegalArgumentException("Missing or duplicate generated uniform block");
                }
                assigned[slot] = true;
                if (program.bindings.get(slot).minimumBytes > parameters.remaining()) {
                    throw new IllegalStateException("Generated uniform block does not match reflected byte extent");
                }
                if (bindings.parameters == null) {
                    allocateParameters(bindings, parameters);
                }
                VkDescriptorBufferInfo.Buffer info = VkDescriptorBufferInfo.calloc(1, stack);
                info.get(0).buffer(bindings.parameters.buffer.buffer).offset(0).range(parameters.remaining());
                writes.get(slot).pBufferInfo(info);
            }
            for (boolean present : assigned) {
                if (!present) {
                    throw new IllegalArgumentException("A shader resource binding is missing");
                }
            }
            bindings.dependencies = dependencies.toArray(new Handle[0]);
            bindings.writableBuffers = writableBuffers.isEmpty() ? ShaderBindings.NO_WRITES
                    : writableBuffers.toArray(new Buffer[0]);
            if (count != 0) {
                VulkanDescriptorKey key = importedKey == null ? descriptorKey(bindings, writes) : importedKey;
                bindings.sharedDescriptor = descriptorCache.acquire(key, () -> {
                    ShaderBindings descriptor = new ShaderBindings();
                    descriptor.program = program;
                    descriptor.writableBuffers = bindings.writableBuffers;
                    allocateBindings(descriptor, stack);
                    for (int i = 0; i < count; i++) {
                        writes.get(i).dstSet(descriptor.descriptor);
                    }
                    nativeCommandGeneration++;
                    vkUpdateDescriptorSets(device, writes, null);
                    return descriptor;
                });
                bindings.descriptor = bindings.sharedDescriptor.value.descriptor;
                if (importedKey != null) {
                    retainImportedDescriptor(program, importedKey, bindings.sharedDescriptor);
                }
            }
            track(bindings);
            return bindings;
        } catch (RuntimeException | Error failure) {
            freeBindings(bindings);
            throw failure;
        }
    }

    private void allocateParameters(ShaderBindings bindings, ByteBuffer parameters) {
        int size = bindings.program.parameters.byteSize();
        if (size == 0 || size > maxUniformRange || size != parameters.remaining()) {
            throw new IllegalArgumentException("Packed parameters do not match the program/device range");
        }
        if (parameterArena == null) {
            int alignment = Math.toIntExact(uniformAlignment);
            parameterArena = new VulkanParameterArena<>(alignment, Math.max(256 * 1024, alignment),
                    16L * 1024 * 1024, 64, this::parameterBuffer, this::freeBuffer);
        }
        bindings.parameters = parameterArena.allocate(size);
        write(bindings.parameters.buffer, bindings.parameters.offset, parameters);
    }

    VulkanParameterPool.Allocation importedParameterPage(RGIShaderBindings value) {
        ShaderBindings bindings = own(value, ShaderBindings.class);
        return bindings.parameters == null ? null : bindings.parameters.buffer;
    }

    private void retainImportedDescriptor(ShaderProgram program, VulkanDescriptorKey key,
            VulkanDescriptorCache.Entry<ShaderBindings> descriptor) {
        if (program.retainedDescriptor == descriptor) {
            program.retainedDescriptorKey = key;
            return;
        }
        if (program.retainedDescriptor != null) {
            descriptorCache.release(program.retainedDescriptor);
        }
        program.retainedDescriptor = descriptorCache.retain(descriptor);
        program.retainedDescriptorKey = key;
    }

    private VulkanDescriptorKey importedDescriptorKey(ShaderBindings bindings, RGIShaderBindings.BufferBinding[] blocks,
            RGIShaderBindings.SampledTextureBinding[] samples, Object bindingOwner, long revision) {
        // A hit reuses a fully validated immutable description. Handles still need
        // liveness checks; parameter bytes remain in this draw's separate lease.
        ShaderProgram program = bindings.program;
        boolean sameResources = bindingOwner != null
                && program.importedBindingOwner == bindingOwner && program.importedBindingRevision == revision;
        if (!sameResources && program.importedParameterBuffer == bindings.parameters.buffer) {
            // Per-object prepared states have different owners. Changing matrices
            // must not rebuild identical descriptor keys for every object.
            sameResources = VulkanDescriptorKey.sameInputs(program.importedBlocks, program.importedSamples, blocks, samples);
        }
        if (program.importedParameterBuffer == bindings.parameters.buffer && sameResources) {
            for (Handle dependency : program.importedDependencies) {
                own(dependency, Handle.class);
            }
            bindings.dependencies = program.importedDependencies;
            program.importedBindingOwner = bindingOwner;
            program.importedBindingRevision = revision;
            return program.importedKey;
        }
        Handle[] dependencies = new Handle[blocks.length + samples.length * 2];
        int ordinary = samples.length - program.indexedInputs.size();
        Object[] identities = new Object[2 + blocks.length * 2 + ordinary * 3];
        long[] ranges = new long[blocks.length * 4];
        identities[0] = IMPORTED_DESCRIPTOR_KEY;
        identities[1] = bindings.parameters.buffer;
        int identity = 2;
        int dependency = 0;
        for (int i = 0; i < samples.length; i++) {
            RGIShaderBindings.SampledTextureBinding sample = samples[i];
            Sampled image = own(sample.texture, Sampled.class);
            Sampler sampler = own(sample.sampler, Sampler.class);
            dependencies[dependency++] = image;
            dependencies[dependency++] = sampler;
            if (i >= ordinary) {
                continue;
            }
            identities[identity++] = sample.name;
            identities[identity++] = image;
            identities[identity++] = sampler;
        }
        for (int i = 0; i < blocks.length; i++) {
            RGIShaderBindings.BufferBinding range = blocks[i];
            Buffer buffer = own(range.buffer, Buffer.class);
            dependencies[dependency++] = buffer;
            identities[identity++] = range.blockName;
            identities[identity++] = buffer;
            ranges[i * 4] = range.kind.ordinal();
            ranges[i * 4 + 1] = range.bindingPoint;
            ranges[i * 4 + 2] = range.byteOffset;
            ranges[i * 4 + 3] = range.byteSize;
        }
        bindings.dependencies = dependencies;
        VulkanDescriptorKey key = new VulkanDescriptorKey(program, identities, ranges);
        program.importedParameterBuffer = bindings.parameters.buffer;
        program.importedKey = key;
        program.importedBindingOwner = bindingOwner;
        program.importedBindingRevision = revision;
        program.importedDependencies = dependencies;
        program.importedBlocks = blocks.clone();
        program.importedSamples = samples.clone();
        return key;
    }

    private static VulkanDescriptorKey descriptorKey(ShaderBindings bindings, VkWriteDescriptorSet.Buffer writes) {
        Handle[] dependencies = bindings.dependencies;
        if (bindings.parameters != null) {
            dependencies = Arrays.copyOf(dependencies, dependencies.length + 1);
            dependencies[dependencies.length - 1] = bindings.parameters.buffer;
        }
        long[] contents = new long[writes.capacity() * 3];
        for (int i = 0; i < writes.capacity(); i++) {
            VkWriteDescriptorSet write = writes.get(i);
            VkDescriptorBufferInfo.Buffer buffers = write.pBufferInfo();
            int offset = i * 3;
            if (buffers != null) {
                contents[offset] = buffers.buffer();
                contents[offset + 1] = buffers.offset();
                contents[offset + 2] = buffers.range();
            } else {
                VkDescriptorImageInfo.Buffer image = write.pImageInfo();
                contents[offset] = image.sampler();
                contents[offset + 1] = image.imageView();
                contents[offset + 2] = image.imageLayout();
            }
        }
        return new VulkanDescriptorKey(bindings.program, dependencies, contents);
    }

    private static int parameterOffset(ShaderBindings bindings) {
        return bindings.parameters == null ? -1 : bindings.parameters.offset;
    }

    private static int bindingSlot(ShaderProgram program, boolean[] assigned, String name, int type) {
        Integer slot = program.bindingNames.get(name);
        if (slot == null || assigned[slot] || program.bindings.get(slot).descriptorType != type) {
            throw new IllegalArgumentException("Missing, duplicate or incompatible shader binding: " + name);
        }
        assigned[slot] = true;
        return slot;
    }

    private static void validateSampledType(ShaderProgram program, int slot, Sampled image) {
        if (program.bindings.get(slot).imageViewType != image.viewType
                || (program.bindings.get(slot).imageFormat == VK_FORMAT_R32_UINT) != (image.format == VK_FORMAT_R32_UINT)
                || program.bindings.get(slot).multisampled != (image.samples > 1)
                || program.bindings.get(slot).shadow && (image.aspect & VK_IMAGE_ASPECT_DEPTH_BIT) == 0) {
            VulkanShaderReflection.Binding expected = program.bindings.get(slot);
            throw new IllegalArgumentException("Texture view does not match shader sampler " + expected.names
                    + ": expected view=" + expected.imageViewType + ", multisampled=" + expected.multisampled
                    + ", shadow=" + expected.shadow + "; actual view=" + image.viewType
                    + ", samples=" + image.samples + ", aspect=" + image.aspect);
        }
    }

    private static void writeSampled(VkWriteDescriptorSet write, Sampled image, long sampler, MemoryStack stack) {
        VkDescriptorImageInfo.Buffer info = VkDescriptorImageInfo.calloc(1, stack);
        info.get(0).imageView(image.view).sampler(sampler).imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        write.pImageInfo(info);
    }

    private long storageView(Sampled image, RGIShaderBindings.StorageImageBinding binding, int viewType, MemoryStack stack) {
        if ((image.usage & VK_IMAGE_USAGE_STORAGE_BIT) == 0 || binding.level >= image.levels
                || binding.layer >= image.layers) {
            throw new IllegalArgumentException("Image does not support requested storage view");
        }
        if (image.viewType == VK_IMAGE_VIEW_TYPE_3D && binding.layer >= 0) {
            throw new UnsupportedOperationException("Single-slice 3D image views are not supported");
        }
        int actualType = binding.layer < 0 ? image.viewType : VK_IMAGE_VIEW_TYPE_2D;
        if (actualType != viewType) {
            throw new IllegalArgumentException("Image view dimension does not match shader");
        }
        long key = ((long) binding.level << 32) | Integer.toUnsignedLong(binding.layer);
        Long existing = image.storageViews.get(key);
        if (existing != null) {
            return existing;
        }
        VkImageViewCreateInfo info = VkImageViewCreateInfo.calloc(stack)
                .sType(VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO).image(image.image).viewType(actualType).format(image.format);
        info.subresourceRange().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).baseMipLevel(binding.level).levelCount(1)
                .baseArrayLayer(Math.max(0, binding.layer)).layerCount(binding.layer < 0 ? image.layers : 1);
        LongBuffer result = stack.mallocLong(1);
        check(vkCreateImageView(device, info, null, result), "vkCreateImageView(storage)");
        image.storageViews.put(key, result.get(0));
        return result.get(0);
    }

    @Override
    public RGIVertexInput RGICreateVertexInput(RGIVertexInput.Descriptor descriptor) {
        checkThread();
        VertexInput input = new VertexInput();
        input.descriptor = descriptor;
        input.attributes = descriptor.RGIAttributes();
        Set<VertexBuffer.Type> semantics = java.util.EnumSet.noneOf(VertexBuffer.Type.class);
        for (RGIVertexInput.Attribute attribute : input.attributes) {
            Buffer buffer = own(attribute.buffer, Buffer.class);
            int size = attribute.format.getComponentSize();
            int bytes = attribute.components * size;
            if ((buffer.nativeUsage & VK_BUFFER_USAGE_VERTEX_BUFFER_BIT) == 0 || !VulkanVertexLayout.validComponents(attribute.components)
                    || attribute.offset % size != 0 || (long) attribute.offset + bytes > buffer.size
                    || attribute.stride != 0 && (attribute.stride < bytes || attribute.stride % size != 0)
                    || !semantics.add(attribute.semantic)) {
                throw new IllegalArgumentException("Invalid vertex buffer usage, format or range");
            }
        }
        if (descriptor.indices != null) {
            Buffer buffer = own(descriptor.indices, Buffer.class);
            if ((buffer.nativeUsage & VK_BUFFER_USAGE_INDEX_BUFFER_BIT) == 0
                    || descriptor.indexOffset % descriptor.indexType.byteSize != 0
                    || descriptor.indexOffset > buffer.size - descriptor.indexType.byteSize) {
                throw new IllegalArgumentException("Invalid index buffer usage, alignment or range");
            }
        }
        track(input);
        return input;
    }

    @Override
    public void RGISetGraphicsPipeline(RGIGraphicsPipeline pipeline) {
        pass();
        pendingPipeline = own(pipeline, Pipeline.class);
        if (pendingPipeline.program == null) {
            throw new IllegalArgumentException("Use RGICreateGraphicsPipeline for the command context");
        }
        validatePipelineTarget(pendingPipeline);
    }

    private void validatePipelineTarget(Pipeline selected) {
        // Attachment descriptions are immutable. Recheck when switching to a
        // different description, including format/sample changes after resize.
        if (selected.compatibleAttachments != target.attachments) {
            if (!selected.attachments.equals(target.attachments)) {
                throw new IllegalArgumentException("Pipeline attachment formats do not match the render target");
            }
            selected.compatibleAttachments = target.attachments;
        }
    }

    @Override
    public void RGISetShaderBindings(RGIShaderBindings bindings) {
        checkThread();
        commandQueue.checkHealthy();
        pendingBindings = own(bindings, ShaderBindings.class);
    }

    @Override
    public void RGISetVertexInput(RGIVertexInput input) {
        pass();
        pendingInput = own(input, VertexInput.class);
    }

    private void setupDraw(boolean indexed) {
        pass();
        if (pendingPipeline == null || pendingBindings == null || pendingInput == null) {
            throw new IllegalStateException("Bind pipeline, shader parameters and vertex input before drawing");
        }
        Pipeline pso = own(pendingPipeline, Pipeline.class);
        ShaderBindings bindings = own(pendingBindings, ShaderBindings.class);
        VertexInput input = own(pendingInput, VertexInput.class);
        own(pso.program, ShaderProgram.class);
        if (bindings.program != pso.program || input.attributes.length != pso.layout.length) {
            throw new IllegalStateException("Pipeline, shader bindings and vertex input do not match");
        }
        prepareVertexStreams(pso, input);
        for (Buffer stream : input.streams) {
            own(stream, Buffer.class);
        }
        RGIBindPipelineResource(pso);
        for (Handle dependency : bindings.dependencies) {
            own(dependency, Handle.class);
        }
        if (bindings.descriptor != 0) {
            markParameterUse(bindings);
            graphicsDescriptor(pso.program.pipelineLayout, bindings.descriptor, parameterOffset(bindings), pso.program.tableSet);
        }
        textureBound = true;
        bindVertexStreams(pso, input);
        if (indexed) {
            RGIBindIndexBufferResource(input.descriptor.indices, input.descriptor.indexOffset, input.descriptor.indexType);
        }
    }

    /** Adapter-only preparation. Public explicit commands retain their independent validation. */
    PreparedSubmission prepareSubmission(RGIGraphicsPipeline pipeline, RGIVertexInput input) {
        checkThread();
        Pipeline pso = own(pipeline, Pipeline.class);
        VertexInput vertices = own(input, VertexInput.class);
        if (vertices.attributes.length != pso.layout.length) {
            throw new IllegalStateException("Pipeline and vertex input do not match");
        }
        prepareVertexStreams(pso, vertices);
        Buffer indices = vertices.descriptor.indices == null ? null : own(vertices.descriptor.indices, Buffer.class);
        if (indices != null) {
            validateIndexBinding(indices, vertices.descriptor.indexOffset, vertices.descriptor.indexType);
        }
        return new PreparedSubmission(resourceOwner, pso, vertices, indices);
    }

    /** Submit a cached compatibility result, preserving destruction, target and range checks. */
    void drawPrepared(PreparedSubmission prepared, RGIShaderBindings bindings, int count, int instances) {
        bindPrepared(prepared, bindings);
        if (prepared.indices != null) {
            validateIndexedDraw(count, instances, 0, 0);
            graphicsIndexedDraw(count, instances, 0, 0, 0);
        } else {
            if (count < 0 || instances < 0) {
                throw new IllegalArgumentException("Invalid vertex draw range");
            }
            passDrawCalls++;
            if (!parallelPass) {
                vkCmdDraw(commands, count, instances, 0, 0);
            } else {
                parallelRecorder.draw(false, count, instances, 0, 0, 0);
            }
        }
    }

    private void bindPrepared(PreparedSubmission prepared, RGIShaderBindings bindings) {
        pass();
        if (prepared.owner != resourceOwner) {
            throw new IllegalArgumentException("Prepared draw belongs to another driver");
        }
        Pipeline pso = prepared.pipeline;
        VertexInput vertices = prepared.input;
        ShaderBindings parameters = own(bindings, ShaderBindings.class);
        if (parameters.program != pso.program) {
            throw new IllegalStateException("Pipeline and shader bindings do not match");
        }
        requireLive(pso);
        requireLive(pso.program);
        requireLive(vertices);
        for (Handle dependency : parameters.dependencies) {
            requireLive(dependency);
        }
        for (Buffer stream : prepared.streams) {
            requireLive(stream);
        }
        if (prepared.indices != null) {
            requireLive(prepared.indices);
        }
        validatePipelineTarget(pso);
        pendingPipeline = pso;
        pendingInput = vertices;
        pendingBindings = parameters;
        bindGraphicsPipeline(pso);
        if (parameters.descriptor != 0) {
            markParameterUse(parameters);
            graphicsDescriptor(pso.program.pipelineLayout, parameters.descriptor, parameterOffset(parameters), pso.program.tableSet);
        }
        textureBound = true;
        bindVertexStreams(pso, vertices, prepared.streams, prepared.streamOffsets);
        if (prepared.indices != null) {
            bindIndexBuffer(prepared.indices, vertices.descriptor.indexOffset, vertices.descriptor.indexType);
        }
    }

    private static void requireLive(Handle handle) {
        if (handle.retired) {
            throw new IllegalArgumentException("Prepared draw references a destroyed resource");
        }
    }

    private void prepareVertexStreams(Pipeline pso, VertexInput input) {
        if (input.preparedPipeline == pso) {
            return;
        }
        Buffer[] streams = new Buffer[pso.vertexLayout.streams.size()];
        long[] offsets = new long[streams.length];
        for (int i = 0; i < pso.layout.length; i++) {
            RGIVertexLayout.Attribute declaration = pso.layout[i];
            RGIVertexInput.Attribute actual = input.attributes[i];
            if (actual.semantic != declaration.semantic || actual.components != declaration.components
                    || actual.format != declaration.format || actual.stride != declaration.stride
                    || actual.instanceSpan != declaration.instanceSpan || actual.normalized != declaration.normalized
                    || actual.offset < declaration.offset) {
                throw new IllegalArgumentException("Vertex input does not match the pipeline layout");
            }
            Buffer buffer = own(actual.buffer, Buffer.class);
            int slot = pso.vertexLayout.attributeStreams[i];
            long offset = (long) actual.offset - declaration.offset;
            if (streams[slot] != null && (streams[slot] != buffer || offsets[slot] != offset)) {
                throw new IllegalArgumentException("Attributes sharing a binding require one stream and base offset");
            }
            streams[slot] = buffer;
            offsets[slot] = offset;
        }
        if (pso.vertexLayout.defaultStream >= 0) {
            streams[pso.vertexLayout.defaultStream] = defaultVertex();
        }
        input.streams = streams;
        input.offsets = offsets;
        input.preparedPipeline = pso;
    }

    /** One immutable zero for missing legacy attributes, owned by this device. */
    private Buffer defaultVertex() {
        if (defaultVertex == null) {
            Buffer buffer = allocateBuffer(Integer.BYTES, VK_BUFFER_USAGE_VERTEX_BUFFER_BIT);
            try (MemoryStack stack = deviceStack.push()) {
                write(buffer, 0, stack.calloc(Integer.BYTES));
                track(buffer);
                defaultVertex = buffer;
            } catch (RuntimeException | Error failure) {
                freeBuffer(buffer);
                throw failure;
            }
        }
        return defaultVertex;
    }

    @Override
    public void RGIDrawPrimitive(int firstVertex, int vertexCount, int instanceCount) {
        if (firstVertex < 0 || vertexCount < 0 || instanceCount < 0) {
            throw new IllegalArgumentException("Invalid vertex draw range");
        }
        setupDraw(false);
        passDrawCalls++;
        if (!parallelPass) {
            vkCmdDraw(commands, vertexCount, instanceCount, firstVertex, 0);
        } else {
            parallelRecorder.draw(false, vertexCount, instanceCount, firstVertex, 0, 0);
        }
    }

    @Override
    public void RGIDrawIndexedPrimitive(int firstIndex, int indexCount, int baseVertex,
            int instanceCount, int firstInstance, int maxVertex) {
        setupDraw(true);
        validateIndexedDraw(indexCount, instanceCount, firstIndex, firstInstance);
        graphicsIndexedDraw(indexCount, instanceCount, firstIndex, baseVertex, firstInstance);
    }

    @Override
    public void RGIDrawIndexedIndirect(RGIBuffer commandBuffer, long byteOffset, int drawCount,
            RGIBuffer countBuffer, long countOffset, RGIBuffer statisticsSource, int[] sourceVertexCounts, int maxVertex) {
        drawIndexedIndirect(null, null, commandBuffer, byteOffset, drawCount,
                countBuffer, countOffset, statisticsSource, sourceVertexCounts, maxVertex);
    }

    void drawPreparedIndirect(PreparedSubmission prepared, RGIShaderBindings bindings,
            RGIBuffer commandBuffer, long byteOffset, int drawCount, RGIBuffer countBuffer,
            long countOffset, RGIBuffer statisticsSource, int[] sourceVertexCounts, int maxVertex) {
        if (prepared.indices == null) {
            throw new IllegalArgumentException("Prepared indirect draw requires indices");
        }
        drawIndexedIndirect(prepared, bindings, commandBuffer, byteOffset, drawCount,
                countBuffer, countOffset, statisticsSource, sourceVertexCounts, maxVertex);
    }

    private void drawIndexedIndirect(PreparedSubmission prepared, RGIShaderBindings bindings,
            RGIBuffer commandBuffer, long byteOffset, int drawCount, RGIBuffer countBuffer,
            long countOffset, RGIBuffer statisticsSource, int[] sourceVertexCounts, int maxVertex) {
        pass();
        if (!indirectFirstInstance) {
            throw new UnsupportedOperationException("Device does not support arbitrary indirect firstInstance values");
        }
        Buffer source = own(commandBuffer, Buffer.class);
        if (drawCount < 0 || byteOffset < 0 || (byteOffset & 3) != 0
                || byteOffset > source.size - (long) drawCount * 20
                || (source.nativeUsage & VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT) == 0
                || sourceVertexCounts != null && sourceVertexCounts.length != drawCount) {
            throw new IllegalArgumentException("Invalid indexed indirect command range");
        }
        Buffer counter = countBuffer == null ? null : own(countBuffer, Buffer.class);
        if (countOffset < 0 || (countOffset & 3) != 0 || counter != null
                && ((counter.nativeUsage & VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT) == 0 || countOffset > counter.size - 4L)) {
            throw new IllegalArgumentException("Invalid indirect count range");
        }
        if (statisticsSource != null) {
            own(statisticsSource, Buffer.class);
        }
        if (counter != null && (!indirectCount || drawCount > maxDrawIndirectCount)) {
            throw new UnsupportedOperationException("Indirect count is unavailable or exceeds the device limit");
        }
        if (drawCount == 0) {
            return;
        }
        if (prepared == null) {
            setupDraw(true);
        } else {
            bindPrepared(prepared, bindings);
        }
        if (counter != null) {
            passDrawCalls++;
            if (!parallelPass) {
                org.lwjgl.vulkan.KHRDrawIndirectCount.vkCmdDrawIndexedIndirectCountKHR(commands, source.buffer,
                        byteOffset, counter.buffer, countOffset, drawCount, 20);
            } else {
                parallelRecorder.indirect(source.buffer, byteOffset, drawCount, counter.buffer, countOffset);
            }
        } else {
            int batchSize = multiDrawIndirect ? (int) Math.min(Integer.MAX_VALUE, maxDrawIndirectCount) : 1;
            for (int first = 0; first < drawCount;) {
                int count = Math.min(batchSize, drawCount - first);
                passDrawCalls++;
                if (!parallelPass) {
                    vkCmdDrawIndexedIndirect(commands, source.buffer, byteOffset + (long) first * 20, count, 20);
                } else {
                    parallelRecorder.indirect(source.buffer, byteOffset + (long) first * 20, count, 0, 0);
                }
                first += count;
            }
        }
    }

    /** Explicit device-thread interop. Keep native work out of reusable worker draw packets. */
    void withNativeCompute(RGITexture[] resources, int inputs, VulkanNativeCompute.Callback callback,
            Runnable release) {
        outsidePass();
        if (release != null) {
            commandQueue.releaseAfterCurrentCommands(release);
            return;
        }
        VulkanNativeCompute.Image[] read = new VulkanNativeCompute.Image[inputs];
        VulkanNativeCompute.Image[] write = new VulkanNativeCompute.Image[resources.length - inputs];
        for (int i = 0; i < resources.length; i++) {
            Sampled image = own(resources[i], Sampled.class);
            if (image.samples != 1 || image.levels != 1 || image.viewType != VK_IMAGE_VIEW_TYPE_2D) {
                throw new IllegalArgumentException("Native compute expects single-sample, single-level 2D images");
            }
            boolean output = i >= inputs;
            if (output) {
                if ((image.usage & VK_IMAGE_USAGE_STORAGE_BIT) == 0 || image.opaqueAlpha || image.luminance) {
                    throw new IllegalArgumentException("Native output requires an identity storage view");
                }
                for (int j = 0; j < i; j++) {
                    if (image == resources[j]) {
                        throw new IllegalArgumentException("Native output aliases another binding");
                    }
                }
            } else {
                validateSampledAspect(image);
                if ((image.usage & VK_IMAGE_USAGE_SAMPLED_BIT) == 0) {
                    throw new IllegalArgumentException("Native input must be sampleable");
                }
            }
            VulkanNativeCompute.Image view = new VulkanNativeCompute.Image(
                    image.image, image.view, image.format, image.usage, image.width, image.height);
            if (output) {
                write[i - inputs] = view;
            } else {
                read[i] = view;
            }
        }
        for (int i = 0; i < resources.length; i++) {
            Sampled image = (Sampled) resources[i];
            if (i >= inputs && image.layout == VK_IMAGE_LAYOUT_GENERAL) {
                RGIResourceBarrier(RGIBarrier.STORAGE_IMAGE);
            }
            transition(image, i < inputs ? VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL : VK_IMAGE_LAYOUT_GENERAL);
        }
        // Transitions may extend a parallel segment. Borrow the primary only after that segment.
        record();
        try {
            callback.record(commands, read, write);
            for (int i = inputs; i < resources.length; i++) {
                Sampled image = (Sampled) resources[i];
                image.mipmapsDirty = false;
                transition(image, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            }
        } catch (RuntimeException | Error failure) {
            commandQueue.fail(failure);
            throw failure;
        } finally {
            invalidateNativeGraphicsBindings();
        }
    }

    @Override
    public void RGIDispatch(int x, int y, int z) {
        outsidePass();
        if (x < 0 || y < 0 || z < 0 || x > maxComputeGroups[0] || y > maxComputeGroups[1] || z > maxComputeGroups[2]) {
            throw new IllegalArgumentException("Compute dispatch exceeds device workgroup limits");
        }
        ShaderBindings bindings = own(pendingBindings, ShaderBindings.class);
        ShaderProgram program = own(bindings.program, ShaderProgram.class);
        if (program.computePipeline == 0) {
            throw new IllegalArgumentException("Compute dispatch requires compute program bindings");
        }
        if (collector != null) {
            collector.used(program);
        }
        for (Handle dependency : bindings.dependencies) {
            own(dependency, Handle.class);
        }
        for (RGIShaderBindings.StorageImageBinding binding : bindings.images) {
            Sampled image = own(binding.texture, Sampled.class);
            transition(image, VK_IMAGE_LAYOUT_GENERAL);
            storageImages.add(image);
        }
        if (parallelPasses && parallelRecorder != null) {
            prepareParallelSegment();
        } else {
            record();
        }
        if (bindings.descriptor != 0) {
            markParameterUse(bindings);
        }
        if (parallelPasses && parallelRecorder != null) {
            parallelRecorder.dispatch(program.computePipeline, program.pipelineLayout, bindings.descriptor,
                    bindings.parameters == null ? -1 : bindings.parameters.offset, x, y, z);
        } else {
            vkCmdBindPipeline(commands, VK_PIPELINE_BIND_POINT_COMPUTE, program.computePipeline);
            if (bindings.descriptor != 0) {
                try (MemoryStack stack = deviceStack.push()) {
                    vkCmdBindDescriptorSets(commands, VK_PIPELINE_BIND_POINT_COMPUTE, program.pipelineLayout, 0,
                            stack.longs(bindings.descriptor), bindings.parameters == null
                                    ? null : stack.ints(bindings.parameters.offset));
                }
            }
            vkCmdDispatch(commands, x, y, z);
        }
        // Match OpenGLDrv's dispatch contract: dependent dispatches may consume
        // SSBO writes immediately. Other consumer domains still need a barrier.
        RGIResourceBarrier(RGIBarrier.STORAGE_BUFFER);
    }

    @Override
    public void RGIResourceBarrier(int domains) {
        outsidePass();
        if (domains == 0) {
            return;
        }
        VulkanBarrierState state = new VulkanBarrierState(domains, shaderPipelineStages);
        int sourceStages = VK_PIPELINE_STAGE_ALL_GRAPHICS_BIT | VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT;
        if (parallelPasses && parallelRecorder != null) {
            prepareParallelSegment();
            parallelRecorder.memoryBarrier(sourceStages, state.stages, VK_ACCESS_SHADER_WRITE_BIT, state.access);
        } else {
            record();
            try (MemoryStack stack = deviceStack.push()) {
                VkMemoryBarrier.Buffer barrier = VkMemoryBarrier.calloc(1, stack);
                barrier.get(0).sType(VK_STRUCTURE_TYPE_MEMORY_BARRIER)
                        .srcAccessMask(VK_ACCESS_SHADER_WRITE_BIT).dstAccessMask(state.access);
                vkCmdPipelineBarrier(commands, sourceStages, state.stages, 0, barrier, null, null);
            }
        }
        if ((domains & RGIBarrier.SAMPLED_TEXTURE) != 0) {
            for (Sampled image : storageImages) {
                transition(image, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            }
            storageImages.clear();
        }
    }

    public VulkanDrv() {
        this(null, VK_API_VERSION_1_0);
    }

    VulkanDrv(VulkanSurfaceProvider surfaceProvider) {
        this(surfaceProvider, surfaceProvider.apiVersion());
    }

    /**
     * Create an offscreen device with an explicit Vulkan API version. The
     * no-argument constructor retains1.0. Unsupported loader/device versions
     * fail; this does not alter shader algorithms or enable optional features.
     * Create/use/close on the same thread, as in this class's resource example.
     * <pre>{@code
     * // 第一步：从应用设置取得版本，创建具有相同资源接口的设备。
     * settings.setRenderer(AppSettings.VULKAN_13);
     * VulkanDrv driver = new VulkanDrv(settings.getVulkanApiVersion());
     * // 第二步：在同一线程使用设备；完成后释放在途资源。
     * driver.RGICloseResourceCommands();
     * }</pre>
     * @param apiVersion Vulkan packed API version, major1 and minor0..4
     */
    public VulkanDrv(int apiVersion) {
        this(null, apiVersion);
    }

    /**
     * Create an offscreen device using the application API version and PSO
     * options. See {@link AppSettings#getPsoSettings()} and TestRGIPSO.
     * @param settings application options read once on the creating thread
     */
    public VulkanDrv(AppSettings settings) {
        this(null, settings);
    }

    VulkanDrv(VulkanSurfaceProvider surfaceProvider, AppSettings settings) {
        this(surfaceProvider, settings.getVulkanApiVersion(), settings);
    }

    private VulkanDrv(VulkanSurfaceProvider surfaceProvider, int apiVersion) {
        this(surfaceProvider, apiVersion, null);
    }

    private VulkanDrv(VulkanSurfaceProvider surfaceProvider, int apiVersion, AppSettings settings) {
        this.surfaceProvider = surfaceProvider;
        if ((apiVersion >>> 22) != 1 || ((apiVersion >>> 12) & 1023) > 4) {
            throw new IllegalArgumentException("Expected Vulkan API1.0..1.4");
        }
        requestedApiVersion = apiVersion;
        if (recordingThreads < 0 || recordingThreads > 8 || recordingBatchDraws < 1 || recordingBatchDraws > 4096
                || recordingBatchPasses < 1 || recordingBatchPasses > 64) {
            throw new IllegalArgumentException("Vulkan recordingThreads must be 0..8, recordingBatchDraws 1..4096 and recordingBatchPasses 1..64");
        }
        try {
            createDevice(settings != null && settings.isVulkanAsyncComputeEnabled());
            createSharedObjects();
            psoService = VulkanPSOBackend.open(this, physical, device, settings);
            collector = psoService != null && psoService.supportsCollection() ? psoService : null;
            if (psoService != null) {
                pipelineCache = psoService.cache.handle();
                psoService.loadStartupLists();
            }
        } catch (RuntimeException | Error failure) {
            try {
                RGICloseResourceCommands();
            } catch (RuntimeException | Error cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    private static void check(int result, String operation) {
        if (result != VK_SUCCESS) {
            throw new IllegalStateException(operation + " failed with Vulkan result " + result);
        }
    }

    VkInstance nativeInstance() {
        checkThread();
        return instance;
    }

    VkPhysicalDevice nativePhysicalDevice() {
        checkThread();
        return physical;
    }

    VkDevice nativeDevice() {
        checkThread();
        return device;
    }

    VulkanComputeQueue nativeComputeQueue() {
        checkThread();
        return computeQueue;
    }

    VkQueue nativePresentationQueue() {
        checkThread();
        // Worker submissions must reach the queue before presentation or a
        // native interop submission. This joins CPU work, never a GPU fence.
        if (submitOnWorker) {
            for (CommandSlot slot : commandSlots) {
                if (slot != null && slot.submission != null) {
                    slot.submission.join();
                }
            }
        }
        return queue;
    }

    long nativePresentationSurface() {
        checkThread();
        return presentationSurface;
    }

    /** Call only after the native and custom swapchains have been retired. */
    void releasePresentationSurface() {
        checkThread();
        destroyPresentationSurface();
    }

    /** Rebind an AWT peer without discarding the renderer or its resources. */
    void attachPresentationSurface() {
        checkThread();
        if (presentationSurface != 0 || surfaceProvider == null) {
            throw new IllegalStateException("Expected a detached presentation surface");
        }
        long replacement = surfaceProvider.createSurface(instance);
        if (replacement == 0) {
            throw new IllegalStateException("Platform returned a null Vulkan surface");
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer supported = stack.mallocInt(1);
            check(org.lwjgl.vulkan.KHRSurface.vkGetPhysicalDeviceSurfaceSupportKHR(
                    physical, presentationFamily, replacement, supported), "check replacement surface");
            if (supported.get(0) == 0) {
                throw new UnsupportedOperationException("Current device cannot present to the replacement peer");
            }
            presentationSurface = replacement;
        } catch (RuntimeException | Error failure) {
            org.lwjgl.vulkan.KHRSurface.vkDestroySurfaceKHR(instance, replacement, null);
            throw failure;
        }
    }

    boolean supportsSwapchainColorSpace() {
        return swapchainColorSpace;
    }

    int nativePresentationFamily() {
        return presentationFamily;
    }

    void preparePresentationImage(com.jme3.texture.FrameBuffer source, VulkanPresentImage result) {
        checkThread();
        Target from = own(legacyAdapter.preparePresentationTarget(source), Target.class);
        Sampled image = from.colors[0];
        if (image.samples != 1) {
            throw new IllegalStateException("Resolve multisampling before native presentation");
        }
        transition(image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
        RGISubmitResourceCommands();
        result.allocation = image;
        result.image = image.image;
        result.format = image.format;
        result.width = from.width;
        result.height = from.height;
    }

    private void destroyPresentationSurface() {
        if (presentationSurface != 0 && instance != null) {
            org.lwjgl.vulkan.KHRSurface.vkDestroySurfaceKHR(instance, presentationSurface, null);
            presentationSurface = 0;
        }
    }

    private void createDevice(boolean requestComputeQueue) {
        try (MemoryStack stack = deviceStack.push()) {
            IntBuffer count = stack.mallocInt(1);
            boolean properties2 = false;
            check(vkEnumerateInstanceExtensionProperties((ByteBuffer) null, count, null), "vkEnumerateInstanceExtensionProperties");
            try (VkExtensionProperties.Buffer extensions = VkExtensionProperties.calloc(count.get(0))) {
                check(vkEnumerateInstanceExtensionProperties((ByteBuffer) null, count, extensions), "vkEnumerateInstanceExtensionProperties");
                for (int i = 0; i < extensions.capacity(); i++) {
                    String name = extensions.get(i).extensionNameString();
                    properties2 |= org.lwjgl.vulkan.KHRGetPhysicalDeviceProperties2.VK_KHR_GET_PHYSICAL_DEVICE_PROPERTIES_2_EXTENSION_NAME
                            .equals(name);
                    swapchainColorSpace |= surfaceProvider != null && org.lwjgl.vulkan.EXTSwapchainColorspace
                            .VK_EXT_SWAPCHAIN_COLOR_SPACE_EXTENSION_NAME.equals(name);
                }
            }
            VkApplicationInfo application = VkApplicationInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_APPLICATION_INFO)
                    .pApplicationName(stack.UTF8("jME RGI"))
                    .apiVersion(requestedApiVersion);
            VkInstanceCreateInfo info = VkInstanceCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO).pApplicationInfo(application);
            java.util.LinkedHashSet<String> instanceExtensions = new java.util.LinkedHashSet<>();
            if (properties2) {
                instanceExtensions.add(org.lwjgl.vulkan.KHRGetPhysicalDeviceProperties2.VK_KHR_GET_PHYSICAL_DEVICE_PROPERTIES_2_EXTENSION_NAME);
            }
            if (surfaceProvider != null) {
                java.util.Collections.addAll(instanceExtensions, surfaceProvider.extensions());
                // A display may move from SDR to HDR without recreating the device.
                if (swapchainColorSpace) {
                    instanceExtensions.add(org.lwjgl.vulkan.EXTSwapchainColorspace.VK_EXT_SWAPCHAIN_COLOR_SPACE_EXTENSION_NAME);
                }
            }
            if (!instanceExtensions.isEmpty()) {
                PointerBuffer names = stack.mallocPointer(instanceExtensions.size());
                for (String extension : instanceExtensions) {
                    names.put(stack.UTF8(extension));
                }
                info.ppEnabledExtensionNames(names.flip());
            }
            PointerBuffer handle = stack.mallocPointer(1);
            check(vkCreateInstance(info, null, handle), "vkCreateInstance");
            instance = new VkInstance(handle.get(0), info);
            if (surfaceProvider != null) {
                presentationSurface = surfaceProvider.createSurface(instance);
                if (presentationSurface == 0) {
                    throw new IllegalStateException("Platform returned a null Vulkan surface");
                }
            }
            check(vkEnumeratePhysicalDevices(instance, count, null), "vkEnumeratePhysicalDevices");
            PointerBuffer devices = stack.mallocPointer(count.get(0));
            check(vkEnumeratePhysicalDevices(instance, count, devices), "vkEnumeratePhysicalDevices");
            int family = -1;
            int computeFamily = -1;
            for (int i = 0; i < devices.capacity() && family < 0; i++) {
                VkPhysicalDevice candidate = new VkPhysicalDevice(devices.get(i), instance);
                vkGetPhysicalDeviceQueueFamilyProperties(candidate, count, null);
                VkQueueFamilyProperties.Buffer families = VkQueueFamilyProperties.calloc(count.get(0), stack);
                vkGetPhysicalDeviceQueueFamilyProperties(candidate, count, families);
                for (int j = 0; j < families.capacity(); j++) {
                    int required = VK_QUEUE_GRAPHICS_BIT | VK_QUEUE_COMPUTE_BIT;
                    boolean presentSupported = true;
                    if (presentationSurface != 0) {
                        check(org.lwjgl.vulkan.KHRSurface.vkGetPhysicalDeviceSurfaceSupportKHR(candidate, j,
                                presentationSurface, count), "vkGetPhysicalDeviceSurfaceSupportKHR");
                        presentSupported = count.get(0) != 0;
                    }
                    if ((families.get(j).queueFlags() & required) == required && presentSupported) {
                        physical = candidate;
                        family = j;
                        if (requestComputeQueue) {
                            computeFamily = VulkanComputeQueue.selectFamily(j, families);
                        }
                        timestampValidBits = families.get(j).timestampValidBits();
                        break;
                    }
                }
            }
            if (physical == null) {
                throw new UnsupportedOperationException("No Vulkan graphics queue is available");
            }
            VkPhysicalDeviceProperties properties = VkPhysicalDeviceProperties.calloc(stack);
            vkGetPhysicalDeviceProperties(physical, properties);
            if (Integer.compareUnsigned(properties.apiVersion(), requestedApiVersion) < 0) {
                throw new UnsupportedOperationException("Selected GPU does not support the requested Vulkan API version");
            }
            deviceName = properties.deviceNameString();
            VkPhysicalDeviceLimits limits = properties.limits();
            timestampPeriod = limits.timestampPeriod();
            uniformAlignment = limits.minUniformBufferOffsetAlignment();
            storageAlignment = limits.minStorageBufferOffsetAlignment();
            maxUniformRange = Integer.toUnsignedLong(limits.maxUniformBufferRange());
            maxStorageRange = Integer.toUnsignedLong(limits.maxStorageBufferRange());
            perStageDescriptors[0] = Math.min(Integer.toUnsignedLong(limits.maxPerStageDescriptorSamplers()),
                    Integer.toUnsignedLong(limits.maxPerStageDescriptorSampledImages()));
            perStageDescriptors[1] = Integer.toUnsignedLong(limits.maxPerStageDescriptorUniformBuffers());
            perStageDescriptors[2] = Integer.toUnsignedLong(limits.maxPerStageDescriptorStorageBuffers());
            perStageDescriptors[3] = Integer.toUnsignedLong(limits.maxPerStageDescriptorStorageImages());
            perSetDescriptors[0] = Math.min(Integer.toUnsignedLong(limits.maxDescriptorSetSamplers()),
                    Integer.toUnsignedLong(limits.maxDescriptorSetSampledImages()));
            perSetDescriptors[1] = Integer.toUnsignedLong(limits.maxDescriptorSetUniformBuffers());
            perSetDescriptors[2] = Integer.toUnsignedLong(limits.maxDescriptorSetStorageBuffers());
            perSetDescriptors[3] = Integer.toUnsignedLong(limits.maxDescriptorSetStorageImages());
            perSetDescriptors[4] = Integer.toUnsignedLong(limits.maxDescriptorSetUniformBuffersDynamic());
            perStageResources = Integer.toUnsignedLong(limits.maxPerStageResources());
            maxVertexAttributes = Integer.toUnsignedLong(limits.maxVertexInputAttributes());
            maxVertexBindings = Integer.toUnsignedLong(limits.maxVertexInputBindings());
            maxVertexStride = Integer.toUnsignedLong(limits.maxVertexInputBindingStride());
            maxVertexOffset = Integer.toUnsignedLong(limits.maxVertexInputAttributeOffset());
            maxColorAttachments = limits.maxColorAttachments();
            populateLegacyLimits(limits);
            for (int i = 0; i < maxComputeGroups.length; i++) {
                maxComputeGroups[i] = Integer.toUnsignedLong(limits.maxComputeWorkGroupCount(i));
            }
            maxDrawIndirectCount = Integer.toUnsignedLong(limits.maxDrawIndirectCount());
            VkPhysicalDeviceFeatures supported = VkPhysicalDeviceFeatures.calloc(stack);
            vkGetPhysicalDeviceFeatures(physical, supported);
            indirectFirstInstance = supported.drawIndirectFirstInstance();
            multiDrawIndirect = supported.multiDrawIndirect();
            vertexStorageWrites = supported.vertexPipelineStoresAndAtomics();
            fragmentStorageWrites = supported.fragmentStoresAndAtomics();
            extendedStorageFormats = supported.shaderStorageImageExtendedFormats();
            blockCompression = supported.textureCompressionBC();
            maxSamplerAnisotropy = supported.samplerAnisotropy() ? limits.maxSamplerAnisotropy() : 1;
            wireframe = supported.fillModeNonSolid();
            largePoints = supported.largePoints();
            geometryShaders = supported.geometryShader();
            maxLineWidth = supported.wideLines() ? limits.lineWidthRange(1) : 1;
            setLimit(com.jme3.renderer.Limits.TextureAnisotropy, (long) maxSamplerAnisotropy);
            VkPhysicalDeviceFeatures enabled = VkPhysicalDeviceFeatures.calloc(stack)
                    .drawIndirectFirstInstance(indirectFirstInstance).multiDrawIndirect(multiDrawIndirect)
                    .vertexPipelineStoresAndAtomics(vertexStorageWrites).fragmentStoresAndAtomics(fragmentStorageWrites)
                    .textureCompressionBC(blockCompression)
                    .samplerAnisotropy(supported.samplerAnisotropy())
                    .fillModeNonSolid(wireframe).wideLines(supported.wideLines())
                    .largePoints(largePoints)
                    .geometryShader(geometryShaders)
                    .shaderTessellationAndGeometryPointSize(supported.shaderTessellationAndGeometryPointSize())
                    .shaderStorageImageExtendedFormats(supported.shaderStorageImageExtendedFormats());
            check(vkEnumerateDeviceExtensionProperties(physical, (ByteBuffer) null, count, null), "vkEnumerateDeviceExtensionProperties");
            Set<String> availableExtensions = new HashSet<>();
            // Extension tables can exceed the small per-thread native stack.
            try (VkExtensionProperties.Buffer extensions = VkExtensionProperties.calloc(count.get(0))) {
                check(vkEnumerateDeviceExtensionProperties(physical, (ByteBuffer) null, count, extensions), "vkEnumerateDeviceExtensionProperties");
                for (int i = 0; i < extensions.capacity(); i++) {
                    availableExtensions.add(extensions.get(i).extensionNameString());
                    if (org.lwjgl.vulkan.KHRDrawIndirectCount.VK_KHR_DRAW_INDIRECT_COUNT_EXTENSION_NAME.equals(extensions.get(i).extensionNameString())) {
                        indirectCount = indirectFirstInstance && multiDrawIndirect;
                    }
                    if (org.lwjgl.vulkan.KHRShaderDrawParameters.VK_KHR_SHADER_DRAW_PARAMETERS_EXTENSION_NAME.equals(extensions.get(i).extensionNameString())) {
                        shaderDrawParameters = true;
                    }
                    if (org.lwjgl.vulkan.EXTDepthClipControl.VK_EXT_DEPTH_CLIP_CONTROL_EXTENSION_NAME.equals(extensions.get(i).extensionNameString())) {
                        nativeClipDepth = properties2;
                    }
                }
            }
            VkPhysicalDeviceDepthClipControlFeaturesEXT clipFeatures = null;
            org.lwjgl.vulkan.VkPhysicalDeviceLineRasterizationFeaturesEXT lineFeatures = null;
            if (properties2 && availableExtensions.contains(org.lwjgl.vulkan.EXTLineRasterization.VK_EXT_LINE_RASTERIZATION_EXTENSION_NAME)) {
                lineFeatures = org.lwjgl.vulkan.VkPhysicalDeviceLineRasterizationFeaturesEXT.calloc(stack).sType$Default();
                VkPhysicalDeviceFeatures2 features = VkPhysicalDeviceFeatures2.calloc(stack).sType$Default().pNext(lineFeatures.address());
                org.lwjgl.vulkan.KHRGetPhysicalDeviceProperties2.vkGetPhysicalDeviceFeatures2KHR(physical, features);
                bresenhamLines = lineFeatures.bresenhamLines();
                lineFeatures.rectangularLines(false).smoothLines(false).stippledRectangularLines(false)
                        .stippledBresenhamLines(false).stippledSmoothLines(false);
            }
            depthResolve = properties2 && availableExtensions.containsAll(java.util.Arrays.asList(DEPTH_RESOLVE_EXTENSIONS));
            // Vulkan 1.0 needs maintenance2 for GL-compatible tessellation winding.
            boolean coreDomainOrigin = requestedApiVersion >= VK11.VK_API_VERSION_1_1;
            tessellationShaders = supported.tessellationShader()
                    && (coreDomainOrigin || availableExtensions.contains(MAINTENANCE_2));
            boolean enableMaintenance2 = tessellationShaders && !coreDomainOrigin && !depthResolve;
            enabled.tessellationShader(tessellationShaders);
            shaderPipelineStages = VulkanBarrierState.shaderStages(geometryShaders, tessellationShaders);
            if (tessellationShaders) {
                maxPatchVertices = limits.maxTessellationPatchSize();
                setLimit(com.jme3.renderer.Limits.ShaderStorageBufferObjectMaxTessControlBlocks, perStageDescriptors[2]);
                setLimit(com.jme3.renderer.Limits.ShaderStorageBufferObjectMaxTessEvaluationBlocks, perStageDescriptors[2]);
            }
            if (nativeClipDepth) {
                clipFeatures = VkPhysicalDeviceDepthClipControlFeaturesEXT.calloc(stack).sType$Default();
                VkPhysicalDeviceFeatures2 features = VkPhysicalDeviceFeatures2.calloc(stack).sType$Default().pNext(clipFeatures.address());
                org.lwjgl.vulkan.KHRGetPhysicalDeviceProperties2.vkGetPhysicalDeviceFeatures2KHR(physical, features);
                nativeClipDepth = clipFeatures.depthClipControl();
            }
            VkDeviceQueueCreateInfo.Buffer queueInfo = VulkanComputeQueue.requests(stack, family, computeFamily);
            VkDeviceCreateInfo deviceInfo = VkDeviceCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO).pQueueCreateInfos(queueInfo).pEnabledFeatures(enabled);
            if (nativeClipDepth) {
                deviceInfo.pNext(clipFeatures.address());
            }
            if (bresenhamLines) {
                lineFeatures.pNext(deviceInfo.pNext());
                deviceInfo.pNext(lineFeatures.address());
            }
            if (presentationSurface != 0 && !availableExtensions.contains(org.lwjgl.vulkan.KHRSwapchain.VK_KHR_SWAPCHAIN_EXTENSION_NAME)) {
                throw new UnsupportedOperationException("Selected GPU does not support VK_KHR_swapchain");
            }
            VulkanTextureTable.Support indexing = VulkanTextureTable.query(physical, requestedApiVersion,
                    properties2, availableExtensions, supported, limits, stack);
            if (indexing != null) {
                indexing.enable(deviceInfo, enabled, stack);
            }
            int extensionCount = (presentationSurface != 0 ? 1 : 0)
                    + (indexing != null && indexing.extension ? 1 : 0)
                    + (indexing != null && indexing.maintenance3 ? 1 : 0)
                    + (indirectCount ? 1 : 0) + (shaderDrawParameters ? 1 : 0) + (nativeClipDepth ? 1 : 0)
                    + (bresenhamLines ? 1 : 0) + (enableMaintenance2 ? 1 : 0)
                    + (depthResolve ? DEPTH_RESOLVE_EXTENSIONS.length : 0);
            if (extensionCount > 0) {
                PointerBuffer enabledExtensions = stack.mallocPointer(extensionCount);
                if (indexing != null && indexing.extension) {
                    enabledExtensions.put(stack.UTF8(EXTDescriptorIndexing.VK_EXT_DESCRIPTOR_INDEXING_EXTENSION_NAME));
                }
                if (indexing != null && indexing.maintenance3) {
                    enabledExtensions.put(stack.UTF8(VulkanTextureTable.MAINTENANCE3));
                }
                if (presentationSurface != 0) {
                    enabledExtensions.put(stack.UTF8(org.lwjgl.vulkan.KHRSwapchain.VK_KHR_SWAPCHAIN_EXTENSION_NAME));
                }
                if (indirectCount) {
                    enabledExtensions.put(stack.UTF8(org.lwjgl.vulkan.KHRDrawIndirectCount.VK_KHR_DRAW_INDIRECT_COUNT_EXTENSION_NAME));
                }
                if (shaderDrawParameters) {
                    enabledExtensions.put(stack.UTF8(org.lwjgl.vulkan.KHRShaderDrawParameters.VK_KHR_SHADER_DRAW_PARAMETERS_EXTENSION_NAME));
                }
                if (nativeClipDepth) {
                    enabledExtensions.put(stack.UTF8(org.lwjgl.vulkan.EXTDepthClipControl.VK_EXT_DEPTH_CLIP_CONTROL_EXTENSION_NAME));
                }
                if (depthResolve) {
                    for (String extension : DEPTH_RESOLVE_EXTENSIONS) {
                        enabledExtensions.put(stack.UTF8(extension));
                    }
                } else if (enableMaintenance2) {
                    enabledExtensions.put(stack.UTF8(MAINTENANCE_2));
                }
                if (bresenhamLines) {
                    enabledExtensions.put(stack.UTF8(org.lwjgl.vulkan.EXTLineRasterization.VK_EXT_LINE_RASTERIZATION_EXTENSION_NAME));
                }
                deviceInfo.ppEnabledExtensionNames(enabledExtensions.flip());
            }
            int result = vkCreateDevice(physical, deviceInfo, null, handle);
            if (computeFamily >= 0 && result == VK_ERROR_INITIALIZATION_FAILED) {
                computeFamily = -1;
                deviceInfo.pQueueCreateInfos(VulkanComputeQueue.requests(stack, family, computeFamily));
                result = vkCreateDevice(physical, deviceInfo, null, handle);
            }
            check(result, "vkCreateDevice");
            device = new VkDevice(handle.get(0), physical, deviceInfo);
            if (indexing != null) {
                textureTable = new VulkanTextureTable(device, indexing.capacity);
            }
            vkGetDeviceQueue(device, family, 0, handle);
            queue = new VkQueue(handle.get(0), device);
            if (computeFamily >= 0) {
                computeQueue = new VulkanComputeQueue(stack, device, family, computeFamily);
            }
            presentationFamily = family;
            createCommandSlots(family);
            if (recordingThreads > 0) {
                parallelRecorder = new VulkanParallelRecorder(device, family, commandSlots.length,
                        recordingThreads, recordingBatchDraws, Math.toIntExact(maxVertexBindings),
                        parallelPasses, recordingBatchPasses);
                parallelRecorder.setPrimaryContinuation(this::continueGrowingPass);
            }
        }
    }

    private void createCommandSlots(int family) {
        try (MemoryStack stack = deviceStack.push()) {
            LongBuffer value = stack.mallocLong(1);
            PointerBuffer pointer = stack.mallocPointer(1);
            for (int i = 0; i < commandSlots.length; i++) {
                CommandSlot slot = new CommandSlot();
                commandSlots[i] = slot;
                VkCommandPoolCreateInfo pool = VkCommandPoolCreateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO)
                        .queueFamilyIndex(family).flags(VK_COMMAND_POOL_CREATE_TRANSIENT_BIT);
                check(vkCreateCommandPool(device, pool, null, value), "vkCreateCommandPool");
                slot.pool = value.get(0);
                VkCommandBufferAllocateInfo allocate = VkCommandBufferAllocateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO).commandPool(slot.pool)
                        .level(VK_COMMAND_BUFFER_LEVEL_PRIMARY).commandBufferCount(1);
                check(vkAllocateCommandBuffers(device, allocate, pointer), "vkAllocateCommandBuffers");
                slot.commands = new VkCommandBuffer(pointer.get(0), device);
                slot.prefixes.add(slot.commands);
                VkFenceCreateInfo fence = VkFenceCreateInfo.calloc(stack).sType(VK_STRUCTURE_TYPE_FENCE_CREATE_INFO);
                check(vkCreateFence(device, fence, null, value), "vkCreateFence");
                slot.fence = value.get(0);
            }
        }
        commandQueue = new VulkanCommandQueue(new VulkanCommandQueue.NativeQueue() {
            @Override
            public void begin(int index) {
                CommandSlot slot = commandSlots[index];
                check(vkResetCommandPool(device, slot.pool, 0), "vkResetCommandPool");
                recordingSlot = index;
                recordingEpoch++;
                slot.orderedCommands.clear();
                slot.submission = null;
                slot.usedPrefixes = 0;
                slot.commands = null;
                beginPrimarySegment(slot);
                invalidateNativeGraphicsBindings();
            }

            @Override
            public void submit(int index) {
                CommandSlot slot = commandSlots[index];
                try (MemoryStack stack = deviceStack.push()) {
                    if (!parallelPasses || parallelRecorder == null) {
                        check(vkEndCommandBuffer(slot.commands), "vkEndCommandBuffer");
                        check(vkResetFences(device, slot.fence), "vkResetFences");
                        VkSubmitInfo submit = VkSubmitInfo.calloc(stack).sType(VK_STRUCTURE_TYPE_SUBMIT_INFO)
                                .pCommandBuffers(stack.pointers(slot.commands));
                        check(vkQueueSubmit(queue, submit, slot.fence), "vkQueueSubmit");
                        return;
                    }
                    finishParallelSegment();
                    finishPrimarySegment(slot);
                    if (submitOnWorker) {
                        check(vkResetFences(device, slot.fence), "vkResetFences");
                        // The slot and its list remain owned until both CPU submit
                        // and the GPU fence complete; begin() cannot recycle either.
                        slot.submission = parallelRecorder.submitOrdered(queue, slot.orderedCommands, slot.fence);
                        return;
                    }
                    PointerBuffer buffers = stack.mallocPointer(slot.orderedCommands.size());
                    for (Object entry : slot.orderedCommands) {
                        VkCommandBuffer buffer = entry instanceof VkCommandBuffer ? (VkCommandBuffer) entry
                                : (VkCommandBuffer) ((java.util.concurrent.CompletableFuture<?>) entry).join();
                        buffers.put(buffer);
                    }
                    if (parallelRecorder != null) {
                        parallelRecorder.collectCompletedPasses(true);
                    }
                    VkSubmitInfo submit = VkSubmitInfo.calloc(stack).sType(VK_STRUCTURE_TYPE_SUBMIT_INFO)
                            .pCommandBuffers(buffers.flip());
                    check(vkResetFences(device, slot.fence), "vkResetFences");
                    check(vkQueueSubmit(queue, submit, slot.fence), "vkQueueSubmit");
                }
            }

            @Override
            public boolean await(int index, long timeoutNanos) {
                CommandSlot slot = commandSlots[index];
                if (slot.submission != null) {
                    if (timeoutNanos == 0 && !slot.submission.isDone()) {
                        return false;
                    }
                    if (timeoutNanos > 0) {
                        long started = System.nanoTime();
                        try {
                            slot.submission.get(timeoutNanos, java.util.concurrent.TimeUnit.NANOSECONDS);
                        } catch (java.util.concurrent.TimeoutException pending) {
                            return false;
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            throw new IllegalStateException("Interrupted waiting for Vulkan submission", interrupted);
                        } catch (java.util.concurrent.ExecutionException failed) {
                            throw new IllegalStateException("Vulkan worker submission failed", failed.getCause());
                        }
                        timeoutNanos = Math.max(0, timeoutNanos - (System.nanoTime() - started));
                    } else {
                        slot.submission.join();
                    }
                }
                long fence = slot.fence;
                int result = timeoutNanos == 0 ? vkGetFenceStatus(device, fence)
                        : vkWaitForFences(device, fence, true, timeoutNanos);
                if (result == VK_NOT_READY || result == VK_TIMEOUT) {
                    return false;
                }
                check(result, "Vulkan submission fence");
                return true;
            }
        }, commandSlots.length, 256);
    }

    private void populateLegacyLimits(VkPhysicalDeviceLimits limits) {
        for (com.jme3.renderer.Limits limit : com.jme3.renderer.Limits.values()) {
            legacyLimits.put(limit, 0);
        }
        setLimit(com.jme3.renderer.Limits.VertexAttributes, maxVertexAttributes);
        setLimit(com.jme3.renderer.Limits.VertexTextureUnits, Math.min(32, perStageDescriptors[0]));
        setLimit(com.jme3.renderer.Limits.FragmentTextureUnits, Math.min(32, perStageDescriptors[0]));
        setLimit(com.jme3.renderer.Limits.VertexUniformVectors, maxUniformRange / 16);
        setLimit(com.jme3.renderer.Limits.FragmentUniformVectors, maxUniformRange / 16);
        setLimit(com.jme3.renderer.Limits.TextureSize, limits.maxImageDimension2D());
        setLimit(com.jme3.renderer.Limits.CubemapSize, limits.maxImageDimensionCube());
        setLimit(com.jme3.renderer.Limits.RenderBufferSize, Math.min(limits.maxImageDimension2D(),
                Math.min(limits.maxFramebufferWidth(), limits.maxFramebufferHeight())));
        setLimit(com.jme3.renderer.Limits.FrameBufferAttachments, maxColorAttachments);
        setLimit(com.jme3.renderer.Limits.FrameBufferMrtAttachments, maxColorAttachments);
        setLimit(com.jme3.renderer.Limits.FrameBufferSamples, Integer.highestOneBit(
                limits.framebufferColorSampleCounts() & limits.framebufferDepthSampleCounts()));
        setLimit(com.jme3.renderer.Limits.ColorTextureSamples, Integer.highestOneBit(limits.sampledImageColorSampleCounts()));
        setLimit(com.jme3.renderer.Limits.DepthTextureSamples, Integer.highestOneBit(limits.sampledImageDepthSampleCounts()));
        setLimit(com.jme3.renderer.Limits.TextureAnisotropy, 1);
        setLimit(com.jme3.renderer.Limits.UniformBufferObjectMaxBlockSize, maxUniformRange);
        setLimit(com.jme3.renderer.Limits.UniformBufferObjectMaxVertexBlocks, Math.max(0, perStageDescriptors[1] - 1));
        setLimit(com.jme3.renderer.Limits.UniformBufferObjectMaxFragmentBlocks, Math.max(0, perStageDescriptors[1] - 1));
        setLimit(com.jme3.renderer.Limits.ShaderStorageBufferObjectMaxBlockSize, maxStorageRange);
        setLimit(com.jme3.renderer.Limits.ShaderStorageBufferObjectMaxVertexBlocks, perStageDescriptors[2]);
        setLimit(com.jme3.renderer.Limits.ShaderStorageBufferObjectMaxFragmentBlocks, perStageDescriptors[2]);
        setLimit(com.jme3.renderer.Limits.ShaderStorageBufferObjectMaxComputeBlocks, perStageDescriptors[2]);
        setLimit(com.jme3.renderer.Limits.ShaderStorageBufferObjectMaxCombineBlocks, perSetDescriptors[2]);
    }

    private void setLimit(com.jme3.renderer.Limits limit, long value) {
        legacyLimits.put(limit, (int) Math.min(Integer.MAX_VALUE, value));
    }

    java.util.EnumMap<com.jme3.renderer.Limits, Integer> legacyLimits() {
        return legacyLimits.clone();
    }

    float maxLineWidth() {
        return maxLineWidth;
    }

    private void createSharedObjects() {
        try (MemoryStack stack = deviceStack.push()) {
            LongBuffer value = stack.mallocLong(1);
            renderPass(new VulkanAttachmentLayout(new Image.Format[]{Image.Format.RGBA8}, null), true);
            VkDescriptorSetLayoutBinding.Buffer binding = VkDescriptorSetLayoutBinding.calloc(1, stack);
            binding.get(0).binding(0).descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(1).stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT);
            VkDescriptorSetLayoutCreateInfo layout = VkDescriptorSetLayoutCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO).pBindings(binding);
            check(vkCreateDescriptorSetLayout(device, layout, null, value), "vkCreateDescriptorSetLayout");
            setLayout = value.get(0);
            singleTextureLayout.setLayout = setLayout;
            singleTextureLayout.descriptorCounts[0] = 1;
            VkPipelineLayoutCreateInfo pipelineInfo = VkPipelineLayoutCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO).pSetLayouts(stack.longs(setLayout));
            check(vkCreatePipelineLayout(device, pipelineInfo, null, value), "vkCreatePipelineLayout");
            pipelineLayout = value.get(0);
        }
    }

    private static int depthFormat(Image.Format format) {
        switch (format) {
            case Depth16:
                return VK_FORMAT_D16_UNORM;
            case Depth:
            case Depth24:
                return VK_FORMAT_X8_D24_UNORM_PACK32;
            case Depth32F:
                return VK_FORMAT_D32_SFLOAT;
            case Depth24Stencil8:
                return VK_FORMAT_D24_UNORM_S8_UINT;
            default:
                throw new UnsupportedOperationException("Unsupported Vulkan depth format " + format);
        }
    }

    private long renderPass(VulkanAttachmentLayout layout, boolean clear) {
        return (clear ? renderPasses : preservedRenderPasses).computeIfAbsent(layout,
                key -> createRenderPass(key, clear));
    }

    private long createRenderPass(VulkanAttachmentLayout layout, boolean clear) {
        Image.Format depth = layout.depth;
        int colorCount = layout.colors.length;
        if (colorCount > maxColorAttachments) {
            throw new UnsupportedOperationException("Color attachment count exceeds the Vulkan device limit");
        }
        try (MemoryStack stack = deviceStack.push()) {
            if (depth != null) {
                VkFormatProperties properties = VkFormatProperties.calloc(stack);
                vkGetPhysicalDeviceFormatProperties(physical, depthFormat(depth), properties);
                if ((properties.optimalTilingFeatures() & VK_FORMAT_FEATURE_DEPTH_STENCIL_ATTACHMENT_BIT) == 0) {
                    throw new UnsupportedOperationException("Device does not support depth attachment " + depth);
                }
            }
            VkAttachmentDescription.Buffer attachments = VkAttachmentDescription.calloc(colorCount + (depth == null ? 0 : 1), stack);
            VkAttachmentReference.Buffer color = VkAttachmentReference.calloc(colorCount, stack);
            for (int i = 0; i < colorCount; i++) {
                int format = layout.attachmentFormat(i);
                VkFormatProperties properties = VkFormatProperties.calloc(stack);
                vkGetPhysicalDeviceFormatProperties(physical, format, properties);
                if ((properties.optimalTilingFeatures() & VK_FORMAT_FEATURE_COLOR_ATTACHMENT_BIT) == 0) {
                    throw new UnsupportedOperationException("Device does not support color attachment " + layout.colors[i]);
                }
                attachments.get(i).format(format).samples(layout.samples)
                        .loadOp(clear ? VK_ATTACHMENT_LOAD_OP_CLEAR : VK_ATTACHMENT_LOAD_OP_LOAD).storeOp(VK_ATTACHMENT_STORE_OP_STORE)
                        .stencilLoadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE).stencilStoreOp(VK_ATTACHMENT_STORE_OP_DONT_CARE)
                        .initialLayout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL).finalLayout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
                color.get(i).attachment(i).layout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
            }
            if (depth != null) {
                attachments.get(colorCount).format(depthFormat(depth)).samples(layout.samples)
                        .loadOp(clear ? VK_ATTACHMENT_LOAD_OP_CLEAR : VK_ATTACHMENT_LOAD_OP_LOAD).storeOp(VK_ATTACHMENT_STORE_OP_STORE)
                        .stencilLoadOp(clear ? VK_ATTACHMENT_LOAD_OP_CLEAR : VK_ATTACHMENT_LOAD_OP_LOAD).stencilStoreOp(VK_ATTACHMENT_STORE_OP_STORE)
                        .initialLayout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL)
                        .finalLayout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL);
            }
            VkSubpassDescription.Buffer subpass = VkSubpassDescription.calloc(1, stack);
            subpass.get(0).pipelineBindPoint(VK_PIPELINE_BIND_POINT_GRAPHICS).colorAttachmentCount(colorCount).pColorAttachments(color);
            if (depth != null) {
                subpass.get(0).pDepthStencilAttachment(VkAttachmentReference.calloc(stack).attachment(colorCount)
                        .layout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL));
            }
            int stages = VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT
                    | VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT | VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT;
            int access = VK_ACCESS_COLOR_ATTACHMENT_READ_BIT | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT
                    | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT;
            VkSubpassDependency.Buffer dependency = VkSubpassDependency.calloc(1, stack);
            dependency.get(0).srcSubpass(VK_SUBPASS_EXTERNAL).dstSubpass(0)
                    .srcStageMask(stages).dstStageMask(stages).srcAccessMask(access).dstAccessMask(access);
            VkRenderPassCreateInfo info = VkRenderPassCreateInfo.calloc(stack).sType(VK_STRUCTURE_TYPE_RENDER_PASS_CREATE_INFO)
                    .pAttachments(attachments).pSubpasses(subpass).pDependencies(dependency);
            LongBuffer value = stack.mallocLong(1);
            check(vkCreateRenderPass(device, info, null, value), "vkCreateRenderPass");
            return value.get(0);
        }
    }

    /** Returns the selected physical device name for diagnostics. */
    public String RGIGetDeviceName() {
        return deviceName;
    }

    /**
     * Device-thread diagnostic snapshot: worker batches published, local tails,
     * worker batches recorded, and workers used. These are CPU recording counters,
     * not GPU completion, presented frames or FPS. Does not wait for workers.
     *
     * <pre>{@code
     * // 第一步：以 -Djme.vulkan.preparedDrawDiagnostics=true 启动独立诊断进程，提交若干 Pass。
     * // 第二步：在设备线程读取统计，确认原生工作线程实际执行了批次。
     * long[] counts = driver.RGIGetRecordingStatistics();
     * System.out.println("recorded=" + counts[2] + ", workers=" + counts[3]);
     * // 第三步：与关闭开关的同场景做像素和帧率对照；统计不代表验收通过。
     * }</pre>
     * @return four counters, all zero when diagnostics or parallel recording are disabled
     */
    public long[] RGIGetRecordingStatistics() {
        checkThread();
        return parallelRecorder == null ? new long[4] : parallelRecorder.statistics();
    }

    @Override
    public boolean RGISupportsResourceCommands() {
        return !closed && device != null;
    }

    private void checkThread() {
        if (Thread.currentThread() != thread || closed) {
            throw new IllegalStateException("VulkanDrv is closed or called from another thread");
        }
    }

    @Override
    public RGIPSOManager RGIGetPSOManager() {
        checkThread();
        return psoService == null ? null : psoService.manager;
    }

    static boolean isPSORetired(RGIResource resource) {
        return ((Handle) resource).retired
                || (resource instanceof Pipeline && ((Pipeline) resource).program.retired);
    }

    void checkPSOPreload() {
        outsidePass();
    }

    // Only unclaimed preload handles are eligible. They have never been recorded.
    void discardUnusedPSO(RGIResource resource) {
        Handle handle = own(resource, Handle.class);
        if (resources.remove(handle)) {
            invalidateHandle(handle);
            freeHandle(handle);
        }
    }

    private void outsidePass() {
        checkThread();
        commandQueue.checkHealthy();
        if (legacyAdapter != null) {
            legacyAdapter.flushDeferredClear();
        }
        if (target != null) {
            throw new IllegalStateException("End the RGI resource pass first");
        }
    }

    private void pass() {
        checkThread();
        commandQueue.checkHealthy();
        if (target == null) {
            throw new IllegalStateException("Begin an RGI resource pass first");
        }
    }

    private void track(Handle resource) {
        resource.owner = resourceOwner;
        resources.add(resource);
    }

    private <T extends Handle> T own(RGIResource resource, Class<T> type) {
        checkThread();
        if (!type.isInstance(resource) || ((Handle) resource).owner != resourceOwner || ((Handle) resource).retired) {
            throw new IllegalArgumentException("Resource is destroyed or belongs to another driver");
        }
        return type.cast(resource);
    }

    private int memoryType(int bits, int properties, MemoryStack stack) {
        VkPhysicalDeviceMemoryProperties memory = VkPhysicalDeviceMemoryProperties.calloc(stack);
        vkGetPhysicalDeviceMemoryProperties(physical, memory);
        for (int i = 0; i < memory.memoryTypeCount(); i++) {
            if ((bits & (1 << i)) != 0 && (memory.memoryTypes(i).propertyFlags() & properties) == properties) {
                return i;
            }
        }
        throw new UnsupportedOperationException("Required Vulkan memory type is unavailable");
    }

    private Buffer allocateBuffer(int size, int usage) {
        Buffer result = new Buffer();
        result.size = size;
        result.nativeUsage = usage;
        try (MemoryStack stack = deviceStack.push()) {
            LongBuffer value = stack.mallocLong(1);
            VkBufferCreateInfo info = VkBufferCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO).size(size).usage(usage)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE);
            check(vkCreateBuffer(device, info, null, value), "vkCreateBuffer");
            result.buffer = value.get(0);
            VkMemoryRequirements requirements = VkMemoryRequirements.calloc(stack);
            vkGetBufferMemoryRequirements(device, result.buffer, requirements);
            VkPhysicalDeviceMemoryProperties memory = VkPhysicalDeviceMemoryProperties.calloc(stack);
            vkGetPhysicalDeviceMemoryProperties(physical, memory);
            int[] flags = new int[memory.memoryTypeCount()];
            for (int i = 0; i < flags.length; i++) {
                flags[i] = memory.memoryTypes(i).propertyFlags();
            }
            int compatible = requirements.memoryTypeBits();
            VkMemoryAllocateInfo allocate = VkMemoryAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO).allocationSize(requirements.size());
            int status = VK_ERROR_OUT_OF_DEVICE_MEMORY;
            while (compatible != 0) {
                int type = VulkanMemoryTypes.selectBuffer(compatible, flags, usage, target == null);
                if (type < 0) {
                    break;
                }
                allocate.memoryTypeIndex(type);
                status = vkAllocateMemory(device, allocate, null, value);
                if (status != VK_ERROR_OUT_OF_DEVICE_MEMORY) {
                    break;
                }
                // A small host-visible device heap may fill before system memory.
                compatible &= ~(1 << type);
            }
            check(status, "vkAllocateMemory(buffer)");
            result.memory = value.get(0);
            result.requiresTransfer = !VulkanMemoryTypes.canWriteDirectly(flags[allocate.memoryTypeIndex()]);
            result.allocationBytes = requirements.size();
            check(vkBindBufferMemory(device, result.buffer, result.memory, 0), "vkBindBufferMemory");
            return result;
        } catch (RuntimeException failure) {
            freeBuffer(result);
            throw failure;
        }
    }

    private void write(Buffer buffer, long offset, ByteBuffer source) {
        if (source == null || !source.isDirect() || offset < 0
                || offset > buffer.size - (long) source.remaining()) {
            throw new IllegalArgumentException("Buffer update exceeds allocation");
        }
        if (buffer.mapped != 0) {
            MemoryUtil.memCopy(MemoryUtil.memAddress(source), buffer.mapped + offset, source.remaining());
            return;
        }
        try (MemoryStack stack = deviceStack.push()) {
            PointerBuffer mapped = stack.mallocPointer(1);
            check(vkMapMemory(device, buffer.memory, 0, buffer.size, 0, mapped), "vkMapMemory");
            try {
                MemoryUtil.memByteBuffer(mapped.get(0) + offset, source.remaining()).put(source.duplicate());
            } finally {
                vkUnmapMemory(device, buffer.memory);
            }
        }
    }

    private Buffer parameterBuffer(int requiredBytes) {
        Buffer buffer = allocateBuffer(requiredBytes, VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT);
        try (MemoryStack stack = deviceStack.push()) {
            PointerBuffer mapped = stack.mallocPointer(1);
            check(vkMapMemory(device, buffer.memory, 0, buffer.size, 0, mapped), "vkMapMemory(parameters)");
            buffer.mapped = mapped.get(0);
            return buffer;
        } catch (RuntimeException | Error failure) {
            freeBuffer(buffer);
            throw failure;
        }
    }

    private Buffer uploadBuffer(int requiredBytes) {
        int capacity = requiredBytes <= 1 << 30 ? VulkanParameterPool.capacityFor(requiredBytes) : requiredBytes;
        Buffer buffer = uploadPool.take(capacity);
        if (buffer != null) {
            buffer.retired = false;
            return buffer;
        }
        buffer = allocateBuffer(capacity, VK_BUFFER_USAGE_TRANSFER_SRC_BIT);
        buffer.staging = true;
        try (MemoryStack stack = deviceStack.push()) {
            PointerBuffer mapped = stack.mallocPointer(1);
            check(vkMapMemory(device, buffer.memory, 0, buffer.size, 0, mapped), "vkMapMemory(upload)");
            buffer.mapped = mapped.get(0);
            return buffer;
        } catch (RuntimeException | Error failure) {
            freeBuffer(buffer);
            throw failure;
        }
    }

    @Override
    public RGIBuffer RGICreateBufferResource(RGIBuffer.Descriptor descriptor, ByteBuffer data) {
        checkThread();
        if (data != null && (!data.isDirect() || data.remaining() > descriptor.byteSize)) {
            throw new IllegalArgumentException("Initial data exceeds buffer allocation");
        }
        int usage;
        switch (descriptor.usage) {
            case VERTEX:
                usage = VK_BUFFER_USAGE_VERTEX_BUFFER_BIT;
                break;
            case INDEX:
                usage = VK_BUFFER_USAGE_INDEX_BUFFER_BIT;
                break;
            case UNIFORM:
                usage = VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT;
                break;
            case STORAGE:
                usage = VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT;
                break;
            default:
                throw new UnsupportedOperationException("Unsupported Vulkan buffer usage");
        }
        Buffer buffer = allocateBuffer(descriptor.byteSize,
                usage | VK_BUFFER_USAGE_TRANSFER_DST_BIT | VK_BUFFER_USAGE_TRANSFER_SRC_BIT);
        buffer.usage = descriptor.usage;
        return initializeBuffer(buffer, data, false);
    }

    private Buffer initializeBuffer(Buffer buffer, ByteBuffer data, boolean cacheContents) {
        track(buffer);
        try {
            if (cacheContents && buffer.size <= BUFFER_CONTENT_LIMIT
                    && bufferContentBytes <= BUFFER_CONTENT_BUDGET - buffer.size) {
                buffer.contents = new VulkanBufferContents(buffer.size);
                bufferContentBytes += buffer.size;
            }
            if (data == null || !data.hasRemaining()) {
                return buffer;
            }
            if (buffer.requiresTransfer) {
                outsidePass();
                updateBuffer(buffer, 0, data, true);
            } else {
                write(buffer, 0, data);
                if (buffer.contents != null) {
                    buffer.contents.remember(0, data);
                }
            }
            return buffer;
        } catch (RuntimeException | Error failure) {
            if (buffer.requiresTransfer) {
                // A transfer may already reference the destination.
                releaseTemporary(buffer, failure);
            } else {
                // A failed host write can be discarded even inside a render pass.
                resources.remove(buffer);
                freeBuffer(buffer);
            }
            throw failure;
        }
    }

    @Override
    public long RGIGetBufferOffsetAlignment(RGIBuffer.Descriptor.Usage usage) {
        checkThread();
        if (usage == RGIBuffer.Descriptor.Usage.UNIFORM) {
            return uniformAlignment;
        }
        if (usage == RGIBuffer.Descriptor.Usage.STORAGE) {
            return storageAlignment;
        }
        throw new IllegalArgumentException("Expected UNIFORM or STORAGE buffer usage");
    }

    RGIBuffer createLegacyBuffer(ByteBuffer data, int capacity) {
        outsidePass();
        if (data == null || !data.isDirect() || !data.hasRemaining() || capacity < data.remaining()) {
            throw new IllegalArgumentException("Legacy shader storage requires nonempty direct data");
        }
        Buffer buffer = allocateBuffer(capacity, VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT
                | VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT
                | VK_BUFFER_USAGE_VERTEX_BUFFER_BIT | VK_BUFFER_USAGE_INDEX_BUFFER_BIT
                | VK_BUFFER_USAGE_TRANSFER_DST_BIT | VK_BUFFER_USAGE_TRANSFER_SRC_BIT);
        return initializeBuffer(buffer, data, true);
    }

    /** A no-op CPU upload need not end the adapter's current render pass. */
    boolean legacyBufferContentsMatch(RGIBuffer resource, long offset, ByteBuffer source) {
        checkThread();
        Buffer buffer = own(resource, Buffer.class);
        return source != null && source.isDirect() && offset >= 0
                && offset <= buffer.size - (long) source.remaining()
                && buffer.contents != null && buffer.contents.matches(offset, source);
    }

    /** Copy a snapshot now; normal frame submission advances its nonblocking ticket. */
    com.jme3.renderer.BufferReadback requestBufferReadback(java.util.function.Supplier<RGIBuffer> resource,
            long offset, int size) {
        Buffer source = own(resource.get(), Buffer.class);
        outsidePass();
        if (offset < 0 || size <= 0 || offset > source.size - (long) size) {
            throw new IllegalArgumentException("Buffer snapshot exceeds allocation");
        }
        Buffer snapshot = allocateBuffer(size, VK_BUFFER_USAGE_TRANSFER_DST_BIT);
        track(snapshot);
        try {
            long[] prefix = {recordSnapshot(source, snapshot, offset, size)};
            return new VulkanBufferReadback(size, () -> !closed && commandQueue.isHealthy(),
                    () -> commandQueue.isPrefixComplete(prefix[0]),
                    destination -> copyCompletedBuffer(snapshot, destination), () -> retireBufferSnapshot(snapshot),
                    () -> prefix[0] = recordSnapshot(own(resource.get(), Buffer.class), snapshot, offset, size));
        } catch (RuntimeException | Error failure) {
            releaseTemporary(snapshot, failure);
            throw failure;
        }
    }

    private long recordSnapshot(Buffer source, Buffer snapshot, long offset, int size) {
        outsidePass();
        if (offset > source.size - (long) size) {
            throw new IllegalArgumentException("Buffer snapshot exceeds resized allocation");
        }
        try (MemoryStack stack = deviceStack.push()) {
            record();
            VkBufferMemoryBarrier.Buffer before = VkBufferMemoryBarrier.calloc(1, stack);
            before.get(0).sType(VK_STRUCTURE_TYPE_BUFFER_MEMORY_BARRIER)
                    .srcAccessMask(VK_ACCESS_MEMORY_WRITE_BIT).dstAccessMask(VK_ACCESS_TRANSFER_READ_BIT)
                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .buffer(source.buffer).offset(offset).size(size);
            vkCmdPipelineBarrier(commands, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT,
                    0, null, before, null);
            VkBufferCopy.Buffer region = VkBufferCopy.calloc(1, stack);
            region.get(0).srcOffset(offset).dstOffset(0).size(size);
            vkCmdCopyBuffer(commands, source.buffer, snapshot.buffer, region);
            VkBufferMemoryBarrier.Buffer after = VkBufferMemoryBarrier.calloc(2, stack);
            after.get(0).sType(VK_STRUCTURE_TYPE_BUFFER_MEMORY_BARRIER)
                    .srcAccessMask(VK_ACCESS_TRANSFER_READ_BIT)
                    .dstAccessMask(VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT)
                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .buffer(source.buffer).offset(offset).size(size);
            after.get(1).sType(VK_STRUCTURE_TYPE_BUFFER_MEMORY_BARRIER)
                    .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).dstAccessMask(VK_ACCESS_HOST_READ_BIT)
                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .buffer(snapshot.buffer).offset(0).size(size);
            vkCmdPipelineBarrier(commands, VK_PIPELINE_STAGE_TRANSFER_BIT,
                    VK_PIPELINE_STAGE_ALL_COMMANDS_BIT | VK_PIPELINE_STAGE_HOST_BIT, 0, null, after, null);
            return commandQueue.currentPrefix();
        }
    }

    private void retireBufferSnapshot(Buffer snapshot) {
        checkThread();
        invalidateHandle(snapshot);
        commandQueue.releaseAfterCurrentCommands(() -> {
            freeBuffer(snapshot);
            resources.remove(snapshot);
        });
    }

    private void copyCompletedBuffer(Buffer source, ByteBuffer destination) {
        try (MemoryStack stack = deviceStack.push()) {
            PointerBuffer mapped = stack.mallocPointer(1);
            check(vkMapMemory(device, source.memory, 0, source.size, 0, mapped), "vkMapMemory(snapshot)");
            try {
                destination.put(MemoryUtil.memByteBuffer(mapped.get(0), destination.remaining()));
            } finally {
                vkUnmapMemory(device, source.memory);
            }
        }
    }

    void readBuffer(RGIBuffer resource, long offset, ByteBuffer destination) {
        outsidePass();
        Buffer buffer = own(resource, Buffer.class);
        if (destination == null || !destination.isDirect() || destination.isReadOnly()
                || offset < 0 || offset > buffer.size - (long) destination.remaining()) {
            throw new IllegalArgumentException("Buffer readback exceeds allocation or is not writable/direct");
        }
        if (!destination.hasRemaining()) {
            return;
        }
        if (buffer.requiresTransfer) {
            try (com.jme3.renderer.BufferReadback snapshot =
                    requestBufferReadback(() -> buffer, offset, destination.remaining())) {
                RGIWaitResourceCommands();
                snapshot.read(destination);
            }
            return;
        }
        try (MemoryStack stack = deviceStack.push()) {
            record();
            VkBufferMemoryBarrier.Buffer barrier = VkBufferMemoryBarrier.calloc(1, stack);
            barrier.get(0).sType(VK_STRUCTURE_TYPE_BUFFER_MEMORY_BARRIER)
                    .srcAccessMask(VK_ACCESS_MEMORY_WRITE_BIT).dstAccessMask(VK_ACCESS_HOST_READ_BIT)
                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .buffer(buffer.buffer).offset(offset).size(destination.remaining());
            vkCmdPipelineBarrier(commands, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_PIPELINE_STAGE_HOST_BIT,
                    0, null, barrier, null);
            RGIWaitResourceCommands();
            PointerBuffer mapped = stack.mallocPointer(1);
            check(vkMapMemory(device, buffer.memory, 0, buffer.size, 0, mapped), "vkMapMemory(buffer readback)");
            try {
                destination.duplicate().put(MemoryUtil.memByteBuffer(mapped.get(0) + offset, destination.remaining()));
            } finally {
                vkUnmapMemory(device, buffer.memory);
            }
        }
    }

    @Override
    public void RGIUpdateBufferResource(RGIBuffer resource, long offset, ByteBuffer data) {
        outsidePass();
        Buffer buffer = own(resource, Buffer.class);
        if (data == null || !data.isDirect() || offset < 0
                || offset > buffer.size - (long) data.remaining()) {
            throw new IllegalArgumentException("Buffer update exceeds allocation or is not direct");
        }
        updateBuffer(buffer, offset, data, false);
    }

    private void updateBuffer(Buffer buffer, long offset, ByteBuffer data, boolean initialUpload) {
        int size = data.remaining();
        if (size == 0) {
            return;
        }
        if (parallelPasses && parallelRecorder != null && size <= 4096 && ((offset | size) & 3) == 0) {
            if (!parallelRecorder.canAppendUpdate(size)) {
                finishParallelSegment();
            }
            prepareParallelSegment();
            parallelRecorder.updateBuffer(buffer.buffer, offset, data);
            if (buffer.contents != null) {
                buffer.contents.remember(offset, data);
            }
            return;
        }
        Buffer upload = null;
        Throwable failure = null;
        try (MemoryStack stack = deviceStack.push()) {
            record();
            bufferTransferBarrier(buffer, offset, size, true, stack);
            if (size <= 4096 && ((offset | size) & 3) == 0) {
                // Vulkan copies the source into command storage during recording.
                vkCmdUpdateBuffer(commands, buffer.buffer, offset, data);
            } else {
                // Keep one-time bulk uploads from filling the pool used for recurring updates.
                upload = initialUpload ? allocateBuffer(size, VK_BUFFER_USAGE_TRANSFER_SRC_BIT) : uploadBuffer(size);
                track(upload);
                write(upload, 0, data);
                VkBufferCopy.Buffer region = VkBufferCopy.calloc(1, stack);
                region.get(0).dstOffset(offset).size(size);
                vkCmdCopyBuffer(commands, upload.buffer, buffer.buffer, region);
            }
            bufferTransferBarrier(buffer, offset, size, false, stack);
            if (buffer.contents != null) {
                buffer.contents.remember(offset, data);
            }
        } catch (RuntimeException | Error problem) {
            failure = problem;
            throw problem;
        } finally {
            if (upload != null) {
                releaseTemporary(upload, failure);
            }
        }
    }

    private void bufferTransferBarrier(Buffer buffer, long offset, int size, boolean before, MemoryStack stack) {
        int allAccess = VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT;
        VkBufferMemoryBarrier.Buffer barrier = VkBufferMemoryBarrier.calloc(1, stack);
        barrier.get(0).sType(VK_STRUCTURE_TYPE_BUFFER_MEMORY_BARRIER)
                .srcAccessMask(before ? allAccess : VK_ACCESS_TRANSFER_WRITE_BIT)
                .dstAccessMask(before ? VK_ACCESS_TRANSFER_WRITE_BIT : allAccess)
                .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                .buffer(buffer.buffer).offset(offset).size(size);
        vkCmdPipelineBarrier(commands, before ? VK_PIPELINE_STAGE_ALL_COMMANDS_BIT : VK_PIPELINE_STAGE_TRANSFER_BIT,
                before ? VK_PIPELINE_STAGE_TRANSFER_BIT : VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, 0, null, barrier, null);
    }

    private void allocateImage(ImageResource image, int width, int height, int usage) {
        if (!blockCompression && image.format >= VK_FORMAT_BC1_RGB_UNORM_BLOCK && image.format <= VK_FORMAT_BC7_SRGB_BLOCK) {
            throw new UnsupportedOperationException("Device does not support BC texture compression");
        }
        image.width = width;
        image.height = height;
        // A mutable main attachment also needs an sRGB view. Storage access
        // cannot be added implicitly because that view may not support it.
        if (!image.srgbWriteControl && image.samples == 1 && image.aspect == VK_IMAGE_ASPECT_COLOR_BIT) {
            try (MemoryStack stack = deviceStack.push()) {
                VkFormatProperties properties = VkFormatProperties.calloc(stack);
                vkGetPhysicalDeviceFormatProperties(physical, image.format, properties);
                if ((properties.optimalTilingFeatures() & VK_FORMAT_FEATURE_STORAGE_IMAGE_BIT) != 0) {
                    usage |= VK_IMAGE_USAGE_STORAGE_BIT;
                }
            }
        }
        image.usage = usage;
        try (MemoryStack stack = deviceStack.push()) {
            int flags = image.viewType == VK_IMAGE_VIEW_TYPE_CUBE ? VK_IMAGE_CREATE_CUBE_COMPATIBLE_BIT : 0;
            if (image.srgbWriteControl) {
                flags |= VK_IMAGE_CREATE_MUTABLE_FORMAT_BIT;
            }
            int imageType = image.viewType == VK_IMAGE_VIEW_TYPE_3D ? VK_IMAGE_TYPE_3D : VK_IMAGE_TYPE_2D;
            VkImageFormatProperties support = VkImageFormatProperties.calloc(stack);
            int status = vkGetPhysicalDeviceImageFormatProperties(physical, image.format, imageType,
                    VK_IMAGE_TILING_OPTIMAL, usage, flags, support);
            if (status == VK_ERROR_FORMAT_NOT_SUPPORTED) {
                throw new UnsupportedOperationException("Unsupported Vulkan image format/usage combination");
            }
            check(status, "vkGetPhysicalDeviceImageFormatProperties");
            if (Integer.bitCount(image.samples) != 1 || (support.sampleCounts() & image.samples) == 0
                    || image.samples > 1 && (image.levels != 1 || image.viewType != VK_IMAGE_VIEW_TYPE_2D)) {
                throw new UnsupportedOperationException("Unsupported image sample count or multisample view");
            }
            if (width < 1 || height < 1 || width > support.maxExtent().width() || height > support.maxExtent().height()
                    || image.depthExtent < 1 || image.depthExtent > support.maxExtent().depth()
                    || image.levels < 1 || image.levels > support.maxMipLevels() || image.layers < 1 || image.layers > support.maxArrayLayers()) {
                throw new IllegalArgumentException("Image dimensions, levels or layers exceed device limits");
            }
            LongBuffer value = stack.mallocLong(1);
            VkImageCreateInfo info = VkImageCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO).imageType(imageType)
                    .format(image.format).mipLevels(image.levels).arrayLayers(image.layers)
                    .flags(flags)
                    .samples(image.samples).tiling(VK_IMAGE_TILING_OPTIMAL)
                    .usage(usage).sharingMode(VK_SHARING_MODE_EXCLUSIVE).initialLayout(VK_IMAGE_LAYOUT_UNDEFINED);
            info.extent().set(width, height, image.depthExtent);
            check(vkCreateImage(device, info, null, value), "vkCreateImage");
            image.image = value.get(0);
            VkMemoryRequirements requirements = VkMemoryRequirements.calloc(stack);
            vkGetImageMemoryRequirements(device, image.image, requirements);
            VkMemoryAllocateInfo allocate = VkMemoryAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO).allocationSize(requirements.size())
                    .memoryTypeIndex(memoryType(requirements.memoryTypeBits(), VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT, stack));
            check(vkAllocateMemory(device, allocate, null, value), "vkAllocateMemory(image)");
            image.memory = value.get(0);
            check(vkBindImageMemory(device, image.image, image.memory, 0), "vkBindImageMemory");
            VkImageViewCreateInfo view = VkImageViewCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO).image(image.image)
                    .viewType(image.viewType).format(image.format);
            view.subresourceRange().aspectMask(image.aspect).levelCount(image.levels).layerCount(image.layers);
            if (image.luminance) {
                // Sampling a legacy luminance attachment replicates red; the
                // framebuffer gets a separate identity view as Vulkan requires.
                view.components().r(VK_COMPONENT_SWIZZLE_R).g(VK_COMPONENT_SWIZZLE_R)
                        .b(VK_COMPONENT_SWIZZLE_R).a(VK_COMPONENT_SWIZZLE_ONE);
            } else if (image.opaqueAlpha) {
                view.components().a(VK_COMPONENT_SWIZZLE_ONE);
            }
            check(vkCreateImageView(device, view, null, value), "vkCreateImageView");
            image.view = value.get(0);
        }
    }

    private void record() {
        if (parallelPasses && parallelRecorder != null) {
            finishParallelSegment();
        }
        CommandSlot slot = commandSlots[commandQueue.begin()];
        if (slot.commands == null) {
            beginPrimarySegment(slot);
        }
        commands = slot.commands;
    }

    private void prepareParallelSegment() {
        CommandSlot slot = commandSlots[commandQueue.begin()];
        finishPrimarySegment(slot);
        try {
            parallelRecorder.segment(recordingSlot, recordingEpoch);
        } catch (RuntimeException | Error failure) {
            commandQueue.fail(failure);
            throw failure;
        }
    }

    private void finishParallelSegment() {
        java.util.concurrent.CompletableFuture<VkCommandBuffer> result = parallelRecorder.finishSegment(nativeCommandGeneration);
        if (result != null) {
            commandSlots[recordingSlot].orderedCommands.add(result);
        }
    }

    private void beginPrimarySegment(CommandSlot slot) {
        if (slot.usedPrefixes >= 4096) {
            throw new IllegalStateException("Vulkan pass prefix budget exceeded in one submission");
        }
        try (MemoryStack stack = deviceStack.push()) {
            if (slot.usedPrefixes == slot.prefixes.size()) {
                VkCommandBufferAllocateInfo allocate = VkCommandBufferAllocateInfo.calloc(stack).sType$Default()
                        .commandPool(slot.pool).level(VK_COMMAND_BUFFER_LEVEL_PRIMARY).commandBufferCount(1);
                PointerBuffer pointer = stack.mallocPointer(1);
                check(vkAllocateCommandBuffers(device, allocate, pointer), "allocate pass prefix");
                slot.prefixes.add(new VkCommandBuffer(pointer.get(0), device));
            }
            slot.commands = slot.prefixes.get(slot.usedPrefixes++);
            VkCommandBufferBeginInfo begin = VkCommandBufferBeginInfo.calloc(stack).sType$Default()
                    .flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT);
            check(vkBeginCommandBuffer(slot.commands, begin), "begin pass prefix");
        }
        invalidateNativeGraphicsBindings();
    }

    private void finishPrimarySegment(CommandSlot slot) {
        if (slot.commands != null) {
            check(vkEndCommandBuffer(slot.commands), "end pass prefix");
            slot.orderedCommands.add(slot.commands);
            slot.commands = null;
        }
    }

    private void invalidateNativeGraphicsBindings() {
        boundVertexInput = null;
        boundVertexPipeline = null;
        // State belongs to a command buffer, not to an individual render pass.
        boundGraphicsPipeline = 0;
        boundIndexBuffer = 0;
        Arrays.fill(boundVertexBuffers, 0);
        boundGraphicsDescriptor = 0;
        boundGraphicsLayout = 0;
        boundViewportWidth = -1;
        clipWidth = -1;
    }

    private void transition(ImageResource image, int layout) {
        if (image.layout == layout) {
            return;
        }
        boolean worker = parallelPasses && parallelRecorder != null;
        if (worker) {
            prepareParallelSegment();
        } else {
            record();
        }
        try (MemoryStack stack = deviceStack.push()) {
            VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack);
            long stages = writeImageTransition(image, layout, barrier.get(0));
            if (worker) {
                parallelRecorder.imageBarrier((int) (stages >>> 32), (int) stages, barrier.get(0));
            } else {
                vkCmdPipelineBarrier(commands, (int) (stages >>> 32), (int) stages, 0, null, null, barrier);
            }
            image.layout = layout;
        }
    }

    /** Packs the unchanged source/destination stage masks without allocating a pair. */
    private long writeImageTransition(ImageResource image, int layout, VkImageMemoryBarrier barrier) {
        barrier.sType(VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER)
                .oldLayout(image.layout).newLayout(layout).image(image.image)
                .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED);
        barrier.subresourceRange().aspectMask(image.aspect).levelCount(image.levels).layerCount(image.layers);
        int sourceStage = VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT;
        int destinationStage = VK_PIPELINE_STAGE_TRANSFER_BIT;
        if (image.layout == VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL) {
            barrier.srcAccessMask(VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT);
            sourceStage = VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
        } else if (image.layout == VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL) {
            barrier.srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT);
            sourceStage = VK_PIPELINE_STAGE_TRANSFER_BIT;
        } else if (image.layout == VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL) {
            barrier.srcAccessMask(VK_ACCESS_TRANSFER_READ_BIT);
            sourceStage = VK_PIPELINE_STAGE_TRANSFER_BIT;
        } else if (image.layout == VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL) {
            barrier.srcAccessMask(VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT);
            sourceStage = VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT | VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT;
        } else if (image.layout == VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL) {
            barrier.srcAccessMask(VK_ACCESS_SHADER_READ_BIT);
            sourceStage = shaderPipelineStages;
        } else if (image.layout == VK_IMAGE_LAYOUT_GENERAL) {
            barrier.srcAccessMask(VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT);
            sourceStage = VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT;
        }
        if (layout == VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL) {
            barrier.dstAccessMask(VK_ACCESS_COLOR_ATTACHMENT_READ_BIT | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT);
            destinationStage = VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
        } else if (layout == VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL) {
            barrier.dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT);
        } else if (layout == VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL) {
            barrier.dstAccessMask(VK_ACCESS_TRANSFER_READ_BIT);
        } else if (layout == VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL) {
            barrier.dstAccessMask(VK_ACCESS_SHADER_READ_BIT);
            destinationStage = shaderPipelineStages;
        } else if (layout == VK_IMAGE_LAYOUT_GENERAL) {
            barrier.dstAccessMask(VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT);
            destinationStage = VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT;
        } else if (layout == VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL) {
            barrier.dstAccessMask(VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT);
            destinationStage = VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT | VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT;
        }
        return ((long) sourceStage << 32) | (destinationStage & 0xffffffffL);
    }

    private void transitionAttachments(Target next, int colorLayout, boolean includeDepth) {
        Sampled depth = includeDepth ? next.depth : null;
        int count = 0;
        for (Sampled color : next.colors) {
            if (color.layout != colorLayout) {
                count++;
            }
        }
        if (depth != null && depth.layout != VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL) {
            count++;
        }
        if (count == 0) {
            return;
        }
        boolean worker = parallelPasses && parallelRecorder != null;
        if (worker) {
            prepareParallelSegment();
        } else {
            record();
        }
        try (MemoryStack stack = deviceStack.push()) {
            VkImageMemoryBarrier.Buffer barriers = VkImageMemoryBarrier.calloc(count, stack);
            int written = 0;
            long stages = 0;
            // These transitions have no intervening access. Keep each image's
            // access/subresource contract and merge only the submission point.
            for (Sampled color : next.colors) {
                if (color.layout != colorLayout) {
                    stages |= writeImageTransition(color, colorLayout,
                            barriers.get(written++));
                    // Alias attachments using another mip/layer share one image.
                    color.layout = colorLayout;
                }
            }
            if (depth != null && depth.layout != VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL) {
                stages |= writeImageTransition(depth, VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL,
                        barriers.get(written++));
                depth.layout = VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL;
            }
            barriers.limit(written);
            if (worker) {
                for (int i = 0; i < written; i++) {
                    parallelRecorder.imageBarrier((int) (stages >>> 32), (int) stages, barriers.get(i));
                }
            } else {
                vkCmdPipelineBarrier(commands, (int) (stages >>> 32), (int) stages, 0, null, null, barriers);
            }
        }
    }

    private VkBufferImageCopy.Buffer copyRegion(ImageResource image, MemoryStack stack) {
        VkBufferImageCopy.Buffer copy = VkBufferImageCopy.calloc(1, stack);
        copy.get(0).imageSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
        copy.get(0).imageExtent().set(image.width, image.height, 1);
        return copy;
    }

    @Override
    public RGITexture RGICreateTextureResource(RGITexture.Descriptor descriptor, ByteBuffer data) {
        outsidePass();
        if (data == null || !data.isDirect() || data.remaining() != descriptor.RGIByteSize()) {
            throw new IllegalArgumentException("Texture upload must contain all RGBA8 texels");
        }
        return uploadTexture(descriptor.width, descriptor.height, data, 1, new int[]{0}, false, VK_FORMAT_R8G8B8A8_UNORM);
    }

    RGITexture createTexture(VulkanTextureData data, boolean srgb) {
        outsidePass();
        return uploadTexture(data.width, data.height, data.bytes, data.levels, data.offsets, data.generate,
                data.nativeFormat(srgb), 1, data.volume ? VK_IMAGE_VIEW_TYPE_3D : VK_IMAGE_VIEW_TYPE_2D, data.depth);
    }

    private RGITexture uploadTexture(int width, int height, ByteBuffer data, int levels, int[] offsets,
            boolean generate, int format) {
        return uploadTexture(width, height, data, levels, offsets, generate, format, 1, VK_IMAGE_VIEW_TYPE_2D);
    }

    RGITexture createLayeredTexture(Image source, boolean mipmaps, boolean srgb, boolean cube) {
        outsidePass();
        int layers = source.getData().size();
        if (layers == 0 || cube && (layers != 6 || source.getWidth() != source.getHeight())) {
            throw new IllegalArgumentException("Cube maps require six square faces; texture arrays require at least one layer");
        }
        try (VulkanTextureData first = new VulkanTextureData(source, mipmaps, 0, layers)) {
            ByteBuffer combined = MemoryUtil.memAlloc(Math.multiplyExact(first.bytes.remaining(), layers));
            try {
                combined.put(first.bytes.duplicate());
                for (int layer = 1; layer < layers; layer++) {
                    try (VulkanTextureData data = new VulkanTextureData(source, mipmaps, layer, layers)) {
                        combined.put(data.bytes);
                    }
                }
                combined.flip();
                return uploadTexture(first.width, first.height, combined, first.levels, first.offsets, first.generate,
                        first.nativeFormat(srgb), layers,
                        cube ? VK_IMAGE_VIEW_TYPE_CUBE : VK_IMAGE_VIEW_TYPE_2D_ARRAY);
            } finally {
                MemoryUtil.memFree(combined);
            }
        }
    }

    private RGITexture uploadTexture(int width, int height, ByteBuffer data, int levels, int[] offsets,
            boolean generate, int format, int layers, int viewType) {
        return uploadTexture(width, height, data, levels, offsets, generate, format, layers, viewType, 1);
    }

    private RGITexture uploadTexture(int width, int height, ByteBuffer data, int levels, int[] offsets,
            boolean generate, int format, int layers, int viewType, int depth) {
        Sampled image = new Sampled();
        image.levels = levels;
        image.format = format;
        image.layers = layers;
        image.viewType = viewType;
        image.depthExtent = depth;
        if (format == VK_FORMAT_D32_SFLOAT) {
            image.aspect = VK_IMAGE_ASPECT_DEPTH_BIT;
        }
        Buffer upload = uploadBuffer(data.remaining());
        track(upload);
        track(image);
        Throwable uploadFailure = null;
        try (MemoryStack stack = deviceStack.push()) {
            if (generate) {
                VkFormatProperties properties = VkFormatProperties.calloc(stack);
                vkGetPhysicalDeviceFormatProperties(physical, format, properties);
                int required = VK_FORMAT_FEATURE_BLIT_SRC_BIT | VK_FORMAT_FEATURE_BLIT_DST_BIT | VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT;
                if ((properties.optimalTilingFeatures() & required) != required) {
                    throw new UnsupportedOperationException("Device does not support filtered mipmap generation for " + format);
                }
            }
            int usage = VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT;
            if (viewType != VK_IMAGE_VIEW_TYPE_3D) {
                VkFormatProperties properties = VkFormatProperties.calloc(stack);
                vkGetPhysicalDeviceFormatProperties(physical, format, properties);
                if ((properties.optimalTilingFeatures() & VK_FORMAT_FEATURE_COLOR_ATTACHMENT_BIT) != 0) {
                    usage |= VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT;
                } else if ((properties.optimalTilingFeatures() & VK_FORMAT_FEATURE_DEPTH_STENCIL_ATTACHMENT_BIT) != 0) {
                    usage |= VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT;
                }
            }
            allocateImage(image, width, height, usage);
            write(upload, 0, data);
            transition(image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
            try (VkBufferImageCopy.Buffer regions = VkBufferImageCopy.calloc(Math.multiplyExact(offsets.length, layers))) {
                int layerBytes = data.remaining() / layers;
                for (int layer = 0; layer < layers; layer++) {
                    for (int level = 0; level < offsets.length; level++) {
                        VkBufferImageCopy region = regions.get(layer * offsets.length + level);
                        region.bufferOffset((long) layer * layerBytes + offsets[level]).imageSubresource()
                                .aspectMask(image.aspect).mipLevel(level).baseArrayLayer(layer).layerCount(1);
                        region.imageExtent().set(Math.max(1, width >> level), Math.max(1, height >> level), Math.max(1, depth >> level));
                    }
                }
                record();
                vkCmdCopyBufferToImage(commands, upload.buffer, image.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, regions);
            }
            if (generate) {
                generateMipmaps(image, stack);
            }
            transition(image, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            // Transfer barriers order later sampling in this queue. Staging
            // storage retires with this prefix; image creation need not wait.
            createImageBindings(image, stack);
            return image;
        } catch (RuntimeException | Error failure) {
            uploadFailure = failure;
            releaseTemporary(image, failure);
            throw failure;
        } finally {
            releaseTemporary(upload, uploadFailure);
        }
    }

    private void createImageBindings(Sampled image, MemoryStack stack) {
        LongBuffer value = stack.mallocLong(1);
        VkSamplerCreateInfo sampler = VkSamplerCreateInfo.calloc(stack)
                .sType(VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO).magFilter(VK_FILTER_NEAREST).minFilter(VK_FILTER_NEAREST)
                .mipmapMode(VK_SAMPLER_MIPMAP_MODE_NEAREST).addressModeU(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                .addressModeV(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE).addressModeW(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                .maxLod(0.25f);
        check(vkCreateSampler(device, sampler, null, value), "vkCreateSampler");
        image.sampler = value.get(0);
        image.bindings = new ShaderBindings();
        image.bindings.program = singleTextureLayout;
        allocateBindings(image.bindings, stack);
        VkDescriptorImageInfo.Buffer texture = VkDescriptorImageInfo.calloc(1, stack);
        texture.get(0).sampler(image.sampler).imageView(image.view).imageLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        VkWriteDescriptorSet.Buffer write = VkWriteDescriptorSet.calloc(1, stack);
        write.get(0).sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET).dstSet(image.bindings.descriptor).dstBinding(0)
                .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(1).pImageInfo(texture);
        nativeCommandGeneration++;
        vkUpdateDescriptorSets(device, write, null);
    }

    RGITexture withMipmaps(RGITexture resource) {
        outsidePass();
        Sampled source = own(resource, Sampled.class);
        int levels = 32 - Integer.numberOfLeadingZeros(Math.max(source.depthExtent, Math.max(source.width, source.height)));
        if (source.levels > 1 || levels == 1) {
            return source;
        }
        if (source.aspect != VK_IMAGE_ASPECT_COLOR_BIT) {
            throw new UnsupportedOperationException("Depth mip filtering requires a supplied mip chain");
        }
        if (source.format >= VK_FORMAT_BC1_RGB_UNORM_BLOCK && source.format <= VK_FORMAT_BC7_SRGB_BLOCK) {
            throw new UnsupportedOperationException("Compressed mip filtering requires a supplied mip chain");
        }
        Sampled replacement = new Sampled();
        replacement.format = source.format;
        replacement.layers = source.layers;
        replacement.viewType = source.viewType;
        replacement.luminance = source.luminance;
        replacement.opaqueAlpha = source.opaqueAlpha;
        replacement.depthExtent = source.depthExtent;
        replacement.levels = levels;
        track(replacement);
        try (MemoryStack stack = deviceStack.push()) {
            allocateImage(replacement, source.width, source.height, source.usage);
            transition(source, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
            transition(replacement, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
            VkImageCopy.Buffer copy = VkImageCopy.calloc(1, stack);
            copy.get(0).srcSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(source.layers);
            copy.get(0).dstSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(source.layers);
            copy.get(0).extent().set(source.width, source.height, source.depthExtent);
            record();
            vkCmdCopyImage(commands, source.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                    replacement.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, copy);
            generateMipmaps(replacement, stack);
            transition(source, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            transition(replacement, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            createImageBindings(replacement, stack);
            return replacement;
        } catch (RuntimeException | Error failure) {
            releaseTemporary(replacement, failure);
            throw failure;
        }
    }

    /** Reuses compatible storage; queued draws before the transfer keep their original contents. */
    boolean updateTextureData(RGITexture resource, VulkanTextureData source, boolean srgb) {
        outsidePass();
        Sampled image = own(resource, Sampled.class);
        int view = source.volume ? VK_IMAGE_VIEW_TYPE_3D : VK_IMAGE_VIEW_TYPE_2D;
        if (image.viewType != view || image.layers != 1 || image.samples != 1
                || image.width != source.width || image.height != source.height || image.depthExtent != source.depth
                || image.format != source.nativeFormat(srgb) || image.levels != source.levels) {
            return false;
        }
        Buffer upload = uploadBuffer(source.bytes.remaining());
        track(upload);
        Throwable failure = null;
        try (MemoryStack stack = deviceStack.push()) {
            write(upload, 0, source.bytes);
            transition(image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
            try (VkBufferImageCopy.Buffer regions = VkBufferImageCopy.calloc(source.uploadedLevels)) {
                for (int level = 0; level < source.uploadedLevels; level++) {
                    VkBufferImageCopy region = regions.get(level);
                    region.bufferOffset(source.offsets[level]).imageSubresource()
                            .aspectMask(image.aspect).mipLevel(level).layerCount(1);
                    region.imageExtent().set(Math.max(1, image.width >> level), Math.max(1, image.height >> level),
                            Math.max(1, image.depthExtent >> level));
                }
                record();
                vkCmdCopyBufferToImage(commands, upload.buffer, image.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, regions);
            }
            if (source.generate) {
                generateMipmaps(image, stack);
            }
            transition(image, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            return true;
        } catch (RuntimeException | Error problem) {
            failure = problem;
            throw problem;
        } finally {
            releaseTemporary(upload, failure);
        }
    }

    void updateVolumeRegion(RGITexture resource, int x, int y, int z, int width, int height, int depth, ByteBuffer pixels) {
        outsidePass();
        Sampled image = own(resource, Sampled.class);
        if (image.viewType != VK_IMAGE_VIEW_TYPE_3D || image.format != VK_FORMAT_R32_SFLOAT || image.levels != 1) {
            throw new UnsupportedOperationException("Volume region upload requires non-mipmapped R32F storage");
        }
        long bytes = (long) width * height * depth * 4;
        if (x < 0 || y < 0 || z < 0 || width < 1 || height < 1 || depth < 1
                || (long) x + width > image.width || (long) y + height > image.height || (long) z + depth > image.depthExtent
                || pixels == null || !pixels.isDirect() || bytes != pixels.remaining()) {
            throw new IllegalArgumentException("Invalid volume region or packed buffer");
        }
        updateImageRegion(image, x, y, z, width, height, depth, 0, pixels);
    }

    void updateTextureRegion(RGITexture resource, VulkanTextureData source, int x, int y,
            int sourceX, int sourceY, int width, int height) {
        outsidePass();
        Sampled image = own(resource, Sampled.class);
        if (source.texelBytes == 0) {
            if (image.viewType != VK_IMAGE_VIEW_TYPE_2D || source.levels != 1
                    || (source.nativeFormat(false) != image.format && source.nativeFormat(true) != image.format)
                    || sourceX != 0 || sourceY != 0 || width != source.width || height != source.height
                    || x < 0 || y < 0 || ((x | y | width | height) & 3) != 0
                    || x > image.width - width || y > image.height - height) {
                throw new IllegalArgumentException("Expected a complete, compatible, block-aligned 2D BC tile");
            }
            updateImageRegion(image, x, y, 0, width, height, 1, 0, source.bytes.duplicate());
            return;
        }
        if (image.viewType != VK_IMAGE_VIEW_TYPE_2D || source.volume || source.texelBytes == 0
                || source.nativeFormat(image.format == VK_FORMAT_R8G8B8A8_SRGB) != image.format) {
            throw new UnsupportedOperationException("Region upload requires compatible 2D image storage");
        }
        if (x < 0 || y < 0 || sourceX < 0 || sourceY < 0 || width < 1 || height < 1
                || (long) x + width > image.width || (long) y + height > image.height
                || (long) sourceX + width > source.width || (long) sourceY + height > source.height) {
            throw new IllegalArgumentException("Texture region exceeds source or destination bounds");
        }
        int offset = Math.multiplyExact(Math.addExact(Math.multiplyExact(sourceY, source.width), sourceX), source.texelBytes);
        int bytes = Math.multiplyExact(Math.addExact(Math.multiplyExact(height - 1, source.width), width), source.texelBytes);
        ByteBuffer pixels = source.bytes.duplicate();
        pixels.position(offset).limit(Math.addExact(offset, bytes));
        updateImageRegion(image, x, y, 0, width, height, 1, source.width, pixels);
    }

    // Storage buffers already have TRANSFER_SRC usage. Keep the copy on the
    // current command buffer and order the next dispatch after the read.
    void copyCompressedBlocks(RGIBuffer resource, RGITexture destination,
            int x, int y, int width, int height, int bytes) {
        outsidePass();
        Buffer source = own(resource, Buffer.class);
        Sampled image = own(destination, Sampled.class);
        if (source.size < bytes || image.viewType != VK_IMAGE_VIEW_TYPE_2D || image.levels != 1
                || image.format < VK_FORMAT_BC1_RGB_UNORM_BLOCK || image.format > VK_FORMAT_BC5_SNORM_BLOCK
                || x > image.width - width || y > image.height - height) {
            throw new IllegalArgumentException("Incompatible GPU block transfer");
        }
        try (MemoryStack stack = deviceStack.push()) {
            record();
            VkBufferMemoryBarrier.Buffer barrier = VkBufferMemoryBarrier.calloc(1, stack);
            barrier.get(0).sType(VK_STRUCTURE_TYPE_BUFFER_MEMORY_BARRIER)
                    .srcAccessMask(VK_ACCESS_SHADER_WRITE_BIT).dstAccessMask(VK_ACCESS_TRANSFER_READ_BIT)
                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .buffer(source.buffer).offset(0).size(bytes);
            vkCmdPipelineBarrier(commands, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT,
                    0, null, barrier, null);
            transition(image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
            VkBufferImageCopy.Buffer copy = VkBufferImageCopy.calloc(1, stack);
            copy.get(0).imageSubresource().aspectMask(image.aspect).layerCount(1);
            copy.get(0).imageOffset().set(x, y, 0);
            copy.get(0).imageExtent().set(width, height, 1);
            vkCmdCopyBufferToImage(commands, source.buffer, image.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, copy);
            transition(image, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            barrier.get(0).srcAccessMask(VK_ACCESS_TRANSFER_READ_BIT).dstAccessMask(VK_ACCESS_SHADER_WRITE_BIT);
            vkCmdPipelineBarrier(commands, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                    0, null, barrier, null);
        }
    }

    private void updateImageRegion(Sampled image, int x, int y, int z, int width, int height, int depth,
            int rowLength, ByteBuffer pixels) {
        Buffer upload = uploadBuffer(pixels.remaining());
        track(upload);
        Throwable failure = null;
        try (MemoryStack stack = deviceStack.push()) {
            write(upload, 0, pixels);
            transition(image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
            VkBufferImageCopy.Buffer copy = VkBufferImageCopy.calloc(1, stack);
            copy.get(0).bufferRowLength(rowLength);
            copy.get(0).imageSubresource().aspectMask(image.aspect).layerCount(1);
            copy.get(0).imageOffset().set(x, y, z);
            copy.get(0).imageExtent().set(width, height, depth);
            record();
            vkCmdCopyBufferToImage(commands, upload.buffer, image.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, copy);
            transition(image, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        } catch (RuntimeException | Error problem) {
            failure = problem;
            throw problem;
        } finally {
            releaseTemporary(upload, failure);
        }
    }

    private void generateMipmaps(Sampled image, MemoryStack stack) {
        record();
        VkFormatProperties properties = VkFormatProperties.calloc(stack);
        vkGetPhysicalDeviceFormatProperties(physical, image.format, properties);
        int required = VK_FORMAT_FEATURE_BLIT_SRC_BIT | VK_FORMAT_FEATURE_BLIT_DST_BIT | VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT;
        if ((properties.optimalTilingFeatures() & required) != required) {
            throw new UnsupportedOperationException("Device does not support filtered mipmap generation for " + image.format);
        }
        VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack);
        barrier.get(0).sType(VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER).image(image.image)
                .oldLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL).newLayout(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL)
                .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).dstAccessMask(VK_ACCESS_TRANSFER_READ_BIT);
        barrier.get(0).subresourceRange().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(1).layerCount(image.layers);
        VkImageBlit.Buffer region = VkImageBlit.calloc(1, stack);
        region.get(0).srcSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(image.layers);
        region.get(0).dstSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).layerCount(image.layers);
        for (int level = 0; level < image.levels; level++) {
            barrier.get(0).subresourceRange().baseMipLevel(level);
            vkCmdPipelineBarrier(commands, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, null, barrier);
            if (level + 1 < image.levels) {
                region.get(0).srcSubresource().mipLevel(level);
                region.get(0).dstSubresource().mipLevel(level + 1);
                region.get(0).srcOffsets(1).set(Math.max(1, image.width >> level), Math.max(1, image.height >> level), Math.max(1, image.depthExtent >> level));
                region.get(0).dstOffsets(1).set(Math.max(1, image.width >> (level + 1)), Math.max(1, image.height >> (level + 1)), Math.max(1, image.depthExtent >> (level + 1)));
                vkCmdBlitImage(commands, image.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, image.image,
                        VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, region, VK_FILTER_LINEAR);
            }
        }
        image.layout = VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL;
    }

    private void releaseTemporary(Handle resource, Throwable primary) {
        // A failed native submission does not prove that the GPU has stopped
        // using staging memory. Keep uncertain allocations until device teardown.
        if (commandQueue.isHealthy()) {
            try {
                RGIDestroyResource(resource);
            } catch (RuntimeException | Error cleanup) {
                if (primary == null) {
                    throw cleanup;
                }
                if (cleanup != primary) {
                    primary.addSuppressed(cleanup);
                }
            }
        }
    }

    @Override
    public RGIRenderTarget RGICreateRenderTargetResource(RGIRenderTarget.Descriptor descriptor) {
        return createRenderTarget(descriptor.width, descriptor.height,
                new Image.Format[]{Image.Format.RGBA8}, descriptor.depthFormat);
    }

    int colorAttachmentLimit() {
        return maxColorAttachments;
    }

    boolean supportsColorAttachment(Image.Format format) {
        checkThread();
        try (MemoryStack stack = deviceStack.push()) {
            VkFormatProperties properties = VkFormatProperties.calloc(stack);
            vkGetPhysicalDeviceFormatProperties(physical, VulkanAttachmentLayout.colorFormat(format), properties);
            return (properties.optimalTilingFeatures() & VK_FORMAT_FEATURE_COLOR_ATTACHMENT_BIT) != 0;
        }
    }

    RGIRenderTarget createRenderTarget(int width, int height, Image.Format[] colors, Image.Format depth) {
        return createRenderTarget(width, height, colors, depth, null);
    }

    RGIRenderTarget createRenderTarget(int width, int height, Image.Format[] colors, Image.Format depth, RGITexture[] images) {
        return createRenderTarget(width, height, colors, depth, images,
                new int[colors.length + 1], new int[colors.length + 1], true);
    }

    RGIRenderTarget createRenderTarget(int width, int height, Image.Format[] colors, Image.Format depth,
            RGITexture[] images, int[] levels, int[] layers, boolean generateMipmaps) {
        return createRenderTarget(width, height, colors, depth, images, levels, layers, generateMipmaps, 1);
    }

    RGIRenderTarget createRenderTarget(int width, int height, Image.Format[] colors, Image.Format depth,
            RGITexture[] images, int[] levels, int[] layers, boolean generateMipmaps, int samples) {
        return createRenderTarget(width, height, new VulkanAttachmentLayout(colors, depth, samples),
                images, levels, layers, generateMipmaps);
    }

    RGIRenderTarget createRenderTarget(int width, int height, VulkanAttachmentLayout attachments,
            RGITexture[] images, int[] levels, int[] layers, boolean generateMipmaps) {
        outsidePass();
        Image.Format[] colors = attachments.colors;
        Image.Format depth = attachments.depth;
        int samples = attachments.samples;
        Target image = new Target();
        if (levels.length != colors.length + 1 || layers.length != colors.length + 1) {
            throw new IllegalArgumentException("An attachment view is required for every color/depth slot");
        }
        image.levels = levels.clone();
        image.layers = layers.clone();
        image.generateMipmaps = generateMipmaps;
        image.width = width;
        image.height = height;
        image.depthFormat = depth;
        image.attachments = attachments;
        image.colors = new Sampled[colors.length];
        image.ownsImages = images == null;
        try (MemoryStack stack = deviceStack.push()) {
            image.renderPass = renderPass(image.attachments, true);
            LongBuffer views = stack.mallocLong(colors.length + (depth == null ? 0 : 1));
            for (int i = 0; i < colors.length; i++) {
                Sampled attachment = images == null ? new Sampled() : own(images[i], Sampled.class);
                image.colors[i] = attachment;
                if (images == null) {
                    track(attachment);
                    attachment.format = VulkanAttachmentLayout.colorFormat(colors[i]);
                    attachment.luminance = colors[i] == Image.Format.Luminance8;
                    attachment.opaqueAlpha = colors[i] == Image.Format.RGB8;
                    attachment.samples = samples;
                    allocateImage(attachment, width, height, VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT
                            | VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_SAMPLED_BIT);
                }
                if (attachment.samples != samples) {
                    throw new IllegalArgumentException("Color attachment sample count does not match framebuffer");
                }
                views.put(attachmentView(attachment, width, height, attachments.attachmentFormat(i),
                        VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT, levels[i], layers[i], stack));
            }
            if (depth != null) {
                image.depth = images == null ? new Sampled() : own(images[colors.length], Sampled.class);
                if (images == null) {
                    track(image.depth);
                    image.depth.format = depthFormat(depth);
                    image.depth.samples = samples;
                    image.depth.aspect = VK_IMAGE_ASPECT_DEPTH_BIT
                            | (depth == Image.Format.Depth24Stencil8 ? VK_IMAGE_ASPECT_STENCIL_BIT : 0);
                    allocateImage(image.depth, width, height, VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT
                            | VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT);
                }
                if (image.depth.samples != samples) {
                    throw new IllegalArgumentException("Depth attachment sample count does not match framebuffer");
                }
                views.put(attachmentView(image.depth, width, height, depthFormat(depth), VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT,
                        levels[colors.length], layers[colors.length], stack));
            }
            views.flip();
            VkFramebufferCreateInfo framebuffer = VkFramebufferCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO).renderPass(image.renderPass)
                    .pAttachments(views)
                    .width(image.width).height(image.height).layers(1);
            LongBuffer value = stack.mallocLong(1);
            check(vkCreateFramebuffer(device, framebuffer, null, value), "vkCreateFramebuffer");
            image.framebuffer = value.get(0);
            track(image);
            return image;
        } catch (RuntimeException | Error failure) {
            freeTarget(image);
            throw failure;
        }
    }

    private long attachmentView(Sampled image, int width, int height, int format, int usage, int level, int layer, MemoryStack stack) {
        boolean srgbView = image.srgbWriteControl && format == VK_FORMAT_R8G8B8A8_SRGB;
        if (level < 0 || level >= image.levels || layer < 0 || layer >= image.layers
                || Math.max(1, image.width >> level) != width || Math.max(1, image.height >> level) != height
                || (!srgbView && image.format != format) || image.viewType == VK_IMAGE_VIEW_TYPE_3D || (image.usage & usage) == 0) {
            throw new IllegalArgumentException("Framebuffer image extent, format or usage mismatch");
        }
        if (!srgbView && image.levels == 1 && image.viewType == VK_IMAGE_VIEW_TYPE_2D && !image.luminance && !image.opaqueAlpha) {
            return image.view;
        }
        long key = ((long) layer << 32) | level | (srgbView ? Long.MIN_VALUE : 0);
        Long existing = image.attachmentViews.get(key);
        if (existing == null) {
            VkImageViewCreateInfo view = VkImageViewCreateInfo.calloc(stack).sType(VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO)
                    .image(image.image).viewType(VK_IMAGE_VIEW_TYPE_2D).format(format);
            view.subresourceRange().aspectMask(image.aspect).baseMipLevel(level).levelCount(1).baseArrayLayer(layer).layerCount(1);
            LongBuffer value = stack.mallocLong(1);
            check(vkCreateImageView(device, view, null, value), "vkCreateImageView(attachment)");
            existing = value.get(0);
            image.attachmentViews.put(key, existing);
        }
        return existing;
    }

    RGITexture createAttachmentImage(int width, int height, Image.Format format, boolean mipmaps) {
        int levels = mipmaps ? 32 - Integer.numberOfLeadingZeros(Math.max(width, height)) : 1;
        return createAttachmentImage(width, height, format, levels, 1, VK_IMAGE_VIEW_TYPE_2D);
    }

    RGITexture createAttachmentImage(Image source, boolean mipmaps, com.jme3.texture.Texture.Type type) {
        if (source.getMultiSamples() > 1) {
            if (type != com.jme3.texture.Texture.Type.TwoDimensional || source.hasMipmaps()) {
                throw new UnsupportedOperationException("Multisample attachments require a single-level 2D image");
            }
            return createAttachmentImage(source.getWidth(), source.getHeight(), source.getFormat(), source.getMultiSamples());
        }
        int depth = type == com.jme3.texture.Texture.Type.ThreeDimensional ? source.getDepth() : 1;
        int largest = Math.max(depth, Math.max(source.getWidth(), source.getHeight()));
        int levels = source.hasMipmaps() ? source.getMipMapSizes().length
                : mipmaps ? 32 - Integer.numberOfLeadingZeros(largest) : 1;
        int layers = type == com.jme3.texture.Texture.Type.CubeMap ? 6
                : type == com.jme3.texture.Texture.Type.TwoDimensionalArray ? source.getData().size() : 1;
        int view = type == com.jme3.texture.Texture.Type.CubeMap ? VK_IMAGE_VIEW_TYPE_CUBE
                : type == com.jme3.texture.Texture.Type.TwoDimensionalArray ? VK_IMAGE_VIEW_TYPE_2D_ARRAY : VK_IMAGE_VIEW_TYPE_2D;
        if (type == com.jme3.texture.Texture.Type.ThreeDimensional) {
            if (source.getFormat().isDepthFormat() || depth < 1) {
                throw new UnsupportedOperationException("Empty volumes require a color format and positive depth");
            }
            return createAttachmentImage(source.getWidth(), source.getHeight(), source.getFormat(),
                    levels, 1, VK_IMAGE_VIEW_TYPE_3D, 1, depth);
        }
        return createAttachmentImage(source.getWidth(), source.getHeight(), source.getFormat(), levels, layers, view);
    }

    private RGITexture createAttachmentImage(int width, int height, Image.Format format, int levels, int layers, int viewType) {
        return createAttachmentImage(width, height, format, levels, layers, viewType, 1);
    }

    RGITexture createAttachmentImage(int width, int height, Image.Format format, int samples) {
        return createAttachmentImage(width, height, format, 1, 1, VK_IMAGE_VIEW_TYPE_2D, samples);
    }

    private RGITexture createAttachmentImage(int width, int height, Image.Format format, int levels, int layers, int viewType, int samples) {
        return createAttachmentImage(width, height, format, levels, layers, viewType, samples, 1);
    }

    private RGITexture createAttachmentImage(int width, int height, Image.Format format, int levels,
            int layers, int viewType, int samples, int depthExtent) {
        return createAttachmentImage(width, height, format, levels, layers, viewType, samples, depthExtent, false);
    }

    RGITexture createColorRenderbuffer(int width, int height, Image.Format format, int samples) {
        return createAttachmentImage(width, height, format, 1, 1, VK_IMAGE_VIEW_TYPE_2D, samples, 1, true);
    }

    private RGITexture createAttachmentImage(int width, int height, Image.Format format, int levels,
            int layers, int viewType, int samples, int depthExtent, boolean srgbWriteControl) {
        outsidePass();
        Sampled image = new Sampled();
        image.srgbWriteControl = srgbWriteControl;
        image.levels = levels;
        image.samples = samples;
        image.layers = layers;
        image.viewType = viewType;
        image.depthExtent = depthExtent;
        boolean depth = format.isDepthFormat();
        image.format = depth ? depthFormat(format) : VulkanAttachmentLayout.colorFormat(format);
        image.luminance = format == Image.Format.Luminance8;
        image.opaqueAlpha = format == Image.Format.RGB8;
        image.aspect = depth ? VK_IMAGE_ASPECT_DEPTH_BIT
                | (format == Image.Format.Depth24Stencil8 ? VK_IMAGE_ASPECT_STENCIL_BIT : 0) : VK_IMAGE_ASPECT_COLOR_BIT;
        track(image);
        try {
            allocateImage(image, width, height, VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT
                    | VK_IMAGE_USAGE_TRANSFER_DST_BIT | (viewType == VK_IMAGE_VIEW_TYPE_3D ? 0
                            : depth ? VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT : VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT));
            return image;
        } catch (RuntimeException | Error failure) {
            resources.remove(image);
            freeImage(image);
            throw failure;
        }
    }

    boolean isSampledTextureReady(RGITexture resource, boolean mipmaps) {
        checkThread();
        Sampled image = own(resource, Sampled.class);
        validateSampledAspect(image);
        return sampledTextureReady(image, mipmaps);
    }

    private static boolean sampledTextureReady(Sampled image, boolean mipmaps) {
        return image.layout == VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL
                && !(mipmaps && image.mipmapsDirty && image.levels > 1);
    }

    private static void validateSampledAspect(Sampled image) {
        if (image.aspect == (VK_IMAGE_ASPECT_DEPTH_BIT | VK_IMAGE_ASPECT_STENCIL_BIT)) {
            throw new UnsupportedOperationException("Sampling a packed depth/stencil image requires a separate aspect view");
        }
    }

    /** Initialize compute history without uploading a frame-sized block of zeros. */
    void clearStorageImage(RGITexture resource, float red, float green) {
        outsidePass();
        Sampled image = own(resource, Sampled.class);
        if (image.aspect != VK_IMAGE_ASPECT_COLOR_BIT
                || (image.usage & VK_IMAGE_USAGE_TRANSFER_DST_BIT) == 0) {
            throw new IllegalArgumentException("Expected a transferable color image");
        }
        transition(image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
        record();
        try (MemoryStack stack = deviceStack.push()) {
            // R32_UINT stores the IEEE-754 depth bits for imageAtomicMin.
            VkClearColorValue clear = VkClearColorValue.calloc(stack).float32(0, red).float32(1, green);
            VkImageSubresourceRange.Buffer range = VkImageSubresourceRange.calloc(1, stack);
            range.get(0).aspectMask(image.aspect).levelCount(image.levels).layerCount(image.layers);
            vkCmdClearColorImage(commands, image.image, image.layout, clear, range);
        }
        image.mipmapsDirty = false;
        transition(image, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
    }

    void prepareSampledTexture(RGITexture resource, boolean mipmaps) {
        checkThread();
        Sampled image = own(resource, Sampled.class);
        validateSampledAspect(image);
        if (sampledTextureReady(image, mipmaps)) {
            return;
        }
        outsidePass();
        if (mipmaps && image.mipmapsDirty && image.levels > 1) {
            try (MemoryStack stack = deviceStack.push()) {
                transition(image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
                generateMipmaps(image, stack);
                image.mipmapsDirty = false;
            }
        }
        transition(image, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
    }

    private long shader(ByteBuffer code, MemoryStack stack) {
        if (code == null || !code.isDirect() || code.remaining() % 4 != 0
                || (MemoryUtil.memAddress(code) & 3) != 0) {
            throw new IllegalArgumentException("A direct aligned SPIR-V buffer is required");
        }
        VkShaderModuleCreateInfo info = VkShaderModuleCreateInfo.calloc(stack)
                .sType(VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO).pCode(code.duplicate());
        LongBuffer value = stack.mallocLong(1);
        check(vkCreateShaderModule(device, info, null, value), "vkCreateShaderModule");
        return value.get(0);
    }

    void copyTargets(RGIRenderTarget source, RGIRenderTarget destination, boolean color, boolean depth,
            int clipX, int clipY, int clipWidth, int clipHeight) {
        outsidePass();
        Target from = own(source, Target.class);
        Target to = own(destination, Target.class);
        boolean scaled = from.width != to.width || from.height != to.height;
        int x0 = Math.max(0, clipX);
        int y0 = Math.max(0, clipY);
        int x1 = (int) Math.min(to.width, (long) clipX + clipWidth);
        int y1 = (int) Math.min(to.height, (long) clipY + clipHeight);
        if (x1 <= x0 || y1 <= y0 || !color && !depth) {
            return;
        }
        if (scaled && (x0 != 0 || y0 != 0 || x1 != to.width || y1 != to.height)) {
            throw new UnsupportedOperationException("Scaled framebuffer copies with a partial scissor require fractional source coordinates");
        }
        if (color && (from.colors.length == 0 || to.colors.length == 0)) {
            throw new IllegalArgumentException("Color copy requires source and destination color attachments");
        }
        if (depth && (from.depth == null || to.depth == null || from.depth.format != to.depth.format)) {
            throw new IllegalArgumentException("Depth copy requires matching source and destination formats");
        }
        List<Sampled> sources = new ArrayList<>();
        List<Sampled> destinations = new ArrayList<>();
        if (color) {
            for (Sampled targetColor : to.colors) {
                sources.add(from.colors[0]);
                destinations.add(targetColor);
            }
        }
        if (depth) {
            sources.add(from.depth);
            destinations.add(to.depth);
        }
        try (MemoryStack stack = deviceStack.push()) {
            for (int i = 0; i < sources.size(); i++) {
                Sampled input = sources.get(i);
                Sampled output = destinations.get(i);
                if (input == output || sources.contains(output)) {
                    throw new IllegalArgumentException("Overlapping framebuffer copies are unsupported");
                }
                if (input.samples > 1 || output.samples > 1) {
                    boolean resolve = input.samples > 1 && output.samples == 1
                            && (input.aspect == VK_IMAGE_ASPECT_COLOR_BIT || input.aspect == VK_IMAGE_ASPECT_DEPTH_BIT && depthResolve);
                    if (scaled || input.format != output.format || input.samples != output.samples && !resolve) {
                        throw new UnsupportedOperationException("Multisample copies require matching extents/formats and equal samples or a color resolve");
                    }
                }
                if (scaled || input.format != output.format) {
                    VkFormatProperties format = VkFormatProperties.calloc(stack);
                    vkGetPhysicalDeviceFormatProperties(physical, input.format, format);
                    if ((format.optimalTilingFeatures() & VK_FORMAT_FEATURE_BLIT_SRC_BIT) == 0) {
                        throw new UnsupportedOperationException("Source attachment does not support blitting");
                    }
                    vkGetPhysicalDeviceFormatProperties(physical, output.format, format);
                    if ((format.optimalTilingFeatures() & VK_FORMAT_FEATURE_BLIT_DST_BIT) == 0) {
                        throw new UnsupportedOperationException("Destination attachment does not support blitting");
                    }
                }
            }
            record();
            for (int i = 0; i < sources.size(); i++) {
                Sampled input = sources.get(i);
                Sampled output = destinations.get(i);
                int inputLayout = input.layout;
                int outputLayout = output.layout;
                int sourceSlot = color && i < to.colors.length ? 0 : from.colors.length;
                int destinationSlot = color && i < to.colors.length ? i : to.colors.length;
                if (input.samples > 1 && output.samples == 1 && input.aspect == VK_IMAGE_ASPECT_DEPTH_BIT) {
                    resolveDepth(from, to, x0, y0, x1 - x0, y1 - y0);
                    continue;
                }
                transition(input, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
                transition(output, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
                record();
                int aspect = (input.aspect & VK_IMAGE_ASPECT_COLOR_BIT) != 0 ? VK_IMAGE_ASPECT_COLOR_BIT : VK_IMAGE_ASPECT_DEPTH_BIT;
                if (input.samples > 1 && output.samples == 1) {
                    VkImageResolve.Buffer region = VkImageResolve.calloc(1, stack);
                    region.get(0).srcSubresource().aspectMask(aspect).mipLevel(from.levels[sourceSlot])
                            .baseArrayLayer(from.layers[sourceSlot]).layerCount(1);
                    region.get(0).dstSubresource().aspectMask(aspect).mipLevel(to.levels[destinationSlot])
                            .baseArrayLayer(to.layers[destinationSlot]).layerCount(1);
                    region.get(0).srcOffset().set(x0, y0, 0);
                    region.get(0).dstOffset().set(x0, y0, 0);
                    region.get(0).extent().set(x1 - x0, y1 - y0, 1);
                    vkCmdResolveImage(commands, input.image, input.layout, output.image, output.layout, region);
                } else if (!scaled && input.format == output.format) {
                    VkImageCopy.Buffer region = VkImageCopy.calloc(1, stack);
                    region.get(0).srcSubresource().aspectMask(aspect).mipLevel(from.levels[sourceSlot])
                            .baseArrayLayer(from.layers[sourceSlot]).layerCount(1);
                    region.get(0).dstSubresource().aspectMask(aspect).mipLevel(to.levels[destinationSlot])
                            .baseArrayLayer(to.layers[destinationSlot]).layerCount(1);
                    region.get(0).srcOffset().set(x0, y0, 0);
                    region.get(0).dstOffset().set(x0, y0, 0);
                    region.get(0).extent().set(x1 - x0, y1 - y0, 1);
                    vkCmdCopyImage(commands, input.image, input.layout, output.image, output.layout, region);
                } else {
                    VkImageBlit.Buffer region = VkImageBlit.calloc(1, stack);
                    region.get(0).srcSubresource().aspectMask(aspect).mipLevel(from.levels[sourceSlot])
                            .baseArrayLayer(from.layers[sourceSlot]).layerCount(1);
                    region.get(0).dstSubresource().aspectMask(aspect).mipLevel(to.levels[destinationSlot])
                            .baseArrayLayer(to.layers[destinationSlot]).layerCount(1);
                    region.get(0).srcOffsets(0).set(scaled ? 0 : x0, scaled ? 0 : y0, 0);
                    region.get(0).srcOffsets(1).set(scaled ? from.width : x1, scaled ? from.height : y1, 1);
                    region.get(0).dstOffsets(0).set(x0, y0, 0);
                    region.get(0).dstOffsets(1).set(x1, y1, 1);
                    vkCmdBlitImage(commands, input.image, input.layout, output.image, output.layout, region, VK_FILTER_NEAREST);
                }
                output.depthSnapshotValid = false;
                output.mipmapsDirty = to.generateMipmaps && to.levels[destinationSlot] == 0 && output.levels > 1;
                // Undefined contents do not imply an undefined post-copy layout.
                transition(input, inputLayout == VK_IMAGE_LAYOUT_UNDEFINED ? VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL : inputLayout);
                transition(output, outputLayout == VK_IMAGE_LAYOUT_UNDEFINED ? VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL : outputLayout);
            }
        }
    }

    private void resolveDepth(Target from, Target to, int x, int y, int width, int height) {
        VulkanAttachmentLayout key = new VulkanAttachmentLayout(new Image.Format[0], from.depthFormat, from.attachments.samples);
        long renderPass = depthResolvePasses.computeIfAbsent(key, this::createDepthResolvePass);
        try (MemoryStack stack = deviceStack.push()) {
            long sourceView = attachmentView(from.depth, from.width, from.height, from.depth.format,
                    VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT, from.levels[from.colors.length], from.layers[from.colors.length], stack);
            long destinationView = attachmentView(to.depth, to.width, to.height, to.depth.format,
                    VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT, to.levels[to.colors.length], to.layers[to.colors.length], stack);
            VkFramebufferCreateInfo create = VkFramebufferCreateInfo.calloc(stack).sType$Default()
                    .renderPass(renderPass).width(to.width).height(to.height).layers(1)
                    .pAttachments(stack.longs(sourceView, destinationView));
            LongBuffer handle = stack.mallocLong(1);
            check(vkCreateFramebuffer(device, create, null, handle), "vkCreateFramebuffer(depth resolve)");
            pendingResolveFramebuffers.add(handle.get(0));
            int sourceLayout = from.depth.layout;
            int destinationLayout = to.depth.layout;
            transition(from.depth, VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL);
            transition(to.depth, VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL);
            record();
            VkRenderPassBeginInfo begin = VkRenderPassBeginInfo.calloc(stack).sType$Default()
                    .renderPass(renderPass).framebuffer(handle.get(0));
            begin.renderArea().offset().set(x, y);
            begin.renderArea().extent().set(width, height);
            org.lwjgl.vulkan.KHRCreateRenderpass2.vkCmdBeginRenderPass2KHR(commands, begin,
                    VkSubpassBeginInfo.calloc(stack).sType$Default().contents(VK_SUBPASS_CONTENTS_INLINE));
            org.lwjgl.vulkan.KHRCreateRenderpass2.vkCmdEndRenderPass2KHR(commands, VkSubpassEndInfo.calloc(stack).sType$Default());
            long temporaryFramebuffer = handle.get(0);
            commandQueue.releaseAfterCurrentCommands(() -> {
                vkDestroyFramebuffer(device, temporaryFramebuffer, null);
                pendingResolveFramebuffers.remove(Long.valueOf(temporaryFramebuffer));
            });
            transition(from.depth, sourceLayout);
            if (destinationLayout != VK_IMAGE_LAYOUT_UNDEFINED) {
                transition(to.depth, destinationLayout);
            }
        }
    }

    private long createDepthResolvePass(VulkanAttachmentLayout layout) {
        try (MemoryStack stack = deviceStack.push()) {
            VkAttachmentDescription2.Buffer attachments = VkAttachmentDescription2.calloc(2, stack);
            for (int i = 0; i < 2; i++) {
                attachments.get(i).sType$Default().format(depthFormat(layout.depth)).samples(i == 0 ? layout.samples : 1)
                        .loadOp(VK_ATTACHMENT_LOAD_OP_LOAD).storeOp(VK_ATTACHMENT_STORE_OP_STORE)
                        .stencilLoadOp(VK_ATTACHMENT_LOAD_OP_DONT_CARE).stencilStoreOp(VK_ATTACHMENT_STORE_OP_DONT_CARE)
                        .initialLayout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL)
                        .finalLayout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL);
            }
            VkAttachmentReference2 source = VkAttachmentReference2.calloc(stack).sType$Default().attachment(0)
                    .aspectMask(VK_IMAGE_ASPECT_DEPTH_BIT).layout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL);
            VkAttachmentReference2 destination = VkAttachmentReference2.calloc(stack).sType$Default().attachment(1)
                    .aspectMask(VK_IMAGE_ASPECT_DEPTH_BIT).layout(VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL);
            VkSubpassDescriptionDepthStencilResolve resolve = VkSubpassDescriptionDepthStencilResolve.calloc(stack).sType$Default()
                    .depthResolveMode(org.lwjgl.vulkan.KHRDepthStencilResolve.VK_RESOLVE_MODE_SAMPLE_ZERO_BIT_KHR)
                    .pDepthStencilResolveAttachment(destination);
            VkSubpassDescription2.Buffer subpass = VkSubpassDescription2.calloc(1, stack);
            subpass.get(0).sType$Default().pipelineBindPoint(VK_PIPELINE_BIND_POINT_GRAPHICS)
                    .pDepthStencilAttachment(source).pNext(resolve.address());
            int stages = VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT | VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT;
            int access = VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT;
            VkSubpassDependency2.Buffer dependencies = VkSubpassDependency2.calloc(1, stack);
            dependencies.get(0).sType$Default().srcSubpass(VK_SUBPASS_EXTERNAL).dstSubpass(0)
                    .srcStageMask(stages).dstStageMask(stages).srcAccessMask(access).dstAccessMask(access);
            VkRenderPassCreateInfo2 create = VkRenderPassCreateInfo2.calloc(stack).sType$Default()
                    .pAttachments(attachments).pSubpasses(subpass).pDependencies(dependencies);
            LongBuffer handle = stack.mallocLong(1);
            check(org.lwjgl.vulkan.KHRCreateRenderpass2.vkCreateRenderPass2KHR(device, create, null, handle), "vkCreateRenderPass2(depth resolve)");
            return handle.get(0);
        }
    }

    @Override
    public RGIPipeline RGICreatePipelineResource(RGIPipeline.Descriptor descriptor) {
        outsidePass();
        long vs = 0;
        long fs = 0;
        try (MemoryStack stack = deviceStack.push();
                VulkanShaderCompiler.Compilation vertex = descriptor.vkVertexSource == null ? null
                        : VulkanShaderCompiler.compile(descriptor.vkVertexSource, true);
                VulkanShaderCompiler.Compilation fragment = descriptor.vkFragmentSource == null ? null
                        : VulkanShaderCompiler.compile(descriptor.vkFragmentSource, false)) {
            vs = shader(vertex == null ? descriptor.vkVertex : vertex.code(), stack);
            fs = shader(fragment == null ? descriptor.vkFragment : fragment.code(), stack);
            RGIPipeline.Attribute[] raw = descriptor.RGIAttributes();
            RGIVertexLayout.Attribute[] attributes = new RGIVertexLayout.Attribute[raw.length];
            for (int i = 0; i < raw.length; i++) {
                attributes[i] = new RGIVertexLayout.Attribute(raw[i].location, 0, VertexBuffer.Type.values()[i],
                        VertexBuffer.Format.Float, raw[i].components, descriptor.vertexStride, raw[i].byteOffset, 0, false);
            }
            VulkanVertexLayout vertexLayout = new VulkanVertexLayout(attributes);
            validateVertexLayout(vertexLayout);
            return createPipeline(vs, fs, null, 0, vertexLayout, pipelineLayout, null,
                    new VulkanAttachmentLayout(new Image.Format[]{Image.Format.RGBA8}, null), false,
                    VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST, false);
        } finally {
            if (vs != 0) {
                vkDestroyShaderModule(device, vs, null);
            }
            if (fs != 0) {
                vkDestroyShaderModule(device, fs, null);
            }
        }
    }

    private Pipeline createPipeline(long vs, long fs, ShaderProgram program, int patchVertices,
            VulkanVertexLayout vertexLayout, long layout, RenderState state, VulkanAttachmentLayout attachments,
            boolean openGlClipDepth, int topology, boolean alphaToCoverage) {
        Image.Format depthFormat = attachments.depth;
        long compatiblePass = renderPass(attachments, true);
        boolean patches = topology == VK_PRIMITIVE_TOPOLOGY_PATCH_LIST;
        boolean geometry = program != null && program.geometry != 0;
        int outputTopology = geometry ? program.geometryOutputTopology : topology;
        try (MemoryStack stack = deviceStack.push()) {
            int stageCount = 2 + (geometry ? 1 : 0) + (patches ? 2 : 0);
            VkPipelineShaderStageCreateInfo.Buffer stages = VkPipelineShaderStageCreateInfo.calloc(stageCount, stack);
            ByteBuffer main = stack.UTF8("main");
            stages.get(0).sType(VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO)
                    .stage(VK_SHADER_STAGE_VERTEX_BIT).module(vs).pName(main);
            if (patches) {
                stages.get(1).sType(VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO)
                        .stage(VK_SHADER_STAGE_TESSELLATION_CONTROL_BIT).module(program.tessellationControl).pName(main);
                stages.get(2).sType(VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO)
                        .stage(VK_SHADER_STAGE_TESSELLATION_EVALUATION_BIT).module(program.tessellationEvaluation).pName(main);
            }
            if (geometry) {
                stages.get(stageCount - 2).sType(VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO)
                        .stage(VK_SHADER_STAGE_GEOMETRY_BIT).module(program.geometry).pName(main);
            }
            stages.get(stageCount - 1).sType(VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO)
                    .stage(VK_SHADER_STAGE_FRAGMENT_BIT).module(fs).pName(main);
            VkVertexInputBindingDescription.Buffer binding = VkVertexInputBindingDescription.calloc(vertexLayout.streams.size(), stack);
            for (int i = 0; i < vertexLayout.streams.size(); i++) {
                VulkanVertexLayout.Stream stream = vertexLayout.streams.get(i);
                binding.get(i).binding(stream.binding).stride(stream.stride)
                        .inputRate(stream.instance ? VK_VERTEX_INPUT_RATE_INSTANCE : VK_VERTEX_INPUT_RATE_VERTEX);
            }
            VkVertexInputAttributeDescription.Buffer attributes = VkVertexInputAttributeDescription.calloc(vertexLayout.nativeAttributes.size(), stack);
            for (int i = 0; i < vertexLayout.nativeAttributes.size(); i++) {
                VulkanVertexLayout.NativeAttribute attribute = vertexLayout.nativeAttributes.get(i);
                attributes.get(i).location(attribute.location).binding(attribute.binding)
                        .format(attribute.format).offset(attribute.offset);
            }
            VkPipelineVertexInputStateCreateInfo vertexInput = VkPipelineVertexInputStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_VERTEX_INPUT_STATE_CREATE_INFO)
                    .pVertexBindingDescriptions(binding).pVertexAttributeDescriptions(attributes);
            VkPipelineInputAssemblyStateCreateInfo assembly = VkPipelineInputAssemblyStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_INPUT_ASSEMBLY_STATE_CREATE_INFO).topology(topology);
            VkPipelineViewportStateCreateInfo viewport = VkPipelineViewportStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_VIEWPORT_STATE_CREATE_INFO).viewportCount(1).scissorCount(1);
            if (openGlClipDepth) {
                viewport.pNext(VkPipelineViewportDepthClipControlCreateInfoEXT.calloc(stack)
                        .sType$Default().negativeOneToOne(true).address());
            }
            float requestedLineWidth = state == null ? 1 : state.getLineWidth();
            float lineWidth = Float.isFinite(requestedLineWidth) && requestedLineWidth >= 1
                    ? Math.min(maxLineWidth, requestedLineWidth) : 1;
            VkPipelineRasterizationStateCreateInfo raster = VkPipelineRasterizationStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_RASTERIZATION_STATE_CREATE_INFO)
                    .polygonMode(state != null && state.isWireframe() ? VK_POLYGON_MODE_LINE : VK_POLYGON_MODE_FILL)
                    .cullMode(state == null ? VK_CULL_MODE_NONE : VulkanBlendState.cull(state.getFaceCullMode()))
                    // Positive-height Vulkan viewports reverse GL's framebuffer winding.
                    .frontFace(VK_FRONT_FACE_CLOCKWISE)
                    .lineWidth(lineWidth);
            boolean lineRasterization = bresenhamLines && (outputTopology == VK_PRIMITIVE_TOPOLOGY_LINE_LIST
                    || outputTopology == VK_PRIMITIVE_TOPOLOGY_LINE_STRIP || (state != null && state.isWireframe()));
            if (lineRasterization) {
                raster.pNext(org.lwjgl.vulkan.VkPipelineRasterizationLineStateCreateInfoEXT.calloc(stack).sType$Default()
                        .lineRasterizationMode(org.lwjgl.vulkan.EXTLineRasterization.VK_LINE_RASTERIZATION_MODE_BRESENHAM_EXT).address());
            }
            if (state != null && state.isPolyOffset()) {
                raster.depthBiasEnable(true).depthBiasConstantFactor(state.getPolyOffsetUnits())
                        .depthBiasSlopeFactor(state.getPolyOffsetFactor());
            }
            VkPipelineMultisampleStateCreateInfo multisample = VkPipelineMultisampleStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_MULTISAMPLE_STATE_CREATE_INFO).rasterizationSamples(attachments.samples)
                    .alphaToCoverageEnable(alphaToCoverage && !lineRasterization);
            VkPipelineDepthStencilStateCreateInfo depthState = VkPipelineDepthStencilStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_DEPTH_STENCIL_STATE_CREATE_INFO)
                    .depthTestEnable(state != null && state.isDepthTest()).depthWriteEnable(state != null && state.isDepthWrite())
                    .depthCompareOp(state == null ? VK_COMPARE_OP_ALWAYS : compare(state.getDepthFunc()));
            if (state != null && state.isStencilTest() && depthFormat == Image.Format.Depth24Stencil8) {
                depthState.stencilTestEnable(true);
                depthState.front().failOp(stencil(state.getFrontStencilStencilFailOperation()))
                        .depthFailOp(stencil(state.getFrontStencilDepthFailOperation()))
                        .passOp(stencil(state.getFrontStencilDepthPassOperation()))
                        .compareOp(compare(state.getFrontStencilFunction())).compareMask(state.getFrontStencilMask())
                        .writeMask(0xff).reference(Math.max(0, Math.min(255, state.getFrontStencilReference())));
                depthState.back().failOp(stencil(state.getBackStencilStencilFailOperation()))
                        .depthFailOp(stencil(state.getBackStencilDepthFailOperation()))
                        .passOp(stencil(state.getBackStencilDepthPassOperation()))
                        .compareOp(compare(state.getBackStencilFunction())).compareMask(state.getBackStencilMask())
                        .writeMask(0xff).reference(Math.max(0, Math.min(255, state.getBackStencilReference())));
            }
            VkPipelineColorBlendAttachmentState.Buffer attachment = VkPipelineColorBlendAttachmentState.calloc(attachments.colors.length, stack);
            VulkanBlendState blending = state == null ? null : new VulkanBlendState(state);
            for (int i = 0; i < attachments.colors.length; i++) {
                attachment.get(i).colorWriteMask(VK_COLOR_COMPONENT_R_BIT | VK_COLOR_COMPONENT_G_BIT
                        | VK_COLOR_COMPONENT_B_BIT | VK_COLOR_COMPONENT_A_BIT);
                if (blending != null) {
                    attachment.get(i).blendEnable(blending.enabled)
                            .srcColorBlendFactor(blending.sourceColor).dstColorBlendFactor(blending.destinationColor)
                            .srcAlphaBlendFactor(blending.sourceAlpha).dstAlphaBlendFactor(blending.destinationAlpha)
                            .colorBlendOp(blending.colorOperation).alphaBlendOp(blending.alphaOperation);
                    if (!state.isColorWrite()) {
                        attachment.get(i).colorWriteMask(0);
                    }
                }
            }
            VkPipelineColorBlendStateCreateInfo blend = VkPipelineColorBlendStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_COLOR_BLEND_STATE_CREATE_INFO).pAttachments(attachment);
            VkPipelineDynamicStateCreateInfo dynamic = VkPipelineDynamicStateCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_PIPELINE_DYNAMIC_STATE_CREATE_INFO)
                    .pDynamicStates(stack.ints(VK_DYNAMIC_STATE_VIEWPORT, VK_DYNAMIC_STATE_SCISSOR));
            VkGraphicsPipelineCreateInfo.Buffer info = VkGraphicsPipelineCreateInfo.calloc(1, stack);
            info.get(0).sType(VK_STRUCTURE_TYPE_GRAPHICS_PIPELINE_CREATE_INFO).pStages(stages)
                    .pVertexInputState(vertexInput).pInputAssemblyState(assembly).pViewportState(viewport)
                    .pRasterizationState(raster).pMultisampleState(multisample).pColorBlendState(blend)
                    .pDepthStencilState(depthState).pDynamicState(dynamic).layout(layout).renderPass(compatiblePass).subpass(0);
            if (patches) {
                VkPipelineTessellationDomainOriginStateCreateInfo origin =
                        VkPipelineTessellationDomainOriginStateCreateInfo.calloc(stack).sType$Default()
                                .domainOrigin(VK11.VK_TESSELLATION_DOMAIN_ORIGIN_LOWER_LEFT);
                // This counts input vertices. The control shader specifies its own output size.
                info.get(0).pTessellationState(VkPipelineTessellationStateCreateInfo.calloc(stack)
                        .sType$Default().pNext(origin.address()).patchControlPoints(patchVertices));
            }
            LongBuffer value = stack.mallocLong(1);
            check(vkCreateGraphicsPipelines(device, pipelineCache, info, null, value), "vkCreateGraphicsPipelines");
            Pipeline result = new Pipeline();
            result.pipeline = value.get(0);
            result.depthWrite = state != null && state.isDepthTest() && state.isDepthWrite();
            result.vertexLayout = vertexLayout;
            result.attachments = attachments;
            result.depthFormat = depthFormat;
            track(result);
            return result;
        }
    }

    private static int compare(RenderState.TestFunction function) {
        switch (function) {
            case Never:
                return VK_COMPARE_OP_NEVER;
            case Equal:
                return VK_COMPARE_OP_EQUAL;
            case Less:
                return VK_COMPARE_OP_LESS;
            case LessOrEqual:
                return VK_COMPARE_OP_LESS_OR_EQUAL;
            case Greater:
                return VK_COMPARE_OP_GREATER;
            case GreaterOrEqual:
                return VK_COMPARE_OP_GREATER_OR_EQUAL;
            case NotEqual:
                return VK_COMPARE_OP_NOT_EQUAL;
            default:
                return VK_COMPARE_OP_ALWAYS;
        }
    }

    Map<String, Integer> vertexLocations(RGIShaderProgram program) {
        return own(program, ShaderProgram.class).vertexLocations;
    }

    Set<String> usedParameters(RGIShaderProgram program) {
        return own(program, ShaderProgram.class).usedParameters;
    }

    VulkanParameterLayout parameters(RGIShaderProgram program) {
        return own(program, ShaderProgram.class).parameters;
    }

    List<String> sampledUniforms(RGIShaderProgram program) {
        List<String> samples = imageUniforms(program, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER);
        samples.addAll(own(program, ShaderProgram.class).indexedInputs.keySet());
        return samples;
    }

    Map<String, VulkanTextureTable.Input> indexedInputs(RGIShaderProgram program) {
        return own(program, ShaderProgram.class).indexedInputs;
    }

    VulkanTextureTable textureTable() {
        return textureTable;
    }

    int textureIndex(VulkanTextureTable.Kind kind, RGITexture texture, RGISampler sampler) {
        Sampled image = own(texture, Sampled.class);
        Sampler sampling = own(sampler, Sampler.class);
        boolean shadow = kind == VulkanTextureTable.Kind.SHADOW_2D;
        if (image.viewType != kind.view || image.samples != 1 || image.format == VK_FORMAT_R32_UINT
                || shadow != sampling.comparison || shadow && (image.aspect & VK_IMAGE_ASPECT_DEPTH_BIT) == 0) {
            throw new IllegalArgumentException("Texture or comparison mode does not match indexed " + kind.type);
        }
        return textureTable.acquire(kind, image, sampling, image.view, sampling.sampler, deviceStack);
    }

    int sampledViewType(RGIShaderProgram program, String name) {
        ShaderProgram shader = own(program, ShaderProgram.class);
        VulkanTextureTable.Input indexed = shader.indexedInputs.get(name);
        if (indexed != null) {
            return indexed.kind.view;
        }
        Integer slot = shader.bindingNames.get(name);
        if (slot == null || shader.bindings.get(slot).descriptorType != VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER) {
            throw new IllegalArgumentException("Unknown sampled texture " + name);
        }
        return shader.bindings.get(slot).imageViewType;
    }

    List<String> storageUniforms(RGIShaderProgram program) {
        return imageUniforms(program, VK_DESCRIPTOR_TYPE_STORAGE_IMAGE);
    }

    private List<String> imageUniforms(RGIShaderProgram program, int type) {
        List<String> names = new ArrayList<>();
        for (VulkanShaderReflection.Binding binding : own(program, ShaderProgram.class).bindings) {
            if (binding.descriptorType != type) {
                continue;
            }
            names.add(binding.names.iterator().next());
        }
        return names;
    }

    List<VulkanShaderReflection.Binding> bufferBlocks(RGIShaderProgram program) {
        ShaderProgram shader = own(program, ShaderProgram.class);
        List<VulkanShaderReflection.Binding> blocks = new ArrayList<>();
        for (VulkanShaderReflection.Binding binding : shader.bindings) {
            if ((binding.descriptorType == VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER
                    || binding.descriptorType == VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                    && !binding.names.contains(VulkanParameterLayout.BLOCK_NAME)) {
                blocks.add(binding);
            }
        }
        return blocks;
    }

    boolean supportsBlockCompression() {
        return blockCompression;
    }

    boolean supportsGeometryShaders() {
        return geometryShaders;
    }

    boolean supportsTessellationShaders() {
        return tessellationShaders;
    }

    boolean supportsIndirect(boolean count) {
        return count ? indirectCount : indirectFirstInstance;
    }

    boolean supportsDepthTexture(Image.Format format) {
        outsidePass();
        try (MemoryStack stack = deviceStack.push()) {
            VkFormatProperties properties = VkFormatProperties.calloc(stack);
            vkGetPhysicalDeviceFormatProperties(physical, depthFormat(format), properties);
            int required = VK_FORMAT_FEATURE_DEPTH_STENCIL_ATTACHMENT_BIT | VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT;
            return (properties.optimalTilingFeatures() & required) == required;
        }
    }

    boolean supportsTemporalReconstruction() {
        return extendedStorageFormats && perStageDescriptors[0] >= 16 && perStageDescriptors[3] >= 6
                && perSetDescriptors[0] >= 16 && perSetDescriptors[3] >= 6;
    }

    boolean supportsFloatTextures(boolean half, boolean filtering) {
        int[] formats = half ? new int[]{VK_FORMAT_R16_SFLOAT, VK_FORMAT_R16G16_SFLOAT, VK_FORMAT_R16G16B16A16_SFLOAT}
                : new int[]{VK_FORMAT_R32_SFLOAT, VK_FORMAT_R32G32_SFLOAT, VK_FORMAT_R32G32B32A32_SFLOAT};
        int required = VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT | (filtering ? VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT : 0);
        try (MemoryStack stack = deviceStack.push()) {
            VkFormatProperties properties = VkFormatProperties.calloc(stack);
            for (int format : formats) {
                vkGetPhysicalDeviceFormatProperties(physical, format, properties);
                if ((properties.optimalTilingFeatures() & required) != required) {
                    return false;
                }
            }
        }
        return true;
    }

    void clearAttachments(boolean color, boolean depth, boolean stencil, com.jme3.math.ColorRGBA value) {
        pass();
        int aspects = target.depth == null ? 0 : (depth ? VK_IMAGE_ASPECT_DEPTH_BIT : 0)
                | (stencil && target.depthFormat == Image.Format.Depth24Stencil8 ? VK_IMAGE_ASPECT_STENCIL_BIT : 0);
        if (depth && target.depth != null) {
            target.depth.depthSnapshotValid = false;
        }
        int colorCount = color ? target.colors.length : 0;
        int count = colorCount + (aspects != 0 ? 1 : 0);
        if (count == 0 || clipWidth == 0 || clipHeight == 0) {
            return;
        }
        if (parallelPass) {
            parallelRecorder.clear(colorCount, aspects, value.r, value.g, value.b, value.a,
                    clipX, clipY, clipWidth, clipHeight);
            return;
        }
        try (MemoryStack stack = deviceStack.push()) {
            VkClearAttachment.Buffer attachments = VkClearAttachment.calloc(count, stack);
            for (int i = 0; i < colorCount; i++) {
                attachments.get(i).aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).colorAttachment(i)
                        .clearValue().color().float32(0, value.r).float32(1, value.g).float32(2, value.b).float32(3, value.a);
            }
            if (aspects != 0) {
                attachments.get(colorCount).aspectMask(aspects).clearValue().depthStencil().depth(1).stencil(0);
            }
            VkClearRect.Buffer rect = VkClearRect.calloc(1, stack);
            rect.get(0).rect().offset().set(clipX, clipY);
            rect.get(0).rect().extent().set(clipWidth, clipHeight);
            rect.get(0).layerCount(1);
            vkCmdClearAttachments(commands, attachments, rect);
        }
    }

    void viewport(int x, int y, int width, int height, float near, float far) {
        pass();
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("Viewport dimensions must be positive");
        }
        if (boundViewportX == x && boundViewportY == y && boundViewportWidth == width
                && boundViewportHeight == height && boundViewportNear == near && boundViewportFar == far) {
            return;
        }
        boundViewportX = x;
        boundViewportY = y;
        boundViewportWidth = width;
        boundViewportHeight = height;
        boundViewportNear = near;
        boundViewportFar = far;
        if (parallelPass) {
            parallelRecorder.viewport(x, y, width, height, near, far);
            return;
        }
        try (MemoryStack stack = deviceStack.push()) {
            VkViewport.Buffer viewport = VkViewport.calloc(1, stack);
            viewport.get(0).x(x).y(y).width(width).height(height).minDepth(near).maxDepth(far);
            vkCmdSetViewport(commands, 0, viewport);
        }
    }

    void clipRect(int x, int y, int width, int height) {
        pass();
        if (width < 0 || height < 0) {
            throw new IllegalArgumentException("Clip dimensions cannot be negative");
        }
        int nextX = Math.max(0, Math.min(target.width, x));
        int nextY = Math.max(0, Math.min(target.height, y));
        int nextWidth = (int) Math.max(0, Math.min((long) target.width, (long) x + width) - nextX);
        int nextHeight = (int) Math.max(0, Math.min((long) target.height, (long) y + height) - nextY);
        if (clipX == nextX && clipY == nextY && clipWidth == nextWidth && clipHeight == nextHeight) {
            return;
        }
        clipX = nextX;
        clipY = nextY;
        clipWidth = nextWidth;
        clipHeight = nextHeight;
        if (parallelPass) {
            parallelRecorder.scissor(clipX, clipY, clipWidth, clipHeight);
            return;
        }
        try (MemoryStack stack = deviceStack.push()) {
            VkRect2D.Buffer rect = VkRect2D.calloc(1, stack);
            rect.get(0).offset().set(clipX, clipY);
            rect.get(0).extent().set(clipWidth, clipHeight);
            vkCmdSetScissor(commands, 0, rect);
        }
    }

    private static int stencil(RenderState.StencilOperation operation) {
        switch (operation) {
            case Keep:
                return VK_STENCIL_OP_KEEP;
            case Zero:
                return VK_STENCIL_OP_ZERO;
            case Replace:
                return VK_STENCIL_OP_REPLACE;
            case Increment:
                return VK_STENCIL_OP_INCREMENT_AND_CLAMP;
            case IncrementWrap:
                return VK_STENCIL_OP_INCREMENT_AND_WRAP;
            case Decrement:
                return VK_STENCIL_OP_DECREMENT_AND_CLAMP;
            case DecrementWrap:
                return VK_STENCIL_OP_DECREMENT_AND_WRAP;
            case Invert:
                return VK_STENCIL_OP_INVERT;
            default:
                throw new UnsupportedOperationException("Unsupported stencil operation " + operation);
        }
    }

    @Override
    public void RGIBeginResourcePass(RGIRenderTarget resource, float red, float green, float blue, float alpha) {
        beginPass(resource, red, green, blue, alpha, true, false);
    }

    void beginImportedPass(RGIRenderTarget resource, int clearMask, com.jme3.math.ColorRGBA color) {
        Target next = own(resource, Target.class);
        boolean clearAll = clearMask != 0 && (next.colors.length == 0 || (clearMask & 1) != 0)
                && (next.depth == null || (clearMask & 2) != 0)
                && (next.depthFormat != Image.Format.Depth24Stencil8 || (clearMask & 4) != 0);
        beginPass(resource, color.r, color.g, color.b, color.a, clearAll, true);
        if (clearMask != 0 && !clearAll) {
            // Partial aspect clears preserve the other attachments. The full
            // target scissor is still active until legacy draw state is restored.
            clearAttachments((clearMask & 1) != 0, (clearMask & 2) != 0, (clearMask & 4) != 0, color);
        }
    }

    private void beginPass(RGIRenderTarget resource, float red, float green, float blue, float alpha,
            boolean clearAttachments, boolean imported) {
        outsidePass();
        Target next = own(resource, Target.class);
        if (imported) {
            // Legacy binding prepares color and depth together. Explicit RGI
            // callers still own their access transition and its validation.
            next.access = RGIAccess.COLOR_ATTACHMENT;
        } else if (next.access != RGIAccess.COLOR_ATTACHMENT) {
            throw new IllegalStateException("Transition the target to COLOR_ATTACHMENT first");
        }
        transitionAttachments(next, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL, true);
        if (clearAttachments && next.depth != null) {
            next.depth.depthSnapshotValid = false;
        }
        for (int i = 0; i < next.colors.length; i++) {
            Sampled color = next.colors[i];
            color.mipmapsDirty = next.generateMipmaps && next.levels[i] == 0;
        }
        // Unknown targets use worker packets. Previously short targets can
        // record directly; a growing pass finishes inline and enables packets
        // on its next use. This heuristic never caches or omits scene work.
        parallelPass = parallelRecorder != null && (parallelPasses || next.maximumDrawCalls < 0
                || next.maximumDrawCalls >= recordingBatchDraws);
        primaryParallelPass = parallelPass && parallelPasses
                && next.maximumDrawCalls >= 0 && next.maximumDrawCalls < recordingBatchDraws;
        if (primaryParallelPass) {
            prepareParallelSegment();
        } else {
            record();
            if (parallelPasses && parallelRecorder != null) {
                // Finish earlier primary packets before reusing the packet queue
                // for this large pass's independently recorded secondary chunks.
                parallelRecorder.collectCompletedPasses(true);
            }
        }
        passDrawCalls = 0;
        try (MemoryStack stack = deviceStack.push()) {
            int colorCount = next.colors.length;
            VkClearValue.Buffer clear = VkClearValue.calloc(colorCount + (next.depth == null ? 0 : 1), stack);
            for (int i = 0; i < colorCount; i++) {
                clear.get(i).color().float32(0, red).float32(1, green).float32(2, blue).float32(3, alpha);
            }
            if (next.depth != null) {
                clear.get(colorCount).depthStencil().depth(1).stencil(0);
            }
            long selectedPass = clearAttachments ? next.renderPass
                    : renderPass(next.attachments, false);
            VkRenderPassBeginInfo begin = VkRenderPassBeginInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_RENDER_PASS_BEGIN_INFO).renderPass(selectedPass)
                    .framebuffer(next.framebuffer).pClearValues(clear);
            begin.renderArea().extent().set(next.width, next.height);
            if (!parallelPass) {
                vkCmdBeginRenderPass(commands, begin, VK_SUBPASS_CONTENTS_INLINE);
            } else {
                invalidateNativeGraphicsBindings();
                if (primaryParallelPass) {
                    finishPrimarySegment(commandSlots[recordingSlot]);
                }
                parallelRecorder.begin(commands, recordingSlot, recordingEpoch,
                        begin, next.width, next.height, primaryParallelPass);
            }
        }
        target = next;
        viewport(0, 0, next.width, next.height, 0, 1);
        clipRect(0, 0, next.width, next.height);
        // Keep per-pass API validation separate from persistent native bindings.
        pipeline = null;
        vertex = null;
        index = null;
        textureBound = false;
    }

    @Override
    public void RGIBindPipelineResource(RGIPipeline resource) {
        pass();
        Pipeline next = own(resource, Pipeline.class);
        bindGraphicsPipeline(next);
    }

    private void bindGraphicsPipeline(Pipeline next) {
        if (collector != null) {
            collector.used(next);
        }
        if (pipeline == next) {
            return;
        }
        validatePipelineTarget(next);
        pipeline = next;
        if (next.depthWrite && target.depth != null) {
            target.depth.depthSnapshotValid = false;
        }
        if (!parallelPass) {
            if (boundGraphicsPipeline != pipeline.pipeline) {
                vkCmdBindPipeline(commands, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline.pipeline);
                boundGraphicsPipeline = pipeline.pipeline;
            }
        } else {
            parallelRecorder.pipeline(pipeline.pipeline);
        }
    }

    @Override
    public void RGIBindTextureResource(RGITexture resource) {
        pass();
        Sampled image = own(resource, Sampled.class);
        graphicsDescriptor(pipelineLayout, image.bindings.descriptor, -1, 0);
        textureBound = true;
    }

    private void graphicsDescriptor(long layout, long descriptor, int dynamicOffset, long table) {
        if (boundGraphicsLayout == layout && boundGraphicsDescriptor == descriptor && boundGraphicsOffset == dynamicOffset) {
            return;
        }
        boundGraphicsLayout = layout;
        boundGraphicsDescriptor = descriptor;
        boundGraphicsOffset = dynamicOffset;
        if (parallelPass) {
            parallelRecorder.descriptor(layout, descriptor, dynamicOffset, table);
            return;
        }
        try (MemoryStack stack = deviceStack.push()) {
            // These scalar arguments are consumed synchronously by Vulkan. Avoid
            // constructing two NIO buffer views for each changed draw binding.
            long arguments = stack.nmalloc(Long.BYTES, table == 0 ? 16 : 24);
            MemoryUtil.memPutLong(arguments, descriptor);
            if (table != 0) {
                MemoryUtil.memPutLong(arguments + Long.BYTES, table);
            }
            long offsets = arguments + (table == 0 ? 8 : 16);
            if (dynamicOffset >= 0) {
                MemoryUtil.memPutInt(offsets, dynamicOffset);
            }
            nvkCmdBindDescriptorSets(commands, VK_PIPELINE_BIND_POINT_GRAPHICS, layout,
                    0, table == 0 ? 1 : 2, arguments, dynamicOffset < 0 ? 0 : 1,
                    dynamicOffset < 0 ? 0 : offsets);
        }
    }

    @Override
    public void RGIBindVertexBufferResource(RGIBuffer resource, long offset) {
        pass();
        vertex = own(resource, Buffer.class);
        if ((vertex.nativeUsage & VK_BUFFER_USAGE_VERTEX_BUFFER_BIT) == 0 || offset < 0 || offset >= vertex.size || (offset & 3) != 0) {
            throw new IllegalArgumentException("Invalid vertex buffer binding");
        }
        bindVertexStream(0, vertex.buffer, offset);
    }

    private void bindVertexStream(int slot, long buffer, long offset) {
        if (!updateVertexStream(slot, buffer, offset)) {
            return;
        }
        if (parallelPass) {
            parallelRecorder.vertex(slot, buffer, offset);
            return;
        }
        try (MemoryStack stack = deviceStack.push()) {
            vkCmdBindVertexBuffers(commands, slot, stack.longs(buffer), stack.longs(offset));
        }
    }

    private boolean updateVertexStream(int slot, long buffer, long offset) {
        if (slot >= boundVertexBuffers.length) {
            boundVertexBuffers = Arrays.copyOf(boundVertexBuffers, slot + 1);
            boundVertexOffsets = Arrays.copyOf(boundVertexOffsets, slot + 1);
        }
        if (boundVertexBuffers[slot] == buffer && boundVertexOffsets[slot] == offset) {
            return false;
        }
        boundVertexBuffers[slot] = buffer;
        boundVertexOffsets[slot] = offset;
        // Low-level bindings must invalidate the high-level input fast path too.
        boundVertexInput = null;
        return true;
    }

    private void bindVertexStreams(Pipeline pso, VertexInput input) {
        bindVertexStreams(pso, input, input.streams, input.offsets);
    }

    private void bindVertexStreams(Pipeline pso, VertexInput input, Buffer[] streams, long[] streamOffsets) {
        // Both explicit and prepared callers check stream liveness before binding.
        if (boundVertexInput == input && boundVertexPipeline == pso) {
            return;
        }
        if (parallelPass) {
            for (int i = 0; i < streams.length; i++) {
                Buffer stream = streams[i];
                bindVertexStream(pso.vertexLayout.streams.get(i).binding, stream.buffer, streamOffsets[i]);
            }
            boundVertexInput = input;
            boundVertexPipeline = pso;
            return;
        }
        // Batch consecutive dirty bindings without filling sparse layout slots.
        try (MemoryStack stack = deviceStack.push()) {
            LongBuffer buffers = stack.mallocLong(streams.length);
            LongBuffer offsets = stack.mallocLong(streams.length);
            int first = -1;
            int count = 0;
            for (int i = 0; i < streams.length; i++) {
                Buffer stream = streams[i];
                int slot = pso.vertexLayout.streams.get(i).binding;
                boolean changed = updateVertexStream(slot, stream.buffer, streamOffsets[i]);
                if (count != 0 && (!changed || slot != first + count)) {
                    vkCmdBindVertexBuffers(commands, first, buffers.flip(), offsets.flip());
                    buffers.clear();
                    offsets.clear();
                    count = 0;
                }
                if (changed) {
                    if (count == 0) {
                        first = slot;
                    }
                    buffers.put(stream.buffer);
                    offsets.put(streamOffsets[i]);
                    count++;
                }
            }
            if (count != 0) {
                vkCmdBindVertexBuffers(commands, first, buffers.flip(), offsets.flip());
            }
        }
        boundVertexInput = input;
        boundVertexPipeline = pso;
    }

    @Override
    public void RGIBindIndexBufferResource(RGIBuffer resource, long offset, RGIIndexType type) {
        pass();
        Buffer next = own(resource, Buffer.class);
        validateIndexBinding(next, offset, type);
        bindIndexBuffer(next, offset, type);
    }

    private static void validateIndexBinding(Buffer next, long offset, RGIIndexType type) {
        if (type == null || (next.nativeUsage & VK_BUFFER_USAGE_INDEX_BUFFER_BIT) == 0
                || offset < 0 || offset >= next.size || offset % type.byteSize != 0) {
            throw new IllegalArgumentException("Invalid index buffer binding");
        }
    }

    private void bindIndexBuffer(Buffer next, long offset, RGIIndexType type) {
        if (index == next && indexOffset == offset && indexType == type) {
            return;
        }
        index = next;
        indexOffset = offset;
        indexType = type;
        int nativeType = type == RGIIndexType.UINT16 ? VK_INDEX_TYPE_UINT16 : VK_INDEX_TYPE_UINT32;
        if (!parallelPass) {
            if (boundIndexBuffer != index.buffer || boundIndexOffset != offset || boundIndexType != type) {
                vkCmdBindIndexBuffer(commands, index.buffer, offset, nativeType);
                boundIndexBuffer = index.buffer;
                boundIndexOffset = offset;
                boundIndexType = type;
            }
        } else {
            parallelRecorder.index(index.buffer, offset, nativeType);
        }
    }

    @Override
    public void RGIDrawIndexedResource(int count, int instances, int firstIndex, int baseVertex, int firstInstance) {
        pass();
        if (pipeline == null || vertex == null || index == null || !textureBound) {
            throw new IllegalStateException("Bind pipeline, vertex/index buffers and texture before drawing");
        }
        validateIndexedDraw(count, instances, firstIndex, firstInstance);
        graphicsIndexedDraw(count, instances, firstIndex, baseVertex, firstInstance);
    }

    private void graphicsIndexedDraw(int count, int instances, int firstIndex, int baseVertex, int firstInstance) {
        passDrawCalls++;
        if (!parallelPass) {
            vkCmdDrawIndexed(commands, count, instances, firstIndex, baseVertex, firstInstance);
        } else {
            parallelRecorder.draw(true, count, instances, firstIndex, baseVertex, firstInstance);
        }
    }

    private void continueGrowingPass() {
        java.util.concurrent.CompletableFuture<VkCommandBuffer> result = parallelRecorder.continuePrimaryPass(
                nativeCommandGeneration, renderPass(target.attachments, false));
        commandSlots[recordingSlot].orderedCommands.add(result);
    }

    private void validateIndexedDraw(int count, int instances, int firstIndex, int firstInstance) {
        if (count < 0 || instances < 0 || firstIndex < 0 || firstInstance < 0
                || indexOffset + ((long) firstIndex + count) * indexType.byteSize > index.size) {
            throw new IllegalArgumentException("Invalid indexed draw range");
        }
    }

    @Override
    public void RGIEndResourcePass() {
        pass();
        if (parallelPass) {
            try {
                if (primaryParallelPass) {
                    java.util.concurrent.CompletableFuture<VkCommandBuffer> result = parallelRecorder.endPrimaryPass(nativeCommandGeneration);
                    if (result != null) {
                        commandSlots[recordingSlot].orderedCommands.add(result);
                    }
                } else {
                    parallelRecorder.end();
                }
                // Executing secondary commands invalidates primary graphics state.
                invalidateNativeGraphicsBindings();
            } catch (RuntimeException | Error failure) {
                commandQueue.fail(failure);
                throw failure;
            }
        } else if (parallelRecorder != null && passDrawCalls != 0) {
            parallelRecorder.recordedInlinePass();
        }
        if (!primaryParallelPass) {
            vkCmdEndRenderPass(commands);
        }
        target.maximumDrawCalls = Math.max(target.maximumDrawCalls, passDrawCalls);
        target = null;
        parallelPass = false;
        primaryParallelPass = false;
    }

    @Override
    public void RGITransitionResource(RGIRenderTarget resource, RGIAccess access) {
        outsidePass();
        Target image = own(resource, Target.class);
        if (access == null) {
            throw new IllegalArgumentException("Access is required");
        }
        // Explicit target transitions affect color; depth is prepared at beginPass.
        transitionAttachments(image, access == RGIAccess.COLOR_ATTACHMENT
                ? VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL : VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, false);
        image.access = access;
    }

    @Override
    public void RGIReadRenderTargetResource(RGIRenderTarget resource, ByteBuffer destination) {
        Target renderTarget = own(resource, Target.class);
        readTarget(resource, destination, Image.Format.RGBA8, 0, 0, renderTarget.width, renderTarget.height);
    }

    void readTarget(RGIRenderTarget resource, ByteBuffer destination, Image.Format format, int x, int y, int width, int height) {
        outsidePass();
        Target renderTarget = own(resource, Target.class);
        boolean depth = format == Image.Format.Depth32F;
        Sampled image = depth ? renderTarget.depth : renderTarget.colors.length == 0 ? null : renderTarget.colors[0];
        boolean halfToFloat = image != null && format == Image.Format.RGBA32F
                && image.format == VK_FORMAT_R16G16B16A16_SFLOAT;
        boolean halfToBytes = image != null && (format == Image.Format.RGBA8 || format == Image.Format.RGB8)
                && image.format == VK_FORMAT_R16G16B16A16_SFLOAT;
        if (image == null || !depth && !halfToFloat && !halfToBytes && image.format != VulkanAttachmentLayout.colorFormat(format)) {
            throw new UnsupportedOperationException("Readback requires a matching selected attachment");
        }
        int attachment = depth ? renderTarget.colors.length : 0;
        if (x < 0 || y < 0 || width < 1 || height < 1
                || (long) x + width > renderTarget.width || (long) y + height > renderTarget.height) {
            throw new IllegalArgumentException("Readback viewport must be inside the selected attachment");
        }
        if (image.samples != 1) {
            throw new UnsupportedOperationException("Resolve a multisample framebuffer before CPU readback");
        }
        int size = Math.multiplyExact(Math.multiplyExact(width, height), format.getBitsPerPixel() / 8);
        int nativeSize = depth ? Math.multiplyExact(Math.multiplyExact(width, height),
                VulkanDepthReadback.bytesPerPixel(image.format))
                : halfToFloat || halfToBytes ? Math.multiplyExact(Math.multiplyExact(width, height), 8)
                : format == Image.Format.RGB8 ? Math.multiplyExact(Math.multiplyExact(width, height), 4) : size;
        if (renderTarget.access != RGIAccess.TRANSFER_SOURCE || destination == null
                || !destination.isDirect() || destination.isReadOnly() || destination.remaining() < size) {
            throw new IllegalArgumentException("A transfer-source target and sufficient destination are required");
        }
        Buffer readback = allocateBuffer(nativeSize, VK_BUFFER_USAGE_TRANSFER_DST_BIT);
        track(readback);
        Throwable readFailure = null;
        try (MemoryStack stack = deviceStack.push()) {
            record();
            VkBufferImageCopy.Buffer region = VkBufferImageCopy.calloc(1, stack);
            region.get(0).imageSubresource().aspectMask(depth ? VK_IMAGE_ASPECT_DEPTH_BIT : image.aspect)
                    .mipLevel(renderTarget.levels[attachment]).baseArrayLayer(renderTarget.layers[attachment]).layerCount(1);
            region.get(0).imageOffset().set(x, y, 0);
            region.get(0).imageExtent().set(width, height, 1);
            vkCmdCopyImageToBuffer(commands, image.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, readback.buffer, region);
            VkBufferMemoryBarrier.Buffer hostRead = VkBufferMemoryBarrier.calloc(1, stack);
            hostRead.get(0).sType(VK_STRUCTURE_TYPE_BUFFER_MEMORY_BARRIER)
                    .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).dstAccessMask(VK_ACCESS_HOST_READ_BIT)
                    .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                    .buffer(readback.buffer).offset(0).size(nativeSize);
            vkCmdPipelineBarrier(commands, VK_PIPELINE_STAGE_TRANSFER_BIT,
                    VK_PIPELINE_STAGE_HOST_BIT, 0, null, hostRead, null);
            RGIWaitResourceCommands();
            PointerBuffer mapped = stack.mallocPointer(1);
            check(vkMapMemory(device, readback.memory, 0, nativeSize, 0, mapped), "vkMapMemory(readback)");
            try {
                ByteBuffer pixels = MemoryUtil.memByteBuffer(mapped.get(0), nativeSize);
                ByteBuffer output = destination.duplicate();
                if (depth) {
                    VulkanDepthReadback.copyFloats(pixels, image.format, output, Math.multiplyExact(width, height));
                } else if (halfToFloat || halfToBytes) {
                    pixels.order(ByteOrder.nativeOrder());
                    output.order(ByteOrder.nativeOrder());
                    int components = Math.multiplyExact(Math.multiplyExact(width, height), 4);
                    for (int component = 0; component < components; component++) {
                        float value = com.jme3.math.FastMath.convertHalfToFloat(pixels.getShort());
                        if (halfToFloat) {
                            output.putFloat(value);
                        } else if (format == Image.Format.RGBA8 || component % 4 != 3) {
                            int normalized = Math.round(Math.max(0, Math.min(1, value)) * 255);
                            output.put((byte) normalized);
                        }
                    }
                } else if (format == Image.Format.RGB8) {
                    // Native RGB8 compatibility storage contains four bytes per
                    // texel. Strip alpha only after the complete GPU copy.
                    for (int pixel = 0; pixel < width * height; pixel++) {
                        output.put(pixels.get()).put(pixels.get()).put(pixels.get());
                        pixels.get();
                    }
                } else {
                    output.put(pixels);
                    if (image.opaqueAlpha && format == Image.Format.RGBA8) {
                        for (int alpha = destination.position() + 3; alpha < destination.position() + size; alpha += 4) {
                            destination.put(alpha, (byte) 255);
                        }
                    }
                }
            } finally {
                vkUnmapMemory(device, readback.memory);
            }
        } catch (RuntimeException | Error failure) {
            readFailure = failure;
            throw failure;
        } finally {
            releaseTemporary(readback, readFailure);
        }
    }

    /** Preserve a depth input while a read-only-depth draw keeps its original attachment. */
    RGITexture sampleDepthSnapshot(RGIRenderTarget resource) {
        outsidePass();
        Target from = own(resource, Target.class);
        Sampled source = from.depth;
        if (source == null || source.aspect != VK_IMAGE_ASPECT_DEPTH_BIT || source.samples != 1
                || source.viewType != VK_IMAGE_VIEW_TYPE_2D || source.levels != 1 || source.layers != 1) {
            throw new UnsupportedOperationException("Depth feedback snapshot requires a single-sample 2D depth image");
        }
        if (source.depthSnapshot == null) {
            Sampled snapshot = new Sampled();
            snapshot.owner = resourceOwner;
            snapshot.format = source.format;
            snapshot.aspect = source.aspect;
            try (MemoryStack stack = deviceStack.push()) {
                allocateImage(snapshot, source.width, source.height, VK_IMAGE_USAGE_SAMPLED_BIT
                        | VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT);
                createImageBindings(snapshot, stack);
                // Private child storage shares the parent's retirement prefix.
                source.depthSnapshot = snapshot;
            } catch (RuntimeException | Error failure) {
                freeImage(snapshot);
                throw failure;
            }
        }
        Sampled snapshot = source.depthSnapshot;
        if (!source.depthSnapshotValid) {
            transition(source, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
            transition(snapshot, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
            try (MemoryStack stack = deviceStack.push()) {
                record();
                VkImageCopy.Buffer copy = VkImageCopy.calloc(1, stack);
                copy.get(0).srcSubresource().aspectMask(VK_IMAGE_ASPECT_DEPTH_BIT).layerCount(1);
                copy.get(0).dstSubresource().aspectMask(VK_IMAGE_ASPECT_DEPTH_BIT).layerCount(1);
                copy.get(0).extent().set(source.width, source.height, 1);
                vkCmdCopyImage(commands, source.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                        snapshot.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, copy);
            }
            transition(snapshot, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            source.depthSnapshotValid = true;
        }
        return snapshot;
    }

    RGITexture sampleRenderTarget(RGIRenderTarget resource) {
        return sampleRenderTarget(resource, 0);
    }

    RGITexture sampleRenderTarget(RGIRenderTarget resource, int attachment) {
        outsidePass();
        Target renderTarget = own(resource, Target.class);
        Sampled image = attachment < 0 ? renderTarget.depth : renderTarget.colors[attachment];
        if (image == null || image.aspect == (VK_IMAGE_ASPECT_DEPTH_BIT | VK_IMAGE_ASPECT_STENCIL_BIT)) {
            throw new UnsupportedOperationException("A separately sampleable framebuffer attachment is required");
        }
        transition(image, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        renderTarget.access = null;
        return image;
    }

    @Override
    public void RGISubmitResourceCommands() {
        outsidePass();
        commandQueue.submit();
        commands = null;
    }

    @Override
    public void RGIWaitResourceCommands() {
        outsidePass();
        commandQueue.waitIdle();
        commands = null;
        releaseResolveFramebuffers();
    }

    private void releaseResolveFramebuffers() {
        for (long framebuffer : pendingResolveFramebuffers) {
            vkDestroyFramebuffer(device, framebuffer, null);
        }
        pendingResolveFramebuffers.clear();
    }

    @Override
    public RGIGpuCompletion RGISubmitGpuCompletion() {
        outsidePass();
        RGIGpuCompletion result = commandQueue.submitCompletion();
        commands = null;
        return result;
    }

    private void checkCompletionAccess() {
        checkThread();
        if (target != null) {
            throw new IllegalStateException("End the resource pass before observing GPU completion");
        }
    }

    @Override
    public RGIGpuCompletion.Status RGIPollGpuCompletion(RGIGpuCompletion completion) {
        checkCompletionAccess();
        return commandQueue.await(completion, 0);
    }

    @Override
    public RGIGpuCompletion.Status RGIWaitGpuCompletion(RGIGpuCompletion completion, long timeoutNanos) {
        checkCompletionAccess();
        return commandQueue.await(completion, timeoutNanos);
    }

    @Override
    public void RGIRetireGpuCompletion(RGIGpuCompletion completion) {
        checkCompletionAccess();
        commandQueue.retire(completion);
    }

    private void freeBuffer(Buffer buffer) {
        // Upload/readback-only storage is never referenced by cached graphics
        // groups. Releasing it must not invalidate otherwise live pass buffers.
        int passUsage = VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT | VK_BUFFER_USAGE_STORAGE_BUFFER_BIT
                | VK_BUFFER_USAGE_VERTEX_BUFFER_BIT | VK_BUFFER_USAGE_INDEX_BUFFER_BIT | VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT;
        if ((buffer.nativeUsage & passUsage) != 0) {
            nativeCommandGeneration++;
        }
        if (buffer.contents != null) {
            bufferContentBytes -= buffer.contents.capacity();
            buffer.contents = null;
        }
        if (buffer.mapped != 0) {
            vkUnmapMemory(device, buffer.memory);
            buffer.mapped = 0;
        }
        if (buffer.buffer != 0) {
            vkDestroyBuffer(device, buffer.buffer, null);
        }
        if (buffer.memory != 0) {
            vkFreeMemory(device, buffer.memory, null);
        }
    }

    private void freeTarget(Target target) {
        nativeCommandGeneration++;
        if (target.framebuffer != 0) {
            vkDestroyFramebuffer(device, target.framebuffer, null);
        }
        if (target.ownsImages && target.colors != null) {
            for (Sampled color : target.colors) {
                if (color != null && resources.remove(color)) {
                    freeImage(color);
                }
            }
        }
        if (target.ownsImages && target.depth != null && resources.remove(target.depth)) {
            freeImage(target.depth);
        }
    }

    private void freeImage(ImageResource image) {
        nativeCommandGeneration++;
        if (textureTable != null) {
            textureTable.release(image, true);
        }
        if (image instanceof Sampled) {
            Sampled sampled = (Sampled) image;
            if (sampled.depthSnapshot != null) {
                freeImage(sampled.depthSnapshot);
                sampled.depthSnapshot = null;
            }
            if (sampled.bindings != null) {
                freeBindings(sampled.bindings);
            }
            if (sampled.sampler != 0) {
                vkDestroySampler(device, sampled.sampler, null);
            }
            for (long view : sampled.attachmentViews.values()) {
                vkDestroyImageView(device, view, null);
            }
            storageImages.remove(sampled);
            for (long view : sampled.storageViews.values()) {
                vkDestroyImageView(device, view, null);
            }
        }
        if (image.view != 0) {
            vkDestroyImageView(device, image.view, null);
        }
        if (image.image != 0) {
            vkDestroyImage(device, image.image, null);
        }
        if (image.memory != 0) {
            vkFreeMemory(device, image.memory, null);
        }
    }

    /**
     * Invalidates this CPU handle immediately. Native storage is kept through
     * its current command prefix and reclaimed after observed GPU completion;
     * destruction itself neither submits nor waits for GPU work.
     */
    @Override
    public void RGIDestroyResource(RGIResource resource) {
        outsidePass();
        Handle handle = own(resource, Handle.class);
        invalidateHandle(handle);
        commandQueue.releaseAfterCurrentCommands(() -> {
            freeHandle(handle);
            resources.remove(handle);
        });
    }

    /** One retirement callback covers imported temporaries sharing the same submitted prefix. */
    void retireImportedResources(List<RGIResource> imported) {
        outsidePass();
        Handle[] batch = new Handle[imported.size()];
        for (int i = 0; i < batch.length; i++) {
            batch[i] = own(imported.get(i), Handle.class);
        }
        for (int i = 0; i < batch.length; i++) {
            if (batch[i].retired) {
                // Duplicate entries or images owned by an earlier target in the batch.
                batch[i] = null;
            } else {
                invalidateHandle(batch[i]);
            }
        }
        commandQueue.releaseAfterCurrentCommands(() -> {
            for (Handle handle : batch) {
                if (handle != null) {
                    freeHandle(handle);
                    resources.remove(handle);
                }
            }
        });
    }

    private static void invalidateHandle(Handle handle) {
        handle.retired = true;
        if (handle instanceof Sampled && ((Sampled) handle).depthSnapshot != null) {
            ((Sampled) handle).depthSnapshot.retired = true;
        }
        if (handle instanceof Target && ((Target) handle).ownsImages) {
            Target retiredTarget = (Target) handle;
            if (retiredTarget.colors != null) {
                for (Sampled color : retiredTarget.colors) {
                    if (color != null) {
                        color.retired = true;
                    }
                }
            }
            if (retiredTarget.depth != null) {
                retiredTarget.depth.retired = true;
            }
        }
    }

    void collectCompletedResources() {
        outsidePass();
        commandQueue.poll();
    }

    private void freeHandle(Handle handle) {
        if (handle instanceof Target) {
            freeTarget((Target) handle);
        } else if (handle instanceof Buffer) {
            Buffer buffer = (Buffer) handle;
            if (!buffer.staging || !uploadPool.retain(buffer)) {
                freeBuffer(buffer);
            }
        } else if (handle instanceof ImageResource) {
            freeImage((ImageResource) handle);
        } else if (handle instanceof Pipeline) {
            if (psoService != null) {
                psoService.retiring(handle);
            }
            nativeCommandGeneration++;
            vkDestroyPipeline(device, ((Pipeline) handle).pipeline, null);
        } else if (handle instanceof ShaderProgram) {
            if (psoService != null) {
                psoService.retiring(handle);
            }
            freeProgram((ShaderProgram) handle);
        } else if (handle instanceof ShaderBindings) {
            freeBindings((ShaderBindings) handle);
        } else if (handle instanceof Sampler) {
            nativeCommandGeneration++;
            if (textureTable != null) {
                textureTable.release(handle, false);
            }
            vkDestroySampler(device, ((Sampler) handle).sampler, null);
        }
    }

    @Override
    public void RGICloseResourceCommands() {
        if (closed) {
            return;
        }
        if (Thread.currentThread() != thread) {
            throw new IllegalStateException("Close VulkanDrv on its creating thread");
        }
        if (device != null) {
            Throwable closeFailure = null;
            if (commandQueue != null && commandQueue.isHealthy()) {
                try {
                    if (target != null) {
                        RGIEndResourcePass();
                    }
                    commandQueue.submit();
                } catch (RuntimeException | Error failure) {
                    closeFailure = failure;
                    commandQueue.fail(failure);
                }
            }
            if (parallelRecorder != null) {
                parallelRecorder.awaitWorkers();
            }
            for (CommandSlot slot : commandSlots) {
                if (slot != null && slot.submission != null) {
                    try {
                        slot.submission.join();
                    } catch (RuntimeException failure) {
                        if (closeFailure == null) {
                            closeFailure = failure;
                        } else {
                            closeFailure.addSuppressed(failure);
                        }
                    }
                }
            }
            int idle = vkDeviceWaitIdle(device);
            if (idle != VK_SUCCESS && idle != VK_ERROR_DEVICE_LOST) {
                // Preserve ownership on an inconclusive drain; a later close
                // may retry, but no resource or command pool may be recycled.
                IllegalStateException failure = new IllegalStateException("Vulkan close wait failed: " + idle);
                if (closeFailure != null) {
                    failure.addSuppressed(closeFailure);
                }
                if (commandQueue != null) {
                    commandQueue.fail(failure);
                }
                throw failure;
            }
            if (idle == VK_ERROR_DEVICE_LOST && closeFailure == null) {
                closeFailure = new IllegalStateException("Vulkan device lost during close");
            }
            if (DRAW_DIAGNOSTICS && textureTable != null) {
                System.out.println("INDEXED_TEXTURES slots=" + textureTable.count()
                        + " writes=" + textureTable.writes() + " capacity=" + textureTable.capacity());
            }
            if (psoService != null) {
                psoService.close(idle == VK_SUCCESS && closeFailure == null);
                psoService = null;
                pipelineCache = 0;
            }
            recycleDescriptorSets = false;
            descriptorCache.removeIf(key -> true);
            if (commandQueue != null) {
                commandQueue.closeAfterDeviceIdle(closeFailure);
            }
            if (parallelRecorder != null) {
                parallelRecorder.closeAfterIdle();
                parallelRecorder = null;
            }
            if (timingQueries != null) {
                timingQueries.closeAfterIdle();
            }
            releaseResolveFramebuffers();
            for (Handle resource : resources.snapshot()) {
                if (resource instanceof Target && resources.remove(resource)) {
                    freeHandle(resource);
                }
            }
            for (Handle resource : resources.snapshot()) {
                freeHandle(resource);
            }
            resources.clear();
            if (parameterArena != null) {
                parameterArena.closeAfterIdle();
                parameterArena = null;
            }
            uploadPool.clear(this::freeBuffer);
            MemoryUtil.memFree(parameterScratch);
            parameterScratch = null;
            for (DescriptorPage page : descriptorPages) {
                vkDestroyDescriptorPool(device, page.pool, null);
            }
            descriptorPages.clear();
            if (textureTable != null) {
                textureTable.closeAfterIdle();
                textureTable = null;
            }
            if (singleTextureLayout != null) {
                singleTextureLayout.availableDescriptors.clear();
            }
            cachedDescriptorSets = 0;
            if (pipelineLayout != 0) {
                vkDestroyPipelineLayout(device, pipelineLayout, null);
            }
            if (setLayout != 0) {
                vkDestroyDescriptorSetLayout(device, setLayout, null);
            }
            for (long attachmentPass : renderPasses.values()) {
                vkDestroyRenderPass(device, attachmentPass, null);
            }
            renderPasses.clear();
            for (long preserved : preservedRenderPasses.values()) {
                vkDestroyRenderPass(device, preserved, null);
            }
            preservedRenderPasses.clear();
            for (long resolvePass : depthResolvePasses.values()) {
                vkDestroyRenderPass(device, resolvePass, null);
            }
            depthResolvePasses.clear();
            for (CommandSlot slot : commandSlots) {
                if (slot != null) {
                    if (slot.fence != 0) {
                        vkDestroyFence(device, slot.fence, null);
                    }
                    if (slot.pool != 0) {
                        vkDestroyCommandPool(device, slot.pool, null);
                    }
                }
            }
            vkDestroyDevice(device, null);
            device = null;
            if (closeFailure != null) {
                if (instance != null) {
                    destroyPresentationSurface();
                    vkDestroyInstance(instance, null);
                    instance = null;
                }
                closed = true;
                if (legacyAdapter != null) {
                    legacyAdapter.onDeviceClosed();
                }
                if (closeFailure instanceof Error) {
                    throw (Error) closeFailure;
                }
                throw (RuntimeException) closeFailure;
            }
        }
        if (instance != null) {
            destroyPresentationSurface();
            vkDestroyInstance(instance, null);
        }
        closed = true;
        if (legacyAdapter != null) {
            legacyAdapter.onDeviceClosed();
        }
    }
}
