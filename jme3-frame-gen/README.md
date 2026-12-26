# Desktop upscaling

The desktop classpath module `jme3-frame-gen` contains `UpscalingPass`, AMD
shaders, the low-level FSR providers and their Java ServiceLoader registration,
plus the Qualcomm SGSR2 fragment materials. Frame interpolation and ML-based
FSR 4 are unavailable. The engine core, RayFlux and VulkanDrv stay unchanged.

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

The [AMD FSR SDK](https://gpuopen.com/amd-fsr-sdk/) has a separate integration
contract. Native Vulkan dispatch needs VkImage resources in suitable layouts
and a command buffer. The current presentation hook exposes the final image,
not the scene images required at reconstruction. Frame generation additionally
needs a prepare step, UI handling, scheduling and presentation. Merely installing
a custom presenter does not enable interpolation. Do not label the official
analytical fallback as ML upscaling.

## Validation

Run `gradlew :jme3-frame-gen:test` and the examples with the matching
desktop runtime classpath. Remove both flags for OpenGL FSR2 or remove only
`--fsr3` for Vulkan FSR2.

```
java -cp <runtime-classpath> jme3test.post.TestFsr2Backend --vulkan --fsr3
java -cp <runtime-classpath> jme3test.post.TestUpscaling --verify --vulkan --fsr3
java -cp <runtime-classpath> jme3test.post.TestUpscaling --verify --vulkan --sgsr2
java -cp <runtime-classpath> jme3test.post.TestUpscaling --verify --sgsr2
```
