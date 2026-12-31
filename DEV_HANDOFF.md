## 2026-12-31 Instance Lightmap Java 11 compatibility

Engine working tree based on 7ac6efeee, SDK master ff47098c unchanged.
The original engine-only Gradle `:jme3-core:compileJava` failed with three
Java 11 syntax errors. Replaced records and pattern bindings in the main
sources and example, and replaced the newer absolute buffer copy with a
Java 11 bulk copy using a private source cursor. The atlas key still compares
all six fields. The public API, asset format and Gradle targets are unchanged.

- JDK 25, Gradle 9.8.0, offline. Forced `:jme3-core:compileJava --rerun` and
  `:jme3-examples:compileJava --rerun` passed. Both affected core classes,
  their nested classes and TestInstanceLightmaps have class file version 55.
  The core test filters `com.jme3.scene.instancing.*` and
  `com.jme3.renderer.gpuscene.GpuSceneInstancedNodeTest` passed 47/47.
- Isolated control `build/ilm-java11-20261231-145427` ran the same four
  InstanceLightmapsTest cases on each side. The two original core files were
  compiled separately with --release 17 for this control only. The fixed
  classes came from Gradle's main output. Class origins were logged. Both
  passed 4/4, including zero mismatches against the source for all 448
  RGBA16F bytes across three page groups and unchanged source cursors.
- No rendered-frame or FPS comparison. The original Java 11 build failed
  before rendering. These CPU-side compatibility checks do not measure
  display output, GPU work or frame timing. SDK build remains with the user.
  Run the actual Gradle compile tasks before relying on isolated test builds.

## 2026-12-31 Instance Lightmap long warm-up retest W1235

Engine 94b05c80e and SDK dd2ed0ccd remain compatible. No implementation
change. See the [measurements](docs/validation/2026-12-31-instance-lightmap-warm.md)
and [local comparison viewer](build/ilm-warm-1235/report/index.html).

- Used the verified edf2baecd baseline and 94b05c80e off/on artifacts.
  The four unbaked regression scenes have no instance atlas owners.
  Route rehearsal after 3,000 stationary frames found an additional graphics
  pipeline in the ship and Jungle. All 1,890 timing boundary checks across
  63 processes matched the resource counts at the end of route rehearsal.
- Across the 12 scene/phase medians, Windows P0 FPS changed by +0.67% off
  and +1.01% on versus baseline. Offscreen changes were +1.13% and +5.28%.
  Keep extra checks separate. The large TestSDFGI offscreen off-state drop
  and TestSDFGI2 P2 on-state drop did not repeat consistently.
- Keep the TestSDFGI C1 outlier and the ship comparison open. The ship
  baseline alone varied by 461,487 over-tolerance pixels between F1 and F2
  out of 14,515,200. Compare history and indirect lighting at matched poses
  before attributing the differences to instance lightmaps or the system.

## 2026-12-31 Instance lightmap atlases and validation

Use engine 94b05c80e with SDK dd2ed0ccd. The baseline was edf2baecd.
See [ILM1 validation](docs/validation/2026-12-31-instance-lightmaps.md)
and the local [comparison viewer](build/ilm1/report/index.html).
No driver, Draw cache, or RayFlux implementation changes.

- Static opaque PBR sources under InstancedNode and FastInstancedNode
  can share indirect RGBA16F pages. Keep sources and stable Fast IDs.
  InstanceLightmaps.install publishes a layout on the scene thread.
  setEnabled(false) returns to the original batch and keeps the layout.
  Installing null clears it. See jme3test.light.TestInstanceLightmaps.
- CPU instancing writes an inset UV rectangle in the affine bottom row.
  GPUScene appends 16 bytes per baked instance to cull metadata and writes
  the row after culling. INSTANCE_LIGHTMAP handles UVs and restores the
  affine row before projecting previous positions. No extra vertex attribute.
- 39 unit tests passed. Native BVH, save/reload, rollback, repeated bake,
  layout reuse and resize, identity, Bullet controls and undo were exercised
  separately. Non-TAA steady off states matched all eight draw counters in
  36/36 comparisons. TAA matched in 14/24. Deviations were one or two hits
  and inverse misses, with zero steady GPUScene submission builds. Check
  first-frame rebuilds separately. Legacy Fast without GPUScene still built
  130 submissions in 130 frames in both versions.
- RG velocity matched across 336 comparisons. Ordinary instance batch
  switches temporarily invalidated history. Dual-page validity matched by
  frame 1 and residual RGB after disabling was below tolerance by sample 32.
  All 108 steady unbaked, disabled and cleared RGB pairs were identical.
- F still FPS (original / off / on) were 691.8 / 893.8 / 593.3,
  469.2 / 384.2 / 464.6, 239.6 / 237.6 / 192.7 and 181.8 / 229.9 / 198.2
  for TestSDFGI, TestSDFGI2, ship and Jungle. Full three-phase F counts
  above 2/255 were 638 / 942, 49 / 62, 3547 / 3494 and 28 / 42
  (off / on versus original, each out of 14,515,200). No mapped instances
  in those four scenes. Consult the report for Windows P0, profiler timings,
  repeated runs and outliers. Performance parity and flicker remain unproven.
- Pending: full SDK UI and Probe flow, OpenGL, Temporal on legacy instances,
  per-instance direct shadows, streaming/VT and large resident set budgets.
  Atlas textures are resident with no mipmaps. Re-bake after moving sources.

## 2026-12-31 Matched original, continuous lightmap adjustment and release

[Fresh comparison](docs/validation/2026-12-31-lightmap-comparison.md)
uses engine 11bc37331 and e6595f5a6 with SDK cd03c40f5. No engine,
SDK, cache or driver changes. Local reports are in
build/lm-11bc/report/S2355/index.html and build/lm-11bc/report/H0006/index.html.

- S2355 ran 36 serial Vulkan processes, then H0006 ran 48 and
  16 further timing controls. All 100 intervals were disjoint. Both
  TestSDFGI2 builds had zero baked receivers. Still FPS across six pairs
  went from 435.9 to 450.8 after 700 warm-up frames and 591.0 to 647.8
  after 4,000. Windows P0 went from 477.6 to 446.2 across two pairs.
  Differences changed sign across repeats. Sampled image counts above
  RGB delta 2 were 227 and 256 per 87,091,200 for the two offscreen sets.
- H0006 tested original 1.0, new fixed 1.0, drag to 1.5 and drag back to
  1.0, in that order in the tables. Stationary hold FPS medians were
  2,734.0, 2,750.7, 2,665.9, 2,878.1 on TiledDeferredGPU and
  3,658.0, 3,524.8, 3,308.6, 3,201.2 on Forward. The equal-gain return
  had zero changed pixels per 6,220,800 sampled per path during hold.
  All 48,000 stationary receiver observations retained their last
  binding and parameter contents. No prepared submissions were built
  during the drag or hold. Camera motion still switched bindings.
- The initial timed rounds varied substantially. See the additional
  matched-order runs at 400 and 8,000 warm-up frames in the FPS tab.
  They are reported separately from the main measurements.
- Instrumented render-thread API calls only. SDK mouse events, OpenGL
  and presentation during TestLightmap were outside this check. See
  the report for per-run variance and separate CPU/GPU timings.

## 2026-12-30 Lightmap binding reuse after release

[H2243 verification](docs/validation/2026-12-30-lightmap-h2243.md) uses
fresh TestLightmap measurements for engine 11bc37331 and e6595f5a6,
paired SDK cd03c40f5. Local interactive results are in
build/lm-11bc/report/H2243/index.html. No implementation changes.

- Vulkan TiledDeferredGPU and Forward held the same three receiver
  bindings and RGB values from the last adjustment through all 1,000
  stationary frames in seven new-build traces. No prepared submission
  builds occurred. Moving the camera switched bindings at constant gain.
- Both paths had 0 changed pixels per 6,220,800 sampled at fixed gain.
  Late hold FPS went from 2783.0 to 2719.3 and 3671.6 to 3658.1 respectively.
  The baseline has fixed gain 1.0. The adjusted build held 1.5.
- See the report for the initial version allocations, primed controls,
  profiler rerun and timing ranges. This was an offscreen API test.
  SDK pointer events and Windows P0 presentation remain untested.

## 2026-12-30 TestSDFGI2 repeat and Draw counter clarification

[Repeat S2-2207](docs/validation/2026-12-30-lightmap-s2.md) compares
engine 11bc37331 with e6595f5a6 at white 1.0, paired SDK cd03c40f5.
The local build/lm-11bc/report/LM1-S2-2207.html separates this scene
from historical LM1. The earlier LM1-S1-2139.html is unchanged.

- Still FPS went from 449.7 to 437.3 in C1-C4 and 636.4 to 543.2 in L1-L4.
  C4 dropped 31.38% and L1 dropped 29.70%. Same-order controls C5 and L5
  gained 5.93% and 8.20%. Keep the long-warm decline open and investigate
  CPU submission and waits. Windows P0 moving results changed sign across
  two pairs. Timing does not establish a cause.
- Across 58,060,800 matched pixel samples per group, C and L had 212 and
  234 samples above RGB delta 2. Both peaked at 18 pixels in light rotation
  frame 32. The original C self-comparison peaked at 19. Sampling can miss
  short flicker. The scene has 104 geometries and no baked receivers.
- In the separate historical TestLightmap audit, changing gain for 130 frames
  rotated 390 bindings on both paths. TiledDeferredGPU counted 390 misses
  and Forward recorded 390 sequence hits. Both retained PreparedDraw and
  PreparedSubmission identities with zero submission builds during the drag.

## 2026-12-30 TestSDFGI1 repeat and LM1 report

[Repeat S1-2139](docs/validation/2026-12-30-lightmap-s1.md) compares
engine 11bc37331 with e6595f5a6 at default settings, SDK cd03c40f5.
The local build/lm-11bc/report/index.html keeps the LM1 runs separate.
The FPS and Draw tabs pair both builds and explain the counters in Chinese
and English. Edge checked 56 image comparisons and 133 historical timing rows.

- C1-C4 still median went from 766.9 to 903.6 FPS, with 0 pixels above
  RGB delta 2. C4 alone fell 36.5%, then same-order C5 gained 9.9%.
  The independent Windows P0 still pair was 847.1 to 844.5 FPS. Timing
  varied with run and round. No consistent cause or speedup established.
- The C4 light rotation frame 4 peak of 638 pixels also occurred between
  old runs C3 and C4. Retain the outlier and check for temporal drift.
  This J3O had no baked receiver bindings. Use TestLightmap for actual
  gain changes. Per-instance baked atlas support is still a proposal.

## 2026-12-30 Lightmap indirect controls and lossless storage

Engine LM1 on `dev_feature_lightmap_baker` base `11bc37331` pairs with
SDK `master` implementation `cd03c40f5`. See [usage](lightmap优化.md) and
the [validation record](docs/validation/2026-12-30-lightmap-lm1.md).
The local report is `build/lm-11bc/report/index.html`. The tested core/VT
source manifest SHA-256 starts `da5bd5819384`. Its generated version stamp
predates the build, so consult the ORIGIN entries for classes and shaders.

- WorldSettings supplies linear RGB times intensity through each view's
  automatic bindings. GI_LIGHTMAP_ADJUST is static in supporting techniques.
  Only sampled indirect RGB changes. Keep static receivers at gain zero.
  Vulkan, draw caching and RayFlux code are unchanged.
- LightmapImage and VT v4 retain RGBA16F and all mip bytes. Seven isolated
  originals and 1,119 pages passed. J3O bytes 146,759,368 to 32,308,555,
  VT bytes 165,581,116 to 35,217,990. Keep originals for old runtimes.
  CompressLightmaps verifies a new output tree. No TestGame writes.
- Core and VT passed 84 tests. M-VD-4-base/new default and restored frames
  had zero changed pixels. Long-VD-4-base/new default was 4657.8 to 4370.6
  FPS. Mdiag2 had zero submission builds during adjustments despite VD
  binding misses. Forward sequence hits stayed at 390 per 130 frames.
- Vulkan TiledDeferredGPU A-VD-0..3-base/new-default, 960x540, had 22,742,
  70, 2,269 and 3,214 pixels above RGB delta 2 across 28 frames each.
  Still FPS changed from 814.4 to 661.3, 317.0 to 343.5, 241.1 to 208.0
  and 218.9 to 195.3. TestSDFGI rotation frame 16 also diverged in the
  old repeat. Check both continuous runs, isolated phases and separate
  Windows P0 timings before attributing differences. Timing parity and
  absence of intermittent flicker remain unproven.
- The report was checked from its local file URL in Edge. The SDK was
  neither built nor launched. Recheck live editing, undo, reload and baking
  after the user's SDK build. No forced three-version exhaustion test.

## 2026-12-30 PointShadow240 follow-up

Engine `dev_feature_lightmap_baker` implementation `a2b9aaf74` pairs with SDK
`master` implementation `6d46ae22`. This engine change only records the
[next four optimizations and measurements](tilebasedShadowMap待优化.md).
The SDK isolates MotionPath previews. Per-geometry sorting, GBuffer light
filtering, instanced lamp markers and separate shadow GPU timings are pending.
The 240-caster tests used scene copies. Keep the no-WorldSettings control
separate from the unresolved brightness differences with GI and post effects.
The local SDK report is in `build/point240-analyze-261230-1125/report/index.html`.

## 2026-12-30 Tiled point shadows and T4 validation

Engine `dev_feature_lightmap_baker`, T4 changes on `cd7897968a8e`, with
SDK `master` at `19b3cd130b8a` as the unchanged integration reference.
No SDK build or launch. The December 29 optimization discussion below
predates this implementation. See the [validation record](docs/validation/2026-12-30-tiled-shadows-t4.md)
and the [local comparison viewer](build/tbs-cd78-tetra/report/index.html).
Preserve the local build/tbs-cd78-tetra directory before cleaning.

- Keep the existing viewport switch off by default. With tiled local lights,
  validate the entire packet before allocation. Eligible point lights use
  four projections in a single guarded tile with vertex and fragment shaders.
  The six-camera fallback covers incompatible batches. Spots keep one face.
  The new quality preferences select tetrahedral points and Depth16. See
  TestTiledShadows for the render-thread API, debug overlay and restoration.
- Only TiledShadowBatch requests GpuSceneGeometry.tiledShadow. Visible pairs
  use 8 bytes. The original 16-component and previous transform layouts, the
  20-byte indirect command, backend caches, lighting texture units, main
  GPUScene pipeline and RayFlux are unchanged. Disabling releases tiled
  resources on the next appendPasses. Legacy shadows may still draw indirectly.
- Created TestGame assets/Scenes/TestShadow.j3o and PointShadow240.j3o locally.
  The latter animates 240 lights and saves 60 shadow casters to fit the legacy
  limit. Full tests enable all 240 after turning on tiled shadows.
- T4, RTX 5080, 960 × 540. J-VD-14-Bon to J-VD-14-Non, stationary camera,
  37.3 to 246.1 offscreen FPS and 26.158 to 3.523 ms shadow GPU time.
  Windows wi-VD-14-Bon to wi-VD-14-Non measured 37.2 to 244.0 FPS.
  The 28 matched samples differed at 115,629 of 14,515,200 pixels above
  two RGB8 levels. The new projection changes edge filtering and resolution.
  This gain is specific to the dense light workload.
- 208 main runs and 144 native window runs. The local viewer checked 371
  comparisons and 2,068 links. All 10,058 frame pairs matched the recorded
  poses. Gradle passed 61 tests. The final OpenGL and Vulkan toggle smoke
  tests both restored the initial image on four render paths.
  Across 48 off-to-off pairs, 31,545 of 696,729,600 sampled
  pixels exceeded tolerance. Investigate the repeatable TestSDFGI Vulkan
  Forward rotation #16 peak and the variable Jungle and ship results.
  Light workloads show substantial process variation. No universal image
  or timing parity claim. The dedicated TestRGIRetainedLighting GL vs Vulkan
  strict byte check failed on frames 9 and 24 by one byte each in both
  revisions and in ordinary mode. Same-backend versions matched exactly.
  Keep these failures separate from the successful unit and toggle checks.

## SDK radiosity handoff

Engine dev_feature_lightmap_baker feb371230 is compatible with SDK master 19b3cd130b8a.
The SDK owns the offline radiosity worker and its six private native packages.
See SDK DEV_HANDOFF.md for validation. The indirect intensity and tint controls
in lightmap优化.md remain proposals. This engine update is documentation only.

## 2026-12-29 Paired project shadow settings

Use engine `8c6af3619731` on `dev_feature_tb_shadow_map` with SDK
`a9bf5bde6880` on `master` (NBM 3083). These revisions include the
project setting, preview overrides and lower-left atlas display described
below. The engine root file `tilebasedShadowMap待优化.md` preserves the
discussion of six proposed optimizations. These are future work.

The separate resolution diagnostic used the exported engine jar based on
`861c39dbdc68`, not a new renderer implementation. Local report
`build/shadow-lod-check-1798527756810/index.html` covers PointShadow240,
RTX 5060 Ti, Vulkan offscreen 960×540, 1,000 warm-up frames, one JVM,
240 moving lights with radius 6.4, all casting shadows, MDI active.
The per-face caps were 128, 64, 64, 128, 128, 64. Three windows per cap
gave 42.4 and 116.4 median FPS respectively. GPU render intervals were
22.72 and 7.47 ms, including other passes. Each matched 8-frame pair
had 46,099 of 4,147,200 pixel positions with a maximum RGB8 delta above 2.
Same-cap repeats had none above 2. No isolated CPU submission, presentation
or continuous flicker validation. No project asset or SDK change in that test.

## 2026-12-29 External TestAndroidProject point-light fixture

TestAndroidProject now has Scenes/PointShadow240.j3o and mygame.PointShadowStress
outside the engine repository. It uses the exported 861c39dbdc68 core library.
No engine or SDK implementation changes. MotionEvent and LightControl move
240 lights on load. Keys 1 and 2 compare the same 60 shadow-casting lights,
key 3 enables shadows on all 240 using tiled rendering. Conventional shadows
have a 64-light cap. Merging static casters by material within each bay kept
the cross-light batch inside the 32 MiB guard in ShadowCasterBatch.drawTiled.

Local report build/shadow240-1798526824866/index.html, Vulkan 960×540
offscreen PID 1652, 1000 warm-up frames, forward and reverse preset order.
Conventional 60 / tiled 60 / tiled 240 median FPS 23.7 / 102.4 / 45.3.
Both tiled modes logged MDI. At equal load each comparison had 21 nonzero
RGB8 deltas and zero exceeding 2 in 4,147,200 pixel-frames. This is a new
fixture, without an older release baseline. No SDK, window presentation,
OpenGL or interactive input test. The local report controls and links passed.

## 2026-12-29 TestShadow single-JVM retest

Local report `build/single-vk-1798516118039/index.html` uses fresh captures.
PID 77504 ran one uninterrupted Vulkan offscreen TiledDeferredGPU viewport
on the engine working tree below, GPU Scene on, 960×540, 1000 warm-up
frames, 4557 frames total. No SDK, 3DViewer or project edits. The saved
TestShadow point light used intensity 20, radius 20. Three interleaved
180-interval windows per mode without readbacks or profiling gave median
FPS 973.5 traditional, 1036.6 project on/follow, 1035.5 project off/forced
tiled. Separate GPU span medians were 0.9974, 0.9376 and 0.9421 ms.
The atlas display rectangle matched exactly across the two tiled modes
in both capture orders (0/3,538,944 RGB8 pixel-frames). Whole images with
overlay differed outside it by >2 levels in 12,753 and 13,155 positions
out of 9,331,200 per order. Same-setting repeats also varied. No conclusion
on flicker. No old binary, second process, multi-light MDI, OpenGL or
presentation in this targeted run. Keep the older evidence below separate.
Verified the local HTML comparison controls and 461 linked files.

## 2026-12-29 Project local shadows and 3DViewer overrides

Pair the working trees based on engine `861c39dbdc68` and SDK `b046e6f2ea90`.
The prior entries below describe earlier UI and evidence. Project Properties →
Render → Shadows writes `tileBasedShadows` to `assets/Render/project.properties`.
Absent or invalid values retain traditional point and spot shadows. The main
game viewport reads this at startup. Directional cascades, RayFlux and the
backend implementations are unchanged. Visualize → TileBasedShadows groups
Follow project (default), Traditional shadows, Tiled shadows and the independent
TileBasedShadowMap checkbox. The render thread attaches the lower-left overlay
only for a tiled request. An unavailable atlas shows a reason. Switching to
traditional temporarily hides it. Following the project clears the viewport
override. Opening another scene resets the preview and overlay. No game
project or J3O was edited. The user owns SDK export, build and launch.

Isolated checks passed for 7 engine tests, SDK project settings, Swing menu
and TestTiledShadows on four paths each in OpenGL and Vulkan. W1 GL and W2
Vulkan AWT used isolated host adapters. In each run frame 47 (project on,
follow) and 95 (project off, force tiled) with atlas enabled differed at
0/360,000 pixels. Top 64 rows stayed unchanged at 800×450 and 368×220.
Both received 57/57 AWT acknowledgments. W2 logged direct buffer cleanup
warnings and a null graphics warning after the last acknowledgment. Full
NetBeans UI, cleanup and the Windows P0 presentation benchmark remain untested.

Local engine report `build/tb-project-1798513426181/index.html` contains
captures, comparisons, raw timings, class origins and phase controls. R1
Vulkan 640×360, 180 warm-up frames, still → move → rotate, 18 matched frames.
Columns give median still FPS for 861c39dbdc68 core jar off / working tree
off / working tree on. Last two columns count pixel-frames with max RGB8
delta > 2 out of 4,147,200 per adjacent pair.

| R1 scene | Jar off | New off | New on | Jar → off | Off → on |
|---|---:|---:|---:|---:|---:|
| TestSDFGI1 | 111.4 | 93.8 | 106.2 | 0 | 0 |
| TestSDFGI2 | 60.2 | 63.8 | 64.3 | 3815 | 3813 |
| TestScene5 | 144.2 | 116.3 | 133.9 | 0 | 0 |
| JungleFoliage | 74.4 | 61.1 | 54.6 | 11 | 30 |
| TestShadow | 189.8 | 205.1 | 248.6 | 0 | 0 |

Only TestShadow logged an active local atlas at first capture (point
intensity 30 and scene services disabled in memory). TestScene5 lacked external
lightmaps. R2 off/on counts were 50 for TestSDFGI2 and 37 for JungleFoliage.
Same-build variation and independent history controls differ as well. Keep
the outliers. Flicker and performance attribution remain unresolved.

## 2026-12-29 TileBasedShadows evidence review

Open docs/TileBasedShadows-review-20261229/index.html on the capture
machine. For offline use extract build/tbs-review-r1-r3/TileBasedShadows-R1-R3.zip
and open index.html. The portable copy contains lossless PNGs and tables.
The repository HTML refers to the original build directories. This review
recomputed existing comparisons and did not change rendering or rerun the
engine. The paired revisions remain 10f9dea31d54, dc5b7b0a9941 and
SDK 2719b8e5adc2.

R1 through R3 used Vulkan TiledDeferredGPU for all 207 JVMs. Checked 4,404
source PNGs against raw RGB and 4,696 frame pairs in 187 comparisons. The
separate TB-10F9 Forward V4-V6 appendix adds 252 source PNGs and 168 pairs.
V loaded the earlier new overlay without the later debug increment. The
Forward update-only samples overlap other work and do not establish
full-frame parity. No matched four-scene Forward retest is available.
Chrome file checks passed for both copies at 390, 768, 1080 and 1440 px,
including comparison controls, zoom, 193 groups and 41 timing selections.
All 13,681 local and 6,793 portable evidence links resolved.

Disabling restores traditional drawing and sampling, with CPU gates and
transition cleanup. Eight same-build restore checks were RGB exact. Mixed
light baseline versus off had 167 changed samples in each R1 trial and
75 in V6, all within two levels. Both on comparisons exceeded tolerance
at three positions. R1 static mixed-light FPS medians were 2,331 original,
2,489 off and 2,321 on. Preserve the R2 terrain and R3 box outliers below.
Neither queue submission in isolation nor P0 Windows presentation was
measured. No conclusion of identical performance or freedom from flicker.

## 2026-12-29 TileBasedShadows matched FPS repeats TB-2329-R3

No engine or SDK code changes. Same 10f9dea31d54 baseline, dc5b7b0a9941
off and on, and SDK 2719b8e5adc2 dependencies. See
docs/TileBasedShadows-fps-20261229.md and the machine-local
build/tbs-fps-2329-r3/report/index.html for the 47-process retest.

Three-process medians in original, off, on order. Short TestSDFGI motion
771, 985, 721 FPS and rotation 706, 826, 736 FPS. After 4,000 warm frames,
40 motion and rotation cycles gave 1,343, 1,290, 1,333 FPS moving and
1,180, 1,132, 1,167 rotating. TestSDFGI2 stationary short runs yielded
500, 521, 515 FPS. Its 6,000-frame independent stationary repeats yielded
649.09, 650.16, 649.28. Off was lower in all three long TestSDFGI runs.
Keep run variability visible. The tiled atlas was inactive in both scenes.
No Windows P0 presentation or isolated queue submission measurement.

The F0base original differed at 22,740 pixel locations above two RGB
levels on rotation frame 16 versus D0base, F0off and F0on. Both G0
version comparisons had zero above tolerance on that frame. Keep this
outlier for temporal diagnosis. No evidence of guaranteed parity.

## 2026-12-29 TileBasedShadows focused retest TB-318B-R2

No engine or SDK code changes. Same verified engine artifacts as TB-9CA6-R1,
10f9dea31d54 versus dc5b7b0a9941 off and on, SDK pairing 2719b8e5adc2.
See docs/TileBasedShadows-focus-20261229.md and the machine-local
build/tbs-focus-318b-r2/report/index.html. The local browser check covered
51 comparisons and 1,338 frame pairs. The three scenes have no local
shadow casters that would activate the tiled path.

Static D/E/F offscreen FPS medians for original, off and on were 748, 840,
742 in TestSDFGI and 471, 494, 451 in TestSDFGI2. Independent 4,000-warm,
6,000-measured static runs gave 1328, 1238, 1441 and 612, 602, 548.
High within-process drift and one long JVM per state leave parity unresolved.
No isolated queue submission or Windows P0 presentation measurements.

Continuous Jungle rotation frame 8 shows 4,088 pixels above two RGB levels
between D3base and F3base. All those locations also differed in the prior
R1 D3base versus D3off. Frame 4 in F3base versus F3on exactly repeats the
2,518 locations from R1 H3base versus H3on. Frame 28 in H3base versus H3off
fell from 2,477 to 3 on the matched J repeat. Isolated rotation totals were
16 for original repeats, 14 versus off and 19 versus on. Preserve the
continuous history for diagnosis. Check the frame 4 and 28 distant terrain
differences before drawing conclusions about temporal stability.

## 2026-12-29 TileBasedShadows matched retest TB-9CA6-R1

No rendering or SDK changes. Compare engine 10f9dea31d54 against dc5b7b0a9941
with the switch off and on. SDK pairing remains 2719b8e5adc2. Local report
build/tbs-retest-9ca6-r1/report/index.html uses fresh captures separate
from TB-10F9. See docs/TileBasedShadows-retest-20261229.md for the record.
Use D/E/F for the three main trials. IDs ending in base are independent
original JVMs. Benchmark rate now measures update entry to next entry,
including offscreen frame-tail work. Retain the earlier update-only rate
as a separate metric. No Windows P0 presentation or isolated submit timing.

Original repeats vary in the four directional-only scenes. Fresh-process
rotation in TestSDFGI shows 23,005 pixels over two levels between the two
originals at frame 20. In the local-light fixtures the original repeats
are exact. Mixed base versus off differs at 167 pixel samples by at most
two levels per 28 frames. Base versus on has three samples above two at
x314–316 y293 during rotation frame 44. Mixed still FPS medians were
2331 original, 2489 off and 2321 on. CPU/GPU times and whole-frame rates
can move independently. Across scenes the +/-5% rate goal is unproven.
Check the unresolved JungleFoliage horizon changes and temporal variability
before claiming parity. Keep the original and extra trials separate.

## 2026-12-29 TileBasedShadows and live atlas inspection

Pair engine `dc5b7b0a9941` with SDK `2719b8e5adc2`. Both Visualize
toggles default off and affect the current preview only. Enable
TileBasedShadows on a view with visible shadow-casting point or spot
lights, then TileBasedShadowMap for the depth overlay. Cyan outlines
point faces and orange outlines spot faces. The GUI processor samples
the current depth texture on the GPU. Disable the second option to
remove the pass without changing lighting. Directional-only scenes keep
CSM. No VulkanDrv change. Use a Node as the scene root, since existing
per-face caster collection skips a Geometry attached directly to a view.

Engine example jme3test.light.TestTiledShadows uses T and M. The 26
focused tests, isolated Vulkan and OpenGL four-path checks and targeted
compilation of both viewer files passed. Each of eight toggle checks
restored the initial RGB exactly. Separate OpenGL AWT panel checks
confirmed resize, removal and reattachment with 136 acknowledgments
per run. No SDK build, export, launch or install. The user owns those
steps. Verify the menu and full IDE presentation with the paired engine.

See the engine docs/TileBasedShadows-20261229.md for matched FPS and
image results and build/tbs-10f9/report/index.html for local evidence.
In T6, 960x540 Vulkan offscreen still FPS were 1926 original, 1707 off,
2623 on and 2985 with preview. U6 reverse order gave 3153, 3187, 2290
and 2182. Across T/U the preview scopes took 0.0250–0.0376 ms CPU and
0.0062–0.0097 ms GPU. All 168 pairs had unchanged RGB outside the
preview rectangle. The isolated runs do not establish FPS parity or
Windows P0 presentation. Mixed local shadows have three pixels above
two RGB levels in light rotation frame 44. Four directional-only scenes
show run-to-run timing and temporal variation, including a white-box
outlier in the unmodified engine. Keep the full comparison, repeats and
fresh-process controls. Recheck baked directional shadows with local
lights, fog and complex animated or masked content before broad rollout.

## 2026-12-27 FSR3 Stats FPS text

Engine `426801e84f39` pairs with SDK `847982bb7aaa`. Include the updated
jme3-frame-gen JAR in the user's next SDK export. A control on the existing
StatsAppState text reads the two existing success totals during GUI update.
While interpolation is active, it shows accepted presents per second over
a 0.5 s window, with an FG marker. Inactive, hidden, lost surface and
detach paths restore the ordinary text. No new frame counters. The display
sample keeps prior readings only. No changes to StatsAppState, the timer,
VulkanDrv, RayFlux, frame generation or presentation order. Frame pacing
remains research only. The borrowed RGIPresent frame and owner-thread queue
cannot simply be passed to a background presenter.

Local serial Windows diagnostics in `build/fg-fps-1227` overlaid the old
`ab3820920b57` and new classes on identical existing libraries. A preflight
found an obsolete effects JAR resource hiding Fsr2Output.j3md. Both versions
then used the frame-gen JAR first. No libraries were modified. The temporary
TestFsr3FrameGeneration harness checked tpf against timer step times speed
each update. All 15 sampler checks and N10 suspend, resize and restore passed.
N05 vs N09 were byte-identical at all five aligned 1280x720 source frames
with changing FPS text hidden. SDK panels matched across all 84 comparisons.
No SDK build or launch, and no GI scene changes or GI benchmark.

At 1280x720 with FG each timed stage had 200 warmup and 900 real frames,
900 generated and 1800 accepted presents. N01/N04 old render rates were
492.63/406.28, N08/N11 new 376.94/335.57. The interleaved N12 old, N13 new,
N14 old repeated at 481.73, 431.59 and 424.97. Results vary and do not
exclude a performance regression. GPU scene timestamps exclude interpolation
and WSI. Apply the Windows P0 CPU, full GPU and display baseline before
attributing the difference. Accepted presents do not measure scanout.
See the offline session report `frame-gen-fps-1227/index.html` for separate
measurements, switch states, original captures, comparisons and logs.

## 2026-12-27 TestSDFGI2 reversed launch order

See the [V01–V09 retest](docs/RayFlux-T2-Reverse-20261227.md).
Engine `74d13337d705` and SDK `83a877b6bef3` remain unchanged.
No SDK build or launch. In reverse order with the same inputs, disabled
medians were 0.9–5.6% below legacy. Disabled ran slower in 11 of 12 phase
pairs and had higher other CPU usage in 10. All 36 phase groups sped up
between the first and last three rounds. Static GPU medians differed by
+0.47 us for GI update and +1.49 us for lighting. The original vs disabled
phase minimum within two RGB levels was 99.999385%. No new rotation events
were flagged. The cause of the timing gap remains open. For further tests
stabilize replay speed before timing and separate CPU submission, full GPU
and presentation on an exclusive machine using the Windows P0 baseline.

## 2026-12-27 TestSDFGI2 timing and legacy ship repeats

See the [independent retest](docs/RayFlux-T2-Ship-Retest-20261227.md).
The implementation remains engine `74d13337d705` and SDK `83a877b6bef3`.
No SDK build or launch. T01–T09 interleave three launches per state.
Restart spreads reached 17.4%. Disabled medians were 7.1–13.6% below
legacy. Keep the Windows P0 submission, full GPU and presentation check
open. The timing data do not establish the cause.

Legacy ship S01 and S03 matched in 362 of 363 PNGs. One pixel in the last
rest image differed by one level. Both comparisons with enabled S02
exceeded two levels in the same 96,956 pixels at movement frame 158.
Check another enabled run and the disabled control before isolating causes.
The original 0.5 s scroll fade remains present. All 25 scoped tests passed.

## 2026-12-27 RayFlux three-state comparison and disabled path

See the [fresh three-state check](docs/RayFlux-Quick-20261227.md).
The user shortened the retest. The unfinished 240-launch matrix was stopped
after 103 launches and excluded. Q01–Q12 are a new set with one launch per
scene and state, three timed action replays and a separate capture pass.
Engine implementation `74d13337d705` and SDK `83a877b6bef3` are unchanged.
No SDK build or launch. Keep the local quick report with its sibling assets.

Legacy and disabled PNG hashes matched for TestSDFGI1 and the ship. The
ship file stores an option the legacy classes do not consume. With smoothing
enabled, inspect ship movement 158 and Jungle movement 110. No new 18×18
reversal events were found, but isolated pixel events remain. FPS spreads
reached 10% of the median in 37 of 48 repeated groups. Recheck with same-build
process repeats and the Windows P0 submission, GPU and presentation baseline
before claiming parity. The 25 scoped tests include frozen switch handling.
The receiver keeps a zero-radius guard when disabled.

## 2026-12-27 Four-scene FPS follow-up with load sampling

See the [FPS and paired image checks](docs/RayFlux-FPS-Recheck-20261227.md)
and local build/RayFlux-FPS-1227/index.html. Engine `74d13337d705` and
SDK `83a877b6bef3` implementations remain unchanged. No SDK build or launch.
P01 through P40 are a separate capture set with mirrored launch order and
720 timed windows. Independent checks covered timings, 360 original images,
612 comparisons and browser controls. Fourteen of 60 matched repeat groups
differed by at least 10%. Keep P39, the slow ship run, in the results.
The Windows P0 presentation baseline and exclusive-machine timing remain open.

After rotating the light, TestSDFGI1 movement frame 20 differed on 241,444
and 273,835 pixels between enabled builds in the two comparisons. Jungle
legacy runs also disagreed with one another during rotation. Trace the first
divergence at matched absolute frame numbers before assigning a cause.
These sparse checks cannot certify flicker parity. The isolated visual
sequences below are separate from this latest performance capture.

## 2026-12-27 Matched serial reruns and reporting requirements

See the [four-scene serial rerun](docs/RayFlux-Serial-Recheck-20261227.md)
for version and run IDs, actual FPS ranges, controls and remaining issues.
Engine `74d13337d705` and SDK `83a877b6bef3` implementations are unchanged.
The local report is build/RayFlux-1227/index.html. Its 104 fresh launches
comprise 40 continuous runs with separate timing and profiling, 56 isolated
phase runs and eight region checks. The serial runs did not have exclusive
use of the machine. No SDK build, SDK launch or Windows presentation test.

The legacy and current disabled builds agreed within two RGB levels on
at least 99.992886% of isolated movement pixels and 99.996010% of isolated
rotating-light pixels across both comparisons. Continuous Jungle lighting
still varied widely within the same build. Do not certify flicker or FPS
parity. To isolate the first divergence, inspect the lighting update and
exposure history before the first recorded rotation frame under identical
conditions. For performance, repeat on an idle system and include the
Windows P0 submission, GPU and presentation measurements.

## 2026-12-27 Independent replay controls and visual comparisons

Same implementation pair, engine `74d13337d705` and SDK `83a877b6bef3`.
No renderer or SDK changes in this follow-up. See the
[capture-order controls](docs/RayFlux-World-Stability.md#复核采集顺序).
In the combined run the camera sequence followed 4320 timing frames and
180 rotating-light frames. Treat those results as a continuity test. For
isolated checks, warm a fresh JVM for each scene and phase, measure the
legacy repeat spread, and keep the same camera or sun path. Timing is
separate from readbacks. Comparing legacy to disabled on Jungle, the
fraction within two RGB levels changed from 80.385845% to 99.999617%
for movement and from 55.823335% to 99.999675% for rotating light. Both
history and absolute frame number changed. No individual effect was
identified as the cause. Enabled-mode images and timings in the main
table still describe the combined runs.

The local report in `build/gi-replay-1226/worldstable/index.html` uses
draggable, registered image pairs with per-case and per-frame statistics.
The original and isolated sequences have separate controls. The report
uses local PNGs and CSVs stored alongside it in ignored build output.

## 2026-12-27 RayFlux near-field stability

Engine `74d13337d705`, SDK checkout `83a877b6bef3` (existing cluster reused,
no SDK build). See [four-scene replay and controls](docs/RayFlux-World-Stability.md).
Only jme3-plugins changed. With smooth distance transition active, the last
field handoff tracks fixed world probes nearby and returns to the tracking
center farther away. The existing receiver fade remains. Switching while
frozen now updates the shader selection and radius together and discards
mixed history on thaw. With the switch off, the update variant omits the
rolling trace and the receiver sees zero radius.

In TestSDFGI the two legacy JVMs agreed within two RGB levels on
99.58620% of moving samples after the timing and sun sequence. After
3400 warm-up frames with a fixed sun, the two legacy launches and
the disabled build matched byte for byte across 90 distinct moving
frames. This control does not identify which history caused the drift.

The ship upper-left return MAE fell from 5.644 to 0.383 on a 255 scale
with smoothing on, but the settled region darkened from 22.08 to 15.88.
No added 18×18 luminance reversals were detected between the two enabled
versions in the four rotating-light sequences. Isolated pixel events
remain. The first Jungle legacy replay differed strongly from both the
second legacy replay and the disabled version. Keep both runs. TestSDFGI2
movement measured 838.7 to 640.4 FPS in the short run and 888.3 to 883.7
in the extended reverse-order run. Performance parity and Windows
presentation are unverified. Check the local darkening in the original
SDK shot and isolate replay history before attributing run variance.
156 suite tests and seven supplemental tests passed.

## 2026-12-27 RayFlux rotation-only and post-processing checks

Same implementation pair, engine `3e9cc299227e` and SDK `7443498c0e89`.
See [rotation and filter controls](docs/RayFlux-Distance-Retest.md#rotation-only-and-post-processing-controls).
The 96-batch TestSDFGI2 rotation-only rerun did not reproduce the
previous on/off slowdown. Median FPS was 765.1 old, 735.7 off, 753.3 on.
Both trial-off medians were below their separate old JVMs. Equivalence
and Windows presentation costs remain unverified.

With TAA, diffuse SSGI and SSR disabled, TestSDFGI matched exactly at
the still and 36 sampled sun angles. TestSDFGI2 still varied between
old JVMs. Fixed exposure at matched brightness retained the variation.
Disabling RayFlux alone on top of the three disabled effects eliminated
that still difference across all four launches. Investigate linear HDR
and GI inputs before identifying a particular stage as the source.
Only diagnostic fixtures and documentation changed. No SDK build,
engine changes, scene writes or push.

## 2026-12-27 RayFlux regression rerun and reporting requirements

Pair engine `3e9cc299227e` with SDK `7443498c0e89`. See
[the fresh comparison](docs/RayFlux-Distance-Retest.md) and
[the scene replay example](jme3-examples/src/main/java/jme3test/sdf/TestSdfGiSceneReplay.java).
The optional project or scene key `sdfgi.smoothDistanceTransition` defaults
to false. It requires independent GPU distance fields, an open boundary
and no active CPU far field. The original movement fade runs in both modes.
Switching the effective mode resets probe history. No VulkanDrv change.

The user requested that every development report include visual consistency
and FPS. See AGENTS.md. Retired the older report. For the new run use the
original pre-change base and incremental trial, with class and resource
origin checks. The separate full compilations are excluded from the runs.
The comparison covers fresh renders of TestSDFGI, TestSDFGI2, TestScene5
and JungleFoliage and the tree crossing. All RGB pixels were compared
in both 360-frame sequences. Timings exclude readbacks and profiling.
No added block reversals were measured during sun rotation. The on
path added 127 pixel events in Jungle and one in TestSDFGI versus old.
The TestSDFGI extended warmup showed off/on differences within 2%.
TestSDFGI2 follow-up used 5,400 warmup frames and reversed JVM order.
Off vs old when still was −2.95% in A and +1.06% in B. Enabling the
option reduced movement and sun rotation throughput in both groups.
The offscreen harness did not bind the volumetric fog saved in TestSDFGI2.
Check viewport bindings for editor parity. See the report for coverage.
Windows presentation and full IDE acceptance remain open. No engine or
SDK implementation changes, scene saves, SDK build or push in the rerun.

## 2026-12-26 FSR3 frame generation through CustomPresent

Engine implementation `299cd691bee1`, unchanged SDK implementation `e460a59e91cc`.
Only the engine's frame-gen module, native maintenance sources and examples
changed. No changes to VulkanDrv, VulkanLegacyAdapter, VulkanNativeCompute,
the Vulkan module, engine core, GPUScene, RayFlux or SDK. The SDK was neither
built nor started. The runtime binding requires a native display. Editor
offscreen previews continue to use the upscaler alone.

- [Example and verification](jme3-examples/src/vulkan/java/jme3test/post/TestFsr3FrameGeneration.java)
  and [runtime usage](jme3-frame-gen/README.md). Attach an enabled FSR3
  upscaler, then call `Fsr3FrameGeneration.enable(getContext(), upscale, viewPort)`
  between frames for a main scene followed by the GUI viewport. Omit the last
  argument for scenes without UI. The three-argument overload captures the
  post-processed scene before the GUI. AMD receives the finished color and
  HUDLessColor. No second GUI draw. The pass prepares real depth and motion
  in the graph. The existing present hook dispatches interpolation, then
  submits the generated and real frames in order. Close to return the window
  to native presentation. Default off. The only new check in reconstruction
  without a provider is the nullable frame preparation hook.
- [Native rebuild](jme3-frame-gen-native/README.md). Upstream AMD checkout
  `../FidelityFX-SDK` at tag v1.1.4, commit `c6efa6bf7f2027b3ec94f28578bb5965eabb9e55`,
  clean shallow clone. The signed Win64 DLL matches the upstream SHA-256.
  Portable Linux and macOS libraries for x86_64 and ARM64 were cross-compiled
  with Zig 0.15.2 and AMD's shader tools. ABI assertions, platform headers,
  dependencies, six exported entry points and 44 distinct SPIR-V modules
  checked. These four libraries have **no target-host runtime validation**.
  Run the standalone smoke.py and test a Vulkan 1.3+ window on each host.
  Check MoltenVK enumeration and format support first on macOS. The portable
  builds use JME's Vulkan loader and manual interpolation only.
- Engine Gradle offline tests 17/17, all five native bundle checksums plus
  FSR4 archive verification and `:jme3-examples:fsr3FrameGenerationSmoke` passed.
  Windows x64 RTX 5080. Serial SDL window runs with Khronos synchronization
  validation, Vulkan 1.3 main velocity with HUD and Vulkan 1.4 separate
  velocity with async compute requested and no HUD. Each measured 144 real,
  144 generated, 288 accepted presents across 1280x720, 960x540 and back.
  No validation errors. Pause/resume of automatic presentation and native
  restoration passed. Matched real-frame CRC32 8a368a0a before/during/after
  interpolation. An isolated GPU readback run verified six interpolated frames
  per HUD case. All 72 opaque reticle pixels and 5,756 half-alpha test pixels
  matched the corresponding composited real frame. Semi-transparent menus and
  animated UI still need game-level verification.
- P0 Windows presentation baseline, **simple moving geometry**, 853x480 to
  1280x720, no VSync, uncapped. A diagnostic alternated upscaling alone and
  interpolation in a single process. Medians of late stages 7-17, 340 warmup
  and 480 measured frames per stage, reticle visible. CPU scene submission
  time includes possible driver waits. GPU scene timestamps exclude CustomPresent.
  The host gap includes interpolation submission, presentation, event work
  and waits. Do not add the columns or infer monitor refresh from accepted presents.

| Mode | Real FPS | Presents/s | CPU scene ms | GPU scene ms | Host gap ms |
| --- | ---: | ---: | ---: | ---: | ---: |
| FSR3 | 1759 | 1759 | 0.316 | 0.231 | 0.200 |
| FSR3 + FG | 727 | 1455 | 0.433 | 0.274 | 0.841 |

  With the reticle omitted, the same FG workload measured 0.260 ms GPU scene
  without capture and 0.272 ms with capture (stages 10/12 and 14/16).
  This excludes the extra color conversion at present. At 60 Hz blocking
  VSync the test produced about 30 real and 30 generated frames/s. This is
  single-queue sequential presentation without a dedicated pacing thread.
  Do not infer heavy-game speedup or latency. One earlier uncapped trial
  produced 639 generated for 640 real frames. Cause unconfirmed. Two repeats
  of identical parameters passed 640/640/1280 each. Keep the strict assertion.
  Local logs in the original machine's session directory
  `fsr/fg-prod/{pack13,pack14,packVsync,gradsmoke,final-1,final-2}.log`,
  interleaved timings in `steady.csv`.

## 2026-12-26 FSR3 Frame Generation feasibility on the existing Vulkan device

Isolated diagnostic only, engine `03b99617cd4b` and SDK `e460a59e91cc`.
No engine source, SDK, or packaged provider changes. Windows x64, RTX 5080,
1280x720 hidden SDL surface, Khronos validation 1.4.304.

- [FidelityFX SDK 1.1.4](https://github.com/GPUOpen-LibrariesAndSDKs/FidelityFX-SDK/releases/tag/v1.1.4)
  signed `amd_fidelityfx_vk.dll` reported Frame Interpolation 1.1.3.
  SHA-256 `a1624cc4238fef046f30c4d80ce3f47be63fc5f5373f49e3ee9edb9960f54c78`.
  Its device proc callback must resolve a missing `vkGetBufferMemoryRequirements2KHR`
  via the promoted Vulkan 1.1 core function. The bare DLL call crashed the
  first isolated process. Omit debug utils pointers when disabled.
- Used `FFX_FRAMEGENERATION_FLAG_NO_SWAPCHAIN_CONTEXT_NOTIFY`, manual Prepare
  and interpolation, and the existing `RGICustomPresent` callback. Released
  the host chain, borrowed the same game device and queue, blitted the JME
  RGBA16F source to RGBA8 and returned HANDLED after presenting. No AMD proxy
  swapchain, timeline semaphore or extra queue required for this path.
- Vulkan 1.3 and 1.4 single queue, 1.3 with a second queue available, and
  a 1.3 synchronization check each passed. Per run 12 rendered moving quads,
  11 intermediate frames, 23 successful presents and zero validation errors.
  Readback placed all 11 centers exactly 6 pixels into each 12-pixel step.
  Detaching restored native presentation. Depth and motion were synthetic.
- Vulkan 1.2 on this device lacked formatless storage image read/write features.
  The newer FSR SDK 2.4 FG 3.1.6 provider also required compute shader
  derivatives missing on the engine device even at 1.4. Its successful test
  used a separate device with extra features. Keep these results separate.
- Pending for production are real FrameGraph depth and motion, UI separation,
  HDR, resize, unsupported-device handling, frame pacing and Windows P0 timing.
  The probe used queue idle and readback. No FPS or draw replay claims.

## 2026-12-26 FSR Off and draw replay follow-up

Same engine `03b99617cd4b` and SDK `e460a59e91cc`. Diagnostics only.
Compared against `352e498a6eae` on RTX 5080 with the same core and dependencies.
Rebuilt the two candidate JARs in an empty directory to exclude stale FSR2
classes and service metadata left in the default Vulkan build directory.
Existing VulkanDrv and VulkanLegacyAdapter method instructions matched after
normalizing constant pool numbers and spacing. The FSR3 backend class matched.

- TestScene5, Vulkan 1.2, TiledDeferredGPU, TAA, 2560x1440, offscreen without
  swap. Serial ABBA, 900 warmup and 2100 measured frames each. A was old Off.
  B selected FSR4 with enabled=false. FPS 144.559 / 178.288 / 178.891 / 179.493.
  Pooled A/B throughput 160.14 / 178.59 FPS, CPU submit medians 5.409 / 5.273 ms,
  GPU medians 5.456 / 5.303 ms. Both runs of the old build differed markedly.
  The direction of the difference changed from the earlier comparison. No
  reliable attribution of FPS differences or Windows presentation timing.
- Each run recorded all 42,610 parallel batches on two workers, 63,666 geometry
  hits and 9,096 material input hits. Prepared hit counts varied. No material
  sequences were captured or replayed by either version in this scene. GPUScene
  proxies keep live indirect buffer bindings and eligible early geometry draws
  avoid a second sequence capture. Separate 2K instrumentation confirmed zero
  calls to withNativeCompute, resolveTexture and dispatch with either default
  Off or FSR4 selected and disabled.
- Independent Lighting/PBRLighting test with no Vulkan submit between draw,
  native work and replay. All 72 frames matched the previous Vulkan captures,
  with 144 sequence hits and 144 captures. Old/new Off recorded 506/506 parallel
  batches. Injecting 72 native AMD 3.1.6 diagnostic dispatches recorded 652/652.
  Serial replay also matched. This measures interop only. Real 4.x remains pending.
- Four render paths, Off to FSR3 to Off. All 384 RGBA8 frame checksums matched
  between builds. No upscaler preFrame, graph build or FSR3 reconstruction
  on 288 disabled frames. Ten new interop/FSR4 probes stayed at zero. Explicit
  capability checks before switching preserved all 384 checksums. Forcing
  unsupported activation through FPP preFrame and then disabling after the
  exception restored native size and TAA but reset its history. On unsupported
  devices prefer requireSupported(renderer) before changing an active chain.

## 2026-12-26 Vulkan FSR4 and native compute

Pair engine `03b99617cd4b` with SDK `e460a59e91cc`. See the [usage and verification commands](jme3-frame-gen/README.md#fsr4-on-vulkan).
The optional JAR carries the signed AMD SDK 2.4 Vulkan loader, upscaler, pinned
checksums and licenses for Windows x64. The archive verifier runs with the JAR task.
This change covers upscaling only. Frame generation and presentation are unchanged.

- The default remains FSR1 on an enabled pass. Setting FSR4 records the user's
  preference. First use requires a supported AMD device, Vulkan 1.2+ and a
  verified 4.x ML provider. Unsupported activation throws
  `UnsupportedOperationException`. Applications can explicitly probe
  `Fsr4VulkanBackend.requireSupported(renderer)` on the device thread first.
- Native dispatch ends the preceding worker segment and records on the primary
  command buffer, with image transitions and binding invalidation. Release follows
  GPU completion. Explicit capability queries use `resolveTexture(false)` without
  suspending the pass or recording commands. The two existing Vulkan classes
  each gained one method. No engine core, RayFlux or GPUScene change.
- Windows RTX 5080, JDK 27. All 267 frame-gen and Vulkan unit tests passed.
  Archive verification passed. The official provider query offered 3.1.6 and
  2.3.4. `TestUpscaling --verify --vulkan --expect-fsr4-unavailable` rejected
  FSR4 without a compute dispatch. FSR1, FSR2, FSR3 and SGSR2 Vulkan runs
  recorded zero calls to the three new entry points. OpenGL ran with no Vulkan
  dependency. The native sample checked 12,288 pixels over 12 frames.
- In isolated serial and two-worker stress tests, 94 Vulkan frames matched
  before, after and with native callbacks. A separate diagnostic inserted AMD
  3.1.6 between retained draws. All 72 Vulkan lighting frames matched the old
  build. Full draw sequence hits/captures remained 144/144, material 114/30.
  Parallel batches increased from 650 to 724 with the added native work.
  The strict GL/Vulkan comparator still reported one byte differing by one
  in each of frames 9 and 24, including on the old build.
- TestScene5, 2560x1440 TiledDeferredGPU, native TAA, no swap, 450 warmup and
  900 measured frames, one process at a time. Four runs each against
  `352e498a6eae` in ABBA then BAAB order. Old FPS 170.912, 179.599, 162.217,
  145.857. New FPS 150.986, 173.592, 170.774, 124.073. Mean throughput fell
  from 164.646 to 154.856 FPS. Medians of per-run CPU submit medians were
  5.318/5.306 ms and GPU render medians were 5.342/5.371 ms. The last new run
  had a 9.755 ms GPU p95. All recorded 19,510 batches on two workers with
  29,016 geometry hits and 1,453 captures. An instrumented 2K rerun
  confirmed zero calls to all three hooks. Prepared hits varied. These results
  do not establish performance neutrality or isolate the throughput difference.
  Follow P0 for Windows presentation measurements.
- Pending on supported AMD hardware with current drivers, run
  `TestUpscaling --verify --vulkan --fsr4`, confirm the 4.x provider and recheck
  retained draws, timing and image quality with actual ML dispatch. The isolated
  3.1.6 probe was never enabled in the production FSR4 path.

## 2026-12-26 Optional upscaling module and desktop checks

Use engine `06d0a3afc87d` with SDK `68a08dd46f31` for this module split.
See [usage](jme3-frame-gen/README.md).
UpscalingPass keeps its Java package and moves with FSR1 and FSR2 into
jme3-frame-gen. Classpath consumers of the pass (including saved filters)
must include that JAR and use matching renderer and effects builds. The
new FSR3 provider runs AMD's 3.1.4 upscaler on Vulkan. SGSR2 uses Qualcomm's
two-pass fragment variant on desktop OpenGL and Vulkan. There is no ML
FSR4 or frame generation provider. No changes to engine jme3-core, VulkanDrv
or RayFlux. The SDK was neither built nor launched.

Offline Gradle tests passed (4). Fresh engine JARs passed standalone FSR2
OpenGL/Vulkan and FSR3 Vulkan provider checks. TestUpscaling verified all
three pairs and both SGSR2 paths with 32 stage and 16 edge checks per pair.
Worst temporal RGB ranges were .0635 for FSR2, .0694 for FSR3 and .1753
for SGSR2, below .25. The GL runs excluded Vulkan and shaderc. A separate
same-size Vulkan Forward switch FSR2 to FSR3 to SGSR2 to FSR2 passed.
No Android or Adreno measurements.

### FSR2 before and after

The FPP path merges RCAS with source alpha restoration, avoiding one
display-sized RGBA16F texture (28.125 MiB at 1440p). The baseline used
the pre-split algorithm and assets. On RTX 5080 a lightweight 2560x1440
test alternated native and 2/3 scale with 75 warm-up and 120 timed frames
per phase. Vulkan median GPU time across three on phases fell from .554
to .447 ms. Native was .259 ms. GL results depended on ordering (.831 to
1.227 ms and 1.059 to .858 ms), so no reliable GL speedup was established.

TestScene5, TiledDeferredGPU, Vulkan offscreen, 2560x1440, GPUScene active.
For each run an isolated RgiSceneBenchmark enabled the mode on frame 40,
checked actual bypass and scale on frame 120, warmed up for 450 frames
and measured 900 frames. Moving runs used diagnosticCameraMotion=0.25.
All temporal upscalers used .667 scale with ordinary AA bypassed. The
native case used TAA. CPU submission and GPU render times are medians in
milliseconds. FPS is wall-clock throughput. Windows presentation was not
measured, per the P0 separation.

| Camera / mode | FPS | CPU submit ms | GPU ms |
| --- | ---: | ---: | ---: |
| Static, old FSR2 | 150.78 | 5.568 | 3.211 |
| Static, new FSR2 | 177.15 | 4.548 | 3.070 |
| Motion 1, old FSR2 | 123.89 | 6.646 | 3.410 |
| Motion 1, new FSR2 | 109.97 | 7.676 | 3.425 |
| Motion 2, old FSR2 | 151.86 | 5.278 | 3.227 |
| Motion 2, new FSR2 | 145.37 | 5.656 | 3.229 |
| Motion 3, old FSR2 | 180.97 | 4.448 | 3.220 |
| Motion 3, new FSR2 | 189.89 | 4.180 | 3.190 |
| Motion, native TAA | 175.06 | 5.305 | 5.399 |
| Motion, FSR3 | 155.13 | 5.386 | 3.300 |
| Motion, SGSR2 | 147.06 | 5.435 | 2.859 |

The first moving pair ran new first. The others ran old first. Absolute
moving GPU differences stayed below 1% and submission varied significantly.
There is no consistent moving FPS gain. Mean absolute RGB differences on
the same captured frame were .036/255 static and .009-.011/255 moving,
with individual channel differences up to 39/255. Follow up on GL timing
variability, camera motion and representative windowed presentation.

AMD SDK 2.4 native dispatch needs native textures, command recording and
synchronized image states. RGIVulkanPresentAccess exposes final output, not
the three reconstruction inputs. AMD swapchain integration would additionally
need queue and pacing validation. No native SDK code was added. The user
requested design discussion only for FSR4 and prohibited engine core edits.


## Paired engine and SDK revisions for Cinematics and foliage

Use engine `cff0d5dba2c0` on `dev_feature_rendering_mats` with SDK
`ba189376b0a7` on `master`. Both revisions include the previously local
changes documented below. The paired SDK now attaches FoliageInteractionState
for movie scenes with interactors, superseding the earlier preview audit.
See the SDK handoff for the FirstLightTrail contact tests and the pending
live 3D Viewer workflow. TestForest assets remain in the separate project.
No SDK build or new rendering benchmarks were run for this handoff.

## 2026-12-26 Jaime TAA order check and movie foliage audit

Follow-up to engine d9073f7fe and SDK c8fbed4471ca working tree. No runtime,
asset or SDK changes. The short Jaime numbers below are order sensitive.
With the separate Run case first after AA-off it gave 898 FPS, versus 1421
last. Main Idle gave 799 first and 1496 last. Do not rank passes by those runs.

Two serial opposite-order JVM replays, Vulkan Forward 1536x736, 60 Hz animation
steps. Six balanced rounds each, 240 settling and 960 timed frames per cell.
Omitting the first round in each JVM leaves 9600 measured frames per case.
Main Idle/Run gave 1865.5/1932.7 FPS and separate 1885.1/1961.8. Corresponding
GPU interval medians averaged 0.379/0.338 ms and 0.418/0.362 ms. Keep main as
default. Velocity validity mask hashes matched across passes in 12 sampled
poses per action. Mean coverage was 22.53% Idle and 19.16% Run. Offscreen
throughput does not isolate CPU submission or Windows presentation (P0).
Local logs in build/jaime-model-fit/order-{A,B}.log and order-stats.txt.

Read-only TestForest checks found all nine FastInstancedNode grass and clover
layers eligible for interaction (3028199 instances), no interactor on either
JungleFoliage.j3o or Jaime_Plush.j3o. SDK MovieRenderSession has a private
state manager and does not attach FoliageInteractionState. Future integration
should handle history on seek and export as well as sequential playback.

## 2026-12-26 Hardware skinning velocity history

Engine dev_feature_rendering_mats on 4a7378b5c566, with the existing SDK
c8fbed4471ca working tree. Engine changes only. No SDK build or launch, no
asset changes. Use matching core classes and shader resources when rebuilding.

TemporalScene now commits previous matrices per viewport and shared armature
after rendering. Participating hardware-skinned meshes use the original mesh
in the main and separate velocity passes. Morphs, software skinning, missing
material support and low uniform budgets keep CPU position history. GPUScene
and its own transform history are unchanged. See TestTemporalAA for usage.

Six temporal pose and GPUScene root tests passed. TestTemporalAA verification
passed on Vulkan (PBR, Lighting and Unshaded morph) and OpenGL (PBR), covering
both opaque velocity modes. OpenGL FurVelocitySmoke passed. Local diagnostics
under build/jaime-model-fit used existing SDK libraries as the old baseline
and compiled engine overrides and source resources as the candidate.

- Vulkan Forward Jaime_Plush.j3o at 1536x736, 140 warmup and 300 measured
  frames per case. Old to final FPS with TAA, Idle 30.93 to 804.05, Run
  32.04 to 1111.73, separate Run 28.98 to 1443.31. Idle without TAA
  1376.57 to 1433.78. Sampled main velocity validity masks matched exactly.
  The new separate Run sample gained 14846 valid pixels, matching main coverage.
- Vulkan TiledDeferredGPU, TAA, GPUScene, RayFlux, saved scene settings,
  2560x1440. Serial fixed-step replay after 540 warmup frames. No skinned
  meshes in the four regression scenes. Static / moving FPS, old to new,
  two rounds with 480 frames per static, outbound and return segment.
  TestSDFGI1 350.25 to 352.75 / 262.75 to 264.33, TestSDFGI2 256.20 to
  249.33 / 242.31 to 240.06, TestScene5 177.65 to 176.93 / 175.11 to
  177.22, JungleFoliage 218.12 to 199.59 / 230.91 to 207.28. Across 12
  matched screenshots the largest mean absolute RGB difference was
  0.006284 on a 0-255 scale, peak single-channel difference 20.
- Jungle reversed-order seven-round replay gave 225.61 to 250.02 static
  and 229.13 to 244.31 moving. Last five rounds gave 256.13 to 259.13
  and 252.72 to 250.61, with moving GPU segment medians averaging 3.804
  to 3.816 ms. Short-run FPS loss did not reproduce consistently. See
  build/jaime-model-fit/route/Compare.html for local images and timing.
- Roadmap P0 still applies. These are isolated offscreen throughputs.
  GPU timestamps cover the measured render interval only. CPU submission,
  Windows presentation and live editor performance were not isolated here.

## 2026-12-26 Fast layer selection and overlay

Pair the working trees on engine dev_feature_rendering_mats 4a7378b5c566
and SDK master c8fbed4471ca. Both include uncommitted work. The base commits
alone do not provide the APIs below. SDK builds remain user-owned.

- FastInstancedNode.forEachInstanceAlongRay tests pages and candidate bounds
  on demand, reusing the brush's lazy reverse ID table. SceneComposer checks
  shared mesh triangles for the active layer only. No per-slot scene objects.
- The only new GpuScenePipeline method for this task is renderFastOverlay
  (+34 lines including docs and whitespace, 16 implementation lines). It
  submits a separate material on current LOD packets. Existing pipeline
  methods matched the pre-selection class in normalized javap output.
  The CPU path reuses the prepared instance buffer. Do not schedule another
  visibility pass between the main view and the editor draw.
- Targeted javac --release 11 and five unit tests passed. Run
  jme3test.gpuDrivenRendering.TestFastInstancedNode --overlay with the examples
  classpath. All 13 visibility counts passed in serial Vulkan, Vulkan --cpu and
  OpenGL --gl runs. The SDK pixel test also covered OpenGL CPU fallback.
- Jungle 2560x1440 Vulkan offscreen, two orders, eight measured rounds per
  version, old to new unselected static 197.30 to 205.40 FPS and moving
  191.07 to 189.04 FPS. Same-process grass3 tint off to on moving 195.35
  to 196.01 FPS. Order-dependent variation, no Windows presentation data.
  See ../jmesdk/docs/FAST_INSTANCE_SELECTION_PERFORMANCE.md. Diagnostics
  under build/fast-pick are local only. No change to TestForest assets,
  RayFlux, vulkanDrv or foliage materials for this task.

## 2026-12-26 Foliage library, contact field and TestForest

Java 11 compatibility follow-up on the same working tree. Replaced pattern
matching in FoliageInteractionState and switch rules in TestFastInstancedNode.
Gradle 9.8.0 with -PjmeVersionName=3.10.0-local-SNAPSHOT passed foliage
compilation, all five foliage tests and :jme3-examples:compileJava.
Full engine export and SDK rebuild remain with the user.

Local changes on engine 4a7378b5c and SDK c8fbed447. Both matching
working trees are required. The SDK has not been built or launched. See
docs/FOLIAGE_INTERACTION_20261226.md for migration, usage, FPS and caveats.
TestForest now uses the common foliage definition in 21 J3Ms and the
JungleFoliage J3O. Rebuild with the matching library before saving it.
Backup of 40 prior files is in build/foliage-interaction/backup. The old
shader files were moved out of project assets. No engine core or driver edits.

The local JAR reloaded all nine fast layers and 3,028,199 instances. Five
material tests and isolated Vulkan/GL interaction readbacks passed. With
one contact sphere the repeated route produced conflicting static and
moving performance effects. Two segments overlapped javac. No claim of a
speedup or Windows presentation measurement. Verify the editor and test
steady-state GPU cost on a quiet machine.

## 2026-12-26 FastInstancedNode editing and RayFlux follow-up

Pair the local engine FastInstancedNode changes on dev_feature_rendering_mats
4a7378b5c566e003f093a2e081d3331e362e6b03 with the SDK vegetation editor changes
on master c8fbed4471ca57765c71204435628ed78555ef91. Both include uncommitted
work. The base hashes alone do not contain the feature.

- The brush can query world-space XZ cylinders using page bounds and a lazily
  allocated reverse index. Changing cell size explicitly repartitions one layer,
  preserving transforms, IDs and free slots. Cost scales with the allocated slots
  and temporarily includes old and new pages. The next render refreshes the data.
- Four FastInstancedNode unit tests passed. TestFastInstancedNode produced all
  13 expected visibility counts in each serial run with Vulkan GPUScene, CPU
  fallback and OpenGL GPUScene. Logs are local under build/brush-check. These
  are functional checks. No new FPS measurements.
- Fast layers still receive GI without contributing voxels. The first TODO in
  RENDERING_QUALITY_ROADMAP.md describes the requested opt-in geometry path.
  Keep dense Jungle grass disabled. No RayFlux or Vulkan driver change here.

## 2026-12-25 Contact shadow original/current cost comparison

No runtime changes. Engine implementation remains e6d14644b0401187b8292822f95a35bf24456dd9,
compatible SDK c8fbed4471ca57765c71204435628ed78555ef91. TAA and all other
renderer code/settings were left unchanged. No SDK build or launch.

Re-tested original contact shaders (23041db5b parent), filtered version
23041db5b and current e6d14644b in one fixed grounded Jungle snapshot.
RTX 5080, 1600x720 Vulkan offscreen, GPU Scene/TAA/wind/RayFlux GPU near
field enabled. Eight serial processes in forward/reverse order, 480 warm-up
and 1200 timed frames each. All GI bindings verified, and monitored runtime
classes/resources did not change during the run. No framebuffer readbacks.

Mean GPU ms off/original/filtered/current:
1.884 / 2.060 / 2.361 / 2.371.
Current minus original: +0.311 ms. Filtering is the added GPU cost;
the later projection correction has similar cost to the first filtered version.
Original FPS range 189.82-215.10, current
208.70-211.52. Ranges overlap. Do not interpret the aggregate FPS
difference as a proven improvement. CPU/update wall time includes waits.
Windows presentation and interactive SDK FPS remain unmeasured per P0.

See docs/CONTACT_SHADOW_COST_20261225.md, raw data in build/contact-cost.
The prior visual report now links to Costs.html for this matched comparison.

## 2026-12-25 FastInstancedNode and Jungle ground cover

Local implementation on dev_feature_rendering_mats, tested with engine
build base e6f7579c581b92251b63323d46261c856d07e1a4 and the local FastInstancedNode,
GpuScenePipeline and GPU Scene shader changes. Concurrent contact shadow
work advanced the checkout to aac993b5f32f779c53253aeeb0156659019875f2.
Use SDK master c8fbed4471ca57765c71204435628ed78555ef91 plus local fast
instance actions and TestForest 6208568a222ad40b82d13eebeefda68846a86875
plus the corresponding local JungleFoliage.j3o and JungleDemo.java changes.
These revisions name the bases. The fast layer changes remain uncommitted.

One static indexed mesh and cloned instancing material per layer. Each
instance uses a local translation, quaternion and scale. Deletion frees
the ID and storage without shifting survivors. IDs are recycled. Default
16-unit XZ cells have 64-slot pages. GPU Scene tests page bounds then
individual instances and selects LOD. Without GPU Scene the first use
builds a matrix cache. Subsequent camera movement tests and copies whole
cells, with conservative bounds at distance/frustum edges. Instance edits
invalidate affected cells. Moving the layer rebuilds the cache. No
individual picking, physics, controls, object velocity history or RayFlux
voxelization. See jme3test.gpuDrivenRendering.TestFastInstancedNode for usage.

TestForest now has 1,442,862 grass instances at 32 m and 1,585,337 clover
instances at 12 m (layers 1-3) or 40 m (layer 4). The scene root retains
200 m. The nine GroundCover layers replace 9,024 old instances. No change
to Jungle.j3o. The companion demo rebinds materials on fast layers.
All 3,028,199 transforms and terrain reference heights were checked after
binary reload. Rebuild with a matching engine before opening in the SDK.
Restore both files from build/grass-layout/backup to roll back. Keep that
local backup outside build before clean. No SDK build or launch here.

FastInstancedNodeTest passed (3 tests), isolated SDK edit smoke passed and
the Vulkan example returned [1,2,1,2,1,2,1,2,1] on GPU Scene and fallback.
Two serial Vulkan 2560x1440 offscreen runs per version on RTX 5080 averaged
169.66 to 169.48 FPS moving and 184.71 to 176.55 FPS at the start. The
filled scene with global GPU Scene disabled ran at 54.31 FPS moving in one
separate run. This changes the whole rendering path. No desktop presentation
measurement. See build/grass-layout/FastInstances.md and FastInstances.html.

The supplied overlook image matches new1-1140.png. In the matching view
GPU Scene submitted 595 grass and 76 clover instances. The left ground
sample at pixel (460,1000) lies about 43 m away. Grass has an independent
BillboardLod fade from 25.6 to 32 m. Increasing only the node's cull
distance to 92 m in memory submitted 7,940 grass instances and left the
sampled ground visually unchanged. Keep both settings in sync if the user
chooses a longer range. No project range was changed. See GrassView.html
and range.log in build/grass-layout. The SDK dialog awaits user rebuild.

## 2026-12-25 Contact shadow projection precision, UE 4.27 reference

Engine implementation e6d14644b0401187b8292822f95a35bf24456dd9, compatible SDK
c8fbed4471ca57765c71204435628ed78555ef91. User explicitly requested that
TAA code and parameters remain unchanged. No SDK build or launch. No
VulkanDrv, GPU Scene, RayFlux, PBR or Forward shader edit in this follow-up.

Verified local UE 4.27.2 sources. Its regular deferred contact path uses
projected sampling, adaptive tolerance, frame-varying offsets and scene TAA.
No UE source was imported. JME's deferred perspective ray now starts from
its source depth pixel instead of reconstructing world position and then
projecting it again. Same contact settings and filtering, no added pass.

Six GL/Vulkan function checks passed. Frozen vegetation at the user's
Jungle viewpoint reduced regional contact variation 40.8%, normalized
variation 30.8%. With wind and bound RayFlux, reductions were 22.9% and
27.7%, with slightly stronger mean contact contribution. These compare
against 23041db5b, not the earlier binary-hit implementation. The 64-frame
report stops at the end to avoid a repeated last-to-first discontinuity.
Residual variation also exists in the contact-disabled control. Do not
claim all scene shimmer is fixed.

One serial 1600x720 GI-disabled Vulkan pair: old/new GPU 1.692/1.671 ms,
FPS 184.78/181.19, update/render wall 5.238/5.327 ms. No proven FPS gain.
Windows presentation and interactive SDK checks remain pending per P0.
Used the grounded Jungle snapshot; the live external scene was independently
changed to FastInstancedNode and was not overwritten or used as the baseline.
See docs/CONTACT_SHADOW_UE427_REFERENCE.md and build/contact-ue427.
Report: C:/Users/JohnKkk/.codex/visualizations/2026/12/20/01a292f4-a84f-7ba0-9bf6-7ecca1e301e5/ContactShadows-UE427/Compare.html.

## 2026-12-25 Screen-space contact shadow stability

Engine implementation 23041db5b9621386889abce34894dcb39541f1d3, compatible with SDK
c8fbed4471ca57765c71204435628ed78555ef91. No SDK source change or SDK build
for this task. Pre-existing fog/GI working-tree changes were preserved and
present on both sides of the comparison. No VulkanDrv, GPU Scene, RayFlux
or PBR BRDF change in this fix.

Deferred and Forward contact rays now filter four independent hit confidences
instead of returning a binary single-pixel hit. Bias/thickness transitions
and depth precision uncertainty soften subpixel contacts. Supports dedicated
R32F and shared SSGI half-float depth history, with unchanged APIs/defaults.
No new rendering pass or temporal history. The user must include this engine
revision in their normal SDK build to see the change in the editor.

Twelve Vulkan/OpenGL example combinations and five JUnit tests passed.
JungleFoliage fixed-time comparisons with GPU Scene and TAA were captured
with GI disabled and with RayFlux actually bound. Absolute contact variation
decreased 38.7% and 21.7%, respectively, but the contribution also became
lighter. The normalized GI variation did not improve. Do not claim complete
flicker elimination or equal-strength temporal stability. GPU cost increased
about 0.3 ms in the 1600 x 720 GI-disabled test. CPU timing varied, and the
last baseline overlapped Gradle compilation. No FPS speedup claim. Roadmap
P0 Windows presentation and interactive SDK checks remain outstanding.

See docs/CONTACT_SHADOW_STABILITY_20261225.md. Local logs, argument files,
captures and metrics: build/contact-stability. Interactive comparison:
C:/Users/JohnKkk/.codex/visualizations/2026/12/20/01a292f4-a84f-7ba0-9bf6-7ecca1e301e5/ContactShadows-20261225/Compare.html.

## 2026-12-25 Volumetric fog stability and grid controls

Engine dev_feature_rendering_mats e6f7579c581b92251b63323d46261c856d07e1a4
and SDK master c8fbed4471ca57765c71204435628ed78555ef91 plus local edits
in both repositories. Refresh the engine and editor together in the next
user build. No SDK export, build, installation or launch.

WorldSettings saves Grid pixel size (0 automatic, 1-64 explicit) and Depth
slices (8-128, default 48). Grid changes reallocate the existing volume
textures and invalidate history, including depth-only and partial workgroups.
For directional volume shadows, reuse the existing samples across adjacent
columns during integration. Reduce filtering at density edges. World-space
reprojection retains up to 90% history. A fixed unjittered camera can also
reuse 90% integrated scattering in place, without an extra pass or volume.
Light or medium edits reset it. Moving occluders can briefly retain old light.
More Z slices can reduce light leaking behind thin surfaces. No exposure
compensation is applied. No driver or RayFlux edit for this task.

Vulkan and OpenGL 4.3 TestVolumetricFog --verify passed on all four render
paths, including the 65-slice test. Use --vulkan to select Vulkan, Q in the
interactive example to toggle between automatic/48 and 8/64. Four JUnit
tests passed. Isolated OpenGL/AWT SDK FogColorSmoke checked the grid edit,
undo/redo, save/reload and defaults. Interactive SDK Vulkan remains untested.

RTX 5080, one offscreen JVM at a time. A TestSDFGI2 reproduction with a
0.275 radian sun tilt at 1268x650 reduced mean absolute frame-to-frame
8-bit green change at the curtain from 0.1943 to 0.0029, full-frame mean
4.981 to 5.029. At 2560x1440 TestSDFGI2 Forward static/moving FPS were
325.64 / 325.18 before and 325.43 / 326.92 after (two runs each, alternating order).
TestVolumetricFog at 2560x1440 default grid was 1466 to 1411 FPS, main
viewport GPU 0.639 to 0.668 ms, CPU submission 0.197 to 0.210 ms. No
window presentation measurements. Local report build/fog-inspect/Compare.html.

External TestForest only: restored ground contact in JungleFoliage.j3o
without changing the engine's vegetation behavior. Rechecked 36,866 active
placements against the full-resolution terrain, including all 24,522
billboard pairs. 933 primary meshes were fully above ground, now zero.
Does not cover wind deformation or distant terrain LOD. Backup in the
project's JunglePreview/JungleFoliage-before-grounding-20261225.j3o.bak.
Local report build/forest-coverage/ground/Compare.html. External project
and local build artifacts are not transferred by pulling engine changes.

## 2026-12-25 RayFlux light edits during camera fades

Engine dev_feature_rendering_mats e6f7579c581b92251b63323d46261c856d07e1a4
plus the local Update.comp fix, SDK master c8fbed4471ca57765c71204435628ed78555ef91.
No SDK build, export or interactive SDK verification. Refresh the plugin
resources in the user's next normal build. No API or driver changes.

A light revision could restart coverage from almost zero at a live probe
during the post-scroll fade. Retain coverage and the fade tail at the same
world cell independently of radiance reuse. Keep fresh ring slots isolated.
At the TestSDFGI2 recording viewpoint, a 768x396 Vulkan replay of six sun
oscillations after camera travel reduced the largest change in sampled mean
8-bit green from 56.07 to 4.32. Changes above 10 fell from 11 to zero.
This readback run is a visual test only. At 1600x900, 12 fixed-light pairs
per scene matched exactly for TestSDFGI and TestScene5. Worst frame mean
absolute RGB differences were 0.022071 for TestSDFGI2 and 0.000156 for
JungleFoliage (five linked cascades). A few individual pixels differed.

Uncapped Vulkan TiledDeferredGPU offscreen FPS after SDK exit, serial,
1600x900, static / moving before -> after. TestSDFGI 1188/1063 -> 1214/1069,
TestSDFGI2 857/859 -> 845/852 (median cycles 6-12 after short runs varied).
TestScene5 344/352 -> 338/338 and Jungle 253/257 -> 253/255 (cycles 2-4).
Ship motion was 4% lower with overlapping ranges. No speedup claim.

Local diagnostics in build/light-stability include Report.md, Compare.html
and the replay sources. P0 GPU-only, submission-only and Windows presentation
measurements remain open. The isolated runs don't measure editor throughput.

## 2026-12-25 Common materials integration

Engine dev_feature_rendering_mats at 96dc3283c6fd2937401b4876794fca439a5c796f
pairs with SDK master at 79f89b96577c726b928a605fce8653ef2457f13a (nbm.revision 3061).
The engine includes jme3-common-mats by default. After switching machines,
run build-local-engine-sdk.bat run in the SDK checkout to refresh the export.
Add jme3-common-mats once in each Ant project's Libraries. Use FurControl
on the geometry to render shells. See jme3-common-mats/DEV_HANDOFF.md in
the engine for examples, motion history limits and OpenGL test results.

The local export manifest and SDK library descriptor include jme3-common-mats.
The existing user build has the binary JAR in both cluster/libs and
cluster/modules/ext. Interactive SDK preview and Vulkan fur remain unverified.

## 2026-12-25 Compatible engine and SDK revisions

Engine `dev_optimize_rayflux` at `3c7e69959b4717c8af88395e10ddb2bde545dc5f`
pairs with SDK `master` at `135565748892640eab4514b262a59a36240117b1`
(nbm.revision 3059). Use this engine for the SDK's Distance Cull, RayFlux
Mode and GPUScene LOD controls. The multi-root TAA fix is in the engine.
The user owns the SDK build. Interactive verification remains pending.

## 2026-12-25 GPUScene temporal ownership in multi-root viewports

Engine worktree on baa516e67, compatible SDK worktree on 94dd6cccc.
GpuScenePipeline now checks active GPU owners throughout the wrapper
chain. Each layer registers its own temporal packets before the last
active layer captures fallback geometry once. SDK debug root and actual
render path remain intact. No SDK build, deployment or launch.

44 targeted core tests passed. [Ship comparison](docs/GPUScene-Temporal-Roots-20261225.md)
uses an empty second root with the scene's TAA and SSGI enabled. Two
serial 1550×740 Vulkan offscreen pairs went from 115.74/117.83 to
291.56/280.33 static FPS and 116.61/129.64 to 294.69/321.84 moving FPS.
The pre-fix single-root control already reached 289.71 static FPS.
At 2560×1440 dual-root FPS went from 115.65/117.66 to 218.21/222.46 (static/moving).
These are isolated engine runs. Windows presentation and live SDK FPS
remain unmeasured after the fix. User owns the SDK rebuild.

## 2026-12-25 TestScene5 live preview after buffer placement change

Engine worktree on baa516e67, SDK worktree on 94dd6cccc. The SDK's
modules/ext Vulkan jar matched both changed class files. A read-only
inspection of the running SDK found both loaded from that jar, about
53 MB vertex and 25 MB index storage staged, none mapped in these two
categories. The live view was 1550×740 at 97.99 FPS uncapped with TAA,
SSGI diffuse and SSR, full-resolution non-fast RayFlux and VT preview
off. It differed from the earlier 1440p offscreen test with SSGI off.

In an 18 s JFR sample of jME3 Vulkan Main, 1233/3868 samples included
TemporalScene.captureScene, with 886 inside capturePositions. Samples
also show registerGpuPackets releasing CPU poses. SDK PreviewDebugProcessor
attaches another scene root. Automatic GPU Scene wraps each root, but
ownership queries see the outer wrapper only. Its registered count was
zero even though the final temporal pose map contained draw packets.
These are thread samples, not GPU timings. No SDK settings changed.

## 2026-12-25 Isolate diagnostic native libraries

The user's SDK build failed copying bulletjme-x86_64.dll while the
Forward ship diagnostic was using the SDK build/cluster copy. The
source and target SHA-256 matched and the target opened exclusively
after the diagnostic exited. Stage Bullet from the SDK release tree
into an engine build scratch directory for isolated checks. Point
java.library.path and com.jme3.NativeLibraryExtractionFolder there.
The local ship and buffer diagnostics now stage private native copies.
Verified System.load on the private Bullet copy. No SDK rebuild run.

## 2026-12-25 TestScene5 Forward and TiledDeferredGPU SSGI diagnosis

Engine worktree on baa516e67, SDK worktree on 94dd6cccc. Isolated
Vulkan offscreen diagnostics only, no runtime or asset edits. Compare
[local captures and FPS](build/rayflux_shader/terrainMotion/lodscale/ShipScreen/Ship-SSGI.html)
before cleaning build. Fixed camera 1386×614, one process at a time,
600 frames per state, FPS over 300 frame intervals. Compare rendered
RGB after the scene's TAA, exposure and post filters. FPS drifted over
the run and does not isolate cost or Windows presentation.

With RayFlux enabled, the fraction of pixels differing by more than
10 in any channel went from 0.036% with SSGI off to 15.639% with
diffuse only, 1.056% with SSR only and 17.433% with both. Deferred
PbrModel passes RayFlux indirect through screenDiffuse occlusion,
while Forward PBR adds dynamicDiffuse and forwardBounce separately.
With RayFlux disabled, diffuse alone differed on 0.010% and SSR alone
on 2.572%. Forward traces previous depth in material draws. Deferred
also checks current GBuffer normals and depth. Investigate matching
the occlusion policy before changing probe generation. No fix applied.

## 2026-12-25 Vulkan on-demand local buffers

Engine worktree on baa516e67, compatible SDK worktree on 94dd6cccc.
VulkanLegacyAdapter suspends an active pass only when importing a new
or revised mesh buffer. VulkanMemoryTypes requires device-local GPU
buffers and prefers staged transfers. Uniform-only, staging and readback
buffers can still use host-only memory. No change to VulkanDrv.java,
draw records, RayFlux or SDK in this allocation change. No SDK build.

See [serial offscreen results](docs/Vulkan-Local-Buffers-20261225.md).
The hidden mesh remained unimported for 60 frames. TestScene5 1440p
moving FPS went from 124.46 to 292.13 and from 121.09 to 300.96 in
reverse order. TestSDFGI2 FPS was variable. Flight and both SDFGI
scenes matched pixel-for-pixel, Jungle had small local differences.
259 Vulkan tests passed and rayFluxModeCheck reported RAYFLUX_MODE_PASS.
Pending checks include hardware without coherent mapped local memory
for direct writes, streaming spikes and Windows presentation.

## 2026-12-25 TestScene5 upload order experiment

Engine worktree on baa516e67, SDK worktree on 94dd6cccc. No runtime
source changes. See [isolated flight scene results](docs/TestScene5-Upload-Diagnosis-20261225.md).
Uploading mesh buffers before the first render raised moving FPS from
118.97 to 227.47 at 1386×614 and from 107.89 to 179.22 at 2560×1440.
Seven RGB pairs matched at each resolution. Heap 2 approached 214 MiB
in both paths. Per-allocation heap placement was not captured. Measure
startup, memory and duplicate uploads before adopting this experiment.

## 2026-12-25 RayFlux geometry policies and fixed Jungle instances

Engine working tree on baa516e67 and SDK working tree on 94dd6cccc.
Spatial RayFluxMode is serialized and inherited. Ordinary meshes resolve to
Static by default, while skinned meshes, skeleton roots and particle emitters
default to Disabled. Use Dynamic for moving rigid occluders that need prompt
repairs. Static preserves overlapping voxel history, so stale occlusion can
remain until the affected region is rasterized again. See the
[mode report](docs/RayFlux-Object-Modes-20261225.md) for limits and measurements.

JDK 25 offline verification passed with 2 core tests, 149 SDF tests and
:jme3-examples:rayFluxModeCheck. SDK property code was compiled in isolation
only. No SDK build or launch. With the SDK closed, serial Vulkan comparisons
matched all 21 screenshot pairs across TestSDFGI, TestSDFGI2 and TestScene5.
Jungle differs under Static with moving plants. TestForest now uses fixed
JungleFoliage.j3o placements. No ground-cover transformations were observed
in either camera route. The 120 m route is outside the saved near planting
area. Full terrain coverage would need additional authored placements.
Do not compare this route as equivalent visual workloads.

## 2026-12-25 Clipmap example and Jungle raster timings

Engine worktree based on baa516e67, compatible SDK source 94dd6cccc.
TestSdfGiClipmap passes catalog=false for both explicit mesh lists.
Offline :jme3-examples:compileJava passed on JDK 25. Full export was not
repeated. No SDK build or changes to RayFlux or VulkanDrv for this check.

See [Jungle raster timings](docs/RayFlux-Raster-Cost-20261225.md).
On the 120 m route, 168 near-edit frames averaged 0.874 ms for distance
raster and 0.905 ms for visibility including its atlas (105.28 diagnostic
FPS). CPU page tests averaged 0.019 ms. Empty-region GPU replay suggests
about 0.224 ms combined block rejection cost, not a measured saving.
Investigate multi-level edit coverage and per-page resolve before adding
more CPU culling. Keep tests serial.

## 2026-12-24 RayFlux simultaneous scroll and edit

Engine worktree based on baa516e67, compatible SDK 94dd6cccc. No SDK build,
VulkanDrv, GPUScene or scene edits. See [four scenes and CPU/GPU breakdown](docs/RayFlux-Scroll-Edits-20261224.md).
Rasterize exposed slabs and retained edits together for distance and visibility.
Cull by conservative page bounds, expanding on inserts and moves. Keep full
distance propagation on simultaneous scroll and edit. No probe schedule change.
147 SDF tests passed, 9/9 mixed edit voxel images matched. The 120 m route
went from 44 to zero frames with at least one grid worth of raster work.
FPS 111.21 to 126.98, reverse run 120.68 to 117.01. Regular Jungle motion
declined in both runs. Do not claim a steady FPS improvement. Check CPU waits
and investigate sharing geometry work across distance and visibility without
assuming identical grid coordinates. Continue serial tests with FPS reporting.

## 2026-12-24 Jungle static FPS and moving ground cover follow-up

Diagnostics only on the incremental membership worktree based on baa516e67,
SDK source 94dd6cccc. No engine or SDK implementation changes. Keep rendering
tests serial with one process at a time. Report FPS for every performance
comparison alongside timings. Follow the Windows P0 distinction between
application throughput, GPU work and presentation.

See [Jungle follow-up](docs/RayFlux-Local-Edits-20261224.md).
The 142.52 FPS static sample did not repeat. The current 1,440-frame
offscreen run averaged 169.21 FPS with zero geometry uploads or raster
updates. The initial slowdown remains unattributed. Warm edits every 15
frames gave 45.94 FPS full and 135.87 FPS local. During a separate 120 m
profile, fixed ground cover averaged 175.01 FPS versus 130.57 FPS with
relocation. Of 168 near transform frames, 44 refreshed at least one whole
distance level and 98 had no scroll yet still repeated rasterization across
levels. Investigate the edit and scroll union and visibility raster reuse.

## 2026-12-24 RayFlux incremental opaque membership

Engine worktree based on baa516e67, compatible SDK source 94dd6cccc.
No SDK build, GPUScene, VulkanDrv or project edits in this step. Preserve
the existing DistanceCull, LOD and other uncommitted work. See
[local edits, four scenes and moving ground cover](docs/RayFlux-Local-Edits-20261224.md).
With incremental transforms, a fixed near-only mesh selection, GPU triangle
color and no cards/stream, ordinary additions and removals can reuse
page-local holes. Retain the full snapshot fallback for incompatible
layouts and budgets. Single-page owner ranking uses nine upper bits until
the next snapshot. Edited pages stay resident. Multi-page overlap order
is not guaranteed identical to a fresh spatial sort.

145 SDF tests passed. Serial Vulkan checks covered nine albedo images
against the full path, actual additions/removals in 26-page Jungle and
before/after static and moving tests in four scenes. Performance varied,
especially on repeat. Warm local edits sharply reduced RayFlux cost.
Cold first addition still stalled for about 1.8-1.9 s in two runs.
In a third isolated run 290 of 316 first-add render-thread samples hit
Shaderc preprocessing/compilation or Vulkan compute/graphics pipeline
creation. Investigate first-use preparation separately from moving ground cover.
The latter did not use the new membership edits. Combining local edits
with simultaneous ring scrolls can still trigger full-level updates.

## 2026-12-24 DistanceCull, instanced impostors and Jungle

Engine worktree based on baa516e67, SDK 94dd6cccc. No VulkanDrv or SDK
changes. The user builds the SDK with the matching core, plugins and foliage
modules before editing the new scene. TestForest now depends on the foliage
library and only JungleFoliage.j3o was rewritten. Preserve unrelated edits.

Spatial stores a world cutoff (-1 inherit, 0 disable). Adopted GPU Scene
instances use the group cutoff in Cull.comp, including indirect shadow
instances with the viewer position and light frustum. CPU instancing keeps
stable slots and tests the aggregate node bound. BillboardLod pairs real
meshes and camera-facing foliage quads via complementary coverage. Excluded
impostor movement no longer invalidates RayFlux mesh selection. Changes to
actual mesh membership can still rebuild the entire near snapshot.

See [serial diagnostics and limitations](docs/Jungle-DistanceCull-20261224.md).
Vulkan and GL 4.3 TestDistanceCull passed, as did 69 core and 9 index tests.
21 matched images across the three non-Jungle scenes were identical. Jungle
2K orbit improved but straight travel still showed long frames. Investigate
the remaining spikes separately from GI CPU and repeat contemporaneous
performance baselines. Do not infer window presentation from offscreen tests.

## 2026-12-24 RayFlux scrolling and probe scheduling

Engine worktree on baa516e67 with SDK 94dd6cccc. No SDK build or driver,
scene graph or shader changes for this fix. The user builds the SDK.
In Jungle, the old 32 m selection shift replaced the full mesh snapshot and
reset field origins every 1.6 s at 20 m/s. For bounded unstreamed fixed-LOD
triangle-color GPU scenes with incremental transforms, no cards, independent
grids and 5+ GPU levels, retain the input catalog and cull spatial pages
against exposed strips. Immutable pages can lend their GPU record buffers.
Edits and terrain captures pin their pages. The catalog trades memory and
startup cost for fewer rebuilds. Unsupported or oversized catalogs keep
the local selection. Automatic LOD, streamed sources, topology changes and
combined edits/scrolls can still need wider rebuilds.

The old regular and relight sequence omitted levels 5-8. Long grids now
share ordinary visits evenly, prioritize visible first/second samples and
revisit visible overlap while moving. The display ramp can shorten at speed.
The configured trace budget and explicit uniform cycle remain in effect.
Serial Vulkan offscreen tests on RTX 5080 after the SDK closed used
build/rayflux_shader/terrainMotion/lodscale (local diagnostics only).
With a 20 m/s approach, 0.125 m cells, 5 levels and 256 probes/update,
frames 401-701 at 1330x586 went from 161.26 to 197.13 FPS. P99 went from
72.13 to 8.00 ms, median 4.49 to 4.81 ms. RayFlux CPU at the three crossings
went from 124/78/57 ms to 0.43/0.28/0.34 ms. Cold first movement was 777
vs 11 ms with more work at initialization. Tree-side mean luma range over
2.39 s after stopping fell from 50.78 to 17.32 levels. Residual convergence
remains. This does not verify live SDK presentation or exact Godot parity.
TestSDFGI, TestSDFGI2 and TestScene5 matched pixel-for-pixel on 21 pairs.
Jungle 2560x1440, 0.2 m, 17 pairs had maximum frame RGB MAE 1.059/255.
Two serial runs with reversed order (before3/final and before5/final5)
gave pooled 2K static 178.75 -> 166.11 FPS and short motion 171.13 ->
169.00 FPS. Investigate static regression separately. Static GI GPU times
were similar. The long approach is a different test with deliberately
earlier GI and large differences at stop (frame 742 MAE 26.65/255).
61 JUnit 4 tests plus five direct Jupiter test invocations passed.
Next verify the user-built SDK on the recorded route, including turns and
other paging boundaries. Monitor VRAM and ordinary-frame CPU time.

## 2026-12-24 GPU Scene LOD Threshold Scale

Pair engine worktree on baa516e67 with SDK worktree on a483bbe7d.
LegacyApplication applies gpuScene.lodThresholdScaleEnabled and
gpuScene.lodThresholdScale from Render/project.properties to the main
viewport. Disabled or invalid defaults use 1. Each automatic GPU Scene
instance takes the nearest enabled WorldSettings multiplier, with zero
meaning inherit. Existing priority selection for the base pixel array is
unchanged. Shared multipliers use the uniform threshold array. Only mixed
dispatches append scale data to InstanceDraws. Changing overrides rebuilds
registration, so use for configuration changes, not continuous animation.
Shadow culling, CPU fallback, RayFlux and VulkanDrv are unchanged by this work.
TestForest's optional jungle.fastLod now overrides the runtime scene scale
with 1.25, replacing the earlier raw threshold edit. No J3O was rewritten.

Serial direct javac runs passed 36 GPU Scene JUnit tests and the offscreen
TestGpuSceneLodScales example on Vulkan 1.3 and OpenGL 4.3. Both returned
13, 2, 13, 24 and 12 triangles within one batch. Reproduce on LWJGL3 with
gradlew :jme3-examples:gpuLodScalesCheck. TestForest demo compiled.
SDK English and Chinese project page smoke tests passed in isolation.
No SDK launch or Jungle FPS comparison in this change.

## 2026-12-24 Terrain submission and RayFlux receiver trial

Engine worktree based on baa516e67 with SDK a483bbe7d. See
docs/Jungle-Pass-Optimization.md for the paired serial Vulkan offscreen
runs and exclusions. Terrain GBuffer packs immutable tracked scalar inputs.
Grouped GI issues the irradiance read before checking metadata, preserving
all eight corners and fade weights. No VulkanDrv or SDK changes.

The external TestForest JungleDemo has an opt-in -Djungle.fastLod=true
switch. It scales all saved GPUScene LOD thresholds by 1.25 at startup.
Keep it off for image regression. No scene assets were edited.

136 JUnit tests and five region checks passed. 42 indoor pairs were pixel
identical. Jungle moving FPS 170.50 to 170.18 at default quality, 178.75
with the optional LOD setting in one run. TestSDFGI1 and ship moving
averages dropped 5.43% and 2.68%. Individual runs varied substantially.
Recheck with controlled system load before claiming parity. No SDK, OpenGL
or Windows presentation validation.

## 2026-12-24 RayFlux paired revisions

Use engine cf3d40f99 (dev_optimize_rayflux) with SDK 0efda7a33
(master, nbm.revision 3055). The validation notes below refer to this
implementation pair. No additional render tests or SDK build at commit time.

## 2026-12-24 Jungle pass diagnostics

Engine 10c994ebe working tree with SDK 5742a2619. See
docs/Jungle-GBuffer-Lighting.md for two serial Vulkan offscreen runs.
Foliage contributed about 0.886 ms of GBuffer GPU time and terrain
renderGeometry took 0.708 ms CPU in the first run. In the second run,
skipping RayFlux reception alone reduced lighting from 1.605 to 0.372 ms
with probe updates still active. Check actual geometry counts and GPU
stalls before changing sampling quality. No product changes or presentation
measurements.

## 2026-12-24 RayFlux receiver and local edits

Working tree on engine 10c994ebe with SDK 5742a2619. See
docs/RayFlux-Receiver-Updates.md. GPU tiled fast full-resolution lighting
groups probe sampling by the next covering grid for 4+ cascades. Keep
the original sequential search for short stacks. No change to fades or
coverage. Local edits skip empty X/Z strips in raster and visibility.
Keep DirtyGap bindings and both material definitions together. Distance
propagation still uses the full envelope. No scene graph or driver changes.

132 unit tests and five region/configuration checks passed. Serial Vulkan
offscreen runs showed 42 identical indoor pairs and 34 Jungle pairs with
differences close to repeat noise. Jungle five-level 1440p moving FPS
166.34 to 172.47. TestSDFGI1 static was still down 5.8% in an adjacent
recheck, unresolved. No Windows presentation or SDK preview validation.
Node-level CPU filtering skipped 16 of 21216 page candidates in a trial
and was omitted. Profile GBuffer before trading probe quality for speed.

## 2026-12-24 Jungle Godot and RayFlux toggle measurements

No runtime or SDK edits. Engine worktree on 10c994ebe with SDK 5742a2619.
See docs/Jungle-Godot-GI.md. The original 4.3 beta2 Forward+ executable
and PCK were driven by an external script, with a separate serial Vulkan
JME replay at 0.2 m. Both used 2560x1440 output and a matched camera path.
Moving five levels versus GI off cost 0.964 ms of frame time in Godot
and 1.855 ms in JME. Godot had visibly sparser foreground and used a
window, JME ran offscreen. The Godot harness emitted all measurements
and cleanup markers before an unresolved 0xC0000005 exit. Local Godot
sources are 4.1 dev. Do not treat timings as equal-quality comparisons.
JME five versus two levels added 0.427 ms update GPU and 0.379 ms
lighting GPU. Investigate both. GI-off lighting samples were noisy.

## 2026-12-24 Jungle cascade and depth diagnostics

No runtime or SDK changes. Engine worktree on 10c994ebe, SDK on 5742a2619.
See docs/Jungle-Cascade-Prepass.md for three serial offscreen experiments
and their limits. At 2560x1440, 256 m nominal width, moving 5/5 averaged
161.1 FPS, 3/3 180.9 and 2/2 184.2 with progressively coarser probes.
Keeping the fine pitch at 2/2 gave 196.7 but only 32 m width. The 256 m
2/2 mesh query included 23 GPU batches versus 8 at 5/5. Investigate
selection bounds and count per-pixel cascade work before changing either.
Keep OpaqueAndMasked in comparisons. Parking VT alone changed the implicit
depth policy to Disabled. At fixed VT the combined depth and GBuffer GPU
time was 2.234 ms with both depth classes versus 4.640 ms disabled.

## 2026-12-24 RayFlux strict manual limit and Jungle diagnosis

Engine worktree on 10c994ebe, SDK worktree on 5742a2619. This supersedes
the manual budget below. With automatic steps off, upload the configured
limit unchanged across all levels. Verified MaxSteps 32 with five fields.
Open boundary treats ordinary exhaustion as sky for probe and diffuse
sky rays. Closed remains unknown. Short budgets can miss distant blockers.
No shader, VulkanDrv or saved scene changes in this adjustment.

See docs/RayFlux-Manual-Steps-Performance.md for serial Vulkan tests.
132 unit tests, four region checks and six standalone SDK smokes passed.
All 21 indoor frame pairs matched. Jungle changes locally with shorter rays.
At 2560x1440 offscreen, 0.125 m five-level moving averaged 166.20 FPS
at 32 steps and 163.48 at 80. Restoring 3 probe and 2 field levels at
0.5 m gave 180.87 in a separate replay. Of 1200 moving frames, 140 grass
relocations accounted for 53.41% of raster region volume. No full level
rebuild observed. Next measure dirty box sparsity and per-pixel cascade
work before changing either. No Windows presentation or live SDK test.

## 2026-12-24 RayFlux probe transitions and trace budgets

Use this engine worktree on 10c994ebe with SDK changes on 5742a2619.
Manual mode retains the configured base (default 32) and adds 16 per
GPU distance field level above two. The new sdfgi.automaticTraceSteps
switch defaults off. It bounds the loop by the ray segment in the outer
grid and minimum fine advance. The short automatic secondary bounce
retains its own cap. With sdfgi.openBoundary, normal budget exhaustion
is now a sky miss for probe and diffuse sky rays. This supersedes the
older conservative exhaustion notes when the switch is on. Distant
occluders can leak. Explicit blockers and missing fields are distinct.
The last two probe intervals fade to the environment. A revisit after
the scroll sweep keeps the remaining display time for the same slot,
world cell and lighting revision.

See docs/RayFlux-GI-Fade-Performance.md for serial Vulkan runs, static
and moving FPS, and RGB differences. 132 JUnit and four region checks
passed. Forward and TiledDeferredGPU stop tests at simulated 240 Hz
reduced the maximum adjacent channel delta from 62 to 2. Manual mode
matched all 21 indoor samples. Jungle 0.125 m moving FPS was 167.34
before, 160.71 manual and 160.93 automatic. Near probes now receive
light in both modes. These are single-run offscreen results without
Windows presentation. Large teleports, GL and live SDK remain untested.
Do not infer parity with Godot or a guaranteed FPS from these tests.

## 2026-12-24 RayFlux GPU-only block selection

Engine working tree on 10c994ebe with SDK 5742a2619. Supersedes the CPU
instance masks described below. No SDK or VulkanDrv edits. For partial
multi-page updates Voxelize.comp intersects eight striped blocks per
workgroup with the cascade and incoming slabs or dirty box. A local uint
keeps the survivors, preserving triangle IDs. No CPU placement prefilter,
extra dispatch or readback. The CPU still tracks changed transforms and
dirty bounds. Single pages and full rebuilds dispatch one group per block.
Keep BLOCKS_PER_GROUP in sync with the compact loop in Voxelize.comp.

[GPU block benchmark](docs/RayFlux-GPU-Blocks-Performance.md) compares
the CPU mask snapshot with the GPU version. Serial Windows RTX 5080 Vulkan
offscreen tests, 131 JUnit and four dirty-region tests passed. Five-level
Jungle grass-change frames used 1.708 to 0.934 ms CPU for RayFlux. GPU
update at sample 4200 grew from 0.562 to 0.679 ms. Moving FPS was 167.97
to 166.25, original Jungle 180.00 to 181.87. All 42 indoor image pairs
matched. Investigate lower ship FPS in both orders and TestSDFGI2 static
variance before claiming performance parity. Other vendors and OpenGL
remain unverified. Continue serial testing as documented below.

## 2026-12-24 Serial testing policy and Jungle retest

User request for all subsequent tests: run one test process at a time,
wait for exit before starting the next, and defer monitoring, analysis and
other workloads until the test finishes. Record start/exit times. The
earlier Jungle paired runs used sequential JVMs with concurrent telemetry.
The repeat had 493 and 658 ms static stalls of unknown origin. Keep these
samples separate from the subsequent isolated run without telemetry.

The [updated report](docs/RayFlux-Transition-Performance.md) includes the
isolated five-level 1440p Vulkan offscreen run. Old JVM exited 02:37:05.205,
new JVM started 02:37:08.217. Static 179.55 to 177.48 FPS, moving 165.60 to
167.20 FPS, moving P95 9.583 to 8.613 ms. No frames over 20 ms in either
measured window. This single pair does not establish a sustained FPS gain.

## 2026-12-24 RayFlux instance filtering and probe transitions

Working tree on engine 10c994ebe with SDK 5742a2619. Engine only, no SDK
build, new settings or VulkanDrv changes. For partial updates of multi-page
GPU triangle snapshots, test instance bounds against the incoming slabs or
local edit. Carry the selected segments in a 32-bit page mask, skip empty
pages and keep 64-triangle GPU bounds checks and original page-local IDs.
The separate fragment material draw path is unchanged. Clear and resolve
only the disjoint incoming slabs for diagonal scrolls. Refresh triangle
block bounds between the first and last changed block per page.

With probe history enabled, blend both receiver radiance and probe support
over 0.5 s when scrolling. Continue from the displayed value if retargeted.
Never reuse light from the opposite edge of the ring. Transport history and
the update budget remain separate. Keep the shared SdfGiCoverage.glsllib
resource with the plugin shaders.

[Benchmark and visual checks](docs/RayFlux-Transition-Performance.md) use
serial Windows Vulkan offscreen runs. 131 JUnit tests and four directly
invoked dirty-region cases passed. Across 1560 partial distance updates
in Jungle with five linked levels, the selected segments averaged 14.48%
of the original triangle candidates. This does not imply an equivalent
frame-time saving. CPU selection has a cost. A GBuffer and lighting shader
trial had no reliable gain and was removed. Five-level movement still
falls short of 180 FPS (164.91 to 165.22 and 152.46 to 162.07 FPS).
The reverse-order TestSDFGI2 run lost 17.64% static and 12.72% moving
despite pixel equality. Its single page bypasses instance filtering.
Repeat under controlled CPU load before concluding performance parity.

Forward and TiledDeferredGPU indirect-only camera cuts in TestSDFGI
reduced the peak post-cut mean frame-to-frame RGB change from 10.41 to
0.86 out of 255. The continuous-motion case kept blending after the stop.
The return stop had no changing light to test. The standalone TestBigScene1
replay was too dark to reproduce the original SDK video. Recheck that
specific view in the user's SDK build before declaring full parity.

## 2026-12-24 RayFlux scroll and visibility costs

Engine-only follow-up to the cascade changes below (working trees based on
engine 10c994ebe and SDK 5742a2619). No new settings, SDK build or VulkanDrv
changes. Retain individual old/new placement bounds through per-level
clipping. Limit per-page surface resolve to the dirty box or single incoming
slab, retaining full dispatch on diagonal scrolls. Use an R32UI image for
visibility face atomics on the multi-page, non-shared, non-fragment
attribute path. Probe budgets, page order and cell resolution are unchanged.

[Scroll benchmark and image comparisons](docs/RayFlux-Scroll-Performance.md)
cover serial Vulkan offscreen runs on Windows, not swapchain presentation.
129 JUnit tests and four directly invoked dirty-region cases passed. Jungle
at 2560x1440, five linked levels and 0.2 m cells improved from 89.64 moving
FPS to 148.19 and 155.97. Frames over 20 ms dropped from 141/1200 to 0 and
1. At two levels and 400 m total width, movement improved from 145.69 to
169.25 FPS. All 42 indoor RGB screenshot pairs matched across both run
orders. Indoor FPS varied across trials (ship moving -12.70% then +1.04%,
TestSDFGI2 +9.16% then -5.55%). Jungle had small differences, at most 38
pixels per capture over 10 RGB levels. Timings use GPU triangle color,
not fragment color. The intermediate clipping and slab changes had a slow
repeat, so retain all timing samples. The linked case remains short of
180 FPS. Investigate candidate batch rejection per region and steady-state
GBuffer and lighting costs. Do not infer Godot triangle counts from JME.

## 2026-12-24 RayFlux GPU distance field cascades

Pair engine working changes based on 10c994ebe with SDK changes based on
5742a2619. Both are needed for the new inspector and preview. Probe count
and GPU distance level count each accept 1–8. GPU defaults to two levels
with linking off. Link distance field cascades follows the probe count and
preserves the manual value. The independent 8 cells per probe switch and
128-cell grid match spans. Three or more GPU levels replace the CPU far
distance level. The CPU-only layout and VulkanDrv are unchanged.

See [four-scene measurements and settings](docs/RayFlux-Distance-Cascades.md).
Two serial Vulkan ABBA rounds following the Godot interference report
showed exact RGB matches in all indoor pairs and up to 9 pixels over 10
per Jungle pair. Jungle was within 0.2% in both camera states. TestSDFGI1
remains a performance follow-up. Including two more rounds, static and
moving frame times rose 0.059 and 0.071 ms. Do not infer Windows presentation
performance from offscreen throughput. Retain the P0 separation for follow-up.

129 JUnit 4 tests and three directly invoked dirty-region cases passed.
Vulkan Jungle switched through all eight GPU counts in one process with
36 debug readbacks. Five linked Jungle levels and eight linked TestSDFGI
levels scheduled 20480 and 32768 probes. Headless SDK project and scene
settings checks passed in both locales. No SDK build or packaging performed.
OpenGL, interactive SDK and long-running memory stability remain unverified.

Jungle follow-up at 0.2 m and five probe levels showed moving FPS of 131.84
with two GPU grids and 89.64 with five. The five-grid run had 141 of 1200
frames above 20 ms. Profile individual GPU scroll and voxel passes before
recommending the wider layout. The original two-grid scene stayed at 182.43
moving FPS with no such frames across two rounds.

## 2026-12-23 RayFlux four-scene comparison

Use the [serial four-scene report](docs/RayFlux-Four-Scenes.md) for
e21e3f5d3 versus 1725adabf with SDK source 5742a2619. The standalone
TestSDFGI and TestScene5 runs now use the same single-process ABBA
protocol as TestSDFGI2. Jungle includes both the original and matched
terrain material baselines. No SDK build, launch or engine code change.
Local data in build/rayflux_shader/terrainMotion includes fullSolo*,
fullSerial*, fullOld, fullNew, fullOldSame, fullOldRepeat and fullNewRepeat.
The separate RayFlux-4Scenes offline package contains Compare.html,
Performance.html, source PNGs and per-window data.

## 2026-12-23 RayFlux terrain coverage and same-cell refresh

Engine 1725adabf on e21e3f5d3, compatible SDK checkout 5742a2619.
See [coverage, motion and four-scene tests](docs/RayFlux-Terrain-Refresh.md).
The local comparison page is build/rayflux_shader/terrainMotion/Compare.html.

* An empty retained box must have zero endpoints. A negative X end
  denotes an offset local edit in Distance.comp. Using this sentinel for a
  rebuild skipped the first X slabs. The terrain-only reproduction now covers
  the previously missing four-metre band.
* Deploy plugin classes and resources together. Job flag bit 23 identifies
  a refresh of the same world cell. Discard invalid ray history while easing
  compatible displayed probes over 360 ms. No new settings or buffer stride.
* TestForest has local updates to assets/MatDefs/Jungle/Terrain/PBRTerrain.j3md
  and AdvancedPBRTerrain.frag for receiving GI and debug visualizations.
  Keep those files with the project when moving machines. The existing user
  edit to JungleFoliage.j3o was left untouched. No SDK build or launch.
* 170 tests passed. Vulkan offscreen visual checks covered TestSDFGI,
  TestSDFGI2, TestScene5 and JungleFoliage. For retests run only one Vulkan
  benchmark JVM at a time, waiting for exit before starting the next.
  TestSDFGI2 serial ABBA measured 1131.77 to 1133.61 moving FPS, with
  variable static results. Do not use the dual-process 38% difference as
  evidence of regression. Check the original camera
  route in the user's rebuilt SDK. Window presentation remains unmeasured.

## 2026-12-23 RayFlux scrolling probe transitions

Engine 9205ec93a on top of f6b138c9c, compatible SDK checkout 5742a2619.
No SDK rebuild or launch. See [motion and regression results](docs/RayFlux-Probe-Transition.md).
Local comparison page and diagnostic logs are in build/rayflux_shader/transition/.

* Keep the Java history allocation, Update.comp, ProbeDisplay.glsllib and
  FadeProbes material together. The slot stride is now 65 vec4s. Rebuild
  engine classes and refresh resources together, including in the user's
  next SDK build. No asset migration or new configuration is required.
* History-enabled scrolling eases displayed light, sky opening and offset
  over 240 ms. New slots can start from compatible parent SH. Ray positions,
  bounce transport and scheduling remain independent of display history.
  Zero hysteresis with zero convergence frames disables both accumulation
  and this transition. Frozen views pause it.
* 169 plugin SDF and core deferred tests passed. Vulkan offscreen Jungle
  return-stop peak fell from 2353 to 610 changed pixels in Forward and
  2331 to 624 on all three deferred paths. Residual localized changes
  remain. Matched preview captures were identical on TestSDFGI and
  TestSDFGI2. The ship's worst moving channel difference was 6/255.
  The paired runs showed no consistent FPS loss. Individual processes
  varied substantially. Check actual SDK motion and Windows presentation
  separately. No change to VulkanDrv.

## 2026-12-23 Fast deferred GI reconstruction

Engine 7a1567663 pairs with SDK 8cf978fd6, measured against 82c7164d5.
See [the four-scene report](docs/RayFlux-Fast-Reconstruction.md). Local images,
switch logs and RayFlux-Compare.html are under build/rayflux_shader/incremental/round2/receiver/.

* Enable sdfgi.fastReconstruction independently of sdfgi.halfResolution in
  project Render or the scene inspector. Default off selects the old lighting
  shader. Full resolution limits diffuse recovery to the local eight probes.
  Half resolution reuses the existing guides before a full probe fallback.
  No changes to VulkanDrv, voxel generation, tracing or probe scheduling.
* Jungle 2560x1440 offscreen Vulkan moving, same-process medians 159.76 FPS
  off, 177.72 fast full, 183.86 fast half. Four profiled windows per mode
  put full Lighting at 1.863 / 1.285 ms. Windows presentation is unmeasured.
  Prefer fast full for small bright surfaces. Inspect the spaceship stairs
  before opting into fast half. TestSDFGI2 already reported 112 overflow.
* 168 engine tests passed. TestRayFluxTerrain --verify --fast-gi passed on
  OpenGL and Vulkan with and without --half-gi. SDK configuration headless
  checks passed in English and Chinese. SDK build remains user-owned.

## 2026-12-23 Jungle incremental checks and tiled lighting

Baseline 338d5df4b, engine ddf2b4f89 then 7743170d1, SDK 54371b158
(handoff 2892d87ee). No VulkanDrv, RayFlux shader, probe scheduling, SDK
or project asset changes. See [results and test scope](docs/Jungle-Render-Inputs.md).
Local interactive report and logs in build/rayflux_shader/incremental/round2/Jungle-RayFlux.html.

* GPU triangle incremental snapshots now observe scene changes and recheck
  shared resource representatives. Keep normal scene setters and forceRefresh
  after direct local edits. Reuse ordered near-only candidates when the fixed
  sphere retains its membership. Outside these conditions use standard checks.
* Scalar uniforms preserve override ownership. Tiled lighting bypasses the
  per-pixel index lookup for a sole directional light and specializes PCF
  gather bounds. 288 core and 127 plugin tests passed. Shadow, temporal
  and terrain velocity examples passed. No SDK build.
* RTX 5080 Vulkan TiledDeferredGPU 2560x1440 offscreen with VT, TAA, shadows,
  GPUScene and RayFlux. No async queue or Windows presentation. 1200-frame
  warm runs static 163.16 -> 173.95 FPS and moving 150.81 -> 170.38 FPS.
  Moving p95 10.73 -> 7.55 ms. Separate moving profiler windows show
  SDFGI update CPU 2.563 -> 0.305 ms and GPU 0.287 -> 0.373 ms.
  Follow-up moving diagnostics in the same report measured GPU lighting
  at 1.900 ms with RayFlux and 0.387 ms without. Half-resolution GI saved
  only 0.054 ms including HalfEvaluate in a separate run. Keep masked
  depth prepass. Measure receiver fallback and probe reads next. The cause
  of the earlier GPU update timing change remains open.
* 21 static/moving image pairs exact across TestSDFGI, TestSDFGI2 and
  TestScene5. Median moving FPS changed -4.53%, -2.14%, +1.71%.
  Eight Jungle comparisons had a worst channel difference of 19/255.
  Two bottom-edge pixels exceeded 10 on frame 456 in both rounds.

## 2026-12-23 Jungle scene traversal, material bindings and tiled shadows

Engine 12205a107 compared with 3a5d870ff, compatible SDK 54371b158
(SDK handoff 2892d87ee). No changes to VulkanDrv, RayFlux, the SDK, project
assets or draw records. No SDK build. Local comparison with 29 image pairs
and logs in build/rayflux_shader/incremental/pipeline/Jungle-Pipeline.html.
Keep the adjacent folders with the HTML on this machine.

* RenderManager and TemporalScene use GeometryGroupNode.getRenderChildren()
  to skip ordinary grouped sources. Children and group edits invalidate the
  view. The authored child list remains available. Depth and GBuffer reuse
  technique revisions and uniform lookups, retaining per-draw overrides and
  resource ordering. Tiled raw-depth PCF gathers 2x2 neighborhoods on GLSL
  400+ inside the atlas tile. Edges use the previous clamped comparison.
* RTX 5080, Vulkan offscreen TiledDeferredGPU, 2560x1440 JungleFoliage.
  GPUScene, opaque and masked depth, VT, TAA, terrain velocity, cascaded
  shadows and GPU triangle RayFlux with incremental transforms active.
  AsyncComputeQueue false. Each version ran twice. Static then moving,
  120 frames of warm-up per phase and 230 measured per run excluding capture
  windows. Horizontal motion +/-3 m and yaw +/-0.35 rad over 120 frames.
  Pooled FPS static 92.33 -> 132.03, moving 89.30 -> 131.65. Individual
  moving runs 87.69, 90.97 -> 124.64, 139.51. Moving p95 15.60 -> 12.03 ms.
  No Windows presentation. The 5 ms target remains open.
* Separate moving profiler windows at frames 1320 and 1440. Render-thread
  scopes include waits and cannot be added to GPU timings. CPU ms for queue
  1.780 -> 0.113, CullAndCompact 0.827 -> 0.293, DepthPrePass 0.882 -> 0.396,
  GBuffer 1.857 -> 1.313 and SDFGI update 2.253 -> 2.393. GPU ms for GBuffer
  1.868 -> 1.795, lighting 2.857 -> 2.092 and SDFGI update 0.289 -> 0.290.
  JFR points to repeated uniform writes and the resident input validation in
  SdfGiVoxels.reuseInputs. Continue profiling shared material submissions
  and GPU lighting. Keep RayFlux and VulkanDrv outside the current scope.
* Jungle frames 356, 475, 596, 716 in both runs had worst RGB channel MAE
  0.000685/255, peak 44, at most 0.000298% of pixels over 10. Moving shots
  near the cycle end cannot establish temporal stability across the path.
  Separate 1386x614 regressions used six interleaved rounds of 300 frames
  per view and version, with two static and five moving captures per scene.
  Median FPS static / moving, then peak absolute channel difference:
  TestSDFGI 653.02 -> 664.22 / 764.82 -> 787.25, peak 10.
  TestSDFGI2 632.28 -> 636.23 / 764.99 -> 943.86, peak 1. Moving rates
  varied widely and both logs reported 112 overflow. Treat speedup as noisy.
  TestScene5 230.47 -> 231.97 / 227.56 -> 228.83, peak 5.
* Passed 245 core tests covering instancing, material, GPUScene, deferred,
  temporal and shadow packages. Examples compiled. TestManagedShadows,
  TestTemporalAA --verify and TestRayFluxTerrain --velocity --vulkan passed.

## 2026-12-23 Jungle frame budget and Vulkan queue check

Engine aa24fee14, SDK 54371b158. Diagnostics only. No runtime or project
settings changes. Local build/rayflux_shader/incremental/budget/Jungle-budget.html
and Jungle-stages.csv. RTX 5080, 2560x1440 Vulkan offscreen TiledDeferredGPU,
JungleFoliage, terrain velocity active, GPUScene, shadows, VT, TAA and RayFlux
GPU triangle incremental. No Windows presentation. Each run measured 240
frames per view after 120 warm-up frames, then separate profiler windows.

* Default / explicit on / explicit off acquired Caps.AsyncComputeQueue false /
  true / false. Static FPS 90.74 / 97.11 / 92.64, moving 93.72 / 93.38 / 96.97.
  One process per setting. RayFlux does not submit to the second queue yet.
  Differences do not establish any async speedup.
* Default moving DetailedProfiler samples averaged 9.81 ms render-thread
  scopes including waits and 6.97 ms GPU scopes. Exclude EndFrame duplication.
  Do not sum CPU and GPU. RayFlux update 2.19 / 0.29 ms excludes shading.
  Scene collection 1.68 ms CPU. GBuffer 1.81 / 1.80 ms. Deferred lighting
  0.15 / 2.82 ms. For a 5 ms budget, profile scene collection, GI preparation
  and lighting sub-stages before attributing savings to async compute.

## 2026-12-23 RayFlux local transforms and terrain velocity

RayFlux 058eeda26 and terrain/TAA aa24fee14 pair with SDK 54371b158.
See [measurements, limitations and commands](docs/Jungle-RayFlux-TAA.md).
Local interactive reports in build/rayflux_shader/incremental/RayFlux.html
and Terrain-TAA.html depend on adjacent images and logs. Keep on this machine.

* sdfgi.incrementalTransforms defaults on. Only the GPU triangle-color path
  patches resident rigid ranges and dirty regions. Incompatible edits rebuild.
  Disable for the previous behavior. No probe scheduler, async queue, VulkanDrv
  or full draw record changes. 125 plugin SDF tests and isolated SDK setting
  smokes passed. No SDK build. Compare e77151425 to 058eeda26 for RayFlux.
* aa24fee14 includes five terrain materials, velocity fallback and simultaneous
  color/depth TAA history writes. TestForest has two separate local resources
  in assets/MatDefs/Jungle/Terrain (PBRTerrain.j3md and AdvancedPBRTerrain.frag).
  Sync both with the corresponding engine libraries when changing machines.
  Local backups in build/rayflux_shader/incremental/terrain-before and
  terrain-after. No project J3O edits. The SDK is built by the user.
* Vulkan and OpenGL velocity smoke checks passed for 160 samples each, including
  edited height recovery. TAA verification, stability and the Vulkan terrain
  shader sweep passed. Offline terrain, effects, TemporalPoseTest and examples
  compile tasks passed. Jungle short replay 7.79 to 70.62 moving FPS with
  terrain restored. Combined TAA history saves measurable GPU time but no
  consistent whole-frame gain in isolation. Windows presentation still untested.
  Check residual Jungle differences with spatially matched voxel readbacks.

## 2026-12-23 Optional Vulkan compute queue

Engine implementation 5d2385fb1 pairs with SDK 398cf6339. The game reads
vulkan.asyncCompute in Render/project.properties on the startup classpath
when using AppSettings. Default off. An explicit setVulkanAsyncComputeEnabled
overrides the asset. Restart the game to change it. Caps.AsyncComputeQueue
reports acquisition. Prefer graphics family queue 1, otherwise a separate
compute family or the existing single queue. No draw replay or RayFlux edits.

* Offline ProjectRenderSettingsTest (2) and Vulkan* (258) passed. Examples
  compiled. TestVulkanAsyncCompute offscreen verified absent, explicit on,
  project JAR on and explicit off over project on. RTX 5080 isolated native
  smoke in build/rayflux_shader/async verified distinct handles in family 0,
  a no-output compute dispatch and fence completion. Other family and
  single-queue selection have synthetic coverage only.
* Queue acquisition only. No production pass has moved. Any future overlap
  needs explicit producer/consumer synchronization and exclusive resource
  ownership transfers across families. No speedup or present timing measured.
  The Jungle CPU snapshot invalidation below remains independent.

## 2026-12-23 Jungle movement spikes and VT controls

Same isolated terrain exclusion and settings as below. Engine 577843359
(implementation 166dcb18d), SDK checkout 4529b8999. No runtime edits,
SDK build or Windows presentation. Local report Jungle-Movement-VT.html
and mvCostvt / mvIsovt CSVs under build/rayflux_shader/grass.

* Original 65.98 FPS DDS movement sample had 10 slow GI updates in 89
  frames. In a longer DDS replay (228 frames), each of 26 grass slot
  relocation frames rebuilt the near mesh snapshot. These frames averaged
  44.08 ms vs 9.49 ms otherwise. Snapshot time averaged 31.94 ms with
  about 22 MB of reported uploads and 4,194,304 updated cells per event.
* Independent paired DDS runs with RayFlux on, 456 frames per mode.
  Normal grass relocation averaged 74.01 FPS, 52 snapshots, all 52 with
  changed candidate lists. Holding grass slots fixed while still moving
  the camera and retaining wind gave 114.92 FPS and zero snapshots.
  Investigate separating moving ground cover from stable GI inputs.
* Earlier 3.014 ms VT delta compared separate launches. In-process
  park/resume with warmed VT and automatic prepass gave 2.028 ms.
  VT requests OpaqueAndMasked by default. With identical prepass settings,
  measured VT minus DDS was 0.117 ms with masked prepass and 0.857 ms
  without prepass. These are run-dependent frame deltas, not feedback
  timings. VT feedback compression and readback alone exclude shading.

## 2026-12-23 Jungle terrain velocity isolation

Engine 353dbc142 (implementation 166dcb18d), SDK checkout 4529b8999,
existing local libraries. Diagnostic TemporalScene copies only. No SDK
build, runtime code, VulkanDrv or asset changes. JungleFoliage.j3o,
RTX 5080, Vulkan offscreen 2560x1440, TiledDeferredGPU, GPUScene and
managed shadows on. No Windows presentation. Local scripts and logs in
build/rayflux_shader/grass, see Jungle-TAA.html and Jungle-TAA.json.

* RayFlux and TAA on, VT active. Skipping only the 256 TerrainPatch
  supplemental draws raised static FPS from 7.82 to 81.23 and moving
  FPS from 7.96 to 61.12. OpaqueVelocityPass render-thread mean fell
  from 51.29 to 0.11 ms, separate GPU samples from 2.44 to 0.03 ms.
  The larger frame delta still needs submission and wait attribution.
* A second run also excluded terrain pose capture. Static FPS rose
  from 83.73 to 98.00, moving from 55.77 to 62.26. Terrain stayed
  opaque. Missing motion can reject TAA history. Preserve camera
  reprojection and check LOD transitions before shipping a fix.
* Separate stationary toggle matrix without terrain capture or velocity
  draws, 260 frames per combination, FXAA off, shadows always on.
  RayFlux + TAA + VT averaged 12.171 ms (82.16 FPS). Disabling one
  at a time gave 8.516, 8.703 and 9.157 ms respectively. Disabling all
  three gave 4.903 ms. These frame deltas overlap. VT used separate
  launches. The stationary baseline varied across runs.

## 2026-12-23 PreShadow prepared submissions

The user accepted the current shadow cost at engine 166dcb18d and paused
optimization. [ScrollingShadowCache](RENDERING_QUALITY_ROADMAP.md#scrollingshadowcache)
is a future evaluation item in [代办.md](代办.md). No shadow depth cache
was implemented in this update.

Engine based on 501b674c9, compatible with SDK d352c2b44. No SDK build,
VulkanDrv, RayFlux or TestForest edits. Color switches still rebuild their
defines but no longer erase the revisions verified on a shadow switch.
In Jungle the old restoration path rechecked 275 terrain parameters.
Managed PreShadow now uses the existing Vulkan depth reuse policy and
bounded PreparedDraw cache for eligible direct and indirect submissions.
Live cascade bindings, instance arguments and caster LOD remain dynamic.
Automatic draws fall back when the shadow camera selects another mesh LOD.

* Offline tests passed (202 core shadow/material/instancing/GPUScene,
  81 Vulkan draw cache/inputs/parameter/retained tests). Same offscreen
  2560x1440 moving JungleFoliage protocol as below, 588 matched frames.
  No Windows presentation. Baseline is the previous newpath capture.
* GPUScene on: median 1.334 to 0.868 ms, P95 2.707 to 1.502 ms.
  GPU 0.582/0.546 ms, FPS 126.90 to 147.41. Shadow on/off mean frame
  delta 2.287 to 1.975 ms. Both runs differ in non-shadow cost too.
  In-process ABBA diagnostics (600 frames/lap) with both changes gave
  1.198/0.762/0.801/1.109 ms. Isolating submission reuse after the
  revision fix gave 0.900/0.727/0.706/0.768 ms. Do not use vshadowon
  for isolated timing (2.00 ms with concurrent Gradle work).
* GPUScene off: median 13.379 to 12.023 ms including 10.885 ms switching
  framebuffers after. GPU 7.082/7.164 ms. FPS 51.37 to 49.82. Frame 320
  still spikes (478.7 ms, only 10.0 ms in framebuffer switch). Cause
  unresolved. The 0.5 ms total shadow CPU target is not met.
* Seven of eight RGB pairs identical. GPUScene on at frame 900 had
  12 changed pixels out of 3,686,400 (one over 10 levels, peak 24).
  Local report and diagnostic logs in build/rayflux_shader/grass,
  Jungle-PreShadow.html. The diagnostic switches are not engine options.

## 2026-12-23 Managed directional shadow submission

Engine changes based on 89c1a9dc3, compatible with SDK d352c2b44. No SDK
build, Vulkan backend, RayFlux or TestForest changes. Directional shadow
collection skips grouped sources before inherited settings and caches the
remaining draw packets and mixed children of geometry groups. Bounds, camera
and visibility remain live. PreShadow switches reuse tracked defines and
standard two-stage draws omit unused non-resource parameters. No complete
draw replay. Keep camera, time, overrides and indirect arguments live.

* Offline jme3-core tests for shadow, material, renderer.gpuscene and
  scene.instancing passed (201 tests). Isolated Vulkan TiledDeferredGPU,
  RTX 5080, 2560x1440, FXAA, no VT or RayFlux, 3 x 1024 shadows at 180 m.
  No Windows presentation. TestForest JungleFoliage.j3o start camera,
  60 Hz simulation, 12 m radius circle and full turn over 600 frames.
  588 matched frames after excluding capture slots and two adjacent frames.
* GPUScene enabled: median managed shadow render-thread wall time fell
  6.129 to 1.334 ms, P95 8.256 to 2.707 ms, FPS 82.67 to 126.90.
  Two GPU timestamp windows were 0.593 and 0.548 ms after. At fixed
  camera the earlier 0.72 ms sample was not consistent across runs.
* GPUScene disabled: wall time 13.434 to 13.379 ms, framebuffer switches
  7.091 to 12.116 ms, GPU 7.090 and 7.181 ms after. Fence waits dominate.
  Frame 320 spiked before and after (392 and 362 ms), with no grass slots
  relocated. Cause unconfirmed. The 0.5 ms total CPU target remains open.
* Four matched RGB captures per mode. With GPUScene, two exact matches,
  10 and 23 pixels changed on the others. Without it all four matched.
  Local report, logs and diagnostics in build/rayflux_shader/grass,
  Jungle-Moving-Shadows.html. One run per moving configuration.

## 2026-12-23 TestForest shadow timing follow-up

Engine 759919b42 with the local plugin overlay and existing SDK libraries
(SDK checkout d352c2b44). Isolated JungleDemo, JungleFoliage.j3o start
camera, 2560x1440 Vulkan offscreen, GPUScene, FXAA, VT and depth prepass
off. Frame intervals include pacing and waits. No Windows presentation
or SDK run. No runtime or asset changes.

* ShadowCheck measured the last 200 frames per 300-frame block in both
  orders. With managed shadows off and RayFlux on, 115.82 and 136.22 FPS
  pooled to 125.20 FPS (7.99 ms). RayFlux off gave 182.42 FPS (5.48 ms).
  The earlier 230.10 FPS with both off was a 60-frame sample. Rates vary
  substantially between runs. With both enabled the two blocks measured
  44.89 and 67.01 FPS. Do not use these as fullscreen predictions.
* Separate sampled blocks with shadows on and RayFlux off found 2178 of
  3240 shadow-map thread samples in receiver or caster traversal. In
  ShadowLocal, assigning effective cull and shadow settings locally to
  35,058 grouped geometries reduced the sum of three CPU shadow-map
  scopes from 5.18/5.37 to 4.15 ms between restores. Indirect caster
  counts stayed at 126. No visual parity test. Investigate skipping
  grouped leaves before inherited lookups while retaining batch casters.
  Local scripts, logs and JungleShadow.csv in build/rayflux_shader/grass.
* CascadeCheck with RayFlux off used the same camera and 200 measured
  frames per block. At 180 m and 1024 per map, one, two, three and four
  splits submitted 42/84/126/168 indirect caster commands. CPU map scopes
  for one split were 3.31-3.43 ms versus 5.29-6.38 for three. Three
  splits at 80/400 m took 4.52/6.39 ms. At 180 m, 512 took 5.40 ms.
  See JungleCascade.csv. These timings include waits, not pure CPU time.
* In GiCheck with managed shadows off, 1337 of 1438 sampled render-thread
  stacks in SDFGI/Update included inputsUnchanged (including shader checks).
  This is snapshot validation even when voxel uploads are zero. Investigate
  reducing redundant checks before considering GPU queue scheduling.
  Local gicheck.log contains stacks. Sampling ratios are not exact timers.

## 2026-12-23 Optional open boundary for probe lighting

Engine change on 98ff0d5b0 (runtime baseline 61259ca51), paired with the
SDK open-boundary fields on f338bd0ef. Missing sdfgi.openBoundary is false.
Enable on SDFGISettings or via the project or scene override. Update.j3md
defines SDFGI_OPEN_BOUNDARY only when enabled. Update.comp limits primary
probe, diffuse environment and directional shadow queries to the last
supported field sample. It does not convert arbitrary UNKNOWN results to
sky. Geometry outside coverage may leak light. The shared SdfGiTrace library,
voxel generation, scheduling, jme3-core and VulkanDrv are unchanged.

* Run TestSdfGi with --verify --vulkan and -Dsdfgi.roof=true after generating
  the room. With both values of -Dsdfgi.openBoundary, covered/open/disabled
  sky values were 9.3561/26.1448/0 and direct vertical/oblique 0/39.7886.
  Six SdfGiSamplingTest tests and both SDK settings smoke tests passed.
* Vulkan offscreen TiledDeferredGPU 1386x614, fixed simulation time, TAA,
  SSGI and VT preview disabled. The 61259ca plugin and new default alternated
  six 500-frame samples per scene. Median FPS before/after for TestSDFGI,
  TestSDFGI2 and TestScene5 was 820.61/822.76, 239.21/246.83 and
  201.62/211.06. Frames 360, 3975 and indirect 4170 were byte-identical
  in RGB except TestSDFGI2 (worst mean 0.0223/255, peak 5). That scene
  reported 112 overflow on both sides. No window presentation benchmark.
* Jungle with the original distant terrain, saved Opaque near terrain and
  128 cubed outer field: displayed probe atlas mean RGB went from zero to
  77.739 to zero across off/on/off, then 77.739 with distance moments and
  open boundary. No persistent project setting changed. Local report and
  paired logs in build/rayflux_shader/boundary (ignored, machine-local).
* Separate TestForest diagnostic: PBRTerrain.j3md lacks TemporalVelocity.
  With VT off the supplemental pass visited 256 terrain patches. Clearing
  position buffer dirty flags alone did not help. Limiting the pass to 48
  in-frustum patches raised 8.8 to 28.2 FPS. Omitting all 256 gave 62.1.
  These were isolated experiments, not shipped rendering changes. The
  Vulkan profiler reported 40.7 ms CPU-side scope versus 3.3 ms GPU in
  OpaqueVelocityPass. Submission and synchronization still need investigation.

## 2026-12-23 TestForest performance and probe diagnosis

Engine 61259ca51 with SDK f338bd0ef libraries. Isolated Vulkan offscreen
TiledDeferredGPU runs only. No SDK build, driver or engine runtime changes.
The local TestForest JungleFoliage.j3o now stores JungleTerrain as Opaque.
Its 256 TerrainPatch children inherited Transparent in the editor, while
JungleDemo already forced Opaque. The original file is backed up outside
assets in the project root. The old Jungle.j3o is a different scene.

* At (509.4143, 111.6857, 383.9821) the procedural environment was ready
  with intensity 1.35 and unified sky SH. The 128-wide outer field covered
  Y 44 to about 172 at 1 m per cell. DistantTerrainBatch extended the
  selected bounds to Y 501.76 and 12.94 km across. SdfGiTrace returns
  unknown outside field coverage and zero shadow visibility for a bounded
  scene before certified escape. The displayed irradiance atlas was black
  even with trees and ground cover removed. Excluding just the distant
  batch lowered the upper bound to 159.56 and restored probe colors.
  The local preview uses Transparent for that batch only with blending
  off and depth writes on. It changes render ordering and is a diagnostic
  workaround. The user's scene retains its original far terrain queue.
* At 2560x1440 with VT off, 60-frame samples after warm-up gave 9 FPS
  with TAA, 58 with FXAA and 82 with FXAA and RayFlux off. For TAA,
  switching only the near terrain Opaque/Transparent/Opaque gave 9.7,
  53.7 and 8.2 FPS. TemporalScene had 256 terrain poses without main
  velocity. OpaqueVelocityPass wall times were 36.6, 0.18 and 44.5 ms.
  VT adds feedback readback waits with TAA, 830 uploaded and zero failed
  pages by frame 107 in one run. These CPU scopes include GPU waits.
  Windows P0 presentation and GPU timestamp measurements remain open.
* With wind frozen and manual exposure, 1120x630, TAA and HorizonAO,
  turning fog off moved AO after TAA. Mean adjacent frame RGB delta on
  a grass crop increased from 0.58 to 5.31 over eight frames. Disabling
  AO with fog off gave 0.45. Local diagnostics in build/rayflux_shader/grass
  are ignored and depend on TestForest assets on this machine.

## 2026-12-23 RayFlux probe bindings in the editor

This engine change on top of abf5e63a2 pairs with SDK f338bd0ef. The
previous switch test ran SdfGiPreview alone. It missed the surrounding
GiPreview.render() calls to GiProbeStreamer.addMaterial/removeMaterial.
The warm-switch fix addressed startup transients but did not address
this second source of persistent color differences.

* With permission, read the existing SDK's RayFlux state via a temporary
  observation agent. SDK log showed abf5e63. In GPU fragment mode all 12
  samples reported 4,194,304 rasterized voxels, 2,324 bytes uploaded and
  rising material revisions even at rest. No scene or settings edits.
* The nine GiProbeSet.Binding parameters affect receivers only. Check
  other parameter identities and value revisions once per shared shader
  material. Keep mesh/material identity, texture and triangle sampling
  checks. A receiver bind/restore no longer forces a new surface upload
  or continually discards the probes' complementary ray history.
* Vulkan offscreen TestSDFGI, 1742 x 777, recorded eye (0.8959, 4.8240,
  -8.6744), direction (-0.0314, -0.0955, 0.9949), assumed FOV 45. Post,
  far and async off. Matched SDK jars and SdfGiPreview, now including
  actual per-frame GiProbeStreamer bindings. Old vs fixed classes.
  Forward and TiledDeferredGPU, CPU / triangle / fragment / CPU /
  fragment / triangle. Each stage 1050 frames. Old GPU modes still had
  peak RGB error 31 at frame 1024 against steady CPU. New room frames
  1,8,60,160,360,399,1024 after all five switches matched exactly on
  both paths. All sampled frames from 8 on reported 0 voxels and 0 B.
  See local build/rayflux_shader/switch/bindings.html and bound.json.
  Local timings are combined offscreen submission and rendering under
  varying load. See Windows P0 before drawing presentation conclusions.
* Added checks for receiver rebinding and actual surface edits. Passed
  :jme3-plugins:test --tests "com.jme3.scene.plugins.sdf.*" (122),
  :jme3-terrain:test (20), :jme3-examples:rayFluxVoxelSmoke and
  :jme3-examples:rayFluxVoxelVulkanSmoke. No VulkanDrv or SDK changes.
  User owns the SDK rebuild. Live editor verification with the new
  engine remains outstanding. Check stationary RayFlux counters after
  warmup as well as the red wall in both GPU modes.

## 2026-12-22 RayFlux live sampling switches

The engine change accompanying this entry (parent abd6b408f, previous
implementation 48ec3104f) pairs with SDK f338bd0ef. No SDK build or
launch. The user owns the SDK rebuild with the updated engine. No change
to VulkanDrv. The earlier comparison.html reports same-frame captures
from separate runs and cannot establish continuity across Apply.

* SDFGIAppState formerly released the complete processor when either
  sampling option changed. A compatible live switch now replaces only
  the mesh voxel snapshot, rebinds visibility and distance textures and
  prioritizes relighting with the existing probe and bounce histories.
  Frozen views defer this until live. A triangle preference edit in CPU
  mode has no effect on rendering. Layout, effective shared grid or far
  field changes still take the normal rebuild path. Different material
  samples converge over multiple updates.
* Vulkan offscreen TestSDFGI.j3o with the SDK cluster SdfGiPreview and
  WorldSettings overrides, baseline cluster jars vs updated engine
  classes first. Fixed camera approximating the recording at
  (0.03, 3.68, -8.35), +Z, 46 degrees, 1386 x 650, post disabled.
  Forward and TiledDeferredGPU, 400 frames per stage. With far and async
  off, switching stable CPU to GPU triangle had peak channel errors
  148 / 106 / 48 / 1 / 0 at frames 1 / 8 / 64 / 160 / 360 before the fix.
  Each sample now matches the prior stage's frame 399 exactly for this
  flat-color room across five switches x 17 frames x two paths. Also
  matched 48 samples with far enabled throughout and async disabled.
  See local build/rayflux_shader/switch/index.html, logs and stats.json.
  This is an isolated replay, not a capture of the live editor window.
* TestSDFGI2 and TestScene5 on TiledDeferredGPU with far and post off
  also matched on CPU to GPU triangle at 1/8/48/160/360/399. Fragment
  mode differs as expected, mean absolute channel error 0.047238 and
  0.128973 at 399, peak 2 and 43. After returning to triangle both
  matched the initial CPU reference by 360.
* TestRayFluxTerrain checks both cascades on the first frame of each
  sampling switch. Passed :jme3-examples:rayFluxVoxelSmoke and
  :jme3-examples:rayFluxVoxelVulkanSmoke, :jme3-plugins:test --tests
  "com.jme3.scene.plugins.sdf.*" (121) and :jme3-terrain:test (20).

## 2026-12-22 CPU sampling across the RayFlux changes

Validation only. Engine 48ec3104f pairs with SDK f338bd0ef. The local
build/rayflux_shader/comparison.html now defaults to CPU before GPU
sampling vs current CPU. A second selector compares pre-repair CPU with
current CPU. The earlier same-build TAA repeats remain independent.
The local cpu_history directory contains frames, logs and metrics.
Checked all 189 comparison and heatmap pairs and 22 CPU frame shortcuts.

* Recompiled the SDF package separately from faee952b4, 2ee1d54f8 and
  48ec3104f, with resource archives from each revision and common runtime
  dependencies. VERIFIED in each log checks class and material origins.
  CPU mesh colors, GPU near field, TAA on, SSGI off, Vulkan offscreen
  TiledDeferredGPU, 1386 x 614, fixed timestep, nine captures per scene.
* Each baseline matched current CPU exactly in 19/27 captures, including
  all frame 360 and mesh albedo pairs. TestSDFGI matched 9/9. TestSDFGI2
  and TestScene5 each matched 5/9. The largest frame mean absolute RGB
  channel difference was 0.1396930 / 255 against faee952b4 and 0.1393303
  against 2ee1d54f8, both at hall frame 1260 after the sun moved. Peak
  channel difference was 6. Ship worst frame mean was below 0.000048.
* Aggregate stationary FPS in the revision order above, six rotating
  500-frame rounds, three resident JVMs. Room 761.15 / 749.76 / 799.19,
  hall 229.01 / 218.69 / 229.13, ship 188.85 / 179.64 / 196.84.
  No measured regression in this run. Variation across rounds precludes
  a speedup claim. Combined submission and GPU rendering, no presentation.
  See roadmap P0 before inferring windowed performance.

## 2026-12-22 RayFlux coverage repair and GPU triangle colors

Engine change in this commit on 2ee1d54f8, paired with the SDK triangle
color checkbox change on 40d424104. Rebuild core, plugins and terrain
together. The previous material voxelization report below is historical.
No VulkanDrv changes.

* Enable GPU material voxelization as before. The new sdfgi.triangleColor
  property defaults to false. SDFGISettings.setTriangleColor(true) selects
  one sample per triangle. Change a settings copy between frames on the
  application thread. Disabling shaderVoxelization restores CPU sampling.
  Both modes ignore Transparent. The SDK defaults to GPU per-fragment for
  missing keys. The application loader keeps its CPU default.
* SdfGiTriangleInputs shares source vertices, indices and linear mips
  across instances within a page. CPU decodes low-resolution mip inputs
  and material factors. TriangleInputs.comp transforms vertices, samples
  centroid UVs and writes triangle records. Terrain materials opt into
  RayFluxTriangle. One point per GI triangle evaluates their layer blend
  for both centroid mode and conservative edge fallback. The TestForest
  PBRTerrain.j3md has the two matching declarations outside these repos.
* Voxelize.comp determines opaque coverage and the winning plane before
  shader refinement. Bit 30 marks buffer owners available for refinement
  and is masked by Distance.comp. Only newly exposed cells accept writes.
  Orthographic draws refine diffuse and emission for a matching plane.
  Alpha-tested meshes and foliage use fragment coverage in per-fragment
  mode. Single-color mode uses static triangles and fills cutout holes.
  A matching plane cannot distinguish exactly coplanar overlapping faces.
  Baked cards remain separate. Geometry, membership or material changes
  can rebuild pages. Stable snapshots reuse the assembled triangles.
* Run TestRayFluxTerrain --shader or --triangle. The automated engine
  task :jme3-examples:rayFluxVoxelVulkanSmoke covers both APIs, four paths,
  five terrain definitions, Lighting, PBRLighting and foliage including
  restoration to CPU. The layered fixture requires a color that neither
  of its two layers produces alone. TestForest JungleFoliage.j3o ran in
  isolated Vulkan with 11,726 geometries, 1,048,519 admitted triangles,
  zero CPU triangle uploads and zero stable voxel updates at frame 60.
  This local scene check used a separate launcher, without the SDK build.

Validation on JDK 25 and RTX 5080

* Final Gradle run passed 121 SDF plugin tests, 20 terrain tests and
  80 GPU rendering combinations including two-color layer checks and
  a CPU restoration check per backend.
* Local build/rayflux_shader/comparison.html includes 135 frame comparisons,
  diagnostic heat maps and logs under verified. Vulkan TiledDeferredGPU,
  1386 x 614, fixed timestep, SSGI disabled. TestSDFGI, TestSDFGI2 and
  TestScene5 frame 360 matched CPU exactly for GPU triangle colors.
  Mean absolute RGB differences from CPU over six lit frames in that
  order were 0 / 0.03719 / 0.000025 for triangle colors and
  0 / 1.20061 / 1.86099 for per-fragment. The previous GPU frame
  comparison was rejected for large illumination shifts. The archived
  GPU captures differ from current CPU by 1.07 / 6.80 / 14.47.
  TestSDFGI2 still reports 112 card overflow entries in all modes.
* Same-build CPU repeats matched 24/27 captures with TAA on and 19/27
  off. Worst frame means were 0.000041 and 0.000075, respectively.
  At ship frame 360 per-fragment had 5,162/851,004 pixels with any
  channel differing by over 30, maximum 157. In isolated diagnostics
  bypassing alpha discard at the same coverage reduced MAE from 1.85 to
  1.08. Forcing solid compute coverage reduced it to 0.12 but filled leaf
  holes. The 462 affected meshes reference one vegetation atlas.
  These overrides were diagnostic only. The per-fragment mode retains
  cutouts. The hall also differs in opaque texture sampling.
* Stationary offscreen FPS, CPU / GPU centroid / GPU fragment, six rotating
  500-frame runs with three resident JVMs. Room 622 / 637 / 641, hall
  287 / 231 / 491, ship 197 / 204 / 213. A separate single JVM switching
  modes within each scene (3 x 250 frames) measured 757 / 882 / 933,
  563 / 578 / 587 and 217 / 243 / 249. Cold start affected early rounds,
  especially CPU which ran first. Variability prevents an equal FPS or
  speedup claim. The timed snapshots reported no uploads or raster work.
  These timings combine frame submission and GPU rendering and exclude
  presentation. Follow roadmap P0 before inferring windowed performance.

## 2026-12-22 RayFlux material voxelization

Engine implementation in this commit, based on faee952b4. Pair with the
SDK GPU material voxelization change based on 45cd800f2. Rebuild core,
plugins, terrain and foliage materials together. No VulkanDrv edits.

* SDFGISettings.setShaderVoxelization(true) selects the Voxelization
  technique for supported opaque rigid meshes in the GPU mesh near field.
  Set false to restore the default CPU triangle sampling and compute raster.
  The project and scene key is sdfgi.shaderVoxelization. The SDK requests
  a true default when loading projects without the key. Existing explicit
  choices take precedence. Applications using load(assets) still default
  to false. Apply a settings copy between frames on the application thread.
* The material pass reuses checked-in shaders with SDF_VOXELIZATION.
  It evaluates texture layers, alpha, diffuse color and emission without
  direct or indirect lighting. PBR diffuse includes metallic attenuation.
  Inputs without the technique use compute pages in the same rings.
  Card-only scenes keep baked attributes. Shared voxelization is inactive
  while the shader option is selected. Forward, deferred and tiled viewers
  consume the same records. Three orthographic draws per admitted batch
  per dirty grid use fragment atomics and a storage barrier. Compatible
  instances share transforms in a separate InstancedGeometry. The terrain
  index cache is independent of render LOD. Source materials are untouched.
* A static snapshot skips raster work. Scrolls still submit overlapping
  batches, rejecting retained cells before writes. Source set, transforms,
  material or texture edits can force full rebuilds. Pure time-driven WPO
  is sampled at refresh. First fragment wins per signed cell, no averaging
  or conservative coverage guarantee. Thin geometry and small emitters
  can be lost. Two 128-cubed record levels alone use 256 MiB. Additional
  storage and dirty frame cost have not been profiled separately.

Windows diagnostics on RTX 5080 and JDK 25

* Plugin SDF tests and terrain tests passed (120 + 20). Run
  :jme3-examples:rayFluxVoxelVulkanSmoke for OpenGL and Vulkan. The
  TestRayFluxTerrain --shader --verify fixture checks actual green mesh
  albedo, indirect light, grouping and restoration for all five terrains,
  Lighting, PBRLighting and foliage across Forward, Deferred, TiledDeferredCPU
  and TiledDeferredGPU. The existing rayFluxTerrainVulkanSmoke also passed.
* External TestForest JungleDemo supports -Djungle.shaderVoxelization=true
  with the full jungle including terrain. False restores Forest-only CPU
  sampling. Its project-local foliage and terrain definitions were updated.
  In the isolated Vulkan launcher VT was bound, 13,747 admitted meshes
  formed 244 batches with zero CPU triangle uploads and 11,449 omitted
  by the existing budget. Moving 1 m changed admission and rebuilt both
  distance levels. Static checks showed zero voxel work. This is not a
  full-scene frame-rate claim. No texture baking or J3O conversion.
* Three-way replay with pre-edit compiled classes and resources, CPU and
  shader versions, Vulkan TiledDeferredGPU offscreen 1386 x 614. Six rounds
  of 500 frames rotating the submission order, fixed timestep, SSGI off.
  FPS includes submission and GPU work without presentation. Timed frames
  used a stationary camera. Results vary across runs. Local report and
  nine captures per version and scene in build/rayflux_shader/comparison.html.
  TestSDFGI.j3o is the first room. TestScene5.j3o is the ship.
  Latest same-round FPS in original CPU / new CPU / new GPU order:
  TestSDFGI 710.68 / 704.73 / 715.95, TestSDFGI2 208.89 / 211.20 /
  328.25, TestScene5 200.78 / 184.38 / 211.73. Across three runs
  of CPU controls (10k timed frames per side), differences were -4.81%,
  -0.50%, -0.64%. Ship CPU varied from -8.17% to +7.63%. Do not infer
  stage cost or display FPS from these results. The second test has 112
  overflow entries in all versions. 19/27 CPU image pairs matched exactly.
  Worst frame mean absolute RGB channel difference was 0.140 of 255.
  New CPU to shader mean absolute differences for six lit frames each
  were 1.07, 6.77 and 14.47 of 255. Shader meshes 4, 103 and 682,
  with 258 CPU fallback triangles on the ship. The hall is brighter and
  the ship has a bright white underside in place of colored bounces.
  Material response, small emitters, raster coverage and competing owners
  need further isolation. No claim of parity between CPU and shader modes.

## 2026-12-22 RayFlux terrain grids and built-in terrain receivers

Engine implementation in this commit on 7244679fa. Local SDK source
45cd800f2, existing cluster for isolated diagnostics only. Rebuild core,
terrain and plugins together. No SDK source changes, SDK build or editor
launch. VulkanDrv is unchanged.

TerrainPatch implements TerrainSurface.GridPatch. The GPU near snapshot
uses a shared read-only index list per patch size with at most 16 x 16
cells. Render LOD and stitching can replace the strip without touching the
snapshot. Live positions still supply heights. Position revisions, changed
transforms, material inputs and resident set changes still invalidate the
snapshot. This does not implement partial mesh uploads. The rolling voxel
window can move and probe lighting can change without a geometry edit.
Ordinary rigid strips use their own winding and omit repeated-index joins.
Small ridges, holes and layer blending are not represented exactly at the
coarse resolution. The original splat shader still shades the visible
surface. Mesh-hit albedo uses the existing supported maps or factor fallback,
which is white for TestForest's multilayer PBRTerrain.

Terrain, HeightBasedTerrain, TerrainLighting, PBRTerrain and
AdvancedPBRTerrain opt into Forward and GBuffer RayFlux. The two legacy
unlit receivers keep their base and signal indirect lighting in record4.
Static UV2 lightmaps and movable receivers with baked probes retain priority.
Both PBR definitions also accept baked direct bands. Terrain direct lighting
now supplies source size and the managed shadow inputs.

Validation on RTX 5080 with JDK 25

- Gradle offline passed 120 plugin SDF tests, 20 terrain tests and 5
  GiReceiverCacheTest tests. Run :jme3-examples:rayFluxTerrainVulkanSmoke
  to include the GL 4.3 smoke. TestRayFluxTerrain verified indirect output
  and pixel increases from UV2 maps and GiProbeVolume in all five materials
  across Forward and TiledDeferredGPU on both backends (60 cases).
- An isolated GL PBRTerrain adaptation of the single-band direct-light
  fixture checked Forward, Deferred and both tiled paths. Disabling the
  baked red sun retained its saved diffuse. No editor integration was tested.
- Vulkan isolated Jungle.j3o terrain, original starting location, 256 strip
  patches, 25 selected, 12,800 GI triangles. Dirtying every index buffer
  produced zero voxel work and zero upload. A height edit caused one
  614,400-byte snapshot upload and 4,194,304 voxel cells, then zero again.
  This does not remove scene-specific exclusion workarounds in TestForest.
- Vulkan offscreen TestGame replays at 1386 x 614, fixed 1/60 time step,
  TiledDeferredGPU, RayFlux on and SSGI off. Only verified and verifiedrev
  under build/rayflux_terrain are valid comparisons. Earlier diagnostics
  had an escaped Windows classpath. Each of the 12 final processes checked
  the loaded mesh budget, voxel classes and unshaded shader resource paths.
  Both orders ran eight alternating 500-frame blocks per version per scene.
  Aggregate FPS over 8,000 measured frames per version and median block P95
  in ms (old to new) follow. This measures submission and GPU work together,
  excluding Windows presentation. No isolated GPU timing or speedup claim.
  - TestSDFGI.j3o (first scene) 920.89 to 886.80 FPS, P95 1.620 to 1.593.
    All 18 RGB pairs matched exactly.
  - TestSDFGI2.j3o 641.49 to 640.22 FPS, P95 2.420 to 2.184. 14/18 exact.
    Worst mean absolute RGB difference 0.1183/255 after moving the sun.
    Both versions logged 112 card overflows at frame 360.
  - TestScene5.j3o (ship) 193.39 to 186.34 FPS, P95 6.975 to 6.857.
    9/18 exact. At most 117 of 851,004 pixels differed per frame.
  The local comparison.html uses the PNGs in those two build directories.
  These captures are machine-local diagnostics, not checked-in assets.

## 2026-12-22 RayFlux VT color input and resource checks

Engine change in this commit against bd7086bbc. SDK source 40d540553,
existing local SDK cluster, editor rendering 51fe56c13fa1. Rebuild core,
virtual-texturing and plugins together. No SDK build or launch, no VulkanDrv
change. This supersedes the proposed source-texture workaround below.

The VT atlas exposes CPU-only coarse color views from the streamed page
pack. Tiny BC maps may also need the first regular VT page on the I/O
worker. Missing views keep the material multiplier. A snapshot containing
streamed base colors uses VT_ENABLED in Voxelize, resolving a shared RGB
table into the existing plane payload. Above 4 MiB additional colors use
inline RGB from the same coarse mip. No original texture upload, extra pass
or GPU readback. The SDK still owns its ordinary preview materials for
parking. VT binding changes preserve the mesh index order used to break
voxel ownership ties. Distance, tracing, probe integration and sampling
algorithms are unchanged.

Tests passed, 54 VT tests plus 11 targeted plugin tests. Isolated Windows
RTX 5080 Vulkan TiledDeferredGPU at 1386x614, fixed simulation step, SSGI
off. The baseline classes were compiled from bd7086bbc. Paired processes
alternated 8 x 500 timed frames each with 80 recovery frames. Offscreen
FPS excludes Windows presentation (P0). TestSDFGI2 VT only static median
741.48 to 811.45 FPS, moving 711.64 to 737.80, VT with RayFlux 534.24 to
528.12. Same 37,879,808-byte pool, zero page readbacks. The moving path
uploaded 10736 vs 10605 pages. Do not infer a speedup from noisy samples.
Without VT, TestSDFGI 818.35 to 770.84, reversed 964.09 to 996.74,
TestSDFGI2 777.89 to 778.51 and TestScene5 211.30 to 213.02 FPS.
The first two scenes matched all 9 captures each. TestScene5 matched 5/9
with saved post effects except SSGI. Up to 95 pixels differed out of 851004,
max channel delta 5. Old vs old varied up to 117 pixels and 5 levels.
With upscaling disabled the ship matched all 9 captures.
For TestSDFGI2, VT vs ordinary after stopping the sun, RGB MAE at +240
frames fell from 11.331588 to 0.168481 on an 8-bit scale. Mesh albedo
matched exactly and 89/103 all-black samples became 0/103. Isolated
OpenGL also passed the streamed and restored albedo checks. Local logs,
captures and report under build/forest_work/vtgi/results.html.

Memory checks under build/forest_work/main-check, 1080p Main dedicated
process medians 155 MiB empty, 1036 static, 1040 moving. Three synthetic
VulkanPanelContext cycles retained images and buffers at detachPanel,
then released the old device and returned to about 86 MiB at closeViewer.
GL offscreen VBOs and FBOs disappeared after GC and post-frame cleanup.
Textures survived the first collection but all tested GL names were gone
after a second collection, steady about 57 MiB. Forced collection for
diagnostics only. No reproduction of the full SDK's prior 12 GiB usage.
Full editor reopen cycles remain unverified.

## 2026-12-22 GreenwayForest performance and TestSDFGI2 VT diagnosis

Diagnostics only. Engine 6d17aa671f1d, SDK cluster already built locally
(SDK source 40d540553, last editor render changes 51fe56c13fa1). No SDK
build or launch. The user requested analysis before implementation.

An isolated subclass of TestGame Main used its original scene loading and
updates, saved settings, Windows Vulkan RTX 5080, vsync off, 165 warmup and
300 timed frames. At 1920x1080 the same starting view gave 7.65 FPS with
SDK open and 84.29 after the user closed it. GPU scope medians were 126.48
and 6.70 ms. nbexec64 held about 12 GiB dedicated. Strong evidence for
memory pressure, no eviction trace or proof of a leak. Moving after close
gave 68.58 FPS at 1920x1080 and 66.64 at 1386x614. Time outside update
includes window work and does not isolate presentation. The earlier 107.90
FPS used a separate offscreen preview harness and an earlier scene save.

TestSDFGI2 isolated Vulkan TiledDeferredGPU, SSGI disabled. With a fixed
light and camera, the VT preview replaced the base texture on 89 of 103
geometries. SdfGiAlbedo read all-black samples on those 89 while their
original materials yielded zero black sets. RayFlux remained bound. SDK
edit tasks park VT and expose the original materials. Resuming VT lost
most bounce light. Investigate preserving source textures for GI snapshot
sampling without changing VT drawing. No fix or game-wide validation yet.
Local artifacts under build/forest_work in main-check, hold, inspect and
VT-RayFlux-comparison.html.

## 2026-12-21 TestScene5 frame 4993 repeatability

Engine 8a7c2e0957aa vs 6d17aa671f1d, corresponding SDK revisions
99febb91c867 and 51fe56c13fa1.
No engine, SDK or scene changes. Vulkan offscreen TiledDeferredGPU, 1386x614.
Replaying the saved settings on both builds matched the archived frame 60.
Both reported TemporalAA enabled but bypassed, FSR2 active at scale 0.667,
and temporal diffuse GI and reflections active. The native TAA pass did
not run. No Windows presentation measurements (roadmap P0).

Of 28,364 changed RGB8 pixels at 4993, 25,015 differed by just one level
at most. 253 of the 278 with peak channel error >=10 fell in the cockpit
region [670,918) x [140,275). Across the two original runs, old vs old
changed 26,718 and new vs new 28,561. All 278 locations also varied in at
least one same-version comparison. One paired run per setting gave 428
changed pixels without SSGI, 853 without SSR, 411 without diffuse GI,
1,300 without SSR temporal accumulation and 11,360 without RayFlux.
Disabling FSR2 and native AA together left 1,020 differences, all one level.
This also changed the internal resolution from 924x410 to 1386x614.
Counts compare builds with identical settings within each pair. These runs
implicate history-dependent reflections but do not identify the earliest
divergent pass. Compare intermediate images before reconstruction and
before SSR history blending to isolate the first divergence. Local results
in build/foliage-ab/vtcheck/ship-analysis/compare.html.

## 2026-12-21 Shadow camera LOD and RayFlux triangle batches

Engine dev_feature_opt_sdfgi 6d17aa671f1d (includes 9817e7c932b2 and
0954538a777c), compatible SDK master 51fe56c13fa1. Local implementations.
No VulkanDrv, PBR, main GPU Scene visibility, SDK build or TestGame asset edits.
The user builds the SDK. The forest configuration was applied in a test process.

Managed instanced shadow draws select detail per light projection. Each
cascade uses its own camera. Shadow LOD bias is per light, defaults to 0,
and affects all faces and cascades. Direct instancing uses packet bounds.
Ordinary geometry keeps its authored level at zero bias unless the light's
meshCameraLod is enabled. Nonzero bias selects by projection for both.
Defaulting ordinary meshes to projected LOD changed the old ship and courtyard
shadows, so it is opt-in. See TestGpuSceneInstancedNode and LightShadowSettings.

RayFlux GPU near-field collection never silently opts into CPU near fields.
Explicit gpuDistanceField=false selects CPU near, surfaceCards enables card
input, and farField is now false if not explicitly saved (previously true).
Check missing keys when comparing older scenes. GPU-only requests with no
usable geometry can leave GI unpublished. sdfgi.automaticVoxelLod defaults
true. Prioritize reduces distant LODs, adds sdfgi.voxelLodBias (default 0),
then drops whole lower priority geometries if necessary. ReduceLod and Reject
do not drop partial geometry. Turning automaticVoxelLod off retains all
eligible meshes at manual bias and uses 1,048,576 triangles per dispatch,
with no aggregate budget. Oversized snapshots resolve batch-local owners to
stable per-ring cell slots. This costs 48 bytes per input triangle and up to
128 MiB of surface records per 128-cubed level plus other resources. Real
memory limits still apply. The implementation uses compute and existing
rolling grids, not Godot's three-axis raster passes. See TestSdfGi.

Windows Vulkan RTX 5080, 1386x614 offscreen TiledDeferredGPU, baseline
8a7c2e0957aa. Scope tests passed (249 tests, no skips) and examples compiled.
GL TestGpuSceneInstancedNode passed four 8192-instance cases during development.
Forest with VT and GI moving, CPU near and far 22.75 FPS, GPU-only budget
107.90 FPS (343 kept, 3933 omitted), GPU-only unlimited 104.68 FPS
(4276 instances, 10851404 triangles in 11 batches). These configurations
are visually different. All 8 phases matched main visibility counters, no
legacy matrix rewrites. Intermediate forced split of the same inputs in 5
batches vs 1, RGB MAE 0.001114 moving and 0.000129 stopped on a 0-255 scale.
Final 1280x720 shadow readback bias 0/+1/0 totals 9837388/8192045/9837388
with 6542559 triangles per main depth and GBuffer pass throughout.

Final 3200-frame paired tests repeated in reverse order, FPS changes
TestSDFGI -2.6%/+2.3%, TestSDFGI2 -9.9%/-2.8%, TestScene5 -6.4%/+1.0%.
Four samples each, worst RGB MAE by scene 0.000373/0.000163/0.027290.
GI bound in all samples. Not byte-identical. Investigate courtyard host
time and ship variability, sustained motion across snapshot rebuilds and
shared-grid multi-batch coverage. No Windows presentation timings, see P0.
Local artifacts under build/foliage-ab/vtcheck (endfullgi, endreversegi,
endforest.json, render-review.pdf and interactive render-review.html),
build/forest_work (end-*.log, biaspass/end.log). Build artifacts are local.

## 2026-12-21 GPU Scene visibility dispatches and forest diagnostics

Engine dev_feature_opt_sdfgi 8a7c2e0957aa, compatible SDK master 99febb91c867.
No changes to VulkanDrv, RayFlux, PBR, TestGame assets or renderer defaults.
The user owns the SDK build. No SDK launch, packaging or installation.

GPU Scene shares visibility computation across compatible draw batches, with
independent mesh/material bindings and rebased command and instance offsets.
Groups normally stop at 64 batches, 4096 objects or 1024 commands. A larger
single batch stays intact. Command compaction uses dedicated dispatches.
A vacated range may still consume compute until its last sibling retires,
but is neither drawn nor counted. Unchanged non-temporal views without Hi-Z
can reuse visibility. Camera motion, layout changes and sparse edits update
the affected results. No new application setup, shader or shadow LOD changes.

RTX 5080 Windows, JDK 25. Offline scoped core instancing, GPU Scene, shadow
and VT tests passed (131), examples compiled. TestGpuSceneVisibility passed
on Vulkan and GL, including GL --single and --compact. 160 independent
batches, 480 measured moving frames in each Vulkan run, ABBA against
4e89b3c3482b. Median GPU CullAndCompact 812-814 to 29-30 microseconds,
CPU scope 995-1053 to 65-76 microseconds, including dispatch and barriers.
GL TestGpuSceneInstancedNode passed all four managed/PBR/cluster combinations
used below. The new visibility example checks counts after motion and edits.

Vulkan offscreen GreenwayForest, VT, shadows, OpaqueAndMasked, 1386x614,
camera route near the recorded clip. With GI isolated off, TiledDeferredGPU
still/turn/travel 92.72/104.59/116.63 to 112.49/118.19/134.61 FPS. Travel
render wall median 8.272 to 7.285 ms, GPU 4.334 to 1.444 ms. Forward travel
113.57 to 118.41 FPS. With project CPU/cards, Tiled travel 23.17 to 23.02,
p95 93.67 to 97.04 ms despite lower GPU time. No legacy matrix rewrites.
GPU near field requested in isolation still fell back to CPU/cards with
triangle budget both with VT active and parked. RayFlux was running and
changed the image with VT on. Card overflow and movement spikes remain.
Do not infer Windows presentation performance from these tests. P0 pending.

Separate diagnostic replay of previous 1280x720 still camera. Per-pass direct
counts plus indirect readback on diagnostic frames only, excluded from timing.
GPU Scene off/on totals 39,930,816 / 26,936,115. Depth and GBuffer each
10,042,187 / 6,542,559. Cascades 7,065,847 / 4,435,387, 7,025,513 /
5,137,528 and 5,754,888 / 4,277,888. Other draws 194. All 219 source
packets at LOD0, 205 have multiple levels. ShadowInstanceBatch culls per
light camera but retains the packet index level. Investigate projected
shadow LOD separately with silhouette and stability checks.

Paired fixed-step TiledDeferredGPU project GI regression (same protocol
as below). TestSDFGI 739.24 to 783.47 FPS, TestSDFGI2 458.52 to 520.37,
TestScene5 183.61 to 190.13. 8 of 12 RGB8 pairs exact, worst frame ship
4993 had 16,725 changed pixels, max channel 23, mean absolute error 0.01257
on 0-255 scale. Not bit-identical. Local build/foliage-ab/vtcheck has
gpuregress/compare.html, lighting.html, mt2.log and xt.log. See also
build/forest_work/tripass, sf-{base2,new2}-*.log and sf-look5-*.log.

## 2026-12-21 Resident instance transforms and managed shadow visibility

Engine dev_feature_opt_sdfgi 4e89b3c3482b, compatible SDK master 56ce7c6736ba
(implementation 1fd6c0becac2). The user owns the SDK rebuild. No SDK build,
launch, TestGame edits, VulkanDrv changes or renderer cache default changes.
Use updated jme3-core alongside the VT fix in 9f6f9f85bdcf.

InstancedNode and ClusteredInstancedNode use dense transform slots independent
of the camera. Moving a source marks its slot, removal fills the hole from
the end. Capacity changes and returning from a custom predicate can repack.
The legacy count is the submitted instance count. Its default visibility is
conservative at batch or cluster level. Clusters refit changed leaves and
ancestors. Custom CPU predicates still opt into per-view filtering. Manual
packets without an owning node cannot rely on source transform callbacks.
On the legacy path only the dirty matrix bytes are rewritten on CPU. Backend
upload granularity remains driver dependent. GPU Scene uses sparse updates.

Standard grouped LodControl at level zero can use GPU projected-size LOD.
Adopted batches retain MDI across LODs of a mesh, avoiding cross-mesh packing
for instanced sources. Ordinary geometry keeps the configured merge policy.
Scene processors can inspect legacy packets without forcing preparation.
A real legacy draw ensures the slots are current, even for shadow-only
visibility. Managed indirect shadows cull against each light camera using a
separate GPU output with the source packet's shadow LOD and PreShadow
material. Sequential cascades reuse that scratch storage. GPU Scene off or
unsupported uses conservative whole packets. No per-frame GPU readback.

Validation on RTX 5080, Windows, JDK 25. Offline core instancing, gpuscene,
shadow tests and jme3-virtual-texturing tests passed (129 total), examples
compiled. OpenGL offscreen TestGpuSceneInstancedNode passed with 8192
instances for --pbr, --clustered, --pbr --managed, and --pbr --managed
--clustered. Both managed runs reported 10 indirect packets and identical
frame 53 RGB to the reference across the switch. The example covers source
edits, multiple cameras, GPU fallback, cloning and binary reload.

Vulkan TiledDeferredGPU offscreen regression against 9f6f9f85bdcf at
1386x614, saved post settings, project SDFGI, fixed 60Hz simulation. Each
version warmed for 1400 frames and alternated 8 blocks of 400 measured frames
after 48 frames of recovery. Sampled frames 60, 190, 585 and 4993.
TestSDFGI.j3o (first fixture) 748.85 to 751.88 FPS, TestSDFGI2.j3o 458.35
to 459.42, TestScene5.j3o 182.45 to 182.93. GI bound in all captures. 11/12
pairs were byte identical in RGB8. Ship frame 4993 changed 19694 pixels,
mean absolute error 0.0141/255, peak 24. Another run of the baseline differed
by 19937 pixels with MAE 0.0146. None of these fixtures contain InstancedNode.
See local build/foliage-ab/vtcheck/opt/compare.html and xt.log in its parent.

GreenwayForest.j3o (98 nodes, 219 packets) measured at 1280x720 with VT,
project GI, post, directional shadows and OpaqueAndMasked prepass. Each
still/moving/returned segment sampled 108 frames after 264/55/55 warmup.
GPU Scene enabled 14.52/13.74/14.99 to 99.63/74.44/79.79 FPS. Disabled
13.15/13.14/13.40 to 93.13/69.13/98.76 FPS. Total legacy transform
dataRevision increments 20088/20373/20088 to 0/0/0 in both modes. GPU
registrations 3012 to 4276. Still-frame render wall median 68.25 to 9.62 ms
with GPU Scene enabled while GPU timestamps rose from 4.74 to 7.01 ms.
Without GPU Scene, still-frame triangles submitted rose from 28.25M to
39.93M. These measurements include waits and are not additive. No Windows
present or editor measurements. P0 presentation baseline still pending.
An intermediate build adopting grouped LOD with cross-mesh packing took
about 45 ms GPU. Keeping same-mesh indirect LOD draws cut this to about
7-8 ms on this fixture. The specific GPU stall cause remains unproven.
VT on/off twice switched 217 packets with zero material, buffer or GI
eligibility mismatches. Forest GI logged 275-335 overflow on both revisions,
a separate issue to investigate. Local results under build/foliage-ab/vtcheck
(forest.html, forest.csv, forest4e89.log) and build/forest_work/sf-*.log.

## 2026-12-21 Instanced virtual textures and GreenwayForest diagnostics

Engine dev_feature_opt_sdfgi 9f6f9f85bdcf, compatible SDK master 56ce7c6736ba
(implementation 1fd6c0becac2). Refresh jme3-core and jme3-virtual-texturing
together in the user-owned SDK build. No SDK build, launch, project asset or
renderer default changes. The SDK's current generated engine libraries alone
do not contain this fix.

Changing the generated InstancedGeometry material separately from its sources
could leave the old mesh/material/LOD key pointing at a detached packet after
cleanup. VT now resolves live packets through their sources. InstancedNode
rekeys a complete batch before material notifications, keeping buffers and
the scene graph stable. Discover the entire InstancedNode and park before
editing or saving. Incomplete batches and differing per-source VT variants
keep ordinary bindings. Dependency checks memoize compatibility per scan.

Offline :jme3-core:test --tests 'com.jme3.scene.instancing.*' and
:jme3-virtual-texturing:test passed (29 + 54, no skips). Isolated GreenwayForest
checks used local engine class overlays with existing SDK libraries, outside
the editor. The original failure reproduced at updateInstances with 180 stale
packets. Activation and restoration kept all 219 packets on 98 nodes, zero
missing transform buffers. A Vulkan offscreen 280-frame run using the existing
VirtualTexturePreview class switched 217 packets, parked twice, closed and
reopened, with matching source materials and no stale packets. No onscreen SDK
validation. Local diagnostic harness and logs are under build/forest_work.

Fixed-camera 1280x720 Vulkan TiledDeferredGPU, GPU Scene, directional shadows,
VT and OpaqueAndMasked. Of 312 material objects, 62 masked, zero blended.
A sampled depth pass covered 157 opaque and 46 masked draws, all reusing
depth in color. The optional retainedGeometry diagnostic counted 21600
prepared binding checks over 36 frames. Freezing RenderManager time and Tpf
increased full hits from 288 to 5125-5177 with similar median wall times
(about 61-62 ms). A separate probe attributed all 445 prepared submission
builds/frame to changed vertex input, including 346 shadow builds. Disabling
shadows dropped builds to 99 but did not consistently reduce wall time.
Inspect per-view instance input lifetime next. These counts are not GPU costs.
The project SDFGI preview also showed transient work during reactivation.
Do not extrapolate to Windows display performance without roadmap P0.

General Vulkan preparedDraws and retainedGeometry have been opt-in since
132fd9fc5. SceneDepth reuseDepth and reuseDepthInputs default on since
1e594b88b and f86355c12. No running editor JVM was available for flag inspection.

## 2026-12-21 Targeted GI cache recheck

Same engine snapshots 10e6ead3759d and ffe45d28831d, SDK 56ce7c6736ba.
Independent Vulkan startup with the previous camera, scene post effects and
fixed timer matched exactly at frames 60, 190 and 585 for TestScene5 Deferred
and TestSDFGI2 TiledDeferredCPU (6/6 RGB8). See local
build/foliage-ab/cap/recheck/compare.html and compare.csv. The baseline
captures repeated exactly. The optimized repeat changed 508 and 252 pixels
respectively at frame 585 from its earlier run. Cause remains unproven.

Separate diagnostic runs compared live uncached predicates against cached
state for each material-bearing scene geometry every frame through 585,
and checked RayFlux eligibility in the actual GBuffer loop against the old
batch predicate. Zero mismatches for ship (400725 geometry frames, 5850
draws) and courtyard (60840 geometry frames, 14625 draws). This is specific
to these inputs and does not establish determinism for arbitrary histories.
Diagnostics were confined to the ignored build directory.

## 2026-12-21 Material capabilities and GI receiver cache

Engine dev_feature_opt_sdfgi ffe45d28831d, compatible SDK master 56ce7c6736ba
(implementation 1fd6c0becac2). Engine-only change on top of the separate
foliage VT work. No VulkanDrv, shader, SDK or scene changes in this patch.
Comparison baseline is 10e6ead3759d. The two class snapshots have identical
rendering resources for the three test scenes. The optional foliage material
is tested separately.

MaterialDef records typed parameter declarations and TechniqueDef records
GI define mappings during registration. Forward, Deferred, TiledDeferredCPU
and TiledDeferredGPU consume shared flags, including negative cases. The
material resolves receiver switches on first demand and after edits. Draws
without inherited overrides share this state. Override lists track snapshot
identity and relevant parameter revisions. Replacement of the first technique
and removal via the live key set are supported. DeferredBatch reuses the
rejected prefix and first eligible draw when writing the GBuffer.

Per-view sampler budgets, actual volume bindings, sky compatibility, mobility
and streamed maps remain live. Mutable entry sets or foreign map bindings
can bypass notifications and therefore fall back to ordinary value reads.
Read-only getParams traversal keeps the GI cache usable. No SDK build or launch.

301 focused engine tests passed (153 core, 113 plugins, 35 Vulkan retained
material tests). The shared receiver test covers 10,000 draws over 10 passes
with zero repeated parameter/technique name lookups after initialization.
An isolated CPU benchmark of 10,000 custom draw candidates, 100 materials
and 75% acceptance took about 0.39 vs 0.16 ms per scan in both orders.
Thread CPU medians over 13 groups of 200 scans, independent of GPU work.
FoliageDeferredGiAcceptance passed full/half RayFlux and restoration
across all four paths on Vulkan and OpenGL. The OpenGL probe run passed
192 observations with the current foliage VT resources.

Local build/foliage-ab/cap/compare.html and measurements.csv contain the
three scenes and four paths. RTX 5080, Vulkan offscreen 1386 x 614, saved
post effects, fixed 60 Hz simulation, no presentation, no FPS cap.
Each version ran 2,400 timed frames per path in each of three rounds
(before then after, reversed, and alternating 400-frame blocks with 32
resume frames excluded). CPU render segment, GPU timestamps and wall FPS
are separate. The alternating harness had two live processes, with only one
timed process rendering at a time. Whole-frame rates varied substantially.
For instance the same optimized room GPU-tiled run measured 434 and 844 FPS
with GPU medians about 0.77 ms. Do not treat this as a 2x gain.

Courtyard Forward GPU medians were 2.08 vs 3.67 ms in the alternating test.
Isolated single-process ABBA controls (1,799 warmup and 4,800 timed frames
each) measured 478.4, 499.4, 497.4 and 490.6 FPS with GPU medians between
1.890 and 1.897 ms. GPU clock samples were 2812 to 2827 MHz. The slowdown
did not reproduce consistently. Its cause remains unconfirmed.
Room TiledDeferredCPU showed a 21.2% median relative drop across the
three noisy rounds. Separate ABBA replay measured 947.9, 931.4, 989.2
and 1062.6 FPS (1002.0 to 959.4 by total time, -4.2%). GPU medians were
0.791 to 0.794 ms. Excluded another replay overlapping screenshot jobs.
Keep the Windows P0 presentation baseline separate.

Switching paths within one process yielded 63/108 exact RGB8 frame pairs
at path frames 60, 190 and 585. First-path captures are more repeatable.
34/36 fresh-start pairs matched exactly. At 585, courtyard TiledDeferredCPU
differed in 252 pixels (max 2/255) and ship Deferred in 508 (max 11/255).
Paths started independently for visual checks. For room and courtyard
GPU-tiled, the first path of round one already met this condition.
Earlier baseline-only repeat captures also differ. Do not claim bit-exact
output for arbitrary histories or a guaranteed FPS improvement.

## 2026-12-21 Foliage VT and external woodland scene

Engine dev_feature_opt_sdfgi b2d93373c5b0, SDK master 56ce7c6736ba
(unchanged). Include the matched FoliagePBRLighting definition and fragment
shader in the next user-owned SDK build. Older foliage jars can read the
same ordinary DDS materials but do not expose VT slots for foliage.

Forward, GBuffer and SurfaceCapture now opt into the existing PBR virtual
color, normal and metallic-roughness slots. Cutout coverage still uses
the resident mask. TestVirtualTextures accepts -Dmodel=FoliagePBRLighting.
An isolated offscreen check used its fixture with a three-map masked fir,
verified active descriptors, zero failed pages and park restoration on
OpenGL and Vulkan across Forward and TiledDeferredGPU. No SDK build or launch.

The external GreenwayForest scene was generated with 16 model packs.
Validated 72 per-variant SDF and surface pairs, 112 meshes with tangents,
UV2 and LODs. The staged scene rendered on Vulkan TiledDeferredGPU with
84 texture assets in 28 stacks and 924 uploads at frame 120, zero page
failures. The project volume rounds write times, so the transferred DDS
needed ProjectPagePacks.build at destination. All 84 packs reopened with
identical payloads. No full editor, play-mode physics or performance test.

An initial classic InstancedNode version hit a dirty root during VT material
switching in the non-GPU-Scene pipeline. The delivered scene uses shared
meshes and grouped grass patches without InstancedNode. The interaction of
VT material switching with classic instance regrouping remains unresolved.

## 2026-12-20 Foliage receivers, material tools and legacy sky settings

Paired engine dev_feature_opt_sdfgi 10e6ead3759d and SDK master 1fd6c0becac2.
These extend a8e456113939 and be1519b1478a including optional sky matching.
New RayFlux configurations default to unified sky SH. Project snapshots
with sdfgi.enabled and no sdfgi.unifiedSkySH retain separate sky. Explicit
project and scene choices win. No user assets or VulkanDrv files changed.

Material Browser Open targets a project .j3m without assigning it. Ok and
double click still assign. Search properties filters all three material tabs.
The SDK checks Texture2D GiStaticLightmap and Float GiLightmapAtlasInset.
Direct and directional maps require their respective texture parameters.
Custom shaders must implement the atlas sampling. Terrain uses grid UV2
and a full-detail bake proxy. Wind uses the rest mesh for static lightmaps.

Custom RayFlux receivers use the typed ForwardSdfGi or DeferredSdfGi
switches and matching defines. The first eligible custom ID per deferred
batch uses the PBR-compatible half guide. Other IDs can fall back to full
sampling for invalid taps. Built-in receivers skip custom technique checks.
Ray tracing, probe updates and bounce algorithms were unchanged.

137 focused engine tests passed. The offscreen foliage card passed Vulkan
and OpenGL across Forward, Deferred and both tiled paths, with full vs half
within one RGB level and exact restoration. 24 OpenGL probe comparisons
passed. Standalone SDK checks covered search, mock OpenCookie on the EDT,
project and scene settings in English and Chinese, typed custom receivers
without the optional library, native terrain recomposition and undo/redo.
No SDK build or launch. Live editor verification remains with the SDK owner.

Local build/foliage-ab/compare.html covers 83e94bdb3 vs 10e6ead3759d.
Vulkan offscreen RTX 5080, TiledDeferredGPU, 1386 x 614, saved post effects.
Against the first baseline, TestSDFGI, TestSDFGI2 and TestScene5 matched
exactly at frames 60, 190 and 585 in both saved full mode and forced half
mode with unified sky on. Repeat captures are not bit deterministic. At 585
the baseline itself varied in the ship and courtyard. A separate courtyard
repeat differed by at most one level in 151 pixels.

After 2000 warmup frames and 4800 timed frames per run, room and ship FPS
went from 931.6 to 951.8 and 262.0 to 265.4. Courtyard went from 578.7 to
509.9, then 547.7 to 549.8 in reverse order. Combined 562.8 to 529.1 FPS
remains a 6 percent gap despite similar GPU medians (1.506 to 1.501 ms).
A two-process run and a run overlapping the vegetation test were excluded.
Windows presentation and the remaining CPU variance need separate P0 checks.

## 2026-12-20 RayFlux optional sky intensity matching

Engine dev_feature_opt_sdfgi a8e456113939 and SDK master be1519b1478a.
Enable environment light and unified sky SH in RayFlux, then select Match
legacy sky intensity (sdfgi.matchSkyIntensity, default false). The option
retains 25% of primary escape radiance in the joint SH projection. Normalized
receiver sky with the original visibility supplies 75% inside coverage.
Surface hits, emission, specular visibility and outside IBL keep their weights.
Disabled variants compile out both matching operations. A live mode change
invalidates history. Changes to the parent option's default in the working
tree were kept separate from these commits. VulkanDrv was untouched.

113 sdf and 11 receiver tests passed, plus OpenGL and Vulkan roof smoke.
Isolated SDK project and scene smoke passed for English and Chinese, including
the paired revisions. No SDK build or launch. Verify in the user-built editor.
The RayFlux-Matched-Sky.html local report compares Vulkan offscreen captures
with scene post effects. At frame 190 mean absolute RGB differences to separate
sky fell from 8.061 to 1.550 in TestSDFGI2 and 9.477 to 3.042 in TestScene5.
The TestSDFGI sky-only seam darkens relative to ordinary unified sky. Leave
matching off when smooth corners matter more. The disabled path matched 11/12
captures exactly. At frame 585 in the asynchronous courtyard 322 pixels varied
by one level. Eight disabled preprocessor comparisons matched. Six live test
segments gave median GPU render times of 1.561 ms off and 1.556 ms on in
the courtyard. P0 Windows presentation remains unmeasured.

## 2026-12-20 SDK attachment workflow backlog

The [engine backlog](代办.md) tracks future SDK improvements for attaching
AppStates through AppStateManager and Controls to selected Spatials.
Planning only. No implementation or runtime tests in this change.

## 2026-12-20 RayFlux unified sky SH

Engine dev_feature_opt_sdfgi e79129410466 with SDK master 547f8c7fd861.
Project Render or scene WorldSetting > RayFlux > Software Ray Tracing.
Enable environment light and Unified sky SH (sdfgi.unifiedSkySH, default false).
Scene overrides can force either value. A ready diffuse EnvironmentLight with
SH9 and a prefiltered cube supplies directional radiance for confirmed probe
misses. Probe RGB includes these rays and surface transport. Keep sky visibility
for reflections and use ordinary diffuse IBL outside coverage. Missing input
keeps separate sky. Live transitions invalidate probe history and cached
bounces on the next unfrozen update. VulkanDrv and LPV were untouched.

112 plugin sdf tests and OpenGL/Vulkan roof smoke passed. Reproduce with
gradlew :jme3-examples:sdfGiVulkanSmoke -PsdfgiRoof=true "-Psdfgi.unifiedSkySH=true".
Isolated project and scene settings smoke passed in English and Chinese.
No SDK build or launch. Manual editor verification remains with the SDK owner.

Vulkan offscreen, 1386 x 614, original scene exposure and tone mapping.
TestSDFGI.j3o (sky only and sun), TestSDFGI2.j3o and TestScene5.j3o (ship)
matched the pre-change build with the option off in 11/12 sampled frames.
The asynchronous courtyard differed in 147 pixels by at most 2 levels at
frame 585. Baseline repeats differed in 102 pixels. Synchronous far updates
matched at frames 60, 190 and 585. After on then off in the sky-only room,
frame 1800 differed by 0.420 RGB levels on average, max 4. With automatic
exposure and TAA disabled it matched at 930, 1300 and 1800. Do not reset
unrelated post effects. Inspect brighter ship shadows and courtyard tint
before considering a default change. GPU render median delta was -0.0041
to +0.0029 ms across the four runs. P0 Windows presentation remains unmeasured.
Local interactive review artifact RayFlux-Unified-SH.html has 19 comparisons.

## 2026-12-20 Scene Composer instance transforms

SDK master e3e02c834d29 with engine dev_feature_opt_sdfgi 0eb0b13ab61f.
Only SDK code changed. Composer drags arrive after the early physics flush.
Flush pending edits again before scene controls, and consume Minie's pending
world pose on a detached node for offline or static parented world-space
bodies. This avoids rewriting child offsets under rotation and nonuniform
scale. Simulated dynamic bodies still drive their spatials. Scaling a group
keeps each child's authored local scale and scales offsets about the pivot.

Targeted javac and native Minie InstanceBatchPhysicsSmoke and EditorPhysicsSmoke
passed, including INSTANCE and CLUSTERED edits, static preview, undo and redo.
An isolated 1,000-frame check regrouped Box and Box Copy Copy from the
ungrouped TestInstance1.j3o in memory. All three tool markers followed the
pivot, local transforms stayed unchanged through J3O reload and its first
logical update. No scene file was written. Existing saved drift is not
automatically reversed. Live mouse dragging remains to check after the
user's SDK build. No SDK build, installation or launch was performed.

## 2026-12-20 RayFlux sky-only diagnostics

Engine implementation 0eb0b13ab61f and SDK implementation dc589bddf8b8.
No rendering changes. In an isolated Vulkan TiledDeferredGPU replay of
TestSDFGI.j3o with SSGI, directional light and bounce occlusion off, switching
IBL scheduling produced identical pixels. Using only the voxel visibility
shader from before 72c1f2a18 raised the top seam's darkest sampled row
from 26.2 to 76.9 in the green channel, with brighter edges. The right wall
contrast barely changed. Historical shader comparisons used the current
engine and scene post-processing, not complete historical engine builds.

Pending review before implementation. Check sky and bounce weights separately.
Retest sunlit white box, TestSDFGI2, spacecraft and thin-wall leakage before
accepting a change. The roadmap's async compute notes are planning only.

## 2026-12-20 SDK material preview readback and viewer resume

SDK master dc589bddf8b8, compatible with engine dev_feature_opt_sdfgi
b8b79f821c4b and the following foliage revision 0eb0b13ab61f. No runtime
engine or VulkanDrv changes. The SDK thumbnail processor now reads its RGBA8
attachment as RGBA8 and converts to Swing ABGR without changing row order.
The shader graph preview copy binds the built-in fallback to an unassigned
texture mapped to the same node input. Explicit textures win. J3M preview
retains unrelated cached assets. Closed or superseded requests are skipped,
with cleanup after readback even on failure. Empty definition searches restore
the current choice instead of treating the assets directory as a definition.

Targeted javac and isolated MaterialReadbackSmoke passed on native Vulkan
and OpenGL with the real SDK processor, Swing icon delivery, resize, PBR,
cancellation and cache checks. Fragment output showed green fallback and
red explicit texture without writing to the source material. With project
assets and -Dpreview.definition=MatDefs/TestMatDef.j3md -Dpreview.expected=-1
both backends produced identical 100x100 white sphere PNGs. The original
Vulkan BGRA8 exception was reproduced. Testing only the RGBA fix first gave
a black sphere on Vulkan because the sampled ColorMap was unset. FlatLaf
definition search (window placed off desktop) and OpenGL preview DPI at
1/1.25/1.5/2 passed. The older DPI test bypassed SDK image readback.

Isolated Vulkan AWT TiledDeferredGPU with the fir tree and generated material
measured about 521 ms first reload and 1392 ms first preview render including
synchronization, then 1.2 and 6.1 ms warm. Presentation acknowledgments took
6-11 ms from showing the panel AFTER preview work. These are wall times,
not GPU timings or full editor close latencies. The multi-second blank
interval in the video was not reproduced in isolation. In-flight rendering
can still finish. No SDK build or launch. Pending full user-built SDK check
of editor close during cold preview, tab activation, render queue and AWT
first paint. Keep the P0 Windows presentation baseline separate.

## 2026-12-20 Foliage PBR direct light compatibility

Engine dev_feature_opt_sdfgi 0eb0b13ab61f, compatible SDK master
8946b3196bb8 (unchanged). Keep jme3-foliage-materials paired with core
in the next user-managed SDK build. No new J3M parameter is required.
The foliage forward pass now supplies the packed source size from
g_ShadowIndices[i / 3].w to the shared direct light helper, including
the overload with baked diffuse weight.

An isolated Vulkan preview of an existing fir J3M reproduced the missing
overload before the fix. With the fix the same material produced visible
output on Forward, Deferred, TiledDeferredCPU and TiledDeferredGPU on both
OpenGL and Vulkan. The module's four tests and all eleven checks in
tools/verify-foliage.ps1 passed. TestFoliageMaterials verified 18 auxiliary
techniques and four paths per backend with a nonzero sun angle. Run
gradlew :jme3-examples:foliageVulkanSmoke for the Vulkan regression.
No SDK build or editor launch. External glTF repairs were checked separately
and do not update project J3O copies.

## 2026-12-20 Properties divider follow-up

SDK master d68f6598bf1f, compatible with engine dev_feature_opt_sdfgi
955e2968340d and the subsequent b8b79f821c4b. No engine implementation change.
The previous layout test used a placeholder instead of the NetBeans property
sheet. Its description separator resized only the help area. When embedding
Model Detail the SDK now hides that area on this sheet using the public API,
leaving the continuous outer split with a centered visible grip. The native
property popup can restore the description. No preference is written by this
change. Divider position is retained across model card changes within the dock.

Targeted javac and isolated ModelDetailScrollSmoke using the actual NbSheet
and a populated PropertySheet. The old code failed with two dividers. The
updated test dispatched mouse events to the component under the grip, checked
live movement 190 pixels down and 250 up, model card restoration, and all
240 layout combinations at FlatLaf 100% and 150%. Both runs passed. No full
SDK build or launch, OS mouse automation or persistence across restarts.

## 2026-12-20 RayFlux history through sunset and local light edits

Engine dev_feature_opt_sdfgi b8b79f821c4b pairs with SDK master 7a7264a2ea33.
No SDK build or launch. No shader, pass, buffer or VulkanDrv changes.

- The old 10% relative SH cut repeatedly rejected probe pairs as sky energy
  approached zero. Account for diffuse energy of the linked sun, including
  delayed SH. Age history by the largest normalized squared change using
  ray density, spot cone, grid spacing, range and energy. These are reuse
  heuristics. Rapid or discontinuous changes can still reject old samples.
- All 58 selected SdfGi/SDFGI plugin tests passed. Vulkan TiledDeferredGPU
  TestSDFGI.j3o, procedural sky and saved TAA, SSGI and both lobes off in
  memory. Verified no executed SSGI passes. Camera (0.4459,4.6586,-7.5988)
  facing (-0.0387,-0.0688,0.9969), FOV 45. Fixed 256 probes x 64 rays.
- Compared with bffc8c48c at 768x368, rotating the saved sun toward the
  horizon by 0.37 rad over 88 frames. With one and four cached bounces,
  false cuts went from 16 to 0 each. Mean absolute second temporal RGB
  difference on the tall box went from 3.012 to 0.499 and 5.395 to 0.326
  respectively (8-bit sRGB, x 164..182 and y 91..117 at 384x184). Faster
  0.76 rad / 52 frames from offset -0.26 rad, one bounce, 13 to 0 cuts.
  Separate out-and-back checks of version changes, diagonal axis 29 to 0
  and simultaneous point/spot edits 191 to 0. These last two measured
  history classification only. Physical sky and live editor remain untested.
- RTX 5080, Vulkan 1080p offscreen, 0.56 rad across the horizon and back,
  GPU timestamps with target 16 ms, confirmed 256 probes. Separate process
  runs varied substantially (e.g. new 3-bounce 547 vs 884 FPS). Additional
  same-JVM diagnostic alternated the old and new classification functions
  in the updated processor. Discarded 64 phases and first 30 of each 132
  frames. Median of 8 rotating phase FPS, 1/2/3/4 bounces old 908/905/893/908,
  new 894/898/884/914. Mean intervals old 1.199/1.128/1.193/1.232 ms, new
  1.140/1.126/1.225/1.098 ms. Mean phase medians for field GPU updates
  old 0.0674/0.0786/0.0811/0.0800 ms, new 0.0661/0.0794/0.0803/0.0803 ms.
  No readback for FPS. Submission and GPU backpressure affect these timings.
  Windows P0 presentation baseline still needs independent measurement.

## 2026-12-20 Properties live drags and Model Detail layout

SDK master 7a7264a2ea33 pairs with engine dev_feature_opt_sdfgi 955e2968340d.
No engine code change. Local Translation, Rotation and Scale drag previews
coalesce pending values on the scene queue. Release commits one undo step.
Esc, returning to the starting value and row removal cancel the preview.
Model Detail uses one width-tracked scroll area for title, selected tab,
actions and status in the lower Properties split. Bake/Regenerate UV2 and
Cancel stack when the row is too narrow. Long labels may still ellipsize.

Targeted javac and isolated diagnostics passed. TransformDragSmoke used
Swing events and an isolated SceneApplication queue on native offscreen
OpenGL and Vulkan. All three transforms changed pixels before release.
Checked coalescing, one edit and dirty event, undo/redo and cancellation.
The fixture bypasses SDK startup using Unsafe and reflective field setup,
which warn on JDK 27. TransformRowsSmoke and PhysicsPanelLayoutSmoke passed.
ModelDetailScrollSmoke exercised the actual split in a test TopComponent
at widths 220/280/380/640 and heights 96/120/250/460/800, all six tabs,
FlatLaf 100% and 150%. All 240 combinations passed including scrolling,
button reachability and tab sizing. No SDK build or launch. Full docked
interaction in a user-built SDK is still unverified.

## 2026-12-20 Physics preview and editor batching

SDK master 87614dde5371 pairs with engine dev_feature_opt_sdfgi 955e2968340d.
No engine code change. Scene Explorer and the viewport use the same action.
On the scene thread, prepareSceneBatch checks all groups without touching
the preview. First sceneRedo resets Play or Pause synchronously before
building any outputs. Undo and redo stop a restarted preview as well.
Cancel and rejected plans leave simulation intact. Unexpected runtime errors
after the reset do not resume the old simulation. Detached imports do not
reset editor physics.

Batch accepts static collisions and rejects dynamic and kinematic bodies.
Instance and ClusteredInstanceNode keep individual bodies. English and
Chinese warnings identify the object and failed check or an example
mismatching pair. Automatic instance searches still skip unmatched sources.

Isolated InstanceBatchPhysicsSmoke passed all three modes in Play and Pause,
including pose and velocity restoration, invalid later groups, collision
transfer, rejection messages, undo and redo. InstanceSceneEditSmoke,
InstanceEditingSmoke with Bullet, EditorPhysicsSmoke, InstanceImportSmoke
and OpenGL/Vulkan InstanceViewerSmoke passed. JVM direct buffer release
warnings persisted. No SDK build or launch. Actual popup layout and toolbar
interaction in the full editor remain unverified.

## 2026-12-20 RayFlux moving light and cached bounces

Engine dev_feature_opt_sdfgi 955e2968340d pairs with SDK master efaef82a4c09.
No SDK or VulkanDrv changes. The SDK was neither built nor launched.

- Continuous directional edits advance probe history by 1 to 3 revisions
  using the largest direction chord. A cut advances by 17. Cache records
  reuse placement.w for the light revision and fade after four steps,
  expiring at sixteen. Cuts still invalidate the entire cache. Higher orders
  need successive updates and can lag during a fast turn.
- During motion and the next eight frames, refresh the visible fine corners
  of a small bounded scene together when they fit the priority budget.
  Otherwise keep the previous near-probe priority. The three settling
  visits ramp history down to handle duplicate input poses. No new passes,
  buffers or ray budget. Explicit uniform cycles keep their ordering.
- 54 SdfGi/SDFGI plugin tests passed, including coverage from outside a room,
  small budgets, and directional edits vs cuts.
- Local isolated TestSDFGI.j3o replay used Vulkan TiledDeferredGPU, FOV 45,
  camera (-0.1691, 3.6639, -7.3226), direction (-0.0232, 0.0142, 0.9996).
  Enabled SDFGI and disabled SSGI including diffuse and specular in memory.
  Verified the executed graph had no SSGI passes. Kept saved TAA, contact
  shadows and exposure. Three cascades, pitch 2, voxel visibility, 256
  probes x 64 rays, feedback 1, cached bounces. Baseline c4ac3286b.
- For visual checks, turn the sun 1.95 radians about Y over 96 frames,
  then hold. At 768x368 sample every other pixel. Mean absolute second
  temporal difference in the upper back wall (8-bit sRGB, x 146..223,
  y 55..77 at 384x184) for 1/2/3/4 bounces went from
  1.987/2.104/2.236/2.313 to 0.934/0.712/0.632/0.602. This includes
  legitimate lighting changes and is a local stability proxy only.
  Four bounces with rotation every other frame over 64 frames dropped
  from 19.466 to 0.683 in that region. A single 1.95 rad cut matched
  all 133 sampled frames exactly. OpenGL Forward also completed a
  four-bounce uncached smoke run without image comparison.
- RTX 5080 offscreen 1920x1080, uncapped, no image readback. Fixed 60 Hz
  simulation, 500 initial frames then discard the first 32 phases. Each
  216-frame phase drops 30 frames. Sweep 1/2/3/4/4/3/2/1 bounces, each
  holding, rotating 1.95 rad, holding and reversing. Two runs in opposite
  build order, 1,488 measured frames per setting per motion state per build.
  Rotating FPS old 805/819/835/825, new 825/817/815/827. Fixed FPS old
  920/935/936/934, new 922/928/909/929. Moving four-bounce mean interval
  1.212 to 1.210 ms, average phase p95 1.737 to 1.750 ms. Three bounces
  lost 2.4% throughput in motion. Allow for run-to-run variation.
- Separate asynchronous update timestamps with gpuTargetMs 16, verified
  256 probes throughout the measured windows. Mean phase medians during
  motion, old 0.0657/0.0726/0.0729/0.0715 ms and new
  0.0670/0.0815/0.0801/0.0798 ms. These time the field update, not all
  lighting or presentation. Offscreen FPS includes engine submission and
  GPU backpressure. The Windows P0 presentation baseline and live SDK
  drag behavior remain unmeasured. Do not extrapolate to large scenes.

## 2026-12-20 Instance motion capture, inspector selection and RayFlux defaults

Engine dev_feature_opt_sdfgi 49cb877b04e3 pairs with SDK master efaef82a4c09.
Motion fix 158926f74e37 and list selection 2ded6c812c1d are included.

- TemporalScene skips non-drawn grouped sources and generated InstancedGeometry
  during CPU pose capture. GPU Scene still registers native packet history.
  Legacy draws without previous instance transforms do not supply velocity.
  Standalone misuse of UseInstancing still fails validation.
- Clicking Instance List rows publishes the actual source objects to the viewer
  and explorer. The active row leads Ctrl selections. Table refreshes suppress
  feedback and a scene change cancels pending row events.
- RayFlux near surface cards default off for new settings and absent keys.
  Existing explicit choices and CPU far cards are unchanged.

Reproduced the Box exception before the fix with TestInstance1.j3o on Vulkan.
Isolated offscreen runs using the SDK edits passed Instance, Clustered and
Batch with undo and redo on TiledDeferredGPU and Forward with temporal active.
The original boxes have controls and used the legacy instance path. Removing
controls in memory confirmed GPU Scene ownership for both instance modes.
The source asset was unchanged. The diagnostic JVM logged direct buffer
cleanup warnings. No long-run memory or motion quality measurement was made.

Engine tests passed for temporal, GPU Scene and instancing (61) and the SDF
plugin (106). Examples compiled. Targeted SDK javac and isolated
InstanceListSelectionSmoke, Vulkan InstanceViewerSmoke and English/Chinese
project and scene settings checks passed. The list event test and outline
pixel test ran separately. The user owns SDK builds. No SDK build or launch
was performed. Full editor focus and gizmo interaction remain unverified.

## 2026-12-20 Asset Browser model import time

Engine dev_feature_opt_sdfgi d4b367d89e6b pairs with SDK master 0b574feab614.
LodGenerator indexes exact positions and maintains collapse order with a stable
tie breaker. Isolated staged imports with source materials and UV2 or LOD work
on multicore machines can encode DDS alongside mesh preparation. Only the
detached sampler bindings go to the encoder. It stops before capture, physics,
publication or staging cleanup. Direct project conversion stays sequential.
No changes to import defaults, native codecs or texture quality.

Isolated Windows x64 conversion with separate fresh copies of dead_tree_trunk_4k
(101802 triangles and three 4K JPEGs) and the SDK render component measured
109.255 s before and 59.005 s after, one run each. Included UV2, five LODs,
SDF, surface bake and mesh collision. Excludes loading, dialogs, save/reload,
publication and thumbnails. Reloaded the J3Os and verified identical SHA-256
for the model and all three DDS files between runs. Without surface/physics,
90.850 s became 52.453 s. DDS encoding and xatlas remain expensive. Concurrent
work can increase peak memory. No historical release regression attribution.

Four engine LodGeneratorTest cases passed. Isolated ModelConversionSmoke,
InstanceImportSmoke, ExternalAssetImportSmoke and ModelTextureMappingSmoke
passed. The latter passed three consecutive runs including failure propagation
and cancellation after giving the standalone NetBeans interceptor a temp user
directory. Isolated render logs include unrelated missing NetBeans action
resources. Local logs are in engine build/tree-import. No full SDK build or
launch. Verify interactive drag-to-publish time in the user-built SDK.

## 2026-12-20 RayFlux local mesh fallback and SDK transform rows

Engine dev_feature_opt_sdfgi a65c4c589367 pairs with SDK master aa71d9abee82.
Use matching jme3-plugins code and shader resources. RayFlux uses Off or
Software Ray Tracing in project and scene settings. Existing sdfgi keys,
explicit overrides and the opt-in enable flag are preserved. New defaults
include spacing 2, finest cell 0.5, distance and visibility 128 with 64 to
128 propagation, GPU near, near cards, voxel visibility, async CPU far,
and one bounce with caching selected. Hardware tracing remains future work.

Near cards used to select only baked sources, leaving a Spawn-only scene
waiting for geometry. Local GPU near now uses supported rigid opaque meshes
where card coverage is absent. A mixed field tags baked hits for card sampling.
Fully baked scenes retain the compact field. No baked sources means dormant
CPU far updates without editing settings. Explicit streaming proxies with
near cards still require baked data. Mixed fields store extra mesh attributes.
No performance or full convergence comparison was run.

Offline examples compilation and 106 sdf tests passed. Isolated TestInstance1
with its saved settings went from no binding in lit and four debug modes to
four meshes and zero cards on Vulkan tiled deferred. OpenGL Forward also
bound all five views. TestSDFGI with an added mesh used 24 cards plus mesh
and returned to cards after removal. TestSDFGI2 exercised the baked path.
English and Chinese project/scene settings checks, render properties, scene
layout, scene preview and isolated AWT OpenGL/Vulkan preview checks passed.

The approved transform mockup is implemented for local Spatial properties.
Header toggles each row, arrows step, drag commits once on release, and the
clipboard accepts three numbers with optional brackets. Native editors remain
for unsupported rows. Isolated TransformRowsSmoke passed including narrow
layout, rotation and vector paste. Verify live selection and undo in the
user-built SDK. No SDK build or launch, project changes or scene writes.

## 2026-12-20 Deferred SSGI texture access and reconstruction

Engine dev_feature_opt_sdfgi c6dacae3b9b6 pairs with SDK master b3d5bde6cd47.
Reload jme3-core shader resources. No SDK build, shader switches, quality
setting changes, added passes or history buffers. The 16 diffuse samples issue
depth reads in groups of four. Full/half reconstruction uses constant bounds,
masks invalid neighbors after independent loads and reuses four SSR hits.
Lighting includes both reconstructions, outside the SSGI profiler subtree.

Local build/ssgi-fast/GiPerf.java compared 2162fd279c4f and the new shaders
on RTX 5080, offscreen TiledDeferredGPU with isolated HDR FPP, SDFGI and fog
off, SSGI radius 5, intensity 3, half resolution, three denoise passes, SSR
and temporal on. TestSDFGI2.j3o Vulkan 2560x1440 at (-5.4531,2.7938,-1.4926)
toward (.7505,-.042,.6595), FOV 45, near .01, far 500. Old/new then new/old,
averaged seven non-overlapping 100-frame profiler windows per version after
discarding the first 100 in each run. GPU sum 3.200 to 2.981 ms, SSGI 1.123
to 1.095 ms, Lighting 1.150 to .963 ms. CPU profiler sum 2.794 to 2.706 ms.
A second view's GPU sum went from 3.249 to 2.979 ms on Vulkan and 3.080
to 2.943 ms on GL. Results include profiler overhead. No Windows presentation
measurement or full game FPS claim. Check other GPUs before extrapolating.

Static, pan and settled sRGB PNG comparisons including the Vulkan 1281x721
TestSDFGI.j3o box had at most one code value delta per channel. GL second
view matched exactly. TestScreenGi passed on Vulkan and OpenGL compute and
fragment fallback and Vulkan mixed and Forward. No Forward shader changes.

## 2026-12-20 Detailed profiler row hover

Engine dev_feature_opt_sdfgi 758476bbe5be pairs with SDK master b3d5bde6cd47.
No SDK, timing collection, rendering pipeline or shader changes.

DetailedProfilerState highlights one visible timing or metric row across the
panel. Only dim gray timings turn white on hover. The visible slot list is
rebuilt during layout. Cursor lookup runs once per update and reuses one
background quad. Moving off the list, hiding the cursor or disabling the
overlay clears the highlight. TestFrameGraph --profile enables drag to rotate
so the cursor can move freely. F6 still toggles the panel.

Passed five DetailedProfilerTest cases via isolated JDK 25 compilation and
JUnitCore. The offscreen TestFrameGraph check on Windows OpenGL 4.3 RTX 5080
compared hovered and unhovered frames. The differences were confined to the
640 x 12 RenderFrame and GBuffer rows respectively. Local captures are in
build/profiler-hover. No Vulkan or interactive window verification this run.

## 2026-12-20 Horizon AO sampling and fog order

Engine dev_feature_opt_sdfgi c7559715166b pairs with SDK master b3d5bde6cd47.
Update jme3-core and jme3-effects together, including the Cinematic materials.
SDK 3DViewer uses HorizonAOFilter. The older SSAOFilter is unchanged. No SDK
build or launch, VulkanDrv change, GI change or project asset edit.

At even widths the half-size UV lay on a depth texel boundary. Independent
rounding could collapse a normal derivative. Use one deterministic pixel per
axis and whole-texel neighbors, including one-sided border differences. Same
8x4 half-size search and two bilateral passes. When fog has a ready scene
target, FPP moves the first eligible surface blend before fog and transparency.
It reuses the fog target with destination multiplication, no color copy or
additional draw. Show-only and no-fog paths retain post-chain ordering.

Passed 56 offline engine tests (FPP, FrameGraph, fog capabilities and upscaling).
Ran TestCinematicPostProcessing with -Dcinematic.verify=true on OpenGL Forward
(1x and 4x MSAA) and Vulkan Forward and TiledDeferredGPU. Checked alpha, fog
ordering, diagnostic bypass, restoration and a sloped horizontal depth step.
Vulkan Forward with the old HorizonAO.frag failed the wide-column check
(0.556 to 1.000). Patched range 0.556 to 0.583.

Local build/aocheck replay used TestSDFGI2.j3o, Vulkan TiledDeferredGPU
1664x696, 45 degrees, near .01, far 500, (-5.4531,2.7938,-1.4926) toward
(.7505,-.0420,.6595), AO radius 1, intensity 1.5 and bias .1. Reproduced
the right-side stripes with c362532b30e9 and verified clean arches after.
At fog density 2 the largest 8-bit sRGB channel difference against intensity
zero dropped from 37 to 1. Neutral reference captures matched across builds.
Also smoke-tested Vulkan Forward 1665x697 and deferred with TAA and SSGI.

Offscreen whole-frame wall intervals in ms (160 warmup, 1640 measured,
baseline / patched / patched / baseline) were 2.147 / 1.734 / 1.474 / 1.493
at fog density .2 and 1.527 / 1.076 / 1.064 / 1.025 without fog. These runs
include CPU submission and GPU back-pressure. The spread precludes a speedup
claim. P0 separate GPU timing and Windows presentation measurements remain open.

## 2026-12-20 SDFGI moving light stability

Engine dev_feature_opt_sdfgi c180f8e93a9b pairs with SDK master b3d5bde6cd47.
Deploy the plugin Java and Update.j3md/Update.comp together. No SDK build,
driver, project asset or probe volume edits. See docs/SDFGI.md for automatic
pairing, near scheduling, cut rejection and page streaming behavior. A small
temporal lag remains possible. Cached higher orders still invalidate on changes.

Passed 52 offline jme3-plugins SdfGi* tests. Vulkan Forward with moments and
cached bounces passed a render smoke test only. Local build/sunflicker
diagnostics used TestSDFGI2.j3o, camera (9.2092,1.9078,3.9473) facing
(-0.4783,0.0093,-0.8781), 45 degrees, Vulkan TiledDeferredGPU, saved FPP,
voxel visibility, intensity 3, 256 probes x 64 rays. Simulated -0.32 rad
Z rotation in 112 frames. At 864x354 mean absolute second difference of
8-bit sRGB green on the upper arch (x 61-84%, y 5-20% from top) fell from
1.304 to 0.333 after warmup and 1.253 to 0.433 during card loading. This
proxy includes actual illumination changes. Timing separately used 1600x656,
400-frame phases, 30-frame exclusions and moving phases 3/5/7. Wall intervals
averaged 2.30 ms baseline and 2.18 ms patched. No speedup claim. This includes
CPU submission and GPU back-pressure. P0 separate GPU and Windows presentation
measurements remain open. After the timing run the uniform-cycle timer and
small sky intensity change handling received unit coverage and Forward smoke.
Local Godot 4.1.0 dev comparison used sdfgi_integrate.glsl history_index.

## 2026-12-19 Linked sun sky lighting

Engine dev_feature_opt_sdfgi 2ba988402ebb pairs with SDK master b3d5bde6cd47.
No SDK build or changes, no driver edits. Linked procedural and physical suns
use sky-only compute SH (1024 directions, 144-byte async snapshot) and two
persistent GGX slots, with one mip per update and full filtering after motion.
Small steps may coalesce for up to 8 ms. Reflections trail motion by several
updates. The settled runtime result remains transient. On reload the dirty
control recaptures. Explicit requestRebake() while stopped restores a savable
capture. -Djme.sky.liveIbl=false restores the old scheduler. Manual suns,
texture sources and unsupported compute paths keep the existing baker.
Vulkan can now select physical LUTs via the GLSL profile and FP16 capabilities.
Solar motion alone reuses aerial transmittance.

Passed offline core sky, GI sky and environment lifecycle tests, plus
jme3test.environment.TestSkyModels --live-ibl --verify (Vulkan) and --verify
(GL 3.3). Local build/sunrotate diagnostics replayed TestSDFGI2.j3o with
SDFGI off, directional shadows on, Vulkan TiledDeferredGPU at 1600x900.
Tilted-axis 0.64 rad in 600 frames, alternating stationary/moving, excluding
first two phases and first 30 frames per phase, three cycles. Measured wall
throughput 324.3/321.3 fps procedural and 322.5/312.3 physical.
Short 96-frame procedural rotation A/B gave 6.5 fps synchronous and 191.4
live before sustained warmup. Before final tuning, warmed 96-frame turns cost
17 fps on the procedural sky. After adjusting the coalescing threshold to
half a face-center texel (capped at 0.008 rad), the 96-frame motion tests
gave 328.2/323.2 procedural and 322.2/312.6 physical (32 alternating phases,
discard first 12 phases and first 30 frames each, 10 cycles per sky).
Only this last fast-turn test and Vulkan live smoke were rerun after tuning.
Includes submission and GPU back-pressure. No separate GPU timings or window
presentation. P0 Windows presentation and SDK wall FPS remain unverified.
At 1100x464, comparing settled frame 256 with forced full bake frame 384 in
the same run gave mean absolute RGB channel errors 0.032 and 1.11 out of 255
for procedural and physical (max 1 and 4). Across runs the old physical path
marked the light unready during motion and differed by 3.85 on average at
frame 192. Do not assume identical post history or pixel-exact matching.

## 2026-12-19 Existing DDS normal conversion and VT

Engine dev_feature_opt_sdfgi eb810da9cf22 pairs with SDK master a898c48731d0.
Select one or more SDK DXT5 normal DDS files in Asset Browser or Project Assets.
Convert to Toksvig / Normal Variance Mipmaps checks open 3D, material, image
and scene editors and model previews. Close them and choose Check again.
Cancel before confirmation writes nothing. No forced editor closure.
Worker preserves BC3 level zero, skips occupied alpha and already tagged chains,
updates managed hashes and replaces existing .dds.vt using project settings.
Publication and recovery are per file. No new VT for loose unpaged DDS.
VT catalog, coarse preview and material variants now retain JNV1 semantics.

Isolated javac and NormalDdsConversionSmoke passed with synthetic viewer lists,
multi-selection, logical key resolution, pack preview, alpha rejection, repeat
conversion and a failed VT build preserving old files. SDK build and interactive
window checks remain with the user. No production assets converted.

## 2026-12-19 Temporal stability and specular filtering

Engine dev_feature_opt_sdfgi e5f8421719b6 pairs with SDK master 16452e484b71.
Refresh engine classes and shader resources together. SDK build stays with the user.

FSR2 GL/Vulkan now uses six dispatches. Motion sanitization and reactivity are
integrated into the consumers. Invalid motion reacts at the center, custom masks
retain neighborhood processing. SPD resets its own counter. Static accumulation
is boosted and depth rejection relaxed at low motion. Native TAA reuses the
neighborhood for reconstruction, uses R32F depth and defaults to HDR weighting.
PBR uses shared filtered roughness and optional JNV1 normals. Directional angle
and point/spot radius broaden direct highlights only. Temporal SSR limits peaks.

Isolated tests passed: TestFsr2Backend GL/Vulkan including masks and invalid
motion, TestTemporalAA --verify and --verify-stability GL, TestScreenGi
Forward/mixed/deferred on both backends including -Dssgi.normalVariance=true.
TestScene5 Vulkan 1100x464 replay, FSR2 66.7%, green 8-bit consecutive frame
mean absolute delta, 9 static canopy frames 3.18 to 0.64, after pan frames
95-108 3.28 to 0.71. Native TAA fern 1.98 to 1.93, residual shimmer remains.
1080p GL simple scene GPU timer final warm p50 FSR2 on 0.655 to 0.598 ms,
off ~0.146 ms. No Windows presentation or SDK FPS result. Check camera motion,
animated foliage and disocclusion trails on production assets next.

## 2026-12-19 Forward diffuse GI parity

Engine dev_feature_opt_sdfgi cf07e59a98ee with SDK master f59764c39445.
Refresh engine classes and resources including ScreenDiffuseKernel.glsllib.

- Forward now checks emitter facing using reconstructed depth normals.
  Both paths share gain, facing, stride and kernel weight functions.
  Forward history retains pre-denoise samples. With temporal and spatial
  filters active, one more scaled RGBA16F buffer holds filtered lighting.
  Forward uses slope-guided rejection and a dense first kernel. Thin edges,
  moving objects and normal maps can still differ from deferred.
- Isolated Vulkan TestSDFGI.j3o saved FPP, 1100x464, camera
  (0.3203,3.1798,-5.6436) direction (-0.0437,-0.0347,0.9984), half size,
  radius 3, gain 3, three passes, temporal on, SSR off. Mean absolute
  display RGB difference to tiled deferred in [325,770)x[45,395) fell
  from 13.11 to 1.46 (0..255), pan 12.46 to 1.90, settled 12.86 to 1.40.
  Back box [455,535)x[160,350) 52.18 to 2.11. Deferred reference region
  unchanged. One pass temporal off 1.23 static. Captures and harnesses in
  build/boxcheck/{oldF,resolveF,kernelD,p1F,p1D}. Targeted Java 11 compile
  and TestScreenGi GL/Vulkan Forward, mixed and deferred passed. No SDK
  build, live presentation or GPU timing.

## 2026-12-19 Forward diffuse and deferred edge bands

Engine dev_feature_opt_sdfgi d49bb268b790 with SDK master f59764c39445.
Refresh both classes and shader resources including Post/ForwardDiffuse.

- Forward visible draws request a raster diffuse gather from scene history
  with depth-derived normals, optional temporal reuse and 0..8 guided passes.
  Material draws reproject the last completed result. Watch moving occluders
  and thin surfaces. Forward SSR remains in-material. FilterGraphContext
  declares fullscreen texture reads and framebuffer writes explicitly for
  mixed paths recycling compute targets. No driver edits.
- Half resolution defaults on for diffuse and deferred SSR. Switch via
  setHalfResolution on the render thread. Deferred denoising staggers
  bounded strides instead of repeating silhouettes at 3, 6 and 12 texels.
- Targeted Java 11 build and TestScreenGi passed Forward, mixed and tiled
  on Vulkan and OpenGL including toggles, full size and restoration. Vulkan
  TestSDFGI.j3o saved chain at (-0.1691,3.6639,-7.3226), radius 5, gain 3,
  three passes, 1650x698. Mean green by column across y=240..445 showed
  a 203.1 to 207.4 reversal near x=946..952, now monotone across x=937..973.
  Compare build/boxcheck/{savedBase,stagger}/v1.png and Forward raw
  {before,forwardFinal}/v1.png. Also replayed full-size fragment with
  eight passes. No live SDK or GPU timing. High gain can still show noise.

## 2026-12-19 SDFGI diffuse sky hue

Engine dev_feature_opt_sdfgi 397703badfd6 with SDK master b338448bcfdc.
Refresh Common/ShaderLib/GI/SdfGi.glsllib. No SDK build or scene writes.

- Retain bent sky directions and luminance normalization. Remove the
  extra first-order SH gain for concentrated openings. This keeps the
  sky cosine-filtered in both Forward and deferred shading.
- Isolated Vulkan TestSDFGI2.j3o replay with saved filters, 1100x464,
  110 frames per view. Floor camera (-8.1339,2.0408,-0.7045) looking
  (0.8520,-0.5227,0.0281). TiledDeferredGPU 80x80 sRGB mean B/G at
  top-left (470,40) dropped from 1.563 to 1.238, (450,285) from 1.438
  to 1.233. Gallery (190,110) 1.314 to 1.211, arch (660,180) 1.156
  unchanged. Forward also captured all three views after the fix.
  Local captures under build/skycheck. Exposure differs from editor
  screenshots. No exact match to the baked volume is assumed.

## 2026-12-19 Deferred screen GI compute and history

Engine dev_feature_opt_sdfgi 310c6b9747e9 with SDK master b338448bcfdc.
Replace classes and shader resources together. SDK builds remain user-owned.

- Compute-capable GLSL 430 backends default to 8x8 compute for half-size
  diffuse gather, denoise and SSR trace. Independent of Hi-Z. FrameGraph
  declares storage image writes and sampled reads. Force raster with
  -Djme.ssgi.fragment=true. Full-size Lighting and Forward remain raster.
- Temporal diffuse and reflections default on for single-batch deferred.
  Four depth-tested history taps at the half-size sample locations, motion
  rejection with existing velocity if available. No new velocity pass.
  Two half-size RGBA16F buffers per active temporal lobe. Disable to release.
- Targeted Java 11 compile and TestScreenGi GL/Vulkan passed. 321x181
  Hi-Z off, all eight RGBA readback hashes matched compute vs fragment
  within each backend. Vulkan TestSDFGI.j3o with TAA replayed. Large radius
  can retain visible mottling. Check fast moving objects and disocclusions.
- Vulkan box pan, 73440 floor samples, absolute R-G change >=10 from
  2590 to 1555 with temporal SSR. Mean absolute diffuse delta 0.0574 to
  0.0480 with one denoise pass. RTX 5080 GL 1080p offscreen median GPU ms
  for SSR without Hi-Z 0.290 raster vs 0.287 compute, with compute Hi-Z
  0.330 vs 0.314. Separate CPU and Windows presentation. Logs build/ssr-fix.

## 2026-12-19 Screen reflections, Forward and filter gates

Engine dev_feature_opt_sdfgi 30e6a9c3e10b pairs with SDK master 185bec2ec9b7.
Reload matching classes and shaders. SDK builds remain user-owned.

- Deferred SSR traces at half resolution, clips march length, refines hits,
  checks facing and footprint, filters rough hits and resolves in Lighting.
  Optional temporal reflections use two half-size targets in single-batch
  views. Hi-Z stays optional. Diffuse denoise passes 0..3 default to 1.
- Standard Forward Lighting and PBR materials including fallback draws
  sample previous color/depth directly. Contact-only Forward requests a
  linear depth capture on demand. Allow warm-up. Deferred-only features
  include diffuse denoise, SSR temporal resolve and Hi-Z. Hidden surfaces,
  reflections at disocclusions and object motion remain limitations.
- Disabled effects skip graph declaration, including empty post-queue
  expansions. TestScreenGi and TestContactShadows passed GL and Vulkan
  with default tiled, -Dssgi.forward=true and -Dssgi.mixed=true. Tests
  inspect graph.describe and restoration. Also tested combined Forward.
  Targeted Java 11 compile. Local diagnostics in build/ssr-fix.
- RTX 5080 GL 1080p offscreen GPU median ms, floor/box, two 120-frame
  runs. Linear SSR 0.293 before, 0.280 after. Compute Hi-Z 0.322 to 0.321.
  Temporal off. Separate submission and Windows P0 presentation.
- Vulkan camera pan over a red box, 73440 floor sample pairs. Absolute
  change of R-G >=10 occurred 2590 times with SSR, 2189 with history.
  Diffuse showed no such jumps here. More denoising attenuated detail.
  Inspect fast moving objects and large FOV changes in future tests.
  No VulkanDrv, SDFGI, reflection or probe volume algorithm edits.

## 2026-12-19 Diffuse reconstruction and contact edges

Pair engine dev_feature_opt_sdfgi 8d2a662ef5fa with unchanged SDK master
23151f0a92c7. Reload engine classes and shaders together. No SDK build,
project edits, VulkanDrv or changes to SDFGI or probe algorithms.

- Diffuse GI with valid history now uses 16 spatially rotated spiral samples
  and a guided filter in two transient half-resolution RGBA16F targets.
  Lighting resolves by receiver plane and normal. Disabled and SSR-only
  views skip both passes. Combined lobes require an extra Lighting sampler.
- Contact hits keep their strength near the viewport edge. Clip a departing
  ray and check the last visible surface plane within one step. Length and
  thickness settings are unchanged. Fully hidden casters need shadow maps.
- Java 11 targeted compile, TestScreenGi and TestContactShadows passed on
  GL and Vulkan. Vulkan raw TestSDFGI.j3o replay with SDFGI off, radius 2
  and intensity 1 showed continuous green bounce. Stable frames 18/21
  matched bytewise and disabling restored frame 0. Local build/ssgi-diffuse.
- At camera (-0.1864,3.4190,-1.4717), direction (0.1171,0.0166,0.9930),
  1649x697, length 0.25, thickness 0.5, 12 steps, blue > 50 pixels dropped
  from 2434 to 459 at (720,0)..(1234,35) and 85 to 0 at (525,666)..(574,696).
  Residual ceiling leak at the top crop needs shadow map investigation.
- RTX 5080 GL offscreen 1080p box test, two 120-frame runs per mode,
  GPU median ms 0.144-0.146 baseline, 0.247 one contact light, 0.405-0.406
  diffuse only. Separate CPU submission and Windows P0 presentation.

## 2026-12-19 Compute Hi-Z and per-light contact shadows

Pair local engine dev_feature_opt_sdfgi 59d50ce05606 with SDK master
23151f0a92c7. Reload engine and shaders together. No VulkanDrv, SDFGI,
probe algorithms or project edits. SDK builds belong to the user.

- GPU Scene still uses current max depth with optional two-phase history.
  Up to four levels per GLSL430 compute dispatch. Fragment fallback when
  unavailable or with -Djme.hiz.fragment=true. SSR independently opts in
  via SSGIFilter.setHiZEnabled(true). It shares the reducer and derives
  4x4 and 16x16 min bounds from its existing history, no extra prepass.
  Two spare samplers required. No SSR pyramid for diffuse-only or disabled.
  Rapid scene changes can invalidate historical skips. Ordinary march is default.
- ScreenSpaceShadowFilter and Light.setContactShadows(true) gate short
  direct-light rays for perspective deferred receivers within the batch.
  Shadow maps are independent. No extra contact texture or fullscreen draw.
- Targeted Java 11 compile and direct runs of TestScreenGi and TestContactShadows
  on GL and Vulkan passed. Repeat GL via :jme3-examples:screenGiSmoke and
  :jme3-examples:contactShadowSmoke. Both reductions matched a CPU reference
  on 101x73 history in isolated tests on both backends. Light clone and binary
  roundtrip, GL GPU Scene Hi-Z smoke in both modes, TestSdfGi --verify
  (restore=0.0) and TestGiBrickStreaming passed. Local logs build/hizss.
- RTX 5080 GL 1080p offscreen floor and box, median GPU render ms from
  two 120-frame samples per mode in bench2.log. Base 0.144, one contact
  light 0.220, SSR 32 steps 0.290, SSR with compute history 0.319 and
  fragment history 0.328. No general speedup claim. Evaluate dense dynamic
  scenes next and separate CPU submission, GPU and Windows P0 presentation.

## 2026-12-19 Deferred SSGI first pass

Pair engine dev_feature_opt_sdfgi ad43b18a1a66 with SDK master 4443af7b0450.
Reload core classes, materials and shaders together. User builds the SDK.
No VulkanDrv, SDFGI sampling, probe residency or project edits in this feature.

- SSGIFilter before TAA, single-sample HDR, perspective opaque deferred
  PBR and Lighting. Editor defaults off. Both lobes default on. The FPP
  stores previous HDR and linear depth in RGBA16F. Lighting reprojects
  hits with a depth check. Eight taps for bounce and local probe occlusion,
  32 default SSR steps plus refinement. SSR needs one spare color target
  for replaceable IBL and two free samplers. Forward and debug bypass.
- Targeted Java 11 compile. TestScreenGi ran directly with assertions on
  GL and Vulkan. Red excess changed separately and restored to 59400.
  Repeat GL via gradlew :jme3-examples:screenGiSmoke. Vulkan TestLPV
  replay with an in-memory FPP retained one 3375-probe page. Isolated
  GL TestSdfGi variants verified Forward overlays and restore=0.0 with
  both effects off or SSGI on after equal 18-frame warmups. Unequal
  history can differ briefly after path changes. Logs in build/ssgi.
- Current batch depth only. Full resolution, no dedicated Hi-Z, denoising,
  object motion or separate direct-only history. Check feedback, moving
  silhouettes, rough surfaces and Windows P0 performance before tuning.

## 2026-12-19 SDFGI receiver restored to the floor stripe version

Pair local engine dev_feature_opt_sdfgi 1b0fa002f6e0 with SDK master
6b1a994e7dbb (handoff 99602a0ec789). The user selected the right-hand
image in SDFGI-bands.html (multi-sb1). SdfGi.glsllib, SDFGISettings.java
and check-sdfgi-receivers.py match 72a024b4f54c. This supersedes the
receiver changes in 7b14e6295b43 and fdbaf318fc90 below. Retained the
separate scheduling documentation and baked probe work. Reload the shader
resource and materials. The user owns SDK builds. No SDK build or launch,
scene edits, default changes, Light Probe Volume or VulkanDrv changes.

- Vulkan offscreen, saved FPP, TestSDFGI spacing 1, cell 0.25, voxel
  occlusion enabled. Restored p5 floor dip 2.58, five-row step 7.39,
  foot deviation 4.75 green levels. Only 2 pixels differed by one
  level from multi-sb1/p5-lit.png. p6 matched exactly. All 14 white
  box captures at spacing 1 and 2 differed by at most one level.
- All 16 checks of the restored script passed. Use build/sdfgi-scroll/
  real-multi-rollbackSB0 and real-multi-rollbackSB1 as box and dense.
  TestSDFGI2 compared sp2-sb vs sp2-rollbackSB and cs-arc3-sb vs
  cs-arc3-rollbackSB. The courtyard differed by at most two levels and
  the two amplified arcade views matched. For TestScene5 compare
  quiet-a1 vs rollbackSB-ship on the same 683-instance frozen copy
  at frame 2651. These matched exactly. No timing or presentation test.
- The original crease and fine box-foot ripples remain possible. The
  later crease checks no longer apply to this requested baseline.
  Local SDFGI-rollback.html compares seven isolated spacings from 0.75
  to 2 at cell 0.25. In p5, 1.1 reduced foot deviation to 2.29 but
  changed lighting in other views. No spacing override saved. Check
  motion and other scenes before choosing project-specific settings.

## 2026-12-19 SDFGI wall and floor transitions

Pair local engine fdbaf318fc90 on dev_feature_opt_sdfgi with unchanged
SDK master 6b1a994e7dbb (handoff 99602a0ec789). Refresh SdfGi.glsllib
and reload materials. No new switches, rays, texture samples or passes.
The user builds the SDK. No SDK build or launch. This change leaves
VulkanDrv, Light Probe Volume, direct shadows and saved scenes alone.

- With voxel occlusion on, account for empty samples in the visible
  footprint. If four taps straddle an adjoining surface, a low common
  visibility alone can over-attenuate valid diffuse returns. Retain
  accepted paths there and temper disproportionate bright returns at
  low visibility. Sky weighting and the occlusion-off kernel are unchanged.
- Vulkan offscreen, scene post-processing. Compare build/sdfgi-scroll/
  real-multi-ec1 (before), real-multi-slopeL1 (reported diagonal line),
  real-multi-slopeP1 (intermediate) and real-multi-slopeW1 (current).
  Local slider SDFGI-transition.html includes the original comparison at
  #base and the sunlit floor at #lit. See docs/SDFGI.md for the cameras.
  In p5 the upper/middle/lower crease dips in green levels went from
  22.96/1.63/15.92 in L to 9.71/9.95/3.91 in W. The parallel wall dip
  went from 4.17 to 0.54. The middle crease has more contrast, and the
  directly lit floor has a broader dark transition. At 1212x580, widths
  more than 10/20 levels below the local floor were 14/7 px in L,
  41/21 in P and 38/27 in W. A true contact edge remains visible.
- All 27 fixed-camera checks passed with tools/rgi/check-sdfgi-receivers.py
  including --hall. Old ec1 and L fail the narrow line checks. Rechecked
  seven box views at spacings 1 and 2, full and half propagation at 2,
  occlusion off at 1, the courtyard, gallery and basin at two sun
  directions and the ship. Some box surfaces darken at spacing 2.
  Inspect the contact in motion and on more assets before widening limits.
  TestSdfGi --verify passed on GL and Vulkan, also Vulkan four cached
  bounces, partition and roof/sky. No on-screen SDK or presentation test.
- TestScene5 frozen 683-instance copy, Vulkan TiledDeferredGPU 1616x696,
  rotating camera, cached bounces. slopeWTime-a1,b1,b2,a2 used the
  previous 7b14e6295b43 shader and this shader, 2650 settle frames each.
  Sixty 60-frame windows per version ending at frames 900 through 2640.
  Median whole GPU 1.595 to 1.660 ms, window p95 1.69 to 1.82 ms.
  Submission 2.145 to 2.050 ms, offscreen wall 2.280 to 2.180 ms.
  CPU times varied across runs. Keep the P0 Windows presentation test
  separate. All captures and diagnostic harnesses remain local.

## 2026-12-19 Baked probe grid residency and TestLPV

Pair local engine 49399147a2f2 on dev_feature_opt_sdfgi with SDK
6b1a994e7dbb on master. Refresh engine classes and ProbeSampling.glsllib
together. The user builds the SDK. No SDK build, export, install or launch.
No SDFGI, VulkanDrv or project asset edits in this change.

- Full Resolution assembles an original grid from GI/Streaming bricks
  asynchronously, without halo duplication or a rebake. Keep the files.
  New and untagged worlds default to full except old zero budgets select
  Coarse Only. Legacy whole files keep their own path. The three-argument
  GiStreaming constructor retains immediate streaming. Set Streaming
  explicitly for large worlds. The fixed atlas and root limits still apply.
  Missing files or capacity can force coarse fallback. Inspect getFailures()
  and getPageAdmissionFailures(). Initial full upload can take several frames.
- Streaming uses camera-to-box load and unload distances. Receiver blending
  ends at the load radius. The defaults are 64/83.2 units, blend width 8,
  fade 0.35 seconds. Fading slots occupy space until retired. Spatial seams
  still use neighbor support. Coarse Only skips all external fine reads.
- TestLPV.j3o, Vulkan offscreen TiledDeferredGPU 864x360. At fixed Z -6.3
  publication of brick 2 darkened the rear wall. Eviction and reload repeated
  the image hashes. In the old 8900/128 MiB route, Z -6.22 to -6.39,
  mean PNG green over (295,170) 260x85 went 96.50 to 20.01. Full stayed
  on one 3375-probe page, 18.74 to 18.39. Streaming at 0.6 s showed
  intermediate values in both directions. This controls switching only.
  Coarse and fine lighting can still disagree. Local build/lpv-check-1219.
- Targeted javac, 61 JUnit checks and TestGiBrickStreaming passed including
  four GL paths, missing file fallback and switching. Repeat with gradlew
  :jme3-examples:giBrickStreamingSmoke. TestSdfGi --verify passed on GL
  and Vulkan with restore 0.0. No performance claims. Next check large
  multi-volume capacity and the user-built SDK with the paired resources.

## 2026-12-19 SDFGI diagonal contact and stationary probes

Pair engine dev_feature_opt_sdfgi 7b14e6295b43 with unchanged SDK master
b0410498a97e (handoff 3df22a6e0af0). Refresh SdfGi.glsllib and reload
materials. No new setting. The user builds the SDK. No SDK build or launch,
VulkanDrv, Light Probe Volume, shadow shader or saved scene changes.

- Reuse the wider tangent samples for diffuse only where a zero-return
  probe dominates and the visible radiance agrees with a common visibility
  estimate. Keep path attenuation and sky reconstruction. More pixels can
  use the existing extra taps. No additional pass, atlas, or traced rays.
- In the isolated stationary grid test with no priority work, 256 updates
  per frame visited all 3 x 16^3 probes after 48 frames, twice after 96,
  then near/mid/far 4:2:1. Each probe had 10/6/4 visits after 320 frames.
  At p5 (795,335) one probe carried about 89% of the path weight even
  after 800 frames. Both ray phases returned 64/64 blocked at distance
  zero. The probe had valid history but no RGB or sky. The contact change
  handles this during sampling without relocating the probe.
- TestSDFGI p5 with scene FPP at spacing 1, cell 0.25, occlusion on.
  Minimum 4-pixel wall-strip green fell to 8.75/255 previously, now
  38.75 (off 45.50). Peak adjacent row step 4.00 to 2.50. Occlusion-off
  unchanged. Fourteen views at spacing 2 with full and half propagation
  matched the previous version. TestSDFGI2 hall floor green 3.83 to
  3.85, versus 12.16 in a rejected trial. All 21 image checks passed
  including the basin, courtyard and TestScene5. OpenGL, Vulkan and
  four cached bounces restored exactly. Partition 5.9528/255, roof
  0/54.6234, sky covered/open/off 13.9352/31.3678/0.
- TestScene5 originally showed whole-frame GPU deltas of +1.010 and
  +0.890 ms during concurrent desktop use. The scene was resaved
  (685 to 683 instances). Subsequent tests locked a copy of the 683
  instance file (SHA-256 1EDDEC8F...6679F60) and restored the original
  sun direction (-1,-1,-1 normalized). Same project settings, camera
  rotation, scene FPP, 1616x696 Vulkan tiled deferred, cached bounces,
  RTX 5080. Only SdfGi.glsllib changed between A (72a024b4f54c) and B.
- After SDK shutdown, A/B/B/A, 2650 frames per run. Medians of 30
  60-frame windows ending at 900 through 2640. Whole-frame GPU ms
  1.580/1.585/1.600/1.580. CPU submission 2.305/2.410/3.025/1.905,
  offscreen wall 2.460/2.555/3.220/2.025. All four end PNGs matched.
- A second A/B/B/A series timed just the deferred lighting draw
  containing the receiver (all 1800 GPU intervals valid in each run).
  Medians 0.5223/0.5217/0.5133/0.5213 ms. This includes other lighting.
- A longer B then A test used 6720 frames each. Over the last 5760,
  previous/current medians in ms: GPU 1.560/1.575, CPU submission
  1.985/2.165, offscreen wall 2.125/2.310. Last images differed by at
  most one 8-bit code value in 65 pixels. CPU times varied across runs.
  No reproducible +1 ms GPU regression. Concurrent GPU activity is a
  plausible confound, not a proven cause. P0 Windows presentation was
  not measured. Local viewer build/sdfgi-scroll/SDFGI-crease.html
  includes the probe diagnostics, scene pairs and timing breakdown.

## 2026-12-19 SDFGI floor stripe and box contact follow-up

Pair engine dev_feature_opt_sdfgi 72a024b4f54c with unchanged SDK master
b0410498a97e (handoff 3df22a6e0af0). Refresh the SdfGi.glsllib resource
and reload materials. No new setting. The user builds the SDK. No SDK,
VulkanDrv, Light Probe Volume, common shadow shader or saved scene edits.

- The voxel receiver uses the existing four-tap minimum to recognize
  consistently visible nonempty paths. Discount empty weight continuously
  against front support. Avoid darkening a well-supported diffuse estimate
  twice when a dominant empty probe also triggers wider recovery. Same
  lookup, ray and allocation budgets. No change to sky reconstruction.
- The reported frame is p5 from the previous local viewer. With scene FPP,
  spacing 1, cell 0.25, the green-channel dip across the floor fell from
  27.39 to 2.58 levels and peak change over five rows from 14.06 to 7.39.
  The front edge local deviation fell only from 4.95 to 4.75. The actual
  corner remains shaded. Direct-only 512/1024/2048 captures confirmed
  residual fine ripples from the directional shadow. The 2048 diagnostic
  needed a temporary 384 MiB shadow budget on the isolated viewport.
- tools/rgi/check-sdfgi-receivers.py now catches both previous floor
  failures. All 16 image checks passed. Seven cameras at spacing 2 matched
  72c1f2a187c7 pixel for pixel with full and half propagation. The p5
  occlusion-off capture matched. TestSDFGI2 courtyard mean absolute channel
  changes were 0.01 and 0.08 out of 255, arcade and basin 0.12 and 0.10.
  Also checked the older light direction at gain 160. OpenGL and Vulkan
  smoke and four cached bounces restored exactly, partition 5.9528/255,
  roof 0/54.6234, sky covered/open/off 13.9352/31.3678/0.
- TestScene5 deferred 1616x696 cached bounce rotation, 2650 frames per
  run. Medians of 30 windows from frames 900 to 2640 in ms, previous
  then current shader. Submission 3.735 to 2.770, GPU 1.705 to 1.635,
  offscreen wall 4.350 to 2.955. Reversing run order, the previous and
  current medians were submission 2.820 and 3.205, GPU 1.675 and 1.605,
  offscreen wall 3.000 and 3.415. CPU times vary with run order.
  No claim of speedup or Windows presentation parity. Local viewer with
  21 image pairs is under build/sdfgi-scroll/SDFGI-bands.html (ignored).

## 2026-12-19 SDFGI contact filtering across three scenes

Pair engine dev_feature_opt_sdfgi 72c1f2a187c7 with unchanged SDK master
b0410498a97e (handoff 3df22a6e0af0). Refresh VoxelVisibility.comp and
SdfGi.glsllib together and reload the scene to rebuild the atlas. The
user builds the SDK. No SDK build, launch, scene edits or VulkanDrv changes.

- The voxel receiver checks signed face coverage in spare channels of
  the existing atlas. Restrict broad sky paths crossing a second surface
  when the four tangent samples disagree strongly. Retain small openings
  and uniform visibility. Reduce the diffuse normalization share of
  genuinely empty probes on well supported paths. One extra filtered 3D
  lookup per sampled voxel cascade, no extra atlas, ray or pass.
- 112 isolated Java tests passed. OpenGL and Vulkan smoke passed. Vulkan
  four-bounce cached restore error 0, partition dark/bright 5.9528/255,
  roof vertical/oblique 0/54.6232 and sky covered/open/off 13.9352/31.3678/0.
- See docs/SDFGI.md for the external capture matrix. All 13 checks in
  tools/rgi/check-sdfgi-receivers.py passed against the final captures.
  Negative runs detected four original box defects and rejected trials
  with a lost aperture by the basin, window discoloration and darkened
  pillars behind foliage. Local 14-pair viewer and PNGs are unversioned
  under build/sdfgi-scroll/SDFGI-corners.html.
- TestSDFGI with scene FPP, spacing 1 and cell 0.25 at approximate user
  viewpoints gave mean 8-bit green 35.5 to 67.6 on the second seam and
  50.8 to 110.3 on the floor stripe. At spacing 2, wall foot and box base
  blue fell from 117.8 to 54.8 and 59.6 to 3.0. Residual contact shading
  and a bright jagged outer mesh edge remain. TestSDFGI2 courtyard mean
  absolute channel differences were 0.05 and 0.17 out of 255 in opposing
  views with saved lighting and FPP. Also checked the arcade with a
  separate high-gain diagnostic. The basin floor retained its light.
- TestScene5 deferred with cached bounces, 1616x696, 2650-frame rotation
  against 21caab06396a. Medians of 30 samples at frames 900 through 2640
  in ms were submission 13.90 to 14.27, GPU 13.83 to 14.32 and offscreen
  wall 14.06 to 14.43. One pair, subject to load variation. No Windows
  presentation measurement. Both pillar regions held steady. Some areas
  below foliage darkened slightly. Recheck thin geometry and the roadmap
  P0 windowed baseline before making broader performance claims.

## 2026-12-19 SDFGI receiver continuity, linked sun and full atlas stalls

Pair engine dev_feature_opt_sdfgi 21caab06396a with unchanged SDK master
b0410498a97e (handoff 3df22a6e0af0). Refresh engine classes and resources
together. User builds the SDK. No SDK build, launch, install, TestGame
edits or VulkanDrv changes. Local diagnostic output is under
`build/sdfgi-scroll/SDFGI-regression.html` and is not versioned.

- Use matching quadratic tail rejection on both sides of a cell plane.
  Use missing same-side light to gate sparse bounce recovery and voxel
  transmission loss. This replaces the outer sky excess heuristic below.
  No extra ray, sampler, atlas or pass. Visibility is still approximate.
- Private captures of procedural and physical skies with a resolved
  directional sun exclude the solar disk. Visible sky and atmospheric
  scattering remain. The change includes reflection and GI captures.
  Old linked environment maps refresh on load. Use Refresh maps in open
  views and rebake stale static volumes separately. Narrow sky openings
  restore first-band color. Positive SDFGI intensity now scales covered
  diffuse sky and bounced light together. Default 1, zero releases the
  field. Specular gain and direct lighting remain independent.
- SurfaceAttributeAtlas now consumes sorted requests in priority order,
  finds victims in reverse and resumes at budget-limited requests. When
  saturated, repeated impossible requests no longer scan the allocator
  and residents every frame. Smaller cards can still use gaps. Candidate
  changes, priority reordering or a new byte budget trigger reassessment.
  Missing cards and candidate overflow can still limit coverage.

Checked with JDK 25 targeting Java 11. JUnit passed 44 environment and
102 SDF tests, including full mixed-size atlas and changed byte budgets.
TestSdfGi verified OpenGL, Vulkan four hits and cached four hits with
zero restore difference. Vulkan partition bright/dark 255/6.0568,
roof vertical/oblique 0/54.62 and sky covered/open/off 13.94/31.37/0.
Vulkan Forward used the saved FPP, including exposure and grading, on
TestSDFGI and TestSDFGI2. Also exercised TiledDeferredGPU.

- Cornell camera (-1.1239, 5.7371, -0.3065). Green wall maximum
  horizontal/vertical adjacent RGB8 differences 8/9 to 1/1 in the
  180 by 198 rectangle at (580,90). Second camera box side vertical
  7 to 1. Separate 160x Sponza leak diagnostic, rear basin 0.74 to
  0.74 and right corner 3.04 to 3.66 in linear luminance times 1e6.
- TestSDFGI2 saved 11:42:40, sun (-0.1160,-0.9757,0.1861), sky 0.5,
  GI 3. At the matched courtyard view left/right wall blue means in
  display RGB8 went from 76.5/94.0 to 119.9/139.3. TestScene6 streamed
  volume reference 136.2/161.0 used aligned geometry, camera, sun and
  FPP with dynamic receivers and no lightmaps. The volume contains
  combined baked lighting. The deep arch interiors remain darker.
  Two close sun directions from the clip (one approximated) changed
  red SH0 from 0.156/0.330 to 0.152/0.155. No claim of all-angle parity.
- TestScene5 at (-4.1102,4.9867,5.4916), approximate yaw sweep.
  Newer on-disk scene with video settings, Vulkan TiledDeferredGPU
  1616 by 696, original FPP, spacing 4.6875, cell 0.5859375, grid 128,
  GPU mesh near, CPU cards far, cached bounces, 256 probes and 64 rays.
  At four cards per frame the atlas filled after 784 frames. 3136
  resident, 1016 missing, 5807 overflow. Median of 30 consecutive
  60-frame means for frames 841 through 2640, offscreen wall 39.91 to
  2.92 ms, CPU submission interval 39.76 to 2.75 ms, GPU about 1.53 ms
  both ways. Frame 2650 PNG identical. Old allocator with far disabled
  3.02 ms vs only cache disabled 79.55 ms for the window ending at 900.
  No sustained slowdown in 12400 frames, horizontal motion or two
  enable cycles. No readback during timing windows. Isolated rendering
  reproduced the CPU regression but not the recorded 2.1 FPS minimum.
  P0 Windows presentation and editor overhead remain separate checks.

## 2026-12-19 SDFGI scrolling and arch leak follow-up

Pair engine dev_feature_opt_sdfgi dfcc4cdb9568 with unchanged SDK master
b0410498a97e (handoff 3df22a6e0af0). Refresh engine classes and resources
together. User builds the SDK. No SDK build, launch, install, TestGame or
VulkanDrv edits. This supersedes the motion-only investigation below.

- With occlusion on, reduce outer recovery taps when directional sky
  visibility is much higher than in the local cell. Reuse irradiance alpha.
  This is a heuristic against unrelated open probes across floors. No
  additional texture fetch, compute dispatch or GPU atlas.
- Default scheduling spends at most half the trace budget on strip
  priorities, including visible complementary batches. Refresh visible
  fine-level overlaps during scroll while keeping regular traversal alive.
  Explicit updateFrames keeps its uniform sweep. Following a field change
  the history cap eases between 0.125 at rest and 0.5 in motion unless
  convergenceFrames overrides it. See TestSdfGi and SDFGISettings.
- The receiver already borrows coarse coverage for missing probes. With
  history enabled, the first two visits of a scrolling strip borrow up to
  62.5% then 18.75% of the trilinear parent SH for display only. Neither
  the local SH history, moments nor cached bounce orders inherit this
  estimate. Exclude stale, unpaired, relit, incompatible and same-dispatch
  parent records. New job flags are exact float integers. Cold starts and
  teleports retain their own traversal. The parent read requires the
  existing post-update storage barrier. In contrast, local Godot
  4.1-stable 970459615 fills the history ring from its parent on scroll.
- Isolated Java 11 target compile and 65 JUnit tests passed, including
  negative ring parity, parent conflicts, teleport and strip priority.
  TestSdfGi GL and VK traced 4 and VK cached 4 checks passed, zero residual
  and restore error. VK thin partition dark 6.2014 vs bright 255.
  Forward VK Sponza parameters as below. At the basin, x [365,475),
  y [238,276), mean linear luma x1e6 fell 34.27 to 0.74. Previous right
  corner and corridor ROIs remain 3.04 and 12.37. Cached four-hit basin
  4.13. Local report build/sdfgi-scroll/SDFGI-motion.html is ignored.
- Replayed the 96-frame lion wall approach below. At 30x gain, pixels
  changing >2/255 in any channel between arrival and 226 frames later
  fell from 40.17% to 1.69% (1,.125), 11.60% to 0% (1,.5), 15.53%
  to 6.88% (4,.125), and stayed at 0% (4,.5). The (1,.5) runs both
  reported 112 overflow. For (4,.125) p99 channel delta rose 3 to 5.
  For (1,.125), five projected 9x9 windows, peak green mean step in
  the first 32 stationary frames fell 23.42 to 0.81. Frame 321's
  moving peak also occurred frozen as the window crossed an occluder.
  On 238 adjacent pairs with 25/25 geometry samples near the wall
  plane in both frames, moving mean absolute green step rose .54 to
  .71 and peak 2.77 to 3.78. The main win is settling. Further work
  should isolate in-motion transitions and small SDF coverage separately.
- TestSdfGi moving VK 1600x900, 450 warmup, 650 samples, 256x64,
  two traced hits. Two runs with reversed order, stages 1 and 2.
  GPU median ms before .4984/.5014 and .4983/.5078, after .5032/.5120
  and .5010/.5177. CPU submit before .4148/.2868 and .4058/.2111,
  after .4079/.2354 and .4547/.2350. Keep roadmap P0 Windows
  presentation separate. No window FPS measurement.

## 2026-12-19 SDFGI receiver fixes and optional cached bounces

Pair engine dev_feature_opt_sdfgi 41765e452b3f with SDK master
b0410498a97e. Refresh engine classes and resources together. No SDK build,
install, export, launch, TestGame edits or VulkanDrv edits. User builds SDK.

- Default sdfgi.cachedBounces=false keeps traced continuations. Project
  Render and scene WorldSetting can opt in. Count 0 uses two hits in this
  mode, 2-4 set a finite limit. One hit or zero feedback bypasses it.
  Each updated hit samples the preceding diffuse order from a read-only
  snapshot of world-keyed per-cascade L1 records, with facing and midpoint
  SDF checks. The update stages a compact batch. After a storage barrier,
  PublishBounces commits traced slots and invalidates cleared slots. No
  full-volume duplicate. With 3 levels and 256 probes, history + batch
  cost 1.5 MiB + 32 KiB at 2 hits or 3.75 MiB + 80 KiB at 4. Changing
  active layout resets the probe history while keeping the scene and SDF.
  Lighting edits invalidate the cache. Continuous edits may prevent later
  orders from converging. Verification waits for propagation before the
  same live stability assertions. The interactive frame budget is unchanged.
- The receiver adjusts concentrated grazing sky openings using the
  probe-to-surface displacement and an estimated one-spacing depth.
  Broad sky and specular directions retain the previous estimates. Both
  bounce modes use this fix. On the paired windows described below,
  direct sky B x1e4 changed from 57.41 / 18.59 to 54.57 / 53.15.
  Mean white sky visibility changed from 8.20 / 3.28 percent to
  7.73 / 6.35 percent (mesh 7.75 / 8.07). Grid dependence remains.
- Sparse facing paths now use a limited tangential reconstruction.
  With voxel occlusion, low visible support also fades otherwise
  unverified diffuse energy to prevent amplifying blocked probes.
  TestSDFGI2 Forward VK 1060x442, grid 128, spacing 4, cell 0.5,
  256x64, FollowSky 0.5, two traced hits. Linear luma x1e6 over y
  [120,180) and x [680,698) on the arch at (9.9764,5.6295,.7728)
  rose from 0.10 to 12.37. At (8.6999,2.2611,1.2881), x [640,658)
  fell from 32.93 to 3.04. At pixel (640,150) the mesh reference
  found zero sky escapes and one sunlit hit in 2048 cosine samples.
  That corner remained bright with the sky off and a single hit
  before the attenuation fix. These are approximate diagnostics,
  not a path-traced match. Local captures in the ignored
  build/sdfgi-scroll/SDFGI-fixes.html have identical gains within pairs.
- Isolated javac, 63 JUnit tests, both isolated Swing panels in en/zh,
  VK traced 4, cached 2/4 and GL cached 2 smoke passed. Cached VK red
  response 54.465 / 62.914 with zero residual and restore error.
  Thin partition traced/cached dark 6.2008 / 5.4727 vs 255. Roof
  vertical 0 and oblique 39.9164. Sponza off/on/off raw frames 310
  and 1242 match byte for byte and no cache resources remain. Against
  57f212431e7f's producer with identical receiver, off gives identical
  history and linear RGB. Run gradlew :jme3-examples:sdfGiVulkanSmoke
  -Psdfgi.cachedBounces=true -Psdfgi.bounceCount=4 to exercise the example.
- TestSdfGi moving VK 1600x900, 450 warmup, 650 samples, 2 hits,
  256x64, GPU median ms (two stages) baseline .4565/.4585, traced
  .5211/.5346, cached .4855/.4844. CPU submit .4522/.2425,
  .4169/.2657, .4185/.2448. No presentation/SDK FPS measurement.
  Keep the roadmap P0 Windows presentation baseline separate.

Motion investigation only, per user. The clip stops around 6.55 s and the
lion wall keeps changing. A 96-frame approximate approach from
(10.1149,1.9627,-.4717) to (-5.7786,1.5003,-.7244) then a 226-frame
hold with 30x display gain changed any RGB channel by >2/255 on
40.17%, 11.60%, 15.53%, 0% of pixels for (spacing, cell)
(1,.125), (1,.5), (4,.125), (4,.5) respectively. The 16^3 count
per level stays fixed. Check fitProbeCenter, SDF snaps, entering jobs
and the abrupt change to .125 history when stationary. Local Godot
4.1-stable tag 970459615f6b in H:/Sources/godot corroborates the scroll
copy, parent initialization and history accumulation in godot-master
(4.1 dev). Candidate work only: seed new slots from supported parent
samples, fade by readiness, prioritize visible strips and smooth the
motion-to-rest history policy without raising the ray budget.

## 2026-12-19 SDFGI courtyard sky asymmetry investigation

Same engine 6e0ee99a5353 and SDK 2c5b2014a57a as below. Diagnostic
only. No SDK build or launch, engine changes or scene writes.

- Reused the TestSDFGI2 Forward setup below at (6.7441,7.5591,-0.5341)
  looking (-0.9551,-0.2942,-0.0352), FOV 45. Keep the sun fixed for
  FollowSky. With sky bounce disabled, subtract specular-only from lit.
  Mean direct sky B x1e4 over 17x17 at (120,173) vs (820,180) was
  57.41 vs 18.59. Replacing sky SH by unit white, then comparing to
  unoccluded white without GI, gives a visibility ratio of 2.48.
  Material response contributes a factor of 1.006 and sky color 1.24.
- Test 15 pairs at X 3.50 to 4.50 by 0.25, Y 6.90 to 7.10 by 0.10,
  Z 1.48774 and -2.07461. Cosine reference from 0.01 off each wall,
  4096 rays against the mesh, averaged 7.75% and 8.07% open. White
  sky visibility in 9x9 windows averaged 8.20% and 3.28%. Translate
  mesh and camera together by +0.293434 along Z for 5.13% and 5.04%,
  by +0.586869 for 4.32% and 7.28%. GPU near only reproduced both
  unshifted and reversed white sky frames exactly. Probe history at
  (4,8,0) reconstructs 9.87% vs 3.69% for -Z vs +Z in the oct atlas.
- Open issue. Both walls rely on probes near Z=0. Their opening
  direction and projected visibility vary with grid alignment. Test
  receiver-relative sky reconstruction against these pairs and sealed
  rooms before changing defaults. Increasing rays to 128 alone gave
  8.55% vs 3.92%. Local captures and comparison controls are in
  build/sdfgi-scroll/SDFGI-wall-study.html (ignored).

## 2026-12-19 SDFGI dark stripes with receiver occlusion off

Pair engine 6e0ee99a5353 on dev_feature_opt_sdfgi (parent 9dd4011efb04)
with SDK 2c5b2014a57a on master. Refresh engine
classes and shader resources together. User builds the SDK. No SDK build
or launch, driver edits or writes to TestGame assets or settings.

- With UseOcclusion off, a single grid node could dominate the interpolated
  return, even with full probe residency. Add the per-axis correction from
  a quadratic B-spline in the surface plane, using the eight corners plus
  at most three four-probe faces. Do not wrap extra taps at grid limits.
  Blend linear and stabilized return. Keep the default occluded diffuse
  return and sky visibility on the eight local corners. Off mode can still
  leak through dividers. Check the dark recess with occlusion on separately.
- Update.comp publishes the direction and solid angle of escaping rays in
  the right half of the RGBA16F metadata atlas (+32 KiB per cascade).
  Previous 64-wide custom atlases retain scalar sky behavior. Reuse the
  baked volume bent direction for sky color, steering narrow lobes toward
  the opening with a luminance constraint. Normalize visible sky separately
  from bounce recovery. Distant specular uses a soft cone estimated from
  the first moment and hemispheric support. Multiple openings remain
  approximate. A thin bright edge remains under the curtain.
- Targeted engine/example compilation and 62 JUnit tests passed. Isolated
  TestSdfGi Vulkan four-hit, OpenGL and Vulkan moments/weighting off passed,
  residual and restore zero. Four-hit Vulkan partition red 5.9528/255.
  Roof sky covered/open/disabled 13.7590/31.4208/0, weighting off
  13.7424/31.3921/0. No live presentation or SDK FPS measurement.
- Local ignored EdgeLab slider and linear RGB measurements in
  build/sdfgi-scroll/SDFGI-skylight.html. TestSDFGI2, Vulkan Forward,
  1060x442, spacing 4, pitch 0.5, 128 cubed near and visibility, two hits,
  bounce gain 1, sky 0.5, weighting off, 310 frames. At (9.607,5.8455,
  2.8568) wall Y [192,230), X starts 492/556/620 width 16, luminance x1e6
  was 23.45/3.08/29.09, now 27.54/28.11/34.25. At (-9.867,2.0495,-2.8831)
  the same band at X=420 changed from 0.36 to 134.44. Static captures
  still report 112 far candidate overflows. Check candidate density and
  residual leakage before widening the enabled visibility stencil.
- At (6.7441,7.5591,-0.5341), sky off/0.25/0.5 gave blue x1e4
  12.32/42.90/73.48 around (120,173), 54.74/105.32/155.83 around (512,48)
  in 17x17 windows. Mean absolute linear RGB differences from Forward
  for full/half TiledDeferredGPU were 0.000008/0.000065. With sun and sky
  diffuse disabled at the pedestal, mean luminance x1e6 fell 65.82 to
  22.07. Do not compare FollowSky coefficients across sun state changes.
- TestScene6 streaming volume coarse data reports hasSeparatedSky=false,
  gain 3. Reference only: attached the volume to matching Sponza geometry
  and camera in memory with dynamic receivers to bypass missing linked
  lightmaps. TiledDeferredGPU left-wall blue retained about 99% with
  live sky disabled. This baked total cannot calibrate live sky strength.
- Moving TestSdfGi --bench --vulkan --gpu, 1600x900 offscreen, same
  spacing, pitch and hits, 256 probes x 64 rays. Mean of two GI-on stage
  medians (450 warmup + 650 measured frames per stage), baseline to new.
  Weighting off GPU 1.584 to 1.868 ms, GPU P99 3.093 to 3.561 ms,
  CPU submission 1.470 to 1.549 ms. Weighting on GPU 1.573 to 1.691 ms,
  GPU P99 3.158 to 3.476 ms, CPU submission 1.585 to 1.653 ms. Follow
  roadmap P0 for Windows presentation. Profile extra face taps before
  increasing support further.

## 2026-12-19 SDFGI visibility, transport and eight-cell spacing

Pair engine 84335484d823 on dev_feature_opt_sdfgi with SDK 2c5b2014a57a
on master. Baselines 754304e1b and 1c65d00f6b5b.
Refresh engine classes and shader resources
together. The user builds the SDK. No SDK build, packaging, launch, driver
change or saved scene/project change.

- The visibility wave can start in air on an exposed side of a covered
  probe vertex. Half propagation counts occupied fine cells and closes
  at four of eight. Four tangent-plane taps per slab wrap independently.
  Smoothly recover facing diffuse at low support without adding sky.
  Turning off bounce weighting now retains sky occlusion. Fade the
  low-visibility sky specular tail. This is still hemispheric.
- Mesh tracing skips distant seed-plane extensions and adjusts a small
  overshoot back to the hit plane. Explicit 2-4 hit modes average two
  complementary continuations on level zero in one update. An earlier
  interleaved experiment failed static convergence and was discarded.
  Automatic mode keeps one short continuation. No brightness floor.
- Optional sdfgi.linkProbeSpacing stores the independent manual value.
  Effective spacing is eight finest cells (0 uses 0.125). Shared
  voxelization pauses until unlinked. See docs/SDFGI.md for switching,
  scene overrides and the TestSdfGi verification command.
- Targeted javac --release 11 for engine changes, example compilation,
  52 JUnit tests and two isolated headless SDK field tests passed.
  TestSdfGi --verify on Vulkan and GL passed with 128 grids and both
  half-grid options (independent GPU mesh + CPU cards far). Vulkan
  also passed 64, moments, explicit 4, linked 4 and the roof test.
  TestSdfGiClipmap passed 42 frames per API. Four-hit sky under roof /
  open / disabled 13.6777 / 31.2055 / 0, with weighting off
  13.6903 / 31.2482 / 0. Thin-wall dark/bright red 2.7049/233.6935
  automatic and 5.9528/255 four-hit, within the existing 3% limit.
  Some leakage remains, above the previous automatic result.
- Local EdgeLab captures in build/sdfgi-scroll/SDFGI-occlusion.html
  are ignored diagnostics. Forward TestSDFGI, spacing 2, pitch 0.25,
  camera (-2.1761,5.6946,-0.6321), 1000x464. Maximum horizontal linear
  RGB step in wall [526,589)x[255,333) 0.0190 to 0.0103, box
  [432,463)x[240,330) 0.0208 to 0.0068. TiledDeferredGPU TestSDFGI2,
  spacing 4, pitch 0.5, 1060x442, bounce gain 3, sky 0.5. Walkway
  [650,685)x[250,314) luminance x1e6 for 1/2/4 hits 116.84/140.12/141.04.
  Shadow floor [475,538)x[234,358) blue x1e3 at sky off/0.25/0.5
  0.723/2.369/4.014. Without sun and sky return at hits, after 340 frames,
  sky ratio at (500,280) 7x7 vs GI off 5.46% to 7.20%, mesh reference
  about 10%. Narrow sky openings remain underestimated. Both old/new
  captures report 112 candidate overflows at spacing 4. Recheck far
  card density and openings before changing energy or spacing globally.
- TestSdfGi --bench --vulkan --gpu moving TestSDFGI2, 1600x900 offscreen,
  450 warmup and 650 samples per stage, 256 probes x 64 rays. Mean of
  GI-on stage medians in ms vs baseline shaders. Automatic spacing 1
  pitch 0.25 ABBA GPU 1.569 to 1.584, submission 1.372 to 1.381.
  Four-hit spacing 4 pitch 0.5 AB GPU 1.597 to 1.748, submission 1.356
  to 1.398. Mean GPU P99 2.747 to 2.716 and 2.297 to 2.495 respectively.
  No P0 Windows presentation measurement or SDK FPS claim.

## 2026-12-18 SDFGI sky visibility and diffuse transport

Pair engine c35465c7048d on dev_feature_opt_sdfgi with SDK 1c65d00f6b5b
on master. Baseline engine afa87135f26f. Refresh the plugins classes and
shader resources together because the probe history stride changed.
Local work only. No vulkanDrv, SDK, project or scene edits. The user
builds the SDK. No SDK packaging or launch was performed.

- Compared local Godot 4.1.0 dev sdfgi_integrate and sdfgi_direct_light
  with jME ProbeSampling and IrradianceSH. Separate direct sky visibility
  from reflected RGB. Trace toward the actual blocker or bounded scene
  exit instead of jumping to an exit face on the last shadow step.
  Exhausting the step budget does not admit sky. In unbounded streamed
  scenes shadow visibility still has a finite resident range. Use field
  pitch for the shadow offset and field extent for range. Reject nearby
  planes behind the ray start or outside a grazing segment.
- Weight the upward-stratified directions by solid angle for SH and depth
  moments. Apply an angular window to nonconstant RGB bands only. The
  default bounce count 0 replaces the same-probe uniform return with a
  cosine-weighted second hit limited to 16 steps. Count 1 or feedback 0
  skips continuation. Counts 2 to 4 use the configured step budget per
  segment. Light history also tracks count, feedback and ray bias.
  No additional pass or per-pixel samples. History 55 vec4 per probe.
- The GPU triangle payload distinguishes Lighting.j3md direct diffuse
  (N.L) from PBR (N.L / pi). Material switches invalidate the snapshot
  even for identical color. Card hits still use the Lambert convention.
  Original texture/emission payloads are preserved.
- Targeted javac --release 11 including SdfGiAlbedo and 51 JUnit tests
  passed. Isolated TestSdfGi --verify on Vulkan and GL passed at 128
  with both half-grid options. Vulkan also passed 64, cards, CPU, shared,
  half shading, moments, 1/2 hits and zero feedback. Both clipmap checks
  passed 84 frames. TestSdfGi -Dsdfgi.roof=true now checks independent
  skylight and toggles. Reproduce via gradlew :jme3-examples:sdfGiSmoke
  then :jme3-examples:sdfGiVulkanSmoke -PsdfgiRoof=true. At 128 with
  both accelerations, vertical/oblique 0.0000/40.0329, sky with roof/
  without/off 10.6743/28.8521/0.0000 on Vulkan (GL within 0.0001).
  Thin divider dark/bright 0.3582/235.2384 (0.152%, previously
  0.0514/120.6754 or 0.043%). Below the test's 3% limit, but recheck
  secondary transport at wall edges. One hit alone 0.0507/113.4962.
- Local comparison page build/sdfgi-scroll/SDFGI-transport.html and
  acc-*, point-* diagnostics are ignored build output. TestSDFGI2.j3o
  stored FollowSky gain 0. TestSDFGI.j3o stored gain 0.2 with diffuse
  disabled during final replay. Light and settings overrides were only
  in memory. An enabled ready EnvironmentLight with diffuse enabled and
  positive gain lights Lighting.j3md even with SDFGI and sun disabled
  on both Forward and TiledDeferredGPU. Include environment light feeds
  hit illumination independently of direct receiver sky visibility.
- At Sponza (9.1441,1.149,2.64) toward (-0.1552,-0.1028,-0.9825),
  864x407 Vulkan TiledDeferredGPU, no post, GPU mesh, 0.25 pitch,
  spacing 1, 128 grids, both accelerations, 64 rays, 256 probes/frame,
  gain 1 and feedback 0.7. Opening floor / floor by pedestal / rear wall
  linear luminance for sun alone 0.00015522/0.00001098/<0.00000001
  vs 0.00022855/0.00002327/0.00123829 before. With sun off and sky
  gain 0.2 the values were 0.00581422/0.00061406/0.00000258, all
  zero after switching it off. Forward agreed within 0.0000002.
  Spacing 2 preserved the ordering with either or both sources but
  reduces light by the pedestal. FollowSky SH changes with the sun.
  CPU triangle cross-check with 24,000 cosine paths/point gave direct
  sky visibility 5.675%, 1.367%, 0% at (215,311), (506,293), (555,193).
  That is a geometric check, not a path-traced image or a new LPV bake.
  Remaining errors include dim inner arches, underlit upper floors
  and locally bright corners. At saved exposure some shadows still look
  black. Avoid compensating with a global ambient term. Next investigate
  low-probability return paths and thin geometry versus the triangle check.
- TestSDFGI.j3o oblique sun without sky increased the floor indirect
  sample from 0.03539 to 0.11036 with green/red return. Forward camera
  pull/push (64 frames either way) matched the original near PNG hash
  on settled return. Peak consecutive delta at 12 tracked points was
  0.000169 (previous 0.000061). Preserve this test for future changes.
- P0 Vulkan offscreen, moving Sponza 1600x900, two runs per build,
  two on phases per run, 450 warmup and 650 measured frames per phase.
  Full-frame GPU medians 1.290-1.304 ms before vs 1.332-1.343 ms after,
  GPU P95 1.516-1.556 vs 1.569-1.610 ms. CPU submit 0.958-1.269 vs
  0.892-1.032 ms. One-hit control about 1.307 ms. No Windows presentation
  or SDK frame rate claims. Check those separately on the user build.

## 2026-12-18 SDFGI shadow leakage, sky gain and coarse coverage

Pair engine 1ff440817f5f on dev_feature_opt_sdfgi with SDK 1c65d00f6b5b
on master for separate GPU mesh/card/level previews. Use matching core,
plugins, Update.j3md and shader sources. No driver or asset changes.
The user owns SDK builds. Both implementations are local.

- The 12-step probe lighting shadow march handles the half-cell minimum
  of filtered unsigned distances. Clearance increasing away from the
  receiver is allowed. A bounded independent snapshot can stop at its
  exit face and check that face on the last step. Clamp plane hits before
  biasing in that case. Do not clip to near geometry for streamed proxies,
  shared grids or CPU geometry beyond the snapshot. No additional rays,
  receiver taps or per-pixel pass. The test is approximate and can miss
  thin interior blockers. Positive intensity scales bounce light without
  fading out sky occlusion. Zero still releases the field.
- The second GPU grid fits compact geometry while enclosing the first.
  At pitch 0.125 and 0.25, 128 per axis, the rear wall of TestSDFGI.j3o
  remains visible on the coarse grid at (0, 3.8, -34.2). The SDK diagnoses
  these GPU grids separately from probe cascades and the CPU far field.
- Targeted javac --release 11 and 50 JUnit tests passed. Isolated
  TestSdfGi --verify on Vulkan and GL passed at 128 with both half-grid
  options, also Vulkan 64, shared, half shading and CPU fallback.
  TestSdfGiClipmap passed all 42 frames on both backends. Vulkan thin
  partition bright/dark 120.6754/0.0514. Re-run the new roof test with
  gradlew :jme3-examples:sdfGiSmoke then :jme3-examples:sdfGiVulkanSmoke
  -PsdfgiRoof=true. Direct launches with -Dsdfgi.roof=true failed on the
  previous code (vertical/oblique 82.23/79.76) and passed on both
  backends (0.009/43.0). The metric sums two linear RGB8 red-channel
  band averages. The roof exists only in memory.
- Vulkan isolated scene replay, no saved J3O edits. TestSDFGI2.j3o,
  mesh, both grids 128 with half propagation, spacing 1, pitch 0.25,
  256 x 64 rays, 3 cascades, 310 frames, environment intensity 0.
  Two wall patches at the lion camera (-7.4381, 2.0908, 4.3584) changed
  from 0.001777/0.001498 to 0.000987/0.000249 linear luminance. At the
  other pose the sunlit ledge remained bright. At 0 environment gain
  the interior is very dark with the saved exposure. Review this artistic
  tradeoff. Forward cards, spacing 2, sky 0.125 and occlusion off,
  gain 1 to 0.5 changed mean luminance 0.005548 to 0.005003. Before
  the fix this rose from 0.006040 to 0.011160.
- TestSDFGI.j3o, sky off and sun straight down, four indirect samples
  fell by at least 98.9%. Small residuals remain. Both lights off yielded
  zero in those regions. A direct-light seam at the wall base persists
  even with GI disabled. With oblique light floor bounce was 0.03539 vs
  0.03682 before. Forward camera pull/push (64 frames each way) had
  maximum consecutive luminance delta 0.0000613 over 12 tracked points.
  Settled return indirect PNG matched the initial hash. See local
  build/sdfgi-scroll/SDFGI-contrast.html for the comparisons.
- P0 timing, Vulkan offscreen with moving Sponza, 1600x900, two runs per
  version, two enabled phases per run, 450 warmup and 650 sampled frames
  each. Phase medians for GPU rendering were 1.337-1.353 ms before and
  after, CPU submission 0.900-1.089 vs 0.898-1.091 ms. Separate 864x407
  probe update medians were 0.075-0.076 vs 0.071-0.072 ms. Offscreen
  wall timing varied. No window presentation or SDK FPS measurement.
  Next check the user-built SDK, moving lights and very thin geometry
  in larger streamed scenes. No claim of exact Godot equivalence.

## 2026-12-18 SDFGI grids, scheduling and textured near surfaces

Pair engine 4a17c365a28d on dev_feature_opt_sdfgi with SDK 08c901f9de5c
on master. Use matching core, plugin and shader resources. The user
builds the SDK. No Vulkan driver files or project assets changed here.

- Use SDFGISettings or Render → SDFGI and scene overrides. GPU near fields
  and visibility independently select 64 or 128 per axis. The defaults are
  64 with direct propagation. For an independent 128 field halfJumpFlood
  reduces surface seeds, propagates through two R32UI 64-cubed images and
  resolves fine children back to the original grid. propagationCells is
  6 by default, 2 through 222 or 0 for a full GPU flood. CPU storage stays
  truncated. halfVisibility separately approximates 128 visibility with
  coarse propagation and a fine facing mask. Shared voxelization requires
  64 visibility and unit Y scale. Y scale changes probes and visibility,
  while distance samples retain cubic spacing.
- Select 1–4 probe cascades. The two coverage setters match spacing and
  independent cell pitch to the nominal radius or outer width. There are
  still two GPU distance levels and optional CPU far coverage. Bounce
  count 0 retains the inexpensive diffuse estimate. 1–4 select traced
  hits, limited by feedback and throughput. Update frames 1–16 request a
  sweep subject to GPU throttling. Convergence frames select a target
  history decay. Both default to 0 for the existing budget and hysteresis.
- With surface cards off, the mesh snapshot takes one UV0 color per
  triangle from CPU-readable albedo and emission maps. Includes BC1/2/3,
  sRGB decoding and emissive alpha power. Missing maps, unsupported data
  and large triangles can lose detail. The SDK's filtered view only
  overrides mode 9 while selected. Ordinary GI retains its own hit lookup.
- Validated targeted engine classes and both examples with javac --release
  11, and 49 independent JUnit tests. TestSdfGiClipmap matched complete
  rebuilds on OpenGL and Vulkan for 84 default frames per API, plus 42
  frames for each 128 case (64 visibility and short half jumps, 128
  visibility with full-range direct or coarse propagation). These compare
  rolling to full rebuild within a mode, not accuracy across modes.
- Vulkan TestSDFGI2 near-view10 shows fabric and stone. The 103 inspected
  geometries have no EmissiveMap and black Emissive. A synthetic RGBA8
  emission map passed the separate OpenGL and Vulkan AWT tests. The
  filtered near-view9 changed while near-lit and near-view10 hashes stayed
  equal. TestSDFGI motion tracked 12 points for 64 frames each way. Maximum
  consecutive indirect luminance difference was 0.00002034 in both 128
  visibility modes. This sample excludes blind spots and does not prove
  visual equivalence to Godot or cover every moving light or thin wall.
- TestSdfGiClipmap profileScroll, Vulkan, 528 triangles and 400 GPU samples
  for one 128 mesh level with visibility off. Direct vs image-backed half
  propagation medians were 1.135 vs 0.531 ms full-range and 0.428 vs
  0.385 ms at 6 cells. Earlier half propagation with transient buffers
  was unstable (19.744 ms full-range in a repeat). Memory placement and
  cache attribution remain unverified. Separate visibility acceleration
  changed 1.407 to 1.403 ms in the combined test. Keep it optional. These
  are GPU pass timings only. Retain the roadmap P0 presentation baseline.
  Next compare motion and frame-time tails on larger moving scenes.

## 2026-12-17 Vulkan buffer placement fix for TestScene5

The engine commit containing this entry supersedes the isolated prototype
below. SDK compatibility baseline `113a40f79940`. No SDK build, launch or
asset changes. Existing applications use this policy automatically.

- Vertex, index, storage and indirect transfer destinations try coherent
  mapped local memory, other device-local memory, then coherent system
  memory. Only allow staged initialization outside a render pass. Direct
  parameter, upload and readback allocations remain mappable. Use existing
  update and snapshot commands for unmapped buffers and retire one-shot
  bulk uploads outside the recurring staging cache. No changes to draw
  recording, parallel workers, prepared draws, shaders or quality settings.
- Independent Windows P0 measurements on RTX 5080, Java 25. Existing engine
  jars reporting `6fb7f1b` versus the same jars with only the two Vulkan
  classes rebuilt. TestScene5, GI off, Vulkan Auto, 1600x900 windowed,
  VSync off, 620 warmup and 720 sampled frames. Same +X camera as below.
  Final forest throughput 62.24 to 348.40 FPS and Start 77.09 to 382.34.
  Forest submission wall median 14.77 to 2.25 ms including backpressure,
  platform gap 0.67 to 0.46 ms including presentation. Separate GPU timing
  runs gave 16.46 to 1.27 ms. Do not sum overlapping intervals. Earlier
  patched forest runs ranged from 256.52 to 340.97 FPS. No 400 FPS claim.
  The Start captures matched exactly. Forest differed by one code value
  on 19 of 1,440,000 pixels against the first baseline. An unmodified
  repeat matched the patched RGBA exactly. See local results in
  `build/scene5-diagnosis-1217/validation.csv`.
- Eight independent 16 MiB Vulkan round trips exercised actual staged
  vertex, index, storage and legacy buffers, including partial updates,
  sync reads and retained snapshots through deletion. TestRGIMaterialCompute
  passed OpenGL/Vulkan comparison. The Vulkan suite passed 257 tests using
  the committed plugin sources isolated under build. A concurrent local
  SdfGiAlbedo.java switch expression prevented the ordinary Java 11 Gradle
  build. Leave unrelated plugin work intact and rerun the normal build
  when it is compatible. This test does not measure SDK memory lifetime.

## 2026-12-17 TestScene5 Vulkan memory pressure diagnosis

The independent Java 25 benchmark used the existing SDK engine jars reporting
`6fb7f1b` with SDK checkout `113a40f79940`. No SDK build, launch or asset
edits. This entry describes an isolated experiment under
`build/scene5-diagnosis-1217` and does not imply a shipped fix.

- TestGame's saved TestScene5 overrides the project SDFGI setting. At runtime
  SDFGI was disabled, zero probes were scheduled and no GiProbeVolume was
  present. The RTX 5080 reported a 214 MiB host-visible local heap with about
  2–5 MiB budget during spot checks, despite ample ordinary device-local VRAM.
  Logged allocations failed with VK_ERROR_OUT_OF_DEVICE_MEMORY on heap 2.
  The current fallback put 50.57 MiB of vertex and 23.68 MiB of index
  allocations on host heap 1. No particular background app was identified as
  the owner. These samples do not establish an SDK leak.
- The experiment tried ordinary device-local storage before system memory
  when mapped local storage failed for mesh buffers of at least 16 KiB
  outside a render pass. It uploaded via one-shot transfer buffers. Reusing
  the small update cache for the initial bulk uploads crowded out hot size
  classes and increased allocation churn. Keep the two lifetimes separate.
- Vulkan Auto, GPU Scene, 1600x900 windowed, VSync off, saved post effects
  and shadows retained. Camera (-3.91369,1.57924,5.17876), direction +X
  toward the forest, 620 warmup and 720 measured frames. Both runs logged
  allocations. With GPU timing disabled, throughput went from 64.2 to
  310.8 FPS. CPU submit wall median
  14.78 to 2.47 ms includes backpressure. Platform gap 0.59 to 0.56 ms
  includes presentation and other loop work. Separate GPU timing runs
  measured 18.76 to 1.31 ms medians. These intervals overlap. Final RGBA
  captures matched byte for byte in both pairs. At the saved Start direction
  (0.77719,0,-0.62926) separate runs of different lengths measured 72.9 and
  356.7 FPS, also identical final captures. The earlier 400+ FPS report has
  no matched baseline here. See local summary.csv and the benchmark logs.

## 2026-12-17 SDFGI GPU mesh tracing, moving cameras and relighting

Local implementation pair: engine `dev_feature_opt_sdfgi` at `2bd4ae88fdc8`
and SDK `master` at `113a40f79940`. Use matching materials and shaders.
Comparison baseline was engine `58a07da633d8` and SDK `337e7f18ffce`.
The user builds the SDK. No vulkanDrv, saved scenes or user asset edits.

- Set Min cell size and GPU grid size at Project Properties → Render → SDFGI
  or override in WorldSetting → SDFGI. Defaults are 0 (auto) and 64.
  For TestSDFGI try spacing 1, 128 and 0.125 with GPU near field and Voxel
  visibility enabled, Near surface cards and Shared voxelization disabled.
  Apply and save only intentional scene overrides. No rebake for these knobs.
  Two independent GPU levels may use 128³. CPU and shared layouts stay 64³.
  The visibility lattice remains separate. Mesh distance working storage
  grows from about 14 to 112 MiB. See docs/SDFGI.md for fallbacks.
- Occupied cell centers previously swallowed probes close to real floors.
  Refine the last distance jump against the two candidate triangle planes,
  bounded to their source cells. Anchor the planes to the mesh snapshot for
  exact scroll/rebuild agreement. Keep independent owner pairs in R32UI
  images. CopyOwners is for the comparison test only. SDK diagnostic modes
  9–12 expose near distance cells and mesh albedo, world normals and emission.
- Bound tracking of compact scenes to retain fine coverage. Carry the actual
  center through cascade blending. Stabilize low visibility weights with
  same-side diffuse support. No extra per-pixel probe taps or trace rays.
  The local Godot source identifies itself as 4.1.0 dev. Its 128³ cascades,
  17³ probes and integration history differ from our 16³ probe layout.
- Avoid voxel rebuilds on sky-only and equivalent mesh updates. Light changes
  favor visible opaque bounds while leaving ongoing work a share of the
  existing update budget. Advance the interleaved rays, keep limited filtered
  history for the first new visit and replace it with a fresh pair.

Verification on this machine with Java 25

- 46 focused JUnit tests passed. TestSdfGiClipmap matched complete rebuilds
  on OpenGL and Vulkan, 84 frames each at 64³ and 42 each at 128³.
  TestSdfGi restored both APIs at 128³. Partition bright/dark 114.19/0.95.
  Independent SDK field and AWT preview checks passed. No SDK build or launch.
- Forward Vulkan, TestSDFGI.j3o, 800×450, spacing 1, 256 probes × 64 rays,
  moving 128 frames. Maximum consecutive linear indirect luminance change
  on the lower cube at (-1.704, 1.58, 1.45) was 0.006535 before, 0.000198
  at 64³ and 0.000094 at 128³. For a 1.8 rad turn in 48 frames the last
  post-stop indirect image change over 0.01 mean absolute 8-bit levels
  moved from frame 44 to 5 on both sizes. This is a fixed camera test.
- Offscreen Vulkan TestSdfGi moving six-instance run at 1600×900, second
  enabled stage, 480 samples. GPU median/p95 in ms was 0.1699/0.1909 before,
  0.1697/0.1913 at 64³ and 0.1760/0.2046 at 128³. Submission medians were
  0.1968, 0.1964 and 0.2515 ms respectively. P0 Windows presentation and
  interactive SDK FPS remain unmeasured. Profile large scrolling scenes separately.
- Local comparison page in build/sdfgi-scroll/SDFGI-Dec17.html. TestScene2
  replay temporarily disabled baked lightmaps in memory because some sidecar
  files were unavailable. Recheck with the full asset set. At spacing 2 some
  dark blocks remain. Isolate direct shadows before tuning GI further. The
  floor seam and green wall shadow steps respond to directional shadow map
  range, resolution and bias. No scene shadow defaults changed.

## 2026-12-17 GPU Scene CullAndCompact optimization plan

[Profiling boundaries, optimization experiments and regression commands](docs/GPU_SCENE_CULL_AND_COMPACT.md)
were documented against engine `58a07da633d8`. This is planning only. No runtime
changes or new benchmark results. The compatible implementation pair remains
engine `e5136f9a68ff` and SDK `b00c46ba7d2d`.

- Measure each preparation round before changing the algorithm. Basic culling,
  LOD selection and visible instance packing share a dispatch. Indirect command
  compaction is optional and separate.
- Compare full-batch Hi-Z retesting with candidate ID reuse. Check visibility
  after disocclusion, instance history and fallback paths. Use the Windows P0
  baseline to separate CPU submission, GPU rendering and presentation.

## 2026-12-17 SDFGI camera motion, thin walls and interleaved probe history

Local implementation pair: engine `dev_feature_opt_sdfgi` at `e5136f9a68ff`
and SDK `master` at `b00c46ba7d2d`. Not pushed. No vulkanDrv, J3O or user
asset changes. SDK builds belong to the user. Refresh engine classes and
resources together, including Update.j3md and the shaders. The SDK now groups
scene controls under WorldSetting and frames the Post processing sections.

- The independent GPU path uses 4 to 8 cells per probe interval at level zero.
  Each subsequent pitch doubles, including the CPU far level. At spacing 2
  this gives 0.25, 0.5 and 1. Compact axes can retain a seven-cell halo
  as the camera moves. The middle field encloses the fine grid. Single-model
  card lookup reuse is bounded by the table's coverage and residency.
- Voxel visibility propagates from eight corners in shared memory on changed
  blocks. Solid surfaces receive from facing air only. The receiver rejects
  back-side probes, uses same-side diffuse for unreliable visibility and
  borrows a coarser level for incomplete coverage. No extra per-corner reads
  were added. Directional distance moments favor nearby blockers.
- With positive hysteresis the producer interleaves directions across two
  visits, integrates nine SH coefficients, filters the diffuse bands and
  outputs the existing atlas. Extra history is 3.56 MiB per cascade. Zero
  hysteresis disables pairing. Two cold sweeps cover every cascade before
  switching to the normal schedule. See docs/SDFGI.md for use and defaults.
  The local Godot reference identifies itself as 4.1.0 dev. Our bounded pair
  and exponential history differ from its longer running sum. Coarser data
  is borrowed during evaluation rather than copied to the fine history.

Verification

- 42 targeted core and plugin tests passed, including grid scheduling, nested
  scroll bounds, cached record reuse, scene overrides, streaming and moments.
  The Vulkan TestSDFGI.j3o replay with spacing 2, 16 rays, raw output and
  wallCheck=948,270,112,295 returned to an identical settled frame. Each of
  three moving camera runs sampled 55,684 projected wall points. No black
  samples in that region. See docs/SDFGI.md for measured residuals.
- At the matching push48 pose in the user's spacing 1, 64-ray voxel image,
  lower cube side luma median over 1,902 pixels changed from 54.87 to 75.01.
  The upper side median is 75.01. The 1600x900 reference matched the user's
  capture pixel for pixel. The ignored build/sdfgi-scroll/SDFGI-motion.html
  compares that experimental build with the current one. It is local only.
- Independent OpenGL and Vulkan TestSdfGi verification passed for both
  visibility modes (restore=0). Vulkan partition dark/bright red ratios
  were 0.31% voxel and 0% moments on the standard case. With spacing 2
  and 16 rays they were 0% and 0.11%. These checks do not exclude other leaks.
- With saved filters the TestSDFGI room returned with mean absolute drift
  3.17 sRGB8 codes. With AutoExposure disabled in memory on the same camera
  route, drift was zero. In TestSDFGI2 Forward, saved-filter return drift
  was 2.45 codes. Without AutoExposure it fell to 0.056 but the frame was
  extremely dark, so this is not a matched-brightness comparison. With all
  filters bypassed, Forward lit return drift was 0.289 codes (maximum 6).
  No exposure or post-processing settings were changed on disk.
- Compared engine 9bfcbaf4d (previous implementation cf94eaa6c0df) and
  this change on the moving TestSDFGI2 Vulkan TiledDeferredGPU benchmark.
  RTX 5080, 1600x900, spacing 1, 256 probes, 64 rays, independent near
  fields, surface cards, async far and voxel visibility. ABBA processes
  for each measurement, 300 warmup and 600 sampled frames per stage,
  off/on/on/off. Means of the four enabled stage summaries per build:
  offscreen GPU median 1.497 -> 1.528 ms, GPU P95 2.116 -> 2.116 ms and
  GPU P99 2.493 -> 2.633 ms. In the separate window test, submit 1.201
  -> 1.195 ms, loop FPS 630.0 -> 638.0 and frame P99 3.462 -> 2.848 ms.
  Window rates ranged 614-648 and 633-646 FPS. P0 presentation cost is
  included in the window loop and was not isolated from desktop composition.

Remaining limits

- The smaller outer grid trades range for near detail. At spacing 2 its
  width is about 64 units. Probe origins outside the field and rays which
  leave it are unknown. Check Coverage on open maps and streaming transitions.
  Thin features and oblique contacts can still show gradients. Lights that
  change every visit invalidate the pair repeatedly. No cross-engine visual
  parity or stable frame-rate guarantee. No SDK or Godot runtime was timed.

## 2026-12-16 SDFGI close surfaces, visibility changes and scene overrides

Local implementation pair: engine `dev_feature_opt_sdfgi` at `cf94eaa6c0df`
and SDK `master` at `4ddc7a98c211`. These commits have not been pushed.
The user owns SDK builds. Refresh the engine export with the matching
revision when building the SDK. No vulkanDrv or project assets changed.

- The independent near GPU field keeps 64 cubed cells, with 4 to 8 cells
  per probe spacing. The middle, far, CPU and shared layouts are unchanged.
  Receiver weights use the surface normal and relocated probe positions.
  The update shader reuses front-facing hits for a limited local diffuse
  return. This approximation can increase color bleed. It adds no second
  trace. The local Godot reference is 4.1.0 dev, not a release benchmark.
- With compatible grids, switching from voxels to distance moments now
  retains voxel visibility while the scheduled probes rebuild distances.
  Debug mode 7 exposes the incomplete data. Spacing and layout changes
  still require new history. Moving grids retain configured hysteresis,
  then converge faster when stationary.
- Active WorldSettings store sparse sdfgi.* overrides. Unset keys inherit
  the project. Overrides on a scene can opt in even if the project is off.
  See docs/SDFGI.md for the lifecycle, examples and sdfGiSceneReplay task.
- All 39 targeted engine tests passed. Standalone OpenGL and Vulkan smoke
  checks passed, including CPU, moments and shared voxel configurations.
  Replayed TestSDFGI and TestSDFGI2 near, far and in both directions. The
  separate Gradle Vulkan replay of TestSDFGI2 completed with seven captures.
  In the matching-layout visibility toggle test the first frame was
  unchanged instead of going black. A stationary sweep took 48 frames at
  256 probes per frame. The Vulkan partition dark/bright red ratios were
  0.21% (voxels) and 2.13% (moments).
- RTX 5080, Vulkan Forward 1600x900, TestSDFGI2, voxel visibility, spacing
  1, cards on, sharing off, 64 rays and 256 probes per frame. Compared with
  befa97b6f, black pixels fell from 11.67% to 0.11% near and 12.64% to
  0.29% far. This metric is exposure-sensitive. Offscreen CPU submission
  0.913 to 0.901 ms, GPU median 1.576 to 1.629 ms, separate window loop
  619.34 to 602.98 FPS. Windows presentation remains a separate P0 task.
  Results and command are in docs/SDFGI.md. Local captures and timings are
  under build/sdfgi-scroll and build/sdfgi-replay. No SDK or Godot FPS run.
- Remaining work: compare exposure and probe response on fast travel.
  Fixed-step replay midpoint sRGB8 MAE was 17.32, settled return 0.20.
  Check direct lighting and shadow bias separately for the white upper seam
  in TestSDFGI, absent in indirect-only. Recheck the new panel in the
  user's SDK build. Independent SDK tests are recorded in the SDK handoff.

## 2026-12-16 Fork branches and SDFGI setup

Use `lm165678/jmonkeyengine` branch `dev_feature_opt_sdfgi` together with
`lm165678/jmesdk` branch `master`. The engine's `master` predates the shared
voxelization API. The compatible implementation revisions are `56e349b36065`
and `ee9646fa9b8f`. Refresh the SDK engine export on the other machine with
`build-local-engine-sdk.bat` when the user builds the SDK.

Both repositories have a recommended baked-scene preset in `docs/SDFGI.md`.
All ten properties matched in the two guides. Both Java snippets compiled
against the engine. An isolated check parsed the preset, toggled sharing,
and restored the initial settings. This documentation pass did not rerun
GPU tests or build the SDK.

## 2026-12-16 Rolling SDFGI fields and stable probe diagnostics

Local pair is engine `56e349b36065` on `dev_feature_opt_sdfgi` and SDK
`ee9646fa9b8f` on `master`. No VulkanDrv changes or SDK builds.
The user owns SDK re-export and build. Existing local SDK binaries predate
the new settings API.

- Probe ray direction and sky sampling now follow each physical world slot.
  Incoming strips get priority, followed by replacement of provisional hits
  from staged surface uploads after the data settles. Coarse visibility
  keeps a weak endpoint candidate and a same-side diffuse fallback.
  Continuous eye-relative transition weights reduce jumps at grid edges.
  Forward gets depth-tested markers for modes 5–7. Mode 7 can reconstruct
  missing moments under freeze without changing stored irradiance.
- Voxel visibility omits moment integration and storage. The two GPU distance
  levels retain circular seeds and restrict propagation to affected shells.
  Groups of 64 triangles use GPU bounds. Optional `sdfgi.sharedVoxelization`
  uses packed fine face masks with GPU near fields and voxel occlusion.
  Default off. Keep separate passes as the reference for quality and timing.
- Read `docs/SDFGI.md` for script options, local Godot 4.1.0 dev sources,
  the two real scenes, measurements and limits. Engine compilation and 321
  tests passed. `5639de4ac` updates stale standalone sky intensity expectations
  to the existing unit default from `1b3148a1b` and checks 0.05 round trips.
  Both GL and Vulkan passed the 84-frame full-volume comparison, room and
  Forward checks at 1600x900. The two real scenes passed static lit and live
  marker checks with project filters. No project assets were modified.
- The dedicated Vulkan 8-cell scroll test on TestSDFGI2 dropped from 0.884
  to 0.230 ms without cards and from 1.165 to 0.274 ms with cards for the
  first distance level. Shared mode cost more on this route. Whole-frame
  GPU medians rose slightly while P99 improved. Windows P0 presentation
  separation remains open. See local `build/sdfgi-scroll` logs and captures.
- Remaining concerns include gradual return-path shading changes, a narrow
  bright line at the room seam, sparse directional sampling of small emitters,
  and larger streaming workloads. Recheck with representative world chunks.
  The new profile measures crossings, not a general frame-time guarantee.

## 2026-12-16 Selectable SDFGI fields, receiver quality and diagnostics

Compatible local implementation pair is engine `15f6e46d69bd` on
`dev_feature_opt_sdfgi` and SDK `c8238c22a6d7` on `master`. These follow
the merged baseline. This work has not been pushed. The engine includes
Forward and transparent receivers in `d8c9cb1de6ab`, distance moment and
sky corrections in `9be384ef1c37`, and the selectable field producers.
See `docs/SDFGI.md` and `jme3test.sdf.TestSdfGi` for settings and checks.
VulkanDrv and project scene assets are unchanged.

- The project default remains disabled. Enabled projects retain CPU distances,
  baked cards, the CPU outer field and moment visibility by default. The two
  GPU near levels can use existing cards or mesh color and emission. The
  separate CPU far level keeps baked cards. Async scrolls, directional SDF
  contact shadows and 3D voxel visibility are independent options.
- The GPU path voxelizes triangles in compute. It reuses static input and
  cached volumes. Card mode keeps subcell distance seeds. Mode 8 inspects
  occupied cells in either render path. Nonresident near proxies or input
  limits can trigger fallback. Terrain still requires representative assets.
- Passed 153 core and 68 plugin tests, including async scroll, teleport and
  option round trips. GL and Vulkan passed 1600x900 room and partition runs,
  mixed and unbaked surface paths, camera return, Forward transparency,
  half deferred, shadow receiver and exact disabled image restoration.
  Earlier terrain checks included a teleport to 8192. SDK validation used
  isolated settings and AWT tests only. No full SDK build or launch.
- Windows RTX 5080, moving Sponza, Vulkan 1600x900. GPU near + cards,
  async far and voxel visibility measured 0.787/0.834 ms GPU medians
  and 1.71/1.86 ms P99. Window runs recorded 1143/1172 FPS on and
  1366/1861 off. Resolve/Present were not isolated. Follow roadmap P0
  before attributing window FPS differences to rendering.
- Remaining work includes the one-bounce interior darkness, thin-wall leakage,
  grazing shadow bias, no texture maps on the mesh-only path, heavy triangle
  expansion on invalidation, and verification of large streamed scenes on
  other devices. The HDR readback change affects the example only. No claim
  of performance superiority over Godot or of completed roadmap tasks.

## 2026-12-15 Merged development baseline

Use engine `0bd52303dd58` with SDK `506132bc7b6b` on `master`. The branch
pairs below describe the individual features before integration. Start new
work from the updated master of each fork.

- Engine master merged `dev_opt_12_15` first and `dev_feature_sdfgi` second
  (`79062e7f8ea7`). The following change only updates the profiler test
  through the GUI root so attached controls inherit material overrides.
  The original layout and input assertions remain in place.
- All 174 selected tests passed across core (73), plugins (66), VT (30),
  terrain (1) and JBullet (4). OpenGL and Vulkan both passed the full
  resolution SDFGI room and terrain checks. Both restored the original
  room with zero pixel delta and streamed out to x=8192 and back.
  The fullscreen timings below predate this merge. No VulkanDrv changes.
- The SDK kept both preview teardown paths. Standalone settings, VT,
  AWT/OpenGL SDFGI and physics checks passed. Refresh the engine before
  the user builds the SDK. Verify the integrated IDE and Vulkan editor
  separately. External TestGame assets remain outside the forks.

## 2026-12-15 SDFGI software tracing and streaming

Pair engine `9b82a6deab42` on `dev_feature_sdfgi` with SDK
`2407e727a75d`. See [SDFGI](docs/SDFGI.md) for the controls, architecture,
limits, commands, complete timing table and image comparisons. The earlier
estimate is historical. The local Godot checkout identifies as 4.1.0 dev.

- Off by default. SimpleApplication loads the jme3-plugins provider before
  simpleInitApp. Keep its service entry alongside VT. The SDK Render panel
  edits 13 properties. Deferred Lit has seven Visualize modes plus reset,
  freeze and a temporary preview. Default spacing 1, three 16³ cascades,
  256 probes per frame, 64 rays, full resolution, optional soft GPU feedback.
- Rigid roots use SDF and matching surface bakes. SdfGiScene maintains a
  CPU-composed three-level circular distance field, bounded refinement pages,
  adaptive candidate table and card atlas. SdfGiWorld and SdfGiStream add
  detached static proxies. Compute traces and shades hits on demand using
  up to eight lights. Deferred PBR receives single-bounce diffuse with
  distance moments, relocation, temporal history and sky occlusion. Existing
  baked receivers retain priority. No VulkanDrv or backend changes.
- 66 plugin and 47 core tests passed. The two SDFGI room paths (full and
  half), terrain route through x=8192, Sponza and asynchronous budget checks
  passed on GL and VK. Sponza original, off and disabled 640×360 captures
  are byte-identical. SDK standalone settings, service discovery and AWT/GL
  passed. The SDK was neither built nor launched. Full IDE and Vulkan editor
  integration remain unverified. These diagnostics use an isolated allocator
  fallback due to local optional SaferAllocator native loading failures.
- Windows RTX 5080, Sponza 262267 triangles, 2560×1440 fullscreen, VSync
  off. VK old / project off / enabled was 1031.72 / 1025.44 / 736.75–767.27
  FPS. GL was 1014.30 / 1014.83 / 661.07–661.34 FPS. Separate GPU cost rose
  by 0.425 ms VK and 0.492 ms GL. VK half resolution was slower here. GL
  after a toggle reached 998.26 FPS in one segment. Keep Windows P0 phase
  separation. Vulkan Present has no independent sample in this test.
- Original TestGiProbeInterpolation GL produced the same 128 values on
  both revisions. RgiOriginalMain Vulkan still fails phase 14 at the baked
  volume boundary on both `15c188672aff` and this implementation, reference
  102 versus 0. The process exits 0 despite the assertion. Keep the original
  oracle. See the 2026-12-12 record. The original GL half switch passed.
- Profile cold start, teleport spikes and large multi-asset worlds next.
  Complete model bakes are the streaming unit. Missing chunks may expose sky.
  Recheck thin surfaces, high overlap, precision at large coordinates and
  dynamic blockers. Multi-bounce, skinned occlusion, specular SDF tracing,
  automatic origin rebasing and a persistent lit-card cache are outside this
  implementation.

## 2026-12-15 Character implementation pair

Use engine d23d745383a8 (dev_opt_12_15) with SDK ec345e7d05a1 (master).

## 2026-12-15 Shared FBX rigs, legacy foot placement and character collision

Refresh the engine before the user builds the SDK. No SDK product build or launch.
The SDK groups FBX skins by source bone identity and preserves per-mesh inverse
bindings. Existing J3O files stay split. The engine mirrors legacy ground chains
only across matching animated skins. Use + Foot IK to author the full set.
See SDK docs/ANIMATION_RIG_IK.md for Enabled, Simulate Physics, Capsule bottom Y
and Max Penetration Depth. Both editor and game need the patched Minie classes.
An initial incline check adapts the fitted capsule tolerance at activation only.

Windows checks passed 27 engine tests, native ufbx shared/independent skeleton
and J3O round trips, AWT/OpenGL rig and physics previews, collision-only dynamic
contact, mode switching, reset and capsule offsets. On a private TestIK scene
copy, collision-only drift was zero over 600 frames. Simulated slope drift
stopped after settling. The sampled Idle soles were within 2 mm at the saved
pose. Place the root close to the floor. IK cannot correct arbitrary height.
External TestGame assets were unchanged. Full IDE interaction remains untested.

## 2026-12-15 Compatible engine and SDK revisions

Use engine `1e0db10c04b4` on `dev_opt_12_15` with SDK `a881542d28be` on
`master` for Foot IK, character import, the VT pool settings and profiling.
These are the implementation commits for the entries below. Later handoff
commits only record the pair. On another machine, select the engine branch
before refreshing the local engine export and building the SDK. The user
owns both steps. The TestGame assets and backups are outside these forks.

## 2026-12-15 Automatic ground placement for humanoid rigs

Pair the working tree based on engine `15c188672aff` with SDK `3a1771a85960`
plus both sets of Foot IK changes. Refresh jme3-core and jme3-terrain
together. The optional JBullet adapter lives in jme3-jbullet. The SDK uses
its own Minie adapter. The user owns engine export and SDK builds.

- In Animation editor > Rig / IK choose **+ Foot IK**, inspect both chains,
  choose a ground mode, save the J3O and place it near the floor. See the
  SDK guide `docs/ANIMATION_RIG_IK.md`. The wizard sizes probes from the
  skeleton and accounts for subsequent actor scaling. Split skins under
  one composer get matching constraints. Only identical rays within that
  solve share a result. Check sole height, knee direction and pivot for
  unusual rigs. Foot placement adjusts the pose, not the actor's location.
- Auto uses the bound FootGroundQuery or the nearest ancestor provider
  before falling back to scene collision. Terrain restricts hits to
  TerrainSurface. Scene Collision ignores physics. Physics requires a
  provider and releases contact on misses. Legacy ground paths still use
  Custom Node. Rebind explicit providers after loading or cloning.
- Isolated JUnit on Windows passed 26 tests, including duplicated skeletons,
  old paths, per-frame ray reuse, TerrainQuad and JBullet. A private copy
  of TestGame's Paladin Idle.j3o with eight ankle constraints was saved,
  reloaded and sampled on a sloping TerrainQuad under a nested parent at
  scales 1, 0.5 and 1.8. All four skins matched. Isolated SDK AWT/OpenGL
  checks covered authoring, undo/redo, save/reload and Minie preview.
  No full SDK build, launch or NetBeans drag-and-drop test was performed.
- The old TestGame Paladin had a raw height of 172.547 while the initial
  posed height was 1.725. Only the skinning transforms contained the 0.01
  unit conversion. Three of four raw part bounds were outside a test camera.
  Current Windows x64 SDK ufbx imported a synthetic 172.547 cm skin with
  matching 1.72547 m bounds before and after serialization. This cannot
  retroactively fix an old J3O. The source FBX was unavailable.
- At the user's request, backed up and repaired the four external TestGame
  Paladin assets (Idle, Walk, Attach1, Paladin). Rebased bind vertices and
  inverse bindings together, bounded each part across its clips, and replaced
  four oversized per-skin controls per file with one disabled root Minie
  CharacterControl. The local backup is in Projects/Backups under
  TestGame-Paladin-20261215-174824. Transfer the assets separately from Git.
  After write-back, the four files passed link, rig, transform and Minie
  floor checks. Across 550 sampled poses the maximum vertex discrepancy
  was below 0.000001 m. Foot pivot settled about 0.013 m below a flat floor
  in the 60 Hz test. OpenGL 4.3 offscreen Idle showed all equipment with
  normal frustum culling. The existing Idle rig still uses ../Ground.

## 2026-12-15 Project VT pool limits, growth and F6 counters

These working changes pair engine `dev_opt_12_15` based on `15c188672aff`
with SDK `master` based on `3a1771a85960`. Refresh both jme3-core and
jme3-virtual-texturing in the local engine export before the SDK build.
The user owns those steps. No SDK build or installation was performed.

Project startup and the SDK preview share VtPoolSettings. The defaults in
`assets/VT/project.properties` are poolSide=32, budgetMiB=256,
uploadsPerFrame=8, autoGrow=false and maxPoolSide=64. A key such as
poolSide.DXT5=16 overrides the initial edge for that format. Color spaces
and page sizes remain separate pools. Budget counts atlas payload across
the state's viewports, excluding page tables, staging and driver overhead.
Only a pageSize change rebuilds existing packs.

Automatic growth handles pinned roots at registration and sustained
pressure on full pools while rendering. Atlas migration keeps page
coordinates and sampler identity. Growth stops at the byte, device,
page-table or configured edge limit. Pools do not shrink until released.
Growable runtime terrain pages use asynchronous readback to preserve a CPU
copy. Growth can cause a frame spike. Fixed pools retain the direct GPU path.

F6 shows VT per viewport above the timing tree. Occupancy is resident slots
over current capacity. Miss rate includes prefetch and repeated requests.
It and the page payload rate use half-second deltas. Evictions are cumulative.
F6 off leaves null checks and existing streaming counters, with no metric
sampling or additional GPU queries. For timing comparisons apply the P0
Windows baseline and separate submission, GPU execution and presentation.

Direct Java 11 compilation covered the changed core classes, VT and
TestVirtualTextures. The Java 17 test suite passed 80 cases across VT,
DetailedProfilerTest and FrameGraphTest. An isolated Windows OpenGL 4.3
run on RTX 5060 Ti with BrickWall_dxt5.dds at 1600x900 grew from 2x2 to
3x3 with profiling. A second run without profiling requested bindless and
the page overlay, grew to 4x4 and restored the compared pixels exactly.
VtPreviewBindingSmoke passed. No Vulkan or native runtime terrain growth
check, and no frame-time benchmark. The Bloom overlay item below is open.

## 2026-12-15 VT Pages overlay follow-up

Pending only. The [VT checklist](RENDERING_QUALITY_ROADMAP.md#虚拟纹理vt模块重构2026-11-22)
records Bloom affecting page borders and labels in TestScene8. Evaluate
depth-tested marks before post-processing and a separate debug composite
after it. The current overlay still runs before the first post filter.

## 2026-12-15 VT timings in the detailed profiler

Engine `dev_opt_12_15` based on `15c188672aff`, SDK `3a1771a85960` unchanged.
Use the updated `jme3-virtual-texturing` module with the existing core profiler.
F6 shows model discovery under VirtualTextureAppState when needed. Expand
PreFrame / VirtualTextures for requests, feedback collection, scheduling,
optional runtime terrain work, uploads, page table publication and material
switches. These segments measure render-thread work and associated GPU
commands. They exclude asynchronous worker time. Direct postFrame uses
scopes for Compact and Readback. FrameGraph already times its own passes.
With profiling off, VT still streams and skips the new timing calls.

The offline Gradle invocation failed during generated catalog compilation.
Direct javac compilation of the VT module with --release 11 and tests with
--release 17 succeeded. JUnit ran 64 tests across VT, DetailedProfilerTest
and FrameGraphTest, all passed. NullRenderer checks covered profiling off,
warmup, park/resume, compute and non-compute feedback, query pairing and
scope recovery after readback failure. No SDK build or physical GPU run.
Check F6 with a streaming scene on the target GPU before comparing timings.

## 2026-12-15 Detailed profiler panel width

Engine `dev_opt_12_15` based on `15c188672aff`, SDK `3a1771a85960` unchanged.
The F6 DetailedProfilerState panel now uses up to 640 px, keeps CPU/GPU
times on the right and clips long names before the timing columns. Narrow
views stack the summary above the list. Profiling and sampling are unchanged.

Targeted Java 11 compilation and both DetailedProfilerTest cases passed.
An isolated bitmap-font layout check covered 320, 400, 480, 640, 1600 and
1920 px widths, resizing before the first sample, long names and 30 nested
scopes. The name-to-time gap was at least 10 px. No SDK build or interactive
window check. Verify F6, scrolling and selection in the next game run.

## 2026-12-15 Embedded character IK

Pair engine `04c739b1ccbf` with SDK `32c3fd1fd756`. See SDK
`docs/ANIMATION_RIG_IK.md` and the CharacterRig Javadoc.

- AnimComposer reads the embedded CharacterRig and initializes an independent
  solver per instance on the first logical update. A stored graph starts for
  rigged actors unless the application already selected an action. No setup
  calls are required for fixed targets or uniquely named descendant slots.
  Bind unrelated external objects on the scene thread with bindRigTarget.
- Two-bone, look-at and FABRIK constraints run in list order after layers
  and root motion. Ground contacts use Y-up scene raycasts against a selected
  subtree with optional lock and shared pelvis compensation. Check getRigIssue
  for invalid skeletons, cyclic attachments or missing markers. AssetLinkNode
  saves edited rig definitions and driving graphs per linked instance.
- Offline `:jme3-core:test --tests 'com.jme3.anim.*' --tests 'com.jme3.scene.AssetLink*'`
  passed 165 tests including 14 rig tests and three existing lightmap tests.
  Covered separate scene links to one source, clearing, clone isolation,
  parameter-driven Idle to Run beneath a masked layer, same-frame attachments,
  pose restoration, limits, pole direction and foot contact.
- The SDK standalone check loaded and round-tripped a real robot J3O copy.
  No SDK export, build or launch. The next stage in the design covers Minie
  physics ownership, blending and a programmable control graph. These are
  pending. Keep a single writer per joint when using external physics.

## 2026-12-15 GPU batch lifetime during preview changes

Pair engine `489db93ceece` with SDK `3b3aa0c372c4`.

- Managed shadows keep their packed buffers across catalog notifications when
  the effective caster mesh, material, eligibility and alpha inputs still match.
  Per-draw buffer revision and LOD checks still handle real edits. GPU Scene,
  shadow batches and the VT overlay retire their own imported buffers through
  the renderer when there is no native object ID for ordinary dispose tracking.
  Source meshes stay owned by the application.
- No changes to the drivers, retained draw logic, RenderQueue, ViewPort or
  TiledDeferredProcessor. Viewer mode selection lives entirely in the SDK.
- Offline targeted ShadowManagerTest, FrameGraphTest and GpuScene tests, VT
  suite and example compilation passed. The new shadow test checks catalog
  changes and exactly-once retirement of three packed and two command/data
  buffers. Visible 1600x900 Vulkan TestScene6 diagnostic loaded 103 surface
  materials and 103 lightmaps. Before and after recreating the VT session it
  reported 103 VT table and debug bindings, 527 imported shader buffers and
  zero page failures. Separate OpenGL/AWT mode and minimize/restore check passed.
- The reported allocation failure was not forced. Windows memory pressure,
  full SDK device recreation and long runs remain to be checked. VT preview
  still swaps variant materials within Lit/VT Pages draws. Its cost is separate
  from the viewer's non-lit overrides. Existing direct-buffer cleanup warnings
  were visible during native diagnostics. No FPS or presentation claims.

## 2026-12-15 VT page overlay and project depth policy

Pair engine `2b53fae18431` with SDK `e181a77902cf`.

- On the application thread call `VirtualTextureAppState.setPageOverlayEnabled(true)`
  or use the same API on an attached `VirtualTextures` session. Set false
  to restore normal rendering without flushing pages. Default off. The new
  checked-in `VT_PAGE_DEBUG` defines are limited to Forward/GBuffer techniques.
  Custom VT materials can follow `MatDefs/VirtualTexture/Custom.j3md`. The
  shared lookup records the first resident virtual X,Y per fragment, with
  colors by mip, orange for parent fallback and yellow-green borders. Tiny
  labels are suppressed. A per-view SSBO uses 16 + 4 * width * height bytes.
  `VT/PageOverlay` consumes marks before the first post filter without CPU
  readback or a second scene draw. No driver changes. Late alpha discards
  can leave marks and blended layers are not isolated.
- Main viewport reads `Render/project.properties` at startup. Priority is
  explicit `setDepthPrePassMode`, project `depthPrePass`, then Auto (active VT
  recommends OpaqueAndMasked). Null clears the explicit override. Disabled
  suppresses the depth prepass even with VT. OccludersOnly needs GPU Scene.
- Verified 30 core tests (FrameGraph and settings), 32 VT tests, examples
  compilation. A same-name, same-length rebake with a new modification time
  invalidated only the lightmap pack. Source size/time are not a content hash.
- `TestVirtualTextures` with `-Dverify=true -DpageOverlay=true -Ddds=stone.dds`
  on Windows RTX 5080, visible 1600x900 GL and Vulkan. Forward Unshaded
  and `-Dpath=TiledDeferredGPU -Dmodel=PBRLighting -Dfxaa=true` all showed
  lines and digits. Center RGB region had zero changed pixels after disabling.
  These are correctness checks, not P0 performance results. No MSAA or
  alpha coverage acceptance. See SDK handoff for isolated preview checks.

## 2026-12-15 Custom GBuffer world normals

Pair engine `67a05d97b116` with SDK `770a20903aa2`.

- Use the GBufferWorldNormal fragment terminal or import
  `Common/ShaderLib/Deferred/CustomGBuffer.glsllib` in a DEFERRED_GBUFFER
  fragment shader and call `writeGBufferWorldNormal(worldNormal)` after
  `writeGBuffer(...)`. Signed unit XYZ goes into gbuffer1.xyz. Zero input
  falls back to +Z. The fourth channel is independent. See
  `jme3-examples/src/main/resources/Materials/Tiled/WorldNormalNodes.j3md`
  and `WorldNormal.j3md`. Lighting and PBRLighting are unchanged.
- Only declare `GBufferNormal WorldSpace` at MaterialDef scope when all
  custom variants guarantee this layout. Post-processing reuse also requires
  `FilterPostProcessor.setUseDeferredNormals(true)` on the render thread.
  Omit the declaration for custom layouts like CustomLambert (RT3).
- 42 selected engine tests passed. TestDeferredNormals with `-Dverify=true`
  and with/without `-DcustomNormals=true` passed on Windows in visible
  1600x900 OpenGL Deferred and Vulkan TiledDeferredGPU windows. Maximum
  channel delta was zero on the flat panels. The custom run also checked
  the signed direction, normal length, W and fallback with CustomLambert.
  This does not imply normal-mapped and geometry normals are identical.

## 2026-12-14 VT activation on an ordinary loaded scene

Pair engine `6b66b0027d8e` with SDK `674b76b7b24d`.

- VirtualTextureAppState keeps full textures visible during pack discovery.
  Up to four workers verify deduplicated packs. The render thread publishes
  them in scene order. Coarse J3O placeholders still require immediate setup.
  Compatible whole GPU Scene batches retain their packed meshes. Partial
  replacements and incompatible changes use the existing rebuild path.
- 90 selected tests passed. Both visible 1600x900 backends passed VT and
  64-texel TestVirtualWorld switching checks. See
  [measurements](docs/virtual-texturing/VT_IMPLEMENTATION.md) for timings.
  Activation still costs about 50 ms with matching Vulkan PSOs. Profile
  remaining first draws and cold loads separately. SDK unchanged.

## 2026-12-14 Project VT, terrain streaming and independent depth tests

Pair engine `1abc6184726f` with SDK `674b76b7b24d`.

- The optional VT module registers a ProjectAppStateProvider. Place
  `VT/project.properties` on the asset classpath with `enabled=true` to
  activate before simpleInitApp or attach VirtualTextureAppState explicitly
  before loading a model. Standard DesktopAssetManager J3O loads can use
  coarse placeholders without mutating regular cached assets. The game
  option in WorldSettings can inherit, enable or disable VT per scene.
  A scene-only opt-in first loads ordinary textures. Disable between frames
  after background model loads finish. Restoring full images can block.
- ProjectPagePacks stages a rebuild on page size changes (64/128/256,
  default 128, four texels of border per side). Use compatible assets and
  engine together. Older packs still read as 128. Lod bias defaults to 0.
  All five terrain definitions declare VT sampling. VirtualTerrain stores
  RVT source and adaptive settings on a square origin-centered XZ surface.
  AVT still reserves logical feedback addresses for the full range.
- SceneDepthTests.glsllib guards early tests for read-only equal-depth
  color draws independent of VT. Keep alpha discard for coincident surfaces.
  Uncovered masked draws and depth writers keep normal coverage tests.
  No OpenGLDrv or VulkanDrv modifications.
- Windows RTX 5080, visible 1600x900. 87 selected engine tests passed.
  TestDepthPrePass, TestDepthMaterialInputs, TestVirtualTerrain and
  TestVirtualWorld ran on OpenGL and Vulkan. Renamed the grid variable in
  Encode.comp to avoid shadowing the output block array during PreFrame.
  The world example exercised three page sizes. Repeated the 64 case after
  the final shader change. See [measurements](docs/virtual-texturing/VT_IMPLEMENTATION.md)
  for non-VT capture parity, time distributions, PSO trials and limitations.
- Keep existing feedback policy. Priority experiments had mixed results.
  Remaining checks include OpenGL page churn, small-pool recovery, render
  thread LRU costs, first activation, real content, cold start, more GPUs
  and integrated SDK use. The user owns SDK builds.

## 2026-12-14 VT page pressure and opt-in deferred normals

Pair engine `2a1494ca3cfb` with SDK implementation `72ab29045f7d` (unchanged).
Compare against engine `93926a0b90cd`. The depth input and buffer fixes are
in `f86355c123a8`. No SDK build, installation or launch. See
[the VT validation log](docs/virtual-texturing/VT_IMPLEMENTATION.md) for
per-phase timings, workload details and outstanding checks.

- Register custom samplers with `VirtualTextures.registerSlot` before
  discovery. See TestVirtualTextures and MatDefs/VirtualTexture/Custom.j3md.
  Feedback workers track recent demand and order page requests. The render
  thread still owns LRU changes and dispatches asynchronous reads. Under
  pressure, admissions are bounded by eligible slots and outstanding work.
- `FilterPostProcessor.setUseDeferredNormals(true)` enables shared
  view-space shading normals for compatible Lighting and PBRLighting draws.
  Default off because normal maps can change the result. Unsupported models,
  mixed coverage and MSAA keep the existing fallback. TestDeferredNormals
  checks the shared path and fallback within the GBuffer lifetime.
- Windows RTX 5080, visible 1600x900. VT-off pooled ABBA changes were
  +4.61 FPS OpenGL and -5.54 FPS Vulkan with matching captures per backend.
  OpenGL presentation varied between runs. With VT enabled, Vulkan turn
  and teleport P99 rose slightly. First activation remains a CPU stall
  on both revisions, up to 334 ms OpenGL and 2569 ms Vulkan on this one.
  Profile discovery, pool setup and first material/pipeline use separately.
  Check small-pool recovery and OpenGL churn before tuning further.
- The engine selection passed 349/351. Both OpaqueComparatorTest failures
  reproduce on the baseline. Rerunning without that five-test class passed
  346/346. Large-world, OS-cold, additional GPU and SDK checks remain open.

## 2026-12-14 Vulkan depth inputs and direct buffers

Engine baseline `93926a0b90cd`, SDK implementation `72ab29045f7d` unchanged.
Use TechniqueDef for technique names, MaterialParams for shared bindings
and VtParams for session parameters. The Java depth technique name may
be changed independently of the depth texture binding. Keep material
declarations and sampling branches explicit in the checked-in J3MD/GLSL.

Tracked standard depth material inputs are reusable by default. Launch with
`-Djme.vulkan.reuseDepthInputs=false` to isolate the older automatic-only
optimization. Use `-Djme.vulkan.reuseDepth=false` to disable both. The
adapter uses the existing bounded draw cache and tracked dependencies.
Unsupported inputs still draw normally. No change to VulkanDrv replay.

TestDepthMaterialInputs passed Forward and TiledDeferredGPU on OpenGL and
Vulkan in visible 1600x900 windows with `-Dverify=true`. Four 3000-frame
Vulkan Forward runs (old/new/new/old, 576 draws, --depth-inputs, VT off)
matched capture hashes. Separate profiled depth CPU/GPU averages in ms
were 0.7541/0.03969 before and 0.6927/0.03972 after. Whole-frame submission
medians were 1.4765/1.4059/1.3192/1.4787 ms, GPU medians 0.0468 ms and
presentation medians 0.1090 to 0.1097 ms. Synthetic workload only.

A separate Sponza trace found first-use zero-byte packed buffer allocations
and the Vulkan 4-byte unbound sampler fallback. Avoid the empty allocation
and scope the fallback to the upload. A 600-frame rerun had zero buffer
destruction errors. The global direct buffer allocator is unchanged.
319 selected engine tests passed. No SDK build or launch.

## 2026-12-14 Material-owned VT and shared terrain lighting

Pair engine `f740689cf136` with SDK `72ab29045f7d`.

Engine baseline `e01f34d24032`, SDK baseline `c56dedcc9513`. Use both changes
together. The SDK's local-engine check now requires the common VT sampler in
core and the streaming classes and compute resources in the VT module.

PBRLighting, Lighting, Unshaded and Terrain select VT in the checked-in J3MD
definitions and GLSL sampling sites. No build-time shader copies or runtime
source patches are needed. Discovery checks parameter types and 14 known
slot names, not material paths. Custom materials need the matching shader
branches. No session means ordinary sampling. Leave Vt parameters unset in
saved J3M files. The session owns temporary material instances and restores
the originals. Existing custom ShadingModelId assembly stays in place.

Terrain, HeightBasedTerrain, TerrainLighting, PBRTerrain and AdvancedPBRTerrain
support SceneDepth, GBuffer, environment and probe lighting. The first two
keep their original unlit base. The PBR pair shares one hole test between
color and depth. Mark hole materials with setOpaqueMasked(true). Compatible
dynamic terrain keeps diffuse probe GI in DeferredLighting with local
reflections. Ignore unused GiVolumeData placeholders only for a zero count.
Static lightmaps and incompatible inputs keep the per-material path.

Validation on Windows used 1600x900 windows only. No SDK build or launch.
274 targeted tests passed, including the previous GBuffer define order
regression in TechniqueGiSpecularOcclusionTest. Vulkan direct-buffer
release warnings remain. TestTerrainDepthGi passed on OpenGL and Vulkan
across four paths with both shared sets and single-grid multipass lighting.
The terrain diagnostic checks individual draws with GPU Scene disabled.
Eight VT smoke runs reported zero failed pages. Verified actual engine JAR
resources. No driver or Vulkan draw-reuse edits. Mobile remains untested.

See [VT measurements](docs/virtual-texturing/VT_IMPLEMENTATION.md) for
Sponza, timing splits and tail latency. With VT off, final captures matched
byte for byte per backend. Vulkan pooled difference was +8.36 FPS. OpenGL
changed sign on longer warmup and the presentation baseline varied. Repeat
under stable foreground conditions before claiming a +/-10 FPS result.
With VT on the fixed-camera maximum channel difference was 2/255.

## 2026-12-14 Vulkan SceneDepth submission reuse

Pair engine `1e594b88bfba` with SDK implementation `cb1e44016de0`.
Baseline engine `2a77d5a21d24`. No SDK build or launch.
See [VT and depth measurements](docs/virtual-texturing/VT_IMPLEMENTATION.md)
for test parameters, image differences and outstanding work.

The Vulkan adapter uses the existing bounded draw cache for SceneDepth
after shader selection when the standard logic needs only automatic
inputs. The view and indirect commands remain live. First use, sampled
and parameterized variants and custom logic retain material preparation.
Start a new process with `-Djme.vulkan.reuseDepth=false` to opt out.
The global prepared and retained options, core, shader files, OpenGL
and VulkanDrv are unchanged.

On the Windows RTX 5080, 1600×900 windowed Sponza with VT, profiled depth
CPU went from 0.0921 to 0.0670 ms. Fixed-camera long runs measured
CPU/GPU/present medians of 0.3980/0.4408/0.0839 ms before and
0.3720/0.4417/0.0836 ms after. Short runs varied widely. Investigate
rapid-turn P99 (1.0454 to 1.1153 ms). TestScene6 VT off gained 5.5 FPS
in aggregate and retained replay counts matched. Five depth modes passed
on both APIs with and without post effects. 211 targeted Gradle tests
and 4 readback tests passed. The wider Technique tests exposed an existing
GiEnvironmentSpecular define index mismatch (51 vs 55), reproduced with
the baseline jar. Vulkan direct-buffer release warnings also occur with
reuse disabled. Keep both issues separate from this change.

## 2026-12-14 Material-owned SceneDepth and VT feedback

Pair engine `87afb0d19901` with SDK `cb1e44016de0`.

Fixed-camera follow-up on that pair, Windows RTX 5080, 1600×900 Sponza,
TiledDeferredGPU, VT on, default hit cadence. Ran tools/vt/measure.py with
--fixed --pool-side 32 --uploads 16 --warmup 600 --samples 2400, first
Disabled then OpaqueAndMasked, then reversed. Separate whole-frame GPU
queries with no per-pass profiler. Pooled 4800 frames per configuration.
All times below in ms, CPU callback / GPU render / present medians.

| API | Prepass | CPU | GPU | Present | Mean frame | Frame P99 | FPS |
|---|---|---:|---:|---:|---:|---:|---:|
| GL | Disabled | 0.908 | 0.912 | 0.030 | 0.984 | 1.814 | 1016 |
| GL | OpaqueAndMasked | 0.657 | 0.520 | 0.029 | 0.774 | 1.517 | 1293 |
| Vulkan | Disabled | 0.458 | 0.580 | 0.094 | 0.715 | 1.354 | 1398 |
| Vulkan | OpaqueAndMasked | 0.529 | 0.440 | 0.092 | 0.783 | 1.487 | 1277 |

Both APIs saved GPU work. Vulkan throughput dropped despite this saving.
CPU callback time includes possible waits. Do not add these overlapping
times. No fragment-invocation, cache or DRAM counters were collected.
Check those and CPU draw preparation before assigning the gain to bandwidth.

Use the matching SDK IsOpaqueMasked editor. See
[depth policy, measurements and remaining issues](docs/virtual-texturing/VT_IMPLEMENTATION.md).
SceneDepth lives in each participating J3MD, including FoliagePBRLighting.
No runtime technique injection or material path whitelist in DepthPrePass.
The existing PBR color, GI and lightmap shader code is unchanged.
ViewPort.setDepthPrePassMode(null) uses the active VT recommendation or
the previous default. Disabled explicitly suppresses both depth paths.
Keep world-position offsets, discard, time and instancing identical in
custom depth and color techniques. Unsupported materials keep normal writes.

The VT feedback ring owns at most three GPU copies and three decoder batches.
Only the render thread mutates residency. Compact still uses the graphics
queue. The filter graph shares scene color, depth and compatible normals.
Verified the five modes with and without post effects in Forward and
TiledDeferredGPU on Windows GL and Vulkan. TestVirtualTextures capture and
TestVirtualTerrain passed. 117 targeted core, 18 VT, 2 plugin and 4 Vulkan
readback tests passed. SDK editor checks were isolated, with no SDK build.
Track GL upload churn, teleport latency and the isolated CPU spike noted
in the measurements. Retest other GPUs and actual cold storage separately.

## 2026-12-14 VT feedback and atlas follow-up

Pair engine `dcc6a2fc76fe` with SDK `747d015b2212`.
See [VT measurements](docs/virtual-texturing/VT_IMPLEMENTATION.md) for the
fixed-camera isolation and motion results. Keep the default eight-phase hit
pattern unless measurements favor useSparseHits(true). Vulkan still records
compute and graphics on one queue. The new block transfer is opt-in. The
prepared draw replay path, original material shaders, GI and lightmap code
were left intact. The SDK now has an optional, scoped 3DViewer preview.

17 VT and 44 FrameGraph tests passed. Windows 1600×900 checks on both APIs
covered transparent queues, 4K capture partitions, 16K–64K terrain, runtime
BC1/3/5 copies and hybrid session edits. Check full IDE use, other GPUs,
large production scenes, tail latency, local filtering differences and OS
cold disk behavior separately. No independent compute queue was implemented.
Vulkan fixed-view readback request cost averaged 0.102 ms CPU in sparse
mode. Investigate snapshot allocation and retirement separately from
PreFrame request handling before considering a dedicated compute queue.

## 2026-12-14 Optional virtual texturing

Pair engine `e756264ba8e2` with SDK `d223e146042f`.
See [implementation, usage, measured results and remaining checks](docs/virtual-texturing/VT_IMPLEMENTATION.md).
The module is opt-in. StreamedModel loads a file-backed model with deferred
ordinary textures. VirtualTextures.discover keeps existing material objects
for restoration. Use TestVirtualTextures, TestStreamedModel and
TestVirtualTerrain in jme3test.texture. The only driver extensions are
aligned BC region uploads. Vulkan draw recording and reuse are unchanged.

Page format v2 packs authored BC mips below the last regular tile into one
pinned page. A v1 file still opens and upgrades on the next explicit build.
The VT lighting shaders use early depth tests outside the discard and
masked variants. The ordinary shaders are unchanged.

Windows RTX 5080, 1600×900 window. Twelve unit tests passed. TestScene6 median
throughput changed by -1.11 FPS on GL and +1.47 on Vulkan with VT off.
Individual runs varied more. The retained sequence test had identical hit
and capture counts. Its linked Sponza lightmaps were stale, so a separate
RGBA16F receiver fixture verified UV2 sampling. The Sponza glTF copy had
69 DDS files and 103 geometries. Enabled streaming has measurable cost and
remaining localized differences. Six-face repeatability, terrain edits,
hybrid pages and restoration were checked on both APIs. Keep first-use
stalls, GL switching spikes, Vulkan allocator warnings, disk-cold traces,
large-world baking and the full SDK UI on the validation list.
No SDK build, export or launch performed.

## 2026-12-14 Vulkan queue experiment proposed

The [backlog](代办.md) records a possible overlap of shadow and GBuffer
rendering on separate graphics queues. The timings are hypothetical.
Any future experiment should verify GPU overlap and report submission,
rendering and presentation separately under the Windows P0 baseline.

## 2026-12-14 Paired Vulkan viewer revisions

Engine `08e1194c8` pairs with SDK `ed2974a04`. The SDK preview uses
`VulkanPanelContext` from this engine. Both revisions include the local
reflection changes below. Git diff checks passed. No new build or runtime
test was run for this pairing. Windows viewer presentation, repeated
close and reopen, and the shaderc scene comparison remain to be verified.

## 2026-12-14 Independent local and sky specular scaling deferred

The [engine backlog](代办.md) records the proposed Lighting split, extra RT
costs and an alternative that samples the sky in Lighting. No implementation
change. Engine `6be6575ed` and SDK `7d3e64d30` still use the combined gain.
The previous TestScene2 test reused the sky cube for a temporary local probe.
Check actual local captures and volume transitions before choosing a layout.

## 2026-12-14 Vulkan shaderc performance comparison

Engine `6be6575ed` plus local compiler change, SDK `7d3e64d30` unchanged.
Performance optimization keeps names and descriptor bindings for reflection.
Preprocessing and sources containing `push_constant` retain shaderc defaults
so unused unsupported push constants are still rejected. Changing the level
alone failed 29 of 49 tests. All 83 focused Vulkan tests passed with these
options. Pending TestGame Main.java comparison of HalfEvaluate, FullFallback
and image output at matched settings, separating CPU, GPU and Present.

## 2026-12-14 Local reflections with deferred probe GI

Engine `6be6575ed` pairs with SDK `7d3e64d30`. Compatible dynamic opaque
draws can now use Lighting GI with local probes, including local-only draws.
This supersedes the two old exclusion assertions mentioned in the default
render path notes. Local cubemaps are still sampled per draw. Their inherited
Light intensity (default 1) scales radiance before blending. Dynamic GI with
a ready EnvironmentLight applies the existing volume gain to the combined
reflection. With no sky the local gain stands alone. Static lightmaps keep
sky-only volume modulation. A local intensity of 20 compensates 0.05 only
at full coverage. No rebake or J3O migration is needed. One vec3 uniform
covers up to three selected local probes. No new type of target or pass.
Previously excluded batches may now use the existing seven MRT layout
and optional half-resolution reconstruction. The RenderManager lighting GI
switch restores material sampling while retaining the shared gain rule.

- 29 focused engine tests passed. OpenGL 4.3 isolated checks passed 168
  environment cases, 63 forced material cases and 184 occlusion cases.
  The standard Gradle launch logged a failed optional SaferAllocator native
  load. Final isolated runs omitted that optional jar. No Vulkan or SDK run.
- TestScene2 read-only A/B used the changed Java classes and shaders from
  `e92035658` vs this change with the same remaining engine, OpenGL RTX 5080,
  1920x1080 TiledDeferredGPU, fixed camera, scene FPP, occlusion on, no
  presentation. Saved Static scene has no ready enabled local probe and
  103 missing external lightmaps on both versions. Its GPU median stayed
  near 1.18 ms. Dynamic in-memory copy added one 50-unit local probe using
  the sky cube. Full GI changed 5 to 7 MRT, GPU ~3.60 to ~2.42 ms.
  HalfEvaluate now runs when requested, GPU ~2.56 ms. Pre-change both
  settings used material GI. New vs old full-path throughput was 199 vs
  154 FPS then 152 vs 137 FPS with reversed order and longer warm-up.
  CPU submission varied widely. No window FPS guarantee. A synthetic
  single full-screen receiver instead cost 1.22 ms in material vs 1.49 ms
  in full Lighting and 0.84 ms in half Lighting at gain 0.05. Local ignored
  diagnostics in `build/gi-reflection-receiver-1213`. No project asset edits.

## 2026-12-13 Default render path

Engine `e92035658` plus local changes now initializes RenderManager with
`RenderPath.Auto`. Viewports still inherit unless overridden. The existing
GPU tiled, CPU tiled and Forward fallbacks are unchanged. SDK `03749fdfa`
and TestGame were left untouched. Explicit path selections still take
precedence, including TestGame's current TiledDeferredGPU setting.

The focused engine run passed 23 tests covering pipeline lifecycle,
viewport graphs, capabilities, overrides and GI occlusion. A wider run
passed 40 of 42. Both DeferredEnvironmentSpecularEligibilityTest cases
also failed with HEAD's Forward default and the working tree's GI changes.
They passed with Auto and HEAD's GI classes in an isolated classpath.
No SDK build or game performance test was run for this default change.

## 2026-12-13 Optional Vulkan MAILBOX mode deferred

The user reports better camera response with the current FIFO changes.
Explicit MAILBOX selection is [backlog only](代办.md). No code or defaults
changed for this request.

## 2026-12-13 Vulkan Display VSync input timing

- Engine `e92035658` plus local changes, compatible with SDK `03749fdfa`
  and its existing local changes. No SDK build or launch for this fix.
- Before the change, TestGame `mygame.Main` with TestScene6 and Vulkan
  VSync on showed steady 59.95 Hz output while rotating. Across 327
  PresentMon samples the mean display interval was 16.680 ms (p95 16.708),
  mean time in Present 0.256 ms, GPU busy 4.480 ms and Present to display
  16.391 ms. The capture does not measure engine submission CPU time or
  mouse-to-display delay. The user reports responsive motion with VSync off.
- Native window FIFO now requests two images subject to surface limits.
  Wait for the previous copy and a writable image before polling SDL events.
  Use the acquired index for the matching present and retire it on replacement.
  Custom presenters, Canvas and VSync-off keep late acquisition. No change to
  VulkanDrv, Draw reuse, worker recording or application settings.
- Offline engine checks passed (28 tests across VulkanSurfaceFormatTest,
  VulkanCanvasContextTest, VulkanOffscreenContextTest and RGIPresentControllerTest).
  The tests cover image-count negotiation, submit descriptors and lifecycle.
  Still verify actual VSync-on camera response, display intervals, resize
  and minimize/restore with the updated TestGame runtime on Windows. A
  second VSync-off trace is optional for quantifying the on/off difference.

## 2026-12-13 RGIThread integration deferred

The user deferred OpenGL Display and Vulkan Offscreen/Display two-thread
integration. Only LWJGL3 OpenGL 4.3+ offscreen currently supports
`RgiBypass=false`. See [the backlog](代办.md) for sequencing and
[the roadmap](RENDERING_QUALITY_ROADMAP.md) for acceptance criteria.
This planning update changes no runtime code or defaults.

## 2026-12-13 SDK Vulkan viewer device lifetime and presentation

- Engine `e92035658` plus local changes requires SDK `03749fdfa` plus its
  matching PreviewPanelsContext and SceneApplication changes. Rebuild both
  together. The user owns the SDK build and launch.
- The user reported roughly 57 FPS at Cap 120, uneven motion at Cap 60 and
  increasing resource use on repeated opens. With injection off, 12 of 25
  live viewer stack samples landed at the CPU copy in VulkanDrv.readTarget.
  This is a sampling count, not an exclusive timing or a proven memory leak.
- Only the explicitly selected VulkanPanelContext uses the existing AWT
  surface and swapchain implementation for the main panel. Transient native
  failures keep the frame request pending. Unsupported hosts use AWT.
  The RGIRenderer replacement hook requires cleanup on the owning thread.
  No VulkanDrv, game allocator, Draw or shader changes for this work.
- Engine compilation and 41 tests in RGIRendererRecordingRouteTest,
  AwtPanelInitializationTest, AwtPanelHiDpiTest, VulkanCanvasContextTest,
  VulkanOffscreenContextTest and VulkanSurfaceFormatTest passed. These
  exercise dispatch and peerless lifecycle behavior. A live SDK peer,
  repeated device teardown, capture, pixel output, FPS and memory remain
  unverified. See SDK handoff for the Windows checks.

## 2026-12-13 Vulkan preview capture and direct buffers

- User requirement for future FPS and image checks: run the actual
  `E:/MyWorks/JmonkeyProjects/TestGame/src/mygame/Main.java` as launched
  from the SDK with its project libraries, assets, display settings and
  native presentation. Match the user's camera, backend and injection
  settings before comparing revisions. Do not run custom benchmarks or
  substitute an offscreen scene. SDK build and launch remain user-owned.
- The user identified the shared constructor's automatic allocator switch
  as the TestGame regression trigger after removing it. The rebuilt SDK
  library at 19:30 no longer invokes configureBufferAllocator() from that
  constructor. VulkanDrv.class matches the pre-change SHA-256. Keep the
  allocator opt-in scoped to the SDK preview. No post-removal FPS was
  independently measured. The underlying cause remains undetermined.
- Pair these changes based on engine `e92035658` with SDK `03749fdfa`
  plus its matching RenderDoc changes. SDK compilation and verification
  remain with the user. No project assets were changed.
- The automatic allocator selection in the shared Vulkan constructor was
  removed for the user's TestGame comparison. Window, canvas and offscreen
  contexts leave the original default untouched. The SDK Installer still
  calls VulkanOffscreenContext.configureBufferAllocator() explicitly for
  Vulkan preview before creating assets. BufferUtils retains its first
  allocator. Do not switch the allocator after allocating buffers.
- Before this removal the user reported about 100 FPS in TestGame. The
  running game used the updated Vulkan jar without renderdoc.dll. The SDK
  parent loaded RenderDoc. Eight of twelve game render-thread samples were
  in vkWaitForFences on command slot reuse. This does not identify the
  underlying cause. The measurements below predate the removal. On JDK 25, the former
  fallback logged four release errors for two 0/4-byte pairs. The new path
  freed 100,000 such pairs without a warning. This verifies the logged error,
  not an independent JVM crash or a long-term memory leak.
- On explicit capture only, VulkanOffscreenContext.synchronizeForCapture(renderer)
  closes pending legacy work, drains the queue and returns the owning
  VkInstance address. The SDK dereferences it once for RenderDoc and
  synchronizes again before ending capture. No SDK hook or per-frame capture
  polling in the engine. VulkanDrv source and compiled SHA-256 are unchanged.
- JDK 25 offline Vulkan tests passed (250). A separate engine process with
  the RTX 5080 and RenderDoc 1.42 captured, discarded and captured again,
  then exited normally. Both Scene6 TiledDeferredGPU captures decoded to
  89 indexed draws, 9 indexed indirect commands, 3 dispatches and a queue
  submission each. No SDK build, launch, or end-to-end button test.
- For TestGame run the benchmark without jme3-testdata on the classpath.
  Its bundled Models/Sponza/Sponza.j3o shadowed the project's linked asset,
  giving 103 skipped lightmap warnings, no indirect shadow casters and a
  much lighter workload. The project asset loaded without these warnings
  and with 163 indirect casters. Do not use the earlier 2,500+ FPS numbers
  to characterize the full scene.
- RenderDoc off, 640x360, dedicated engine processes, camera amplitude
  0 or 0.125. After at least 65 s warmup and another 2,000 frames, 50,000
  timed frames gave 556.50 -> 594.34 FPS for fixed 3200 Draw and
  404.86 -> 418.45 moving. Full TestGame TiledDeferredGPU fixed gave
  591.04 -> 583.12 FPS. The old Scene6 release warning count went from
  212 to zero. All four cases matched byte for byte in the separate
  same-frame RGBA checks (9 pairs each).
- Keep the rendered warmup frame count identical for image comparisons.
  VolumetricFogRenderer uses an eight-frame jitter sequence. The two
  fixed runs warmed up for 25,473 and 27,101 frames before the common
  frame sequence. The old build alone reproduced both final images exactly
  four frames apart (6,868 pixels, maximum channel delta 3/255). Eight
  frames apart or with only volumetric fog disabled, the difference was zero.
- Replaying the exact 27,101 warmup frames on the old build matched the
  new fixed image. Both moving replays also matched exactly when paired
  at the same warmup counts (20,898 and 29,324).
- Moving Scene6 offscreen throughput was variable with injection off.
  Old -> new was 684.19 -> 517.61 FPS on the initial run (new ran first)
  and 616.21 -> 691.29 FPS on the repeat (old ran first). Replays matched
  the opposite build's warmup frame count, taking 52.68 and 59.65 seconds
  before the common 2,000-frame warmup. Total timed frames divided by
  total measured time yielded 648.42 -> 591.97 FPS across the two runs.
  No stable cause established. The combined offscreen result does not
  meet the 10 FPS target. Testing stopped at the user's request before
  further interleaved timing.
- P0 Windows native Vulkan window, full moving scene, 1,200 frames with
  timing enabled. Median CPU submission 2.012 -> 1.984 ms, GPU render
  0.426 -> 0.424 ms, host presentation 0.2765 -> 0.2768 ms. Throughput
  413.66 -> 423.65 FPS. All nine RGBA pairs matched. This is separate
  from offscreen throughput and the SDK AWT preview.

## 2026-12-13 Optional RGI pipeline lists and project settings

- Matching implementation revisions are engine `656af0a3c1c62ed7320fe50eedbe11b9c920368d`
  on `dev_feature_rgi` and SDK `388e64df6c29185bcabf8f63046e5dc2e2554c1c`
  on `master` (nbm.revision 2912). Documentation commits follow this pair.
- [PSO usage guide](docs/RGI_PSO_USAGE.md) covers startup and manual
  loading together. Automatic .j3o and world streaming integration remains
  on the [backlog](代办.md). Documentation only, no runtime changes or tests.

- Development bases were engine `98c430581` and SDK `e1c9a590e`.
  Pair the new AppSettings and classpath support with the SDK J2SE project
  properties page. Neither base revision by itself contains these edits.
  The user owns all SDK builds and verification. No SDK tests or builds ran.
- [Usage and lifecycle](jme3-vulkan/README.md#pipeline-collection-and-preloading).
  All options default off. Choose one development list using
  `setPsoCollection(id)`. Publish trusted .psolist and objects/*.pso files.
  For runtime use `setPsoLoadEnabled(true)` and optionally
  `setPsoPreload(ids)`. On the owning thread between passes use
  `RGIRenderer.getRGI().RGIGetPSOManager()` and `preloadPSOList(id)`.
  SDK launch can inherit PSO/project.properties from the assets directory
  or JAR. Collection metadata stays next to the unpacked assets directory.
  Application values override JVM options, then project values. Relaunch
  after changes. There is no automatic .j3o or world-streaming integration.
- Core owns the portable descriptor, storage, manager and configuration.
  Vulkan handles material and explicit graphics and compute pipelines on
  one device. Only the local driver cache is shared by the raw legacy
  single-texture entry point. Keep native files out of game distributions.
  Multiple independent programs with identical sources can require extra
  creations to preserve lifetime and binding identity. Shaderc work still
  runs at startup. No persistent SPIR-V cache was added.
- Engine tests passed with JDK 25 and offline Gradle. The core RGI,
  OpenGL and system suites ran 1,446 tests, Vulkan ran 248, AWT dialogs
  ran 11. `:jme3-examples:rgiVulkanPSOSmoke` verified explicit and
  imported graphics, compute, ordinary renderer manager access, JAR
  autoload, pixels and resource retirement on the RTX 5080.
- [Windows measurements](docs/validation/2026-12-13-vulkan-pso.md)
  compare to isolated `132fd9fc5` with the same GLSL preprocessing on
  both sides. The first 90/90 fixed-frame RGBA8 comparisons matched.
  Scene6 first frame was 8.55 s off vs 0.83 s preloaded, both about
  10.79 s from main through the first frame. Loading absorbed shader
  compilation and 19 graphics plus three compute creations.
- 8/8 steady runs and 6/6 repeats matched the original RGBA8.
  Separate timing-free call probes observed no PSO management method
  entries over 9,600 stable frames. Two capture-only null guards remain.
  Native window measurements also matched the pre-present source.
  For Scene6 moving, CPU submit / GPU / host present medians (ms) were
  0.6528 / 0.3105 / 0.3025 original, 0.6460 / 0.3098 / 0.2926 off,
  0.6080 / 0.3115 / 0.2825 preload. Do not add overlapping timings.
- The full-interval FPS target (at least original minus 10) passed in
  5/8 initial conditions, and 7/8 when including the repeats. Scene6
  stationary off remained below target. Adjacent runs were 2726 / 2637 /
  2699 FPS, yet 10k-frame window medians were 2913 / 2904 / 2894. The
  cause of the slow intervals is unresolved. Do not claim an OS cause or
  guaranteed FPS parity. If investigating further, use synchronized OS
  scheduling, clock and GC traces to correlate stalls. Fixed 3200 Draw
  baselines alone varied by 209 FPS. No SDK validation, other RGIs or
  game-specific performance claims are implied.

## 2026-12-13 GLSL struct macros

- Engine base `df5c7424c`, SDK `e1c9a590e` unchanged. Only
  `Preprocessor.structMacro` changed at runtime. It emits single-line
  definitions so GLSL 330 can compile without the 420pack extension.
- All four GLSLPreprocessorTest cases passed. With glslang 11.7.0, the old
  PBRLighting, PreintegratedSkin and isolated light and terrain-layer cases
  reproduced both errors. The new GLSL 330 cases compiled without extensions.
  With 420pack enabled on both sides, SPIR-V matched byte for byte per case.
  RenderDoc stepping was not tested. The separate strict SPIR-V validation
  issue with the PBR boolean uniform g_ManagedShadows remains open.

## 2026-12-13 RGI implementation pair

- Engine `dev_feature_rgi` at `132fd9fc57cbf644c16be66f1ec13876415fda15`
  and SDK `master` at `ec90a7ef97c42040d5d872ab56e927b15604323a`
  are the matching source revisions. SDK metadata records nbm.revision 2910.
  Earlier references to uncommitted RGI work describe the prior checkpoints.
- Offline engine preflight passed. The examples compile task was up to date.
  The selected core RGI and OpenGL suites ran 1,401 tests with no failures
  or skips. Gradle reused passing results for Vulkan (240) and the AWT
  dialog (11). Engine validation reports and scripts passed JSON and
  Python syntax checks. This preflight did not export, build or launch
  the SDK. Full editor acceptance and the previously listed rendering
  limitations remain open.

## 2026-12-13 Startup action buttons

- Engine base `a9ad63029` with local changes, SDK base `1173df65a`.
  Restored the original artwork above the light settings panel, including
  the prior RGI and fullscreen alignment. Styling is local to the two
  action buttons. Their layout and action handlers are unchanged.
- All 11 AWT dialog tests passed. The Windows Swing probe found no changed
  pixels outside the buttons in 16 settings-panel comparisons. Keyboard,
  selection and persistence checks passed. See the
  [dialog verification](docs/validation/2026-12-13-scene-sdr-output.md#startup-dialog).
  No SDK build or launch. Other desktop platforms remain unverified.

## 2026-12-13 Scene SDR preferences and startup dialog alignment

- Engine base `a9ad63029` with local RGI changes and SDK base `1173df65a`.
  The SDK change for this fix is explanatory text only. No SDK build, export,
  install or launch. TestGame sources, assets, render path and camera are unchanged.
- SimpleApplication windows now resolve ShaderSrgbOutput and SrgbOutputDithering
  from the selected World's saved options independently. Missing values inherit
  live AppSettings. Detach or disable scene services to restore the fallback.
  The final blit now uses BLIT_SRGB to avoid a collision with texture decoding's
  global SRGB flag when using hardware conversion. No lighting or transfer math changed.
- The RGI row has spacing only between its controls. The fullscreen mode combo
  no longer shares the label's insets. English and Chinese layout checks passed.
  See [window and dialog verification](docs/validation/2026-12-13-scene-sdr-output.md).
  Output matched the preview encoder given the same linear input. The user's
  screenshots still need identical inputs to establish the cause of large dark areas.
- The user accepts Vulkan performance in real gameplay. Retain the older
  offscreen timing series for diagnosis. Future comparisons should still
  separate submission, GPU rendering and presentation per Windows P0.
  Display with RGIBypass=false, SDK end-to-end testing, portable PSO collection
  and prewarming, and FrameGraph-level parallel preparation remain open.
  No new backend was selected or implemented in this change.

## 2026-12-13 Vulkan window output, indexed textures and RGI selector

- Engine base `a9ad63029` with local RGI implementation, sibling SDK base
  `1173df65a`. This follow-up changes the engine only. No SDK build, export,
  installation, launch or editor sign-off. Keep the v67 recorder policy.
  See [output verification](docs/validation/2026-12-12-vulkan-output.md),
  [raw timings](docs/validation/2026-12-12-vulkan-output.json) and
  [usage](jme3-vulkan/README.md#display-output).
- The desktop selector reads RGI in English and Simplified Chinese. API
  selects the version. Windows Vulkan Display now accepts HDR requests,
  including the startup checkbox, and negotiates FP16 scRGB when active
  monitor levels and WSI support it. Shader sRGB stays the default for SDR.
  Setting ShaderSrgbOutput false requests hardware sRGB. A scene's explicit
  DisplayOutput wins. TestScene6 contains Sdr, so use Application on a
  diagnostic copy to exercise the app preference. Canvas falls back to SDR.
- The transfer submission now waits on the acquired image. The final blit
  recording is reused per frame slot and swapchain image until its source
  allocation or chain changes. The new Vulkan scRGB output material leaves
  existing shaders and lighting calculations alone. Indexed material textures
  remain opt-in and now include 2D, cube, 2D array, 3D and 2D depth comparison.
  The earlier scalar-2D limitation below is historical.
- Offline engine/example compilation and 273 tests passed, including 240
  Vulkan, 10 AWT, 19 selected core and 4 foliage tests. Strict HDR and sRGB
  switches, J3O output overrides, native present/ownership and typed sampler
  checks passed on one Windows RTX 5080. The 100,000-model Bindless comparison
  matched exactly with 16 descriptor writes. No debug counters were enabled
  for throughput. Large timing variation and residual cross-backend pixel
  differences remain. Neither proves a new regression or a general speedup.
- Outstanding items include panel luminance, cross-monitor and hybrid GPU
  testing, SDK preview, Vulkan Display with RGIBypass=false, and the deferred
  GI boundary check. Preserve the P0 split between submission, GPU rendering
  and presentation when resuming.

## 2026-12-12 Fork sync and deferred GI boundary check

- Fast-forwarded engine `dev_feature_rgi` to `a9ad63029` and SDK `master`
  to `1173df65a`. Both still include uncommitted local RGI work. The remote
  foliage changes and local RGI code compiled together. Offline Gradle
  passed 229 Vulkan tests, 4 foliage tests and 19 selected core tests.
  The SDK environment check located JDK 25 and this sibling engine.
  Full SDK export, build, launch and editor verification remain user-owned.
- The user explicitly deferred the [Probe GI boundary task](RENDERING_QUALITY_ROADMAP.md#待办probe-gi-体积边界的跨后端精度2026-12-12).
  Keep the [phase 14 failure](docs/validation/2026-12-12-probe-boundary.json)
  open. No receiver offset, shader change or test tolerance change was made.

## 2026-12-12 Windows Vulkan material indexing and follow-up acceptance

- Engine base `86c712f65`, SDK base `601734618`, with local implementation
  changes. These are base identifiers, not new implementation commits. No
  SDK build, launch, package or installation in this follow-up. See the
  [consolidated evidence](docs/validation/2026-12-12-indexed-examples.md).
  It supersedes the gray cubemap, bindless fallback, terrain start and
  related example findings below. Keep v67 worker partitioning. The recorder
  now also binds the indexed texture set. Do not restore v71 pooling.
- Indexed scalar material sampler2D support is opt-in via Material or GPU
  Scene. It uses a device table and per-draw parameter indices. Keep the
  compatibility path on missing features, unsupported variants and capacity
  limits. Read [Vulkan usage](jme3-vulkan/README.md#indexed-material-textures)
  for the opt-ins. No shader assets or lighting math were changed. Only
  approved capability checks changed in baked directional shadow capture
  and playback. Vulkan FSR2 uses existing AMD kernels with source adaptation.
  Frame generation is separate.
- `jme.vulkan.preparedDrawDiagnostics` defaults to false. Set it to true
  before VulkanDrv loads only for draw, worker and descriptor diagnostics.
  Launch a fresh process without it for FPS runs. The diagnostic run wrote
  16 texture slots for 100,000 models. The independent two-texture run
  confirmed no writes during 64 stable frames. No cross-engine speed claim.
- Offline Gradle verified compiler artifacts, compiled the engine and
  examples, and passed 229 Vulkan and 19 selected core tests. An additional
  legacy material suite reproduced the same 26 failures on the frozen
  reference and current build. The historical 432 entries are coverage,
  without blanket interaction, quality or performance sign-off.
- Original-main rechecks, CPU output fixtures and paired readbacks are in
  [the follow-up report](docs/validation/2026-12-12-indexed-extra.json).
  GPU Scene fallback examples now mask both supported capability routes
  temporarily. Their original Display assertions passed. Use
  `-Drgi.example.captureWithAppState=true` only for examples that replace
  the profiler. Use the separate RgiSwingOutputCheck JVM to verify the
  example-owned images of the dual-panel, ray and memory cases.
- TestGiProbeInterpolation phase 14 still fails on Vulkan at a volume
  boundary. A diagnostic inward offset passed, but was not shipped. Keep
  the existing probe code, shader assets and original oracle unchanged.
  TestShaderImage lacks a working GL baseline. TestDeferredTerrainFeatures
  still differs by up to 12 channel levels. Review residual pixel differences,
  environment-dependent cases and the P0 timing variance before sign-off.
  SDK GUI verification is user-owned. HDR and Vulkan Display with
  RGIBypass=false still need separate verification.
- [P0 timings](docs/validation/2026-12-12-indexed-scene6.json) use Scene6,
  640x360 SDR Display and camera amplitude 0.125. Compare frame submission,
  GPU rendering and swap separately. The fixed-frame GL RGBA hash matched
  pre-Present GL. VK differed by 279 RGB pixels, maximum 7. An instrumented
  short sample lost 37.053 GL FPS and the first uninstrumented long run
  varied widely. In a subsequent isolated GL comparison only two of four
  runs completed warmup and sampling. Historical GL 135.470 FPS and
  current GL 130.840 FPS were within 10 FPS in that pair. Both logged
  103 skipped stale Sponza lightmap overrides. Do not infer universal
  performance or full lightmap parity. The runner now rejects early exits
  lacking the requested sample count even if the JVM exits successfully.

## 2026-12-12 Windows example output recheck

- Across the 288 initial paired runs, only two entries had any frame with
  nonuniform GL and uniform Vulkan. Both reproduce in
  [the focused rerun](docs/validation/2026-12-12-example-output-recheck.json).
  TestRenderToCubemap completes but outputs solid gray in all three Vulkan
  captures. Diagnose the six-face render target and sky sampling before
  accepting it. TerrainGridSerializationTest has content by frame 180 on VK.
  Both log eight tile warnings. Compare at equal tile readiness in follow-up.
- The original 12 flagged entries below are a separate set. TestBindlessRendering
  reports bindless=false on VK. Local vulkaninfo on RTX 5080 reports API 1.4.357
  with descriptor indexing, runtime arrays, sampled-image nonuniform indexing,
  sampled-image update-after-bind and partially bound descriptors. VulkanDrv
  does not expose the native feature. No engine or SDK source changes in this check.

## 2026-12-12 Windows Present and example checks

- Use [the checkpoint](docs/validation/2026-12-12-present-checkpoint.md)
  and [compiled-run evidence](docs/validation/2026-12-12-present-followup.json).
  Engine HEAD 86c712f65 and SDK HEAD 601734618 are bases of uncommitted work.
  The v67 recorder SHA256 still starts 777f7f7f. Keep the compatibility fixes.
  No shader assets or lighting algorithms changed in this work. No push.
- Vulkan Display and native AWT Canvas share VulkanPresentationContext and WSI.
  Canvas uses the existing LWJGL3 AWT bridge. Both reshape callbacks now run.
  Native Windows SDR requires RGIBypass=true. HDR, other platforms and injected
  device loss remain unverified or unsupported. SDK PreviewPanelsContext still
  uses its generic host path. No SDK product build, launch or live device switch.
- Tessellation control/evaluation, patch topology and control-point keys are
  wired through the Vulkan adapter and driver. Factor sweep 5/9/3 matches GL
  exactly. Offline Gradle resolves shaderc from the pinned native bundle.
  JDK 25 engine/examples compilation and checksum verification passed.
  All 214 Vulkan tests passed. See build/rgi-stage4-compile-r8.log.
- The initial 12 flagged examples have scoped results across both backends.
  Eleven met their respective checks including two offscreen adaptations and
  a texture-unit fallback. TestRemoteCall fails on both. The 432-entry inventory
  still does not establish functional or performance parity for all examples.
- Old and current GL, plus VK, match on the fixed Display and 100% scale Canvas.
  Default scaled Canvas differs at the client only. On moving Scene6 GL output
  matches its baseline, GL vs VK differs on 279 of 230400 pixels in one capture.
  Keep the long P0 runs below separate from the short instrumented rerun. Stable
  FPS acceptance, Scene6 attribution and scaled Canvas behavior remain open.

## 2026-12-12 earlier v67, SDK AWT and intended-function fixes

- Latest user asks to restore from the isolated v67 code. Already done exactly:
  VulkanParallelRecorder source matches retained pre-v71 source; original compiler
  options generate all7classes identical to frozen v67. Proof/source hash below.
  Keep later compatibility/Present fixes; this is not a whole-tree rollback.
- Engine/examples final full Gradle compile passed in52s, including AWT SPI,
  synchronous readback correction and exception-safe WSI close. Failed shell and
  Gradle daemon startup attempts are retained separately; they are not test passes.
  See build/rgi-present-v67-gl-compile.log and its before-readback archive.
- SDK's five integration sources pass targeted compilation, including the durable
  tools/rgi/compile-sdk-preview-check.py. Actual SDK PreviewPanelsContext runs in
  an isolated application: historical GL/current GL/VK source and own AWT client
  RGB all match (build/rgi-sdk-panels-native-r2). No SDK export/build/install/start.
  RGI combo is implemented for next-start preference, not live device migration.
  The optional user question remains unanswered; restart is the stated assumption.
- Long Scene6 ABCCBA controls complete. Each renders120seconds before2000warm/
  10000samples; GLbefore580.766/381.907, GLafter398.516/556.362, VK508.329/835.160FPS.
  Equal-frame pooled rates460.797/464.393/631.990 respectively. Large same-code
  variation prevents stable10FPS acceptance/causal attribution. GPU queries off;
  instrumented P0 timings remain separate. Warmup-dependent images differ even
  between old GL controls; use deterministic native/client checks for pixels.
- Purpose-specific original-main checks: native TestApplication both APIs passed
  previously. BareBones and AppStates now pass initialization/update/destruction
  assertions with explicit offscreen adaptation. RemoteCall hits the SAME locked
  Serializer registry failure on both APIs, excluded from VK-only defects.
- Four actual GPU feature examples run100000models/266665geometries, static/moving
  off/on. Fixed Vulkan synchronous readBufferData during an active pass by calling
  suspend at that explicit readback boundary only; ordinary draw work unchanged.
  Native RgiBufferUploadCheck verifies draw/read/draw and final green pixels.
  Both APIs then pass MDI1216->256draws, compaction1216->657commands, material merge
  256->96draws; image changes0within backend. Bindless example passes VK texture
  unit fallback; native bindless is NOT implemented. Do not treat it as supported.
  Evidence: rgi-present-gpu-functional-r2, rgi-present-gpu-functional-fixed-r1,
  rgi-present-functional-fixed-r2 under build. Failed runs/startup failures retained.
- No all-example/stage4/FPS completion claim. Native Vulkan Canvas/HDR, tessellation,
  full interactions/feature coverage, remaining pixels and stable performance
  remain. Existing v67 test52 + controller/lifecycle/dialog27 passed; newest
  readback fix uses native functional regression, not those unit tests alone.
- Final Gradle classes also pass native ownership/resize/client-pixel reruns in
  build/rgi-present-final-native-r1 (89/148native presents, generation2). WSI close
  releases children even if drain fails; device-loss fault injection remains open.
  Latest per-example functional evidence is preserved in
  docs/validation/2026-12-12-present-functions.json.
- Compatible pair remains UNCOMMITTED workspace engine+SDK; git HEADs are not the
  implementation revisions (engine86c712f65, SDK601734618). No push. Keep shaders/
  lighting algorithms and unrelated edits. Full details/usage/limits in
  docs/validation/2026-12-12-present-checkpoint.md and SDK readme.

## 2026-12-12 follow-up: actual client pixels, examples, final compile and long FPS queue

- Native own-window client checks now pass in build/rgi-present-client-r1:
  GL historical/current, VK native,4xMSAA, resize and ownership restoration.
  Client RGB pixels match exactly; GDI alpha normalized255. HDR client capture
  remains uniform/unverified, while the existing FP16 scRGB route ran. GL Canvas
  historical/current client/source pixels match in build/rgi-present-gl-canvas-hdr-r1.
- Original TestApplication exposed an introduced GL hidden-offscreen swap null
  endpoint. Fixed it by retaining its legacy native swap without a Display
  endpoint. build/rgi-present-original-application-r2 now finishes Display,
  automatic fullscreen(-1,-1) and Offscreen both APIs with no application error
  marker. Optional SaferAlloc dependency missing in this diagnostic cp still
  emits startup allocator warnings; do not classify them as Present errors.
-27controller/context/settings/dialog focused tests plus52v67/compatibility tests
  pass. New failure tests preserve primary close errors and restore native WSI
  ownership after failed detach. GL teardown continues after provider failure.
- Vulkan now supports current-monitor automatic fullscreen size, selected monitor
  positioning, exclusive/borderless selection and reused SDL joystick input.
  Same-size restart drains native copies before replacing composition images.
  Presentation closes before application/device cleanup. Multi-window/DPI and
  full input coverage remain pending. See validation checkpoint for scoped claims.
- Latest full engine/examples Gradle compile passes (1m19s), before the new
  AwtPanelsContext.selectRenderer SPI source edit below. Subsequent compilation
  must wait for active FPS sampling to avoid contaminating it.
- Long test active: tools/rgi/run-present-scene-check.py
  build/present-scene6-long-abccba.json; exec session7792. Each run renders at least
 120seconds, then2000warm frames and10000samples. Order historicalGL,currentGL,
  currentVK,currentVK,currentGL,historicalGL. Uses actualDisplay640x360/Forward,
  moving camera0.125, no GPU queries/window timing for throughput. Raw logs show
  large same-VK variation (508vs835FPS); do not attribute cause or accept performance
  before complete paired controls. Core Material/RenderManager/OpenGLDrv/GLRenderer/
  MatParam/UniformBindingManager are byte-identical between the historical freeze
  and current build. CPU-frequency/system investigation remains deferred.
- SDK source work has begun while performance samples use unchanged compiled
  paths. Added engine AwtPanelsContext.selectRenderer SPI; default remainsGL32,
  actual host receives resolved settings. SDK preference/combo and optional Vulkan
  library/export entries exist but are NOT compiled/validated yet. No SDK build.
  Optional async question about restart vs live switching remains unanswered;
  after waiting, stated assumption is restart SDK to apply, preserving open session.
  See SDK handoff. Need targeted compile and native generic AWT GL/VK test afterward.
- Next: finish long FPS controls; compile/test AWT SPI+SDK changes; continue intended
  behavior checks on former problematic examples. Do not confuse sources, current
  Gradle classes, WIP diagnostic classes and frozen v67/pre-Present references.

## 2026-12-12 RGIPresent native window progress (active, not full acceptance)

- v67 restoration is exact, not a toggle: VulkanParallelRecorder source hash
  777f7f7fec90551c084700428588144e7427e9a2289445afc026ac91277831f6;
  seven generated classes match frozen v67. Keep later compatibility fixes.
- Added VulkanWindowContext, VulkanSwapchain and platform surface provider.
  Device creation enables platform/swapchain extensions and selects one graphics,
  compute and presentation-capable family. WSI uses3fenced copy slots, acquire
  semaphores per slot and present-finished semaphores per IMAGE. CPU worker
  submissions are joined before native queue access; no per-frame queue idle.
  Resize/provider replacement/cleanup drain explicitly. MSAA resolves on GPU.
- Native output now uses linear RGBA16F composition and the existing unchanged
  Common/MatDefs/Blit material for SDR transfer/dithering, followed by the WSI
  bottom-to-top origin conversion. Initial raw-UNORM presentation was incomplete;
  scene readback alone did not verify final color. Do not call it a final-output
  pass. Current Vulkan encoded output equals GL native front bytes in the fixed
  no-MSAA fixture, SHA25657805b5b368c1ab544cd7c6541b21905fae09748cb8b693df5ee74a75fe93590.
  Vulkan evidence reads the encoded GPU target, NOT an OS/compositor front buffer.
- Native tests build/rgi-present-native-transfer-r1: all6runs exit0, same fixture
  class SHA. GL before/after and VK1.0/1.3 scene images byte-identical. Native
  vkQueuePresent counter158for ordinary forwarding; provider ownership release/
  restore89presents and2generations; MSAA+two resizes148presents/2generations.
  Dedicated4xMSAA final-output cross-backend front comparison is still pending.
- Earlier build/rgi-present-window-lifecycle-r2 passes GL historical/current
  resize/restart and4xMSAA plus VK4xMSAA/resize. Initial r1GL test asserted1detach
  but full GL context restart correctly detached/reattached on each restart;
  corrected fixture expects3. An initial baseline used an older fixture and is
  invalid for resize evidence; retained logs, corrected same-fixture r2.
- RGIVulkanPresentAccess exposes borrowed native handles/source and explicit
  releaseNativeSwapchain for a provider-owned replacement. Removing/replacing a
  provider restores the native chain; plugin owns its own WSI and GPU drain.
  This supplies extension points, not FSR integration. HDR, Canvas/embedded VK,
  RGIBypass=false display and exact sync-interval overrides remain unsupported.
- SdlInputHost separates existing SDL keyboard/mouse from GL context types;
  old LwjglWindow constructors stay binary-compatible. Vulkan reuses bundled SDL
  through jme3-lwjgl3 without creating GL. Multiple-window event routing, joystick,
  fullscreen/monitor/DPI, minimized/error paths need further acceptance.
- AppSettings VULKAN_10..14 plus desktop factory route Display/Offscreen explicitly;
  requested versions are checked, never silently downgraded. Startup dialog RGI
  and API selectors retain each backend choice, save/restore/cancel semantics.
  Vulkan HDR selection disabled. SDK Viewer3D integration is NOT implemented.
- 25targeted controller/context/settings/dialog tests pass in
  build/rgi-present-window-wip/unit-r7-registry.log. First dialog run hit sandbox
  Windows Preferences access denial; approved isolated retry passed all25.
  Prior52v67/compatibility regressions passed before new WSI; re-run after changes.
- Full Gradle compile passed once after initial WSI, before final composition/API
  changes. Latest full compile is currently running (build/rgi-present-v67-gl-compile.log).
- Preliminary native GL FPS8runs: old frame-loop means0.487/0.499/0.482/0.530ms;
  new0.491/0.502/0.492/0.492ms. Same trivial640x480window,20000samples after10000
  warm frames; aggregate new is faster but old control varies materially.
  This is NOT P0-segmented or comprehensive FPS acceptance. Scene6/3200Draw,
  HDR/Canvas and stable matched P0 CPU/GPU/present timing remain outstanding.
- Current follow-up order: finish native Present correctness/lifecycle/performance,
  purpose-specific original example checks, then SDK Viewer3D integration.
  User builds SDK; no SDK export/build/install/start. Preserve shader/GI algorithms.

## 2026-12-12 active RGIPresent task; v67 explicitly restored

- Latest user scope: implement real Vulkan Present plus a backend-neutral custom
  RGIPresent framework referencing local UE5; verify GL old/new FPS and pixels,
  then Vulkan, then purpose-specific example checks, then SDK Viewer3D backend
  dropdown beside render path and startup dialog backend/version selectors.
  Do not stop after a finite checkpoint. SDK build/export/install/start remains
  user-owned; targeted compilation/native diagnostics are allowed.
- User explicitly requires v67 as the integration base, excluding v71. Restored
  VulkanParallelRecorder.java byte-for-byte from
  build/rgi-pass-snapshot-pool/source-before/VulkanParallelRecorder.java.
  Its7classes freshly compiled with the original JDK25/release17 match frozen
  v67 classes exactly: build/rgi-v67-recorder-source-proof/proof.json.
  Source SHA256777f7f7fec90551c084700428588144e7427e9a2289445afc026ac91277831f6.
  v71 source/tests archived under that proof directory/excluded-v71. Keep all
  later compatibility fixes (geometry/sampling/readback/SDSM/index formats).
  v67 manifest155entries stays untouched. Do not describe the older current
  workspace as purev67; subsequent builds are v67+compatibility+Present.
- Migrated VulkanParallelSnapshotTest to test the immutable/private v67 contract
  using reflection.52targeted regression tests pass after restoration in
  build/rgi-present-v67-regression/unit.log. Other Vulkan sources have NOT yet
  received real window/swapchain code.
- Local UE5 M:/Sources/unrealengine5 is5.6.1. Read CustomPresent in RHIResources.h,
  VulkanViewport::Present and FSR3 plugin present header. Need acquire/submit/
  present synchronization and provider-owned native access, resize, advancement,
  cleanup boundaries; not an actual FSR3/FSR4 integration claim.
- New core RGIPresent, RGICustomPresent, RGIPresentDriver,
  RGIPresentController, default JmeContext.getRGIPresent accessor implemented.
 7contract tests pass in build/rgi-present-contract-direct/run.log. Gradle core
  test's unrelated Groovy worker crashed0xC0000005; Java sources/test compile
  succeeded and direct target runner passed. Do not claim full core tests passed.
- LwjglWindow SDR/HDR and LwjglCanvas swap sites now route through RGIPresent.
  Native swap implementations retained. Default no-provider path does no per-frame
  resource copy or GPU wait. RGIOpenGLPresentAccess exposes borrowed SDL/GL handles.
  Provider restore on native context restart implemented, not yet native-tested.
  Core/GL/examples compilation passes build/rgi-present-gl-compile.log, but later
  front-readback diagnostic edits and restored v67 still need the full build.
- Frozen pre-Present classes: build/rgi-present-baseline-20261212,1721files.
  This GL reference is pre-change; frozen Vulkan there is pre-restorationv71 and
  MUST NOT be used as the new Vulkan baseline. Use restoredv67 instead.
- Native TestRGIPresent example and tools/rgi/{freeze-present-baseline,
  prepare-present-window-check,run-present-window-check}.py added.
  First GL before/default/custom runs all exit0;9scene captures byte-identical,
  hash6340ef25c74f286466b4da47d7864e089ba4db75b3b8ae0d30334babb4642abd.
  Provider forwarding/one deliberate skipped swap/restoration callbacks pass.
  OS screenshot attempt had DPI coordinate mismatch and was INVALID; PNGs were
  removed, reason recorded in build/rgi-present-gl-window-ab/invalid-screen-capture.json.
  Never call those screen captures passed. Fixture now reads only the window's
  native GL front buffer via reflective GL11/GL30, restores read bindings and
  requires nonuniform output. This latest diagnostic is not compiled/run yet.
  No GL FPS acceptance yet. User reiterates pixel identity and old FPS, previous
  tolerated max10FPS regression; use matched P0 submit/GPU/presentation ABBA.
- SDK PreviewPanelsContext default requests GL4.3 on Windows/Linux, GL3.3 on macOS,
  existing jme.sdk.previewOpenGL override3.3/4.3. Viewer3D must show only OpenGL/
  Vulkan and preserve this default. No SDK source changes yet. Read SDK AGENTS/
  DEV_HANDOFF already; Lemur/dual-GUI/Agent backlog stays deferred. Before SDK
  dependency integration also read its readme/build scripts/local-engine.gradle.
- Current work is incomplete. Next: compile/retest native front GL capture, old/new
  FPS and lifecycle/HDR/Canvas; then implement Vulkan surface/swapchain/context
  and settings version negotiation, examples, SDK. See docs/RGI_PRESENT_IMPLEMENTATION.md.
- Purpose audit tool/tools/rgi/RgiFunctionalMain draft exists; draft not compiled
  or run. It does not count as purpose-based acceptance; user reordered it AFTER
  Present implementation. Prior432entry coverage was attempts, not432passes.

## 2026-12-12 validation scope correction: test each example's intended behavior

- User clarifies that not every example needs visual acceptance. Determine its
  intended behavior first: application lifecycle, AppState, networking, Canvas
  integration, or GPU rendering feature. No uniform screenshot gate for all mains.
- Canvas requires real embedded-context creation, resize/input/lifecycle checks.
  RemoteCall requires successful RMI, application-queue scene attachment and
  error handling; exact scene pixels are not its acceptance criterion.
- Bindless/CommandCompaction/MaterialMerging/MultiDrawIndirect share a benchmark
  launcher. Their original Vulkan entry is blocked by missing Display context;
  that does not prove four separate feature failures. Verify actual feature
  activation, expected work/counts and off/on correctness with a suitable
  fixture; image/performance checks apply where relevant. A fallback path alone
  cannot certify the named GPU feature.
- The432entry first-pass coverage count includes scoped startup attempts; it
  does not mean all432intended functional tests completed. Window-blocked cases
  remain functionally unverified. Shared GL errors and fixture limitations stay
  separate from Vulkan-only functional defects.

## 2026-12-12 first-pass432inventory covered, acceptance incomplete

- All432frozen baseline entries have an attempt/startup or finite run outcome;
  unattempted0. See docs/validation/2026-12-12-example-inventory-status.md.
 392capture pairs:288both run,106exact nonuniform,14matching blank,168unclassified
  images.98both fail the fixture; do not call all98GL renderer bugs.
- Vulkan-only constructor failures remaining: MonitorApp and TessellationShader.
  Original Display/Canvas mains additionally expose the missing Vulkan window
  context. Do not fake offscreen results as window acceptance.
- Packed HDR (RGB16F_to_RGB9E5/RGB111110F and supplied packed data), RGB565/RGB5A1
  compatibility uploads added; ImageRaster now runs both. Residual maxRGB4 is
  unclassified.51targeted tests pass in build/rgi-example-packed-complete/unit.log.
- Latest full engine/examples compilation passes:
  build/rgi-example-inventory-final-gradle-r5.log. Earlier JDK21probe and Gradle
  daemon handshake failures retained; successful run disabled Gradle's own
  instrumentation agent only for that build, not engine or system settings.
- Frozen v67:155hashes intact. No SDK build/launch or authored shader edits.
- Continue window/tessellation support and image/harness isolation. FPS paused;
  future timings must separate P0 CPU submission, GPU rendering and presentation.

## 2026-12-12 inventory completion follow-up (active)

- The348-case constructor/lifecycle queue finished. Final432-entry accounting
  also includes CPU mains and separately scoped original-main startup/lifecycle
  checks; remaining special mains are still running. Recompute using
  tools/rgi/summarize-example-inventory.py. Neither an attempt nor startup timeout
  means renderer acceptance; image differences and window limitations remain.
- SDSM fitter now compiles and runs both original example backends. Generated
  canonical uniform/block declarations preserve unchanged compute shader logic.
  Compute binding restoration prevents depth sampler leakage into later draws.
  Native1/4cascade comparisons with assertions pass; original example images
  still differ (max39), so whole-scene pixel parity is NOT accepted.
- Depth16/24/32F/24Stencil8 float readback and RGBA16F-to-RGBA32F readback are
  implemented. Guarded native GL/VK checks pass, including HDR and negative alpha.
  GiSpecularOcclusion and ProbeLightmap now run both. Existing GI algorithms intact.
- New runnable TestRGISdsm and :jme3-examples:rgiSdsmSmoke exercise the native
  comparison; this newly added example is outside the frozen432baseline.
  Previous full Gradle compile passed build/rgi-example-sdsm-final-gradle.log.
- Surface card capture requires GLSL330, MRT and float textures, no longer an
  OpenGL33 API flag. All five affected Vulkan examples now run. SurfaceMaterialMaps
  had a GL process startup crash on the first retry; a fresh paired retry runs both.
  Other image differences remain unclassified. No capture shader algorithm changes.
- Vulkan Luminance8/8Alpha8/16F/32F/16FAlpha16F uploads now expand channels only
  at resource upload.48targeted tests pass in build/rgi-example-luminance-r2/unit.log;
  MultiPostWater and SurfaceMaterialMaps paired native retests run both.
  Full current compilation retry pending after transient JDK21probe failure.
- Original-main comparison explicitly chooses desktop GL45 (preserving requested
  context type); initial default ANGLE runs missed libEGL.dll in diagnostic native
  directory. Those are harness setup failures, not OpenGL engine failures.
  Vulkan Display/Canvas remain unsupported and are recorded, never faked offscreen.
- LOD bake passed in an isolated build-directory tree, preserving testdata assets.
  ParallelTangentGeneration completed10serial/parallel iterations but its original
  executor keeps the JVM alive; bounded runner timeout is recorded separately.
- No SDK builds or launches. Frozen v67 manifests stay unchanged. FPS remains paused.

## 2026-12-12 continued inventory and backend services (in progress)

- User again requires all241previously outstanding candidates handled before
  stopping, then a Vulkan-only issue list with matching OpenGL problems excluded.
  Current queue68701 remains active; recompute counts from durable summaries.
  Do not treat attempts, harness limitations or source audit as renderer passes.
- Per-unit texture target bindings now preserve independent2D/cube/array/3D
  values, with target index reflected once per program. This fixes g_ShadowAtlas
  accidentally receiving a cube bound at the same logical unit. EnvironmentSource
  Capture now runs both APIs with3byte-identical images. VirtualJoystick also
  runs both but still has image differences. Raw previous failures retained.
- Asynchronous Vulkan BufferReadback records an independent coherent GPU copy;
  normal frame submission progresses it. Poll never flushes/waits, source updates
  or deletion preserve the snapshot, abandoned requests retire after GPU use.
  Ticket close does not interrupt a render pass; device cleanup invalidates it.
 44targeted tests pass, plus actual GL/VK guarded update/delete/abandon checks:
  build/rgi-compatibility-resource-r2/run.log. Initial diagnostic incorrectly
  requested unsupported GL explicit resource submission; corrected to diagnostic
  GL flush and ordinary VK postFrame. Failed attempt retained separately.
- Single-sample2D read-only-depth feedback now lazily copies depth into a private
  sampled child. Writes/clears/copies invalidate it; PSO-change event handles depth
  writes without per-draw resource scans. Child retires with source. No filter or
  authored shader changes. Writable depth/color/MSAA/stencil/array feedback still
  rejects. SoftParticles now runs both; image differences remain unclassified.
- HiZ diagnostics now run both APIs. Whole capture differs in live timing HUD;
  separate hideGui=true3D-only captures are3/3byte-identical. This is not GUI or
  whole-image byte parity. Raw ordinary HUD captures remain. RefEnv retest waits
  actual LightProbe readiness before warmup/capture; both APIs exit normally.
- GI bake exposed missing Depth32F readback from depth attachments. Implemented
  native D16/D24/D32depth-aspect conversion to float without changing GI/lightmap.
 46targeted tests and actual cropped guarded GL/VK readback checks for Depth16,
  Depth24, Depth32F, Depth24Stencil8 pass: build/rgi-depth-resource-check/run.log.
  GiSpecularOcclusion now runs both. Fresh full Gradle compilation of this depth
  stage passes build/rgi-example-depth-gradle.log after transient JDK21probe
  failures. SDSM service work started AFTER that compile; do not claim its full
  build/acceptance yet. All authored shaders and PBR/GI/lightmap algorithms intact.
- TestSdsmDirectionalLightShadow exposes an actually missing Vulkan SDSM service.
  VulkanSdsmFitter reuses existing unchanged reduction/fit shaders, buffer tickets,
  same result decode and delayed-holder policy. Adapter computes sampler access
  outside render passes. Initial source compile caught checked TextureUnitException;
  corrected, target validation still pending. Do not claim SDSM accepted.
- Scope-audit-only manifest docs/validation/2026-12-12-special-example-scope.json
  contains40special entries (11CPU mains executed,29not renderer tested by audit).
  Source audits/launchers/network entries are not automatically runtime passes.
  Remaining original-main/window adapters still needed. Vulkan display/window
  coverage gap remains (MonitorApp); no SDK build/launch or v67 changes.

## 2026-12-12 deferred Hi-Z optimization requested

- User asked to add Compute-based Hi-Z pyramid construction and asynchronous
  compute-queue evaluation to future optimization work, not implement them now.
  See RENDERING_QUALITY_ROADMAP.md section 待办优化：Hi-Z Compute 构建与异步计算评估.
  Current reduction uses fragment passes; culling uses64-thread compute groups
  on the same graphics/compute queue. Example testing and Vulkan fixes continue.

## 2026-12-12 ongoing inventory: RGB targets, unset samplers, CPU skinning and byte indices

- Queue remains in progress, not full example/window/FPS acceptance. The latest
  reported checkpoint was162of432entries attempted:154GL/VK pairs,8CPU mains,
  119pairs running and41exact nonuniform captures;270not yet covered. Recompute
  with tools/rgi/summarize-example-inventory.py rather than reusing this snapshot.
- RGB8 attachment/readback fix compiled through Gradle successfully in
  build/rgi-example-rgb-gradle.log. Six guarded native readbacks and DepthStencil/
  MRT three-frame exact captures pass. Frozen queue predates all fixes below.
- Unset non-shadow sampler fallback now matches reflected2D/cube/array/3D view
  dimension instead of always using2D. Actual reflect/tex3D material diagnostics
  and six RGB readbacks pass in build/rgi-unbound-sampler-check. No GI/PBR shader
  logic edits. Multisample/shadow fallback breadth is not accepted by these tests.
- DeferredPBRShading/ShadingModel/SimpleDeferredLighting capture previously stopped
  before async probe readiness on VK, leaving background callbacks pending. Opt-in
  awaitReadyProbes waits for existing probes and60warm frames before captures;
  all three now exit normally on both APIs. Images still differ, unclassified.
  See build/rgi-example-{pbr-ready-probes,simple-deferred-ready}. This is fixture
  lifecycle correction, not a light-probe algorithm change or FPS acceptance.
- Empty software-skinning bind-pose VertexBuffers may have null format. Snapshot
  stores sentinel instead of dereferencing null.40targeted tests and full engine/
  example Gradle compilation pass. Issue2076/HWSkinning now run both APIs, channel
  max2/1, not exact. build/rgi-example-software-skinning-fixed preserves captures.
- Native8-bit index support is optional; compatibility uploads now widen CPU
  UnsignedByte indices to16bits, scale byte offsets, retain existing revision and
  lifetime caching. Conversion happens only on upload, not on stable draw replay.
  GPU-only8bit storage aliases explicitly unsupported.41targeted tests pass in
  build/rgi-example-index-fix/unit.log. All5affected Bullet retests run both
  APIs in build/rgi-example-byte-indices-fixed; physics images remain measured,
  not all exact. Separate unchanged/changed/unchanged index upload fixture has
  four byte-identical GL/VK images including indices128/255, with actual image
  change after data update: build/rgi-byte-index-check/run.log. Full engine and
  examples Gradle compile passes in build/rgi-example-index-gradle.log. Initial
  wrapper-lock sandbox denial and shell startup failures preserved separately.
- TestRGIResources actual finite original main passes both APIs, two captured
  extents byte-identical: build/rgi-resource-main-check. Constructor capture
  timeout had been a self-stop harness mismatch, not an engine failure.
- TestMonitorApp remains a true Vulkan window/display coverage gap: current
  offscreen context reports no monitors; do not fake window acceptance by changing
  the display list. Audio-disabled/GUI/canvas harness outcomes likewise do not
  establish the normal original main is broken on OpenGL.
- SDK not built/launched. Frozen v67 remains intact. Continue exhaustive queue and
  targeted Vulkan repairs; do not end at a finite batch boundary.

## 2026-12-12 exhaustive example queue in progress (do not stop at a batch boundary)

- Latest user explicitly asks to keep running until the inventory is exhausted.
  Both-API initialization failures or blank outputs need no backend fix when
  they truly match the OpenGL baseline. Harness incompatibility/compile errors
  must not be relabeled as OpenGL failures. Confirmed specification-permitted
  differences may remain; unexplained Vulkan-only failures still require repair.
- Continuous serial queue tools/rgi/run-example-inventory.py uses
  build/example-remaining.json, output build/rgi-existing-example-remaining.
  348remaining application-type entries queued after44prior cases; output summary
  is checkpointed after each backend. Queue INCOMPLETE at this handoff checkpoint.
  40special entries listed in build/example-special-entries.json need separate
  main/launcher/backend-not-applicable classification. Do not claim432accepted.
- Isolated processes preserve90second timeouts, native startup failures and
  captures. Only exact Windows0xC0000005/process-creation failures auto-retry once.
  The existing60second in-app lifecycle timeout remains. A self-stopping example
  may legitimately never reach the capture gate: classify its actual main/logic,
  rather than treating the capture adapter timeout as an engine defect.
- TestDepthStencil GLran/VKfailed with unsupported RGB8 color target. Added
  four-byte native storage with opaque-alpha sample view and identity framebuffer
  view, plus correct native readback sizing/RGB packing/opaque RGBA output.
  build/rgi-example-rgb-target-regression now has exact3frames for DepthStencil
  and existing MRT.6real GPU readback cases cover widths1/3/8, crops, RGB/RGBA,
  output guards and alpha=1: build/rgi-rgb-readback-check/run.log.30targeted tests
  pass in build/rgi-example-rgb-fix-r2/unit.log. Full Gradle compilation requested
  again in build/rgi-example-rgb-gradle.log; check final result before claiming.
- Frozen queue classpath still uses batch-fix-2 so RGB8 failures encountered later
  need retest with build/rgi-example-rgb-fix-r2/classes prepended. Do not overwrite
  in-use/frozen overlays or alter v67. Main queue excludes this later fix on purpose
  for reproducibility; source is patched. New runner logs replacement of the
  configured fixed timer, but the already-running queue compiled its runner before
  that logging addition. BatchNode explicitly sets NanoTimer, so image differences
  can include mismatched animation times; not automatically a Vulkan regression.
-8CPU-only mains ran once with assertions: masked animation layers, spatial clone,
  Cloner, IDList, ray collision, GI projection, material compare, half-float input.
  All exit0, tools/rgi/run-console-examples.py and build/rgi-console-examples.
  These are backend-not-applicable results, not GL/Vulkan image acceptance.
- Still preserve shader/PBR/GI/lightmap/EnvironmentLight code and v67; FPS paused,
  SDK builds user-owned. Continue queue and fix Vulkan-only faults; do not end
  just because a finite group is complete. Updated durable aggregate remains to
  be generated after further queue results. Prior44case report remains valid.

## 2026-12-12 example batch2: DDS cube, SSAO declarations and luminance MRT fixes

- Latest user asks to continue other examples and fix their issues; confirmed
  specification-permitted GL/Vulkan differences may remain. Do not infer that
  any small or unexplained difference is accepted. SDK builds remain user-owned;
  FPS tests remain paused, and P0 submission/GPU/presentation separation still
  applies when performance work resumes. No authored shader, PBR/GI/lightmap or
  EnvironmentLight logic changed. Frozen v67 manifest155entries still exact.
- Added24existing constructor/lifecycle cases: OBJ/MonkeyHead/HoverTank, primitive
  shapes/billboard, hardware skinning/morph, simple/spot lights, three legacy
  shadow examples, Bloom/Fog/SSAO/DOF/Cartoon/ToneMap/RTT/MRT/Poster/Contrast.
  First pass build/rgi-existing-example-batch-2:24attempted,7VKinitialization
  failures (allGLrun),3exact cases. Raw failures retained.
- Fixed three common backend defects: DDS cube Image.depth=6metadata is accepted
  for six independent2Dfaces (genuine single-buffer volumes still rejected by
  2D path); valid uniform vec2[4] name syntax is normalized like vec2 name[4];
  Luminance8 color attachments use R8 storage, R/R/R/1sample views and separate
  identity attachment views. Swizzled views are never used as framebuffer views.
  Added tests for cube face bytes/depth rejection and both array syntax layouts.
- build/rgi-existing-example-batch-2-fixed-r2 reran all7failures on both backends;
  all now run. MRT has three exact nonuniform captures. Others retain measured
  differences; Bloom/Fog/DOF large RGBA maxima mostly alpha, RGBmax5/3/3atframe60;
  SSAO RGBmax7. Do not claim all strict image acceptance or dismiss these as known.
-30targeted compiler/texture/geometry/core tests pass, log
  build/rgi-example-batch-fix-2/unit.log. Engine Vulkan/examples Gradle compilation
  succeeds, build/rgi-example-batch-2-gradle-r2.log (68tasks). First Gradle attempt
  failed local JDK21probe; retry used same installed paths and passed. Windows
  still intermittently fails subprocess creation/0xC0000005; retain failure logs.
- RgiExampleSmoke optional rgi.example.morphSweep changes nonzero geometry morph
  weights before spatial updates, defaultfalse. Separate actual TestMorph run:
  build/rgi-example-morph-sweep, both APIs render three distinct images and run;
  crossAPI differences max3, not exact. Original TestMorph default zero weights
  cannot alone certify dynamic updates. Main-method/input/window acceptance still
  separate. Runner compile error from first callback insertion retained in
  build/rgi-existing-example-batch-2-fixed/compile.log; corrected before actual runs.
- Durable aggregate docs/validation/2026-12-12-existing-example-progress.json:
  44of432candidates covered,44run on both APIs,17exact nonuniform capture cases,
  388not covered. Earlier20/412numbers are superseded for this batch. No FPS,
  complete interaction, or all-example acceptance claimed. Next: broaden instance,
  batching/stencil cases and investigate unclassified image/alpha differences.

## 2026-12-12 Scene6 sampling isolation and allowed API differences

- User now accepts confirmed, specification-permitted GL/Vulkan implementation
  differences without forcing a fix. Do not treat unexplained differences as
  accepted. Preserve v67 and authored shader/PBR/GI/lightmap behavior. FPS long
  runs remain paused; current image-only captures are not performance acceptance.
- tools/rgi/VulkanMipReadback.java reads encoded native mip payloads separately
  from shading. Synthetic linear RGBA8 levels0..6 are exact; generated sRGB
  levels1..6 differ by at most1. OpenGL framebuffer blit and Vulkan image blit
  are exact for all these sRGB levels; GL glGenerateMipmap differs from both.
  Khronos permits implementation-specific mip reduction and anisotropic filtering.
  This fixture does not prove all devices/formats or all Scene6 differences.
- Scene6 material inventory:69images already have supplied mip chains. Native
  readback checked751levels with zero skips/mismatches: GL/VK and source upload
  payloads exact. Raw logs build/rgi-scene6-uploaded-mips/run.log. This validates
  uploaded BC data, not hardware BC decoding/filtering or generated GI resources.
- Finite640x360 no-fog captures: normal6716differentRGBpixels; no material
  anisotropy6716; no material mip sampling5593. Disabling saved postprocessing
  gives1780differentRGBpixels, including4pixels with RGB channel delta>20.
  Maximum RGBA delta230 includes alpha: GL default target returns255 while VK
  retains varying alpha. Do not present this as230RGB error. Explicit matching
  targets and CPU rays at the four outliers are the next isolation step.
- New benchmark-only diagnosticPostFilters retains selected filter class names
  or disables all with none; unchanged is default. diagnosticPixelRays logs mesh
  intersections, not shader alpha discard or deformation. Source assets never
  saved. No runtime shader/GI changes in these diagnostic additions.
- Valid captures build/rgi-scene6-texture-isolation-r2 and inventory/no-post/
  no-shadows companions. Initial rgi-scene6-texture-isolation was INVALID because
  published testdata shadowed project Sponza on VK classpath. Fixed before R2;
  preserve invalid attempt, never use its images/performance as acceptance.
- Durable report docs/validation/2026-12-12-scene6-mip-isolation.json. Example
  coverage remains20of432in this batch,13exact captures;412not yet covered.
  No new full-example, interaction or FPS acceptance has been claimed.
- Explicit RGBA8 matching targets remove ALL alpha differences; with no postFX,
  RGB1674pixels differ, max219. GL window/canvas own a float blit target, but
  LwjglWindow.canUseBlitFramebuffer excludes OffscreenSurface. VulkanOffscreenContext
  creates its own RGBA8 target. Earlier default-target alpha comparison was not a
  matching-format test. Continue using explicit matching targets for image checks.
- Four large RGB outliers at bottom-left(492,134),(492,135),(457,168),(172,173)
  hit alpha-tested geometry null_53/null_85/null_1. Their output alpha is identical
  on matched targets; CPU ray intersections do NOT prove alpha-discard causation.
  Disabling managed shadows leaves these differences. Removing NormalMap reduces
  them substantially (full image550RGBpixels/max32); actual root cause unresolved.
- RgiSceneNormalSampling uses unchanged Unshaded shader and explicit RGBA8 targets
  for24actual NormalMap images.48nearest/trilinear cases are exact and nonuniform,
  log build/rgi-scene6-normal-sampling-r2/run.log. This is axis-aligned sampling,
  NOT Scene6 perspective derivatives/lighting acceptance. Earlier glGetTexImage
  compressed decode vs VK nearest blit showed differences; those are different
  read/decode paths and must NOT be called shader-sampling mismatches.
- Existing PBR DebugValuesMode=1 exposes differing surface normals at the four
  outliers without editing shader source. build/rgi-scene6-normal-debug captures
  preserve these results. With mip sampling disabled, the complete normal image
  is byte-identical (build/rgi-scene6-normal-debug-no-mips). With mip sampling kept
  and existing alpha-discard thresholds set to0, it is also byte-identical
  (build/rgi-scene6-normal-debug-no-discard). Strongly isolates the combination of
  discard and later implicit-LOD normal sampling. Do NOT call disabling discard
  a fix. PBR samples NormalMap after conditional discard; Vulkan specification
  allows OpKill termination/helper behavior to differ. A minimal isolated
  cutout+supplied-mip fixture is still needed before accepting every RGB outlier
  as permitted implementation behavior. No PBR shader edit or backend workaround.
  Diagnostics are opt-in, source assets unsaved, v67 remains preserved.

## 2026-12-11 example compatibility, geometry stage and pixel-isolation priority

- Latest user stopped FPS long-runs, requested preserving v67 and completing
  Vulkan examples. CPU frequency lock remains a suspicion, not proven. Cancelled
  build/rgi-four-version-warm180 during v67 measurement; only GL/v40 finished,
  v71 never ran. Do not resume or present that incomplete batch as acceptance.
- Preserved v67 compiled manifest:155entries verified unchanged. Current source
  continues after v71, not a rollback; frozen v67 files were not overwritten.
- Geometry shader support added in Vulkan compiler/adaptation, program lifetime,
  feature advertisement, descriptor visibility, pipeline creation and barriers.
  Geometry input arrays match vertex outputs; fallback depth remap is performed
  at EmitVertex. Rasterization uses reflected geometry output topology. Original
  TestGeometryShader had an out-of-bounds index1 with one vertex; corrected to0.
  Its3fixed captures now exact GL/VK. Streams/transform feedback/interface-block
  breadth and tessellation are not accepted. No authored shader/PBR/GI edits.
- Generic Shader Nodes import assembly used unordered dependencies/reversed
  insertion. GLSLLoader now emits dependency-before-user order and generator
  preserves it; extension directives retained. Two dependency-order tests pass.
  TestLightingShaderNodes incorrectly loaded .j3md via loadMaterial; corrected
  to new Material. Now both backends run and all3captures are byte-identical.
  TestLineWidth clamps widths for a long renderer label in a small viewport;
  the label itself differs by backend, so full-image parity is not claimed.
- Java11 full build caught a v71 ByteBuffer.get(index,array) use; replaced by
  duplicate().position(0).get(array), only on snapshot capture. Gradle offline
  :jme3-vulkan:compileJava :jme3-examples:compileJava and targeted core tests pass,
  log build/rgi-geometry-gradle-final.log. Isolated20targeted tests pass. Earlier
  startup/toolchain failures retained; Windows still sometimes exits shells with
  0xC0000005. Do not discard these failures or confuse them with test assertions.
- Finite existing-example runner: tools/rgi/{RgiExampleSmoke.java,
  run-example-smoke.py,EXAMPLE_VALIDATION.md}.20of432baseline main candidates
  tested in this batch,20run on both APIs,13have three exact nonuniform captures.
  412not covered by this batch. Constructor/lifecycle only, not original main,
  interactions/window/FPS. Durable per-attempt results and remaining list:
  docs/validation/2026-12-11-existing-example-progress.json. Raw captures under
  build/rgi-existing-example-* and build/rgi-shader-dependency-order-smoke.
- User now promotes deferred automatic sRGB mip/anisotropy differences and
  Scene6 pixel diagnosis to next priority after geometry. NOT fixed. Historic
  no-fog Scene6 still differed6716/6968RGBpixels; do not blame only fog or assume
  identical causes across scenes. Running finite paired texture isolation:
  build/run-scene6-texture-isolation.py, outputs build/rgi-scene6-texture-isolation.
  New harness diagnosticMaterialTextures=unchanged/noAnisotropy/suppliedMips/noMips
  only changes loaded Geometry material textures, not generated GI/shadow/postFX.
  These are diagnostic variants, not fixes or performance acceptance. Results
  pending at this checkpoint. Keep all original shader math and v67 preserved.

## 2026-12-11 slow OpenGL CPU diagnosis and longer warmup requested

- Fixed Scene6 JFR diagnostic: frame mean2.747935ms, CPU callback median2.4813ms,
  main-thread accumulated CPU mean2.689063ms, GPU median0.413440ms with large
  P95/P99 tails13.200704/17.490208ms. Do not add overlapping CPU/GPU intervals.
  JFR main samples8137: material preparation3887, FrameGraph822, native GL335,
  automatic matrices104; remaining samples include shared preparation/collections.
  These are sample shares, not additive millisecond attribution. GC32pauses total
  59.704ms over10000frames, insufficient alone to explain the slowdown. No main
  Java park/monitor events captured; not proof of absent native waits.
- Workload counters exactly match943FPS baseline; NVIDIA version621.01 unchanged.
  Separate unprofiled process telemetry completed36samples. Normal priority,
  all16logical CPUs in affinity, no explicit process power-throttling bits.
  OS power API reports2496MHz throughout; this is not a measured effective clock
  and does NOT prove turbo is disabled. High Performance plan observed. No power,
  affinity, priority or driver setting changed. Specific slowdown cause unresolved.
  Diagnostic reports: docs/validation/2026-12-11-gl-slowdown-diagnostic.json,
  build/rgi-gl-process-state/process-state.json. Raw JFR in build/rgi-gl-slowdown-diagnostic.
- User requires2-3minutes continuous rendering before collection. Added optional
  minimumWarmupSeconds to tools/rgi/RgiSceneBenchmark.java (default0). New trials
  use180seconds BEFORE the existing deterministic warmup/sample sequence. Extra
  phase freezes simulation ticks but exercises camera motion; scoped to static
  Scene6/DrawStress, not animation acceptance. Engine/shaders unchanged.
  build/run-four-version-warm.py measures explicit GL/v40/v67/v71 with one common
  harness, records class paths/hashes/counters and warmup duration. Draw3200 run
  started; no result yet at this checkpoint. Do not substitute v67 for v40.
- Full Vulkan example coverage remains requested and unfinished;432baseline main
  candidates are an inventory, not432passing tests. SDK builds remain user-owned.

## 2026-12-11 exact 943 FPS OpenGL baseline audit

- Matched the user's exact Scene6 fixed-camera historical run:942.799FPS,
  build/rgi-v67-repeat-with-gl-20261211/scene6-fixed/opengl-baseline-a.out.log.
  Its script uses original rgi-input-invalidation-v67-static-ab main.args.
  Compared current R3 fixed GL437.767FPS: identical main arguments/classpath
  and options except output labels. No v71 classpath entry. OpenGLDrv and
  RenderManager resolve to frozen baseline-snapshot-20261207/classes-2;
  Material, UniformBindingManager and RGIRenderer resolve to frozen v40/classes.
- Audited all2802 effective directory classes and classpath JAR files: none
  has a modification time after the943FPS run. Current SHA256s preserved in
  docs/validation/2026-12-11-gl-943-current-code-audit.json; reproducer
  build/audit-gl-943-current.py. Strong evidence that this is the same configured
  GL binary baseline, NOT current-v71 workspace GL. Historical per-file hashes
  were not captured for every dependency; timestamps alone cannot prove historical
  byte identity. Assets/resources not proven unchanged by this class audit.
- No runtime source changes or compilation for this audit. It does not establish
  why throughput fell or prove a Windows-update cause. Pending Draw3200 v67/v71
  R3 run completed; do not use its FPS for acceptance without checking overlap
  with audit activity. No benchmark currently running at this checkpoint.

## 2026-12-11 baseline naming correction

- User's oldVK means v40 (before six standard notification optimizations).
  User's newVK means the six-item optimized path (v67, subsequently v71).
  Earlier high-FPS table941/935fixed,807/863moving,470/408Draw3200 compared
  v67 against v40. Recent retest scripts compared v71 against v67 instead.
  Those are incremental Pass snapshot comparisons, NOT six-item before/after.
  Always state revisions; do not call v67 oldVK without this distinction.
- Current source retains all six notification fast paths. Adapter/Staging/Drv
  bytes equal saved v67 sources; v71 changes are in VulkanParallelRecorder.
- GL high-FPS/current command/options and effective key class paths match;
  inspected class mtimes predate high-FPS runs. Historical hashes for every
  dependency absent: do not overstate complete historical binary proof.
  Audit: docs/validation/2026-12-11-gl-high-current-command-audit.json.

## 2026-12-11 v71 requested repeat with OpenGL, twelve runs complete

- No runtime edits, compilation, profiler, GPU timing or SDK during measurement.
  Scene6 Forward640x360, bypass=true, swapBuffers=false,8000warmup/10000samples;
  camera motion0.125 or0; Vulkan2workers/parallelPasses. Per case run order
  GL, frozenv67, currentv71, currentv71, frozenv67, GL. Candidate class manifest
  verified after every run. This is offscreen elapsed throughput, not window FPS.
- Moving FPS A/B: GL460.275/197.700, oldVK390.544/172.719,
  currentVK230.961/171.760. Fixed: GL197.029/448.225,
  oldVK175.503/403.111,currentVK335.468/373.961.
- Baselines vary dramatically in both directions. All runs retained; invalid for
  precise performance attribution/acceptance, not evidence of a proven Windows
  update cause. Do not compare peaks, average across environment drift or claim
  currentVK meets GL. Static current also did not consistently exceed current GL.
- All9 captures for each currentVK run exact frozenVK. Scene6 cross-API pixel
  differences persist identically on old/newVK; overall visual acceptance fails.
- Raw configs/logs/captures: build/rgi-v71-retest-with-gl-20261211.
  Reproducer build/retest-v71-with-gl.py; durable results
  docs/validation/2026-12-11-v71-retest-with-opengl.json. No active test remains.

## 2026-12-11 v71 camera-motion isolation after reported Windows update

- No further runtime edits. Same-v71 uninstrumented camera ABBA: fixed409.316,
  moving382.476, moving391.416, fixed329.038FPS. Stationary baseline drift is
  larger than the camera effect; this run is INVALID for precise performance
  attribution/acceptance. Do not average it into a claimed camera regression.
- Frozen v67 stationary control375.098FPS; compiled manifest verified before/after.
  The unchanged baseline also degraded substantially. New edits cannot alone
  explain this slowdown, but a specific Windows-update cause is not proven.
- Separate JFR/GPU diagnostic: fixed/moving GPU median0.429024/0.429952ms;
  main CPU mean2.568750/2.609375ms (instrumented, not acceptance timings).
  Builds307/307, retained captures67/67, sequence captures189/189;
  parameter reuse updates1/1173011; native batches recorded19372/30577.
  Counts include warmup/setup; samples restricted to measured frames8001..18000.
  Samples increase in dynamic parameter upload/matrices/sequence replay, not a
  demonstrated explosion in stable material invalidation. No exact per-stage
  attribution of the previous GL/VK gap is established.
- JFR logs warn Unable to resolve PDH index230. Do not repair Windows counters,
  change power settings or blame this warning without an authorized diagnosis.
  Pre-run GPU P8/2% is idle telemetry, NOT evidence of throttling during rendering.
- Evidence: docs/validation/2026-12-11-camera-motion-post-update.json.
  Reproducers build/profile-v71-motion-cost.py, summarize-v71-motion.py,
  compare-v71-camera.py, check-v67-after-windows-update.py. Outputs preserved.
  No active processes, SDK build or shader edits. Need stable post-update paired
  baselines before accepting/rejecting v71 FPS. Existing correctness results stand.

## 2026-12-11 moving Scene6 follow-up, Windows update reported

- User reports Windows 11 updated during this work. Do not combine pre/post-update
  FPS or attribute earlier variation to Windows without evidence. Rebaseline GL/VK
  in the same current environment; retain P0 CPU/GPU/presentation separation.
- Current candidate v71 is v67 inputs plus VulkanParallelRecorder snapshot storage
  reuse and suppression of the worker's duplicate comparison of the exact snapshot
  already rejected by the producer. Recycle clears that reference. Stable snapshot
  hits are unchanged; GPU slot completion, resource generation and order remain.
  v71 compiled;596 selected tests, Geometry48/sampled40,1100mesh pressure0/2,
  Lighting72frames/mode exact previousVK, and Pass0/2/4 CPU-oracle/GL tests pass.
  Existing cross-API Lighting3/4frame mismatches remain. v71 FPS not measured.
- v68 uniform lookup changes and v69 partial parameter upload were rejected for
  no stable FPS gain. Runtime VulkanLegacyAdapter/ParameterStaging/Drv restored
  from build/*-v67.java. v69 initially failed a PBR replay because source-local
  revisions were compared across different staging sources; fixed and tested,
  then still rejected on performance. Do not restore that incomplete prototype.
- v70 snapshot reuse passed596 selected tests, Geometry48/sampled40,1100mesh
  pressure0/2workers, Lighting72frames/mode exact previousVK (existing3/4 GL frame
  differences remain), and parallel Pass0/2/4worker CPU-oracle/GL checks.
- v70 movingScene6 FPS first round GL1048.764/968.759, v67 855.301/860.021,
  candidate880.785/886.977; repeat GL989.216/948.275, v67 844.746/883.969,
  candidate850.032/869.624. Improvement is NOT stable; do not claim GL parity.
  Draw3200 first round regressed, repeat improved; all raw runs are preserved.
- Isolated v70 diagnostic:30551 recorded batches,3213 snapshot allocations,
  27338 storage refreshes. This proves reduced allocations, not FPS acceptance.
  Earlier v67 diagnosis showed similar Draw captures fixed/moving, but roughly65
  parameter uploads/frame when moving. Most copied1328/1344bytes per update.
  CPU JFR samples overlap and instrumented GPU medians are not a full gap attribution.
- Durable data: docs/validation/2026-12-11-scene6-moving-optimization.json.
  Raw matrices: build/rgi-v68-motion-optimization-ab, rgi-v69-motion-optimization-ab,
  rgi-v70-motion-optimization-ab and rgi-v70-motion-optimization-repeat.
  Reproduce v71: build/compile-input-invalidation-v71.py, verify-v71.py,
  check-v71-pass-snapshots.py. No SDK build, shader/protected lighting edits,
  commit or push. No active benchmark remains at this checkpoint. Phase4
  visual/performance acceptance remains incomplete. Next rebaseline all backends
  after the reported Windows update before judging v71 performance.

## 2026-12-11 v67 repeat including OpenGL (requested recheck)

- Re-ran frozen v67 vs v40 and OpenGL without runtime edits, compilation,
  profiling or SDK activity. All eighteen runs completed; candidate manifest
  verified before/after every run. Run order per configuration: GL, oldVK,
  newVK, newVK, oldVK, GL. Elapsed offscreen throughput, not presentation FPS.
- FPS A/B: Scene6 moving GL940.096/963.419, oldVK765.872/783.522,
  newVK807.159/863.215. Scene6 fixed GL942.799/908.774,
  oldVK867.479/901.132, newVK940.699/935.223. Draw3200 moving
  GL292.101/302.366, oldVK421.170/394.222, newVK469.701/407.918.
- All six new/old VK pairs improved this round; moving Scene6 remains below GL.
  The previous694.402FPS run was not reproduced but remains a recorded failure;
  this does not prove OS interference. Do not discard variance or quote only peaks.
- All9 new/oldVK captures per run exact. Draw3200 also exactGL in both repeats.
  Scene6 GL/VK pixels still differ, identically for old/newVK. Global phase4
  performance/visual acceptance remains incomplete. Six standard stable scans
  use mutation notifications; untracked/custom fallback and GPU hazards remain.
- Reproducer: build/retest-v67-with-gl.py (uses a fresh output directory).
  Full results/configs: build/rgi-v67-repeat-with-gl-20261211;
  durable summary: docs/validation/2026-12-11-v67-repeat-with-opengl.json.
  No active benchmark remains. No source edits, SDK build, commit or push.

## 2026-12-11 v67 retained-input checkpoint (not global acceptance)

- Follow-up measured-frame diagnosis (same frozen v67, no source/binary change):
  build/profile-v67-measured.py records JFR only for frames8001..18000 and enables
  threadCpuTiming on both v40/v67. Main-thread CPU mean1.257813->1.187500ms;
  diagnostic throughput781.948->820.551FPS; all9 own-VK captures exact. Do not
  substitute these instrumented numbers for the acceptance matrix below.
  Summary: build/rgi-v67-measured-profile/summary.json. Inclusive samples overlap.
  Current still samples actual Parameter.invalidate callbacks and sequence replay.
- The original694.402FPS run is sustained degradation, not one exceptional pause:
  1000-frame block means1.160,1.619,1.614,1.711,1.467,1.744,1.401,1.454,1.126,
  1.105ms. Max8.941ms, only6frames>5ms. It was not reproduced in the instrumented
  pair; its cause remains unproven. Do not label it a proven system/GC issue.
  This follow-up changed only diagnostic scripts/docs. No active native process.

- Current source matches frozenv67; all compiled-manifest hashes rechecked after
  the final matrices. Eager mutation reconciliation retained; v66 parameter queue
  rejected for no measured CPU win. The foreign MatParam subscription repair stays.
  ChangeTracker single-listener direct dispatch and ListMap arraycopy/tail clearing
  also remain. No shader or protected lighting algorithm edits; no SDK build.
- Six standard stable scans use notifications/aggregate validity: material/layout,
  sequence structure, native texture identity, sequence image lookup, sampled
  state and vertex snapshot. Raw/custom inputs without notifications retain
  fallback. Selection/flags, current camera/GI/shadow data and GPU hazards remain;
  do not claim literal zero CPU or universal custom-object caching.
- 593 selected tests passed. Geometry48 + sampled40 +1100mesh pressure pass0/2
  workers. Lighting72frames/mode exactly match frozenoldVK. Existing GL/VK3/4frame
  mismatches remain, so full cross-API acceptance is NOT complete.
- FINALv67 FPS (elapsed offscreen throughput, same configs, two repeats):
  Scene6 moving: GL968.281/959.094, oldv40VK836.305/847.038,new881.651/694.402.
  Draw3200 moving: GL313.990/316.359, old432.498/409.523,new437.941/424.609.
  Scene6 fixed: GL952.340/927.565, old880.582/884.878,new896.054/928.814.
  All9 own-VK captures per run are byte-identical. FixedScene6 and Draw3200 beat
  oldVK in both repeats; movingScene6 does NOT pass. Retain the694.402run.
- Full results: docs/validation/2026-12-11-retained-notifications.json. Reproduce
  via build/finish-v67.py (compile helper separately), or the individual run scripts.
  No active benchmark remains. No commit/push or SDK compatibility claim this turn.
- A host snapshot confirmed i7-11700,8cores/16threads, CPU performance~155%nominal;
  GPU P8/2% snapshot was outside a known measured frame. No proven OS cause for
  the slow run. Future diagnosis must align telemetry/profiling with measured
  frames, preserve fixed config and separate CPU submit/GPU/presentation per P0.
- Next: explain the movingScene6 long-frame run before another optimization;
  finish existing GL/VK pixel differences and full phase4 coverage. Advanced
  FrameGraph draw-list scheduling/ViewUBO changes remain deferred. Do not present
  historicalv65/v66 wins below as finalv67 results.

## 2026-12-11 v66 compiled and correctness verified (FPS collecting)

- Source matches compiledv66. 593 selected unit tests passed, including the final
  repeated-edit assertions: known-invalid B is not reread when only A changes.
  Captured input arrays preallocate at construction; stable matches do not walk
  all parameters. Same-name edits coalesce to one reconciliation on consumption.
  Unlike v62, failed variants drain edits and preserve aggregate invalid counts.
- Foreign MatParam replacements are observed even before matching the snapshot;
  subsequent setter restoration no longer stays invisible. Tests also confirm
  detached foreign setters do not invalidate the live replacement.
- Geometry48 + sampled40 +1100mesh pressure pass0/2workers. Lighting72frames/mode
  exactly match oldVK; existing GL/VK3/4frame mismatches remain. No shader or
  protected lighting algorithm changes. v65 backups under build/*-v65.java.
- v66 movingScene6 GL933.149/889.207, oldv40VK836.705/807.914,new850.593/828.359.
  All9 own-VK captures exact. Draw3200 then staticScene6 are currently running
  through build/run-v66-acceptance.py. No compilation/other graphics in parallel.
- Next prepared diagnostic: build/run-v66-thread-cpu-ab.py (v65 versus v66,
  threadCpuTiming enabled on both). This is CPU attribution, not acceptance FPS.
  Run only after acceptance script finishes, if still needed to assess coalescing.
- v65 staticScene6 GL925.251/968.982, old887.724/857.872,new921.633/802.998.
  Original reference safe880.741/813.511, unsafe544.335/971.891,new750.026/893.053.
  Keep all results; large within-version variance remains, no overall acceptance.
- Standard six scans use notifications; raw/custom exposed inputs retain fallback.
  FrameGraph Pass/variant scheduling deferred. Results are offscreen throughput,
  not separate GPU render or Windows presentation timings (P0 still applies).

## 2026-12-11 v65 mutation-dispatch candidate (FPS collecting)

- v64 measured-frame JFR finished: build/rgi-v64-jfr-exact. Current4511 vs
  unsafe3333 main-thread samples; these are overlapping samples, not additive ms.
  Both spend time in GPUScene MaterialWatch and temporary GI binding restoration.
  Current also spends samples in ChangeTracker and named-input reconciliation.
  Do not attribute all frame-time difference to static Draw checks or the OS.
- Reduced single-listener ChangeTracker dispatch to a direct call; multiple
  listeners retain exception aggregation and captured-subscription semantics.
  ListMap removal now uses overlapping arraycopy and clears the unused tail,
  avoiding a Java element-shift loop and retaining removed values. Mutation-only
  changes; no new per-frame queue/counter/sweep or shader/lighting algorithm edit.
- 592 selected unit tests pass, including failing-listener/replacement coverage.
  Geometry48 + alternating/unique sampled40 +1100mesh pressure pass0/2workers.
  Lighting72frames/mode exactly match oldVK; existing GL/VK3/4frame failures remain.
- build/run-v65-performance.py running frozen binaries, Scene6 then Draw3200.
  Do not compile or run another graphics workload until it finishes. Current
  source matches compiledv65. No performance acceptance yet.

## 2026-12-11 v64 sampled-binding variants (performance collecting)

- Recapture audit identified ApplyExposure.Exposure: the automatic exposure pass
  alternates two history textures. Old safe/current recaptured one Draw per frame;
  unsafe stopped because it ignored this real binding change. Static converged
  pixels alone do NOT validate the unsafe path for changing exposure.
- Generic default retained draws now keep up to4 sampled-binding variants per
  program/target/ordinal, within existing global budgets. Only misses consider
  retaining an alternate; numeric, structural and native-resource edits retain
  their invalidation behavior. Repeated switches promote the matching record;
  unchanged hits do not reorder the list or maintain timestamps.
- 591 selected tests pass. TestRGIRetainedGeometry adds40frames:24 alternate two
  visibly different textures (2captures total),16 stream unique bindings (<=4
  records). All pixels exactGL/VK,0/2workers. Existing48frame mutations and1100mesh
  pressure pass. Lighting72frames/mode exactoldVK; existing3/4GL/VK failures remain.
- v64 FPS complete: Scene6 GL910.167/936.801, oldVK842.373/857.896,
  current719.200/811.254. Draw3200 GL296.382/316.847, old414.482/412.715,
  current441.374/449.231. All9 own-VK captures/run exact. No overall acceptance:
  Scene6 still loses despite recaptures dropping18098->67 over the whole run.
- build/profile-v64-exact.py now samples only measuredframes8001..18000, current
  and preserved unsafe reference. Collect and inspect before choosing another edit.
  Profiling FPS is not acceptance. Manifest:
  build/rgi-input-invalidation-v64/compiled-manifest.json.
- No shader/lighting algorithm modifications, no SDK build, no performance
  acceptance yet. Source matches compiled v64, unlike prior pending v63 entries.

## 2026-12-11 v63 eager input reconciliation (FPS still not accepted)

- Frozen candidate v63 moves captured parameter comparison from Draw consumption
  to actual named-input mutations. Aggregate invalid counts replace the changed
  parameter scan; stable matching and burst tests allocate zero bytes.
- Regression found wrap setters publishing before committing their values. Fixed
  Texture2D/3D/Array/CubeMap setters and final deserialization notifications;
  added a callback-observes-new-state test. No shader or GI/lightmap algorithm edit.
- 589 selected tests pass. Geometry48/baseMesh48 and1100mesh/6frame pressure checks
  pass0/2workers. Compute/storage/UBO/alias/vertex/parallelPasses pass. Lighting72
  frames/mode exactly match oldVK; pre-existing3/4GL-VK mismatch frames remain.
- Frozen v62 Scene6: GL895.490/915.911, oldVK822.147/713.210, new804.477/469.782FPS.
  Keep the severe second-candidate result, not silently discard as OS noise.
  Draw3200: GL276.185/286.388, old421.904/402.653, new436.574/427.500FPS.
  Original reference safe830.505/729.242, unsafe923.021/921.626, current812.750/
  782.390FPS. All9 own-VK captures/run exact; unsafe gap still demonstrated.
- v63 Scene6 GL919.587/884.244, old729.776/791.284, new817.615/805.814FPS.
  Draw3200 GL275.082/293.622, old368.289/402.043, new331.915/412.762FPS.
  Original safe819.110/834.536, unsafe862.627/858.028, current778.779/834.926FPS.
  All9 own-VK captures/run exact. Variability and remaining gap prevent acceptance.
  Compiled SHA manifest is build/rgi-input-invalidation-v63/compiled-manifest.json.
- Recapture audit prepared: build/audit-v63-recaptures.py. Current and old safe
  both capture about one retained Geometry per frame; unsafe stops after4000frames.
  Find the exact material/dependency before suppressing this rebuild. No shader edit.
- v62 material/test snapshots preserved under build/*-v62.java for a targeted
  comparison/revert if v63 loses. Do not undo unrelated working-tree changes.
- Standard six-check paths use notifications; raw/custom exposed inputs still
  fall back. FrameGraph Pass/variant scheduling remains deferred. P0 GPU/render/
  presentation separation is not complete: these are offscreen elapsed throughput.

## 2026-12-11 v61 notification consolidation (performance still not accepted)

- Latest compiled implementation is v61. v59 removed shared material notifications
  from per-Draw override dependencies. v60 consolidated mesh/override native
  dependencies, removing duplicate subscriptions and resource generation reads.
  v61 avoids allocating a per-value ChangeTracker when a material-owned parameter
  already publishes through its named binding, and removes redundant event counters.
  Foreign parameter insertion still transfers its independent value subscription.
- 585 selected JUnit tests passed. Geometry48 and1100mesh/6frame pressure test passed
  with0/2workers. Compute/storage/UBO/alias/vertex/parallelPasses checks passed.
  Lighting72frames per mode match preserved old Vulkan; existing3/4 GL/VK mismatch
  frames remain unresolved. No shader or lighting algorithm edits; no SDK build.
- v61 Scene6 same-config moving camera: GL898.250/860.208, old-v40 VK789.184/814.011,
  current819.636/813.065FPS. Original diagnostic reference retest: safe829.934/
  792.916, unsafe938.286/934.521, current804.784/704.145FPS. All9 own-VK captures
  per run exact. No claim of reaching unsafe speed or GL performance acceptance.
- Current-build isolation in build/isolate-v61-retained-checks.py changes ONLY
  build overlays, never production: mode0 normal matching, mode1 skip retained
  material matching after4000warmup frames, mode2 retain shared material consumption
  while skipping other matches. Keep this distinct from the original six-skip
  diagnostic. Initial mode1 is904.740/914.316 vs mode2 775.775/791.533FPS.
- Audit v59 found400 retained snapshots sharing85 material inputs across84materials,
  2033 named subscriptions/2024bindings, maximum2 listeners per binding. No large
  fanout demonstrated. v61 audit now also records tracked/untracked input coverage
  and exact validation/adoption counters; collect build/rgi-v61-subscription-audit.
- Next: use that audit to locate residual validation work; keep GPU hazards,
  current camera/shadow/GI values and resource lifetime. Standard paths eliminate
  stable scans, raw/custom mutable inputs still retain comparison fallback.
  Complete FrameGraph Pass/variant scheduling remains explicitly deferred.
- Results are offscreen elapsed throughput including submission waits, not separate
  GPU rendering or Windows presentation. P0 baseline separation remains required.

## 2026-12-11 v59 pending redundant-notification removal (historical)

- Frozen-v58 performance is running in session35438 (Scene6 then Draw3200);
  do not compile concurrently. Source has v59 changes not yet compiled:
  VulkanRetainedMaterial no longer subscribes its override inputChanges to
  materialInputs.changes; matchesTracked already consumes shared material inputs
  directly. VulkanMaterialInputs.changes tracker is now lazy (external tests still
  use it). Avoid duplicate fanout and checking unchanged overrides on material edits.
- Added materialEditsDoNotRevalidateUnchangedWorldOverrides test; not run yet.
  Scripts compile/check-input-invalidation-v59*, check-v59-pressure/storage-paths,
  check-base-mesh-v59 and check-sampled-notifications-v59 are prepared.
- v58 passed all correctness checks:582 JUnit; geometry48/baseMesh48; pressure
 1100meshes/6frames, mass edits rebuild1100 then0; compute/storage/UBO/alias/vertex/
 parallelPasses0/2workers. Lighting72frames/mode exact oldVK;3/4GL/VK differences
 remain unchanged. Source example includes optional cachePressure documented use.
- Measured-only JFR now valid: build/rgi-v58-jfr-exact asserts frame range8001..18000.
  current3792 main samples,unsafe3450. It shows notification dispatch and shared
  material matching on current. DeepEquals is chiefly GPU Scene MaterialWatch,
  NOT VulkanMaterialInputs; do not conflate it with retained parameter comparisons.
  Inclusive counts overlap; no per-stage milliseconds inferred. Timed-delayed v57
  recordings were warmup-only and must not be used as steady-state evidence.
- Await v58 FPS; then compile/test v59, performance and unchanged pixels against
  preserved oldVK/GL/unsafe. Do not claim all six accepted or performance achieved.

## 2026-12-11 v58 named-binding queue candidate

- v57 JFR delayed-by-time captures were NOT steady-state: Frame events prove
  current coveredframes2..4493,unsafe1..4311,zero measuredframes. Do not use their
  sample percentages for steady-state comparison. Code inspection still found
  VulkanMaterialInputs.watchBinding() was never wired, so map edits selected
  a full parameter scan.
- v58 subscribes each captured name at creation and validates only queued names
  for tracked maps even after insertion/removal/replacement. Matching cardinality
  and notifications for every captured key prove membership. Exposed mutable maps
  keep fallback; map replacement and native-resource checks remain. No GI code edit.
- Added tests prove replacing A leaves B unread and does no getValue(i) scan;
  unchanged subsequent matches do not access the map. Equal-size A->C replacement,
  foreign-value edits, wrong types, and restores are checked.582 JUnit passed.
- v58 geometry48frames, pressure1100meshes/6frames including combined mass changes,
  compute/storage/vertex/parallelPasses checks passed0/2workers. Lighting comparison
  still running; collect before claiming exact72frames/mode.
- Next: build/profile-v58-exact.py starts/stops JFR using WARMUP/SAMPLES frame
  counters, asserts all recorded benchmark frames are measured. Then run v58
  Scene6/3200Draw same-config FPS without recording. No performance acceptance yet.

## 2026-12-11 v57 performance and preserved unsafe comparison

- v57 Scene6 completed: GL947.020/940.379; old-v40 VK850.962/827.539;
  current858.452/824.898FPS. Draw3200 GL309.802/302.323;
  old435.614/404.775; current423.696/430.473FPS. All9 own-VK captures/run exact.
  No steady performance win established; do NOT claim FPS acceptance.
- Crucial controlled retest with the original preserved diagnostic binaries,
  identical benchmark class/config, same moving camera: original safe820.341/
  818.959; unsafe checks bypass994.643/992.342; current-v57877.902/865.404FPS.
  All9 captures/run exact. Unsafe branch activation4000frames confirmed. The
  large bypass gain still exists TODAY, cannot dismiss it as machine drift.
- Current/unsafe sampling is running via build/profile-v57-current-unsafe.py,
  delayed JFR15s for12s,20000sampleframes. Diagnostic only, not FPS acceptance.
- Expanded TestRGIRetainedGeometry cachePressure source now includes6frames,
  shared material3edits +1100vertex edits coalescing to1100rebuilds then0.
  Compile/run build/check-v57-pressure-expanded.py AFTER profiling; production
  classes remain frozen-v57. Previous4frame pressure test already passed0/2workers.

## 2026-12-11 v57 input ownership and six-check coverage

- v57 adds a Mesh-aware RGILegacyVertexInput overload (raw default fallback),
  allowing standard Mesh-owned vertex membership to use capture-time notifications.
  Raw mutable attribute/instance arrays and custom buffer subclasses still validate.
- IMPORTANT pressure regression: input lookup eviction previously retired the
  native input while a PreparedDraw still owned it. Native retirement now happens
  inside ImportedInput.release only at the final owner, alongside unsubscription.
  TestRGIRetainedGeometry -Drgi.retained.cachePressure=true draws1100 unique meshes;
  unchanged frames must rebuild0; deleting an evicted input's vertex buffer must
  rebuild1. Passed0/2workers with exact GL/VK pixels. Do not restore eviction-time
  transientResources.add(input.handle).
- v57 compiled;580 selected JUnit passed;48 Geometry mutation frames exact for
  Box/base Mesh with0/2workers. Compute16/storage4/UBO4/alias8, Vulkan vertex6 and
  parallelPasses32x24 CPU-oracle tests passed0/2workers. Lighting72frames/mode
  match old Vulkan; existing3/4 cross-API mismatch frames remain unresolved.
- Forked uninstrumented allocation probe:50000 stable matches allocate0 bytes;
  bursts of2048 parameters each published3times,64batches allocate0 bytes.
  This is publication/validation accounting, NOT full-frame or Draw-rebuild P99.
- v56 completed performance: Scene6 GL931.614/826.995,old775.474/852.197,
  new806.968/868.076FPS. Draw3200 GL295.498/316.822,old393.331/406.983,
  new415.604/445.899FPS.9 old/newVK captures per candidate run exact.
  Large inter-run variation persists; no generalized performance acceptance.
- v57 performance currently running sequentially: run-input-invalidation-v57-ab.py
  then -draw-ab.py. Collect completed.json/logs before handoff. Candidate class
  hashes stored in build/rgi-input-invalidation-v57/compiled-manifest.json.
- Six-check audit and limits: docs/validation/2026-12-11-retained-notifications.json.
  Standard stable paths avoid repeated scans; selection/aggregate flags still cost
  something. Do not claim zero total CPU overhead or all custom paths optimized.
  Full FrameGraph Pass/variant scheduling remains future work. No SDK build,
  no shader/lighting algorithm changes, no push. Reference binaries remain v40.

## 2026-12-11 retained notification optimization (acceptance remains open)

- Active user request: replace all six unsafe diagnostic bypasses with mutation
  invalidation, no new stable-frame polling/allocation. Keep dynamic matrices,
  GI/shadows, GPU hazards/lifetime; compare old VK/new VK/GL and pixels. No SDK
  build/launch, no shader/lighting algorithm edits, no commit/push this turn.
- v46-v51: native texture storage replacement notifications; shared uniform-layout
  notifications; Mesh structure notifications and copied LOD binding arrays;
  sequence common-state validation at capture; lazy empty sampled dependencies.
- v52-v53: RenderState/TechniqueDef publish mutations; retained states omit
  stable revision reads. Override comparisons run only on input publication or
  changed SafeArrayList snapshots. Standard no-op state setters do not fan out.
  Geometry groups index records by framebuffer identity, with no separate map
  for a single-target group. This is NOT a complete FrameGraph Pass/variant key.
- v54-v56: native vertex storage changes invalidate dependent inputs only,
  including shared-storage alias rebinding/deletion. Removed global vertex
  storage generation. ImportedInput subscriptions are reference-owned by both
  the input lookup and retained Draws: lookup eviction must NOT close a watch
  still used by a Draw (important for >1024 unique inputs).
- Mesh subclasses inheriting the structural accessors are classified once per
  Class during capture; their private Mesh fields use the same setter tracking.
  Box etc now use the fast path. Custom accessors/buffers keep compatibility
  validation. Accepted tracked sequences reuse counts/topology and do not repeat
  structural state checks; dynamic GPU readiness/RT conflicts stay active.
- v53 compiled and passed573 selected JUnit tests,48 Geometry frames exact GL/VK
  for Box/base Mesh with0/2workers. Lighting matched72 old-VK captures per mode;
  existing3/4 GL-VK mismatched frames remain failures, not accepted parity.
  v56 compiled;577 selected tests passed. Expanded isolated checks running in
  build/rgi-input-invalidation-v56; collect their results before claiming coverage.
- Allocation test now forks an uninstrumented JVM:50000 stable matches allocate
  0 bytes. Initial7.2MB came from Mockito inline advice, confirmed in alloc.jfr;
  do not report it as production allocation or claim zero total CPU cost.
- Same-config Scene6 moving .125,8000warm/10000sample,v53: GL966.032/945.674;
  oldVK826.060/784.771; newVK850.558/869.147 FPS.9 own-VK captures per new run exact.
  New is higher this round but GL still leads and baseline varies. v50: GL979.526/
  945.015,old825.667/846.196,new821.618/866.867. v50 Draw3200:GL314.890/309.632,
  old433.084/428.212,new426.559/410.523. v56 performance is NOT measured yet.
- Preserved reference v40 binary origins audited in
  docs/validation/2026-12-11-baseline-origin-audit.json. Same old engine + old
  harness reproduced856.012 then765.577 FPS, so loss of historical890-900 cannot
  be attributed to the new source alone. Exact machine cause not established.
- Results are offscreen submission/elapsed throughput, NOT separated GPU or
  Windows presentation. P0 presentation baseline remains pending.
- Remaining: finish all stable-path bypass coverage (notably raw mutable vertex
  arrays and custom/untracked paths), complete Pass/variant direct selection,
  mass-edit allocation/latency, final same-config FPS and cross-API parity.
  Do not claim all six are done or performance acceptance. Latest sources are
  v56; preserved v40 is the reference. No new compatible SDK build was produced.

## Geometry binding variants and sampled/source notifications (validation in progress)

- User requested eliminating the six retained-check categories from the old
  diagnostic bypass using mutation notifications, with no added stable-frame
  polling/allocation. Dynamic matrices, GI/shadow binding, GPU readiness,
  hazards and lifetime management must remain. The complete request is NOT done.
- Geometry now exposes lazy getDrawBindingChanges(); Mesh/Material reference
  replacements publish, equal references and transforms do not. Cloning clears
  subscriptions; reading invalidates existing bindings. VulkanDrawCache subscribes
  once per source and removes subscriptions on retirement/collection. Current
  code retains Mesh/Material binding variants and selects the current group on
  setter notification, with no new stable source-lookup revision check. Retained
  callbacks use matchesTrackedInputs to omit covered source identity comparisons.
- v42/v43 initially retired the entire group on replacement. This was WRONG for
  repeated internal material switches: Scene6 submissionBuilds rose from351 to
  360950; v43 current705.600/705.440FPS versus v40 baseline848.277/878.062.
  v44 corrects this by preserving binding variants. Do not restore the destructive
  v42/v43 invalidation scheme. Both candidates' nine own-Vulkan captures were exact.
- v44 also subscribes standard sampled Texture/Image inputs once per material
  sequence (deduplicated), invalidating the existing valid flag on mutation.
  Tracked stable samples skip VulkanSampledState polling; custom samples retain
  fallback, live shadow updates and readiness/RT-conflict guards remain.
- v44 compiled;534selected JUnit passed. TestRGIRetainedGeometry passed48frames
  against GL with0/2workers. SinglePass+environment and MultiPass each matched72
  baseline Vulkan frames; their3/4 GL/VK mismatches remain unchanged and are failures
  of cross-API parity. Scene6 nine captures per current run matched v40 exactly.
  Throughput v40 baseline884.363/819.257, v44 current777.619/901.099,
  GL1002.270/1005.626FPS: direction reversal means no performance acceptance.
- Current v45 additionally replaces sameSources array/string scans with shader
  and stage update/disposal notifications. Shader.getSources now returns a cached
  read-only view; addSource/removeSource/stage setters publish changes. Source
  edits use Java API notifications; authored GLSL and protected lighting algorithms
  are unchanged. This API migration is pending full v45 validation.
- v45 engine compiled. Active isolated pipeline: build/check-input-invalidation-v45-junit.py,
  check-geometry-subscription-v45.py, check-sampled-notifications-v45.py, then
  run-input-invalidation-v45-ab.py. Poll actual process/logs; do not assume success.
  v40 binaries are the comparison reference. No SDK build/export or git push.
- Raw evidence: build/rgi-input-invalidation-v42*, v43*, v44*, v45* and report
  docs/validation/2026-12-10-geometry-binding-notifications.json. The test settings
  equal historical .125 movement/640x360/8000warmup/10000samples. v42 GL itself
  drifted595.227->718.107FPS; do not blame all regressions on system state.
  CPU submission wall time includes waits; GPU duration and Windows P0 presentation
  remain unmeasured. Remaining scope includes sequence structural validation,
  material/layout/override dependencies, vertex membership and native image handles,
  direct Pass/variant lookup, 3200Draw comparison and mass-mutation latency.

## 2026-12-08 owned MatParam revision fast path retained, acceptance still open

- `VulkanMaterialInputs.Parameter` now reads the existing `MatParam` change
  revision for material-owned parameters without adding a listener. The map
  still publishes changes; an unchanged source/revision avoids deep comparison
  during GI bind/restore validation. Source replacement and actual revisions
  still use the original comparison/fallback. No GI/PBR shader or SDK code
  changed. The engine candidate compiled and 529 selected JUnit tests passed.
- Scene6 Forward 640x360 moving 0.125, offscreen, 8000/10000 warmed ABBA:
  v21 Vulkan 885.426/887.503 FPS, candidate 899.724/885.244 FPS; OpenGL
  brackets 1010.335/981.595 FPS. Both candidate runs matched nine Vulkan
  baseline captures byte-for-byte. The A pair improved, the B pair did not;
  this is not evidence that the full Vulkan-versus-OpenGL gate passed.
- The 3200-Draw moving workload (3000/5000 warmup/sample) gave v21 Vulkan
  268.063/286.690 FPS and candidate 286.297/277.942 FPS. Brackets shifted
  substantially, so no robust throughput conclusion follows. Main RGBA output
  matched. The 3200-material/16-parameter burst and 32-material burst both
  completed; reported queue allocations were zero in their measurement loop.
- In separate same-config measured-frame JFR profiles, Vulkan baseline had
  30 `VulkanMaterialInputs.validateInputs` leaf samples in 984 main-thread
  samples, candidate 12 in 956. JFR sampling and machine drift prevent a
  millisecond attribution; uninstrumented ABBA remains the FPS evidence.
  The paired OpenGL profile had 799 main-thread samples. `HashMap.getNode`
  appeared in both GL/VK (132/109 leaves); most observed callers were shared
  MaterialDef/ListMap lookups, so do not treat that collection cost as
  Vulkan-exclusive. `ListMap.remove` was also shared (53/47 leaves) and its
  Vulkan call stacks came from GI binding restoration. Vulkan-exclusive leaves
  included 25 retained sequence replays and 23 resource-dependency checks.
  Report: docs/validation/2026-12-08-owned-param-revision-v40.json. Raw files
  under build/rgi-input-invalidation-v40-ab/, -v40-draw-ab/, -v40-jfr/ and
  build/rgi-scene6-paired-jfr-v39/. GPU render/presentation were not timed in
  these runs; the Windows P0 presentation baseline is still required.
- Next investigate retained sequence replay and resource-dependency validation
  with direct timing, then native descriptor/image handle stability. The 12
  remaining material-validation samples and machine-noisy FPS result do not
  justify repeating this parameter-only optimization as the main solution.

## 2026-12-08 repeated shader-source validation trial withdrawn

- Tested checking a Shader Program's source once per adjacent run of cached
  Draws during retained material-sequence replay. The candidate compiled and
  matched nine moving-camera Vulkan captures byte-for-byte against production.
  Same-config 8000/10000 warmed Scene6 ABBA throughput was production
  903.794/888.868 FPS and candidate 903.035/878.413 FPS. OpenGL brackets were
  1002.273/985.122 FPS. The change did not improve throughput and was removed.
  Report: docs/validation/2026-12-08-source-validation-v38.json; raw diagnostics
  under build/rgi-input-invalidation-v38-ab/. These are offscreen runs with
  CPU submit/platform gap data, not a Windows presentation baseline.
- Source inspection confirms prepared parameter versions commonly reuse their
  immutable descriptor and completed UBO slice. The first changed native
  command words in the prior reuse trace are VkDescriptorSet/VkImage handles;
  eliminating a repeated Java shader-source check does not stabilize them.
  Do not assume a cached high-level Draw implies native VkCommandBuffer reuse.

## 2026-12-08 Scene6 parallel native Pass recording confirmed useful

- With native reuse/worker submission disabled, 2 recording workers and the
  same 8000/10000 warmed moving Scene6 settings, parallelPasses=false ran at
  770.639/760.363 FPS and parallelPasses=true at 828.729/779.320 FPS in ABBA
  order. Both parallel runs matched nine own-backend serial captures exactly.
  This supports keeping the existing default-on parallelPasses path; serializing
  Passes would widen the OpenGL gap. The second parallel run slowed with machine
  state, so use bracketed comparisons. Report:
  docs/validation/2026-12-08-scene6-parallel-passes-ab.json and raw logs under
  build/rgi-scene6-parallel-passes-ab/. No presentation timing was collected.
- A separate same-config 10-versus-20-Pass group ABBA measured 10-pass
  834.643/819.724 FPS and 20-pass 820.742/828.133 FPS; both 20-pass runs
  matched nine own-backend captures. The pair direction reverses under machine
  drift, so no robust benefit justifies changing the default group size 10.
  Report: docs/validation/2026-12-08-scene6-pass-group-size-ab.json.
- A same-config 2-versus-4-worker ABBA measured 2 workers
  837.252/796.018 FPS and 4 workers 778.992/826.587 FPS. The pair direction
  reverses with machine drift; both four-worker captures match nine own-backend
  images. There is no robust reason to raise the default from two workers.
  Report: docs/validation/2026-12-08-scene6-worker-count-ab.json.

## 2026-12-08 native command reuse mismatch diagnosis

- Temporary `Snapshot.matches` instrumentation on Scene6 Forward with
  reusePassCommands/reusePassDispatch enabled classified 710 resource-generation,
  1198 packet-length, 8218 command-word, zero header, zero upload-payload
  mismatches and 6341 exact matches over a short diagnostic run. Of the command
  mismatches, the first changed word was usually a `DESCRIPTOR` command's
  VkDescriptorSet handle (index 57: 4566 occurrences; index 453: 1310), with
  some `IMAGE_BARRIER` VkImage handle changes (index 3: 880). These counts
  explain why Scene6 has many dispatch matches but zero complete native
  VkCommandBuffer reuses. They do not prove later packet words are stable.
- The diagnostic deliberately adds overhead, so its FPS is not an acceptance
  number. Instrumentation was removed from production source. Report:
  docs/validation/2026-12-08-native-command-reuse-mismatch.json and raw logs
  under build/rgi-snapshot-mismatch-v37/. Any native-buffer reuse design must
  first stabilize descriptor/image ownership across in-flight slots without
  changing draw values; the prior slot-affinity trial below regressed Scene6,
  so that exact approach should not be retried unchanged.

## 2026-12-08 v35-v36 material key notification trials withdrawn

- v35 subscribed each saved parameter to its `ListMap` key; v36 tried one
  key-aware listener per cached material. Both compiled, passed 530 selected
  JUnit tests and matched v21 in nine own-backend moving Scene6 RGBA captures.
  v35 also passed the native path matrix with the prior known Deferred/Tiled
  one-channel cross-API differences unchanged.
- Identical 8000/10000 warmed Scene6 A/B: v21 Vulkan 891.529/895.884 FPS,
  v35 881.440/884.594 FPS; next A/B v21 895.596/894.717 FPS, v36 A
  884.812 FPS. v36 B was 818.495 FPS during a machine-state excursion and
  cannot be used alone for a precise delta. The first paired results already
  show about 10-11 FPS regression, so both candidates were withdrawn. JFR
  sampled `ChangeTracker.invoke` much more often in v35, consistent with the
  extra per-key listener dispatch; this is sample evidence, not millisecond
  attribution. Production v21 was recompiled and 529 selected tests passed
  after restoring the source. Report:
  docs/validation/2026-12-08-material-key-notification-v35-v36.json; raw logs
  under build/rgi-input-invalidation-v35-ab/ and -v36-ab/.
- Do not reintroduce a per-key listener fanout as a presumed fast path. The
  remaining gap requires a different organization of temporary material inputs
  and/or Pass/Draw preparation. Keep the existing v21 source and image baseline
  while investigating it.

## 2026-12-08 Native Pass dispatch reuse A/B, not defaulted

- Production source remains v21; no shader, protected lighting algorithm or SDK
  code was changed. Scene6 with GPU timing disabled, 8000/10000 warmup/sample,
  Forward 640x360 and 0.125 camera motion: Vulkan baseline offscreen throughput
  820.681/822.533 FPS; `reusePassCommands=true` plus
  `reusePassDispatch=true` 866.106/843.513 FPS. About 43,100 Pass dispatches
  were reused per run, but **zero native VkCommandBuffers** were reused.
  Nine own-backend moving captures matched byte-for-byte in both reuse runs.
- On the 3200-Draw moving workload, the same option reused only 11 dispatches
  and zero native buffers per run. Baseline A was 286.720 FPS versus reuse A/B
  279.775/281.082 FPS. Baseline B fell to 253.785 FPS, so system drift makes
  the later comparison inconclusive. The option remains opt-in: the Scene6
  benefit does not justify a default change across workloads. Evidence:
  docs/validation/2026-12-08-pass-dispatch-ab.json and raw logs under
  build/rgi-scene6-pass-dispatch-ab/ and build/rgi-draw3200-pass-dispatch-ab/.
- A separate default-settings Scene6 pair measured Vulkan 823.871/825.413
  FPS versus OpenGL 1051.738/970.200 FPS with GPU timing disabled. This is a
  real acceptance gap, not an FPS result from startup frames (8000 warmed up).
  Isolated `submitOnWorker` A/B had large machine drift and cannot establish a
  throughput gain. The existing v21 JFR CPU sample profile has 83 leaves in
  `VulkanMaterialInputs.validateInputs`, 41 in its parameter comparison and
  135 in `VulkanLegacyAdapter.replayMaterialSequence` from 3794 sampled Vulkan
  main-thread leaves. It also shows 205 leaves in temporary GI-binding removal
  and 133 in GPU Scene's material-watch deep comparison; those are shared
  scene work, not automatically Vulkan-only overhead. These are sample counts,
  not millisecond attribution. Next work should target per-Draw retained
  material and transient lighting input preparation, while preserving all
  current image and resource lifecycle tests. The deferred FrameGraph Draw-list
  architecture remains explicitly deferred unless the user changes that
  direction.

## 2026-12-08 Scene6 P0 offscreen GPU timing split

- Rechecked AGENTS.md, this handoff and RENDERING_QUALITY_ROADMAP.md. The
  current Vulkan source remains v21 after v30-v34 withdrawals; no SDK build,
  shader or protected lighting-module algorithm change was made.
- Same Scene6 Forward 640x360 moving camera (amplitude 0.125), direct RGI,
  gpuScene on, bindless off, 2 Vulkan recording workers, 8000 warmup plus
  10000 samples, gpuTiming=true and no swap: paired OpenGL throughput
  1024.126/999.004 FPS, Vulkan 877.005/886.683 FPS. Pair-mean CPU submission
  medians were OpenGL 0.918950 ms versus Vulkan 1.019150 ms; pair-mean GPU
  render medians were 0.414224 versus 0.419264 ms. This supports focusing on
  CPU submission/preparation for this offscreen workload. It does not prove a
  GPU-wide equivalence: OpenGL GPU p95 times were anomalously ~3.6 ms, and
  whole-frame GPU queries can alter scheduling. The earlier gpuTiming=false
  throughput comparison remains the primary uninstrumented FPS reference.
- This Vulkan benchmark currently rejects Display mode, so presentation
  latency and visible-window FPS remain unmeasured. Do not equate the
  platform_gap metric with an isolated swap/presentation cost. Evidence:
  docs/validation/2026-12-08-scene6-p0-gpu-current.json and raw logs under
  build/rgi-scene6-p0-gpu-current/. Next optimization should target the
  retained lighting material replay/parameter preparation and/or native
  Pass/barrier CPU path, then repeat cross-backend visual and performance
  gates. Vulkan >= OpenGL and full Stage 4 acceptance remain unproved.

## 2026-12-08 v30 shader-used-input filtering experiment withdrawn

- Trial filtered VulkanMaterialInputs snapshots to shader-used uniform and
  sampler names. The first candidate omitted sampler names and failed the
  retained-geometry native image-update case, so its ~945 FPS result is invalid.
  Including sampler names restored correctness: 530 selected JUnit tests and
  the native matrix passed documented expectations, including image mutation
  and nine own-backend moving Scene6 captures.
- The corrected eight-process Scene6 comparison gave current Vulkan 874.252
  FPS (854.624/894.804), unchanged old Vulkan 925.012 FPS
  (900.167/951.268), and current OpenGL 1021.026 FPS. GPU timing was disabled;
  these figures are offscreen throughput and CPU submission, not GPU or
  presentation comparisons. The candidate regressed and was withdrawn;
  production source is restored to v21 and 529 selected tests passed.
- Corrected report: docs/validation/2026-12-08-draw-input-invalidation-v30b.json.
  Build-only JFR reports are in build/rgi-input-invalidation-v30-jfr/. The
  profile still shows GI bind/restore, GPU Scene material comparison, retained
  input validation, and material replay on the main thread. The sampled
  stacks are relative hotspots, not isolated millisecond costs. Do not claim
  shader filtering reached OpenGL parity. No SDK build, shader edit, protected
  GI/PBR/lightmap/EnvironmentLight algorithm edit, commit, or push occurred.

- v31 tried using only the mapping revision for the dirty-parameter short path.
  A four-run Scene6 comparison gave v31 930.999 versus v21 889.891 FPS,
  but the selected JUnit suite failed: an owned Color edited in place then
  published with MatParam.markValueUpdated() was missed. ListMap intentionally
  does not advance its mapping revision for value updates. v31 is unsafe and
  was withdrawn despite the FPS result.
- v32 also required the input event revision to remain unchanged before the
  short path. All 529 selected JUnit tests and nine own-backend moving Scene6
  captures passed. Paired v21/v32 throughput was 897.281/894.620 FPS, so the
  safe variant brought no measured gain and was withdrawn. The source remains
  v21. Raw four-run data: build/rgi-input-invalidation-v31-v21-ab/ and
  build/rgi-input-invalidation-v32-v21-ab/.
- v33 tried removing the redundant material-level input listener while
  observing the ListMap publication. The selected JUnit suite failed the
  explicit MatParam.markValueUpdated() color invalidation case even after
  enabling Material's owned-parameter publication. It was withdrawn before
  any FPS claim. Keep the material listener until its event contract and the
  ListMap value-publication path are reconciled and tested together.
- v34 corrected that trial to require the ListMap input event revision, and
  checked Material's map identity only after its revision changed. All 529
  selected JUnit tests, nine own-backend moving Scene6 captures, and the native
  matrix passed documented expectations. Two symmetric four-run comparisons
  gave v34/v21 897.252/887.276 FPS and 889.656/885.412 FPS. The small gain
  shrank after reversing order and did not approach OpenGL; v34 was withdrawn
  rather than add listener/lifecycle complexity for an unproven benefit.
  Raw data: build/rgi-input-invalidation-v34-v21-ab/ and
  build/rgi-input-invalidation-v34-v21-ba/. No accepted source optimization
  followed v21. The restored v21 source was recompiled and 529 selected JUnit
  tests passed after all withdrawals.

## 2026-12-08 v23-v29 material-input validation experiments withdrawn

- Production source remains v21 after withdrawing v23-v29 trials. No SDK
  build, commit or push was performed. No shader, PBRLighting, lightmap,
  probeGI or EnvironmentLight algorithm changed.
- Controlled build-only Scene6 diagnostic on v21: skipping only retained
  material-input validation raised throughput from repeated ~854/883 FPS to
  ~962/977 FPS. This is intentionally unsafe and was never shipped. The
  measured gain is an upper bound for eliminating that validation, not an
  accepted Vulkan result or proof that cached inputs remain correct.
- v23 per-key notification with linear lookup and v24 per-key notification
  with HashMap lookup passed 529 selected tests and nine own-backend moving
  captures, but regressed Scene6 throughput. Both were reverted. v23 report:
  docs/validation/2026-12-08-draw-input-invalidation-v23.json. v24 raw runs:
  build/rgi-input-invalidation-v24-vk/ (candidate ~867/889 FPS versus old
  ~946/951 FPS).
- v25 per-entry revisions, v26 bounded aggregate mutation history, v27
  reading MatParam's own revision, and v28 one-shot resource invalidation were
  each compiled, passed 529-530 selected
  tests, and matched nine own-backend moving captures. Each regressed relative
  to the unchanged Vulkan baseline. Paired Scene6 mean throughput: v25
  854.639 versus old 881.636 FPS; v26 891.198 versus old 916.217 FPS; v27
  891.759 versus old 918.609 FPS; v28 885.543 versus old 917.368 FPS.
  Full reports:
  docs/validation/2026-12-08-draw-input-invalidation-v25.json,
  docs/validation/2026-12-08-draw-input-invalidation-v26.json and
  docs/validation/2026-12-08-draw-input-invalidation-v27.json and
  docs/validation/2026-12-08-draw-input-invalidation-v28.json.
- Important comparison correction: the unchanged old Vulkan binary reaches
  about 917-919 FPS in stable rounds, while the production v21 path has been
  about 890-897 FPS. Thus v26-v28 did not establish a new ~25 FPS regression
  against v21; they failed to remove its preexisting deficit. v25 was lower.
  Do not retry setter-time tracking or per-Draw version work without profiling
  the full input preparation/restoration path.
  Next work should batch or avoid transient material mutations before Draw
  preparation while preserving scoped GI behavior and explicit invalidation.
  The P0 Windows acceptance still needs separate CPU submission, GPU and
  presentation measurements, cross-API image parity, Scene6 and broad example
  coverage. Vulkan >= OpenGL is not achieved.
- A separate build-only four-run diagnostic tried bypassing resource validation
  alone or content reconciliation alone. Frame throughput drifted from 904 to
  872 to 840 to 887 FPS in execution order; it cannot apportion their costs.
  Nine moving captures remained equal, but bypass is unsafe and never shipped.
  Raw data: build/rgi-material-input-groups-v21/.
- Build-only event counting on production v21 over 300 warmup plus 1000 sampled
  frames found 111594 VulkanMaterialInputs.matches calls: 1526 clean fast returns,
  110068 dirty validations, 108736 full scans and 1332 short validations.
  Mapping publications numbered 110723 and full scans nominally visited
  2637742 parameters. This diagnostic adds counters and is not an FPS result.
  Evidence: build/rgi-material-input-count-v21/count.out.log. The frequent
  GI binding/restoration is why event-only validation still does full work.
- v29 immutable scalar identity fast path was compiled and passed 529 selected
  tests plus nine own-backend moving captures, but performed worse: 866.454
  versus old Vulkan 911.951 FPS (individual candidate867.803/865.109 versus
  old911.408/912.494). It was reverted. Report:
  docs/validation/2026-12-08-draw-input-invalidation-v29.json. The v21
  production source was recompiled and 529 tests passed after v23-v28 reverts;
  no production Vulkan optimization from these trials has been accepted.

## 2026-12-08 v22 sampled-texture dependency experiment withdrawn

- Trial changed VulkanSampledState from generic RGIResourceDependencies to
  VulkanInputDependencies. Isolated compile and529tests passed;9 Scene6 moving
  captures per backend matched. Throughput was worse: oldVK927.597FPS,
  candidateVK887.623FPS; old baseline individual929.071/926.127 was stable.
  Report: docs/validation/2026-12-08-draw-input-invalidation-v22.json.
  Source change was reverted. Production retains v21 duplicate-notification
  coalescing; this is not a performance acceptance.
- v21 JFR stack analysis: Objects.deepEquals in GPU Scene MaterialWatch changed
  accounts for133 sampled main-thread leaves; VulkanMaterialInputs.validateInputs
  83 leaves and Parameter.matches41; ListMap.remove205; replayMaterialSequence135.
  Sample counts are not milliseconds or causal attribution. Both old and current
  material watches perform value comparisons after scoped restore; avoid
  attributing the entire regression to one stack without controlled timing.
- Remaining target: compare validated full replay against the unsafe bypass using
  the same binaries/settings and isolate source eligibility, resource checks,
  automatic/parameter updates, and GPU Scene material watch costs. P0 CPU/GPU/
  presentation split remains incomplete. No SDK build, commit or push.
## 2026-12-08 v21 duplicate material publication coalescing

- VulkanMaterialInputs now defers Draw publication from the material-wide edit
  callback to the matching ListMap callback. This avoids duplicate fanout for
  ordinary owned parameter setters. Material-wide dirty/revision remains, and
  whole-map replacement is checked in matches(); GPU resource changes retain
  their own notification. No GI/PBR shader or protected algorithm changed.
- Isolated engine compilation,529selected JUnit tests, native matrix and
  Scene6 moving-camera 9-image own-backend comparisons passed documented
  expectations. Existing Lighting/Environment and one-pixel Deferred/Tiled
  cross-API differences remain unchanged against prior backend captures.
- Eight-process performance report:
  docs/validation/2026-12-08-draw-input-invalidation-v21.json.
  CurrentVK897.888/895.385 FPS; oldVK923.752/847.023 FPS. Old baseline drift
  prevents a stable net benefit claim. CurrentVK mean896.635 versus currentGL
  1013.679 FPS; far from the~1001FPS unsafe-bypass experiment and user gate.
  CPU submission wall oldVK1.119723/currentVK1.103693ms includes waits.
  No GPU timing or presentation claim. Full optimization remains open.
- v20 per-key subscription was withdrawn; v21 contains only the coalesced
  material callback change on top of v19. No SDK build, commit or push.
## 2026-12-08 v20 per-key subscription experiment withdrawn

- Trial: make VulkanMaterialInputs subscribe every saved parameter mapping,
  then reconcile only changed parameters even when mapping revision advances.
  Isolated engine compilation and529selected tests passed; nine own-backend moving
  captures per run matched old versions. This trial was reverted from production
  because it did not demonstrate a useful performance gain.
- Trial report: docs/validation/2026-12-08-draw-input-invalidation-v20.json.
  Vulkan candidate889.691/883.581FPS; baseline906.525/787.601FPS. Baseline
  drift makes the aggregate unusable for acceptance; candidate itself remains
  near v19's~890FPS and far below the unsafe-check-bypass~1001FPS reference.
- Production remains v19. Next investigate the full formal-cache replay path,
  including notification fanout and resource/Pass guards, with per-stage timing.
  Do not attribute all remaining costs to scoped GI reconciliation. No SDK build.
## 2026-12-08 v19 Scene6 rerun

- Unchanged v19 binaries, offscreen Forward640x360, camera amplitude0.125,
  warmup8000/sample10000, RGIBypass=true, gpuTiming=false, two Vulkan workers.
  Report: docs/validation/2026-12-08-draw-input-invalidation-v19-rerun.json.
- Mean elapsed-frame throughput: oldGL998.170/currentGL1005.724;
  oldVK921.947/currentVK889.581 FPS. OldVK individual918.344/925.579,
  currentVK891.491/887.679; current Vulkan deficit ~32.366 FPS exceeds
  the10FPS regression gate and trails current GL by ~116.143FPS.
- Nine current-vs-old moving-camera captures byte-identical per backend.
  Existing cross-API differences remain. No full Draw rebuild per frame.
- CPU submission-path wall time includes waits: oldVK1.073053/currentVK1.112497ms.
  GPU timing disabled; no GPU-time attribution. P0 presentation baseline separate.
- Earlier unsafe check-bypass still updated dynamic values and submitted work.
  Its ~1001FPS indicates possible validation overhead, not safe general removal.
  JFR v18 still samples material reconciliation after scoped GI set/restore.
## 2026-12-08 v19 material-watch slot reuse (tested; full performance target still open)

- Source v19 adds one measured-hotspot optimization to v18: GPU Scene material
  watches retain source slot order and use indexed values when the mapping still
  matches. Reordered or legacy escaped mappings fall back to named lookup. Deep
  value/texture identity checks after a published material change remain intact;
  stable revisions still skip reconciliation. No GI binding algorithm changes.
- Engine compilation and529selected tests passed (including6material-watch cases).
  Added regression cases for restored/reordered mappings and escaped-map replacement
  followed by explicit publication. The GPU Scene source before this change is
  build/rgi-input-invalidation-v18/slot-before/.
- Eight-process throughput completed: oldGL994.585/current992.990 FPS;
  oldVK888.124/current880.333 FPS. OldVK individual862.029/915.847, current
  872.673/888.129. Vulkan is7.790 FPS below the paired old Vulkan mean, but the
  reference drift is substantial and current Vulkan still trails GL by112.656FPS.
  Do not claim stable performance acceptance or Vulkan>=GL. Submission wall time
  oldVK1.114120/current1.124172ms includes internal waits; no GPU timing claim.
  Report: docs/validation/2026-12-08-draw-input-invalidation-v19.json. All nine
  own-backend moving-camera captures match per current run; cross-API differences
  remain as documented below. Config640x360 Forward,8000warmup/10000samples,
  camera amplitude0.125,RGIBypass=true,two workers,four native scheduling flags on.
- Remaining measured work: notified material reconciliation still scans after
  real scoped set/restore events; other replay/resource/dynamic checks also remain.
  No claim of zero validation or complete FrameGraph preparation redesign. Full-frame
  mass-edit latency and3200Draw revalidation remain pending for an accepted candidate.
  No SDK build, commit or push. Full Stage4/5 acceptance remains incomplete.

## 2026-12-08 v18 tracked declaration/layout reuse (correctness tested; performance unresolved)

- Current source v18 builds on v17. TechniqueDef read-only declaration/world-binding
  views and Shader read-only bound-uniform views preserve tracked metadata versions.
  Legacy mutable getters remain compatible but disable the fast layout guard for
  that object. Internal read-only callers migrated (including loader/exporter).
- VulkanRetainedMaterial skips stage/world-binding list scans when declaration
  versions are tracked. VulkanAutomaticUniforms reuses selection by Shader identity
  and bound-list revision. Actual matrix/lighting values still update. No authored
  GLSL or protected lighting algorithm edits. Engine compilation passed.
- v18: 523 selected JUnit tests passed. Native mutation/resource/pass/queued tests
  passed documented expectations. Existing Lighting/Environment GL/VK differences
  (2/3 frames) and Deferred/Tiled one-pixel differences remain unchanged against
  each backend baseline. Nine Scene6 moving captures per current run are exact
  against the corresponding old backend. These are NOT full cross-API parity.
- Eight-process v18 throughput is NOT acceptance: oldVK928.693/832.478 FPS versus
  current844.525/867.083; oldGL882.175/947.660 versus current996.207/708.292.
  Large within-build drift prevents attributing the aggregate to this change.
  Report: docs/validation/2026-12-08-draw-input-invalidation-v18.json.
  cpu_submit is submission-path wall time including waits; gpuTiming=false, not
  evidence of unchanged GPU execution. P0 presentation baseline remains separate.
- Old/current native counters agree: sequenceHits1129529, sequenceCaptures189;
  submissionBuilds351. Scoped GI set/restore does NOT imply a complete sequence
  rebuild each frame. The unsafe skip experiment retained actual draw/dynamic
  updates and proved only the tested inputs, not arbitrary future mutations.
- Post-change CPU sampling completed (build/rgi-input-invalidation-v18-jfr):
  source layout scans fell out of the listed hot leaves; notified material input
  reconciliation remains (80 leaf samples). GpuScene MaterialWatch repeated name
  lookup is another active hotspot (162 HashMap.getNode leaf samples). These are
  sample counts, not exact times or proof of the entire throughput difference.
- v17 completed521 selected tests/native matrix;9 own-backend moving captures exact.
  Throughput still failed: oldVK892.288/current848.911FPS (old860.507->926.507 drift).
  GLold1010.560/current977.235. Report2026-12-08-draw-input-invalidation-v17.json.
- Layout pre-change files are under build/rgi-input-invalidation-v17/layout-before.
  Scene-wide queue trial remains set aside. Higher-level FrameGraph scheduling and
  shared View UBO remain deferred. No SDK build, commit or push.

## 2026-12-08 v17 unchanged-material fast path (validation running)

- User set aside the context Draw queue trial and requested optimizing the prior
  notified implementation. v15 source was restored only for the experimental
  changes; RGIThread and unrelated work remain. Queue prototype saved under
  build/rgi-draw-queue-prototype-v16/source; result report is
  docs/validation/2026-12-08-draw-input-queue-v16.json. Queue trial did not win:
  oldVK898.935/current-off854.811/queue-on842.624FPS, with baseline drift.
  523 selected tests/native expectations passed,9 own-backend moving captures exact.
  The experimental property/classes were removed from production source.
- v17 replaces unchanged VulkanMaterialInputs validation with a notified fast
  result. ListMap aggregate publications cover put/remove/clear/value publication
  and mutable-view escape; Material.read also invalidates replaced input maps.
  Native-image dependencies remain atomic, with a lighter internal group.
  Unchanged snapshots skip material-map reads, version/length checks and parameter
  reconciliation. Dirty snapshots validate once, including rejected variants so
  later restore events remain observable. Untracked views preserve fallback.
- This does NOT yet remove every retained Draw shader/layout/Pass guard. Do not
  claim full no-check Draw replay. No shader/lighting algorithm changes.
- Isolated engine compilation passed. Active session66245 runs selected JUnit,
  native regression then eight-process GL/oldVK/currentVK A/B. No performance
  claim for v17 until completed. Pre-fastpath sources preserved under
  build/rgi-input-invalidation-v15/fastpath-before. No SDK build, commit or push.

## 2026-12-08 Context Draw update queue experiment (in progress)

- User now explicitly requested trying a context-wide dirty Draw queue. v16 adds
  opt-in `jme.vulkan.queuedInputUpdates=true` (default false). Each retained Draw
  has one intrusive entry merging material/native-resource invalidations without
  an expanding queue array. Stable material validation results are reused. Pass
  variants stay separate. Structural/view/shader/layout guards, dynamic matrices
  and GPU lifetime/hazards remain; not full FrameGraph upfront Draw lists.
- v16 isolated compilation and 523 selected JUnit tests passed. Active session13262
  runs native regression then oldVK/queue-off/queue-on interleaved throughput.
  No performance claim yet. Before-source: build/rgi-input-invalidation-v15/source.
- v15 full native matrix/queued/extras passed documented expectations. Existing
  Lighting/Environment GL/VK differences (2/3 frames) and Deferred/Tiled one-pixel
  differences remain unchanged against each backend baseline. Nine Scene6 moving
  captures per current run exact. 519 selected JUnit tests passed.
- v15 A/B: oldVK920.345FPS/1.086549ms; current865.372FPS/1.155572ms. Submission
  wall1.075432/1.143543ms includes waits, not GPU timing. GL drifted substantially.
  Report: docs/validation/2026-12-08-draw-input-invalidation-v15.json.
- v15 JFR after8000warmup/10000frames confirms material validation, dependency
  checks and common parameter lookups still active. Prior private tracker migration
  allocation hotspot is no longer leading; do not reuse old profile percentages.
- v15 CPU-only3200-material burst: zero warmed bytes,p50=3.1559ms,p99=4.2719ms;
  32-shared-material burst p50=.0401ms,p99=.0494ms. Work counts differ. This is not
  full-frame mass-edit/rebuild/upload hitch acceptance, which remains pending.
- No SDK build, shader algorithm change, commit or push. Full Stage4/5 acceptance
  remains incomplete. Higher-level FrameGraph scheduling and shared View UBO deferred.

## 2026-12-08 Stable material binding publication, still below performance target

- Latest user requested unchanged-code retest. v12 retest, three adjacent VK pairs:
  old891.466/902.513/914.456FPS vs current844.951/862.454/841.026FPS. Aggregate
  old902.714/current849.376, CPU-submit wall1.096032/1.165574ms. System drift was
  real but does not explain the repeated remaining gap. Nine own-backend moving
  captures per run match. Report2026-12-08-draw-input-invalidation-v12-retest.json.
- v13 added Material-owned publication through stable named binding trackers.
  MatParam owner links are transient, cloned/loaded parameters attach correctly,
  detached references cannot invalidate replacements, foreign parameters retain
  their own trackers. ListMap.notifyValueChanged publishes value edits without
  changing mapping identity revisions. Existing public local trackers still work.
  Material.getParamValueChangeTracker has source usage/lifecycle documentation.
- v13 compiled,517selected tests/defaults/48frame geometry passed. Eight-run A/B:
  oldGL1004.788/currentGL1007.471; oldVK910.431/currentVK850.871FPS. Own-backend
  nine captures exact. No performance acceptance. Rebuild/native replay counts
  essentially unchanged; no evidence of extra complete Draw recapture.
- tools/rgi/VulkanInputBurstBenchmark.java measures queue-only notification and
  reconciliation, not full draw rebuild/GPU work. Warmed300bursts at3200Draws and
  16params:3200distinct materials p50=5.5108ms,p99=6.4801ms,max=6.6231ms;
  32shared materials p50=.0743ms,p99=.1615ms,max=.1883ms. Both allocate0bytes.
  Work counts differ; these are not an equal-work speedup comparison. Full-frame
  mass-edit/upload hitch validation remains pending.
- Current source v14 also avoids scanning vertex membership after a material-only
  notification. One Draw dirty consumption remains; a resource generation only
  identifies which dependencies require validation. Native update/disposal keeps
  atomic publication. v14 compiled,518selected tests/defaults/geometry passed.
  Active session79342 runs four sequential old/current VK A/B processes. No other
  GPU work should overlap. Core/GL code unchanged from v13 during v14.
- Do not claim optimized performance or full Stage4 completion. Existing GL/VK
  lighting/environment/fog quantization differences remain. No shader/lighting
  algorithms, SDK build, commit or push in this work. Context source snapshots are
  under build/rgi-input-invalidation-v10..v13/source for surgical comparison only.

## 2026-12-08 Active material-input optimization (not accepted yet)

- User confirmed: improve the current notified-input implementation first. Their
  scene-wide dirty-object queue is an alternative, NOT implemented. Current queues
  contain changed material parameters; a Draw consumes all pending input edits once.
- v9 regression: oldVK926.546/currentVK760.553 FPS. v10 preallocated changed slots
  and removed repeated atomic publications: oldVK914.253/currentVK810.830 FPS;
  oldGL985.536/currentGL997.577. v10 CPU submission1.082173->1.221064ms.
  Both candidates fail performance acceptance. Reports are in docs/validation.
- v10 passed510 selected JUnit tests; v11 passed513.
  v10 actual defaults/serial geometry/extras passed; own-backend nine moving-camera
  captures per A/B run matched. Known cross-API differences remain, not accepted.
- Measured JFR (after8000warmup,10000samples) confirms notification writes,
  binding-name lookups and MatParam subscription migration/allocations. Static
  world objects still receive scoped parameter install/restore from SceneServices.
  No GI/PBR/Lightmap algorithm was changed. Do not equate sample share with ms.
- Current source v12 (v11 shared inputs plus owner-thread dirty bool and inline single listener): VulkanMaterialInputs shares immutable captured parameter
  values and reconciliation among Draws using equivalent material input state.
  It queues each changed slot once, publishes one dirty transition, memoizes
  reconciliation until another event, and reference-counts listeners. Context-owned
  weak lookup does not retain retired snapshots/materials. Geometry/Pass state stays
  per Draw; native-resource lifetime validation remains separate.
- v11 compiled,513selected JUnit/defaults/serial geometry passed. Eight-run A/B:
  oldVK921.534/currentVK850.199FPS, own-backend images exact. GL controls drifted.
- v12 compiled,515selected JUnit/defaults/serial geometry passed. Includes2048parameter
  repeated bursts and listener changes during callbacks. Removed owner-thread atomic
  writes; native update/disposal keeps atomic publication. Single-listener storage
  avoids add/remove array allocation. Shader/protected lighting logic unchanged.
- v12 eight-run A/B drifted substantially: oldVK904->802/currentVK864->705;
  oldGL1007->737/currentGL1010->717. Reports preserve raw runs; NOT acceptance.
  Idle GPU2%, but sandbox CPU process visibility is limited. Do not conclude no
  external CPU work. Active session10758 runs v12baseline/current JFR diagnostics.
  Do not overlap GPU workloads. Many-object full-frame mutation tail latency and
  allocation measurements remain pending; unit bursts alone are not hitch acceptance.
- v10 sources before shared refactor are saved in build/rgi-input-invalidation-v10/source.
  v9/v10 JFR profiles and hotspot reports are under matching build directories.
- Stage4 whole-example/visual/performance acceptance remains incomplete. Higher-level
  FrameGraph Draw-list scheduling and shared View UBO remain deferred on the backlog.
  Engine86c712f65+working tree; SDK6017346185 read-only. No SDK build, commit or push.

## 2026-12-07 Draw-level input invalidation (correctness tested; performance unfinished)

- Follow-up: equivalent replacement MatParams now transfer subscriptions to the
  current source (including removal of old subscriptions); Material.contentEquals
  uses indexed reads so it no longer marks parameter mappings as escaped. Candidate
  v7 compiled; 507 selected tests, actual default Pass grouping and serial geometry
  mutation/capture-count tests passed. v6 passed the full native matrix beforehand.
  v7 performance remains pending; do not report the failed v5 scores as acceptance.

- User requires geometry and all material edits preceding a Draw consumption to
  coalesce into one invalidation. Setters only mark it; preparation captures the
  latest mesh/material once. A later edit after a draw is a new consumption even
  within the same frame. Do not coalesce by frame number.
- Complete default and lighting Draw snapshots now group parameter, sampler,
  image and vertex-buffer notifications in VulkanInputDependencies. Stable vertex
  inputs avoid per-buffer scans. Geometry/mesh/LOD membership and backend resource
  validity still participate; this is not a GPU fence or a FrameGraph rewrite.
- MatParam/Texture use lazy ChangeTracker notifications. Silent edits of returned
  colors/matrices/arrays are unsupported by retained rendering: use setters or
  MatParam.markValueUpdated(). Same scalar/texture/sampler assignments suppress
  redundant notifications. Clone subscriptions remain independent.
- Migrated three retained-color examples, MorphControl and TestTemporalAA (seven
  publication sites). Changed GPUScene material-hash read traversal to avoid
  escaping ListMap views. No shader or protected lighting algorithm edits.
- parallelPasses defaults true, recordingThreads defaults 2. Other native reuse/
  dispatch/submit flags remain false. Actual defaults and explicit false fallback
  passed 32 frames of 24 dependent Passes. The native route is generic, not
  Shadow-only; high-level FrameGraph Draw lists and shared View UBO remain deferred.
- Build candidate: build/rgi-input-invalidation-v5, isolated javac compilation;
  505 selected JUnit tests passed. TestRGIRetainedGeometry asserts one capture
  after a vertex plus three material edits and zero next unchanged frame; all
  48 GL/VK frames match with 0 and 2 workers. Queued Passes, resource retirement
  (seven dependency types), copies, compute and indirect checks passed. Native
  mixed Pass tests cover 0/1/2/4 workers. Not an SDK or full Gradle build.
- Known cross-API failures remain unchanged: Lighting/Environment have 2/3
  mismatching frames; their 144 captures each match the prior backend. Deferred/
  Tiled differ by one pixel/one quantization step in frames 2/3, also unchanged.
- Scene6 moving camera (amplitude .125), 640x360 offscreen, warmup8000/samples10000,
  RGIBypass=true, gpuTiming=false, two workers, all four native optimization flags
  explicitly true. Symmetric eight-process comparison: oldGL1017.369/currentGL
  994.899, oldVK908.346/currentVK895.960 FPS. Own-backend nine image captures per
  current run are exact. Rebuild counters did not increase. Not performance
  acceptance; investigate remaining check-path costs before claiming parity.
  Report: docs/validation/2026-12-07-draw-input-invalidation-v5.json.
- Failed first candidate retained in validation/2026-12-07-input-invalidation-first-candidate.json:
  oldVK913.567/currentVK854.477 FPS; GL controls drifted substantially. Source
  snapshots: build/rgi-input-invalidation/source-before. Keep this evidence.
- Engine86c712f65+working tree; SDK6017346185 read-only. No commit/push or SDK build.
  The broader Stage4 full-example, visual and performance acceptance is incomplete.

## 2026-12-07 Isolated retained-cache check bypass experiment

- User explicitly requested measuring removal of retained-cache checks, including
  material parameter validation. Implemented only in generated build copies via
  tools/rgi/diagnose-retained-check-cost.py. No production renderer/shader source
  was changed; source SHA256 checks verify this before/after each run.
- Copies bypass retained material/layout/parameter checks, sampled-state/texture
  identity comparisons, vertex snapshots and sequence prevalidation. Selection
  keys, live GI/shadow bindings, camera matrices, packing/uploads, GPU readiness,
  resource lifetime/barriers and draws remain active. Bypass activates after4000
  backend post-frames, with8000warmup/10000measured frames. This is intentionally
  unsafe for general asset edits; it is not an implemented invalidation system.
- Scene6 Forward640x360, camera amplitude0.125,RGIBypass=true,2workers, all four
  native Pass optimization flags enabled,gpuTiming=false. GL/normalVK/bypassVK
  ran in symmetric six-process order twice. Nine camera captures per process
  occur after timing. Both rounds' bypass captures match normalVK byte-for-byte;
  normalVK/GL repeats are also stable. VK workload remained175616vertices,
  203769triangles,87reportedobjects and162indirect shadow casters.
- First round has severe control drift: GL689.073to1022.058FPS; normalVK669.385to
  833.222. Preserve docs/validation/2026-12-07-retained-check-bypass.json; do not
  interpret that aggregate cross-API ranking as acceptance.
- Second round:GL983.679FPS/1.016592ms,normalVK926.842/1.078933,
  bypassVK1001.301/0.998700. Bypass saves0.080232ms/frame and adds74.459FPS(~8%).
  Individual normalVK917.162/936.728,bypass1015.408/987.581; GL1019.646/950.163.
  GL spread69.483FPS exceeds the17.622FPS aggregate bypass lead, so stable
  Vulkan>=GL is not established. Results:validation/2026-12-07-retained-check-bypass-r2.json.
- Existing GL/VK pixel differences persist (final capture16298pixels,max230channel
  levels); this experiment adds zero own-backend differences, not cross-API parity.
  FPS derives from total frame time, not reciprocal median; no window/GPU-duration
  acceptance. Stage4 remains incomplete. Formal change notification/version-based
  invalidation needs separate correctness and performance validation.

## 2026-12-07 Shared View UBO deferred optimization

- User requested a future optimization entry for view-owned shared camera UBOs
  and separately updated object/material data. Added to 代办.md; not implemented.
- Preserve existing combined WorldViewProjection compatibility. Shared view data
  alone cannot remove that per-object input; any later interface/translation must
  preserve math/pixels and independent shadow/multiview/in-flight ownership.
- Current authorized experiment remains isolated removal of retained-cache
  validity/material-parameter checks, keeping camera updates, draws and GPU safety.

## 2026-12-07 FrameGraph scheduling deferred by user

- User explicitly deferred per-Pass Draw-list collection and parallel dynamic-data
  preparation from FrameGraph. Consolidated the duplicate checklist in 代办.md.
  Continue native backend Pass recording/cache validation; do not implement this
  higher-level restructuring now or describe it as an implemented feature.
- GameThread still runs FrameGraph Java callbacks and material preparation in
  sequence. Native Pass batches can record on Vulkan workers with opt-in flags;
  this does not establish independent cached high-level lists for every Pass.

## 2026-12-07 Parameter slot affinity rejected; viewport fix retained

- Candidate gives changed prepared parameters first preference for their upcoming
  submission slot; prior GPU completion is still required, with other completed
  versions/transient storage as fallback. No shader or lighting changes.
- Added queued six-updates-per-source, eight-frame capture test. It exposed a
  preexisting Vulkan target-switch viewport mismatch (frozen baseline reproduced):
  readback kept the last partial viewport rather than selecting the new target
  extent. Fixed imported target switching/rebuilding; same-target binds and
  framebuffer copies preserve the caller viewport. Initial24frames exact against
  GL and CPU oracle on0/1/2/4workers. Further regression/performance pending.
- First affinity build passed498selectedJUnit plus native matrix without new
  differences; final target-switch fix and ownership cleanup also passed498selectedJUnit,
  the native matrix/retirement/compute/copy checks with unchanged known differences,
  plus24queued frames and same-target/copy viewport preservation on0/1/2/4workers.
  Moving Scene6 ABBA completed in build/rgi-parameter-slot-affinity-ab; both variants
  include the viewport fix, differ only by parameter-version preference.
- Moving amplitude0.125,640x360,8000warmup/10000sample,gpuTiming=false:
  GL973.237FPS/1.027499ms,baselineVK858.842/1.164358,candidateVK840.243/1.190131.
  Removed the affinity experiment only, including its helper/test/Javadoc;
  preserved the target-switch/copy viewport fix and24-frame queued regression.
  Archive: docs/validation/2026-12-07-parameter-slot-affinity-ab.json.
- Fresh restored build build/rgi-viewport-restored compiled;497selectedJUnit
  passed.24queued frames and same-target/copy viewport preservation matched GL
  and CPU oracle on0/1/2/4workers. Native resource/compute/copy/indirect/retirement
  checks passed. Lighting144/environment144 captures equal prior own-backend
  outputs;2/3cross-API mismatches and Deferred/Tiled1pixel1step remain unresolved.
- These FPS results explicitly enable parallelPasses,reusePassCommands,
  reusePassDispatch,submitOnWorker with2workers andRGIBypass=true. All four flags
  remain default false; default recordingThreads=2 is separate. Do not describe
  these figures as default settings or as full-example/window acceptance.
- Baseline inventory contains432static-main source candidates, not432passed
  Vulkan examples. Full window swapchain/platform integration and complete
  feature/image/performance coverage remain stage4 work.
- Follow-up moving/static ThreadMXBean diagnostic recorded10000frames per case.
  Windows CPU counters are quantized at15.625ms; aggregate only. Most owner wall
  time is actual owner CPU in this run. Instrumentation affects performance;
  do not replace the uninstrumented ABBA FPS or infer GPU wait from wall-minus-CPU.
  Archive: docs/validation/2026-12-07-moving-thread-cpu.json.
- Moving-scene JFR selected only10000measured frame events, excluding loading and
  warmup. Vulkan owner had956Java execution samples;165included retained-sequence
  replay,44ended there,30ended in Parameter.matches,10in VertexSnapshot.matches.
  These overlapping sample counts are not exclusive timings or a decomposition
  of the0.137ms ABBA gap. Workers/native-driver CPU are not fully represented by
  Java sampling. No runtime optimization was inferred as accepted from this run.
  Archives: docs/validation/2026-12-07-moving-jfr-{opengl,vulkan}.json; raw JFR and
  measured-window events under build/rgi-moving-jfr. Own-backend images unchanged.

## 2026-12-07 Pass continuation and binding experiment

- Binding-reuse experiment was rejected: paired GL997.958, baselineVK957.811,
  candidateVK949.527FPS. Archive2026-12-07-binding-reuse-ab.json. Restored only
  VulkanLegacyAdapter/VulkanLightingState/VulkanDrv from that experiment's
  source-before snapshots; rejected sources remain under build/rgi-binding-reuse.
  The proposed Arrays.equals light comparison was accidentally omitted from its
  isolated compile input, so it was NOT measured or validated; it is removed too.
  Added regression cases remain valid against the existing implementation.
- Previous MatParam revision experiment was also removed (candidate952.215 vs
  baseline970.291FPS). Expanded tests508passed;26 MaterialMatParamTest failures
  reproduce on the frozen baseline (extra existing GI uniforms), not a new pass.
- New in-progress pass-continuation candidate: complete-pass native recording now
  publishes a growing logical pass in bounded groups, resumes compatible LOAD
  render passes with preserved native bindings/viewport/scissor. This addresses
  a formerly short pass growing beyond the packet limit without serializing all
  native recording on one worker. No FrameGraph Java callbacks were parallelized.
- Pass continuation compiled and passed497selectedJUnit tests. Native growth
  regression expands one previously short pass to70000draws;32frames match GL and
  a CPU oracle. Transparent/depth growth on0/1/2/4workers matches both final and
  first-growing-frame captures. Full native matrix/retirement/compute/copy tests
  preserve known preexisting cross-API differences; do not call those parity passed.
- First continuation A/B:GL979.004,priorVK952.877,candidateVK930.370FPS. GL itself
  varied1019.907 to941.256. Added per-draw helper calls were subsequently removed;
  continuation now fires from the recorder's existing split check. New build
  build/rgi-pass-continuation-fast is validating; do not reuse old FPS for it.
- Found measurement interference: the previous nominally uninstrumented FPS runs
  still inserted whole-frame GPU timestamp queries. Their Vulkan path flushes
  native pass groups into owner segments. tools/rgi/RgiSceneBenchmark.java now has
  gpuTiming=false (default remains true). Both backends must use the same setting;
  keep timed GPU diagnostics separately and compare pixels. An eight-run paired
  timed/untimed experiment is ongoing in build/rgi-query-overhead-ab.
- Eight-run query overhead comparison completed: GLtimed1011.963/VKtimed938.201,
  GLuntimed997.188/VKuntimed968.677FPS. Same-backend pixels unchanged. Archive
  docs/validation/2026-12-07-query-overhead-ab.json. Timers explain part only;
  Vulkan still below GL. Callback-only continuation passed growth and497tests.
- Current candidate build/rgi-pass-snapshot-pool reuses worker Snapshot arrays
  and native PassHeader allocation when the command/upload/header shape fits.
  Worker changes it only after the prior slot completes, before publishing a new
  future; resource-generation/content checks and4MiB/worker/slot budget remain.
  Initial70000draw growth pass exact, with49snapshotRewrites/199allocations.
  Complete native matrix/extras preserve prior pixels;497selectedJUnit passed.
  FPS ABBA completed: GL980.395/baselineVK980.963/candidateVK956.141FPS.
  Snapshot pooling rejected and restored its recorder/Javadoc only. Archive
  docs/validation/2026-12-07-pass-snapshot-pool-ab.json. Static baseline parity
  in this round does not establish moving-scene/default-path/full parity acceptance.
- Source base remains engine86c712f65+workspace / SDK6017346185(read-only).
  No authored GLSL/protected lighting changes or SDK build. Stage4 NOT accepted.

## 2026-12-07 Uniform layout revision validation (ongoing)

- User objective remains Vulkan>=OpenGL with unchanged pixels; stage4 is NOT
  accepted. Engine86c712f65 plus workspace; SDK6017346185 read-only. No authored
  GLSL or protected lighting algorithm edits, SDK build, commit or push.
- Current diagnostic build/rgi-current-pass-cpu measures warmed owner exclusive
  wall time, not FPS acceptance. Native commands moved off-owner; retained
  replay/dependency checks remain significant. Detailed instrumentation confirms
  thousands of uniform lookups and parameter checks; timer overhead is substantial,
  so these instrumented totals must not be interpreted as uninstrumented deltas.
- Added ListMap mapping revision (negative after mutable collection view exposure
  or Java deserialization), preserving previous serialVersionUID4696182688754237293.
  Built-in Uniform.setBinding advances a global binding invalidation stamp;
  numeric updates do not. VulkanRetainedMaterial can reuse validated uniform
  identity/binding layout while both stamps remain current. Custom Uniforms and
  escaped map views keep field/name checks. VulkanUniformSlot uses canonical map
  lookup after views escape. No Material numeric/resource checks were removed.
- Isolated javac candidate build/rgi-uniform-layout compiled. Independent JUnit
  launcher passed494tests (all Vulkan plus selected RGI/Uniform/ListMap/core
  regressions), log unit-verified.out.log. Earlier manual launcher lacked native
  shaderc/Mockito dependencies and then hit attach timeout; corrected launcher
  supplies native path and preloaded ByteBuddy agent. Do not count failed launches
  as engine test regressions, or claim Gradle passed: Gradle daemon startup remains
  failing on this host. Existing full Gradle pass predates these new core edits.
- Native matrix, compute/copies/indirect and seven retirement kinds on0/1/2/4
  workers passed. Lighting144 and environment144 captures match previous own
  backend output; known cross-API differences remain(2lighting,3environment frames,
  Deferred/Tiled1pixel1step). New alternating-target regression is retained.
- First uniform-layout candidate was ineffective: initialization called
  Shader.resetLocations()->uniforms.values(), marking every map as exposed.
  Diagnostic counted0fast/338498slow checks. Paired FPS:GL1002.193,currentGL1032.043,
  priorVK942.084,candidateVK930.804. Archive2026-12-07-uniform-layout-ab.json.
- Corrected internal reset traversal to ListMap.forEach without exposing a mutable
  view. Numeric reset behavior is unchanged; external collection views still
  disable version reuse. New frozen candidate build/rgi-uniform-layout-active
  compiled and passed494independent JUnit tests; full native matrix preserves
  known pixel differences. Diagnostic now338286fast/212slow,0escaped.
  Counts are not an FPS result. Additional environment/compute/resource checks
  passed with144environment captures unchanged. Eight-run uninstrumented A/B:
  frozenGL990.270,currentGL980.379,priorVK950.532,candidateVK966.685FPS;
  archive2026-12-07-uniform-layout-active-ab.json. Vulkan remains below GL.
- Performance uses8000warmup/10000sample640x360Forward offscreen,bypass=true,
  2workers; include frozen/currentGL controls because core bookkeeping changed.
  Stage4, full parity/performance, window/HDR and PSO prewarm remain unaccepted.


## 2026-12-11 SDK migration archive repository corrected

- The editor migration archive belongs to the SDK repository. The previous engine commit08894abeb placed it here by mistake; user corrected the destination. Complete original text was copied byte-for-byte, SHA256 verified, and published in SDK commit1173df65ab4a7e57da625949a2e74ef5b107751f. Canonical file: ../jmesdk/docs/NETBEANS_EDITOR_MIGRATION_DISCUSSION.md. The misplaced engine copy is removed in this correction; existing published history is preserved.
- Documentation only: no migration implementation, code changes, SDK build/export/start or new feature authorization. Future editor-platform discussions should read the SDK archive and SDK handoff, including the existing unimplemented Lemur/dual-GUI/Agent backlog. Runtime compatibility revisions remain unchanged.

## 2026-12-04 Foliage repairs and reference archive publication

- Compatible committed pair: engine implementation b718db1a9acacd3fd489bc6d8f508e18c6b538a2 / SDK f8436fdebf328bc5d501997f5378fc3a59a4a057. This engine handoff-only commit follows the implementation revision. Targets are lm165678/jmonkeyengine dev_feature_rgi and lm165678/jmesdk master; remote verification is still required before reporting publication success.
- Current completed foliage status is recorded in jme3-foliage-materials/DEV_HANDOFF.md: scale-safe/Z-up wind, two-mesh spatial wind and deferred GI integration are implemented and verified. Investigation entries below are historical and must not override that module-local completion record.
- Validation: module4 unit tests, existing11 native foliage cases,24 deferred GI parity cases and the new spatial-wind GPU regression pass. Actual Linden two-mesh motion/freeze checks pass. Deferred GI actual-scene old/new/new/old GPU medians8.099/3.130/3.132/8.114ms at1600x900 offscreen; this is not a Windows presentation/FPS guarantee. Details and usage, including configureTreeWind, are in the module handoff.
- Includes docs/SDFGI_DDGI_SCREEN_SPACE_GI_ESTIMATE.md and roadmap reminder; these are archived estimates/reference candidates, not implementation authorization. No SDFGI code was added.
- User requested publication of all current engine/SDK changes. SDK functional source baseline remains6017346185e8fb0365ec388dcb82fad4dd419095; its current generated nbm.revision2907 and matching handoff will accompany publication. No new SDK build/export/install/start, generated engine JARs, test logs or user game assets are included. Exact implementation revisions will be recorded after commits; remote verification is pending.

## 2026-12-04 SDFGI reference discussion archived verbatim

- At the user's request, preserved the selected response verbatim in docs/SDFGI_DDGI_SCREEN_SPACE_GI_ESTIMATE.md, with a separately labeled reference/reminder appendix. Added a reminder under rendering roadmap stage four to introduce those references before future SDFGI/DDGI/screen-space GI work.
- Godot PDF version and the intended WebGPU project remain unconfirmed; Solstice is only a candidate. The effort ranges are estimates, not implementation claims or authorization. Documentation only; no rendering code, build, commit or push in this archival task. Existing foliage repair status is recorded separately in jme3-foliage-materials/DEV_HANDOFF.md; older investigation entries below predate that repair.

## 2026-12-04 Probe GI / foliage integration gap identified

- Actual SDK cached MaterialDefs: bark PBR declares DeferredGiPayload; Leaf Foliage does not. DeferredProbeGi.select returns null for a batch containing a definition without this payload; private foliage fragment directly calls giSampleIrradiance unless DEFERRED_GI_LIGHT is defined. This prevents the existing deferred GI path from handling that mixed batch and leaves GI evaluation in geometry fragments. Dense alpha-tested leaf overlap can amplify this cost. This is a confirmed integration gap, not yet a per-stage GPU profile proving its share of all extra milliseconds.
- Both TestFoliage1 and2 actually contain GiProbeVolume, not just scene1. Audit now prints every subtype. Both base counts5x5x5, wide=false/surface=false/smooth=false/stabilized=true, getData null but getStreamingData nonnull. Scene1 coverage16^3 at(-5.8363,-2.0885,-5.9382), scene2 same coverage at(-7.5913,0,-7.6261). Therefore absence of a node, raw probe count or material definitions alone does not explain their speed difference. Active streaming descriptors, valid/resident coverage and receiver cost still need comparison. Do not claim both evaluate equal probe work just because both nodes exist.
- Source pointers: DeferredProbeGi.java37-39 rejects missing payload; foliagePBRLighting.frag169-173 does direct GI read; ProbeSampling.glsllib uses8 corners for the basic lattice,27 for wide mode and up to216 candidates for surface layout, with visibility/irradiance/sky reads per contributor. Current base settings do not enable wide/surface mode. Diagnostic log build/foliage-user-audit/probe-path-audit.log. No runtime implementation change.

## 2026-12-04 CORRECTION: TestFoliage1 GI Probe dominates cost

- Earlier audit printed only Geometry/control/light records and omitted plain-node subtypes. It therefore missed the actual GiProbeVolume named GI Light Probe Volume. The earlier claim that no Probe Volume existed was incorrect; do not reuse that conclusion or attribute the gap to intrinsic Foliage material expense.
- TestFoliage2 uses the same tree transforms, triangle counts, Foliage material parameters and texture sizes, yet measures591 FPS/GPU0.878ms. Cross-swapping saved cameras leaves scene1 at105 FPS/GPU8.029ms and scene2 at571 FPS/GPU0.880ms. Swapping root WorldSettings also leaves scene1 slow/scene2 fast. These exclude camera/root settings as primary causes.
- User suggested explicitly removing Probe Volume. Diagnostic now logs every Spatial subtype and removes only GiProbeVolume/legacy LightProbe objects in memory: it finds and removes GI Light Probe Volume from scene1. Result555 FPS/GPU0.850ms with original Foliage material, lights, sky and bark Lightmap retained. Additional bark Lightmap removal535 FPS/GPU0.850ms gives no GPU benefit. This strongly identifies live Probe GI path as the dominant extra cost for this scene. Exact sampling/resolve stage, probe data and foliage interaction remain to profile; no rendering optimization implemented.
- Full original scene rerun after this ablation is logged in build/foliage-user-audit/cost-full-after-probe.log. Other logs: cost-scene2.log, cost-scene{1,2}-camera{2,1}.log, cost-scene{1,2}-settings{2,1}.log, cost-no-probes.log and cost-no-probes-plus-lightmap.log. Same1600x900 SDR/noVSync offscreen scope as earlier; not full Windows presentation acceptance. Source assets unchanged.

## 2026-12-04 TestFoliage1 performance diagnosis (no runtime fix)

- User reports about100 FPS for Scenes/TestFoliage1.j3o versus1400+ for Models/linden_tree/scene.j3o at1600x900, SDR, VSync off. Read-only assets/Main audit plus isolated benchmark copies under build/foliage-user-audit; no source asset/Main/material writes or SDK build/export/start.
- Used actual SDK cached runtime JARs (patched Minie first), fixed saved Start camera, OffscreenSurface,400 warmup/600 measured frames and asynchronous whole-render GPU queries. This is a scene-render diagnostic, not Windows presentation acceptance. CPU-submit wall timing includes driver waits; do not sum it with GPU time or claim exclusive Java CPU cost. Respect roadmap P0 when testing a visible runtime window.
- Full first run91 FPS/GPU9.33ms. Removing shadows, saved post filters, physics or bark ProbeLightmapControl individually leaves93-95 FPS. Hiding tree1038 FPS/GPU0.264ms; raw model1032 FPS/GPU0.376ms but black/no lights. Raw model has no sky/lights and shadowsOff, while saved scene has EnvironmentLight, DirectionalLight, sky, post options and shadows. Latest scene has one root WorldSettings, AntiAliasing0; do not reuse older nested-settings/TAA findings as current disk state.
- Second component sweep: hiding leaves380 FPS/GPU1.73ms; hiding bark106 FPS/GPU8.25ms; environment light disabled128 FPS/GPU6.35ms; transmission0 gives103 FPS/GPU8.52ms. Leaf shader path dominates. Initial ordinary-PBR replacement242 FPS/GPU3.03ms.
- Controlled repeat full -> ordinary leaf PBR with explicit FaceCull Off -> foliage Back cull -> full:104/248/156/104 FPS, GPU8.103/3.023/5.124/8.115ms. Matching PBR parameters/textures and additional render state retained; ordinary PBR deliberately loses foliage-specific transmission/normal/deferred behavior, so this is an isolation diagnostic, not a visually equivalent fix. Double-sided drawing alone does not explain the gap. Exact expensive stage/instruction inside private foliage path remains unproven; no optimization implemented. Do not claim100 FPS is intrinsic to this triangle count or blame TAA/physics/shadows as primary cause.
- Logs, PNGs, CSVs and helper: build/foliage-user-audit/{SceneCostBenchmark.java,cost-*.log,cost-*-gpu-render.csv}. Current hardware RTX5060Ti/driver576.88; other historical5080 results are not comparable. Some prior sweeps had long-tail variance; final interleaved full repeats were stable. Existing small-scale/Z-up wind source changes remain separate and unexported.

## 2026-12-04 Foliage wind under small import scales and Z-up height axes

- Fixed private FoliageWind.glsllib treating a valid small world basis as singular: normalize each column before testing angular determinant, invert this basis and compensate per-axis lengths. Handles small uniform, nonuniform and mirrored bases without a scale-cubed absolute cutoff. Zero-length/near-collinear bases still produce zero displacement. Current/previous geometry, shadow/normal/glow and velocity entry points share the helper; no PBRLighting/GI/Lightmap or general renderer code changed.
- Added material-owned WindHeightAxis (default local +Y). Nonzero vectors normalize in GLSL; zero falls back to +Y. UV-root mode remains UV.y. RootHeight/Height remain mesh-local units, Strength remains world units. Existing Y-up materials retain their convention; imported Z-up models need explicit axis/range configuration rather than automatic edits to saved assets. Factory Javadoc, docs/FOLIAGE_MATERIALS.md and runnable TestFoliageMaterials document this. The example's leaf card now reproduces large Z-up coordinates with a small import transform.
- Actual read-only TestGame Scenes/TestFoliage1.j3o audit: Leaf uses FoliagePBRLighting, world scale0.00012285702, determinant1.854385e-12; local+Z maps to world+Y, local+Y maps to world+Z. Local Z is about20206..127221.68. Configure FoliageRootFromUV=false, WindHeightAxis=(0,0,1), WindRootHeight=0, WindHeight=127221.68 before the existing add(material)/setWind calls. Saved WindStrength0 is overridden correctly to0.1 by the user's Java code. No source asset, external material or Main.java was modified.
- Validation on Windows/NVIDIA RTX5060Ti, driver576.88/OpenGL4.3, JDK25: foliage module3 tests and examples Java11 compilation passed. tools/verify-foliage.ps1 now passes11 native cases:4-path techniques,20 exact existing lighting comparisons, auxiliary coverage, ordinary/GPU/legacy motion, small Y/Z/mirrored-nonuniform/GPU motion and small auxiliary coverage. Base/separate velocities are nonzero while moving and zero when frozen. Old HEAD wind shader injected into small-Y regression fails as expected with velocity energy0, exit2, proving this regression detects the original defect.
- Isolated actual Linden mesh rendering, retaining original world transform and using wind strength0.1 plus the Z-axis parameters above, changed27612 pixels Forward /26117 pixels TiledDeferredGPU between fixed times0 and1.5 at320x320. Holding time1.5 gave identical frames. This verifies that mesh's shader deformation, not full SDK interaction, tree-wide branch simulation, broad shadows or FPS. Diagnostics/logs: build/foliage-user-audit/{gradle-wind-fix,native-wind-fix,old-small-wind,linden-forward,linden-tiled}.log and build/foliage-verification/. Existing allocator warnings occurred; checks passed. No performance acceptance claim.
- Source baseline engine86c712f656a2362e55901656c5512f08a433ddea / SDK6017346185e8fb0365ec388dcb82fad4dd419095 plus these engine-only changes. User must refresh the exported foliage engine JAR/dependencies before using WindHeightAxis. No engine export or SDK product build/install/start, no commit/push. Prior world/Cinematics/shadow/CPU-tiled acceptance limitations remain.

## 2026-12-04 Fork publication checkpoint

- Compatible complete source pair: engine `6f933c376` / SDK `1d98ae420`.
  This includes terrain detail authoring, independent foliage and the pending
  world-editor/cinematics fixes documented below. Documentation commits follow.
- Publication targets: lm165678/jmonkeyengine `dev_feature_rgi` and lm165678/jmesdk
  `master`. Push verification is pending at this checkpoint; do not infer success.
- This publication performs no SDK build/export/install/start and adds no new test
  claims. Keep the existing foliage CPU-tiled FPS acceptance limitation below.
- SDK root Textures/TerrainTemplates/v3/gravelly_sand-color.dds is an untracked
  diagnostic copy with the same SHA256 as the tracked template; excluded from Git.

## 2026-12-04 Terrain detail authoring and global policy

- Compatible implementation pair: engine `e76434972224a11152db1e9a0230fa8f34a3ba7f` / SDK `7e460b883ec35381b93d384665f24e651cd72b29`.
  Documentation-only commits may follow. No push performed.
- Added default-off WorldSettings / ViewPort terrain detail policy, selected by
  compile-time shader defines without traversing materials. Sharper stochastic
  crossfade, RNM/slope normal blending, roughness floor, independent near-only
  packed microdetail and optional independently tiled height/POM. Disabled and
  auxiliary techniques skip new detail texture bindings; no new pass/framebuffer.
- SDK Terrain editor > Surface layers > Generate detail maps creates deterministic
  Soil/Gravel/Rock/Sand normal+roughness-variation, standalone roughness and PNG16
  height in new UUID folders. Worker generation/IO, scene-thread atomic material
  edit, undo/redo/removal and stale-scene checks. Preview captions fixed to separate
  labels. Global World Settings / Terrain surface applies without per-material setup.
- Core tests4 pass. Native30 cases x ordinary/array x Forward/Deferred pass.
  SDK targeted compile and durable tools/verify-terrain-detail.ps1 pass CPU/image/
  persistence/undo/incompatible-array and isolated Swing checks. TestScene11 original
  hash unchanged; old/new-disabled final FPP PNGs match exactly in both paths,
  including attached generated detail maps. Experimental frame-loop numbers and
  scope are in engine docs/TERRAIN_DETAIL_AUTHORING.md; no GPU-only or universal FPS
  claim. Some child JVM starts failed with0xC0000005; rerun/direct checks pass.
- User owns SDK export/build/install/start; none performed here. Full SDK workflow
  and other platforms remain user acceptance. Optional POM replacement may reject
  incompatible existing compressed height arrays atomically, retaining output files.
  Synthetic texture generation is not scan reconstruction or real vertex displacement.
  Global detail off does not undo an explicitly replaced original HeightMap; use Undo.
- Preserve unrelated pending World/Cinematics/foliage/shadow work below. Lemur/dual-GUI
  and Agent backlog remain plans and are not authorized by this terrain change.

## 2026-12-04 Independent foliage materials — native checks passed, one FPS gate unresolved

- Added optional `jme3-foliage-materials`, independent FoliagePBRLighting J3MD,
  lowercase foliagePBRLighting.vert/frag and private auxiliary shaders. Leaf,
  grass and bark factories, global-clock shared wind, cutout, transmission,
  normal handling, variation/fade and six J3SN building blocks. Existing PBR,
  Probe GI and Lightmap implementations were not changed; nine protected hashes
  match the pre-work snapshot. All 22 new shader sources are ASCII-compatible.
- MaterialDef/TemporalScene add only the optional material-owned
  DeformationVelocity entry; ordinary materials retain the old binding path.
  Global Time/Tpf avoids per-frame wind material mutations/GPU Scene rebuilds.
  Optional camera-driven material fade can still invalidate batches; default off.
- Engine module tests3 and examples compilation pass. Native OpenGL checks:
  18 auxiliary preloads,4 render paths,20 zero-delta PBR/LightMap/live Probe GI/
  static Lightmap/alpha comparisons; transmission, wind and restoration pass.
  Actual base/separate velocity passes on normal geometry/GPU Scene/legacy PBR
  produce motion and zero frozen velocity.15 front/back shadow/normal/glow masks
  agree, including full/partial fade and wind. Found/fixed a private normal-pass
  alpha macro collision and private auxiliary two-sided render-state gaps.
- Read-only TestScene6 audit:104 geometries,103 Lightmap controls,205 references,
  none missing. TestScene8 has7 geometries and no Lightmap controls. Fullscreen
  actual2560x1440 old/new/new/old images match byte-for-byte on all4 paths.
  Pooled FPS deltas: Forward+0.23, Deferred+1.17, GPU tiled-0.08. CPU tiled has
  large same-version CPU/presentation variance even after the user closed other
  graphics apps and after longer warmup; its ±5 FPS acceptance remains UNPROVEN.
  Offscreen data also fluctuates and its first Forward capture differed; not a
  passing acceptance group. All raw failures and successful runs are preserved.
- SDK only adds optional export/corelibs and catalog entries; targeted javac and
  absent/present catalog checks pass (0/6 nodes). No SDK export/build/install/start,
  user asset save/rebake, commit or push. User owns SDK rebuild. Detailed usage,
  commands, measured results, logs and limits: `docs/FOLIAGE_MATERIALS.md`.
  Durable diagnostics: `tools/verify-foliage.ps1`, `tools/foliage/`.
- Compatible source bases: engine39b97778647cb146b8cfdd7381fa6ac9f3013e75 and
  SDK2b480a634895b571f8c621154af21aa26deb2ded plus this uncommitted feature.
  Preserve unrelated concurrent World/terrain/Cinematics changes. Other GPUs,
  operating systems, complex artistic shadows and full SDK workflows untested.

## 2026-12-03 Missing managed shadows investigation — reopen check pending

- User reports missing terrain/vegetation shadows in TestTerrain2 after an error
  or possible undo/redo. Read-only saved-scene inspection confirms root
  CastAndReceive, both lights enabled, directional castShadow/independent shadow
  enabled and strength1;1448 geometry entries inherit CastAndReceive and only Sky
  has explicit Off. No user asset, light/GI implementation or shader was changed.
- Actual SDK log build/testuserdir/var/log/messages.log records a SEVERE
  ShadowAndPostQueue/ManagedShadows failure caused by IllegalStateException:
  Managed shadows exceed the configured byte budget (ShadowManager.java:459).
  Default managed viewport budget is128MiB. This proves the budget error occurred;
  it does not yet prove undo caused it or explain the current live missing shadow.
- Asked user to close/reopen the scene to distinguish live viewport state from
  saved settings. User replied they will check; result pending. Do not claim a
  fix, recovery, or native shadow regression pass. No SDK build/start was performed.

## 2026-12-03 World map gestures, inline models and repeated terrain adds

- SDK fixes: map right-click now opens save/load and save/unload actions, preserving
  a rectangle selection. Middle drag or left+right chord pans; a chord cancels the
  provisional left selection and never opens a release popup. Double-click moves
  the camera to the cell center while preserving local altitude/orientation. Busy
  saves disable map actions. Initial NxN extent is documented as extensible by
  explicitly adding terrain cells; it is not a fixed world boundary.
- Compatibility migration now externalizes ordinary inline render models as well
  as terrain. Sky-bucket objects stay global. Root attachment notifications trigger
  migration; unchanged frames do not rediscover the graph. New regression verifies
  model placement, index-only disk save, actual scene detachment on unload and
  joint model/terrain reload. Existing content must be saved before unload.
- Repeated add/remove of occupied/absent cells now produces an empty plan and no
  undo edit instead of an operation error. Other validation failures are preserved,
  including per-operation area/memory limits and incompatible neighbour grids.
  The user's unspecified Add Tile Terrain exception is not fully diagnosed without
  its message; this fix covers the reproduced occupied-selection case.
- Targeted javac and four isolated suites pass: ui (including actual native Swing
  popup visibility and transformed-world camera coordinates), terrain-ownership,
  edit (75 vegetation placements and 16-region bounded save), world-regions
  (negative expansion, independent coverage, undo/redo, disk reopen and limits).
  SDK product build/install/launch remains user-owned and was not performed.
- Read-only inspection of local TestGame Scenes/TestTerrain2.j3o finds two
  VegetationInstancedNode collections, both named SheenChair, with118 and238
  placements;8 generated InstancedGeometry groups (four parts per collection).
  Names in Scene Explorer are not Java class labels. This is saved-scene group
  inspection, not a live SDK draw-call capture or a whole-scene draw-count promise.
- No protected lighting or engine runtime implementation was changed. No feature
  commit/push in this follow-up. Preserve concurrent Cinematics changes and local
  generated SDK files. Earlier full-workflow acceptance limits still apply.

## 2026-12-03 Solstice GI discussion reference

- Saved the user's selected GI explanation verbatim in `docs/SOLSTICE_GI_REFERENCE.md`
  for later SDF DDGI work. This is a discussion snapshot, not a new implementation,
  a dependency import, or a current-version verification of the external project.
- Documentation only; no runtime changes, compilation, SDK build or push.
  Existing implementation revisions and validation limits remain unchanged.

## 2026-12-03 Core Markdown publication follow-up

- User requested uploading HAIR_AND_SKIN_DEVELOPMENT_NOTES.md and all core Markdown documentation. The Hair/Skin planning note is included in this documentation commit; it records proposals, not implemented Hair/SSS features.
- Audited both repositories: AGENTS.md, DEV_HANDOFF.md, engine RENDERING_QUALITY_ROADMAP.md, the engine todo/discussion documents and SDK core Markdown files are tracked and were already synchronized with the forks. No other pending core Markdown file was found. Generated/ignored build reports remain excluded.
- This is documentation-only. Compatible engine implementation ecd65b950af0067e7d9e072b66d83be559cfc20a and SDK implementation05f98a6d1f080f587a76be09960cfdfe306aa685 remain unchanged. Prior validation/acceptance limits still apply. Remote publication is checked after pushing; local generated SDK project.properties remains untouched.

## Compatible implementation snapshot — 2026-12-03 consolidated upload

- Engine implementation: `ecd65b950af0067e7d9e072b66d83be559cfc20a` (`dev_feature_rgi`).
- SDK implementation: `05f98a6d1f080f587a76be09960cfdfe306aa685` (`master`). Use these source implementations together; documentation-only commits follow.
- User explicitly authorized the consolidated commit/push on 2026-12-03, superseding the earlier wait-for-upload instruction. This checkpoint includes world services/editor/deletion and vegetation collision/clean-model fixes, plus12 Forest meadow DDS (41,944,776 bytes, all manifest checksums verified).
- Existing validation and remaining acceptance limits below still apply. This upload is not a claim of full installed-SDK/world workflow acceptance. No SDK product build/export/install/start was performed. Excluded and preserved locally: SDK generated nbproject/project.properties revision/timestamp and unrelated engine HAIR_AND_SKIN_DEVELOPMENT_NOTES.md. Ignored build products, original downloaded images and local Mars pixels are not included.
- Remote push verification is performed separately after these commits; do not infer successful publication from this document alone.

## 2026-12-03 Vegetation WorldSettings exception and baked-lighting rejection

- Fixed an overly strict SDK validation rule exposed by Models/Chair/SheenChair.j3o: SDK saves attach WorldSettings to otherwise ordinary model roots. Only this known configuration control is now ignored by validation and removed from detached instance prototypes, with or without collisions. Original model controls remain unchanged. No changes to WorldSettings itself or scene saving.
- Added explicit rejection with node/key details for ProbeLightmapControl, GiProbeVolume, local LightProbe, actual material LightMap/static/directional/direct GI/probe texture bindings, GiEnabled/UseLightMap and serialized jme.gi./jme.lightmap. metadata. Shader declarations without bound data are not rejected. Existing Sky/light/animation/empty/collision-only guards remain.
- Important compatibility: glTF occlusion textures use the LightMap slot with LightMapAsAOMap=true (PBRMaterialAdapter/PBRLightingMaterialFactory). This explicitly marked material AO remains allowed; it is not baked scene lighting. The actual SheenChair carries this AO slot. Do not remove model AO to satisfy the scene-lightmap guard.
- SDK targeted javac and native VegetationCollisionSmoke passed after this change. Fixture includes WorldSettings retention on originals, removal from collision-on/off prototypes and saved placements; actual Cornell Box and SheenChair both pass preparation, Chair with collision both off/on. Negative tests cover bound LightMap/GiIrradiance, lightmap control, reflection probe, GI volume and GI metadata; positive tests cover an unbound PBR material and explicitly marked AO. Log: engine build/world-ui-isolated/vegetation-settings.log. Existing full collision/undo/reprojection/automatic-physics checks run inside this smoke. No engine/shader implementation changes in this follow-up.
- No SDK product build/start, no user assets saved/changed, no commit/push. Rebuild and interactive SDK verification remain user-owned; keep all other pending working changes. Matching source bases and previous broader acceptance limits remain as recorded below.

## 2026-12-03 Vegetation collision option and clean-model validation — isolated checks passed

- User requested an optional independent collider for every painted instance. VegetationType now saves collisionEnabled (default false for new and legacy assets); renaming/settings preserve it. The shared add/drop/edit form exposes the option in English/Chinese. It affects subsequent strokes, not previously authored placements.
- SDK VegetationCollisionSupport validates before the add-model dialog and again before preparation: ordinary static Node/Geometry with actual triangles only. Rejects local lights (including environment lights), Sky bucket/known sky materials, overrides, custom/special spatials, animation/morphs, unsupported controls, dynamic/jointed/undefined colliders, empty and collision-only models. Reports the offending node and reason. Authored assets/materials/controls are never modified. Actual TestGame Models/cornell_box/cornell_box.j3o passed read-only preparation with the SDK's patched Minie dependency.
- Enabled preparation retains authored static shapes (groups/friction/restitution) in collision-only VegetationCollisionNode branches, with spatial-driven mass-zero bodies. If no collider exists, generates a static mesh shape. Disabled preparation strips physics only from the detached render copy. Each new placement has independent controls and independently copied shapes, including different random scales. Collision branches have no geometry and remain siblings of render geometry, so renderer instancing guards need no changes. No PBRLighting/GI/lightmap/environment shader changes.
- SceneServicesState's existing SimpleApplication physics bridge automatically discovers/removes attached vegetation controls when Bullet is available; this bridge itself was NOT modified. LegacyApplication/manual physics hosts retain explicit addAll/removeAll ownership. WorldPhysicsLifecycle no longer skips the vegetation subtree, so authored collision branches participate in admission/unload. No new automatic physics feature was added to generic InstancedNode.
- Passed: engine core vegetation tests6, JBullet automatic scene physics3, world physics lifecycle8 (17 total, zero failures/errors), including new vegetation payload admission/unload test. Engine compile passed. SDK targeted javac passed against patched Minie9.0.3. Native isolated VegetationCollisionSmoke passed actual independent bodies/scales, ray hits, disabled/generated/authored cases, persistence, automatic scene registration/removal/restoration, brush undo/redo, erase/restore, reprojection/undo, checkbox value and invalid-model reasons. Existing VegetationStrokeSmoke passed56 placements and VegetationEditorPanelSmoke passed360/720/1280 widths. Logs: engine build/vegetation-engine-tests.log and build/world-ui-isolated/vegetation-collision.log, VegetationStrokeSmoke.log, VegetationEditorPanelSmoke.log. SDK test runner now prioritizes its existing patched Minie to avoid accidentally running engine JBullet/old native Bullet classes; no SDK product build.
- Supersedes the earlier failed WorldCreationLocationSmoke fixture: switched to real TemplateWizard and actual NetBeans projectui provider, entered a filename on EDT. Assets source group, Name/Location validation, Next, target-folder retention and boundary checks now PASS. Earlier fake WizardDescriptor omitted the actual template/provider. This verifies the target chooser, not installed-SDK UI or an end-to-end Finish/save interaction. Source group/icon/menu masking changes remain as previously documented.
- No SDK build/export/package/install/launch, no user project writes, no commit/push. User still requires a later consolidated upload. Compatible bases remain engine ef7061dda / SDK f1ab4f5b plus matching working changes; unrelated world/runtime/terrain/DDS and hair/skin work preserved. Final installed-SDK interactive acceptance and previously recorded broader world/editor work remain pending.

## 2026-12-03 World wizard location and grid icon follow-up

- Fixed CreateWorldWizardIterator passing an empty SourceGroup array: it now supplies the selected project's actual Assets folder as a dedicated source group, keeping targets within Assets and excluding private world data. Ordinary Empty Scene templates unchanged. Targeted wizard source compilation passed on JDK25.
- Replaced the terrain/grass file-type icon with a rasterization of existing MIT Feather EditorToolIcon("world") grid paths. world-template.png is16x16, world-template@2x.png is32x32, both transparent. No external icon or new license. Generated with the existing Java vector renderer, not an image generator.
- Static terrain layer masks Loaders/folder/any/Actions/com-jme3-gde-terraineditor-CreateWorldAction.shadow_hidden. The old @ActionReference had already been removed, but existing generated-layer.xml still held the old folder-menu registration from incremental builds. Asset Browser standalone popup entry remains removed. New File/Scene is the intended single creation entry.
- WorldCreationLocationSmoke was added but its standalone fake-project wizard fixture still returns false from Name/Location isValid; this is NOT a passing end-to-end creation test. Latest Java compilation retries again hit unrelated unreadable JARs and process startup denial. Do not claim installed-SDK creation has passed. Need complete the fixture with a real TemplateWizard/valid file-name UI interaction and rerun, plus inspect merged-layer menu masking after the user's SDK build.
- No SDK build/export/install/launch, no user scene changes, no commit/push. User requests consolidated upload later. Preserve all existing world/deletion/terrain/resource changes and unrelated notes.
## 2026-12-03 World asset cascading deletion resumed — targeted verification passed

- Supersedes the earlier disabled-deletion checkpoint only. WorldAssetDeletion is now connected through AssetDataObject.handleDelete; ordinary non-world assets call the original deletion path. Only the entry's sibling .world-data and .world-lock are removed. Shared external models/textures are retained. Open SDK world sessions are rejected with a close-first message; prepare refuses new opens while deletion is registered. Concurrent WorldFileStore writers are protected by the existing lock.
- Shared world aliases are checked using bounded class-table inspection and streamed UTF8 reference matching. No full payload deserialization or 64MiB scan cutoff. Data is atomically staged in a reserved .j3o.world-data directory; failed entry deletion restores data and restores a missing entry from a backup captured under the save lock. Cleanup failures retain staged leftovers and propagate an error. This is not a crash-safe filesystem transaction or a guarantee against external writers ignoring SDK locks.
- Targeted final compilation of AssetDataObject, WorldEditorSupport, WorldAssetGuard, WorldAssetDeletion and WorldAssetDeletionSmoke passed on JDK25. Actual temporary-filesystem regression passed: cascade, rollback, partial entry deletion, shared world reference refusal, active writer lock and survival of shared DDS. No actual TestGame asset was deleted, saved or modified. Logs/args: engine build/world-ui-isolated/delete-compile.args and delete.args; command output WORLD_ASSET_DELETE_PASS cascade rollback partial-failure shared-world-reference writer-lock shared-asset.
- Python/Java startup recovered, but the broad SDK isolated compile still hit access-denied reads on19 unrelated source files. Do not describe the entire world/editor follow-up as validated. Earlier template registration, final map/root/ordinary-scene integrated checks and installed Asset Browser interaction remain pending. No SDK product build/export/package/install/launch. User builds SDK; preserve all other pending terrain/runtime/resource changes and unrelated hair/skin notes.
- No commit or push. User explicitly requires waiting for a later consolidated upload. Compatible base remains engine ef7061dda / SDK f1ab4f5b plus matching working changes.
## 2026-12-03 Active world/editor follow-up: NOT COMPLETE, do not push

- User explicitly said to wait for a later consolidated upload. No commit or push performed. Bases: engine ef7061dda / SDK f1ab4f5b.
- Engine adds WorldServicesState to SimpleApplication, per-world streaming IDs and optional WorldStreamingExtension/WorldTerrainExtension. getWorldServices().getStreaming(world) and getService(world, WorldTerrainState.class) configure lazy automatic runtime services. SDK LegacyApplication retains manual region mode. Full terrain suite and examples Java11 compilation passed in engine build/world-auto-final-tests.log; AutomaticWorldServicesTest four lifecycle tests include early queries, disable/restore, multiple worlds and manual-state precedence. Check final XML counts rather than older three-test logs.
- SDK working changes: New File/Scene World template wizard replaces folder popup entry; terrain cursor double-click gate cancels camera drags, keys, wheel and focus loss; Node menu exposes Vegetation Editor; region map adds bounded CPU height thumbnails and live camera/cell/heading; world terrain insertion uses selected cell placement/grid resampling and independent payloads. Inline legacy root terrain is externalized in memory, preserving transforms, on next explicit save. Duplicate-cell preflight precedes new terrain resource creation. Ordinary parent nodes retain direct attachment.
- Earlier isolated compile/input/panel/ownership runs passed. engine build/world-ui-isolated/ownership-approved.log passed actual migration, placement, index-only terrain save and unload/reload. Later changes (root legacy shortcut guard, ordinary-scene regression extension, map image assertions, preflight/resampling and template registration) still require a complete final rerun. Do NOT claim final SDK validation or installed SDK acceptance. New template annotation-layer verification did not complete.
- Read-only actual user World1 audit succeeded: 256 indexed tiles (16x16, cell span256), plus one inline TerrainQuad257 at origin/scale1 and Sky. No user file saved or changed. Compatibility migration does not split/move/delete that extra tile or replace existing index tiles; overlaps are preserved, not silently resolved. Map previews are shaded height data, not PBR material renders. Shared palette/regional authoring acceptance remains incomplete from earlier handoffs.
- Root canDestroy/canCut/canCopy guards already existed; legacy DeleteShortcut bypass was patched and WorldRootGuardSmoke added, pending final test. Runtime world detach remains allowed and releases automatic services.
- Forest meadow: user explicitly authorized bundling twelve DDS (41,944,776 bytes) and future fork distribution, then explicitly prohibited uploading now. Narrow local-materials ignore removed, notice/manifest provenance retained, label becomes Forest meadow (Poliigon). All12 existing DDS sizes/SHA256 verified. Original large images and local-mars remain excluded. These DDS are untracked local preparation, not uploaded.
- World cascading asset deletion is NOT enabled. WorldAssetDeletion.java was drafted; its AssetDataObject handleDelete hook was removed pending tests. The engine build/world-delete-check.py preparation script (streamed shared-reference checks and temporary-directory deletion tests) DID NOT run because Python startup failed. Revisit that script, transactional rollback, shared aliases/UTF8 references, open-session refusal and writer lock tests before enabling anything. Never delete actual World1 for a test.
- Local environment repeatedly denied jar/class reads and later Python/Java process startup even with approved exec. A detached source/dependency diagnostic cache exists at engine build/world-ui-isolated. Node REPL timed out/reset while copying classes; do not assume its bindings or a complete snapshot. Final compile/test attempts were blocked; do not change OS permissions/security settings. No SDK product build/export/install/launch or engine export performed.
## Compatible source revisions — 2026-12-03

- Engine implementation: `2a3eddfe37720f7b3014ae5e9a4c0bc04e2d6704` (`dev_feature_rgi`).
- SDK implementation: `4078dbb165aa25508d5ab5815713fa12e90c504e` (`master`).
- Use these implementations together. Documentation-only commits may follow.
- Acceptance remains incomplete as detailed below; a remote push does not change
  that status. Local generated SDK revisions/assets are not part of this pair.

## 2026-12-03 Fork source snapshot — acceptance remains incomplete

- This is a source checkpoint requested by the user, not final acceptance of the
  five-stage world/editor task. CDLOD remains excluded. No SDK product build,
  export, installation or launch was performed.
- World terrain creation now records a reusable surface/grid profile. Sparse
  region add/remove and its optional editor service are implemented and pass
  targeted compilation, but their dedicated atomicity, persistence and seam
  regression is still pending. Do not treat these new region actions as accepted.
- World-wide terrain rebuild, cached edge-normal topology, vegetation type asset
  opening and real controller input/close diagnostics were added. Latest targeted
  SDK compilation, rebuild and world-edit/session tests pass; the session test
  includes 75 mixed vegetation placements and a 16-region bounded-save case
  (maximum 3 captured payloads / 50,331,648 estimated reserved bytes).
- Recorded engine checks: assertion-enabled core/world tests (45, followed by a
  separate 46-test run including budget stress), terrain 14 tests, JBullet 20
  tests; native 64-tile world lifecycle/seams; 100k clustered/vegetation rendering;
  100k existing lightmap/environment bindings; 8192 baked probe-volume instances.
  The latter verifies probe residency. These are scoped checks, not full-suite or
  production-world performance acceptance. Latest complete feature-suite rerun,
  full SDK interaction, regional authoring regression and real content resource/
  frame-time measurements remain open. Shared palette authoring and automatic
  distant-proxy cooking are not delivered; auto material strokes bake weights.
- Full-core baseline issues remain documented below: 33 failures reproduced in
  independently compiled HEAD baseline. Do not alter protected lighting to mask
  them. Current SHA-256 audit: all 115 protected lighting files unchanged.
- This snapshot also includes previously present terrain macro-map/Mars-support
  sources and fog sampling edits. No new validation claim is made for those edits.
  Proprietary Mars/material pixels and generated assets stay local. SDK generated
  nbproject/project.properties changes stay local. Matching implementation revisions are recorded above. Remote publication is
  checked separately by querying the fork refs.

## 2026-12-03 World service readiness, bounded saves and distant tier — acceptance active

- Continue the same five-stage task; CDLOD remains excluded. Do not claim full SDK
  workspace or production-world performance acceptance from isolated diagnostics.
- Added WorldContentLifecycle: worker preparation, detached staging, bounded scene
  activation and service readiness before resolution/logical updates/rendering.
  WorldPhysicsLifecycle integrates SEQUENTIAL JBullet, authored controls plus cooked
  terrain heightfields; enqueue completion gates admission. Parallel Bullet is
  explicitly rejected. Cancellation, unload/reload and whole-application shutdown
  are tested. Fixed PhysicsSpace double-poll task loss and destruction cancellation.
- WorldDistantState streams optional static proxies with independent budgets,
  retains proxies while near services wait, then removes them without duplicate
  drawing. Proxies cannot own controls/lights; existing world lighting is inherited.
  Content saves invalidate stale proxies. Authoring/cooking proxies remains manual.
  Runnable TestDistantWorld and distantWorldCheck are available; no CDLOD or VT.
- SDK saves now use a bounded producer/consumer queue and commitStreaming. Captured
  geometry/image payloads are released after serialization; key publication retains
  only weak originals. Actual16region test retained at most3 payload snapshots,
  and capture cancellation left the entry unchanged. A single large tile capture
  still has a soft, nonpreemptible frame cost (observed small fixture ~18ms); no
  hard2ms promise or production-sized upload-memory benchmark.
- Actual world vegetation integration passes75mixed placements: local collections,
  cross-region insertion, persistence, unload, undo-save and redo after saved deletion.
  Fixed TerrainPatch ray-query bypass by picking through TerrainQuad. Reprojection
  preserves nonuniform scales. Intentional SDK copies renew vegetation namespaces.
- Fixed stale terrain selection after unload; Node invalidation releases logical
  update cache immediately. Fixed world activation ancestor ordering found by full
  Gradle assertions; all isolated/runtime diagnostic argument files now enable -ea.
  New SceneGraphUpdates refreshes actual ancestors before immediate SDK queries.
- Validation:45assertion-enabled core/world/GPU-instance/cluster/vegetation/cache/
  distant tests pass; isolated SDK compile, brush/diagnostic/instance/vegetation/UI/
  selection/save tests pass. Native64tile world + unique bridge, seams, nonblank
  framebuffer, teleport/unload/reload and native near/far proxy checks pass with -ea.
 18isolated Jupiter/JBullet tests passed before the final assertion strengthening;
  full Gradle core/terrain/JBullet rerun and strict100k GPU cases are being checked.
- Full core suite initially1655tests/45failures/1skip. Twelve world assertion failures
  were fixed. The other33failures reproduce against independently compiled HEAD
  baseline781core sources:29Jupiter failures plus4JUnit4 failures (material default
  GI uniforms/sort, Environment/Sky defaults, GI define count, headless ViewPort).
  Do not modify protected GI code to hide this existing baseline. Raw evidence:
  engine build/world-{complete-regression,baseline-core-comparison,
  baseline-junit4-comparison,core-assertions-check,strict-sdk-native-check}.log.
-115protected rendering hashes remain unchanged. SDK product build/export/install/
  launch remains user-owned and was not performed. No world implementation commit
  or verified push yet; compatible bases remain engine fd1d4a8feeefa79e06f79980fbbdc8b6ccb3aae0
  and SDK3ba118a9691c4858b07bb24cfb21829f41b17d4c plus matching working trees.
- Pending: full workspace input/close lifecycle and annotation-layer registration;
  world-wide terrain rebuild and shared palette authoring (single-tile world resize
  is guarded); bounded cached normal repair; dedicated vegetation type asset opening;
  performance/resource measurements. Preserve unrelated fog/Mars/SDK configuration.
  exec shells intermittently crash0xC0000005; persistent Node fs/child_process works
  for workspace diagnostics. Global Gradle cache needs approved exec escalation;
  do not bypass sandbox writes or change OS/security settings.

## 2026-12-03 Clustered instances and independent vegetation — acceptance still active

- Continue the user's five-stage task until acceptance. CDLOD remains excluded.
  World/terrain workspace acceptance, collision/far scheduling and measured resource
  budgets remain unfinished; do not present isolated passes as full delivery.
- New ClusteredInstancedNode uses a derived CPU bounding hierarchy on legacy views.
  GPU Scene-adopted groups bypass preparation. Custom attributes/predicates fall back;
  cloning/read rebuild derived state; invalidation releases removed source references
  even if GPU-only operation never rebuilds. InstancedNode.instance(subtree) groups
  new additions without scanning the full collection. No protected lighting changes.
- New VegetationType and VegetationInstancedNode provide immutable type snapshots,
  stable placements and independent local collections. SDK scene-tree merge/ordinary/
  clustered actions and independent vegetation workspace sources are implemented.
  Dedicated .j3v assets, mixed paint, surface filters, spacing, erase, reprojection,
  conversion and exact undo have isolated passes; workspace input/close still needs
  further lifecycle validation. World-specific vegetation integration remains pending.
- Completed: real Gradle Java11 core/tests/examples compilation and terrain14tests;
  JUnit core/world/instance/cluster/vegetation32tests; native100k PBR clustered and
  vegetation parity (counts/toggles/clone/J3O/two cameras/shadows, zero pixel delta).
  Cluster check asserts CPU hierarchy does not rebuild during GPU ownership. Native
 64tile world/bridge check passes after strict worker entry loading, with nonblank
  frame checks, equal seam frames, partial unload and reload. Raw build/*-direct.log,
  build/world-{java-validation,vegetation-test,native}.log. ReflectionAllocator buffer
  destruction warnings are baseline and not a proven memory/performance pass.
- SDK isolated compilation and numeric brush/diagnostic/merge/vegetation tests pass.
  Adaptive vegetation EDT360/720/1280/short-dock/multi-check/model-transfer tests pass.
  Actual installed SDK/product build/export/install/launch remains user-owned and
  was not performed. No world commits or verified pushes. Compatible bases remain
  engine fd1d4a8feeefa79e06f79980fbbdc8b6ccb3aae0 and SDK
  3ba118a9691c4858b07bb24cfb21829f41b17d4c plus matching working trees.
- Next: finish world/terrain lifecycle, per-object save budgets, tile rebuild/palette
  management and normal-repair budgets; exercise world vegetation save/undo/unload;
  implement collision readiness and distant tiers; measure resource/frame budgets.
  Preserve115protected rendering files, unrelated fog/Mars/SDK configuration changes.
  PowerShell frequently crashes before execution; cmd+ignored build/world_continue_checks.py
  runs equivalent commands and records startup AV retries. Do not alter OS settings.

## 2026-12-03 Earlier world/editor checkpoint — superseded by the entry above

- Continue all five user-authorized stages; CDLOD excluded. Stage1/2 sources and
  tests exist, but full workspace/terrain acceptance remains active. Clustered tools,
  independent vegetation, collision/far and memory/upload budgets are not delivered.
  See docs/WORLD_EDITOR_IMPLEMENTATION.md latest checkpoint; it supersedes old counts.
- Runtime content is now a filtered WorldNode child for normal light inheritance.
  Strict world entry/payload reads reject partial graphs; ordinary importer defaults
  remain tolerant. WorldTerrainState coordinates tiled LOD and normal boundaries;
  new tiles wait for readiness before displaying. Native64tile/bridge lifecycle test
  passes with light inheritance and equal coincident normals after an actual failed
  native seam case was fixed. Java11/examples compile and terrain14tests pass with
  unchanged Groovy test compilation excluded because of Windows worker startupAV.
- SDK world creation/region/save/close/undo routes and cross-tile brush/diagnostic
  sources are implemented. Numeric brush, diagnostics, adaptive region UI, async
  snapshots and immutable history have isolated passes. Latest private weight-path,
  watcher and strict-entry changes need rerun. No installed SDK test/build/launch.
- Protected115hash audit unchanged. Do not modify existing Lightmap, Light Probe
  Volume, PBRLighting or EnvironmentLight implementations/shaders in any stage.
  Preserve unrelated fog/Mars/config changes. SDK builds remain user-owned.
- Bases engine fd1d4a8feeefa79e06f79980fbbdc8b6ccb3aae0 / SDK
  3ba118a9691c4858b07bb24cfb21829f41b17d4c plus matching uncommitted work.
  No world commit or verified push; no65km frame-time claim or five-stage acceptance.

## 2026-12-03 World/editor implementation in progress and protected rendering scope

- Active user scope: complete and accept, in order, world J3O; terrain editing (regions/masks/falloff/stamps/height/slope filters/auto-manual materials/diagnostics); merge and ordinary/clustered instancing (persistence/picking/undo); independent multi-type vegetation editor (surface filters/local groups/reprojection/interaction conversion); joint terrain/object streaming, collision and distant levels. NOT complete. CDLOD is explicitly deferred. No WorldPartition naming. Use WorldNode/WorldStreamingState and InstancedNode/ClusteredInstancedNode/VegetationInstancedNode; SDK strings must follow installed SDK language.
- Strict user boundary covers ALL FIVE stages and GPU instance integration: do not modify existing Lightmap, Light Probe Volume, PBRLighting, EnvironmentLight code or shaders. Use existing APIs; split or fall back for incompatible bindings. Seek a separate user decision only if modifying protected systems proves necessary. At this checkpoint, SHA-256 comparison of 115 existing environment/light/PBR source/resource files reports zero modifications; no protected source changed. Preserve unrelated fog and Mars terrain work below.
- New engine prototype in com.jme3.scene.world: lazy WorldNode index, unique WorldObject bounds, guarded WorldContent payload, conservative WorldSpatialIndex, bounded async WorldStreamingState, copy-on-write WorldFileStore. Runtime content lives outside the entry. Default active3x3/prefetch5x5/retain7x7; exact manual rectangle selection; editor pins preserve prepared objects. Two workers/max8 in-flight, count/time soft activation budgets, late cancelled results cannot activate. Copy-on-write writes payloads first, entry last with ATOMIC_MOVE; stale saves fail; older generations retained. Publishing a save preserves newer live additions/deletions/bounds. No floating origin, GPU preload/byte budget, collision readiness, distant representation or complete SDK world workspace yet.
- Actual engine world test run: eight JUnit tests pass in build/world-core-test.log, including real J3O/filesystem persistence, wrong-owner rejection/retry, cross-cell dedup/unload/reload, bounded count activation, pins, blocked reads ignoring interruption followed by teleport, failed serialization preserving committed bytes and publication preserving newer edits. These do not establish full world/editor acceptance or 65km production performance.
- InstancedNode GPU adapter now atomically registers standard generated groups from their source instances and suppresses the legacy packet only as a whole. Custom attributes/predicates, incompatible groups and unsupported devices retain legacy rendering. CPU instance preparation skips adopted groups only in processor-free owned viewports; shadow processors keep original data preparation. Source grouping, source ownership and material lighting are unchanged. InstancedNode clone now relies on cloneFields' existing graph remapping; J3O read reconstructs runtime group associations/maps/control owner. No protected rendering implementation edited.
- Validation: expanded GPU Scene JUnit suite22tests/0failures and Java11 engine examples compilation pass. Native basic TestGpuSceneInstancedNode passes8192instances/two types, exact visible counts, same-frame toggles, edits/add/remove, custom-data/predicate fallback, simulated missing OpenGL43, unload, clone, J3O reload and zero changed pixels across all image comparisons. Initial clone assertion failure retained in build/instance-native-initial-clone-failure.log; successful basic run in build/instance-native-basic-pass.log. Extended dual-viewport/shadow-processor regression is RUNNING/PENDING in build/instance-native.log; do not claim that extension passed yet. Windows intermittently terminates powershell/java before test execution with0xC0000005; retries retain failures and only completed runs count as passes.
- Existing gpuSettingsCheck and terrainIndirectLightingSmoke pass in build/instance-regression.log (Forward/Deferred sky, probes, Lightmap, layer material and restore checks). Protected-module regression is not a claim of every GI configuration or complete native editor acceptance. Performance still needs separated CPU/GPU/Windows-presentation measurement, not diagnostic readback frames.
- SDK internal-file guard/localized messages started; see sibling handoff. Read docs/WORLD_EDITOR_IMPLEMENTATION.md for required acceptance gates. Next: finish extended instance regression, complete world creation/workspace/edit/save/undo ownership and async region UI; then terrain, instancing tools, vegetation and joint runtime acceptance. Do not stop at this checkpoint as if all five were delivered.
- Compatible bases remain engine fd1d4a8feeefa79e06f79980fbbdc8b6ccb3aae0 / SDK3ba118a9691c4858b07bb24cfb21829f41b17d4c plus matching uncommitted work. No world implementation commit, verified push, SDK product build/export/package/install/launch or engine export performed. Engine compilation and isolated SDK compilation are authorized. User builds the matching SDK.

## 2026-12-03 Local Mars terrain conversion and whole-tile surface maps

- User supplied Mars Environment v1.5.unitypackage and requested a detailed terrain template without a usable Unity Editor. Read the package without running Unity or executing its scripts. Source TerrainData is Unity5.0.2f1, 4097x4097 samples, 1200x1200 horizontal units, height normalization100; three2K ground sets and4K coverage/color/normal maps. Original Blinn-Phong shading is approximated as nonmetallic PBR; no claim of identical Unity lighting, sky, particles or post effects.
- Engine terrain-only optional TerrainColorMap/sRGB and TerrainNormalMap/linear use whole-tile mesh UV independently of repeated layer maps. Strength defaults1, absent maps compile out, requires TerrainSurfaceFeatures; zero strengths restore original layer values. Ordinary and array Forward/Deferred share the path. No geometry, shared PBR/GI/renderer or Vulkan changes. Full usage and restoration in TestTerrainSurfaceFeatures Javadoc and docs/TERRAIN_UNIQUE_SURFACE_MAPS.md.
- SDK adds an optional Mars environment (local) template only when all resources exist. Three paintable layers preserve normalized source coverage; copies project-owned DDS and editable PNGs, retains original height proportions at width1200/gain1. Built-in template label no longer promises four layers. Macro maps follow tile UV and do not rebake on sculpting. Texture usage includes the extra maps. Asset root now resolves through FileUtil.toFile instead of relative FileObject paths. tools/terrain/prepare-mars.py and pinned requirements reproduce conversion; all original/derived Mars pixels, heights, previews and manifests live in Git-ignored templates/local-mars. No redistribution authorization established; do not push these pixels or distribute SDK builds containing them without asset rights.
- Diagnosed original height X-major axis ordering and image/normal direction using height.bmp correlation0.99966 and unique normal slope correlations0.812/0.823 after axis/orientation correction. Converter transposes heights and reflects image rows/tangentY together for jME UVs. Independent check of all16,785,409 source heights: max reconstruction error0.00076294 world units; coverage RGB sums255 exactly;14 DDS hashes/sizes pass, total75,499,504 bytes. Normalized blending and triplanar cliff projection approximate the source custom blend/XY projection; roughness0.92-0.2*sourceAlpha is an explicit approximation, not measured PBR data.
- Actual verification: final isolated SDK compilation, EDT choice/previews/resampling pass; all six available templates pass ordinary and array OpenGL4.3 DDS/mips/linear-data/J3O checks, including Mars at1025 samples across1200 units and preserved4K macro maps. Expanded runnable engine example compiles at Java11 source level;38 surface cases each Forward and Deferred pass, including known macro color/normal values and zero-strength restore. Native diagnostic PNGs now encode linear offscreen readbacks to sRGB. No full4097-mesh interactive/installed-SDK acceptance, cross-platform GPU or performance claim. Initial diagnostics lacked a real NetBeans filesystem; explicit LocalFileSystem now isolates writes in generated test projects, and template assetRoot rejects nonlocal roots. Stray assets from earlier diagnostic attempts moved from engine/Textures to ignored engine/build/mars-diagnostic-stray-textures.
- Evidence: SDK build/mars-inspection/{prepare-oriented.log,conversion-validation.json,final-ui.log,final-ordinary.log,final-advanced.log}; SDK build/terrain-templates-9c8ea4537f074068a1d4224342268cd8 contains native images/classes/args. Existing native libraries reused with ExtractNativeLibraries=false because this Windows session rejects default extraction-directory ACLs. Sources and generated private resources remain local, uncommitted. Compatible bases: engine fd1d4a8feeefa79e06f79980fbbdc8b6ccb3aae0 / SDK3ba118a9691c4858b07bb24cfb21829f41b17d4c plus this matching work. User must refresh engine export then build SDK. No SDK build/export/package/install/launch or engine export; unrelated fog edits and SDK nbproject/project.properties preserved.
- Large-world answer: existing TerrainGrid/TerrainGridTest demonstrate camera-driven tile loading/cache;64x64 tiles of1024 units span65.536km. That is not a complete SDK large-world authoring/save/collision/far-field system. No65km world generation or VT/Vulkan work implemented in this task. Do not obtain new world content merely by stretching the1200-unit Mars template.

## 2026-12-03 Volumetric fog coherent sampling pulse

- Inspected extracted frames of the user's 19.73s 2100x1262 TestTerrain1 video. The actual terrain scene was not loaded or modified. Injection uses one jitter vector across all froxels, repeating every eight frames; correlated shadow undersampling can produce coherent brightness pulses. Injection.comp now adds deterministic per-cell integer-hash offsets to decorrelate cells. Density stays at cell centers, history-disabled sampling remains centered, and the temporal sequence/history rejection, grid, formats, sample counts and passes are unchanged. Added integer ALU only; no additional texture lookups, buffers or CPU per-frame work. No public API/default changes.
- Native OpenGL4.3 RTX5080/NVIDIA621.01 fixed-camera 1600x900 example: 60 post-warmup frame mean RGB brightness values (0..255 scale) stddev 0.157201 -> 0.010346 (93.4% lower), range 0.515195 -> 0.031935. This measures whole-image coherent brightness, not per-pixel stability or acceptance of the user's terrain scene. Moving-camera quality, spatial noise and actual terrain appearance still require verification. Existing Forward/Deferred/TiledCPU/TiledGPU shadow, empty-medium and disable GPU checks pass before/after; existing allocator warnings remain.
- Performance ABBA order, same isolated example with baseline shader resource overlay, 600 frames/phase, first 200 discarded, six alternating off/on phases per run: 2400 fog-on samples/version. Median of six phase medians GPU 0.28665 -> 0.28775 ms (+0.00110 ms, 0.38%); median of phase GPU P95 values 0.99030 -> 0.97370 ms. CPU phase-median aggregate 0.74445 -> 0.65820 ms, with substantial host/driver variation; no CPU speedup claimed. Whole-main-viewport offscreen timings, not fog-only GPU or Windows presentation/FPS. Initial short tests had noisy tails. No claim of zero overhead on all hardware.
- Local evidence/argument files/harness sources are in ignored build/fog-wave: baseline.log, fixed.log, bench-*.args, long-*.args/log, temporal-*.args/log, VolumetricFogLongBenchmark.java, VolumetricFogTemporalCheck.java and contact.png. Reused existing isolated classes/example/exported JARs with current GLSL resources first. No SDK build/export/install/launch, scene save, commit or push. User must export engine and rebuild SDK to inspect SceneComposer. Preserve P0 submission/GPU/presentation separation for real-window performance acceptance.

## 2026-12-02 Fork submission source checkpoint

- Compatible implementation revisions: engine eecaea481e24c7620b9f44157383a87aceb664f0; SDK 5cf909dfdc8d54e250e2a8f783719517fe93294e. Documentation-only commits may follow these revisions.
- Terrain reopen/cache-clone normal restoration is verified by the full terrain test suite (9 tests, zero failures), examples compilation, read-only inspection of TestTerrain2.j3o and native before/after captures. Existing scenes can be reopened after updating the engine binaries; no recreation or rebake is required for this fix.
- SDK product build/export/install/launch was not performed. The user must refresh the engine export and rebuild SDK. Proprietary local Poliigon pixels and generated diagnostics are excluded from both commits.
- These source revisions are committed. Remote publication is pending verification; do not infer successful publication from this checkpoint alone.
## 2026-12-02 Terrain reopen/cache-clone seam repair and requested fork submission

- Fixed TerrainQuad only: read and cloneFields now schedule one-time normal restoration after the complete hierarchy/world bounds update. TerrainPatch mesh regeneration lost repaired border normals; the previous eager read repair ran before final hierarchy and did not repair the later model-cache clone. Elevated terrain could also be excluded by the old finite restoration box. Root restoration resets neighbour caches and updates every patch/edge before rendering. No serialization-format, height, UV, texture, collision, PBRLighting, shared renderer or GI/Lightmap change for this fix.
- TerrainNormalRoundTripTest adds actual normal-buffer regression cases for unit/nonuniform scale, elevated terrain and direct cache-style clone. Elevated/clone failures were reproduced before their fixes. Final full terrain suite9tests/0failures/0errors and actual examples Java11 compilation pass. The user's TestTerrain2.j3o was read without modifying it: reconstructed vs reopened normals match all66049 unique vertices exactly (max0); boundary deviation reduces1.3687 to fresh-terrain0.1087, not claimed universally zero. Native same-camera before/after images show the central seam removed. See engine docs/TERRAIN_REOPEN_SEAMS_2026-12-02.md and ignored build/terrain-seam evidence.
- The user explicitly requested SDK and engine code pushed after the fix. Existing SDK Android/import/terrain changes will be preserved in submission. Diagnostic assets/logs/cache files and the proprietary local Poliigon pack are excluded. No SDK product build/export/install/launch or engine export performed. Push and compatible source SHAs must be verified and recorded in a follow-up checkpoint before claiming completion.

## 2026-12-02 Local forest meadow, distant detiling and detailed-normal regression

- Completed a local optional Forest meadow (Poliigon local) template using user-provided GroundForest003 and GrassPatchyGround4585. Four paintable layers, shallow procedural256-unit meadow,2K/12mip DDS, correct Gloss-to-Roughness conversion, linear OpenGL normals, BC4 microheight, source-keyed arrays and8x anisotropy. Twelve local DDS total41,944,776 bytes. Proprietary pixels/manifest are narrowly Git-ignored; template availability checks the complete pack. It is not CC0 or authorized for public fork redistribution. Reproducible SDK tools/terrain/prepare-forest-meadow.py accepts a source root and optional CLI path; Python is preparation-only. No user source image or scene was changed.
- Added optional terrain-only TerrainDetileFar (false by default; requires TerrainDetile), enabling stochastic rotation/offset/triangular blending for both near/far scales. Local meadow opts in and uses reduced-range POM12steps/12units; other public preset defaults retained. TerrainMaterialSupport carries source anisotropy into rebuilt arrays. Existing shader variants do not gain extra stochastic reads while disabled.
- TerrainNormal's UV derivative basis now normalizes its axes orthonormally with handedness, avoiding axis attenuation under nonuniform scaling. Terrain already has3-component Tangent/Binormal buffers; current terrain shading uses derivatives/signed triplanar frames instead of inTangent. No shared PBRLighting, GI/Lightmap, post or renderer code was modified. Godot Terrain3D shader/samplers/dual scaling and local UE5.6 landscape compiler were inspected read-only; UE4.27 docs distinguish normal mapping, height blending and optional geometric displacement. See engine docs/TERRAIN_FOREST_MEADOW_2026-12-02.md / SDK docs/TERRAIN_FOREST_MEADOW.md for exact findings/files/usage.
- Corrected only the diagnostic PNG display encoding: offscreen reports framebuffer sRGB=false with linearized textures. A known linear0.5 gray probe read127 and now encodes187 for an sRGB viewer. This explains dark diagnostic captures, not proven user-SDK display behavior; no exposure was changed. Eleven local captures include normal/POM/detile on/off, overview/near/mid/far and gray probe.
- Validation: actual engine Gradle examples compilation with Java11 source passes; isolated SDK compile/settings/wizard passes with6local choices; native local template DDS/J3O/keyed-array/BC4/anisotropy passes. New TestTerrainTexturedParity compares every64x64pixel in36cases under direct/sky/combined lighting, horizontal/vertical/nonuniform transforms against an independent PBR quad with analytic tangents; legacy and optional terrain paths pass max2/255, mean0.05/255 (observed last max1/mean0.009). Isolated old derivative-frame resource fails (first direct max4/mean0.280), establishing regression coverage. Initial TerrainPatch-based PBR reference was replaced rather than treating its tangent lifecycle as a shared-renderer bug. Forward/Deferred surface variants and terrain EnvironmentLight/GI/Lightmap regressions pass. Runtime examples/documentation contain Chinese usage steps. Raw evidence: engine build/forest-meadow and build/terrain-template-src/forest-meadow-screens.
- User must refresh engine export and rebuild SDK for the new terrain shader flag/basis; no SDK product build/export/package/install/launch, engine export, commit or push performed. Compatible source remains engine d065de0b7 / SDK080e210e plus current terrain changes; unrelated working-tree work preserved. Installed SDK, otherhardware/OS/mobile, measured performance and matching reference-game art remain unverified. Grass/tree geometry and true tessellation/displacement remain outside this template.

## 2026-12-02 Terrain quality investigation and SDK thumbnail refresh

- User reports grassland template is visually flat/blurry and below the requested quality. No rendering-quality fix is claimed. Disk TestGame Scenes/TestTerrian.j3o currently remains a Yosemite template, unlike the screenshot's grassland; user was asked to save/provide current scene before parameter/lighting diagnosis. No user scene was changed. World-space terrain normals point +Y, so green GBuffer is expected; the SDK preview applies abs(value)/(1+abs(value)) rather than normal-map RGB encoding. Color alone does not validate detailed normal response.
- SDK-only thumbnail refresh fixed/verified; see sibling SDK handoff for exact files and EDT/JTable/DDS coverage. No engine code, SDK product build or export was performed for this fix. Terrain visual-quality investigation remains pending current saved-scene data; preserve scope restriction to terrain.

## 2026-12-02 Terrain example Java 11 compilation fix

- TestTerrainSurfaceFeatures used a Java14 switch expression despite the engine examples targeting Java11. Replaced it with a classic switch, separate case labels and breaks, preserving all expected values. Earlier isolated JDK25 compilation missed the source-level restriction; do not describe it as Java11 build verification.
- Actual Gradle9.8 task `:jme3-examples:compileJava --offline --console=plain` passed on JDK25 after the fix (63 tasks, BUILD SUCCESSFUL). No compatibility setting, shader, renderer or SDK source changed; no SDK build/export/install/launch or engine export performed. The user can retry their existing engine export command. Evidence: ignored build/terrain-java11-compile.log.

## 2026-12-02 Terrain surface features and fifth grassland template

- Optional terrain-only surface path now exposes fixed world tile size, per-layer normal/detail/roughness/AO controls, normalized/height blending, macro color variation, distance dual scale, near stochastic tiling and bounded near POM. Existing materials keep TerrainSurfaceFeatures=false and legacy ordered weights. New templates opt into world/height/macro/dual/detail; POM and detiling default off because they add reads. No geometry displacement, grass/tree instances, POM silhouette or self-shadowing. Shared PBRLighting, GI/Lightmap libraries and renderer unchanged. Full usage, defaults, fallback and exact file inventory: engine docs/TERRAIN_SURFACE_TEMPLATES_2026-12-02.md.
- SDK terrain module adds Height texture column, height-array authoring, per-layer world-unit scaling, scrollable surface controls and settings undo/redo that preserve unrelated lighting parameters. Grassland basin is a fifth four-layer procedural height preset with a nearly flat center and outer hills. Original new grass_ground/aerial_grass_rock 2K maps are in D:/MyDowns/TerrainTextures/*_2k/textures; official API MD5 and local SHA-256 validated. Only processed 36 DDS (9 sets x color/normal/packed/height), ~120MiB, are bundled with notices/source manifests. New project copies use Textures/TerrainTemplates/v3. Editable weights remain PNG. Old scenes are not automatically migrated.
- Windows JDK25/OpenGL4.3 isolated validation passed: current editor source compile; five-template EDT choice/previews/resampling; surface values/defaults/undo; all36 DDS terminal mip texels and hashes; all five ordinary and Advanced templates with four DDS channels and J3O/keyed-array round trips; 30 surface-feature cases each Forward/Deferred with known blending/fallback/material values and ordinary/array parity. TestTerrainSurfaceFeatures is a runnable example and Gradle smoke task. Installed SDK, other hardware/OS/mobile and reference-quality art/performance remain user acceptance; captures are functional checks, not a beauty-render guarantee. The user builds SDK after refreshing the engine export; no SDK product build/export/package/install/launch or commit/push performed. Engine d065de0b7 / SDK080e210e plus matching uncommitted work remain the compatible source pair; unrelated local changes preserved.

## 2026-12-02 Terrain arrays, mip diagnosis and PBR parity

- Added jme3-terrain TerrainTextureArray: compatible keyed DDS slices rebuild at J3O load and retain filtering/wrap/color-space state without duplicate embedded array pixels. SDK terrain creation now defaults to AdvancedPBRTerrain with ordinary/legacy options retained. Refresh engine export before the user rebuilds SDK; no SDK product build/export/package/install/launch performed.
- Terrain-only Modular/TerrainNormal.glsllib and PBRTerrainUtils changes replace singular UV normal reorientation and incorrect triplanar normal mixing with derivative/signed projection frames. Triplanar coordinates are world-space and continuous across patches; differently scaled existing triplanar materials can need tiling adjustment. Shared PBRLighting/PBR/TriPlanar/Tangent shader libraries and renderer source unchanged.
- The reported repeated black bands were independently traced to bad 2x2 terminal BC1/BC3 mip rows in the SDK's generated template DDS, not shadows. All 21 template DDS tails, manifests and SDK v2 copy paths were fixed. Fifteen byte-matching old TestGame v1 DDS were backed up and repaired; details and exact backup folder in sibling SDK handoff. disp/parallax is not added.
- JDK25/NVIDIA OpenGL4.3 validation passed: four Advanced templates with DDS/J3O persistence and layer edits; CPU checks of all terminal mip texels; GPU mip10 before/after (R minimum 0 -> 145 on gravelly_sand); 36 cases in new TestTerrainMaterialParity matching PBRLighting within 2/255 under directional/sky/combined lighting on horizontal/negative-Z UV/triplanar surfaces with nonuniform scale. Existing Forward/Deferred terrainIndirectLightingSmoke also passed after this change. Both verification examples have Gradle tasks and source usage instructions. UI defaults/legacy selection passed isolated EDT checks. Installed SDK/non-Windows remain user-run acceptance.
- Compatible implementation baseline remains engine d065de0b7 plus uncommitted terrain work and matching SDK source; no commit/push performed. Preserve unrelated local changes.

## 2026-12-02 PBR terrain surface parameter authoring

- Ordinary PBRTerrain now maps twelve optional linear Texture2D MetallicRoughnessMap_N slots in Forward and GBuffer. The shared terrain fragment shader already samples those slots: RGBA is AO, roughness, metallic, and emissive mask. Layer roughness/metallic values multiply sampled channels; use one to retain the texture value. Maps share the existing layer UV scale and projection. Paint still updates the existing RGBA layer weights.
- The SDK exposes those ordinary 2D slots plus layer emission/triplanar and common PBR settings. The engine terrain material definition must be refreshed in the SDK export. Advanced terrain texture-array authoring is outside this change.
- JDK 25 / OpenGL 4.3 offscreen terrainIndirectLightingSmoke passed on ordinary and advanced materials in Forward and Deferred. Checked all four packed channels and the existing untextured GI and environment cases. No SDK product build was run.

## 2026-12-02 PBR terrain indirect lighting

- PBRTerrain and AdvancedPBRTerrain now receive EnvironmentLight and use the shared diffuse GI sampler for dynamic probes and static indirect Lightmaps, including directional companions. Deferred terrain writes its resolved indirect lighting into its own existing GBuffer payload. No PBRLighting or shared renderer changes. Terrain does not opt into the deferred half-resolution probe pass or the baked direct-lightmap payload in this change.
- TerrainPatch retains optional same-grid UV2 in J3O when rebuilding its mesh and restores the new default environment opt-in on older terrain materials. Explicit false is preserved. Advanced terrain has a dummy metadata texture for legacy single-volume bindings so the unused sampler cannot alias an albedo texture array.
- Windows JDK 25 / NVIDIA OpenGL 4.3 offscreen verification passed on both terrain materials in Forward and Deferred. Verified sky diffuse and specular, known probe irradiance, a resident static Lightmap, sky-only fallback for static patches without maps, explicit sky disable, and legacy/UV2 J3O round trips. Run :jme3-examples:terrainIndirectLightingSmoke.
- SDK automatic Lightmap baking still selects Lighting/PBRLighting only. A separate terrain bake integration needs LOD-aware patch UVs and must avoid xatlas topology changes to terrain strips. Existing terrain Lightmap receivers with compatible UV2 can be bound directly. User builds SDK; this shader and TerrainPatch change requires a refreshed engine export for SDK usage.

## 2026-12-02 Verified fork submission checkpoint

- SDK implementation 5b83d7518944bbbc715683e70f4539854879ed40 on master and engine source 9e6e3b285f56f646b7408991c39ed985cd017ade on dev_feature_rgi were pushed to https://github.com/lm165678/jmesdk and https://github.com/lm165678/jmonkeyengine. Their exact origin branch SHAs were read back and matched. Documentation-only checkpoint commits may follow these revisions.
- SDK includes the terrain workspace/rebuild/language/standard-material work, cursor and Spawn fixes, and the preserved Android dependency/local-Gradle/API requirement work. Engine changes in this submission are discussion archives and handoff notes; its runtime source is unchanged from 99f67125407d164fd30454cdc4a5ce066dfa0028. Existing engine exports support this SDK work; no new engine export is required for these editor changes.
- Read the SDK handoff's terrain sections for actual validation and constraints, including standalone TerrainQuad assets needing a stable enclosing scene Node for resize, unsupported custom child/control cases, unchanged advanced material-array authoring status, and installed-SDK Rebuild/Exit acceptance still pending. Isolated JDK25, Swing, native OpenGL/Bullet, persistence and resampling/undo checks passed. No SDK product build/export/package/install/launch was performed. The user rebuilds SDK.
- Included all then-current authored tracked and nonignored local files in both repositories, including independent Android work and the foliage/RHI archives. Generated build/log/native-cache outputs remain ignored. Initial Windows Git/helper process failures were recovered; push success here is based on verified remote SHAs, not on those failed attempts. No credentials were placed in source or this handoff.
## 2026-12-02 Foliage system discussion archive and follow-up

- User requested this side conversation preserved verbatim in root `folaige.md` (filename intentionally follows the request). It includes all three formal assistant replies and five user messages through the archive request, retaining Markdown, source links and the annotation directive. Role headings and scope notes are archive metadata; inherited parent history, environment/tool output and progress messages are excluded.
- When resuming foliage systems, `jme3-foliage-materials.jar`, grass/tree materials, foliage ShaderNodes, wind animation, vegetation painting or outdoor forest lighting, proactively remind the user to read [folaige.md](folaige.md). Pending design includes optional J3MD/GLSL/J3SN materials and nodes, leaf transmission, wind, shared instance parameters and consistent color/shadow/depth/velocity behavior; distribution/culling/LOD/streaming and world-space occlusion/GI remain separate responsibilities. These are plans, not implemented features or authorization to start development. This is a contextual reminder, not a scheduled notification.
- Documentation only; runtime code and compatible engine/SDK implementation revisions unchanged. No SDK build, commit or push performed for this archive.

## 2026-12-01 Legacy RHI / GAL discussion archive

- User requested the exact conversation range from the GAL naming recommendation through the Java JNI DX11/DX12 response be archived in root 旧版RHI构建.md. It preserves four complete assistant replies and three intervening user questions, including code, tables and links. Role headings and scope are archive metadata; progress/tool/UI metadata is excluded. Historical discussion only, not current RGI implementation status or authorization for new backend work. Documentation only; no build or runtime verification was needed.

## 2026-12-01 SDK Android and editor handoff

- The compatible source pair is engine implementation `e96e74e0cdb357eb7a5742c0460ad30472be8b36` on `dev_feature_rgi` and SDK `5a9849d01883e1ecf89c29511ce30eda2a54d989` on `master`. Engine commits after that implementation are documentation only.
- This SDK checkpoint includes Android Gradle APK builds, scene sky presets and Spawn, plus ShaderNode authoring fixes. Targeted verification is recorded in the SDK handoff. The test APK and other local build products are outside the source handoff. The user owns the SDK build.

## 2026-12-01 IntelliJ IDEA editor integration backlog

- User requested a future IntelliJ IDEA version of the SDK's various editor features. Root 代办.md now records the unimplemented plan, feature/platform-dependency inventory, reusable editor logic versus IDE adapters, native preview/thread/lifecycle concerns and staged functional/asset compatibility checks while retaining the existing SDK.
- When discussing SDK editor evolution, IDEA plugins/integration, IDE migration or cross-IDE reuse, proactively remind the user of this backlog before setting implementation scope. This is a contextual reminder, not a scheduled notification or authorization to implement now. Documentation only; SDK source and runtime code unchanged.

## 2026-12-01 Parallel RGI, PSO and execution-thread discussion archive

- User requested a verbatim archive beginning with the parallel RGI design reply through the archive request. docs/RGI_PARALLEL_PSO_THREAD_DISCUSSION.md preserves four complete formal assistant replies and seven intervening/closing user messages, including original Markdown, code blocks, diagrams and links. Role headings and archive scope are metadata; tool output, progress commentary and selection UI metadata are excluded. Discussion only; no runtime code changed.
- When resuming RGI/Vulkan/DX12/FrameGraph parallelism, PSO or execution-thread optimization, first remind the user to read that archive and root 代办.md. Pending work includes independent recording contexts, stable render-data snapshots, CPU/GPU dependency separation, PSO collection/prewarming/caches, direct/deferred execution and platform-specific context/lifecycle ownership. Preserve OpenGL reference performance and visual parity; measure submission/GPU/presentation and latency separately. This is a contextual reminder, not a scheduled notification or authorization to implement the backlog.

## 2026-12-01 DX12 discussion verbatim archive

- User requested the complete preceding assistant response saved unchanged. docs/DX12_JNI_DLSS_GLSL_DISCUSSION.md preserves the original Markdown, wording, code blocks and source links concerning DX12 JNI, Java DLSS integration and GLSL/SPIRV-Cross/DXC. This is a discussion archive, not an implemented backend or authorization to implement it. Documentation-only; no runtime changes or tests.

## 2026-12-01 Verified fork handoff checkpoint

- Compatible implementation pair: engine `e96e74e0cdb357eb7a5742c0460ad30472be8b36` on `dev_feature_rgi`, SDK `3aae17556ffc23fb09a2e6bd6e4400e2d120908c` on `master`. Both were pushed to the lm165678 GitHub forks and their exact remote branch SHAs read back successfully. Documentation-only commits follow this implementation pair.
- All current tracked modifications and nonignored authored files are included: engine RGI/OpenGL/Vulkan subset, KTX, HorizonAO, examples/tests/tools, roadmap/todo/flowcharts and SDK ShaderNode/texture/thumbnail changes. The seven pinned shaderc binding/native JARs, notices and hashes are tracked under engine native-bundles/shaderc/3.4.3; completeness/checksum verification passed during handoff.
- On the other machine fetch origin, switch engine to dev_feature_rgi and SDK to master, then pull each branch with --ff-only. Read AGENTS.md -> DEV_HANDOFF.md -> engine RENDERING_QUALITY_ROADMAP.md. Export the paired engine before the user rebuilds SDK/project dependencies. No SDK build/export/install/launch was performed here; no full runtime test suite was rerun for this push.
- Ignored Gradle/build/dist caches, generated/exported JARs, extracted test templates and temporary diagnostic output are not source handoff payloads. External TestGame scenes/models remain outside these repositories and need their own transfer. Prior validation scope and known baseline failures remain documented below.

## 2026-12-01 RGI explicit pipeline submission and immediate API migration

- Cross-machine submission authorized: commit all current engine/SDK changes, including independent KTX/ShaderNode and AO work. Shaderc delivery now includes all seven official pinned JARs (Java plus six precompiled native platforms), licenses and checksums under native-bundles/shaderc/3.4.3; the verification task checks the tracked bundle as well as resolved runtime artifacts. The normal Maven runtime dependency declarations remain intact. Do not omit this bundle as build-cache output. No SDK build/export/install/launch is part of submission. Final compatible implementation revisions and verified fork state are recorded in a following checkpoint.

- User reminder for future Vulkan work: before resuming Vulkan RGI/VulkanDrv, point the user to docs/RGI_EXPLICIT_COMMANDS.md section “后续 Vulkan RGI 实施注意事项” and root 代办.md. Explain the explicit resource/pipeline/bindings design already in place and the limited native subset already verified. Review remaining descriptor/shader layout, pipeline caches, per-resource synchronization, GPU ownership/lifetime, coordinate/color contracts, presentation/SDK integration, native distribution and per-path visual/performance checks. This is a context-triggered reminder and planning record, not a scheduled automation or authorization to implement the backlog now.

- User-requested backlog follow-up: existing root 代办.md now includes the remaining neutral resource-binding migration, Vulkan integration and per-path pixel/FPS acceptance checklist, plus a copy of the actual Geometry and Forward/Deferred Mermaid call-chain diagrams. These entries are plans, not implemented features. The detailed source of the diagrams remains docs/RGI_EXPLICIT_COMMANDS.md. Documentation-only change.

- Documentation follow-up: docs/RGI_EXPLICIT_COMMANDS.md now traces an ordinary indexed Geometry from scene collection/FrameGraph through Material/Technique, RGIMeshSubmission, RGI bindings/draw and OpenGL setup/native submission, with Mermaid diagrams for the complete chain and Forward versus Deferred. It explicitly records remaining immediate resource-binding compatibility and the limited Vulkan subset. Documentation-only; no runtime changes or repeated performance tests for this follow-up.

- Engine branch/base remain `dev_feature_rgi` / `fd0e1c268fe2f5de4117ab9581b493bb15fd3ede` plus these working-tree changes. Compatible SDK remains `c8eab7d841455fca7218a96cac29188a9abcc140` (implementation `1866278eb97f7e02f35f3a63ea5044e8df79c557`). No commit/push, SDK build/export/package/install/launch, SDK source change or user asset save was performed. Preserve concurrent HorizonAO and KTX/ShaderNode work; KTXLoader received only Java-11-compatible syntax/buffer-write changes needed for engine compilation.
- This supersedes the initial RGI-boundary-only status below: actual Renderer mesh/LOD/hybrid/instance/indirect/compute submission now resolves through RGIMeshSubmission to RGIGraphicsPipeline, RGIShaderBindings, RGIVertexInput and RGICommandContext Draw/Dispatch. OpenGLDrv PendingState consumes them at draw/dispatch and retains the existing applied RenderContext caches. RGIInterface is neutral; old uploads/lifecycle/native interop remain explicitly in RGILegacyBackend and engine asset imports in RGILegacyBridge. Ordinary J3MD/J3M/J3O, Geometry/Mesh/Scene, postprocessing and FrameGraph usage remains supported. No independent RGI thread or per-draw command object was introduced.
- Renderer/adapter/backend immediate shader and render-state setters now have @Deprecated and replacement Javadoc. Material, lighting techniques, Deferred passes, shadow copy and compute light culling prepare state/bindings for the consuming operation. Material.preload intentionally compiles immediately; invalidate retains native interoperability restoration and clears pending state. Public explicit resources validate ownership/lifetime, layout/attachments/usage/ranges, clean up partially compiled programs and invalidate held/unbound handles on close, without deleting imported legacy shaders. Public arbitrary GLSL uniform names are supported separately from Material prefix conventions.
- Shared GLSL is compiled through official LWJGL shaderc on Vulkan program creation. OpenGL retains GLSL and existing legacy material sources; the low-level common helper handles instance indices, binding declarations and clip-Z. Shaderc artifacts/licenses/checksums are documented in jme3-vulkan; only Windows native execution is verified. Public OpenGL/Vulkan explicit subset is offscreen with limited descriptors; full legacy Vulkan material/shader/FrameGraph/render-path/swapchain/SDK support is still unimplemented. No DX12 backend exists. Read docs/RGI_EXPLICIT_COMMANDS.md and docs/RGI_RESOURCE_BACKENDS.md before extending the contract.
- Actual 2560x1440 fullscreen ABBA on RTX5060Ti/NVIDIA576.88/SDL/OpenGL4.5 passed all eight combinations: TestScene2 and TestScene8, each Forward/Deferred/TiledDeferredCPU/TiledDeferredGPU. Every RGBA byte matches per path across all four runs. Median-derived FPS old->new: Scene2 376.60->373.21, 313.77->311.85, 304.38->303.54, 308.15->307.34; Scene8 225.17->223.98, 241.75->241.83, 237.31->238.06, 239.86->239.01. All satisfy the requested +/-5 FPS on this configuration. Deferred counts remain 70/0 and 66/0. Detailed median/P95/application/GPU/platform-gap records are in docs/RGI_EXPLICIT_COMMANDS.md and build/rgi-explicit-fullscreen/checked-summary. Both baseline/candidate contain the same unrelated AO/KTX edits. Final resource-validation fixes are outside valid legacy draw behavior; no universal zero-overhead claim.
- Final validation: all engine/example sources compile; 527 OpenGL/FrameGraph/GPUScene/disposal tests pass without skips, including 41 explicit tests (20 new resource tests + 17 main-path + 4 architecture tests). Final native smoke with Java assertions enabled passes four renderer paths/resize/restore plus identical GL/Vulkan RGBA at 128x96 and 160x112, nonzero instance/index offsets and restored old J3MD material. Shaderc seven-artifact checksum verification passes. Logs: build/rgi-explicit-final-{native,tests}.log. Expanded material/shader/scene suite has 349 passes and 27 failures; all 27 reproduce on old fd0e1c268 classes/resources with identical failure names and normalized values. Do not report that suite as all passing or modify GI behavior to accommodate old assertions. Evidence: build/rgi-material-baseline/comparison.json and build/rgi-explicit-validation/final-*.
- Final-core interop checks: isolated AWT PBR preview with assertions enabled exits normally on both versions, with all 230400 RGBA bytes equal. SDSM 1x/4xMSAA functional outputs match all 2998 bytes and both versions exit normally under the original default assertion settings. An additional -ea run on both versions produces the same data but fails during shutdown at NativeObjectManager.java:154; this pre-existing assertion is retained in evidence, not claimed passing. build/rgi-explicit-final-interop includes class origins proving final core vs baseline, arguments, logs and comparisons. This is not an SDK product build or full embedded-editor acceptance.

## 2026-11-30 RGI OpenGL migration and minimal Vulkan resource backend

- Branch `dev_feature_rgi`, based on engine `fd0e1c268fe2f5de4117ab9581b493bb15fd3ede`. Current SDK source remains `c8eab7d841455fca7218a96cac29188a9abcc140` (implementation `1866278eb97f7e02f35f3a63ea5044e8df79c557`); no SDK source, product build/export/install/launch or user scene was changed. This entry describes the RGI working-tree changes, not a pushed implementation revision. Preserve the separate HorizonAO changes and related documentation; both baseline and candidate used the same shader fix.
- Naming is explicitly `RGIInterface`, `RGI...` commands/resources, **OpenGLDrv** and **VulkanDrv**. `GLRenderer` keeps the legacy construction/public/protected API as an adapter. Existing state caches and GL implementation moved to OpenGLDrv; legacy Material/J3MD/J3M/J3O/FrameGraph calls remain usable. No new render thread, per-draw command object, shader variant, GBuffer target or pipeline fallback was introduced. Core native GL calls now live in the OpenGL package; explicit legacy signatures are retained as compatibility adapters.
- SDSM native compute/fence/readback moved into OpenGLSdsmFitter behind RGISdsmFitter. Texture image binding and GPUScene buffer-storage aliasing moved into the backend. FrameGraph/GPUScene/fog use neutral RGIBarrier domains; OpenGL maps precomputed masks to the original barriers. The initial FrameGraph contract still lacks Vulkan's complete per-resource layout/queue tracking.
- Optional jme3-vulkan implements the same small RGICommands resource subset as the lazily-created OpenGLResourceCommands. Actual GPU checks cover sampled-texture upload, nonzero offsets/baseVertex/firstInstance, indexed instancing, target transitions/recreation, readback, ownership/thread/buffer validation and cleanup after mid-pass errors. Both backends produce identical RGBA bytes at 128x96 and 160x112; original J3MD drawing before/after the optional API is identical. Full Vulkan Material/FrameGraph/GPUScene/post/window/swapchain/SDK support remains future work. Do not expose Vulkan as a complete legacy application renderer yet.
- Verification: 472 targeted OpenGL/FrameGraph/architecture/resource tests and 17 subsequent GPUScene tests pass (489 across two runs); 107 original GLRenderer declarations remain compatible. Eighteen stale fixture failures were reproduced before migration, corrected in tests only, and the corresponding 134 corrected tests also pass on the old implementation. Formal Gradle core/module/example compilation and both new resource smoke tasks pass. Native SDSM initial/poll/queue/reuse/in-flight cleanup is identical for 1x/4xMSAA. Isolated AWT GL3.2 PBR textured-geometry images match byte-for-byte; this is not a full installed SDK acceptance.
- Native fixed-scene ABBA at 2560x1440 preserves every RGBA byte for TestScene2's four paths and TestScene8 TiledDeferredGPU. Deferred paths retain 70/0 and 66/0 deferred/forward geometry counts. Initial fullscreen median-derived FPS: Scene2 Forward 386.97 -> 386.39, Deferred 323.65 -> 325.22, TiledCPU 317.44 -> 314.71, TiledGPU 315.87 -> 316.89; Scene8 TiledGPU 237.17 -> 241.01. All initial cases are within the requested five-FPS tolerance on this RTX5060Ti/NVIDIA576.88/SDL/OpenGL4.5 machine. The initial TiledCPU long-tail difference did not recur after a 10000-frame warmup (P95 3.9332 -> 3.7400 ms, FPS 308.23 -> 312.65); raw initial/repeat/long-warmup data and Windows thread-CPU quantization limits are retained in docs/RGI_MIGRATION.md. Pure CPU zero overhead is not claimed; do not reduce all performance evidence to a single FPS or claim all hardware/display modes are proven equal.
- Durable workflows: docs/RGI_MIGRATION.md, docs/RGI_RESOURCE_BACKENDS.md, TestRGIRendererParity (`rgiRendererParitySmoke`), TestRGIResources (`rgiOpenGLResourceSmoke` / `rgiVulkanResourceSmoke`) and tools/verify-rgi-parity.ps1 with tools/rgi/RgiSceneBenchmark.java. Raw evidence is under ignored build/rgi-parity-*, build/rgi-verification and build/rgi-resource-verification. The parity tool uses fresh class directories, read-only source assets, fixed simulation inputs, byte comparisons and separated callback/GPU/platform-gap timings. SDK builds, other OS/GPU/mobile and scRGB/HDR acceptance remain separate checks.

## 2026-11-30 ShaderNode typed default textures

- The runtime loader now registers uncompressed KTX 1 and wraps a key typed as TwoDimensionalArray in TextureArray. Typed KTX keys distinguish volumes from arrays and verify the file dimensions. Array layers stay separate, volume slices stay in the same buffer, and 3D mip sizes include the shrinking depth. New KTX array output supports one or more layers and preserves the array's color-space declaration for RGBA8.
- Compatible source bases are engine `fd0e1c268` and SDK `c8eab7d8` plus the ShaderNode and KTX changes in their working trees. Isolated JDK 25 compilation used existing SDK-exported engine JARs with the three changed engine classes and current asset configuration before them on the classpath. Windows RTX 5060 Ti/OpenGL 4.3 verified actual ShaderNode sampling of an array layer and a 3D slice, plus material instance round-trip, one-layer arrays, and volume mips. Logs and temporary fixtures are under ignored `build/shader-node-fixes`.
- An ordinary SDK build needs a new engine export for the KTX and TextureArray path. The editor-only Texture2D, layout, and LIVE fixes use the existing engine API. Preserve concurrent RGI changes. No full engine export, SDK build/install/launch, or push was performed for this work.

## 2026-11-30 Horizon AO depth texel alignment

- TestScene8 on the exported engine `fd0e1c268`, Windows RTX 5060 Ti / OpenGL 4.5, TiledDeferredGPU, reproduced the recorded floor bands at 1440×900 before window presentation. The live depth input uses nearest filtering. Horizon AO now pairs each sampled depth with its full-resolution texel center for normal reconstruction and horizon queries. The sky checks use the same depth, and the filter retains its half-resolution evaluation and existing multisample resolve.
- Native comparison with the current shader removed the bands in the lit frame. In a 210×34 flat-floor region, the AO-only row means were 170.14–217.96 before and uniformly 255 after. At 1600×900 the corresponding region remained uniformly 255. Switching only the depth format to Depth32F did not fix the baseline. The existing cinematic post smoke passed at one and four samples. Captures and logs are under ignored `build/video-1440-check`. The engine-only shader correction pairs with SDK `1866278eb`; the installed SDK, scene and baked assets were not changed.

## 2026-11-30 Verified full-workspace implementation checkpoint

- Compatible implementation pair: engine 6a8be5e1aaa48cd43b8e824136b5a5737d83f288 (dev_sky_fog_sytem), SDK 1866278eb97f7e02f35f3a63ea5044e8df79c557 (master). Both implementation commits were pushed and read back from https://github.com/lm165678/jmonkeyengine and https://github.com/lm165678/jmesdk. Documentation-only commits may follow this pair.
- This includes all authored local modifications and prior local commits, including animation, Sky, volumetric fog, shader/editor/assets and the Lightmap/preview fixes. Reproducible ignored build/export caches are not source deliverables. User builds the matching engine export and SDK on the next machine; no SDK product build/export/install/launch was performed here.
- Read docs/LIGHTMAP_REGEN_AND_LINKS.md in the engine for the new feature workflow and tested limits. Older no-push or pending-Regen entries describe earlier checkpoints and are superseded by this entry.
## 2026-11-30 Lightmap Regen, linked-instance bake persistence and full workspace checkpoint

- Implemented the requested manual Apply / Regen Lightmaps action in the SDK. It reads existing embedded/streamed Probe data and current Volume intensities, queues each rigid receiver once and reuses the original composited Lightmap baker. Mobility is unchanged; missing UV2 is generated, skeleton/Morph/particles are excluded, direct/shadow data is retained, and cancellation/input changes keep previous bindings. Undo/redo is scoped to published receivers. This supersedes the earlier pending-button rollback note. No layered Lightmap data, runtime gains or new shader sampling was reintroduced.
- AssetLinkNode now saves per-instance baked receiver/mesh/control overrides with source identity guards. Scene-local Lightmap references and split UV2 survive reload without modifying the shared source or J3M. Nested links, two scenes, two instances in one scene, cloning/refresh/clear, source material updates and source mesh/deformation invalidation are tested. Restored receiver identity supports shared shadow caster references. Generated UV2 meshes can increase scene size; old already-lost bindings require regeneration and another save.
- SDK GiPreview now synchronizes EnvironmentLight specular GI intensity after initial registration. The missing update dates to engine 1b3148a1b / SDK 2a8ef7313 (2026-11-29 17:12 +08:00), not the rejected Lightmap prototype. A negative baseline test reproduces stale 0.05 after setting 1; the fixed native preview propagates 0.05/1/0 to actual atlas state. The metal rod's old zero-Lightmap-coverage observation remains a separate incomplete GPU diagnosis.
- Documentation: docs/LIGHTMAP_REGEN_AND_LINKS.md. Durable tests: AssetLinkLightmapTest and SDK tools/tests/LightmapRegenerationSmoke.java, tools/verify-lightmap-regeneration.ps1. Java 11 engine compilation and SDK targeted compilation pass; native OpenGL4.3 tests cover original mixed-bake byte equality, changed gains, unchanged Probe hashes/direct data/shadow IDs, missing UV2, Dynamic, deformable exclusions, undo/redo, cancellation, source-change guards, streaming, button action/layout and the preview fix. Isolated NetBeans service/Headless warnings are present; product SDK was not built/launched. Complete window FPS tolerance is not claimed.
- User explicitly authorized committing and pushing ALL local SDK/engine modifications, including other agents' animation, Sky, volumetric fog, ShaderNode, asset/editor fixes and documentation. Their contents are retained, not selectively reverted. This round did not modify animation source. Reproducible build caches, exported native copies, the 241MB generated test JAR and test-template copies identical to engine sources are ignored in the SDK; tracked source/native bundles remain included. No SDK export/build/install/launch was performed. Compatible implementation revisions and verified remote tips follow in the checkpoint record.

## 2026-11-30 Animation layer source checkpoint

- Compatible implementation pair: engine `cd88187fdf5f0cd6a8c5245846c44d79b222c11c` and SDK `2c7edee824fc1e28338f35a32df084167afcd190`. Documentation-only revisions may follow. Commits are local; no push was performed. Engine core export and the user's SDK rebuild are required before installed-SDK acceptance. Separate working-tree changes remain intact.

## 2026-11-30 Empty masked layer creation fix

- Reproduced the editor's default Add layer flow with a valid Spine mask and only the automatically created Empty state. AnimationGraph.validate(composer) incorrectly required an animated joint in the layer's own empty clip list. Empty-only layers now validate their mask against available composer joint tracks and remain a valid no-contribution layer; populated layers still must animate a masked joint. Invalid masks still fail, with separate messages for an unknown empty-layer mask versus clips outside a populated layer's mask. This changes validation only, not per-frame pose mixing.
- Java 11-targeted compilation and all 19 graph/layer tests passed, including a new Empty-layer J3O load/auto-start/base-pose/invalid-mask regression. Isolated native Swing now creates and saves an Empty layer first, reopens it, applies the Aim / Fire template, tests delete/undo/redo, saves J3O and plays Aim -> Fire -> Aim. Existing editor and legacy masked-blend regressions passed. SDK node labels are also bounded/ellipsized with full hover text; pixel-bound and tooltip checks passed. No original scene/model assets, SDK build/export/install/launch or rendering behavior changed. Export the paired engine core before the user's SDK rebuild. Compatible implementation pair is recorded in the next source checkpoint; unrelated working-tree edits are preserved.

## 2026-11-30 Actual Firing_Rifle / Idle mask audit

- Read-only diagnosis of the user's QQ20261129-234547-HD.mp4 and TestGame Models/FuturisticRobot/{Idle,Firing_Rifle}.j3o using implementation engine 192b4422b / SDK ecf766362. The recorded/saved configuration uses legacy Overlay IsShot, fade 0.15 s, mask /mixamorig:Hips/mixamorig:Spine; no v4 layers are saved in this Idle asset. Firing clip length is 1.0666667223 s. Its 45 unique joint paths sample identically before/after external linking (translation and quaternion-component error zero). After fade-in, actual runtime masked local transforms equal firing samples (translation error zero, quaternion-component error <=1.2e-7). The visible attenuation is not a persistent 50% weight or lost linked keyframes.
- Hips is outside the Spine subtree and remains Idle. Initial Idle-versus-Firing Hips orientation differs by about 9.03 degrees. Sampling the same Idle rig for one firing cycle at 601 times gives joint model-space peak-to-peak position diameters: RightHand 0.0489484 full-firing versus 0.0338315 Idle+Spine mask (~31% less); Head 0.0377081 versus 0.0174121 (~54% less). These are skeletal model-space diagnostics, not screen-pixel measurements; both passes use linked firing joint tracks on the same rig. Non-joint FBX skeleton-node animations are on a separate branch from the skinned mesh and are excluded by the skeletal mask contract.
- Spine/neck/head local firing poses are preserved once weight reaches one; parent Hips pose/motion changes upper-body model-space posture and recoil. Temporarily including Hips can isolate this cause but also replaces leg animation. A production upper-body-only recoil clip needs the desired parent recoil authored/redistributed into masked torso joints; merely selecting ADDITIVE does not recover excluded Hips motion. Existing animation user-manual backlog remains pending. Evidence is in ignored build/firing-mask-audit/{FiringAudit.java,audit.log,video.py,contact.png}. No source behavior, original J3O, SDK build/export/install/launch or user settings were changed.

## 2026-11-30 Animation layer source checkpoint

- Compatible implementation pair: engine `192b4422b63e84df715e193eb579e5c4728ca307` and SDK `ecf766362149925742acbc7adfe9d493940e58e6`. Documentation-only revisions may follow. Commits are local; no push was performed. Engine core export and the user's SDK rebuild are required before installed-SDK acceptance. Separate working-tree changes remain intact.

## 2026-11-30 Masked animation state-machine layers

- AnimationGraph v4 adds ordered Layer definitions with a joint-subtree mask, OVERRIDE/ADDITIVE mode, weight, entry, states and transitions. Parameters are shared by the base graph and all layers. Empty states pass through the lower pose. EXIT_AT_END (-2) waits for one normalized source cycle; ordinary exit times remain seconds. Trigger inputs are visible to every machine for an update and consumed if any matching transition accepts them. Existing v1-v3 and legacy Overlay definitions remain readable; definitions without new layers do not allocate/update layer players or parameter snapshots each frame.
- AnimationGraphPlayer uses detached state evaluators and composes once on the owning AnimComposer default layer, before skinning. It caches selected joint targets at construction; scene-node and morph tracks in masked layer clips are not applied. Later layers have priority. ADDITIVE uses the initial local transform as reference, including rotation and scale. Root motion remains base-only. setLayerWeight(name,0) removes the contribution while the layer clock continues; close restores the original action and owned baseline. Parameter calls belong on the scene update thread. Stored graphs with layers auto-start on their composer's first update when no action has already been selected. attach remains available for explicit setup.
- Usage: SDK Parameters declare IsAiming BOOLEAN and Shot TRIGGER (held IsShot BOOLEAN is also supported); Animation layers / Add layer selects Chest and descendants, then Aim / Fire template chooses clips and parameters. Apply the dialog, Apply preview, keep IsAiming true and trigger Shot; Fire returns to Aim after completion, or Empty if aiming was released. Save J3O stores all layers. Existing masks can be explicitly converted by Convert legacy mask to layer; no automatic destructive migration is performed.
- Verification: Java 11-targeted engine compilation; 18 actual graph/layer test methods passed, including old crossfades, normalized blends, morphs, clone/J3O isolation, aiming/firing return, empty-state fades, lower-body isolation, additive translation/rotation/scale, ignored scene-node tracks, layer weight zero, invalid definitions and first-update auto-start. Runnable asset-free example jme3test.animation.TestMaskedAnimationLayers passed. SDK targeted compilation and isolated native Swing template/mask/apply/delete/undo/redo/save/runtime check passed; existing AnimationEditorSmoke and MaskedBlendSmoke regression passed. Evidence: ignored build/animation-layers. No SDK build/export/install/launch or user asset changes were performed.
- New durable sources: engine AnimationLayersTest, example TestMaskedAnimationLayers; SDK tools/tests/AnimationLayersSmoke.java and tools/verify-animation-editor.ps1 -SkipConversion -Layers. Compatible implementation revisions are recorded in the following checkpoint entry. Engine core must be exported before the user rebuilds SDK. Transitions still cannot be interrupted; additional layers increase CPU animation evaluation work. No renderer, shaders, GPU buffers, sky/GI settings or existing model assets are changed. Packaged SDK acceptance and other OS platforms remain user/release checks. Pending animation user manual remains separate work.

## 2026-11-29 Verbatim RHI design archive

- User requested the supplied RHI design text be preserved verbatim in root 代办.md. The document retains the pasted wording, table, links, escaped Renderer markup and outer css/inner Mermaid fences. It records design discussion and pending work. No implementation or naming change was made by archiving it.
- Read alongside the existing RHI roadmap when resuming graphics abstraction work. Documentation only; runtime source and build status unchanged.
## 2026-11-29 Material editor checkpoint revisions

- Tested source checkpoints: engine `c621b9e9341b12369ceeaa17a8bebfa9e6efd558` and SDK `2d37651168b0be6f9775194bd12b4719edce610f` on local branch `codex/shader-editor-assets-20261129`. Subsequent test/document-only checkpoints may follow. The current branch and shared index were preserved; matching scoped implementation remains in the working tree alongside independent changes. These checkpoints have not been pushed. See the following entry for feature behavior, verification commands/fixtures, engine export requirement and platform limits.

## 2026-11-29 Shader source suffix aliases for SDK templates

- General.cfg registers `.geo` with GLSLLoader alongside canonical `.geom`, and `.tesc/.tese` alongside `.tsctrl/.tseval`. Existing suffixes and ShaderType.getExtension() remain unchanged. The J3MD technique keyword selects the shader stage; extension alone does not select the stage.
- Usage: GeometryShader GLSL150 can reference `Shaders/Example.geo`. TessellationControlShader/TessellationEvaluationShader GLSL400 can reference `.tsctrl/.tseval` or their aliases. Triangle tessellation uses Mesh.Mode.Patch with patch vertex count 3. The matching SDK adds six installed-engine Lighting/PBRLighting/Unshaded VS/FS source templates, triangle/empty geometry and tessellation templates, GLSL editor MIME registrations and stage thumbnail badges. Export the engine configuration before rebuilding the SDK.
- Scoped checkpoints use branch `codex/shader-editor-assets-20261129`, based on exported engine `1382da690` and SDK `0f99a54cf`; exact source hashes are recorded in the following checkpoint note when present. Only the loader configuration and this handoff entry belong to this engine checkpoint. Concurrent Fog/shadow/rendering changes in the shared working tree remain separate.
- Verification used the exported engine plus current General.cfg resource: default loader suffix checks passed; actual OpenGL4.3 fixture compiled Lighting/PBRLighting/Unshaded template pairs, rendered geometry at GLSL150 and triangle tessellation at GLSL400, and linked all empty scaffolds. SDK tools/tests/ShaderTemplate{Smoke,NativeCheck}.java are durable checks; evidence SDK build/shader-template-check. No SDK build, engine export, project-asset rewrite or push was performed. Wider editor behavior and tested limitations are recorded in the SDK handoff.

## 2026-11-29 desktop volumetric fog

- Source pair is engine `9bf48a434` and SDK `87f954096` plus their paired volumetric-fog working-tree changes. WorldSettings defaults off. The main viewport adds no fog passes, targets, bindings or surface variants when the setting is off. WorldSettingsRuntime handles game scenes and the SDK binds the selected scene settings to its own preview viewport.
- OpenGL 4.3 froxel injection uses global height fog, indexed Box and Ellipsoid volumes and per-tile local lights/volumes. A bounded XY grid, 48 depth slices, half-float history, temporal reprojection and column integration are shared across Forward and all deferred modes. Each directional, point or spot light can request its own managed geometric shadow. Empty enabled scenes bypass fog work. The regular shadow system sets map validity, coverage and budget. Standard transparent PBR, single-pass Phong and Unshaded consume the same integrated volume at their own depth.
- Java 11 target compilation, two catalog tests, GLSL validation and RTX 5080 native checks passed. Four paths restored exactly the same off pixels after being enabled. RGBA16F off/on/off and 18 transparent material/blend/target combinations also restored byte-exact output. Separate pre-change and current off JVM runs measured the same GPU median, 0.208–0.209 ms. Small 8-bit readback differences across processes also reproduce pre-change to pre-change. At 1600×900, Forward fog added 0.052–0.053 ms GPU and 0.08–0.16 ms CPU submission with a texture scene target. The redirected default output added 0.081–0.083 ms GPU and 0.87–1.31 ms CPU submission. Logs are in ignored build/volumetric-fog-check and build/volumetric-fog-pipeline-check. These tests exclude Windows presentation and do not establish a production scene budget.
- The current feature is single scattering with geometric occlusion. Further work includes medium self-shadowing, indirect-volume lighting and support for more custom transparent techniques. Native default framebuffers with direct MSAA and no sampleable scene output retain the previous path. Illustrated reference and source map in docs/VOLUMETRIC_FOG.md. SDK build and deployment remain user-owned.

## 2026-11-29 SDR dithering and exposure transition reminder

- User confirms enabling SDR output dithering while HDR display output is disabled alleviates ring-like banding/uneven transitions observed with automatic exposure. Added the usage note to RENDERING_QUALITY_ROADMAP.md, including SDK Post processing -> Game display output = SDR and SDR output dithering enabled.
- On future exposure, shadow-gradient, ring-banding or SDR/HDR-off presentation investigations, proactively remind the user of this setting and check its current state. This records user-observed mitigation; scene coverage and improvement magnitude remain unmeasured. Documentation only.
## 2026-11-29 SkyDiffuseGI switch semantics reminder

- User reports baked, active SkyDiffuseGI remains after adding Sky and disabling EnvironmentLight. User also asks whether disabling Diffuse Enable alone should disable that contribution, and explicitly defers investigation. Registered both the observation and unresolved question in RENDERING_QUALITY_ROADMAP.md under SkyDiffuseGI / EnvironmentLight switch semantics.
- On resuming Sky, EnvironmentLight, Diffuse Enable or sky/GI switching work, remind the user to trace live sky, total baked irradiance and separated sky visibility across Probe and static Lightmap receivers, then establish intended switch behavior. Documentation only; no runtime verification, code changes or builds for this entry.
## 2026-11-29 probe environment specular control and stable solar discs

- Compatible implementation pair: engine `1b3148a1bf788f5adc029fe3b581b1f61bd0e620` and SDK `2a8ef73132c2be771b09fb9964d65877954f60a4`. Later documentation-only commits may follow. Matching engine export and SDK/project-library rebuilds remain user-owned; installed binaries were not replaced and no push was performed.
- New sky creation uses EnvironmentLight intensity 1.0 for SolidColor, Procedural and PhysicalAtmosphere, and 0.65 for Texture (HDRI, Cubemap and SixFaces). Old texture SkyFactory overloads use 0.65 too. The standalone EnvironmentLight default is 1.0. Existing serialized intensities and historical omitted-field unit intensity are preserved; later sky-mode changes do not reset authored intensity. SkyControlTest covers source-specific creation and preservation.
- GiProbeVolume exposes finite nonnegative `EnvironmentSpecularIntensity`, default 0.05, serialized as `giEnvironmentSpecularIntensity`. It multiplies only distant EnvironmentLight specular where usable GI contributes. Environment diffuse, Probe GI diffuse, direct/emissive lighting and local reflection contributions are independent. One restores the original environment specular at the same EnvironmentLight intensity; zero removes only the covered sky-specular share. This is a runtime receiver setting, not bake input, and does not require rebaking. Adaptive children inherit their root's setting.
- Scene services publish the value through the existing streamer/probe-set lifecycle. The internal `GI_ENVIRONMENT_SPECULAR` variant is selected automatically without editing authored materials. `g_GiEnvironmentSpecularCommon` carries the ordinary one-volume/equal-value case; heterogeneous sets use four global vec4 uniforms matching the existing sixteen root slots. The all-one set omits the macro and new uniform uploads. No texture, buffer, GBuffer attachment, receiver-format packing or extra irradiance/distance probe lookup is introduced. Half-resolution heterogeneous selection reads existing volume descriptors only after usable GI support; the common-value path needs no descriptor selection.
- Local-reflection geometries retain their pre-existing deferred eligibility: those receivers already evaluate GI with the surface, so their separate sky contribution is scaled without scaling local reflections. This is not a new Forward pipeline fallback or a new GBuffer probe query. Private GI/reflection capture transport excludes the receiver gain. Unsupported custom material definitions retain their original path unless they opt into the internal standard material shader contract.
- The solar flicker report was inspected by decoding the supplied 4.16-second video. Adjacent frames show a pulsing Bloom halo around a persistent central bright sample. The analytic solar edge used a cancellation-prone dot/cos comparison with no pixel coverage filter, then clamped HDR after applying coverage. Both analytic and physical shaders now share chord-distance/fwidth edge coverage and cap the solar radiance before coverage. The stable physical solid-angle expression avoids another small-angle cancellation. Derivatives are guarded on GL ES 2; mobile device behavior remains unverified. No sky texture, buffer or pass was added. Average solar energy decreases roughly 9-10% from the corrected clipping order, so old solar brightness equality is not claimed.
- Native fixed-sun tests rotate the camera through 97 pixel phases at 1280x720/FOV45 and weight energy by pixel solid angle. Physical solar-energy range changes from 8.0971% to 0.8974% without Bloom and 9.1073% to 2.1099% with CinematicBloom. Procedural changes from 9.5848% to 0.8966% and 10.8216% to 2.3689%. All four new regression assertions pass. Runnable `jme3test.environment.TestSkySunStability` / `:jme3-examples:skySunStabilitySmoke` documents requirements and `--record-only` for an old-implementation reference. Evidence: `build/sun-flicker-check/{sun-stability-summary.json,verified-*.log}` and matching `sun.csv` files. These are stability measurements, not a Windows FPS benchmark.
- SDK GI Volume Properties adds EnvironmentLight specular GI intensity using its existing queued scene-property/dirty/undo workflow. Targeted Java 11 compilation and clean isolated native AWT checks pass 0.05/0.25/1/1.5, default restore, invalid input rejection before queueing, read-only, baked-data identity, J3O/reopen and all sky creation defaults. Evidence: sibling SDK `build/gi-environment-specular-ui-check/{compile.log,native.log}`. The user owns matching engine export and SDK/project-library rebuilds; no SDK build/export/install/launch or push was performed.
- Java 11 compilation and 21 CPU tests pass (8 new methods plus 13 existing checks). The real Technique test verifies automatic macro selection, all-one restoration of generated define source/hash and existing define IDs, and absence of authored GiEnvironmentSpecular MatParams. Global uniform repeated-value uploads are skipped; changing the gain uploads zero texture bytes and preserves baked data. Native PBR tests pass 126 cases times five gain stages across all four rendering paths, full/half GI, static/lightmapped/fallback receivers, actual partial local-reflection coverage, heterogeneous-volume interiors, diffuse/direct/emission preservation and coexistence with GI specular occlusion. All one-to-one restored RGBA files are byte-identical. Twelve targeted Forward/Deferred full/half cases also match the pre-feature HEAD shader-resource baseline at gain one, totaling 196,608 RGBA float channels. Enabled-path differences outside GI can include existing GBuffer quantization; bit identity is claimed for restoration/reference-one, not every enabled cross-path pixel. Evidence: `build/{gi-env-spec-check,gi-env-native-check}`.
- Performance is a 1920x1080 synthetic receiver benchmark, not actual TestScene2/window FPS. Each 1/.05/.05/1 block has 600 warm frames and 120 measured GPU timestamp/CPU submission samples (240 samples per gain). Mean block GPU medians, one -> .05: Forward 0.949144 -> 0.981408 ms (+0.032264); TiledDeferredGPU full 1.381968 -> 1.443904 (+0.061936); half 0.790536 -> 0.838144 (+0.047608). Pass/target counts remain 17/0, 22/1 and 25/4 respectively. A justified control warming each variant for 5000 initial frames repeats the full-GI GPU delta at +0.061912 ms. CPU submission block-median averages are 0.190975 -> 0.226650 ms, but matched-pair deltas range -0.00705 to +0.07840 ms; a precise causal CPU cost is unresolved at that noise level. Thread CPU per-frame medians quantize to zero on Windows and are not evidence of zero CPU work. Shader compilation, switching, readback and presentation are excluded. Do not turn these figures into a guaranteed actual-scene FPS loss. Full CSV/logs and `summary.json` retain all blocks, including the noisy initial CPU run.
- Runnable `jme3test.light.TestGiEnvironmentSpecular` / `:jme3-examples:giEnvironmentSpecularSmoke` documents automatic application setup, low-level diagnostic bindings, correctness, reference capture and performance commands. Homogeneous/default gains use actual GI support without descriptor selection. For heterogeneous half-resolution gains the existing descriptors reconstruct region weights without repeating probe validity/visibility sampling; transitions with unusable primary probes/coarse fallback can differ from full-resolution per-probe selection and are outside the validated interior cases. No extra probe queries were added to hide that limitation.
- Both implementations are committed locally; later documentation-only commits may follow. Performance follows roadmap P0: separate CPU submission, GPU rendering and Windows presentation. Existing ShaderNode, collision, FBX, material-multipass and other handoff changes remain outside this work.

## 2026-11-29 final first-edit and save implementation checkpoint

- Compatible implementations: engine `b23e9eaf4c63d420c1ee009defd71c64af03c834` (including static-GI fix `168b0d9ca`) and SDK `d123a09a65490c05047d13b53e3222c1626e0078`. Later handoff-only commits may follow. Both source sets are required for the measured first-edit and save improvements; export the engine before the user rebuilds the SDK. No SDK build/export/install/launch or push was performed by the agent.
- Final read-only actual saveAsset after adding/moving Box and Quad is 479-535 ms in the workspace-copy/JFR fixture, versus 701-750 ms before the array writer change. Source TestScene2 and texture-registry hashes are unchanged. Disk-specific E: latency remains separate. The entries below distinguish rendering, encoding, UI discovery and BVH ownership changes and record their regression coverage.

## 2026-11-29 large-array scene save throughput

- JFR on actual SDK saveAsset after adding/moving Box and Quad identified BinaryOutputCapsule integer-array writes and ByteArrayOutputStream growth/allocation as a CPU hotspot. Integer and float arrays now use a lazily sized, reusable per-capsule chunk of at most 8 KiB, released at finish. Integer size prefixes and -1/-2 sentinels, big-endian array floats, canonical NaNs, null/empty/nested arrays and existing alias/layout rules are preserved. Scalar and NIO writers, physics and J3O format are unchanged.
- Six targeted compatibility methods pass, covering random values, integer boundaries, chunk edges, float raw NaN/Inf/signed-zero inputs, unchanged input arrays, nested/null payloads, importer roundtrips and the prior NIO position tests. A fixed-Minie actual TestScene2 instance was exported 28 times by isolated legacy/candidate binary-package loaders; all outputs are 77,816,193 bytes with SHA-256 6be95a9fe1fe9f93cf582a7d42daabb4336756f0038a401d32e95d1f87caf853. Balanced ABBA, 12 measured exports per implementation: median 445.386 to 229.478 ms, mean 446.241 to 237.282 ms. Per-export Java allocation median falls from 643,147,976 to 555,136,648 bytes. This measures serialization, not end-to-end disk or presentation latency.
- Evidence is in ignored build/binary-array-save-check/{bench.log,classes,candidate-classes}; the new tracked BinaryOutputCapsuleArrayEncodingTest is the portable encoding regression. Source TestScene2 is unchanged. Combine this engine source with SDK d123a09a6, which provides primitive material discovery, DDS batch checks and the required BVH-owner fix. The prior static-GI shader fix is engine 168b0d9ca and is included in this checkpoint. Final implementation pairing follows in documentation. No SDK build/export/install/launch or push was performed; the user builds matching binaries.

- Final actual SDK saveAsset checks with the new array writer and matching SDK fixes take 479-535 ms after adding/moving Box and Quad, versus 701-750 ms with the previous writer in the same workspace fixture. The first direct snapshot is 741 ms and subsequent snapshots are 539-540 ms. Source and registry hashes remain unchanged; these JFR-instrumented workspace-copy figures exclude E: write speed and are not a zero-latency guarantee. See sibling SDK build/scene-edit-stall/run-array-fixed.log.

## 2026-11-29 first Spawn and transform GI shader stalls

- The current TestScene2 uses static textured receivers with resident lightmaps. New bare PBR primitives require a different shader, and moving a baked receiver invalidates only its matching lightmap, selecting another variant. The old variants still compiled the complete live Probe GI sampler even though ordinary static receivers never execute that branch. No normal authoring edit triggers a whole-scene GI/SDF/card rebake. This explains why the first edit can stall and a saved/reopened scene can have the variant ready during opening.
- Material now passes resolved Geometry mobility to shader selection. TechniqueDef caches a derived shader with internal GI_STATIC_RECEIVER, retaining cached lightmap evaluation while excluding unreachable live sampling for ordinary static receivers. Original mapped define IDs, material contents, sort and GPU Scene batch keys remain unchanged. Dynamic receivers, previous-bounce captures, ambiguous null capture overrides, custom logic/subclasses and custom TechniqueDef subclasses retain their original shader. Old/custom sources without the guarded helper fall back unchanged. Source, prologue, language, stage and binding changes invalidate the derived cache; native context resets remain independent. This supersedes the earlier unresolved static-receiver link diagnosis, not all possible first-use shader compilation.
- Material.preload now applies world then forced overrides to both selection and parameter upload, with normal material-uniform reset. Capture prewarming therefore matches its draw, and removing temporary capture overrides restores ordinary selection. Owning render-thread/context requirements and a Chinese capture/restoration example are in its Javadoc. There is no new user setting, material mutation or GI sampling algorithm.
- Targeted Java 11 compilation and 18 focused JUnit cases pass, including actual Material.render custom-uniform preservation, shared static/dynamic materials, override precedence, preload restoration, unchanged sort/defines, old-source fallback, hot reload and context reset. Native TestScene2 original/candidate captures match all eight TAA phases byte for byte for both Dynamic and restored Static. Nine capture-policy comparisons and mixed cached-static/live-dynamic/unbaked-static shared-material scenes across Forward, Deferred and both tiled paths also match RGBA32F bytes exactly. PBR/Phong TestGiMultipleBounces, 16 region combinations and TestGiBrickStreaming pass; the missing-brick negative case intentionally logs a missing asset and the existing test emits direct-buffer cleanup warnings without assertion failures.
- Current-engine static program preparation drops from 7.85-8.06 seconds each to 90-354 ms; one multi-program static restoration phase drops from 42.0 to 3.46 seconds. Balanced same-context six ABBA groups, 3600 GPU samples per variant, show generic/specialized GPU median 0.973664/0.863680 ms and P95 1.286016/1.268480 ms. CPU submission medians are 3.3526/3.3623 ms. The earlier cross-process small static difference was not reproducible in the controlled run. Timing separates submission, GPU rendering and Windows presentation per roadmap P0; it does not promise an FPS increase in every scene.
- Evidence: ignored build/scene2-save-bench/{static-gi-test.log,balanced.log,pixels-static-specialization.log,capture-*.log,paths-*.log,bounces-*-candidate.log,regions-candidate.log,bricks-candidate.log}. Original TestScene2 SHA-256 remains 7be4569ec45870c3ae8218ee136f2b12023c62df51a203fb12213f3baa1c61b3. Bases are engine ab961686c and SDK 4960d15e4 plus these edits; final paired implementation revisions follow. SDK builds/exports/installation remain user-owned. Preserve unrelated handoff, roadmap, FBX, ShaderNode and physics-editor work.

## 2026-11-29 scene save and Reflection Probe stall investigation

- Compatible scoped implementation revisions: engine `06c90d298bd440b643281f850829f58cecfb0c1f` and SDK `69d4f42b3ec2af6f0b1a91a3c3d116276abf9e5b`. Later handoff-only commits may follow. The validations below cover the modified sources in isolation; SDK rebuild/export and installed-editor acceptance remain user-owned.
- BinaryOutputCapsule now copies ByteBuffer payloads in bulk rather than writing one byte at a time. Heap array offsets, direct/read-only buffers, indices 0..limit, caller position/mark/order, null encoding and the J3O binary format are preserved. Thirty buffer cases plus null and save/load roundtrip pass under isolated Java 11 compilation. Six baseline/candidate TestScene2 exports have identical SHA-256 `1818631197F1342672F7E3F36B7CAFD0985319CE31678F142555B5A0603D3AC1`; the gain is modest and does not explain a 5-15 second save wait.
- Read-only native SceneApplication/GiPreview diagnostics on the current 77,678,738-byte TestScene2 show serialization at 0.44-0.61 seconds after rendering and small Geometry/103-Geometry parent translation/scale edits. Editor collision flush takes 0.05-0.16 ms in this fixture; no inflated GI runtime save graph was observed. Separate temporary project-build copies on E: take 0.51-1.10 seconds to write/replace. Original scene SHA-256 stays `7be4569ec45870c3ae8218ee136f2b12023c62df51a203fb12213f3baa1c61b3`. These are isolated phase measurements, not an installed SDK end-to-end Ctrl+S reproduction.
- Reflection Probe insertion reproduces a separate long pause: 256-face capture costs 0.58-0.82 seconds on the render thread and prefilter workers complete after about 2.5-3.2 seconds. New GI_PROBES + NB_PROBES=1/2 PBR alpha/opaque programs each take about 7.7-8.0 seconds in NVIDIA shader linking, versus about 0.15 seconds without live GI. GL/JFR traces locate glLinkProgram, not a per-material parameter rewrite. Progress completion precedes first-use shader work. Static receivers still compile the live GI branch because their selection is a runtime uniform. First-use submission/linking is measured separately from GPU draw and Windows presentation per roadmap P0.
- No GI sampling, reflection blending, probe capture algorithm, physics control, shader cache key or scene asset was changed by this investigation. Dynamic loop-bound prototypes regress linking to 11-14 seconds and were rejected. A static-only diagnostic branch links in 0.15 seconds but cannot be shipped without correct Geometry/capture variant routing; it is not an implemented feature. Evidence is under ignored `build/scene2-save-bench` and `build/binary-buffer-save-check`.
- Additional compiler-hint diagnostics were rejected: NVIDIA unroll-none reduces cold linking/warm-up, and matched eight-phase TAA RGBA32F captures of actual static/dynamic TestScene2 are byte-identical, but dynamic steady GPU mean rises from 1.316 to 1.406 ms (about 6.9%; 40 samples). Static first-run mean is 3.056 versus 3.068 ms. Inline-none fails NVIDIA linking, and the binary-retrievable hint does not help. These are diagnostics only; no compiler pragma was added to production shaders. See `pixels-*-{static,dynamic}.log` and `link-hints*.log` in the same ignored directory.
- Compatible source bases: engine ab93b0b31 and SDK 0dff6f989 plus this scoped engine change and sibling save-progress/thumbnail-worker changes. Unrelated sky, ShaderNode, FBX, collision and handoff working-tree edits are preserved. No SDK build/export/install/launch or push; the user owns updated binaries.

## 2026-11-29 independent Sky and EnvironmentLight

- Compatible implementation pair: engine `cf8839a0be60d22a1c1071b743f3e30d257abb09` and SDK `d4f8f118a9e448ec4b619ca6a3f8649c522e4510`. Later handoff-only checkpoints may follow. The user owns matching engine export and SDK/project-library rebuilds; installed binaries were not replaced and no push was performed.
- Compatible implementation pair: engine `cf8839a0be60d22a1c1071b743f3e30d257abb09` and SDK `d4f8f118a9e448ec4b619ca6a3f8649c522e4510`. Later handoff-only checkpoints may follow. The user owns matching engine export and SDK/project-library rebuilds; installed binaries were not replaced and no push was performed.
- Sky now supports SolidColor, Texture (HDRI, Cubemap or six independent faces), Procedural (Preetham/Three.js) and PhysicalAtmosphere (Hillaire-inspired spherical transport with multiple-scattering closure). New `SkyFactory.createSky(assetManager, SkySettings)` creates a paired EnvironmentLight; the boolean overload can create a display-only sky. Old texture overloads and old SkyLight/SkyLightControl class names remain supported. New light intensity remains 0.05; historical missing intensity still reads as one. Existing captured maps and GI/lightmap receiver shader math are retained.
- EnvironmentLight independently selects Off, FollowSky or Custom. Source changes trigger automatic SH/specular capture through its control after ordinary J3O attachment. Off retains the component and base Enabled state. GI and local reflection captures use the selected environment through private viewport backgrounds, never temporarily mutate the main scene, and never silently use an incomplete custom source. A world containing only a new display-only Sky contributes no implicit environment; the isolated sky Geometry used internally for IBL remains a valid source. New configured sources must be ready before GI baking; an unprepared physical source is rejected rather than publishing analytic fallback pixels.
- Sun binding defaults to Automatic (first enabled inherited DirectionalLight), with explicit same-scope reference and Manual alternatives. Rotation changes the sun; Mobility.Static does not freeze sky authoring. Custom sources resolve their owner's light scope too. Sky does not create or change directional lights. The current atmosphere does not add clouds, geometry-shadowed volumetric scattering or a new dynamic GI solution.
- Hillaire optical Transmittance and Multiple Scattering tables use the same cancellable CPU generator for runtime and SDK SkyLutTool; runtime generation is asynchronous and the visible background uses analytic fallback while pending. SkyLutTool exports matching `.sky-lut.j3o` and `.sky-settings.j3o`. Density/scattering/absorption/planet changes invalidate optical data; solar direction and observer changes do not. SkyView and RGB aerial scattering/transmittance atlases are updated by declared FrameGraph passes for the current source/camera. Private environment captures have no AP volumes or AP composite.
- Physical mode requires GL3 plus filtered half-float render targets; low capability devices can select Procedural, which uses the ordinary Sky bucket with no LUT passes. Legacy, solid, texture and analytic skies allocate no physical GPU tables. Physical GPU state and composition scratch targets are released on mode/view removal; at most four completed optical CPU payloads remain cached so later private GI/reflection captures can reuse them. Closing the manager clears the cache. No GBuffer attachment, GI/lightmap sampler or receiver traversal was added. Physical AP adds its own sampled color/depth resolve and composition; a default-framebuffer view uses a physical-only intermediate. Main-viewport GUI is composed after AP; the normal separate GUI viewport remains independent.
- RenderManager owns physical viewport state, discovers SkyControl through existing control traversal and schedules LUT work in the viewport FrameGraph. Environment source warm-up restores the main view's framebuffer rectangle. New `releaseCaptureResources` releases private-view sky, shadows, pipeline and graph ownership; reusable GI captures retain their pipeline until close. Capture intensity is applied once: GI scales only sky pixels, local reflections scale their private background. Six-face wrappers and sRGB capture copies are disposed without disposing source textures.
- Runnable examples: `jme3test.environment.TestSkyModels` / `:jme3-examples:skyModelsSmoke` (1/2/3/4 modes, arrows sun, M binding, `--path` selects each rendering path); `TestEnvironmentSourceCapture` / `environmentSourceCaptureSmoke` (1/2/3 environment source, F1/F2 Forward/Deferred). Class Javadoc contains capability requirements, Chinese setup steps and raw-output verification commands. Third-party MIT notices and pinned source references are in `Common` sky resources and `licenses/sky-atmosphere.txt`.
- Validation: stable isolated Java 11 compilation of changed engine sources and 53 JUnit Platform cases pass, including true pre-migration J3O fixtures, cloning/sun scope, table transport and capture source policies. Native RTX 5080 tests pass all four rendering paths, nine source/sun/restoration stages; both in-path pure-color restorations are byte-identical. Cross-path maximum linear RGB difference is approximately 0.000333, not bit identity. Native environment capture tests pass Custom red / Follow blue / Off across Forward and Deferred, Generic and EnvironmentCamera captures, GI probe values, and delayed physical captures after warm-up resources have been pruned. The visible blue background remains independent; warm-up does not clip the main view to 8x8. Final capture smoke uses the same clean compilation snapshot, including invalid-layout guards. Logs and raw outputs: `build/{sky-model-check,sky-system-check}`.
- SDK source adds the four-mode Sky wizard, six face properties, EnvironmentLight source selection, identity-based sun picker, paired delete/undo and SkyLutTool. Targeted SDK compilation, action/service registration, actual EDT properties/export and isolated native AWT pairing tests pass. SDK export/build/package/install/launch remain user-owned and were not performed. Existing SDK Lemur/dual-GUI, scene Agent and material multipass backlog items remain unimplemented. Mobile/GLES and other desktop GPUs are not device-tested; physical performance has not been benchmarked. Follow roadmap P0 and separate CPU submission, GPU rendering and Windows presentation when measuring it.
- Strict old/new compatibility uses one Java 11 fixture compiled against old APIs only, fixed HDR texture, neutral PBR and RGBA32F output without FPP/temporal state. Forward and Deferred each match the prebuilt old engine byte for byte, with unchanged FrameGraph names, captured SH and prefiltered map payloads. New physical-sky-to-original-legacy-object restoration also matches exactly. These are small correctness fixtures, not presentation/FPS benchmarks or claims about every old scene. Evidence: `build/sky-legacy-check`.
- Known scope: environment SH/specular recapture remains synchronous on source changes, as on the legacy path; it is not automatically time-sliced. Continuous day/night capture budgets, transparent volumetric transport, geometry shadows in the atmosphere and direct-light atmospheric attenuation integration are not included. On unsupported hardware the visible physical sky falls back to the analytic background; choose Procedural explicitly for environment capture on those targets. Implementation revision pairing is recorded after the related source commits. No original project scene, installed SDK or deployed engine library was modified; no push has been performed. Preserve concurrent collision/serialization, ShaderNode and material-multipass documentation changes.

## 2026-11-29 SDK compound collision reload fix

- SDK source now patches Minie 9.0.3 compound read scaling and stale mesh BVH wrappers. See sibling SDK DEV_HANDOFF.md and patches/minie/README.md. Isolated Windows native 19-case repeated-J3O regression passes, and original Minie reproduces the mass-0 thin-box failure. Existing malformed shapes require Rebuild with the patched SDK.
- Engine ab93b0b31 / SDK 0dff6f989 plus current working trees. Engine runtime source unchanged. SDK/project dependency packaging is wired in source and was not executed, per user build ownership. Original project assets untouched.
## 2026-11-28 declarative material multipass discussion archive

- User requested a verbatim archive from the selected complete assistant design reply through the archive request. Root `multpass.md` contains the six visible user/assistant messages, including original spelling, Markdown, code, tables and links; message labels and scope metadata are archival additions. Internal/tool/subagent messages are outside the transcript.
- Added the unimplemented J3MD RenderPasses / SDK ShaderNode work to `RENDERING_QUALITY_ROADMAP.md`. The proposal uses shared-Geometry draw records, stage/queue-specific Technique mapping including multiple GBuffer techniques, scoped state/parameters, Repeat, existing light logic and backward compatibility. It does not create real scene-node/material copies or one FrameGraph node per shell. GBuffer layering is not automatic transparent lighting accumulation.
- When refreshing context/listing plans or resuming ShaderNode, material multipass, Fur/Shell or GBuffer work, remind the user of this backlog and link `multpass.md` before agreeing implementation scope. This is a documentation-only registration, not an implemented feature or timed notification. No engine/SDK runtime source, project asset or build was changed for this archive; preserve concurrent implementation work.

## 2026-11-28 deferred GI specular occlusion

- Compatible implementation pair: engine `f8a2c8fce4f75621468cc35d5b9a8a645dbb8b01` and SDK `0dff6f989eb8d049bc0f0de7f08c9c90fd42c093`. Documentation-only engine checkpoints may follow. Matching source is validated; the user owns engine export and SDK/project-library rebuilds. No SDK build/export or push was performed.
- The existing scene-owned `GI_SPECULAR_OCCLUSION` switch now supports standard PBR in Forward, Deferred, TiledDeferredCPU and TiledDeferredGPU. The SDK checkbox and roughness range are unchanged; ordinary J3O attachment applies them automatically. Defaults remain off and 0.1/0.3. No rebake, source-material edits or per-material setup is required. Capture policies remain independent and off by default. New source has not been exported into the installed SDK or game dependencies; the user owns those builds.
- No GPU buffer, texture, attachment, sampler or pass was added. Dynamic receivers keep their Probe GI lookup in the existing lighting/full-or-half-resolution path. Only the enabled PBR variant transports already evaluated environment specular through the existing GI receiver RGB, and reuses existing PBR gbuffer4 channels for diffuse AO and unfiltered roughness. The decoder reconstructs diffuse response from GBuffer values it already reads. Static/lightmapped receivers reuse the GI evaluation they already performed. No new Probe lookup is moved into GBuffer. Other shading models retain their layouts.
- Disabled variants retain the old lighting-cache indices, material-mapped define IDs, GBuffer sort hashes, batching rules and receiver layouts. New GBuffer mappings are appended, and saved tuning cannot create extra disabled shader variants. Advanced strength/luminance settings split deferred batches only when enabled and values differ; ordinary defaults keep the old batch count. Global forced material overrides retain the existing Forward fallback. First use may compile an enabled shader variant; warmed runtime measurements must exclude this compilation.
- Fixed an additional runtime routing bug: ViewPort `Inherit` previously failed the Forward-only path check even when the manager selected Forward. The hook now accepts ordinary shading and the native GBuffer technique while excluding forced capture techniques/materials. The actual unmodified Main initialization, executed through a build-only native-window wrapper, reports manager Forward / viewport Inherit. Do not describe the previous appearance difference as proof that every Java application defaults to Deferred. The separate generated-DDS fix below is retained.
- Targeted Java 11 compilation passes. Nine scene/routing tests, six deferred shader-cache/batch tests and three real PBR Technique tests pass. The final global-uniform implementation passes all 181 native cases in one run: Forward 37 and each deferred path 48. This covers full/half GI, sky/local reflections, static/live receivers, custom tuning, direct/emission preservation, AO=0.25 and no-GI fallbacks, with zero-tolerance old-OFF and restoration comparisons. All 181 ON raw images also remain byte-identical to the pre-optimization implementation. Attachment counts and framegraph pass lists remain unchanged. The final 144 enabled Deferred/Forward comparisons have maximum linear RGB error 0.00005075 and mean case MAE 0.000003664, within existing half-float GBuffer quantization. The AO cases agree within 0.0000000021 and do not multiply AO twice. Cross-path bit identity is not claimed.
- Read-only TestScene2 checks pass all 12 combinations of three deferred paths, Static/Dynamic receivers and full/half GI. New OFF and restored OFF match the old JAR byte for byte. Static retains 103 Lightmaps / 102 directional maps; Dynamic is an explicit in-memory coverage fixture, not an asset rewrite. GI is resident/published 9/9. Existing target counts are 12 for Static and Dynamic full, 15 for Dynamic half, unchanged by the option; dynamic half still executes half-resolution GI. No Forward fallback was used. Original scene SHA-256 remains `95290677568DB36260716AD54F491BA40D50200CF629CD7392192B00C2C64D21`.
- The roughness range is now `g_GiSpecularOcclusionRoughness`, a viewport global. Material reset previously cleared the `m_` value and caused repeated per-draw uploads. The new regression exercises the actual Material reset, unchanged-value upload bypass and updates on range changes; source MatParams and macro mappings remain unchanged. A legacy material explicitly storing the old range can still create an inactive CPU `m_` entry, but it has no GPU location. The normal WorldSettings workflow does not create it.
- Actual-scene ON comparisons use the same camera, DDS, EV4 and FPP. Static Deferred versus Forward has linear PRE RGB MAE 0.000002768, mean-luminance difference +0.01375%; POST MAE 0.000014147, mean-luminance difference +0.01662%. Residuals concentrate on existing leaf silhouettes, also present with OFF; whole-frame one-ULP equality is not claimed. POST TAA histories differ, so exact restoration assertions apply to PRE, not final temporal output. Independent 960x480 PNGs use only the standard sRGB transfer of linear POST. See `perf/{reference-compare.log,reference-error-locations.json,png}`.
- The real Main source was compiled unchanged into an ignored diagnostic directory and its actual initialization ran in a native Display window, with ordinary DesktopAssetManager and the real saved preferences. Logs confirm manager Forward / viewport Inherit, automatic OFF/ON draw policy, 103/102 maps, GI 9/9, gamma/shader sRGB enabled and World SDR/native HDR off. The final OFF desktop-client screenshot succeeds. Final ON drawing is confirmed, but its screenshot worker receives a zero-size client rectangle; a complete three-screenshot window smoke is not claimed. The earlier successful ON native screenshot remains from the pre-global-uniform implementation, whose ON raw results are byte-identical in all 181 final cases. See `main-window-native.log`, `main-window-native-first-incomplete.log` and `actual-main-window`; no original Main/asset or SDK binary was modified.
- Performance evidence is under `build/gi-specular-deferred-check/perf`. The first nine runs cover all three deferred paths, saved Static receivers, Dynamic half GI and old-OFF baselines at 2560x1232, with 600 samples per new mode and 1200 per old baseline. They precede the global-uniform optimization and remain archived with their executable snapshot in `optimization-before-code.zip`. Do not present those results as the final implementation or select only their negative deltas. Source audit confirms all six baseline Java classes have identical `javap -p -c` method code to pre-change HEAD, and the five relevant shader resources are identical or differ only in line endings.
- Final TiledDeferredGPU validation runs strict old-HEAD A -> final new -> strict old-HEAD B, each block with 2000 warm frames and 300 measured frames. Old processes are entirely OFF (1200 samples each); new has OFF/ON/ON/OFF (600 per mode). New GPU median/P95 is OFF 2.014976/2.878496 ms and ON 1.867968/2.566912 ms; CPU submission medians are 3.8246/3.0898 ms. All old/new OFF PRE data and restored OFF match exactly; final ON PRE also matches pre-optimization bytes exactly. Framegraph counts remain 71 passes, six GBuffer attachments and 12 allocated targets, with an unchanged pool. Draw/shader/texture/FBO statistics were disabled by StatsAppState, so their zero values are invalid and are not evidence of unchanged submissions. Window presentation is excluded per roadmap P0.
- The negative raw delta is not a speedup claim: even all-OFF old processes have nominal-middle versus outer GPU drifts -0.309728/-0.285952 ms and CPU drift up to 1.2101 ms. Matched-order control correction estimates GPU cost +0.138944 to +0.162720 ms, mean +0.150832 ms. At a hypothetical 145 FPS base this is about 2.86-3.34 FPS, not a measured window-FPS guarantee. The CPU corrected interval is -0.9404 to +0.4753 ms; its causality remains unresolved at that noise level. Disabled work retains the old shader path and falls within observed baseline variability. Old-A capture intervals show roughly 153-166 loop FPS, not a hidden 60 FPS cap. Keep the complete raw and corrected estimates in `strict-final-summary.json`, not just the favorable medians.
- Evidence: `build/gi-specular-deferred-check/{core-compile.log,global-range-unit.log,technique-unit.log,baseline-native.log,final-native.log,final-native-summary.json,final-results,technique-regression.log,ao-forward-deferred-comparison.json,scene-correctness-summary.json}` and `build/gi-specular-deferred-java-check/test.log`. The runnable `jme3test.light.TestGiSpecularOcclusion` documents P/H/O controls and legacy OFF recording/comparison, focused cases and raw result export. Performance/native-Main final results and compatible revision pair are recorded below when complete.

## 2026-11-28 automatic generated DDS selection in ordinary Java

- Compatible implementation pair: engine `0e2b3f9c4` and SDK `167a29219`. Documentation-only checkpoints may follow. Export the matching engine for both SDK runtime and project dependencies before the user's SDK rebuild; targeted compilation and isolated checks do not update installed binaries.
- DesktopAssetManager now defaults to read-only selection of SDK-generated BC3 DDS for ordinary 2D PNG/JPG/JPEG TextureKeys, including embedded material keys reached through loadModel. No NetBeans manager, per-material setup, J3O rewrite or GI rebake is required. Explicit DDS keys, custom TextureKey subclasses and non-2D resources retain their old path. Deploy the source images, generated outputs and `.jme-textures.properties` together. BC3 rendering support is required; other targets can disable this selection.
- `setUseGeneratedTextures(false)` clears the asset/registry caches and makes subsequent loads use source images; already attached materials remain unchanged until the application removes/reloads the scene. Re-enable and reload to restore DDS. Configure the manager before starting workers or while loading is idle. This is asset-load work only, with no render-loop traversal, buffers, shader samples or sampler additions. Registry parsing and source/output SHA validation are cached until clearCache; missing, stale, unsupported-profile and undecodable outputs fall back to source. Missing old aliases can still resolve the registered canonical source while selection is off.
- Mapping is bound to the locator that owns the source. File/Zip/Classpath resources are supported, and URL metadata keeps classpath resources from different JARs/directories from sharing a registry or output accidentally. AssetInfo.getSourceUrl defaults to null; UrlAssetInfo provides its URL without opening a new connection. Unused eagerly opened URL streams are closed. Paths cannot contain absolute prefixes or traversal components. Runtime lookup never generates or repairs files.
- SDK ProjectAssetManager now shares the parent preference, preserving its existing repair/alias behavior and same-value setter cache refresh. Its original-image preview cannot be remapped back to DDS by the parent. Use the matching source pair when the user exports the engine and rebuilds the SDK; no installed SDK module or game asset was replaced here. Preserve the unrelated in-progress ShaderNode work.
- Java 11 targeted compilation and all 16 GeneratedTextureMappingTest cases pass: real embedded-material J3O, logical keys/flags, off/on/off, explicit DDS, missing/stale/corrupt output, profiles/hashes/version, aliases, cache refresh, multi-root precedence, ZIP/classpath/JAR isolation and eager-stream closure. The SDK's targeted compilation and read-only real-project CPU check pass default/on/off/on, matching selected payloads, explicit DDS, same-value refresh and unchanged registry. Its broader conversion toolchain was not rerun.
- New runnable example `jme3test.asset.TestGeneratedTextureMapping` has O to select/reload and `:jme3-examples:generatedTextureMappingDemo` / `generatedTextureMappingSmoke` entry points. The actual OpenGL 3.3 native smoke passed default DDS -> source -> DDS, matching restored pixels, complete mip chains, logical-key preservation and unchanged already attached textures. See `build/runtime-generated-textures-check/{core-compile.log,test.log,example-native.log}` and SDK `build/runtime-texture-policy-check/run.log`.
- Read-only TestScene2 verification uses the ordinary DesktopAssetManager with no SDK/NetBeans modules. Default DDS selection reaches 311/312 texture slots, and the pre-FPP image again matches the SDK snapshot byte for byte (SHA-256 `61f0d57bbdc89174755d90a5d40537e7d97cdedee7b38fc633ee3fe3bdf5109b`). All matrix phases retain Static mobility, 103 Lightmaps, 102 directional companions, GI 9/9 and the enabled macro. The source scene/registry hashes remain unchanged. The fixed-exposure, same-camera SkyLight matrix shows source/DDS mean luminance differences of 3.78% with sky on and 3.88% with sky off; whole-frame difference MAE grows 6.85% with sky on, with stronger local high-light differences. Thus sky specular can expose local texture differences, but did not create the overall discrepancy. Sky off still includes local Probe reflections and is not a pure-diffuse reference. See `matrix-native.log`, `scene-sky-matrix` and `sky-matrix-comparison.log`. The restored scene has tiny sparse temporal/dynamic differences, so whole-scene restoration is not claimed byte-identical; the synthetic switching fixture restores exactly.

## 2026-11-28 TestScene2 SDK/game appearance audit

- Read-only diagnostics used the actual deployed SDK cluster engine/module JARs and the current `TestScene2.j3o`: 77,678,662 bytes, SHA-256 `95290677568DB36260716AD54F491BA40D50200CF629CD7392192B00C2C64D21`. The scene retains Static mobility, GI specular occlusion enabled, SkyLight intensity 0.05, 103 resident Lightmaps, 102 directional companions and nine resident/published GI pages. Ordinary Java attachment automatically applies the saved macro. This is not evidence of a lost WorldSettings flag or missing material setup.
- The game's actual saved preferences have gamma correction and shader sRGB output enabled, and request HDR. The scene explicitly selects SDR, which overrides the application request. The SDK and ordinary runtime restore identical effective settings for all nine post-processing filters, including Legacy automatic exposure. The scene's own CastAndReceive root also makes SDK/application parent-shadow defaults equivalent for all 106 geometries.
- An earlier build-only `SceneGameRuntimeCheck` visual export was unsuitable for SDK comparison: it disabled gamma correction and applied Reinhard plus approximate gamma after the saved FPP. That PNG does not represent the actual game's display. Corrected checks use gamma=true, the same 960x480 camera, linear RGBA16F targets, pre/post-FPP readback, stabilized EV 4, and the real SrgbPresentation shader for final PNG encoding. FPP-source readback before/after processing was also checked unchanged. The two captures initially differed by about 3.7% in mean linear scene luminance and 3.9% after FPP.
- The difference is texture payload selection: ProjectAssetManager chooses generated DXT5 DDS through `.jme-textures.properties`, while preserving PNG/JPG logical TextureKeys. Ordinary DesktopAssetManager loads those original PNG/JPG keys. CPU checks found 311 of 312 texture-parameter slots differed in format/mips/data, with identical logical keys, color spaces and samplers. Native state snapshots agree on camera matrices, viewport, TAA phase, GI parameters, shadows, shader resource hashes and anisotropy. DDS samples have complete 11-level mip chains; their single data buffer is not a single mip level.
- A build-only Java diagnostic using the same ProjectAssetManager/configurator and DDS selection reproduced the SDK's pre-FPP output byte for byte: both RGBA32F readback hashes are `61f0d57bbdc89174755d90a5d40537e7d97cdedee7b38fc633ee3fe3bdf5109b`, mean luminance 0.0025186246657793103. Final linear output RGB MAE is about 0.00000345; TAA history lengths differ (sample indices 72 and 80 with equal phase), so final display bit identity is not claimed. No light, exposure or GI intensity was tuned to match the frames.
- Current TestScene2 contains no AssetLinkNode and requests no external model during load. The Sponza node's `.gltf` name is only a name; its loaded embedded material references are PNG/JPG/HDR, with no DDS keys. SDK logical-key preview remapping dates to `ebf74c16c` (2026-11-16); `217d403bc` (2026-11-22) added direct DDS keys for FBX while retaining glTF logical keys, and `7fa7f2835` (2026-11-24) adds a direct-key export path. Engine DDS dispatch is unchanged by this GI work: explicit `.png.dds` keys still load DDS. The older 80,824,380-byte scene survives only as hash/log records, so its past texture references cannot be established. Do not claim that old Java loads always used PNG, or that a recent GI change broke DDS.
- Evidence is under `build/skylight-default-check`: corrected `sdk-runtime-auto`/`game-parity-auto`, matched-state `sdk-runtime-snapshot`/`game-parity-snapshot`, same-DDS `game-parity-generated-lookup`, raw state snapshots and pixel comparisons. A clean-exit repeat passed in `game-parity-generated-clean.log`, retaining the matching pre-FPP mean and saved settings. Final GPU sRGB PNG comparison gives 99.25868% exactly matching RGB pixels and 99.998698% within one 8-bit code per channel; see `png-parity-generated.log`. SDK CPU evidence is under `../jmesdk/build/post-restore-audit`. This audit changes no production asset-resolution policy, scene asset, material reference or installed SDK module. Runtime/SDK texture-policy consistency remains a separate issue; do not present the diagnostic NetBeans-dependent manager as the application fix. No SDK build/export/deployment was performed.

## 2026-11-28 scene roughness controls and lower new-SkyLight intensity

- Compatible implementation pair: engine `40a6d0a6d` and SDK `598173055`. Documentation-only checkpoints may follow. Targeted compilation and isolated tests cover this pair; exporting the engine and rebuilding the SDK remain user-owned.
- New `SkyLight` and `SkyLightControl` lights now start at intensity 0.05. The shared Light serialization fallback stays 1, so old omitted fields and explicitly saved intensities retain their previous value. `SkyLight.fromEnvironment` explicitly keeps unit intensity for existing studio/material preview conversion. Directional lights and reflection probes retain their defaults. The SDK property reads the engine value directly; its source usage comment now documents 0.05. No scene asset was rewritten and no capture or shader equation changed for this default.
- The user selected UE4-style roughness mixing rather than disabling specular on low-metallic or smooth surfaces. WorldSettings and ViewPort now store a validated perceptual-roughness start/end range, default 0.1/0.3, with `0 <= start < end <= 1`. Below start, reflections are retained; above end, the full existing diffuse-GI attenuation estimate applies, with smooth interpolation between them. Missing saved fields preserve the prior range. The feature remains opt-in and Forward-only; no metalness cut-off was added.
- The SDK's World Settings / GI streaming panel exposes both values next to GI specular occlusion. The controls follow checkbox enablement; Apply commits/validates both values before a single render-thread settings update. Invalid values show a panel error without enqueueing a scene mutation. Defaults, reopening, saving and ordinary Java J3O load/attachment use the same scene policy. Manual owners can call the matching ViewPort setter. No application-side material iteration is needed.
- Technique enables the existing roughness-uniform variant while the feature is active; SinglePassAndImageBasedLightingLogic binds the active viewport's two floats after material uniform processing. This overrides historical material range values without changing source MatParams, sort keys, revisions or GPU batches. The disabled helper is still compiled out. No GPU buffers, textures, samples or passes were added. Numeric tuning needs no rebake; first use can compile a new variant.
- Java 11 compilation passed. Eight SkyLight lifecycle/isolation unit tests verify new/control defaults, other lights, saved values including legacy unit defaults, and preview conversion. Quantitative sky examples explicitly select their unit-light reference instead of relying on the new default. Six scene-policy tests cover range persistence, clone isolation, defaults, nine invalid input pairs and atomic rejection, automatic application/detach, and scope restoration. All 32 native RGBA32F cases pass, including custom 0.4/0.8 boundaries and half-weight interpolation, viewport authority over old material values, exact off/on/off restoration and unchanged material parameter objects/counts. Evidence: `build/skylight-default-check/{compile.log,unit.log}` and `build/gi-specular-settings-check/{core-compile.log,unit.log,native.log}`.
- Targeted SDK compilation and the isolated AWT UI smoke passed custom 0.2/0.6 Apply/save/reopen, on/off round trips, defaults, invalid input rejection, scene close and GI-preview-disabled propagation. See `../jmesdk/build/gi-specular-settings-check/run.log`. No SDK build/export/deployment was performed; preserve the unrelated in-progress ShaderNode editor work and its handoff section.
- The range-uniform benchmark used the current 77,678,662-byte TestScene2 payload, SHA-256 `95290677568DB36260716AD54F491BA40D50200CF629CD7392192B00C2C64D21`, with saved SkyLight intensity 0.05. At 2560x1232, off/on/on/off blocks with 600 measured samples per mode gave GPU median/P95 off 7.241440/7.785792 ms and on 7.287680/7.813312 ms: +0.046240 ms (0.639%, about 0.88 ideal GPU-throughput FPS). Draw objects/shader switches/texture binds stayed 40/19/82, instances/batches 105/27, registration/build counts 1/27. All 12,615,680 float channels restored exactly. This is the prior in-memory Dynamic-receiver performance fixture, not a comparison of the user's Static Lightmap editor and game presentation. Windows presentation is excluded per P0. See `build/gi-specular-direction-check/range-perf-run.log`.

## 2026-11-28 PBR ShaderNode thumbnail compilation

- The SDK thumbnail error `Default.frag`, GLSL150, `C1503: undefined variable mat3_sub` came from an old implicit dependency in `PBR.glsllib`. The built-in PBRLighting ShaderNode imports Lighting and PBR libraries; its generated entry supplies texture aliases but not the GLSLCompat matrix helper. The compiler still checks the unused reflection helper in the direct-lighting node. The dependency predates the GI specular option and the intensity-default change.
- `renderProbe` now extracts the three matrix columns directly. This is equivalent to the compatibility helper and avoids importing a full entry-point compatibility layer into generated shaders. It adds no textures, passes or rendering features. `ProbeParallaxShaderTest` compiles and links the actual expanded ShaderNode fragment under GLSL150, with the option off and on. Current resources pass; the old resource reproduces the exact undefined-variable error. Existing parallax tests pass and all 12 legacy samples / 48 float channels remain bit-identical. Evidence: `build/pbr-node-compat-check/{compile.log,run.log,before.log,legacy-bits.log}`. No SDK build or deployment was performed; the user's next build needs the corrected engine resource.

## 2026-11-28 scene-owned GI specular macro switch

- Compatible implementation pair: engine `104007383` and SDK `495fadbf48c953a7a203a353a4806e731e2f6197`. Documentation-only checkpoints may follow. Matching source was verified through targeted compilation and isolated programs; the user owns the paired engine export and SDK rebuild.
- The material-only activation in the previous entry was incomplete for the intended SDK/J3O workflow. The option now follows the existing scene-setting flow: SDK GI streaming panel -> saved `WorldSettings.giSpecularOcclusionEnabled` -> automatic scene services / editor preview -> `ViewPort` policy -> `Technique` dynamic shader define. `GI_SPECULAR_OCCLUSION` remains the path-neutral macro; Forward PBR is the only implemented path in this phase. New and old scenes default off. Merely loading an asset has no rendering side effects; attaching it to a SimpleApplication with scene services enabled applies the selected World's policy on the next update.
- Application code no longer sets the material Boolean or visits receivers. `WorldSettings.setGiSpecularOcclusionEnabled` is the scene API; manual viewport owners can use the matching ViewPort setter. Technique selection writes only its temporary `dynamicDefines`, preserving source material parameters/revisions/sort keys, GPU Scene eligibility and resident batches. The prior three optional material tuning values remain advanced adjustments with the existing shader defaults. The scene/viewport policy is authoritative even if a material retained the earlier Boolean. No root overrides, new buffers, textures, samplers or passes are added.
- RenderManager scopes the policy to the viewport being drawn and restores it across nested rendering and exceptions. Default capture/GUI viewports cannot inherit the main viewport's choice. Forced capture techniques and Deferred paths retain their old response. Changing the active viewport policy resets its temporal history. Scene detach, disabled WorldSettings and disabling scene services restore off. Scene selection and membership use the existing cached catalog; toggling does not traverse materials or rescan unchanged scene trees.
- Previous switches do not all use macros: single-probe visibility and octahedral irradiance configure GI streaming/page metadata; GI data binding internally sets transient material textures/scalars automatically. Directional Lightmaps bind resident companions and select a macro from texture availability. Half-resolution GI configures ViewPort/pipeline policy. The new option uses the latter scene-level policy with direct render-time macro selection, rather than requiring application-side material edits.
- Targeted Java 11 compilation and five unit tests passed for missing-field default off, true/false J3O round trips and clone independence, saved scene attachment/priority/toggle/detach, service disable/re-enable, unchanged source material revisions/parameters and scene-scan count, plus nested capture/Deferred/forced-technique/exception scope restoration. The migrated runnable `TestGiSpecularOcclusion` uses WorldSettings in its primary usage and viewport ownership for its synthetic fixture. All 26 native RGBA32F cases passed, including the authoritative viewport policy over an old authored material Boolean. Logs: `build/gi-specular-world-check/{core-compile.log,example-test-compile.log,unit.log,native.log}`.
- SDK targeted compilation and the isolated real AWT `GiSpecularOcclusionUiSmoke` passed checkbox default off, Apply true/false, dirty state, J3O save/reopen, restoring defaults, scene close, and policy application even when GI preview is disabled. No authored material Boolean was written. SDK log: `../jmesdk/build/gi-specular-world-check/run.log`. No SDK build/export/install/launch or original project asset write was performed. Pending Lemur/dual-GUI and scene Agent plans remain outside this rendering-setting integration.
- Read-only TestScene2 WorldSettings off/on/off verification passed at the curtain and lower-corridor cameras with nine published/resident GI pages and fixed linear HDR output. Both restored frames match exactly, including the edges that differed with the previous per-material switch. Full GPU registrations remain 1, batch builds 27, GPU instances 105 and resident batches 27 throughout the sequence. Immediate scene-policy setters do not alter material revisions; persisted material values are unchanged and no source Boolean is inserted. Ordinary GI binding/restoration still advances revisions each frame independently of this policy, so a raw across-frame revision difference is not itself a material-mutation regression. The scene SHA-256 is unchanged. See `build/gi-specular-scene-check/{world.log,world/}`.
- The automatic WorldSettings performance check at 2560x1232 used four balanced off/on/on/off blocks, 240 warm-up and 300 measured frames per block (600 per mode), with original material objects throughout. GPU median/P95: off 6.376480/7.176768 ms, on 6.405376/7.279936 ms; enabled cost 0.028896 ms (0.453%), about 0.71 ideal GPU-throughput FPS at that baseline. Render-thread submission median/P95: off 1.5372/1.9225 ms, on 1.5202/1.9704 ms; no claimed CPU speedup. Submission counters match between modes (40 draw objects, 26 shader switches, 96 texture binds, 105 GPU instances, 27 batches). Off/restored captures are byte-identical across 12,615,680 float channels. This fixture retains the saved World's GI sampling policy and is not a direct timing comparison to the previous material-prototype fixture. Windows presentation remains excluded per roadmap P0. Evidence: `build/gi-specular-direction-check/world-perf-run.log`.

## 2026-11-28 optional GI-driven specular occlusion, Forward validation

- User authorized the sampling fixes and illumination-driven specular-occlusion prototype, with Forward validation first. The public material switch is `GiSpecularOcclusion`, mapped to `GI_SPECULAR_OCCLUSION`; neither name is tied to a render path. Deferred integration remains explicitly deferred until the user accepts the Forward result. Engine implementation `f81aa818f0ab0ef7666db2a0f37b5bd7bcfce02b` is based on `dacb5ef99` and remains source-compatible with SDK `dc294428b30d9ab68df55cfadb381d97b7ca1400`; no SDK source change or asset migration is required. SDK source advanced independently from `bf616f259` during this task. This is not a newly built/validated SDK binary pair: no SDK build/export/install was performed here.
- Both corrections in `PBR.glsllib` are opt-in: normalize the parallax direction before dominant-direction/horizon evaluation, and transform the receiver-minus-probe position into OBB local space for coverage. The disabled macro retains the previous code, including its sampling behavior. Native GLSL invariance checks cover scale, translation, rotated OBBs and horizon fade. With the macro absent, 12 samples / 48 float channels match the pre-change shader bit for bit; the old shader fails the enabled invariance controls.
- Forward PBR reuses its existing Probe or static Lightmap irradiance and coverage. Before material albedo/metallic/AO/exposure, it converts irradiance to unit-white Lambert response `E/pi`, includes the existing visible live-sky diffuse in separated/edge cases, and derives a scalar attenuation for local/sky environment specular. Total-mode sky replacement weight is not treated as sky visibility. Direct lighting, emission and diffuse GI are retained; existing specular AO is applied once. No extra texture sample, buffer, pass or rebake is introduced. The estimator is a low-frequency lighting heuristic, not a reflection-ray visibility test; sharp reflection content still needs appropriate local radiance and positional visibility.
- Effective shader defaults are strength 1, luminance threshold 0.125 and perceptual-roughness transition 0.1 to 0.3. Uncovered receivers and bake feedback bypass attenuation; smooth materials at or below 0.1 are not attenuated. Optional tuning parameters are `GiSpecularOcclusionStrength`, `GiSpecularOcclusionLuminance`, and `GiSpecularOcclusionRoughness`. Defaults live inside the enabled shader, so old serialized materials can enable the Boolean alone, while unconfigured materials acquire no extra per-draw parameters. Strength zero disables attenuation only; disabling/clearing the Boolean also restores the old sampling formulas.
- This initial implementation used material-owned parameters on the render thread and had no editor checkbox. Its activation API has been superseded by the scene/viewport macro switch above; applications should no longer traverse materials or set the Boolean. The prior warning remains relevant to unrelated overrides: a root `MatParamOverride` excludes affected geometry from GPU Scene even when its value is false. The runnable `jme3test.light.TestGiSpecularOcclusion` documents the current scene API and O/G/R controls. `:jme3-examples:giSpecularOcclusionSmoke` remains the native verification entry.
- The new mapped defines are appended after the existing Forward defines. Inserting them earlier shifted existing define IDs and changed `Technique.getSortId()` even while disabled, increasing texture rebinding without introducing any textures. The final layout preserves all 481 pre-existing mapped IDs across loaded techniques; six representative materials retain the old technique/material sort IDs and parameter counts after full clear. The final old/off/on benchmark has the same 40 draw objects, 26 shader switches, 91 texture binds, 105 GPU instances and 27 batches, with indirect drawing active. Evidence: `build/gi-specular-occlusion-check/material-sort.log`.
- Isolated Java 11 compilation and 25 RTX 5080 / OpenGL 4.3 RGBA32F smoke cases passed: total/separated sky, radiometric calibration, local/sky composition, albedo independence, direct/emission preservation, static and dynamic coverage, fallback, roughness/strength transitions, bake bypass, Deferred unchanged and Boolean-only defaults. Off/on/clear restores every controlled frame exactly and preserves original material parameter count/objects. The disabled effective vertex/fragment token streams match pre-change resources across 24 variants after engine import expansion and MSVC preprocessing. Gradle was not run because its wrapper lock was inaccessible; the checked examples/tests used isolated javac/java and bundled natives. The final verification run is uncapped with a 300-second watchdog; the earlier 120-second run timed out compiling its last new variant after 24 passing cases, with no pixel assertion failure. Evidence: `build/gi-specular-occlusion-check/{smoke-current-final.log,disabled-tokens.log}` and `build/gi-specular-direction-check/{guarded-run.log,disabled-head-comparison.log,disabled-head-tokens.log}`.
- Read-only TestScene2 diagnostics use the current 80,824,380-byte save, with SHA-256 `949A33883B146C42D357602FAC9900AD9E13D49972A926A599116A56AD908265`. Its saved SkyLight is disabled and its local probe is a small sphere at approximately (-1.458, 4.380, -0.942), not the large screenshot OBB. The comparison enables the saved sky in memory, retains the probe map/position, uses 106 Dynamic geometries, waits for nine published/resident GI pages and holds fixed linear HDR output without post-processing. Current ShadowUtil is compiled into the diagnostic classpath on both sides. Conventional Forward restores all three frames exactly. With GPU Scene, the initial disabled curtain frame matches the old engine byte for byte; on-state environment contribution falls about 57.3%, 62.5% and 98.0% for curtain, upper column and lower corridor respectively. These are scoped illumination changes, not proof of complete geometric occlusion.
- Final RTX 5080 / OpenGL 4.3 performance validation uses one context at 2560x1232, symmetric material construction, six balanced old/off/on/on/off/old blocks, 240 warm-up frames and 300 measured frames per block (600 samples per mode). GPU median/P95 in ms: old 5.545280/6.395008, off 5.547968/6.271808, on 5.573760/6.312192. Enabling adds 0.025792 ms (0.465%) over disabled, approximately 0.83 FPS at this ideal GPU-throughput baseline. Disabled differs from old by 0.002688 ms, within observed variation. Render-thread submission median/P95: old 1.5361/2.0674, off 1.5563/2.1234, on 1.4555/1.9304; do not infer a CPU speedup from these JIT/driver variations. Old and disabled/restored captures match byte for byte across 12,615,680 float channels. See `build/gi-specular-direction-check/perf-final-sort.log`. This excludes Windows presentation per the roadmap P0 contract and excludes first-use shader compilation; it is not a promise of the same FPS delta on other hardware or live editor workloads. Normal rendering adds zero buffers, textures, texture samples or passes; diagnostic RGBA32F targets and readback buffers belong only to the test harnesses.
- The previous per-material prototype exposed a GPU Scene material re-registration reproducibility caveat: the final preserved-define-ID curtain off/on/clear sequence differs at 12 of 460,800 facade-edge pixels above 1e-6, with mean maximum-channel difference 1.74e-6. Before preserving define IDs, the toggle and a feature-off no-op parameter mutation both differed at 10 edge pixels; a full pipeline rebuild did not cure that difference. Upper-column/lower off/on/clear frames restored exactly, while comparison to a separate old-engine run after prior material updates differed at 8/3 edge pixels. No residual GI shader state was found; do not claim all GPU Scene toggles are bit-exact or describe the sparse edge difference as a changed floor shadow footprint. These are historical per-material results; the scene-owned macro switch above avoids re-registration and restores both tested real-scene frames exactly. Native captures/logs and controls, including `sort-preserved.log`, are under `build/gi-specular-scene-check`.

## 2026-11-28 directional shadow contact loss while rotating the camera

- Engine baseline `5aebfee85` with SDK `bf616f259`. TestScene7's video keeps 19 shadow casters while visible receivers change from 19 to 18. The unequal-count branch padded an already projected caster depth by 2, scaling the padding with shadow distance. At distance 200, the first cascade's world depth span jumped from 14.424 to 814.424. The configured normalized bias 0.001 then represented 0.814 world units, exceeding the 0.794-high slats and detaching their shadows.
- Orthographic depth padding now converts the existing 2 light-view units through the projection Z scale. The same camera's depth span becomes 18.424 and its bias is 0.0184 world units. Scene shadow preferences, caster selection, perspective padding and the equal-count path retain their prior behavior. This applies to the shared directional shadow fitting utility.
- Targeted Java 11 compilation and two ShadowUtil JUnit tests passed. The old unequal-count path fails the shadow-distance invariance test. Native OpenGL 4.3 read-only TestScene7 captures reproduce the video. Across 41 yaw poses, four visible floor contact points lose shadow in 28 poses before the fix and remain shadowed in all 41 after. The originally correct camera image is byte-identical. Ordinary and indirect caster submission agree. Existing TestManagedShadows passes Forward, Deferred and both tiled paths, PBR/Phong, shadow toggles, strength and indirect/conventional submission. Managed and legacy software/hardware shadow filtering checks also passed. Logs and captures are under ignored `build/shadow-disappear-check`.
- TestScene7's source SHA-256 remains `D459010FE6EFD6A8CE7D2CF934375598CF23B8D6FB396C8B94FB494EAF9DB9CB`. No SDK build or deployment. Export the corrected engine for the SDK and game libraries when updating binaries.

## 2026-11-28 Reflection Probe screenshot follow-up (diagnosis only)

- Source audit at engine `5aebfee85` and SDK `bf616f259`; this is not a newly validated runtime pair. User screenshots use one ReflectionProbe at (0, 4.6216707, 0), OrientedBox half extents approximately (14.806838, 7.5329895, 10...), for both upper and lower Sponza corridors. User subsequently clarified that the upper-corridor target is the vertical stone face beneath the red cloth beside the column base, not the neighboring floor strip. The earlier floor-strip observation must not be used to exclude probe-induced brightening on that face. The lower corridor floor/walls and urn also gain reflections when enabled. Screenshots do not isolate linear lighting components or establish an intensity normalization defect.
- Forward PBR binds ZERO_SH for all local reflection probes, including legacy saves, so enabling one does not add its diffuse SH on top of Volume GI. Local specular replaces distant sky according to coverage. OBB extents also define the parallax proxy: rays intersect the configured box, not the actual walls/floors. One large box across several floors cannot represent their separate visibility and reflection positions. Capture axes and reflection signs show no obvious reversal in the audited source.
- At this earlier audit, two shader issues were found in `PBR.glsllib`: the box-corrected reflection vector was not normalized before mixing with the unit normal in getSpecularDominantDir; rotated-box coverage subtracted world-space probe position after rotating world position, rather than rotating the position difference. An independent PowerShell calculation of the exact dominant-direction formula with roughness 0.6 and a reflection 60 degrees from the normal gives 45.63690 degrees for a unit input, 58.30814 for length 10, and 59.14661 for length 20. This verifies scale-sensitive direction error in that fixture, not its contribution to the user's screenshots. The rotated-box issue requires nonidentity rotation and translation; the screenshot does not establish probe rotation. Both now have opt-in fixes documented above, with the original formulas retained when disabled.
- SDK Refresh uses LightProbeFactory/EnvironmentCamera scene capture, not the GI baker's sky-occlusion capture. The updating probe is marked unready before capture, preventing its own feedback; other ready probes can remain active. Captured surfaces can contain ordinary runtime sky specular. Temporary capture views can receive managed direct shadows, so do not describe this path as universally shadowless. CPU specular prefilter divides by accumulated sample weight; no obvious prefilter normalization mismatch was found.
- That diagnosis-only follow-up made no implementation changes, SDK builds, scene writes or native visual reproductions. Its later opt-in implementation and native validation are recorded above. Further positional-reflection diagnosis should verify cubemap content at the actual capture point and compare a corridor-sized proxy before attributing all brightness to the sampling issues.

### Reference designs checked on 2026-11-28 (proposals, not implemented)

- Godot 4.5 Forward+ explicitly coordinates indirect specular with local diffuse illumination. The Lightmap capture branch supplies SH diffuse; after local reflection composition, its default specular-occlusion path uses ambient-light luminance after AO but before albedo, with a smooth-metal relaxation. Bent-normal materials use a directional cone-overlap approximation instead. Project setting `rendering/reflections/specular_occlusion/enabled` defaults true. Godot 4.1's corresponding shader does not have this ambient-luminance heuristic; do not describe all Godot 4 releases identically. This corrects the earlier explanation that focused only on local reflection content. [4.5 shader](https://github.com/godotengine/godot/blob/4.5-stable/servers/rendering/renderer_rd/shaders/forward_clustered/scene_forward_clustered.glsl#L1836-L1878) · [project setting](https://docs.godotengine.org/en/4.5/classes/class_projectsettings.html#class-projectsettings-property-rendering-reflections-specular-occlusion-enabled)
- UE4.27 Reflection Environment documents mixing reflection-capture specular with receiver indirect-diffuse lightmaps to reduce rough-surface leaking; full mixing at roughness 0.3, none at 0.1 and below. Its VLM documentation separately establishes SH interpolation for dynamic receivers; those pages do not establish identical static-lightmap mixing for dynamic VLM receivers. DFAO provides a separate direction/roughness-aware sky specular occlusion approximation. [Reflection Environment](https://dev.epicgames.com/documentation/en-us/unreal-engine/reflection-environment?application_version=4.27) · [DFAO](https://dev.epicgames.com/documentation/en-us/unreal-engine/distance-field-ambient-occlusion?application_version=4.27)
- Candidate implementation sequence: fix known sampling issues and verify linear radiometric conventions; prototype optional diffuse-illumination-driven specular occlusion for rough receivers without rebaking; then evaluate independent saved directional sky visibility and local radiance. The existing total-mode `giSkyDiffuseWeight` is diffuse replacement coverage, not sky visibility, and must not be multiplied into specular. Existing optional sky SH and bent moments are cosine-convolved diffuse data; probe distance moments describe probe-to-receiver interpolation, not arbitrary receiver reflection-ray visibility. Sharp reflections still need local radiance and better positional visibility. No approach above guarantees elimination of all leaks.

## 2026-11-27 paired source checkpoint

- Engine implementation `00aec2ab7` on `dev_sky_fog_sytem` pairs with SDK implementation `11fd1049d76e18c30604bb4a35c3de03ecf8b53e` on `master`. Later engine commits document the paired checkpoint and the Goad composition diagnosis.
- Engine work covers sky occlusion during GI capture, shared opaque velocity for TAA/FSR2, and SkyLight/LightProbe cubemap mip layout. SDK work includes the GBufferPass selector wording, PBRLighting for new J3M assets, and viewport selection that skips sky and hidden meshes. Scoped tests are recorded in their feature entries. SDK builds remain user-owned.

## 2026-11-27 Goad and runtime sky specular with total Probe GI

- Reopened the user's 77,678,116-byte TestScene2 save with Goad at the reported camera (-9.3528, 5.6471, -3.7101). Native Forward test used the corrected sky mip layout, nine resident Probe slots, sky intensity 0.1, scene mobility and a fixed linear frame. With GI active, full SkyLight and specular-only were identical across all 370,944 pixels. The fully metallic GoldMat sphere's effective roughness median was 0.0919. Its 21,527 sampled pixels averaged 0.082518 luminance from SkyLight specular in both GI states. The saved J3O hash was unchanged.
- Left wall null_37 had 0.000498 baked diffuse contribution and 0.000707 SkyLight specular contribution with GI enabled. With GI disabled, the same 0.000707 specular remains alongside 0.015955 global sky diffuse. Neutral sky specular can dominate dim indoor GI without changing the GI data. The sky Cast Shadow checkbox does not add a SkyLight to the managed shadow renderer. See build/sky-leak-verification/goad-composition.
- Godot 4.3 Forward+ SDFGI uses hit scene radiance and optionally samples sky on ray misses. It uses local diffuse and local specular within coverage, blending to global environment at the edge. Its opaque GI buffer path can trace SDF reflections for low roughness. Indoor local reflected radiance and sky fallback visibility remain separate future work for runtime JME. This diagnosis changed no engine behavior.

### 静态 Lightmap 的 Sky Visibility 与走廊里的镜面反射

- **Probe Volume 保存什么。** 勾选「分离天空可见性」后，首轮捕获按深度判断每个采样方向是否直达天空（可见为 1，命中几何体为 0），把它投影为经过余弦卷积的 9 个球谐系数。运行时沿表面法线求值，得到漫反射半球中天空所占的余弦加权比例。它与天空 HDR 的颜色、亮度无关。默认的合并模式将可见天空的辐照度写入总漫反射，不单存这组系数。[捕获深度判断](jme3-core/src/main/java/com/jme3/environment/gi/GiSceneBaker.java) · [球谐求值和方向矩](jme3-core/src/main/resources/Common/ShaderLib/GI/ProbeSampling.glsllib)
- **静态表面保存什么。** SDK 的静态接收面用 UV2 缓存同一张 RGBA16F 图集的两个区域。下半区 RGB 保存按覆盖率加权的漫反射辐照度，A 是探针覆盖率。上半区 RGB 保存可见天空的一阶方向矩，向量指向主要开口，长度表示方向集中程度并受覆盖率加权。上半区 A 是运行时天空漫反射权重，也是编辑器的 `Sky Visibility` 预览值。分离模式下，完整覆盖处等于按烘焙法线得到的天空可见度，边缘逐渐回退到 1。合并模式下，A 为 `1 - coverage`，完整覆盖的露天和室内都可以为 0，因为天空已计入下半区 RGB。[Lightmap 烘焙输出](jme3-core/src/main/resources/Common/MatDefs/Light/ProbeLightmapBake.frag) · [静态接收面采样](jme3-core/src/main/resources/Common/ShaderLib/GI/ProbeSampling.glsllib)
- **Goad 为什么仍然亮。** 捕获阶段的遮挡用于防止天光把烘入探针的石墙照亮；运行时 Goad 的天空镜面从预过滤天空图取样，使用材质粗糙度、镜面 AO 和局部反射探针覆盖权重。它没有读取上述漫反射可见度。该全金属球漫反射权重为零，前面的固定曝光对照已把亮度变化定位到天空镜面。当前可在 Scene Root 的 `Add Light.. → Reflection Probe` 将局部探针放在走廊空处，让 Goad 位于半径内。移动捕获点后点击该探针的 `Refresh maps → Refresh`。它提供墙面、拱顶和开口的局部反射，保留已有的漫反射 GI。[PBR 天空项](jme3-core/src/main/resources/Common/MatDefs/Light/PBRLighting.frag)
- **Godot 4.1 Forward+ 对照。** 截图中的 SDFGI 在有效覆盖区使用局部环境镜面，并在边缘混合回全局环境。`Read Sky Light` 允许天空向 GI 贡献光。单独使用 LightmapGI 时，常规静态贴图和动态接收物的探针 SH 提供漫反射，实时天空镜面仍可见。方向性静态 Lightmap 对 `metallic > 0.01` 另沿反射方向求值一阶 SH，添加近似反弹光；此步骤不计算屋顶对天空镜面的遮挡。Godot 的 LightmapGI 文档建议室内搭配 ReflectionProbe。[4.1 LightmapGI 着色器](https://github.com/godotengine/godot/blob/4.1-stable/servers/rendering/renderer_rd/shaders/forward_clustered/scene_forward_clustered.glsl#L1098-L1148) · [4.1 SDFGI 镜面合成](https://github.com/godotengine/godot/blob/4.1-stable/servers/rendering/renderer_rd/shaders/forward_clustered/scene_forward_clustered.glsl#L1188-L1214) · [LightmapGI 使用说明](https://docs.godotengine.org/en/4.1/tutorials/3d/global_illumination/using_lightmap_gi.html)
- **后续评估。** 分离模式的低频可见度可以评估用于粗糙表面的天空镜面衰减。光滑金属还需要区分同一位置朝拱顶与朝中庭的反射方向，并为被墙挡住的方向提供局部反射颜色。以固定曝光下的走廊金球、石墙和露天中庭作对照，验证旧路径的画面与 CPU/GPU 帧时间。此项尚待实现。

## 2026-11-27 SkyLight cubemap upload after reopening

- User video reproduces normal fresh SkyLight followed by broad, excessive specular after closing and reopening. The second clip has neither DirectionalLight nor GI Volume. Read-only TestScene2 and TestScene6 deserialize with SkyLight ready and capture dirty false. The loader uploads the saved map. A genuine refresh clones and renders only the sky spatial.
- SkyLight uses the hybrid IBL baker. Its old capped 128x128 RGBA16F map had six levels with correct face data but an incorrect stored byte table of 8192/2048/512/128/32/8. The correct table is 131072/32768/8192/2048/512/128. The OpenGL loader advances offsets using that table, whereas initial capture renders to correctly sized GPU mip targets.
- Both GPU IBL bakers now size the table from the texture dimensions. SkyLight and LightProbe importers repair the exact legacy table when all six mip chains are complete, before GPU upload. Ready maps retain their pixels, light settings and capture revision. Opening a scene with the fixed engine is sufficient for rendering, and a normal save persists the repaired metadata. SDK code, shader variants and per-frame shading are unchanged. Runtime geometry occlusion of distant sky specular remains separate from the Probe bake-only mask.
- Java 11 core compilation and eight targeted JUnit tests passed, including both light types, valid existing tables and the guards for incomplete, compressed and unrelated data. Native RTX 5060 Ti / OpenGL 4.3 checks on the original TestScene2 and TestScene6 found the table repaired at decode. The old face bytes and source scene files matched their original hashes. Direct legacy load, fresh capture and newly saved J3O reload returned byte-identical linear HDR frames in both scenes. Logs in build/sky-leak-verification/mip-permanent.
- In the original linear HDR diagnosis at the reported TestScene2 close-up, with matched SkyLight intensity 0.5, replacing only the in-memory byte table reduced mean sky specular from 0.05398 to 0.01876 in TestScene2 and in the linked TestScene6 with no GI. Refresh maps produced byte-identical output to corrected upload but retained the faulty old CPU metadata. Logs in build/sky-leak-verification/roughness. The source texture from standalone toolbar and scene maps is byte-identical.
- At the same close-up in TestScene2, flipping GiEnabled changed global sky diffuse from a left-column sample mean of 0.274 to zero while the sky-specular increment remained 0.07594, with GPU difference within floating-point precision. The right wall had roughly 0.667 median roughness and 0.003 median metallic. This explains why GI can make specular more prominent, independent of the mip defect. The saved TestScene2 Bloom intensity is 0.7. The linear diagnostic excludes post-processing.
- TestScene7 at its screenshot view used the SDK project-first locator so the linked Sponza loaded all PBR meshes. No GI is present. In the sampled wall region, adding the saved shadow-casting DirectionalLight gave mean luminance 0.00010 and did not change SkyLight contribution within floating-point precision. It can add a separate localized direct specular lobe. Logs and raw captures in build/sky-leak-verification.

## 2026-11-27 shared opaque velocity output for TAA and FSR2

- Scene Composer puts Opaque velocity pass in Post processing. The paired SDK sets the TAA and FSR2 preferences together and stores both in WorldSettings. Older TAA choices and the FSR2 Base Pass default are preserved until a shared choice is made. Use the matching SDK change that adds the OpaqueVelocityPass setting.
- Base Pass prefers the sixth GBuffer attachment for Deferred/Tiled or the Forward color MRT. Separate Pass is available to both consumers. Limited MRT and unsupported main-pass draws fall back to supplemental motion. The supplemental camera viewport uses the physical target dimensions so scaled FSR2 can reuse the correct scene depth.
- An effect renews the viewport's temporal claim during its active preFrame. Inactive effects, including diagnostic cutoffs, do not add velocity passes or update motion history. No shaders changed. Switching providers resets temporal history. Explicitly disabling an already used filter can retain its owned allocations until cleanup, while motion draws and updates are skipped.
- Isolated Java 11 and 32 core tests passed. RTX 5060 Ti / OpenGL 4.3 native tests covered Forward, Deferred, TiledDeferredCPU and TiledDeferredGPU, GPU Scene on/off, and a reported five-MRT limit. Across 36 sampled moving-frame pairs, FSR2 outputs were identical between the two modes. TAA maximum channel difference was 0.00024414. Off and restored-off pixels matched the previous engine byte for byte; no opaque/translucent velocity stages executed for Off or FSR1 alone. The existing temporalAA and the expanded upscaling smoke passed. See build/velocity-mode-verification.
- Read-only TestScene2 Forward/GPU Scene, 2560x1232 offscreen, both temporal effects off, 240 warm-up and 300 measured frames per run in two reversed-order pairs. GPU medians were 11.351/11.321 ms before and 11.443/11.261 ms after. Wall medians were 13.614/13.783 ms before and 13.456/13.503 ms after. GPU variation overlaps the old results. These tests exclude Windows presentation. Logs are timing-{before,after}-{A,B}.log in the same directory.

## 2026-11-27 TestScene2 SkyLight runtime comparison

- Read-only Sponza corridor at (-6.1878, 5.0507, -3.7992), Forward, Dynamic receivers, fixed linear output and nine resident total-irradiance slots. With SkyLight intensity 0.5, the entire RGBA32F frame matched exactly with Diffuse enabled on or off. SkyLight Enabled off reduced the mean linear luminance by 0.00623 in the left-wall sample and 0.00531 on the walkway. Off/on/off restored the original frame exactly. This identifies realtime sky specular in the tested save. Probe bounds, exposure and live state can differ in an unsaved editor scene. The PBR sky reflection is independent of total-Probe diffuse replacement and the bake-only occlusion atlas.
- In a new two-pass, eight-probe spot bake with existing scene lights isolated, the corridor's mean sky irradiance was 0.882131 with surface-sky occlusion off and 0.000466 with it on. The first-pass geometry moments and optional separated sky visibility are reused. Later passes render scene radiance with only the previous probe field as indirect feedback. Total mode suppresses live sky diffuse at supported surface hits when that prior field already includes sky. The same shared directional occlusion atlas is bound for every capture pass. The small fixed grid validates the leak in this corridor fixture, not full-volume multi-bounce convergence. Logs and linear captures in build/sky-leak-verification. The running editor was not inspected. Published probe data does not store the atlas implementation version; Sky bake status alone cannot identify which baker generated an existing asset.
- Wider synthetic PBR room with constant unit sky, 64 probes and eight interior samples: with all probes inside, closed-room irradiance stayed zero in total and separated modes at 1/2/4/8 passes. The aperture room's total irradiance was 0.22618/0.28063/0.33246/0.36038. With a wall-crossing grid and 24 probes relocated outside the closed room, total irradiance was 0/0.05932/0.11523/0.14601. This distinguishes later probe interpolation leakage from the first-hit sky mask. The test does not establish strict energy conservation. See inside-bounce.log and wide-bounce.log in build/sky-leak-verification.
- The PBR debug output at the same saved corridor camera measured median roughness 0.671 for the left wall, 0.568 for the right pillar sample and 0.890 on the walkway. Those samples had median metallic below 0.003 and material AO of 1. The sphere had roughness 1 and metallic 0.2. The HDR sky cube is GGX prefiltered, then sampled at the roughness mip with the BRDF polynomial. Its runtime distant specular is still weighted by material AO and local reflection probe coverage, with no scene-depth sky occlusion. The 16-direction mask is bake-only. The RenderDoc texture 466164707995436622.jpg is shared by banner and ornament materials. Source/J3O read-only analysis, no renderer or asset changes.

## 2026-11-27 surface-to-sky visibility during GI baking

- The existing probe depth capture still distinguishes directly visible sky from a surface hit. Built-in PBR, Phong and preintegrated skin now evaluate the hit surface's SkyLight contribution through 16 shared, full-sphere directional depth views during baking. Filtered sky radiance weights the diffuse response, and the same hemisphere mask attenuates distant sky specular in capture. Direct lights, emissive materials and local reflection probes retain their own paths. Adaptive coarse and refinement probes share one atlas per job.
- `GiSceneBaker.Settings.captureSkyOcclusion` defaults to true. Disable it before baking to compare with the previous capture. The job uses the previous path if there is no ready diffuse SkyLight, no eligible geometry, or the renderer or memory budget cannot supply an atlas. The atlas is render-thread owned and released on completion, cancellation or failure. A geometry edit invalidates the shared occlusion result and all affected probe captures. Old published data still loads, and correcting a saved scene requires rebaking probes and dependent Lightmaps. No SDK source changes are needed.
- `GI_CAPTURE_SKY` is compiled only for private bake draws with the atlas bound. The ordinary PBR, skin and shared Phong environment shader tokens match the old source with this macro absent. Normal frames do not allocate or sample the atlas. There is no new runtime occlusion for geometry outside baked coverage.
- RTX 5060 Ti / OpenGL 4.3 isolated tests covered total and separate sky, one and two capture passes, PBR, Phong, skin, open/closed/window geometry and emissive/no-sky controls. Ten disabled bake payloads matched the old SH, distance moments and sky hashes. The PBR room's mean baked irradiance fell from 2.091337 to zero, while the open-floor bake matched byte for byte. A read-only TestScene2 bake with Path.hdr at unit intensity and no sun measured corridor 0.882131 to 0.000466 and the partly open atrium sample 1.110002 to 0.102640. These are probe values, not a full saved-scene Lightmap rebake.
- The same host's 64-probe corridor bake with 64-pixel faces and a 512-pixel atlas tile measured 133.31 ms off and 163.78 ms on across four warmed, alternating pairs. This is bake wall time. See `build/sky-leak-verification/summary.txt` and `current-sponza-timing.log`. The finite direction set and scene-wide depth resolution approximate narrow openings and small details. See `docs/SPONZA_SKY_OCCLUSION.md` for the original Godot comparison.
- `:jme3-examples:skyBakeOcclusionSmoke` exercises closed and open geometry in both sky composition modes. An isolated adaptive bake with a ready SkyLight verified atlas release on cancellation and successful completion.

## 2026-11-27 paired engine and SDK revisions

- Engine implementation `e5de03810df9a059d5c9e9b109259df2a5325fd9` on `dev_sky_fog_sytem` pairs with SDK implementation `bd1d544b8e1d7d6f3fab16a7b06325bde3170668` on `master`. Use them together for the scene defaults, desktop display dialog and ANGLE native staging. The engine also includes the GPU Scene bound refinement below.
- Export the matching engine before the user's next SDK build. The following notes distinguish targeted checks from full SDK builds and document the P0 presentation measurements.

## 2026-11-27 P0 presentation baseline and SDR scene default

- Windows presentation is P0 in `RENDERING_QUALITY_ROADMAP.md`. When resuming FPS investigations, low-level rendering work or engine comparisons, remind the user to check real output mode and separate the OpenGL/D3D11 handoff and SDL present from rendering. The measured baseline and acceptance checks are at the top of the roadmap.
- New WorldSettings and the SDK post-processing editor default Game display output to SDR. Explicit HDR, SDR and Application still round-trip. Existing controls with the serialized output omitted still follow AppSettings. No change to internal HDR/FPP, the startup checkbox, display system settings or saved assets. Engine base `6b128e37c` and SDK base `53beae8f3` plus the local edits.
- Targeted Java compilation and the isolated SDK Swing/J3O post-processing smoke passed with the paired sources. See SDK `build/sdr-default-check/test-with-netbeans-flags.log`.
- A fixed-window prototype wrote the existing HDR shader output directly into the active FP16 DXGI back buffer through WGL interop. At 1600×900 the back-buffer readback differed by at most one FP16 quantization step across all channels and alpha matched. In three interleaved runs on this RTX 5080 with the same native HDR output, frame time rose from 0.430–0.483 ms to 0.782–1.141 ms. `SDL_RenderPresent` averaged 0.118–0.150 ms on the existing path versus 0.449–0.740 ms on the prototype. The prototype stayed isolated under `build/hdr-dxgi-direct` and was rejected on performance before resize and device-loss testing. Existing window presenter and Windows HDR state retained.

## 2026-11-27 GPU Scene sphere-first AABB frustum culling

- Engine base `6b128e37c9ce446724112c10469c23ae547123f4` plus these local changes. GPU Scene first rejects with its world-space bounding sphere. For box-backed instances that pass, only planes with the center on the outside need the projected AABB extent test. The box half-extents occupy three unused affine matrix components in the existing 20-float resident record and 21-float scatter record. Cull and temporal commit restore the affine row before distributing matrices. Spherical bounds still use sphere culling. Distance, projected size, LOD and Hi-Z still use the existing sphere.
- TestScene6 on RTX 5080 / OpenGL 4.3, 2560×1440, Forward, shadows and presentation disabled: submitted triangles fell from 137,731 to 61,519, matching CPU AABB culling and the independent `GL_PRIMITIVES_GENERATED` counter. Disabling only frustum culling submitted 262,267 triangles and restoring it returned to 61,519. The before/after framebuffer SHA-256 matched at the saved camera.
- Two reversed-order offscreen runs per scenario used 240 warmup and 500 measured frames. GPU timestamp medians for the FrameGraph `CullAndCompact` scope were 0.1516–0.1517 ms before and 0.1520–0.1522 ms after in TestScene6. A synthetic 50,000-visible-box scene measured 0.0118 ms before and 0.0120 ms after in both repetitions, with matching images. Whole-frame timings overlapped. These results characterize the isolated culling workload. Windowed FPS and the P0 Windows presentation baseline require their own measurements.
- Isolated `javac --release 11` passed for the changed engine and settings, Hi-Z and TAA examples. Native `TestGpuSceneSettings` passed moving and initially rejected AABBs, true sphere bounds and world LOD restoration. `TestHiZOcclusion --smoke --compaction` passed the wall, temporal history and diagnostics checks. `TestTemporalAA --verify` passed `TEMPORAL_GPU_HISTORY_PASS` and `TEMPORAL_AA_GPU_PASS`. Logs: `build/frame-bench-324/gpu-triangles-aabb.log`, `cull-*.log` and `aabb-*.log`. No SDK build/export or project asset changes.

## 2026-11-27 empty-window comparison against local upstream 3.10

- Follow-up sampled 800 frames after warmup with a temporary HDR presenter overlay. At 1600×900, the WGL shared-target locks and unlocks averaged 0.349–0.406 ms combined in two runs. `SDL_RenderPresent`, including queued D3D11 work, averaged another 0.208–0.396 ms. At 800×450 the interop pair was still 0.403 ms. Rotating two or three shared targets while presenting the current frame showed no repeatable throughput gain over one. No runtime buffering changes. Logs: `instrumented-gl45-hdr*.log` and `instrumented-ring*.log`.
- The isolated `TestHdrDisplayOutput --verify-world` run using the deployed SDK engine JARs passed `WORLD_DISPLAY_OUTPUT_J3O_OK`. An attached scene's explicit HDR or SDR overrides the application checkbox. Detaching restores AppSettings, which also applies when the scene opts to follow the application. This is the final display-output setting and is separate from the internal HDR/FPP pipeline. Log: `hdr-world-precedence.log`.
- TestSponza from the local upstream tree and TestGame Main both leave the scene empty. TestGame also disables GPU Scene and selects Forward. Saved 1600×900 preferences had zero MSAA, gamma on, VSync off and no engine cap, but upstream selected OpenGL 4.3 and TestGame selected OpenGL 4.5 with native HDR output requested. The upstream tree has no matching scRGB presenter.
- An isolated subclass of the existing TestGame Main used its saved settings and the current SDK cluster JARs. In one process on the RTX 5080, native scRGB HDR on/off/on measured 1458 / 280 / 1834 FPS. The HDR presenter was active on every measured on frame. SDR had a 0.303 ms median and 19.431 ms P95; its mean was dominated by intermittent long frames. Native OpenGL upstream also varied, and its user-reported 4000–5000 FPS was not reproduced in these runs.
- Matched 1600×900 ANGLE SDR empty-window runs with the same JDK and no cap measured upstream 6559–6732 and fork 5978–6241 render-loop FPS in the successful paired runs. Both backends use a composition framebuffer and final blit. Removing the fork viewport FrameGraph reduced an unswapped CPU test by about 0.015 ms, and disabling SceneServices together with it brought that test near the upstream CPU baseline. Those diagnostic settings did not clear the native OpenGL window stalls.
- Logs under ignored `build/stock-fork-window-probe`, including `testgame-hdr-aba.log`. Native results are render-loop FPS, not monitor refresh or game-scene throughput. No production engine or game changes. SDK ANGLE pre-staging compatibility documented in the SDK handoff.

## FatGame 3.2.4 versus TestScene6 no-present timing

- Follow-up at the same 2560x1440 TestScene6 camera, Forward with shadows disabled: independent GL_PRIMITIVES_GENERATED exactly matched the engine statistic. GPU Scene's default sphere frustum produced 137,731 triangles, disabling only its frustum produced all 262,267, and standard CPU frustum produced 61,519. GPU Scene plus a diagnostic CPU AABB rejection mask also produced 61,519. The world-bounds audit reproduced the whole difference: 21 meshes pass AABB culling; 19 additional meshes pass the enclosing-sphere test, adding 76,212 triangles. In this view the retained meshes used base triangle counts. The stats count submitted primitives after indirect culling but before raster clipping/occlusion. Log: `build/frame-bench-324/gpu-triangles.log`. No rendering code or game assets changed.
- The current FatGame Main and its compiled class have the scene attach commented out. TestGame Main attaches TestScene6 and selects TiledDeferredGPU. Neither current Main contains a no-present or glFinish setting. The raw Sponza geometry assets match and the serialized models have matching base mesh counts, but the fork model adds LOD and collision data. Read-only diagnostics leave both game projects untouched.
- Isolated benchmark used the existing project JARs, RTX 5080 / driver 621.01, an explicit 2560x1440 RGBA8 offscreen FBO, no swap or cap, 280 warmup and 600 measured frames per stage. GL_TIME_ELAPSED brackets app update/render and glFinish is called before reading the query. LWJGL2 compatibility GL 4.6 and SDL core GL 4.3 differ. With the exact FatGame Sponza J3O and identical forward camera/lighting, both submitted 190,640 triangles and 57 draws. Median update through finish was 0.545 ms official and 0.510 ms fork. Fork wall time before glFinish was 0.221 ms versus 0.103 ms official. This does not establish equivalence of CPU costs or all shaders.
- On TestScene6's saved camera, full TiledDeferredGPU and directional shadows measured 3.890 ms (3.890/5.330 median/P95), then 2.645 ms with shadows disabled, 1.619 ms after switching to Forward, and 0.470 ms with GPU Scene also disabled. Shader and work counts change across these stages. In particular the last configuration submitted fewer triangles, so its delta is not pure GPU Scene overhead. WorldSettings was disabled and there was no active FPP or GI volume. At 1600x900 the first three stages measured 1.679/1.065/0.644 ms. The prior 120 FPS presentation case was a separate empty-window diagnosis; these tests do not establish a link to concurrent AI activity.
- Logs and sources are under ignored `build/frame-bench-324`. See `official-1440.log`, `fork-1440.log` and `production-1440.log`. No engine code, SDK build or project assets changed.

## 2026-11-26 FatGame window presentation diagnosis

- On Windows / RTX 5080 / NVIDIA 621.01, an isolated 1600×900 empty window with VSync and the engine cap off ran at 125 FPS with official jME 3.2.4/LWJGL 2.9.3. The official 3.2.4 GLFW backend compiled against cached LWJGL 3.2.3 ran at 122–126 FPS. The current engine's SDL native OpenGL 3.2 and 4.5 paths ran at 125 and 122 FPS. The current SDL ANGLE/D3D11 path ran at 5357–5821 render-loop FPS on the same GPU. This is an empty-window result and does not measure display refresh or gameplay throughput.
- A stock no-present run with glFinish still completed about 4302 loops per second. The old DetailedProfiler includes EndFrame in its GPU header while hiding that interval from the tree. Standalone clock and NanoTimer counts agreed. Smaller windows, fullscreen, OpenGL profile changes and a process-local threaded-optimization environment override did not remove the bottleneck. The test isolates a native Windows OpenGL presentation dependency. It does not identify the exact driver or compositor cause or reproduce the user's intermittent recovery.
- Read-only NVAPI DRS reported no explicit global frame cap, background cap, VSync or presentation-method override, and found no application profile for the old Java executables. The two explicit NVIDIA presentation methods remain an untested per-program comparison for users staying on stock 3.2.4.
- Reproduction logs are under ignored `build/fatgame-324-probe`. ANGLE is a measured workaround on the current branch for compatible SDR content. Stock 3.2.4 has no ANGLE renderer. No production code, FatGame/SDK files or driver settings were changed.

## 2026-11-26 display settings window size and option audit

- Engine source base `6b128e37c9ce446724112c10469c23ae547123f4` plus these local changes; no SDK source change is needed. AWTSettingsDialog previously saved only Width/Height while SDL window creation prioritizes WindowWidth/WindowHeight. An existing explicit window size therefore overrode the user's new resolution. Approval now updates both pairs; initial selection reads window dimensions so DPI-scaled framebuffer dimensions do not replace the requested window size. Legacy settings without explicit window dimensions retain AppSettings' existing fallback.
- Added a fullscreen-mode selector using the existing AppSettings borderless/exclusive API. Borderless remains the default and shows the desktop resolution with monitor resolution/refresh controls disabled. Exclusive enables display-mode selection. Refresh-rate choices are now filtered by resolution instead of mixing all monitor modes; unavailable saved rates use the existing closest-to-60 fallback. Custom MSAA counts now reopen unchanged instead of being converted by an index calculation. Color-depth help explains that the driver may promote a requested pixel format and that it does not set HDR render-target precision. Existing scene-level HDR overrides remain unchanged.
- Validation: the original source failed three of four initial window-size regression cases. The final seven headful EDT tests passed with no skips: stale dimensions, HDR and SDR save/reopen, scaled versus window sizes, legacy fallback, toggling VSync/gamma/HDR/X11/renderer/color depth/MSAA/Display Scale, custom scale/sample values, and deterministic fullscreen/refresh filtering. `:jme3-lwjgl3:compileJava` also passed. Test preferences use fresh UUID keys and are removed afterward.
- Eight isolated native runs passed on Windows / RTX 5080: windowed 1024x768, 1280x720 and 1440x900; OpenGL 3.2/4.5 and ANGLE; gamma on/off; actual GL swap intervals 0/1; composition MSAA 1/2/4/8; native/DPI/disabled/emulated scaling; active Windows scRGB HDR and SDR fallbacks. Scale 2 rendered 2048x1536 in a 1024x768 window. Exclusive fullscreen applied 1280x720 at the selected 60 Hz; borderless used the 2560x1440 desktop. Native tests query SDL window/display modes and framebuffer sizes instead of trusting saved settings. The 16-bpp request was promoted to 8/8/8 RGB by this driver; ANGLE selected a floating-point window format. Format requests are not an exact hardware-format guarantee.
- Logs and the disposable native harness are under ignored `build/window-settings-check`; the pre-fix regression log is `build/window-resolution-before.log`. No SDK build/export/install/launch, user-project or asset edits, commit or push. Existing Lightmap-default changes remain separate and uncommitted. Other OSes/adapters and Linux X11/Wayland selection were not run; X11 preference was checked only for UI persistence on this host.

## 2026-11-26 Lightmap options enabled by default

- The user requested default-on for Use Lightmap mipmaps, Directional indirect Lightmaps, and Bake directional indirect Lightmaps. WorldSettings initializes both playback flags to true and uses true for missing serialized fields and the write defaults. Explicit false values remain serializable/restorable. Old omitted values now select the new defaults. Scene services and the SDK panel use the same defaults when no WorldSettings is attached; clicking off creates settings and persists the choice. Single-level maps and missing directional companions retain their existing fallback.
- SDK directional bake starts checked unless the volume has a saved choice. Its per-volume options continue to preserve explicit false. No bake algorithm, shader, asset, or direct/static-shadow bake setting changed.
- Engine ProbeLightmapMipPlaybackTest passed all three cases, including default-on and explicit-off J3O round trips. Isolated native AWT/OpenGL GiInspectorBakeCheck defaults-only mode passed both playback toggles/reopen, all three defaults, per-volume bake-off restoration and bake-off J3O persistence. A preliminary full bake harness timed out at Bake while hidden; this run does not establish a new full bake/queue pass. Logs under engine build/lightmap-defaults-test.log and SDK build/lightmap-defaults-check. No SDK build/export/install/launch or user-asset edits. Changes remain local and uncommitted; use matching engine/SDK sources when the user rebuilds.

## 2026-11-26 optional directional indirect Lightmaps

- SDK implementation `8e95dd2d4e260c22561a3ecfcde2e5ec219922e4` pairs with this engine change. In Bake & Apply, enable **Bake directional indirect Lightmaps** and rebake. In **Baked Lightmaps**, toggle **Directional indirect Lightmaps** for comparison, then save the scene if the preference should persist in the game. Both options default off. The built-in PBR receiver uses the companion when resident. Unsupported materials and missing companions retain the original RGB path.
- The original irradiance/sky data and format are preserved. The optional RGBA16F companion records a world-space gradient of relative luminance with respect to the shading normal and the authored-normal reference. Playback applies a bounded local correction to the existing RGB using the current material normal. This recovers some indirect normal-map contrast while retaining the original sky treatment. It uses one additional sample, with no additional render target or probe query. Keeping the separate J3O reference on the control allows disabled playback to skip companion IO, upload and sampling. Off excludes the shader code via `DIRECTIONAL_PROBE_LIGHTMAP`; CPU changes are a world-level gate and one null check in the existing material-override build. Falling-edge cleanup releases the optional texture.
- Validation: targeted Java 11 compile, six chart/mip tests, and the directional, ordinary and baked-direct Lightmap examples passed in isolated native runs. The new `:jme3-examples:directionalProbeLightmapSmoke` entry point reloads the scene reference and checks the off/on/off response across Forward, Deferred, TiledDeferredCPU and TiledDeferredGPU. Off shader token tests and RGB bake payload hashes matched the baseline. The SDK's isolated AWT/OpenGL test checked both flags, J3O persistence, queue isolation and companion export. Full SDK build/installation remains user-owned.
- Read-only TestScene2: the Forward screenshot camera's old and new-off RGBA32F frames have matching SHA-256. From the same fresh RGB bake, off/on/off restores the initial frame exactly. The user's tighter red mask covers 20,277 pixels of `null_6`. The first direction bake clipped steep gradients, leaving only 33% of the live Probe reference's high-pass contrast. The final bake preserves larger gradients with the same runtime formula. Red-mask high-pass luminance MAE against Probe GI dropped from 0.000177 (RGB) and 0.000125 (first direction bake) to 0.000040, with 81% of Probe contrast. Surrounding pixels also improved relative to the first direction bake. The companion textures for the two sampled arches use 32.5 MiB of RGBA16F data at their existing 256 and 2048 resolutions. Diagnostics and the final comparison crop are under ignored `build/directional-lightmap-check`. The test did not modify source scene or Lightmap assets.
- Initial runtime comparison: RTX 5060 Ti / OpenGL 4.3, offscreen screenshot camera, direct Lightmap off, 550 warmup and 650 measured frames per run, three rotating runs per condition. Two arch receivers have companions. Results are medians across runs in milliseconds. CPU is render-thread wall time including driver waits. Disabled playback issued zero companion locator requests in every run, versus two when enabled. TiledDeferredGPU also matched the old disabled pixels exactly and kept 18 deferred draws with zero forward fallbacks.

| Path | Directional | Frame | Frame P95 | CPU | GPU |
| --- | --- | ---: | ---: | ---: | ---: |
| Forward 2560×1232 | Baseline | 3.271 | 4.730 | 0.687 | 2.235 |
| Forward 2560×1232 | Off | 3.268 | 4.880 | 0.699 | 2.234 |
| Forward 2560×1232 | On | 3.283 | 4.830 | 0.717 | 2.246 |
| TiledDeferredGPU 2560×1440 | Baseline | 4.445 | 5.745 | 4.394 | 2.842 |
| TiledDeferredGPU 2560×1440 | Off | 4.452 | 5.740 | 4.411 | 2.849 |
| TiledDeferredGPU 2560×1440 | On | 4.385 | 5.680 | 4.350 | 2.853 |

- Final companion, same-process Forward 2560×1232 off/on/off with separate 38 GPU timestamp samples per stage. The medians were 2.2257 / 2.2376 / 2.2337 ms and cumulative companion reads were 0 / 2 / 2. Turning off restored the matching initial pixel hash. Sequential frame timings drifted, so use the rotating runs above for the off comparison. The final bake changes data values and does not change shader operations, texture count or memory format.

## 2026-11-26 direct Lightmap playback performance in TestGame

- Engine change on 2bbca552c, compatible with SDK eaf71114. The SDK bake, asset format and Main.java need no changes. Previously every resident direct Lightmap receiver used Forward. Built-in opaque PBR with one direct band can now use Deferred, TiledDeferredCPU and TiledDeferredGPU. The surface shader applies saved diffuse and evaluates remaining caster visibility only for nonzero diffuse. Its UV2 coverage in PBR record4.b suppresses the corresponding live diffuse in the lighting pass. The per-batch light index is independent of shadow-casting and runtime light list order. The original fog/exposure channels and alpha flag are retained. Multi-band receivers, debug surfaces and receivers with conflicting snapshot IDs in the same light batch retain forward shading.
- The extra writer and reader are compiled only for direct maps and their lighting batches. No additional MRT or probe-volume lookup. Without a direct map there is no new light index lookup/upload or shadow calculation. CPU batching still tests for the feature. MSVC preprocessing of the two changed fragment sources matched the baseline tokens for 16 off configurations, with identical imports. This verifies the tested shader branches, not CPU binary identity.
- Read-only test: RTX 5060 Ti, GL 4.3, 2560x1440 offscreen, VSync off, same saved start camera and TiledDeferredGPU selection as TestGame. Compared its saved indirect-only TestScene2 and its SDK history revision with 103 direct maps / one directional snapshot. Baseline used classes and shaders from 2bbca552c. Three alternating runs per cell, 800 warmup frames and 1200 measured frames per run. Table shows medians across the three runs, FPS derived from median frame time. Logs, RGBA readbacks and local asset-dependent harness are in ignored build/direct-perf.

| Direct bake | Engine | Median (ms) | P95 (ms) | FPS | Deferred / forward opaque draws (geometries) |
| --- | --- | ---: | ---: | ---: | ---: |
| Off | Baseline | 4.484 | 5.460 | 223.0 | 68 / 0 |
| Off | Updated | 4.478 | 5.528 | 223.3 | 68 / 0 |
| On | Baseline | 7.262 | 8.528 | 137.7 | 0 / 68 |
| On | Updated | 5.241 | 6.248 | 190.8 | 68 / 0 |

- Off: all six full RGBA captures have the same SHA-256. Median GPU GBuffer time 1.346 -> 1.345 ms. On: the two rendering paths differ at some pixels; mean absolute RGB delta 0.011 on the 0..255 scale, 629 of 3,686,400 pixels differ by more than eight levels. No cross-device or exclusive fullscreen equivalence claim. The GPU smoke `gradlew :jme3-examples:bakedDirectLightmapSmoke` passed multi-band fallback and single-band Forward/deferred pixel comparisons, including partial UV2 coverage, disabled lights, moving casters, fog and sun exposure.
- Follow-up backlog: the user accepts the current version. The target for full direct and static-shadow baking is a clear runtime speedup over indirect-only baking at equivalent image quality. Read-only inspection found all 103 meshes marked Static, with 89 in the baked directional snapshot and 14 AlphaDiscardThreshold casters still handled by live shadows. The remaining costs and Alpha cutout baking are follow-ups in RENDERING_QUALITY_ROADMAP.md.

## 2026-11-26 configurable direct Lightmap shadow filter

- The render-thread ProbeLightmapBaker.bakeDirect overload takes a shadow-map radius of 0..8 texels and 2..8 bilinear PCF samples per axis. Zero selects the legacy comparison. The SDK snapshots these settings per submitted volume and bakes the filter into its direct UV2 bands. Existing maps work as before. This is a fixed-width depth-map filter. Ray-cast visibility and light-size-dependent penumbrae remain roadmap work.
- Engine verification: `gradlew :jme3-examples:bakedDirectLightmapSmoke` passed on RTX 5060 Ti, OpenGL 4.3. At fixed 128 shadow / 64 UV2 resolution the test measured 20 transition texels with the baseline and 98 with radius 8 and 8 samples per axis. Changing density alone affected 102 texels. UV2 coverage matched. The paired SDK inspector test passed settings restoration, per-volume isolation, J3O round trip and queue handling. Installed SDK and TestScene2 rebake remain unverified. See the corresponding SDK handoff for source pairing.

## 2026-11-26 ray-cast Lightmap shadow bake backlog

- Added a roadmap item for optional bake-time visibility rays from UV2 surface samples toward static directional lights. On resuming direct Lightmaps or shadow-map resolution tuning, remind the user to compare ray visibility with the existing depth bake at fixed resolution using the TestScene2 curtain and lantern. Status: planned.

## 2026-11-26 paired direct-Lightmap and skin source checkpoint

- Compatible implementation revisions: engine `a8b493ba028e374a700996fa99d86857735b0f00` on dev_fix_lightprobe_issue and SDK `1f9470e16bd8bc91d919fcedd4c7febececc6b4b` on master. Documentation-only commits may follow these revisions.
- This pair contains the direct diffuse and static shadow bake, independent probe and Lightmap shadow sizes, skin thickness filtering and live material binding, and Java 11 LUT source compatibility. See the work-specific entries below for targeted validation and remaining SDK UI coverage.

## 2026-11-26 skin surface binding, thickness validity and mipmaps

- Local working-tree feature on engine f93c8d8d5 and SDK 06680208e, alongside unrelated direct-Lightmap and Java11 compatibility work. Not committed or pushed. Preserve the other changes. The user withdrew the curvature/shadow faceting request after disabling shadows, then confirmed separate transmission artifacts without shadows. Curvature estimation and shared shadow/Lightmap algorithms were not changed by this feature.
- SkinSurfaceBaker now samples a five-ray conservative normal cone at welded vertices, smooths resolved thickness over connected similarly oriented vertices and interpolates it through UV0. This removes abrupt per-texel exit-face switches. Result.transmissionCoverage records resolved exits, including smooth partial coverage at boundaries. Export R is normalized thickness and A is coverage; the skin shader multiplies transmission by A. Unknown/out-of-range exits have zero coverage instead of a finite, potentially visible transmission at maximum thickness. Constant thickness and custom opaque-alpha maps retain their behavior. This remains a normal-thickness approximation, not directional volumetric transport.
- SDK surface exports produce complete linear RGBA16F DDS mip chains. Thickness distance averages use coverage weights and alpha averages coverage; this is a conservative distance-filtering approximation, not exact averaged RGB transmittance. Curvature uses scalar averaging. Both bind MinTrilinear; numerical skin LUTs retain their original single level and exact half-float payload. Existing version1 thickness DDS must be rebaked/exported to get validity alpha and mips; merely changing the material filter cannot add them.
- Export updates the chosen J3M, publishes an EDT notification to matching open material editors and queues project-scoped cache invalidation/live material updates on the render thread. Only generated surface fields are merged into editor source and live materials. Other unsaved parameters remain; document import suppresses automatic saves so stale source cannot overwrite the new maps. A changed active J3O scene is marked modified but never auto-saved. Closed editors unregister; replaced thumbnail widgets release their workers.
- Validated engine core compilation, Java11 skin/tool source compilation, SDK_SKIN_LUT_PASS, SKIN_SURFACE_BAKE_ASSIGN_PASS and SKIN_MATERIAL_EDITOR_STATE_PASS. Native RTX5080/OpenGL4.3 SKIN_SURFACE_LIVE_BINDING_GPU_PASS verifies already-rendered material updates, DDS replacement, thick attenuation and zero-coverage rejection. Read-only LeePerrySmith rebake at1024 and isolated ear-camera rendering reproduce the old jagged bands and show reduced bands with the new field. Logs/images/candidate assets are ignored under SDK build/skin-lut-check; no original project asset was written. No blanket quality/performance claim.
- Reproduce with SDK tools/verify-skin-lut.ps1 -JdkHome <JDK25> -VerifyGpu [-NativeRoot <existing bundled native folder>]. This compiles isolated classes and runs CPU/EDT/offscreen diagnostics, not an SDK build. Full installed SDK interactions, other machines/GLES and arbitrary production meshes remain unverified. User must update paired engine/SDK, rebuild/restart SDK, rebake and Export and assign, then save the scene if its embedded material should persist. No SDK export/build/install/launch was performed.

## 2026-11-26 separate probe and Lightmap shadow sizes

- SDK Bake & Apply now labels the existing setting Probe shadow map size. It retains the original saved option and default 512. The new, separately persisted Lightmap shadow map size defaults to 2048 and is enabled only when baking direct lighting and static shadows. An older scene that saved a high shared size must set Probe back to 512. The queued bake holds both values. The Lightmap setting controls the shared directional depth, independent from UV2 texture dimensions. Source changes are in the SDK; the engine shadow budget and rendering stay as before.
- The previous advice to raise the single setting to 2048 covered the isolated Lightmap stage only. The same old setting also raised the temporary GI capture shadow atlas. On read-only TestScene2, one directional with three cascades reproduced the 64 MiB capture limit: 1024 exceeded the packed atlas budget and 2048 exceeded the managed map budget. A reduced eight-probe capture at 512 followed by the existing 2048 direct shadow and a 512-wide curtain UV2 bake passed on RTX 5080/OpenGL 4.3. Failures now log a stack and show the root message in the SDK panel. Log: `build/baked-direct-smoke/sponza-probe-budget.log`. Full SDK UI bake remains unverified.

## 2026-11-26 direct Lightmaps and baked directional shadows

- Base revisions: engine f93c8d8d5 and SDK 3a5837b76, with existing local LUT and Lightmap investigation changes retained. SDK Bake & Apply offers Bake direct lighting and static shadows, default off and persisted per volume. The queued bake snapshots the option and uses the shadow resolution control, capped at 2048 for baked depth.
- The external ProbeLightmapAsset stores versioned per-light linear direct bands and coverage alongside the original indirect/sky texture. Version 2 stores light color times static visibility divided by pi. Playback evaluates the diffuse angular response with the current pixel normal, preserving normal-map detail. Version 1 data still loads with its saved angular response. Each band links to a shared shadow snapshot ID. GiProbeVolume saves directional light references, baked light state, world-to-light matrices, depth and caster identity/mesh/transform in the scene J3O. Compatible volumes share snapshots. No shadow modes are rewritten.
- Managed shadows omit only casters identified by the active saved snapshot for that light. Other casters still draw. Baked PBR receivers apply realtime visibility from the remaining casters to the baked direct band. Moving receivers and unbaked surfaces combine saved and live depth for enabled shadow-casting lights. Saved diffuse playback is independent of the runtime light list, so disabling or detaching a light preserves its baked diffuse and static occlusion. Disabling the light stops its live specular and dynamic shadow contribution. Changed captured casters or changes to the light's baked direction, color, intensity or mobility invalidate the snapshot. UV2 coverage weights realtime diffuse continuously at chart edges.
- BAKE_DIRECT is a bake shader define. BAKED_DIRECT_LIGHTMAP and BAKED_DIRECTIONAL_SHADOWS are independent runtime shader variant defines. They are enabled by the resident direct band with usable snapshots and by published managed shadow records respectively. With the option off and after rebake, the original indirect/sky Lightmap path runs without the added direct samplers or coverage branches. The ordinary shadow records keep their 36-texel width, with an extra matrix row only in the active variant. Custom forward materials importing ManagedShadows may opt into baked visibility by adding Boolean BakedDirectionalShadows and mapping BAKED_DIRECTIONAL_SHADOWS to it in Defines, as the built-in materials do.
- Scope: up to four shadow-casting static directional lights per viewport, desktop OpenGL, opaque PBR receivers for direct diffuse. PBR keeps realtime specular for enabled lights. Direct bands use base-level filtering. Deferred viewports use Forward for the baked PBR receivers and deferred lighting for compatible moving receivers. Static geometry without a resident Lightmap keeps the existing mobility policy. Older scenes can be set to Dynamic for Probe GI until manually rebaked. Production-scene quality, atlas budgets, in-place mesh edits, and point/spot baking remain follow-ups.
- Validation: Java 11 engine/example compilation, RTX 5080/OpenGL 4.3 two-light map bake, J3O round trip, dynamic caster/receiver tests, disable and detach tests, live normal-map response and metallic highlight pixel checks. Existing managed shadow and indirect Lightmap streaming/mip smokes passed. Entry point: jme3-examples:bakedDirectLightmapSmoke. Read-only TestScene2 inspection found one saved shadow snapshot and 103 direct maps with finite channels. Full SDK build and visual acceptance of the production-scene rebake are pending.
- GLRenderer now restores texture unit zero and its binding cache after bindless handle creation. The original mixed-sampler budget regression held 31 entries (248 MiB) and changed unit zero from texture 32 to 33. The fixed build preserves texture 32. This verifies the binding defect independently of the cause of the screenshot artifacts.
- Read-only Sponza screenshot investigation at the saved drapery camera pose: a pixel on the dark hanging lantern (`null_74`) has full v1 direct Lightmap coverage, nonzero baked direct irradiance and a metallic texture channel of 250–254/255. The old specular-suppression fixture darkens the lantern and blue drapery emblem. Restoring specular improves both, while the lantern stays dark in Dynamic rendering because its selected surfaces contribute very little diffuse light and some faces self-occlude. A separate shadow on `null_53` was verified by a ray hitting the lantern. Sampled curtain points with no direct sun-ray blocker still received occluded taps from the saved 512-wide whole-scene shadow map; standard realtime shadows brightened those points. The screenshot therefore includes a material/specular issue and capture-resolution shadow error as well as genuine occlusion. Diagnostic sources, PNGs and logs are under ignored `build/baked-direct-smoke/`. No scene assets, SDK build, or further renderer changes were made during this follow-up.
- Read-only repair validation: regenerated the 512 directional snapshot and reproduced its saved values. Increasing capture resolution to 2048 reduced the 37.467-unit shadow footprint per texel from 0.0732 to 0.0183 units. At the existing curtain UV2 atlas dimensions (512 and 1024), in-memory direct bakes improved four unoccluded sample visibilities from 0.725/0.486/0.493/0.769 to 1.000/1.000/0.998/1.000 with full coverage. The proven lantern shadow on `null_53` stayed 0. The SDK Bake & Apply dialog already supports setting Shadow map size to 2048, the cap for its shared baked depth. Rebake and save to replace the old maps. This validates targeted captures and Lightmap samples; the full scene was not rebaked or saved. Log: `build/baked-direct-smoke/sponza-shadow-resolution.log`.

## 2026-11-25 SDK skin/LUT Java 11 source compatibility

- Based on engine f93c8d8d5 / SDK3a5837b76. Replaced SDK skin project-picker records/pattern matching and shared DDS/ASTC codec switch expressions with Java 11 equivalents. Engine implementation, JNI ABI/binaries, shader resources and user assets are unchanged. Preserve the earlier local Lightmap investigation and roadmap notes.
- SDK tools/verify-skin-lut.ps1 now compiles all Skin tool sources, the project-selector provider, shared codec helpers and the three engine skin utilities with `javac --release 11`; smoke sources compile separately with the same release. The host still needs JDK25 for the existing SDK/NetBeans dependencies; this does not make the whole SDK runnable on JDK11.
- Passed Java11 API/syntax compilation; checked 58 related class files with major version55. Existing SDK_SKIN_LUT_PASS, SKIN_TEXTURE_PROJECT_DROP_DDS_MIGRATION_PASS and SKIN_SURFACE_BAKE_ASSIGN_PASS passed. DDS workflow used an isolated64x64 RGBA16F normal fixture after rejecting undersized diagnostic fixtures; no original images were changed. Logs/fixture are ignored under build/lut-java11; Java processes left by the failed fixture attempts are task-owned diagnostics, not SDK sessions.
- No SDK build/export/install/launch, full interactive UI check, commit or remote push. Only the compatibility sources and verification script changed in SDK; its existing generated ZIP/project metadata and extracted directories remain unrelated.

## 2026-11-25 paired source checkpoint

- Engine dev_fix_lightprobe_issue: 4fe932851eded2e4341794e1e08034f6398755d3. SDK master: 6c0ca7c6c4d1e67a2b12b3daaece95ec8e1040d8. This pair includes lightmap mip playback, skin transmission and the SDK authoring tools. The engine skin baker uses Java 11-compatible syntax. Complete SDK build and end-to-end validation remain pending.

## 2026-11-25 direct lighting and shadow Lightmap backlog

- Recorded the user's full request in RENDERING_QUALITY_ROADMAP.md under the static Lightmap and dynamic Probe GI plan. It covers the optional bake of direct lighting and shadows, how moving objects receive baked static occlusion, and retaining authored Cast/Receive settings in the scene J3O.
- Proposed storing baked content and light scope on the external ProbeLightmapAsset and deriving temporary per-light cast/receive policy at runtime. Existing UV2 maps are static. Evaluate per-light world-space probe visibility for dynamic receivers and a directional volume if bypassing runtime direct lighting is required for them.
- Remind the user when resuming Probe Volume baking, direct Lightmaps or static/dynamic shadow work. Documentation only.

## 2026-11-25 render-thread alternatives and reminder clarification

- Expanded the existing update/render threading backlog with A: separate intermediate graphics-command execution (Unity traditional MultiThreaded role, analogous to part of UE RHI execution); B: separate full rendering organization from game updates (render proxies/snapshots); C: parallel render preparation/recording tasks (Graphics Jobs analogy). Documented ownership, compatibility, GL context constraints, command copies/resource lifetime/synchronous queries, CPU/GPU benefit limits, latency, backpressure, fallback and evidence-driven sequencing. RHI abstraction, RHI execution thread and rendering organization thread are explicitly distinct.
- Next multithreaded rendering, game loop, scene-thread safety, RHI/Vulkan or CPU submission optimization work: proactively remind the user of all three alternatives and their differences, then clarify the intended boundary. The earlier checklist no longer implies full B is automatically the first implementation stage. Documentation only; no thread implementation, tests, builds, scheduled notification or remote push. Existing compatible implementation revisions remain unchanged.
## 2026-11-25 update/render thread separation backlog

- Added an explicitly pending roadmap entry for separate game-update and rendering threads: ownership/snapshots, bounded queues, legacy callbacks/enqueue, GL context and resource lifetime, SDK/physics integration, temporal frame IDs, latency/backpressure, single-thread fallback and comparative validation. Current SimpleApplication update/render callbacks share its application loop. Unity rendering supports multiple threading modes; script-main-thread does not imply a single-threaded engine.
- Reminder trigger: next multithreaded rendering, game-loop/thread safety, RHI or Vulkan work. Documentation only; no implementation, builds, performance tests or push. Existing engine/SDK implementation revisions and unrelated working-tree changes are unchanged.
## 2026-11-25 skin project pickers, texture drops and floating DDS LUT

- Both Skin Tools export-root Browse buttons now select from currently open SDK game projects and resolve the actual ProjectAssetManager Assets root. Source Browse keeps its button and first chooses an open project, then a lazy asset tree; no Windows file/directory picker for these three buttons. Cancel keeps previous values. Core supplies SkinAssetSelection via Lookup to avoid the existing Core -> texture-tools dependency becoming cyclic. Profile-file import remains a separate file picker.
- Source normal field, source Browse/row and preview accept one texture dropped from SDK Asset Browser (actual AssetTransferable/AssetNameHolder), Projects nodes, external file lists and absolute file URIs. Disabled/busy fields and invalid/multiple drops preserve the current input. DDS/PNG/JPEG/BMP plus other supported ImageIO/engine textures are decoded on the generation worker without sRGB-to-linear conversion of vector channels. BC5 XY reconstructs positive Z. ASTC/KTX use the existing compressed CPU decoder; unsupported formats fail explicitly. Compressed formats may use installed codecs/CLI fallback, not a renderer. Source bytes remain unchanged and are copied as the detail normal, including DDS.
- LUT export now calls TextureToolchain.linearHalfDds for uncompressed linear RGBA16F DDS (alpha1, no mips), preserving every original RGB half-float bit rather than applying lossy BC compression. Material references .dds. Prefiltered normals remain PNG, original detailed source retains its format. CompressedTexture can preview floating DDS on CPU and rejects LDR mip replacement for it. Engine DDSLoader FourCC113 2D/mip/cube reads raw half-float rows instead of broken 8-bit mask decoding, honoring FlipY; no new JNI or native binaries. Compatible engine and SDK source must both be rebuilt by the user.
- Confirmed replacement migrates an old generated Image J3O inside the same backup/rollback transaction; generator metadata and serialized root Image are checked before removal. Unrelated same-name files/DDS remain protected. Original .j3o was valid serialized Image, but model-thumbnail loading used ModelKey/clone cache and caused the reported ClassCastException. New exports are texture assets and no longer enter that model path.
- Passed isolated JDK25 annotation-processed compilation (menu and SkinAssetSelection service registration), SkinLutSmoke exact half-float value/orientation roundtrip and CPU preview, preservation/overwrite/rollback, two/four-normal export, async EDT generation. SkinTextureWorkflowSmoke passed mocked project-picker routing/cancel, actual SDK drag payloads, OS file/URI input, invalid/multi/busy rejection, PNG/JPEG/BMP, real TestGame BC3 DDS decode/filter/export and legacy Image migration. RTX5060Ti/OpenGL4.3 standalone reference-vs-DDS LUT rendered a visible gradient and pixel-identical output. Full SDK interactive project dialogs/drag gestures, other hosts/codecs and float DDS3D are not validated. No SDK build/export/install/launch or remote push.
- Repaired the user's existing TestGame/assets/Textures/Skin/SkinLut export: .j3o -> .dds, retained other J3M parameters, exact RGB preserved at256x128. Original three files backed up under engine build/skin-tools-fix/project-lut-backup. No source normal/model/Lightmap was modified. Isolated logs under build/skin-tools-fix. Source bases follow the preceding publication pair plus these working trees; preserve concurrent GI/Mobility/UV edits.

## 2026-11-25 Android ASTC texture mapping backlog

- Recorded the user's chosen Android packaging approach in RENDERING_QUALITY_ROADMAP.md. Generate a separate set of ASTC textures and a key-to-path manifest during Android packaging. Detect missing or stale outputs and reuse current ones. Resolve references in J3M and J3O before runtime loader selection while preserving existing asset keys.
- On resuming Android packaging or cross-platform texture work, remind the user of this backlog. The plan covers compatibility with direct DDS keys, original image provenance and Android runtime validation. Status: planned.

## 2026-11-25 LeePerrySmith asset material reset

- At user request, replaced external TestGame/assets/Models/Skin/LeePerrySmith.j3o material with engine Common/MatDefs/Misc/Unshaded.j3md, solid gray Color(0.7,0.7,0.7,1). Original custom skin MaterialDef and four old texture dependencies are no longer referenced. Legacy assets under D:/MyWorks/Jme3/assets/assets were used only to decode the original, not copied into TestGame.
- Verified a fresh DesktopAssetManager with engine defaults only reloads the candidate. One Geometry Smith,9276 vertices,17684 triangles; serialized mesh SHA-256, hierarchy, local transforms and control counts unchanged. No native render/SDK launch. Original1174144 bytes, replacement1173201 bytes. Atomic File.Replace installed the verified candidate; installed hash matches and original backup SHA-256 is890D3E69D3467D35BF794F8E66B718D06ADEAC1F7CAAB4F898C4A7FB70EEA422.
- Backup: D:/MyWorks/Jme3/Projects/TestGame/assets/Models/Skin/LeePerrySmith.j3o.original-20261125-151331.bak. This is an external project asset change, not an engine/SDK feature or remote publication. Isolated tool/candidate under build/skin-asset-migration. Other ongoing source changes preserved.

## 2026-11-25 Lightmap/LOD follow-up plan and read-only investigation

- Sync note: this investigation describes the pre-pull engine1049475d5 / SDK a16cb9d49 checkpoint and the previously installed SDK JARs. The subsequent fork pull updates source to engine f93c8d8d5 / SDK3a5837b76. The new sources allow resident Static Lightmaps at every LOD and do not use live diffuse Probe Volume GI for Static receivers without a resident map. See the newer seam/LOD and mip playback entries below. No engine export or SDK rebuild was performed by this pull; do not apply the old LOD0-only statement to the new source.
- User requested diagnosis of large black polygon-shaped regions on the TestScene2 lion statue and other Static receivers after turning from Start. Dynamic/live-probe mode reportedly avoids the issue. Do not treat this report as the earlier UV seam artifact or claim a confirmed cause without reproduction. No engine/SDK implementation or project scene/bake assets have been changed for this investigation.
- At the pre-pull checkpoint, source inspection confirmed that `Geometry.usesResidentProbeLightmap()` accepted only LOD0; other LODs used live probes to avoid simplified triangles crossing UV charts. Pure camera rotation did not itself trigger distance-based lightmap unloading. The observed black regions were not attributed to either behavior.
- At the user's request, recorded a pending per-LOD Lightmap compatibility plan in `RENDERING_QUALITY_ROADMAP.md` under "静态 Lightmap 在各级 LOD 保持一致". Preferred direction: chart-preserving simplification and validated shared UV2/lightmaps, with conservative legacy/invalid-data fallback. Per-LOD maps are an alternative with explicit residency cost. This is documentation only, not implementation authorization.
- Read-only diagnostics use the same SDK core JAR configured in TestGame's Ant library definitions. Saved game preferences: OpenGL43, 1280x720, MSAA0, gamma on, GPU Scene and bindless on, no frame cap. Loading the current scene identifies the near lion as `null_98`/`null_99`, with valid UV2 and LOD0 indices matching the base indices; both referenced 1024x2048 RGBA16F maps have no non-finite half-float channels. Empty atlas texels alone do not prove a coverage defect.
- Static/Dynamic motion runs and a separate uncapped run (about 3500 frames, rapid pitch plus forward/backward and height movement) did not establish the reported Static-only polygon artifact in the saved samples. Near-camera clipping seen in both mobility modes is a separate result, not a reproduction of the user's report. Sparse screenshots can miss transient frames. Diagnostic sources, logs and images are under ignored `build/lightmap-turn-inspect/`; no SDK build/export/launch and no scene/bake save were performed.
- Independently reproduced a renderer binding defect using the installed SDK JAR: fill bindless cache with 31 x 8MiB textures (248MiB of its 256MiB budget), bind a 16MiB texture through ordinary unit0 fallback, then acquire a tiny bindless texture. `GLRenderer.getTextureHandle()` uploads via `setTexture(0, texture)`, overwriting the earlier fallback binding during parameter preparation. Observed unit0 IDs: 32 before, 33 after, 32 after explicit diagnostic restoration. The fallback uniform remains assigned to unit0. `Material.updateShaderMaterialParameters()` processes overrides before material textures, so a streamed lightmap can be affected by a later texture acquisition. This is a confirmed isolated state-management bug, NOT yet a confirmed cause of all reported scene artifacts.
- A further uncapped TestScene2 motion run reached exactly 268435456 bindless-cache bytes (256MiB, 46 entries), followed by eviction/repopulation (267386880, 265289728, then 232783872 bytes). Thus budget fallback is relevant to the real scene, not only the synthetic test. The logs are `fast-cache.log` and `binding-probe.log`; direct causality for the user's statue screenshot remains unconfirmed.
- This investigation ended with the proposed binding fix. The newer 2026-11-26 entry records its implementation and isolated mixed-sampler budget test. Production-scene cache eviction and Static/Dynamic visual acceptance remain to be checked.

## 2026-11-25 source publication pairing

- Compatible implementation pair: engine `3c0f5779a47c8fcbbd8b77b12bd50c240874200c` on dev_fix_lightprobe_issue; SDK `9c95440ad8c98e9cbb864fa117ad760b952ea117` on master. Documentation-only commits may follow these implementation revisions. Both include the previously committed isolated skin work plus dependency/UV/bake reconstruction work recorded below. Earlier statements that these changes are uncommitted describe the prior checkpoint.
- User requested publication to the lm165678 forks. Only source, supported tracked resources, tests and handoff documents are included; local generated SDK archives/revision metadata/extracted directories remain local. New JNI binaries were not introduced by this change; the existing tracked multi-platform native package is unchanged.
- Validation follows the recorded targeted Java11/SDK, JNI/Swing/OpenGL checks below; this publication performs diff/index checks, not a new SDK build or deployment. Export the matching engine before rebuilding SDK. Verify remote branch tips after push before claiming success.

## 2026-11-25 isolated skin material and SDK authoring tools

- Reimplemented from the present engine8f2aa1d37 / SDK1922914c1 sources, without restoring the earlier skin commit or replacing shared PBR shaders. Added PreintegratedSkin.j3md/frag and SkinLighting.glsllib; the material owns its direct diffuse loop and reads the existing PBR utilities for specular/indirect light. All39 pre-existing engine PBR/GI/Lightmap-related files captured at startup retained identical SHA-256 values. Concurrent SDK Lightmap/UV and engine upscaling/GPUScene edits belong to other work and were preserved.
- SkinLutGenerator uses CPU Gauss-Legendre ring integration, immutable Gaussian profiles, mm distances and linear RGB16F data. X maps NdotL; Y maps sqrt(curvature/maxCurvature), with texel-center addressing and no mipmaps/gamma/tone mapping. Default ReferenceLut.j3o stores Image, not Texture2D. Default j3m loads it directly. Reference fit follows GPU Gems3 chapter14, described there as a Caucasian-skin starting point; light/medium-warm/dark compact presets are explicitly artistic distance changes, not measured demographic parameters. Pigmentation stays in albedo.
- SkinNormalFilter convolves signed vector components with the same RGB profile before normalization. EXACT is separable Gaussian truncated at3sigma; FAST uses exact small kernels and three-box approximations for broad kernels. Input density is texels/mm; clamp/wrap applies to image boundaries only. Original Y convention is retained. Two-normal export uses filtered red as its smooth basis and runtime blends; four-normal export binds independent SkinRedNormalMap/Green/Blue. The single-map fallback clamps minimum LOD through explicit gradients rather than applying a mip bias. Source normal remains the specular normal. Runtime curvature can be estimated from mesh-normal derivatives or supplied by linear R SkinCurvatureMap.
- SDK Tools / Textures / Pre-integrated Skin Tools contains two tabs with shared profile snapshots and stale-result invalidation. Workers handle filtering/I/O/lighting preview; EDT owns controls. Exports include linear LUT, material, parameter/asset manifest, byte-identical detail-source copy and8-bit diffuse PNG maps. Density is adjusted after vector-space resizing. Image I/O uses scoped memory caches, not global ImageIO setting changes or child/native-codec processes. Profiles save/reload. Original textures, model assets, DDS mappings and Lightmaps are not rewritten. Owned files publish with backups/rollback and material last; unrelated assets are refused.
- Verified6 LUT tests,5 normal-filter/preset tests,12 MaterialTest regressions and3 ProbeLightmapChartOwnershipTest cases. Existing native probeLightmapSmoke reported PROBE_LIGHTMAP_CONTINUOUS_COVERAGE_PASS and PROBE_LIGHTMAP_BAKE_STREAM_PASS. Windows RTX5080/OpenGL4.3 skin smoke passed ordinary PBR equivalence, curvature/mask/missing LUT, four render selectors, GPUScene on/off, generated RGB/DirectX/partial normal branches and packaged/generated LUT equality. Native rendering of the supplied read-only LeePerrySmith using SDK-exported real normal-map assets also passed (Deferred/CPU-tiled image delta0, GPUScene mean RGB byte delta0.00003472). No FPS claim.
- SDK isolated JDK25 ActionProcessor/CPU/EDT verification passed menu/bundle registration, two tabs, async generation and preview, profile invalidation, parameter round-trip, exact source preservation, two/four-normal material loading, root containment, collision protection and failed-publication preservation. Artifacts/logs remain ignored under engine build/skin-v2 and SDK build/skin-lut-check. No external source model/normal/PPTX was written or committed. Run SDK tools/verify-skin-lut.ps1 -JdkHome <JDK25>; optional -NormalSource reads an external map for an additional export check.
- Entry point: gradlew :jme3-examples:preintegratedSkinDemo, optional quoted -PskinAssets=<assets> and -PskinMaterialAssets=<export root> / -PskinMaterial=Skin/Head.j3m. F5 toggles scatter; F6 toggles normal smoothing. Smoke: :jme3-examples:preintegratedSkinSmoke. The example normalizes the external model to24cm in memory. Skin remains forward fallback; thickness transmission, shadow-penumbra diffusion, native deferred skin, geometry-aware UV filtering/curvature baking, GLES and temporal/animated acceptance remain pending.
- SDK integration requires the matching engine API/resources, then the user's SDK build/restart. Existing SDK createBaseXml discovers/export packages from the engine JAR; no generated baselibs XML needs committing. No SDK export/build/install/launch was performed. Compatible implementation pair: engine `1f74f41f78cddccd7f8f43696e567801523cfae2`, SDK `6f4acb49183c4aba8669dd4969395fc1cb7aa5e8`; documentation-only revisions may follow. Both implementation commits are local; no push was performed. Preserve the following unrelated handoff entries and working-tree edits.

## 2026-11-25 fresh asset dependency, UV2 and bake reconstruction work

- Started from the clean fork bases engine `8f2aa1d37ddd6837083c84e4e25ac86f78c65ff2` / SDK `1922914c11184d59393bb475c05d8590b69a4f34`. Reimplemented through targeted edits; did not restore source files from stash/backups. All new work is uncommitted. Preserve concurrent skin/LUT tooling and generated SDK artifacts; they are separate work.
- SDK thumbnails now retain per-asset dependency closures from private loads, Savable references, text/shader imports and generated DDS mappings, with persisted dependency fingerprints and stale-callback protection. Ordinary file events update catalog entries and invalidate known dependants; folder structure events rescan metadata, without globally invalidating thumbnails. Dependencies dialog opens project assets through the existing editor route, reveals them with an arrow, and closes with the browser/project. Built-in/missing references cannot be located in the project browser. Dynamic procedural dependencies not expressed by loading/serialization are outside this discovery contract.
- UV2 bake preparation grows missing layouts from256 to fit margins and target >=4 texels per positive-area connected island, capped by2048 and the GPU two-band texture limit. Existing UV2 is retained. The node inspector uses a512 default minimum and the same bounded growth. At the cap tiny/thin/degenerate charts can still need inspection; this is not a guarantee against every visible seam. Successful automatic resolution is committed with the mesh/map; unsupported/failed layouts do not overwrite source meshes.
- Any selected node/SceneRoot can regenerate or Clear UV2 across eligible rigid triangle descendants as one undo/redo edit. Ordinary Dynamic rigid geometry is eligible for manual UV editing. User explicitly corrected the initial request: SKINNED AND MORPH OBJECTS/OWNER SUBTREES MUST NOT BE MODIFIED. The generator, subtree collector, conversion UV gate and static Lightmap eligibility now exclude them. No skeleton, Morph, mobility, animation or Control data is changed on excluded objects. Particle, sky, audio and GI helper subtrees are also skipped. Clear removes stale map bindings and sizing overrides so a later bake automatically sizes eligible static receivers.
- Fixed GPU Scene regrouping to compare with a surviving batch member after the original source replaces its mesh. `GpuSceneUvReplacementTest` reconstructs the draw plan after UV2 replacement. It passed with the two UpscalingSettingsTest methods through an isolated runner (3 cases); no Gradle-worker test success is claimed.
- Added `Filter.suspendForCapture()` scopes: transient, nested, render-thread-only, preserving serialized user preferences. TAA/upscaling hooks restore jitter and reset history. SDK guard suspends every UpscalingStage plus TAA only when the queued bake actually starts, waits a preview frame for native targets, covers Probe and Lightmap capture, discovers replacement processors, and releases on completion/cancel/failure/scene close. Original linear private capture and original probe->Lightmap->probe export order remain. This is the requested protective policy, not proof that FSR/TAA caused the historical seams.
- Verified Java11 core compilation; targeted SDK/effects compilation; native Windows x64 xatlas capacity/density, static/Dynamic rigid subtree generation, unchanged excluded meshes/UV/Controls, Clear, undo/redo, cancellation/stale-result rejection and J3O persistence. Real Swing dialog/reveal/open-action wiring/cleanup passed with a standalone event-lock provider. Preferred editor startup in a full SDK is not automated by that dialog test. Existing UV inspector/undo/J3O and native UV0 pixel comparison passed with byte-identical images. Native TestUpscaling passed all28 stages across four render paths, including native-size/no-temporal-context suspension and FSR2 resumption.
- SDK `tools/verify-asset-gi-uv.ps1 -EngineRoot <engine> -JdkHome <JDK25> [-SkipVisual]` compiles and runs isolated checks; its SkipVisual entry passed. Engine native entry remains `:jme3-examples:upscalingSmoke`. No SDK build/export/install/launch, original TestGame asset writes or remote push. Export/rebuild the updated engine before the user builds SDK; the new SDK guard needs the new core Filter API. Real full-scene rebake, cold large-project browsing and Linux/macOS are not verified in this pass. Directional/normal-aware Lightmaps and translucent GI correctness remain separate backlog work.

## 2026-11-24 fur and feather implementation references

- Expanded the animal-fur backlog to medium/long fur and eagle feathers. RENDERING_QUALITY_ROADMAP.md now records a candidate shells/fins + hair cards + feather meshes approach, optional local strands, LOD/batching/animation/temporal/shadow validation and an eagle acceptance asset.
- Saved NVIDIA Shells and Fins, UE Groom scalability, AMD TressFX (including the TressFX 5 link), DreamWorks Hummingbird and the multiscale real-time feather appearance paper. On resuming fur/feather/Groom or related rendering planning, proactively remind the user of these references and distinguish offline production references from real-time performance evidence.
- Documentation only, no implementation/build/tests or scheduled notification. Compatible implementation revisions remain unchanged; unrelated working-tree edits preserved.
## 2026-11-24 skin, SSSS and multi-pass fur backlog

- User requested three rendering development reminders: pre-integrated skin, separable screen-space subsurface scattering (SSSS), and multi-pass animal fur. Added independent unchecked items and integration/validation scope to RENDERING_QUALITY_ROADMAP.md.
- On resuming rendering-quality planning, character/skin materials, subsurface scattering or animal fur, proactively remind the user of these items. This is a contextual continuation reminder, not a scheduled notification or authorization to implement.
- Documentation only; no implementation, builds or tests. Existing implementation revision pairing is unchanged. Preserve concurrent engine and handoff changes.
## 2026-11-24 scene opening waits for first presentation

- Opening progress previously finished after scene attachment, before cold shader compilation, uploads and rendering. SceneApplication now arms the owning request after scene-listener setup and waits for a successful frame plus AwtPanel presentation. Superseded/closed scenes, attachment or render failures and application shutdown release/cancel the old operation. An old image repaint cannot acknowledge a newly requested frame. Valid black/empty scenes complete normally; this does not wait for all GI/Lightmap streaming or guarantee monitor scanout. Legacy direct Canvas falls back to successful render completion.
- Paired source changes: SDK SceneApplication/SceneOpenPresentation/AssetOpenProgress and engine jme3-desktop AwtPanel.awaitFramePresentation. Rebuild/export the paired engine when the user builds SDK; do not mix the new SDK classes with an older desktop JAR. No SDK build/export/install/launch or user-asset writes were performed. Existing unrelated working-tree changes remain.
- Verified isolated JDK25 SDK compilation and Java11 desktop compilation. Native RTX5060Ti/OpenGL3.2 standalone test passed Accelerated/Repaint/OnRequest presentation, valid black frames, attachment-only waiting, cancellation/cleanup and replacement progress ownership. Existing AssetOpenProgressSmoke passed duplicate click, real modeless Swing dialog, retry and cleanup. Run SDK tools/verify-scene-presentation.ps1 -JdkHome <JDK25>. Actual cold large-scene switching in full SDK and native HDR presentation remain unverified; the native HDR success hook uses the existing presenter contract. This fixes progress lifetime, not cold rendering cost.

## 2026-11-24 Sponza Lightmap diagnostic and padded fine-brick repair

- User owns SDK builds. Do not export/build/package/install/launch SDK unless explicitly asked; isolated engine compilation and diagnostics are allowed. No SDK build, deployment, original asset writes or remote push in this investigation.
- Read current TestScene2:103 Static receivers with UV2 and ProbeLightmapControl. At screenshot cameras(-.9653,1.3529,-3.8060)/direction(.8722,.3393,.3524) and(7.0509,1.7253,3.1039)/direction(.8550,-.3992,.3310), captured saved maps, same-source fine probes, single/four temporary maps, selected1024 maps and normal-map-disabled variants. Probe data was copied exactly from fine brick payloads into a diagnostic dense field to separate cache behavior from residency. Fixed exposure/960x504 Forward/no temporal AA or upscaling; displayed diagnostic PNGs share an additional+5EV inspection exposure. Temporary outputs are ignored under build/probe-preview-check/artifacts.
- Confirmed representation mismatch: ProbeLightmapBake samples with interpolated mesh normal, while PBR live probes use the material-perturbed normal. A scalar RGB irradiance cache cannot respond to runtime normal-map direction. Disabling normal maps reduced the arch-region live/cache relativeL1 from2.237% to1.022%; increasing bake resolution256->1024 reduced it only to1.665%. Both single- and four-evaluation temporary maps retain related artifacts. This is a confirmed contributor, not proof that all screenshot pixels have one cause. Material-aware normal baking/cache invalidation or directional lightmaps remain to implement. Wall/corner residuals must not be declared fully repaired.
- Fixed a regression in the new single-query path: streamed fine source moments already1024 wide became1152 after gutters and failed page admission. Runtime moments now repack into at most1024-wide rows independently of SH (example64 source columns ->56 moment columns, width1008); shader derives the same moment column count. Source payloads, SH layout, four-probability path and bake format are unchanged; no rebake required for the packing repair.
- GiLinearMomentsTest(two cases), GiPagePoolTest and native probeLightmapSmoke passed. Isolated current-source1024-page candidate published all8 actual fine bricks. Region errors versus the exact dense fine reference were0.00072%/0.00406% relativeL1; no FPS claim. A first nonisolated trial picked up a parallel2048-wide compiled page class; discarded as validation of current source. Do not modify the concurrent Mobility files Geometry.java, Spatial.java or SceneChangeListenerTest.java as part of this fix. The other chat is investigating Mobility/TAA; current investigation does not claim temporal/deferred acceptance.

## 2026-11-24 probe visualization diagnostics and hardware-linear visibility

- Compatible implementation revisions: engine `e944a0694a9a7a782891b31cea96b0f24c4f9a81`, SDK `cc09f89842a9ef7d86d95abc3295617bc626a75f`. SDK includes tracked six-platform JNI artifacts, protected from checkout line-ending conversion. All36 committed artifact/license blobs were checked against the SHA-256 manifest.

- SDK probe display adds Auto/Coarse/Fine under Visualize. Auto follows GPU-published fine brick coverage and falls back to coarse elsewhere. Fine-only draws unloaded nominal positions cyan without forcing residency. Single-layer bakes retain their layout. Sampling halos are not duplicated; fine display is capped at 4096 points. Coarse resampling compensation is excluded from physical relocation vectors. The mode is editor-only and does not alter saved GI or lighting.
- Engine adds read-only render-thread diagnostics: GiProbeStreamingData.getFineGrid and GiProbeStreamer.getResidentFineBricks (selection bounds exclude halos). Borrowed payloads must not survive streamer mutation. These do not load data or change residency.
- Single visibility now uses ONE shader texture lookup with hardware bilinear filtering, mirrored one-texel gutters per octahedral moment tile, and runtime float32 mean/second-moment/independent-variance data. The independent variance lower bound protects small source variances against cancellation. Source bakes are unchanged. Off keeps the original nearest-filtered probability path, including its wide stencil. Switching repopulates GPU pages; padded data may admit fewer chunks under a fixed budget. Filtering moments is not identical to filtering probabilities; no universal image-equivalence or FPS claim.
- New WorldSettings and absent-world defaults prefer single visibility and octahedral irradiance; SDK Restore defaults agrees. Historical serialized false/missing fields remain false; SH-only assets keep SH fallback. No rebake for sampling mode changes. See source Javadoc and TestProbeLightmap usage.
- Verified Gradle GiLinearMomentsTest, GiPagePoolTest and HalfResolutionProbeGiTest; native RTX 5060 Ti/OpenGL 4.3 probeLightmapSmoke and giBrickStreamingSmoke passed. SDK EDT mutually-exclusive selection and real AWT/OpenGL coarse64 -> fine512 -> mixed181 -> coarse64 passed. Actual TestScene2 read-only inspection:103 static PBR geometries, all intersecting the volume, zero UV2 and zero ProbeLightmapControl. A representative actual Sponza mesh (3640 triangles) passed xatlas UV2, temporary coarse-field Lightmap baking and active m_GiStaticLightmap sampler lookup (location37,256x512). No original scene/model assets changed.
- The existing streamed fine-field path rejected the complete diagnostic field at a64MiB atlas budget. That trial was not a full-scene Lightmap bake; the successful binding diagnostic used the coarse field to isolate UV/cache binding. Keep page admission/budget limits distinct from missing native UV generation. Full real-scene rebake/visual acceptance remains necessary.
- SDK now tracks all six-platform ufbx/xatlas/SPIRV-Cross binaries and licenses plus SHA-256 manifest, built by fork workflow45323017392 at SDK097cff240d. Five native-host JNI smokes passed in CI; Windows ARM64 was cross-compiled. Engine/SDK implementation pairing will be recorded after the related commits. Existing unrelated generated SDK artifacts are preserved.

## 2026-11-23 Sky diffuse SH optimization reminder

- Added a pending sky diffuse SH checklist to RENDERING_QUALITY_ROADMAP.md, referencing GetSkySHDiffuse in Engine/Shaders/Private/ReflectionEnvironmentShared.ush. On resuming SkyLight, sky diffuse, SH evaluation or GI optimization, proactively remind the user to inspect coefficient conventions and prepacking, optional low-order evaluation, precision/negative lobes, and image/GPU-cost regressions before implementation.
- Documentation only; no rendering changes, builds or tests. Existing engine/SDK implementation revisions remain unchanged. This is a continuation reminder, not a scheduled notification.
## 2026-11-23 dual probe irradiance, mobility and streamed static Lightmaps

- Compatible implementation commits: engine `985834fb25598e54fff9ac495053ab4afaedbe14` and SDK `d7f57bc9ad6b0eb4d1ca3fa16efe9df4f96ffd2a`. The SDK handoff records the six-target xatlas workflow and the locally verified native binaries. Export the paired engine before building the SDK.
- `WorldSettings` adds independent options for single Chebyshev visibility and octahedral irradiance. Both default off. The single-test mode filters four distance-moment texels and evaluates the bound once per probe; the four-probability path remains available. The 8x8 directional irradiance tiles share the existing 2D page pool. SH9 and octahedral irradiance are integrated independently from the same captured radiance to preserve the legacy SH result.
- New external dual `.giprobe` assets store shared data plus SH and octahedral tiles in separately compressed ZIP entries. SH mode reads only the first entry. Octahedral mode also keeps SH for fallback when a tile does not fit the configured page budget. Existing GZIP chunks and SH-only J3O assets still load. Old incomplete bake checkpoints require a fresh bake.
- `Mobility` is persistent on Spatial and Light. Unspecified children inherit; unmarked skinned meshes and armature owners resolve to Dynamic. Explicit edits override inference. LocalDynamic describes in-place rotation; transforms are not constrained by the property.
- Static probe Lightmaps use the existing UV2 or SDK xatlas unwrap and store RGB irradiance with alpha coverage in separate regional assets. A runtime control streams the files by distance. LOD0 supports PBR/Phong, bindless on capable renderers and the regular sampler path elsewhere. Missing coverage, simplified LODs and moved/dynamic receivers keep live probes. Separated sky, competing volumes and surface-layout bakes still use live probes. The current store is one texture per geometry; shared residency budgets, UV-page packing, directional bake and VT are future work.
- Verified targeted Java 11 engine compilation, Java SDK compilation, four JUnit cases for probe serialization/persistence and OpenGL 4.3 RTX 5080 dual bake/Lightmap residency smoke. The smoke switches irradiance mode and checks distance unload, near reload and dynamic fallback. No real-scene performance numbers were measured. Use the paired SDK conversion and bake source with these engine changes.

## 2026-11-23 bake-time dual irradiance formats and WorldSettings sampling plan

- User clarified the future normal workflow: capture/integrate octahedral diffuse irradiance first, project SH9 from the same irradiance with proper spherical weighting, serialize BOTH payloads, then select/stream only the requested representation through WorldSettings. Runtime SH-to-octahedron conversion is not the default; legacy SH-only assets should keep working and report rebake requirements if octahedral data is requested.
- Added detailed seven-step roadmap covering irradiance versus radiance and convolution/low-pass conventions, stable moment encoding, shared metadata currently packed into coefficient alpha, independently compressed/versioned chunks and selective I/O, atomic save, SDK/WorldSettings policies and frame-boundary switching, octahedral sampling, single-versus-four Chebyshev paths, old-format/sky/material/pipeline regression, and disk/load/update/render/FPS costs. Default remains SH9 + four independent probability-filtered evaluations; all combinations are planned, not implemented APIs.
- Future DDGI inherits representation/sampling contracts and budgeted updates, without blindly requiring both representations to update every frame. Single filtered-moment evaluation is not equivalent to filtering four independently evaluated probabilities; protect thin-wall/backface/curve and half-precision variance fixes. Next probe bake/SH/octahedral/WorldSettings/visibility/DDGI work must proactively revisit the roadmap. This turn changes documentation only; implementation pairing remains engine2e3021957 / SDK51cd1dc3, with later documentation commits. No new render tests or code changes.

## 2026-11-23 paired half-resolution GI implementation checkpoint

- Compatible implementation commits: engine `2e3021957b0054f1e65402fa899e950fb2748f08` (dev_fix_lightprobe_issue), SDK `51cd1dc39190cb3de4ce6806d022f93e9172fb4e` (master). Documentation-only commits may follow. Rebuild/export this engine before packaging the paired SDK; no full SDK/runtime replacement was performed by the push task.
- Includes opt-in half GI, default-enabled full fallback, cache-only guided smoothing, persistence/editor controls and native regressions recorded below. Future static Lightmap/dynamic Probe, spatial SH cache and dynamic DDGI/octahedral-update work is documented in the roadmap, not implemented. Existing report timing refers to the earlier nearest approximation; do not claim final smoothing FPS was measured.

## 2026-11-23 static Lightmap / dynamic Probe main route and future DDGI backlog

- User confirmed main direction: per-instance static/dynamic/local-dynamic classification, then cache static surface GI into Lightmap after LightProbeVolume bake; runtime probes serve dynamic/local-rotating receivers. Added roadmap requirements for UV/data/directional response, stale-cache handling, sky/GI toggle consistency, old assets and independent fallback. Rotating/deforming objects are not ordinary static-lightmap receivers; sampling baked GI is distinct from updating their own bounce/occlusion.
- Expanded the earlier spatial-SH-cache candidate with surface-aware adaptive blocks, directional-response fitting using the current evaluator, continuous boundaries and invalidation. Kept as optional complementary work rather than claiming it supersedes the new static-Lightmap main route.
- Added independent future DDGI plan: budgeted partial probe updates across frames, octahedral irradiance/moment alternatives, single-direction/one-Chebyshev candidate versus current four probability-filtered taps, leakage/variance validation, temporal history and total update+sampling cost. Current baked probe receiver path is not a full dynamic DDGI implementation. Plan only; no rendering changes or new benchmarks in this documentation step.

## 2026-11-23 probe GI spatial-cache optimization backlog

- At user request, added “按空间分块缓存探针 GI 与无 GI 基线优化” to RENDERING_QUALITY_ROADMAP.md. Covers spatially varying caches for large objects, occlusion/leakage, SH approximation semantics, invalidation/streaming, old asset compatibility, opt-in restoration, and CPU/GPU/memory/FPS validation. Also separates GI-disabled renderer/post-processing baseline from GI costs.
- Reminder trigger: next GI/probe/spatial-cache/rendering-performance work, proactively revisit this section alongside unified probe-layout work. Plan only; no implementation, benchmark, scheduled notification or push in this turn.

## 2026-11-23 cache-only GI reconstruction smoothing

- Supersedes nearest-sample behavior recorded below: rejected pixels with FullFallback=false now use normalized depth/geometry/shading-normal-guided cache gathering, a 12-sample outer ring when four local samples lack support, and root/brick boundary checks. Normal-map mismatch cannot zero every same-surface weight; insufficient compatible support remains dark instead of borrowing across walls. No extra probe queries, passes or bake changes. Default protected reconstruction is a separate compile-time shader variant, excluding these helpers. ViewPort Javadoc updated.
- Gradle halfResolutionProbeGiSmoke passed after variant split; final targeted Java11/native region regression now enforces <=4 codes even without full fallback, actual protected1/approximate1/restored0 at odd241x181 across four paths (old nearest approximate102). Final 56 compact visibility differential cases without full fallback passed max2/restored0. Sponza actual fixed-frame images captured; raw/preview under build/gi-cost-check/weighted-final-s2*. Final Sponza arch raw-image relativeL1 improved from3.648% nearest to1.816% weighted, max channel difference .049725 to .024017; no nonfinite values. Some fine-edge residuals remain; this is not full-resolution equivalence. Existing FPS/report numbers describe older nearest reconstruction and must not be presented as new smoothing performance. No final FPS rerun; requested constant-sampling/ALU ablation cancelled by user before implementation. No SDK rebuild/export/deployment/push or user asset writes.

## 2026-11-23 opt-in half-resolution probe GI and full-query fallback switch

- Engine base 2f2e18698 / SDK base e32e9a63 plus paired working trees. New WorldSettings/ViewPort policies: halfResolutionProbeGi=false and probeGiFullFallback=true. Old assets retain those defaults. Ordinary scene services and SDK preview apply policies on their render thread. No bake/SH/moment format changes; no rebake. Half Off schedules none of the three added GI passes; unsupported draws retain original sampling.
- HalfEvaluate caches incident irradiance and sky direction/coverage before material response. Guided reconstruction rejects geometric/lighting/volume boundaries. Default FullFallback retains original queries there. Turning FullFallback Off removes its graph pass and two targets, using nearest valid half sample (or zero volume/unoccluded sky if no sample). This is a diagnostic quality tradeoff, not an equivalent rendering mode. Observer mask R=executed fallback, G=receiver, B=rejected.
- Full report: GI_HALF_RESOLUTION_REPORT.md. Native offscreen, original/half+fallback/half-no-fallback repeated in one process: TestScene5 internal1920x1080 GPU frame7.1740/6.7909/4.5442ms; GI+Lighting4.4879/4.1720/2.0489ms. TestScene2 internal853x480 GPU frame2.0754/2.2117/1.6092ms. Default protected path can regress at lower internal resolution. No per-pass query readbacks during timed frames.
- Separate uninstrumented Display FPS tests, 600 warmup/1200 samples each stage, two stages per mode, FSR2 preserved, VSync/frame cap/focus throttling disabled, SDR window: TestScene5 output1920x1080/internal1281x720 average105.22/107.29/135.19 FPS; output1280x720/internal854x480 274.13/289.61/294.26; TestScene2 output1280x720/internal853x480 161.01/155.02/184.55. FPS varies across rounds; report provides ranges. Do not compare these FPS directly with native-internal1080p offscreen GPU times or call GPU-time reciprocals measured FPS. Final logs fpsonly-*; discarded early window tests are not evidence.
- Critical correction to earlier diagnosis below: TestScene2 409440 receivers equal853x480 INTERNAL pixels, not44.43% internal coverage. Earlier 2.25x coverage explanation incorrectly used output area. Always record actual GBuffer and output dimensions. Existing raw query counters remain meaningful, but cross-scene normalized cost needs this correction.
- Validation: Gradle halfResolutionProbeGiSmoke passed four paths/odd241x181/Off-On-Off, protected max1 RGBA8 code, restored0; no-fallback regional case max102, explicitly not equal quality. 56 compact visibility differential cases passed max1/restored0. 54 GI/persistence unit tests passed in this task; updated independent fallback persistence passed. Prior half-GI sky matrix separated288+6 and total288+6 passed before adding the independent fallback switch; not rerun after it. Old compact absolute assertion fails identically Full/Half [57,10,36,10,44,10,10]; not repaired here. Actual-scene float relativeL1 protected/unprotected S2 .219%/3.648%, S5 .105%/.465%; rare maxima grow significantly without fallback. Other-machine wall/backface reference was not fully revalidated.
- SDK targeted compilation and EDT default/toggle/refresh/restore checks passed. No full SDK packaging/deployment, engine export, user asset writes or push. Preserve unrelated SDK generated archives/project revision/extracted assets. Old full-resolution and four-tap visibility implementations remain. Added targets may stay pooled after switching Off. Internal1080p extra target storage approx158.2MiB protected/94.9MiB unprotected per batch. Compacting rejected pixels is future work, not implemented.

## 2026-11-23 two-texel SH prototype withdrawn at user request

- User confirmed other previews paused, then repeated 12 alternating runs (900 warmup/500 samples each). RTX5060Ti/OpenGL4.3, same default Main camera and coarse-only field. TestScene5 1080p float5.395936/5.417856 vs packed5.573792/5.598208ms; TestScene2 float1.934848/1.927392 vs packed2.005184/2.003616ms; TestScene5 720p float2.627168/2.625216 vs packed2.701408/2.702944ms. No speedup; background-idle repeat confirms a small regression. Evidence remains in ignored build/gi-cost-check/idle-r*.log and idle-repeat-gpu.csv.
- Reverted all prototype engine/SDK source, codec, tests, example, option and associated roadmap addition. Original bake format and float runtime remain. No user asset writes, SDK deployment or push. Earlier read-only GI diagnosis below is retained. Restored :jme3-core:classes and :jme3-examples:classes passed BUILD SUCCESSFUL; removed packed codec/example classes are absent from production class outputs.

## 2026-11-23 TestScene2 / TestScene5 GI sampling diagnosis on RTX 5060 Ti

- Read-only tests of the actual TestGame assets at engine 2f2e18698. Current-source core/effects/desktop/LWJGL3/plugins compilation passed through the temporary giDiagnosticClasspath task. Standalone Java 11 diagnostic harness uses Minie 9.0.3, matching Libbulletjme 22.0.3 and sim-math from existing local dependencies. Early harness attempts had missing/mismatched runtime dependencies; the final runs below reached GI_COST_PASS. No SDK packaging/deployment or game source/J3O/GI asset writes. Production profiler changes attempted earlier in this chat were fully reverted at user request; default hierarchical expansion remains.
- RTX 5060 Ti / NVIDIA 576.88 / OpenGL 4.3, native offscreen, TiledDeferredGPU, fixed Main.java default camera (0,0,10), direction -Z, VSync off. Scene-owned post-processing is retained. Normal runs warm up 600 frames and sample 240, using asynchronous GL timestamp pairs around Lighting/GBuffer and RenderFrame..EndFrame. No per-frame readback or full DetailedProfiler overlay for timing runs. These are GPU pass medians, not standalone window FPS or exclusive hardware instruction costs. The earlier 500/180 TestScene2 warmup run was noisier and is superseded by the 600/240 repeat.
- Lighting GPU ms at 1280x720: TestScene2 GI off/on .090592/.956032; TestScene5 off/on .513600/2.959744 (on repeat 2.967072); TestScene5 fine streaming disabled 2.625760 (repeat 2.630464). At 1920x1080: TestScene2 off/on .199488/1.929856; TestScene5 off/on .660192/6.026688; TestScene5 coarse only 5.415072. Thus disabling fine streaming saves about .33 ms at 720p and .61 ms at 1080p, retaining most GI shader cost. A single-root isolation at 720p gives 2.521280 ms for the streamed large volume alone and 2.151296 ms for Volume2 alone; these alter the field and coverage, so are not additive overlap-only timings.
- Separate SSBO diagnostic shader copies count one settled frame, not performance. At 720p, distinct GI receiver pixels equal GI invocations: TestScene2 409440 (44.43% of screen), TestScene5 919811 (99.81%), ratio 2.2465. At 1080p: 921600 versus 2069454, again about 2.2455x. Both runs have one deferred batch, with no duplicate Lighting GI invocation per receiver pixel. The 720p counts include 409440/1040189 in-bounds grid sampling calls; both enumerate exactly eight candidates per call (3275520/8321512). No 27-neighbor mode in these captures.
- At 720p, probes reaching visibility/positive final weight: 1738929 versus 4669293, or 4.2471 versus 5.0764 per GI receiver pixel (+19.5%). Moment lookup calls: 6955716 versus 18677172 (16.99 versus 20.31 per GI pixel, total ratio 2.6852). Coefficient lookup calls: 21796725 versus 56632513. These are executed shader lookup-site counters, not measured VRAM traffic/cache misses. Separated-sky sampling counts are zero for both assets. TestScene5 coarse-only counts: 969811 grid calls, 4372484 visibility probes, 17489936 moments and 52896372 coefficients; coverage unchanged.
- TestScene5 full 720p: 969811 root samples, 837932 coarse-grid calls, 202257 fine-grid calls, 70378 coarse/fine mixes and 50000 inter-volume mixes. Extra grid evaluations over receiver count are 13.09%; mix-call/receiver ratios are 7.65% coarse/fine and 5.44% inter-volume (not exclusive spatial categories). Fine coverage is partial: full configuration publishes 8 slots, 17 CPU residents, no pending/read failures, with nine fine-page admission failures in the 64 MiB pool. Coarse-only publishes two roots without admission failures. Capacity affects fallback/transition distribution; it is not evidence of a per-frame streaming stall. Fixing admission changes sampling distribution and must be benchmarked separately.
- Diagnostic shader ablations at 720p with the full scene/stream retained: original Lighting 2.959744 ms; replace final per-probe SH irradiance evaluation with a constant 2.559776; additionally replace visibility evaluation with 1.0 gives 1.585312; remove Lighting GI evaluation entirely .320224. These substitutions change image/compiled shader/weights and are diagnostic only, not acceptable production optimizations or an additive instruction breakdown. They indicate significant metadata/selection/weight and visibility costs, with a smaller SH-only reduction. All modified shader copies live under ignored build/gi-cost-check/{count,no-sh,metadata,bypass}; production Java/GLSL is unchanged.
- Reproduction: build/gi-cost-check/{GiCost.java,prepare.ps1,run.ps1,instrument.py,runtime.gradle}; complete original and counter logs named s2-*/s5-*. Require GI_COST_PASS. Classpath is generated locally, not portable. Optimization research: UE4 VLM uses an adaptive interpolated SH field; Godot 4.4's probe capture path interpolates four tetrahedral SH samples at instance bounds center on CPU. Neither is an equivalent-cost replacement for our per-pixel per-neighbor visibility/normal-dependent interpolation. Prioritize measured metadata/descriptor and sampling-layout improvements with unchanged visibility/weight semantics; cache/low-resolution/SH representation changes need opt-in and old wall/curve/seam regression. Do not commute SH blending across the current per-probe nonnegative clamp and optional square-root mixing and call it equivalent. The unified probe-layout/density-volume roadmap remains pending, not implemented by this diagnosis.

## 2026-11-23 DetailedProfiler FrameGraph scopes

- AppProfiler now has balanced default beginScope/endScope callbacks, ignored by existing implementations. FrameGraph automatically reports Compile and every executed Pass (including dynamically expanded passes) under FrameGraph/Passes. Pass names retain slash grouping. Culled passes have no execution samples. Each pass includes resource acquire/validation, barriers, callback and resource release; remaining graph setup/export/cleanup is Overhead. Exceptions and abort balance scopes. Existing legacy callbacks within a pass stay nested and viewport/processor context is restored afterward, preventing the last PostQueue filter from absorbing the next pass.
- DetailedProfiler accumulates exclusive CPU segments for repeated paths per frame. GPU segments are grouped per path/frame and summed once all results are available, without blocking. Pending paths are polled from the pool even when absent from later frames. BeginFrame resets viewport context and initializes the previously unset total-frame start timestamp. The display continues to sum exclusive descendants into parent totals.
- DetailedProfilerState scrolls long lists by wheel over the panel, clips rows outside the list area and clamps the scroll after collapsing a tree. F6 and existing hierarchy selection remain. Use stateManager.attach(new DetailedProfilerState()) on the application thread, then expand FrameGraph/Passes. Interactive example: jme3test.renderpath.TestFrameGraph --profile; --smoke and :jme3-examples:frameGraphSmoke verify CPU/GPU pass samples and rendered output.
- JDK25 targeted --release 11 compilation and direct JUnitCore passed 25 tests (FrameGraphTest and DetailedProfilerTest), covering repeated delayed GPU samples, a disappearing pass, nested legacy context, culled work and abort/failure balancing. RTX5080 native OpenGL4.3 TestFrameGraph --smoke passed FRAMEGRAPH_PROFILER_CPU_GPU_PASS and Forward/custom/deferred pixel round trips (max channel difference 1). Temporary native TestProfilerPanel attached the actual DetailedProfilerState and passed FRAMEGRAPH_PROFILER_PANEL_SCROLL_PASS. Local harness/args/logs are build/profiler-check.
- Gradle compiled the modified core, but its test executor crashed at startup with Windows 0xC0000005; an offline daemon attempt also failed its startup handshake. The successful direct JUnit/native runs above are separate evidence, not a successful Gradle test task. No full engine export, SDK packaging, runtime module replacement or user project changes. Rebuild/export engine dependencies before using in TestGame/SDK. Engine implementation base 83b52b2cd; SDK pairing follows the preceding source checkpoint and uses the same exported engine. No SDK source/API change required.

## 2026-11-23 ColorGrading profiler attribution

- The older DetailedProfiler starts each row at its callback and closes it at the next callback. In the FrameGraph path the last PostQueue filter marker can include the subsequent OpaquePipeline before FlushQueue. ColorGrading has an empty PostQueue callback. It executes its full-screen Filmic shader in PostProcessing under the LegacyGrade pass.
- Separate GL timestamp pairs around the actual pass callbacks on TestScene5 confirmed Filmic and GI off. RTX 5080/OpenGL 4.3, fixed default camera, offscreen. At 1440×900 and 1920×1080, LegacyGrade GPU medians were 0.0116 and 0.0166 ms (100 samples), while its PostQueue callback was 0.0008 ms at both sizes. Logs under `build/giscene5-check/grade-timing-*.log`. The screenshot's exact camera and renderer settings were not reproduced. Base `9b03eaff2` with temporary timing hooks. No production render or profiler code changed for this diagnosis.

## 2026-11-23 Managed shadow indirect drawing

- The managed viewport shadow passes continue to fit each light-space camera and collect its casters once. They now submit compatible indexed casters using multi-draw indirect from that list. A per-viewport packed mesh holds positions, UVs and source LOD indices. Alpha-cutout groups share the original texture and cutoff. The existing per-geometry PreShadow path handles animation, custom techniques and unsupported inputs. Packed data is invalidated on caster catalog changes or submitted source buffer edits. Directional cascades, point faces and spot maps share the submission mechanism.
- Enabled by default with GPU Scene and desktop OpenGL 4.3. On the render thread, `renderManager.getShadowManager(viewPort).setIndirectDrawingEnabled(false)` restores individual shadow draws while keeping the same lights, culling and shadow quality settings. Set true to restore indirect draws. Releasing the viewport releases the packed mesh and command buffers. Standalone legacy shadow renderers and filters retain their own submission path.
- Gradle `:jme3-core:compileJava :jme3-examples:compileJava` passed. Native `TestManagedShadows` verified nonzero indirect caster counts and exact receiver samples after switching on and off, for Lighting and PBR across Forward, Deferred, TiledDeferredCPU and TiledDeferredGPU. The existing light-isolation and strength checks also passed.
- TestScene5, GI off, RTX 5080, OpenGL 4.3, 1440×900, TiledDeferredGPU, same HDR window with VSync off, fixed default camera. Three alternating 300-frame samples per path after 100 warmup frames each. Median of sampled means: 10.738 ms / 93.1 FPS conventional, 6.170 ms / 162.1 FPS indirect. All 880 caster entries per frame went indirect. Atlas A/B readback agreed within 1e-5 depth at 5,449,679 of 5,449,728 texels. 31 texels differed by more than 0.001, with maximum absolute depth difference 0.0183. See `build/giscene5-check/shadow-loop-final.log` and `indirect-managed-shadow-smoke.log`.
- Implementation base `35ce345aa`. Native verification used patched Java 11 classes over the local SDK dependency set. No TestGame source or asset edits. The full engine export and SDK package were not rebuilt for this change.

## 2026-11-23 TestScene5 bottleneck with probe GI disabled

- Ran the current TestGame `Main.java` with its in-memory removal of both GI probe volumes and confirmed the streamer was null. RTX 5080/native LWJGL OpenGL 4.3, 1440×900, fixed default camera, TiledDeferredGPU with active GPU Scene. After 180 warmup frames, sampled 240 frames without per-frame query readbacks. Windowed, no VSync: solar shadows on 99.2 and 106.2 FPS, off 244.5 FPS. Offscreen: baseline 104.8 FPS, shadows off 259.2, world post-processing disabled 119.3, physics control disabled 111.0. TestScene2 with GI off and shadows on measured 191.1 FPS offscreen. ANGLE comparison unavailable because the SDK native directory lacked libEGL.dll. No SDF update or surface atlas pass appeared, and neither Main nor the automatic SceneServicesState schedules one.
- Temporary Java instrumentation in an offscreen trace measured 457/315/108 caster queue entries each frame across the three 1024² cascades (200-unit shadow distance). Queue processing and individual PreShadow geometry submissions totalled 5.344 ms of render-thread wall time. Collecting/fitting casters took 0.699 ms and shadow-atlas copy submission 0.026 ms. TestScene2 had 100/45/0 caster entries and 0.669 ms of shadow queue time. Main GPU Scene GBuffer drawing is already batched, while managed shadow maps call the conventional RenderQueue for every cascade. Reducing map size to 256 preserved all 880 submissions. Reducing distance to 45 redistributed them to 128/293/496 from this camera. One cascade reduced them to 625, at a shadow quality cost.
- Paired `2c181eb81` engine sources and locally exported core with the SDK runtime dependencies. No engine code, SDK installation, or TestGame asset changes for this diagnosis. Diagnostic harnesses and logs are under `build/giscene5-check/no-gi-*`. Further shadow optimization should target per-caster submission cost and redundant shadow-map redraws when relevant inputs are stable.

## 2026-11-23 Deferred probe GI moves to Lighting by default

- Java 11 compatibility follow-up on `ceb3c4c15`: replaced both pattern-matching `instanceof` checks in `DeferredProbeGi` with Java 11 type checks and casts. With JDK 25 and the configured `--release 11`, `:jme3-core:compileJava` and the complete `exportSdkEngine` task passed. Verified `DeferredProbeGi.class` major version 55. Export used the SDK's normal Gradle init script with an isolated repository under `build/sdk-export-java11-check`. The SDK install and package were not rebuilt.
- In Deferred, TiledDeferredCPU and TiledDeferredGPU, eligible built-in materials write the GI receiver inputs to the GBuffer. Lighting reconstructs world position from depth and evaluates probes on the winning surface of each deferred batch. Separate batches can still overlap. The existing material GI path remains available with `renderManager.setDeferredProbeGiInLighting(false)` on the render thread. Set it back to `true` to restore the default. Unsupported render targets or materials, incompatible GI inputs, local reflection-probe interactions, debug and capture bounce continue to use the material path. Forward is unaffected.
- Native RTX 5080/OpenGL 4.3 GI region smoke passed 16 cases across Forward, Deferred, TiledDeferredCPU and TiledDeferredGPU, with automatic and explicit fades and both GI stage options. The example also checks the receiver attachment in eligible passes. Sky/volume composition passed 288 cases plus six directional or fallback checks in each of its separated and total modes. Targeted engine Java compilation passed.
- TestGame fixed-camera TiledDeferredGPU at 1920×1080 without VSync. Median full-frame GPU query, 160 samples after 240 warmups: TestScene5 7.888 ms GBuffer / 4.156 ms Lighting with 8 published GI slots in both runs. TestScene2 2.918 / 1.956 ms. Final pixel captures agreed within one 8-bit level in all three channels for 99.98% of TestScene5 pixels and 99.56% of TestScene2 pixels. Separate 400-frame TestScene5 throughput run without per-frame image readback: 64.2 / 69.6 FPS. The camera was at `(0,0,10)` looking along −Z. Results cover this camera and GPU. Logs under `build/giscene5-check/light-stage-verified-*`, `light-stage-region-final.log`, and `light-stage-throughput-5-*`.
- Engine base `8dd43b484`. TestGame verification used current shader resources and compiled engine classes over the existing SDK runtime engine build `3e90de5`. Engine export and SDK package rebuild remain pending. No scene files or SDK source changes.

## 2026-11-23 TestScene5 GI performance diagnosis

- GLSL SSBO counters in temporary diagnostic copies of the shipped GBuffer shaders at the same 1080p camera, with explicit early fragment tests. TestScene2 had 905,644 distinct pixel positions and 2,084,805 GI fragment calls, all one grid group. TestScene5 at 8 published slots had 2,040,077 positions, 3,874,790 calls, and 5,092,987 grid group attempts after bounds tests. Multi-group calls were 1,196,479, including 394,858 coarse/fine blend branch hits and 823,339 volume blend branch hits (categories can overlap). With only the large coarse volume, TestScene5 still had the same 3,874,790 calls, all one group. Counts are not timing data or exact individual texel counts. Full TestScene5 capture allowed a longer upload time budget to reach the same slot count as the baseline. No asset or shipped shader changes. Harness and logs under `build/giscene5-check`, including `settled-counters-5-on.log`.
- Single-volume isolation with the same 1080p harness, explicitly loading `TestScene5` and detaching volumes in memory only: large Volume with fine streaming 6.509 ms (10 published slots including fine bricks), large Volume coarse only 6.467 ms (1 slot), Volume2 alone 4.392 ms (1 slot). Disabling fine bricks on the single large Volume changed this test by only 0.042 ms. The two-volume baseline is 8.241 ms. Differences include which bricks can be admitted, so these are whole-frame comparisons, not a measurement of boundary blending alone. Logs `build/giscene5-check/profile-scene5-isolated-*.log`.
- Same 1080p setup on actual `TestScene2.j3o`: GPU medians GI on 2.947 ms, off 1.038 ms. Its single 8³ legacy regular-grid volume published without admission failures and has no fine-brick directory. TestScene5's corresponding GI-on/off delta is 6.771 ms versus 1.909 ms here. Exact shaded-fragment coverage, overdraw and per-path counts were not instrumented. Logs `build/giscene5-check/profile-scene2-{on,off}.log`.
- Read-only offscreen run of TestGame `Main.java` and real `TestScene5.j3o`, engine build `3e90de5`, RTX 5080 / OpenGL 4.3, default camera `(0,0,10)` looking down −Z, uncapped/no VSync. Median full-frame GL timer-query time over 160 frames after 240 warmups. At 720p, GI on 4.578 ms, all volumes removed 0.912 ms. At 1080p, GI on 8.241 ms, fine bricks disabled with both volumes kept 7.058 ms, all volumes removed 1.470 ms.
- At 1080p a temporary shader-only bypass measured 1.472 ms while the same 63.81 MiB atlas, 8 published slots, 17 CPU-resident sources, and fine-block admission failures remained. This isolates the cost of the shader path from allocation alone in the fixed-camera test. A normal valid probe can read nine SH coefficients plus four visibility samples. Deferred GBuffer material fragments evaluate GI before deferred light accumulation. Shader and test logs under `build/giscene5-check`. No production source, project asset, or SDK runtime changes. Interactive frame pacing and the user's display resolution were not measured.

## 2026-11-23 游戏发行和核心 Shader 发布待办

- 下次继续游戏发行、代码混淆、核心 Shader 发布或渲染后端改造时，主动提醒用户查看 [游戏发行包保护与核心 Shader 二进制发布](RENDERING_QUALITY_ROADMAP.md)。先验证现代 ProGuard 与 `jpackage`，再做核心 Shader 的离线编译、引擎二进制加载和平台兼容验收。当前仅登记计划。

## 2026-11-22 Default scene HDR output

- User confirms embedded 3DViewer HDR now looks correct. New WorldSettings default to Hdr. Serialization deliberately retains Application as the omitted-field value so old scenes preserve their behavior and new Hdr values are explicitly saved. Attached SimpleApplication scenes continue to select output through SceneServicesState; detach restores launch settings. Unsupported HDR still falls back to SDR.
- SDK defaults and save hooks updated in the paired working tree (engine db8ab1149 / SDK 576ecbe6 bases). Source inspection only for this default change; no engine/SDK compilation or runtime tests, as requested. Existing native HDR visual confirmation is user-reported, not a new automated result.
## 2026-11-22 Blend playback duration

- AnimationGraphPlayer uses the current sample-weighted duration instead of the longest clip. At a blend endpoint the selected clip plays at its native rate. Normalized phase accumulates independently of elapsed state time, preventing phase jumps when parameters change. Transitions retain elapsed-second exit times; root motion uses the same accumulated phase as pose sampling.
- JDK 25 :jme3-core:test --tests com.jme3.anim.graph.* passed, including unequal-duration endpoint, weighted-period, phase-continuity and restart tests. SDK ROOT_MOTION_J3O_PASS and AWT/OpenGL AnimationPreviewSmoke passed using the newly compiled engine classes. Full engine export/SDK packaging was not rerun; existing exported libraries still need updating. Paired bases engine db8ab1149 / SDK 576ecbe6 plus working trees.

## 2026-11-22 AWT HDR subclass compilation

- The three-argument AwtPanel constructor is now protected so WindowsHdrAwtPanel in the LWJGL package can call it. Framebuffer format selection and public constructor defaults are unchanged.
- JDK 25 Gradle :jme3-lwjgl3:compileJava passed, including recompilation of jme3-desktop. This fixes the engine export compile blocker; the complete export/SDK build was not rerun for this change. Paired bases remain engine db8ab1149 and SDK 576ecbe6 with current working trees.

## 2026-11-22 Hardware skinning on freshly imported meshes

- Mesh.prepareForAnim(false) now creates missing hardware bone index/weight buffers from CPU skinning data. FBX imported directly into memory no longer depends on the placeholders normally created by Mesh.read. Existing hardware buffers are reused when switching between software and hardware. The J3O format is unchanged.
- Targeted Java 11 compilation and the in-memory unsigned-short regression passed. The actual Paladin FBX and a J3O copy both enabled hardware skinning on four controls in the SDK AWT preview (RTX 5080/OpenGL 4.3). Engine base db8ab1149, SDK base 576ecbe6 and current working trees. The packaged SDK has not been rebuilt with this fix.

## 2026-11-22 Embedded Windows HDR preview

- WindowsHdrAwtPanel adds native FP16 scRGB preview to the SDK's main AWT panel. A separate disabled Win32 child HWND holds the SDL/D3D11 swap chain. OpenGL maps the completed linear AWT composition into the existing WGL shared FP16 target before the normal AWT encode/readback. Switching off, hiding the panel, peer replacement or context shutdown releases native output. A failed or unavailable HDR path falls back to AWT SDR.
- Selecting HDR (scRGB) in the scene's Game display output requests the live preview and persists the existing WorldSettings choice. Other selections use the SDR preview; the optional alternate LWJGL Canvas, other platforms and unsupported GPUs use SDR.
- Independent native probe using existing engine binaries on RTX 5080 passed AWT_HDR_CHILD_OK: the FP16 child output was visible and Win32 WindowFromPoint selected the original AWT canvas at desktop scale 125%. Full engine/SDK compilation, the new `awtHdrPreviewSmoke` task and editor-level verification were left to the user per request. Validate docking, HDR/SDR switching, resize and actual mouse gestures in the rebuilt SDK.

## 2026-11-22 Scene-authored game display output

- WorldSettings saves a standalone game output mode (Application, Sdr or Hdr). Missing fields use Application, preserving old scene behavior. The winning attached WorldSettings overrides the launch setting on the next SimpleApplication update. Removing the world or disabling scene services restores the launch setting. Merely loading an asset has no effect. HDR capability checks and SDR fallback remain in LWJGL3 and continue to use the shared FP16 path. This setting is independent of FPP enablement.
- Paired engine db8ab1149 / SDK 576ecbe6 working tree changes. Targeted Java 11 and native RTX5080 `TestHdrDisplayOutput --verify-world` passed WORLD_DISPLAY_OUTPUT_J3O_OK through the asset loader with J3O serialization, deferred activation, both output overrides and restoration. SDK targeted compilation and the EDT/persistence test passed POST_DISPLAY_SETTINGS_PASS.

## 2026-11-22 Scene-authored game display output

- WorldSettings saves a standalone game output mode (Application, Sdr or Hdr). Missing fields use Application, preserving old scene behavior. The winning attached WorldSettings overrides the launch setting on the next SimpleApplication update. Removing the world or disabling scene services restores the launch setting. Merely loading an asset has no effect. HDR capability checks and SDR fallback remain in LWJGL3 and continue to use the shared FP16 path. This setting is independent of FPP enablement.
- Paired engine db8ab1149 / SDK 576ecbe6 working tree changes. Targeted Java 11 and native RTX5080 `TestHdrDisplayOutput --verify-world` passed WORLD_DISPLAY_OUTPUT_J3O_OK through the asset loader with J3O serialization, deferred activation, both output overrides and restoration. SDK targeted compilation and the EDT/persistence test passed POST_DISPLAY_SETTINGS_PASS.

## 2026-11-22 Optional native Windows HDR display output

- Reminder requested by the user: when HDR presentation or Vulkan backend work resumes, point out the pending HDR checklist in RENDERING_QUALITY_ROADMAP.md. Windows OpenGL/D3D11 sharing has been implemented. Native HDR presentation remains a follow-up for the Vulkan renderer.
- Engine baseline db8ab11 plus the current working-tree changes. AppSettings.HdrDisplayOutput defaults off and is exposed in the desktop launch dialog. It requests FP16 scRGB presentation for standalone Windows LWJGL3 desktop OpenGL windows with gamma correction and an active HDR display. In unsupported contexts, after a failure, or when toggled off on the render thread, use existing SDR presentation and its dithering setting. See the embedded Windows HDR preview entry for the later AWT integration.
- OpenGL draws the final HDR blit directly to an SDL-owned D3D11 RGBA16F texture registered through WGL_NV_DX_interop2. The shared renderbuffer is locked for GL drawing and unlocked before SDL samples it for the scRGB swap chain. No per-frame pixel readback or CPU upload remains. Drivers without interop and interop failures use the existing OpenGL SDR path.
- Targeted Java 11 compilation including the dialog passed. RTX5080 Windows HDR native smoke verified HDR/SDR/HDR for the example in a window and borderless fullscreen, and for TestGame TestScene2 at the reported camera pose in both modes. An isolated SDL/D3D11 swap-chain readback confirmed a linear shadow input of 0.015 produced 0.04498 at reference white 3.0, and an 8x highlight produced 5.0977 with 1.779x headroom. These tests validate presented pixels and mode switching. Monitor-side visual results and transfer cost across hardware remain unmeasured.
- Shared-texture follow-up passed targeted Java 11 compilation and reproduced the previous FP16 ramp values and orientation on RTX5080. TestScene2 passed HDR/SDR/HDR in window and borderless fullscreen. Isolated HDR test passed resizing from 640×320 to 800×400. Injecting WGL texture-registration failure verified native OpenGL SDR fallback. Tests only read pixels in the isolated swap-chain probe. Interop synchronization time and other drivers remain unmeasured.
- Example: jme3test.post.TestHdrDisplayOutput, H switches output, Gradle :jme3-examples:hdrDisplayOutputSmoke runs --verify. Existing SDR sRGB and dithering regression smoke also passed. The Gradle wrapper encountered a denied cache lock, so local verification used targeted javac and the existing built dependency jars. Temporary harnesses and native probe are in sibling SDK build/hdr-presentation-check.

## 2026-11-22 User verification of SDR output dithering

- User confirms the optional SDR output dithering helps with the reported dark-patch appearance. This is a user-observed visual result; scope, elimination of all patches and performance were not measured. The option remains off by default.

## 2026-11-22 Authored root motion in J3O

- AnimationGraph v3 persists a skeletal joint or owner-relative node path for root motion. A configured graph starts on its composer's first logical update if no other action is active. Auto Apply moves the composer owner; Extract Only provides planar motion through AnimationGraphPlayer.getRootMotionDelta() or setRootMotionConsumer(), without moving the actor. Old graph versions keep their original startup behavior.
- Horizontal XZ motion and Y-axis yaw are extracted from base clips, removed from the pose, and transformed through static parent orientation and scale. Vertical pose, tilt and scale stay animated. Relative planar deltas accumulate across loops, share the 1D/2D sample weights, and crossfade between states. Pause, restart and explicit layer-clock seek add no displacement. Playback is forward only.
- Targeted Java 11 compile and ROOT_MOTION_J3O_PASS cover automatic startup after reload, 1D/2D, loop/turn composition, crossfade, pause/restart/seek, rotated and scaled rig parent, and linked and embedded clips. The extraction callback is covered with a movement-limiting test double; native physics collision still needs a project-level integration test. Paired SDK base 576ecbe6 and engine base db8ab1149, plus working-tree changes.

## 2026-11-22 Cartesian 2D animation blend and masked override

- AnimationGraph v2 adds Cartesian sample coordinates and a second Float parameter per state, plus one optional looping skeletal override. The Boolean gate fades the selected clip onto explicit joint subtrees after evaluating the base graph and its transition. Unselected joints keep the base pose and missing transform channels keep the base channel. No additive layer or root-motion extraction. Existing 1D graphs still encode as v1 and load unchanged.
- Playback and both additions use the existing AnimationGraphPlayer, including attached J3O graphs and SDK preview. Runtime applies authored Boolean defaults; SDK preview starts switches off. Source bases engine db8ab1149 + working tree and SDK 576ecbe6 + companion changes. Targeted Java 11 compile and MASKED_2D_BLEND_PASS verified J3O reload, 2D samples, fade in/out, masked/unmasked joint isolation, reset and v1 defaults.

## 2026-11-22 Cartesian 2D animation blend and masked override

- AnimationGraph v2 adds Cartesian sample coordinates and a second Float parameter per state, plus one optional looping skeletal override. The Boolean gate fades the selected clip onto explicit joint subtrees after evaluating the base graph and its transition. Unselected joints keep the base pose and missing transform channels keep the base channel. No additive layer or root-motion extraction. Existing 1D graphs still encode as v1 and load unchanged.
- Playback and both additions use the existing AnimationGraphPlayer, including attached J3O graphs and SDK preview. Runtime applies authored Boolean defaults; SDK preview starts switches off. Source bases engine db8ab1149 + working tree and SDK 576ecbe6 + companion changes. Targeted Java 11 compile and MASKED_2D_BLEND_PASS verified J3O reload, 2D samples, fade in/out, masked/unmasked joint isolation, reset and v1 defaults.

## 2026-11-22 Automatic LOD in J3O

- LodControl stores Desktop and Mobile start levels, both defaulting to 0 for new and older models. Android and iOS select Mobile. The start level is the finest allowed detail, clamped against the current mesh. Perspective uses the projected world size and orthographic uses the viewport scale. A mesh with no remaining LOD levels falls back to level 0.
- SDK conversion and manual generation attach a control to each geometry with usable levels. Java applications can load the J3O with AssetManager and attach it as usual. Run `:jme3-examples:automaticLodSmoke` for the near/far, platform selection, and J3O persistence checks. Targeted Java 11 compilation and AUTOMATIC_LOD_PASS verified. Implementation bases engine db8ab1149 and SDK 576ecbe6 with companion working-tree changes.

## 2026-11-22 Automatic LOD in J3O

- LodControl stores Desktop and Mobile start levels, both defaulting to 0 for new and older models. Android and iOS select Mobile. The start level is the finest allowed detail, clamped against the current mesh. Perspective uses the projected world size and orthographic uses the viewport scale. A mesh with no remaining LOD levels falls back to level 0.
- SDK conversion and manual generation attach a control to each geometry with usable levels. Java applications can load the J3O with AssetManager and attach it as usual. Run `:jme3-examples:automaticLodSmoke` for the near/far, platform selection, and J3O persistence checks. Targeted Java 11 compilation and AUTOMATIC_LOD_PASS verified. Implementation bases engine db8ab1149 and SDK 576ecbe6 with companion working-tree changes.

## 2026-11-22 Light intensity

- Directional, point, spot and ambient lights store a separate nonnegative intensity multiplier. The default is 1, including existing J3O assets. Forward and deferred lighting apply it to linear RGB after reading the authored color. SkyLight still uses its existing serialized intensity field. glTF punctual lights keep base color separate and retain the previous compatibility scale for rendered output.
- The SDK uses the paired engine API in the Light property sheet. The runnable `jme3test.light.TestLightIntensity` example changes intensity with +/−. `:jme3-examples:lightIntensitySmoke` exercises color and intensity persistence. Targeted Java 11 compilation and the example's verification mode passed. SDK OpenGL 4.3 readback matched pre-scaled RGB in Forward and Deferred. Compatibility bases engine db8ab1149 and SDK 576ecbe6 plus working-tree changes.

## 2026-11-22 LWJGL3 color buffer startup log

- Log the linear composition attachment format and the actual SDL/GL window RGBA channel sizes after the first successful blit and on format/context changes. Ordinary resizes with the same format do not repeat the message. No format or output policy change.
- Targeted Java 11 compilation and native hidden-window DEFAULT_SHADER_OUTPUT_PASS on RTX5080. Exactly one line reports linear composition=RGBA16F and window GL RGBA bits=8/8/8/0. SDK build/deployment did not run.

## 2026-11-22 Graphics API / RHI roadmap

- Added a pending UE4.27-inspired RHI checklist to RENDERING_QUALITY_ROADMAP.md. The renderer and FrameGraph submit through RHI; OpenGL and Vulkan backends own calls to LWJGL or another binding. Move existing OpenGL paths behind the boundary first, then validate Vulkan against the same scenes and passes. SDK AWT presentation is a separate acceptance item.
- Documentation only. No backend, runtime setting, compatibility revision or test result changed.

## 2026-11-22 External animation clip links

- J3O models loaded with AssetManager can associate a composer owner with one clip from another J3O or the source's entire library. BinaryLoader resolves links after deserialization. References persist as user data; resolved clips stay in a separate AnimComposer map and clone against each instance's joints. Direct BinaryImporter callers can invoke AnimationLinkResolver.resolveModel with the project asset key.
- Link validation rejects duplicate entries, direct/indirect cycles and incompatible skeletal paths/rest poses. Runtime logs and skips invalid branches, preserving independent clips. Whole libraries traverse nested references and deduplicate by source asset, composer path and clip name. Asset path, owner path and authored clip name are the persistent identity, so renaming them is a reference change. Same-rig transform tracks only, no humanoid retargeting or external morph tracks.
- AnimationLinkResolver.embed rebinds clips on a detached export clone, saves the same clip IDs as embedded tracks, and clears external animation references. Rig controls stay at their original nodes. The SDK provides editing and export commands, documented in its handoff. Implementation base engine db8ab1149 + this worktree, SDK 576ecbe6 + companion changes.
- Targeted Windows JDK 25 engine compile with --release 11 and headless J3O tests passed for nested/selectable references, cycle rejection and runtime recovery, clone isolation, reimport and embedded export. The test also bound independent Maya FBX action files from ufbx's fixtures to a model with skin controls below the composer; that export loaded from a directory containing only the resulting animation model J3O.

## 2026-11-21 Optional SDR output dithering

- AppSettings.SrgbOutputDithering defaults Off. LWJGL3 shader sRGB blit and SDK 3DViewer can opt in to a fixed 4x4 ordered pattern after sRGB encoding, within one 8-bit output code. Alpha and the linear image are unaffected. Separate scene preview option is off by default and applies live when shader output is enabled.
- Targeted Java 11 engine and Java 25 SDK compilation passed. RTX5080 native SRGB_PRESENTATION_GPU_PASS covered unchanged RGB/alpha in the presentation path, a quarter-code near-black input becoming a subpixel pattern when enabled, and a return to uniform black when disabled. This verifies output quantization only. Visible TestScene2 HDR comparison and SDK deployment remain pending.

## 2026-11-21 Windows active color mode follows fullscreen focus

- Read-only DisplayConfigGetDeviceInfo GET_ADVANCED_COLOR_INFO_2 on the single active display reports HDR user enabled throughout, with active color modes SDR/HDR/SDR for focus on/off/on in the same SDL borderless TestScene2 run. Bits per channel stayed 10; SDL HDR booleans stayed true and pre-swap ROI remained stable. Test exited cleanly. Log SDK build/hdr-window-comparison/focus-test/windows-color.log.
- The shortcut did not switch the saved HDR setting from the test harness. The explicit DisplayConfig setter returned Access Denied. No successful writer-side setting change. After the test, the HDR preference is still enabled and active output returns to HDR. This establishes a Windows-reported color-mode transition, not a monitor OSD or driver-cause measurement.

## 2026-11-21 TestGame fullscreen focus HDR comparison

- Isolated TestScene2 run at the user camera with SDL borderless 2560x1440 and a temporary desktop overlay forced focus on/off/on. SDL window/display HDR flags stayed true in all three stages. The pre-swap 240000-pixel ROI had 147635/147668/147632 exact-black pixels and mean RGB codes .611219/.611321/.611368; GL errors zero. The test exited normally.
- These values describe the SDL-reported HDR state and submitted framebuffer. Physical monitor OSD, panel output and compositor present mode were not measured. Temporary instrumentation and logs live in SDK build/hdr-window-comparison/focus-test; no product code, project asset or OS HDR setting changed.

- Follow-up full-frame capture on the same focus sequence found mean absolute RGB code deltas .0414/255 and .0380/255 across all 3686400 pre-swap pixels; luminance percentiles 5/50/95 stayed 0/12/30. AWT Robot produced an almost black first desktop capture, then .0716/255 across the unobstructed lower portions of the later pair. Those 8-bit PNGs do not verify the physical monitor appearance; user reports visible global contrast change. See SDK build/hdr-window-comparison/focus-test/whole.log.

## 2026-11-21 TestGame window and fullscreen HDR comparison

- Removed the temporary display diagnostic switch and startup log from LwjglWindow. TestGame VM options already contain only its two native-library settings.
- Ran both display modes with the user-provided pose in TestScene2 (SHA256 92f4902eae5ac0c245aa445ce6d442e9dcd21775ff16d837c841be14b51a093b). An isolated Main subclass kept scene initialization and TiledDeferredGPU, fixed the camera every frame, and captured the default GL backbuffer at frame 150, before swap. OpenGL 4.3, gamma on, 32 bpp, VSync off, MSAA off, 60 FPS cap. Window 1280x720 and SDL borderless fullscreen 2560x1440 both reported HDR=true.
- Both backbuffers showed the near-black patch. Scaled ROI grid x420..659/y225..474 at window coordinates: 2285 versus 2282 fully black samples out of 3780; mean channel difference 0.049/255. Desktop captures were occluded and excluded. This separates the GPU output evidence from the user's physical display observation without identifying the presentation cause. Valid captures are windowed-fixed-backbuffer.png and fullscreen-fixed-backbuffer.png in SDK build/hdr-window-comparison. No TestGame source/assets changed or SDK deployment.

## 2026-11-21 SDK 3DViewer and HDR diagnostics

- SDK requests 32 bpp with 8 alpha bits and uses RGBA8 AWT readback with either presentation mode. Targeted compilation and RTX5080 offscreen presentation smoke passed. Offscreen SDL reported requested 32, GL 8/8/8/0, XRGB8888 and HDR=true. SDK rebuild remains pending.

## 2026-11-21 Windowed 32 bpp default

- Desktop startup dialog offers 32/24/16 bpp in windowed mode. AppSettings now defaults to 32 bpp for standard SimpleApplication and SDK defaults. Explicit saved depths still apply. Fullscreen enumeration and renderer format negotiation are unchanged.
- User reports display-HDR dark patches disappear with fullscreen 32 bpp. Windowed 32 uses the existing renderer configuration for that setting. Targeted Java 11 compilation and 16/24/32 windowed settings save/load passed. Visible Windows HDR validation and paired rebuild remain pending.

## 2026-11-21 Start camera markers

- Start is a geometry-free serializable Node with a signed priority ID (default zero). Higher wins; ties use the last depth-first postorder entry. Camera world position, forward +Z and up +Y come from its world transform. Standard SimpleApplication SceneServices applies a newly winning Start before rendering, and keeps the camera untouched when no Start exists. Custom camera owners can use setStartCameraEnabled(false) and Start.applyToCamera(scene, camera).
- Targeted Java 11 core compilation passed. J3O round-trip, nested transform, priority/tie order, automatic selection, same-winner no-reset, and disable/re-enable passed in an isolated smoke test. The SDK has editor-only position and orientation markers. Native visible editor validation and full paired build/deployment remain pending.

## 2026-11-21 Histogram and film naming

- Exposure and tone mapping use descriptive UI, API, shader, and example names. The original serialized enum values and editor keys are migrated on load. New saves use the renamed settings. Targeted engine/SDK compilation, legacy J3O enum migration, and the Swing post-processing panel smoke test passed. Export the engine and rebuild the SDK together. No full build or deployment.

## 2026-11-21 TestScene2 black patches also reported in standalone game

- User reports black patches after loading TestScene2.j3o from the standalone game, in addition to SDK AWT Accelerated and Repaint modes. Turning off the monitor's HDR mode makes the patches disappear. Current project: `E:/MyWorks/JmonkeyProjects/TestGame`; verified Main loads TestScene2 and requests TiledDeferredGPU, leaving renderer selection to application settings. Current engine requests 8-bit SDR window output and defaults to ANGLE/GLES3. An ignored local probe under `build/testscene2-hdr` compiles with SDK JDK 25 and exported libraries. It runs the original Main with ANGLE or native OpenGL and captures the engine frame before final window presentation on Print Screen. The HDR parameter labels captures only. No visible HDR run or root cause confirmed. Project files and scene assets were not changed.

## 2026-11-20 compatible shader presentation / FSR publication revisions

- Engine implementation: 85039d25e10b7f5237cf39f084c0e62366483d1f on dev_fix_lightprobe_issue; SDK implementation: 6d2c12e1dcc5154e33f68fac118832cf4ab9052c on master. Documentation-only commits follow. Export/rebuild this pair together; validation limits below remain applicable. No full SDK deployment for publication.
- Generated SDK archives, extracted/exported libraries/templates and local build revision are excluded and retained locally. Render scale remains bounded to [.25,1]; the user has raised a separate .1-scale question, not modified in this publication.

## 2026-11-20 default shader presentation and FSR1/FSR2 upscaling (local source)

- Supersedes opt-in/default-Off notes below: AppSettings.ShaderSrgbOutput defaults true, including absent keys. LWJGL3 display/canvas composition uses owned float targets (RGBA16F/RGBA32F, RGBA8 compatibility fallback) and one final shader sRGB encode with hardware writes disabled. False selects hardware preference where available, retaining shader fallback. GammaCorrection still controls decoding/output encoding; raw OffscreenSurface and explicit targets are not automatically encoded. Other backends are unchanged. AwtPanelsContext application panels lazily inherit the policy; explicit panel overrides remain supported. SDK main AWT toggle defaults On; stored explicit Off remains a preview override, not a game window setting.
- Added UpscalingPass (FSR1/FSR2), UpscalingStage resolution contract and TemporalUpscalingBackend SPI. FPP scales scene/depth/velocity by the selected fraction, retains native output/GUI, initializes later effects at output dimensions, and uses phase order only while upscaling is enabled. No-upscaler insertion order is retained. Built-ins: temporal AA -10, scene HDR 0, FSR2 20, exposure 30, bloom 40, tonemap 50, spatial AA 60, FSR1 70. Custom effects must select the correct phase and return its dimensions. FSR2 bypasses TAA/FXAA without changing enabled preferences; changes/cuts reset histories. Off restores native scene resolution and AA. Removed filters are released from the bypass set.
- FSR1 uses AMD FP32 EASU/RCAS via j3md, after AA/Tonemap and before GUI/final encoding. Gamma-2 working values are internal; output returns to display-linear. FSR2 uses six AMD compute kernels plus a JME motion-validity/reactive adapter through LWJGL3 OpenGL43, before exposure/Bloom/Tonemap. Low-resolution unjittered current-minus-previous UV motion, matching perspective depth, FP32, no wave/FP16 path. Source alpha is resampled separately. Custom reactive/composition masks are optional render-size inputs; transparent-color difference/autogen capture is not integrated. Invalid motion is sanitized/reactive rather than reused. Sky/custom displacement/multi-layer alpha need broader quality evaluation; existing TemporalScene limitations apply.
- Official FSR1 source a21ffb8f6c13233ba336352bdff293894c706575; FSR2 source tree1680d1edd5c034f88ebbbb793d8b88f8842cf804. Reference GL port JuanDiegoMontoya/FidelityFX-FSR2-OpenGL treef188a0d839665cf110957c1510dfeba4e746aa98. MIT originals/notices retained in resource folders. Prepared YCoCg must be float, not unsigned normalized; fixed adapter formats against CPU/GL-reference contracts. Shader binding reflection is cached per program. Resize rebuilds shaders/history on the render thread; first-use/warmup and memory/performance require production evaluation. No Vulkan/RHI, GTAO, FSR3 or frame generation added.
- FPP now serializes explicitly configured color/depth formats, avoiding loss of SDK's RGBA16F preference when cloning/saving WorldSettings. Automatically negotiated formats remain null in saved configuration and are renegotiated on the loading GPU. No framebuffer/history objects are serialized. SDK stores Off/FSR1/FSR2, render scale and sharpness in editorOptions and the actual FPP filter. Standard SimpleApplication SceneServices restores that chain after a loaded scene is attached to rootNode, subject to existing enabled/manual-chain precedence. loadModel alone has no rendering side effects; window output policy is independent.
- Validation on RTX5060Ti/NVIDIA576.88/GL4.3/JDK25: 48 targeted core tests pass (FrameGraph, material watch, curved GI, temporal pose, default-setting persistence), plus UpscalingSettingsTest passes J3O format/algorithm/scale/AA and removal/re-add behavior. Native upscalingSmoke passes 4 render paths x 5 stages (FSR1, FSR2, FSR2 scale change, Off, FSR1 again), moving UV motion/disocclusion, all finite pixels, source alpha and native GUI size. Static-edge 64-frame warmup/32 samples: worst range .09375 at .5 scale, .068359375 at 2/3, below .25 in all 8 cases. This is a gross-discontinuity regression, not zero flicker/production quality certification. FSR2 backend constant/reset smoke passes. Existing temporalAASmoke and cinematicPostSmoke pass. Default presentation smoke passes raw window blit through a hidden drawable at 1x/4x MSAA, owned float target, encoded RGB and hardware sRGB disabled; AWT/FPP output on/off/on and resize checks pass.
- SDK independent changed-class compilation and HistogramFilmPanelSmoke/PostAntiAliasingSmoke pass: old defaults, FSR2 AA card bypass/restoration, scale and WorldSettings/J3O parameters. No full SDK build/export/deployment, real visible SDK scene verification, AMD/Intel or second-machine display test, skin/morph-specific FSR2 capture, or performance benchmark. Prior expanded-suite baseline failures remain documented below, not claimed fixed. Local evidence build/{upscaling-*,fsr2-backend-final,default-output-*,fsr-sdk-*,srgb-default-smoke} logs; require PASS markers, not exit code alone.
- Examples: TestUpscaling / :jme3-examples:upscalingSmoke; TestFsr2Backend / fsr2BackendSmoke (low-level diagnostic); TestDefaultShaderOutput / defaultShaderOutputSmoke [-PpresentationSamples=4]; TestSrgbPresentation / srgbPresentationSmoke. Source bases engine967c43bcc and SDKe18bf330 plus paired working changes. No project assets altered, no commit/push. Re-export/rebuild engine and SDK together before use; generated SDK archives/libraries/local revision remain untouched.

## 2026-11-20 explicit shader sRGB presentation (local source, opt-in)

- Added SrgbPresentation: owned linear RGBA16F composition target (RGBA32F fallback), non-sRGB RGBA8 encoded target, existing piecewise Blit shader RGB encoding/alpha preservation. Unsupported float color targets fail explicitly. No Tonemap/exposure/GI changes, no HDR10 output, no resolution reconstruction. Render-thread-only lifecycle; caller supplies tone mapping and composites UI/transparency before encoding. present() can draw to an explicit non-sRGB target; null is for backend owners without any later encoding stage, not application use inside LWJGL's automatic linear blit wrapper.
- AwtPanel.setShaderSrgbOutput(assetManager) opts into this composition/encoded-readback path; null restores constructor hardware-sRGB behavior. Default remains unchanged. Resize/switch redirects initialized FPP final targets through new setFinalOutputFrameBuffer/getFinalOutputFrameBuffer APIs, avoiding cached references to old targets. Existing FPP scene algorithms and parameters are unchanged. The native window already has an independent shader-encoding blit path; it is not modified or double-encoded here.
- Sibling SDK adds Shader sRGB output (preview) under Post processing, default Off, main AWT panel only. Editor option is saved/replayed with WorldSettings editorOptions; it does not configure a standalone game's window or serialize GPU buffers. Switching/closing scenes restores the appropriate preview selection. Engine/SDK must be rebuilt together; old SDK preview/material editors/thumbnail outputs otherwise retain their existing paths.
- Validation: Gradle core/desktop/examples compilation passed. :jme3-examples:srgbPresentationSmoke passed SRGB_PRESENTATION_GPU_PASS on RTX5060Ti/GL4.3/NVIDIA576.88, checks .18/.0031308/.5 RGB -> 118/10/188 within 2 codes, alpha .4 ->102, hardware-write flags, camera/framebuffer restoration, raw main-framebuffer output with hardware sRGB initially enabled (no double encoding; policy restored), resize, and AWT+FXAA FPP on/off/on pixels. Test runs offscreen with a non-visible AWT panel, not a complete native SDK preview. Earlier failed harness assertions/compilation were corrected; require PASS marker, not Java/Gradle exit alone. Log build/srgb-presentation-smoke.log.
- Three modified SDK classes compiled independently; the extended post-processing panel smoke test passed on Swing EDT with new toggle/default/tooltip and old AA/exposure controls. Logs build/srgb-sdk-{check,panel}.log. No full SDK build/deployment, real two-machine display comparison, high-resolution performance benchmark or FSR integration. No project assets modified, no commit/push. Source bases engine967c43bcc and SDKe18bf330 plus these local edits; previous validation limits remain.

## 2026-11-20 SDK anti-aliasing integration

- Sibling SDK now selects Off / FXAA / TAA in global FPP, persists the choice and filter parameters in WorldSettings, puts TAA first in single-sample HDR and FXAA after tone mapping. Engine TAA defaults and renderer code unchanged in this integration turn. Requires current uncommitted TAA implementation with SDK baseline 7e32d6a5 plus integration edits.
- SDK compilation and native UI validation are pending: isolated compilation missed a NetBeans dependency; retry was blocked by automatic approval review under the user's no-SDK-build instruction. Added SDK tests remain unrun. See sibling DEV_HANDOFF.md. No export, deployment, commit or push.

## Pending: code comment style review

- User requested a future review of comments introduced in previous AI-assisted edits. Match the surrounding author style; explain purpose, non-obvious reasons and constraints concisely. Remove template-like narration and redundant commentary without losing API/lifecycle requirements. This is a backlog item, not a completed repository-wide rewrite. Apply this style to new edits now.

## 2026-11-20 TAA silhouette stability correction (local source)

- Reproduced the user's edge jitter with a new continuous-frame static silhouette test. Earlier motion-vector, lifecycle and edge-coverage tests did not establish temporal stability.
- Resolve now reconstructs current color on an unjittered output/history grid. Foreground motion uses nearest-depth 3x3 selection; depth history uses the same selection and rejection reprojects the selected sample rather than the output pixel. Previous-depth rejection includes one RGBA16F ULP (render-target conversion can truncate). YCoCg clip bounds include a relative storage-precision allowance so nearly constant luminance planes cannot amplify half-float history error into large color jumps.
- No default history weight change. Rejected a larger 4x4 clipping neighborhood because it added samples without improving the measured result. Retained 3x3 clipping; reconstruction and depth/motion selection add texture reads compared with the original implementation. GPU performance has NOT been benchmarked for this correction.
- Added TestTemporalAA --verify-stability and Gradle temporalAAStabilitySmoke. Each of four render paths x two opaque velocity modes warms up 64 frames and measures 32 frames at 128x96. Assertion is per-channel range <= .25, with finite-output checks. This is a gross-discontinuity regression, not a zero-flicker quality guarantee.
- Measured original worst channel range 1.0, 1482 channels above .25; corrected range .18920898, zero above .25 in every stage. Native GPUScene and ordinary drawing passed. PBR initially gave exactly double the range because its default EmissiveIntensity is 2; stability-only fixture now explicitly uses intensity 1 for equal contrast, with the SAME threshold, and all eight stages pass. Default production PBR values are unchanged. Residual temporal variation remains; high-contrast HDR/motion quality still needs broader visual evaluation.
- Motion regression passed with Lighting + moving camera + MDI + compaction + Hi-Z (16 stages, native history and lifecycle); skin variant passed all 16 stages and lifecycle. Logs: build/taa-check/stability-before.log, stability-precision.log, stability-ordinary.log, stability-pbr-unit.log, motion-after-stability.log, motion-skin-after.log. Final changed Java sources pass javac --release 11. Actual Gradle rerun was not completed: sandbox invocation could not open the external Gradle wrapper cache lock; escalated shell exited 1 without compiler output. Do not label that attempt a successful Gradle build. The preceding Java 11 compatibility entry records the earlier successful Gradle build, before this shader correction.
- Engine implementation baseline remains 5bdf1e4e8 plus local TAA changes; compatible SDK baseline 7e32d6a5 remains unchanged. No SDK build/deployment, commit or push.

## 2026-11-19 Java 11 TAA source compatibility correction

- Fixed five Java 16 instanceof pattern-variable expressions introduced by the TAA work: RenderManager, TemporalScene and three TestTemporalAA sites. Use Java 11-compatible type checks and explicit casts; rendering behavior and project source target are unchanged.
- Earlier independent JDK25 javac checks did not specify the project's source/release level and missed this compilation defect. They were not evidence of Java 11 source compatibility. Future independent compilation must specify the module's configured source/release target.
- Validation: full core/effects plus the related examples passed javac --release 11. Actual Gradle 9.8 tasks :jme3-core:compileJava :jme3-effects:compileJava :jme3-examples:compileJava --offline --console=plain passed BUILD SUCCESSFUL (63 tasks:42 executed,21 up-to-date). Ran wrapper directly with JDK25 and a command-local org.gradle.java.home override; no global JDK or project target edits. Logs build/taa-check/{java11.log,gradle-java11.log}. No SDK build/deployment, commit or push; no additional GPU test was needed for this syntax-only correction.

## 2026-11-19 native-resolution TAA and selectable velocity passes (local source)

- User authorized TAA with reprojection and history clipping, without adding a full depth prepass. Added TemporalAAFilter (jme3-effects) first in a single-sample HDR FPP: Halton 8-sample jitter, current-minus-previous unjittered UV velocity, previous-depth rejection, YCoCg neighborhood history clipping and motion-dependent accumulation. This is an independently written initial implementation, not Epic source or the reference renderer pixel/quality parity.
- Defaults: basePassOutputsVelocity=true, translucentVelocityEnabled=true, translucentAlphaThreshold=.5, currentFrameWeight=.1. TAA is opt-in by adding/enabling the filter; existing applications do not automatically enable it. Base-pass mode writes velocity in GBuffer attachment 5 for deferred, attachment 1 alongside forward color. False selects a separate OpaqueVelocityPass. Transparent-bucket velocity is separately switchable and selects the nearest alpha-qualified layer; it cannot represent multiple blended depths. Bucket.Translucent remains after FPP and outside TAA. No new Depth Prepass.
- Built-in Unshaded, Lighting and PBR shaders have motion variants. Legacy forward MultiPass lighting uses separate velocity to avoid additive light passes summing motion. Ordinary geometry snapshots support rigid, packed morph and four-weight skin positions; capture occurs after controlRender updates, not in preFrame. Camera jitter uses a viewport-local clone and restores the original camera. Resize/path/root/camera changes and switches reset history; call resetHistory() for camera teleports/cuts. Filter removal cleans history and viewport hooks, including FPP.removeAllFilters(). Settings serialize; history does not.
- GPUScene follow-up completed: native rigid instances keep GPU culling/indirect/MDI submission with TAA. GPU-resident previous transforms and final visibility are compacted into matched previous/current attribute slots; separate opaque velocity reuses the same indirect packets. No CPU vertex snapshots or readback for registered native instances, including initial registration. CPU deformed-position snapshots for ordinary animation reuse buffers but can be expensive. Custom vertex displacement/materials need integration; legacy UseInstancing is explicitly rejected. Sky/invalid motion reject history. No claim of production performance, multi-layer transparency, temporal upscaling, FSR or full the reference renderer quality.
- Runnable example: jme3test.post.TestTemporalAA; Gradle task :jme3-examples:temporalAASmoke. Keys B=base/separate, V=transparent velocity, T=TAA enable, C=history cut. Direct --verify plus -Dtaa.material=Lighting/PBR, -Dtaa.deform=skin/morph, -Dtaa.camera=true exercises variants. JavaDoc includes Chinese step-by-step integration.
- Validation on RTX5080 / NVIDIA621.01 / GL4.3 / JDK25: full core (including plugins/tools) + effects + example independent javac passed; final changed-source javac passed. GPU checks passed four render paths x two opaque modes x transparent on/off; rigid, render-phase bone-matrix and morph deformation variants, Lighting+camera movement, PBR+morph, history cuts, camera restoration, disable/re-enable and remove-all/re-add. Diagonal edge coverage checks: raw 0 intermediate pixels, TAA 96 (Unshaded), 92 (Lighting+camera), 49 (PBR+morph). These are synthetic coverage tests, not a subjective all-scene quality guarantee. Existing TestHistogramFilmPostProcessing passed HISTOGRAM_FILM_POST_GPU_PASS with TAA absent. TemporalPoseTest numerical skin+morph test passed (1 test).
- Local ignored evidence: build/taa-check/{final-compile.log,gpu-final-current.log,gpu-skin-final.log,gpu-lighting-final.log,gpu-pbr-final.log,ue-regression.log}. Windows occasionally aborts processes with 0xC0000005; successful reruns were checked for PASS markers. Full Gradle suite and SDK build/deployment were not performed. Real scene ghosting/disocclusion, alpha-particle quality, high-resolution GPU/CPU cost and multi-viewport stress remain unverified.
- Source pairing: engine baseline 5bdf1e4e8 + these uncommitted engine changes; SDK baseline 7e32d6a5 unchanged. No SDK UI/WorldSettings integration for TAA yet, no SDK build/export/replacement, no commit/push. Existing GI/TestScene3 limitations remain unchanged.
- Native GPUScene validation: final full core/effects/example javac passed; TemporalPoseTest plus GPUScene eligibility/material-watch/settings tests passed 14/14 via JUnit. GPU checks passed Unshaded, Lighting+camera, PBR native moving instances; shared batches, cross-mesh MDI, command compaction, same-frame and history-two-phase Hi-Z; both velocity modes and transparent switches. GPU registration/visible-count assertions prevent an unnoticed ordinary-submission fallback. New/rebuilt batches, replacement, frustum reappearance, motion stop and TAA restart passed TEMPORAL_GPU_HISTORY_PASS. PBR+Morph and bone-matrix ordinary objects mixed with native rigid instances also passed. Logs: build/taa-check/gpu-native-{final,history,batched,pbr,morph,skin}.log.
- GPU history slots are stable for a batch lifetime; structural batch rebuild invalidates all affected slots rather than transferring history to reused indices. GPU commit runs once after all culling phases. Extra buffers release on TAA off or batch cleanup. Diagnostic frozen culling refreshes while TAA is active, and normal freeze behavior resumes when disabled. Existing GPUScene exclusions for skin/morph/transparent geometry remain unchanged; this is not new GPU skeletal batching. Large-scene frame cost and memory pressure remain unmeasured.

## 2026-11-19 temporal effects / Vulkan roadmap recorded (documentation only)

- User requested recording and publishing the agreed TAA/GTAO/FSR/RHI/Vulkan development order. See the final pending section of RENDERING_QUALITY_ROADMAP.md for dependencies, references and acceptance criteria. This is not implementation authorization.
- Start with necessary backend boundaries, then common temporal inputs/TAA, GTAO and FSR1 on OpenGL; complete Vulkan before official FSR2 integration, with FSR3 frame generation/presentation last. FSR2 itself does not generate frames. TAA reference: published reprojection and history-clipping techniques/public materials plus Three.js TRAANode as a supplement; GTAO: original paper/XeGTAO, with Three.js as a supplement.
- No source/API/runtime changes or build/tests for this documentation update. Compatible implementation pair below remains unchanged. Keep existing GI, performance and animation validation limits; this plan does not supersede them.

## 2026-11-19 compatible implementation revisions for GI/performance publication

- Engine implementation: 45b41e76afab9172c0932cf45518f7d8ac16587b on dev_fix_lightprobe_issue; SDK implementation: 89566b32 on master. Documentation-only commits follow this pair. Export this engine before rebuilding SDK; no full SDK deployment was performed.
- Focused engine publication tests passed 69/69. Expanded baseline failures and performance limits remain as recorded below. These implementation revisions supersede earlier working-tree pairing notes for this publication.

## 2026-11-19 FG/material optimization publication checkpoint
- FrameGraph still rebuilds declarations every frame and uses current callbacks/import suppliers. A per-graph LRU of at most 64 exact declaration plans reuses validated culling/order/lifetimes, including expansion prefixes. Changes to dependencies/access/version/export declarations revalidate; runtime resources, sizes and barriers are not cached. No public API or quality setting change.
- GPU Scene material watching folds hash and exact-value checks into one snapshot traversal, retaining mutable array/math/texture checks. Material sort-ID recomputation caches only texture-parameter membership; current texture/image IDs and original ordering formula remain unchanged. Clone/read/add/remove maintain the cache.
- Earlier expanded suite: 98 tests, 27 failures. Baseline-class rerun reproduced the same 27 failures (26 MaterialMatParamTest, one OpaqueComparatorTest.testSortByShaderDefines). These are not passing checks; no new failure names were introduced. Focused publication rerun passed 69/69 tests (FrameGraph, GPU Scene, sort cache, curved GI/page/wide sampling and AnimationGraph), BUILD SUCCESSFUL on JDK25/Gradle9.8 offline. Command: ./gradlew.bat :jme3-core:test --tests '*FrameGraph*Test' --tests '*GpuScene*Test' --tests '*MaterialSortTextureCacheTest' --tests '*GiCurvedReceiverTest' --tests '*GiPagePoolTest' --tests '*GiWideSamplingTest' --tests '*AnimationGraphTest' --offline --console=plain.
- Synthetic CPU checks: compile median 17.878 to 6.554 us; material-watch steady median 376.363 to 234.405 ns; sort-ID recomputation 67.562 to 9.254 ns. These are operation microbenchmarks, not whole-frame speedups.
- Frozen TestScene2 input SHA256 489048F8F77237B251E4CB012276243D40DF782365866F4AEE84E745101633C4; same saved GI/intensity/WorldSettings, 1280x720 offscreen TiledDeferredGPU, GPU Scene on, 1500 warmup/3000 measured frames, SDK closed. Three before/after FPS pairs: 130.158/132.415, 131.527/158.491, 259.955/260.556. Strong run-to-run variance prevents a stable whole-scene speedup claim. Prior runs using changing project assets are excluded. Local logs/harness remain ignored .gradle/perf-optimization; no universal 1000-FPS claim.
- Publication includes opt-in curved-receiver GI and zero-duration animation fixes documented below. Full SDK build/deployment and optimized four-path pixel comparisons were not performed. Preserve generated SDK archives/libraries/templates and local nbm.revision changes without publishing them. Source revision pairing will follow in a documentation commit.
## 2026-11-19 curved receiver correction is opt-in (supersedes automatic behavior above)
- User explicitly requested a compatibility switch. GiProbeVolume.curvedReceiverCorrection defaults false, including missing J3O fields; SDK GI properties expose Curved receiver correction. Off retains the prior plane projection, On enables the curvature-limited candidate. It is a per-volume runtime option, serialized in the scene, inherited by generated refinements, ignored by wide/surface layouts. No rebake or texture format conversion.
- Both SceneServices and SDK GiPreview forward the flag. GiProbeStreamer old overloads default false; explicit new overload and GiProbeSet.Entry allow manual use. Page/fallback metadata reserve bit1/128. Streaming toggles update a64-byte descriptor; baked SH/moments remain unchanged. Direct GiProbeData.bind keeps the old default; manual opt-in uses Entry/streamer.
- Validation: targeted core Gradle tests GiCurvedReceiverTest2, GiPagePoolTest2, GiWideSamplingTest1 passed, BUILD SUCCESSFUL. Includes parent/child persistence/reset and metadata on/off restoration with only descriptor uploads. SDK GiPreview/JmeGiProbeVolume targeted javac passed. Native actual TestScene2 off/on/off separate runs: Off and Off-again PNG hashes exactly match pre-fix baseline E01D73ECDA4DA1EB743504DF093BE63196E7598C65BE9BCEEE3E585923A0690B; On removes the arch strip. New runtime uses freshly compiled engine classes ahead of SDK jars. Earlier four-path candidate GPU checks remain applicable; TestScene3 is on user's other machine and cannot be tested here.
- Source pairing: engine1bce1b485 + working changes, SDK86db87e0 + GiPreview/property integration. Requires matching engine export/SDK rebuild. No full SDK deployment, scene writes, commit or push. Preserve concurrent animation/roadmap changes. Prior text describing automatic enablement is superseded by default Off.

## 2026-11-19 curvature-limited compact GI receiver-plane correction
- Local source fix on engine1bce1b485 / SDK86db87e0: estimate inverse-world-length normal variation from interpolated mesh normals and position derivatives once per surface. Limit only compact four-tap receiver-plane depth extrapolation over curved angular footprints; flat geometry keeps full correction. Heuristic footprint-turn fade1..10 milliradians; not exact curvature transport. Uses physical world distance so compact/full moment encodings share the gate. Eight neighbors/four moments, probability filtering, normal/spatial weights, stored SH/validity/sky composition and strict blocker rejection retained. No rebake or scene writes required.
- PBRLighting, Lighting and SPLighting pass the original geometry normal separately from the perturbed shading normal. Unshaded keeps its existing geometry-normal call. Two-argument custom shader entry remains available, with its supplied normal as geometry fallback; normal-mapped custom materials should use the three-argument entry. Flat-shaded geometry cannot provide smooth curvature and retains original behavior. Comments/usage updated in TestGiVisibilityFiltering.
- Candidate GPU checks on RTX5060Ti GL4.3 passed GI_COMPACT_VISIBILITY_PASS (values57,10,36,10,57,10,10), GI_CONFIDENCE_CONTINUITY_PASS, GI_CELL_CONTINUITY_PASS (maxJump2), GI_VISIBILITY_PASS including planar grazing/hotspot sweep. Covers four render paths and Lighting/PBR. Final production-source checks are recorded below after completion.
- Actual TestScene2 marked-arch capture removes the hard stripe; existing saved bake/placement/intensity retained. Fixed diagnostic exposure is shared between before/after, not a production brightening. Unclipped Sponza planar-wall ROI x150..1049,y80..259:41 changed pixels of162000, max channel delta1/255, mean.000101. Other curved details can change; no claim full-frame identical. Baseline/candidate full-scene GPU timer1200x640,60 warmup/180 samples:1.480ms/1.515ms, one sequential pair (not isolated GI nor SDK FPS), no zero-cost claim.
- Original TestScene2 SHA256970EFB0B7BBFC70A14D7D88CE6A27AFAA37CCA23159298488E3A50DB0D7FCD83 retained. TestScene3 unavailable on this machine; requested path from user. Cannot claim that real-scene regression passed or universal curved/thin-wall correctness. No full SDK build/export/runtime deployment, commit or push. Independent animation edits in current working tree are unrelated; preserve them.

## 2026-11-19 zero-duration animation pose fix
- AnimationGraph validation now accepts finite zero-duration clips; AnimationGraphPlayer samples zero-length states at time zero instead of dividing/modulo by zero. Looping/non-looping poses retain elapsed-time transitions and normal crossfades. SDK animation editor uses this shared engine player; no SDK UI workaround or asset modification.
- Targeted JDK25 compilation and all 10 AnimationGraphTest methods passed via a reflection test runner (build/animation-pose-check). New test covers single-key T-pose J3O round-trip, hold, timed exit and crossfade for both loop modes. No full SDK build/deployment, native AWT preview or user minotaur visual verification.
- Separate TestGame load failure: project.properties selects jme3-jbullet, while SDK runtime uses Minie 9.0.3. Log fails in JBullet MeshCollisionShape/BVH deserialize, then cascades to null controls. Align project physics library with SDK Minie before evaluating scene validity; no scene data removed and no project dependencies modified this turn.
## 2026-11-19 TestScene2 arch GI seam diagnosis (no production fix)
- User confirms newly regenerated J3O and identifies GI-only arch facets. Read-only local Scenes/TestScene2.j3o, SHA256970EFB0B7BBFC70A14D7D88CE6A27AFAA37CCA23159298488E3A50DB0D7FCD83; camera(7.4842,1.3443,-3.5689), direction(-.9641,.2559,.0708), FOV45. External GI/Streaming/136ecbbb-3f00-44e3-a857-4adff290b659.giprobe, stabilized=false. Original scene/stream not written.
- Isolated RTX5060Ti GL4.3 Forward harness uses SDK current runtime1bce1b4 and source shaders, saved GI intensity. Final comparisons use fixed diagnostic EV+5/ToneMap white .2 for visibility, not SDK exposure parity or production settings. Read final default framebuffer; initial captures mistakenly read FPP input and must not be used for display conclusions. Wait for published GI, inspect PNG/PASS rather than early zero-publication status lines.
- Reproduced marked hard bright arch strips. No normal map, L0-only irradiance and normalWeight=1 controls retain the strip. Runtime direct shadow disable also retains it (not a capture-shadow test). Bypassing compact distance visibility removes the strip but admits large light leaks: diagnostic only.
- Strong isolating control: in giCompactVisibility replace only tapDistance=min(tapDistance,distanceToProbe*numerator/denominator) by unchanged distanceToProbe. Hard strip disappears while existing SH, probe placement/validity, spatial/normal weighting, four moment reads and probability filtering remain. Using shading normal instead of geometric plane changes seam into speckled transitions; reject as a repair. This implicates discontinuous receiver-triangle plane extrapolation on curved geometry as the marked strip trigger, not proof of all GI error causes or physical correctness of the no-plane output.
- Do not remove plane correction wholesale: previous analytic grazing-plane and actual wall regressions require it. Next correction must preserve eight neighbors/four reads, blocker tests, Sponza walls and TestScene3 while establishing a bounded/smooth curvature-safe correction. No production shader/API/SDK change, no rebake, no full SDK build or deployment. Diagnostic harness, shader overrides, outputs and logs are ignored .gradle/arch-artifact-check/{base,nonormal,nonormalweight,sh0,novis,smoothplane,noplanebias,noshadow,nogi}.*. Compile/runtime source launcher only, no committed new feature.

## 2026-11-19 compatible publication revisions
- Engine implementation: fbc68bd0d on dev_fix_lightprobe_issue; SDK implementation: dc5d1ec2 on master. Use this pair for WorldSettings, histogram and film post-processing and preceding sky composition changes. Documentation-only commits follow. Validation limits below remain applicable; no full SDK build for publication.

## 2026-11-19 publication checkpoint
- Publish current WorldSettings, editor lifecycle and histogram and film post-processing source changes together with the existing sky-composition commits. Validation and limitations are recorded below; no full SDK build or deployment for publication.
- SDK also includes binary Unity input diagnostics and conversion load-failure handling. Generated archives, extracted libraries/templates, crash logs and local build revision changes are excluded.
- User IDE startup used Android Studio Java 11 despite Gradle using JDK25; runtime selection needs JDK25. IDEA module tree recovered after Gradle synchronization; no IDE configuration was changed.

## 2026-11-19 sky composition source pair
- Engine implementation: f783330fb4496181e7dd75064dd7a9ce8c56907f; SDK implementation: 848feb9ac874c3d02267de67f9dc91a1c436760d. Local commits only; no push or SDK deployment. Documentation-only commits may follow.

## 2026-11-19 selectable sky composition; total diffuse is the new bake default
- User requested two modes with total diffuse preferred. GiSceneBaker.Settings.separateSky now defaults false: sky/background is included in total irradiance, no sky-visibility texture is stored, and runtime sky diffuse is replaced inside resident valid volume coverage. Outside the volume, disabled GI or missing data retains sky fallback; sky specular is independent. True preserves the separated bounce/visibility path. Existing assets retain their format and require a rebake to switch; no relabeling/conversion.
- Total coverage no longer falls back to unoccluded sky solely when directional weights become zero. Invalid/no-support regions still allow missing-data/adaptive fallback. Multi-bounce captures suppress live sky where previous total irradiance already includes it; separated capture behavior stays unchanged. Capture sky pixels apply SkyLight intensity/diffuse/enabled state once; surface pixels are not rescaled. Checkpoint identity bumped to sky-total-v3 to reject old captures with different sky scaling.
- SDK Bake GI exposes Separate sky visibility (default off). Tooltip/source comments explain replacement vs separation and required rebake/save. New verification task skyTotalVolumeCompositionSmoke reuses TestSkyVolumeComposition; old sky test explicitly opts into separation. No full SDK build, runtime JAR replacement or restart.
- Validation on RTX5080 GL4.3: SKY_TOTAL_COMPOSITION_PASS cases=288 fallback=6; SKY_VOLUME_COMPOSITION_PASS cases=288 directional=6 (Lighting/PBR x four render paths). Existing GI_COMPACT_VISIBILITY_PASS and GI_MULTIPLE_BOUNCES_PASS passed. Six JUnit tests passed (capture intensity/toggle, sky serialization/isolation, lifecycle). Targeted JDK25 engine/example and SDK action compilation passed; Gradle full suite was not run.
- Original Sponza_1.j3o unchanged. Fresh 512-probe, capture64/radiance1024/visibility16, one-bounce, sky intensity1 candidates saved/reloaded at build/Sponza_1-total-sky.j3o and build/Sponza_1-separated-sky.j3o. Texture bytes1121480 vs1159568. build/sky-mode-{sky-only,separated,total}.png use exact known corridor camera, GI intensity1, directional disabled at display, same fixed ToneMap11.2. These dark captures are controlled composition comparisons, not SDK exposure parity or a claim that all lighting defects are fixed.
- Original TestScene3 fixed-view captures using pre-change and new shader are byte-identical: SHA25676e3fd030f0e5e72de6c48d50bead12c648b52c12ca5652cd0dcc50eaf24d4b4. Eight-neighbor/four-moment-read runtime remains unchanged. No blanket all-view regression claim.
- Remaining: no-GI fallback still has no distance-field sky occlusion; capture surface skylighting on the first pass is still the existing raster approximation. Total composition prevents an extra live sky diffuse term but is not a new physically complete transport solver. Dynamic sky changes need total-mode rebaking. Separate source revisions recorded after the scoped engine/SDK commits; preserve concurrent WorldSettings/the reference renderer post work.

## 2026-11-19 histogram and film SDR exposure / Film / CombineLUTs (working tree)
- Added AutoExposureFilter.Mode.SceneHistogram with brightness limits (.03..2), configurable log histogram (-8..4), soft adjacent bins, 18% grey and linear/exponential transition (1.5 stops). In this mode Speed Up means brighter scene / lower multiplier; Legacy retains old direction and multiplier EV bounds. Portable 32x32 metering differs from UE compute histogram; no EV100 camera, pre-exposure or metering mask.
- ColorGradingFilter now uses the viewport FrameGraph. Neutral/Filmic retain their prior equations; Curve.FilmLut adds AP1/D60 film response with .88/.55/.26/0/.04 controls, glow/red shaping, blue correction, bright saturated gamut expansion, Bradford white balance, grading gamma/offset and tonal gains. CombineLUTs generates a 32^3 log-input atlas only when parameters change; ApplyColorLUT samples it into linear SDR, alpha preserved and framebuffer encodes sRGB once. LUT GPU state is never serialized and is freed on cleanup.
- Optional external N*N by N LUT (16/32/64) via setColorLut: raw Linear texture data whose RGB values represent sRGB display colors; blends during LUT generation. SDK exposes procedural controls, not an external-LUT file picker. Tint is approximate; full per-range saturation/contrast/gamma/offset vectors and HDR/PQ output are absent. This is histogram and film SDR, NOT pixel-identical UE or full ACES output-transform parity.
- SDK Exposure adds scene histogram toggle, brightness/log ranges/percentiles/transition; ToneMap adds Film / combined LUT toggle/curve/white balance/gamut controls; Combine LUTs section adds gamma/offset and tonal gains. All numeric settings round-trip through existing WorldSettings editor options. Old scenes default to old modes; explicitly enable HistogramExposure and FilmLutTonemap to opt in. Inapplicable controls are disabled. No full SDK build/deployment/restart or push.
- Validation: targeted JDK25 filter/example and SDK class compilation passed. Native RTX5080 GL4.3 legacy CINEMATIC_POST_PASS; the histogram and film example GPU smoke test passed for 1x and 4x MSAA, with exposure direction, grey/black/HDR, alpha, LUT insertion/removal, FPP detach/re-attach and serialization. Final 1x adds saturated RGB checks. No side-by-side same-scene UE image comparison or measured performance claim. Initial command processes intermittently crashed 0xC0000005 and were retried.
- Runnable example: jme3test.post.TestHistogramFilmPostProcessing, --verify for offscreen numeric checks; -DhistogramFilm.samples=4 for MSAA. Non-verify demo varies HDR background luminance. SDK tools/tests/the post-processing panel smoke test passed on EDT (independent headless Swing test, -Xint retry); checks legacy/new control enablement and resource lookup, not full NetBeans integration.
- Source pair: engine base a0d07893a + this working tree; SDK base d8a6ff1f + working tree. Preserve concurrent GI/SkyLight/Unity edits and earlier WorldSettings work; not part of this feature validation. TAA and Lemur/dual-GUI/Agent backlogs remain separate pending work.

## 2026-11-19 Sponza_1 sky diffuse toggle follow-up
- User supplied Models/glTF/Sponza_1.j3o. Read-only load confirms ready SkyLightControl/SkyLight, enabled diffuse, saved sky intensity 0.1 (screenshots show 1), enabled DirectionalLight, separated-sky GI512/intensity5 and the same c420bc95 stream. WorldSettings editor options: FilmicCurve1, ExposureMax4, Enabled1. Original files unchanged.
- UE reference M:/Sources/StarEngine/Engine/Shaders/Private/ReflectionEnvironmentShared.ush:38 GetSkyLightReflection explicitly samples a roughness-selected sky cubemap mip; UE SkyLight is not diffuse-only. JME PBRLighting.frag:84 and :90 likewise have separate diffuse and specular terms; Diffuse enabled does not disable specular.
- Diagnostic SkyGiComparison compiled/runs pass with Sponza_1, directional disabled, GI disabled, sky forced1, fixed ToneMap11.2, known corridor camera. build/sky1-corridor-specular.png and -both.png confirm the independent contributions, but do NOT match SDK screenshot exposure/camera or reproduce its full brightness. The first central-camera guess hit a wall and must not be used as an atrium comparison. Missing runtime sky occlusion remains unresolved; no production implementation or SDK deployment this turn.

## 2026-11-19 SkyLight-only brightness audit (not repaired)
- Source confirms SkyLight has no distance-field occlusion binding. ProbeSampling initializes sky diffuse visibility to one; without a bound GI volume it remains unoccluded. GlobalDistanceField is CPU-composed/uploaded and is not connected to EnvironmentLighting. Do not describe the requested DFAO feature as implemented.
- GiBakeJob forces GiEnabled off on the first capture pass. Later GiBakeBounce captures explicitly reset sky visibility/bent moment. This leaves surface sky illumination unoccluded during capture; excluding sky-background pixels does not correct illumination already reflected by those surfaces. Direct sky and reflected sky are distinct paths, not inherently a duplicate term.
- Fresh original-file audit after logical/geometric update on 2026-11-19: E:/MyWorks/JmonkeyProjects/TestJmeNewFeature/assets/Models/glTF/Sponza.j3o has DirectionalLight, RigidBodyControl and separated-sky GI (512 probes, intensity 10, stream c420bc95-5168-44c5-9e88-c5ebe4db7aa1), but no SkyLight or SkyLightControl. Current log: build/sky-brightness-audit-current.log. Requested the user's current SkyLight scene be saved, or its actual path supplied.
- build/sky-compare-sky.png is black. The prior sky/gi1/gi10 captures do NOT establish SkyLight behavior: the loaded scene contains no SkyLight. Do not use their PASS marker as evidence of correct environment setup or an SDK brightness reproduction.
- No engine/SDK implementation, original asset, intensity or exposure changes in this audit. Runtime/bake occlusion implementation and controlled visual regressions remain pending; preserve the eight-neighbor GI and TestScene3 constraints.
## 2026-11-18 scene-owned FPP and editor lifecycle (working tree, not deployed)
- Paired bases: engine a0d07893a, SDK d8a6ff1f. New WorldSettings control snapshots serialized FPP configuration and editor options; no GPU histories are serialized. SimpleApplication SceneServicesState uses cached discovery, highest priority (ties traversal order), one main viewport chain, manual FPP precedence, and releases on disable/detach/cleanup. Loading alone has no viewport side effects: attach the loaded J3O to rootNode. Filter classes/assets must ship with game.
- SDK explicit global post-processing edits snapshot configuration into active root WorldSettings and mark scene dirty; normal J3O save retains it. Scene switch rebuilds preview defaults/settings and independent histories. Exposure bounds replay independent of option insertion order. Old scenes retain default preview unless edited. SDK currently reconstructs its known editor chain from options; arbitrary externally authored filter chains are not editable through this panel.
- Preview environment changes now use scene-owner checks on render queue, clear on scene close, and reset sky/camera buttons. Thumbnail probe cache is separate. Removed asynchronous preview sky/probe completion races.
- Visualize adds independent ReflectionProbe/Directional/Point/Spot gizmo switches (session scope, default visible). Hidden markers detach from tool tree/picking without disabling actual lights. Marker iteration only when visibility mask changes; new markers apply current mask.
- DPI mitigation initializes AWT toolkit/display transform before native renderer startup and logs transform; no fixed scale override. Intermittent Windows startup behavior still needs actual repeated SDK launch verification.
- Validation: JDK25 targeted compilation of 4 engine classes, example and 5 changed SDK classes passed (no full SDK build). TestWorldSettings --smoke passes WORLD_SETTINGS_ROUND_TRIP_LIFECYCLE_PASS: binary round trip, independent filters/clones, unchanged-config reuse, disable, manual precedence, detach. Native --verify attempted but blocked before rendering by native extraction directory safety rejection; one normal JVM attempt also exited 0xC0000005. No native visual success claimed. No SDK replacement/restart, no commit/push. Preserve unrelated generated archives/project.properties.
- Performance investigation paused at user request to resume features. Two JFR recordings under SDK build/ show AWT transform/readback and FrameGraph compile hotspots; second contained active GI baking confirmed intentional by user, not evidence of leak. SDK log confirms RTX5080. FPP off changed little; cap120 failure not established. Need idle no-bake controlled capture if resuming.

## 2026-11-18 four-read visibility repair (working tree)
- Replaced compact merged-moment visibility with bilinear filtering of four independent probabilities. A foreground/background mixture no longer manufactures variance that makes it fully visible. Retains eight neighboring probes and exactly four moment texture reads; no density/bake/intensity/exposure change.
- Added one-sided receiver-plane depth bias using position derivatives, computed once before volume coverage branches. Material normal maps still drive SH/material response, not the query plane/bias. Never extend the comparison depth or discard horizon taps. One binary16 relative step (1/1024) absorbs stored-depth rounding. This avoids the raw PCF grazing-plane regression and projected-PCF speckles. Wide/surface filters keep their prior behavior.
- Strengthened TestGiVisibilityFiltering compact mixed-depth assertion and documented usage. Old shader FAILS [57,10,57,10,57,10,10]; final PASS [57,10,36,10,57,10,10] on Lighting/PBR x Forward/Deferred/TiledCPU/TiledGPU. Final confidence and cell-continuity native tests PASS (max adjacent jump2). Direct JDK25 source entry used with source resources/current SDK jars; Gradle tasks and full SDK build were not run. Logs .gradle/gi-edge-{old-test,final-test,final-confidence,final-cell}.log. Check PASS markers, since render-thread assertion failure may still return process exit0.
- Actual project Sponza original external-stream bake retained. .gradle/gi-edge-final.png removes the reported large diagonal wall facets with occlusion enabled, unlike earlier novis diagnostic. Arch capture .gradle/gi-edge-final-arch.png retains some geometry/lighting segmentation; this is not a blanket claim that all curved-surface or dark-region artifacts are solved. No local TestScene3 asset was available for prior-machine scene regression. User SDK visual acceptance remains pending.
- Fixed 1200x640 wall-view RTX5060Ti GL4.3 GPU timer, GI20/exposure+.5/FPP, 60 warmup then180 measured samples: old2.201ms, final2.517ms (single sequential pair, scene GPU interval, not isolated GI or SDK FPS). Four reads are unchanged but extra plane math costs time; do not claim zero performance cost. Harness .gradle/GiEdgeBenchmark.java is a local ignored diagnostic.
- This remains an approximate angular visibility filter: one-sided bias may admit thin geometry at grazing angles, stabilized mode already retains a5% fallback. Full blocker and analytic-plane tests pass, not universal thin-wall correctness. Original J3O/GI assets, SDK and local gradle.properties proxy remain untouched by this fix. No commit/push/deployment. Engine base17df591af/current SDK14dadd89 runtime used; rebuild engine resources for SDK adoption, user requested no SDK build.
## 2026-11-18 current 8x8x8 Sponza angular-edge investigation (not fixed)
- User reports large diagonal lighting facets at wall camera (-7.4298,8.1780,1.1773), direction (.6886,-.0958,-.7188), FOV45, Forward, GI20, exposure+.5. Reproduced with project Models/Sponza/Sponza.j3o and its external stream 50dcb4b7-4e54-4e8f-8833-d1b8148c3e09. Wait for SceneServices GI streamer publication before capturing; early screenshots are misleadingly GI-free.
- Local ignored .gradle/GiEdgeCapture.java uses current SDK runtime jars plus engine source shader resources, native RTX5060Ti GL4.3, GPUScene disabled, original model untouched. .gradle/gi-edge-base.png reproduces facets. nonormal and noshadow controls retain them. novis (compact visibility=1 diagnostic only) removes them; user accepted its smooth appearance, not an authorization to remove occlusion.
- Four-tap unprojected PCF (evaluate each probability then bilinearly interpolate) reduces wall facets, but FAILS existing giCompactVisibilitySmoke analytic grazing plane: values [57,10,36,10,19,10,10], planar case19 instead of57. Reject this candidate; do not weaken test. Smoothstep moment interpolation still retains large facets. No production shader changes made. All overrides under ignored .gradle/gi-edge-* only; no SDK build/deployment or bake changes.
- Root cause is narrowed to compact visibility filtering; robust correction remains pending. Preserve eight neighbors/four reads, blocker rejection and near-plane illumination. User explicitly rejects increasing probe density or sixteen reads. Two smooth screenshots are diagnostic controls, NOT evidence of completed repair.
## 2026-11-18 paired source revisions

- Engine: `caa5af33978f9818516485d86134aa49a6db5461` on `dev_fix_lightprobe_issue`.
- SDK: `42ef57e85ca789daaf92625f7dd07de07889f2f0` on `master`.
- Use this source pair for the changes below; documentation-only commits may follow. Full SDK integration/build verification is still pending, as documented below.

## 2026-11-18 fork publication and user visual feedback

- This publication includes the current engine source changes, exposure filter, shader-node resources, GI continuity changes and their documented checks. Historical uncommitted labels below describe earlier checkpoints.
- The user accepted the marked Sponza view with the current-scene single-bounce rebake as visibly smoother. Capture resolution 128 and 8192 radiance samples were used; the runtime remains eight neighboring probes with four distance taps. This does not certify all views or TestScene3 visual regression.
- The user will compare baking quality settings. No controlled 64/1024 versus 128/8192 experiment has established that sample settings alone caused the original dark region. Original project assets were not overwritten; diagnostic scenes/images under build are local artifacts and are not published.
- No full SDK build is performed for publication. Exact engine/SDK source revision pairing will be recorded in a following documentation commit; existing validation limits below remain applicable.

## 2026-11-18 marked-wall one-variable controls and capture reference
- New local viewer build/gi-black-region-report.html compares isolate-current/normal/material/sh0/spatial/constant/backface-neighbors/fresh1/fresh3.png at exact view3 camera. Brightness slider is viewing-only CSS applied equally, not production exposure. Normal-map control had a native process launch crash and was retried; require image/PASS marker, not scheduled run alone.
- Bypassing receiver reflectance/AO, SH direction bands or compact geometry/visibility weights does not eliminate the marked dark wall. Replacing EACH probe irradiance with constant RGB.01 does. User singled out constant diagnostic as smooth; explained it also removes real spatial/directional variation, not just shadows. This locates a major contribution in baked spatial energy, not proof of physical incorrectness. No diagnostic override is production code.
- ProbeRegionAudit: central eight probes valid, closed-solid inside=false. Nearby bright probes1245/1414/1596 yield208/225/246 backface hits of256. Two lie at y3.2555, about.069 below open floor null_9 at y3.32424. Transforms positive scale(.008), Back culling. Classifier intentionally does not infer solids from open sheets. High backface ratios alone do not establish invalidity; excluding just these three in RAM does not remove dark region. Logs probe-region.log, probe-region-detail.log.
- Fresh capture128,16,384 cosine directions toward(-1,0,0): shadowed direct integral/SH reconstruction at1258=.001700/.001694,1427=.000598/.000626,1440=.000463/.000475 (red). Low energy precedes SH. Disabling capture shadows raises energy but is NOT a repair. Stored vs fresh values differ; historical settings are incomplete, so no stale-data bug claim from this alone. build/probe-capture.log.
- Independent CPU ray control: scene materials replaced by opaque white Lighting, primary rays respect backface culling, interpolate vertex normals, ray-trace sun visibility;4096 samples. CPU1258/1440/1245=.0170/.00945/.07065 vs GPU white capture=.03040/.01140/.08321. GPU brighter at these points; no evidence of catastrophic blackening by shadows in this control. Not original-material ground truth: cutouts made opaque, finite sampling/bias differ. No global correctness claim. build/probe-oracle.log.
- Rebaked identical13x13x13 layout with same offsets/valid flags to build/isolate-bake1.j3o and isolate-bake3.j3o ONLY. Capture128,radiance8192,distance16x16/64,original lights,shadows on,2197slots/2196valid,eight neighbors. Both SPONZA_BAKE_PASS. Fresh1 vs fresh3 holds settings fixed except bounce count; comparison with historical bake changes other settings too. isolate-fresh1/fresh3/fresh3-arch.png: three bounces soften/fill wall distribution but full hard-block acceptance unproven. Never promote constant-energy/no-shadow tests as final fix.
- No production shader change this continuation; previous compact confidence correction retained. Engine baseline420bd4c22 plus prior edits; SDK unchanged/not built/deployed. Original assets/stream untouched. Build artifacts local, not Git handoff. Remaining root cause and full smoothness acceptance open.

## 2026-11-18 compact stabilized visibility continuity (working-tree fix)
- User requires smooth transitions, accepts darkness, rejects 16-tap cost and TestScene3 regressions. Found a reproducible plateau in stabilized confidence: visibility cubed, then low-confidence squared again, makes partial visibility behave almost like binary probe selection. Compact stabilized mode now uses normalWeight * mix(.05,1,visibility), retaining the pre-existing fallback policy with a continuous linear ramp. Four moment reads, eight probes, SH window/bake/intensity unchanged. Strict mode and wide/surface modes keep their old weighting. This changes local contrast and can increase leakage versus aggressive weight crushing; it is not a proof of exact thin-wall occlusion.
- New runnable regression: gradlew :jme3-examples:giConfidenceContinuitySmoke (same TestGiVisibilityFiltering entry, gi.test.confidenceSweep=true). Sweeps 33 probabilities with unequal probe energies, fixed receiver/probes, Lighting and PBR on Forward/Deferred/CPU/GPU tiled. Old shader FAILS dark-plateau assertion: values10 through ~40% visibility, then steep rise; new all8 scenarios PASS values12..45, max adjacent jump2. Old test process exits0 despite render-thread assertion; inspect marker/log, not exit status alone. Logs build/smooth-baseline-confidence.log and smooth-final-confidence.log.
- Other GPU validation: GI_COMPACT_VISIBILITY_PASS and GI_CELL_CONTINUITY_PASS in smooth-final-blocker/cells.log. Matched 1080p arch performance: 1.680ms vs restored four-tap1.679ms, no added sampler cost (total scene GPU time, no FPP, 60 warmup/180 frames). Targeted JDK25 compile passed. No full Gradle/SDK build; new Gradle registration not executed, equivalent direct native entry was executed.
- Actual-scene diagnostics: Sponza original views1/2/3/4 captured, arch stair-step contrast substantially reduced; low-energy dark regions remain. TestScene3 primary wall, explicit contact camera(30,22,8)->(21,4,32), backside(-19,27,43)->(-4,12,19) retain smooth surfaces without PCF radial patterns. Artifacts smooth-continuous-arch/wall.png and smooth-final-view1/view2/contact/back.png. The intermediate smooth-continuous-contact/back captures mistakenly had a later explicit camera override and are primary-view repeats; use smooth-final-contact/back instead. Screenshots use fixed diagnostic exposure for comparison, not a production exposure increase. Harness disables scene services and binds GI manually; full SDK parity/final user acceptance is NOT established. Do not claim every dark region is corrected.
- SH investigation: independent analytic linear and quadratic radiance hemisphere integrals validate projection at512 directions, max error1.72e-6. Added IrradianceShTest.directionalAndQuadraticRadianceMatchAnalyticIntegrals; JUnit all3 tests PASS (build/sh-analytic.log). Actual Sponza2196 valid probes x512 directions xRGB audit: 3,373,056 values; rawSH negative306,570 (min-.0027586), existing windowed negative129 with min-4.58e-9. Thus raw SH ringing exists, but substantial negative clipping after the accepted window is not supported as the remaining hard-block cause. CPU audit is not a full GPU/bake-independent correctness proof. build/sh-audit.log; original source files untouched.
- Rejected additional candidates: enlarged normal bias and depth-curvature hybrid PCF; no joint acceptance. Keep all build-only overrides out of SDK. The production patch changes only compact stabilized weighting, its usage docs and regressions. Engine baseline420bd4c22; SDK source/API unchanged, requires rebuilt engine resources when user later updates SDK. No SDK build/export/deploy, commit/push, or original scene/stream writes. Remaining wider quality backlog (bake energy reference, sky/capture-shadow audit) remains open.

## 2026-11-18 cubic-filter rejection, rollback and remaining dark-wall audit
- Supersedes the sixteen-tap working-tree entry below: user rejected the 1.656 -> 2.558 ms cost and the remaining view3 dark arch. Restored compact giCompactVisibility exactly to the four-tap baseline. Accepted diffuse SH window remains unchanged. Eight neighbors; no distance cutoff, brightness floor, or original bake changes.
- Matched rollback GPU timing is 1.679 ms (same 1920x1080 arch, no FPP, 60 warmup/180 measurements; total scene rendering, not isolated GI). build/review-rollback-perf.log. Compact visibility and cell continuity GPU checks pass: review-rollback-visibility.log and review-rollback-cells.log. TestScene3 rollback PNG is byte-identical to review-test3-before.png, SHA256 454f7e2c2a0843f7ff83a5a274153a45cc078e46040a87335508d7efe863112b. No full SDK build/export/deployment.
- Latest target camera is view3: position(3.0116,4.6858,4.3861), direction(.9286,.0166,-.3706), FOV45. Diagnostics disabling the compact normal gate, confidence crush, nonlinear irradiance blend, visibility, all geometry weights, and finally using L0-only trilinear interpolation do NOT eliminate the broad dark arch region. Unit-irradiance output using original valid support covers the wall continuously. AO bypass also retains the dark region. Therefore all-zero weights are not established as its cause; runtime weight tuning alone is insufficient evidence of a repair.
- Ignored WeightAudit.java raycasts 16 pixels around the target. Example pixel(840,240), world(10.4177685,5.2201576,2.864627), normal(-1,0,0): all eight neighbors valid. Probe indices1258,1259,1271,1272,1427,1428,1440,1441; L0 red energy approximately .000194,.000276,.0000954,.000503,.000119,.000290,.0000518,.000464. Raw directional CPU values are unwindowed, NOT the final filtered GPU value. Four probes lie behind this wall's tangent plane. Full record build/review-weight-audit.log. Different baked energies are established, but their physical correctness is NOT independently verified.
- Rejected four-tap PCF without plane correction: improves Sponza arch steps but introduces pronounced TestScene3 radial patterns (review-pcf4-test3.png). Removing gates/crush, smoothstep angular interpolation, and derivative variance augmentation did not establish a joint scene fix. All candidates stay only under ignored build/review-* and MUST NOT be deployed.
- Distance clarification: compact mode samples only eight cell corners with trilinear weights, not arbitrary distant probes. Angular resolution/grazing incidence can amplify visibility errors. Adding a hard radius cutoff would create another discontinuity and does not address the measured low baked energies.
- Remaining: black-region acceptance still FAILS. Audit capture radiance/visibility at the identified probes against an independent reference, including separated-sky contribution and capture shadows; preserve actual SDK lighting parity. Do not claim it is legitimate darkness or a fixed bake bug yet. Source tests retain isolated-dark-pixel checks and document four-tap behavior. Engine baseline420bd4c22; SDK API/source unchanged by this task. No commit/push or original asset writes.

## 2026-11-18 Sponza angular visibility steps (working-tree fix)
- Reproduced all four supplied camera views with original Models/glTF/Sponza.j3o (2196 valid probes, resolution16, intensity10, stabilized). Exact arch camera (1.2016,1.9209,3.6523), direction(-.8857,-.0347,-.4629), FOV45. Normals-off retains stair-step dark edges; diagnostic visibilityWeight=1 removes them. Constant irradiance removes the broad lighting pattern. These controls locate a visibility-weight contribution, not proof that all dark regions are erroneous baked energy.
- Changed ONLY the eight-probe compact angular moment filter from 2x2 bilinear to 4x4 positive cubic B-spline support, retaining stable parallel-axis variance merging. The stencil remains eight probes; visibility rejection, normal weights, SH window, sky, intensity, bake data and wide/surface mode are unchanged. Factored (1-a)^3 avoids negative roundoff weights/isolated dark pixels near texel borders. No rebake is required; rebuild/export engine resources for SDK runtime use.
- Rejected receiver-plane PCF candidate: it reduced arch steps but introduced pillar stripes and pronounced TestScene3 radial artifacts. It exists only under ignored build/review-pcf; never deploy it. No-visibility/constant-output diagnostics also must not be deployed.
- Final actual-scene captures reduce the arch steps and sharp transition artifacts; broad legitimate/unresolved dark regions remain, not a blanket brightening or full GI root-cause solution. Sponza captures use identical diagnostic ToneMap white=.03 for readability; review-arch-final-display is an unamplified no-FPP check. Harness disables scene services and binds GI manually, so this is not complete SDK parity. User SDK has not been rebuilt or deployed.
- TestScene3 before/final wall, contact and backside comparisons retain smooth appearance without the rejected radial artifacts; final artifacts build/review-test3-stable.png, review-test3-contact-stable.png, review-test3-back-stable.png. Original TestScene3 SHA256 remains d4b4e1134d5f9e2b8787c421414573a687da9bd630a0e4112766772b1874429a. Original Sponza/stream files were not modified.
- JDK25 targeted example compilation passed. Native RTX5080 OpenGL4.3 compact visibility regression passed Lighting/PBR on Forward/Deferred/CPU/GPU tiled, including new isolated-dark-pixel assertions (build/review-final-dropout-test.log, GI_COMPACT_VISIBILITY_PASS). Mixed foreground/background moment leakage remains a known limitation; complete blockers pass, not universal thin-wall correctness.
- Cost: matched 1920x1080 arch-view GPU timer, 60 warmup +180 frames, no FPP: prior 1.656ms, cubic 2.558ms (before final algebraically equivalent weight factorization). This is timed scene rendering, not isolated GI or whole SDK FPS. Four times as many moment reads per probe is a real quality/performance tradeoff.
- Final eight-probe 65-position cell continuity regression passed all four paths/two materials, strict and stabilized modes: GI_CELL_CONTINUITY_PASS, maxJump=2 (build/review-final-cell-test.log). Final diff whitespace check passed.
- Baseline engine420bd4c22; SDK source/API unchanged. No SDK build, export, deployment, original asset writes, commit or push. Local capture harness/diagnostic files are under ignored build; only production shader, regression example and handoff/roadmap edits are intended source changes.

## 2026-11-18 temporary GI compromise clarification
- User accepts 02847aef1 as an interim fallback, not proof that fixed angular smoothing is the best/final fix. Keep it for now; smooth transitions, not blanket brightening, remain the acceptance criterion.
- Added root-cause and direction-preservation backlog to RENDERING_QUALITY_ROADMAP.md: independent reference, neighbor/SH diagnostics, coordinate/energy audit, targeted alternatives, eight-neighbor constraint and joint Sponza/TestScene3 regression. Alternatives are unverified plans. Remind on next GI-quality continuation.
- Documentation only; engine implementation remains 02847aef1, SDK unchanged, no deployment or push.

## 2026-11-18 accepted diffuse GI angular smoothing
- User clarified acceptance means smooth transitions, not globally brighter GI, and accepted the TestScene3 filtered wall result. Implemented runtime diffuse-volume SH heat-kernel window: L0 unchanged, L1*0.5, L2*0.125. Preserve existing eight-neighbor stencil, visibility/normal weights, metadata, stored data and raw CPU evaluator. Sky-visibility SH and native environment SH remain unfiltered. GiBakeBounce bypasses smoothing to avoid accumulating it across bounces. No new control, no rebake required; angular contrast changes intentionally. This is an accepted quality tradeoff, not proof the original bake is physically wrong.
- Shader changes IrradianceSH.glsllib and GI/ProbeSampling.glsllib; runnable TestGiVisibilityFiltering Javadoc updated with behavior/usage. No SDK code or original model/stream modifications. Do not use build/Sponza-GI-smooth-candidate.j3o with the new shader: that earlier data-filter trial would apply smoothing twice.
- Validation: production-resource Sponza Forward and Deferred exact-corridor captures passed (build/corridor-direction-fixed.png and -deferred.png), same diagnostic ToneMap white .03, lights black/shadows off. Production-resource TestScene3 capture matches user-accepted filtered appearance (build/testscene3-direction-fixed.png). Compact visibility GPU regression passed Lighting/PBR across Forward/Deferred/CPU/GPU tiled, GI_COMPACT_VISIBILITY_PASS in build/gi-direction-visibility.log. Diff check passed. These are targeted checks, not full-scene/all-view acceptance; normal display exposure remains unchanged. No SDK build/export/deploy or push.
- L1-only and linear-mix-only experiments did not remove the target band; no-weights/SH0 are diagnostics only. Local ignored test harness gained capture.renderPath for Deferred matching. Engine baseline 25d2b714d102d0025ea0276cc369ec8c2646e7c7, SDK unchanged; engine shader resources must be rebuilt/exported into SDK for live use.

## 2026-11-17 current dense corridor visibility A/B
- User confirms already dense layout. Current original glTF/Sponza.j3o reads2196 valid227 relocated,res16,spacing(2.6491165,1.3333334,1.6738625),intensity10,stream5d2dd64b-4190-458d-9795-03cf4708fd75. Do not diagnose against old512 probe asset.
- Camera(5.7239,2.0553,-3.7907),dir(-.9887,-.1464,.0332),FOV45,1440x608. Forward with scene light colors black and managed shadows disabled. Original and visibilityWeight=1 override under build/corridor-visibility-off only; normal/spatial/validity weights kept,8neighbors unchanged. Images build/corridor-visibility-on/off.png (noHDR) and on/off-diagnostic.png (same fixed ToneMap white.03 for readability). No source shader/model/GI changes. Harness scene services disabled, so do not claim exact SDK environment parity.

## 2026-11-17 Shader Node editor resources（工作区修改，未提交）

- 为 SDK 材质定义编辑器新增 51 个基础节点定义：VS 颜色拆分/构造/混合/乘法、常用数学 VS 对应节点、显式 LOD 的 VS 纹理采样、Vec2/3/4 拆分、Vec4 构造、浮点加减除、向量加减、点积、归一化和 Vec3 叉积。纯数学 GLSL 在 VS/FS 间复用；修复已有 `MultVec3.j3sn` 将 vec3 输出误写为 vec2 的问题。
- 新增 `Lighting`/`LightingVert` 与 `PBRLighting`/`PBRLightingVert`。Lighting 复用 Blinn-Phong 库并按标准 MultiPass 管线转换灯光位置；PBR 复用 BRDF，并将视图空间聚光方向转回世界空间。PBR 覆盖金属度/粗糙度直接光和漫反射环境光，不包含 IBL、阴影、Deferred/GBuffer 或自发光。
- 提供 `Common/MatDefs/Misc/LightingNodes.j3md`、`PBRLightingNodes.j3md` 和 `jme3test.material.TestLightingShaderNodes`。示例包含方向光、点光、聚光灯和环境光，类 Javadoc 记录操作和编译命令。
- 未执行构建、材质生成、GLSL 编译或 GPU 示例。只读接口/坐标空间复查已完成，IDE 诊断无错误；仍需编译、SDK 节点生成和 GPU 验证。临时 `build/generate_editor_shader_nodes.py` 未执行，正式资源由文件工具直接写入。

## 2026-11-17 PBR Sponza isolated layout trials; TestScene3 preservation
- User explicitly requires preserving TestScene3.j3o GI behavior. No production Java/GLSL edits made in this continuation; all shader overrides live only under ignored build/pbr-band-diag, via dedicated classpath. Do NOT deploy these diagnostic shaders. Existing unrelated working-tree changes preserved.
- Constant irradiance/no-AO diagnostic removes broad dark arch pattern; raw volumeIrradiance*10 retains it; forcing visibilityWeight=1 reduces it but would leak and is rejected as a production fix. SH0-only reconstruction retains the pattern. Thus visibility-weighted selection contributes materially; not a PBR/Phong response error.
- Re-baked original 512-probe layout at one and three bounces with classification, resolution16: broad pattern persists. Denser16x12x12 layout (2304 probes,78 relocated, all valid), still EIGHT neighbors/wide=false, visibly reduces exaggerated wall/arch contrast in raw GI diagnostics. Not proof all artifacts solved. Bytes5,050,368 versus1,159,568 originally. Saved candidates build/pbr-sponza-dense1.j3o and dense3.j3o, embedded GI; original external model/stream unchanged.
- Normal-gain full-material capture build/pbr-sponza-dense3-lit.png remains very dark. CRITICAL: do not claim complete fix or substitute amplified diagnostic images for final acceptance. Density is a confirmed improvement, but unresolved overall darkness and other views still need work. No original overwrite/deployment. Diagnostic images pbr-band-constant/irradiance/no-visibility/sh0/rebake1/rebake3/dense1.png. Harness uses manual GI binding and no scene services, not exact SDK pipeline parity.
- Original Scenes/TestScene3.j3o loads and renders with existing production shaders: build/testscene3-preserved.png/log; resolution32,512 grid entries508 valid11 relocated,intensity5. File SHA256 d4b4e1134d5f9e2b8787c421414573a687da9bd630a0e4112766772b1874429a. No full historical visual regression claimed; no shared implementation was changed.

## 2026-11-17 glTF PBR Sponza GI band investigation (unresolved)
- New user target is E:/MyWorks/JmonkeyProjects/TestJmeNewFeature/assets/Models/glTF/Sponza.j3o, not Models/sponza/sponza.j3o. Camera position(-5.2239,.6441,-.9301), direction(-.9446,.2127,.2498), FOV45. User prioritizes GI-on/shadows-off bands; missing specular GI is not accepted as an explanation. Keep eight probes.
- Read-only same-view captures completed using existing ActualGiCapture, no production source/asset edits: build/pbr-sponza-gi.png, pbr-sponza-no-gi.png, pbr-sponza-no-normal.png (no HDR, shadows disabled). Broad dark arch persists without normal maps. Harness disables SceneServices and binds volume manually, so this is not full SDK parity.
- External data GI/Streaming/0b673e06-826a-4298-94b5-9b0e41596018.giprobe: separatedSky=true, 512 valid, zero relocated, moment resolution16; grid step(4.5413427,2.2857144,2.8694787) matches world-scaled bake grid; saved intensity2. Grid origin0 plus volume translation(-16.409132,-2.0240073,-10.200035). No demonstrated scale mismatch.
- Six-axis irradiance magnitude averages .00474..03382, max .058..344; 57..147 near-zero directional evaluations per512. This alone does not establish defective data. Read-only audit source/log build/PbrGiAudit.java and pbr-audit.log.
- build/pbr-sponza-gi-only.png zeroes scene lights and uses diagnostic white=.01: pronounced arch/column bands remain in the residual image. This is amplified diagnostic output, not a fixed rendering; verify absence of prebound reflection/baked contributions before labeling it pure volume GI. Need isolate constant irradiance, AO, visibility/SH interpolation and capture energy. Current shader uses Lambert irradiance/pi with PBR diffuseColor (metallic factor), not Phong. No fix or regression acceptance claimed, no model overwrite, no SDK build/deploy.

## 2026-11-17 manual HDR exposure stage
- Added ExposureFilter in effects: RGB *= 2^EV, alpha preserved, default 0 EV, finite range [-16,16], serialized with missing-value default 0. No tone mapping/gamma/auto exposure/temporal pre-exposure. Scene-color Bloom sees exposed values; separate glow-map captures do not automatically inherit exposure. Caller must use float HDR target and install before Bloom/ToneMap, never in GI bake captures.
- Runnable TestExposure and exposureSmoke task: Up/Down adjust, R resets; GPU verification reads RGBA32F, checks EV 0/+1/-1, highlight >1, alpha, disabled bypass and reenable. ExposureFilterTest checks invalid values and serialization including disabled/default state.
- Passed :jme3-effects:test --tests '*ExposureFilterTest' :jme3-examples:exposureSmoke --offline after one host JVM access violation. Log build/exposure-verification-retry.log: RTX5080 via ANGLE GLES3, EXPOSURE_HDR_ALPHA_BYPASS_PASS. SDK targeted javac also passed. Added optional -PexposureSamples=4 -PexposureRenderer=LWJGL-OpenGL33 but this extra verification is NOT passed: subsequent Gradle JDK21 autodetection failure and Windows 0xC0000005 prevented completion. No claims for MSAA pixel correctness yet.
- Local changes based on engine 25d2b714d and SDK a116cf8d; need matching effects engine artifact when user rebuilds SDK. No SDK build/export/deploy or push. Full color-space consistency/automatic exposure roadmap remains pending.

## 2026-11-17 paired implementation revisions
- Engine implementation: `6f31fb125635c32e85184576f514dbf353aff27b` on `dev_fix_lightprobe_issue`.
- SDK implementation: `029771dd08dc37e05ecc88ee012d2e7a9fdf8404` on `master` (also includes the preceding offline texture-tool archive commit).
- These paired revisions include the rendering/performance, project asset lookup and Nifty changes described below, plus all three agents' context Markdown files across the repositories. Documentation-only commits follow these implementation revisions. User reported normal SDK behavior before handoff; this commit/push task did not build SDK.

## 2026-11-17 user verification and fork handoff
- User reports the SDK/model preview and performance are now normal after local rebuilding/testing. This is user verification; no new SDK build was run during the commit/push task.
- Include all pending source fixes and other agents' code_buddy_agents*.md context files. Keep workstation proxy settings and generated engine exports/templates/packaging outputs local. The updated versioned Nifty editor dependency is part of its source integration fix.
- Earlier entries describing uncommitted changes or unverified Sponza behavior are historical checkpoints; this entry records the subsequent user result. Remaining unrelated roadmap and RenderDoc replay/shutdown caveats are not claimed resolved.

## 2026-11-17 SDK GI preview / GPUScene batch rebuild performance repair
- Live SDK PID 38720 had no renderdoc.dll loaded. GPU process counters showed about 14 GiB dedicated usage; two thread dumps stopped in GPUScene mesh glBufferData. A 20s JFR captured 276 render-thread samples, including 90 glBufferData and 51 glGenBuffers samples plus MeshDrawPlan construction. Logs are local .gradle/sdk-slow*.
- Trigger: SDK GiPreview intentionally binds GI only while drawing and restores original material parameters afterward to protect save/undo. These setters advance Material.contentRevision every frame. GPUScene previously treated any revision change as a structural change, rebuilding packed meshes even when effective draw parameters were unchanged. NativeObjectManager limits deletion to 100 objects/frame, so sustained churn can create resource retirement pressure; no independent leak was proven.
- Fixed GpuScenePipeline.MaterialWatch: keep a parameter snapshot, compare only when revision changes; unchanged effective values advance the observed revision without structural invalidation. True value/texture identity/render-state/flag changes still refresh batches. Snapshot mutable math/array values to detect reuse-and-edit. No GI setter suppression, no serialization change, no GPUScene disabling or quality reduction. Existing SDK frame-scoped restore behavior retained.
- Validation: :jme3-core:test --tests '*GpuSceneMaterialWatchTest' --tests '*GpuSceneEligibilityTest' --offline passed (11 tests). Includes 1000 restore/rebind cycles, GI disabling, atlas replacement, mutable color/array edits and render-state/transparent edits.
- Native RTX 5060 Ti OpenGL 4.3 offscreen Tank regression passed 240 frames: initial batch builds=1, unchanged repeated bindings remain 1, real Shininess edit increments to 2, then remains 2. Local source/log .gradle/GpuMaterialNativeSmoke.java and .gradle/gpu-material-native-smoke.log; used newly compiled core ahead of SDK JARs. Not a full Sponza FPS/VRAM soak test.
- Existing running SDK has not been replaced/restarted. Export rebuilt engine JARs and rebuild SDK before repeating Sponza; verify FPS and GPU memory stabilize. Compatible baseline engine 2bba6193b / SDK a0ff9c98 plus local changes. No commit/push.

## 2026-11-17 debug group exception cleanup
- SDK preview reported GL_STACK_OVERFLOW (1283) at glPushDebugGroup. Found missing finally cleanup in RenderQueue ordinary/shadow buckets and RenderManager geometry drawing; nested material failures could leak groups across frames. Both layers now close groups in finally. FrameGraph already uses finally. RenderDoc names remain enabled; this does not prove RenderDoc caused the original failure.
- Added DebugGroupBalanceTest: repeatedly throws the same material exception across ordinary/shadow queues and checks group depth returns to zero. SDK rebuild/export and actual preview/RenderDoc verification are still required; no SDK build or deployment performed. Restart SDK to discard any already corrupted GL context and inspect earlier logs for the original material error.

## 2026-11-17 managed shadow strength (separate from unresolved GI dark patches)
- User requested shadow darkness control only if comparable engines expose it. Verified Unity Light.shadowStrength and UE5 UDirectionalLightComponent.ShadowAmount in official docs; no blanket claim for every the reference renderer light/render path.
- Added serialized LightShadowSettings.strength in [0,1], default/missing-field fallback 1. ShadowManager uploads texel33.y; shared managed shader blends 1 with filtered visibility, only for that light's direct contribution. Existing scene defaults and eight-probe GI are unchanged. Strength0 does not disable atlas allocation; use castShadow=false to disable work. Legacy shadow processors retain their own ShadowIntensity API.
- GI capture explicitly overrides strength to 1 in its private viewport: runtime artistic/diagnostic attenuation must not feed unoccluded light into a new bake. Runtime change does not alter saved GI. SDK per-light Shadows group exposes Shadow strength (0..1), with usage/restoration comments. It requires matching new engine upload/shader/API; rebuild/export engine and SDK together, do not patch one runtime jar.
- Validation passed: targeted Java11 core/example compilation, SDK JmeLight compilation; JUnit 3 tests for clone/J3O/default/invalid input and capture isolation. Extended managedShadowSmoke GPU example checks 1/.5/0 in Forward/Deferred/CPU/GPU tiled with Lighting/PBR, GBuffer presence and non-red light/ambient/emission isolation. Lighting red channels 0/127/255, PBR0/40/80; other channels constant. Previous shadow smoke phases also passed. Logs build/shadow-strength-gpu.log and shadow-strength-junit.log. No complete SDK build/UI deployment or source scene changes.
- GI diagnosis remains unresolved: isolated GI contains the dark distribution; direct same-position single-bounce capture is also weak. Cannot conclude runtime probe blending alone causes it, nor rule out capture shadows. Strength is a debugging/art tool, not a claimed GI fix. Other pending GI work remains separate.
- Commit attempt could not execute: elevated shell exited 0xC0000005 before running the prepared isolated staging script. HEAD/index verified unchanged; source and handoff edits remain uncommitted. No push attempted.

## 2026-11-17 exact user camera acceptance still failing
- User supplied exact views, FOV45 near .1 far500: A position(-6.4921,14.0529,-10.2892), direction(-.8539,-.4500,.2615); B position(-1.1240,15.4278,-5.4842), direction(.8688,-.4014,-.2899). Local capture now supports width/height/FOV; captured1152x560, targets=position+direction. These reproduce the marked upper-gallery areas; no more camera clarification needed.
- build/exact-user-1/2.png reproduce dark regions with original bake. build/exact-gi-old/one/three.png isolate GI with a common diagnostic white=.01. One-pass16 still has a broad dark corner; three-pass is smoother/brighter in amplified diagnostics. CRITICAL: build/exact-three-1/2.png at original display gain remain very dark. Therefore previous three-pass candidate is NOT accepted as a fix for user's exposure-like darkness. Do not present boosted diagnostic imagery as the final result or overwrite the original on a claim of complete fix.
- Direct cosine hemisphere capture at same floor y9.5769,z-8: x=-24,-22,-20,-18 red irradiance=4.00e-7,3.23e-7,4.61e-5,5.09e-6; local projected rawSH=6.78e-5,8.05e-5,7.65e-5,5.81e-5. Low single-bounce energy exists in the capture before neighbor blending; negative SH truncation is not the explanation at these points. This uses the existing GPU capture/shadow backend, not an independent ray-traced oracle; does not by itself clear bake-shadow errors. SDK gamma=true confirmed. Harness Filmic ToneMap differs potentially from SDK enabled filter set; retain HDR-off/linear diagnostics.
- No new production algorithm change or claimed complete fix on this continuation. Existing eight-probe policy preserved. Needs further capture-lighting validation or explicitly scoped scene-lighting solution; do not indiscriminately raise GI/exposure or alter Cornell. Original still not overwritten; previous elevated save execution failures remain.

## 2026-11-17 follow-up: static upper-gallery dark regions remain unaccepted
- User supplied three more images; confirms patches persist with a stationary camera. Treat as spatial GI distribution/visibility investigation, not auto-exposure adaptation. Asked for Camera Position/Direction for one marked first/third-image location; exact reproduction still pending. Do not reuse approximate ground-floor views as acceptance for upper-gallery corners.
- Rechecked actual external sponza.j3o: SHA256 remains 87de203066a2fc400df415d63ef8f546b7663aeb1a89d87250a270299fdfdbb8 (old 8x8 distance moments). SDK cluster jme3-core jar now contains m_GiBakeBounce and no giPlaneMoment: unlike the previous handoff, disk SDK has the rollback/bounce shader. This does not inspect an already-running JVM's loaded shader. Do not tell user the disk SDK is definitely still 788.
- New isolated upper-gallery captures: camera (15,15,-8)->(5,11,-8), GI-only fixed white point .1. Replacing every sampled probe irradiance with constant 1 produces continuous illumination at that view (build/upper-unit-field.png), so no all-zero-weight gap there. Original/one/three true-data captures remain dark; uniform-field diagnostic is NOT a production change. Normal shader/source kept unchanged.
- FloorReference directly captures cosine-weighted single-bounce irradiance (8192 hemisphere directions) at x=-15,-5,5,15,z=-8, floor y=9.5469 plus .03. Upward RGB energy is about .0015..0028 in red; very low direct-bounce energy exists independently of neighbor blending at these samples. At actual upper probe positions y=11.512621,z=-10.986698, direct hemisphere integral vs fresh SH does not show a consistent negative-SH truncation explanation (build/probe-direction-reference.log). This does NOT prove the user's marked region is correct; exact camera/region still needed.
- RegionAudit shows the saved model has 12 sponza-geom meshes, Opaque/Dynamic/BlendOff/Triangles; classification was not skipped due to transparent queue. Geometry material/placement hypotheses remain unproven. No new production correction was made on this follow-up; do not claim corner darkening fixed.
- Retried authorized hash-guarded original-path save through elevated exec: again exited 0xC0000005 before executing. Original unchanged; candidate remains build/sponza-fixed-placement3.j3o. Keep all 27-probe options disabled and do not raise exposure/intensity to hide errors. Documentation and isolated diagnostic source/logs updated; no new commit/push.

## 2026-11-17 Sponza regression rollback and optional diffuse bounce baking
- Supersedes the receiver-plane success claims below for engine 788a35774. It reproduced new dark arch facets and floor waves in Sponza. Restored the pre-788 eight-probe merged-moment visibility; no 27-probe switch, no intensity/bias workaround. Compact visibility/cell tests did not catch the actual-scene regression. The old capture harness also had swapped stable/smooth constructor booleans and lacked SDK root CastAndReceive shadows; fixed local harness before comparisons.
- New GiSceneBaker.Settings.bounceCount defaults to 1, range 1..8. Subsequent passes sample only the previous completed field at unit intensity; saved GI and display intensity do not feed back. Bindings, forced parameters, camera/FBO restore per face. Reuse placement/moments/sky visibility; publish only the final pass. Cancellation preserves prior data. Multi-pass checkpoints explicitly unsupported; invalidate restarts all passes. Unshaded stays emissive; capture skips runtime edge fade and double sky/environment attenuation. Custom GI materials require GiBakeBounce support. Volume must cover receivers. Multi-bounce adaptive bricks are explicitly rejected (maxRefinements must be 0); one surface-layout volume remains supported but not GPU-tested here.
- SDK Bake GI panel adds Diffuse bounce passes (default 1 on reopening); unchanged eight-probe runtime setting. Both repositories' changes are local implementation based on engine 788a35774 / SDK 067a2f80. Updated SDK action requires this engine API; do not deploy it against the older engine. No SDK package/export/deployment or push performed. Existing unrelated SDK edits preserved.
- Tests actually passed: Java 11 targeted core/example compilation; targeted SDK action compilation; real GL Lighting and PBR multi-bounce tests (8.728876 -> 10.336334 summed upward irradiance), cancellation/material restoration/settings snapshot/intensity independence/compressed persistence; compact visibility, 65-position cell continuity and 128-phase low-confidence interpolation across four paths/two materials. Entrypoint TestGiMultipleBounces, Gradle giMultipleBouncesSmoke (add -PgiPbr); tests here launched via local Java classpath wrappers, not a full Gradle suite. Cornell TestScene3 same-view current/pre-788 PNG SHA256 both 37f711984cb155cc588aa9b699194c3e026a5ebc1e0b7eba283b0e2d7d835b4e. This is one real view, not universal regression proof.
- Original external scene confirmed E:/MyWorks/JmonkeyProjects/TestJmeNewFeature/assets/Models/sponza/sponza.j3o. Its embedded moments have resolution 8, 975 valid probes / 5 offsets, intensity 2.5, stable=true, wide=false. Re-baked matched original positions/validity with capture64/radiance4096/visibilitySamples64. At resolution8 the wall-foot wedges recur; resolution16 reduces them in the same single-bounce view. This is angular moment texture resolution, NOT an increased runtime probe count. Earlier automatic-placement trial produced 1000 valid probes and is not the delivery candidate.
- Verified candidate build/sponza-fixed-placement3.j3o: three passes, resolution16, original grid/975-valid/5-offsets/intensity/stable/eight-mode. SceneSaveAudit proves geometry, material bytes, lights, local transforms and probe placement unchanged. Independent reload/render passed wall, lion/arch and corridor views. Candidate SHA256 FA6AFB8F446E927C87A1F178AE642252BBE7F8398DA525D8CD48711301A024FF. Single-pass control build/sponza-fixed-placement1.j3o. Diagnostic white-point .1 captures amplify defects only; HDR-off controls also captured. No exposure settings saved/changed.
- User correctly challenged the GI-off inference: the dark side is nearly black without GI, so matching silhouettes establish direct shadowing but CANNOT rule out abnormal GI transitions or prove the reported exposure-like effect persists with GI disabled. Added GI-only controls by disabling runtime direct-light color while retaining the embedded bake, fixed ToneMap white=.03 (diagnostic display gain only), camera (-15,4,-8)->(-5,0,-8). build/gi-hall-indirect-original/one/three.png show the isolated field and additional bounced energy. No hard shadow-shaped GI cutoff observed in this sampled view, but exact user camera is not reconstructed and no universal continuity claim follows. Do not describe the corridor report as explained away or fully fixed.
- External original is STILL UNCHANGED: SHA256 87DE203066A2FC400DF415D63EF8F546B7663AEB1A89D87250A270299FDFDBB8. Authorized original-path save could not execute: normal child process got EPERM on backup copy; elevated exec (PowerShell/cmd, including PTY) repeatedly exited 0xC0000005 before execution. No backup was created. build/save-verified-sponza.cjs and sponza-save-hashes.json prepare a hash-guarded backup/replace if the host execution problem is resolved. Do not claim original saved. Candidate textures still resolve from the original assets root.
- Commit attempt also failed before execution with host 0xC0000005; both repositories remain uncommitted, no index staging or push. Engine HEAD remains 788a3577409fb057b452c1435ef8ba76fd101ecb. Prepared build/commit-gi-fix.cjs stages only related files and an isolated SDK handoff hunk; regenerate that handoff patch if notes change.
- Next: rebuild compatible engine/SDK using normal project workflow to load rollback/UI; inspect user camera views against candidate; finish original-path backup/replace when execution works. Runtime SDK packaged shader may still be 788. Keep strict eight-probe policy. Cross-machine transfer needs external model/assets; ignored build artifacts are not versioned.

# Development handoff — 2026-11-16

## Sponza eight-probe receiver-plane correction
- User explicitly REJECTED enabling 27 probes. Keep default eight probes; do not use quality-mode switching as a fix. The independently created external sponza-gi-quality.j3o was removed after verifying its hash matched our generated file. Original sponza.j3o and its embedded bake were never edited. Ignored build quality-mode artifacts are diagnostic only, not deliverables.
- Current correction translates each of the four moment means to the central receiver ray before the existing variance merge. Uses geometric triangle plane from position derivatives, not normal-map lighting normals; smooth horizon fallback and degenerate-plane fallback retain the original distribution. Eight probes/four texture taps, intensity, bias, wrapped weights, strict/stabilized policy and bake format are unchanged. Additional arithmetic has NOT been GPU-timed. Wide and surface-layout algorithms are unchanged.
- Tests: GPU compact plane illumination and fully blocked probes passed all four render paths/Lighting/PBR; eight-probe 65-position cell continuity passed strict/stabilized modes. Actual Sponza same-view wedges reduced (build/sponza-circles-before.png vs sponza-circles-finalcandidate.png); Cornell TestScene3 contact and backside captures were compared against freshly rendered baseline. No universal no-leak claim: compact moment merging still fails the wide reference's mixed foreground/background checkerboard criterion. New giCompactVisibilitySmoke deliberately documents this limitation and tests only supported compact guarantees.
- No new scene setup, no rebake, no SDK source/API change required. Compatible SDK 067a2f80; engine implementation is the commit containing this entry. Runtime JARs have NOT been exported/deployed, so an already running SDK still uses its packaged shader. Original external model path remains E:/MyWorks/JmonkeyProjects/TestJmeNewFeature/assets/Models/sponza/sponza.j3o.

## Sponza wall-foot color wedges: rejected quality-mode investigation
- User supplied SDK screenshot circles repeated blue/red triangular wedges at the wall/floor junction. Reproduced with camera (-5,5,0) looking at (-5,2,12), original Models/sponza/sponza.j3o. Same-view NormalMap-off capture retains wedges; do not attribute them to normal maps. SDK packaged ProbeSampling.glsllib matches current source byte-for-byte.
- Local experiments replacing eight-probe merged-moment visibility with four receiver-plane PCF taps removed small wedges but introduced stippling; derivative geometric-plane variant introduced black areas. BOTH REJECTED AND REVERTED. Shader matches build/sponza-probe-before.glsllib byte-for-byte. No engine/SDK algorithm change, no Cornell scene or eight-probe default change. Cornell was not rerun in this session; preservation is by unchanged implementation, not a new GPU regression claim.
- Existing per-volume 27-probe quality mode substantially reduces wedges in the captured Sponza view. This is an opt-in mitigation with higher sampling cost, NOT a root fix to the default eight-probe algorithm. Retained original intensity 2.5 and embedded bake; no rebake. Independent build/sponza-gi-quality.j3o exported before transient material binding. Reload verified intensity=2.5, wide=true, embeddedGi=true, then a separate process rendered it successfully (build/sponza-quality-save2.log, sponza-quality-reloaded2.log, sponza-quality-reloaded.png). Texture references still require the user's original asset root.
- Comparison at common intensity 5: build/sponza-circles-before.png, sponza-circles-nonormal.png, sponza-circles-wide.png. Current runner handles empty GI-off sets and saved wide preference. Windows process crashes 0xC0000005 remain intermittent. Next algorithm work must retain eight-probe continuity/occlusion tests plus Cornell and actual Sponza images; do not promote either rejected experiment. Compatible engine/SDK remains 12f5239be / 067a2f80.

## Sponza capture audit (2026-11-16)
- ActualGiCapture loads E:/MyWorks/JmonkeyProjects/TestJmeNewFeature/assets/Models/sponza/sponza.j3o when capture.scene=Models/sponza/sponza.j3o. Original asset unchanged. Saved volume intensity is 2.5 (verified GPU capture build/sponza-saved-settings.log); previous capture runner hard-coded 5 and additionally applied ToneMap/FXAA. Its intensity1/intensity5/nogi images were invalid controls because those properties were not read.
- Local build/gi-quality-runner/ActualGiCapture.java now reads capture.intensity (default saved intensity) and capture.noGi. Saved-settings and intensity5 GPU captures passed. No normal-map hypothesis or GI algorithm fix has been validated; Cornell baseline unchanged. Engine/SDK implementation remains 12f5239be / 067a2f80.
- Attempted optional scene export/readback in the local runner, but repeated host process exits 0xC0000005 blocked verification. Do NOT claim a saved screenshot scene or new bake was delivered. Resume by compiling the runner, exporting a separate file with embedded GI, checking RELOADED output, then running GI-off and normal-map-off controls. Original user screenshot is not present in this chat; exact view matching remains unverified.

## 2026-11-16 receiver-plane PCF correction
- Managed soft shadows now project the receiver tangent plane analytically through the selected light matrix (including perspective w) and adjust reference depth per actual clamped atlas texel center. This avoids derivatives in divergent light/cascade branches. PCF tap counts remain 16/36; extra arithmetic is not free and has not been GPU-timed. Hard mode and legacy wrapper retain previous comparisons.
- Safety: degenerate/near-singular projections fall back to zero gradient; gradient is bounded to 0.01 normalized depth per texel and tap correction to +/-0.02. Uses supplied shading normal, so highly perturbed normal maps remain an approximation. Existing depth/normal bias and serialized settings are unchanged; no rebake, SDK API change or additional setup needed.
- Actual TestScene3 ceiling captures: build/shadow-plane-ceiling.png (saved 0.001 depth/0.01 normal), shadow-plane-zero.png (zero remains precision-sensitive), shadow-plane-small.png (0.00001 depth/zero normal, no prior obvious slope stripes). The residual thin wall/ceiling seam remains; this change is NOT claimed to eliminate contact leaks. No contact-shadow feature or cascade changes implemented.
- GPU validation: managedShadowFilterSmoke --args=--plane passed positive/negative slopes and both radii including simultaneous uncorrected control (build/shadow-plane-control.log); managedShadowSmoke passed all four paths/Lighting/PBR. Actual small-bias baseline build/shadow-plane-small-before.png still shows slope stripes; corrected build/shadow-plane-small.png does not. Compatible SDK remains 067a2f80; engine implementation is the commit containing this entry. No deployment/push.

## 2026-11-16 managed shadow contact seams
- Root cause reproduced in actual `Scenes/TestScene3.j3o`: material PreShadow `PolyOffset 5 3` overrode the renderer's state, so setting receiver depth/normal bias to zero did not remove the broad wall/ceiling leak. Zero caster offset with zero receiver bias causes acne, so do not globally zero receiver defaults.
- Managed shadow casters now explicitly own raster state (two-sided, zero polygon offset); existing receiver depth/normal settings remain effective. Legacy standalone shadow processors retain technique-owned polygon offset. RenderManager's new opt-in forced-state priority is scoped and restored with light filter/state in finally. No additional shader taps or GI changes, no rebake required.
- Actual scene before/after: `build/shadow-ceiling-before.png` / `build/shadow-ceiling-fixed.png`, same camera and saved receiver bias 0.001/0.01. Broad white seams substantially reduced; fine filtered edges remain, not a guarantee of zero leaks. Normals, shadows-off, zero-bias and zero-caster-offset controls isolated shadow raster bias. Models were not edited.
- Validation: core compilation and ShadowManagerTest passed; `:jme3-examples:managedShadowSmoke` passed all four paths with Lighting/PBR and GBuffer checks. ForcedTechniqueStateTest passed via direct JUnitCore (`build/shadow-junit.log`), checking legacy/override/restoration/null-fallback behavior; Gradle's test worker had first crashed with the known host NTSTATUS 0xC0000005. SDK API unchanged, compatible with SDK 067a2f80; engine implementation is the commit containing this section. No SDK deployment or push.

## 2026-11-16 eight-probe default restoration
- Default regular-grid path is eight probes with wrapped directional weights and smooth signed-plane attenuation from -0.2 to +0.2 minimum cell spacing. Avoids the hard positive-hemisphere rejection that starved eight-corner support. Four explicit moment taps merge variance using the parallel-axis formula; no minimum visibility in strict mode. Stabilized mode remains opt-in.
- Optional `GiProbeVolume.setWideProbeSampling(true)` retains 27-probe/16-visibility-tap reference. Defaults false including old J3O. Persistence, automatic SceneServices, streamer page and fallback atlas, generated refinements and SDK preview/Properties are wired. Free surface layouts retain their independent radial behavior (this is not an eight-probe mode).
- Tested: core/examples compilation; GiWideSamplingTest and GiSmoothBlendingTest (Gradle success); SDK changed sources targeted javac passed, NOT a full SDK build/UI run. Eight-mode grid continuity passed all four paths/two materials at 65 sample positions; wide-mode continuity and strict visibility suites passed before the final eight-only attenuation adjustment. Actual TestScene3 captures checked corridor and small cube backside; no universal no-leak guarantee.
- GPU timer query around scene update/render, 1920x1080, 60 warmup + 180 measured frames: prior fixed 27x16 shader 1.266 ms, final 8x4 0.562 ms on this machine/view. This is not whole-application FPS nor a large-world benchmark; small 640 viewport measurements were noisy and inverted ordering once. Local artifacts build/gi-eight-final65.log, gi-eight-unit.log, gi-eight-finalperf.log, gi-baseline-1080.log, gi-eight-back2.png.
- Compatible implementation pair: engine 5b7735e21 / SDK 067a2f80; SDK requires the new wide-sampling API. No JAR export/deployment or push performed. Known remaining limits: filtered moments can soften visibility/light leaks; no guarantee for all thin-wall cases. Do not describe this as exact NVIDIA reproduction: continuous signed-plane attenuation and strict zero-visibility handling differ.

## 渲染质量升级：下一阶段入口
- 已将用户讨论的画质升级计划写入 [RENDERING_QUALITY_ROADMAP.md](RENDERING_QUALITY_ROADMAP.md)。另一台电脑先读本文、AGENTS.md 和该路线图。
- 建议顺序：统一 HDR/曝光/Tonemap → 公共时序基础 → Bloom/AO/阴影/IBL → 间接光与反射/SDF DDGI → 摄影效果。当前只新增方案文档，尚未实现这些升级。
- 引擎性能修复提交 `42353672aa5f2b3d64b021c56426afbcc1aed068` 已推送且远程核实；下文当时的“local only/preparing”记录是历史状态。SDK 未修改，gradle.properties 中本机代理未提交。
- 当前仍需关注 Probe Volume 区域混合断言失败和结构变更触发全量服务发现的限制。路线图包含复现命令、验收要求和跨机器接续步骤。

## 2026-11-16 review and engine submission
- Fixed review finding: disabling SceneServicesState now closes its discovery catalog, releasing detached volumes/materials/controls and removing the listener. Re-enabling rediscovers the current scene. Added lifecycle regression; all 6 targeted catalog/shadow tests passed (`.gradle/scene-cache-commit-check.log`).
- Preparing this engine change for `origin/dev_feature_lightprobe` at the user's request. SDK is excluded. Project-local proxy values in `gradle.properties` remain uncommitted. Earlier "local only" notes below describe the state at validation time; verify remote commit before claiming delivery.

## 2026-11-16 GPU benchmark automatic-service CPU regression
- Reproduced `TestGpuDrivenPerformance` with 100,000 models / 266,665 geometries / 1,000 movers on RTX 5060 Ti. JFR samples identified repeated directional-shadow traversal plus per-frame GI/physics discovery. These costs occur even without GI payloads or shadow casters.
- Engine fix: `ShadowManager` caches caster eligibility alongside its light catalog and schedules no maps when no geometry casts. Attachment/detachment/rendering changes (including inherited ShadowMode changes) invalidate it; existing budgets remain enforced when casters exist.
- Engine fix: internal `SceneServiceCatalog` shares cached GI-volume/material/control membership between automatic GI and physics services. Normal scene structural/rendering changes trigger discovery; transforms do not. Existing volumes' payloads/positions/preferences and registered physics ownership remain checked each frame. Structural mutations currently trigger a full rediscovery, not subtree-only streaming updates.
- No benchmark object counts, culling settings, material paths or service enable switches were reduced. Added caller-facing usage comments. Unit tests cover no-rescan movement, attachment/detachment, control removal, material replacement and inherited shadow-mode invalidation (5 tests passed).
- Same 120-frame/JFR configuration: before static/moving means 105.684/108.741 ms; after 1.054/4.939 ms. Final longer run (600 frames per interval, no JFR) measured 1.056/4.569 ms; `GPU_PERFORMANCE_PASS`, triangle statistics check and PBR terrain Forward/Deferred/CPU/GPU round-trip checks passed. Logs: `.gradle/gpu-performance-before.log`, `gpu-performance-after.log`, `gpu-performance-final.log` (local only). Timings are machine/run dependent.
- Existing issue isolated: `automaticSceneServicesSmoke` fails regional blending with [102,0] / [1,101] / [0,102]. Re-ran with the three changed existing engine classes temporarily restored to HEAD: identical failure (`.gradle/gi-services-baseline.log`). Restored optimized sources and rebuilt afterward. Do not claim the GI smoke passed; investigate its regional blending expectation/implementation separately.
- Local only, no commit/push. Unrelated proxy/IDE changes preserved.

## 2026-11-16 PBR terrain render-path example shadow fix
- `TestPBRTerrainRenderPath` creates 1,000 point lights for lighting throughput. Since `Light.castShadow` defaults to true, these unintentionally requested managed shadows and triggered the 64-active-light guard.
- The example now explicitly calls `setCastShadow(false)` on its benchmark point lights; illumination, light-count controls and directional-light preferences remain unchanged. Added step-by-step shadow opt-in/restoration comments. Engine shadow budget/error policy is unchanged.
- Verified on this machine: `gradlew :jme3-examples:renderPathSmoke -PrenderPathExample=TestPBRTerrainRenderPath` completed with `RENDERPATH PASS` and `BUILD SUCCESSFUL`; real offscreen GL checks cover Forward, Deferred, CPU/GPU tiled paths and Forward round trips. This does not validate 1,000 simultaneous shadow-casting lights.
- Changes are local, not committed or pushed. Existing unrelated local configuration changes are preserved.

这是开发状态摘要，不是完整聊天记录。以源码、测试和实际运行结果为准。

## 配套仓库与恢复
- Engine fork: https://github.com/lm165678/jmonkeyengine ，分支 `dev_feature_lightprobe`。
- SDK fork: https://github.com/lm165678/jmesdk ，分支 `master`。
- 配套实现基线：engine `1fc6e64e3a5874e004247759f76151c05606c66e`；SDK `ebf74c16cce9d4b11542c845107c6462d7632ef1`。
- 2026-11-16 已通过 GitHub API 确认两个实现提交都在对应 fork 分支；之前 SDK 推送失败的记录已过时。本文档的提交在基线之后，不改变实现。
- 新电脑无需交接 ZIP：克隆两仓库并保持相邻目录，再读各自 AGENTS.md 和 DEV_HANDOFF.md。

```powershell
git clone -b dev_feature_lightprobe https://github.com/lm165678/jmonkeyengine.git JMESources
git clone -b master https://github.com/lm165678/jmesdk.git jmesdk
```

已有工作区先检查 `git status`，处理本地修改再 `git pull --ff-only`。不要强制覆盖未提交工作。构建依赖需要重新下载，GitHub 登录在各电脑单独设置。
外部游戏项目 TestJmeNewFeature 和 buster_drone 模型不在这两个仓库，需另行迁移。生成的 release 运行库、模板解压资源、日志和构建 ZIP 不作为上下文提交。

## 下一步与切换流程
- 动画编辑器最后一轮功能修复和 SDK 构建已完成；按用户新反馈继续迭代，不重做已实现功能。
- 新电脑先适配脚本 JDK 路径、导出本地引擎，再构建 SDK 和运行相应测试。
- 原电脑 Git/终端随机崩溃尚未定位；不要宣称已修好，也不要把凭据读取失败直接归因于缺少账户权限。
- 每次结束开发更新本文：变更、测试、待办、配套实现版本，再 commit/push。另一台电脑 pull 后让助手读取。文档不会自动同步。
- 用户偏好直接执行已授权工作并测试；推送目标是自己的 fork，不是 upstream。不在文档或聊天中存放凭据。

当前文件属于 **引擎** 仓库。下文保留跨仓库关联信息，联动修改时同步检查另一仓库交接文档。

## 用户目标
在 SDK 中实现类似 Unity 动画状态机的可视化编辑器；统一 .j3o，不拆分 .j3oskinned。Java 游戏逻辑提供参数，由动画图控制状态。V1 包含参数、状态机、定时过渡、1D 混合、实时预览。分层遮罩、事件和复杂打断尚未实现。

## 已实现的引擎功能
- jme3-core/src/main/java/com/jme3/anim/graph/AnimationGraph.java：版本化 String 用户数据 jme.animationGraph.v1；FLOAT/BOOLEAN/TRIGGER 参数，Clip/1D 状态，转换条件、淡入淡出秒数、退出时间。
- AnimationGraphPlayer.java：AnimComposer 默认层运行，Transform/Morph 动画采样，1D 混合、触发器消费，close 恢复原状态；过渡不可打断。
- jme3-examples/src/main/java/jme3test/anim/TestAnimationGraph.java 为示例。
- jme3-desktop AwtPanel：修复未初始化 RenderManager/FrameBuffer 就收到帧回调造成 rm=null 的崩溃。
- 本次引擎提交还有 GI 探针、SkyLight、托管阴影、SceneServices、渲染整合等原先未提交代码和测试；这些更早开发的完整聊天不可见，具体以源码/Javadoc/测试为准。

## SDK 实现位置
jme3-core/src/com/jme3/gde/core/assets/：
- AnimationEditorTopComponent.java：图、表格、撤销、独立原生预览。
- AnimationEditorSupport.java：打开路由、完整模型克隆、保存。
- AnimationGraphComments.java：备注元数据 jme.sdk.animationGraph.comments.v1。
- ModelConversionAnalysis/Options/Preparation.java：转换预检和选项。

## 编辑器行为与操作
1. 文件和场景节点右键 Open in Animation Editor；也可右键在场景编辑器打开。旧文件缺少偏好时默认场景；AUTO 按 AnimComposer 片段识别，SCENE/ANIMATION 显式覆盖。骨骼蒙皮和存在动画片段分开识别；旧 AnimControl 模型需迁移。
2. 转换含动画/蒙皮/morph 的模型，默认关闭 Bake SDF 和表面属性。不支持的表面捕获跳过，不让整个转换失败。
3. 状态左右蓝色圆点均可拖线，方向是起点到目标。双向转换分别建立；相向端点走线，曲线分开。点击箭头定位 Transitions 行，悬停高亮，右键 Delete transition 删除。
4. 框选，Shift 增选，Delete 删除状态并清理关联连线。删除入口状态后选首个剩余状态。空图允许草稿，但必须有入口才能预览/保存。删除状态不删除源动画片段。
5. Ctrl+Z 撤销；Ctrl+Y 或 Ctrl+Shift+Z 重做，支持创建/删除、连线、移动、备注文字修改。
6. 框选按 C 建备注，Ctrl+Enter 确认，双击编辑；拖标题移动完全包含的状态，右下角调框大小；删除备注保留状态。备注随 J3O 保存。
7. Shift+滚轮围绕鼠标缩放 25%–300%；中键拖动平移。仅影响视图，不改保存坐标或撤销记录。
8. Apply preview 显示在右侧上方。主场景线程克隆完整模型，用子节点索引定位选中 Composer 的副本，避免同名节点和兄弟几何体丢失；预览线程安装模型，其余 Composer 禁用。拖动旋转，滚轮缩放。
9. 预览使用 SDK pbrenv.j3o 环境探针，使金属材质可见。预览副本移除非动画、蒙皮、morph 控制器；灯光不写回原模型。
10. Save J3O 先完整序列化后尝试原子替换。Windows 文件允许写但拒绝 rename 时，备份后通过 NetBeans 锁定流写入；失败恢复原字节，恢复失败保留备份并报告路径。流回退不保证断电原子性。

## 验证和构建
SDK tools/verify-animation-editor.ps1 验证无界面 Swing 交互、状态图运行、保存重载、GLTF 转换预检。加 -Preview 验证 OpenGL/AWT 原生预览。可选 -AssetRoot 路径 -Model 相对路径，只读测试指定模型。
已通过：双端拖线、悬停/删除、撤销重做、框选/备注、保存恢复、缩放平移和变换后节点拖动。Windows NOSHARE_DELETE reader 验证禁止 rename 时保存成功，模拟部分写入后异常验证原文件恢复与 dirty 状态保留。
原生测试通过 108 关节模型、嵌套 Composer 与兄弟几何体完整预览。只读加载用户 buster_drone.j3o，选择 Turbine_L，获得完整模型截图；未修改用户原文件。
最近 SDK buildSdk 成功，耗时 1m51s。这不代表完整引擎所有其他功能都经过全面验证。

旧电脑命令参考，先适配 JAVA_HOME：
```powershell
$env:JAVA_HOME='C:/path/to/jdk-25'
# 在 SDK 目录，先按 build-local-engine-sdk.bat 导出引擎
./gradlew.bat -PuseLocalEngine=true -PlocalEngineRepository=../JMESources/build/sdk-engine-repo buildSdk
./tools/verify-animation-editor.ps1 -Preview
```
测试脚本也硬编码旧 JDK 目录，新电脑要适配。旧电脑 python 默认 Python 2，操作脚本需 py -3。先阅读仓库 AGENTS.md；公共 API 要更新 Javadoc，包含中文步骤用例，Java/GLSL 四空格，不压缩控制流。不要回滚其他用户修改。

## 当前 Git/Windows 故障
- Git 2.34.1.windows.1 随机崩溃：cmd/git.exe --version 10 次失败 1 次，mingw64/bin/git.exe 10 次失败 3 次。退出码 -1073741819 = 0xC0000005。
- Git Bash 报 dofork child died unexpectedly / 0xC0000005 / Resource temporarily unavailable；用户还报告 Git 终端无法关闭，该问题尚未处理。
- 可靠性报告为 StackHash_0000、PCH_84，没有可确定故障 DLL。不能据此认定注册表损坏、安全软件或内存故障。PowerShell 查询事件日志也曾同码崩溃。
- 临时 MinGit 2.47.1 尝试过，未做充分重复对比。凭据管理器读取失败可能是 Git 崩溃后果，不可直接认定没有账户权限。
- 未清理注册表、关闭安全软件或重装系统。下一步是稳定新版对比或捕获崩溃转储。新电脑可能不存在此问题。


## 2026-11-16 IDEA 2026 导入配置修复
- 本机未跟踪的 .idea/gradle.xml 原先指定 gradleJvm=11，与 Gradle 9.8 不兼容；已改为 #JAVA_HOME，本机 JAVA_HOME=D:/MyInstalls/JDK17。
- IDEA Gradle 缓存改为工程下 .gradle-user-home（已加入 .gitignore），避免当前进程默认 C:/.gradle 不可写。其他电脑可使用正常的用户缓存路径。
- 保留 Gradle 9.8 和 Adoptium JDK 25 编译工具链；后者由 Foojay 自动下载，主引擎仍生成 Java 11 字节码。
- 恢复步骤：重新打开工程，Gradle 设置选择 Wrapper、Gradle JVM 选择 JAVA_HOME（JDK 17 或更高），然后 Reload All Gradle Projects；不要再选择 JDK 11。首次同步需要下载 Gradle、插件、依赖和 JDK 25。
- 验证：命令行 help 已进入 Gradle 9.8 下载阶段，但解除执行沙箱限制后仍发生网络读取超时（services.gradle.org，10 秒）；尚未完成 Gradle 配置或 IDEA 同步验证。
- 本次仅本机 IDE 配置和交接/忽略规则调整，engine/SDK 配套实现基线不变；未提交或推送。

## 2026-11-17 新增待办：大世界表面卡片性能
- 用户要求将磁盘分块异步读取、CPU 缓存淘汰、跨实例共享、距离相关精度与预取，以及行走/高速飞行/传送/密集区域性能测试加入待办；详细检查项见 RENDERING_QUALITY_ROADMAP.md 末尾。
- 后续继续大世界或表面卡片性能工作时提醒用户。仅会话交接提醒，未创建定时通知；当前无可用 automation_update 工具。
- 本次仅追加计划文档，未实现、构建、测试、提交或推送；已有实现及兼容版本记录不变，无关工作区变更保留。

## 2026-11-17 documentation entry points
- Both engine and SDK AGENTS.md now require startup reading of their handoff and the engine rendering roadmap, including on machine switches. Relevant backlog reminders are required; plans do not imply implementation.
- Documentation only; implementation baselines unchanged. No build, commit or push.

## 2026-11-17 paired implementation snapshot
- Engine implementation: 4ee85daa4; SDK implementation: e38d71c5. These identify the paired source snapshots, not a newly validated binary release. No additional build/runtime checks for this Git request. Earlier test results and unresolved issues remain as documented.
- Validation: targeted Gradle DebugGroupBalanceTest passed (1 test, 100 simulated failures); BUILD SUCCESSFUL. Local changes only, not committed/pushed.

## 2026-11-17 core-profile line widths and missing preview overlays
- GLRenderer now applies cached supported-width clamping for both RenderState and legacy Mesh line widths, retaining requested values in scene data. Core-profile wide-line requests fall back to one pixel; invalid serialized values fall back to one. Public RenderState rejects non-finite widths. No per-frame GL capability readback; cache resets on renderer initialize.
- SDK gizmos request widths 2/4 while SDL requests forward-compatible GL. An exception during editor-tool rendering aborts later GUI/GBuffer overlay work and discards RenderDoc capture; hiding tools avoids that path. This explains the observed G dependence, but the actual running SDK after rebuild is not yet verified.
- Core regression passed: GlRendererLineWidthTest and DebugGroupBalanceTest. SDK capture-discard branch now reports preview failure instead of silently returning. Existing FG/debug groups retained.
- Isolated SDK capture classes compiled. Original RenderDocSmoke stopped at unrelated non-runtime annotation reflection; temporary ignored test copy bypassed only that check and added a width-4 wireframe. Settings/native API passed, GL4.3 initialized on RTX5060Ti, then the process exited unsuccessfully without a capture or Java stack in verification.log. Native capture and group replay are NOT verified; no complete SDK build/deployment was done. Preserve concurrent SDK icon/UI/GI edits.

## 2026-11-17 CodeBuddy nested debug-group repair
- RenderManager.renderGeometry and RenderQueue.renderQueue/renderShadowQueue now pop OpenGL debug groups in finally blocks. A material/geometry failure no longer leaves nested groups that later cause Internal stack overflow (1283) at glPushDebugGroup and hide the original failure.
- Added RenderDebugGroupTest for opaque and shadow failure paths. JUnit XML confirms RenderDebugGroupTest 2/2 and FrameGraphTest 22/22 with zero failures/errors. Gradle subsequently reported a problems-report TimeoutException, so this is not recorded as an overall BUILD SUCCESSFUL.
- Copied the tested core JAR into the SDK release and build/cluster runtime directories. Actual SDK J3O opening still needs native verification. No commit/push.

## 2026-11-17 sky lighting intensity
- Added serialized SkyLight intensity, finite/nonnegative, default and old-file fallback 1. Phong/PBR environment shaders scale sky diffuse and fallback specular; background/local probes unchanged. No recapture needed; existing GI is not recomputed. SDK exposes this value on Sky geometry and SkyLight. Requires paired engine export/SDK rebuild.
- Extended TestSkyLight smoke phases for 0/.5/1 across four paths and both materials. Only source/diff inspection performed; no compile/GPU/persistence run per existing preference. No commit/push.

## 2026-11-18 SkyLight transport audit (analysis, not a new solver)
- User rejects treating a renamed legacy LightProbe as UE5-equivalent skylight. Compared Epic Sky Lights and Lumen GI documentation with SkyLightControl, EnvironmentLighting.bind, GiSceneBaker.Capture.color, GiBakeJob and GI/ProbeSampling.glsllib.
- Current separated-sky bake removes directly visible sky pixels from surface-radiance SH; runtime adds sky SH times cosine-weighted scalar visibility. This avoids that specific double-counting case, but is not directional radiance-times-visibility transport and can fail for colored/directional skies.
- Sky-driven surface bounce is baked into volume radiance alongside other sources, so changing SkyLight intensity does not scale/recompute it. Current data cannot selectively rescale sky bounce without source decomposition/rebaking. No claim of dynamic Lumen equivalence.
- Legacy total-irradiance volumes suppress runtime sky diffuse in covered regions. Legacy local LightProbe diffuseEnabled=true causes EnvironmentLighting.bind to zero g_SkySh when that probe is selected. Both can explain weak sky-intensity response, but the user's live scene cause is not established.
- Further audit needed: diffuse-only capture transport, indirect sky shadowing while shading captured surfaces, reflection visibility, all rendering paths and intensity 0/1/2 isolation tests. No lighting-model edits made during this analysis; these are pending checks, not completed features.
- Sources: https://dev.epicgames.com/documentation/unreal-engine/sky-lights-in-unreal-engine ; https://dev.epicgames.com/documentation/en-us/unreal-engine/lumen-global-illumination-and-reflections-in-unreal-engine . Lumen sky occlusion is part of Final Gather, Lightmass and non-Lumen DFAO are separate paths.

## 2026-11-18 independent sky and separated visibility implementation
- SkyLight now extends Light, uses Type.Sky and owns capture SH/cubemap/intensity/revision. No local position, area, probe selection or diffuse replacement semantics. Existing serialized sky field names are retained; new-format save/load tested, historical binary fixtures not yet exercised. Applications/SDK using SkyLight as LightProbe must migrate. SkyLight.fromEnvironment explicitly converts legacy global environments; SDK preview environments use it.
- Local LightProbe renders specular only, even if legacy diffuseEnabled=true; the legacy flag/SH remain serialized for explicit migration. Sky SH is never suppressed by a selected local probe. Existing reflection coverage blends local versus sky specular rather than adding both at full strength.
- Existing separate skyVisibility SH supplies cosine-weighted visibility plus its normalized first angular moment for a bent-normal sky-diffuse approximation. No new GPU texture/channel, no SDF, no full radiance-transfer matrix. Missing/invalid/unloaded/outside volume coverage uses sky visibility one. Legacy total-irradiance data keeps its old replacement semantics. GiProbeData exposes LightingContent without relabeling or converting data.
- Original volume irradiance, distance moments, validity, normal/visibility weighting and the pre-existing geometric-normal filtering fix are preserved. New calculations have separate sky accumulators and affect only sky diffuse. Full/compact storage regression compares original irradiance/moment payloads byte-for-byte across absent/zero/nonzero sky fields.
- Static policy: volume records sky signature on successful publication, including external-resource volumes; sky intensity/enabled/diffuse/SH/capture changes mark it stale but do not discard or rescale baked bounce. Legacy signatures are Unknown. Changing sky during a bake aborts it; checkpoints include sky identity. Status checks scan the scene on explicit query/bake step, not per draw. Scene topology changes conservatively also mark stale. No automatic rebake; original sky-driven surface bounce remains frozen until manual rebake.
- Validation: targeted JUnit GiSkyIsolationTest (2), SkyLightLifecycleTest (3), GiProbeDataTest (2), GiProbeVolumeTransformTest (4): 11/11 pass. Engine compile and targeted SDK compile passed. Native RTX5060Ti GL4.3 skyLightSmoke passed Phong/PBR in Forward/Deferred/CPU tiled/GPU tiled. New runnable TestSkyVolumeComposition / skyVolumeCompositionSmoke passed 288 cases (outdoor/enclosed/window x four sky/GI/reflection combinations x two materials x intensity0/1/2 x four paths), plus six directional-sky checks. Existing giVisibilityFilteringSmoke and giCompactVisibilitySmoke both pass. GPU log is local ignored .gradle/sky-check/gpu.log.
- Limits: black-walled acceptance rooms deliberately isolate visibility/composition; they do not validate multi-bounce transport. Existing raster capture shading of bounce surfaces was not replaced, as requested to preserve GI behavior. Bent normal is a low-frequency diffuse approximation, not exact colored-sky transport or specular visibility. Sky specular retains existing fallback/AO behavior; local reflection captures must be refreshed separately after environment changes. No SDF/real-time GI solver or automatic dynamic sky-bounce rescaling added.
- Source pairing: engine base17df591af and SDK base14dadd89 plus these working changes. SDK has independent sky properties, refresh action and GI Sky bake status; its three global preview environments migrate explicitly. Ten SDK sources compile; actual rebuilt SDK native UI not verified. No full SDK build/deployment or push. Preserve unrelated postprocessing, shader visibility and SDK UI work.
- Additional SDK headless MaterialUiSmoke reached MATERIAL_UI_SMOKE_PASS after updating its legacy-environment injection to SkyLight. The mixed runtime also triggered an unrelated AssetBrowserStartup HeadlessException on EDT and sandbox preference warnings; this is not recorded as a clean full SDK UI pass. Targeted source compilation and engine GPU results above remain the validated boundary.


## 2026-11-18 fork source snapshot
- User requested committing and pushing current engine and SDK source changes to the existing lm165678 forks. Includes lighting/GI, editor/UI, postprocessing source, tests, icons and handoff/roadmap changes. Generated archives, extracted assets/native libraries, automatic SDK version metadata and the local engine proxy remain outside this source snapshot.
- This Git operation does not add build or runtime validation. Earlier per-feature results and limitations remain applicable; not a fully validated binary release. Paired implementation hashes are recorded in a following documentation commit.


## 2026-11-18 paired implementation snapshot
- Engine implementation: 619ed3e24d8c2bc1012d928ee22b46fe97641a06 (dev_fix_lightprobe_issue).
- SDK implementation: 788da869f934480e11e38d612ad5b74117de5929 (master).
- These are paired source snapshots; the following commits only record this pairing. Prior validation results and limitations remain applicable. No additional full SDK build or binary deployment for this Git operation.

## 2026-11-19 physics portability backlog only
- User requested recording, not implementation. Added neutral collision asset / JBullet-Minie adapters checklist to RENDERING_QUALITY_ROADMAP.md: independent backend selection, no-backend model loading, capability policy, versioned caches, legacy migration and isolated backend tests. No runtime or SDK behavior changed for this request.

## 2026-11-19 final curved receiver verification
- Final production shader resources (no override) passed compact visibility, confidence continuity, cell continuity and wide/plane sweep native checks; logs .gradle/arch-artifact-check/final-{compact,confidence,cells,wide}.log. Actual TestScene2 arch rendered successfully in Forward/Deferred/TiledDeferredCPU/TiledDeferredGPU; final-*.png inspected, hard strip removed. TestScene2 source hash unchanged.
- User confirms TestScene3 exists only on other computer and cannot be tested here; remains unverified. SDK was not rebuilt/deployed, no commit/push. Only GI shader resources, example comments and this task's handoff notes are ours; concurrent animation/roadmap changes retained.

## 2026-11-19 standalone TestGame performance inspection (no optimization)
- User confirms MainGame means D:/MyWorks/Jme3/Projects/TestGame/src/mygame/Main.java: load Scenes/TestScene2.j3o and RenderManager TiledDeferredGPU. No project source/scene changes. Actual scene has103 geometries,262267 triangles,103 material identities,1 light,1GI volume and serialized WorldSettings FPP. Current GPU runtime reports RTX5060Ti.
- Isolated offscreen diagnostic1280x720, fixed arch camera, VSync off/no cap,300 warmup/1000 timed frames: complete4.099ms(~244FPS), noGI1.701ms(~588FPS). Independent no-post/no-shadow/no-physics runs varied4.6..5.4ms rather than clean improvements; these are exploratory timings, not controlled effect cost subtraction or actual user's unknown display resolution. No1000FPS entitlement from model count.
- Separate5000-frame JFR profile run overhead changed mean to7.07ms; do not compare it directly to unprofiled FPS. Last20s jME-thread328 execution samples: GPUScene prepare44/MaterialWatch.changed43 inclusive, FrameGraph.compile33, Material.render46; HashMap/parameter checks/sort work visible. Sampling identifies optimization candidates, not proof of GPU or CPU saturation and not evidence of repeated mesh buffer rebuild/leak. Initial JPEG decoding excluded from last20s summary.
- Local harness/logs .gradle/arch-artifact-check/MainPerformance.java,mainperf-*.log,mainperf.jfr. No production rendering/quality settings were changed, no full SDK build, commit or push.

## 2026-11-22 Many-light shadow assessment (plan only)

- Recorded the user-requested PointLight/SpotLight capacity and performance backlog in RENDERING_QUALITY_ROADMAP.md. The reported packed-atlas exception checks texture height or estimated bytes; current source defaults to 128 MiB and separately limits active shadow lights to 64. Runtime values were not captured.
- Read local H:/MyFiles/Sources/TileBasedShadows sources: adaptive quadtree depth atlas, GPU mesh/light intersection and indirect commands, and four-face tetrahedral point shadows. Useful design reference, not a drop-in dependency; spot lights, robust overflow, stable allocation/cache and general jME material/deformation support require additional work. Prioritize direct depth atlas and resolution allocation before GPU batching and optional tetrahedral projection.
- Documentation only; no runtime edits, external demo execution, benchmark, SDK integration or compatibility revision change. Existing unrelated working-tree changes preserved.
- User requested preserving the discussion and a reminder. The roadmap now records scope estimates and the three-stage sequence: direct depth atlas/resolution allocation, GPU batching, then optional tetrahedral point shadows. On resuming shadows, PointLight/SpotLight, many-light performance or atlas overflow work, proactively remind the user of this backlog. This is a work-resumption reminder, not a scheduled notification or implementation authorization.

## 2026-11-22 开发待办提醒

- VT 模块重构（含 LightProbe 烘焙评估）和 Virtual Shadow Maps 已加入 [渲染路线图](RENDERING_QUALITY_ROADMAP.md)。完善地形编辑器已加入 SDK 的 `DEV_HANDOFF.md`。下次继续纹理流送、探针烘焙、阴影或地形相关工作时，先提醒用户对应待办。
- 本次只更新计划，无实现、构建或兼容版本变更。提醒随相关开发会话触发。

## 2026-11-22 Paired source checkpoint

- Implementation pair: SDK 217d403bc968311e34cb8ab6f5f2bb0ad93c2b7e (master), engine 7b31f949e3bdfb3d1332a6b3abf6034875979869 (dev_fix_lightprobe_issue). Documentation-only commits follow.
- Current sources/tests and prior validation records are collected; no additional full build or full-suite run for this push. SDK generated templates, native libraries, testdata JAR, generated ZIPs and local build counters remain local.
- Fork destinations: lm165678/jmesdk and lm165678/jmonkeyengine. Remote success must be verified after pushing.

## 2026-11-22 普通 GI Probe Volume 粗层与空间细块流送

- 后续提醒：下次继续 GI、探针密度、粗细层流送或 Volume 重叠优化时，主动提醒用户查看 [统一 GI 探针布局与手动密度体积](RENDERING_QUALITY_ROADMAP.md#待办统一-gi-探针布局与手动密度体积2026-11-22)。待办包含 UE4 式自动细分、允许密度范围与重叠规则，以及 `TestScene5` 页池和混合验收。本条仅登记计划。

- SDK 普通规则网格烘焙可使用 GiProbeStreamingData：从已捕获结果抽取覆盖原体积的粗网格，每轴最多 8 个样本，低分辨率距离纹理保留原编码；每个细块为 4 格/轴，附最多两格采样边界，保留细层的 SH、位置偏移、有效性和距离统计。粗层及块目录写入 J3O，细块分别保存为压缩资产。旧内嵌网格和旧 .giprobe 可照常加载，已有资产需要以新流程重烘焙才转换。
- SceneServicesState 读取附加场景的 WorldSettings。默认预取 64 世界单位，细层探针上限 8192（含采样边界），GPU 图集 64 MiB。距离和探针预算下一次更新生效，图集变化重建图集，0 个细探针使用粗层。新目录的粗层优先于细块驻留并独立于细层相机半径。图集仍有 16 个根描述槽，细块有独立的 112 个槽，实际容量受预算和纹理尺寸限制。
- Shader 从空间坐标查一个细块槽。完整上传后才发布索引，卸载时清除索引并恢复粗层。细块内部只取细层，有缺块的内部边缘渐变至粗层。不同 Volume 仍按原有区域规则混合。旧自定义 GI 材质继续获得原格式的根层元数据。
- RTX 5080 / OpenGL 4.3，JDK25 定向编译与 GI_BRICK_STREAMING_PASS、GI_ADAPTIVE_PASS 通过。新流水线覆盖实际烘焙、J3O 自动配置、两区域按需读取、0 预算与资源缺失粗层回退，以及四渲染路径。TestGiSurfaceProbes 在基线和本改动均触发亮度 0/0 断言。用户项目的大场景效果和显存性能仍待完整运行验证。对应引擎与 SDK 实现基线分别为 86a9556b4、aea7fdbe。未构建 SDK 或替换安装。
- 配套实现提交为引擎 8ba8a08ad 与 SDK 3038dd49。只读检查 TestGame 最近保存的 TestScene5.j3o 两份旧烘焙均存在，能独立解压。15³ 与 10³ 网格的距离纹理分别占 928 行和 512 行，旧 64 MiB 图集只有 1364 行。使用真实资产重放 GiPagePool 分配，64 MiB 拒绝第二份，80 MiB 可同时提交（TEST_SCENE_5_LEGACY_ADMISSION_PASS）。这是分配复现，未运行该场景的完整交互渲染。

## 2026-11-22 GI Volume 重叠的局部优先与边缘过渡

- Shader 先用体积描述和世界坐标选出最小的覆盖 Volume，再读取探针。一个有效普通规则网格的内部最多检查 8 个候选探针。局部无可用探针时继续查找后续 Volume。边缘只混合一个可用备选 Volume，若同处粗细层过渡或需要无效网格回退，则可能检查更多候选。
- 内侧过渡默认按原细网格的一格宽，逐轴限制在覆盖尺寸的四分之一。显式 FadeDistance 可指定宽度。共享的包围盒面不触发两者之间的交接，例如共用地面的两个区域仍可沿水平边缘渐变。备选 Volume 会补足显式淡出损失的覆盖，有完整大区覆盖时避免压暗。孤立 Volume 保留原淡出规则，粗细层文件、流送设置和 J3O 格式保持兼容。
- Windows RTX 5080 / OpenGL 4.3 验证 TestGiProbeRegions 的自动和显式边缘在 Forward、Deferred、TiledDeferredCPU、TiledDeferredGPU 通过。覆盖局部独占颜色、共享地面的边缘、两个无效小 Volume 的顺序回退、过渡亮度和覆盖范围。GI_BRICK_STREAMING_PASS 及 GI_ADAPTIVE_PASS 通过。分离天空与总光照的 SKY_VOLUME_COMPOSITION_PASS / SKY_TOTAL_COMPOSITION_PASS 各通过 288 组合与 6 个专项检查。未测用户项目的实际帧耗时，未构建 SDK。基线引擎 1cd148e4c，兼容 SDK 实现 3038dd49。

## 2026-11-24 tagged Lightmap assets and separated sky

- Compatible implementation commits: engine `6f6f25694ec61a7dc6942bb9198dd103d300ab8f` and SDK `20f7d4fc69307508df7bc45f5a1f5c9d7655ddce`. The SDK smoke checks the generated MIME resolver, DataObject dispatch, and Lightmap channels.
- New Lightmap J3O files have a ProbeLightmapAsset root and a validated layout ID. The payload stays linear RGBA16F. The first band stores baked irradiance and coverage, the optional second band stores signed bent direction and sky visibility. Runtime unwraps the payload before applying the existing per-geometry material parameter. Bare RGBA16F Texture2D files remain supported as legacy single-band lightmaps.
- ProbeLightmapRegion selects intersecting roots and relevant fine bricks with bounded background I/O, then uses the live page pool and overlap shader on the render thread. Over-budget or incomplete fields keep live probes. Cached full-coverage texels preserve runtime sky changes without duplicating total-sky diffuse. Partial coverage and nonstatic geometry use live probes. Simplified LODs, directional surface irradiance and virtual-texture residency remain separate work.
- Fixed the single Chebyshev branch placement in the receiver shader. The source-resource classpath must precede previously exported jars during direct OpenGL tests. Tested Java 11 engine compilation and RTX 5080 OpenGL 4.3 probeLightmapSmoke using current shaders, including total/separate sky, overlapped roots, a streamed fine-brick directory, tagged J3O loading and distance/mobility fallback. No scene performance claim.

## 2026-11-24 Scene-authored GPU Scene LOD

- Automatic GPU Scene uses projected diameters of 80, 30, 10 and 3 pixels by default. Each viewport root uses the highest-priority enabled WorldSettings with authored thresholds in its subtree. Loading and attaching a scene J3O applies its thresholds, and detaching it restores the remaining override or defaults. Explicit pipelines keep their own configuration.
- RTX 5080 OpenGL 4.3 `:jme3-examples:gpuSettingsLwjgl3Check` passed. The GPU reported 393300 triangles with the full-detail test override, 181056 with defaults, 11370 with a reloaded J3O override, and 181056 after detaching it. Existing Forward, Deferred and unsupported-device checks passed.
- Paired SDK implementation is the SceneComposer GPU Scene LOD panel, based on SDK `20f7d4fc` and engine `23cb12575`. The SDK classes compiled against the updated engine. Full SDK packaging and interactive editor acceptance remain to be run.

## 2026-11-24 Unity behaviour and linked prefab runtime

- Paired implementation engine `b03115aad` and SDK `7fa7f283`. Export the paired local engine before building the SDK. Game projects depend on the same `jme3-unity-runtime` artifact and attach UnityBehaviourState to the imported subtree. Fixed steps require explicit dispatch on the game thread. Loading and editing remain passive until an application enables the state.
- The runtime uses AbstractControl, per-instance saved fields and references, explicit Awake/Enable/Start/Update/Late/Fixed/Disable/Destroy phases, and a serialized script binding so SDK preview can reopen J3O before the generated project classes exist. Linked prefab J3O restores a separate clone plus ordered overrides before dispatch. Current scope covers supported text assets and local references; complex cross-instance references and binary Unity deserialization remain pending.
- JDK 25 --release 11 runtime compilation and NetBeans annotation processing passed. Separate SDK smoke compiled generated Java and verified passive reopen, two isolated door instances, and lifecycle. Actual Unity scenes, linked prefab updates, three LakeSideCabin FBX J3O+DDS reopens and FPS Door Variant passed. A local Simple Fog material experiment passed native OpenGL depth-fade verification. Full Gradle/SDK export was blocked by the local Gradle/Groovy worker startup crash; details and pending GUI conversion are in the SDK handoff. Logs and experiment outputs remain in build/unity-runtime-check.

## 2026-11-24 Probe Lightmap chart gutters

- New bakes extend the nearest rasterized texel into two texels of empty UV gutter. The bake tracks raster occupancy separately from probe coverage, preserving covered geometry with no probes. Both atlas bands use the same source texel and keep the existing file layout.
- SDK `794577e9` uses the updated baker after engine export, with its existing xatlas padding and retained imported UV2. Re-bake existing lightmaps. Imported charts need sufficient space at the bake resolution. TestScene2 was not rebaked for validation.
- RTX 5080 OpenGL 4.3 `:jme3-examples:probeLightmapSmoke` passed for single/dual-band gutters, J3O storage and streaming. A CPU probe checked adjacent chart colors, sky alignment and preservation of zero-coverage geometry.

## 2026-11-24 Continuous runtime Lightmap coverage

- The material shader uses baked irradiance and live probes together at partial coverage. The irradiance is already weighted by the baked texture's alpha. Live probes contribute the remaining fraction. Full coverage still skips the live query. This uses existing Lightmap J3O data with SDK `da858683`, without rebaking.
- RTX 5080 native readback reproduced a jump from 0 to 2.545 at 99.8% versus full coverage with the old shader. The same test passed with continuous coverage. The native Lightmap bake/stream, FSR2 backend and full FSR1/FSR2 upscaling examples passed via Java with the SDK native library setup. TestScene2 was not visually verified.

## 2026-11-24 Translucent Lightmap and Probe GI follow-up

- On resuming Lightmap, Probe GI or translucent rendering optimization, remind the user of the roadmap checklist for translucent receivers and bake contributors. Check forward/deferred transparency, layered alpha, Lightmap coverage and streaming fallback before deciding if a fix is needed. Pending validation only.

## 2026-11-24 ongoing Lightmap mobility / TAA investigation
- This thread changed Spatial.setMobility to notify RENDERING only when authored policy changes, and Geometry.usesResidentProbeLightmap to reject nonstatic resolved mobility immediately. SceneChangeListenerTest covers parent inheritance, explicit Static child, restoration and no redundant notification. Gradle test passed. No SDK build/deployment or commit.
- Concurrent thread owns GiLinearMoments repacking/ProbeSampling changes. Reverted this thread's temporary GiPagePool width expansion to avoid conflict. Combined GiLinearMomentsTest/GiPagePoolTest/SceneChangeListenerTest passed (build/probe-diagnostics/combined.log). Actual TestScene2 first fine brick moments1024x96 passes mock-renderer offer/upload/publication after repack (fine.log); this does not establish full SDK residency.
- Read-only actual scene:103 geometries, Static inherited, all UV2 and ProbeLightmapControl, one streamed volume. Video D:/MyFiles/Band/bandicam 2026-11-24 15-23-21-031.mp4 is6s/60fps; extracted sequential crops under build/probe-diagnostics. User confirms stationary camera, GPU Scene enabled, TAA base-pass velocity enabled; camera(-.0730,4.8406,-.9071),direction(.9416,-.1416,-.3055),far500.
- TAA remains unresolved. Temporary TemporalMapCapture compares saved Lightmaps/live dense probes with fixed camera, saved exposure, TiledDeferredGPU and GPU Scene; both exhibit similar whole-image red-channel mean consecutive-frame differences around0.00035..0.00044 at user camera. Separate velocity-pass comparison similar. These are not proof of SDK visual parity or a fix. Need verify velocity validity/history rejection and SDK-only state differences; do not claim Lightmap-only issue reproduced or solved. Original assets untouched. Diagnostics under build/probe-diagnostics are local, not deliverable source.

## 2026-11-24 material normals and Lightmap-only static coverage
- User forbids using runtime probes to hide Static Lightmap artifacts. Rejected and removed the screen-footprint-based live GI blend. A bound Static Lightmap now supplies its own diffuse result at all coverage values. Unbound receivers retain existing compatibility behavior; this does not enforce a global bake requirement.
- Built-in PBR Lightmap baking now uses UV0, authored tangent handedness, NormalType and NormalScale plus inherited overrides. UV2 remains the atlas destination, and geometric normals control receiver-plane visibility. SDK UV2 bake proxy now forwards source material/overrides. This captures a fixed normal and does not bake view-dependent parallax or add directional storage.
- Actual TestScene2 camera(-.9685,1.4577,-4.0737), direction(.6750,.3347,.6575): verified steps in old maps, smooth live-probe reference, and residual steps in 256 material-normal rebake. Selected 1024 material-normal bake reduced relative L1 versus dense live reference in the two marked crops from 9.62%/3.77% to 4.92%/1.97%; visible residual remains. Chart-invariant bake curvature candidate did not resolve the steps and was reverted. Do not deploy the rejected runtime probe blend or claim complete repair. Investigate UV2 chart density/packing and bake sampling next. Original project assets were read-only. Local evidence under build/probe-diagnostics.
- Final native probeLightmapSmoke passed: coverage 0/.5/1 interpolation, dual band bake/gutters and residency. SDK bake proxy and visualizer targeted javac passed. SDK color override requested: light blue coarse and cyan fine, yellow relocated/red invalid/gray unavailable/orange surface layout. No SDK build or installation. TAA remains a separate unresolved issue.

## 2026-11-24 arch UV2 subtexel bake and remaining seam
- Actual TestScene2 Forward camera(-1.4291,1.7144,-4.0038), direction(.8589,.1744,.4815). At 960x504, adjacent ray samples x524/525 around y150 hit null_6 triangles1703/1741. Matched edge positions and normals are identical but UV2 is split. Source texels(10,190)/(130,245) have red irradiance0.0635/0.2434, coverage1, sky weight0. First center has no UV triangle owner; second is owned by1741. Samplers are already bilinear. This proves a baked sampling and chart discontinuity in the measured area, not that every marked step has the same cause.
- Added offline 2x2 covered-sample resolve for maps <=512 per axis when the temporary target fits. Resolve both bands from the same covered raster samples, then apply existing gutters. Saved format, dimensions and static runtime shader are unchanged in this revision. Requires rebaking Lightmap with existing nonoverlapping UV2 and Probe bake. Candidate smooth-edge averaging only was ineffective in the actual fixture and was removed.
- On the exact screenshot camera the 256 subtexel bake reduces error relative to an isolated live reference in the two diagnostic crops (9.26% to7.67%,3.39% to3.06%); blue-marked patch still shows obvious steps. Isolated2048 test on null_6 further reduces first-crop error to3.54%, but is diagnostic only, not the solution or a new default. Continue with chart-aware border ownership and thin-triangle UV coverage before claiming the artifact fixed. No runtime probe blend, no original asset write or SDK build.
- Native probeLightmapSmoke passed Shader/continuous coverage and bake streaming (build/probe-diagnostics/subtexel-smoke.log). Exact-camera crops and ray logs under build/probe-diagnostics are local diagnostic files.

## 2026-11-24 chart-aware Lightmap gutters, blue arch still open
- Offline gutter dilation now derives the closest UV island from triangle UV2 footprints and copies only a covered texel from that island. No eligible texel leaves the gutter empty. Both irradiance and sky bands keep the same source. Packed float UV2 triangle meshes use the ownership path; other layouts retain the prior filler. No runtime probe sampling or output resolution change.
- Focused ProbeLightmapChartOwnershipTest confirms a narrow island does not borrow a closer sample from a different chart, including the case with no own sample. Native probeLightmapSmoke passed continuous coverage and residency. Logs build/probe-diagnostics/chart-gutter-{unit,smoke}.log.
- Actual blue arch null_6 seam triangles1703/1741 have matched geometric edge positions and normals but different material UV0 and tangents (arch-tangent.log). Respect authored shading seams. At fixed 256, chart-aware gutters kept blue crop relative error7.67% vs dense live reference, the same as prior four-sample bake. Repacking the suspect mesh at 256 gave8.64% while higher temporary 4x4 sampling gave7.36% (diagnostic only). Averaging smooth geometric seams worsened error; matching receiver plane orientation had no measurable effect; conservative geometry raster gave7.38% and failed gutter regression; wider baked probe interpolation worsened error. Rejected candidates removed. Final atlas format/size and existing probe assets unchanged. Original assets and SDK binaries untouched.
- Remaining: blue patch remains visible. A complete fix needs to preserve corner and material shading while allocating adequate spatial samples to narrow high-gradient charts or representing their irradiance differently. Do not claim same-resolution repack, chart-aware gutter or global resolution increase alone fixes the scene.

## 2026-11-24 targeted Lightmap UV edge recovery
- After 2x2 resolve, locate empty output texels within a texel footprint of a UV triangle. Small maps (up to 256 per axis with sufficient GPU limits) get a 4x4 temporary offline pass when needed. Only missing output pixels are updated and only fine samples from the same UV island contribute. Both bands use identical samples. Existing samples and original UV/material tangents are preserved; unsupported UV buffer layouts keep earlier behavior. Output dimensions and runtime Static Lightmap sampling are unchanged. Temporary GPU/readback cost increases on affected bakes only.
- ProbeLightmapChartOwnershipTest and native probeLightmapSmoke both pass (build/probe-diagnostics/missing-resolve-test.log). Test checks same-island restriction, preserved valid texels, and sky-band alignment.
- Exact TestScene2 Forward camera and selected 256 maps: diagnostic blue crop difference vs identical dense live reference falls 7.67% -> 7.30%; other crop 3.06% -> 3.00%. The blue edge remains visible. Before/after crop build/probe-diagnostics/material-missing-resolve/blue-arch-compare.png. Treat this as a partial correction to missed UV samples, not full arch repair. Original scene/assets unchanged; no SDK build or deployment.

## 2026-11-24 Godot-inspired offline seam blend
- After chart-aware dilation, match split UV2 edges by equal 3D endpoint positions and vertex normals. Sample the paired UV bilinearly at the same position along the edge and fade the correction over a 1.5-texel band. Copy only matching island taps, use a stable input atlas, and preserve the original destination coverage and sky band. This is an independent CPU bake implementation inspired by Godot LightmapperRD and lm_blendseams.glsl, not a copy of the GPU pass. No runtime Probe sampling, asset format change, or resolution increase.
- Native probeLightmapSmoke and ProbeLightmapChartOwnershipTest passed. On actual TestScene2 exact Forward camera / 256 map the hard steps visibly recede in the blue crop. User confirmed the right-hand crop looks fixed. Diff against the isolated live reference in the blue crop rises 7.30% -> 12.66%, so local brightness shifts despite a visually smoother seam. Do not extrapolate this to other assets or claim lightmap/reference equivalence.
- Before/after crop build/probe-diagnostics/material-godot-seam/blue-arch-compare.png. Reuse valid UV2 and probe data; regenerate affected Lightmaps to apply this bake-only correction. Original scene unmodified; SDK not built or deployed.

## 2026-11-24 Lightmap publication and visual acceptance
- User accepted the local brightness difference after Godot-inspired seam blending in the reported TestScene2 Forward crop. Adopt the visual improvement at the tested camera; the change does not establish equivalence to live probes or eliminate all artifacts. TAA flicker remains a separate issue.
- Publication scope: inherited Dynamic disables resident Static Lightmaps; Static draws with a resident map do not mix live probes. PBR material-normal capture, covered subtexel resolve, chart-aware gutters, missing-sample recovery and offline seam blending are included. Existing valid UV2 and probe data can be reused to rebake affected maps.
- Verified targeted SceneChangeListenerTest, ProbeLightmapChartOwnershipTest and native probeLightmapSmoke, plus actual TestScene2 before/after capture. The SDK remains user-built. No generated diagnostics or unrelated editor work included in this publication.

## 2026-11-25 virtual texture discussion archive

- The full VT discussion is in [docs/virtual-texturing/VT_DISCUSSION_2026-11-25.md](docs/virtual-texturing/VT_DISCUSSION_2026-11-25.md). The rendering roadmap links the archive and records when to remind the user about VT development.
- The discussion covers migration, feedback and page pools, renderer and SDK integration, Lightmap streaming, budgeted bake regions, and prototype versus full first-release scope. This is documentation only. Implementation and runtime validation are pending.

## 2026-11-24 compatible publication revisions
- Engine implementation c4b822805d0034b587fd1fcbde30ef1014f65c7d on dev_fix_lightprobe_issue and SDK implementation 1922914c11184d59393bb475c05d8590b69a4f34 on master. Use this pair for the Lightmap, GI display, AWT presentation and related SDK changes. Documentation-only commits may follow these revisions.

## 2026-11-25 Lightmap seam option and static LOD playback

- Engine baseline 1049475d5 with paired SDK baseline a16cb9d4 and local source edits. ProbeLightmapBaker.bakeField defaults to offline UV2 seam blending and accepts an explicit boolean to bypass that last stage. Coverage resolution, chart-aware gutters and sky visibility are preserved. Existing maps need rebaking to change the result; existing valid UV2 can be reused.
- Static geometry reuses a resident Lightmap at all mesh LODs, including without a live Probe Volume. Static geometry with no resident map receives no live diffuse Probe Volume GI; Dynamic and LocalDynamic do. Direct lighting and environment/reflection paths remain separate. Offline bounce capture still uses the preceding probe bake and masks old resident maps. Automatic GPU Scene batches separate the mobility policies; individual baked map overrides continue through the normal draw queues. Manual InstancedNode/BatchNode per-instance baked maps are outside this change. Existing simplified meshes still need UV2 chart boundaries preserved to avoid sampling across islands.
- Gradle SceneChangeListenerTest, ProbeLightmapChartOwnershipTest and GpuSceneUvReplacementTest passed. RTX 5060 Ti / OpenGL 4.3 probeLightmapSmoke passed with GPU Scene on, comparing Forward and TiledDeferredGPU pixels at LOD0/1, confirming Static with no map skips probes and Dynamic uses them, removing the last volume, and streaming a saved Lightmap independently. Native single-chart seam on/off check and CPU paired-seam checks passed.
- A read-only TestScene2 re-bake sampled the screenshot camera at (-0.9231, 2.3561, -5.2543), direction (0.4252, 0.0483, 0.9038). The selected, baked null_37 receiver at its saved 256 resolution produced byte-identical RGBA16F atlases with seams off/on, and the captured frame was identical. This selective test does not reproduce the full SDK preview or determine the cause of the remaining visible seam. No original assets written.
- Lightmaps still use base-level bilinear filtering. A future mip bake should downsample the two bands independently, respect UV-island ownership and clamp to the mips that retain valid padding. The switch covers seam blending, not mip generation.

## 2026-11-25 Chart-safe Lightmap mip baking and playback

- The baker attempts explicit mip generation by default. Base pixels and asset layout remain intact. Each candidate level downsamples HDR irradiance and sky independently using texels from the same UV2 chart, then checks the bilinear footprint of the base geometry and all mesh LODs. Tight charts, conflicting footprints, a stacked-band boundary, unsupported UV/index layouts or insufficient same-chart samples truncate the mip chain. Some meshes retain only level zero. Mip playback uses fixed isotropic filtering and the renderer's explicit max-level clamp.
- WorldSettings.setLightmapMipEnabled defaults false and persists in the scene J3O. The game and SDK apply the setting to streamed maps on the render thread without replacing resident textures. Legacy base-only assets and backends without a partial-chain clamp continue using base-level bilinear filtering. Runtime does not generate missing mip data. Toggle chooses sampling only; stored mip bytes remain part of the asset and resident texture.
- Windows JDK 25 Gradle passed 15 tests for UV ownership, mip generation, playback/J3O and GL mip policy. RTX 5060 Ti / OpenGL 4.3 probeLightmapSmoke passed original seam/LOD/stream checks and native Forward/TiledDeferredGPU pixel checks for enabling and disabling a partial chain and enabling with a base-only legacy map. The sample waits for both live probe sources before checking dynamic GI. SDK targeted checkbox/J3O smoke also passed. Scene-specific mip counts and Sponza distance flicker have not been measured.
- Compatible local engine 111b7dd71 and SDK a16cb9d4 plus these source edits. No full SDK build, installation or scene-asset modifications.

## 2026-11-30 GI intensity layered Lightmap rollback

- User required a direct rollback of this task's per-Volume Lightmap contributions, texture arrays, runtime gains and shader sampling. Those additions and their new example/test/helper are removed. Core Lightmap sources and SDK ProbeLightmapAssets match their pre-change Git content; existing other-agent animation, fog and editor fixes remain. No new Apply / Regen button or intensity behavior was implemented; manual regeneration from existing Probe data is a pending request, not a completed feature.
- Current Java 11 core compilation and SDK targeted compilation pass. Eleven classes compiled separately from the old Lightmap source match restored bytecode exactly. Four native TestScene2 runs (640x320, Forward/GPU Scene, RTX5080) match the same eight RGBA32F TAA phases byte for byte. Timing varies substantially even between identical baseline runs; the requested <=1-3 FPS difference is NOT verified. CPU/GPU/presentation separation, raw timing and file-by-file rollback meanings are in docs/LIGHTMAP_ROLLBACK_VALIDATION.md.
- Existing TestProbeLightmap passes overlap, coverage, LOD/mobility, standalone residency, streaming and mip/legacy checks when its historical false mip/directional assumptions are specified explicitly in an ignored diagnostic copy. The unmodified old fixture times out at mip policy 0 against the independently changed true default; actual defaults and tracked fixture are preserved. Evidence: ignored build/lightmap-rollback. No SDK build/export/install/launch, commit or push was performed.

## 2026-11-30 Static versus Dynamic metal-rod specular inspection

- Read-only inspection of the user video QQ20261130-025825-HD.mp4 and saved TestScene2 at the screenshot camera ray-identifies the curtain rod as null_62, PBR Metallic=1 with metallic/roughness and normal textures. Saved WorldSettings enables GI specular occlusion (roughness 0.1..0.25); the saved volume has GI intensity 1.5 and EnvironmentLight specular GI intensity 0.05. Multiple ray-hit UV2 locations in its existing 256x512 sky-band Lightmap read nearest base texels RGBA=(0,0,0,0). This is CPU texture inspection, not bilinear/mip GPU pixel readback.
- Existing giEnvironmentSpecularFactor returns 1 without GI support; static support comes from cached Lightmap alpha while dynamic support comes from live Probe coverage. The zero cached support is consistent with stronger static rod reflections versus covered dynamic sampling, but actual dynamic GPU support and an isolated gain/occlusion toggle comparison have not yet been measured. Do not generalize this observation to every surface or declare the exact artifact fully reproduced.
- EnvironmentLight specular GI intensity is a GI Volume inspector property, runtime-only, default 0.05; 1 restores unscaled distant environment reflections without Probe/Lightmap rebaking. It is separate from the light intensity and diffuse GI intensity. Introduced by existing commit 1b3148a1b before the rejected Lightmap layering work. GI environment-specular shaders/helper/volume and sampling sources currently have no diff from HEAD; remaining Material/Technique/PBR diffs inspected here are independent volumetric-fog integration. No source behavior, scene asset or parameter was modified. Evidence: ignored build/specular-mobility-audit/{contact.png,InspectRod.java,inspect-final.log}. No SDK build/export/install/launch.
