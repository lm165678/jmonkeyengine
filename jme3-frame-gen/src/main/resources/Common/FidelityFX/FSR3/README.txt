AMD FidelityFX Super Resolution 3.1.4 upscaler (Vulkan)

Upstream: https://github.com/GPUOpen-LibrariesAndSDKs/FidelityFX-SDK
Imported from the AMD FidelityFX SDK source distribution included with the
local AMD FSR3 plug-in. sdk/include/FidelityFX/host/ffx_fsr3upscaler.h
reports FFX_FSR3UPSCALER_VERSION 3.1.4. Files beginning with ffx_ retain
AMD's MIT notices. See LICENSE.txt for the SDK license.

Sources: sdk/src/backends/vk/shaders/fsr3upscaler/*.glsl and the required
headers under sdk/include/FidelityFX/gpu, including fsr1 and spd. Only the
eight temporal upscaling passes are used. This directory contains no frame
generation, optical flow, swapchain replacement, or UE source code.

JME adaptations
* Flatten includes, omit unused CPU, HLSL and half-only headers, and select
  one GLSL 430 FP32 permutation in jme_fsr3_config.h. Use the SPD workgroup
  reduction to avoid requiring subgroup support in the SPIR-V 1.0 compiler.
* Use combined samplers, suffix linear lookups with _linear, name shader
  resources with the m_ prefix and let JME assign Vulkan descriptor bindings.
  Output is linear RGBA16F. Normalized single-channel UAVs use RGBA8 with
  only the first channel consumed.
* Reject invalid JME motion in alpha or non-finite channels, set the
  corresponding reactivity, and bound accesses at partial workgroups.
* Luma uses SPD mip 5 for the cross-group reduction. Shading change requires
  only mips 0 through 2. Bind the consumed levels to keep both passes within
  the existing storage-image descriptor budget.
