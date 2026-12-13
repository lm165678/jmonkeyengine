# RGI resource backend verification

The ordinary rendering path is `Renderer -> RGIRenderer -> RGIInterface -> OpenGLDrv`.
Existing application materials remain J3MD/J3M. The resource commands described here
are an explicit low-level extension that tests an API-independent contract; they do
not replace application material authoring.

`RGICommands` currently supports linear RGBA8 2D textures and offscreen targets,
triangle-list graphics pipelines with float vertex attributes, vertex/index buffer
creation and update, unsigned 16/32-bit indices, indexed instancing, target access
transitions, submission, completion, readback and resource destruction. Native GL/Vk
handles and binding-library types do not appear in these resource types.
Both backends also implement the shared `RGICommandContext`: the example creates
`RGIShaderProgram`, `RGIGraphicsPipeline`, `RGIShaderBindings` and `RGIVertexInput`,
then binds those descriptions and submits `RGIDrawIndexedPrimitive`.

The first implementation is synchronous. Upload inputs are consumed before return;
readback and destruction complete relevant work before returning. Caller buffer
positions remain unchanged. All calls and resource lifetimes belong to the creating
render thread. Upload/readback ByteBuffers must be direct; readback storage must be
writable. End a resource pass before issuing legacy material commands, updating
or destroying resources. A resource cannot be used after destruction or on another
device. Resize creates a replacement target; it does not mutate an in-flight handle.
The original raw RGIPipeline contract uses locations0–15. Typed Vulkan pipelines
validate locations/bindings/strides/formats against physical-device limits. Growing
descriptor-pool pages replace the original fixed256 sampled-texture limit.

## OpenGL

`OpenGLDrv` creates `OpenGLResourceCommands` only when this optional resource API is
used. Capability checks and the legacy renderer do not allocate this helper. The
new low-level subset requires OpenGL 4.3; this does not change the requirements or
startup behavior of the existing OpenGL renderer. End-pass restores the prior VAO
and invalidates legacy state caches before the next material draw. The caller binds
the next pass's framebuffer, viewport and clip rectangle; these are not restored.
Context loss
invalidates handles without attempting to delete stale native names in a new context.

## Vulkan

The optional ordinary `VulkanDrv.RGICreateRenderer()` facade now imports tested
Unshaded/Lighting/PBRLighting/Sky/texture-array materials, matrix instance streams,
structured UBOs and material-owned compute SSBOs/images. TestRGILightingMaterials has155
exact images including cube/array/volume and float textures, subregion updates,
write/sample/rewrite targets, mixed float MRT, depth sampling/replacement and
shared image lifetime with rendered mips, software/hardware shadow sampling and
RGBA16F compute-written volumes using unchanged Integration.j3md;
TestRGIMaterialCompute has16 buffer checks and4 exact structured UBO images.
TestRGIComputeBuffers adds eight direct/replay compute-to-fragment comparisons
per backend. These isolated checks do not establish full FrameGraph, presentation,
GPU Scene, SDK, threading or FPS acceptance. The automatic sRGB mipmap difference
is explicitly deferred; existing shader/material assets remain unchanged.

`TestRGIStorageImages` adds eight CPU-checked images per backend through direct
and replayed write/read-write/read-only compute bindings and later sampling.
The immutable `StorageImageBinding` owns no texture lifetime by itself; device
bindings retain dependencies when commands retain those bindings. Use
`RGIBarrier.STORAGE_IMAGE` between image consumers and `SAMPLED_TEXTURE` before
sampling; these flags publish GPU writes without forcing CPU readback.
Same-dispatch sampled/image aliases and duplicate image allocations are explicitly
rejected for now. Vulkan storage images currently target compute float/UNORM
formats; integer, formatless and graphics writes remain pending. Array/layer/mip
views require additional native coverage; the public allocator is single-level 2D.

The ordinary framebuffer adapter supports single/multisample 2D targets, RGBA8 and supported
R/RG/RGBA 16F/32F plus RGB111110F color formats, and explicit depth formats.
Enable FrameBuffer.setMultiTarget(true) for multiple outputs. Sample attachments
only after binding a different destination; texture views remain device-owned.
Attachment identity/layout changes rebuild the framebuffer while preserving
borrowed texture storage. Framebuffer deletion preserves caller-owned images.
Rendered mip chains are generated from GPU contents when sampled. The native
MSAA color/equal-sample copy/per-sample read matrix passes23 cases. Depth resolve
uses KHR_depth_stencil_resolve sample zero; the expanded matrix still differs from
this OpenGL driver's depth sample selection at2/8 samples, so exactness is not
accepted. See TestRGIMultisample. Packed depth/stencil and scaled resolves,
general readback conversion and other limits in DEV_HANDOFF.md remain open.
The public minimal RGIRenderTarget resource descriptor retains its RGBA8 default.

The typed Vulkan path now supports sparse/multiple vertex bindings, per-instance
divisor1, packed stride0, explicit buffer bases and shader-generated vertices.
Float/Half and signed/unsigned 8/16-bit vertex storage are supported, optionally
normalized; unsupported conversions/divisors fail rather than changing semantics.
Blend presets/custom equations, culling, color masks, depth and stencil follow
RenderState. RGIRenderTarget.Descriptor optionally selects Depth16/24/32F/24Stencil8;
the pipeline must match, and each resource pass clears depth1/stencil0. Ordinary
two-argument targets remain RGBA8 without depth. Device format support is checked.
TestRGIRenderStates and TestRGIVertexStreams document runnable comparison commands.
Native coverage is467 state/depth/stencil outputs and49 vertex/instance outputs.
Half uses an equivalent OpenGL Float reference because the existing GL importer
rejects Half storage; shared supported formats compare directly. These are
correctness diagnostics, not full scene/FPS acceptance.

The optional `jme3-vulkan` module provides `VulkanDrv` using LWJGL Vulkan 3.4.3 and a
platform Vulkan loader. The default OpenGL/examples runtime does not depend on this
module. The explicit Vulkan verification task adds it to its runtime classpath.
Both backends load the same GLSL source bodies. `RGIGlslSource` supplies backend
versions, sampler layouts, instance indices and the Vulkan clip-depth conversion.
The optional module uses official precompiled LWJGL shaderc dependencies to compile
SPIR-V at program creation. The ordinary OpenGL scene path does not load the module
or the compiler. No custom JNI compiler bridge is introduced. Compiler distribution,
licenses and checksum verification are documented in `jme3-vulkan/README.md`.

This is a real Vulkan device/graphics queue/command buffer/render pass implementation,
with sampled-image upload, vertex/index buffers, graphics pipeline, render target
transitions and image-to-buffer readback. Legacy Material support is limited to
the tested subset above; complete FrameGraph, GPU Scene, post processing, window
presentation and SDK embedding remain open. Unsupported legacy methods fail explicitly.

As of 2026-12-05, Vulkan submissions use three reusable command/fence slots rather
than waiting for queue idle after each submit. GPU completion tokens are supported
with owner-thread poll/wait/retire and immutable producer-visible outcomes. Host
updates, staging release, readback and explicit destruction still drain prior use.
Device errors prevent reuse; teardown retains ownership until idle or confirmed
device loss. This is not yet a full deferred resource allocator or legacy adapter.

Only Windows x64, NVIDIA RTX 5060 Ti / Vulkan 1.4.303 was executed in this checkpoint.
Linux/macOS and other GPUs are untested; macOS needs a Vulkan portability implementation
and further instance/device portability work. No Vulkan swapchain was created.

## Reproduce

Run from the engine root with the configured Java 25 Gradle toolchain (sources target
Java 11):

```text
gradlew :jme3-examples:rgiOpenGLResourceSmoke
gradlew :jme3-examples:rgiVulkanResourceSmoke
```

`jme3test.renderer.TestRGIResources` is also directly runnable. With `--vulkan`, it
creates an independent Vulkan device; without it, it creates an OpenGL 4.3 offscreen
context. Neither entry point builds or launches the SDK. Shader fixture provenance
and the retained historical binaries are documented in
`jme3-examples/src/main/resources/MatDefs/RGI/README.md`.

The test executes identical resource commands with nonzero vertex byte offset 16,
index byte offset 4, first index 2, base vertex 1 and first instance 2. It uploads a
2x2 texture, updates initially uninitialized vertex data, draws two textured instances,
reads back at 128x96 and 160x112, verifies colors and caller buffer positions, recreates
targets and verifies destroyed-handle rejection. OpenGL additionally renders a real
Unshaded J3MD material before and after the resource passes and compares every byte.
The same run rejects foreign handles, heap uploads/readbacks, read-only destinations
and cross-thread calls, then deliberately fails a draw inside an active pass and
closes it. OpenGL still renders the legacy material afterward; Vulkan rejects
subsequent use of its closed device.

The native checks on 2026-11-30 produced identical OpenGL/Vulkan RGBA8 bytes:

| Size | SHA-256 |
| --- | --- |
| 128x96 | `ddd671222c313aa23a149f518bcee85ca863f8e68995abe71b6169e231bdb9ba` |
| 160x112 | `2d5535c8be1d1b6a8fd103d019f935eee9f5b8e4eec2f948c46ae570702933d3` |

Both runs print `RGI_RESOURCE_CONTRACT_OK`. The OpenGL run also prints
`RGI_LEGACY_MATERIAL_RESTORE_OK`. Readback artifacts are written under ignored
`build/rgi-resource-verification`. These small correctness checks are not FPS or full
scene parity measurements; renderer/scene performance evidence is recorded separately.

The documented Gradle compilation and both verification tasks also passed on
2026-11-30 using the configured Java 25 toolchain and Java 11 source target.
