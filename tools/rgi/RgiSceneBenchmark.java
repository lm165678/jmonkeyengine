/*
 * Copyright (c) 2009-2026 jMonkeyEngine
 * All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are
 * met:
 *
 * * Redistributions of source code must retain the above copyright
 *   notice, this list of conditions and the following disclaimer.
 *
 * * Redistributions in binary form must reproduce the above copyright
 *   notice, this list of conditions and the following disclaimer in the
 *   documentation and/or other materials provided with the distribution.
 *
 * * Neither the name of 'jMonkeyEngine' nor the names of its contributors
 *   may be used to endorse or promote products derived from this software
 *   without specific prior written permission.
 *
 * THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS
 * "AS IS" AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED
 * TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR
 * PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER OR
 * CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL,
 * EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO,
 * PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR
 * PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF
 * LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING
 * NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS
 * SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
 */
package jme3tools.rgi;

import com.jme3.app.SimpleApplication;
import com.jme3.app.DetailedProfiler;
import com.jme3.app.LostFocusBehavior;
import com.jme3.asset.plugins.FileLocator;
import com.jme3.profile.*;
import com.jme3.renderer.*;
import com.jme3.renderer.queue.RenderQueue.Bucket;
import com.jme3.scene.Spatial;
import com.jme3.system.*;
import com.jme3.texture.Image;
import com.jme3.util.BufferUtils;
import java.awt.image.BufferedImage;
import java.nio.file.*;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.*;
import javax.imageio.ImageIO;

/**
 * Fixed-scene migration diagnostic compiled against both baseline and candidate.
 * Run tools/verify-rgi-parity.ps1 with an asset root, native directory and dependency
 * classpath. It never saves the source scene or builds/starts the SDK.
 *
 * <p>The fixed timer keeps animation/exposure inputs repeatable; System.nanoTime
 * measures actual wall time. The historical cpu_submit column measures the
 * application callback: direct mode includes driver stalls, whereas recorded
 * mode measures GameThread preparation and excludes RGIThread native execution.
 * It must not be used as device submission timing in recorded mode. Platform gap
 * and GPU-duration reciprocals are not overall FPS. RESULT frame reports the
 * reciprocal median frame interval; THROUGHPUT reports frames / wall-clock time.
 * Optional {@code -DcompletionTiming=true} samples the existing GPU-completion
 * counter at both measurement boundaries, without adding frame waits or fences.
 * It requires the two-thread LWJGL context and is off by default. Completion is
 * observed by the device pump, so short-window counts can lag production.
 * Platform gap is the time outside the application callback, not an isolated
 * swap measurement.
 * GPU elapsed queries exclude presentation work after the application callback.
 * Optional {@code -DgpuTiming=false} disables only the whole-frame GPU queries.
 * Their native calls can split command buffers and affect scheduling. Use the
 * same setting on both backends; retain a separate gpuTiming=true diagnostic for
 * GPU durations. The default remains true for compatibility with prior results.
 * 第一步：保持 gpuTiming=true 采集 GPU 分项；第二步：两端均用 false 测吞吐。
 * 第三步：两组均保留像素对照，不能跨不同计时设置直接比较 FPS。
 * For an offscreen two-thread comparison, pass {@code -DswapBuffers=false} to
 * both processes: the current offscreen recorder does not swap a hidden window.
 * The property defaults to true for compatibility with prior diagnostic runs.
 * {@code -DgpuSceneBindless=false} isolates conventional sampler binding costs;
 * it is a separate diagnostic and does not replace default-feature acceptance.
 * Readback and image encoding happen after the measured frame interval.
 * Optional {@code -DminimumWarmupSeconds=180} continuously renders for at least
 * that wall-clock duration after initialization, before the ordinary warmup
 * frames and measurement. Default0 preserves earlier runs. During this extra
 * phase the fixed simulation clock stays at zero; the camera still exercises
 * its motion path. The usual deterministic frame/time sequence then starts,
 * followed by the configured warmup frames to settle temporal resources. This
 * option is intended for the static Scene6/DrawStress fixtures, not animation
 * correctness. WARMUP_WALL_DONE records elapsed time and actual rendered frames.
 * 第一步：四个版本统一设置 minimumWarmupSeconds=180；第二步：保留相同 warmup、
 * samples 和相机参数；第三步：核对 WARMUP_WALL_DONE 后才使用 THROUGHPUT。
 * Optional {@code -DdiagnosticCameraMotion=0.125} moves the camera horizontally
 * by that many world units using a deterministic frame-based sine. Default0
 * preserves the stationary baseline. Use the same amplitude/frame counts on
 * both backends to test parameter-cache misses without changing shader logic.
 * WORKLOAD and GPU_SCENE counters are also sampled after timing. The recording
 * facade's statistics cover producer submissions only; native-only pass work is
 * not included, so those counters are not equivalent to direct driver counters.
 * Optional thread CPU timing distinguishes runnable CPU work from wall-clock
 * waits; its native timer calls add diagnostic overhead and default to disabled.
 * On Windows the observed values may be quantized (for example 0/15.625 ms).
 * Inspect accumulated CPU time over the whole interval rather than individual
 * zero-valued samples. It includes native driver CPU work, excludes other JVM
 * threads, and does not establish zero submission cost or isolate Java overhead.
 * {@code -DallocationTiming=true} separately reports exact application-thread
 * heap allocation totals (disabled by default). This diagnostic excludes device
 * thread/native allocation and must not replace uninstrumented FPS runs.
 *
 * <p>Backend selection defaults to OpenGL. The optional native Vulkan context
 * supports direct offscreen execution and native Display presentation. Display
 * uses the standard Vulkan renderer selection; offscreen retains reflection so
 * the harness remains usable with older isolated backends. Compare identical
 * context types and swap settings. Bindless capability/fallback remains a
 * separate acceptance item; do not infer native bindless support from startup.
 * The Vulkan module and its native dependencies must be on the classpath.
 * {@code -DexplicitTarget=true} is an additional diagnostic that directs both
 * renderers to a linear RGBA8/Depth24 framebuffer. It isolates differences in
 * native default targets and does not replace default-output acceptance.
 * {@code -DsceneServices=false} disables automatic scene services for isolation
 * only; the default is true and full-scene acceptance must keep them enabled.
 * {@code -DdiagnosticMaterialTextures=noAnisotropy|noMips|suppliedMips} isolates
 * loaded Geometry material textures. Default {@code unchanged} does nothing.
 * noMips preserves nearest/bilinear filtering while disabling mip selection and
 * anisotropy. suppliedMips gives both backends the same CPU-generated chain for
 * supported images that lack one; it preserves sampler settings. These modes
 * do not change generated GI/shadow/postprocess textures or explicit shader LODs,
 * and are not fixes or final image/FPS acceptance. Changed/skipped counts are logged.
 * {@code -DdiagnosticPostFilters=none} disables filters from loaded WorldSettings
 * in memory only. A comma-separated list of simple filter class names retains
 * those filters; {@code unchanged} (default) preserves the serialized chain.
 * Both APIs must use the same list. This isolates postprocessing; removing tone
 * mapping changes the output and cannot count as full-scene image acceptance.
 * {@code -DdiagnosticPixelRays=x:y,x:y} logs CPU mesh intersections for bottom-left
 * image coordinates at capture time. It does not evaluate shader alpha discard,
 * deformation or GPU visibility and is only a way to locate candidate geometry.
 * {@code -DdiagnosticDisableNormalMaps=true} removes NormalMap material inputs
 * in memory before rendering (default false). Use on both APIs only to isolate
 * surface-normal effects; it is not equivalent-quality acceptance.
 * {@code -DdiagnosticPbrDebugMode=1} selects the material's existing DebugValuesMode
 * where declared (1 displays surface normals). Omit to preserve saved materials.
 * This uses the authored debug branch; no shader source is modified.
 * {@code -DdiagnosticDisableAlphaDiscard=true} sets existing alpha thresholds to
 * zero in memory (default false) to isolate implicit derivatives after discard.
 * It changes cutout coverage and cannot count as equivalent scene acceptance.
 * The diagnostic still applies the scene's winning Start camera once, to retain
 * the same viewpoint as the normal scene-service run.
 * {@code -DdiagnosticDisableFog=true} disables only loaded WorldSettings fog
 * for isolation; default false. It never saves the modified scene. FOG output
 * reports backend support and whether the viewport allocated its fog depth.
 * This diagnostic cannot replace normal fog-enabled acceptance.
 * {@code -DdiagnosticDisableShadows=true} disables the viewport ShadowManager
 * for isolation; default false. Explicit legacy shadow processors are unaffected.
 * Lights, fog, postprocessing and source assets remain unchanged. The final
 * SHADOW_BATCH line reports the manager state and indirect caster count.
 * 第一步：不带该参数运行阴影开启基线；第二步：两种后端都设为 true；
 * 第三步：删除该参数恢复完整场景，按相同相机和帧数交错对照。
 * {@code -DdiagnosticFrozenDraws=true} captures complete prepared Vulkan draw
 * records after frame64 and replays them before Material preparation. It requires
 * the static independent-draw fixture, Forward, preparedDraws=true, no camera
 * motion and warmup>=128. It uses VulkanFrozenDrawReplay from the tools sources.
 * Culling, sorting, native resource checks and all draws remain; immutable inputs
 * deliberately avoid production invalidation costs. This estimates the benefit
 * of early CPU draw caching, not VkCommandBuffer reuse or dynamic-scene acceptance.
 * {@code -DdiagnosticPassTiming=true} replaces the whole-frame GPU query with
 * DetailedProfiler segments and writes exclusive CPU/GPU averages to
 * {@code output-passes.csv}. Extra queries can split backend render passes;
 * these instrumented timings are for bottleneck isolation, not FPS acceptance.
 * {@code -DdiagnosticUniforms=true} prints the last submitted shader's uniform
 * locations and Vulkan packing members after timing. It defaults to false and
 * is intended for simple Draw fixtures; it does not enumerate every scene shader.
 * <pre>
 * // 第一步：用相同资源、相机、分辨率和采样数运行 OpenGL 基线。
 * // -Dbackend=opengl -DrgiBypass=true -DswapBuffers=false -DgpuSceneBindless=false
 * // 第二步：保持上述参数，只把 backend 改为 vulkan，并使用不同 output 文件。
 * // 第三步：比较 rgba、THROUGHPUT 和 CPU/GPU 分项；离屏结果不代表呈现性能。
 * // 第四步：单独开启 diagnosticPassTiming 定位 Pass 开销，验收时关闭并重新运行。
 * </pre>
 */
public final class RgiSceneBenchmark extends SimpleApplication implements AppProfiler {
    private static final int WARMUP = Integer.getInteger("warmup", 1000);
    private static final double MINIMUM_WARMUP_SECONDS = Double.parseDouble(
            System.getProperty("minimumWarmupSeconds", "0"));
    private static final int SAMPLES = Integer.getInteger("samples", 1200);
    private static final boolean GPU_TIMING = Boolean.parseBoolean(System.getProperty("gpuTiming", "true"));
    private static final boolean THREAD_CPU = Boolean.getBoolean("threadCpuTiming");
    private static final boolean ALLOCATION_TIMING = Boolean.getBoolean("allocationTiming");
    private static final boolean WINDOW_TIMING = Boolean.getBoolean("windowTiming");
    private static final boolean RGI_BYPASS = Boolean.parseBoolean(System.getProperty("rgiBypass", "true"));
    private static final boolean COMPLETION_TIMING = Boolean.getBoolean("completionTiming");
    private final DetailedProfiler passProfiler = Boolean.getBoolean("diagnosticPassTiming")
            ? new DetailedProfiler() : null;
    private final float cameraMotion = Float.parseFloat(System.getProperty("diagnosticCameraMotion", "0"));
    private com.jme3.math.Vector3f cameraMotionOrigin;
    private final com.jme3.math.Vector3f cameraMotionLocation = new com.jme3.math.Vector3f();
    private java.lang.reflect.Method completedFrameMethod;
    private long completedBefore;
    private long completedAfter;
    private final double[] frames = new double[SAMPLES];
    private final double[] cpu = new double[SAMPLES];
    private final double[] platform = new double[SAMPLES];
    private final double[] gpu = new double[SAMPLES];
    private final double[] threadCpu = THREAD_CPU ? new double[SAMPLES] : null;
    private final BenchmarkFrameEvent frameEvent = new BenchmarkFrameEvent();
    private final java.lang.management.ThreadMXBean threadBean = THREAD_CPU
            ? java.lang.management.ManagementFactory.getThreadMXBean() : null;
    private int[] queries;
    private final int[] queryFrames = new int[32];
    private int frame;
    private long wallWarmupStart;
    private int wallWarmupFrames;
    private boolean wallWarmupDone = MINIMUM_WARMUP_SECONDS == 0;
    private int gpuCount;
    private long begin;
    private long end;
    private long threadBegin;
    private long allocatedBegin;
    private long allocatedBytes;
    private final com.sun.management.ThreadMXBean allocationBean = ALLOCATION_TIMING
            ? (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean() : null;
    private boolean measuringGpu;
    private int expectedIndependentDraws;
    private Object frozenDraws;
    private WindowTiming windowTiming;
    private final Path output = Path.of(System.getProperty("output"));

    public static void main(String[] args) throws Exception {
        Path natives = Path.of(System.getProperty("nativeFolder", "build/rgi-verification/natives")).toAbsolutePath();
        Files.createDirectories(natives);
        NativeLibraryLoader.setCustomExtractionFolder(natives.toString());
        NativeLibraryLoader.setExtractNativeLibraries(false);
        System.setProperty("org.lwjgl.librarypath", natives.toString());
        RgiSceneBenchmark app = new RgiSceneBenchmark();
        AppSettings settings = new AppSettings(true);
        String backend = System.getProperty("backend", "opengl");
        if (backend.equals("vulkan")) {
            if (!RGI_BYPASS) {
                throw new IllegalArgumentException("Vulkan benchmark currently requires direct execution");
            }
            if (Boolean.getBoolean("display")) {
                settings.setRenderer(System.getProperty("vulkanRenderer", "Vulkan-1.0"));
            } else {
                if (Boolean.parseBoolean(System.getProperty("swapBuffers", "true"))) {
                    throw new IllegalArgumentException("Offscreen comparisons require swapBuffers=false");
                }
                settings.setCustomRenderer(Class.forName("com.jme3.renderer.vulkan.VulkanOffscreenContext")
                        .asSubclass(JmeContext.class));
            }
        } else if (backend.equals("opengl")) {
            settings.setRenderer(AppSettings.LWJGL_OPENGL45);
        } else {
            throw new IllegalArgumentException("Unknown benchmark backend: " + backend);
        }
        // Keep this harness compilable against baseline revisions lacking the new accessors.
        settings.putBoolean("RgiBypass", RGI_BYPASS);
        settings.putInteger("RgiImageBudgetMiB", Integer.getInteger("rgiImageBudgetMiB", 2048));
        settings.putInteger("RgiVertexBudgetMiB", Integer.getInteger("rgiVertexBudgetMiB", 64));
        settings.setResolution(Integer.getInteger("width", 2560), Integer.getInteger("height", 1440));
        settings.setWindowSize(Integer.getInteger("width", 2560), Integer.getInteger("height", 1440));
        settings.setFullscreen(Boolean.getBoolean("fullscreen"));
        settings.setGammaCorrection(true);
        settings.setGpuSceneEnabled(Boolean.parseBoolean(System.getProperty("gpuScene", "true")));
        settings.putBoolean("GpuSceneBindless", Boolean.parseBoolean(System.getProperty("gpuSceneBindless", "true")));
        settings.setVSync(false);
        settings.setSwapBuffers(Boolean.parseBoolean(System.getProperty("swapBuffers", "true")));
        settings.setFrameRate(-1);
        settings.setAudioRenderer(null);
        settings.setTitle("RGI parity diagnostic");
        app.setSettings(settings);
        app.setShowSettings(false);
        app.setLostFocusBehavior(LostFocusBehavior.Disabled);
        app.start(Boolean.getBoolean("display") ? JmeContext.Type.Display : JmeContext.Type.OffscreenSurface);
    }

    @Override
    public void handleError(String message, Throwable error) {
        System.err.println(message);
        if (error != null) {
            error.printStackTrace();
        }
        System.exit(2);
    }

    private void applyPostFilterDiagnostic(Spatial scene) {
        String selection = System.getProperty("diagnosticPostFilters", "unchanged");
        if (selection.equals("unchanged")) {
            return;
        }
        Set<String> retained = new java.util.HashSet<>(java.util.Arrays.asList(selection.split(",")));
        scene.depthFirstTraversal(spatial -> {
            for (int i = 0; i < spatial.getNumControls(); i++) {
                com.jme3.scene.control.Control control = spatial.getControl(i);
                if (!(control instanceof com.jme3.post.WorldSettings)) {
                    continue;
                }
                com.jme3.post.WorldSettings settings = (com.jme3.post.WorldSettings) control;
                try {
                    com.jme3.post.FilterPostProcessor processor = settings.createPostProcessor(assetManager);
                    if (processor == null) {
                        continue;
                    }
                    for (com.jme3.post.Filter filter : processor.getFilterList()) {
                        boolean enabled = filter.isEnabled() && retained.contains(filter.getClass().getSimpleName());
                        filter.setEnabled(enabled);
                        System.out.println("POST_FILTER_DIAGNOSTIC type=" + filter.getClass().getSimpleName()
                                + " enabled=" + enabled + " acceptance=false");
                    }
                    settings.setPostProcessing(processor, settings.getEditorOptions());
                } catch (java.io.IOException failure) {
                    throw new IllegalStateException("Cannot isolate saved postprocessing", failure);
                }
            }
        });
    }

    private void logDiagnosticPixelRays() {
        String points = System.getProperty("diagnosticPixelRays", "");
        if (points.isEmpty()) {
            return;
        }
        for (String point : points.split(",")) {
            String[] coordinates = point.split(":");
            com.jme3.math.Vector2f pixel = new com.jme3.math.Vector2f(
                    Integer.parseInt(coordinates[0]) + 0.5f, Integer.parseInt(coordinates[1]) + 0.5f);
            com.jme3.math.Vector3f origin = cam.getWorldCoordinates(pixel, 0);
            com.jme3.math.Vector3f direction = cam.getWorldCoordinates(pixel, 1).subtractLocal(origin).normalizeLocal();
            com.jme3.collision.CollisionResults results = new com.jme3.collision.CollisionResults();
            rootNode.collideWith(new com.jme3.math.Ray(origin, direction), results);
            Set<com.jme3.scene.Geometry> seen = Collections.newSetFromMap(new IdentityHashMap<>());
            for (com.jme3.collision.CollisionResult result : results) {
                com.jme3.scene.Geometry geometry = result.getGeometry();
                if (!seen.add(geometry)) {
                    continue;
                }
                System.out.println("PIXEL_RAY point=" + point + " geometry=" + geometry.getName()
                        + " distance=" + result.getDistance() + " material=" + geometry.getMaterial().getName()
                        + " alphaDiscard=" + geometry.getMaterial().getParam("AlphaDiscardThreshold"));
                if (seen.size() == 4) {
                    break;
                }
            }
        }
    }

    private void applyMaterialTextureDiagnostic(Spatial scene) {
        String mode = System.getProperty("diagnosticMaterialTextures", "unchanged");
        if (mode.equals("unchanged")) {
            return;
        }
        if (!mode.equals("noAnisotropy") && !mode.equals("noMips") && !mode.equals("suppliedMips")) {
            throw new IllegalArgumentException("Unknown material texture diagnostic: " + mode);
        }
        Set<com.jme3.texture.Texture> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        Map<Image, Image> replacements = new IdentityHashMap<>();
        int[] counts = new int[3];
        Map<String, Integer> skipReasons = new java.util.TreeMap<>();
        if (!mode.equals("suppliedMips")) {
            renderer.setDefaultAnisotropicFilter(1);
        }
        scene.depthFirstTraversal(spatial -> {
            if (!(spatial instanceof com.jme3.scene.Geometry)) {
                return;
            }
            com.jme3.material.Material material = ((com.jme3.scene.Geometry) spatial).getMaterial();
            if (material == null) {
                return;
            }
            for (com.jme3.material.MatParam parameter : material.getParams()) {
                if (!(parameter.getValue() instanceof com.jme3.texture.Texture)) {
                    continue;
                }
                com.jme3.texture.Texture texture = (com.jme3.texture.Texture) parameter.getValue();
                if (!seen.add(texture)) {
                    continue;
                }
                counts[0]++;
                if (mode.equals("suppliedMips")) {
                    Image source = texture.getImage();
                    String reason = !texture.getMinFilter().usesMipMapLevels() ? "samplerNoMips"
                            : source == null ? "noImage" : source.hasMipmaps() ? "alreadySupplied"
                            : !com.jme3.util.MipMapGenerator.canGenerateMipmaps(source) ? "unsupportedCpuFormat" : null;
                    if (reason != null) {
                        counts[2]++;
                        skipReasons.merge(reason, 1, Integer::sum);
                        continue;
                    }
                    Image replacement = replacements.get(source);
                    if (replacement == null) {
                        replacement = source.clone();
                        com.jme3.util.MipMapGenerator.generateMipMaps(replacement,
                                renderer.isLinearizeSrgbImages(), false);
                        replacements.put(source, replacement);
                    }
                    texture.setImage(replacement);
                    counts[1]++;
                } else {
                    texture.setAnisotropicFilter(1);
                    if (mode.equals("noMips") && texture.getMinFilter().usesMipMapLevels()) {
                        String filter = texture.getMinFilter().name();
                        texture.setMinFilter(filter.startsWith("Nearest")
                                ? com.jme3.texture.Texture.MinFilter.NearestNoMipMaps
                                : com.jme3.texture.Texture.MinFilter.BilinearNoMipMaps);
                    }
                    counts[1]++;
                }
            }
        });
        System.out.println("MATERIAL_TEXTURE_DIAGNOSTIC mode=" + mode + " unique=" + counts[0]
                + " changed=" + counts[1] + " skipped=" + counts[2]
                + " skipReasons=" + skipReasons + " acceptance=false");
    }

    @Override
    public void simpleInitApp() {
        if (!Double.isFinite(MINIMUM_WARMUP_SECONDS) || MINIMUM_WARMUP_SECONDS < 0) {
            throw new IllegalArgumentException("minimumWarmupSeconds must be finite and nonnegative");
        }
        getSceneServices().setEnabled(Boolean.parseBoolean(System.getProperty("sceneServices", "true")));
        if (Boolean.getBoolean("explicitTarget")) {
            com.jme3.texture.FrameBuffer target = new com.jme3.texture.FrameBuffer(cam.getWidth(), cam.getHeight(), 1);
            target.addColorTarget(com.jme3.texture.FrameBuffer.FrameBufferTarget.newTarget(Image.Format.RGBA8));
            target.setDepthTarget(com.jme3.texture.FrameBuffer.FrameBufferTarget.newTarget(Image.Format.Depth24));
            target.setSrgb(false);
            renderer.setMainFrameBufferOverride(target);
            renderer.setFrameBuffer(null);
        }
        if (!RGI_BYPASS) {
            try {
                Object active = renderer.getClass().getMethod("getRGI").invoke(renderer);
                if (!active.getClass().getSimpleName().equals("LegacyRecordingBackend")) {
                    throw new IllegalStateException("Requested recording path is not active: " + active.getClass().getName());
                }
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException("This revision does not expose the requested RGI recording path", failure);
            }
        }
        System.out.println("EXECUTION backend=" + System.getProperty("backend", "opengl")
                + " rgiBypass=" + RGI_BYPASS + " applicationThread=" + Thread.currentThread().getName());
        if (COMPLETION_TIMING) {
            try {
                completedFrameMethod = context.getClass().getMethod("getRgiCompletedFrameCount");
                if (RGI_BYPASS || completedFrames() < 0) {
                    throw new IllegalStateException("Completion timing requires the active two-thread context");
                }
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException("This context lacks GPU completion accounting", failure);
            }
        }
        if (WINDOW_TIMING) {
            windowTiming = new WindowTiming(context);
        }
        if (THREAD_CPU) {
            if (!threadBean.isCurrentThreadCpuTimeSupported()) {
                throw new UnsupportedOperationException("Current-thread CPU timing unavailable");
            }
            threadBean.setThreadCpuTimeEnabled(true);
        }
        assetManager.registerLocator(System.getProperty("assetRoot"), FileLocator.class);
        Spatial scene = assetManager.loadModel(System.getProperty("scene", "Scenes/TestScene8.j3o"));
        if (Boolean.getBoolean("diagnosticDisableAlphaDiscard")) {
            Set<com.jme3.material.Material> changed = Collections.newSetFromMap(new IdentityHashMap<>());
            scene.depthFirstTraversal(spatial -> {
                if (spatial instanceof com.jme3.scene.Geometry) {
                    com.jme3.material.Material material = ((com.jme3.scene.Geometry) spatial).getMaterial();
                    if (material != null && material.getParam("AlphaDiscardThreshold") != null
                            && changed.add(material)) {
                        material.setFloat("AlphaDiscardThreshold", 0f);
                    }
                }
            });
            System.out.println("ALPHA_DISCARD_DIAGNOSTIC changedMaterials=" + changed.size() + " acceptance=false");
        }
        if (System.getProperty("diagnosticPbrDebugMode") != null) {
            int mode = Integer.parseInt(System.getProperty("diagnosticPbrDebugMode"));
            Set<com.jme3.material.Material> changed = Collections.newSetFromMap(new IdentityHashMap<>());
            scene.depthFirstTraversal(spatial -> {
                if (spatial instanceof com.jme3.scene.Geometry) {
                    com.jme3.material.Material material = ((com.jme3.scene.Geometry) spatial).getMaterial();
                    if (material != null && material.getMaterialDef().getMaterialParam("DebugValuesMode") != null
                            && changed.add(material)) {
                        material.setInt("DebugValuesMode", mode);
                    }
                }
            });
            System.out.println("PBR_DEBUG_DIAGNOSTIC mode=" + mode + " changedMaterials=" + changed.size()
                    + " acceptance=false");
        }
        if (Boolean.getBoolean("diagnosticDisableNormalMaps")) {
            Set<com.jme3.material.Material> changed = Collections.newSetFromMap(new IdentityHashMap<>());
            scene.depthFirstTraversal(spatial -> {
                if (spatial instanceof com.jme3.scene.Geometry) {
                    com.jme3.material.Material material = ((com.jme3.scene.Geometry) spatial).getMaterial();
                    if (material != null && material.getParam("NormalMap") != null && changed.add(material)) {
                        material.clearParam("NormalMap");
                    }
                }
            });
            System.out.println("NORMAL_MAP_DIAGNOSTIC changedMaterials=" + changed.size() + " acceptance=false");
        }
        applyMaterialTextureDiagnostic(scene);
        applyPostFilterDiagnostic(scene);
        rootNode.attachChild(scene);
        if (Boolean.getBoolean("diagnosticDisableShadows")) {
            renderManager.getShadowManager(viewPort).setEnabled(false);
        }
        if (Boolean.getBoolean("diagnosticDisableFog")) {
            scene.depthFirstTraversal(spatial -> {
                for (int i = 0; i < spatial.getNumControls(); i++) {
                    com.jme3.scene.control.Control control = spatial.getControl(i);
                    if (control instanceof com.jme3.post.WorldSettings) {
                        ((com.jme3.post.WorldSettings) control).setVolumetricFogEnabled(false);
                    }
                }
            });
        }
        if (!getSceneServices().isEnabled()) {
            com.jme3.scene.Start[] selected = new com.jme3.scene.Start[1];
            rootNode.updateGeometricState();
            scene.depthFirstTraversal(spatial -> {
                if (spatial instanceof com.jme3.scene.Start) {
                    com.jme3.scene.Start start = (com.jme3.scene.Start) spatial;
                    if (selected[0] == null || start.getPriorityId() >= selected[0].getPriorityId()) {
                        selected[0] = start;
                    }
                }
            });
            if (selected[0] != null) {
                selected[0].positionCamera(cam);
            }
        }
        Integer diagnosticDraws = scene.getUserData("rgi.diagnostic.expectedDraws");
        if (diagnosticDraws != null) {
            if (diagnosticDraws <= 0 || Boolean.parseBoolean(System.getProperty("gpuScene", "true"))) {
                throw new IllegalArgumentException("Independent Draw fixtures require a positive count and gpuScene=false");
            }
            expectedIndependentDraws = diagnosticDraws;
            getSceneServices().setEnabled(false);
            cam.setParallelProjection(true);
            cam.setFrustum(.1f, 100, -7, 7, 4, -4);
            cam.setLocation(new com.jme3.math.Vector3f(0, 0, 10));
            cam.lookAt(com.jme3.math.Vector3f.ZERO, com.jme3.math.Vector3f.UNIT_Y);
        }
        renderManager.setRenderPath(RenderPath.valueOf(System.getProperty("path", "TiledDeferredGPU")));
        setDisplayFps(false);
        setDisplayStatView(false);
        if (expectedIndependentDraws != 0) {
            renderer.getStatistics().setEnabled(true);
        }
        if (flyCam != null) {
            flyCam.setEnabled(false);
        }
        if (passProfiler != null) {
            passProfiler.setRenderer(renderer);
        } else if (GPU_TIMING) {
            queries = renderer.generateProfilingTasks(queryFrames.length);
        }
        System.out.println("GPU_TIMING enabled=" + GPU_TIMING + " passTiming=" + (passProfiler != null));
        Arrays.fill(queryFrames, -1);
        setAppProfiler(this);
        setTimer(new com.jme3.system.Timer() {
            private long ticks;
            public long getTime() {
                return ticks;
            }
            public long getResolution() {
                return 60;
            }
            public float getFrameRate() {
                return 60;
            }
            public float getTimePerFrame() {
                return 1f / 60f;
            }
            public void update() {
                if (wallWarmupDone) {
                    ticks++;
                }
            }
            public void reset() {
                ticks = 0;
            }
        });
        System.out.println("RENDERER " + renderer.getClass().getName());
        wallWarmupStart = System.nanoTime();
    }

    @Override
    public void appStep(AppStep step) {
        if (passProfiler != null) {
            passProfiler.appStep(step);
        }
        if (step == AppStep.RenderFrame && expectedIndependentDraws != 0) {
            // The hidden StatsView resets this flag during guiNode logical update.
            renderer.getStatistics().setEnabled(true);
        }
        if (step == AppStep.BeginFrame) {
            long now = System.nanoTime();
            if (!wallWarmupDone && now - wallWarmupStart >= MINIMUM_WARMUP_SECONDS * 1e9) {
                wallWarmupDone = true;
                System.out.printf(Locale.ROOT, "WARMUP_WALL_DONE seconds=%.3f rendered_frames=%d remaining_warmup_frames=%d%n",
                        (now - wallWarmupStart) / 1e9, wallWarmupFrames, WARMUP);
            }
            if (COMPLETION_TIMING && frame == WARMUP) {
                completedBefore = completedFrames();
            } else if (COMPLETION_TIMING && frame == WARMUP + SAMPLES) {
                completedAfter = completedFrames();
            }
            int index = frame - WARMUP - 1;
            if (index >= 0 && index < SAMPLES) {
                frames[index] = (now - begin) / 1e6;
                platform[index] = (now - end) / 1e6;
                if (windowTiming != null) {
                    windowTiming.sample(index, begin, end);
                }
            }
            begin = now;
            if (THREAD_CPU) {
                threadBegin = threadBean.getCurrentThreadCpuTime();
            }
            if (ALLOCATION_TIMING) {
                if (!allocationBean.isThreadAllocatedMemorySupported()
                        || !allocationBean.isThreadAllocatedMemoryEnabled()) {
                    throw new IllegalStateException("Thread allocation accounting is unavailable");
                }
                allocatedBegin = allocationBean.getThreadAllocatedBytes(Thread.currentThread().getId());
            }
            if (wallWarmupDone) {
                frame++;
            } else {
                wallWarmupFrames++;
            }
            frameEvent.frameNumber = frame;
            frameEvent.measured = frame > WARMUP && frame <= WARMUP + SAMPLES;
            frameEvent.bypass = RGI_BYPASS;
            frameEvent.begin();
            int slot = frame % 32;
            if (GPU_TIMING && passProfiler == null && queryFrames[slot] >= 0
                    && renderer.isTaskResultAvailable(queries[slot])) {
                if (queryFrames[slot] > WARMUP && queryFrames[slot] <= WARMUP + SAMPLES) {
                    gpu[gpuCount++] = renderer.getProfilingTime(queries[slot]) / 1e6;
                }
                queryFrames[slot] = -1;
            }
        } else if (step == AppStep.RenderFrame) {
            int slot = frame % 32;
            measuringGpu = GPU_TIMING && passProfiler == null && queryFrames[slot] < 0
                    && !renderer.isProfilingActive();
            if (measuringGpu) {
                renderer.startProfiling(queries[slot]);
                queryFrames[slot] = frame;
            }
        } else if (step == AppStep.EndFrame) {
            frameEvent.end();
            frameEvent.commit();
            if (measuringGpu) {
                renderer.stopProfiling();
                measuringGpu = false;
            }
            end = System.nanoTime();
            int index = frame - WARMUP - 1;
            if (index >= 0 && index < SAMPLES) {
                cpu[index] = (end - begin) / 1e6;
                if (THREAD_CPU) {
                    threadCpu[index] = (threadBean.getCurrentThreadCpuTime() - threadBegin) / 1e6;
                }
                if (ALLOCATION_TIMING) {
                    allocatedBytes += allocationBean.getThreadAllocatedBytes(Thread.currentThread().getId()) - allocatedBegin;
                }
            }
        }
    }

    @Override
    public void simpleUpdate(float tpf) {
        if (!Float.isFinite(cameraMotion) || cameraMotion < 0) {
            throw new IllegalArgumentException("diagnosticCameraMotion must be finite and nonnegative");
        }
        int motionFrame = wallWarmupDone ? frame : wallWarmupFrames;
        if (cameraMotion != 0 && motionFrame >= 32) {
            if (cameraMotionOrigin == null) {
                cameraMotionOrigin = cam.getLocation().clone();
            }
            cameraMotionLocation.set(cameraMotionOrigin);
            cameraMotionLocation.x += cameraMotion * com.jme3.math.FastMath.sin(motionFrame * 0.037f);
            cam.setLocation(cameraMotionLocation);
        }
    }

    @Override
    public void simpleRender(RenderManager manager) {
        if (frame == 64 && Boolean.getBoolean("diagnosticFrozenDraws")) {
            if (!"vulkan".equals(System.getProperty("backend")) || !RGI_BYPASS
                    || cameraMotion != 0 || expectedIndependentDraws <= 0
                    || renderManager.getRenderPath() != RenderPath.Forward
                    || !Boolean.getBoolean("jme.vulkan.preparedDraws") || WARMUP < 128) {
                throw new IllegalArgumentException("Frozen draws require static Forward fixtures and a warmed direct Vulkan cache");
            }
            try {
                frozenDraws = Class.forName("com.jme3.renderer.vulkan.VulkanFrozenDrawReplay")
                        .getMethod("install", RenderManager.class, com.jme3.scene.Node.class, int.class)
                        .invoke(null, manager, rootNode, expectedIndependentDraws);
            } catch (ReflectiveOperationException failure) {
                throw new IllegalStateException("Frozen draw capture failed", failure);
            }
        }
        if (frame == WARMUP + SAMPLES + 1) {
            // Count submission work only after the timed interval has finished.
            renderer.getStatistics().setEnabled(true);
        }
        if (frame == 20) {
            System.out.println("CAM " + cam.getLocation() + " " + cam.getDirection() + " size=" + cam.getWidth() + "x" + cam.getHeight());
        }
        if (frame != WARMUP + SAMPLES + 33) {
            return;
        }
        try {
            if (frozenDraws != null) {
                frozenDraws.getClass().getMethod("verify", long.class).invoke(frozenDraws, (long) frame - 64);
            }
            Statistics workload = renderer.getStatistics();
            int[] workloadValues = new int[workload.getLabels().length];
            workload.getData(workloadValues);
            System.out.println("WORKLOAD labels=" + Arrays.toString(workload.getLabels())
                    + " values=" + Arrays.toString(workloadValues));
            System.out.println("FOG supported=" + com.jme3.renderer.fog.VolumetricFogRenderer.isSupported(renderer)
                    + " depthActive=" + (viewPort.getVolumetricFogSceneDepth() != null)
                    + " disabledByDiagnostic=" + Boolean.getBoolean("diagnosticDisableFog"));
            System.out.println("SHADOW_BATCH indirectCasters="
                    + manager.getShadowManager(viewPort).getIndirectCasterCount()
                    + " managerEnabled=" + manager.getShadowManager(viewPort).isEnabled()
                    + " disabledByDiagnostic=" + Boolean.getBoolean("diagnosticDisableShadows"));
            var opaque = renderManager.getPipeline(viewPort);
            if (opaque instanceof com.jme3.renderer.gpuscene.GpuScenePipeline) {
                var scene = (com.jme3.renderer.gpuscene.GpuScenePipeline) opaque;
                System.out.println("GPU_SCENE active=" + scene.isActive() + " instances=" + scene.getInstanceCount()
                        + " batches=" + scene.getBatchCount() + " registrations=" + scene.getFullRegistrationCount()
                        + " builds=" + scene.getBatchBuildCount() + " mdi=" + scene.isMultiDrawIndirect());
            }
            if (expectedIndependentDraws != 0) {
                Statistics statistics = renderer.getStatistics();
                String[] labels = statistics.getLabels();
                int[] values = new int[labels.length];
                statistics.getData(values);
                int objectIndex = Arrays.asList(labels).indexOf("Objects");
                if (objectIndex < 0 || values[objectIndex] < expectedIndependentDraws
                        || values[objectIndex] > expectedIndependentDraws + 16) {
                    throw new IllegalStateException("Independent Draw submission count differs: "
                            + Arrays.toString(values));
                }
                System.out.println("DRAW_STRESS requested=" + expectedIndependentDraws
                        + " submittedObjects=" + values[objectIndex] + " gpuScene=false");
            }
            if (Boolean.getBoolean("diagnosticUniforms")) {
                java.lang.reflect.Field submissionField = com.jme3.renderer.rgi.RGIRenderer.class.getDeclaredField("submission");
                submissionField.setAccessible(true);
                Object submission = submissionField.get(renderer);
                java.lang.reflect.Field shaderField = submission.getClass().getDeclaredField("shader");
                shaderField.setAccessible(true);
                com.jme3.shader.Shader lastShader = (com.jme3.shader.Shader) shaderField.get(submission);
                for (com.jme3.shader.Uniform uniform : lastShader.getUniformMap().values()) {
                    System.out.println("UNIFORM " + uniform.getName() + " location=" + uniform.getLocation());
                }
                if (System.getProperty("backend", "opengl").equals("vulkan")) {
                    Object selected = renderer.getClass().getMethod("getShaderUniformBindings", com.jme3.shader.Shader.class)
                            .invoke(renderer, lastShader);
                    System.out.println("AUTOMATIC_UNIFORMS declared=" + lastShader.getBoundUniforms().size()
                            + " selected=" + ((java.util.List<?>) selected).size());
                    Object adapter = renderer.getClass().getMethod("getRGI").invoke(renderer);
                    java.lang.reflect.Field programsField = adapter.getClass().getDeclaredField("programs");
                    programsField.setAccessible(true);
                    Object program = ((java.util.Map<?, ?>) programsField.get(adapter)).get(lastShader);
                    java.lang.reflect.Field parametersField = program.getClass().getDeclaredField("parameters");
                    parametersField.setAccessible(true);
                    Object parameters = parametersField.get(program);
                    java.lang.reflect.Field membersField = parameters.getClass().getDeclaredField("members");
                    membersField.setAccessible(true);
                    System.out.println("PACKED_UNIFORMS " + ((java.util.Map<?, ?>) membersField.get(parameters)).keySet());
                    java.lang.reflect.Field stateField = program.getClass().getDeclaredField("parameterState");
                    stateField.setAccessible(true);
                    Object state = stateField.get(program);
                    java.lang.reflect.Field activeField = state.getClass().getDeclaredField("members");
                    activeField.setAccessible(true);
                    System.out.println("PACKED_ACTIVE_COUNT " + ((Object[]) activeField.get(state)).length);
                }
            }
            int width = cam.getWidth();
            int height = cam.getHeight();
            var pixels = BufferUtils.createByteBuffer(width * height * 4);
            renderer.readFrameBufferWithFormat(null, pixels, Image.Format.RGBA8);
            byte[] rgba = new byte[pixels.capacity()];
            pixels.clear();
            pixels.get(rgba);
            boolean varied = false;
            for (int p = 4; p < rgba.length; p += 4) {
                if (rgba[p] != rgba[0] || rgba[p + 1] != rgba[1] || rgba[p + 2] != rgba[2]) {
                    varied = true;
                    break;
                }
            }
            if (!varied) {
                throw new IllegalStateException("Scene benchmark captured a uniform image");
            }
            Files.write(Path.of(output + ".rgba"), rgba);
            logDiagnosticPixelRays();
            System.out.printf(Locale.ROOT, "CAPTURE width=%d height=%d frame=%d path=%s measurement=%s%n",
                    width, height, frame, renderManager.getRenderPath(),
                    System.getProperty("measurementId", "manual"));
            BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    int p = ((height - 1 - y) * width + x) * 4;
                    image.setRGB(x, y, ((rgba[p] & 255) << 16) | ((rgba[p + 1] & 255) << 8) | (rgba[p + 2] & 255));
                }
            }
            ImageIO.write(image, "png", Path.of(output + ".png").toFile());
            System.out.printf(Locale.ROOT, "BINDLESS requested=%s resident=%d bytes=%d%n",
                    System.getProperty("gpuSceneBindless", "true"), renderer.getBindlessTextureCount(),
                    renderer.getBindlessTextureBytes());
            report("frame", frames, frames.length);
            double elapsedMs = Arrays.stream(frames).sum();
            System.out.printf(Locale.ROOT, "THROUGHPUT frames=%d elapsed_ms=%.6f fps=%.3f%n",
                    frames.length, elapsedMs, frames.length * 1000 / elapsedMs);
            if (Boolean.getBoolean("jme.vulkan.preparedDrawDiagnostics")
                    && System.getProperty("backend", "opengl").equals("vulkan")) {
                // Diagnostic only, after timing: keep the harness compilable on
                // historical revisions without introducing a public engine API.
                Object adapter = renderer.getClass().getMethod("getRGI").invoke(renderer);
                java.lang.reflect.Field field = adapter.getClass().getDeclaredField("device");
                field.setAccessible(true);
                Object device = field.get(adapter);
                long[] counts = (long[]) device.getClass().getMethod("RGIGetRecordingStatistics").invoke(device);
                System.out.println("RECORDING published/local/recorded/used=" + Arrays.toString(counts));
            }
            if (COMPLETION_TIMING) {
                long completed = completedAfter - completedBefore;
                if (completed <= 0) {
                    throw new IllegalStateException("No GPU-completed full frames in the measured interval");
                }
                System.out.printf(Locale.ROOT, "GPU_COMPLETED frames=%d elapsed_ms=%.6f fps=%.3f%n",
                        completed, elapsedMs, completed * 1000 / elapsedMs);
            }
            report("cpu_submit", cpu, cpu.length);
            report("platform_gap", platform, platform.length);
            if (passProfiler == null) {
                if (GPU_TIMING || gpuCount > 0) {
                report("gpu_render", gpu, gpuCount);
            }
            } else {
                List<String> timings = new ArrayList<>();
                timings.add("path,cpu_average_ms,gpu_average_ms");
                for (Map.Entry<String, DetailedProfiler.StatLine> entry : passProfiler.getStats().entrySet()) {
                    DetailedProfiler.StatLine stat = entry.getValue();
                    timings.add(String.format(Locale.ROOT, "\"%s\",%.6f,%.6f",
                            entry.getKey().replace("\"", "\"\""),
                            stat.getAverageCpu() / 1e6, stat.getAverageGpu() / 1e6));
                }
                Files.write(Path.of(output + "-passes.csv"), timings);
                System.out.println("PASS_TIMING diagnostic=true segments=" + (timings.size() - 1));
            }
            saveSamples("frame", frames, frames.length);
            saveSamples("cpu-submit", cpu, cpu.length);
            saveSamples("platform-gap", platform, platform.length);
            if (passProfiler == null) {
                saveSamples("gpu-render", gpu, gpuCount);
            }
            if (windowTiming != null) {
                windowTiming.save();
            }
            if (THREAD_CPU) {
                report("thread_cpu", threadCpu, threadCpu.length);
                saveSamples("thread-cpu", threadCpu, threadCpu.length);
                double total = Arrays.stream(threadCpu).sum();
                System.out.printf(Locale.ROOT, "THREAD_CPU_TOTAL count=%d total_ms=%.6f mean_ms=%.6f%n",
                        threadCpu.length, total, total / threadCpu.length);
            }
            if (ALLOCATION_TIMING) {
                System.out.printf(Locale.ROOT, "THREAD_ALLOCATION_TOTAL count=%d bytes=%d mean_bytes=%.3f%n",
                        SAMPLES, allocatedBytes, (double) allocatedBytes / SAMPLES);
            }
            if (renderManager.getRenderPipeline(viewPort) != null) {
                System.out.println("STATS " + renderManager.getRenderPipeline(viewPort).getDeferredGeometryCount()
                        + " deferred, " + renderManager.getRenderPipeline(viewPort).getForwardGeometryCount() + " forward");
            }
            stop();
        } catch (Exception e) {
            handleError(e.toString(), e);
        }
    }

    private long completedFrames() {
        try {
            return (Long) completedFrameMethod.invoke(context);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Cannot read the nonblocking completion counter", failure);
        }
    }

    private static void report(String label, double[] data, int count) {
        if (count == 0) {
            throw new IllegalStateException("No samples available for " + label);
        }
        double[] copy = Arrays.copyOf(data, count);
        Arrays.sort(copy);
        double median = copy[count / 2];
        System.out.printf(Locale.ROOT, "RESULT %s count=%d median_ms=%.6f p95_ms=%.6f p99_ms=%.6f fps=%.3f%n",
                label, count, median, copy[(int) (count * .95)], copy[(int) (count * .99)], 1000 / median);
    }

    private void saveSamples(String label, double[] data, int count) throws java.io.IOException {
        List<String> lines = new ArrayList<>(count + 1);
        lines.add("sample_ordinal,milliseconds");
        for (int i = 0; i < count; i++) {
            lines.add(i + "," + data[i]);
        }
        Files.write(Path.of(output + "-" + label + ".csv"), lines);
    }

    @jdk.jfr.Name("jme.RgiBenchmarkFrame")
    @jdk.jfr.Label("RGI benchmark application frame")
    @jdk.jfr.StackTrace(false)
    private static final class BenchmarkFrameEvent extends jdk.jfr.Event {
        int frameNumber;
        boolean measured;
        boolean bypass;
    }

    /** Optional diagnostic, reflectively linked so the same harness compiles on old revisions. */
    private final class WindowTiming {
        private final Object window;
        private final Object snapshot;
        private final Object[] phases;
        private final MethodHandle copy;
        private final MethodHandle sequence;
        private final MethodHandle start;
        private final MethodHandle end;
        private final MethodHandle total;
        private final MethodHandle duration;
        private final MethodHandle calls;
        private final double[] totals = new double[SAMPLES];
        private final double[][] durations;
        private final long[] counts;
        private long previousSequence;
        private int samples;

        WindowTiming(Object window) {
            this.window = window;
            try {
                Class<?> windowType = Class.forName("com.jme3.system.lwjgl.LwjglWindow");
                Class<?> snapshotType = Class.forName("com.jme3.system.lwjgl.LwjglFrameTiming");
                Class<?> phaseType = Class.forName("com.jme3.system.lwjgl.LwjglFrameTiming$Phase");
                if (!windowType.isInstance(window)
                        || !(Boolean) windowType.getMethod("isFrameTimingSupported").invoke(window)) {
                    throw new UnsupportedOperationException("Window-loop timing is unavailable on this host");
                }
                snapshot = snapshotType.getConstructor().newInstance();
                phases = phaseType.getEnumConstants();
                durations = new double[phases.length][SAMPLES];
                counts = new long[phases.length];
                MethodHandles.Lookup lookup = MethodHandles.publicLookup();
                copy = lookup.unreflect(windowType.getMethod("copyFrameTiming", snapshotType))
                        .asType(MethodType.methodType(boolean.class, Object.class, Object.class));
                sequence = getter(lookup, snapshotType, "getSequence");
                start = getter(lookup, snapshotType, "getStartNanos");
                end = getter(lookup, snapshotType, "getEndNanos");
                total = getter(lookup, snapshotType, "getTotalNanos");
                duration = lookup.unreflect(snapshotType.getMethod("getDurationNanos", phaseType))
                        .asType(MethodType.methodType(long.class, Object.class, Object.class));
                calls = lookup.unreflect(snapshotType.getMethod("getInvocationCount", phaseType))
                        .asType(MethodType.methodType(int.class, Object.class, Object.class));
                windowType.getMethod("setFrameTimingEnabled", boolean.class).invoke(window, true);
                System.out.println("WINDOW_TIMING enabled; values include waits; HDR phases are nested");
            } catch (ReflectiveOperationException problem) {
                throw new IllegalStateException("Requested window timing requires the instrumented LWJGL3 host", problem);
            }
        }

        private MethodHandle getter(MethodHandles.Lookup lookup, Class<?> type, String name)
                throws ReflectiveOperationException {
            return lookup.unreflect(type.getMethod(name))
                    .asType(MethodType.methodType(long.class, Object.class));
        }

        void sample(int index, long applicationStart, long applicationEnd) {
            try {
                if (!(boolean) copy.invokeExact(window, snapshot)) {
                    throw new IllegalStateException("No completed window timing sample");
                }
                long sampleSequence = (long) sequence.invokeExact(snapshot);
                long sampleStart = (long) start.invokeExact(snapshot);
                long sampleEnd = (long) end.invokeExact(snapshot);
                if (sampleSequence <= previousSequence || applicationStart < sampleStart
                        || applicationEnd > sampleEnd) {
                    throw new IllegalStateException("Window sample does not contain the measured previous application frame");
                }
                previousSequence = sampleSequence;
                totals[index] = (long) total.invokeExact(snapshot) / 1e6;
                for (int i = 0; i < phases.length; i++) {
                    durations[i][index] = (long) duration.invokeExact(snapshot, phases[i]) / 1e6;
                    counts[i] += (int) calls.invokeExact(snapshot, phases[i]);
                }
                samples++;
            } catch (Throwable problem) {
                throw new IllegalStateException("Cannot sample window timing", problem);
            }
        }

        void save() throws java.io.IOException {
            if (samples != SAMPLES) {
                throw new IllegalStateException("Incomplete window timing coverage: " + samples);
            }
            report("window_total", totals, samples);
            saveSamples("window-total", totals, samples);
            for (int i = 0; i < phases.length; i++) {
                String name = "window_" + phases[i].toString().toLowerCase(Locale.ROOT);
                report(name, durations[i], samples);
                saveSamples(name.replace('_', '-'), durations[i], samples);
                System.out.println("WINDOW_PHASE " + phases[i] + " calls=" + counts[i]);
            }
        }
    }
    @Override
    public void appSubStep(String... info) {
        if (passProfiler != null) {
            passProfiler.appSubStep(info);
        }
    }
    @Override
    public void vpStep(VpStep step, ViewPort vp, Bucket bucket) {
        if (passProfiler != null) {
            passProfiler.vpStep(step, vp, bucket);
        }
    }
    @Override
    public void spStep(SpStep step, String... info) {
        if (passProfiler != null) {
            passProfiler.spStep(step, info);
        }
    }

    @Override
    public void beginScope(String name) {
        if (passProfiler != null) {
            passProfiler.beginScope(name);
        }
    }

    @Override
    public void endScope() {
        if (passProfiler != null) {
            passProfiler.endScope();
        }
    }
}
