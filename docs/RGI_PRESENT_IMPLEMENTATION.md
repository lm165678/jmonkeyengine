# Unified presentation implementation and acceptance

User request, 2026-12-12. Engine compilation and isolated native tests are authorized.
The user builds the SDK; do not build, export, install or launch that product.

Latest scoped results: [presentation checkpoint](validation/2026-12-12-present-checkpoint.md).
Core contracts, GL routing, Windows Vulkan Display and AWT Canvas WSI, startup
selection and SDK preferences are implemented. The native Vulkan paths require
SDR and RGIBypass=true. The SDK continues to use its generic AWT host.
The fixed-scene client comparison passes on Display and at 100% Canvas scale.
Default scaled Canvas, Scene6 pixel differences, repeatable throughput, full
editor and broader example acceptance remain open. The custom provider API
allows future integrations. No FSR frame generation is included.
The sections below preserve the initial plan and earlier checkpoints, rather
than declaring those pending statements to be the current implementation state.

## Delivery order

1. Freeze the current OpenGL runtime before presentation changes. Add a common
   RGIPresent/custom-present contract with ownership, resize/replacement, native
   interop and completion rules. Preserve the existing native GL swap/HDR routes.
2. Integrate ordinary GL windows and embedded paths. Run matched old/new images,
   lifecycle and FPS trials. P0 separates application submission, GPU work and
   presentation; report the actual configuration and one-sided10FPS tolerance.
3. Implement actual Vulkan Display creation, surface/swapchain acquisition,
   asynchronous GPU submission/presentation, resize/out-of-date recovery, VSync,
   focus/input, display modes, cleanup and failure handling. No per-frame queue
   idle or CPU readback for native window presentation. Validate actual windows.
4. Revalidate existing examples by their intended behavior. Do not require a
   screenshot from CPU/network/lifecycle tests. Keep shared OpenGL failures,
   diagnostic failures and Vulkan-only failures separate.
5. Add SDK Viewer3D RGI selection next to the render path, displaying OpenGL or
   Vulkan only. Preserve PreviewPanelsContext.previewRenderer(): Windows/Linux
   default GL4.3, macOS default GL3.3 and existing property override. Backend
   replacement must preserve editor state and use correct EDT/render ownership.
6. Add backend and backend-version selection to the application settings dialog.
   Save/restore settings consistently. Unsupported requested Vulkan versions or
   missing optional modules must fail explicitly rather than silently use GL.

## Local reference and extension boundaries

Local Unreal Engine M:/Sources/unrealengine5 is5.6.1 (Engine/Build/Build.version).
Read FRHICustomPresent in RHIResources.h, VulkanViewport::Present and the local
FSR3 FFXFrameInterpolationCustomPresent implementation. Reference architectural
responsibilities only; do not copy implementation into the differently licensed
engine. This task provides extension points, not an FSR3/FSR4 integration claim.

Custom presentation needs an explicit native-present decision, lifecycle and
back-buffer generation notifications, owned-thread/native-context requirements,
safe borrowed native handles, and a way to replace the presentation implementation
without corrupting acquire/submit/present synchronization. Rendered-frame cadence
must remain distinguishable from displayed/generated-frame cadence. Providers
must have correct resource retirement and supported switching/restoration rules.

## Current evidence before implementation

- Vulkan currently has only VulkanOffscreenContext; no vkCreateSwapchainKHR or
  vkQueuePresentKHR implementation. Stage4 is incomplete.
- GL native window swap is SDL_GL_SwapWindow in LwjglWindow. Canvas and HDR have
  their own native presentation routes; unified routing must account for them.
- Latest engine/examples compile and51Vulkan texture/resource regression tests
  pass before this presentation task. Frozen v67 must remain unchanged.
- New purpose-audit tool exists. RgiFunctionalMain.java is drafted but has NOT
  been compiled or run; it must not count as functional acceptance. Functional
  reruns are sequenced after real presentation support per the user's request.

## Acceptance record

No unified RGIPresent implementation, Vulkan window presentation, SDK switcher
or new startup version selector has been accepted yet. Record implementation
and validation results here as work proceeds; retain all failed attempts.

## 2026-12-12 implementation checkpoint

- User requires v67, not v71. Recorder source restored and7compiled classes proven
  identical to frozen v67;52compatibility regressions pass. Source proof is in
  build/rgi-v67-recorder-source-proof. No unrelated workspace reset.
- Core contracts implemented;7focused Java tests pass. GL window/HDR/Canvas swap
  routing and fixture compile. First9scene images match; lifecycle callbacks pass.
- Screen capture via Robot was invalid due to DPI coordinates and discarded.
  Native front-buffer diagnostic replaces it and remains to compile/run.
- GL FPS, resize/fullscreen/HDR/Canvas, real Vulkan presentation and SDK/dialog
  integration remain unaccepted/unimplemented as applicable. Continue work.

## Native window evidence, still incomplete

See the top2026-12-12DEV_HANDOFF checkpoint for exact run directories and scope.
Actual Vulkan WSI1.0/1.3, custom ownership release/restoration and MSAA/resize
fixtures run. The unchanged Blit material performs native SDR conversion;
RGBA16F linear scene composition avoids conflating scene and display output.
No-MSAA encoded Vulkan output matches GL native front bytes. Vulkan compositor
output, full HDR/Canvas/fullscreen/input/error coverage and final FPS are pending.
AppSettings/startup RGI+version selection implemented;25focused tests pass.
SDK switcher and purpose-specific example reruns are still outstanding.
The v67 recorder source remains exact; no v71 snapshot pool was reintroduced.
