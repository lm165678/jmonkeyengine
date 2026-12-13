# Existing example compatibility checks

`run-example-smoke.py` compiles and launches selected existing no-argument
`SimpleApplication` classes in separate GL/Vulkan processes. It invokes their
constructors and normal application lifecycle, **not their main methods**.
The runner uses fixed simulation time, 320x240 RGBA8, depth24, zero MSAA,
GPU Scene enabled, and RGI bypass. Frames 60, 120 and 180 are compared byte for
byte. Output, source hashes and failures are retained in a new output directory.

Create a JSON file with the engine runtime classpath (including the optional
Vulkan module, shaderc/native dependencies, example dependencies, and testdata):

```json
{
  "java_bin": "C:/path/to/jdk/bin",
  "classpath": "C:/engine/classes;C:/engine/resources;C:/dependencies/*",
  "vm_arguments": ["--enable-native-access=ALL-UNNAMED"],
  "output": "build/example-geometry-check",
  "examples": ["jme3test.material.TestGeometryShader"]
}
```

Run `py -3 tools/rgi/run-example-smoke.py config.json`. Inspect `summary.json`,
including both process outcomes and pixel comparisons. A successful exit alone
does not establish image parity; uniform/blank frames are not a visual pass.
Do not reuse an output directory or overwrite a frozen baseline's classes.
The launcher closes each context before starting another backend.

`-Drgi.example.morphSweep=true` in `vm_arguments` exercises nonzero morph weights
before scene updates instead of the example's default zero weights. Use it only
for a separate morph-update run. Verify that its three images differ from one
another on each API; backend parity on an unchanged object does not validate
morph animation. The ordinary run preserves the original example behavior.

For static examples that asynchronously generate `LightProbe` data, use a
separate `-Drgi.example.awaitReadyProbes=true` run. It waits for existing probes,
warms60frames, then writes labels60/120/180 and logs actual frame numbers.
This changes the capture gate, not probe algorithms. Fixed-frame captures with
different readiness/render paths are not a comparable pair.
`rgi.example.timeoutSeconds` defaults60; the Python launcher's
`process_timeout_seconds` defaults90 and can allow a longer diagnostic.

`run-example-inventory.py` processes a long explicit `examples` list one source
at a time, retaining compilation errors without aborting the remaining list.
It reports RGB and alpha differences separately and retries only process startup
access violations once. Both failures still need baseline/harness classification.
`run-example-main.py` supports original finite mains with backend-specific
arguments/required success markers. Use it for self-terminating verifiers such
as `TestRGIResources --vulkan`, which should not wait for180application frames.
`run-console-examples.py` checks explicit CPU-only mains once; its outcomes are
renderer-independent. `summarize-example-inventory.py` checkpoints the current
inventory and verifies the frozen v67 manifest without changing raw attempts.

This tool does not build or launch the SDK. It does not certify original
main-method configuration, input controls, audio, multiple windows, network or
external-file workflows. Those require dedicated adapters. Examples requiring
MSAA/stencil/multiple views need their own target setup. FPS acceptance requires
separate warmed-up, matched configuration trials and P0 submission/GPU/presentation
measurements; these finite diagnostics are not FPS benchmarks.

`RgiAttachmentReadback` provides a small actual GL/Vulkan resource diagnostic:
RGB8 native readback packing/guards, unset cube/3D sampler compatibility, and
unsigned-byte index upload/reuse/update at indices128/255. Compile it with the
same runtime classpath and run `jme3tools.rgi.RgiAttachmentReadback` with
`-DnativeFolder=<extracted-native-directory>`. Success prints
`RGB_ATTACHMENT_READBACK_OK`, `UNBOUND_SAMPLER_OK` and
`UNSIGNED_BYTE_INDICES_OK`; all four index images must match the other backend,
while changing the source indices must change the rendered image.

A separate `-Drgi.example.hideGui=true` diagnostic hides live GUI timing text;
keep the original captures too. It does not establish GUI or whole-image parity.
The resource diagnostic also prints `ASYNC_BUFFER_SNAPSHOT_OK` after validating
GL/Vulkan snapshot independence from later updates, source deletion, pending
request closure and guarded destination reads.


Original main/context checks use `run-original-main-backends.py config.json` with
examples as objects: `{"name":"jme3test.app.TestApplication","timeout_seconds":60,"startup_only":false}`.
This explicitly selects desktop OpenGL45 or Vulkan and preserves Display/Canvas/
OffscreenSurface requests. A mismatching Vulkan context type is an unsupported
capability, never an offscreen substitute accepted as a window. Dialogs/audio
are disabled. Review error_reported and logs even when the original process
exits0; some examples report errors through application callbacks. Per-entry
runner/source hashes identify diagnostic revisions. Startup timeouts do not
certify interactive or visual behavior. Original window/input validation is separate.

The console runner also supports an explicit entry scope and startup-only limit
for launcher/network diagnostics; they are not CPU or renderer feature passes.
`resume_prepared_directories=true` permits only an intentionally prepared output
tree (defaultfalse); for example create isolated Tank/Boat/Buggy directories
under the LOD-baker result directory so it never writes source testdata. It does
not skip execution or infer success from pre-existing files. The original tangent
example leaves an executor alive; a process timeout after10completed serial/
parallel iterations must retain both facts, not be counted as an ordinary exit0.

`TestRGISdsm` is the runnable native service check: `gradlew :jme3-examples:rgiSdsmSmoke`.
Its Javadoc covers requirements, explicit low-level flush used for comparison,
owner-thread lifecycle and optional native-folder selection. It compares analytic
one/four-cascade results without changing shader assets. This new example is
outside the frozen432-entry denominator. Resource diagnostics additionally test
Depth16/24/32F/24Stencil8 readback and half-float HDR color readback.

First-pass completion and unresolved cases: `docs/validation/2026-12-12-example-inventory-status.md`.
The complete inventory has0unattempted entries, not0unresolved renderer issues.

## Native window, Canvas and tessellation checks

Use an interactive desktop. The window tests change fullscreen mode and the
Canvas test opens a Swing frame. Run one child process at a time. Start from
the same runtime configuration as above, with a new output directory for each
invocation. Include jme3-vulkan, LWJGL Vulkan, SDL, JAWT and lwjgl3-awt.

For `py -3 tools/rgi/run-functional-backends.py config.json`, use these entries
in `examples`.

```json
[
  {"name": "jme3test.app.TestMonitorApp", "scope": "window"},
  {"name": "jme3test.app.TestContextRestart", "scope": "window"},
  {"name": "jme3test.awt.TestCanvas", "scope": "canvas"}
]
```

The window checks exercise the original mains, monitor actions and resize
callbacks. The Canvas check runs the original TestRenderToTexture host. On the
EDT it selects hide/show, removal/reattachment, both tab changes and stop/start.
On the application thread it verifies the scene and counts at least three
successful native presents after each operation. A pass requires the expected
backend, context type, completion marker, normal exit and no application error.
This does not certify physical input, multiple displays or arbitrary DPI settings.

For a separate fixed-scene test, run `run-present-window-check.py` with
`--canvas` and `--vulkan --canvas`. Supply the same compiled TestRGIPresent
fixture to the historical and current runtimes. On Windows compare
`rgi.present.captureNativeClient=true` at default scale and repeat with
`-Dsun.java2d.uiScale=1.0` in both JVMs to isolate AWT scaling. Compare
scene, encoded output and actual client pixels separately. Keep captures and
provider changes out of throughput trials.

For `run-example-smoke.py`, set `examples` to
`["jme3test.material.TestTessellationShader"]`. First run with no overrides.
Then add `-Drgi.example.tessellationSweep=true`, `-Drgi.example.hideGui=true`
and `-Djme.vulkan.retainedGeometry=true` to `vm_arguments`. Check the wireframe
pixel counts for factors 5, 9 and 3, and require exact, nonuniform paired
captures at all three frames. The sweep updates the material on the application
thread. It does not inject keyboard events.
