## Compatible source revisions — 2026-12-03

- Engine implementation: `2a3eddfe37720f7b3014ae5e9a4c0bc04e2d6704` (`dev_feature_rgi`).
- SDK implementation: `4078dbb165aa25508d5ab5815713fa12e90c504e` (`master`).
- Use these implementations together. Documentation-only commits may follow.
- Acceptance remains incomplete as detailed below; a remote push does not change
  that status. Local generated SDK revisions/assets are not part of this pair.

## 2026-12-03 Fork source snapshot — acceptance remains incomplete

- This is a source checkpoint requested by the user, not final acceptance of the
  five-stage world/editor task. CDLOD remains excluded. No SDK product build,
  export, installation or launch was performed.
- World terrain creation now records a reusable surface/grid profile. Sparse
  region add/remove and its optional editor service are implemented and pass
  targeted compilation, but their dedicated atomicity, persistence and seam
  regression is still pending. Do not treat these new region actions as accepted.
- World-wide terrain rebuild, cached edge-normal topology, vegetation type asset
  opening and real controller input/close diagnostics were added. Latest targeted
  SDK compilation, rebuild and world-edit/session tests pass; the session test
  includes 75 mixed vegetation placements and a 16-region bounded-save case
  (maximum 3 captured payloads / 50,331,648 estimated reserved bytes).
- Recorded engine checks: assertion-enabled core/world tests (45, followed by a
  separate 46-test run including budget stress), terrain 14 tests, JBullet 20
  tests; native 64-tile world lifecycle/seams; 100k clustered/vegetation rendering;
  100k existing lightmap/environment bindings; 8192 baked probe-volume instances.
  The latter verifies probe residency. These are scoped checks, not full-suite or
  production-world performance acceptance. Latest complete feature-suite rerun,
  full SDK interaction, regional authoring regression and real content resource/
  frame-time measurements remain open. Shared palette authoring and automatic
  distant-proxy cooking are not delivered; auto material strokes bake weights.
- Full-core baseline issues remain documented below: 33 failures reproduced in
  independently compiled HEAD baseline. Do not alter protected lighting to mask
  them. Current SHA-256 audit: all 115 protected lighting files unchanged.
- This snapshot also includes previously present terrain macro-map/Mars-support
  sources and fog sampling edits. No new validation claim is made for those edits.
  Proprietary Mars/material pixels and generated assets stay local. SDK generated
  nbproject/project.properties changes stay local. Matching implementation revisions are recorded above. Remote publication is
  checked separately by querying the fork refs.

# World and editor implementation checkpoint

This document tracks implementation and acceptance, not a list of delivered features.
The work is in progress. CDLOD is explicitly excluded from the current scope.

## Scope and protected systems

Implement in order: world J3O; terrain editor; instancing tools; independent
vegetation editor; joint terrain/object scheduling, collision and distant levels.
All five stages, including InstancedNode GPU integration, must leave existing
Lightmap, Light Probe Volume, PBRLighting and EnvironmentLight implementation and
shaders unchanged. Integrate through their existing APIs. Preserve data and
lifecycle, split incompatible batches or retain ordinary rendering. A change to
these protected systems requires a separate explanation and user decision.

Do not call the world format or editor WorldPartition. Current engine names are
WorldNode, WorldObject, WorldContent, WorldFileStore and WorldStreamingState.
Editor strings belong to SDK localization resources. The agreed instance node
names are InstancedNode, ClusteredInstancedNode and VegetationInstancedNode.

SDK product builds, exports, packaging, installation and launch remain user-owned.
Engine compilation, engine examples and isolated SDK source/UI diagnostics are
allowed. Existing unrelated fog, terrain-template and SDK edits must be preserved.

## Data and lifetime

- Ordinary J3O scenes remain ordinary levels. A world entry contains metadata,
  index references and persistent content; reading it must not read every payload.
- An object's stable ID is unique even when its bounds intersect several cells.
  Demand from multiple cells must not create duplicate runtime objects.
- World-owned payloads cannot be opened independently in SDK editors. Shared
  model assets remain independently editable. Identity markers survive copying.
- World streaming cells, terrain tiles, render patches, vegetation clusters and
  future VT pages are independent granularities. TerrainGrid is not the new world
  scheduler. TerrainQuad remains the terrain implementation; no CDLOD work now.
- Runtime roots live beneath WorldNode for light inheritance, but entry clone/export
  filters them before walking controls/meshes. Workers read detached objects;
  scene activation and editor changes belong to the owning scene thread.
- Save new immutable payload generations first and atomically publish the entry
  last. A stale or failed save must leave the committed entry and old payloads
  readable. Do not garbage-collect old generations implicitly during streaming.
- Editors must pin unsaved content and preserve undo/redo across region changes.
  An object's spatial membership is independent of its logical parent hierarchy.
- A future VT consumer must use the shared VT service rather than a terrain-only
  page cache. VT itself is not implemented by this checkpoint.

## Acceptance gates

| Stage | Required evidence before completion | Current checkpoint |
| --- | --- | --- |
| World J3O | Creation/open routing, manual rectangle load, unique cross-cell objects, async cancellation, bounded work, atomic save/reopen, internal-file guards, undo/dirty safety | Engine prototype, six JUnit cases passed; SDK guard started; workspace and full acceptance pending |
| Terrain editor | Region crossing, shared edge heights/normals/LOD, mask/falloff/stamp/filter correctness, automatic/manual composition, diagnostics, localized adaptive UI, undo/save/reopen | Pending |
| Instancing | Merge/instance compatibility, ordinary and clustered groups, persistence, picking and undo; GPU adoption and same-frame fallback without duplicate rendering | GPU adapter in progress; ordinary/clustered SDK tools pending |
| Vegetation | Independent mode, type assets, multiple selected types, arbitrary surface filters, local groups, reprojection, instance/object conversion, undo/save/reopen | Pending |
| World runtime | Terrain/object demand together, collision readiness, cross-cell references, cancellation/teleport, distant representations, repeated load/unload and measured budgets | Basic async engine prototype only; full gate pending |

Compilation is necessary but is not acceptance. Native rendering checks must
exercise actual GPU results. Performance reports separate CPU submission, GPU
rendering and Windows presentation as required by RENDERING_QUALITY_ROADMAP P0.
Do not claim a 65 km production world or acceptable frame time from a procedural
empty-world demonstration. Record content scale, hardware, memory, frame-time
distribution, upload/activation spikes and repetition count.

## Current validation evidence (2026-12-03)

Latest checkpoint supersedes the early prototype evidence below:

- Engine Java11/examples compilation and full terrain14tests pass in
  build/world-java-validation.log. Unchanged :jme3-core:compileTestGroovy was
  excluded after repeated worker startup0xC0000005; no Groovy source changed.
- Latest executed core world/GPU tests19pass (13world+6instances); additional
  strict-entry test subsequently compiled, execution pending.
- Native build/world-native.log passes64tiles/one cross-region bridge, lazy entry,
  active5/4/5/0/5, resident10/16/10/0/10 and46completed loads. OpenGL4.3 RTX5080,
  world light inheritance, shared normals and prepared-tile visibility checked.
  Initial native normal error0.0017545677 at an outer-boundary duplicate vertex
  is retained in build/world-native-initial-normals-failure.log. TerrainEdgeNormals
  reconciles boundary frames; new tiles wait for applied shared LOD and normals.
- WorldTerrainState2tests cover uniform grid, partial unload/reload and immediate
  service replacement. It reuses MultiTerrainLodControl with immutable neighbour
  graphs, worker retirement leases and busy-request retention. Normal recalculation
  now covers translated/scaled roots. No protected lighting code changed.
- SDK isolated build/world-editor-check checks pass: WorldEditorPanel360/720/1280
  drag/actions/paint/busy; WorldSaveSnapshot height/math/pixel separation, immutable
  PNG history and raw cross-payload reference rejection; WorldEditSession lazy
  manual loading, actual async disk writes, concurrent edits/dirty/failure/reopen.
  Cold single-object capture maxima10..17ms: soft budgets do not preempt an object.
- Terrain brush numeric checks pass cross-tile scaled heights, masks/falloff/stamp,
  slope-height filters, normalized weights, atomic failed dab and exact undo.
  Read-only height/slope/weight diagnostics reject mixed edit revisions. Automatic
  painting currently bakes slope-rule blending into existing hand-painted weights;
  it is not a new runtime procedural shader. InstancedNode native100k PBR parity
  passed earlier, including shadows/dual cameras/clone/J3O/fallback, zero pixel delta.
- SDK WorldEditorSupport/region panel/create action/save-before-close/undo routing
  are implemented and source-compiled. Actual installed-SDK workflow acceptance is
  still pending; no SDK build or launch is authorized. Latest weight-path migration
  into .j3o.world-data, watcher exclusion and strict entry loading need reruns.
- Remaining: integrated SDK region/save/undo, world resize/add/remove policy,
  full short-dock/localized UI checks and brush contours, cached/budgeted boundary
  repair, all clustered/merge/vegetation work, collision/far levels, resident-byte
  and upload budgets, repeated streaming/resource/performance measurements.
- Protected115file hashes unchanged at last audit. No protected Lightmap/Light
  Probe Volume/PBRLighting/EnvironmentLight source/shader changes. No world commit,
  verified push, SDK build/export/package/install/launch or engine export.
  All five stages are NOT accepted; continue implementation.

Historical early evidence (superseded):

- WorldStreamingTest: six engine JUnit tests pass. They cover index negatives and
  crossing/oversized objects, lazy entry round trip, ownership guard, asynchronous
  dedup/unload/reload, wrong-owner retry and copy-on-write stale-save rejection.
  Latest core-only evidence: build/world-core-test.log.
- GPU Scene initial adapter: 21 unit tests plus engine examples compilation pass
  in build/instance-core-test.log. A new clone regression was subsequently added;
  the expanded suite is being re-run.
- Native TestGpuSceneInstancedNode: first run verified 8,192 instances of two types,
  GPU visible counts 256/255 after movement, add/remove, custom-attribute/predicate
  fallback and simulated missing OpenGL43. Thirteen GPU/legacy image comparisons
  through frame 32 had zero changed pixels. Frame 36 exposed an existing clone
  assertion; fixed within InstancedNode, final clone/J3O checks still pending.
  Failed initial run is retained in build/instance-native.log until replacement;
  do not describe this run as a complete native pass.

Compatible source bases: engine fd1d4a8feeefa79e06f79980fbbdc8b6ccb3aae0 /
SDK 3ba118a9691c4858b07bb24cfb21829f41b17d4c plus matching uncommitted work.
No world/editor implementation commit or verified push yet.
