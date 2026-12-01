# Optional Vulkan RGI backend

This module implements the offscreen resource subset documented in
`docs/RGI_RESOURCE_BACKENDS.md`. Its explicit `RGICommandContext` consumes the
same pipeline, shader bindings, vertex input and draw descriptions as OpenGL.
It does not yet render arbitrary J3MD materials, existing FrameGraph pipelines,
window swapchains or the SDK preview.

The common GLSL bodies in `MatDefs/RGI/Resource.vert` and `Resource.frag` are
authored once. `RGIGlslSource` adds the backend version, sampler layout,
instance-index convention and Vulkan clip-depth conversion. Vulkan compiles
them to SPIR-V during shader-program creation using LWJGL shaderc 3.4.3.
Compilation is outside the frame loop. Imported OpenGL Material shaders retain
their original source and do not load shaderc.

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
gradlew :jme3-vulkan:test --tests com.jme3.renderer.vulkan.VulkanShaderCompilerTest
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
