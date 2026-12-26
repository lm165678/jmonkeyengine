# FSR3 frame generation libraries

This directory contains maintenance tools. The engine packages the prebuilt
[runtime files, licenses and hashes](../jme3-frame-gen/src/main/resources/Common/FidelityFX/FSR3FrameGeneration/)
in `jme3-frame-gen.jar`. Running the application or building the engine does
not require a native toolchain. See the [Java example](../jme3-examples/src/vulkan/java/jme3test/post/TestFsr3FrameGeneration.java).

The upstream source is [AMD FidelityFX SDK 1.1.4](https://github.com/GPUOpen-LibrariesAndSDKs/FidelityFX-SDK/tree/c6efa6bf7f2027b3ec94f28578bb5965eabb9e55).
Use commit `c6efa6bf7f2027b3ec94f28578bb5965eabb9e55` with its Frame Interpolation
1.1.3 provider. Keep AMD's [project license](../jme3-frame-gen/src/main/resources/Common/FidelityFX/FSR3FrameGeneration/windows-x86_64/LICENSE.txt)
and [SDK notices](../jme3-frame-gen/src/main/resources/Common/FidelityFX/FSR3FrameGeneration/windows-x86_64/license.md)
with all variants. The portable builds also include the Zig and LLVM runtime notices.

| Platform | Distribution | Validation |
| --- | --- | --- |
| Windows x64 | Unmodified `PrebuiltSignedDLL/amd_fidelityfx_vk.dll` | Signature, SHA-256, Vulkan 1.3 and 1.4 on RTX 5080 |
| Linux x64 and ARM64 | Project build, glibc 2.28 target | Cross-compiled, ABI and ELF checks only |
| macOS Intel and Apple Silicon | Project build, macOS 12 target | Cross-compiled, ABI and Mach-O checks only |

The portable builds require a working JME Vulkan 1.3+ display and the storage
formats checked by `Fsr3FrameApi`. A dylib alone cannot make the Vulkan loader
discover MoltenVK. Device discovery, driver features and target-specific signing
or notarization requirements still need testing on actual Macs.

## Rebuild portable libraries

Use a Windows x64 host with Python 3.10+, Zig 0.15.2 and Vulkan-Headers
1.3.275. The reference headers came from Android NDK 27.2.12479018.
The Windows x64 Zig 0.15.2 ZIP used here has SHA-256
`3a0ed1e8799a2f8ce2a6e6290a9ff22e6906f8227865911fb7ddedc3cc14cb0c`.
Run from the engine root with Zig on PATH and a clean sibling SDK checkout.
If needed, obtain the latter with
`git clone --depth 1 --branch v1.1.4 https://github.com/GPUOpen-LibrariesAndSDKs/FidelityFX-SDK.git ../FidelityFX-SDK`.

```powershell
$amd = (Resolve-Path '../FidelityFX-SDK').Path
$headers = "$env:LOCALAPPDATA/Android/Sdk/ndk/27.2.12479018/toolchains/llvm/prebuilt/windows-x86_64/sysroot/usr/include"
$tools = 'jme3-frame-gen-native'
$out = 'build/fg-port'
if ((git -C $amd rev-parse HEAD) -ne 'c6efa6bf7f2027b3ec94f28578bb5965eabb9e55') {
    throw 'Unexpected FidelityFX revision'
}
python "$tools/shaders.py" $amd "$out/spv"
if ($LASTEXITCODE) { throw 'Shader compilation failed' }
foreach ($target in 'x86_64-linux-gnu.2.28','aarch64-linux-gnu.2.28','x86_64-macos.12.0','aarch64-macos.12.0') {
    python "$tools/build.py" $amd $headers "$out/spv" "$out/$target" --target $target
    if ($LASTEXITCODE) { throw "Compilation failed for $target" }
}
```

`shaders.py` verifies the two AMD tools and compiles the unmodified optical flow
and interpolation shaders. `build.py` works in a separate source copy, adapts
MSVC declarations and reserves room for 4-byte wide characters. The portable
library exposes only the manual interpolation provider. JME owns the swapchain.
`manual.cpp` checks descriptor layout and binds eight functions from the host
Vulkan loader. The first loader table stays fixed for the lifetime of the library.
The Windows runtime uses AMD's separate signed distribution and has no such hook.

## Release checks

1. Inspect exports and dependencies. The portable libraries must export
   `ffxCreateContext`, `ffxDestroyContext`, `ffxDispatch`, `ffxConfigure`,
   `ffxQuery` and `jmeFsr3SetVulkan`. On each target run
   `python3 jme3-frame-gen-native/smoke.py /absolute/path/to/library` as a
   standalone process. This checks the provider and loader table without a GPU.
2. Copy verified artifacts into the matching OS/architecture resource folders.
   Refresh `SHA256SUMS` and the pins in `Fsr3FrameLibrary.Bundle` together.
   Verify any updated Windows DLL's Authenticode signature before packaging.
3. Run `gradlew :jme3-frame-gen:test :jme3-frame-gen:verifyFsr3FrameArtifacts`
   and `gradlew :jme3-examples:fsr3FrameGenerationSmoke` on supported displays.
   Record per-platform runtime results separately from compilation checks.
