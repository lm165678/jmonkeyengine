# AMD FSR SDK 2.4.0 for Windows x86-64

These Vulkan binaries are unmodified files from
[AMD's signed distribution](https://github.com/GPUOpen-LibrariesAndSDKs/FidelityFX-SDK/tree/7539ae8b6568ad29ed78a753404351daf3b5cca7/Kits/FidelityFX/signedbin).
The loader is version 1.0.2.4555 and the upscaler is version 4.1.2.4555.
Both Authenticode signatures verified successfully with the Advanced Micro
Devices certificate (`33D35682079E201671B738B7209B4586103BC271`).

Keep [AMD's license](license.md) and [third-party notices](3rdpartynotice.md)
with redistributions. The upstream files are `Kits/FidelityFX/docs/license.md`
and `3rdpartynotice.md` at the same revision.

To update the bundle, verify both signatures with `Get-AuthenticodeSignature`,
replace the notices from the same commit and refresh [SHA256SUMS](SHA256SUMS)
and the loader's runtime pins. Run `:jme3-frame-gen:verifyFsr4Artifacts` to
check the packaged JAR. No drivers or binaries are downloaded during builds.
