# RayFlux smooth distance transition

Tested on Windows with engine `3e9cc299227e` and SDK sources
`7443498c0e89`. Baseline engine `41f6577e828b`. The SDK itself was
neither built nor started.

## Use

In project Render or the scene's RayFlux settings, enable the GPU distance
field, clear **Shared voxelization** and **CPU far field + cards**, select
**Open distance field boundary**, then enable **Smooth distance transition**.
In the scene panel select the override on the left and
the value on the right. Apply and save the scene. Clear the value to opt
out or clear the override to inherit the project setting.

The persisted key is `sdfgi.smoothDistanceTransition`. Missing keys default
to false. The scene can retain its preference while an active CPU far field,
shared voxelization or a closed boundary suspends the effect. In Java,
copy `SDFGIAppState.getEffectiveSettings()`, change the flag with
`setSmoothDistanceTransition(boolean)` and apply the copy with
`setSettings` on the application thread. See `TestSdfGiSceneReplay` for
the command and project asset prerequisites. Switching the effective
sampling mode refills the probe history. A frozen preview keeps its last
published field until resumed.

## What changes

The recording crosses x=0 twice. The two 128³ distance fields in TestScene5
move in slabs of eight cells. A 17.37 cm move across the seam shifts the
fields by 4.6875 and 9.375 m. The probe grids can extend beyond those fields.
Holding the distance fields fixed substantially reduced the change after
stopping, even with the probe grids still scrolling.

The optional receiver limit follows the continuous tracking center. For
side N, its half extent is (N/2 − 5) times the outer cell pitch, allowing
four cells of snap and one endpoint. The existing two-probe smoothstep
now also handles that boundary. Distant contrast may decrease as lighting
fades toward the environment. At the transition into the coarsest field,
stable per-lane thresholds distribute the change across one slab. The
inner levels keep their old sampling. This avoids an observed change in
nearby leaf shadows when rotating the sun in Jungle.

No extra texture, dispatch, ray or probe budget was added. The ordinary
motion fade still uses its 0.5 s duration and existing high-speed adjustment.
The off path uses the original field eligibility and probe margin. A new
radius uniform is zero there. No Vulkan driver or light-rotation code changed.

## Reproduction

Isolated Vulkan TiledDeferredGPU, RTX 5080, JDK 25, 1386 × 614, 45° vertical
field of view, fixed 1/160 s simulation step. Each scene retained its saved
post processing. The application used the SDK preview settings adapter
without launching the IDE. The scene files were never written. The isolated
view can differ from the editor in exposure and overlays.

For the tree test, start at (−0.0892, 2.4638, 4.0121) looking along
(0.9964, −0.0151, 0.0836). Warm up for 480 frames. Move to x=0.0845
over 28 frames, hold 240, then return and hold. Compare frames 27 and 267
of each leg. The crop covers 20–66.7% of width and 12.5–60% of height.
Values are absolute changes in displayed luma on a 0–255 scale.

| Direction | Measurement | Old | Off | On |
|---|---|---:|---:|---:|
| Out | Mean | 6.009 | 6.009 | 1.222 |
| Back | Mean | 5.346 | 5.346 | 1.217 |
| Out | Pixels changing by more than 10 | 15.326% | 15.326% | 1.318% |
| Back | Pixels changing by more than 10 | 14.652% | 14.652% | 1.421% |
| Out | Pixels changing by more than 30 | 4.944% | 4.944% | 0.043% |
| Back | Pixels changing by more than 30 | 4.024% | 4.024% | 0.047% |

These include temporal reconstruction and normal probe convergence.
The reduction applies to this camera path, with residual differences.

## Timing protocol

Each test used one offscreen renderer at a time, no FPS cap, 64 rays and
256 probes per update. The original TestSDFGI and TestSDFGI2 files use a
GPU near field and CPU card far field. For the active comparison all three
versions used independent GPU fields, open boundary and no CPU far field.
TestSDFGI2's original vertical sun barely changes when rotated around Y.
All compared captures of that scene use a normalized (0.58, −0.72, 0.38)
direction before rotation.

The old implementation ran in its own JVM. The new implementation used
the same JVM and scene for off/on in order 0 1 1 0 1 0 0 1. The test
checked the published trace radius after each switch. It was zero when
off and 29.5, 59, 69.140625 and 118 m respectively when on. Warmup was
1,080 frames, then each batch used 180 frames to settle and 180 frames
each for stationary, camera motion and a full sun rotation. The route
offset was (1.5 sin a, 0.35 sin 2a, 0.45 (1 − cos a)) in meters. No
readback during timing. FPS is the median of four batch throughputs per
mode, excluding the first 30 frames of each measured phase.

| Scene | Phase | Old FPS | Off FPS | On FPS | On vs off |
|---|---|---:|---:|---:|---:|
| TestSDFGI | Still | 1139.2 | 1249.6 | 1234.7 | −1.2% |
| | Move | 1127.5 | 1189.7 | 1159.0 | −2.6% |
| | Sun | 843.3 | 992.3 | 917.6 | −7.5% |
| TestSDFGI2 | Still | 601.1 | 664.6 | 595.3 | −10.4% |
| | Move | 613.7 | 666.7 | 543.1 | −18.5% |
| | Sun | 509.0 | 552.7 | 534.2 | −3.4% |
| TestScene5 | Still | 345.6 | 308.7 | 301.8 | −2.3% |
| | Move | 342.7 | 293.4 | 301.6 | +2.8% |
| | Sun | 281.3 | 257.9 | 258.6 | +0.3% |
| JungleFoliage | Still | 230.9 | 254.6 | 243.2 | −4.5% |
| | Move | 227.6 | 251.5 | 251.6 | +0.0% |
| | Sun | 74.0 | 85.6 | 79.7 | −6.9% |

The old version's TestScene5 movement batches alone ranged from 281 to
402 FPS. Cross-process differences are inconclusive. Windows presentation
was excluded, so the roadmap P0 window baseline remains outstanding.

## Repeated live switches

To check the outliers, a second series reversed the toggle order to
1 0 0 1 0 1 1 0. It used 6,480 warmup frames for TestSDFGI and TestSDFGI2
and 2,700 for Jungle, with the same settling and measurement intervals.
Only the new build was repeated. Each cell lists median FPS off / on and
the relative change.

| Scene | Still | Move | Sun |
|---|---|---|---|
| TestSDFGI | 1258.4 / 1238.8 (−1.6%) | 1051.8 / 1088.6 (+3.5%) | 911.1 / 931.5 (+2.2%) |
| TestSDFGI2 | 737.4 / 750.1 (+1.7%) | 749.8 / 793.7 (+5.8%) | 647.7 / 611.3 (−5.6%) |
| JungleFoliage | 219.5 / 236.3 (+7.7%) | 249.9 / 211.1 (−15.5%) | 73.7 / 72.7 (−1.4%) |

Jungle motion varied most between runs. A third run isolated motion
after 2,160 warmup frames. The order was 0 1 1 0 1 0 0 1 1 0 0 1 0 1 1 0,
with a 180-frame settle and 150 measured frames per batch. All 16
checks confirmed the expected trace radius of 0 or 118 m. The median
was 279.1 FPS off (range 241.7–310.8) and 275.2 on (251.1–306.3),
a 1.4% decrease. Neither the earlier Jungle dip nor the TestSDFGI2
movement dip reproduced consistently. The spread limits how precisely
these tests can resolve a small frame-time cost.

## Profiler and images

Separate runs with 540 warmup frames recorded the settled profiler and
images. Each timing cell below lists old / off / on, in ms. CPU is the
scope for preparing and submitting GI updates. GPU timings cover the update
and the opaque Lighting pass separately. Lighting also includes other work.
None of these numbers measures a whole frame.

| Scene | Update CPU | Update GPU | Lighting GPU |
|---|---|---|---|
| TestSDFGI | 0.0942 / 0.1314 / 0.1004 | 0.0913 / 0.0933 / 0.0903 | 0.3075 / 0.3097 / 0.3081 |
| TestSDFGI2 | 0.2382 / 0.2903 / 0.2193 | 0.1088 / 0.1092 / 0.1096 | 0.3206 / 0.3190 / 0.3168 |
| TestScene5 | 0.2622 / 0.2559 / 0.2877 | 0.1473 / 0.1458 / 0.1465 | 0.5552 / 0.5537 / 0.5680 |
| JungleFoliage | 0.1856 / 0.1831 / 0.1782 | 0.1749 / 0.1777 / 0.1769 | 0.3537 / 0.3435 / 0.3458 |

Each image cell lists mean absolute luma error against old, off / on.
Capture sets contain one initial and one settled PNG, 15 PNGs during two
camera laps, and six full-size references during one 360-frame light
rotation. Each rotation frame also saved one RGB sample per 3 × 3 pixels
at 462 × 204. The six references matched the raw samples.

| Scene | Settled | Motion | All 360 sun frames |
|---|---|---|---|
| TestSDFGI | 0.02813 / 0.00000 | 0.00478 / 0.00000 | 0.00077 / 0.00000 |
| TestSDFGI2 | 0.00460 / 0.00384 | 0.00513 / 0.00390 | 0.00536 / 0.00613 |
| TestScene5 | 0.00009 / 0.71384 | 0.00069 / 0.79700 | 0.00007 / 0.50342 |
| JungleFoliage | 0.00007 / 0.50124 | 0.00006 / 0.38520 | 0.00008 / 0.38283 |

For a one-frame reversal, the two adjacent changes must cancel to within
25% of the larger step. An added block event needs a reversal of at least
5 levels in an 18 × 18 pixel area, under 2.5 in old, and at least 4 in
the paired difference. No added blocks were detected in either mode.
Using thresholds 10 / 5 / 8 per individual sample, Jungle on had five
isolated events, at most one per frame. All other groups had zero. This
does not rule out all flicker. The first test applying the ray transition
at every level had four added Jungle block events and a 3.89-level mean
rotation difference. Restricting it to the outer handoff fixed those blocks.

Also replayed the original CPU far-field settings on TestSDFGI and
TestSDFGI2. Both retained the old path. For the latter, the status counter
reported 112 overflows across all three versions with that configuration
and zero in the GPU-only comparison. The runner reported nonfatal
ReflectionAllocator direct-buffer cleanup warnings in both builds.

An isolated OpenGL 4.5 smoke run also completed the three phases with
the option enabled on TestSDFGI at 640 × 360. This checked execution only.
All image comparisons and timing tables above use Vulkan.
