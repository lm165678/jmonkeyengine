# 2026-12-12 Example inventory status

The uniform Cubemap and early TerrainGrid frames in this report predate the
[follow-up fixes and paired checks](2026-12-12-indexed-examples.md).
The original inventory is preserved to distinguish coverage from acceptance.

## Output recheck after the context fixes

The initial 288 paired finite runs include two examples with nonuniform GL
and uniform Vulkan on one or more frames. [Rerun results](2026-12-12-example-output-recheck.json)
with GUI hidden confirm both observations despite normal process exits.

| Example | RGB colors at frames 60, 120, 180 on GL | RGB colors on Vulkan | Scope |
| --- | --- | --- | --- |
| TestRenderToCubemap | 1814, 1337, 792 | 1, 1, 1 | Solid gray throughout on Vulkan. Rendering failure reproduced. |
| TerrainGridSerializationTest | 659, 682, 687 | 1, 1, 706 | Late content on Vulkan. Eight tile warnings per backend. Check equal tile readiness before attribution. |

This check only finds uniform frames. It cannot identify every missing feature
or classify the other image differences. Raw evidence is under
`build/rgi-stage4-nonuniform-recheck1`.

## Original inventory

**Follow-up** — The tables below preserve the initial inventory. The two
Vulkan-only constructor failures and ten original-main context gaps have now
been rechecked. See [the 12-case results](2026-12-12-present-checkpoint.md)
for the specific assertions, the bindless fallback, two offscreen adaptations
and the shared TestRemoteCall failure. The old statements about missing Display,
Canvas and tessellation describe the initial build.

Frozen baseline:432entry points at86c712f. First-pass unattempted:0.
This is inventory coverage, NOT all-example renderer/image/FPS acceptance.
392constructor/lifecycle pairs,15CPU mains, plus separately scoped launcher,
network, audio-GUI and original-main checks complete the inventory union.
Startup-only timeouts and compile/harness failures are never counted as renderer passes.

- Both renderers completed finite capture checks: 288.
- Exact, nonuniform three-frame paired captures: 106.
- Matching uniform/blank captures:14; excluded as requested, not visual feature acceptance.
- Running pairs with unclassified images: 168; includes live HUD/timing and actual rendering differences.
- Both backends failed the constructor fixture: 98; these need baseline/harness classification.
- Vulkan-only constructor runtime failures: 2.
- Frozen v67 manifest: 155 entries unchanged.
- FPS trials remain paused by user. Finite diagnostics are not performance acceptance.

## Acceptance follows each example purpose (user clarification)

Lifecycle/network/CPU examples do not require a blanket pixel-parity gate.
Canvas needs actual embedded-context behavior; networking needs its RMI and
application-queue results. GPU feature fixtures need actual activation and
correctness/counts; compare images/performance where their purpose requires it.
The four benchmark mains blocked at Display creation have unverified feature
results, not four confirmed Vulkan GPU-feature defects. First-pass coverage of
432entries must not be described as432completed functional tests.

## Vulkan-only runtime failures

| Entry | Observed issue |
| --- | --- |
| jme3test.app.TestMonitorApp | Offscreen Vulkan context has no window/monitor API implementation. |
| jme3test.material.TestTessellationShader | Tessellation stages and Patch pipeline support are not implemented. |

## Original-main context coverage gap

The Vulkan module currently supplies an OffscreenSurface context. Display/Canvas
requests were explicitly rejected, never replaced and accepted as windows.
Desktop OpenGL45 is selected explicitly in these diagnostics; initial default
ANGLE startup missing diagnostic libEGL.dll was harness setup, not a GL defect.
The following entries encountered the context gap. Their GL startup/lifecycle
status remains in the JSON; TestContextRestart also reports a GL error and cannot
be labeled a clean GL-pass/VK-fail comparison. Startup timeout is not image/input acceptance.

- jme3test.app.TestApplication
- jme3test.app.TestContextRestart
- jme3test.app.TestBareBonesApp
- jme3test.app.state.TestAppStates
- jme3test.awt.TestCanvas
- jme3test.network.TestRemoteCall
- jme3test.gpuDrivenRendering.TestBindlessRendering
- jme3test.gpuDrivenRendering.TestCommandCompaction
- jme3test.gpuDrivenRendering.TestMaterialMerging
- jme3test.gpuDrivenRendering.TestMultiDrawIndirect

## Confirmed shared original-main assertions

- TestGiSmoothBlending delegates to TestGiVisibilityFiltering; both report
  Foreground/background visibility filtering failed.
- TestGiSurfaceProbes delegates to TestGiAdaptiveProbes; both report
  Adaptive irradiance changed across paths:0/0.

These are excluded from Vulkan-only repair claims. Other paired fixture failures
are listed below without assuming an OpenGL renderer defect.

## Fixed runtime failures, image scope retained

- Per-target texture units: EnvironmentSourceCapture runs both with3exact captures.
- CPU skinning null metadata and unsigned-byte index compatibility: affected cases run.
- Asynchronous BufferReadback and read-only depth attachment sampling: Hi-Z and
  SoftParticles run; separate Hi-Z hideGui scene-only captures are exact, whole HUD is not.
- Depth float / half-float color readback: GiSpecularOcclusion and ProbeLightmap run.
- SDSM service: actual shadow example runs;1/4cascade native analytic checks pass.
  Whole shadow capture max difference39 remains unresolved.
- Surface card capability check now uses GLSL330+MRT+float; all5affected VK cases run.
- Luminance and packed HDR/UNORM uploads: MultiPostWater and ImageRaster run.
  ImageRaster max RGB difference4 remains, mean0.00014757, alpha exact; not pixel acceptance.
- MultiViewsFilters, PostFiltersCompositing and OgreAnim retests run both.

51targeted Vulkan regression tests and latest engine/examples Gradle compile pass.
No SDK build/launch, authored shader changes or PBR/GI/lightmap algorithm edits.
Latest full compile: build/rgi-example-inventory-final-gradle-r5.log.
JDK probe/daemon startup failures in earlier attempts are retained separately.

## Running pairs with unresolved image results

These are candidates for isolation, NOT all proven Vulkan bugs or accepted API differences.

- jme3test.texture.TestTextureArray — build/rgi-existing-example-smoke-3
- jme3test.light.TestTangentGen — build/rgi-existing-example-smoke-3
- jme3test.material.TestShaderNodes — build/rgi-shader-dependency-order-smoke
- jme3test.material.TestNormalMapping — build/rgi-existing-example-batch-1
- jme3test.effect.TestPointSprite — build/rgi-existing-example-batch-1
- jme3test.effect.TestMovingParticle — build/rgi-existing-example-batch-1
- jme3test.renderer.TestLineWidth — build/rgi-existing-example-fixes-1
- jme3test.model.TestMonkeyHead — build/rgi-existing-example-batch-2
- jme3test.model.TestHoverTank — build/rgi-existing-example-batch-2
- jme3test.model.shape.TestBox — build/rgi-existing-example-batch-2
- jme3test.model.shape.TestCylinder — build/rgi-existing-example-batch-2
- jme3test.model.anim.TestHWSkinning — build\rgi-example-software-skinning-fixed
- jme3test.model.anim.TestMorph — build/rgi-existing-example-batch-2
- jme3test.light.TestSimpleLighting — build/rgi-existing-example-batch-2
- jme3test.light.TestSpotLight — build/rgi-existing-example-batch-2
- jme3test.light.TestDirectionalLightShadow — build/rgi-existing-example-batch-2-fixed-r2
- jme3test.light.TestPointLightShadows — build/rgi-existing-example-batch-2
- jme3test.light.TestSpotLightShadows — build/rgi-existing-example-batch-2
- jme3test.post.TestBloom — build/rgi-existing-example-batch-2-fixed-r2
- jme3test.post.TestFog — build/rgi-existing-example-batch-2-fixed-r2
- jme3test.post.TestSSAO — build/rgi-existing-example-batch-2-fixed-r2
- jme3test.post.TestDepthOfField — build/rgi-existing-example-batch-2-fixed-r2
- jme3test.post.TestCartoonEdge — build/rgi-existing-example-batch-2
- jme3test.post.TestToneMapFilter — build/rgi-existing-example-batch-2
- jme3test.post.TestRenderToTexture — build/rgi-existing-example-batch-2
- jme3test.post.TestPosterization — build/rgi-existing-example-batch-2-fixed-r2
- jme3test.post.TestContrastAdjustment — build/rgi-existing-example-batch-2
- jme3test.batching.TestBatchNode — build\rgi-existing-example-remaining
- jme3test.batching.TestBatchNodeCluster — build\rgi-existing-example-remaining
- jme3test.batching.TestBatchNodeTower — build\rgi-existing-example-remaining
- jme3test.renderer.TestBackgroundImage — build\rgi-existing-example-remaining
- jme3test.renderer.TestInconsistentCompareDetection — build\rgi-existing-example-remaining
- jme3test.renderpath.BenchmarkTiledDeferred — build\rgi-existing-example-remaining
- jme3test.renderpath.TerrainTestAdvancedRenderPath — build\rgi-existing-example-remaining
- jme3test.renderpath.TerrainTestAndroidRenderPath — build\rgi-existing-example-remaining
- jme3test.renderpath.TestDeferredPBRShading — build\rgi-example-pbr-ready-probes
- jme3test.renderpath.TestDeferredShading — build\rgi-existing-example-remaining
- jme3test.renderpath.TestDeferredShadingPathShadow — build\rgi-existing-example-remaining
- jme3test.renderpath.TestEngineFrameGraph — build\rgi-existing-example-remaining
- jme3test.renderpath.TestFrameGraphFilters — build\rgi-existing-example-remaining
- jme3test.renderpath.TestRenderPathChanged — build\rgi-existing-example-remaining
- jme3test.renderpath.TestRenderPathPointDirectionalAndSpotLightShadows — build\rgi-existing-example-remaining
- jme3test.renderpath.TestShadingModel — build\rgi-example-pbr-ready-probes
- jme3test.renderpath.TestSimpleDeferredLighting — build\rgi-example-simple-deferred-ready
- jme3test.renderpath.TestTileBasedDeferredShading — build\rgi-existing-example-remaining
- jme3test.scene.instancing.TestInstancedNodeAttachDetachWithShadowFilter — build\rgi-existing-example-remaining
- jme3test.scene.instancing.TestInstancingWithWaterFilter — build\rgi-existing-example-remaining
- jme3test.stencil.TestStencilOutline — build\rgi-existing-example-remaining
- jme3test.terrain.PBRTerrainAdvancedTest — build\rgi-existing-example-remaining
- jme3test.terrain.PBRTerrainTest — build\rgi-existing-example-remaining
- jme3test.terrain.TerrainFractalGridTest — build\rgi-existing-example-remaining
- jme3test.terrain.TerrainGridAlphaMapTest — build\rgi-existing-example-remaining
- jme3test.terrain.TerrainGridSerializationTest — build\rgi-existing-example-remaining
- jme3test.terrain.TerrainGridTileLoaderTest — build\rgi-existing-example-remaining
- jme3test.terrain.TerrainTest — build\rgi-existing-example-remaining
- jme3test.terrain.TerrainTestAdvanced — build\rgi-existing-example-remaining
- jme3test.terrain.TerrainTestAndroid — build\rgi-existing-example-remaining
- jme3test.terrain.TerrainTestCollision — build\rgi-existing-example-remaining
- jme3test.terrain.TerrainTestModifyHeight — build\rgi-existing-example-remaining
- jme3test.terrain.TerrainTestReadWrite — build\rgi-existing-example-remaining
- jme3test.terrain.TerrainTestTile — build\rgi-existing-example-remaining
- jme3test.terrain.TestStreamedTerrainWorld — build\rgi-existing-example-remaining
- jme3test.animation.TestCinematic — build\rgi-existing-example-remaining
- jme3test.animation.TestIssue2076 — build\rgi-example-software-skinning-fixed
- jme3test.animation.TestJaime — build\rgi-existing-example-remaining
- jme3test.app.TestAppStateLifeCycle — build\rgi-existing-example-remaining
- jme3test.app.TestEnqueueRunnable — build\rgi-existing-example-remaining
- jme3test.app.TestReleaseDirectMemory — build\rgi-existing-example-remaining
- jme3test.app.TestResizableApp — build\rgi-existing-example-remaining
- jme3test.app.TestUseAfterFree — build\rgi-existing-example-remaining
- jme3test.awt.TestSafeCanvas — build\rgi-existing-example-remaining
- jme3test.bullet.TestAttachDriver — build\rgi-example-byte-indices-fixed
- jme3test.bullet.TestBrickTower — build\rgi-existing-example-remaining
- jme3test.bullet.TestBrickWall — build\rgi-existing-example-remaining
- jme3test.bullet.TestWalkingChar — build\rgi-existing-example-remaining
- jme3test.collision.TestMousePick — build\rgi-existing-example-remaining
- jme3test.collision.TestTriangleCollision — build\rgi-existing-example-remaining
- jme3test.conversion.TestMipMapGen — build\rgi-existing-example-remaining
- jme3test.effect.NoiseVectorEffectTest — build\rgi-existing-example-remaining
- jme3test.effect.TestEverything — build\rgi-existing-example-remaining
- jme3test.effect.TestExplosionEffect — build\rgi-existing-example-remaining
- jme3test.effect.TestIssue1773 — build\rgi-example-effects-environment-retest
- jme3test.effect.TestSoftParticles — build\rgi-example-readback-feedback-targets
- jme3test.effect.VectorEffectGroupTest — build\rgi-existing-example-remaining
- jme3test.effect.VectorEffectSimpleTest — build\rgi-existing-example-remaining
- jme3test.export.TestAssetLinkNode — build\rgi-existing-example-remaining
- jme3test.export.TestOgreConvert — build\rgi-existing-example-remaining
- jme3test.games.RollingTheMonkey — build\rgi-existing-example-remaining
- jme3test.games.WorldOfInception — build\rgi-existing-example-remaining
- jme3test.gpuDrivenRendering.TestGpuDrivenPerformance — build\rgi-existing-example-remaining
- jme3test.gpuDrivenRendering.TestGpuDrivenRendering — build\rgi-existing-example-remaining
- jme3test.gpuDrivenRendering.TestHiZOcclusion — build\rgi-example-readback-feedback-targets
- jme3test.helloworld.HelloAnimation — build\rgi-existing-example-remaining
- jme3test.helloworld.HelloAssets — build\rgi-existing-example-remaining
- jme3test.helloworld.HelloEffects — build\rgi-existing-example-remaining
- jme3test.helloworld.HelloMaterial — build\rgi-existing-example-remaining
- jme3test.helloworld.HelloPhysics — build\rgi-existing-example-remaining
- jme3test.helloworld.HelloPicking — build\rgi-existing-example-remaining
- jme3test.helloworld.HelloTerrain — build\rgi-existing-example-remaining
- jme3test.helloworld.HelloTerrainCollision — build\rgi-existing-example-remaining
- jme3test.input.TestCameraNode — build\rgi-existing-example-remaining
- jme3test.input.TestChaseCamera — build\rgi-existing-example-remaining
- jme3test.input.TestChaseCameraAppState — build\rgi-existing-example-remaining
- jme3test.input.TestIssue1692 — build\rgi-existing-example-remaining
- jme3test.input.TestVirtualJoystick — build\rgi-example-joystick-targets-retest
- jme3test.light.pbr.RefEnv — build\rgi-example-refenv-ready
- jme3test.light.pbr.TestPBRLighting — build\rgi-existing-example-remaining
- jme3test.light.TestColorApp — build\rgi-existing-example-remaining
- jme3test.light.TestEnvironmentMapping — build\rgi-existing-example-remaining
- jme3test.light.TestIssue2209 — build\rgi-existing-example-remaining
- jme3test.light.TestLightControl2Directional — build\rgi-existing-example-remaining
- jme3test.light.TestLightControlDirectional — build\rgi-existing-example-remaining
- jme3test.light.TestManyLights — build\rgi-existing-example-remaining
- jme3test.light.TestManyLightsSingle — build\rgi-existing-example-remaining
- jme3test.light.TestPointDirectionalAndSpotLightShadows — build\rgi-existing-example-remaining
- jme3test.light.TestProbeLightmap — build\rgi-example-sdsm-probe-r2
- jme3test.light.TestSdsmDirectionalLightShadow — build\rgi-example-sdsm-state-restored
- jme3test.light.TestShadowBug — build\rgi-existing-example-remaining
- jme3test.light.TestShadowsPerf — build\rgi-existing-example-remaining
- jme3test.light.TestTangentCube — build\rgi-existing-example-remaining
- jme3test.light.TestTangentGenBadUV — build\rgi-existing-example-remaining
- jme3test.light.TestTransparentShadow — build\rgi-existing-example-remaining
- jme3test.light.TestVolumetricFog — build\rgi-existing-example-remaining
- jme3test.material.TestBumpModel — build\rgi-existing-example-remaining
- jme3test.material.TestParallax — build\rgi-existing-example-remaining
- jme3test.material.TestParallaxPBR — build\rgi-existing-example-remaining
- jme3test.material.TestUnshadedModel — build\rgi-existing-example-remaining
- jme3test.model.anim.TestAnimMigration — build\rgi-existing-example-remaining
- jme3test.model.anim.TestArmature — build\rgi-existing-example-remaining
- jme3test.model.anim.TestAttachmentsNode — build\rgi-existing-example-remaining
- jme3test.model.anim.TestGltfMorph — build\rgi-existing-example-remaining
- jme3test.model.anim.TestHWSkinningOld — build\rgi-existing-example-remaining
- jme3test.model.anim.TestIssue1395 — build\rgi-existing-example-remaining
- jme3test.model.anim.TestModelExportingCloning — build\rgi-existing-example-remaining
- jme3test.model.anim.TestOgreAnim — build\rgi-example-post-animation-retests
- jme3test.model.anim.TestOgreComplexAnim — build\rgi-existing-example-remaining
- jme3test.model.anim.TestSingleLayerInfluenceMask — build\rgi-existing-example-remaining
- jme3test.model.anim.TestSkeletonControlRefresh — build\rgi-existing-example-remaining
- jme3test.model.TestGltfVertexColor — build\rgi-existing-example-remaining
- jme3test.model.TestOgreLoading — build\rgi-existing-example-remaining
- jme3test.post.TestBloomAlphaThreshold — build\rgi-existing-example-remaining
- jme3test.post.TestCinematicPostProcessing — build\rgi-existing-example-remaining
- jme3test.post.TestCrossHatch — build\rgi-existing-example-remaining
- jme3test.post.TestIssue1798 — build\rgi-existing-example-remaining
- jme3test.post.TestLightScattering — build\rgi-existing-example-remaining
- jme3test.post.TestMultiViewsFilters — build\rgi-example-post-animation-retests
- jme3test.post.TestPostFilters — build\rgi-existing-example-remaining
- jme3test.post.TestPostFiltersCompositing — build\rgi-example-post-animation-retests
- jme3test.post.TestRenderToCubemap — build\rgi-existing-example-remaining
- jme3test.post.TestTransparentCartoonEdge — build\rgi-existing-example-remaining
- jme3test.post.TestTransparentSSAO — build\rgi-existing-example-remaining
- jme3test.scene.TestLineWidthRenderState — build\rgi-existing-example-remaining
- jme3test.sdf.TestBakedWorldPerformance — build\rgi-existing-example-remaining
- jme3test.sdf.TestGlobalDistanceField — build\rgi-existing-example-remaining
- jme3test.sdf.TestSdfSurface — build\rgi-existing-example-remaining
- jme3test.sdf.TestSurfaceAttributeAtlas — build\rgi-example-surface-capability-retest
- jme3test.sdf.TestSurfaceAttributeBake — build\rgi-example-surface-capability-retest
- jme3test.sdf.TestSurfaceAttributes — build\rgi-example-surface-capability-retest
- jme3test.sdf.TestSurfaceCacheLifecycle — build\rgi-example-surface-capability-retest
- jme3test.sdf.TestSurfaceMaterialMaps — build\rgi-example-water-luminance-retest
- jme3test.sdf.TestSurfaceQuery — build\rgi-existing-example-remaining
- jme3test.stress.TestLodGeneration — build\rgi-existing-example-remaining
- jme3test.texture.dds.TestLoadDds — build\rgi-existing-example-remaining
- jme3test.texture.TestImageRaster — build\rgi-example-packed-complete-retest
- jme3test.texture.TestSkyRotation — build\rgi-existing-example-remaining
- jme3test.texture.TestTexture3DLoading — build\rgi-existing-example-remaining
- jme3test.water.TestMultiPostWater — build\rgi-example-water-luminance-retest
- jme3test.water.TestSimpleWater — build\rgi-existing-example-remaining

## Both-backend fixture failures needing scope classification

Audio-disabled, missing-asset, native-startup, self-stopping and assertion workflows
can fail this finite constructor fixture even when an original application works.
Do not blindly count these as98confirmed OpenGL defects or renderer passes.

- jme3test.renderer.TestAlphaToCoverage — build\rgi-existing-example-remaining
- jme3test.renderer.TestAspectFov — build\rgi-existing-example-remaining
- jme3test.renderer.TestRGIResources — build\rgi-existing-example-remaining
- jme3test.renderpath.TestDeferredTerrainFeatures — build\rgi-existing-example-remaining
- jme3test.renderpath.TestPbrDeferredParity — build\rgi-existing-example-remaining
- jme3test.renderpath.TestPBRTerrainRenderPath — build\rgi-existing-example-remaining
- jme3test.terrain.TestAutomaticWorldServices — build\rgi-existing-example-remaining
- jme3test.terrain.TestTerrainIndirectLighting — build\rgi-existing-example-remaining
- jme3test.terrain.TestTerrainMaterialParity — build\rgi-existing-example-remaining
- jme3test.terrain.TestTerrainSurfaceFeatures — build\rgi-existing-example-remaining
- jme3test.terrain.TestTerrainTexturedParity — build\rgi-existing-example-remaining
- jme3test.asset.TestGeneratedTextureMapping — build\rgi-existing-example-remaining
- jme3test.asset.TestOnlineJar — build\rgi-existing-example-remaining
- jme3test.asset.TestUrlLoading — build\rgi-existing-example-remaining
- jme3test.audio.TestAmbient — build\rgi-existing-example-remaining
- jme3test.audio.TestAudioDeviceDisconnect — build\rgi-existing-example-remaining
- jme3test.audio.TestAudioDirectional — build\rgi-existing-example-remaining
- jme3test.audio.TestDoppler — build\rgi-existing-example-remaining
- jme3test.audio.TestIssue1761 — build\rgi-existing-example-remaining
- jme3test.audio.TestMusicStreaming — build\rgi-existing-example-remaining
- jme3test.audio.TestOgg — build\rgi-existing-example-remaining
- jme3test.audio.TestReverb — build\rgi-existing-example-remaining
- jme3test.audio.TestWav — build\rgi-existing-example-remaining
- jme3test.awt.TestAwtPanels — build\rgi-existing-example-remaining
- jme3test.bullet.shape.TestGimpactShape — build\rgi-existing-example-remaining
- jme3test.bullet.TestBetterCharacter — build\rgi-existing-example-remaining
- jme3test.bullet.TestBoneRagdoll — build\rgi-existing-example-remaining
- jme3test.bullet.TestCollisionListener — build\rgi-existing-example-remaining
- jme3test.bullet.TestCollisionShapeFactory — build\rgi-existing-example-remaining
- jme3test.bullet.TestFancyCar — build\rgi-existing-example-remaining
- jme3test.bullet.TestHoveringTank — build\rgi-existing-example-remaining
- jme3test.bullet.TestIssue1120 — build\rgi-existing-example-remaining
- jme3test.bullet.TestIssue2282 — build\rgi-existing-example-remaining
- jme3test.bullet.TestIssue877 — build\rgi-existing-example-remaining
- jme3test.bullet.TestPhysicsCar — build\rgi-existing-example-remaining
- jme3test.bullet.TestPhysicsCharacter — build\rgi-existing-example-remaining
- jme3test.bullet.TestPhysicsRayCast — build\rgi-existing-example-remaining
- jme3test.bullet.TestQ3 — build\rgi-existing-example-remaining
- jme3test.bullet.TestRagDoll — build\rgi-existing-example-remaining
- jme3test.bullet.TestRagdollCharacter — build\rgi-existing-example-remaining
- jme3test.bullet.TestSweepTest — build\rgi-existing-example-remaining
- jme3test.collision.TestRayCasting — build\rgi-existing-example-remaining
- jme3test.export.TestIssue2068 — build\rgi-existing-example-remaining
- jme3test.gpuDrivenRendering.TestGpuSceneInstancedNode — build\rgi-existing-example-remaining
- jme3test.gpuDrivenRendering.TestGpuSceneSettings — build\rgi-existing-example-remaining
- jme3test.gpuDrivenRendering.TestGpuSceneStreaming — build\rgi-existing-example-remaining
- jme3test.helloworld.HelloAudio — build\rgi-existing-example-remaining
- jme3test.helloworld.HelloCollision — build\rgi-existing-example-remaining
- jme3test.input.TestJoystick — build\rgi-existing-example-remaining
- jme3test.light.pbr.TestIssue1340 — build\rgi-existing-example-remaining
- jme3test.light.pbr.TestIssue1903Core — build\rgi-existing-example-remaining
- jme3test.light.pbr.TestPBRSimple — build\rgi-existing-example-remaining
- jme3test.light.pbr.TestPBRValidation — build\rgi-existing-example-remaining
- jme3test.light.TestAutomaticSceneServices — build\rgi-existing-example-remaining
- jme3test.light.TestBakedDirectLightmap — build\rgi-existing-example-remaining
- jme3test.light.TestDirectionalProbeLightmap — build\rgi-existing-example-remaining
- jme3test.light.TestGiAdaptiveProbes — build\rgi-existing-example-remaining
- jme3test.light.TestGiBrickStreaming — build\rgi-existing-example-remaining
- jme3test.light.TestGiEnvironmentSpecular — build\rgi-existing-example-remaining
- jme3test.light.TestGiMultipleBounces — build\rgi-existing-example-remaining
- jme3test.light.TestGiPagedStreaming — build\rgi-existing-example-remaining
- jme3test.light.TestGiProbeCellContinuity — build\rgi-existing-example-remaining
- jme3test.light.TestGiProbeInterpolation — build\rgi-existing-example-remaining
- jme3test.light.TestGiProbeRegions — build\rgi-existing-example-remaining
- jme3test.light.TestGiProbeShadows — build\rgi-existing-example-remaining
- jme3test.light.TestGiProbeVolume — build\rgi-existing-example-remaining
- jme3test.light.TestGiVisibilityFiltering — build\rgi-existing-example-remaining
- jme3test.light.TestLightImportParity — build\rgi-existing-example-remaining
- jme3test.light.TestManagedShadowFiltering — build\rgi-existing-example-remaining
- jme3test.light.TestManagedShadows — build\rgi-existing-example-remaining
- jme3test.light.TestSkinTransmission — build\rgi-existing-example-remaining
- jme3test.light.TestSkyLight — build\rgi-existing-example-remaining
- jme3test.light.TestSkyVolumeComposition — build\rgi-existing-example-remaining
- jme3test.light.TestTiledDeferred — build\rgi-existing-example-remaining
- jme3test.model.anim.TestAnimMorphSerialization — build\rgi-existing-example-remaining
- jme3test.model.anim.TestAnimSerialization — build\rgi-existing-example-remaining
- jme3test.model.anim.TestBaseAnimSerialization — build\rgi-existing-example-remaining
- jme3test.model.TestGltfLoading — build\rgi-existing-example-remaining
- jme3test.niftygui.TestNiftyExamples — build\rgi-existing-example-remaining
- jme3test.niftygui.TestNiftyToMesh — build\rgi-existing-example-remaining
- jme3test.post.TestAwtHdrPreview — build\rgi-existing-example-remaining
- jme3test.post.TestDefaultShaderOutput — build\rgi-existing-example-remaining
- jme3test.post.TestFsr2Backend — build\rgi-existing-example-remaining
- jme3test.post.TestMultiplesFilters — build\rgi-existing-example-remaining
- jme3test.post.TestRenderToMemory — build\rgi-existing-example-remaining
- jme3test.post.TestSoftBloom — build\rgi-existing-example-remaining
- jme3test.post.TestSrgbPresentation — build\rgi-existing-example-remaining
- jme3test.post.TestSSAO2 — build\rgi-existing-example-remaining
- jme3test.post.TestUpscaling — build\rgi-existing-example-remaining
- jme3test.scene.TestSceneIteration — build\rgi-existing-example-remaining
- jme3test.scene.TestSceneLoading — build\rgi-existing-example-remaining
- jme3test.sdf.BakePerformanceModels — build\rgi-existing-example-remaining
- jme3test.stress.TestShaderNodesStress — build\rgi-existing-example-remaining
- jme3test.texture.TestShaderImage — build\rgi-existing-example-remaining
- jme3test.tools.TestSaveGame — build\rgi-existing-example-remaining
- jme3test.water.TestPostWater — build\rgi-existing-example-remaining
- jme3test.water.TestPostWaterLake — build\rgi-existing-example-remaining
- jme3test.water.TestSceneWater — build\rgi-existing-example-remaining

Full structured outcomes and raw result locations: [progress JSON](2026-12-12-existing-example-progress.json).
