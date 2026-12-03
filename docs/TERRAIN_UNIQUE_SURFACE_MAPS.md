# Optional whole-tile terrain surface maps

PBRTerrain and AdvancedPBRTerrain accept TerrainColorMap and TerrainNormalMap
when TerrainSurfaceFeatures is enabled. Both maps use the terrain's 0..1 mesh
UV, independently of world-space layer tiling, triplanar mapping and arrays.
Missing maps compile out their texture reads. Existing assets retain their
defaults; no shared PBR renderer, lighting model or GI code changes.

TerrainColorMap is an sRGB multiplicative tint controlled by
TerrainColorMapStrength (clamped 0..1, default 1). TerrainNormalMap is linear RGB
tangent-space data, follows NormalType and adds its world-space perturbation
to the blended layer normal. TerrainNormalMapStrength scales tangent XY
(nonnegative, default 1); zero yields the unchanged layer normal. Maps should
use EdgeClamp. They are regular 2D textures in both ordinary and array terrain
materials, and are preserved by normal Material/J3O serialization.

All Material mutations belong to its owning render thread. Clear the texture
parameters to remove their shader variants/samples; disable TerrainSurfaceFeatures
to return to the existing legacy surface construction path. The maps do not
alter vertex positions, silhouettes, shadows, collision or height data. Resizing
the tile stretches mesh UV coverage; sculpting does not rebake unique maps.

The runnable TestTerrainSurfaceFeatures class includes complete Chinese usage
steps, capabilities, restore instructions and native verification entry points.
`terrainSurfaceFeaturesSmoke` covers ordinary/array parity plus known color
multiplication, zero-strength restore and nonneutral macro normal behavior.
Run again with `-Dterrain.deferred=true` on the Java process for Deferred coverage.

The SDK optional local Mars template is one consumer. Its proprietary source
pixels are not part of the engine repository or this rendering feature.
