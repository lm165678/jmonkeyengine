# Shaderc binary handoff

`3.4.3` contains the official LWJGL Java binding and six precompiled native JARs
for Windows, Linux and macOS on x86-64 and ARM64. They contain the platform
DLL/SO/dylib files and require no user-side native compiler. Origins are the
`org.lwjgl:lwjgl-shaderc:3.4.3` Maven artifacts with the classifiers in the manifest.
SHA-256 values and LWJGL/shaderc licenses accompany the binaries.

The optional Vulkan module keeps its normal Maven runtime dependencies so
published dependency metadata remains intact. Distribute those runtime JARs with
the module; merely copying the jme3-vulkan JAR is insufficient. The module's
verifyShaderCompilerArtifacts task verifies both resolved and tracked copies.
Windows x86-64 native execution passed; other platforms have checksum coverage
only. Existing LWJGL base/Vulkan dependencies retain their usual distribution.
