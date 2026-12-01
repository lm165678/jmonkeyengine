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
Vertex attributes use locations 0–15; the initial Vulkan descriptor pool supports
256 concurrently allocated sampled textures.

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
transitions and image-to-buffer readback. It is not a Vulkan implementation of legacy
Material, FrameGraph, GPU Scene, post processing, window presentation, or SDK embedding.
Unsupported legacy methods fail explicitly. Those are later migration stages.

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
