# Desktop upscaling

The desktop classpath module `jme3-frame-gen` contains `UpscalingPass`, AMD
shaders, the low-level FSR providers and their Java ServiceLoader registration,
plus the Qualcomm SGSR2 fragment materials and the signed AMD Vulkan ML
upscaler. FSR3 frame interpolation is a separate, opt-in display feature.

## Dependencies

```groovy
dependencies {
    implementation project(':jme3-frame-gen')
    implementation project(':jme3-lwjgl3')
    // Add this dependency for Vulkan.
    implementation project(':jme3-vulkan')
}
```

Use matching engine revisions. The new module brings in `jme3-effects`.
Do not mix pre-migration renderer or effects JARs with the split module.
The package names are preserved for existing Java imports and J3O scenes.
Keep these JARs on one classpath and in the same class loader. They share
packages with the existing effects and Vulkan adapters. A shaded build must
merge `META-INF/services` and retain `Common/` resources.

## Viewport setup

```java
import com.jme3.post.FilterPostProcessor;
import com.jme3.post.filters.UpscalingPass;
import com.jme3.texture.Image;

// 第一步：在渲染线程使用浮点、单采样的 FPP。已有 FPP 时复用原实例。
FilterPostProcessor fpp = new FilterPostProcessor(assetManager);
fpp.setFrameBufferFormat(Image.Format.RGBA16F);
fpp.setNumSamples(1);
// 第二步：添加一个超分阶段。默认算法为 FSR1，这里明确指定 FSR2。
UpscalingPass upscale = new UpscalingPass();
upscale.setAlgorithm(UpscalingPass.Algorithm.FSR2);
upscale.setRenderScale(2f / 3f);
fpp.addFilter(upscale);
viewPort.addProcessor(fpp);
// 第三步：需要换算法时在渲染线程切换。FSR3 仅限支持的 Vulkan 后端。
// upscale.setAlgorithm(UpscalingPass.Algorithm.FSR3);
// upscale.setAlgorithm(UpscalingPass.Algorithm.FSR4); // 需先检查 AMD 硬件与驱动。
// upscale.setAlgorithm(UpscalingPass.Algorithm.SGSR2);
// 第四步：切镜时重置历史。关闭时恢复原生尺寸和原有抗锯齿。
// upscale.resetHistory();
// upscale.setEnabled(false);
```

FSR1 runs after tone mapping and spatial AA. FSR2 uses the OpenGL 4.3 or
Vulkan provider. FSR3 selects the Vulkan 3.1.4 upscaler. SGSR2 uses two
GLSL 4.30 draws on OpenGL or Vulkan with filterable RGBA16F. Temporal modes
need float targets, perspective depth and scene motion. Vulkan FSR2/3 need
extended storage image formats. Temporal modes run before tone mapping, bypass ordinary
TAA/FXAA and leave GUI rendering at output resolution. Backend selection
happens on the first active frame. Requesting a missing provider fails
explicitly. For native-resolution projects omit the module and the pass. Existing
scenes referencing this class require the JAR even for a disabled pass.

FSR2 in FPP runs five compute dispatches, followed by denoising RCAS and
alpha restoration in the same output draw. The standalone backend still
runs six dispatches and returns a sharpened texture. The main pass produces
opaque motion by default when enough color attachments are available.
Call `setBasePassOutputsVelocity(false)` to request the separate pass.
Setters, backend lifetime and history resets belong on the render thread.
Switching between temporal algorithms releases the previous GPU state.

## FrameGraph inputs

The FPP pass reads jittered linear scene color plus TemporalScene velocity
(current minus previous unjittered UV, validity in alpha) and the corresponding
non-reversed depth. Use matching render extents for these inputs and for any
optional reactive and composition masks. The pass supplies pixel jitter, camera
parameters, frame interval, render and presentation dimensions and history resets.
The backends retain history. The application does not import previous frames.
FSR3 uses eight compute dispatches and a result draw with source alpha.
This integration uses unit exposure. FSR3 and FSR2 use RCAS sharpness.

SGSR2 uses the [Qualcomm two-pass fragment implementation](https://github.com/SnapdragonGameStudios/snapdragon-gsr/tree/d926f074bcb9d714e179f1ce0fcb9ee2eeb5074e/sgsr/v2/include/glsl_2_pass_fs)
under BSD-3-Clause. The license ships beside the shaders. Convert reads JME
velocity directly, derives depth clipping and rejects invalid or masked history.
Upscale reconstructs linear HDR with a five-tap cross, clamps edge fetches,
retains stationary coverage and falls back to the box estimate for nonpositive
Lanczos sums. The two display-sized targets alternate as output and history.
The source alpha is resampled each frame. This variant ignores RCAS sharpness.
Mobile OpenGL ES, Android and Adreno device performance are untested.

## FSR3 frame generation on Vulkan

Use a native desktop display with direct rendering, one full-window perspective
view, single-sample RGBA16F post-processing, sRGB SDR output, Vulkan 1.3 or
newer and support for extended storage formats. Windows x64 was tested.
Linux and macOS x64/ARM64 are experimental cross-builds. In particular,
MoltenVK device discovery and the required storage features are unverified.
An offscreen editor preview has no display to take over.

```java
// 第一步：在应用启动前设置窗口。这里的 settings 是 AppSettings。
settings.setRenderer(AppSettings.VULKAN_13);
settings.setRgiBypass(true);
settings.setGammaCorrection(true);
settings.setHdrDisplayOutput(false);
// 第二步：在 simpleInitApp 按上面的步骤挂接 FPP，选择 FSR3。
upscale.setAlgorithm(UpscalingPass.Algorithm.FSR3);
// 第三步：将返回对象保存为应用字段。带 guiNode 的场景传入主视口。
fg = Fsr3FrameGeneration.enable(getContext(), upscale, viewPort);
// 没有 UI 时，可改用双参数版本来省掉场景复制。
// fg = Fsr3FrameGeneration.enable(getContext(), upscale);
// 第四步：相机切镜时清除历史。需要关闭插帧时在帧间调用 close。
upscale.resetHistory();
fg.close();
```

Use `com.jme3.renderer.vulkan.Fsr3FrameGeneration` on the context thread
between frames. The binding is runtime-only. Selecting FSR3 alone never loads
the frame-generation library. Installation rejects unsupported configurations
and a display already owned by another provider. Close before changing providers
or switching algorithms. Native presentation resumes at the next display boundary.

While the graph still owns depth and motion, the FSR3 pass records AMD Prepare.
With the three-argument overload a scene processor copies the post-processed
scene before the GUI viewport. CustomPresent supplies that image as
`HUDLessColor` and the finished image as `presentColor`. AMD detects the UI
for the intermediate frame. The engine draws the GUI once. Translucent UI can
have artifacts. A camera cut or resize seeds history with a real frame. Valid
pairs submit the intermediate frame followed by the real one on the presentation
queue. Successful submissions do not measure monitor refreshes or input latency.
With blocking VSync each pair can consume two refresh intervals. A 60 Hz
window can then advance the application at only 30 real frames per second.

Run `gradlew :jme3-examples:fsr3FrameGenerationSmoke` on a compatible desktop.
The interactive example `jme3test.post.TestFsr3FrameGeneration` maps 1, 2 and 3
to native resolution, FSR3 upscaling and FSR3 with interpolation. See the
[native build notes](../jme3-frame-gen-native/README.md) for library provenance.

## FSR4 on Vulkan

Use Windows x86-64, a compatible Radeon GPU or Ryzen APU, AMD Software
26.10.1 or newer and a direct Vulkan 1.2+ renderer. See the
[AMD hardware requirements](https://gpuopen.com/amd-fsr-sdk/). The packaged
[SDK 2.4 signed binaries and license](src/main/resources/Common/FidelityFX/FSR4/windows-x86_64)
come from [AMD commit 7539ae8](https://github.com/GPUOpen-LibrariesAndSDKs/FidelityFX-SDK/tree/7539ae8b6568ad29ed78a753404351daf3b5cca7/Kits/FidelityFX).
The JAR task checks the shipped SHA-256 manifest. On first supported use,
the loader checks the two binaries again in the local user profile under
`~/.jme3/natives/fsr4`. It uses LWJGL's existing native calls and keeps the
libraries loaded for the process lifetime. No network download is required.

```java
// 第一步：在创建窗口前选择 Vulkan。自定义上下文须相应配置 VulkanApiVersion。
settings.setRenderer(com.jme3.system.AppSettings.VULKAN_12);

// 第二步：设备创建后，在设备线程查询当前后端。只在用户请求时查询。
try (var probe = new com.jme3.renderer.vulkan.Fsr4VulkanBackend()) {
    probe.requireSupported(renderer); // 也可用 probe.supports(renderer) 取得布尔值。
}
// 第三步：将前文的超分阶段切换到 FSR4。需要降级时由应用显式选择其他算法。
upscale.setAlgorithm(UpscalingPass.Algorithm.FSR4);
upscale.setEnabled(true);
// 第四步：关闭时用 upscale.setEnabled(false)，视口清理时释放后端。
```

The setter stores the selection so a disabled filter can be deserialized
on another device. The first enabled frame fails with
`UnsupportedOperationException` when ML support is missing. Only an advertised
4.x provider is selected. Context creation rechecks the actual provider ID
and version. The application must explicitly select an alternative such as
FSR3. The SDK disables the unavailable menu item and suspends a saved FSR4
preview while preserving its selection.

An active frame converts unjittered velocity to two channels, folds invalid
motion into the reactive mask, then records AMD commands before tone mapping.
The output is linear RGBA16F with source alpha restored by the output draw.
The renderer finishes preceding worker segments and publishes output writes
for sampling. Native recording may add command segments. It does not submit
or wait per frame. Context destruction follows GPU completion. Explicit
capability checks can inspect the device without ending a pass. An error
after native command recording starts invalidates the stream.

The RTX 5080 diagnostic device offered only 3.1.6 and 2.3.4. Actual 4.x
dispatch, image quality and timing require a supported AMD device.

## Validation

Run `gradlew :jme3-frame-gen:test` and the examples with the matching
desktop runtime classpath. Remove both flags for OpenGL FSR2 or remove only
`--fsr3` for Vulkan FSR2.

```
java -cp <runtime-classpath> jme3test.post.TestFsr2Backend --vulkan --fsr3
java -cp <runtime-classpath> jme3test.post.TestUpscaling --verify --vulkan --fsr3
java -cp <runtime-classpath> jme3test.post.TestUpscaling --verify --vulkan --sgsr2
gradlew :jme3-examples:rgiVulkanNativeComputeSmoke
# Supported AMD device
java -cp <runtime-classpath> jme3test.post.TestUpscaling --verify --vulkan --fsr4
# Unsupported device
java -cp <runtime-classpath> jme3test.post.TestUpscaling --verify --vulkan --expect-fsr4-unavailable
java -cp <runtime-classpath> jme3test.post.TestUpscaling --verify --sgsr2
```
