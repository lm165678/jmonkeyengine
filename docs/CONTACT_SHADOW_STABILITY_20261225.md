# Contact shadow stability verification, 2026-12-25

The screen-space contact shadow march previously used a binary hit from one
depth pixel. Crossing a silhouette, bias or thickness boundary could change
the result directly between fully lit and shadowed. A very short camera near
plane also reduces the reliability of distant perspective-depth comparisons.

The deferred and Forward paths now interpolate four independent hit
confidences. Depth values are not interpolated across silhouettes. Continuous
entry and exit weights soften the depth interval, and uncertain depth samples
contribute less. Forward supports both the dedicated R32F depth history and
the half-float depth channel of SSGI history. The current receiver pixel is
excluded. No new pass, texture history or configuration option is introduced.

`ScreenSpaceShadowFilter` and per-light contact shadow controls retain their
API and defaults: length 0.5, thickness 0.1, strength 1 and 12 steps. Existing
applications require no migration. Configure these controls on the render
thread as documented in `ScreenSpaceShadowFilter` and `TestContactShadows`.
Disabling the filter or the light flag restores lighting without contact
shadows. Moving or off-screen occluders can still change screen-space
visibility. Subpixel and uncertain distant contacts are softer and lighter.

No VulkanDrv, GPU Scene, RayFlux, PBR BRDF or SDK source was changed for this
fix. Other pre-existing fog and GI working-tree changes were retained and
were present in both sides of the isolated comparison.

## Correctness

All 12 `TestContactShadows` configurations passed: OpenGL 4.3 and Vulkan,
each with Forward, TiledDeferredGPU and mixed deferred/Forward fallback,
each with dedicated contact depth or shared SSGI history. The example checks
the FPP gate, frame graph and independent RGB directional/point/spot lights.
Five tests in `LightShadowPreferenceTest` and `ShadowInputsTest` passed.

Basic verification commands:

```powershell
.\gradlew.bat :jme3-examples:contactShadowSmoke
.\gradlew.bat :jme3-core:test --tests com.jme3.light.LightShadowPreferenceTest --tests com.jme3.material.ShadowInputsTest --offline
```

For the example's Java entry point, add `-Dssgi.forward=true` or
`-Dssgi.mixed=true` to select the alternative paths, `-Dssgi.contactHistory=true`
to exercise SSGI history with its color contribution disabled, and
`-Dssgi.vulkan=true` with Vulkan runtime dependencies to select Vulkan.
These are JVM arguments to the example process, not Gradle daemon arguments.
The exact local diagnostic Java argument files and logs are in
`build/contact-stability/history-*.args` and `smoke-*.args`.

## Jungle visual comparison

`TestForest/assets/Scenes/JungleFoliage.j3o` was loaded read-only in an isolated
Vulkan process using the camera from the supplied video. GPU Scene, TAA,
vegetation animation and the scene's remaining post-processing were active.
The time step was fixed to 1/60 second. After 180 warm-up frames, consecutive
960 x 432 images were captured with old contact shaders, new contact shaders
and contact shadows disabled. Old shader resources were copied unchanged
before editing. RayFlux was explicitly verified as bound for the full GI runs,
using GPU near field with 15,905,976 input triangles in 16 batches.

The contact contribution below is `enabled RGB - disabled RGB` for each
matching frame. Metrics are means of absolute values in 8-bit RGB units.

| Sequence | Samples | Old contact frame change | New contact frame change | Old mean contribution | New mean contribution |
| --- | ---: | ---: | ---: | ---: | ---: |
| GI disabled control | 32 | 0.795966 | 0.488168 | 3.839718 | 2.482312 |
| RayFlux enabled | 16 | 0.494920 | 0.387465 | 2.681162 | 1.837223 |

Absolute contact variation decreased by 38.7% in the control and 21.7% with
RayFlux. This includes weaker subpixel shadow contributions. Normalizing
variation by mean contribution gives 0.2073 to 0.1967 for the control but
0.1846 to 0.2109 for the GI sequence. The result therefore demonstrates lower
visible absolute variation, not an independent temporal improvement at equal
shadow strength, and does not prove that all contact flicker is eliminated.

The local interactive `ContactShadows-20261225/Compare.html` report contains
the 16-frame GI sequences, before/after playback and the disabled control.
`build/contact-stability/final_metrics.json` records the raw measurements.

## Performance and limits

RTX 5080, Vulkan offscreen, 1600 x 720, GI disabled, one rendering JVM,
180 warm-up and 600 measured frames, no framebuffer readback during timing:

| Run order | FPS | Update/render wall time (ms) | GPU (ms) |
| --- | ---: | ---: | ---: |
| Old 1 | 94.86 | 10.365 | 2.197 |
| New 1 | 105.46 | 9.323 | 2.477 |
| New 2 | 104.90 | 9.382 | 2.473 |
| Old 2, overlapping Gradle CPU compilation | 83.59 | 11.769 | 2.155 |

The extra sampling costs approximately 0.3 ms GPU in this test. Exclude the
last row's FPS and CPU timing from performance conclusions. CPU variation
also prevents claiming an FPS improvement from the other rows. This is not
a full-GI performance benchmark. In accordance with roadmap P0, Windows
presentation cost remains separate and unmeasured. Interactive SDK FPS was
not validated. No SDK was exported, built, installed or launched. The user
must include the engine changes in their normal SDK build.
