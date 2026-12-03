# Terrain detail authoring / 地形近景细节

## Scope and compatibility

This feature adds an opt-in scene policy for PBRTerrain / AdvancedPBRTerrain,
sharper stochastic crossfades, RNM detail composition, slope-based layer-normal
blending and roughness floors. It also supports independent procedural microdetail
generated in the SDK. It does not implement tessellation or vertex displacement.
It does not reconstruct measured height from a colour photograph.

Existing scenes default to disabled. The viewport selects shader macros through
Technique; the scene switch does not iterate terrain materials or install material
overrides. SceneServicesState applies saved WorldSettings in SimpleApplication;
SDK GiPreview applies the same policy. Hand-managed viewports may use
ViewPort.setTerrainDetailSettings(null/false/true, scale, floor) on the render thread.
Null retains material policy; false forces the old detail branch. Environment
capture and forced auxiliary techniques do not use the scene policy.

## SDK usage / 操作步骤

1. 在 SceneComposer 展开 **World Settings / Terrain surface**。
2. 勾选细节保留，设置平铺倍率与粗糙度下限，点击 Apply。
   倍率 0.5 表示原世界平铺尺寸的一半；不会改写各材质 WorldTileSize。
   粗糙度下限默认 0.55，湿泥和水面应降低或设为 0。
3. 要增加独立近景颗粒，在地形编辑器 **Surface layers** 选择一层，点击
   **Generate detail maps…**。材质必须已开启 Surface features 和 World mapping；
   工具不会暗中切换旧材质的映射模式。
4. 选择 Soil / Gravel / Rock / Sand，调整纹理分辨率、seed、覆盖尺寸（米）、
   颗粒间距（米）、高度幅度（毫米）。颗粒频率受每颗粒至少约八个像素的上限限制。
5. 点击 Preview，检查独立显示名称的法线、粗糙度和高度预览。
6. 点击 Save and apply。图像计算、缩放、文件保存及 PNG 解码在 worker 执行；
   材质克隆、数组组装、应用和 Undo/Redo 在所属场景线程执行。
7. Layer settings 可调整 Independent micro normal strength、Independent micro tiling、
   Detail roughness variation；Material settings 可调整 Independent detail end distance。
8. 保存场景 J3O。Java 正常加载并挂载后自动恢复全局策略和纹理引用。

The dialog uses the SDK's active Swing look and feel. Captions are separate from
image labels, with reserved layout space and a minimum dialog size. Full saved
paths are also available as tooltips. Closing cancels unfinished generation;
finished files are retained if the scene changed before applying.

## Generated files and channels

Each apply publishes a new folder under
`assets/Textures/TerrainDetails/<profile>-<uuid>/`:

| File | Meaning |
|---|---|
| detail-normal-roughness.png | Linear RGB tangent-space normal; A roughness variation centred at 0.5 |
| roughness.png | Independent grayscale roughness, including the requested mean |
| height-16.png | Independent 16-bit grayscale synthetic height, normalized 0..1 |
| detail.properties | Profile, dimensions, seed, amplitude and normal convention |

Normal orientation follows the material NormalType. The packed alpha is a small
variation added to the existing surface-map roughness, not a replacement of its
mean. Standalone roughness mean controls roughness.png only. The tool does not
overwrite existing albedo, normal or packed surface maps.

Ordinary materials bind DetailMap_N as Texture2D. Advanced materials share a
DetailTextureArray and use integer layer indices. An array's layers must share
dimensions, format, colour space and mip layout; the dialog keeps an existing
detail array's resolution. Generated textures use Repeat and trilinear filtering.

The optional **Replace layer height and enable POM** checkbox defaults off.
When selected, it explicitly replaces HeightMap_N, sets HeightMapTiling_N to
match the microdetail frequency and sets physical ParallaxDepth_N. Existing
compressed height arrays can be incompatible with generated PNG images. In that
case the complete material edit is rejected, the original material stays intact,
and the exported files remain available. No automatic recompression or conversion
of other layers is performed. POM is bounded near-camera sampling and does not
change silhouettes, terrain heights, collision or ordinary shadow geometry.

## Restoration and cost

- Turn the global switch off and Apply to restore the prior detail algorithm,
  tile frequency and roughness calculation. The macro removes the new shader
  work; new detail texture bindings are skipped, including auxiliary techniques.
  Asset references/loaded image memory remain available for enabling again.
- Undo Save and apply to restore all parameters changed by that operation,
  including any explicitly replaced height/POM parameters. Turning the global
  detail switch off cannot undo an intentional replacement of an existing HeightMap.
- Reopen the generator and use Remove detail map to remove the selected detail
  reference. This is undoable, does not remove other array layers and does not
  delete files. A separate height edit is managed by the Height slot or Undo.
- Generated files are retained after Undo for reliable Redo. Delete unused UUID
  directories only after checking no saved scenes/materials reference them.
- Publishing prefers an atomic rename; filesystems without atomic-move support
  fall back to moving a fresh UUID directory without replacing existing assets.
- No new render pass or framebuffer is introduced. Base improvements add no
  texture reads. Independent maps add near-only reads per participating layer
  (more when using triplanar/stochastic projection); distance fade ends at 12 m
  by default. Optional POM adds bounded height marching. These costs are not zero.

## Verification

Engine runnable example: `jme3test.terrain.TestTerrainSurfaceFeatures`.
OpenGL 4.3 / arrays required; no input controls. Run
`./gradlew :jme3-examples:terrainSurfaceFeaturesSmoke`, or launch the class with
`-Dterrain.deferred=true`. Thirty scenarios are checked for ordinary and array
materials, including independent map roughness/normal, disabled/far variants and
POM with independent height frequency.

Core regression:
`./gradlew :jme3-core:test --tests com.jme3.post.TerrainDetailSettingsTest --tests com.jme3.material.TerrainDetailBindingsTest`.

SDK isolated authoring checks (not a product build):
`tools/verify-terrain-detail.ps1 -Jdk <JDK25>`; use `-SkipDialog` on a headless host.
They cover four profiles, determinism, cancellation, PNG16, ordinary/array material
persistence, undo/redo, removing one layer and atomic rejection of incompatible
arrays. The Swing check opens an isolated dialog, generates/saves previews and
checks its callback. It does not start SDK or modify external scenes.

TestScene11 was loaded read-only with its saved global FPP. Final screenshots
read the final target, not the FPP's pre-tonemap HDR input. The original scene
SHA256 remains `026880FBC156BD148F4D04F6F9A84540299628D4ABF9805B44F22F4C67635755`.
Old terrain shader resources and the new disabled variant (including attached
detail maps) give identical PNG hashes in Forward and Deferred. This tests old
shader resources against the same current engine, not two complete engine builds.

Initial 1280x720 RTX5080 runs, fixed camera/time and 180 warmup frames:

| Path | Old shaders, off median ms | New, maps attached/off | New, maps/on |
|---|---:|---:|---:|
| Forward | 12.0174 | 12.1860 | 12.4844 |
| Deferred | 13.5359 | 14.0222 | 14.0766 |

These are frame-loop intervals, not isolated GPU timestamps or SDK FPS promises.
Some Gradle child JVM/PowerShell starts failed with Windows 0xC0000005; direct
isolated launches and rerun tests succeeded. Follow the roadmap's P0 Windows
presentation baseline before attributing engine-wide FPS differences to terrain.
Full SDK integration, other GPUs/platforms and production-scene performance remain
user acceptance work; no SDK product build/install/start was performed.

Repeated runs gave Forward old/off/on medians 12.4128 / 12.6245 / 12.9326 ms,
and Deferred 13.6002 / 13.5886 / 14.0872 ms. Their final images still restore
exactly. A first Forward on-repeat overlapped a small native smoke run and is
excluded from this comparison. The replacement on run is labelled micro-on-clean.
These exploratory frame-loop samples do not certify GPU-only or universal FPS
budgets; repeat in the user's built SDK under the P0 presentation baseline.
