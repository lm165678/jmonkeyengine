package jme3tools.rgi;

import java.lang.instrument.Instrumentation;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.bytebuddy.agent.builder.AgentBuilder;
import net.bytebuddy.asm.Advice;
import static net.bytebuddy.matcher.ElementMatchers.*;

/**
 * Diagnostic-only method timing agent for RgiSceneBenchmark. It does not change
 * engine sources or shaders. Nested scopes report exclusive wall time; waiting
 * inside a scope remains wall time, not measured thread CPU or GPU execution.
 * Instrumentation changes optimization and adds timer overhead. Never use an
 * agent run for FPS acceptance; compare its call counts and exclusive means with
 * uninstrumented/JFR runs. Means add up, medians of separate stages do not.
 * Native categories cover the desktop GL, extension and FBO wrappers, including
 * clears and dynamic state, and Vulkan command wrappers. They measure caller-side
 * work only; any internal driver worker threads are outside these scopes.
 *
 * <pre>
 * 第一步：用 tools/rgi/build-cpu-stage-agent.py 编译诊断 agent。
 * 第二步：给现有 benchmark JVM 参数添加 -javaagent:.../cpu-stage-agent.jar。
 * 第三步：两种后端保持相同场景、warmup、samples；输出由 output 属性决定。
 * 第四步：检查 *-cpu-stages.csv 和 *-cpu-stage-frames.csv，未归类时间单独列出。
 * 第五步：移除 -javaagent 后重新跑性能验收；引擎正常运行无需此 agent。
 * 可选：-Drgi.cpuProfile.passOrigins=true 仅记录首个采样帧的 Pass 中断调用栈。
 * </pre>
 */
public final class RgiCpuStageAgent {
    private static final int LIMIT = 512;
    private static final int WARMUP = Integer.getInteger("warmup", 1000);
    private static final int SAMPLES = Integer.getInteger("samples", 1200);
    private static final int PERIOD = Math.max(1, Integer.getInteger("rgi.cpuProfile.period", 8));
    private static final boolean PASS_ORIGINS = Boolean.getBoolean("rgi.cpuProfile.passOrigins");
    private static final ThreadLocal<State> LOCAL = new ThreadLocal<>();
    private static volatile State owner;

    public static void premain(String arguments, Instrumentation instrumentation) {
        boolean detail = Boolean.getBoolean("rgi.cpuProfile.detail");
        String legacy = "RGILegacyPreparedIndirectDraw|prepareCachedDraw|drawPreparedIndirect|bindPrepared|matchesImportedTarget|suspend|begin|transitionAttachments|outsidePass|"
                + "RGILegacyRetainedMaterialDraw|replayMaterialSequence|importPreparedBindings|RGILegacyRetainedGeometry|captureRetainedMaterial|RGILegacyPreparedDraw|RGILegacyGeometrySource|importShaderBindings|RGILegacyPipeline|RGILegacyShaderBindings|RGILegacyVertexInput|RGILegacyBuffer|"
                + "RGISetTexture|RGISetFrameBuffer|RGIDraw.*|RGIDispatch|RGIPostFrame|RGIResourceBarrier|"
                + "RGIStartProfiling|RGIStopProfiling|RGIGetProfilingTime|RGIIsTaskResultAvailable|"
                + "drawPrepared|prepareSubmission|prepareDraw|setupDraw|setupIndexBuffer|program|sameSources|texture|importTexture|sampler|"
                + "createShaderBindings|createImportedShaderBindings|initializeShaderBindings|allocateParameters|importedDescriptorKey|descriptorKey|"
                + "RGISetShaderBindings|RGISetGraphicsPipeline|RGISetVertexInput|RGIDestroyResource|"
                + "retireImportedResources|collectCompletedResources|freeBindings|freeHandle|"
                + "RGISubmitResourceCommands|RGIWaitResourceCommands|beginPass|transition|"
                + "RGISetShader|updateShaderUniforms|updateUniform|updateBufferData|updateTexImageData|"
                + "RGIApplyRenderState|RGISetVertexAttrib|RGIUpdateBufferResource";
        String coarse = "RGILegacyRetainedGeometry|captureRetainedMaterial|drawPrepared|prepareSubmission|RGILegacyPreparedDraw|RGILegacyGeometrySource|importShaderBindings|RGILegacyPipeline|RGILegacyShaderBindings|RGILegacyVertexInput|RGILegacyBuffer|"
                + "RGISetTexture|RGISetFrameBuffer|RGIDraw.*|RGIDispatch|RGIPostFrame|RGIResourceBarrier|"
                + "RGIStartProfiling|RGIStopProfiling|RGIGetProfilingTime|RGIIsTaskResultAvailable|"
                + "RGISetShader|updateShaderUniforms|RGIApplyRenderState|RGIUpdateBufferResource|"
                + "createShaderBindings|createImportedShaderBindings|initializeShaderBindings|RGISubmitResourceCommands|RGIWaitResourceCommands";
        AgentBuilder builder = new AgentBuilder.Default()
                .with(AgentBuilder.Listener.StreamWriting.toSystemError().withErrorsOnly())
                .type(named("jme3tools.rgi.RgiSceneBenchmark"))
                .transform((type, description, loader, module, domain) -> type.visit(
                        Advice.to(FrameAdvice.class).on(named("appStep"))))
                .type(named("com.jme3.renderer.opengl.OpenGLDrv")
                        .or(named("com.jme3.renderer.vulkan.VulkanDrv"))
                        .or(named("com.jme3.renderer.vulkan.VulkanLegacyAdapter")))
                .transform((type, description, loader, module, domain) -> type.visit(
                        Advice.to(ScopeAdvice.class).on(isMethod().and(nameMatches(detail ? legacy : coarse)).and(not(isAbstract()))))
                        .visit(Advice.to(SuspendAdvice.class).on(named("suspend")
                                .and(isDeclaredBy(named("com.jme3.renderer.vulkan.VulkanLegacyAdapter")))))
                        .visit(Advice.to(BeginPassAdvice.class).on(named("begin")
                                .and(isDeclaredBy(named("com.jme3.renderer.vulkan.VulkanLegacyAdapter"))))))
                .type(named("com.jme3.renderer.vulkan.VulkanParameterLayout")
                        .or(named("com.jme3.renderer.vulkan.VulkanParameterArena"))
                        .or(named("com.jme3.renderer.vulkan.VulkanParameterStaging"))
                        .or(named("com.jme3.renderer.vulkan.VulkanResourceRegistry"))
                        .or(named("com.jme3.renderer.vulkan.VulkanCommandQueue")))
                .transform((type, description, loader, module, domain) -> type.visit(
                        Advice.to(ScopeAdvice.class).on(isMethod().and(nameMatches(detail
                                ? "matches|write|allocate|release|update|updateAutomatic|updateGlobals|add|remove|submit|poll|begin|await|releaseAfterCurrentCommands" : "submit|poll|await")))))
                .type(named("com.jme3.renderer.vulkan.VulkanRetainedMaterial")
                        .or(named("com.jme3.renderer.vulkan.VulkanLightingState"))
                        .or(named("com.jme3.material.Technique")))
                .transform((type, description, loader, module, domain) -> type.visit(
                        Advice.to(ScopeAdvice.class).on(isMethod().and(nameMatches(detail
                                ? "matchesInputs|matches|makeCurrent" : "makeCurrent")))))
                .type(nameStartsWith("com.jme3.renderer.lwjgl.LwjglGL"))
                .transform((type, description, loader, module, domain) -> type.visit(
                        Advice.to(ScopeAdvice.class).on(isMethod().and(nameStartsWith("gl")).and(not(isAbstract())))))
                .type(named("org.lwjgl.vulkan.VK10"))
                .transform((type, description, loader, module, domain) -> type.visit(
                        Advice.to(ScopeAdvice.class).on(isMethod().and(not(isNative())).and(nameMatches("n?vkCmd.*|vkQueueSubmit|vkWaitForFences|vkGetFenceStatus|vkUpdateDescriptorSets|vkAllocateDescriptorSets|vkFreeDescriptorSets|vkCreateGraphicsPipelines")))));
        builder.installOn(instrumentation);
        Runtime.getRuntime().addShutdownHook(new Thread(RgiCpuStageAgent::save, "RGI CPU stage report"));
    }

    public static class ScopeAdvice {
        @Advice.OnMethodEnter
        public static int enter(@Advice.Origin("#t.#m") String name) {
            return RgiCpuStageAgent.enter(name);
        }

        @Advice.OnMethodExit(onThrowable = Throwable.class)
        public static void exit(@Advice.Enter int ticket) {
            RgiCpuStageAgent.exit(ticket);
        }
    }

    public static class FrameAdvice {
        @Advice.OnMethodEnter
        public static void entering(@Advice.Argument(0) Object step) {
            if (step.toString().equals("BeginFrame")) {
                RgiCpuStageAgent.finishPlatform();
            }
        }

        @Advice.OnMethodExit
        public static void leaving(@Advice.Argument(0) Object step, @Advice.FieldValue("frame") int frame,
                @Advice.FieldValue("begin") long begin, @Advice.FieldValue("end") long end) {
            if (step.toString().equals("BeginFrame")) {
                RgiCpuStageAgent.begin(frame, begin);
            } else if (step.toString().equals("EndFrame")) {
                RgiCpuStageAgent.finishCpu(end);
            }
        }
    }

    public static class SuspendAdvice {
        @Advice.OnMethodEnter
        public static void enter(@Advice.FieldValue("pass") boolean active) {
            if (active) {
                RgiCpuStageAgent.passOrigin();
            }
        }
    }

    public static class BeginPassAdvice {
        @Advice.OnMethodEnter
        public static void enter(@Advice.FieldValue("pass") boolean active) {
            if (!active) {
                RgiCpuStageAgent.passStart();
            }
        }
    }

    public static void passStart() {
        State state = LOCAL.get();
        if (!PASS_ORIGINS || state == null || state.frame != WARMUP + 1) {
            return;
        }
        boolean caller = false;
        for (StackTraceElement frame : Thread.currentThread().getStackTrace()) {
            if (caller) {
                state.passStart = frame.getMethodName();
                return;
            }
            caller = frame.getClassName().endsWith(".VulkanLegacyAdapter") && frame.getMethodName().equals("begin");
        }
    }

    public static void passOrigin() {
        if (!PASS_ORIGINS) {
            return;
        }
        State state = LOCAL.get();
        if (state == null || state.frame != WARMUP + 1) {
            return;
        }
        boolean caller = false;
        StringBuilder origin = new StringBuilder("start=").append(state.passStart).append("; end=");
        for (StackTraceElement frame : Thread.currentThread().getStackTrace()) {
            if (caller) {
                if (origin.length() != 0) {
                    origin.append(" <- ");
                }
                origin.append(frame.getClassName()).append('.').append(frame.getMethodName());
                if (origin.length() > 350) {
                    break;
                }
            } else if (frame.getClassName().endsWith(".VulkanLegacyAdapter") && frame.getMethodName().equals("suspend")) {
                caller = true;
            }
        }
        state.passOrigins.merge(origin.toString(), 1, Integer::sum);
    }

    private static final class State {
        final Map<String, Integer> ids = new LinkedHashMap<>();
        final Map<String, Integer> passOrigins = new LinkedHashMap<>();
        String passStart;
        final long[][] elapsed = new long[2][LIMIT];
        final long[][] calls = new long[2][LIMIT];
        final int[] stackIds = new int[LIMIT];
        final long[] starts = new long[LIMIT];
        final long[] children = new long[LIMIT];
        final List<long[]> frames = new ArrayList<>();
        boolean active;
        int depth;
        int phase;
        int frame;
        long start;
        long end;
        long totalCpu;
        long totalPlatform;
        long cpuBefore;
        long platformBefore;
        int completed;
    }

    public static int enter(String name) {
        State state = LOCAL.get();
        if (state == null || !state.active) {
            return 0;
        }
        int depth = state.depth;
        if (depth == LIMIT) {
            throw new IllegalStateException("CPU profiling nesting overflow");
        }
        Integer id = state.ids.get(name);
        if (id == null) {
            id = state.ids.size();
            if (id == LIMIT) {
                throw new IllegalStateException("CPU profiling method capacity exceeded");
            }
            state.ids.put(name, id);
        }
        state.stackIds[depth] = id;
        state.children[depth] = 0;
        state.starts[depth] = System.nanoTime();
        state.depth++;
        return state.depth;
    }

    public static void exit(int ticket) {
        if (ticket == 0) {
            return;
        }
        long now = System.nanoTime();
        State state = LOCAL.get();
        if (state.depth != ticket) {
            throw new IllegalStateException("Unbalanced CPU profiling scope");
        }
        int depth = --state.depth;
        long inclusive = now - state.starts[depth];
        int id = state.stackIds[depth];
        state.elapsed[state.phase][id] += inclusive - state.children[depth];
        state.calls[state.phase][id]++;
        if (depth > 0) {
            state.children[depth - 1] += inclusive;
        }
    }

    public static void begin(int frame, long start) {
        State state = LOCAL.get();
        if (state == null) {
            state = new State();
            LOCAL.set(state);
            owner = state;
        }
        if (frame == WARMUP + 1) {
            // Warm the timing branches too, then discard their counters.
            Arrays.fill(state.elapsed[0], 0);
            Arrays.fill(state.elapsed[1], 0);
            Arrays.fill(state.calls[0], 0);
            Arrays.fill(state.calls[1], 0);
            state.frames.clear();
            state.totalCpu = state.totalPlatform = 0;
            state.completed = 0;
        }
        state.active = frame <= WARMUP + SAMPLES && (frame - WARMUP - 1) % PERIOD == 0;
        state.phase = 0;
        state.frame = frame;
        state.start = start;
        if (state.active) {
            state.cpuBefore = Arrays.stream(state.elapsed[0]).sum();
            state.platformBefore = Arrays.stream(state.elapsed[1]).sum();
        }
    }

    public static void finishCpu(long end) {
        State state = LOCAL.get();
        if (state != null && state.active) {
            if (state.depth != 0) {
                throw new IllegalStateException("Scope crosses a CPU frame boundary");
            }
            state.end = end;
            state.totalCpu += end - state.start;
            state.phase = 1;
        }
    }

    public static void finishPlatform() {
        long now = System.nanoTime();
        State state = LOCAL.get();
        if (state == null || !state.active) {
            return;
        }
        if (state.phase != 1 || state.depth != 0) {
            throw new IllegalStateException("Incomplete profiled frame");
        }
        state.active = false;
        long platform = now - state.end;
        state.totalPlatform += platform;
        long scopedCpu = Arrays.stream(state.elapsed[0]).sum() - state.cpuBefore;
        long scopedPlatform = Arrays.stream(state.elapsed[1]).sum() - state.platformBefore;
        state.frames.add(new long[]{state.frame, state.end - state.start, platform, scopedCpu, scopedPlatform});
        state.completed++;
    }

    private static void save() {
        State state = owner;
        if (state == null || state.completed == 0) {
            System.err.println("RGI_CPU_STAGES_FAILED no completed diagnostic frames");
            return;
        }
        try {
            List<String> rows = new ArrayList<>();
            rows.add("method,cpu_exclusive_mean_ms,cpu_calls_per_frame,platform_exclusive_mean_ms,platform_calls_per_frame");
            double divisor = state.completed * 1e6;
            for (Map.Entry<String, Integer> entry : state.ids.entrySet()) {
                int id = entry.getValue();
                rows.add(String.format(Locale.ROOT, "%s,%.9f,%.3f,%.9f,%.3f", entry.getKey(),
                        state.elapsed[0][id] / divisor, state.calls[0][id] / (double) state.completed,
                        state.elapsed[1][id] / divisor, state.calls[1][id] / (double) state.completed));
            }
            rows.add(String.format(Locale.ROOT, "UNATTRIBUTED,%.9f,0,%.9f,0",
                    (state.totalCpu - Arrays.stream(state.elapsed[0]).sum()) / divisor,
                    (state.totalPlatform - Arrays.stream(state.elapsed[1]).sum()) / divisor));
            rows.add(String.format(Locale.ROOT, "TOTAL,%.9f,0,%.9f,0", state.totalCpu / divisor, state.totalPlatform / divisor));
            String prefix = System.getProperty("output");
            Files.write(Path.of(prefix + "-cpu-stages.csv"), rows, StandardCharsets.UTF_8);
            List<String> frames = new ArrayList<>();
            frames.add("frame,cpu_ms,platform_ms,scoped_cpu_ms,scoped_platform_ms");
            for (long[] frame : state.frames) {
                frames.add(String.format(Locale.ROOT, "%d,%.9f,%.9f,%.9f,%.9f", frame[0],
                        frame[1] / 1e6, frame[2] / 1e6, frame[3] / 1e6, frame[4] / 1e6));
            }
            Files.write(Path.of(prefix + "-cpu-stage-frames.csv"), frames, StandardCharsets.UTF_8);
            if (PASS_ORIGINS) {
                List<String> origins = new ArrayList<>();
                origins.add("calls_in_first_sampled_frame,stack");
                state.passOrigins.forEach((name, count) -> origins.add(count + "," + name));
                Files.write(Path.of(prefix + "-render-pass-breaks.csv"), origins, StandardCharsets.UTF_8);
            }
            System.out.println("RGI_CPU_STAGES_OK sampledFrames=" + state.completed + " period=" + PERIOD
                    + " methods=" + state.ids.size() + " timing=exclusive_wall diagnosticOnly=true");
        } catch (Exception failure) {
            failure.printStackTrace();
        }
    }
}
