# Forest meadow, normal-frame and distant tiling work

## What is installed in source

The SDK terrain wizard adds **Forest meadow (Poliigon local)** when all12 local
DDS files are present. It uses the user's GroundForest003 and GrassPatchyGround
4585 sources. Four paintable layers are patchy grass, forest variant1, forest
variant2 and finer-scale patchy grass. This contains ground materials and a
procedural shallow meadow heightfield, not grass/tree geometry.

Create terrain -> Heightmap -> Built-in template -> Forest meadow (Poliigon local).
Start with256 terrain quads,64 patch quads,1 world unit spacing and height gain1.
The native diagnostic uses this256x256 footprint, not the previous2048-wide view.
Advanced PBR stays the default. Layer world tile sizes are3 /3.5 /3.5 /1.6.
Existing saved scenes and the prior five public templates are not replaced.

The preset enables height blending, subtle macro tint, world mapping, dual scale,
8x anisotropic filtering and stochastic tiling at near AND far distances. Normal
strengths are1.15 on grass and1 on forest. AO strength0.7 prevents excessive
ambient darkening. Near POM uses12 steps, a12-unit range and depths0.025/0.045.
It does not change the mesh, silhouette or collision. These are material settings,
not a change to global exposure, lighting or the renderer.

The optional `TerrainDetileFar` flag requires `TerrainDetile`. It defaults false
for compatibility; this local meadow opts in. It keeps both near and far scales
stochastic, instead of fading back to regular tiles on distant slopes. It adds
texture reads only to the enabled terrain shader variant. To restore the old
near-only policy, clear Terrain PBR settings -> Keep stochastic tiling at far
distances; TerrainDetileDistance then governs the near fade. To disable stochastic
sampling entirely, clear Stochastic tiling. No per-frame CPU refresh is involved.

## Assets and local preparation

Sources (unchanged):

- `D:/MyDowns/TerrainTextures/GroundForest003/hires`:8192x8192 legacy specular workflow.
- `D:/MyDowns/TerrainTextures/GrassPatchyGround`:2048x2048 modern PBR,16-bit TIFF height.

Processed pixels are in SDK
`jme3-terrain-editor/src/com/jme3/gde/terraineditor/templates/local-materials/`.
They are deliberately Git-ignored: these user-licensed Poliigon resources are not
CC0 and must not be included in the public fork as extractable template assets.
The optional template is absent when its local pack is missing; the other five
remain available. See [Poliigon licensing](https://help.poliigon.com/en/articles/8749749-asset-use-licensing).
This is not a new redistribution license for the source or converted pixels.

12 DDS files occupy41,944,776 bytes (~40MiB). Each is2K with12 mip levels: color
BC1, normalized OpenGL normal BC3, packed AO/roughness/metallic/emissive-mask BC1,
single-channel microheight BC4. All terminal sub4x4 mip blocks are edge padded.
Forest roughness is `1 - gloss`; reflection is not treated as metallic. Grass uses
its supplied roughness/AO/metallic maps. The shader samples height R as linear
data; conversion quantizes the original height to8-bit BC4. Original files remain.
The local manifest records format, byte size, SHA-256 and proprietary status.
Normal convention reference: [Poliigon technical FAQ](https://help.poliigon.com/en/articles/8230518-technical-asset-information-faq).

Reproduce on another licensed machine before that user's SDK build:

```powershell
python -m pip install -r tools/terrain/requirements-forest-meadow.txt
python tools/terrain/prepare-forest-meadow.py --source-root D:/MyDowns/TerrainTextures
```

Run from the SDK checkout. The source root must contain both named asset folders.
On other platforms or installations supply `--compressor /path/to/compressonatorcli`.
Python/Pillow/NumPy are preparation dependencies only; using the prepared SDK has
no Python requirement. Transfer licensed assets between the user's machines via
their private asset backup, not the public fork. The shader change requires the
user's refreshed engine export before their SDK build. No SDK build/export,
packaging, install or launch was performed in this task.

## Diagnosis and source comparisons

- Terrain already creates3-component Tangent and Binormal buffers in LODGeomap.
  The current terrain fragment shader instead constructs its own normal frame
  from position/UV derivatives or signed triplanar projection frames; it does
  not read inTangent. Missing model tangent buffers do not explain this path.
- The derivative frame used a common maximum-length divisor for both axes. With
  nonuniform terrain/UV scale this attenuates one normal axis. TerrainNormal now
  uses an orthonormal tangent frame and preserves handedness. Neutral-normal
  checks alone could not expose the issue, so a real-texture regression was added.
- Distant stochastic sampling was previously faded out, which restored the grid.
  New TerrainDetileFar fixes that opt-in behavior. Array creation also discarded
  per-source anisotropy; TerrainMaterialSupport now carries its maximum into the array.
- The old standalone diagnostic wrote linear framebuffer bytes directly to PNG:
  the offscreen renderer reports sRGB=false with texture linearization=true.
  A linear0.5 gray probe read127/255. The diagnostic now applies the standard sRGB
  transfer for PNG viewing; the same probe is187/255. Scene light/exposure is
  unchanged, and no SDK display/shared rendering code was modified. This explains
  the dark diagnostic captures; it is not proof that every user screenshot has
  the same display issue.

Read-only references:

- Godot4 Terrain3D [main shader](https://github.com/TokisanGames/Terrain3D/blob/main/src/shaders/main.glsl),
  [dual scale](https://github.com/TokisanGames/Terrain3D/blob/main/src/shaders/dual_scaling.glsl),
  [samplers](https://github.com/TokisanGames/Terrain3D/blob/main/src/shaders/samplers.glsl).
  It declares color versus normal sampling separately, normalizes layer weights,
  rotates derivatives and normal directions for detiling, detiles the far scale,
  exposes anisotropic mip filtering and amplifies distant normal depth. Its material
  output uses Godot's shared PBR renderer; the material path does not require GI.
- Local UE5.6 `Engine/Source/Runtime/Landscape/Private/Materials/MaterialExpressionLandscapeLayerBlend.cpp`
  was inspected for weight/height normalization, not modified. It is UE5.6, not
  asserted to be UE4 source. [UE4.27 Landscape material documentation](https://dev.epicgames.com/documentation/en-us/unreal-engine/landscape-materials?application_version=4.27)
  independently documents weight/height/alpha layers and optional tessellation and
  displacement. Geometry displacement is not a prerequisite for normal mapping.

These references do not mean copying a complete external terrain renderer or
changing JME's shared BRDF. Only terrain-specific code is changed.

## Validation

Windows JDK25 / RTX5060Ti / OpenGL4.3:

- Actual Gradle `:jme3-examples:compileJava --offline --console=plain` passes under
  the configured Java11 source target.
- SDK isolated source compilation and terrain settings/wizard checks pass, with
  six choices with this pack present. The availability check retains only the five
  public presets when local files are absent; the absent-pack UI was not run.
- ForestMeadowSmoke:11 native captures cover overview, near/mid/far, normal on/off,
  POM on/off, far detiling on/off and a gray transfer probe. The preset's BC4 height,
  linear data, eightfold anisotropy, source DDS keys, all-layer coverage and compact
  keyed J3O roundtrip are checked. Capture folder:
  `build/terrain-template-src/forest-meadow-screens` in the engine checkout.
- New `jme3test.terrain.TestTerrainTexturedParity` uses actual licensed color/normal/
  packed DDS and an independent ordinary PBR quad with analytic tangents. All64x64
  pixels are compared across36 cases, direct/sky/combined, horizontal/vertical and
  nonuniform scale, for legacy and optional terrain paths. Corrected versions pass
  max2/255 and mean0.05/255 tolerances (observed last case max1, mean0.009). The
  isolated old normal-frame resource fails the stricter regression (max4,
  mean0.280 in the first direct case). Initial TerrainPatch-based reference meshes
  were replaced because they did not provide an independent stable tangent reference.
- Surface feature Forward/Deferred regressions and existing terrain indirect tests
  are retained. Logs are in ignored `build/forest-meadow`.

Real-texture automated entry:

```powershell
./gradlew :jme3-examples:terrainTexturedParitySmoke `
  -PterrainTextureFolder=D:/MyWorks/Jme3/Sources/jmesdk/jme3-terrain-editor/src/com/jme3/gde/terraineditor/templates/local-materials
```

This verifies normal/material correctness and reduced periodic tiling. It does
not claim reference-game art direction, vegetation, real displacement, measured
FPS, installed-SDK or other-GPU/mobile acceptance. All regular PBRLighting, shared
GI/Lightmap, postprocessing and renderer source files remain unchanged.

## Changed files in this extension

Engine: Terrain/Modular/TerrainNormal.glsllib, Terrain/Modular/TerrainSurface.glsllib,
Terrain/PBRTerrain.j3md, Terrain/AdvancedPBRTerrain.j3md; terrain example
TestTerrainSurfaceFeatures and new TestTerrainTexturedParity; example Gradle tasks;
this document and DEV_HANDOFF.md.

SDK: TerrainTemplate.java, TerrainMaterialSupport.java, TerrainSurfaceSettings.java;
forest-meadow properties/R16/procedural preview/NOTICE and ignored local-materials;
TerrainTemplateUiSmoke.java, ForestMeadowSmoke.java, tools/terrain preparation files;
the narrow local-materials .gitignore rule and DEV_HANDOFF.md. Prior thumbnail fixes
and all unrelated working-tree changes are preserved. No commit or push performed.
