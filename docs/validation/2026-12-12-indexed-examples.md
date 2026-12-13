# Windows Vulkan examples and indexed material checks, 2026-12-12

Engine base `86c712f65`, SDK base `601734618`, with uncommitted workspace changes.
The earlier [Present checkpoint](2026-12-12-present-checkpoint.md) describes
the comparison baseline. The worker partitioning follows v67. Its descriptor
packet now also carries the shared second set, so the old recorder hash only
identifies that baseline. The v71 packet-pooling experiment is not used.

## Feature evidence

- [Cubemap, SkyLight, BC7, MRT and missing vertex input](2026-12-12-cube-related.md).
  The six faces now have content. TestLoadDds and TestMultiRenderTarget
  match in all three RGBA readbacks. TestRenderToCubemap and TestShadowsPerf
  retain maximum absolute channel differences of 3 and 2. The differences
  disappear when mip filtering is disabled on the source images in isolation.
  Production filtering remains unchanged.
- [TerrainGrid readiness](2026-12-12-terrain-grid-readiness.json).
  The example waits for four visible tiles and their collision bodies before
  starting player physics. The first three matched simulation samples have
  the same player heights. Maximum RGB delta is 2. Both backends still warn
  about eight missing peripheral tiles in this sparse data set.
- [Original mains](2026-12-12-inventory-recheck.md) and
  [additional checks](2026-12-12-indexed-extra.json). The historical inventory
  of 432 is a coverage list. These follow-ups use actual assertions or
  matched captures. They do not certify all historical captures or interactive
  inputs. The original TestRemoteCall failure was already shared by GL.
- TestBakedDirectLightmap runs capture and playback on both backends. Only
  the capability checks in BakedDirectionalShadow and ShadowManager changed.
  The older GL 3.0 path is preserved. No source shader assets, probe sampling,
  PBR lighting equations, lightmap baking math or environment light math changed.
- The [original probe boundary](2026-12-12-probe-boundary.json) still fails
  on Vulkan at phase 14. Identical sampled depth and inverse projection inputs
  reconstruct Y just above and below -2. A diagnostic receiver offset restored
  all 128 phases. The offset and any change to probe tolerance are excluded.
- FSR2 selects a compatible provider before calling native APIs. The Vulkan
  implementation uses the existing AMD FP32 compute kernels, with backend
  source adaptation, a workgroup reduction and RGBA8 storage for one- and
  two-channel UNORM intermediates. Shader assets are shared. Kernel names,
  sampler views, storage mip views and constant scratch are cached. Size
  changes release internal surfaces. External images remain caller-owned.
  These checks concern temporal upscaling only. No frame generation is included.

## Draw reuse and diagnostics

See the [Vulkan usage guide](../../jme3-vulkan/README.md#indexed-material-textures)
and [native test results](2026-12-12-indexed-native.json). Indexed material
sampler2D inputs use a dynamically uniform index, one per Draw. The device
table is shared by serial and parallel recordings. The OpenGL material handle
path remains available. Unsupported logic keeps its original Shader.
User-visible asset source files remain unchanged.

`jme.vulkan.preparedDrawDiagnostics` is false by default and is read when
VulkanDrv is initialized. Only diagnostic JVMs collect the Draw, descriptor
write and native recording counters. The usual JME Statistics object still
obeys its existing independent enable flag. Timers for explicit GPU queries,
image readbacks and benchmark loops are not activated by material indexing.

The two-quad check reads all 128 pixels after each step. The initial two
entries suffice for another 64 stable frames and a material texture swap.
Changing one sampler adds one entry. Updating image content, switching off
and switching back preserve expected RGB. In the normal run a zero write
counter indicates instrumentation was disabled, not that no descriptors
were written. The opt-in diagnostic example checks static and moving scenes
with 100,000 model roots, not the default 300,000. A prepared submission
is a reusable draw description. GPU indirect commands and dynamic parameters
remain live. A material hit is distinct from native command-buffer reuse.

## Follow-up on the 98 incomplete constructor checks

The [first 18 original mains](2026-12-12-inventory-recheck.md) and
[10 additional mains](2026-12-12-indexed-extra.json) include 22 dual passes,
five failures shared with GL and the Vulkan probe-boundary failure. The GL
TestGiEnvironmentSpecular run timed out after 107 of 126 configurations.
Rerunning both APIs in five groups with the existing --case option covered
all 126 unique cases per backend, each with five stages and exact restoration.
This counts as functional coverage, with the single-process GL timeout retained.
The shared failures are TestTiledDeferred, TestAutomaticSceneServices,
TestGiPagedStreaming, TestDirectionalProbeLightmap and TestGiVisibilityFiltering.
Process exit code alone is insufficient for these examples.

The [review of the remaining 70](2026-12-12-shared-smoke-review.json) found
45 environment issues, nine shared failures, two completed tests with stale
timeouts, 13 inconclusive cases and one direct GL call in TestAlphaToCoverage.
The latter now tests the active renderer. Its coverage and anisotropy assertions
pass on both backends. The [follow-up evidence](2026-12-12-indexed-extra.json)
preserves the original contexts, markers and image differences.

| Prior inconclusive cases | Observed results |
| --- | --- |
| TestGpuSceneSettings, TestGpuSceneInstancedNode | Both Display mains passed, including capability fallback and restoration. The fixtures now temporarily mask both ways to advertise compute support, then restore only the original caps. The two-type test used 8,192 instances. |
| TestSceneIteration, TestIssue2068 | Both Display mains exited normally with matching tree and deserialized output after normalizing array identities. |
| TestDeferredTerrainFeatures, TestPBRTerrainRenderPath, TestSSAO2, TestShaderNodesStress | The examples install their own profiler. The opt-in captureWithAppState hook collected three nonuniform frames on each backend without taking over that profiler. Maximum channel differences were 12, 3, 4 and 0 respectively. |
| TestPhysicsCharacter | Using current jme3-jbullet classes instead of an incompatible binary produced three paired captures with maximum channel difference 2. |
| TestRenderToMemory, TestRayCasting | The actual CPU images were nonuniform and changed with rotation. RGB maximum differences were 4 and 0 respectively. |
| TestAwtPanels | Both AWT panels presented images using the requested internal backend. The 3D image differed by at most 2. Live timing text differed. Replacing it with a fixed string in a separate diagnostic yielded identical GUI pixels for both samples. |
| TestShaderImage | No successful GL reference. The old GL fragment image shader failed to compile and Vulkan rejected graphics storage images. No single-backend success claimed. |

The AWT checks use tools/rgi/RgiSwingOutputCheck.java in dedicated processes.
These exercises leave visual differences open, particularly the terrain result.
The archived environment issues require separate fixtures or dependencies.

## Measured diagnostic behavior

With no preparedDrawDiagnostics setting, the normal material run reported
`enabled=true diagnostics=false writes=0` and passed its readbacks. With
diagnostics enabled, both serial and worker runs recorded three writes total.
The 100,000-model diagnostic run wrote 16 slots, captured 4,864 material
records and hit 875,520 times. With diagnostics disabled, both GL and Vulkan
had zero RGB differences between their own indexed and conventional renders
on both sampled views. The two-worker checks passed 3,840 Draws and a
separate 32-frame, 24-Pass-per-frame test.

| 100,000 models, diagnostics off | GL ordinary | GL Bindless | VK ordinary | VK indexed |
| --- | ---: | ---: | ---: | ---: |
| Static mean, ms | 15.325 | 13.288 | 15.641 | 16.476 |
| Moving mean, ms | 23.661 | 22.496 | 24.615 | 24.552 |

This is one short run of 120 samples per phase with concurrent functional
tests. The VK indexed case did not show a consistent speedup. These numbers
cannot establish UE4 parity, and the image checks compare each API to itself.

## Windows P0

[Timing and pixel evidence](2026-12-12-indexed-scene6.json) separates an
instrumented fixed-frame comparison from a throughput run without GPU
queries or per-swap timers. Scene6 uses the actual SDR Display, Forward,
640 × 360, VSync off, GPU Scene on, bindless off, RGI bypass on and camera
motion amplitude 0.125. Early retention and read-only buffer caching were
explicitly enabled for Vulkan. This run tests the ordinary presentation path.

Each throughput process rendered at least 120 seconds before a further
2,000 warmup frames and 10,000 samples. Historical GL ran at 132.514 and
138.035 FPS. Current GL ran at 133.043 and 594.563 FPS. Vulkan ran at
786.364 and 636.461 FPS. The first two GL runs each spent more than 6.6 ms
median outside the application callback. The second current GL run spent
0.421 ms there. The platform gap includes non-present work. Background
activity overlapped portions of the run. These are raw observations and
cannot establish a stable 10 FPS margin or a general backend speedup.
The wall-clock warmup advances the camera by varying amounts. Compare RGB
only in the fixed-frame run. A Windows process that exits with 0xC0000005
on startup is recorded as a failed attempt before a retry.

The instrumented fixed-frame sample matched the historical GL RGBA hash
on current GL. Vulkan differed in 279 of 230,400 RGB pixels (maximum 7).
These short-run CPU, GPU and swap medians overlap, so they cannot be added
to predict throughput. The platform gap measures more than just Present.

| Instrumented diagnostic | Mean FPS | Median CPU submit, ms | Median GPU, ms | Median GL swap, ms | Median platform gap, ms |
| --- | ---: | ---: | ---: | ---: | ---: |
| Pre-Present OpenGL | 336.764 | 2.1402 | 0.3120 | 0.4544 | 0.6059 |
| Current OpenGL | 299.711 | 1.9967 | 0.3098 | 0.4087 | 0.5487 |
| Vulkan | 391.882 | 1.7198 | 0.3193 | unmeasured | 0.7315 |

The instrumented GL run lost 37.053 FPS despite lower median submission
and swap times. It does not meet the 10 FPS criterion in this sample.
The uninstrumented long runs have substantial variance.

A separate OpenGL comparison ran after the example jobs and builds stopped.
The first two window processes exited without warmup and measurement markers,
even though their final exit status was zero. They are excluded. The runner
now rejects incomplete measurements. Rechecking its validation against saved
logs accepted all nine prior complete records and rejected both empty records.

| Isolated valid pair | Throughput, FPS | Median CPU submit, ms | Median platform gap, ms |
| --- | ---: | ---: | ---: |
| Current OpenGL | 130.840 | 0.6448 | 6.7133 |
| Pre-Present OpenGL | 135.470 | 0.5886 | 6.5150 |

Both completed 120 seconds of wall warmup, 2,000 extra warmup frames and
10,000 measured frames. Draw counters, GPU queries and detailed swap timers
were disabled. The observed 4.630 FPS drop is within 10 FPS for this pair.
The missing first pair prevents an ABBA conclusion. Both programs logged
103 skipped linked lightmap overrides due to a changed Sponza source model.
The comparison uses the local assets as loaded. It cannot validate those
skipped overrides or a scene with a freshly relinked lightmap.

The [material baseline](2026-12-12-core-material-baseline.json) reproduces
the same 26 existing MaterialMatParamTest failures on the frozen and current
classes, including expected and actual uniform values. The normal Vulkan and
selected core suites were run separately. No test was weakened to accept
these failures. SDK packaging, SDK GUI launch, HDR and Vulkan Display with
RGIBypass=false were outside this verification.
