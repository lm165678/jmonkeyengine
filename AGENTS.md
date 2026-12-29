# Usage documentation

## Required validation for every development change

- Include image consistency and FPS in every development report. Show the
  actual before and after numbers in the reply and the human-readable report.
  For switches include the previous build, new build off and new build on.
  If either measure is inapplicable or blocked, state the reason and what
  remains untested. Never infer visual or performance parity from a build.
- For rendering changes, run TestSDFGI, TestSDFGI2, TestScene5 (ship) and
  JungleFoliage serially at matched settings, camera paths and light angles.
  Include still, moving and rotating-light tests. Check for new flicker.
  Quantify same-frame pixel differences and show where the changes occur,
  with links to captures, difference views and raw measurements.
- Reuse verified baseline artifacts and incremental changes by default.
  Record actual class and shader origins. Use fresh output for each new
  run. Separate warmed timing from image readbacks and profiling. Report
  variability, CPU submission, GPU work and whether presentation was tested.
- Identify both sides of every chart, table and image comparison with the
  implementation revision or verified artifact, feature state and run ID.
  Show the scene, warm-up, capture order, preceding phases and frame index.
  Define each metric, tolerance and denominator. Distinguish same-build
  repeats, version changes and switch changes.
- For a full retest, use a fresh, uniquely identified capture set. Keep
  earlier evidence separate. For history-sensitive rendering, collect
  fresh-process phase controls as well as the original continuous sequence.
  On unexpected differences, retain the outlier, repeat both sides under
  the original conditions, check same-build variation and report unresolved
  discrepancies. Do not substitute a cleaner run or infer a cause from FPS.
- Provide aligned, draggable before/after images with a difference view,
  per-frame and whole-sequence counts, and links to original captures and
  measurements for each case. Before delivery, open the actual local report
  from its plain file path, test the controls and verify the linked assets.
  State any missing coverage or failed checks in the report and reply.
- Reuse the established layout for subsequent reports. For rendering
  comparisons follow `docs/TileBasedShadows-review-20261229/index.html` and
  its stylesheet. Keep 场景, 批次, 同一位置, 对照关系 and 采集进程 in that
  order above the viewer. Keep the three comparison choices in 对照关系,
  with frame navigation, peak and zoom controls on the next row. Use the
  existing menus for new data. Confirm layout changes with the user first.

## Cross-machine handoff

- SDK build ownership: the user builds the SDK. Do not export, build, package,
  install or launch the SDK unless explicitly requested. Engine compilation and
  isolated correctness/visual diagnostics are allowed; they are not SDK builds.

- Startup reading order, including after switching machines: this file ->
  `DEV_HANDOFF.md` -> `RENDERING_QUALITY_ROADMAP.md`. The roadmap contains
  pending rendering and large-world surface-card streaming/performance work.
- For FPS investigations, low-level rendering optimization or engine
  comparisons, remind the user of the roadmap's P0 Windows presentation
  baseline. Separate frame submission, GPU rendering and presentation before
  attributing frame-time differences to the scene.
- For UE4 and Godot implementation comparisons, read the local sources at
  `H:/Sources/UnrealEngine4.27.2` and `H:/Sources/godot-master`; do not use online
  source copies. Check the local version before attributing behavior to a release.
- For SDK work, also read the sibling SDK files below. Its `DEV_HANDOFF.md`
  contains the Lemur/dual-GUI and coding/scene Agent backlog. Remind the user of
  relevant pending items when resuming that area. Plans are not implemented
  features, and a backlog entry alone does not authorize implementation.

- Read `DEV_HANDOFF.md` before continuing development, and read the sibling
  `../jmesdk/AGENTS.md` and `../jmesdk/DEV_HANDOFF.md` for SDK integration work.
- Keep this file for long-lived rules. Update `DEV_HANDOFF.md` when work changes
  the implementation, validation results, remaining issues or next steps, and
  before handing work to another machine. Distinguish tested behavior from plans.
- Record compatible engine/SDK implementation revisions; documentation-only
  commits may follow those revisions. Do not claim a push succeeded until verified.
- Commit handoff documents with the related work. Never store credentials,
  private keys or access tokens in them. Preserve unrelated working-tree changes.
- For new desktop JNI bindings, follow the Bullet distribution model. Build
  per-platform binaries ahead of time, bundle the supported OS and architecture
  variants and licenses, and select the bundled library at runtime. Verify
  completeness at release packaging and record target-specific test coverage.
- User policy (2026-11-24): commit the bridge sources, supported precompiled
  DLL/SO/dylib variants, licenses and pinned checksums to the fork together.
  CI artifacts and ignored build directories alone are insufficient delivery.

## Source documentation

- When adding or changing public APIs, configuration options, or rendering-path
  behavior, update the relevant source comments/Javadoc in the same change.
- Include a complete usage example and explain relevant defaults, fallback behavior,
  switching/restoration steps, and thread/lifecycle requirements. Keep examples
  consistent with the actual implementation.
- For each new feature, include step-by-step usage code in source comments, with
  Chinese explanations such as "第一步：创建 FrameGraph". API descriptions and
  automated tests do not replace these commented usage examples.
- For internal implementation changes, document any affected caller-facing usage;
  do not add redundant examples to unrelated private methods.
- Follow the existing English Javadoc style in engine source files.
- New rendering features must include runnable examples in jme3-examples. Document
  the entry point, required capabilities, key APIs, input controls and automated
  verification command in the example's class Javadoc. Migrate affected existing
  examples when an integration API changes; do not leave obsolete manual setup.
- Prefer material-owned shader declarations in .j3md for application-facing usage.
  Keep explicit source loading/ID registration examples clearly marked as low-level
  extensions, not as the default way to create a Material.
- Keep feature switches in the checked-in .j3md and the matching conditional
  sampling or shading code in GLSL. Do not generate parallel material trees or
  patch shader text from build scripts, diagnostics or runtime code to add a
  feature. Keep the existing DeferredResources custom ShadingModelId assembly.

- Keep independent statements on separate lines. Expand method/control-flow bodies,
  use braces for new conditionals/loops, and format Java/GLSL with four-space
  indentation. Do not compress multiple operations into one line for brevity.
- Keep GBuffer storage names neutral (gbuffer0..4). Document channel meanings in
  each model's writer/decoder; shared code may assume only the shadingId header
  and depth contract, not a universal normal/specular/ambient layout.
- Keep GLSL source/comments ASCII-compatible with the LWJGL 2 upload path.
  Put detailed Chinese shader usage/call-chain explanations in the corresponding
  Java example comments; retain equivalent English explanations in shader files.

## Comment style

- Match the surrounding author style. Keep comments concise and focused on purpose, non-obvious reasons and constraints; avoid template-like narration and redundant descriptions.
