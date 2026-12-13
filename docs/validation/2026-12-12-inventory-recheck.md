# Original-main rechecks for Vulkan and OpenGL, 2026-12-12

The [paired evidence](2026-12-12-inventory-recheck.json) covers 18 self-verifying examples selected from the 98 cases where the constructor harness could not finish on either backend. Each application ran its own main method and checks. Three extra shadow modes bring the total to 21 pairs. The log records source hashes, contexts, exit codes, markers and original build directories. Binaries are isolated snapshots taken as the fixes landed. These runs do not measure FPS or establish pixel equality across all examples.

| Result | Distinct mains | Paired checks | Examples |
| --- | ---: | ---: | --- |
| Both passed | 16 | 19 | TestRGIResources, TestManagedShadows, TestManagedShadowFiltering (default, plane, software, hardware), TestTerrainMaterialParity, TestTerrainSurfaceFeatures, TestTerrainIndirectLighting, TestGiProbeShadows, TestGiMultipleBounces, TestGiProbeRegions, TestPbrDeferredParity, TestSkinTransmission, TestFsr2Backend, TestUpscaling, TestSrgbPresentation, TestBakedDirectLightmap, TestSkyLight |
| OpenGL passed, Vulkan failed an assertion | 1 | 1 | TestGiProbeInterpolation |
| Same failure on both APIs | 1 | 1 | TestTiledDeferred --smoke exceeded the managed shadow budget of 64 active lights |

In [TestGiProbeInterpolation](2026-12-12-probe-boundary.json), phase 14 samples an exact probe-volume boundary. The same sampled depth reconstructed Y as -1.99999988 on OpenGL and -2.00000024 on Vulkan. The expected 102 became 0. A diagnostic inward offset of 0.00001 world units passed all 128 phases. The original case remains a failure even though the process exited with 0. The example, probe lighting and shaders were left intact.

## Corrected paths

- TestSrgbPresentation previously stopped in the Vulkan main sRGB switch. The 8-bit renderbuffer path now switches compatible sRGB and UNORM views without discarding existing color. The low-level RgiSrgbWriteCheck passes repeated switches, clears and draws. Floating-point presentation has a separate conversion path.
- TestManagedShadowFiltering previously rejected uploaded Depth32F textures. The Vulkan upload uses D32_SFLOAT and the depth aspect. All four filtering configurations passed. The original TestTerrainSurfaceFeatures completed with a longer application timeout.
- TestFsr2Backend selected the first provider regardless of renderer and called glGetInteger without an OpenGL context. Both the example and the OpenGL provider now check compatibility. The native Vulkan provider dispatched the seven AMD FP32 kernels over the existing RGI compute path. The GL and Vulkan runs each reported their own provider and passed a ten-frame HDR and history-reset test. No shader assets changed.
- TestUpscaling passed all 32 stages on each backend across Forward, Deferred, TiledDeferredCPU and TiledDeferredGPU. These check movement, velocity, disocclusion, GUI and restoration. The largest static edge range was 0.09375 on OpenGL and 0.09423828 on Vulkan against the example limit of 0.25.
- The focused VulkanShaderReflectionTest, VulkanTextureDataTest and VulkanPipelineKeyTest run passed 35 of 35 tests. The isolated log and native check are in `build/rgi-inventory-compile-fsr4`. The final paired run in `build/rgi-inventory-fsr5` used reusable Vulkan constant buffers. The example CLI selectors were subsequently documented and aligned with the 1.0 context used by the diagnostic.

### Direct-buffer diagnostics

The Vulkan TestUpscaling run logged 83 direct-buffer disposal errors (82 buffers of capacity zero and one of capacity four). The standalone FSR2 run logged none. In the historical Vulkan logs, 198 of 392 cases already had capacity-zero errors and 24 had capacity-four errors. The original TestUpscaling logged 15 capacity-zero errors before its first readback failed.

A CPU-only JDK 25 diagnostic called `BufferUtils.destroyDirectBuffer(BufferUtils.createByteBuffer(size))` for sizes 0, 4 and 128. All three logged the error at ReflectionAllocator.java line 130, where the reflective cleaner method was inaccessible. Opening only java.base/jdk.internal.ref in a diagnostic JVM resolved all three. Opening only java.base/sun.nio.ch still produced all three errors. Logs are under `build/rgi-inventory-allocator-cpu/run0.log` through `run3.log`. No VM defaults or allocator implementation changed. The logs indicate that explicit disposal failed, without measuring retained memory. The existing deprecated allocator warrants separate review.

## How this fits the inventory

The [historical inventory](2026-12-12-existing-example-progress.json) contains 432 entries. Of 392 constructor pairs, 288 finished on both APIs. Among those, 106 had nonuniform exact captures, 164 had nonuniform differences, 15 stayed uniform on both, and TestExplosionEffect had an initially uniform sample on both. The two Vulkan-only uniform cases are covered by [the cubemap recheck](2026-12-12-cube-related.md) and [the equal-readiness terrain check](2026-12-12-terrain-grid-readiness.json).

Two constructor cases originally finished only on OpenGL. [TestMonitorApp](2026-12-12-window-functions.json) and [TestTessellationShader](2026-12-12-present-followup.json) passed their follow-ups. Four others finished only on Vulkan. Of the 98 double negatives, the 18 mains above leave 80 outside this focused main subset. Those include audio, physics, external assets and interactive cases. Their names are recorded in the JSON. The remaining 40 inventory entries had separate launcher, CPU or service coverage. [TestRemoteCall](2026-12-12-present-functions.json) hit the same serializer lock on both sides. It is excluded from Vulkan-specific failures.

No count here promotes a missing prerequisite, launch-only result or uniform frame to a visual pass. The first attempts during a concurrent rebuild were superseded by isolated classpaths. The historical differences still need purpose-specific classification where no later evidence exists.

## Reproduction

Use an absolute Windows runtime classpath including the compiled engine, jme3-examples and the jme3-lwjgl3 and jme3-vulkan service resources. The config uses the same java_bin, classpath and vm_arguments fields as run-example-smoke.py. Start from the engine root and supply a fresh output directory.

```powershell
python tools/rgi/recheck-inventory-mains.py build/rgi-stage4-nonuniform-recheck1.json build/rgi-recheck-new post.TestFsr2Backend post.TestUpscaling post.TestSrgbPresentation light.TestManagedShadowFiltering light.TestManagedShadowFiltering:plane light.TestManagedShadowFiltering:software light.TestManagedShadowFiltering:hardware
```

RgiOriginalMain selects desktop OpenGL 4.5 or Vulkan 1.0 with bypass enabled and audio disabled. It preserves each requested offscreen context. TestRGIResources selects an explicit Vulkan device. The runner requires the expected completion markers and checks the FSR2 provider identity. The timeout allows at least 360 seconds per process. The Windows P0 baseline still requires separate frame submission, GPU rendering and presentation measurements for performance acceptance.
