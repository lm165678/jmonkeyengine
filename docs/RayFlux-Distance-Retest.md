# RayFlux distance transition · fresh comparison, 2026-12-27

This run used the original pre-change `base` files and the incremental
`trial` files. The baseline shader and material resources match
`41f6577e828b`, and both switch states use the resources from `3e9cc299227e`
after line-ending normalization. Each launch checked the loaded locations
of all five class files and all three resources. The isolated full rebuilds
were excluded from every runtime classpath. The matching SDK source
revision is `7443498c0e89`. No SDK build, launch or scene save was involved.

## Findings

- With the switch off, at least 99.993% of the pixels in each movement
  and sun sequence differed by at most two levels in each RGB channel.
  Small numbers of larger differences remain. There is no bitwise match
  across the entire replay.
- Turning it on reduced the share of the tree region changing by more
  than 10 luma levels after stopping from 15.26% to 1.32% outbound and
  from 14.60% to 1.42% on return. The biggest average color change was in
  the moving ship scene. Relative to the old build, 2.15% of the pixels
  there exceeded 10 levels in at least one channel.
- No new block reversals were detected during sun rotation. Relative to
  old, enabling the option produced 127 individual pixel events across
  103 Jungle frames (maximum five in one frame) and one in TestSDFGI.
- The primary TestSDFGI runs showed large warmup variation. In the
  extended run, enabling the feature changed median FPS by −1.20% while
  still, +0.23% while moving and +1.98% during sun rotation. TestSDFGI2 also has the two supplemental runs below.
  The ship and Jungle only have the primary runs. Performance parity is unproven.

## Frame matching

RTX 5080, Windows, Vulkan TiledDeferredGPU offscreen, 1386 × 614, vertical
FOV 45°, fixed simulation step 1/160 s, no cap, no vsync. The saved
post-processing filter chain ran in all three versions. The isolated
view did not bind the independent volumetric fog settings. The four test scenes
used independent GPU distance fields, an open boundary and no CPU far
field, 64 rays per probe and 256 probes per update. TestSDFGI2 has a
vertical sun, so all three runs used the same normalized starting
direction (0.58, −0.72, 0.38) to make Y-axis rotation effective.

Each comparison uses 360 frames of camera motion and 360 frames of sun
rotation, at full resolution. Camera offsets in meters were
(1.5 sin a, 0.35 sin 2a, 0.45 (1 − cos a)), with one lap per 180 frames.
Sunlight rotated one degree per captured frame. The stills are taken
after 900 warmup frames and after 360 frames of settling at the starting
position. All three channels are compared as displayed bytes, excluding
alpha. A pixel is exact if all three match. Thresholds use the largest
absolute channel difference, with RGB MAE averaged over all channels.
Displayed luma uses weights 0.2126, 0.7152 and 0.0722. These bins are
measurements, not pass thresholds.

| Scene | Pair | Phase | Exact pixels | Within 2 | Over 10 | RGB MAE | Luma MAE | Max |
|---|---|---|---:|---:|---:|---:|---:|---:|
| TestSDFGI | old-off | Warm | 100% | 100% | 0.00000% | 0.000000 | 0.000000 | 0 |
| TestSDFGI | old-off | Settled | 99.68085% | 99.99283% | 0.00024% | 0.001520 | 0.001676 | 24 |
| TestSDFGI | old-off | Move | 98.73829% | 99.99325% | 0.00036% | 0.005054 | 0.005128 | 63 |
| TestSDFGI | old-off | Sun | 95.92848% | 99.99595% | 0.00066% | 0.014434 | 0.014638 | 63 |
| TestSDFGI | old-on | Warm | 100% | 100% | 0.00000% | 0.000000 | 0.000000 | 0 |
| TestSDFGI | old-on | Settled | 95.58322% | 99.99107% | 0.00059% | 0.015973 | 0.018797 | 24 |
| TestSDFGI | old-on | Move | 93.59514% | 99.98173% | 0.00085% | 0.024691 | 0.027210 | 64 |
| TestSDFGI | old-on | Sun | 92.15336% | 99.61674% | 0.00320% | 0.040599 | 0.044058 | 78 |
| TestSDFGI | off-on | Warm | 100% | 100% | 0.00000% | 0.000000 | 0.000000 | 0 |
| TestSDFGI | off-on | Settled | 95.57957% | 99.99119% | 0.00071% | 0.015989 | 0.018843 | 13 |
| TestSDFGI | off-on | Move | 93.61223% | 99.98175% | 0.00083% | 0.024630 | 0.027157 | 64 |
| TestSDFGI | off-on | Sun | 90.95706% | 99.61793% | 0.00319% | 0.044700 | 0.048400 | 78 |
| TestSDFGI2 | old-off | Warm | 97.52751% | 100% | 0.00000% | 0.008924 | 0.009505 | 2 |
| TestSDFGI2 | old-off | Settled | 97.64361% | 100% | 0.00000% | 0.008454 | 0.008607 | 1 |
| TestSDFGI2 | old-off | Move | 96.81340% | 99.99918% | 0.00006% | 0.011460 | 0.011386 | 74 |
| TestSDFGI2 | old-off | Sun | 96.07084% | 99.99970% | 0.00000% | 0.014684 | 0.014891 | 7 |
| TestSDFGI2 | old-on | Warm | 99.09683% | 100% | 0.00000% | 0.003048 | 0.003090 | 1 |
| TestSDFGI2 | old-on | Settled | 98.95171% | 100% | 0.00000% | 0.003559 | 0.003577 | 2 |
| TestSDFGI2 | old-on | Move | 97.29623% | 99.99922% | 0.00006% | 0.009873 | 0.009530 | 73 |
| TestSDFGI2 | old-on | Sun | 97.23200% | 99.99973% | 0.00000% | 0.010286 | 0.010504 | 7 |
| TestSDFGI2 | off-on | Warm | 97.72492% | 100% | 0.00000% | 0.008385 | 0.008450 | 2 |
| TestSDFGI2 | off-on | Settled | 97.67721% | 100% | 0.00000% | 0.008548 | 0.008764 | 2 |
| TestSDFGI2 | off-on | Move | 97.40342% | 99.99940% | 0.00003% | 0.009753 | 0.009777 | 67 |
| TestSDFGI2 | off-on | Sun | 97.70010% | 99.99984% | 0.00000% | 0.008539 | 0.008353 | 7 |
| TestScene5 | old-off | Warm | 100% | 100% | 0.00000% | 0.000000 | 0.000000 | 0 |
| TestScene5 | old-off | Settled | 98.68884% | 100% | 0.00000% | 0.004495 | 0.004889 | 2 |
| TestScene5 | old-off | Move | 97.34599% | 99.99883% | 0.00001% | 0.009449 | 0.009800 | 25 |
| TestScene5 | old-off | Sun | 96.39995% | 99.99367% | 0.00000% | 0.013774 | 0.015626 | 16 |
| TestScene5 | old-on | Warm | 70.50895% | 92.31778% | 1.92455% | 0.659416 | 0.716445 | 51 |
| TestScene5 | old-on | Settled | 70.36947% | 92.55855% | 1.82796% | 0.637652 | 0.692223 | 50 |
| TestScene5 | old-on | Move | 66.92310% | 90.98346% | 2.15359% | 0.748593 | 0.806588 | 136 |
| TestScene5 | old-on | Sun | 70.98719% | 93.84668% | 0.93567% | 0.483824 | 0.523322 | 53 |
| TestScene5 | off-on | Warm | 70.50895% | 92.31778% | 1.92455% | 0.659416 | 0.716445 | 51 |
| TestScene5 | off-on | Settled | 70.65325% | 92.54904% | 1.83689% | 0.636603 | 0.691360 | 50 |
| TestScene5 | off-on | Move | 67.47057% | 91.01505% | 2.15768% | 0.745056 | 0.802901 | 136 |
| TestScene5 | off-on | Sun | 70.74977% | 93.84893% | 0.93687% | 0.485697 | 0.525434 | 54 |
| JungleFoliage | old-off | Warm | 99.99483% | 100% | 0.00000% | 0.000025 | 0.000034 | 2 |
| JungleFoliage | old-off | Settled | 99.99036% | 99.99953% | 0.00000% | 0.000051 | 0.000065 | 4 |
| JungleFoliage | old-off | Move | 99.99310% | 99.99955% | 0.00006% | 0.000051 | 0.000064 | 122 |
| JungleFoliage | old-off | Sun | 99.99355% | 99.99936% | 0.00008% | 0.000056 | 0.000066 | 32 |
| JungleFoliage | old-on | Warm | 52.24370% | 97.00471% | 0.65734% | 0.410207 | 0.494694 | 97 |
| JungleFoliage | old-on | Settled | 67.36490% | 96.83409% | 0.70070% | 0.348458 | 0.424941 | 100 |
| JungleFoliage | old-on | Move | 71.61309% | 97.63640% | 0.62277% | 0.283413 | 0.349376 | 144 |
| JungleFoliage | old-on | Sun | 63.24432% | 97.59979% | 0.68935% | 0.326788 | 0.400636 | 117 |
| JungleFoliage | off-on | Warm | 52.24417% | 97.00471% | 0.65734% | 0.410208 | 0.494695 | 97 |
| JungleFoliage | off-on | Settled | 67.36572% | 96.83421% | 0.70070% | 0.348443 | 0.424919 | 100 |
| JungleFoliage | off-on | Move | 71.61374% | 97.63662% | 0.62274% | 0.283400 | 0.349359 | 144 |
| JungleFoliage | off-on | Sun | 63.24498% | 97.60012% | 0.68930% | 0.326771 | 0.400616 | 117 |

## Sun rotation and one-frame reversals

A reversal must cancel to within 25% of the larger adjacent step.
For 18 × 18 blocks, the smaller step of the new signal must be at
least 5 luma levels, the baseline reversal under 2.5, and the paired
residual reversal at least 4. Pixel tests use 10, 5 and 8 respectively.
The two incomplete rows at the bottom contribute a partial tile.
The first and last frames have no pair of neighboring frames. Events
represent samples over time, including possible aliasing and temporal
reconstruction effects. They do not establish visible flicker by themselves.

| Scene | Pair | New block events | New pixel events | Peak RGB MAE frame | Peak pixels over 10 |
|---|---|---:|---:|---:|---:|
| TestSDFGI | old-off | 0 | 0 | 70 | 95 |
| TestSDFGI | old-on | 0 | 1 | 325 | 429 |
| TestSDFGI | off-on | 0 | 1 | 325 | 437 |
| TestSDFGI2 | old-off | 0 | 0 | 225 | 0 |
| TestSDFGI2 | old-on | 0 | 0 | 225 | 0 |
| TestSDFGI2 | off-on | 0 | 0 | 315 | 0 |
| TestScene5 | old-off | 0 | 0 | 11 | 5 |
| TestScene5 | old-on | 0 | 0 | 41 | 19573 |
| TestScene5 | off-on | 0 | 1 | 41 | 18734 |
| JungleFoliage | old-off | 0 | 0 | 118 | 5 |
| JungleFoliage | old-on | 0 | 127 | 113 | 8751 |
| JungleFoliage | off-on | 0 | 127 | 113 | 8752 |

## Tree crossing

Start at (−0.0892, 2.4638, 4.0121) looking along (0.9964, −0.0151, 0.0836).
Warm up for 480 frames. Cross to x = 0.0845 over 28 frames, wait 240
frames and return. Compare the same version at frames 27 and 267 of each
leg in the tree region x in [277,924), y in [76,368). This measures
change after stopping, including probe convergence and temporal AA.

| Leg | Version | Mean luma change | Pixels changing over 10 |
|---|---|---:|---:|
| Out | old | 5.99648 | 15.25693% |
| Out | off | 5.99646 | 15.25693% |
| Out | on | 1.21997 | 1.31746% |
| Back | old | 5.33489 | 14.60323% |
| Back | off | 5.33489 | 14.60323% |
| Back | on | 1.21436 | 1.41538% |

## Throughput

Each build and mode ran in its own JVM with one renderer active at a
time. Each of four rounds settled for 180 frames, then measured 180
frames per state with the first 30 excluded. No readback or profiler
ran inside timed intervals. FPS is the median of four throughputs,
measured around the update and render call including SDK preview sync.
Ranges show run variability. The separate processes limit attribution.
Windows presentation and the interactive editor remain unmeasured.

| Scene | Phase | Old FPS (range) | Off FPS (range) | On FPS (range) | On vs off |
|---|---|---:|---:|---:|---:|
| TestSDFGI | Still | 1107.1 (965.7–1297.3) | 1045.5 (865.9–1114.6) | 923.1 (823.6–1203.7) | -11.70% |
| TestSDFGI | Move | 1269.9 (807.3–1356.1) | 1108.7 (727.1–1296.1) | 1032.9 (800.6–1217.9) | -6.84% |
| TestSDFGI | Sun | 1056.8 (579.4–1227.9) | 898.2 (572.8–1080.2) | 795.7 (570.4–1022.0) | -11.41% |
| TestSDFGI2 | Still | 644.8 (554.5–677.9) | 566.5 (433.1–617.3) | 635.9 (534.2–656.0) | +12.25% |
| TestSDFGI2 | Move | 627.0 (588.0–695.7) | 597.1 (559.3–641.0) | 606.9 (501.5–670.2) | +1.63% |
| TestSDFGI2 | Sun | 513.5 (340.4–526.2) | 491.3 (402.3–577.0) | 516.0 (313.9–541.7) | +5.03% |
| TestScene5 | Still | 320.4 (262.0–391.9) | 322.5 (270.0–371.0) | 336.8 (288.7–354.6) | +4.45% |
| TestScene5 | Move | 343.6 (207.9–395.1) | 319.3 (203.2–364.1) | 332.6 (208.2–397.1) | +4.18% |
| TestScene5 | Sun | 294.3 (186.8–310.6) | 299.1 (198.4–320.7) | 316.3 (175.6–327.5) | +5.73% |
| JungleFoliage | Still | 228.4 (188.6–249.9) | 219.5 (214.7–229.4) | 247.7 (220.7–260.9) | +12.88% |
| JungleFoliage | Move | 201.1 (160.9–245.5) | 204.4 (188.0–223.4) | 218.5 (181.4–253.2) | +6.88% |
| JungleFoliage | Sun | 76.1 (67.8–83.0) | 70.8 (61.9–82.7) | 82.4 (66.4–85.0) | +16.44% |

## Settled pass times

The separate profiler phase covers CPU preparation and submission of GI
updates, GPU update cost and the opaque lighting pass. The latter also
includes unrelated shading. These are partial timings in milliseconds
in the order old / off / on.

| Scene | GI CPU | GI GPU | Lighting GPU |
|---|---|---|---|
| TestSDFGI | 0.05816 / 0.09457 / 0.04579 | 0.09304 / 0.08880 / 0.09122 | 0.30904 / 0.30463 / 0.30437 |
| TestSDFGI2 | 0.17382 / 0.22477 / 0.16664 | 0.10365 / 0.10485 / 0.10622 | 0.31205 / 0.31405 / 0.31290 |
| TestScene5 | 0.21996 / 0.23014 / 0.21586 | 0.14303 / 0.14536 / 0.14558 | 0.54834 / 0.55390 / 0.55019 |
| JungleFoliage | 0.19120 / 0.23468 / 0.19297 | 0.17486 / 0.17378 / 0.17134 | 0.33971 / 0.34150 / 0.34187 |

## Configuration

Enable independent GPU fields and Open distance field boundary, clear
Shared voxelization and CPU far field + cards, then enable Smooth distance
transition in the project Render or scene RayFlux settings. The setting
`sdfgi.smoothDistanceTransition` defaults to false. A scene can override
the project or clear its override to inherit. Switching effective modes
resets probe history. Both modes keep the original motion fade.

## Additional TestSDFGI warmup check

Each of two further runs warmed up for 5,400 frames. One baseline JVM
ran eight rounds. The trial JVM ran sixteen batches in order 0110100110010110,
eight per mode. The table reports separate medians without pooling the runs.

| Condition | Old FPS | Off FPS | On FPS | On vs off |
|---|---:|---:|---:|---:|
| Still | 1410.6 | 1445.0 | 1427.6 | -1.20% |
| Move | 1350.6 | 1321.3 | 1324.4 | +0.23% |
| Sun | 1241.4 | 1184.3 | 1207.8 | +1.98% |

## TestSDFGI2 extended warmup and viewport check

Each JVM warmed up for 5,400 frames. A ran the original base, then the
incremental trial. B ran trial, then base. Each trial JVM alternated the
switch in the opposite order to the other one. Each group had eight
rounds per mode. Combined figures pool 16 throughputs per mode and
exclude the 900-frame runs. The update and render interval excludes
frame readback, profiling and Windows presentation.

| Group | Phase | Old FPS | Off FPS | On FPS | Off vs old | On vs off |
|---|---|---:|---:|---:|---:|---:|
| A | Still | 815.2 | 791.1 | 763.6 | -2.95% | -3.48% |
| A | Move | 761.7 | 804.1 | 762.0 | +5.56% | -5.24% |
| A | Sun | 696.0 | 697.3 | 635.9 | +0.18% | -8.80% |
| B | Still | 870.7 | 879.9 | 871.1 | +1.06% | -1.00% |
| B | Move | 871.1 | 882.4 | 848.5 | +1.30% | -3.84% |
| B | Sun | 734.9 | 723.5 | 711.6 | -1.56% | -1.64% |
| combined | Still | 847.7 | 835.2 | 858.5 | -1.48% | +2.79% |
| combined | Move | 800.4 | 860.8 | 823.9 | +7.55% | -4.29% |
| combined | Sun | 727.0 | 722.3 | 677.0 | -0.64% | -6.27% |

The original 12.1% stationary gap between old and off did not recur in
either group. Different spreads can invert a pooled median comparison.
Both groups measured lower throughput with the option on during movement
and sun rotation, with substantial variation in the size of the difference.
The cause of the variation has not been isolated.

Separate settled profiling after the timed batches measured the following
pass times in ms. Trial labels denote the final toggle state.

| JVM | GI CPU | GI GPU | Lighting GPU |
|---|---:|---:|---:|
| A old | 0.16709 | 0.10641 | 0.31430 |
| A off | 0.15081 | 0.10803 | 0.31383 |
| B on | 0.19437 | 0.11403 | 0.31772 |
| B old | 0.15740 | 0.10505 | 0.31249 |

The viewport check sampled frame 900, frame 5,400 and every subsequent
settling interval. The scene saved volumetric fog as enabled, but no fog
settings were bound to the offscreen viewport. FogFilter was disabled.
These figures do not model SDK performance with volumetric fog active.

At frame 900 in the original trial off/on pair, 831,643 pixels matched,
19,359 differed by one level at most in any RGB channel and two differed
by two levels. No pixel exceeded two. Across the two old-build launches
10,047 pixels differed at frame 900, with a peak error of 1. The change
in the original pair cannot be attributed to the switch alone.

## Rotation-only and post-processing controls

The follow-up reused the same saved base and incremental trial. All 18
renderer JVMs ran serially. Each launch verified five class and three
resource origins. The earlier full builds were excluded. No SDK process
or scene save was involved. The local evidence is under
`build/gi-replay-1226/fresh/{rot-only,postcheck,isolate,exposure}`.

### TestSDFGI2 rotation timing

These are medians of batch FPS with the scene's original filters. Each
JVM warmed for 5,400 frames. The camera stayed still. Each batch held
the original light for 540 frames, rotated it 2 degrees per frame for
180 frames and counted the last 150. Each measurement spans GI sync,
application update, rendering and GI status publication. Profiling and
readbacks ran outside those samples. Prior runs included camera motion
between the stationary and rotation stages.

| Group | Old FPS | Off FPS | On FPS | Off vs old | On vs off |
|---|---:|---:|---:|---:|---:|
| Previous mixed phases | 727.0 | 722.3 | 677.0 | -0.64% | -6.27% |
| A, off first | 766.6 | 737.2 | 753.3 | -3.83% | +2.18% |
| B, on first | 755.1 | 733.0 | 755.7 | -2.92% | +3.09% |
| Rotation only, 32 batches per mode | 765.1 | 735.7 | 753.3 | -3.84% | +2.39% |

The first old JVM ran 16 batches. The two trial JVMs each ran 32
batches with complementary toggle orders. The last old JVM ran 16
batches. On was faster in 19 of 32 adjacent trial pairs, with a median
of +0.86% and a middle half from -1.67% to +5.71%. Total counted frames
divided by total elapsed time gave 739.43, 722.81 and 737.54 FPS for
old, off and on. The prior -6.27% did not recur. Variation is substantial,
and neither parity with the old path nor a specific cause is established.

Separate profiler samples during rotation, in ms, measured the final
switch state of each process. These are per-pass CPU and GPU times.
Whole-frame CPU submission, queue waits and Windows presentation were
not isolated in this offscreen measurement.

| Launch | PID | GI update CPU | GI update GPU | Lighting CPU | Lighting GPU |
|---|---:|---:|---:|---:|---:|
| A old | 37948 | 0.24292 | 0.10172 | 0.14926 | 0.31228 |
| A off | 50512 | 0.25153 | 0.10641 | 0.15061 | 0.31488 |
| B on | 35708 | 0.26356 | 0.10850 | 0.15799 | 0.32073 |
| B old | 28372 | 0.24495 | 0.10198 | 0.14754 | 0.31295 |

### Matched image checks

Both scenes executed TemporalAA/Resolve and SSGI/Gather by default.
Only TestSDFGI2 ran SSGI/Trace (SSR). The image runs started with all
three off and held each setting for 900 frames before capture. The
profiler verified the actual passes afterward. Two independent old runs
bracketed the off and on launches. Counts below show different RGB pixels
out of 851,004, followed by peak channel error in 8-bit levels. The
original-settings launch row comes from the new rotation JVMs at frame
900, before any switch. The remaining rows use the separate image runs.

| Scene and configuration | Old vs old | Old vs off | Old vs on | Off vs on |
|---|---:|---:|---:|---:|
| TestSDFGI, all three off | 0 / 0 | 0 / 0 | 0 / 0 | 0 / 0 |
| TestSDFGI2, original-settings launch | 5,261 / 1 | 8,112 / 2 | 9,357 / 2 | 10,690 / 2 |
| TestSDFGI2, all three off | 16,910 / 1 | 17,724 / 1 | 15,975 / 1 | 26,124 / 1 |
| TAA only | 16,375 / 1 | 18,056 / 2 | 16,646 / 2 | 25,623 / 2 |
| Diffuse SSGI only | 11,348 / 1 | 12,075 / 1 | 12,046 / 1 | 17,900 / 1 |
| SSR off | 11,520 / 1 | 11,931 / 1 | 11,983 / 1 | 17,909 / 1 |
| Diffuse SSGI off | 16,465 / 1 | 18,015 / 2 | 15,380 / 2 | 25,012 / 2 |
| TAA off | 11,342 / 1 | 12,375 / 2 | 11,976 / 2 | 17,703 / 1 |
| SSR history off | 11,541 / 2 | 12,366 / 2 | 12,172 / 1 | 17,953 / 2 |
| Original filters restored | 11,557 / 2 | 12,163 / 2 | 11,962 / 2 | 17,738 / 2 |

With all three off, 36 rotation captures at 10-degree intervals matched
exactly across TestSDFGI launches. For TestSDFGI2 the old repeat and old
vs on peaked at 1. Old vs off peaked at 3 with 1,133 of 30,636,144 pixel
samples above 2. Off vs on peaked at 3 with 1,000 above 2. The sampling
does not cover every intermediate frame.

Additional TestSDFGI2 runs with these three effects disabled showed
29,360 changed pixels in the old repeat and 32,152 with HorizonAO also
disabled. Disabling exposure left 95.35% of the first image black, so
the drop to 83 pixels is inconclusive. Two further old launches with
matched mean RGB (12.447 automatic, 12.440 fixed at +5.99985 stops)
gave 15,863 differing pixels with automatic exposure and 16,115 fixed,
all within one level. Restoring automatic exposure reproduced 15,863.

Disabling RayFlux with AO and automatic exposure active gave exact
matches for both old runs and trial off/on. Restoring RayFlux gave
34,770 differing pixels for the old repeat, peak 1. This narrows the
variation to the active RayFlux path or its interaction with downstream
rendering. It does not identify a specific shader or prove a regression.
