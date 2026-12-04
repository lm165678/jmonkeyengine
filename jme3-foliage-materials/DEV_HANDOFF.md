# Two-mesh tree spatial wind, 2026-12-04

This repair changes only this module. Engine core, SDK, PBRLighting, GI,
Lightmap, examples/tools outside the module and user assets are not edited.

- Replaced the single instance-wide displacement with shared slow sway plus a
  continuous rest-space branch field, and spatial/UV-modulated leaf flutter.
  Equal-height vertices with repeated UVs no longer require identical motion.
  The field is deterministic and converted using the same scale-safe inverse
  basis as before; no per-frame random values, material edits or extra draws.
- WindBendStart defaults0.15 (normalized root zone), WindBranchStrength0.35
  (relative amplitude), WindSpatialFrequency0.8 (phase radians/world unit).
  Root-zone vertices remain fixed. WindStrength0 returns the exact rest pose.
  Factory BARK uses WindFlutter0; LEAF/GRASS use0.15. Existing explicitly saved
  Flutter values remain until reconfigured. The new spatial motion changes the
  wind appearance of existing animated materials; GI and static output are not
  changed by this feature.
- FoliageMaterials.configureTreeWind(leaves,bark,axis,root,height) configures
  existing distinct foliage materials, preserving their PBR textures. It shares
  height frame, seed and branch settings, disables UV-root weighting for both,
  and enables flutter only on leaves. Both meshes must share accumulated
  transforms/local height coordinates. Height is a local range above root.
  For the audited Linden model, use UNIT_Z,0,127221.68. The bark must itself use
  this module's BARK material; registering ordinary PBR in a wind state is not a
  conversion. Register both materials in the same FoliageWindState and setWind.
  All calls belong on the application update thread.
- Still two meshes: no branch or individual leaf objects are required. This is
  a spatial deformation approximation, not recovered branch hierarchy/pivots.
  Arbitrary UVs are not interpreted as exact leaf stems. Exact branch/leaf-pivot
  articulation requires authored weights/pivots. Different mesh coordinate
  frames need matching input frames rather than blindly copying height values.
- Current/previous-frame, shadow, normal/glow and GPU-instance entry points all
  use the shared helper. Existing collision meshes are not shader-deformed.
  Expand mesh bounds for the configured displacement. Set WindBranchStrength
  and WindFlutter0 to isolate coherent sway; WindStrength0 restores rest;
  disabling FoliageWindState freezes its current pose instead.

Validation on Windows/RTX5060Ti/NVIDIA576.88/OpenGL4.3/JDK25:

- Module4 unit tests pass; first test compilation found an ambiguous generic
  JUnit assertEquals overload, fixed with explicit Object types before rerun.
- New FoliageSpatialWindAcceptance passes Forward and TiledDeferredGPU. One
  mesh has three markers, root plus two equal-height/equal-UV tips. Initial tip
  centers73/457 move coherently to89.343/473.343, then spatial wind gives
  100.940/462.500; the next time gives79.685/475.562. Root pixels stay identical,
  zero strength exactly restores rest, bark/leaf base positions agree, and leaf
  flutter changes the image. This tests GPU output, not a mirrored CPU formula.
- Unchanged existing tools/verify-foliage.ps1 passes all11 native cases, including
  GI/Lightmap parity, auxiliary coverage, ordinary/GPU/legacy velocity and small
  Y/Z/mirrored/nonuniform transforms. No new performance claim.
- Read-only actual Linden two-mesh diagnostic: clone leaf material, convert only
  the in-memory bark copy to BARK preserving compatible PBR params, call the new
  helper. Strength0.1 at times0/1.5 changes19582 Forward /17635 TiledGPU pixels
  at320x320; frozen pose repeats exactly. No saved scene/material edits.
- Logs/isolated helpers: build/foliage-user-audit/{gradle-spatial-wind.log,
  spatial-wind.log,native-spatial-wind.log,linden-tree-forward.log,
  linden-tree-tiled.log}. Compile/new native entry is under this module's
  src/test/java/com/jme3/foliage/FoliageSpatialWindAcceptance.java; run with
  existing desktop/LWJGL runtime classpath, as documented in its class Javadoc.
- Update/export the foliage library before rebuilding the SDK/game dependencies.
  No SDK build/export/install/start or Git commit/push performed in this task.

Changed files for this wind repair: FoliageWind.glsllib,
FoliagePBRLighting.j3md, FoliageMaterials.java, FoliageMaterialsTest.java,
new FoliageSpatialWindAcceptance.java, and this module-local DEV_HANDOFF.md.

# Foliage deferred GI integration, 2026-12-04

This change is restricted to jme3-foliage-materials. Existing engine, SDK,
PBRLighting, GI, Lightmap and saved asset implementations are not edited.
Earlier unrelated wind changes in the working tree remain intact.

The J3MD declares the existing renderer-owned DeferredGiPayload and
DeferredGiInLighting hooks and maps them in its GBuffer technique. The existing
shader's receiver writer now runs for eligible dynamic live-GI surfaces, leaving
the GI query to the existing lighting/reconstruction path. Do not set these
parameters in application materials. The renderer applies/restores them per draw.
Forward, static Lightmap and incompatible batches retain the original fallback.
WorldSettings continues to own full/half resolution; its default is full.

The private decoder preserves thin-sheet transmission and both roughness values
when GI specular occlusion/environment specular is enabled. In that variant,
record4.b holds AO, negative record4.a holds unfiltered roughness (the existing
PBR specular receiver convention), and record1.xyz stores the normal scaled by
1 + transmission. Both this decoder and the existing GI readers normalize the
normal; only this model reads its length for transmission. record1.w retains
specular-AA roughness. This introduces ordinary half-float quantization, not a
new target, pass or per-frame material mutation. Without that variant, record4.b
retains its original transmission meaning. Emission, fog, baked direct coverage
and Lightmap follow their existing paths.

Diagnostics are under build/foliage-user-audit, not shipped assets. SDK build/export/start is
user-owned. To use this change, refresh the foliage library JAR/resources in the
SDK/game dependency; changing the original scene is unnecessary.

Native regression entry: src/test/java/com/jme3/environment/gi/
FoliageDeferredGiAcceptance.java. Compile with
`:jme3-foliage-materials:compileTestJava`, then run its main with the module's
main/test classes, resources and existing desktop/LWJGL runtime dependencies and
natives on the classpath. It compares the old capability-missing path with the
new path for 24 front/back, specular off/on, full/half and deferred-path cases.
It requires OpenGL 4.3, runs offscreen without input and writes no saved scene.
No implementation or test changes outside this module are required.

## Validation

- Module tests and compilation pass, including the new native acceptance source.
- The existing tools/verify-foliage.ps1 suite passes all 11 cases unchanged:
  four render paths, 20 PBR/GI/Lightmap comparisons, coverage, transmission,
  ordinary/GPU/legacy wind and small-scale/mirrored wind regressions.
- New FoliageDeferredGiAcceptance passes all 24 comparisons, worst channel delta
  1/255. Its half-resolution observer fires 96 times, proving the optimized path
  executes rather than both images silently taking the fallback.
- Actual unchanged TestFoliage1,1600x900 SDR/noVSync offscreen, cached SDK runtime
  with only the foliage resources overridden: old/new/new/old frame medians
  10.369/4.391/4.332/10.205ms (96.4/227.8/230.8/98.0 FPS); GPU medians
  8.099/3.130/3.132/8.114ms. No other GPU diagnostics ran during this group.
  Half-resolution is off in this scene; its half-GI observer correctly stays0.
  This measures scene submission/rendering, not full Windows presentation.
- Initial actual-scene old/new RGBA comparison: mean RGB delta0.0193/255,
  7 of1440000 pixels differ by more than3/255, max25 at isolated pixels.
  No claim of byte-identical half-float normal/specular payloads or universal FPS.
- Platform: Windows, RTX5060Ti, NVIDIA576.88, OpenGL4.5, JDK25. Native logs:
  native-gi-fix.log, gi-acceptance.log; unit log gradle-gi-fix-final.log;
  original/fixed-repeat timing logs and raw screenshots, all under the folder above.
- Source base engine86c712f656a2362e55901656c5512f08a433ddea, SDK runtime
 6017346185e8fb0365ec388dcb82fad4dd419095. This foliage-only change requires
  refreshing the foliage JAR/resources, with no additional core/SDK source edits.
  No SDK build/export/install/start or Git commit/push performed.

## Files changed in this repair

- src/main/resources/Common/MatDefs/Foliage/FoliagePBRLighting.j3md
- src/main/resources/Common/MatDefs/Foliage/foliagePBRLighting.frag
- src/main/resources/Common/MatDefs/Foliage/foliageDeferred.frag
- src/main/java/com/jme3/foliage/FoliageMaterials.java (usage Javadoc)
- src/test/java/com/jme3/foliage/FoliageMaterialsTest.java
- src/test/java/com/jme3/environment/gi/FoliageDeferredGiAcceptance.java
- DEV_HANDOFF.md (this module-local record)

Earlier wind implementation and its files outside this module predate this
repair and were preserved, not modified as part of the deferred-GI repair.
