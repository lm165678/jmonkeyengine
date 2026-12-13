# Windows Vulkan output and indexed material textures

Tested 12–13 December 2026 on Windows 11 with an RTX 5080 and JDK 25.
The engine base is `a9ad63029` plus local rendering work. The SDK base
is `1173df65a`. No SDK build or editor check was involved. See the
[measurements](2026-12-12-vulkan-output.json) and
[usage and limitations](../../jme3-vulkan/README.md#display-output).

## Functional checks

Offline Gradle compiled the engine and examples and verified the compiler
artifacts. The 240 Vulkan, 10 AWT, 19 selected core and 4 foliage tests
passed with no skips. Tests used an isolated Byte Buddy agent for Mockito.
The startup dialog resource checks cover English and Simplified Chinese.
RGI selects the renderer. API selects the requested version.

Run these checks on the display thread via the normal example launchers.

```text
./gradlew :jme3-examples:rgiVulkanDisplayOutputSmoke --args="--verify --require-hdr --require-hardware-srgb"
./gradlew :jme3-examples:hdrDisplayOutputSmoke -PvulkanDisplay -PverifyWorldOutput
```

The isolated native launches ran the corresponding entry points.
`TestVulkanDisplayOutput` negotiated shader sRGB, hardware sRGB, scRGB,
hardware sRGB and shader sRGB in that order, ending with a resize and
restart. Surface generations advanced from 0 through 4. The serialized
WorldSettings override and restoration checks passed on GL and Vulkan.
Canvas used SDR when HDR was requested.

A separate diagnostic copy read the actual WSI image after the blit and
before presentation. It added temporary transfer-source usage and readback.
Production has neither. The [Vulkan image blit rules](https://docs.vulkan.org/spec/latest/chapters/copies.html)
specify the sRGB conversion on write. The hardware path receives linear
FP16 data, so the output is encoded once.

| Surface | Center RGB | Gray ramp |
| --- | --- | --- |
| BGRA8 UNORM, shader sRGB | 118, 188, 255 | 0 to 255 |
| BGRA8 sRGB, hardware conversion | 118, 188, 255 | Byte-identical to shader output |
| RGBA16F, extended linear sRGB | 0.46924, 1.30371, 3.91211 | Monotonic from 0 to 4.85156, reference white 3 |

Reported headroom was 1.77858. This checks encoded values, not physical
panel luminance. Separate Windows client-area SDR captures of the Present
fixture matched across the frozen and revised GL and Vulkan builds and
hardware sRGB. HDR desktop screenshots were unsuitable for this check.

The final native checks used Khronos validation 1.4.304. No validation
errors were logged in the switch, mixed-texture, custom owner, 4x MSAA,
Canvas or fixed-window runs. An isolated counter recorded three final blit
recordings in 159 fixed-window presentations. MSAA with resize recorded
nine in 148. A fence guards slot reuse and every submission waits on the
acquired image. Changing the source allocation or swapchain invalidates
the recording. This optimization covers only the presentation transfer.

## Indexed textures

`tools/rgi/RgiIndexedMaterialCheck.java` exercised 2D, cube, 2D array, 3D
and 2D shadow samplers in one material with ordinary and indexed paths.
The initial five writes stayed at five for eight stable frames. Changes to
textures, sampling and depth comparison brought the diagnostic total to
ten. Serial, parallel, indexing-disabled and diagnostics-disabled launches
passed. The device reported capacity for 16,384 live pairs. Explicit
layouts, unsupported samplers and devices without the required descriptor
features retain their existing compatibility paths.

The 100,000-model `jme3test.gpuDrivenRendering.TestBindlessRendering`
diagnostic verified static and moving images with zero differing pixels
between ordinary and indexed sampling. Sixteen slots required sixteen
writes. The retained path recorded 871,872 prepared draw hits. Diagnostics
were disabled for the separate throughput runs.

The additional `--vulkan --benchmark --count=100000 --frames=240`
feature runs used 240 samples per phase with draw diagnostics disabled.
The first frozen build failed its moving workload assertion. Its partial
data remains in the JSON. Both current runs, the other baseline run and
a complete repeat of the failed baseline passed both exact image checks.

| Indexed sampling | Completed frozen runs, mean ms | Current runs, mean ms |
| --- | --- | --- |
| Static | 13.626 / 11.722 | 11.700 / 11.293 |
| Moving | 18.082 / 17.813 | 17.355 / 16.883 |

With indexing off in the same two current processes, moving frames took
16.373 / 16.789 ms. These shorter checks establish reuse and correctness
on this workload. Indexing did not consistently beat ordinary binding.

## P0 comparison

TestScene6, 640 × 360, Forward, GPU Scene, Bindless off, camera motion 0.125,
Display, VSync off, direct execution. Vulkan used the v67 worker policy with
parallel passes, retained geometry and prepared read-only buffers. The
before build is the frozen implementation from before this output and
typed texture change. The after build uses the current Gradle class directories.
An earlier comparison referenced a stale classpath. Its data was excluded.
Each long run had at least 120 s of rendering plus 2,000 warmup frames,
then 10,000 timed frames. Rates below use total frames over total time.

| Backend | Before FPS, two runs | After FPS, two runs | Weighted before → after |
| --- | --- | --- | --- |
| OpenGL | 132.58 / 123.88 | 129.87 / 125.29 | 128.08 → 127.53 |
| Vulkan | 913.75 / 547.43 | 952.18 / 855.03 | 684.67 → 900.99 |

GL changed by −0.55 FPS in this run. Its median platform gap ranged from
6.77 to 7.22 ms. Vulkan before varied by 366 FPS. A separate comparison
of corrected WSI recording every frame versus caching just the transfer
gave 976.03 / 483.75 and 924.29 / 489.59 FPS respectively. The results
show fewer recordings but cannot establish a repeatable speedup.

A separate mode comparison temporarily set the loaded scene's explicit
`Sdr` override to `Application` in memory. It verified the actual negotiated
mode and native present count after timing. The original J3O was unchanged.
The CPU, GPU and platform columns are median milliseconds from separate
500-warmup, 1,200-sample instrumented runs. The GPU query covers scene
rendering. The platform gap includes work outside the application callback
and cannot be treated as isolated present time. CPU and GPU work can overlap.

| Vulkan output | Long FPS, two runs | CPU submission | GPU rendering | Platform gap |
| --- | --- | --- | --- | --- |
| Shader sRGB | 1006.60 / 997.70 | 1.395 | 0.314 | 0.631 |
| Hardware sRGB | 935.56 / 961.54 | 1.439 | 0.317 | 0.630 |
| scRGB HDR | 787.47 / 1064.86 | 1.404 | 0.317 | 0.364 |

These results do not establish that hardware sRGB or HDR is faster.
Shader sRGB remains the default. Fixed-frame scene captures before output
conversion matched across all three Vulkan modes. The same-backend
before/after images matched in the fixed-frame check. GL versus Vulkan
still differed at 279 of 230,400 RGB pixels with maximum channel delta 7.
Long-run captures with different warmup histories also varied by one level,
including repeated baseline runs. Both renderers skipped the linked Sponza
lightmap after its source model changed. Full lighting parity remains open.

Windows multi-adapter and cross-monitor moves, physical display measurements,
the SDK embedded viewer and Vulkan Display with RGIBypass disabled remain
outside this validation. The earlier deferred Probe GI boundary case remains open.
