# Contact shadow projection stability and UE 4.27 reference

The user reported remaining flicker after `23041db5b` and asked to consult
the local UE4 source. `H:/Sources/UnrealEngine4.27.2/Engine/Build/Build.version`
identifies that checkout as 4.27.2, branch `++UE4+Release-4.27`.
No online source copies or UE shader code were imported into this repository.

## What UE4 does

The relevant local files are:

- `Engine/Shaders/Private/DeferredLightingCommon.ush`, `ShadowRayCast` and
  `GetShadowTerms`, around lines 79-243.
- `Engine/Shaders/Private/DeferredLightPixelShaders.usf`, lines 186-190.
- `Engine/Source/Runtime/Renderer/Private/PostProcess/TemporalAA.cpp`,
  the algorithm and current-frame weight defaults near lines 21-51.
- `Engine/Shaders/Private/TemporalAA/TAAStandalone.usf`, history reprojection,
  clipping and blending around lines 1938-2160.

The regular deferred contact ray uses eight steps, with sample positions
spaced along the projected ray. Its comparison tolerance depends on projected
ray length and step count. The start position is translated relative to the
view, rather than using a large absolute world coordinate. The per-pixel
sample offset is driven by interleaved gradient noise and a frame index
modulo eight. The contact visibility modifies the direct-light shadow terms
before the scene-color temporal AA pass.

This path does not allocate a separate contact-shadow history. The default
Gen4 TAA path reprojects scene color, clips history to a neighborhood and
blends it with the current result. The base current-frame weight is 0.04,
with additional motion and rejection rules; it is not a constant 96% history
blend everywhere. This differs from JME's default base weight of 0.1.
Copying the scalar alone is not equivalent and may increase ghosting.

UE also supports screen-relative or world-space contact lengths. These units
must not be substituted silently for JME's existing world-space length.
Stochastic ray offsets alone do not guarantee stable output without adequate
temporal accumulation. They were not added in this fix.

## Narrow implementation change

JME's deferred ray previously reconstructed the receiver's world position
from depth, then multiplied that position by the view-projection matrix to
find the screen-space start again. With a short near plane and distant
geometry, the round trip introduces avoidable floating-point error.

Perspective contact rays now build the starting homogeneous clip coordinate
directly from the source pixel and its depth. The normal bias and ray
direction are transformed as vectors. Orthographic projection keeps its
existing start calculation. This retains the same length, thickness,
strength, steps, filtering and public API. No extra pass or history is added.

TAA code and parameters were explicitly left unchanged at the user's request.
VulkanDrv, RayFlux, GPU Scene, Forward contact shaders and PBR shading were
not changed by this follow-up. This is a precision correction, not a port of
UE4's complete tracing or temporal AA implementation.

## Reproduction and validation

The diagnostic loads the previous grounded Jungle snapshot from
`build/forest-coverage/ground/JungleFoliage.j3o`, SHA-256
`b1ae5d22ae4ce166a359cca22c6da3096d007813ff724207a707f7dbc41450c3`.
The live external scene was separately updated to FastInstancedNode while
this task ran, so it is not used as an interchangeable baseline. No scene
file was overwritten by this task.

Both variants use the same compiled engine, resources and fixed 1/60-second
time sequence. Only the contact shader differs: the prior shader is an exact
copy of the file before this follow-up. TiledDeferredGPU, GPU Scene, TAA,
the scene's lighting and remaining post-processing are retained. The camera
is `(458.7947, 107.5911, 369.77)`, near 0.01, far 500. There are 180 warm-up
frames and 64 consecutive 960 x 432 captures per run.

The first comparison freezes vegetation time and disables GI. The second
restores wind and enables RayFlux, verified from the bound viewport lighting
and GPU near-field status. Each has a matching contact-disabled run. Compare
the frame differences of `(contact enabled - contact disabled)`, rather than
treating all movement or lighting variation as contact flicker. The region
corresponding to the user's mark is pixels `[270,910) x [48,360)`.

The frozen regional mean contact change decreased from 0.302765 to 0.179289
in 8-bit RGB units, or 40.8%. Mean contribution decreased from 1.355060 to
1.158821, while the change/contribution ratio decreased from 0.223433 to
0.154717, or 30.8%. Thus the measured reduction is not solely due to weaker
shadows. The disabled control still varies, so this does not establish that
all residual scene shimmer is caused by contact shadows or has been fixed.

With wind and RayFlux restored, the regional contact change decreased from
0.403268 to 0.310964, or 22.9%. Mean contribution increased from 1.688972
to 1.802534. The change/contribution ratio decreased from 0.238765 to
0.172515, or 27.7%. Full-frame contact change decreased from 0.383117 to
0.316094. These measurements compare against `23041db5b`, not the original
binary-hit implementation preceding that commit.

Local arguments, logs, source snapshot and numeric results are kept under
`build/contact-ue427`. The final interactive comparison uses 64 frames and
stops at the end, rather than repeatedly jumping from the last frame to the
first. The user still owns SDK builds. No SDK was built or launched.

The Vulkan offscreen performance pair used RTX 5080, 1600 x 720, GI
disabled, 180 warm-up and 600 timed frames without readback. Prior/fixed:
184.78/181.19 FPS, 5.238/5.327 ms update/render wall time, and
1.692/1.671 ms GPU. This single pair shows similar GPU cost, not a proven
FPS improvement. CPU submission and GPU timing do not include the roadmap
P0 Windows presentation baseline, which remains unmeasured.

Six `TestContactShadows` runs passed: OpenGL 4.3 and Vulkan with the
deferred, mixed Forward-fallback and shared SSGI-history configurations.
They verify the FPP gate and independent directional/point/spot controls.
The follow-up changes no Java runtime logic or public API. The ordinary
entry point remains `gradlew :jme3-examples:contactShadowSmoke`; exact JVM
argument files for these local runs remain in `build/contact-stability`.
