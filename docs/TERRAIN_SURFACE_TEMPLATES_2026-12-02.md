# Terrain surface features and grassland template

This extends `TERRAIN_ADVANCED_FIX_2026-12-02.md`. It supersedes the earlier
four-template / no-height-blending status. Engine base `d065de0b7` and SDK base
`080e210e` plus matching uncommitted terrain changes; no commit/push is claimed.

## Creation and authoring

1. Refresh the engine export, then build SDK yourself. No SDK product build,
   export, package, install or launch was performed by this task.
2. Create Terrain, keep Advanced PBR selected, and choose Built-in template in
   Heightmap. Five choices now include **Grassland basin**, a procedural broad
   flat center surrounded by low rolling hills. There is no grass/tree geometry.
3. Templates have four independently paintable PBR layers. Grassland uses
   grass_ground, aerial_grass_rock, forest_ground_04 and gravelly_sand.
4. Surface layers now includes **Height** for a linear material disp texture.
   Packed Surface remains RGBA = AO / Roughness / Metallic / Emissive mask.
   Soil/grass/rock is nonmetallic, so the packed B channel is zero. Roughness
   and metallic scalars multiply their texture channels; roughness one retains
   the authored map. R16 terrain geometry height is separate from material height.
5. Terrain PBR settings exposes Surface features, World mapping, ordered vs
   normalized vs height blending, macro variation, dual scale, detail normals,
   stochastic tiling and near POM. The dialog scrolls on small displays.
6. Layer settings exposes world tile size, normal/detail strength and detail
   frequency, roughness contrast/bias, AO strength, height scale/bias and POM
   depth. With World mapping enabled the table's size column uses world units;
   otherwise it retains the previous tiling convention. Per-layer triplanar
   projection remains independent. Global/layer settings support undo/redo and
   restore only changed parameters, preserving unrelated GI/lightmap bindings.

Existing materials default to TerrainSurfaceFeatures=false and keep their
ordered-alpha shader path. Disable this flag to restore that path. Newly created
templates enable world mapping, height blending, subtle macro variation, dual
scale and a small detail-normal contribution. Detail normals reuse that layer's
normal map at a higher frequency, not a separate detailed texture slot.
Missing heights use 0.5; zero total weights fall back to the first bound layer.
Height blending normalizes coverage and never uses an absent layer.

POM and stochastic tiling default off even in new templates. POM has 8..32
steps (default16), fades within default25 world units and at grazing angles,
and changes neither silhouette nor terrain collision/shadows. Stochastic tiling
uses three rotated samples and fades within default64 units. Dual-scale blending
uses both scales in its transition (default60..180 units); after the transition
only the far scale is sampled, without POM or stochastic tiling. These switches
add texture work when enabled; no FPS equivalence is claimed. Shared PBRLighting,
GI, Lightmap libraries and renderer source were not changed. Ordinary PBR with
many 2D slots is subject to GPU sampler limits; prefer the default Advanced arrays.

Runnable engine example with Chinese usage steps:
`jme3test.terrain.TestTerrainSurfaceFeatures`.

## Assets, licensing and storage

New originals are in `D:/MyDowns/TerrainTextures/grass_ground_2k/textures` and
`D:/MyDowns/TerrainTextures/aerial_grass_rock_2k/textures`, with SOURCE.txt and
official files.json metadata. The official download API supplied 2K Diffuse,
OpenGL Normal, Roughness, AO and Displacement. Existing seven sets are reused.

- https://polyhaven.com/a/grass_ground
- https://polyhaven.com/a/aerial_grass_rock
- https://polyhaven.com/license (CC0-1.0; permits redistribution/commercial use)

SDK bundles only processed DDS: 9 material sets x 4 channels = **36 files**,
125,834,328 bytes (~120 MiB), all 2048x2048 with12 mip levels. Color is BC1,
normal BC3, packed surface BC1, and grayscale material height BC1 (linear R,
8-bit source quantization). Original 16-bit height sources remain in downloads.
All sub4x4 mip blocks use edge replication to avoid the earlier encoder black
padding bug. Source URLs, license and SHA-256/byte sizes are in the material
manifest. Grassland has its own513x513 big-endian normalized R16 and preview;
its height manifest explicitly says procedural, not a geographic DEM.

Resources belong to SDK's `jme3-terrain-editor` package:
`src/com/jme3/gde/terraineditor/templates/`. Creation copies used DDS into
project `Textures/TerrainTemplates/v3`, avoiding reuse of older cached paths.
Editable PNG weights remain in `Textures/terrain-alpha` and must not auto-convert.
Existing scenes are not silently migrated to new blending or terrain geometry.

## Files changed in this extension

Engine (all shader changes confined to Terrain):

- `jme3-terrain/src/main/resources/Common/MatDefs/Terrain/PBRTerrain.j3md`
- `jme3-terrain/src/main/resources/Common/MatDefs/Terrain/AdvancedPBRTerrain.j3md`
- `jme3-terrain/src/main/resources/Common/MatDefs/Terrain/AdvancedPBRTerrain.frag`
- `jme3-terrain/src/main/resources/Common/MatDefs/Terrain/Modular/PBRTerrainUtils.glsllib`
- `jme3-terrain/src/main/resources/Common/MatDefs/Terrain/Modular/TerrainNormal.glsllib`
- `jme3-terrain/src/main/resources/Common/MatDefs/Terrain/Modular/TerrainSurface.glsllib` (new)
- `jme3-examples/src/main/java/jme3test/terrain/TestTerrainSurfaceFeatures.java` (new)
- `jme3-examples/src/main/java/jme3test/terrain/TestTerrainMaterialParity.java` (optional quality/deferred properties)
- `jme3-examples/build.gradle` (verification task), this document and DEV_HANDOFF.md

SDK, under `jme3-terrain-editor/src/com/jme3/gde/terraineditor/`:

- `TerrainTemplate.java` and `templates/` (36 DDS, grassland resources, notices/manifests)
- `TerrainMaterialSupport.java` (height arrays/world scale)
- `TerrainEditorController.java` (height slots/budget/removal/projection behavior)
- `TerrainEditorTopComponent.java` (height column/previews/settings undo)
- `TerrainPbrSettings.java` (surface controls integration and scroll pane)
- `TerrainSurfaceSettings.java` and `TerrainMaterialSettingsEdit.java` (new)
- SDK `tools/tests/{TerrainSurfaceSettingsSmoke,TerrainTemplateUiSmoke,TerrainTemplateMipSmoke,TerrainTemplatesSmoke,AdvancedTerrainSmoke}.java`
- SDK `tools/verify-terrain-templates.ps1`, SDK DEV_HANDOFF.md

Other previously pending engine/SDK changes are preserved, not part of this extension.

## Validation and limits

Java11 build follow-up: the surface example's initial switch expression required
Java14 and was missed by isolated JDK25 compilation. It now uses a classic switch
with separate labels/breaks. The real Gradle9.8 `:jme3-examples:compileJava --offline
--console=plain` passed after this fix on JDK25. The configured source target was
not raised; this is engine compilation, not an engine export or SDK build.

Windows JDK25 / NVIDIA RTX5060Ti / OpenGL4.3 isolated validation passed:

- Current terrain SDK source compilation; EDT surface defaults, values, world
  scale selection, undo/redo and preservation of unrelated material parameters.
- Five wizard template choices, valid513->257 resampling and previews; clear
  paint selection; all36 DDS 2x2/1x1 compressed blocks checked without black padding.
- Ordinary and Advanced creation/rendering/J3O reload for all five templates,
  all four material channels, mip chains and linear data, array editing and small
  keyed scene files rather than embedded array pixels.
- `TestTerrainSurfaceFeatures`:30 cases each in Forward and Deferred, known blend,
  fallback, macro, roughness/AO results, neutral normals, near/far and POM/detile
  variants, ordinary/array pixel parity and visible change for nonconstant POM/detile inputs.
- Neutral PBR parity and existing terrain indirect-light checks are recorded in
  `build/terrain-template-src/surface-*-parity.log` and `surface-indirect.log`.

Commands: SDK `powershell -File tools/verify-terrain-templates.ps1` (isolated
compilation/tests, not SDK build); engine
`:jme3-examples:terrainSurfaceFeaturesSmoke`, `terrainMaterialParitySmoke`,
`terrainIndirectLightingSmoke`. For deferred features launch the surface example
with `-Dterrain.deferred=true`.

Generated native captures are functional verification, not a claim of matching
the reference game's final art direction. Vegetation, installed SDK acceptance,
other GPUs/OS/mobile, performance measurements and POM silhouette/self-shadowing
remain outside tested behavior. No user scene or renderer module was changed.
