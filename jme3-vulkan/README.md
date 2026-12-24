# Optional Vulkan RGI backend

For native presentation, select `AppSettings.VULKAN_10` through
`AppSettings.VULKAN_14` before creating a Display or AWT Canvas. Keep
`RGIBypass=true`. The requested version must be available on the device.
`TestRGIPresent --vulkan` runs the window example. Add `--canvas` for the
embedded example. Install or restore a custom provider on the context thread
through `JmeContext.getRGIPresent()`. See the [Windows results and limitations](../docs/validation/2026-12-12-present-checkpoint.md)
for resize, ownership changes, Canvas scaling and SDK preview coverage.

## Pipeline collection and preloading

All switches default to off. Without an enabled service the device returns
`null` from `RGIGetPSOManager()`. Existing applications need no changes.
Configure `AppSettings` before starting the application. Options are resolved
once per device. Explicit settings override matching `-Djme.rgi.pso.*` options,
then project defaults. Nothing here depends on a scene or world loader.

```java
// 第一步：纯 Java 使用外部目录。SDK 项目可省略这些设置，使用项目属性。
AppSettings settings = new AppSettings(true);
settings.setRenderer(AppSettings.VULKAN_13);
settings.setPsoDirectory("PSO");
// 第二步：开发时收集，发布时加载。在开发和发布两次启动间分发清单和描述。
if (developerCapture) {
    settings.setPsoCollection("Example");
} else {
    settings.setPsoCollection("");
    settings.setPsoLoadEnabled(true);
    settings.setPsoPreload("Example"); // 按需预热时省略
}
// 第三步：创建设备后不再修改配置。切换配置需重新启动。
app.setSettings(settings);
app.start();
```

For J2SE SDK projects, use Project Properties → Build → Pipeline State
Objects (PSO). The engine reads `PSO/project.properties` on the classpath
(`load=true` and optional `preload=Example,Other`). The development-only
`.jme-pso.dev.properties` beside the unpacked asset root can select
`collect=Example`. This suppresses project startup preloading during capture.
Exclude the development file from distribution. A packaged marker cannot
turn on capture or set a filesystem path. Preserve `PSO/` at the root of
the assets JAR. No `System.setProperty` calls are required.

1. Start the game with collection enabled. Exercise the relevant materials and effects.
   On the device thread, between passes, call `manager.finishCollection()`
   to publish the list. Call `manager.beginCollection("Other")` before
   collecting another list. Reused pipelines are tracked in capture processes.
   Select capture before device creation. Restart without the capture
   option to disable tracking. Normal device shutdown finishes
   pending capture. Use `manager.cancelCollection()` to abandon partial data.
2. Ship the trusted `*.psolist` lists and their `objects/*.pso` descriptions.
   The files include expanded shader text. Use the configured directory or
   place them under `PSO/` with the project marker. For on-demand preloading,
   enable loading and leave startup lists empty. Call the following at a loading
   boundary on the owning thread, outside any render pass, handling IOException.

   ```java
   // 第一步：从当前 RGI 设备取得可选的管理器。
   RGIPSOManager manager = ((RGIRenderer) renderer).getRGI().RGIGetPSOManager();
   if (manager != null) {
       // 第二步：由上层显式传入清单 ID。仅在加载阶段调用。
       manager.preloadPSOList("Example");
       // 第三步：使用正常的材质和绘制路径。无需逐帧查询管理器。
       // 第四步：该清单不再需要时再释放，已交接给渲染器的对象仍然有效。
       manager.releasePSOList("Example");
   }
   ```

3. Alternatively, queue lists with `queuePSOList(id)` and call
   `preparePending(limit)` during loading until `pendingCount()` reaches zero.
   The budget counts objects, not milliseconds. Synchronous `preloadPSOList`
   drains **all** pending lists. Loading a list repeatedly does not pin it
   twice. Lists share entries. `settings.setPsoIdleEntries(n)` retains the most
   recently released unreferenced entries, default 0. The device closes the
   manager. Only unclaimed objects are evicted. For explicit startup preloading,
   `settings.setPsoPreload("Example,Other")` enables the service and loads both ids.
4. Omit all PSO options and restart to restore normal behavior. An unreadable
   list throws IOException on explicit load. The startup option logs and skips it.
   Missing, corrupt or unsupported individual entries fall back to on-demand
   creation. The limit is 65,536 entries per list and 16 MiB per description.

Graphics and compute programs use the same device and source adaptation mode
during preloading and normal creation. The native program is transferred to one
owner. A graphics pipeline can be claimed only by its exact program object.
Canonical vertex locations retain their binding numbers while the CPU arrays
use the caller's attribute order. Two independently destroyable handles are
never substituted for one another. Conventional and indexed bindings have
separate identities. The legacy single-texture tool call
`RGICreatePipelineResource` shares the native pipeline cache only. Its raw
backend shaders are outside the portable material/explicit-program list.

A device-local Vulkan cache can accelerate compilation across runs even when
no ready object is available. Its opaque contents are private to the driver.
The file defaults to `~/.jme3/vulkan-pso`, configurable via
`settings.setPsoCacheDirectory(path)`. Supply an empty value for memory only.
Files are limited to 64 MiB and validated against device, driver, cache UUID,
platform ABI and checksum. Do not distribute this directory as game content.
Enabling diagnostics with `settings.setPsoDiagnostics(true)` reports transfers
and misses at shutdown. Leave diagnostics off for timing.

Run `./gradlew :jme3-examples:rgiVulkanPSOSmoke` on a Vulkan device for a
capture/reload check with graphics, compute, explicit vertex order and readback.
The same test verifies startup from a generated assets JAR without a native cache.

## Display output

Windows Display honors `AppSettings.setHdrDisplayOutput(true)` when gamma
correction is enabled, the current monitor reports active HDR with valid
white and headroom, and WSI supports the FP16 extended-linear sRGB pair.
The native window maps highlights and scales SDR white for scRGB once.
An explicit `WorldSettings.DisplayOutput` overrides the application setting.
For SDR, SimpleApplication windows also use the active world's saved
`ShaderSrgbOutput` and `SrgbOutputDithering` independently. Each missing key
falls back to the current AppSettings value. Removing the world restores the
next world's preferences or the application defaults at the next output boundary.
An unsupported display or AWT Canvas uses SDR. The offscreen context continues
to reject requests for a display.

Shader sRGB remains the SDR default. Call `setShaderSrgbOutput(false)` to
prefer hardware conversion in the final blit from linear FP16 to an sRGB
surface. If the format or blit features are missing, the window keeps shader
encoding on UNORM. Dithering applies only to the shader route. With gamma
disabled the window writes raw SDR values. On the render thread change the
live context settings to switch at the next frame boundary. Restore
`setHdrDisplayOutput(false)` and `setShaderSrgbOutput(true)` for the defaults.
A change of gamma correction still requires a restart.

Read `getRGIPresent().getSurface().encoding` for the negotiated encoding and
`RGIVulkanPresentAccess.isHardwareSrgbOutputActive()` for the SDR transfer.
The native framebuffer accessor returns the input to the WSI blit. A hardware
sRGB blit receives linear data. Discard borrowed references across surface
changes. A custom swapchain owner handles its own color negotiation.

Run `./gradlew :jme3-examples:rgiVulkanDisplayOutputSmoke` to verify a
live round trip followed by a resize/restart. On an HDR desktop, add
`--args="--verify --require-hdr --require-hardware-srgb"` for strict checks.
The example `jme3test.post.TestHdrDisplayOutput --vulkan --verify-world`
also exercises the serialized scene override and its removal. See the
[Windows output checks](../docs/validation/2026-12-12-vulkan-output.md)
for negotiated formats, readback and timing limits.

Paired tessellation control and evaluation stages with `Mesh.Mode.Patch` require
`tessellationShader` and either Vulkan 1.1 or `VK_KHR_maintenance2` on Vulkan 1.0.
The renderer exposes `Caps.TesselationShader` when these conditions are met.
The graphics pipeline key includes the input patch size. See
`jme3test.material.TestTessellationShader --vulkan` for a wireframe example.

Geometry shader stages are supported when the physical device exposes
`geometryShader`; the compatibility renderer advertises `Caps.GeometryShader`
only in that case. Existing material-owned `.j3md` GeometryShader declarations
use the same compilation, parameter bindings and program lifetime as vertex and
fragment stages. Unsupported devices reject the technique rather than silently
changing its rendering.
The output primitive mode determines line rasterization even when input assembly
uses points. Where native OpenGL clip depth is unavailable, generated backend
source remaps depth at geometry emission, not twice across vertex/geometry stages.
Authored shader calculations are unchanged. See `TestGeometryShader` Javadoc and
`tools/rgi/EXAMPLE_VALIDATION.md` for usage, lifecycle and finite GL/Vulkan checks.
Geometry streams/transform feedback and all possible interface-block variants
have not been accepted; ordinary point-to-line output is tested separately from
the overall example inventory.

Native Pass grouping now defaults to `jme.vulkan.parallelPasses=true`, with
`recordingThreads=2`. Set parallelPasses=false and recreate the device to restore
within-pass batching; recordingThreads=0 selects serial recording. This generic
routing applies to graphics passes regardless of names (including shadow and
velocity); it does not generate per-FrameGraph-pass persistent Draw lists.
`reusePassCommands`, `reusePassDispatch` and `submitOnWorker` remain default false.

Mutable material values now require explicit publication: use Material setters,
MatParam.setValue, or MatParam.markValueUpdated() after editing a color, vector,
matrix or array in place. Silent alias mutation is unsupported and is no longer
polled by retained parameter checks. Read access is unchanged. Texture sampler
setters and image update/disposal notifications invalidate their dependents.
Native-object read/write ordering and in-flight lifetime remain independent.

### GPU buffer placement

Vertex, index, storage and indirect buffers require a device-local memory
type. This includes buffers shared by uniform and storage bindings. The
allocator prefers non-host-visible device memory and transfers data there.
Unified memory that also reports device-local support remains eligible.
Only uniform-only parameters, upload staging and readback buffers can fall
back to a host-only type. If no compatible local type is available for a
GPU buffer, allocation fails. There is no silent host fallback.

Regular mesh drawing needs no scene preload. On first use or a data revision,
the Vulkan adapter ends an active pass if needed before uploading the buffer.
The next draw resumes with the existing attachment contents. Cached inputs
continue to use their existing buffers. For explicit RGI uploads, create and
update resources on the device thread outside a render pass. Visibility in
the main camera does not determine allocation by other passes or GPU batches.

Imported CPU buffer updates can reuse unchanged contents without interrupting
the current pass. Mirrors are bounded to256KiB per buffer and8MiB per device;
larger/over-budget buffers use ordinary uploads. Possible shader writes invalidate
the mirror, including aliases and cached descriptors. A partial upload establishes
validity only for its range. Callers must still report CPU changes normally.
Legacy `Luminance8` framebuffer attachments use native R8 storage, an identity
attachment view, and an R/R/R/1 sampling view. This preserves monochrome texture
sampling without nonidentity swizzles on a Vulkan framebuffer attachment.
`jme3test.post.TestMultiRenderTarget` exercises the path; run it through
`tools/rgi/run-example-smoke.py` for finite matched-target GL/Vulkan captures.
RGB8 color targets use portable RGBA8 native storage, with an opaque-alpha sampling
view and identity attachment view. RGB readback strips the native alpha component;
RGBA readback from these targets returns alpha one. Matched-target DepthStencil
and MRT captures and guarded RGB/RGBA readbacks cover this compatibility path.
Unset non-shadow 2D, cube, array and 3D samplers receive matching black fallback
textures; this does not declare support for unset shadow or multisample samplers.
Legacy CPU unsigned-byte index buffers are expanded to16bits only on upload,
then reuse the existing revision/lifetime cache. CPU buffer offsets are scaled
with the index width; GPU-only8bit alias views remain unsupported.
DDS cube images may retain the loader's face count in `Image.depth`; six separate
face buffers are still uploaded as 2D layers. Genuine 3D images require the volume
upload path. Legacy numeric uniform arrays accept both `vec2[4] samples` and
`vec2 samples[4]` without changing shader expressions or parameter layout.

Legacy texture units retain independent2D/cube/array/3D target bindings, selected
from the sampler type reflected once at program creation. Binding a cube no
longer replaces the2D binding at the same logical unit. No authored shader changes.

Legacy asynchronous BufferReadback copies a requested range into its own coherent
GPU storage. Normal frame submission advances the ticket; isReady polls only
submitted fences and never submits or waits. Later source updates/deletion cannot
alter the snapshot. Read/close stay on the requesting thread; abandoned tickets
retire after recorded GPU use, and close remains idempotent after device cleanup.
See BufferReadback Javadoc and TestHiZOcclusion for request/poll/cleanup usage.

Single-sample2D depth sampling from the current framebuffer is supported when
the draw disables depth writes. A private depth snapshot is created lazily,
refreshed after depth writes/clears/copies, and released with its source image.
This preserves depth testing on the original attachment while avoiding native
attachment feedback. Color feedback, writable-depth feedback, stencil/array and
multisample variants are still rejected; no shader or filter algorithm is changed.

Independent attachment layout transitions at the same declared target/pass
boundary share one barrier call. Individual image ranges, access masks and
layouts remain unchanged; this does not postpone synchronization across work.
Short targets can use the existing direct primary recording path without first
building and replaying Java command packets. Unknown targets use the packet path;
once a target reaches the configured batch threshold it keeps worker recording.
A growing direct pass completes normally and enables packets on its next use.
No shader changes or additional application configuration are required. Scene6 image/FPS
acceptance remains incomplete; see DEV_HANDOFF.md for measured scope and failures.

With `-Djme.vulkan.retainedGeometry=true`, ordinary built-in Lighting/PBR
techniques can retain complete ordered draw sequences after shader selection.
Each draw owns its packed parameters, input, pipeline and sampled-resource
dependencies. Automatic matrices update separately; changed light inputs rebuild
the sequence. Live shadow/GI view globals still use the existing binding methods.
This does not change shading algorithms or run Java callbacks in recording workers.
SinglePass, SinglePassAndImageBased, MultiPass and StaticPass have built-in
dependency tracking. Custom .j3md/shader file names are not restricted. Custom Java
technique callbacks can declare extra dependencies with TechniqueDrawCache; see
TestRGIRetainedCustom for registration, revision updates, fallback and restoration.
Without that declaration, custom callbacks still execute. Generated shader nodes
also use post-selection complete sequences; their callback-owned light parameters
are preserved separately from automatic camera updates. Writable storage,
raw Buffer parameters and transparent-fog paths retain ordinary
preparation until their complete dependency/command contracts are implemented.
Changed variants, parameters, overrides, samplers and images invalidate snapshots.
Scoped remove/restore of equivalent material values can reuse the snapshot even
when parameter objects or their insertion order change. Actual values and image
lifetimes are still validated; this does not change the lighting/GI binding code.
Default remains off for early caching. For A/B diagnostics, set
`-Djme.vulkan.retainedMaterialDraws=false` before creating the driver to keep the
earlier material-input-only lighting path; true (default) includes full sequences.
Removing retainedGeometry and preparedDraws
before recreating the driver restores ordinary preparation. Independent worker
settings below still apply. `TestRGIRetainedLighting` documents the runnable
mutation/multi-light/replay comparison and retains all failed GL/VK frames.
TestRGIRetainedNodes covers Unshaded/Lighting nodes in directional/spot fixtures,
48 frames each on ordinary, cached serial and actual worker recording; all match
GL exactly. Standalone diagnostic renderers must copy the host's texture sRGB
linearization setting so that SRGB shader defines match. The PBRLightingNodes
asset still has an ordinary GL compile failure (Math_saturate); no authored shader
changes are included here. Simple default techniques keep one complete record
without a redundant input snapshot. The current backend has143 passing unit tests;
native mutations, mixed inline/worker passes and framebuffer operations also have
comparison fixtures. Existing Lighting/PBR and Scene6 GL/VK pixel differences
remain acceptance failures even when cached Vulkan matches ordinary Vulkan.
See DEV_HANDOFF.md and docs/validation for dated paired FPS measurements,
configuration, failed experiments and remaining coverage. Historical numbers
from different machine states or binary revisions are not interchangeable.

Native CPU command recording defaults to two workers, independently of RGIThread.
Set `-Djme.vulkan.recordingThreads=0..8` before creating the driver: zero disables
workers, clearing the property restores two. `recordingBatchDraws` under the
same `jme.vulkan` prefix defaults to512. Workers record immutable native commands
into secondary buffers; FrameGraph Java callbacks and resource preparation stay
on the owner thread. Existing pass/barrier/draw order is preserved. Pools belong
to one worker and one submission slot, and only reset after the slot fence.
Packet passes with no dispatched batch replay directly into the primary buffer; after
worker dispatch, short tails use local secondary buffers to preserve pass contents.
Clear-only passes still execute their attachment operations. Changing either
property requires recreating the driver.
The 3200-draw moving-camera fixture measured GL332.84, serialVK311.84,
two-workerVK426.36 and four-workerVK425.47 FPS with identical pixels (two runs
per variant, 4000 warmup/3000 measured frames, early cache enabled, batch512).
These are fixture results, not full-backend acceptance or a universal speedup.
As of 2026-12-07 the user selected parallel recording as the default performance
path; serial mode remains available for diagnostics and correctness comparison.
Serial native graphics bindings persist across render passes in the same command
buffer. New command buffers and secondary-command execution invalidate them;
per-pass API validation still requires the declared draw state. The splitPasses
variant of TestRGIParallelRecording checks target/viewport restoration and slot
reuse against the unsplit output. Its worker variant uses recordingBatchDraws=8
so that short passes actually exercise worker recording.
Consecutive draws with the same vertex input also avoid allocating lookup keys
and native binding arrays. Mutable legacy layouts/data still get checked; direct
vertex binds and command-buffer resets invalidate the native input fast path.
`TestRGIParallelRecording` documents runnable GL/directVK/parallelVK comparisons:
3840 transparent draws, state changes and partial clears across12 frames produce
identical pixels, with120 completed batches on two workers. See source Javadoc
for enabling, restoring, resource ownership and `RGIGetRecordingStatistics`.

`VulkanOffscreenContext` runs a normal SimpleApplication directly on Vulkan,
without a GL host. Select it with `AppSettings.setCustomRenderer`, then start an
OffscreenSurface. Its Javadoc contains configuration, readback, resize and shutdown
steps. It currently requires RGIBypass=true and rejects HDR display requests.
It supplies a linear RGBA8 default target. Display and Canvas use their own
presentation contexts. Restart retains the device and replaces the target at a frame
boundary.101 Vulkan CPU tests include lifecycle failure/cleanup/recreation and
timestamp-query reuse, rollover and deferred deletion. GPU elapsed intervals use
native timestamps and submission completion; availability never returns an old
result while a new reset is queued. See TestRGIMaterialCompute for usage and
native verification. Timestamp intervals can include GPU idle time waiting for
later submissions; they are not isolated shader-work measurements.
`TestVulkanApplicationContext --opengl` / `--vulkan` plus
`python tools/rgi/compare-application-context.py build/rgi-application-context`
verify12 exact frames with GPU Scene, dynamic transforms, three resizes and main
target override/restoration. Also run with `-Drgi.context.gpuScene=false` for the
ordinary InstancedNode route; its12 frames are exact too. No FPS acceptance yet.
The full TestScene6 application benchmark currently fails image and performance
acceptance; see DEV_HANDOFF.md for retained captures and measured diagnostics.
Vertex, index, storage and indirect buffers prefer coherent, host-visible
device-local memory. When that type is absent or exhausted, transfer destinations
created outside a render pass try other device-local memory before mapped system
memory. Initial uploads use ordered transfers and release bulk staging after GPU
completion, keeping the recurring update pool available. Synchronous reads from
these buffers use the existing snapshot path. Creation inside a render pass
retains the mapped path to preserve recording. Parameter arenas and transfer
buffers also require coherent host access. The policy is automatic.
Scene6 short diagnostics reduced GPU elapsed median from7.55ms to0.49ms without
changing pixels, but serial throughput310FPS still fails the OpenGL gate.
Managed shadows now select the existing indirect caster route by actual GPU Scene
capabilities. Streaming buffer imports retain capacity across shrinking limits;
shader descriptor ranges still follow the logical data size. Vertex aliases only
invalidate input caches when their storage changes. TestRGIMaterialCompute checks
six queued size changes against GPU-observed runtime-array lengths and values.
Generated numeric parameters use independent aligned slices and dynamic uniform
offsets. Up to2048 immutable descriptor entries reuse unchanged resource bindings
without hashing parameter bytes. Resource identities prevent native-handle reuse
from matching obsolete entries; ranges and image views are also part of the key.
Eviction waits for every in-flight binding lease. This works in serial and worker
recording, without application or authored shader changes. CPU cache/lifetime
tests,155 native material comparisons,3840 ordered parallel draws and12 application
lifecycle frames pass. Performance acceptance remains pending.
Imported bindings carry an adapter-owned resource revision. Unchanged bindings
reuse the resolved descriptor directly; numeric offsets do not dirty resource
bindings. Each live program retains at most one active descriptor lease in
addition to the bounded LRU. Replacement/program destruction releases that lease;
eviction still waits for outstanding draws. Resource liveness remains checked.
Ordinary draws also reuse equivalent Java pipeline-state snapshots and resolved
vertex layouts; all fixed-state fields are compared before reuse. Mesh-specific
line width uses a separate snapshot. Imported sampler/buffer metadata is reused
while immutable resource identities/ranges match; storage-image snapshots remain
per binding. Frame temporaries retire together after their shared command prefix
completes, rather than allocating one completion callback per draw.
Live handles use a compact indexed registry with constant-time removal; their
GPU-completion retirement and ownership checks are unchanged.
Legacy numeric packing uses compiler-produced SPIR-V access chains to omit
unused default-block members. Unrecognized pointer uses retain the entire block.
Shader instructions, block offsets, explicit parameter validation and the shared
Shader/Uniform location metadata are unchanged. Stage usage is combined before
creating the staging layout, including compute and dynamically indexed arrays.
RenderManager also asks the backend which automatic uniforms the compiled program
needs. Vulkan filters the world/camera bindings before Java matrix preparation;
uncompiled or changed sources fall back to every binding. Shared Shader lists,
locations and application parameters remain intact. Other backends and recording
routes keep their existing full-list behavior. No application option is required.
Imported materials also omit sampler descriptors absent from every compiled
function in every shader stage. Unknown instructions and possible literal/ID
collisions conservatively retain bindings. Explicit resource programs still
validate all declared bindings. This follows Vulkan's static-use layout rules;
no shader instruction or application-owned Uniform metadata is changed.
Ready sampled images skip repeated preparation, preserving aspect validation;
consecutive identical sampler settings reuse the resolved sampler. Pipeline
attachment compatibility is revalidated when the immutable target description
changes, including format/sample changes, instead of comparing arrays per draw.
When numeric and resource revisions are unchanged, ordinary materials retain
one immutable binding per live program and reuse its GPU slice. Replacement and
program deletion retire that binding behind GPU completion. Storage-image
bindings retain the conservative transient path. Live slices may pin arena pages
in addition to the empty-page cache; no in-flight parameter data is overwritten.
Compute dispatch now publishes SSBO writes to subsequent shader storage accesses,
matching existing OpenGL behavior. Other domains still require explicit barriers.
This fixed partially stale GPU Scene cull input without modifying shader sources.

Line lists/strips and wireframe now use queried wide-line/non-solid features and
optional `EXT_line_rasterization` Bresenham state. `TestRGILines` passes81 exact
comparisons at the shared GL/Vulkan width1; Vulkan widths1/2/3 additionally pass
horizontal coverage CPU checks. The core GL renderer limits width to1, so those
wide-line checks are not GL parity claims.24 programmable-point outputs also
match exactly, including fractional sizes and point-coordinate direction.

The anisotropy stress mismatch remains unresolved: constant-colored supplied
mips also differ, isolating LOD selection. The diagnostic option
`rgi.material.diagnosticMipColors=true` is not a full texture-matrix acceptance.

This module implements the offscreen resource subset documented in
`docs/RGI_RESOURCE_BACKENDS.md`. Its explicit `RGICommandContext` consumes the
same pipeline, shader bindings, vertex input and draw descriptions as OpenGL.
Its device-owned `RGICreateRenderer()` adapter imports ordinary Material/Geometry
draws; Unshaded, Lighting, PBRLighting, Sky and the existing texture-array example
have isolated comparisons. Basic FrameGraph paths now execute, and active GPU
Scene/Forward passes the small viewport fixture. The enhanced deferred fixture
still has two one-channel pixel differences. Broader J3MD and scene coverage,
full SDK interaction and whole-case performance remain open.

The common GLSL bodies in `MatDefs/RGI/Resource.vert` and `Resource.frag` are
authored once. `RGIGlslSource` adds the backend version, sampler layout,
instance-index convention and Vulkan clip-depth conversion. Vulkan compiles
them to SPIR-V during shader-program creation using LWJGL shaderc 3.4.3.
Compilation is outside the frame loop. Imported OpenGL Material shaders retain
their original source and do not load shaderc.

## Submission and completion

Fixed-function and vertex-input verification is now available in
`TestRGIRenderStates` and `TestRGIVertexStreams`: blend equations/factors, culling,
color masks, optional Depth16/24/32F/24Stencil8 attachments, depth and stencil,
multiple/sparse streams, packed and normalized formats, instancing and procedural
vertices. Their class comments provide two-backend commands and lifecycle rules.
Native outputs match exactly (467 state and49 vertex cases), plus six ordinary
indexed/nonindexed triangle-list/strip/fan cases with CPU pixel oracles. The8 Half cases use
equivalent OpenGL Float references; existing OpenGL Half storage is unsupported.
Texture descriptors share growing/reusable pools; the former256-texture limit
is removed and300 simultaneously live textures are tested. Divisors above1
and32-bit integer-to-float vertex conversion remain open.

`TestRGIFrameBufferCopies` covers five color/depth/scale/scissor/float-conversion
copies, nine single-output/MRT selection outputs and three main-framebuffer
override outputs. Each matches OpenGL and a CPU oracle. Selection retains all
other private/texture-backed attachments. Null targets use the configured main
override; remove it before deleting the override image. Physical window endpoints,
scaled partial scissors still require implementation. Source Javadoc
includes the device-thread setup, switching and cleanup sequence.

The driver now reuses three command pools/buffers and fences. Ordinary submit
does not call `vkQueueWaitIdle`. Recording waits before reusing a slot whose own
fence has not completed. Synchronous readback drains preceding submissions.
Buffer overwrites now record transfer commands with read/write dependencies;
small aligned data is captured inline and other ranges use retained staging.
Destruction now invalidates CPU handles immediately and
retains native storage through its recorded/submitted prefix. Completion polling
or slot reuse reclaims it; postFrame no longer waits merely to free transients.
Normal close drains device work; failed submissions keep storage until confirmed
device teardown.61 Vulkan tests and native unsubmitted-dependency destruction,
155 material comparisons and105 primitive comparisons pass after this change.
Default uniforms occupy aligned slices in persistently mapped pages (256KiB
minimum). A page is reusable only after all of its GPU leases retire; the empty
page cache is bounded by64 pages and16MiB of actual native allocation bytes.
The device-thread packing scratch updates only Uniform values whose identity or
value revision changed; each draw still copies into its own GPU slice. Array
shortening clears the unused tail. Ordinary setters maintain the revision;
low-level borrowed-data edits must call Uniform.markValueChanged(). Custom
Uniform subclasses conservatively repack. See Uniform's source usage example.
Pending GPU users retain distinct slices; close unmaps/frees the cache. This is
not a whole-scene FPS acceptance. Texture creation no longer waits for staging
release. Compatible 2D/3D image revisions reuse storage with ordered transfers;
format/extent/mip changes replace storage. A separate staging cache retains at
most512 allocations and16MiB actual native memory, only after GPU completion.
The four-draw texture update oracle verifies old contents remain visible to
earlier draws, caller data can be reused, and deletion before submission is safe.
Pipeline cache keys now hash the same frozen fields that equality compares;
ordinary RenderState identity hashes must not be used for native pipeline reuse.
Completed descriptor sets are recycled within their program, with an8192-set
driver-wide cache limit. A complete descriptor write precedes reuse; pending
sets remain immutable. Program destruction drains its cache. Ordinary vertex
inputs use a1024-entry cache with layout/data/storage invalidation, and unchanged
native pipeline/vertex/index bindings are elided within a render pass. These are
device-thread optimizations and also apply with parallel recording disabled.
Consecutive changed vertex streams are submitted in one native bind; sparse
binding gaps remain separate. Re-selecting an unchanged framebuffer keeps its
active pass. Full-target clears capture their color/aspects and wait until draw
preparation finishes, avoiding a clear-only pass before texture transitions.
Partial clears remain ordered at their original position. Target changes, reads,
submission and explicit RGI boundaries flush pending clears. This does not change
Renderer call order, shader code, or require application configuration.
If all present attachment aspects are cleared, the imported pass uses native
`LOAD_OP_CLEAR`; otherwise it preserves the untouched aspects and clears only
the requested ones. Full-extent scissor rectangles count as full-target clears.
The optional `rgi.parallel.mutateStreams` fixture verifies CPU vertex edits,
offset changes and deletion/reimport against OpenGL, including worker recording.
Legacy numeric parameters pack directly into a draw's GPU lease; public explicit
descriptors retain their value-copy contract. Cached uniform indices are checked
against the current public Shader map, so removal/replacement cannot reuse a stale
Uniform object. These improvements do not establish whole-scene FPS acceptance.

`RGISubmitGpuCompletion` publishes a real queue-prefix completion without waiting.
Poll and bounded wait belong to the device thread; other threads may only read
the token. Retiring a terminal token releases logical tracking while its native
fence remains in the bounded pool. Old tokens never change when a slot is reused.
There are at most 256 unretired tokens. A failed submission poisons the generation;
uncertain temporary allocations remain owned until device teardown. Create a new
driver after closing the failed one. No RGIThread is required for this direct path.

`VulkanCommandQueueTest` covers slot reuse, timeout, failure, token budgets and
cross-thread/generation rejection. `TestRGIResources --vulkan` additionally queues
12 differently colored target submissions, destroys a submitted target, checks
remaining contents and compares completed-token draws against OpenGL. This does
not establish whole-scene Vulkan support or FPS parity.

## Indexed material textures

`Material.setBindlessTextures(true)` opts a material into indexed sampling.
`GpuScenePipeline.setBindlessTextures(true)` applies the request to its material
clones. The default request is false. Change it on the scene preparation thread
and set it back to false for conventional bindings. With the Vulkan module on
the runtime classpath, run
`jme3test.gpuDrivenRendering.TestBindlessRendering --vulkan --benchmark --count=100000 --frames=120`.
Use the same invocation without `--vulkan` for OpenGL.

The device must support dynamically uniform sampler-array indexing, partially
bound descriptors, sampled-image update-after-bind, and updates to unused
descriptors while work is pending. Set 1 has five independent combined
sampler bindings, one per sampler type. The driver reserves 128 descriptors
from the smallest applicable device limit and divides the remaining budget
among the five arrays. The table holds up to 16,384 live image/sampler pairs.
Only the matching array receives a descriptor for a given slot. Draws store
indices in the parameter block at set 0. Static table entries do
not require per-frame descriptor writes. New image/sampler pairs use free
slots. The device recycles a slot only when its backing native resource can
be destroyed after GPU completion. Images are shared without copying pixels.
The backend exposes both `Caps.BindlessTextures` and `Caps.BindlessTextureIndices`
for this path. Raw OpenGL handles and manual residency are GL-only APIs.

The adapter converts individual material `sampler2D`, `samplerCube`,
`sampler2DArray`, `sampler3D` and `sampler2DShadow` declarations in vertex
and fragment stages. A shadow sampler requires a depth view and an enabled
comparison mode. A texture array uses a single sampler with a layer coordinate.
Arrays of sampler uniforms keep the ordinary adapter's existing restrictions.
Explicit layouts, globals, other sampler types and custom selection logic
retain the conventional path. Unsupported devices and new
requests with insufficient space also fall back. Set
`-Djme.vulkan.bindlessTextures=false` before device creation to disable indexing.
Use `-Djme.vulkan.retainedGeometry=true` for the existing early cache, optionally
with `-Djme.vulkan.preparedReadOnlyBuffers=true` for compatible read-only buffers.
GPU Scene indirect draws keep live command counts and GPU dependencies.

Draw and worker diagnostics default to **off**. Start a dedicated JVM with
`-Djme.vulkan.preparedDrawDiagnostics=true` before loading VulkanDrv to collect
counter snapshots, indexed descriptor writes and shutdown reports. Without
this option `RGIGetRecordingStatistics()` returns zero counters. Restart without
the property to measure throughput. The native check in
`tools/rgi/RgiIndexedMaterialCheck.java` verifies stable frames, texture changes,
sampler replacement, pixel edits, mode restoration and all five types in one
draw, including a depth comparison reversal. The benchmark reads
back images only in its verification phase. No regular frame capture is needed.

## Explicit shader bindings

Programs now reflect SPIR-V resource names, stage visibility, sparse binding
numbers and block byte extents once at creation. Set 0 supports multiple floating
`sampler2D` resources, independent point/linear samplers with clamp/repeat/mirror
addressing, uniform blocks and storage blocks. Writable vertex/fragment blocks
require the respective device features; compute writes are supported. Binding creation checks
missing/duplicate names, resource type/ownership, offsets, allocation bounds,
reflected minimum byte ranges and the physical device's unsigned limits. Use
`RGIGetBufferOffsetAlignment(UNIFORM/STORAGE)` before packing suballocations.

Immutable binding sets use reusable descriptor-pool pages; draws bind existing
sets without shader reflection or descriptor allocation. A destroyed dependency
cannot be used for a later draw. The caller must keep dependencies alive through
recorded execution; Vulkan CPU retention and asynchronous resource retirement
remain unfinished. Numeric parameters can also use ordinary standalone uniforms:
the Vulkan compiler adapter preprocesses the program and generates a shared
std140 block, consistent stage locations and sampler bindings. Scalar/vector/
matrix values and constant arrays are copied into binding-owned storage once at
creation; omitted numeric values start at zero. Matrix columns/array strides are
preserved. The adapter rejects unsupported declaration syntax instead of silently
changing expressions. Expanded shader source uses heap native storage rather
than LWJGL's small temporary stack. Authored shader assets remain unchanged.
2D, cube, 2D-array and 3D sampler dimensions are reflected and checked against texture
views. Descriptor arrays, other sets/dimensions and push constants are rejected.
The ordinary adapter supports RGB/BGR and four RGBA
byte layouts, R/RG/RGB/RGBA 16F/32F, supplied/generated mips and sRGB sampling.
Packed R32F volume updates and compatible rectangular Texture2D updates preserve
GPU contents outside the changed region. Switching mip filtering on later retains
the GPU base level. BC1..7 upload uses the queried/enabled native BC feature and
validated block-aligned mip offsets. Runtime BC mip encoding and compressed region
updates are rejected. TestRGICompressedTextures verifies48 S3TC/RGTC outputs with
independent color/alpha oracles; BC6/7 mappings have unit coverage only.

TestRGIAttachmentViews verifies180 copied/sampled/raw outputs across 2D mips,
cube faces and array layers in RGBA8/RGBA16F. It checks matching-format cropped
readback, caller buffer state and texture survival after framebuffer deletion.
Set FrameBuffer mip-generation hint false when rendering each level explicitly.
Generic Depth maps to desktop GL's Depth24. Layered draws/3D attachment slices,
general readback conversion remain pending. Generated Vulkan source also
adapts legacy attribute/varying, texture2D and gl_FragColor spellings; authored
source stays unchanged. Existing ShadowManager's raw copy shader exercises this.

Ordinary float/vector/matrix array Uniform values are imported from their packed
multiData storage, including later updates. Earlier binding snapshots stay fixed.
Scene6's missing-SH lighting defect is fixed; full exact scene parity is still open.

`TestRGIMultisample` now covers 2/4/8-sample textures and private attachments,
color/depth equal-sample copies, color resolves, partial scissors and per-sample
color/depth reads. The initial23 outputs match OpenGL exactly. Native depth resolve
uses KHR_create_renderpass2 + KHR_depth_stencil_resolve and sample zero, with
temporary framebuffers retained until GPU completion. The expanded32-output matrix
still FAILS exactness for 2/8-sample depth resolves on this NVIDIA driver; 4-sample
depth resolves match. No shader fallback or authored shader change was introduced.
Scaled resolves, packed depth/stencil resolves and layered MSAA views remain open.
Alpha-to-coverage toggles are part of pipeline identity;24 on/off/alpha outputs
match OpenGL. The full56-output fixture still fails the same6 depth-resolve cases.
Forward and active GPU Scene+Forward with4-sample output each pass4 exact frames.
These are correctness checks, not whole-backend or performance acceptance.

Ordinary texture anisotropy now uses the queried/enabled Vulkan feature and device
limit. Texture level0 inherits the renderer default(initially1); an explicit1
disables anisotropy. Effective sampler state is cached. Global4 passes the normal
120-case texture matrix, but the16:1 UV stress still differs in72/120 mip cases;
the same stress with per-texture1 passes120/120. The24 deferred automatic sRGB mip
cases are excluded explicitly in both runs. Anisotropic parity remains unaccepted.

Standalone renderer adapters start with image linearization disabled. Configure
`renderer.setLinearizeSrgbImages(...)` before importing materials, matching the
application's color policy; this also controls the established `SRGB` compile
definition. Program identity includes that policy. Adapted pipelines use native
OpenGL clip depth when EXT_depth_clip_control and its feature are available;
otherwise generated vertex code performs the existing conversion. Raw low-level
Vulkan pipeline sources/SPIR-V retain their own [0,1] convention. This optional
native mapping does not resolve the outstanding deferred pixel difference.

`TestRGILightingMaterials` has 16 exact ordinary/InstancedNode Lighting/PBRLighting
frames plus six Sky cube-face, six texture-array layer and four render-texture
write/sample/rewrite comparisons, plus24 float,18 volume and21 subregion-update
images. Four mixed float MRT attachments and a depth texture add15 comparisons.
Nine format/replacement cases add18 outputs; shared framebuffer image lifetime
and rendered mips add7. Existing PostShadow adds16 moving-occluder comparisons
across software/hardware depth sampling and four filters. Four compute-written
RGBA16F volume frames using unchanged Integration.j3md bring the total to155.
Individual coverage and remaining limitations are tracked in DEV_HANDOFF.md. Matrix
attributes occupy consecutive vec4 locations without changing the existing
Instancing shader. `TestRGIMaterialPrograms` has six exact resource-update/scissor
frames and 144 texture comparisons:120 exact,24 automatic sRGB-mip cases still
differ by small channel values. The user deferred that defect. The default test
still reports failure; `-Drgi.material.deferSrgbGeneration=true` explicitly runs
the remaining120 and reports24 omitted. All72 supplied-mip cases are exact.
These are correctness results, not full rendering-path or FPS acceptance.

`TestRGIStorageImages` passes eight CPU-checked compute write/read-write/copy/sample
outputs per backend, including command replay and separate image/sampler unit zero.
StorageImageBinding captures a view and access hint; texture pixels remain GPU-owned.
Vulkan currently supports explicit float/UNORM formats in compute. Integer/formatless
images, graphics image writes and same-dispatch aliases are rejected. Array/mip view
handling still needs its native matrix. Invalid mip levels and alias rejection are
tested. No ordinary Material/shader changes are required.

`TestRGIComputeBuffers` runs actual compute writes into a nonzero aligned SSBO
range, publishes to fragment reads and verifies eight direct/replayed outputs
against CPU values on each backend. Graphics and compute use the same binding
contract; programs and native compute pipelines are compiled once. Dispatch does
not wait on the CPU. `RGIResourceBarrier` declares consumer domains; explicit
readback waits for completion. Storage-image dispatch remains open.

`TestRGIMaterialCompute` exercises the ordinary Material entry point with the
unchanged VersionCompute and TestUBO assets:16 GPU buffer checks and4 exact UBO
images, including partial CPU writes preserving GPU results, full overwrite,
resize and deletion/reimport. A buffer's actual dirty regions define CPU uploads;
clean binds retain GPU contents. Imports do not copy GPU history between devices.
Compute availability uses `Caps.ComputeShader`; the historical OpenGL43 check is
also accepted for existing backends. Calls remain on the device's owning thread.

`TestRGIBufferBindings --vulkan` verifies nonzero aligned UBO/SSBO ranges and
direct/replayed pixels. `TestRGIDescriptorBindings --vulkan` verifies two textures,
six sampler modes, shared-stage blocks, restored bindings and 300 allocations
across pool reuse. Run the same examples without `--vulkan` for OpenGL. The nine
common RGBA outputs matched byte-for-byte on the development Windows machine.
`TestRGISamplers --vulkan` adds eight exact OpenGL comparisons with unchanged
shader calculations and generated numerical declarations. `TestRGIMaterialPrograms`
compares the real loaded Unshaded.j3md sources against two ordinary OpenGL Material
draws with different transforms/colors; the71680-byte result also matches exactly.
These are correctness checks, not whole-scene or FPS acceptance.

## Additional compatibility services (2026-12-12)

Depth attachment readback accepts Depth32F output from single-sample D16, D24,
D32F and D24S8 depth aspects. RGBA16F color readback also accepts RGBA32F output,
preserving HDR values. These conversions occur only during explicit readback.
Luminance and luminance-alpha source images expand to equivalent RGB/alpha
channels at upload. RGB16F-to-packed HDR sources quantize once into native
RGB9E5 or RGB111110F storage; supplied packed images retain their native bits.
RGB565/RGB5A1 compatibility uploads expand normalized channels toRGBA8, retaining
alpha and allowing the existing sRGB view selection. Supplied mip sizes are
validated against source storage, with independent aligned destination offsets.
Stable draw replay does not repeat conversion. TestImageRaster now runs both
backends; its residual maxRGB4 difference is not accepted as byte parity.

Vulkan SDSM uses the existing depth reduction and frustum-fitting compute shader
logic, asynchronous buffer snapshots, and the original delayed-result policy.
Polls do not submit or wait; an explicit wait may drain pending GPU work. Calls
and cleanup must occur on the renderer's owning thread. Default lag is3; the
existing fitter setter changes it. Invalid depth/split/frustum inputs reject.

Run `gradlew :jme3-examples:rgiSdsmSmoke` for the native GL/VK analytical1/4cascade
comparison (assertions enabled). Optional `-PrgiNativeFolder=<directory>` selects
an already extracted native directory; normal applications use bundled discovery.
The example documents Chinese step-by-step usage and cleanup. Passing this
service check does not certify whole-shadow image parity or performance.

## Distribution

Shaderc uses official precompiled LWJGL dependency JARs; no custom JNI compiler
bridge or developer-installed shader compiler is required. Runtime dependencies
include Windows, Linux and macOS binaries for x86-64 and ARM64, selected by
LWJGL at runtime. Applications distributing this optional backend must include
its runtime dependencies, not just the `jme3-vulkan` JAR.

`shaderc-checksums.json` pins SHA-256 for the Java binding and all six native
JARs. The `verifyShaderCompilerArtifacts` task checks completeness and checksums;
the module's `jar` task depends on it. The compiler dependencies are resolved
through the existing Gradle/LWJGL distribution mechanism. A tracked copy of all
seven pinned JARs, checksums and notices is also delivered in
`native-bundles/shaderc/3.4.3`; verification checks both runtime dependencies and
that complete source-controlled bundle. Bundled notices in `META-INF/licenses` cover the LWJGL binding
(BSD 3-Clause) and shaderc (Apache 2.0).

## Verification

From the repository root, with a configured Gradle JDK:

```text
gradlew :jme3-vulkan:verifyShaderCompilerArtifacts
gradlew :jme3-vulkan:test
gradlew :jme3-examples:rgiVulkanResourceSmoke :jme3-examples:rgiOpenGLResourceSmoke
```

The resource example exercises texture upload, shader creation from the same
GLSL, pipeline and resource binding, indexed/instanced draw offsets, offscreen
readback, target replacement and release. Native results on Windows x86-64,
RTX 5060 Ti, NVIDIA 576.88 matched byte-for-byte between Vulkan and OpenGL:

| Target | RGBA8 SHA-256 |
| --- | --- |
| 128 x 96 | `ddd671222c313aa23a149f518bcee85ca863f8e68995abe71b6169e231bdb9ba` |
| 160 x 112 | `2d5535c8be1d1b6a8fd103d019f935eee9f5b8e4eec2f948c46ae570702933d3` |

The OpenGL run also verified restoration of an ordinary Material draw before
and after explicit RGI commands. The native shaderc tests cover both stages,
compiler errors and result lifetimes. Other platform binaries have checksum
coverage only; they have not been executed on this machine. These checks do not
establish Vulkan support or frame-rate parity for the complete engine pipeline.
