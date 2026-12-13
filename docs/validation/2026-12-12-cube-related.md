# Vulkan legacy material checks, 2026-12-12

Windows, GeForce RTX 5080, NVIDIA 621.01, LWJGL 3.4.3. These results cover the
working tree based on `86c712f`, compiled into an isolated directory with JDK 25
and `--release 17`. They measure correctness. They do not assess interactive
input, window presentation or frame rate.

## Unmodified examples

`tools/rgi/run-example-smoke.py` ran each example on OpenGL 4.5 and Vulkan
offscreen with a fixed timer, 320 × 240, gamma correction, no MSAA, RGI bypass,
GPU Scene on, bindless off and GUI visible. Vulkan used retained geometry and
parallel passes. Both backends exited successfully. Triplets cover frames 60,
120 and 180. Differences use the original RGBA bytes on a 0–255 scale.

| Example | Maximum absolute channel difference | Mean absolute channel difference | Pixels with any RGB difference |
| --- | --- | --- | --- |
| TestRenderToCubemap | 2 / 3 / 2 | 0.002926 / 0.002552 / 0.001110 | 667 / 522 / 210 |
| TestMultiRenderTarget | 0 / 0 / 0 | 0 / 0 / 0 | 0 / 0 / 0 |
| TestLoadDds | 0 / 0 / 0 | 0 / 0 / 0 | 0 / 0 / 0 |
| TestShadowsPerf | 2 / 2 / 2 | 0.038464 / 0.039105 / 0.039710 | 10979 / 11107 / 11232 |

## Isolation and fixes

- The cubemap used a single implicit legacy fragment output for six color
  attachments. The Vulkan adapter now broadcasts that output to the active
  attachments in a cached shader variant. Explicit MRT outputs remain separate.
  A six-direction probe counted 6430 / 1 / 1 / 1 / 1 / 1 distinct RGB colors
  before and 6430 / 6379 / 6574 / 6198 / 5928 / 6288 after the fix.
- The DDS loader supplied sRGB metadata alongside an explicit BC7 UNORM format.
  Preserving the explicit BC7 encoding reduced the maximum difference from 74
  to zero. The BC7 sRGB format remains sRGB.
- The normal-mapped ground in TestShadowsPerf had no tangent stream. Providing
  the GL default attribute (0, 0, 0, 1) in a separate probe removed the bright
  ground. Imported Vulkan layouts now share a zero-stride default stream for
  missing attributes. The maximum difference fell from 196 to 2.
- Separate diagnostic copies used bilinear filtering without mip levels on the
  cubemap's source logo or the pond material's diffuse and normal textures.
  Each pair then matched byte for byte at all three frames. This isolates the
  residuals to the mip path without distinguishing generation from sampling.
  The original assets and filters remain unchanged. Two examples still have
  nonzero byte differences in their normal configurations.

## Offscreen application checks

TestSkyLight initially tried to sample the active color attachment through
an inactive managed-shadow sampler. The adapter now supplies a neutral binding
when the managed-shadow uniform is false. Both original mains printed
`SKY_LIGHT_PASS`, and the final Vulkan rerun matched all 49 OpenGL
`SKY_LIGHT_CHECK` lines through frame 195. A negative test using a live sampler
still raised `Cannot sample the active framebuffer attachment`.
TestManagedShadows passed both original mains. TestManagedShadowFiltering passed
on both in the isolated rerun with legacy, hardware and plane flags false.

The isolated JUnit run passed 56 tests across VulkanTextureDataTest,
VulkanGlslAdapterTest, VulkanVertexLayoutTest, VulkanUniformSlotTest,
VulkanPipelineKeyTest and VulkanParallelSnapshotTest. Local evidence under
`build/` includes `rgi-cube-final-a1/summary.json`, `rgi-cube-vk-final1/summary.json`,
`rgi-cube-sky-r2/summary.json`, `rgi-cube-sky-r3/summary.json`,
`rgi-cube-evidence.json` and `rgi-stage4-cube-shfix-ut2/unit0.log`.
