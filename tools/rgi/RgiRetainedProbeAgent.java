package jme3tools.rgi;

import java.lang.instrument.Instrumentation;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.bytebuddy.agent.builder.AgentBuilder;
import net.bytebuddy.asm.Advice;
import static net.bytebuddy.matcher.ElementMatchers.*;

/**
 * Isolated retained-draw diagnosis. Reflection is limited to one warmed frame;
 * this agent is never used for FPS acceptance and does not change engine data.
 *
 * <pre>
 * 第一步：用 Byte Buddy 编译此诊断 agent，Premain-Class 设为本类。
 * 第二步：给 RgiSceneBenchmark 添加 -javaagent:.../retained-probe.jar。
 * 第三步：启用 retainedGeometry，保持原场景与 warmup 参数。
 * 第四步：检查 output-retained-probe.txt；移除 agent 后才测试帧率。
 * </pre>
 */
public final class RgiRetainedProbeAgent {
    private static final int FRAME = Integer.getInteger("warmup", 1000) + 1;
    private static final Map<String, Integer> COUNTS = new LinkedHashMap<>();
    private static boolean active;

    public static void premain(String arguments, Instrumentation instrumentation) {
        new AgentBuilder.Default()
                .with(AgentBuilder.Listener.StreamWriting.toSystemError().withErrorsOnly())
                .type(named("jme3tools.rgi.RgiSceneBenchmark"))
                .transform((type, description, loader, module, domain) -> type.visit(
                        Advice.to(FrameAdvice.class).on(named("appStep"))))
                .type(named("com.jme3.renderer.vulkan.VulkanLegacyAdapter"))
                .transform((type, description, loader, module, domain) -> type.visit(
                        Advice.to(RetainedAdvice.class).on(named("RGILegacyRetainedGeometry"))).visit(
                        Advice.to(MaterialAdvice.class).on(named("RGILegacyRetainedMaterial"))))
                .installOn(instrumentation);
        Runtime.getRuntime().addShutdownHook(new Thread(RgiRetainedProbeAgent::save, "Retained draw probe"));
    }

    public static class FrameAdvice {
        @Advice.OnMethodExit
        public static void exit(@Advice.Argument(0) Object step, @Advice.FieldValue("frame") int frame) {
            if (step.toString().equals("BeginFrame")) {
                active(frame);
            }
        }
    }

    public static class RetainedAdvice {
        @Advice.OnMethodEnter
        public static void enter(@Advice.This Object adapter, @Advice.Argument(0) Object geometry,
                @Advice.Argument(1) Object manager) throws Exception {
            inspect(adapter, geometry, manager);
        }
    }

    public static class MaterialAdvice {
        @Advice.OnMethodEnter
        public static void enter(@Advice.This Object adapter, @Advice.Argument(0) Object geometry,
                @Advice.Argument(1) Object manager, @Advice.Argument(2) Object shader) throws Exception {
            inspectMaterial(adapter, geometry, manager, shader);
        }
    }

    public static void inspectMaterial(Object adapter, Object geometry, Object manager, Object shader) throws Exception {
        if (!active) {
            return;
        }
        int depth = (int) field(adapter, "sourceDepth");
        if (depth == 0) {
            return;
        }
        Object scope = ((List<?>) field(adapter, "sourceScopes")).get(depth - 1);
        for (Object draw : (List<?>) field(field(scope, "group"), "records")) {
            Object inputs = field(draw, "materialInputs");
            if (inputs == null) {
                continue;
            }
            Object saved = field(inputs, "dependencies");
            Object material = call(geometry, "getMaterial");
            Object technique = call(material, "getActiveTechnique");
            Object def = call(technique, "getDef");
            List<String> differences = new ArrayList<>();
            compare(differences, "shader", field(saved, "shader"), shader);
            compare(differences, "materialVersion", field(saved, "materialVersion"), call(material, "getContentRevision"));
            compare(differences, "technique", field(saved, "technique"), technique);
            compare(differences, "techniqueVersion", field(saved, "techniqueVersion"), call(def, "getContentRevision"));
            compare(differences, "forced", field(saved, "forced"), call(manager, "getForcedRenderState"));
            compare(differences, "additionalVersion", field(saved, "additionalVersion"), call(call(material, "getAdditionalRenderState"), "getContentRevision"));
            Object resources = field(saved, "resources");
            compare(differences, "resources", field(saved, "resourceVersion"), call(resources, "version"));
            Object params = call(material, "getParamsMap");
            Method get = params.getClass().getMethod("getValue", int.class);
            Object[] captured = (Object[]) field(saved, "parameters");
            for (int i = 0; i < captured.length; i++) {
                Method match = captured[i].getClass().getDeclaredMethod("matches", Class.forName("com.jme3.material.MatParam"));
                match.setAccessible(true);
                if (!(boolean) match.invoke(captured[i], get.invoke(params, i))) {
                    differences.add("parameter=" + field(captured[i], "name"));
                }
            }
            Method match = saved.getClass().getDeclaredMethod("matches", Class.forName("com.jme3.scene.Geometry"), Class.forName("com.jme3.renderer.RenderManager"));
            match.setAccessible(true);
            differences.add("matches="+match.invoke(saved,geometry,manager));
            count("INPUTS " + call(geometry,"getName") + " " + differences);
        }
    }

    public static void active(int frame) {
        active = frame == FRAME;
    }

    public static void inspect(Object adapter, Object geometry, Object manager) throws Exception {
        if (!active) {
            return;
        }
        Object material = call(geometry, "getMaterial");
        Object technique = call(material, "getActiveTechnique");
        Object def = technique == null ? null : call(technique, "getDef");
        String kind = def == null ? "no technique" : call(def, "getLogic").getClass().getSimpleName();
        String label = "logic=" + kind + " material=" + call(call(material, "getMaterialDef"), "getName");
        int depth = (int) field(adapter, "sourceDepth");
        if (depth == 0) {
            count(label + " no source scope");
            return;
        }
        Object scope = ((List<?>) field(adapter, "sourceScopes")).get(depth - 1);
        List<?> records = (List<?>) field(field(scope, "group"), "records");
        boolean captured = false;
        for (Object draw : records) {
            Object retained = field(draw, "retainedMaterial");
            if (retained == null) {
                continue;
            }
            captured = true;
            List<String> differences = new ArrayList<>();
            compare(differences, "target", field(draw, "target"), field(adapter, "frameBuffer"));
            compare(differences, "mesh", field(draw, "retainedMesh"), call(geometry, "getMesh"));
            compare(differences, "textureGeneration", field(draw, "retainedTextureGeneration"), field(adapter, "textureStorageGeneration"));
            compare(differences, "vertexGeneration", field(field(draw, "input"), "storageGeneration"), field(adapter, "vertexStorageGeneration"));
            compare(differences, "materialRevision", field(retained, "materialVersion"), call(material, "getContentRevision"));
            compare(differences, "techniqueRevision", field(retained, "techniqueVersion"), call(def, "getContentRevision"));
            Object state = call(material, "getAdditionalRenderState");
            compare(differences, "additionalStateRevision", field(retained, "additionalVersion"), call(state, "getContentRevision"));
            compare(differences, "forcedState", field(retained, "forced"), call(manager, "getForcedRenderState"));
            Class<?> geometryType = Class.forName("com.jme3.scene.Geometry");
            Class<?> managerType = Class.forName("com.jme3.renderer.RenderManager");
            Method matches = retained.getClass().getDeclaredMethod("matches", geometryType, managerType);
            matches.setAccessible(true);
            differences.add("materialMatches=" + matches.invoke(retained, geometry, manager));
            differences.add("bindings=" + (field(draw, "cachedBindings") != null));
            count(label + " source=" + call(geometry, "getName") + " record=" + differences);
        }
        if (!captured) {
            count(label + " no retained record; lateRecords=" + records.size());
        }
    }

    private static void compare(List<String> differences, String name, Object before, Object after) {
        boolean same = before instanceof Number ? before.equals(after) : before == after;
        if (!same) {
            differences.add(name + "=" + before + "->" + after);
        }
    }

    private static Object field(Object value, String name) throws Exception {
        for (Class<?> type = value.getClass(); type != null; type = type.getSuperclass()) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(value);
            } catch (NoSuchFieldException missing) {
                // Cache values inherit common binding fields.
            }
        }
        throw new NoSuchFieldException(name);
    }

    private static Object call(Object value, String name) throws Exception {
        return value.getClass().getMethod(name).invoke(value);
    }

    private static void count(String value) {
        COUNTS.merge(value, 1, Integer::sum);
    }

    private static void save() {
        List<String> rows = new ArrayList<>();
        rows.add("Diagnostic only; inspected warmed frame " + FRAME);
        COUNTS.forEach((key, value) -> rows.add(value + " " + key));
        try {
            Files.write(Path.of(System.getProperty("output") + "-retained-probe.txt"), rows, StandardCharsets.UTF_8);
        } catch (Exception failure) {
            failure.printStackTrace();
        }
    }
}
