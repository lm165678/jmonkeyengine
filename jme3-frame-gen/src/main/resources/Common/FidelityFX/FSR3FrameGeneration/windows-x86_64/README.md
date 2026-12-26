# FidelityFX SDK 1.1.4 for Windows x86-64

The unmodified [AMD Vulkan library](https://github.com/GPUOpen-LibrariesAndSDKs/FidelityFX-SDK/blob/c6efa6bf7f2027b3ec94f28578bb5965eabb9e55/PrebuiltSignedDLL/amd_fidelityfx_vk.dll)
is version 1.0.1.41314 and reports Frame Interpolation 1.1.3. Its Authenticode
signature verified successfully with the Advanced Micro Devices certificate
`33D35682079E201671B738B7209B4586103BC271`.

Keep [LICENSE.txt](LICENSE.txt) and [docs/license.md](license.md) with this
DLL. Both notices match the corresponding files at the pinned commit.
The implementation uses the 1.1.4 Vulkan ABI and its manual interpolation
path. The 2.4 FSR4 upscaling loader has separate headers and device requirements.

When updating, validate the signature and the upstream revision, review
the API layout and required Vulkan features, and refresh [SHA256SUMS](SHA256SUMS)
and the Java library pin. Run `:jme3-frame-gen:verifyFsr3FrameArtifacts`
to validate the resulting JAR without a driver or a network connection.
