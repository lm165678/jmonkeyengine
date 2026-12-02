# Terrain seams after saving and reopening

The user's saved `TestGame/assets/Scenes/TestTerrain2.j3o` reproduced a strong
normal/shading discontinuity which was absent in newly created terrain.
No source scene, texture, height sample or collision data was modified.

TerrainPatch deliberately regenerates its mesh on binary loading AND cloning.
Those meshes initially contain patch-local normals. Their common edges must be
reconciled after the complete TerrainQuad hierarchy, neighbour links, transforms
and world bounds exist. TerrainQuad.read previously attempted the repair while
nested children were still loading. Its finite restoration box could also miss
elevated terrain. Model asset-cache cloning then regenerated the meshes again
without scheduling another edge repair. Direct binary height round-trip tests
therefore did not cover the actual loadModel/cache-clone failure.

TerrainQuad now marks regenerated normals pending in read and cloneFields. On
the first geometric-state update the true root resets neighbour caches and
recalculates all normals/common edges using an unbounded restoration area. It
runs after children/bounds update and before rendering. The flag clears after
this one-time restoration; ordinary updates retain the existing control policy.
The serialized format and existing authoring data do not change.

Normal application update automatically performs this step. Manual scene users
should load/attach on the owning scene thread and call the parent node's
updateGeometricState before rendering, as documented in TerrainQuad. Existing
saved scenes need reopening with the updated terrain engine; no terrain
recreation, rebake or scene-file migration is required.

Validation:

- TerrainNormalRoundTripTest covers unit and nonuniform scale, elevated terrain
  and direct cache-style cloning. The elevated and clone cases reproduced failures
  before their respective fixes; final full jme3-terrain suite:9 tests,0 failures/errors.
- Actual user scene in-memory audit: largest common-position normal difference
  dropped from1.3687 to the fresh terrain's0.1087. Across all66,049 unique vertices,
  reopened versus freshly reconstructed normals now match exactly (maximum0,
  no unmatched positions). This does not claim every original corner-normal
  difference in TerrainQuad is zero; it restores new-terrain behavior.
- Native OpenGL4.3 offscreen captures at the screenshot's camera position/direction
  reproduce the central sharp discontinuity before and remove it after the fix.
  Same scene, light, material and display encoding were used. Evidence is in
  ignored build/terrain-seam/{before,after}.png and build/terrain-seam-inspect*.log.
- Actual Gradle terrain tests and examples compilation pass under Java11 source.
  No SDK build/export/package/install/launch was performed. Refresh engine export
  before the user's SDK rebuild. Installed SDK verification remains user acceptance.

Changed runtime source: only
`jme3-terrain/src/main/java/com/jme3/terrain/geomipmap/TerrainQuad.java`.
Added test: `jme3-terrain/src/test/java/com/jme3/terrain/TerrainNormalRoundTripTest.java`.
Shared renderer, PBRLighting, GI/Lightmap and SDK runtime modules were not modified
for this seam fix. Previously authorized terrain/SDK work remains in the same
working trees and is included in the user's requested fork submission.
