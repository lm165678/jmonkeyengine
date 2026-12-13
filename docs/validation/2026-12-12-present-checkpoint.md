# RGIPresent implementation checkpoint

The v67 hash and Vulkan bindless fallback below identify this historical
checkpoint. See the [subsequent indexed-texture and example checks](2026-12-12-indexed-examples.md)
for changes to the recorder, feature coverage and performance evidence.

This is scoped Windows evidence, not completion of stage4, full SDK editor or
all-example acceptance. Source shaders and existing lighting algorithms were
not changed by this presentation work. The user builds the SDK.

## Latest compiled checks on Windows

[Machine-readable results](2026-12-12-present-followup.json) include the final
window runs, tessellation sweep and separate instrumented Scene6 results.
The earlier [functional runs](2026-12-12-present-functions.json) cover seven
other entries. Together the two reports cover the initial 12 flagged examples.
Eleven met the specific checks below. Both APIs hit the same serializer failure
in TestRemoteCall, which is excluded from Vulkan-specific failures. Two checks
used offscreen adaptations and one exercised the documented bindless fallback.
These results do not establish parity for the complete 432-entry inventory.

| Original entry | Scope and result |
| --- | --- |
| TestApplication | Both original mains complete Display, automatic fullscreen and OffscreenSurface. |
| TestMonitorApp | Both original mains enumerate the one available monitor and execute the settings action. Multiple monitors were unavailable. |
| app.TestContextRestart | Both original mains report 1440×900 windowed, 2560×1440 fullscreen, then 500×400 windowed. Preserve the selected backend on restart. Vulkan now dispatches both reshape overloads. |
| TestCanvas | Both original hosts render the embedded scene through hide/show, remove/reattach, both tab changes and stop/start. Each operation is followed by at least three native presents. |
| TestTessellationShader | Both backends draw nonuniform wireframes. Factors 5, 9 and 3 produce 1158, 1808 and 741 wire pixels, with exact matching RGBA at frames 60, 120 and 180. |

Native Canvas uses the LWJGL3 AWT bridge and a Vulkan surface. The SDK uses a
different AWT host. See [functional test instructions](../../tools/rgi/EXAMPLE_VALIDATION.md).
The Canvas actions run on the EDT and scene assertions on the application thread.
The sweep sets the live material directly. Physical input was not tested.
The existing AWT bridge reports an LWJGL build-version warning (3.4.2 vs 3.4.3).
The tested Windows paths completed without a linkage error.

Gradle with JDK 25 and offline dependencies completed
`:jme3-vulkan:verifyShaderCompilerArtifacts :jme3-vulkan:compileTestJava :jme3-examples:compileJava :jme3-vulkan:test`.
All 214 tests in 36 Vulkan reports passed without skips. Offline resolution for
org.lwjgl:lwjgl-shaderc uses the pinned bundle. See build/rgi-stage4-compile-r8.log.
The final native checks use the rebuilt classes and include the diagnostic
allocator dependency missing from some earlier runs.

### Display and Canvas

With the same TestRGIPresent fixture across historical GL, current GL and VK,
all eight runs in build/rgi-stage4-run-final-present completed. The native
Display scene captures and visible client RGB match across the three paths.
VK resize and provider ownership release/restore finish on generation 2 with
148 and 89 native presents respectively. A provider handling presentation is
an extension point for a future frame generator. No FSR implementation was tested.

Both GL builds match on Canvas. With default desktop scaling a 640×480 logical
area has a 799×599 client. The 640×480 inputs match across all three paths.
GL leaves 171401 black pixels while VK fills the client, producing 222830
different client pixels. No change to the historical GL behavior was made.
With `-Dsun.java2d.uiScale=1.0`, all three clients match exactly in
build/rgi-stage4-run-final-scale1. Keep the default-scale issue open.

### Instrumented moving Scene6 rerun

build/rgi-stage4-scene6-profile-r1 uses 640×360 Forward, amplitude 0.125,
GPU Scene with bindless disabled, VSync off and RGIBypass=true. It uses 500
warm frames and 1200 samples. This is a diagnostic, separate from the sustained
controls below. CPU, GPU and platform medians can overlap and must not be summed.

| Path | Throughput FPS | CPU submit ms | GPU scene ms | Platform gap ms | GL swap ms |
| --- | ---: | ---: | ---: | ---: | ---: |
| Historical GL | 421.824 | 1.6394 | 0.310848 | 0.5245 | 0.4091 |
| Current GL | 717.086 | 0.9980 | 0.307008 | 0.1845 | 0.0959 |
| Current VK | 559.218 | 1.0496 | 0.308768 | 0.6065 | Unisolated |

The two GL PNG hashes match. Decoded 8-bit RGB differs between current GL and
Vulkan on 279 of 230400 pixels with maximum channel difference 7 and mean
absolute channel difference 0.001706. This capture does not identify the cause.
The VK platform gap includes composition, acquisition, presentation and other
outside-callback work. GPU scene timing excludes final output. Neither this one
short run nor the noisy long controls establish stable performance parity.

## v67 provenance

VulkanParallelRecorder.java was restored from the retained pre-v71 source, not
disabled with a property. SHA256:
`777f7f7fec90551c084700428588144e7427e9a2289445afc026ac91277831f6`.
All seven generated classes match the isolated v67 runtime byte-for-byte when
compiled with the original compiler/options. Gradle debug metadata can differ.
Proof: build/rgi-v67-recorder-source-proof/proof.json. Later example compatibility
fixes remain; the workspace is v67 plus those fixes and new presentation work.

## Native output and lifecycle

The pre-Present OpenGL reference is frozen in
build/rgi-present-baseline-20261212. Its Vulkan classes are not the restored
v67 reference. Native checks use the same compiled test fixture in each pair.

| Check | Result | Evidence |
| --- | --- | --- |
| GL native SDR before/after | Scene/front bytes and own window client RGB identical | build/rgi-present-client-r1 |
| VK native SDR vs GL | Scene bytes and own window client RGB identical | Same directory |
| 4xMSAA GL vs VK | Scene bytes and own window client RGB identical | Same directory |
| VK two resizes and restore | Correct dimensions, generation2, native presents148 | Same directory |
| Custom ownership release/restore | Native chain released, then89native presents, generation2 | Same directory |
| GL Canvas before/after | Scene/front bytes and AWT client RGB identical | build/rgi-present-gl-canvas-hdr-r1 |
| Requested GL HDR | Existing FP16 scRGB route and callbacks run; final visible pixels unverified | Same directory |
| Original TestApplication | Window, automatic fullscreen and offscreen lifecycle finish both APIs, no application error marker | build/rgi-present-original-application-r2 |
| SDK PreviewPanelsContext host | Historical GL/current GL/current VK scene and own AWT client RGB identical; isolated application only | build/rgi-sdk-panels-native-r2 |

The client diagnostic uses GetDC on the test process's own visible window and
normalizes GDI alpha to255. It never captures a desktop bounding box. Ordinary
640x480 client hash is
`57805b5b368c1ab544cd7c6541b21905fae09748cb8b693df5ee74a75fe93590`;
4xMSAA is
`21ad82f98ae7ac3d14f09a8736a491cc81f1e62ce88c0b0c8a41ab55db0ff0aa`.
HDR GDI captures were uniform and are explicitly not accepted as visible HDR
evidence. Canvas client dimensions799x599 include the AWT container/display scale;
both versions match, but this is not a general DPI-matrix acceptance claim.

Initial raw UNORM Vulkan copies missed SDR encoding/origin conversion. The
corrected path uses linear RGBA16F composition and the unchanged existing Blit
material, then flips origin at WSI. An original-main rerun caught a GL hidden
offscreen swap null endpoint; corrected by retaining its original native swap.
Failed attempts remain in their earlier directories.

## Compilation, tests and preliminary timings

- 27 focused controller/context/settings/dialog tests pass, including provider
ownership restoration, failure cleanup and startup RGI/API preference/cancel.
The first dialog run hit sandbox registry denial; the approved isolated retry
passes. Logs: build/rgi-present-window-wip/unit-r10.log.
- 52 v67/compatibility regressions pass after WSI changes:
build/rgi-present-v67-regression-r2/unit.log. Initial manual compile omitted two
new source dependencies; retained failure is separate from the corrected run.
- Final full engine/examples Gradle compilation passes (52s), including WSI,
composition/settings, cleanup/fullscreen, AWT SPI, buffer-readback correction and
exception-safe WSI close: build/rgi-present-v67-gl-compile.log. Silent0xC0000005
shell exits and a Gradle daemon handshake failure are retained as failed attempts
in build/rgi-present-compile-attempts, separate from the successful compilation.
- Five SDK integration source files pass targeted javac compilation with the
current engine in build/rgi-sdk-preview-durable-check. No SDK build/export/
installation/start occurred. Reproducible tool:
tools/rgi/compile-sdk-preview-check.py runtime.json output-directory.

Scene6 preliminary instrumented moving-camera window check (640x360, Forward,
amplitude0.125,500warm frames/1200samples, GPU queries enabled, common nonbindless
GPU Scene configuration):

| Path | Throughput FPS | CPU submit median ms | Scene GPU median ms | Native GL swap median ms |
| --- | ---: | ---: | ---: | ---: |
| Historical GL | 322.528 | 2.3565 | 0.310816 | 0.5077 |
| Current GL | 320.881 | 2.3801 | 0.308768 | 0.5097 |
| Current VK | 309.498 | 1.5354 | 0.313120 | Not isolated |

Current GL images are byte-identical to historical GL. Vulkan scene images
still differ and are unclassified in this run. Vulkan's median interval is
2.5119ms but throughput is3.2310ms because of long frames; never report the
reciprocal median as overall throughput. Vulkan platform gap includes native
composition, acquisition, submission, presentation and other outside-callback
work. It is not a pure Present cost. GPU queries exclude final output work.

This one instrumented comparison is not final FPS acceptance. Retain a separate
uninstrumented ABBA measurement after sustained warmup. P0 must continue to
separate submission, GPU rendering and presentation. Full example coverage,
Vulkan HDR, multiple-window input/DPI/error coverage,
frame-generation integration and full SDK editor acceptance remain outstanding.

## Sustained throughput controls

build/rgi-present-scene6-long-abccba completed six serial runs with actual
Display640x360, Forward, camera amplitude0.125, GPU Scene/nonbindless, Bypass=true,
VSync off. Each renders for at least120seconds before2000warm frames and10000
samples. GPU queries and per-swap instrumentation are disabled for throughput.

| Run | Throughput FPS | CPU callback median ms | Platform gap median ms |
| --- | ---: | ---: | ---: |
| Historical GL0 | 580.766 | 1.1321 | 0.4359 |
| Current GL1 | 398.516 | 1.9026 | 0.6693 |
| Current VK2 | 508.329 | 1.1246 | 0.8189 |
| Current VK3 | 835.160 | 0.6309 | 0.4695 |
| Current GL4 | 556.362 | 1.2150 | 0.4514 |
| Historical GL5 | 381.907 | 1.9798 | 0.7042 |

Equal-frame pooled throughput (total frames/total measured wall time, not the
arithmetic average of FPS) is460.797historical GL,464.393current GL and631.990VK.
The aggregate does not show a GL regression, but large variation within unchanged
binaries prevents a stable10FPS acceptance claim or attribution to a particular
code change. CPU-frequency/system investigation remains deferred. This throughput
run intentionally does not measure GPU-only time; use the separate instrumented
table above. Its warmup-dependent images also vary between repeated historical
GL runs and are not deterministic pixel evidence. Fixed-frame native/client
checks remain the image evidence.

## SDK selection scope

Viewer3D RGI selection beside Render saves the next-start OpenGL/Vulkan preference.
The current shared renderer remains active until restart; scenes/projects are not
rewritten. An optional user preference question about live switching is pending;
restart behavior is the stated assumption. GL retains its prior default version.
The startup application dialog has backend and API-version choices. Vulkan uses
generic AWT panels, with no native Vulkan AWT swapchain/HDR claim. Existing
Lemur/dual-GUI and coding/scene Agent backlog remains untouched.

Native host check build/rgi-sdk-panels-native-r2 uses an isolated SimpleApplication
with the actual SDK PreviewPanelsContext class, never the SDK product. All nine
800x600 scene captures have SHA256
`e632588789d3cb7d5a7c9ed53d8c1d49b1935ce937ab59a816e436b3dcc577b4`;
all three799x599 own-window client RGB captures have SHA256
`2c9cf103e4c2ca29b4c33bdf4b993facc88732b3a4ff7818e29b5c617f0c09b0`.
Full SDK interaction/undo/scene recovery and packaging still require user builds.

## Intended-function example follow-up

The maintained runner tools/rgi/run-functional-backends.py compiles actual
example sources, preserves requested Display/Canvas in original mode, and keeps
explicit offscreen adaptations separate. It stores all logs and retries only
0xC0000005 exits with no stdout/stderr, never functional failures.

| Example | Result and scope | Evidence |
| --- | --- | --- |
| TestBareBonesApp | Both APIs initialize, update actual box rotation/bounds and destroy; offscreen adaptation | build/rgi-present-functional-r2 |
| TestAppStates | Both initialize AppState/root scene/Nifty processor, update and destroy; offscreen adaptation. VK silent startup failures retained, later rerun passes | GL same directory; VK build/rgi-present-functional-fixed-r2 |
| TestRemoteCall | Both hit Serializer registry locked registering RemoteObjectDefMessage. Shared example failure, excluded from VK-only defects; not a pass | build/rgi-present-functional-r2 |
| TestBindlessRendering | Both complete100000-model static/moving off/on checks; image changes0. VK uses the documented texture-unit fallback, not native bindless | GL build/rgi-present-gpu-functional-r2; VK build/rgi-present-gpu-functional-fixed-r1 |
| TestMultiDrawIndirect | Both complete static/moving checks, image changes0; actual draws1216to256 | Same directories |
| TestCommandCompaction | Both complete static/moving checks, image changes0; indirect commands1216to657 | Same directories |
| TestMaterialMerging | Both complete static/moving checks, image changes0; actual draws256to96 | GL same directory; VK build/rgi-present-functional-fixed-r2 |

These GPU examples use their own within-backend feature assertions. They do not
prove cross-backend pixel equivalence or general FPS acceptance. Native Vulkan
bindless remains unsupported. The runs log indirect/indirect-count capability
as enabled, so MDI/compaction results are actual feature execution, not a CPU
fallback inferred from successful startup. The original benchmark marker says
FEATURE_300K_PASS but the explicit requested workload is100000model roots and
266665registered geometries; do not report300000model execution.

Initial VK runs failed on synchronous buffer readback during an active graphics
pass. VulkanLegacyAdapter.RGIReadBufferData now suspends the compatibility pass,
matching its async snapshot counterpart. Ordinary draw code is unchanged. The
native RgiBufferUploadCheck regression now verifies draw/read-buffer/draw with
latest values, unchanged destination position and the second draw's green pixels.
All four GPU reruns above complete after this fix. Existing ReflectionAllocator
warnings under JDK25 and absent optional SaferAlloc diagnostics make these short
feature timings unsuitable for final throughput acceptance.

Still outstanding are Vulkan HDR and threaded Display, native bindless, broader
original-main interactions, full example review, repeatable FPS controls and
the remaining image differences. The current Vulkan presentation implementation
requires RGIBypass=true. See the latest compiled checks above for native Canvas
and tessellation results.

Final compiled-native rerun build/rgi-present-final-native-r1 passes ownership
release/restoration (89native presents/generation2) and resize (148/generation2).
Both source captures and own-window client RGB match the earlier fixed-frame
reference. Both use final Gradle fixture hash
`c7529deefef8f6a6fc9c8497edac5af1f75b9375aa91079233fd0b5095583e24`.
WSI close now frees native children in a finally block if GPU drain fails; normal
cleanup is covered by these native runs, but device loss was not fault-injected.
