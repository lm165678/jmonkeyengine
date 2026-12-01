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
import java.util.*;
import javax.imageio.ImageIO;

/**
 * Fixed-scene migration diagnostic compiled against both baseline and candidate.
 * Run tools/verify-rgi-parity.ps1 with an asset root, native directory and dependency
 * classpath. It never saves the source scene or builds/starts the SDK.
 *
 * <p>The fixed timer keeps animation/exposure inputs repeatable; System.nanoTime
 * measures actual wall time. CPU submission includes driver stalls. Platform gap
 * is the time outside the application callback, not an isolated swap measurement.
 * GPU elapsed queries exclude presentation work after the application callback.
 * Readback and image encoding happen after the measured frame interval.
 * Optional thread CPU timing distinguishes runnable CPU work from wall-clock
 * waits; its native timer calls add diagnostic overhead and default to disabled.
 * On Windows the observed values may be quantized (for example 0/15.625 ms).
 * Inspect accumulated CPU time over the whole interval rather than individual
 * zero-valued samples. It includes native driver CPU work, excludes other JVM
 * threads, and does not establish zero submission cost or isolate Java overhead.
 */
public final class RgiSceneBenchmark extends SimpleApplication implements AppProfiler {
    private static final int WARMUP = Integer.getInteger("warmup", 1000);
    private static final int SAMPLES = Integer.getInteger("samples", 1200);
    private static final boolean THREAD_CPU = Boolean.getBoolean("threadCpuTiming");
    private final double[] frames = new double[SAMPLES];
    private final double[] cpu = new double[SAMPLES];
    private final double[] platform = new double[SAMPLES];
    private final double[] gpu = new double[SAMPLES];
    private final double[] threadCpu = THREAD_CPU ? new double[SAMPLES] : null;
    private final java.lang.management.ThreadMXBean threadBean = THREAD_CPU
            ? java.lang.management.ManagementFactory.getThreadMXBean() : null;
    private int[] queries;
    private final int[] queryFrames = new int[32];
    private int frame;
    private int gpuCount;
    private long begin;
    private long end;
    private long threadBegin;
    private boolean measuringGpu;
    private final Path output = Path.of(System.getProperty("output"));

    public static void main(String[] args) throws Exception {
        Path natives = Path.of(System.getProperty("nativeFolder", "build/rgi-verification/natives")).toAbsolutePath();
        Files.createDirectories(natives);
        NativeLibraryLoader.setCustomExtractionFolder(natives.toString());
        NativeLibraryLoader.setExtractNativeLibraries(false);
        System.setProperty("org.lwjgl.librarypath", natives.toString());
        RgiSceneBenchmark app = new RgiSceneBenchmark();
        AppSettings settings = new AppSettings(true);
        settings.setRenderer(AppSettings.LWJGL_OPENGL45);
        settings.setResolution(Integer.getInteger("width", 2560), Integer.getInteger("height", 1440));
        settings.setWindowSize(Integer.getInteger("width", 2560), Integer.getInteger("height", 1440));
        settings.setFullscreen(Boolean.getBoolean("fullscreen"));
        settings.setGammaCorrection(true);
        settings.setGpuSceneEnabled(true);
        settings.setVSync(false);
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

    @Override
    public void simpleInitApp() {
        if (THREAD_CPU) {
            if (!threadBean.isCurrentThreadCpuTimeSupported()) {
                throw new UnsupportedOperationException("Current-thread CPU timing unavailable");
            }
            threadBean.setThreadCpuTimeEnabled(true);
        }
        assetManager.registerLocator(System.getProperty("assetRoot"), FileLocator.class);
        Spatial scene = assetManager.loadModel(System.getProperty("scene", "Scenes/TestScene8.j3o"));
        rootNode.attachChild(scene);
        renderManager.setRenderPath(RenderPath.valueOf(System.getProperty("path", "TiledDeferredGPU")));
        setDisplayFps(false);
        setDisplayStatView(false);
        if (flyCam != null) {
            flyCam.setEnabled(false);
        }
        queries = renderer.generateProfilingTasks(queryFrames.length);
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
                ticks++;
            }
            public void reset() {
                ticks = 0;
            }
        });
        System.out.println("RENDERER " + renderer.getClass().getName());
    }

    @Override
    public void appStep(AppStep step) {
        if (step == AppStep.BeginFrame) {
            long now = System.nanoTime();
            int index = frame - WARMUP - 1;
            if (index >= 0 && index < SAMPLES) {
                frames[index] = (now - begin) / 1e6;
                platform[index] = (now - end) / 1e6;
            }
            begin = now;
            if (THREAD_CPU) {
                threadBegin = threadBean.getCurrentThreadCpuTime();
            }
            frame++;
            int slot = frame % 32;
            if (queryFrames[slot] >= 0 && renderer.isTaskResultAvailable(queries[slot])) {
                if (queryFrames[slot] > WARMUP && queryFrames[slot] <= WARMUP + SAMPLES) {
                    gpu[gpuCount++] = renderer.getProfilingTime(queries[slot]) / 1e6;
                }
                queryFrames[slot] = -1;
            }
        } else if (step == AppStep.RenderFrame) {
            int slot = frame % 32;
            measuringGpu = queryFrames[slot] < 0 && !renderer.isProfilingActive();
            if (measuringGpu) {
                renderer.startProfiling(queries[slot]);
                queryFrames[slot] = frame;
            }
        } else if (step == AppStep.EndFrame) {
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
            }
        }
    }

    @Override
    public void simpleRender(RenderManager manager) {
        if (frame == 20) {
            System.out.println("CAM " + cam.getLocation() + " " + cam.getDirection() + " size=" + cam.getWidth() + "x" + cam.getHeight());
        }
        if (frame != WARMUP + SAMPLES + 33) {
            return;
        }
        try {
            int width = cam.getWidth();
            int height = cam.getHeight();
            var pixels = BufferUtils.createByteBuffer(width * height * 4);
            renderer.readFrameBufferWithFormat(null, pixels, Image.Format.RGBA8);
            byte[] rgba = new byte[pixels.capacity()];
            pixels.clear();
            pixels.get(rgba);
            Files.write(Path.of(output + ".rgba"), rgba);
            BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    int p = ((height - 1 - y) * width + x) * 4;
                    image.setRGB(x, y, ((rgba[p] & 255) << 16) | ((rgba[p + 1] & 255) << 8) | (rgba[p + 2] & 255));
                }
            }
            ImageIO.write(image, "png", Path.of(output + ".png").toFile());
            report("frame", frames, frames.length);
            report("cpu_submit", cpu, cpu.length);
            report("platform_gap", platform, platform.length);
            report("gpu_render", gpu, gpuCount);
            saveSamples("frame", frames, frames.length);
            saveSamples("cpu-submit", cpu, cpu.length);
            saveSamples("platform-gap", platform, platform.length);
            saveSamples("gpu-render", gpu, gpuCount);
            if (THREAD_CPU) {
                report("thread_cpu", threadCpu, threadCpu.length);
                saveSamples("thread-cpu", threadCpu, threadCpu.length);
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

    private static void report(String label, double[] data, int count) {
        if (count == 0) {
            throw new IllegalStateException("No samples available for " + label);
        }
        double[] copy = Arrays.copyOf(data, count);
        Arrays.sort(copy);
        double median = copy[count / 2];
        System.out.printf(Locale.ROOT, "RESULT %s count=%d median_ms=%.6f p95_ms=%.6f fps=%.3f%n",
                label, count, median, copy[(int) (count * .95)], 1000 / median);
    }

    private void saveSamples(String label, double[] data, int count) throws java.io.IOException {
        List<String> lines = new ArrayList<>(count + 1);
        lines.add("sample_ordinal,milliseconds");
        for (int i = 0; i < count; i++) {
            lines.add(i + "," + data[i]);
        }
        Files.write(Path.of(output + "-" + label + ".csv"), lines);
    }
    @Override
    public void appSubStep(String... info) {
    }
    @Override
    public void vpStep(VpStep step, ViewPort vp, Bucket bucket) {
    }
    @Override
    public void spStep(SpStep step, String... info) {
    }
}
